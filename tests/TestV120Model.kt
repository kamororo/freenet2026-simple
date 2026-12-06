package com.renamer

import java.io.File

/** فری‌نت ساده — v1.20 MODEL pins (TestV120Model).
 *
 * Pure JVM, no Android: the new v1.20 pures compile for real and
 * run; everything Android-bound (SimpleConnect, VpnClientService,
 * AetherBridge, WarpFree, the activity) is pinned by exact anchors
 * in the live tree, the FreeNet-suite way. No network use.
 * Expect 0 FAIL.
 *
 * What it pins (the 4t4i log's WARP judge bug — user words:
 * «وارپ رو که زدم بسازه بار اول کانکت نشد، سه بار روش زدم تا وصل
 * شد! ... وقتی هم بعد بار اول میزنم روش اتصال یه لحظه برقرار میشه،
 * دکمه سبز نمیشه و قطع میشه. باید تا اتصال رو برقرار کرد سبز بشه!»):
 *  (a) a traffic-verified tunnel at 46 KB/s stays up — the judge
 *      records, never rotates (FreeportPure.confirmJudge always
 *      ACCEPT; judgeLine always "keeping tunnel");
 *  (b) the button is green at traffic-verified, before any
 *      judge/summary (the worker returns Ok right after the
 *      handover — no judge probe inside the worker);
 *  (c) a dead tunnel's replacement dials the new gateway FIRST
 *      and only switches after it is traffic-verified; on a
 *      new-dial failure the OLD tunnel stays (refreshWarpTunnel
 *      falls back to the previous gateway; the session-start
 *      hunt runs only while no tunnel is up);
 *  (d) cold-window measurements never trigger a kill/rotate and
 *      never become a session baseline (WarpJudgePure);
 *  (e) a repeated TLS failure excludes the gateway from rotation
 *      candidates (WarpTlsRefusalPure + the wired exclusions);
 *  (f) the GOOL fallback caps its total time (one inner-WG
 *      validation, then fail fast);
 *  (g) the SpeedGuard floor is relative-only, and the guard waits
 *      long enough for the warm baseline to land.
 */
object TestV120Model {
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
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val svc = read("src/com/renamer/VpnClientService.kt")
        val bridge = read("src/com/renamer/AetherBridge.kt")
        val warpFree = read("src/com/renamer/WarpFree.kt")
        val speedMem = read("src/com/renamer/WarpSpeedMemory.kt")

        // ---------- (a). a proven 46 KB/s tunnel stays up ----------
        check("(a) judge ACCEPTS 46 KB/s (the 4t4i cold probe — below the old floor, still a working tunnel)",
            FreeportPure.judge(46.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("(a) confirmJudge ACCEPTS two below-floor probes (46 + 100 KB/s — the 4t4i tap-1 kill)",
            FreeportPure.confirmJudge(46.0, 100.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("(a) confirmJudge ACCEPTS the 4t4i tap-5 pair too (46 + 150 KB/s)",
            FreeportPure.confirmJudge(46.0, 150.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("(a) judgeLine(46, 100) says 'keeping tunnel', never 'rotating'",
            ConnectTracePure.judgeLine(46.0, 100.0, 300.0).contains("keeping tunnel") &&
                !ConnectTracePure.judgeLine(46.0, 100.0, 300.0).contains("rotating") &&
                ConnectTracePure.judgeLine(46.0, 100.0, 300.0).contains("46") &&
                ConnectTracePure.judgeLine(46.0, 100.0, 300.0).contains("100"))
        check("(a) no TunResult.Slow exists anywhere in SimpleConnect (the slow-kill outcome is deleted)",
            !simple.contains("TunResult.Slow"))
        check("(a) the session-start hunt is the only rotation left, and it runs only while no tunnel is up",
            simple.contains("while (!sessionOk)") &&
                simple.contains("TunResult.Failed ->") &&
                !simple.contains("is TunResult.Slow"))

        // ---------- (b). green at traffic-verified ----------
        val tunOnceAt = simple.indexOf("private fun connectWarpHeadlessTunOnce(")
        val tunOnceSrc = if (tunOnceAt >= 0) simple.substring(tunOnceAt, simple.indexOf("private fun startWarpPostConnectMeasure(", tunOnceAt)) else ""
        check("(b) TunOnce: WARP_VERIFIED precedes the detached judge spawn, which precedes return TunResult.Ok",
            tunOnceSrc.indexOf("action = \"WARP_VERIFIED\"") in 0 until tunOnceSrc.indexOf("startWarpPostConnectMeasure(ctx.applicationContext") &&
                tunOnceSrc.indexOf("startWarpPostConnectMeasure(ctx.applicationContext") in 0 until tunOnceSrc.indexOf("return TunResult.Ok"))
        check("(b) TunOnce runs NO speed probe itself (the judge lives in the detached thread, not the worker)",
            !tunOnceSrc.contains("measureSpeedThroughSocks"))
        check("(b) the detached measurement is a daemon thread that outlives the tap but never the session",
            simple.contains("fun startWarpPostConnectMeasure(") &&
                simple.contains("\"warp-post-measure\"") &&
                simple.contains("isDaemon = true") &&
                simple.contains("WarpJudgePure.sameSession("))
        check("(b) the detached thread measures cold (ranking only) then warm at +30 s (baseline)",
            simple.contains("WarpJudgePure.shouldRecordForRanking(coldKbps)") &&
                simple.contains("WarpJudgePure.shouldSaveSessionBaseline(ageMs, warmKbps)") &&
                simple.contains("WARMUP_WINDOW_MS - (System.currentTimeMillis() - verifiedAtMs)"))

        // ---------- (c). rotation only onto a proven gateway, old tunnel kept ----------
        val refreshAt = svc.indexOf("private fun refreshWarpTunnel(")
        val refreshSrc = if (refreshAt >= 0) svc.substring(refreshAt, svc.indexOf("private fun startWarpScout()", refreshAt)) else ""
        check("(c) refresh dials the new gateway FIRST and only switches after real traffic passes (generate_204 200/204)",
            refreshSrc.contains("fun startOne(gw: String): Boolean") &&
                refreshSrc.contains("generate204ThroughSocks(AetherBridge.SESSION_SOCKS_PORT, 5000)") &&
                refreshSrc.contains("return code == 200 || code == 204"))
        check("(c) on a new-dial failure the refresh falls back to the PREVIOUS gateway (old tunnel kept)",
            refreshSrc.contains("falling back to the previous gateway") &&
                refreshSrc.contains("if (next != curGw && startOne(curGw))"))
        check("(c) the session-start hunt never touches a live tunnel (it runs only while !sessionOk)",
            simple.contains("while (!sessionOk)") &&
                simple.substringAfter("while (!sessionOk)").substringBefore("if (!sessionOk)").contains("startSessionTunnel"))
        check("(c) after the green handover there is no stop call left in TunOnce (a proven tunnel is never torn down by the judge)",
            tunOnceSrc.substringAfter("connected; real traffic passed").contains("startWarpPostConnectMeasure") &&
                !tunOnceSrc.substringAfter("connected; real traffic passed").contains("stopWarpTunAttempt"))

        // ---------- (d). cold-window rules ----------
        check("(d) 5 s after verification is cold; 29.999 s is cold; 30 s is warm",
            WarpJudgePure.isColdMeasurement(5_000L) &&
                WarpJudgePure.isColdMeasurement(29_999L) &&
                !WarpJudgePure.isColdMeasurement(30_000L))
        check("(d) a cold 46 KB/s measurement NEVER becomes a session baseline",
            !WarpJudgePure.shouldSaveSessionBaseline(5_000L, 46.0))
        check("(d) a warm 46 KB/s measurement MAY become a session baseline",
            WarpJudgePure.shouldSaveSessionBaseline(30_000L, 46.0))
        check("(d) a failed probe is never a baseline at any age",
            !WarpJudgePure.shouldSaveSessionBaseline(30_000L, -1.0) &&
                !WarpJudgePure.shouldSaveSessionBaseline(5_000L, -1.0))
        check("(d) a real measurement is a ranking signal at any age; a failed probe never is",
            WarpJudgePure.shouldRecordForRanking(46.0) &&
                WarpJudgePure.shouldRecordForRanking(500.0) &&
                !WarpJudgePure.shouldRecordForRanking(-1.0))
        check("(d) sameSession: same gen + running + warp tag only",
            WarpJudgePure.sameSession(7, 7, true, "warp") &&
                !WarpJudgePure.sameSession(8, 7, true, "warp") &&
                !WarpJudgePure.sameSession(7, 7, false, "warp") &&
                !WarpJudgePure.sameSession(7, 7, true, "psiphon") &&
                !WarpJudgePure.sameSession(7, 7, true, null))
        check("(d) the refresh never saves a cold baseline (the pre-refresh warm baseline stays)",
            refreshSrc.contains("NO fresh baseline here") &&
                !refreshSrc.contains("saveSessionBaseline(ctx, mbps"))

        // ---------- (e). repeated TLS failure excludes the gateway ----------
        val now = 1_000_000_000L
        val oneFailure = WarpTlsRefusalPure.record(emptyMap(), "162.159.204.2", now)
        check("(e) ONE TLS failure does not exclude (a blip blacklists nothing)",
            !WarpTlsRefusalPure.isExcluded(oneFailure, "162.159.204.2", now))
        val twoFailures = WarpTlsRefusalPure.record(oneFailure, "162.159.204.2", now + 1_000L)
        check("(e) TWO TLS failures inside 24 h exclude 204.2",
            WarpTlsRefusalPure.isExcluded(twoFailures, "162.159.204.2", now + 1_000L))
        check("(e) an old failure does not count (24 h window)",
            !WarpTlsRefusalPure.isExcluded(twoFailures, "162.159.204.2", now + 25L * 60 * 60 * 1000))
        check("(e) prune drops the aged-out failure",
            WarpTlsRefusalPure.prune(twoFailures, now + 25L * 60 * 60 * 1000).isEmpty())
        check("(e) excludedIps lists the refused gateway and nothing else",
            WarpTlsRefusalPure.excludedIps(twoFailures, now + 1_000L) == setOf("162.159.204.2"))
        check("(e) a TLS-refused gateway is excluded from the ranked rotation order",
            !FreeportPure.rankedGateways(emptyMap(), "mci",
                listOf("162.159.204.2", "162.159.198.2"), emptySet(), now,
                setOf("162.159.204.2")).contains("162.159.204.2"))
        check("(e) AetherBridge records a TLS refusal persistently, next to the in-connect set",
            bridge.contains("if (AetherCli.sawTlsCertUnknown)") &&
                bridge.contains("WarpSpeedMemory.recordTlsRefusal(ctx, attempt.ip.trim())"))
        check("(e) nextRankedGateway blocks TLS-refused gateways too (not just in-connect refusals)",
            warpFree.contains("tlsRefusedIps(ctx)") &&
                warpFree.contains("val blocked = tried + refused + tlsRefused"))
        check("(e) the pre-connect scan never offers a TLS-refused gateway as a candidate",
            simple.contains("val pickCandidates = candidates.filter { it.trim() !in tlsRefused }"))
        check("(e) the session loop seeds its exclusion with the wrapper's tried set + both refusal sets",
            simple.contains("triedIps += excludeGateways") &&
                simple.contains("triedIps += refusedNow") &&
                simple.contains("triedIps += tlsRefusedNow"))
        check("(e) the session loop never STARTS on a refused primary (it swaps to a clean gateway or fails fast)",
            simple.contains("if (useRec.gatewayIp.trim() in refusedNow || useRec.gatewayIp.trim() in tlsRefusedNow)"))
        check("(e) the rung fallback never re-enters with a refused primary gateway",
            simple.contains("if (gw.trim() in refusedNow)") &&
                simple.contains("val next = nextJudgeCandidate(ctx, tried)"))
        check("(e) the TLS refusal store exists in WarpSpeedMemory (record + excluded set)",
            speedMem.contains("fun recordTlsRefusal(") &&
                speedMem.contains("fun tlsRefusedIps(") &&
                speedMem.contains("KEY_TLS_REFUSALS"))

        // ---------- (f). GOOL fallback cap ----------
        check("(f) the GOOL fallback wait is 20 s (one 15 s inner-WG validation + 5 s margin)",
            AetherRungPlan.GOOL_FALLBACK_WAIT_MS == 20_000L)
        check("(f) a non-fallback GOOL leg keeps the full 45 s wait",
            AetherRungPlan.GOOL_SESSION_WAIT_MS == 45_000L &&
                AetherRungPlan.sessionAttemptOrder("gool", "h2", "162.159.198.2", emptyList())
                    .firstOrNull()?.waitMs == 45_000L)
        check("(f) sessionAttemptOrder honours an explicit GOOL wait override",
            AetherRungPlan.sessionAttemptOrder("gool", "h2", "162.159.198.2", emptyList(),
                goolWaitMs = AetherRungPlan.GOOL_FALLBACK_WAIT_MS)
                .firstOrNull()?.waitMs == 20_000L)
        check("(f) the wrapper caps the GOOL rung fallback and passes the cap into TunOnce",
            simple.contains("if (alt == WarpFree.RUNG_GOOL) goolWaitCapMs = AetherRungPlan.GOOL_FALLBACK_WAIT_MS") &&
                simple.contains("goolWaitCapMs = goolWaitCapMs"))
        check("(f) TunOnce passes the cap to the session start, and the bridge passes it to the attempt order",
            simple.contains("goolWaitMs = goolWaitCapMs ?: AetherRungPlan.GOOL_SESSION_WAIT_MS") &&
                bridge.contains("goolWaitMs: Long = AetherRungPlan.GOOL_SESSION_WAIT_MS") &&
                bridge.contains("sessionAttemptOrder(rung, preferCarrier, gatewayIp, extraUsable, goolWaitMs)"))

        // ---------- (g). guard floor + guard wait ----------
        check("(g) guard floor is 35% of baseline — a 46 KB/s baseline floors at ~16 KB/s (below the 25 alive bar, so the guard can never suspect this network)",
            FreeportPure.speedGuardFloorKbps(46.0) == 0.35 * 46.0 &&
                FreeportPure.speedGuardFloorKbps(46.0) < 25.0)
        check("(g) guard floor on a fast network is unchanged (5000 -> 1750)",
            FreeportPure.speedGuardFloorKbps(5000.0) == 1750.0)
        check("(g) the guard waits 60 s for the warm baseline to land (not 30 s)",
            svc.contains("while (waitedMs < 60_000L)") &&
                !svc.contains("while (waitedMs < 30_000L)"))

        println("== TestV120Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
