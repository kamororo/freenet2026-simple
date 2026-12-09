package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.26 pins (TestV126Model).
 *
 * Pure JVM: UpdateCheckPure + the v1.26 PsiphonConfigPure helpers
 * compile and run for real; the Android wiring (AppUpdater,
 * ApkProvider, the home dialogs, the WARP rescan, the edge dial)
 * is pinned by exact anchors in the live tree. Expect 0 FAIL.
 *  (0) CDN-edge fix: isolated datastore for "cdnedge", the edge
 *      pair scope, the map-key restriction (both processes), the
 *      fronted-only limit, no DNS answers in the merged store.
 *  (1) Updater: one repo constant, compare, apk pick, resume
 *      decisions, size check, stale cleanup; manifest wiring.
 *  (2) Method dialog icons (reload on WARP, gear on Psiphon).
 *  (3)+(5) Label FreeNet2026(simple), version 1.26 / code 27.
 */
object TestV126Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    private fun hexEntry(json: String): String =
        json.toByteArray(Charsets.UTF_8).joinToString("") { "%02x".format(it) }

    @JvmStatic
    fun main(args: Array<String>) {
        val connect = read("src/com/renamer/PsiphonConnect.kt")
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val config = read("src/com/renamer/PsiphonConfig.kt")
        val scanner = read("src/com/renamer/PsiphonAutoScanner.kt")
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        val simple = read("src/com/renamer/SimpleConnect.kt")
        val updater = read("src/com/renamer/AppUpdater.kt")
        val manifest = read("AndroidManifest.xml")
        val build = read("build.sh")

        // ---------- (0) CDN edge ----------
        check("(0) cdnedge gets its own isolated datastore (cdn_edge)",
            PsiphonConfigPure.isolatedDataRootSuffix("cdn", "cdnedge") == "cdn_edge")
        // UPDATED for v1.27 (item 5): auto is isolated too (cdn_auto);
        // direct still shares psiphon_data.
        check("(0) auto -> cdn_auto (v1.27); direct stays on the shared datastore",
            PsiphonConfigPure.isolatedDataRootSuffix("cdn", "auto") == "cdn_auto" &&
                PsiphonConfigPure.isolatedDataRootSuffix("direct", "cdnedge") == null)
        val pairs = listOf(
            PsiphonConfigPure.VerifiedSniPair("23.53.41.240", "a600.b.akamai.net"),
            PsiphonConfigPure.VerifiedSniPair("151.101.2.132", "j.sni.global.fastly.net"))
        val scoped = PsiphonConfigPure.edgeScopedPairs(pairs, listOf("151.101.2.132", "1.2.3.4"))
        check("(0) edge pair scope keeps only IPs in the CDN Edge IPs store (the rdbx Akamai DNS answer is dropped)",
            scoped.size == 1 && scoped[0].ip == "151.101.2.132")
        check("(0) edge pair scope with an empty store = nothing (never all pairs) (UPDATED for v1.37: this pins the PURE helper only — the connect path's empty-store rule now lives in EdgeEmptyStorePure.edgePairs, which uses the verified pairs directly when the store is empty)",
            PsiphonConfigPure.edgeScopedPairs(pairs, emptyList()).isEmpty())
        val json = "{\"A\":1,\"DNSResolverPreresolvedIPAddressCIDRs\":{\"089D05B86ACE8D3B\":[\"151.101.2.132/32\"],\"BACEC04E64813F2B\":[\"23.1.1.1/32\"]},\"B\":2}"
        check("(0) preresolvedProviderKeys reads the map keys from the config JSON",
            PsiphonConfigPure.preresolvedProviderKeys(json) == setOf("089D05B86ACE8D3B", "BACEC04E64813F2B"))
        check("(0) preresolvedProviderKeys: no map = empty set",
            PsiphonConfigPure.preresolvedProviderKeys("{\"A\":1}").isEmpty())
        val fastly = hexEntry("{\"frontingProviderID\":\"089D05B86ACE8D3B\",\"capabilities\":[\"FRONTED-MEEK\"]}")
        val akamai = hexEntry("{\"frontingProviderID\":\"BACEC04E64813F2B\",\"capabilities\":[\"FRONTED-MEEK\"]}")
        val r = PsiphonConfigPure.restrictToMappedProviders(listOf(akamai, fastly), setOf("089D05B86ACE8D3B"))
        check("(0) restrictToMappedProviders drops entries whose provider has no edge IP in the map",
            r == listOf(fastly))
        check("(0) restrictToMappedProviders with no keys = nothing dialled",
            PsiphonConfigPure.restrictToMappedProviders(listOf(akamai, fastly), emptySet()).isEmpty())
        check("(0) connect path scopes the edge pairs + restricts candidates + fails visibly (UPDATED for v1.37: the scope call is now EdgeEmptyStorePure.edgePairs — the store gate applies only when the store is non-empty, log mKXh 18:41:50)",
            connect.contains("EdgeEmptyStorePure.edgePairs(verifiedPairsAll, edgeIps)") &&
                // UPDATED for v1.28 (item 8): the restriction is now the
                // stricter EdgeStrictPure.edgeDialEntries (no Akamai/
                // Fastly/Bunny front) — still map-key gated.
                connect.contains("dialCandidates = EdgeStrictPure.edgeDialEntries(cdnCandidates, keys)") &&
                connect.contains("dialEntries = dialCandidates,") &&
                connect.contains("if (runMethod == PsiphonMethodsPure.METHOD_CDN) dialCandidates else entries"))
        check("(0) :psiphon applies the SAME restriction (run + exit switch) from the Intent config",
            service.contains("PsiphonConfigPure.preresolvedProviderKeys(fallbackConfigJson)") &&
                service.contains("PsiphonConfigPure.preresolvedProviderKeys(configJson)"))
        // UPDATED for v1.27 (item 5): EVERY cdn pick (edge included)
        // is fronted-meek only, in both config builders.
        // UPDATED for v1.39 (A #6): the limit now comes from the
        // user's enabled CDN protocols (default all three).
        check("(0) edge pick is fronted-meek only in both config builders",
            Regex("PsiphonConfigPure.cdnLimitProtocols\\(method, PsiphonOptions.cdnProtocols\\(opts\\)\\) \\?: limits.limitProtocols").findAll(config).count() == 2 &&
                PsiphonConfigPure.cdnLimitProtocols("cdn") == PsiphonConfigPure.PROTOCOLS_FRONTED)
        check("(0) the pre-resolve no longer writes DNS answers into the merged CDN Edge IPs store",
            !scanner.contains("edge IPs written to CDN Edge IPs") &&
                scanner.contains("NOT written to CDN Edge IPs"))

        // ---------- (1) updater ----------
        check("(1) one repo constant", UpdateCheckPure.UPDATE_REPO == "kamororo/freenet2026-simple" &&
            UpdateCheckPure.latestReleaseApiUrl() == "https://api.github.com/repos/kamororo/freenet2026-simple/releases/latest")
        check("(1) compare: v1.27 > 1.26, 1.10 > 1.9, equal is not newer, malformed never newer",
            UpdateCheckPure.isNewer("1.26", "v1.27") && UpdateCheckPure.isNewer("1.9", "1.10") &&
                !UpdateCheckPure.isNewer("1.26", "v1.26") && !UpdateCheckPure.isNewer("1.26", "latest") &&
                !UpdateCheckPure.isNewer("1.26", "1.25"))
        val assets = listOf(
            UpdateCheckPure.Asset("notes.txt", "u0", 10),
            UpdateCheckPure.Asset("FreeNet2026-simple-1.27-unsigned-aligned.apk", "u1", 900),
            UpdateCheckPure.Asset("FreeNet2026-simple-1.27.apk", "u2", 800))
        check("(1) apk pick prefers the signed .apk", UpdateCheckPure.pickApk(assets)?.url == "u2")
        check("(1) no .apk asset = no offer",
            UpdateCheckPure.pickApk(listOf(UpdateCheckPure.Asset("a.zip", "u", 1))) == null &&
                !UpdateCheckPure.shouldOffer("1.26", UpdateCheckPure.Release("v1.27", "", "", null)))
        check("(1) resume: 206 appends, 200 restarts, 416 complete only when sizes match",
            UpdateCheckPure.resumeAction(206, 100, 900) == UpdateCheckPure.Resume.APPEND &&
                UpdateCheckPure.resumeAction(200, 100, 900) == UpdateCheckPure.Resume.RESTART &&
                UpdateCheckPure.resumeAction(416, 900, 900) == UpdateCheckPure.Resume.ALREADY_COMPLETE &&
                UpdateCheckPure.resumeAction(416, 500, 900) == UpdateCheckPure.Resume.RESTART &&
                UpdateCheckPure.resumeAction(404, 0, 900) == UpdateCheckPure.Resume.FAIL)
        check("(1) Range header only for a partial", UpdateCheckPure.rangeHeader(0) == null &&
            UpdateCheckPure.rangeHeader(1234) == "bytes=1234-")
        check("(1) size verified against the asset size",
            UpdateCheckPure.sizeVerified(900, 900) && !UpdateCheckPure.sizeVerified(899, 900))
        val names = listOf("FreeNet2026-simple-1.25.apk", "FreeNet2026-simple-1.27.apk",
            "FreeNet2026-simple-1.27.apk.part", "junk.bin")
        check("(1) stale cleanup keeps only the target version's apk/partial",
            UpdateCheckPure.staleFiles(names, "1.27") == listOf("FreeNet2026-simple-1.25.apk", "junk.bin"))
        check("(1) file-name version round trip",
            UpdateCheckPure.versionOfFileName(UpdateCheckPure.apkFileName("1.27") + ".part") == "1.27")
        check("(1) percent", UpdateCheckPure.percent(450, 900) == 50 && UpdateCheckPure.percent(1, 0) == 0)
        check("(1) manifest: REQUEST_INSTALL_PACKAGES + own non-exported provider",
            manifest.contains("android.permission.REQUEST_INSTALL_PACKAGES") &&
                manifest.contains("android:authorities=\"com.renamer.simplevpn.apkprovider\"") &&
                manifest.contains("android:grantUriPermissions=\"true\""))
        check("(1) download is resumable + I/O off the main thread",
            updater.contains("UpdateCheckPure.rangeHeader(have)") && updater.contains("RandomAccessFile(part, \"rw\")") &&
                updater.contains("Executors.newSingleThreadExecutor"))
        check("(1) install handles the Android 8+ unknown-apps grant",
            updater.contains("ACTION_MANAGE_UNKNOWN_APP_SOURCES") && updater.contains("canRequestPackageInstalls"))
        check("(1) home: launch dialog texts + three buttons + settings rows",
            home.contains("نسخه \${release.version} منتشر شد") &&
                home.contains("می‌توانید با کلیک روی گزینه دانلود، نسخه جدید را دریافت کنید") &&
                home.contains("L(\"دانلود\", \"Download\")") && home.contains("دانلود از گیت‌هاب") &&
                home.contains("L(\"لغو\", \"Cancel\")") && home.contains("بررسی بروزرسانی جدید") &&
                home.contains("آخرین نسخه را دارید") && home.contains("نصب نسخه جدید"))

        // ---------- (2) method dialog icons ----------
        check("(2) WARP row reload icon + Psiphon row gear (same Psiphon settings page) — UPDATED for v1.44 (UI 5d): the WARP row carries the reload + a \"?\" in one thin-bordered box (warpRescanAccessory); the reload still spins via startWarpRescan; UPDATED for v1.46: the reload is built by the shared accessoryBoxIcon, so the spin call reads startWarpRescan(it), same ImageView",
            home.contains("warpRescanAccessory(ctx)") && home.contains("accessoryBoxIcon(ctx, R.drawable.ic_reload,") &&
                home.contains("startWarpRescan(it)") && home.contains("roundedOutline(SimpleTheme.accentSoft(ctx), SimpleTheme.accent(ctx)") &&
                home.contains("showPsiphonSettings(compact = true)") &&
                File(src(), "res/drawable/ic_reload.xml").isFile)
        check("(2) rescan reuses the shared sweep and leads the next connect",
            simple.contains("SharedScanner.tcpSweep(candidates") && simple.contains("rescanPreferredGateway(ctx, nk)"))

        // ---------- (3)+(5) label + version ----------
        check("(3) label FreeNet2026(simple) in manifest + build.sh heredoc",
            manifest.contains("android:label=\"FreeNet2026(simple)\"") &&
                build.contains("<string name=\"app_name\">FreeNet2026(simple)</string>") &&
                !manifest.contains("freenet2026(2)"))
        check("(3) package name unchanged", manifest.contains("package=\"com.renamer.simplevpn\""))
        check("(5) versionCode 41 / versionName 1.40 (UPDATED for v1.40)",
            manifest.contains("android:versionCode=\"49\"") && manifest.contains("android:versionName=\"1.48\""))

        println("== TestV126Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
