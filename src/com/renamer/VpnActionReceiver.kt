package com.renamer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build

/**
 * Notification actions for the VPN status notification
 * (see VpnNotification). Explicit broadcasts to this
 * receiver, so exported=false in the manifest is fine.
 *
 * - DISCONNECT: stops VpnClientService the same way the
 *   activities do (STOP intent + stopService) and
 *   cancels the ongoing notification.
 * - CONNECT: if not already running, (re)connects the app's own
 *   method (auto = best of WARP / Psiphon, or the
 *   single engine chosen in Settings) on a worker thread.
 *   Background start only works when VpnService.prepare()
 *   returns null, i.e. the user has connected at least once
 *   from the app and the VPN permission is already granted;
 *   otherwise the home page opens instead so the user can
 *   grant it there.
 * - RESTART: disconnect, then connect again IMMEDIATELY. A
 *   delayed restart (e.g. 800ms) cannot be done reliably here:
 *   a BroadcastReceiver's process may be killed as soon as
 *   onReceive returns, so a Handler.postDelayed posted here is
 *   best-effort at best and usually never fires.
 *
 * Starting the service from a receiver while the app is
 * in the background uses startForegroundService on
 * API 26+ (the service calls startForeground
 * immediately in onStartCommand, so the 5-second
 * foreground deadline is met). Delivering the STOP
 * intent to an already-running service via startService
 * is the same pattern the activities already use.
 */
class VpnActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent?) {
        if (ctx == null || intent == null) return
        val appCtx = ctx.applicationContext
        when (intent.action) {
            VpnNotification.ACTION_DISCONNECT -> disconnect(appCtx)
            VpnNotification.ACTION_CONNECT -> connect(appCtx, intent.getStringExtra("link"))
            // v1.19 (audit BUG-02): RESTART waits for the
            // disconnect PROOF before connecting — the old code
            // connected immediately, so connect() returned early
            // on isConnected and nothing restarted.
            VpnNotification.ACTION_RESTART -> Thread({
                disconnect(appCtx)
                val deadline = System.currentTimeMillis() + 10_000L
                while (System.currentTimeMillis() < deadline) {
                    if (!SimpleConnect.isConnected(appCtx)) break
                    try { Thread.sleep(250) } catch (_: InterruptedException) { break }
                }
                if (SimpleConnect.isConnected(appCtx)) openVpnActivity(appCtx)
                else connect(appCtx)
            }, "simple-notif-restart").apply { isDaemon = true }.start()
        }
    }

    private fun disconnect(ctx: Context) {
        // v1.7 (audit): the notification disconnect also stops
        // a live WG-rung WARP session — before this fix it only
        // stopped the service, so a WG-rung session (which has
        // no service) kept running after a notification
        // disconnect, and its "warp" history row stayed open.
        // v1.19 (audit BUG-02): the old code never stopped
        // Psiphon at all — it showed "disconnected" while the
        // TUN kept carrying traffic. The proven disconnect
        // stops Psiphon (with the full proof) AND WARP.
        val proven = try { SimpleConnect.disconnectNow(ctx) } catch (_: Throwable) { false }
        try { WgDirect.disconnect(ctx) } catch (_: Throwable) {}
        try { SessionHistory.end(ctx, null, "warp") } catch (_: Throwable) {}
        try {
            val stop = Intent(ctx, VpnClientService::class.java).apply {
                action = "STOP"
                putExtra("stop_gen", VpnClientService.sessionGen)
            }
            try { ctx.startService(stop) } catch (_: Throwable) {}
        } catch (_: Throwable) {}
        VpnClientService.isRunning = false
        VpnClientService.currentName = null
        VpnClientService.emergencyConfig = null
        // Only claim "disconnected" when the stop was proven —
        // an unproven stop leaves the notification honest.
        if (proven || !SimpleConnect.isConnected(ctx)) VpnNotification.showDisconnected(ctx)
    }

    /** SIMPLE APP: the notification CONNECT / RESTART action.
     *  No v2ray config, no chain, no proxy-only mode here — it just
     *  (re)connects the app's own method (auto = best of WARP /
     *  Psiphon, or the single engine chosen in Settings), on a
     *  worker thread. If VPN permission was never granted, the home
     *  page opens instead so the user can grant it there. */
    private fun connect(ctx: Context, linkOverride: String? = null) {
        if (VpnClientService.isRunning) return
        if (SimpleConnect.isConnected(ctx)) return
        try {
            if (VpnService.prepare(ctx) != null) {
                openVpnActivity(ctx)
                return
            }
        } catch (_: Throwable) {
            openVpnActivity(ctx)
            return
        }
        // Clear the cancel flag synchronously BEFORE spawning
        // the worker (v1.3 instant-cancel rule) — a stale
        // flag from a cancelled attempt must never abort
        // this fresh connect.
        SimpleConnect.clearCancel()
        Thread({
            try {
                val method = SimpleConnect.method(ctx)
                val single = SimpleConnect.engineForMethod(method)
                val ok = if (single != null) SimpleConnect.connectSingle(ctx, single)
                else SimpleConnect.connectAuto(ctx, {}) is SimpleConnect.AutoResult.Connected
                if (!ok) {
                    try {
                        android.widget.Toast.makeText(ctx,
                            "ناموفق بود، دوباره تلاش کنید.",
                            android.widget.Toast.LENGTH_SHORT).show()
                    } catch (_: Throwable) {}
                }
            } catch (_: Throwable) {}
        }, "simple-notif-connect").apply { isDaemon = true }.start()
    }
    private fun openVpnActivity(ctx: Context) {
        try {
            val intent = Intent(ctx, SimpleHomeActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            ctx.startActivity(intent)
        } catch (_: Throwable) {}
    }
}
