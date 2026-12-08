package com.renamer

import java.io.File

/** فری‌نت ساده — v1.15 home-UI pins (TestV115Home).
 *
 * Pure JVM, no Android: pins the v1.15 HOME work in
 * SimpleHomeActivity.kt by exact anchors in the live tree, the
 * FreeNet-suite way (same pattern as TestV114Home). No network
 * use. Expect 0 FAIL.
 *
 * What it pins:
 *  - the method box + exit box sit in ONE horizontal row
 *    (boxesRow): two compact boxes side by side, SAME height
 *    (both MATCH_PARENT), weight 1 each; the row carries the
 *    boxes' old margins (12 top / 8 sides); the exit box is
 *    GONE for auto when disconnected, and then the method box
 *    fills the row alone;
 *  - the method box is COLLAPSED (a summary card like the exit
 *    box): title + current pick only, NO option rows, NO check
 *    marks; tapping it opens showMethodPicker (خودکار / وارپ /
 *    سایفون);
 *  - the title-to-button gap is UNCHANGED (spacerTop 0.67f —
 *    pinned in TestV114Home; the row sits BELOW the button);
 *  - the home pane scrolls: onCreate wraps homePane in a
 *    ScrollView with fillViewport=true, so the pane stretches
 *    exactly as before when content fits and scrolls when it
 *    overflows (the connected info box is no longer clipped);
 *  - after connect the exit box shows the ACTUAL connected exit
 *    (HomeExitLabelPure.label from the open session stamp) and
 *    is visible even for auto; when disconnected it shows the
 *    pick as before.
 *
 * Honest limits: the JVM cannot run the activity, so the boxes'
 * actual rendering, the popup opening, the scroll behaviour on a
 * real screen, and the exit label after a real connect are
 * device-only; the JVM proves the layout structure, the wiring
 * and the label logic (HomeExitLabelPure runs for real — see
 * TestV115Model).
 */
object TestV115Home {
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

        // ---------- 1. one-line boxes row ----------
        val homePane = home.substringAfter("private fun buildHomePane")
            .substringBefore("private fun buildMethodBox")
        check("boxes row exists: ONE horizontal LinearLayout holding both boxes",
            homePane.contains("boxesRow = LinearLayout(ctx).apply") &&
                homePane.contains("orientation = LinearLayout.HORIZONTAL") &&
                homePane.contains("boxesRow.addView(methodBox") &&
                homePane.contains("boxesRow.addView(exitBox") &&
                homePane.contains("pane.addView(boxesRow)"))
        check("both boxes share the row equally (weight 1) and the SAME height (MATCH_PARENT)",
            homePane.contains("LinearLayout.LayoutParams(\n            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)"))
        check("the row carries the boxes' old margins (12 top / 8 sides)",
            homePane.contains("topMargin = SimpleTheme.dp(ctx, HOME_BOX_TOP_MARGIN_DP)") &&
                homePane.contains("leftMargin = SimpleTheme.dp(ctx, HOME_BOX_SIDE_MARGIN_DP)") &&
                homePane.contains("rightMargin = SimpleTheme.dp(ctx, HOME_BOX_SIDE_MARGIN_DP)"))
        check("the row sits BELOW the button (title-to-button gap untouched)",
            homePane.indexOf("pane.addView(powerButton") < homePane.indexOf("pane.addView(boxesRow)"))
        check("boxCard still comes AFTER the row (last, before spacerMid)",
            homePane.indexOf("pane.addView(boxesRow)") < homePane.indexOf("pane.addView(boxCard") &&
                homePane.indexOf("pane.addView(boxCard") < homePane.indexOf("pane.addView(spacerMid)"))

        // ---------- 2. method box collapsed ----------
        val methodBoxBody = home.substringAfter("private fun buildMethodBox")
            .substringBefore("private fun buildExitBox")
        check("method box is a summary card: title + current pick (homeMethodValue), same card style",
            methodBoxBody.contains("L(\"روش اتصال\", \"Connection method\")") &&
                methodBoxBody.contains("homeMethodValue = SimpleTheme.textView") &&
                methodBoxBody.contains("HOME_BOX_RADIUS_DP") &&
                methodBoxBody.contains("HOME_BOX_PADDING_H_DP") &&
                methodBoxBody.contains("HOME_BOX_PADDING_V_DP"))
        check("method box has NO option rows any more (no row list, no check marks, no row tags)",
            !methodBoxBody.contains("methodOptionRows") &&
                !methodBoxBody.contains("row.tag") &&
                !methodBoxBody.contains("\"✓\""))
        check("tapping the method box opens the method popup (showMethodPicker)",
            methodBoxBody.contains("setOnClickListener { showMethodPicker() }"))
        check("ZERO methodOptionRows references left in the whole file",
            !home.contains("methodOptionRows"))
        val refreshBoxes = home.substringAfter("private fun refreshHomeBoxes")
            .substringBefore("private fun exitLabel")
        // v1.17 (item 1(b)): the label comes from
        // HomeMethodLabelPure — warp + country → «وارپ+سایفون».
        // v1.19 (audit BUG-28): when CONNECTED the box shows the
        // LIVE method label, with the pref label as the fallback.
        // v1.34 (UPDATED for v1.34): at rest the box shows the picked
        // Psiphon sub-method + provider (pickedMethodLabel), not the
        // bare HomeMethodLabelPure label.
        check("refreshHomeBoxes paints the method summary (homeMethodValue.text)",
            refreshBoxes.contains("homeMethodValue.text = liveLabel") &&
                refreshBoxes.contains("?: pickedMethodLabel(method, homeExit(ctx))"))

        // ---------- 3. home scrolls ----------
        val onCreate = home.substringAfter("override fun onCreate")
            .substringBefore("private fun buildHomePane")
        check("onCreate wraps the home pane in a ScrollView with fillViewport",
            onCreate.contains("val homeScroll = ScrollView(ctx).apply") &&
                onCreate.contains("isFillViewport = true") &&
                onCreate.contains("homeScroll.addView(homePane)") &&
                onCreate.contains("paneHost.addView(homeScroll)"))
        check("the settings pane is NOT wrapped in the home scroll (it keeps its own ScrollView)",
            !onCreate.contains("homeScroll.addView(settingsPane)"))

        // ---------- 4. connected exit label ----------
        check("refreshHomeBoxes shows the exit box when connected even for auto",
            refreshBoxes.contains("val showExit = connected ||") &&
                refreshBoxes.contains("val connected = try { SimpleConnect.isConnected(ctx) }"))
        check("the connected exit comes from the open session stamp (flag + country)",
            refreshBoxes.contains("SessionHistory.open(ctx)") &&
                refreshBoxes.contains("GeoFlag.flagEmoji(code)") &&
                refreshBoxes.contains("open?.exitCountry"))
        check("the label is HomeExitLabelPure.label (pick label as fallback)",
            refreshBoxes.contains("HomeExitLabelPure.label(") &&
                refreshBoxes.contains("exitLabel(homeExit(ctx))"))

        println("== TestV115Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
