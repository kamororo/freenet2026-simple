package com.renamer

/**
 * v1.35 — pure rules (JVM-tested by TestV135Model).
 *
 * Evidence: device log c6Fc (2026-12-07 16:26–16:27 Tehran, v1.34,
 * Wi-Fi, Psiphon «CDN fronting» auto — 95 s tap). The Fastly tier
 * CONNECTED (server U7zyrnXe, FRONTED-MEEK-OSSH via
 * k.sni.global.fastly.net:443, region JP, full handshake, TUN up)
 * then died ~3 s later with TotalBytesTransferred 0/0 ("meek
 * connection has closed"); the traffic verify then FAILED at
 * socks_connect because the tunnel was already dead. The same
 * connect-then-0-bytes signature is in log mW6B (v1.33, 112 s tap).
 * The defect is connect-then-die, NOT "endpoints dead". Bunny's
 * single server fails with meek HTTP 404 (fronted host unrouted)
 * in both logs; other meek failures are HTTP 500 (2x) and "meek
 * connection has closed" (5x). The CDN dial is locked to the
 * app's own scanned (IP, SNI) pairs (PsiphonConfig forces
 * DNSResolverPreresolvedIPAddressProbability 1.0 — the library
 * NEVER uses live DNS for CDN) while the direct method (live DNS)
 * works; v1.27 selectDialPairs concentrates the dial to top-6 per
 * SNI with no per-IP cap (the connected Fastly dial even used a
 * non-Fastly scanned IP, 90.98.0.1, while real Fastly anycast IPs
 * 151.101.x.x got meek 500s); and there is NO demotion — dead
 * pairs are re-dialled tier after tier, tap after tap. The auto
 * ladder burns 5 sequential tiers x 15–25 s = 95 s to fail
 * everything.
 *
 * - [DialDiversityPure]: the dial's pair pick — the v1.27 top-6
 *   per SNI PLUS a per-IP cap (one IP/cluster cannot dominate the
 *   map across SNIs) PLUS always-include for the live-DNS anycast
 *   IPs (the CDN's own current answers, TLS-verified at connect
 *   time by PsiphonAutoScanner.verifyDialPairs / topUpLiveDnsPairs
 *   and filed alongside the scanned pairs).
 * - [PairDemotionPure]: pair-level (IP, SNI) demotion with a
 *   ~10 min window — ONE strike (connect-but-0-bytes, meek 404,
 *   meek 500) excludes the pair from the next dials in the same
 *   tap and the next taps until the window expires. One strike is
 *   safe here because the window is short (unlike the v1.25
 *   IP-level rule, which needs 3 failures in 24 h because a
 *   single meek failure can be flaky); the per-SNI floor (1)
 *   keeps demotion from ever emptying a dial's map.
 * - [ProviderDemotionPure]: provider-level demotion with the same
 *   ~10 min window — a provider whose auto-ladder tier just
 *   failed is skipped at the START of the next tap (never re-burn
 *   a full tier budget on a just-failed provider). The all-fronted
 *   catch-all tier is never skipped; if filtering would empty the
 *   ladder, the full plan is kept. The pinned path never reads
 *   this (pin lock, v1.34).
 * - [ZeroByteTunnelPure]: the connect-but-0-bytes signature —
 *   a TotalBytesTransferred line with received == sent == 0 for
 *   a tunnel that connected.
 */
object DialDiversityPure {

    /** One IP may hold at most this many pairs in the dial map —
     *  a single IP (or a small cluster behind one anycast IP)
     *  cannot dominate the map across SNIs. */
    const val MAX_PAIRS_PER_IP = 3

    /** The live-DNS anycast IPs, stored as one comma-separated
     *  prefs value (PsiphonOptions.liveDnsIps): the IPs the dial
     *  SNIs resolved to at connect time and passed the TLS check. */
    fun encodeLiveDnsIps(ips: Collection<String>): String =
        ips.map { it.trim() }.filter { it.isNotEmpty() && PsiphonOptionsPure.isValidIpOrCidr(it) && !it.contains(':') && !it.contains('/') }
            .distinct().sorted().joinToString(",")

    /** Parse the stored live-DNS IPs; malformed entries dropped. */
    fun parseLiveDnsIps(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(',').map { it.trim() }
            .filter { it.isNotEmpty() && PsiphonOptionsPure.isValidIpOrCidr(it) && !it.contains(':') && !it.contains('/') }
            .toSet()
    }

    /**
     * The pairs that enter the dial's preresolved map: the v1.27
     * rank ([CdnFastPathPure.rankPairs] — last-good first, then
     * fastest measured latency) with TWO caps: at most [perSni]
     * per SNI and at most [perIp] per single IP. Pairs whose IP
     * is in [alwaysIncludeIps] (the live-DNS anycast IPs) enter
     * FIRST and bypass both caps — the CDN's own current answers
     * are always dialled. The last-good pair is ranked first, so
     * it always survives the caps. Stable; no pair is dropped
     * except by the caps.
     */
    fun selectDiversifiedDialPairs(
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        latency: Map<String, Long>,
        lastGood: CdnFastPathPure.LastGood?,
        nowMs: Long,
        perSni: Int = CdnFastPathPure.DIAL_PAIRS_PER_SNI,
        perIp: Int = MAX_PAIRS_PER_IP,
        alwaysIncludeIps: Set<String> = emptySet(),
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val ranked = CdnFastPathPure.rankPairs(pairs, latency, lastGood, nowMs)
        val sniCounts = HashMap<String, Int>()
        val ipCounts = HashMap<String, Int>()
        val out = ArrayList<PsiphonConfigPure.VerifiedSniPair>()
        fun tryAdd(p: PsiphonConfigPure.VerifiedSniPair, bypassCaps: Boolean): Boolean {
            if (p in out) return false
            if (!bypassCaps) {
                val s = p.sni.trim().lowercase()
                val i = p.ip.trim()
                if ((sniCounts[s] ?: 0) >= perSni.coerceAtLeast(1)) return false
                if ((ipCounts[i] ?: 0) >= perIp.coerceAtLeast(1)) return false
                sniCounts[s] = (sniCounts[s] ?: 0) + 1
                ipCounts[i] = (ipCounts[i] ?: 0) + 1
            }
            out += p
            return true
        }
        val always = alwaysIncludeIps.map { it.trim() }.toSet()
        for (p in ranked) if (p.ip.trim() in always) tryAdd(p, bypassCaps = true)
        for (p in ranked) tryAdd(p, bypassCaps = false)
        return out
    }
}

/** Pair-level (IP, SNI) meek-failure demotion (v1.35, item B).
 *
 * The v1.25 rule ([MeekDemotionPure]) is IP-level with 3 failures
 * in 24 h — too coarse and too slow for the c6Fc signature: a pair
 * that connected then died with 0 bytes, or answered meek 404 /
 * 500, must not be re-dialled in the next tier or the next tap.
 * One strike demotes the PAIR for [DEMOTE_WINDOW_MS] (~10 min);
 * the window is short, so a flaky pair recovers by itself, and
 * the per-SNI floor keeps a dial from ever emptying by demotion
 * alone. The file backing is PsiphonAutoScanner's pair-failure
 * store (filesDir/psiphon_pair_failures.txt) — a file, not prefs,
 * for the same multi-process reason as the v1.25 meek-failure
 * file (the :psiphon service records, the main process reads).
 * Format: "ip|sni=ts1,ts2;ip2|sni2=ts".
 *
 * v1.36 (item C) — PER-IP demotion, same store, same window, no
 * parallel system: log K7wS proved the per-pair rule is not
 * enough — the dead IP 2.21.20.147 failed meek under 15+ distinct
 * Akamai SNIs and was demoted separately under every one while the
 * per-SNI floor kept dead pairs in the verify set. So an IP that
 * fails meek under 2+ distinct SNIs is demoted ITSELF (all its
 * pairs, every SNI), and a connect-but-0-bytes tunnel demotes its
 * IP outright (an explicit "ip|*" record — [recordIpFailure]).
 * The per-SNI floor NEVER re-admits a pair whose IP is demoted:
 * a dead IP stays out of every SNI until its window expires, even
 * when it is the only pair of that SNI.
 */
object PairDemotionPure {

    /** A demoted pair stays out for this long. */
    const val DEMOTE_WINDOW_MS = 10L * 60 * 1000

    /** Never demote below this many pairs per SNI (the floor is
     *  restored from the least-recently-failed demoted pairs). */
    const val FLOOR_PER_SNI = 1

    /** Cap on stored timestamps per pair (pruned, never unbounded). */
    const val MAX_FAILURES_PER_PAIR = 8

    /** v1.36 (item C) — the "SNI" of an IP-level demotion record:
     *  "ip|*" in the same pair-failure store means the IP itself
     *  is demoted (all its pairs). Written only by [recordIpFailure]
     *  (the connect-but-0-bytes service hook); the 2+ SNIs rule
     *  ([demotedIps]) needs no record — it derives from the pair
     *  failures themselves. */
    const val IP_DEMOTION_SNI = "*"

    fun key(ip: String, sni: String): String = "${ip.trim()}|${sni.trim().lowercase()}"

    /** Parse "ip|sni=ts1,ts2;…". Tolerant: malformed segments dropped. */
    fun decodeFailures(raw: String): Map<String, List<Long>> {
        val out = LinkedHashMap<String, MutableList<Long>>()
        for (seg in raw.split(';')) {
            val s = seg.trim()
            if (s.isEmpty()) continue
            val eq = s.indexOf('=')
            if (eq <= 0) continue
            val k = s.substring(0, eq).trim()
            val bar = k.indexOf('|')
            if (bar <= 0 || bar == k.length - 1) continue
            val ip = k.substring(0, bar).trim()
            val sni = k.substring(bar + 1).trim()
            if (!PsiphonOptionsPure.isValidIpOrCidr(ip) || ip.contains(':') || ip.contains('/')) continue
            // v1.36 (item C): "*" is the IP-level demotion record
            // ("ip|*"), not a hostname — it is valid by itself.
            if (sni != IP_DEMOTION_SNI && !PsiphonOptionsPure.isValidSniHost(sni)) continue
            val times = s.substring(eq + 1).split(',')
                .mapNotNull { it.trim().toLongOrNull() }
                .filter { it > 0L }
            if (times.isEmpty()) continue
            out.getOrPut(key(ip, sni)) { ArrayList() } += times
        }
        return out
    }

    /** Encode back to "ip|sni=ts1,ts2;…", pairs in first-seen order, times ascending. */
    fun encodeFailures(failures: Map<String, List<Long>>): String =
        failures.entries.filter { it.value.isNotEmpty() }
            .joinToString(";") { (k, times) -> "$k=${times.sorted().joinToString(",")}" }

    /** Failures inside the window only (decay); pairs with no live failure are dropped. */
    fun prunedFailures(failures: Map<String, List<Long>>, nowMs: Long): Map<String, List<Long>> {
        val out = LinkedHashMap<String, List<Long>>()
        for ((k, times) in failures) {
            val live = times.filter { it <= nowMs && nowMs - it < DEMOTE_WINDOW_MS }
            if (live.isNotEmpty()) out[k] = live
        }
        return out
    }

    /** Record one failure at [nowMs]: prune first, append, cap the list. Never throws. */
    fun recordFailure(failures: Map<String, List<Long>>, ip: String, sni: String, nowMs: Long): Map<String, List<Long>> {
        val out = LinkedHashMap<String, MutableList<Long>>()
        for ((k, v) in prunedFailures(failures, nowMs)) out[k] = ArrayList(v)
        val list = out.getOrPut(key(ip, sni)) { ArrayList() }
        list += nowMs
        while (list.size > MAX_FAILURES_PER_PAIR) list.removeAt(0)
        list.sort()
        return out
    }

    /** v1.36 (item C) — record an IP-level failure at [nowMs]:
     *  the IP itself is demoted for [DEMOTE_WINDOW_MS] (all its
     *  pairs, every SNI). Written as an "ip|*" entry in the same
     *  store — the connect-but-0-bytes hook calls this, because a
     *  tunnel that connected then carried nothing condemns the
     *  edge, not just the one (IP, SNI) pair that happened to dial
     *  it. An invalid IP is ignored (the input is returned). */
    fun recordIpFailure(failures: Map<String, List<Long>>, ip: String, nowMs: Long): Map<String, List<Long>> {
        val clean = ip.trim()
        if (clean.isEmpty() || !PsiphonOptionsPure.isValidIpOrCidr(clean) ||
            clean.contains(':') || clean.contains('/')) return failures
        return recordFailure(failures, clean, IP_DEMOTION_SNI, nowMs)
    }

    /** v1.36 (item C) — the IP-demoted set right now: an IP with an
     *  explicit "ip|*" record (a connect-but-0-bytes tunnel), OR an
     *  IP with live pair failures under 2+ DISTINCT SNIs (the K7wS
     *  signature: 2.21.20.147 failed meek under 15+ Akamai SNIs —
     *  one dead edge, not fifteen dead pairs). One SNI's failure
     *  never demotes the IP (a single flaky SNI is a pair matter).
     *  The window is the same [DEMOTE_WINDOW_MS]; expiry re-admits. */
    fun demotedIps(failures: Map<String, List<Long>>, nowMs: Long): Set<String> {
        val pruned = prunedFailures(failures, nowMs)
        val out = HashSet<String>()
        val snisByIp = HashMap<String, MutableSet<String>>()
        for (k in pruned.keys) {
            val bar = k.indexOf('|')
            if (bar <= 0 || bar == k.length - 1) continue
            val ip = k.substring(0, bar).trim()
            val sni = k.substring(bar + 1).trim()
            if (sni == IP_DEMOTION_SNI) {
                out += ip
                continue
            }
            snisByIp.getOrPut(ip) { HashSet() } += sni
        }
        for ((ip, snis) in snisByIp) if (snis.size >= 2) out += ip
        return out
    }

    /** v1.36 (item C) — true when [ip] itself is demoted right now. */
    fun isIpDemoted(failures: Map<String, List<Long>>, ip: String, nowMs: Long): Boolean =
        ip.trim() in demotedIps(failures, nowMs)

    /** True when the pair has a live failure (one strike demotes for the window).
     *  v1.36 (item C): also true when the pair's IP itself is demoted —
     *  an IP-demoted pair is demoted under every SNI, even one it never
     *  failed under. */
    fun isDemoted(failures: Map<String, List<Long>>, ip: String, sni: String, nowMs: Long): Boolean {
        val pruned = prunedFailures(failures, nowMs)
        if (pruned.containsKey(key(ip, sni))) return true
        return ip.trim() in demotedIps(failures, nowMs)
    }

    /** The demoted pair keys right now. */
    fun demotedKeys(failures: Map<String, List<Long>>, nowMs: Long): Set<String> =
        prunedFailures(failures, nowMs).keys.toSet()

    /** Last live failure time for one pair, or 0 when none. */
    fun lastFailureMs(failures: Map<String, List<Long>>, ip: String, sni: String, nowMs: Long): Long =
        prunedFailures(failures, nowMs)[key(ip, sni)]?.maxOrNull() ?: 0L

    /**
     * The pairs that survive demotion, in input order. Demoted
     * pairs are dropped — but each SNI keeps at least [floor]
     * pairs: when fewer than [floor] survive, the demoted pairs
     * of that SNI with the OLDEST last failure are restored
     * first (the least-suspect pair wins), so a flaky network
     * can never empty the map. A group with fewer than [floor]
     * pairs to begin with is returned whole.
     * v1.36 (item C): pairs of an IP-demoted IP are dropped with
     * the rest — and the floor NEVER restores them. A dead IP
     * (2+ SNIs failed, or a 0-byte tunnel) stays out of every SNI
     * until its window expires, even when it is the only pair of
     * that SNI: the dial then has no pair for that SNI, which is
     * exactly what the 0-pair fail-fast ([ZeroPairFailFastPure])
     * turns into a fast, honest failure instead of a doomed dial.
     */
    fun filterPairs(
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        failures: Map<String, List<Long>>,
        nowMs: Long,
        floor: Int = FLOOR_PER_SNI,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val pruned = prunedFailures(failures, nowMs)
        val demoted = pruned.keys.toSet()
        val ipDemoted = demotedIps(failures, nowMs)
        val bySni = LinkedHashMap<String, MutableList<PsiphonConfigPure.VerifiedSniPair>>()
        for (p in pairs) bySni.getOrPut(p.sni.trim().lowercase()) { ArrayList() } += p
        val out = ArrayList<PsiphonConfigPure.VerifiedSniPair>()
        for ((_, group) in bySni) {
            val kept = group.filter { key(it.ip, it.sni) !in demoted && it.ip.trim() !in ipDemoted }
            if (kept.size >= floor) {
                out += kept
            } else {
                // Restore the least-recently-failed demoted pairs first —
                // but NEVER a pair whose IP is demoted (v1.36).
                val demotedHere = group.filter { key(it.ip, it.sni) in demoted && it.ip.trim() !in ipDemoted }
                    .sortedBy { pruned[key(it.ip, it.sni)]?.maxOrNull() ?: 0L }
                val restored = (kept + demotedHere.take(floor - kept.size))
                // Keep the group's original order.
                out += group.filter { it in restored }
            }
        }
        return out
    }
}

/** Provider-level demotion for the auto ladder (v1.35, item B).
 *
 * A provider whose tier just failed (any failure: no tunnel, or
 * a connected tunnel that carried no traffic) is skipped at the
 * START of the next tap — the ladder never re-burns a full tier
 * budget on a provider that failed minutes ago. Same ~10 min
 * window as the pair demotion. Stored in the existing LIVE_PREFS
 * file ("renamer_psiphon_live", key cdn_provider_demoted_v135):
 * the record is written by the main process (the ladder) and
 * read by the main process (the next tap's plan) — no
 * cross-process file needed. Format: "provider|ts;provider|ts"
 * (latest-wins per provider).
 */
object ProviderDemotionPure {

    /** A failed provider stays out of the next taps for this long. */
    const val DEMOTE_WINDOW_MS = 10L * 60 * 1000

    /** Only concrete provider tiers can be demoted — the
     *  all-fronted catch-all tier is never skipped, and "auto"
     *  is not a provider. */
    fun isSkippableTier(tier: String): Boolean =
        tier.trim().lowercase() in setOf(
            PsiphonMethodsPure.CDN_AKAMAI,
            PsiphonMethodsPure.CDN_FASTLY,
            PsiphonMethodsPure.CDN_BUNNY,
            PsiphonMethodsPure.CDN_EDGE,
        )

    /** Parse "provider|ts;…". Unknown / "auto" providers dropped. */
    fun decode(raw: String?): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        if (raw.isNullOrBlank()) return out
        for (seg in raw.split(';')) {
            val s = seg.trim()
            if (s.isEmpty()) continue
            val bar = s.indexOf('|')
            if (bar <= 0 || bar == s.length - 1) continue
            val provider = s.substring(0, bar).trim().lowercase()
            if (!isSkippableTier(provider)) continue
            val at = s.substring(bar + 1).trim().toLongOrNull() ?: continue
            if (at <= 0L) continue
            out[provider] = at
        }
        return out
    }

    fun encode(records: Map<String, Long>): String =
        records.entries.filter { it.value > 0L }
            .joinToString(";") { (provider, at) -> "$provider|$at" }

    /** Record one provider failure at [nowMs] (latest-wins). A
     *  non-skippable provider ("auto" / garbage) is ignored. */
    fun record(records: Map<String, Long>, provider: String, nowMs: Long): Map<String, Long> {
        val p = provider.trim().lowercase()
        if (!isSkippableTier(p)) return records
        val out = LinkedHashMap(records)
        out[p] = nowMs
        return out
    }

    /** Providers failed within the window (live demotions). */
    fun demotedProviders(records: Map<String, Long>, nowMs: Long): Set<String> =
        records.entries.filter { (p, at) -> isSkippableTier(p) && at <= nowMs && nowMs - at < DEMOTE_WINDOW_MS }
            .map { it.key }.toSet()

    /** Minutes since the provider failed (0 when never / expired). */
    fun minutesSinceFailure(records: Map<String, Long>, provider: String, nowMs: Long): Long {
        val at = records[provider.trim().lowercase()] ?: return 0L
        if (at > nowMs || nowMs - at >= DEMOTE_WINDOW_MS) return 0L
        return (nowMs - at) / 60_000L
    }

    /**
     * The ladder plan with demoted providers skipped. The
     * all-fronted tier is never dropped (it is the catch-all,
     * not a provider). When filtering would empty the plan —
     * every provider failed within the window — the ORIGINAL
     * plan is kept whole: demotion never leaves a tap with
     * nothing to dial (the window expires on its own).
     */
    fun filterPlan(
        plan: List<CdnFastPathPure.TierStep>,
        demoted: Set<String>,
    ): List<CdnFastPathPure.TierStep> {
        if (plan.isEmpty() || demoted.isEmpty()) return plan
        val kept = plan.filter { step ->
            step.tier == CdnFastPathPure.TIER_ALL_FRONTED || step.tier.trim().lowercase() !in demoted
        }
        return if (kept.isEmpty()) plan else kept
    }
}

/** The connect-but-0-bytes signature (v1.35, item B).
 *
 * Log c6Fc: the tunnel connected (ConnectedServer U7zyrnXe,
 * 16:27:04.04), the TUN came up, and ~5 s later the library
 * reported "tunnel failed: U7zyrnXe" + "TotalBytesTransferred:
 * {diagnosticID: U7zyrnXe, received: 0, sent: 0}" (16:27:09.61)
 * — the pair that dialled it (90.98.0.1, k.sni.global.fastly.net)
 * produced a tunnel that carried nothing. That pair is demoted
 * (see [PairDemotionPure]).
 */
object ZeroByteTunnelPure {

    data class TotalBytes(val diagnosticId: String, val received: Long, val sent: Long)

    private val ID = Regex("\"diagnosticID\"\\s*:\\s*\"([^\"]+)\"")
    private val RECEIVED = Regex("\"received\"\\s*:\\s*(\\d+)")
    private val SENT = Regex("\"sent\"\\s*:\\s*(\\d+)")

    /** Parse a "TotalBytesTransferred: {...}" diagnostic line; null when it is not one. */
    fun parseTotalBytes(message: String): TotalBytes? {
        if (!message.contains("TotalBytesTransferred:")) return null
        val id = ID.find(message)?.groupValues?.getOrNull(1).orEmpty()
        val received = RECEIVED.find(message)?.groupValues?.getOrNull(1)?.toLongOrNull()
        val sent = SENT.find(message)?.groupValues?.getOrNull(1)?.toLongOrNull()
        if (id.isEmpty() || received == null || sent == null) return null
        return TotalBytes(id, received, sent)
    }

    /** True when the tunnel carried nothing at all. */
    fun isZeroByte(t: TotalBytes?): Boolean = t != null && t.received == 0L && t.sent == 0L
}
