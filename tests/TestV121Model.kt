package com.renamer

import java.io.File

/** فری‌نت ساده — v1.21 MODEL pins (TestV121Model).
 *
 * Pure JVM, no Android: the new v1.21 pures compile for real
 * and run; everything Android-bound (PsiphonConnect, the
 * :psiphon service, the home activity) is pinned by exact
 * anchors in the live tree, the FreeNet-suite way. No network
 * use. Expect 0 FAIL.
 *
 * What it pins (the user's words, 2026-12-06 ~13:19:
 * «وارپ اوکی شده / اما مشکل اصلی الان چیز دیگست / وقتی روش
 * اتصال رو سایفون انتخاب میکنم فقط با وارپ و سایفون وصل میشه /
 * حتی رفتم توی ستینگ و روش اتصال سایفون رو گذاشتم روی cdn
 * fronting و از روش های سایفون اکامای و فستلی و بانی رو تست
 * کردم بازم فقط با وارپ + سایفون وصل شد / این مشکل باید حل
 * بشه ما اون بخش ها رو برای قشنگی نساختیم»):
 *  (a) the dial path is per-method: direct chains through the
 *      WARP leg, cdn / conduit dial DIRECT (blank upstream,
 *      UpstreamProxyURL omitted);
 *  (b) the provider pick is ENFORCED at the entry filter:
 *      fastly dials only Fastly-fronted candidates, akamai
 *      only Akamai, edge/auto free — verified against the real
 *      479-entry bundled asset (10 Akamai-fronted, 3
 *      Fastly-fronted, 1 Bunny-fronted) (UPDATED for v1.39);
 *  (c) bunny is a real pick again (stored, not sanitized to
 *      auto) and the preresolved map is NOT stripped for it —
 *      and since v1.23 the bundled list HAS 1 Bunny-fronted
 *      entry (the live snapshot), so a Bunny pick has 1
 *      dialable candidate;
 *  (d) a specific provider pick with zero working candidates
 *      is a visible failure (the fail-fast condition), never a
 *      silent switch to another provider or the chain;
 *  (e) the method-box labels: direct «وارپ + سایفون», cdn
 *      «سایفون + akamai/bunny/fastly/edge», conduit
 *      «سایفون + conduit» — live from the status file's CDN
 *      part, picked while connecting;
 *  (f) the connect summary names the real dial path (chain vs
 *      direct dial), never a hardcoded chain;
 *  (g) the Android halves implement the same rules (gate,
 *      leg, filter, fail-fast, builders).
 */
object TestV121Model {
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
        val hexLines = File(src(), "assets/server_entries.txt").readLines()
            .filter { it.isNotBlank() }
        val connect = read("src/com/renamer/PsiphonConnect.kt")
        val service = read("src/com/renamer/PsiphonVpnService.kt")
        val config = read("src/com/renamer/PsiphonConfig.kt")
        val scanner = read("src/com/renamer/PsiphonAutoScannerPure.kt")

        // ---------- (a). the dial path is per-method ----------
        check("(a) upstreamForMethod: direct gets the WARP leg, cdn/conduit get a blank upstream",
            PsiphonConfigPure.upstreamForMethod("direct", "127.0.0.1:1819") == "socks5://127.0.0.1:1819" &&
                PsiphonConfigPure.upstreamForMethod("cdn", "127.0.0.1:1819") == "" &&
                PsiphonConfigPure.upstreamForMethod("conduit", "127.0.0.1:1819") == "")
        check("(a) isChainedUpstream pins the leg shape; a blank upstream is a direct dial, not an error",
            PsiphonConfigPure.isChainedUpstream("socks5://127.0.0.1:1819") &&
                PsiphonConfigPure.isDirectDialUpstream("") &&
                !PsiphonConfigPure.isDirectDialUpstream("socks5://127.0.0.1:1819"))
        check("(a) buildConfigJson with a blank upstream OMITS UpstreamProxyURL (direct dial)",
            !PsiphonConfigPure.buildConfigJson("/tmp", upstreamProxyUrl = "").contains("UpstreamProxyURL"))
        check("(a) buildConfigJson with the leg upstream CARRIES UpstreamProxyURL (direct chain)",
            PsiphonConfigPure.buildConfigJson("/tmp", upstreamProxyUrl = "socks5://127.0.0.1:1819")
                .contains("\"UpstreamProxyURL\":\"socks5://127.0.0.1:1819\""))
        check("(a) the Android builders require blank-or-leg AND method-consistent (direct=leg, cdn/conduit=blank)",
            config.contains("upstreamProxyUrl.isBlank() || PsiphonConfigPure.isChainedUpstream(upstreamProxyUrl)") &&
                config.contains("only direct chains"))

        // ---------- (b). provider enforcement on the real asset ----------
        check("(b) bundled asset is 479 lines (UPDATED for v1.39)",
            hexLines.size == 479)
        val frontedIds = hexLines.mapNotNull { line ->
            PsiphonConfigPure.decodeServerEntry(line)
                ?.let { PsiphonConfigPure.frontingProviderIdOfEntryJson(it) }
        }
        // Raw frontingProviderID reads (13 Akamai carry the ID,
        // 10 of them FRONTED-MEEK-capable — the filter below is
        // what the dial sees; 3 Fastly, 1 Bunny).
        // (UPDATED for v1.39: 13/3/1.)
        check("(b) frontingProviderID reads: 13 Akamai, 3 Fastly, 1 Bunny in the bundled asset",
            frontedIds.count { it == "BACEC04E64813F2B" } == 13 &&
                frontedIds.count { it == "089D05B86ACE8D3B" } == 3 &&
                frontedIds.count { it == "6B25149BBD58DBA0" } == 1)
        check("(b) frontingProviderIdFor: akamai/fastly/bunny map to their Psiphon IDs, auto/edge to null (any)",
            PsiphonConfigPure.frontingProviderIdFor("akamai") == "BACEC04E64813F2B" &&
                PsiphonConfigPure.frontingProviderIdFor("fastly") == "089D05B86ACE8D3B" &&
                PsiphonConfigPure.frontingProviderIdFor("bunny") == "6B25149BBD58DBA0" &&
                PsiphonConfigPure.frontingProviderIdFor("auto") == null &&
                PsiphonConfigPure.frontingProviderIdFor("cdnedge") == null)
        check("(b) filterEntriesForDial cdn+akamai keeps exactly the 10 Akamai-fronted entries (UPDATED for v1.39)",
            PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "akamai").size == 10)
        check("(b) filterEntriesForDial cdn+fastly keeps exactly the 3 Fastly-fronted entries (UPDATED for v1.39 — the third is DE, FRONTED-MEEK-QUIC only)",
            PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "fastly").size == 3)
        // v1.23: the bundled asset IS the live list (479
        // entries since v1.39, 1 Bunny-fronted, b-cdn.net, CA)
        // — the Bunny pick dials from the bundle with zero refresh.
        check("(b) filterEntriesForDial cdn+bunny keeps exactly the 1 Bunny-fronted entry on the bundled list",
            PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "bunny").size == 1)
        check("(b) the filter MATCHES a synthetic Bunny-fronted entry (live-list shape: b-cdn.net, US, FRONTED-MEEK)",
            PsiphonConfigPure.filterEntriesForDial(
                listOf(PsiphonRemoteListPure.encodeHexLine(
                    """0 0 0 0 {"capabilities":["FRONTED-MEEK"],"frontingProviderID":"6B25149BBD58DBA0","meekFrontingDomain":"b-cdn.net","region":"US","signature":"dGVzdA=="}"""
                )), "cdn", "bunny").size == 1)
        // UPDATED for v1.23 (not a failure — cdn auto/edge now
        // filter to the 14 FRONTED-MEEK-capable entries, exactly
        // what the library's protocol limit dialled anyway; the
        // other 465 can never win a fronted-meek dial).
        // (UPDATED for v1.39: 12 -> 14 — the 14th is a Fastly DE
        // entry carrying only FRONTED-MEEK-QUIC, which the
        // startsWith rule counts.)
        check("(b) filterEntriesForDial cdn+auto/edge keeps only the 14 FRONTED-MEEK entries (v1.23); non-cdn methods still pass through",
            PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "auto").size == 14 &&
                PsiphonConfigPure.filterEntriesForDial(hexLines, "cdn", "cdnedge").size == 14 &&
                PsiphonConfigPure.filterEntriesForDial(hexLines, "direct", "fastly").size == 479 &&
                PsiphonConfigPure.filterEntriesForDial(hexLines, "conduit", "akamai").size == 479)
        check("(b) dialableCount per provider: akamai 10, fastly 3, bunny 1 (any region) (UPDATED for v1.39)",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "", "akamai") == 10 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "", "fastly") == 3 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "", "bunny") == 1)
        check("(b) dialableRegions per provider: fastly serves DE/JP; akamai serves DE/GB/JP/US (UPDATED for v1.39 — Fastly lost US, gained a QUIC-only DE entry; Akamai gained JP)",
            PsiphonConfigPure.dialableRegions(hexLines, "cdn", "fastly") == setOf("DE", "JP") &&
                PsiphonConfigPure.dialableRegions(hexLines, "cdn", "akamai") == setOf("DE", "GB", "JP", "US"))
        check("(b) a Fastly pick for CA has zero candidates (UPDATED for v1.39 — DE now HAS a Fastly entry, QUIC-only; CA is the zero region)",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "CA", "fastly") == 0 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "DE", "fastly") == 1 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "JP", "fastly") == 2)
        check("(b) the unfiltered 3-arg counts are unchanged (auto still counts the whole fronted set) (UPDATED for v1.39: 12 -> 14, +CA)",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "") == 14 &&
                PsiphonConfigPure.dialableRegions(hexLines, "cdn") == setOf("CA", "DE", "GB", "JP", "US"))

        // ---------- (c). bunny is a real pick again ----------
        check("(c) bunny is stored as a pick, not sanitized to auto",
            PsiphonMethodsPure.sanitizeCdnProvider("bunny") == "bunny" &&
                PsiphonMethodsPure.sanitizeCdnProvider("BUNNY") == "bunny" &&
                "bunny" in PsiphonMethodsPure.ALL_CDN_PROVIDERS)
        check("(c) the v1.19 map-strip is gone: configCidrs for bunny keeps the full map (no emptyMap early return)",
            !scanner.contains("if (p == PsiphonMethodsPure.CDN_BUNNY) return emptyMap()") &&
                PsiphonAutoScannerPure.configCidrs(
                    listOf("23.32.1.2", "151.101.1.1"), emptyList(), "bunny") ==
                    PsiphonAutoScannerPure.configCidrs(
                        listOf("23.32.1.2", "151.101.1.1"), emptyList(), "auto"))

        // ---------- (d). zero candidates for a specific pick = visible failure ----------
        check("(d) a Fastly pick for CA is a zero-candidate fail-fast (dialable 0 + specific provider) (UPDATED for v1.39 — DE has a Fastly entry now)",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "CA", "fastly") == 0)
        // v1.23: the bundled asset IS the live list (479
        // entries since v1.39, 1 Bunny-fronted, b-cdn.net, CA)
        // — the Bunny pick now HAS a candidate in CA; the
        // zero-candidate fail-fast path is exercised by a region
        // with none (DE), and the failure wording names the
        // loaded list, never "Bunny is not a fronting provider".
        check("(d) a Bunny pick has exactly 1 candidate (CA) on the bundled list, and zero in DE (the fail-fast region)",
            PsiphonConfigPure.dialableCount(hexLines, "cdn", "", "bunny") == 1 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "CA", "bunny") == 1 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "US", "bunny") == 0 &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "DE", "bunny") == 0)
        check("(d) auto / edge never take the provider fail-fast path (they fall back to another exit, as before)",
            PsiphonMethodsPure.sanitizeCdnProvider("auto") == "auto" &&
                PsiphonConfigPure.dialableCount(hexLines, "cdn", "", "auto") == 14)
        check("(d) the connect fail-fast names the provider in the log AND in the user-visible reason (no silent switch, no re-chain)",
            connect.contains("lastFailureUserText") &&
                connect.contains("NOT dialling another provider, NOT falling back to the WARP chain") &&
                connect.contains("ارائه‌دهندهٔ Bunny در لیست سرورها هیچ سروری ندارد — دوباره امتحان کن") &&
                connect.contains("ارائه‌دهندهٔ Bunny در لیست سرورها هیچ سروری ندارد و لیست به‌روز دانلود نشد") &&
                !connect.contains("Bunny ارائه‌دهندهٔ فرانتینگ سایفون نیست") &&
                connect.contains("ارائه‌دهندهٔ دیگری امتحان نمی‌شود"))
        check("(d) the service fail-fast names the provider too (Bunny reason + per-provider reason)",
            service.contains("No Bunny-fronted servers in the loaded server list") &&
                !service.contains("Bunny is not a Psiphon fronting provider") &&
                service.contains("not dialling another provider or the WARP chain"))

        // ---------- (e). method-box labels ----------
        check("(e) psiphonLabel: direct «وارپ + سایفون», conduit «سایفون + conduit»",
            HomeMethodLabelPure.psiphonLabel("direct", "auto") == "وارپ + سایفون" &&
                HomeMethodLabelPure.psiphonLabel("conduit", "auto") == "سایفون + conduit")
        check("(e) psiphonLabel: cdn names the provider in lowercase — akamai / fastly / bunny / edge",
            HomeMethodLabelPure.psiphonLabel("cdn", "akamai") == "سایفون + akamai" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "fastly") == "سایفون + fastly" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "bunny") == "سایفون + bunny" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "cdnedge") == "سایفون + edge")
        check("(e) psiphonLabel: cdn + auto names no provider (plain «سایفون» until the live one lands)",
            HomeMethodLabelPure.psiphonLabel("cdn", "auto") == "سایفون")
        check("(e) connecting label shows the PICKED provider; auto-method has no single honest label (plain «سایفون»)",
            HomeMethodLabelPure.connectingPsiphonLabel("cdn", "fastly") == "سایفون + fastly" &&
                HomeMethodLabelPure.connectingPsiphonLabel("direct", "auto") == "وارپ + سایفون" &&
                HomeMethodLabelPure.connectingPsiphonLabel("auto", "fastly") == "سایفون")
        check("(e) live label follows the LIVE provider (status part 3), not the pick: cdn + Akamai/Fastly/Bunny/edge parts",
            HomeMethodLabelPure.livePsiphonLabel("cdn", "Akamai", "fastly") == "سایفون + akamai" &&
                HomeMethodLabelPure.livePsiphonLabel("cdn", "Fastly", "akamai") == "سایفون + fastly" &&
                HomeMethodLabelPure.livePsiphonLabel("cdn", "Bunny", "akamai") == "سایفون + bunny" &&
                HomeMethodLabelPure.livePsiphonLabel("cdn", "CDN edge IP", "akamai") == "سایفون + edge")
        check("(e) live label: a blank part means a direct dial («وارپ + سایفون»); conduit never renders a provider",
            HomeMethodLabelPure.livePsiphonLabel("auto", "", "auto") == "وارپ + سایفون" &&
                HomeMethodLabelPure.livePsiphonLabel("direct", "", "auto") == "وارپ + سایفون" &&
                HomeMethodLabelPure.livePsiphonLabel("conduit", "Akamai", "akamai") == "سایفون + conduit")
        check("(e) live label: cdn + blank part falls back to the picked provider",
            HomeMethodLabelPure.livePsiphonLabel("cdn", "", "fastly") == "سایفون + fastly")
        check("(e) the old label() is unchanged (warp + country → «وارپ+سایفون», psiphon → «سایفون», auto → «خودکار»)",
            HomeMethodLabelPure.label("warp", "NL", false) == "وارپ+سایفون" &&
                HomeMethodLabelPure.label("psiphon", "NL", false) == "سایفون" &&
                HomeMethodLabelPure.label("auto", "NL", false) == "خودکار")

        // ---------- (f). the summary names the real dial path ----------
        check("(f) summary with chained=true says 'via chain WARP→Psiphon' (direct, as before)",
            ConnectTracePure.psiphonConnectSummaryLine("مستقیم", "Germany", "DE", "", "", "", "OSSH", 1.0, 0.5, 100L)
                .contains("via chain WARP→Psiphon"))
        check("(f) summary with chained=false says 'direct dial (no WARP leg)' and never claims a chain",
            ConnectTracePure.psiphonConnectSummaryLine("CDN fronting", "Germany", "DE", "Fastly", "1.2.3.4", "prod.global.ssl.fastly.net", "FRONTED-MEEK-OSSH", 1.0, 0.5, 100L, false)
                .contains("direct dial (no WARP leg)") &&
                !ConnectTracePure.psiphonConnectSummaryLine("CDN fronting", "Germany", "DE", "Fastly", "1.2.3.4", "prod.global.ssl.fastly.net", "FRONTED-MEEK-OSSH", 1.0, 0.5, 100L, false)
                    .contains("via chain WARP→Psiphon"))
        check("(f) the summary still carries the live CDN part (Fastly via IP + SNI) so the box and the summary agree",
            ConnectTracePure.psiphonConnectSummaryLine("CDN fronting", "Germany", "DE", "Fastly", "1.2.3.4", "prod.global.ssl.fastly.net", "FRONTED-MEEK-OSSH", 1.0, 0.5, 100L, false)
                .contains("Fastly via 1.2.3.4 (SNI prod.global.ssl.fastly.net)"))

        // ---------- (g). the Android halves implement the same rules ----------
        check("(g) connectOneMethod gates the chain on the method (direct only) and logs the dial path",
            connect.contains("val chained = runMethod == PsiphonMethodsPure.METHOD_DIRECT") &&
                connect.contains("DIRECT dial, no WARP leg (method \$runMethod") &&
                connect.contains("NEVER silently re-chain"))
        check("(g) the WARP leg is raised ONLY in the chained branch (clearRefusedMasque moved inside it)",
            connect.substringAfter("val upstreamProxyUrl: String")
                .contains("AetherBridge.clearRefusedMasque()") &&
                connect.contains("upstreamProxyUrl = \"\"") &&
                !connect.contains("val upstreamProxyUrl = \"socks5://\$WARP_LEG_SOCKS\""))
        check("(g) the connect reads provider-filtered entries and passes the provider to the service",
            connect.contains("PsiphonConfigPure.filterEntriesForDial(allEntries, runMethod, provider)") &&
                connect.contains("putExtra(\"cdn_provider\", cdnProvider)"))
        check("(g) the service filters its own entries, dials per-method upstream, and reads the provider extra",
            service.contains("PsiphonConfigPure.filterEntriesForDial(") &&
                service.contains("PsiphonConfigPure.upstreamForMethod(method, legSocks.ifBlank { PsiphonConnect.WARP_LEG_SOCKS })") /* UPDATED for v1.43 (S9: the leg's SOCKS rides the Intent) */ &&
                service.contains("getStringExtra(\"cdn_provider\")"))
        check("(g) the switch dials the same path as the connect (per-method upstream + provider extra)",
            connect.contains("PsiphonConfigPure.upstreamForMethod(runMethod, activeLegSocks)") /* UPDATED for v1.43 (S9) */ &&
                connect.contains("putExtra(\"cdn_provider\", switchProvider)") &&
                service.contains("PsiphonConfigPure.upstreamForMethod(oldMethod, legSocks.ifBlank { PsiphonConnect.WARP_LEG_SOCKS })"))
        check("(g) the service start line names the real path (chained vs direct dial)",
            service.contains("(direct dial, no WARP leg)"))

        println("== TestV121Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
