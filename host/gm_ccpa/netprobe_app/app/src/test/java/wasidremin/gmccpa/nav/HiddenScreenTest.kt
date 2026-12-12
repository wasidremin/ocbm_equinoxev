package wasidremin.gmccpa.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import wasidremin.gmccpa.nav.HiddenScreen.TaskView

/** The hidden CarAppActivity a bootstrap opens is black on GM's radio: it must never be left in front (2026-12-11). */
class HiddenScreenTest {
    private val hidden = TaskView(7, ClusterNav.CAR_APP_ACTIVITY)
    private val main = TaskView(3, wasidremin.gmccpa.MainActivity::class.java.name)
    private val carPlay = TaskView(5, wasidremin.gmccpa.av.CarPlayActivity::class.java.name)
    private val driverDisplay = TaskView(9, DriverDisplayActivity::class.java.name)

    @Test fun insideABootstrapTheHiddenScreenHasUntilTheHandBackIsPlainlyLate() {
        assertEquals(HiddenScreen.HAND_BACK_MS - 200, HiddenScreen.mayStayMs(200))
        assertEquals(1L, HiddenScreen.mayStayMs(HiddenScreen.HAND_BACK_MS - 1))
    }

    /** 05:42: the car woke with it on top and no bootstrap for hours. */
    @Test fun withNoBootstrapBehindItTheHiddenScreenGoesAtOnce() {
        assertEquals(0L, HiddenScreen.mayStayMs(null))
        assertEquals(0L, HiddenScreen.mayStayMs(HiddenScreen.HAND_BACK_MS))
        assertEquals(0L, HiddenScreen.mayStayMs(5 * 3_600_000L))
        assertEquals(0L, HiddenScreen.mayStayMs(-1))
    }

    @Test fun aBootstrapThatDidNotHandBackReturnsTheScreenItCovered() {
        assertEquals(carPlay.id, HiddenScreen.taskToRestore(listOf(hidden, main, carPlay), coveredTask = carPlay.id))
    }

    /** The main screen brings CarPlay back itself when a session is live, and reclaims a link that gave up. */
    @Test fun otherwiseTheMainScreenComesForward() {
        assertEquals(main.id, HiddenScreen.taskToRestore(listOf(hidden, carPlay, main), coveredTask = null))
        assertEquals(main.id, HiddenScreen.taskToRestore(listOf(hidden, carPlay, main), coveredTask = 42))
        assertEquals(carPlay.id, HiddenScreen.taskToRestore(listOf(hidden, carPlay), coveredTask = null))
    }

    @Test fun neverTheHiddenScreenItselfNorTheDriverDisplay() {
        assertEquals(main.id, HiddenScreen.taskToRestore(listOf(hidden, driverDisplay, main), coveredTask = hidden.id))
        assertEquals(main.id, HiddenScreen.taskToRestore(listOf(driverDisplay, main), coveredTask = driverDisplay.id))
        assertNull(HiddenScreen.taskToRestore(listOf(hidden, driverDisplay), coveredTask = null))
    }

    @Test fun theScreensAreNamedAsTheTaskListReportsThem() {
        assertEquals(wasidremin.gmccpa.MainActivity::class.java.name, HiddenScreen.MAIN)
        assertEquals(wasidremin.gmccpa.av.CarPlayActivity::class.java.name, HiddenScreen.CARPLAY)
        assertEquals(DriverDisplayActivity::class.java.name, HiddenScreen.DRIVER_DISPLAY)
    }

    @Test fun withNoTaskOfTheAppsOwnTheMainScreenIsLaunched() {
        assertNull(HiddenScreen.taskToRestore(emptyList(), coveredTask = null))
    }
}
