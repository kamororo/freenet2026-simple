package com.renamer

/**
 * FreeNet2026(simple) v1.42 — pure parts (no Android), pinned by
 * tests/TestV142Model.kt.
 *
 * Evidence: device log sC3C (2026-12-08 ~14:32 Tehran, v1.41, Wi-Fi).
 * Fastly connects on v1.41; Akamai, Bunny and "CDN edge" fail.
 *
 * AKAMAI (57 s, no tunnel) — PROVEN from the log + code:
 *  - The Akamai entries front through
 *    meekFrontingAddressesRegex a([1-9]|1[0-9])([0-9]{2})\.(dsc)?(b|d|g|g2|na|r|w7)\.akamai\.net
 *    (10 FRONTED-MEEK entries in the bundled list). No Akamai SNI was
 *    stored ("Akamai SNI —"), so NO SNI pin was set and the library's
 *    default TransformHostNameProbability (0.5, parameters.go:861)
 *    sent a RANDOM hostname as the TLS SNI on about half of the HTTPS
 *    dials (meekTransformedHostName=true: www.yoganuts.com,
 *    boosterportrungenie.com, ...). Those SNIs were never verified.
 *  - The pair verify's tested-only lines log ONLY after a successful
 *    TLS handshake (testedVerify returns before logging when TLS
 *    fails), so "184.25.50.57 / 2.20.245.168 (a*.akamai.net) NOT
 *    admitted — meek-probe HTTP no answer" means: TLS completed,
 *    then the HTTP request on that connection got no answer in 5 s.
 *    Fastly/Bunny edges answered at once (421/500/404). That matches
 *    the dial failures: 17 of 22 are "ssh: handshake failed ...
 *    MeekConn ... meek connection has closed" (TLS up, meek round
 *    trips die), 5 are tlsdialer timeouts.
 *  - Attempt 1 dialled through only 3 IPs (184.25.50.57 x12,
 *    184.25.51.42 x6, 2.20.245.168 x6) taken from the < 1 h pair
 *    store; 2.20.245.168 had FAILED the meek probe 3-5 s earlier in
 *    the same session, but the store merge never drops a pair that
 *    just failed (mergeVerifiedSniPairs only adds).
 *  - 13 of 48 dials were FRONTED-MEEK-HTTP-OSSH on port 80 and 17
 *    were FRONTED-MEEK-QUIC-OSSH; every one failed (QUIC: dialQUIC
 *    context deadline exceeded).
 *  - Attempt 2 (fresh verify: 0 pairs in 8 s, DoH blocked) dialled on
 *    the library's own DNS and failed the same way.
 *  - NOT the cause (user's reading corrected): stale replay. Every one
 *    of the 48 ConnectingServer lines has "isReplay":false, and
 *    DisableReplay=true is already in the cdn config (v1.39). The
 *    CandidateServers field "replayCandidateCount":10 is the
 *    library's ReplayCandidateCount PARAMETER (a limit, default 10,
 *    parameters.go:871; controller.go:2815 copies the parameter into
 *    the constraints and notice.go logs it) — not a count of
 *    replayed candidates.
 *  INFERRED: on this line the Akamai edges' post-handshake traffic
 *  is blackholed for a*.akamai.net SNIs (DPI); whether a different
 *  Akamai SNI gets through is unknown until the device log shows it.
 *  FIX (this file): [AkamaiSniPure] (verify + pin a well-known Akamai
 *  SNI, pairs filtered to the pin), [CdnPinProtocolsPure] (TLS 443
 *  only for Akamai/Bunny pins; Fastly keeps the port-80 variant it
 *  won with), [StalePairEvictionPure].
 *
 * EDGE (0 s) — PROVEN: the bundled list has 17 fronted entries: 13
 * Akamai (BACEC04E64813F2B), 3 Fastly (089D05B86ACE8D3B), 1 Bunny
 * (6B25149BBD58DBA0) — ZERO entries fronted by any other CDN. The
 * v1.28 strict edge rule (no Akamai/Fastly/Bunny front) therefore
 * leaves nothing to dial on ANY line, whatever the edge-IP store
 * holds. FIX: [EdgeFallbackPure] (user order v1.42): when the list
 * has no edge-fronted entry, the edge pick dials the fronted entries
 * through the verified (IP, SNI) pairs / the edge IPs, and with no
 * pair at all through the library's live DNS of the entries' own
 * fronting addresses (the bounded last-resort dial).
 *
 * BUNNY (22 s) — PROVEN: one Bunny entry (forsonic-sprine-disual.b-cdn.net,
 * CA). 7 of 8 Bunny edges answer the probe with HTTP 404, and the dial
 * ended "its only server kept failing (meek closed / HTTP 404)" — the
 * same server-side 404 as logs m6rC/c6Fc. INFERRED: the pull zone /
 * origin behind it is gone; nothing in the client can fix one dead
 * embedded entry. FIX: a clear Persian message ([PinnedFailureTextPure])
 * + the remote server list is finally fetched in the background after
 * a successful connection, through the tunnel ([RemoteListWiringPure];
 * PsiphonRemoteList existed since v1.22 but was never called), so a
 * fresh list can bring live Bunny/edge entries for the NEXT tap. The
 * library's own RSL fetcher and tactics stay OFF for pinned dials
 * (an RSL import into the isolated datastore would put other
 * providers' entries into the iterator — the v1.24 lock bug).
 */

/** Akamai: which SNIs to verify, and which one the dial pins. */
object AkamaiSniPure {

    /** Well-known Akamai-owned TLS names (cert CN a248.e.akamai.net,
     *  SANs *.akamaized.net / *.akamaihd.net — the "akamai" cert token
     *  matches them). Sources: matinhimself/mattlab README ("tries CDN
     *  hostnames first (a248.e.akamai.net, a.akamaized.net) which
     *  DNS-resolve to locally-reachable Akamai edges"); Fifield et al.
     *  2015 (a248.e.akamai.net as the Akamai front); ShiroKhorshid
     *  scanner (Akamai SNIs a248.e.akamai.net, ...). */
    val ALT_SNIS: List<String> = listOf("a248.e.akamai.net", "a.akamaized.net")

    /** How many generated a*.akamai.net names join the verify. */
    const val GENERATED_NAMES = 2

    /** The SNIs the Akamai pair verify tests, in order: the stored /
     *  user-typed Akamai SNI (any valid host — it no longer has to
     *  match the entries' regex), the well-known names, then the
     *  generated a*.akamai.net names. Distinct, case-insensitive. */
    fun verifySnis(stored: String, generated: List<String>): List<String> {
        val out = LinkedHashMap<String, String>()
        fun add(s: String) {
            val t = s.trim()
            if (t.isEmpty() || !PsiphonOptionsPure.isValidSniHost(t)) return
            val k = t.lowercase()
            if (k !in out) out[k] = t
        }
        add(stored)
        for (s in ALT_SNIS) add(s)
        for (s in generated) add(s)
        return out.values.toList()
    }

    fun isAltSni(sni: String): Boolean = ALT_SNIS.any { it.equals(sni.trim(), ignoreCase = true) }

    private fun isAkamaiEntry(json: String): Boolean =
        PsiphonConfigPure.frontingProviderIdOfEntryJson(json)?.trim()?.uppercase() == PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID &&
            !PsiphonConfigPure.meekFrontingDisableSniOfEntryJson(json)

    /** The decoded Akamai entries (SNI-bearing) among [entryLines]. */
    fun akamaiEntryJsons(entryLines: List<String>): List<String> =
        entryLines.mapNotNull { line ->
            val json = try { PsiphonConfigPure.decodeServerEntry(line) } catch (_: Exception) { null }
            json?.takeIf { isAkamaiEntry(it) }
        }

    /** A pair SNI that can carry an Akamai dial: matches an entry's own
     *  fronting regex/addresses, is a well-known Akamai name, or is the
     *  stored Akamai SNI. */
    fun isAkamaiSni(sni: String, stored: String, akamaiJsons: List<String>): Boolean {
        val s = sni.trim()
        if (s.isEmpty()) return false
        if (isAltSni(s)) return true
        if (stored.isNotBlank() && s.equals(stored.trim(), ignoreCase = true)) return true
        return akamaiJsons.any { PsiphonConfigPure.sniMatchesDial(s, it) }
    }

    /** v1.43 (S7 / B12): the pin needs at least this many verified IPs
     *  to be preferred — one IP is a single point of failure (log SEQb:
     *  10 entries x 12 workers on one edge). */
    const val MIN_PIN_IPS = 2

    /** The SNI the Akamai dial pins. v1.43 (S7): counted in DISTINCT
     *  verified IPs, and an SNI with >= [MIN_PIN_IPS] IPs is preferred:
     *  the stored SNI wins when it has >= 2 IPs; else the SNI with the
     *  most IPs (ties: the earlier one — the pairs arrive ranked by
     *  latency) when that one has >= 2; else (every SNI has <= 1 IP) the
     *  stored SNI when it has a pair, else the best. Null = no verified
     *  Akamai pair (no pin; the dial is the last resort). Unchanged
     *  in v1.44 — [plan] decides whether the chosen pin is USED. */
    fun choosePin(stored: String, akamaiPairs: List<PsiphonConfigPure.VerifiedSniPair>): String? {
        if (akamaiPairs.isEmpty()) return null
        val st = stored.trim()
        val ipsBySni = LinkedHashMap<String, MutableSet<String>>()
        val firstSpelling = LinkedHashMap<String, String>()
        for (p in akamaiPairs) {
            val k = p.sni.trim().lowercase()
            ipsBySni.getOrPut(k) { LinkedHashSet() } += p.ip.trim()
            if (k !in firstSpelling) firstSpelling[k] = p.sni.trim()
        }
        val storedKey = st.lowercase().takeIf { st.isNotEmpty() && it in ipsBySni }
        if (storedKey != null && (ipsBySni[storedKey]?.size ?: 0) >= MIN_PIN_IPS) return firstSpelling[storedKey]
        var bestKey: String? = null
        var bestCount = -1
        for ((k, ips) in ipsBySni) if (ips.size > bestCount) { bestKey = k; bestCount = ips.size }
        if (bestKey != null && bestCount >= MIN_PIN_IPS) return firstSpelling[bestKey]
        if (storedKey != null) return firstSpelling[storedKey]
        return bestKey?.let { firstSpelling[it] }
    }

    data class Plan(
        /** The wire TLS SNI for every Akamai HTTPS dial (null = no pin).
         *  v1.44: a pin needs >= [MIN_PIN_IPS] IPs behind it — a pin
         *  on ONE IP is a single point of failure (log SEQb: the
         *  1-IP pin's edge was dropped by the verify mid-dial while
         *  the dial hammered it 24 times). Below that, NO pin and
         *  ALL verified Akamai pairs feed the map (the dial spreads
         *  instead of collapsing onto one edge). */
        val pin: String?,
        /** The pairs the dial's preresolved map may use: only the
         *  pin's when pinned, ALL verified Akamai pairs when not. */
        val pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        /** Distinct IPs the returned pairs cover (the pin's IPs
         *  when pinned) — the ladder's short-budget signal. */
        val pinIps: Int,
    )

    /** The Akamai dial plan. Not Akamai / no SNI-bearing Akamai entry
     *  = unchanged pairs, no pin. v1.44: the pin is USED only when
     *  >= [MIN_PIN_IPS] IPs back it; a 1-IP pin is dropped (pin
     *  null) and the full verified Akamai set is kept — the dial
     *  spreads across every verified edge instead of hammering
     *  the one the verify just dropped.
     *  v1.45 (Fix 2A): when no pin is chosen, the returned pairs
     *  are the AKAMAI-FILTERED list, never the unfiltered input —
     *  the old code returned `pairs` here, so a dial with zero
     *  Akamai pairs (2hds attempt 2: the store re-read admitted
     *  80 foreign pairs) handed 21 foreign pairs to the map as
     *  "verified Akamai pairs". */
    fun plan(
        provider: String,
        stored: String,
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        dialEntryLines: List<String>,
    ): Plan {
        if (PsiphonMethodsPure.sanitizeCdnProvider(provider) != PsiphonMethodsPure.CDN_AKAMAI) return Plan(null, pairs, 0)
        val jsons = akamaiEntryJsons(dialEntryLines)
        if (jsons.isEmpty()) return Plan(null, pairs, 0)
        val ak = pairs.filter { isAkamaiSni(it.sni, stored, jsons) && isAkamaiPairIp(it.ip) }
        val pin = choosePin(stored, ak) ?: return Plan(null, ak, 0)
        val kept = ak.filter { it.sni.trim().equals(pin, ignoreCase = true) }
        val pinIps = kept.map { it.ip.trim() }.distinct().size
        if (pinIps < MIN_PIN_IPS) return Plan(null, ak, ak.map { it.ip.trim() }.distinct().size)
        return Plan(pin, kept, pinIps)
    }

    /**
     * v1.45 (Fix 2A): a pair's IP must not be KNOWN to belong to
     * another CDN. The store holds pairs from EVERY provider's
     * verify (legitimate — each provider's own verify admitted
     * them), so a foreign pair can only reach an Akamai dial
     * through a filing mistake; the SNI gate is the primary
     * filter and this is defence in depth. Akamai ranges do not
     * overlap the other CDNs', so a real Akamai IP is never
     * dropped; unknown IPs (detect == null) are kept.
     */
    fun isAkamaiPairIp(ip: String): Boolean =
        when (CdnPools.detect(ip.trim())) {
            null, "akamai" -> true
            else -> false
        }

    /** The preresolved map with the pin honoured: the stock
     *  [PsiphonConfigPure.verifiedPreresolvedCidrs] plus, when a pin is
     *  set, every pair verified WITH the pin filed under each
     *  SNI-bearing Akamai entry's provider ID (with the pin every
     *  Akamai HTTPS dial sends exactly that SNI, whatever a*.akamai.net
     *  name the library draws for the DNS step).
     *  v1.44: with NO pin (a 1-IP pin was lifted by [plan]) EVERY
     *  given pair is filed the same way — the stock map files
     *  NOTHING for the well-known SNIs (a248.e.akamai.net fails
     *  the entries' regex), so falling back to it would empty
     *  the map. All given pairs passed the tested-only gate,
     *  so filing them under the provider ID is the same
     *  mechanism as the pin filing, only wider.
     *  v1.45 (Fix 2A): the "EVERY given pair" wording was the
     *  bug — the pinned retry (2hds attempt 2) joined a
     *  still-running verify, the store re-read admitted ALL 80
     *  stored pairs (all providers), the Akamai filter found
     *  none, plan() returned the UNFILTERED list with pin=null,
     *  and this function filed Cloudflare/Fastly/Bunny IPs under
     *  the Akamai provider ID (ConnectingServer lines prove
     *  attempt 2 dialled ZERO real Akamai IPs). Now the filing
     *  is gated: with no pin, only pairs that ARE Akamai pairs
     *  (Akamai SNI + not a known other CDN's IP) are filed;
     *  with a pin, only the pin's pairs (same IP gate). The
     *  builder passes plan.pairs, which plan() already filtered
     *  — this gate is the last line of defence for any caller
     *  that passes an unfiltered list. */
    fun preresolvedWithPin(
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        entryLines: List<String>,
        pin: String?,
        stored: String = "",
    ): Map<String, List<String>> {
        val base = PsiphonConfigPure.verifiedPreresolvedCidrs(pairs, entryLines)
        val out = LinkedHashMap<String, MutableList<String>>()
        for ((k, v) in base) out[k] = v.toMutableList()
        val jsons = akamaiEntryJsons(entryLines)
        for (line in entryLines) {
            val json = try { PsiphonConfigPure.decodeServerEntry(line) } catch (_: Exception) { null } ?: continue
            if (!isAkamaiEntry(json)) continue
            val pid = PsiphonConfigPure.frontingProviderIdOfEntryJson(json) ?: continue
            for (p in pairs) {
                if (!pin.isNullOrBlank() && !p.sni.trim().equals(pin.trim(), ignoreCase = true)) continue
                if (pin.isNullOrBlank() && !isAkamaiSni(p.sni, stored, jsons)) continue
                if (!isAkamaiPairIp(p.ip)) continue
                val cidr = if (p.ip.contains(':')) "${p.ip.trim()}/128" else "${p.ip.trim()}/32"
                val list = out.getOrPut(pid) { ArrayList() }
                if (cidr !in list) list += cidr
            }
        }
        return out
    }

    fun pinLogLine(plan: Plan, verifiedSnis: List<String>): String =
        if (plan.pin == null)
            if (plan.pairs.isEmpty())
                "Psiphon Akamai SNI: no verified Akamai (IP, SNI) pair — no SNI pin (tested: ${verifiedSnis.joinToString(", ").ifBlank { "—" }})"
            else
                "Psiphon Akamai SNI: no SNI has >= $MIN_PIN_IPS verified IPs — NO pin; all ${plan.pairs.size} verified Akamai pair(s) on ${plan.pinIps} IP(s) feed the map instead of collapsing onto one edge (v1.44; SEQb: the 1-IP pin's edge was dropped by the verify mid-dial)"
        else
            "Psiphon Akamai SNI: pinned ${plan.pin} on ${plan.pinIps} verified IP(s) — every Akamai HTTPS dial sends this SNI " +
                "(TransformHostNameProbability=1.0; v1.41 sent a random SNI on ~half the dials); only pairs verified with it feed the map" +
                (if (plan.pinIps == 1) " — WARNING: a single verified IP (one point of failure; no SNI with >= $MIN_PIN_IPS IPs verified; short budget in the auto ladder, smaller worker pool)" else "")
}

/** The fronted-meek protocols a PINNED provider dials (v1.42). */
object CdnPinProtocolsPure {
    const val TLS = "FRONTED-MEEK-OSSH"
    const val HTTP = "FRONTED-MEEK-HTTP-OSSH"
    const val QUIC = "FRONTED-MEEK-QUIC-OSSH"

    /** Evidence seed: Fastly's last verified win before v1.42 was
     *  lUkWvBBj (JP) over FRONTED-MEEK-HTTP-OSSH (sC3C: "last verified
     *  server lUkWvBBj (JP, FRONTED-MEEK-HTTP-OSSH, method cdn)"; 6RyQ:
     *  lUkWvBBj is the Fastly tunnel that carried 95917 B).
     *  v1.44: Akamai joins the HTTP seed. The sC3C "all 30 Akamai
     *  HTTP/QUIC dials failed" that justified TLS-only was
     *  CONFOUNDED: those dials all went through the collapsed
     *  single-IP map (SEQb attempt 1: every dial to ONE IP,
     *  23.194.190.134) — the IPs were silent on every protocol,
     *  which proves nothing about HTTP. Port-80 meek sends NO
     *  TLS SNI, so SNI-keyed post-handshake blackholing (the
     *  v1.42 inference for the Akamai silence) cannot touch it.
     *  QUIC stays out (sC3C: dialQUIC context deadline on every
     *  attempt). A learned win still narrows it per provider. */
    val SEED_WON: Map<String, Set<String>> = mapOf(
        PsiphonMethodsPure.CDN_FASTLY to setOf(HTTP),
        PsiphonMethodsPure.CDN_AKAMAI to setOf(HTTP),
    )

    fun appliesTo(provider: String): Boolean = when (PsiphonMethodsPure.sanitizeCdnProvider(provider)) {
        PsiphonMethodsPure.CDN_AKAMAI, PsiphonMethodsPure.CDN_FASTLY, PsiphonMethodsPure.CDN_BUNNY -> true
        else -> false
    }

    /** The LimitTunnelProtocols of a cdn dial on [provider]. A user who
     *  unticked a protocol (non-default set) keeps exactly their set.
     *  With the default set, a pinned provider dials TLS 443 only plus
     *  any protocol that provider has WON with (seed + learned);
     *  auto / edge / all keep the default set. */
    fun limitFor(provider: String, userEnabled: List<String>, won: Map<String, Set<String>>): List<String> {
        val user = CdnProtocolPure.sanitize(userEnabled)
        if (!appliesTo(provider)) return user
        if (user.toSet() != CdnProtocolPure.ALL.toSet()) return user
        val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        val allowed = HashSet<String>()
        allowed += TLS
        SEED_WON[p]?.let { allowed += it }
        won[p]?.let { allowed += it }
        val out = CdnProtocolPure.ALL.filter { it in allowed }
        return if (out.isEmpty()) user else out
    }

    /** The builders' entry point: [base] is the limit the v1.41 code
     *  computed (cdnLimitProtocols(...) ?: the method's own limit). A
     *  fronted-meek cdn limit is narrowed per [provider]; any other
     *  limit (direct / conduit, null) passes through untouched. */
    fun forDial(provider: String, base: List<String>?, won: Map<String, Set<String>>): List<String>? {
        if (base == null || base.isEmpty()) return base
        if (!base.all { it in CdnProtocolPure.ALL }) return base
        return limitFor(provider, base, won)
    }

    /** Store: one "provider|PROTOCOL" line per win. */
    fun parseWon(raw: String): Map<String, Set<String>> {
        val out = LinkedHashMap<String, MutableSet<String>>()
        for (line in raw.lines()) {
            val parts = line.trim().split('|')
            if (parts.size < 2) continue
            val prov = PsiphonMethodsPure.sanitizeCdnProvider(parts[0].trim())
            val proto = parts[1].trim()
            if (!appliesTo(prov) || proto !in CdnProtocolPure.ALL) continue
            out.getOrPut(prov) { LinkedHashSet() } += proto
        }
        return out
    }

    fun recordWon(raw: String, provider: String, protocol: String): String {
        val prov = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        val proto = protocol.trim()
        val cur = parseWon(raw)
        if (!appliesTo(prov) || proto !in CdnProtocolPure.ALL) return encodeWon(cur)
        val next = LinkedHashMap<String, MutableSet<String>>()
        for ((k, v) in cur) next[k] = v.toMutableSet()
        next.getOrPut(prov) { LinkedHashSet() } += proto
        return encodeWon(next)
    }

    fun encodeWon(won: Map<String, Set<String>>): String =
        won.entries.flatMap { (k, v) -> v.map { "$k|$it" } }.joinToString("\n")

    fun logLine(provider: String, limit: List<String>): String =
        "Psiphon CDN protocols (${PsiphonMethodsPure.providerDisplayName(provider)} pin): ${limit.joinToString(", ")}" +
            " — port-80 HTTP / QUIC only where this provider has connected before (sC3C: all 30 Akamai HTTP/QUIC dials failed)"
}

/** Drop stored pairs whose IP failed THIS verify for its provider. */
object StalePairEvictionPure {

    /** Provider of a stored pair's SNI: the verify's own SNI sets
     *  first, else the CDN name in the SNI; null = unknown (kept). */
    fun providerOfSni(sni: String, snisByProvider: Map<String, Collection<String>>): String? {
        val s = sni.trim().lowercase()
        for ((p, set) in snisByProvider) if (set.any { it.trim().lowercase() == s }) return p
        return when {
            s.contains("akamai") -> PsiphonMethodsPure.CDN_AKAMAI
            s.contains("fastly") -> PsiphonMethodsPure.CDN_FASTLY
            s.contains("b-cdn") -> PsiphonMethodsPure.CDN_BUNNY
            else -> null
        }
    }

    fun key(ip: String, provider: String): String = "${ip.trim()}|${provider.trim().lowercase()}"

    /** [outcomes]: key(ip, provider) -> admitted at least once this
     *  verify. A pair is evicted when its (IP, provider) was tested and
     *  never admitted. Untested IPs (budget ran out, held back) stay. */
    fun evict(
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        outcomes: Map<String, Boolean>,
        snisByProvider: Map<String, Collection<String>>,
    ): List<PsiphonConfigPure.VerifiedSniPair> = pairs.filter { p ->
        val prov = providerOfSni(p.sni, snisByProvider) ?: return@filter true
        outcomes[key(p.ip, prov)] != false
    }

    fun logLine(evicted: List<PsiphonConfigPure.VerifiedSniPair>): String =
        "Psiphon pair verify: ${evicted.size} stored pair(s) dropped — their IP failed this verify for its provider " +
            "(${evicted.take(6).joinToString { "${it.ip} (${it.sni})" }}${if (evicted.size > 6) ", …" else ""}) — " +
            "v1.41 kept such pairs and dialled them (sC3C: 2.20.245.168)"
}

/** CDN edge when the server list has no edge-fronted entry (v1.42). */
object EdgeFallbackPure {

    /** True when the candidates hold fronted entries but none is fronted
     *  by a CDN other than Akamai/Fastly/Bunny (the bundled list: 0 of 17). */
    fun noEdgeFrontedEntries(candidates: List<String>): Boolean =
        candidates.isNotEmpty() && EdgeStrictPure.edgeOnlyEntries(candidates).isEmpty()

    /** The edge dial's entries. With edge-fronted entries present: the
     *  v1.28 strict rule, unchanged. Without any: the fronted entries
     *  whose provider has a key in the map (verified pairs / edge IPs),
     *  or — with an empty map — every fronted entry (the library
     *  resolves each entry's own fronting address on live DNS; the
     *  caller bounds that as the last-resort dial). The main process
     *  and :psiphon call this with the same inputs. */
    fun edgeDialEntries(candidates: List<String>, mapKeys: Set<String>): List<String> {
        if (!noEdgeFrontedEntries(candidates)) return EdgeStrictPure.edgeDialEntries(candidates, mapKeys)
        val keys = mapKeys.map { it.trim().uppercase() }.toSet()
        if (keys.isEmpty()) return candidates
        return candidates.filter { line ->
            val json = PsiphonConfigPure.decodeServerEntry(line) ?: return@filter false
            val id = PsiphonConfigPure.frontingProviderIdOfEntryJson(json)?.trim()?.uppercase()
            (id != null && id in keys) || EdgeStrictPure.frontsAreIpLiterals(line)
        }
    }

    /** The pairs an edge fallback dial uses: the store-gated pairs (on
     *  the user's edge IPs) when they cover any entry, else every
     *  verified pair (the store is empty or covers nothing). */
    fun pairsForFallback(
        gated: List<PsiphonConfigPure.VerifiedSniPair>,
        all: List<PsiphonConfigPure.VerifiedSniPair>,
        candidates: List<String>,
    ): List<PsiphonConfigPure.VerifiedSniPair> =
        if (gated.isNotEmpty() && PsiphonConfigPure.verifiedPreresolvedCidrs(gated, candidates).isNotEmpty()) gated else all

    fun fallbackLogLine(dialled: Int, total: Int, pairs: Int): String =
        "Psiphon edge pick: the server list has NO edge-fronted entry (0 of $total fronted entries use a CDN other than " +
            "Akamai/Fastly/Bunny) — v1.42 edge dials $dialled of them through ${if (pairs > 0) "$pairs verified (IP, SNI) pair(s) / edge IPs" else "live DNS of their own fronting addresses (last resort, bounded)"}"
}

/** The pinned-failure text the user reads (Persian), v1.42. */
object PinnedFailureTextPure {

    /** A single-server failure is server-side: say so plainly, name the
     *  provider, and point to what can work. Other kinds keep the v1.34
     *  text. */
    fun userText(provider: String, kind: String): String {
        val name = PsiphonMethodsPure.providerDisplayName(provider)
        return if (kind == PsiphonRotationPure.FAIL_SINGLE_SERVER)
            "$name در حال حاضر سرور سالمی ندارد — تنها سرورِ $name در فهرست سایفون از سمت CDN خطا می‌دهد (۴۰۴ / بسته شدن اتصال meek). " +
                "این مشکل از سمت سرور است و با اسکن درست نمی‌شود؛ Fastly یا «خودکار» را انتخاب کن. " +
                "فهرست سرورها بعد از هر اتصال موفق در پس‌زمینه به‌روز می‌شود."
        else PsiphonPinLockPure.pinnedFailureUserText(provider)
    }

    /** v1.47 (item 3, English audit): the English twin — the
     *  Persian text is byte-identical. */
    fun userTextEn(provider: String, kind: String): String {
        val name = PsiphonMethodsPure.providerDisplayName(provider)
        return if (kind == PsiphonRotationPure.FAIL_SINGLE_SERVER)
            "$name has no healthy server right now — the only $name server in the Psiphon list errors from the CDN side (404 / meek connection closed). " +
                "This is a server-side problem and a scan will not fix it; pick Fastly or “Auto”. " +
                "The server list refreshes in the background after every successful connection."
        else PsiphonPinLockPure.pinnedFailureUserTextEn(provider)
    }

    /** The single-server text replaces an earlier generic one. */
    fun overridesEarlierText(kind: String): Boolean = kind == PsiphonRotationPure.FAIL_SINGLE_SERVER
}

/** The remote server list is fetched AFTER a verified connection,
 *  through the tunnel's own SOCKS port (v1.42). */
object RemoteListWiringPure {
    /** Refresh only when the list is absent/stale and a tunnel port is known. */
    fun shouldRefresh(listFresh: Boolean, socksPort: Int): Boolean = !listFresh && socksPort in 1..65535

    fun startLine(port: Int): String =
        "Psiphon remote list: refreshing in the background through the tunnel (SOCKS 127.0.0.1:$port) — " +
            "fresh entries are used from the NEXT tap; this session is not touched"
}
