package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.38 pins (TestV138Model).
 *
 * Pure JVM: V138Pure (FreshSkipPure, VerifyFloorPure,
 * PinnedLastResortPure, NegativeDnsCache, ParallelDnsPure,
 * WarpVerifyBudgetPure, WarpVerifyCandidatesPure,
 * WarpFailMessagePure) + the v1.33 SingleServerFailFastPure
 * 302 extension, fed with the exact lines of device log M8F4
 * (2026-12-07 19:13–19:29 Tehran, v1.37, 401 lines,
 * 0 ConnectedServer):
 *
 * - 19:13:55, pinned Akamai: "pair verify: skipped — fresh
 *   (< 1 h) verified (IP, SNI) pairs already cover this dial
 *   (1 pairs)" — then a 28 s dial on that ONE pair (95.100.0.16)
 *   that died on every entry (meek 302 x2, TLS timeout, meek
 *   closed, QUIC timeout, TCP i/o timeout). A 1-pair set is
 *   never skippable any more.
 * - 19:15:32, AutoPrep verify: "0 pairs verified in 16 ms
 *   (budget 15 s)"; 19:19:04 "0 pairs verified in 1 ms";
 *   19:19:24 "0 pairs verified in 0 ms" — v1.36 verified 16–51
 *   pairs in 408 ms–5027 ms. A 0 ms verify means NO TLS check
 *   ran: the Akamai dial IP-demoted the store's only IP (failed
 *   meek under 10+ SNIs), so dropDemotedCandidates emptied every
 *   later verify set and the per-SNI floor never restores
 *   IP-demoted pairs. The verify floor restores the least-suspect
 *   pairs for the TLS check ONLY.
 * - ZERO "last-resort" lines in the whole log: pinned Fastly,
 *   Bunny and edge all end "NO verified (IP, SNI) pairs for this
 *   dial — NOT dialling" (tap totals 15 s each), although v1.37
 *   fix C claimed pinned 0-pair dials dial once on library DNS.
 *   The pinned path wires tierMode=true while LastResortDialPure
 *   models a pinned dial as non-tier — the wired decision is
 *   PinnedLastResortPure.
 * - 19:13:53–19:16:02, pinned Akamai tap total 127 s: ~98 s
 *   spent SEQUENTIALLY resolving ~30 Akamai hostnames (~14–19 s
 *   each, most "no answer"), THEN the 28 s dial. The same ~25
 *   dead hostnames were re-resolved on every tap (19:18:52,
 *   19:19:02, 19:19:24, 19:19:34, 19:20:54, 19:21:26, 19:22:29,
 *   19:22:43, 19:29:13). Dial SNIs now resolve in parallel
 *   (8 threads, 10 s total) with a 10-min negative cache.
 * - 19:15:36.90 + 19:15:59.29: "unexpected status code: 302
 *   instead of 200" (2x) — a meek 302 now kills a single-server
 *   run like a 404.
 * - WARP x3 taps (19:18:56, 19:19:47, 19:21:17), all identical:
 *   "WARP fetch failed (identity enrolled=false, records=0,
 *   fetch took ~47 s, registration not finished, budget
 *   reached, connect-ip 400=0 on 0 gateway(s), 200=0)". The
 *   enroll-IP verify's waves (~38 s) + sweep fallback (45 s)
 *   could never fit the 45 s REG budget, so POST
 *   /v0a4471/reg NEVER ran. The verify now runs on the REG-phase
 *   deadline (45 s minus a 24 s POST reserve) and probes the
 *   scan's cached responders; a failed verify falls through to
 *   ONE direct registration attempt; the failure line names the
 *   real phase (45 s + endpoint, never "2 minutes").
 *
 * The Android wiring (fresh-skip eligibility, verify floor +
 * stage counts, pinned last-resort, parallel DNS + negative
 * cache, 302 log line, WARP verify deadline + scan responders +
 * direct-attempt fall-through + phase-accurate message) is pinned
 * by exact anchors. v1.34 (pin lock, two-step picker, AWG
 * preload), v1.35 (pair diversification, demotion memory,
 * meek-404 instant-kill, 12 s tier budgets), v1.36 (DoH
 * discovery, per-IP demotion) and v1.37 (scan streaming,
 * edge empty-store rule, last-resort dial, DoH observability)
 * are UNTOUCHED except where the new behaviour is intended
 * (see the UPDATED pins). Expect 0 FAIL.
 */
object TestV138Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()

    private fun pair(ip: String, sni: String) = PsiphonConfigPure.VerifiedSniPair(ip, sni)
    private fun cand(ip: String, sni: String, provider: String = "akamai") =
        PsiphonAutoScannerPure.ScanCandidate(ip, provider, sni, "tok-$sni")

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val home = read(S + "SimpleHomeActivity.kt")
        val psiphon = read(S + "PsiphonConnect.kt")
        val scanner = read(S + "PsiphonAutoScanner.kt")
        val service = read(S + "PsiphonVpnService.kt")
        val warpFree = read(S + "WarpFree.kt")
        val simpleConnect = read(S + "SimpleConnect.kt")
        val v133 = read(S + "V133Pure.kt")
        val v137 = read(S + "V137Pure.kt")
        val v138 = read(S + "V138Pure.kt")

        val AK = PsiphonMethodsPure.CDN_AKAMAI
        val FA = PsiphonMethodsPure.CDN_FASTLY
        val BU = PsiphonMethodsPure.CDN_BUNNY
        val ED = PsiphonMethodsPure.CDN_EDGE

        // ---------- (A) the fresh-skip needs a real set, and the verify floor ----------
        check("(A) a 1-pair fresh set is NOT skippable (log M8F4 19:13:55: 1 pair skipped, then 28 s of dying on it)",
            !FreshSkipPure.skipEligible(listOf(pair("95.100.0.16", "a1065.na.akamai.net"))))
        check("(A) 3 pairs on 2 IPs ARE skippable",
            FreshSkipPure.skipEligible(listOf(
                pair("95.100.0.16", "a1065.na.akamai.net"),
                pair("95.100.0.16", "a1066.na.akamai.net"),
                pair("23.44.201.143", "a1067.na.akamai.net"))))
        check("(A) 3 pairs on 1 IP are NOT skippable (one dead edge empties the set)",
            !FreshSkipPure.skipEligible(listOf(
                pair("95.100.0.16", "a1065.na.akamai.net"),
                pair("95.100.0.16", "a1066.na.akamai.net"),
                pair("95.100.0.16", "a1067.na.akamai.net"))))
        check("(A) 2 pairs on 2 IPs are NOT skippable (below the 3-pair minimum)",
            !FreshSkipPure.skipEligible(listOf(
                pair("95.100.0.16", "a1065.na.akamai.net"),
                pair("23.44.201.143", "a1067.na.akamai.net"))))
        check("(A) distinctIpCount counts IPs, not pairs",
            FreshSkipPure.distinctIpCount(listOf(
                pair("95.100.0.16", "a1065.na.akamai.net"),
                pair("95.100.0.16", "a1066.na.akamai.net"),
                pair("23.44.201.143", "a1067.na.akamai.net"))) == 2)
        check("(A) the ineligible log line names the thin set (1 pair, 1 IP)",
            FreshSkipPure.ineligibleLogLine(1, 1).contains("1 verified pair(s)") && FreshSkipPure.ineligibleLogLine(1, 1).contains("1 IP(s)"))
        // Log M8F4, 19:15:32: the Akamai dial IP-demoted 95.100.0.16
        // (failed meek under 10+ SNIs) — the store's only IP — so
        // every later verify checked nothing in 0 ms.
        val now = 1_000_000_000L
        val akamaiSnis = (1..10).map { "a106$it.na.akamai.net" }
        var failures: Map<String, List<Long>> = emptyMap()
        for (sni in akamaiSnis) failures = PairDemotionPure.recordFailure(failures, "95.100.0.16", sni, now - 60_000)
        check("(A) the M8F4 case: 10 SNI failures IP-demote 95.100.0.16 (2+ SNI rule)",
            PairDemotionPure.demotedIps(failures, now).contains("95.100.0.16"))
        val m8f4Candidates = akamaiSnis.map { cand("95.100.0.16", it) }
        val restored = VerifyFloorPure.restoreForCheck(m8f4Candidates, failures, now)
        check("(A) the verify floor restores 1 pair per SNI for the TLS check ONLY (10 SNIs -> 10 restored)",
            restored.size == 10 && restored.all { it.ip == "95.100.0.16" } &&
                restored.map { it.sni }.toSet() == akamaiSnis.toSet())
        check("(A) the floor restores the least-suspect pair first: an IP-demoted-only pair (no failure under its own SNI) wins over a pair that failed under that SNI",
            run {
                var f2: Map<String, List<Long>> = emptyMap()
                // IP Y is IP-demoted (failed under 2 other SNIs) but never under sni1.
                f2 = PairDemotionPure.recordFailure(f2, "23.44.201.143", "a2000.na.akamai.net", now - 60_000)
                f2 = PairDemotionPure.recordFailure(f2, "23.44.201.143", "a2001.na.akamai.net", now - 60_000)
                // IP X failed under sni1 itself, 1 s ago.
                f2 = PairDemotionPure.recordFailure(f2, "95.100.0.16", "a1065.na.akamai.net", now - 1_000)
                val r = VerifyFloorPure.restoreForCheck(
                    listOf(cand("95.100.0.16", "a1065.na.akamai.net"), cand("23.44.201.143", "a1065.na.akamai.net")),
                    f2, now, floorPerSni = 1)
                r.size == 1 && r[0].ip == "23.44.201.143"
            })
        check("(A) the floor restores NOTHING when no candidate is demoted (nothing to rescue)",
            VerifyFloorPure.restoreForCheck(
                listOf(cand("95.100.0.16", "a1065.na.akamai.net")),
                emptyMap(), now).isEmpty())
        check("(A) wiring: applyVerifyFloor returns the filtered set unchanged when it is non-empty (the floor is a 0-candidate rescue, not a top-up)",
            scanner.contains("if (filtered.isNotEmpty() || candidates.isEmpty()) return filtered"))
        check("(A) the floor restores NOTHING from an empty input",
            VerifyFloorPure.restoreForCheck(emptyList(), failures, now).isEmpty())
        check("(A) the verify CHECKS its candidates and takes real (non-zero) time: 4 candidates x 5 ms fake TLS, concurrency 2, all 4 checked in > 0 ms",
            run {
                val cands = (1..4).map { cand("95.100.0.$it", "a106$it.na.akamai.net") }
                val t0 = System.nanoTime()
                val found = PsiphonAutoScannerPure.verifyCandidates(
                    cands, { c -> Thread.sleep(5); 100L }, concurrency = 2, budgetMs = 10_000)
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000
                found.size == 4 && elapsedMs > 0
            })
        check("(A) an empty candidate set returns immediately (no phantom verify)",
            PsiphonAutoScannerPure.verifyCandidates(emptyList(), { 100L }).isEmpty())
        check("(A) wiring: connectOneMethod + the auto ladder skip the verify only through FreshSkipPure.skipEligible",
            psiphon.contains("FreshSkipPure.skipEligible(storedPairs)") &&
                psiphon.contains("FreshSkipPure.skipEligible(stored)"))
        check("(A) wiring: verifyDialPairs logs stage counts and applies the verify floor when the drop empties the set",
            scanner.contains("candidates built=") && scanner.contains("after-meek=") &&
                scanner.contains("after-drop=") && scanner.contains("applyVerifyFloor(appCtx, meekKept, dialCandidatesDropped, log)"))
        check("(A) wiring: topUpLiveDnsPairs applies the same verify floor to its DNS extras",
            scanner.contains("applyVerifyFloor(appCtx, extrasRaw, dropDemotedCandidates(appCtx, extrasRaw), log)"))

        // ---------- (B) the pinned 0-pair dial takes the last-resort dial ----------
        check("(B) pinned + tierMode + 0 pairs -> LAST_RESORT (the M8F4 Fastly/Bunny/edge taps)",
            PinnedLastResortPure.zeroPairAction(tierMode = true, ladderLastResort = false, pinned = true) ==
                PinnedLastResortPure.ZeroPairAction.LAST_RESORT)
        check("(B) a ladder tier the ladder did NOT designate -> FAIL_FAST (the ladder moves to the next tier)",
            PinnedLastResortPure.zeroPairAction(tierMode = true, ladderLastResort = false, pinned = false) ==
                PinnedLastResortPure.ZeroPairAction.FAIL_FAST)
        check("(B) a ladder-designated last-resort tier -> LAST_RESORT",
            PinnedLastResortPure.zeroPairAction(tierMode = true, ladderLastResort = true, pinned = false) ==
                PinnedLastResortPure.ZeroPairAction.LAST_RESORT)
        check("(B) a non-tier 0-pair dial -> LAST_RESORT (v1.37 rule, unchanged)",
            PinnedLastResortPure.zeroPairAction(tierMode = false, ladderLastResort = false, pinned = false) ==
                PinnedLastResortPure.ZeroPairAction.LAST_RESORT)
        check("(B) the Persian last-resort message is the one the user was promised (provider + DNS معمولی + ۱۰ ثانیه)",
            LastResortDialPure.lastResortMessageFa("Fastly") ==
                "برای Fastly هیچ IP لبهٔ تأییدشده‌ای نیست — یک تلاش آخر با DNS معمولی (۱۰ ثانیه) انجام می‌شود")
        check("(B) wiring: connectWithRetry passes pinned=true on the pinned path (both attempts)",
            psiphon.contains("tierMode = true, pinned = pinned"))
        check("(B) wiring: the 0-pair branch decides through PinnedLastResortPure.zeroPairAction, not `tierMode && !lastResort`",
            psiphon.contains("PinnedLastResortPure.zeroPairAction(tierMode, lastResort, pinned)"))
        check("(B) wiring: connectOneMethod takes the pinned flag (default false — the auto ladder is unaffected)",
            psiphon.contains("pinned: Boolean = false"))

        // ---------- (C) parallel DNS + negative cache ----------
        check("(C) the plan dedups hostnames (30 Akamai SNIs, some repeated)",
            ParallelDnsPure.plan(listOf("a1065.na.akamai.net", "a1065.na.akamai.net", "a1066.na.akamai.net")).size == 2)
        check("(C) parallel resolution: 3 hosts x 200 ms fake resolvers finish in ~200 ms, not ~600 ms (within the 10 s total budget)",
            run {
                val t0 = System.nanoTime()
                val out = ParallelDnsPure.resolveAll(
                    listOf("a1065.na.akamai.net", "a1066.na.akamai.net", "a1067.na.akamai.net"),
                    { h -> Thread.sleep(200); listOf("23.212.248.1") }, 10_000)
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000
                out.size == 3 && elapsedMs < 450
            })
        check("(C) a hanging resolver is cut off at the total budget (~500 ms -> empty, not a 19 s hang per host)",
            run {
                val t0 = System.nanoTime()
                val out = ParallelDnsPure.resolveAll(
                    listOf("dead1.na.akamai.net"),
                    { h -> Thread.sleep(30_000); listOf("1.2.3.4") }, 500)
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000
                out["dead1.na.akamai.net"]?.isEmpty() == true && elapsedMs < 2_000
            })
        check("(C) the negative cache: recorded -> hit within the TTL, expired -> miss, prune drops the expired entry",
            run {
                val cache = NegativeDnsCache()
                val host = "dead9.na.akamai.net"
                val t0 = 1_000_000_000L
                cache.record(host, t0)
                val hit = cache.isNegative(host, t0 + 60_000)
                val miss = !cache.isNegative(host, t0 + 11 * 60_000)
                cache.prune(t0 + 11 * 60_000)
                hit && miss && cache.size() == 0
            })
        check("(C) resolveAll skips a cached-negative host without calling the resolver at all (call count 0)",
            run {
                val cache = NegativeDnsCache()
                val host = "dead8.na.akamai.net"
                cache.record(host, 1_000_000_000L)
                var calls = 0
                val out = ParallelDnsPure.resolveAll(
                    listOf(host), { h -> calls++; listOf("1.2.3.4") }, 10_000,
                    isNegative = { h -> cache.isNegative(h, 1_000_000_000L + 60_000) })
                calls == 0 && out[host]?.isEmpty() == true
            })
        check("(C) wiring: resolveOneHost consults the negative cache first and records a full-chain miss",
            scanner.contains("negativeDnsCache.isNegative(h)") &&
                scanner.contains("negativeDnsCache.record(h)"))
        check("(C) wiring: resolveHostsParallel delegates to ParallelDnsPure.resolveAll and both verify + top-up use it",
            scanner.contains("ParallelDnsPure.resolveAll(hosts,") &&
                scanner.contains("resolveHostsParallel(snisToResolve, log)"))

        // ---------- (D) meek HTTP 302 kills a single-server run like a 404 ----------
        val line302 = """{"message":"psiphon.(*MeekConn).relay.func1#1297: psiphon.(*MeekConn).relay#1425: psiphon.(*MeekConn).relayRoundTrip#1720: unexpected status code: 302 instead of 200"}"""
        val line404 = """{"message":"psiphon.(*MeekConn).relayRoundTrip#1720: unexpected status code: 404 instead of 200"}"""
        val line200 = """{"message":"psiphon.(*MeekConn).relayRoundTrip#1720: unexpected status code: 200 instead of 200"}"""
        check("(D) isMeek302 is true for the exact M8F4 302 line (19:15:36.90 + 19:15:59.29)",
            SingleServerFailFastPure.isMeek302(line302))
        check("(D) isMeek302 is false for a 404, a 200 and an unrelated line",
            !SingleServerFailFastPure.isMeek302(line404) &&
                !SingleServerFailFastPure.isMeek302(line200) &&
                !SingleServerFailFastPure.isMeek302("meek connection has closed"))
        check("(D) isMeekUnrouted is true for both 404 and 302",
            SingleServerFailFastPure.isMeekUnrouted(line404) && SingleServerFailFastPure.isMeekUnrouted(line302))
        // The candidate count arrives on the CandidateServers line
        // (TestV133Model's pattern) — note() parses it from there.
        val cand1 = """Psiphon: CandidateServers: {"count":1,"duration":"153.231µs","initialCount":0,"limitTunnelProtocols":["FRONTED-MEEK-OSSH"]}"""
        val cand12 = cand1.replace("\"count\":1", "\"count\":12")
        check("(D) note() kills a single-candidate run on the FIRST 302 (failures==1)",
            run {
                val ff = SingleServerFailFastPure()
                ff.note(cand1)
                val killed = ff.note(line302)
                killed && ff.failures == 1 && ff.lastKillWasUnrouted
            })
        check("(D) a multi-candidate run never trips on 302s — they count only (the 12-candidate rule, unchanged)",
            run {
                val ff = SingleServerFailFastPure()
                ff.note(cand12)
                val trips = (1..7).map { ff.note(line302) }
                trips.none { it } && ff.failures == 7
            })
        check("(D) reset() clears lastKillWasUnrouted (and lastKillWas404)",
            run {
                val ff = SingleServerFailFastPure()
                ff.note(cand1)
                ff.note(line302)
                ff.reset()
                !ff.lastKillWasUnrouted && !ff.lastKillWas404 && ff.failures == 0 && ff.candidateCount == -1
            })
        check("(D) isMeek404 is UNCHANGED: true for 404, false for 302",
            SingleServerFailFastPure.isMeek404(line404) && !SingleServerFailFastPure.isMeek404(line302))
        check("(D) wiring: the service log line names the 302 kill (not the generic meek-closed line)",
            service.contains("meek HTTP 302 — fronted host redirects, unrouted for meek"))

        // ---------- (E) WARP: the verify fits the REG budget, probes the scan, and a doomed tap says so ----------
        check("(E) the POST reserve is one full worst-case leg set: 3 legs x 8 s = 24 s",
            WarpVerifyBudgetPure.postReserveMs() == 24_000L &&
                WarpVerifyBudgetPure.postReserveMs() == WarpRegFastPure.worstCaseCallMs(true, false))
        check("(E) the verify deadline is fetch start + 45 s - 24 s = start + 21 s (log M8F4: waves ~38 s + sweep 45 s could never fit 45 s)",
            WarpVerifyBudgetPure.verifyDeadlineMs(1_000_000L, 1_000_000L + 240_000L) == 1_000_000L + 21_000L)
        check("(E) an earlier fetch deadline wins (min, not max)",
            WarpVerifyBudgetPure.verifyDeadlineMs(1_000_000L, 1_000_000L + 10_000L) == 1_000_000L + 10_000L)
        check("(E) the priority order is winner gateway -> clean list -> scan responders, deduped",
            WarpVerifyCandidatesPure.priorityIps(
                "162.159.192.1",
                listOf("162.159.193.1", "162.159.192.1"),
                listOf("162.159.196.5", "162.159.193.1")) ==
                listOf("162.159.192.1", "162.159.193.1", "162.159.196.5"))
        check("(E) a registration timeout says ۴۵ ثانیه + api.cloudflareclient.com, and NEVER ۲ دقیقه",
            run {
                val fa = WarpFailMessagePure.failMessageFa(timedOut = true, registrationFinished = false)
                fa.contains("۴۵ ثانیه") && fa.contains("api.cloudflareclient.com") && !fa.contains("۲ دقیقه")
            })
        check("(E) the message's endpoint literal matches WarpReg.REG_HOST (no drift between the pure message and the real endpoint)",
            read(S + "WarpReg.kt").contains("const val REG_HOST = \"api.cloudflareclient.com\"") &&
                WarpFailMessagePure.REG_HOST == "api.cloudflareclient.com")
        check("(E) a gateway-test-phase timeout still says ۲ دقیقه (the v1.30 line, delegated unchanged)",
            WarpFailMessagePure.failMessageFa(timedOut = true, registrationFinished = true).contains("۲ دقیقه"))
        check("(E) a non-timeout failure still says سایفون (the v1.30 line, delegated unchanged)",
            WarpFailMessagePure.failMessageFa(timedOut = false, registrationFinished = false).contains("سایفون"))
        check("(E) wiring: the fetch passes the REG-phase deadline to the enroll-IP verify, not the 240 s fetch deadline",
            warpFree.contains("WarpVerifyBudgetPure.verifyDeadlineMs(startMs, deadlineMs)") &&
                warpFree.contains("verifyEnrollIpRegShaped(ctx, isCancelled, verifyDeadlineMs,"))
        check("(E) wiring: the null-verify branch no longer returns the \"No clean IP found\" failure — it falls through to ONE direct attempt (the log line is there)",
            !warpFree.contains("No clean IP found for registration") &&
                warpFree.contains("یک تلاش مستقیم (DNS سیستم) را امتحان می‌کنم"))
        check("(E) wiring: verifyEnrollIpRegShaped probes the background scan's cached TCP responders",
            warpFree.contains("SharedScanner.cachedResponders(ctx, NetworkProfile.currentKey(ctx))") &&
                warpFree.contains("WarpVerifyCandidatesPure.priorityIps(winnerGw, saved, scanResponders)"))
        check("(E) wiring: ensureWarpExists uses the phase-accurate message (WarpBuildBudgetPure.failMessageFa is NOT called there any more)",
            simpleConnect.contains("WarpFailMessagePure.failMessageFa(timedOut, regDone() > 0L)") &&
                !simpleConnect.contains("WarpBuildBudgetPure.failMessageFa(timedOut)"))

        // ---------- (v) version stamps ----------
        // (UPDATED for v1.39: 1.38/39 -> 1.39/40.)
        check("(v) manifest 1.47 / 48 (UPDATED for v1.47)", manifest.contains("android:versionCode=\"48\"") && manifest.contains("android:versionName=\"1.47\""))
        check("(v) build.sh 1.40 / freenet-140 (UPDATED for v1.40)",
            buildSh.contains("v1.47, code 48") && buildSh.contains("VER=1.47") && buildSh.contains("/workspace/work/freenet-147/out") &&
                buildSh.contains("/workspace/work/freenet-147/build") && buildSh.contains("/workspace/work/freenet-147/debug.keystore"))
        check("(v) About fallback 1.47 (UPDATED for v1.47)",
            home.contains("?: \"1.47\"") && home.contains("} catch (_: Exception) { \"1.47\" }"))
        check("(v) v1.38 notes present in the new pure module (fresh-skip + floor + pinned last-resort + parallel DNS + WARP)",
            v138.contains("FreshSkipPure") && v138.contains("VerifyFloorPure") &&
                v138.contains("PinnedLastResortPure") && v138.contains("ParallelDnsPure") &&
                v138.contains("WarpVerifyBudgetPure"))
        check("(v) v1.33 302 extension present (isMeek302 + isMeekUnrouted + lastKillWasUnrouted)",
            v133.contains("isMeek302") && v133.contains("isMeekUnrouted") && v133.contains("lastKillWasUnrouted"))
        check("(v) v1.37 LastResortDialPure keeps its ladder-only meaning (the v1.38 correction is a KDoc note, logic unchanged)",
            v137.contains("v1.38 CORRECTION") && v137.contains("PinnedLastResortPure"))

        println("== TestV138Model DONE: passed=$passed failed=$failed ==")
        if (failed > 0) {
            // The runner counts FAIL lines; keep the suite's exit
            // non-zero so a red pin cannot hide behind a green run.
            kotlin.system.exitProcess(1)
        }
    }
}
