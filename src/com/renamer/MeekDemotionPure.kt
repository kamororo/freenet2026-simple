package com.renamer

/** v1.25 — meek-failure demotion (Bunny log jQx8, 2026-12-06).
 *
 * The pair map feeds mostly-dead IPs: an IP can TLS-handshake fine
 * ("negotiated HTTP/2") yet fail the meek dial (connection refused,
 * meek HTTP 302/404, "meek connection has closed"). The SAME IP can
 * fail once and connect on the next run (143.244.50.90 failed with
 * 302 in run 1 and CONNECTED in run 2; 79.127.170.42 failed then won
 * run 1) — so a single failure must NEVER blacklist an IP.
 * Demotion is counts + decay, never one-strike:
 *
 *  - a failure counts only inside [FAILURE_WINDOW_MS] (24 h);
 *    older failures are pruned at read time (decay);
 *  - an IP is demoted only after [DEMOTE_AFTER_FAILURES] (3)
 *    failures inside the window;
 *  - a demoted IP is never filed into the preresolved map — EXCEPT
 *    the floor: each SNI keeps at least [FLOOR_PER_SNI] (2) IPs,
 *    restoring the least-failed demoted ones first, so a flaky
 *    network can never empty the map (the dial works with an empty
 *    map via library DNS fallback, NQ67 attempt 4, but an empty map
 *    on poisoned DNS hangs — Q7Hf — so the floor is the guard).
 *
 * Failures are stored as "ip=ts1,ts2;ip2=ts1" (millis). The file
 * backing is [PsiphonAutoScanner]'s meek-failure store; this file
 * is the pure encode/decode/count/filter half, JVM-tested.
 */
object MeekDemotionPure {

    /** Failures needed inside the window before an IP is demoted. */
    const val DEMOTE_AFTER_FAILURES = 3

    /** A failure older than this no longer counts (decay). */
    const val FAILURE_WINDOW_MS = 24L * 60 * 60 * 1000

    /** Never demote below this many IPs per SNI. */
    const val FLOOR_PER_SNI = 2

    /** Cap on stored timestamps per IP (the list is pruned, never grown unbounded). */
    const val MAX_FAILURES_PER_IP = 32

    /** Parse "ip=ts1,ts2;ip2=ts1". Tolerant: a malformed segment is skipped, never throws. */
    fun decodeFailures(raw: String): Map<String, List<Long>> {
        val out = LinkedHashMap<String, MutableList<Long>>()
        for (seg in raw.split(';')) {
            val s = seg.trim()
            if (s.isEmpty()) continue
            val eq = s.indexOf('=')
            if (eq <= 0) continue
            val ip = s.substring(0, eq).trim()
            if (!PsiphonOptionsPure.isValidIpOrCidr(ip) || ip.contains(':') || ip.contains('/')) continue
            val times = s.substring(eq + 1).split(',')
                .mapNotNull { it.trim().toLongOrNull() }
                .filter { it > 0L }
            if (times.isEmpty()) continue
            out.getOrPut(ip) { ArrayList() } += times
        }
        return out
    }

    /** Encode back to "ip=ts1,ts2;ip2=ts1", IPs in first-seen order, times ascending. */
    fun encodeFailures(failures: Map<String, List<Long>>): String {
        return failures.entries
            .filter { it.value.isNotEmpty() }
            .joinToString(";") { (ip, times) -> "$ip=${times.sorted().joinToString(",")}" }
    }

    /** Failures inside the window only (decay); IPs with no live failure are dropped. */
    fun prunedFailures(failures: Map<String, List<Long>>, nowMs: Long): Map<String, List<Long>> {
        val out = LinkedHashMap<String, List<Long>>()
        for ((ip, times) in failures) {
            val live = times.filter { it <= nowMs && nowMs - it < FAILURE_WINDOW_MS }
            if (live.isNotEmpty()) out[ip] = live
        }
        return out
    }

    /** Record one failure at [nowMs]: prune first, append, cap the list. Never throws. */
    fun recordFailure(failures: Map<String, List<Long>>, ip: String, nowMs: Long): Map<String, List<Long>> {
        val out = LinkedHashMap<String, MutableList<Long>>()
        for ((k, v) in prunedFailures(failures, nowMs)) out[k] = ArrayList(v)
        val list = out.getOrPut(ip.trim()) { ArrayList() }
        list += nowMs
        while (list.size > MAX_FAILURES_PER_IP) list.removeAt(0)
        list.sort()
        return out
    }

    /** Live failure count for one IP (0 when unknown). */
    fun failureCount(failures: Map<String, List<Long>>, ip: String, nowMs: Long): Int =
        prunedFailures(failures, nowMs)[ip.trim()]?.size ?: 0

    /** Last live failure time for one IP, or 0 when none. */
    fun lastFailureMs(failures: Map<String, List<Long>>, ip: String, nowMs: Long): Long =
        prunedFailures(failures, nowMs)[ip.trim()]?.maxOrNull() ?: 0L

    /** The demoted set: IPs with >= [DEMOTE_AFTER_FAILURES] live failures. */
    fun demotedIps(failures: Map<String, List<Long>>, nowMs: Long): Set<String> {
        val pruned = prunedFailures(failures, nowMs)
        return pruned.entries
            .filter { it.value.size >= DEMOTE_AFTER_FAILURES }
            .map { it.key }.toSet()
    }

    /** Floor filter, per SNI.
     *
     * [groups] maps an SNI to its candidate IPs in preference order
     * (best first). Demoted IPs are removed — but each SNI keeps at
     * least [floor] IPs: when fewer than [floor] survive, the
     * least-failed demoted IPs are restored first (fewest failures,
     * then oldest last failure), in their original order. A group
     * with fewer than [floor] IPs to begin with is returned whole
     * (the floor never invents IPs, and never empties a group).
     * Pure: [failures] is the raw decoded map, [nowMs] the clock.
     */
    fun keptIpsBySni(
        groups: Map<String, List<String>>,
        failures: Map<String, List<Long>>,
        nowMs: Long,
        floor: Int = FLOOR_PER_SNI,
    ): Map<String, Set<String>> {
        val pruned = prunedFailures(failures, nowMs)
        val demoted = demotedIps(pruned, nowMs)
        val out = LinkedHashMap<String, Set<String>>()
        for ((sni, ips) in groups) {
            val kept = ArrayList<String>()
            val demotedHere = ArrayList<String>()
            for (ip in ips) {
                if (ip in demoted) demotedHere += ip else kept += ip
            }
            if (kept.size < floor && demotedHere.isNotEmpty()) {
                // Restore least-failed first (fewest failures, then
                // oldest last failure — the least-suspect IP wins).
                val ranked = demotedHere.sortedWith(
                    compareBy<String> { pruned[it]?.size ?: 0 }
                        .thenBy { pruned[it]?.maxOrNull() ?: 0L },
                )
                for (ip in ranked) {
                    if (kept.size >= floor) break
                    kept += ip
                }
                // Restored IPs keep their original preference order
                // in the kept set's iteration: rebuild in input order.
                val keptSet = LinkedHashSet<String>()
                for (ip in ips) if (ip in kept) keptSet += ip
                out[sni] = keptSet
            } else {
                out[sni] = kept.toSet()
            }
        }
        return out
    }
}
