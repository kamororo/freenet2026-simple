package com.renamer

import java.io.File

/** فری‌نت ساده — v1.24 MODEL pins (TestV124Model).
 *
 * Pure JVM, no Android: the new v1.24 pures compile for real
 * and run; everything Android-bound (PsiphonConnect, the
 * :psiphon service, the scanner, the config builder, the
 * settings wiring) is pinned by exact anchors in the live
 * tree, the FreeNet-suite way. No network use. Expect 0 FAIL.
 *
 * What it pins (the v1.23 device test, 2026-12-06 17:22:27–
 * 17:25:27 Tehran, log https://pb.echo-333.workers.dev/NQ67
 * — all 5 direct CDN connects succeeded; Bunny connected
 * on device for the first time; but the user ordered the
 * fix: «چک کن لاگو کامل درستشون بکن»):
 *  (1) BUG 1 — the provider pick was NOT enforced: our side
 *      filtered correctly every time (Bunny pick: "1 server
 *      entries loaded (CDN provider Bunny filter: 475 -> 1)"),
 *      but the library's iterator ALWAYS added ~10 replay
 *      candidates from its own datastore + 1–2 discovery
 *      entries, NONE provider-filtered (attempt 2, Bunny
 *      pick: iterator "entries 12", replay 10, winner Akamai;
 *      attempt 5: iterator "entries 14", winner Akamai even
 *      with Bunny moved-to-front as candidate 0; the pool
 *      grew 11→12→13→14 across the session). The fix is the
 *      ISOLATED datastore: a specific-provider CDN dial gets
 *      its own DataRootDirectory (filesDir /
 *      psiphon_data_cdn_<provider>), wiped fresh before every
 *      dial by the main process only, with the RSL + DSL
 *      fetchers disabled in its config — so the iterator can
 *      only ever hand it that provider's entries. Pinned:
 *      the suffix function for all combos, the two disable
 *      flags in the config JSON iff isolated (the shared
 *      config has neither), and the main-vs-service wiring
 *      (same derivation, prepare before startService, the
 *      service never wipes, the service logs its data root).
 *  (2) BUG 2 — the quick test never filled the scanner
 *      fields fast: the background auto-scan (223 candidates)
 *      ran 17:23:27–17:24:21 (~54 s, only 47/223 verified);
 *      while ANY scan ran, every connect's pair-verify was
 *      skipped ("a scan is already running", L193/L459/L733/
 *      L980) and a settings tap during a scan did NOTHING
 *      (no toast, no status change). The fix is the QUICK
 *      TEST: stored IPs only (≤ 40, 10 s budget), its OWN
 *      executor + guard (never touches `scanning`), streaming
 *      each verified IP into the stores as it arrives, and
 *      the pair-verify ALWAYS runs now (merged under
 *      storeLock). Pinned: quickTestCandidates (stored-only,
 *      cap, provider-known, SNI defaults, dedup),
 *      verifyCandidates onVerified (fires once per verified
 *      item), the lossless pair merge, the no-scanning-guard
 *      anchors, and the visible status strings in the
 *      settings wiring.
 */
object TestV124Model {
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
        val connect = read("src/com/renamer/PsiphonConnect.kt")
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val config = read("src/com/renamer/PsiphonConfig.kt")
        val scanner = read("src/com/renamer/PsiphonAutoScanner.kt")
        val scannerPure = read("src/com/renamer/PsiphonAutoScannerPure.kt")
        val home = read("src/com/renamer/SimpleHomeActivity.kt")

        // ---------- (1). Bug 1 — the isolated datastore suffix ----------
        check("(1) isolatedDataRootSuffix: cdn+akamai/fastly/bunny -> cdn_akamai/cdn_fastly/cdn_bunny",
            PsiphonConfigPure.isolatedDataRootSuffix("cdn", "akamai") == "cdn_akamai" &&
                PsiphonConfigPure.isolatedDataRootSuffix("cdn", "fastly") == "cdn_fastly" &&
                PsiphonConfigPure.isolatedDataRootSuffix("cdn", "bunny") == "cdn_bunny")
        // v1.26 (CDN-edge bug, rdbx): edge is now ISOLATED (cdn_edge).
        // UPDATED for v1.27 (item 5, log PD3y): auto is ISOLATED too
        // (cdn_auto) — the shared-datastore auto dial never connected.
        check("(1) isolatedDataRootSuffix: cdn+auto/blank -> cdn_auto, cdn+edge -> cdn_edge (v1.27)",
            PsiphonConfigPure.isolatedDataRootSuffix("cdn", "auto") == "cdn_auto" &&
                PsiphonConfigPure.isolatedDataRootSuffix("cdn", "cdnedge") == "cdn_edge" &&
                PsiphonConfigPure.isolatedDataRootSuffix("cdn", "") == "cdn_auto")
        check("(1) isolatedDataRootSuffix: direct/conduit/auto-method + any provider -> null",
            PsiphonConfigPure.isolatedDataRootSuffix("direct", "akamai") == null &&
                PsiphonConfigPure.isolatedDataRootSuffix("direct", "bunny") == null &&
                PsiphonConfigPure.isolatedDataRootSuffix("conduit", "fastly") == null &&
                PsiphonConfigPure.isolatedDataRootSuffix("auto", "akamai") == null)

        // ---------- (2). Bug 1 — the two disable flags in the config JSON ----------
        val sharedJson = PsiphonConfigPure.buildConfigJson(dataRootDirectory = "/tmp/x")
        check("(2) shared config JSON has NEITHER disable flag (byte-identical to v1.23) and carries the data root",
            !sharedJson.contains("DisableRemoteServerListFetcher") &&
                !sharedJson.contains("DisableDSLFetcher") &&
                sharedJson.contains("\"DataRootDirectory\":\"/tmp/x\""))
        val isolatedJson = PsiphonConfigPure.buildConfigJson(
            dataRootDirectory = "/tmp/x",
            disableRemoteServerListFetcher = true, disableDslFetcher = true)
        check("(2) isolated config JSON carries BOTH disable flags (the RSL + DSL fetchers stay off)",
            isolatedJson.contains("\"DisableRemoteServerListFetcher\":true") &&
                isolatedJson.contains("\"DisableDSLFetcher\":true"))
        val rslOnlyJson = PsiphonConfigPure.buildConfigJson(
            dataRootDirectory = "/tmp/x",
            disableRemoteServerListFetcher = true, disableDslFetcher = false)
        check("(2) each flag is emitted independently (RSL only -> no DisableDSLFetcher)",
            rslOnlyJson.contains("\"DisableRemoteServerListFetcher\":true") &&
                !rslOnlyJson.contains("DisableDSLFetcher"))

        // ---------- (3). Bug 1 — main-vs-service wiring ----------
        check("(3) both Android builders derive the per-dial root (method + provider, internally)",
            config.split("dataRootDirectory(ctx, method, cdnProvider)").size - 1 == 2)
        check("(3) both Android builders set the fetch switches from the isolation decision",
            config.split("disableRemoteServerListFetcher = isolated").size - 1 == 2 &&
                config.split("disableDslFetcher = isolated").size - 1 == 2)
        check("(3) prepareIsolatedDataRoot exists (main process only): wipes an isolated dir fresh, never the shared one",
            config.contains("fun prepareIsolatedDataRoot(ctx: Context, method: String, provider: String): String") &&
                config.contains("psiphon_data_\$suffix") &&
                config.contains("dir.deleteRecursively()") &&
                config.contains("\"isolated psiphon_data_\$suffix (fresh)\"") &&
                config.contains("\"shared psiphon_data\""))
        check("(3) the main process prepares the datastore right before startService (and logs it loudly)",
            connect.contains("prepareIsolatedDataRoot(ctx, runMethod, provider)") &&
                connect.contains("Psiphon datastore: \$datastoreNote") &&
                connect.indexOf("prepareIsolatedDataRoot(ctx, runMethod, provider)") <
                    connect.indexOf("val ok = startService("))
        check("(3) the service NEVER wipes (no prepareIsolatedDataRoot call) but LOGS its data root at run start + on switch",
            !service.contains("prepareIsolatedDataRoot") &&
                service.contains("Psiphon datastore: \$dataRoot") &&
                service.contains("Psiphon datastore (switch): \$dataRoot") &&
                service.contains("PsiphonConfig.dataRootDirectory(this, method, provider)"))

        // ---------- (4). Bug 2 — quickTestCandidates ----------
        check("(4) QUICK_TEST constants: 10 s budget, 40-candidate cap",
            PsiphonAutoScannerPure.QUICK_TEST_BUDGET_MS == 10_000L &&
                PsiphonAutoScannerPure.QUICK_TEST_CANDIDATE_CAP == 40)
        val storedOnly = PsiphonAutoScannerPure.quickTestCandidates(
            cleanIps = listOf("1.2.3.4"), mergedEdgeIps = listOf("5.6.7.8"),
            perProviderEdgeIps = emptyMap(), snis = emptyMap())
        check("(4) quickTestCandidates is STORED-ONLY: two stored IPs in -> exactly those two out (no CdnPools range samples)",
            storedOnly.size == 2 &&
                storedOnly.map { it.ip }.toSet() == setOf("1.2.3.4", "5.6.7.8"))
        val many = (1..50).map { "10.0.0.$it" }
        check("(4) quickTestCandidates enforces the cap (50 stored IPs -> 40)",
            PsiphonAutoScannerPure.quickTestCandidates(
                cleanIps = emptyList(), mergedEdgeIps = many,
                perProviderEdgeIps = emptyMap(), snis = emptyMap()).size == 40)
        check("(4) providerOfIp(1.2.3.4) is akamai by range — so a fastly candidate for it proves the provider is KNOWN, not re-detected",
            PsiphonAutoScannerPure.providerOfIp("1.2.3.4") == "akamai")
        val knownProvider = PsiphonAutoScannerPure.quickTestCandidates(
            cleanIps = emptyList(), mergedEdgeIps = emptyList(),
            perProviderEdgeIps = mapOf("fastly" to listOf("1.2.3.4")),
            snis = mapOf("fastly" to "j.sni.global.fastly.net"))
        check("(4) quickTestCandidates: an IP from the fastly per-provider list IS a fastly candidate (provider known from the list)",
            knownProvider.size == 1 && knownProvider[0].provider == "fastly" &&
                knownProvider[0].sni == "j.sni.global.fastly.net")
        val defaults = PsiphonAutoScannerPure.quickTestCandidates(
            cleanIps = listOf("1.2.3.4", "104.16.0.5"),
            mergedEdgeIps = emptyList(),
            perProviderEdgeIps = mapOf(
                "akamai" to listOf("2.3.4.5"),
                "fastly" to listOf("3.4.5.6"),
                "bunny" to listOf("4.5.6.7")),
            snis = emptyMap())
        val byIp = defaults.associateBy { it.ip }
        val akamaiSni = byIp["2.3.4.5"]?.sni ?: ""
        check("(4) quickTestCandidates SNI defaults: akamai = generated a*.akamai.net, fastly = j, bunny = first BUNNY_SNI_HOSTS, cloudflare = meek host",
            akamaiSni.matches(Regex("a[0-9]+\\.(dsc)?(b|d|g|g2|na|r|w7)\\.akamai\\.net")) &&
                byIp["3.4.5.6"]?.sni == "j.sni.global.fastly.net" &&
                byIp["4.5.6.7"]?.sni == PsiphonAutoScannerPure.BUNNY_SNI_HOSTS[0] &&
                byIp["104.16.0.5"]?.sni == PsiphonAutoScannerPure.MEEK_SNI_HOST &&
                byIp["104.16.0.5"]?.provider == "cloudflare")
        check("(4) quickTestCandidates: a configured SNI wins over the default",
            PsiphonAutoScannerPure.quickTestCandidates(
                cleanIps = emptyList(), mergedEdgeIps = emptyList(),
                perProviderEdgeIps = mapOf("fastly" to listOf("3.4.5.6")),
                snis = mapOf("fastly" to "k.sni.global.fastly.net"))
                .single().sni == "k.sni.global.fastly.net")
        check("(4) quickTestCandidates dedups by (ip, sni): the same IP in clean + merged + per-provider -> one candidate",
            PsiphonAutoScannerPure.quickTestCandidates(
                cleanIps = listOf("1.2.3.4"), mergedEdgeIps = listOf("1.2.3.4"),
                perProviderEdgeIps = mapOf("akamai" to listOf("1.2.3.4")),
                snis = mapOf("akamai" to "a123.b.akamai.net")).size == 1)

        // ---------- (5). Bug 2 — verifyCandidates onVerified ----------
        val five = (1..5).map {
            PsiphonAutoScannerPure.ScanCandidate("10.0.1.$it", "akamai", "a123.b.akamai.net", "akamai")
        }
        val streamed = ArrayList<PsiphonAutoScannerPure.VerifiedIp>()
        val verifiedFive = PsiphonAutoScannerPure.verifyCandidates(
            five, { 5L }, onVerified = { streamed += it })
        check("(5) verifyCandidates onVerified fires ONCE per verified item (5 candidates -> 5 callbacks, same set)",
            verifiedFive.size == 5 && streamed.size == 5 &&
                streamed.map { it.ip }.toSet() == five.map { it.ip }.toSet())
        check("(5) verifyCandidates without onVerified still returns the verified set (existing callers unaffected)",
            PsiphonAutoScannerPure.verifyCandidates(five, { 5L }).size == 5)

        // ---------- (6). Bug 2 — the pair merge is lossless ----------
        val storedPairs = listOf(
            PsiphonConfigPure.VerifiedSniPair("1.2.3.4", "j.sni.global.fastly.net"),
            PsiphonConfigPure.VerifiedSniPair("5.6.7.8", "j.sni.global.fastly.net"))
        val freshPairs = listOf(
            PsiphonConfigPure.VerifiedSniPair("9.9.9.9", "k.sni.global.fastly.net"),
            PsiphonConfigPure.VerifiedSniPair("8.8.8.8", "a123.b.akamai.net"))
        val mergedPairs = PsiphonConfigPure.mergeVerifiedSniPairs(storedPairs, freshPairs)
        check("(6) pair merge is lossless: two disjoint pair sets merge to all four (fresh first)",
            mergedPairs.size == 4 && mergedPairs.containsAll(storedPairs + freshPairs) &&
                mergedPairs[0] == freshPairs[0])

        // ---------- (7). Bug 2 — the scanner wiring anchors ----------
        val quickRegion = scanner.substring(
            scanner.indexOf("    fun quickTest("),
            scanner.indexOf("    /** One provider's scan, on the calling thread."))
        check("(7) quickTest has its OWN executor + guard and NEVER touches `scanning` (no scanning.get(), no isScanning(), no preResolveFrontingHosts)",
            quickRegion.contains("quickTesting.compareAndSet(false, true)") &&
                quickRegion.contains("quickTestExecutor.submit") &&
                !quickRegion.contains("scanning.get()") &&
                !quickRegion.contains("isScanning()") &&
                !quickRegion.contains("preResolveFrontingHosts"))
        check("(7) quickTest streams into the stores under storeLock (edge list + pair store) and reports progress by count",
            quickRegion.contains("synchronized(storeLock)") &&
                quickRegion.contains("setCdnEdgeIpsForProvider(appCtx, v.provider") &&
                quickRegion.contains("mergeVerifiedSniPairs(") &&
                quickRegion.contains("آی‌پی تأیید شد…"))
        check("(7) ScanReport gains quick (the status text branches on it) and the storeLock exists with 4+ merges under it",
            scanner.contains("val quick: Boolean = false") &&
                scanner.contains("private val storeLock = Any()") &&
                scanner.split("synchronized(storeLock)").size - 1 >= 4)
        val pairRegion = scanner.substring(
            scanner.indexOf("    fun verifyDialPairs("),
            // UPDATED for v1.36: the resolveOneHost KDoc now leads with DoH, not direct DNS.
            scanner.indexOf("    /** One hostname: DoH first"))
        check("(7) verifyDialPairs has NO scanning early-return any more: it always verifies and runs alongside a scan",
            !pairRegion.contains("pair verify: skipped") &&
                pairRegion.contains("runs alongside the scan") &&
                pairRegion.contains("synchronized(storeLock)"))
        check("(7) runScan / the manual scan show a VISIBLE status when a scan is already running (never silent) and chain quick -> full (UPDATED for v1.39: runProviderScan deleted — the provider-scoped quickTest is gone; the manual scan is runManualPsiphonScan)",
            home.contains("تست سریع در حال اجراست…") &&
                home.contains("اسکن در حال اجراست…") &&
                home.contains("تست سریع شد:") &&
                home.contains("PsiphonAutoScanner.quickTest(ctx, null,") &&
                home.contains("private fun runManualPsiphonScan(") &&
                !home.contains("PsiphonAutoScanner.quickTest(ctx, provider,"))

        println("== TestV124Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
