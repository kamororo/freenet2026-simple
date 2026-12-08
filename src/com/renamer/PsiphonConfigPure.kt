package com.renamer

/**
 * v1.9 PSIPHON — config values copied from the references, pure form.
 *
 * COPY SOURCES (recorded per value; see v1.9-build-record.md):
 * - MLM v1.2.45 `TunnelVpnService.buildPsiphonConfig` (:1772-1991) is the
 *   PRIMARY source: placeholders, keys, DNS (3 servers), DeviceRegion IR,
 *   pool 12, timeout 120, DataDirectory, ClientVersion "1".
 * - Asha v0.8.9 `MsnGuardVpnService.buildPsiphonConfig` (:1292-1470) is the
 *   SECONDARY source where it is stricter/more complete: DNS list of 7
 *   servers (probability 0.85, attempts 2, request timeout 2000 ms).
 * - MahsaNG 1.8.5 `PsiphonVpnService` is TERTIARY (unwired/unbuildable in
 *   its snapshot — its values are recorded only where they add a real
 *   option: protocol auto/normal/conduit, aggressive, CDN SNI fields).
 * - UAC v2.1.4 `PowPsiphonProtocols` is the source for the meek SNI
 *   mechanism and the strategy timeouts.
 *
 * v1.13 CORRECTION (2026-12-05, MahsaNG differential — see
 * v1.13-build-record.md): the values above were copied from apps built
 * against OLDER tunnel-core versions. Against the library this app
 * actually ships (psiphon-tunnel-core 2.0.39, buildRev cd31fecf7b —
 * verified field-by-field in the real config.go), SEVEN of the fields
 * below do not exist and are silently ignored by json.Unmarshal:
 * DataDirectory (the live field is DataRootDirectory — MahsaNG sets
 * it to filesDir/psiphon_data), AggressiveEstablishment,
 * MeekTransformedHostName, MeekSNIServerName, InproxyEnabled,
 * DNSResolverAlternateServerProbability (live:
 * DNSResolverPreferAlternateServerProbability) and
 * DNSResolverAlternateServerAttempts (live: DNSResolverAttemptsPerServer
 * / DNSResolverAttemptsPerPreferredServer). The dead fields are gone
 * from the builder; the live names are used instead. The meek SNI
 * values now drive ONLY the scanner's TLS verification (the library
 * takes fronting info from each server entry, never from a global
 * config SNI). The remote list URLs MLM emits were never emitted here
 * (the helpers existed but were never called) — they are emitted now.
 *
 * This file is pure Kotlin (no android.* imports) so the JVM suite pins
 * every copied value. The Android side ([PsiphonConfig]) reads the
 * bundled server list from assets and the remote list from filesDir and
 * hands the JSON string to the library through the :psiphon service —
 * see `psiphon-pending/PsiphonVpnService.kt` (pending the library step).
 *
 * The JSON is built by hand (StringBuilder), NOT org.json: org.json in
 * android.jar is a stub that throws at JVM runtime, and the pure suite
 * must be able to build and check the exact string.
 */
object PsiphonConfigPure {

    // ---------- identity placeholders (format-checked only by Psiphon) ----------
    // v1.39 (B5) — SponsorId: BOTH reference apps (MahsaNG
    // PsiphonVpnService.kt:645-650, freeport PsiphonRelay.kt:393-397)
    // use "FFFFFFFFFFFFFFFF". The old value 1111111111111111 was
    // MLM/Asha's (MLM TunnelVpnService.kt:217). The PropagationChannelId
    // was already FFFFFFFFFFFFFFFF in both references.
    const val PROPAGATION_CHANNEL_ID = "FFFFFFFFFFFFFFFF"
    const val SPONSOR_ID = "FFFFFFFFFFFFFFFF"

    // ---------- signature keys (MLM :201-204, Asha :1325-1327 — identical) ----------
    const val REMOTE_SERVER_LIST_SIGNATURE_PUBLIC_KEY =
        "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="
    const val SERVER_ENTRY_SIGNATURE_PUBLIC_KEY = "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA="
    const val EXCHANGE_OBFUSCATION_KEY = "DpXzloJk1Hw6aSzmKKky0xcahsEHubch81Mi6K0XMlU="

    // ---------- fixed config (MLM + Asha, identical) ----------
    const val CLIENT_VERSION = "1"
    const val DEVICE_REGION = "IR"
    // v1.39 (B6): the establish timeout is 0 for EVERY method
    // (MahsaNG — never times out internally; our bounds are the
    // per-entry slices + the method timeout + CONNECT_TIMEOUT_MS).
    // Was 120 for non-cdn until v1.39; the fallback arg of
    // establishTimeoutSecondsForMethod is now ignored (it returns
    // 0 unconditionally), and this const is the buildConfigJson
    // default, so it must be 0 too.
    const val ESTABLISH_TUNNEL_TIMEOUT_SECONDS = 0
    const val CONNECTION_WORKER_POOL_SIZE = 12
    const val EMIT_BYTES_TRANSFERRED = true
    const val EMIT_DIAGNOSTIC_NOTICES = true
    const val EMIT_DIAGNOSTIC_NETWORK_PARAMETERS = true
    const val EMIT_SERVER_ALERTS = true

    // ---------- ports (MLM LocalPort default; freenet-simple avoids 1819/1820) ----------
    // MLM LocalPort.kt:32 default 10808; chain leg = local+1, HTTP = local+2.
    // Our aether session SOCKS is 1819 and its probe 1820, so 10808 avoids
    // collision with every port this app already uses.
    const val DEFAULT_LOCAL_PORT = 10808
    const val CHAIN_LEG_PORT_OFFSET = 1
    const val HTTP_PROXY_PORT_OFFSET = 2
    // Asha CoreConfig: SOCKS 1819 (VPN mode), CHAIN 1820, HTTP 8080,
    // DEFAULT_PROXY_PORT 10808 — recorded; we keep MLM's 10808 family.
    // v1.19 (audit BUG-44): ASHA_HTTP_PROXY_PORT deleted — dead option,
    // nothing read it.

    // ---------- DNS (Asha's 7-server list, probability 0.85 — stricter) ----------
    // MLM: 3 servers, probability 1.0, attempts 2. Asha: 7 servers, 0.85,
    // attempts 2, request timeout 2000 ms. We copy Asha's list (it contains
    // MLM's 3 plus 4 more) and Asha's probability/timeout.
    val DNS_SERVERS: List<String> = listOf(
        "208.67.222.222:5353", "9.9.9.9:9953", "208.67.220.220:5353",
        "1.1.1.1:53", "8.8.8.8:53", "77.88.8.8:1253", "1.0.0.1:53",
    )
    const val DNS_PROBABILITY = 0.85
    const val DNS_ATTEMPTS = 2
    const val DNS_REQUEST_TIMEOUT_MS = 2000

    // ---------- DNS fallback (MahsaNG getPsiphonConfig — verbatim) ----------
    // The resolver's FALLBACK list, used when no system DNS servers are
    // available (bare IPs; the library adds port 53). MahsaNG sets
    // exactly these four; we never set the list at all (our 7 servers
    // above are only the PREFERRED list, and with the misnamed
    // probability field below they were never even preferred — the
    // library default for preferring them is 0.0). v1.13 emits both.
    val DNS_FALLBACK_SERVERS: List<String> = listOf(
        "1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4",
    )

    // ---------- server list (MLM :78-94) ----------
    const val REMOTE_SERVER_LIST_URL =
        "https://s3.amazonaws.com/psiphon/web/iohq-waa4-q4dt/server_list_compressed"
    val REMOTE_SERVER_LIST_MIRROR_HOSTS: List<String> = listOf(
        "www.gpallthingsnumberweather.com",
        "www.storagejsstrategiesfabulous.com",
        "www.diamondberlingamerplanet.com",
    )
    const val REMOTE_SERVER_LIST_FILE = "psiphon_remote_server_list"
    const val OSL_DIR = "psiphon_osl"
    const val BUNDLED_SERVER_LIST_ASSET = "server_entries.txt"
    // MLM bundled list: 493 entries, 26 regions. Asha bundled: 430 entries.
    // v1.23: the bundled asset is NO LONGER the MLM snapshot —
    // it is the LIVE remote list fetched at build time
    // (2026-12-08 ~02:30 Tehran, 479 entries, 364,764 B
    // compressed, sha256
    // 3e1dce100e7dac52f564c52fbbfdea935539487431687731231aa9498d4898d8),
    // which carries the Bunny-fronted entry the MLM snapshot
    // lacked (CA, b-cdn.net) plus Fastly JP (the MLM
    // snapshot's Fastly was CA-only). The MLM/Asha counts
    // below stay as the historical reference; the live count
    // is BUNDLED_ENTRY_COUNT_LIVE. Region counts are computed
    // at runtime by PsiphonConfig from the asset itself, not
    // hard-coded here.
    const val BUNDLED_ENTRY_COUNT_MLM = 493
    const val BUNDLED_ENTRY_COUNT_ASHA = 430
    // v1.39: the bundled list is the fresh S3 snapshot fetched
    // 2026-12-08 (479 entries; fronted Akamai 10, Fastly 2, Bunny 1
    // in CA; only 13 IPs overlap the v1.38 bundle — the server IPs
    // rotated almost completely). See ServerListPure.
    const val BUNDLED_ENTRY_COUNT_LIVE = 479

    // ---------- protocol sets (Asha :54-112; MLM PROTOCOLS_CHAINABLE identical) ----------
    val PROTOCOLS_FRONTED: List<String> = listOf(
        "FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH",
    )
    // v1.22 CORRECTION (2026-12-06, user-caught): there is NO
    // separate no-QUIC cdn dial set. MahsaNG sets NO
    // LimitTunnelProtocols at all for auto/cdn_fronting
    // (spec §3: "anything else — including auto and
    // cdn_fronting — → field not set"), so the cdn dial
    // emits no protocol limit and PROTOCOLS_FRONTED (the
    // 3-set above) stays only as the documented MahsaNG
    // set. The first v1.22 draft invented
    // PROTOCOLS_FRONTED_DIRECT on the retracted premise
    // that "direct meek to Akamai is dead on his network"
    // — false: he connects with Akamai in MahsaNG on the
    // SAME line. The problem is in OUR dial config (the
    // preresolved map poisons the dial — v1.13 proved it —
    // plus DisableTactics + the 60 s kill), not the line.
    /**
     * v1.14: PROTOCOLS_DIRECT (the v1.12 direct-rung set) is DELETED
     * with the ladder — the v1.14 methods carry their own sets
     * (see PROTOCOLS_MAHSA_NORMAL / PROTOCOLS_FRONTED /
     * PROTOCOLS_MAHSA_CONDUIT above). */
    /** TCP-only set for the chain (no QUIC, no in-proxy) — MLM + Asha agree.
     *  v1.14: DELETED — the v1.14 methods carry their own MahsaNG sets
     *  (direct = PROTOCOLS_MAHSA_NORMAL, cdn = PROTOCOLS_FRONTED,
     *  conduit = PROTOCOLS_MAHSA_CONDUIT); no method uses a TCP-only
     *  chain set any more. (The old CHAINABLE set is what the v1.12
     *  BSTa chained runs connected with; the v1.14 sets contain the
     *  same TCP protocols plus MahsaNG's QUIC-OSSH — see the v1.14
     *  build record for the device-test item.) */
    /** MahsaNG "normal" protocol set. */
    val PROTOCOLS_MAHSA_NORMAL: List<String> = listOf(
        "SSH", "OSSH", "TLS-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH",
    )
    /**
     * MahsaNG "conduit" protocol set — copied VERBATIM from
     * MahsaNG PsiphonVpnService.getPsiphonConfig (protocol
     * "conduit"): OSSH, UNFRONTED-MEEK-HTTPS-OSSH,
     * UNFRONTED-MEEK-SESSION-TICKET-OSSH, FRONTED-MEEK-OSSH,
     * FRONTED-MEEK-HTTP-OSSH, QUIC-OSSH. v1.9's version had a
     * different 6 (HTTP-OSSH / TLS-OSSH / UNFRONTED-MEEK-OSSH
     * instead of SESSION-TICKET / FRONTED-MEEK-*); fixed in
     * v1.14 to MahsaNG's exact list (see the v1.14 CDN spec §3).
     */
    val PROTOCOLS_MAHSA_CONDUIT: List<String> = listOf(
        "INPROXY-WEBRTC-OSSH", "INPROXY-WEBRTC-UNFRONTED-MEEK-HTTPS-OSSH",
        "INPROXY-WEBRTC-UNFRONTED-MEEK-SESSION-TICKET-OSSH",
        "INPROXY-WEBRTC-FRONTED-MEEK-OSSH", "INPROXY-WEBRTC-FRONTED-MEEK-HTTP-OSSH",
        "INPROXY-WEBRTC-QUIC-OSSH",
    )

    // ---------- SNI / meek fronting (UAC; MahsaNG settings page) ----------
    /** UAC useCloudflareMeekFront(): the SNI Psiphon's meek front answers to. */
    const val MEEK_SNI_CLOUDFLARE = "cdnjs.cloudflare.com"
    /** MahsaNG settings page: Akamai Edge SNI field (user-editable, no default). */
    const val MEEK_SNI_AKAMAI_DEFAULT = ""
    /** MahsaNG settings page: Fastly SNI field (user-editable, no default). */
    const val MEEK_SNI_FASTLY_DEFAULT = ""

    // ---------- chain (MLM :3065-3155; Asha :2339-2423) ----------
    val CHAIN_OUTER_LADDER_MLM: List<String> = listOf("masque", "wireguard", "gool")
    val CHAIN_OUTER_LADDER_ASHA: List<String> = listOf("masque", "gool", "wireguard", "wom")
    // v1.19 (audit BUG-44): SERVER_AFFINITY_GRACE_MS deleted — dead
    // option (UAC PowPsiphonProtocols); nothing read it.

    /**
     * Decode one bundled server-entry line. MLM's asset format: one
     * hex-encoded line per entry, decoding to "0 0 0 0 {json}". Returns
     * the JSON part, or null when the line is not a valid entry.
     */
    fun decodeServerEntry(hexLine: String): String? {
        val line = hexLine.trim()
        if (line.isEmpty() || line.length % 2 != 0) return null
        if (!line.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) return null
        val bytes = ByteArray(line.length / 2)
        for (i in bytes.indices) {
            val hi = line[i * 2].digitToIntOrNull(16) ?: return null
            val lo = line[i * 2 + 1].digitToIntOrNull(16) ?: return null
            bytes[i] = ((hi shl 4) or lo).toByte()
        }
        val text = try { String(bytes, Charsets.UTF_8) } catch (_: Exception) { return null }
        val jsonStart = text.indexOf('{')
        if (jsonStart < 0) return null
        return text.substring(jsonStart)
    }

    /** The "region" value inside a decoded entry's JSON ("US", "DE", …). */
    fun regionOfEntryJson(json: String): String? = jsonStringField(json, "region")

    /** v1.39 (G) — the server IP of an entry JSON ("ipAddress").
     *  Used to filter demoted IPs out of the candidate list handed
     *  to THIS dial (DemotionBitePure) — the BA26 hole was that the
     *  demotion filtered only the pair store while the library's
     *  iterator re-dialled the demoted IP as a replay candidate. */
    fun ipOfEntryJson(json: String): String? = jsonStringField(json, "ipAddress")

    /** v1.21 — one string field out of a decoded entry's JSON
     *  ("region", "frontingProviderID", …), or null when absent. */
    fun jsonStringField(json: String, key: String): String? {
        val at = json.indexOf("\"$key\"")
        if (at < 0) return null
        val colon = json.indexOf(':', at + key.length + 2)
        if (colon < 0) return null
        val open = json.indexOf('"', colon)
        if (open < 0) return null
        val close = json.indexOf('"', open + 1)
        if (close < 0) return null
        return json.substring(open + 1, close)
    }

    /** v1.21 — the "frontingProviderID" inside a decoded entry's
     *  JSON (e.g. BACEC04E64813F2B = Akamai, 089D05B86ACE8D3B =
     *  Fastly), or null when the entry is not fronted. This is
     *  the field the v1.20 dial NEVER read: the provider pick
     *  only shaped the preresolved CIDR map, so a Fastly pick
     *  still dialled Akamai-fronted entries and Akamai won every
     *  connect. The v1.21 enforcement filter matches on this. */
    fun frontingProviderIdOfEntryJson(json: String): String? =
        jsonStringField(json, "frontingProviderID")

    /** v1.21 — the fronting provider ID a CDN-provider pick
     *  dials. Akamai / Fastly / Bunny: their Psiphon provider
     *  IDs. v1.22: Bunny HAS an ID after all —
     *  6B25149BBD58DBA0, verified in the live server list
     *  (entry #125, b-cdn.net, US — see BUNNY_PROVIDER_ID);
     *  the v1.21 claim "no Bunny provider ID exists" was
     *  true only for the bundled asset + the older 473-entry
     *  snapshot. v1.23: the bundled asset IS the live list
     *  (479 entries since v1.39), so it carries the Bunny entry itself —
     *  no refresh is needed to dial Bunny any more.
     *  auto / edge: null — any provider may be dialled. */
    fun frontingProviderIdFor(provider: String): String? = when (PsiphonMethodsPure.sanitizeCdnProvider(provider)) {
        PsiphonMethodsPure.CDN_AKAMAI -> PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID
        PsiphonMethodsPure.CDN_FASTLY -> PsiphonAutoScannerPure.FASTLY_PROVIDER_ID
        PsiphonMethodsPure.CDN_BUNNY -> PsiphonAutoScannerPure.BUNNY_PROVIDER_ID
        else -> null
    }

    /** v1.21 — the entries the library may actually dial for
     *  this run: THE provider-enforcement choke point. Every
     *  dial path (connect, service run, exit switch) funnels
     *  its entries through here, so a specific pick can never
     *  dial another provider's candidates.
     *  - method != "cdn": the list passes through untouched
     *    (direct / conduit have no provider pick).
     *  - cdn + auto / edge: v1.22 — only FRONTED-MEEK-capable
     *    entries (v1.23: 12 in the live bundled asset — the
     *    other 463 entries can never win a fronted-meek
     *    dial and only burn the iterator's time).
     *  - cdn + akamai / fastly: only entries whose
     *    frontingProviderID matches the pick AND that carry a
     *    fronted-meek capability.
     *  - cdn + bunny: only entries whose frontingProviderID
     *    is the Bunny ID (6B25149BBD58DBA0, b-cdn.net — v1.23:
     *    the bundled asset IS the live list, so it carries
     *    the one US Bunny entry itself; the on-device
     *    refresh stays only as a best-effort fallback, never
     *    a gate — see PsiphonRemoteList / PsiphonConnect). */
    fun filterEntriesForDial(hexLines: List<String>, method: String, provider: String): List<String> {
        if (PsiphonMethodsPure.sanitizeMethod(method) != PsiphonMethodsPure.METHOD_CDN) return hexLines
        val want = frontingProviderIdFor(provider)
        if (want == null) {
            // auto / edge (v1.22): fronted-meek-capable only.
            return hexLines.filter { line ->
                val json = decodeServerEntry(line) ?: return@filter false
                capabilitiesOfEntryJson(json).any { entryCapabilityDialable("cdn", it) }
            }
        }
        if (want.isEmpty()) return emptyList()
        return hexLines.filter { line ->
            val json = decodeServerEntry(line) ?: return@filter false
            frontingProviderIdOfEntryJson(json)?.uppercase() == want &&
                capabilitiesOfEntryJson(json).any { entryCapabilityDialable("cdn", it) }
        }
    }

    /** v1.22 — move one hex entry line to the FRONT of an
     *  ordered candidate list, when it is in the list. The
     *  rest keeps its order; an absent / stale line leaves
     *  the list unchanged. Pure, so the JVM suite pins it. */
    fun moveEntryToFront(hexLines: List<String>, hexLine: String): List<String> {
        val line = hexLine.trim()
        if (line.isEmpty() || line !in hexLines) return hexLines
        return listOf(line) + hexLines.filter { it != line }
    }

    /** v1.22 — the ordered attempt list for a cdn direct dial:
     *  [filterEntriesForDial] (provider-enforced, fronted-meek
     *  only) → the region filter ("" / "auto" = any region,
     *  else an exact region match — the same rule as
     *  [dialableCount]) → the last-verified entry first when
     *  it is in the list. The service loops over this list
     *  with TargetServerEntry, one entry per attempt, instead
     *  of handing the library 493 entries and hoping its
     *  iterator picks a winner (5RP2: it never did for Akamai
     *  — ~28 candidates, every one failed). Non-cdn methods
     *  return the filtered list as-is (no ordering — direct /
     *  conduit keep the single startTunneling path). */
    fun candidatesForDial(
        hexLines: List<String>,
        method: String,
        provider: String,
        region: String,
        lastEntryHex: String?,
    ): List<String> {
        val filtered = filterEntriesForDial(hexLines, method, provider)
        if (PsiphonMethodsPure.sanitizeMethod(method) != PsiphonMethodsPure.METHOD_CDN) return filtered
        val want = region.trim().uppercase()
        val regional = if (want.isEmpty() || want == "AUTO") {
            filtered
        } else {
            filtered.filter { line ->
                val json = decodeServerEntry(line) ?: return@filter false
                regionOfEntryJson(json)?.uppercase() == want
            }
        }
        val last = lastEntryHex?.trim().orEmpty()
        return if (last.isEmpty()) regional else moveEntryToFront(regional, last)
    }

    // ---------- v1.23: the per-hostname-verified preresolved map ----------
    //
    // Q7Hf device log (2026-12-06, v1.22): EVERY direct dial
    // hung silently — ConnectingServer logged, then NOTHING
    // for 20 s — because the library resolved the meek host
    // itself on a network whose DNS is PROVEN POISONED (the
    // Bunny mirror hostnames resolved to 10.10.34.36, a
    // private blackhole). v1.22's "MahsaNG shape" (no map)
    // removed the one bypass that worked in v1.21 — the
    // preresolved map. CORRECTION TO THE V1.22 PREMISE: the
    // preresolved map was NOT the poison — the UNVERIFIED map
    // was (v1.13: a wrong IP filed under the provider ID).
    // So the map is BACK for the CDN dial, but ONLY
    // per-hostname-verified: an IP is filed under a provider
    // ONLY if the scanner TLS-verified that exact IP WITH THE
    // EXACT SNI the dial will use (hostname-proven, NOT
    // range-proven). A range-proven IP is never filed: the
    // v1.13 poison was exactly a range-proven IP that did
    // not serve its SNI.
    //
    // What "the exact SNI the dial will use" is, per entry:
    //  - Fastly / Cloudflare entries carry
    //    "meekFrontingAddresses" (e.g. j/k.sni.global.fastly.net)
    //    — the dial's SNI is one of those (Q7Hf: the Fastly
    //    dial used k.sni.global.fastly.net:443, then
    //    j.sni.global.fastly.net:80).
    //  - Akamai entries carry NO addresses array, only
    //    "meekFrontingAddressesRegex" (a([1-9]|1[0-9])...
    //    .akamai.net) — the dial generates a name matching
    //    it, so a pair counts when its SNI matches the regex.
    //  - Bunny entries carry neither — the dial's SNI is
    //    "meekFrontingHost" (zinink-licent-reasing.b-cdn.net).
    //  - Entries with "meekFrontingDisableSNI": true (the
    //    Cloudflare entry: its addresses are literal IPs)
    //    have no SNI to verify with and never enter the map.
    //
    // The pairs live in prefs (PREF_VERIFIED_SNI_PAIRS, one
    // "ip|sni" line each), written by the scanner whenever it
    // TLS-verifies (the SNI it verified with is the pair's
    // SNI — VerifiedIp.sni) and by the connect-time
    // verification pass ([PsiphonAutoScanner.verifyDialPairs]),
    // which verifies the stored edge IPs against the DIAL's
    // own SNIs before the config is built. Stale pairs are
    // inert by construction: the gate checks the pair's SNI
    // against the CURRENT entries' dial SNIs, so a pair
    // verified with an SNI no entry uses can never be filed.

    /** One TLS-verified (IP, SNI) pair: [ip] proved it serves
     *  [sni] in a real TLS handshake (cert-token checked). */
    data class VerifiedSniPair(val ip: String, val sni: String)

    /** The pairs store format: one "ip|sni" line per pair. */
    fun encodeVerifiedSniPairs(pairs: List<VerifiedSniPair>): String =
        pairs.filter { it.ip.isNotBlank() && it.sni.isNotBlank() }
            .distinct().joinToString("\n") { "${it.ip.trim()}|${it.sni.trim()}" }

    /** Parse the pairs store; malformed lines are dropped, never fatal. */
    fun parseVerifiedSniPairs(raw: String): List<VerifiedSniPair> {
        val out = ArrayList<VerifiedSniPair>()
        for (line in raw.split('\n')) {
            val t = line.trim()
            if (t.isEmpty()) continue
            val bar = t.indexOf('|')
            if (bar <= 0 || bar == t.length - 1) continue
            val ip = t.substring(0, bar).trim()
            val sni = t.substring(bar + 1).trim()
            if (!PsiphonOptionsPure.isValidIpOrCidr(ip) || ip.contains('/')) continue
            if (!PsiphonOptionsPure.isValidSniHost(sni)) continue
            val pair = VerifiedSniPair(ip, sni)
            if (pair !in out) out += pair
        }
        return out
    }

    /** Merge fresh pairs into the stored set (fresh first,
     *  capped — the oldest fall off, never the newest). */
    fun mergeVerifiedSniPairs(
        stored: List<VerifiedSniPair>,
        fresh: List<VerifiedSniPair>,
        max: Int = 200,
    ): List<VerifiedSniPair> = (fresh + stored).distinct().take(max)

    /** One JSON string escape pass (the regex field arrives
     *  with JSON escaping: "\\." in the raw text is a literal
     *  backslash-dot in the regex). Only the escapes that can
     *  appear in these fields are handled. */
    fun jsonUnescape(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            if (c == '\\' && i + 1 < raw.length) {
                when (raw[i + 1]) {
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('"')
                    '/' -> sb.append('/')
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    'r' -> sb.append('\r')
                    else -> { sb.append(c); sb.append(raw[i + 1]) }
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /** The "meekFrontingAddresses" array of a decoded entry's
     *  JSON (Fastly: j/k.sni.global.fastly.net), or empty. */
    fun meekFrontingAddressesOfEntryJson(json: String): List<String> {
        val key = "\"meekFrontingAddresses\""
        val at = json.indexOf(key)
        if (at < 0) return emptyList()
        val open = json.indexOf('[', at + key.length)
        if (open < 0) return emptyList()
        val close = json.indexOf(']', open)
        if (close < 0) return emptyList()
        val inner = json.substring(open + 1, close)
        return Regex("\"([^\"]+)\"").findAll(inner).map { it.groupValues[1] }.toList()
    }

    /** The "meekFrontingAddressesRegex" of a decoded entry's
     *  JSON (Akamai), JSON-unescaped, or null when absent. */
    fun meekFrontingRegexOfEntryJson(json: String): String? {
        val raw = jsonStringField(json, "meekFrontingAddressesRegex")?.takeIf { it.isNotBlank() } ?: return null
        return jsonUnescape(raw)
    }

    /** The "meekFrontingHost" of a decoded entry's JSON
     *  (Bunny: zinink-licent-reasing.b-cdn.net), or null. */
    fun meekFrontingHostOfEntryJson(json: String): String? =
        jsonStringField(json, "meekFrontingHost")?.takeIf { it.isNotBlank() }

    /** v1.45 (Fix 1): the "meekFrontingHosts" array of a decoded
     *  entry's JSON — the host headers the library sends on the
     *  meek dial (ConnectedServer reports one as meekHostHeader).
     *  The header identifies the dialled entry: every
     *  ConnectedServer line in both v1.44 logs maps its
     *  meekHostHeader to exactly one bundled entry via this
     *  array (33 hosts, all distinct, zero duplicates). */
    fun meekFrontingHostsOfEntryJson(json: String): List<String> {
        val key = "\"meekFrontingHosts\""
        val at = json.indexOf(key)
        if (at < 0) return emptyList()
        val open = json.indexOf('[', at + key.length)
        if (open < 0) return emptyList()
        val close = json.indexOf(']', open)
        if (close < 0) return emptyList()
        val inner = json.substring(open + 1, close)
        return Regex("\"([^\"]+)\"").findAll(inner).map { it.groupValues[1] }.toList()
    }

    /** True when the entry disables SNI on its meek dial
     *  (the Cloudflare entry: literal-IP addresses, no SNI
     *  to verify with — it never enters the pair map). */
    fun meekFrontingDisableSniOfEntryJson(json: String): Boolean {
        val key = "\"meekFrontingDisableSNI\""
        val at = json.indexOf(key)
        if (at < 0) return false
        val colon = json.indexOf(':', at + key.length)
        if (colon < 0) return false
        return json.substring(colon + 1).trimStart().startsWith("true")
    }

    /** The SNI hostnames this entry's dial may use, when they
     *  are a FIXED list (meekFrontingAddresses, else the
     *  meekFrontingHost when there is no regex). An entry
     *  whose SNI is regex-generated (Akamai) returns empty —
     *  its gate is [sniMatchesDial]'s regex branch, not a
     *  fixed list. DisableSNI entries return empty too. */
    fun dialSnisOfEntryJson(json: String): List<String> {
        if (meekFrontingDisableSniOfEntryJson(json)) return emptyList()
        val addresses = meekFrontingAddressesOfEntryJson(json)
        if (addresses.isNotEmpty()) return addresses
        if (meekFrontingRegexOfEntryJson(json) != null) return emptyList()
        return meekFrontingHostOfEntryJson(json)?.let { listOf(it) } ?: emptyList()
    }

    /** The gate: [sni] is a hostname THIS entry's dial will
     *  actually use — a member of its addresses list, a match
     *  for its fronting-address regex (Akamai), or its
     *  meekFrontingHost (Bunny). Anything else (including a
     *  merely range-proven SNI) fails — the pair is never
     *  filed. */
    fun sniMatchesDial(sni: String, entryJson: String): Boolean {
        val s = sni.trim()
        if (s.isEmpty() || !PsiphonOptionsPure.isValidSniHost(s)) return false
        if (meekFrontingDisableSniOfEntryJson(entryJson)) return false
        val addresses = meekFrontingAddressesOfEntryJson(entryJson)
        if (addresses.isNotEmpty()) return s in addresses
        val regex = meekFrontingRegexOfEntryJson(entryJson)
        if (regex != null) {
            return try { Regex(regex).matches(s) } catch (_: Exception) { false }
        }
        return meekFrontingHostOfEntryJson(entryJson) == s
    }

    /** The preresolved map for a CDN dial, built ONLY from
     *  verified (ip, SNI) pairs: an IP is filed under an
     *  entry's frontingProviderID only when its pair's SNI
     *  is one the entry's dial will use ([sniMatchesDial]).
     *  The map is keyed by provider ID (MLM's shape) with
     *  single-host CIDRs as values. An IP verified with a
     *  DIFFERENT SNI — or merely range-proven — is never
     *  filed, so the v1.13 poison (a wrong IP under a
     *  provider ID) cannot recur. Empty when nothing
     *  verified — the caller then logs it loudly and the
     *  dial resolves the meek host itself (the v1.22
     *  fallback, never silent). */
    fun verifiedPreresolvedCidrs(
        pairs: List<VerifiedSniPair>,
        entries: List<String>,
    ): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        for (line in entries) {
            val json = decodeServerEntry(line) ?: continue
            val providerId = frontingProviderIdOfEntryJson(json) ?: continue
            for (pair in pairs) {
                if (!sniMatchesDial(pair.sni, json)) continue
                val cidr = if (pair.ip.contains(':')) "${pair.ip}/128" else "${pair.ip}/32"
                val list = out.getOrPut(providerId) { ArrayList() }
                if (cidr !in list) list += cidr
            }
        }
        return out
    }

    /** True when every entry that has a dial SNI has at
     *  least one pair verified with a SNI its dial will
     *  use — the connect path uses this to decide whether
     *  the stored pairs are enough or a fresh verification
     *  pass is due. Entries with no dial SNI (DisableSNI)
     *  are trivially covered. */
    fun pairsCoverDialSnis(pairs: List<VerifiedSniPair>, entries: List<String>): Boolean {
        for (line in entries) {
            val json = decodeServerEntry(line) ?: continue
            if (meekFrontingDisableSniOfEntryJson(json)) continue
            val addresses = meekFrontingAddressesOfEntryJson(json)
            val regex = meekFrontingRegexOfEntryJson(json)
            val host = meekFrontingHostOfEntryJson(json)
            if (addresses.isEmpty() && regex == null && host == null) continue
            if (!pairs.any { sniMatchesDial(it.sni, json) }) return false
        }
        return true
    }

    /** The tunnel protocols a v1.14 method dials (MahsaNG sets, verbatim).
     *  v1.22 CORRECTION: cdn is the documented MahsaNG
     *  fronted set again — it is a REFERENCE set, not a dial
     *  limit: MahsaNG emits NO LimitTunnelProtocols for
     *  auto/cdn_fronting (spec §3), so nothing here is fed
     *  to the library as a limit for cdn. */
    fun protocolsForMethod(method: String): List<String> = when (method.trim().lowercase()) {
        "cdn" -> PROTOCOLS_FRONTED
        "conduit" -> PROTOCOLS_MAHSA_CONDUIT
        else -> PROTOCOLS_MAHSA_NORMAL
    }

    /** The "capabilities" array inside a decoded entry's JSON. */
    fun capabilitiesOfEntryJson(json: String): List<String> {
        val key = "\"capabilities\""
        val at = json.indexOf(key)
        if (at < 0) return emptyList()
        val open = json.indexOf('[', at + key.length)
        if (open < 0) return emptyList()
        val close = json.indexOf(']', open)
        if (close < 0) return emptyList()
        val inner = json.substring(open + 1, close)
        return Regex("\"([^\"]+)\"").findAll(inner).map { it.groupValues[1] }.toList()
    }

    /** v1.19 — the ENTRY capability names a method can dial.
     *  The config's protocol names (protocolsForMethod, the
     *  -OSSH MahsaNG sets) are NOT what the entries carry: the
     *  bundled asset's capabilities are "FRONTED-MEEK" (bare),
     *  "SSH"/"OSSH", "UNFRONTED-MEEK*", "INPROXY-WEBRTC-*" —
     *  no entry carries "FRONTED-MEEK-OSSH" at all, so matching
     *  against protocolsForMethod returned ZERO for cdn in every
     *  region (the pre-dial check was dead on arrival). */
    fun entryCapabilityDialable(method: String, capability: String): Boolean {
        val cap = capability.trim()
        return when (method.trim().lowercase()) {
            "cdn" -> cap.startsWith("FRONTED-MEEK")
            "conduit" -> cap.startsWith("INPROXY-WEBRTC") || cap.startsWith("FRONTED-MEEK")
            else -> cap == "SSH" || cap == "OSSH" || cap.startsWith("UNFRONTED-MEEK")
        }
    }

    /** v1.19 — how many entries in [hexLines] can the library actually
     *  dial for [method] in [region] ("" / "auto" = any region). A
     *  zero here means the dial would loop over an empty iterator
     *  until the timeout (cNBB: DK + fronted-meek = 0, 60 s wedge) —
     *  the caller must fail fast instead of starting the service.
     *  Exact for the list handed in; a remote-list refresh
     *  invalidates the verdict, so the caller runs this against the
     *  same list startTunneling will receive. */
    fun dialableCount(hexLines: List<String>, method: String, region: String): Int {
        val want = region.trim().uppercase()
        var n = 0
        for (line in hexLines) {
            val json = decodeServerEntry(line) ?: continue
            if (want.isNotEmpty() && want != "AUTO") {
                if (regionOfEntryJson(json)?.uppercase() != want) continue
            }
            if (capabilitiesOfEntryJson(json).any { entryCapabilityDialable(method, it) }) n++
        }
        return n
    }

    /** v1.21 — [dialableCount] for a provider-picked CDN dial:
     *  counts only the picked provider's candidates (the list
     *  is filtered first, so a Fastly pick never counts Akamai
     *  entries). A specific pick with a zero here is a VISIBLE
     *  failure, never a fallback — see PsiphonConnect. */
    fun dialableCount(hexLines: List<String>, method: String, region: String, provider: String): Int =
        dialableCount(filterEntriesForDial(hexLines, method, provider), method, region)

    /** v1.19 — the regions [method] can serve from [hexLines]
     *  (dialableCount > 0). Auto-exit resolution must only yield
     *  these; a picked exit outside this set must fall back at
     *  once, never be dialled. */
    fun dialableRegions(hexLines: List<String>, method: String): Set<String> {
        val out = HashSet<String>()
        for (line in hexLines) {
            val json = decodeServerEntry(line) ?: continue
            val region = regionOfEntryJson(json) ?: continue
            if (capabilitiesOfEntryJson(json).any { entryCapabilityDialable(method, it) }) out += region.uppercase()
        }
        return out
    }

    /** v1.21 — [dialableRegions] for a provider-picked CDN dial
     *  (only the picked provider's regions; a Fastly pick
     *  serves CA only in the bundled asset). */
    fun dialableRegions(hexLines: List<String>, method: String, provider: String): Set<String> =
        dialableRegions(filterEntriesForDial(hexLines, method, provider), method)

    /** Region counts for a bundled list (computed at runtime from the asset). */
    fun bundledRegionCounts(hexLines: List<String>): Map<String, Int> {
        val counts = HashMap<String, Int>()
        for (line in hexLines) {
            val json = decodeServerEntry(line) ?: continue
            val region = regionOfEntryJson(json) ?: continue
            counts[region] = (counts[region] ?: 0) + 1
        }
        return counts
    }

    /** One URL-list entry, MLM's base64 encoding (Base64.NO_WRAP). */
    data class UrlEntry(val url: String, val onlyAfterAttempts: Int, val skipVerify: Boolean)

    /** The full remote-list URL set: S3 first, then the 3 fronted mirrors. */
    fun remoteServerListUrls(): List<UrlEntry> {
        val out = ArrayList<UrlEntry>()
        out += UrlEntry(REMOTE_SERVER_LIST_URL, 0, false)
        for (host in REMOTE_SERVER_LIST_MIRROR_HOSTS) {
            out += UrlEntry(
                "https://$host/psiphon/web/iohq-waa4-q4dt/server_list_compressed",
                2, true,
            )
        }
        return out
    }

    /** OSL root URLs — same hosts, /osl path (MLM :78-94). */
    fun oslRootUrls(): List<UrlEntry> {
        val out = ArrayList<UrlEntry>()
        out += UrlEntry("https://s3.amazonaws.com/psiphon/osl", 0, false)
        for (host in REMOTE_SERVER_LIST_MIRROR_HOSTS) {
            out += UrlEntry("https://$host/psiphon/osl", 2, true)
        }
        return out
    }

    /** Base64 (NO_WRAP, padding kept) of ONE URL string — exactly what
     *  MLM's `psiphonUrlList` puts in the "URL" value
     *  (TunnelVpnService.kt:99-110: `Base64.encodeToString(url, NO_WRAP)`
     *  inside a plain `{"URL":…,"OnlyAfterAttempts":…,"SkipVerify":…}`
     *  object). v1.9's version base64-encoded the WHOLE entry JSON —
     *  the wrong shape, which is why it was never wired into the
     *  builder; fixed here to MLM's shape. */
    fun encodeUrlEntry(entry: UrlEntry): String =
        java.util.Base64.getEncoder()
            .encodeToString(entry.url.toByteArray(Charsets.UTF_8))

    /** One transfer-URL list as the JSON array the library reads for
     *  RemoteServerListURLs / ObfuscatedServerListRootURLs (MLM's
     *  shape: an array of {"URL": base64(url), "OnlyAfterAttempts": n,
     *  "SkipVerify": bool} objects). */
    fun transferUrlListJson(entries: List<UrlEntry>): String {
        val sb = StringBuilder()
        sb.append('[')
        for ((i, e) in entries.withIndex()) {
            if (i > 0) sb.append(',')
            sb.append("{\"URL\":\"").append(encodeUrlEntry(e))
                .append("\",\"OnlyAfterAttempts\":").append(e.onlyAfterAttempts)
                .append(",\"SkipVerify\":").append(e.skipVerify).append('}')
        }
        sb.append(']')
        return sb.toString()
    }

    /** v1.14: a Psiphon run's upstream is ALWAYS the WARP leg —
     *  "socks5://127.0.0.1:<port>". True only for that shape.
     *  v1.21: a blank upstream is a legitimate DIRECT dial
     *  (method cdn / conduit — no WARP leg, no upstream proxy),
     *  NOT a programming error any more. [isDirectDialUpstream]
     *  names that shape; the builders require blank-or-chained
     *  AND consistent with the method (direct = chained,
     *  cdn/conduit = blank). */
    fun isChainedUpstream(upstreamProxyUrl: String): Boolean {
        val u = upstreamProxyUrl.trim()
        if (!u.startsWith("socks5://127.0.0.1:")) return false
        val port = u.removePrefix("socks5://127.0.0.1:").trim()
        return port.toIntOrNull()?.let { it in 1..65535 } == true
    }

    /** v1.21 — true when [upstreamProxyUrl] is a direct dial
     *  (blank): no WARP leg, the Psiphon dial goes straight to
     *  the fronting CDN. Only cdn / conduit may use it. */
    fun isDirectDialUpstream(upstreamProxyUrl: String): Boolean =
        upstreamProxyUrl.isBlank()

    /** v1.21 — the upstream a method must dial with: the WARP
     *  leg for direct, blank (direct dial) for cdn / conduit. */
    fun upstreamForMethod(method: String, warpLegSocks: String): String =
        if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_DIRECT) {
            "socks5://$warpLegSocks"
        } else ""

    /**
     * Optimized-mode pool size — v1.17 item 8(a). The pool-size raise
     * used to live as a string replace on the BUILT JSON in the Android
     * side (PsiphonConfig); it is now this pure function so the JVM
     * suite can PROVE it: optimized=true yields
     * "ConnectionWorkerPoolSize":16, false yields 12. [poolSize] is the
     * size to write; the builder emits CONNECTION_WORKER_POOL_SIZE (12)
     * and the Android side applies 16 through this function when the
     * optimized-mode toggle is on.
     */
    fun applyPoolSize(json: String, poolSize: Int): String =
        json.replace(
            "\"ConnectionWorkerPoolSize\":$CONNECTION_WORKER_POOL_SIZE",
            "\"ConnectionWorkerPoolSize\":$poolSize"
        )

    /** Optimized-mode pool size (16); the default is [CONNECTION_WORKER_POOL_SIZE] (12). */
    const val OPTIMIZED_WORKER_POOL_SIZE = 16

    /**
     * Tactics decision per dial method — v1.17 item 6(b).
     *
     * The wtRy log PROVED the tunnel goes direct when CDN fronting is
     * picked (CandidateServers limitTunnelProtocols = the full
     * 15-protocol set; winners plain OSSH port 53 / SSH port 22;
     * firstFrontedMeekCandidate: -1 throughout). Root cause, proven
     * against psiphon-tunnel-core rev cd31fecf7b: our config DOES seed
     * LimitTunnelProtocols (config.go:2524 makeConfigParameters), but
     * the controller reads limits from Parameters AFTER waiting for
     * tactics (controller.go:2458-2460), and Parameters.Set applies
     * defaults -> config -> tactics with LATER winning (parameters.go
     * Set; getAppliedValue iterates last-to-first; config.go:2167-2184
     * SetParameters appends tactics last). The server's tactics
     * override our limit — proven by the log's
     * initialLimitTunnelProtocols = 4 INPROXY protocols, a value we
     * NEVER set (our config sets no InitialLimitTunnelProtocols; the
     * default is empty). The only lever that restores our own ordering
     * is DisableTactics (config.go:377-379; controller.go:144, 2392
     * gates the tactics flow on it) — the same lever the MLM reference
     * uses (TunnelVpnService.kt:287/313/2597, comment at 2577).
     *
     *   direct  -> DisableTactics=true (no initial limit needed: the
     *              protocol set is already direct-only).
     *   cdn     -> v1.23 CORRECTION (Q7Hf device log, 2026-12-06):
     *              DisableTactics=true AGAIN (the v1.21 shape).
     *              v1.22 set it false (MahsaNG shape) and the
     *              tactics fetch hung on EVERY attempt on his
     *              network — "tactics request failed ...
     *              DialMeek ... context canceled" at every stop
     *              (Q7Hf L79-80, L263-264, L414-415, L640-641) —
     *              the fetch is itself a meek dial that never
     *              completes there, and the datastore holds no
     *              cached tactics (fresh: filesize 64.0K,
     *              txcount 9). No initial limit: the provider
     *              is enforced by the entry filter, not by a
     *              limit the server's tactics could override.
     *   conduit -> DisableTactics=false (tactics MUST stay ON: the
     *              in-proxy broker specs arrive via tactics, and
     *              without them the peer-relay rung cannot dial at
     *              all).
     */
    data class TacticsSettings(
        val disableTactics: Boolean,
        val initialLimitProtocols: List<String>,
        val initialLimitCandidateCount: Int
    )

    fun tacticsForMethod(method: String): TacticsSettings = when (PsiphonMethodsPure.sanitizeMethod(method)) {
        // v1.23 CORRECTION: cdn disables tactics again (the
        // v1.21 shape — the Q7Hf log proves the tactics fetch
        // hangs on this network; skipping it is the only
        // shape that can dial). Direct keeps its
        // DisableTactics=true; conduit keeps tactics ON.
        PsiphonMethodsPure.METHOD_CDN -> TacticsSettings(true, emptyList(), 0)
        PsiphonMethodsPure.METHOD_CONDUIT -> TacticsSettings(false, emptyList(), 0)
        else -> TacticsSettings(true, emptyList(), 0)
    }

    /**
     * v1.39 (B6) — the establish timeout a method's config carries.
     * MahsaNG sets EstablishTunnelTimeoutSeconds = 0 unconditionally
     * ("Don't set a timeout - keep trying", PsiphonVpnService.kt:645-650);
     * freeport sets 0 for cdn too. The old v1.22 rule kept 120 for
     * non-cdn — removed: our own bounds are the per-entry slices,
     * the method timeout (240 s cdn) and the main-process
     * CONNECT_TIMEOUT_MS cap, like freeport's outer budgets. The
     * [fallback] is kept for signature compatibility only.
     */
    fun establishTimeoutSecondsForMethod(method: String, fallback: Int): Int = 0

    /**
     * v1.24 (Bug 1, NQ67) — the ISOLATED datastore suffix for a
     * dial. WHY: the library's iterator loads the ENTIRE
     * persistent datastore (psiphon/dataStore.go reset(): all
     * keys in datastoreServerEntriesBucket, no provider filter,
     * no source filter) and adds ~10 replay candidates from it
     * plus 1–2 discovery entries — NONE provider-filtered. Our
     * side filtered correctly every time (Bunny pick: "1 server
     * entries loaded (CDN provider Bunny filter: 475 -> 1)"),
     * but the iterator still dialled Akamai winners from the
     * datastore (attempt 2: iterator "entries 12", replay 10,
     * winner Akamai; attempt 5: iterator "entries 14", winner
     * Akamai even with Bunny moved-to-front as candidate 0).
     * Setting ReplayCandidateCount to 0 does NOT remove entries
     * from the iterator (it only gates replay-dial-param USE
     * and prioritisation — controller.go:2084, dataStore.go
     * reset) — so the fix is a datastore that can only ever
     * hold this provider's entries: a specific-provider CDN
     * dial gets its OWN DataRootDirectory (filesDir /
     * psiphon_data_cdn_<provider>), wiped fresh before every
     * dial by the main process ([PsiphonConfig.
     * prepareIsolatedDataRoot]). The passed entries ARE that
     * provider's full filtered set, so nothing is lost.
     * v1.27: EVERY cdn pick (auto too) is isolated; direct /
     * conduit share the datastore —
     * a mixed set is CORRECT there. Null = shared.
     * The data root is a pure function of (method, provider)
     * — main process and service derive the SAME dir from
     * the same inputs (pinned in TestV124Model).
     */
    fun isolatedDataRootSuffix(method: String, provider: String): String? {
        if (PsiphonMethodsPure.sanitizeMethod(method) != PsiphonMethodsPure.METHOD_CDN) return null
        return when (PsiphonMethodsPure.sanitizeCdnProvider(provider)) {
            PsiphonMethodsPure.CDN_AKAMAI -> "cdn_akamai"
            PsiphonMethodsPure.CDN_FASTLY -> "cdn_fastly"
            PsiphonMethodsPure.CDN_BUNNY -> "cdn_bunny"
            // v1.26 (CDN-edge bug, log rdbx): the "CDN edge IPs"
            // pick shared psiphon_data, so the library iterator
            // loaded ALL 477 datastore entries ("ServerEntryIterator
            // .reset: entries 477", limitTunnelProtocols []) and
            // dialled OSSH / QUIC / TLS / unfronted meek from them,
            // plus the RSL/DSL fetchers ran — the dial either timed
            // out or won on an Akamai datastore entry. The edge pick
            // now gets its own isolated datastore holding only the
            // passed fronted-meek entries (and the fetchers OFF).
            PsiphonMethodsPure.CDN_EDGE -> "cdn_edge"
            // v1.27 (item 5, log PD3y 00:01:29 + 00:22:31): the
            // «خودکار» (auto) pick was the LAST cdn pick on the
            // shared psiphon_data — the iterator loaded all 476
            // datastore entries ("ServerEntryIterator.reset:
            // entries 476", limitTunnelProtocols []) and dialled
            // OSSH / SSH / QUIC / TLS on ports 22 / 53 / 554 …
            // instead of the 12 fronted entries we passed; every
            // dial failed (60 s timeout) or "connected" on a
            // direct protocol that carried no traffic. Auto now
            // gets its own isolated datastore too, so EVERY cdn
            // pick is isolated (and its RSL/DSL fetchers off).
            PsiphonMethodsPure.CDN_AUTO -> "cdn_auto"
            else -> "cdn_auto"
        }
    }

    /** v1.27 (item 5) — the protocol limit a dial sends: EVERY
     *  cdn pick (auto, Akamai, Fastly, Bunny, edge) is
     *  fronted-meek ONLY. The fronted entries ALSO carry
     *  OSSH / SSH / QUIC capabilities; without this limit the
     *  library dials their direct IPs (blocked here — PD3y). The
     *  v1.26 rule applied it to the edge pick only. Tactics are
     *  disabled for cdn, so nothing overrides the limit.
     *  Non-cdn methods: null = keep the method's own limit.
     *  v1.39 (A #6): the user may uncheck a protocol (MahsaNG
     *  lets them); the 2-arg overload takes the enabled subset
     *  (default = all three — the old value). */
    fun cdnLimitProtocols(method: String): List<String>? =
        cdnLimitProtocols(method, CdnProtocolPure.ALL)

    fun cdnLimitProtocols(method: String, enabledProtocols: List<String>): List<String>? =
        if (PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_CDN)
            CdnProtocolPure.limitProtocols(enabledProtocols) else null

    /** v1.27 (items 2–4) — the dial-speed knobs a method's config
     *  carries (all real 2.0.39 Config fields — .v117-go-src
     *  config.go:214/262/267/1334). Defaults made every dial slow:
     *  TunnelConnectTimeout 20 s × a RANDOM NetworkLatencyMultiplier
     *  in [1, 3] (parameters.go:630-641) = up to 60 s per dead
     *  candidate (PD3y: candidates sat 21–27 s before "context
     *  deadline exceeded"); a 2 s pause between establish rounds;
     *  a 1–3 s head start for the affinity server while the other
     *  workers wait. Conduit keeps the library defaults (in-proxy
     *  broker rounds are slow by design). */
    data class DialSpeed(
        val tunnelConnectTimeoutSeconds: Int?,
        val networkLatencyMultiplier: Double?,
        val establishPausePeriodSeconds: Int?,
        val affinityGracePeriodMs: Int?,
    )

    const val FAST_TUNNEL_CONNECT_TIMEOUT_SECONDS = 15
    const val FAST_NETWORK_LATENCY_MULTIPLIER = 1.0
    const val FAST_ESTABLISH_PAUSE_SECONDS = 1
    const val FAST_AFFINITY_GRACE_MS = 300

    fun dialSpeedForMethod(method: String): DialSpeed = when (PsiphonMethodsPure.sanitizeMethod(method)) {
        PsiphonMethodsPure.METHOD_CDN, PsiphonMethodsPure.METHOD_DIRECT -> DialSpeed(
            FAST_TUNNEL_CONNECT_TIMEOUT_SECONDS, FAST_NETWORK_LATENCY_MULTIPLIER,
            FAST_ESTABLISH_PAUSE_SECONDS, FAST_AFFINITY_GRACE_MS)
        else -> DialSpeed(null, null, null, null)
    }

    /** v1.26 — the CDN-edge pick dials ONLY the user's own
     *  CDN edge IPs: the verified (IP, SNI) pairs are kept only
     *  when the IP is in the edge-IP store. Live-DNS answers
     *  (e.g. a600.b.akamai.net -> 23.53.41.240 in rdbx) that are
     *  not in the store never reach the edge dial's map. */
    fun edgeScopedPairs(pairs: List<VerifiedSniPair>, edgeIps: Collection<String>): List<VerifiedSniPair> {
        val allowed = edgeIps.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (allowed.isEmpty()) return emptyList()
        return pairs.filter { it.ip.trim() in allowed }
    }

    /** v1.26 — the provider IDs (keys) of the preresolved map
     *  inside a built config JSON
     *  ("DNSResolverPreresolvedIPAddressCIDRs":{"ID":[..],..}).
     *  Empty when the config carries no map. Pure (no org.json),
     *  so the main process and :psiphon derive the same set. */
    fun preresolvedProviderKeys(json: String): Set<String> {
        val key = "\"DNSResolverPreresolvedIPAddressCIDRs\":{"
        val at = json.indexOf(key)
        if (at < 0) return emptySet()
        val start = at + key.length
        // The map's values are arrays of CIDR strings (no braces),
        // so the first '}' after the opening brace closes it.
        val end = json.indexOf('}', start)
        if (end < 0) return emptySet()
        val body = json.substring(start, end)
        return Regex("\"([0-9A-Fa-f]{16})\"\\s*:").findAll(body)
            .map { it.groupValues[1].uppercase() }.toSet()
    }

    /** v1.45 (Fix 1): the "TargetServerEntry" value of a built
     *  config JSON (the winner's entry hex on a direct dial),
     *  or null when the config carries none. The :psiphon
     *  service reads it back to dial ONLY that entry. */
    fun targetServerEntryOf(json: String): String? =
        jsonStringField(json, "TargetServerEntry")?.takeIf { it.isNotBlank() }

    /** v1.26 — the CDN-edge dial's entries: only entries whose
     *  frontingProviderID has edge IPs in the preresolved map.
     *  An entry with no map key would make the library resolve
     *  its meek host over live DNS — the silent "fall to Akamai
     *  fronting" of rdbx — so it is not dialled at all. */
    fun restrictToMappedProviders(entries: List<String>, providerKeys: Set<String>): List<String> {
        if (providerKeys.isEmpty()) return emptyList()
        val keys = providerKeys.map { it.uppercase() }.toSet()
        return entries.filter { line ->
            val json = decodeServerEntry(line) ?: return@filter false
            frontingProviderIdOfEntryJson(json)?.uppercase() in keys
        }
    }

    /**
     * v1.22 — replace the TargetServerEntry value in an
     * already-built config JSON with [hexLine] (one whole
     * hex entry line, exactly as [filterEntriesForDial]
     * returns it), or insert the field before the final `}`
     * when the config has none. Everything else stays
     * byte-identical — the service swaps ONLY the target
     * between sequential attempts (the Intent config is
     * authoritative per v1.19 BUG-18; it is never rebuilt
     * from :psiphon prefs). The value is a verbatim asset
     * line: the library hex-decodes it (config.go:710-718)
     * and the iterator then yields that single entry and
     * nothing else — the ONE real constraint the library
     * offers (there is no list/subset knob in Config).
     */
    fun replaceTargetServerEntry(json: String, hexLine: String): String {
        val hex = hexLine.trim()
        if (hex.isEmpty()) return json
        val key = "\"TargetServerEntry\":\""
        val at = json.indexOf(key)
        if (at >= 0) {
            val valueStart = at + key.length
            val valueEnd = json.indexOf('"', valueStart)
            if (valueEnd < 0) return json
            return json.substring(0, valueStart) + hex + json.substring(valueEnd)
        }
        if (!json.endsWith("}")) return json
        return json.dropLast(1) + ",\"TargetServerEntry\":\"$hex\"}"
    }

    /**
     * The Psiphon config JSON. Every field emitted here exists in
     * psiphon-tunnel-core 2.0.39's Config struct (verified in the real
     * config.go, buildRev cd31fecf7b — see v1.13-build-record.md §1).
     * Fields the old core versions had but 2.0.39 dropped are NOT
     * emitted: DataDirectory (live: DataRootDirectory), the meek SNI
     * pair (the library takes fronting info from each server entry,
     * never from a global config SNI — the scanner's SNI values drive
     * only its TLS verification), AggressiveEstablishment, and
     * InproxyEnabled (inproxy is governed by LimitTunnelProtocols +
     * InproxyAllowClient). [dataRootDirectory] is filesDir/psiphon_data
     * (MahsaNG's path — mkdirs'd by the Android side); [egressRegion]
     * "" = auto; [upstreamProxyUrl] is "socks5://127.0.0.1:<port>"
     * for a DIRECT-method run (the WARP leg) and BLANK for a
     * cdn / conduit run (v1.21: those dial direct — no leg, and
     * the key is omitted when blank, see below). A blank upstream
     * for direct, or a chained upstream for cdn/conduit, is a
     * programming error (the Android builders require it).
     * [limitProtocols] null = no limit; [tunnelProtocol] "" = auto.
     * [disableTactics] / [initialLimitProtocols] /
     * [initialLimitCandidateCount] are the v1.17 item 6(b) tactics
     * lever — see [tacticsForMethod]: direct disables tactics;
     * cdn disables tactics too since v1.23 (the v1.21 shape —
     * the Q7Hf log proves the tactics fetch hangs on this
     * network); conduit keeps tactics ON. Defaults off (no
     * DisableTactics, no initial limit) so old callers are
     * unchanged.
     * [targetServerEntry] (v1.22): one whole hex entry line,
     * emitted as "TargetServerEntry" ONLY when non-blank —
     * the library then dials that single entry and nothing
     * else (config.go:710-718). Blank = the field is omitted
     * entirely (direct / conduit never set it).
     * [disableRemoteServerListFetcher] / [disableDslFetcher]
     * (v1.24 Bug 1): emitted ONLY when true — the isolated
     * datastore must stay same-provider. The library's RSL
     * fetcher RUNS on every start (controller.go:486-498) and
     * stores fetched entries (remoteServerList.go:112,403);
     * on an unfiltered network it would leak all-provider
     * entries into round 2+ (the iterator re-reads the
     * bucket). The DSL fetcher adds entries too (dsl.go
     * runUntunneledDSLFetcher, controller.go:2023,505).
     * The switches are config.go:425-427 and :826-829.
     * The shared config stays byte-identical to v1.23
     * (both default false, fields omitted).
     */
    fun buildConfigJson(
        dataRootDirectory: String,
        localSocksPort: Int = DEFAULT_LOCAL_PORT,
        egressRegion: String = "",
        upstreamProxyUrl: String = "",
        limitProtocols: List<String>? = null,
        tunnelProtocol: String = "",
        establishTimeoutSeconds: Int = ESTABLISH_TUNNEL_TIMEOUT_SECONDS,
        lanSharing: Boolean = false,
        localHttpProxyPort: Int = DEFAULT_LOCAL_PORT + HTTP_PROXY_PORT_OFFSET,
        inproxyAllowClient: Boolean = true,
        preresolvedCidrs: Map<String, List<String>> = emptyMap(),
        splitTunnelRegions: List<String> = emptyList(),
        disableTactics: Boolean = false,
        initialLimitProtocols: List<String>? = null,
        initialLimitCandidateCount: Int = 0,
        targetServerEntry: String = "",
        disableRemoteServerListFetcher: Boolean = false,
        disableDslFetcher: Boolean = false,
        dialSpeed: DialSpeed? = null,
        // v1.39 (G/B9): DisableReplay for the cdn dial — the
        // 0-byte demotion must bite: BA26 re-dialled 151.101.130.107
        // seconds after demoting it because the library's iterator
        // held ~10 unfiltered replay candidates (isReplay:true).
        // ReplayCandidateCount=0 does NOT remove entries from the
        // iterator (controller.go:2084) — DisableReplay is the real
        // Config field (config.go:2111-2115): persisted dial
        // parameters are ignored. The pure side (DemotionBitePure)
        // also filters the candidate list handed to this dial.
        disableReplay: Boolean = false,
        // v1.39 (A #13): LimitTLSProfiles — null = omit the field
        // (auto/random, the library default); a named profile emits
        // a 1-element limit (SniPinPure.limitTlsProfiles).
        limitTlsProfiles: List<String>? = null,
        // v1.40 (#2b): the SNI pin — the user's SNI for a single
        // named provider, or null = no pin (unset / auto / edge).
        // When non-null the three stock hostname-transform keys
        // are emitted (SniTransformPure): probability 1.0 on both
        // flips + one regex that generates EXACTLY this hostname.
        // The library then sends it as the wire TLS SNI on every
        // fronted-meek TLS/QUIC dial in this config. The entry
        // is NOT rewritten (signed — see SniPinPure).
        sniPin: String? = null,
    ): String {
        val sb = StringBuilder()
        sb.append('{')
        fun str(k: String, v: String) { sb.append('"').append(k).append("\":\"").append(v).append("\",") }
        fun num(k: String, v: Number) { sb.append('"').append(k).append("\":").append(v).append(',') }
        fun bool(k: String, v: Boolean) { sb.append('"').append(k).append("\":").append(v).append(',') }
        str("PropagationChannelId", PROPAGATION_CHANNEL_ID)
        str("SponsorId", SPONSOR_ID)
        str("EgressRegion", egressRegion)
        // v1.22: TargetServerEntry — emitted ONLY when
        // non-blank. The library then dials that single entry
        // and nothing else (config.go:710-718); blank means
        // the field is omitted entirely.
        if (targetServerEntry.isNotBlank()) str("TargetServerEntry", targetServerEntry)
        num("EstablishTunnelTimeoutSeconds", establishTimeoutSeconds)
        str("DataRootDirectory", dataRootDirectory)
        str("ClientVersion", CLIENT_VERSION)
        str("TunnelProtocol", tunnelProtocol)
        num("LocalSocksProxyPort", localSocksPort)
        str("RemoteServerListSignaturePublicKey", REMOTE_SERVER_LIST_SIGNATURE_PUBLIC_KEY)
        str("ServerEntrySignaturePublicKey", SERVER_ENTRY_SIGNATURE_PUBLIC_KEY)
        str("ExchangeObfuscationKey", EXCHANGE_OBFUSCATION_KEY)
        // v1.13: the remote list + OSL roots MLM emits (and we never
        // did — the helpers existed but were never called). The
        // signature key above is what Commit() requires when the URLs
        // are set; without the URLs the library runs forever on the
        // 493 bundled entries and never refreshes.
        sb.append("\"RemoteServerListURLs\":")
        sb.append(transferUrlListJson(remoteServerListUrls()))
        sb.append(',')
        sb.append("\"ObfuscatedServerListRootURLs\":")
        sb.append(transferUrlListJson(oslRootUrls()))
        sb.append(',')
        bool("EmitBytesTransferred", EMIT_BYTES_TRANSFERRED)
        str("DeviceRegion", DEVICE_REGION)
        num("ConnectionWorkerPoolSize", CONNECTION_WORKER_POOL_SIZE)
        bool("EmitDiagnosticNotices", EMIT_DIAGNOSTIC_NOTICES)
        bool("EmitDiagnosticNetworkParameters", EMIT_DIAGNOSTIC_NETWORK_PARAMETERS)
        bool("EmitServerAlerts", EMIT_SERVER_ALERTS)
        // DNS: Asha's 7 preferred servers (probability 0.85, attempts
        // 2, request timeout 2000 ms) under the REAL 2.0.39 field
        // names — the v1.9 names (DNSResolverAlternateServerProbability
        // / DNSResolverAlternateServerAttempts) do not exist in the
        // Config struct, so the values never applied and the library
        // used its defaults (prefer probability 0.0 = never prefer).
        // Plus MahsaNG's 4-server FALLBACK list, which we never set.
        sb.append("\"DNSResolverPreferredAlternateServers\":[")
        sb.append(DNS_SERVERS.joinToString(",") { "\"$it\"" })
        sb.append("],")
        sb.append("\"DNSResolverAlternateServers\":[")
        sb.append(DNS_FALLBACK_SERVERS.joinToString(",") { "\"$it\"" })
        sb.append("],")
        num("DNSResolverPreferAlternateServerProbability", DNS_PROBABILITY)
        num("DNSResolverAttemptsPerServer", DNS_ATTEMPTS)
        num("DNSResolverAttemptsPerPreferredServer", DNS_ATTEMPTS)
        num("DNSResolverRequestTimeoutMilliseconds", DNS_REQUEST_TIMEOUT_MS)
        if (upstreamProxyUrl.isNotBlank()) str("UpstreamProxyURL", upstreamProxyUrl)
        if (limitProtocols != null) {
            sb.append("\"LimitTunnelProtocols\":[")
            sb.append(limitProtocols.joinToString(",") { "\"$it\"" })
            sb.append("],")
        }
        // v1.17 item 6(b): DisableTactics + the CDN initial fronted
        // limit — emitted only when asked for (see tacticsForMethod).
        // DisableTactics is the only lever that stops the server's
        // tactics from overriding our LimitTunnelProtocols.
        if (disableTactics) bool("DisableTactics", true)
        // v1.24 Bug 1: the isolated datastore stays
        // same-provider — no RSL / DSL fetch may add
        // other providers' entries into it (see the
        // KDoc on the parameters above). Emitted only
        // when true; the shared config omits both.
        if (disableRemoteServerListFetcher) bool("DisableRemoteServerListFetcher", true)
        if (disableDslFetcher) bool("DisableDSLFetcher", true)
        // v1.39 (G/B9): DisableReplay (see the parameter KDoc) and
        // LimitTLSProfiles (auto = omitted, see SniPinPure).
        if (disableReplay) bool("DisableReplay", true)
        if (limitTlsProfiles != null && limitTlsProfiles.isNotEmpty()) {
            sb.append("\"LimitTLSProfiles\":[")
            sb.append(limitTlsProfiles.joinToString(",") { "\"$it\"" })
            sb.append("],")
        }
        // v1.40 (#2b): the SNI pin — the three stock
        // hostname-transform keys (SniTransformPure). Emitted
        // only when a pin was computed for this dial (a single
        // named provider with a valid user SNI); null = omitted,
        // and the library generates a random fronting name as
        // before.
        if (sniPin != null && sniPin.trim().isNotEmpty()) {
            num(SniTransformPure.KEY_TRANSFORM_PROBABILITY, SniTransformPure.TRANSFORM_PROBABILITY)
            num(SniTransformPure.KEY_CUSTOM_HOSTNAME_PROBABILITY, SniTransformPure.CUSTOM_HOSTNAME_PROBABILITY)
            sb.append("\"${SniTransformPure.KEY_CUSTOM_HOSTNAME_REGEXES}\":[")
            sb.append(SniTransformPure.jsonRegexes(sniPin).joinToString(",") { "\"$it\"" })
            sb.append("],")
        }
        // v1.27 (items 2–4): the dial-speed knobs — emitted only
        // when set (see dialSpeedForMethod); null = library default.
        if (dialSpeed != null) {
            dialSpeed.tunnelConnectTimeoutSeconds?.let { num("TunnelConnectTimeoutSeconds", it) }
            dialSpeed.networkLatencyMultiplier?.let { num("NetworkLatencyMultiplier", it) }
            dialSpeed.establishPausePeriodSeconds?.let { num("EstablishTunnelPausePeriodSeconds", it) }
            dialSpeed.affinityGracePeriodMs?.let { num("EstablishTunnelServerAffinityGracePeriodMilliseconds", it) }
        }
        if (initialLimitProtocols != null && initialLimitProtocols.isNotEmpty() && initialLimitCandidateCount > 0) {
            sb.append("\"InitialLimitTunnelProtocols\":[")
            sb.append(initialLimitProtocols.joinToString(",") { "\"$it\"" })
            sb.append("],")
            num("InitialLimitTunnelProtocolsCandidateCount", initialLimitCandidateCount)
        }
        if (lanSharing) {
            str("ListenInterface", "any")
            num("LocalHttpProxyPort", localHttpProxyPort)
        }
        bool("InproxyAllowClient", inproxyAllowClient)
        if (splitTunnelRegions.isNotEmpty()) {
            sb.append("\"SplitTunnelRegions\":[")
            sb.append(splitTunnelRegions.joinToString(",") { "\"$it\"" })
            sb.append("],")
        }
        if (preresolvedCidrs.isNotEmpty()) {
            sb.append("\"DNSResolverPreresolvedIPAddressCIDRs\":{")
            var first = true
            for ((provider, cidrs) in preresolvedCidrs) {
                if (!first) sb.append(',')
                first = false
                sb.append('"').append(provider).append("\":[")
                sb.append(cidrs.joinToString(",") { "\"$it\"" })
                sb.append(']')
            }
            sb.append("},")
        }
        // Drop the trailing comma, close.
        if (sb.endsWith(",")) sb.setLength(sb.length - 1)
        sb.append('}')
        return sb.toString()
    }
}
