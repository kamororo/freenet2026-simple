package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.46 pins (TestV146Model):
 *  Fix 1 — the WARP rescan help dialog is themed: showWarpRescanHelp
 *  was the ONE themedDialog shown WITHOUT widenDialog, so its
 *  window kept the stock Material grey box (01:54 screenshot: a
 *  light-grey box clashing with the dark sheet) instead of the
 *  app's dark card colour, 20dp corners and wide layout. Fix:
 *  `.show().also { widenDialog(it) }` — title, body and "باشه"
 *  byte-identical, styling only.
 *  Fix 2 — the Psiphon row's icons are boxed: the WARP row's two
 *  icons sit in one thin-bordered box (v1.44 UI 5d) but the
 *  Psiphon row's magnifier + gear were two separate 34dp buttons
 *  with their own backgrounds (01:55 screenshot). Fix: both rows
 *  build from the SAME shared helpers — accessoryIconBox (the
 *  v1.44 WARP box, extracted verbatim) + accessoryBoxIcon (the
 *  30dp in-box icon) — identical box style and icon size by
 *  construction; actions unchanged; methodRowIcon deleted.
 *  Honest limit: the JVM suite pins the specs + the source wiring;
 *  the rendered pixels (window background, boxed layout) are
 *  Android-only — only the phone screenshot settles them.
 *  See V146Pure.kt. */
object TestV146Model {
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
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")

        val helpFn = home.substringAfter("private fun showWarpRescanHelp()")
            .substringBefore("private fun startWarpRescan")
        val warpBox = home.substringAfter("private fun warpRescanAccessory")
            .substringBefore("private fun psiphonAccessory")
        val psiphonBox = home.substringAfter("private fun psiphonAccessory")
            .substringBefore("private fun showWarpRescanHelp")
        val sharedBox = home.substringAfter("private fun accessoryIconBox")
            .substringBefore("private fun accessoryBoxIcon")
        val boxIcon = home.substringAfter("private fun accessoryBoxIcon")
            .substringBefore("private fun warpRescanAccessory")

        // ---------- (1) the shared accessory-box spec (pure) ----------
        check("(1) ONE box spec for both rows: 10dp corners, 4dp box padding, 30dp icons, 6dp icon padding, 10dp outer / 8dp inner margins",
            MethodRowAccessoryPure.SHARED_BOX ==
                MethodRowAccessoryPure.AccessoryBoxSpec(10, 4, 30, 6, 10, 8))
        check("(1) specFor returns the SAME box for the WARP row and the Psiphon row — there is no per-row spec",
            MethodRowAccessoryPure.specFor("warp") == MethodRowAccessoryPure.specFor("psiphon") &&
                MethodRowAccessoryPure.specFor("warp") == MethodRowAccessoryPure.SHARED_BOX)
        check("(1) rowsMatch: identical specs match; any per-row difference is a bug, not a variant",
            MethodRowAccessoryPure.rowsMatch(
                MethodRowAccessoryPure.SHARED_BOX, MethodRowAccessoryPure.SHARED_BOX) &&
                !MethodRowAccessoryPure.rowsMatch(
                    MethodRowAccessoryPure.SHARED_BOX,
                    MethodRowAccessoryPure.SHARED_BOX.copy(iconSizeDp = 34)))

        // ---------- (2) the themed dialog-window spec (pure) ----------
        check("(2) the themed dialog window: 20dp corners, 16dp per side — the widenDialog constants",
            WarpHelpDialogPure.THEMED_WINDOW == WarpHelpDialogPure.DialogWindowSpec(20, 16) &&
                home.contains("const val DIALOG_SIDE_MARGIN_DP = 16") &&
                home.contains("const val DIALOG_RADIUS_DP = 20"))
        check("(2) the help dialog is themed exactly when it goes through widenDialog — a themedDialog builder alone is NOT enough (that was the v1.45 bug)",
            WarpHelpDialogPure.isThemed(true) && !WarpHelpDialogPure.isThemed(false))

        // ---------- (3) Fix 1 wiring: the help dialog is widened ----------
        check("(3) showWarpRescanHelp goes through widenDialog after show (the one missing call — every other dialog already did)",
            helpFn.contains(".show().also { widenDialog(it) }"))
        check("(3) the help dialog still uses the themed builder and keeps the EXACT title, body and «باشه» button — styling only, no wording change",
            helpFn.contains("themedDialog(ctx)") &&
                helpFn.contains("L(\"دکمهٔ اسکن وارپ\", \"WARP rescan button\")") &&
                helpFn.contains("آی‌پی‌های وارپ رو روی اینترنت فعلیت تست می‌کنه و سریع‌ترین رو برای اتصال بعدی نگه می‌داره.") &&
                helpFn.contains(".setPositiveButton(L(\"باشه\", \"OK\"), null)"))

        // ---------- (4) Fix 2 wiring: one shared box, both rows ----------
        check("(4) the shared box is the v1.44 WARP box verbatim: accentSoft fill, 1dp accent outline, 10dp corners, 4dp padding, 10/8 physical margins",
            sharedBox.contains("SimpleTheme.roundedOutline(SimpleTheme.accentSoft(ctx), SimpleTheme.accent(ctx), 10, ctx)") &&
                sharedBox.contains("setPadding(SimpleTheme.dp(ctx, 4), SimpleTheme.dp(ctx, 4), SimpleTheme.dp(ctx, 4), SimpleTheme.dp(ctx, 4))") &&
                sharedBox.contains("leftMargin = SimpleTheme.dp(ctx, if (rtl) 10 else 8)") &&
                sharedBox.contains("rightMargin = SimpleTheme.dp(ctx, if (rtl) 8 else 10)"))
        check("(4) the in-box icon is 30dp with 6dp padding, accent tint, and NO individual background (the box is the background)",
            boxIcon.contains("LinearLayout.LayoutParams(SimpleTheme.dp(ctx, 30), SimpleTheme.dp(ctx, 30))") &&
                boxIcon.contains("setPadding(pad, pad, pad, pad)") &&
                !boxIcon.contains("background ="))
        check("(4) the WARP row is built from the shared helpers (pixel-identical refactor — same box, same reload icon, same «?»)",
            warpBox.contains("accessoryIconBox(ctx)") &&
                warpBox.contains("accessoryBoxIcon(ctx, R.drawable.ic_reload,") &&
                warpBox.contains("startWarpRescan(it)") &&
                warpBox.contains("text = \"?\"") &&
                warpBox.contains("showWarpRescanHelp()"))
        check("(4) the Psiphon row is built from the SAME shared helpers — magnifier + gear in the identical box, actions unchanged",
            home.contains("SimpleConnect.METHOD_PSIPHON -> psiphonAccessory(ctx)") &&
                psiphonBox.contains("accessoryIconBox(ctx)") &&
                psiphonBox.contains("accessoryBoxIcon(ctx, R.drawable.ic_search,") &&
                psiphonBox.contains("accessoryBoxIcon(ctx, R.drawable.ic_settings,") &&
                psiphonBox.contains("runManualPsiphonScan()") &&
                psiphonBox.contains("showPsiphonSettings(compact = true)"))
        check("(4) methodRowIcon is gone — no 34dp per-icon button with its own background survives anywhere in the file",
            !home.contains("methodRowIcon") &&
                !home.contains("LinearLayout.LayoutParams(SimpleTheme.dp(ctx, 34), SimpleTheme.dp(ctx, 34))"))

        // ---------- (5) version ----------
        // v1.47 (UPDATED: manifest 1.47 / 48, About fallback 1.47.
        // build.sh is the build agent's file — it still says
        // VER=1.46 + freenet-146 until the build agent bumps it.)
        check("version: manifest 1.47 / 48, About fallback 1.47, build.sh still VER=1.46 + freenet-146 (build agent) + Muse cert",
            manifest.contains("android:versionCode=\"48\"") && manifest.contains("android:versionName=\"1.47\"") &&
                home.contains("?: \"1.47\"") && home.contains("} catch (_: Exception) { \"1.47\" }") &&
                buildSh.contains("VER=1.46") && buildSh.contains("/workspace/work/freenet-146/out") &&
                buildSh.contains("freenet-146") && !buildSh.contains("freenet-145") &&
                buildSh.contains("WANT_CERT=\${WANT_CERT:-b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7}"))

        println("== TestV146Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
