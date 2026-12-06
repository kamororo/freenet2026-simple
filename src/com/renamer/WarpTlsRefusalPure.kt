package com.renamer

/** v1.20 — the PERSISTENT TLS-refusal record, pure Kotlin, no
 *  Android imports, JVM-testable (see TestV120Model).
 *
 *  THE 4t4i LOG (user device test of v1.19, 2026-12-06): the
 *  gateway 162.159.204.2 failed with «TLS certificate
 *  unknown» on EVERY attempt in the log — AETHER rotations,
 *  the GOOL fallback, tap after tap. The in-connect
 *  [AetherBridge.refusedMasque] set already excludes a
 *  TLS-refused gateway for the rest of THAT connect (v1.12
 *  jhS4), but [SimpleConnect.connectWarpHeadlessTun] clears
 *  it at every connect start, so 204.2 was re-dialled once
 *  per tap (~1.6 s wasted each time) and — worse — the GOOL
 *  rung fallback re-dialled it as its PRIMARY gateway,
 *  because the primary is never filtered by the refusal set.
 *
 *  v1.20 RULE: after REPEATED TLS failures, a gateway is
 *  excluded from rotation candidates until the refusals age
 *  out. "Repeated" means [MIN_FAILURES] failures inside
 *  [WINDOW_MS] (one transient cert blip blacklists nothing);
 *  an exclusion lasts until the newest failure is older than
 *  [WINDOW_MS] — a gateway whose cert gets fixed comes back
 *  on its own. The store is a plain map (ip -> failure
 *  timestamps, ms); the Android wrapper
 *  ([WarpSpeedMemory]) serialises it per network, next to
 *  the speed memory. Pruning is lazy (on record/read), so
 *  the store can never grow without bound. */
object WarpTlsRefusalPure {

    /** Failures needed inside the window before a gateway is
     *  excluded (one failure is a blip; two is a pattern —
     *  204.2 failed on every attempt in the 4t4i log). */
    const val MIN_FAILURES = 2

    /** The window a failure counts in (24 h): failures older
     *  than this are forgotten, and so is an exclusion whose
     *  newest failure aged out. */
    const val WINDOW_MS = 24L * 60 * 60 * 1000

    /** Record one TLS failure for [ip] at [nowMs]: appends
     *  the timestamp and prunes entries older than the
     *  window. Pure — the caller persists the returned map. */
    fun record(
        failures: Map<String, List<Long>>,
        ip: String,
        nowMs: Long
    ): Map<String, List<Long>> {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty()) return failures
        val out = failures.toMutableMap()
        val kept = (out[cleanIp] ?: emptyList())
            .filter { nowMs - it <= WINDOW_MS }
            .toMutableList()
        kept += nowMs
        out[cleanIp] = kept
        return out
    }

    /** Is [ip] excluded right now — [MIN_FAILURES] or more
     *  failures inside the window? */
    fun isExcluded(
        failures: Map<String, List<Long>>,
        ip: String,
        nowMs: Long
    ): Boolean {
        val kept = (failures[ip.trim()] ?: emptyList())
            .filter { nowMs - it <= WINDOW_MS }
        return kept.size >= MIN_FAILURES
    }

    /** The excluded IPs right now (for the candidate filters
     *  — [WarpFree.nextRankedGateway], the pre-connect scan,
     *  the session loop's extras). */
    fun excludedIps(
        failures: Map<String, List<Long>>,
        nowMs: Long
    ): Set<String> =
        failures.keys.filter { isExcluded(failures, it, nowMs) }.toSet()

    /** Drop every entry older than the window (lazy prune —
     *  the store is read on every connect, so nothing stale
     *  survives long). */
    fun prune(
        failures: Map<String, List<Long>>,
        nowMs: Long
    ): Map<String, List<Long>> {
        val out = mutableMapOf<String, List<Long>>()
        for ((ip, stamps) in failures) {
            val kept = stamps.filter { nowMs - it <= WINDOW_MS }
            if (kept.isNotEmpty()) out[ip] = kept
        }
        return out
    }
}
