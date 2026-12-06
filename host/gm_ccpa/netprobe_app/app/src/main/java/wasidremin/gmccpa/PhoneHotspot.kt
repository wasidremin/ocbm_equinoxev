package wasidremin.gmccpa

/**
 * Whether the car's Wi-Fi is joined to an iPhone's Personal Hotspot, for the green link icon the
 * top bar shows then, as the iPhone's own status bar does (owner, 2026-12-04).
 *
 * The network's name is no help (it is whatever the phone is called, and reading it needs the location
 * permission on top), and an iPhone hotspot announces nothing else to the car; what marks one is its
 * addresses: an iPhone hands out
 * 172.20.10.0/28 (itself at 172.20.10.1, mask 255.255.255.240), as reported across Apple's
 * community forums and DHCP captures, so home Wi-Fi never lights the icon. One forum report has
 * iOS 17.2 handing out 192.0.0.x instead; if the icon stays dark on the hotspot, the log line
 * `topbar: car Wi-Fi on an iPhone hotspot: no` says so, and that is where to look.
 */
object PhoneHotspot {
    /** Bench only (`--ez hotspot true` with `topbar_preview`): show the icon on the emulator's own Wi-Fi. */
    @Volatile var bench = false

    /** Pure: [ipv4] are the Wi-Fi network's own IPv4 addresses, 4 bytes each. */
    fun isIphoneHotspot(wifi: Boolean, ipv4: List<ByteArray>): Boolean = wifi && ipv4.any {
        it.size == 4 && it[0] == 172.toByte() && it[1] == 20.toByte() && it[2] == 10.toByte() &&
            (it[3].toInt() and 0xF0) == 0
    }
}
