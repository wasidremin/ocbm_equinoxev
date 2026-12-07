package wasidremin.gmccpa

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarWifiTest {
    @Test fun theIconComesOnWithTheFirstWifiNetworkAndGoesWithTheLast() {
        val w = CarWifi<String>()
        assertFalse(w.on)
        assertTrue(w.up("home"))
        assertTrue(w.on)
        assertTrue(w.lost("home"))
        assertFalse(w.on)
    }

    @Test fun handingOverFromHomeWifiToTheHotspotNeverTurnsItOff() {
        val w = CarWifi<String>()
        w.up("home")
        assertFalse(w.up("hotspot"))
        assertFalse(w.lost("home"))
        assertTrue(w.on)
    }

    @Test fun repeatedCallbacksForTheSameNetworkChangeNothing() {
        val w = CarWifi<String>()
        w.up("home")
        assertFalse(w.up("home"))
        assertFalse(w.lost("hotspot"))
        assertTrue(w.on)
    }
}
