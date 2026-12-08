package com.renamer

import java.io.File

/** فری‌نت ساده — v1.25 MODEL pins (TestV125Model).
 *
 * Pure JVM, no Android: the new v1.25 pures compile for real
 * and run (MeekDemotionPure, AutoPrepPure, the Bunny branch in
 * ConnectTracePure, dnsExtraCandidates in PsiphonAutoScannerPure);
 * everything Android-bound (the scanner, the connect path, the
 * :psiphon service, the config builder, AutoPrep, the home
 * wiring) is pinned by exact anchors in the live tree, the
 * FreeNet-suite way. No network use. Expect 0 FAIL.
 *
 * What it pins (the user's authoritative speed design, 2026-12-06
 * ~19:18 + the Bunny log jQx8 + the v1.24 speed investigation):
 *  (1) BUNNY LABEL — frontingPartName returns "Bunny" for the
 *      Bunny provider ID 6B25149BBD58DBA0 even with an EMPTY SNI
 *      (both jQx8 wins carried the ID with no meekSNIServerName,
 *      so the old SNI fallback never fired and the summary
 *      printed "CDN edge IP"); the stale "Bunny has none" comment
 *      is gone; Akamai/Fastly/edge/blank are unchanged (and the
 *      home method box then renders "سایفون + bunny", pinned in
 *      TestV124Home (d) via HomeMethodLabelPure).
 *  (2) MEEK-FAILURE DEMOTION — counts + decay, never one-strike:
 *      1 failure never demotes (143.244.50.90 failed 302 then
 *      connected); 3 failures in 24 h demote; older failures
 *      decay; each SNI keeps >= 2 IPs (floor), restoring the
 *      least-failed first; a group smaller than the floor is
 *      never emptied.
 *  (3) DNS-RESOLVED EXTRA CANDIDATES — the pure builder carries
 *      the exact SNI + tokens per candidate, dedups against the
 *      stored-IP candidates, drops IPv6/invalid answers; the
 *      TLS gate itself is the verifyCandidates call (anchor).
 *  (4) AUTO-PREP — the user's exact message text; the
 *      prep-needed / FRESH truth tables (FRESH = stored pairs
 *      non-empty AND preresolveFresh < 1 h AND pairsCoverDialSnis
 *      AND the stamped network key matches).
 *  (5) The Android wiring anchors: network-key stamp + skip-path
 *      check; the scan self-skip fix; verifyDialPairs' DNS +
 *      demotion hooks; the failure refresh (i)/(ii)/(iii);
 *      POLL_MS 200; the upload-loop cap; the gateway-scan skip +
 *      memo; the probe/region overlap; the meek-failure hook;
 *      the read-path demotion filter; the first-run scan skip;
 *      the prep lanes + their do-not-touch list (no runFetch,
 *      no first_run_setup_done, no stopWarmSession).
 */
object TestV125Model {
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
        val trace = read("src/com/renamer/ConnectTracePure.kt")
        val scanner = read("src/com/renamer/PsiphonAutoScanner.kt")
        val connect = read("src/com/renamer/PsiphonConnect.kt")
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val config = read("src/com/renamer/PsiphonConfig.kt")
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        val prep = read("src/com/renamer/AutoPrep.kt")

        // ---------- (1). Bunny label ----------
        check("(1) Bunny provider ID + empty SNI renders \"Bunny\" (the jQx8 shape: ID present, SNI blank)",
            ConnectTracePure.frontingPartName("6B25149BBD58DBA0", "") == "Bunny")
        check("(1) Bunny ID is case-insensitive, and the SNI fallback is no longer the only path",
            ConnectTracePure.frontingPartName("6b25149bbd58dba0", "") == "Bunny" &&
                ConnectTracePure.frontingPartName("6B25149BBD58DBA0", "x.b-cdn.net") == "Bunny")
        check("(1) the Bunny constant reuses the scanner's ID (the two can never drift apart)",
            ConnectTracePure.FRONTING_BUNNY_ID == PsiphonAutoScannerPure.BUNNY_PROVIDER_ID &&
                ConnectTracePure.FRONTING_BUNNY_ID == "6B25149BBD58DBA0")
        check("(1) Akamai / Fastly / unknown-ID / blank are unchanged",
            ConnectTracePure.frontingPartName("BACEC04E64813F2B", "") == "Akamai" &&
                ConnectTracePure.frontingPartName("089D05B86ACE8D3B", "") == "Fastly" &&
                ConnectTracePure.frontingPartName("DEADBEAF00000000", "") == "CDN edge IP" &&
                ConnectTracePure.frontingPartName("", "") == "")
        check("(1) the stale \"Bunny has none\" comment is gone (Bunny HAS a provider ID)",
            !trace.contains("Bunny has none"))

        // ---------- (2). Meek-failure demotion (pure) ----------
        val oneFailure = MeekDemotionPure.recordFailure(emptyMap(), "1.2.3.4", 1000L)
        check("(2) a single failure NEVER demotes (143.244.50.90 failed 302 then connected)",
            MeekDemotionPure.demotedIps(oneFailure, 2000L).isEmpty() &&
                MeekDemotionPure.failureCount(oneFailure, "1.2.3.4", 2000L) == 1)
        var three = emptyMap<String, List<Long>>()
        three = MeekDemotionPure.recordFailure(three, "1.2.3.4", 1000L)
        three = MeekDemotionPure.recordFailure(three, "1.2.3.4", 2000L)
        three = MeekDemotionPure.recordFailure(three, "1.2.3.4", 3000L)
        check("(2) 3 failures in 24 h demote; the threshold is 3, the window is 24 h",
            MeekDemotionPure.DEMOTE_AFTER_FAILURES == 3 &&
                MeekDemotionPure.FAILURE_WINDOW_MS == 24L * 60 * 60 * 1000 &&
                MeekDemotionPure.demotedIps(three, 4000L) == setOf("1.2.3.4"))
        check("(2) decay: failures older than 24 h stop counting (the same IP is clean again)",
            MeekDemotionPure.demotedIps(three, 3000L + 24L * 60 * 60 * 1000 + 1L).isEmpty() &&
                MeekDemotionPure.prunedFailures(three, 3000L + 24L * 60 * 60 * 1000 + 1L).isEmpty())
        check("(2) encode/decode round-trips (the file store's format)",
            MeekDemotionPure.decodeFailures(MeekDemotionPure.encodeFailures(three)) == three &&
                MeekDemotionPure.decodeFailures("garbage;1.2.3.4=1000,2000;bad-ip=5") ==
                    mapOf("1.2.3.4" to listOf(1000L, 2000L)))
        val groups = mapOf("sni-a" to listOf("1.1.1.1", "2.2.2.2", "3.3.3.3"))
        var bothBad = emptyMap<String, List<Long>>()
        for (t in listOf(100L, 200L, 300L)) bothBad = MeekDemotionPure.recordFailure(bothBad, "1.1.1.1", t)
        for (t in listOf(400L, 500L, 600L)) bothBad = MeekDemotionPure.recordFailure(bothBad, "2.2.2.2", t)
        val kept = MeekDemotionPure.keptIpsBySni(groups, bothBad, 1000L)
        check("(2) floor: each SNI keeps >= 2 IPs, restoring the least-failed first (oldest last failure wins the tie)",
            MeekDemotionPure.FLOOR_PER_SNI == 2 &&
                kept["sni-a"] == setOf("3.3.3.3", "1.1.1.1"))
        val tiny = mapOf("sni-b" to listOf("9.9.9.9"))
        var tinyBad = emptyMap<String, List<Long>>()
        for (t in listOf(100L, 200L, 300L)) tinyBad = MeekDemotionPure.recordFailure(tinyBad, "9.9.9.9", t)
        check("(2) floor never empties a group smaller than the floor (a lone demoted IP stays)",
            MeekDemotionPure.keptIpsBySni(tiny, tinyBad, 1000L)["sni-b"] == setOf("9.9.9.9"))
        check("(2) no failures -> the groups pass through unchanged",
            MeekDemotionPure.keptIpsBySni(groups, emptyMap(), 1000L)["sni-a"] ==
                setOf("1.1.1.1", "2.2.2.2", "3.3.3.3"))

        // ---------- (3). DNS-resolved extra candidates (pure) ----------
        val extras = PsiphonAutoScannerPure.dnsExtraCandidates(
            snisByProvider = mapOf("bunny" to setOf("a.b-cdn.net")),
            tokensByProvider = mapOf("bunny" to listOf("bunny-token", "bunny")),
            resolvedBySni = mapOf("a.b-cdn.net" to listOf("1.2.3.4", "10.10.34.36", "5.6.7.8", "2001:db8::1", "bad")),
            alreadyHave = setOf("1.2.3.4|a.b-cdn.net"),
        )
        // UPDATED for v1.43 (B16, approved): a private / bogon answer
        // (10.10.34.36, the sinkhole) is no longer even OFFERED — it is
        // dropped as poisoned DNS. A public unverified answer is still
        // only a candidate (it must pass the TLS check).
        check("(3) DNS extras (UPDATED for v1.43 B16): the bogon sinkhole answer is DROPPED; a public answer is OFFERED (never trusted raw); dedup/IPv6/invalid dropped",
            extras.size == 1 && extras[0].ip == "5.6.7.8")
        check("(3) DNS extras carry the exact SNI + cert tokens (the TLS check they must pass)",
            extras[0].provider == "bunny" && extras[0].sni == "a.b-cdn.net" &&
                extras[0].certTokens == listOf("bunny-token", "bunny"))
        check("(3) DNS extras: no tokens for a provider -> no candidates from it",
            PsiphonAutoScannerPure.dnsExtraCandidates(
                snisByProvider = mapOf("bunny" to setOf("a.b-cdn.net")),
                tokensByProvider = emptyMap(),
                resolvedBySni = mapOf("a.b-cdn.net" to listOf("1.2.3.4")),
                alreadyHave = emptySet(),
            ).isEmpty())

        // ---------- (4). Auto-prep (pure) ----------
        check("(4) the prep message is the user's EXACT wording (2026-12-06 ~19:18)",
            AutoPrepPure.PREP_MESSAGE_FA == "اتصال بار اول کمی زمانبر هست، صبر کنید")
        check("(4) prepNeeded: needed unless BOTH the identity is ready AND the pairs are FRESH",
            AutoPrepPure.prepNeeded(false, false) &&
                AutoPrepPure.prepNeeded(true, false) &&
                AutoPrepPure.prepNeeded(false, true) &&
                !AutoPrepPure.prepNeeded(true, true))
        check("(4) FRESH needs all four: stored pairs + <1 h + covering + same network",
            AutoPrepPure.pairsFreshAndCovering(true, true, true, true) &&
                !AutoPrepPure.pairsFreshAndCovering(false, true, true, true) &&
                !AutoPrepPure.pairsFreshAndCovering(true, false, true, true) &&
                !AutoPrepPure.pairsFreshAndCovering(true, true, false, true) &&
                !AutoPrepPure.pairsFreshAndCovering(true, true, true, false))

        // ---------- (5a). Network-key stamp + skip path ----------
        check("(5a) stampPreresolve writes the network key alongside the stamp (item 3)",
            scanner.contains("PREF_PRERESOLVE_NETWORK_KEY = \"psiphon_preresolve_network_key\"") &&
                scanner.contains("NetworkProfile.currentKey(ctx)") &&
                scanner.contains("fun preresolveNetworkMatches(ctx: Context): Boolean"))
        check("(5a) the skip path requires the network key to match (CDN + conduit branches)",
            // UPDATED for v1.27: + the CDN auto ladder's one-shot
            // verify (the same network-key rule) = 3 sites.
            // UPDATED for v1.38: + the thin-set log guard in the
            // fresh-skip's else branch (it re-tests the same rule
            // before logging that a fresh set was too thin to skip
            // — not a skip site, but the same network-key rule) = 4.
            connect.split("PsiphonAutoScanner.preresolveNetworkMatches(ctx)").size - 1 == 4)
        check("(5a) a dial failure with the cached set invalidates the stamp (FAILURE (i))",
            scanner.contains("fun invalidatePreresolve(ctx: Context)") &&
                connect.contains("usedCachedPairs = true") &&
                connect.contains("refreshPairsInBackground(ctx, cdnCandidates, log, verifyFirst = true)"))

        // ---------- (5b). Scan self-skip fix ----------
        check("(5b) preResolveFrontingHosts exempts the scan's own call from the scanning guard",
            scanner.contains("bypassScanGuard: Boolean = false") &&
                scanner.contains("if (scanning.get() && !bypassScanGuard)"))
        check("(5b) runScan + runProviderScan both pass bypassScanGuard = true (their pre-resolve is no longer skipped)",
            scanner.split("bypassScanGuard = true").size - 1 == 2)
        check("(5b) the pre-resolve's merged-store write is now under storeLock (the guard no longer serialises it)",
            scanner.contains("synchronized(storeLock)") &&
                scanner.indexOf("synchronized(storeLock)", scanner.indexOf("if (all.isNotEmpty() && writeMerged)")) >
                    scanner.indexOf("if (all.isNotEmpty() && writeMerged)"))

        // ---------- (5c). verifyDialPairs: DNS extras + demotion ----------
        check("(5c) verifyDialPairs adds DNS-resolved extras via the pure builder (same TLS check applies) (UPDATED for v1.37: the resolve calls carry the log — DoH observability, log mKXh had ZERO DoH lines) (UPDATED for v1.38: the per-SNI resolveOneHost(sni, log) calls moved into resolveHostsParallel — the dial SNIs now resolve in parallel (8 threads, 10 s), and the log still rides along through resolveOneHost(h, log) inside the parallel helper)",
            scanner.contains("PsiphonAutoScannerPure.dnsExtraCandidates(snisByProvider, tokensByProvider, resolvedBySni, alreadyHave)") &&
                scanner.contains("resolveHostsParallel(snisToResolve, log)") &&
                scanner.contains("resolveOneHost(h, log)") &&
                scanner.contains("PsiphonAutoScannerPure.verifyCandidates("))
        check("(5c) verifyDialPairs applies the demotion floor filter before verifying",
            scanner.contains("MeekDemotionPure.keptIpsBySni(groups, readMeekFailures(appCtx), System.currentTimeMillis())") &&
                scanner.contains("dialCandidates"))
        check("(5c) the meek-failure store exists (file-backed, cross-process) + the refresh helper",
            scanner.contains("fun recordMeekFailure(ctx: Context, ip: String)") &&
                scanner.contains("MEEK_FAILURES_FILE = \"psiphon_meek_failures.txt\"") &&
                scanner.contains("fun refreshPairsInBackground(") &&
                scanner.contains("verifyFirst: Boolean = true"))

        // ---------- (5d). Failure refresh triggers in the connect path ----------
        check("(5d) FAILURE (ii): a verify that covers nothing triggers a background re-scan (verify-first skipped — it just ran)",
            connect.contains("refreshPairsInBackground(ctx, cdnCandidates, log, verifyFirst = false)"))
        check("(5d) FAILURE (iii): zero dialable candidates for the pick triggers a background re-scan (failure stays visible)",
            connect.contains("refreshPairsInBackground(ctx, emptyList(), log, verifyFirst = false)"))
        check("(5d) FAILURE (i) fires on both dial-failure exits (failed| + timeout), never on cancel",
            // v1.26: + the CDN-edge no-coverage failure (verify first) = 3.
            // UPDATED for v1.36: + the 0-pair fail-fast (cached-pairs skip path) = 4.
            // UPDATED for v1.37: the 0-pair branch no longer fails
            // fast (it takes the bounded last-resort dial instead,
            // and a failed last-resort dial refreshes via FAILURE
            // (i) itself when the cached set was used) = 3.
            connect.split("refreshPairsInBackground(ctx, cdnCandidates, log, verifyFirst = true)").size - 1 == 3 &&
                connect.contains("usedCachedPairs && !SimpleConnect.cancelled"))

        // ---------- (5e). Poll faster + upload cap ----------
        check("(5e) POLL_MS is 200 ms (was 500)",
            connect.contains("private const val POLL_MS = 200L"))
        check("(5e) the upload write loop is capped by elapsed time (15 s), mirroring the download deadline",
            simple.contains("if (System.nanoTime() - start > timeoutMs * 1_000_000L) return -1.0"))

        // ---------- (5f). WARP gateway-scan skip + memo ----------
        check("(5f) pickFastestGateway skips the sweep when the record gateway has a fresh (<= 7-day) speed sample",
            simple.contains("WarpSpeedMemory.speedFor(ctx, recordGateway)") &&
                simple.contains("recordSpeed > 0") &&
                simple.contains("dialling it directly"))
        check("(5f) the skip never fires for a TLS-refused record gateway or a warm session on another gateway",
            simple.contains("recordGateway.trim() !in tlsRefusedEarly") &&
                simple.contains("(warmGwEarly == null || warmGwEarly == recordGateway)"))
        check("(5f) the scan winner is memoised 120 s, keyed by network (both call sites share pickFastestGateway)",
            simple.contains("SCAN_MEMO_TTL_MS = 120_000L") &&
                simple.contains("scanMemoNetworkKey") &&
                simple.contains("scanMemoWinner = winner"))

        // ---------- (5g). Probe / region overlap ----------
        // (UPDATED for v1.39: startTrafficVerify was renamed
        // startTunnelJudge — the freeport judge — same ordering.)
        check("(5g) the traffic probe starts BEFORE the region wait (SOCKS already listening: port checked in onConnected)",
            service.indexOf("startTunnelJudge()") < service.indexOf("regionLock.wait(REGION_WAIT_MS)"))
        check("(5g) the verdict still waits for the region (regionWaitDone, bounded REGION_WAIT_MS + 5 s) — the exit stamp reads the final region",
            service.contains("regionWaitDone = true") &&
                service.contains("REGION_WAIT_MS + 5_000L") &&
                service.contains("while (!regionWaitDone && connectedRegionCode.isBlank()"))
        check("(5g) the region wait itself is UNCHANGED (3_000 ms — the region genuinely arrives ~3.06 s after TUN)",
            service.contains("REGION_WAIT_MS = 3_000L"))

        // ---------- (5h). Meek-failure hook in the service ----------
        check("(5h) onDiagnosticMessage maps ConnectingServer diagnosticID -> DNSPreresolved IP (latest-wins, bounded 64)",
            service.contains("diagnosticIpById") &&
                service.contains("diagnosticIpById[id] = cleanIp") &&
                service.contains("diagnosticIpById.size > 64"))
        check("(5h) \"failed to connect to <id>\" counts the mapped IP toward demotion (no map -> counts nothing)",
            service.contains("failed to connect to ") &&
                service.contains("PsiphonAutoScanner.recordMeekFailure(this, failedIp)"))

        // ---------- (5i). Read-path demotion filter at the producers ----------
        check("(5i) the read-path filter lives in the scanner (filterDemotedPairs) and the dial filters where pairs ENTER it (connect skip + fallback re-read + switch + the (ii) coverage check)",
            scanner.contains("fun filterDemotedPairs(") &&
                // UPDATED for v1.35 (item B): the pair-level filter
                // shares the same clock (now) as the IP-level one.
                scanner.contains("MeekDemotionPure.keptIpsBySni(groups, failures, now)") &&
                // UPDATED for v1.27: + the CDN auto ladder's two
                // reads (before / after its one verify) = 6 sites.
                // UPDATED for v1.33: + the pinned-provider rotation's read (cdnRotationInfo) = 7 sites.
                // UPDATED for v1.35: + the fresh-skip re-read after
                // the live-DNS top-up = 8 sites.
                // UPDATED for v1.44 (Issue 3): + the ladder step's
                // pre-wait thin read (the Akamai step's stored set
                // is checked BEFORE its verify wait) = 9 sites.
                connect.split("PsiphonAutoScanner.filterDemotedPairs(ctx,").size - 1 == 9)
        check("(5i) preresolvedForDial stays EXACTLY as v1.23 pinned it (the old V122 pin guards the pair-only gate verbatim)",
            !config.contains("filterDemotedPairs") &&
                config.contains("PsiphonConfigPure.verifiedPreresolvedCidrs(verifiedPairs, dialEntries)"))

        // ---------- (5j). First-run scan skip ----------
        check("(5j) runFirstRunConnect skips its scan when prep already left the pairs FRESH (uses the cache, never re-scans)",
            simple.contains("AutoPrep.pairsReady(ctx)") &&
                simple.contains("pairsAlreadyReady") &&
                simple.contains("skipping the first-run scan"))

        // ---------- (5k). AutoPrep lanes + do-not-touch list ----------
        check("(5k) UPDATED for v1.31: the WARP lane is GONE — prep never registers WARP (no ensure, no identity load)",
            !prep.contains("WarpIdentity.ensure(") &&
                !prep.contains("SimpleConnect.loadWarpIdentities(appCtx)") &&
                prep.contains("if (!WarpTriggerGatePure.LAUNCH_BUILDS_WARP) latch.countDown()"))
        check("(5k) the Psiphon lane scans THEN verifies pairs (the scan alone never stamps preresolve)",
            prep.contains("PsiphonAutoScanner.scanAndFillSync(appCtx)") &&
                // UPDATED for v1.27: named log + full 15 s budget,
                // no early stop (background prep).
                prep.contains("PsiphonAutoScanner.verifyDialPairs(appCtx, entries, log = ") &&
                prep.indexOf("scanAndFillSync(appCtx)") < prep.indexOf("verifyDialPairs(appCtx, entries"))
        check("(5k) prep NEVER runs the full fetch, NEVER sets first_run_setup_done, NEVER stops a warm session",
            !prep.contains("runFetch") &&
                !prep.contains("setFirstRunSetupDone") &&
                !prep.contains("first_run_setup_done") &&
                !prep.contains("stopWarmSession"))
        check("(5k) prep is single-flight + session-once (never shown again in the same session once dismissed)",
            prep.contains("prepRunning.compareAndSet(false, true)") &&
                prep.contains("prepDoneThisSession = true"))

        // ---------- (5l). Home message wiring ----------
        check("(5l) the home shows the prep message only in auto mode, only while prep is not done, only with no live session",
            home.contains("fun maybeStartAutoPrep()") &&
                home.contains("SimpleConnect.homeMethod(this) != SimpleConnect.METHOD_AUTO") &&
                home.contains("AutoPrep.isPrepDone(this)") &&
                home.contains("SimpleConnect.liveEngine(this) != null") &&
                home.contains("setStatus(L(AutoPrepPure.PREP_MESSAGE_FA, AutoPrepPure.PREP_MESSAGE_EN))"))
        check("(5l) refreshState never overwrites the prep message; a connect tap clears it (prep keeps running)",
            home.contains("!prepMessageShowing") &&
                home.contains("prepMessageShowing = false"))

        println("== TestV125Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
