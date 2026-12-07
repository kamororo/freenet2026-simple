package com.renamer

/** FreeNet2026(simple) v1.32 — pure (JVM-tested) rules behind the WARP
 *  SNI scan, the per-network dial memory and the stuck-connect fix.
 *
 *  Evidence: device log TJsa (2026-12-07 12:43–12:50 Tehran, v1.31):
 *  - every aether dial sent SNI www.cloudflare.com (L99 "Dial facts:
 *    SNI=www.cloudflare.com") — there was no other SNI in the app;
 *  - the 12:43 build hit "connect-ip 400=19 on 13 gateway(s), 200=1"
 *    (L79) — TLS was established each time (L8/L35/L62) and the CONNECT
 *    was refused with 400 right after, on IPv4;
 *  - on network "mci" 162.159.198.2 H2 got 200 and passed traffic (L120,
 *    L124, L135 "free config saved"); on "wifi" the SAME saved record was
 *    reused (L152 gateway 162.159.198.2) and got 400 on 198.2, 108.162.193.0,
 *    193.1, 195.1 and GOOL 193.2 (L166–L251) — one network's pair was
 *    replayed on another;
 *  - the network key is only "mci" / "wifi" (L87, L149): an Aptel SIM
 *    (an MVNO on the MCI network) and a plain MCI SIM both read "mci",
 *    and every Wi-Fi ISP reads "wifi";
 *  - a cancel tap (L287 branch=cancel) followed 0.42 s later by a connect
 *    tap (L290) cleared the global cancel flag before the old worker saw
 *    it; the old worker kept its connect claim through a 12 s verify and a
 *    GOOL fallback (L302–L325), and every tap in between was refused
 *    "another connect is already starting" (L292, L295, L298, L301, L323)
 *    until the app was restarted (L328).
 *
 *  Field intel from the user (2026-12-07): Iranian ISPs block masque-h2 by
 *  SNI on IPv4 (www.cloudflare.com included); whitelisted SNIs such as
 *  chatgpt.com work; on IPv6 masque-h2 connects with any SNI. */
object WarpSniPure {
    /** aether's own default (consts.rs DEFAULT_MASQUE_SNI). */
    const val DEFAULT_SNI = "www.cloudflare.com"

    /** The candidate list, in priority order. chatgpt.com and
     *  www.oracle.com first (user intel + the friend's tip); then the
     *  friend's tested list; then plausible fronting names; the old
     *  default www.cloudflare.com and the WARP client's own
     *  consumer-masque.cloudflareclient.com LAST (aether's help text: Iran's
     *  firewall resets a ClientHello whose SNI ends in cloudflareclient.com). */
    val CANDIDATES: List<String> = listOf(
        "chatgpt.com", "www.oracle.com",
        "grok.com", "hcaptcha.com", "github.com", "sciencedirect.com",
        "elsevier.com", "researchgate.net", "hyundai.com", "verizon.com",
        "scopus.com", "sourceforge.net", "speedtest.net", "npmjs.com",
        "tandfonline.com", "speedtest.org", "qaraati.ir", "iranva.ir",
        "yahoo.com",
        "www.speedtest.net", "www.visa.com", "discord.com",
        "cdnjs.cloudflare.com", "zula.ir",
        DEFAULT_SNI,
        "consumer-masque.cloudflareclient.com"
    )

    /** TLS pre-filter: per-handshake timeout, overall wall clock,
     *  parallelism, how many IPv4 / IPv6 gateways and how many SNIs on
     *  IPv6 (any SNI works there, so only a few are tried). */
    const val PREFILTER_TIMEOUT_MS = 2_500
    const val PREFILTER_CAP_MS = 8_000L
    const val PREFILTER_THREADS = 32
    const val MAX_PREFILTER_V4_GATEWAYS = 3
    const val MAX_PREFILTER_V6_GATEWAYS = 2
    const val V6_SNIS = 2
    /** Real-traffic test: at most this many pairs, each with its own short
     *  SOCKS wait; the whole scan is bounded by the budget below. */
    const val MAX_REAL_PAIRS = 6
    const val PAIR_SOCKS_WAIT_MS = 9_000L
    const val PAIR_TRAFFIC_TIMEOUT_MS = 7_000
    const val CONNECT_SCAN_BUDGET_MS = 30_000L
    const val BUILD_SCAN_BUDGET_MS = 40_000L

    private val HOST_RE = Regex("^(?=.{1,253}$)([a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")

    fun isValidSni(s: String?): Boolean {
        val t = s?.trim()?.lowercase() ?: return false
        if (t.isEmpty() || t.contains(':')) return false
        if (Regex("^[0-9.]+$").matches(t)) return false
        return HOST_RE.matches(t)
    }

    /** The SNIs to try, the last-known-good one first, then the list
     *  (deduped, invalid names dropped). */
    fun orderedCandidates(lastGood: String?, extra: List<String> = emptyList()): List<String> {
        val out = LinkedHashSet<String>()
        if (isValidSni(lastGood)) out += lastGood!!.trim().lowercase()
        for (s in extra) if (isValidSni(s)) out += s.trim().lowercase()
        for (s in CANDIDATES) out += s
        return out.toList()
    }

    fun isV6(ip: String): Boolean = ip.contains(':')

    /** The IPv4 gateways the pre-filter handshakes against: the remembered
     *  one, the record's, the network's clean list, then the fetch/priority
     *  candidates — deduped, IPv4 only, capped. */
    fun prefilterV4Gateways(sources: List<List<String>>, max: Int = MAX_PREFILTER_V4_GATEWAYS): List<String> {
        val out = LinkedHashSet<String>()
        for (src in sources) for (ip in src) {
            val t = ip.trim()
            if (t.isNotEmpty() && !isV6(t)) out += t
            if (out.size >= max) return out.toList()
        }
        return out.toList()
    }

    fun prefilterV6Gateways(all: List<String>, networkHasV6: Boolean, max: Int = MAX_PREFILTER_V6_GATEWAYS): List<String> =
        if (!networkHasV6) emptyList() else all.map { it.trim() }.filter { it.isNotEmpty() && isV6(it) }.distinct().take(max)

    data class TlsResult(val gw: String, val sni: String, val ok: Boolean, val ms: Long, val certFp: String = "")

    /** A pair whose leaf certificate differs from the certificate the
     *  same gateway shows for most other SNIs is a suspect interception
     *  (a middlebox terminating TLS) — it is tested last, never first. */
    fun suspectPairs(results: List<TlsResult>): Set<Pair<String, String>> {
        val out = mutableSetOf<Pair<String, String>>()
        for ((gw, rs) in results.filter { it.ok && it.certFp.isNotBlank() }.groupBy { it.gw }) {
            val counts = rs.groupingBy { it.certFp }.eachCount()
            if (counts.size < 2) continue
            val major = counts.maxByOrNull { it.value }!!
            // a clear majority only (no verdict on a tie)
            if (counts.values.count { it == major.value } > 1) continue
            for (r in rs) if (r.certFp != major.key) out += r.gw to r.sni
        }
        return out
    }

    /** The real-traffic test order (at most [maxPairs], distinct pairs):
     *  1. the last-known-good pair for this network (always, even untested);
     *  2. IPv6 gateways that passed the handshake (any SNI works there —
     *     the best-priority passing SNI) — preferred when they pass;
     *  3. per SNI in priority order that passed on an IPv4 gateway: one
     *     pair, gateways rotated across the fastest passing ones so one
     *     dead gateway cannot sink every SNI;
     *  suspect (intercepted) pairs come after all clean ones. */
    fun planRealTests(
        results: List<TlsResult>,
        sniOrder: List<String>,
        lastGood: Pair<String, String>?,
        maxPairs: Int = MAX_REAL_PAIRS
    ): List<Pair<String, String>> {
        val suspect = suspectPairs(results)
        val okRes = results.filter { it.ok }
        val prio = { s: String -> sniOrder.indexOf(s).let { if (it < 0) Int.MAX_VALUE else it } }
        val out = LinkedHashSet<Pair<String, String>>()
        if (lastGood != null && lastGood.first.isNotBlank() && isValidSni(lastGood.second)) out += lastGood
        // (2) IPv6
        for (gw in okRes.filter { isV6(it.gw) }.map { it.gw }.distinct()) {
            val best = okRes.filter { it.gw == gw && (gw to it.sni) !in suspect }.minByOrNull { prio(it.sni) }
            if (best != null) out += gw to best.sni
        }
        // (3) IPv4, rotated
        val v4 = okRes.filter { !isV6(it.gw) }
        val gwByLatency = v4.groupBy { it.gw }.mapValues { e -> e.value.minOf { it.ms } }
            .entries.sortedBy { it.value }.map { it.key }
        val snis = v4.map { it.sni }.distinct().sortedBy { prio(it) }
        val clean = mutableListOf<Pair<String, String>>()
        val dirty = mutableListOf<Pair<String, String>>()
        for ((i, sni) in snis.withIndex()) {
            val passed = v4.filter { it.sni == sni }.map { it.gw }.toSet()
            if (passed.isEmpty() || gwByLatency.isEmpty()) continue
            val rotated = gwByLatency[i % gwByLatency.size]
            val gw = if (rotated in passed) rotated else gwByLatency.first { it in passed }
            val p = gw to sni
            if (p in suspect) dirty += p else clean += p
        }
        for (p in clean) out += p
        for (p in dirty) out += p
        return out.take(maxPairs)
    }

    /** The log rendering of one pair. */
    fun pairLabel(gw: String, sni: String): String = "$gw + SNI $sni"
}

/** v1.32 — the fine network identity. "wifi" alone could not tell two
 *  Wi-Fi ISPs apart, and an Aptel SIM (MVNO on MCI) read "mci" like a plain
 *  MCI SIM. The fine key adds the SIM operator code + name on mobile and the
 *  public-IP ASN on Wi-Fi / ethernet (looked up once per attached network).
 *  The coarse class stays the key's first segment. */
object NetKeyPure {
    fun normName(s: String): String =
        s.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(16)

    fun fineKey(
        transport: String,
        carrierClass: String,
        simOp: String,
        netOp: String,
        simName: String,
        netName: String,
        asn: Int?
    ): String {
        val t = transport.trim().lowercase()
        val c = carrierClass.trim().lowercase().ifBlank { "unknown" }
        val asPart = if (asn != null && asn > 0) ":as$asn" else ""
        return when (t) {
            "wifi" -> "wifi$asPart"
            "ethernet" -> "fixed$asPart"
            "mobile", "cellular" -> {
                val op = simOp.trim().ifBlank { netOp.trim() }.filter { it.isDigit() }
                val name = normName(simName.ifBlank { netName })
                listOf(c, op, name).filter { it.isNotEmpty() }.joinToString(":")
            }
            else -> c
        }
    }

    /** The coarse class ("mci", "wifi", …) of a fine key. */
    fun coarseOf(fine: String): String = fine.substringBefore(':')

    /** True when the key could not tell the ISP (a Wi-Fi / fixed key
     *  without an ASN) — the caller looks the ASN up first. */
    fun needsAsn(transport: String): Boolean =
        transport.trim().lowercase().let { it == "wifi" || it == "ethernet" }

    private val CF_ASN = Regex("\"asn\"\\s*:\\s*\"?(\\d+)")
    private val CF_ORG = Regex("\"asOrganization\"\\s*:\\s*\"([^\"]*)\"")
    private val AS_LINE = Regex("\\bAS(\\d{1,10})\\b")

    /** speed.cloudflare.com/meta → asn. */
    fun parseCfMetaAsn(json: String): Int? = CF_ASN.find(json)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
    fun parseCfMetaOrg(json: String): String = CF_ORG.find(json)?.groupValues?.get(1).orEmpty()
    /** ip-api.com/line/?fields=as → "AS58224 Iran Telecommunication …". */
    fun parseAsLine(text: String): Int? = AS_LINE.find(text)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }

    /** Does the network have a usable global IPv6 address? (link-local
     *  fe80::/10, ULA fc00::/7 and loopback do not count). */
    fun hasGlobalIpv6(addresses: List<String>): Boolean = addresses.any { a ->
        val t = a.trim().lowercase().substringBefore('%').substringBefore('/')
        t.contains(':') && t != "::1" && !t.startsWith("fe8") && !t.startsWith("fe9") &&
            !t.startsWith("fea") && !t.startsWith("feb") && !t.startsWith("fc") && !t.startsWith("fd")
    }
}

/** v1.32 — the per-network WARP dial memory: (gateway, SNI, transport)
 *  per fine network key. The registered WARP identity is shared by every
 *  network; only these dial parameters are per network. Stored as one
 *  tab-separated line per network (no JSON — pure and tiny). */
object WarpDialStorePure {
    /** A remembered pair stays trusted this long; a failure forgets it
     *  earlier (the connect re-scans). */
    const val FRESH_MS = 14L * 24 * 60 * 60 * 1000
    const val MAX_NETWORKS = 24

    data class DialPair(val gw: String, val sni: String, val carrier: String, val at: Long)

    fun encode(store: Map<String, DialPair>): String = store.entries.joinToString("\n") { (k, p) ->
        listOf(k, p.gw, p.sni, p.carrier, p.at.toString()).joinToString("\t") { it.replace('\t', ' ').replace('\n', ' ') }
    }

    fun decode(text: String): Map<String, DialPair> {
        val out = LinkedHashMap<String, DialPair>()
        for (line in text.lines()) {
            val f = line.split('\t')
            if (f.size < 5) continue
            val k = f[0].trim(); val gw = f[1].trim(); val sni = f[2].trim().lowercase()
            val at = f[4].trim().toLongOrNull() ?: continue
            if (k.isEmpty() || gw.isEmpty() || !WarpSniPure.isValidSni(sni)) continue
            out[k] = DialPair(gw, sni, f[3].trim().lowercase().ifBlank { "h2" }, at)
        }
        return out
    }

    fun isFresh(p: DialPair, now: Long): Boolean = now - p.at in 0..FRESH_MS

    /** The pair for THIS network only — never another network's. */
    fun lookup(store: Map<String, DialPair>, key: String, now: Long): DialPair? =
        store[key]?.takeIf { key.isNotBlank() && isFresh(it, now) }

    fun put(store: Map<String, DialPair>, key: String, p: DialPair): Map<String, DialPair> {
        if (key.isBlank()) return store
        val out = LinkedHashMap(store)
        out.remove(key)
        out[key] = p
        while (out.size > MAX_NETWORKS) out.remove(out.keys.first())
        return out
    }

    fun forget(store: Map<String, DialPair>, key: String): Map<String, DialPair> =
        LinkedHashMap(store).apply { remove(key) }

    /** The SNI to put first for a network with no pair yet: the most
     *  recent pair's SNI of any network (a hint only — still tested). */
    fun latestSni(store: Map<String, DialPair>): String? = store.values.maxByOrNull { it.at }?.sni
}

/** v1.32 — the stuck-connect fix (log TJsa L287–L328). */
object ConnectCancelPure {
    /** How long a new tap waits for a cancelled worker to unwind before it
     *  starts (the old worker holds the connect claim until it returns). */
    const val PREV_WORKER_WAIT_MS = 10_000L

    /** The cancel flag may be cleared by a new tap only when no cancel
     *  landed since that tap was taken ([seqAtTap] == [seqNow]) AND no
     *  cancelled worker is still unwinding. A clear while the old worker
     *  still runs is exactly the v1.31 bug: the old worker never saw its
     *  cancel and kept the claim. */
    fun mayClearCancel(seqAtTap: Long, seqNow: Long, previousWorkerAlive: Boolean): Boolean =
        seqAtTap == seqNow && !previousWorkerAlive

    /** What a network change does to a connect in flight. */
    fun midConnectAction(prevKey: String?, newKey: String, connectStarting: Boolean, connected: Boolean): String = when {
        prevKey == null || prevKey == newKey -> "none"
        connectStarting && !connected -> "restart-dial"
        else -> "none"
    }
}
