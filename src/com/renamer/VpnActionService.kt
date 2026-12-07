package com.renamer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * v1.28 (item 15) — the connection notification's buttons «قطع»
 * (disconnect) and «اتصال مجدد» (disconnect + connect again with the
 * same settings), working WITHOUT opening the app.
 *
 * The buttons are PendingIntent.getForegroundService intents to this
 * service (a notification action may start a foreground service from
 * the background). The service runs in the MAIN process, where the
 * connect orchestration (SimpleConnect.connectHome, the WARP leg)
 * lives, and stays foreground only while the action runs — so the
 * process cannot be frozen half-way through a reconnect (the old
 * BroadcastReceiver thread could be). One action at a time.
 */
class VpnActionService : Service() {

    companion object {
        const val ACTION_DISCONNECT = NotifActionPure.ACT_DISCONNECT
        const val ACTION_RECONNECT = NotifActionPure.ACT_RECONNECT
        const val ACTION_CONNECT = NotifActionPure.ACT_CONNECT
        const val CHANNEL_ID = "vpn_action"
        const val NOTIF_ID = 3201

        @Volatile private var running = false
        @Volatile private var runningSince = 0L

        private fun alog(ctx: Context, fa: String, en: String) {
            try { AppLog.append(ctx, "simple", fa, en) } catch (_: Throwable) {}
        }

        fun pendingIntent(ctx: Context, action: String, requestCode: Int): PendingIntent {
            val i = Intent(ctx, VpnActionService::class.java).setAction(action)
            return PendingIntent.getForegroundService(ctx, requestCode, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        fun start(ctx: Context, action: String) {
            try {
                ctx.startForegroundService(Intent(ctx, VpnActionService::class.java).setAction(action))
            } catch (t: Throwable) {
                alog(ctx, "اعلان: سرویس عملیات شروع نشد؛ روی رشتهٔ ساده اجرا می‌شود.",
                    "Notification: VpnActionService could not start (${t.javaClass.simpleName}) — running ${NotifActionPure.label(action)} on a plain thread.")
                // Last resort: run the action on a plain thread.
                Thread({ runAction(ctx.applicationContext, action) }, "simple-notif-action").apply { isDaemon = true }.start()
            }
        }

        fun runAction(ctx: Context, action: String) {
            val t0 = System.currentTimeMillis()
            val live = try { SimpleConnect.liveEngine(ctx)?.toString() ?: "none" } catch (_: Throwable) { "?" }
            alog(ctx, "اعلان: اجرای ${NotifActionPure.label(action)} (موتور فعال: $live).",
                "Notification: running ${NotifActionPure.label(action)} (live engine: $live).")
            val result = when (action) {
                ACTION_DISCONNECT -> if (VpnActionReceiver.disconnect(ctx)) "disconnected (proven)" else "disconnect NOT proven"
                ACTION_RECONNECT -> if (VpnActionReceiver.reconnectSameSettings(ctx)) "reconnected" else "reconnect failed"
                ACTION_CONNECT -> if (VpnActionReceiver.connectSameSettings(ctx)) "connected" else "connect failed"
                else -> "ignored (unknown action)"
            }
            alog(ctx, "اعلان: ${NotifActionPure.label(action)} ← $result (${(System.currentTimeMillis() - t0) / 1000} ثانیه).",
                "Notification: ${NotifActionPure.label(action)} → $result (${(System.currentTimeMillis() - t0) / 1000}s).")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ""
        val source = intent?.getStringExtra(NotifActionPure.EXTRA_SOURCE) ?: NotifActionPure.SOURCE_MAIN
        alog(this, "اعلان: دکمهٔ ${NotifActionPure.label(action)} دریافت شد (از $source).",
            "Notification action received in the main process: ${NotifActionPure.label(action)} (from $source).")
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL_ID,
                    AppLanguage.v2rayT(this, "عملیات اتصال", "Connection actions"), NotificationManager.IMPORTANCE_LOW))
            }
            val text = when (action) {
                ACTION_DISCONNECT -> AppLanguage.v2rayT(this, "در حال قطع…", "Disconnecting…")
                else -> AppLanguage.v2rayT(this, "در حال اتصال مجدد…", "Reconnecting…")
            }
            val n = Notification.Builder(this, CHANNEL_ID)
                .setContentTitle("FreeNet2026")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_popup_sync)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            else startForeground(NOTIF_ID, n)
        } catch (t: Throwable) {
            alog(this, "اعلان: سرویس عملیات پیش‌زمینه نشد؛ عمل باز هم اجرا می‌شود.",
                "Notification: VpnActionService startForeground refused (${t.javaClass.simpleName}) — the action still runs.")
        }
        val now = System.currentTimeMillis()
        if (NotifActionPure.dropTap(running, runningSince, now)) {
            // One action at a time; a second tap while it runs is dropped.
            alog(this, "اعلان: ${NotifActionPure.label(action)} نادیده گرفته شد — عمل قبلی هنوز در حال اجراست.",
                "Notification: ${NotifActionPure.label(action)} dropped — the previous action is still running (${(now - runningSince) / 1000}s).")
            return START_NOT_STICKY
        }
        if (running) {
            alog(this, "اعلان: عمل قبلی گیر کرده بود؛ این ضربه اجرا می‌شود.",
                "Notification: the previous action has been running ${(now - runningSince) / 1000}s (stale) — this tap runs anyway.")
        }
        running = true
        runningSince = now
        val app = applicationContext
        Thread({
            try { runAction(app, action) } catch (_: Throwable) {}
            finally {
                running = false
                try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
                stopSelf()
            }
        }, "simple-notif-action").apply { isDaemon = true }.start()
        return START_NOT_STICKY
    }
}
