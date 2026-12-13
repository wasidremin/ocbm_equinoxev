package wasidremin.gmccpa.av

/**
 * "Play Spotify on connect": how Spotify is brought forward, and when CarPlay is moved on to its
 * Now Playing screen once the music is going.
 *
 * Owner, 2026-12-03: startup left Spotify on its main screen. That was the vision launcher's tap
 * on the Spotify icon, which lands there, and which reported SUCCESS 37 times and FAILED,
 * VERIFY_FAILED or NOT_FOUND 8 times in the car's uploads. The top bar's Spotify tile already opens
 * it with `spotify:` (21 of 21 sent in the same uploads), so startup does the same, and then sends
 * `nowplaying:` once the phone reports playing, for a Spotify that opened on its main screen.
 *
 * Owner, 2026-12-13: startup still goes to Spotify and stops there. Of the three starts uploaded
 * since (2026-12-07 to 2026-12-11), one sent `nowplaying:`; one gave up before the phone played
 * ([NOW_PLAYING_WAIT_MS]), and one was stood down by a second copy of itself ([armsAt]).
 */
object AutoPlay {
    enum class Open { BY_URL, BY_TAP, NOT }

    /** What happens next on the way to Now Playing after the autoplay PLAY. */
    enum class Step { WAIT, OPEN, USER_ACTED, NOT_PLAYING }

    /**
     * How long after PLAY the phone has to report playing before Now Playing is left alone. 8 s
     * until 2026-12-13: on 2026-12-07 the phone reported paused, then stopped, and played 20.1 s
     * after the PLAY with no touch or key in between, so Now Playing was never asked for. Any touch,
     * key, Siri press or top-bar launch in that time still stands it down.
     */
    const val NOW_PLAYING_WAIT_MS = 30_000L

    /**
     * Pure: whether this session-up arms the autoplay. Only a session's first does. The adapter's
     * keying and then the main screen's CarPlay launch each report the session up, and the main
     * screen reports it again on every return to a live session; until 2026-12-13 each one armed
     * it. In the car's logs that sent PLAY 8 to 37 ms after `spotify:` where the one run waits
     * 1.5 s (2026-12-07, 2026-12-11), stood the first run down as "user pressed play/pause" while a
     * phone alert held the audio focus (2026-12-07 22:21), and ran again 36 min into a drive
     * (2026-12-01 22:54; the phone was playing, so it sent nothing; paused, it would have opened
     * Spotify and pressed play).
     */
    fun armsAt(sessionWasUp: Boolean): Boolean = !sessionWasUp

    /** Pure: by URL when the adapter takes one, else the icon tap when Spotify's template is there. */
    fun open(canOpenUrl: Boolean, tapTemplate: Boolean): Open = when {
        canOpenUrl -> Open.BY_URL
        tapTemplate -> Open.BY_TAP
        else -> Open.NOT
    }

    /**
     * Pure: open Now Playing once the phone reports playing, never after the driver has touched the
     * screen or pressed a key (they may be on their way to Maps), and not at all past
     * [NOW_PLAYING_WAIT_MS].
     */
    fun nowPlayingStep(status: Int?, sincePlayMs: Long, userActed: Boolean): Step = when {
        userActed -> Step.USER_ACTED
        status == NowPlayingState.PLAY -> Step.OPEN
        sincePlayMs >= NOW_PLAYING_WAIT_MS -> Step.NOT_PLAYING
        else -> Step.WAIT
    }
}
