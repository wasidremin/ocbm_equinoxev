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

    @Test fun nowPlayingOpensOnceThePhonePlaysAndWaitsUntilThen() {
        assertEquals(AutoPlay.Step.WAIT, AutoPlay.nowPlayingStep(null, 500, userActed = false))
        assertEquals(AutoPlay.Step.WAIT, AutoPlay.nowPlayingStep(NowPlayingState.PAUSE, 3_000, userActed = false))
        assertEquals(AutoPlay.Step.OPEN, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 1_500, userActed = false))
    }

    @Test fun nowPlayingStillOpensForAPhoneThatTakesTwentySecondsToPlay() {
        // 2026-12-07: paused, then stopped, then playing 20.1 s after the PLAY.
        assertEquals(AutoPlay.Step.WAIT, AutoPlay.nowPlayingStep(NowPlayingState.STOP, 20_000, userActed = false))
        assertEquals(AutoPlay.Step.OPEN, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 20_100, userActed = false))
    }

    @Test fun onlyASessionsFirstSessionUpArmsTheAutoplay() {
        assertEquals(true, AutoPlay.armsAt(sessionWasUp = false))
        // The main screen's report of the same session, and its return to it mid-drive.
        assertEquals(false, AutoPlay.armsAt(sessionWasUp = true))
    }

    @Test fun nowPlayingIsLeftAloneOnceTheDriverActsOrThePhoneNeverPlays() {
        assertEquals(AutoPlay.Step.USER_ACTED, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 1_500, userActed = true))
        assertEquals(AutoPlay.Step.NOT_PLAYING,
            AutoPlay.nowPlayingStep(NowPlayingState.PAUSE, AutoPlay.NOW_PLAYING_WAIT_MS, userActed = false))
    }
}
