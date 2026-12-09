package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.33 pins (TestV133Model).
 *
 * Pure JVM: V133Pure (PsiphonRotationPure, SingleServerFailFastPure,
 * NetKeyMigratePure, ServiceLogDrainPure) runs for real, fed with the exact
 * lines of device log m6rC (2026-12-07 13:56–13:57 Tehran, v1.32, Wi-Fi,
 * Psiphon «CDN fronting» pinned to Bunny). The Android wiring
 * (PsiphonConnect, PsiphonVpnService, PsiphonAutoScanner, NetworkProfile,
 * WarpSpeedMemory) is pinned by exact anchors. The v1.32 WARP behaviour is
 * pinned unchanged (WarpDial strict per-network pairs, SNI plumbing).
 * Expect 0 FAIL.
 */
object TestV133Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val home = read(S + "SimpleHomeActivity.kt")
        val psiphon = read(S + "PsiphonConnect.kt")
        val svc = read(S + "PsiphonVpnService.kt")
        val scanner = read(S + "PsiphonAutoScanner.kt")
        val netProf = read(S + "NetworkProfile.kt")
        val speed = read(S + "WarpSpeedMemory.kt")
        val dial = read(S + "WarpDial.kt")
        val simple = read(S + "SimpleConnect.kt")

        val AK = PsiphonMethodsPure.CDN_AKAMAI
        val FA = PsiphonMethodsPure.CDN_FASTLY
        val BU = PsiphonMethodsPure.CDN_BUNNY
        val ED = PsiphonMethodsPure.CDN_EDGE
        val ALL = CdnFastPathPure.TIER_ALL_FRONTED

        // ---------- (A) rotation plan ----------
        val counts = mapOf(AK to 5, FA to 3, BU to 1, ED to 4, ALL to 12)
        val p1 = PsiphonRotationPure.plan(BU, counts, edgeCovered = true, allFrontedAdds = true, hasWarpRecord = true)
        check("(A) Bunny pinned → Akamai, Fastly, edge, all fronted, then direct (WARP leg)",
            p1.map { it.provider } == listOf(AK, FA, ED, PsiphonMethodsPure.CDN_AUTO.let { ALL }, PsiphonMethodsPure.METHOD_DIRECT))
        check("(A) the pinned provider is never a rotation step", p1.none { it.kind == PsiphonRotationPure.KIND_CDN && it.provider == BU })
        check("(A) the direct step is last and is the WARP-leg method",
            p1.last().kind == PsiphonRotationPure.KIND_DIRECT && p1.last().provider == PsiphonMethodsPure.METHOD_DIRECT)
        val p2 = PsiphonRotationPure.plan(BU, counts, edgeCovered = false, allFrontedAdds = false, hasWarpRecord = false)
        check("(A) no WARP record → no direct step (a CDN tap never builds WARP)", p2.none { it.kind == PsiphonRotationPure.KIND_DIRECT })
        check("(A) edge only when covered; all-fronted only when it adds entries", p2.map { it.provider } == listOf(AK, FA))
        val p3 = PsiphonRotationPure.plan(AK, mapOf(AK to 5, FA to 0, BU to 1, ED to 0, ALL to 6), true, true, true)
        check("(A) zero-server providers skipped; Akamai pinned → Bunny, all, direct",
            p3.map { it.provider } == listOf(BU, ALL, PsiphonMethodsPure.METHOD_DIRECT))
        val p4 = PsiphonRotationPure.plan(FA, emptyMap(), false, true, true)
        check("(A) an unknown count is never silently dropped", p4.map { it.provider } == listOf(AK, BU, ALL, PsiphonMethodsPure.METHOD_DIRECT))
        check("(A) step budgets: CDN tiers keep their tier budgets, direct 45 s (UPDATED for v1.35: every CDN tier 12 s)",
            p1[0].budgetMs == 12_000L && p1[1].budgetMs == 12_000L && p1.last().budgetMs == 45_000L)
        check("(A) pinned detection: auto is not pinned; akamai/fastly/bunny/edge are",
            !PsiphonRotationPure.isPinnedProvider("auto") && listOf(AK, FA, BU, ED).all { PsiphonRotationPure.isPinnedProvider(it) })

        // ---------- (B) single-server retry rule + budget ----------
        check("(B) Bunny with 1 dialable server: no same-server retry", PsiphonRotationPure.skipSameProviderRetry(1))
        check("(B) 0 servers: no retry; 2+ servers keep the v1.28 retry; unknown keeps it",
            PsiphonRotationPure.skipSameProviderRetry(0) && !PsiphonRotationPure.skipSameProviderRetry(2) && !PsiphonRotationPure.skipSameProviderRetry(-1))
        check("(B) rotation budget 150 s for a full tap, a short slice untouched",
            PsiphonRotationPure.overallBudget(60_000L) == 150_000L && PsiphonRotationPure.overallBudget(260_000L) == 260_000L &&
                PsiphonRotationPure.overallBudget(20_000L) == 20_000L)
        val dStep = PsiphonRotationPure.Step(PsiphonRotationPure.KIND_DIRECT, "direct", -1, 45_000L)
        val cStep = PsiphonRotationPure.Step(PsiphonRotationPure.KIND_CDN, AK, 5, 25_000L)
        check("(B) step budget: capped by time left; direct needs ≥ 25 s, a CDN step ≥ 8 s",
            PsiphonRotationPure.stepBudgetMs(cStep, 100_000L) == 25_000L && PsiphonRotationPure.stepBudgetMs(cStep, 12_000L) == 12_000L &&
                PsiphonRotationPure.stepBudgetMs(cStep, 7_000L) == 0L && PsiphonRotationPure.stepBudgetMs(dStep, 24_000L) == 0L &&
                PsiphonRotationPure.stepBudgetMs(dStep, 30_000L) == 30_000L)
        // m6rC L79 / L182: the verify failure text.
        check("(B) failure kind from the m6rC status: connected-no-traffic",
            PsiphonRotationPure.failureKind("failed|no user traffic through the tunnel (socks_method) — connected but nothing loads") == PsiphonRotationPure.FAIL_NO_TRAFFIC)
        check("(B) failure kind: single-server fail-fast reason",
            PsiphonRotationPure.failureKind("failed|the only dialable server (single server) kept failing on this CDN path (meek closed / HTTP error) — rotating") == PsiphonRotationPure.FAIL_SINGLE_SERVER)
        val line = PsiphonRotationPure.planLine(BU, 1, PsiphonRotationPure.FAIL_NO_TRAFFIC, p1)
        check("(B) the plan line names the pinned provider, its server count, why, every step and that the pick stays",
            line.contains("Bunny") && line.contains("1 dialable server)") && line.contains("0 bytes") &&
                line.contains("not re-dialling the same server") && line.contains("CDN Akamai (5 servers)") &&
                line.contains("Psiphon direct (OSSH over the WARP leg)") && line.contains("Your pick stays Bunny"))

        // ---------- (C) single-server fail-fast, fed with m6rC lines ----------
        val ff = SingleServerFailFastPure()
        val cand = """Psiphon: CandidateServers: {"count":1,"duration":"153.231µs","initialCount":0,"limitTunnelProtocols":["FRONTED-MEEK-OSSH"]}"""
        val f404 = """Psiphon: Warning: {"message":"psiphon.(*MeekConn).relay.func1#1297: psiphon.(*MeekConn).relay#1425: psiphon.(*MeekConn).relayRoundTrip#1720: unexpected status code: 404 instead of 200"}"""
        val fConn = """Psiphon: Info: {"message":"failed to connect to oqH+meb5: psiphon.(*Controller).establishTunnelWorker#3540: psiphon.ConnectTunnel#160: psiphon.dialTunnel#1295: context deadline exceeded: ssh: handshake failed: obfuscator.(*ObfuscatedSSHConn).Write#357: psiphon.(*MeekConn).Write#1202: meek connection has closed"}"""
        check("(C) CandidateServers count parsed (m6rC 13:56:44.50: 1)", SingleServerFailFastPure.parseCandidateCount(cand) == 1)
        check("(C) the meek 404 and the 'failed to connect to' lines are candidate failures; noise is not",
            SingleServerFailFastPure.isCandidateFailure(f404) && SingleServerFailFastPure.isCandidateFailure(fConn) &&
                !SingleServerFailFastPure.isCandidateFailure("Psiphon: Info: {\"message\":\"negotiated HTTP/2 for oqH+meb5\"}") &&
                !SingleServerFailFastPure.isCandidateFailure("SOCKS proxy accept error: socks5ReadCommand: SOCKS message field command was 0x03, not 0x01"))
        ff.note(cand)
        val seq = listOf(f404, fConn, fConn, fConn, f404)
        val early = seq.map { ff.note(it) }
        check("(C) a meek 404 kills the single-server run on the FIRST 404 (UPDATED for v1.35: m6rC's 404 at 13:56:46 ends the run ~30 s before the user's cancel at 13:57:16 — no 6× retry of an unrouted host)",
            early[0] && early[4] && !early[1] && !early[2] && !early[3] && ff.failures == 5 && ff.lastKillWas404)
        val ff2 = SingleServerFailFastPure()
        ff2.note(cand)
        val early2 = (1..5).map { ff2.note(fConn) }
        check("(C) 5 non-404 failures of the single server: not yet", early2.none { it } && ff2.failures == 5)
        check("(C) the 6th failure fails the attempt fast (m6rC: ~13:57:03 instead of the user's cancel at 13:57:16)",
            ff2.note(fConn) && ff2.failures == SingleServerFailFastPure.THRESHOLD)
        val many = SingleServerFailFastPure()
        many.note(cand.replace("\"count\":1", "\"count\":12"))
        check("(C) a 12-candidate run never trips the single-server rule", (1..20).none { many.note(fConn) })
        val many404 = SingleServerFailFastPure()
        many404.note(cand.replace("\"count\":1", "\"count\":12"))
        check("(C) a 12-candidate run never trips on 404s either (the library moves on to the other candidates)",
            (1..20).none { many404.note(f404) } && many404.failures == 20)
        ff.reset()
        check("(C) reset clears count, failures and the 404 flag", ff.candidateCount == -1 && ff.failures == 0 && !ff.lastKillWas404)

        // ---------- (D) network-key migration ----------
        val store = mapOf("wifi" to "W", "mci" to "M")
        check("(D) a fine Wi-Fi key reads the v1.31 'wifi' data", NetKeyMigratePure.resolve(store, "wifi:as197207") == "W")
        check("(D) an Aptel fine key reads the v1.31 'mci' data", NetKeyMigratePure.resolve(store, "mci:43211:aptel") == "M")
        check("(D) never another class: irancell does not read mci", NetKeyMigratePure.resolve(store, "irancell:43235:irancell") == null)
        check("(D) the fine key's own data wins over the coarse fallback",
            NetKeyMigratePure.resolve(store + ("wifi:as197207" to "F"), "wifi:as197207") == "F")
        check("(D) source reports fine / coarse / none",
            NetKeyMigratePure.source(store, "wifi:as1") == "coarse" && NetKeyMigratePure.source(store + ("wifi:as1" to "x"), "wifi:as1") == "fine" &&
                NetKeyMigratePure.source(store, "fixed:as1") == "none" && NetKeyMigratePure.source(store, "wifi") == "fine")
        check("(D) adapt runs on the coarse copy only", NetKeyMigratePure.resolve(store, "wifi:as9") { "$it!" } == "W!" &&
            NetKeyMigratePure.resolve(store, "wifi") { "$it!" } == "W")
        check("(D) Psiphon stamp: same class matches across ASN resolve (wifi vs wifi:as197207)",
            NetKeyMigratePure.sameNetworkClass("wifi", "wifi:as197207") && NetKeyMigratePure.sameNetworkClass("wifi:as197207", "wifi"))
        check("(D) Psiphon stamp: mci never matches wifi (v1.25 rule); blank never matches",
            !NetKeyMigratePure.sameNetworkClass("mci", "wifi:as197207") && !NetKeyMigratePure.sameNetworkClass("", "wifi") &&
                !NetKeyMigratePure.sameNetworkClass(null, "wifi"))

        // ---------- (E) service-log drain ----------
        check("(E) a cleared service log drains from 0; an uncleared one skips the old attempt's lines",
            ServiceLogDrainPure.startOffset(499, true) == 0 && ServiceLogDrainPure.startOffset(120, false) == 120 &&
                ServiceLogDrainPure.startOffset(-3, false) == 0)

        // ---------- (W) Android wiring anchors ----------
        // v1.34 (UPDATED for v1.34 — pin lock, user order 2026-12-07):
        // the v1.33 pinned rotation is gone. A pinned provider locks
        // onto itself (same-provider retry, then a loud failure naming
        // the provider); rotateAfterPinnedFailure no longer exists and
        // no connect path calls PsiphonRotationPure.plan.
        check("(W) v1.34 pin lock: connectWithRetry never rotates a pinned provider (UPDATED for v1.34)",
            psiphon.contains("val pinned = runMethod == PsiphonMethodsPure.METHOD_CDN && PsiphonRotationPure.isPinnedProvider(provider)") &&
                !psiphon.contains("rotateAfterPinnedFailure") &&
                !psiphon.contains("PsiphonRotationPure.plan(") &&
                psiphon.contains("PsiphonPinLockPure.pinnedFailureLog(provider, kind, (System.currentTimeMillis() - t0) / 1000))") &&
                psiphon.contains("PsiphonPinLockPure.pinnedFailureUserText(provider)"))
        check("(W) the same-provider retry is skipped for a single-server provider",
            psiphon.contains("if (!PsiphonRotationPure.skipSameProviderRetry(pinnedDialable) &&"))
        check("(W) v1.34 pin lock: the pinned failure is loud (specific text kept, else the generic pinned text) and the pick is never rewritten (UPDATED for v1.34)",
            psiphon.contains("if (lastFailureUserText.isBlank()) {") &&
                !psiphon.contains("setCdnProvider") && !psiphon.contains("setPsiphonMethod"))
        check("(W) a cancel still short-circuits the pinned path (UPDATED for v1.34)",
            psiphon.contains("if (pinned) {\n            if (SimpleConnect.cancelled) return false"))
        check("(W) the «خودکار» CDN ladder is not wrapped (auto keeps its own tiers)",
            psiphon.contains("if ((runMethod == PsiphonMethodsPure.METHOD_CDN && provider == PsiphonMethodsPure.CDN_AUTO) ||\n            !ConnectRetryPure.retryAllowed(budgetMs)) {\n            return connectOneMethod(ctx, log, budgetMs, exitOverride, methodOverride)"))
        check("(W) the service-log file is cleared before each start, drain offset from ServiceLogDrainPure (UPDATED for v1.43: + ladder args)",
            psiphon.contains("val f = serviceLogFile(ctx); !f.exists() || f.delete()") &&
                psiphon.contains("var drained = ServiceLogDrainPure.startOffset(svcLinesBefore, svcLogCleared)") &&
                psiphon.indexOf("val svcLogCleared") < psiphon.indexOf("val ok = startService(ctx, configJson, exitForDial, log, runMethod, provider, invocationId, ladder,"))
        check("(W) service: single-server fail-fast wired next to the network fail-fast, reset per run",
            svc.contains("private val singleServerFailFast = SingleServerFailFastPure()") &&
                svc.contains("if (waitingForMethod && singleServerFailFast.note(message)) {") &&
                svc.contains("singleServerFailFast.reset()") && svc.contains("singleServerFailed = false"))
        check("(W) service: the single-server failure reason is what failureKind reads",
            svc.contains("the only dialable server (single server) kept failing on this CDN path"))
        check("(W) Psiphon pair stamp compared by network class",
            scanner.contains("NetKeyMigratePure.sameNetworkClass(stored, NetworkProfile.currentKey(ctx))") &&
                !scanner.contains("else stored == NetworkProfile.currentKey(ctx)"))
        check("(W) NetworkProfile reads fall back to the coarse class; the first write migrates it (logged)",
            netProf.contains("NetKeyMigratePure.resolve(store, key) { it.copy(lastSweepAt = 0L) }") &&
                netProf.contains("dataFor(loadStore(ctx), key)?.warpClean ?: emptyList()") &&
                netProf.contains("val cur = dataFor(store, key) ?: NetData()") &&
                netProf.contains("migrated to the fine key"))
        check("(W) WarpSpeedMemory ranks / records / reads with the coarse fallback",
            speed.contains("FreeportPure.rankedGateways(viewFor(loadStore(ctx), key), key") &&
                speed.contains("FreeportPure.recordSpeed(viewFor(loadStore(ctx), key), key") &&
                speed.contains("NetKeyMigratePure.resolve(loadStore(ctx), key)?.get(ip.trim())"))

        // ---------- (N) notification buttons + removal (user 14:08 / 14:10) ----------
        val manifestN = manifest
        val notif = read(S + "VpnNotification.kt")
        val actSvc = read(S + "VpnActionService.kt")
        val recv = read(S + "VpnActionReceiver.kt")
        val vcs = read(S + "VpnClientService.kt")
        check("(N) CHANGE_NETWORK_STATE declared (the connectedDevice FGS prerequisite on Android 14+)",
            manifestN.contains("<uses-permission android:name=\"android.permission.CHANGE_NETWORK_STATE\" />"))
        check("(N) :psiphon service: connectedDevice|specialUse + subtype property",
            manifestN.contains("android:foregroundServiceType=\"connectedDevice|specialUse\"") &&
                manifestN.contains("android:value=\"vpn_tunnel_psiphon\""))
        check("(N) FGS type order: API 34+ connectedDevice then specialUse; 29–33 connectedDevice then manifest; <29 manifest",
            FgsTypePure.psiphonTypeOrder(35) == listOf("connectedDevice", "specialUse") &&
                FgsTypePure.psiphonTypeOrder(30) == listOf("connectedDevice", "manifest") && FgsTypePure.psiphonTypeOrder(26) == listOf("manifest"))
        check("(N) :psiphon startForeground passes the type explicitly and logs success / refusal",
            svc.contains("FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)") && svc.contains("log(\"Psiphon notification: foreground service started (type \$type)\")") &&
                svc.contains("startForeground type \$type refused"))
        check("(N) the Psiphon notification buttons target PsiphonVpnService itself (running, foreground)",
            svc.contains("notifActionPending(NotifActionPure.PSIPHON_NOTIF_DISCONNECT, 11)") &&
                svc.contains("notifActionPending(NotifActionPure.PSIPHON_NOTIF_RECONNECT, 13)") &&
                svc.contains("android.app.PendingIntent.getService(this, requestCode, i,") &&
                !svc.contains("VpnActionService.pendingIntent(this, VpnActionService.ACTION_DISCONNECT, 11)"))
        check("(N) the notif actions are handled FIRST in onStartCommand (before STOP / start logic)",
            svc.indexOf("handleNotifAction(intent.action ?: \"\")") in 1 until svc.indexOf("if (intent?.action == \"STOP\") {"))
        check("(N) :psiphon logs the tap, forwards to VpnActionService, stops itself if the forward fails or the main process is late",
            svc.contains("Notification action received in :psiphon:") && svc.contains("forwarded to the main process (VpnActionService") &&
                svc.contains("localNotifDisconnect(label, if (!forwarded) \"the forward failed\" else \"no live session\")") &&
                svc.contains("Thread.sleep(NotifActionPure.DISCONNECT_WATCHDOG_MS)"))
        check("(N) forward mapping + labels", NotifActionPure.forwardAction(NotifActionPure.PSIPHON_NOTIF_DISCONNECT) == NotifActionPure.ACT_DISCONNECT &&
            NotifActionPure.forwardAction(NotifActionPure.PSIPHON_NOTIF_RECONNECT) == NotifActionPure.ACT_RECONNECT &&
            NotifActionPure.label(NotifActionPure.ACT_DISCONNECT).contains("قطع") && NotifActionPure.label(NotifActionPure.ACT_RECONNECT).contains("اتصال مجدد"))
        check("(N) watchdog: local stop only when the session is not stopped yet",
            NotifActionPure.localStopNeeded(true, false) && !NotifActionPure.localStopNeeded(true, true))
        check("(N) VpnActionService ids unchanged (WARP notification PendingIntents keep working)",
            NotifActionPure.ACT_DISCONNECT == "com.renamer.ACT_DISCONNECT" && NotifActionPure.ACT_RECONNECT == "com.renamer.ACT_RECONNECT" &&
                actSvc.contains("const val ACTION_DISCONNECT = NotifActionPure.ACT_DISCONNECT"))
        check("(N) a stuck action never makes the buttons dead: drop only while fresh (< 120 s)",
            NotifActionPure.dropTap(true, 1_000L, 60_000L) && !NotifActionPure.dropTap(true, 1_000L, 200_000L) && !NotifActionPure.dropTap(false, 0L, 5L))
        check("(N) VpnActionService logs receipt, start refusal, dropped / stale taps and each result",
            actSvc.contains("Notification action received in the main process:") && actSvc.contains("startForeground refused (") &&
                actSvc.contains("dropped — the previous action is still running") && actSvc.contains("(stale) — this tap runs anyway") &&
                actSvc.contains("\"Notification: \${NotifActionPure.label(action)} → \$result"))
        check("(N) the v1.32 reconnect refusal is logged, not silent",
            recv.contains("Notification: reconnect NOT started — a previous connect worker still holds the claim"))
        check("(N) post gate: suppressed / stopped / unverified never post",
            NotifPostGatePure.mayPost(false, false, true) && !NotifPostGatePure.mayPost(true, false, true) &&
                !NotifPostGatePure.mayPost(false, true, true) && !NotifPostGatePure.mayPost(false, false, false) &&
                !NotifPostGatePure.mayPost(true) && NotifPostGatePure.mayPost(false))
        check("(N) ids cleared after a stop: WARP 3001, Psiphon 3002, action 3201",
            NotifPostGatePure.idsToClearAfterStop() == listOf(3001, 3002, 3201) && notif.contains("const val PSIPHON_NOTIF_ID = 3002") &&
                svc.contains("private const val NOTIF_ID = 3002"))
        check("(N) :psiphon: every notify goes through postNotif under notifLock; teardown suppresses first",
            svc.contains("if (NotifPostGatePure.mayPost(notifSuppressed, stopped, trafficVerified)) nm.notify(NOTIF_ID, n)") &&
                !svc.contains("if (!stopped && trafficVerified) nm.notify(NOTIF_ID") &&
                svc.indexOf("// v1.33: from this instant no stats tick may post the notification.") < svc.indexOf("teardownFd = tunFd"))
        check("(N) :psiphon teardown removes the notification (stopForeground REMOVE + cancel, logged); onDestroy cancels too",
            svc.contains("removeNotif(\"teardown, the connection is stopped\")") && svc.contains("stopForeground(Service.STOP_FOREGROUND_REMOVE)") &&
                svc.contains("Psiphon notification removed (") && svc.contains("// v1.33: the service is gone — nothing of it may stay in the shade."))
        check("(N) a new run re-opens the :psiphon gate", svc.contains("synchronized(notifLock) { notifSuppressed = false }"))
        check("(N) main: VpnNotification posts under postLock and showDisconnected closes the gate",
            notif.contains("synchronized(postLock) { if (NotifPostGatePure.mayPost(postSuppressed)) nm.notify(NOTIF_ID, n) }") &&
                notif.contains("postSuppressed = true\n                nm.cancel(NOTIF_ID)"))
        check("(N) main: a WARP session start re-opens the gate; stopNotif uses STOP_FOREGROUND_REMOVE",
            vcs.contains("VpnNotification.allowPosting()") && vcs.contains("stopForeground(STOP_FOREGROUND_REMOVE)"))
        check("(N) an in-app disconnect that fully stopped removes every connection notification (logged)",
            simple.contains("if (fullyStopped) {\n            try { VpnNotification.removeAllAfterStop(ctx, \"disconnect complete\") }") &&
                notif.contains("Connection notification removed (ids "))
        check("(N) the service-log drain imports lines written after the last drain once, then clears",
            ServiceLogDrainPure.undrainedTail(listOf("a", "b", "c", "d"), 2) == listOf("c", "d") &&
                ServiceLogDrainPure.undrainedTail(listOf("a"), 3).isEmpty() &&
                psiphon.contains("for (line in ServiceLogDrainPure.undrainedTail(old, serviceLogDrainedUpTo)) log(line)") &&
                psiphon.contains("serviceLogDrainedUpTo = next"))

        // ---------- (R) v1.32 WARP behaviour kept ----------
        check("(R) the WARP dial pair store stays strict per fine key (no coarse fallback for pairs)",
            dial.contains("WarpDialStorePure.lookup(load(ctx), key, System.currentTimeMillis())") && !dial.contains("NetKeyMigratePure"))
        check("(R) WARP connect still dials the remembered pair first and re-scans once",
            simple.contains("var dialPrep = try { WarpDial.prepareForConnect(ctx, rec) { cancelled } } catch (_: Throwable) { null }") &&
                simple.contains("WarpDial.forget(ctx, key, \"the remembered pair failed\")"))
        check("(R) the chain leg keeps its v1.32 per-network dial (UPDATED for v1.43: bounded by the ladder's WARP deadline)",
            psiphon.contains("val legDial = try {\n            if (rec != null) WarpDial.prepareForConnect(ctx, rec) {"))
        check("(R) the v1.31 tap gate is unchanged", WarpTriggerGatePure.tapMayBuildWarp("psiphon", PsiphonMethodsPure.METHOD_DIRECT) &&
            !WarpTriggerGatePure.tapMayBuildWarp("psiphon", PsiphonMethodsPure.METHOD_CDN))
        check("(R) the fine key itself is unchanged", NetKeyPure.fineKey("wifi", "unknown", "", "", "", "", 197207) == "wifi:as197207")

        // ---------- (v) version ----------
        check("(v) manifest 1.47 / 48 (UPDATED for v1.47)", manifest.contains("android:versionCode=\"51\"") && manifest.contains("android:versionName=\"1.50\""))
        check("(v) About fallback 1.47 (UPDATED for v1.47)", home.contains("?: \"1.50\"") && home.contains("} catch (_: Exception) { \"1.50\" }"))
        check("(v) build.sh 1.40 header + paths, release-only signing (UPDATED for v1.40)",
            buildSh.contains("v1.50, code 51") && buildSh.contains("VER=1.50") && buildSh.contains("/workspace/work/freenet-150/out") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("SKIP_DEBUG:-1") &&
                buildSh.contains("b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7"))

        println("== TestV133Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
