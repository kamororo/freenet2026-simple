package com.renamer

/** 2.21 (ITEM 6) — Monitoring session reports, pure model.
 *
 *  Reports for every section become professional and
 *  complete. One report per session carries:
 *   - connect time + disconnect time, and the duration
 *     connected to the config;
 *   - the disconnect REASON (taxonomy below — never a
 *     guessed sentence, only a code the disconnect path
 *     recorded, or the honest derivation in
 *     [deriveReason]);
 *   - whether the connect went via the reviver engine
 *     ([SessionReport.viaReviver]);
 *   - when the engine was turned ON and when it was
 *     turned OFF around the session ([SessionReport.
 *     engineOnMs] / [engineOffMs], from the engine
 *     on/off event log — [EngineEvent]).
 *
 *  The engine event log itself carries NO origin in any
 *  user-visible string: the on/off time is the fact the
 *  user asked for; the origin ("manual" / "auto-box" /
 *  "auto-off" / "system") is stored for the logic and
 *  diagnostics only. Mechanism silence holds: no line
 *  here explains HOW the engine works.
 *
 *  No Android imports, no org.json — JVM-tested in
 *  TestMain221Mon. The Android halves live in
 *  SessionHistory.kt (the persisted Session fields +
 *  the engine event log in the same prefs store) and
 *  MonitoringBoardPure.kt / Monitoring.kt (rendering).
 *  Localisation follows the board's existing pattern:
 *  fa/en pairs on the card, ru through the explicit
 *  [reasonText]/[sessionDetailLines] ru branch (the
 *  board's L() falls back to English for unmapped
 *  lines, as it always has). */
object SessionReportPure {

    // ---------------------------------------------------------------------------------------------
    // Disconnect-reason taxonomy. Codes are stored; the
    // text is rendered at display time, fa/en/ru.
    // ---------------------------------------------------------------------------------------------

    const val REASON_UNKNOWN = "unknown"
    const val REASON_MANUAL = "manual"
    const val REASON_SWITCHED = "switched"
    const val REASON_INTERNET_LOST = "internet_lost"
    const val REASON_CORE_FAILURE = "core_failure"
    const val REASON_ENGINE_OFF = "engine_off"
    const val REASON_FETCH_FAILED = "fetch_failed"
    const val REASON_CANCELLED = "cancelled"
    const val REASON_CONFIG_DELETED = "config_deleted"
    const val REASON_SMART = "smart"

    /** True when [code] is a recorded reason (not blank
     *  and not the honest "unknown"). */
    fun isKnownReason(code: String): Boolean = when (code) {
        REASON_MANUAL, REASON_SWITCHED, REASON_INTERNET_LOST,
        REASON_CORE_FAILURE, REASON_ENGINE_OFF, REASON_FETCH_FAILED,
        REASON_CANCELLED, REASON_CONFIG_DELETED, REASON_SMART -> true
        else -> false
    }

    /** Display text for a reason code; "" for a blank or
     *  "unknown" code (the caller shows "unknown" only
     *  in the full report, never in the compact line). */
    fun reasonText(code: String, fa: Boolean, ru: Boolean = false): String {
        if (!isKnownReason(code)) return ""
        return when (code) {
            REASON_MANUAL -> if (ru) "Отключено вручную" else if (fa) "قطع دستی" else "Disconnected manually"
            REASON_SWITCHED -> if (ru) "Переключено на другую конфигурацию" else if (fa) "وصل به کانفیگ دیگر" else "Switched to another config"
            REASON_INTERNET_LOST -> if (ru) "Интернет отключился" else if (fa) "اینترنت قطع شد" else "Internet cut off"
            REASON_CORE_FAILURE -> if (ru) "Ошибка ядра" else if (fa) "خطای موتور" else "Core failure"
            REASON_ENGINE_OFF -> if (ru) "Движок выключен" else if (fa) "موتور خاموش شد" else "Engine turned off"
            REASON_FETCH_FAILED -> if (ru) "Ошибка получения/проверки" else if (fa) "دریافت/تست ناموفق" else "Fetch/probe failed"
            REASON_CANCELLED -> if (ru) "Отменено" else if (fa) "لغو شد" else "Cancelled"
            REASON_CONFIG_DELETED -> if (ru) "Конфигурация удалена" else if (fa) "کانفیگ حذف شد" else "Config deleted"
            REASON_SMART -> if (ru) "Отключено Smart" else if (fa) "قطع هوشمند" else "Smart disconnect"
            else -> ""
        }
    }

    /** The reason a finished session is stored with: a
     *  recorded code wins; otherwise an end with an
     *  error is a core failure and a clean end with no
     *  recorded reason is honestly "unknown" — never a
     *  guessed manual disconnect. */
    fun deriveReason(endedWithError: Boolean, reason: String): String =
        when {
            isKnownReason(reason) -> reason
            endedWithError -> REASON_CORE_FAILURE
            else -> REASON_UNKNOWN
        }

    // ---------------------------------------------------------------------------------------------
    // Engine on/off event log. Origin is stored, never
    // shown (see the file doc): the user-visible line is
    // only the on/off fact + the time.
    // ---------------------------------------------------------------------------------------------

    const val ORIGIN_MANUAL = "manual"
    const val ORIGIN_AUTO_BOX = "auto-box"
    const val ORIGIN_AUTO_OFF = "auto-off"
    const val ORIGIN_SYSTEM = "system"

    /** One engine on/off event: [on] true = turned ON,
     *  [atMs] the wall time, [origin] why (stored only). */
    data class EngineEvent(val on: Boolean, val atMs: Long, val origin: String)

    /** The newest ON event's time, or 0 when the log
     *  holds no ON event. [events] may be in any order. */
    fun lastEngineOnMs(events: List<EngineEvent>): Long =
        events.filter { it.on }.maxOfOrNull { it.atMs } ?: 0L

    /** The newest OFF event's time, or 0 when the log
     *  holds no OFF event. [events] may be in any order. */
    fun lastEngineOffMs(events: List<EngineEvent>): Long =
        events.filter { !it.on }.maxOfOrNull { it.atMs } ?: 0L

    /** "HH:mm — موتور روشن شد" / "HH:mm — Engine turned
     *  on". Blank when the event has no time. */
    fun engineEventLine(e: EngineEvent, fa: Boolean, ru: Boolean = false): String {
        if (e.atMs <= 0L) return ""
        val clock = formatClock(e.atMs)
        return if (e.on) {
            if (ru) "$clock — Движок включён" else if (fa) "$clock — موتور روشن شد" else "$clock — Engine turned on"
        } else {
            if (ru) "$clock — Движок выключен" else if (fa) "$clock — موتور خاموش شد" else "$clock — Engine turned off"
        }
    }

    // ---------------------------------------------------------------------------------------------
    // One session's complete report.
    // ---------------------------------------------------------------------------------------------

    /** The report model: everything [SessionHistory.
     *  Session] carries for the report, in pure values
     *  (mapped by MonitoringBoardPure from the stored
     *  session). [endMs] 0 = still open. */
    data class SessionReport(
        val section: String,
        val name: String,
        val protocol: String,
        val gateway: String,
        val startMs: Long,
        val endMs: Long,
        val rxBytes: Long,
        val txBytes: Long,
        val exitIp: String,
        val exitCountry: String,
        val reason: String,
        val viaReviver: Boolean,
        val engineOnMs: Long,
        val engineOffMs: Long,
        val endedWithError: Boolean
    ) {
        val bytes: Long get() = rxBytes + txBytes
        val durationMs: Long get() = durationMs(startMs, endMs)
        val isOpen: Boolean get() = endMs == 0L
    }

    /** Duration in ms; 0 when the end is not after the
     *  start (open session, clock skew, bad record). */
    fun durationMs(startMs: Long, endMs: Long): Long =
        if (endMs > startMs) endMs - startMs else 0L

    /** "HH:mm" for a millis timestamp, "" when unusable. */
    fun formatClock(millis: Long): String = try {
        java.text.SimpleDateFormat("HH:mm", java.util.Locale.US).format(java.util.Date(millis))
    } catch (_: Exception) { "" }

    /** "yyyy-MM-dd HH:mm" for a millis timestamp. */
    fun formatDayTime(millis: Long): String = try {
        java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(millis))
    } catch (_: Exception) { "" }

    /** Mirrors SessionHistory.formatBytes (same
     *  thresholds, same one-decimal form). */
    fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024 * 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f MB", bytes / 1048576.0)
        else -> String.format(java.util.Locale.US, "%.1f GB", bytes / 1073741824.0)
    }

    /** Mirrors SessionHistory.formatDuration (h/m/s).
     *  2.22 (L18): a negative input (clock moved back
     *  while a session is open) clamps to 0 — a duration
     *  never prints as "-5s". */
    fun formatDuration(ms: Long): String {
        val s = maxOf(0L, ms) / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m"
            else -> "${s}s"
        }
    }

    /** The complete report as labelled lines: connect
     *  time, disconnect time (or "still connected"),
     *  duration, disconnect reason (always shown — a
     *  session with no recorded reason says so),
     *  whether the connect went via the reviver engine,
     *  the engine's on/off times when known, data and
     *  exit when measured. Nothing is invented: a
     *  field with no data is left out (except the
     *  reason, which is the report's own honesty line). */
    fun sessionDetailLines(r: SessionReport, fa: Boolean, ru: Boolean = false): List<String> {
        val out = mutableListOf<String>()
        val label = { faText: String, enText: String, ruText: String ->
            if (ru) ruText else if (fa) faText else enText
        }
        if (r.name.isNotBlank()) {
            out += "${label("نام", "Name", "Имя")}: ${r.name}"
        }
        if (r.protocol.isNotBlank()) {
            out += "${label("پروتکل", "Protocol", "Протокол")}: ${r.protocol}"
        }
        if (r.gateway.isNotBlank()) {
            out += "${label("سرور", "Gateway", "Сервер")}: ${r.gateway}"
        }
        out += "${label("اتصال", "Connected", "Подключено")}: ${formatDayTime(r.startMs)}"
        if (r.isOpen) {
            out += "${label("وضعیت", "Status", "Статус")}: ${label("هنوز متصل است", "Still connected", "Всё ещё подключено")}"
            out += "${label("مدت تا حالا", "Duration so far", "Длительность")}: ${formatDuration(System.currentTimeMillis() - r.startMs)}"
        } else {
            out += "${label("قطع", "Disconnected", "Отключено")}: ${formatDayTime(r.endMs)}"
            out += "${label("مدت", "Duration", "Длительность")}: ${formatDuration(r.durationMs)}"
        }
        val reason = if (isKnownReason(r.reason)) reasonText(r.reason, fa, ru)
            else label("نامشخص", "Unknown", "Неизвестно")
        out += "${label("دلیل قطع", "Disconnect reason", "Причина отключения")}: $reason"
        // 2.26 (mechanism silence) — the report never says a
        // session went via the engine, and never lists the
        // engine's on/off timestamps. The fields stay recorded;
        // only the display drops them.
        out += "${label("مصرف", "Data", "Трафик")}: ${formatBytes(r.bytes)}"
        if (r.exitIp.isNotBlank() || r.exitCountry.isNotBlank()) {
            val exit = (if (r.exitCountry.isNotBlank()) r.exitCountry + " " else "") + r.exitIp
            out += "${label("خروج", "Exit", "Выход")}: ${exit.trim()}"
        }
        if (r.endedWithError) {
            out += label("پایان با خطا", "Ended with an error", "Завершено с ошибкой")
        }
        return out
    }

    /** The complete report as one multi-line string
     *  (lines joined with newlines) — what the Card
     *  carries per session. */
    fun sessionDetailText(r: SessionReport, fa: Boolean, ru: Boolean = false): String =
        sessionDetailLines(r, fa, ru).joinToString("\n")
}
