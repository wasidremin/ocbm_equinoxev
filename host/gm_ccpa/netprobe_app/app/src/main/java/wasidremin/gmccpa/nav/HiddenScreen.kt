package wasidremin.gmccpa.nav

/**
 * Pure: when the hidden CarAppActivity that [ClusterNav]'s bootstrap opens has stayed in front too
 * long, and which of the app's screens to put back over it. On GM's radio it shows black, and the
 * driver must never be left on it: 2026-12-11 the car woke at 05:42 with it on top, from before the
 * hour uploaded, and the driver looked at it for 52 s with CarPlay not connecting, until they left it
 * for the main screen (`CarApp.Act: Failed to take snapshot of the surface view` 05:43:13, the link up
 * at 05:43:16).
 */
internal object HiddenScreen {
    /**
     * From a bootstrap's launch, when the CarAppActivity still in front means its hand-back did not
     * take: the hand-back is due a second after the launch, and this leaves it a second and a half.
     */
    const val HAND_BACK_MS = 2_500L

    /**
     * How long the CarAppActivity may stay in front once it is resumed, [sinceLaunchMs] after a
     * bootstrap last launched it (null: never). Inside a bootstrap it has until [HAND_BACK_MS] from
     * the launch; resumed with no bootstrap behind it, it has no job and goes at once.
     */
    fun mayStayMs(sinceLaunchMs: Long?): Long =
        if (sinceLaunchMs != null && sinceLaunchMs in 0 until HAND_BACK_MS) HAND_BACK_MS - sinceLaunchMs else 0L

    /** One of this app's tasks: its id and the class of the activity at its root. */
    data class TaskView(val id: Int, val root: String?)

    /**
     * Which of [tasks] to put in front of a CarAppActivity that outstayed [mayStayMs], or null to
     * launch the main screen. The task a bootstrap covered ([coveredTask], passed only inside that
     * bootstrap), else the main screen's, which brings CarPlay back itself when a session is live and
     * reclaims a link that gave up (`MainActivity.onResume`), else CarPlay's. Never the hidden
     * screen's own task, nor the driver display's.
     */
    fun taskToRestore(tasks: List<TaskView>, coveredTask: Int?): Int? {
        val usable = tasks.filter { it.root != ClusterNav.CAR_APP_ACTIVITY && it.root != DRIVER_DISPLAY }
        return usable.firstOrNull { it.id == coveredTask }?.id
            ?: usable.firstOrNull { it.root == MAIN }?.id
            ?: usable.firstOrNull { it.root == CARPLAY }?.id
    }

    // By name, as the task list reports them; a rename fails HiddenScreenTest.
    const val MAIN = "wasidremin.gmccpa.MainActivity"
    const val CARPLAY = "wasidremin.gmccpa.av.CarPlayActivity"
    const val DRIVER_DISPLAY = "wasidremin.gmccpa.nav.DriverDisplayActivity"
}
