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

    @Test fun nowPlayingIsLeftAloneOnceTheDriverActsOrThePhoneNeverPlays() {
        assertEquals(AutoPlay.Step.USER_ACTED, AutoPlay.nowPlayingStep(NowPlayingState.PLAY, 1_500, userActed = true))
        assertEquals(AutoPlay.Step.NOT_PLAYING,
            AutoPlay.nowPlayingStep(NowPlayingState.PAUSE, AutoPlay.NOW_PLAYING_WAIT_MS, userActed = false))
    }
}
