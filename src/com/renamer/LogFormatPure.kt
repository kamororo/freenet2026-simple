package com.renamer

/**
 * v1.9 LOGS — centisecond timestamps, pure form.
 *
 * The user's order (2026-12-05 ~04:32): "صدم به صدم ثانیه" — every log line
 * carries a 0.01 s timestamp. The old stamp was "HH:mm" (one-minute
 * resolution); the SBSt log proved that is useless for diagnosing a race
 * that kills a tunnel in 507 ms.
 *
 * FORMAT: "HH:mm:ss.SS" — e.g. "04:27:40.91". SS is the centisecond
 * (milliseconds / 10, two digits). The stamp is computed from epoch millis
 * with plain arithmetic (no SimpleDateFormat) so the JVM suite tests the
 * exact function the app uses. [AppLog.stamp] and
 * [AppLogMirror.stampNow] use the same pattern string; this object is the
 * single definition of the format.
 *
 * BACKWARD COMPAT: stored lines from v1.8 keep the old "[HH:mm]" stamp.
 * [AppLog.classifyLine] accepts both shapes; [isCentisecondStamp] /
 * [isMinuteStamp] distinguish them for tests and for the log-link parser.
 */
object LogFormatPure {

    /** "HH:mm:ss.SS" — 11 chars. */
    fun formatStamp(epochMs: Long): String {
        val msOfDay = ((epochMs % 86_400_000L) + 86_400_000L) % 86_400_000L
        val h = (msOfDay / 3_600_000L).toInt()
        val m = ((msOfDay % 3_600_000L) / 60_000L).toInt()
        val s = ((msOfDay % 60_000L) / 1_000L).toInt()
        val cs = ((msOfDay % 1_000L) / 10L).toInt()
        return "%02d:%02d:%02d.%02d".format(h, m, s, cs)
    }

    /** "04:27:40.91" -> true; "04:27" -> false. */
    fun isCentisecondStamp(stamp: String): Boolean =
        stamp.length == 11 && stamp[2] == ':' && stamp[5] == ':' &&
            stamp[8] == '.' && stamp.all { it.isDigit() || it == ':' || it == '.' }

    /** Old v1.8 shape "04:27". */
    fun isMinuteStamp(stamp: String): Boolean =
        stamp.length == 5 && stamp[2] == ':' &&
            stamp.all { it.isDigit() || it == ':' }

    /** Either stamp shape is accepted by the log parser. */
    fun isKnownStamp(stamp: String): Boolean =
        isCentisecondStamp(stamp) || isMinuteStamp(stamp)

    /** Elapsed time between two epoch-millis readings, in centiseconds. */
    fun elapsedCentiseconds(startMs: Long, endMs: Long): Long = (endMs - startMs) / 10L

    /** "1.42s" / "507ms" — the compact elapsed rendering log lines use. */
    fun elapsedText(ms: Long): String =
        if (ms >= 1_000L) "%.2fs".format(ms / 1_000.0) else "${ms}ms"
}
