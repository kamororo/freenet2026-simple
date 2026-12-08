package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.36 pins (TestV136Model).
 *
 * Pure JVM: V136Pure (DohPure, ZeroPairFailFastPure) + the v1.36
 * extension of PairDemotionPure (per-IP demotion), fed with the
 * exact lines of device log K7wS (2026-12-07 17:34–17:36 Tehran,
 * v1.35, Wi-Fi, Psiphon «CDN fronting» PINNED Akamai — 64 s tap, 0
 * tunnels: EVERY meek dial went to ONE IP, 2.21.20.147, across 15+
 * distinct Akamai hostnames — the network's system DNS returns a
 * single dead/poisoned IP for all Akamai hosts; attempt 2's fresh
 * pair verify found ZERO pairs, "0 pairs verified in 4244 ms",
 * "NO verified (IP, SNI) pairs — preresolved map EMPTY", and the
 * library fell back to the same poisoned DNS for ~30 s more; v1.35
 * demotion fired per-(IP, SNI) while the per-SNI floor kept dead
 * pairs in the verify set, "9 demoted candidates held back, floor
 * 2 per SNI kept"). The Android wiring (PsiphonAutoScanner DoH
 * resolver + IP-failure store, PsiphonConnect 0-pair fail-fast,
 * PsiphonVpnService 0-byte IP hook) is pinned by exact anchors.
 * v1.34 (pin lock, two-step picker, AWG preload) and v1.35 (pair
 * diversification, demotion memory, meek-404 instant-kill, 12 s
 * tier budgets) are UNTOUCHED except where the new behaviour is
 * intended (see the UPDATED pins). Expect 0 FAIL.
 */
object TestV136Model {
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
        val v134 = read(S + "V134Pure.kt")
        val v135 = read(S + "V135Pure.kt")

        val AK = PsiphonMethodsPure.CDN_AKAMAI
        val FA = PsiphonMethodsPure.CDN_FASTLY
        val BU = PsiphonMethodsPure.CDN_BUNNY
        val ED = PsiphonMethodsPure.CDN_EDGE
        val ALL = CdnFastPathPure.TIER_ALL_FRONTED
        val NOW = 10_000_000L
        val DEAD = "2.21.20.147" // the K7wS poisoned IP

        // ---------- (A) DoH-based pair discovery ----------
        check("(A) the DoH timeout is ~3 s per endpoint, and the blocked-cooldown is 60 s",
            DohPure.DOH_TIMEOUT_MS == 3_000 && DohPure.DOH_BLOCKED_COOLDOWN_MS == 60_000L)
        check("(A) the endpoints are cloudflare-dns.com first, then dns.google (JSON API)",
            DohPure.ENDPOINTS == listOf("https://cloudflare-dns.com/dns-query", "https://dns.google/resolve"))
        check("(A) the DoH URL asks for A records of the exact host",
            DohPure.dohUrl("https://cloudflare-dns.com/dns-query", "a1065.na.akamai.net") ==
                "https://cloudflare-dns.com/dns-query?name=a1065.na.akamai.net&type=A" &&
                DohPure.dohUrl("https://dns.google/resolve", "k.sni.global.fastly.net") ==
                "https://dns.google/resolve?name=k.sni.global.fastly.net&type=A")
        val googleJson = """{"Status":0,"TC":false,"RD":true,"RA":true,"Question":[{"name":"a1065.na.akamai.net.","type":1}],"Answer":[{"name":"a1065.na.akamai.net.","type":1,"TTL":60,"data":"23.212.248.1"},{"name":"a1065.na.akamai.net.","type":1,"TTL":60,"data":"23.212.248.2"},{"name":"a1065.na.akamai.net.","type":28,"TTL":60,"data":"2600:1400::1"},{"name":"a1065.na.akamai.net.","type":5,"TTL":60,"data":"a1065.na.akamai.net."}]}"""
        check("(A) dns-json parsing takes the A answers only (AAAA + CNAME skipped, IPv4 only, deduped, in order)",
            DohPure.parseAnswers(googleJson) == listOf("23.212.248.1", "23.212.248.2"))
        check("(A) a type-10 answer is NOT mistaken for type 1, and spaced JSON still parses",
            DohPure.parseAnswers("""{"Status":0,"Answer":[{"name":"x","type":10,"TTL":1,"data":"9.9.9.9"}]}""").isEmpty() &&
                DohPure.parseAnswers("""{"Status" : 0, "Answer" : [ { "name" : "x", "type" : 1, "TTL" : 1, "data" : "1.2.3.4" } ]}""") == listOf("1.2.3.4"))
        check("(A) no Answer array / NXDOMAIN / garbage / null parses to empty — never throws",
            DohPure.parseAnswers("""{"Status":3,"Answer":[]}""").isEmpty() &&
                DohPure.parseAnswers("""{"Status":0}""").isEmpty() &&
                DohPure.parseAnswers("not json at all").isEmpty() &&
                DohPure.parseAnswers("").isEmpty() && DohPure.parseAnswers(null).isEmpty())
        var callsFirst = 0
        val fetchFirst: (String) -> String? = { url ->
            callsFirst++
            if (url.contains("cloudflare-dns.com")) googleJson else null
        }
        check("(A) the first endpoint's answers win — the second endpoint is never called",
            DohPure.resolveHost("a1065.na.akamai.net", fetchFirst) == listOf("23.212.248.1", "23.212.248.2") && callsFirst == 1)
        var callsSecond = 0
        val fetchSecond: (String) -> String? = { url ->
            callsSecond++
            if (url.contains("dns.google")) """{"Status":0,"Answer":[{"name":"x","type":1,"TTL":30,"data":"1.2.3.4"}]}""" else null
        }
        check("(A) a silent first endpoint falls through to dns.google",
            DohPure.resolveHost("x.example", fetchSecond) == listOf("1.2.3.4") && callsSecond == 2)
        check("(A) DoH failure falls back silently: both endpoints null / throwing → empty, never throws",
            DohPure.resolveHost("x.example") { null }.isEmpty() &&
                DohPure.resolveHost("x.example") { throw RuntimeException("boom") }.isEmpty())
        var callsInvalid = 0
        check("(A) an invalid hostname never fetches at all",
            DohPure.resolveHost("not a host!!") { callsInvalid++; "{}" }.isEmpty() && callsInvalid == 0 &&
                DohPure.resolveHost("") { callsInvalid++; "{}" }.isEmpty() && callsInvalid == 0)

        // ---------- (B) fail fast on 0 verified pairs ----------
        check("(B) the pinned-provider message names the provider and points at the scan",
            ZeroPairFailFastPure.pinnedMessageFa("Akamai") ==
                "برای Akamai هیچ IP لبهٔ تأییدشده‌ای نیست — اسکن را اجرا کن یا بعداً دوباره تلاش کن" &&
                ZeroPairFailFastPure.pinnedMessageFa("Fastly").contains("Fastly") &&
                ZeroPairFailFastPure.pinnedMessageFa("Akamai").contains("اسکن را اجرا کن"))
        check("(B) the auto message says no CDN had a verified pair",
            ZeroPairFailFastPure.autoMessageFa() ==
                "برای هیچ‌یک از CDNها هیچ IP لبهٔ تأییدشده‌ای نیست — اسکن را اجرا کن یا بعداً دوباره تلاش کن")
        val fullPlan = CdnFastPathPure.autoTierPlan(
            mapOf(AK to 5, FA to 3, BU to 1, ED to 12, ALL to 12), edgeCovered = true, allFrontedAddsEntries = true)
        check("(B) the ladder dials only tiers with a verified pair (uncovered tiers dropped, order kept)",
            ZeroPairFailFastPure.dialableSteps(fullPlan, mapOf(AK to true, FA to false, BU to true, ED to true, ALL to true))
                .map { it.tier } == listOf(AK, BU, ED, ALL) &&
                ZeroPairFailFastPure.dialableSteps(fullPlan, mapOf(AK to true, FA to true, BU to true, ED to true, ALL to true)) == fullPlan)
        check("(B) all tiers uncovered → nothing dials; a tier missing from the coverage map is never silently dropped",
            ZeroPairFailFastPure.dialableSteps(fullPlan, mapOf(AK to false, FA to false, BU to false, ED to false, ALL to false)).isEmpty() &&
                ZeroPairFailFastPure.dialableSteps(fullPlan, mapOf(AK to false)).map { it.tier } == listOf(FA, BU, ED, ALL) &&
                ZeroPairFailFastPure.dialableSteps(emptyList(), emptyMap()).isEmpty())

        // ---------- (C) per-IP demotion (log K7wS) ----------
        check("(C) the demotion window is still 10 min (same as v1.35)",
            PairDemotionPure.DEMOTE_WINDOW_MS == 10L * 60 * 1000)
        val ipFails = PairDemotionPure.recordIpFailure(emptyMap(), DEAD, 1_000L)
        check("(C) the IP-level record round-trips as \"ip|*=ts\" and decodes alongside pair records",
            PairDemotionPure.decodeFailures(PairDemotionPure.encodeFailures(ipFails)) == ipFails &&
                PairDemotionPure.decodeFailures("$DEAD|*=1000;$DEAD|a.sni=2000;1.2.3.4|b.sni=3000").size == 3 &&
                PairDemotionPure.recordIpFailure(emptyMap(), "not an ip", 1_000L).isEmpty() &&
                PairDemotionPure.recordIpFailure(emptyMap(), "2001:db8::1", 1_000L).isEmpty())
        val twoSniFails = PairDemotionPure.recordFailure(
            PairDemotionPure.recordFailure(emptyMap(), DEAD, "a289.b.akamai.net", 1_000L),
            DEAD, "a1698.r.akamai.net", 2_000L)
        val oneSniFails = PairDemotionPure.recordFailure(emptyMap(), DEAD, "a289.b.akamai.net", 1_000L)
        check("(C) an IP failing meek under 2+ distinct SNIs IS IP-demoted; under 1 SNI it is NOT",
            PairDemotionPure.demotedIps(twoSniFails, 5_000L) == setOf(DEAD) &&
                PairDemotionPure.demotedIps(oneSniFails, 5_000L).isEmpty() &&
                PairDemotionPure.isIpDemoted(twoSniFails, DEAD, 5_000L) &&
                !PairDemotionPure.isIpDemoted(oneSniFails, DEAD, 5_000L))
        check("(C) an explicit ip|* record (0-byte tunnel) demotes the IP outright",
            PairDemotionPure.demotedIps(ipFails, 5_000L) == setOf(DEAD) &&
                PairDemotionPure.isIpDemoted(ipFails, DEAD, 5_000L) &&
                !PairDemotionPure.isIpDemoted(ipFails, "151.101.1.55", 5_000L))
        check("(C) a pair of an IP-demoted IP is demoted under EVERY SNI — even one it never failed under",
            PairDemotionPure.isDemoted(twoSniFails, DEAD, "a999.x.akamai.net", 5_000L) &&
                PairDemotionPure.isDemoted(ipFails, DEAD, "anything.akamai.net", 5_000L) &&
                !PairDemotionPure.isDemoted(twoSniFails, "151.101.1.55", "a289.b.akamai.net", 5_000L))
        check("(C) the IP demotion expires with the window — the IP recovers by itself",
            PairDemotionPure.demotedIps(twoSniFails, 1_000L + 600_000L).isEmpty() &&
                PairDemotionPure.demotedIps(ipFails, 1_000L + 600_000L).isEmpty() &&
                !PairDemotionPure.isDemoted(twoSniFails, DEAD, "a289.b.akamai.net", 1_000L + 600_000L))
        val k7Pairs = listOf(
            pair(DEAD, "a289.b.akamai.net"), pair(DEAD, "a1698.r.akamai.net"), pair(DEAD, "a169.dscr.akamai.net"),
            pair("151.101.1.55", "k.sni.global.fastly.net"))
        check("(C) the K7wS case: ALL pairs of the dead IP drop (every SNI), the live pair survives",
            PairDemotionPure.filterPairs(k7Pairs, twoSniFails, 5_000L) == listOf(pair("151.101.1.55", "k.sni.global.fastly.net")) &&
                PairDemotionPure.filterPairs(k7Pairs, ipFails, 5_000L) == listOf(pair("151.101.1.55", "k.sni.global.fastly.net")))
        val onlyDeadPair = listOf(pair(DEAD, "a1065.na.akamai.net"))
        check("(C) the per-SNI floor NEVER re-admits a pair whose IP is demoted — a SNI with only the dead IP gets NO pair",
            PairDemotionPure.filterPairs(onlyDeadPair, twoSniFails, 5_000L).isEmpty() &&
                PairDemotionPure.filterPairs(onlyDeadPair, ipFails, 5_000L).isEmpty())
        val threePairs = listOf(pair("1.1.1.1", "k.sni"), pair("2.2.2.2", "k.sni"), pair("3.3.3.3", "j.sni"))
        val allPairDemoted = mapOf(
            PairDemotionPure.key("1.1.1.1", "k.sni") to listOf(1_000L),
            PairDemotionPure.key("2.2.2.2", "k.sni") to listOf(2_000L),
            PairDemotionPure.key("3.3.3.3", "j.sni") to listOf(3_000L),
        )
        check("(C) the floor still restores a MERELY pair-demoted pair (v1.35 behaviour kept when no IP is demoted)",
            PairDemotionPure.filterPairs(threePairs, allPairDemoted, 5_000L).size == 2 &&
                pair("1.1.1.1", "k.sni") in PairDemotionPure.filterPairs(threePairs, allPairDemoted, 5_000L) &&
                pair("3.3.3.3", "j.sni") in PairDemotionPure.filterPairs(threePairs, allPairDemoted, 5_000L))
        check("(C) expired failures filter nothing (the pairs recover by themselves)",
            PairDemotionPure.filterPairs(k7Pairs, twoSniFails, 1_000L + 600_000L) == k7Pairs)

        // ---------- (W) Android wiring anchors ----------
        check("(W) the scanner resolves over DoH first (cloudflare, then google, ~3 s each) and falls back ONLY when DoH answers nothing (UPDATED for v1.37: every attempt is traced + logged — log mKXh had ZERO DoH lines)",
            scanner.contains("fun resolveOneHostDoh(host: String, log: ((String) -> Unit)? = null): List<String>") &&
                scanner.contains("DohTracePure.resolveHostTraced(host) { url -> dohGet(url) }") &&
                scanner.contains("DohTracePure.attemptLogLine(host, attempt)") &&
                scanner.contains("private fun dohGet(url: String): String?") &&
                scanner.contains("val doh = try { resolveOneHostDoh(host, log) } catch (_: Exception) { emptyList() }") &&
                scanner.contains("if (doh.isNotEmpty()) return doh.filter { !it.contains(':') }") &&
                scanner.contains("dohBlockedUntilMs") && scanner.contains("DohPure.DOH_BLOCKED_COOLDOWN_MS"))
        check("(W) the old direct-DNS + system-resolver path is still there, as the DoH fallback only",
            scanner.contains("PsiphonAutoScannerPure.resolveHostViaDns(host)") &&
                scanner.contains("InetAddress.getAllByName(host)"))
        check("(W) the DoH answers feed the SAME TLS-checked verify as every other candidate (never trusted as pairs) (UPDATED for v1.37: the resolve calls carry the log) (UPDATED for v1.38: the per-SNI resolveOneHost(sni, log) calls moved into resolveHostsParallel — the dial SNIs resolve in parallel and the log still rides along through resolveOneHost(h, log) inside it, DoH first) (UPDATED for v1.39, D: the verify is now testedVerify — TLS first, then the meek probe; bare TLS alone never admits)",
            scanner.split("resolveHostsParallel(snisToResolve, log)").size - 1 >= 2 &&
                scanner.contains("resolveOneHost(h, log)") &&
                scanner.contains("fun testedVerify(") &&
                scanner.contains("val ms = try { tlsVerifyCached(ip, host, tokens) } catch (_: Exception) { null }") &&
                scanner.contains("PsiphonAutoScannerPure.meekProbe(ip, host)") &&
                scanner.contains("TestedAdmissionPure.isAdmitted(evidence)"))
        check("(W) the DoH GET is direct (Proxy.NO_PROXY), short timeouts, dns-json Accept, never throws",
            scanner.contains("URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection") &&
                scanner.contains("conn.connectTimeout = DohPure.DOH_TIMEOUT_MS") &&
                scanner.contains("conn.readTimeout = DohPure.DOH_TIMEOUT_MS") &&
                scanner.contains("setRequestProperty(\"Accept\", \"application/dns-json\")"))
        check("(W) the auto ladder skips 0-pair tiers (never dials them); when NO tier has a pair it dials the first plan step ONCE as a bounded last resort (UPDATED for v1.37: the absolute fail-fast is narrowed — a fresh install could never connect via CDN otherwise; the 10 s constant now bounds that one dial)",
            psiphon.contains("ZeroPairFailFastPure.dialableSteps(plan, coveredByTier)") &&
                psiphon.contains("if (dialable.isEmpty())") &&
                psiphon.contains("ZeroPairFailFastPure.autoMessageFa()") &&
                psiphon.contains("for ((i, step) in dialable.withIndex())") &&
                psiphon.contains("val tierBudget = minOf(step.budgetMs, left)") &&
                psiphon.contains("LastResortDialPure.ladderLastResortStep(plan, dialable)") &&
                psiphon.contains("skipPairVerify = true, tierMode = true, lastResort = true)") &&
                psiphon.contains("CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS"))
        check("(W) a tier dial the ladder did not designate as the last resort still fails fast on 0 pairs — before the config build, naming the provider, with the status set (UPDATED for v1.37: the PINNED path now takes the bounded last-resort dial instead; the tier backstop keeps the 0-pair message) (UPDATED for v1.38: the branch is PinnedLastResortPure.zeroPairAction — v1.37's `tierMode && !lastResort` fired for EVERY pinned 0-pair dial because the pinned path wires tierMode=true, so the last-resort dial never ran; a pinned dial now takes LAST_RESORT and only an undesignated ladder tier fails fast)",
            psiphon.contains("ZeroPairFailFastPure.pinnedMessageFa(display)") &&
                psiphon.contains("NOT dialling \$display") &&
                psiphon.indexOf("NOT dialling \$display") < psiphon.indexOf("PsiphonConfig.buildConfigJson(") &&
                psiphon.contains("lastFailureUserText = userText") &&
                psiphon.contains("PinnedLastResortPure.zeroPairAction(tierMode, lastResort, pinned) == PinnedLastResortPure.ZeroPairAction.FAIL_FAST") &&
                psiphon.contains("LastResortDialPure.logLine(display)"))
        check("(W) the service demotes the IP itself on a connect-but-0-bytes tunnel (pair + IP records)",
            service.contains("PsiphonAutoScanner.recordPairFailure(this, zeroPair.first, zeroPair.second)") &&
                service.contains("PsiphonAutoScanner.recordIpFailure(this, zeroPair.first)"))
        check("(W) the scanner has the IP-failure store + the verify-set demotion filter, used by the verify and the top-up",
            scanner.contains("fun recordIpFailure(ctx: Context, ip: String)") &&
                scanner.contains("PairDemotionPure.recordIpFailure(") &&
                scanner.contains("fun demotedIps(ctx: Context, nowMs: Long = System.currentTimeMillis()): Set<String>") &&
                scanner.contains("private fun dropDemotedCandidates(") &&
                scanner.contains("dropDemotedCandidates(appCtx, meekKept)") &&
                scanner.contains("dropDemotedCandidates(appCtx, extrasRaw)"))
        check("(W) v1.34 is untouched: pin lock + two-step picker + AWG preload still in V134Pure",
            v134.contains("object PsiphonPinLockPure") && v134.contains("object PsiphonMethodPickerPure") &&
                v134.contains("object AwgNativePure") && v134.contains("NATIVE_LIB: String = \"awg-go\""))
        check("(W) v1.35 is kept: diversification (per-IP cap 3), pair/provider demotion, 12 s tier budgets, direct-over-WARP untouched",
            v135.contains("object DialDiversityPure") && v135.contains("object PairDemotionPure") &&
                v135.contains("object ProviderDemotionPure") && v135.contains("object ZeroByteTunnelPure") &&
                DialDiversityPure.MAX_PAIRS_PER_IP == 3 && CdnFastPathPure.tierBudgetMs(AK) == 12_000L &&
                CdnFastPathPure.AUTO_TOTAL_BUDGET_MS == 60_000L &&
                CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS == 10_000L &&
                ConnectRetryPure.FIRST_ATTEMPT_MS == 28_000L && ConnectRetryPure.RETRY_TOTAL_BUDGET_MS == 80_000L &&
                PsiphonRotationPure.DIRECT_STEP_MS == 45_000L && PsiphonRotationPure.MIN_DIRECT_MS == 25_000L)

        // ---------- (v) version ----------
        check("(v) manifest 1.40 / 41 (UPDATED for v1.40)", manifest.contains("android:versionCode=\"42\"") && manifest.contains("android:versionName=\"1.41\""))
        check("(v) About fallback 1.40 (UPDATED for v1.40)", home.contains("?: \"1.41\"") && home.contains("} catch (_: Exception) { \"1.41\" }"))
        check("(v) build.sh 1.40 header + paths, SAME v1.34 key (installs over v1.35, no new key) (UPDATED for v1.40)",
            buildSh.contains("v1.41, code 42") && buildSh.contains("VER=1.41") && buildSh.contains("/workspace/work/freenet-140/out") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("SKIP_DEBUG:-1") &&
                buildSh.contains("da2f011bb177526e4ae5f606fbc4c95302d03474c750c1166c31e9b7ab09d1a5"))

        println("== TestV136Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
