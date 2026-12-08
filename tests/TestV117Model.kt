package com.renamer

import java.io.File

/** فری‌نت ساده — v1.17 MODEL pins (TestV117Model).
 *
 * Pure JVM, no Android: HomeMethodLabelPure + ExitStampPure +
 * WarpGatewayScanPure + WarpFetchRetryPure + PsiphonLanLabelPure +
 * TunStopHandshakePure (marker content) + PsiphonConfigPure
 * (tactics, pool size, LAN branches) compile for real and run;
 * everything Android-bound (ConnVerify, QuickConnect,
 * SimpleConnect, PsiphonConnect, PsiphonVpnService, PsiphonConfig,
 * the activity) is pinned by exact anchors in the live tree, the
 * FreeNet-suite way. No network use. Expect 0 FAIL.
 *
 * What it pins (the 8 items, model half):
 *  1(a)+4. the exit stamp — the Psiphon branch in activeTunnel
 *     (the probe rides the Psiphon SOCKS, not the direct IP) +
 *     the merge rule (an engine-stamped country is never
 *     overwritten by probe geo) + the chain-path call sites
 *     (the WARP-leg stamp is superseded by begin("psiphon"));
 *  1(b). the method display label (warp+country → «وارپ+سایفون»);
 *  1(c). the first-tap WARP retry fingerprint, shared inside
 *     ensureWarpExists (connectAuto's duplicate is gone);
 *  2. the proven stop marker (content, not timestamp) +
 *     adoptFd close + the disconnectNow stale-VPN check;
 *  3. PsiphonVpnService.onRevoke (source pins);
 *  6(a). the WARP pre-connect speed scan (pure ordering + the
 *     shared pickFastestGateway in both WARP paths);
 *  6(b). DisableTactics per method (direct+cdn true, conduit
 *     false) + the CDN FRONTED initial limit, and the summary
 *     path that names the real provider once the winner is
 *     actually fronted;
 *  8. optimized mode (pool size 16, proven) + LAN sharing
 *     (ListenInterface "any" + port only when on) + the HTTP
 *     port log naming the configured port.
 *  Open question: the service start line logs startId + flags.
 */
object TestV117Model {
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
        // ---------- 1(b). method display label (runs for real) ----------
        check("label: warp + country → «وارپ+سایفون»",
            HomeMethodLabelPure.label("warp", "NL", false) == "وارپ+سایفون")
        check("label: warp + normal → plain «وارپ»",
            HomeMethodLabelPure.label("warp", "normal", false) == "وارپ")
        check("label: warp + stale auto → plain «وارپ» (no country picked)",
            HomeMethodLabelPure.label("warp", "auto", false) == "وارپ")
        check("label: psiphon + country → «سایفون»",
            HomeMethodLabelPure.label("psiphon", "NL", false) == "سایفون")
        check("label: auto → «خودکار» (English: «Automatic»)",
            HomeMethodLabelPure.label("auto", "NL", false) == "خودکار" &&
                HomeMethodLabelPure.label("auto", "NL", true) == "Automatic")
        // v1.47 (item 3, English audit — UPDATED: the old pin
        // asserted the warp chain label stays Persian in English
        // mode; the user now requires English method names).
        check("label: warp + country in English → «WARP+Psiphon»",
            HomeMethodLabelPure.label("warp", "US", true) == "WARP+Psiphon")
        check("isCountryPick: a code is a pick; normal/auto/blank are not",
            HomeMethodLabelPure.isCountryPick("NL") &&
                !HomeMethodLabelPure.isCountryPick("normal") &&
                !HomeMethodLabelPure.isCountryPick("auto") &&
                !HomeMethodLabelPure.isCountryPick(""))

        // ---------- 1(a)+4. exit-stamp merge (runs for real) ----------
        check("merge: engine-stamped NL survives probe geo from Iran (IP fills, city fills, country/cc kept)",
            ExitStampPure.merge("", "NL", "Netherlands", "", "1.2.3.4",
                Triple("IR", "Iran", "Tehran")) ==
                ExitStampPure.ExitFields("1.2.3.4", "NL", "Netherlands", "Tehran"))
        check("merge: blank row takes everything from the probe geo",
            ExitStampPure.merge("", "", "", "", "1.2.3.4",
                Triple("IR", "Iran", "Tehran")) ==
                ExitStampPure.ExitFields("1.2.3.4", "IR", "Iran", "Tehran"))
        check("merge: no probe IP keeps the stamped IP; no geo keeps the stamped fields",
            ExitStampPure.merge("5.6.7.8", "NL", "Netherlands", "Amsterdam", "", null) ==
                ExitStampPure.ExitFields("5.6.7.8", "NL", "Netherlands", "Amsterdam"))
        check("merge: a failed geo lookup blanks nothing (stamped fields survive)",
            ExitStampPure.merge("", "US", "United States", "", "9.9.9.9", null) ==
                ExitStampPure.ExitFields("9.9.9.9", "US", "United States", ""))

        // ---------- 2. proven stop marker (runs for real) ----------
        check("markerProven: fresh «proven» marker is proven",
            TunStopHandshakePure.markerProven("1700000000000 proven", 1699999999999))
        check("markerProven: «unproven» is NOT proven",
            !TunStopHandshakePure.markerProven("1700000000000 unproven", 1699999999999))
        check("markerProven: a stale «proven» marker is NOT proven",
            !TunStopHandshakePure.markerProven("1700000000000 proven", 1700000000000))
        check("markerProven: missing / malformed / wordless markers are NOT proven",
            !TunStopHandshakePure.markerProven(null, 0) &&
                !TunStopHandshakePure.markerProven("garbage", 0) &&
                !TunStopHandshakePure.markerProven("1700000000000", 0) &&
                !TunStopHandshakePure.markerProven("1700000000000 maybe", 0))
        check("parseMarker: splits timestamp + word",
            TunStopHandshakePure.parseMarker("1700000000000 proven") == (1700000000000L to true) &&
                TunStopHandshakePure.parseMarker("1700000000000 unproven") == (1700000000000L to false))

        // ---------- 1(c). first-tap retry fingerprint (runs for real) ----------
        check("diedAfterEnrollment: identity + no records + fast fetch → retry",
            WarpFetchRetryPure.diedAfterEnrollment(true, 0, 9_000))
        check("diedAfterEnrollment: a slow fetch is NOT the fingerprint (it ran the ladder)",
            !WarpFetchRetryPure.diedAfterEnrollment(true, 0, 30_000))
        check("diedAfterEnrollment: records already exist → no retry",
            !WarpFetchRetryPure.diedAfterEnrollment(true, 1, 9_000))
        check("diedAfterEnrollment: no identity (registration itself failed) → no retry",
            !WarpFetchRetryPure.diedAfterEnrollment(false, 0, 9_000))

        // ---------- 6(a). speed-scan ordering (runs for real) ----------
        // v1.19 (audit BUG-13/BUG-38 + S-03): warm first, then
        // ranked, then record, then seeds, deduped.
        check("orderCandidates: warm first, then ranked, then record, then seeds, deduped",
            WarpGatewayScanPure.orderCandidates("1.1.1.1",
                listOf("2.2.2.2", "3.3.3.3"), listOf("4.4.4.4", "2.2.2.2")) ==
                listOf("2.2.2.2", "3.3.3.3", "1.1.1.1", "4.4.4.4") &&
                WarpGatewayScanPure.orderCandidates("1.1.1.1",
                    listOf("2.2.2.2"), listOf("3.3.3.3"), warmGateway = "9.9.9.9").first() == "9.9.9.9")
        check("orderCandidates: capped at 6",
            WarpGatewayScanPure.orderCandidates("0.0.0.0",
                (1..10).map { "$it.0.0.1" }, emptyList()).size == 6)
        check("pickWinner: first healthy candidate in ranked order",
            WarpGatewayScanPure.pickWinner(listOf("3.3.3.3", "9.9.9.9"),
                listOf("1.1.1.1", "2.2.2.2", "3.3.3.3"), "1.1.1.1") == "3.3.3.3")
        check("pickWinner: nothing healthy → the record gateway (never fail a connect for lack of a scan)",
            WarpGatewayScanPure.pickWinner(emptyList(), listOf("1.1.1.1"), "1.1.1.1") == "1.1.1.1")
        check("pickWinner: a healthy but unranked IP is the fallback winner",
            WarpGatewayScanPure.pickWinner(listOf("9.9.9.9"),
                listOf("1.1.1.1", "2.2.2.2"), "1.1.1.1") == "9.9.9.9")

        // ---------- 8(b). LAN label (runs for real) ----------
        check("LAN label: on + IP → «روشن — 192.168.1.5:10810»",
            PsiphonLanLabelPure.label(true, "192.168.1.5", 10810, "خاموش", "روشن") ==
                "روشن — 192.168.1.5:10810")
        check("LAN label: on + undeterminable IP → «روشن — :10810» (port still shown)",
            PsiphonLanLabelPure.label(true, "", 10810, "خاموش", "روشن") == "روشن — :10810")
        check("LAN label: off → the plain off label",
            PsiphonLanLabelPure.label(false, "192.168.1.5", 10810, "خاموش", "روشن") == "خاموش")

        // ---------- 6(b). tactics per method (runs for real) ----------
        val directTactics = PsiphonConfigPure.tacticsForMethod("direct")
        check("tactics: direct → DisableTactics=true, no initial limit",
            directTactics.disableTactics && directTactics.initialLimitProtocols.isEmpty() &&
                directTactics.initialLimitCandidateCount == 0)
        val cdnTactics = PsiphonConfigPure.tacticsForMethod("cdn")
        // UPDATED for v1.23 (not a failure — the v1.22
        // MahsaNG shape was WRONG on his network: Q7Hf
        // shows the tactics fetch hanging at every stop, so
        // cdn is DisableTactics=true again, the v1.21 shape;
        // no initial limit, same as before).
        check("tactics: cdn → DisableTactics=true again, no initial limit (v1.23: the tactics fetch hangs on his network)",
            cdnTactics.disableTactics &&
                cdnTactics.initialLimitProtocols.isEmpty() &&
                cdnTactics.initialLimitCandidateCount == 0)
        val conduitTactics = PsiphonConfigPure.tacticsForMethod("conduit")
        check("tactics: conduit → tactics stay ON (broker specs arrive via tactics)",
            !conduitTactics.disableTactics && conduitTactics.initialLimitProtocols.isEmpty())
        check("tactics: unknown/auto sanitises to the direct rule",
            PsiphonConfigPure.tacticsForMethod("auto") == directTactics &&
                PsiphonConfigPure.tacticsForMethod("bogus") == directTactics)

        // ---------- 6(b)+8(a). config JSON (runs for real) ----------
        val defaultJson = PsiphonConfigPure.buildConfigJson("/tmp/x")
        check("config: default build has pool 12, no DisableTactics, no initial limit",
            defaultJson.contains("\"ConnectionWorkerPoolSize\":12") &&
                !defaultJson.contains("DisableTactics") &&
                !defaultJson.contains("InitialLimitTunnelProtocols"))
        check("config: DisableTactics=true emits the field",
            PsiphonConfigPure.buildConfigJson("/tmp/x", disableTactics = true)
                .contains("\"DisableTactics\":true"))
        val cdnJson = PsiphonConfigPure.buildConfigJson("/tmp/x",
            disableTactics = true,
            initialLimitProtocols = PsiphonConfigPure.PROTOCOLS_FRONTED,
            initialLimitCandidateCount = 30)
        check("config: CDN build emits the FRONTED initial limit + candidate count 30",
            cdnJson.contains("\"InitialLimitTunnelProtocols\":[\"FRONTED-MEEK-OSSH\"") &&
                cdnJson.contains("\"InitialLimitTunnelProtocolsCandidateCount\":30") &&
                cdnJson.contains("\"DisableTactics\":true"))
        check("applyPoolSize: 12 → 16 (optimized), and only that field changes",
            PsiphonConfigPure.applyPoolSize(defaultJson, 16)
                .contains("\"ConnectionWorkerPoolSize\":16") &&
                !PsiphonConfigPure.applyPoolSize(defaultJson, 16)
                    .contains("\"ConnectionWorkerPoolSize\":12"))
        check("applyPoolSize: 12 → 12 is a no-op",
            PsiphonConfigPure.applyPoolSize(defaultJson, 12) == defaultJson)

        // ---------- 8(b). LAN branches in the config (runs for real) ----------
        check("config: LAN sharing ON emits ListenInterface any + the HTTP port",
            PsiphonConfigPure.buildConfigJson("/tmp/x", lanSharing = true)
                .contains("\"ListenInterface\":\"any\"") &&
                PsiphonConfigPure.buildConfigJson("/tmp/x", lanSharing = true)
                    .contains("\"LocalHttpProxyPort\":10810"))
        check("config: LAN sharing OFF emits neither ListenInterface nor a fixed HTTP port",
            !PsiphonConfigPure.buildConfigJson("/tmp/x", lanSharing = false)
                .contains("ListenInterface") &&
                !PsiphonConfigPure.buildConfigJson("/tmp/x", lanSharing = false)
                    .contains("LocalHttpProxyPort"))

        // ---------- source pins: 1(a)+4. the exit stamp ----------
        val connVerify = read("src/com/renamer/ConnVerify.kt")
        // v1.19 (audit BUG-33): the shared liveness check — a
        // fresh heartbeat is a live Psiphon session even when the
        // status row was cleared.
        check("activeTunnel: Psiphon branch — a connected Psiphon status rides the Psiphon SOCKS",
            connVerify.contains("PsiphonLivePure.isPsiphonLive(status, age)") &&
                connVerify.contains("ActiveTunnel(ExitSource.SOCKS, p, \"psiphon\")"))
        val quick = read("src/com/renamer/QuickConnect.kt")
        check("stampExitFromTunnel: the merge rule decides what is written (ExitStampPure.merge)",
            quick.substringAfter("fun stampExitFromTunnel").contains("ExitStampPure.merge("))
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val psiphonConnect = read("src/com/renamer/PsiphonConnect.kt")
        check("chain path: the WARP leg (raiseWarpLeg) never stamps — no begin/stamp inside it",
            !psiphonConnect.substringAfter("private fun raiseWarpLeg")
                .substringBefore("fun stop(ctx: Context, gen").contains("SessionHistory.begin") &&
                !psiphonConnect.substringAfter("private fun raiseWarpLeg")
                    .substringBefore("fun stop(ctx: Context, gen").contains("stampExitFromTunnel"))
        check("chain path: the poll loop begins the psiphon row (superseding the warp row) and stamps the final hop",
            psiphonConnect.contains("SessionHistory.begin(ctx, \"psiphon\",") &&
                psiphonConnect.contains("SessionHistory.setExit(ctx, \"\", code, country, \"\", startMs)"))
        check("chain path: the WARP-leg stamps (WG rung + VpnClientService TUN) are startMs-gated via setExit, so begin(\"psiphon\") supersedes them",
            simple.contains("SessionHistory.begin(ctx, \"warp\", rec.name, \"wireguard\", rec.gatewayIp)") &&
                read("src/com/renamer/VpnClientService.kt")
                    .contains("SessionHistory.begin(applicationContext, sessionTag"))

        // ---------- source pins: 1(c). the shared first-tap retry ----------
        val ensure = simple.substringAfter("fun ensureWarpExists")
            .substringBefore("private fun runWgRungHeadless")
        check("ensureWarpExists: the retry lives here, on the shared fingerprint, bounded to one retry",
            ensure.contains("WarpFetchRetryPure.diedAfterEnrollment(enrolled, records, fetchMs)") &&
                ensure.contains("retrying once"))
        val connectAuto = simple.substringAfter("fun connectAuto(ctx: Context, onStatus: (String) -> Unit): AutoResult {")
        check("connectAuto: its own duplicate retry is GONE (no diedAfterEnroll block) — it uses the shared helper",
            !connectAuto.contains("val diedAfterEnroll =") &&
                connectAuto.contains("val warpReady = ensureWarpExists(ctx, onStatus)"))

        // ---------- source pins: 2. proven stop + adoptFd + stale-VPN check ----------
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val closeTunFd = service.substringAfter("private fun closeTunFd()")
            .substringBefore("private fun fail(reason: String)")
        check("closeTunFd: adoptFd closes the EXACT fd (fromFd only closed its dup — the v1.17 bug)",
            closeTunFd.contains("ParcelFileDescriptor.adoptFd(fd).close()") &&
                !closeTunFd.contains("fromFd(fd)"))
        check("closeTunFd KDoc: corrected — it says adoptFd takes ownership (not the old fromFd claim)",
            service.substringAfter("v1.11 (the dead-VPN bug, precisely)")
                .substringBefore("private fun closeTunFd()").contains("adoptFd() takes ownership"))
        check("stopAndWait: requires a PROVEN marker (content) and retries the stop once on timeout/unproven",
            psiphonConnect.contains("waitForProvenMarker(ctx, startedAt, timeoutMs)") &&
                psiphonConnect.contains("waitForProvenMarker(ctx, startedAt, 5_000L)") &&
                psiphonConnect.contains("Psiphon stop NOT proven"))
        val disconnectNow = simple.substringAfter("fun disconnectNow(ctx: Context) {")
            .substringBefore("// ---------- WARP headless connect")
        // UPDATED for v1.18 (not a failure — the old pin asserted
        // the v1.17 wasLive + isAnyVpnOn gate; the re-stop is now
        // gated on the stop PROOF, because the status row the old
        // gate read could already have been cleared while the
        // tunnel was up — Eyyd).
        check("disconnectNow: post-disconnect stale-VPN check (stop NOT proven → warn + re-stop once)",
            disconnectNow.contains("val proven = try { PsiphonConnect.stopAndWait(ctx) }") &&
                disconnectNow.contains("if (!proven) {") &&
                disconnectNow.contains("re-issuing our stop once"))

        // ---------- source pins: 3. onRevoke ----------
        check("PsiphonVpnService.onRevoke: clears the status first, ends the row as permission_revoked, tears down",
            service.contains("override fun onRevoke()") &&
                service.contains("PsiphonConnect.clearStatus(this)") &&
                service.contains("SessionHistory.end(applicationContext, \"VPN permission revoked\", \"psiphon\", \"permission_revoked\")") &&
                service.contains("teardownPsiphon(stopService = true)"))

        // ---------- source pins: 6(a). the shared speed scan ----------
        // v1.19 (audit BUG-13/S-03 + BUG-06a): the scan order
        // takes the warm gateway first, and the sweep is
        // cancel-checked.
        check("pickFastestGateway exists in SimpleConnect and scans the capped candidate list via tcpSweep",
            simple.contains("fun pickFastestGateway(ctx: Context, recordGateway: String, log: (String) -> Unit): String") &&
                simple.contains("WarpGatewayScanPure.orderCandidates(") &&
                simple.contains("warmGateway = warmGw") &&
                simple.contains("SharedScanner.tcpSweep(pickCandidates, port = 443") &&
                simple.contains("isCancelled = { cancelled }"))
        check("plain WARP: connectWarpHeadlessTun's FIRST gateway is the scan winner (record gateway is the fallback)",
            simple.substringAfter("private fun connectWarpHeadlessTun")
                .substringBefore("private fun nextJudgeCandidate")
                .contains("pickFastestGateway(ctx, rec.gatewayIp)"))
        check("chain hop 1: raiseWarpLeg's FIRST gateway is the scan winner",
            psiphonConnect.contains("SimpleConnect.pickFastestGateway(ctx, recordGw, log)"))
        check("race probe: probeEngine routes through the same pick (via connectWarpHeadlessTun — single choke point, no double scan)",
            simple.substringAfter("private fun probeEngineBody")
                .substringBefore("fun measureSpeedThroughSocks")
                .contains("connectWarpHeadless(ctx, rec)") &&
                simple.substringAfter("private fun probeEngineBody")
                    .substringBefore("fun measureSpeedThroughSocks")
                    .contains("pickFastestGateway"))
        check("scan line: logs healthy count + winner + recorded speed + latency",
            simple.contains("WARP speed scan: \${healthy.size} of \${pickCandidates.size} gateways healthy; fastest \$winner"))

        // ---------- source pins: 6(b). tactics wiring + summary path ----------
        val psiphonConfig = read("src/com/renamer/PsiphonConfig.kt")
        check("PsiphonConfig: both builders pass the per-method tactics into the pure builder",
            psiphonConfig.contains("PsiphonConfigPure.tacticsForMethod(method)") &&
                psiphonConfig.contains("disableTactics = tactics.disableTactics") &&
                psiphonConfig.contains("initialLimitCandidateCount = tactics.initialLimitCandidateCount"))
        check("PsiphonConfig: the pool size goes through the pure function (proven, not a silent replace)",
            psiphonConfig.contains("PsiphonConfigPure.applyPoolSize(json, poolSize)"))
        check("connect logs the pool size + tactics at connect (main process)",
            psiphonConnect.contains("Psiphon config: ConnectionWorkerPoolSize=\$poolSize"))
        // v1.19 (audit BUG-45 + BUG-18): the service logs the
        // pool size + EgressRegion + timeout parsed back from
        // the config ACTUALLY dialled (the Intent's), not from
        // its own prefs — the old line reported intent.
        check("service logs the pool size + tactics for the dialled config",
            service.contains("Psiphon config (dialled): ConnectionWorkerPoolSize=\$poolSize") &&
                service.contains("EgressRegion=") &&
                service.contains("EstablishTunnelTimeoutSeconds="))
        val trace = read("src/com/renamer/ConnectTracePure.kt")
        check("summary path intact: the poll loop still names the real provider/IP/SNI once the winner is actually fronted",
            psiphonConnect.contains("ConnectTracePure.psiphonConnectSummaryLine(") &&
                trace.contains("fun frontingPartName(frontingProviderId: String, sni: String): String") &&
                trace.contains("BACEC04E64813F2B") && trace.contains("089D05B86ACE8D3B"))

        // ---------- source pins: 8(c). the HTTP port log ----------
        check("onListeningHttpProxyPort logs the CONFIGURED port next to the actual one (LAN-on match is device-checkable)",
            service.contains("PsiphonOptions.httpPort(this)") &&
                service.contains("configured \$configured"))

        // ---------- open question: the double start ----------
        check("service start logs startId + flags (redelivery vs a second request is visible in the next log)",
            service.contains("startId=\$startId flags=\$flags") &&
                service.contains("START_FLAG_REDELIVERY"))

        println("== TestV117Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
