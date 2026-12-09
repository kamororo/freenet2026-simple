package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.48 pins (TestV148Model):
 *  The About dialog's three rows all use the SAME row layout
 *  now — label at the row START side, value at the row END side,
 *  on ONE line: سازنده / کامیار, کانال تلگرام / @internet_azad_2026,
 *  نسخه: / the version from the package. v1.47 showed the
 *  Telegram label on its own line with the handle below it and
 *  the version as a lone left-aligned «نسخه 1.47» line (04:06
 *  screenshot): those two were plain WRAP_CONTENT children of
 *  the vertical body, and the app has no supportsRtl, so the
 *  body's RTL layoutDirection is ignored and every child lands
 *  on the physical left. Fix: all three rows are RelativeLayouts
 *  with the creator row's absolute left/right rules; the handle
 *  is 14sp, single-line, never truncated (AboutRowFitPure proves
 *  label + value fit the dialog's content width).
 *  The WHITE box in that screenshot is NOT a bug and is NOT
 *  changed: pixel-proven, the phone is in DAY mode (settings
 *  cards behind the dim are white, title and «کامیار» are dark
 *  text, the handle is DAY_ACCENT #7C3EDD), so the dialog
 *  correctly wears the light theme through themedDialog +
 *  widenDialog (fill SimpleTheme.card). Forcing a dark card
 *  would break day mode. Pinned here: no hardcoded fill in
 *  showAbout, widenDialog after show.
 *  NO version pin in this file: the build agent owns the bump
 *  to 1.48 / code 49 (manifest, build.sh, About fallback) and
 *  updates the version-stamp assertions. The version value here
 *  is only ever a 4-char string read from the package.
 *  Honest limit: the JVM suite pins the row structure, the
 *  single-line handle and the width fit; the rendered pixels
 *  (handle on one line beside its label, on the phone screen)
 *  are Android / phone-only — only a phone screenshot settles
 *  the real one-line fit.
 *  See V148Pure.kt. */
object TestV148Model {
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
        val S = "src/com/renamer/"
        val home = read(S + "SimpleHomeActivity.kt")

        val aboutFn = home.substringAfter("private fun showAbout()")
            .substringBefore("    // ---------- v1.26 (item 1)")

        // ---------- (1) three rows, in order, same layout ----------
        val creatorAt = aboutFn.indexOf("creatorRow")
        val telegramAt = aboutFn.indexOf("telegramRow")
        val versionAt = aboutFn.indexOf("versionRow")
        check("(1) three rows in order: سازنده, کانال تلگرام, نسخه",
            creatorAt >= 0 && telegramAt > creatorAt && versionAt > telegramAt &&
                aboutFn.indexOf("سازنده") < aboutFn.indexOf("کانال تلگرام") &&
                aboutFn.indexOf("کانال تلگرام") < aboutFn.indexOf("نسخه:"))
        check("(1) rows are added to the body in that order",
            aboutFn.indexOf("body.addView(creatorRow)") < aboutFn.indexOf("body.addView(telegramRow)") &&
                aboutFn.indexOf("body.addView(telegramRow)") < aboutFn.indexOf("body.addView(versionRow)"))
        check("(1) all three rows are RelativeLayouts with ABSOLUTE left/right rules (no direction dependence)",
            aboutFn.split("RelativeLayout(ctx)").size - 1 == 3 &&
                aboutFn.split("addRule(labelRule)").size - 1 == 3 &&
                aboutFn.split("addRule(valueRule)").size - 1 == 3)
        check("(1) no weighted spacer and no MATCH_PARENT text row (the v1.5 breakage)",
            !aboutFn.contains(", 1f)") &&
                !aboutFn.contains("0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)") &&
                aboutFn.split("MATCH_PARENT").size - 1 == 4) // only the body + the three rows are full-width; every text view is WRAP_CONTENT

        // ---------- (2) Telegram: label + handle on ONE line ----------
        val telegramFn = aboutFn.substringAfter("val telegramRow")
            .substringBefore("body.addView(telegramRow)")
        check("(2) Telegram row holds BOTH the label and the handle (same line, same row)",
            telegramFn.contains("L(\"کانال تلگرام:\", \"Telegram channel:\")") &&
                telegramFn.contains("textDirection = View.TEXT_DIRECTION_LTR") &&
                telegramFn.contains("val handle = \"@internet_azad_2026\""))
        check("(2) handle is single-line, 14sp, never truncated (maxLines = 1, no ellipsize)",
            telegramFn.contains("maxLines = 1") &&
                telegramFn.contains("SimpleTheme.textView(ctx, 14f, SimpleTheme.accent(ctx), true)") &&
                !telegramFn.contains("ellipsize"))
        check("(2) handle still tappable: underlined, t.me chooser, same strings",
            telegramFn.contains("UnderlineSpan()") &&
                telegramFn.contains("Uri.parse(\"https://t.me/internet_azad_2026\")") &&
                telegramFn.contains("L(\"باز کردن با تلگرام\", \"Open with Telegram\")"))
        check("(2) Telegram label is NOT a lone body child any more (the v1.47 wrap)",
            !aboutFn.contains("body.addView(SimpleTheme.textView(ctx, 15f, SimpleTheme.sub(ctx)).apply {\n            text = L(\"کانال تلگرام:\""))

        // ---------- (3) version row: same right-pattern ----------
        val versionFn = aboutFn.substringAfter("val versionRow")
            .substringBefore("body.addView(versionRow)")
        check("(3) version row: label «نسخه:» at the row start, value at the row end, one line",
            versionFn.contains("L(\"نسخه:\", \"Version:\")") &&
                versionFn.contains("addRule(labelRule)") &&
                versionFn.contains("addRule(valueRule)"))
        check("(3) version value still read from the package, never hardcoded",
            versionFn.contains("getPackageInfo(ctx.packageName, 0).versionName") &&
                versionFn.contains("text = versionName") &&
                !aboutFn.contains("نسخه \$versionName") &&
                !aboutFn.contains("Version \$versionName"))
        check("(3) version value matches the other values (15sp, text colour, bold)",
            versionFn.contains("SimpleTheme.textView(ctx, 15f, SimpleTheme.text(ctx), true)"))

        // ---------- (4) dialog: themed, widened, no forced fill ----------
        check("(4) About goes through themedDialog + widenDialog after show",
            aboutFn.contains("themedDialog(ctx)") &&
                aboutFn.contains(".show().also { widenDialog(it) }"))
        check("(4) title «درباره ما» and «باشه» button unchanged",
            aboutFn.contains(".setTitle(L(\"درباره ما\", \"About us\"))") &&
                aboutFn.contains(".setPositiveButton(L(\"باشه\", \"OK\"), null)"))
        check("(4) no hardcoded dialog fill in showAbout (the white box is the themed day fill, not forced)",
            !aboutFn.contains("NIGHT_CARD") && !aboutFn.contains("DAY_CARD") &&
                !aboutFn.contains("#1C1D22") && !aboutFn.contains("setBackgroundDrawable") &&
                !aboutFn.contains("background ="))
        val widenFn = home.substringAfter("private fun widenDialog(dialog: AlertDialog)")
            .substringBefore("private fun showOptionPicker(")
        check("(4) widenDialog fills from the theme (SimpleTheme.card), not a hardcoded colour",
            widenFn.contains("SimpleTheme.roundedOutline(") &&
                widenFn.contains("SimpleTheme.card(this)"))

        // ---------- (5) width fit: label + value fit the dialog ----------
        check("(5) content width is screen minus widenDialog margin minus body padding",
            AboutRowFitPure.contentWidthDp(360f) == 288f &&
                AboutRowFitPure.contentWidthDp(440f) == 368f)
        check("(5) Telegram row fits on a narrow 360dp phone, FA and EN",
            AboutRowFitPure.fits("کانال تلگرام:", 15f, false, "@internet_azad_2026", 14f, true, 360f) &&
                AboutRowFitPure.fits("Telegram channel:", 15f, true, "@internet_azad_2026", 14f, true, 360f))
        check("(5) Telegram row fits on the user's ~440dp phone, FA and EN",
            AboutRowFitPure.fits("کانال تلگرام:", 15f, false, "@internet_azad_2026", 14f, true, 440f) &&
                AboutRowFitPure.fits("Telegram channel:", 15f, true, "@internet_azad_2026", 14f, true, 440f))
        check("(5) creator + version rows fit on a narrow 360dp phone, FA and EN",
            AboutRowFitPure.fits("سازنده: ", 15f, false, "کامیار", 15f, false, 360f) &&
                AboutRowFitPure.fits("Creator: ", 15f, true, "Kamyar", 15f, true, 360f) &&
                AboutRowFitPure.fits("نسخه:", 15f, false, "1.47", 15f, true, 360f) &&
                AboutRowFitPure.fits("Version:", 15f, true, "1.47", 15f, true, 360f))
        check("(5) the fit is real: a wider handle would NOT fit (the bound bites)",
            !AboutRowFitPure.fits("کانال تلگرام:", 15f, false, "@internet_azad_2026_extra_long_handle", 14f, true, 360f))

        println("== TestV148Model: $passed passed, $failed failed ==")
        if (failed > 0) {
            println("== TestV148Model FAILED ==")
            kotlin.system.exitProcess(1)
        }
    }
}
