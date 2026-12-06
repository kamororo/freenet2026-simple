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
        const val ACTION_DISCONNECT = "com.renamer.ACT_DISCONNECT"
        const val ACTION_RECONNECT = "com.renamer.ACT_RECONNECT"
        const val ACTION_CONNECT = "com.renamer.ACT_CONNECT"
        const val CHANNEL_ID = "vpn_action"
        const val NOTIF_ID = 3201

        @Volatile private var running = false

        fun pendingIntent(ctx: Context, action: String, requestCode: Int): PendingIntent {
            val i = Intent(ctx, VpnActionService::class.java).setAction(action)
            return PendingIntent.getForegroundService(ctx, requestCode, i,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        }

        fun start(ctx: Context, action: String) {
            try {
                ctx.startForegroundService(Intent(ctx, VpnActionService::class.java).setAction(action))
            } catch (_: Throwable) {
                // Last resort: run the action on a plain thread.
                Thread({ runAction(ctx.applicationContext, action) }, "simple-notif-action").apply { isDaemon = true }.start()
            }
        }

        fun runAction(ctx: Context, action: String) {
            when (action) {
                ACTION_DISCONNECT -> VpnActionReceiver.disconnect(ctx)
                ACTION_RECONNECT -> VpnActionReceiver.reconnectSameSettings(ctx)
                ACTION_CONNECT -> VpnActionReceiver.connectSameSettings(ctx)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ""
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
        } catch (_: Throwable) {}
        if (running) {
            // One action at a time; a second tap while it runs is dropped.
            return START_NOT_STICKY
        }
        running = true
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
