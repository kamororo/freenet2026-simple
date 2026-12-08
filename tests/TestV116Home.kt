package com.renamer

import java.io.File
import kotlin.math.sqrt

/** فری‌نت ساده — v1.16 HOME-UI pins (TestV116Home).
 *
 * Pure JVM, no Android: SimpleHomeGeometry + SimpleHalo
 * compile for real and run; the Activity is pinned by exact
 * anchors in the live tree, the FreeNet-suite way. No network
 * use. Expect 0 FAIL.
 *
 * What it pins (the 10 items, home half):
 *  4. the power button accepts touches only inside the
 *     visible button (halo arc + stroke ≈ 100dp — the
 *     300dp square's corners are ~212dp away and must not
 *     fire the click);
 *  6a. the Psiphon settings row labels the CDN provider
 *     («Cdn fronting — ارائه‌دهنده: خودکار», never a bare
 *     «· خودکار» that reads as the method);
 *  7. the CDN provider picker has FIVE choices (auto /
 *     Akamai / Fastly / Bunny / CDN Edge IPs) and picking
 *     one triggers its scan;
 *  8. every IP list shows at most 3 IPs tall and scrolls
 *     inside (dialog cap + 3-line EditText + count row values);
 *  9. every dialog content view is themed (night mode);
 *  10. the clean-IP-providers row AND its popup are GONE.
 */
object TestV116Home {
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

        // ---------- 4. power button hit area (runs for real + source pins) ----------
        val acceptDp = SimpleHalo.haloArcRadiusDp() + SimpleHalo.HALO_ARC_STROKE_DP
        check("power-button accept radius is the outermost hard ring (halo arc + stroke ≈ 100dp)",
            acceptDp > SimpleHomeGeometry.DISC_R_DP &&
                acceptDp < SimpleHomeGeometry.BUTTON_VIEW_DP / 2f)
        val cornerDp = SimpleHomeGeometry.BUTTON_VIEW_DP / 2f * sqrt(2f)
        check("the 300dp square's corners (~212dp from centre) are far outside the accept radius",
            cornerDp > acceptDp + 100f)
        check("halo arc + stroke still fits inside the view (the v1.3 guarantee)",
            SimpleHalo.haloArcFitsInsideView())
        val powerView = home.substringAfter("private inner class PowerButtonView")
            .substringBefore("override fun onDraw")
        check("PowerButtonView overrides onTouchEvent and refuses touches outside the button radius",
            powerView.contains("override fun onTouchEvent(event: android.view.MotionEvent)") &&
                powerView.contains("SimpleHalo.haloArcRadiusDp()") &&
                powerView.contains("if (dx * dx + dy * dy > acceptPx * acceptPx) return false"))
        check("a touch inside the radius falls through to the normal click path",
            powerView.contains("return super.onTouchEvent(event)"))

        // ---------- 6a. the provider is labelled, never bare ----------
        check("psiphonSummary labels the provider (ارائه‌دهنده:), it is never a bare «· خودکار»",
            home.contains("— \" + L(\"ارائه‌دهنده: \", \"Provider: \")") &&
                !home.contains("\" · \" + when (p) {"))
        check("psiphonSummary knows the CDN Edge IPs provider label",
            home.contains("PsiphonMethodsPure.CDN_EDGE -> L(\"CDN Edge IPs\""))

        // ---------- 7. five provider choices + NO scan on pick ----------
        // v1.39 (I): the v1.16 runProviderScan is DELETED — picking
        // a provider only SAVES the pick; the scan runs only on
        // the explicit scan tap (settings row or home picker icon).
        val picker = home.substringAfter("fun showCdnProviderPicker()")
            .substringBefore("// v1.14 — every option below renders only")
        check("the CDN provider picker has FIVE choices, CDN Edge IPs last",
            picker.contains("PsiphonMethodsPure.CDN_EDGE") &&
                picker.contains("L(\"CDN Edge IPs\", \"CDN Edge IPs\")") &&
                picker.contains("PsiphonMethodsPure.CDN_AUTO, PsiphonMethodsPure.CDN_AKAMAI,"))
        check("picking a provider only SAVES the pick — no scan is triggered (UPDATED for v1.39, I: runProviderScan deleted)",
            !home.contains("fun runProviderScan(provider: String)") &&
                !home.contains("runProviderScan(keys[which])") &&
                picker.contains("PsiphonOptions.setCdnProvider(ctx, keys[which])") &&
                picker.contains("refreshRows()"))
        check("cdnProviderLabel knows the CDN Edge IPs label",
            home.contains("PsiphonMethodsPure.CDN_EDGE -> L(\"CDN Edge IPs\", \"CDN Edge IPs\")"))

        // ---------- 8. IP lists: at most 3 tall, scrollable inside ----------
        check("showInfoDialog caps the ScrollView to ~3 lines (3 × 20dp + 24dp padding)",
            home.contains("SimpleTheme.dp(ctx, 3 * 20 + 24)"))
        check("showTextInput caps multiline inputs to 3 visible lines with a vertical scroll bar",
            home.contains("setMaxLines(3)") &&
                home.contains("isVerticalScrollBarEnabled = true"))
        check("the CDN Edge IPs row shows a COUNT, not the full list",
            home.contains("val n = PsiphonOptions.cdnEdgeIps(ctx).split(',', '\\n').count { it.trim().isNotEmpty() }") &&
                home.contains("if (n > 0) L(\"\$n آی‌پی\", \"\$n IPs\") else \"—\""))
        check("the clean IPs row shows a COUNT, not the full list",
            home.contains("val n = PsiphonOptions.cleanIps(ctx).split(',', '\\n').count { it.trim().isNotEmpty() }"))

        // ---------- 9. night-mode theming: every dialog content view ----------
        check("showTextInput's EditText uses the themed text + hint colours (the item-9 bug)",
            home.contains("setTextColor(Color.parseColor(SimpleTheme.text(ctx)))") &&
                home.contains("setHintTextColor(Color.parseColor(SimpleTheme.sub(ctx)))"))
        check("showInfoDialog's TextView uses the themed text colour",
            home.substringAfter("private fun showInfoDialog")
                .substringBefore("private fun showTextInput")
                .contains("setTextColor(Color.parseColor(SimpleTheme.text(ctx)))"))

        // ---------- 10. the clean-IP-providers row is GONE ----------
        check("no cleanipproviders optRow anywhere in the Activity",
            !home.contains("optRow(\"cleanipproviders\""))
        check("cleanipproviders is not in knownOptionKeys",
            !home.substringAfter("val knownOptionKeys = setOf(")
                .substringBefore(")").contains("cleanipproviders"))
        check("no clean-IP-providers popup text anywhere (the row AND its popup are deleted)",
            !home.contains("ارائه‌دهنده‌های آی‌پی تمیز"))
        check("the max-clean-IPs row is untouched (the user said leave it alone)",
            home.contains("optRow(\"cleanipmax\""))

        // ---------- version stamp: About shows 1.18 ----------
        // v1.19 (audit BUG-59): About reads the version from
        // the package — no hardcoded version literal remains.
        check("About shows the version from the package (never a hardcoded literal)",
            home.contains("getPackageInfo(ctx.packageName, 0).versionName") &&
                !home.contains("نسخه ۱٫۱۸") && !home.contains("نسخه ۱٫۱۷"))

        println("== TestV116Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
