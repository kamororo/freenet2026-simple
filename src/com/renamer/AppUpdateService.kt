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
import android.os.PowerManager

/**
 * v1.28 (items 1+2) — the update download as a FOREGROUND service.
 *
 * ROOT CAUSE (user report 2026-12-07 01:26: "the download stops when
 * the app is minimized"): v1.26/1.27 ran the download on AppUpdater's
 * daemon executor with NO foreground component in the process. Once
 * the home activity left the screen the main process became a cached
 * background process — Android's cached-app freezer (Android 12+)
 * freezes such a process and background network is restricted, so
 * the read loop simply stopped until the user came back.
 *
 * This service holds the process in the foreground (ongoing
 * notification with the % and a «لغو» action) for exactly as long as
 * AppUpdater's state is DOWNLOADING, plus a partial wake lock, and
 * posts a final "tap to install" notification when the verified file
 * is ready. The download engine itself (Range resume, SHA-256 / ZIP
 * CRC verify — v1.27) is unchanged: AppUpdater still owns it; this
 * service only keeps it alive and mirrors its progress.
 */
class AppUpdateService : Service() {

    companion object {
        const val ACTION_START = "com.renamer.UPDATE_DL_START"
        const val ACTION_CANCEL = "com.renamer.UPDATE_DL_CANCEL"
        const val CHANNEL_ID = "update_download"
        const val NOTIF_ID = 3101
        const val NOTIF_DONE_ID = 3102

        /** Start (or re-attach) the foreground keeper. Never throws. */
        fun start(ctx: Context) {
            try {
                val i = Intent(ctx, AppUpdateService::class.java).setAction(ACTION_START)
                ctx.startForegroundService(i)
            } catch (t: Throwable) {
                try { AppLog.append(ctx, "simple",
                    "بروزرسانی: سرویس دانلود پس‌زمینه شروع نشد (${t.javaClass.simpleName}) — دانلود فقط با برنامهٔ باز ادامه می‌یابد.",
                    "Update: background download service did not start (${t.javaClass.simpleName}) — the download continues only while the app is open.") } catch (_: Exception) {}
            }
        }

        fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    nm.createNotificationChannel(NotificationChannel(
                        CHANNEL_ID, AppLanguage.v2rayT(ctx, "دانلود بروزرسانی", "Update download"),
                        NotificationManager.IMPORTANCE_LOW))
                }
            } catch (_: Throwable) {}
        }
    }

    private var lastNotifMs = 0L
    private var lastPercent = -1
    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile private var finished = false

    private val listener = object : AppUpdater.Listener {
        override fun onUpdateState(state: AppUpdater.State) {
            when (state.phase) {
                AppUpdater.Phase.DOWNLOADING -> {
                    val now = System.currentTimeMillis()
                    if (UpdateDialogPure.notifDue(lastNotifMs, now, state.percent != lastPercent)) {
                        lastNotifMs = now
                        lastPercent = state.percent
                        try {
                            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                                .notify(NOTIF_ID, buildProgress(state))
                        } catch (_: Throwable) {}
                    }
                }
                AppUpdater.Phase.DONE, AppUpdater.Phase.FAILED, AppUpdater.Phase.IDLE -> finish(state)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        // The foreground promise is kept FIRST on every start
        // (startForegroundService requires it within 5 s).
        val s = AppUpdater.state
        try {
            val n = buildProgress(s)
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIF_ID, n)
            }
        } catch (_: Throwable) {}
        if (intent?.action == ACTION_CANCEL) {
            AppUpdater.cancelDownload()
            return START_NOT_STICKY
        }
        finished = false
        AppUpdater.addListener(listener)
        if (wakeLock == null) {
            try {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "freenet:update-download").apply {
                    setReferenceCounted(false)
                    acquire(30L * 60 * 1000)
                }
            } catch (_: Throwable) {}
        }
        if (s.phase != AppUpdater.Phase.DOWNLOADING) finish(s)
        return START_NOT_STICKY
    }

    private fun finish(state: AppUpdater.State) {
        if (finished) return
        finished = true
        try { AppUpdater.removeListener(listener) } catch (_: Throwable) {}
        try { wakeLock?.release() } catch (_: Throwable) {}
        wakeLock = null
        try {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {}
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
            if (state.phase == AppUpdater.Phase.DONE) {
                nm.notify(NOTIF_DONE_ID, buildFinal(
                    AppLanguage.v2rayT(this, "دانلود نسخه ${state.version} کامل شد", "Version ${state.version} downloaded"),
                    AppLanguage.v2rayT(this, "برای نصب بزنید — فایل در پوشه Download ذخیره شد", "Tap to install — saved in the Download folder")))
            } else if (state.phase == AppUpdater.Phase.FAILED && state.error != "cancelled") {
                nm.notify(NOTIF_DONE_ID, buildFinal(
                    AppLanguage.v2rayT(this, "دانلود بروزرسانی ناموفق بود", "Update download failed"),
                    AppLanguage.v2rayT(this, "برای ادامهٔ دانلود برنامه را باز کنید", "Open the app to resume the download")))
            }
        } catch (_: Throwable) {}
        stopSelf()
    }

    private fun openAppIntent(): PendingIntent {
        val open = Intent(this, SimpleHomeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("open_update_dialog", true)
        }
        return PendingIntent.getActivity(this, 41, open,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun builder(): Notification.Builder = Notification.Builder(this, CHANNEL_ID)

    private fun buildProgress(s: AppUpdater.State): Notification {
        val fa = !AppLanguage.isEnglish(this)
        val cancel = Intent(this, AppUpdateService::class.java).setAction(ACTION_CANCEL)
        val cancelPi = PendingIntent.getForegroundService(this, 42, cancel,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val title = if (fa) "دانلود نسخه ${s.version}" else "Downloading version ${s.version}"
        return builder()
            .setContentTitle(title)
            .setContentText(UpdateDialogPure.notifText(s.percent, s.done, s.total, fa))
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setProgress(100, s.percent.coerceIn(0, 100), s.total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .addAction(0, if (fa) "لغو دانلود" else "Cancel download", cancelPi)
            .build()
    }

    private fun buildFinal(title: String, text: String): Notification =
        builder()
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setAutoCancel(true)
            .setContentIntent(openAppIntent())
            .build()

    override fun onDestroy() {
        try { AppUpdater.removeListener(listener) } catch (_: Throwable) {}
        try { wakeLock?.release() } catch (_: Throwable) {}
        super.onDestroy()
    }
}
