package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.31 pins (TestV131Model).
 *
 * Pure JVM: V131Pure (WarpTriggerGatePure, WarpRegFastPure,
 * WarpBuildPhasePure) compiles and runs for real; the Android wiring
 * (AutoPrep, SimpleConnect, WarpIdentity, WarpFree, NetworkProfile,
 * SharedScanner) is pinned by exact anchors in the live tree.
 * Evidence: device log XMBh (2026-12-07 12:10:25–12:12:34 Tehran, v1.30).
 * Expect 0 FAIL.
 */
object TestV131Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    /** All .kt sources except the given files, concatenated per file. */
    private fun sourcesExcept(vararg names: String): Map<String, String> =
        File(src(), "src/com/renamer").listFiles()!!.filter { it.name.endsWith(".kt") && it.name !in names }
            .associate { it.name to it.readText() }

    /** Code lines only (drops line comments and KDoc lines) so a comment that
     *  NAMES a call is not counted as the call. */
    private fun code(text: String): String = text.lines().filterNot {
        val t = it.trimStart()
        t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
    }.joinToString("\n")

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val home = read(S + "SimpleHomeActivity.kt")
        val simple = read(S + "SimpleConnect.kt")
        val prep = read(S + "AutoPrep.kt")
        val ident = read(S + "WarpIdentity.kt")
        val warpFree = read(S + "WarpFree.kt")
        val netProf = read(S + "NetworkProfile.kt")
        val scanner = read(S + "SharedScanner.kt")

        val D = PsiphonMethodsPure.METHOD_DIRECT
        val C = PsiphonMethodsPure.METHOD_CDN
        val CO = PsiphonMethodsPure.METHOD_CONDUIT
        val A = PsiphonMethodsPure.METHOD_AUTO

        // ---------- (A) which taps may build WARP ----------
        check("(A) سایفون + cdn (Akamai/Fastly/Bunny/edge/CDN-auto — all the cdn method) never builds WARP",
            !WarpTriggerGatePure.tapMayBuildWarp("psiphon", C))
        check("(A) سایفون + conduit never builds WARP", !WarpTriggerGatePure.tapMayBuildWarp("psiphon", CO))
        check("(A) سایفون + Psiphon «اتصال خودکار» never builds WARP", !WarpTriggerGatePure.tapMayBuildWarp("psiphon", A))
        check("(A) سایفون + direct (= WARP+Psiphon chain) may build WARP", WarpTriggerGatePure.tapMayBuildWarp("psiphon", D))
        check("(A) وارپ (plain / + location) may build WARP whatever the stored Psiphon method",
            listOf(D, C, CO, A).all { WarpTriggerGatePure.tapMayBuildWarp("warp", it) })
        check("(A) home خودکار may build WARP on the tap (its race probes WARP; v1.30 falls back to CDN)",
            WarpTriggerGatePure.tapMayBuildWarp("auto", C))
        check("(A) the tap gate agrees with v1.30's first-run up-front gate for every pick",
            listOf("warp", "psiphon", "auto").all { hm -> listOf(D, C, CO, A).all { pm ->
                WarpTriggerGatePure.tapMayBuildWarp(hm, pm) == PsiphonWarpGatePure.homePickNeedsWarpUpFront(hm, pm) } })
        check("(A) app launch never builds WARP", !WarpTriggerGatePure.LAUNCH_BUILDS_WARP)
        check("(A) ensure gate: no tap permission → no build", !WarpTriggerGatePure.ensureMayBuild(false) && WarpTriggerGatePure.ensureMayBuild(true))
        check("(A) connect-start WARP sweep only for WARP or the WARP-chained Psiphon",
            WarpTriggerGatePure.connectMaySweepWarp(true, false) && WarpTriggerGatePure.connectMaySweepWarp(false, true) &&
                !WarpTriggerGatePure.connectMaySweepWarp(false, false))
        check("(A) network-change sweep only while WARP is in use or a build runs",
            !WarpTriggerGatePure.networkChangeMaySweep(false, false) &&
                WarpTriggerGatePure.networkChangeMaySweep(true, false) && WarpTriggerGatePure.networkChangeMaySweep(false, true))
        check("(A) tap log line names the pick and the verdict",
            WarpTriggerGatePure.tapLine("psiphon", C, "", false).contains("home method=psiphon, Psiphon method=cdn, exit=auto") &&
                WarpTriggerGatePure.tapLine("psiphon", C, "", false).contains("NOT built") &&
                WarpTriggerGatePure.tapLine("warp", D, "DE", true).contains("may be built"))

        // ---------- (B) wiring: launch / background never build WARP ----------
        check("(B) AutoPrep has NO WARP lane (no ensure, no fetch, no identity load)",
            !code(prep).contains("WarpIdentity.ensure(") && !code(prep).contains("runFetch") &&
                !code(prep).contains("loadWarpIdentities") && !code(prep).contains("SharedScanner"))
        check("(B) AutoPrep's latch still completes (the removed lane counts down at once)",
            prep.contains("val latch = CountDownLatch(2)") && prep.contains("if (!WarpTriggerGatePure.LAUNCH_BUILDS_WARP) latch.countDown()"))
        check("(B) AutoPrep isPrepDone no longer waits on a WARP identity",
            prep.contains("!AutoPrepPure.prepNeeded(true, pairsReady(ctx))"))
        val others = sourcesExcept("WarpIdentity.kt", "WarpFree.kt", "AetherBridge.kt")
        check("(B) WarpIdentity.ensure is called only from WarpFree (fetch) and AetherBridge (identity files)",
            others.none { (_, t) -> code(t).contains("WarpIdentity.ensure(") })
        check("(B) WarpFree.runFetch( is called only from SimpleConnect.ensureWarpExists",
            sourcesExcept("WarpFree.kt", "SimpleConnect.kt").none { (_, t) -> code(t).contains("WarpFree.runFetch(") } &&
                code(simple).split("WarpFree.runFetch(").size == 2)
        val ewCallers = sourcesExcept().filter { (_, t) -> code(t).contains("ensureWarpExists(ctx") }.keys
        check("(B) ensureWarpExists callers are only the connect paths (SimpleConnect, PsiphonConnect chain leg)",
            ewCallers == setOf("SimpleConnect.kt", "PsiphonConnect.kt"))
        check("(B) no WARP build/registration from the home activity, the scanner, the network monitor or the VPN service",
            listOf("SimpleHomeActivity.kt", "SharedScanner.kt", "NetworkProfile.kt", "VpnClientService.kt", "AutoPrep.kt").all { n ->
                val t = code(read(S + n))
                !t.contains("ensureWarpExists(") && !t.contains("WarpFree.runFetch(") && !t.contains("WarpIdentity.ensure(")
            })
        val ch = simple.substringAfter("fun connectHome(ctx: Context, onStatus: (String) -> Unit = {}): Boolean {")
            .substringBefore("fun connectByHomePlan(")
        check("(B) connectHome sets the per-tap gate + logs the tap BEFORE any connect branch",
            ch.contains("warpAllowedThisTap = WarpTriggerGatePure.tapMayBuildWarp(hm, pm)") &&
                ch.indexOf("warpAllowedThisTap = WarpTriggerGatePure.tapMayBuildWarp(hm, pm)") < ch.indexOf("if (isFirstRunSetupDone(ctx)) return connectByHomePlan(ctx, onStatus)") &&
                ch.contains("WarpTriggerGatePure.tapLine(hm, pm, ex, warpAllowedThisTap)"))
        check("(B) the gate defaults to false (no tap → no build)",
            simple.contains("@Volatile var warpAllowedThisTap: Boolean = false"))
        val ensure = simple.substringAfter("fun ensureWarpExists(ctx: Context, onStatus: (String) -> Unit): Boolean {")
            .substringBefore("private fun scheduleRekeyIfWarranted")
        check("(B) ensureWarpExists: existing record shortcut first, then the v1.31 gate, before any build work",
            ensure.indexOf("WarpFree.loadAll(ctx).isNotEmpty()") < ensure.indexOf("WarpTriggerGatePure.ensureMayBuild(warpAllowedThisTap)") &&
                ensure.indexOf("WarpTriggerGatePure.ensureMayBuild(warpAllowedThisTap)") < ensure.indexOf("maybeRunPendingRekey(ctx)") &&
                ensure.indexOf("WarpTriggerGatePure.ensureMayBuild(warpAllowedThisTap)") < ensure.indexOf("WarpFree.runFetch("))
        check("(B) connectSingleBody: WARP sweep only for WARP / the chained Psiphon, and only on a WARP tap",
            simple.contains("if (WarpTriggerGatePure.connectMaySweepWarp(engine == Engine.WARP, chainedSweep) && warpAllowedThisTap)"))
        check("(B) connectAuto: WARP sweep only on a WARP tap",
            simple.contains("try { if (warpAllowedThisTap) SharedScanner.sweepIfNeeded(ctx) } catch (_: Exception) {}"))
        check("(B) no unconditional connect-start sweep left in SimpleConnect",
            !code(simple).contains("try { SharedScanner.sweepIfNeeded(ctx) } catch (_: Exception) {}"))
        check("(B) network-change sweep gated (NetworkMonitor)",
            netProf.contains("!WarpTriggerGatePure.networkChangeMaySweep(warpInUse, WarpFree.fetchActive)") &&
                netProf.contains("Network changed; WARP is not in use — no background scan (v1.31)."))
        check("(B) the background sweep never enrols a MASQUE key (early-persisted identity is skipped)",
            scanner.contains("WarpIdentity.load(ctx, \"main\")?.masquePrivateKeyB64.isNullOrBlank()) return null"))
        check("(B) home still starts AutoPrep only in auto mode (its Psiphon lane is unchanged)",
            home.contains("SimpleConnect.homeMethod(this) != SimpleConnect.METHOD_AUTO"))

        // ---------- (C) fast registration ----------
        check("(C) leg cap 8 s (v1.30: 15 s per socket op, 60 s per direct call)", WarpRegFastPure.LEG_TIMEOUT_MS == 8_000)
        check("(C) leg order: clean IP → clean IP devices SNI → direct LAST (no tunnel)",
            WarpRegFastPure.legOrder(true, false) == listOf("clean-ip", "clean-ip-devices", "direct"))
        check("(C) verified devices SNI: no duplicate devices leg; tunnel last when up",
            WarpRegFastPure.legOrder(false, true) == listOf("clean-ip", "direct", "tunnel"))
        check("(C) clean IP is always first (never direct-only, the XMBh launch leg)",
            WarpRegFastPure.legOrder(true, true).first() == "clean-ip" && WarpRegFastPure.legOrder(false, false).first() == "clean-ip")
        check("(C) no clean IP → Asha's default 162.159.192.1 (verified in XMBh)",
            WarpRegFastPure.effectiveCleanIp(null) == "162.159.192.1" && WarpRegFastPure.effectiveCleanIp(" ") == "162.159.192.1" &&
                WarpRegFastPure.effectiveCleanIp("162.159.193.5") == "162.159.193.5")
        check("(C) worst case for one API call ≤ 24 s (XMBh: one direct POST took 60.5 s)",
            WarpRegFastPure.worstCaseCallMs(true, false) == 24_000L && WarpRegFastPure.worstCaseCallMs(true, false) < 60_540L)
        val routed = ident.substringAfter("private fun apiCallRouted(").substringBefore("private fun capped(")
        check("(C) apiCallRouted walks WarpRegFastPure.legOrder with the effective clean IP",
            routed.contains("val ip = WarpRegFastPure.effectiveCleanIp(cleanIp)") &&
                routed.contains("val legs = WarpRegFastPure.legOrder(cleanIpSni == WarpReg.REG_HOST, proxy != null)") &&
                routed.contains("for (leg in legs) {"))
        check("(C) every leg runs under the hard wall clock (capped)",
            routed.split("capped(timeoutMs) {").size - 1 == 4 && ident.contains("task.get(ms.toLong() + 500L, java.util.concurrent.TimeUnit.MILLISECONDS)"))
        check("(C) an HTTP answer still ends the walk (never retried on another leg)",
            routed.contains("if (r.first != -1) {") && routed.contains("return r"))
        check("(C) legs are sequential — no parallel POST /reg (one device per tag)",
            !routed.contains("Thread(") && !routed.contains("parallelStream"))
        check("(C) register / enable / MASQUE enrol all use the 8 s legs (no 15000 left on those calls)",
            !ident.contains("proxyFor(socksPort), 15000, cleanIpSni)") && !ident.contains("token, cleanIp, null, 15000, cleanIpSni)") &&
                !ident.contains("id.token, cleanIp, proxy, 15000, cleanIpSni)") &&
                ident.contains("capped(WarpRegFastPure.LEG_TIMEOUT_MS) { apiCall(\"\$REG_URL/\${id.deviceId}\", \"PATCH\", body, id.token, proxy, WarpRegFastPure.LEG_TIMEOUT_MS) }"))
        val reg = ident.substringAfter("private fun register(").substringBefore("fun enrollMasque(")
        check("(C) the device is persisted right after the POST 200, before the PATCHes",
            reg.contains("save(ctx, tag, base0)") &&
                reg.indexOf("save(ctx, tag, base0)") > reg.indexOf("[✓] WARP registration done (reply 200).") &&
                reg.indexOf("save(ctx, tag, base0)") < reg.indexOf("val enCode = apiCallRouted("))
        check("(C) single-flight per tag stays (RegistrationGuard: load, lock, re-load, register)",
            ident.contains("fun <T> ensureOnce(key: String, load: () -> T?, register: () -> T?): T?") &&
                ident.contains("synchronized(lock) {\n                load()?.let { return it }\n                return register()"))
        check("(C) an early-persisted identity re-enrols in place (renewal branch), never a second account",
            ident.contains("val renewed = enrollMasque(ctx, tag, existing, proxyFor(socksPort), cleanIp, cleanIpSni)"))

        // ---------- (D) fetch: parallel GOOL, stamps, stale error ----------
        val body = warpFree.substringAfter("private fun runFetchInnerTaggedBody(").substringBefore("// 1.58 — FAST PATH")
        check("(D) GOOL registers in PARALLEL with main (thread started before the main ensure)",
            body.contains("Thread(goolTask, \"warp-reg-gool\")") &&
                body.indexOf("Thread(goolTask, \"warp-reg-gool\")") < body.indexOf("val idn = WarpIdentity.ensure(ctx, tag, socksPort, enrollIp, enrollSni)"))
        check("(D) GOOL uses the same verified clean IP + SNI as main",
            body.contains("val goolEnrollIp = enrollIp") && body.contains("val goolEnrollSni = enrollSni") &&
                body.indexOf("val goolEnrollIp = enrollIp") > body.indexOf("AetherBridge.setEnrollSni(enrollSni)"))
        check("(D) GOOL join is bounded (25 s) and happens after main is ready",
            WarpRegFastPure.GOOL_JOIN_MS == 25_000L &&
                body.indexOf("goolTask.get(WarpRegFastPure.GOOL_JOIN_MS") > body.indexOf("identity = idn"))
        check("(D) only ONE gool ensure in the fetch body (no serial second registration)",
            body.split("WarpIdentity.ensure(ctx, goolTag").size == 2)
        check("(D) registration-done stamp set right after the main identity; reset at fetch start",
            body.contains("if (!privateDelivery) registrationDoneAtElapsed = 0L") &&
                body.indexOf("if (!privateDelivery) registrationDoneAtElapsed = android.os.SystemClock.elapsedRealtime()") > body.indexOf("identity = idn"))
        check("(D) the sticky register error is cleared at fetch start",
            body.contains("WarpIdentity.clearLastRegisterError()"))
        check("(D) an identity without a MASQUE key still verifies the enroll IP/SNI",
            body.contains("if (identity?.masqueKeyValid() != true) {"))

        // ---------- (E) two-phase build clock ----------
        check("(E) registration cap 45 s, test budget 120 s", WarpBuildPhasePure.REG_BUDGET_MS == 45_000L && WarpBuildPhasePure.TEST_BUDGET_MS == 120_000L)
        check("(E) registration phase: expires at 45 s while not done",
            !WarpBuildPhasePure.expired(0L, 0L, 44_999L) && WarpBuildPhasePure.expired(0L, 0L, 45_000L))
        check("(E) test phase gets its OWN 120 s from registration-done",
            !WarpBuildPhasePure.expired(0L, 4_000L, 123_999L) && WarpBuildPhasePure.expired(0L, 4_000L, 124_000L) &&
                WarpBuildPhasePure.remainingMs(0L, 4_000L, 100_000L) == 24_000L)
        // XMBh replay: tap 12:10:31.67, identity ready 12:11:31.94 (+60.27 s,
        // after waiting on AutoPrep's lock), v1.30 budget gone 12:12:34.67.
        check("(E) XMBh replay: v1.30's single clock left 0 s for gateways; v1.31 gives the full 120 s after a fast registration",
            WarpBuildBudgetPure.remainingMs(0L, 123_000L) == 0L &&
                WarpBuildPhasePure.remainingMs(0L, 4_000L, 4_000L) == 120_000L)
        check("(E) retry needs ≥ 30 s of the current phase",
            WarpBuildPhasePure.mayRetry(0L, 4_000L, 94_000L) && !WarpBuildPhasePure.mayRetry(0L, 4_000L, 94_001L))
        check("(E) ensureWarpExists uses the phase clock fed by WarpFree.registrationDoneAtElapsed",
            ensure.contains("WarpBuildPhasePure.expired(buildStart, regDone(), SystemClock.elapsedRealtime())") &&
                ensure.contains("val t = WarpFree.registrationDoneAtElapsed") &&
                ensure.contains("if (t >= buildStart) regDoneAt.compareAndSet(0L, t)"))
        check("(E) failure log names how long registration took",
            ensure.contains(", registration \$regMs"))
        check("(E) budget line names the phase that ran out",
            ensure.contains("WARP build budget (\$phase) reached — the connect stops waiting."))

        // ---------- (v) version ----------
        check("(v) manifest 1.40 / 41 (UPDATED for v1.40)", manifest.contains("android:versionCode=\"43\"") && manifest.contains("android:versionName=\"1.42\""))
        check("(v) About fallback 1.40 (UPDATED for v1.40)", home.contains("?: \"1.42\"") && home.contains("} catch (_: Exception) { \"1.42\" }"))
        check("(v) build.sh 1.40 header + paths (UPDATED for v1.40)",
            buildSh.contains("v1.42, code 43") && buildSh.contains("VER=1.42") && buildSh.contains("/workspace/work/freenet-142/out") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("SKIP_DEBUG:-1"))

        println("== TestV131Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
