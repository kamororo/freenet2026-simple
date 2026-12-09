package com.renamer

import java.io.File

/** فری‌نت ساده — v1.21 HOME pins (TestV121Home).
 *
 * Pure JVM, no Android: the home activity + SimpleConnect are
 * pinned by exact anchors in the live tree, the FreeNet-suite
 * way. No network use. Expect 0 FAIL.
 *
 * What it pins (user order 2026-12-06 ~13:19 — the method box
 * must name the live path):
 *  (a) the method box shows the LIVE Psiphon provider from the
 *      status file's CDN part (never «وارپ + سایفون» for a
 *      CDN-fronted tunnel) and the PICKED provider while
 *      connecting;
 *  (b) the box repaints at tap time (startConnect) and on the
 *      2 s tick while a connect is in flight — no
 *      refreshHomeBoxes ran mid-connect before;
 *  (c) a provider fail-fast reaches the user (status line +
 *      toast), not just the log;
 *  (d) the settings provider picker stores a Bunny pick for
 *      real (v1.19: the tap silently stored "auto");
 *  (e) version stamps: manifest 1.21/22, build.sh comment,
 *      About fallback "1.21";
 *  (f) the name + icon are untouched (user hold) and the v1.20
 *      judge / v1.19 disconnect proof are untouched.
 */
object TestV121Home {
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
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val labelPure = read("src/com/renamer/HomeMethodLabelPure.kt")

        // ---------- (a). the method box names the live provider ----------
        val boxes = home.substringAfter("private fun refreshHomeBoxes()")
            .substringBefore("private fun exitLabel")
        check("(a) refreshHomeBoxes reads the LIVE provider from the status file's CDN part (part 3)",
            boxes.contains("PsiphonConnect.status(ctx).split(\"|\").getOrNull(3)"))
        check("(a) the live Psiphon label comes from HomeMethodLabelPure.livePsiphonLabel (stored method + live part + pick + language)",
            boxes.contains("HomeMethodLabelPure.livePsiphonLabel(storedMethod, livePart, pickedProvider, AppLanguage.isEnglish(ctx))"))
        check("(a) the live branch no longer hardcodes «وارپ+سایفون» for every live Psiphon session",
            !boxes.contains("AetherBridge.isSessionRunning) \"وارپ+سایفون\"") &&
                !boxes.contains("-> if (method == SimpleConnect.METHOD_WARP"))
        check("(a) while connecting the box shows the PICKED provider (connectingPsiphonLabel, busy + psiphon method)",
            boxes.contains("else if (busy && method == SimpleConnect.METHOD_PSIPHON)") &&
                boxes.contains("HomeMethodLabelPure.connectingPsiphonLabel(storedMethod, pickedProvider, AppLanguage.isEnglish(ctx))"))
        // v1.34 (UPDATED for v1.34): the disconnected fallback is now
        // pickedMethodLabel — a Psiphon pick names its sub-method +
        // provider; other methods keep the plain label inside it.
        check("(a) the disconnected fallback is pickedMethodLabel (stored picks only)",
            boxes.contains("?: pickedMethodLabel(method, homeExit(ctx))"))
        check("(a) the pure labels spell the box exactly as ordered (lowercase providers)",
            labelPure.contains("\"سایفون + akamai\"") &&
                labelPure.contains("\"سایفون + fastly\"") &&
                labelPure.contains("\"سایفون + bunny\"") &&
                labelPure.contains("\"سایفون + edge\"") &&
                labelPure.contains("\"سایفون + conduit\"") &&
                labelPure.contains("\"وارپ + سایفون\""))

        // ---------- (b). mid-connect repaint ----------
        val startConnect = home.substringAfter("private fun startConnect()")
            .substringBefore("private fun setStatus(")
        check("(b) startConnect repaints the method box at tap time (picked provider while connecting)",
            startConnect.contains("busy = true") &&
                startConnect.indexOf("try { refreshHomeBoxes() }") > startConnect.indexOf("busy = true") &&
                startConnect.indexOf("try { refreshHomeBoxes() }") < startConnect.indexOf("setStatus(L(\"در حال اتصال…\""))
        val tick = home.substringAfter("private fun startBoxTick()")
            .substringBefore("private fun stopBoxTick()")
        check("(b) the 2 s tick repaints the method box while a connect is in flight (busy branch)",
            tick.contains("else if (busy)") &&
                tick.substringAfter("else if (busy)").contains("refreshHomeBoxes()"))

        // ---------- (c). the provider failure reaches the user ----------
        check("(c) a failed connect shows the provider reason (status line + toast), not the generic line",
            startConnect.contains("PsiphonConnect.lastFailureUserText") &&
                startConnect.contains("Toast.makeText(this, reason, Toast.LENGTH_LONG)") &&
                startConnect.contains("setStatus(reason)"))
        check("(c) the generic «ناموفق بود» line is still the fallback when there is no specific reason",
            startConnect.contains("setStatus(L(\"ناموفق بود، دوباره تلاش کنید\""))

        // ---------- (d). the Bunny pick stores for real ----------
        check("(d) the settings provider picker offers Bunny and stores the tap via setCdnProvider",
            home.contains("PsiphonMethodsPure.CDN_BUNNY") &&
                home.substringAfter("fun showCdnProviderPicker()")
                    .substringBefore("// v1.14 — every option below renders only when")
                    .contains("PsiphonOptions.setCdnProvider(ctx, keys[which])"))

        // ---------- (e). version stamps ----------
        // UPDATED for v1.25 (not a failure — the stamps move
        // with the release; TestV125Home pins 1.25/26 too).
        check("(e) manifest stamps 1.47 / versionCode 48 (UPDATED for v1.47)",
            manifest.contains("android:versionCode=\"49\"") &&
                manifest.contains("android:versionName=\"1.48\""))
        check("(UPDATED for v1.40) (e) build.sh comment stamps v1.41, code 42",
            buildSh.contains("v1.48, code 49"))
        check("(e) About fallback is \"1.47\" (UPDATED for v1.47)",
            home.contains("?: \"1.48\"") &&
                home.contains("} catch (_: Exception) { \"1.48\" }"))

        // ---------- (f). untouched: name, icon, v1.20 judge, v1.19 disconnect proof ----------
        check("(f) the label is FreeNet2026(simple) (v1.26 user-ordered rename)",
            manifest.contains("android:label=\"FreeNet2026(simple)\"") &&
                buildSh.contains("<string name=\"app_name\">FreeNet2026(simple)</string>"))
        check("(f) the v1.20 judge is untouched (measurement-only: green at traffic-verified, no kill)",
            simple.contains("startWarpPostConnectMeasure(ctx.applicationContext") &&
                simple.contains("WarpJudgePure.shouldSaveSessionBaseline"))
        check("(f) the v1.19 disconnect proof is untouched (disconnectNow still decides the tap)",
            simple.contains("fun disconnectNow(") &&
                home.substringAfter("private fun onPowerTap()")
                    .substringBefore("override fun onActivityResult")
                    .contains("val proven = try { SimpleConnect.disconnectNow(this) }"))

        println("== TestV121Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
