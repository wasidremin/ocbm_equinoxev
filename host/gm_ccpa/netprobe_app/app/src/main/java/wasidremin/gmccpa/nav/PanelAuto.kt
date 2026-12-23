package wasidremin.gmccpa.nav

/**
 * Which card holds the driver display's bottom-right panel when Settings leaves it to the app
 * ("Automatic", T32): the call while there is one, this app's turn card during a route, the drive
 * card otherwise. The cards that are not in the panel stay on the map, so nothing is lost by a switch
 * ([ClusterLayout.seat] says where).
 *
 * [look] is the whole rule, a function of what it is told and when; [ClusterLayout.look] feeds it.
 */
class PanelAuto {
    /** What there is to show now. [turn] is a turn on this app's own card, [near] one inside [TurnCard.NEAR_M]. */
    data class State(
        val turn: Boolean,
        val near: Boolean,
        val call: Boolean,
        val drive: Boolean,
        val media: Boolean,
    )

    private var held: ClusterLayout.Slot? = null
    private var looked = false
    private var turnUp = false
    private var turnGoneAt = 0L

    /** The card for the panel at [nowMs] (any clock that only goes forward). */
    fun look(nowMs: Long, s: State): ClusterLayout.Slot? {
        val turnIsNew = s.turn && !turnUp
        if (turnUp && !s.turn) turnGoneAt = nowMs
        turnUp = s.turn
        val want = want(s)
        val keep = looked && held != want && when {
            // The driver is reading the turn: nothing moves, in the panel or on the map, until it is
            // past. A turn that has only just come up is not being read yet, so it takes the panel at once.
            s.near && !turnIsNew -> true
            // A re-route drops the turn for a moment.
            held == ClusterLayout.Slot.TURN && !s.turn && !s.call -> nowMs - turnGoneAt < SETTLE_MS
            else -> false
        }
        looked = true
        if (!keep) held = want
        return held
    }

    companion object {
        /**
         * How long the turn may be gone before the route counts as over. In the car's logs a re-route
         * took the turn away for a median 9 ms and 1.6 s at the most (121 of them, to 2026-12-22).
         */
        const val SETTLE_MS = 2_000L

        /** Pure: the card that belongs in the panel for [s], before any holding still. */
        fun want(s: State): ClusterLayout.Slot? = when {
            s.call -> ClusterLayout.Slot.MEDIA
            s.turn -> ClusterLayout.Slot.TURN
            s.drive -> ClusterLayout.Slot.DRIVE
            s.media -> ClusterLayout.Slot.MEDIA
            else -> null
        }
    }
}
