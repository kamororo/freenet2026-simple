package com.renamer

import java.io.File

/** فری‌نت ساده — v1.20 HOME pins (TestV120Home).
 *
 * Pure JVM, no Android: the home activity + SimpleConnect are
 * pinned by exact anchors in the live tree, the FreeNet-suite
 * way. No network use. Expect 0 FAIL.
 *
 * What it pins (the 4t4i log's WARP judge bug — user words:
 * «وارپ رو که زدم بسازه بار اول کانکت نشد، سه بار روش زدم تا وصل
 * شد! ... دکمه سبز نمیشه و قطع میشه. باید تا اتصال رو برقرار کرد
 * سبز بشه!»):
 *  (a) the button turns green the instant traffic verification
 *      passes — the connect worker returns right after the
 *      handover (busy=false + refreshState), with no judge
 *      probe inside the worker;
 *  (b) the state machine: busy means CONNECTING (amber) and a
 *      live engine with busy=false means CONNECTED (green) —
 *      so green needs the worker to RETURN, which the detached
 *      judge now lets it do;
 *  (c) version stamps: manifest 1.20/21, build.sh comment,
 *      About fallback "1.20";
 *  (d) the v1.19 disconnect proof is untouched (branch=disconnect
 *      still decides on disconnectNow's proof; taps while
 *      disconnecting are still ignored).
 */
object TestV120Home {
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

        // ---------- (a). green the instant traffic is verified ----------
        val tunOnceAt = simple.indexOf("private fun connectWarpHeadlessTunOnce(")
        val tunOnceSrc = if (tunOnceAt >= 0) simple.substring(tunOnceAt, simple.indexOf("private fun startWarpPostConnectMeasure(", tunOnceAt)) else ""
        check("(a) the worker returns Ok right after the green handover — no judge probe runs inside it",
            tunOnceSrc.contains("startWarpPostConnectMeasure(ctx.applicationContext, useRec.gatewayIp, port)") &&
                tunOnceSrc.contains("return TunResult.Ok") &&
                !tunOnceSrc.contains("measureSpeedThroughSocks"))
        val connectAt = home.indexOf("private fun startConnect()")
        val connectSrc = if (connectAt >= 0) home.substring(connectAt, home.indexOf("private fun setStatus(", connectAt)) else ""
        check("(a) on worker return the UI clears busy and repaints at once (green, not after a judge)",
            connectSrc.contains("busy = false") &&
                connectSrc.contains("refreshState()") &&
                connectSrc.contains("if (gen != connectGen) return@runOnUiThread"))
        check("(a) the connect completion paints 'Connected' on success (never waits for a summary)",
            connectSrc.contains("setStatus(L(\"متصل شد\", \"Connected\"))"))

        // ---------- (b). the state machine ----------
        val stateAt = home.indexOf("private fun currentState()")
        val stateSrc = if (stateAt >= 0) home.substring(stateAt, home.indexOf("private fun stateKey()", stateAt)) else ""
        check("(b) currentState: disconnecting wins, then busy = CONNECTING, then a live engine = CONNECTED",
            // UPDATED for v1.28 (item 9): the order moved into the pure
            // DisconnectUiPure.state (+ the background-teardown flag,
            // which reads DISCONNECTED) — same precedence, run for real.
            stateSrc.contains("DisconnectUiPure.UiState.DISCONNECTING -> State.DISCONNECTING") &&
                stateSrc.contains("SimpleConnect.isConnected(this)") &&
                DisconnectUiPure.state(true, false, true, true) == DisconnectUiPure.UiState.DISCONNECTING &&
                DisconnectUiPure.state(false, false, true, true) == DisconnectUiPure.UiState.CONNECTING &&
                DisconnectUiPure.state(false, false, false, true) == DisconnectUiPure.UiState.CONNECTED)
        check("(b) refreshState repaints the button from the live engine (green reads reality, not a stored row)",
            home.contains("private fun refreshState()") &&
                home.substringAfter("private fun refreshState()").substringBefore("private fun refreshBox()")
                    .contains("SimpleConnect.liveEngine(this)"))
        check("(b) the 2 s box tick repaints a dead tunnel at once (no stale green)",
            home.contains("private fun startBoxTick()") &&
                home.substringAfter("private fun startBoxTick()").substringBefore("private fun stopBoxTick()")
                    // UPDATED for v1.28 (item 9): gated by the teardown flag.
                    .contains("val connectedNow = !teardownInBackground && SimpleConnect.isConnected"))

        // ---------- (c). version stamps ----------
        // UPDATED for v1.47 (not a failure — the stamps move
        // with the release; TestV125Home pins 1.25/26 too).
        check("(c) manifest stamps 1.47 / versionCode 48 (UPDATED for v1.47)",
            manifest.contains("android:versionCode=\"48\"") &&
                manifest.contains("android:versionName=\"1.47\""))
        check("(UPDATED for v1.40) (c) build.sh comment stamps v1.41, code 42",
            buildSh.contains("v1.47, code 48"))
        check("(c) About fallback is \"1.47\" (UPDATED for v1.47) (the package version is the source; the fallback only matters if PackageManager fails)",
            home.contains("?: \"1.47\"") &&
                !home.substringAfter("private fun showAbout()").substringBefore("private fun showLogPopup")
                    .contains("نسخه ۱٫۲۰"))
        check("(c) the label is FreeNet2026(simple) (v1.26 user-ordered rename)",
            manifest.contains("android:label=\"FreeNet2026(simple)\""))

        // ---------- (d). the v1.19 disconnect proof is untouched ----------
        val tap = home.substringAfter("private fun onPowerTap()")
            .substringBefore("override fun onActivityResult")
        check("(d) a tap while disconnecting is still ignored entirely",
            tap.contains("if (disconnecting) return"))
        check("(d) the disconnect branch still decides on disconnectNow's Boolean proof",
            tap.contains("val proven = try { SimpleConnect.disconnectNow(this) }"))
        check("(d) on an UNPROVEN stop the green still comes back (toast + refresh, no lying)",
            tap.contains("disconnect failed — still connected") &&
                tap.contains("disconnecting = false"))
        check("(d) disconnectNow still exists and still proves the stop (v1.19 proof untouched)",
            simple.contains("fun disconnectNow("))

        println("== TestV120Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
