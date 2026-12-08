package com.renamer

/**
 * v1.27 — the Psiphon CDN fast path, PURE part (no Android
 * imports; pinned by tests/TestV127Model.kt).
 *
 * Two jobs:
 *
 * 1. The «خودکار» (auto) CDN provider as SEQUENTIAL PROVIDER
 *    TIERS (user order 2026-12-07, item 6): verified Akamai
 *    first; if it does not connect, Fastly; then Bunny; then
 *    the user's CDN edge IPs; then every remaining fronted-meek
 *    entry. Each tier is ONE isolated, fronted-meek-only dial
 *    with its own short budget ([tierBudgetMs]); the first tier
 *    that verifies real traffic wins. The v1.26 auto dial used
 *    the SHARED datastore with no protocol limit, so the library
 *    dialled OSSH / SSH / QUIC / TLS over the 476-entry datastore
 *    instead of the 12 fronted entries we passed (log PD3y
 *    00:01:29 + 00:22:31) and never connected.
 *
 * 2. Ranking the verified (IP, SNI) pairs (item 4): the dial's
 *    preresolved map used to carry EVERY stored verified pair
 *    (up to 200), so the library's 12 parallel workers each drew
 *    a random — mostly slow or meek-dead — IP. Now the pairs are
 *    ranked by their measured TLS latency, the last pair that
 *    actually carried a tunnel ("last-good") leads, and only the
 *    top [DIAL_PAIRS_PER_SNI] per SNI enter the map: the 12
 *    workers race the best few IPs (first success wins).
 */
object CdnFastPathPure {

    // ---------------- tiers (item 6) ----------------

    /** The final auto tier: every fronted-meek entry of every
     *  provider (incl. the Cloudflare-fronted one no specific
     *  pick dials), in the isolated cdn_auto datastore. The dial
     *  passes provider = CDN_AUTO for it (tier mode never
     *  recurses: see PsiphonConnect.connectCdnAutoTiers). */
    const val TIER_ALL_FRONTED = "all_fronted"

    /** The user's order: Akamai, Fastly, Bunny, CDN edge IPs, rest. */
    val AUTO_TIER_ORDER: List<String> = listOf(
        PsiphonMethodsPure.CDN_AKAMAI,
        PsiphonMethodsPure.CDN_FASTLY,
        PsiphonMethodsPure.CDN_BUNNY,
        PsiphonMethodsPure.CDN_EDGE,
        TIER_ALL_FRONTED,
    )

    /** Per-tier wait budget (the main process kills a tier that
     *  has no verdict by then). v1.35 (log c6Fc): every CDN tier
     *  gets the SAME 12 s — observed CDN connects happen by ~9 s
     *  (Fastly connected at ~9 s in c6Fc; direct over WARP took
     *  11 s in mW6B and keeps its own budget), and the old
     *  15–25 s slices burned 95 s to fail everything (5 tiers).
     *  A healthy tier connects in ~5–10 s; a dead one fails FAST
     *  through the library fail-fast or its empty candidate set
     *  long before its budget. The whole ladder is now 60 s. */
    fun tierBudgetMs(tier: String): Long = when (tier) {
        PsiphonMethodsPure.CDN_AKAMAI -> 12_000L
        PsiphonMethodsPure.CDN_FASTLY -> 12_000L
        PsiphonMethodsPure.CDN_BUNNY -> 12_000L
        PsiphonMethodsPure.CDN_EDGE -> 12_000L
        TIER_ALL_FRONTED -> 12_000L
        else -> 12_000L
    }

    /** A tier with NO verified pair (library-DNS fallback only)
     *  gets this short budget instead of its own. v1.36: the ladder
     *  no longer dials such a tier at all (it is skipped — the
     *  library would resolve the meek host on poisoned DNS, log
     *  K7wS). v1.37: the constant is the bound for the ONE
     *  last-resort dial — the ladder's first plan step when NO tier
     *  has a pair, and a pinned provider with 0 pairs ([LastResortDialPure]).
     *  It stays pinned at 10 s: poisoned DNS can burn at most ~10 s. */
    const val UNVERIFIED_TIER_BUDGET_MS = 10_000L

    /** The whole auto ladder's minimum overall budget: the sum
     *  of the tier budgets (60 s in v1.35). A caller's shorter slice
     *  (60 s) is raised to this for an auto pick only, so the
     *  later tiers are reached at all. */
    val AUTO_TOTAL_BUDGET_MS: Long = AUTO_TIER_ORDER.sumOf { tierBudgetMs(it) }

    /** The provider value a tier dials with (TIER_ALL_FRONTED
     *  → CDN_AUTO = the fronted-only all-provider set). */
    fun providerForTier(tier: String): String =
        if (tier == TIER_ALL_FRONTED) PsiphonMethodsPure.CDN_AUTO else tier

    fun tierLabelEn(tier: String): String = when (tier) {
        PsiphonMethodsPure.CDN_AKAMAI -> "Akamai"
        PsiphonMethodsPure.CDN_FASTLY -> "Fastly"
        PsiphonMethodsPure.CDN_BUNNY -> "Bunny"
        PsiphonMethodsPure.CDN_EDGE -> "CDN edge IPs"
        TIER_ALL_FRONTED -> "all fronted CDNs"
        else -> tier
    }

    fun tierLabelFa(tier: String): String = when (tier) {
        PsiphonMethodsPure.CDN_AKAMAI -> "Akamai"
        PsiphonMethodsPure.CDN_FASTLY -> "Fastly"
        PsiphonMethodsPure.CDN_BUNNY -> "Bunny"
        PsiphonMethodsPure.CDN_EDGE -> "آی‌پی‌های لبهٔ CDN"
        TIER_ALL_FRONTED -> "همهٔ CDNها"
        else -> tier
    }

    data class TierStep(val tier: String, val budgetMs: Long)

    /**
     * The tiers to actually dial, in the user's order: a tier
     * with ZERO dialable entries (for the dial's region) is
     * skipped up front (it could only fail — and a specific
     * provider's zero-candidate failure would also start a
     * background re-scan). [dialableByTier] maps each tier to its
     * dialable count; a tier missing from the map counts as
     * dialable (unknown is never silently dropped). The edge
     * tier is kept only when [edgeCovered] (the user's own CDN
     * edge IPs cover at least one fronted entry) — otherwise its
     * dial fails immediately by design. The final all-fronted
     * tier is dropped when the specific tiers before it already
     * cover exactly the same entries ([allFrontedAddsEntries]
     * false), so the same set is never dialled twice.
     */
    fun autoTierPlan(
        dialableByTier: Map<String, Int>,
        edgeCovered: Boolean,
        allFrontedAddsEntries: Boolean,
    ): List<TierStep> {
        val out = ArrayList<TierStep>()
        for (tier in AUTO_TIER_ORDER) {
            val n = dialableByTier[tier]
            if (n != null && n <= 0) continue
            if (tier == PsiphonMethodsPure.CDN_EDGE && !edgeCovered) continue
            if (tier == TIER_ALL_FRONTED && !allFrontedAddsEntries && out.isNotEmpty()) continue
            out += TierStep(tier, tierBudgetMs(tier))
        }
        return out
    }

    // ---------------- ranking (item 4) ----------------

    /** Top pairs per dial SNI that enter the preresolved map. */
    const val DIAL_PAIRS_PER_SNI = 6

    /** A measured latency older than this is ignored (unknown). */
    const val LATENCY_MAX_AGE_MS = 24L * 60 * 60 * 1000

    /** The last-good pair is trusted for this long. */
    const val LAST_GOOD_MAX_AGE_MS = 24L * 60 * 60 * 1000

    /** The connect-time verify stops early once every dial SNI
     *  has this many verified pairs (the fastest answer first). */
    const val EARLY_STOP_PAIRS_PER_SNI = DIAL_PAIRS_PER_SNI

    /** One measured TLS latency for a verified (IP, SNI) pair. */
    data class PairLatency(val ip: String, val sni: String, val ms: Long, val atMs: Long)

    fun key(ip: String, sni: String): String = "${ip.trim()}|${sni.trim().lowercase()}"

    /** Store format: one "ip|sni|ms|atMs" line per pair. */
    fun encodeLatencies(list: List<PairLatency>): String =
        list.filter { it.ip.isNotBlank() && it.sni.isNotBlank() && it.ms >= 0 }
            .joinToString("\n") { "${it.ip.trim()}|${it.sni.trim()}|${it.ms}|${it.atMs}" }

    /** Parse the store; malformed lines are dropped, never fatal. */
    fun parseLatencies(raw: String): List<PairLatency> {
        val out = ArrayList<PairLatency>()
        for (line in raw.split('\n')) {
            val p = line.trim().split('|')
            if (p.size != 4) continue
            val ip = p[0].trim(); val sni = p[1].trim()
            val ms = p[2].trim().toLongOrNull() ?: continue
            val at = p[3].trim().toLongOrNull() ?: continue
            if (ip.isEmpty() || sni.isEmpty() || ms < 0) continue
            out += PairLatency(ip, sni, ms, at)
        }
        return out
    }

    /** Merge fresh measurements over the stored ones: a fresh
     *  sample REPLACES the stored sample of the same pair;
     *  freshest first; capped at [max]. */
    fun mergeLatencies(stored: List<PairLatency>, fresh: List<PairLatency>, max: Int = 400): List<PairLatency> {
        val seen = HashSet<String>()
        val out = ArrayList<PairLatency>()
        for (l in (fresh + stored).sortedByDescending { it.atMs }) {
            if (seen.add(key(l.ip, l.sni))) out += l
            if (out.size >= max) break
        }
        return out
    }

    /** key(ip, sni) -> ms for samples no older than [maxAgeMs]. */
    fun latencyIndex(list: List<PairLatency>, nowMs: Long, maxAgeMs: Long = LATENCY_MAX_AGE_MS): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (l in list) {
            if (nowMs - l.atMs > maxAgeMs) continue
            val k = key(l.ip, l.sni)
            val cur = out[k]
            if (cur == null || l.ms < cur) out[k] = l.ms
        }
        return out
    }

    /** The pair that last carried a real (traffic-verified) tunnel. */
    data class LastGood(val ip: String, val sni: String, val providerId: String, val atMs: Long)

    fun encodeLastGood(g: LastGood): String = "${g.ip.trim()}|${g.sni.trim()}|${g.providerId.trim()}|${g.atMs}"

    fun parseLastGood(raw: String?): LastGood? {
        val p = raw?.trim()?.split('|') ?: return null
        if (p.size != 4) return null
        val ip = p[0].trim(); val sni = p[1].trim()
        val at = p[3].trim().toLongOrNull() ?: return null
        if (ip.isEmpty() || sni.isEmpty()) return null
        return LastGood(ip, sni, p[2].trim(), at)
    }

    /** True when [g] is recent enough to lead the next dial. */
    fun lastGoodUsable(g: LastGood?, nowMs: Long): Boolean =
        g != null && nowMs - g.atMs in 0..LAST_GOOD_MAX_AGE_MS

    /** A winning pair is recorded only when the dial really used a
     *  preresolved IPv4 (a library-DNS dial has no pair to cache). */
    fun isRecordableWinner(ip: String, sni: String): Boolean {
        val i = ip.replace("\\", "").trim()
        if (i.isEmpty() || sni.isBlank()) return false
        val parts = i.split('.')
        if (parts.size != 4) return false
        return parts.all { s -> s.isNotEmpty() && s.length <= 3 && s.all { it.isDigit() } && s.toInt() in 0..255 }
    }

    /**
     * Rank pairs for a dial: the usable last-good pair first,
     * then pairs with a known latency (fastest first), then
     * unknown-latency pairs in their stored order (the stored
     * order is itself freshest-verified first). Stable; no pair
     * is dropped here.
     */
    fun rankPairs(
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        latency: Map<String, Long>,
        lastGood: LastGood?,
        nowMs: Long,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val distinct = pairs.distinct()
        val lg = if (lastGoodUsable(lastGood, nowMs)) lastGood else null
        val lead = if (lg == null) emptyList() else distinct.filter {
            it.ip.trim() == lg.ip.trim() && it.sni.trim().equals(lg.sni.trim(), ignoreCase = true)
        }
        val rest = distinct.filter { it !in lead }
        val known = rest.filter { latency[key(it.ip, it.sni)] != null }
            .sortedBy { latency[key(it.ip, it.sni)] ?: Long.MAX_VALUE }
        val unknown = rest.filter { latency[key(it.ip, it.sni)] == null }
        return lead + known + unknown
    }

    /**
     * The pairs that enter the dial's preresolved map: [rankPairs]
     * then at most [perSni] per SNI (the last-good pair always
     * survives the cut, it is ranked first). With the library's
     * 12 parallel workers each drawing a random IP from its
     * provider's map, a short map of the fastest verified IPs IS
     * the "race the top N" — the first worker to finish wins.
     */
    fun selectDialPairs(
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        latency: Map<String, Long>,
        lastGood: LastGood?,
        nowMs: Long,
        perSni: Int = DIAL_PAIRS_PER_SNI,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val ranked = rankPairs(pairs, latency, lastGood, nowMs)
        val counts = HashMap<String, Int>()
        val out = ArrayList<PsiphonConfigPure.VerifiedSniPair>()
        for (p in ranked) {
            val s = p.sni.trim().lowercase()
            val n = counts[s] ?: 0
            if (n >= perSni.coerceAtLeast(1)) continue
            counts[s] = n + 1
            out += p
        }
        return out
    }

    /**
     * Candidate order for the connect-time TLS verify: the IPs
     * that were fast before are verified first, so with the early
     * stop ([enoughPerSni]) the verify ends as soon as the best
     * known IPs re-prove themselves. key = ip|sni of each candidate.
     */
    fun <T> orderByKnownLatency(items: List<T>, keyOf: (T) -> String, latency: Map<String, Long>): List<T> {
        val known = items.filter { latency[keyOf(it)] != null }.sortedBy { latency[keyOf(it)] ?: Long.MAX_VALUE }
        val unknown = items.filter { latency[keyOf(it)] == null }
        return known + unknown
    }

    /** Early stop for the verify: every wanted SNI has at least
     *  [perSni] verified pairs. False for an empty SNI set. */
    fun enoughPerSni(verifiedSnis: List<String>, wantedSnis: Set<String>, perSni: Int = EARLY_STOP_PAIRS_PER_SNI): Boolean {
        if (wantedSnis.isEmpty()) return false
        val counts = verifiedSnis.groupingBy { it.trim().lowercase() }.eachCount()
        return wantedSnis.all { (counts[it.trim().lowercase()] ?: 0) >= perSni }
    }
}
