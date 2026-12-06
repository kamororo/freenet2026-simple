package com.renamer

/**
 * v1.19 (user top priority — «مشکل باگ وقتی قطع میکنم وی پی ان رو
 * اما ایکون وی پی ان بالای گوشی میمونه رو حل کن») — the disconnect
 * proof, pure so the JVM suite pins it.
 *
 * THE BUG (v1.18, cNBB device log): «Psiphon stop: proven (:tun
 * worker dead)» proved ONLY that the :tun WORKER was dead — not
 * that the VpnService stopped or the TUN fd closed. Android shows
 * the VPN icon while a VpnService is established; a dead worker +
 * an open TUN fd = no traffic + icon still there. And v1.16's
 * marker was written BEFORE closeTunFd(), so "proven" lied while
 * our fd was still open. Two vacuous-proven paths also existed:
 * stopAndWait returned true at once when nothing was live, and
 * the host==null path returned true without ever checking.
 *
 * THE PROOF (all four, logged): the :tun worker is dead (fresh
 * "proven" marker, written only AFTER closeTunFd +
 * stopForeground/stopSelf) AND the :psiphon service is dead
 * (no running service, death marker written synchronously by
 * onDestroy) AND no VPN transport remains on any network AND the
 * heartbeat is absent/stale. A crashed service can never write
 * a marker — so service-dead + no-VPN-transport + heartbeat-absent
 * ALSO proves (the marker is not the only path). Only when the
 * proof holds may the UI report «disconnected»; otherwise the
 * disconnect re-stops once, waits a bounded grace, re-probes
 * reality, and — if still live — RESTORES the green connected
 * state and logs «disconnect failed — still connected».
 */
object DisconnectProofPure {

    /** The four proof inputs, all observable from the main process. */
    data class ProofInputs(
        val markerProven: Boolean,
        val serviceDead: Boolean,
        val vpnTransportGone: Boolean,
        val heartbeatAbsent: Boolean,
    )

    /** The disconnect is PROVEN when the worker is dead (marker)
     *  and the service is dead and the heartbeat is gone — or,
     *  for a crashed service that never wrote a marker, when the
     *  service is dead AND no VPN transport remains AND the
     *  heartbeat is gone. A live heartbeat vetoes everything:
     *  the service is still proving liveness, so the tunnel may
     *  still be up. */
    fun isProven(inputs: ProofInputs): Boolean {
        if (!inputs.heartbeatAbsent) return false
        if (inputs.markerProven && inputs.serviceDead) return true
        if (inputs.serviceDead && inputs.vpnTransportGone) return true
        return false
    }

    /** Which proof inputs are still missing — for the log line. */
    fun missingReasons(inputs: ProofInputs): List<String> {
        val out = ArrayList<String>()
        if (!inputs.markerProven) out += "no proven marker"
        if (!inputs.serviceDead) out += "service still running"
        if (!inputs.vpnTransportGone) out += "VPN transport still present"
        if (!inputs.heartbeatAbsent) out += "heartbeat still fresh"
        return out
    }
}
