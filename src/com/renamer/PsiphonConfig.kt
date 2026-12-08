package com.renamer

import android.content.Context
import java.io.File

/**
 * v1.9 PSIPHON — Android side of the config: reads the bundled server
 * list from assets, the remote list from filesDir, and assembles the
 * config JSON from the user's options via [PsiphonConfigPure].
 *
 * SERVER LIST (MLM): bundled `assets/server_entries.txt` (493 entries)
 * is loaded at start and passed to startTunneling; the remote S3 list
 * (with mirrors + signature keys) refreshes it after the first connect.
 * The asset itself lands with the library step (pending) — until then
 * [bundledEntries] is empty and [PsiphonConnect] refuses to start.
 *
 * TUN BRIDGE (verified): the existing [Tun2proxyClient] bridges TUN ->
 * 127.0.0.1:<port> (proven for the 10808 SOCKS). Psiphon reuses the
 * SAME bridge with port 10808 — no badvpn tun2socks, no extra .so.
 * See psiphon-pending/PsiphonVpnService.kt for the full start sequence.
 */
object PsiphonConfig {

    /** Bundled entries from assets (empty until the asset lands). */
    fun bundledEntries(ctx: Context): List<String> {
        return try {
            ctx.assets.open(PsiphonConfigPure.BUNDLED_SERVER_LIST_ASSET)
                .bufferedReader().useLines { it.filter { l -> l.isNotBlank() }.toList() }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Region counts computed from the bundled asset itself (never hard-coded). */
    fun bundledRegionCounts(ctx: Context): Map<String, Int> =
        PsiphonConfigPure.bundledRegionCounts(bundledEntries(ctx))

    /** The remote-list file MLM downloads to (<filesDir>/psiphon_remote_server_list). */
    /** v1.42: the fronted-meek protocols each pinned CDN provider has
     *  connected with (written by :psiphon on a verified cdn session,
     *  read by both config builders — CdnPinProtocolsPure). */
    const val CDN_WON_PROTOCOLS_FILE = "psiphon_cdn_won_protocols.txt"

    fun cdnWonProtocols(ctx: Context): Map<String, Set<String>> = try {
        val f = File(ctx.filesDir, CDN_WON_PROTOCOLS_FILE)
        if (f.exists()) CdnPinProtocolsPure.parseWon(f.readText()) else emptyMap()
    } catch (_: Exception) { emptyMap() }

    fun recordCdnWin(ctx: Context, provider: String, protocol: String) {
        try {
            val f = File(ctx.filesDir, CDN_WON_PROTOCOLS_FILE)
            val raw = if (f.exists()) f.readText() else ""
            f.writeText(CdnPinProtocolsPure.recordWon(raw, provider, protocol))
        } catch (_: Exception) {}
    }

    fun remoteListFile(ctx: Context): File =
        File(ctx.filesDir, PsiphonConfigPure.REMOTE_SERVER_LIST_FILE)

    fun hasRemoteList(ctx: Context): Boolean = try {
        val f = remoteListFile(ctx)
        f.exists() && f.length() > 0
    } catch (_: Exception) { false }

    /** Server entries to hand to startTunneling: remote list when present, else bundled. */
    /** v1.19 (S-13): the server-entry load is cached in memory
     *  (the asset is read + decoded once per process, not on
     *  every connect). The cache is invalidated when the remote
     *  list file's size changes (a refresh) — the bundled list
     *  never changes at runtime. */    @Volatile private var cachedEntries: List<String>? = null
    @Volatile private var cachedEntriesKey: String = ""

    fun serverEntries(ctx: Context): List<String> {
        val key = try {
            val f = remoteListFile(ctx)
            if (f.exists()) "remote:${f.length()}" else "bundled"
        } catch (_: Exception) { "bundled" }
        val cached = cachedEntries
        if (cached != null && cached.isNotEmpty() && cachedEntriesKey == key) return cached
        val loaded: List<String> = if (hasRemoteList(ctx)) {
            try {
                val lines = remoteListFile(ctx).readLines().filter { it.isNotBlank() }
                if (lines.isNotEmpty()) lines else bundledEntries(ctx)
            } catch (_: Exception) {
                bundledEntries(ctx)
            }
        } else {
            bundledEntries(ctx)
        }
        cachedEntries = loaded
        cachedEntriesKey = key
        return loaded
    }

    /** v1.21 — the entries the library may dial for THIS run
     *  (the provider-enforcement choke point, pure filter in
     *  PsiphonConfigPure.filterEntriesForDial). Every dial path
     *  (connect, service run, exit switch) reads its entries
     *  through here, never through [serverEntries] directly, so
     *  a specific provider pick can never dial another
     *  provider's candidates. Non-cdn methods and auto/edge
     *  pass the list through untouched. */
    fun serverEntriesForDial(ctx: Context, method: String, provider: String): List<String> =
        PsiphonConfigPure.filterEntriesForDial(serverEntries(ctx), method, provider)

    /**
     * Data root directory for the Psiphon config = filesDir/psiphon_data
     * (MahsaNG's exact path, mkdirs'd here). v1.13: the old
     * `DataDirectory` value (bare filesDir) was written into a config
     * field that does not exist in tunnel-core 2.0.39, so the library
     * silently ignored it and put its datastore under the :psiphon
     * process working directory instead — an undocumented location
     * where move-to-front / remote-list state could not be relied on
     * to persist. The live field is DataRootDirectory.
     *
     * v1.24 (Bug 1, NQ67) — the (method, provider) overload: a
     * specific-provider CDN dial gets its OWN datastore
     * (filesDir/psiphon_data_cdn_<provider>), so the library's
     * iterator — which loads the ENTIRE datastore bucket, no
     * provider filter — can only ever hand it that provider's
     * entries. Auto / edge / direct / conduit share
     * filesDir/psiphon_data (a mixed set is correct there).
     * The suffix is [PsiphonConfigPure.isolatedDataRootSuffix]
     * (pure — the JVM suite pins main-vs-service agreement).
     * This function only mkdirs — it NEVER wipes (the service
     * calls it read-only; only the main process wipes, via
     * [prepareIsolatedDataRoot], BEFORE startService).
     */
    fun dataRootDirectory(ctx: Context): String {
        val dir = File(ctx.filesDir, "psiphon_data")
        try { if (!dir.exists()) dir.mkdirs() } catch (_: Exception) {}
        return dir.absolutePath
    }

    /** v1.24 (Bug 1) — the per-dial data root: the isolated dir
     *  for a specific-provider CDN dial, else the shared dir. */
    fun dataRootDirectory(ctx: Context, method: String, provider: String): String {
        val suffix = PsiphonConfigPure.isolatedDataRootSuffix(method, provider)
        val dir = if (suffix != null) File(ctx.filesDir, "psiphon_data_$suffix")
            else File(ctx.filesDir, "psiphon_data")
        try { if (!dir.exists()) dir.mkdirs() } catch (_: Exception) {}
        return dir.absolutePath
    }

    /**
     * v1.24 (Bug 1) — MAIN PROCESS ONLY: prepare the dial's
     * datastore right before startService. An isolated dir is
     * wiped FRESH on every dial (its contents are deleted,
     * then it is mkdirs'd) — the passed entries ARE that
     * provider's full filtered set, so nothing is lost, and
     * no stale winner from an earlier dial can ever be
     * re-dialled (NQ67 attempt 5: the datastore had grown
     * 11→12→13→14 entries across the session and its Akamai
     * winner beat the Bunny pick even moved-to-front).
     * The shared dir is never wiped. Returns a loud
     * description for the connect log ("isolated
     * psiphon_data_cdn_bunny (fresh)" vs "shared
     * psiphon_data"). The SERVICE must NEVER call this —
     * its rebuild happens after start, and wiping then
     * would destroy the live datastore (the service derives
     * the same dir read-only through [dataRootDirectory]).
     */
    fun prepareIsolatedDataRoot(ctx: Context, method: String, provider: String): String {
        val suffix = PsiphonConfigPure.isolatedDataRootSuffix(method, provider)
        if (suffix == null) {
            dataRootDirectory(ctx)
            return "shared psiphon_data"
        }
        val dir = File(ctx.filesDir, "psiphon_data_$suffix")
        try {
            if (dir.exists()) dir.deleteRecursively()
            dir.mkdirs()
        } catch (_: Exception) {}
        return "isolated psiphon_data_$suffix (fresh)"
    }

    /**
     * The full config JSON for a run. v1.21: ONLY the direct
     * method chains — [upstreamProxyUrl] is the WARP leg
     * ("socks5://127.0.0.1:<port>") for direct and BLANK for
     * cdn / conduit (direct dial, no leg; the UpstreamProxyURL
     * key is omitted when blank). A blank upstream for direct,
     * or a chained upstream for cdn/conduit, is refused LOUDLY
     * (a mixed-up caller must never silently dial the wrong
     * path). The method comes from the stored v1.14 pin
     * (PsiphonOptions.psiphonMethod); the protocol limits are
     * that method's MahsaNG set (resolveLimitsForMethod). The
     * egress region is "" (auto) unless the user picked one.
     */
    /**
     * v1.15: [methodOverride] forces this run's method (the
     * "auto" Psiphon-method test dials direct, then cdn, without
     * touching the user's stored pick). Null = the stored pin.
     * An "auto" override is sanitised to direct — the auto test
     * resolves to a concrete method before it gets here.
     */
    fun buildConfigJson(ctx: Context, upstreamProxyUrl: String, methodOverride: String? = null, targetServerEntry: String = "", noSniPin: Boolean = false, verifiedPairs: List<PsiphonConfigPure.VerifiedSniPair> = emptyList(), dialEntries: List<String> = emptyList(), providerOverride: String? = null, egressOverride: String? = null): String {
        val opts = ctx
        val method = methodOverride?.let { PsiphonMethodsPure.sanitizeMethod(it) }
            ?: PsiphonOptions.psiphonMethod(opts)
        require(upstreamProxyUrl.isBlank() || PsiphonConfigPure.isChainedUpstream(upstreamProxyUrl)) {
            "Psiphon config upstream must be blank (direct dial) or the WARP leg (socks5://127.0.0.1:<port>), got '$upstreamProxyUrl'"
        }
        require(if (method == PsiphonMethodsPure.METHOD_DIRECT) PsiphonConfigPure.isChainedUpstream(upstreamProxyUrl) else upstreamProxyUrl.isBlank()) {
            "Psiphon config method=$method needs ${if (method == PsiphonMethodsPure.METHOD_DIRECT) "the WARP-leg upstream" else "a blank upstream (direct dial)"} — v1.21: only direct chains"
        }
        val limits = PsiphonOptionsPure.resolveLimitsForMethod(method)
        // v1.17 item 6(b): tactics per method — direct+cdn disable
        // tactics (cdn seeds the FRONTED initial limit, 30
        // candidates); conduit keeps tactics ON.
        val tactics = PsiphonConfigPure.tacticsForMethod(method)
        // v1.40 (#2b): the SNI pin — CORRECTS the v1.13 claim
        // above (the meek SNI "not passed to the config any
        // more" because MeekTransformedHostName /
        // MeekSNIServerName are not config keys). Those FIELD
        // names are indeed not config keys — but the stock
        // library HAS a mechanism: the hostname-transform
        // keys (TransformHostNameProbability +
        // CustomHostNameProbability + CustomHostNameRegexes,
        // config.go:982-983, 1074-1076), which make the
        // library generate the wire TLS SNI from the regex.
        // With probability 1.0 + an exact-hostname regex the
        // dial sends the user's SNI (SniTransformPure). The
        // pin is computed for a cdn dial of ONE named
        // provider only (auto / edge / direct never pin —
        // one SNI must not leak onto another provider's
        // entries) and gated on the dial entries actually
        // being dialled. The SNI settings still drive the
        // scanner's TLS verification too (PsiphonAutoScanner
        // reads them from prefs directly).
        // v1.28 (item 14): the DIAL's exit wins over the stored pref —
        // ROOT CAUSE of log biRp 01:52:29–01:53:25: FI had no server,
        // PsiphonConnect fell back to auto (exitForDial = ""), but this
        // builder re-read the stored "FI" and the config still said
        // EgressRegion=FI ("EgressRegion=FI (wanted auto)") —
        // CandidateServers count 0 for 53 s, then failure.
        val egress = egressOverride?.let { PsiphonMethodsPure.egressForRung(it) }
            ?: PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(opts)) ?: ""
        // Clean IPs + CDN edge IPs ride as preresolved CIDRs
        // — v1.11 CORRECTED shape (MLM PsiphonCleanIps.configCidrs):
        // keyed by the CDN's PROVIDER ID (Akamai BACEC04E64813F2B /
        // Fastly 089D05B86ACE8D3B), values single-host CIDRs (/32, /128),
        // probability 1.0. v1.9's literal "akamai" key + bare IPs could
        // never match a dial — the library silently fell back to live
        // DNS, which is what the 3bFt log shows dying at resolve.
        // v1.13: only IPs in a KNOWN provider range enter the map
        // (see configCidrs) — a Cloudflare/unknown IP filed under
        // Akamai poisoned fronted-meek dials (TLS EOF), which is the
        // MahsaNG differential's breaking difference.
        // v1.14: the edge IPs are the picked CDN provider's list
        // when the method is "cdn" (provider-scoped), else the
        // shared merged list — see PsiphonOptions.cdnEdgeIpsFor.
        val clean = PsiphonOptions.cleanIps(opts).split(',', '\n')
            .map { it.trim() }.filter { PsiphonOptionsPure.isValidIpOrCidr(it) }
        // v1.27 (item 6): [providerOverride] = the auto ladder's
        // current tier (Akamai / Fastly / Bunny / edge / all
        // fronted) — the stored «خودکار» pick is never rewritten.
        val cdnProvider = if (method == PsiphonMethodsPure.METHOD_CDN) {
            providerOverride?.let { PsiphonMethodsPure.sanitizeCdnProvider(it) } ?: PsiphonOptions.cdnProvider(opts)
        } else {
            PsiphonMethodsPure.CDN_AUTO
        }
        val cdn = PsiphonOptions.cdnEdgeIpsFor(opts, cdnProvider)
            .filter { PsiphonOptionsPure.isValidIpOrCidr(it) }
        val cidrs = PsiphonAutoScannerPure.configCidrs(clean, cdn, cdnProvider)
        // v1.23 CORRECTION — the preresolved map is BACK for
        // the CDN dial (Q7Hf: the v1.22 no-map dial hung on
        // poisoned DNS — the library resolved the meek host
        // itself and never got an answer), but ONLY
        // per-hostname-verified: an IP is filed under a
        // provider ONLY if the scanner TLS-verified that exact
        // IP WITH THE EXACT SNI the dial will use
        // ([PsiphonConfigPure.verifiedPreresolvedCidrs] — the
        // pairs come from [PsiphonAutoScanner.verifyDialPairs]
        // at connect time and from the settings scans). The
        // v1.13 rule (a wrong IP under a provider ID poisons
        // fronted-meek dials) is what the pair gate enforces:
        // a merely range-proven IP is never filed. With no
        // pairs the map is EMPTY and the dial resolves the
        // meek host itself (the v1.22 fallback — logged
        // loudly by the caller, never silent). Direct /
        // conduit keep the range map (unchanged behaviour).
        // v1.42 (sC3C): the Akamai dial pins ONE verified SNI
        // (AkamaiSniPure) — v1.41 had no Akamai SNI stored, so the
        // library sent a random SNI on ~half the dials and the map
        // mixed IPs verified with other names. Only the pairs
        // verified WITH the pin feed the map (the shadowed
        // verifiedPairs below); every other provider is unchanged.
        // v1.44: the pin is USED only with >= 2 IPs behind it —
        // a 1-IP pin is lifted and ALL verified Akamai pairs
        // feed the map (the dial spreads instead of collapsing
        // onto the one edge the verify just dropped).
        val akamaiPlan = if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_CDN)
            AkamaiSniPure.plan(cdnProvider, PsiphonOptions.akamaiSni(opts), verifiedPairs, dialEntries)
        else AkamaiSniPure.Plan(null, verifiedPairs, 0)
        @Suppress("NAME_SHADOWING") val verifiedPairs = akamaiPlan.pairs
        // v1.44: an Akamai dial ALWAYS files through
        // preresolvedWithPin — with no pin (a lifted 1-IP pin)
        // it files EVERY verified Akamai pair under the
        // provider ID; the stock map files nothing for the
        // well-known SNIs (a248.e.akamai.net fails the
        // entries' regex), so falling back to it would
        // empty the map. Other providers unchanged.
        val preresolved = if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_CDN &&
            PsiphonMethodsPure.sanitizeCdnProvider(cdnProvider) == PsiphonMethodsPure.CDN_AKAMAI)
            AkamaiSniPure.preresolvedWithPin(verifiedPairs, dialEntries, akamaiPlan.pin, PsiphonOptions.akamaiSni(opts))
        else preresolvedForDial(method, cdnProvider, cidrs, verifiedPairs, dialEntries)
        // v1.43 (S11): a dial whose map holds ONE verified IP (e.g. the
        // Akamai pin on a single edge) uses a smaller worker pool — 12
        // workers on one edge is self-inflicted throttling.
        val poolSize = WorkerPoolPure.forDial(
            if (PsiphonOptions.optimizedMode(opts)) PsiphonConfigPure.OPTIMIZED_WORKER_POOL_SIZE else PsiphonConfigPure.CONNECTION_WORKER_POOL_SIZE,
            PsiphonMethodsPure.sanitizeMethod(method), verifiedPairs.map { it.ip.trim() }.distinct().size)
        // v1.24 (Bug 1): the isolated datastore + the fetch
        // switches are a pure function of (method, provider)
        // — the service derives the SAME dir and the SAME
        // flags from the same inputs (see
        // buildConfigJsonForRung), so the Intent config and
        // the service's backstop rebuild can never disagree.
        val isolated = PsiphonConfigPure.isolatedDataRootSuffix(method, cdnProvider) != null
        // v1.40 (#2b): the SNI pin for this dial — the user's
        // SNI for the picked provider, gated on the dial
        // entries (SniTransformPure.pinForDial). Null = no pin
        // (auto / edge / direct, or no user SNI set) and the
        // transform keys are omitted. The pin line is logged
        // by the caller (PsiphonConnect) at dial time; the
        // library's own ConnectingServer lines then show
        // meekSNIServerName=<sni>.
        // v1.45 (Fix 2B, MahsaNG-mode): noSniPin suppresses EVERY
        // SNI pin (the Akamai plan pin AND the user-SNI pin) — the
        // stock-library shape, the library's own front selection.
        val sniPin = if (noSniPin) null else akamaiPlan.pin ?: if (method == PsiphonMethodsPure.METHOD_CDN) {
            SniTransformPure.pinForDial(
                PsiphonOptions.userSniForProvider(opts, cdnProvider),
                cdnProvider,
                dialEntries,
            )
        } else null
        return withPreresolvedProbability(PsiphonConfigPure.buildConfigJson(
            dataRootDirectory = dataRootDirectory(ctx, method, cdnProvider),
            localSocksPort = PsiphonOptions.localPort(opts),
            egressRegion = egress,
            upstreamProxyUrl = upstreamProxyUrl,
            // v1.26 (CDN-edge bug): the edge pick is fronted-meek
            // ONLY (an OSSH/QUIC dial of a fronted entry never
            // touches an edge IP). Tactics are disabled for cdn,
            // so nothing overrides this limit. Other picks unchanged.
            // v1.27 (item 5): EVERY cdn pick is fronted-meek only
            // (v1.26 limited the edge pick alone; auto dialled
            // OSSH/SSH/QUIC on the fronted entries' direct IPs).
            // v1.39 (A #6): the limit is the user's ENABLED subset
            // (all three by default — the old value).
            // v1.42: a PINNED provider (Akamai / Bunny) dials TLS 443
            // only, plus the protocols it has WON with (Fastly: the
            // port-80 HTTP win, sC3C) — CdnPinProtocolsPure. A user
            // who unticked a protocol keeps exactly their set.
            limitProtocols = CdnPinProtocolsPure.forDial(cdnProvider, PsiphonConfigPure.cdnLimitProtocols(method, PsiphonOptions.cdnProtocols(opts)) ?: limits.limitProtocols, cdnWonProtocols(ctx)),
            // v1.39 (B6): EVERY method carries
            // EstablishTunnelTimeoutSeconds=0 (MahsaNG — never
            // times out internally; our bounds are the per-entry
            // slices + the method timeout + CONNECT_TIMEOUT_MS).
            establishTimeoutSeconds = PsiphonConfigPure.establishTimeoutSecondsForMethod(
                method, PsiphonConfigPure.ESTABLISH_TUNNEL_TIMEOUT_SECONDS),
            lanSharing = PsiphonOptions.lanSharing(opts),
            localHttpProxyPort = PsiphonOptions.httpPort(opts),
            inproxyAllowClient = limits.inproxyAllowClient,
            preresolvedCidrs = preresolved,
            disableTactics = tactics.disableTactics,
            initialLimitProtocols = tactics.initialLimitProtocols.takeIf { it.isNotEmpty() },
            initialLimitCandidateCount = tactics.initialLimitCandidateCount,
            // v1.23: NO TargetServerEntry is passed any more —
            // the v1.22 sequential single-entry loop is DELETED
            // (it capped peak concurrent establish tunnels at 1
            // and a stale redelivery ran the old run's entry).
            // The parallel dial hands the whole filtered
            // candidate list to the library in one
            // startTunneling (the v1.21 shape, peak 12).
            targetServerEntry = targetServerEntry,
            // v1.24 (Bug 1): an isolated datastore must stay
            // same-provider — the RSL + DSL fetchers are OFF
            // (they would leak all-provider entries into the
            // iterator on round 2+). The shared config sets
            // neither flag (byte-identical to v1.23).
            disableRemoteServerListFetcher = isolated,
            disableDslFetcher = isolated,
            // v1.39 (G/B9): DisableReplay for the cdn dial — the
            // 0-byte demotion must bite: BA26 re-dialled the
            // demoted IP seconds later because the library's
            // iterator held it as a replay candidate.
            // v1.39 (A #13): LimitTLSProfiles — auto omits the
            // field (the library picks a profile at random);
            // a named profile emits a 1-element limit.
            disableReplay = method == PsiphonMethodsPure.METHOD_CDN,
            limitTlsProfiles = SniPinPure.limitTlsProfiles(PsiphonOptions.tlsProfile(opts)),
            // v1.40 (#2b): the SNI pin (see above) — null
            // omits the transform keys entirely.
            sniPin = sniPin,
            // v1.27 (items 2–4): tight per-candidate timeouts.
            dialSpeed = PsiphonConfigPure.dialSpeedForMethod(method),
        ).let { json ->
            // v1.17 item 8(a): pool size via the pure function —
            // the JVM suite proves optimized=true yields 16.
            PsiphonConfigPure.applyPoolSize(json, poolSize)
        }, preresolved)
    }

    /**
     * MLM sets DNSResolverPreresolvedIPAddressProbability 1.0 whenever
     * it hands the library preresolved CIDRs (rung E + probes): the
     * dial must USE our addresses instead of resolving the fronting
     * domain itself. Inserted here (string-level, like the pool-size
     * override above) so the pure builder stays untouched.
     */
    private fun withPreresolvedProbability(json: String, cidrs: Map<String, List<String>>): String {
        if (cidrs.isEmpty() || !json.endsWith("}")) return json
        if (json.contains("DNSResolverPreresolvedIPAddressProbability")) return json
        return json.dropLast(1) + ",\"DNSResolverPreresolvedIPAddressProbability\":1.0}"
    }

    /**
     * Per-method config rebuild (the service calls this once for
     * the picked method). Same values as [buildConfigJson], except
     * the protocol limits come from THIS method (not the stored
     * pin — the caller passes the method it is dialling), the
     * egress region is the wanted exit (a server filter on the
     * method's config — v1.9-fix: region is a server filter, not
     * a 25 s phase) and the establish timeout is the method's own
     * budget, and the upstream proxy is the WARP leg for direct
     * and BLANK for cdn / conduit (v1.21: only direct chains).
     * UAC split-tunnel IR rides as SplitTunnelRegions=["IR"] for
     * the DIRECT method only — the library routes IR destinations
     * direct itself. (v1.9 gated it on !chained; every run is
     * chained now, so the gate is the method instead — otherwise
     * the option could never apply and would be dead.)
     */
    fun buildConfigJsonForRung(
        ctx: Context,
        upstreamProxyUrl: String,
        method: String,
        egressRegion: String,
        establishTimeoutSeconds: Int,
        targetServerEntry: String = "",
        noSniPin: Boolean = false,
        verifiedPairs: List<PsiphonConfigPure.VerifiedSniPair> = emptyList(),
        dialEntries: List<String> = emptyList(),
        providerOverride: String? = null,
    ): String {
        require(upstreamProxyUrl.isBlank() || PsiphonConfigPure.isChainedUpstream(upstreamProxyUrl)) {
            "Psiphon config upstream must be blank (direct dial) or the WARP leg (socks5://127.0.0.1:<port>), got '$upstreamProxyUrl'"
        }
        require(if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_DIRECT) PsiphonConfigPure.isChainedUpstream(upstreamProxyUrl) else upstreamProxyUrl.isBlank()) {
            "Psiphon config method=$method needs ${if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_DIRECT) "the WARP-leg upstream" else "a blank upstream (direct dial)"} — v1.21: only direct chains"
        }
        val opts = ctx
        val limits = PsiphonOptionsPure.resolveLimitsForMethod(method)
        // v1.17 item 6(b): tactics per method (see buildConfigJson).
        val tactics = PsiphonConfigPure.tacticsForMethod(method)
        // v1.40 (#2b): the SNI pin — see buildConfigJson
        // (the v1.13 "no meek SNI in the config" claim is
        // corrected there: the transform keys ARE real).
        // The pin is computed below, at the pure-builder call.
        val clean = PsiphonOptions.cleanIps(opts).split(',', '\n')
            .map { it.trim() }.filter { PsiphonOptionsPure.isValidIpOrCidr(it) }
        // v1.27 (item 6): [providerOverride] = the auto ladder's
        // current tier (Akamai / Fastly / Bunny / edge / all
        // fronted) — the stored «خودکار» pick is never rewritten.
        val cdnProvider = if (method == PsiphonMethodsPure.METHOD_CDN) {
            providerOverride?.let { PsiphonMethodsPure.sanitizeCdnProvider(it) } ?: PsiphonOptions.cdnProvider(opts)
        } else {
            PsiphonMethodsPure.CDN_AUTO
        }
        val cdn = PsiphonOptions.cdnEdgeIpsFor(opts, cdnProvider)
            .filter { PsiphonOptionsPure.isValidIpOrCidr(it) }
        val cidrs = PsiphonAutoScannerPure.configCidrs(clean, cdn, cdnProvider)
        // v1.23 CORRECTION — same map rule as buildConfigJson
        // (per-hostname-verified pairs for the CDN dial;
        // direct / conduit keep the range map).
        // v1.42 (sC3C): the Akamai dial pins ONE verified SNI
        // (AkamaiSniPure) — v1.41 had no Akamai SNI stored, so the
        // library sent a random SNI on ~half the dials and the map
        // mixed IPs verified with other names. Only the pairs
        // verified WITH the pin feed the map (the shadowed
        // verifiedPairs below); every other provider is unchanged.
        // v1.44: the pin is USED only with >= 2 IPs behind it —
        // a 1-IP pin is lifted and ALL verified Akamai pairs
        // feed the map (the dial spreads instead of collapsing
        // onto the one edge the verify just dropped).
        val akamaiPlan = if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_CDN)
            AkamaiSniPure.plan(cdnProvider, PsiphonOptions.akamaiSni(opts), verifiedPairs, dialEntries)
        else AkamaiSniPure.Plan(null, verifiedPairs, 0)
        @Suppress("NAME_SHADOWING") val verifiedPairs = akamaiPlan.pairs
        // v1.44: an Akamai dial ALWAYS files through
        // preresolvedWithPin — with no pin (a lifted 1-IP pin)
        // it files EVERY verified Akamai pair under the
        // provider ID; the stock map files nothing for the
        // well-known SNIs (a248.e.akamai.net fails the
        // entries' regex), so falling back to it would
        // empty the map. Other providers unchanged.
        val preresolved = if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_CDN &&
            PsiphonMethodsPure.sanitizeCdnProvider(cdnProvider) == PsiphonMethodsPure.CDN_AKAMAI)
            AkamaiSniPure.preresolvedWithPin(verifiedPairs, dialEntries, akamaiPlan.pin, PsiphonOptions.akamaiSni(opts))
        else preresolvedForDial(method, cdnProvider, cidrs, verifiedPairs, dialEntries)
        // v1.43 (S11): same single-IP pool rule as buildConfigJson.
        val poolSize = WorkerPoolPure.forDial(
            if (PsiphonOptions.optimizedMode(opts)) PsiphonConfigPure.OPTIMIZED_WORKER_POOL_SIZE else PsiphonConfigPure.CONNECTION_WORKER_POOL_SIZE,
            PsiphonMethodsPure.sanitizeMethod(method), verifiedPairs.map { it.ip.trim() }.distinct().size)
        val splitRegions = if (PsiphonOptions.splitTunnelIr(opts) && method == PsiphonMethodsPure.METHOD_DIRECT) listOf("IR") else emptyList()
        // v1.24 (Bug 1): same isolation derivation as
        // buildConfigJson (method + provider from the same
        // inputs) — the service's backstop rebuild lands in
        // the SAME datastore the Intent config names, and
        // carries the SAME fetch switches. Read-only here:
        // dataRootDirectory mkdirs only, never wipes.
        val isolated = PsiphonConfigPure.isolatedDataRootSuffix(method, cdnProvider) != null
        // v1.40 (#2b): the SNI pin — same mechanism as
        // buildConfigJson (see its comment), except the
        // backstop rebuild has NO dial-entry list: the gate
        // falls back to provider + validity (SniTransformPure.
        // pinForDial with an empty entry list). This is the
        // service's backstop only — the Intent config is
        // authoritative and carries the fully-gated pin.
        // v1.45 (Fix 2B, MahsaNG-mode): noSniPin suppresses EVERY
        // SNI pin (the Akamai plan pin AND the user-SNI pin) — the
        // stock-library shape, the library's own front selection.
        val sniPin = if (noSniPin) null else akamaiPlan.pin ?: if (method == PsiphonMethodsPure.METHOD_CDN) {
            SniTransformPure.pinForDial(
                PsiphonOptions.userSniForProvider(opts, cdnProvider),
                cdnProvider,
                dialEntries,
            )
        } else null
        val json = PsiphonConfigPure.buildConfigJson(
            dataRootDirectory = dataRootDirectory(ctx, method, cdnProvider),
            localSocksPort = PsiphonOptions.localPort(opts),
            egressRegion = egressRegion,
            upstreamProxyUrl = upstreamProxyUrl,
            // v1.26 (CDN-edge bug): the edge pick is fronted-meek
            // ONLY (an OSSH/QUIC dial of a fronted entry never
            // touches an edge IP). Tactics are disabled for cdn,
            // so nothing overrides this limit. Other picks unchanged.
            // v1.27 (item 5): EVERY cdn pick is fronted-meek only
            // (v1.26 limited the edge pick alone; auto dialled
            // OSSH/SSH/QUIC on the fronted entries' direct IPs).
            // v1.39 (A #6): the limit is the user's ENABLED subset
            // (all three by default — the old value).
            // v1.42: a PINNED provider (Akamai / Bunny) dials TLS 443
            // only, plus the protocols it has WON with (Fastly: the
            // port-80 HTTP win, sC3C) — CdnPinProtocolsPure. A user
            // who unticked a protocol keeps exactly their set.
            limitProtocols = CdnPinProtocolsPure.forDial(cdnProvider, PsiphonConfigPure.cdnLimitProtocols(method, PsiphonOptions.cdnProtocols(opts)) ?: limits.limitProtocols, cdnWonProtocols(ctx)),
            // v1.39 (B6): EVERY method carries
            // EstablishTunnelTimeoutSeconds=0 (MahsaNG — never
            // times out internally; our bounds are the method
            // timeout + CONNECT_TIMEOUT_MS).
            establishTimeoutSeconds = PsiphonConfigPure.establishTimeoutSecondsForMethod(method, establishTimeoutSeconds),
            lanSharing = PsiphonOptions.lanSharing(opts),
            localHttpProxyPort = PsiphonOptions.httpPort(opts),
            inproxyAllowClient = limits.inproxyAllowClient,
            preresolvedCidrs = preresolved,
            splitTunnelRegions = splitRegions,
            disableTactics = tactics.disableTactics,
            initialLimitProtocols = tactics.initialLimitProtocols.takeIf { it.isNotEmpty() },
            initialLimitCandidateCount = tactics.initialLimitCandidateCount,
            // v1.23: NO TargetServerEntry any more (the v1.22
            // sequential loop is deleted — see buildConfigJson).
            targetServerEntry = targetServerEntry,
            // v1.24 (Bug 1): same fetch switches as
            // buildConfigJson — an isolated datastore stays
            // same-provider; the shared config omits both.
            disableRemoteServerListFetcher = isolated,
            disableDslFetcher = isolated,
            // v1.39 (G/B9): DisableReplay for the cdn dial (see
            // buildConfigJson). v1.39 (A #13): LimitTLSProfiles
            // (auto = omitted, named = 1-element limit).
            disableReplay = method == PsiphonMethodsPure.METHOD_CDN,
            limitTlsProfiles = SniPinPure.limitTlsProfiles(PsiphonOptions.tlsProfile(opts)),
            // v1.40 (#2b): the SNI pin (see above) — null
            // omits the transform keys entirely.
            sniPin = sniPin,
            // v1.27 (items 2–4): tight per-candidate timeouts.
            dialSpeed = PsiphonConfigPure.dialSpeedForMethod(method),
        )
        // v1.17 item 8(a): pool size via the pure function.
        val sized = PsiphonConfigPure.applyPoolSize(json, poolSize)
        return withPreresolvedProbability(sized, preresolved)
    }

    /**
     * v1.23 CORRECTION — the preresolved map a dial may use.
     * The CDN dial gets a map built ONLY from verified (IP,
     * SNI) pairs ([PsiphonConfigPure.verifiedPreresolvedCidrs]):
     * an IP is filed under a provider ONLY if the scanner
     * TLS-verified that exact IP with the exact SNI the dial
     * will use — hostname-proven, never range-proven (v1.13
     * proved a wrong IP filed under a provider ID poisons
     * fronted-meek dials with a TLS EOF, and Q7Hf proved the
     * v1.22 no-map dial hangs on this network's poisoned DNS
     * instead). With no pairs (nothing verified yet) the map
     * is EMPTY and the library resolves the meek host itself
     * — the v1.22 fallback, logged loudly by the caller.
     * Direct / conduit keep the range map (unchanged
     * behaviour — the chained dial resolves through the WARP
     * leg and the conduit dial is not a fronted-meek dial).
     * An empty map also skips the Probability 1.0 field (see
     * [withPreresolvedProbability]: it no-ops on empty).
     */
    private fun preresolvedForDial(
        method: String,
        provider: String,
        cidrs: Map<String, List<String>>,
        verifiedPairs: List<PsiphonConfigPure.VerifiedSniPair> = emptyList(),
        dialEntries: List<String> = emptyList(),
    ): Map<String, List<String>> =
        if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_CDN) {
            // v1.23: CDN dial — pairs only (the edge provider
            // uses the same gate: its mechanism IS the scanned
            // edge IPs, now filed only when pair-verified).
            if (verifiedPairs.isEmpty() || dialEntries.isEmpty()) emptyMap()
            else PsiphonConfigPure.verifiedPreresolvedCidrs(verifiedPairs, dialEntries)
        } else {
            cidrs
        }
}
