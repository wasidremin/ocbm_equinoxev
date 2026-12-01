package wasidremin.gmccpa.sound

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A volume lift, ten octave peaks (T37's equalizer), then a bass shelf and a treble shelf over CarPlay's
 * media PCM (16-bit little-endian, interleaved), shaped in the app before the car's amplifier: T36
 * (loudness by speed) sets the volume and the shelves, T37 (the equalizer) the peaks (RBJ peaking, Q 1.41,
 * about an octave wide; a band above 0.45 of the sample rate is left out). Pure: no Android, so the
 * response is tested on the JVM with sine waves.
 *
 * Filters are the RBJ Audio EQ Cookbook shelves (slope 1), one state per channel, recomputed only when a
 * gain moves by more than [RECOMPUTE_DB]. The equalizer's boosts are paid for by lowering the input by
 * half the largest ([preGainDb]). The speed's lift is not: until 2026-12-01 its shelves were too, which
 * cut the middle as much as it raised the ends, and the owner could not hear it working. A lifted
 * mastered track passes full scale, so the output goes through a peak limiter ([CEILING], instant
 * attack, [RELEASE_S] release, one gain for all channels so the stereo picture holds) instead of
 * wrapping or clipping. With every gain under [BYPASS_DB] the bytes pass untouched.
 */
class ToneShaper(private val sampleRate: Int, private val channels: Int) {
    private val low = Shelf(LOW_HZ, high = false)
    private val high = Shelf(HIGH_HZ, high = true)
    private var lowDb = 0.0
    private var highDb = 0.0
    private var liftDb = 0.0
    private var pre = 1.0
    /** The limiter's gain now, and the least it has been since [takeReductionDb]. */
    private var limit = 1.0
    private var leastLimit = 1.0
    private val release = 1.0 - exp(-1.0 / (RELEASE_S * sampleRate))
    private val frame = DoubleArray(channels)
    private val peaks = BANDS_HZ.map { hz -> Peak(hz) }
    private val bandDb = DoubleArray(BANDS_HZ.size)
    private var bandsRef: DoubleArray? = null

    val bassDb: Double get() = lowDb
    val trebleDb: Double get() = highDb

    val volumeDb: Double get() = liftDb

    fun setGains(volumeDb: Double, bassDb: Double, trebleDb: Double) {
        if (abs(volumeDb - liftDb) < RECOMPUTE_DB && abs(bassDb - lowDb) < RECOMPUTE_DB && abs(trebleDb - highDb) < RECOMPUTE_DB) return
        liftDb = volumeDb; lowDb = bassDb; highDb = trebleDb
        low.design(bassDb); high.design(trebleDb)
        updatePre()
    }

    /** The most the limiter has turned the sound down since the last call, in dB (0 or below). */
    fun takeReductionDb(): Double {
        val db = 20.0 * log10(leastLimit)
        leastLimit = limit
        return db
    }

    /** The equalizer's ten gains, in [BANDS_HZ] order. A new array per change: the same one is skipped. */
    fun setBands(gains: DoubleArray) {
        if (gains === bandsRef) return
        bandsRef = gains
        for (i in peaks.indices) {
            val g = gains.getOrElse(i) { 0.0 }
            if (abs(g - bandDb[i]) >= RECOMPUTE_DB || (g == 0.0 && bandDb[i] != 0.0)) { bandDb[i] = g; peaks[i].design(g) }
        }
        updatePre()
    }

    private fun updatePre() {
        pre = 10.0.pow((liftDb + preGainDb(bandDb.maxOrNull() ?: 0.0)) / 20.0)
    }

    /** In place over [len] bytes of [pcm]. */
    fun process(pcm: ByteArray, len: Int) {
        val shelves = abs(lowDb) >= BYPASS_DB || abs(highDb) >= BYPASS_DB
        val live = peaks.filter { it.active }
        if (!shelves && live.isEmpty() && abs(liftDb) < BYPASS_DB) return
        val frames = len / (2 * channels)
        var i = 0
        for (f in 0 until frames) {
            var peak = 0.0
            for (ch in 0 until channels) {
                val o = i + ch * 2
                val s = ((pcm[o + 1].toInt() shl 8) or (pcm[o].toInt() and 0xFF)).toShort()
                var y = s / 32768.0 * pre
                for (p in live) y = p.step(ch, y)
                y = low.step(ch, y)
                y = high.step(ch, y)
                frame[ch] = y
                peak = max(peak, abs(y))
            }
            limit = limitStep(limit, peak, release)
            if (limit < leastLimit) leastLimit = limit
            for (ch in 0 until channels) {
                val out = (frame[ch] * limit * 32767.0).roundToInt().coerceIn(-32768, 32767)
                pcm[i] = (out and 0xFF).toByte()
                pcm[i + 1] = ((out shr 8) and 0xFF).toByte()
                i += 2
            }
        }
    }

    private inner class Shelf(private val f0: Double, private val high: Boolean) {
        private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
        private val x1 = DoubleArray(channels); private val x2 = DoubleArray(channels)
        private val y1 = DoubleArray(channels); private val y2 = DoubleArray(channels)

        fun design(db: Double) {
            val a = 10.0.pow(db / 40.0)
            val w0 = 2.0 * PI * f0 / sampleRate
            val c = cos(w0)
            val alpha = sin(w0) / 2.0 * sqrt(2.0)
            val k = 2.0 * sqrt(a) * alpha
            val n0: Double; val n1: Double; val n2: Double; val d0: Double; val d1: Double; val d2: Double
            if (high) {
                n0 = a * ((a + 1) + (a - 1) * c + k); n1 = -2 * a * ((a - 1) + (a + 1) * c); n2 = a * ((a + 1) + (a - 1) * c - k)
                d0 = (a + 1) - (a - 1) * c + k; d1 = 2 * ((a - 1) - (a + 1) * c); d2 = (a + 1) - (a - 1) * c - k
            } else {
                n0 = a * ((a + 1) - (a - 1) * c + k); n1 = 2 * a * ((a - 1) - (a + 1) * c); n2 = a * ((a + 1) - (a - 1) * c - k)
                d0 = (a + 1) + (a - 1) * c + k; d1 = -2 * ((a - 1) + (a + 1) * c); d2 = (a + 1) + (a - 1) * c - k
            }
            b0 = n0 / d0; b1 = n1 / d0; b2 = n2 / d0; a1 = d1 / d0; a2 = d2 / d0
        }

        fun step(ch: Int, x: Double): Double {
            val y = b0 * x + b1 * x1[ch] + b2 * x2[ch] - a1 * y1[ch] - a2 * y2[ch]
            x2[ch] = x1[ch]; x1[ch] = x; y2[ch] = y1[ch]; y1[ch] = y
            return y
        }
    }

    private inner class Peak(private val f0: Double) {
        var active = false; private set
        private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
        private val x1 = DoubleArray(channels); private val x2 = DoubleArray(channels)
        private val y1 = DoubleArray(channels); private val y2 = DoubleArray(channels)

        fun design(db: Double) {
            active = abs(db) >= BYPASS_DB && f0 < 0.45 * sampleRate
            if (!active) { x1.fill(0.0); x2.fill(0.0); y1.fill(0.0); y2.fill(0.0); return }
            val a = 10.0.pow(db / 40.0)
            val w0 = 2.0 * PI * f0 / sampleRate
            val c = cos(w0)
            val alpha = sin(w0) / (2.0 * PEAK_Q)
            val d0 = 1 + alpha / a
            b0 = (1 + alpha * a) / d0; b1 = -2 * c / d0; b2 = (1 - alpha * a) / d0
            a1 = -2 * c / d0; a2 = (1 - alpha / a) / d0
        }

        fun step(ch: Int, x: Double): Double {
            val y = b0 * x + b1 * x1[ch] + b2 * x2[ch] - a1 * y1[ch] - a2 * y2[ch]
            x2[ch] = x1[ch]; x1[ch] = x; y2[ch] = y1[ch]; y1[ch] = y
            return y
        }
    }

    companion object {
        /** The equalizer's octave centres. */
        val BANDS_HZ = doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
        /** About one octave between the -3 dB points. */
        const val PEAK_Q = 1.41
        const val LOW_HZ = 120.0
        const val HIGH_HZ = 5000.0
        const val BYPASS_DB = 0.05
        const val RECOMPUTE_DB = 0.05
        /** The loudest a sample leaves the limiter: a little under full scale, so rounding never wraps. */
        const val CEILING = 0.97
        /** The limiter comes back up by 63% of the way in this long: long enough not to flutter on a bass note. */
        const val RELEASE_S = 0.2

        /** Pure: the level change ahead of the filters for the equalizer's largest boost: half of it, never a lift. */
        fun preGainDb(bandDb: Double): Double = -0.5 * max(0.0, bandDb)

        /**
         * Pure: the limiter's gain for the next frame, from [gain] and the frame's [peak]: back toward
         * 1 by [release] of the way, then down at once as far as the peak needs to stay at [CEILING].
         */
        fun limitStep(gain: Double, peak: Double, release: Double): Double {
            val g = gain + (1.0 - gain) * release
            return if (peak * g > CEILING) CEILING / peak else g
        }
    }
}
