package com.renamer

/**
 * WARP pre-connect speed scan — v1.17 item 6(a).
 *
 * Before EVERY WARP connect the app runs a small scan over the healthy
 * WARP IPs and connects to the fastest. BOUNDED design (do NOT raise a
 * session per gateway — that would add 30-60s per connect):
 *   candidates = record gateway + per-network clean-list IPs (ranked by
 *   recorded speed) + seeds, deduped, capped at [MAX_CANDIDATES];
 *   healthy+latency via SharedScanner.tcpSweep with
 *   quickScanForConnect's exact parameters (port 443, 1200ms, maxOpen 5,
 *   20s budget, 32 concurrency) over exactly that candidate list;
 *   pick the first healthy candidate in ranked order; fall back to the
 *   record gateway when the scan finds nothing healthy — never fail a
 *   connect for lack of a scan.
 *
 * What "speed" means here (honest): recorded session speeds from prior
 * connects (WarpSpeedMemory.ranked — real measured KB/s) intersected
 * with a FRESH latency/health probe. It is NOT a per-gateway live
 * throughput probe — the live 256 KiB speed judge still runs after the
 * tunnel is up and rotates a slow gateway then.
 */
object WarpGatewayScanPure {
    /** Hard cap on the scan set — a 6-target TCP sweep finishes in ~1-2s. */
    const val MAX_CANDIDATES = 6

    /** The probe budget handed to tcpSweep (matches quickScanForConnect). */
    const val SCAN_BUDGET_MS = 20_000L

    /**
     * Order the scan candidates — v1.19 (audit BUG-13 + BUG-38):
     * [fresh warm-session gateway if usable] → [ranked by
     * recorded speed desc] → [record gateway] → [seeds], deduped,
     * capped at [cap]. A warm session already proved its gateway
     * healthy (reusing it avoids a from-scratch re-scan and the
     * wasted fetch warm session); the record gateway is the
     * fallback, NOT the leader — a scan that finds nothing healthy
     * still leaves it as the pick (pickWinner falls back to it).
     * IPv6 seeds are excluded by the caller (the CLI dials -4).
     */
    fun orderCandidates(
        recordGateway: String,
        ranked: List<String>,
        seeds: List<String>,
        cap: Int = MAX_CANDIDATES,
        warmGateway: String? = null,
    ): List<String> {
        val out = ArrayList<String>(cap)
        fun add(ip: String) {
            val t = ip.trim()
            if (t.isNotEmpty() && t !in out && out.size < cap) out.add(t)
        }
        if (warmGateway != null) add(warmGateway)
        for (ip in ranked) add(ip)
        add(recordGateway)
        for (ip in seeds) add(ip)
        return out
    }

    /**
     * Pick the winner: the first healthy IP in ranked order (warm
     * gateway first when fresh, then previously-fast by recorded
     * KB/s); if none of the ranked ones is healthy, the first
     * healthy IP; if nothing is healthy, the record gateway.
     * [rankedOrder] is orderCandidates()'s output — a healthy
     * record gateway therefore wins only when no previously-fast
     * gateway is healthy.
     */
    fun pickWinner(healthy: List<String>, rankedOrder: List<String>, recordGateway: String): String {
        val healthySet = healthy.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (healthySet.isEmpty()) return recordGateway.trim()
        for (ip in rankedOrder) {
            val t = ip.trim()
            if (t.isNotEmpty() && t in healthySet) return t
        }
        return healthySet.first()
    }
}
