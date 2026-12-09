package wasidremin.gmccpa

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveSetTest {
    @Test fun theWifiIconComesOnWithTheFirstNetworkAndGoesWithTheLast() {
        val w = ActiveSet<String>()
        assertFalse(w.any)
        assertTrue(w.add("home"))
        assertTrue(w.any)
        assertTrue(w.remove("home"))
        assertFalse(w.any)
    }

    @Test fun handingOverFromHomeWifiToTheHotspotNeverTurnsItOff() {
        val w = ActiveSet<String>()
        w.add("home")
        assertFalse(w.add("hotspot"))
        assertFalse(w.remove("home"))
        assertTrue(w.any)
    }

    @Test fun repeatedCallbacksForTheSameNetworkChangeNothing() {
        val w = ActiveSet<String>()
        w.add("home")
        assertFalse(w.add("home"))
        assertFalse(w.remove("hotspot"))
        assertTrue(w.any)
    }

    /** A recorder stuck in `AudioRecord.read` (MicUplink's "capture thread still alive" warning) beside the next gate's. */
    @Test fun theMicStaysOnWhileAStuckRecorderOrTheNextOneIsOpen() {
        val mic = ActiveSet<Int>()
        assertTrue(mic.add(1))
        assertFalse(mic.add(2))
        assertFalse(mic.remove(1))
        assertTrue(mic.any)
        assertTrue(mic.remove(2))
        assertFalse(mic.any)
    }

    /** A capture whose recorder never opened still closes in MicUplink's `finally`: nothing to turn off. */
    @Test fun closingACaptureThatNeverOpenedChangesNothing() {
        val mic = ActiveSet<Int>()
        assertFalse(mic.remove(3))
        assertFalse(mic.any)
    }
}
