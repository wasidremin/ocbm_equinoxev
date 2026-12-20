package wasidremin.gmccpa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsResumeTest {

    /** 2026-12-20: a settings screen opened after the one that started the session was destroyed. */
    @Test fun aSettingsScreenMadeWhileASessionRunsBringsCarPlayBack() {
        val noted = adoptsSession(noted = false, live = true)
        assertTrue(noted)
        assertEquals(ResumeCarPlay.RESTORE, resumeCarPlay(noted, live = true, holdLauncher = false))
    }

    @Test fun aSettingsScreenMadeWithNoSessionLaunchesNothing() {
        val noted = adoptsSession(noted = false, live = false)
        assertFalse(noted)
        assertEquals(ResumeCarPlay.NONE, resumeCarPlay(noted, live = false, holdLauncher = false))
    }

    @Test fun settingsOpenedFromCarPlayStayOnSettings() {
        assertEquals(ResumeCarPlay.STAY_ON_SETTINGS, resumeCarPlay(noted = true, live = true, holdLauncher = true))
    }

    /** The record alone relaunched the CarPlay screen over a dead session (2026-08-27). */
    @Test fun aRecordedSessionTheAdapterNoLongerHasIsClearedNotRestored() {
        assertEquals(ResumeCarPlay.CLEAR_STALE, resumeCarPlay(noted = true, live = false, holdLauncher = false))
        assertEquals(ResumeCarPlay.CLEAR_STALE, resumeCarPlay(noted = true, live = false, holdLauncher = true))
    }

    /** After a Stop the record is cleared first, so a session still going down is not brought back. */
    @Test fun withNoRecordOnlyANewScreenTakesTheSession() {
        assertEquals(ResumeCarPlay.NONE, resumeCarPlay(noted = false, live = true, holdLauncher = false))
    }

    @Test fun theDestroyLineSaysWhichOfTheThreeWaysItWent() {
        assertEquals(
            "recreated for a configuration change (changes=0x30)",
            destroyReason(finishing = false, changingConfig = true, changes = 0x30),
        )
        assertTrue(destroyReason(finishing = true, changingConfig = false, changes = 0).startsWith("finishing"))
        assertTrue(destroyReason(finishing = false, changingConfig = false, changes = 0).startsWith("by the system"))
    }
}
