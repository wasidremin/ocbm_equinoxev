package wasidremin.gmccpa.ocbm

import android.content.Context
import android.view.Surface
import wasidremin.gmccpa.ProbeLog
import wasidremin.gmccpa.av.AacPlayer
import wasidremin.gmccpa.av.BPlist
import wasidremin.gmccpa.av.CarPlayActivity
import wasidremin.gmccpa.av.CarPlayMediaBrowserService
import wasidremin.gmccpa.av.HevcRenderer
import wasidremin.gmccpa.av.MapsWatch
import wasidremin.gmccpa.av.MetadataSeam
import wasidremin.gmccpa.av.MicUplink
import wasidremin.gmccpa.av.VoiceRouter
import wasidremin.gmccpa.ocbm.seam.SeamPipe

/**
 * USB renderer for the adapter-Wi-Fi role.
 *
 * Audio starts when the lanes arm, before any Surface exists: an undrained audio pipe blocks the
 * USB read thread. Video waits for a Surface. Touch, keyframes, and the microphone go back out on
 * `CH_INPUT` / `CH_MIC`. The players are the same ones the Silverado path uses, so Call, Siri, and
 * Navigation stay on their GM volume groups.
 */
object AdapterSession {
    private val log = ProbeLog.sub("adapter")

    @Volatile var client: OcbmClient? = null
        private set

    /** True from the first video key until the lanes are retired. */
    @Volatile var sessionUp: Boolean = false
        private set

    /**
     * How many video renderers this session has opened. The CarPlay screen uses a non-zero count
     * to tell a new session (show the hand-off animation) from a Surface re-attach after home or
     * settings (the `video epoch open` that must not replay the intro).
     */
    @Volatile var videoEpoch: Int = 0
        private set

    private var firstFrameCallback: (() -> Unit)? = null

    /** Fired on the main thread once a keyed session exists. [MainActivity] brings the screen up. */
    var onKeyed: (() -> Unit)? = null

    /** Fired on the main thread when the lanes go away. */
    var onRetired: (() -> Unit)? = null

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private val epoch = java.util.concurrent.atomic.AtomicInteger()

    private var lanes: OcbmAvLanes? = null
    private var player: AacPlayer? = null
    private var router: VoiceRouter? = null
    private var mic: MicUplink? = null

    private var videoPipe: SeamPipe? = null
    private var renderer: HevcRenderer? = null
    /** A Surface that arrived before [lanes]. [startAudio] attaches it once the lanes exist. */
    private var pendingSurface: Surface? = null
    /** The driver display's map ([wasidremin.gmccpa.nav.DriverDisplay]): its pipe, decoder and early Surface. */
    private var clusterPipe: SeamPipe? = null
    private var clusterRenderer: HevcRenderer? = null
    private var pendingClusterSurface: Surface? = null
    /** Last `modes resources` line, so a repeated modesChanged does not log the same ownership. */
    private var lastResources: String? = null
    /** Raw key set of each resource dict, once per session. transferType was null in 20260927-100549. */
    private var loggedResourceKeys = false
    /** Last mainAudio borrow (owner ≠ permanent). Null until the first dict; transitions log on their own. */
    private var mainAudioBorrowed: Boolean? = null

    fun bind(c: OcbmClient, ctx: Context) {
        quietStop()
        val app = ctx.applicationContext
        // CONNECTING, before any phone traffic. The original shows buffering and starts its
        // media service here, seconds before the first stream asks for focus. Doing both at
        // lane-arm time let focus land while the car still had FM as the source.
        wasidremin.gmccpa.AudioRoute.load(app)
        clearResourceLog()
        CarPlayMediaBrowserService.announcePreparing()
        CarPlayMediaBrowserService.ensureStarted(app)
        val e = epoch.incrementAndGet()
        client = c
        c.adapterMode = true
        c.onMetadata = { marker, payload -> if (epoch.get() == e) onMeta(marker, payload) }
        c.onUplinkGate = { on, rate, ch -> if (epoch.get() == e) mic?.onGate(on, rate, ch) }
        c.onLanesArmed = { armed -> if (epoch.get() == e) startAudio(app, armed) }
        c.onLanesRetired = { retired -> if (epoch.get() == e) stopAudio(retired) }
        c.onTunnel = { op, payload -> if (epoch.get() == e) wasidremin.gmccpa.video.RouteA.onTunnel(op, payload) }
        c.onSessionKeyed = keyed@{
            if (epoch.get() != e) return@keyed
            sessionUp = true
            // Before the activity's onKeyed. publish() drops every update until this runs,
            // and the activity launch is a main-thread post that can lose the first title.
            CarPlayMediaBrowserService.onSessionUp()
            log.i("session keyed — media card session up")
            wasidremin.gmccpa.video.RouteA.onSessionUp()
            StartupClock.note("keyed")
            main.post { if (epoch.get() == e) onKeyed?.invoke() }
        }
        val uplink = MicUplink(app.getSystemService(android.media.AudioManager::class.java),
            assistantHeld = { wasidremin.gmccpa.voice.AssistantRole.held(app) })
        uplink.directSink = { pcm, len -> c.sendMicPcm(pcm, len) }
        uplink.start()
        mic = uplink
    }

    // Touches, telephony, Siri and nav keys can change the app iOS shows, so each tells MapsWatch, which
    // otherwise treats a lost Maps card as a misread, and which the startup autoplay asks whether the
    // driver has acted. Media keys, night mode and limited UI ([changesTheApp]) cannot.
    fun sendTouch(phase: Byte, nx: Float, ny: Float, finger: Int = 0): Boolean {
        if (phase == Ocbm.TOUCH_DOWN) MapsWatch.noteInput()
        return client?.sendTouch(phase, nx, ny, finger) == true
    }

    fun sendTelephony(index: Byte): Boolean {
        MapsWatch.noteInput()
        return client?.sendTelephony(index) == true
    }

    fun sendMediaButton(index: Byte): Boolean =
        client?.sendMediaButton(index) == true

    fun sendCommand(cmd: Byte): Boolean {
        if (changesTheApp(cmd)) MapsWatch.noteInput()
        return client?.sendCommand(cmd) == true
    }

    /** Switch CarPlay between the split pane's area (1) and the full panel (0). */
    fun sendViewArea(index: Int): Boolean = client?.sendViewArea(index) == true

    /** Whether the adapter can open a CarPlay app by URL ([Ocbm.CAP_UI_URL]). */
    fun canOpenUrl(): Boolean = (client?.caps ?: 0) and Ocbm.CAP_UI_URL != 0

    /** Open a CarPlay app by URL ([wasidremin.gmccpa.av.CarPlayUrls]); false when nothing was sent. */
    fun openUrl(url: String): Boolean {
        MapsWatch.noteInput()
        return client?.sendRequestUiUrl(url) == true
    }

    fun sendNightMode(night: Boolean): Boolean =
        client?.sendNightMode(night) == true

    fun sendNav(nav: Byte): Boolean {
        MapsWatch.noteInput()
        return client?.sendNav(nav) == true
    }

    fun requestKeyframe(): Boolean = client?.requestKeyframe() == true

    @Synchronized
    fun attachVideo(surface: Surface, onFirstFrame: (() -> Unit)? = null) {
        if (onFirstFrame != null) firstFrameCallback = onFirstFrame
        if (!surface.isValid) {
            log.i("video surface ignored — not valid")
            return
        }
        val l = lanes
        if (l == null) {
            pendingSurface = surface
            log.i("video surface pending — lanes not armed")
            return
        }
        if (renderer != null) return
        val pipe = SeamPipe(8 * 1024 * 1024, 64)
        val cb = firstFrameCallback
        firstFrameCallback = null
        videoEpoch++
        val r = HevcRenderer(
            wasidremin.gmccpa.VideoFrame.width,
            wasidremin.gmccpa.VideoFrame.height,
            surface,
            { requestKeyframe() },
            cb,
        )
        r.start()
        l.runConsumer("cp-video", pipe) { r.consume(it) }
        l.videoSeam.attach(pipe)
        videoPipe = pipe
        renderer = r
        requestKeyframe()
        log.i("video epoch open ${wasidremin.gmccpa.VideoFrame.width}x${wasidremin.gmccpa.VideoFrame.height}")
    }

    @Synchronized
    fun detachVideo(why: String) {
        pendingSurface = null
        val pipe = videoPipe
        val r = renderer
        videoPipe = null
        renderer = null
        lanes?.videoSeam?.attach(null)
        pipe?.close()
        r?.stop(why)
        log.i("video epoch closed — $why")
    }

    fun requestClusterKeyframe(): Boolean = client?.requestClusterKeyframe() == true

    /**
     * The driver display's window has a Surface: decode the cluster stream into it and ask the box
     * to forward it and the phone to show its map there (`CMD_NAV_START`, `showUI` of
     * `maps:/car/instrumentcluster/map`). Nothing when this session declared no cluster screen.
     */
    @Synchronized
    fun attachCluster(surface: Surface) {
        val size = wasidremin.gmccpa.nav.DriverDisplay.size
        if (size == null || !surface.isValid) {
            log.i("cluster surface ignored — ${if (size == null) "no cluster screen this session" else "not valid"}")
            return
        }
        val l = lanes
        if (l == null) {
            pendingClusterSurface = surface
            log.i("cluster surface pending — lanes not armed")
            return
        }
        if (clusterRenderer != null) return
        // Holds a few keyframes of a small map; the lane drops rather than wait when it is full.
        val pipe = SeamPipe(4 * 1024 * 1024, 64)
        val r = HevcRenderer(size.width, size.height, surface, { requestClusterKeyframe() }) {
            wasidremin.gmccpa.nav.DriverDisplay.onFirstFrame()
        }.apply { cluster = true }
        r.start()
        l.runConsumer("cp-cluster", pipe) { r.consume(it) }
        l.clusterSeam.attach(pipe)
        clusterPipe = pipe
        clusterRenderer = r
        val content = wasidremin.gmccpa.nav.ClusterContent.choice
        val sent = client?.sendCommand(content.command) == true
        requestClusterKeyframe()
        log.i("cluster epoch open ${size.width}x${size.height} — ${content.label} requested sent=$sent")
    }

    /**
     * Settings changed what the driver display shows: ask the phone for it now. False when the
     * cluster stream is not up; the choice then applies the next time it opens.
     */
    @Synchronized
    fun showClusterContent(): Boolean {
        if (clusterRenderer == null) return false
        val sent = client?.sendCommand(wasidremin.gmccpa.nav.ClusterContent.choice.command) == true
        requestClusterKeyframe()
        return sent
    }

    /** The window lost its Surface or closed: stop the decoder and ask the box to stop the map. */
    @Synchronized
    fun detachCluster(why: String) {
        pendingClusterSurface = null
        val pipe = clusterPipe
        val r = clusterRenderer
        if (pipe == null && r == null) return
        clusterPipe = null
        clusterRenderer = null
        lanes?.clusterSeam?.attach(null)
        client?.sendCommand(Ocbm.CMD_NAV_STOP)
        pipe?.close()
        r?.stop(why)
        log.i("cluster epoch closed — $why")
    }

    /** Drop renderers and the mic. Does not notify [onRetired] — the caller owns the screen. */
    fun release() {
        val old = client
        old?.onMetadata = null
        old?.onUplinkGate = null
        old?.onLanesArmed = null
        old?.onLanesRetired = null
        old?.onSessionKeyed = null
        quietStop()
        client = null
        clearResourceLog()
        CarPlayMediaBrowserService.onSessionDown()
        CarPlayActivity.nowPlaying.clear("adapter released")
        log.i("adapter released — media card cleared")
    }

    private fun quietStop() {
        detachVideo("adapter session released")
        detachCluster("adapter session released")
        wasidremin.gmccpa.nav.DriverDisplay.close("adapter session released")
        val m = mic
        mic = null
        m?.stop("adapter session released")
        synchronized(this) {
            player?.stop("adapter session released")
            player = null
            router?.stop("adapter session released")
            router = null
            lanes = null
            sessionUp = false
            videoEpoch = 0
            firstFrameCallback = null
        }
    }

    private fun startAudio(ctx: Context, armed: OcbmAvLanes) {
        var resume: Surface? = null
        synchronized(this) {
            player?.stop("replaced by a new A/V generation")
            player = null
            router?.stop("replaced by a new A/V generation")
            router = null
            lanes = armed
            val e = epoch.get()
            armed.onMediaStreamStart = stream@{ scid ->
                if (epoch.get() != e) return@stream
                main.post {
                    if (epoch.get() != e) return@post
                    val current = synchronized(this@AdapterSession) {
                        if (lanes !== armed) null else player
                    } ?: return@post
                    current.onStreamStart(scid)
                    if (CarPlayMediaBrowserService.needsPreparing()) {
                        CarPlayMediaBrowserService.announcePreparing()
                    }
                }
            }
            resume = pendingSurface?.takeIf { it.isValid }
            var p: AacPlayer? = null
            var voice: VoiceRouter? = null
            try {
                // Idempotent with [bind]. Focus waits for each media MARK_FORMAT
                // ([AacPlayer.onStreamStart]), not for this pipe.
                CarPlayMediaBrowserService.ensureStarted(ctx)
                CarPlayMediaBrowserService.announcePreparing()
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                val created = AacPlayer(am)
                p = created
                created.start()
                if (!wasidremin.gmccpa.AudioRoute.bluetooth) created.prime()
                val routed = VoiceRouter(
                    ctx,
                    onDuck = { ducked -> created.setVoiceDucked(ducked) },
                    onAssistant = { speaking -> created.setAssistantSpeaking(speaking) },
                )
                voice = routed
                routed.start()
            } catch (t: Throwable) {
                log.e("audio start failed (${t.javaClass.simpleName}: ${t.message}) — pipes still drain")
            }
            player = p
            router = voice
            val audio = p
            val nav = voice
            if (audio != null) armed.runConsumer("cp-audio", armed.mediaPipe) { audio.consume(it) }
            else armed.runConsumer("cp-audio", armed.mediaPipe) { drainSeam(it) }
            if (nav != null) armed.runConsumer("cp-voice", armed.voicePipe) { nav.consume(it) }
            else armed.runConsumer("cp-voice", armed.voicePipe) { drainSeam(it) }
            log.i("audio consumers armed")
        }
        val surface = synchronized(this) {
            pendingSurface?.takeIf { it.isValid && it === resume && lanes != null }
        }
        if (surface != null) {
            log.i("video surface was waiting — attaching now that lanes are armed")
            attachVideo(surface)
        }
        val cluster = synchronized(this) { pendingClusterSurface?.takeIf { it.isValid && lanes != null } }
        if (cluster != null) {
            log.i("cluster surface was waiting — attaching now that lanes are armed")
            attachCluster(cluster)
        }
    }

    /** Keeps an undrained seam from blocking the USB read thread when a player failed to start. */
    private fun drainSeam(ins: java.io.InputStream) {
        val buf = ByteArray(32 * 1024)
        while (true) {
            val n = try { ins.read(buf) } catch (_: Exception) { break }
            if (n <= 0) break
        }
    }

    private fun stopAudio(retired: OcbmAvLanes?) {
        val e = epoch.get()
        var notify = false
        synchronized(this) {
            if (retired != null && lanes !== retired) return
            player?.stop("A/V lanes retired")
            player = null
            router?.stop("A/V lanes retired")
            router = null
            lanes = null
            if (sessionUp) {
                sessionUp = false
                notify = true
            }
            videoEpoch = 0
            firstFrameCallback = null
        }
        detachCluster("A/V lanes retired")
        if (notify) {
            wasidremin.gmccpa.nav.DriverDisplay.endSession("CarPlay session ended")
            clearResourceLog()
            CarPlayMediaBrowserService.onSessionDown()
            CarPlayActivity.nowPlaying.clear("A/V lanes retired")
            wasidremin.gmccpa.video.RouteA.onSessionDown("the CarPlay session ended")
            log.i("lanes retired — media card cleared")
            main.post { if (epoch.get() == e) onRetired?.invoke() }
        }
    }

    private fun onMeta(marker: Int, payload: ByteArray) {
        if (marker == MetadataSeam.META_CMD) {
            val root = BPlist.parse(payload) ?: return
            when (BPlist.str(root, "type")) {
                "modesChanged" -> onModes(root, payload.size)
                "requestViewArea" -> CarPlayActivity.onAdapterViewArea(root)
                // Route A (T34): `videoplayback:` asks for the car's video screen, not the app's own UI.
                "requestUI" -> if (BPlist.str(root, "params", "url") == wasidremin.gmccpa.video.RouteA.VIDEO_PLAYBACK_URL) {
                    wasidremin.gmccpa.video.RouteA.showRequested()
                } else {
                    CarPlayActivity.openSettingsFromIcon()
                }
                "setProxyParameters" -> wasidremin.gmccpa.video.RouteA.onProxyParameters((root as? Map<*, *>)?.get("params") as? Map<*, *>)
            }
        } else if (marker == MetadataSeam.META_JSON && wasidremin.gmccpa.video.RouteA.isDataStreamRecord(payload)) {
            runCatching { org.json.JSONObject(String(payload, Charsets.UTF_8)) }.getOrNull()
                ?.let { wasidremin.gmccpa.video.RouteA.onDataStream(it) }
        } else {
            CarPlayActivity.nowPlaying.dispatch(marker, payload)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun onModes(root: Any?, size: Int) {
        val params = (root as? Map<String, Any?>)?.get("params") as? Map<String, Any?> ?: return
        logResources(params["resources"])
        val states = params["appStates"] as? List<Any?> ?: return
        var speechMode = -1L
        var speechEntity = 0L
        var phoneEntity = 0L
        var turnsEntity = 0L
        for (s in states) {
            val d = s as? Map<String, Any?> ?: continue
            val id = d["appStateID"] as? Long ?: continue
            val ent = d["entity"] as? Long ?: 0L
            when (id) {
                1L -> { speechEntity = ent; speechMode = d["speechMode"] as? Long ?: -1L }
                2L -> phoneEntity = ent
                3L -> turnsEntity = ent
            }
        }
        router?.onModes(speechMode, speechEntity, phoneEntity, turnsEntity, size)
    }

    private fun clearResourceLog() {
        lastResources = null
        loggedResourceKeys = false
        mainAudioBorrowed = null
    }

    /** 0 none, 1 phone (controller), 2 car (accessory). Anything else is printed as the number. */
    private fun entityName(v: Any?): String {
        val n = (v as? Number)?.toLong() ?: return if (v == null) "null" else v.toString()
        return when (n) {
            0L -> "none"
            1L -> "phone"
            2L -> "car"
            else -> n.toString()
        }
    }

    private fun resourceLabel(id: Any?): String {
        val n = (id as? Number)?.toLong()
        return when (n) {
            1L -> "mainScreen"
            2L -> "mainAudio"
            null -> "resource?"
            else -> "resource$n"
        }
    }

    /**
     * `modesChanged` `resources[]` says who owns MainScreen (resourceID 1) and MainAudio
     * (resourceID 2). Entity 0 is none, 1 is the phone, 2 is the car. Logged only when the
     * line changes. A mainAudio borrow (owner ≠ permanent) flipping to owned, or back, is
     * its own line. The raw key set of each dict is logged once per session — transferType
     * and transferPriority were null in capture 20260927-100549. The voice path still reads `appStates`.
     */
    private fun logResources(raw: Any?) {
        val list = raw as? List<*>
        if (!loggedResourceKeys) {
            loggedResourceKeys = true
            when {
                list == null -> log.i("modes resource keys: (absent)")
                list.isEmpty() -> log.i("modes resource keys: (empty)")
                else -> list.forEach { item ->
                    val d = item as? Map<*, *>
                    if (d == null) log.i("modes resource keys: (not a dict)")
                    else log.i("modes resource keys: ${d.keys.joinToString(",") { it.toString() }}")
                }
            }
        }
        val text = when {
            list == null -> "(absent)"
            list.isEmpty() -> "(empty)"
            else -> list.joinToString("; ") { item ->
                val d = item as? Map<*, *> ?: return@joinToString "$item"
                val label = resourceLabel(d["resourceID"])
                val owner = entityName(d["entity"])
                val perm = entityName(d["permanentEntity"])
                if (label == "mainAudio" && d["entity"] is Number && d["permanentEntity"] is Number) {
                    val borrowed = (d["entity"] as Number).toLong() != (d["permanentEntity"] as Number).toLong()
                    val prev = mainAudioBorrowed
                    mainAudioBorrowed = borrowed
                    if (prev != null && prev != borrowed) {
                        val which = if (borrowed) "borrowed" else "owned"
                        log.i("mainAudio $which — owner=$owner permanent=$perm")
                    }
                }
                "$label owner=$owner permanent=$perm"
            }
        }
        if (text == lastResources) return
        lastResources = text
        log.i("modes resources: $text")
    }
}

/**
 * Pure: whether [cmd] can change the app iOS shows, so that sending it counts as input. Limited UI
 * cannot, and nobody presses it: the app sends it as a session comes up and whenever the car stops or
 * moves off. It counted until 2026-12-22, and at all 5 starts of 2026-12-20 whose music was already
 * going at the autoplay's look, the one sent 10 to 20 ms into the session stood Now Playing down as
 * "USER_ACTED" with no touch in the log.
 */
internal fun changesTheApp(cmd: Byte): Boolean =
    cmd != Ocbm.CMD_LIMITED_UI_ON && cmd != Ocbm.CMD_LIMITED_UI_OFF
