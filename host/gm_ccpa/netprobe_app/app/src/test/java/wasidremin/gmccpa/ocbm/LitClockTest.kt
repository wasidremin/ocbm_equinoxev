package wasidremin.gmccpa.ocbm

import org.junit.Assert.assertEquals
import org.junit.Test

class LitClockTest {
    @Test fun timeWithTheScreenOnCounts() {
        val c = LitClock()
        assertEquals(0L, c.look(1_000, lit = true))
        assertEquals(250L, c.look(1_250, lit = true))
        assertEquals(500L, c.look(1_500, lit = true))
    }

    /** 2026-12-11: the port powered at 04:16 with the screens dark, the car started at 05:42. */
    @Test fun anHourAndAHalfInTheDarkLeavesTheWholeWaitForWhenTheScreenComesOn() {
        val c = LitClock()
        var t = 0L
        while (t <= 86 * 60_000L) { c.look(t, lit = false); t += 250 }
        assertEquals(0L, c.look(t, lit = true))
        assertEquals(250L, c.look(t + 250, lit = true))
    }

    @Test fun aStretchCountsOnlyWhenTheScreenWasOnAtBothEnds() {
        val c = LitClock()
        c.look(0, lit = true)
        assertEquals(0L, c.look(250, lit = false))
        assertEquals(0L, c.look(500, lit = true))
        assertEquals(250L, c.look(750, lit = true))
    }

    /** Lit before the head unit slept and lit as it woke: the hours between were not lit time. */
    @Test fun aGapLongerThanAPollIsTheHeadUnitAsleepAndCountsAtMostAFewSeconds() {
        val c = LitClock()
        c.look(0, lit = true)
        assertEquals(LitClock.MAX_STRETCH_MS, c.look(3 * 3_600_000L, lit = true))
    }

    @Test fun theClockNeverRunsBackwards() {
        val c = LitClock()
        c.look(1_000, lit = true)
        assertEquals(0L, c.look(900, lit = true))
    }
}
