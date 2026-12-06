package com.renamer

/**
 * LAN sharing settings-row value — v1.17 item 8(b).
 *
 * The row must show the LAN proxy address/port when sharing is ON
 * (e.g. "روشن — 192.168.1.5:10810") instead of a bare "روشن", so the
 * user can SEE the address other devices must use. The device LAN IP
 * comes from WifiManager (SimpleHomeActivity.lanIp); when it cannot be
 * determined the row shows "روشن — :port" rather than hiding the port.
 * When sharing is OFF the row shows the plain off label.
 */
object PsiphonLanLabelPure {
    fun label(lanOn: Boolean, lanIp: String, httpPort: Int, offLabel: String, onLabel: String): String {
        if (!lanOn) return offLabel
        val ip = lanIp.trim()
        return if (ip.isEmpty()) "$onLabel — :$httpPort" else "$onLabel — $ip:$httpPort"
    }
}
