package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.41 pins (TestV141Model): the false-DEAD
 *  judge fix.
 *
 * Evidence: device log 6RyQ (2026-12-08 13:15 Tehran, v1.40 build,
 * Wi-Fi, pinned Fastly). The Fastly tunnel lUkWvBBj was live —
 * TotalBytesTransferred at teardown received 95917 / sent 190731
 * (tunnel-core counts only port-forward payload there) — but the
 * app's judge logged "DEAD — carried 0 bytes (first look none,
 * dead-check none)", demoted the working edge 90.98.0.16 and the
 * re-dial on other Fastly IPs never handshook ("Fastly failed").
 * Cause in code: ConnVerify.downloadThroughSocks set a fixed 1 s
 * socket timeout before the TLS handshake and broke its read loop
 * on the first 1 s read timeout (timeout treated as EOF) — every
 * fronted-meek tunnel (several CDN round trips per handshake) fails
 * that. Also onBytesTransferred stored per-period DELTAS as if they
 * were totals.
 */
object TestV141Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()

    private fun body(text: String, startMarker: String, endMarker: String): String {
        val a = text.indexOf(startMarker)
        if (a < 0) return ""
        val b = text.indexOf(endMarker, a + startMarker.length)
        return if (b < 0) text.substring(a) else text.substring(a, b)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val service = read(S + "PsiphonVpnService.kt")
        val connVerify = read(S + "ConnVerify.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val look = body(connVerify, "fun downloadThroughSocks(", "fun verifyOvpn(")
        val judge = body(service, "private fun startTunnelJudge()", "private fun ")
        val bytes = body(service, "override fun onBytesTransferred(", "\n    }\n")
        val heartbeat = body(service, "private fun armHeartbeat()", "private fun quickProbe()")

        // ---------- (1) verdict: probe OR library evidence ----------
        check("(1) 6RyQ case: probe got nothing, library counted 95917 received -> CARRIES (library), not DEAD",
            JudgeEvidencePure.verdict(null, null, 95_917L) == JudgeEvidencePure.Verdict.CARRIES_LIBRARY)
        check("(1) 6RyQ case is NOT demoted",
            !JudgeEvidencePure.shouldDemote(JudgeEvidencePure.verdict(null, null, 95_917L)))
        check("(1) a truly dead tunnel (no probe bytes, library 0) is DEAD and demoted",
            JudgeEvidencePure.verdict(null, null, 0L) == JudgeEvidencePure.Verdict.DEAD &&
                JudgeEvidencePure.shouldDemote(JudgeEvidencePure.Verdict.DEAD))
        check("(1) BA26-style 0-received tunnel stays DEAD (KyTx Fastly: received 0)",
            JudgeEvidencePure.verdict(null, null, 0L) == JudgeEvidencePure.Verdict.DEAD)
        check("(1) a handful of bytes below the floor (6RyQ's first delta: 21) is not proof",
            JudgeEvidencePure.verdict(null, null, 21L) == JudgeEvidencePure.Verdict.DEAD)
        check("(1) floor boundary: 8191 DEAD, 8192 CARRIES",
            JudgeEvidencePure.verdict(null, null, 8_191L) == JudgeEvidencePure.Verdict.DEAD &&
                JudgeEvidencePure.verdict(null, null, 8_192L) == JudgeEvidencePure.Verdict.CARRIES_LIBRARY)
        check("(1) probe bytes alone carry (first or second look)",
            JudgeEvidencePure.verdict(4096L, null, 0L) == JudgeEvidencePure.Verdict.CARRIES_PROBE &&
                JudgeEvidencePure.verdict(null, 1L, 0L) == JudgeEvidencePure.Verdict.CARRIES_PROBE)
        check("(1) the floor is above one TLS handshake and below 6RyQ's live count",
            JudgeEvidencePure.LIVE_RX_FLOOR_BYTES in 4_096L..95_917L)
        check("(1) old pure verdict kept unchanged (null,null -> DEAD; v1.39 pins)",
            FreeportJudgePure.judgeVerdict(null, null) == FreeportJudgePure.JudgeVerdict.DEAD &&
                FreeportJudgePure.judgeVerdict(1L, null) == FreeportJudgePure.JudgeVerdict.CARRIES)

        // ---------- (2) the look's timeouts ----------
        check("(2) handshake timeout is the whole remaining window, never the old fixed 1 s",
            JudgeEvidencePure.handshakeTimeoutMs(8_000L) == 8_000 &&
                JudgeEvidencePure.handshakeTimeoutMs(2_500L) == 2_500)
        check("(2) handshake timeout never 0 (= infinite) nor negative",
            JudgeEvidencePure.handshakeTimeoutMs(0L) == 1 && JudgeEvidencePure.handshakeTimeoutMs(-5L) == 1)
        check("(2) a timed-out read slice continues while time is left, stops at the deadline",
            JudgeEvidencePure.continueAfterReadTimeout(500L) && !JudgeEvidencePure.continueAfterReadTimeout(0L))
        check("(2) read slices are <= 1 s and never past the deadline",
            JudgeEvidencePure.readSliceMs(8_000L) == 1_000 && JudgeEvidencePure.readSliceMs(300L) == 300 &&
                JudgeEvidencePure.readSliceMs(0L) == 1)
        check("(2) the SOCKS connect is capped inside the look",
            JudgeEvidencePure.socksConnectMs(2_500L) == 2_500 && JudgeEvidencePure.socksConnectMs(8_000L) == 5_000)
        check("(2) look result: body bytes win; a completed handshake alone is proof; nothing -> null",
            JudgeEvidencePure.lookResult(4096L, true) == 4096L &&
                JudgeEvidencePure.lookResult(0L, true) == JudgeEvidencePure.HANDSHAKE_PROOF_BYTES &&
                JudgeEvidencePure.lookResult(0L, false) == null)
        check("(2) judge worst case still fits the v1.40 tier grace (looks unchanged: 2.5 s + 8 s)",
            FreeportJudgePure.JUDGE_WINDOW_MS + FreeportJudgePure.DEAD_CHECK_MS <= TierLivePure.JUDGE_GRACE_MS)

        // ---------- (3) wiring: ConnVerify ----------
        check("(3) ConnVerify: no fixed 1 s handshake timeout left in the judge look",
            look.isNotEmpty() && !look.contains("ssl.soTimeout = 1_000") &&
                look.contains("JudgeEvidencePure.handshakeTimeoutMs(") && look.contains("ssl.startHandshake()"))
        check("(3) ConnVerify: a read timeout no longer ends the body loop",
            look.contains("catch (_: java.net.SocketTimeoutException)") &&
                look.contains("JudgeEvidencePure.continueAfterReadTimeout(") &&
                !look.contains("val n = try { inp.read(buf) } catch (_: Exception) { -1 }"))
        check("(3) ConnVerify: the look deadline is set BEFORE the SOCKS connect and bounds it",
            look.indexOf("val deadline = System.currentTimeMillis() + timeoutMs") in 0 until look.indexOf("socksConnect(") &&
                look.contains("JudgeEvidencePure.socksConnectMs(timeoutMs)"))
        check("(3) ConnVerify: the look returns JudgeEvidencePure.lookResult (handshake proof counted)",
            look.contains("JudgeEvidencePure.lookResult(total, handshakeDone)") && look.contains("handshakeDone = true"))
        check("(3) ConnVerify: socksConnect takes a bounded timeout (default 5 s kept for other callers)",
            connVerify.contains("timeoutMs: Int = 5000") && connVerify.contains("sock.connect(InetSocketAddress(\"127.0.0.1\", port), timeoutMs)"))

        // ---------- (4) wiring: the service ----------
        check("(4) judge: verdict uses the library evidence (rxSinceConnect) and only DEAD demotes",
            judge.contains("JudgeEvidencePure.verdict(firstBytes, secondBytes, libraryRx)") &&
                judge.contains("JudgeEvidencePure.shouldDemote(evidence)") &&
                judge.indexOf("JudgeEvidencePure.shouldDemote(evidence)") < judge.indexOf("recordIpFailure"))
        check("(4) judge: the kept-by-library verdict is logged; DEAD line names the library count",
            judge.contains("JudgeEvidencePure.libraryKeptLogLine(") && judge.contains("JudgeEvidencePure.deadLogLine(") &&
                !judge.contains("the tunnel connected but carried 0 bytes"))
        check("(4) onBytesTransferred accumulates the per-period deltas (totals + rxSinceConnect after connect)",
            bytes.contains("totalSent = JudgeEvidencePure.accumulate(totalSent, sent)") &&
                bytes.contains("totalReceived = JudgeEvidencePure.accumulate(totalReceived, received)") &&
                bytes.contains("if (everConnected) rxSinceConnect = JudgeEvidencePure.accumulate(rxSinceConnect, received)") &&
                !bytes.contains("        totalSent = sent\n"))
        check("(4) per-run reset of the byte totals in startRun",
            service.contains("totalSent = -1L\n            totalReceived = -1L\n            rxSinceConnect = 0L"))
        check("(4) heartbeat: library traffic between beats is proof of life (no miss counted)",
            heartbeat.contains("JudgeEvidencePure.heartbeatAliveByLibrary(lastBeatRx, beatRx)") &&
                heartbeat.indexOf("if (libraryAlive)") in 0 until heartbeat.indexOf("failures++"))
        check("(4) TUN-first + VPN mode + own package off the TUN kept (library sockets never loop into the TUN)",
            service.contains("t.setVpnMode(true)") && service.contains("else -> builder.addDisallowedApplication(packageName)") &&
                service.contains("if (!protect(fd.toInt()))"))

        // ---------- (5) accumulation math ----------
        check("(5) accumulate: unset (-1) starts at 0; deltas add; negative deltas ignored",
            JudgeEvidencePure.accumulate(-1L, 21L) == 21L &&
                JudgeEvidencePure.accumulate(21L, 4000L) == 4021L &&
                JudgeEvidencePure.accumulate(100L, -7L) == 100L)
        check("(5) speeds from accumulated totals are non-negative (V128 NotifTextPure.rateKbps)",
            NotifTextPure.rateKbps(JudgeEvidencePure.accumulate(-1L, 1000L),
                JudgeEvidencePure.accumulate(1000L, 10_240L), 1000L) == 10L)
        check("(5) heartbeat library floor: +8192 alive, +100 not",
            JudgeEvidencePure.heartbeatAliveByLibrary(1000L, 9192L) && !JudgeEvidencePure.heartbeatAliveByLibrary(1000L, 1100L))

        // ---------- (6) log lines ----------
        check("(6) DEAD line names probe looks, library count, floor and demoted IP",
            JudgeEvidencePure.deadLogLine(null, null, 0L, "90.98.0.16").let {
                it.contains("first look none") && it.contains("dead-check none") && it.contains("only 0 bytes") &&
                    it.contains("8192") && it.contains("demoted 90.98.0.16")
            })
        check("(6) kept line says CARRIES, kept, NOT demoted, with the count",
            JudgeEvidencePure.libraryKeptLogLine(null, null, 95_917L).let {
                it.contains("95917") && it.contains("CARRIES") && it.contains("NOT demoted")
            })

        // ---------- (7) version + signing ----------
        check("(7) manifest 1.42 / 43 (UPDATED for v1.42)", manifest.contains("android:versionCode=\"51\"") && manifest.contains("android:versionName=\"1.50\""))
        check("(7) build.sh VER=1.46 (UPDATED for v1.44), Muse key cert pin b6dbf8cb…, v1 signing off, no debug by default",
            buildSh.contains("VER=1.50") &&
                buildSh.contains("WANT_CERT=\${WANT_CERT:-b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7}") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("\${SKIP_DEBUG:-1}"))

        println("== TestV141Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
