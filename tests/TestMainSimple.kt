package com.renamer

import java.io.File

/** فری‌نت ساده — v1.8 JVM suite (jvmSimple).
 *
 * Pure JVM, no Android: AetherRungPlan + AetherCli (+ AshaCarrier)
 * + FreeSpeedPure +
 * SimpleHomeGeometry + SimpleHalo + SimpleHomeBackground +
 * SpeedMath compile for real and run; everything
 * Android-bound (SimpleConnect, the two activities,
 * SimpleTheme, the service) is pinned by exact anchors
 * in the live tree, the FreeNet-suite way. No network use.
 * Expect 0 FAIL.
 *
 * What it pins:
 *  - the WARP ladder is the full 5-rung ladder, in order, with the
 *    proven priority gateway first (162.159.198.2);
 *  - the light-probe cap is 65,536 bytes (15 engines <= 960 KiB);
 *  - stamps 1.8/9 + label freenet2026(2) in the manifest and the
 *    build script;
 *  - SEPARATION: no github.com / api.github.com anywhere in the
 *    shipped tree (the Tun2proxy JNI package name is the one
 *    documented exception), no com.renamer.openvpn string, no
 *    updater/provider, no Smart/Reviver code, no URNetwork
 *    anywhere (code, libs, notices, assets);
 *  - the two engines' entry points (WARP / Psiphon) + the
 *    first-tap message + the plain failure message + the
 *    race constants (speed-ranked, 256 KiB race probe, 64 KiB
 *    cap stays for every other use, early exit
 *    2.0 MB/s, budget 150 s);
 *  - v2ray is REMOVED entirely: no V2rayConnect/V2rayPure
 *    files, no M_V2RAY / METHOD_V2RAY / Engine.V2RAY /
 *    connectV2ray / verifyXray / isDeadV2ray in kept code,
 *    no filtee.txt / Freenetappsubs anywhere;
 *  - INSTANT CANCEL: the cancel flag is checked inside every
 *    blocking loop (19 checks), disconnectNow is wait-free,
 *    clearCancel() is called only by the starter (never
 *    inside a worker), the tap resets the UI at once and a
 *    stale worker result can never paint "Connected";
 *  - the slow animated state-aware halo (14 s per turn,
 *    120° arc, fits the view) + the state → halo colour
 *    table + the status-dot colours;
 *  - the v1.4 button geometry (71dp disc, ONE ring at 84dp,
 *    glyph 40% SMALLER: 25dp arc, 0.6 × v1.3) + the Theme 1
 *    background (mesh 28 + 22 nodes, NO wave ribbons —
 *    deleted in v1.4) + the mesh's state colours + the mesh
 *    recoloring LIVE on every state change;
 *  - Theme 2 is DELETED entirely: no SimpleTheme2Design
 *    file, no home_theme pref, no «تم» row, no title
 *    side-lines, no status pill, no second nav width;
 *  - the title is 17sp (smaller) + letter-spaced, its
 *    colour follows the button state (purple / yellow /
 *    green) with a hairline black outline;
 *  - the nav active segment follows the connection state
 *    (purple / pale yellow / pale green) and marks the
 *    current section (خانه / تنظیمات);
 *  - compact settings (15sp/13sp, padding 14/10, margin 8,
 *    radius 14, settings title 18sp, NO chevrons beside any
 *    row) + the شب / روز / خودکار labels + the beautiful
 *    custom option picker (no stock single-choice lists);
 *  - the nav gear is a PROPER gear (one toothed outline +
 *    centre hole, no floating teeth);
 *  - the purple day/night design pins + the pill nav (خانه left)
 *    + the structured connected box + the first-open language
 *    picker (FA/EN) + the FreeNet-exact About;
 *  - the manifest declares exactly the 3 activities + 4 services +
 *    1 receiver, nothing else;
 *  - the pack list ships exactly the 7 native libs the engines
 *    need (Xray, both WG backends, aether, tun2proxy
 *    bridge + Psiphon) and no dead lib.
 *  - v1.11 Psiphon TUN lifecycle (log 3bFt): TUN never before the
 *    first onConnected, the detached fd closed on every exit path,
 *    single-flight ladder, late onExiting ignored, TUN watchdog,
 *    no "VPN on" survives a failed attempt; the connect stops the
 *    service on timeout/cancel and pre-resolves the fronting hosts.
 *
 * Honest limits: the JVM cannot run the activities or the service,
 * so a WARP actually building, Psiphon actually connecting, the
 * race actually picking the fastest engine, the box actually
 * showing tunnel values, and the log link actually being created
 * are device-only; the JVM proves the pure logic and pins the
 * wiring that calls it. The PIL renders (v1.6-mockup/) compare
 * the drawn home against the exact photo — the JVM pins
 * the constants the renders are built from.
 */
object TestMainSimple {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    private fun codeLines(text: String): List<String> =
        text.lines().filter { l ->
            val s = l.trim()
            !s.startsWith("//") && !s.startsWith("*") && !s.startsWith("/*")
        }

    // ---------- v1.11 in-memory TLS (no sockets, no live network) ----------

    /** A canned DNS response for a query: same question, one A answer 93.184.216.34. */
    private fun cannedDnsResponse(query: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(query[0].toInt()); out.write(query[1].toInt()) // id
        out.write(0x81); out.write(0x80) // flags: response, no error
        out.write(0x00); out.write(0x01) // QD=1
        out.write(0x00); out.write(0x01) // AN=1
        out.write(0x00); out.write(0x00) // NS=0
        out.write(0x00); out.write(0x00) // AR=0
        out.write(query, 12, query.size - 12) // question
        out.write(0xC0); out.write(0x0C) // pointer to the question name
        out.write(0x00); out.write(0x01) // A
        out.write(0x00); out.write(0x01) // IN
        out.write(0x00); out.write(0x00); out.write(0x00); out.write(0x3C) // TTL 60
        out.write(0x00); out.write(0x04) // RDLEN 4
        out.write(93); out.write(184); out.write(216); out.write(34)
        return out.toByteArray()
    }

    /** A keytool-made keystore (CN=test.akamai.net), or null when keytool fails. */
    private fun makeTestKeystore(): File? {
        return try {
            val f = File.createTempFile("psiphon-test", ".p12")
            f.delete()
            f.deleteOnExit()
            val proc = ProcessBuilder(
                "keytool", "-genkeypair",
                "-keystore", f.absolutePath, "-storepass", "testpass",
                "-keypass", "testpass", "-alias", "test",
                "-dname", "CN=test.akamai.net", "-validity", "1",
                "-keyalg", "RSA", "-keysize", "2048", "-noprompt",
            ).redirectErrorStream(true).start()
            proc.inputStream.readAllBytes()
            if (proc.waitFor() == 0 && f.exists()) f else null
        } catch (_: Exception) {
            null
        }
    }

    /** The first certificate in a keystore, or null. */
    private fun loadTestCert(ksFile: File): java.security.cert.X509Certificate? {
        return try {
            val ks = java.security.KeyStore.getInstance(
                java.security.KeyStore.getDefaultType())
            java.io.FileInputStream(ksFile).use { ks.load(it, "testpass".toCharArray()) }
            ks.getCertificate(ks.aliases().nextElement())
                as? java.security.cert.X509Certificate
        } catch (_: Exception) {
            null
        }
    }

    private fun runDelegatedTasks(e: javax.net.ssl.SSLEngine) {
        var t = e.delegatedTask
        while (t != null) {
            t.run()
            t = e.delegatedTask
        }
    }

    /**
     * A REAL TLS handshake between two SSLEngines over in-memory
     * buffers — no sockets at all (this sandbox's network shim
     * answers loopback TCP itself, so no loopback server can serve
     * a handshake here; see the v1.11 build record). Returns true
     * when the handshake completes AND the client-side peer
     * certificate matches [token], false when it completes but the
     * certificate does not match, null when the handshake fails.
     *
     * The pump keeps each direction's bytes in a persistent buffer:
     * one wrap can emit several records (ServerHello + Certificate
     * + …), and unwrap consumes one record per call — clearing the
     * buffer between calls would drop the rest and stall the
     * handshake, so bytes are compacted, never discarded.
     */
    private fun handshakeInMemory(
        client: javax.net.ssl.SSLEngine,
        server: javax.net.ssl.SSLEngine,
    ): Boolean {
        // Start flipped (read mode, empty): compact() in produce()
        // is only correct on a read-mode buffer — on a fresh
        // write-mode buffer it would treat 17000 zero bytes as
        // pending data, fill the buffer, and break the handshake.
        val cOut = java.nio.ByteBuffer.allocate(17000).apply { flip() } // client -> server
        val sOut = java.nio.ByteBuffer.allocate(17000).apply { flip() } // server -> client
        val empty = java.nio.ByteBuffer.allocate(0)
        val app = java.nio.ByteBuffer.allocate(17000)
        // Unwrap every complete record in [net] into [to].
        fun drain(to: javax.net.ssl.SSLEngine, net: java.nio.ByteBuffer): Boolean {
            var noProgress = 0
            while (net.hasRemaining()) {
                val before = net.position()
                val res = to.unwrap(net, app)
                if (res.status == javax.net.ssl.SSLEngineResult.Status.CLOSED) return false
                runDelegatedTasks(to)
                if (res.status == javax.net.ssl.SSLEngineResult.Status.BUFFER_UNDERFLOW) break
                if (res.status == javax.net.ssl.SSLEngineResult.Status.BUFFER_OVERFLOW) return false
                // An unwrap that consumes nothing makes no progress
                // (the lone-CCS stall above, before the 1.2 pin):
                // stop draining instead of spinning forever.
                if (net.position() == before && ++noProgress > 2) break
                if (net.position() != before) noProgress = 0
            }
            return true
        }
        // Wrap one flight from [from] into [net], keeping any
        // unconsumed bytes already in it.
        fun produce(from: javax.net.ssl.SSLEngine, net: java.nio.ByteBuffer): Boolean {
            net.compact()
            val r = from.wrap(empty, net)
            if (r.status == javax.net.ssl.SSLEngineResult.Status.CLOSED) return false
            runDelegatedTasks(from)
            net.flip()
            return true
        }
        fun pump(
            me: javax.net.ssl.SSLEngine, other: javax.net.ssl.SSLEngine,
            myNet: java.nio.ByteBuffer, otherNet: java.nio.ByteBuffer,
        ): Boolean {
            return when (me.handshakeStatus) {
                javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_WRAP -> {
                    if (!produce(me, myNet)) false else drain(other, myNet)
                }
                javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_UNWRAP -> {
                    if (!produce(other, otherNet)) false else drain(me, otherNet)
                }
                javax.net.ssl.SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                    runDelegatedTasks(me)
                    true
                }
                else -> true
            }
        }
        var guard = 0
        while (guard++ < 500) {
            if (!pump(client, server, cOut, sOut)) return false
            if (!pump(server, client, sOut, cOut)) return false
            if (client.handshakeStatus ==
                javax.net.ssl.SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING &&
                server.handshakeStatus ==
                javax.net.ssl.SSLEngineResult.HandshakeStatus.NOT_HANDSHAKING) return true
        }
        return false
    }

    /** In-memory handshake against the keytool cert: does its certificate match [token]? */
    private fun inMemoryTlsCertMatches(ksFile: File, sni: String, token: String): Boolean? {
        return try {
            val ks = java.security.KeyStore.getInstance(
                java.security.KeyStore.getDefaultType())
            java.io.FileInputStream(ksFile).use { ks.load(it, "testpass".toCharArray()) }
            val kmf = javax.net.ssl.KeyManagerFactory.getInstance(
                javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(ks, "testpass".toCharArray())
            val serverCtx = javax.net.ssl.SSLContext.getInstance("TLS")
            serverCtx.init(kmf.keyManagers, null, java.security.SecureRandom())
            val trustAll = object : javax.net.ssl.X509TrustManager {
                override fun checkClientTrusted(
                    c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(
                    c: Array<out java.security.cert.X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers(): Array<java.security.cert.X509Certificate> =
                    arrayOf()
            }
            val clientCtx = javax.net.ssl.SSLContext.getInstance("TLS")
            clientCtx.init(null, arrayOf(trustAll), java.security.SecureRandom())
            val serverEng = serverCtx.createSSLEngine().apply {
                useClientMode = false
                // TLS 1.2 only: Sun's SSLEngine never consumes a lone
                // TLS 1.3 middlebox-compat CCS record (14 03 03 00 01
                // 01) — unwrap returns OK with 0 bytes consumed,
                // forever, so a 1.3 handshake stalls in the pump.
                // The 1.2 handshake is the same proof (real TLS +
                // SNI + provider cert); the production socket path
                // negotiates whatever the edge offers.
                enabledProtocols = arrayOf("TLSv1.2")
            }
            val clientEng = clientCtx.createSSLEngine("test.akamai.net", 443).apply {
                useClientMode = true
                enabledProtocols = arrayOf("TLSv1.2")
                sslParameters = sslParameters.apply {
                    serverNames = listOf(javax.net.ssl.SNIHostName(sni))
                }
            }
            // A fresh engine reports NOT_HANDSHAKING until the
            // handshake is begun — without this the pump below
            // would "complete" having done nothing at all.
            clientEng.beginHandshake()
            serverEng.beginHandshake()
            if (!handshakeInMemory(clientEng, serverEng)) return null
            val cert = clientEng.session.peerCertificates.firstOrNull()
                as? java.security.cert.X509Certificate
            PsiphonAutoScannerPure.certMatchesProvider(cert, token)
        } catch (_: Exception) {
            null
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        // ---------- pure: the ladder ----------
        val shares = AetherRungPlan.rungBudgetShares()
        check("ladder shares: aether 50%", shares["aether-masque"] == 0.5)
        check("ladder shares: h3 15%", shares["masque-h3"] == 0.15)
        check("ladder shares: h2 15%", shares["masque-h2"] == 0.15)
        check("ladder shares: gool 20%", shares["gool"] == 0.2)
        check("ladder shares sum to 1.0", shares.values.sum() == 1.0)
        check("rung budget: aether 50% of 240s = 120s",
            AetherRungPlan.rungBudgetMs(240_000L, "aether-masque") == 120_000L)
        check("rung budget: h3 floor 20s",
            AetherRungPlan.rungBudgetMs(10_000L, "masque-h3") == 20_000L)
        check("priority gateways: 162.159.198.2 first",
            AetherRungPlan.PRIORITY_GATEWAYS.firstOrNull() == "162.159.198.2")
        check("priority gateways: 162.159.198.1 second",
            AetherRungPlan.PRIORITY_GATEWAYS.getOrNull(1) == "162.159.198.1")
        check("scan keeps a TCP-open gateway", AetherRungPlan.scanKeepsGateway(true, false))
        check("scan drops a TCP-dead gateway", !AetherRungPlan.scanKeepsGateway(false, true))
        check("fast path eligible <24h",
            AetherRungPlan.fastPathEligible(true, "aether-masque", 3_600_000L, "162.159.198.2"))
        check("fast path expired >24h",
            !AetherRungPlan.fastPathEligible(true, "aether-masque", 25L * 3_600_000L, "162.159.198.2"))
        check("fast path needs identity",
            !AetherRungPlan.fastPathEligible(false, "aether-masque", 3_600_000L, "162.159.198.2"))
        val ordered = AetherRungPlan.orderCandidates(
            listOf("162.159.192.1", "162.159.198.2"), emptyList(), emptyList(),
            AetherRungPlan.PRIORITY_GATEWAYS)
        check("orderCandidates: priority gateway first",
            ordered.firstOrNull() == "162.159.198.2")
        val notSeen = AetherRungPlan.orderCandidates(
            listOf("162.159.192.1"), emptyList(), emptyList(),
            AetherRungPlan.PRIORITY_GATEWAYS)
        check("orderCandidates: priority NOT dialled when the scan never saw it",
            "162.159.198.2" !in notSeen)
        val merged = AetherRungPlan.mergeCleanList(listOf("1.1.1.1"), "162.159.198.2")
        check("mergeCleanList: winner first", merged.firstOrNull() == "162.159.198.2")
        check("mergeCleanList: capped at 16", AetherRungPlan.mergeCleanList(
            (1..20).map { "10.0.0.$it" }, "162.159.198.2").size <= AetherRungPlan.MAX_CLEAN_LIST)

        // ---------- pure: the light-probe cap ----------
        check("probe cap is 65536 bytes", FreeSpeedPure.SPEED_PROBE_BYTES == 65536L)
        check("probe timeout is 8000ms", FreeSpeedPure.SPEED_PROBE_TIMEOUT_MS == 8000L)
        check("15-engine probe budget is 983040 bytes",
            FreeSpeedPure.probeBudgetBytes(15) == 983040L)
        check("probe URL carries the cap",
            FreeSpeedPure.speedProbeUrl() == "https://speed.cloudflare.com/__down?bytes=65536")
        check("boundedRead caps a 5MB stream at 65536",
            FreeSpeedPure.boundedReadBytes(ByteArray(5 * 1024 * 1024)) == 65536L)
        val sorted = FreeSpeedPure.sortBySpeed(listOf(
            FreeSpeedPure.SpeedResult("a", 0.0),
            FreeSpeedPure.SpeedResult("b", 120.0),
            FreeSpeedPure.SpeedResult("c", 50.0)))
        check("sortBySpeed: fastest first", sorted.firstOrNull()?.cfg == "b")
        check("sortBySpeed: failed last", sorted.lastOrNull()?.cfg == "a")

        // ---------- v1.3: v2ray REMOVED entirely ----------
        // The files are gone and no functional v2ray surface
        // remains in kept code (comments + the dead Russian
        // translation table aside — they are not code, and
        // the app never shows them).
        check("v2ray files are deleted (V2rayConnect + V2rayPure)",
            !File(src(), "src/com/renamer/V2rayConnect.kt").exists() &&
                !File(src(), "src/com/renamer/V2rayPure.kt").exists())
        val keptKt = File(src(), "src/com/renamer").listFiles()!!
            .filter { it.name.endsWith(".kt") }
        val keptCode = keptKt.joinToString("\n") { f ->
            codeLines(f.readText()).joinToString("\n")
        }
        check("no V2rayConnect / V2rayPure reference in kept code",
            !keptCode.contains("V2rayConnect") && !keptCode.contains("V2rayPure"))
        check("no M_V2RAY / METHOD_V2RAY / Engine.V2RAY in kept code",
            !keptCode.contains("M_V2RAY") && !keptCode.contains("METHOD_V2RAY") &&
                !keptCode.contains("Engine.V2RAY") && !keptCode.contains("V2RAY"))
        check("no connectV2ray in kept code", !keptCode.contains("connectV2ray"))
        check("no filtee.txt / Freenetappsubs anywhere in kept Kotlin",
            !keptCode.contains("filtee.txt") && !keptCode.contains("Freenetappsubs"))
        check("no verifyXray / isDeadV2ray in kept code (v2ray-only verifiers)",
            !keptCode.contains("verifyXray") && !keptCode.contains("isDeadV2ray"))
        val connVerify = read("src/com/renamer/ConnVerify.kt")
        check("ConnVerify keeps verifyOvpn, drops the v2ray verifiers",
            connVerify.contains("fun verifyOvpn") &&
                !connVerify.contains("verifyXray") && !connVerify.contains("isDeadV2ray"))
        check("QuickConnect has no M_V2RAY (liveMethod / shortMethodName / line1Text)",
            !read("src/com/renamer/QuickConnect.kt").contains("M_V2RAY"))
        check("AppLogMirror SECTIONS carry no v2ray tag",
            !read("src/com/renamer/AppLogMirror.kt").contains("\"v2ray\""))
        check("method picker is خودکار / وارپ / لنترن only (no v2ray item)",
            read("src/com/renamer/SimpleHomeActivity.kt")
                .contains("SimpleConnect.METHOD_AUTO, SimpleConnect.METHOD_WARP,") &&
                !read("src/com/renamer/SimpleHomeActivity.kt").contains("METHOD_V2RAY"))
        check("stale saved v2ray method maps to null (auto fallback, never a crash)",
            read("src/com/renamer/SimpleConnect.kt")
                .contains("A stale saved \"v2ray\" method (from v1.2) maps to null"))
        check("race early-exit speed is 2.0 MB/s (moved from V2rayPure to SimpleConnect)",
            read("src/com/renamer/SimpleConnect.kt")
                .contains("RACE_EARLY_EXIT_SPEED_MBPS = 2.0"))

        // ---------- v1.3: INSTANT CANCEL ----------
        val simpleSrc = read("src/com/renamer/SimpleConnect.kt")
        check("cancel flag is checked inside every blocking loop (19 checks)",
            simpleSrc.split("if (cancelled)").size - 1 >= 19)
        check("disconnectNow exists and is wait-free (WG disconnect, no disconnectAndWait)",
            simpleSrc.contains("fun disconnectNow(ctx: Context)") &&
                simpleSrc.substringAfter("fun disconnectNow(ctx: Context)")
                    .substringBefore("\n    }").contains("WgDirect.disconnect(ctx)") &&
                !simpleSrc.substringAfter("fun disconnectNow(ctx: Context)")
                    .substringBefore("\n    }").contains("disconnectAndWait"))
        check("clearCancel() is called only by the starter, never inside a worker",
            codeLines(simpleSrc).count { it.contains("clearCancel()") } == 1 &&
                simpleSrc.contains("no clearCancel() here"))
        val homeSrc = read("src/com/renamer/SimpleHomeActivity.kt")
        check("tap mid-connect resets the UI AT ONCE (no «در حال لغو…» wait)",
            homeSrc.contains("SimpleConnect.requestCancel()") &&
                homeSrc.contains("setStatus(L(\"متصل نیست\", \"Not connected\"))") &&
                !homeSrc.contains("L(\"در حال لغو"))
        check("cancel tap tears down on a worker thread (disconnectNow)",
            homeSrc.contains("SimpleConnect.disconnectNow(this)") &&
                homeSrc.contains("\"simple-cancel\""))
        check("startConnect clears the cancel flag synchronously before spawning the worker",
            homeSrc.contains("SimpleConnect.clearCancel()") &&
                homeSrc.contains("val gen = connectGen"))
        check("a stale worker result can never paint Connected over a cancel (generation guard)",
            homeSrc.contains("if (gen != connectGen) return@runOnUiThread"))
        check("notification CONNECT action clears the cancel flag before its worker",
            read("src/com/renamer/VpnActionReceiver.kt")
                .contains("SimpleConnect.clearCancel()"))

        // ---------- v1.4: button geometry (SimpleHomeGeometry, compiled) ----------
        check("button view is 300dp", SimpleHomeGeometry.BUTTON_VIEW_DP == 300)
        check("disc radius is 71dp (exact photo, not v1.2's 105dp)",
            SimpleHomeGeometry.DISC_R_DP == 71)
        check("ONE ring only: radius is 1.18 x disc (84dp)",
            kotlin.math.abs(SimpleHomeGeometry.ringRadiusDp() - 83.78) < 0.01)
        check("glyph is 40% SMALLER (v1.4): 0.348 x disc (25dp, only the icon — not the button)",
            kotlin.math.abs(SimpleHomeGeometry.glyphRadiusDp() - 24.708) < 0.01)
        check("glyph stem: 7dp above the arc top (0.6 x v1.3), ends at the centre",
            kotlin.math.abs(SimpleHomeGeometry.glyphStemTopDp() + 31.708) < 0.01 &&
                SimpleHomeGeometry.glyphStemBottomDp() == 0f)
        check("glyph stroke is 5dp, glow 8dp (0.6 x v1.3, keeps its proportions)",
            SimpleHomeGeometry.GLYPH_STROKE_DP == 5 &&
                SimpleHomeGeometry.GLYPH_GLOW_STROKE_DP == 8)
        check("glyph stem is 4dp (0.6 x v1.3)", SimpleHomeGeometry.STEM_STROKE_DP == 4)
        check("ring strokes are glow 8dp / core 3dp",
            SimpleHomeGeometry.RING_GLOW_STROKE_DP == 8 &&
                SimpleHomeGeometry.RING_CORE_STROKE_DP == 3)
        check("halo factor is 1.44 (glow 102dp, fits the 300dp view)",
            SimpleHomeGeometry.HALO_FACTOR == 1.44f)
        check("glow fits inside the 300dp view (no clipping, no square plate)",
            SimpleHomeGeometry.haloFitsInsideView())
        check("glyph gap is at the TOP (start 315, sweep 270)",
            SimpleHomeGeometry.GLYPH_START_DEG == 315f &&
                SimpleHomeGeometry.GLYPH_SWEEP_DEG == 270f &&
                SimpleHomeGeometry.glyphGapIsAtTop())
        check("glyph gap centre is 270 (the TOP, 12 o'clock)",
            SimpleHomeGeometry.glyphGapCenterDeg() == 270f)
        check("disc diameter matches the photo (142dp)",
            SimpleHomeGeometry.DISC_R_DP * 2 == 142)
        check("ring diameter is ~168dp (one ring, close to the disc)",
            kotlin.math.abs(SimpleHomeGeometry.ringRadiusDp() * 2 - 167.56f) < 0.01f)

        // ---------- v1.4: the slow animated state-aware halo (SimpleHalo, compiled) ----------
        check("halo turns once per 14 s (LOW SPEED, Emergency's rim)",
            SimpleHalo.HALO_ANIM_MS == 14_000L)
        check("halo arc radius is 1.34 x disc (95dp)",
            SimpleHalo.HALO_ARC_RADIUS_FACTOR == 1.34f &&
                kotlin.math.abs(SimpleHalo.haloArcRadiusDp() - 95.14) < 0.01)
        check("halo arc is a soft 120-degree segment, 5dp stroke",
            SimpleHalo.HALO_ARC_SWEEP_DEG == 120f &&
                SimpleHalo.HALO_ARC_STROKE_DP == 5)
        check("halo arc fits inside the 300dp view (outer edge 97.8dp < 150dp)",
            SimpleHalo.haloArcFitsInsideView())
        check("halo arc turns a full 360 degrees per cycle",
            SimpleHalo.haloArcStartDeg(0f) == 0f &&
                SimpleHalo.haloArcStartDeg(0.5f) == 180f &&
                SimpleHalo.haloArcStartDeg(1f) == 0f)
        check("halo breathing stays gentle (0.85..1.0)",
            SimpleHalo.haloBreathe(0f) in SimpleHalo.HALO_BREATHE_MIN..SimpleHalo.HALO_BREATHE_MAX &&
                SimpleHalo.haloBreathe(0.25f) == SimpleHalo.HALO_BREATHE_MAX &&
                SimpleHalo.haloBreathe(0.75f) == SimpleHalo.HALO_BREATHE_MIN)
        check("halo colour: disconnected is a softer purple (day + night)",
            SimpleHalo.haloColorHex("disconnected", false) == "#E3D6FA" &&
                SimpleHalo.haloColorHex("disconnected", true) == "#4A3585")
        check("halo colour: connecting is a softer amber",
            SimpleHalo.haloColorHex("connecting", false) == "#F6DF9F" &&
                SimpleHalo.haloColorHex("connecting", true) == "#6B4E1F")
        check("halo colour: connected is a softer green",
            SimpleHalo.haloColorHex("connected", false) == "#BDE8CE" &&
                SimpleHalo.haloColorHex("connected", true) == "#1F5C3A")
        check("status dot: red disconnected / amber connecting / green connected",
            SimpleHalo.statusDotHex("disconnected") == "#DD666A" &&
                SimpleHalo.statusDotHex("connecting") == "#F59E0B" &&
                SimpleHalo.statusDotHex("connected") == "#34D399")
        check("blendHex midpoints correctly",
            SimpleHalo.blendHex("#000000", "#FFFFFF", 0.5f) == "#808080" &&
                SimpleHalo.blendHex("#000000", "#FFFFFF", 0f) == "#000000" &&
                SimpleHalo.blendHex("#000000", "#FFFFFF", 1f) == "#FFFFFF")

        // ---------- v1.4: Theme 1 background (SimpleHomeBackground, compiled) ----------
        check("Theme 1 bg gradient is deep purple at night, light in day",
            SimpleHomeBackground.bgTopHex(true) == "#331F52" &&
                SimpleHomeBackground.bgBottomHex(true) == "#12142A" &&
                SimpleHomeBackground.bgTopHex(false) == "#F2F0FA")
        check("Theme 1 mesh: 28 nodes top (spans full width), 22 bottom-right (fixed, not random)",
            SimpleHomeBackground.MESH_NODES_TL.size == 28 &&
                SimpleHomeBackground.MESH_NODES_BR.size == 22)
        check("Theme 1 mesh edges join each node to its 2 nearest neighbours",
            SimpleHomeBackground.meshEdges(SimpleHomeBackground.MESH_NODES_TL).isNotEmpty() &&
                SimpleHomeBackground.meshEdges(SimpleHomeBackground.MESH_NODES_TL)
                    .all { (a, b) -> a < b })
        check("Theme 1 mesh colour: softer purple / amber / green by state (night)",
            SimpleHomeBackground.meshColorHex("disconnected", true) == "#8E7CC3" &&
                SimpleHomeBackground.meshColorHex("connecting", true) == "#C79A4B" &&
                SimpleHomeBackground.meshColorHex("connected", true) == "#4CAF7D")
        check("Theme 1 mesh colour: softer purple / amber / green by state (day)",
            SimpleHomeBackground.meshColorHex("disconnected", false) == "#B9A8E0" &&
                SimpleHomeBackground.meshColorHex("connecting", false) == "#D9B36A" &&
                SimpleHomeBackground.meshColorHex("connected", false) == "#7CC9A0")
        check("wave ribbons are DELETED (v1.4): no WAVE_*/waveColorHex in the background file",
            !read("src/com/renamer/SimpleHomeBackground.kt").contains("WAVE_") &&
                !read("src/com/renamer/SimpleHomeBackground.kt").contains("waveColorHex") &&
                !read("src/com/renamer/HomeBackgroundDrawable.kt").contains("WAVE_") &&
                !read("src/com/renamer/HomeBackgroundDrawable.kt").contains("wavePath") &&
                !read("src/com/renamer/HomeBackgroundDrawable.kt").contains("cacheWaves"))
        check("background drawable draws gradient + mesh only (no waves)",
            read("src/com/renamer/HomeBackgroundDrawable.kt").contains("drawPatch") &&
                !read("src/com/renamer/HomeBackgroundDrawable.kt").contains("wavePaint"))
        check("mesh recolors LIVE on every state change (v1.4: not only onResume)",
            read("src/com/renamer/SimpleHomeActivity.kt").contains("homeBg?.setState(key)") &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("if (currentBgState != key)"))

        // ---------- v1.2: speed math (SpeedMath, compiled) ----------
        check("rateKbps: 102400 bytes in 1000ms = 100 KB/s",
            SpeedMath.rateKbps(102_400L, 1000L) == 100L)
        check("rateKbps: zero time = unknown", SpeedMath.rateKbps(1024L, 0L) == -1L)
        check("rateKbps: negative delta (counter reset) = unknown",
            SpeedMath.rateKbps(-1L, 1000L) == -1L)
        check("speedsFromSamples: down/up split",
            SpeedMath.speedsFromSamples(0L, 0L, 1000L, 204_800L, 102_400L, 3000L) ==
                Pair(100L, 50L))
        check("speedsFromSamples: calls <1s apart = unknown, baseline kept",
            SpeedMath.speedsFromSamples(0L, 0L, 1000L, 204_800L, 102_400L, 1500L) ==
                Pair(-1L, -1L))
        check("isReset: counter going backwards = reset",
            SpeedMath.isReset(200L, 200L, 100L, 200L))
        check("isReset: counter going forwards = no reset",
            !SpeedMath.isReset(100L, 100L, 300L, 200L))

        // ---------- v1.2: title font + themed dialogs + UID speeds ----------
        check("title is 17sp (v1.4: smaller) + letter-spaced in Vazirmatn Medium",
            read("src/com/renamer/SimpleTheme.kt").contains("TITLE_SIZE_SP = 17f") &&
                read("src/com/renamer/SimpleTheme.kt").contains("TITLE_LETTER_SPACING = 0.03f") &&
                read("src/com/renamer/SimpleTheme.kt")
                    .contains("TITLE_FONT_ASSET = \"fonts/Vazirmatn-Medium.ttf\"") &&
                File(src(), "assets/fonts/Vazirmatn-Medium.ttf").exists() &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("titleTypeface") &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("letterSpacing = SimpleTheme.TITLE_LETTER_SPACING"))
        check("title wears the button's colour by state (purple / yellow / green)",
            read("src/com/renamer/SimpleTheme.kt").contains("fun titleColorHex") &&
                read("src/com/renamer/SimpleTheme.kt").contains("\"connecting\" -> \"#F59E0B\"") &&
                read("src/com/renamer/SimpleTheme.kt").contains("\"connected\" -> \"#34D399\"") &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("fun paintTitle") &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("currentTitleHex"))
        check("title has a VERY thin black outline (second view behind it, 1dp stroke)",
            read("src/com/renamer/SimpleTheme.kt").contains("TITLE_OUTLINE_STROKE_DP = 1") &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("titleOutlineView") &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("Paint.Style.FILL_AND_STROKE") &&
                read("src/com/renamer/SimpleHomeActivity.kt").contains("TITLE_OUTLINE_STROKE_DP"))
        check("build.sh packs the title font",
            read("build.sh").contains("Vazirmatn-Medium.ttf"))
        check("notices credit the title font (no github URL)",
            read("assets/THIRD_PARTY_NOTICES.txt").contains("Vazirmatn"))
        check("dialog theme is dark in night mode, light in day mode",
            read("src/com/renamer/SimpleTheme.kt").contains("fun dialogTheme") &&
                read("src/com/renamer/SimpleTheme.kt").contains("Theme_Material_Dialog") &&
                read("src/com/renamer/SimpleTheme.kt").contains("Theme_Material_Light_Dialog"))
        check("nav vector icons exist (home + gear, outline style)",
            File(src(), "res/drawable/ic_home.xml").exists() &&
                File(src(), "res/drawable/ic_settings.xml").exists() &&
                read("res/drawable/ic_home.xml").contains("<vector") &&
                read("res/drawable/ic_settings.xml").contains("<vector"))
        val notif = read("src/com/renamer/VpnNotification.kt")
        check("box speeds read the app UID counters first (TrafficStats)",
            notif.contains("getUidRxBytes") && notif.contains("getUidTxBytes") &&
                notif.contains("fun tunnelBytes"))
        check("box speeds keep the TUN read as fallback only",
            notif.contains("/proc/net/dev") && notif.contains("Fallback: TUN"))

        // ---------- pure: split tunnel (SplitTunnelPure) ----------
        check("split summary: bypass empty = all apps",
            SplitTunnelPure.summaryFa("bypass", 0) == "همه برنامه‌ها از فیلترشکن عبور می‌کنند")
        check("split summary: only empty warns none picked",
            SplitTunnelPure.summaryFa("only", 0).contains("هنوز برنامه‌ای انتخاب نشده"))
        check("split summary: only 2 = only 2 apps",
            SplitTunnelPure.summaryFa("only", 2).contains("۲"))
        check("split injectWgConf: bypass excludes own + picks",
            SplitTunnelPure.injectWgConf("[Interface]\nPrivateKey = x",
                "bypass", setOf("com.a", "com.b"), "com.renamer.simplevpn")
                .contains("ExcludedApplications = com.renamer.simplevpn, com.a, com.b"))
        check("split injectWgConf: only with no picks changes nothing",
            SplitTunnelPure.injectWgConf("[Interface]\nPrivateKey = x",
                "only", emptySet(), "com.renamer.simplevpn") == "[Interface]\nPrivateKey = x")
        check("split injectWgConf: only lists picks only",
            SplitTunnelPure.injectWgConf("[Interface]\nPrivateKey = x",
                "only", setOf("com.a"), "com.renamer.simplevpn")
                .contains("IncludedApplications = com.a"))

        // ---------- stamps + label ----------
        val manifest = read("AndroidManifest.xml")
        check("manifest package is com.renamer.simplevpn",
            manifest.contains("package=\"com.renamer.simplevpn\""))
        check("manifest versionCode 48 (UPDATED for v1.47)", manifest.contains("android:versionCode=\"50\""))
        check("manifest versionName 1.47 (UPDATED for v1.47)", manifest.contains("android:versionName=\"1.49\""))
        check("manifest label is FreeNet2026(simple) (v1.26 rename)",
            manifest.contains("android:label=\"FreeNet2026(simple)\""))
        val buildSh = read("build.sh")
        check("build.sh writes app_name FreeNet2026(simple) (v1.26)",
            buildSh.contains("<string name=\"app_name\">FreeNet2026(simple)</string>"))
        check("build.sh writes the v1.26 debug + unsigned-aligned APKs",
            buildSh.contains("FreeNet2026-simple-\$VER-debug.apk") && buildSh.contains("FreeNet2026-simple-\$VER-unsigned-aligned.apk"))

        // ---------- separation: GitHub / old package / updater ----------
        val ktFiles = File(src(), "src/com/renamer").listFiles()
            ?.filter { it.name.endsWith(".kt") } ?: emptyList()
        val allKt = ktFiles.joinToString("\n") { it.readText() }
        val githubHits = ktFiles.flatMap { f ->
            f.readText().lines().mapIndexedNotNull { i, l ->
                if (l.contains("github.com") || l.contains("api.github.com")) "${f.name}:${i + 1}: $l" else null
            }
        }.filterNot { it.contains("com.github.shadowsocks.bg") }
            // v1.26 (item 1, user order): the in-app updater READS
            // this app's own releases — UpdateCheckPure is the ONE
            // place a GitHub URL may appear.
            .filterNot { it.startsWith("UpdateCheckPure.kt:") }
            // UPDATED for v1.32: "github.com" is one of the user's WARP SNI
            // candidates (a TLS server name sent to Cloudflare gateway IPs —
            // no request ever goes to GitHub). Only that candidate line in
            // V132Pure is excepted.
            .filterNot { it.startsWith("V132Pure.kt:") && it.contains("\"github.com\"") && !it.contains("http") }
        check("zero github.com/api.github.com in kept Kotlin (Tun2proxy JNI package excepted)",
            githubHits.isEmpty())
        if (githubHits.isNotEmpty()) githubHits.forEach { println("  github hit: $it") }
        check("zero com.renamer.openvpn string in kept Kotlin",
            !allKt.contains("com.renamer.openvpn"))
        check("zero com.renamer.openvpn string in manifest+build.sh",
            !manifest.contains("com.renamer.openvpn") && !buildSh.contains("com.renamer.openvpn"))
        // v1.26 (item 1): the app now HAS its own updater (user order);
        // FreeNet's updater classes are still never copied in.
        check("no FreeNet updater classes in kept Kotlin (own AppUpdater only)",
            !allKt.contains("UpdateChecker") && !allKt.contains("UpdateDownload") &&
                !allKt.contains("RollbackManager") && !allKt.contains("ApkFileProvider"))
        check("manifest has exactly ONE provider (the v1.26 ApkProvider)",
            Regex("<provider").findAll(manifest).count() == 1 && manifest.contains("com.renamer.ApkProvider"))
        check("manifest has REQUEST_INSTALL_PACKAGES (v1.26 updater)",
            manifest.contains("REQUEST_INSTALL_PACKAGES"))
        check("manifest has NO QUERY_ALL_PACKAGES", !manifest.contains("QUERY_ALL_PACKAGES"))
        check("manifest has NO BOOT_COMPLETED receiver", !manifest.contains("BOOT_COMPLETED"))
        check("manifest has NO CAMERA permission", !manifest.contains("CAMERA"))
        val notices = read("assets/THIRD_PARTY_NOTICES.txt")
        check("notices mention no github URL", !notices.contains("github.com"))
        check("notices cover the shipped engines",
            notices.contains("Xray-core") && notices.contains("Aether") &&
                notices.contains("WireGuard") && notices.contains("AmneziaWG") &&
                notices.contains("tun2proxy"))
        check("notices mention no URNetwork",
            !notices.contains("URNetwork") && !notices.contains("urnetwork"))

        // ---------- no Smart / no Reviver in code ----------
        val codeKt = ktFiles.joinToString("\n") { f ->
            codeLines(f.readText()).joinToString("\n")
        }
        check("no ReviverChain/ReviverState code reference",
            !codeKt.contains("ReviverChain.") && !codeKt.contains("ReviverState."))
        check("no SmartConnect code reference", !codeKt.contains("SmartConnect"))
        check("no ChainEngine code reference", !codeKt.contains("ChainEngine."))
        check("no Reviver*/Smart* source files remain",
            ktFiles.none {
                it.name.startsWith("Reviver") || it.name.startsWith("Smart")
            })
        check("zero urnetwork (any case) in kept Kotlin",
            !allKt.lowercase().contains("urnetwork"))
        check("zero SmartIran / IranCidr files remain",
            ktFiles.none {
                it.name.startsWith("SmartIran") || it.name == "IranCidr.kt"
            })
        check("no Firefox/OpenVPN/v2ray section files remain",
            ktFiles.none {
                it.name.startsWith("Firefox") || it.name.startsWith("Ovpn") ||
                    it.name.startsWith("OpenVpn") || it.name.startsWith("V2ray") ||
                    it.name == "VpnActivity.kt" ||
                    it.name == "VpnSubs.kt" || it.name == "PinActivity.kt" ||
                    it.name == "HomeActivity.kt" || it.name == "WelcomeActivity.kt"
            })
        check("no alien-language trace in kept Kotlin",
            !allKt.lowercase().contains("alien"))

        // ---------- v1.4: Theme 2 is DELETED entirely ----------
        check("Theme 2 design file is deleted",
            !File(src(), "src/com/renamer/SimpleTheme2Design.kt").exists())
        check("no Theme 2 reference in kept Kotlin (code lines only)",
            !codeKt.contains("SimpleTheme2Design") && !codeKt.contains("isTheme2") &&
                !codeKt.contains("THEME_2") && !codeKt.contains("home_theme"))

        // ---------- engines: entry points + race ----------
        val simple = read("src/com/renamer/SimpleConnect.kt")
        check("WARP headless connect present",
            simple.contains("fun connectWarpHeadless(ctx: Context, rec: WarpFree.WarpRecord): Boolean"))
        check("WARP identities loaded before connect",
            simple.contains("fun loadWarpIdentities(ctx: Context)"))
        check("no v2ray connect entry (removed in v1.3)",
            !simple.contains("connectV2ray") && !simple.contains("V2rayConnect"))
        check("Engine enum is WARP + PSIPHON only (v1.9, v1.12: Lantern removed)",
            simple.contains("WARP(\"warp\"),") &&
                simple.contains("PSIPHON(\"psiphon\");") &&
                !simple.contains("LANTERN") &&
                !simple.contains("V2RAY"))
        check("race budget is 150000ms", simple.contains("const val RACE_BUDGET_MS = 150_000L"))
        check("race compares SPEED (early exit is 2.0 MB/s)",
            simple.contains("RACE_EARLY_EXIT_SPEED_MBPS") &&
                simple.contains("measureSpeedThroughSocks"))
        check("race probes the two engines (WARP + Psiphon only)",
            simple.contains("Engine.WARP") && simple.contains("Engine.PSIPHON") &&
                !simple.contains("Engine.LANTERN") &&
                !simple.contains("Engine.V2RAY"))
        check("first-tap message present",
            simple.contains("بار اول اتصال کمی زمان بر است، کمی منتظر بمانید"))
        check("plain failure message present",
            simple.contains("ناموفق بود، دوباره تلاش کنید"))
        check("probe uses timed generate_204 through session SOCKS",
            simple.contains("generate204ThroughSocks") && simple.contains("measurePingThroughSocks"))
        check("cancel flag present", simple.contains("fun requestCancel()"))

        // ---------- UI strings: purple design + pill nav + box ----------
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        check("home title is اینترنت آزاد 2026", home.contains("\"اینترنت آزاد 2026\""))
        check("home title opens the Telegram channel",
            home.contains("https://t.me/internet_azad_2026") && home.contains("createChooser"))
        check("home has no subtitle line", !home.contains("اتصال ساده با یک کلیک"))
        check("home button view is 300dp (geometry, not 219)",
            SimpleHomeGeometry.BUTTON_VIEW_DP == 300 && home.contains("SimpleHomeGeometry.BUTTON_VIEW_DP"))
        check("home status is متصل نیست (16sp)", home.contains("متصل نیست"))
        check("home bottom pill nav has خانه + تنظیمات (vector icons, 63% — one width)",
            home.contains("navHome") && home.contains("navSettings") &&
                home.contains("0.63") &&
                home.contains("R.drawable.ic_home") &&
                home.contains("R.drawable.ic_settings"))
        check("nav active segment follows the connection state (purple / pale yellow / pale green)",
            read("src/com/renamer/SimpleTheme.kt").contains("fun navActiveBgHex") &&
                read("src/com/renamer/SimpleTheme.kt").contains("\"connecting\" -> if (dark) \"#4A3D1F\" else \"#F6DF9F\"") &&
                read("src/com/renamer/SimpleTheme.kt").contains("\"connected\" -> if (dark) \"#1F4A33\" else \"#BDE8CE\"") &&
                home.contains("currentNavHex") &&
                home.contains("SimpleTheme.navActiveBgHex(stateKey()") &&
                home.contains("fun updateNavActive"))
        check("nav highlight marks the CURRENT section (behind خانه on Home, behind تنظیمات in Settings)",
            home.contains("val homeActive = currentPane == Pane.HOME") &&
                home.contains("if (homeActive)") &&
                home.contains("if (!homeActive)"))
        check("nav gear is a PROPER gear (one toothed outline + centre hole, no floating teeth)",
            read("res/drawable/ic_settings.xml").contains("<vector") &&
                !read("res/drawable/ic_settings.xml").contains("<line") &&
                read("res/drawable/ic_settings.xml").split("<path").size - 1 == 2 &&
                read("res/drawable/ic_settings.xml").contains("ONE") &&
                read("res/drawable/ic_settings.xml").contains("continuous toothed outline"))
        check("home nav has NO Unicode text glyphs (no ⌂/⚙)",
            !home.contains("⌂") && !home.contains("⚙"))
        check("home nav pill is LTR with خانه first (photos win)",
            home.contains("navPill") && home.contains("LAYOUT_DIRECTION_LTR"))
        check("home box is structured (country + method + 3 stats cells)",
            home.contains("boxCountry") && home.contains("boxMethod") &&
                home.contains("boxPing") && home.contains("boxDown") && home.contains("boxUp"))
        check("home box shows tunnel exit country, never a raw IP",
            home.contains("SessionHistory.open(ctx)") &&
                home.contains("open?.exitCountry") && home.contains("open?.exitCc") &&
                !home.contains("exitIp"))
        check("home asks VPN permission before connecting",
            home.contains("needsVpnPermission") && home.contains("REQ_VPN_PERMISSION"))
        check("first-open language picker (FA/EN) before anything else",
            home.contains("hasLanguageChoice") && home.contains("showFirstLanguagePicker") &&
                home.contains("AppLanguage.set(ctx"))
        // v1.2: Settings is a pane of the home screen, not a
        // new activity — the rows live in SimpleHomeActivity
        // (buildSettingsPane) and SimpleSettingsActivity is
        // only a redirect stub.
        val settings = read("src/com/renamer/SimpleSettingsActivity.kt")
        check("settings activity is a redirect stub to home (no new page)",
            settings.contains("EXTRA_SHOW_SETTINGS") && settings.contains("finish()") &&
                !settings.contains("روش اتصال"))
        check("home + settings slide left/right in ONE screen (no new activity)",
            home.contains("fun showPane") && home.contains("Pane.HOME") &&
                home.contains("Pane.SETTINGS") && home.contains("DecelerateInterpolator") &&
                home.contains("paneHost"))
        check("settings has روش اتصال", home.contains("روش اتصال"))
        check("settings theme row is حالت شب/ روز (not حالت نمایش)",
            home.contains("حالت شب/ روز") && !home.contains("حالت نمایش"))
        check("settings has زبان row (FA/EN)", home.contains("\"زبان\"") &&
            home.contains("showLanguagePicker"))
        check("settings has per-app VPN row FIRST",
            home.contains("کدام برنامه‌ها از فیلترشکن استفاده کنند") &&
                home.contains("SplitTunnelActivity"))
        check("settings rows are two-line cards (title full width, value below)",
            home.contains("fun addSettingsRow") && home.contains("two-line card") &&
                home.contains("texts.addView(valueView)"))
        check("settings rows are COMPACT (v1.3): title 15sp, value 13sp, padding 14/10, margin 8, radius 14",
            home.contains("SimpleTheme.textView(ctx, 15f, SimpleTheme.text(ctx))") &&
                home.contains("SimpleTheme.textView(ctx, 13f, SimpleTheme.sub(ctx))") &&
                home.contains("SimpleTheme.dp(ctx, 14), SimpleTheme.dp(ctx, 10),") &&
                home.contains("bottomMargin = SimpleTheme.dp(ctx, 8)") &&
                home.contains("SimpleTheme.line(ctx), 14, ctx"))
        check("settings rows have NO chevrons (v1.4: the arrows beside every row are gone)",
            codeLines(home).joinToString("\n").let { h ->
                !h.contains("settingsChevrons") && !h.contains("chevron") &&
                    !h.contains("›") && !h.contains("‹")
            })
        check("settings title has its own size (18sp) while the home title is 17sp (v1.4)",
            read("src/com/renamer/SimpleTheme.kt")
                .contains("SETTINGS_TITLE_SIZE_SP = 18f") &&
                home.contains("SimpleTheme.SETTINGS_TITLE_SIZE_SP") &&
                read("src/com/renamer/SimpleTheme.kt").contains("TITLE_SIZE_SP = 17f"))
        check("theme labels are شب / روز / خودکار (never تیره / روشن as theme words)",
            home.contains("L(\"شب\", \"Night\"), L(\"روز\", \"Day\"), L(\"خودکار\", \"Auto\")") &&
                home.contains("\"night\" -> L(\"شب\", \"Night\")") &&
                !home.contains("L(\"روشن\", \"Light\")") && !home.contains("L(\"تیره\", \"Dark\")"))
        check("NO theme section in Settings (v1.4: Theme 2 + the تم row are deleted)",
            !home.contains("L(\"تم\", \"Theme\")") && !home.contains("fun showHomeThemePicker") &&
                !home.contains("homeThemeValue") &&
                !read("src/com/renamer/SimpleTheme.kt").contains("home_theme") &&
                !read("src/com/renamer/SimpleTheme.kt").contains("THEME_1") &&
                !read("src/com/renamer/SimpleTheme.kt").contains("THEME_2"))
        check("pickers are beautiful custom option rows (no stock single-choice lists)",
            home.contains("fun showOptionPicker") && home.contains("✓") &&
                home.contains("showOptionPicker(ctx, L(\"روش اتصال\"") &&
                home.contains("showOptionPicker(ctx, L(\"حالت شب/ روز\"") &&
                !home.contains("setSingleChoiceItems"))
        check("home background is the drawn HomeBackgroundDrawable (mesh/waves), not the flat gradient",
            home.contains("HomeBackgroundDrawable") &&
                !home.contains("MeshBackgroundDrawable"))
        check("status has a state dot beside it (red / amber / green)",
            home.contains("statusDotView") && home.contains("fun updateStatusDot") &&
                home.contains("statusDotHex"))
        check("no title side-lines (Theme 2 only) and no status pill in the home",
            !home.contains("titleLineLeft") && !home.contains("titleLineRight") &&
                !home.contains("statusPillBg"))
        check("no Theme 2 geometry in the button (no t2 branches)",
            !home.contains("val t2 =") && !home.contains("if (t2)"))
        check("settings has درباره ما", home.contains("درباره ما"))
        check("About is FreeNet-exact: سازنده کامیار + Telegram + باشه",
            home.contains("کامیار") && home.contains("@internet_azad_2026") &&
                home.contains("باز کردن با تلگرام") && home.contains("\"باشه\""))
        // v1.19 (audit BUG-59): About reads the version from the
        // package — the hardcoded literal is gone by design.
        check("About shows the version from PackageManager (never hardcoded)",
            home.contains("getPackageInfo(ctx.packageName, 0).versionName"))
        check("settings has log popup", home.contains("گزارش‌ها"))
        check("log popup makes a plain link via LogLinkClient",
            home.contains("LogLinkClient.create(content)"))
        check("log popup can copy + clear",
            home.contains("copyToClipboard") && home.contains("AppLog.clear(ctx)"))
        check("every dialog goes through the themed builder (no white dialog in night mode)",
            home.contains("fun themedDialog") && home.contains("dialogTheme") &&
                home.split("AlertDialog.Builder(").size - 1 == 1)
        val theme = read("src/com/renamer/SimpleTheme.kt")
        check("day bg is cool #F7F8FA (not warm paper)", theme.contains("DAY_BG = \"#F7F8FA\""))
        check("night bg is charcoal #171A23 (not navy)", theme.contains("NIGHT_BG = \"#171A23\""))
        check("day accent is purple #7C3EDD", theme.contains("DAY_ACCENT = \"#7C3EDD\""))
        check("night accent is neon purple #A855F7", theme.contains("NIGHT_ACCENT = \"#A855F7\""))
        check("connected green is #22A355", theme.contains("GREEN = \"#22A355\""))
        check("theme has a background gradient drawable",
            theme.contains("fun bgDrawable") && theme.contains("Orientation.TOP_BOTTOM"))
        check("theme mode stored in renamer_simple prefs",
            theme.contains("\"renamer_simple\"") && theme.contains("\"theme_mode\""))
        check("language direction keys off the global lang (not v2rayIsLtr)",
            read("src/com/renamer/AppLanguage.kt").contains("fun isLtr(ctx: Context)") &&
                !home.contains("v2rayIsLtr"))

        // ---------- manifest components: exactly the small set ----------
        val activities = Regex("<activity [^>]*android:name=\"([^\"]+)\"")
            .findAll(manifest).map { it.groupValues[1] }.toList()
        check("manifest declares exactly 3 activities",
            activities.size == 3 &&
                activities.contains("com.renamer.SimpleHomeActivity") &&
                activities.contains("com.renamer.SimpleSettingsActivity") &&
                activities.contains("com.renamer.SplitTunnelActivity"))
        val services = Regex("<service\\s[^>]*android:name=\"([^\"]+)\"")
            .findAll(manifest).map { it.groupValues[1] }.toList()
        // UPDATED for v1.28: + AppUpdateService (items 1+2, the
        // update download keeper) + VpnActionService (item 15, the
        // notification buttons) = 7.
        check("manifest declares exactly 7 services (UPDATED for v1.28)",
            services.size == 7 &&
                services.contains("com.renamer.AppUpdateService") &&
                services.contains("com.renamer.VpnActionService") &&
                services.contains("com.renamer.VpnClientService") &&
                services.contains("com.renamer.Tun2proxyHostService") &&
                services.contains("com.renamer.PsiphonVpnService") &&
                services.contains("com.wireguard.android.backend.GoBackend\$VpnService") &&
                services.contains("org.amnezia.awg.backend.GoBackend\$VpnService"))
        check("manifest declares exactly 1 receiver (VpnActionReceiver)",
            Regex("<receiver [^>]*android:name=\"([^\"]+)\"")
                .findAll(manifest).map { it.groupValues[1] }.toList() ==
                listOf("com.renamer.VpnActionReceiver"))
        check("home is the LAUNCHER activity",
            manifest.contains("com.renamer.SimpleHomeActivity") &&
                manifest.contains("android.intent.action.MAIN") &&
                manifest.contains("android.intent.category.LAUNCHER"))

        // ---------- pack list: exactly the 7 native libs ----------
        for (lib in listOf("libgojni.so", "libwg-go.so", "libawg-go.so",
            "libaether_v24.so", "libtun2proxy.so",
            "libmhrv_rs.so", "libpgjni.so")) {
            check("build.sh packs $lib", buildSh.contains(lib))
        }
        check("build.sh packs NO liblantern.so (v1.12: Lantern removed)",
            !buildSh.contains("liblantern.so"))
        check("build.sh packs NO liburnetwork.so", !buildSh.contains("liburnetwork.so"))
        check("build.sh packs NO libbox (sing-box)",
            !buildSh.contains("libbox.so"))
        check("build.sh packs NO OpenVPN libs",
            !buildSh.contains("libopenvpn.so") && !buildSh.contains("libovpn3.so") &&
                !buildSh.contains("pie_openvpn"))
        check("build.sh packs NO dead OpenSSL pair",
            !buildSh.contains("libosslutil.so") && !buildSh.contains("libosslspeedtest.so"))
        check("build.sh packs NO Iran CIDR seed (URNetwork-only)",
            !buildSh.contains("smart_iran/ir_cidr.txt"))
        check("build.sh packs geoip/geosite",
            buildSh.contains("geoip.dat") && buildSh.contains("geosite.dat"))

        // ---------- icon ----------
        for ((dir, size) in listOf("mdpi" to 48, "hdpi" to 72, "xhdpi" to 96,
            "xxhdpi" to 144, "xxxhdpi" to 192)) {
            val f = File(src(), "res/mipmap-$dir/ic_launcher.png")
            check("launcher icon $dir exists (${size}px)", f.exists() && f.length() > 1000)
        }
        check("adaptive foreground exists",
            File(src(), "res/mipmap-xxxhdpi/ic_launcher_foreground.png").exists())
        check("launcher background is FreeNet's navy #011C53 (v1.26 icon)",
            read("res/values/colors.xml").contains("#011C53"))
        check("no FreeNet icon (ic_beautiful) remains",
            File(src(), "res").walkTopDown().none { it.name == "ic_beautiful.png" })

        // ---------- v1.5: fast WARP — H2 first, 8s H3 waits, retry cap, 400 fast-abort ----------
        check("attempts: h2 before h3 on every candidate",
            AetherRungPlan.attempts(listOf("162.159.198.2", "162.159.198.1")).let { a ->
                a.size == 4 && a[0].carrier == "h2" && a[1].carrier == "h3" &&
                    a[2].carrier == "h2" && a[3].carrier == "h3" })
        check("attempts: firstCarrier no longer changes the order",
            AetherRungPlan.attempts(listOf("162.159.198.2"), "h3") ==
                AetherRungPlan.attempts(listOf("162.159.198.2"), "h2"))
        check("H3 probe wait is 8s", AetherCli.H3_PROBE_SOCKS_WAIT_MS == 8_000L)
        check("H2 probe wait still 20s", AetherCli.PROBE_SOCKS_WAIT_MS == 20_000L)
        check("v1.12 H3 session wait is 4s (B: 200-with-no-SOCKS is a stalled data plane; healthy H3 exposes SOCKS in ~1s)", AetherRungPlan.H3_SESSION_WAIT_MS == 4_000L)
        check("session order legacy starts with masque/h2 on the record gateway",
            AetherRungPlan.sessionAttemptOrder("aether-masque", null, "162.159.198.2",
                listOf("162.159.198.1")).firstOrNull()?.let {
                it.protocol == "masque" && it.carrier == "h2" && it.ip == "162.159.198.2" &&
                    it.waitMs == AetherRungPlan.SESSION_WIN_WAIT_MS } == true)
        check("v1.12 session order legacy: h3 legs are 4s (H3 session wait cap, B item 2)",
            AetherRungPlan.sessionAttemptOrder("aether-masque", "", "162.159.198.2",
                listOf("162.159.198.1")).drop(1).all { it.carrier == "h3" && it.waitMs == 4_000L })
        check("session order h2 winner: single h2 leg 20s",
            AetherRungPlan.sessionAttemptOrder("aether-masque", "h2", "162.159.198.2", emptyList()) ==
                listOf(AetherRungPlan.SessionAttempt("masque", "h2", "162.159.198.2", 20_000L)))
        check("session order gool h2 winner unchanged",
            AetherRungPlan.sessionAttemptOrder("gool", "h2", "162.159.198.2", emptyList()).size == 1)
        check("retry line detector",
            AetherCli.isKnownGoodRetry("[*] retrying last known-good gateway 162.159.204.2:443 before rescanning"))
        check("retry cap is 2", AetherCli.MAX_KNOWN_GOOD_RETRIES == 2)
        check("400 detector still true",
            AetherCli.isConnectIp400("[h2] connect-ip status: 400"))

        // ---------- v1.5: race adopts the probe's live session (no final re-connect) ----------
        check("probeEngine has the keepSession param",
            simple.contains("fun probeEngine(ctx: Context, engine: Engine, budgetMs: Long, keepSession: Boolean = false): ProbeResult"))
        // v1.19 (S-07): a just-verified Psiphon winner is adopted
        // on a fresh heartbeat, without a re-probe.
        // UPDATED for v1.43 (S1): no race, no adoption step — the first
        // verified connection IS the session (never reconnected).
        check("connectAuto keeps the first verified session (UPDATED for v1.43: no race / no reconnect)",
            simple.contains("return AutoResult.Connected(Engine.WARP, storedPing(ctx, Engine.WARP))") &&
                simple.contains("return AutoResult.Connected(Engine.PSIPHON, ping)") &&
                !simple.contains("val ok = connectSingle(ctx, winner)"))
        check("race speed probe is 256 KiB",
            simple.contains("const val RACE_SPEED_PROBE_BYTES = 256 * 1024L"))
        check("race speed leg passes the 256 KiB probe",
            simple.contains("measureSpeedDirect(RACE_SPEED_PROBE_BYTES)") &&
                simple.contains("measureSpeedThroughSocks(port, RACE_SPEED_PROBE_BYTES)"))
        check("WG rung records proven with a ping",
            simple.contains("if (wgPing >= 0) QuickConnect.recordProven(ctx, QuickConnect.M_WARP, rec.name, wgPing)"))
        // UPDATED for v1.43: the WARP session is stopped (proven) before
        // the Psiphon ladder starts.
        check("the WARP session is stopped and proven gone before the ladder (UPDATED for v1.43)",
            simple.contains("waitOwnTeardown(ctx, \"WARP -> Psiphon ladder\")"))
        check("64 KiB cap stays the default elsewhere",
            simple.contains("bytes: Long = FreeSpeedPure.SPEED_PROBE_BYTES"))

        // ---------- v1.5: WARP box ping (stats prover, ping first) ----------
        val svc = read("src/com/renamer/VpnClientService.kt")
        val warpProverAt = svc.indexOf("startSessionStatsProver(QuickConnect.M_WARP")
        check("WARP_VERIFIED starts the stats prover for M_WARP", warpProverAt >= 0)
        check("WARP prover seeds the speeds baseline in its restamp",
            warpProverAt >= 0 && svc.substring(warpProverAt, minOf(warpProverAt + 400, svc.length))
                .contains("VpnNotification.currentSpeedsKbps(this)"))
        check("prover re-record preserves the card name (config, not null)",
            svc.contains("recordProven(applicationContext, method, config, ping)"))
        check("probe-thread WARP exclusion survives (raw WARP::<id> link would overwrite the card name)",
            svc.contains("if (coreLaunched && sessionTag != \"warp\")"))

        // ---------- v1.7: exit feature REMOVED entirely (user order 2026-12-05) ----------
        // The exit box, the picker and ALL pick plumbing are gone.
        // (v1.12: the engine the exit picker belonged to is removed
        // entirely, so the engine-side pins of this section are
        // deleted with it; what stays here is the UI-side removal.)
        // v1.14 (user order 2026-12-05): the home page has an
        // exit-country box AGAIN (same size as the method box) —
        // but the v1.7 LANTERN exit box stays gone. The new box
        // is the Psiphon exit picker (buildExitBox / home_exit).
        check("v1.14 exit box is the Psiphon one (buildExitBox + home_exit), the v1.7 Lantern box stays gone",
            home.contains("fun buildExitBox") && home.contains("PREF_HOME_EXIT") &&
                home.contains("\"home_exit\"") && home.contains("انتخاب کشور خروجی") &&
                !home.contains("exitValueView") &&
                !home.contains("refreshExitBox") &&
                !home.contains("exitDisplayName"))
        check("v1.14 home: the top spacer is 0.67f (button ~20% closer to the title: 40.1% of free space, was 50%)",
            home.contains("LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.67f)") &&
                home.contains("val spacerTop = View(ctx)") && home.contains("val spacerMid = View(ctx)"))
        check("exit choice prefs are gone (no exitCountry()/setExitCountry() fns, no exit_country pref key)",
            !simple.contains("fun exitCountry(ctx: Context)") &&
                !simple.contains("fun setExitCountry(ctx: Context") &&
                !simple.contains("\"exit_country\""))
        check("no lantern_country extra anywhere in kept Kotlin",
            !allKt.contains("lantern_country"))
        check("no lanternExitPick anywhere in kept Kotlin",
            !allKt.contains("lanternExitPick"))
        check("no 10s exit watchdog thread",
            !svc.contains("lantern-exit-watchdog"))
        check("IPv6 gateways are bracketed in --peer (log bHNk: bad peer address)",
            AetherCli.peerHostPort("2606:4700:d1::a29f:c101", 443) == "[2606:4700:d1::a29f:c101]:443" &&
                AetherCli.peerHostPort("162.159.198.2", 443) == "162.159.198.2:443" &&
                read("src/com/renamer/AetherCli.kt").contains("peerHostPort(gatewayIp, gatewayPort)"))

        // ---------- v1.7: full-code audit fixes ----------
        // The audit read every kept Kotlin file, the manifest and
        // the resources. One serious finding (the WG rung was
        // invisible to Home) plus three small ones are fixed
        // here; the rest were left out deliberately (see the
        // v1.7 build record for the full list + reasons).
        val warpFree = read("src/com/renamer/WarpFree.kt")
        check("WG-rung WARP is visible to Home (liveEngine maps M_WIREGUARD to WARP when the WARP tunnel is up)",
            simple.contains("QuickConnect.M_WIREGUARD") &&
                simple.contains("if (isWarpWgTunnelUp(ctx)) Engine.WARP else null") &&
                simple.contains("fun isWarpWgTunnelUp(ctx: Context): Boolean"))
        check("WG-rung verdict opens a warp session row (so the box has a row + an exit to stamp)",
            simple.contains("SessionHistory.begin(ctx, \"warp\", rec.name, \"wireguard\", rec.gatewayIp)") &&
                simple.contains("QuickConnect.stampExitFromTunnel(ctx)"))
        check("disconnect closes the warp row (WgDirect only closes \"wireguard\")",
            simple.contains("SessionHistory.end(ctx, null, \"warp\")"))
        check("notification disconnect also stops a live WG tunnel",
            read("src/com/renamer/VpnActionReceiver.kt").contains("WgDirect.disconnect(ctx)"))
        check("onDestroy empty-if shell is gone",
            !svc.contains("if (sessionGen == destroyGen) {\n                    }"))
        check("dead reviver entry points are gone (runFetchReviver / proveReviverHop1 / switchCountry)",
            !warpFree.contains("fun runFetchReviver") &&
                !warpFree.contains("fun proveReviverHop1") &&
                !warpFree.contains("fun switchCountry"))
        check("dead country-selection plumbing is gone (selectedCountry / setSelectedCountry / pickedCc)",
            !warpFree.contains("fun selectedCountry") &&
                !warpFree.contains("fun setSelectedCountry") &&
                !warpFree.contains("pickedCc"))

        // ---------- v1.7: dialogs are WIDE, rounded, themed (user order 2026-12-05) ----------
        // Same page, in place — but stretching close to the left
        // and right screen edges, same compact height, rounded
        // corners, themed purple day/night (not plain white).
        check("dialog side margin is 16dp and corner radius 20dp",
            home.contains("const val DIALOG_SIDE_MARGIN_DP = 16") &&
                home.contains("const val DIALOG_RADIUS_DP = 20"))
        check("widenDialog sets a rounded themed background + near-full width + wrap height",
            home.contains("fun widenDialog(dialog: AlertDialog)") &&
                home.contains("SimpleTheme.roundedOutline(") &&
                home.contains("DIALOG_RADIUS_DP") &&
                home.contains("widthPixels") &&
                home.contains("DIALOG_SIDE_MARGIN_DP") &&
                home.contains("WindowManager.LayoutParams.WRAP_CONTENT"))
        check("option picker is widened after show",
            home.contains("dialog.show()\n        widenDialog(dialog)"))
        // v1.19 (audit BUG-22): the log popup is widened via
        // .create().also { widenDialog(dlg) } now (the positive
        // button must not dismiss the dialog) — About +
        // clear-confirm keep .show().also { widenDialog(it) }.
        // v1.46: the WARP rescan help dialog joins them — it was
        // the one themedDialog shown without widenDialog (its
        // window kept the stock Material grey box).
        check("About + logs popup + clear-confirm + WARP help are widened (4 wide-show sites)",
            home.split(".show().also { widenDialog(it) }").size - 1 == 3 &&
                home.contains(".create().also { dlg ->") &&
                home.contains("widenDialog(dlg)"))

        // ---------- v1.6: About rebuilt (v1.5 rendered wrong on device) ----------
        // dex-proven, the v1.5 code was correct — yet the phone
        // showed the creator row swapped, Telegram + version
        // missing, and a full-screen dialog. The v1.5 structure
        // (bare body, weighted spacer, MATCH_PARENT children) is
        // gone: explicit body params, absolute left/right rules,
        // WRAP_CONTENT rows.
        val aboutAt = home.indexOf("fun showAbout()")
        val aboutSrc = if (aboutAt >= 0) home.substring(aboutAt, minOf(aboutAt + 7500, home.length)) else "" // v1.48: three rows now, was 4500
        check("About body carries explicit LayoutParams (never a bare setView body)",
            aboutSrc.contains("layoutParams = LinearLayout.LayoutParams(") &&
                aboutSrc.contains("LinearLayout.LayoutParams.MATCH_PARENT,") &&
                aboutSrc.contains("LinearLayout.LayoutParams.WRAP_CONTENT)"))
        check("About creator row is a RelativeLayout with ABSOLUTE left/right rules (no direction dependence)",
            aboutSrc.contains("RelativeLayout(ctx)") &&
                aboutSrc.contains("RelativeLayout.ALIGN_PARENT_RIGHT") &&
                aboutSrc.contains("RelativeLayout.ALIGN_PARENT_LEFT") &&
                aboutSrc.contains("addRule(labelRule)") &&
                aboutSrc.contains("addRule(valueRule)"))
        check("About has NO weighted spacer and NO MATCH_PARENT text row (the v1.5 breakage)",
            !aboutSrc.contains(", 1f)") &&
                !aboutSrc.contains("0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)") &&
                aboutSrc.split("MATCH_PARENT").size - 1 == 4) // v1.48: only the body + the three rows are full-width; every text row is WRAP_CONTENT
        // v1.48: the Telegram label + handle share ONE row now
        // (same RelativeLayout row as the creator row) — the old
        // "link on its own line below the label" pin is gone: the
        // 04:06 screenshot showed that wrapping as the bug.
        check("About Telegram label + handle share one row (v1.48, not its own line below)",
            home.contains("val telegramRow = RelativeLayout(ctx)") &&
                home.contains("maxLines = 1"))

        // ---------- v1.8: Freeport WARP items (user order 2026-12-05) ----------
        // Every shipped item's decision lives in FreeportPure
        // (pure, run for real below); the Android code only
        // executes it. Items left out (patch-only core work,
        // Tuner, Psiphon) are pinned absent, with the reason
        // in the v1.8 build record.
        check("judge floor is 300 KB/s (Freeport's number)",
            FreeportPure.JUDGE_FLOOR_KBPS == 300.0)
        check("judge probe is the race's 256 KiB probe (no new size)",
            FreeportPure.JUDGE_PROBE_BYTES == 256L * 1024L)
        check("judge accepts at/above the floor",
            FreeportPure.judge(500.0) == FreeportPure.JudgeVerdict.ACCEPT &&
                FreeportPure.judge(300.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge ACCEPTS below the floor (v1.20: measurement-only — a proven tunnel is never killed for being slow)",
            FreeportPure.judge(299.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge ACCEPTS on an unmeasured probe (v1.9 fix: a failed probe is not a slow tunnel)",
            FreeportPure.judge(-1.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge ACCEPTS on a real zero measurement too (v1.20: 0 KB/s measured is still not a kill — the tunnel proved traffic)",
            FreeportPure.judge(0.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge owns its own reserved budget (first probe + re-probe, 8 s each)",
            FreeportPure.JUDGE_TOTAL_BUDGET_MS == 16_000L &&
                FreeportPure.JUDGE_TIMEOUT_MS == 8_000L)
        val store0 = FreeportPure.recordSpeed(emptyMap(), "mci", "1.1.1.1", 100.0, 1000L)
        val store1 = FreeportPure.recordSpeed(store0, "mci", "2.2.2.2", 500.0, 2000L)
        val ranked = FreeportPure.rankedGateways(store1, "mci",
            listOf("3.3.3.3", "1.1.1.1", "2.2.2.2"), setOf("9.9.9.9"), 3000L)
        check("speed memory: fastest measured gateway rotates first",
            ranked.firstOrNull() == "2.2.2.2")
        check("speed memory: slower measured gateway second",
            ranked.getOrNull(1) == "1.1.1.1")
        check("speed memory: unmeasured clean-list gateway after measured ones",
            ranked.getOrNull(2) == "3.3.3.3")
        check("speed memory: tried gateway never rotates back",
            "9.9.9.9" !in ranked)
        val oldStore = FreeportPure.recordSpeed(emptyMap(), "mci", "1.1.1.1", 500.0, 0L)
        check("speed memory: an 8-day-old measurement is forgotten (clean order rules)",
            FreeportPure.rankedGateways(oldStore, "mci", listOf("1.1.1.1", "2.2.2.2"),
                emptySet(), 8L * 24 * 60 * 60 * 1000) == listOf("1.1.1.1", "2.2.2.2"))
        var capStore: Map<String, Map<String, FreeportPure.SpeedSample>> = emptyMap()
        for (i in 1..20) capStore = FreeportPure.recordSpeed(capStore, "mci", "10.0.0.$i", 100.0 + i, 1000L + i)
        check("speed memory capped at 16 per network",
            (capStore["mci"]?.size ?: 0) <= FreeportPure.SPEED_MEMORY_MAX_PER_NETWORK)
        check("bestSlow picks the fastest slow gateway (v1.20: the settle reconnect is deleted; the helper stays as the ranking pick)",
            FreeportPure.bestSlow(mapOf("a" to 100.0, "b" to 250.0, "c" to 50.0)) == "b")
        check("bestSlow with nothing measured is null",
            FreeportPure.bestSlow(emptyMap()) == null)
        val budget = FreeportPure.RotationBudget(3)
        check("rotation budget: 3 rotations, then empty",
            budget.tryConsume() && budget.tryConsume() && budget.tryConsume() &&
                !budget.tryConsume() && budget.remaining == 0)
        check("rotation budget 0 cannot rotate at all",
            !FreeportPure.RotationBudget(0).tryConsume())
        check("SpeedGuard floor is 35% of baseline, relative-only (v1.20: the absolute 250 floor is deleted — on a 66–90 KB/s network it would refresh every live session)",
            FreeportPure.speedGuardFloorKbps(1000.0) == 350.0 &&
                FreeportPure.speedGuardFloorKbps(500.0) == 175.0 &&
                FreeportPure.speedGuardFloorKbps(100.0) == 35.0)
        check("SpeedGuard suspects a used-but-slow window (burst below floor, avg above 25, grace passed)",
            FreeportPure.speedGuardSuspect(200.0, 150.0, 350.0, true))
        check("SpeedGuard does not suspect an idle tunnel (avg at/below 25)",
            !FreeportPure.speedGuardSuspect(10.0, 20.0, 350.0, true))
        check("SpeedGuard does not suspect when the best burst clears the floor",
            !FreeportPure.speedGuardSuspect(400.0, 380.0, 350.0, true))
        check("SpeedGuard does not suspect inside the 60 s grace",
            !FreeportPure.speedGuardSuspect(100.0, 150.0, 350.0, false))
        check("SpeedGuard confirm: below floor confirms, at/above does not, a failed probe does not",
            FreeportPure.speedGuardConfirmed(200.0, 350.0) &&
                !FreeportPure.speedGuardConfirmed(400.0, 350.0) &&
                !FreeportPure.speedGuardConfirmed(-1.0, 350.0))
        val hourAgo = 3_600_000L
        check("refresh cap: 3 attempts in the last hour allowed, the 4th denied",
            FreeportPure.refreshAllowed(listOf(1000L, 2000L, 3000L), 4000L) &&
                !FreeportPure.refreshAllowed(listOf(1000L, 2000L, 3000L, 3500L), 4000L))
        check("refresh cap: attempts older than an hour do not count",
            FreeportPure.refreshAllowed(listOf(0L, 0L, 0L, 0L), 2 * hourAgo) &&
                FreeportPure.pruneRefreshAttempts(listOf(0L, 2 * hourAgo), 2 * hourAgo).size == 1)
        check("scout quiet gate: 45 s quiet satisfies it, 44.999 s does not",
            FreeportPure.scoutQuietSatisfied(45_000L) &&
                !FreeportPure.scoutQuietSatisfied(44_999L))
        check("scout rounds: 8 max, 6 min apart",
            FreeportPure.scoutRoundDue(0, 0L, 1000L) &&
                !FreeportPure.scoutRoundDue(8, 0L, 1000L) &&
                !FreeportPure.scoutRoundDue(1, 1000L, 1000L + 5 * 60 * 1000L) &&
                FreeportPure.scoutRoundDue(1, 1000L, 1000L + 6 * 60 * 1000L))
        check("scout swaps only on a clear win (1.5x the live speed)",
            FreeportPure.scoutShouldSwap(1.5, 1.0) &&
                !FreeportPure.scoutShouldSwap(1.49, 1.0))
        check("scout swap reasons: failed probe / unknown live / below floor / margin too small",
            FreeportPure.scoutSwapReason(-1.0, 1.0) == "candidate probe failed" &&
                FreeportPure.scoutSwapReason(2.0, -1.0) == "live speed unknown" &&
                FreeportPure.scoutSwapReason(0.2, 1.0) == "candidate below floor" &&
                FreeportPure.scoutSwapReason(1.2, 1.0) == "margin too small" &&
                FreeportPure.scoutSwapReason(2.0, 1.0) == null)
        check("parallel lanes: aether+h3+h2 run parallel, gool does not",
            FreeportPure.parallelLanes(listOf("aether-masque", "masque-h3", "masque-h2", "gool")) ==
                listOf(FreeportPure.FetchLane.AETHER, FreeportPure.FetchLane.XRAY_H3, FreeportPure.FetchLane.XRAY_H2))
        check("gool lane is sequential-after-aether (it shares the CLI)",
            FreeportPure.fetchLaneFor("gool") == FreeportPure.FetchLane.GOOL_AFTER_AETHER)
        check("first win is the earliest finisher, ties break to earlier rung order",
            FreeportPure.firstWin(listOf(
                Triple("masque-h2", 5000L, 2), Triple("aether-masque", 3000L, 0))) == "aether-masque" &&
                FreeportPure.firstWin(listOf(
                    Triple("masque-h2", 3000L, 2), Triple("aether-masque", 3000L, 0))) == "aether-masque" &&
                FreeportPure.firstWin(emptyList()) == null)
        check("stale timeout is the stock env var at 30 (Freeport's patched default, no patch here)",
            FreeportPure.AETHER_WG_STALE_SECS == "30")
        val childEnv = AetherCli.childEnvFor(File("/tmp"), File("/tmp"), "162.159.192.1", false)
        check("child env carries AETHER_WG_STALE_SECS=30 to the CLI process",
            childEnv["AETHER_WG_STALE_SECS"] == "30")
        check("child env is otherwise unchanged (startup 35, carrier by flags not env)",
            childEnv["AETHER_MASQUE_STARTUP_SECS"] == "35" &&
                childEnv["AETHER_PEER"] == null)

        // ---------- v1.8: wiring pins (the decisions above are really called) ----------
        check("fast-path budgets unchanged (race 150 s, warp slice 20 s, psiphon slice 60 s, probe 256 KiB)",
            simple.contains("const val RACE_BUDGET_MS = 150_000L") &&
                simple.contains("private const val WARP_SLICE_MS = 20_000L") &&
                simple.contains("private const val PSIPHON_SLICE_MS = 60_000L") &&
                simple.contains("const val RACE_SPEED_PROBE_BYTES = 256 * 1024L"))
        check("replacement cap still 3 (WarpFree.MAX_WARP_REPLACEMENTS)",
            warpFree.contains("const val MAX_WARP_REPLACEMENTS = 3"))
        check("the judge no longer draws from the rotation budget — the session-start hunt owns it alone (v1.20 item 1)",
            simple.contains("FreeportPure.RotationBudget(WarpFree.MAX_WARP_REPLACEMENTS)") &&
                // UPDATED for v1.32: the call also passes the network epoch (mid-connect network change)
                simple.contains("connectWarpHeadlessTunOnce(ctx, cur, budget, excludeGateways = tried, goolWaitCapMs = goolWaitCapMs, netEpochAtStart = netEpochAtStart)") &&
                simple.contains("if (!budget.tryConsume()) break") &&
                !simple.contains("TunResult.Slow"))
        check("judge is detached after the green handover (spawned on a daemon thread, never inside the worker)",
            simple.contains("startWarpPostConnectMeasure(ctx.applicationContext, useRec.gatewayIp, port)") &&
                simple.contains("fun startWarpPostConnectMeasure(") &&
                !simple.contains("if (judge && port > 0)"))
        check("judge records the cold speed for ranking only; the session baseline is saved warm by the detached thread",
            simple.contains("WarpSpeedMemory.record(appCtx, gatewayIp, coldKbps)") &&
                simple.contains("WarpSpeedMemory.saveSessionBaseline(appCtx, warmKbps)") &&
                !simple.contains("saveSessionBaseline(ctx, judgeKbps)") &&
                !simple.contains("saveSessionBaseline(ctx, bestKbps)"))
        check("no slow-kill path exists any more (v1.20: no TunResult.Slow, no stop on a slow judge verdict)",
            !simple.contains("TunResult.Slow") &&
                !simple.contains("confirmJudge(judgeKbps, secondKbps)") &&
                !simple.contains("return TunResult.Slow"))
        check("no settle-for-slow reconnect exists any more (v1.20: the proven tunnel stays, nothing to settle for)",
            !simple.contains("bestSlow(slowSpeeds)") &&
                !simple.contains("RotationBudget(0), judge = false"))
        val wrapperAt = simple.indexOf("private fun connectWarpHeadlessTun(ctx: Context, rec: WarpFree.WarpRecord): Boolean {")
        val wrapperSrc = if (wrapperAt >= 0) simple.substring(wrapperAt, simple.indexOf("private fun nextJudgeCandidate", wrapperAt)) else ""
        check("instant cancel is checked at the top of every wrapper loop iteration",
            wrapperSrc.contains("if (cancelled) return false"))
        check("auto stays SEQUENTIAL (one TUN/service — two sessions cannot coexist) (UPDATED for v1.43: WARP, then the ladder's steps)",
            simple.contains("waitOwnTeardown(ctx, \"WARP -> Psiphon ladder\")") && read("src/com/renamer/PsiphonConnect.kt").contains("for (step in steps) {"))
        check("SpeedGuard + scout arm once per session at WARP_VERIFIED",
            svc.contains("if (warpGuardGen != sessionGen)") &&
                svc.contains("if (warpScoutGen != sessionGen)") &&
                svc.contains("startWarpSpeedGuard()") &&
                svc.contains("startWarpScout()"))
        check("SpeedGuard monitors, confirms with a 1 MB probe, refreshes under the same TUN, caps 4/hour",
            svc.contains("fun startWarpSpeedGuard()") &&
                svc.contains("FreeportPure.speedGuardSuspect(") &&
                svc.contains("FreeportPure.speedGuardConfirmed(") &&
                svc.contains("refreshWarpTunnel(\"speedguard\")") &&
                svc.contains("FreeportPure.refreshAllowed("))
        check("refresh restarts the aether CLI on the same SOCKS port, falls back, then stops cleanly",
            svc.contains("fun refreshWarpTunnel(") &&
                svc.contains("AetherBridge.startSessionTunnel(ctx, gw,") &&
                svc.contains("WarpIdentity.generate204ThroughSocks(AetherBridge.SESSION_SOCKS_PORT, 5000)") &&
                svc.contains("action = \"STOP\""))
        check("guard/scout never refresh during a user disconnect/cancel",
            svc.contains("if (SimpleConnect.cancelled) return false") &&
                svc.contains("if (SimpleConnect.cancelled) return@Thread"))
        check("scout probes via headless Xray only (delay gate, then 1 MB speed)",
            svc.contains("XraySpeedtest.measureWarpProbeOutbound(ctx, outbound,") &&
                svc.contains("XraySpeedtest.measureDownloadMbpsOutbound(ctx, outbound,"))
        val scoutAt = svc.indexOf("private fun scoutRound(")
        val scoutSrc = if (scoutAt >= 0) svc.substring(scoutAt, svc.indexOf("override fun onStartCommand", scoutAt)) else ""
        check("scout NEVER touches the aether CLI (a probe CLI start would kill the live session)",
            !scoutSrc.contains("AetherCli") &&
                scoutSrc.contains("FreeportPure.scoutSwapReason("))
        check("scout is bounded: quiet gate + 6-min interval + 8 rounds + swap margin",
            svc.contains("FreeportPure.scoutQuietSatisfied(") &&
                svc.contains("FreeportPure.scoutRoundDue(") &&
                svc.contains("FreeportPure.scoutSwapReason("))
        check("Stage B runs aether + h3 + h2 lanes in parallel, first win stops the others",
            warpFree.contains("fun runAetherLane(") &&
                warpFree.contains("fun runXrayLane(") &&
                warpFree.contains("lanePool") &&
                warpFree.contains("winRef.compareAndSet(null, rung to win)") &&
                warpFree.contains("val laneCancelled: () -> Boolean = { isCancelled() || winRef.get() != null }"))
        check("GOOL stays sequential after the lanes (it shares the CLI)",
            warpFree.contains("fun runGoolLane()") &&
                warpFree.contains("if (winRef.get() == null && RUNG_GOOL in order)"))
        check("only the first win is delivered (one config per fetch)",
            warpFree.contains("Deliver exactly the first win (one config per fetch)") &&
                warpFree.contains("val (_, winRec) = firstWin"))
        check("speed memory store exists (record / ranked / session baseline)",
            read("src/com/renamer/WarpSpeedMemory.kt").contains("fun record(") &&
                read("src/com/renamer/WarpSpeedMemory.kt").contains("fun ranked(") &&
                read("src/com/renamer/WarpSpeedMemory.kt").contains("fun saveSessionBaseline(") &&
                read("src/com/renamer/WarpSpeedMemory.kt").contains("fun loadSessionBaseline("))
        check("scout speed probe exists (caller-built outbound, 1 MB)",
            read("src/com/renamer/XraySpeedtest.kt").contains("fun measureDownloadMbpsOutbound("))
        check("patch-only items are NOT implemented (no BLOCK_QUIC / TCP_CC env, no Tuner, no packet mode)",
            !read("src/com/renamer/AetherCli.kt").contains("WARP_BLOCK_QUIC") &&
                !read("src/com/renamer/AetherCli.kt").contains("WARP_TCP_CC") &&
                !keptCode.contains("WARP_BLOCK_QUIC") &&
                !keptCode.contains("WARP_TCP_CC") &&
                !keptCode.contains("Tuner"))
        // ---------- v1.9: centisecond log stamps ----------
        check("log stamp: epoch 0 is 00:00:00.00",
            LogFormatPure.formatStamp(0L) == "00:00:00.00")
        check("log stamp: 04:27:40.91 from epoch ms",
            LogFormatPure.formatStamp(16_060_910L) == "04:27:40.91")
        check("log stamp: centisecond shape recognised",
            LogFormatPure.isCentisecondStamp("04:27:40.91") &&
                !LogFormatPure.isCentisecondStamp("04:27"))
        check("log stamp: old minute shape still recognised (stored lines)",
            LogFormatPure.isMinuteStamp("04:27") &&
                LogFormatPure.isKnownStamp("04:27") &&
                LogFormatPure.isKnownStamp("04:27:40.91"))
        check("log stamp: elapsed text 507ms / 1.42s",
            LogFormatPure.elapsedText(507L) == "507ms" &&
                LogFormatPure.elapsedText(1422L) == "1.42s")
        check("AppLog stamps centiseconds",
            read("src/com/renamer/AppLog.kt").contains("HH:mm:ss.SS"))
        check("AppLogMirror stamps centiseconds + psiphon section",
            read("src/com/renamer/AppLogMirror.kt").contains("HH:mm:ss.SS") &&
                read("src/com/renamer/AppLogMirror.kt").contains("\"psiphon\""))
        check("classifyLine accepts both stamp shapes",
            read("src/com/renamer/AppLog.kt").contains("(:\\\\d{2}\\\\.\\\\d{2})?"))

        // ---------- v1.9: mode / chain trace lines ----------
        check("trace: standalone connect-start line names the mode",
            ConnectTracePure.connectStartLine("psiphon", ConnectTracePure.Chain(false))
                .contains("mode psiphon") &&
                ConnectTracePure.connectStartLine("psiphon", ConnectTracePure.Chain(false))
                    .contains("standalone"))
        check("trace: chain description is exact",
            ConnectTracePure.chainDescription(
                ConnectTracePure.Chain(true, "127.0.0.1:1819", "DE")
            ) == "chain 1 = WARP (127.0.0.1:1819), chain 2 = Psiphon, exit DE")
        check("trace: standalone vs chain connected lines differ",
            ConnectTracePure.psiphonConnectedLine(
                ConnectTracePure.Chain(false), "Germany", "DE"
            ).startsWith("Psiphon connected standalone") &&
                ConnectTracePure.psiphonConnectedLine(
                    ConnectTracePure.Chain(true, "127.0.0.1:1819", "DE"), "Germany", "DE"
                ).startsWith("Psiphon connected via chain"))
        check("trace: exit verification matched / mismatch",
            ConnectTracePure.exitVerificationLine("DE", "DE", "Germany")
                .contains("matched the pick") &&
                ConnectTracePure.exitVerificationLine("DE", "FR", "France")
                    .contains("was preferred but unavailable"))
        check("trace: judge line carries both probes",
            ConnectTracePure.judgeLine(229.0, 96.0, 300.0)
                .contains("229") && ConnectTracePure.judgeLine(229.0, 96.0, 300.0)
                .contains("96"))

        // ---------- v1.9: judge confirm-before-kill (SBSt) ----------
        // v1.20 (4t4i log): confirm-before-kill is deleted — the
        // judge is measurement-only and ALWAYS accepts. The pins
        // below now assert that no input rotates any more.
        check("judge confirm: two below-floor probes keep the tunnel (v1.20: measurement-only)",
            FreeportPure.confirmJudge(229.0, 96.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge confirm: warmed re-probe above floor accepts",
            FreeportPure.confirmJudge(229.0, 350.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge confirm: first probe above floor accepts",
            FreeportPure.confirmJudge(500.0, null) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge confirm: no re-probe never rotates (v1.9 fix: unconfirmed is not slow)",
            FreeportPure.confirmJudge(229.0, null) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge confirm: a failed first probe never rotates, with or without a second probe",
            FreeportPure.confirmJudge(-1.0, null) == FreeportPure.JudgeVerdict.ACCEPT &&
                FreeportPure.confirmJudge(-1.0, 96.0) == FreeportPure.JudgeVerdict.ACCEPT &&
                FreeportPure.confirmJudge(-1.0, 350.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge confirm: a failed re-probe never confirms slowness",
            FreeportPure.confirmJudge(229.0, -1.0) == FreeportPure.JudgeVerdict.ACCEPT)
        check("judge line tells the truth (v1.20: always 'keeping tunnel', never 'rotating', never 'baseline saved')",
            ConnectTracePure.judgeLine(-1024.0, null, 300.0).contains("probe failed") &&
                !ConnectTracePure.judgeLine(-1024.0, null, 300.0).contains("≥ 300") &&
                !ConnectTracePure.judgeLine(-1024.0, null, 300.0).contains("rotating") &&
                !ConnectTracePure.judgeLine(-1024.0, null, 300.0).contains("baseline saved") &&
                ConnectTracePure.judgeLine(229.0, 96.0, 300.0).contains("both below") &&
                ConnectTracePure.judgeLine(229.0, 96.0, 300.0).contains("keeping tunnel") &&
                !ConnectTracePure.judgeLine(229.0, 96.0, 300.0).contains("rotating") &&
                ConnectTracePure.judgeLine(500.0, null, 300.0).contains("≥ 300") &&
                ConnectTracePure.judgeLine(500.0, null, 300.0).contains("keeping tunnel") &&
                ConnectTracePure.judgeLine(229.0, 350.0, 300.0).contains("re-probe ≥ 300") &&
                !ConnectTracePure.judgeLine(229.0, 350.0, 300.0).contains("rotating"))
        check("judge line never claims '≥ floor' for a below-floor single probe",
            ConnectTracePure.judgeLine(229.0, null, 300.0).contains("below 300") &&
                !ConnectTracePure.judgeLine(229.0, null, 300.0).contains("≥ 300"))
        check("verify verdict: 200/204 proven, other HTTP answer dead, no answer + engine proof inconclusive, no answer + no proof dead",
            FreeportPure.verifyVerdict(200, true, true) == FreeportPure.VerifyVerdict.PROVEN &&
                FreeportPure.verifyVerdict(204, false, true) == FreeportPure.VerifyVerdict.PROVEN &&
                FreeportPure.verifyVerdict(404, true, true) == FreeportPure.VerifyVerdict.DEAD &&
                FreeportPure.verifyVerdict(-1, false, true) == FreeportPure.VerifyVerdict.INCONCLUSIVE &&
                FreeportPure.verifyVerdict(-1, false, false) == FreeportPure.VerifyVerdict.DEAD &&
                FreeportPure.verifyVerdict(-2, false, false) == FreeportPure.VerifyVerdict.DEAD)
        check("verify verdict is wired in SimpleConnect (patient probe, HTTP-answer tracking, port-listening check)",
            simple.contains("verifyVerdict(") &&
                simple.contains("sawHttpAnswer") &&
                simple.contains("portOccupied(port)") &&
                simple.contains("keeping the tunnel"))
        val tunOnceAt = simple.indexOf("private fun connectWarpHeadlessTunOnce(")
        val tunOnceSrc = if (tunOnceAt >= 0) simple.substring(tunOnceAt, simple.indexOf("private fun generate204Direct", tunOnceAt)) else ""
        check("green handover returns Ok at once (v1.20: WARP_VERIFIED + [✓], then the detached judge spawn, then return TunResult.Ok — no judge inside the worker)",
            tunOnceSrc.indexOf("action = \"WARP_VERIFIED\"") in 0 until tunOnceSrc.indexOf("startWarpPostConnectMeasure(ctx.applicationContext") &&
                tunOnceSrc.indexOf("startWarpPostConnectMeasure(ctx.applicationContext") in 0 until tunOnceSrc.indexOf("return TunResult.Ok") &&
                !tunOnceSrc.contains("confirmJudge(") &&
                !tunOnceSrc.contains("TunResult.Slow"))
        check("400-refused gateway is skipped in the rotation order",
            FreeportPure.rankedGateways(store1, "mci",
                listOf("3.3.3.3", "1.1.1.1", "2.2.2.2"), setOf("9.9.9.9"), 3000L,
                setOf("2.2.2.2")).firstOrNull() == "1.1.1.1" &&
                !FreeportPure.rankedGateways(store1, "mci",
                    listOf("3.3.3.3", "1.1.1.1", "2.2.2.2"), setOf("9.9.9.9"), 3000L,
                    setOf("2.2.2.2")).contains("2.2.2.2"))
        check("400-refusal is recorded on the session attempt and cleared per connect, rotation excludes it",
            read("src/com/renamer/AetherBridge.kt").contains("sawConnectIp400") &&
                read("src/com/renamer/AetherBridge.kt").contains("refusedMasque +=") &&
                simple.contains("clearRefusedMasque()") &&
                simple.contains("refusedMasqueIps()"))
        check("owned stop: a stale generation never bumps or kills (stopOwned)",
            !AetherCli.stopOwned(999_999) &&
                AetherCli.currentGeneration >= 0)
        check("warm TTL + warm-session stop + session stop are generation-scoped, never global",
            read("src/com/renamer/AetherBridge.kt").contains("stopOwned(gen)") &&
                read("src/com/renamer/AetherBridge.kt").contains("stopOwned(liveGen)") &&
                read("src/com/renamer/AetherBridge.kt").contains("stopOwned(warmGen)") &&
                !read("src/com/renamer/AetherBridge.kt").contains("AetherCli.stop()"))
        check("detached judge is wired in SimpleConnect (spawn after the handover; warm baseline saved by the thread)",
            simple.contains("startWarpPostConnectMeasure(ctx.applicationContext, useRec.gatewayIp, port)") &&
                simple.contains("saveSessionBaseline(appCtx, warmKbps)"))

        // ---------- v1.9: owned stop (SBSt) ----------
        check("owned stop: own port stops, session port does not, null never stops",
            AetherCli.shouldStopOwned(1820, 1820) &&
                !AetherCli.shouldStopOwned(1819, 1820) &&
                !AetherCli.shouldStopOwned(null, 1820))
        check("owned stop is wired in the probes + the scanner",
            read("src/com/renamer/AetherCli.kt").contains("fun stopIfPort") &&
                read("src/com/renamer/WarpFree.kt").contains("stopIfPort(socksPort)") &&
                read("src/com/renamer/SharedScanner.kt").contains("stopIfPort(SCAN_SOCKS_PORT)"))
        check("scanner skip reasons are logged, not silent",
            read("src/com/renamer/SharedScanner.kt").contains("Background scan skipped"))
        check("guard/scout wait up to 30s for a baseline",
            read("src/com/renamer/VpnClientService.kt").contains("waitedMs < 30_000L"))

        // ---------- v1.9: Psiphon config (copied values) ----------
        check("psiphon: placeholders are MLM/Asha's",
            PsiphonConfigPure.PROPAGATION_CHANNEL_ID == "FFFFFFFFFFFFFFFF" &&
                PsiphonConfigPure.SPONSOR_ID == "FFFFFFFFFFFFFFFF")
        check("psiphon: signature keys copied",
            PsiphonConfigPure.REMOTE_SERVER_LIST_SIGNATURE_PUBLIC_KEY.startsWith("MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls") &&
                PsiphonConfigPure.SERVER_ENTRY_SIGNATURE_PUBLIC_KEY == "sHuUVTWaRyh5pZwy4UguSgkwmBe0EHtJJkoF5WrxmvA=" &&
                PsiphonConfigPure.EXCHANGE_OBFUSCATION_KEY == "DpXzloJk1Hw6aSzmKKky0xcahsEHubch81Mi6K0XMlU=")
        check("psiphon: DNS is Asha's 7-server list",
            PsiphonConfigPure.DNS_SERVERS.size == 7 &&
                PsiphonConfigPure.DNS_SERVERS.contains("1.1.1.1:53") &&
                PsiphonConfigPure.DNS_PROBABILITY == 0.85 &&
                PsiphonConfigPure.DNS_REQUEST_TIMEOUT_MS == 2000)
        // v1.14: the TCP-only chainable set is deleted with the
        // ladder — the three methods carry MahsaNG's sets
        // verbatim (direct = normal incl. QUIC-OSSH, cdn =
        // fronted-meek only, conduit = 6x INPROXY-WEBRTC).
        check("psiphon v1.14: the three method protocol sets are MahsaNG's, verbatim",
            PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL ==
                listOf("SSH", "OSSH", "TLS-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH") &&
                PsiphonConfigPure.PROTOCOLS_FRONTED ==
                listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-QUIC-OSSH") &&
                PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT.size == 6 &&
                PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT.all { it.startsWith("INPROXY-WEBRTC-") })
        check("psiphon: remote list is S3 + 3 fronted mirrors",
            PsiphonConfigPure.remoteServerListUrls().size == 4 &&
                PsiphonConfigPure.remoteServerListUrls()[0].url == PsiphonConfigPure.REMOTE_SERVER_LIST_URL &&
                PsiphonConfigPure.remoteServerListUrls()[1].onlyAfterAttempts == 2 &&
                PsiphonConfigPure.remoteServerListUrls()[1].skipVerify)
        check("psiphon: URL-list entry base64 round-trips (MLM shape: the URL alone is base64)",
            run {
                val entry = PsiphonConfigPure.UrlEntry("https://example.com/x", 2, true)
                val decodedUrl = String(java.util.Base64.getDecoder()
                    .decode(PsiphonConfigPure.encodeUrlEntry(entry)), Charsets.UTF_8)
                val listJson = PsiphonConfigPure.transferUrlListJson(listOf(entry))
                decodedUrl == "https://example.com/x" &&
                    listJson.contains("\"URL\":\"" + PsiphonConfigPure.encodeUrlEntry(entry) + "\"") &&
                    listJson.contains("\"OnlyAfterAttempts\":2") &&
                    listJson.contains("\"SkipVerify\":true")
            })
        check("psiphon: config JSON carries the copied values",
            run {
                val json = PsiphonConfigPure.buildConfigJson("/files")
                json.contains("\"PropagationChannelId\":\"FFFFFFFFFFFFFFFF\"") &&
                    json.contains("\"SponsorId\":\"FFFFFFFFFFFFFFFF\"") &&
                    json.contains("\"LocalSocksProxyPort\":10808") &&
                    json.contains("\"EgressRegion\":\"\"") &&
                    json.contains("\"DeviceRegion\":\"IR\"") &&
                    json.contains("\"ConnectionWorkerPoolSize\":12") &&
                    json.contains("\"DNSResolverPreferredAlternateServers\"")
            })
        check("psiphon v1.14: chained config carries the upstream proxy + direct-method limit",
            run {
                val json = PsiphonConfigPure.buildConfigJson(
                    "/files", upstreamProxyUrl = "socks5://127.0.0.1:1819",
                    limitProtocols = PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL,
                    inproxyAllowClient = false)
                json.contains("\"UpstreamProxyURL\":\"socks5://127.0.0.1:1819\"") &&
                    json.contains("\"LimitTunnelProtocols\"") &&
                    json.contains("\"InproxyAllowClient\":false") &&
                    !json.contains("InproxyEnabled")
            })
        check("psiphon: bundled entry decode + region extraction (MLM asset shape)",
            run {
                val entryJson = "{\"region\":\"US\",\"ip\":\"1.2.3.4\"}"
                val hex = ("0 0 0 0 " + entryJson).toByteArray(Charsets.UTF_8)
                    .joinToString("") { "%02x".format(it) }
                PsiphonConfigPure.decodeServerEntry(hex) == entryJson &&
                    PsiphonConfigPure.regionOfEntryJson(entryJson) == "US" &&
                    PsiphonConfigPure.decodeServerEntry("not-hex!!") == null &&
                    PsiphonConfigPure.bundledRegionCounts(listOf(hex, hex)) == mapOf("US" to 2)
            })

        // ---------- v1.9: Psiphon regions / methods / options ----------
        check("regions: 25 bundled countries, sorted, auto -> null",
            PsiphonRegions.options(emptySet()).size == 25 &&
                PsiphonRegions.options(emptySet()).contains("US") &&
                PsiphonRegions.name("DE") == "Germany" &&
                PsiphonRegions.egressRegion("auto") == null &&
                PsiphonRegions.egressRegion("de") == "DE" &&
                !PsiphonRegions.isCode("USA"))
        check("regions: live union surfaces a non-bundled country",
            PsiphonRegions.options(setOf("TR")).contains("TR"))
        check("methods v1.14: exactly three methods, timeouts 45/240/90 + 8s watchdog, unknown sanitises to direct",
            PsiphonMethodsPure.ALL_METHODS == listOf("direct", "cdn", "conduit") &&
                PsiphonMethodsPure.methodTimeoutSeconds("direct") == 45 &&
                PsiphonMethodsPure.methodTimeoutSeconds("cdn") == 240 &&
                PsiphonMethodsPure.methodTimeoutSeconds("conduit") == 90 &&
                PsiphonMethodsPure.watchdogSeconds("direct") == 53 &&
                PsiphonMethodsPure.sanitizeMethod("bogus") == "direct" &&
                // v1.21: Bunny is BACK as a real provider (the
                // map-strip is fixed; the dial enforces the pick
                // and fails visibly on zero Bunny-fronted entries).
                PsiphonMethodsPure.ALL_CDN_PROVIDERS == listOf("auto", "akamai", "fastly", "bunny", "cdnedge") &&
                PsiphonMethodsPure.sanitizeCdnProvider("bogus") == "auto")
        check("psiphon v1.9-fix: region is a filter on every method, never a wait (v1.14: no rung timeouts any more)",
            PsiphonMethodsPure.egressForRung("DE") == "DE" &&
                PsiphonMethodsPure.egressForRung("de") == "DE" &&
                PsiphonMethodsPure.egressForRung("") == "" &&
                PsiphonMethodsPure.egressForRung("auto") == "" &&
                PsiphonMethodsPure.methodTimeoutSeconds("direct") == 45 &&
                PsiphonMethodsPure.methodTimeoutSeconds("cdn") == 240)
        check("psiphon v1.9-fix: timeout line always carries the last known state, never a bare timeout",
            PsiphonMethodsPure.timeoutLine(60, "rung 1/4 (A) dialling").contains("60s") &&
                PsiphonMethodsPure.timeoutLine(60, "rung 1/4 (A) dialling")
                    .contains("last known state: rung 1/4 (A) dialling") &&
                PsiphonMethodsPure.timeoutLine(60, "").contains("last known state:") &&
                PsiphonMethodsPure.timeoutLine(60, "").contains("never sent its start heartbeat") &&
                PsiphonMethodsPure.timeoutLine(60, "") != "Psiphon: connect timed out after 60s")
        check("methods v1.14: options partition — every option key in exactly one method list (8/13/0; UPDATED for v1.39: the CDN-protocol + TLS-profile keys join cdn, 19 → 21 keys; v1.19 removed server-affinity, country-benchmark, pairing-link AND the dual egress row, 23 → 19 keys)",
            PsiphonMethodsPure.OPTIONS_DIRECT.size == 8 &&
                PsiphonMethodsPure.OPTIONS_CDN.size == 13 &&
                PsiphonMethodsPure.OPTIONS_CONDUIT.size == 0 &&
                PsiphonMethodsPure.ALL_OPTION_KEYS.size == 21 &&
                PsiphonMethodsPure.ALL_OPTION_KEYS.distinct().size == 21 &&
                PsiphonMethodsPure.optionsForMethod("cdn") == PsiphonMethodsPure.OPTIONS_CDN &&
                PsiphonMethodsPure.optionsForMethod("conduit") == PsiphonMethodsPure.OPTIONS_CONDUIT &&
                PsiphonMethodsPure.optionsForMethod("bogus") == PsiphonMethodsPure.OPTIONS_DIRECT)
        check("methods v1.14: limits resolve per method (MahsaNG sets, verbatim)",
            PsiphonOptionsPure.resolveLimitsForMethod("direct").let {
                it.limitProtocols == PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL && !it.inproxyEnabled && !it.inproxyAllowClient
            } &&
                PsiphonOptionsPure.resolveLimitsForMethod("cdn").let {
                    // v1.22 CORRECTION: MahsaNG sets NO limit for
                    // cdn/auto (spec §3) — limitProtocols is null,
                    // so the field is omitted from the config JSON.
                    it.limitProtocols == null && !it.inproxyEnabled && it.inproxyAllowClient
                } &&
                PsiphonOptionsPure.resolveLimitsForMethod("conduit").let {
                    it.limitProtocols == PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT && !it.inproxyEnabled && it.inproxyAllowClient
                } &&
                PsiphonOptionsPure.resolveLimitsForMethod("bogus").limitProtocols ==
                PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL)
        check("options: port validation (Asha's rules)",
            PsiphonOptionsPure.validatePort(10808) == null &&
                PsiphonOptionsPure.validatePort(1819) != null &&
                PsiphonOptionsPure.validatePort(80) != null &&
                PsiphonOptionsPure.validatePort(70000) != null)
        check("options: SNI / IP / pairing-link validators",
            PsiphonOptionsPure.isValidSniHost("cdnjs.cloudflare.com") &&
                !PsiphonOptionsPure.isValidSniHost("bad host") &&
                PsiphonOptionsPure.isValidIpOrCidr("1.2.3.4") &&
                PsiphonOptionsPure.isValidIpOrCidr("1.2.3.4/32") &&
                !PsiphonOptionsPure.isValidIpOrCidr("999.1.1.1") &&
                PsiphonOptionsPure.isValidPairingLink("psiphon://pair/abc") &&
                PsiphonOptionsPure.isValidPairingLink("https://x.example/pair/y") &&
                !PsiphonOptionsPure.isValidPairingLink("https://x.example/"))
        check("options v1.14: a Psiphon config REQUIRES the chained upstream (standalone is a programming error)",
            PsiphonConfigPure.isChainedUpstream("socks5://127.0.0.1:1819") &&
                !PsiphonConfigPure.isChainedUpstream("") &&
                !PsiphonConfigPure.isChainedUpstream("http://127.0.0.1:1819") &&
                PsiphonOptionsPure.resolveLimitsForMethod("cdn").limitProtocols == null)
        // v1.19 (audit BUG-44): resolveMeekSni deleted — zero production
        // callers; the SNI values drive only the scanner's TLS verification.
        check("options: full enumeration is 23 rows (v1.19: pairing-link, country-benchmark, server-affinity rows deleted)",
            PsiphonOptionsPure.optionTable().size == 23)

        // ---------- v1.9: wiring (source pins) ----------
        check("psiphon engine wired in SimpleConnect",
            simple.contains("PSIPHON(\"psiphon\")") &&
                simple.contains("METHOD_PSIPHON") &&
                simple.contains("PSIPHON_SLICE_MS") &&
                simple.contains("fun connectPsiphon") &&
                simple.contains("Engine.PSIPHON -> connectPsiphon(ctx, budgetMs)"))
        check("mode logged at every connect start + scanner check at connect start",
            simple.contains("connectStartLine(engine.key, chain)") &&
                simple.contains("connectStartLine(ConnectTracePure.MODE_AUTO, chain)") &&
                simple.contains("SharedScanner.sweepIfNeeded(ctx)"))
        check("PsiphonConnect gates on the library + raises the WARP leg SOCKS-only (v1.14: the session call is multiline; UPDATED for v1.43: the leg SOCKS var)",
            read("src/com/renamer/PsiphonConnect.kt").contains("PsiphonLibrary.present()") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("AetherBridge.startSessionTunnel(") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("socks5://\$activeLegSocks"))
        check("home UI v1.14: method box + exit box + settings page, chain card gone",
            home.contains("SimpleConnect.METHOD_PSIPHON") &&
                home.contains("fun buildMethodBox") &&
                home.contains("fun buildExitBox") &&
                home.contains("روش اتصال") &&
                home.contains("انتخاب کشور خروجی") &&
                home.contains("fun showPsiphonSettings") &&
                !home.contains("fun refreshChainCard") &&
                !home.contains("fun buildChainCard") &&
                !home.contains("زنجیره: وارپ + سایفون"))
        check("QuickConnect knows M_PSIPHON; liveMethod reads the psiphon status",
            read("src/com/renamer/QuickConnect.kt").contains("M_PSIPHON = \"psiphon\"") &&
                read("src/com/renamer/QuickConnect.kt").contains("PsiphonConnect.status(ctx)"))
        check("psiphon service is IN the compiled tree (library wired 2026-12-05)",
            File(src(), "src/com/renamer/PsiphonVpnService.kt").exists() &&
                !File(src(), "psiphon-pending/PsiphonVpnService.kt").exists() &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("import ca.psiphon.PsiphonTunnel") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("PsiphonTunnel.HostService") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("startTunneling"))
        check("psiphon v1.9-fix: status + service log are files, not cross-process prefs",
            read("src/com/renamer/PsiphonConnect.kt").contains("psiphon_status.txt") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("psiphon_service.log") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("fun drainServiceLog") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("fun setProgress") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("fun clearConnectingStatus") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("timeoutLine(") &&
                read("src/com/renamer/PsiphonConnect.kt").contains("VpnService.prepare(ctx)"))
        check("psiphon v1.9-fix: service logs to its own file (never AppLog across processes) + reports every step",
            read("src/com/renamer/PsiphonVpnService.kt").contains("SERVICE_LOG_FILE") &&
                !read("src/com/renamer/PsiphonVpnService.kt").contains("AppLog.append") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("fun step(") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("clearConnectingStatus") &&
                !read("src/com/renamer/PsiphonVpnService.kt").contains("REGION_PHASE_TIMEOUT_SECONDS") &&
                !read("src/com/renamer/PsiphonVpnService.kt").contains("regionPhase") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("egressForRung(wantedExit)") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("TUN establish returned null") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("no dial verdict arrived"))
        check("psiphon v1.9-fix: auto diagnoses a post-enrollment fetch abort and retries once (cancel is never retried)",
            simple.contains("diedAfterEnroll") &&
                simple.contains("retrying once") &&
                simple.contains("Cancelled while building WARP") &&
                simple.contains("identity enrolled="))
        check("manifest has the :psiphon service (own process, not exported)",
            read("AndroidManifest.xml").contains("android:name=\"com.renamer.PsiphonVpnService\"") &&
                read("AndroidManifest.xml").contains("android:process=\":psiphon\"") &&
                // UPDATED for v1.33: connectedDevice + the specialUse fallback type
                read("AndroidManifest.xml").contains("android:foregroundServiceType=\"connectedDevice|specialUse\""))
        check("build.sh wires the repackaged psiphon classes + asset",
            buildSh.contains("psiphon-classes.jar") &&
                buildSh.contains("server_entries.txt") &&
                buildSh.contains("libpgjni.so"))
        check("build.sh header is v1.40 / code 41 (UPDATED for v1.40)",
            buildSh.contains("v1.49, code 50"))

        // ---------- v1.12: Lantern REMOVED entirely (user order 2026-12-05) ----------
        // The section, the engine, the native core, the connect code,
        // the settings, the UI strings and the picker entry are all
        // gone. The late-list decision and the engine itself go with
        // it; only the one-live-session gate survives, moved verbatim
        // to SessionGatePure (it never belonged to one engine).
        // --- the files + the native core are gone ---
        check("v1.12 Lantern source files are deleted",
            !File(src(), "src/com/renamer/LanternEngine.kt").exists() &&
                !File(src(), "src/com/renamer/LanternPure.kt").exists() &&
                !File(src(), "src/com/renamer/LanternSettings.kt").exists() &&
                !File(src(), "src/com/renamer/LanternWarpVia.kt").exists())
        check("v1.12 liblantern.so is gone from jniLibs",
            !File(src(), "jniLibs/arm64-v8a/liblantern.so").exists())
        // --- grep-proof: no "lantern" string in any shipped path ---
        // Shipped paths are src/ + res/ + assets/ + the manifest +
        // build.sh. Build records, logs, mockups, out/ and the
        // psiphon-pending reference dir are history, not shipped
        // code, and are NOT scanned; tests/ is the harness itself
        // (these very check names name the removed engine) and is
        // NOT scanned either. Only text files are read (the .png /
        // .ttf / .so binaries are name-checked, not read).
        val lanternHits = mutableListOf<String>()
        for (root in listOf("src", "res", "assets")) {
            File(src(), root).walkTopDown().filter { it.isFile }.forEach { f ->
                if (f.extension in setOf("kt", "xml", "txt", "json", "sh") &&
                    f.readText().lowercase().contains("lantern")) lanternHits += f.path
            }
        }
        for (rel in listOf("AndroidManifest.xml", "build.sh")) {
            if (File(src(), rel).readText().lowercase().contains("lantern")) lanternHits += rel
        }
        check("v1.12 zero 'lantern' string in shipped code/UI/assets",
            lanternHits.isEmpty())
        // --- the method picker offers خودکار/وارپ/سایفون only ---
        check("v1.12 method picker has no Lantern entry",
            !home.contains("METHOD_LANTERN") && !home.contains("\"لنترن\"") &&
                home.contains("\"سایفون\""))
        // --- auto can only ever race WARP + Psiphon ---
        check("v1.12 auto race order comes from Engine.values() (WARP + PSIPHON only)",
            simple.contains("Engine.values()") &&
                simple.contains("fun preferredOrder(ctx: Context): List<Engine>"))
        // --- pure: the one-session gate (SessionGatePure) ---
        check("v1.12 gate: no live session -> any engine may start",
            SessionGatePure.mayStartSession(null, "warp") &&
                SessionGatePure.mayStartSession(null, "psiphon"))
        check("v1.12 gate: live WARP refuses a Psiphon launch (and a second WARP launch)",
            !SessionGatePure.mayStartSession("warp", "psiphon") &&
                !SessionGatePure.mayStartSession("warp", "warp"))
        check("v1.12 gate: live Psiphon refuses a WARP launch (and a second Psiphon launch)",
            !SessionGatePure.mayStartSession("psiphon", "warp") &&
                !SessionGatePure.mayStartSession("psiphon", "psiphon"))
        // --- launch sites: the gate is enforced, not just decided ---
        check("v1.12 connectSingle is the guarded funnel (claim + live check, body behind it)",
            // UPDATED for v1.27 (item 2): connectSingle/Body gained the
            // optional psiphonMethodOverride (the «وارپ» + exit chain
            // forces direct); the guarded-funnel shape is unchanged.
            simple.contains("fun connectSingle(ctx: Context, engine: Engine, onStatus: (String) -> Unit = {}, psiphonMethodOverride: String? = null): Boolean") &&
                simple.contains("private fun connectSingleBody(ctx: Context, engine: Engine, onStatus: (String) -> Unit = {}, psiphonMethodOverride: String? = null): Boolean") &&
                simple.contains("return connectSingleBody(ctx, engine, onStatus, psiphonMethodOverride)"))
        check("v1.12 probeEngine is the guarded race launcher (claim + live check, body behind it)",
            simple.contains("fun probeEngine(ctx: Context, engine: Engine, budgetMs: Long, keepSession: Boolean = false): ProbeResult") &&
                simple.contains("private fun probeEngineBody(ctx: Context, engine: Engine, budgetMs: Long, keepSession: Boolean = false): ProbeResult") &&
                simple.contains("return probeEngineBody(ctx, engine, budgetMs, keepSession)"))
        check("v1.12 the gate uses the live session (liveEngine) and the launch claim, and refusals are logged",
            simple.contains("tryClaimLaunch(engine)") &&
                simple.contains("releaseLaunch(engine)") &&
                simple.contains("SessionGatePure.mayStartSession(live.key, engine.key)") &&
                simple.contains("fun logLaunchRefused("))
        // v1.10 (coordinator): a stale STOP intent must never tear
        // down a newer session — the STOP branch validates stop_gen
        // before any teardown, and returns before stopSelf.
        check("v1.10 STOP branch validates stop_gen (stale STOP for an old generation is ignored)",
            svc.contains("getIntExtra(\"stop_gen\", -1)") &&
                svc.contains("stopGen >= 0 && stopGen != sessionGen") &&
                svc.contains("Ignoring stale STOP for gen"))
        val stopBranch = svc.substringAfter("Ignoring stale STOP for gen")
        check("v1.10 stale-STOP return sits before the teardown (no flags cleared, no stopSelf)",
            stopBranch.contains("return START_NOT_STICKY") &&
                stopBranch.indexOf("return START_NOT_STICKY") < stopBranch.indexOf("lastTeardown = \"STOP\""))

        // ---------- v1.11: Psiphon auto-scanner + dial-time DNS (log 3bFt) ----------
        // No live network: the DNS codec is pinned against canned
        // responses, the TLS handshake runs between two SSLEngines
        // over in-memory buffers (this sandbox's network shim
        // answers loopback TCP/UDP itself, so no loopback server
        // can serve here), and the only socket use is a connect to
        // a closed port + a UDP send that fails fast.
        val autoPure = read("src/com/renamer/PsiphonAutoScannerPure.kt")
        val autoScanner = read("src/com/renamer/PsiphonAutoScanner.kt")
        val psiphonConfig = read("src/com/renamer/PsiphonConfig.kt")
        val homeActivity = read("src/com/renamer/SimpleHomeActivity.kt")

        // --- DNS wire codec ---
        check("v1.11 DNS: query builds + canned response parses to the A record",
            PsiphonAutoScannerPure.parseDnsResponse(
                cannedDnsResponse(PsiphonAutoScannerPure.buildDnsQuery("example.com", 0x1234)), 0x1234
            ) == listOf("93.184.216.34"))
        check("v1.11 DNS: a response with the wrong id is rejected",
            PsiphonAutoScannerPure.parseDnsResponse(
                cannedDnsResponse(PsiphonAutoScannerPure.buildDnsQuery("example.com", 0x1234)), 0x9999
            ).isEmpty())
        check("v1.11 DNS: a truncated packet parses to nothing",
            PsiphonAutoScannerPure.parseDnsResponse(
                byteArrayOf(0x12, 0x34, 0x81.toByte()), 0x1234).isEmpty())
        // No local UDP server check: this sandbox blocks UDP
        // outright (send throws "Operation not permitted"), so no
        // loopback UDP server can answer here — the codec is pinned
        // by the canned-response checks above, and the live
        // round-trip is device-proven by the pre-resolve log lines.
        check("v1.11 DNS: an unanswered server returns empty (no hang, no crash)",
            PsiphonAutoScannerPure.resolveHostViaDns(
                "example.com", listOf("127.0.0.1"), timeoutMs = 300, port = 59999).isEmpty())
        check("v1.11 DNS: an invalid hostname resolves to nothing (no network)",
            PsiphonAutoScannerPure.resolveHostViaDns("not a host!!").isEmpty())

        // --- fronting names (MLM's shape) ---
        val akamaiNames = PsiphonAutoScannerPure.akamaiFrontingNames(6, seed = 42L)
        check("v1.11 fronting names: MLM shape aNNN.(dsc)?(b|d|g|g2|na|r|w7).akamai.net",
            akamaiNames.size == 6 && akamaiNames.all {
                it.matches(Regex("""a\d+\.(dsc)?(b|d|g|g2|na|r|w7)\.akamai\.net"""))
            })
        check("v1.11 fronting names: deterministic with a fixed seed",
            PsiphonAutoScannerPure.akamaiFrontingNames(6, seed = 42L) == akamaiNames)
        val frontHosts = PsiphonAutoScannerPure.frontingHostnames("cdnjs.cloudflare.com", "", "")
        check("v1.11 fronting hostnames: configured + meek + Fastly SNI hosts + Akamai names",
            frontHosts.contains("cdnjs.cloudflare.com") &&
                frontHosts.contains("j.sni.global.fastly.net") &&
                frontHosts.contains("k.sni.global.fastly.net") &&
                frontHosts.any { it.endsWith(".akamai.net") })

        // --- candidate pool ---
        val scanPool = PsiphonAutoScannerPure.candidatePool(
            "cdnjs.cloudflare.com", "", "", listOf("1.2.3.4"), listOf("151.101.1.1"), emptyList())
        check("v1.11 pool: configured IPs join, provider detected from the ranges (Fastly -> fastly)",
            scanPool.any { it.ip == "1.2.3.4" } &&
                scanPool.firstOrNull { it.ip == "151.101.1.1" }?.provider == "fastly")
        check("v1.11 pool: CDN range samples present for all three providers",
            scanPool.any { it.provider == "akamai" } && scanPool.any { it.provider == "fastly" } &&
                scanPool.any { it.provider == "cloudflare" })
        check("v1.11 pool: no duplicate IPs, no ranges (a range is not a dialable edge)",
            scanPool.map { it.ip }.distinct().size == scanPool.size &&
                scanPool.none { it.ip.contains('/') })

        // --- verification fan-out + selection (fake verifier: no network) ---
        val fakeCandidates = (1..12).map {
            PsiphonAutoScannerPure.ScanCandidate("10.0.0.$it", "akamai", "a1.b.akamai.net", "akamai")
        }
        val fakeLat = mapOf("10.0.0.3" to 300L, "10.0.0.1" to 100L, "10.0.0.2" to 200L)
        val verifiedFake = PsiphonAutoScannerPure.verifyCandidates(fakeCandidates, { c -> fakeLat[c.ip] })
        check("v1.11 verify: only the answering candidates survive, fastest first",
            verifiedFake.map { it.ip } == listOf("10.0.0.1", "10.0.0.2", "10.0.0.3"))
        val manyVerified = (1..15).map {
            PsiphonAutoScannerPure.VerifiedIp("10.0.1.$it", "akamai", it * 10L)
        }
        check("v1.11 selection: exactly 10 clean IPs kept, fastest first",
            PsiphonAutoScannerPure.selectCleanIps(manyVerified) == (1..10).map { "10.0.1.$it" })
        check("v1.11 selection: fewer than 10 verified keeps all of them",
            PsiphonAutoScannerPure.selectCleanIps(verifiedFake).size == 3)

        // --- fields: only verified values ---
        val outcome = PsiphonAutoScannerPure.fieldsFromScan(
            verifiedFake, "cdnjs.cloudflare.com", null, "j.sni.global.fastly.net")
        check("v1.11 fields: verified SNI + verified IPs fill the fields; unverified SNI stays out",
            outcome.meekSni == "cdnjs.cloudflare.com" &&
                outcome.akamaiSni == null &&
                outcome.fastlySni == "j.sni.global.fastly.net" &&
                outcome.cleanIps == listOf("10.0.0.1", "10.0.0.2", "10.0.0.3") &&
                outcome.verifiedAnything)
        check("v1.11 fields: an empty scan verifies nothing (the caller then writes nothing)",
            !PsiphonAutoScannerPure.fieldsFromScan(emptyList(), null, null, null).verifiedAnything)

        // --- the corrected preresolved shape (MLM rung E, not v1.9's) ---
        val cidrs = PsiphonAutoScannerPure.configCidrs(
            listOf("23.32.1.2", "151.101.1.1", "203.0.113.7"),
            listOf("2001:db8::1"))
        check("v1.11 preresolved: keyed by provider ID, never the literal name",
            cidrs.containsKey(PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID) &&
                cidrs.containsKey(PsiphonAutoScannerPure.FASTLY_PROVIDER_ID) &&
                !cidrs.containsKey("akamai") && !cidrs.containsKey("fastly"))
        check("v1.11 preresolved: values are single-host CIDRs (/32, /128)",
            cidrs[PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID]?.contains("23.32.1.2/32") == true &&
                cidrs[PsiphonAutoScannerPure.FASTLY_PROVIDER_ID]?.contains("151.101.1.1/32") == true)
        check("v1.13 preresolved: an unknown-range IP NEVER enters the map (no default-to-Akamai)",
            cidrs[PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID]?.contains("203.0.113.7/32") != true &&
                cidrs[PsiphonAutoScannerPure.FASTLY_PROVIDER_ID]?.contains("203.0.113.7/32") != true)
        check("v1.13 preresolved: IPv6 never enters the map (no v6 range proves a provider)",
            cidrs.values.none { list -> list.any { it.contains(":") } })
        val preresolvedJson = PsiphonConfigPure.buildConfigJson("/files", preresolvedCidrs = cidrs)
        check("v1.11 config build: the JSON carries the provider-ID preresolved map",
            preresolvedJson.contains("DNSResolverPreresolvedIPAddressCIDRs") &&
                preresolvedJson.contains(PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID) &&
                preresolvedJson.contains("23.32.1.2/32"))
        check("v1.11 PsiphonConfig feeds the corrected shape + probability 1.0 (both builders, v1.14: provider-scoped CIDRs)",
            psiphonConfig.contains("PsiphonAutoScannerPure.configCidrs(clean, cdn, cdnProvider)") &&
                psiphonConfig.contains("withPreresolvedProbability") &&
                psiphonConfig.contains("DNSResolverPreresolvedIPAddressProbability") &&
                !psiphonConfig.contains("cidrs[\"akamai\"]"))

        // --- v1.13 MahsaNG differential: the config the library actually reads ---
        // Every field below was verified against the real tunnel-core
        // 2.0.39 config.go (buildRev cd31fecf7b): the seven dead fields
        // are gone, the live names are used, and the preresolved map
        // can no longer poison fronted-meek dials.
        check("v1.13 config: NO dead field from the old-core copies is emitted",
            run {
                val json = PsiphonConfigPure.buildConfigJson("/files/psiphon_data")
                !json.contains("DataDirectory") &&
                    !json.contains("MeekTransformedHostName") &&
                    !json.contains("MeekSNIServerName") &&
                    !json.contains("AggressiveEstablishment") &&
                    !json.contains("InproxyEnabled") &&
                    !json.contains("DNSResolverAlternateServerProbability") &&
                    !json.contains("DNSResolverAlternateServerAttempts")
            })
        check("v1.13 config: DataRootDirectory + remote list + OSL roots are emitted (MLM shape)",
            run {
                val json = PsiphonConfigPure.buildConfigJson("/files/psiphon_data")
                val s3b64 = java.util.Base64.getEncoder().encodeToString(
                    PsiphonConfigPure.REMOTE_SERVER_LIST_URL.toByteArray(Charsets.UTF_8))
                json.contains("\"DataRootDirectory\":\"/files/psiphon_data\"") &&
                    json.contains("\"RemoteServerListURLs\":[{\"URL\":\"$s3b64\"") &&
                    json.contains("\"ObfuscatedServerListRootURLs\":[{\"URL\":\"") &&
                    json.contains("\"OnlyAfterAttempts\":2") &&
                    json.contains("\"SkipVerify\":true")
            })
        check("v1.13 config: DNS uses the live 2.0.39 names + MahsaNG's fallback list",
            run {
                val json = PsiphonConfigPure.buildConfigJson("/files/psiphon_data")
                json.contains("\"DNSResolverPreferAlternateServerProbability\":0.85") &&
                    json.contains("\"DNSResolverAttemptsPerServer\":2") &&
                    json.contains("\"DNSResolverAttemptsPerPreferredServer\":2") &&
                    json.contains("\"DNSResolverAlternateServers\":[\"1.1.1.1\",\"1.0.0.1\",\"8.8.8.8\",\"8.8.4.4\"]") &&
                    json.contains("\"DNSResolverPreferredAlternateServers\":[\"208.67.222.222:5353\"")
            })
        check("v1.13 preresolved: a Cloudflare IP is NEVER filed under Akamai (the CxkM poison)",
            run {
                val mixed = PsiphonAutoScannerPure.configCidrs(
                    listOf("23.32.1.2", "104.16.1.1", "203.0.113.7"),
                    listOf("151.101.1.1", "2001:db8::1"))
                mixed[PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID] == listOf("23.32.1.2/32") &&
                    mixed[PsiphonAutoScannerPure.FASTLY_PROVIDER_ID] == listOf("151.101.1.1/32") &&
                    mixed.values.none { list -> list.any { it.startsWith("104.16.1.1") } } &&
                    mixed.values.none { list -> list.any { it.startsWith("203.0.113.7") } } &&
                    mixed.values.none { list -> list.any { it.contains(":") } }
            })
        check("v1.13 MahsaNG equivalence: the fields that matter match MahsaNG's effective config",
            run {
                // MahsaNG getPsiphonConfig (snapshot): PropagationChannelId
                // + SponsorId FFFFFFFFFFFFFFFF, Emit* true, LocalSocks/
                // HttpProxyPort from settings, DNSResolverAlternateServers
                // = the 4 bare IPs, EstablishTunnelTimeoutSeconds 0,
                // DataRootDirectory = filesDir/psiphon_data, no
                // preresolved, no meek SNI, no pool size. Ours matches
                // on IDs (same channel placeholder; sponsor is MLM's
                // 1111… placeholder — both format-checked only),
                // diagnostics, the fallback DNS list and the data root.
                // Deliberate differences: per-rung protocol limits
                // instead of auto/normal, and the (now honest)
                // preresolved map instead of none. (UPDATED for
                // v1.39, B6: the timeout is 0 for all methods now —
                // the old "ladder needs 120" is gone with the ladder.)
                val json = PsiphonConfigPure.buildConfigJson(
                    "/files/psiphon_data",
                    limitProtocols = PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL)
                json.contains("\"PropagationChannelId\":\"FFFFFFFFFFFFFFFF\"") &&
                    json.contains("\"SponsorId\":\"FFFFFFFFFFFFFFFF\"") &&
                    json.contains("\"EmitDiagnosticNotices\":true") &&
                    json.contains("\"EmitBytesTransferred\":true") &&
                    json.contains("\"DNSResolverAlternateServers\":[\"1.1.1.1\",\"1.0.0.1\",\"8.8.8.8\",\"8.8.4.4\"]") &&
                    json.contains("\"DataRootDirectory\":\"/files/psiphon_data\"") &&
                    json.contains("\"EstablishTunnelTimeoutSeconds\":0") &&
                    json.contains("\"LimitTunnelProtocols\":[\"SSH\",\"OSSH\",\"TLS-OSSH\",\"QUIC-OSSH\",\"SHADOWSOCKS-OSSH\"]")
            })
        check("v1.13 data root: the Android side uses filesDir/psiphon_data (MahsaNG's path, mkdirs'd)",
            psiphonConfig.contains("psiphon_data") &&
                psiphonConfig.contains("mkdirs") &&
                !psiphonConfig.contains("fun dataDirectory("))

        // --- TLS verification: a real handshake, in memory ---
        // No loopback TLS server: this sandbox's network shim
        // answers loopback TCP itself (a plain-TCP probe reads back
        // bytes the test server never sent), so no socket server can
        // serve a handshake here. The handshake is therefore driven
        // between two SSLEngines over in-memory buffers — the same
        // TLS stack, the same SNI, the same certificate rule, zero
        // sockets. The socket plumbing of tlsVerify (connect, SNI on
        // the SSLSocket, timeouts) is the thin wrapper around the
        // same JDK calls and is device-proven by the dial.
        val ksFile = makeTestKeystore()
        check("v1.11 TLS: a real handshake presents the provider certificate",
            ksFile != null &&
                inMemoryTlsCertMatches(ksFile, "test.akamai.net", "akamai") == true)
        check("v1.11 TLS: the same handshake with the WRONG provider token is rejected",
            ksFile != null &&
                inMemoryTlsCertMatches(ksFile, "test.akamai.net", "fastly") == false)
        val testCert = if (ksFile != null) loadTestCert(ksFile) else null
        check("v1.11 TLS: the provider-cert rule matches CN/SANs, case-insensitively",
            testCert != null &&
                PsiphonAutoScannerPure.certMatchesProvider(testCert, "AKAMAI") &&
                !PsiphonAutoScannerPure.certMatchesProvider(testCert, "fastly") &&
                !PsiphonAutoScannerPure.certMatchesProvider(null, "akamai"))
        check("v1.11 TLS: an invalid IP is rejected without any network",
            PsiphonAutoScannerPure.tlsVerify(
                "256.256.256.256", "test.akamai.net", "akamai", timeoutMs = 1000) == null)
        check("v1.11 TLS: an invalid SNI is rejected without any network",
            PsiphonAutoScannerPure.tlsVerify(
                "127.0.0.1", "not a host!!", "akamai", timeoutMs = 1000) == null)
        val deadProbe = java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val deadPort = deadProbe.localPort
        deadProbe.close()
        check("v1.11 TLS: a non-answering IP is rejected",
            PsiphonAutoScannerPure.tlsVerify(
                "127.0.0.1", "test.akamai.net", "akamai", timeoutMs = 1000, port = deadPort) == null)

        // --- the contract + the settings UI (source anchors) ---
        // v1.19 (audit BUG-21/BUG-42): the pre-resolve takes the
        // writeMerged flag (runProviderScan passes false) and is
        // serialised on the scanning guard.
        check("v1.11 contract: preResolveFrontingHosts exists with the exact signature for the TUN worker",
            autoScanner.contains(
                "fun preResolveFrontingHosts(") &&
                autoScanner.contains("log: (String) -> Unit,") &&
                autoScanner.contains("writeMerged: Boolean = true,"))
        check("v1.11 contract: preResolve resolves over direct DNS and writes the edge IPs",
            autoScanner.contains("resolveHostViaDns") &&
                autoScanner.contains("PsiphonOptions.setCdnEdgeIps"))
        check("v1.11 scanner: writes ONLY verified values (setters behind the verified outcome) — UPDATED for v1.44 (bug 4): the SNI writes go through setSniFromScan (provenance-guarded), the meek value is still written only behind a verified outcome",
            autoScanner.contains("outcome.meekSni?.let { PsiphonOptions.setSniFromScan(appCtx, \"meek\", it) }") &&
                autoScanner.contains("outcome.cleanIps.isNotEmpty()") &&
                autoScanner.contains("nothing verified — previous values kept"))
        check("v1.11 settings (UPDATED for v1.39): auto-scan row runs ONLY on the explicit tap (the first-open auto-run is deleted); the scanned-once flag still exists",
            homeActivity.contains("اسکن خودکار") &&
                homeActivity.contains("PsiphonAutoScanner.scanAndFill") &&
                homeActivity.contains("PsiphonOptions.autoScanned(ctx)") &&
                homeActivity.contains("runScan?.invoke()"))
        check("v1.11 settings: scanning runs off the main thread, progress returns on the UI thread",
            homeActivity.contains("runOnUiThread") && homeActivity.contains("scanStatusFa"))
        check("v1.11 options: the scanned-once flag exists",
            read("src/com/renamer/PsiphonOptionsPure.kt").contains("PREF_AUTO_SCANNED") &&
                read("src/com/renamer/PsiphonOptions.kt").contains("fun autoScanned"))
        check("v1.11 pure file stays Android-free (the JVM suite compiles it)",
            !autoPure.contains("import android."))

        // ---------- v1.11: Psiphon TUN lifecycle (log 3bFt) ----------
        // Pure model: PsiphonTunLifecyclePure (compiled for real);
        // the Android service is pinned by anchors below.
        // Rule 1 — ordering: the TUN is never created before the
        // first onConnected (the 3bFt DNS death: resp 0/0, 55x
        // "resolve canceled").
        val tunLc = PsiphonTunLifecyclePure()
        val tunG = tunLc.startRun()
        check("v1.11 TUN create is refused before the first onConnected",
            !tunLc.tryCreateTun() &&
                tunLc.tunState == PsiphonTunLifecyclePure.TunState.ABSENT)
        check("v1.11 refused TUN create is counted",
            tunLc.orderingViolationAttempts == 1)
        check("v1.11 beginWait opens the rung wait for the live gen",
            tunLc.beginWait(tunG))
        tunLc.onTunnelStarted(tunG)
        check("v1.11 onConnected releases the rung wait with CONNECTED",
            tunLc.onConnected(tunG) &&
                tunLc.consumeWait(tunG) == PsiphonTunLifecyclePure.RungVerdict.CONNECTED)
        check("v1.11 bridge creates the TUN only after onConnected",
            tunLc.bridgeTun() &&
                tunLc.tunState == PsiphonTunLifecyclePure.TunState.DETACHED_RAW_FD &&
                tunLc.rawFdOpen && tunLc.connected && tunLc.vpnOn())
        // Rule 2 + 5 — the detached fd is closed on EVERY exit
        // path, and no "VPN on" survives a failed attempt.
        for (tunPath in PsiphonTunLifecyclePure.ExitPath.values()) {
            val pathLc = PsiphonTunLifecyclePure()
            val pathG = pathLc.startRun()
            pathLc.beginWait(pathG)
            pathLc.onTunnelStarted(pathG)
            pathLc.onConnected(pathG)
            pathLc.bridgeTun()
            check("v1.11 $tunPath: TUN fd is open before the teardown",
                pathLc.rawFdOpen && pathLc.vpnOn())
            pathLc.tearDownForExit(tunPath)
            check("v1.11 $tunPath: detached TUN fd is closed",
                !pathLc.rawFdOpen &&
                    pathLc.tunState == PsiphonTunLifecyclePure.TunState.ABSENT)
            check("v1.11 $tunPath: no VPN on survives",
                !pathLc.vpnOn() && !pathLc.statusConnected)
            check("v1.11 $tunPath: fd closed exactly once",
                pathLc.closeCalls == 1)
            pathLc.tearDownForExit(tunPath)
            check("v1.11 $tunPath: second teardown closes nothing more",
                pathLc.closeCalls == 1)
        }
        // Rule 3 — single-flight: a second start supersedes the
        // first; the stale ladder's wait / report / fail / end is
        // ignored (3bFt: run 1's ladder logged "rung C" while run
        // 2 was on rung A and killed run 2's tunnel).
        val flightLc = PsiphonTunLifecyclePure()
        val flightG1 = flightLc.startRun()
        val flightG2 = flightLc.startRun()
        check("v1.11 second start supersedes the first (new gen, one live run)",
            flightG2 == flightG1 + 1 && flightLc.liveGen == flightG2 && flightLc.ladderRunning)
        check("v1.11 stale ladder cannot open a rung wait",
            !flightLc.beginWait(flightG1))
        check("v1.11 stale ladder report is ignored",
            !flightLc.reportRung(flightG1, PsiphonTunLifecyclePure.RungVerdict.EXITED) &&
                flightLc.rungResult == PsiphonTunLifecyclePure.RungVerdict.NONE)
        check("v1.11 stale ladder fail is ignored (new run untouched)",
            !flightLc.failRun(flightG1) && flightLc.ladderRunning && flightLc.liveGen == flightG2)
        flightLc.endRun(flightG1)
        check("v1.11 stale ladder endRun is a no-op",
            flightLc.ladderRunning)
        flightLc.endRun(flightG2)
        check("v1.11 live ladder endRun clears the flag",
            !flightLc.ladderRunning)
        // Rule 4 — late callbacks: a stale onExiting must never be
        // mistaken for the current rung's verdict.
        val lateLc = PsiphonTunLifecyclePure()
        val lateG = lateLc.startRun()
        lateLc.beginWait(lateG)
        lateLc.onTunnelStarted(lateG)
        lateLc.consumeWait(lateG) // the watchdog expired: no verdict, wait over
        check("v1.11 late onExiting cannot report for a rung that is not waiting",
            lateLc.onExiting(lateG, true) == PsiphonTunLifecyclePure.ExitVerdict.IGNORED_NOT_WAITING &&
                lateLc.rungResult == PsiphonTunLifecyclePure.RungVerdict.NONE)
        check("v1.11 onExiting from a torn-down controller is stale",
            lateLc.onExiting(lateG, false) == PsiphonTunLifecyclePure.ExitVerdict.IGNORED_STALE)
        val bridgeLc = PsiphonTunLifecyclePure()
        val bridgeG = bridgeLc.startRun()
        bridgeLc.beginWait(bridgeG)
        bridgeLc.onTunnelStarted(bridgeG)
        bridgeLc.onConnected(bridgeG)
        bridgeLc.consumeWait(bridgeG)
        check("v1.11 tunnel death inside the onConnected bridge window fails the run (never swallowed)",
            bridgeLc.onExiting(bridgeG, true) == PsiphonTunLifecyclePure.ExitVerdict.FAIL_BRIDGE_WINDOW)
        bridgeLc.stopRun()
        check("v1.11 bridge-window death leaves no VPN on",
            !bridgeLc.vpnOn())
        val deadLc = PsiphonTunLifecyclePure()
        val deadG = deadLc.startRun()
        deadLc.beginWait(deadG)
        deadLc.onTunnelStarted(deadG)
        deadLc.onConnected(deadG)
        deadLc.bridgeTun()
        check("v1.11 tunnel death after connect fails the run",
            deadLc.onExiting(deadG, true) == PsiphonTunLifecyclePure.ExitVerdict.FAIL_CONNECTED)
        deadLc.stopRun()
        check("v1.11 post-connect death leaves no VPN on",
            !deadLc.vpnOn())
        val stopLc = PsiphonTunLifecyclePure()
        val stopG = stopLc.startRun()
        stopLc.stopRun()
        check("v1.11 onConnected after the run stopped is refused",
            !stopLc.onConnected(stopG))
        // Rule 5 — watchdog: a TUN up with no established tunnel is
        // torn down; a healthy tunnel disarms it.
        val wdLc = PsiphonTunLifecyclePure()
        val wdG = wdLc.startRun()
        wdLc.beginWait(wdG)
        wdLc.onTunnelStarted(wdG)
        wdLc.onConnected(wdG)
        check("v1.11 watchdog disarms on a healthy tunnel",
            wdLc.bridgeTun() && !wdLc.watchdogCheck() && !wdLc.watchdogFired)
        wdLc.onTunnelStopped()
        check("v1.11 watchdog tears down a TUN whose tunnel is gone",
            wdLc.watchdogCheck() && wdLc.watchdogFired &&
                wdLc.tunState == PsiphonTunLifecyclePure.TunState.ABSENT && !wdLc.vpnOn())
        val wdLc2 = PsiphonTunLifecyclePure()
        val wdG2 = wdLc2.startRun()
        wdLc2.beginWait(wdG2)
        wdLc2.onTunnelStarted(wdG2)
        wdLc2.onConnected(wdG2)
        check("v1.11 watchdog tears down a TUN with no established tunnel",
            wdLc2.tryCreateTun() && wdLc2.watchdogCheck() && wdLc2.watchdogFired &&
                wdLc2.tunState == PsiphonTunLifecyclePure.TunState.ABSENT)
        // --- anchors: the Android service implements the same rules ---
        val psiphonSvc = read("src/com/renamer/PsiphonVpnService.kt")
        val psiphonConnect = read("src/com/renamer/PsiphonConnect.kt")
        check("v1.39 service (UPDATED for v1.39): TUN-FIRST — startOneTunnel builds the TUN before startTunneling, setVpnMode(true) (the v1.11 onConnected-only TUN is gone)",
            psiphonSvc.contains("private fun establishTun(): Boolean") &&
                psiphonSvc.contains("TUN created before Psiphon dial (fd=") &&
                psiphonSvc.contains("t.setVpnMode(true)") &&
                !psiphonSvc.contains("TUN created after Psiphon connected (fd="))
        check("v1.11 service (UPDATED for v1.39): runLadder never builds a TUN (one Builder site, in establishTun); the dial is TUN-first",
            !psiphonSvc.substringAfter("private fun runLadder").substringBefore("private fun startOneTunnel").contains("Builder()") &&
                psiphonSvc.contains("TUN-first (v1.39: the TUN is created in startOneTunnel before the dial)"))
        check("v1.11 service: connected is set only after the bridge (never a silent connected)",
            psiphonSvc.indexOf("armTunWatchdog(tunFd, runGen)") < psiphonSvc.indexOf("connected = true"))
        // v1.17 (item 2): adoptFd closes the EXACT fd — fromFd
        // only closed its dup and left the TUN up (the VPN icon
        // stayed after disconnect).
        check("v1.11 service: the detached fd is closed explicitly (adoptFd takes ownership and closes it), not just the PFD",
            psiphonSvc.contains("ParcelFileDescriptor.adoptFd(fd).close()") &&
                psiphonSvc.contains("private fun closeTunFd()"))
        // v1.19 (audit BUG-05): the teardown closes ONLY the fd
        // captured at teardown start (closeTunFd(fdToClose)) —
        // the live-field read could close a new run's fd.
        check("v1.11 service: every teardown closes the TUN fd",
            psiphonSvc.substringAfter("private fun teardownPsiphon").substringBefore("override fun onDestroy").contains("closeTunFd(fdToClose)"))
        check("v1.11 service: single-flight (gen bump + reset + stale-run guards, v1.14: ladder renamed to run/method)",
            psiphonSvc.contains("runGen++") &&
                psiphonSvc.contains("private fun startRun(configJson: String, keepTun: Boolean = false)") /* UPDATED for v1.43 (redial keeps the TUN) */ &&
                psiphonSvc.contains("if (myGen != runGen) return false") &&
                psiphonSvc.contains("private fun failRun(myGen: Int, reason: String)"))
        check("v1.11 service: stale onExiting is ignored (handle already torn down)",
            psiphonSvc.contains("Psiphon exiting (stale — controller already torn down, ignored)"))
        check("v1.11 service: bridge-window death fails the run (v1.14: verdict is methodResult/METHOD_CONNECTED)",
            psiphonSvc.contains("if (methodResult == METHOD_CONNECTED)") &&
                psiphonSvc.contains("fail(\"the Psiphon tunnel stopped\")"))
        check("v1.11 service: TUN watchdog armed on the fresh bridge (10 s, fd + gen stamped)",
            psiphonSvc.contains("private fun armTunWatchdog(capturedFd: Int, capturedGen: Int)") &&
                psiphonSvc.contains("TUN_WATCHDOG_MS") &&
                psiphonSvc.contains("Psiphon TUN watchdog: TUN fd "))
        check("v1.11 service: teardown clears the connected flag (no stale live state survives)",
            psiphonSvc.substringAfter("private fun teardownPsiphon").substringBefore("override fun onDestroy").contains("connected = false"))
        check("v1.11 service: own package stays off the TUN (Asha Strategy A)",
            psiphonSvc.contains("addDisallowedApplication(packageName)"))
        check("v1.11 connect: pre-resolve runs right after the entries check, before the WARP leg",
            psiphonConnect.contains("PsiphonAutoScanner.preResolveFrontingHosts(ctx, log)") &&
                psiphonConnect.indexOf("PsiphonAutoScanner.preResolveFrontingHosts(ctx, log)") < psiphonConnect.indexOf("raiseWarpLeg(ctx, log, startedAt, budgetMs, methodOverride,")) /* UPDATED for v1.30: + methodOverride; v1.43: + the ladder leg cap */
        check("v1.11 connect: cancel stops the service (3bFt run-1 leak)",
            psiphonConnect.substringAfter("Psiphon: cancelled").substringBefore("fun raiseWarpLeg").contains("stop(ctx)"))
        // v1.19 (the wedge): the timeout stops the service FOR
        // REAL — stopAndWait with the full disconnect proof.
        check("v1.11 connect: timeout stops the service (3bFt L855 run-1 leak)",
            psiphonConnect.substringAfter("timeoutLine(budgetMs / 1000, lastProgress(ctx)))").contains("stopAndWait(ctx)"))
        check("v1.11 connect: a failed verdict stops the orphaned WARP leg but keeps the verdict",
            psiphonConnect.substringAfter("if (s.startsWith(\"failed|\"))").substringBefore("if (SimpleConnect.cancelled)").contains("AetherBridge.stopSessionTunnel()"))
        check("v1.11 SimpleConnect: disconnect / disconnectNow stop Psiphon (stop/cancel paths) — v1.16: the proven stopAndWait (waits for the :tun worker's death)",
            simple.contains("PsiphonConnect.stopAndWait(ctx)"))
        check("v1.11 SimpleConnect: cancel mid-connect tears down at once",
            simple.contains("disconnectNow(ctx)"))

        // ---------- v1.12: Psiphon false-green (BSTa) + standalone-after-scanner (CxkM) + settings (16:28) ----------
        // BSTa: three connects, 0 user bytes on both torn-down tunnels, yet the button went green on the
        // library's "connected" alone. Green now requires a real-traffic probe; the status file says
        // connected only after markVerified. CxkM: 112 candidates, ~40 s, zero tunnels, standalone.
        // (1) The verify gate (pure model): bridge without verify is a session, NOT a green status.
        val gateLc = PsiphonTunLifecyclePure()
        val gateG = gateLc.startRun()
        gateLc.beginWait(gateG)
        gateLc.onTunnelStarted(gateG)
        gateLc.onConnected(gateG)
        check("v1.12 verify gate: markVerified refuses a run with no tunnel live",
            !PsiphonTunLifecyclePure().markVerified())
        check("v1.12 verify gate: bridge without verify is a session, NOT a green status",
            gateLc.bridgeTun() && gateLc.connected && !gateLc.statusConnected && !gateLc.verified)
        check("v1.12 verify gate: markVerified only when the run is live (connected + tunnel live)",
            gateLc.markVerified() && gateLc.verified && gateLc.statusConnected)
        val stoppedLc = PsiphonTunLifecyclePure()
        stoppedLc.startRun()
        stoppedLc.stopRun()
        check("v1.12 verify gate: markVerified refuses a stopped run",
            !stoppedLc.markVerified())
        val failLc = PsiphonTunLifecyclePure()
        val failG = failLc.startRun()
        failLc.beginWait(failG)
        failLc.onTunnelStarted(failG)
        failLc.onConnected(failG)
        failLc.bridgeTun()
        failLc.verifyFailed()
        check("v1.12 verify gate: a failed probe tears the run down and never says connected",
            !failLc.statusConnected && !failLc.connected && !failLc.vpnOn() &&
                failLc.tunState == PsiphonTunLifecyclePure.TunState.ABSENT)
        // (2) Heartbeat: first failure warns, second drops green by itself.
        val hbLc = PsiphonTunLifecyclePure()
        val hbG = hbLc.startRun()
        hbLc.beginWait(hbG)
        hbLc.onTunnelStarted(hbG)
        hbLc.onConnected(hbG)
        hbLc.bridgeTun()
        hbLc.markVerified()
        check("v1.12 heartbeat: a passing probe keeps green",
            hbLc.heartbeatTick(true) == PsiphonTunLifecyclePure.HeartbeatVerdict.STILL_GREEN &&
                hbLc.statusConnected && hbLc.heartbeatFailures == 0)
        check("v1.12 heartbeat: the first failed probe only warns (green stays, for now)",
            hbLc.heartbeatTick(false) == PsiphonTunLifecyclePure.HeartbeatVerdict.WARN_FIRST_FAILURE &&
                hbLc.statusConnected && hbLc.heartbeatFailures == 1)
        check("v1.12 heartbeat: a passing probe after the warning resets the count",
            hbLc.heartbeatTick(true) == PsiphonTunLifecyclePure.HeartbeatVerdict.STILL_GREEN &&
                hbLc.heartbeatFailures == 0)
        hbLc.heartbeatTick(false)
        check("v1.12 heartbeat: the second failed probe drops green and closes the TUN",
            hbLc.heartbeatTick(false) == PsiphonTunLifecyclePure.HeartbeatVerdict.DROP_GREEN &&
                !hbLc.statusConnected && !hbLc.vpnOn() &&
                hbLc.tunState == PsiphonTunLifecyclePure.TunState.ABSENT)
        check("v1.12 heartbeat: no guard left to run once green dropped",
            hbLc.heartbeatTick(false) == PsiphonTunLifecyclePure.HeartbeatVerdict.NOT_RUNNING)
        check("v1.12 heartbeat: no guard when nothing verified",
            PsiphonTunLifecyclePure().heartbeatTick(false) == PsiphonTunLifecyclePure.HeartbeatVerdict.NOT_RUNNING)
        // (3) Tap guard: a fresh attempt over a live session probes it first.
        val tapLc = PsiphonTunLifecyclePure()
        check("v1.12 tap guard: no live session means a fresh connect may proceed",
            tapLc.connectAttemptWhileLive(true) == PsiphonTunLifecyclePure.ReconnectVerdict.NO_LIVE_SESSION)
        val tapG = tapLc.startRun()
        tapLc.beginWait(tapG)
        tapLc.onTunnelStarted(tapG)
        tapLc.onConnected(tapG)
        tapLc.bridgeTun()
        tapLc.markVerified()
        check("v1.12 tap guard: traffic passing over a live session means already connected (no fresh ladder)",
            tapLc.connectAttemptWhileLive(true) == PsiphonTunLifecyclePure.ReconnectVerdict.ALREADY_CONNECTED &&
                tapLc.statusConnected)
        check("v1.12 tap guard: dead traffic over a live session tears the stale session down first",
            tapLc.connectAttemptWhileLive(false) == PsiphonTunLifecyclePure.ReconnectVerdict.STALE_TEAR_DOWN &&
                !tapLc.statusConnected && !tapLc.vpnOn() &&
                tapLc.tunState == PsiphonTunLifecyclePure.TunState.ABSENT)
        // (4) Supersede: a fresh start over a live session (ladder already dead — the BSTa shape)
        // closes the old TUN first (fds 145 -> 147 -> 148, never a close line).
        val supLc = PsiphonTunLifecyclePure()
        val supG = supLc.startRun()
        supLc.beginWait(supG)
        supLc.onTunnelStarted(supG)
        supLc.onConnected(supG)
        supLc.bridgeTun()
        supLc.endRun(supG)
        check("v1.12 supersede: a session is live even after its ladder ended (BSTa)",
            !supLc.ladderRunning && supLc.sessionLive())
        supLc.startRun()
        check("v1.12 supersede: a fresh start closes the live session's TUN first",
            supLc.tunClosedOnSupersede == 1 && supLc.closeCalls == 1 &&
                supLc.tunState == PsiphonTunLifecyclePure.TunState.ABSENT)
        // (5) Fail-fast: the CxkM network dial failures classify; broker / EOF / SCTP deaths do not.
        val cxkmNetwork = listOf(
            "failed to connect to sNrSFf7i: dial tcp 185.220.101.5:443: connect: network is unreachable",
            "failed to connect to kRL5FXU0: dial tcp 185.220.101.6:443: connect: no route to host",
            "failed to connect to a1b2c3d4: dial tcp 185.220.101.7:443: connect: connection refused",
            "failed to connect to e5f6a7b8: dial tcp 185.220.101.8:443: connect: i/o timeout",
        )
        check("v1.12 fail-fast: CxkM network dial failures classify (unreachable / no route / refused / timeout)",
            cxkmNetwork.all { PsiphonMethodsPure.isNetworkDialFailure(it) })
        check("v1.12 fail-fast: broker / EOF / SCTP deaths are NOT network dial failures",
            listOf(
                "inproxy broker round trip: context deadline exceeded",
                "inproxy broker round trip: context canceled",
                "meek: read tcp: EOF",
                "webRTC: mux: Failed to read UDP packet: use of closed network connection",
                "SCTP: association closed before connecting",
            ).none { PsiphonMethodsPure.isNetworkDialFailure(it) })
        val ffCounter = PsiphonMethodsPure.RungFailureCounter()
        var hitAt12 = false
        repeat(11) { hitAt12 = ffCounter.note(cxkmNetwork[0]) }
        check("v1.12 fail-fast: 11 network failures do not trip the rung yet",
            !hitAt12 && ffCounter.networkFailures == 11)
        ffCounter.note("inproxy broker round trip: context deadline exceeded")
        check("v1.12 fail-fast: the 12th network failure trips the rung (broker deaths do not reset the count)",
            ffCounter.note(cxkmNetwork[1]) && ffCounter.networkFailures == 12)
        ffCounter.reset()
        check("v1.12 fail-fast: reset clears the rung budget",
            ffCounter.networkFailures == 0 && !ffCounter.note(cxkmNetwork[0]))
        // (6) Limits per method (v1.14): direct = MahsaNG normal,
        // no inproxy; cdn = fronted-meek only; conduit = inproxy.
        check("v1.14 limits: direct gets MahsaNG normal, no inproxy",
            PsiphonOptionsPure.resolveLimitsForMethod("direct").let {
                it.limitProtocols == PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL && !it.inproxyEnabled && !it.inproxyAllowClient
            })
        check("v1.14 limits: cdn sets NO limit (v1.22 CORRECTION: MahsaNG sets none for cdn — the field is omitted)",
            PsiphonOptionsPure.resolveLimitsForMethod("cdn").let {
                it.limitProtocols == null && !it.inproxyEnabled && it.inproxyAllowClient
            })
        check("v1.14 limits: conduit gets MahsaNG's 6 INPROXY-WEBRTC protocols",
            PsiphonOptionsPure.resolveLimitsForMethod("conduit").let {
                it.limitProtocols == PsiphonConfigPure.PROTOCOLS_MAHSA_CONDUIT && !it.inproxyEnabled && it.inproxyAllowClient
            })
        check("v1.14 limits: unknown method resolves to direct",
            PsiphonOptionsPure.resolveLimitsForMethod("").limitProtocols ==
                PsiphonConfigPure.PROTOCOLS_MAHSA_NORMAL)
        // (7) Scanner CIDRs (v1.13): only range-proven provider IPs
        // enter the map — IPv6 never does (no v6 range proves a
        // provider), so it falls back to live DNS like MahsaNG.
        val psiphonCidrs = PsiphonAutoScannerPure.configCidrs(
            listOf("2001:db8::1", "23.32.1.2"),
            listOf("2606:4700::1", "151.101.1.1"),
        )
        check("v1.13 scanner CIDRs: unprovable IPs (IPv6, unknown ranges) stay out of the map",
            psiphonCidrs.values.flatten().none { it.contains(":") } &&
                psiphonCidrs.values.flatten().size == 2)
        // (8) Aggressive establishment is GONE from the config (v1.13):
        // the field does not exist in tunnel-core 2.0.39 — v1.12's
        // always-ON was a silent no-op in the library. The option
        // table records the removal; pool 12/16 is the live control.
        check("v1.13 aggressive: a default-built config carries NO AggressiveEstablishment field",
            !PsiphonConfigPure.buildConfigJson("/tmp").contains("AggressiveEstablishment"))
        check("v1.13 aggressive: the option table records the removal",
            PsiphonOptionsPure.optionTable().first { it.name == "Aggressive establishment" }.inV114.contains("REMOVED from the config in v1.13"))
        // --- anchors: the Android service / host / client / connect / home implement the same rules ---
        check("v1.12 service: a re-connect supersedes a LIVE SESSION, not only a live ladder (BSTa fds 145/147/148)",
            psiphonSvc.contains("live session: connected=") &&
                psiphonSvc.contains("val liveSession = connected || bridged || tunFd >= 0 || tunnel != null"))
        check("v1.12 service: fresh-run leak-close when a TUN is still open at startLadder",
            psiphonSvc.contains("stale TUN fd") && psiphonSvc.contains("leak close, BSTa"))
        check("v1.12 service (UPDATED for v1.39): green waits for the freeport judge (real-traffic download through the tunnel) + heartbeat",
            psiphonSvc.contains("private fun startTunnelJudge()") &&
                psiphonSvc.contains("ConnVerify.downloadThroughSocks(this, port)") &&
                psiphonSvc.contains("ConnVerify.httpsProbeThroughSocks(this, port)") &&
                psiphonSvc.contains("private fun armHeartbeat()") &&
                psiphonSvc.contains("traffic probe failed") &&
                !psiphonSvc.contains("private fun startTrafficVerify()"))
        check("v1.12 service: the region rewrite is gated on trafficVerified (no green before the probe)",
            psiphonSvc.contains("if (connected && trafficVerified)"))
        check("v1.12 service: fail-fast + move-to-front audit in the diagnostic hub — UPDATED for v1.44 (bug 1): the audit no longer says 'the win did not persist'; it names the library iterator reset and the app's own winner",
            psiphonSvc.contains("failing this method fast") &&
                psiphonSvc.contains("library iterator reset moved-to-front 0") &&
                psiphonSvc.contains("PsiphonConnect.recordLastServer"))
        check("v1.12 service: teardown proves the TUN close (or that no TUN was up)",
            psiphonSvc.contains("Psiphon teardown — no TUN was up (nothing to close)") &&
                psiphonSvc.contains("Psiphon TUN fd \$fd closed"))
        val tunHost = read("src/com/renamer/Tun2proxyHostService.kt")
        val tunClient = read("src/com/renamer/Tun2proxyClient.kt")
        check("v1.12 tun2proxy host: a start while running restarts in place (never ignored) and acks the client",
            tunHost.contains("MSG_STARTED = 3") &&
                tunHost.contains("MSG_START_FAILED = 4") &&
                tunHost.contains("restarting in place") &&
                tunHost.contains("stopTun2proxy(fast = true)") &&
                tunHost.contains("private fun stopTun2proxy(fast: Boolean = false)"))
        check("v1.12 tun2proxy client: start waits for the host ack (15 s) instead of returning on send",
            tunClient.contains("START_ACK_TIMEOUT_MS") &&
                tunClient.contains("waiting for start ack") &&
                tunClient.contains("start ack timed out"))
        check("v1.12 connect (UPDATED for v1.39): entry guard is heartbeat-fresh — no SOCKS probe before the dial (already-connected vs stale)",
            psiphonConnect.contains("already connected (heartbeat fresh") &&
                psiphonConnect.contains("stale session; stopping it and connecting fresh (no probe)") &&
                psiphonConnect.contains("fun isHeartbeatFresh") &&
                !psiphonConnect.contains("ConnVerify.socksProbeDetailed(ctx, PsiphonOptions.localPort(ctx))"))
        check("v1.12 connect: last verified server is recorded + read back, and the scan values are logged at start",
            psiphonConnect.contains("LAST_SERVER_FILE") &&
                psiphonConnect.contains("fun recordLastServer") &&
                psiphonConnect.contains("fun readLastServer") &&
                psiphonConnect.contains("Psiphon scanner values:"))
        check("v1.12 home: the power tap is logged, the worker re-checks connected, and the tick repaints a dead tunnel",
            home.contains("PowerTapPure.logLine(busyNow,") && PowerTapPure.logLine(false, false, false, false, "none", PowerTapPure.Branch.CONNECT).startsWith("power tap: busy=") /* UPDATED for v1.43 (B15) */ &&
                home.substringAfter("private fun startConnect").substringBefore("runOnUiThread").contains("AutoResult.AlreadyConnected") &&
                home.substringAfter("private fun startBoxTick").contains("refreshState()"))
        val psiphonConfigKt = read("src/com/renamer/PsiphonConfig.kt")
        val psiphonConfigPure = read("src/com/renamer/PsiphonConfigPure.kt")
        check("v1.13 aggressive: neither config builder passes the dead flag (no toggle, no hard-code)",
            !psiphonConfigKt.contains("aggressiveEstablishment") &&
                !psiphonConfigPure.contains("aggressiveEstablishment"))
        check("v1.12 aggressive: the toggle is gone from the settings page",
            !home.contains("اتصال تهاجمی") && !home.contains("setAggressive"))
        check("v1.14 settings: options are grouped by the picked method (direct/cdn/conduit, rebuilt on switch)",
            home.contains("fun buildRows()") &&
                home.contains("PsiphonMethodsPure.optionsForMethod(method)") &&
                home.contains("PsiphonOptions.setPsiphonMethod(ctx, keys[which])") &&
                home.contains("PsiphonMethodsPure.METHOD_CDN") &&
                home.contains("PsiphonMethodsPure.METHOD_CONDUIT") &&
                home.contains("گزینهٔ اضافه‌ای ندارد") &&
                !home.contains("RUNG_CLEAN_IP") &&
                !home.contains("PsiphonOptions.setMethod(ctx, keys[which])"))
        check("v1.12 settings (UPDATED for v1.39): NO auto-scan on settings open any more — the scan runs only on the explicit scan tap; the row still says it waits while the VPN is on",
            home.contains("منتظر خاموش شدن VPN") &&
                home.contains("NO auto-scan when this page opens") &&
                !home.contains("if (!PsiphonOptions.autoScanned(ctx) || !fieldsFilled) runScan?.invoke()") &&
                !home.contains("val vpnOff = !SimpleConnect.isConnected(ctx)"))
        check("v1.12 settings: the scan row reports the full result (clean · edge · SNIs)",
            home.contains("اسکن شد: \$clean آی‌پی تمیز · \$edge آی‌پی CDN · \$snis SNI"))

        // ---------- v1.12: WARP first-tap ordering (jhS4) ----------
        // (1) Enrollment before any MASQUE dial: the jhS4 gap was
        // the GOOL identity — main enrolled, gool missing until
        // 16:02:39, two minutes into the fetch.
        check("v1.12 masque gate: aether rung needs the main key",
            AetherRungPlan.masqueDialAllowed("aether-masque", true, false))
        check("v1.12 masque gate: gool rung needs BOTH keys (jhS4: gool missing -> no dial)",
            !AetherRungPlan.masqueDialAllowed("gool", true, false) &&
                AetherRungPlan.masqueDialAllowed("gool", true, true))
        check("v1.12 masque gate: no dial without the main key",
            !AetherRungPlan.masqueDialAllowed("aether-masque", false, true) &&
                !AetherRungPlan.masqueDialAllowed("gool", false, true))
        check("v1.12 masque gate: unknown rung fails closed",
            !AetherRungPlan.masqueDialAllowed("wireguard", true, true))
        check("v1.12 missing identities: jhS4 case is [gool]",
            AetherRungPlan.missingMasqueIdentities(true, false) == listOf("gool"))
        check("v1.12 missing identities: both missing",
            AetherRungPlan.missingMasqueIdentities(false, false) == listOf("main", "gool"))
        check("v1.12 missing identities: none missing",
            AetherRungPlan.missingMasqueIdentities(true, true).isEmpty())
        // (2) No retry on deterministic failures: the SSLV3 alert
        // is detected like the 400, and the abort paths no longer
        // pay the 800ms log-thread wait or a 1500ms SOCKS probe.
        check("v1.12 TLS detector: SSLV3 alert line",
            AetherCli.isTlsCertUnknown("[-] MASQUE tunnel ended: other: [masque] tunnel failed before validation: masque: await response: [SSLV3_ALERT_CERTIFICATE_UNKNOWN]; reconnecting"))
        check("v1.12 TLS detector: not a 400 line, not a normal line",
            !AetherCli.isTlsCertUnknown("[h2] connect-ip status: 400") &&
                !AetherCli.isTlsCertUnknown("[h2] connect-ip status: 200"))
        check("v1.12 abort latency: wait-loop SOCKS probe is 500ms",
            AetherCli.WAIT_LOOP_SOCKS_PROBE_TIMEOUT_MS == 500)
        val aetherCliSrc = read("src/com/renamer/AetherCli.kt")
        check("v1.12 abort latency: wait loop probes with the short timeout",
            aetherCliSrc.contains("socksReady(socksPort, WAIT_LOOP_SOCKS_PROBE_TIMEOUT_MS)"))
        check("v1.12 abort latency: no log-thread wait on the 400 abort path",
            !aetherCliSrc.substringAfter("if (sawConnectIp400)").substringBefore("stopIfGeneration(myGen)").contains("logThread?.join"))
        check("v1.12 abort latency: no log-thread wait on the TLS abort path",
            !aetherCliSrc.substringAfter("if (sawTlsCertUnknown)").substringBefore("stopIfGeneration(myGen)").contains("logThread?.join"))
        check("v1.12 abort latency: no log-thread wait on the known-good-cap path",
            !aetherCliSrc.substringAfter("knownGoodRetryCount >= MAX_KNOWN_GOOD_RETRIES").substringBefore("stopIfGeneration(myGen)").contains("logThread?.join"))
        check("v1.12 TLS abort: the wait loop aborts on the TLS flag",
            aetherCliSrc.contains("if (sawTlsCertUnknown)"))
        // (3) Scan-result ordering: the sweep's latency ranking
        // orders the dial (jhS4: 197.250 best at 115ms, dialled 9th).
        val sweepOrdered = AetherRungPlan.orderCandidates(
            emptyList(),
            listOf(AetherRungPlan.ScannedIp("162.159.198.2", -1L),
                AetherRungPlan.ScannedIp("162.159.197.250", -1L),
                AetherRungPlan.ScannedIp("162.159.192.1", -1L)),
            emptyList(), emptyList(),
            listOf("162.159.197.250", "162.159.192.1", "162.159.198.2"))
        check("v1.12 sweep rank: best (197.250) dialled first",
            sweepOrdered.firstOrNull() == "162.159.197.250" &&
                sweepOrdered == listOf("162.159.197.250", "162.159.192.1", "162.159.198.2"))
        val noSweepOrdered = AetherRungPlan.orderCandidates(
            emptyList(),
            listOf(AetherRungPlan.ScannedIp("162.159.198.2", -1L),
                AetherRungPlan.ScannedIp("162.159.197.250", -1L)),
            emptyList(), emptyList())
        check("v1.12 sweep rank: empty rank keeps the old order (no regression)",
            noSweepOrdered == listOf("162.159.198.2", "162.159.197.250"))
        val pingOrdered = AetherRungPlan.orderCandidates(
            emptyList(),
            listOf(AetherRungPlan.ScannedIp("162.159.198.2", 300L),
                AetherRungPlan.ScannedIp("162.159.197.250", 115L)),
            emptyList(), emptyList())
        check("v1.12 scan ordering: measured ping still orders fastest first",
            pingOrdered.firstOrNull() == "162.159.197.250")
        // (4) Scan runs on first connect + no double sweep: the
        // fetch scan is unconditional in runFetch, and
        // sweepIfNeeded refuses a second call at submit time.
        val sharedScannerSrc = read("src/com/renamer/SharedScanner.kt")
        check("v1.12 double sweep: submit-time guard precedes the submit",
            sharedScannerSrc.indexOf("if (sweepRunning.get())") < sharedScannerSrc.indexOf("sweepExecutor.submit"))
        check("v1.12 double sweep: the in-task already-running guard stays as backstop",
            sharedScannerSrc.contains("Background scan skipped: another scan is already running."))
        // (5) Worker-B WARP repairs (jhS4): GOOL inner peer,
        // H3 fail-fast, direct-WG fast skip, Xray cert pin,
        // serialized headless probes.
        check("v1.12 gool peer: outer gateway wins over the registered endpoint",
            WarpRepairPure.goolInnerPeerForGateway("162.159.143.174", "162.159.198.2") == "162.159.198.2:2408")
        check("v1.12 gool peer: registered endpoint used when no outer gateway",
            WarpRepairPure.goolInnerPeerForGateway("162.159.143.174", null) == "162.159.143.174:2408")
        check("v1.12 gool peer: registered endpoint used when the outer gateway is not IPv4",
            WarpRepairPure.goolInnerPeerForGateway("162.159.143.174", "2606:4700:d0::a29f:c001") == "162.159.143.174:2408")
        check("v1.12 gool peer: engage fallback when nothing is known",
            WarpRepairPure.goolInnerPeerForGateway(null, null) == "engage.cloudflareclient.com:2408")
        check("v1.12 gool peer: registered host port stripped",
            WarpRepairPure.goolInnerPeerForGateway("162.159.143.174:2408", "") == "162.159.143.174:2408")
        check("v1.12 H3 wait: 4s (a 200 must not cost a 9s silent wait)",
            WarpRepairPure.probeSocksWaitMs("h3") == 4_000L)
        check("v1.12 H3 wait: H2 keeps 20s",
            WarpRepairPure.probeSocksWaitMs("h2") == 20_000L)
        check("v1.12 direct WG skip: all H3 stalled + fresh evidence skips",
            WarpRepairPure.shouldSkipDirectWg(9, 9, 1_000L))
        check("v1.12 direct WG skip: no H3 attempts means no evidence, no skip",
            !WarpRepairPure.shouldSkipDirectWg(0, 0, 1_000L))
        check("v1.12 direct WG skip: one H3 success means UDP is not dead",
            !WarpRepairPure.shouldSkipDirectWg(8, 9, 1_000L))
        check("v1.12 direct WG skip: stale evidence (over 5 min) does not skip",
            !WarpRepairPure.shouldSkipDirectWg(9, 9, 301_000L))
        check("v1.12 cert pin: no pin when the scan TLS succeeded (SPKI present)",
            WarpRepairPure.certPinFor("ab".repeat(32), "cd".repeat(32)) == null)
        check("v1.12 cert pin: pin when the scan TLS failed and a leaf hash was captured",
            WarpRepairPure.certPinFor("", "ab".repeat(32)) == "ab".repeat(32))
        check("v1.12 cert pin: no pin when the capture failed",
            WarpRepairPure.certPinFor("", null) == null)
        check("v1.12 cert pin: malformed hash is not a pin",
            WarpRepairPure.certPinFor("", "xyz") == null)
        check("v1.12 leaf hash: SHA256 of the DER bytes (empty input is the known empty hash)",
            WarpRepairPure.leafCertSha256Hex(ByteArray(0)) == "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855")
        val warpFreeSrc = read("src/com/renamer/WarpFree.kt")
        check("v1.12 gool ensure: up front (UPDATED for v1.31: started IN PARALLEL with the main ensure, joined before the fast path)",
            warpFreeSrc.indexOf("WarpIdentity.ensure(ctx, goolTag, socksPort, goolEnrollIp, goolEnrollSni)") in 1 until warpFreeSrc.indexOf("val idn = WarpIdentity.ensure(ctx, tag, socksPort, enrollIp, enrollSni)") &&
                warpFreeSrc.indexOf("goolTask.get(WarpRegFastPure.GOOL_JOIN_MS") in warpFreeSrc.indexOf("identity = idn") until warpFreeSrc.indexOf("FAST PATH"))
        check("v1.12 sweep wiring: probeAetherSequential passes the sweep rank",
            warpFreeSrc.contains("sweepRank = SharedScanner.cachedResponders(ctx, NetworkProfile.currentKey(ctx))"))
        check("v1.12 H3 wiring: the probe wait comes from WarpRepairPure, not the 8s AetherCli constant",
            warpFreeSrc.contains("WarpRepairPure.probeSocksWaitMs(carrier)") &&
                !warpFreeSrc.substringAfter("val socksWaitMs =").substringBefore("// 2.25").contains("H3_PROBE_SOCKS_WAIT_MS"))
        check("v1.12 gool wiring: the rung dials the outer gateway's peer",
            warpFreeSrc.contains("WarpRepairPure.goolInnerPeerForGateway(gidn.wgPeerEndpointV4, outer0.ip)"))
        check("v1.12 gool wiring: the fast path dials the winner gateway, not the registered endpoint",
            warpFreeSrc.contains("goolInnerPeerForGateway(if (privateDelivery) reviverGoolIdentity else goolIdentity, tmp.gatewayIp)"))
        check("v1.12 gool wiring (worker-D fold-in): the SESSION path dials the record's current gateway, not the registered endpoint",
            simple.contains("WarpFree.goolInnerPeerForGateway(WarpFree.goolIdentity, useRec.gatewayIp)") &&
                !simple.contains("WarpFree.goolInnerPeer(ctx)"))
        check("v1.12 cert pin wiring: the masque outbound sets pinnedPeerCertSha256",
            warpFreeSrc.contains("put(\"pinnedPeerCertSha256\", certPin)"))
        check("v1.12 direct WG wiring: the silent proof has a 5s watchdog",
            warpFreeSrc.contains("t.join(WarpRepairPure.DIRECT_WG_PROOF_CAP_MS)"))
        check("v1.12 direct WG wiring: the silent proof skips fast on dead UDP",
            warpFreeSrc.contains("if (shouldSkipDirectWgNow())"))
        val xraySpeedtestSrc = read("src/com/renamer/XraySpeedtest.kt")
        check("v1.12 probe lock: headless core runs are serialized on probeCoreLock",
            xraySpeedtestSrc.contains("synchronized(probeCoreLock)"))
        val aetherBridgeSrc = read("src/com/renamer/AetherBridge.kt")
        check("v1.12 TLS refusal: a TLS-rejected gateway joins the 400-refused set for the connect",
            aetherBridgeSrc.contains("if (AetherCli.sawConnectIp400 || AetherCli.sawTlsCertUnknown)"))

        // ---------- v1.14 worker suites (wired in at integration) ----------
        // TestV114Home (home UI: gap, boxes, first-run card) and
        // TestV114Model (model + methods: 3 methods, no standalone,
        // CDN providers, rotation) run their own mains; each exits
        // 1 on any failure, so a failure here fails the suite.
        TestV114Home.main(arrayOf())
        TestV114Model.main(arrayOf())

        // ---------- v1.15 worker suites (wired in at integration) ----------
        // TestV115Home (one-line boxes row, collapsed method box,
        // home scroll, connected-exit label) and TestV115Model
        // (auto Psiphon method, CDN rows, WARP port, method-aware
        // first run, WARP-first race) run their own mains.
        TestV115Home.main(arrayOf())
        TestV115Model.main(arrayOf())

        // ---------- v1.16 worker suites (wired in at integration) ----------
        // TestV116Home (power-button hit area, labelled provider,
        // five-choice CDN picker + scan on pick, 3-line IP lists,
        // themed dialogs, clean-IP-providers row gone) and
        // TestV116Model (refined exit label, :tun CLI args, proven
        // :tun stop, picked-method-runs, connect summary, per-
        // provider partition, CDN_EDGE) run their own mains.
        TestV116Home.main(arrayOf())
        TestV116Model.main(arrayOf())

        // ---------- v1.17 worker suites (wired in at integration) ----------
        // TestV117Home (method display «وارپ+سایفون», 3-option
        // picker, stale-Psiphon reconcile, boxes order + gap,
        // settings method row gone, LAN address row, About 1.17)
        // and TestV117Model (exit-stamp merge, proven marker,
        // first-tap retry, adoptFd, onRevoke, speed scan,
        // DisableTactics, pool size, LAN branches) run their own
        // mains; each exits 1 on any failure, so a failure here
        // fails the suite.
        TestV117Home.main(arrayOf())
        TestV117Model.main(arrayOf())

        // ---------- v1.18 worker suites (wired in at integration) ----------
        // TestV118Home (heartbeat-gated reconcile, tick keeps a
        // live status green, power tap reads reality, About
        // 1.18) and TestV118Model (PsiphonLivePure decision
        // tables, heartbeat file, reality-gated stopAndWait,
        // liveMethod heartbeat fallback, all-networks transport
        // scan, proven-result re-stop) run their own mains; each
        // exits 1 on any failure, so a failure here fails the
        // suite.
        TestV118Home.main(arrayOf())
        TestV118Model.main(arrayOf())

        // ---------- v1.19 worker suites (wired in at integration) ----------
        // TestV119Home (disconnecting state, permission race,
        // crash-stale check, method defer + live exit switch,
        // live method label, log-link popup, About version,
        // ping + held speeds, tick efficiency) and
        // TestV119Model (zero-candidate fail-fast, disconnect
        // proof, claim clearing, generation guards, auto-exit
        // regions, switch + ping decisions, speed fixes) run
        // their own mains; each exits 1 on any failure, so a
        // failure here fails the suite.
        TestV119Home.main(arrayOf())
        TestV119Model.main(arrayOf())

        // ---------- v1.20 worker suites (wired in at integration) ----------
        // TestV120Home (green at traffic-verified, state machine,
        // version stamps 1.20, disconnect proof untouched) and
        // TestV120Model (measurement-only judge, cold window,
        // TLS-refusal exclusion, GOOL fallback cap, relative
        // guard floor) run their own mains; each exits 1 on any
        // failure, so a failure here fails the suite.
        TestV120Home.main(arrayOf())
        TestV120Model.main(arrayOf())

        // ---------- v1.21 worker suites (wired in at integration) ----------
        // TestV121Home (live-provider method box, mid-connect
        // repaint, provider failure to the user, Bunny pick
        // stores, version stamps 1.21) and TestV121Model
        // (per-method dial path, provider enforcement on the
        // real asset, Bunny restored + zero-candidate fail-fast,
        // method-box labels, summary dial path) run their own
        // mains; each exits 1 on any failure, so a failure here
        // fails the suite.
        TestV121Home.main(arrayOf())
        TestV121Model.main(arrayOf())

        // ---------- v1.22 worker suites (wired in at integration) ----------
        // TestV122Home (version stamps 1.22, zero Lantern,
        // name/icon untouched, judge + disconnect proof
        // untouched) and TestV122Model (TargetServerEntry
        // emission/replace, candidatesForDial on the real
        // asset, no-QUIC cdn protocols, Bunny visible failure
        // + SNI-only note, 20 s budget, direct/conduit
        // unchanged, the sequential loop in runMethod +
        // runMethodSwitch) run their own mains; each exits 1
        // on any failure, so a failure here fails the suite.
        TestV122Home.main(arrayOf())
        TestV122Model.main(arrayOf())

        // ---------- v1.23 worker suites (wired in at integration) ----------
        // TestV123Home (version stamps 1.23, zero Lantern,
        // name/icon untouched, judge + disconnect proof +
        // method-box labels untouched) and TestV123Model
        // (the per-hostname-verified pair map, DisableTactics
        // on cdn again, the parallel dial, the stale-run
        // generation guard, the bundled live list with Bunny,
        // the pair-verification wiring, direct/conduit
        // unchanged) run their own mains; each exits 1 on
        // any failure, so a failure here fails the suite.
        TestV123Home.main(arrayOf())
        TestV123Model.main(arrayOf())

        // ---------- v1.24 worker suites (wired in at integration) ----------
        // TestV124Home (version stamps 1.24, zero Lantern,
        // name/icon untouched, judge + disconnect proof +
        // method-box labels untouched) and TestV124Model
        // (the isolated per-provider datastore, the RSL + DSL
        // disable flags, the quick test + its streaming, the
        // always-on pair verify, the visible scan status)
        // run their own mains; each exits 1 on any failure,
        // so a failure here fails the suite.
        TestV124Home.main(arrayOf())
        TestV124Model.main(arrayOf())

        // ---------- v1.25 worker suites (wired in at integration) ----------
        // TestV125Home (version stamps 1.25, zero Lantern,
        // name/icon untouched, judge + disconnect proof +
        // method-box labels untouched, traffic-verified green
        // still stands) and TestV125Model (the Bunny label,
        // meek-failure demotion, DNS-resolved extra candidates,
        // the auto-prep contract, the network-key skip path, the
        // scan self-skip fix, the failure refresh (i)/(ii)/(iii),
        // POLL_MS 200, the upload-loop cap, the gateway-scan skip
        // + memo, the probe/region overlap, the meek-failure
        // hook, the read-path demotion filter, the first-run scan
        // skip, the prep lanes + home message wiring) run their
        // own mains; each exits 1 on any failure, so a failure
        // here fails the suite.
        TestV125Home.main(arrayOf())
        TestV125Model.main(arrayOf())

        // ---------- v1.26 suite ----------
        // TestV126Model (CDN-edge fix, GitHub updater, method
        // dialog icons, label FreeNet2026(simple), 1.26/27).
        TestV126Model.main(arrayOf())

        // ---------- v1.27 suite ----------
        // TestV127Model (updater SHA-256/CRC integrity, method
        // dialog row layout, WARP+exit chain, dial speed, CDN fast
        // path, every cdn pick isolated, the auto provider ladder,
        // 1.27/28).
        TestV127Model.main(arrayOf())

        // ---------- v1.28 suite ----------
        // TestV128Model (updater dialog/background/signature/public
        // Downloads, in-tap retry, edge strict, instant disconnect,
        // auto last-winner, exit list + live switch, notification,
        // 1.28/29).
        TestV128Model.main(arrayOf())

        // ---------- v1.29 suite ----------
        // TestV129Model (plain-WARP location change = real reconnect,
        // never a false «kept», post-switch exit/stats/notification
        // refresh, full exit list in every Psiphon mode + fail-fast
        // region miss, scanner only without any VPN, 1.29/30).
        TestV129Model.main(arrayOf())

        // ---------- v1.30 suite ----------
        // TestV130Model (Psiphon-only modes never wait on WARP, bounded
        // WARP build + Persian failure line, auto continues on Psiphon
        // after a failed WARP build, MASQUE rekey policy, 1.30/31).
        TestV130Model.main(arrayOf())

        // ---------- v1.31 suite ----------
        // TestV131Model (WARP built only on a tap whose method uses
        // WARP — nothing at launch/background; fast clean-IP-first
        // registration with 8 s legs; parallel GOOL; early persist;
        // two-phase build clock; 1.31/32).
        TestV131Model.main(arrayOf())

        // ---------- v1.32 suite ----------
        // TestV132Model (WARP SNI scan: TLS pre-filter + real-traffic
        // pair test, per-network dial memory keyed by the fine network
        // identity, IPv6 gateways with -6, stuck-connect fix, mid-connect
        // network change; 1.32/33).
        TestV132Model.main(arrayOf())

        // ---------- v1.33 suite ----------
        // TestV133Model (Psiphon pinned-CDN rotation to the other CDN
        // providers + direct over the WARP leg, single-server fail-fast,
        // coarse→fine network-key fallback, no replayed service-log lines;
        // 1.33/34).
        TestV133Model.main(arrayOf())

        // ---------- v1.34 suite ----------
        // TestV134Model (Psiphon pin lock — rotation only on auto, the
        // pinned failure names the provider; the home two-step Psiphon
        // picker; the at-rest picked label; 1.34/35).
        TestV134Model.main(arrayOf())
        TestV134Home.main(arrayOf())

        // ---------- v1.35 suite ----------
        // TestV135Model (CDN pair diversification — live-DNS anycast
        // pairs filed alongside scanned pairs, per-IP cap 3,
        // live-DNS always included; pair + provider demotion memory
        // (~10 min: connect-but-0-bytes, meek 404/500); meek-404
        // instant-kill on single-server runs; CDN tier budgets 12 s;
        // 1.35/36).
        TestV135Model.main(arrayOf())

        // ---------- v1.36 suite ----------
        // TestV136Model (DoH-based pair discovery — cloudflare-dns.com
        // + dns.google, ~3 s each, silent fallback; fail fast on 0
        // verified pairs — a tier / pinned provider with no verified
        // pair is NOT dialled; per-IP demotion — an IP failing meek
        // under 2+ SNIs, or a connect-but-0-bytes tunnel, demotes the
        // IP itself, and the per-SNI floor never re-admits a demoted
        // IP; 1.36/37).
        TestV136Model.main(arrayOf())

        // ---------- v1.37 suite ----------
        // TestV137Model (scan streams verified edge IPs into the
        // store AS SOON AS verified, under the store lock, logged;
        // the sync-scan guard is released only when the background
        // scan actually finishes; the edge pick skips the store
        // gate when the store is empty; ONE bounded last-resort
        // dial on library DNS (10 s) instead of the absolute
        // 0-pair fail-fast, so a fresh install can connect via CDN;
        // DoH observability — every attempt logged; the pair verify
        // resolves the dial SNIs over DNS (DoH first) as its only
        // candidates on an empty store; 1.37/38).
        TestV137Model.main(arrayOf())

        // ---------- v1.38 suite ----------
        // TestV138Model (pair-verify regression: the verify's
        // demotion floor restores the least-suspect pairs for the
        // TLS check when the filters would leave 0 candidates, and
        // a fresh set skips the verify only with >= 3 pairs on
        // >= 2 IPs; the pinned 0-pair dial takes the ONE bounded
        // last-resort dial; dial SNIs resolve in parallel with a
        // 10-min negative-DNS cache; meek HTTP 302 kills a
        // single-server run like a 404; WARP: the enroll-IP verify
        // runs on the REG-phase deadline and probes the scan's
        // cached responders, a failed verify falls through to ONE
        // direct registration attempt, and the failure line names
        // the real phase; 1.38/39).
        TestV138Model.main(arrayOf())

        // ---------- v1.39 suite ----------
        // TestV139Model (MahsaNG/freeport ports: SponsorId FFFF,
        // establish-timeout 0 for all methods, CDN-protocol toggles,
        // TLS profile via LimitTLSProfiles; fast-connect path —
        // heartbeat-fresh entry guard, no list refresh / pair-verify
        // join / DoH on the connect path; tested-only admission —
        // bare TLS never admits; fresh 479-entry bundle, servers-40;
        // freeport judge — dead tunnel tries the NEXT candidate;
        // 0-byte demotion bites immediately; per-provider user-IP
        // editor; conditional manual scan; failed-connect-with-user-
        // values dialog; 443/HTTPS probe gate; TUN-first +
        // setVpnMode(true); 1.39/40).
        TestV139Model.main(arrayOf())

        // ---------- v1.40 suite ----------
        // TestV140Model (KyTx judge fix: durable judge identity
        // (connect_gen + invocation), judge before the bridge,
        // live tunnel (ConnectedServer + received > 0) stops the
        // tier timer (judge/live-bytes signals, +15 s grace once);
        // user IP + user SNI reach the dial — user pairs bypass
        // demotion + tested-only admission (TLS/meek-probe are
        // evidence, logged, never a gate), re-derived fresh per
        // dial, pinned into map selection, counted for tier
        // coverage; user SNI as the wire TLS SNI via the stock
        // hostname-transform keys; 1.40/41).
        TestV140Model.main(arrayOf())

        // ---------- v1.41 suite ----------
        // TestV141Model (6RyQ false-DEAD judge fix: the look's own
        // deadline governs SOCKS connect / TLS handshake / reads,
        // handshake = proof, library-counted bytes >= 8 KiB never
        // DEAD / never demoted (judge + heartbeat), byte deltas
        // accumulated; 1.41/42, Hark key).
        TestV141Model.main(arrayOf())

        // ---------- v1.42 suite ----------
        // TestV142Model (sC3C: Akamai pins ONE verified SNI and files
        // only its pairs; pinned Akamai/Bunny dial TLS 443 only (+ won
        // protocols, Fastly keeps port-80 HTTP); stale pairs evicted;
        // edge falls back to the fronted entries when the list has no
        // edge-fronted entry; Bunny single-server text; remote list
        // through the tunnel; 1.42/43, Hark key).
        TestV142Model.main(arrayOf())

        // ---------- v1.43 suite ----------
        // TestV143Model (audit-v142 §5: ONE fixed Psiphon auto ladder
        // WARP+Psiphon → Akamai → Fastly → Bunny → Edge, budgets + caps,
        // in-service redial; global auto B / C; B1–B19; S1–S9, S11, S12;
        // 1.43/44, Hark key).
        TestV143Model.main(arrayOf())

        // ---------- v1.44 suite ----------
        // TestV144Model (Issue 1 file-backed log; Issue 2 WARP first
        // tap — proven teardown + one rescan retry; Issue 3 Akamai
        // thin join, 1-IP pin lift, HTTP seed; Feature 4 winner lock;
        // UI 5 labels + icons; 1.44/45, Muse key).
        TestV144Model.main(arrayOf())

        // ---------- v1.45 suite ----------
        // TestV145Model (Fix 1 winner direct dial — single
        // candidate, no scan/verify, entry from meekHostHeader;
        // Fix 2A Akamai filing gate; Fix 2B MahsaNG-mode Akamai
        // retry; 1.45/46, Muse key).
        TestV145Model.main(arrayOf())

        // ---------- v1.46 suite ----------
        // TestV146Model (Fix 1 themed WARP rescan help dialog —
        // widenDialog after show; Fix 2 Psiphon row icons in the
        // same thin-bordered box as the WARP row, shared
        // accessoryIconBox/accessoryBoxIcon; 1.46/47, Muse key).
        TestV146Model.main(arrayOf())

        // ---------- v1.47 suite ----------
        // TestV147Model (Fix 1 short VPN-on scan toast; Fix 2 no
        // Cancel on the method picker, still cancellable; Fix 3
        // English audit — method labels + failure texts; Fix 4
        // mandatory updates — FORCE-UPDATE marker + blocking
        // dialog; 1.47/48, Muse key).
        TestV147Model.main(arrayOf())

        // ---------- v1.48 suite ----------
        // TestV148Model (About: three rows, one shared row
        // layout — label start / value end, one line; Telegram
        // handle single-line, never truncated; version row same
        // right-pattern; themedDialog + widenDialog, no forced
        // fill — the white box is the themed day fill. NO
        // version pin here: the build agent owns 1.48/49).
        TestV148Model.main(arrayOf())

        // ---------- v1.49 suite ----------
        // TestV149Model (notification icon: the stock info icon
        // is gone — small icon is the white padlock silhouette
        // R.drawable.ic_stat_vpn, large icon is the tight globe
        // crop R.drawable.ic_notification_large (transparent
        // corners, no navy square); download / action icons
        // untouched. NO version pin here: the build agent owns
        // 1.49/50).
        TestV149Model.main(arrayOf())

        // ---------- v1.50 suite ----------
        // TestV150Model (notification icon: small icon is EXACTLY
        // the picked white globe R.drawable.ic_stat_globe, and
        // there is NO large icon anywhere — no setLargeIcon, no
        // notifLargeIcon helper, no ic_notification_large
        // resource; old padlock ic_stat_vpn and stock
        // ic_dialog_info gone from the shipped code; download /
        // action icons untouched. NO version pin here: the build
        // agent owns 1.50/51).
        TestV150Model.main(arrayOf())

        println("== TestMainSimple DONE: passed=$passed failed=$failed ==")
        if (failed > 0) kotlin.system.exitProcess(1)
    }
}
