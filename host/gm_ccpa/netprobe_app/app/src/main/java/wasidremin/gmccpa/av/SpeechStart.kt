package wasidremin.gmccpa.av

/**
 * Pure: how many frames a voice track must hold before Android starts playing it, or null to leave
 * Android's own rule, which is the whole buffer.
 *
 * Measured in the car to 2026-12-20, duplicates removed: the first sound came a median 621 ms after
 * a Siri sink opened (122 starts) and 597 ms after a navigation one (30), with 15-16 access units of
 * 30 ms and 41-42 of 10 ms written, which is the 400 ms buffer filling up. The buffer keeps its
 * size, because Siri's silence fill needs the room ([VoiceRouter.TRACK_BUFFER_MIN_MS]); only the
 * point where playing starts moves.
 */
internal fun startFrames(startMs: Long?, rate: Int, bufferFrames: Int): Int? =
    startMs?.let { (rate * it / 1000).toInt() }?.takeIf { it in 1 until bufferFrames }

/**
 * Pure: how close one voice track came to running dry while its stream was arriving. Phone speech
 * arrives as fast as it plays, so what is buffered when playing starts is all there is to cover a
 * late access unit. `AudioTrack.underrunCount` cannot answer this: it also counts the harmless
 * drain when a stream ends.
 */
internal class SpeechCushion {
    private var lastAt = -1L
    private var headAtFill = 0L
    private var filling = true

    /** Least audio left in the track when an access unit arrived; -1 until the track has played. */
    var leastMs = -1L
        private set
    /** Access units that arrived to an empty track: each one is a break in the sound. */
    var ranDry = 0
        private set
    /** Longest wait between two access units while the track was playing. */
    var longestGapMs = 0L
        private set

    /**
     * An access unit arrived at [now], before its own audio is written. [written] and [head] are the
     * frames written to the track and played from it so far.
     */
    fun arrived(now: Long, written: Long, head: Long, rate: Int) {
        val gap = if (lastAt < 0) 0L else now - lastAt
        lastAt = now
        if (gap >= PAUSE_MS) {
            // The stream stopped and another began (two prompts on one open track): not a late unit.
            filling = true
            headAtFill = head
            return
        }
        if (filling) {
            if (head == headAtFill) return   // waiting for its start point, so nothing is draining
            filling = false
        }
        longestGapMs = maxOf(longestGapMs, gap)
        val left = (written - head).coerceAtLeast(0) * 1000 / rate
        if (leastMs < 0 || left < leastMs) leastMs = left
        if (left == 0L) ranDry++
    }

    fun report(): String =
        "least cushion ${if (leastMs < 0) "-" else "${leastMs}ms"}, ran dry $ranDry×, longest AU gap ${longestGapMs}ms"

    companion object {
        /** Android stops waiting on an empty track after about this long and fills it again. */
        const val PAUSE_MS = 1_000L
    }
}
