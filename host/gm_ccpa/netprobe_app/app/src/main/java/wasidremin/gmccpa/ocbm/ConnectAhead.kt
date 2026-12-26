package wasidremin.gmccpa.ocbm

import android.content.Context

/**
 * Connecting ahead of the app (T25 step 2b): at the next power-on the adapter calls the iPhone by itself
 * while the driver has yet to allow the USB device, then waits for this app before CarPlay starts. The app decides, in the config it subscribes with; the adapter keeps the answer on flash
 * for the start it will make alone (`tools/session_supervisor.sh`, `ahead_tick`).
 */
object ConnectAhead {
    private const val FILE = "carplay_screen"
    private const val KEY = "connect_ahead"

    /**
     * How long after power-on a phone may be held with no app. In 47 cold starts from 2026-11-27 to 12-24 the
     * app's hello came within 60 s in 29 and within 180 s in 38; the other nine took over 12 minutes, as when
     * the car wakes with nobody in it, and then the phone should be back on its own Wi-Fi. Not shorter: an
     * iPhone that has been let go often answers no call for one to four minutes (bench, 2026-12-26), and nine of
     * those starts came between 60 and 180 s.
     */
    const val LIMIT_S = 180

    /** Off until the phone is seen to stay: it left some of the bench's sessions within about a minute (2026-12-26). */
    fun enabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, false)

    fun setEnabled(ctx: Context, on: Boolean) =
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY, on).apply()

    /** Pure: the config's line, for an adapter that says it takes it. "" leaves an older adapter's config as it was. */
    fun configLine(on: Boolean, info: String): String =
        if ("\"connect_ahead\":true" in info) "connect_ahead: ${if (on) LIMIT_S else 0}\n" else ""

    /** Pure: the adapter is connecting a phone right now, before any app has subscribed. */
    fun running(info: String): Boolean = "\"ahead\":true" in info
}
