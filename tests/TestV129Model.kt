package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.29 pins (TestV129Model).
 *
 * Pure JVM: V129Pure (LocationListPure, RegionMissPure,
 * LiveSwitchPlanPure, SwitchRefreshPure, VpnScanGatePure) compiles and
 * runs for real; the Android wiring (SimpleConnect, PsiphonConnect,
 * PsiphonVpnService, PsiphonAutoScanner, SimpleHomeActivity,
 * VpnDetect, QuickConnect) is pinned by exact anchors in the live tree.
 * Expect 0 FAIL.
 */
object TestV129Model {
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
        val service = read(S + "PsiphonVpnService.kt")
        val scanner = read(S + "PsiphonAutoScanner.kt")
        val home = read(S + "SimpleHomeActivity.kt")
        val detect = read(S + "VpnDetect.kt")
        val quick = read(S + "QuickConnect.kt")

        // ---------- (1) plain WARP change-location ----------
        check("(1) plain WARP + country = RECONNECT (never the Psiphon in-place path)",
            LiveSwitchPlanPure.plan(false, "DE", "") == LiveSwitchPlanPure.Plan.RECONNECT)
        check("(1) plain WARP + same cc as the WARP exit is STILL a reconnect (WARP exit cc is not a Psiphon exit)",
            LiveSwitchPlanPure.plan(false, "DE", "DE") == LiveSwitchPlanPure.Plan.RECONNECT)
        check("(1) plain WARP + «عادی» = NOOP", LiveSwitchPlanPure.plan(false, "normal", "") == LiveSwitchPlanPure.Plan.NOOP)
        check("(1) plain WARP + auto = RECONNECT", LiveSwitchPlanPure.plan(false, "auto", "") == LiveSwitchPlanPure.Plan.RECONNECT)
        check("(1) chain + «عادی» = RECONNECT (to plain WARP)", LiveSwitchPlanPure.plan(true, "normal", "DE") == LiveSwitchPlanPure.Plan.RECONNECT)
        check("(1) Psiphon session + other country = IN_PLACE", LiveSwitchPlanPure.plan(true, "FR", "DE") == LiveSwitchPlanPure.Plan.IN_PLACE)
        check("(1) Psiphon session + same country = NOOP", LiveSwitchPlanPure.plan(true, "de", "DE") == LiveSwitchPlanPure.Plan.NOOP)
        check("(1) Psiphon session + auto = IN_PLACE", LiveSwitchPlanPure.plan(true, "auto", "DE") == LiveSwitchPlanPure.Plan.IN_PLACE)
        check("(1) outcome: new ok = SWITCHED", LiveSwitchPlanPure.outcome(true, false) == PsiphonSwitchPure.SwitchOutcome.SWITCHED)
        check("(1) outcome: REVERTED only when the old session re-verified alive",
            LiveSwitchPlanPure.outcome(false, true) == PsiphonSwitchPure.SwitchOutcome.REVERTED && LiveSwitchPlanPure.outcome(false, false) == PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP)
        check("(1) verdict: auto / blank accept any exit; a code must match",
            LiveSwitchPlanPure.verdictMatches("auto", "NL") && LiveSwitchPlanPure.verdictMatches("", "NL") &&
                LiveSwitchPlanPure.verdictMatches("de", "DE") && !LiveSwitchPlanPure.verdictMatches("DE", "NL"))
        check("(1) SimpleConnect.switchExit plans first and routes RECONNECT to reconnectSwitch",
            simple.contains("when (LiveSwitchPlanPure.plan(livePsiphon, newCode, liveExit)) {") &&
                simple.contains("LiveSwitchPlanPure.Plan.RECONNECT -> return reconnectSwitch(ctx, newCode)"))
        check("(1) REVERTED needs connected| + fresh heartbeat (no more isConnected()-only mapping)",
            simple.contains("val oldAlive = !switched && psiphonSessionVerifiedAlive(ctx)") &&
                simple.contains("PsiphonConnect.status(ctx).startsWith(\"connected|\") && PsiphonConnect.isHeartbeatFresh(ctx)") &&
                !simple.contains("try { isConnected(ctx) } catch (_: Exception) { false } -> PsiphonSwitchPure.SwitchOutcome.REVERTED"))
        check("(1) gave up = full disconnect (honest «not connected», no orphan TUN)",
            simple.contains("if (outcome == PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP) {") &&
                simple.contains("try { VpnActionReceiver.disconnect(ctx) } catch (_: Throwable) {}"))
        check("(1) reconnectSwitch really restores the old exit with a second connectHome",
            simple.contains("setHomeExit(ctx, newCode)") && simple.contains("setHomeExit(ctx, oldExit)") &&
                simple.contains("val restored = try { connectHome(ctx) {} } catch (_: Throwable) { false }"))
        check("(1) PsiphonConnect.switchExit refuses without a live Psiphon session BEFORE any SWITCH_EXIT / stop",
            connect.indexOf("تغییر لوکیشن درجا رد شد") in 1 until connect.indexOf("بدون قطع — تونل سر جایش می‌ماند"))
        check("(1) switch verdict uses verdictMatches", connect.contains("if (LiveSwitchPlanPure.verdictMatches(code, got)) return true"))
        check("(1) home: connected pick consults LiveSwitchPlanPure before decidePick",
            home.indexOf("when (LiveSwitchPlanPure.plan(livePsiphon, picked, liveExit)) {") in 1 until
                home.indexOf("when (PsiphonSwitchPure.decidePick(picked, liveExit, connected, connecting, dialable)) {"))

        // ---------- (2) post-switch refresh ----------
        check("(2) exit code from the connected| status, else requested",
            SwitchRefreshPure.exitCodeAfterSwitch("connected|France|FR", "DE") == "FR" &&
                SwitchRefreshPure.exitCodeAfterSwitch("connecting|x", "de") == "DE" &&
                SwitchRefreshPure.exitCodeAfterSwitch("", "auto") == "")
        check("(2) exit NAME is the new code's name (never the old)",
            SwitchRefreshPure.exitNameAfterSwitch("FR") { PsiphonRegions.name(it) } == "France" &&
                SwitchRefreshPure.exitNameAfterSwitch("") { "x" } == "")
        check("(2) stats reset after a switch", SwitchRefreshPure.statsReset(true) == SwitchRefreshPure.StatsReset(true, true, true) &&
            SwitchRefreshPure.statsReset(false) == SwitchRefreshPure.StatsReset(false, false, false))
        check("(2) ROOT CAUSE gone: switch no longer stamps the OLD name",
            !connect.contains("SessionHistory.setExit(ctx, \"\", newCode,\n                        sess.exitCountry, \"\", sess.startMs)") &&
                connect.contains("SessionHistory.setExit(ctx, \"\", code, name, \"\", sess.startMs)"))
        check("(2) old ping cleared + re-measured through the new exit",
            connect.contains("QuickConnect.clearPing(ctx)") && connect.contains("\"psiphon-switch-ping\"") &&
                quick.contains("fun clearPing(ctx: Context)") && quick.contains(".remove(KEY_PING).apply()"))
        check("(2) home drops held speeds + repaints both boxes on SWITCHED",
            home.contains("heldSpeeds = null; heldSpeedsAtMs = 0L") && home.contains("SimpleConnect.lastSwitchWasReconnect"))
        check("(2) notification: reset gen bumped + immediate notify on switch success",
            service.contains("notifResetGen++") && service.contains("if (seenResetGen != notifResetGen) {") &&
                // UPDATED for v1.33: every post goes through the gated postNotif
                service.contains("postNotif(buildLiveNotification(-1L, -1L, -1L))"))

        // ---------- (3) full location list ----------
        val want = listOf("AU", "AT", "BE", "CA", "CZ", "DK", "FR", "DE", "IN", "ID", "IE", "IT",
            "JP", "NL", "NO", "PL", "RO", "RS", "SG", "ES", "SE", "CH", "GB", "US")
        check("(3) the screenshots' 24 countries, in their order", LocationListPure.FULL == want)
        check("(3) list order = sorted by English name",
            LocationListPure.FULL.map { PsiphonRegions.name(it) } == LocationListPure.FULL.map { PsiphonRegions.name(it) }.sorted())
        check("(3) every listed code has a flag + name",
            LocationListPure.FULL.all { PsiphonRegions.flag(it).isNotBlank() && PsiphonRegions.name(it) != it })
        check("(3) Finland stays out (v1.28 FI fix in spirit)", !LocationListPure.isListed("FI"))
        val methods = listOf("direct", "cdn", "auto", "conduit", "akamai", "fastly", "bunny", "cdnedge", "warp")
        check("(3) SAME full list for every method", methods.all { LocationListPure.pickerCodes(it) == want })
        check("(3) home picker uses the full list (no per-method filter)",
            home.contains("val codes = LocationListPure.pickerCodes(pickMethod)") &&
                !home.contains("val codes = ExitPickPure.pickable(PsiphonRegions.options(live), pickMethod, live, pickDialable)"))
        check("(3) region-miss messages are clear Persian",
            RegionMissPure.cdnRegionMissFa("Akamai", "JP", "Japan") == "کشور Japan روی Akamai سرور ندارد — یک کشور دیگر یا «خودکار» را انتخاب کنید" &&
                RegionMissPure.switchNoServerFa("JP", "Japan") == "کشور Japan برای روش فعلی سرور ندارد — اتصال فعلی حفظ شد")
        check("(3) fail fast: list refresh only when the provider has NO entry at all",
            !RegionMissPure.shouldRefreshList(12, 0) && RegionMissPure.shouldRefreshList(0, 0) && !RegionMissPure.shouldRefreshList(0, 3))
        check("(3) never dial 0 candidates", RegionMissPure.mustNotDial(0) && !RegionMissPure.mustNotDial(-1) && !RegionMissPure.mustNotDial(4))
        check("(3) connect: refresh is GONE from the connect path (UPDATED for v1.39, B7 — the list is bundled fresh; no S3 fetch on the dial) + region-miss message still wired",
            !connect.contains("RegionMissPure.shouldRefreshList(entries.size, dialable)) {") &&
                !connect.contains("PsiphonRemoteList.refreshIfStale") &&
                connect.contains("RegionMissPure.cdnRegionMissFa(display, exit.uppercase(), exitName)"))
        check("(3) direct/chain region miss still falls back loudly (v1.28 kept)",
            connect.contains("ExitPickPure.fallbackNoticeFa(exit, exitName)") && connect.contains("egressOverride = exitForDial,"))
        check("(3) switch refusal names the country, keeps the connection",
            home.contains("RegionMissPure.switchNoServerFa(picked, nm)"))

        // ---------- (4) scanner only without a VPN ----------
        check("(4) vpnActive: own OR active OR any network",
            VpnScanGatePure.vpnActive(true, false, false) && VpnScanGatePure.vpnActive(false, true, false) &&
                VpnScanGatePure.vpnActive(false, false, true) && !VpnScanGatePure.vpnActive(false, false, false))
        check("(4) mayScan only with no VPN", VpnScanGatePure.mayScan(false) && !VpnScanGatePure.mayScan(true))
        check("(4) row status while a VPN is on", VpnScanGatePure.rowStatus(true, "x") == "غیرفعال — VPN روشن است" &&
            VpnScanGatePure.rowStatus(false, "اسکن شده") == "اسکن شده")
        check("(4) aborted report text", VpnScanGatePure.reportTextFa("vpn-on", false) == VpnScanGatePure.ABORTED_FA &&
            VpnScanGatePure.reportTextFa(null, false) == null)
        check("(4) VpnDetect: TRANSPORT_VPN on active + all networks + own session",
            detect.contains("cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }") &&
                detect.contains("cm.allNetworks.any") && detect.contains("NetworkCapabilities.TRANSPORT_VPN") &&
                detect.contains("VpnScanGatePure.vpnActive(own, active, any)"))
        check("(4) scanner: guarded entry refusal + watcher in all three UI scans",
            scanner.split("if (guardVpn && VpnDetect.isAnyVpnActive(appCtx)) {").size - 1 == 3 &&
                scanner.split("if (guardVpn) startVpnWatcher(appCtx)").size - 1 == 3)
        check("(4) watcher aborts on a VPN coming up; nothing written after",
            scanner.contains("if (!vpnAbort && VpnDetect.isAnyVpnActive(appCtx)) {") &&
                scanner.contains("if (vpnStop()) return ScanReport(verifiedAnything = false, error = VpnScanGatePure.ERROR_VPN_ON, quick = true)") &&
                scanner.contains("if (isCancelled()) return ScanReport(verifiedAnything = false, error = VpnScanGatePure.ERROR_VPN_ON)"))
        check("(4) home: every Scanner-section call is guarded (UPDATED for v1.39 — runProviderScan deleted, so the provider-scoped calls are gone; the two manual-scan entries stay guarded)",
            home.contains("PsiphonAutoScanner.quickTest(ctx, null, guardVpn = true,") &&
                home.contains("PsiphonAutoScanner.scanAndFill(ctx, guardVpn = true,") &&
                home.contains("private fun runManualPsiphonScan(") &&
                !home.contains("PsiphonAutoScanner.quickTest(ctx, provider, guardVpn = true,") &&
                !home.contains("PsiphonAutoScanner.scanCdnProvider(ctx, provider, guardVpn = true,"))
        check("(4) home: tap refused with the Persian message while any VPN is on (both scan rows + WARP rescan)",
            home.split("if (VpnDetect.isAnyVpnActive(ctx)) {").size - 1 == 2 &&
                home.contains("if (VpnDetect.isAnyVpnActive(this)) {") && home.contains("VpnScanGatePure.BLOCKED_FA"))
        check("(4) WARP rescan: refused + results dropped if a VPN came up",
            simple.contains("onDone(WarpRescanResult(null, 0, 0, 0, \"vpn\")); return") &&
                simple.contains("result = WarpRescanResult(null, 0, 0, candidates.size, \"vpn-aborted\")"))
        check("(4) background engine refreshes are NOT gated (CDN connect paths unchanged)",
            scanner.contains("scanAndFill(appCtx,\n                        { fa, en -> try { log(\"Psiphon re-scan: \$fa\") } catch (_: Exception) {} },"))

        // ---------- (v) version ----------
        check("(v) manifest 1.47 / 48 (UPDATED for v1.47)", manifest.contains("android:versionCode=\"50\"") && manifest.contains("android:versionName=\"1.49\""))
        check("(v) About fallback 1.47 (UPDATED for v1.47)", home.contains("?: \"1.49\"") && home.contains("} catch (_: Exception) { \"1.49\" }"))
        check("(v) build.sh 1.40 paths + v1 signing off + no debug default (UPDATED for v1.40)",
            buildSh.contains("VER=1.49") && buildSh.contains("/workspace/work/freenet-149/out") /* UPDATED for v1.30 */ &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("if [ \"\${SKIP_DEBUG:-1}\" != \"1\" ]; then"))

        println("== TestV129Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
