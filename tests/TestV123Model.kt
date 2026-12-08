package com.renamer

import java.io.File

/** فری‌نت ساده — v1.23 MODEL pins (TestV123Model).
 *
 * Pure JVM, no Android: the new v1.23 pures compile for real
 * and run; everything Android-bound (PsiphonConnect, the
 * :psiphon service, the scanner, the config builder) is
 * pinned by exact anchors in the live tree, the
 * FreeNet-suite way. No network use. Expect 0 FAIL.
 *
 * What it pins (the v1.22 device test, 2026-12-06 16:14:53–
 * 16:18:04 Tehran, log https://pb.echo-333.workers.dev/Q7Hf
 * — EVERY direct dial hung silently (ConnectingServer, then
 * nothing for 20 s); the same server connected in ~4 s in
 * v1.21 with DNSPreresolved 90.98.0.2; the network's DNS is
 * proven poisoned (Bunny mirrors resolved to 10.10.34.36);
 * the edge tap ran the OLD Fastly run (stale redelivery);
 * the tactics fetch hung at every stop; peak concurrent
 * establish tunnels was 1, not 12):
 *  (1) the preresolved map is built ONLY from per-hostname-
 *      verified (IP, SNI) pairs: the pair gate (an IP is
 *      filed only when its SNI is one the entry's dial will
 *      use — addresses list, Akamai regex, or Bunny host),
 *      the map shape (provider ID -> single-host /32 or
 *      /128), pairsCoverDialSnis, and the pairs store
 *      (encode/parse/merge, malformed lines dropped);
 *  (2) DisableTactics=true on the CDN dial again (v1.21
 *      shape) — the cdn config JSON carries it — while
 *      direct keeps it and conduit stays tactics-ON;
 *  (3) parallel establishment, not single-entry: one
 *      startTunneling over the ordered candidates, no
 *      TargetServerEntry, the attempt-anchored deadline;
 *  (4) the stale-run generation guard: the descriptor
 *      (encode/parse), isCurrentStart / isDuplicateStart /
 *      entrySetMatches, the attempt-anchored deadline, and
 *      the actual-elapsed failure line — plus the Android
 *      wiring (descriptor before startService, guards in
 *      onStartCommand, truncate after the guards);
 *  (5) the bundled asset IS the live list: 479 lines, the
 *      Bunny entry present (b-cdn.net, CA), fastly JP only,
 *      akamai 10 (UPDATED for v1.39);
 *  (6) the pair-verification wiring: verifyDialPairs
 *      (SNIs from the dial's own entries, provider-scoped
 *      + clean + merged IPs, verifyCandidates under the
 *      pre-resolve budget, merge into the store, stamp),
 *      and the connect path (skip when fresh pairs cover
 *      the dial, loud log when none, config built with
 *      the pairs + the candidates);
 *  (7) direct (chain) and conduit still work at code level:
 *      direct keeps the range map + DisableTactics + the
 *      MahsaNG normal set + the WARP leg; conduit keeps
 *      tactics ON + the conduit set + a blank upstream;
 *      both use the single-start path, and a failed CDN
 *      dial never silently re-chains.
 */
object TestV123Model {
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
        val scannerPure = read("src/com/renamer/PsiphonAutoScannerPure.kt")
        val options = read("src/com/renamer/PsiphonOptions.kt")
        val optionsPure = read("src/com/renamer/PsiphonOptionsPure.kt")
        val guard = read("src/com/renamer/PsiphonRunGuardPure.kt")

        val fastlyHex = PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "fastly").first()
        val fastlyJson = PsiphonConfigPure.decodeServerEntry(fastlyHex)!!
        val akamaiHex = PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "akamai").first()
        val akamaiJson = PsiphonConfigPure.decodeServerEntry(akamaiHex)!!
        val bunnyHex = PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "bunny").first()
        val bunnyJson = PsiphonConfigPure.decodeServerEntry(bunnyHex)!!
        // v1.39: the live list NO LONGER carries a Cloudflare-
        // fronted entry (the v1.38 bundle's #121, 3DAEA135DE39F57F,
        // cdnjs.cloudflare.com, US, rotated out), so the
        // Cloudflare half of these checks uses a SYNTHETIC entry
        // in that exact shape (DisableSNI — no SNI to verify).
        val cloudflareEntryJson =
            """0 0 0 0 {"capabilities":["FRONTED-MEEK"],"frontingProviderID":"3DAEA135DE39F57F","meekFrontingDomain":"cdnjs.cloudflare.com","meekFrontingHost":"cdnjs.cloudflare.com","meekFrontingDisableSNI":true,"region":"US","signature":"dGVzdA=="}"""
        val cloudflareHex = PsiphonRemoteListPure.encodeHexLine(cloudflareEntryJson)
        val cloudflareJson = PsiphonConfigPure.decodeServerEntry(cloudflareHex)!!
        val autoCandidates = PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "auto", "", null)

        // ---------- (1). the pair gate: per-hostname-verified only ----------
        check("(1) dialSnisOfEntryJson: Fastly lists k+j (UPDATED for v1.39 — the first Fastly entry lists k first), Akamai is regex-generated (empty), Bunny is its host (forsonic now), Cloudflare disables SNI (empty)",
            PsiphonConfigPure.dialSnisOfEntryJson(fastlyJson) ==
                listOf("k.sni.global.fastly.net", "j.sni.global.fastly.net") &&
                PsiphonConfigPure.dialSnisOfEntryJson(akamaiJson).isEmpty() &&
                PsiphonConfigPure.dialSnisOfEntryJson(bunnyJson) ==
                    listOf("forsonic-sprine-disual.b-cdn.net") &&
                PsiphonConfigPure.dialSnisOfEntryJson(cloudflareJson).isEmpty())
        check("(1) the SNI readers: Fastly addresses list, Akamai regex (unescaped, matches the akamai pattern), Bunny host, Cloudflare DisableSNI",
            PsiphonConfigPure.meekFrontingAddressesOfEntryJson(fastlyJson).size == 2 &&
                PsiphonConfigPure.meekFrontingRegexOfEntryJson(akamaiJson)
                    ?.contains("akamai") == true &&
                PsiphonConfigPure.meekFrontingRegexOfEntryJson(akamaiJson)
                    ?.contains("\\.") == true &&
                PsiphonConfigPure.meekFrontingHostOfEntryJson(bunnyJson) ==
                    "forsonic-sprine-disual.b-cdn.net" &&
                PsiphonConfigPure.meekFrontingDisableSniOfEntryJson(cloudflareJson) &&
                !PsiphonConfigPure.meekFrontingDisableSniOfEntryJson(fastlyJson) &&
                !PsiphonConfigPure.meekFrontingDisableSniOfEntryJson(akamaiJson) &&
                !PsiphonConfigPure.meekFrontingDisableSniOfEntryJson(bunnyJson))
        check("(1) sniMatchesDial: Fastly j and k pass, another Fastly SNI does not; Akamai a477.dscna.akamai.net passes, a477.akamai.net and b477.dscna.akamai.net do not",
            PsiphonConfigPure.sniMatchesDial("j.sni.global.fastly.net", fastlyJson) &&
                PsiphonConfigPure.sniMatchesDial("k.sni.global.fastly.net", fastlyJson) &&
                !PsiphonConfigPure.sniMatchesDial("x.sni.global.fastly.net", fastlyJson) &&
                PsiphonConfigPure.sniMatchesDial("a477.dscna.akamai.net", akamaiJson) &&
                !PsiphonConfigPure.sniMatchesDial("a477.akamai.net", akamaiJson) &&
                !PsiphonConfigPure.sniMatchesDial("b477.dscna.akamai.net", akamaiJson))
        check("(1) sniMatchesDial: the Bunny host passes, another b-cdn host does not; the Cloudflare entry matches NOTHING (DisableSNI — no SNI to verify)",
            PsiphonConfigPure.sniMatchesDial("forsonic-sprine-disual.b-cdn.net", bunnyJson) &&
                !PsiphonConfigPure.sniMatchesDial("tmdb-image-prod.b-cdn.net", bunnyJson) &&
                !PsiphonConfigPure.sniMatchesDial("cdnjs.cloudflare.com", cloudflareJson) &&
                !PsiphonConfigPure.sniMatchesDial("forsonic-sprine-disual.b-cdn.net", cloudflareJson) &&
                !PsiphonConfigPure.sniMatchesDial("", fastlyJson) &&
                !PsiphonConfigPure.sniMatchesDial("j.sni.global.fastly.net", akamaiJson))
        val goodPairs = listOf(
            PsiphonConfigPure.VerifiedSniPair("23.32.1.2", "j.sni.global.fastly.net"),
            PsiphonConfigPure.VerifiedSniPair("23.32.1.3", "a477.dscna.akamai.net"),
            PsiphonConfigPure.VerifiedSniPair("45.79.200.135", "forsonic-sprine-disual.b-cdn.net"),
            PsiphonConfigPure.VerifiedSniPair("2001:db8::1", "k.sni.global.fastly.net"),
            // v1.39: the new list's third Fastly entry (DE) dials
            // m/n/quic.map — j/k alone no longer cover the auto list.
            PsiphonConfigPure.VerifiedSniPair("23.32.1.4", "m.sni.global.fastly.net"),
        )
        val map = PsiphonConfigPure.verifiedPreresolvedCidrs(goodPairs, autoCandidates)
        check("(1) verifiedPreresolvedCidrs files each IP under the provider whose dial uses its SNI (Fastly/Akamai/Bunny IDs), as single-host /32 (IPv4) and /128 (IPv6)",
            map["089D05B86ACE8D3B"]?.contains("23.32.1.2/32") == true &&
                map["089D05B86ACE8D3B"]?.contains("2001:db8::1/128") == true &&
                map["BACEC04E64813F2B"] == listOf("23.32.1.3/32") &&
                map["6B25149BBD58DBA0"] == listOf("45.79.200.135/32") &&
                map.keys == setOf("089D05B86ACE8D3B", "BACEC04E64813F2B", "6B25149BBD58DBA0"))
        check("(1) verifiedPreresolvedCidrs NEVER files an IP verified with a different SNI — the v1.13 poison shape (wrong IP under a provider ID) cannot recur",
            PsiphonConfigPure.verifiedPreresolvedCidrs(
                listOf(
                    PsiphonConfigPure.VerifiedSniPair("1.2.3.4", "example.com"),
                    PsiphonConfigPure.VerifiedSniPair("1.2.3.5", "a477.akamai.net"),
                    PsiphonConfigPure.VerifiedSniPair("1.2.3.6", "cdnjs.cloudflare.com"),
                ), autoCandidates).isEmpty())
        check("(1) pairsCoverDialSnis: the good pairs cover the whole auto list (Cloudflare is trivially covered — DisableSNI), but not without the Bunny pair or with wrong-SNI pairs only",
            PsiphonConfigPure.pairsCoverDialSnis(goodPairs, autoCandidates) &&
                !PsiphonConfigPure.pairsCoverDialSnis(goodPairs.drop(2), autoCandidates) &&
                !PsiphonConfigPure.pairsCoverDialSnis(
                    listOf(PsiphonConfigPure.VerifiedSniPair("1.2.3.4", "example.com")),
                    autoCandidates) &&
                !PsiphonConfigPure.pairsCoverDialSnis(emptyList(), autoCandidates) &&
                PsiphonConfigPure.pairsCoverDialSnis(emptyList(), listOf(cloudflareHex)))
        check("(1) the pairs store round-trips (encode/parse) and drops malformed lines (no bar, empty ip/sni, invalid IP, blank lines) and dedups",
            PsiphonConfigPure.parseVerifiedSniPairs(
                PsiphonConfigPure.encodeVerifiedSniPairs(goodPairs)) == goodPairs.distinct() &&
                PsiphonConfigPure.parseVerifiedSniPairs(
                    "1.2.3.4|j.sni.global.fastly.net\nno-bar\n|only-sni\n1.2.3.4|\n" +
                        "999.999.999.999|j.sni.global.fastly.net\n\n5.6.7.8|k.sni.global.fastly.net\n" +
                        "1.2.3.4|j.sni.global.fastly.net\n") == listOf(
                    PsiphonConfigPure.VerifiedSniPair("1.2.3.4", "j.sni.global.fastly.net"),
                    PsiphonConfigPure.VerifiedSniPair("5.6.7.8", "k.sni.global.fastly.net")) &&
                PsiphonConfigPure.encodeVerifiedSniPairs(
                    listOf(
                        PsiphonConfigPure.VerifiedSniPair("", "j.sni.global.fastly.net"),
                        PsiphonConfigPure.VerifiedSniPair("1.2.3.4", ""))) == "")
        check("(1) mergeVerifiedSniPairs: fresh first, deduped, capped at 200 (the oldest fall off, never the newest)",
            PsiphonConfigPure.mergeVerifiedSniPairs(
                listOf(PsiphonConfigPure.VerifiedSniPair("1.1.1.1", "j.sni.global.fastly.net")),
                listOf(PsiphonConfigPure.VerifiedSniPair("2.2.2.2", "k.sni.global.fastly.net"))).first().ip == "2.2.2.2" &&
                PsiphonConfigPure.mergeVerifiedSniPairs(
                    (1..250).map { PsiphonConfigPure.VerifiedSniPair("10.0.0.$it", "j.sni.global.fastly.net") },
                    emptyList()).size == 200 &&
                PsiphonConfigPure.mergeVerifiedSniPairs(
                    listOf(PsiphonConfigPure.VerifiedSniPair("1.1.1.1", "j.sni.global.fastly.net")),
                    listOf(PsiphonConfigPure.VerifiedSniPair("1.1.1.1", "j.sni.global.fastly.net"))).size == 1)
        check("(1) jsonUnescape collapses the escapes it handles (\\\\ -> \\) and PRESERVES the regex escape \\. (the regex needs the literal backslash-dot)",
            PsiphonConfigPure.jsonUnescape("a\\\\b") == "a\\b" &&
                PsiphonConfigPure.jsonUnescape("a\\.akamai\\.net") == "a\\.akamai\\.net" &&
                PsiphonConfigPure.jsonUnescape("plain") == "plain")
        check("(1) the scanner pure names the providers and their cert tokens (akamai/fastly/bunny/cloudflare)",
            PsiphonAutoScannerPure.providerNameForFrontingProviderId("BACEC04E64813F2B") == "akamai" &&
                PsiphonAutoScannerPure.providerNameForFrontingProviderId("089D05B86ACE8D3B") == "fastly" &&
                PsiphonAutoScannerPure.providerNameForFrontingProviderId("6B25149BBD58DBA0") == "bunny" &&
                PsiphonAutoScannerPure.providerNameForFrontingProviderId("3DAEA135DE39F57F") == "cloudflare" &&
                PsiphonAutoScannerPure.providerNameForFrontingProviderId("0000000000000000") == null &&
                PsiphonAutoScannerPure.certTokensForFrontingProviderId("BACEC04E64813F2B") == listOf("akamai") &&
                PsiphonAutoScannerPure.certTokensForFrontingProviderId("089D05B86ACE8D3B") == listOf("fastly") &&
                PsiphonAutoScannerPure.certTokensForFrontingProviderId("6B25149BBD58DBA0") == listOf("b-cdn", "bunny") &&
                PsiphonAutoScannerPure.certTokensForFrontingProviderId("3DAEA135DE39F57F") == listOf("cloudflare") &&
                PsiphonAutoScannerPure.certTokensForFrontingProviderId("0000000000000000").isEmpty())
        check("(1) pairsFromVerified yields a pair ONLY for entries that still carry the SNI they were verified with (sni-less entries yield nothing)",
            PsiphonAutoScannerPure.pairsFromVerified(listOf(
                PsiphonAutoScannerPure.VerifiedIp("1.2.3.4", "fastly", 10L, "j.sni.global.fastly.net"),
                PsiphonAutoScannerPure.VerifiedIp("5.6.7.8", "akamai", 20L),
                PsiphonAutoScannerPure.VerifiedIp("1.2.3.4", "fastly", 10L, "j.sni.global.fastly.net"),
            )) == listOf(PsiphonConfigPure.VerifiedSniPair("1.2.3.4", "j.sni.global.fastly.net")))
        check("(1) the pairs store key exists (PREF_VERIFIED_SNI_PAIRS) with read/write accessors in PsiphonOptions",
            optionsPure.contains("const val PREF_VERIFIED_SNI_PAIRS = \"psiphon_verified_sni_pairs\"") &&
                options.contains("fun verifiedSniPairs(ctx: Context): String") &&
                options.contains("fun setVerifiedSniPairs(ctx: Context, v: String)") &&
                options.contains("PREF_VERIFIED_SNI_PAIRS"))

        // ---------- (2). DisableTactics=true on the CDN dial again ----------
        check("(2) tacticsForMethod cdn = DisableTactics=true (v1.23: the Q7Hf tactics fetch hung at every stop), direct keeps it, conduit stays tactics-ON",
            PsiphonConfigPure.tacticsForMethod("cdn").disableTactics &&
                PsiphonConfigPure.tacticsForMethod("direct").disableTactics &&
                !PsiphonConfigPure.tacticsForMethod("conduit").disableTactics)
        check("(2) the cdn config JSON carries DisableTactics AND the pair-verified preresolved map when pairs are given",
            PsiphonConfigPure.buildConfigJson(
                "/tmp",
                limitProtocols = PsiphonOptionsPure.resolveLimitsForMethod("cdn").limitProtocols,
                establishTimeoutSeconds = PsiphonConfigPure.establishTimeoutSecondsForMethod("cdn", 120),
                disableTactics = PsiphonConfigPure.tacticsForMethod("cdn").disableTactics,
                initialLimitProtocols = PsiphonConfigPure.tacticsForMethod("cdn").initialLimitProtocols,
                initialLimitCandidateCount = PsiphonConfigPure.tacticsForMethod("cdn").initialLimitCandidateCount,
                preresolvedCidrs = map,
                targetServerEntry = "",
            ).let { json ->
                json.contains("DisableTactics") &&
                    json.contains("DNSResolverPreresolvedIPAddressCIDRs") &&
                    json.contains("23.32.1.2/32") &&
                    json.contains("BACEC04E64813F2B") &&
                    !json.contains("TargetServerEntry")
            })

        // ---------- (3). parallel establishment, not single-entry ----------
        check("(3) the service has no sequential loop left and dials ONE startTunneling over the ordered candidates",
            !service.contains("private fun runCdnDirectAttempts(") &&
                !service.contains("private fun runSwitchCdnDirectAttempts(") &&
                service.contains("val dialStartedAtMs = System.currentTimeMillis()") &&
                service.contains("val started = startOneTunnel(entriesText, myGen)"))
        check("(3) the connect logs the parallel shape (one startTunneling, peak 12) for the cdn dial",
            connect.contains("handed to the library in ONE startTunneling (parallel establishment, peak"))
        check("(3) the connect passes targetServerEntry = \"\" and the entries text is the full ordered candidate list (provider filter stays real)",
            connect.contains("targetServerEntry = \"\"") &&
                connect.contains("PsiphonConfigPure.candidatesForDial(allEntries, runMethod, provider, exitForDial") &&
                connect.contains("dialEntries = dialCandidates"))
        check("(3) the config with a blank target OMITS TargetServerEntry entirely (the parallel dial sets no single target)",
            !PsiphonConfigPure.buildConfigJson("/tmp").contains("TargetServerEntry"))
        check("(3) the wait is absolute-deadline based (waitForMethodUntil) and the switch dial uses the same parallel shape with stored pairs",
            service.contains("private fun waitForMethodUntil(deadlineMs: Long, myGen: Int): Int") &&
                service.contains("waitForMethodUntil(switchDeadlineMs, myGen)") &&
                // UPDATED for v1.27 (item 4): the switch files the
                // RANKED top pairs of the same stored set.
                // UPDATED for v1.35 (item A): the diversified pick
                // (top 6/SNI, max 3/IP, live-DNS always included).
                connect.contains("DialDiversityPure.selectDiversifiedDialPairs(switchPairs,") &&
                connect.contains("dialEntries = switchCandidates"))
        check("(3) the parallel dial keeps the provider filter REAL (only the picked provider's entries are handed to the library)",
            service.contains("PsiphonConfigPure.filterEntriesForDial(") &&
                service.contains("provider filter: \${allEntries.size} -> \${entries.size}") &&
                service.contains("only the picked provider's entries are passed"))

        // ---------- (4). the stale-run generation guard ----------
        val descriptor = PsiphonRunGuardPure.RunDescriptor(
            gen = 7, invocationId = 5L, method = "cdn", provider = "cdnedge",
            entryCount = 12, firstEntryPrefix = "abcdef0123456789", startedAtMs = 1_700_000_000_000L)
        check("(4) the descriptor round-trips (encode/parse) and parse rejects blank / malformed text",
            PsiphonRunGuardPure.parse(PsiphonRunGuardPure.encode(descriptor)) == descriptor &&
                PsiphonRunGuardPure.parse("") == null &&
                PsiphonRunGuardPure.parse("gen=7\ninvocation=5") == null &&
                PsiphonRunGuardPure.parse("gen=x\ninvocation=5\nmethod=cdn\nprovider=cdnedge\nentries=12\nfirst=ab\nstartedAtMs=1") == null &&
                PsiphonRunGuardPure.parse(null) == null)
        check("(4) isCurrentStart accepts ONLY the descriptor's own (gen, invocation) — a stale gen, a stale invocation, or a missing descriptor is NOT current",
            PsiphonRunGuardPure.isCurrentStart(descriptor, 7, 5L) &&
                !PsiphonRunGuardPure.isCurrentStart(descriptor, 6, 5L) &&
                !PsiphonRunGuardPure.isCurrentStart(descriptor, 7, 4L) &&
                !PsiphonRunGuardPure.isCurrentStart(descriptor, 6, 4L) &&
                !PsiphonRunGuardPure.isCurrentStart(null, 7, 5L))
        check("(4) isDuplicateStart identifies a repeat delivery of the run already started (and nothing else)",
            PsiphonRunGuardPure.isDuplicateStart(7, 5L, 7, 5L) &&
                !PsiphonRunGuardPure.isDuplicateStart(7, 5L, 7, 6L) &&
                !PsiphonRunGuardPure.isDuplicateStart(7, 5L, 8, 5L) &&
                !PsiphonRunGuardPure.isDuplicateStart(-1, 0L, 7, 5L))
        check("(4) entrySetMatches: same provider + count + first entry matches; any difference (or a missing descriptor) does not",
            PsiphonRunGuardPure.entrySetMatches(descriptor, "cdnedge", 12, "abcdef0123456789") &&
                !PsiphonRunGuardPure.entrySetMatches(descriptor, "fastly", 12, "abcdef0123456789") &&
                !PsiphonRunGuardPure.entrySetMatches(descriptor, "cdnedge", 11, "abcdef0123456789") &&
                !PsiphonRunGuardPure.entrySetMatches(descriptor, "cdnedge", 12, "0000000000000000") &&
                !PsiphonRunGuardPure.entrySetMatches(null, "cdnedge", 12, "abcdef0123456789"))
        check("(4) attemptDeadlineMs anchors the deadline at THAT attempt's own start — a second attempt's deadline does not inherit the first run's (the Q7Hf stale-deadline shape)",
            PsiphonRunGuardPure.attemptDeadlineMs(1_000L, 248_000L) == 249_000L &&
                PsiphonRunGuardPure.attemptDeadlineMs(2_000L, 248_000L) == 250_000L &&
                PsiphonRunGuardPure.attemptDeadlineMs(2_000L, 248_000L) !=
                    PsiphonRunGuardPure.attemptDeadlineMs(1_000L, 248_000L))
        check("(4) elapsedSeconds reports whole elapsed seconds (0.1 s is 0, never '20') and never goes negative",
            PsiphonRunGuardPure.elapsedSeconds(1_000L, 1_100L) == 0L &&
                PsiphonRunGuardPure.elapsedSeconds(1_000L, 21_000L) == 20L &&
                PsiphonRunGuardPure.elapsedSeconds(2_000L, 1_000L) == 0L)
        check("(4) the guard file name is psiphon_current_run.txt and the Android halves use it (write before startService, read + guard in onStartCommand)",
            PsiphonRunGuardPure.CURRENT_RUN_FILE == "psiphon_current_run.txt" &&
                connect.contains("fun writeCurrentRun(ctx: Context, descriptor: PsiphonRunGuardPure.RunDescriptor)") &&
                connect.contains("fun readCurrentRun(ctx: Context): PsiphonRunGuardPure.RunDescriptor?") &&
                connect.contains("writeCurrentRun(ctx, PsiphonRunGuardPure.RunDescriptor(") &&
                service.contains("PsiphonConnect.readCurrentRun(this)") &&
                service.contains("Psiphon service start IGNORED — stale start") &&
                service.contains("Psiphon service start IGNORED — duplicate start"))
        check("(4) the service log is truncated only AFTER the guards pass (a stale delivery never wipes the live run's evidence) and the invocation line survives",
            service.contains("truncate the service log file HERE (after") &&
                service.contains("log(\"Psiphon service start — invocation=\$startInvocationId gen=\$startGen\")") &&
                service.indexOf("PsiphonRunGuardPure.isCurrentStart") <
                    service.indexOf("truncate the service log file HERE (after"))

        // ---------- (5). the bundled asset IS the live list ----------
        check("(5) the bundled asset is 479 lines (the live snapshot, not the 493-entry MLM list) (UPDATED for v1.39)",
            hexLines.size == 479 &&
                PsiphonConfigPure.BUNDLED_ENTRY_COUNT_LIVE == 479)
        check("(5) the bundled asset contains exactly 1 Bunny-fronted entry (b-cdn.net, CA, the forsonic host) — the Bunny pick dials from the bundle with ZERO refresh (UPDATED for v1.39)",
            PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "bunny").size == 1 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "CA", "bunny") == 1 &&
                PsiphonConfigPure.meekFrontingHostOfEntryJson(bunnyJson) == "forsonic-sprine-disual.b-cdn.net" &&
                PsiphonConfigPure.regionOfEntryJson(bunnyJson) == "CA")
        check("(5) the bundled counts: akamai 10 (DE 2, US 6, GB 1, JP 1), fastly 3 (JP 2, DE 1, US 0, CA 0), auto/edge 14 (UPDATED for v1.39)",
            PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "akamai", "", null).size == 10 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "fastly", "JP", null).size == 2 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "fastly", "DE", null).size == 1 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "fastly", "US", null).isEmpty() &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "fastly", "CA", null).isEmpty() &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "auto", "", null).size == 14 &&
                PsiphonConfigPure.candidatesForDial(hexLines, "cdn", "cdnedge", "", null).size == 14)

        // ---------- (6). the pair-verification wiring ----------
        check("(6) verifyDialPairs exists: SNIs from the dial's own entries (addresses / regex-stored-or-generated / host), DisableSNI skipped, provider-scoped + clean + merged IPs, verifyCandidates under the pre-resolve budget",
            scanner.contains("fun verifyDialPairs(") &&
                scanner.contains("PsiphonConfigPure.meekFrontingAddressesOfEntryJson(json)") &&
                scanner.contains("PsiphonConfigPure.meekFrontingRegexOfEntryJson(json)") &&
                scanner.contains("PsiphonConfigPure.meekFrontingHostOfEntryJson(json)") &&
                scanner.contains("PsiphonConfigPure.meekFrontingDisableSniOfEntryJson(json)") &&
                scanner.contains("PsiphonAutoScannerPure.verifyCandidates(") &&
                // UPDATED for v1.27 (item 4): the connect-time verify
                // has its own short budget (DIAL_VERIFY_BUDGET_MS, 8 s)
                // + early stop; background callers pass the 15 s one.
                scanner.contains("budgetMs: Long = DIAL_VERIFY_BUDGET_MS") &&
                scanner.contains("budgetMs = budgetMs") &&
                scanner.contains("PsiphonOptions.cdnEdgeIpsForProvider(appCtx, provider)"))
        check("(6) verifyDialPairs merges the fresh pairs into the store, stamps the preresolve, and logs that ONLY these pairs feed the map",
            scanner.contains("PsiphonConfigPure.mergeVerifiedSniPairs(stored, pairs)") &&
                scanner.contains("PsiphonOptions.setVerifiedSniPairs(appCtx, PsiphonConfigPure.encodeVerifiedSniPairs(merged))") &&
                scanner.contains("stampPreresolve(appCtx)") &&
                scanner.contains("the preresolved map files ONLY these"))
        check("(6) the connect runs the pair verification for CDN on its own thread, skips it when fresh (< 1 h) pairs already cover the dial, and falls back to the stored pairs",
            connect.contains("PsiphonAutoScanner.verifyDialPairs(ctx, cdnCandidates, log)") &&
                connect.contains("pairsCoverDialSnis(storedPairs, cdnCandidates)") &&
                connect.contains("fresh (< 1 h) verified (IP, SNI) pairs already cover this dial") &&
                connect.contains("pairResult[0] = storedPairs"))
        check("(6) an empty pair set is logged LOUDLY and takes the ONE bounded last-resort dial (UPDATED for v1.37: never a silent fake map, and never an absolute refusal any more — log mKXh: a fresh install (empty stores) failed fast on every provider; the log text lives in LastResortDialPure.logLine, pinned in TestV137Model; the config is still built with the pairs + the candidates when pairs exist)",
            connect.contains("log(LastResortDialPure.logLine(display))") &&
                // UPDATED for v1.27 (item 4): the config gets the
                // RANKED pairs (top per SNI, last-good first).
                connect.contains("verifiedPairs = rankedPairs") &&
                connect.contains("dialEntries = dialCandidates") &&
                config.contains("verifiedPairs: List<PsiphonConfigPure.VerifiedSniPair> = emptyList()") &&
                config.contains("dialEntries: List<String> = emptyList()"))
        check("(6) runScan / runProviderScan record pairs into the store after verifying (the settings scan feeds the same store the dial reads)",
            scanner.contains("PsiphonAutoScannerPure.pairsFromVerified(") &&
                scanner.contains("PsiphonConfigPure.mergeVerifiedSniPairs("))

        // ---------- (7). direct (chain) and conduit still work ----------
        check("(7) direct keeps the range map + DisableTactics + the MahsaNG normal set + the WARP leg upstream (the chain is the one thing that worked — untouched)",
            configPure.contains("fun upstreamForMethod(") &&
                PsiphonConfigPure.upstreamForMethod("direct", "127.0.0.1:1819") == "socks5://127.0.0.1:1819" &&
                PsiphonConfigPure.tacticsForMethod("direct").disableTactics &&
                PsiphonOptionsPure.resolveLimitsForMethod("direct").limitProtocols ==
                    PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL &&
                connect.contains("CHAINED via WARP leg (method direct — the only method that chains)"))
        check("(7) conduit keeps tactics ON + the conduit set + a blank upstream, and dials direct (no leg)",
            !PsiphonConfigPure.tacticsForMethod("conduit").disableTactics &&
                PsiphonOptionsPure.resolveLimitsForMethod("conduit").limitProtocols ==
                    PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT &&
                PsiphonConfigPure.upstreamForMethod("conduit", "127.0.0.1:1819") == "" &&
                connect.contains("DIRECT dial, no WARP leg (method"))
        check("(7) a failed CDN dial NEVER silently re-chains (the failure text + the per-method gate say so)",
            connect.contains("a failure here NEVER silently re-chains") &&
                connect.contains("NOT dialling another provider, NOT falling back to the WARP chain") &&
                service.contains("a switch must never silently") &&
                service.contains("re-chain or switch provider") &&
                !connect.contains("fallbackToWarp") &&
                !service.contains("fallbackToWarp"))
        check("(7) direct / conduit use the same single-start path (no loop, no target) — the dialEntries for non-cdn are the filtered list as-is",
            service.contains("val dialEntries: List<String> = if (method == PsiphonMethodsPure.METHOD_CDN)") &&
                connect.contains("if (runMethod == PsiphonMethodsPure.METHOD_CDN) dialCandidates else entries"))

        println("== TestV123Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
