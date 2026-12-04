package wasidremin.gmccpa.av

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Which [CallPhase] a `metadata.rs` TEL_ state table maps to, and what the rail's phone and mic
 * buttons are in it ([CallRail]). All pure: no Android, no threads.
 */
class CallPhaseTest {
    @Test fun anEmptyTableIsNoCall() {
        assertEquals(CallPhase.NONE, callPhaseOf(emptyMap()))
    }

    @Test fun incomingUnconnectedCallRings() {
        assertEquals(CallPhase.RINGING, callPhaseOf(mapOf("a" to 2)))
    }

    @Test fun connectedCallIsActive() {
        assertEquals(CallPhase.ACTIVE, callPhaseOf(mapOf("a" to 1)))
    }

    @Test fun ringingBeatsActiveWhenBothPresent() {
        assertEquals(CallPhase.RINGING, callPhaseOf(mapOf("a" to 1, "b" to 2)))
    }

    @Test fun endedCallReturnsToNone() {
        val calls = mutableMapOf("a" to 2)
        assertEquals(CallPhase.RINGING, callPhaseOf(calls))
        calls.remove("a")
        assertEquals(CallPhase.NONE, callPhaseOf(calls))
    }

    @Test fun thePhoneButtonAnswersInGreenAndHangsUpInRed() {
        assertEquals(CallRail.Phone.IDLE, CallRail.phone(emptyMap()))
        assertEquals(CallRail.Phone.ANSWER, CallRail.phone(mapOf("a" to 2)))
        assertEquals(CallRail.Phone.HANG_UP, CallRail.phone(mapOf("a" to 4)))
        assertEquals(CallRail.Phone.HANG_UP, CallRail.phone(mapOf("a" to 1)))
        assertEquals(CallRail.Phone.ANSWER, CallRail.phone(mapOf("a" to 4, "b" to 2)))
    }

    @Test fun theMicIsSiriUntilACallIsConnectedThenMutes() {
        assertEquals(CallRail.Mic.SIRI, CallRail.mic(emptyMap(), false))
        assertEquals(CallRail.Mic.SIRI, CallRail.mic(mapOf("a" to 2), false))
        assertEquals(CallRail.Mic.LIVE, CallRail.mic(mapOf("a" to 4), false))
        assertEquals(CallRail.Mic.MUTED, CallRail.mic(mapOf("a" to 4), true))
        assertEquals(CallRail.Mic.LIVE, CallRail.mic(mapOf("a" to 1), false))
    }

    @Test fun aSecondCallRingingOverAMutedOneKeepsTheMicMuted() {
        val calls = mapOf("a" to 4, "b" to 2)
        assertEquals(CallRail.Mic.MUTED, CallRail.mic(calls, CallRail.mutedAfter(calls, true)))
    }

    @Test fun theMuteEndsWithTheLastConnectedCall() {
        assertEquals(false, CallRail.mutedAfter(emptyMap(), true))
        assertEquals(false, CallRail.mutedAfter(mapOf("b" to 2), true))
        assertEquals(true, CallRail.mutedAfter(mapOf("a" to 5), true))
    }
}
