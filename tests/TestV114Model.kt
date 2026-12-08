package com.renamer

import java.io.File

/** freenet2026(2) — v1.14 CONNECTION MODEL + PSIPHON METHODS pins (jvmV114).
 *
 * Pure JVM, no Android: PsiphonMethodsPure + PsiphonOptionsPure +
 * PsiphonConfigPure + PsiphonAutoScannerPure + PsiphonRegions +
 * CdnPools compile for real and run; everything Android-bound
 * (SimpleConnect, PsiphonConnect, PsiphonConfig, PsiphonVpnService,
 * the activities) is pinned by exact anchors in the live tree, the
 * FreeNet-suite way. No network use (the TLS verifier is injected
 * as a fake wherever a pin needs it). Expect 0 FAIL.
 *
 * What it pins:
 *  - Psiphon methods are EXACTLY three (direct / cdn / conduit);
 *    the 7-method ladder (A/E/D/C/P/X) and its settings mapping
 *    are gone — no dead options left;
 *  - the 24 settings options partition across the three methods
 *    (11 direct / 12 cdn / 1 conduit), disjoint, union == all;
 *  - per-method timeouts (45 / 60 / 90 s) + the 8 s watchdog grace;
 *  - per-method protocol limits are MahsaNG's sets verbatim
 *    (direct = normal incl. QUIC-OSSH; cdn = fronted-meek only;
 *    conduit = MahsaNG's exact 6 INPROXY-WEBRTC-* protocols);
 *  - the config JSON carries the method's limits and requires a
 *    chained upstream (socks5://127.0.0.1:<port>) — a blank
 *    upstream is never a standalone dial any more;
 *  - the preresolved-CIDR map is provider-scoped (akamai-only /
 *    fastly-only / bunny-empty / auto-both) and range-proven
 *    (Cloudflare / unknown IPs never enter it);
 *  - the CDN auto-pick is the fastest verified CDN provider;
 *  - the provider-scoped candidate pools scan only their own
 *    provider's family;
 *  - the WARP-leg gateway rotation marks a failed gateway bad
 *    and never re-offers it (the PfbW lesson);
 *  - ZERO reachable standalone Psiphon (no `chained=false`, no
 *    Psiphon config built with a blank upstream, no RUNG_*
 *    references left) and ZERO Lantern references in the owned
 *    files;
 *  - the home model wiring exists (firstRunState / connectHome /
 *    resolveHomePlan / home_method + home_exit prefs) and the
 *    first-run scan is the synchronous, VPN-off-only one.
 *
 * NOTE on resolveHomePlan: it lives in SimpleConnect (Android),
 * so it is pinned by source-grep, not execution — the plan
 * table (warp+normal → plain WARP, warp+country → chain,
 * psiphon → chain, auto → auto race) is asserted as exact
 * substrings of the function body.
 *
 * Run: kotlinc the six pure files + this file, then
 *   java -Djvm.src=<tree> -cp <jar> com.renamer.TestV114Model
 */
object TestV114Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    private fun codeLines(text: String): List<String> =
        text.lines().filter { l ->
            val s = l.trim()
            !s.startsWith("//") && !s.startsWith("*") && !s.startsWith("/*")
        }

    /** The owned files (the task's ownership list). */
    private val OWNED = listOf(
        "src/com/renamer/SimpleConnect.kt",
        "src/com/renamer/PsiphonConnect.kt",
        "src/com/renamer/PsiphonConfig.kt",
        "src/com/renamer/PsiphonConfigPure.kt",
        "src/com/renamer/PsiphonMethodsPure.kt",
        "src/com/renamer/PsiphonOptionsPure.kt",
        "src/com/renamer/PsiphonOptions.kt",
        "src/com/renamer/PsiphonAutoScannerPure.kt",
        "src/com/renamer/PsiphonAutoScanner.kt",
        "src/com/renamer/PsiphonVpnService.kt",
        "src/com/renamer/CdnPools.kt",
        "src/com/renamer/WarpFree.kt",
        "src/com/renamer/PsiphonRegions.kt",
    )

    private fun ownedCode(): String =
        OWNED.joinToString("\n") { rel -> codeLines(read(rel)).joinToString("\n") }

    @JvmStatic
    fun main(args: Array<String>) {
        // ---------- 1. methods: exactly three ----------
        check("methods are exactly direct/cdn/conduit",
            PsiphonMethodsPure.ALL_METHODS == listOf("direct", "cdn", "conduit"))
        check("method constants are direct/cdn/conduit",
            PsiphonMethodsPure.METHOD_DIRECT == "direct" &&
                PsiphonMethodsPure.METHOD_CDN == "cdn" &&
                PsiphonMethodsPure.METHOD_CONDUIT == "conduit")
        // v1.21 (user order 2026-12-06 ~13:19): Bunny is BACK
        // as a real provider — the map-strip that forced its
        // v1.19 removal is fixed, and the dial enforces the pick
        // (zero Bunny-fronted entries in the bundled list, so a
        // Bunny pick fails visibly instead of falling back).
        check("CDN providers are auto/akamai/fastly/bunny/cdnedge (v1.21: Bunny restored)",
            PsiphonMethodsPure.ALL_CDN_PROVIDERS ==
                listOf("auto", "akamai", "fastly", "bunny", "cdnedge"))
        check("unknown method sanitizes to direct",
            PsiphonMethodsPure.sanitizeMethod("ladder") == "direct" &&
                PsiphonMethodsPure.sanitizeMethod("") == "direct" &&
                PsiphonMethodsPure.sanitizeMethod("CDN") == "cdn")
        check("unknown CDN provider sanitizes to auto; Bunny is a real provider again (v1.21)",
            PsiphonMethodsPure.sanitizeCdnProvider("cloudflare") == "auto" &&
                PsiphonMethodsPure.sanitizeCdnProvider("BUNNY") == "bunny")

        // ---------- 2. options partition (23, disjoint, sizes 11/11/1) ----------
        // v1.16 (item 10): the clean-IP-providers key is gone
        // (row + popup deleted at the user's order), so the
        // partition is 11/11/1 over 23 keys, not 11/12/1 over 24.
        // v1.39 (A #6/#13): the CDN-protocol + TLS-profile keys
        // join the cdn list, so the partition is 8/13/0 over 21.
        val direct = PsiphonMethodsPure.optionsForMethod("direct")
        val cdn = PsiphonMethodsPure.optionsForMethod("cdn")
        val conduit = PsiphonMethodsPure.optionsForMethod("conduit")
        check("options partition sizes are 8/13/0 (UPDATED for v1.39: the CDN-protocol + TLS-profile keys join cdn; v1.19: server-affinity, country-benchmark, pairing-link + the dual egress row deleted)",
            direct.size == 8 && cdn.size == 13 && conduit.size == 0)
        check("options partition union is all 21 option keys (UPDATED for v1.39)",
            (direct + cdn + conduit).toSet() == PsiphonMethodsPure.ALL_OPTION_KEYS.toSet() &&
                PsiphonMethodsPure.ALL_OPTION_KEYS.size == 21)
        check("options partition is disjoint (each option in exactly one method)",
            (direct + cdn + conduit).size == (direct + cdn + conduit).toSet().size)
        check("conduit options are empty (v1.19: pairing-link row deleted, audit BUG-44)",
            conduit.isEmpty())
        check("unknown method shows the direct options",
            PsiphonMethodsPure.optionsForMethod("bogus") == direct)

        // ---------- 3. timeouts + watchdog ----------
        // v1.22 CORRECTION: cdn 60 → 240 s (MahsaNG never times
        // out — EstablishTunnelTimeoutSeconds=0 — and ours died
        // at exactly 60 s while still iterating; 240 s covers
        // the full 11-candidate auto list: 11×20 + 10×1.2 s
        // restart pauses = 232 < 240).
        check("method timeouts are 45/240/90",
            PsiphonMethodsPure.methodTimeoutSeconds("direct") == 45 &&
                PsiphonMethodsPure.methodTimeoutSeconds("cdn") == 240 &&
                PsiphonMethodsPure.methodTimeoutSeconds("conduit") == 90)
        check("watchdog is timeout + 8s for every method",
            PsiphonMethodsPure.watchdogSeconds("direct") == 53 &&
                PsiphonMethodsPure.watchdogSeconds("cdn") == 248 &&
                PsiphonMethodsPure.watchdogSeconds("conduit") == 98 &&
                PsiphonMethodsPure.WATCHDOG_GRACE_SECONDS == 8)

        // ---------- 4. per-method limits are MahsaNG's sets verbatim ----------
        val mahsaNormal = listOf("SSH", "OSSH", "TLS-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH")
        val mahsaConduit = listOf(
            "INPROXY-WEBRTC-OSSH",
            "INPROXY-WEBRTC-UNFRONTED-MEEK-HTTPS-OSSH",
            "INPROXY-WEBRTC-UNFRONTED-MEEK-SESSION-TICKET-OSSH",
            "INPROXY-WEBRTC-FRONTED-MEEK-OSSH",
            "INPROXY-WEBRTC-FRONTED-MEEK-HTTP-OSSH",
            "INPROXY-WEBRTC-QUIC-OSSH",
        )
        check("direct limits are MahsaNG normal (incl. QUIC-OSSH)",
            PsiphonOptionsPure.resolveLimitsForMethod("direct").limitProtocols == mahsaNormal &&
                PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL == mahsaNormal)
        // UPDATED for v1.22 CORRECTION (not a failure — the
        // retracted no-QUIC set is gone: MahsaNG sets NO limit
        // for cdn/auto, spec §3, so the cdn limit is null and
        // the field is omitted from the config JSON; direct /
        // conduit keep their MahsaNG sets verbatim).
        check("cdn limits are NULL — MahsaNG sets no limit for cdn (v1.22 CORRECTION)",
            PsiphonOptionsPure.resolveLimitsForMethod("cdn").limitProtocols == null)
        check("conduit limits are MahsaNG's exact 6 INPROXY-WEBRTC protocols",
            PsiphonOptionsPure.resolveLimitsForMethod("conduit").limitProtocols == mahsaConduit &&
                PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT == mahsaConduit)
        check("conduit set has no HTTP-OSSH/TLS-OSSH/UNFRONTED-MEEK-OSSH (the v1.9 error)",
            "HTTP-OSSH" !in PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT &&
                "TLS-OSSH" !in PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT &&
                "UNFRONTED-MEEK-OSSH" !in PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT)
        check("unknown method resolves to the direct limits",
            PsiphonOptionsPure.resolveLimitsForMethod("bogus").limitProtocols == mahsaNormal)
        check("cdn + conduit allow inproxy clients, direct does not",
            !PsiphonOptionsPure.resolveLimitsForMethod("direct").inproxyAllowClient &&
                PsiphonOptionsPure.resolveLimitsForMethod("cdn").inproxyAllowClient &&
                PsiphonOptionsPure.resolveLimitsForMethod("conduit").inproxyAllowClient)

        // ---------- 5. config JSON: chained upstream required, limits per method ----------
        check("isChainedUpstream accepts only socks5://127.0.0.1:<port>",
            PsiphonConfigPure.isChainedUpstream("socks5://127.0.0.1:1819") &&
                PsiphonConfigPure.isChainedUpstream("socks5://127.0.0.1:10808") &&
                !PsiphonConfigPure.isChainedUpstream("") &&
                !PsiphonConfigPure.isChainedUpstream("socks5://1.2.3.4:1080") &&
                !PsiphonConfigPure.isChainedUpstream("http://127.0.0.1:1819"))
        val directJson = PsiphonConfigPure.buildConfigJson(
            "/files", upstreamProxyUrl = "socks5://127.0.0.1:1819",
            limitProtocols = PsiphonOptionsPure.resolveLimitsForMethod("direct").limitProtocols,
        )
        check("config JSON carries the WARP-leg upstream proxy URL",
            directJson.contains("\"UpstreamProxyURL\":\"socks5://127.0.0.1:1819\""))
        check("config JSON carries the direct method's limits",
            directJson.contains("QUIC-OSSH") && directJson.contains("SHADOWSOCKS-OSSH"))
        val cdnJson = PsiphonConfigPure.buildConfigJson(
            "/files", upstreamProxyUrl = "socks5://127.0.0.1:1819",
            limitProtocols = PsiphonOptionsPure.resolveLimitsForMethod("cdn").limitProtocols,
        )
        // v1.22 CORRECTION (not a failure): the cdn config
        // carries NO LimitTunnelProtocols at all — MahsaNG
        // sets no limit for cdn/auto (spec §3), so the field
        // is omitted and the library chooses the protocols.
        check("config JSON carries NO limit field for the cdn method (MahsaNG sets none — v1.22 CORRECTION)",
            !cdnJson.contains("LimitTunnelProtocols") && !cdnJson.contains("\"QUIC-OSSH\""))
        check("config JSON keeps DataRootDirectory = filesDir/psiphon_data",
            PsiphonConfigPure.buildConfigJson("/files/psiphon_data")
                .contains("/files/psiphon_data"))
        check("config JSON has no dead MahsaNG fields (AggressiveEstablishment)",
            !directJson.contains("AggressiveEstablishment"))

        // ---------- 6. preresolved CIDRs: provider-scoped + range-proven ----------
        // Literal test IPs (range-proven in CdnPools.detect):
        // Akamai 23.1.2.3 (23.0.0.0/12), Fastly 151.101.1.2
        // (151.101.0.0/16), Cloudflare 104.16.1.1 (104.16.0.0/13
        // — 1.1.1.1 is the DNS anycast IP, NOT in Cloudflare's
        // edge ranges, so it proves nothing), Bunny 89.187.188.227.
        val akamaiIp = "23.1.2.3"
        val fastlyIp = "151.101.1.2"
        val cloudflareIp = "104.16.1.1"
        val bunnyIp = "89.187.188.227"
        check("test IPs prove their providers in CdnPools",
            CdnPools.detect(akamaiIp) == "akamai" &&
                CdnPools.detect(fastlyIp) == "fastly" &&
                CdnPools.detect(cloudflareIp) == "cloudflare" &&
                CdnPools.detect(bunnyIp) == "bunny")
        val allFour = listOf(akamaiIp, fastlyIp, cloudflareIp, bunnyIp)
        val akamaiOnly = PsiphonAutoScannerPure.configCidrs(allFour, emptyList(), "akamai")
        check("configCidrs akamai-only files only the Akamai IP under the Akamai provider ID",
            akamaiOnly.keys == setOf(PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID) &&
                akamaiOnly.values.flatten() == listOf("$akamaiIp/32"))
        val fastlyOnly = PsiphonAutoScannerPure.configCidrs(allFour, emptyList(), "fastly")
        check("configCidrs fastly-only files only the Fastly IP under the Fastly provider ID",
            fastlyOnly.keys == setOf(PsiphonAutoScannerPure.FASTLY_PROVIDER_ID) &&
                fastlyOnly.values.flatten() == listOf("$fastlyIp/32"))
        // v1.21: the bunny map-strip is GONE — a bunny pick
        // files the same full Akamai/Fastly map as "auto" (no
        // Bunny key exists in tunnel-core 2.0.39, so Bunny edges
        // fall back to live DNS; the map itself stays intact).
        check("configCidrs bunny keeps the full map (v1.21: no strip, never a Bunny key)",
            PsiphonAutoScannerPure.configCidrs(allFour, allFour, "bunny") ==
                PsiphonAutoScannerPure.configCidrs(allFour, allFour, "auto") &&
                !PsiphonAutoScannerPure.configCidrs(allFour, allFour, "bunny").containsKey("bunny"))
        val autoMap = PsiphonAutoScannerPure.configCidrs(allFour, emptyList(), "auto")
        check("configCidrs auto files both providers, never Cloudflare/Bunny",
            autoMap.keys == setOf(
                PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID,
                PsiphonAutoScannerPure.FASTLY_PROVIDER_ID,
            ) &&
                autoMap.values.flatten().toSet() == setOf("$akamaiIp/32", "$fastlyIp/32"))
        check("configCidrs 2-arg call keeps the auto behaviour",
            PsiphonAutoScannerPure.configCidrs(allFour, emptyList()) == autoMap)

        // ---------- 7. CDN auto-pick + provider-scoped pools ----------
        val verified = listOf(
            PsiphonAutoScannerPure.VerifiedIp(fastlyIp, "fastly", 120L),
            PsiphonAutoScannerPure.VerifiedIp(akamaiIp, "akamai", 90L),
            PsiphonAutoScannerPure.VerifiedIp(bunnyIp, "bunny", 200L),
            PsiphonAutoScannerPure.VerifiedIp(cloudflareIp, "cloudflare", 10L),
        )
        check("selectBestProvider picks the fastest CDN provider (akamai 90ms), not the meek front",
            PsiphonAutoScannerPure.selectBestProvider(verified) == "akamai")
        check("selectBestProvider is null with no CDN provider verified",
            PsiphonAutoScannerPure.selectBestProvider(
                listOf(PsiphonAutoScannerPure.VerifiedIp(cloudflareIp, "cloudflare", 10L)),
            ) == null &&
                PsiphonAutoScannerPure.selectBestProvider(emptyList()) == null)
        val bunnyPool = PsiphonAutoScannerPure.candidatePoolForProvider(
            "bunny", "", "", "", "",
            emptyList(), emptyList(), listOf(bunnyIp, akamaiIp, fastlyIp),
        )
        // v1.21: "bunny" is a real provider again — the pool
        // is Bunny-ONLY (its CdnPools range samples + the
        // resolved IPs whose range proves they are Bunny).
        // Two pool calls are never compared: CdnPools.candidates
        // shuffles per call (and the Akamai SNI is SecureRandom).
        check("candidatePoolForProvider bunny is Bunny-only (v1.21)",
            bunnyPool.isNotEmpty() &&
                bunnyPool.all { it.provider == "bunny" } &&
                bunnyPool.any { it.ip == bunnyIp })
        val akamaiPool = PsiphonAutoScannerPure.candidatePoolForProvider(
            "akamai", "", "", "", "",
            emptyList(), emptyList(), listOf(bunnyIp, akamaiIp, fastlyIp),
        )
        check("candidatePoolForProvider akamai-only scans only Akamai edges",
            akamaiPool.isNotEmpty() && akamaiPool.all { it.provider == "akamai" } &&
                akamaiPool.any { it.ip == akamaiIp })
        val bunnyOutcome = PsiphonAutoScannerPure.fieldsFromProviderScan(
            "bunny",
            listOf(
                PsiphonAutoScannerPure.VerifiedIp(bunnyIp, "bunny", 200L),
                PsiphonAutoScannerPure.VerifiedIp(akamaiIp, "akamai", 90L),
            ),
            "tmdb-image-prod.b-cdn.net",
        )
        // v1.21: "bunny" is a real provider again — a
        // Bunny-labelled scan keeps ONLY the Bunny edge (the
        // Akamai one is another provider's, not Bunny's); the
        // SNI is still recorded.
        check("fieldsFromProviderScan bunny keeps only the Bunny edge (v1.21)",
            bunnyOutcome.provider == "bunny" &&
                bunnyOutcome.edgeIps == listOf(bunnyIp) &&
                bunnyOutcome.sni == "tmdb-image-prod.b-cdn.net" &&
                bunnyOutcome.verifiedAnything)
        check("fieldsFromProviderScan with nothing verified writes nothing",
            !PsiphonAutoScannerPure.fieldsFromProviderScan("fastly", emptyList(), null).verifiedAnything)
        check("frontingHostnames accepts the Bunny SNI (trailing param, 3-arg call still works)",
            PsiphonAutoScannerPure.frontingHostnames("", "", "").size >= 5 &&
                PsiphonAutoScannerPure.frontingHostnames("", "", "", bunnySni = "tmdb-image-prod.b-cdn.net")
                    .contains("tmdb-image-prod.b-cdn.net"))
        check("Bunny SNI candidates are real *.b-cdn.net pull-zone hosts",
            PsiphonAutoScannerPure.BUNNY_SNI_HOSTS.all { it.endsWith(".b-cdn.net") } &&
                PsiphonAutoScannerPure.BUNNY_CERT_TOKEN == "b-cdn")

        // ---------- 8. verifyCandidates honours the cancel flag ----------
        val slowPool = (1..8).map {
            PsiphonAutoScannerPure.ScanCandidate("10.0.0.$it", "akamai", "a.akamai.net", "akamai")
        }
        val cancelledResult = PsiphonAutoScannerPure.verifyCandidates(
            slowPool,
            { _ -> Thread.sleep(500); 100L },
            isCancelled = { true },
        )
        check("verifyCandidates with isCancelled=true returns without verifying",
            cancelledResult.isEmpty())
        val fakeVerified = PsiphonAutoScannerPure.verifyCandidates(
            listOf(
                PsiphonAutoScannerPure.ScanCandidate(akamaiIp, "akamai", "a.akamai.net", "akamai"),
                PsiphonAutoScannerPure.ScanCandidate(fastlyIp, "fastly", "j.sni.global.fastly.net", "fastly"),
            ),
            { c -> if (c.ip == fastlyIp) 50L else null },
        )
        check("verifyCandidates returns only the verifier-approved IPs, fastest first",
            fakeVerified.map { it.ip } == listOf(fastlyIp))

        // ---------- 9. WARP-leg gateway rotation (the PfbW lesson) ----------
        val rotation = PsiphonMethodsPure.ChainLegRotation()
        check("rotation starts with no bad gateways and 3 rotations left",
            rotation.badGateways.isEmpty() && rotation.rotationsLeft() == 3 && rotation.mayRotate())
        rotation.markFailed("162.159.199.238")
        check("markFailed marks the gateway bad and tried",
            rotation.isBad("162.159.199.238") && rotation.isTried("162.159.199.238"))
        check("nextFromRanked skips the tried/bad gateway and picks the next ranked one",
            rotation.nextFromRanked(listOf("162.159.199.238", "162.159.198.2")) == "162.159.198.2")
        check("nextFromRanked never re-offers a gateway already tried",
            rotation.nextFromRanked(listOf("162.159.199.238")) == null)
        rotation.markFailed("162.159.198.2")
        rotation.markFailed("162.159.192.1")
        // The first gateway is free (rotationsUsed counts
        // extras), so exhaustion needs the first + 3 rotations.
        check("rotation still has 1 left after the first + 2 rotations",
            rotation.rotationsUsed() == 2 && rotation.mayRotate())
        rotation.markFailed("162.159.220.1")
        check("rotation budget exhausts after the first + 3 extra gateways",
            rotation.rotationsUsed() == 3 && !rotation.mayRotate() &&
                rotation.nextFromRanked(listOf("1.1.1.1")) == null)
        check("rotation default budget is 3 extra gateways",
            PsiphonMethodsPure.ChainLegRotation.DEFAULT_MAX_EXTRA_GATEWAYS == 3)
        check("fail-fast threshold is 12 network failures",
            PsiphonMethodsPure.FAIL_FAST_NETWORK_FAILURES == 12)
        val counter = PsiphonMethodsPure.RungFailureCounter()
        val deadDial = "failed to connect to knm4GbKc: dial tcp: connection refused"
        check("fail-fast counter trips at 12 network dial failures",
            (1..11).all { !counter.note(deadDial) } &&
                counter.note(deadDial))

        // ---------- 10. grep pins: zero reachable standalone Psiphon ----------
        val code = ownedCode()
        check("no chained=false Psiphon path remains in owned code",
            !code.contains("chained=false") && !code.contains("chained = false"))
        check("no RUNG_CLEAN_IP / RUNG_DIRECT / RUNG_INPROXY / RUNG_PROXY refs remain",
            !code.contains("RUNG_CLEAN_IP") && !code.contains("RUNG_DIRECT") &&
                !code.contains("RUNG_INPROXY") && !code.contains("RUNG_PROXY"))
        check("no ladder API remains (rungsForRun / rungTimeoutSeconds / LADDER_ORDER / mahsaProtocolLimit)",
            !code.contains("rungsForRun") && !code.contains("rungTimeoutSeconds") &&
                !code.contains("LADDER_ORDER") && !code.contains("mahsaProtocolLimit"))
        check("no old PsiphonOptions API remains (chained/method/protocol/aggressive/proxyUrl/proxyUser/proxyPass/lastRung)",
            !code.contains("PsiphonOptions.chained") &&
                !code.contains("PsiphonOptions.method(") &&
                !code.contains("PsiphonOptions.protocol") &&
                !code.contains("PsiphonOptions.aggressive") &&
                !code.contains("PsiphonOptions.proxyUrl") &&
                !code.contains("PsiphonOptions.proxyUser") &&
                !code.contains("PsiphonOptions.proxyPass") &&
                !code.contains("PsiphonOptions.lastRung") &&
                !code.contains("setLastRung"))
        check("no userProxyUrl (the proxy-rung upstream) remains",
            !code.contains("userProxyUrl"))
        check("PsiphonConfig requires the chained upstream (require + isChainedUpstream)",
            read("src/com/renamer/PsiphonConfig.kt").contains("isChainedUpstream(upstreamProxyUrl)"))
        check("PsiphonConnect always chains (no chained parameter, upstream always 127.0.0.1:1819)",
            read("src/com/renamer/PsiphonConnect.kt").contains("socks5://\$activeLegSocks") /* UPDATED for v1.43 (S9: the leg SOCKS may be a reused warm session) */ &&
                !codeLines(read("src/com/renamer/PsiphonConnect.kt"))
                    .any { it.contains("fun connect(") && it.contains("chained") })
        check("PsiphonConnect leg rotates gateways (ChainLegRotation + nextRankedGateway)",
            read("src/com/renamer/PsiphonConnect.kt").contains("ChainLegRotation()") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("WarpFree.nextRankedGateway") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("markFailed(gw)"))
        check("WarpFree.nextRankedGateway exists and excludes refused gateways",
            read("src/com/renamer/WarpFree.kt").contains("fun nextRankedGateway") &&
                read("src/com/renamer/WarpFree.kt").contains("refusedMasqueIps()"))
        check("PsiphonVpnService runs one method (runMethod/failRun, no ladder)",
            read("src/com/renamer/PsiphonVpnService.kt").contains("private fun runMethod(") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("private fun failRun(") &&
                !codeLines(read("src/com/renamer/PsiphonVpnService.kt"))
                    .any { it.contains("runLadder") || it.contains("failLadder") || it.contains("startLadder") })
        check("PsiphonVpnService reads the method pin (psiphonMethod) and no remembered rung",
            read("src/com/renamer/PsiphonVpnService.kt").contains("PsiphonOptions.psiphonMethod(this)"))

        // ---------- 11. grep pins: zero Lantern ----------
        check("zero Lantern references in owned code (still removed)",
            !code.contains("Lantern") && !code.contains("lantern"))

        // ---------- 12. grep pins: the new home model ----------
        val simple = read("src/com/renamer/SimpleConnect.kt")
        check("SimpleConnect defines firstRunState (\"\"/warp/scan/pick/done)",
            simple.contains("@Volatile var firstRunState: String = \"\"") &&
                simple.contains("firstRunState = \"warp\"") &&
                simple.contains("firstRunState = \"scan\"") &&
                simple.contains("firstRunState = \"pick\"") &&
                simple.contains("firstRunState = \"done\""))
        check("SimpleConnect defines connectHome + runFirstRunConnect + connectByHomePlan",
            simple.contains("fun connectHome(") &&
                simple.contains("fun runFirstRunConnect(") &&
                simple.contains("fun connectByHomePlan("))
        check("SimpleConnect defines the home prefs (home_method/home_exit, auto/normal defaults)",
            simple.contains("PREF_HOME_METHOD = \"home_method\"") &&
                simple.contains("PREF_HOME_EXIT = \"home_exit\"") &&
                simple.contains("HOME_EXIT_AUTO = \"auto\"") &&
                simple.contains("HOME_EXIT_NORMAL = \"normal\"") &&
                simple.contains("PREF_FIRST_RUN_SETUP_DONE = \"first_run_setup_done\""))
        check("resolveHomePlan table: warp+normal → plain WARP, warp+country → chain, psiphon → chain, auto → auto",
            simple.contains("HomePlan(HomePlanKind.PLAIN_WARP") &&
                simple.contains("HomePlan(HomePlanKind.CHAIN") &&
                simple.contains("HomePlan(HomePlanKind.AUTO") &&
                simple.contains("METHOD_WARP") && simple.contains("METHOD_PSIPHON"))
        check("first-run flow runs the sync scan (scanAndFillSync, VPN-off-only)",
            simple.contains("PsiphonAutoScanner.scanAndFillSync(ctx)") &&
                read("src/com/renamer/PsiphonAutoScanner.kt").contains("fun scanAndFillSync(") &&
                read("src/com/renamer/PsiphonAutoScanner.kt").contains("isVpnLive"))
        // v1.15 (nSzd log): the auto-pick is the WARP-first race
        // (WARP probed before PSIPHON) — the v1.14 chain-first
        // order made a chain win cost a full re-connect (~74 s).
        // UPDATED for v1.43 (S1 / audit §5.2): global auto is no longer a
        // race — with no location, WARP is still FIRST, and the first
        // verified connection wins; then the Psiphon ladder.
        check("auto-pick tries WARP first (UPDATED for v1.43: fallback chain, not a race)",
            simple.contains("connectWarpStepLimited(ctx, GlobalAutoPure.WARP_STEP_LIMIT_MS)") &&
                simple.indexOf("connectWarpStepLimited(ctx, GlobalAutoPure.WARP_STEP_LIMIT_MS)") < simple.indexOf("val ok = connectPsiphonLadder("))
        check("PsiphonOptions has psiphonMethod + cdnProvider (v14 prefs)",
            read("src/com/renamer/PsiphonOptions.kt").contains("fun psiphonMethod(") &&
                read("src/com/renamer/PsiphonOptions.kt").contains("fun cdnProvider(") &&
                // The literal pref keys live in PsiphonOptionsPure
                // (PsiphonOptions.kt references them symbolically).
                read("src/com/renamer/PsiphonOptionsPure.kt").contains("psiphon_method_v14") &&
                read("src/com/renamer/PsiphonOptionsPure.kt").contains("psiphon_cdn_provider"))
        check("PsiphonOptions has the per-provider edge lists + Bunny SNI",
            read("src/com/renamer/PsiphonOptions.kt").contains("cdnEdgeIpsForProvider") &&
                read("src/com/renamer/PsiphonOptions.kt").contains("fun bunnySni(") &&
                read("src/com/renamer/PsiphonOptionsPure.kt").contains("psiphon_bunny_sni"))
        check("per-provider scanner exists (scanCdnProvider, provider-scoped writes only)",
            read("src/com/renamer/PsiphonAutoScanner.kt").contains("fun scanCdnProvider(") &&
                read("src/com/renamer/PsiphonAutoScanner.kt").contains("fun runProviderScan("))

        println("== TestV114Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
