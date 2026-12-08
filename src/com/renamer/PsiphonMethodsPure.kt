package com.renamer

/**
 * v1.14 PSIPHON — connection methods, MahsaNG's 3.
 *
 * v1.21 (user order 2026-12-06 ~13:19): the chain is NO LONGER
 * unconditional. WARP + Psiphon chains ONLY when the method is
 * DIRECT (manual or the auto test's direct attempt). CDN fronting
 * and conduit dial DIRECT — no WARP leg, no upstream proxy
 * (upstreamProxyUrl = "", UpstreamProxyURL omitted from the
 * config). The v1.14 "every run is chained" rule is superseded:
 * history says standalone Psiphon failed on this network where
 * chained worked, so a direct CDN dial that fails on device must
 * fail VISIBLY — never silently re-chain.
 *
 * THE THREE METHODS (user order 2026-12-05 ~18:40; MahsaNG's 3)
 * — plus the v1.15 "auto" META-method (user order 2026-12-05
 * ~20:03: first option in the Psiphon method menu; a quick
 * test between direct and cdn, first verified winner — see
 * [METHOD_AUTO] below. It is not a fourth dial method.
 *  - "direct" (مستقیم): WARP hop 1 + Psiphon hop 2, MahsaNG's
 *    "normal" protocol set (SSH, OSSH, TLS-OSSH, QUIC-OSSH,
 *    SHADOWSOCKS-OSSH) — copied verbatim from MahsaNG
 *    PsiphonVpnService.getPsiphonConfig (see the v1.14 CDN spec;
 *    MahsaNG's own conduit set is copied verbatim there too).
 *  - "cdn" (Cdn fronting): fronted-meek ONLY
 *    (PROTOCOLS_FRONTED), provider auto/akamai/fastly/bunny.
 *    The provider picker + per-provider scanners are NEW design
 *    on top of our existing MLM-derived scanner — MahsaNG has no
 *    provider picker, no scanner, and no Bunny at all (spec §0/§4);
 *    the Akamai/Fastly machinery itself is MLM's, already built.
 *  - "conduit": MahsaNG's "conduit" protocol set (6x
 *    INPROXY-WEBRTC-*).
 *
 * TIMEOUTS: direct 45 s (the old D rung's budget), cdn 240 s
 * (v1.22 CORRECTION — was 60 s; 5RP2 died at 60 s while still
 * iterating candidates, and MahsaNG never times out at all),
 * conduit 90 s (the old P budget).
 * Watchdog = method timeout + 8 s grace (MLM's rule, kept).
 *
 * REGION = FILTER, NOT A WAIT (v1.9-fix, kept): the wanted exit is
 * only a server filter (EgressRegion on the method's config) — the
 * first dial starts at once with its normal budget. [egressForRung]
 * is that rule — the wanted exit, unchanged; "" = auto. (The name
 * stays `egressForRung` so the service's call site is unchanged;
 * a "rung" here is one method attempt, not an old ladder rung.)
 *
 * CHAIN LEG ROTATION (v1.14, PfbW device log): a WARP gateway
 * whose data-plane validation fails is marked bad for this session
 * and the leg moves to the NEXT ranked gateway — never the same
 * failed gateway again ([ChainLegRotation]).
 */
object PsiphonMethodsPure {

    // ---------- the three methods ----------
    const val METHOD_DIRECT = "direct"
    const val METHOD_CDN = "cdn"
    const val METHOD_CONDUIT = "conduit"
    val ALL_METHODS: List<String> = listOf(METHOD_DIRECT, METHOD_CDN, METHOD_CONDUIT)

    /** The picked method, sanitised: anything unknown is "direct". */
    fun sanitizeMethod(method: String): String =
        if (method.trim().lowercase() in ALL_METHODS) method.trim().lowercase() else METHOD_DIRECT

    fun isMethod(method: String): Boolean = method.trim().lowercase() in ALL_METHODS

    // ---------- v1.15: the "auto" Psiphon method (meta-method) ----------
    //
    // User order 2026-12-05 ~20:03 Tehran: the Psiphon method
    // menu's FIRST option must be «اتصال خودکار». It is NOT a
    // fourth dial method — it is a meta-method: a connect with
    // "auto" runs a QUICK test between direct and CDN fronting
    // (first verified winner, short budgets — see
    // PsiphonConnect.connectAutoMethod) and dials the winner.
    // It never reaches the config builder or the service as a
    // method: the auto test resolves it to direct/cdn first,
    // and every other path sanitises it to direct (the safe
    // fallback) via [sanitizeMethod]. The stored pick itself
    // must survive as "auto", so the prefs read/write path uses
    // [sanitizeMethodOrAuto], never sanitizeMethod.
    const val METHOD_AUTO = "auto"
    /** All pickable methods, auto FIRST (the menu order the user ordered). */
    val ALL_METHODS_WITH_AUTO: List<String> =
        listOf(METHOD_AUTO, METHOD_DIRECT, METHOD_CDN, METHOD_CONDUIT)

    fun isAutoMethod(method: String): Boolean = method.trim().lowercase() == METHOD_AUTO

    /** The picked method, sanitised, with "auto" kept: "auto" /
     *  the three concrete methods pass through, anything else
     *  is "direct". */
    fun sanitizeMethodOrAuto(method: String): String {
        val m = method.trim().lowercase()
        return when {
            m == METHOD_AUTO -> METHOD_AUTO
            m in ALL_METHODS -> m
            else -> METHOD_DIRECT
        }
    }

    /** One auto-test attempt's service-wait budget (v1.15):
     *  a real Psiphon tunnel needs ~10–30 s to establish, so
     *  the "quick test" caps each method at 20 s and takes the
     *  FIRST verified winner — a full two-tunnel speed
     *  comparison would cost 40–120 s, which is exactly the
     *  slowness the user reported. Typical cost is one normal
     *  connect (~20–30 s); both methods are tried only when
     *  the first fails. */
    const val AUTO_METHOD_BUDGET_MS = 20_000L

    /** The auto test's attempt order: direct first (the
     *  default/primary path), CDN fronting second. */
    val AUTO_METHOD_ORDER: List<String> = listOf(METHOD_DIRECT, METHOD_CDN)

    // ---------- CDN providers (method "cdn" only) ----------
    const val CDN_AUTO = "auto"
    const val CDN_AKAMAI = "akamai"
    const val CDN_FASTLY = "fastly"
    const val CDN_BUNNY = "bunny"
    /**
     * v1.16 (item 7): "CDN edge IPs" as a fronting path — the
     * merged verified edge list (all providers), pickable in
     * the provider picker alongside auto/akamai/fastly/bunny,
     * so the user can verify every CDN works. Behaves like
     * "auto" in the config build (both provider keys pass —
     * see configCidrs), but the list it feeds is the merged
     * edge-IP store, not a provider-scoped one.
     */
    const val CDN_EDGE = "cdnedge"
    // v1.21 (user order 2026-12-06 ~13:19): CDN_BUNNY is BACK in
    // the picker. v1.19 removed it because a Bunny pick stripped
    // the working preresolved map (configCidrs returned emptyMap
    // for bunny) and its SNI hostnames are unverified guesses.
    // The map-strip is fixed in v1.21 (configCidrs no longer
    // empties the map for bunny — it keeps the Akamai/Fastly
    // entries; Bunny has no provider ID in tunnel-core 2.0.39,
    // so its edges fall back to live DNS). A Bunny pick is now
    // stored for real and ENFORCED at the dial (PsiphonConfigPure
    // .filterEntriesForDial): the bundled server list carries
    // ZERO Bunny-fronted entries (verified against the asset:
    // 11 fronted entries, 10 Akamai + 1 Fastly), so a Bunny pick
    // fails VISIBLY with that exact reason instead of silently
    // falling back to auto or to Akamai/Fastly. The remote list
    // could not be read to check for Bunny entries there (see
    // the v1.21 build record) — if it ever gains Bunny-fronted
    // entries, the filter matches them by frontingProviderID.
    val ALL_CDN_PROVIDERS: List<String> = listOf(CDN_AUTO, CDN_AKAMAI, CDN_FASTLY, CDN_BUNNY, CDN_EDGE)

    /** The picked CDN provider, sanitised: anything unknown is "auto". */
    fun sanitizeCdnProvider(provider: String): String =
        if (provider.trim().lowercase() in ALL_CDN_PROVIDERS) provider.trim().lowercase() else CDN_AUTO

    fun isCdnProvider(provider: String): Boolean = provider.trim().lowercase() in ALL_CDN_PROVIDERS

    /** v1.21 — the provider's display name (log + user-facing
     *  failure text + method box). "edge" is the display name
     *  for the cdnedge pick; "auto" has no provider to name. */
    fun providerDisplayName(provider: String): String = when (sanitizeCdnProvider(provider)) {
        CDN_AKAMAI -> "Akamai"
        CDN_FASTLY -> "Fastly"
        CDN_BUNNY -> "Bunny"
        CDN_EDGE -> "edge"
        else -> "auto"
    }

    // ---------- method timeouts (seconds) ----------
    // v1.22 CORRECTION: cdn 60 s → 240 s. Evidence: MahsaNG
    // never times out (EstablishTunnelTimeoutSeconds=0) and
    // our 60 s dial died in 5RP2 while STILL ITERATING
    // candidates. 240 s = 12 per-entry slices of 20 s, which
    // covers the whole 11-candidate auto list (11×20 s +
    // 10×1.2 s restart pauses = 232 s < 240 s) and every
    // provider pick's list (10 Akamai max). The main-process
    // cap (CONNECT_TIMEOUT_MS, 260 s) exceeds the 248 s
    // watchdog; the run stays cancellable (the wait loop
    // checks SimpleConnect.cancelled every poll and stops
    // the service) and fails visibly at the cap.
    val METHOD_TIMEOUT_SECONDS: Map<String, Int> = mapOf(
        METHOD_DIRECT to 45, METHOD_CDN to 240, METHOD_CONDUIT to 90,
    )

    /**
     * v1.22 — one CDN direct-dial attempt's slice, in seconds.
     * Evidence (5RP2 device log, v1.21): the only winning
     * entry (Fastly, FRONTED-MEEK-OSSH) connected in ~4 s,
     * and a failing entry's protocols fail within ~20 s —
     * 20 s is 5× the observed win. The cdn method timeout
     * is 240 s (v1.22 CORRECTION — was 60 s, which killed
     * the dial while it was still iterating), so a run tries
     * up to 12 entries × 20 s inside it; the main-process
     * 260 s connect timeout is the outer cap.
     */
    const val CDN_DIRECT_PER_ENTRY_SECONDS = 20

    /** Watchdog grace added to every method timeout (MLM + Asha). */
    const val WATCHDOG_GRACE_SECONDS = 8

    fun methodTimeoutSeconds(method: String): Int =
        METHOD_TIMEOUT_SECONDS[sanitizeMethod(method)] ?: 45

    fun watchdogSeconds(method: String): Int =
        methodTimeoutSeconds(method) + WATCHDOG_GRACE_SECONDS

    fun methodLabel(method: String): String = when (sanitizeMethod(method)) {
        METHOD_DIRECT -> "direct (WARP hop 1 + Psiphon hop 2)"
        METHOD_CDN -> "CDN fronting (fronted-meek only)"
        METHOD_CONDUIT -> "conduit (in-proxy WebRTC)"
        else -> "direct"
    }

    /**
     * The wanted exit, unchanged, for the method's config; "" =
     * auto. A 2-letter code passes through uppercased; anything
     * else ("" / "auto" / "normal" / garbage) is auto.
     */
    fun egressForRung(wantedExit: String): String =
        wantedExit.trim().uppercase().takeIf { it.length == 2 && it.all { c -> c.isLetter() } } ?: ""

    /**
     * The connect-timeout line (v1.9-fix): a bare "timed out
     * after 60s" is unactionable — the line must carry the last
     * known state the service reported, so the next device log
     * says WHERE it died. [lastStep] is the service's latest
     * progress step ("" when the service never reported start —
     * the :psiphon process may have died at launch).
     */
    fun timeoutLine(budgetSeconds: Long, lastStep: String): String {
        val step = lastStep.ifBlank {
            "no progress reported — the :psiphon service never sent its start heartbeat " +
                "(process may have died at launch; check the manifest BIND_VPN_SERVICE declaration)"
        }
        return "Psiphon: connect timed out after ${budgetSeconds}s — last known state: $step"
    }

    // ---------- option keys per method (the settings page) ----------
    //
    // The settings page shows, for the picked method, exactly
    // [optionsForMethod] — every surviving option key lives in
    // exactly ONE method's list (partition: disjoint, and the
    // union is ALL_OPTION_KEYS — pinned in TestV114Model). The
    // method pin itself (psiphon_method_v14) is the SELECTOR, not
    // a row under a method, so it is not in any list. Common
    // transport options (ports, LAN, DNS, server lists, optimized
    // mode, split-tunnel, benchmark) live in the "direct" list:
    // direct is the default method and the primary connection path,
    // and the exit picker lives on the HOME page (home_exit), not
    // in settings — so no option is hidden that its method needs.
    // Symbolic keys (OPT_*) are settings rows backed by constants,
    // not prefs (DNS list, remote/bundled lists, affinity grace,
    // benchmark); pref-backed rows use their PREF_* key.
    //
    // Deleted with the old system (no row, no key, no dead option):
    // the old method pin (AUTO/A/E/D/C/P/X), the chain toggle
    // (always chained now), the protocol spinner (the method IS the
    // protocol choice), the proxy server X, the aggressive toggle
    // (dead field in core 2.0.39 — v1.13), the remembered winning
    // rung (no ladder any more). sw_psiphon_after / sidecar /
    // DisableLocalHTTPProxy were never copied and stay unmapped.

    /** Option keys shown in settings for the "direct" method.
     *  v1.19 (slice 3): PREF_EGRESS_REGION is REMOVED — the
     *  Settings egress row was a second writer of the exit
     *  (the cNBB DK came from it while home_exit said auto).
     *  home_exit is now the only exit writer. */
    val OPTIONS_DIRECT: List<String> = listOf(
        PsiphonOptionsPure.PREF_LOCAL_PORT,
        PsiphonOptionsPure.PREF_HTTP_PORT,
        PsiphonOptionsPure.PREF_LAN_SHARING,
        PsiphonOptionsPure.PREF_OPTIMIZED_MODE,
        PsiphonOptionsPure.PREF_SPLIT_TUNNEL_IR,
        PsiphonOptionsPure.OPT_DNS_SERVERS,
        PsiphonOptionsPure.OPT_REMOTE_SERVER_LIST,
        PsiphonOptionsPure.OPT_BUNDLED_SERVER_LIST,
    )

    /** Option keys shown in settings for the "cdn" method.
     *  v1.16 (item 10): PREF_CLEAN_IP_PROVIDERS is gone — the
     *  «ارائه‌دهنده‌های آی‌پی تمیز» row was removed entirely
     *  at user order, so the partition is 11/11/1 (23 keys). */
    val OPTIONS_CDN: List<String> = listOf(
        PsiphonOptionsPure.PREF_CDN_PROVIDER,
        PsiphonOptionsPure.PREF_CDN_EDGE_IPS,
        PsiphonOptionsPure.PREF_CDN_EDGE_AKAMAI,
        PsiphonOptionsPure.PREF_CDN_EDGE_FASTLY,
        PsiphonOptionsPure.PREF_CDN_EDGE_BUNNY,
        PsiphonOptionsPure.PREF_AKAMAI_SNI,
        PsiphonOptionsPure.PREF_FASTLY_SNI,
        PsiphonOptionsPure.PREF_BUNNY_SNI,
        PsiphonOptionsPure.PREF_MEEK_SNI,
        PsiphonOptionsPure.PREF_CLEAN_IPS,
        PsiphonOptionsPure.PREF_CLEAN_IP_MAX,
        // v1.39 A6/A13: the CDN protocol toggles + the TLS
        // profile pick — MahsaNG options, ported via
        // CdnProtocolPure and SniPinPure.
        PsiphonOptionsPure.PREF_CDN_PROTOCOLS,
        PsiphonOptionsPure.PREF_TLS_PROFILE,
    )

    /** Option keys shown in settings for the "conduit" method.
     *  v1.19 (audit BUG-44): the pairing-link row is DELETED (the
     *  stored value is kept; nothing read it). The list is empty. */
    val OPTIONS_CONDUIT: List<String> = emptyList()

    /** Every option key, exactly once across the three lists. */
    val ALL_OPTION_KEYS: List<String> = OPTIONS_DIRECT + OPTIONS_CDN + OPTIONS_CONDUIT

    /** The option keys shown in settings for [method]. v1.15:
     *  "auto" is a meta-method, so its display is the union of
     *  the direct + cdn groups (an auto connect may dial
     *  either). The PARTITION pin (every key in exactly one of
     *  the three concrete lists) is untouched — auto's display
     *  is not a fourth partition list. */
    fun optionsForMethod(method: String): List<String> = when {
        isAutoMethod(method) -> OPTIONS_DIRECT + OPTIONS_CDN
        sanitizeMethod(method) == METHOD_CDN -> OPTIONS_CDN
        sanitizeMethod(method) == METHOD_CONDUIT -> OPTIONS_CONDUIT
        else -> OPTIONS_DIRECT
    }

    /**
     * v1.12 (CxkM): fail fast on a dead network. The library
     * reports each dead dial through onDiagnosticMessage
     * ("failed to connect to <id>: ... dial tcp ...: connect:
     * network is unreachable / no route to host / connection
     * refused / i/o timeout", "dialQUIC ... network is
     * unreachable"). [isNetworkDialFailure] classifies one such
     * line: a routing-level dial error (the network itself says
     * the destination cannot be reached), NOT a handshake or
     * broker failure ("context canceled", "EOF", "SCTP closed")
     * — those are per-candidate deaths, not proof the network
     * is dead. [RungFailureCounter] counts network-dial failures
     * in one method attempt (cumulative — inproxy broker deaths
     * interleave with them in CxkM, so a streak would never
     * form); [FAIL_FAST_NETWORK_FAILURES] of them means the
     * region's direct path is dead and the attempt escalates at
     * once instead of grinding to its watchdog (CxkM: 112
     * candidates, ~40 s, user cancelled).
     */
    const val FAIL_FAST_NETWORK_FAILURES = 12

    fun isNetworkDialFailure(message: String): Boolean {
        if (!message.contains("failed to connect to")) return false
        return message.contains("network is unreachable") ||
            message.contains("no route to host") ||
            message.contains("connection refused") ||
            message.contains("i/o timeout")
    }

    /** Network-dial failures in one method attempt (v1.12 fail-fast). */
    class RungFailureCounter {
        var networkFailures: Int = 0
            private set
        /** Note one diagnostic line. True when the attempt must fail fast now. */
        fun note(message: String): Boolean {
            if (isNetworkDialFailure(message)) {
                networkFailures++
                return networkFailures >= FAIL_FAST_NETWORK_FAILURES
            }
            return false
        }

        fun reset() {
            networkFailures = 0
        }
    }

    /**
     * v1.14 (PfbW device log, 2026-12-05): the chain leg's
     * gateway rotation. Attempt 4 retried gateway
     * 162.159.199.238 twice — connect-ip 200 but data-plane
     * validation timed out ("edge accepts control but drops
     * traffic"), H3 also failed — and the chain aborted without
     * trying another gateway. The rule: a gateway whose
     * data-plane validation fails is marked BAD for this session
     * and the leg moves to the NEXT ranked gateway — never the
     * same failed gateway again. This class is the session-scoped
     * state for that rule: the first gateway is free, each
     * further gateway consumes one of [maxExtraGateways]
     * rotations (WarpFree.MAX_WARP_REPLACEMENTS, 3 — the same
     * budget the plain-WARP path's replacement loop uses).
     * The caller sources candidates (WarpFree.nextRankedGateway)
     * and passes the tried set; this class decides what may be
     * offered next and when the budget is out.
     */
    class ChainLegRotation(private val maxExtraGateways: Int = DEFAULT_MAX_EXTRA_GATEWAYS) {
        companion object {
            /** Extra gateways a leg may rotate to after the first (PfbW: 3). */
            const val DEFAULT_MAX_EXTRA_GATEWAYS = 3
        }

        private val bad = LinkedHashSet<String>()
        private val tried = LinkedHashSet<String>()

        /** Gateways that failed data-plane validation this session. */
        val badGateways: Set<String> get() = bad.toSet()
        /** Every gateway this session has attempted. */
        val triedGateways: Set<String> get() = tried.toSet()

        fun markTried(gatewayIp: String) {
            val g = gatewayIp.trim()
            if (g.isNotEmpty()) tried += g
        }

        /** Mark a gateway bad: it failed data-plane validation. */
        fun markFailed(gatewayIp: String) {
            val g = gatewayIp.trim()
            if (g.isEmpty()) return
            bad += g
            tried += g
        }

        fun isBad(gatewayIp: String): Boolean = gatewayIp.trim() in bad
        fun isTried(gatewayIp: String): Boolean = gatewayIp.trim() in tried

        /** Extra gateways used so far (the first gateway is free). */
        fun rotationsUsed(): Int = (tried.size - 1).coerceAtLeast(0)

        fun rotationsLeft(): Int = (maxExtraGateways - rotationsUsed()).coerceAtLeast(0)

        fun mayRotate(): Boolean = rotationsLeft() > 0

        /**
         * The next gateway from a ranked list: the first entry
         * that is neither tried nor bad, and only while a
         * rotation is left. Null when the list is exhausted or
         * the budget is out — the leg then fails honestly
         * instead of retrying a dead gateway.
         */
        fun nextFromRanked(ranked: List<String>): String? {
            if (!mayRotate()) return null
            return ranked.map { it.trim() }
                .firstOrNull { it.isNotEmpty() && it !in tried && it !in bad }
        }
    }
}
