package wasidremin.gmccpa.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import wasidremin.gmccpa.nav.ClusterLayout.Slot

/** T32: which card holds the driver display's bottom-right panel when it is left to the app. */
class PanelAutoTest {
    private val idle = PanelAuto.State(turn = false, near = false, call = false, drive = true, media = true)
    private val far = idle.copy(turn = true)
    private val near = far.copy(near = true)

    @Test fun aRouteACallAndNeitherEachPutTheirCardInThePanel() {
        val p = PanelAuto()
        assertEquals(Slot.DRIVE, p.look(0, idle))
        assertEquals(Slot.TURN, p.look(500, far))
        assertEquals(Slot.MEDIA, p.look(1_000, far.copy(call = true)))
        assertEquals(Slot.TURN, p.look(1_500, far))
        assertEquals(Slot.MEDIA, PanelAuto().look(0, idle.copy(call = true)))
    }

    @Test fun nothingMovesWhileATurnIsClose() {
        val p = PanelAuto()
        p.look(0, far)
        // A call comes in on the way into the turn: it waits, and shows on the map meanwhile.
        assertEquals(Slot.TURN, p.look(500, near.copy(call = true)))
        assertEquals(Slot.TURN, p.look(60_000, near.copy(call = true)))
        assertEquals(Slot.MEDIA, p.look(60_500, far.copy(call = true)))
        // It ends on the way into the next one: the turn card is being read on the map, and stays there.
        assertEquals(Slot.MEDIA, p.look(61_000, near))
        assertEquals(Slot.TURN, p.look(90_000, far))
    }

    @Test fun aRouteThatStartsAtATurnTakesThePanelAtOnce() {
        val p = PanelAuto()
        p.look(0, idle)
        assertEquals(Slot.TURN, p.look(500, near))
        // The map window opened in the middle of a route, at a turn.
        assertEquals(Slot.TURN, PanelAuto().look(0, near))
    }

    /** 121 re-routes in the car's logs: the turn gone for 9 ms as a rule, 1.6 s at the most. */
    @Test fun aRerouteDoesNotEmptyThePanel() {
        val p = PanelAuto()
        p.look(0, near)
        assertEquals(Slot.TURN, p.look(10_000, idle))
        assertEquals(Slot.TURN, p.look(11_600, idle))
        assertEquals(Slot.TURN, p.look(11_700, near))
        // The next one is timed from its own start.
        assertEquals(Slot.TURN, p.look(20_000, idle))
        assertEquals(Slot.TURN, p.look(21_999, idle))
        assertEquals(Slot.DRIVE, p.look(22_000, idle))
    }

    @Test fun aCallDoesNotWaitForTheRouteToSettle() {
        val p = PanelAuto()
        p.look(0, far)
        assertEquals(Slot.MEDIA, p.look(500, idle.copy(call = true)))
        assertEquals(Slot.DRIVE, p.look(1_000, idle))
    }

    @Test fun cardsSwitchedOffAreNotGivenThePanel() {
        assertEquals(Slot.MEDIA, PanelAuto().look(0, idle.copy(drive = false)))
        assertNull(PanelAuto().look(0, idle.copy(drive = false, media = false)))
        val p = PanelAuto()
        p.look(0, idle)
        assertEquals(Slot.MEDIA, p.look(500, idle.copy(drive = false)))
    }

    @Test fun theDriveCardTakesThePlaceOfTheCardThatTookThePanel() {
        assertEquals(Slot.TURN, ClusterLayout.seat(Slot.DRIVE, Slot.TURN, auto = true))
        assertEquals(Slot.MEDIA, ClusterLayout.seat(Slot.DRIVE, Slot.MEDIA, auto = true))
        assertEquals(Slot.DRIVE, ClusterLayout.seat(Slot.DRIVE, null, auto = true))
        // The others keep their own, and so does the drive card when Settings chose the panel's card.
        for (d in Slot.values()) {
            assertEquals(Slot.TURN, ClusterLayout.seat(Slot.TURN, d, auto = true))
            assertEquals(Slot.MEDIA, ClusterLayout.seat(Slot.MEDIA, d, auto = true))
            assertEquals(Slot.DRIVE, ClusterLayout.seat(Slot.DRIVE, d, auto = false))
        }
        // So no two cards are ever in one place, whichever holds the panel.
        for (d in Slot.values()) assertEquals(2, Slot.values().filter { it != d }.map { ClusterLayout.seat(it, d, auto = true) }.toSet().size)
    }

    @Test fun onlyTheCardsThatMoveAreFaded() {
        assertEquals(setOf(Slot.DRIVE, Slot.TURN), ClusterLayout.moved(Slot.DRIVE, Slot.TURN))
        assertEquals(Slot.values().toSet(), ClusterLayout.moved(Slot.TURN, Slot.MEDIA))
        assertEquals(setOf(Slot.DRIVE), ClusterLayout.moved(null, Slot.DRIVE))
        assertTrue(ClusterLayout.moved(Slot.TURN, Slot.TURN).isEmpty())
    }
}
