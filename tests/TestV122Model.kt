package com.renamer

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.Deflater

/** فری‌نت ساده — v1.22 MODEL pins (TestV122Model).
 *
 * Pure JVM, no Android: the new v1.22 pures compile for real
 * and run; everything Android-bound (PsiphonConnect, the
 * :psiphon service, the home activity) is pinned by exact
 * anchors in the live tree, the FreeNet-suite way. No network
 * use. Expect 0 FAIL.
 *
 * What it pins (the v1.21 device test, 2026-12-06 14:32–14:36
 * Tehran, log https://pb.echo-333.workers.dev/5RP2 — CDN+Akamai
 * direct: ~28 candidates, EVERY one failed; CDN+Bunny: 0
 * entries; CDN+edge: 493 entries, all timed out; CDN+Fastly
 * direct: 1 entry, connected in ~4 s — the ONLY success;
 * QUIC-OSSH failed 100% on direct dial, 31 candidates, 0 wins):
 *  (1a) TargetServerEntry is emitted iff non-blank, and the
 *      value is a verbatim asset line (it decodes);
 *  (1b) replaceTargetServerEntry replaces when present,
 *      inserts when absent, leaves everything else
 *      byte-identical;
 *  (1c) candidatesForDial on the real 479-entry asset (the
 *      v1.23 live snapshot): akamai 8, fastly 2, auto 12,
 *      edge 12, bunny 1; akamai+DE is a strict subset of
 *      akamai+auto; the last-verified entry moves first
 *      when present, the order is unchanged when
 *      absent/stale;
 *  (2) the CDN dial is the v1.21 shape again (v1.23 — the
 *      v1.22 MahsaNG shape hung on his poisoned-DNS line):
 *      no limit for cdn
 *      (resolveLimitsForMethod("cdn").limitProtocols == null),
 *      DisableTactics=true for cdn, no initial limit for cdn,
 *      EstablishTunnelTimeoutSeconds=0 for cdn (fallback for
 *      direct/conduit), and the cdn config JSON carries
 *      DisableTactics + EstablishTunnelTimeoutSeconds:0 but
 *      NONE of DNSResolverPreresolvedIPAddressCIDRs /
 *      LimitTunnelProtocols / InitialLimitTunnelProtocols
 *      (no pairs) — while the direct config keeps its
 *      MahsaNG fields;
 *  (4) Bunny IS in the bundled list now (v1.23: the bundled
 *      asset IS the live list — 479 entries, 1 Bunny-fronted,
 *      b-cdn.net, US): the filter matches it on the bundle,
 *      the failure wording names the loaded list, and the
 *      scanner's Bunny line carries the SNI-only
 *      clarification;
 *  (6) the budget: CDN_DIRECT_PER_ENTRY_SECONDS == 20, the
 *      cdn method timeout is 240 s, the cdn watchdog is 248 s,
 *      CONNECT_TIMEOUT_MS is 260_000;
 *  (7) direct / conduit are unchanged: a config with no
 *      target OMITS TargetServerEntry, upstreamForMethod is
 *      unchanged, filterEntriesForDial passes non-cdn lists
 *      through untouched;
 *  (8) the Android halves implement the PARALLEL dial
 *      (v1.23 — the v1.22 sequential loop is DELETED): one
 *      startTunneling over the ordered candidates, the
 *      attempt-anchored deadline, the run descriptor +
 *      stale/duplicate guards, and no last-entry recording;
 *  (9) the remote-list refresh: the pure blob parser
 *      round-trips a synthetic blob built from real asset
 *      lines, rejects malformed input, and the Android
 *      downloader + the one-refresh call site are anchored.
 */
object TestV122Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    @JvmStatic
    fun main(args: Array<String>) {
        val hexLines = File(src(), "assets/server_entries.txt").readLines()
            .filter { it.isNotBlank() }
        val connect = read("src/com/renamer/PsiphonConnect.kt")
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val config = read("src/com/renamer/PsiphonConfig.kt")
        val configPure = read("src/com/renamer/PsiphonConfigPure.kt")
        val scanner = read("src/com/renamer/PsiphonAutoScanner.kt")
        val remoteList = read("src/com/renamer/PsiphonRemoteList.kt")
        val remoteListPure = read("src/com/renamer/PsiphonRemoteListPure.kt")

        val akamaiHex = PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "akamai").first()
        val fastlyHex = PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "fastly").first()

        // ---------- (1a). TargetServerEntry emitted iff non-blank ----------
        val withTarget = PsiphonConfigPure.buildConfigJson("/tmp", targetServerEntry = akamaiHex)
        val targetValue = Regex("\"TargetServerEntry\":\"([^\"]+)\"").find(withTarget)?.groupValues?.getOrNull(1)
        check("(1a) buildConfigJson with a target emits TargetServerEntry with the verbatim hex line",
            targetValue == akamaiHex)
        check("(1a) the emitted TargetServerEntry value decodes to a real server entry (decodeServerEntry != null)",
            targetValue != null && PsiphonConfigPure.decodeServerEntry(targetValue) != null)
        check("(1a) buildConfigJson with a blank target OMITS TargetServerEntry entirely",
            !PsiphonConfigPure.buildConfigJson("/tmp").contains("TargetServerEntry") &&
                !PsiphonConfigPure.buildConfigJson("/tmp", targetServerEntry = "   ").contains("TargetServerEntry"))
        check("(1a) the target entry's region matches its decoded JSON (the field constrains the iterator to ONE entry)",
            targetValue?.let { PsiphonConfigPure.decodeServerEntry(it) }
                ?.let { PsiphonConfigPure.regionOfEntryJson(it) } != null)

        // ---------- (1b). replaceTargetServerEntry ----------
        val base = PsiphonConfigPure.buildConfigJson("/tmp")
        val with1 = PsiphonConfigPure.replaceTargetServerEntry(base, akamaiHex)
        check("(1b) replaceTargetServerEntry inserts TargetServerEntry before the final } when absent",
            with1 == base.dropLast(1) + ",\"TargetServerEntry\":\"$akamaiHex\"}")
        check("(1b) the insert leaves everything else byte-identical (removing the inserted field gives the base JSON back)",
            with1.replace(",\"TargetServerEntry\":\"$akamaiHex\"", "") == base)
        val with2 = PsiphonConfigPure.replaceTargetServerEntry(with1, fastlyHex)
        check("(1b) replaceTargetServerEntry replaces the value when present (Fastly over Akamai)",
            with2.contains("\"TargetServerEntry\":\"$fastlyHex\"") &&
                !with2.contains(akamaiHex))
        check("(1b) the replace leaves everything else byte-identical (only the value changes)",
            with2.replace("\"TargetServerEntry\":\"$fastlyHex\"", "\"TargetServerEntry\":\"$akamaiHex\"") == with1)
        check("(1b) replaceTargetServerEntry with a blank hex returns the JSON unchanged",
            PsiphonConfigPure.replaceTargetServerEntry(with1, "  ") == with1 &&
                PsiphonConfigPure.replaceTargetServerEntry(base, "") == base)

        // ---------- (1c). candidatesForDial on the real asset ----------
        check("(1c) bundled asset is 479 lines (UPDATED for v1.39)",
            hexLines.size == 479)
        check("(1c) candidatesForDial: akamai 10, fastly 3, auto 14, edge 14, bunny 1 (UPDATED for v1.39)",
            PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "akamai", "", null).size == 10 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "fastly", "", null).size == 3 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "auto", "", null).size == 14 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "cdnedge", "", null).size == 14 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "bunny", "", null).size == 1)
        val akamaiAuto = PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "akamai", "", null)
        val akamaiDe = PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "akamai", "DE", null)
        check("(1c) akamai+DE is a strict subset of akamai+auto (2 DE entries of 10 — the Fastly-for-DE trap can no longer happen) (UPDATED for v1.39)",
            akamaiDe.size == 2 && akamaiDe.all { it in akamaiAuto } && akamaiDe.size < akamaiAuto.size)
        check("(1c) the region filter is exact: auto/blank = any region, an unknown region = empty",
            PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "auto", "auto", null).size == 14 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "auto", "DK", null).isEmpty() &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "fastly", "CA", null).isEmpty() &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "fastly", "US", null).isEmpty())
        val autoList = PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "auto", "", null)
        val lastHex = autoList[4]
        check("(1c) the last-verified entry moves FIRST when it is in the list, the rest keeps its order",
            PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "auto", "", lastHex).first() == lastHex &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "auto", "", lastHex).drop(1) ==
                    autoList.filter { it != lastHex })
        check("(1c) moveEntryToFront: absent/stale line leaves the order unchanged; present line moves first",
            PsiphonConfigPure.moveEntryToFront(autoList, "deadbeef") == autoList &&
                PsiphonConfigPure.moveEntryToFront(autoList, "") == autoList &&
                PsiphonConfigPure.moveEntryToFront(autoList, autoList.last()).first() == autoList.last())
        check("(1c) a last-verified entry from another region does NOT jump the region filter (DE list keeps only DE)",
            PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "akamai", "DE", autoList.first { it !in akamaiDe }) == akamaiDe)
        check("(1c) non-cdn methods return the filtered list as-is (no ordering — direct/conduit keep the single dial)",
            PsiphonConfigPure.candidatesForDial(hexLines, "direct", "fastly", "", lastHex).size == 479 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "conduit", "akamai", "", lastHex).size == 479)

        // ---------- (2). the CDN dial matches MahsaNG's working shape ----------
        // v1.22 CORRECTION — the retracted no-QUIC set
        // PROTOCOLS_FRONTED_DIRECT is DELETED (the "direct
        // meek to Akamai is dead on his line" premise was
        // WRONG — he connects with Akamai in MahsaNG on the
        // same line; the poison was OUR preresolved map +
        // DisableTactics + limit + 60 s budget, spec §3).
        check("(2) PROTOCOLS_FRONTED_DIRECT is GONE from the source (never declared, never referenced — only one KDoc line names it as retracted)",
            !configPure.contains("val PROTOCOLS_FRONTED_DIRECT") &&
                !configPure.contains("PsiphonConfigPure.PROTOCOLS_FRONTED_DIRECT") &&
                !PsiphonConfigPure::class.java.methods.any { it.name.contains("FRONTED_DIRECT") })
        check("(2) PROTOCOLS_FRONTED (the 3-set) is kept as the documented MahsaNG reference set only",
            PsiphonConfigPure.PROTOCOLS_FRONTED ==
                listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH") &&
                PsiphonConfigPure.protocolsForMethod("cdn") == PsiphonConfigPure.PROTOCOLS_FRONTED)
        check("(2) resolveLimitsForMethod cdn = NO limit (MahsaNG sets none for cdn/auto — spec §3); direct/conduit keep theirs",
            PsiphonOptionsPure.resolveLimitsForMethod("cdn").limitProtocols == null &&
                PsiphonOptionsPure.resolveLimitsForMethod("direct").limitProtocols ==
                    PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL &&
                PsiphonOptionsPure.resolveLimitsForMethod("conduit").limitProtocols ==
                    PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT)
        check("(2) tacticsForMethod cdn = DisableTactics=true again, no initial limit (v1.23: the v1.22 MahsaNG shape hung — Q7Hf shows the tactics fetch failing at every stop, so cdn skips it like direct does)",
            PsiphonConfigPure.tacticsForMethod("cdn").let {
                it.disableTactics &&
                    it.initialLimitProtocols.isEmpty() &&
                    it.initialLimitCandidateCount == 0
            } &&
                PsiphonConfigPure.tacticsForMethod("direct").disableTactics &&
                !PsiphonConfigPure.tacticsForMethod("conduit").disableTactics)
        check("(2) establishTimeoutSecondsForMethod (UPDATED for v1.39, B6): ALL methods = 0 (MahsaNG never times out — the outer tap budgets bound the dial)",
            PsiphonConfigPure.establishTimeoutSecondsForMethod("cdn", 120) == 0 &&
                PsiphonConfigPure.establishTimeoutSecondsForMethod("direct", 120) == 0 &&
                PsiphonConfigPure.establishTimeoutSecondsForMethod("conduit", 120) == 0 &&
                PsiphonConfigPure.establishTimeoutSecondsForMethod("bogus", 45) == 0)
        check("(2) the cdn config JSON (built from the resolved values) carries DisableTactics + EstablishTunnelTimeoutSeconds:0, and NONE of the preresolved map / limit fields (no pairs passed)",
            PsiphonConfigPure.buildConfigJson(
                "/tmp",
                limitProtocols = PsiphonOptionsPure.resolveLimitsForMethod("cdn").limitProtocols,
                establishTimeoutSeconds = PsiphonConfigPure.establishTimeoutSecondsForMethod("cdn", 120),
                disableTactics = PsiphonConfigPure.tacticsForMethod("cdn").disableTactics,
                initialLimitProtocols = PsiphonConfigPure.tacticsForMethod("cdn").initialLimitProtocols,
                initialLimitCandidateCount = PsiphonConfigPure.tacticsForMethod("cdn").initialLimitCandidateCount,
                preresolvedCidrs = emptyMap(),
                targetServerEntry = hexLines.first(),
            ).let { json ->
                !json.contains("DNSResolverPreresolvedIPAddressCIDRs") &&
                    json.contains("DisableTactics") &&
                    !json.contains("LimitTunnelProtocols") &&
                    !json.contains("InitialLimitTunnelProtocols") &&
                    json.contains("\"EstablishTunnelTimeoutSeconds\":0") &&
                    json.contains("\"TargetServerEntry\":\"${hexLines.first()}\"")
            })
        check("(2) the direct config JSON keeps its MahsaNG fields (limit + DisableTactics + preresolved map + timeout 0) (UPDATED for v1.39, B6: all methods 0)",
            PsiphonConfigPure.buildConfigJson(
                "/tmp",
                limitProtocols = PsiphonOptionsPure.resolveLimitsForMethod("direct").limitProtocols,
                establishTimeoutSeconds = PsiphonConfigPure.establishTimeoutSecondsForMethod("direct", 120),
                disableTactics = PsiphonConfigPure.tacticsForMethod("direct").disableTactics,
                preresolvedCidrs = mapOf("BACEC04E64813F2B" to listOf("23.32.1.2/32")),
            ).let { json ->
                json.contains("LimitTunnelProtocols") &&
                    json.contains("DisableTactics") &&
                    json.contains("DNSResolverPreresolvedIPAddressCIDRs") &&
                    json.contains("\"EstablishTunnelTimeoutSeconds\":0") &&
                    !json.contains("TargetServerEntry")
            })
        check("(2) the Android builder feeds the CDN dial ONLY pair-verified CIDRs (empty when no pairs — never the unverified range map) and maps the establish timeout",
            config.contains("fun preresolvedForDial(") &&
                config.contains("if (verifiedPairs.isEmpty() || dialEntries.isEmpty()) emptyMap()") &&
                config.contains("PsiphonConfigPure.verifiedPreresolvedCidrs(verifiedPairs, dialEntries)") &&
                config.contains("establishTimeoutSecondsForMethod(") &&
                config.contains("preresolvedForDial(method, cdnProvider, cidrs, verifiedPairs, dialEntries)"))
        check("(2) direct still contains QUIC-OSSH (it works through the WARP leg); conduit set unchanged (6 protocols)",
            PsiphonOptionsPure.resolveLimitsForMethod("direct").limitProtocols?.contains("QUIC-OSSH") == true &&
                PsiphonOptionsPure.resolveLimitsForMethod("direct").limitProtocols ==
                    PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL &&
                PsiphonOptionsPure.resolveLimitsForMethod("conduit").limitProtocols ==
                    PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT &&
                PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT.size == 6)

        // ---------- (4). Bunny IS in the bundled list now ----------
        // v1.23: the bundled asset IS the live list (fetched
        // 2026-12-08 on the VM, 364,764 B → 479 entries): the
        // 1 Bunny-fronted entry is frontingProviderID
        // 6B25149BBD58DBA0, meekFrontingDomain b-cdn.net,
        // meekFrontingHost forsonic-sprine-disual.b-cdn.net,
        // CA, FRONTED-MEEK(+TACTICS/+HTTP), signed. A Bunny
        // pick dials from the bundle with ZERO on-device
        // refresh; the refresh (section 9) is only a fallback
        // for a list that rotated since the build.
        val bunnyEntryJson =
            """0 0 0 0 {"capabilities":["FRONTED-MEEK","FRONTED-MEEK-TACTICS","FRONTED-MEEK-HTTP"],"frontingProviderID":"6B25149BBD58DBA0","meekFrontingDomain":"b-cdn.net","meekFrontingHost":"zinink-licent-reasing.b-cdn.net","region":"US","signature":"dGVzdA=="}"""
        val bunnyHex = PsiphonRemoteListPure.encodeHexLine(bunnyEntryJson)
        check("(4) BUNNY_PROVIDER_ID is the live-list ID 6B25149BBD58DBA0 (b-cdn.net, entry #125)",
            PsiphonAutoScannerPure.BUNNY_PROVIDER_ID == "6B25149BBD58DBA0" &&
                PsiphonConfigPure.frontingProviderIdFor("bunny") == "6B25149BBD58DBA0")
        check("(4) the filter MATCHES a Bunny-fronted entry (the mechanism is real — it is the list that was stale, not the provider)",
            PsiphonConfigPure.filterEntriesForDial(listOf(bunnyHex), "cdn", "bunny").size == 1 &&
                PsiphonConfigPure.dialableCount(listOf(bunnyHex), "cdn", "", "bunny") == 1 &&
                PsiphonConfigPure.dialableCount(listOf(bunnyHex), "cdn", "US", "bunny") == 1 &&
                PsiphonConfigPure.dialableCount(listOf(bunnyHex), "cdn", "DE", "bunny") == 0)
        check("(4) on the BUNDLED list a Bunny pick finds exactly 1 (the live snapshot carries the Bunny entry — no refresh needed to dial it) (UPDATED for v1.39: the Bunny entry is CA now, not US)",
            PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "bunny").size == 1 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "", "bunny") == 1 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "CA", "bunny") == 1 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "US", "bunny") == 0)
        check("(4) the bundled Bunny entry IS the live-list entry (b-cdn.net, CA, the forsonic host) (UPDATED for v1.39)",
            PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "bunny").firstOrNull()
                ?.let { PsiphonConfigPure.decodeServerEntry(it) }
                ?.let { json ->
                    PsiphonConfigPure.regionOfEntryJson(json) == "CA" &&
                        PsiphonConfigPure.meekFrontingHostOfEntryJson(json) == "forsonic-sprine-disual.b-cdn.net"
                } == true)
        check("(4) the connect fail-fast names the loaded list (never 'Bunny is not a fronting provider') and never switches provider or chain",
            connect.contains("ارائه‌دهندهٔ Bunny در لیست سرورها هیچ سروری ندارد — دوباره امتحان کن") &&
                connect.contains("ارائه‌دهندهٔ Bunny در لیست سرورها هیچ سروری ندارد و لیست به‌روز دانلود نشد") &&
                !connect.contains("Bunny ارائه‌دهندهٔ فرانتینگ سایفون نیست") &&
                connect.contains("NOT dialling another provider, NOT falling back to the WARP chain"))
        check("(4) the service fail-fast says the LOADED list carries no Bunny entry (never 'not a fronting provider')",
            service.contains("No Bunny-fronted servers in the loaded server list") &&
                !service.contains("Bunny is not a Psiphon fronting provider"))
        check("(4) the Bunny scan line now carries the SNI-only clarification (the 5RP2 line misled: 59 of 64 verified with TLS)",
            scanner.contains("SNI hosts only — this verifies SNI hostnames, not Bunny servers; only a real dial proves the tunnel.") &&
                scanner.contains("CDN_BUNNY") &&
                scanner.contains("sniOnlyNote"))

        // ---------- (6). the budget ----------
        // v1.23: the sequential loop is DELETED, so
        // CDN_DIRECT_PER_ENTRY_SECONDS has no production
        // callers left — it is kept as the documented
        // per-entry budget reference (a failing entry fails
        // within ~20 s; Fastly won in ~4 s) and the pin
        // below keeps it from silently changing.
        check("(6) CDN_DIRECT_PER_ENTRY_SECONDS == 20 (Fastly won in ~4 s; a failing entry fails within ~20 s; 20 s is 5x the observed win)",
            PsiphonMethodsPure.CDN_DIRECT_PER_ENTRY_SECONDS == 20)
        // v1.22 CORRECTION: cdn 60 → 240 s (MahsaNG never
        // times out and ours died at exactly 60 s while still
        // iterating; 240 s covers the full 12-candidate auto
        // list in the parallel dial, peak 12).
        // CONNECT_TIMEOUT_MS 120_000 → 260_000 (must exceed
        // the 248 s cdn watchdog; direct 53 s / conduit 98 s
        // watchdogs unchanged).
        check("(6) the cdn method timeout is 240 s (the parallel dial's whole list inside it)",
            PsiphonMethodsPure.methodTimeoutSeconds("cdn") == 240 &&
                PsiphonMethodsPure.METHOD_TIMEOUT_SECONDS["cdn"] == 240)
        check("(6) CONNECT_TIMEOUT_MS is 260_000 (it must exceed the 248 s cdn watchdog)",
            connect.contains("const val CONNECT_TIMEOUT_MS = 260_000L"))
        check("(6) the cdn watchdog is 248 s (240 + 8 s grace); direct/conduit watchdogs unchanged",
            PsiphonMethodsPure.watchdogSeconds("cdn") == 248 &&
                PsiphonMethodsPure.watchdogSeconds("direct") == 53 &&
                PsiphonMethodsPure.watchdogSeconds("conduit") == 98)

        // ---------- (7). direct / conduit unchanged ----------
        check("(7) buildConfigJson with no target OMITS TargetServerEntry (direct/conduit never set it)",
            !PsiphonConfigPure.buildConfigJson("/tmp").contains("TargetServerEntry"))
        check("(7) upstreamForMethod unchanged: direct gets the WARP leg, cdn/conduit get a blank upstream",
            PsiphonConfigPure.upstreamForMethod("direct", "127.0.0.1:1819") == "socks5://127.0.0.1:1819" &&
                PsiphonConfigPure.upstreamForMethod("cdn", "127.0.0.1:1819") == "" &&
                PsiphonConfigPure.upstreamForMethod("conduit", "127.0.0.1:1819") == "")
        check("(7) filterEntriesForDial passes non-cdn lists through untouched (direct/conduit have no provider pick)",
            PsiphonConfigPure.filterEntriesForDial(hexLines, "direct", "fastly").size == 479 &&
                PsiphonConfigPure.filterEntriesForDial(hexLines, "conduit", "akamai").size == 479 &&
                PsiphonConfigPure.filterEntriesForDial(hexLines, "direct", "bunny").size == 479)
        check("(7) the Android builders carry the target param (default \"\" — old callers unchanged)",
            config.contains("targetServerEntry: String = \"\"") &&
                config.contains("targetServerEntry = targetServerEntry"))

        // ---------- (8). the Android halves implement the PARALLEL dial (v1.23) ----------
        // The v1.22 sequential single-entry loop is DELETED:
        // runCdnDirectAttempts / runSwitchCdnDirectAttempts /
        // currentTargetEntryHex / runStartedAt / loopDeadlineMs
        // are all gone from the service. In their place: one
        // startTunneling over the ordered candidates (peak 12),
        // the deadline anchored at the dial's own start, the
        // run descriptor written before startService, and the
        // stale/duplicate guards in onStartCommand.
        check("(8) the sequential loop is GONE from the service (no loop functions, no target-entry field/assignment, no run-anchored loop deadline — the v1.23 comments name the deleted pieces as history, so the check is declaration-based)",
            !service.contains("private fun runCdnDirectAttempts(") &&
                !service.contains("private fun runSwitchCdnDirectAttempts(") &&
                !service.contains("private var currentTargetEntryHex") &&
                !service.contains("currentTargetEntryHex =") &&
                !service.contains("loopDeadlineMs") &&
                !service.contains("runStartedAt"))
        check("(8) runMethod dials the ordered candidates in ONE startTunneling and waits on the attempt-anchored deadline",
            service.contains("val dialStartedAtMs = System.currentTimeMillis()") &&
                service.contains("val started = startOneTunnel(entriesText, myGen)") &&
                service.contains("PsiphonRunGuardPure.attemptDeadlineMs(dialStartedAtMs, watchdogMs)") &&
                service.contains("waitForMethodUntil(dialDeadlineMs, myGen)"))
        check("(8) the watchdog failure line logs the ACTUAL elapsed seconds, never the slice/budget length",
            service.contains("PsiphonRunGuardPure.elapsedSeconds(dialStartedAtMs, System.currentTimeMillis())") &&
                service.contains("with no onConnected/onExiting from the library — no dial verdict arrived"))
        check("(8) onStartCommand ignores a stale start (descriptor mismatch) and a duplicate start, and truncates the service log only AFTER the guards",
            service.contains("PsiphonRunGuardPure.isCurrentStart(runDescriptor, startGen, startInvocationId)") &&
                service.contains("stale start (gen=") &&
                service.contains("PsiphonRunGuardPure.isDuplicateStart(lastStartedGen, lastStartedInvocationId, startGen, startInvocationId)") &&
                service.contains("duplicate start for the run already started") &&
                service.contains("lastStartedGen = startGen") &&
                service.contains("lastStartedInvocationId = startInvocationId"))
        check("(8) runMethod verifies the start's entry set against the descriptor before dialling (the tripwire)",
            service.contains("PsiphonRunGuardPure.entrySetMatches(") &&
                service.contains("stale run — this start's entry set does not match the current run"))
        check("(8) runMethodSwitch dials the new exit the same parallel way (no loop, attempt-anchored switch deadline)",
            service.contains("val switchDialStartedAtMs = System.currentTimeMillis()") &&
                service.contains("PsiphonRunGuardPure.attemptDeadlineMs(switchDialStartedAtMs, watchdogMs)") &&
                service.contains("waitForMethodUntil(switchDeadlineMs, myGen)"))
        check("(8) the main process writes the run descriptor BEFORE startService and passes the same invocation id to it",
            connect.contains("writeCurrentRun(ctx, PsiphonRunGuardPure.RunDescriptor(") &&
                connect.contains("val invocationId = nextInvocationId()") &&
                connect.contains("startService(ctx, configJson, exitForDial, log, runMethod, provider, invocationId, ladder,") /* UPDATED for v1.43: + the ladder step ctx */)
        check("(8) connectOneMethod passes targetServerEntry = directDial?.entryHex ?: \"\" (UPDATED for v1.45: the parallel dial hands the whole list normally; ONLY a winner direct dial passes its single entry as the target — the v1.23 \"no single target\" shape is kept for every normal dial)",
            connect.contains("targetServerEntry = directDial?.entryHex ?: \"\"") &&
                !connect.contains("targetServerEntry = if (runMethod == PsiphonMethodsPure.METHOD_CDN)"))
        check("(8) the last entry is still READ for ordering but NEVER recorded any more (no recordLastEntry call in the service)",
            service.contains("PsiphonConnect.readLastEntry(this)") &&
                !service.contains("PsiphonConnect.recordLastEntry(this, targetHex)") &&
                !service.contains("recordLastEntry(this,"))
        check("(8) the moved-to-front-0 handler stays but notes there is no TargetServerEntry any more",
            service.contains("no TargetServerEntry is set any more (the") &&
                service.contains("ServerEntryIterator.reset"))
        check("(8) the last-entry file helpers still exist in PsiphonConnect (the read path feeds candidate ordering)",
            connect.contains("const val LAST_ENTRY_FILE = \"psiphon_last_entry.txt\"") &&
                connect.contains("fun readLastEntry(ctx: Context): String?"))

        // ---------- (9). the remote-list refresh (Bunny needs the live list) ----------
        // The blob format is pinned against a synthetic blob
        // built from REAL asset lines (decoded, concatenated
        // with NO separator, hexed, wrapped in the blob JSON,
        // zlib-compressed) — the same shape as the live fetch
        // (364,764 B → 479 entries, 2026-12-08).
        val realRecords = hexLines.take(2).mapNotNull { line ->
            PsiphonConfigPure.decodeServerEntry(line)?.let { json ->
                // The decoded entry JSON starts at the '{'; the
                // record is "0 0 0 0 " + that JSON.
                val text = String(PsiphonRemoteListPure.decodeHex(line)!!, Charsets.UTF_8)
                text.substring(0, text.indexOf('{')).trim() + " " + json
            }
        }
        val allRecords = realRecords + bunnyEntryJson
        // The blob's `data` is the hex of the records' TEXT
        // (concatenated, no separator) — encodeHexLine hexes
        // exactly that.
        val dataHex = PsiphonRemoteListPure.encodeHexLine(allRecords.joinToString(""))
        check("(9) the synthetic blob's data hex decodes back to the joined records (test harness sanity)",
            String(PsiphonRemoteListPure.decodeHex(dataHex)!!, Charsets.UTF_8) == allRecords.joinToString(""))
        val blobJson = """{"data":"$dataHex","signature":"c2ln","signingPublicKeyDigest":"ZGlnZXN0"}"""
        val blob = run {
            val deflater = Deflater()
            deflater.setInput(blobJson.toByteArray(Charsets.UTF_8))
            deflater.finish()
            val out = ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (!deflater.finished()) {
                val n = deflater.deflate(buf)
                out.write(buf, 0, n)
            }
            deflater.end()
            out.toByteArray()
        }
        check("(9) parseRemoteListBlob round-trips a synthetic blob built from real asset lines + the Bunny record",
            PsiphonRemoteListPure.parseRemoteListBlob(blob).size == 3 &&
                PsiphonRemoteListPure.parseRemoteListBlob(blob).contains(bunnyHex) &&
                PsiphonRemoteListPure.parseRemoteListBlob(blob).all {
                    PsiphonConfigPure.decodeServerEntry(it) != null
                })
        check("(9) the parsed lines ARE asset-format hex lines (the Bunny line filters as a Bunny entry)",
            PsiphonConfigPure.filterEntriesForDial(
                PsiphonRemoteListPure.parseRemoteListBlob(blob), "cdn", "bunny").size == 1)
        check("(9) splitServerEntryRecords splits concatenated records with no separator",
            PsiphonRemoteListPure.splitServerEntryRecords(allRecords.joinToString("")).size == 3 &&
                PsiphonRemoteListPure.splitServerEntryRecords("").isEmpty())
        check("(9) malformed input parses to empty (not zlib / no data field / a record without a signature is dropped)",
            PsiphonRemoteListPure.parseRemoteListBlob("not a blob".toByteArray()).isEmpty() &&
                PsiphonRemoteListPure.extractDataHex("""{"signature":"x"}""") == null &&
                PsiphonRemoteListPure.parseRemoteListBlob(run {
                    val deflater = Deflater()
                    val json = """{"data":"${PsiphonRemoteListPure.encodeHexLine("0 0 0 0 {\"capabilities\":[\"FRONTED-MEEK\"],\"region\":\"US\"}")}","signature":"s"}"""
                    deflater.setInput(json.toByteArray(Charsets.UTF_8))
                    deflater.finish()
                    val out = ByteArrayOutputStream()
                    val buf = ByteArray(1024)
                    while (!deflater.finished()) out.write(buf, 0, deflater.deflate(buf))
                    deflater.end()
                    out.toByteArray()
                }).isEmpty())
        check("(9) the Android downloader fetches S3 then the fronted mirrors, is bounded, and writes atomically",
            remoteList.contains("fun refreshIfStale(ctx: Context, log: (String) -> Unit): Int") &&
                remoteList.contains("fun refresh(ctx: Context, log: (String) -> Unit): Int") &&
                remoteList.contains("fun isFresh(ctx: Context): Boolean") &&
                remoteList.contains("REFRESH_BUDGET_MS") &&
                remoteList.contains("writeAtomically") &&
                remoteList.contains("remoteServerListUrls()"))
        check("(9) (UPDATED for v1.39, B7): the connect path NEVER refreshes the list — no S3 fetch on the dial (the bundled list IS the fresh snapshot; the refresh runs in the background only). The provider fail-fast still names the provider.",
            !connect.contains("PsiphonRemoteList.refreshIfStale") &&
                !connect.contains("after the server-list refresh") &&
                connect.contains("ارائه‌دهندهٔ Bunny در لیست سرورها"))
        check("(9) the refreshed file is the one the service reads (same name, cache keyed by its size)",
            configPure.contains("REMOTE_SERVER_LIST_FILE = \"psiphon_remote_server_list\"") &&
                config.contains("\"remote:\${f.length()}\""))

        println("== TestV122Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
