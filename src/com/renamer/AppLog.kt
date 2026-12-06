package com.renamer

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Central app log (2.43): one persistent, readable
 *  record of what every section did — connection
 *  attempts with engine state, hop types and
 *  results, plus event-level entries for the rest.
 *  Privacy rule: NEVER message text, config links
 *  or keys here — only names, types and outcomes.
 *  The log is a plain readable list; anything
 *  copied out of it must stay safe to share. */
object AppLog {
    private const val PREFS = "renamer_applog"
    private const val KEY = "lines"
    const val CAP = 500

    // 2.22 (M7/U-M5): ONE shared lock for all three
    // writers to the "lines" store (append, appendSync,
    // flushMirrored) — the same pattern as AppLogMirror's
    // synchronized(lock). Without it, two threads
    // interleaving read-modify-write lose lines.
    private val lock = Any()

    /** v1.9 LOGS — centisecond stamps (0.01 s). The old "HH:mm"
     *  stamp could not time a race that kills a tunnel in 507 ms
     *  (SBSt log). Format "HH:mm:ss.SS" — see LogFormatPure, the
     *  single definition of the format (the JVM suite pins it). */
    private fun stamp(): String = try {
        SimpleDateFormat("HH:mm:ss.SS", Locale.US).format(Date())
    } catch (_: Exception) { "" }

    /** Append one precise entry. 2.01 (ITEM 8) — the LOG
     *  LANGUAGE RULE (LogLang): Persian UI logs in ENGLISH,
     *  Russian UI logs in RUSSIAN, English UI logs in
     *  English. NOT the UI language — the old code resolved
     *  fa/en through AppLanguage.t, so a Persian phone got
     *  Persian log lines mixed with English aether lines.
     *  Every caller keeps passing its fa/en(/ru) forms;
     *  the choice happens here, once, for all of them. */
    fun append(ctx: Context, section: String, fa: String, en: String, ru: String = "") {
        try { synchronized(lock) {
            val text = LogLang.logText(AppLanguage.lang(ctx), fa, en, ru) { f, e -> AppLanguage.t(ctx, f, e) }
            val line = "[${stamp()}] [$section] " + text
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val old = sp.getString(KEY, "") ?: ""
            val lines = (if (old.isBlank()) mutableListOf() else old.lines().toMutableList())
            lines += line
            while (lines.size > CAP) lines.removeAt(0)
            sp.edit().putString(KEY, lines.joinToString("\n")).apply()
        } } catch (_: Exception) {}
    }

    /** 2.01 — SYNCHRONOUS append (commit()) for the
     *  crash handler ONLY. append() uses apply(): async,
     *  so a crash line written from the uncaught-
     *  exception handler may never flush before the
     *  process dies — the 19:18–19:23 device log had
     *  two version lines (two processes) and NO crash
     *  line, which is exactly what a lost async write
     *  looks like. commit() blocks until the write
     *  lands, so the record survives the death. Used
     *  ONLY by CrashCatcher — every other caller keeps
     *  append() (a disk write on the UI thread would
     *  jank; the crashing thread is dying anyway). */
    fun appendSync(ctx: Context, section: String, fa: String, en: String, ru: String = "") {
        try { synchronized(lock) {
            // 2.01 (ITEM 8) — same log-language rule as
            // append() (LogLang); only the write differs
            // (commit(), see above).
            val text = LogLang.logText(AppLanguage.lang(ctx), fa, en, ru) { f, e -> AppLanguage.t(ctx, f, e) }
            val line = "[${stamp()}] [$section] " + text
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val old = sp.getString(KEY, "") ?: ""
            val lines = (if (old.isBlank()) mutableListOf() else old.lines().toMutableList())
            lines += line
            while (lines.size > CAP) lines.removeAt(0)
            sp.edit().putString(KEY, lines.joinToString("\n")).commit()
        } } catch (_: Exception) {}
    }

    /** 2.13 (ITEM 2) — UNIFIED LOGGING: the Context the
     *  section loggers mirror into. FirefoxLog
     *  and OvpnEngine.addLog have no Context where they log,
     *  so they call [appendMirror] (no Context needed): the
     *  line is recorded in [AppLogMirror] and flushed here
     *  into the same prefs store [append] writes, in the same
     *  "[HH:mm] [section] text" shape. The Context is the
     *  APPLICATION context (never an Activity): it is held
     *  for the process lifetime, so holding it cannot leak a
     *  page. Bound at app start (logVersionOnce) and again
     *  from each section logger's init; binding flushes any
     *  lines that were recorded before the first bind. */
    @Volatile private var mirrorCtx: Context? = null

    fun bindMirror(ctx: Context) {
        try {
            mirrorCtx = ctx.applicationContext
            flushMirrored()
        } catch (_: Exception) {}
    }

    /** Mirror one already-English section-log line into the
     *  Monitoring log, in addition to the section's own log.
     *  The line is stored verbatim (already in AppLog's
     *  shape, see [AppLogMirror.formatLine]) — no LogLang
     *  resolution: mirrored lines are raw engine text, which
     *  is English by construction. Safe to call before any
     *  bind: the line waits in [AppLogMirror] and flushes on
     *  the next bind. Never throws. */
    fun appendMirror(section: String, text: String) {
        try {
            if (text.isBlank()) return
            AppLogMirror.record(section, text)
            if (mirrorCtx != null) flushMirrored()
        } catch (_: Exception) {}
    }

    private fun flushMirrored() {
        val ctx = mirrorCtx ?: return
        // v1.19 (audit BUG-58): the old code drained the mirror
        // BEFORE writing — a failed flush lost the lines (the
        // comment admitted it). Now the lines are drained only
        // after a successful write; on failure they stay queued
        // for the next flush.
        val lines = AppLogMirror.peek()
        if (lines.isEmpty()) return
        try { synchronized(lock) {
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val old = sp.getString(KEY, "") ?: ""
            val stored = (if (old.isBlank()) mutableListOf() else old.lines().toMutableList())
            stored += lines
            while (stored.size > CAP) stored.removeAt(0)
            sp.edit().putString(KEY, stored.joinToString("\n")).apply()
        } } catch (_: Exception) {
            // The lines stay queued — a failed flush must not
            // crash the logger that called us, and must not lose
            // the lines. The section's own log still holds them.
            return
        }
        AppLogMirror.drain(lines.size)
    }

    fun text(ctx: Context): String = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "") ?: ""
    } catch (_: Exception) { "" }

    /** 1.98 — the app version, once per process, at startup
     *  (WelcomeActivity). A pasted log then proves which
     *  version ran — the 1.96-vs-1.97 question could never
     *  be answered from the log before 1.98 (no version
     *  line existed anywhere). Guarded by a process-local
     *  flag, so activity recreations never duplicate it. */
    @Volatile private var versionLogged = false

    fun logVersionOnce(ctx: Context) {
        try {
            bindMirror(ctx)
            if (versionLogged) return
            versionLogged = true
            val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            val name = pi.versionName ?: ""
            @Suppress("DEPRECATION")
            val code = pi.versionCode
            if (name.isBlank()) return
            val fa = "نسخه $name ($code)"
            val en = "Version $name ($code)"
            append(ctx, "app", fa, en)
        } catch (_: Exception) {}
    }

    /** 1.61 — one stored log line's kind, for
     *  RENDER-time styling only. The stored format
     *  stays "[HH:mm] [section] text" (CAP 500) —
     *  nothing here changes what is stored; other
     *  sections read it as before. Pure, so the JVM
     *  test asserts it on real 1.60 log lines.
     *
     *  SUMMARY: the lines a human reads first —
     *  "[✓]"/"[✗]" results and stage headers
     *  ("AETHER:", "GOOL:", "H3:", "H2:", "دریافت…",
     *  "اسکن…", "جلسهٔ…"). Checked FIRST: a summary
     *  line may mention "aether" and still be a
     *  summary ("[✓] GOOL H2 …").
     *  ENGINE: raw aether engine lines — timestamped
     *  "[2026-…T…Z … aether]" or containing
     *  "aether]"/"aether::". These render dimmer +
     *  smaller so they do not drown the summary.
     *  OTHER: anything else (plain section lines). */
    enum class LogLineKind { SUMMARY, ENGINE, OTHER }

    fun classifyLine(line: String): LogLineKind {
        // Strip the stored "[HH:mm:ss.SS] [section] " prefix (v1.9
        // centiseconds) or the old v1.8 "[HH:mm] [section] " prefix;
        // a line without it (e.g. the WG dialog's WgLog
        // part) is classified as-is.
        val text = line.replaceFirst(
            Regex("^\\[\\d{2}:\\d{2}(:\\d{2}\\.\\d{2})?\\] \\[[^\\]]+\\] "), "")
        if (text.startsWith("[\u2713") || text.startsWith("[\u2717") ||
            text.startsWith("AETHER:") || text.startsWith("GOOL:") ||
            text.startsWith("GOOL ") || text.startsWith("H3:") ||
            text.startsWith("H2:") || text.startsWith("H3 ") ||
            text.startsWith("H2 ") || text.startsWith("XRAY:") ||
            text.startsWith("Xray ") || text.startsWith("دریافت") ||
            text.startsWith("اسکن") || text.startsWith("جلسهٔ") ||
            // 2.01 (ITEM 8) — the log-language rule writes
            // these stage headers in English now ("Fetching
            // free WARP…", "Ping test done…"); the Persian
            // prefixes above stay for old stored lines.
            text.startsWith("Fetching") || text.startsWith("Scanning") ||
            text.startsWith("Session") || text.startsWith("Ping test") ||
            text.startsWith("Tunnel test")
        ) return LogLineKind.SUMMARY
        if (text.startsWith("[20") || text.contains("aether]") ||
            text.contains("aether::")
        ) return LogLineKind.ENGINE
        return LogLineKind.OTHER
    }

    /** 1.61 — render stored lines for display: summary
     *  lines full color + bold ("[✓]" lines keep the
     *  win-green of 2.68), raw engine lines dimmer +
     *  smaller. ALL lines are kept — nothing is
     *  dropped, only styled. [isDark] picks the
     *  dark/light palette. Never throws: on any
     *  failure the plain joined text is returned. */
    fun styledLog(lines: List<String>, isDark: Boolean): CharSequence {
        return try {
            val raw = lines.joinToString("\n")
            val sb = android.text.SpannableStringBuilder(raw)
            var start = 0
            for (line in lines) {
                val end = start + line.length
                when (classifyLine(line)) {
                    LogLineKind.SUMMARY -> {
                        if (line.contains("[\u2713]")) {
                            val winGreen = if (isDark) "#66BB6A" else "#2E7D32"
                            sb.setSpan(
                                android.text.style.ForegroundColorSpan(
                                    android.graphics.Color.parseColor(winGreen)),
                                start, end,
                                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        }
                        sb.setSpan(
                            android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                            start, end,
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    LogLineKind.ENGINE -> {
                        val dim = if (isDark) "#8A8FA3" else "#757575"
                        sb.setSpan(
                            android.text.style.ForegroundColorSpan(
                                android.graphics.Color.parseColor(dim)),
                            start, end,
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        sb.setSpan(
                            android.text.style.RelativeSizeSpan(0.85f),
                            start, end,
                            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    LogLineKind.OTHER -> {
                    }
                }
                start = end + 1
            }
            sb
        } catch (_: Exception) {
            lines.joinToString("\n")
        }
    }

    fun clear(ctx: Context) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
        } catch (_: Exception) {}
    }

    /** 1.52 — remove ONLY the lines matching [pred] (the
     *  [warp]/wireguard lines for the WG log dialog's Clear
     *  button). clear() deletes the WHOLE key — every
     *  section's lines — so it must never be called for a
     *  per-section clear. */
    fun clearMatching(ctx: Context, pred: (String) -> Boolean) {
        try {
            val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val old = sp.getString(KEY, "") ?: ""
            if (old.isBlank()) return
            val kept = old.lines().filter { !pred(it) }
            if (kept.size == old.lines().size) return
            if (kept.isEmpty()) sp.edit().remove(KEY).apply()
            else sp.edit().putString(KEY, kept.joinToString("\n")).apply()
        } catch (_: Exception) {}
    }

    /** Config type label for a link, for precise log
     *  entries. Never returns the link itself.
     *  2.01 (ITEM 8) — this label is interpolated into
     *  BOTH slots of the connect lines
     *  (VpnActivity.appLogBegin/appLogEvent), so a
     *  Persian label here leaked Persian into the
     *  English log line. It follows the LOG rule now
     *  (LogLang): English under a Persian UI, Russian
     *  under a Russian UI. Protocol names are the same
     *  in every language. */
    fun cfgType(ctx: Context, link: String): String {
        return try {
            val lang = AppLanguage.lang(ctx)
            fun lbl(fa: String, en: String, ru: String): String =
                LogLang.logText(lang, fa, en, ru) { f, e -> AppLanguage.t(ctx, f, e) }
            when {
                XraySpeedtest.isGroup(link) -> lbl("گروه", "Group", "Группа")
                XraySpeedtest.isChain(link) -> lbl("زنجیره", "Chain", "Цепочка")
                XraySpeedtest.isCustom(link) -> lbl("کاستوم", "Custom", "Свой")
                link.startsWith("vless://") -> {
                    val low = link.lowercase()
                    when {
                        low.contains("security=reality") -> "VLESS Reality"
                        low.contains("type=ws") -> "VLESS WS"
                        low.contains("type=grpc") -> "VLESS gRPC"
                        else -> "VLESS"
                    }
                }
                link.startsWith("vmess://") -> "VMess"
                link.startsWith("trojan://") -> "Trojan"
                link.startsWith("ss://") -> "Shadowsocks"
                link.startsWith("hysteria2://") || link.startsWith("hy2://") -> "Hysteria2"
                link.startsWith("WARP::") -> "WARP (MASQUE)"
                link.startsWith("masque://") -> "MASQUE"
                link.startsWith("tuic://") -> "TUIC"
                link.startsWith("socks://") || link.startsWith("http://") -> lbl("پروکسی", "Proxy", "Прокси")
                else -> lbl("نامشخص", "Unknown", "Неизвестно")
            }
        } catch (_: Exception) { "Unknown" }
    }

}
