package com.renamer

import java.io.File

/** فری‌نت ساده — v1.25 HOME pins (TestV125Home).
 *
 * What it pins (v1.25, the auto-mode background prep + Bunny
 * label + safe speed fixes):
 *  (a) version stamps: manifest 1.25/26, build.sh comment
 *      v1.25 code 26, About fallback "1.25";
 *  (b) zero Lantern (user order 2026-12-05, standing);
 *  (c) the name + icon are untouched (user hold 2026-12-06:
 *      «فعلا نه اسمو عوض بکن نه آیکون رو»);
 *  (d) the v1.20 judge + the v1.19 disconnect proof + the
 *      method-box labels are untouched by the v1.25 speed work,
 *      and the traffic-verified green rule still stands (the
 *      probe overlap never writes connected| on a failed probe).
 */
object TestV125Home {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    private fun allFiles(dir: File): List<File> {
        val out = ArrayList<File>()
        val list = try { dir.listFiles() } catch (_: Exception) { null } ?: return out
        for (f in list) {
            if (f.isDirectory) out += allFiles(f) else out += f
        }
        return out
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val methodLabel = read("src/com/renamer/HomeMethodLabelPure.kt")
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val root = File(src())

        // ---------- (a). version stamps ----------
        check("(a) manifest stamps 1.40 / versionCode 41 (UPDATED for v1.40)",
            manifest.contains("android:versionCode=\"47\"") &&
                manifest.contains("android:versionName=\"1.46\""))
        check("(UPDATED for v1.40) (a) build.sh comment stamps v1.41, code 42",
            buildSh.contains("v1.46, code 47"))
        check("(a) About fallback is \"1.40\" (UPDATED for v1.40) (both sites)",
            home.contains("?: \"1.46\"") &&
                home.contains("} catch (_: Exception) { \"1.46\" }"))

        // ---------- (b). zero Lantern ----------
        val lanternHits = (
            allFiles(File(root, "src")) +
                allFiles(File(root, "res")) +
                allFiles(File(root, "assets")) +
                listOf(File(root, "AndroidManifest.xml"))
            ).filter { f ->
                try { f.readText().contains("lantern", ignoreCase = true) } catch (_: Exception) { false }
            }
        check("(b) zero Lantern in src/ + res/ + assets/ + AndroidManifest.xml (user order 2026-12-05, standing)",
            lanternHits.isEmpty())
        if (lanternHits.isNotEmpty()) {
            println("Lantern hits: ${lanternHits.joinToString { it.path }}")
        }

        // ---------- (c). name + icon untouched ----------
        check("(c) the label is FreeNet2026(simple) (v1.26 user-ordered rename)",
            manifest.contains("android:label=\"FreeNet2026(simple)\"") &&
                buildSh.contains("<string name=\"app_name\">FreeNet2026(simple)</string>"))
        check("(c) the in-app home title is still «اینترنت آزاد 2026» (separate from the launcher label)",
            home.contains("اینترنت آزاد 2026") || home.contains("اینترنت آزاد ۲۰۲۶"))

        // ---------- (d). v1.20 judge + v1.19 disconnect proof + method labels untouched ----------
        check("(d) the v1.20 judge is untouched (measurement-only: green at traffic-verified, no kill)",
            simple.contains("startWarpPostConnectMeasure(ctx.applicationContext") &&
                simple.contains("WarpJudgePure.shouldSaveSessionBaseline"))
        check("(d) the v1.19 disconnect proof is untouched (disconnectNow still decides the tap)",
            simple.contains("fun disconnectNow(") &&
                home.substringAfter("private fun onPowerTap()")
                    .substringBefore("override fun onActivityResult")
                    .contains("val proven = try { SimpleConnect.disconnectNow(this) }"))
        check("(d) the method-box labels are still «سایفون + akamai/bunny/fastly/edge» (one per provider pick)",
            methodLabel.contains("\"سایفون + akamai\"") &&
                methodLabel.contains("\"سایفون + fastly\"") &&
                methodLabel.contains("\"سایفون + bunny\"") &&
                methodLabel.contains("\"سایفون + edge\""))
        check("(d) traffic-verified green still stands (UPDATED for v1.39, F: the v1.25 traffic-verify failure lines are gone — a dead tunnel is now dropped for the NEXT candidate, never green and never a whole-tap failure)",
            service.contains("fail(\"dead-tunnel-next|") &&
                service.contains("connected but nothing loads — the tunnel carried no traffic; trying the next candidate") &&
                !service.contains("Psiphon traffic verify FAILED") &&
                !service.contains("no user traffic through the tunnel"))

        println("== TestV125Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
