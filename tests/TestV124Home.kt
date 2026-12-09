package com.renamer

import java.io.File

/** فری‌نت ساده — v1.24 HOME pins (TestV124Home).
 *
 * Pure JVM, no Android: the home activity + manifest +
 * build.sh + the source tree are pinned by exact anchors,
 * the FreeNet-suite way. No network use. Expect 0 FAIL.
 *
 * What it pins (v1.24, the direct follow-up to the v1.23
 * device test, 2026-12-06 17:22:27–17:25:27 Tehran, log
 * https://pb.echo-333.workers.dev/NQ67 — all 5 direct CDN
 * connects succeeded, Bunny connected on device for the
 * first time, but the provider pick was not enforced and
 * the quick test never filled the scanner fields fast;
 * user order: «چک کن لاگو کامل درستشون بکن»):
 *  (a) version stamps: manifest 1.25/26, build.sh comment
 *      v1.25 code 26, About fallback "1.25";
 *  (b) zero Lantern anywhere in src/ + the manifest +
 *      res/ + assets/ (user order 2026-12-05, standing);
 *  (c) the name + icon are untouched (user hold
 *      2026-12-06: «فعلا نه اسمو عوض بکن نه آیکون رو») —
 *      label still freenet2026(2);
 *  (d) the v1.20 judge and the v1.19 disconnect proof are
 *      untouched by the v1.24 isolation + quick-test work,
 *      and the method-box labels are still
 *      «سایفون + akamai/bunny/fastly/edge».
 */
object TestV124Home {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    /** Every file under [dir], recursively (missing dir = none). */
    private fun allFiles(dir: File): List<File> {
        if (!dir.exists()) return emptyList()
        val out = ArrayList<File>()
        dir.walkTopDown().forEach { if (it.isFile) out += it }
        return out
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val methodLabel = read("src/com/renamer/HomeMethodLabelPure.kt")
        val root = File(src())

        // ---------- (a). version stamps ----------
        check("(a) manifest stamps 1.47 / versionCode 48 (UPDATED for v1.47)",
            manifest.contains("android:versionCode=\"50\"") &&
                manifest.contains("android:versionName=\"1.49\""))
        check("(UPDATED for v1.40) (a) build.sh comment stamps v1.41, code 42",
            buildSh.contains("v1.49, code 50"))
        check("(a) About fallback is \"1.47\" (UPDATED for v1.47) (both sites)",
            home.contains("?: \"1.49\"") &&
                home.contains("} catch (_: Exception) { \"1.49\" }"))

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

        println("== TestV124Home: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
