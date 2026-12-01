package wasidremin.gmccpa.sound

import org.junit.Assert.assertEquals
import org.junit.Test
import wasidremin.gmccpa.sound.SpeedLoudness.Gains

class SpeedLoudnessTest {
    private fun near(e: Gains, a: Gains) {
        assertEquals(e.volumeDb, a.volumeDb, 1e-9); assertEquals(e.bassDb, a.bassDb, 1e-9); assertEquals(e.trebleDb, a.trebleDb, 1e-9)
    }

    @Test fun nothingInTownAndEachStepADecibelOnTheMotorway() {
        near(Gains(0.0, 0.0, 0.0), SpeedLoudness.target(30.0, 10))
        near(Gains(5.0, 1.5, 1.0), SpeedLoudness.target(110.0, 5))
        near(Gains(6.0, 1.8, 1.2), SpeedLoudness.target(100.0, 6))
        // Half way from 40 to 100 km/h, half the step's lift.
        near(Gains(3.0, 0.9, 0.6), SpeedLoudness.target(70.0, 6))
        near(Gains(0.0, 0.0, 0.0), SpeedLoudness.target(120.0, 0))
        near(SpeedLoudness.target(120.0, SpeedLoudness.MAX_STEP), SpeedLoudness.target(120.0, 99))
    }

    @Test fun aChangeOfSpeedGlidesAtADecibelASecond() {
        val from = Gains(0.0, 0.0, 0.0); val to = Gains(5.0, 1.5, 1.0)
        near(Gains(1.0, 1.0, 1.0), SpeedLoudness.glide(from, to, 1.0))
        near(to, SpeedLoudness.glide(Gains(4.9, 1.4, 0.9), to, 1.0))
        // A long gap (a paused stream) moves it no more than one second's worth.
        near(Gains(1.0, 1.0, 1.0), SpeedLoudness.glide(from, to, 30.0))
        // Down as smoothly as up: braking to a stop never drops the music in one step.
        near(Gains(4.0, 0.5, 0.0), SpeedLoudness.glide(to, from, 1.0))
    }

    @Test fun aChangeOfTheSettingIsHeardAtOnce() {
        val now = Gains(3.0, 0.9, 0.6); val to = SpeedLoudness.target(110.0, 7)
        near(to, SpeedLoudness.follow(now, to, 0.02, settingChanged = true))
        near(SpeedLoudness.glide(now, to, 0.02), SpeedLoudness.follow(now, to, 0.02, settingChanged = false))
    }

    @Test fun theThreeOldLevelsCarryOverAndAnUnknownIsTheDefault() {
        assertEquals(0, SpeedLoudness.fromKey("off"))
        assertEquals(3, SpeedLoudness.fromKey("gentle"))
        assertEquals(6, SpeedLoudness.fromKey("strong"))
        assertEquals(8, SpeedLoudness.fromKey("8"))
        assertEquals(10, SpeedLoudness.fromKey("14"))
        assertEquals(SpeedLoudness.DEFAULT, SpeedLoudness.fromKey(null))
        assertEquals(SpeedLoudness.DEFAULT, SpeedLoudness.fromKey("loud"))
        assertEquals("Off", SpeedLoudness.label(0))
        assertEquals("7", SpeedLoudness.label(7))
    }

    @Test fun theLogLineIsNumbersOnly() {
        assertEquals("loudness by speed (5): 105 km/h, volume +4.7 dB, bass +1.4 dB, treble +0.9 dB, limiter -2.3 dB",
            SpeedLoudness.describe(105.0, Gains(4.7, 1.4, 0.94), 5, -2.31))
    }
}
