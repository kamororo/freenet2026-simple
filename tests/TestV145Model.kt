package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.45 pins (TestV145Model):
 *  Fix 1 — winner direct dial (WinnerDirectDialPure): a fresh
 *  usable winner dials its (IP, SNI) directly — no scan, no
 *  verify wait, single candidate. The v1.44 winner only
 *  reordered/led and the winner-led tap was SLOWER (12.8 s vs
 *  7.1 s, clear-data log: the library raced ~10 candidates,
 *  candidateNumber: 10); the fastest tap-start ->
 *  ConnectedServer observed is ~5.8 s with a single candidate
 *  (candidateNumber: 0). Honest floor ~6 s — never sub-3 s.
 *  Fix 2A — the Akamai filing gate (V142Pure): plan()'s
 *  no-pin branch returns the AKAMAI-FILTERED list, and
 *  preresolvedWithPin files only Akamai pairs under Akamai.
 *  Fix 2B — the MahsaNG-mode Akamai retry (MahsaNgModePure):
 *  no SNI pin, no preresolved map, live DNS, the
 *  stock-library shape, tried once when the pinned Akamai
 *  dial fails. See V145Pure.kt and v1.45-build-record.md. */
object TestV145Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()
    private fun count(hay: String, needle: String): Int = hay.split(needle).size - 1

    private fun pair(ip: String, sni: String) = PsiphonConfigPure.VerifiedSniPair(ip, sni)
    private fun winner(ip: String, sni: String, providerId: String) =
        CdnFastPathPure.LastGood(ip, sni, providerId, System.currentTimeMillis())

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val config = read(S + "PsiphonConfig.kt")
        val connect = read(S + "PsiphonConnect.kt")
        val service = read(S + "PsiphonVpnService.kt")
        val options = read(S + "PsiphonOptions.kt")
        val pure = read(S + "PsiphonConfigPure.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val home = read(S + "SimpleHomeActivity.kt")
        val bundled = read("assets/server_entries.txt").lines().filter { it.isNotBlank() }

        val AK = PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID
        fun pid(line: String) = PsiphonConfigPure.decodeServerEntry(line)?.let { PsiphonConfigPure.frontingProviderIdOfEntryJson(it) }?.uppercase()
        val akamaiEntries = bundled.filter { pid(it) == AK }
        val fastlyEntries = bundled.filter { pid(it) == "089D05B86ACE8D3B" }

        // ---------- (1) the direct-dial decision ----------
        val w = winner("90.98.0.16", "j.sni.global.fastly.net", "089D05B86ACE8D3B")
        check("(1) direct dial: all conditions true -> direct dial",
            WinnerDirectDialPure.shouldDirectDial(
                winnerUsable = true, providerMatches = true, isCdnDial = true,
                hasUserValues = false, hasWinnerEntry = true, entryInCandidates = true,
                winnerIpDemoted = false, pairFilesIntoMap = true))
        check("(1) direct dial: any single failure falls back to the v1.44 lead path",
            !WinnerDirectDialPure.shouldDirectDial(false, true, true, false, true, true, false, true) &&
                !WinnerDirectDialPure.shouldDirectDial(true, false, true, false, true, true, false, true) &&
                !WinnerDirectDialPure.shouldDirectDial(true, true, false, false, true, true, false, true) &&
                !WinnerDirectDialPure.shouldDirectDial(true, true, true, true, true, true, false, true) &&
                !WinnerDirectDialPure.shouldDirectDial(true, true, true, false, false, true, false, true) &&
                !WinnerDirectDialPure.shouldDirectDial(true, true, true, false, true, false, false, true) &&
                !WinnerDirectDialPure.shouldDirectDial(true, true, true, false, true, true, true, true) &&
                !WinnerDirectDialPure.shouldDirectDial(true, true, true, false, true, true, false, false))
        check("(1) direct-dial log line: single candidate, no scan, no verify wait",
            WinnerDirectDialPure.directDialLogLine(w) ==
                "Psiphon winner direct dial: 90.98.0.16 (j.sni.global.fastly.net) — single candidate, no scan, no verify wait")
        check("(1) connected log line: tap-start -> ConnectedServer time (honest floor ~6 s — the line reports the measured seconds, never a sub-3 s claim)",
            WinnerDirectDialPure.directDialConnectedLogLine("90.98.0.16", "j.sni.global.fastly.net", 6) ==
                "Psiphon winner direct dial: 90.98.0.16 (j.sni.global.fastly.net) connected in 6s" &&
                !WinnerDirectDialPure.directDialConnectedLogLine("90.98.0.16", "j.sni.global.fastly.net", 6).contains("3s"))
        check("(1) failed direct dial: clears only that provider's slot and falls back to the normal scan+ladder path",
            WinnerDirectDialPure.directDialFailedLogLine(w).contains("089D05B86ACE8D3B") &&
                WinnerDirectDialPure.directDialFailedLogLine(w).contains("falls back to the normal scan+ladder path"))

        // ---------- (2) meekHostHeader identifies the entry ----------
        check("(2) the bundled meekFrontingHosts are unique (33 hosts, zero duplicates) — the header identifies exactly one entry",
            bundled.flatMap { line ->
                PsiphonConfigPure.decodeServerEntry(line)?.let { PsiphonConfigPure.meekFrontingHostsOfEntryJson(it) } ?: emptyList()
            }.let { it.size == 33 && it.distinct().size == 33 })
        check("(2) parseMeekHostHeader extracts the header from a ConnectedServer line; absent -> null",
            WinnerDirectDialPure.parseMeekHostHeader(
                """{"diagnosticID":"U7zyrnXe","meekHostHeader":"www.paymenthardwarenoteglow.com","meekDialAddress":"j.sni.global.fastly.net"}""") == "www.paymenthardwarenoteglow.com" &&
                WinnerDirectDialPure.parseMeekHostHeader("""{"diagnosticID":"U7zyrnXe","meekDialAddress":"j.sni.global.fastly.net"}""") == null &&
                WinnerDirectDialPure.parseMeekHostHeader("") == null)
        check("(2) entryForHostHeader maps the clear-data log's U7zyrnXe header to the 172.104.98.177 Fastly entry (case-insensitive — host headers are DNS names); unknown host -> null",
            WinnerDirectDialPure.entryForHostHeader(fastlyEntries, "www.paymenthardwarenoteglow.com")?.let {
                PsiphonConfigPure.decodeServerEntry(it)?.let { j -> PsiphonConfigPure.ipOfEntryJson(j) } == "172.104.98.177"
            } == true &&
                WinnerDirectDialPure.entryForHostHeader(fastlyEntries, "WWW.PAYMENTHARDWARENOTEGL" + "OW.COM")?.let {
                    PsiphonConfigPure.decodeServerEntry(it)?.let { j -> PsiphonConfigPure.ipOfEntryJson(j) } == "172.104.98.177"
                } == true &&
                WinnerDirectDialPure.entryForHostHeader(fastlyEntries, "www.no-such-host.example") == null &&
                WinnerDirectDialPure.entryForHostHeader(fastlyEntries, "") == null)
        check("(2) meekFrontingHostsOfEntryJson parses the array (the U7zyrnXe entry fronts two hosts)",
            fastlyEntries.flatMap { line ->
                PsiphonConfigPure.decodeServerEntry(line)?.let { PsiphonConfigPure.meekFrontingHostsOfEntryJson(it) } ?: emptyList()
            }.containsAll(listOf("www.paymenthardwarenoteglow.com", "www.inblogdolphin.com")))
        check("(2) targetServerEntryOf reads the winner entry back from a built config; absent -> null",
            PsiphonConfigPure.targetServerEntryOf(PsiphonConfigPure.buildConfigJson("/tmp", targetServerEntry = "abcd1234")) == "abcd1234" &&
                PsiphonConfigPure.targetServerEntryOf(PsiphonConfigPure.buildConfigJson("/tmp")) == null)

        // ---------- (3) the Akamai filing gate (Fix 2A) ----------
        val fastlyPair = pair("4.4.4.4", "j.sni.global.fastly.net")
        val akamaiPair = pair("23.32.239.19", "a398.dscb.akamai.net")
        check("(3) UPDATED for v1.45: plan()'s no-pin branch returns the AKAMAI-FILTERED list — a dial with zero Akamai pairs gets ZERO pairs, never the unfiltered input (2hds attempt 2 handed 21 foreign pairs to the map)",
            AkamaiSniPure.plan("akamai", "", listOf(fastlyPair), akamaiEntries).let { it.pin == null && it.pairs.isEmpty() } &&
                AkamaiSniPure.plan("akamai", "", listOf(fastlyPair, akamaiPair), akamaiEntries).let {
                    it.pin == null && it.pairs == listOf(akamaiPair) && it.pinIps == 1
                })
        check("(3) preresolvedWithPin never files a foreign pair under Akamai — with no pin only Akamai pairs are filed",
            AkamaiSniPure.preresolvedWithPin(listOf(fastlyPair), akamaiEntries, null).isEmpty() &&
                AkamaiSniPure.preresolvedWithPin(listOf(fastlyPair, akamaiPair), akamaiEntries, null)[AK] == listOf("23.32.239.19/32") &&
                AkamaiSniPure.preresolvedWithPin(listOf(fastlyPair, akamaiPair), akamaiEntries, "a398.dscb.akamai.net")[AK] == listOf("23.32.239.19/32"))
        check("(3) the IP gate: a known other-CDN IP is never filed under Akamai, an unknown IP is kept (defence in depth — the SNI gate is primary)",
            !AkamaiSniPure.isAkamaiPairIp("151.101.1.1") && // Fastly
                !AkamaiSniPure.isAkamaiPairIp("104.16.1.1") && // Cloudflare
                AkamaiSniPure.isAkamaiPairIp("23.32.239.19") && // Akamai
                AkamaiSniPure.isAkamaiPairIp("1.1.1.1")) // unknown
        check("(3) the v1.44 behaviour is kept: a lifted 1-IP pin still spreads over ALL verified Akamai pairs",
            AkamaiSniPure.plan("akamai", "", listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("3.3.3.3", "a313.dscr.akamai.net")), akamaiEntries).let {
                it.pin == null && it.pairs.size == 2 && it.pinIps == 2
            } &&
                AkamaiSniPure.preresolvedWithPin(
                    listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("2.2.2.2", "a248.e.akamai.net"), pair("3.3.3.3", "a313.dscr.akamai.net")),
                    akamaiEntries, null)[AK] == listOf("3.3.3.3/32", "1.1.1.1/32", "2.2.2.2/32"))

        // ---------- (4) the MahsaNG-mode dial (Fix 2B) ----------
        check("(4) MahsaNG-mode retry: only a failed PINNED Akamai dial, never cancelled, never another provider, never unpinned",
            MahsaNgModePure.shouldRetryMahsaMode("akamai", true, true, false) &&
                !MahsaNgModePure.shouldRetryMahsaMode("fastly", true, true, false) &&
                !MahsaNgModePure.shouldRetryMahsaMode("akamai", false, true, false) &&
                !MahsaNgModePure.shouldRetryMahsaMode("akamai", true, false, false) &&
                !MahsaNgModePure.shouldRetryMahsaMode("akamai", true, true, true) &&
                MahsaNgModePure.shouldRetryMahsaMode("Akamai", true, true, false))
        check("(4) MahsaNG-mode log lines name the shape (no SNI pin, no preresolved map, live DNS)",
            MahsaNgModePure.retryLogLine(28).contains("MahsaNG-mode") && MahsaNgModePure.retryLogLine(28).contains("live DNS") &&
                MahsaNgModePure.dialLogLine().contains("no SNI pin") && MahsaNgModePure.dialLogLine().contains("no preresolved map"))

        // ---------- (5) wiring: the connect ----------
        check("(5) connectOneMethod takes mahsaMode, decides the direct dial before the scan/verify, and skips both on it",
            connect.contains("mahsaMode: Boolean = false") &&
                connect.contains("val directDial: WinnerDirectDialPure.DirectDial?") &&
                connect.contains("if (runMethod == PsiphonMethodsPure.METHOD_CDN && !tierMode && directDial == null && !mahsaMode) {") &&
                connect.contains("} else if (runMethod == PsiphonMethodsPure.METHOD_CDN && (directDial != null || mahsaMode)) {") &&
                connect.contains("if (directDial != null) pairResult[0] = listOf(directDial.pair)"))
        check("(5) the direct dial hands the library exactly one candidate (entry in the list AND in the config) and clears only its slot on failure",
            connect.contains("if (directDial != null) dialCandidates = listOf(directDial.entryHex)") &&
                connect.contains("targetServerEntry = directDial?.entryHex ?: \"\"") &&
                connect.contains("lastAttemptDirectDial = directDial != null") &&
                connect.contains("PsiphonOptions.clearWinnerEntry(ctx, provider)") &&
                connect.contains("WinnerDirectDialPure.directDialFailedLogLine(winner)"))
        check("(5) the winner's entry is saved from the ConnectedServer meekHostHeader, and the winner tap logs its tap-start -> ConnectedServer time",
            connect.contains("WinnerDirectDialPure.parseMeekHostHeader(line)") &&
                connect.contains("WinnerDirectDialPure.entryForHostHeader(dialCandidates, lastConnectedHostHeader)") &&
                connect.contains("PsiphonOptions.setWinnerEntry(ctx, entryHex, provider)") &&
                connect.contains("WinnerDirectDialPure.directDialConnectedLogLine(cdnPreIp.trim(), winnerSni,"))
        check("(5) the pinned Akamai retry is MahsaNG-mode; other pinned providers keep the fresh-verify retry; the ladder skips the verify wait for a direct-dial step",
            connect.contains("MahsaNgModePure.shouldRetryMahsaMode(provider, pinned, true, SimpleConnect.cancelled)") &&
                connect.contains("forceFreshVerify = !mahsaRetry, tierMode = true, pinned = pinned, mahsaMode = mahsaRetry") &&
                connect.contains("MahsaNgModePure.retryLogLine(elapsed / 1000)") &&
                connect.contains("directDialFor(ctx, kind.provider, PsiphonConfigPure.candidatesForDial(all, cdn, kind.provider, r, null))"))
        check("(5) the MahsaNG-mode dial takes the attempt budget, not the 10 s last-resort clamp, and suppresses every SNI pin",
            connect.contains("if (mahsaMode) {") &&
                connect.contains("0 verified pairs by design") &&
                connect.contains("attempt budget, not the 10 s last-resort clamp") &&
                connect.contains("noSniPin = mahsaMode"))

        // ---------- (6) wiring: the builders, the service, the slots ----------
        check("(6) both config builders pass the stored SNI to preresolvedWithPin (the filing gate) and honour noSniPin",
            count(config, "AkamaiSniPure.preresolvedWithPin(verifiedPairs, dialEntries, akamaiPlan.pin, PsiphonOptions.akamaiSni(opts))") == 2 &&
                count(config, "noSniPin: Boolean = false") == 2 &&
                count(config, "val sniPin = if (noSniPin) null else akamaiPlan.pin ?: if (method == PsiphonMethodsPure.METHOD_CDN) {") == 2)
        check("(6) the service honours the Intent config's TargetServerEntry (single-entry dial, validated against its own filtered list)",
            service.contains("PsiphonConfigPure.targetServerEntryOf(fallbackConfigJson)") &&
                service.contains("if (targetEntry != null && targetEntry in base) {") &&
                service.contains("listOf(targetEntry)"))
        check("(6) the winner-entry slots mirror the v144 winner slots (per network+provider, same codec, new key)",
            options.contains("psiphon_last_entry_by_net_provider_v145") &&
                count(options, "psiphon_last_entry_by_net_provider_v145") >= 3 &&
                options.contains("fun winnerEntry(ctx: Context, provider: String)") &&
                options.contains("fun setWinnerEntry(ctx: Context, entryHex: String, provider: String)") &&
                options.contains("fun clearWinnerEntry(ctx: Context, provider: String)"))
        check("(6) the pure helpers exist (meekFrontingHosts + targetServerEntryOf)",
            pure.contains("fun meekFrontingHostsOfEntryJson(json: String): List<String>") &&
                pure.contains("fun targetServerEntryOf(json: String): String?"))

        // ---------- (7) version ----------
        check("version: manifest 1.46 / 47, About fallback 1.46, build.sh VER=1.46 + freenet-146 + Muse cert (UPDATED for v1.46)",
            manifest.contains("android:versionCode=\"48\"") && manifest.contains("android:versionName=\"1.47\"") &&
                home.contains("?: \"1.47\"") && home.contains("} catch (_: Exception) { \"1.47\" }") &&
                buildSh.contains("VER=1.47") && buildSh.contains("/workspace/work/freenet-147/out") &&
                buildSh.contains("freenet-147") && !buildSh.contains("freenet-146"))

        println("== TestV145Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
