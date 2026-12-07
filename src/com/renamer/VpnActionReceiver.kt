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
        // v1.28 (item 15): the actions run in VpnActionService
        // (foreground while they run) — a receiver's process may be
        // frozen/killed as soon as onReceive returns, which cut a
        // RESTART's reconnect short. The receiver only forwards.
        try {
            AppLog.append(appCtx, "simple", "اعلان: پخش «${intent.action}» دریافت شد.",
                "Notification broadcast received: ${intent.action} — forwarding to VpnActionService.")
        } catch (_: Throwable) {}
        when (intent.action) {
            VpnNotification.ACTION_DISCONNECT -> VpnActionService.start(appCtx, VpnActionService.ACTION_DISCONNECT)
            VpnNotification.ACTION_RESTART -> VpnActionService.start(appCtx, VpnActionService.ACTION_RECONNECT)
            VpnNotification.ACTION_CONNECT -> VpnActionService.start(appCtx, VpnActionService.ACTION_CONNECT)
        }
    }

    companion object {
        /** The proven disconnect of every engine (unchanged v1.19
         *  logic). Worker thread only. */
        fun disconnect(ctx: Context): Boolean {
            // v1.7 (audit): the notification disconnect also stops
            // a live WG-rung WARP session.
            // v1.19 (audit BUG-02): the proven disconnect stops
            // Psiphon (with the full proof) AND WARP.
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
            val stopped = proven || !SimpleConnect.isConnected(ctx)
            // v1.33: a stopped connection leaves no notification (WARP 3001,
            // :psiphon 3002, action 3201) — logged by removeAllAfterStop.
            // (disconnectNow already removed them when IT saw the stop; this
            // covers the WARP-only / WG paths that end after it.)
            if (stopped && !proven) VpnNotification.removeAllAfterStop(ctx, "notification «قطع»")
            else if (stopped) VpnNotification.showDisconnected(ctx)
            return stopped
        }

        /** v1.28 (item 15): «اتصال مجدد» — disconnect, then connect
         *  again with the SAME settings the home button uses (the
         *  home method + exit plan via connectHome: a «وارپ» + exit
         *  chain stays a chain, a CDN pick stays that pick). Worker
         *  thread only. Returns the connect result. */
        fun reconnectSameSettings(ctx: Context): Boolean {
            val stopped = disconnect(ctx)
            try {
                AppLog.append(ctx, "simple", "اعلان: اتصال مجدد — مرحلهٔ قطع ${if (stopped) "انجام شد" else "اثبات نشد"}.",
                    "Notification: reconnect — disconnect step ${if (stopped) "done" else "NOT proven"}; connecting again with the home settings.")
            } catch (_: Throwable) {}
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline) {
                if (!SimpleConnect.isConnected(ctx)) break
                try { Thread.sleep(200) } catch (_: InterruptedException) { break }
            }
            if (SimpleConnect.isConnected(ctx)) { openVpnActivity(ctx); return false }
            return connectSameSettings(ctx)
        }

        /** Connect with the home plan (no UI). Opens the app when
         *  the VPN permission is missing. Worker thread only. */
        fun connectSameSettings(ctx: Context): Boolean {
            if (SimpleConnect.isConnected(ctx)) return true
            try {
                if (VpnService.prepare(ctx) != null) { openVpnActivity(ctx); return false }
            } catch (_: Throwable) { openVpnActivity(ctx); return false }
            // The cancel flag is cleared BEFORE the connect (v1.3
            // instant-cancel rule) — a stale flag must never abort it.
            // v1.32: never clear it under a cancelled worker that still
            // holds the claim — wait for it, then clear sequence-checked.
            if (SimpleConnect.isConnectStarting()) {
                val seq = SimpleConnect.cancelSeq
                if (!SimpleConnect.awaitPreviousConnectGone(ctx) || !SimpleConnect.clearCancelIfStill(seq)) {
                    // v1.33: never silent — the v1.32 refusal wrote nothing.
                    try {
                        AppLog.append(ctx, "simple",
                            "اعلان: اتصال مجدد اجرا نشد — اتصال قبلی هنوز در حال توقف است.",
                            "Notification: reconnect NOT started — a previous connect worker still holds the claim (or a newer cancel landed).")
                    } catch (_: Throwable) {}
                    return false
                }
            } else SimpleConnect.clearCancel()
            val ok = try { SimpleConnect.connectHome(ctx) {} } catch (_: Throwable) { false }
            try {
                AppLog.append(ctx, "simple",
                    "اعلان: اتصال مجدد با همان تنظیمات — ${if (ok) "وصل شد" else "ناموفق"}",
                    "Notification: reconnect with the same settings — ${if (ok) "connected" else "failed"}")
            } catch (_: Throwable) {}
            return ok
        }

        fun openVpnActivity(ctx: Context) {
            try {
                val intent = Intent(ctx, SimpleHomeActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                ctx.startActivity(intent)
            } catch (_: Throwable) {}
        }
    }
}
