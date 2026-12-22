package wasidremin.gmccpa.ocbm

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChangesTheAppTest {
    /** 2026-12-20: sent at session up, it stood the start's Now Playing down as the driver's touch, 5 of 5. */
    @Test fun theLimitedUiTheAppSendsByItselfIsNotTheDriversInput() {
        assertFalse(changesTheApp(Ocbm.CMD_LIMITED_UI_ON))
        assertFalse(changesTheApp(Ocbm.CMD_LIMITED_UI_OFF))
    }

    @Test fun siriStillCountsAsInput() {
        assertTrue(changesTheApp(Ocbm.CMD_SIRI_DOWN))
        assertTrue(changesTheApp(Ocbm.CMD_SIRI_UP))
    }
}
