package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.40 pins (TestV140Model).
 *
 * Pure JVM: V140Pure (JudgeGenPure, JudgeSignalPure,
 * TierLivePure, UserDialPure, SniTransformPure) + the Android
 * wiring anchors. Evidence: device log KyTx (2026-12-08
 * 04:29:47–04:30:28 Tehran, v1.39, Wi-Fi, auto CDN tap, 499
 * lines, ~/workspace/freenet-135/log-KyTx-v139.txt).
 *
 * What KyTx proved:
 * - The Akamai tunnel Cqzq5Gn7 CONNECTED at 04:29:51.54
 *   (a1889.na.akamai.net:443, preresolved 23.207.210.69) and
 *   carried REAL traffic (TotalBytesTransferred at teardown:
 *   received 30626 / sent 32848) — but the app declared
 *   "Akamai did not connect" at the 12 s tier deadline
 *   (04:29:59.42), while the state was "Psiphon judging the
 *   tunnel with real traffic…". The tier budget is measured
 *   from CONNECT START, so the dial (~4 s) + the judge (up to
 *   10.5 s) cannot fit inside 12 s — the tier kills a live
 *   tunnel before the judge can verdict.
 * - The ONLY judge lines in the whole log are "Psiphon tunnel
 *   judge finished for a stale run (gen 1) — ignored"
 *   (04:29:59.80 and 04:30:15.23). The live run was
 *   invocation=7 gen=6 (then invocation=8 gen=6). NO judge
 *   verdict was ever produced for the live run, and NO
 *   "dead-tunnel-next" fired. The Fastly tunnel lUkWvBBj
 *   connected 04:30:10.79 but carried 0 bytes (received 0 /
 *   sent 94) and died the same way — no judge verdict either.
 * - Fastly's onConnected thread reached the judge 3.3 s late
 *   (the bridge first: "Psiphon connected" 04:30:11.94,
 *   "Whole-device routing active" 04:30:15.21, "judging…"
 *   04:30:15.22) — after the Bunny run had already started,
 *   so its judge was stale the instant it started.
 * - The user's entered IP 185.25.50.89 appears ZERO times in
 *   the log. a277.b.akamai.net appears only in
 *   scanner-values / DoH-skip / tested-only lines — NEVER as
 *   meekSNIServerName on any dial (dials used the entries'
 *   own hostnames: a1889.na.akamai.net, a1992.dscw7.akamai.net,
 *   a1962.r.akamai.net, ...).
 *
 * What v1.40 changes (and this suite pins):
 * (#1) Judge generation + live-tunnel recognition — the judge
 *   is stamped with the run's DURABLE identity (connect_gen +
 *   invocation, from the start Intent) instead of the
 *   service-local runGen (which resets to 1 on every fresh
 *   service instance, so every run's judge read "gen 1" and
 *   the check could never tell a stale judge from the live
 *   one); the judge starts BEFORE the bridge in onConnected
 *   (it only needs the SOCKS port); a ConnectedServer with
 *   TotalBytes received > 0 counts as live and STOPS the tier
 *   timer (the service signals judging-started + live-bytes
 *   files, the main process extends the tier deadline by the
 *   judge grace once); a 0-byte tunnel still gets a DEAD
 *   verdict + next-candidate (the v1.39 freeport behaviour is
 *   kept — only the wiring is fixed).
 * (#2) User IP + user SNI reach the dial — user-entered
 *   (IP, SNI) pairs bypass the demotion filters and the
 *   tested-only admission gate (the TLS + meek-probe results
 *   are EVIDENCE, logged, never a gate — the user's explicit
 *   value outranks our heuristic probe), are re-derived fresh
 *   at every dial from the user store (never merged into the
 *   verified-pairs store, so provenance survives), are pinned
 *   into the map selection (always-include, like live-DNS
 *   IPs), and count for tier coverage; the user SNI is sent
 *   as the wire TLS SNI via the stock library's own
 *   hostname-transform config keys
 *   (TransformHostNameProbability + CustomHostNameProbability
 *   + CustomHostNameRegexes — real Config fields in
 *   psiphon-tunnel-core 2.0.39; MLM has no SNI-pinning
 *   mechanism at all — it lets the library generate a random
 *   fronting name and pins only the IP).
 *
 * The library boundary: the transform keys are the last thing
 * we control — the library generates the wire SNI from the
 * regex, dials, and reports meekSNIServerName in its own
 * ConnectingServer / ConnectedServer lines. What is pinned
 * here is everything up to that boundary (the exact JSON
 * handed to startTunneling + the preresolved map); the
 * library owns the rest.
 *
 * The Android wiring (judge identity + signals, tier-deadline
 * extension, user-pair path, SNI pin) is pinned by exact
 * anchors. v1.34 (pin lock, two-step picker, AWG preload),
 * v1.35–v1.39 are UNTOUCHED except where the new behaviour is
 * intended (see the UPDATED pins). Expect 0 FAIL.
 */
object TestV140Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()

    private fun pair(ip: String, sni: String) = PsiphonConfigPure.VerifiedSniPair(ip, sni)

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val psiphon = read(S + "PsiphonConnect.kt")
        val scanner = read(S + "PsiphonAutoScanner.kt")
        val service = read(S + "PsiphonVpnService.kt")
        val config = read(S + "PsiphonConfig.kt")
        val configPure = read(S + "PsiphonConfigPure.kt")
        val v139 = read(S + "V139Pure.kt")
        val v140 = read(S + "V140Pure.kt")

        val hexLines = File(src(), "assets/server_entries.txt").readLines()
            .filter { it.isNotBlank() }
        // The first Akamai-fronted entry of the real bundle — the
        // decisive experiment's provider (a277.b.akamai.net is a
        // member of its fronting regex).
        val akamaiJson = hexLines.mapNotNull { PsiphonConfigPure.decodeServerEntry(it) }
            .first { it.contains("BACEC04E64813F2B") && it.contains("FRONTED-MEEK") }
        // A Fastly-fronted entry — a277 must NOT match its dial.
        val fastlyJson = hexLines.mapNotNull { PsiphonConfigPure.decodeServerEntry(it) }
            .first { it.contains("089D05B86ACE8D3B") && it.contains("FRONTED-MEEK") }

        // ---------- (1). Judge generation — the durable identity ----------
        check("(1) the judge is current exactly when gen AND invocation match (the KyTx live run: gen 6, invocation 7)",
            JudgeGenPure.isCurrentJudge(6, 7L, 6, 7L) &&
                !JudgeGenPure.isCurrentJudge(1, 1L, 6, 7L) &&
                !JudgeGenPure.isCurrentJudge(6, 8L, 6, 7L) &&
                !JudgeGenPure.isCurrentJudge(7, 7L, 6, 7L))
        check("(1) a superseded run's judge is stale: same tap, newer invocation (Fastly→Bunny shared one instance) or a new tap, newer gen",
            !JudgeGenPure.isCurrentJudge(6, 7L, 6, 8L) &&
                !JudgeGenPure.isCurrentJudge(6, 7L, 7, 7L))
        check("(1) the stale log line names the REAL run identity (gen + invocation) — never again a bare 'gen 1' for a gen-6 run",
            JudgeGenPure.staleLogLine(1, 1L, 6, 7L).contains("gen 1") &&
                JudgeGenPure.staleLogLine(1, 1L, 6, 7L).contains("invocation 1") &&
                JudgeGenPure.staleLogLine(1, 1L, 6, 7L).contains("gen 6") &&
                JudgeGenPure.staleLogLine(1, 1L, 6, 7L).contains("invocation 7") &&
                JudgeGenPure.staleLogLine(1, 1L, 6, 7L).contains("ignored"))
        check("(1) the judge-started line stamps the run it belongs to",
            JudgeGenPure.judgeStartedLogLine(6, 7L).contains("gen 6") &&
                JudgeGenPure.judgeStartedLogLine(6, 7L).contains("invocation 7"))
        check("(1) the signal-file formats round-trip, and a signal matches only its own run",
            JudgeSignalPure.parseJudging(JudgeSignalPure.judgingContent(6, 7L, 1_000L)) ==
                JudgeGenPure.RunIdentity(6, 7L) &&
                JudgeSignalPure.parseJudging("garbage") == null &&
                JudgeSignalPure.parseJudging(null) == null &&
                JudgeSignalPure.parseLiveBytes(JudgeSignalPure.liveBytesContent(6, 7L, 30626L, 32848L, 1_000L))?.second == 30626L &&
                JudgeSignalPure.isForRun(JudgeGenPure.RunIdentity(6, 7L), 6, 7L) &&
                !JudgeSignalPure.isForRun(JudgeGenPure.RunIdentity(6, 7L), 6, 8L) &&
                !JudgeSignalPure.isForRun(null, 6, 7L))
        check("(1) wiring: the judge is stamped with the durable identity (connect_gen + invocation), never the service-local runGen",
            service.substringAfter("private fun startTunnelJudge()").substringBefore("private fun leadEdgeIp()").let { judge ->
                judge.contains("val myGen = startedConnectGen") &&
                    judge.contains("val myInvocationId = lastStartedInvocationId") &&
                    judge.contains("JudgeGenPure.isCurrentJudge(myGen, myInvocationId, startedConnectGen, lastStartedInvocationId)") &&
                    judge.contains("JudgeGenPure.staleLogLine(myGen, myInvocationId, startedConnectGen, lastStartedInvocationId)") &&
                    !judge.contains("val myGen = runGen")
            })
        check("(1) wiring: the service deletes the judge signals at every fresh run start (like the heartbeat)",
            service.contains("PsiphonConnect.deleteJudgeSignals(this)"))

        // ---------- (2). Live-tunnel recognition + the tier deadline ----------
        check("(2) live tunnel recognised: the KyTx Akamai case (ConnectedServer + received 30626) is LIVE; Fastly (received 0) is NOT; never-connected is NOT",
            TierLivePure.liveTunnelRecognised(true, 30626L) &&
                !TierLivePure.liveTunnelRecognised(true, 0L) &&
                !TierLivePure.liveTunnelRecognised(false, 30626L))
        check("(2) the tier deadline extends ONCE, when the judge runs or live bytes are seen — never twice, never without a signal",
            TierLivePure.shouldExtendDeadline(true, false, false) &&
                TierLivePure.shouldExtendDeadline(false, true, false) &&
                TierLivePure.shouldExtendDeadline(true, true, false) &&
                !TierLivePure.shouldExtendDeadline(true, true, true) &&
                !TierLivePure.shouldExtendDeadline(false, false, false))
        check("(2) the extended deadline is now + the grace; the grace covers the judge's worst case + the region wait with margin",
            TierLivePure.extendedDeadlineMs(1_000L) == 1_000L + TierLivePure.JUDGE_GRACE_MS &&
                TierLivePure.JUDGE_GRACE_MS == 15_000L &&
                TierLivePure.JUDGE_WORST_MS == FreeportJudgePure.JUDGE_WINDOW_MS + FreeportJudgePure.DEAD_CHECK_MS &&
                TierLivePure.JUDGE_WORST_MS == 10_500L &&
                TierLivePure.judgeWindowFitsGrace())
        check("(2) the extension log line names the signal and the grace",
            TierLivePure.extendedLogLine("live bytes (received 30626)", 15).contains("tier deadline extended") &&
                TierLivePure.extendedLogLine("judge running", 15).contains("judge running"))
        check("(2) wiring: the judge starts BEFORE the bridge in onConnected (it only needs the SOCKS port — KyTx: the bridge delayed Fastly's judge 3.3 s)",
            service.indexOf("startTunnelJudge()") < service.indexOf("Tun2proxyClient.start(this, tunFd, args, MTU)") &&
                service.indexOf("startTunnelJudge()") < service.indexOf("regionLock.wait(REGION_WAIT_MS)"))
        check("(2) wiring: the service signals judging-started + live bytes, and the wait loop extends the deadline once on THIS run's signal",
            service.contains("PsiphonConnect.writeJudgingSignal(this, myGen, myInvocationId)") &&
                service.contains("PsiphonConnect.writeLiveBytesSignal(this, startedConnectGen, lastStartedInvocationId, received, sent)") &&
                service.contains("TierLivePure.liveTunnelRecognised(true, received)") &&
                service.contains("liveBytesSignalled") &&
                psiphon.contains("var deadline = System.currentTimeMillis() + dialBudgetMs") &&
                psiphon.contains("var deadlineExtended = false") &&
                psiphon.contains("TierLivePure.shouldExtendDeadline(judgingMine, liveMine, deadlineExtended)") &&
                psiphon.contains("TierLivePure.extendedDeadlineMs(nowMs)") &&
                psiphon.contains("JudgeSignalPure.isForRun(judging, SimpleConnect.connectGen, invocationId)") &&
                psiphon.contains("fun writeJudgingSignal(") &&
                psiphon.contains("fun writeLiveBytesSignal(") &&
                psiphon.contains("fun deleteJudgeSignals("))
        check("(2) the freeport judge's DEAD behaviour is KEPT: a 0-byte tunnel still demotes + next-candidate (v1.39 F/G, unchanged)",
            FreeportJudgePure.judgeVerdict(null, null) == FreeportJudgePure.JudgeVerdict.DEAD &&
                service.contains("fail(\"dead-tunnel-next|") &&
                service.contains("private fun startTunnelJudge()") &&
                service.contains("ConnVerify.downloadThroughSocks(this, port)"))

        // ---------- (3). User-entered pairs reach the dial ----------
        check("(3) the user pair for the decisive experiment is built: 185.25.50.89 × a277.b.akamai.net",
            UserDialPure.userPairs(listOf("185.25.50.89"), listOf("a277.b.akamai.net")) ==
                listOf(pair("185.25.50.89", "a277.b.akamai.net")))
        check("(3) invalid user values never reach the dial (a typo is dropped at the door, not dialled)",
            UserDialPure.userPairs(listOf("not-an-ip", "185.25.50.89"), listOf("a277.b.akamai.net")) ==
                listOf(pair("185.25.50.89", "a277.b.akamai.net")) &&
                UserDialPure.userPairs(listOf("185.25.50.89"), listOf("not a host", "a277.b.akamai.net")) ==
                listOf(pair("185.25.50.89", "a277.b.akamai.net")) &&
                UserDialPure.userPairs(emptyList(), listOf("a277.b.akamai.net")).isEmpty() &&
                UserDialPure.userPairs(listOf("185.25.50.89"), emptyList()).isEmpty())
        check("(3) a user pair is admitted by user choice — the probe outcome never vetoes it",
            UserDialPure.admitUserPair("185.25.50.89", "a277.b.akamai.net"))
        check("(3) the evidence log line proves the user value was used — including the TLS-fail case that was silent in v1.39",
            UserDialPure.userPairEvidenceLogLine("185.25.50.89", "a277.b.akamai.net", null, null)
                .contains("185.25.50.89") &&
                UserDialPure.userPairEvidenceLogLine("185.25.50.89", "a277.b.akamai.net", null, null)
                    .contains("a277.b.akamai.net") &&
                UserDialPure.userPairEvidenceLogLine("185.25.50.89", "a277.b.akamai.net", null, null)
                    .contains("TLS FAIL") &&
                UserDialPure.userPairEvidenceLogLine("185.25.50.89", "a277.b.akamai.net", null, null)
                    .contains("attempted regardless") &&
                UserDialPure.userPairEvidenceLogLine("185.25.50.89", "a277.b.akamai.net", 12L, 404)
                    .contains("TLS ok (12 ms)") &&
                UserDialPure.userPairEvidenceLogLine("185.25.50.89", "a277.b.akamai.net", 12L, 404)
                    .contains("meek-probe HTTP 404"))
        check("(3) user pairs lead the dial and dedup: a pair that is both user-entered and scanned appears once, in the user position",
            UserDialPure.mergeUserPairsFirst(
                listOf(pair("185.25.50.89", "a277.b.akamai.net")),
                listOf(pair("185.25.50.89", "a277.b.akamai.net"), pair("23.207.210.69", "a1889.na.akamai.net"))) ==
                listOf(pair("185.25.50.89", "a277.b.akamai.net"), pair("23.207.210.69", "a1889.na.akamai.net")))
        check("(3) the user IPs are pinned into the map selection (always-include, like live-DNS)",
            UserDialPure.alwaysIncludeUserIps(listOf(pair("185.25.50.89", "a277.b.akamai.net"))) ==
                setOf("185.25.50.89"))
        check("(3) wiring: the scanner builds user pairs from the user store, exempts them from the demotion filters, and merges the store with scanned pairs only",
            scanner.contains("fun userPairsForDial(") &&
                scanner.contains("UserDialPure.userPairs(userIps, snis.toList())") &&
                scanner.contains("val userCandidates = candidates.filter") &&
                scanner.contains("val dialCandidates = userCandidates + scannedAfterFloor") &&
                scanner.contains("UserDialPure.mergeUserPairsFirst(userPairs, scannedPairs)") &&
                scanner.contains("mergeVerifiedSniPairs(stored, scannedPairs)") &&
                scanner.contains("Psiphon user values: provider \$provider user IPs") &&
                scanner.contains("fun userPairEvidence("))
        check("(3) wiring: the connect re-derives the user pairs fresh at every dial, pins them into the map selection, and counts them for step coverage (UPDATED for v1.43: the ladder)",
            psiphon.contains("PsiphonAutoScanner.userPairsForDial(ctx, cdnCandidates, provider)") &&
                psiphon.contains("UserDialPure.mergeUserPairsFirst(userPairs, verifiedPairsBase)") &&
                psiphon.contains("UserDialPure.alwaysIncludeUserIps(userPairsInDial)") &&
                psiphon.contains("PsiphonAutoScanner.userPairsForDial(ctx, entries, kind.provider)") &&
                psiphon.contains("verifiedPreresolvedCidrs(pairsNow + userPairs, entries)"))

        // ---------- (4). The user SNI as the wire TLS SNI ----------
        check("(4) the exact-hostname regex generates ONLY the user SNI (an unescaped '.' would generate a random character)",
            SniTransformPure.exactHostnameRegex("a277.b.akamai.net") == "a277\\.b\\.akamai\\.net" &&
                Regex(SniTransformPure.exactHostnameRegex("a277.b.akamai.net")).matches("a277.b.akamai.net") &&
                !Regex(SniTransformPure.exactHostnameRegex("a277.b.akamai.net")).matches("a277xb.akamai.net") &&
                SniTransformPure.transformRegexes("a277.b.akamai.net") == listOf("a277\\.b\\.akamai\\.net"))
        check("(4) the JSON form doubles the backslashes, so the config JSON stays valid (Go rejects an unescaped '\\.' escape)",
            SniTransformPure.jsonRegexes("a277.b.akamai.net") == listOf("a277\\\\.b\\\\.akamai\\\\.net"))
        check("(4) the pin applies for a single named provider whose user SNI the dial will use (the Akamai entry's regex admits a277)",
            SniTransformPure.pinForDial("a277.b.akamai.net", "akamai", listOf(akamaiJson)) == "a277.b.akamai.net" &&
                SniTransformPure.pinForDial("a277.b.akamai.net", "fastly", listOf(fastlyJson)) == null &&
                SniTransformPure.pinForDial("a277.b.akamai.net", "akamai", listOf(fastlyJson)) == null &&
                SniTransformPure.pinForDial("a277.b.akamai.net", "auto", listOf(akamaiJson)) == null &&
                SniTransformPure.pinForDial("a277.b.akamai.net", "edge", listOf(akamaiJson)) == null &&
                SniTransformPure.pinForDial("", "akamai", listOf(akamaiJson)) == null &&
                SniTransformPure.pinForDial("not a host", "akamai", listOf(akamaiJson)) == null)
        check("(4) the backstop rebuild (no entry list) pins on provider + validity alone — the SNI is provider-scoped by construction",
            SniTransformPure.pinForDial("a277.b.akamai.net", "akamai", emptyList()) == "a277.b.akamai.net" &&
                SniTransformPure.pinForDial("a277.b.akamai.net", "auto", emptyList()) == null)
        check("(4) the pin log line names the provider, the SNI and the exact keys — the next device log proves the user value reached the library",
            SniTransformPure.sniPinLogLine("Akamai", "a277.b.akamai.net").contains("Akamai") &&
                SniTransformPure.sniPinLogLine("Akamai", "a277.b.akamai.net").contains("a277.b.akamai.net") &&
                SniTransformPure.sniPinLogLine("Akamai", "a277.b.akamai.net").contains("TransformHostNameProbability=1.0") &&
                SniTransformPure.sniPinLogLine("Akamai", "a277.b.akamai.net").contains("CustomHostNameRegexes") &&
                SniTransformPure.sniPinLogLine("Akamai", "a277.b.akamai.net").contains("NOT rewritten"))
        check("(4) the dial config JSON carries the three transform keys with probability 1.0 + the exact regex — and nothing else SNI-related",
            PsiphonConfigPure.buildConfigJson("/tmp", sniPin = "a277.b.akamai.net")
                .contains("\"TransformHostNameProbability\":1.0") &&
                PsiphonConfigPure.buildConfigJson("/tmp", sniPin = "a277.b.akamai.net")
                    .contains("\"CustomHostNameProbability\":1.0") &&
                PsiphonConfigPure.buildConfigJson("/tmp", sniPin = "a277.b.akamai.net")
                    .contains("\"CustomHostNameRegexes\":[\"a277\\\\.b\\\\.akamai\\\\.net\"]") &&
                !PsiphonConfigPure.buildConfigJson("/tmp", sniPin = "a277.b.akamai.net")
                    .contains("MeekSNIServerName") &&
                !PsiphonConfigPure.buildConfigJson("/tmp").contains("TransformHostNameProbability"))
        check("(4) wiring: both config builders compute the pin from prefs + dial entries and pass it to the pure builder; the connect logs it at dial time",
            config.contains("SniTransformPure.pinForDial(") &&
                config.contains("sniPin = sniPin") &&
                config.contains("PsiphonOptions.userSniForProvider(opts, cdnProvider)") &&
                configPure.contains("sniPin: String? = null") &&
                configPure.contains("SniTransformPure.KEY_TRANSFORM_PROBABILITY") &&
                psiphon.contains("SniTransformPure.pinForDial(") &&
                psiphon.contains("SniTransformPure.sniPinLogLine("))
        check("(4) the v1.39 'no stock key' claim is CORRECTED in V139Pure (the KDoc now names the transform keys) — entry rewrite stays unsafe",
            v139.contains("v1.40 CORRECTION") &&
                v139.contains("SniTransformPure") &&
                !SniPinPure.ENTRY_REWRITE_SAFE &&
                v140.contains("MLM has NO SNI-pinning mechanism"))

        println("== TestV140Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
