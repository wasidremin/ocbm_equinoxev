package wasidremin.gmccpa.sound

import android.car.Car
import android.car.VehiclePropertyIds
import android.car.hardware.property.CarPropertyManager
import android.content.Context
import android.os.SystemClock
import wasidremin.gmccpa.ProbeLog
import java.util.Locale
import kotlin.math.abs

/**
 * Loudness by speed (T36, owner 2026-11-26: "start moving forward with the speed volume trick"). At speed
 * an EV's cabin is tyre and wind noise, which buries the music, the bass and the treble first, so the
 * driver rides the volume. This turns CarPlay's media audio up as the car goes faster and lifts its two
 * ends a little more ([ToneShaper]'s volume and shelves, its limiter catching the peaks), and leaves
 * calls, Siri and navigation prompts alone (they play through `VoiceRouter`, not `AacPlayer`).
 *
 * Ten steps (owner, 2026-12-01: three were too few, "I can adjust until when driving at high speed the
 * volume is right"). The first design, 2026-11-26, lifted the shelves only and lowered the middle by
 * half as much, so its three levels were hard to hear at all.
 *
 * The decisions are pure ([target], [follow]); [SpeedFeed] reads the car's speed once a second.
 */
object SpeedLoudness {
    /** The setting: 0 is off, then 1 to [MAX_STEP]; each step adds these at and above [FULL_KMH]. */
    const val MAX_STEP = 10
    /** About the smallest change of level an ear tells apart. */
    const val VOLUME_DB_PER_STEP = 1.0
    const val BASS_DB_PER_STEP = 0.3
    const val TREBLE_DB_PER_STEP = 0.2

    /**
     * No lift at town speeds; all of it from 100 km/h (40 and 100 km/h are 25 and 62 mph), so at motorway
     * speed, where the owner sets it, the step is heard whole and does not move with a few mph.
     */
    const val START_KMH = 40.0
    const val FULL_KMH = 100.0
    /** The fastest the lift moves with the speed: smooth, and down from the top step in ten seconds of braking. */
    const val GLIDE_DB_PER_S = 1.0
    /** A speed older than this counts as standing still (the car stopped answering, or no Car API). */
    const val STALE_MS = 5_000L

    data class Gains(val volumeDb: Double, val bassDb: Double, val trebleDb: Double)

    /** Pure: the lift for a speed. Linear from [START_KMH] to [FULL_KMH]. */
    fun target(speedKmh: Double, step: Int): Gains {
        val t = ((speedKmh - START_KMH) / (FULL_KMH - START_KMH)).coerceIn(0.0, 1.0) * step.coerceIn(0, MAX_STEP)
        return Gains(VOLUME_DB_PER_STEP * t, BASS_DB_PER_STEP * t, TREBLE_DB_PER_STEP * t)
    }

    /** Pure: [current] moved toward [target] by at most [GLIDE_DB_PER_S] times [dtSec] on each. */
    fun glide(current: Gains, target: Gains, dtSec: Double): Gains {
        val step = GLIDE_DB_PER_S * dtSec.coerceIn(0.0, 1.0)
        fun toward(a: Double, b: Double) = if (abs(b - a) <= step) b else a + step * Math.signum(b - a)
        return Gains(toward(current.volumeDb, target.volumeDb), toward(current.bassDb, target.bassDb),
            toward(current.trebleDb, target.trebleDb))
    }

    /**
     * Pure: the lift for the next buffer. A change of the setting is heard at once, so two steps can be
     * compared at speed; a change of speed glides.
     */
    fun follow(current: Gains, target: Gains, dtSec: Double, settingChanged: Boolean): Gains =
        if (settingChanged) target else glide(current, target, dtSec)

    /** Pure: the log line, numbers only. [limiterDb] is the most the limiter took off since the last line. */
    fun describe(speedKmh: Double, g: Gains, step: Int, limiterDb: Double): String =
        String.format(Locale.US, "loudness by speed (%d): %.0f km/h, volume %+.1f dB, bass %+.1f dB, treble %+.1f dB, limiter %.1f dB",
            step, speedKmh, g.volumeDb, g.bassDb, g.trebleDb, limiterDb)

    /**
     * Pure: the stored setting as a step. Stored as text under the key the three levels used, so a phone's
     * kept settings carry over: Gentle and Strong had their middle cut by about 2 and 3.5 dB at full lift;
     * 3 and 6 are the steps at which the new lift is first plainly more than the old.
     */
    fun fromKey(key: String?): Int = when (key) {
        "off" -> 0
        "gentle" -> 3
        "strong" -> 6
        else -> key?.toIntOrNull()?.coerceIn(0, MAX_STEP) ?: DEFAULT
    }

    fun label(step: Int): String = if (step <= 0) "Off" else step.toString()

    const val DEFAULT = 3

    private const val PREFS = "sound"
    private const val KEY = "speed_loudness"
    @Volatile var level: Int = DEFAULT
        private set

    fun load(ctx: Context) {
        level = fromKey(ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null))
    }

    fun setLevel(ctx: Context, step: Int) {
        level = step.coerceIn(0, MAX_STEP)
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, level.toString()).apply()
        ProbeLog.sub("sound").i("loudness by speed set to $level")
    }

    /** The car's speed, read once a second while media plays. Not pure: the Car API. */
    object SpeedFeed {
        private val log by lazy { ProbeLog.sub("sound") }
        @Volatile private var kmh = 0.0
        @Volatile private var atMs = 0L
        @Volatile private var thread: Thread? = null
        private var car: Car? = null

        fun speedKmh(nowMs: Long = SystemClock.elapsedRealtime()): Double = if (nowMs - atMs <= STALE_MS) kmh else 0.0

        @Synchronized fun start(ctx: Context) {
            if (thread != null) return
            val app = ctx.applicationContext
            thread = Thread({
                var warned = false
                while (thread === Thread.currentThread()) {
                    val v = runCatching {
                        val c = car ?: (Car.createCar(app) ?: error("Car API unavailable")).also { car = it }
                        val pm = c.getCarManager(Car.PROPERTY_SERVICE) as CarPropertyManager
                        pm.getProperty(java.lang.Float::class.java, VehiclePropertyIds.PERF_VEHICLE_SPEED, 0)
                            ?.takeIf { it.status == 0 }?.let { abs((it.value as Number).toDouble()) * 3.6 }
                    }.onFailure { if (!warned) { warned = true; log.w("loudness by speed: no speed (${it.javaClass.simpleName})") } }
                        .getOrNull()
                    if (v != null && v.isFinite()) { kmh = v; atMs = SystemClock.elapsedRealtime() }
                    try { Thread.sleep(1_000) } catch (_: InterruptedException) { break }
                }
            }, "speed-loudness").apply { isDaemon = true; start() }
        }

        @Synchronized fun stop() {
            thread?.interrupt(); thread = null
        }
    }

    /**
     * One player's state: the current lift, following the speed's. Called from the audio thread with each
     * decoded buffer and the limiter's reduction since the last call; returns the gains to apply. Logs a
     * line when the volume moves by 1 dB or more, and at a change of the setting.
     */
    class Follower {
        private var current = Gains(0.0, 0.0, 0.0)
        private var lastNs = 0L
        private var step: Int? = null
        private var loggedVolume = 0.0
        private var worstLimiter = 0.0
        private val log by lazy { ProbeLog.sub("sound") }

        fun next(limiterDb: Double = 0.0, nowNs: Long = System.nanoTime()): Gains {
            val lvl = level
            val dt = if (lastNs == 0L) 0.0 else (nowNs - lastNs) / 1e9
            lastNs = nowNs
            val speed = SpeedFeed.speedKmh()
            val changed = step != lvl
            step = lvl
            current = follow(current, target(speed, lvl), dt, changed)
            worstLimiter = minOf(worstLimiter, limiterDb)
            if (changed || abs(current.volumeDb - loggedVolume) >= 1.0 || (current.volumeDb == 0.0 && loggedVolume != 0.0)) {
                loggedVolume = current.volumeDb
                log.i(describe(speed, current, lvl, worstLimiter))
                worstLimiter = 0.0
            }
            return current
        }

        fun reset() { current = Gains(0.0, 0.0, 0.0); lastNs = 0L; step = null; loggedVolume = 0.0; worstLimiter = 0.0 }
    }
}
