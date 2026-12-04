package wasidremin.gmccpa

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneHotspotTest {
    private fun ip(a: Int, b: Int, c: Int, d: Int) = byteArrayOf(a.toByte(), b.toByte(), c.toByte(), d.toByte())

    @Test fun anAddressFromTheIphonesHotspotRangeOnWifiIsTheHotspot() {
        assertTrue(PhoneHotspot.isIphoneHotspot(true, listOf(ip(172, 20, 10, 2))))
        assertTrue(PhoneHotspot.isIphoneHotspot(true, listOf(ip(172, 20, 10, 14))))
    }

    @Test fun homeWifiAndTheNeighbouringAddressesAreNot() {
        assertFalse(PhoneHotspot.isIphoneHotspot(true, listOf(ip(192, 168, 1, 23))))
        assertFalse(PhoneHotspot.isIphoneHotspot(true, listOf(ip(172, 20, 10, 16))))
        assertFalse(PhoneHotspot.isIphoneHotspot(true, listOf(ip(172, 20, 11, 2))))
        assertFalse(PhoneHotspot.isIphoneHotspot(true, emptyList()))
    }

    @Test fun onlyWifiCounts() {
        assertFalse(PhoneHotspot.isIphoneHotspot(false, listOf(ip(172, 20, 10, 2))))
    }
}
