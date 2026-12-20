package wasidremin.gmccpa

/** What the settings screen does with the CarPlay screen when it comes to the front. */
internal enum class ResumeCarPlay {
    /** A session runs: bring the CarPlay screen back. */
    RESTORE,
    /** A session runs but the driver opened settings from CarPlay: stay, offer the way back. */
    STAY_ON_SETTINGS,
    /** This screen recorded a session the adapter no longer has: clear it, launch nothing. */
    CLEAR_STALE,
    NONE,
}

/**
 * Pure: whether a settings screen just made takes a CarPlay session as running. [noted] is its own
 * record (set when it brings CarPlay up, cleared by a session-down or a Stop), [live] the adapter
 * session's liveness, which belongs to the process and outlives any one settings screen.
 *
 * 2026-12-20: the settings screen was destroyed at 09:23:52, as the adapter was unplugged for a USB hub
 * (the log did not say why), and the session came up at 09:24:56 with no settings screen alive. The one
 * opened at 09:25:41 started with no record: it stayed on settings, and its Spotify tile answered
 * "Connect your iPhone" four times while CarPlay ran behind the car's home screen, until a Restart.
 */
internal fun adoptsSession(noted: Boolean, live: Boolean): Boolean = noted || live

/**
 * Pure: the choice `MainActivity.onResume` makes. Liveness is [live], never [noted] alone: the record
 * alone relaunched the CarPlay screen over a dead session (black screen, touches `sent=false`,
 * 2026-08-27).
 */
internal fun resumeCarPlay(noted: Boolean, live: Boolean, holdLauncher: Boolean): ResumeCarPlay = when {
    noted && live && holdLauncher -> ResumeCarPlay.STAY_ON_SETTINGS
    noted && live -> ResumeCarPlay.RESTORE
    noted -> ResumeCarPlay.CLEAR_STALE
    else -> ResumeCarPlay.NONE
}

/**
 * Pure: why an Activity is being destroyed, for its `onDestroy` line. [changes] is
 * `Activity.changingConfigurations`. Added 2026-12-20, when the settings screen was destroyed with
 * nothing in the log to say whether it was finished, recreated, or removed by the system.
 */
internal fun destroyReason(finishing: Boolean, changingConfig: Boolean, changes: Int): String = when {
    changingConfig -> "recreated for a configuration change (changes=0x${Integer.toHexString(changes)})"
    finishing -> "finishing (finish(), Back, or its task removed)"
    else -> "by the system (not finishing, no configuration change)"
}
