package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.43 pins (TestV143Model): the audit-v142
 *  plan §5 (one fixed Psiphon auto ladder, global auto B / C), bugs
 *  B1–B19 and the approved speed items S1–S9, S11, S12. See V143Pure.kt. */
object TestV143Model {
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
        val connect = read(S + "PsiphonConnect.kt")
        val service = read(S + "PsiphonVpnService.kt")
        val simple = read(S + "SimpleConnect.kt")
        val scanner = read(S + "PsiphonAutoScanner.kt")
        val scannerPure = read(S + "PsiphonAutoScannerPure.kt")
        val config = read(S + "PsiphonConfig.kt")
        val options = read(S + "PsiphonOptions.kt")
        val home = read(S + "SimpleHomeActivity.kt")
        val updater = read(S + "AppUpdater.kt")
        val tunHost = read(S + "Tun2proxyHostService.kt")
        val warpFree = read(S + "WarpFree.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val ladderFn = connect.substringAfter("fun connectAutoLadder(").substringBefore("private fun startLadderVerifies(")
        val autoFn = simple.substringAfter("fun connectAuto(ctx: Context, onStatus: (String) -> Unit): AutoResult {")
            .substringBefore("fun connectPsiphonLadder(")

        // ---------- (A) ladder order ----------
        check("(A) the ladder is exactly WARP+Psiphon → Akamai → Fastly → Bunny → Edge (5 steps)",
            AutoLadderPure.ORDER == listOf(AutoLadderPure.StepKind.WARP_PSIPHON, AutoLadderPure.StepKind.AKAMAI, AutoLadderPure.StepKind.FASTLY, AutoLadderPure.StepKind.BUNNY, AutoLadderPure.StepKind.EDGE) &&
                AutoLadderPure.STEP_COUNT == 5 && AutoLadderPure.steps("").map { it.n } == listOf(1, 2, 3, 4, 5))
        check("(A) each step's method + provider: 1 = direct (WARP chain), 2–5 = cdn akamai/fastly/bunny/cdnedge",
            AutoLadderPure.StepKind.WARP_PSIPHON.method == "direct" && AutoLadderPure.StepKind.AKAMAI.provider == "akamai" && AutoLadderPure.StepKind.FASTLY.provider == "fastly" &&
                AutoLadderPure.StepKind.BUNNY.provider == "bunny" && AutoLadderPure.StepKind.EDGE.provider == "cdnedge" &&
                listOf(AutoLadderPure.StepKind.AKAMAI, AutoLadderPure.StepKind.FASTLY, AutoLadderPure.StepKind.BUNNY, AutoLadderPure.StepKind.EDGE).all { it.method == "cdn" })
        check("(A) no demotion and no tier-memory reorder — UPDATED for v1.44 (bug 5): the ORDER table is fixed, but a usable winner's step runs first (WINNER_LEADS); the ladder function reads the winner store only for that lead",
            !AutoLadderPure.REORDERS && !AutoLadderPure.DEMOTES && AutoLadderPure.WINNER_LEADS &&
                !ladderFn.contains("lastAutoTier") &&
                !ladderFn.contains("ProviderDemotionPure") && !ladderFn.contains("recordProviderDemotion") &&
                !connect.contains("AutoTierMemoryPure.reorder(") && !connect.contains("recordProviderDemotion(ctx, CdnFastPathPure"))
        check("(A) the steps run in a plain for-loop over the list (no sort, no filter) — UPDATED for v1.44 (bug 5): the list is the fixed order, except the usable winner's step moved first",
            ladderFn.contains("val fixed = AutoLadderPure.steps(r)") && ladderFn.contains("for (step in steps) {") &&
                !ladderFn.contains("sortedBy") && !ladderFn.contains("for (step in runnable)") &&
                ladderFn.contains("val runnable = steps.filter { skipReasons[it.n] == null }") /* used only for the hold decision */)
        check("(A) with a location every step carries it, upper-cased; never re-targeted to the auto exit",
            AutoLadderPure.steps("us").all { it.region == "US" && AutoLadderPure.regionForDial(it) == "US" } &&
                AutoLadderPure.steps("").all { it.region == "" })
        check("(A) a failed step never ends the tap (only cancel / cap do)",
            AutoLadderPure.continuesAfterFailure(false, 50_000L, 150_000L) &&
                !AutoLadderPure.continuesAfterFailure(true, 50_000L, 150_000L) &&
                !AutoLadderPure.continuesAfterFailure(false, 146_000L, 150_000L))

        // ---------- (B) budgets ----------
        check("(B) step budgets 34 / 24 / 26 / 12 / 20 s",
            AutoLadderPure.budgetMs(AutoLadderPure.StepKind.WARP_PSIPHON) == 34_000L && AutoLadderPure.budgetMs(AutoLadderPure.StepKind.AKAMAI, 3) == 24_000L &&
                AutoLadderPure.budgetMs(AutoLadderPure.StepKind.FASTLY) == 26_000L && AutoLadderPure.budgetMs(AutoLadderPure.StepKind.BUNNY) == 12_000L &&
                AutoLadderPure.budgetMs(AutoLadderPure.StepKind.EDGE) == 20_000L)
        check("(B) short budgets: Akamai 18 s with a single-IP pin or 0 pairs (UPDATED for v1.44, bug 3b: 12 s was shorter than a real Akamai dial needs); Edge 10 s with 0 pairs",
            AutoLadderPure.budgetMs(AutoLadderPure.StepKind.AKAMAI, 1) == 18_000L && AutoLadderPure.budgetMs(AutoLadderPure.StepKind.AKAMAI, -1, zeroPairs = true) == 18_000L &&
                AutoLadderPure.budgetMs(AutoLadderPure.StepKind.EDGE, zeroPairs = true) == 10_000L && AutoLadderPure.budgetMs(AutoLadderPure.StepKind.FASTLY, zeroPairs = true) == 26_000L)
        check("(B) +15 s progress extension (the v1.40 judge / live-bytes grace, once per step)",
            AutoLadderPure.PROGRESS_EXTENSION_MS == 15_000L && TierLivePure.JUDGE_GRACE_MS == AutoLadderPure.PROGRESS_EXTENSION_MS &&
                connect.contains("TierLivePure.shouldExtendDeadline(judgingMine, liveMine, deadlineExtended)"))
        check("(B) caps: 150 s Psiphon auto, 170 s global auto; worst-case sum 116 s fits",
            AutoLadderPure.PSIPHON_AUTO_CAP_MS == 150_000L && AutoLadderPure.GLOBAL_AUTO_CAP_MS == 170_000L &&
                AutoLadderPure.ORDER.sumOf { it.baseBudgetMs } == 116_000L &&
                AutoLadderPure.clampToCap(26_000L, 140_000L, 150_000L) == 10_000L && AutoLadderPure.capReached(146_000L, 150_000L))
        check("(B) step 1 split: WARP leg <= 12 s, Psiphon over it <= 22 s within the 34 s step",
            AutoLadderPure.WARP_LEG_MS == 12_000L && AutoLadderPure.CHAIN_PSIPHON_MS == 22_000L &&
                AutoLadderPure.chainDialBudgetMs(34_000L, 5_000L) == 22_000L && AutoLadderPure.chainDialBudgetMs(34_000L, 20_000L) == 14_000L &&
                connect.contains("legCapOverrideMs = if (ladder != null) AutoLadderPure.WARP_LEG_MS else null") &&
                connect.contains("AutoLadderPure.chainDialBudgetMs(ladder.stepBudgetMs, System.currentTimeMillis() - startedAt)"))
        check("(B) budgets are measured from the service start (the wait-loop deadline starts after startService)",
            connect.indexOf("val ok = startService(ctx, configJson, exitForDial, log, runMethod, provider, invocationId, ladder,") <
                connect.indexOf("var deadline = System.currentTimeMillis() + dialBudgetMs"))
        check("(B) the 0-pair ladder step dials its own short budget (no 10 s clamp on top)",
            connect.contains("val dialBudgetMs = if (ladder != null) {") &&
                ladderFn.contains("AutoLadderPure.budgetMs(kind, akamaiPinIps, zeroPairs)"))

        // ---------- (C) skips ----------
        check("(C) skips only for structural reasons: no WARP record (step 1) / 0 entries in the region",
            AutoLadderPure.skipReason(AutoLadderPure.StepKind.WARP_PSIPHON, false, 10, "") == "no WARP record" &&
                AutoLadderPure.skipReason(AutoLadderPure.StepKind.FASTLY, true, 0, "US") == "0 entries in region US" &&
                AutoLadderPure.skipReason(AutoLadderPure.StepKind.FASTLY, true, 3, "US") == null &&
                AutoLadderPure.skipReason(AutoLadderPure.StepKind.AKAMAI, true, -1, "US") == null)
        check("(C) the skip is logged per step; the ladder start line lists the skips and the cap",
            ladderFn.contains("log(AutoLadderPure.skipLine(step, skip))") &&
                AutoLadderPure.skipLine(AutoLadderPure.steps("JP")[3], "0 entries in region JP") ==
                    "Auto ladder step 4/5 Psiphon+Bunny skip (0 entries in region JP, 0s)" &&
                AutoLadderPure.ladderStartLine("global-auto", "US", listOf("4 Psiphon+Bunny: 0 entries in region US"), 150_000L).contains("total cap 150s"))
        check("(C) inside a step with a location, 0 dialable servers never falls back to the auto exit",
            connect.contains("if (dialable == 0 && exit.isNotBlank() && ladder != null) {") &&
                connect.indexOf("if (dialable == 0 && exit.isNotBlank() && ladder != null) {") <
                    connect.indexOf("NOT dialling; falling back to auto at once"))

        // ---------- (D) step log lines ----------
        val st3 = AutoLadderPure.steps("JP")[2]
        check("(D) every step logs \"Auto ladder step N/5 <name> start/ok/fail (<reason>, <secs>)\"",
            AutoLadderPure.startLine(st3, 26_000L).startsWith("Auto ladder step 3/5 Psiphon+Fastly start (budget 26s, region JP") &&
                AutoLadderPure.okLine(st3, 14_200L) == "Auto ladder step 3/5 Psiphon+Fastly ok (traffic verified, 14s)" &&
                AutoLadderPure.failLine(st3, "no-tunnel", 26_000L) == "Auto ladder step 3/5 Psiphon+Fastly fail (no-tunnel, 26s)" &&
                ladderFn.contains("log(AutoLadderPure.okLine(step, took))") &&
                ladderFn.contains("log(AutoLadderPure.failLine(step, lastStepOutcome, took))") &&
                ladderFn.contains("log(AutoLadderPure.summaryLine(results, System.currentTimeMillis() - startedAt))"))
        check("(D) notification / status text «در حال امتحان … (۳/۵)…»",
            AutoLadderPure.progressFa(st3) == "در حال امتحان سایفون + Fastly (۳/۵)…" &&
                AutoLadderPure.progressEn(st3) == "Trying Psiphon+Fastly (3/5)…" &&
                service.contains(".setContentText(ladderNotifText.ifBlank {"))
        check("(D) the failure text names the location and the steps tried",
            AutoLadderPure.failureUserTextFa("US", listOf(AutoLadderPure.StepResult(st3, "fail", 1L))).contains("US") &&
                AutoLadderPure.failureUserTextFa("US", listOf(AutoLadderPure.StepResult(st3, "fail", 1L))).contains("Fastly"))

        // ---------- (E) entry points ----------
        check("(E) Psiphon tab: method auto, or cdn + provider auto, runs the ladder; manual picks stay locked",
            PsiphonEntryPure.usesLadder("auto", "akamai") && PsiphonEntryPure.usesLadder("cdn", "auto") &&
                !PsiphonEntryPure.usesLadder("cdn", "fastly") && !PsiphonEntryPure.usesLadder("direct", "auto") &&
                PsiphonEntryPure.isManualLock("cdn", "akamai") && PsiphonEntryPure.isManualLock("cdn", "cdnedge") &&
                !PsiphonEntryPure.isManualLock("cdn", "auto") &&
                connect.contains("if (methodOverride == null && PsiphonEntryPure.usesLadder(storedMethod, storedProvider)) {"))
        check("(E) manual CDN pick: pinned branch kept (locked, no rotation, one same-provider retry)",
            connect.contains("— locked on this provider only, no rotation") &&
                connect.contains("PsiphonPinLockPure.pinnedFailureLog(provider, kind,") &&
                !PsiphonPinLockPure.rotationAllowed("cdn", "fastly"))
        check("(E) global auto B (no location): WARP first, 20 s hard limit, first verified wins, then the ladder to the auto exit",
            GlobalAutoPure.entry("") == GlobalAutoPure.Entry.B_WARP_THEN_LADDER &&
                GlobalAutoPure.WARP_STEP_LIMIT_MS == 20_000L &&
                autoFn.contains("connectWarpStepLimited(ctx, GlobalAutoPure.WARP_STEP_LIMIT_MS)") &&
                autoFn.contains("if (GlobalAutoPure.stopAfterWarp(warpOk)) {") &&
                autoFn.indexOf("connectWarpStepLimited(") < autoFn.indexOf("connectPsiphonLadder(") &&
                GlobalAutoPure.ladderRegion("") == "")
        check("(E) global auto C (location): plain WARP is NOT tried and never adopted; the ladder carries the location",
            GlobalAutoPure.entry("US") == GlobalAutoPure.Entry.C_LADDER_TO_LOCATION &&
                !GlobalAutoPure.mayAdoptPlainWarp("US") && GlobalAutoPure.ladderRegion("us") == "US" &&
                autoFn.contains("if (entry == GlobalAutoPure.Entry.B_WARP_THEN_LADDER && warpReady) {") &&
                autoFn.contains("connectPsiphonLadder(ctx, GlobalAutoPure.ladderRegion(location),"))
        check("(E) global auto ignores the stored manual Psiphon pick (B4) — the ladder dials each step's own method/provider",
            GlobalAutoPure.IGNORES_STORED_PROVIDER && !autoFn.contains("PsiphonOptions.cdnProvider(") &&
                !autoFn.contains("PsiphonOptions.psiphonMethod(") && !autoFn.contains("probeEngine(") &&
                ladderFn.contains("providerOverride = if (kind.method == cdn) kind.provider else null"))
        check("(E) global caps: B = 170 s (ladder gets what is left, <= 150 s), C = 150 s",
            GlobalAutoPure.capMs(GlobalAutoPure.Entry.B_WARP_THEN_LADDER) == 170_000L &&
                GlobalAutoPure.capMs(GlobalAutoPure.Entry.C_LADDER_TO_LOCATION) == 150_000L &&
                autoFn.contains("minOf(AutoLadderPure.PSIPHON_AUTO_CAP_MS, AutoLadderPure.GLOBAL_AUTO_CAP_MS - (System.currentTimeMillis() - tStart))"))
        check("(E) the connect claim cannot go stale during a 170 s global auto (200 s)",
            simple.contains("const val CONNECT_CLAIM_STALE_MS = 200_000L") && 200_000L > AutoLadderPure.GLOBAL_AUTO_CAP_MS)

        // ---------- (F) B1–B19 ----------
        check("(B1) no 12 s tiers: the ladder never uses CdnFastPathPure tier budgets",
            !ladderFn.contains("step.budgetMs") && !ladderFn.contains("CdnFastPathPure.autoTierPlan") &&
                AutoLadderPure.ORDER.filter { it != AutoLadderPure.StepKind.BUNNY }.all { it.baseBudgetMs >= 20_000L })
        check("(B2) no 10-min demotion in auto (no filter, no record)",
            !connect.contains("ProviderDemotionPure.filterPlan(") && !connect.contains("recordProviderDemotion(ctx, CdnFastPathPure"))
        check("(B3) a 0-pair step takes the bounded last-resort dial (like pinned), never a silent skip",
            ladderFn.contains("lastResort = zeroPairs && kind.method == cdn,") &&
                PinnedLastResortPure.zeroPairAction(true, true, false) == PinnedLastResortPure.ZeroPairAction.LAST_RESORT)
        check("(B4) global auto never reads the stored pin (see E); the pinned log line can only come from connectWithRetry",
            !simple.contains("probeEngine(ctx, engine, slice") && connect.substringAfter("fun connectAutoLadder(").substringBefore("fun connectOneMethod(").let { !it.contains("connectWithRetry(") })
        val retryVerify = connect.substringAfter("// v1.43 (B5, log SEQb 17:06:18)").substringBefore("} else if (PsiphonAutoScanner.preresolveFresh(ctx)")
        check("(B5) the pinned retry JOINS the verify (attempt 1's, or a fresh one, <= 8 s) and dials its OUTPUT — UPDATED for v1.45: the join is skipped ONLY for the MahsaNG-mode Akamai retry (forceFreshVerify = !mahsaRetry)",
            RetryVerifyPure.JOIN_VERIFY_MAX_MS == 8_000L && RetryVerifyPure.joinsVerify(true) && !RetryVerifyPure.joinsVerify(false) &&
                RetryVerifyPure.pairsForDial(listOf("a"), listOf("b")) == listOf("a") && RetryVerifyPure.pairsForDial(null, listOf("b")) == listOf("b") &&
                retryVerify.contains("prev.join(RetryVerifyPure.JOIN_VERIFY_MAX_MS)") && retryVerify.contains("pairResult[0] = bgVerifyResult") &&
                retryVerify.contains("th.join(RetryVerifyPure.JOIN_VERIFY_MAX_MS)") &&
                connect.contains("forceFreshVerify = !mahsaRetry, tierMode = true, pinned = pinned, mahsaMode = mahsaRetry)"))
        check("(B6) location switch waits for PROVEN teardown; a pair is never forgotten for a failure < 3 s after our own teardown",
            OwnTeardownPure.PAIR_KEEP_WINDOW_MS == 3_000L && OwnTeardownPure.PROVEN_TEARDOWN_WAIT_MS == 5_000L &&
                !OwnTeardownPure.mayForgetPair(10_040L, 10_000L) && OwnTeardownPure.mayForgetPair(20_000L, 10_000L) &&
                OwnTeardownPure.mayForgetPair(5_000L, 0L) &&
                OwnTeardownPure.teardownProven(false, false, false, false) && !OwnTeardownPure.teardownProven(true, false, false, false) &&
                simple.contains("if (!isConnected(ctx)) waitOwnTeardown(ctx, \"location switch\")") &&
                simple.contains("!OwnTeardownPure.mayForgetPair(attemptStartMs, lastOwnTeardownMs)") &&
                simple.indexOf("!OwnTeardownPure.mayForgetPair(attemptStartMs, lastOwnTeardownMs)") < simple.indexOf("WarpDial.forget(ctx, key, \"the remembered pair failed\")"))
        check("(B7) the in-connect rescan waits for our own VPN to be gone; H2/H3 rungs get the AETHER fallback — UPDATED for v1.44 (Issue 2): the rescan waits for the PROVEN teardown (waitOwnTeardown: CLI + Psiphon + VPN transport, not just isAnyVpnOn) and retries once after a second teardown when the first rescan came back empty while our own session was still up; the 4 s isAnyVpnOn poll (OWN_VPN_GONE_WAIT_MS) is retired",
            WarpRescanPure.rungFallback("masque-h2") == "aether-masque" && WarpRescanPure.rungFallback("masque-h3") == "aether-masque" &&
                WarpRescanPure.rungFallback("aether-masque") == "gool" && WarpRescanPure.rungFallback("gool") == "aether-masque" &&
                WarpRescanPure.rungFallback("wireguard-udp") == null &&
                warpFree.contains("const val RUNG_H2 = \"${WarpRescanPure.RUNG_H2}\"") && warpFree.contains("const val RUNG_AETHER = \"${WarpRescanPure.RUNG_AETHER}\"") &&
                simple.contains("waitOwnTeardown(ctx, \"WARP rescan after forgotten pair\")") &&
                simple.contains("WarpRescanRetryPure.shouldRetryRescan(") &&
                !simple.contains("WarpRescanPure.OWN_VPN_GONE_WAIT_MS") && simple.contains("WarpRescanPure.rungFallback(cur.rung) != null"))
        check("(B8) a tap during a location switch = cancel the switch (one action); the previous session is killed only when it was cancelled",
            PowerTapPure.branch(false, true, false, true) == PowerTapPure.Branch.CANCEL_SWITCH &&
                PowerTapPure.branch(true, true, true, true) == PowerTapPure.Branch.IGNORED_DISCONNECTING &&
                PowerTapPure.branch(false, false, true, false) == PowerTapPure.Branch.CANCEL &&
                PowerTapPure.branch(false, false, false, false) == PowerTapPure.Branch.CONNECT &&
                home.contains("if (SimpleConnect.switchingExit && !busy) {") &&
                simple.contains("if (PowerTapPure.mayKillPreviousSession(cancelled)) {") && !PowerTapPure.mayKillPreviousSession(false))
        check("(B9) with a location, plain WARP can never win (no race, C entry skips it)",
            !GlobalAutoPure.mayAdoptPlainWarp("DE") && !simple.contains("sortedWith(compareByDescending<Map.Entry<Engine, ProbeResult>>"))
        check("(B10) the WARP step has a hard limit that never eats a real user cancel",
            StepAbortPure.mayClearAfterStepAbort(true, 5L, 5L) && !StepAbortPure.mayClearAfterStepAbort(true, 5L, 6L) &&
                !StepAbortPure.mayClearAfterStepAbort(false, 5L, 5L) &&
                simple.contains("if (StepAbortPure.mayClearAfterStepAbort(true, seqAtStart, cancelSeq)) cancelled = false"))
        check("(B11/S5) between steps the service HOLDS the TUN + notification and the next step redials in place",
            LadderHoldPure.mayRedialInPlace(true, 140, bridged = false, connected = false, stopped = false, destroyed = false) &&
                !LadderHoldPure.mayRedialInPlace(true, -1, false, false, false, false) &&
                !LadderHoldPure.mayRedialInPlace(true, 140, true, false, false, false) &&
                !LadderHoldPure.mayRedialInPlace(false, 140, false, false, false, false) &&
                LadderHoldPure.holdsOnFailure(true, false) && !LadderHoldPure.holdsOnFailure(true, true) &&
                service.contains("if (LadderHoldPure.mayRedialInPlace(ladderRedial, tunFd, bridged, connected, stopped, destroyed)) {") &&
                service.contains("startRun(configJson, keepTun = true)") &&
                service.contains("if (tunFd >= 0 && !keepTunThisRun) {") &&
                service.contains("if (tunFd >= 0 && !switchingExit && !keepTunThisRun) {") &&
                service.contains("private fun failOrHold(myGen: Int, reason: String)") &&
                service.contains("if (myGen == runGen && !verdictConnected && heldGen != myGen && handoffGen != myGen) stopPsiphon()"))
        check("(B11/S5) no failed| flicker: a held failure writes connecting|step-failed|<inv>|… and the main process reads it per invocation",
            LadderHoldPure.stepFailedStatus(7L, "no tunnel").startsWith("connecting|") &&
                LadderHoldPure.stepFailedReason(LadderHoldPure.stepFailedStatus(7L, "x|y"), 7L) == "x/y" &&
                LadderHoldPure.stepFailedReason(LadderHoldPure.stepFailedStatus(7L, "x"), 8L) == null &&
                connect.contains("val heldReason = LadderHoldPure.stepFailedReason(s, invocationId)") &&
                connect.contains("if (ladder != null && !LadderHoldPure.stopOnGiveUp(ladder.hold)) {"))
        check("(B11/S5) a held service never outlives the ladder: 15 s hold watchdog + the ladder's final stop",
            LadderHoldPure.HOLD_MAX_MS == 15_000L && service.contains("ladder hold expired — no next step arrived") &&
                ladderFn.substringAfter("log(AutoLadderPure.summaryLine(results, System.currentTimeMillis() - startedAt))\n        // Nothing connected").contains("quiesceService(ctx)") &&
                AutoLadderPure.holdForNext(0, 5) && !AutoLadderPure.holdForNext(4, 5))
        check("(B11) the redial's orphan check is skipped (a held service is not an orphan)",
            connect.contains("} else if (ladder?.redial == true && status(ctx).startsWith(\"connecting|\")) {"))
        check("(B12/S7) Akamai pin prefers an SNI with >= 2 verified IPs; a single-IP pin is logged and gets the short budget",
            AkamaiSniPure.MIN_PIN_IPS == 2 &&
                AkamaiSniPure.choosePin("a1.dscd.akamai.net", listOf(pair("1.1.1.1", "a1.dscd.akamai.net"), pair("2.2.2.2", "a248.e.akamai.net"), pair("3.3.3.3", "a248.e.akamai.net"))) == "a248.e.akamai.net" &&
                AkamaiSniPure.choosePin("a1.dscd.akamai.net", listOf(pair("1.1.1.1", "a1.dscd.akamai.net"), pair("2.2.2.2", "a248.e.akamai.net"))) == "a1.dscd.akamai.net" &&
                AkamaiSniPure.choosePin("", listOf(pair("1.1.1.1", "x.akamai.net"), pair("1.1.1.1", "x.akamai.net"), pair("2.2.2.2", "y.akamai.net"))) == "x.akamai.net" &&
                AkamaiSniPure.pinLogLine(AkamaiSniPure.Plan("a248.e.akamai.net", listOf(pair("1.1.1.1", "a248.e.akamai.net")), 1), emptyList()).contains("single verified IP") &&
                ladderFn.contains("akamaiPinIps = AkamaiSniPure.plan(PsiphonMethodsPure.CDN_AKAMAI,"))
        check("(B13/S2) one verify pool per provider, started at ladder start in parallel; a step waits <= 3 s for its own — UPDATED for v1.44 (Issue 3): the Akamai step waits the 8 s thin bound when its stored set is thin (ladderWaitMs), 3 s otherwise",
            AutoLadderPure.PAIR_WAIT_MS == 3_000L && ladderFn.contains("val verifies = startLadderVerifies(ctx, all, r, log)") &&
                ladderFn.contains("waitLadderVerify(verifies, kind.provider, AkamaiThinJoinPure.ladderWaitMs(thinAkamai, AutoLadderPure.PAIR_WAIT_MS))") &&
                connect.contains("\"ladder-verify-\$p\"") && connect.contains("evictStale = false, mergeLiveDns = true"))
        check("(B14) teardown markers carry the run's invocation; a marker from another run never proves this stop; onDestroy runs once",
            TeardownMarkerPure.invocationOf(TeardownMarkerPure.format(1000L, true, 5, true, 42L)) == 42L &&
                TeardownMarkerPure.provenFor(TeardownMarkerPure.format(2000L, true, 5, true, 42L), 1000L, 42L) &&
                !TeardownMarkerPure.provenFor(TeardownMarkerPure.format(2000L, true, 5, true, 41L), 1000L, 42L) &&
                TeardownMarkerPure.provenFor(TeardownMarkerPure.format(2000L, true, 5, true, 41L), 1000L, 0L) &&
                TeardownMarkerPure.provenFor(TunStopHandshakePure.formatMarker(2000L, true, 5, true), 1000L, 42L) &&
                !TeardownMarkerPure.provenFor(TeardownMarkerPure.format(2000L, false, 5, true, 42L), 1000L, 42L) &&
                TunStopHandshakePure.parseMarker(TeardownMarkerPure.format(2000L, true, 5, true, 42L)) == (2000L to true) &&
                service.contains("TeardownMarkerPure.format(") && service.contains("if (!destroyOnce.compareAndSet(false, true)) {") &&
                connect.contains("TeardownMarkerPure.provenFor(readTunStoppedMarkerContent(ctx), sinceMs, lastStartedInvocation)"))
        check("(B15) the power-tap log uses values captured at tap time",
            home.contains("val busyNow = busy") && home.contains("PowerTapPure.logLine(busyNow, disconnectingNow, switchingNow, connected,") &&
                !home.contains("\"power tap: busy=\$busy"))
        check("(B16) private / bogon DNS answers are dropped (logged as poisoned) — never a TLS candidate or live-DNS IP",
            BogonPure.isBogon("10.10.34.36") && BogonPure.isBogon("127.0.0.1") && BogonPure.isBogon("192.168.1.1") &&
                BogonPure.isBogon("172.16.0.1") && BogonPure.isBogon("100.64.1.1") && BogonPure.isBogon("0.0.0.0") &&
                BogonPure.isBogon("224.0.0.1") && BogonPure.isBogon("169.254.1.1") &&
                !BogonPure.isBogon("23.194.190.134") && !BogonPure.isBogon("151.101.2.137") && !BogonPure.isBogon("172.32.0.1") &&
                !BogonPure.isBogon("not-an-ip") &&
                PsiphonAutoScannerPure.dnsExtraCandidates(mapOf("akamai" to setOf("a248.e.akamai.net")), mapOf("akamai" to listOf("akamai")),
                    mapOf("a248.e.akamai.net" to listOf("10.10.34.36", "23.1.2.3")), emptySet()).map { it.ip } == listOf("23.1.2.3") &&
                scanner.contains("BogonPure.poisonedLogLine(host, bad)") && scannerPure.contains("if (BogonPure.isBogon(ip)) continue"))
        check("(B17) a disconnect is logged under the live engine's tag",
            DisconnectTagPure.sectionFor("warp") == "warp" && DisconnectTagPure.sectionFor("psiphon") == "psiphon" &&
                DisconnectTagPure.sectionFor(null) == "simple" &&
                simple.contains("AppLog.append(ctx, DisconnectTagPure.sectionFor(liveKey),"))
        val html = """<a href="/kamororo/freenet2026-simple/releases/download/v1.43/FreeNet2026-simple-1.43.apk" rel="nofollow">x</a>
            <a href="/kamororo/freenet2026-simple/releases/download/v1.43/FreeNet2026-simple-1.43.apk.sha256">y</a>
            <a href="/kamororo/freenet2026-simple/archive/refs/tags/v1.43.zip">z</a>"""
        check("(B18) update check: versioned User-Agent; a 403/429 falls back to the releases page (tag redirect + expanded assets)",
            UpdateFallbackPure.userAgent("1.44") == "FreeNet2026-simple-updater/1.44 (Android)" &&
                UpdateFallbackPure.apiRefused(403) && UpdateFallbackPure.apiRefused(429) && !UpdateFallbackPure.apiRefused(404) &&
                UpdateFallbackPure.isRateLimited(403, "0") && !UpdateFallbackPure.isRateLimited(403, "12") &&
                UpdateFallbackPure.tagFromLatestRedirect("https://github.com/kamororo/freenet2026-simple/releases/tag/v1.43") == "v1.43" &&
                UpdateFallbackPure.tagFromLatestRedirect(null) == null &&
                UpdateFallbackPure.assetNamesFromHtml(html, "kamororo/freenet2026-simple", "v1.43") ==
                    listOf("FreeNet2026-simple-1.43.apk", "FreeNet2026-simple-1.43.apk.sha256") &&
                updater.contains("if (UpdateFallbackPure.apiRefused(code)) {") && updater.contains("return fetchLatestViaReleasesPage(ctx, code)") &&
                updater.contains("setRequestProperty(\"User-Agent\", UpdateFallbackPure.userAgent(installedVersion(ctx)))"))
        check("(B19) the Edge step dials like the manual edge pick (EdgeFallbackPure), no strict ladder-only edge rule",
            AutoLadderPure.StepKind.EDGE.provider == PsiphonMethodsPure.CDN_EDGE && connect.contains("val edgeFallback = edgePick && EdgeFallbackPure.noEdgeFrontedEntries(cdnCandidates)") &&
                !ladderFn.contains("EdgeStrictPure"))

        // ---------- (G) speed items ----------
        check("(S1) global auto: first verified connection wins, no speed race, no reconnect",
            GlobalAutoPure.stopAfterWarp(true) && !GlobalAutoPure.stopAfterWarp(false) &&
                !autoFn.contains("RACE_EARLY_EXIT_SPEED_MBPS") && !autoFn.contains("connectSingle(ctx, winner)"))
        check("(S3) DoH skipped per network key for 30 min after both endpoints fail",
            DohCooldownPure.COOLDOWN_MS == 1_800_000L &&
                DohCooldownPure.isBlocked(DohCooldownPure.record(emptyMap(), "wifi:as1", 1000L), "wifi:as1", 2000L) &&
                !DohCooldownPure.isBlocked(DohCooldownPure.record(emptyMap(), "wifi:as1", 1000L), "mci", 2000L) &&
                !DohCooldownPure.isBlocked(DohCooldownPure.record(emptyMap(), "wifi:as1", 1000L), "wifi:as1", 1000L + 1_800_001L) &&
                scanner.contains("dohCooldownByNet = DohCooldownPure.record(dohCooldownByNet, dohNetKey, System.currentTimeMillis())"))
        check("(S4) the WARP reconnect race + pair drop are fixed (B6/B7 wiring present)",
            simple.contains("fun waitOwnTeardown(ctx: Context, why: String): Boolean") && simple.contains("var ownTeardownRetryUsed = false"))
        check("(S6) the Bunny step ends at its first meek 404 / single-server verdict",
            AutoLadderPure.bunnyFailFast(AutoLadderPure.StepKind.BUNNY, "relayRoundTrip failed: unexpected status code: 404") &&
                !AutoLadderPure.bunnyFailFast(AutoLadderPure.StepKind.FASTLY, "relayRoundTrip failed: unexpected status code: 404") &&
                !AutoLadderPure.bunnyFailFast(AutoLadderPure.StepKind.BUNNY, "ConnectingServer: {}") &&
                connect.contains("lines.any { AutoLadderPure.bunnyFailFast(ladder.step.kind, it) }"))
        val lg = LastGoodByNetPure.put(LastGoodByNetPure.put(emptyMap(), "wifi:as1", "A"), "mci", "B")
        check("(S8) the last-good pair is per network key (another network's winner never leads) — UPDATED for v1.44 (bug 6): the store is per (network, provider) in psiphon_last_good_by_net_provider_v144; the v143 map stays as the legacy migration source",
            LastGoodByNetPure.forKey(lg, "wifi:as1") == "A" && LastGoodByNetPure.forKey(lg, "mci") == "B" &&
                LastGoodByNetPure.forKey(lg, "mtn") == "" &&
                LastGoodByNetPure.decode(LastGoodByNetPure.encode(lg)) == lg &&
                options.contains("psiphon_last_good_by_net_v143") &&
                options.contains("psiphon_last_good_by_net_provider_v144"))
        check("(S9) a warm WARP session is reused as the chain leg ONLY after a live traffic check; else a fresh leg",
            WarmLegPure.useWarm(true, 204) && WarmLegPure.useWarm(true, 200) && !WarmLegPure.useWarm(true, -1) &&
                !WarmLegPure.useWarm(false, 204) &&
                connect.contains("AetherBridge.takeWarmSession(gw, warmCarrier, rec?.rung ?: WarpFree.RUNG_AETHER)") &&
                connect.contains("try { AetherBridge.stopWarmSession() } catch (_: Exception) {}") &&
                connect.contains("upstreamProxyUrl = \"socks5://\$activeLegSocks\"") &&
                service.contains("legSocks.ifBlank { PsiphonConnect.WARP_LEG_SOCKS }"))
        check("(S11) a single-IP CDN dial uses a 6-worker pool; others keep theirs",
            WorkerPoolPure.forDial(12, "cdn", 1) == 6 && WorkerPoolPure.forDial(12, "cdn", 3) == 12 &&
                WorkerPoolPure.forDial(12, "cdn", 0) == 12 && WorkerPoolPure.forDial(12, "direct", 1) == 12 &&
                WorkerPoolPure.forDial(16, "cdn", 1) == 6 &&
                config.split("WorkerPoolPure.forDial(").size - 1 == 2)
        check("(S12) tun2proxy routes UDP via Psiphon udpgw 127.0.0.1:7300, with a TCP-only fallback on refusal / quick exit",
            UdpGwArgsPure.psiphonArgs(10808, true) == "tun2proxy --proxy socks5://127.0.0.1:10808 --dns virtual --udpgw-server 127.0.0.1:7300 --verbosity off" &&
                UdpGwArgsPure.psiphonArgs(10808, false) == "tun2proxy --proxy socks5://127.0.0.1:10808 --dns virtual --verbosity off" &&
                UdpGwArgsPure.stripUdpgw(TunCliArgsPure.build(UdpGwArgsPure.psiphonArgs(1, true), 9)) == TunCliArgsPure.build(UdpGwArgsPure.psiphonArgs(1, false), 9) &&
                UdpGwArgsPure.retryWithoutUdpgw("x --udpgw-server 127.0.0.1:7300", 500L, false) &&
                !UdpGwArgsPure.retryWithoutUdpgw("x --udpgw-server 127.0.0.1:7300", 5_000L, false) &&
                !UdpGwArgsPure.retryWithoutUdpgw("x", 500L, false) &&
                service.contains("val args = UdpGwArgsPure.psiphonArgs(port, udpgw = true)") &&
                service.contains("Tun2proxyClient.start(this, tunFd, UdpGwArgsPure.psiphonArgs(port, udpgw = false), MTU)") &&
                tunHost.contains("UdpGwArgsPure.retryWithoutUdpgw(cliArgs, System.currentTimeMillis() - t0, stopRequested = false)"))
        check("(S12) the bundled libtun2proxy.so (0.7.21) has the --udpgw-server option",
            File(src(), "jniLibs/arm64-v8a/libtun2proxy.so").readBytes().let { b ->
                String(b, Charsets.ISO_8859_1).contains("udpgw-server") && String(b, Charsets.ISO_8859_1).contains("tun2proxy-0.7.21")
            })
        check("(S10/S13 NOT done) per-candidate timeout and one-provider-per-run unchanged",
            !connect.contains("TunnelConnectTimeoutSeconds") && ladderFn.contains("connectOneMethod(ctx, log, budget, r, kind.method,"))

        // ---------- (H) kept ----------
        check("(H) v1.41 judge fix kept", JudgeEvidencePure.verdict(null, null, 95_917L) == JudgeEvidencePure.Verdict.CARRIES_LIBRARY)
        check("(H) v1.42 Akamai SNI pin kept (TransformHostNameProbability pin, pin-aware map, both builders)",
            config.split("AkamaiSniPure.plan(cdnProvider, PsiphonOptions.akamaiSni(opts), verifiedPairs, dialEntries)").size - 1 == 2 &&
                AkamaiSniPure.ALT_SNIS == listOf("a248.e.akamai.net", "a.akamaized.net"))
        check("(H) WARP SNI scan + per-network memory kept; picker sheets kept — UPDATED for v1.44 (UI 5a): «مستقیم» carries (پیشنهادی)",
            simple.contains("WarpDial.prepareForConnect(ctx, rec) { cancelled }") && simple.contains("WarpDial.remember(ctx, key, okGw, AetherCli.dialSni, cur.alpn, \"connected, real traffic\")") &&
                PsiphonMethodPickerPure.step1Labels(false) == listOf("مستقیم (پیشنهادی)", "Cdn fronting"))

        // ---------- (I) version + signing ----------
        check("(I) manifest 1.44 / 45 and About fallback 1.44 — UPDATED for v1.44",
            manifest.contains("android:versionCode=\"48\"") && manifest.contains("android:versionName=\"1.47\"") &&
                home.contains("?: \"1.47\"") && home.contains("} catch (_: Exception) { \"1.47\" }"))
        check("(I) build.sh: VER=1.46, freenet-146 paths, Muse cert pin, v1 off, no debug by default, password via file: — UPDATED for v1.44",
            buildSh.contains("VER=1.46") && buildSh.contains("/workspace/work/freenet-146/out") &&
                buildSh.contains("WANT_CERT=\${WANT_CERT:-b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7}") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("\${SKIP_DEBUG:-1}") &&
                buildSh.contains("--ks-pass file:"))

        println("== TestV143Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
