package wasidremin.gmccpa.ocbm

/**
 * Pure: how long a wait has run with the screen on. The wait for the adapter's USB permission gives up
 * after ten minutes, and the permission dialog is held back while the screen is dark, so dark minutes
 * counted against it only ran the wait out before anyone could answer: 2026-12-11, the car powered the
 * USB port at 04:16 with the screens off, the wait gave up in the dark, and at 05:42 the driver
 * started the car to an app that was no longer trying (`usb-claim FAILED (no claimable adapter in
 * 10 min — last state: present-no-permission)`). Counting only lit time, the wait is still running
 * when the screen comes on, and raises the dialog then.
 *
 * Fed by looks at the wait's poll, each with the time (`elapsedRealtime`) and whether the screen is
 * on. The stretch between two looks counts only when both saw the screen on, and only up to
 * [MAX_STRETCH_MS]: a poll comes every quarter second, so a longer gap is the head unit asleep, which
 * is never lit time.
 */
class LitClock {
    private var litMs = 0L
    private var lastAt = -1L
    private var lastLit = false

    /** A look at [nowMs] with the screen [lit]; the lit time so far. */
    fun look(nowMs: Long, lit: Boolean): Long {
        if (lastAt >= 0 && lastLit && lit) litMs += (nowMs - lastAt).coerceIn(0L, MAX_STRETCH_MS)
        lastAt = nowMs
        lastLit = lit
        return litMs
    }

    companion object {
        const val MAX_STRETCH_MS = 5_000L
    }
}
