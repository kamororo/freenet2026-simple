package com.renamer

import java.io.File

/** فری‌نت ساده — v1.18 HOME pins (TestV118Home).
 *
 * Pure JVM, no Android: the home activity is pinned by exact
 * anchors in the live tree, the FreeNet-suite way. No network
 * use. Expect 0 FAIL.
 *
 * What it pins (the button bug, home half):
 *  (a) reconcile never clears a traffic-verified live status
 *      (heartbeat-gated, not the blind transport check);
 *  (b) the disconnect path is driven by the proven stop
 *      (covered in TestV118Model — here: the tap takes the
 *      disconnect branch on the reality-based isConnected);
 *  (c) the power tap takes disconnect when a TUN is up
 *      regardless of the status row (isConnected is
 *      reality-based via liveMethod's heartbeat fallback);
 *  (d) the tick keeps a live connected status green (the
 *      reconcile runs before the guard, and the guard reads
 *      the reality-based isConnected).
 */
object TestV118Home {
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

        // ---------- (a). reconcile: heartbeat-gated, never the blind transport check ----------
        val reconcile = home.substringAfter("private fun reconcileStalePsiphon()")
            .substringBefore("private fun refreshState()")
        check("reconcileStalePsiphon: the clear decision goes through PsiphonLivePure.mayClearStale (heartbeat age), not isAnyVpnOn",
            reconcile.contains("PsiphonLivePure.mayClearStale(status, age)") &&
                reconcile.contains("PsiphonConnect.heartbeatAgeMs(this)") &&
                !reconcile.contains("WarpIdentity.isAnyVpnOn(this)"))
        check("reconcileStalePsiphon: the clear log names the real reason (the service stopped proving liveness)",
            reconcile.contains("the :psiphon service stopped proving liveness"))
        check("reconcileStalePsiphon: still clears the status file when the decision says stale",
            reconcile.contains("PsiphonConnect.clearStatus(this)"))

        // ---------- (d). the tick keeps a live status green ----------
        check("refreshState: the reconcile still runs BEFORE the repaint (covers onResume)",
            home.substringAfter("private fun refreshState()")
                .substringBefore("private fun refreshBox()")
                .let { body ->
                    body.contains("reconcileStalePsiphon()") &&
                        body.contains("refreshButton()") &&
                        body.indexOf("reconcileStalePsiphon()") <
                            body.indexOf("refreshButton()")
                })
        check("the 2s tick: the reconcile still runs before the stale-green guard reads isConnected",
            home.substringAfter("private fun startBoxTick()")
                .substringBefore("private fun stopBoxTick()")
                .contains("reconcileStalePsiphon()"))

        // ---------- (c). the power tap reads reality ----------
        check("onPowerTap: the disconnect branch reads isConnected — which is reality-based since v1.18 (liveMethod heartbeat fallback)",
            home.substringAfter("private fun onPowerTap()")
                .substringBefore("override fun onActivityResult")
                .contains("if (SimpleConnect.isConnected(this)) {"))
        check("onPowerTap: the v1.18 note says isConnected reads REALITY and a tap on a live tunnel never starts a second connect",
            home.contains("isConnected reads REALITY") &&
                home.contains("NEVER starts a second connect"))

        // ---------- version stamp: About shows 1.18 ----------
        // v1.19 (audit BUG-59): About reads the version from
        // the package — no hardcoded version literal remains.
        check("About shows the version from the package (never a hardcoded literal)",
            home.contains("getPackageInfo(ctx.packageName, 0).versionName") &&
                !home.contains("نسخه ۱٫۱۸") && !home.contains("نسخه ۱٫۱۷"))

        println("== TestV118Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
