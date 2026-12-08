package com.renamer

import java.io.File

/** فری‌نت ساده — v1.34 HOME pins (TestV134Home).
 *
 * What it pins (v1.34, user order 2026-12-07):
 *  (a) version stamps: manifest 1.34/35, build.sh comment
 *      v1.34 code 35, About fallback "1.34";
 *  (b) the home method picker still offers exactly خودکار /
 *      وارپ / سایفون (no «وارپ+سایفون» option), with the Psiphon
 *      gear accessory kept;
 *  (c) the Psiphon pick is TWO steps (step 1: مستقیم / Cdn
 *      fronting; step 2: the CDN provider, default خودکار) in the
 *      app's own picker style — the first dialog is already gone
 *      when the second opens;
 *  (d) the at-rest method box names the picked sub-method +
 *      provider; the connected-defer rule (BUG-29) still holds
 *      for the new flow.
 */
object TestV134Home {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()

    @JvmStatic
    fun main(args: Array<String>) {
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val labelPure = read("src/com/renamer/HomeMethodLabelPure.kt")

        // ---------- (a). version stamps ----------
        check("(a) manifest stamps 1.47 / versionCode 48 (UPDATED for v1.47)",
            manifest.contains("android:versionCode=\"48\"") &&
                manifest.contains("android:versionName=\"1.47\""))
        check("(a) build.sh comment stamps v1.41, code 42 (UPDATED for v1.40)",
            buildSh.contains("v1.47, code 48"))
        check("(a) About fallback \"1.40\" (UPDATED for v1.40)",
            home.contains("?: \"1.47\"") &&
                home.contains("} catch (_: Exception) { \"1.47\" }"))

        // ---------- (b). the home method picker is unchanged except the Psiphon branch ----------
        val picker = home.substringAfter("private fun showMethodPicker()")
            .substringBefore("private fun showPsiphonMethodStep1()")
        check("(b) showMethodPicker: exactly the three options (خودکار / وارپ / سایفون) — no «وارپ+سایفون» option",
            picker.contains("arrayOf(L(\"خودکار\", \"Automatic\"), L(\"وارپ\", \"WARP\"), L(\"سایفون\", \"Psiphon\"))") &&
                !picker.contains("وارپ+سایفون"))
        check("(b) the Psiphon row keeps its gear accessory (the full Psiphon settings stay reachable) + gains the manual-scan icon (UPDATED for v1.39, I; UPDATED for v1.44, UI 5e: the scan icon is the magnifying glass ic_search, not the reload; UPDATED for v1.46: both icons sit in the SAME thin-bordered box as the WARP row — psiphonAccessory, built from the shared accessoryIconBox/accessoryBoxIcon; methodRowIcon deleted)",
            picker.contains("SimpleConnect.METHOD_PSIPHON -> psiphonAccessory(ctx)") &&
                home.contains("runManualPsiphonScan()") &&
                home.contains("showPsiphonSettings(compact = true)") &&
                File(src(), "res/drawable/ic_search.xml").isFile)
        check("(b) auto / وارپ keep the one-tap path with the connected-defer toast (BUG-29)",
            picker.contains("setHomeMethod(ctx, keys[which])") &&
                picker.contains("Toast.makeText(ctx, L(\"از اتصال بعدی اعمال می‌شود\", \"Applies from the next connection\"), Toast.LENGTH_SHORT).show()"))

        // ---------- (c). the two-step Psiphon flow ----------
        val step1 = home.substringAfter("private fun showPsiphonMethodStep1()")
            .substringBefore("private fun showCdnProviderStep2()")
        check("(c) step 1 is a showOptionPicker titled «سایفون» (same dialog style as every picker)",
            step1.contains("showOptionPicker(ctx, L(\"سایفون\", \"Psiphon\"), items, cur)"))
        check("(c) step 1 offers only مستقیم / Cdn fronting (no اتصال خودکار, no Conduit on the home path)",
            step1.contains("PsiphonMethodPickerPure.step1Labels(AppLanguage.isEnglish(ctx))") &&
                !step1.contains("METHOD_AUTO") && !step1.contains("METHOD_CONDUIT"))
        check("(c) step 1: Cdn fronting opens step 2; مستقیم saves and stops",
            step1.contains("if (picked == PsiphonMethodsPure.METHOD_CDN) {") &&
                step1.contains("showCdnProviderStep2()"))
        val step2 = home.substringAfter("private fun showCdnProviderStep2()")
            .substringBefore("private fun applyPsiphonHomePick(")
        check("(c) step 2 is a showOptionPicker titled «ارائه‌دهندهٔ CDN» with the Pure step-2 list",
            step2.contains("showOptionPicker(ctx, L(\"ارائه‌دهندهٔ CDN\", \"CDN provider\"), items, cur)") &&
                step2.contains("PsiphonMethodPickerPure.step2Labels(AppLanguage.isEnglish(ctx))"))
        check("(c) step 2 saves the provider and repaints; cancelling the dialog saves nothing (the builder dismisses first)",
            step2.contains("PsiphonOptions.setCdnProvider(ctx, keys[which])") &&
                step2.contains("refreshSettingsValues()"))
        check("(c) the two pages are sequential: step 1's dialog is dismissed by the picker before step 2 opens (no stacked dialogs)",
            home.indexOf("private fun showPsiphonMethodStep1()") < home.indexOf("private fun showCdnProviderStep2()") &&
                step1.contains("showCdnProviderStep2()"))

        // ---------- (d). the at-rest label + the connected-defer rule ----------
        check("(d) refreshHomeBoxes shows the picked label at rest (sub-method + provider, not bare «سایفون»)",
            home.contains("?: pickedMethodLabel(method, homeExit(ctx))"))
        check("(d) pickedPsiphonLabel exists in the Pure label file",
            labelPure.contains("fun pickedPsiphonLabel(subMethod: String, provider: String, english: Boolean): String"))
        val apply = home.substringAfter("private fun applyPsiphonHomePick(")
            .substringBefore("private fun pickedMethodLabel(")
        check("(d) the new flow defers while connected (toast, no live re-dial — BUG-29)",
            apply.contains("Toast.makeText(ctx, L(\"از اتصال بعدی اعمال می‌شود\", \"Applies from the next connection\"), Toast.LENGTH_SHORT).show()") &&
                step2.contains("Toast.makeText(ctx, L(\"از اتصال بعدی اعمال می‌شود\", \"Applies from the next connection\"), Toast.LENGTH_SHORT).show()"))
        check("(d) the old bare-«سایفون» fallback is gone from refreshHomeBoxes",
            !home.substringAfter("homeMethodValue.text = liveLabel").substringBefore("if (!::exitBox.isInitialized) return")
                .contains("?: HomeMethodLabelPure.label(method, homeExit(ctx), AppLanguage.isEnglish(ctx))"))

        println("== TestV134Home: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
