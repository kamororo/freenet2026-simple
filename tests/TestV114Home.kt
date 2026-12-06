package com.renamer

import java.io.File

/** فری‌نت ساده — v1.14 home-UI pins (TestV114Home).
 *
 * Pure JVM, no Android: pins the v1.14 HOME work in
 * SimpleHomeActivity.kt by exact anchors in the live tree, the
 * FreeNet-suite way (same pattern as TestMainSimple). No network
 * use. Expect 0 FAIL.
 *
 * What it pins:
 *  - the top gap is ~20% smaller: spacerTop weight 0.67f against
 *    spacerMid's 1.0, so the top takes 0.67/1.67 ≈ 40% of the
 *    free space instead of 50%;
 *  - the method box + exit box share ONE set of dimensions
 *    (HOME_BOX_*: top margin 12, side margins 8, padding 14/10,
 *    radius 14) — same width, margins, padding, corner radius;
 *  - the v1.9 chain card is REMOVED: buildChainCard /
 *    refreshChainCard / chainCard / PsiphonOptions.chained have
 *    ZERO references left in SimpleHomeActivity.kt;
 *  - the home method box persists "home_method" ("auto" /
 *    "warp" / "psiphon", default auto) and the exit box persists
 *    "home_exit" ("auto" / "normal" / ISO code); the settings
 *    «روش اتصال» row reads/writes the SAME "home_method" key;
 *  - the exit box shows only for وارپ / سایفون (hidden for
 *    خودکار); warp's first exit row is «عادی» ("normal"),
 *    psiphon's is «خودکار» ("auto"); a method change resets the
 *    exit pick to that method's default;
 *  - the first-run progress card: the three Persian phase labels,
 *    a 500 ms poll of SimpleConnect.firstRunState, hidden on
 *    "done"/"", started in startConnect and stopped on cancel;
 *  - the Psiphon settings page is grouped by the NEW 3 methods
 *    (مستقیم / Cdn fronting / Conduit) via
 *    PsiphonOptions.psiphonMethod / setPsiphonMethod and
 *    PsiphonMethodsPure.optionsForMethod, with the CDN provider
 *    row (خودکار / Akamai / Fastly / Bunny) in the Cdn-fronting
 *    group — and the old rung-pin grouping (A/E/D/C/P/X) is gone;
 *  - the auto-scan row keeps its VPN-off rule (never scans
 *    through a live tunnel);
 *  - the connected box (boxCard) is UNTOUCHED: same 24dp top
 *    margin, same country + method + 3 stats cells.
 *
 * Honest limits: the JVM cannot run the activity, so the gap in
 * dp on a real screen, the boxes' actual rendering, the picker
 * opening, and the progress card appearing mid-connect are
 * device-only; the JVM proves the weights, constants, pref keys
 * and wiring that produce them. The model-worker's API
 * (SimpleConnect.firstRunState, PsiphonMethodsPure.METHOD_* /
 * optionsForMethod, PsiphonOptions.psiphonMethod / cdnProvider)
 * does not exist in this tree yet — the pins check the CALL
 * SITES in the activity, and the integration build is the
 * arbiter that the API landed with exactly those names.
 */
object TestV114Home {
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

    @JvmStatic
    fun main(args: Array<String>) {
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        val homeCode = codeLines(home).joinToString("\n")

        // ---------- 1. the top gap is ~20% smaller ----------
        val spacerTopBlock = home.substringAfter("val spacerTop")
            .substringBefore("val spacerMid")
        check("spacerTop weight is 0.67f (was 1f)",
            spacerTopBlock.contains("0, 0.67f)"))
        check("spacerMid weight is still 1f",
            home.substringAfter("val spacerMid")
                .substringBefore("pane.addView(titleRow)").contains("0, 1f)"))
        val topShare = 0.67 / (0.67 + 1.0)
        val oldShare = 1.0 / (1.0 + 1.0)
        check("top gap is 0.67/1.67 = ~40% of the free space (was 50%)",
            kotlin.math.abs(topShare - 0.4012) < 0.001 &&
                kotlin.math.abs(oldShare - 0.5) < 0.001)
        check("top gap is ~20% smaller than before (19.8%)",
            kotlin.math.abs((oldShare - topShare) / oldShare - 0.1976) < 0.005)
        println("  gap: before 50.0% of free space, after ${(topShare * 100).let { "%.1f".format(it) }}% — ${"%.1f".format((oldShare - topShare) / oldShare * 100)}% smaller")

        // ---------- 2 + 3. method + exit boxes: same dimensions ----------
        check("HOME_BOX_TOP_MARGIN_DP is 12",
            home.contains("const val HOME_BOX_TOP_MARGIN_DP = 12"))
        check("HOME_BOX_SIDE_MARGIN_DP is 8",
            home.contains("const val HOME_BOX_SIDE_MARGIN_DP = 8"))
        check("HOME_BOX_PADDING_H_DP is 14, V is 10",
            home.contains("const val HOME_BOX_PADDING_H_DP = 14") &&
                home.contains("const val HOME_BOX_PADDING_V_DP = 10"))
        check("HOME_BOX_RADIUS_DP is 14",
            home.contains("const val HOME_BOX_RADIUS_DP = 14"))
        val homePane = home.substringAfter("private fun buildHomePane")
            .substringBefore("private fun buildMethodBox")
        // v1.15: the method + exit boxes collapsed into ONE row
        // (boxesRow), so the top/side margins now appear twice
        // (first-run card + boxesRow), not three times.
        check("first-run card + boxes row share the top margin (12dp x2)",
            homePane.split("HOME_BOX_TOP_MARGIN_DP").size - 1 == 2)
        check("first-run card + boxes row share the side margins (8dp x4)",
            homePane.split("HOME_BOX_SIDE_MARGIN_DP").size - 1 == 4)
        val methodBoxBody = home.substringAfter("private fun buildMethodBox")
            .substringBefore("private fun buildExitBox")
        val exitBoxBody = home.substringAfter("private fun buildExitBox")
            .substringBefore("private fun refreshHomeBoxes")
        check("method box uses the shared radius + padding",
            methodBoxBody.contains("HOME_BOX_RADIUS_DP") &&
                methodBoxBody.contains("HOME_BOX_PADDING_H_DP") &&
                methodBoxBody.contains("HOME_BOX_PADDING_V_DP"))
        check("exit box uses the SAME shared radius + padding",
            exitBoxBody.contains("HOME_BOX_RADIUS_DP") &&
                exitBoxBody.contains("HOME_BOX_PADDING_H_DP") &&
                exitBoxBody.contains("HOME_BOX_PADDING_V_DP"))
        check("method box title is روش اتصال, exit box title is انتخاب کشور خروجی",
            methodBoxBody.contains("L(\"روش اتصال\", \"Connection method\")") &&
                exitBoxBody.contains("L(\"انتخاب کشور خروجی\", \"Exit country\")"))

        // ---------- chain card REMOVED ----------
        check("ZERO buildChainCard references left",
            !homeCode.contains("buildChainCard"))
        check("ZERO refreshChainCard references left",
            !homeCode.contains("refreshChainCard"))
        check("ZERO chainCard references left (whole file)",
            !home.contains("chainCard"))
        check("ZERO PsiphonOptions.chained / setChained references left",
            !homeCode.contains("PsiphonOptions.chained") &&
                !homeCode.contains("setChained"))
        check("ZERO chained references left (whole file)",
            !home.contains("chained"))
        check("ZERO old showExitPicker references left",
            !homeCode.contains("fun showExitPicker") &&
                !homeCode.contains("{ showExitPicker() }"))
        check("ZERO PsiphonOptions.method / egressRegion references left",
            !homeCode.contains("PsiphonOptions.method(") &&
                !homeCode.contains("PsiphonOptions.egressRegion(") &&
                !homeCode.contains("PsiphonOptions.setEgressRegion("))

        // ---------- method + exit prefs ----------
        check("pref keys are home_method / home_exit",
            home.contains("const val PREF_HOME_METHOD = \"home_method\"") &&
                home.contains("const val PREF_HOME_EXIT = \"home_exit\""))
        check("exit values: auto + normal constants",
            home.contains("const val HOME_EXIT_AUTO = \"auto\"") &&
                home.contains("const val HOME_EXIT_NORMAL = \"normal\""))
        // v1.15: the method options moved OUT of the box into
        // the showMethodPicker popup (the box is a collapsed
        // summary now) — the picker still offers خودکار / وارپ /
        // سایفون, auto default.
        val methodPickerBody = home.substringAfter("private fun showMethodPicker()")
            .substringBefore("private fun normalizePsiphonOptionKey")
        check("method picker offers خودکار / وارپ / سایفون (auto default)",
            methodPickerBody.contains("SimpleConnect.METHOD_AUTO") &&
                methodPickerBody.contains("SimpleConnect.METHOD_WARP") &&
                methodPickerBody.contains("SimpleConnect.METHOD_PSIPHON") &&
                methodPickerBody.contains("L(\"خودکار\", \"Automatic\")") &&
                methodPickerBody.contains("\"وارپ\"") &&
                methodPickerBody.contains("\"سایفون\""))
        check("homeMethod reads home_method, default auto",
            home.contains(".getString(PREF_HOME_METHOD, SimpleConnect.METHOD_AUTO)"))
        check("homeExit reads home_exit, default auto",
            home.contains(".getString(PREF_HOME_EXIT, HOME_EXIT_AUTO)"))
        // v1.17 (item 7): the settings «روش اتصال» row is GONE —
        // the home method box (showMethodPicker) is the ONLY
        // reader/writer of the home_method key now.
        check("settings method row is GONE; the home method box alone reads/writes home_method",
            home.substringAfter("private fun showMethodPicker")
                .substringBefore("private fun normalizePsiphonOptionKey")
                .contains("homeMethod(ctx)") &&
                !home.substringAfter("private fun refreshSettingsValues")
                    .substringBefore("private fun psiphonSummary")
                    .contains("homeMethod(ctx)") &&
                !home.contains("methodValue = addSettingsRow"))
        check("method change resets the exit pick to that method's default",
            home.contains("setHomeExit(ctx, defaultExitForMethod(method))") &&
                home.contains("SimpleConnect.METHOD_WARP -> HOME_EXIT_NORMAL") &&
                home.contains("else -> HOME_EXIT_AUTO"))
        check("warp exit picker starts with عادی (normal), psiphon with خودکار (auto)",
            home.substringAfter("private fun showHomeExitPicker")
                .substringBefore("private fun buildFirstRunCard")
                .contains("keys += HOME_EXIT_NORMAL") &&
                home.substringAfter("private fun showHomeExitPicker")
                    .substringBefore("private fun buildFirstRunCard")
                    .contains("keys += HOME_EXIT_AUTO"))
        // UPDATED for v1.29 (item 3): the full list is now the fixed
        // screenshot list (LocationListPure.pickerCodes), same in every mode.
        check("exit picker lists ALL Psiphon countries (flag + name) (UPDATED for v1.29)",
            home.substringAfter("private fun showHomeExitPicker")
                .substringBefore("private fun buildFirstRunCard")
                .contains("LocationListPure.pickerCodes(pickMethod)") &&
                home.substringAfter("private fun showHomeExitPicker")
                    .substringBefore("private fun buildFirstRunCard")
                    .contains("PsiphonRegions.flag(code)"))

        // ---------- exit box visibility ----------
        val refreshBoxes = home.substringAfter("private fun refreshHomeBoxes")
            .substringBefore("private fun exitLabel")
        // v1.15: the exit box is visible when connected (showing
        // the ACTUAL connected exit) even for auto, and when
        // disconnected only for warp / psiphon.
        check("exit box shows for warp / psiphon, or when connected (auto shows the real exit)",
            refreshBoxes.contains("val showExit = connected ||") &&
                refreshBoxes.contains("method == SimpleConnect.METHOD_WARP || method == SimpleConnect.METHOD_PSIPHON") &&
                refreshBoxes.contains("exitBox.visibility = if (showExit) View.VISIBLE else View.GONE"))
        check("tapping a method updates the pick AND the exit visibility at once",
            homeCode.contains("setOnClickListener { showMethodPicker() }") &&
                home.contains("fun setHomeMethod(ctx: Context, method: String)") &&
                refreshBoxes.contains("homeMethodValue.text"))

        // ---------- first-run progress ----------
        check("first-run labels are the exact Persian phases",
            home.contains("L(\"در حال ساخت وارپ…\", \"Creating WARP…\")") &&
                home.contains("L(\"در حال اسکن سایفون…\", \"Scanning Psiphon…\")") &&
                home.contains("L(\"در حال انتخاب بهترین روش…\", \"Picking the best method…\")"))
        check("first-run poll reads SimpleConnect.firstRunState every 500 ms",
            home.contains("SimpleConnect.firstRunState") &&
                home.contains("handler.postDelayed(this, 500)"))
        check("first-run card hides when the state is done or blank",
            home.contains("state == \"done\"") && home.contains("state.isBlank()"))
        check("first-run poll starts in startConnect, stops on cancel + on result",
            home.substringAfter("private fun startConnect()")
                .substringBefore("private fun setStatus")
                .contains("startFirstRunPoll()") &&
                homeCode.contains("stopFirstRunPoll()"))
        check("first-run card is the same card style (shared radius + padding)",
            home.substringAfter("private fun buildFirstRunCard")
                .substringBefore("private fun firstRunLabelFor")
                .contains("HOME_BOX_RADIUS_DP"))

        // ---------- Psiphon settings re-grouped by the NEW 3 methods ----------
        val psiphonPage = home.substringAfter("private fun showPsiphonSettings()")
            .substringBefore("private fun showTextInput")
        // v1.15: «اتصال خودکار» is the FIRST option in the
        // Psiphon method picker (auto / مستقیم / Cdn fronting /
        // Conduit).
        check("method picker is اتصال خودکار (first) / مستقیم / Cdn fronting / Conduit (new API)",
            psiphonPage.contains("PsiphonMethodsPure.METHOD_AUTO") &&
                psiphonPage.contains("PsiphonMethodsPure.METHOD_DIRECT") &&
                psiphonPage.contains("PsiphonMethodsPure.METHOD_CDN") &&
                psiphonPage.contains("PsiphonMethodsPure.METHOD_CONDUIT") &&
                psiphonPage.contains("L(\"اتصال خودکار\", \"Auto connect\")"))
        check("method picker reads/writes PsiphonOptions.psiphonMethod / setPsiphonMethod",
            psiphonPage.contains("PsiphonOptions.psiphonMethod(ctx)") &&
                psiphonPage.contains("PsiphonOptions.setPsiphonMethod(ctx, keys[which])"))
        check("option rows come ONLY from PsiphonMethodsPure.optionsForMethod(method)",
            psiphonPage.contains("PsiphonMethodsPure.optionsForMethod(method)") &&
                psiphonPage.contains("fun optRow(key: String, title: String, value: () -> String, onTap: () -> Unit)"))
        check("switching method re-groups immediately (buildRows + refreshRows)",
            psiphonPage.contains("PsiphonOptions.setPsiphonMethod(ctx, keys[which])") &&
                psiphonPage.contains("buildRows()\n                    refreshRows()"))
        check("CDN provider row reads/writes PsiphonOptions.cdnProvider / setCdnProvider",
            psiphonPage.contains("PsiphonOptions.cdnProvider(ctx)") &&
                psiphonPage.contains("PsiphonOptions.setCdnProvider(ctx, keys[which])"))
        check("CDN provider offers خودکار / Akamai / Fastly / Bunny",
            psiphonPage.contains("PsiphonMethodsPure.CDN_AUTO") &&
                psiphonPage.contains("PsiphonMethodsPure.CDN_AKAMAI") &&
                psiphonPage.contains("PsiphonMethodsPure.CDN_FASTLY") &&
                psiphonPage.contains("PsiphonMethodsPure.CDN_BUNNY"))
        check("old rung-pin grouping is GONE from the Psiphon page (no RUNG_ / header / showAll)",
            !psiphonPage.contains("RUNG_") &&
                !psiphonPage.contains("header(") &&
                !psiphonPage.contains("showAll"))
        check("auto-scan row keeps its VPN-off rule (never scans through a live tunnel)",
            psiphonPage.contains("if (SimpleConnect.isConnected(ctx))") &&
                psiphonPage.contains("منتظر خاموش شدن VPN…"))
        check("Psiphon settings summary uses the new method (no rung letters, no chain)",
            home.substringAfter("private fun psiphonSummary")
                .substringBefore("// ---------- themed dialogs ----------")
                .contains("PsiphonOptions.psiphonMethod(ctx)") &&
                !home.substringAfter("private fun psiphonSummary")
                    .substringBefore("// ---------- themed dialogs ----------")
                    .contains("RUNG_"))

        // ---------- connected box UNTOUCHED ----------
        check("boxCard keeps its 24dp top margin",
            home.contains("topMargin = SimpleTheme.dp(ctx, 24)"))
        check("boxCard keeps country + method + ping/down/up cells",
            home.contains("boxCountry") && home.contains("boxMethod") &&
                home.contains("boxPing") && home.contains("boxDown") && home.contains("boxUp"))

        println("== TestV114Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
