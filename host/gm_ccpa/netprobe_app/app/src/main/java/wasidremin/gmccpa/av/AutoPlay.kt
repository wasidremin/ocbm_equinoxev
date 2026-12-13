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
 * ([NOW_PLAYING_WAIT_MS]), and one was stood down by a second copy of itself ([armsAt]). The same
 * day, with Play 280, Now Playing still missed every start: the phone played 17.6 s after PLAY and the
 * driver had tapped the screen 0.3 s before ([NOW_PLAYING_EARLY_MS]), and after an adapter power
 * cycle the music went on from before, which got nothing at all ([start]).
 */
object AutoPlay {
    enum class Open { BY_URL, BY_TAP, NOT }

    /** What the start does at its look at the phone, before any PLAY. */
    enum class Start { PLAY, NOW_PLAYING, LEAVE }

    /** What happens next on the way to Now Playing. */
    enum class Step {
        WAIT,
        /** Ask before the phone plays, and keep watching for it to play. */
        OPEN_EARLY,
        /** The phone plays: ask, and stop. */
        OPEN,
        USER_ACTED,
        NOT_PLAYING,
    }

    /**
     * How long after PLAY Now Playing is first asked for, whether the phone plays yet or not. The
     * phone is slow to play: since 2026-11-26, 4.8 to 20.2 s after PLAY (13 starts, median 8.3 s),
     * and on 2026-12-13 the driver, 17.3 s into the wait on Spotify's main screen, tapped the screen
     * 0.3 s before the music started, which stood Now Playing down. Asked this early, Now Playing may
     * show the app that played last until Spotify plays; the second ask, once it plays, is Spotify's.
     */
    const val NOW_PLAYING_EARLY_MS = 1_500L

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
     * Pure: a phone already playing gets no PLAY, only Now Playing, when the adapter takes URLs. Until
     * 2026-12-13 it got nothing: that morning, after the adapter was power-cycled, the music went on
     * from before and CarPlay stayed where it was.
     */
    fun start(status: Int?, canOpenUrl: Boolean): Start = when {
        status != NowPlayingState.PLAY -> Start.PLAY
        canOpenUrl -> Start.NOW_PLAYING
        else -> Start.LEAVE
    }

    /**
     * Pure: the next step toward Now Playing, [sinceMs] after the start's PLAY, or after its look at a
     * phone already playing. Ask at [NOW_PLAYING_EARLY_MS] ([askedEarly] once done) and again when the
     * phone reports playing; never once the driver has touched the screen, pressed a key or opened
     * something (they may be on their way to Maps), and not past [NOW_PLAYING_WAIT_MS].
     */
    fun nowPlayingStep(status: Int?, sinceMs: Long, userActed: Boolean, askedEarly: Boolean): Step = when {
        userActed -> Step.USER_ACTED
        status == NowPlayingState.PLAY -> Step.OPEN
        !askedEarly && sinceMs >= NOW_PLAYING_EARLY_MS -> Step.OPEN_EARLY
        sinceMs >= NOW_PLAYING_WAIT_MS -> Step.NOT_PLAYING
        else -> Step.WAIT
    }
}
