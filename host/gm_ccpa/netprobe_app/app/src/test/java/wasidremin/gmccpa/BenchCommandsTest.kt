package wasidremin.gmccpa

import android.content.pm.ApplicationInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchCommandsTest {
    @Test fun onlyADebuggableBuildTakesBenchCommands() {
        val play = ApplicationInfo.FLAG_HAS_CODE or ApplicationInfo.FLAG_ALLOW_CLEAR_USER_DATA
        assertFalse(takesBenchCommands(play))
        assertFalse(takesBenchCommands(0))
        assertTrue(takesBenchCommands(play or ApplicationInfo.FLAG_DEBUGGABLE))
    }
}
