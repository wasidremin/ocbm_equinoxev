package wasidremin.gmccpa.telemetry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import wasidremin.gmccpa.telemetry.ConnectFacts.Fact

/** T44: the car's own figures on the connection screen. */
class ConnectFactsTest {
    private val hour = 3_600_000L
    private val cap = 85_000.0

    private fun live(battery: Double? = 0.82 * cap, capWh: Double? = cap, temp: Double? = 3.3, metric: Boolean = false, drive: Trip? = null) =
        DriveLive.State(drive, battery, capWh, temp, 0.0, metric, atMs = 0L)
    private fun drive(t1: Long, km: Double = 8.5, whPerKm: Double = 183.0) =
        Trip(Trip.Kind.DRIVE, t1 - hour / 4, t1, 0, 60_000.0, 60_000.0 - km * whPerKm, distM = km * 1000.0, movingS = 700.0, tempC = 3.0)
    private fun charge(t1: Long, from: Double, to: Double) =
        Trip(Trip.Kind.CHARGE, t1 - 6 * hour, t1, 0, from * cap, to * cap, capWh = cap)
    private fun log(vararg t: Trip) = DriveOutlook.History(t.toList())

    @Test fun afterANightOnTheChargerItSaysWhatWentIn() {
        val f = ConnectFacts.of(live(), log(drive(20 * hour), charge(30 * hour, 0.38, 0.82)))
        assertEquals(listOf("BATTERY", "YOUR RANGE", "OUTSIDE", "LAST CHARGE, 38% → 82%"), f.map { it.label })
        assertEquals("82%", f[0].value)
        assertTrue(f[1].value, Regex("\\d+ mi").matches(f[1].value))
        assertEquals("38°F", f[2].value)
        assertEquals("+37 kWh", f[3].value)
    }

    @Test fun withNoChargeSinceItSaysHowTheLastDriveWent() {
        val f = ConnectFacts.of(live(), log(charge(10 * hour, 0.38, 0.82), drive(20 * hour)))
        assertEquals(Fact("3.4 mi/kWh", "LAST DRIVE, 5.3 mi"), f.last())
        // A top-up too small to name does not hide the drive before it.
        assertEquals("LAST DRIVE, 5.3 mi", ConnectFacts.of(live(), log(drive(20 * hour), charge(30 * hour, 0.815, 0.82))).last().label)
    }

    @Test fun aReconnectOnTheRoadSpeaksOfThisDrive() {
        val f = ConnectFacts.of(live(drive = drive(40 * hour, km = 3.4).copy(open = true)), log(charge(30 * hour, 0.38, 0.82)))
        assertEquals("THIS DRIVE, 2.1 mi", f.last().label)
    }

    @Test fun metricCarsReadMetric() {
        val f = ConnectFacts.of(live(metric = true), log(drive(20 * hour)))
        assertTrue(f[1].value, f[1].value.endsWith(" km"))
        assertEquals("3°C", f[2].value)
        assertEquals(Fact("5.5 km/kWh", "LAST DRIVE, 8.5 km"), f[3])
    }

    @Test fun whatTheCarHasNotReportedIsLeftOut() {
        assertTrue(ConnectFacts.of(null, log(drive(hour))).isEmpty())
        assertEquals(listOf("OUTSIDE"), ConnectFacts.of(live(battery = null), null).map { it.label })
        assertEquals(listOf("YOUR RANGE"), ConnectFacts.of(live(capWh = null, temp = null), null).map { it.label })
        // A drive that gained energy (all downhill) has no rate to show.
        assertEquals("OUTSIDE", ConnectFacts.of(live(), log(drive(hour, whPerKm = -20.0))).last().label)
    }
}
