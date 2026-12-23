package wasidremin.gmccpa.nav

/**
 * When the turn card pulses for the turn ahead (T38, enigy/carlink's idea).
 *
 * It starts by time, not distance: the same 100 m is a glance away at a crossing and long gone on a
 * motorway. Once started it stays on for that turn: a driver braking into it goes slower and slower, and
 * by time alone the turn would drop out of reach again just as it arrives. While the car stands it is
 * quiet, or it would pulse through a red light on the corner.
 */
class TurnAlert {
    private var turn: Any? = null
    private var fromM = 0L

    /** This turn's alert has just begun: once a turn, for the log. */
    var began = false
        private set

    /** Whether to pulse now, with [next] the turn ahead, [leftM] to it and the car's speed where it is known. */
    fun look(next: RouteGuidance.Maneuver?, leftM: Long?, speedMps: Double?): Boolean {
        began = false
        if (next == null || leftM == null || leftM < 0) { turn = null; return false }
        // Another turn, or the same place in a new list after a re-route: further off than it was.
        val key = listOf(next.index, next.type, next.afterRoadName)
        if (turn != null && (key != turn || leftM > fromM + SLACK_M)) turn = null
        if (turn == null) {
            if (!due(leftM, speedMps)) return false
            turn = key; fromM = leftM; began = true
        }
        return speedMps == null || speedMps >= DriveCard.STOPPED_MPS
    }

    companion object {
        /** It starts this long before the turn: about 90 m in town, 250 m on a motorway. */
        const val AHEAD_S = 8.0
        /** Crawling up to a turn, it starts from here however long the rest takes. */
        const val MIN_M = 30.0
        /** With no speed from the car. */
        const val BLIND_M = 60.0
        /** The phone's distance may creep back this much without being another turn. */
        const val SLACK_M = 20L

        /** Pure: a turn [leftM] ahead is close enough to start for. */
        fun due(leftM: Long, speedMps: Double?): Boolean = when {
            speedMps == null -> leftM <= BLIND_M
            speedMps < DriveCard.STOPPED_MPS -> false
            else -> leftM <= maxOf(speedMps * AHEAD_S, MIN_M)
        }
    }
}
