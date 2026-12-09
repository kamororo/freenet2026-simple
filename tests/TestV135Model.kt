package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.35 pins (TestV135Model).
 *
 * Pure JVM: V135Pure (DialDiversityPure, PairDemotionPure,
 * ProviderDemotionPure, ZeroByteTunnelPure) + the v1.35 extension
 * of SingleServerFailFastPure (meek-404 instant-kill) + the CDN
 * tier budgets (12 s), fed with the exact lines of device logs
 * c6Fc (2026-12-07 16:26–16:27 Tehran, v1.34, Wi-Fi, Psiphon
 * «CDN fronting» auto — 95 s tap: Fastly connected then died
 * with 0 bytes, Bunny meek 404) and mW6B (2026-12-07 15:11–15:13
 * Tehran, v1.33 — 112 s tap, direct over WARP connected in 11 s).
 * The Android wiring (PsiphonConnect diversified pick + live-DNS
 * top-up + provider demotion, PsiphonAutoScanner pair store,
 * PsiphonVpnService pair hooks) is pinned by exact anchors.
 * The v1.34 pin lock, two-step picker and AWG preload are
 * UNTOUCHED (pinned by TestV134Model); the direct-over-WARP
 * budgets are UNTOUCHED. Expect 0 FAIL.
 */
object TestV135Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()

    private fun pair(ip: String, sni: String) = PsiphonConfigPure.VerifiedSniPair(ip, sni)

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val home = read(S + "SimpleHomeActivity.kt")
        val psiphon = read(S + "PsiphonConnect.kt")
        val scanner = read(S + "PsiphonAutoScanner.kt")
        val service = read(S + "PsiphonVpnService.kt")
        val options = read(S + "PsiphonOptions.kt")
        val v134 = read(S + "V134Pure.kt")

        val AK = PsiphonMethodsPure.CDN_AKAMAI
        val FA = PsiphonMethodsPure.CDN_FASTLY
        val BU = PsiphonMethodsPure.CDN_BUNNY
        val ED = PsiphonMethodsPure.CDN_EDGE
        val ALL = CdnFastPathPure.TIER_ALL_FRONTED
        val NOW = 10_000_000L

        // ---------- (A) pair diversification ----------
        val oneIpFourSnis = listOf(pair("1.1.1.1", "a.example"), pair("1.1.1.1", "b.example"),
            pair("1.1.1.1", "c.example"), pair("1.1.1.1", "d.example"),
            pair("2.2.2.2", "a.example"), pair("2.2.2.2", "b.example"), pair("3.3.3.3", "a.example"))
        val diversified = DialDiversityPure.selectDiversifiedDialPairs(oneIpFourSnis, emptyMap(), null, NOW)
        check("(A) per-IP cap: one IP holds at most 3 pairs in the dial map (the 4th SNI of 1.1.1.1 is dropped)",
            diversified.size == 6 && pair("1.1.1.1", "d.example") !in diversified &&
                pair("1.1.1.1", "a.example") in diversified && pair("3.3.3.3", "a.example") in diversified)
        check("(A) the per-IP cap is 3 (not 1 — an IP may still serve several SNIs)",
            DialDiversityPure.MAX_PAIRS_PER_IP == 3)
        val sevenOneSni = (1..7).map { pair("$it.$it.$it.$it", "k.sni.global.fastly.net") }
        check("(A) the v1.27 per-SNI cap (top 6) still applies",
            DialDiversityPure.selectDiversifiedDialPairs(sevenOneSni, emptyMap(), null, NOW).size == 6)
        val withLiveDns = DialDiversityPure.selectDiversifiedDialPairs(sevenOneSni, emptyMap(), null, NOW,
            alwaysIncludeIps = setOf("7.7.7.7"))
        check("(A) live-DNS IPs are always included: the 7th pair on a live-DNS IP bypasses the per-SNI cap",
            withLiveDns.size == 7 && pair("7.7.7.7", "k.sni.global.fastly.net") in withLiveDns)
        val fourSameIpLive = DialDiversityPure.selectDiversifiedDialPairs(oneIpFourSnis, emptyMap(), null, NOW,
            alwaysIncludeIps = setOf("1.1.1.1"))
        check("(A) live-DNS IPs bypass the per-IP cap too (all 4 pairs of 1.1.1.1 enter)",
            fourSameIpLive.size == 7 && pair("1.1.1.1", "d.example") in fourSameIpLive)
        val lastGood = CdnFastPathPure.LastGood("1.1.1.1", "a.example", "", NOW)
        val withLastGood = DialDiversityPure.selectDiversifiedDialPairs(oneIpFourSnis, emptyMap(), lastGood, NOW)
        check("(A) the last-good pair is ranked first, so it always survives the caps",
            withLastGood.firstOrNull() == pair("1.1.1.1", "a.example"))
        check("(A) live-DNS IP store round-trips; garbage / IPv6 dropped, order normalised",
            DialDiversityPure.parseLiveDnsIps(DialDiversityPure.encodeLiveDnsIps(listOf("151.101.1.55", "90.98.0.1", "151.101.1.55"))) ==
                setOf("151.101.1.55", "90.98.0.1") &&
                DialDiversityPure.parseLiveDnsIps("1.2.3.4,zzz,2001:db8::1, 5.6.7.8") == setOf("1.2.3.4", "5.6.7.8") &&
                DialDiversityPure.parseLiveDnsIps("") .isEmpty() && DialDiversityPure.parseLiveDnsIps(null).isEmpty())
        check("(A) empty pairs stay empty; an always-include IP with no pair changes nothing",
            DialDiversityPure.selectDiversifiedDialPairs(emptyList(), emptyMap(), null, NOW).isEmpty() &&
                DialDiversityPure.selectDiversifiedDialPairs(oneIpFourSnis, emptyMap(), null, NOW,
                    alwaysIncludeIps = setOf("9.9.9.9")).size == 6)

        // ---------- (B) pair demotion (one strike, ~10 min window) ----------
        check("(B) the pair window is 10 min (not the v1.25 24 h)",
            PairDemotionPure.DEMOTE_WINDOW_MS == 10L * 60 * 1000)
        val pairFails = PairDemotionPure.recordFailure(emptyMap(), "90.98.0.1", "k.sni.global.fastly.net", 1_000L)
        check("(B) pair failure store round-trips (ip|sni=ts)",
            PairDemotionPure.decodeFailures(PairDemotionPure.encodeFailures(pairFails)) == pairFails &&
                PairDemotionPure.decodeFailures("zzz;1.2.3.4=5;1.2.3.4|k.sni=notats;1.2.3.4|k.sni=7,8").size == 1)
        check("(B) ONE strike demotes the pair inside the window; the window expires at exactly 10 min",
            PairDemotionPure.isDemoted(pairFails, "90.98.0.1", "k.sni.global.fastly.net", 1_000L + 599_999L) &&
                !PairDemotionPure.isDemoted(pairFails, "90.98.0.1", "k.sni.global.fastly.net", 1_000L + 600_000L) &&
                !PairDemotionPure.isDemoted(pairFails, "90.98.0.1", "j.sni.global.fastly.net", 2_000L) &&
                !PairDemotionPure.isDemoted(pairFails, "151.101.1.55", "k.sni.global.fastly.net", 2_000L))
        check("(B) the SNI match is case-insensitive (K.SNI == k.sni)",
            PairDemotionPure.isDemoted(pairFails, "90.98.0.1", "K.SNI.GLOBAL.FASTLY.NET", 2_000L))
        check("(B) failure timestamps are capped (never unbounded)",
            PairDemotionPure.MAX_FAILURES_PER_PAIR == 8)
        val twoSniPairs = listOf(pair("1.1.1.1", "k.sni"), pair("2.2.2.2", "k.sni"), pair("3.3.3.3", "j.sni"))
        val allDemoted = mapOf(
            PairDemotionPure.key("1.1.1.1", "k.sni") to listOf(1_000L),
            PairDemotionPure.key("2.2.2.2", "k.sni") to listOf(2_000L),
            PairDemotionPure.key("3.3.3.3", "j.sni") to listOf(3_000L),
        )
        val filteredAll = PairDemotionPure.filterPairs(twoSniPairs, allDemoted, 5_000L)
        check("(B) floor 1 per SNI: when every pair of an SNI is demoted, the least-recently-failed one is restored",
            filteredAll.size == 2 && pair("1.1.1.1", "k.sni") in filteredAll &&
                pair("2.2.2.2", "k.sni") !in filteredAll && pair("3.3.3.3", "j.sni") in filteredAll)
        val threeSameSni = listOf(pair("1.1.1.1", "k.sni"), pair("2.2.2.2", "k.sni"), pair("3.3.3.3", "k.sni"))
        val twoDemoted = mapOf(
            PairDemotionPure.key("1.1.1.1", "k.sni") to listOf(1_000L),
            PairDemotionPure.key("2.2.2.2", "k.sni") to listOf(2_000L),
        )
        check("(B) a surviving clean pair needs no restore (floor already met)",
            PairDemotionPure.filterPairs(threeSameSni, twoDemoted, 5_000L) == listOf(pair("3.3.3.3", "k.sni")))
        check("(B) expired failures filter nothing (the pair recovers by itself)",
            PairDemotionPure.filterPairs(twoSniPairs, allDemoted, 3_000L + 600_000L) == twoSniPairs)

        // ---------- (B) provider demotion (skip at the next tap) ----------
        check("(B) the provider window is 10 min",
            ProviderDemotionPure.DEMOTE_WINDOW_MS == 10L * 60 * 1000)
        val provRecs = ProviderDemotionPure.record(ProviderDemotionPure.record(emptyMap(), FA, 1_000L), BU, 2_000L)
        check("(B) provider store round-trips; auto / garbage are never recorded",
            ProviderDemotionPure.decode(ProviderDemotionPure.encode(provRecs)) == provRecs &&
                ProviderDemotionPure.record(provRecs, "auto", 3_000L) == provRecs &&
                ProviderDemotionPure.record(provRecs, "zzz", 3_000L) == provRecs &&
                ProviderDemotionPure.decode("auto|1000;zzz|2000;fastly|3000") == mapOf(FA to 3_000L))
        check("(B) a failed provider is demoted inside the window, then expires",
            ProviderDemotionPure.demotedProviders(provRecs, 5_000L) == setOf(FA, BU) &&
                ProviderDemotionPure.demotedProviders(provRecs, 2_000L + 600_000L).isEmpty() &&
                ProviderDemotionPure.minutesSinceFailure(provRecs, FA, 1_000L + 3 * 60_000L) == 3L)
        val fullPlan = CdnFastPathPure.autoTierPlan(
            mapOf(AK to 5, FA to 3, BU to 1, ED to 12, ALL to 12), edgeCovered = true, allFrontedAddsEntries = true)
        check("(B) the ladder skips a just-failed provider at the next tap (Fastly out, the rest keep order)",
            ProviderDemotionPure.filterPlan(fullPlan, setOf(FA)).map { it.tier } == listOf(AK, BU, ED, ALL))
        check("(B) the all-fronted catch-all tier is NEVER skipped by provider demotion",
            ProviderDemotionPure.filterPlan(fullPlan, setOf(AK, FA, BU, ED)).map { it.tier } == listOf(ALL))
        val noAllPlan = CdnFastPathPure.autoTierPlan(
            mapOf(AK to 5, FA to 3, BU to 1, ED to 12, ALL to 12), edgeCovered = true, allFrontedAddsEntries = false)
        check("(B) when every provider failed and there is no catch-all tier, the FULL plan is kept (demotion never empties a tap)",
            ProviderDemotionPure.filterPlan(noAllPlan, setOf(AK, FA, BU, ED)) == noAllPlan)
        check("(B) no demotions → the plan is unchanged; the all-fronted tier is not a skippable provider",
            ProviderDemotionPure.filterPlan(fullPlan, emptySet()) == fullPlan &&
                !ProviderDemotionPure.isSkippableTier(ALL) && !ProviderDemotionPure.isSkippableTier("auto"))

        // ---------- (B) the connect-but-0-bytes signature (log c6Fc) ----------
        val zeroLine = "Psiphon: TotalBytesTransferred: {\"diagnosticID\":\"U7zyrnXe\",\"received\":0,\"sent\":0}"
        val zero = ZeroByteTunnelPure.parseTotalBytes(zeroLine)
        check("(B) the c6Fc TotalBytesTransferred 0/0 line parses (U7zyrnXe, 0, 0) and IS zero-byte",
            zero == ZeroByteTunnelPure.TotalBytes("U7zyrnXe", 0L, 0L) && ZeroByteTunnelPure.isZeroByte(zero))
        check("(B) a tunnel that carried bytes is not zero-byte; other lines parse to null",
            !ZeroByteTunnelPure.isZeroByte(ZeroByteTunnelPure.parseTotalBytes(
                "Psiphon: TotalBytesTransferred: {\"diagnosticID\":\"U7zyrnXe\",\"received\":1234,\"sent\":567}")) &&
                ZeroByteTunnelPure.parseTotalBytes("Psiphon: Tunnels: {\"count\":1}") == null &&
                ZeroByteTunnelPure.parseTotalBytes("Psiphon: TotalBytesTransferred: {\"diagnosticID\":\"X\"}") == null &&
                !ZeroByteTunnelPure.isZeroByte(null))

        // ---------- (C) meek-404 instant-kill (logs m6rC + c6Fc) ----------
        val count1 = "Psiphon: CandidateServers: {\"count\":1,\"duration\":\"229.615µs\"}"
        val count12 = "Psiphon: CandidateServers: {\"count\":12,\"duration\":\"5.475076ms\"}"
        val line404 = "psiphon.(*MeekConn).relay.func1#1297: psiphon.(*MeekConn).relay#1425: psiphon.(*MeekConn).relayRoundTrip#1720: unexpected status code: 404 instead of 200"
        val line500 = "psiphon.(*MeekConn).relay.func1#1297: psiphon.(*MeekConn).relay#1425: psiphon.(*MeekConn).relayRoundTrip#1720: unexpected status code: 500 instead of 200"
        val lineClosed = "failed to connect to oqH+meb5: psiphon.(*Controller).establishTunnelWorker#3540: psiphon.ConnectTunnel#160: psiphon.dialTunnel#1295: ssh: handshake failed: obfuscator.(*ObfuscatedSSHConn).Read#344: psiphon.(*MeekConn).Read#1177: meek connection has closed"
        check("(C) isMeek404: only the relayRoundTrip 404 line (not 500, not meek-closed)",
            SingleServerFailFastPure.isMeek404(line404) && !SingleServerFailFastPure.isMeek404(line500) &&
                !SingleServerFailFastPure.isMeek404(lineClosed))
        val ff404 = SingleServerFailFastPure()
        ff404.note(count1)
        check("(C) a meek 404 on a SINGLE-candidate run kills on the FIRST 404 (failures == 1, no 6× retry of an unrouted host)",
            ff404.note(line404) && ff404.failures == 1 && ff404.lastKillWas404)
        val ff404multi = SingleServerFailFastPure()
        ff404multi.note(count12)
        check("(C) a 404 on a multi-candidate run only counts — the library moves on to the other candidates in parallel",
            !ff404multi.note(line404) && ff404multi.failures == 1 && ff404multi.lastKillWas404)
        val ff404unknown = SingleServerFailFastPure()
        check("(C) a 404 with no candidate count yet does not kill (single-server not proven)",
            !ff404unknown.note(line404) && ff404unknown.failures == 1)
        val ff500 = SingleServerFailFastPure()
        ff500.note(count1)
        var killed = false
        repeat(5) { killed = ff500.note(line500) }
        check("(C) a meek 500 still needs the 6× threshold (5 failures do not kill)",
            !killed && ff500.failures == 5 && !ff500.lastKillWas404)
        check("(C) the 6th meek 500 kills (threshold unchanged)",
            ff500.note(line500) && ff500.failures == 6)
        val ffClosed = SingleServerFailFastPure()
        ffClosed.note(count1)
        repeat(5) { ffClosed.note(lineClosed) }
        check("(C) meek-closed failures still count toward the same threshold",
            ffClosed.note(lineClosed) && ffClosed.failures == 6)
        val ffReset = SingleServerFailFastPure()
        ffReset.note(count1)
        ffReset.note(line404)
        ffReset.reset()
        check("(C) reset() clears the count, the failures and the 404 flag",
            ffReset.candidateCount == -1 && ffReset.failures == 0 && !ffReset.lastKillWas404)

        // ---------- (D) CDN tier budgets 12 s; direct-over-WARP untouched ----------
        check("(D) every CDN tier budget is 12 s (Akamai/Fastly/Bunny/edge/all-fronted/unknown)",
            CdnFastPathPure.tierBudgetMs(AK) == 12_000L && CdnFastPathPure.tierBudgetMs(FA) == 12_000L &&
                CdnFastPathPure.tierBudgetMs(BU) == 12_000L && CdnFastPathPure.tierBudgetMs(ED) == 12_000L &&
                CdnFastPathPure.tierBudgetMs(ALL) == 12_000L && CdnFastPathPure.tierBudgetMs("zzz") == 12_000L &&
                CdnFastPathPure.AUTO_TOTAL_BUDGET_MS == 60_000L)
        check("(D) the auto ladder is now 60 s (5 tiers × 12 s), not 95 s",
            fullPlan.sumOf { it.budgetMs } == 60_000L && fullPlan.all { it.budgetMs == 12_000L })
        check("(D) the unverified-tier budget stays 10 s (shorter than a tier, unchanged)",
            CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS == 10_000L)
        check("(D) the direct-over-WARP budgets are UNTOUCHED (first attempt 28 s, retry total 80 s, direct step 45 s, min direct 25 s)",
            ConnectRetryPure.FIRST_ATTEMPT_MS == 28_000L && ConnectRetryPure.RETRY_TOTAL_BUDGET_MS == 80_000L &&
                PsiphonRotationPure.DIRECT_STEP_MS == 45_000L && PsiphonRotationPure.MIN_DIRECT_MS == 25_000L)

        // ---------- (W) Android wiring anchors ----------
        // UPDATED for v1.40 (#2a): the always-include set is
        // live-DNS + the USER's IPs (a user-entered pair must
        // never be cut by the top-6/SNI + max-3/IP caps).
        check("(W) the connect dial picks diversified pairs with the live-DNS + user set (not the plain top-6) (UPDATED for v1.40; UPDATED for v1.44, Feature 4: the lead argument is leadLastGood — null when the winner must not lead)",
            psiphon.contains("DialDiversityPure.selectDiversifiedDialPairs(verifiedPairs, lat, leadLastGood, now, alwaysIncludeIps = alwaysIncludeIps)") &&
                psiphon.contains("DialDiversityPure.parseLiveDnsIps(PsiphonOptions.liveDnsIps(ctx))") &&
                psiphon.contains("val alwaysIncludeIps = liveDns + UserDialPure.alwaysIncludeUserIps(userPairsInDial)"))
        check("(W) the switch dial files the same diversified map as the connect",
            psiphon.contains("DialDiversityPure.selectDiversifiedDialPairs(switchPairs,"))
        // v1.39 (B8) — the PINNED path no longer tops up live DNS
        // before the dial (DoH is blocked on the user's network);
        // the AUTO ladder's fresh-skip top-up stays: the tiers
        // need verified pairs to choose between providers, and
        // the top-up is bounded (5 s) and runs only when the
        // stored pairs are already fresh. The function itself
        // still lives in the scanner (manual scan / background).
        check("(W) the pinned path NO LONGER resolves live DNS before the dial (UPDATED for v1.39, B8); UPDATED for v1.43: the ladder's per-provider verifies resolve live DNS in the background (merged)",
            !psiphon.contains("PsiphonAutoScanner.topUpLiveDnsPairs(ctx, cdnCandidates, log)") &&
                psiphon.contains("mergeLiveDns = true") &&
                scanner.contains("fun topUpLiveDnsPairs("))
        check("(W) UPDATED for v1.43 (B2, approved): the auto ladder NEVER demotes or skips a just-failed provider",
            !psiphon.contains("ProviderDemotionPure.filterPlan(basePlan, demoted)") &&
                !psiphon.contains("recordProviderDemotion(ctx, CdnFastPathPure.providerForTier(step.tier))") &&
                !AutoLadderPure.DEMOTES)
        val retryFn = psiphon.substringAfter("private fun connectWithRetry(").substringBefore("data class CdnRotationInfo")
        check("(W) the PINNED path never consults provider demotion (pin lock: the pick stays the pick)",
            !retryFn.contains("ProviderDemotionPure"))
        check("(W) provider demotions reuse the existing LIVE_PREFS file (new key, no new prefs file)",
            psiphon.contains("private const val PREF_PROVIDER_DEMOTIONS = \"cdn_provider_demoted_v135\"") &&
                psiphon.contains("getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE).getString(PREF_PROVIDER_DEMOTIONS, null)"))
        check("(W) the scanner has the live-DNS top-up (dial SNIs, DNS answers only, 1 pair/SNI early stop) + the pair store",
            scanner.contains("fun topUpLiveDnsPairs(") && scanner.contains("private fun dialSnis(") &&
                scanner.contains("LIVE_DNS_TOP_UP_BUDGET_MS = 5_000L") &&
                scanner.contains("CdnFastPathPure.enoughPerSni(found.map { it.sni }, wantedSnis, perSni = 1)") &&
                scanner.contains("private const val PAIR_FAILURES_FILE = \"psiphon_pair_failures.txt\"") &&
                scanner.contains("fun recordPairFailure(") && scanner.contains("PairDemotionPure.filterPairs("))
        check("(W) the full verify records the live-DNS answers for the always-include set (UPDATED for v1.43: bogons dropped, merged for the parallel verifies)",
            scanner.contains("val fresh = BogonPure.dropBogons(dnsExtras.map { it.ip })") &&
                scanner.contains("PsiphonOptions.setLiveDnsIps(appCtx, DialDiversityPure.encodeLiveDnsIps(all))"))
        check("(W) the live-DNS IPs live in the existing renamer_simple prefs (new key, no new prefs file)",
            options.contains("fun liveDnsIps(ctx: Context): String") &&
                options.contains("prefs(ctx).getString(\"psiphon_live_dns_ips_v135\", \"\")"))
        check("(W) the service maps every CANDIDATE (ConnectingServer), not just the winner, to its (IP, meek host) pair",
            service.contains("if (message.contains(\"ConnectingServer:\"))") &&
                service.contains("diagnosticPairById[id] = pre to sniHost") &&
                service.contains("diagnosticPairById.clear()"))
        check("(W) a failed candidate demotes its pair (meek 404 / 500 / closed) and a 0-byte tunnel demotes the winner's pair",
            service.contains("PsiphonAutoScanner.recordPairFailure(this, failedPair.first, failedPair.second)") &&
                service.contains("ZeroByteTunnelPure.parseTotalBytes(message)") &&
                service.contains("PsiphonAutoScanner.recordPairFailure(this, zeroPair.first, zeroPair.second)"))
        check("(W) the single-server fail-fast line names a 404 kill distinctly (UPDATED for v1.38: the inline if became a when — the line now also names a 302 kill distinctly, same unrouted rule)",
            service.contains("singleServerFailFast.lastKillWas404 -> \"(meek HTTP 404 — fronted host unrouted) \"") &&
                service.contains("singleServerFailFast.lastKillWasUnrouted -> \"(meek HTTP 302 — fronted host redirects, unrouted for meek) \"") &&
                service.contains("(meek HTTP 404 — fronted host unrouted)"))
        check("(W) v1.34 is untouched: pin lock + two-step picker + AWG preload still in V134Pure",
            v134.contains("object PsiphonPinLockPure") && v134.contains("object PsiphonMethodPickerPure") &&
                v134.contains("object AwgNativePure") && v134.contains("NATIVE_LIB: String = \"awg-go\""))

        // ---------- (v) version ----------
        check("(v) manifest 1.47 / 48 (UPDATED for v1.47)", manifest.contains("android:versionCode=\"50\"") && manifest.contains("android:versionName=\"1.49\""))
        check("(v) About fallback 1.47 (UPDATED for v1.47)", home.contains("?: \"1.49\"") && home.contains("} catch (_: Exception) { \"1.49\" }"))
        check("(v) build.sh 1.40 header + paths, SAME v1.34 key (installs over v1.34, no new key) (UPDATED for v1.40)",
            buildSh.contains("v1.49, code 50") && buildSh.contains("VER=1.49") && buildSh.contains("/workspace/work/freenet-149/out") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("SKIP_DEBUG:-1") &&
                buildSh.contains("b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7"))

        println("== TestV135Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
