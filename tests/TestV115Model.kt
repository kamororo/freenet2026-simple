package com.renamer

import java.io.File

/** فری‌نت ساده — v1.15 CONNECTION MODEL + PSIPHON AUTO-METHOD + CDN ROWS pins (TestV115Model).
 *
 * Pure JVM, no Android: HomeExitLabelPure + PsiphonMethodsPure +
 * PsiphonOptionsPure (+ CdnPools) compile for real and run;
 * everything Android-bound (SimpleConnect, PsiphonConnect,
 * PsiphonConfig, PsiphonVpnService, VpnConfigBuilder, the
 * activity) is pinned by exact anchors in the live tree, the
 * FreeNet-suite way. No network use. Expect 0 FAIL.
 *
 * What it pins:
 *  - the connected-exit label (HomeExitLabelPure, runs for real);
 *  - the "auto" Psiphon method (meta-method, first menu option):
 *    METHOD_AUTO, ALL_METHODS still exactly three, the auto-first
 *    menu order, sanitizeMethodOrAuto, the 20 s auto-test budget
 *    and [direct, cdn] order, optionsForMethod("auto") = the
 *    direct + cdn union (the 11/11/1 partition — v1.16
 *    removed the clean-IP-providers key, 24 → 23 keys);
 *  - the auto-method connect: first verified winner via
 *    connectAutoMethod, the override threading (config build →
 *    service Intent → service dial), the stored pick never
 *    rewritten;
 *  - the derived clean-IP providers (cleanIpProvidersSummary,
 *    runs for real);
 *  - the five CDN rows: every OPTIONS_CDN key (normalized) is in
 *    knownOptionKeys (so opening Psiphon settings logs ZERO
 *    "Unknown Psiphon option key" lines) and has a renderer;
 *  - the WARP SOCKS port (10809, never Psiphon's 10808) at the
 *    config build + every probe fallback;
 *  - the method-aware first run (the explicit pick overrides the
 *    first-run flow; the scan + race run ONLY for خودکار);
 *  - the WARP-first race + the early-exit suppression when an
 *    exit is picked.
 */
object TestV115Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src")
        ?: error("run with -Djvm.src=<tree>")

    private fun read(rel: String): String = File(src(), rel).readText()

    /** The Activity's normalizePsiphonOptionKey, replicated exactly:
     *  lowercase, strip underscores, strip the "psiphon" prefix. */
    private fun normalize(key: String): String =
        key.lowercase().replace("_", "").removePrefix("psiphon")

    @JvmStatic
    fun main(args: Array<String>) {
        // ---------- 1. connected-exit label (runs for real) ----------
        check("disconnected: the label is the pick (عادی)",
            HomeExitLabelPure.label(false, "normal", "", "", "عادی") == "عادی")
        check("disconnected: the label is the pick (country)",
            HomeExitLabelPure.label(false, "US", "", "", "🇺🇸 United States") == "🇺🇸 United States")
        check("connected, pick auto: «به‌صورت خودکار به {flag} {country} متصل شد»",
            HomeExitLabelPure.label(true, "auto", "🇺🇸", "United States", "خودکار") ==
                "به‌صورت خودکار به 🇺🇸 United States متصل شد")
        // v1.16 (item 1, REFINED rule): a picked exit shows
        // JUST the country name — no «به … متصل شد». The
        // sentence is ONLY for the auto pick.
        check("connected, pick country: just «{flag} {country}» (v1.16 refined rule)",
            HomeExitLabelPure.label(true, "US", "🇺🇸", "United States", "🇺🇸 United States") ==
                "🇺🇸 United States")
        check("connected, pick normal (plain WARP): just «{flag} {country}» (عادی → ایران, v1.16 refined rule)",
            HomeExitLabelPure.label(true, "normal", "🇮🇷", "Iran", "عادی") ==
                "🇮🇷 Iran")
        check("connected but no stamp yet: falls back to the pick label",
            HomeExitLabelPure.label(true, "auto", "", "", "خودکار") == "خودکار")
        check("connected, stamp without flag: no double space",
            HomeExitLabelPure.label(true, "auto", "", "United States", "خودکار") ==
                "به‌صورت خودکار به United States متصل شد")

        // ---------- 2. the "auto" Psiphon method ----------
        check("METHOD_AUTO is \"auto\"; ALL_METHODS is still exactly direct/cdn/conduit",
            PsiphonMethodsPure.METHOD_AUTO == "auto" &&
                PsiphonMethodsPure.ALL_METHODS ==
                listOf("direct", "cdn", "conduit"))
        check("the menu order is auto FIRST, then the three concrete methods",
            PsiphonMethodsPure.ALL_METHODS_WITH_AUTO ==
                listOf("auto", "direct", "cdn", "conduit"))
        check("sanitizeMethodOrAuto keeps auto + the three, unknown → direct",
            PsiphonMethodsPure.sanitizeMethodOrAuto("auto") == "auto" &&
                PsiphonMethodsPure.sanitizeMethodOrAuto("cdn") == "cdn" &&
                PsiphonMethodsPure.sanitizeMethodOrAuto("bogus") == "direct" &&
                PsiphonMethodsPure.sanitizeMethodOrAuto("") == "direct")
        check("sanitizeMethod (concrete only) still rewrites auto → direct — auto never reaches the config builder",
            PsiphonMethodsPure.sanitizeMethod("auto") == "direct")
        check("auto-test budget is 20 s per method, order is [direct, cdn]",
            PsiphonMethodsPure.AUTO_METHOD_BUDGET_MS == 20_000L &&
                PsiphonMethodsPure.AUTO_METHOD_ORDER == listOf("direct", "cdn"))
        check("optionsForMethod(\"auto\") is the direct + cdn display union",
            PsiphonMethodsPure.optionsForMethod("auto") ==
                PsiphonMethodsPure.OPTIONS_DIRECT + PsiphonMethodsPure.OPTIONS_CDN)
        check("the 8/13/0 partition over the three concrete methods (UPDATED for v1.39: the CDN-protocol + TLS-profile keys join cdn, 19 → 21 keys; v1.19: server-affinity, country-benchmark, pairing-link + the dual egress row removed, 23 → 19 keys)",
            PsiphonMethodsPure.OPTIONS_DIRECT.size == 8 &&
                PsiphonMethodsPure.OPTIONS_CDN.size == 13 &&
                PsiphonMethodsPure.OPTIONS_CONDUIT.size == 0 &&
                (PsiphonMethodsPure.OPTIONS_DIRECT + PsiphonMethodsPure.OPTIONS_CDN +
                    PsiphonMethodsPure.OPTIONS_CONDUIT).toSet().size == 21)

        // ---------- 3. derived clean-IP providers (v1.19: DELETED, audit BUG-56) ----------
        check("cleanIpProvidersSummary is gone (deleted v1.19, audit BUG-56)",
            !read("src/com/renamer/PsiphonOptionsPure.kt").contains("fun cleanIpProvidersSummary"))

        // ---------- 4. the CDN rows (source pins) ----------
        // v1.16: four CDN rows remain (the fifth,
        // cleanipproviders, was deleted at the user's order).
        val home = read("src/com/renamer/SimpleHomeActivity.kt")
        val psiphonPage = home.substringAfter("private fun showPsiphonSettings()")
            .substringBefore("private fun showTextInput")
        // Every OPTIONS_CDN key (normalized) must be in
        // knownOptionKeys — otherwise the page logs "Unknown
        // Psiphon option key" and never renders it (the v1.14
        // bug: five keys were missing). The key list is parsed
        // from the live PsiphonMethodsPure source (symbolic
        // PREF_* constants, resolved to their literals in
        // PsiphonOptionsPure), not hardcoded, so a future key
        // without a row fails this pin.
        val methodsSrc = read("src/com/renamer/PsiphonMethodsPure.kt")
        val cdnBlock = methodsSrc.substringAfter("val OPTIONS_CDN: List<String> = listOf(")
            .substringBefore(")")
        val cdnConsts = Regex("PsiphonOptionsPure\\.(PREF_[A-Z0-9_]+)").findAll(cdnBlock)
            .map { it.groupValues[1] }.toList()
        val pureSrc = read("src/com/renamer/PsiphonOptionsPure.kt")
        val cdnKeys = cdnConsts.map { c ->
            Regex("const val $c = \"([^\"]+)\"").find(pureSrc)?.groupValues?.get(1)
                ?: error("no literal for $c in PsiphonOptionsPure")
        }
        val knownBlock = psiphonPage.substringAfter("val knownOptionKeys = setOf(")
            .substringBefore(")")
        check("OPTIONS_CDN parses to 13 symbolic keys from the live source (UPDATED for v1.39: + CDN-protocol + TLS-profile)",
            cdnConsts.size == 13 && cdnKeys.size == 13)
        check("EVERY OPTIONS_CDN key (normalized) is in knownOptionKeys — zero unknown-key lines possible",
            cdnKeys.all { normalize(it) in knownBlock })
        // v1.16 (item 10): the fifth v1.14-dead key,
        // cleanipproviders, is GONE — row + popup deleted at
        // the user's order — so the four remaining dead keys
        // are the ones pinned here; TestV116 pins the removal.
        check("the four remaining v1.14-dead keys are in knownOptionKeys by name",
            listOf("cdnedgeakamai", "cdnedgefastly", "cdnedgebunny", "bunnysni")
                .all { it in knownBlock })
        check("all four dead keys have a renderer (optRow)",
            psiphonPage.contains("optRow(\"cdnedgeakamai\"") &&
                psiphonPage.contains("optRow(\"cdnedgefastly\"") &&
                psiphonPage.contains("optRow(\"cdnedgebunny\"") &&
                psiphonPage.contains("optRow(\"bunnysni\""))
        check("edge rows open the per-provider IP editor (UPDATED for v1.39, H — the v1.15 read-only info dialogs are gone; the editor still offers a view-list action)",
            psiphonPage.contains("showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_AKAMAI, \"Akamai\")") &&
                psiphonPage.contains("showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_FASTLY, \"Fastly\")") &&
                psiphonPage.contains("showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_BUNNY, \"Bunny\")") &&
                home.contains("private fun showCdnIpEditor(") &&
                home.contains("CdnEditorPure.editIps") &&
                home.contains("CdnEditorPure.EditOp.Reset"))
        check("Bunny SNI is editable text (validated like the other SNIs) — UPDATED for v1.44 (bug 4): the editor write marks it user-entered via setSniFromUser",
            psiphonPage.contains("PsiphonOptions.bunnySni(ctx)") &&
                psiphonPage.contains("PsiphonOptions.setSniFromUser(ctx, PsiphonMethodsPure.CDN_BUNNY, v)"))
        // v1.16 (item 10): the clean-IP-providers row is
        // DELETED at the user's order; v1.19 (audit BUG-56)
        // deletes the derived function too.
        check("clean-IP providers row is gone (deleted v1.16) and the derived function is gone (deleted v1.19)",
            !psiphonPage.contains("optRow(\"cleanipproviders\"") &&
                !read("src/com/renamer/PsiphonOptions.kt").contains("fun cleanIpProviders(ctx: Context)"))
        check("the Psiphon method picker offers اتصال خودکار FIRST",
            psiphonPage.contains("L(\"اتصال خودکار\", \"Auto connect\")") &&
                psiphonPage.contains("PsiphonMethodsPure.METHOD_AUTO, PsiphonMethodsPure.METHOD_DIRECT"))
        check("psiphonSummary shows «اتصال خودکار» for auto",
            home.substringAfter("private fun psiphonSummary")
                .substringBefore("// ---------- themed dialogs ----------")
                .contains("PsiphonMethodsPure.METHOD_AUTO -> L(\"اتصال خودکار\", \"Auto connect\")"))

        // ---------- 5. the auto-method connect (source pins) ----------
        val connect = read("src/com/renamer/PsiphonConnect.kt")
        // UPDATED for v1.43 (audit §5): a stored "auto" pick (method auto,
        // or cdn + provider auto) runs the ONE fixed ladder — still never
        // a single concrete dial.
        check("connect() resolves a stored \"auto\" pick to the auto ladder, never to a concrete dial (UPDATED for v1.43)",
            connect.contains("if (methodOverride == null && PsiphonEntryPure.usesLadder(storedMethod, storedProvider))") &&
                connect.contains("return connectAutoLadder(ctx, log, region, \"psiphon-auto\", AutoLadderPure.PSIPHON_AUTO_CAP_MS)"))
        // v1.19 (audit BUG-20): the 20 s cap is GONE — each
        // attempt gets the candidate method's own timeout
        // (45/60 s) + watchdog grace, and a cap-kill is logged
        // distinctly from a dial failure.
        check("connectAutoMethod tries direct then cdn with the method's own timeout, first verified winner wins",
            connect.contains("fun connectAutoMethod(") &&
                connect.contains("val order = PsiphonWarpGatePure.autoMethodOrder(hasWarpRecord)") && connect.contains("for (candidate in order) {") && /* UPDATED for v1.30: direct only with a WARP record */
                connect.contains("PsiphonMethodsPure.methodTimeoutSeconds(candidate)") &&
                !connect.contains("minOf(PsiphonMethodsPure.AUTO_METHOD_BUDGET_MS, budgetMs)") &&
                connect.contains("val ok = try {\n                connectOneMethod(ctx, log, attemptBudget, exitOverride, candidate)"))
        check("the stored pick is never rewritten by the auto test (override rides the attempt only)",
            connect.contains("fun connectOneMethod(") &&
                connect.contains("methodOverride: String? = null") &&
                !connect.contains("setPsiphonMethod(ctx, candidate)"))
        check("the override threads: config build → service Intent → service dial",
            // UPDATED for v1.23 (not a failure — buildConfigJson
            // gained the optional verifiedPairs + dialEntries
            // params after targetServerEntry; the override
            // threading is unchanged).
            // UPDATED for v1.27 (item 6): + providerOverride (the
            // CDN auto ladder's tier); the method override threading
            // is unchanged.
            // UPDATED for v1.28 (item 14): + egressOverride (the dial's
            // exit after the no-server fallback); the method override
            // threading is unchanged.
            // UPDATED for v1.45 (not a failure — buildConfigJson
            // gained the optional noSniPin param after
            // targetServerEntry (MahsaNG-mode); the override
            // threading is unchanged).
            read("src/com/renamer/PsiphonConfig.kt").contains("fun buildConfigJson(ctx: Context, upstreamProxyUrl: String, methodOverride: String? = null, targetServerEntry: String = \"\", noSniPin: Boolean = false, verifiedPairs: List<PsiphonConfigPure.VerifiedSniPair> = emptyList(), dialEntries: List<String> = emptyList(), providerOverride: String? = null, egressOverride: String? = null)") &&
                connect.contains("putExtra(\"method_override\", methodOverride)") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("intent.getStringExtra(\"method_override\")") &&
                read("src/com/renamer/PsiphonVpnService.kt").contains("val method = methodOverride ?: PsiphonOptions.psiphonMethod(this)"))

        // ---------- 6. the WARP SOCKS port (source pins) ----------
        val builder = read("src/com/renamer/VpnConfigBuilder.kt")
        // v1.19 (audit BUG-15): the collision range is
        // 10807..10809 — 10809 collides with Psiphon SOCKS at
        // local=10809 and with Psiphon HTTP (local+2) at
        // local=10807; the old 10808..10810 was off by one.
        check("WARP binds 10809 (11808 only if Psiphon's port sits in 10807..10809), never 10808",
            builder.contains("const val WARP_LOCAL_SOCKS_PORT = 10809") &&
                builder.contains("const val WARP_LOCAL_SOCKS_PORT_ALT = 11808") &&
                builder.contains("if (psiphonPort in 10807..10809) WARP_LOCAL_SOCKS_PORT_ALT else WARP_LOCAL_SOCKS_PORT"))
        check("both WARP config builds carry the override (aether + link)",
            builder.contains("socksPortOverride: Int? = null") &&
                builder.contains("inboundSocksPort: Int? = null"))
        val simple = read("src/com/renamer/SimpleConnect.kt")
        check("SimpleConnect passes the WARP port at BOTH config-build sites",
            simple.contains("inboundSocksPort = VpnConfigBuilder.warpLocalSocksPort(ctx)") &&
                simple.contains("socksPortOverride = VpnConfigBuilder.warpLocalSocksPort(ctx)"))
        check("ZERO old 10808 fallbacks left in SimpleConnect (all probe sites use the WARP port; v1.16 adds a 6th call site — the WARP connect-summary thread)",
            !simple.contains("VpnConfigBuilder.socksPort(ctx)") &&
                Regex("warpLocalSocksPort\\(ctx\\)").findAll(simple).count() == 7 /* UPDATED for v1.43: + the global-auto WARP summary thread (startWarpSummary) */)
        check("GeoFlag measures egress through the LIVE session port, WARP port as fallback",
            read("src/com/renamer/GeoFlag.kt").contains("VpnClientService.sessionSocksPort.takeIf { it > 0 }") &&
                read("src/com/renamer/GeoFlag.kt").contains("VpnConfigBuilder.warpLocalSocksPort(ctx)"))

        // ---------- 7. method-aware first run (source pins) ----------
        check("connectHome: the first-run flow runs ONLY for auto; an explicit pick goes direct",
            simple.contains("if (plan.kind == HomePlanKind.AUTO) return runFirstRunConnect(ctx, onStatus)") &&
                simple.contains("if (isFirstRunSetupDone(ctx)) return connectByHomePlan(ctx, onStatus)"))
        check("connectHome: the explicit-pick path ensures ONLY the WARP identity, then the plan",
            simple.substringAfter("fun connectHome(").substringBefore("fun connectByHomePlan(")
                .contains("if (!ensureWarpExists(ctx, onStatus))") &&
                simple.substringAfter("fun connectHome(").substringBefore("fun connectByHomePlan(")
                .contains("val ok = connectByHomePlan(ctx, onStatus)"))
        check("connectHome: the first-run flag is set only on a successful explicit connect",
            simple.substringAfter("fun connectHome(").substringBefore("fun connectByHomePlan(")
                .contains("setFirstRunSetupDone(ctx, true)"))

        // ---------- 8. WARP-first race + early-exit guard (source pins) ----------
        // UPDATED for v1.43 (S1, B9): no race any more. With no exit,
        // WARP first and the first verified win stops; with an exit,
        // plain WARP is never tried (the chain carries the exit).
        check("global auto: WARP first, first verified win stops (UPDATED for v1.43, S1)",
            simple.contains("if (GlobalAutoPure.stopAfterWarp(warpOk)) {") && GlobalAutoPure.stopAfterWarp(true))
        check("global auto with an exit never tries plain WARP (UPDATED for v1.43, B9)",
            simple.contains("if (entry == GlobalAutoPure.Entry.B_WARP_THEN_LADDER && warpReady) {") &&
                !GlobalAutoPure.mayAdoptPlainWarp("US") && GlobalAutoPure.mayAdoptPlainWarp(""))

        println("== TestV115Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
