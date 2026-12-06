package com.renamer

/**
 * 2.11 (Task C) — PURE last-connection logic: NO Android imports,
 * so the JVM tests compile and run it standalone. This is the
 * SINGLE source of truth for the home «آخرین اتصال» card and the
 * last-connection widget. Everything else (QuickConnect's prefs
 * facade, the card, the widget) reads through here; no reader
 * may fall back to a stored method on its own.
 *
 * Model:
 * - [Stamp]: a connect currently in flight (method + config +
 *   start time + generation). A stamp is the ONLY thing a
 *   CONNECTING card may show. It expires after [CONNECTING_TTL_MS].
 * - [Proven]: a connection that passed a real-traffic proof
 *   (through-tunnel probe, handshake + traffic verdict, CONNECTED
 *   event, verified exit check — per section). Only a proven
 *   connection is ever written as "last". A failed attempt writes
 *   nothing; a dead-after-proven session keeps its proven row
 *   (it is history, and the next proven connect replaces it).
 * - [Display]: what the card/widget shows. NEVER a fallback to
 *   the stored method: CONNECTED with an unidentifiable live
 *   session is Connected(null) — "Unknown connection" — and
 *   CONNECTING with no (or an expired) stamp is Connecting(null)
 *   — "Connecting…" with no method and no config.
 *
 * NOTE on [resolve]'s signature: the spec's four-arg form
 * (liveMethod, inFlight, proven, nowMs) cannot express a live
 * session whose method is UNKNOWN (liveMethod == null means
 * both "nothing live" and "live, method unknown"), so resolve
 * takes an explicit [isLive] flag first. A live session with
 * an unknown method resolves to Connected(null), never to the
 * stored proven method.
 */
object LastConnectionPure {

    /** A connect tap shows "connecting" for at most this long;
     *  a live session (or an immediate failure) clears the
     *  stamp sooner. Same window the card used before (45s);
     *  the widget's old 30s TTL is retired with it. */
    const val CONNECTING_TTL_MS = 45_000L

    /** A connect currently in flight. [gen] is monotonically
     *  increasing per attempt: a stale clear (an old generation)
     *  is a no-op, so a newer attempt can never be cleared by
     *  an older disconnect path (B7). */
    data class Stamp(
        val method: String,
        val config: String?,
        val startedAtMs: Long,
        val gen: Long,
    )

    /** A connection proven by real traffic. [pingMs] is -1
     *  when no real ping was measured (never a fake number). */
    data class Proven(
        val method: String,
        val config: String?,
        val pingMs: Long,
        val provenAtMs: Long,
    )

    /** The card/widget's whole input: the proven row (may be
     *  null — never connected) and the in-flight stamp (may be
     *  null — no attempt running). */
    data class LastConnection(
        val proven: Proven?,
        val inFlight: Stamp?,
    )

    /** What the card/widget shows. [Connected.method] is null
     *  only when a session is live but its owner cannot be
     *  identified ("Unknown connection"); [Connecting.method]
     *  is null only when no stamp (or an expired one) exists
     *  ("Connecting…" with no method and no config). */
    sealed interface Display {
        data class Connected(val method: String?) : Display
        data class Connecting(val method: String?) : Display
        data class Disconnected(val proven: Proven?) : Display
    }

    /** True when the stamp may still be shown as CONNECTING:
     *  started in the past and inside the TTL. A future
     *  start (clock skew) counts as fresh, never expired. */
    fun isStampLive(stamp: Stamp?, nowMs: Long): Boolean {
        if (stamp == null) return false
        if (stamp.startedAtMs > nowMs) return true
        return nowMs - stamp.startedAtMs < CONNECTING_TTL_MS
    }

    /** The single resolve rule, applied by the card and the
     *  widget alike:
     *  - live session, method known -> Connected(method)
     *  - live session, method unknown -> Connected(null)
     *  - no live session, live stamp -> Connecting(stamp.method)
     *  - no live session, no/expired stamp -> Disconnected(proven)
     *  There is NO branch that reads the stored method as a
     *  fallback for a live or in-flight session. */
    fun resolve(
        isLive: Boolean,
        liveMethod: String?,
        inFlight: Stamp?,
        proven: Proven?,
        nowMs: Long,
    ): Display {
        if (isLive) return Display.Connected(liveMethod?.takeIf { it.isNotBlank() })
        val stamp = if (isStampLive(inFlight, nowMs)) inFlight else null
        if (stamp != null) {
            val m = stamp.method.takeIf { it.isNotBlank() }
            return Display.Connecting(m)
        }
        return Display.Disconnected(proven)
    }

    // ---------- stamp encoding (one prefs string) ----------
    //
    // Format: method|startedAtMs|gen|configLen|config
    // The length prefix means the config (a link, a tunnel
    // name, a country — any of which may contain '|') needs
    // no escaping. A malformed string decodes to null.

    fun encodeStamp(stamp: Stamp): String {
        val cfg = stamp.config ?: ""
        return "${stamp.method}|${stamp.startedAtMs}|${stamp.gen}|${cfg.length}|$cfg"
    }

    fun decodeStamp(raw: String?): Stamp? {
        if (raw.isNullOrBlank()) return null
        return try {
            var idx = 0
            fun nextField(): String? {
                val bar = raw.indexOf('|', idx)
                if (bar < 0) return null
                val f = raw.substring(idx, bar)
                idx = bar + 1
                return f
            }
            val method = nextField() ?: return null
            val started = nextField()?.toLongOrNull() ?: return null
            val gen = nextField()?.toLongOrNull() ?: return null
            val len = nextField()?.toIntOrNull() ?: return null
            if (len < 0 || idx + len != raw.length) return null
            val cfg = raw.substring(idx, idx + len)
            if (method.isBlank() || started < 0L || gen < 0L) return null
            Stamp(method, cfg.ifBlank { null }, started, gen)
        } catch (_: Exception) {
            null
        }
    }
}
