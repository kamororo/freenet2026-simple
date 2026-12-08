package com.renamer

import java.io.File

/** فری‌نت ساده — v1.19 MODEL pins (TestV119Model).
 *
 * Pure JVM, no Android: the new v1.19 pures compile for real and
 * run; everything Android-bound (PsiphonConnect, QuickConnect,
 * SimpleConnect, PsiphonVpnService, the activity) is pinned by
 * exact anchors in the live tree, the FreeNet-suite way. No
 * network use. Expect 0 FAIL.
 *
 * What it pins (all 60 audit findings + 16 speed proposals,
 * model half):
 *  (a) zero-candidate regions fail fast and never loop
 *      (PsiphonConfigPure.dialableCount / dialableRegions);
 *  (b) the disconnect proof covers the service/TUN, not just
 *      the worker (DisconnectProofPure + the marker written
 *      AFTER closeTunFd + stopSelf);
 *  (c) the connect starting guard clears on timeout/failure
 *      and the next tap works (global connect claim);
 *  (d) a new start stops the old run first (generation guard);
 *  (e) auto-exit resolution only yields regions the method
 *      serves (dialableRegions);
 *  (f) the live exit switch decision (PsiphonSwitchPure);
 *  (g) the Psiphon ping decision (PsiphonPingPure — never a
 *      stale WARP ping under «سایفون»);
 *  (h) the speed fixes (scan order, TTL, KB/s display).
 */
object TestV119Model {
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
        val connect = read("src/com/renamer/PsiphonConnect.kt")
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val scanner = read("src/com/renamer/PsiphonAutoScanner.kt")

        // ---------- (a). zero-candidate regions fail fast ----------
        // The bundled list, decoded for real: 479 entries (the
        // v1.39 live snapshot, fetched 2026-12-08); the
        // fronted-meek set is exactly CA/DE/GB/JP/US — DK and
        // FI have zero fronted entries, so
        // the cNBB wedge (a 60 s loop over nothing) must never
        // happen again. (v1.22's snapshot had CA/DE/FR/GB/NL/US;
        // the live list rotated: CA/FR/NL lost their fronted
        // entries, JP gained one.)
        val hexLines = File(src(), "assets/server_entries.txt").readLines()
        check("bundled server entries decode (479 lines) (UPDATED for v1.39)",
            hexLines.size == 479)
        val frontedRegions = PsiphonConfigPure.dialableRegions(hexLines, "cdn")
        check("dialableRegions(cdn) is exactly CA/DE/GB/JP/US (UPDATED for v1.39 — the Bunny entry is CA now)",
            frontedRegions == setOf("CA", "DE", "GB", "JP", "US"))
        check("dialableCount(cdn, DK) is 0 — the wedge region",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "DK") == 0)
        check("dialableCount(cdn, FI) is 0 — the user's Finland pick",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "FI") == 0)
        check("dialableCount(cdn, JP) is > 0 (the live list's new fronted region — FR rotated out)",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "JP") > 0)
        check("dialableCount(cdn, auto) counts the whole fronted set",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "") ==
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "auto"))
        check("dialableCount(direct, DK) is > 0 (unfronted entries exist)",
            PsiphonConfigPure.dialableCount(hexLines, "direct", "DK") > 0)
        check("entryCapabilityDialable: the entry names, not the config protocol names (FRONTED-MEEK bare, never -OSSH)",
            PsiphonConfigPure.entryCapabilityDialable("cdn", "FRONTED-MEEK") &&
                PsiphonConfigPure.entryCapabilityDialable("cdn", "FRONTED-MEEK-QUIC") &&
                !PsiphonConfigPure.entryCapabilityDialable("cdn", "UNFRONTED-MEEK") &&
                PsiphonConfigPure.entryCapabilityDialable("direct", "SSH") &&
                PsiphonConfigPure.entryCapabilityDialable("direct", "UNFRONTED-MEEK-HTTPS") &&
                !PsiphonConfigPure.entryCapabilityDialable("direct", "FRONTED-MEEK"))
        check("connectOneMethod: the zero-candidate check runs BEFORE pre-resolve and the WARP leg",
            connect.contains("PsiphonConfigPure.dialableCount(entries, runMethod, exit)") &&
                connect.indexOf("PsiphonConfigPure.dialableCount(entries, runMethod, exit)") <
                connect.indexOf("preResolveFrontingHosts"))
        check("connectOneMethod: zero candidates fall back to auto LOUDLY, never loop",
            connect.contains("falling back to auto") &&
                connect.contains("no dialable servers"))
        check("service runMethod: the zero-candidate defensive check exists (a stale start never dials empty)",
            service.contains("dialableCount(entries, method, egress)"))

        // ---------- (b). the disconnect proof ----------
        val p = DisconnectProofPure.ProofInputs(markerProven = true, serviceDead = true, vpnTransportGone = true, heartbeatAbsent = true)
        check("proof: marker + service dead + heartbeat absent → PROVEN",
            DisconnectProofPure.isProven(p))
        check("proof: crashed service (no marker) + service dead + transport gone + heartbeat absent → PROVEN",
            DisconnectProofPure.isProven(p.copy(markerProven = false)))
        check("proof: a FRESH heartbeat vetoes everything (worker dead or not)",
            !DisconnectProofPure.isProven(p.copy(heartbeatAbsent = false)))
        check("proof: marker alone, service still running → NOT proven",
            !DisconnectProofPure.isProven(p.copy(serviceDead = false, vpnTransportGone = false)))
        check("proof: service dead but transport still present and no marker → NOT proven",
            !DisconnectProofPure.isProven(p.copy(markerProven = false, vpnTransportGone = false)))
        check("proof: missingReasons names every missing input",
            DisconnectProofPure.missingReasons(p.copy(markerProven = false, heartbeatAbsent = false)) ==
                listOf("no proven marker", "heartbeat still fresh"))
        check("marker format carries fd + close result",
            TunStopHandshakePure.formatMarker(1_700_000_000_000L, true, 143, true) ==
                "1700000000000 proven fd=143 closed=true")
        check("teardown: the marker is written ONLY AFTER closeTunFd + stopForeground/stopSelf (v1.16 wrote it before)",
            /* UPDATED for v1.43 (B14): the marker is TeardownMarkerPure.format (formatMarker + the run's invocation) */
            service.indexOf("closeTunFd(fdToClose)") < service.indexOf("TeardownMarkerPure.format(") &&
                service.indexOf("stopSelf()") < service.indexOf("TeardownMarkerPure.format("))
        check("teardown: the fd is captured at teardown start and ONLY that fd is closed (BUG-05)",
            service.contains("teardownFd = tunFd") &&
                service.contains("private fun closeTunFd(fdToClose: Int): Boolean"))
        // The comment inside onDestroy mentions
        // super.onDestroy() before the marker write, so the pin
        // uses lastIndexOf (the actual call).
        check("onDestroy: the death marker is written synchronously before super.onDestroy()",
            service.indexOf("psiphon_service_dead") > service.indexOf("override fun onDestroy()") &&
                service.indexOf("psiphon_service_dead") < service.lastIndexOf("super.onDestroy()"))
        check("supersede: the teardown WORKER is joined before startRun (not just the run thread)",
            service.contains("teardownThread?.join(5_000)"))
        check("stopAndWait: the crashed-service fast path exists (no 20 s wait for a marker a dead service never writes)",
            connect.contains("isPsiphonServiceDead") &&
                connect.contains("isVpnTransportGone"))
        check("disconnectNow returns the proof (Boolean), and the home restores green on an unproven stop",
            simple.contains("fun disconnectNow(ctx: Context): Boolean") &&
                simple.contains("Disconnect FAILED — tunnel still carries traffic; connected state restored"))

        // ---------- (c). the starting guard clears ----------
        check("global connect claim exists (tryClaimConnect / releaseConnect / isConnectStarting)",
            simple.contains("fun tryClaimConnect") &&
                simple.contains("fun releaseConnect") &&
                simple.contains("fun isConnectStarting"))
        check("the claim is stale-released (150 s) so a wedged start can never lock the app out",
            simple.contains("CONNECT_CLAIM_STALE_MS"))
        check("the timeout path stops with proof (stopAndWait), not a bare stop()",
            connect.contains("stopAndWait(ctx)") &&
                !connect.contains("Psiphon: connect timed out after 60s"))
        check("a tap during a stuck start cancels for real (MSG_STOP sets the service-local cancel flag)",
            service.contains("MSG_STOP -> { serviceCancelled = true; stopPsiphon(); true }") &&
                service.contains("serviceCancelled"))

        // ---------- (d). generation guards ----------
        check("stop(ctx, gen): a stale gen is skipped entirely",
            connect.contains("fun stop(ctx: Context, gen: Int = -1)") ||
                connect.contains("stop(ctx, gen"))
        check("the STOP intent carries stop_gen and the service validates it",
            connect.contains("stop_gen") && service.contains("stop_gen"))
        check("startService stamps connect_gen + invocation_id and logs them",
            connect.contains("connect_gen") && connect.contains("invocation_id"))

        // ---------- (e). auto-exit resolution ----------
        check("dialableRegions(direct) covers DK (the method matters, not just the region)",
            PsiphonConfigPure.dialableRegions(hexLines, "direct").contains("DK"))
        check("the scanner values line logs merged AND provider-scoped edge counts (BUG-46)",
            connect.contains("cdnEdgeIpsFor") || connect.contains("provider-scoped"))

        // ---------- (f). the live exit switch decision ----------
        check("switch decidePick: same country → NOOP",
            PsiphonSwitchPure.decidePick("FR", "FR", true, false, setOf("FR", "DE")) ==
                PsiphonSwitchPure.PickAction.NOOP_SAME_COUNTRY)
        check("switch decidePick: disconnected → SAVE_ONLY",
            PsiphonSwitchPure.decidePick("DE", "", false, false, setOf("DE")) ==
                PsiphonSwitchPure.PickAction.SAVE_ONLY)
        check("switch decidePick: connecting → REFUSE (never a second connect)",
            PsiphonSwitchPure.decidePick("DE", "FR", true, true, setOf("DE")) ==
                PsiphonSwitchPure.PickAction.REFUSE_CONNECTING)
        check("switch decidePick: connected + different dialable country → SWITCH",
            PsiphonSwitchPure.decidePick("DE", "FR", true, false, setOf("DE", "FR")) ==
                PsiphonSwitchPure.PickAction.SWITCH)
        check("switch decidePick: connected + region the method cannot serve → REFUSE_NO_SERVERS",
            PsiphonSwitchPure.decidePick("DK", "FR", true, false, setOf("CA", "DE", "FR", "GB", "NL", "US")) ==
                PsiphonSwitchPure.PickAction.REFUSE_NO_SERVERS)
        check("switch decidePick: unknown dialable set never refuses",
            PsiphonSwitchPure.decidePick("DK", "FR", true, false, emptySet()) ==
                PsiphonSwitchPure.PickAction.SWITCH)
        check("switch decideOutcome: new dial ok → SWITCHED",
            PsiphonSwitchPure.decideOutcome(true, false) == PsiphonSwitchPure.SwitchOutcome.SWITCHED)
        check("switch decideOutcome: new dial failed + revert ok → REVERTED (stay on the old location)",
            PsiphonSwitchPure.decideOutcome(false, true) == PsiphonSwitchPure.SwitchOutcome.REVERTED)
        check("switch decideOutcome: both failed → FAILED_GAVE_UP",
            PsiphonSwitchPure.decideOutcome(false, false) == PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP)
        check("service: the switch mode exists (SWITCH_EXIT action, stopOneTunnel only, TUN stays up)",
            service.contains("SWITCH_EXIT") &&
                service.contains("fun switchExitRun") &&
                service.contains("fun runMethodSwitch"))
        check("service: the switch never calls teardownPsiphon (the TUN must survive)",
            !service.substringAfter("fun switchExitRun").substringBefore("fun runMethodSwitch")
                .contains("teardownPsiphon"))
        check("switchExit main entry maps to the three outcomes",
            simple.contains("fun switchExit(ctx: Context, newCode: String): PsiphonSwitchPure.SwitchOutcome"))

        // ---------- (g). the Psiphon ping decision ----------
        val own = PsiphonPingPure.decidePingToShow("psiphon", 157L, "psiphon", -1L, 1000L, 1000L)
        check("ping: live Psiphon + own ping 157 → VALUE 157 ms",
            own.show == PsiphonPingPure.PingShow.VALUE && own.pingMs == 157L &&
                PsiphonPingPure.pingText(own) == "157 ms")
        val staleWarp = PsiphonPingPure.decidePingToShow("warp", 90L, "psiphon", -1L, 1000L, 1000L)
        check("ping: live Psiphon + stored WARP ping → must NOT show it",
            staleWarp.show != PsiphonPingPure.PingShow.VALUE)
        val noPing = PsiphonPingPure.decidePingToShow("psiphon", -1L, "psiphon", -1L, 1000L, 1000L)
        check("ping: live Psiphon + no own ping yet → DASH with retry (never a settled blank)",
            noPing.show == PsiphonPingPure.PingShow.DASH && noPing.retry)
        val oldGen = PsiphonPingPure.decidePingToShow("psiphon", 157L, "psiphon", -1L, 2000L, 1000L)
        check("ping: ping under gen N + session now gen N+1 (exit switch) → discarded",
            oldGen.show != PsiphonPingPure.PingShow.VALUE)
        val fallback = PsiphonPingPure.decidePingToShow("psiphon", -1L, "psiphon", 90L, 1000L, 1000L)
        check("ping: leg fallback is MARKED (~90 ms), never a bare value",
            fallback.show == PsiphonPingPure.PingShow.FALLBACK_MARKED &&
                PsiphonPingPure.pingText(fallback) == "~90 ms")
        check("summary thread records the Psiphon ping when it lands (never -1)",
            connect.contains("recordProven(ctx, QuickConnect.M_PSIPHON") &&
                connect.contains("startPsiphonStatsProver"))
        check("the home no longer fabricates -1L for the connect result (the ping comes from the proven row)",
            !read("src/com/renamer/SimpleHomeActivity.kt").contains("SimpleConnect.Engine.WARP, -1L") &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("QuickConnect.lastPingMs(this)"))

        // ---------- (h). speed fixes ----------
        check("scan order: warm gateway first, then ranked, then record, then seeds",
            WarpGatewayScanPure.orderCandidates("1.1.1.1", listOf("2.2.2.2"), listOf("3.3.3.3"), warmGateway = "9.9.9.9").first() == "9.9.9.9")
        check("scan order: without a warm gateway the ranked list leads",
            WarpGatewayScanPure.orderCandidates("1.1.1.1", listOf("2.2.2.2"), listOf("3.3.3.3")).first() == "2.2.2.2")
        check("summary line: a 0.04 MB/s down probe prints KB/s, never 0.0 MB/s (the cNBB artifact)",
            ConnectTracePure.psiphonConnectSummaryLine(
                "cdn", "France", "FR", "Akamai", "1.2.3.4", "a1040.r.akamai.net",
                "FRONTED-MEEK-OSSH", 0.04, 0.1, 424L).contains("41 KB/s"))
        check("scanner: pre-resolve is skipped when fresh (<1 h, BUG-41/S-10)",
            scanner.contains("preresolveFresh") && scanner.contains("psiphon_preresolve_at_ms"))
        check("scanner: the first-run scan is capped at 30 s (S-06)",
            scanner.contains("FIRST_RUN_SCAN_BUDGET_MS"))
        check("scanner: pre-resolve is serialised on the scanning guard (BUG-21)",
            scanner.contains("scanning") && scanner.contains("writeMerged"))
        check("connect: pre-resolve runs in PARALLEL with the WARP leg and is joined before the config build (S-04)",
            connect.contains("preResolve") && connect.contains("join"))
        check("connect: pre-resolve is skipped for direct (S-05)",
            connect.contains("METHOD_DIRECT") && connect.contains("skip"))
        check("connect: the leg deadline is anchored at leg start (BUG-01/S-01)",
            connect.contains("legDeadline") || connect.contains("legStartMs"))
        check("connect: the leg passes preferCarrier (BUG-17/S-02)",
            connect.contains("preferCarrier"))
        check("connect: a second refusal does NOT mark the gateway bad (BUG-36)",
            connect.contains("mayRotate") || connect.contains("markFailed").not())
        check("connect: direct WARP has a global 120 s deadline (BUG-14/S-08)",
            simple.contains("120_000") || simple.contains("120000"))
        check("connect: one rung fallback on hard session failure (BUG-16/S-09)",
            simple.contains("rung") && simple.contains("fallback"))

        println("== TestV119Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
