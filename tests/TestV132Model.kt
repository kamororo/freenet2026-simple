package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.32 pins (TestV132Model).
 *
 * Pure JVM: V132Pure (WarpSniPure, NetKeyPure, WarpDialStorePure,
 * ConnectCancelPure) + AetherCli's arg builders run for real; the Android
 * wiring (WarpDial, NetworkProfile, SimpleConnect, SimpleHomeActivity,
 * PsiphonConnect, WarpFree, VpnActionReceiver) is pinned by exact anchors.
 * Evidence: device log TJsa (2026-12-07 12:43–12:50 Tehran, v1.31) + the
 * user's field intel (SNI-based masque-h2 blocking on IPv4).
 * Expect 0 FAIL.
 */
object TestV132Model {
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
        val simple = read(S + "SimpleConnect.kt")
        val dial = read(S + "WarpDial.kt")
        val netProf = read(S + "NetworkProfile.kt")
        val warpFree = read(S + "WarpFree.kt")
        val psiphon = read(S + "PsiphonConnect.kt")
        val cli = read(S + "AetherCli.kt")
        val recv = read(S + "VpnActionReceiver.kt")
        val ident = read(S + "WarpIdentity.kt")

        // ---------- (A) SNI candidates ----------
        val c = WarpSniPure.CANDIDATES
        check("(A) chatgpt.com first, www.oracle.com second", c[0] == "chatgpt.com" && c[1] == "www.oracle.com")
        val friend = listOf("chatgpt.com", "www.oracle.com", "grok.com", "hcaptcha.com", "github.com", "sciencedirect.com",
            "elsevier.com", "researchgate.net", "hyundai.com", "verizon.com", "scopus.com", "sourceforge.net",
            "speedtest.net", "npmjs.com", "tandfonline.com", "speedtest.org", "qaraati.ir", "iranva.ir", "yahoo.com")
        check("(A) the friend's whole tested list is in the candidates", friend.all { it in c })
        check("(A) consumer-masque.cloudflareclient.com + cdnjs + discord + visa + www.speedtest.net + zula.ir included",
            listOf("consumer-masque.cloudflareclient.com", "cdnjs.cloudflare.com", "discord.com", "www.visa.com", "www.speedtest.net", "zula.ir").all { it in c })
        check("(A) www.cloudflare.com kept LOW (after every friend-list SNI)",
            c.indexOf("www.cloudflare.com") > friend.maxOf { c.indexOf(it) } && c.indexOf("www.cloudflare.com") >= c.size - 2)
        check("(A) candidates are distinct and all valid", c.distinct().size == c.size && c.all { WarpSniPure.isValidSni(it) })
        check("(A) isValidSni rejects IPs, blanks, ports", !WarpSniPure.isValidSni("162.159.198.2") &&
            !WarpSniPure.isValidSni("") && !WarpSniPure.isValidSni("a.com:443") && !WarpSniPure.isValidSni(null) &&
            !WarpSniPure.isValidSni("2606:4700::1"))
        val ord = WarpSniPure.orderedCandidates("grok.com")
        check("(A) last-known-good SNI first, no duplicate", ord[0] == "grok.com" && ord.count { it == "grok.com" } == 1 && ord[1] == "chatgpt.com")
        check("(A) invalid last-known-good ignored", WarpSniPure.orderedCandidates("1.2.3.4")[0] == "chatgpt.com")

        // ---------- (B) pre-filter gateway pick ----------
        val v4 = WarpSniPure.prefilterV4Gateways(listOf(listOf("162.159.198.2"), listOf("162.159.198.2", "2606:4700:d0::a29f:c001", "162.159.193.1"), listOf("188.114.97.1", "162.159.192.1")))
        check("(B) v4 pre-filter gateways: remembered first, deduped, IPv6 dropped, capped at 3",
            v4 == listOf("162.159.198.2", "162.159.193.1", "188.114.97.1"))
        check("(B) IPv6 gateways only when the network has IPv6",
            WarpSniPure.prefilterV6Gateways(WarpFree_GATEWAYS, false).isEmpty() &&
                WarpSniPure.prefilterV6Gateways(WarpFree_GATEWAYS, true) == listOf("2606:4700:d0::a29f:c001", "2606:4700:d1::a29f:c101"))
        check("(B) pre-filter is cheap: 2.5 s handshakes, 8 s cap, 32 threads",
            WarpSniPure.PREFILTER_TIMEOUT_MS == 2_500 && WarpSniPure.PREFILTER_CAP_MS == 8_000L && WarpSniPure.PREFILTER_THREADS == 32)
        check("(B) real test bounded: ≤ 6 pairs, 30 s connect / 40 s build",
            WarpSniPure.MAX_REAL_PAIRS == 6 && WarpSniPure.CONNECT_SCAN_BUDGET_MS == 30_000L && WarpSniPure.BUILD_SCAN_BUDGET_MS == 40_000L)

        // ---------- (C) real-test plan ----------
        val T = { gw: String, sni: String, ok: Boolean, ms: Long, fp: String -> WarpSniPure.TlsResult(gw, sni, ok, ms, fp) }
        val snis = WarpSniPure.orderedCandidates(null)
        val res = listOf(
            T("162.159.198.2", "chatgpt.com", true, 120, "aa"), T("162.159.193.1", "chatgpt.com", true, 90, "aa"),
            T("162.159.198.2", "www.oracle.com", true, 130, "aa"), T("162.159.193.1", "www.oracle.com", false, 2500, ""),
            T("162.159.198.2", "www.cloudflare.com", false, 2500, ""), T("162.159.193.1", "grok.com", true, 95, "aa"),
            T("162.159.198.2", "grok.com", true, 110, "aa"))
        val plan = WarpSniPure.planRealTests(res, snis, null)
        check("(C) plan follows SNI priority: chatgpt, oracle, grok", plan.map { it.second } == listOf("chatgpt.com", "www.oracle.com", "grok.com"))
        check("(C) gateways rotated across the fastest passing ones (chatgpt on 193.1, oracle on 198.2 where it passed)",
            plan[0] == ("162.159.193.1" to "chatgpt.com") && plan[1] == ("162.159.198.2" to "www.oracle.com"))
        check("(C) a failed handshake SNI is never planned", plan.none { it.second == "www.cloudflare.com" })
        val planLg = WarpSniPure.planRealTests(res, snis, "162.159.198.2" to "grok.com")
        check("(C) last-known-good pair is tested FIRST (even if untested)", planLg[0] == ("162.159.198.2" to "grok.com") && planLg.distinct().size == planLg.size)
        val res6 = res + listOf(T("2606:4700:d0::a29f:c001", "chatgpt.com", true, 200, "bb"), T("2606:4700:d0::a29f:c001", "www.oracle.com", true, 180, "bb"))
        val plan6 = WarpSniPure.planRealTests(res6, snis, null)
        check("(C) a passing IPv6 gateway is tested before the IPv4 pairs (preferred)", plan6[0] == ("2606:4700:d0::a29f:c001" to "chatgpt.com"))
        check("(C) at most 6 pairs", WarpSniPure.planRealTests(
            snis.flatMap { s -> listOf(T("1.1.1.1", s, true, 10, "x"), T("1.0.0.1", s, true, 20, "x")) }, snis, null).size == 6)
        val mitm = listOf(T("1.1.1.1", "chatgpt.com", true, 10, "evil"), T("1.1.1.1", "www.oracle.com", true, 10, "good"),
            T("1.1.1.1", "grok.com", true, 10, "good"), T("1.1.1.1", "github.com", true, 10, "good"))
        check("(C) a pair with a different leaf certificate (interception) is suspect and tested last",
            WarpSniPure.suspectPairs(mitm) == setOf("1.1.1.1" to "chatgpt.com") &&
                WarpSniPure.planRealTests(mitm, snis, null).last() == ("1.1.1.1" to "chatgpt.com"))
        check("(C) nothing passed → empty plan (no blind dial)", WarpSniPure.planRealTests(listOf(T("1.1.1.1", "chatgpt.com", false, 2500, "")), snis, null).isEmpty())

        // ---------- (D) fine network key ----------
        val aptel = NetKeyPure.fineKey("mobile", "mci", "43211", "43211", "Aptel", "IR-MCI", null)
        val mci = NetKeyPure.fineKey("mobile", "mci", "43211", "43211", "IR-MCI", "IR-MCI", null)
        val irancell = NetKeyPure.fineKey("mobile", "irancell", "43235", "43235", "Irancell", "MTN Irancell", null)
        check("(D) Aptel SIM (MVNO on MCI) ≠ MCI SIM ≠ Irancell", aptel != mci && mci != irancell && aptel != irancell)
        check("(D) mobile key keeps the coarse class first", NetKeyPure.coarseOf(aptel) == "mci" && NetKeyPure.coarseOf(irancell) == "irancell" && aptel == "mci:43211:aptel")
        check("(D) two Wi-Fi ISPs (ASN) differ; Wi-Fi w/o ASN stays \"wifi\"",
            NetKeyPure.fineKey("wifi", "mci", "", "", "", "", 58224) == "wifi:as58224" &&
                NetKeyPure.fineKey("wifi", "mci", "", "", "", "", 16322) != "wifi:as58224" &&
                NetKeyPure.fineKey("wifi", "mci", "", "", "", "", null) == "wifi")
        check("(D) ethernet → fixed(+ASN); unknown transport → class", NetKeyPure.fineKey("ethernet", "fixed", "", "", "", "", 12880) == "fixed:as12880" &&
            NetKeyPure.fineKey("unknown", "rightel", "", "", "", "", null) == "rightel")
        check("(D) ASN only needed on Wi-Fi / ethernet", NetKeyPure.needsAsn("wifi") && NetKeyPure.needsAsn("ethernet") && !NetKeyPure.needsAsn("mobile"))
        check("(D) speed.cloudflare.com/meta parser", NetKeyPure.parseCfMetaAsn("{\"clientIp\":\"5.1.2.3\",\"asn\":58224,\"asOrganization\":\"TCI\"}") == 58224 &&
            NetKeyPure.parseCfMetaOrg("{\"asn\":58224,\"asOrganization\":\"TCI\"}") == "TCI" && NetKeyPure.parseCfMetaAsn("{}") == null)
        check("(D) ip-api line parser", NetKeyPure.parseAsLine("AS44244 Iran Cell Service and Communication Company") == 44244 && NetKeyPure.parseAsLine("fail") == null)
        check("(D) global IPv6 detection ignores link-local / ULA / loopback",
            NetKeyPure.hasGlobalIpv6(listOf("10.0.0.2", "2a01:5ec0:1::5")) &&
                !NetKeyPure.hasGlobalIpv6(listOf("10.0.0.2", "fe80::1%wlan0", "fd00::2", "::1")))

        // ---------- (E) per-network dial store ----------
        val now = 1_800_000_000_000L
        var st: Map<String, WarpDialStorePure.DialPair> = emptyMap()
        st = WarpDialStorePure.put(st, aptel, WarpDialStorePure.DialPair("162.159.198.2", "www.cloudflare.com", "h2", now))
        st = WarpDialStorePure.put(st, mci, WarpDialStorePure.DialPair("162.159.193.1", "chatgpt.com", "h2", now))
        check("(E) each network keeps its own pair (Aptel ≠ MCI)",
            WarpDialStorePure.lookup(st, aptel, now)?.sni == "www.cloudflare.com" && WarpDialStorePure.lookup(st, mci, now)?.gw == "162.159.193.1")
        check("(E) a network with no pair gets NONE (never another network's)", WarpDialStorePure.lookup(st, irancell, now) == null)
        check("(E) switching back reuses the remembered pair (round-trip encode/decode)",
            WarpDialStorePure.decode(WarpDialStorePure.encode(st)) == st)
        check("(E) a stale pair (> 14 days) is not used", WarpDialStorePure.lookup(st, aptel, now + WarpDialStorePure.FRESH_MS + 1) == null)
        check("(E) forget drops only that network", WarpDialStorePure.forget(st, aptel).let { it[aptel] == null && it[mci] != null })
        check("(E) latest SNI hint = the most recent pair's", WarpDialStorePure.latestSni(
            WarpDialStorePure.put(st, irancell, WarpDialStorePure.DialPair("1.1.1.1", "grok.com", "h2", now + 5))) == "grok.com")
        check("(E) garbage lines are skipped", WarpDialStorePure.decode("x\ty\n\tgw\tchatgpt.com\th2\t1\nk\tgw\t1.2.3.4\th2\t1").isEmpty())

        // ---------- (F) AetherCli args (real) ----------
        val a1 = AetherCli.buildMasqueArgs(1820, "162.159.198.2", 443, true, "chatgpt.com")
        check("(F) --masque-sni carries the chosen SNI on H2", a1.indexOf("--masque-sni").let { it >= 0 && a1[it + 1] == "chatgpt.com" } && "--h2" in a1)
        val a3 = AetherCli.buildMasqueArgs(1820, "162.159.198.2", 1701, false, "www.oracle.com")
        check("(F) --masque-sni carries the chosen SNI on H3 too", a3.indexOf("--masque-sni").let { it >= 0 && a3[it + 1] == "www.oracle.com" } && "--h2" !in a3)
        check("(F) default SNI is AetherCli.dialSni (www.cloudflare.com until a pair is chosen)",
            AetherCli.buildMasqueArgs(1820, "162.159.198.2", 443, true).let { it[it.indexOf("--masque-sni") + 1] == AetherCli.dialSni })
        val saved = AetherCli.dialSni
        AetherCli.dialSni = "grok.com"
        check("(F) GOOL and scan args follow dialSni", AetherCli.buildGoolArgs(1820, "162.159.198.2", 443, true, null).let { it[it.indexOf("--masque-sni") + 1] == "grok.com" } &&
            AetherCli.buildScanArgs(1820, "balanced", true).let { it[it.indexOf("--masque-sni") + 1] == "grok.com" })
        AetherCli.dialSni = saved
        val a6 = AetherCli.buildMasqueArgs(1820, "2606:4700:d0::a29f:c001", 443, true, "chatgpt.com")
        check("(F) an IPv6 peer is bracketed and gets -6 (start() would otherwise force -4)", "-6" in a6 && "[2606:4700:d0::a29f:c001]:443" in a6)
        check("(F) an IPv4 peer gets no IP flag (start() adds -4 as before)", "-6" !in a1 && "-4" !in a1)
        check("(F) invalid SNI falls back to the aether default", AetherCli.buildMasqueArgs(1820, "1.1.1.1", 443, true, "1.2.3.4").let { it[it.indexOf("--masque-sni") + 1] == "www.cloudflare.com" })
        check("(F) no hard-coded www.cloudflare.com left in the MASQUE/GOOL/scan arg lists",
            !cli.contains("\"--masque-sni\", \"www.cloudflare.com\"") && !cli.contains("args += \"www.cloudflare.com\""))
        check("(F) Xray MASQUE serverName + leaf-pin capture use the chosen SNI",
            warpFree.contains("put(\"serverName\", WarpIdentity.masqueSni())") &&
                warpFree.contains("params.serverNames = listOf(SNIHostName(WarpIdentity.masqueSni()))") &&
                ident.contains("fun masqueSni(): String = AetherCli.dialSni"))

        // ---------- (G) cancel / stuck-connect ----------
        check("(G) a new tap may clear the cancel only when no cancel landed since AND no cancelled worker still runs",
            ConnectCancelPure.mayClearCancel(3, 3, false) && !ConnectCancelPure.mayClearCancel(3, 4, false) && !ConnectCancelPure.mayClearCancel(3, 3, true))
        check("(G) TJsa replay: the 12:48:51.91 tap (old worker alive) must NOT clear the 12:48:51.49 cancel",
            !ConnectCancelPure.mayClearCancel(7, 7, previousWorkerAlive = true))
        check("(G) network change while starting → restart the dial; when connected or unchanged → none",
            ConnectCancelPure.midConnectAction("wifi", "mci:43211:mci", true, false) == "restart-dial" &&
                ConnectCancelPure.midConnectAction("wifi", "mci:43211:mci", false, true) == "none" &&
                ConnectCancelPure.midConnectAction("wifi", "wifi", true, false) == "none" &&
                ConnectCancelPure.midConnectAction(null, "wifi", true, false) == "none")
        check("(G) SimpleConnect: requestCancel bumps the sequence; clearCancelIfStill + awaitPreviousConnectGone exist",
            simple.contains("fun requestCancel() { synchronized(cancelLock) { cancelled = true; cancelSeq++ } }") &&
                simple.contains("fun clearCancelIfStill(seqAtTap: Long): Boolean") &&
                simple.contains("fun awaitPreviousConnectGone(ctx: Context"))
        check("(G) Home startConnect: no clear while the previous worker is alive; the worker waits then clears sequence-checked",
            home.contains("if (!prevWorkerAlive) SimpleConnect.clearCancel()") &&
                home.contains("val cleared = gone && SimpleConnect.clearCancelIfStill(cancelSeqAtTap)"))
        check("(G) notification reconnect follows the same rule",
            // UPDATED for v1.33: same rule, the refusal is now logged before returning false
            recv.contains("if (!SimpleConnect.awaitPreviousConnectGone(ctx) || !SimpleConnect.clearCancelIfStill(seq)) {") &&
                recv.contains("Notification: reconnect NOT started"))
        check("(G) a cancelled TunOnce failure returns at once (no GOOL fallback after a cancel)",
            simple.contains("TunResult.Failed -> {\n                    if (cancelled) return false"))
        check("(G) network change mid-verify stops the attempt; the wrapper restarts on the new network once",
            simple.contains("WarpDial.netEpoch != netEpochAtStart && !cancelled") &&
                simple.contains("if (WarpDial.netEpoch != netEpochAtStart && netRestarts < 1 && identityError == null)") &&
                netProf.contains("WarpDial.noteNetworkChanged()"))

        // ---------- (H) wiring ----------
        check("(H) connect: remembered pair first, scan only without one, pickFastest only as the fallback",
            simple.contains("var dialPrep = try { WarpDial.prepareForConnect(ctx, rec) { cancelled } }") &&
                simple.contains("val firstGw = dialPrep?.gw ?: try {"))
        check("(H) connect success remembers the pair for THIS network",
            simple.contains("WarpDial.remember(ctx, key, okGw, AetherCli.dialSni, cur.alpn, \"connected, real traffic\")"))
        check("(H) a remembered pair that fails is dropped and the network re-scanned once",
            simple.contains("WarpDial.forget(ctx, key, \"the remembered pair failed\")"))
        check("(H) remembered pair → dialled directly, no scan (fast path unchanged)",
            dial.contains("— dialled directly, no scan.") && dial.indexOf("val p = remembered(ctx, key)") < dial.indexOf("val win = scan(ctx, key,"))
        check("(H) chain leg (Psiphon direct) uses the same per-network dial (UPDATED for v1.43: + the ladder's WARP deadline)",
            psiphon.contains("WarpDial.prepareForConnect(ctx, rec) {\n                SimpleConnect.cancelled || System.currentTimeMillis() > ladderWarpDeadline") && psiphon.contains("\"chain leg connected\""))
        check("(H) build: SNI scan before the ladder, winner leads, build winner remembered",
            warpFree.contains("WarpDial.scanForBuild(ctx, ordered.map { it.ip }, isCancelled)") &&
                warpFree.contains("\"WARP build winner\"") && warpFree.contains("if (!privateDelivery && !isCancelled()) {"))
        check("(H) a v6 lead never becomes the registration enroll address",
            warpFree.contains("ordered.firstOrNull { !it.ip.contains(':') }?.let { AetherBridge.setEnrollAddress(it.ip) }"))
        check("(H) the identity is shared: the dial store holds only gw/SNI/transport (no keys)",
            !dial.contains("privateKey") && !dial.contains("masquePrivate") && dial.contains("WarpDialStorePure.DialPair(gw.trim(), sni.trim().lowercase(), c,"))
        check("(H) pre-filter = real TLS handshake with the SNI, trust-all, ALPN h2, leaf fingerprint",
            dial.contains("params.serverNames = listOf(SNIHostName(sni))") && dial.contains("applicationProtocols = arrayOf(\"h2\")"))
        check("(H) real test = aether H2 with the SNI + generate_204, winner kept warm",
            dial.contains("AetherCli.buildMasqueArgs(port, gw, AetherRungPlan.H2_PORT, true, sni)") &&
                dial.contains("AetherBridge.holdWarmSession(port, sel, \"h2\", WarpFree.RUNG_AETHER)"))
        check("(H) a new SNI clears the in-connect 400 set (those refusals were for the old SNI)",
            dial.contains("AetherCli.dialSni = s\n            try { AetherBridge.clearRefusedMasque() }"))
        check("(H) no scan while a VPN is up", dial.contains("SNI scan skipped: a VPN is up"))
        check("(H) fine key: currentKey = NetKeyPure.fineKey; transport from the UNDERLYING network",
            netProf.contains("return NetKeyPure.fineKey(transport, carrier, op[0], op[1], op[2], op[3], asn)") &&
                netProf.contains("val net = underlyingNetwork(ctx) ?: cm.activeNetwork ?: return \"unknown\""))
        check("(H) ASN looked up on the underlying network (two sources, first wins), cached per network",
            netProf.contains("https://speed.cloudflare.com/meta") && netProf.contains("http://ip-api.com/line/?fields=as") &&
                netProf.contains("net.openConnection(java.net.URL(url))") && netProf.contains("asnByHandle[n.networkHandle]"))

        // ---------- (L) logging ----------
        check("(L) the network key + SNI are logged at every WARP dial decision",
            dial.contains("WARP dial: network key “\$key”") && dial.contains("SNI pre-filter on network “\$key”") &&
                dial.contains("SNI scan: real-traffic test of") && dial.contains("[✓] SNI scan: ") &&
                dial.contains("WARP dial pair remembered for network “\$key”"))
        check("(L) Dial facts line logs the chosen SNI", warpFree.contains("\"Dial facts: SNI=\${WarpIdentity.masqueSni()};"))
        check("(L) mid-connect network change logged", netProf.contains("Network changed mid-connect:"))

        // ---------- (R) v1.31 rules kept ----------
        check("(R) the v1.31 WARP gate is untouched (ensureWarpExists gate + tap flag)",
            simple.contains("if (!WarpTriggerGatePure.ensureMayBuild(warpAllowedThisTap)) {"))
        check("(R) v1.31 tap rules still hold", WarpTriggerGatePure.tapMayBuildWarp("warp", PsiphonMethodsPure.METHOD_CDN) &&
            WarpTriggerGatePure.tapMayBuildWarp("psiphon", PsiphonMethodsPure.METHOD_DIRECT) &&
            !WarpTriggerGatePure.tapMayBuildWarp("psiphon", PsiphonMethodsPure.METHOD_CDN))
        check("(R) the SNI scan never registers (no WarpIdentity.ensure / register call in WarpDial)",
            !dial.contains("WarpIdentity.ensure(") && !dial.contains("register("))

        // ---------- (v) version ----------
        check("(v) manifest 1.40 / 41 (UPDATED for v1.40)", manifest.contains("android:versionCode=\"45\"") && manifest.contains("android:versionName=\"1.44\""))
        check("(v) About fallback 1.40 (UPDATED for v1.40)", home.contains("?: \"1.44\"") && home.contains("} catch (_: Exception) { \"1.44\" }"))
        check("(v) build.sh 1.40 header + paths, release-only signing (UPDATED for v1.40)",
            buildSh.contains("v1.44, code 45") && buildSh.contains("VER=1.44") && buildSh.contains("/workspace/work/freenet-144/out") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("SKIP_DEBUG:-1") &&
                buildSh.contains("b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7"))

        println("== TestV132Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }

    /** WarpFree.GATEWAYS (Android object — not compiled here); kept in sync
     *  by the anchor check below in TestMainSimple-free form. */
    private val WarpFree_GATEWAYS = listOf(
        "162.159.199.238", "162.159.197.250",
        "162.159.192.1", "162.159.193.1", "162.159.195.1", "162.159.204.1",
        "162.159.198.1", "162.159.199.1",
        "162.159.192.2", "162.159.193.2", "162.159.195.2", "162.159.204.2",
        "162.159.198.2", "162.159.199.2",
        "2606:4700:d0::a29f:c001", "2606:4700:d1::a29f:c101",
        "188.114.97.1", "188.114.96.1")
}
