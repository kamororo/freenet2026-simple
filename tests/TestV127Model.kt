package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.27 pins (TestV127Model).
 *
 * Pure JVM: CdnFastPathPure, the v1.27 PsiphonConfigPure helpers,
 * the UpdateCheckPure integrity checks and the PsiphonAutoScannerPure
 * early stop compile and run for real; the Android wiring
 * (AppUpdater, PsiphonConnect ladder, service status, home dialog,
 * SimpleConnect chain) is pinned by exact anchors in the live tree.
 * Expect 0 FAIL.
 *  (0) updater integrity: SHA-256 (body line / .sha256 asset) or a
 *      full ZIP CRC check; corrupt -> delete + re-download, never
 *      offered for install.
 *  (1) method dialog rows laid out physically (text right, icon left).
 *  (2)+(3) «وارپ» + exit = the WARP → Psiphon chain (direct forced);
 *      tight per-candidate dial timeouts for direct + cdn.
 *  (4) CDN fast path: latency ranking, last-good first, top N per SNI,
 *      early-stop verify.
 *  (5) every cdn pick isolated + fronted-meek only (auto included).
 *  (6) the auto provider ladder: Akamai → Fastly → Bunny → edge → rest.
 *  (7) version 1.27 / code 28.
 */
object TestV127Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    private fun pair(ip: String, sni: String) = PsiphonConfigPure.VerifiedSniPair(ip, sni)

    /** A small APK-shaped zip (AndroidManifest.xml + classes.dex + a
     *  stored and a deflated entry) for the integrity checks. */
    private fun makeZip(f: File) {
        java.util.zip.ZipOutputStream(java.io.FileOutputStream(f)).use { z ->
            fun put(name: String, data: ByteArray, stored: Boolean) {
                val e = java.util.zip.ZipEntry(name)
                if (stored) {
                    e.method = java.util.zip.ZipEntry.STORED
                    e.size = data.size.toLong(); e.compressedSize = data.size.toLong()
                    val c = java.util.zip.CRC32(); c.update(data); e.crc = c.value
                }
                z.putNextEntry(e); z.write(data); z.closeEntry()
            }
            val rnd = java.util.Random(127)
            val big = ByteArray(200_000).also { rnd.nextBytes(it) }
            put("AndroidManifest.xml", "<manifest package=\"com.renamer.simplevpn\"/>".repeat(50).toByteArray(), false)
            put("classes.dex", big, false)
            put("lib/arm64-v8a/libx.so", big.copyOf(120_000), true)
            put("assets/a.txt", "hello ".repeat(5000).toByteArray(), false)
        }
    }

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

        // ---------- (0) updater integrity ----------
        val hex = "a".repeat(64)
        val hex2 = "0123456789abcdef".repeat(4)
        check("(0) body line 'SHA-256: <hex>' is read",
            UpdateCheckPure.sha256FromReleaseBody("Notes\nSHA-256: $hex\n", null) == hex)
        check("(0) body variants: 'sha256 (apk) = HEX' upper-case, backticks",
            UpdateCheckPure.sha256FromReleaseBody("SHA256 (FreeNet2026-simple-1.27.apk) = ${hex2.uppercase()}", null) == hex2 &&
                UpdateCheckPure.sha256FromReleaseBody("- SHA-256 `$hex`", null) == hex)
        check("(0) body with two hashes: the line naming the apk wins",
            UpdateCheckPure.sha256FromReleaseBody(
                "SHA-256: $hex (debug)\nSHA-256 FreeNet2026-simple-1.27.apk: $hex2", "FreeNet2026-simple-1.27.apk") == hex2)
        check("(0) no hash line / a 63- or 65-hex token -> null",
            UpdateCheckPure.sha256FromReleaseBody("just notes", null) == null &&
                UpdateCheckPure.sha256FromReleaseBody("SHA-256: ${"a".repeat(63)}", null) == null &&
                UpdateCheckPure.sha256FromReleaseBody("SHA-256: ${"a".repeat(65)}", null) == null &&
                UpdateCheckPure.sha256FromReleaseBody(null, null) == null)
        val assets = listOf(
            UpdateCheckPure.Asset("FreeNet2026-simple-1.27.apk", "u1", 100),
            UpdateCheckPure.Asset("FreeNet2026-simple-1.27.apk.sha256", "u2", 90),
            UpdateCheckPure.Asset("other.sha256", "u3", 90))
        check("(0) the '<apk>.sha256' asset is picked; ambiguous without a name -> null",
            UpdateCheckPure.pickSha256Asset(assets, "FreeNet2026-simple-1.27.apk")?.url == "u2" &&
                UpdateCheckPure.pickSha256Asset(assets, null) == null &&
                UpdateCheckPure.pickSha256Asset(assets.take(2), null)?.url == "u2" &&
                UpdateCheckPure.pickSha256Asset(assets.take(1), "x") == null)
        check("(0) checksum file '<hex>  <name>' parsed",
            UpdateCheckPure.sha256FromChecksumFile("$hex2  FreeNet2026-simple-1.27.apk\n") == hex2 &&
                UpdateCheckPure.sha256FromChecksumFile("garbage") == null)
        val tmp = File.createTempFile("v127", ".bin").apply { deleteOnExit() }
        tmp.writeText("abc")
        check("(0) sha256OfFile matches the NIST 'abc' vector",
            UpdateCheckPure.sha256OfFile(tmp) == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")
        val apk = File.createTempFile("v127", ".apk").apply { deleteOnExit() }
        makeZip(apk)
        val apkSha = UpdateCheckPure.sha256OfFile(apk)
        check("(0) an intact APK-shaped zip passes the full CRC check", UpdateCheckPure.zipIntact(apk))
        val zeroed = File.createTempFile("v127z", ".apk").apply { deleteOnExit() }
        zeroed.writeBytes(ByteArray(apk.length().toInt()))
        check("(0) the user's case — same size, ZERO-FILLED — fails (and the size check alone would pass)",
            !UpdateCheckPure.zipIntact(zeroed) &&
                UpdateCheckPure.sizeVerified(zeroed.length(), apk.length()) &&
                UpdateCheckPure.verifyIntegrity(zeroed, null) == UpdateCheckPure.Integrity.BAD_ZIP)
        val holed = File.createTempFile("v127h", ".apk").apply { deleteOnExit() }
        val bytes = apk.readBytes()
        for (i in 60_000 until 140_000) bytes[i] = 0
        holed.writeBytes(bytes)
        check("(0) a zeroed BODY with the central directory intact (what the manifest parser would still accept) fails the CRC check",
            !UpdateCheckPure.zipIntact(holed))
        check("(0) verifyIntegrity: right hash -> OK_SHA256; wrong hash -> BAD_SHA256; none -> OK_ZIP_CRC; missing file -> MISSING",
            UpdateCheckPure.verifyIntegrity(apk, apkSha.uppercase()) == UpdateCheckPure.Integrity.OK_SHA256 &&
                UpdateCheckPure.verifyIntegrity(apk, hex) == UpdateCheckPure.Integrity.BAD_SHA256 &&
                UpdateCheckPure.verifyIntegrity(apk, null) == UpdateCheckPure.Integrity.OK_ZIP_CRC &&
                UpdateCheckPure.verifyIntegrity(File(apk.path + ".nope"), null) == UpdateCheckPure.Integrity.MISSING &&
                UpdateCheckPure.integrityOk(UpdateCheckPure.Integrity.OK_ZIP_CRC) &&
                !UpdateCheckPure.integrityOk(UpdateCheckPure.Integrity.BAD_SHA256))
        check("(0) a zip without classes.dex is not an APK",
            run {
                val f = File.createTempFile("v127n", ".zip").apply { deleteOnExit() }
                java.util.zip.ZipOutputStream(java.io.FileOutputStream(f)).use { z ->
                    z.putNextEntry(java.util.zip.ZipEntry("AndroidManifest.xml")); z.write(1); z.closeEntry()
                }
                !UpdateCheckPure.zipIntact(f)
            })
        check("(0) Release carries the expected sha256 (default null keeps old callers)",
            UpdateCheckPure.Release("v1.27", "n", "h", null).sha256 == null &&
                UpdateCheckPure.Release("v1.27", "n", "h", null, hex).sha256 == hex)
        check("(0) AppUpdater reads the body line, then the .sha256 asset",
            updater.contains("UpdateCheckPure.sha256FromReleaseBody(json.optString(\"body\", \"\"), apk?.name)") &&
                updater.contains("UpdateCheckPure.pickSha256Asset(assets, apk?.name)") &&
                updater.contains("UpdateCheckPure.sha256FromChecksumFile(fetchSmallText(a.url))"))
        check("(0) AppUpdater verifies the .part BEFORE the rename; corrupt -> deleted, re-downloaded from scratch, bounded",
            updater.contains("if (!integrityOk(ctx, part, version, sha)) {") &&
                updater.indexOf("if (!integrityOk(ctx, part, version, sha)) {") < updater.indexOf("if (!part.renameTo(finalFile))") &&
                updater.contains("part.delete()\n                    corruptRedownloads++") &&
                updater.contains("UpdateCheckPure.MAX_CORRUPT_REDOWNLOADS") && UpdateCheckPure.MAX_CORRUPT_REDOWNLOADS in 1..5)
        check("(0) an existing file and the install both re-verify (a corrupt file is never offered / installed)",
            updater.contains("integrityOk(ctx, f, release.version, release.sha256) && apkParses(ctx, f)") &&
                updater.contains("integrityOk(ctx, finalFile, version, sha) && apkParses(ctx, finalFile)") &&
                updater.contains("if (!integrityOk(app, f, version, expectedShaFor(version))) {"))

        // ---------- (1) method dialog rows ----------
        check("(1) rows are laid out PHYSICALLY (the app has no supportsRtl): forced LTR row, Persian text right-aligned",
            home.contains("row.layoutDirection = View.LAYOUT_DIRECTION_LTR") &&
                home.contains("gravity = (if (rtl) Gravity.RIGHT else Gravity.LEFT) or Gravity.CENTER_VERTICAL") &&
                !manifest.contains("supportsRtl=\"true\""))
        check("(1) Persian: [icon] … [text][✓] — icon at the far LEFT; English mirrors it",
            home.contains("if (rtl) {\n                icon?.let { row.addView(it) }\n                row.addView(label)\n                check?.let { row.addView(it) }") &&
                home.contains("} else {\n                check?.let { row.addView(it) }\n                row.addView(label)\n                icon?.let { row.addView(it) }"))
        check("(1) the icon keeps physical padding from the card edge and the label",
            home.contains("leftMargin = SimpleTheme.dp(ctx, if (rtl) 10 else 8)") &&
                home.contains("rightMargin = SimpleTheme.dp(ctx, if (rtl) 8 else 10)") &&
                !home.contains("if (AppLanguage.isLtr(ctx)) row.addView(icon, 0) else row.addView(icon)"))

        // ---------- (2)+(3) chain + dial speed ----------
        check("(2) «وارپ» + exit forces the direct method (the WARP leg + Psiphon over it); the سایفون pick keeps its stored method",
            simple.contains("fun chainMethodOverride(homeMethod: String): String? =\n        if (homeMethod == METHOD_WARP) PsiphonMethodsPure.METHOD_DIRECT else null") &&
                simple.contains("val psiphonMethod = chainMethodOverride(homeMethod(ctx))") &&
                simple.contains("connectSingle(ctx, Engine.PSIPHON, onStatus, psiphonMethod)") &&
                simple.contains("PsiphonConnect.connect(ctx, log, budgetMs, methodOverride = methodOverride)"))
        check("(2) the exit switch re-dials the LIVE session's method (a chain stays a chain)",
            connect.contains("val runMethod = activeRunMethod ?: try {") &&
                connect.contains("activeRunMethod = runMethod"))
        val fast = PsiphonConfigPure.dialSpeedForMethod("direct")
        check("(3) direct + cdn: TunnelConnectTimeout 15 s, NetworkLatencyMultiplier 1.0 (default random 1–3 ×), pause 1 s, affinity grace 300 ms; conduit untouched",
            fast.tunnelConnectTimeoutSeconds == 15 && fast.networkLatencyMultiplier == 1.0 &&
                fast.establishPausePeriodSeconds == 1 && fast.affinityGracePeriodMs == 300 &&
                PsiphonConfigPure.dialSpeedForMethod("cdn") == fast &&
                PsiphonConfigPure.dialSpeedForMethod("conduit").tunnelConnectTimeoutSeconds == null)
        val fastJson = PsiphonConfigPure.buildConfigJson("/tmp", dialSpeed = fast)
        check("(3) the config emits the four real 2.0.39 fields only when set",
            fastJson.contains("\"TunnelConnectTimeoutSeconds\":15") &&
                fastJson.contains("\"NetworkLatencyMultiplier\":1.0") &&
                fastJson.contains("\"EstablishTunnelPausePeriodSeconds\":1") &&
                fastJson.contains("\"EstablishTunnelServerAffinityGracePeriodMilliseconds\":300") &&
                !PsiphonConfigPure.buildConfigJson("/tmp").contains("TunnelConnectTimeoutSeconds"))
        check("(3) both config builders pass the method's dial speed",
            Regex("dialSpeed = PsiphonConfigPure.dialSpeedForMethod\\(method\\)").findAll(config).count() == 2)

        // ---------- (4) fast path ----------
        val now = 10_000_000_000L
        val pairs = listOf(
            pair("1.1.1.1", "a1.akamai.net"), pair("2.2.2.2", "a1.akamai.net"),
            pair("3.3.3.3", "a1.akamai.net"), pair("4.4.4.4", "a1.akamai.net"),
            pair("5.5.5.5", "j.sni.global.fastly.net"))
        val lat = CdnFastPathPure.latencyIndex(listOf(
            CdnFastPathPure.PairLatency("3.3.3.3", "a1.akamai.net", 40, now - 1000),
            CdnFastPathPure.PairLatency("2.2.2.2", "a1.akamai.net", 90, now - 1000),
            CdnFastPathPure.PairLatency("1.1.1.1", "a1.akamai.net", 10, now - CdnFastPathPure.LATENCY_MAX_AGE_MS - 1),
        ), now)
        val ranked = CdnFastPathPure.rankPairs(pairs, lat, null, now)
        check("(4) rank: measured fastest first, unmeasured/stale after in stored order",
            ranked.map { it.ip } == listOf("3.3.3.3", "2.2.2.2", "1.1.1.1", "4.4.4.4", "5.5.5.5"))
        val lg = CdnFastPathPure.LastGood("4.4.4.4", "A1.akamai.net", "BACEC04E64813F2B", now - 60_000)
        check("(4) the last-good pair leads (SNI case-insensitive); a stale one does not",
            CdnFastPathPure.rankPairs(pairs, lat, lg, now).first().ip == "4.4.4.4" &&
                CdnFastPathPure.rankPairs(pairs, lat, lg.copy(atMs = now - CdnFastPathPure.LAST_GOOD_MAX_AGE_MS - 1), now).first().ip == "3.3.3.3")
        val sel = CdnFastPathPure.selectDialPairs(pairs, lat, lg, now, perSni = 2)
        check("(4) top N per SNI (last-good survives the cut), every SNI keeps at least one pair",
            sel.map { it.ip } == listOf("4.4.4.4", "3.3.3.3", "5.5.5.5"))
        check("(4) the default cap is 6 per SNI and 200 stored pairs shrink to the cap",
            CdnFastPathPure.DIAL_PAIRS_PER_SNI == 6 &&
                CdnFastPathPure.selectDialPairs((1..200).map { pair("10.0.0.$it", "s.example") }, emptyMap(), null, now).size == 6)
        val enc = CdnFastPathPure.encodeLatencies(listOf(CdnFastPathPure.PairLatency("1.2.3.4", "x.net", 55, 7)))
        check("(4) latency store round-trips; malformed lines dropped",
            CdnFastPathPure.parseLatencies("$enc\nbad|line\n1|2|x|4") == listOf(CdnFastPathPure.PairLatency("1.2.3.4", "x.net", 55, 7)))
        val merged = CdnFastPathPure.mergeLatencies(
            listOf(CdnFastPathPure.PairLatency("1.2.3.4", "x.net", 500, 1)),
            listOf(CdnFastPathPure.PairLatency("1.2.3.4", "x.net", 30, 2)))
        check("(4) a fresh sample replaces the stored one", merged.size == 1 && merged[0].ms == 30L)
        check("(4) last-good encode/parse round-trip; junk -> null",
            CdnFastPathPure.parseLastGood(CdnFastPathPure.encodeLastGood(lg)) == lg &&
                CdnFastPathPure.parseLastGood("x") == null && CdnFastPathPure.parseLastGood(null) == null)
        check("(4) only a real preresolved IPv4 is recorded as a winner",
            CdnFastPathPure.isRecordableWinner("23.53.40.65", "a1.akamai.net") &&
                CdnFastPathPure.isRecordableWinner("185\\.93\\.1\\.251", "x") &&
                !CdnFastPathPure.isRecordableWinner("", "a") && !CdnFastPathPure.isRecordableWinner("1.2.3.4", "") &&
                !CdnFastPathPure.isRecordableWinner("a1.akamai.net:443", "x") &&
                !CdnFastPathPure.isRecordableWinner("300.1.1.1", "x"))
        check("(4) early stop: every wanted SNI has N verified",
            CdnFastPathPure.enoughPerSni(listOf("a", "A", "b"), setOf("a", "b"), 1) &&
                !CdnFastPathPure.enoughPerSni(listOf("a", "a"), setOf("a", "b"), 1) &&
                !CdnFastPathPure.enoughPerSni(emptyList(), emptySet(), 1))
        check("(4) known-fast candidates are verified first",
            CdnFastPathPure.orderByKnownLatency(listOf("x", "y", "z"), { it }, mapOf("z" to 5L, "y" to 9L)) == listOf("z", "y", "x"))
        val cands = (1..40).map { PsiphonAutoScannerPure.ScanCandidate("10.1.0.$it", "akamai", "s", "t") }
        val t0 = System.currentTimeMillis()
        val got = PsiphonAutoScannerPure.verifyCandidates(cands,
            { c -> if (c.ip.endsWith(".1") || c.ip.endsWith(".2")) 5L else { Thread.sleep(3_000); null } },
            concurrency = 8, budgetMs = 10_000,
            stopWhen = { found -> found.size >= 2 })
        val took = System.currentTimeMillis() - t0
        check("(4) verifyCandidates stops EARLY once the stop condition holds (not the whole budget) — took ${took} ms",
            got.size >= 2 && took < 2_500)
        check("(4) wiring: the dial files rankedPairs; verify is 8 s + early stop; latencies recorded at every pair write; last-good cached from status part 7 (UPDATED for v1.40)",
            // UPDATED for v1.35 (item A): the diversified pick
            // (top 6/SNI, max 3/IP, live-DNS always included);
            // the live-DNS top-up is the 5th latency write.
            // UPDATED for v1.37 (item A): the scan's per-IP stream
            // (streamVerifiedEdgeIp) is the 6th latency write.
            // UPDATED for v1.40 (#2a): the always-include set is
            // live-DNS + the USER's IPs (a user-entered pair must
            // never be cut by the top-6/SNI + max-3/IP caps).
            // UPDATED for v1.44 (Feature 4, winner lock): the
            // lead argument is leadLastGood — null when the winner
            // must NOT lead (user values govern, or the winner is
            // for another provider); orderWinnerFirst then puts
            // the winner first explicitly.
            connect.contains("DialDiversityPure.selectDiversifiedDialPairs(verifiedPairs, lat, leadLastGood, now, alwaysIncludeIps = alwaysIncludeIps)") &&
                connect.contains("val alwaysIncludeIps = liveDns + UserDialPure.alwaysIncludeUserIps(userPairsInDial)") &&
                connect.contains("verifiedPairs = rankedPairs") &&
                PsiphonAutoScanner_DIAL_VERIFY_OK(scanner) &&
                scanner.split("recordPairLatencies(appCtx,").size - 1 == 6 &&
                connect.contains("val cdnPreIp = parts.getOrNull(7) ?: \"\"") &&
                connect.contains("PsiphonOptions.setLastGoodPair(ctx, CdnFastPathPure.encodeLastGood(") &&
                service.contains("return \"connected|\$name|\$code|\$part|\$connectedMeekDial|\$connectedMeekSni|\$connectedProtocol|\$pre\""))

        // ---------- (5) isolation + fronted-only for EVERY cdn pick ----------
        val suffixes = listOf("auto", "akamai", "fastly", "bunny", "cdnedge").map { PsiphonConfigPure.isolatedDataRootSuffix("cdn", it) }
        check("(5) every cdn pick has its own isolated datastore (auto -> cdn_auto), all distinct",
            suffixes.none { it == null } && suffixes.toSet().size == 5 && suffixes[0] == "cdn_auto")
        check("(5) direct / conduit keep the shared datastore",
            PsiphonConfigPure.isolatedDataRootSuffix("direct", "auto") == null &&
                PsiphonConfigPure.isolatedDataRootSuffix("conduit", "akamai") == null)
        check("(5) every cdn pick is fronted-meek only; other methods keep their own limit",
            PsiphonConfigPure.cdnLimitProtocols("cdn") == PsiphonConfigPure.PROTOCOLS_FRONTED &&
                PsiphonConfigPure.cdnLimitProtocols("direct") == null &&
                PsiphonConfigPure.cdnLimitProtocols("conduit") == null &&
                PsiphonConfigPure.PROTOCOLS_FRONTED.all { it.startsWith("FRONTED-MEEK") })
        val autoJson = PsiphonConfigPure.buildConfigJson("/data/psiphon_data_cdn_auto",
            limitProtocols = PsiphonConfigPure.cdnLimitProtocols("cdn"),
            disableRemoteServerListFetcher = true, disableDslFetcher = true)
        check("(5) an auto config: fronted limit + RSL/DSL fetchers off (isolation drives the flags)",
            autoJson.contains("\"LimitTunnelProtocols\":[\"FRONTED-MEEK-OSSH\",\"FRONTED-MEEK-HTTP-OSSH\",\"FRONTED-MEEK-QUIC-OSSH\"]") &&
                autoJson.contains("\"DisableRemoteServerListFetcher\":true") &&
                autoJson.contains("\"DisableDSLFetcher\":true"))
        check("(5) the main process prepares (wipes) the isolated dir for auto too, the service derives the same dir",
            config.contains("val suffix = PsiphonConfigPure.isolatedDataRootSuffix(method, provider)") &&
                connect.contains("PsiphonConfig.prepareIsolatedDataRoot(ctx, runMethod, provider)") &&
                service.contains("PsiphonConfig.dataRootDirectory(this, method, provider)"))

        // ---------- (6) the auto ladder ----------
        check("(6) tier order = Akamai, Fastly, Bunny, CDN edge IPs, all fronted",
            CdnFastPathPure.AUTO_TIER_ORDER == listOf("akamai", "fastly", "bunny", "cdnedge", CdnFastPathPure.TIER_ALL_FRONTED))
        check("(6) short per-tier budgets (Akamai longest), total 95 s (UPDATED for v1.35: every CDN tier 12 s, total 60 s)",
            CdnFastPathPure.tierBudgetMs("akamai") == 12_000L && CdnFastPathPure.tierBudgetMs("fastly") == 12_000L &&
                CdnFastPathPure.tierBudgetMs("bunny") == 12_000L && CdnFastPathPure.tierBudgetMs("cdnedge") == 12_000L &&
                CdnFastPathPure.tierBudgetMs(CdnFastPathPure.TIER_ALL_FRONTED) == 12_000L &&
                CdnFastPathPure.AUTO_TOTAL_BUDGET_MS == 60_000L)
        check("(6) the final tier dials provider auto (all fronted), specific tiers dial themselves",
            CdnFastPathPure.providerForTier(CdnFastPathPure.TIER_ALL_FRONTED) == "auto" &&
                CdnFastPathPure.providerForTier("fastly") == "fastly")
        val planAll = CdnFastPathPure.autoTierPlan(mapOf("akamai" to 5, "fastly" to 3, "bunny" to 1, "cdnedge" to 12,
            CdnFastPathPure.TIER_ALL_FRONTED to 12), edgeCovered = true, allFrontedAddsEntries = true)
        check("(6) plan keeps the order when everything is dialable",
            planAll.map { it.tier } == CdnFastPathPure.AUTO_TIER_ORDER)
        val planSkip = CdnFastPathPure.autoTierPlan(mapOf("akamai" to 5, "fastly" to 0, "bunny" to 1, "cdnedge" to 12,
            CdnFastPathPure.TIER_ALL_FRONTED to 12), edgeCovered = false, allFrontedAddsEntries = false)
        check("(6) zero-candidate tier skipped, uncovered edge skipped, redundant all-fronted skipped",
            planSkip.map { it.tier } == listOf("akamai", "bunny"))
        check("(6) with no specific tier the all-fronted tier still runs",
            CdnFastPathPure.autoTierPlan(mapOf("akamai" to 0, "fastly" to 0, "bunny" to 0, "cdnedge" to 0,
                CdnFastPathPure.TIER_ALL_FRONTED to 2), edgeCovered = false, allFrontedAddsEntries = false)
                .map { it.tier } == listOf(CdnFastPathPure.TIER_ALL_FRONTED))
        check("(6) UPDATED for v1.43 (B3): a ladder step with no verified pair is NOT skipped — it takes the bounded last-resort dial (12 s Akamai / 10 s edge)",
            CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS == 10_000L &&
                connect.contains("lastResort = zeroPairs && kind.method == cdn,") &&
                AutoLadderPure.budgetMs(AutoLadderPure.StepKind.EDGE, zeroPairs = true) == 10_000L &&
                !connect.contains("ZeroPairFailFastPure.dialableSteps(plan, coveredByTier)"))
        check("(6) PsiphonConnect: stored auto (no override) enters the ladder; a step never re-enters it (UPDATED for v1.43)",
            connect.contains("provider == PsiphonMethodsPure.CDN_AUTO && ladder == null) {\n            return connectCdnAutoTiers(ctx, log, budgetMs, exitOverride)") &&
                connect.contains("providerOverride = if (kind.method == cdn) kind.provider else null,\n                    skipPairVerify = true, tierMode = true,"))
        check("(6) UPDATED for v1.43 (S2): pairs verified once per provider, in parallel, at ladder start; a step never pays its own verify; one refresh after the last step",
            connect.contains("PsiphonAutoScanner.verifyDialPairs(ctx, entries, log, evictStale = false, mergeLiveDns = true)") &&
                connect.contains("if (skipPairVerify) {") &&
                connect.split("&& !tierMode").size - 1 >= 5 &&
                connect.contains("PsiphonAutoScanner.refreshPairsInBackground(ctx, allFronted, log, verifyFirst = true)"))
        check("(6) the current step is logged AND shown on the home status line (UPDATED for v1.43: «در حال امتحان … (n/۵)…»)",
            connect.contains("log(AutoLadderPure.startLine(step, budget, pairNote))") &&
                connect.contains("tierStatus(ctx, AutoLadderPure.progressFa(step), AutoLadderPure.progressEn(step))") &&
                simple.contains("PsiphonConnect.statusSink = onStatus"))
        check("(6) between tiers the previous service is stopped and gone (quiesce), the exit switch keeps the winning tier",
            connect.contains("quiesceService(ctx)") &&
                connect.contains("activeCdnProvider\n                ?: try { PsiphonOptions.cdnProvider(ctx) }") &&
                connect.contains("providerOverride = switchProvider)"))

        // ---------- (7) version ----------
        // UPDATED for v1.40: the stamps move with the release (1.40 / 41).
        check("(7) versionCode 48 / versionName 1.47; About fallback 1.47; build.sh 1.46 + cert pin (UPDATED for v1.47)",
            manifest.contains("android:versionCode=\"48\"") && manifest.contains("android:versionName=\"1.47\"") &&
                home.contains("versionName ?: \"1.47\"") && build.contains("VER=1.47") /* UPDATED for v1.30 */ &&
                build.contains("b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7") &&
                !build.contains("--key-pass file:"))

        println("== TestV127Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }

    private fun PsiphonAutoScanner_DIAL_VERIFY_OK(scanner: String): Boolean =
        scanner.contains("const val DIAL_VERIFY_BUDGET_MS = 8_000L") &&
            scanner.contains("budgetMs: Long = DIAL_VERIFY_BUDGET_MS") &&
            scanner.contains("earlyStop && CdnFastPathPure.enoughPerSni(found.map { it.sni }, wantedSnis)")
}
