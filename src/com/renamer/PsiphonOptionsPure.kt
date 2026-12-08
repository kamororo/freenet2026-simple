package com.renamer

/**
 * v1.14 PSIPHON — the option set, pure form.
 *
 * REPLACES the v1.9 enumeration (24 rows around the 7-method
 * ladder). The ladder is gone, so the options are re-mapped onto
 * the three v1.14 methods (see [PsiphonMethodsPure.optionsForMethod]:
 * every surviving option key lives in exactly one method's list).
 *
 * DELETED with the old system (no pref, no accessor, no row):
 *  - the old method pin (psiphon_method, AUTO/A/E/D/C/P/X),
 *  - the chain toggle (psiphon_chained — every Psiphon run is
 *    chained now),
 *  - the protocol spinner (psiphon_protocol — the METHOD is the
 *    protocol choice now: direct = MahsaNG normal, cdn =
 *    fronted-only, conduit = MahsaNG conduit),
 *  - the proxy server X (psiphon_proxy_url/user/pass),
 *  - the aggressive toggle (psiphon_aggressive — the field does
 *    not exist in tunnel-core 2.0.39; v1.13 removed it from the
 *    config after v1.12's always-ON proved a silent no-op),
 *  - the remembered winning rung (psiphon_last_rung[_chained] —
 *    no ladder to reorder any more).
 * Old stored values for deleted keys linger harmlessly in prefs
 * and are never read again.
 *
 * KEPT (source: MLM / Asha / MahsaNG / UAC — same as v1.9):
 * egress region, ports, LAN sharing, clean IPs, CDN edge IPs +
 * Akamai/Fastly SNI, meek SNI, optimized mode, split-tunnel IR,
 * Conduit pairing link, the auto-scanner flag, the live-regions
 * cache, the last-exit record.
 *
 * NEW in v1.14: the method pin (psiphon_method_v14), the CDN
 * provider picker (psiphon_cdn_provider), the Bunny SNI, and the
 * per-provider CDN edge lists (psiphon_cdn_edge_akamai/fastly/
 * bunny) — the shared flat list stays as the merged/auto store.
 *
 * VALIDATION: ports, hostnames, IPs and pairing links are validated
 * here (pure) so the JVM suite pins the rules and the UI reuses them.
 */
object PsiphonOptionsPure {

    // ---------- pref keys (this app's store "renamer_simple") ----------
    /** v1.14 method pin: "direct" (default) / "cdn" / "conduit" — v1.15 adds "auto" (first menu option; a meta-method, see PsiphonMethodsPure.METHOD_AUTO). */
    const val PREF_METHOD_V14 = "psiphon_method_v14"
    /** v1.14 CDN provider (method "cdn" only): "auto" / "akamai" / "fastly" / "bunny". */
    const val PREF_CDN_PROVIDER = "psiphon_cdn_provider"
    // v1.19 (audit BUG-44): PREF_CDN_PROVIDER_AUTO_PICK deleted — dead
    // option; the pick was written but nothing ever read it.
    const val PREF_EGRESS_REGION = "psiphon_egress_region" // "auto" default
    const val PREF_LOCAL_PORT = "psiphon_local_port"       // 10808 default
    const val PREF_HTTP_PORT = "psiphon_http_port"         // local+2 default
    /** v1.19 (audit BUG-43): true only when the user explicitly set
     *  the HTTP port — otherwise it is derived from localPort+2. */
    const val PREF_HTTP_PORT_EXPLICIT = "psiphon_http_port_explicit"
    const val PREF_LAN_SHARING = "psiphon_lan_sharing"     // false default
    const val PREF_PAIRING_LINK = "psiphon_pairing_link"   // Conduit
    const val PREF_CLEAN_IPS = "psiphon_clean_ips"         // JSON list
    // v1.19 (audit BUG-44): PREF_CLEAN_IP_PROVIDERS deleted — dead key
    // (the row was removed in v1.16; nothing read the key).
    const val PREF_CLEAN_IP_MAX = "psiphon_clean_ip_max"   // 500 default
    const val PREF_CDN_EDGE_IPS = "psiphon_cdn_edge_ips"   // one per line (merged/auto store)
    const val PREF_CDN_EDGE_AKAMAI = "psiphon_cdn_edge_akamai"
    const val PREF_CDN_EDGE_FASTLY = "psiphon_cdn_edge_fastly"
    const val PREF_CDN_EDGE_BUNNY = "psiphon_cdn_edge_bunny"
    // v1.39 (H/J) — the USER-entered edge IPs per provider, a
    // SEPARATE store from the scan-filled PREF_CDN_EDGE_* lists,
    // so the app can tell user values from scanned values (J:
    // user values first, and the post-failure dialog must know
    // which values were the user's). Written ONLY by the editor
    // (and the confirm branch of the J dialog, which REPLACES them
    // with the scan's result); the scan never writes these keys.
    const val PREF_USER_EDGE_AKAMAI = "psiphon_user_edge_akamai"
    const val PREF_USER_EDGE_FASTLY = "psiphon_user_edge_fastly"
    const val PREF_USER_EDGE_BUNNY = "psiphon_user_edge_bunny"
    const val PREF_USER_EDGE_CDNEDGE = "psiphon_user_edge_cdnedge"
    // v1.39 (A #6) — the CDN protocols the user left enabled
    // (comma-separated subset of TLS/HTTP/QUIC; empty = all three).
    const val PREF_CDN_PROTOCOLS = "psiphon_cdn_protocols"
    // v1.39 (A #13) — the TLS profile pick: "auto" (default,
    // library picks one at random) or a named profile from
    // SniPinPure.SUPPORTED_TLS_PROFILES.
    const val PREF_TLS_PROFILE = "psiphon_tls_profile"
    const val DEFAULT_TLS_PROFILE = "auto"
    const val PREF_AKAMAI_SNI = "psiphon_akamai_sni"
    const val PREF_FASTLY_SNI = "psiphon_fastly_sni"
    const val PREF_BUNNY_SNI = "psiphon_bunny_sni"
    const val PREF_MEEK_SNI = "psiphon_meek_sni"           // UAC cdnjs default
    // v1.44 (bug 4) — SNI provenance: who wrote the stored SNI
    // (SniProvenancePure.USER / AUTO). The scan never overwrites
    // a user-entered value; values written before v1.44 carry
    // no source (treated as app-added). Same prefs file, new keys.
    const val PREF_SNI_SOURCE_AKAMAI = "psiphon_sni_source_akamai"
    const val PREF_SNI_SOURCE_FASTLY = "psiphon_sni_source_fastly"
    const val PREF_SNI_SOURCE_BUNNY = "psiphon_sni_source_bunny"
    const val PREF_SNI_SOURCE_MEEK = "psiphon_sni_source_meek"
    /** v1.23 — the TLS-verified (ip, SNI) pairs ("ip|sni" one
     *  per line): the preresolved map's ONLY input. Written
     *  by the scanner whenever it TLS-verifies and by the
     *  connect-time verification pass; read by the config
     *  build for the CDN dial. */
    const val PREF_VERIFIED_SNI_PAIRS = "psiphon_verified_sni_pairs"
    const val PREF_OPTIMIZED_MODE = "psiphon_optimized_mode"
    const val PREF_SPLIT_TUNNEL_IR = "psiphon_split_tunnel_ir"
    /** v1.11 auto-scanner: the settings page scanned once (auto-run only then). */
    const val PREF_AUTO_SCANNED = "psiphon_auto_scanned"
    const val PREF_LAST_EXIT_REGION = "psiphon_last_exit_region"
    const val PREF_LIVE_REGIONS = "psiphon_live_regions"   // cached live list

    // ---------- symbolic option keys (settings rows backed by constants, not prefs) ----------
    /** DNS alternate servers (Asha's 7-server list). */
    const val OPT_DNS_SERVERS = "dns_servers"
    /** Remote server list + mirrors + OSL (MLM's S3 + 3 fronted mirrors). */
    const val OPT_REMOTE_SERVER_LIST = "remote_server_list"
    /** Bundled server list (assets/server_entries.txt). */
    const val OPT_BUNDLED_SERVER_LIST = "bundled_server_list"
    // v1.19 (audit BUG-44): OPT_SERVER_AFFINITY + OPT_COUNTRY_BENCHMARK
    // deleted — dead options; nothing read them.

    // ---------- defaults ----------
    const val DEFAULT_METHOD_V14 = PsiphonMethodsPure.METHOD_DIRECT
    const val DEFAULT_CDN_PROVIDER = PsiphonMethodsPure.CDN_AUTO
    const val DEFAULT_EGRESS_REGION = "auto"
    const val DEFAULT_CLEAN_IP_MAX = 500
    val CLEAN_IP_MAX_CHOICES: List<Int> = listOf(500, 1500, 3000, 5000)
    // v1.19 (audit BUG-44): CLEAN_IP_PROVIDERS deleted — dead list.
    const val DEFAULT_MEEK_SNI = PsiphonConfigPure.MEEK_SNI_CLOUDFLARE

    // ---------- port rules (Asha's portRejection, adapted) ----------
    /** Reserved ports this app already uses — a Psiphon port must avoid them. */
    val RESERVED_PORTS: Set<Int> = setOf(1819, 1820, 1822, 1823, 1824, 1825, 7300, 8080, 20840)

    /** null = valid; otherwise the reason it is rejected. */
    fun validatePort(port: Int): String? = when {
        port < 1024 -> "needs root (below 1024)"
        port > 65535 -> "above 65535"
        port in RESERVED_PORTS -> "reserved by another engine ($port)"
        else -> null
    }

    /** A hostname for an SNI field: letters, digits, dots, hyphens, no spaces. */
    fun isValidSniHost(host: String): Boolean {
        if (host.isBlank() || host.length > 253) return false
        return host.split('.').all { label ->
            label.isNotEmpty() && label.length <= 63 &&
                label.all { it.isLetterOrDigit() || it == '-' } &&
                !label.startsWith('-') && !label.endsWith('-')
        }
    }

    /** One IPv4 or IPv6 address, or a CIDR (a.b.c.d/n). */
    fun isValidIpOrCidr(value: String): Boolean {
        val v = value.trim()
        if (v.isEmpty()) return false
        val base = v.substringBefore('/')
        val prefix = v.substringAfter('/', "").takeIf { it.isNotEmpty() }
        if (prefix != null && (prefix.toIntOrNull() == null)) return false
        val v4 = base.split('.')
        if (v4.size == 4 && v4.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true }) {
            return prefix == null || prefix.toInt() in 0..32
        }
        // IPv6: at least one colon and only hex/colons.
        if (base.contains(':') && base.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' }) {
            return prefix == null || prefix.toInt() in 0..128
        }
        return false
    }

    /** MLM Conduit pairing link: psiphon://pair/… or https://…/pair/…. */
    fun isValidPairingLink(link: String): Boolean {
        val l = link.trim()
        return l.startsWith("psiphon://pair/") ||
            (l.startsWith("https://") && l.contains("/pair/"))
    }

    /** Parse the CDN Edge IPs field (one per line or comma-separated). */
    fun parseCdnEdgeIps(raw: String): List<String> =
        raw.split('\n', ',', ';').map { it.trim() }.filter { it.isNotEmpty() }

    /** v1.39 (H) — the user-entered edge-IP store key for a provider
     *  (the scan store is separate: see the PREF_USER_EDGE_* KDoc). */
    fun userEdgePrefKey(provider: String): String = when (provider) {
        PsiphonMethodsPure.CDN_AKAMAI -> PREF_USER_EDGE_AKAMAI
        PsiphonMethodsPure.CDN_FASTLY -> PREF_USER_EDGE_FASTLY
        PsiphonMethodsPure.CDN_BUNNY -> PREF_USER_EDGE_BUNNY
        PsiphonMethodsPure.CDN_EDGE -> PREF_USER_EDGE_CDNEDGE
        else -> PREF_USER_EDGE_CDNEDGE
    }

    /** v1.39 (H) — the SNI pref key for a provider (the meek SNI
     *  is the cdnedge/auto pick's SNI). */
    fun sniPrefKey(provider: String): String = when (provider) {
        PsiphonMethodsPure.CDN_AKAMAI -> PREF_AKAMAI_SNI
        PsiphonMethodsPure.CDN_FASTLY -> PREF_FASTLY_SNI
        PsiphonMethodsPure.CDN_BUNNY -> PREF_BUNNY_SNI
        else -> PREF_MEEK_SNI
    }

    /** v1.44 (bug 4) — the provenance pref key for a provider's
     *  SNI (same provider mapping as [sniPrefKey]). */
    fun sniSourcePrefKey(provider: String): String = when (provider) {
        PsiphonMethodsPure.CDN_AKAMAI -> PREF_SNI_SOURCE_AKAMAI
        PsiphonMethodsPure.CDN_FASTLY -> PREF_SNI_SOURCE_FASTLY
        PsiphonMethodsPure.CDN_BUNNY -> PREF_SNI_SOURCE_BUNNY
        else -> PREF_SNI_SOURCE_MEEK
    }

    // v1.19 (audit BUG-56): cleanIpProvidersSummary DELETED — zero
    // production callers (the row was removed in v1.16); the
    // provider of an IP is still detectable via CdnPools.detect.

    /**
     * Resolve the final LimitTunnelProtocols + in-proxy flags for a
     * v1.14 method. v1.21: only the direct method chains
     * (hop 1 WARP); cdn / conduit dial direct — the limits
     * below are per-method either way, so there is no
     * standalone branch any more — the old
     * resolveLimits(chained, pinned, spinner) is deleted with the
     * ladder and the spinner. The sets are MahsaNG's, verbatim
     * (verified in getPsiphonConfig; see the v1.14 CDN spec §3):
     *  - direct → MahsaNG "normal" (SSH, OSSH, TLS-OSSH,
     *    QUIC-OSSH, SHADOWSOCKS-OSSH). No inproxy protocols in the
     *    set — the v1.12 CxkM cap (a direct dial never offers
     *    inproxy) is preserved by the set itself.
     *  - cdn → NO limit at all (MahsaNG sets none for
     *    auto/cdn_fronting — spec §3). v1.22 CORRECTION: the
     *    fronted-meek-only limit (PROTOCOLS_FRONTED) is GONE
     *    for cdn — the first v1.22 draft kept it on the
     *    retracted "the line kills fronted-meek" premise, and
     *    a limit the library's tactics can override is not
     *    what constrains the dial anyway (the provider is
     *    enforced by the entry filter + TargetServerEntry).
     *    The provider (auto/akamai/fastly/bunny) selects
     *    WHICH entries are dialled — never a protocol set.
     *    Inproxy is not offered by the entries dialled
     *    (fronted-meek only); InproxyAllowClient stays true,
     *    as the old fronted rung had it (relay capacity, not
     *    a dial).
     *  - conduit → MahsaNG "conduit" (6x INPROXY-WEBRTC-*).
     *    InproxyAllowClient true — the conduit protocols ARE
     *    inproxy protocols, so the client must allow inproxy.
     * An unknown/blank method resolves to direct (the default).
     */
    data class ResolvedLimits(
        val limitProtocols: List<String>?,
        val inproxyEnabled: Boolean,
        val inproxyAllowClient: Boolean,
    )

    fun resolveLimitsForMethod(method: String): ResolvedLimits {
        return when (PsiphonMethodsPure.sanitizeMethod(method)) {
            // v1.22 CORRECTION: cdn emits NO LimitTunnelProtocols
            // (null = the field is omitted). MahsaNG sets no
            // limit for auto/cdn_fronting (spec §3) — the
            // fronted-meek-only limit is deleted with the
            // retracted premise. The provider is enforced by
            // the entry filter + TargetServerEntry, not by a
            // protocol limit the server's tactics can override.
            PsiphonMethodsPure.METHOD_CDN -> ResolvedLimits(
                null, false, true,
            )
            PsiphonMethodsPure.METHOD_CONDUIT -> ResolvedLimits(
                PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT, false, true,
            )
            else -> ResolvedLimits(
                PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL, false, false,
            )
        }
    }

    // v1.19 (audit BUG-44): resolveMeekSni DELETED — zero production
    // callers; the SNI values drive only the scanner's TLS
    // verification, and the config fields do not exist in core 2.0.39.

    /** The full option table for the build record (name / source / v1.14 place). */
    data class OptionRow(val name: String, val sources: String, val inV114: String)

    fun optionTable(): List<OptionRow> = listOf(
        OptionRow("Method pin (direct/cdn/conduit)", "MahsaNG protocol spinner (auto/normal/conduit) + user order v1.14", "PsiphonMethodsPure (METHOD_*) + Psiphon settings page"),
        OptionRow("EgressRegion / country picker (25 + live)", "MLM; Asha; MahsaNG", "PsiphonRegions + home exit picker (home_exit); settings row under direct"),
        OptionRow("Local SOCKS port (10808)", "MLM; Asha; MahsaNG", "Psiphon settings page (direct)"),
        OptionRow("Local HTTP proxy port (local+2 / 8080)", "MLM; Asha; MahsaNG", "Psiphon settings page (direct)"),
        OptionRow("LAN sharing (ListenInterface any)", "MLM; Asha; MahsaNG (unwired)", "Psiphon settings page (direct, wired)"),
        OptionRow("CDN provider picker (auto/akamai/fastly/bunny/edge)", "NEW in v1.14 — not in MahsaNG (see CDN spec §0/§4); v1.19 removed bunny (audit BUG-19); v1.21 restores it as a real pick (map-strip fixed, dial enforces it — zero Bunny-fronted entries in the bundled list, so a Bunny pick fails visibly)", "Psiphon settings page (cdn)"),
        OptionRow("CDN Edge IPs + per-provider edge lists", "MahsaNG settings page (unwired field)", "Psiphon settings page (cdn, wired via CIDR map, provider-ranged since v1.13; per-provider lists since v1.14)"),
        OptionRow("Akamai SNI + Fastly SNI + Bunny SNI", "MahsaNG settings page (unwired); Bunny SNI is NEW", "Psiphon settings page (cdn); the SNI values drive only the scanner's TLS verification"),
        OptionRow("Meek SNI (cdnjs.cloudflare.com)", "UAC", "PsiphonConfigPure (scanner-only — the config fields do not exist in core 2.0.39)"),
        OptionRow("Clean IPs (10, fastest verified first)", "MLM (rung E)", "Psiphon settings page (cdn) + auto-scanner"),
        // v1.19 (audit BUG-44): the conduit pairing-link row and the
        // country-benchmark row are DELETED (dead options).
        OptionRow("Remote server list + mirrors + OSL", "MLM", "PsiphonConfigPure URLs, emitted in the config since v1.13 (direct)"),
        OptionRow("Bundled server list (MLM 493 entries)", "MLM (493); Asha (430)", "assets/server_entries.txt (direct)"),
        OptionRow("DNS alternate servers (7, 0.85)", "MLM (3); Asha (7); MahsaNG (4)", "PsiphonConfigPure.DNS_SERVERS (direct)"),
        // v1.19 (audit BUG-44): the server-affinity-grace row is
        // DELETED (dead option).
        OptionRow("Optimized mode (pool 12/16, DNS prob)", "UAC", "Psiphon settings page (direct)"),
        OptionRow("Split-tunnel IR (direct method only)", "UAC", "Psiphon settings page (direct); rides as SplitTunnelRegions=[\"IR\"] for the direct method"),
        OptionRow("Chain toggle (Psiphon over WARP)", "MLM; Asha", "REMOVED in v1.14 — every Psiphon run is chained (standalone deleted)"),
        OptionRow("Proxy server X (HTTP/SOCKS5 + auth + test)", "MLM", "REMOVED in v1.14 — no X method any more"),
        OptionRow("Protocol spinner (auto/normal/conduit)", "MahsaNG", "REMOVED in v1.14 — the method IS the protocol choice (direct = MahsaNG normal, conduit = MahsaNG conduit)"),
        OptionRow("Aggressive establishment", "MahsaNG", "REMOVED from the config in v1.13 — the field does not exist in tunnel-core 2.0.39 (v1.12's always-ON was a silent no-op)"),
        OptionRow("Remembered winning rung (per mode)", "MLM; Asha", "REMOVED in v1.14 — no ladder, no rungs to remember"),
        OptionRow("sw_psiphon_after (Psiphon after V2Ray)", "MahsaNG", "NOT copied — our chain upstream is WARP, not V2Ray"),
        OptionRow("Sidecar second tunnel", "UAC", "NOT in scope — recorded"),
        OptionRow("DisableLocalHTTPProxy / EmitBytesTransferred false", "Freeport", "NOT copied — MLM's true + HTTP proxy kept"),
    )
}
