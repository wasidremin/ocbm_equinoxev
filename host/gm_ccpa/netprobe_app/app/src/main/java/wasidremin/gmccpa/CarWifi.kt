package wasidremin.gmccpa

/**
 * Whether the car is on Wi-Fi, any Wi-Fi, for the top bar's Wi-Fi icon (owner, 2026-12-07: home or
 * the phone's hotspot, either will do).
 *
 * It replaced a green link meant only for the iPhone's Personal Hotspot (T42, Play 278), which
 * recognised the hotspot by its addresses, 172.20.10.0/28. The first drive with it (2026-12-07)
 * logged `no` throughout while the car's connection was Wi-Fi: developers on Apple's forums report
 * that since iOS 18 every hotspot client is given 192.0.0.2 instead. The owner did not need to know
 * which network it was, so nothing here reads addresses or names.
 *
 * Pure: the Wi-Fi networks up now, keyed by whatever names one (Android's `Network` in the app, plain
 * values in tests). More than one can be up while the car hands over from home Wi-Fi to the hotspot,
 * so losing one leaves the icon on while another is up.
 */
class CarWifi<K> {
    private val up = HashSet<K>()

    val on: Boolean get() = up.isNotEmpty()

    /** A Wi-Fi network came up; true when that changed [on]. */
    fun up(network: K): Boolean { val was = on; up.add(network); return on != was }

    /** A Wi-Fi network went; true when that changed [on]. */
    fun lost(network: K): Boolean { val was = on; up.remove(network); return on != was }
}
