package com.renamer

import java.io.File

/** فری‌نت ساده — v1.17 HOME-UI pins (TestV117Home).
 *
 * Pure JVM, no Android: the Activity is pinned by exact anchors
 * in the live tree, the FreeNet-suite way. No network use.
 * Expect 0 FAIL.
 *
 * What it pins (the 8 items, home half):
 *  1(b). the method box displays «وارپ+سایفون» for WARP + a
 *     country pick (via HomeMethodLabelPure), while the picker
 *     still offers ONLY خودکار / وارپ / سایفون;
 *  3. the resume/tick re-check clears a stale Psiphon status
 *     BEFORE the repaint (no VPN transport at all → the TUN
 *     is definitely dead);
 *  5. the boxes row — exit LEFT, method RIGHT, 8dp gap, row
 *     pinned LTR (the manifest has no supportsRtl, so the old
 *     RTL request was a no-op and the order was backwards);
 *  7. the settings «روش اتصال» row is GONE (home method box
 *     is the only place);
 *  8(b). the LAN sharing row shows the LAN proxy address/port
 *     when on (device IP via WifiManager; ACCESS_WIFI_STATE
 *     in the manifest);
 *  version stamp: About shows 1.17.
 */
object TestV117Home {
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

        // ---------- 1(b). method box display ----------
        // v1.19 (audit BUG-28): when CONNECTED the label is the
        // LIVE method, with the HomeMethodLabelPure label as the
        // fallback for the disconnected state.
        // v1.34 (UPDATED for v1.34): at rest the label is
        // pickedMethodLabel (Psiphon sub-method + provider).
        check("refreshHomeBoxes: the method label comes from pickedMethodLabel (method + exit)",
            home.contains("homeMethodValue.text = liveLabel") &&
                home.contains("?: pickedMethodLabel(method, homeExit(ctx))"))
        val picker = home.substringAfter("private fun showMethodPicker()")
            .substringBefore("/** v1.14 — the Psiphon settings page")
        check("showMethodPicker: exactly the three options (خودکار / وارپ / سایفون) — no «وارپ+سایفون» option",
            picker.contains("arrayOf(L(\"خودکار\", \"Automatic\"), L(\"وارپ\", \"WARP\"), L(\"سایفون\", \"Psiphon\"))") &&
                !picker.contains("وارپ+سایفون"))

        // ---------- 3. resume/tick stale-Psiphon re-check ----------
        // UPDATED for v1.18 (not a failure — the old pin asserted
        // the v1.17 transport check, which was blind to our own
        // Psiphon TUN and cleared live statuses): the clear
        // decision now goes through PsiphonLivePure.mayClearStale
        // (heartbeat age), never isAnyVpnOn.
        check("reconcileStalePsiphon: live PSIPHON + a stale heartbeat → clear the stale status first",
            home.contains("PsiphonLivePure.mayClearStale(status, age)") &&
                home.contains("PsiphonConnect.clearStatus(this)") &&
                !home.substringAfter("private fun reconcileStalePsiphon()")
                    .substringBefore("private fun refreshState()")
                    .contains("WarpIdentity.isAnyVpnOn(this)"))
        val refreshStateBody = home.substringAfter("private fun refreshState()")
            .substringBefore("private fun refreshBox()")
        check("refreshState: the reconcile runs BEFORE the repaint (covers onResume)",
            refreshStateBody.contains("reconcileStalePsiphon()") &&
                refreshStateBody.contains("refreshButton()") &&
                refreshStateBody.indexOf("reconcileStalePsiphon()") <
                    refreshStateBody.indexOf("refreshButton()"))
        check("the 2s tick: the reconcile runs before the stale-green guard reads isConnected",
            home.substringAfter("private fun startBoxTick()")
                .substringBefore("private fun stopBoxTick()")
                .contains("reconcileStalePsiphon()"))

        // ---------- 5. box order + gap ----------
        val boxesRow = home.substringAfter("boxesRow = LinearLayout(ctx).apply {")
            .substringBefore("pane.addView(boxesRow)")
        check("boxesRow: the exit box is added FIRST (left), the method box SECOND (right)",
            boxesRow.indexOf("exitBox = buildExitBox(ctx)") >= 0 &&
                boxesRow.indexOf("methodBox = buildMethodBox(ctx)") >= 0 &&
                boxesRow.indexOf("exitBox = buildExitBox(ctx)") <
                    boxesRow.indexOf("methodBox = buildMethodBox(ctx)"))
        check("boxesRow: the row is pinned LTR (the order no longer depends on locale/manifest)",
            boxesRow.contains("layoutDirection = View.LAYOUT_DIRECTION_LTR") &&
                !boxesRow.contains("if (ltr) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL"))
        check("boxesRow: an 8dp gap sits between the boxes (the exit box's rightMargin — gone with it when hidden)",
            boxesRow.contains("rightMargin = SimpleTheme.dp(ctx, 8)"))
        check("boxesRow: nothing else about the boxes changed (same weights, same margins)",
            boxesRow.contains("0, LinearLayout.LayoutParams.MATCH_PARENT, 1f") &&
                boxesRow.contains("HOME_BOX_TOP_MARGIN_DP") &&
                boxesRow.contains("HOME_BOX_SIDE_MARGIN_DP"))

        // ---------- 7. method removed from settings ----------
        check("settings: no «روش اتصال» row (no addSettingsRow for it)",
            !home.contains("methodValue = addSettingsRow") &&
                !home.contains("addSettingsRow(ctx, list, L(\"روش اتصال\", \"Connection method\")"))
        check("settings: the methodValue field is gone",
            !home.contains("private lateinit var methodValue"))
        check("settings: refreshSettingsValues no longer updates a method row",
            !home.substringAfter("private fun refreshSettingsValues()")
                .substringBefore("private fun psiphonSummary")
                .contains("methodValue.text"))
        check("home: the method box is still there and still uses the picker",
            home.contains("methodBox = buildMethodBox(ctx)") &&
                home.contains("private fun showMethodPicker()"))

        // ---------- 8(b). LAN sharing row shows the address ----------
        // v1.19 (audit BUG-24): the LAN row renders the ACTUAL
        // port (from psiphon_http_port.txt) and "Wi-Fi is off"
        // when no LAN IP can be determined — never the
        // configured port as fact.
        check("LAN row: the value comes from PsiphonLanLabelPure (LAN on → address:port)",
            home.contains("PsiphonLanLabelPure.label(PsiphonOptions.lanSharing(ctx), ipText,") &&
                home.contains("lanPort, onOff(false), onOff(true))") &&
                home.contains("psiphon_http_port.txt"))
        check("lanIp helper: reads the device LAN IP from WifiManager (little-endian), \"\" when undeterminable",
            home.contains("private fun lanIp(ctx: Context): String") &&
                home.contains("getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager") &&
                home.contains("connectionInfo?.ipAddress"))
        val manifest = read("AndroidManifest.xml")
        check("manifest: ACCESS_WIFI_STATE declared (normal permission — the LAN IP is actually readable)",
            manifest.contains("android.permission.ACCESS_WIFI_STATE"))

        // ---------- version stamp: About shows 1.17 ----------
        // v1.19 (audit BUG-59): About reads the version from
        // the package — no hardcoded version literal remains.
        check("About shows the version from the package (never a hardcoded literal)",
            home.contains("getPackageInfo(ctx.packageName, 0).versionName") &&
                !home.contains("نسخه ۱٫۱۸") && !home.contains("نسخه ۱٫۱۷"))

        println("== TestV117Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
