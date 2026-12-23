package wasidremin.gmccpa.telemetry

import android.content.Context
import android.os.SystemClock
import wasidremin.gmccpa.ProbeLog
import java.io.File
import java.util.concurrent.Executors

/**
 * The drive log ([TripStore]) as the screens read it: loaded off the main thread, kept, and loaded
 * again only when the file has changed. The driver display's drive card and the connection screen
 * ([ConnectFacts]) share the one copy.
 */
object DriveLog {
    private val log by lazy { ProbeLog.sub("cluster") }
    private val io by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "drive-history").apply { isDaemon = true } } }
    @Volatile private var history: DriveOutlook.History? = null
    @Volatile private var stamp: String? = null
    private var checkedAt = 0L

    /** What is loaded now, or null before the first load; looks at the file at most every [everyMs]. Main thread. */
    fun history(ctx: Context, everyMs: Long): DriveOutlook.History? {
        val now = SystemClock.elapsedRealtime()
        if (checkedAt == 0L || now - checkedAt >= everyMs) {
            checkedAt = now
            val app = ctx.applicationContext
            val dir = TripStore.dirUnder(app.getExternalFilesDir(null) ?: app.filesDir)
            io.execute {
                runCatching {
                    val f = File(dir, "trips.ndjson")
                    val s = "${f.length()}:${f.lastModified()}"
                    if (s != stamp) {
                        val h = DriveOutlook.History(TripStore(dir).load())
                        history = h
                        stamp = s
                        log.i("drive card: drive log read, ${h.samples.size} drives usable, ${h.index.repeated.size} repeated routes")
                    }
                }.onFailure { log.w("drive card: drive log unreadable (${it.javaClass.simpleName})") }
            }
        }
        return history
    }
}
