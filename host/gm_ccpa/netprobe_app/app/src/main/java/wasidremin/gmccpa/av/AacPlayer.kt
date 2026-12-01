package wasidremin.gmccpa.av

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaFormat
import wasidremin.gmccpa.ProbeLog
import wasidremin.gmccpa.logging.SessionTrace
import java.io.InputStream
import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * AAC-LC decoder + [AudioTrack] playback for the CarPlay media stream.
 *
 * The seam delivers ADTS (`forward.rs` wraps the AUs), device-confirmed as AAC-LC 48 kHz stereo, which
 * matches what the SETUP dict negotiates (`audioFormat=0x800000`). ADTS carries its own header, so the
 * decoder is configured from the first frame's header rather than from `/info` — if iOS ever picks a
 * different rate the stream stays self-describing.
 *
 * Playback uses `USAGE_MEDIA`, so it routes through the head unit's normal media path and obeys the
 * volume knob. The `AudioTrack` is built from the ADTS header's rate and channel count — speculatively
 * in [prime], then adopted or rebuilt in [configure] — not from the decoder's reported output format;
 * for AAC-LC (no SBR/PS) the two are identical, which is what CarPlay negotiates.
 *
 * ## Media must HOLD audio focus, or the volume knob gets stuck
 *
 * [am] is not optional in practice. AAOS points the hardware volume control at the current audio-focus
 * owner, and it returns focus to the **previous owner** when a transient holder abandons it. VoiceRouter
 * takes `AUDIOFOCUS_GAIN_TRANSIENT` for Siri and calls; if media never held focus there is nothing to
 * hand back to, so after a call or a Siri turn the knob stays pointed at Phone/Siri while media plays —
 * the head unit's volume UI then adjusts a group the driver cannot hear. Holding `AUDIOFOCUS_GAIN` here
 * gives the system a resting owner to return to. It also lets AAOS duck us properly for navigation
 * rather than relying solely on our own software ducking in [setVoiceDucked]/[setFocusGain].
 */
class AacPlayer(private val am: android.media.AudioManager? = null) {

    private val log = ProbeLog.sub("aac")

    private val running = AtomicBoolean(false)

    // @Volatile is load-bearing, not decoration: `track` is read cross-thread by stop() for the
    // pause/flush unblock below, and without it the UI thread may legally observe a stale null — the
    // consume thread's write has no happens-before edge to it — and silently pause nothing.
    @Volatile private var codec: MediaCodec? = null
    @Volatile private var track: AudioTrack? = null
    /** Reused PCM scratch for [feed]. Grows when an output buffer is larger. Consume-thread only. */
    private var pcmScratch = ByteArray(4096)
    @Volatile private var configureFailedAt = 0L
    // Remembered so a dead AudioTrack can be rebuilt in place without waiting for the next configure.
    @Volatile private var cfgRate = 48000
    @Volatile private var cfgChannels = 2
    /** T36's bass and treble lift with speed, applied to each buffer before the track. Consume-thread only. */
    private var shaper: wasidremin.gmccpa.sound.ToneShaper? = null
    private val loudness = wasidremin.gmccpa.sound.SpeedLoudness.Follower()

    /** Frames the AudioTrack took IN FULL. Misnamed (it is "played", not "decoded") but exported, so
     *  the name stays. Until 2026-09-10 every non-negative `write()` return incremented this — see
     *  [framesDiscardedPaused] for the ~240 frames that inflated the 2026-09-09 capture's "843". */
    val framesDecoded = AtomicLong(0)
    val bytesIn = AtomicLong(0)
    /** Decoded PCM that reached no LIVE AudioTrack — a failed prime, a rebuild that itself failed, or
     *  a write the track refused outright (`ERROR_DEAD_OBJECT` or any other negative return). The
     *  last case counted as PLAYED before 2026-09-10. */
    val framesDroppedNoTrack = AtomicLong(0)
    /** AAC frames [feed] could not hand the decoder because `dequeueInputBuffer` timed out. */
    val framesDroppedNoInput = AtomicLong(0)
    /**
     * Decoded PCM handed to a track that was NOT playing, and therefore thrown away.
     *
     * `AudioTrack.write` in blocking mode stops blocking the moment the track is paused or stopped:
     * native `AudioTrack::obtainBuffer` swaps the caller's timeout for `kNonBlocking` whenever
     * `mState != STATE_ACTIVE`, so on a paused track a full buffer returns 0 at once and a partly
     * full one returns a short count. `pause()` also interrupts the ONE write that was in flight, which
     * then returns whatever it had copied so far. [feed] used to test only `w < 0`, so every one of
     * those returns counted as a played frame. Truck capture 2026-09-09: iOS ended media stream 102
     * 17 ms after the focus pause at 22:55:39.579, started a NEW stream at 22:55:47.179, and the
     * track stayed paused until 22:55:52.295 — the "500 audio frames played" checkpoint printed at
     * 22:55:49.252 with the track paused, and ~240 frames (~5 s) of that new stream were discarded
     * and reported as played. Any before/after underrun comparison must read [framesDecoded] net of
     * this counter.
     *
     * Discarding is the right behaviour, not a defect: the phone's playhead has moved on, and
     * queueing during a hold would replay the hold's length after it ends. Only the count was wrong.
     */
    val framesDiscardedPaused = AtomicLong(0)

    /**
     * `underrunCount` at the first PLAYED frame, so every later underrun figure can be read NET of the
     * fill-timeout episodes [buildTrack] documents as expected (the prime's, and the first stream's).
     * -1 until a frame has played. Consume-thread only. Per-track in principle — a rebuilt track
     * starts from 0 — so the net figure is floored at 0 rather than trusted below it.
     */
    @Volatile private var underrunBaseline = -1
    // Underrun forensics (consume thread only). 2026-10-22 showed 3 underruns in 30 s of steady
    // playback with nothing logged at the moment they happened, so the 500-frame summary could not
    // say whether the PHONE stopped delivering (long gap between decoded frames) or the device
    // starved with frames arriving on time (short gap).
    @Volatile private var lastPlayedAtMs = 0L
    private var windowMaxGapMs = 0L
    private var lastSeenUnderruns = -1
    /**
     * Per-stream latch for [EXPECT_FIRST_PCM]. Reset on the main thread in [onStreamStart];
     * set on the consume thread in [feed]. [consume]'s finally cancels the expectation when
     * the pipe ends with this still false.
     */
    @Volatile private var firstPcmThisConn = false
    /** Seam scid of the media stream [onStreamStart] last announced. Consume thread reads it for the mute warning. */
    @Volatile private var mediaScid = 0L
    /** One mute warning per stream. Reset in [onStreamStart]. */
    @Volatile private var warnedGain0 = false
    /** Counts at the previous 500-frame line, so a checkpoint only warns when they rose. */
    private var checkpointInputDropped = 0L
    private var checkpointNetUnderruns = 0
    /** PLAYED frames whose effective gain was 0. Cumulative; printed at the 500-frame checkpoint and in [stop]. */
    val framesPlayedMuted = AtomicLong(0)

    private val rates = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

    internal companion object {
        @Volatile private var live: WeakReference<AacPlayer>? = null

        /** The settings toggle changed. A player that is already running has to follow it. */
        fun applyAudioRoute() {
            live?.get()?.applyAudioRoute()
        }

        /** Last focus word and playback gain, so settings can log them without touching the request. */
        @Volatile var focusLabel: String = "none"
            private set
        @Volatile var playbackGain: Float = 1f
            private set

        fun noteFocus(label: String, gain: Float) {
            focusLabel = label
            playbackGain = gain
        }

        fun noteGain(gain: Float) { playbackGain = gain }

        fun requestUserFocus(): Boolean {
            val player = live?.get() ?: return false
            player.requestFocus()
            return player.focus != null && player.focusState == android.media.AudioManager.AUDIOFOCUS_GAIN
        }

        fun voiceOwnsFocus(): Boolean = live?.get()?.let {
            it.pausedForAssistant || synchronized(it.duckLock) { it.voiceDuck } ||
                VoiceRouter.voiceFocusActive || CarPlayActivity.nowPlaying.phoneAction() != null
        } ?: VoiceRouter.voiceFocusActive

        /** Stream restarts must not reclaim a permanent loss without driver intent. */
        @Volatile var permanentFocusLoss = false
            private set

        fun clearPermanentLoss() { permanentFocusLoss = false }

        fun settingsFocusLine(): String =
            "focus while settings is in front: focus=$focusLabel gain=$playbackGain"

        /** Never re-attempt configure per ADTS frame — that drains the codec pool in seconds. */
        const val CONFIGURE_RETRY_MS = 5_000L
        /** 0.2, not 0.8: "duck by 20%" is ~2 dB and was reported by users as "does not duck at all". */
        const val DUCK_GAIN = 0.2f
        /**
         * Media AudioTrack depth, in audio time. See [buildTrack] for what it buys and what it costs.
         *
         * Why a time and not a multiple of `getMinBufferSize`: this unit's `mixport_bus0_media_out`
         * is `AUDIO_OUTPUT_FLAG_PRIMARY` only — there is no DEEP_BUFFER mixPort and no
         * COMPRESS_OFFLOAD anywhere in its `audio_policy_configuration.xml` — so this buffer is the
         * ENTIRE cushion between the phone's delivery jitter and the DAC. `getMinBufferSize` is a HAL
         * period multiple (~40–80 ms here) and knows nothing about the source.
         *
         * Why 750 ms: the phone paces media at roughly realtime with gaps (the 2026-09-09 capture
         * shows the second stream arriving at ~1.9 s of audio per 2.07 s of wall clock — no pre-roll
         * burst), so the phone's lead over the DAC at stream start is exactly this depth, and the
         * ONLY way that lead grows afterwards is an audible underrun of the size of the gap that beat
         * it. The old `maxOf(minBuf, 8192) * 2` (85–160 ms) took 5 underruns in the first 9 s to grow
         * a lead that covered the gaps. 750 ms is ExoPlayer `DefaultAudioSink`'s upper clamp and the
         * value `carlink_native_personal` settled on for the same stream; it has margin over the
         * ~200 ms nominal gap for Wi-Fi jitter in a moving truck. Tune DOWN from here if the truck
         * shows 0 underruns with margin to spare — every millisecond here is first-sound delay on
         * each stream start and stale audio on each track skip (see [buildTrack]).
         */
        const val TRACK_BUFFER_MS = 750L
        /** [SessionTrace] name for "this media stream produced decoded PCM". Armed in [onStreamStart]
         *  when the phone SETUPs a media stream; `av/`-scoped so `CarPlayActivity.stopSession` can
         *  drop it when the AirPlay session ends. */
        const val EXPECT_FIRST_PCM = "av/media-first-pcm"
        /**
         * Budget from media-stream SETUP to the first decoded output buffer of that stream.
         * The :9002 pipe opens once per lane generation and can sit idle for tens of seconds
         * before any phone, so the budget must not start at the pipe. Measured on 2026-09-09:
         * `audio seam connected` 22:55:30.365 → `configured AAC-LC` .415 → `FIRST AUDIO
         * FRAME PLAYED` .541 — **176 ms** after a live stream's first ADTS frame. A stream with
         * no PCM within 3 s of its SETUP is a decoder that did not configure or is producing
         * nothing. Met on ANY output buffer, played or discarded: whether the track is paused
         * for Siri is a separate, already-logged state and must not turn this into a false
         * alarm (the second stream 102 of that session started 5.1 s into a hold).
         */
        const val FIRST_PCM_MS = 3_000L
        /**
         * Net underruns a session may show before the summary is a `W`. Two, not zero, because two
         * episodes are structural and inaudible: the fill timeout of the first stream can land AFTER
         * the baseline is taken at the first played frame, and a stream the PHONE ends while the
         * track is playing (driver taps pause) drains the buffer into one underrun episode of
         * silence-after-silence. Anything beyond that is an audible gap.
         */
        const val UNDERRUN_TOLERANCE = 2
        /** [SessionTrace.Board] entries. */
        const val BOARD_TRACK = "media-track"
        const val BOARD_FOCUS = "media-focus"
    }

    @Volatile private var focus: android.media.AudioFocusRequest? = null
    /**
     * Set under `this` by a permanent LOSS, which must not abandon inside the callback.
     * [requestFocus] and [abandonFocus] abandon it later, outside the callback and outside `this`.
     */
    private var droppedRequest: android.media.AudioFocusRequest? = null
    /**
     * Ordering stamp between a focus GRANT and the callbacks that follow it. [requestFocus] bumps
     * [focusRequestSeq] under `this` before its binder call; [focusListener] copies it into
     * [focusCallbackSeq] under `this` on every callback. So when the GRANTED bookkeeping runs and
     * sees `focusCallbackSeq >= seq`, a callback for THIS request has already landed and is newer
     * than the grant — its hold and duck stand, and the grant must not overwrite them with GAIN.
     * Without it the consume thread could clear `pausedForFocus` and `play()` after the main looper
     * had already paused for a LOSS_TRANSIENT. Both are read and written only under `this`.
     */
    private var focusRequestSeq = 0
    private var focusCallbackSeq = -1
    @Volatile private var pausedForAssistant = false
    /**
     * No longer set by focus changes. A focus LOSS used to pause here and then abandon the request,
     * which on the Equinox landed ~80 ms after every media SETUP and made the track inaudible.
     * Focus now only changes [setFocusGain]. The flag stays so a Siri hold and a stale focus hold
     * cannot mask each other if a future path sets it again.
     */
    @Volatile private var pausedForFocus = false
    /**
     * Bluetooth route. The track is built stopped and [applyPauseState] keeps it there, so a
     * silent USAGE_MEDIA player does not pull the volume knob. Cleared when the route returns
     * to Adapter, before the next focus request restores the gain.
     */
    @Volatile private var pausedForRoute = false
    /** Last focus state seen, so every transition logs old -> new and a wrong mapping is diagnosable
     *  from a capture alone. Written only under `this` (the listener and [requestFocus]), because
     *  [requestFocus] decides from it whether a callback beat the grant (see [focusRequestSeq]). */
    @Volatile private var focusState = android.media.AudioManager.AUDIOFOCUS_GAIN

    /**
     * Pause playback outright while Siri speaks, instead of only ducking.
     *
     * Ducking is not enough for the head unit's volume knob: AAOS chooses the knob's target from
     * *active players*, a ducked track is still active, and MUSIC outranks VOICE_COMMAND in this
     * unit's priority list — so the knob showed "Audio" even mid-Siri. Pausing removes MUSIC from the
     * active set and lets the voice group win. See VoiceRouter's class docs for the decompiled detail.
     *
     * `pause()` without `flush()`: the PCM already in the track survives, so resume plays it out
     * before anything new. CORRECTED 2026-09-10 — this used to claim the consume loop's writes "block
     * harmlessly until we resume". They do not block at all: `AudioTrack.write` goes NON-blocking on
     * a paused track and returns 0 or a short count at once, so everything the phone delivers during
     * the hold is decoded and thrown away (counted in [framesDiscardedPaused]). What the driver hears
     * on resume is up to [TRACK_BUFFER_MS] of pre-hold audio, then whatever the phone sends AFTER the
     * hold — the audio sent during it is gone. That is the right trade (the phone's playhead has
     * moved on; queueing would replay the hold's length), but it is not "continues where it left
     * off", and the consume thread is parked in the seam `read()`, never in `write()`, while held.
     */
    @Synchronized
    fun setAssistantSpeaking(speaking: Boolean) {
        if (pausedForAssistant == speaking) return
        pausedForAssistant = speaking
        applyPauseState("the assistant")
    }

    /**
     * The single place the track's play/pause state is derived: it plays only when NEITHER hold is
     * set, so the assistant and focus resume paths cannot mask each other.
     *
     * SYNCHRONIZED with the flag writes, and that pairing is the point — reading a flag and acting on
     * it is a check-then-act across two threads. The assistant edge runs on `cp-voice-sweep` and the
     * focus callback on the main looper, and once the ASSISTANT idle window was shortened to just past
     * ASSISTANT_HOLD_MS those two edges land ~1 s apart instead of ~12 s. Interleaved, the sweep thread
     * could clear `pausedForAssistant`, read `(false, true)` and be about to pause, while the looper
     * clears `pausedForFocus`, reads `(false, false)` and plays — leaving the stale pause to land last,
     * with a paused track, both flags false, and nothing scheduled to re-evaluate until the next Siri
     * turn. `AudioTrack.play`/`pause` are cheap, so holding the lock across them costs nothing.
     *
     * The log names the TRIGGER, not the hold that won; both are printed so a pause attributed to the
     * assistant while focus is the real cause can no longer be misread (device log 2026-09-08 showed
     * "assistant done — media resumes" and "media paused for the assistant" in the same millisecond).
     *
     * MUST be called with `this` held. Every caller is: [setAssistantSpeaking] (`@Synchronized`),
     * [focusListener] and the GRANTED block of [requestFocus]. A focus callback used to pause the track
     * from a different thread than the assistant sweep; both still share this function so a Siri hold
     * and any future focus hold cannot mask each other.
     *
     * The `play()` branch is gated on [running]: after [stop] has paused and flushed the track, a
     * late AUDIOFOCUS_GAIN or assistant-done edge must not put a discarded player's track back into
     * AAOS's active set — [stop] has already abandoned focus, so the volume knob would follow a track
     * nothing is feeding until the consume thread's [releaseAv] catches up.
     */
    private fun applyPauseState(reason: String) {
        val t = track ?: return
        val held = pausedForAssistant || pausedForFocus || pausedForRoute
        runCatching {
            if (held) {
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.pause()
                log.i("media paused for $reason (assistant=$pausedForAssistant focus=$pausedForFocus route=$pausedForRoute)")
                SessionTrace.Board.up(BOARD_TRACK, trackDetail(t, "PAUSED for $reason"))
            } else if (!running.get()) {
                log.i("$reason would resume media, but stop() has run — leaving the track paused")
            } else {
                t.play(); log.i("media resumed after $reason")
                SessionTrace.Board.up(BOARD_TRACK, trackDetail(t, "PLAYING"))
            }
        }.onFailure { log.w("$reason pause/resume: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /** One line of standing state for the [SessionTrace.Board]: format, real depth, play state. */
    private fun trackDetail(t: AudioTrack, state: String): String = runCatching {
        val ms = t.bufferSizeInFrames.toLong() * 1000 / t.sampleRate
        "${t.sampleRate}Hz ${t.channelCount}ch ${ms}ms $state"
    }.getOrElse { "(track unreadable) $state" }

    /** Underruns net of the fill baseline; see [underrunBaseline] and [UNDERRUN_TOLERANCE]. */
    private fun netUnderruns(u: Int): Int = if (u < 0) 0 else (u - underrunBaseline.coerceAtLeast(0)).coerceAtLeast(0)

    fun start() {
        configureFailedAt = 0L
        running.set(true)
        permanentFocusLoss = false
        Companion.live = WeakReference(this)
        if (wasidremin.gmccpa.AudioRoute.bluetooth) {
            setFocusGain(0f)
            synchronized(this) { pausedForRoute = true }
            log.i("audio source Bluetooth — local media muted, focus not taken, track not primed")
            return
        }
        // Focus is requested from [onStreamStart] when a media stream is SET UP, not here
        // and not when the :9002 pipe connects. Asking at lane-arm time raced the preparing
        // signal and left FM as the source.
        synchronized(this) { pausedForRoute = false }
        CarPlayMediaBrowserService.claimCarSource()
        log.i("audio source Adapter — focus waits for the media stream")
    }

    /**
     * Adapter plays through this track and holds media focus. Bluetooth mutes the track and
     * drops focus so the car stereo can stay on the phone.
     */
    private fun applyAudioRoute() {
        if (!running.get()) return
        if (wasidremin.gmccpa.AudioRoute.bluetooth) {
            abandonFocus("audio source Bluetooth — car stereo plays the phone")
            setFocusGain(0f)
            synchronized(this) {
                pausedForRoute = true
                applyPauseState("audio source Bluetooth")
            }
            log.i("audio source Bluetooth — local media muted, track held")
        } else {
            // Gain stays where it is until GRANTED. Unmuting first plays over whoever holds focus.
            synchronized(this) {
                val held = pausedForRoute
                pausedForRoute = false
                if (held) applyPauseState("audio source Adapter")
            }
            requestFocus()
            CarPlayMediaBrowserService.claimCarSource()
            log.i("audio source Adapter — media focus requested")
        }
    }

    /**
     * Take permanent media focus. Idempotent while [focus] is already held.
     * [onStreamStart] calls this when a media stream is SET UP and focus is not already
     * GAIN. [start] does not.
     *
     * A LOSS_TRANSIENT keeps the request so Siri or a call can hand it back. A permanent
     * LOSS clears it; only explicit user PLAY may reclaim a permanent loss. Subsequent
     * stream starts do not fight the new owner by asking again.
     *
     * # Two windows closed 2026-09-10 (both were in the build on the truck)
     *
     * **Grant vs. callback.** The bookkeeping after GRANTED (`focus`, `focusState`, the
     * `pausedForFocus` hold and its `play()`) runs in ONE `synchronized(this)` block, and it defers to
     * any callback that has already landed for this request ([focusRequestSeq]). The old code wrote
     * `pausedForFocus = false` bare and left the old reclaim path to `applyPauseState` bare; the looper's
     * LOSS_TRANSIENT could pause in between and the consume thread's `play()` landed last. The
     * remaining orderings are all consistent: a callback that lands AFTER this block is newer and
     * simply wins; one that landed BEFORE it is detected by the stamp. A LOSS_TRANSIENT that
     * lands first is kept — the listener has already applied its gain — so a later GAIN still
     * reaches this request. A permanent LOSS that lands first is abandoned with the gain left
     * at 0. A stop() that raced the grant abandons it too.
     *
     * **Grant vs. teardown.** [stop] sets `running=false` under `this` and then abandons. A request
     * that was in flight when it did is refused before the binder call, or abandoned at once after it if `running` went
     * false while it was out — because `running.set(false)` and this block share the monitor, either
     * the grant is cached before [stop] runs (and its [abandonFocus] releases it) or this block sees
     * `running == false`. A player that [CarPlayActivity] has already discarded must not end up
     * holding `AUDIOFOCUS_GAIN` with a live listener: AAOS returns focus to the TOP of its stack, and
     * a zombie on top would mean the next real player never gets its GAIN back.
     *
     * The focus-duck clear that used to live here moved into [abandonFocus]. Lock order: [setFocusGain]
     * takes `duckLock`, so it is never called under `this` — see [publishTrack].
     */
    private fun requestFocus() {
        releaseDroppedRequest()
        val mgr = am ?: run { log.w("no AudioManager — media will not hold focus; the volume knob may stick on Phone/Siri"); return }
        val seq = synchronized(this) {
            if (focus != null) return
            if (!running.get()) { log.i("media focus not re-requested — stop() has run"); return }
            ++focusRequestSeq
        }
        log.i("media focus requested t=${android.os.SystemClock.elapsedRealtime()}")
        runCatching {
            val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                // We already duck in software from VoiceRouter, and CarPlay expects the phone to remain
                // the mixing authority — so do not let the system pause us behind our back.
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(focusListener)
                .build()
            val r = mgr.requestAudioFocus(req)
            // Cache ONLY a request that actually took. Caching on AUDIOFOCUS_REQUEST_FAILED made the
            // `focus != null` guard above permanent — no later [onStreamStart] ever retried, and abandonFocus()
            // then abandoned a request we never held.
            // GRANTED only. DELAYED cannot occur — the builder never calls setAcceptsDelayedFocusGain —
            // and treating it as held would be wrong anyway: a DELAYED grant means focus is NOT yet
            // held, so clearing pausedForFocus and unducking on it would play over the current holder.
            if (r != android.media.AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                // E, not W: with no resting owner AAOS has nothing to hand focus back to after Siri or
                // a call, so the knob sticks on Phone/Siri for the session. The next [onStreamStart]
                // asks again. A permanent LOSS drops the cached request so that ask is not blocked.
                log.e("media audio focus REQUEST_FAILED (result=$r) — not cached; the next stream asks again")
                // note(), not failed(): the E above is the severity; a second E would double-count.
                SessionTrace.Board.note(BOARD_FOCUS, "FAILED (AAOS refused AUDIOFOCUS_GAIN result=$r — no resting owner, the volume knob can stick on Phone/Siri)")
                return
            }
            // Non-null means "granted, but do not keep it": the reason is logged and the request is
            // abandoned OUTSIDE the monitor (a binder call, and nothing here may nest a lock).
            var orphanReason: String? = null
            var restoreGain = false
            synchronized(this) {
                val landed = focusCallbackSeq >= seq
                when {
                    !running.get() -> orphanReason = "stop() ran while the request was in flight"
                    landed -> {
                        // Newer than the grant: its hold and duck are already applied and stand.
                        // A permanent LOSS that won the race must not be cached. On AOSP and the
                        // AAOS car stack that LOSS already removed us, and a cached request makes
                        // the `focus != null` guard above refuse every later stream.
                        if (focusState == android.media.AudioManager.AUDIOFOCUS_LOSS) {
                            orphanReason = "permanent LOSS landed before the grant was cached"
                        } else {
                            focus = req
                            log.i("media audio focus: GRANTED t=${android.os.SystemClock.elapsedRealtime()}, but ${focusName(focusState)} landed first " +
                                  "for this request — keeping its hold (paused=$pausedForFocus)")
                        }
                    }
                    else -> {
                        focus = req
                        focusState = android.media.AudioManager.AUDIOFOCUS_GAIN
                        restoreGain = true
                        if (pausedForFocus) { pausedForFocus = false; applyPauseState("focus regained") }
                        log.i("media audio focus: GRANTED t=${android.os.SystemClock.elapsedRealtime()}")
                    }
                }
            }
            if (restoreGain) setFocusGain(1f)
            orphanReason?.let { why ->
                runCatching { mgr.abandonAudioFocusRequest(req) }   // deliberate: discarding a request we will not keep
                log.w("media audio focus: GRANTED but abandoned at once — $why")
            }
            if (orphanReason == null) {
                CarPlayMediaBrowserService.noteArbitration("focus GRANTED")
                SessionTrace.Board.up(BOARD_FOCUS, "${focusName(focusState)} — AUDIOFOCUS_GAIN held (USAGE_MEDIA)")
            }
        }.onFailure { log.w("media focus request failed: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /**
     * LOSS and LOSS_TRANSIENT mute. CAN_DUCK uses [DUCK_GAIN]. GAIN restores full level.
     * The track stays in PLAY.
     *
     * A permanent LOSS drops the cached request and leaves the gain at 0. On AOSP and the
     * AAOS car stack that LOSS already removed this app from the focus stack, so keeping the
     * [AudioFocusRequest] made [requestFocus] return at `focus != null` for the rest of the
     * session — the "request kept" line was playback with no focus. Explicit user PLAY
     * is now what asks again after permanent loss. Asking again inside this listener is the `4.0+mirror` fight (pid 1173
     * abandoned and re-requested, then the phone tore stream 102 down after 630 frames).
     *
     * LOSS_TRANSIENT keeps the request so the later GAIN unmutes. Siri still pauses the
     * track through [setAssistantSpeaking]. [setFocusGain] takes `duckLock` and stays
     * outside `this` (see [publishTrack]). This callback does not abandon and does not
     * request. The media service handles phone pause/resume outside this player's monitor.
     */
    private val focusListener = android.media.AudioManager.OnAudioFocusChangeListener { change ->
        val voice = voiceOwnsFocus()
        if (change == android.media.AudioManager.AUDIOFOCUS_LOSS && !voice) permanentFocusLoss = true
        val gain = when (change) {
            android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> DUCK_GAIN
            android.media.AudioManager.AUDIOFOCUS_LOSS,
            android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> 0f
            else -> 1f
        }
        setFocusGain(gain)
        val label = synchronized(this@AacPlayer) {
            focusCallbackSeq = focusRequestSeq
            val permanent = change == android.media.AudioManager.AUDIOFOCUS_LOSS
            if (permanent) {
                if (focus != null) droppedRequest = focus
                focus = null
                log.i("media focus LOSS — request cleared; waiting for user play")
                SessionTrace.Board.up(BOARD_FOCUS, "LOSS — request cleared, playback gain $gain (user play required)")
            } else {
                log.i("media focus ${focusName(focusState)} -> ${focusName(change)} (playback gain $gain, track stays in PLAY, request kept)")
                SessionTrace.Board.up(BOARD_FOCUS, "${focusName(change)} — request kept, playback gain $gain (USAGE_MEDIA)")
            }
            focusState = change
            if (permanent) "LOSS" else focusName(change)
        }
        CarPlayMediaBrowserService.noteArbitration("focus $label")
        FocusForensics.snapshot("focus $label", if (gain == 0f) 1_000L else 0L)
        noteFocus(label, gain)
        CarPlayMediaBrowserService.onMediaFocus(change, voice)
        if (wasidremin.gmccpa.DisplayPrefs.holdLauncher) {
            log.i("focus while settings is in front: focus=$label gain=$gain")
        }
    }

    private fun focusName(c: Int) = when (c) {
        android.media.AudioManager.AUDIOFOCUS_GAIN -> "GAIN"
        android.media.AudioManager.AUDIOFOCUS_LOSS -> "LOSS"
        android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> "LOSS_TRANSIENT"
        android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> "LOSS_TRANSIENT_CAN_DUCK"
        else -> "state=$c"
    }

    /**
     * Abandon the request a permanent LOSS already cleared. Not called from the focus callback.
     * Does not touch the gain. The binder call stays outside `this`.
     */
    private fun releaseDroppedRequest() {
        val req = synchronized(this) {
            val held = droppedRequest
            droppedRequest = null
            held
        } ?: return
        am?.let { mgr -> runCatching { mgr.abandonAudioFocusRequest(req) } }
        log.i("media focus — abandoned the request a permanent LOSS had cleared")
    }

    /** Release focus on teardown, and clear the focus-derived gain so a discarded player is not left
     *  at 0. Takes `duckLock` via [setFocusGain] — never call this under `this`. Caller: [stop]
     *  and the Bluetooth route. A focus LOSS only nulls [focus]; this also drops [droppedRequest]. */
    private fun abandonFocus(why: String) {
        val (held, extra) = synchronized(this) {
            val h = focus
            val d = droppedRequest
            focus = null
            droppedRequest = null
            h to d
        }
        // deliberate: abandoning a request AAOS may already have dropped; nothing to do if it throws.
        am?.let { mgr ->
            held?.let { runCatching { mgr.abandonAudioFocusRequest(it) } }
            if (extra != null && extra !== held) runCatching { mgr.abandonAudioFocusRequest(extra) }
        }
        setFocusGain(1f)
        SessionTrace.Board.down(BOARD_FOCUS, why)
    }

    /**
     * One focus request per media stream, and only when focus is not already held at GAIN.
     * Matches the original app's request on every `AUDIO_MEDIA_START`. Does not retry on a timer.
     *
     * Also arms [EXPECT_FIRST_PCM]. The budget starts at this SETUP, not at the :9002 pipe,
     * which opens once per lane generation and can sit idle before any phone.
     *
     * [duckGain] is read under [duckLock]. This method does not hold `this` across that read,
     * and it does not call [setFocusGain] or [abandonFocus] while holding `this`.
     */
    fun onStreamStart(scid: Long) {
        mediaScid = scid
        lastPlayedAtMs = 0L   // a pause/restart is not a delivery gap
        warnedGain0 = false
        firstPcmThisConn = false
        SessionTrace.expect(EXPECT_FIRST_PCM, FIRST_PCM_MS,
            "media stream scid=$scid SETUP, so the budget starts here and the AAC-LC decoder " +
            "should emit PCM within 3s (176ms after a live stream's first ADTS frame on 2026-09-09)")
        val gain = synchronized(duckLock) { duckGain }
        val held = focus != null
        val state = focusState
        log.i("stream start scid=$scid — focus=${focusName(state)} held=$held gain=$gain")
        if (wasidremin.gmccpa.AudioRoute.bluetooth) {
            log.i("stream start scid=$scid — Bluetooth route, focus not requested")
            return
        }
        if (permanentFocusLoss) {
            log.i("stream start — permanent focus loss; waiting for user play")
            return
        }
        if (held && state == android.media.AudioManager.AUDIOFOCUS_GAIN) return
        requestFocus()
    }

    /**
     * Build the [AudioTrack] before any audio arrives, so the first ADTS frame is decoded straight
     * into a track that is already playing.
     *
     * Safe to do speculatively because the format is not a guess: CarPlay's audio ceiling is a
     * WIRE-FORMAT limit of stereo AAC-LC 48 kHz (`kAirPlayAudioFormat_*` has no entry above 2
     * channels), the SETUP dict negotiates exactly that, and every output thread on this head unit
     * reports 48 kHz stereo. The decoder is deliberately NOT pre-configured — [configure] still
     * builds it from the first frame's own ADTS header, so a surprise rate still works; it simply
     * reuses this track instead of building one.
     *
     * Measured saving: ~134 ms of the 172 ms seam-connect -> first-audio path (2026-08-12).
     */
    fun prime() {
        if (wasidremin.gmccpa.AudioRoute.bluetooth || pausedForRoute) {
            log.i("prime skipped — Bluetooth route, no USAGE_MEDIA track")
            return
        }
        if (track != null) return
        // Goes through [publishTrack] like every other builder. Today this path cannot race a hold or
        // a duck edge by construction — prime() runs on the main looper before VoiceRouter exists and
        // before any focus request is made — so the helper is here for a later reordering, not for a
        // defect this path has.
        runCatching { buildTrack(cfgRate, cfgChannels) }
            .onSuccess { publishTrack(it); log.i("primed AudioTrack ${cfgRate}Hz ${cfgChannels}ch — waiting for the stream") }
            .onFailure { log.w("prime failed (harmless; configure will build one): ${it.message}") }
    }

    /**
     * Duck the media track. Only MEDIA is ever ducked — every other purpose plays at unity — and the
     * effective gain is min(voice gain, focus gain). Voice is 1 or [DUCK_GAIN]. Focus is 1, [DUCK_GAIN]
     * (CAN_DUCK), or 0 (LOSS and LOSS_TRANSIENT — silence, track still playing).
     *
     * Two sources, two entry points, because two independent things legitimately ask and a caller
     * must not be able to clear the other one's duck: VoiceRouter's energy gate ([setVoiceDucked] — a
     * nav prompt or Siri turn is audibly loud on the voice track) and this player's own focus listener
     * ([setFocusGain]). Until 2026-09-09 both wrote one shared boolean, last writer wins.
     *
     * Each entry point is idempotent per SOURCE (VoiceRouter re-asserts `onDuck(false)` at 1 Hz from
     * its idle sweep), and a source edge that does not change the effective gain — the other source
     * still holds — is logged once, not applied, so a capture shows which source is holding the duck.
     */
    fun setVoiceDucked(ducked: Boolean) {
        synchronized(duckLock) {
            if (voiceDuck == ducked) return
            voiceDuck = ducked
            pushGain("VOICE")
        }
    }

    /** Focus contribution to the media volume. 1, [DUCK_GAIN], or 0. Combined with the voice duck by min(). */
    fun setFocusGain(gain: Float) {
        synchronized(duckLock) {
            val g = gain.coerceIn(0f, 1f)
            if (focusGain == g) return
            focusGain = g
            pushGain("FOCUS")
        }
    }

    /** Caller holds [duckLock]. */
    private fun pushGain(source: String) {
        val voice = if (voiceDuck) DUCK_GAIN else 1.0f
        val g = minOf(voice, focusGain)
        noteGain(g)
        if (g == duckGain) {
            log.i("media level: $source, gain stays $g (voice=$voiceDuck focus=$focusGain)")
            return
        }
        duckGain = g
        // A refused setVolume used to be swallowed while the next line claimed the duck was
        // applied — media at full gain over Siri, with a log saying otherwise. Per edge, not per
        // frame, so a W here is cheap.
        runCatching { track?.setVolume(g) }
            .onFailure { log.w("setVolume($g) refused: ${it.javaClass.simpleName}: ${it.message} — the level below was NOT applied") }
        log.i("media gain $g by $source (voice=$voiceDuck focus=$focusGain)")
    }

    /** Re-assert the current gain onto a freshly built track. Without this a track created while a
     *  duck was in flight starts at unity and the duck is silently lost. Reads the EFFECTIVE gain,
     *  under the same lock, so it is the min() of both sources at that instant. */
    private fun applyGain(t: AudioTrack) {
        synchronized(duckLock) {
            runCatching { t.setVolume(duckGain) }
                .onFailure { log.w("re-asserting gain $duckGain on a new track refused: ${it.message} — it plays at unity") }
        }
    }

    private val duckLock = Any()
    // All three are written only under duckLock — and READ only under it too ([pushGain],
    // [applyGain]), so none needs @Volatile. duckGain is the min() of the two source flags and
    // is the ONLY value ever pushed to a track.
    private var voiceDuck = false
    /** 1 on GAIN, [DUCK_GAIN] on CAN_DUCK, 0 on LOSS and LOSS_TRANSIENT. */
    private var focusGain = 1.0f
    private var duckGain = 1.0f

    /** The ONLY way a built track becomes [track]. Publish FIRST, then re-derive gain and hold state
     *  from the shared flags: an edge that landed before the publish saw `track == null` and pushed
     *  nothing, so the re-derivation picks it up; an edge after the publish pushes to the live track
     *  itself. Deriving BEFORE publishing (buildTrack used to) lost any edge in between — for gain a
     *  stale volume, for the hold a track paused by the builder while a concurrent AUDIOFOCUS_GAIN
     *  ran [applyPauseState], hit `track ?: return`, and left it paused with both flags false.
     *
     *  Lock order: `duckLock` (inside [applyGain]) is released before `this` is taken; the two are
     *  never nested, here or anywhere else. Callers ([prime], [configure], the [feed] rebuild) hold
     *  neither. The full list of `duckLock` takers is [setVoiceDucked], [setFocusGain], [pushGain],
     *  [applyGain] and [abandonFocus]; none is called under `this`, and [requestFocus]'s and
     *  [focusListener]'s `this` blocks call none of them. No `else t.play()`: [buildTrack] already called `play()`, and an else here would
     *  resume a track [stop] deliberately paused. */
    private fun publishTrack(t: AudioTrack) {
        track = t
        applyGain(t)                                      // duckLock, released before the next line
        var state = "PLAYING"
        synchronized(this) {                              // same monitor as the flag writers
            if (pausedForAssistant || pausedForFocus || pausedForRoute) {
                if (t.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    runCatching { t.pause() }
                        .onFailure { log.w("new track pause() refused: ${it.message} — it is PLAYING through a hold") }
                }
                log.i("new track starts paused (assistant=$pausedForAssistant focus=$pausedForFocus route=$pausedForRoute)")
                state = "PAUSED (assistant=$pausedForAssistant focus=$pausedForFocus route=$pausedForRoute)"
            }
        }
        SessionTrace.Board.up(BOARD_TRACK, trackDetail(t, state))
    }

    /**
     * Flag-only teardown, plus the one cross-thread call audio genuinely needs.
     *
     * It releases NOTHING: [consume] owns both resources and releases them on its own thread. Releasing
     * a MediaCodec from here races a live `feed()` — best case a message-less IllegalStateException,
     * worst case a native crash, since `release()` unmaps the direct input ByteBuffer `feed()` may be
     * writing into. And nulling the fields here is exactly what let the still-running loop observe
     * `codec == null` and rebuild a codec + playing track that nothing would ever free.
     *
     * `pause()`+`flush()` ARE safe cross-thread (AudioTrack is thread-safe for these) and are the audio
     * analogue of the caller closing the socket: a socket close unblocks a consume thread parked in
     * `read()`, but never one parked in the blocking `write()`. `pause()` interrupts the ONE write that
     * may be in flight (native `AudioTrack::pause` -> `proxy->interrupt()`, the write returns short);
     * `flush()` then drops queued PCM so nothing plays out after stop. CORRECTED 2026-09-10: this used
     * to model the consume thread as parked in `write()` for as long as the track stayed paused. It
     * never is — once paused, every later `write` returns short at once instead of parking (see
     * [framesDiscardedPaused]), and the loop leaves on its next `running` check in [processAdts].
     * The pause is still required for the in-flight write; it is just not a standing property.
     *
     * Silence the track BEFORE abandoning focus — the same order as `VoiceRouter.Sink.release()`
     * (pause → flush → stop → release, then abandon). AAOS hands focus to the next owner the moment we
     * abandon; until 2026-09-09 that came first, so for the window before `pause()` landed we were
     * still writing PCM at full gain while another app had already been told it owned focus.
     *
     * `running=false` is written under `this` so that [requestFocus]'s GRANTED block, which reads it
     * under the same monitor, cannot cache a grant after this has decided there is nothing to
     * abandon (see the "grant vs. teardown" window on [requestFocus]). [abandonFocus] itself stays
     * outside the monitor — it takes `duckLock`, which is never nested with `this`.
     *
     * The summary is JUDGED: `E` if any decoded PCM reached no live track ([framesDroppedNoTrack] —
     * that is silent media), `W` if underruns net of the fill baseline exceed [UNDERRUN_TOLERANCE]
     * (audible gaps), `I` only when clean. [framesDiscardedPaused] is NOT a fault and never lifts the
     * severity — it is the Siri hold working as designed. [why] is the caller's reason.
     */
    fun stop(why: String) {
        val hadConsumer = consumeStarted
        // Sample before the release below nulls the track; -1 means "no track to ask".
        val underruns = runCatching { track?.underrunCount }.getOrNull() ?: -1
        synchronized(this) { running.set(false) }
        if (Companion.live?.get() === this) Companion.live = null
        // deliberate: silencing a track we are discarding; the consume thread's releaseAv() owns the rest.
        runCatching { track?.pause() }
        runCatching { track?.flush() }
        // If consume() never ran, nothing else will EVER release the primed track: releaseAv() is
        // reachable only from the consume thread. That happens on every path where :9002 never
        // connected — a bind failure, or a session torn down before the producer dialled — and
        // AudioTrack instances come from a small global pool, so a retry loop exhausts it and every
        // later build() in the process throws.
        if (!hadConsumer) {
            val t = track; track = null
            runCatching { t?.stop() }; runCatching { t?.release() }   // deliberate: teardown
            log.i("released the primed track (the media seam never connected)")
        }
        // Last, once no track of ours is still playing (or, with a consumer, is paused and flushed —
        // its release follows on the consume thread, which `running=false` has already told to stop
        // writing).
        abandonFocus("stopped — $why")
        val dropped = framesDroppedNoTrack.get()
        val inputDropped = framesDroppedNoInput.get()
        val net = netUnderruns(underruns)
        val muted = framesPlayedMuted.get()
        val msg = "stopping ($why) — ${framesDecoded.get()} frames played, ${framesDiscardedPaused.get()} discarded " +
                  "(paused), $dropped dropped (no track), $inputDropped dropped (no input buffer), " +
                  "$muted played at gain 0, $underruns underruns ($net net of the fill baseline), ${bytesIn.get()} bytes"
        when {
            dropped > 0 -> log.e("$msg — decoded media reached NO live track: that was silent media")
            inputDropped > 0 -> log.w("$msg — AAC input frames were dropped before the decoder")
            net > UNDERRUN_TOLERANCE -> log.w("$msg — each net underrun is an audible gap unless it coincides with a `[rust] stream 102 ended`")
            else -> log.i(msg)
        }
        SessionTrace.Board.down(BOARD_TRACK, "stopped — $why")
    }

    /** Set on the consume thread's entry; read by [stop] to decide whether the primed track has an owner. */
    @Volatile private var consumeStarted = false

    /**
     * Consume ADTS off the seam until it closes. Blocking; call on its own thread.
     *
     * Does not request focus and does not arm [EXPECT_FIRST_PCM]. Both happen in [onStreamStart],
     * once per media stream. The :9002 pipe opens once per lane generation, long before any phone,
     * so doing either here fired a false first-PCM miss and never asked for focus again after a LOSS.
     * The wired path calls [onStreamStart] itself: each :9002 accept there is one stream.
     */
    fun consume(ins: InputStream) {
        consumeStarted = true
        var storage = ByteArray(64 * 1024)
        var start = 0
        var end = 0
        try {
            while (running.get()) {
                if (end == storage.size) {
                    val pending = end - start
                    if (start > 0) {
                        System.arraycopy(storage, start, storage, 0, pending)
                        start = 0
                        end = pending
                    }
                    if (end == storage.size) {
                        val grown = ByteArray(storage.size * 2)
                        System.arraycopy(storage, 0, grown, 0, end)
                        storage = grown
                    }
                }
                // A SocketException here during teardown is the caller's deliberate close, not a fault.
                val n = try { ins.read(storage, end, storage.size - end) } catch (e: Exception) {
                    if (running.get()) log.e("read: ${e.message}"); break
                }
                if (n <= 0) break
                bytesIn.addAndGet(n.toLong())
                end += n
                val used = processAdts(storage, start, end)
                start += used
                if (start == end) {
                    start = 0
                    end = 0
                }
            }
        } finally {
            releaseAv()
            if (!firstPcmThisConn) {
                SessionTrace.cancel(EXPECT_FIRST_PCM,
                    if (running.get()) "the producer dropped the media connection first" else "player stopped")
            }
            if (running.get()) {
                // Mid-session drop: the track went with the codec and both rebuild on the re-dial.
                SessionTrace.Board.down(BOARD_TRACK, "media seam connection ended — released; rebuilt when the producer re-dials")
            }
            log.i("seam ended — ${framesDecoded.get()} frames decoded")
        }
    }

    /**
     * The ONLY place codec/track are torn down, and only ever on the consume thread.
     *
     * Both fields are nulled: `CarPlayActivity.serve()` calls `consume()` again on this same instance
     * every time the producer re-dials the seam, and a non-null released codec would make the next
     * connection feed a corpse — an exception per frame and permanently dead audio after the first
     * transient reconnect. Each call is independently wrapped: with two resources, a throw releasing
     * the codec must not skip the track. Order per resource is stop-then-release — the authority never
     * bare-releases, and a bare release can click on some HALs.
     */
    private fun releaseAv() {
        // deliberate, all six: teardown of resources being discarded, each wrapped on its own so a
        // throw from one never skips the next (see the KDoc).
        val c = codec; codec = null
        runCatching { c?.stop() }
        runCatching { c?.release() }
        val t = track; track = null
        runCatching { t?.pause() }
        runCatching { t?.flush() }
        runCatching { t?.stop() }
        runCatching { t?.release() }
    }

    /** Walk complete ADTS frames in `data[from, to)`; returns how many bytes from [from] were consumed. */
    private fun processAdts(data: ByteArray, from: Int, to: Int): Int {
        var i = from
        while (i + 7 <= to) {
            // stop() may have run mid-buffer: a full read holds many frames, and continuing to
            // decode+write them into a paused/flushed track is the write-after-stop deadlock. Bail.
            if (!running.get()) return i - from
            if ((data[i].toInt() and 0xFF) != 0xFF || (data[i + 1].toInt() and 0xF0) != 0xF0) { i++; continue }
            val frameLen = ((data[i + 3].toInt() and 0x03) shl 11) or
                           ((data[i + 4].toInt() and 0xFF) shl 3) or
                           ((data[i + 5].toInt() and 0xE0) ushr 5)
            if (frameLen < 7) { i++; continue }
            if (i + frameLen > to) return i - from          // incomplete tail — keep it
            if (codec == null) {
                if (!running.get()) return i - from   // tearing down — don't configure just to release
                val b2 = data[i + 2].toInt() and 0xFF
                val rateIdx = (b2 shr 2) and 0x0F
                val ch = ((b2 and 0x01) shl 2) or ((data[i + 3].toInt() and 0xC0) ushr 6)
                configure(if (rateIdx < rates.size) rates[rateIdx] else 48000, if (ch in 1..8) ch else 2)
            }
            // Strip the 7-byte ADTS header: the codec is configured with csd-0, so it wants raw AAC.
            feed(data, i + 7, frameLen - 7)
            i += frameLen
        }
        return i - from
    }

    /**
     * All-or-nothing. The fields are assigned only once BOTH resources are live, so no path exists
     * where a started codec has no track (the old code assigned `codec` first, so a throw from the
     * AudioTrack builder stranded a started decoder with no track, no retry and no release owner).
     * Failure releases both locals and backs off — without the backoff this retried on every ADTS
     * frame and drained the global codec pool in seconds.
     */
    private fun configure(sampleRate: Int, channels: Int) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (configureFailedAt != 0L && now - configureFailedAt < CONFIGURE_RETRY_MS) return
        var c: MediaCodec? = null
        var t: AudioTrack? = null
        try {
            val fmt = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, channels)
            fmt.setInteger(MediaFormat.KEY_AAC_PROFILE, android.media.MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            // csd-0 for raw AAC: 5 bits objectType(2=LC) | 4 bits rateIdx | 4 bits channelCfg.
            val rateIdx = rates.indexOf(sampleRate).let { if (it < 0) 3 else it }
            val csd = byteArrayOf(
                (((2 shl 3) or (rateIdx shr 1)) and 0xFF).toByte(),
                ((((rateIdx and 1) shl 7) or (channels shl 3)) and 0xFF).toByte()
            )
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(csd))
            c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            c.configure(fmt, null, null, 0)
            c.start()

            // Adopt the primed track when the stream matches what was primed (the normal case);
            // otherwise discard it and build for what actually arrived — a primed track must never
            // silently impose the wrong rate or channel count on the stream.
            val primed = track
            val built: AudioTrack = if (primed != null && sampleRate == cfgRate && channels == cfgChannels) {
                log.i("adopting the primed AudioTrack")
                primed
            } else {
                if (primed != null) {
                    log.i("primed track was ${cfgRate}Hz ${cfgChannels}ch but the stream is " +
                          "${sampleRate}Hz ${channels}ch — rebuilding")
                    track = null
                    runCatching { primed.pause() }; runCatching { primed.flush() }
                    runCatching { primed.stop() }; runCatching { primed.release() }
                }
                buildTrack(sampleRate, channels)
            }
            t = built

            codec = c
            // Idempotent on an adopted primed track: it re-derives the same gain and hold it already has.
            publishTrack(built)
            cfgRate = sampleRate
            cfgChannels = channels
            shaper = wasidremin.gmccpa.sound.ToneShaper(sampleRate, channels)
            loudness.reset()
            configureFailedAt = 0L
            log.i("configured AAC-LC ${sampleRate}Hz ${channels}ch → AudioTrack (USAGE_MEDIA), decoder=${c.name}")
        } catch (e: Throwable) {
            // Throwable, not Exception, for the same reason as HevcRenderer.maybeConfigure: an
            // OutOfMemoryError while the framework allocates codec or track buffers is an Error, and
            // letting it escape strands whatever got built before the throw — before `codec = c` above,
            // the codec only; after it, both fields may point at what this catch releases, so null
            // them too or the next feed() dereferences a released codec/track (self-heals via the
            // resulting IllegalStateException, but there is no reason to leave the dangling reference).
            runCatching { c?.release() }
            runCatching { t?.release() }
            if (codec === c) codec = null
            if (track === t) track = null
            configureFailedAt = now
            log.e("configure failed (retry in ${CONFIGURE_RETRY_MS}ms): ${e.message}")
        }
    }

    /** Track construction, shared by [prime], [configure] and the ERROR_DEAD_OBJECT rebuild in [feed].
     *
     *  Returns an UNPUBLISHED, playing track at unity gain. The caller MUST hand it to [publishTrack];
     *  nothing here reads the duck or hold flags, because doing so before the publish is exactly the
     *  window that lost edges (see [publishTrack]).
     *
     *  # Buffer depth: [TRACK_BUFFER_MS] of audio, floored at 2 × `getMinBufferSize` (2026-09-10)
     *
     *  Was `maxOf(minBuf, 8192) * 2` — 85–160 ms at 48 kHz stereo, rate-blind, and smaller than a
     *  single delivery gap from the phone; the 2026-09-09 truck capture paid 6 underruns for it, 5 of
     *  them in the first 9 s. The reasoning for the number is on the constant. What it COSTS, stated
     *  so nobody "optimises" it back down without re-measuring:
     *
     *  - **First sound waits for a full buffer.** AudioFlinger's `Track::isReady()` refuses to mix a
     *    freshly (re)added `MODE_STREAM` track until `framesReady() >= bufferSizeInFrames` — and
     *    `addTrack_l` resets that FILLING state on EVERY add, including a `play()` after `pause()`
     *    removed the track from the active list. With the phone pacing at realtime, that is
     *    ~[TRACK_BUFFER_MS] of wall clock from the first frame of a stream to the first audible one
     *    (was ~85–160 ms). After a Siri hold the buffer is normally still full from before the
     *    pause, so resume is immediate.
     *  - **A track skip replays what is buffered.** Up to [TRACK_BUFFER_MS] of the old song plays
     *    after the phone has moved on. Nothing upstream flushes on our behalf.
     *  - **One benign `AudioFlinger: BUFFER TIMEOUT: remove(N)` per stream start, followed by
     *    `AudioTrack: restartIfDisabled(...) disabled due to previous underrun, restarting`.** The
     *    mixer gives a filling track ~450 ms on this unit (prime at 22:51:14.443, timeout at
     *    22:51:14.899 in the capture) before parking it; the next `write` restarts it with its
     *    contents intact and the fill continues. That pair is now EXPECTED at every stream start and
     *    is not the underrun it is named after — `underrunCount` at the first played frame is logged
     *    so the two are not confused.
     *
     *  The log line here prints what was asked, what `getMinBufferSize` said, and what
     *  `bufferSizeInFrames` reports was actually granted — the server may round, and a capture must
     *  show the real depth rather than the requested one. */
    private fun buildTrack(sampleRate: Int, channels: Int): AudioTrack {
        val chMask = if (channels >= 2) AudioFormat.CHANNEL_OUT_STEREO else AudioFormat.CHANNEL_OUT_MONO
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, chMask, AudioFormat.ENCODING_PCM_16BIT)
        val frameBytes = 2 * (if (channels >= 2) 2 else 1)
        val wantBytes = (sampleRate.toLong() * TRACK_BUFFER_MS / 1000).toInt() * frameBytes
        // minBuf is negative on ERROR / ERROR_BAD_VALUE; maxOf then simply keeps the time-derived size.
        val bufBytes = maxOf(minBuf * 2, wantBytes)
        fun ms(bytes: Int) = if (bytes <= 0) -1L else bytes.toLong() / frameBytes * 1000 / sampleRate
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(chMask)
                    .build()
            )
            .setBufferSizeInBytes(bufBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
            // `play()` can throw AFTER build() succeeded. `.also { it.play() }` would propagate before
            // the track is ever returned, so the caller's `t` is still null and its `t?.release()`
            // releases nothing — stranding a live native AudioTrack. Release it here, where it is
            // still in hand, then rethrow. (The caller's comment claimed this was handled; it was not.)
            .also { trk ->
                val granted = runCatching { trk.bufferSizeInFrames }.getOrNull() ?: -1
                log.i("AudioTrack ${sampleRate}Hz ${channels}ch buffer: asked $bufBytes B (${ms(bufBytes)} ms), " +
                      "granted $granted frames (${if (granted > 0) granted.toLong() * 1000 / sampleRate else -1} ms), " +
                      "getMinBufferSize=$minBuf B (${ms(minBuf)} ms)")
                if (pausedForRoute) {
                    log.i("AudioTrack left stopped — Bluetooth route holds it")
                } else {
                    try { trk.play() } catch (e: Throwable) { runCatching { trk.release() }; throw e }
                }
            }
    }

    /** What became of one decoded output buffer in [feed]; exactly one counter moves per value. */
    private enum class WriteOutcome { NO_PCM, NO_TRACK, DISCARDED_PAUSED, PLAYED }

    private fun feed(data: ByteArray, off: Int, len: Int) {
        val c = codec ?: return
        if (len <= 0) return
        try {
            val inIdx = c.dequeueInputBuffer(5_000)
            if (inIdx < 0) {
                val n = framesDroppedNoInput.incrementAndGet()
                if (n == 1L) log.w("AAC input dropped — dequeueInputBuffer returned $inIdx")
            }
            if (inIdx >= 0) {
                // A dequeued index MUST be queued back on EVERY path, including the null-buffer
                // one. Input buffers are a fixed pool of 4-8; leaking them makes dequeueInputBuffer
                // return TRY_AGAIN_LATER forever — silent dead audio with a full timeout per frame.
                // Same fix as VoiceRouter; it had only been applied there.
                val ib = c.getInputBuffer(inIdx)
                if (ib == null) {
                    c.queueInputBuffer(inIdx, 0, 0, 0, 0)
                } else {
                    ib.clear()
                    if (ib.remaining() >= len) {
                        ib.put(data, off, len)
                        c.queueInputBuffer(inIdx, 0, len, System.nanoTime() / 1000, 0)
                    } else c.queueInputBuffer(inIdx, 0, 0, 0, 0)
                }
            }
            val info = MediaCodec.BufferInfo()
            while (true) {
                // Never issue the blocking AudioTrack.write below once stop() has paused the track —
                // that is the deadlock. Drain no further after teardown is requested.
                if (!running.get()) break
                val outIdx = c.dequeueOutputBuffer(info, 0)
                if (outIdx < 0) break
                // Exactly one of the three counters moves per output buffer, and only PLAYED means
                // the track took every byte. Was a boolean `written` set BEFORE the write, so any
                // non-negative return — including the 0 / short count a paused track answers with —
                // counted as played; see [framesDiscardedPaused] for the capture that exposed it.
                var outcome = WriteOutcome.NO_PCM
                c.getOutputBuffer(outIdx)?.let { ob ->
                    if (info.size > pcmScratch.size) pcmScratch = ByteArray(info.size)
                    val pcm = pcmScratch
                    val pcmLen = info.size.coerceAtLeast(0)
                    if (pcmLen > 0) {
                        ob.position(info.offset)
                        ob.get(pcm, 0, pcmLen)
                    }
                    val t = track
                    shaper?.let { sh ->
                        val g = loudness.next(sh.takeReductionDb())
                        sh.setGains(g.volumeDb, g.bassDb, g.trebleDb)
                        sh.setBands(wasidremin.gmccpa.sound.Equalizer.bands)
                        sh.process(pcm, pcmLen)
                    }
                    outcome = if (t == null) WriteOutcome.NO_TRACK else {
                        val w = t.write(pcm, 0, pcmLen)
                        when {
                            w == AudioTrack.ERROR_DEAD_OBJECT -> {
                                // An audioserver restart or a route teardown invalidates the track.
                                // Every later write then fails silently while the decoder keeps
                                // running — audio is gone for the rest of the session with a single
                                // log line. Rebuild in place; this runs on the consume thread, the
                                // only legal owner.
                                log.e("AudioTrack ERROR_DEAD_OBJECT — rebuilding")
                                track = null
                                runCatching { t.release() }
                                runCatching { buildTrack(cfgRate, cfgChannels) }
                                    .onSuccess { publishTrack(it) }
                                    .onFailure { log.e("track rebuild failed: ${it.message}") }
                                WriteOutcome.NO_TRACK
                            }
                            w < 0 -> { log.e("AudioTrack.write returned $w"); WriteOutcome.NO_TRACK }
                            // A blocking write on an ACTIVE track returns only when every byte is in;
                            // anything less means the track was paused (or stopped) — before the
                            // write, or by the pause() that interrupted it — and the remainder is gone.
                            w < pcmLen -> WriteOutcome.DISCARDED_PAUSED
                            else -> WriteOutcome.PLAYED
                        }
                    }
                }
                c.releaseOutputBuffer(outIdx, false)
                if (outcome != WriteOutcome.NO_PCM && !firstPcmThisConn) {
                    // Per-connection latch: the decoder produced PCM, whatever the track did with it.
                    firstPcmThisConn = true
                    SessionTrace.met(EXPECT_FIRST_PCM)
                }
                if (outcome != WriteOutcome.PLAYED) {
                    // A null track — a prime that failed, or the rebuild above failing — used to
                    // count as played too, so "FIRST AUDIO FRAME PLAYED" printed with nothing playing.
                    when (outcome) {
                        WriteOutcome.NO_TRACK -> framesDroppedNoTrack.incrementAndGet()
                        WriteOutcome.DISCARDED_PAUSED -> framesDiscardedPaused.incrementAndGet()
                        else -> {}                        // NO_PCM: nothing was decoded, nothing to count
                    }
                    continue
                }
                val n = framesDecoded.incrementAndGet()
                val gain = synchronized(duckLock) { duckGain }
                if (gain == 0f) {
                    framesPlayedMuted.incrementAndGet()
                    if (focus == null && !warnedGain0) {
                        warnedGain0 = true
                        log.w("media playing at gain 0 with no focus held — driver hears nothing " +
                            "(focus=${focusName(focusState)}, stream scid=$mediaScid)")
                    }
                }
                // The underrun count here is the baseline for the session: it already includes the
                // one AudioFlinger tallies while a primed track sits empty (see [buildTrack]), so
                // "underruns at stop minus underruns here" is the number that actually happened
                // while audio was flowing.
                if (n == 1L) {
                    underrunBaseline = track?.underrunCount ?: -1
                    log.i("FIRST AUDIO FRAME PLAYED ($underrunBaseline underruns before it — the fill baseline)")
                    if (!wasidremin.gmccpa.AudioRoute.bluetooth) CarPlayMediaBrowserService.claimCarSource()
                    lastSeenUnderruns = underrunBaseline
                    lastPlayedAtMs = 0L
                    windowMaxGapMs = 0L
                }
                val playedAtMs = android.os.SystemClock.elapsedRealtime()
                val gapMs = if (lastPlayedAtMs == 0L) 0L else playedAtMs - lastPlayedAtMs
                lastPlayedAtMs = playedAtMs
                if (gapMs > windowMaxGapMs) windowMaxGapMs = gapMs
                val underNow = track?.underrunCount ?: -1
                if (n > 1 && underNow > lastSeenUnderruns && lastSeenUnderruns >= 0) {
                    log.w("underrun +${underNow - lastSeenUnderruns} (total $underNow, ${netUnderruns(underNow)} net) at frame $n — " +
                        "previous decoded frame ${gapMs}ms earlier (a ~21 ms cadence means the device starved " +
                        "with frames on time; a gap near or above ${TRACK_BUFFER_MS} ms means the phone stopped delivering)")
                }
                if (underNow >= 0) lastSeenUnderruns = underNow
                if (n % 500 == 0L) {
                    // Judged like the stop() summary: no-track drops are an E, net underruns past the
                    // tolerance a W. framesDiscardedPaused is printed but never judged — it is the hold.
                    val u = track?.underrunCount ?: -1
                    val dropped = framesDroppedNoTrack.get()
                    val inputDropped = framesDroppedNoInput.get()
                    val net = netUnderruns(u)
                    val inputUp = inputDropped > checkpointInputDropped
                    val netUp = net > checkpointNetUnderruns
                    checkpointInputDropped = inputDropped
                    checkpointNetUnderruns = net
                    val msg = "$n audio frames played, ${framesDiscardedPaused.get()} discarded (paused), " +
                              "$dropped dropped (no track), $inputDropped dropped (no input buffer), " +
                              "${framesPlayedMuted.get()} played at gain 0, " +
                              "$u underruns ($net net of the fill baseline), longest frame gap ${windowMaxGapMs}ms"
                    windowMaxGapMs = 0L
                    when {
                        dropped > 0 -> log.e("$msg — decoded media is reaching NO live track")
                        inputUp -> log.w("$msg — AAC input frames were dropped before the decoder")
                        netUp && net > UNDERRUN_TOLERANCE -> log.w("$msg — audible gaps unless each coincides with a stream end")
                        else -> log.i(msg)
                    }
                }
            }
        } catch (e: Exception) {
            log.e("feed: ${e.javaClass.simpleName}: ${e.message}")
            // A mid-session codec error otherwise keeps the broken codec forever: processAdts never
            // reconfigures (codec != null), the seam stays open, and every later frame throws — dead
            // audio with per-frame spam. Release both (consume thread, the only legal owner) so the
            // next frame rebuilds via the codec == null path.
            if (e is IllegalStateException) {   // covers MediaCodec.CodecException, which extends it
                releaseAv()
                // Arm the backoff. releaseAv() nulls `codec`, so without this the very next ADTS
                // frame takes the codec == null path and reconfigures — and configureFailedAt is 0
                // there because the previous configure SUCCEEDED, so the guard never engages. A
                // persistent codec fault then rebuilt a decoder + AudioTrack ~47 times a second:
                // the codec-pool drain the backoff exists to prevent, plus audible clicking.
                configureFailedAt = android.os.SystemClock.elapsedRealtime()
            }
        }
    }
}
