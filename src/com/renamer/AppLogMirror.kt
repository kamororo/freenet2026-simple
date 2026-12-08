package com.renamer

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/**
 * 2.13 (ITEM 2) — UNIFIED LOGGING: the pure core of the
 * Monitoring mirror.
 *
 * Every section keeps its own log exactly as-is, but its lines
 * ALSO land in the central [AppLog] (the Monitoring log view +
 * the log link), so the Monitoring log is the union of all
 * sections instead of only the sections that already called
 * AppLog.append directly.
 *
 * WHY this object exists: the section loggers (FirefoxLog,
 * OvpnEngine.addLog, the engine core readers)
 * have no Context at log time — they log from engines,
 * background threads and objects that only receive a Context
 * at init. They cannot call AppLog.append(ctx, …) where they
 * log. Instead they call AppLog.appendMirror(section, text),
 * which records the formatted line here (in memory, capped)
 * and, once a Context is bound (AppLog.bindMirror, called at
 * app start from logVersionOnce and again from each logger's
 * init), flushes it into the AppLog prefs store. Nothing is
 * lost when a section logs before any bind: the pending lines
 * wait here and flush on the first bind.
 *
 * FORMAT: the stored line is exactly AppLog's own shape,
 * "[HH:mm:ss.SS] [section] text" (v1.9 centiseconds; old stored
 * lines keep "[HH:mm]"), so Monitoring's parsing, cards
 * and log-link body treat mirrored lines like any other
 * AppLog line. The section tag is preserved.
 *
 * LANGUAGE: mirrored lines are already-English raw log text
 * (Firefox/OpenVPN engine lines are English
 * by construction); they bypass the LogLang rule on purpose.
 * The two record() paths that carry a fa/en pair
 * (engine loggers) keep calling
 * AppLog.append with the pair directly and pass mirror=false
 * to their section logger, so no line is ever logged twice
 * and no Persian page string leaks into the English log.
 *
 * Pure Kotlin (no android.* imports) so the JVM suite tests
 * the exact formatting, cap and drain the app uses.
 */
object AppLogMirror {

    /** Pending mirrored lines kept when no Context is bound yet.
     *  v1.44: 200 -> 2000 — the old 200-line cap dropped engine
     *  lines during a long connect before the first bind
     *  flushed them (the same truncation family as Issue 1);
     *  the flush is one batch write now, so a bigger queue
     *  costs nothing. 2000 lines x ~120 B is ~240 KB, far
     *  under the file store's rotation bound. */
    const val MAX_PENDING = 2000

    /** Every section tag the mirror may carry — v1.19
     *  (audit BUG-58): trimmed to the sections THIS app has.
     *  The old set listed openvpn/wireguard/firefox/emergency/
     *  smart/reviver/chain, which do not exist here. */
    val SECTIONS: Set<String> = setOf(
        "warp", "psiphon", "simple",
    )

    private val lock = Any()
    private val pending = ArrayDeque<String>()

    /** "HH:mm:ss.SS" now, for the stored line's stamp (v1.9). */
    fun stampNow(): String = try {
        SimpleDateFormat("HH:mm:ss.SS", Locale.US).format(Date())
    } catch (_: Exception) { "" }

    /** One stored line, exactly AppLog's shape. A newline inside
     *  [text] becomes a space: one log event is one stored line,
     *  so a multi-line engine line can never break Monitoring's
     *  line parsing. */
    fun formatLine(stampHhmm: String, section: String, text: String): String {
        val single = text.replace('\n', ' ').replace('\r', ' ')
        return "[$stampHhmm] [$section] $single"
    }

    /** Format one line with the current time. */
    fun formatNow(section: String, text: String): String =
        formatLine(stampNow(), section, text)

    /** Record one mirrored line into the pending buffer (capped:
     *  the oldest goes when the buffer is full). Returns the
     *  formatted line. */
    fun record(section: String, text: String): String {
        val line = formatNow(section, text)
        synchronized(lock) {
            pending.addLast(line)
            while (pending.size > MAX_PENDING) pending.removeFirst()
        }
        return line
    }

    /** All pending lines, oldest first, and clear the buffer. */
    fun drain(): List<String> {
        synchronized(lock) {
            if (pending.isEmpty()) return emptyList()
            val out = pending.toList()
            pending.clear()
            return out
        }
    }

    /** v1.19 (audit BUG-58): peek without draining — the
     *  flush drains only after a successful write. */
    fun peek(): List<String> {
        synchronized(lock) { return pending.toList() }
    }

    /** Drain exactly the first [count] lines (the ones a
     *  successful flush already wrote). */
    fun drain(count: Int) {
        synchronized(lock) {
            repeat(count.coerceAtMost(pending.size)) { pending.removeFirst() }
        }
    }

    /** Pending lines right now (for tests; does not drain). */
    fun pendingLines(): List<String> {
        synchronized(lock) { return pending.toList() }
    }

    fun pendingCount(): Int {
        synchronized(lock) { return pending.size }
    }
}
