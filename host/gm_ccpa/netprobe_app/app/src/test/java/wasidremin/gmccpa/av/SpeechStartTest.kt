package wasidremin.gmccpa.av

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechStartTest {
    private val rate = 16_000
    private fun ms(n: Long) = rate * n / 1000

    @Test fun siriAndNavigationStartBeforeTheBufferIsFull() {
        assertEquals(2_400, startFrames(VoiceRouter.Purpose.ASSISTANT.startMs, 16_000, 6_400))
        assertEquals(7_200, startFrames(VoiceRouter.Purpose.NAV.startMs, 48_000, 19_200))
    }

    @Test fun callsAndAlertsKeepAndroidsOwnStart() {
        assertNull(startFrames(VoiceRouter.Purpose.CALL.startMs, 16_000, 6_400))
        assertNull(startFrames(VoiceRouter.Purpose.ALERT.startMs, 48_000, 19_200))
    }

    @Test fun aStartPointTheBufferCannotHoldIsNotAskedFor() {
        assertNull(startFrames(400, 16_000, 6_400))
        assertNull(startFrames(500, 16_000, 6_400))
        assertNull(startFrames(0, 16_000, 6_400))
    }

    @Test fun theFillBeforeTheFirstSoundIsNotALowCushion() {
        val c = SpeechCushion()
        c.arrived(0, written = 0, head = 0, rate = rate)
        c.arrived(600, written = ms(30), head = 0, rate = rate)   // slow decoder start: nothing is playing yet
        c.arrived(630, written = ms(60), head = 0, rate = rate)
        assertEquals(-1L, c.leastMs)
        assertEquals(0, c.ranDry)
        assertEquals(0L, c.longestGapMs)
    }

    @Test fun aLateAccessUnitIsMeasuredAgainstWhatWasLeft() {
        val c = SpeechCushion()
        c.arrived(0, 0, 0, rate)
        c.arrived(30, ms(150), ms(10), rate)
        c.arrived(120, ms(180), ms(100), rate)
        assertEquals(80L, c.leastMs)
        assertEquals(90L, c.longestGapMs)
        assertEquals(0, c.ranDry)
        c.arrived(320, ms(210), ms(210), rate)
        assertEquals(0L, c.leastMs)
        assertEquals(1, c.ranDry)
    }

    /** Two prompts a few seconds apart use one navigation track, which is empty between them. */
    @Test fun thePauseBetweenTwoPromptsIsNotABreakInTheSound() {
        val c = SpeechCushion()
        c.arrived(0, 0, 0, rate)
        c.arrived(30, ms(150), ms(10), rate)
        c.arrived(4_000, ms(180), ms(180), rate)
        c.arrived(4_030, ms(210), ms(180), rate)      // filling again
        assertEquals(140L, c.leastMs)
        assertEquals(0, c.ranDry)
        assertEquals(30L, c.longestGapMs)
        c.arrived(4_200, ms(330), ms(200), rate)      // playing again
        assertEquals(130L, c.leastMs)
    }

    @Test fun theReportSaysWhenATrackNeverPlayed() {
        assertTrue(SpeechCushion().report().startsWith("least cushion -,"))
    }
}
