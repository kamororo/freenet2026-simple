package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.37 pins (TestV137Model).
 *
 * Pure JVM: V137Pure (ScanStreamPure, EdgeEmptyStorePure,
 * LastResortDialPure, DohTracePure, FreshInstallPure), fed with
 * the exact lines of device log mKXh (2026-12-07 18:39–18:41
 * Tehran, v1.36, Wi-Fi, 4 pinned CDN taps, 0 tunnels):
 *
 * - 18:39:51 + 18:40:02, pinned Akamai: fail-fast in 0 s — "pair
 *   verify: no stored edge IPs to verify — the dial has no
 *   preresolved map", "NO verified (IP, SNI) pairs for this dial
 *   — NOT dialling Akamai". The scan that started at 18:39:44
 *   writes the edge-IP store only at completion (after the slow
 *   SNI-discovery phase) and the 30 s sync-scan budget timed out
 *   at 18:40:14 — while the scan was still mid-verify. The scan
 *   DID finish at 18:40:25 ("auto-scan: 94 of 246 candidates
 *   verified with TLS", "auto-scan done: 24 clean IPs, 24 CDN
 *   edge IPs verified") — yet the taps minutes before it read 0.
 * - 18:40:46, pinned Bunny: 16 pairs verified in 408 ms, 6 in
 *   the map, dialled — server oqH+meb5 failed 6x "meek connection
 *   has closed" on 3 DIFFERENT real IPs, 21 s. Bunny's meek path
 *   is dead regardless of IP — no code fix needed there.
 * - 18:41:50, pinned edge: 51 pairs verified in 5027 ms BUT
 *   "edge pick: 0 of 51 verified pairs are on the user's 0 CDN
 *   edge IPs — only these feed the map" → "NOT dialling edge".
 *   The merged store held 24 IPs by then, but the v1.26 edge
 *   rule filters them to non-Akamai/Fastly/Bunny ranges — 0 left.
 * - ZERO DoH lines in the whole log — DoH ran silently (the
 *   scan's pre-resolve calls resolveOneHost, which tries DoH
 *   first) and the pair verify never reached DNS at all on the
 *   pinned path (it returned early on an empty store).
 *
 * The Android wiring (scan streaming + sync-scan guard,
 * pair-verify DNS extras on an empty store, edge pick + ladder
 * empty-store rule, last-resort dial, DoH trace logging) is
 * pinned by exact anchors. v1.34 (pin lock, two-step picker, AWG
 * preload), v1.35 (pair diversification, demotion memory, meek-404
 * instant-kill, 12 s tier budgets) and v1.36 (DoH discovery,
 * per-IP demotion) are UNTOUCHED except where the new behaviour
 * is intended (see the UPDATED pins). Expect 0 FAIL.
 */
object TestV137Model {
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
        val fastPath = read(S + "CdnFastPathPure.kt")
        val v134 = read(S + "V134Pure.kt")
        val v135 = read(S + "V135Pure.kt")
        val v136 = read(S + "V136Pure.kt")

        val AK = PsiphonMethodsPure.CDN_AKAMAI
        val FA = PsiphonMethodsPure.CDN_FASTLY
        val BU = PsiphonMethodsPure.CDN_BUNNY
        val ED = PsiphonMethodsPure.CDN_EDGE
        val ALL = CdnFastPathPure.TIER_ALL_FRONTED
        val googleJson = """{"Status":0,"TC":false,"RD":true,"RA":true,"Question":[{"name":"a1065.na.akamai.net.","type":1}],"Answer":[{"name":"a1065.na.akamai.net.","type":1,"TTL":60,"data":"23.212.248.1"},{"name":"a1065.na.akamai.net.","type":1,"TTL":60,"data":"23.212.248.2"},{"name":"a1065.na.akamai.net.","type":28,"TTL":60,"data":"2600:1400::1"},{"name":"a1065.na.akamai.net.","type":5,"TTL":60,"data":"a1065.na.akamai.net."}]}"""

        // ---------- (A) the scan streams verified edge IPs as they arrive ----------
        check("(A) only Akamai/Fastly-verified IPs enter the merged store (same rule as selectCdnEdgeIps)",
            ScanStreamPure.entersMergedStore(AK) && ScanStreamPure.entersMergedStore(FA) &&
                !ScanStreamPure.entersMergedStore(BU) && !ScanStreamPure.entersMergedStore("cloudflare") &&
                !ScanStreamPure.entersMergedStore(ED))
        check("(A) mergeOne dedups, keeps arrival order, caps at CDN_EDGE_KEEP (40), ignores a blank IP",
            ScanStreamPure.mergeOne(listOf("151.101.1.55", "2.16.168.218"), "151.101.1.55") == listOf("151.101.1.55", "2.16.168.218") &&
                ScanStreamPure.mergeOne(listOf("1.1.1.1"), "2.2.2.2") == listOf("1.1.1.1", "2.2.2.2") &&
                ScanStreamPure.mergeOne((1..40).map { "10.0.0.$it" }, "10.0.0.41").size == 40 &&
                ScanStreamPure.mergeOne((1..40).map { "10.0.0.$it" }, "10.0.0.41").last() == "10.0.0.40" &&
                ScanStreamPure.mergeOne(listOf("1.1.1.1"), "  ") == listOf("1.1.1.1") &&
                ScanStreamPure.mergeOne(emptyList(), "23.44.201.143") == listOf("23.44.201.143"))
        check("(A) the stream log line names the IP and both counts (one line per write)",
            ScanStreamPure.writeLogLine("151.101.1.55", "fastly", 12, 5) ==
                "Psiphon auto-scan: stored verified edge IP 151.101.1.55 (fastly) — merged store 12 IPs, fastly list 5 IPs" &&
                ScanStreamPure.writeLogLine("23.44.201.143", "akamai", 1, 1).contains("23.44.201.143") &&
                ScanStreamPure.writeLogLine("23.44.201.143", "akamai", 1, 1).contains("merged store 1 IPs"))
        check("(A) the mKXh case: a tap DURING the scan sees the IPs verified so far (the store is not 0 until the end)",
            // The scan verified 94 IPs over ~40 s; the taps at
            // 18:39:51/18:40:02 read 0 only because the store was
            // written at completion. Streaming the first three
            // verified IPs already fills the store for the tap.
            ScanStreamPure.mergeOne(
                ScanStreamPure.mergeOne(
                    ScanStreamPure.mergeOne(emptyList(), "151.101.1.55"), "43.249.75.254"),
                "2.16.168.218") == listOf("151.101.1.55", "43.249.75.254", "2.16.168.218"))
        check("(A) WIRING: runScan + runProviderScan stream every verified IP (onVerified, under the store lock, logged)",
            scanner.split("onVerified = { v -> streamVerifiedEdgeIp(appCtx, v, isCancelled) }").size - 1 == 2 &&
                scanner.contains("private fun streamVerifiedEdgeIp(") &&
                scanner.contains("synchronized(storeLock)") &&
                scanner.contains("ScanStreamPure.mergeOne(") &&
                scanner.contains("ScanStreamPure.writeLogLine(v.ip, v.provider, mergedCount, providerCount)") &&
                scanner.contains("PsiphonOptions.setCdnEdgeIps(appCtx, merged.joinToString(\"\\n\"))") &&
                scanner.contains("PsiphonOptions.setCdnEdgeIpsForProvider(appCtx, v.provider, own.joinToString(\"\\n\"))") &&
                scanner.contains("PsiphonConfigPure.mergeVerifiedSniPairs("))
        check("(A) WIRING: the sync-scan guard is released only when the background scan actually finishes (no orphaned scan, no second scan on top)",
            scanner.contains("var submitted = false") &&
                scanner.contains("submitted = true") &&
                scanner.contains("if (!submitted) scanning.set(false)") &&
                scanner.contains("Psiphon sync scan timed out after 30 s") &&
                scanner.contains("FIRST_RUN_SCAN_BUDGET_MS = 30_000L"))
        check("(A) the 30 s sync-scan budget itself is unchanged (the first connect must not wait minutes)",
            scanner.contains("const val FIRST_RUN_SCAN_BUDGET_MS = 30_000L"))

        // ---------- (B) the edge pick does not block on an empty store ----------
        val mKxhPairs = (1..51).map { pair("10.0.0.$it", "a1314.r.akamai.net") }
        check("(B) the store gate applies ONLY when the store is non-empty",
            !EdgeEmptyStorePure.storeGateApplies(emptyList()) &&
                EdgeEmptyStorePure.storeGateApplies(listOf("104.18.1.1")) &&
                EdgeEmptyStorePure.storeGateApplies(listOf("151.101.1.55", "2.16.168.218")))
        check("(B) an empty store uses the verified pairs directly (no gate); a non-empty store still scopes them (v1.26 rule kept)",
            EdgeEmptyStorePure.edgePairs(mKxhPairs, emptyList()) == mKxhPairs &&
                EdgeEmptyStorePure.edgePairs(
                    listOf(pair("23.53.41.240", "a600.b.akamai.net"), pair("151.101.2.132", "j.sni.global.fastly.net")),
                    listOf("151.101.2.132", "1.2.3.4")) == listOf(pair("151.101.2.132", "j.sni.global.fastly.net")) &&
                EdgeEmptyStorePure.edgePairs(mKxhPairs, listOf("10.0.0.1")).size == 1)
        check("(B) the mKXh edge case: 51 verified pairs, 0 stored edge IPs — all 51 feed the map now (was: NOT dialling edge)",
            EdgeEmptyStorePure.edgePairs(mKxhPairs, emptyList()).size == 51 &&
                EdgeEmptyStorePure.emptyStoreLogLine(51) ==
                    "Psiphon edge pick: the edge-IP store is empty — using all 51 verified pairs directly (no store gate)")
        check("(B) WIRING: the edge pick + the ladder's edge coverage both use the empty-store rule",
            psiphon.contains("EdgeEmptyStorePure.edgePairs(verifiedPairsAll, edgeIps)") &&
                psiphon.contains("EdgeEmptyStorePure.edgePairs(pairsNow, edgeIps)") &&
                psiphon.contains("EdgeEmptyStorePure.emptyStoreLogLine(verifiedPairsAll.size)") &&
                psiphon.contains("if (EdgeEmptyStorePure.storeGateApplies(edgeIps))") &&
                !psiphon.contains("PsiphonConfigPure.edgeScopedPairs(verifiedPairsAll, edgeIps)") &&
                !psiphon.contains("PsiphonConfigPure.edgeScopedPairs(pairsNow, edgeIps)"))

        // ---------- (C) the bounded last-resort dial ----------
        check("(C) one attempt only, 10 s budget (the v1.36-kept unverified-tier budget)",
            LastResortDialPure.MAX_ATTEMPTS == 1 &&
                LastResortDialPure.budgetMs() == 10_000L &&
                LastResortDialPure.budgetMs() == CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS &&
                fastPath.contains("v1.37: the constant is the bound for the ONE") &&
                fastPath.contains("last-resort dial"))
        check("(C) a 0-pair dial takes the last resort — pinned always, tier only when the ladder designated it",
            LastResortDialPure.shouldLastResort(0, tierMode = false, ladderLastResort = false) &&
                LastResortDialPure.shouldLastResort(0, tierMode = true, ladderLastResort = true) &&
                !LastResortDialPure.shouldLastResort(0, tierMode = true, ladderLastResort = false) &&
                !LastResortDialPure.shouldLastResort(3, tierMode = false, ladderLastResort = false) &&
                !LastResortDialPure.shouldLastResort(1, tierMode = true, ladderLastResort = true))
        val fullPlan = CdnFastPathPure.autoTierPlan(
            mapOf(AK to 5, FA to 3, BU to 1, ED to 12, ALL to 12), edgeCovered = true, allFrontedAddsEntries = true)
        check("(C) the ladder's last resort is the FIRST plan step, once, and only when NO tier is dialable",
            LastResortDialPure.ladderLastResortStep(fullPlan, emptyList()) == fullPlan.first() &&
                LastResortDialPure.ladderLastResortStep(fullPlan, fullPlan) == null &&
                LastResortDialPure.ladderLastResortStep(fullPlan, listOf(fullPlan.first())) == null &&
                LastResortDialPure.ladderLastResortStep(emptyList(), emptyList()) == null)
        check("(C) the dial budget clamps to 10 s for a last-resort dial only (12 s tier budgets + direct-over-WARP untouched)",
            LastResortDialPure.dialBudgetMs(260_000L, lastResort = true) == 10_000L &&
                LastResortDialPure.dialBudgetMs(12_000L, lastResort = true) == 10_000L &&
                LastResortDialPure.dialBudgetMs(10_000L, lastResort = true) == 10_000L &&
                LastResortDialPure.dialBudgetMs(260_000L, lastResort = false) == 260_000L &&
                LastResortDialPure.dialBudgetMs(12_000L, lastResort = false) == 12_000L &&
                CdnFastPathPure.tierBudgetMs(AK) == 12_000L)
        check("(C) the message is Persian, names the provider, and says it is a last resort with the 10 s bound",
            LastResortDialPure.lastResortMessageFa("Akamai") ==
                "برای Akamai هیچ IP لبهٔ تأییدشده‌ای نیست — یک تلاش آخر با DNS معمولی (۱۰ ثانیه) انجام می‌شود" &&
                LastResortDialPure.lastResortMessageFa("Bunny").contains("Bunny") &&
                LastResortDialPure.lastResortMessageFa("Akamai").contains("تلاش آخر") &&
                LastResortDialPure.logLine("Akamai") ==
                    "Psiphon: NO verified (IP, SNI) pairs for this dial — LAST-RESORT dial of Akamai on library DNS (one attempt, 10 s budget; the preresolved map is EMPTY)" &&
                LastResortDialPure.logLine("Fastly").contains("LAST-RESORT dial of Fastly"))
        check("(C) WIRING: the pinned 0-pair branch dials the last resort (tier backstop still fails fast), and the wait is clamped to the bound (UPDATED for v1.38: the branch is PinnedLastResortPure.zeroPairAction — v1.37's `tierMode && !lastResort` fired for EVERY pinned 0-pair dial because the pinned path wires tierMode=true, so the last-resort dial never ran)",
            psiphon.contains("lastResort: Boolean = false,") &&
                psiphon.contains("pinned: Boolean = false,") &&
                psiphon.contains("PinnedLastResortPure.zeroPairAction(tierMode, lastResort, pinned) == PinnedLastResortPure.ZeroPairAction.FAIL_FAST") &&
                psiphon.contains("LastResortDialPure.logLine(display)") &&
                psiphon.contains("LastResortDialPure.lastResortMessageFa(display)") &&
                psiphon.contains("lastResortDial = true") &&
                psiphon.contains("val dialBudgetMs = LastResortDialPure.dialBudgetMs(budgetMs, lastResortDial)") &&
                psiphon.contains("log(PsiphonMethodsPure.timeoutLine(dialBudgetMs / 1000, lastProgress(ctx)))") &&
                psiphon.contains("NOT dialling \$display") &&
                psiphon.indexOf("NOT dialling \$display") < psiphon.indexOf("PsiphonConfig.buildConfigJson("))
        check("(C) WIRING: the ladder dials its first plan step ONCE as the last resort when no tier is dialable, then fails with the same clear message",
            psiphon.contains("LastResortDialPure.ladderLastResortStep(plan, dialable)") &&
                psiphon.contains("skipPairVerify = true, tierMode = true, lastResort = true)") &&
                psiphon.contains("ZeroPairFailFastPure.autoMessageFa()") &&
                psiphon.contains("no tier has a verified (IP, SNI) pair and the last-resort dial did not connect") &&
                psiphon.contains("ZeroPairFailFastPure.dialableSteps(plan, coveredByTier)"))

        // ---------- (D) DoH observability + wiring ----------
        check("(D) the traced resolve tries cloudflare first, then google, and records every attempt",
            DohTracePure.resolveHostTraced("a1065.na.akamai.net") { url ->
                if (url.contains("cloudflare-dns.com")) googleJson else null
            }.let { it.answers == listOf("23.212.248.1", "23.212.248.2") && it.attempts.size == 1 && it.attempts[0].answered } &&
                DohTracePure.resolveHostTraced("x.example") { url ->
                    if (url.contains("dns.google")) """{"Status":0,"Answer":[{"name":"x","type":1,"TTL":30,"data":"1.2.3.4"}]}""" else null
                }.let { it.answers == listOf("1.2.3.4") && it.attempts.size == 2 && !it.attempts[0].answered && it.attempts[1].answered })
        check("(D) a fetch failure is traced as fetchFailed (not as an empty answer), and both endpoints failing traces both",
            DohTracePure.resolveHostTraced("x.example") { null }.let {
                it.answers.isEmpty() && it.attempts.size == 2 && it.attempts.all { a -> a.fetchFailed } } &&
                DohTracePure.resolveHostTraced("x.example") { throw RuntimeException("boom") }.let {
                    it.answers.isEmpty() && it.attempts.size == 2 && it.attempts.all { a -> a.fetchFailed } } &&
                DohTracePure.resolveHostTraced("x.example") { """{"Status":0}""" }.let {
                    it.answers.isEmpty() && it.attempts.size == 2 && it.attempts.none { a -> a.fetchFailed } })
        check("(D) an invalid hostname fetches nothing (no attempts) — same rule as DohPure.resolveHost",
            DohTracePure.resolveHostTraced("not a host!!") { "{}" }.let { it.answers.isEmpty() && it.attempts.isEmpty() } &&
                DohTracePure.resolveHostTraced("") { "{}" }.let { it.answers.isEmpty() && it.attempts.isEmpty() })
        check("(D) the attempt log line names the endpoint, the host, the answers or the failure reason",
            DohTracePure.attemptLogLine("a1065.na.akamai.net",
                DohTracePure.DohAttempt("https://cloudflare-dns.com/dns-query", listOf("23.212.248.1", "23.212.248.2"), fetchFailed = false)) ==
                "Psiphon DoH: cloudflare-dns.com a1065.na.akamai.net -> 2 A answers (23.212.248.1, 23.212.248.2)" &&
                DohTracePure.attemptLogLine("x.example",
                    DohTracePure.DohAttempt("https://dns.google/resolve", emptyList(), fetchFailed = true)) ==
                    "Psiphon DoH: dns.google x.example -> no answer (fetch failed)" &&
                DohTracePure.attemptLogLine("x.example",
                    DohTracePure.DohAttempt("https://dns.google/resolve", emptyList(), fetchFailed = false)) ==
                    "Psiphon DoH: dns.google x.example -> no A answers" &&
                DohTracePure.cooldownLogLine("k.sni.global.fastly.net") ==
                    "Psiphon DoH: skipped for k.sni.global.fastly.net — blocked cooldown (both endpoints failed <60 s ago)")
        check("(D) the fallback log line names the resolver and the answers (never just the IPs)",
            DohTracePure.fallbackLogLine("a1679.dscna.akamai.net", "direct DNS", listOf("23.44.201.143", "23.44.201.142")) ==
                "Psiphon DNS: a1679.dscna.akamai.net via direct DNS -> 2 IPs (23.44.201.143, 23.44.201.142)" &&
                DohTracePure.fallbackLogLine("a1679.dscna.akamai.net", "system resolver", listOf("23.44.201.143")) ==
                    "Psiphon DNS: a1679.dscna.akamai.net via system resolver -> 1 IPs (23.44.201.143)" &&
                DohTracePure.fallbackLogLine("a1679.dscna.akamai.net", "direct DNS", emptyList()) ==
                    "Psiphon DNS: a1679.dscna.akamai.net -> no answer (DoH + direct DNS + system resolver)")
        check("(D) WIRING: resolveOneHostDoh traces + logs every attempt (incl. the cooldown skip); resolveOneHost logs the fallback source",
            scanner.contains("fun resolveOneHostDoh(host: String, log: ((String) -> Unit)? = null): List<String>") &&
                scanner.contains("DohTracePure.resolveHostTraced(host) { url -> dohGet(url) }") &&
                scanner.contains("DohTracePure.attemptLogLine(host, attempt)") &&
                scanner.contains("DohTracePure.cooldownLogLine(host)") &&
                scanner.contains("private fun resolveOneHost(host: String, log: ((String) -> Unit)? = null): List<String>") &&
                scanner.contains("DohTracePure.fallbackLogLine(host, \"direct DNS\", ips)") &&
                scanner.contains("DohTracePure.fallbackLogLine(host, \"system resolver\", system)"))
        check("(D) WIRING: DoH is invoked with logging on the pair-verify, top-up and scan-DNS (pre-resolve) paths (UPDATED for v1.38: the pair-verify + top-up resolve through resolveHostsParallel — the dial SNIs resolve in parallel, and the log still rides along through resolveOneHost(h, log) inside it, DoH first)",
            scanner.split("resolveHostsParallel(snisToResolve, log)").size - 1 >= 2 &&
                scanner.contains("resolveOneHost(h, log)") &&
                scanner.contains("val ips = resolveOneHost(host, log)") &&
                scanner.contains("resolveOneHostDoh(host, log)"))
        check("(D) the mKXh gap is closed: the pre-resolve's real Akamai IPs now carry their resolver in the log",
            // 18:39:44 "a1679.dscna.akamai.net -> 23.44.201.143,
            // 23.44.201.142" had no resolver attached. With the
            // trace, the line before it says either "Psiphon DoH:
            // cloudflare-dns.com … -> 2 A answers (…)" or
            // "Psiphon DNS: … via direct DNS -> 2 IPs (…)" — the
            // next log answers which one.
            DohTracePure.attemptLogLine("a1679.dscna.akamai.net",
                DohTracePure.DohAttempt("https://cloudflare-dns.com/dns-query",
                    listOf("23.44.201.143", "23.44.201.142"), fetchFailed = false)).contains("23.44.201.143") &&
                scanner.contains("Psiphon pre-resolve: \$host -> \${ips.joinToString(\", \")}"))

        // ---------- (E) the fresh-install path ----------
        check("(E) the verify's candidates are the stored IPs PLUS the DNS extras — empty only when BOTH are empty (no early return on an empty store)",
            FreshInstallPure.verifyCandidates(emptyList(), listOf("23.44.201.143", "23.44.201.142")) ==
                listOf("23.44.201.143", "23.44.201.142") &&
                FreshInstallPure.verifyCandidates(listOf("151.101.1.55"), listOf("23.44.201.143")) ==
                    listOf("151.101.1.55", "23.44.201.143") &&
                FreshInstallPure.verifyCandidates(listOf("151.101.1.55"), listOf("151.101.1.55")) == listOf("151.101.1.55") &&
                FreshInstallPure.verifyCandidates(emptyList(), emptyList()).isEmpty())
        check("(E) the tap outcome: pairs → dial with them; none → ONE bounded last-resort dial; fail-fast only when the last resort is disabled",
            FreshInstallPure.tapOutcome(16) == FreshInstallPure.TapOutcome.DIAL_WITH_PAIRS &&
                FreshInstallPure.tapOutcome(1) == FreshInstallPure.TapOutcome.DIAL_WITH_PAIRS &&
                FreshInstallPure.tapOutcome(0) == FreshInstallPure.TapOutcome.DIAL_LAST_RESORT &&
                FreshInstallPure.tapOutcome(0, lastResortEnabled = false) == FreshInstallPure.TapOutcome.FAIL_FAST &&
                FreshInstallPure.tapOutcome(5, lastResortEnabled = false) == FreshInstallPure.TapOutcome.DIAL_WITH_PAIRS)
        check("(E) END-TO-END, fresh install, DoH answers: empty stores + DoH-verified pairs → the CDN tap proceeds (was: fail-fast on every provider)",
            // Fresh install: no stored edge IPs, no scan history.
            // The dial SNIs resolve over DoH (the 18:39:44
            // pre-resolve answers), the TLS verify files pairs,
            // the edge gate is skipped (empty store), the tap
            // dials with the pairs — not fail-fast.
            run {
                val stored = emptyList<String>()
                val dohAnswers = DohTracePure.resolveHostTraced("a1679.dscna.akamai.net") { url ->
                    if (url.contains("cloudflare-dns.com")) googleJson else null
                }.answers
                val candidates = FreshInstallPure.verifyCandidates(stored, dohAnswers)
                val verifiedPairs = candidates.size // each candidate TLS-verifies in this model
                val edgePairs = EdgeEmptyStorePure.edgePairs(
                    candidates.map { pair(it, "a1679.dscna.akamai.net") }, emptyList())
                candidates.isNotEmpty() && verifiedPairs > 0 && edgePairs.size == verifiedPairs &&
                    FreshInstallPure.tapOutcome(verifiedPairs) == FreshInstallPure.TapOutcome.DIAL_WITH_PAIRS
            })
        check("(E) END-TO-END, fresh install, DNS dead too: empty stores + no answers → ONE bounded last-resort dial (was: 0 s fail-fast)",
            run {
                val stored = emptyList<String>()
                val dohAnswers = DohTracePure.resolveHostTraced("a1679.dscna.akamai.net") { null }.answers
                val candidates = FreshInstallPure.verifyCandidates(stored, dohAnswers)
                val verifiedPairs = 0 // no candidates to verify
                candidates.isEmpty() && verifiedPairs == 0 &&
                    FreshInstallPure.tapOutcome(verifiedPairs) == FreshInstallPure.TapOutcome.DIAL_LAST_RESORT &&
                    LastResortDialPure.budgetMs() == 10_000L && LastResortDialPure.MAX_ATTEMPTS == 1
            })
        check("(E) END-TO-END, the mKXh Akamai taps: empty store + DoH answers → pairs → the tap dials Akamai (was: fail-fast in 0 s)",
            run {
                // 18:39:51/18:40:02: "no stored edge IPs to verify
                // — the dial has no preresolved map", "NOT dialling
                // Akamai". With v1.37 the same tap resolves the
                // Akamai dial SNI over DoH, verifies the answers,
                // and dials.
                val stored = emptyList<String>()
                val doh = DohTracePure.resolveHostTraced("a1679.dscna.akamai.net") { url ->
                    if (url.contains("cloudflare-dns.com")) googleJson else null
                }
                val candidates = FreshInstallPure.verifyCandidates(stored, doh.answers)
                candidates == listOf("23.212.248.1", "23.212.248.2") &&
                    FreshInstallPure.tapOutcome(candidates.size) == FreshInstallPure.TapOutcome.DIAL_WITH_PAIRS
            })
        check("(E) WIRING: verifyDialPairs resolves the dial SNIs over DNS (DoH first) as its only candidates on an empty store — the return fires only when both are empty",
            scanner.contains("Psiphon pair verify: no stored edge IPs — the dial SNIs resolve over DNS (DoH first) as the only candidates") &&
                scanner.contains("Psiphon pair verify: no stored edge IPs and no DNS answers — the dial has no preresolved map") &&
                !scanner.contains("Psiphon pair verify: no stored edge IPs to verify — the dial has no preresolved map"))

        // ---------- (W) kept: v1.34 + v1.35 + v1.36 ----------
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
        check("(W) v1.36 is kept: DoH discovery (endpoints, ~3 s, 60 s cooldown), 0-pair ladder skip, per-IP demotion",
            v136.contains("object DohPure") && v136.contains("object ZeroPairFailFastPure") &&
                DohPure.DOH_TIMEOUT_MS == 3_000 && DohPure.DOH_BLOCKED_COOLDOWN_MS == 60_000L &&
                DohPure.ENDPOINTS == listOf("https://cloudflare-dns.com/dns-query", "https://dns.google/resolve") &&
                ZeroPairFailFastPure.dialableSteps(fullPlan, mapOf(AK to true, FA to false, BU to true, ED to true, ALL to true))
                    .map { it.tier } == listOf(AK, BU, ED, ALL) &&
                PairDemotionPure.DEMOTE_WINDOW_MS == 10L * 60 * 1000)

        // ---------- (v) version ----------
        check("(v) manifest 1.40 / 41 (UPDATED for v1.40)", manifest.contains("android:versionCode=\"43\"") && manifest.contains("android:versionName=\"1.42\""))
        check("(v) About fallback 1.40 (UPDATED for v1.40)", home.contains("?: \"1.42\"") && home.contains("} catch (_: Exception) { \"1.42\" }"))
        check("(v) build.sh 1.40 header + paths, SAME v1.34 key (installs over v1.36, no new key) (UPDATED for v1.40)",
            buildSh.contains("v1.42, code 43") && buildSh.contains("VER=1.42") && buildSh.contains("/workspace/work/freenet-142/out") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("SKIP_DEBUG:-1") &&
                buildSh.contains("da2f011bb177526e4ae5f606fbc4c95302d03474c750c1166c31e9b7ab09d1a5"))

        println("== TestV137Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
