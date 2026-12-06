package com.renamer

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * v1.29 (item 4) — "is ANY VPN active right now?" for the Scanner
 * section: this app's own session (live or still connecting — our
 * own TUN is invisible to our own UID's network view, because the
 * app excludes itself from it) OR TRANSPORT_VPN on the active network
 * OR on any network ConnectivityManager reports (another app's VPN).
 * The decision itself is VpnScanGatePure.vpnActive (JVM-tested).
 */
object VpnDetect {
    fun isAnyVpnActive(ctx: Context): Boolean {
        val own = try {
            SimpleConnect.isConnected(ctx) || SimpleConnect.isConnectStarting() ||
                WarpIdentity.isAnyVpnOn(ctx)
        } catch (_: Throwable) { false }
        var active = false
        var any = false
        try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            active = try {
                cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            } catch (_: Throwable) { false }
            @Suppress("DEPRECATION")
            any = try {
                cm.allNetworks.any { n ->
                    try { cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
                    catch (_: Throwable) { false }
                }
            } catch (_: Throwable) { false }
        } catch (_: Throwable) {}
        return VpnScanGatePure.vpnActive(own, active, any)
    }
}
