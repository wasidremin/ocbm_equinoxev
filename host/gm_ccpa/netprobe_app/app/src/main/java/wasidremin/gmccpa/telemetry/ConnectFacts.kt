package wasidremin.gmccpa.telemetry

import android.content.Context
import wasidremin.gmccpa.ProbeLog
import java.util.Locale
import kotlin.math.roundToInt

/**
 * What the connection screen says about the car while the driver waits for CarPlay (T44): the battery,
 * how far it really goes, the temperature outside, and the last thing that happened to the battery, a
 * charge or a drive. A good start still takes about 12 s from the Allow tap (2026-12-22), and until now
 * the screen had only the wait itself to show.
 *
 * All of it is on the car already ([DriveLive], [DriveLog]); nothing is asked of the phone or the network.
 */
object ConnectFacts {
    /** One figure and the small word under it. */
    data class Fact(val value: String, val label: String)

    /** Less than this went in: a top-up not worth naming, so the last drive is. */
    const val WORTH_WH = 1_000.0

    /** Pure: the facts, left to right; one the car has not reported is left out. */
    fun of(live: DriveLive.State?, log: DriveOutlook.History?): List<Fact> {
        if (live == null) return emptyList()
        val metric = live.metric
        val cap = live.capWh?.takeIf { it > 1000.0 }
        val battery = live.batteryWh?.takeIf { it.isFinite() && it >= 0.0 }
        return buildList {
            if (cap != null && battery != null) add(Fact("${percent(battery, cap)}%", "BATTERY"))
            DriveOutlook.range(DriveOutlook.Input(live.drive, battery, cap, live.tempC, live.speedMps), log)
                ?.let { add(Fact(DriveSummary.distance(it.m, metric, 0), "YOUR RANGE")) }
            live.tempC?.let { add(Fact(DriveSummary.temperature(it, metric), "OUTSIDE")) }
            last(live, log?.drives.orEmpty(), cap)?.let { add(it) }
        }
    }

    /** Pure: the drive under way, else whichever came last, the last charge or the last drive. */
    private fun last(live: DriveLive.State, trips: List<Trip>, cap: Double?): Fact? {
        live.drive?.let { return drive(it, "THIS DRIVE", live.metric) }
        val drive = trips.lastOrNull { it.kind == Trip.Kind.DRIVE && !it.open && it.distM >= TripRecorder.MIN_DRIVE_M }
        val charge = TripStats.sessions(trips).lastOrNull { it.addedWh >= WORTH_WH }
        if (charge == null || (drive != null && drive.t1 > charge.t1)) return drive?.let { drive(it, "LAST DRIVE", live.metric) }
        val kwh = charge.addedWh / 1000.0
        val of = charge.capWh?.takeIf { it > 1000.0 } ?: cap
        return Fact("+%.${if (kwh < 9.95) 1 else 0}f kWh".format(Locale.US, kwh),
            "LAST CHARGE" + (of?.let { ", ${percent(charge.b0, it)}% → ${percent(charge.b1, it)}%" } ?: ""))
    }

    private fun drive(t: Trip, name: String, metric: Boolean): Fact? {
        val rate = TripStats.whPerKm(t)?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        return Fact("${DriveSummary.rate(rate, metric)} ${DriveSummary.rateUnit(metric)}", "$name, ${DriveSummary.distance(t.distM, metric)}")
    }

    private fun percent(wh: Double, cap: Double): Int = (wh / cap * 100.0).roundToInt().coerceIn(0, 100)

    /** What the settings screen last showed, for the CarPlay screen that takes the wait over from it. */
    @Volatile var shown: List<Fact> = emptyList()
        private set
    private var logged: List<String> = emptyList()

    /** The facts now. Main thread; one log line, numbers only, when a figure joins or leaves. */
    fun look(ctx: Context): List<Fact> {
        val f = of(DriveLive.fresh(System.currentTimeMillis()), DriveLog.history(ctx, LOG_CHECK_MS))
        shown = f
        val kinds = f.map { it.label.substringBefore(',') }
        if (kinds != logged) {
            logged = kinds
            ProbeLog.sub("startup").i("waiting screen: " + f.joinToString("; ") { "${it.label.lowercase(Locale.US)} ${it.value}" }.ifEmpty { "nothing about the car yet" })
        }
        return f
    }

    /** A charge the head unit slept through is written to the log in the first seconds after it wakes. */
    private const val LOG_CHECK_MS = 2_000L
}
