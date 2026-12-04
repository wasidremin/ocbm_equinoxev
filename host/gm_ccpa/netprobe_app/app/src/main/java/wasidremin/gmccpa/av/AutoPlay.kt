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
 */
object AutoPlay {
    enum class Open { BY_URL, BY_TAP, NOT }

    /** What happens next on the way to Now Playing after the autoplay PLAY. */
    enum class Step { WAIT, OPEN, USER_ACTED, NOT_PLAYING }

    /** How long after PLAY the phone has to report playing before Now Playing is left alone. */
    const val NOW_PLAYING_WAIT_MS = 8_000L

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
