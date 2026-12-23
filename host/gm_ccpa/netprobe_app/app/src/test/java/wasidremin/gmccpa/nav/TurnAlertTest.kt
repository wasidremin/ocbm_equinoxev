package wasidremin.gmccpa.nav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T38: when the turn card pulses. */
class TurnAlertTest {
    private fun turn(index: Int, road: String = "Main St") = RouteGuidance.Maneuver(index = index, type = 2, afterRoadName = road)

    @Test fun itStartsByTimeNotAtAFixedDistance() {
        // In town (11 m/s, 25 mph) from 88 m; on a motorway (31 m/s, 70 mph) from 248 m.
        assertFalse(TurnAlert.due(100, 11.0))
        assertTrue(TurnAlert.due(85, 11.0))
        assertFalse(TurnAlert.due(260, 31.0))
        assertTrue(TurnAlert.due(240, 31.0))
        // Crawling up to it: from 30 m, not from the last 8.
        assertTrue(TurnAlert.due(28, 1.0))
        assertFalse(TurnAlert.due(40, 1.0))
        // With no speed from the car, distance alone.
        assertTrue(TurnAlert.due(50, null))
        assertFalse(TurnAlert.due(80, null))
    }

    /** By time alone the turn drops out of reach again as the driver slows for it (emulator, 2026-12-23). */
    @Test fun brakingIntoTheTurnDoesNotSwitchItOff() {
        val a = TurnAlert()
        assertFalse(a.look(turn(3), 120, 13.0))
        assertTrue(a.look(turn(3), 100, 13.0))
        assertTrue("begins once", a.began)
        for ((left, speed) in listOf(80L to 9.0, 60L to 6.0, 45L to 4.0, 20L to 3.0, 5L to 4.0)) {
            assertTrue("$left m at $speed m/s", a.look(turn(3), left, speed))
            assertFalse(a.began)
        }
        // The next turn starts over.
        assertFalse(a.look(turn(4), 400, 8.0))
        assertTrue(a.look(turn(4), 60, 8.0))
        assertTrue(a.began)
    }

    @Test fun itIsQuietAtARedLightOnTheCornerAndGoesOnAfterIt() {
        val a = TurnAlert()
        assertTrue(a.look(turn(3), 60, 9.0))
        assertFalse(a.look(turn(3), 15, 0.0))
        assertTrue(a.look(turn(3), 14, 2.0))
        assertFalse("the same turn, not announced twice", a.began)
        // Stopped before it ever began: nothing.
        assertFalse(TurnAlert().look(turn(3), 15, 0.0))
    }

    @Test fun aRerouteToATurnFurtherOffEndsIt() {
        val a = TurnAlert()
        assertTrue(a.look(turn(0), 60, 9.0))
        // The phone's distance creeping back is not a new turn; the first turn of a new route is.
        assertTrue(a.look(turn(0), 70, 9.0))
        assertFalse(a.look(turn(0), 500, 9.0))
        assertFalse(a.look(null, 50, 9.0))
        assertFalse(a.look(turn(0), null, 9.0))
    }
}
