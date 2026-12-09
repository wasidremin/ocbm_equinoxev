package wasidremin.gmccpa

/**
 * Pure: which of several things are on now, and whether any is, for a top-bar icon that shows while
 * at least one is. Keyed by whatever names one: Android's `Network` for the Wi-Fi icon
 * ([TopBarVehicleData]), a capture thread for the microphone ([wasidremin.gmccpa.av.CarMic]),
 * plain values in tests.
 *
 * A set rather than a flag because two can overlap, and the icon must not go out when the first
 * of them ends: the car handing over from home Wi-Fi to the phone's hotspot has both networks up
 * for a moment, and a mic recorder stuck in `AudioRecord.read` can outlive the stop while the
 * next gate opens another ([wasidremin.gmccpa.av.MicUplink]).
 */
class ActiveSet<K> {
    private val on = HashSet<K>()

    val any: Boolean get() = on.isNotEmpty()

    /** [key] came on; true when that changed [any]. */
    fun add(key: K): Boolean { val was = any; on.add(key); return any != was }

    /** [key] went off; true when that changed [any]. */
    fun remove(key: K): Boolean { val was = any; on.remove(key); return any != was }
}
