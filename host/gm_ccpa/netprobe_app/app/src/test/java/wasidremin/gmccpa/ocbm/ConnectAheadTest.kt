package wasidremin.gmccpa.ocbm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T25 step 2b: what the app tells an adapter that can connect ahead of it, and what it reads back. */
class ConnectAheadTest {
    private val takesIt = """{"video":true,"connect_ahead":true,"ahead":false,"devices":[]}"""

    @Test
    fun theChoiceGoesOnlyToAnAdapterThatTakesIt() {
        assertEquals("connect_ahead: 180\n", ConnectAhead.configLine(true, takesIt))
        assertEquals("off is said, so the adapter forgets", "connect_ahead: 0\n", ConnectAhead.configLine(false, takesIt))
        assertEquals("", ConnectAhead.configLine(true, """{"video":true,"devices":[]}"""))
        assertEquals("", ConnectAhead.configLine(true, ""))
    }

    @Test
    fun aConnectUnderWayIsNotTheAbilityToMakeOne() {
        assertFalse(ConnectAhead.running(takesIt))
        assertTrue(ConnectAhead.running(takesIt.replace("\"ahead\":false", "\"ahead\":true")))
        assertFalse(ConnectAhead.running(""))
    }

    /** The adapter's shell reads it with a bare grep, so it must stand at the start of its own line. */
    @Test
    fun theLineKeepsTheDocumentSound() {
        val tail = "wifi_ap: true\nwifi_ssid: ccpa\nwifi_pass: abcdefgh\nwifi_channel: 149\n"
        assertEquals(null, VehicleConfigYaml.structuralError("name: \"x\"\n" + tail + ConnectAhead.configLine(true, takesIt)))
    }
}
