package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.30 pins (TestV130Model).
 *
 * Pure JVM: V130Pure (WarpBuildBudgetPure, PsiphonWarpGatePure,
 * MasqueRekeyPure, ConnectIpStats) compiles and runs for real; the
 * Android wiring (SimpleConnect, PsiphonConnect, WarpFree, AetherCli)
 * is pinned by exact anchors in the live tree. Expect 0 FAIL.
 * Evidence: device log xbWd (2026-12-07 04:20–04:27 Tehran).
 */
object TestV130Model {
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
        val S = "src/com/renamer/"
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val simple = read(S + "SimpleConnect.kt")
        val connect = read(S + "PsiphonConnect.kt")
        val warpFree = read(S + "WarpFree.kt")
        val cli = read(S + "AetherCli.kt")
        val home = read(S + "SimpleHomeActivity.kt")

        val D = PsiphonMethodsPure.METHOD_DIRECT
        val C = PsiphonMethodsPure.METHOD_CDN
        val CO = PsiphonMethodsPure.METHOD_CONDUIT
        val A = PsiphonMethodsPure.METHOD_AUTO

        // ---------- (1) Psiphon-only modes never wait on WARP ----------
        check("(1) home سایفون + cdn (Akamai/Fastly/Bunny/edge) does NOT build WARP up front",
            !PsiphonWarpGatePure.homePickNeedsWarpUpFront("psiphon", C))
        check("(1) home سایفون + conduit does NOT build WARP up front",
            !PsiphonWarpGatePure.homePickNeedsWarpUpFront("psiphon", CO))
        check("(1) home سایفون + Psiphon-auto does NOT build WARP up front",
            !PsiphonWarpGatePure.homePickNeedsWarpUpFront("psiphon", A))
        check("(1) home سایفون + direct (= the WARP chain) still builds WARP",
            PsiphonWarpGatePure.homePickNeedsWarpUpFront("psiphon", D))
        check("(1) home وارپ (plain or + exit) builds WARP",
            PsiphonWarpGatePure.homePickNeedsWarpUpFront("warp", C) && PsiphonWarpGatePure.homePickNeedsWarpUpFront("warp", D))
        check("(1) Psiphon-auto with NO WARP record dials CDN only (direct/chain skipped)",
            PsiphonWarpGatePure.autoMethodOrder(false) == listOf(C))
        check("(1) Psiphon-auto WITH a WARP record keeps direct→cdn",
            PsiphonWarpGatePure.autoMethodOrder(true) == PsiphonMethodsPure.AUTO_METHOD_ORDER)
        check("(1) chain leg: an attempt inside Psiphon-auto (override set) never builds WARP",
            !PsiphonWarpGatePure.legMayBuildWarp("psiphon", A, D, false))
        check("(1) chain leg: explicit Psiphon direct may build WARP (once)",
            PsiphonWarpGatePure.legMayBuildWarp("psiphon", D, null, false) &&
                !PsiphonWarpGatePure.legMayBuildWarp("psiphon", D, null, true))
        check("(1) chain leg: وارپ + exit may build WARP; auto home never builds in the leg",
            PsiphonWarpGatePure.legMayBuildWarp("warp", C, D, false) &&
                !PsiphonWarpGatePure.legMayBuildWarp("auto", D, null, false))
        check("(1) chain leg: a build that already failed this tap is never repeated",
            !PsiphonWarpGatePure.legMayBuildWarp("warp", C, D, true))
        check("(1) connectHome gates the up-front build on PsiphonWarpGatePure",
            simple.contains("PsiphonWarpGatePure.homePickNeedsWarpUpFront(homeMethod(ctx), PsiphonOptions.psiphonMethod(ctx))") &&
                simple.contains("First connect: Psiphon-only method — WARP is not built and never waited on."))
        check("(1) connectHome resets the per-tap WARP flag and the stale failure line",
            simple.contains("        warpBuildFailedThisTap = false\n        try { PsiphonConnect.setFailureUserText(\"\") } catch (_: Exception) {}"))
        check("(1) Psiphon-auto uses autoMethodOrder(hasWarpRecord)",
            connect.contains("val order = PsiphonWarpGatePure.autoMethodOrder(hasWarpRecord)") &&
                connect.contains("for (candidate in order) {") &&
                !connect.contains("for (candidate in PsiphonMethodsPure.AUTO_METHOD_ORDER)"))
        check("(1) raiseWarpLeg builds WARP only via legMayBuildWarp (no unconditional ensureWarpExists) (UPDATED for v1.43: + the ladder leg cap)",
            connect.contains("PsiphonWarpGatePure.legMayBuildWarp(") &&
                !connect.contains("WarpFree.loadAll(ctx).isNotEmpty() ||\n                SimpleConnect.ensureWarpExists") &&
                connect.contains("raiseWarpLeg(ctx, log, startedAt, budgetMs, methodOverride,"))
        check("(1) CDN dial path itself has no WARP dependency (unchanged v1.21 gate)",
            connect.contains("val chained = runMethod == PsiphonMethodsPure.METHOD_DIRECT"))

        // ---------- (2) bounded WARP build + clear Persian message ----------
        check("(2) build budget is 120 s (v1.29: ~309 s in xbWd)", WarpBuildBudgetPure.BUILD_BUDGET_MS == 120_000L)
        check("(2) expired at/after the budget, not before",
            !WarpBuildBudgetPure.expired(0L, 119_999L) && WarpBuildBudgetPure.expired(0L, 120_000L))
        check("(2) remainingMs never negative",
            WarpBuildBudgetPure.remainingMs(0L, 500_000L) == 0L && WarpBuildBudgetPure.remainingMs(0L, 20_000L) == 100_000L)
        check("(2) the died-after-enrollment retry runs only with ≥ 30 s left",
            WarpBuildBudgetPure.mayRetry(0L, 90_000L) && !WarpBuildBudgetPure.mayRetry(0L, 90_001L))
        check("(2) Persian failure line names the 2-minute cap and points to Psiphon",
            WarpBuildBudgetPure.failMessageFa(true).contains("۲ دقیقه") &&
                WarpBuildBudgetPure.failMessageFa(true).contains("سایفون") &&
                WarpBuildBudgetPure.failMessageFa(false).contains("سایفون"))
        check("(2) English twin exists for both",
            WarpBuildBudgetPure.failMessageEn(true).contains("2 minutes") && WarpBuildBudgetPure.failMessageEn(false).contains("Psiphon"))
        val ensure = simple.substringAfter("fun ensureWarpExists(ctx: Context, onStatus: (String) -> Unit): Boolean {")
            .substringBefore("private fun scheduleRekeyIfWarranted")
        check("(2) ensureWarpExists: fetch runs on its own thread, waited at most the (v1.31: phase) budget + grace (UPDATED for v1.31)",
            ensure.contains("if (graceEnd == 0L) graceEnd = now + WarpBuildBudgetPure.UNWIND_GRACE_MS") &&
                ensure.contains("done.await(250L, java.util.concurrent.TimeUnit.MILLISECONDS)") &&
                ensure.contains("\"warp-build\""))
        check("(2) ensureWarpExists: the fetch's isCancelled includes the budget",
            ensure.contains("val stop = { cancelled || overBudget() }") && ensure.contains("isCancelled = stop)"))
        check("(2) ensureWarpExists: failure sets the per-tap flag + lastFailureUserText + status",
            ensure.contains("warpBuildFailedThisTap = true") &&
                ensure.contains("PsiphonConnect.setFailureUserText(shown)") &&
                ensure.contains("onStatus(shown)"))
        check("(2) ensureWarpExists: never rebuilds in a tap that already failed",
            ensure.contains("if (warpBuildFailedThisTap) {") && ensure.contains("WARP build already failed in this tap — not rebuilding."))
        check("(2) retry gate keeps the v1.17 fingerprint AND the (v1.31: phase) budget (UPDATED for v1.31)",
            ensure.contains("WarpFetchRetryPure.diedAfterEnrollment(enrolled, records, fetchMs) &&\n                WarpBuildPhasePure.mayRetry(buildStart, regDone(), SystemClock.elapsedRealtime())"))
        check("(2) failure log carries the connect-ip 400/200 evidence",
            ensure.contains("connect-ip 400=\${ConnectIpStats.count400} on \${ConnectIpStats.distinct400()} gateway(s), 200=\${ConnectIpStats.count200}"))
        check("(2) home UI shows lastFailureUserText on a failed connect (unchanged path)",
            home.contains("val reason = try { PsiphonConnect.lastFailureUserText } catch (_: Exception) { \"\" }"))

        // ---------- (3) auto continues on Psiphon after a failed WARP build ----------
        check("(3) auto continues without WARP unless cancelled",
            PsiphonWarpGatePure.autoContinuesWithoutWarp(false) && !PsiphonWarpGatePure.autoContinuesWithoutWarp(true))
        check("(3) fallback Psiphon method is cdn (no WARP leg)", PsiphonWarpGatePure.fallbackPsiphonMethod() == C)
        check("(3) runFirstRunConnect no longer returns on a WARP failure (continues to scan + pick)",
            simple.contains("First connect: WARP build failed — continuing with Psiphon without WARP (the next tap retries WARP).") &&
                !simple.contains("\"First connect: WARP build failed — the next tap retries.\""))
        check("(3) UPDATED for v1.43: a failed WARP build never ends global auto — the ladder runs without WARP (step 1 skipped: no WARP record)",
            simple.contains("ladder step 1 (WARP+Psiphon) are skipped; the Psiphon ladder runs without WARP") &&
                AutoLadderPure.skipReason(AutoLadderPure.StepKind.WARP_PSIPHON, false, 5, "") == "no WARP record")

        // ---------- (4) MASQUE rekey on repeated connect-ip 400 ----------
        val now = 10L * 24 * 3600 * 1000
        check("(4) rekey: ≥6 distinct 400 gateways and zero 200 → yes",
            MasqueRekeyPure.shouldRekey(6, 0, 0L, now))
        check("(4) rekey: xbWd shape (400s but 200 on 162.159.199.2 / 198.2) → NO",
            !MasqueRekeyPure.shouldRekey(9, 2, 0L, now))
        check("(4) rekey: fewer than 6 distinct gateways → no", !MasqueRekeyPure.shouldRekey(5, 0, 0L, now))
        check("(4) rekey: at most once per 24 h",
            !MasqueRekeyPure.shouldRekey(8, 0, now - 3_600_000L, now) &&
                MasqueRekeyPure.shouldRekey(8, 0, now - MasqueRekeyPure.COOLDOWN_MS, now))
        ConnectIpStats.reset()
        listOf("162.159.193.1", "162.159.195.1", "162.159.198.1").forEach { ip ->
            ConnectIpStats.onLine("INFO  aether] [+] using cloudflare edge $ip:443")
            ConnectIpStats.onLine("INFO  aether::masque_h2] [h2] connect-ip status: 400")
        }
        ConnectIpStats.onLine("INFO  aether] [+] using cloudflare edge 162.159.193.1:1701")
        ConnectIpStats.onLine("INFO  aether::masque_h2] [h2] connect-ip status: 400")
        ConnectIpStats.onLine("INFO  aether] [+] using cloudflare edge 162.159.199.2:443")
        ConnectIpStats.onLine("INFO  aether::masque_h2] [h2] connect-ip status: 200")
        ConnectIpStats.addGateway400("162.159.192.1")
        check("(4) ConnectIpStats: distinct gateways by IP (port ignored), 200 counted",
            ConnectIpStats.distinct400() == 4 && ConnectIpStats.count400 == 5 && ConnectIpStats.count200 == 1)
        ConnectIpStats.reset()
        check("(4) ConnectIpStats.reset clears everything",
            ConnectIpStats.distinct400() == 0 && ConnectIpStats.count400 == 0 && ConnectIpStats.count200 == 0)
        check("(4) AetherCli feeds every output line to ConnectIpStats",
            cli.contains("try { ConnectIpStats.onLine(line) } catch (_: Exception) {}"))
        check("(4) WarpFree resets the stats at fetch start and the Xray lane reports its 400s per gateway",
            warpFree.contains("try { ConnectIpStats.reset() } catch (_: Exception) {}") &&
                warpFree.contains("try { ConnectIpStats.addGateway400(g.ip) } catch (_: Exception) {}"))
        check("(4) rekey is the in-place PATCH (enrollMasque, same device), scheduled for the NEXT build",
            simple.contains("WarpIdentity.enrollMasque(ctx, \"main\", existing, null, ip, sni)") &&
                simple.contains("putBoolean(PREF_REKEY_PENDING, true)") &&
                simple.contains("maybeRunPendingRekey(ctx)"))

        // ---------- (5) WARP engine untouched ----------
        check("(5) fetch's own clocks unchanged (240 s test phase) — the cap lives in the connect",
            warpFree.contains("val testDeadlineMs = System.currentTimeMillis() + 240_000L"))

        // ---------- (v) version ----------
        check("(v) manifest 1.40 / 41 (UPDATED for v1.40)", manifest.contains("android:versionCode=\"47\"") && manifest.contains("android:versionName=\"1.46\""))
        check("(v) About fallback 1.40 (UPDATED for v1.40)", home.contains("?: \"1.46\"") && home.contains("} catch (_: Exception) { \"1.46\" }"))
        check("(v) build.sh 1.40 header + paths (UPDATED for v1.40)",
            buildSh.contains("v1.46, code 47") && buildSh.contains("VER=1.46") && buildSh.contains("/workspace/work/freenet-146/out"))

        println("== TestV130Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
