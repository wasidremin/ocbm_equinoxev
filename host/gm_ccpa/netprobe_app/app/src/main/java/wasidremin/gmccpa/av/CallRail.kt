package wasidremin.gmccpa.av

/**
 * What the rail's phone button and its big microphone are while a call is up.
 *
 * The movable in-call pill went on 2026-12-03 (owner: "get rid of that"): its three actions moved
 * onto buttons the rail already had. The phone button answers in green and hangs up in red; the
 * microphone mutes while a call is connected and is Siri again when it ends.
 *
 * The call table is `metadata.rs`'s TEL_ state per call (see [callPhaseOf]): 2 is an incoming call
 * not yet answered, any other code in the table is a call that is dialling, up or on hold.
 */
object CallRail {
    enum class Phone { IDLE, ANSWER, HANG_UP }

    /** SIRI outside a call; during one, the microphone's state, which a tap flips. */
    enum class Mic { SIRI, LIVE, MUTED }

    /** Pure: green to answer while one rings, red to hang up while one is up, grey otherwise. */
    fun phone(calls: Map<String, Int>): Phone = when (callPhaseOf(calls)) {
        CallPhase.NONE -> Phone.IDLE
        CallPhase.RINGING -> Phone.ANSWER
        CallPhase.ACTIVE -> Phone.HANG_UP
    }

    /**
     * Pure: a call connected or dialling makes the microphone a mute button, even while a second
     * call rings over it; a call that only rings leaves it Siri.
     */
    fun mic(calls: Map<String, Int>, muted: Boolean): Mic = when {
        !connected(calls) -> Mic.SIRI
        muted -> Mic.MUTED
        else -> Mic.LIVE
    }

    /**
     * Pure: whether the microphone is still muted after the call table changed. iOS sends no mute
     * read-back to the Telephony HID, so the app keeps the state it toggled, and it ends with the
     * last connected call: the next call starts unmuted, as it does on the phone.
     */
    fun mutedAfter(calls: Map<String, Int>, muted: Boolean): Boolean = muted && connected(calls)

    private fun connected(calls: Map<String, Int>): Boolean = calls.values.any { it != 2 }
}
