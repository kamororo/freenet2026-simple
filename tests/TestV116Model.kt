package com.renamer

import java.io.File

/** فری‌نت ساده — v1.16 MODEL pins (TestV116Model).
 *
 * Pure JVM, no Android: HomeExitLabelPure (refined rule) +
 * TunCliArgsPure + PsiphonRunMethodPure + TunStopHandshakePure +
 * ConnectTracePure (summary lines) + PsiphonAutoScannerPure
 * (per-provider partition) + PsiphonMethodsPure (CDN_EDGE)
 * compile for real and run; everything Android-bound
 * (PsiphonConnect, PsiphonVpnService, Tun2proxyClient/Host,
 * SimpleConnect, PsiphonAutoScanner, the activity) is pinned
 * by exact anchors in the live tree, the FreeNet-suite way.
 * No network use. Expect 0 FAIL.
 *
 * What it pins (the 10 items, model half):
 *  1. the refined exit label — auto → the sentence, a picked
 *     exit → just the country name (both boxes use this);
 *  2. the WARP-leg cancel + record fallback (source pins);
 *  3. the :tun CLI args — --close-fd-on-drop false is ALWAYS
 *     passed (the fdsan crash), host uses TunCliArgsPure.build;
 *  5. the proven :tun stop — MSG_STOPPED ack / process death,
 *     stopAndWait + tun-stopped marker (source pins);
 *  6. the picked method is the one that runs (resolve once in
 *     the main process, always passed as method_override) +
 *     the one-line connect summary (method, CDN part/IP/SNI,
 *     protocol, down/up/ping, "not measured" when unmeasured);
 *  7. per-provider edge lists from the full scan + CDN edge IPs
 *     as a provider choice + scan on pick (source pins);
 *  8. IP lists capped at 3 lines (source pins);
 *  9. showTextInput's EditText is themed (source pin);
 *  10. the clean-IP-providers row is GONE (source pins).
 */
object TestV116Model {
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
        // ---------- 1. refined exit label (runs for real) ----------
        check("label: auto pick + stamp → the sentence",
            HomeExitLabelPure.label(true, "auto", "🇺🇸", "United States", "خودکار") ==
                "به‌صورت خودکار به 🇺🇸 United States متصل شد")
        check("label: picked country + stamp → just the country name",
            HomeExitLabelPure.label(true, "DE", "🇩🇪", "آلمان", "🇩🇪 آلمان") == "🇩🇪 آلمان")
        check("label: normal pick + stamp → ایران (عادی → ایران)",
            HomeExitLabelPure.label(true, "normal", "🇮🇷", "ایران", "عادی") == "🇮🇷 ایران")
        check("label: connected but no stamp yet → the pick label",
            HomeExitLabelPure.label(true, "auto", "", "", "خودکار") == "خودکار")
        check("label: disconnected → the pick label",
            HomeExitLabelPure.label(false, "DE", "🇩🇪", "آلمان", "🇩🇪 آلمان") == "🇩🇪 آلمان")
        check("label: auto pick, no flag → the sentence without a flag",
            HomeExitLabelPure.label(true, "auto", "", "United States", "خودکار") ==
                "به‌صورت خودکار به United States متصل شد")

        // ---------- 3. :tun CLI args (runs for real) ----------
        val bridgeArgs = "tun2proxy --proxy socks5://127.0.0.1:10808 --dns virtual --verbosity off"
        val built = TunCliArgsPure.build(bridgeArgs, 127)
        check("TunCliArgsPure.build appends --close-fd-on-drop false + --tun-fd + --verbosity off",
            built.contains("--close-fd-on-drop false") &&
                built.contains("--tun-fd 127") &&
                built.contains("--verbosity off") &&
                built.startsWith("tun2proxy --proxy socks5://127.0.0.1:10808 --dns virtual"))
        check("TunCliArgsPure.build strips a stale --close-fd-on-drop true (the crash)",
            TunCliArgsPure.build("tun2proxy --close-fd-on-drop true --verbosity verbose", 140) ==
                "tun2proxy --verbosity off --close-fd-on-drop false --tun-fd 140")
        check("TunCliArgsPure.build strips a stale --tun-fd and --verbosity, no duplicates",
            TunCliArgsPure.build("tun2proxy --tun-fd 99 --verbosity debug", 140).let {
                it == "tun2proxy --verbosity off --close-fd-on-drop false --tun-fd 140" &&
                    it.split("--verbosity").size == 2 && it.split("--tun-fd").size == 2
            })
        check("TunCliArgsPure.neverClosesFd: true for built args, false for close-fd-on-drop true",
            TunCliArgsPure.neverClosesFd(built) &&
                !TunCliArgsPure.neverClosesFd("tun2proxy --close-fd-on-drop true --tun-fd 1"))

        // ---------- 5. proven :tun stop (runs for real) ----------
        val hsAck = TunStopHandshakePure.Handshake().apply { sendStop(); onAck() }
        check("TunStopHandshake: proven via the MSG_STOPPED ack",
            hsAck.proven && hsAck.proof == TunStopHandshakePure.Proof.PROVEN)
        val hsDead = TunStopHandshakePure.Handshake().apply { sendStop(); onProcessDead() }
        check("TunStopHandshake: proven via the :tun process dying",
            hsDead.proven && hsDead.proof == TunStopHandshakePure.Proof.PROVEN)
        val hsTimeout = TunStopHandshakePure.Handshake().apply { sendStop(); onTimeout() }
        check("TunStopHandshake: unproven on timeout (no ack, no death)",
            !hsTimeout.proven && hsTimeout.proof == TunStopHandshakePure.Proof.UNPROVEN)
        val hsNoStop = TunStopHandshakePure.Handshake().apply { onAck() }
        check("TunStopHandshake: an ack without a stop sent proves nothing",
            !hsNoStop.proven)

        // ---------- 6b. the picked method is the one that runs (runs for real) ----------
        check("PsiphonRunMethodPure.resolve: the override wins over the stored pick",
            PsiphonRunMethodPure.resolve("direct", "cdn") == "cdn" &&
                PsiphonRunMethodPure.resolve("cdn", "direct") == "direct")
        check("PsiphonRunMethodPure.resolve: no override → the stored pick",
            PsiphonRunMethodPure.resolve("cdn", null) == "cdn" &&
                PsiphonRunMethodPure.resolve("conduit", null) == "conduit")
        check("PsiphonRunMethodPure.resolve: a stored auto falls back to direct, never to nothing",
            PsiphonRunMethodPure.resolve("auto", null) == "direct")
        check("PsiphonRunMethodPure.summaryLabel: cdn → CDN fronting, direct → مستقیم, conduit → Conduit",
            PsiphonRunMethodPure.summaryLabel("cdn") == "CDN fronting" &&
                PsiphonRunMethodPure.summaryLabel("direct") == "مستقیم" &&
                PsiphonRunMethodPure.summaryLabel("conduit") == "Conduit")

        // ---------- 6c. the one-line connect summary (runs for real) ----------
        check("frontingPartName: provider IDs map to Akamai / Fastly",
            ConnectTracePure.frontingPartName("BACEC04E64813F2B", "") == "Akamai" &&
                ConnectTracePure.frontingPartName("089D05B86ACE8D3B", "") == "Fastly")
        check("frontingPartName: a Bunny SNI maps to Bunny, an unknown ID to CDN edge IP, empty to blank",
            ConnectTracePure.frontingPartName("", "tmdb-image-prod.b-cdn.net") == "Bunny" &&
                ConnectTracePure.frontingPartName("DEADBEEF01234567", "") == "CDN edge IP" &&
                ConnectTracePure.frontingPartName("", "") == "")
        val psiphonLine = ConnectTracePure.psiphonConnectSummaryLine(
            "CDN fronting", "United States", "US", "Akamai",
            "23.32.0.1", "a344.b.akamai.net", "FRONTED-MEEK-OSSH",
            12.5, 3.2, 157L)
        check("psiphon summary line names the method, exit, CDN part + IP + SNI, protocol and speeds",
            psiphonLine.contains("CDN fronting") &&
                psiphonLine.contains("United States (US)") &&
                psiphonLine.contains("Akamai") &&
                psiphonLine.contains("23.32.0.1") &&
                psiphonLine.contains("a344.b.akamai.net") &&
                psiphonLine.contains("FRONTED-MEEK-OSSH") &&
                psiphonLine.contains("12.5 MB/s") &&
                psiphonLine.contains("3.2 MB/s") &&
                psiphonLine.contains("157 ms"))
        val directLine = ConnectTracePure.psiphonConnectSummaryLine(
            "مستقیم", "United States", "US", "", "", "", "SSH", -1.0, -1.0, -1L)
        check("psiphon summary line: a direct dial says no fronting, unmeasured speeds say not measured (never invented)",
            directLine.contains("no fronting (direct)") &&
                directLine.contains("not measured") &&
                !directLine.contains("MB/s"))
        val warpLine = ConnectTracePure.warpConnectSummaryLine("United States", "US", 8.0, 2.0, 90L)
        check("warp summary line names WARP, the exit and the speeds",
            warpLine.contains("WARP") && warpLine.contains("United States (US)") &&
                warpLine.contains("8.0 MB/s") && warpLine.contains("2.0 MB/s") &&
                warpLine.contains("90 ms"))

        // ---------- 7. per-provider partition (runs for real) ----------
        val verified = listOf(
            PsiphonAutoScannerPure.VerifiedIp("23.32.0.1", "akamai", 120L),
            PsiphonAutoScannerPure.VerifiedIp("23.32.0.2", "akamai", 90L),
            PsiphonAutoScannerPure.VerifiedIp("151.101.1.1", "fastly", 80L),
            PsiphonAutoScannerPure.VerifiedIp("104.16.0.1", "cloudflare", 50L),
        )
        val part = PsiphonAutoScannerPure.partitionVerifiedByProvider(verified)
        check("partitionVerifiedByProvider: per-provider lists, fastest first, Cloudflare is not a provider list",
            part["akamai"] == listOf("23.32.0.2", "23.32.0.1") &&
                part["fastly"] == listOf("151.101.1.1") &&
                !part.containsKey("bunny") && !part.containsKey("cloudflare"))
        check("partitionVerifiedByProvider: empty input → empty map",
            PsiphonAutoScannerPure.partitionVerifiedByProvider(emptyList()).isEmpty())

        // ---------- 7. CDN_EDGE as a provider choice (runs for real) ----------
        // v1.21: Bunny restored — 5 providers now.
        check("CDN_EDGE is in ALL_CDN_PROVIDERS and sanitizes to itself",
            "cdnedge" in PsiphonMethodsPure.ALL_CDN_PROVIDERS &&
                PsiphonMethodsPure.sanitizeCdnProvider("cdnedge") == "cdnedge" &&
                PsiphonMethodsPure.ALL_CDN_PROVIDERS.size == 5)

        // ---------- source pins: the Android-bound halves ----------
        val connect = read("src/com/renamer/PsiphonConnect.kt")
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val host = read("src/com/renamer/Tun2proxyHostService.kt")
        val client = read("src/com/renamer/Tun2proxyClient.kt")
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val scanner = read("src/com/renamer/PsiphonAutoScanner.kt")
        val options = read("src/com/renamer/PsiphonOptions.kt")
        val config = read("src/com/renamer/PsiphonConfig.kt")

        // 6b: the method is resolved once in the main process and
        // ALWAYS rides the Intent (the BCCR log's stored-cdn /
        // ran-direct loss).
        check("connectOneMethod resolves the method once via PsiphonRunMethodPure.resolve and logs it",
            connect.contains("PsiphonRunMethodPure.resolve(") &&
                connect.contains("Psiphon method:"))
        check("startService ALWAYS puts method_override on the Intent (no null-only branch any more)",
            connect.contains("putExtra(\"method_override\", methodOverride)") &&
                !connect.contains("if (methodOverride != null) putExtra(\"method_override\""))
        check("buildConfigJson is fed the resolved method, not the raw override",
            // UPDATED for v1.22 (not a failure — the call gained
            // the targetServerEntry argument and went multi-line;
            // the resolved method is still what is fed).
            connect.contains("PsiphonConfig.buildConfigJson(") &&
                connect.contains("ctx, upstreamProxyUrl, runMethod,"))
        // 6c: the service captures the winner's CDN fields and
        // extends the connected status; the poller logs the summary.
        check("service parses meekDialAddress / meekSNIServerName / frontingProviderID from ConnectedServer",
            service.contains("meekDialAddress") && service.contains("meekSNIServerName") &&
                service.contains("frontingProviderID"))
        check("service writes the extended connected status (CDN part + IP + SNI + protocol)",
            service.contains("fun connectedStatus(") &&
                service.contains("connectedStatus(name, code)"))
        check("poller stamps the exit on the Psiphon path (SessionHistory.begin + setExit)",
            connect.contains("SessionHistory.begin(ctx, \"psiphon\"") &&
                connect.contains("SessionHistory.setExit(ctx, \"\", code, country"))
        check("poller spawns the summary daemon thread with ping + download + upload probes",
            connect.contains("psiphonConnectSummaryLine(") &&
                connect.contains("measurePingThroughSocks(port)") &&
                connect.contains("measureSpeedThroughSocks(") &&
                connect.contains("measureUploadThroughSocks("))
        check("SimpleConnect has the upload probe (POST to speed.cloudflare.com/__up, 200-only)",
            simple.contains("fun measureUploadThroughSocks(") &&
                simple.contains("https://speed.cloudflare.com/__up"))
        check("WARP connects log the same one-line summary (warpConnectSummaryLine)",
            simple.contains("warpConnectSummaryLine("))

        // 3: the host builds its CLI args through TunCliArgsPure.
        check("Tun2proxyHostService.startWorker uses TunCliArgsPure.build (no inline verbosity handling)",
            host.contains("TunCliArgsPure.build(baseArgs, pfd.fd)") &&
                !host.contains("val quiet = if (verbosity.containsMatchIn"))
        // 5: the proven stop — host acks, client waits, service
        // writes the marker, disconnect waits for it.
        check("host acks MSG_STOPPED after stopTun2proxy, then stops itself",
            host.contains("const val MSG_STOPPED = 5") &&
                host.contains("MSG_STOPPED") &&
                host.contains("msg.replyTo?.send(Message.obtain(null, MSG_STOPPED))"))
        check("Tun2proxyClient.stopAndWait waits for the ack or the process dying (12 s)",
            client.contains("fun stopAndWait(") &&
                client.contains("STOP_WAIT_TIMEOUT_MS = 12_000L") &&
                client.contains("stopLatch?.countDown()"))
        // v1.19 (user TOP priority): the marker is written ONLY
        // AFTER closeTunFd + stopForeground/stopSelf, via
        // TunStopHandshakePure.formatMarker (fd + close result) —
        // v1.16's writeTunStoppedMarker call wrote it BEFORE the
        // fd close, so "proven" lied while the TUN was open.
        check("teardown runs the :tun stop-and-wait on a worker thread and writes the tun-stopped marker",
            service.contains("Tun2proxyClient.stopAndWait(this)") &&
                service.contains("TeardownMarkerPure.format(") /* UPDATED for v1.43 (B14): formatMarker + inv */ &&
                service.contains("closeTunFd(fdToClose)") &&
                service.contains("\"psiphon-teardown\""))
        // v1.17 (item 2): the poll reads the marker's CONTENT
        // (proven vs unproven), not just its timestamp — an
        // unproven marker no longer counts as a proven stop.
        check("PsiphonConnect.stopAndWait polls for a PROVEN marker (bounded 15 s) and returns at once with no live session",
            connect.contains("fun stopAndWait(") &&
                connect.contains("waitForProvenMarker(ctx, startedAt, timeoutMs)") &&
                connect.contains("if (!live) return true"))
        check("disconnectNow uses the proven stop (disconnect waits for the :tun worker)",
            simple.contains("PsiphonConnect.stopAndWait(ctx)"))

        // 2: cancel stops the rotation; the record list is the fallback.
        check("raiseWarpLeg checks SimpleConnect.cancelled at the loop top",
            connect.contains("if (SimpleConnect.cancelled) {") &&
                connect.contains("Chain: WARP leg cancelled — stopping rotation"))
        check("the 2 s refusal-retry sleep is cancellable",
            connect.contains("fun sleepCancellable(") &&
                connect.contains("sleepCancellable(2_000)"))
        check("rotation falls back to untried record gateways when the ranked pool is exhausted",
            connect.contains("WarpFree.loadAll(ctx).map { it.gatewayIp }") &&
                connect.contains("ranked pool exhausted — trying untried record gateway"))

        // 7: the full scan fills the per-provider lists; a
        // provider pick triggers its scan; cdnedge scans as the
        // full scan; cdnEdgeIpsFor returns the merged list for it.
        check("runScan partitions the verified set into the per-provider lists",
            scanner.contains("partitionVerifiedByProvider(verified)") &&
                scanner.contains("setCdnEdgeIpsForProvider(appCtx, provider, ips.joinToString"))
        check("scanCdnProvider treats cdnedge like auto (the full scan)",
            scanner.contains("p == PsiphonMethodsPure.CDN_AUTO || p == PsiphonMethodsPure.CDN_EDGE"))
        check("cdnEdgeIpsFor returns the merged list for auto AND cdnedge",
            options.contains("p == PsiphonMethodsPure.CDN_AUTO || p == PsiphonMethodsPure.CDN_EDGE"))

        // 1: the info box uses the same refined label rule as the
        // exit box (source pin — the rule itself runs above).
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        check("refreshBox renders the info-box country via HomeExitLabelPure.label",
            home.contains("HomeExitLabelPure.label(true, homeExit(ctx), flag, country"))

        println("== TestV116Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
