package com.renamer

import java.io.File

/** فری‌نت ساده — v1.18 MODEL pins (TestV118Model).
 *
 * Pure JVM, no Android: PsiphonLivePure compiles for real and
 * runs; everything Android-bound (PsiphonConnect, QuickConnect,
 * SimpleConnect, PsiphonVpnService, WarpIdentity, the activity)
 * is pinned by exact anchors in the live tree, the FreeNet-suite
 * way. No network use. Expect 0 FAIL.
 *
 * What it pins (the button bug, model half):
 *  (a) reconcile never clears a traffic-verified live status
 *      (PsiphonLivePure.mayClearStale — pure decision table);
 *  (b) disconnectNow stops the real tunnel even with an
 *      already-cleared status row (stopAndWait's reality gate
 *      + the proven-result re-stop, not the wasLive flag);
 *  (c) the power tap takes disconnect when a TUN is up
 *      regardless of the status row (tapBranch table +
 *      liveMethod's heartbeat fallback as the choke point);
 *  (d) the tick keeps a live connected status green (the
 *      heartbeat touch points in the service + the fresh
 *      heartbeat read in liveMethod).
 *  Plus the transport check itself: isAnyVpnOn scans ALL
 *  networks and consults the heartbeat (the v1.17
 *  active-network-only check was blind to our own TUN).
 */
object TestV118Model {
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
        val quick = read("src/com/renamer/QuickConnect.kt")
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val warpId = read("src/com/renamer/WarpIdentity.kt")

        // ---------- (a). the reconcile decision (pure, runs for real) ----------
        check("mayClearStale: connected| + fresh heartbeat (10 s) → NEVER clear",
            !PsiphonLivePure.mayClearStale("connected|France|FR", 10_000L))
        check("mayClearStale: connected| + heartbeat at the boundary (45 s) → NEVER clear",
            !PsiphonLivePure.mayClearStale("connected|France|FR", 45_000L))
        check("mayClearStale: connected| + stale heartbeat (60 s) → clear",
            PsiphonLivePure.mayClearStale("connected|France|FR", 60_000L))
        check("mayClearStale: connected| + NO heartbeat file (service dead) → clear",
            PsiphonLivePure.mayClearStale("connected|France|FR", null))
        check("mayClearStale: connecting| is never cleared here (its own timeout owns it)",
            !PsiphonLivePure.mayClearStale("connecting|dial", null))
        check("mayClearStale: failed| is never cleared here (a verdict survives teardown)",
            !PsiphonLivePure.mayClearStale("failed|no traffic", null))
        check("mayClearStale: empty status → nothing to clear",
            !PsiphonLivePure.mayClearStale("", null))
        check("isHeartbeatFresh: null → false; 0 → true; 45 001 ms → false; clock jump (negative) → fresh",
            !PsiphonLivePure.isHeartbeatFresh(null) &&
                PsiphonLivePure.isHeartbeatFresh(0L) &&
                !PsiphonLivePure.isHeartbeatFresh(45_001L) &&
                PsiphonLivePure.isHeartbeatFresh(-5_000L))
        check("HEARTBEAT_FRESH_MS is 45 s (2x the 20 s heartbeat cadence + margin)",
            PsiphonLivePure.HEARTBEAT_FRESH_MS == 45_000L)

        // ---------- (c). the power-tap branch (pure, runs for real) ----------
        check("tapBranch: busy → cancel (even when live)",
            PsiphonLivePure.tapBranch(true, true, 10_000L) == "cancel")
        check("tapBranch: status connected → disconnect",
            PsiphonLivePure.tapBranch(false, true, null) == "disconnect")
        check("tapBranch: NO status row but a FRESH heartbeat → disconnect (Eyyd: the row was cleared, the tunnel was up)",
            PsiphonLivePure.tapBranch(false, false, 10_000L) == "disconnect")
        check("tapBranch: no status, stale heartbeat → connect",
            PsiphonLivePure.tapBranch(false, false, 60_000L) == "connect")
        check("tapBranch: no status, no heartbeat → connect",
            PsiphonLivePure.tapBranch(false, false, null) == "connect")

        // ---------- (b). the stop-proof gate (pure, runs for real) ----------
        check("needsStopProof: status connected → prove the stop",
            PsiphonLivePure.needsStopProof(true, null))
        check("needsStopProof: NO status but a FRESH heartbeat → prove the stop (the row was cleared, the tunnel is up)",
            PsiphonLivePure.needsStopProof(false, 10_000L))
        check("needsStopProof: no status, stale heartbeat → nothing to prove (instant cancel stays instant)",
            !PsiphonLivePure.needsStopProof(false, 60_000L))
        check("needsStopProof: no status, no heartbeat → nothing to prove",
            !PsiphonLivePure.needsStopProof(false, null))

        // ---------- the heartbeat file: writer + reader exist ----------
        check("PsiphonConnect: heartbeat file helpers exist (touch / delete / age / fresh)",
            connect.contains("const val HEARTBEAT_FILE = \"psiphon_heartbeat.txt\"") &&
                connect.contains("fun touchHeartbeat(ctx: Context)") &&
                connect.contains("fun deleteHeartbeat(ctx: Context)") &&
                connect.contains("fun heartbeatAgeMs(ctx: Context") &&
                connect.contains("fun isHeartbeatFresh(ctx: Context"))
        check("PsiphonConnect.stop: a stop request deletes the heartbeat at once (a disconnect in flight never reads live)",
            connect.substringAfter("fun stop(ctx: Context) {")
                .substringBefore("\n}\n").contains("deleteHeartbeat(ctx)"))

        // ---------- (d). the service touches the heartbeat at every proof point ----------
        check("service: the heartbeat is touched the moment traffic is verified (beside setStatus connected|)",
            service.contains("PsiphonConnect.touchHeartbeat(this)") &&
                service.substringAfter("trafficVerified = true")
                    .substringBefore("armHeartbeat()")
                    .contains("PsiphonConnect.touchHeartbeat(this)"))
        check("service: a passing heartbeat probe re-touches (gated on the live run — a stale run never resurrects)",
            service.contains("private fun touchHeartbeatIfLive(myGen: Int)") &&
                service.contains("if (myGen != runGen || stopped || !trafficVerified) return") &&
                service.contains("touchHeartbeatIfLive(myGen)"))
        // v1.19 (audit BUG-05): hadTun reads the captured
        // teardownFd now, not the live field.
        check("service: teardown deletes the heartbeat at its start (next to the tun-stopped marker delete)",
            service.substringAfter("val hadTun = teardownFd >= 0")
                .substringBefore("Thread({")
                .contains("PsiphonConnect.deleteHeartbeat(this)"))
        check("service: run start deletes a stale heartbeat file from the previous run (liveness is re-proven, never inherited)",
            service.substringAfter("stopped = false")
                .substringBefore("runNetworkFailures = 0")
                .contains("PsiphonConnect.deleteHeartbeat(this)"))

        // ---------- (b). stopAndWait: the reality gate ----------
        check("stopAndWait: the poll gate is the status row OR a fresh heartbeat (read BEFORE stop() deletes the file)",
            connect.contains("val live = status(ctx).startsWith(\"connected|\") || isHeartbeatFresh(ctx, startedAt)"))
        // v1.19 (user TOP priority): the marker wait is now
        // gated on the FULL disconnect proof (marker + service
        // dead + no VPN transport + heartbeat absent), with a
        // retry + a bounded grace + a final reality re-probe.
        check("stopAndWait: still requires a PROVEN marker (content) and retries the stop once on timeout/unproven",
            connect.contains("if (waitForProvenMarker(ctx, startedAt, timeoutMs) && isDisconnectProven(ctx, startedAt))") &&
                connect.contains("if (waitForProvenMarker(ctx, startedAt, 5_000L) && isDisconnectProven(ctx, startedAt))") &&
                connect.contains("isDisconnectProven(ctx, startedAt)"))

        // ---------- (c). liveMethod: the heartbeat fallback (the choke point) ----------
        check("liveMethod: a fresh heartbeat returns M_PSIPHON even with no status row (the whole home UI reads through here)",
            quick.contains("} else if (PsiphonConnect.isHeartbeatFresh(ctx)) {") &&
                quick.substringAfter("} else if (PsiphonConnect.isHeartbeatFresh(ctx)) {")
                    .substringBefore("} else {")
                    .contains("M_PSIPHON"))

        // ---------- the transport check itself ----------
        check("isAnyVpnOn: consults the Psiphon heartbeat first (our own TUN is invisible to the transport scan)",
            warpId.contains("if (PsiphonConnect.isHeartbeatFresh(ctx)) return true"))
        check("isAnyVpnOn: scans ALL networks for TRANSPORT_VPN, not just the active one (per-UID activeNetwork stays WiFi)",
            warpId.contains("cm.allNetworks.any { net ->") &&
                warpId.contains("hasTransport(NetworkCapabilities.TRANSPORT_VPN)") &&
                !warpId.contains("cm.getNetworkCapabilities(cm.activeNetwork)"))

        // ---------- (b). disconnectNow: proven-result re-stop + logging ----------
        val disconnectNow = simple.substringAfter("fun disconnectNow(ctx: Context) {")
            .substringBefore("\n    // ---------- WARP headless connect")
        check("disconnectNow: logs the request (state before the stop) so the next log PROVES the stop was attempted",
            disconnectNow.contains("Disconnect requested (state before stop:"))
        check("disconnectNow: captures the proven result of stopAndWait and logs it",
            disconnectNow.contains("val proven = try { PsiphonConnect.stopAndWait(ctx) }") &&
                disconnectNow.contains("Psiphon stop: "))
        check("disconnectNow: the re-stop is gated on the PROOF (!proven), not the old wasLive flag",
            disconnectNow.contains("if (!proven) {") &&
                disconnectNow.contains("Psiphon stop NOT proven — re-issuing our stop once.") &&
                !disconnectNow.contains("if (wasLive) {"))
        // v1.19 (audit BUG-09): the re-stop is generation-
        // stamped (stop(ctx, myGen)) — a stale re-stop must
        // never kill a fresh session.
        check("disconnectNow: the re-stop still re-issues OUR stops only (Psiphon stop + VpnClientService STOP + aether stop)",
            disconnectNow.contains("PsiphonConnect.stop(ctx, myGen)") &&
                disconnectNow.contains("action = \"STOP\"") &&
                disconnectNow.contains("AetherBridge.stopSessionTunnel()"))

        println("== TestV118Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
