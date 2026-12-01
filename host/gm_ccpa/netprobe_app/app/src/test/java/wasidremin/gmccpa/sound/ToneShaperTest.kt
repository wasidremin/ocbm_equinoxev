package wasidremin.gmccpa.sound

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** [ToneShaper] measured with sine waves, as an ear would: level in, level out, per frequency. */
class ToneShaperTest {
    private val rate = 48_000

    private fun sine(hz: Double, amp: Double, seconds: Double = 1.0): ByteArray {
        val n = (rate * seconds).toInt()
        val b = ByteArray(n * 4)
        for (i in 0 until n) {
            val v = (amp * 32767 * sin(2 * PI * hz * i / rate)).roundToInt()
            for (ch in 0..1) { val o = i * 4 + ch * 2; b[o] = (v and 0xFF).toByte(); b[o + 1] = (v shr 8).toByte() }
        }
        return b
    }

    /** RMS of the left channel over the last half (the filters have settled). */
    private fun rmsDb(b: ByteArray): Double {
        val n = b.size / 4; var sum = 0.0; var count = 0
        for (i in n / 2 until n) {
            val s = ((b[i * 4 + 1].toInt() shl 8) or (b[i * 4].toInt() and 0xFF)).toShort() / 32768.0
            sum += s * s; count++
        }
        return 20 * log10(sqrt(sum / count))
    }

    private fun gainDb(hz: Double, bass: Double, treble: Double, volume: Double = 0.0): Double {
        val x = sine(hz, 0.1)
        val before = rmsDb(x)
        ToneShaper(rate, 2).apply { setGains(volume, bass, treble); process(x, x.size) }
        return rmsDb(x) - before
    }

    /** The largest jump between neighbouring left samples, and the largest sample. */
    private fun steps(b: ByteArray): Pair<Int, Int> {
        var jump = 0; var top = 0; var prev = 0
        for (i in 0 until b.size / 4) {
            val v = ((b[i * 4 + 1].toInt() shl 8) or (b[i * 4].toInt() and 0xFF)).toShort().toInt()
            if (i > 0) jump = maxOf(jump, kotlin.math.abs(v - prev))
            top = maxOf(top, kotlin.math.abs(v))
            prev = v
        }
        return jump to top
    }

    @Test fun withNoLiftTheBytesPassUntouched() {
        val x = sine(440.0, 0.5); val y = x.copyOf()
        ToneShaper(rate, 2).apply { setGains(0.0, 0.0, 0.0); process(y, y.size) }
        assertArrayEquals(x, y)
    }

    @Test fun theVolumeLiftsEveryFrequencyAlike() {
        for (hz in listOf(60.0, 1000.0, 12000.0)) assertEquals(6.0, gainDb(hz, 0.0, 0.0, volume = 6.0), 0.1)
    }

    @Test fun theBassShelfLiftsTheLowEndAndLeavesTheMiddle() {
        // The speed's lift is not paid for by a cut ahead of the filters: the middle stays where it was.
        assertEquals(6.0, gainDb(40.0, 6.0, 0.0), 0.5)
        assertEquals(0.0, gainDb(1000.0, 6.0, 0.0), 0.5)
        assertEquals(0.0, gainDb(12000.0, 6.0, 0.0), 0.3)
    }

    @Test fun theTrebleShelfLiftsTheHighEnd() {
        assertEquals(4.0, gainDb(14000.0, 0.0, 4.0), 0.5)
        assertEquals(0.0, gainDb(300.0, 0.0, 4.0), 0.3)
    }

    @Test fun aFullScaleTrackIsLimitedNotWrappedOrClipped() {
        val x = sine(50.0, 1.0)
        val sh = ToneShaper(rate, 2).apply { setGains(10.0, 3.0, 2.0); process(x, x.size) }
        // A wrapped sample shows as a jump of tens of thousands between neighbours; a 50 Hz wave moves
        // a few hundred per sample.
        val (jump, top) = steps(x)
        assertTrue("largest step $jump", jump < 2000)
        assertTrue("largest sample $top", top <= (ToneShaper.CEILING * 32767).toInt() + 1)
        // It says how far it turned the sound down, once.
        val cut = sh.takeReductionDb()
        assertTrue("$cut", cut < -10.0)
        assertTrue(sh.takeReductionDb() > cut)
    }

    @Test fun aQuietPassageIsLiftedWholeAfterALoudOne() {
        val sh = ToneShaper(rate, 2).apply { setGains(6.0, 0.0, 0.0) }
        val loud = sine(440.0, 1.0, seconds = 0.5)
        sh.process(loud, loud.size)
        // Two seconds on, ten release times, the limiter is back to nothing.
        val quiet = sine(440.0, 0.1, seconds = 2.0)
        val before = rmsDb(quiet)
        sh.process(quiet, quiet.size)
        assertEquals(6.0, rmsDb(quiet) - before, 0.1)
    }

    @Test fun theLimiterFallsAtOnceAndRisesOverItsRelease() {
        // A peak twice the ceiling halves the gain on that frame; nothing to catch, it recovers by the release share.
        assertEquals(0.5, ToneShaper.limitStep(1.0, 2 * ToneShaper.CEILING, 0.01), 1e-12)
        assertEquals(0.505, ToneShaper.limitStep(0.5, 0.1, 0.01), 1e-12)
        assertEquals(1.0, ToneShaper.limitStep(1.0, 0.5, 0.01), 1e-12)
    }

    @Test fun thePreGainIsHalfTheEqualizersLargestBoostAndNeverALift() {
        assertEquals(-3.5, ToneShaper.preGainDb(7.0), 1e-9)
        assertEquals(0.0, ToneShaper.preGainDb(-3.0), 1e-9)
    }
}
