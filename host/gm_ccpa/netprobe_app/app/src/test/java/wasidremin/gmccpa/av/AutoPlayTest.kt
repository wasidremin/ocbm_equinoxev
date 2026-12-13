package wasidremin.gmccpa.av

import org.junit.Assert.assertEquals
import org.junit.Test

class AutoPlayTest {
    @Test fun spotifyOpensByUrlWheneverTheAdapterTakesOneAndByTapOnlyWithout() {
        assertEquals(AutoPlay.Open.BY_URL, AutoPlay.open(canOpenUrl = true, tapTemplate = true))
        assertEquals(AutoPlay.Open.BY_URL, AutoPlay.open(canOpenUrl = true, tapTemplate = false))
        assertEquals(AutoPlay.Open.BY_TAP, AutoPlay.open(canOpenUrl = false, tapTemplate = true))
        assertEquals(AutoPlay.Open.NOT, AutoPlay.open(canOpenUrl = false, tapTemplate = false))
    }

    @Test fun aPhoneAlreadyPlayingAtTheStartGetsNowPlayingAndNoPlay() {
        // 2026-12-13, after the adapter's power cycle: the music went on from before.
        assertEquals(AutoPlay.Start.NOW_PLAYING, AutoPlay.start(NowPlayingState.PLAY, canOpenUrl = true))
        assertEquals(AutoPlay.Start.LEAVE, AutoPlay.start(NowPlayingState.PLAY, canOpenUrl = false))
        assertEquals(AutoPlay.Start.PLAY, AutoPlay.start(NowPlayingState.PAUSE, canOpenUrl = true))
        assertEquals(AutoPlay.Start.PLAY, AutoPlay.start(null, canOpenUrl = true))
    }

    @Test fun nowPlayingIsAskedForBeforeThePhonePlaysAndAgainWhenItDoes() {
        assertEquals(AutoPlay.Step.WAIT, AutoPlay.nowPlayingStep(null, 1_000, userActed = false, askedEarly = false))
        assertEquals(AutoPlay.Step.OPEN_EARLY,
            AutoPlay.nowPlayingStep(NowPlayingState.STOP, AutoPlay.NOW_PLAYING_EARLY_MS, userActed = false, askedEarly = false))
        assertEquals(AutoPlay.Step.WAIT, AutoPlay.nowPlayingStep(NowPlayingState.STOP, 2_000, userActed = false, askedEarly = true))
        // 2026-12-13: the phone played 17.6 s after PLAY.
        assertEquals(AutoPlay.Step.OPEN, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 17_600, userActed = false, askedEarly = true))
    }

    @Test fun aPhoneThatPlaysAtOnceIsAskedOnce() {
        assertEquals(AutoPlay.Step.OPEN, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 500, userActed = false, askedEarly = false))
        assertEquals(AutoPlay.Step.OPEN, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 0, userActed = false, askedEarly = false))
    }

    @Test fun nowPlayingStillOpensForAPhoneThatTakesTwentySecondsToPlay() {
        // 2026-12-07: paused, then stopped, then playing 20.1 s after the PLAY.
        assertEquals(AutoPlay.Step.WAIT, AutoPlay.nowPlayingStep(NowPlayingState.STOP, 20_000, userActed = false, askedEarly = true))
        assertEquals(AutoPlay.Step.OPEN, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 20_100, userActed = false, askedEarly = true))
    }

    @Test fun onlyASessionsFirstSessionUpArmsTheAutoplay() {
        assertEquals(true, AutoPlay.armsAt(sessionWasUp = false))
        // The main screen's report of the same session, and its return to it mid-drive.
        assertEquals(false, AutoPlay.armsAt(sessionWasUp = true))
    }

    @Test fun nowPlayingIsLeftAloneOnceTheDriverActsOrThePhoneNeverPlays() {
        assertEquals(AutoPlay.Step.USER_ACTED, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 1_500, userActed = true, askedEarly = false))
        assertEquals(AutoPlay.Step.USER_ACTED, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 17_600, userActed = true, askedEarly = true))
        assertEquals(AutoPlay.Step.NOT_PLAYING,
            AutoPlay.nowPlayingStep(NowPlayingState.PAUSE, AutoPlay.NOW_PLAYING_WAIT_MS, userActed = false, askedEarly = true))
    }
}
