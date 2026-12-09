package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.28 pins (TestV128Model).
 *
 * Pure JVM: V128Pure (UpdateDialogPure, UpdateSignPure,
 * PublicDownloadPure, ConnectRetryPure, EdgeStrictPure,
 * AutoTierMemoryPure, ExitPickPure, DisconnectUiPure, NotifTextPure)
 * compiles and runs for real; the Android wiring (AppUpdater,
 * AppUpdateService, VpnActionService, PsiphonConnect,
 * PsiphonVpnService, Tun2proxyHostService, SimpleHomeActivity,
 * manifest) is pinned by exact anchors in the live tree.
 * Expect 0 FAIL.
 */
object TestV128Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    /** A server-entry hex line: "<ip> <port> <tag> <key> <json>". */
    private fun entry(json: String): String {
        val s = "1.2.3.4 443 tag key $json"
        return s.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val updater = read(S + "AppUpdater.kt")
        val dlSvc = read(S + "AppUpdateService.kt")
        val actSvc = read(S + "VpnActionService.kt")
        val receiver = read(S + "VpnActionReceiver.kt")
        val notif = read(S + "VpnNotification.kt")
        val connect = read(S + "PsiphonConnect.kt")
        val config = read(S + "PsiphonConfig.kt")
        val service = read(S + "PsiphonVpnService.kt")
        val tunHost = read(S + "Tun2proxyHostService.kt")
        val home = read(S + "SimpleHomeActivity.kt")

        // ---------- (1) update dialog stays until complete ----------
        check("(1) dialog not cancelable (pure const)", !UpdateDialogPure.DIALOG_CANCELABLE)
        check("(1) downloading: only «لغو دانلود»",
            UpdateDialogPure.buttons("DOWNLOADING") == setOf(UpdateDialogPure.Btn.CANCEL_DOWNLOAD))
        check("(1) done: install + close",
            UpdateDialogPure.buttons("DONE") == setOf(UpdateDialogPure.Btn.INSTALL, UpdateDialogPure.Btn.CLOSE))
        check("(1) failed: retry + close",
            UpdateDialogPure.buttons("FAILED") == setOf(UpdateDialogPure.Btn.RETRY, UpdateDialogPure.Btn.CLOSE))
        check("(1) dialog wiring: setCancelable(false) + no outside-tap dismiss",
            home.contains(".setCancelable(UpdateDialogPure.DIALOG_CANCELABLE)") &&
                home.contains("dialog.setCanceledOnTouchOutside(false)"))
        check("(1) close button hidden while downloading (per-phase buttons)",
            home.contains("UpdateDialogPure.buttons(s.phase.name)") &&
                home.contains("dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.visibility"))
        check("(1) explicit cancel keeps the old version (cancelDownload + message)",
            home.contains("AppUpdater.cancelDownload()") && home.contains("نسخهٔ فعلی برنامه بدون تغییر می‌ماند"))

        // ---------- (2) background download ----------
        check("(2) reattach: running download re-attaches",
            UpdateDialogPure.shouldReattach("DOWNLOADING", false, true))
        check("(2) reattach: finished + not closed re-attaches",
            UpdateDialogPure.shouldReattach("DONE", false, false))
        check("(2) reattach: never over a showing dialog / after close",
            !UpdateDialogPure.shouldReattach("DOWNLOADING", true, false) && !UpdateDialogPure.shouldReattach("DONE", false, true) &&
                !UpdateDialogPure.shouldReattach("FAILED", false, false))
        check("(2) notif text fa/en",
            UpdateDialogPure.notifText(42, 1024L * 1024 * 21, 1024L * 1024 * 42, true) == "42٪ — 21.0 / 42.0 MB" &&
                UpdateDialogPure.notifText(5, 0, 0, false) == "5% — 0.0 MB")
        check("(2) notif throttle", UpdateDialogPure.notifDue(0L, 1000L, true) &&
            !UpdateDialogPure.notifDue(900L, 1000L, true) && !UpdateDialogPure.notifDue(0L, 5000L, false))
        check("(2) startDownload starts the foreground keeper",
            updater.contains("AppUpdateService.start(app)\n        io.execute { runDownload("))
        check("(2) service: foreground specialUse + wake lock + cancel action",
            dlSvc.contains("ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE") &&
                dlSvc.contains("PowerManager.PARTIAL_WAKE_LOCK") && dlSvc.contains("AppUpdater.cancelDownload()") &&
                dlSvc.contains(".setProgress(100, s.percent.coerceIn(0, 100)"))
        check("(2) manifest declares AppUpdateService (specialUse + subtype)",
            manifest.contains("android:name=\"com.renamer.AppUpdateService\"") &&
                manifest.contains("android:value=\"app_update_download\""))
        check("(2) onResume re-attaches the dialog", home.contains("reattachUpdateDialog()\n            AppUpdater.resumePendingInstall(this)"))

        // ---------- (3) signing certificate compare ----------
        val rel = "b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7"
        val dbg = "d9e440da00000000000000000000000000000000000000000000000000000000"
        check("(3) same cert = MATCH", UpdateSignPure.verdict(listOf(rel), listOf(rel.uppercase())) == UpdateSignPure.Verdict.MATCH)
        check("(3) debug vs release = MISMATCH", UpdateSignPure.verdict(listOf(rel), listOf(dbg)) == UpdateSignPure.Verdict.MISMATCH)
        check("(3) rotation history overlap = MATCH", UpdateSignPure.verdict(listOf(rel), listOf(dbg, rel)) == UpdateSignPure.Verdict.MATCH)
        check("(3) unreadable side = UNKNOWN (never blocks)",
            UpdateSignPure.verdict(emptyList(), listOf(rel)) == UpdateSignPure.Verdict.UNKNOWN &&
                UpdateSignPure.verdict(listOf(rel), emptyList()) == UpdateSignPure.Verdict.UNKNOWN)
        check("(3) colon hex normalised", UpdateSignPure.norm("DA:2F:01") == "da2f01")
        check("(3) hex()", UpdateSignPure.hex(byteArrayOf(0, 15, -1)) == "000fff")
        check("(3) Persian message exact",
            UpdateSignPure.MISMATCH_FA == "نسخه نصب‌شده با کلید دیگری امضا شده؛ یک بار حذف و نصب کنید")
        check("(3) install() compares GET_SIGNING_CERTIFICATES before the installer",
            updater.contains("PackageManager.GET_SIGNING_CERTIFICATES") &&
                updater.contains("if (verdict == UpdateSignPure.Verdict.MISMATCH) {") &&
                updater.indexOf("signatureVerdict(app, f)") < updater.indexOf("val uri = publicUri ?: ApkProvider.uriFor(app, f)"))
        check("(3) UI shows the mismatch dialog with an uninstall button",
            home.contains("private fun onInstallBlocked(code: String)") && home.contains("Intent.ACTION_DELETE"))

        // ---------- (4) public Downloads ----------
        check("(4) display name + path", PublicDownloadPure.displayName("1.28") == "FreeNet2026-simple-1.28.apk" &&
            PublicDownloadPure.visiblePath("1.28") == "Download/FreeNet2026-simple-1.28.apk")
        check("(4) MediaStore from API 29", PublicDownloadPure.useMediaStore(29) && !PublicDownloadPure.useMediaStore(28))
        check("(4) MediaStore.Downloads insert with IS_PENDING + RELATIVE_PATH",
            updater.contains("MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)") &&
                updater.contains("put(MediaStore.Downloads.IS_PENDING, 1)") &&
                updater.contains("put(MediaStore.Downloads.RELATIVE_PATH, PublicDownloadPure.RELATIVE_PATH)"))
        check("(4) published only AFTER the v1.27 integrity check + rename",
            updater.indexOf("if (!integrityOk(ctx, part, version, sha)) {") < updater.indexOf("try { publishToDownloads(ctx, finalFile, version) }"))
        check("(4) installs from the public copy only when its SHA-256 equals the verified file",
            updater.contains("if (got != null && got.equals(want, ignoreCase = true)) return uri"))
        check("(4) legacy storage permission capped at API 28",
            manifest.contains("android.permission.WRITE_EXTERNAL_STORAGE\" android:maxSdkVersion=\"28\""))

        // ---------- (6/11/13) one retry inside one tap ----------
        check("(6) overall budget raised for a 60 s caller", ConnectRetryPure.overallBudget(60_000L) == 80_000L &&
            ConnectRetryPure.overallBudget(20_000L) == 20_000L)
        check("(6) first attempt capped", ConnectRetryPure.firstAttemptBudget(80_000L) == ConnectRetryPure.FIRST_ATTEMPT_MS)
        check("(6) retry only after a real dial, not cancelled, with room",
            ConnectRetryPure.shouldRetry(true, false, 28_000L, 80_000L) &&
                !ConnectRetryPure.shouldRetry(false, false, 1_000L, 80_000L) &&
                !ConnectRetryPure.shouldRetry(true, true, 1_000L, 80_000L) &&
                !ConnectRetryPure.shouldRetry(true, false, 70_000L, 80_000L))
        check("(6) connect() routes through connectWithRetry; cdn auto ladder unwrapped",
            connect.contains("return connectWithRetry(ctx, log, budgetMs, exitOverride, methodOverride)") &&
                connect.contains("!ConnectRetryPure.retryAllowed(budgetMs)) {\n            return connectOneMethod(") &&
                ConnectRetryPure.retryAllowed(60_000L) && !ConnectRetryPure.retryAllowed(45_000L))
        check("(6) attempt 2 forces a fresh pair verify",
            connect.contains("forceFreshVerify = true") &&
                connect.contains("} else if (!forceFreshVerify && storedPairs.isNotEmpty() && PsiphonAutoScanner.preresolveFresh(ctx) &&"))
        check("(11) a WARP-leg failure counts as a real attempt",
            connect.contains("lastAttemptReachedDial = true\n            val legUp = raiseWarpLeg("))
        check("(13) switch: 2 attempts for the new exit before revert", ConnectRetryPure.SWITCH_ATTEMPTS == 2 &&
            connect.contains("for (attempt in 1..ConnectRetryPure.SWITCH_ATTEMPTS) {"))
        check("(13) service reports the switch verdict; main reads it",
            service.contains("PsiphonConnect.SWITCH_RESULT_FILE") && connect.contains("if (sr == \"fail|\$switchId\") {"))

        // ---------- (8) edge strict ----------
        val akamai = entry("{\"region\":\"US\",\"capabilities\":[\"FRONTED-MEEK\"],\"frontingProviderID\":\"BACEC04E64813F2B\",\"meekFrontingAddresses\":[\"a1556.dscd.akamai.net\"]}")
        val fastly = entry("{\"region\":\"JP\",\"capabilities\":[\"FRONTED-MEEK\"],\"frontingProviderID\":\"089D05B86ACE8D3B\",\"meekFrontingAddresses\":[\"j.sni.global.fastly.net\"]}")
        val cf = entry("{\"region\":\"US\",\"capabilities\":[\"FRONTED-MEEK\"],\"frontingProviderID\":\"3DAEA135DE39F57F\",\"meekFrontingAddresses\":[\"200.102.177.69\",\"104.18.164.46\"]}")
        val other = entry("{\"region\":\"US\",\"capabilities\":[\"FRONTED-MEEK\"],\"frontingProviderID\":\"AAAAAAAAAAAAAAAA\",\"meekFrontingAddresses\":[\"x.example.net\"]}")
        check("(8) edge-only entries drop Akamai/Fastly",
            EdgeStrictPure.edgeOnlyEntries(listOf(akamai, fastly, cf, other)) == listOf(cf, other))
        check("(8) IP-literal fronts need no map key", EdgeStrictPure.frontsAreIpLiterals(cf) && !EdgeStrictPure.frontsAreIpLiterals(other))
        check("(8) edge dial entries: never a major front even when its key is in the map",
            EdgeStrictPure.edgeDialEntries(listOf(akamai, fastly, cf, other), setOf("BACEC04E64813F2B", "089D05B86ACE8D3B")) == listOf(cf))
        check("(8) edge dial entries: a mapped non-major provider is dialled",
            EdgeStrictPure.edgeDialEntries(listOf(fastly, other), setOf("AAAAAAAAAAAAAAAA")) == listOf(other))
        check("(8) edge IPs drop Akamai/Fastly/Bunny ranges (CdnPools.detect)",
            EdgeStrictPure.edgeOnlyIps(listOf("151.101.1.1", "104.16.1.1", " "), { CdnPools.detect(it) }).let {
                "151.101.1.1" !in it && it.all { ip -> ip.isNotBlank() }
            })
        check("(8) the edge label is the non-major part", EdgeStrictPure.isEdgeConnection("CDN edge IP") &&
            !EdgeStrictPure.isEdgeConnection("Fastly"))
        check("(8) main + service + ladder + switch use the same rule",
            connect.contains("dialCandidates = EdgeStrictPure.edgeDialEntries(cdnCandidates, keys)") &&
                connect.contains("EdgeStrictPure.edgeDialEntries(edgeCands, keys).isNotEmpty()") &&
                service.split("EdgeStrictPure.edgeDialEntries(").size == 3 &&
                connect.contains("EdgeStrictPure.edgeOnlyEntries(c) else c"))

        // ---------- (9) instant disconnect ----------
        check("(9) background teardown paints disconnected",
            DisconnectUiPure.state(false, true, false, true) == DisconnectUiPure.UiState.DISCONNECTED)
        check("(9) other states unchanged",
            DisconnectUiPure.state(true, false, false, true) == DisconnectUiPure.UiState.DISCONNECTING &&
                DisconnectUiPure.state(false, false, true, false) == DisconnectUiPure.UiState.CONNECTING &&
                DisconnectUiPure.state(false, false, false, true) == DisconnectUiPure.UiState.CONNECTED &&
                DisconnectUiPure.state(false, false, false, false) == DisconnectUiPure.UiState.DISCONNECTED)
        check("(9) tun host: user stop is fast (no 6 s grace)",
            tunHost.contains("stopTun2proxy(fast = true)\n                try { msg.replyTo?.send(Message.obtain(null, MSG_STOPPED))") &&
                tunHost.contains("w.join(if (fast) DisconnectUiPure.TUN_FAST_STOP_JOIN_MS else 4_000L)"))
        check("(9) home: disconnect tap sets teardownInBackground before the worker",
            home.indexOf("teardownInBackground = true") in 1 until home.indexOf("val proven = try { SimpleConnect.disconnectNow(this) }"))
        check("(9) home: a connect tap during teardown is queued",
            home.contains("connectQueuedAfterTeardown = true"))

        // ---------- (10) auto: last winner first ----------
        val plan = CdnFastPathPure.autoTierPlan(emptyMap(), true, true)
        check("(10) memory roundtrip", AutoTierMemoryPure.decode(AutoTierMemoryPure.encode("fastly", 1000L), 2000L) == "fastly")
        check("(10) memory expires after 7 days",
            AutoTierMemoryPure.decode(AutoTierMemoryPure.encode("fastly", 0L), AutoTierMemoryPure.MAX_AGE_MS + 1) == null)
        check("(10) unknown tier ignored", AutoTierMemoryPure.decode("nope|1", 2L) == null)
        check("(10) reorder puts the winner first, keeps the rest",
            AutoTierMemoryPure.reorder(plan, "fastly").map { it.tier } ==
                listOf("fastly") + plan.map { it.tier }.filter { it != "fastly" })
        check("(10) no winner = unchanged", AutoTierMemoryPure.reorder(plan, null) == plan)
        check("(10) UPDATED for v1.44 (bug 5): the ORDER table is never rewritten, but a usable saved winner's step runs first (WINNER_LEADS); no demotion store, no tier memory",
            !connect.contains("AutoTierMemoryPure.reorder(") && !connect.contains("rememberAutoTier(ctx, step.tier)") &&
                !AutoLadderPure.REORDERS && AutoLadderPure.WINNER_LEADS &&
                connect.contains("WinnerLockPure.usableWinnerProviders("))

        // ---------- (12 + 14) exit countries ----------
        check("(12) «وارپ» + exit dials direct", ExitPickPure.effectiveMethod("warp", "cdn") == "direct" &&
            ExitPickPure.effectiveMethod("psiphon", "cdn") == "cdn")
        val live = setOf("AT", "AU", "DE", "NL", "US")
        check("(12) switch set for a live chain = live ∪ bundled-direct (NL allowed)",
            "NL" in ExitPickPure.switchDialable("direct", live, setOf("GB")) &&
                "GB" in ExitPickPure.switchDialable("direct", live, setOf("GB")))
        check("(12) switch set for cdn = bundled fronted only",
            ExitPickPure.switchDialable("cdn", live, setOf("DE", "US")) == setOf("DE", "US"))
        check("(14) picker drops a country with no server (FI)",
            ExitPickPure.pickable(listOf("AT", "FI", "NL"), "direct", live, emptySet()) == listOf("AT", "NL"))
        check("(14) unknown availability never empties the list",
            ExitPickPure.pickable(listOf("AT", "FI"), "direct", emptySet(), emptySet()) == listOf("AT", "FI") &&
                ExitPickPure.pickable(listOf("AT", "FI"), "conduit", live, emptySet()) == listOf("AT", "FI"))
        check("(14) fallback notice names the country", ExitPickPure.fallbackNoticeFa("FI", "Finland").contains("Finland"))
        check("(14) ROOT CAUSE fixed: the dial's exit reaches the config (egressOverride)",
            config.contains("egressOverride: String? = null): String {") &&
                config.contains("val egress = egressOverride?.let { PsiphonMethodsPure.egressForRung(it) }") &&
                connect.contains("egressOverride = exitForDial,"))
        check("(12) switch check uses the LIVE run method",
            home.contains("ExitPickPure.switchDialable(liveMethodForSwitch, live, bundledDialableFor(ctx, liveMethodForSwitch, true))") &&
                !home.contains("PsiphonConfigPure.dialableRegions(PsiphonConfig.serverEntries(ctx), PsiphonOptions.psiphonMethod(ctx))"))
        check("(12) live run method persisted", connect.contains("persistLiveRunMethod(ctx, runMethod)"))

        // ---------- (15) notification ----------
        check("(15) speed formatting", NotifTextPure.speed(-1, true) == "—" && NotifTextPure.speed(512, true) == "512 KB/s" &&
            NotifTextPure.speed(2048, false) == "2.0 MB/s")
        check("(15) title has location + method",
            NotifTextPure.title("🇩🇪", "Germany", "وارپ + سایفون", true) == "متصل — 🇩🇪 Germany · وارپ + سایفون")
        check("(15) body has ↓ ↑ ping", NotifTextPure.body(120, 15, 268, true) == "↓ 120 KB/s   ↑ 15 KB/s   پینگ 268 ms" &&
            NotifTextPure.body(-1, -1, -1, false) == "↓ —   ↑ —   ping —")
        check("(15) rate", NotifTextPure.rateKbps(0, 2048 * 2, 2000) == 2L && NotifTextPure.rateKbps(-1, 5, 1000) == -1L &&
            NotifTextPure.rateKbps(10, 5, 1000) == -1L)
        check("(15) action labels", NotifTextPure.ACTION_DISCONNECT_FA == "قطع" && NotifTextPure.ACTION_RECONNECT_FA == "اتصال مجدد")
        check("(15) Psiphon service: live ticker + both buttons via VpnActionService",
            service.contains("startNotifTicker()") &&
                // UPDATED for v1.33: the Psiphon buttons target PsiphonVpnService, which forwards to VpnActionService
                service.contains("notifActionPending(NotifActionPure.PSIPHON_NOTIF_RECONNECT, 13)") &&
                service.contains("Intent(this, VpnActionService::class.java).setAction(forward)") &&
                service.contains("NotifTextPure.body(downKbps, upKbps, pingMs, fa)"))
        check("(15) WARP notification: location title + speeds/ping + both buttons",
            notif.contains("NotifTextPure.body(down, up, ping, fa)") &&
                notif.contains("NotifTextPure.ACTION_RECONNECT_FA") &&
                notif.contains("ACTION_RESTART -> VpnActionService.pendingIntent(ctx, VpnActionService.ACTION_RECONNECT, requestCode)"))
        check("(15) reconnect = same settings (connectHome), foreground service",
            receiver.contains("SimpleConnect.connectHome(ctx) {}") &&
                actSvc.contains("PendingIntent.getForegroundService(ctx, requestCode, i,") &&
                manifest.contains("android:name=\"com.renamer.VpnActionService\""))

        // ---------- (v) version / build ----------
        check("(v) manifest 1.47 / 48 (UPDATED for v1.47)", manifest.contains("android:versionCode=\"51\"") && manifest.contains("android:versionName=\"1.50\""))
        check("(v) About fallback 1.47 (UPDATED for v1.47)", home.contains("?: \"1.50\"") && home.contains("} catch (_: Exception) { \"1.50\" }"))
        check("(v) build.sh 1.40 (UPDATED for v1.40), release v1 signing off, no debug by default",
            buildSh.contains("VER=1.50") /* UPDATED for v1.30 */ && buildSh.contains("--v1-signing-enabled false") &&
                buildSh.contains("if [ \"\${SKIP_DEBUG:-1}\" != \"1\" ]; then"))

        println("== TestV128Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
