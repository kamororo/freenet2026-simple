package com.renamer

import java.io.File

/** فری‌نت ساده — v1.19 HOME pins (TestV119Home).
 *
 * Pure JVM, no Android: the home activity is pinned by exact
 * anchors in the live tree, the FreeNet-suite way. No network
 * use. Expect 0 FAIL.
 *
 * What it pins (all 60 audit findings + 16 speed proposals,
 * home half):
 *  (a) a tap during disconnect is IGNORED (never the cancel
 *      branch, never a second disconnect request) — the cNBB
 *      two-tap bug;
 *  (b) the button goes off ONLY when the stop is PROVEN
 *      (disconnectNow returns the proof; unproven restores
 *      green + a toast);
 *  (c) DISCONNECTING is its own state (neutral, not amber);
 *  (d) the VPN-permission race is closed (permissionPending
 *      + entry guards);
 *  (e) the crash-stale check on launch (BUG-03) + the crash
 *      catcher installed first (BUG-23);
 *  (f) the method picker defers while connected, the exit
 *      picker switches live (user item 6);
 *  (g) the method box shows the LIVE method when connected
 *      (BUG-28); pickers highlight nothing for a stale stored
 *      code (BUG-57);
 *  (h) the log popup actually shows the created link (BUG-22);
 *  (i) About reads the version from the package (BUG-59);
 *  (j) the box ping never shows a stale WARP ping under
 *      «سایفون» and holds the last non-zero speeds (user
 *      item 7);
 *  (k) the tick reads liveness once per iteration and the tap
 *      log leaves the UI thread (BUG-54).
 */
object TestV119Home {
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
        val home = read("src/com/renamer/SimpleHomeActivity.kt")

        // ---------- (a). taps during disconnect are ignored ----------
        val tap = home.substringAfter("private fun onPowerTap()")
            .substringBefore("override fun onActivityResult")
        check("onPowerTap: a tap while disconnecting returns at once (ignored, never cancel/disconnect)",
            tap.contains("if (disconnecting) return"))
        check("onPowerTap: the tap branch names the ignored-disconnecting branch in the log",
            /* UPDATED for v1.43 (B8/B15): the branch comes from PowerTapPure (its labels name ignored-disconnecting) */
            tap.contains("PowerTapPure.branch(") && PowerTapPure.label(PowerTapPure.Branch.IGNORED_DISCONNECTING) == "ignored-disconnecting")
        // UPDATED for v1.28 (item 9): the disconnect tap is INSTANT —
        // it sets teardownInBackground (UI shows «متصل نیست» at once,
        // the proven stop runs on the worker) instead of a visible
        // "disconnecting" phase; a re-tap is a queued connect.
        check("onPowerTap: the disconnect branch sets the background-teardown flag (distinct from busy) (UPDATED for v1.28)",
            tap.contains("teardownInBackground = true"))
        check("onPowerTap: the cancel branch still exists for a tap while CONNECTING (busy, not disconnecting)",
            tap.contains("if (busy) {"))

        // ---------- (b). the button goes off only when proven ----------
        check("disconnect branch: disconnectNow's Boolean proof decides the outcome",
            tap.contains("val proven = try { SimpleConnect.disconnectNow(this) }"))
        check("disconnect branch: on an UNPROVEN stop the green comes back (toast + refresh, no lying)",
            tap.contains("disconnect failed — still connected") &&
                tap.contains("disconnecting = false"))
        check("disconnect branch: busy + disconnecting are both cleared only after the proof lands",
            tap.contains("busy = false") && tap.contains("disconnecting = false"))

        // ---------- (c). DISCONNECTING is its own state ----------
        check("State enum has DISCONNECTING (neutral, not amber CONNECTING)",
            home.contains("DISCONNECTED, CONNECTING, CONNECTED, DISCONNECTING"))
        // UPDATED for v1.28 (item 9): the order lives in
        // DisconnectUiPure.state (disconnecting first, then busy) —
        // pinned for real in TestV128Model.
        check("currentState: disconnecting wins over busy (UPDATED for v1.28: via DisconnectUiPure)",
            home.substringAfter("private fun currentState()").substringBefore("private fun stateKey()")
                .contains("DisconnectUiPure.UiState.DISCONNECTING -> State.DISCONNECTING") &&
                DisconnectUiPure.state(true, false, true, true) == DisconnectUiPure.UiState.DISCONNECTING)
        check("stateKey: disconnecting has its own key",
            home.contains("State.DISCONNECTING -> \"disconnecting\""))

        // ---------- (d). the permission race is closed ----------
        check("permissionPending is set before the VPN-permission intent goes out",
            home.contains("permissionPending = true"))
        check("onActivityResult: the result is honoured only while pending and with no live session meanwhile",
            home.contains("val pending = permissionPending") &&
                home.contains("if (!pending) return") &&
                home.contains("if (!busy && !SimpleConnect.isConnected(this)) startConnect()"))
        check("startConnect: the entry guard refuses a connect while one runs (BUG-27)",
            home.substringAfter("private fun startConnect()").substringBefore("SimpleConnect.clearCancel()")
                .contains("if (busy || disconnecting) return"))

        // ---------- (e). crash-stale check + crash catcher ----------
        check("onCreate: CrashCatcher.install runs first (BUG-23)",
            home.indexOf("CrashCatcher.install(this)") < home.indexOf("AppLog.logVersionOnce"))
        check("onCreate: a stale Psiphon heartbeat + connected| row are cleared when the service is NOT running (BUG-03)",
            home.contains("getRunningServices") &&
                home.contains("PsiphonVpnService::class.java.name") &&
                home.contains("PsiphonConnect.deleteHeartbeat(this)"))
        check("onDestroy: the first-run poll and the box tick stop (BUG-53)",
            home.contains("override fun onDestroy()") &&
                home.substringAfter("override fun onDestroy()").substringBefore("override fun onSaveInstanceState")
                    .contains("stopFirstRunPoll()") &&
                home.substringAfter("override fun onDestroy()").substringBefore("override fun onSaveInstanceState")
                    .contains("stopBoxTick()"))

        // ---------- (f). pickers: method defers, exit switches ----------
        val methodPicker = home.substringAfter("private fun showMethodPicker()")
            .substringBefore("private fun normalizePsiphonOptionKey")
        check("method picker: a pick while connected is DEFERRED to the next connect (toast, no live edit)",
            methodPicker.contains("Applies from the next connection") &&
                methodPicker.contains("SimpleConnect.isConnected(ctx)"))
        val exitPicker = home.substringAfter("private fun showHomeExitPicker()")
            .substringBefore("// ---------- v1.14 first-run progress")
        check("exit picker: the live-switch decision goes through PsiphonSwitchPure.decidePick",
            exitPicker.contains("PsiphonSwitchPure.decidePick"))
        check("exit picker: a connecting pick is refused (never a second connect)",
            exitPicker.contains("REFUSE_CONNECTING"))
        check("exit picker: a region the method cannot serve is refused up front",
            exitPicker.contains("REFUSE_NO_SERVERS"))
        check("exit picker: a switch starts the live switch (startExitSwitch)",
            exitPicker.contains("startExitSwitch(ctx, picked)"))
        check("startExitSwitch: the switching flag is set, the status line says switching, the button stays green",
            home.contains("fun startExitSwitch") &&
                home.substringAfter("private fun startExitSwitch").substringBefore("private fun showMethodPicker")
                    .contains("SimpleConnect.switchingExit = true") &&
                home.substringAfter("private fun startExitSwitch").substringBefore("private fun showMethodPicker")
                    .contains("در حال تغییر لوکیشن"))
        check("startExitSwitch: a failed switch keeps the old location (REVERTED toast, refresh — never disconnected)",
            home.contains("SwitchOutcome.REVERTED") &&
                home.contains("همان لوکیشن قبلی حفظ شد"))
        check("reconcile: a switching session is never cleared (the heartbeat WILL go stale mid-switch)",
            home.substringAfter("private fun reconcileStalePsiphon()").substringBefore("private fun refreshState()")
                .contains("if (SimpleConnect.switchingExit) return"))
        check("refreshState: the switching line is never overwritten with «متصل نیست»",
            home.substringAfter("private fun refreshState()").substringBefore("private fun refreshBox()")
                .contains("!SimpleConnect.switchingExit"))

        // ---------- (g). live method label + picker selection ----------
        // UPDATED for v1.21 (not a failure — the live label no
        // longer hardcodes «وارپ+سایفون» for every Psiphon
        // session; it reads the live provider from the status
        // file's CDN part via HomeMethodLabelPure.livePsiphonLabel).
        check("refreshHomeBoxes: the method box shows the LIVE method + provider when connected (BUG-28, v1.21)",
            home.contains("QuickConnect.liveMethod(ctx)") &&
                home.contains("HomeMethodLabelPure.livePsiphonLabel(storedMethod, livePart, pickedProvider, AppLanguage.isEnglish(ctx))") &&
                home.contains("PsiphonConnect.status(ctx).split(\"|\").getOrNull(3)"))
        check("exit picker: a stale stored code highlights NOTHING (-1, not row 0 — BUG-57)",
            exitPicker.contains("val current = keys.indexOf(homeExit(ctx))") &&
                !exitPicker.contains(".coerceAtLeast(0)"))
        check("method picker: a stale stored method highlights NOTHING (-1 — BUG-57)",
            methodPicker.contains("val current = keys.indexOf(homeMethod(ctx))") &&
                !methodPicker.contains("coerceAtLeast(0)"))

        // ---------- (h). the log popup shows the link ----------
        val logPopup = home.substringAfter("private fun showLogPopup()")
            .substringBefore("private fun copyToClipboard")
        check("log popup: the dialog is created first and the positive button is overridden (no dismiss)",
            logPopup.contains(".create()") &&
                logPopup.contains("BUTTON_POSITIVE"))
        check("log popup: the URL is revealed on success (linkView.text = result.viewUrl)",
            logPopup.contains("linkView.text = result.viewUrl"))
        check("log popup: Copy reads the FRESH text, not the stale captured one",
            logPopup.contains("val fresh = try { AppLog.text(ctx)"))

        // ---------- (i). About reads the version ----------
        check("About: the version comes from PackageManager, never hardcoded (BUG-59)",
            home.contains("getPackageInfo(ctx.packageName, 0).versionName") &&
                !home.substringAfter("private fun showAbout()").substringBefore("private fun showLogPopup")
                    .contains("نسخه ۱٫۱۹"))

        // ---------- (j). ping + held speeds ----------
        val box = home.substringAfter("private fun refreshBox()")
            .substringBefore("private fun startBoxTick()")
        check("refreshBox: the ping decision goes through PsiphonPingPure (never a stale WARP ping)",
            box.contains("PsiphonPingPure.decidePingToShow") &&
                box.contains("PsiphonPingPure.pingText"))
        check("refreshBox: the ping's generation is the session's startMs (an old exit's ping is discarded)",
            box.contains("sessionGen") && box.contains("open?.startMs"))
        check("refreshBox: the last non-zero (down, up) pair is held ~10 s (no «· KB/s» in a quiet window)",
            box.contains("heldSpeeds") && box.contains("10_000L"))

        // ---------- (k). tick efficiency ----------
        val tick = home.substringAfter("private fun startBoxTick()")
            .substringBefore("private fun stopBoxTick()")
        check("box tick: ONE liveness read per iteration (BUG-54)",
            // UPDATED for v1.28 (item 9): still ONE read, gated by the
            // background-teardown flag.
            tick.contains("val connectedNow = !teardownInBackground && SimpleConnect.isConnected") &&
                !tick.contains("SimpleConnect.isConnected(this@SimpleHomeActivity)) {\n                        refreshBox()"))
        check("power tap: the tap log leaves the UI thread (daemon thread, BUG-54)",
            tap.contains("simple-tap-log"))

        println("== TestV119Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
