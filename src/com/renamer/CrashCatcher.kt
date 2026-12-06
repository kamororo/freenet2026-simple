package com.renamer

import android.content.Context
import java.util.concurrent.atomic.AtomicBoolean

/** 1.95 — app-wide crash catcher. The OpenVPN page installed this
 *  handler only in its own onCreate (OpenVpnActivity), so a crash
 *  in any process that never opened that page — e.g. a Firefox
 *  session started from Home or from a widget — left NO record
 *  at all in the app log. The next sudden close is diagnosable
 *  only if the handler is installed wherever the app can start:
 *  HomeActivity.onCreate (the launcher path),
 *  FirefoxVpnService.onCreate (a service/widget start with no
 *  activity) and FirefoxActivity.onCreate.
 *
 *  Behaviour is EXACTLY the old OpenVPN one: one entry in the
 *  app log (fa/en/ru, no provider name — class names are
 *  redacted at write time) with the exception name + message +
 *  first stack lines, then the previous default handler runs so
 *  the crash behaves EXACTLY as before (same dialog, same
 *  process death) — it only records, it never swallows. The
 *  once-per-process guard is shared, so installing from several
 *  entry points never chains the handler twice.
 *
 *  HONEST LIMIT: a NATIVE libbox crash (a segfault inside
 *  libbox.so, like the 1.92 connect crash) never reaches this
 *  handler — there is no Java exception to catch, only a
 *  tombstone in logcat, unreadable without root. This catcher
 *  proves or rules out every JAVA crash; a silent close with
 *  no line in the log after 1.95 points at native code. */
object CrashCatcher {
    private val installed = AtomicBoolean(false)

    /** Install once per process. Safe to call from every entry
     *  point; later calls are no-ops. Never throws. */
    fun install(ctx: Context) {
        if (!installed.compareAndSet(false, true)) return
        try {
            val appCtx = ctx.applicationContext ?: ctx
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                try {
                    val stack = e.stackTrace.take(6).joinToString("\n") { "  at $it" }
                    val raw = "${e.javaClass.simpleName}: ${e.message ?: ""}\n$stack"
                    val clean = raw.replace("TunnelBear", "TB").take(800)
                    // 2.01 — appendSync (commit()): the
                    // process is dying, so an async
                    // apply() may never flush and the
                    // crash line is lost (the 19:18–
                    // 19:23 device log proved exactly
                    // that: two processes, no crash line).
                    AppLog.appendSync(appCtx, "app",
                        "برنامه بسته شد (کرش): $clean",
                        "App crashed: $clean",
                        "Приложение закрылось (сбой): $clean")
                } catch (_: Throwable) {}
                try {
                    prev?.uncaughtException(t, e)
                } catch (_: Throwable) {}
            }
        } catch (_: Throwable) {
            // Installing must never break the entry point that
            // tried to install it; a missing handler only loses
            // the crash record, never the launch.
            installed.set(false)
        }
    }
}
