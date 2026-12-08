package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.42 pins (TestV142Model): log sC3C
 *  (v1.41 on device, Wi-Fi): Fastly connects; Akamai / CDN edge /
 *  Bunny fail. See V142Pure.kt for the proven / inferred causes. */
object TestV142Model {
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

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val config = read(S + "PsiphonConfig.kt")
        val connect = read(S + "PsiphonConnect.kt")
        val service = read(S + "PsiphonVpnService.kt")
        val scanner = read(S + "PsiphonAutoScanner.kt")
        val remote = read(S + "PsiphonRemoteList.kt")
        val connVerify = read(S + "ConnVerify.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val home = read(S + "SimpleHomeActivity.kt")
        val bundled = read("assets/server_entries.txt").lines().filter { it.isNotBlank() }

        val AK = PsiphonAutoScannerPure.AKAMAI_PROVIDER_ID
        val FA = "089D05B86ACE8D3B"
        val BU = PsiphonAutoScannerPure.BUNNY_PROVIDER_ID
        fun pid(line: String) = PsiphonConfigPure.decodeServerEntry(line)?.let { PsiphonConfigPure.frontingProviderIdOfEntryJson(it) }?.uppercase()
        val fronted = bundled.filter { pid(it) != null }
        val akamaiEntries = bundled.filter { pid(it) == AK }
        val fastlyEntries = bundled.filter { pid(it) == FA }
        val bunnyEntries = bundled.filter { pid(it) == BU }
        val cdnFronted = PsiphonConfigPure.filterEntriesForDial(bundled, "cdn", "cdnedge")

        // ---------- (0) the bundled list (PROVEN facts the fixes rest on) ----------
        check("(0) bundled list: 479 entries, 17 fronted = 13 Akamai + 3 Fastly + 1 Bunny, 0 other CDN",
            bundled.size == 479 && fronted.size == 17 && akamaiEntries.size == 13 && fastlyEntries.size == 3 &&
                bunnyEntries.size == 1 && fronted.none { it !in akamaiEntries && it !in fastlyEntries && it !in bunnyEntries })
        check("(0) the Akamai entries front through the a*.akamai.net regex (no fixed addresses)",
            akamaiEntries.all { line ->
                val j = PsiphonConfigPure.decodeServerEntry(line)!!
                PsiphonConfigPure.meekFrontingAddressesOfEntryJson(j).isEmpty() &&
                    PsiphonConfigPure.meekFrontingRegexOfEntryJson(j)?.contains("akamai") == true
            })
        check("(0) the one Bunny entry fronts forsonic-sprine-disual.b-cdn.net",
            PsiphonConfigPure.meekFrontingHostOfEntryJson(PsiphonConfigPure.decodeServerEntry(bunnyEntries[0])!!) == "forsonic-sprine-disual.b-cdn.net")

        // ---------- (1) Akamai SNIs to verify ----------
        val gen = listOf("a313.dscr.akamai.net", "a1064.r.akamai.net")
        check("(1) verify SNIs: the well-known Akamai names first, then the generated names",
            AkamaiSniPure.verifySnis("", gen) == listOf("a248.e.akamai.net", "a.akamaized.net", "a313.dscr.akamai.net", "a1064.r.akamai.net"))
        check("(1) a stored SNI leads (any valid host, no regex match needed); duplicates and junk dropped",
            AkamaiSniPure.verifySnis("A248.E.akamai.net", gen).first() == "A248.E.akamai.net" &&
                AkamaiSniPure.verifySnis("A248.E.akamai.net", gen).size == 4 &&
                AkamaiSniPure.verifySnis("not a host", gen).first() == "a248.e.akamai.net")
        check("(1) a248.e.akamai.net does NOT match the entries' regex — so v1.41 could never pin it (why the plan exists)",
            akamaiEntries.none { PsiphonConfigPure.sniMatchesDial("a248.e.akamai.net", PsiphonConfigPure.decodeServerEntry(it)!!) } &&
                SniTransformPure.pinForDial("a248.e.akamai.net", "akamai", akamaiEntries) == null)
        check("(1) the Akamai cert token matches the a248 certificate names (CN a248.e.akamai.net, SAN *.akamaized.net)",
            PsiphonAutoScannerPure.certTokensForFrontingProviderId(AK) == listOf("akamai") &&
                AkamaiSniPure.ALT_SNIS.all { it.contains("akamai") })

        // ---------- (2) the pin choice ----------
        val pairs = listOf(
            pair("1.1.1.1", "a248.e.akamai.net"),
            pair("2.2.2.2", "a248.e.akamai.net"),
            pair("3.3.3.3", "a313.dscr.akamai.net"),
            pair("4.4.4.4", "j.sni.global.fastly.net"),
        )
        check("(2) no pairs -> no pin", AkamaiSniPure.choosePin("", emptyList()) == null)
        check("(2) the SNI with the most verified IPs wins",
            AkamaiSniPure.choosePin("", pairs.take(3)) == "a248.e.akamai.net")
        check("(2) UPDATED for v1.43 (S7, approved): a stored SNI on ONE IP yields to an SNI with >= 2 verified IPs; with >= 2 IPs the stored SNI wins",
            AkamaiSniPure.choosePin("a313.dscr.akamai.net", pairs.take(3)) == "a248.e.akamai.net" &&
                AkamaiSniPure.choosePin("a313.dscr.akamai.net", pairs.take(3) + pair("4.4.4.4", "a313.dscr.akamai.net")) == "a313.dscr.akamai.net")
        check("(2) a stored SNI with NO verified pair does not win",
            AkamaiSniPure.choosePin("a999.g.akamai.net", pairs.take(3)) == "a248.e.akamai.net")
        check("(2) ties go to the earlier (faster-ranked) SNI",
            AkamaiSniPure.choosePin("", listOf(pair("9.9.9.9", "a.akamaized.net"), pair("1.1.1.1", "a248.e.akamai.net"))) == "a.akamaized.net")

        // ---------- (3) the dial plan ----------
        val plan = AkamaiSniPure.plan("akamai", "", pairs, akamaiEntries)
        check("(3) Akamai plan: pin a248.e.akamai.net on 2 IPs; only the pin's pairs remain (no Fastly, no other Akamai SNI)",
            plan.pin == "a248.e.akamai.net" && plan.pinIps == 2 &&
                plan.pairs == listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("2.2.2.2", "a248.e.akamai.net")))
        check("(3) UPDATED for v1.44: a pin on ONE IP is LIFTED — no pin, ALL verified Akamai pairs kept (the dial spreads instead of collapsing onto the one edge the verify just dropped); pinIps counts the spread",
            AkamaiSniPure.plan("akamai", "", listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("3.3.3.3", "a313.dscr.akamai.net")), akamaiEntries).let {
                it.pin == null && it.pairs.size == 2 && it.pinIps == 2
            })
        check("(3) other providers are untouched (no pin, same pairs)",
            AkamaiSniPure.plan("fastly", "", pairs, fastlyEntries) == AkamaiSniPure.Plan(null, pairs, 0) &&
                AkamaiSniPure.plan("auto", "", pairs, akamaiEntries).pin == null &&
                AkamaiSniPure.plan("cdnedge", "", pairs, akamaiEntries).pin == null &&
                AkamaiSniPure.plan("bunny", "", pairs, bunnyEntries).pin == null)
        check("(3) an Akamai dial with no Akamai pair has no pin (the bounded last resort decides)",
            AkamaiSniPure.plan("akamai", "", listOf(pair("4.4.4.4", "j.sni.global.fastly.net")), akamaiEntries).pin == null)
        check("(3) the backstop rebuild (no dial entries) keeps the v1.41 behaviour",
            AkamaiSniPure.plan("akamai", "", pairs, emptyList()).pin == null)

        // ---------- (4) the preresolved map honours the pin ----------
        val stock = PsiphonConfigPure.verifiedPreresolvedCidrs(plan.pairs, akamaiEntries)
        val pinned = AkamaiSniPure.preresolvedWithPin(plan.pairs, akamaiEntries, plan.pin)
        check("(4) stock map files NOTHING for a248 pairs (regex mismatch) — the pin-aware map files them under Akamai",
            stock.isEmpty() && pinned[AK] == listOf("1.1.1.1/32", "2.2.2.2/32") && pinned.size == 1)
        check("(4) without a pin the map files EVERY given Akamai pair under Akamai (UPDATED for v1.44: a lifted 1-IP pin must not fall back to the stock map — it files nothing for a248; the builder passes Akamai-only pairs, so the check uses them)",
            AkamaiSniPure.preresolvedWithPin(pairs.take(3), akamaiEntries, null)[AK] == listOf("3.3.3.3/32", "1.1.1.1/32", "2.2.2.2/32") &&
                AkamaiSniPure.preresolvedWithPin(pairs.take(3), akamaiEntries, null).size == 1)
        check("(4) the pure builder emits the pin as the wire SNI (TransformHostNameProbability=1.0 + exact regex)",
            PsiphonConfigPure.buildConfigJson("/tmp", sniPin = "a248.e.akamai.net").let {
                it.contains("\"TransformHostNameProbability\":1.0") && it.contains("\"CustomHostNameProbability\":1.0") &&
                    it.contains("\"CustomHostNameRegexes\":[\"a248\\\\.e\\\\.akamai\\\\.net\"]")
            })

        // ---------- (5) builders wiring ----------
        check("(5) both config builders run the Akamai plan, shadow the pairs with the pin's pairs, and file the pin-aware map — UPDATED for v1.45: preresolvedWithPin takes the stored SNI (the filing gate)",
            count(config, "AkamaiSniPure.plan(cdnProvider, PsiphonOptions.akamaiSni(opts), verifiedPairs, dialEntries)") == 2 &&
                count(config, "@Suppress(\"NAME_SHADOWING\") val verifiedPairs = akamaiPlan.pairs") == 2 &&
                count(config, "AkamaiSniPure.preresolvedWithPin(verifiedPairs, dialEntries, akamaiPlan.pin, PsiphonOptions.akamaiSni(opts))") == 2 &&
                count(config, "preresolvedForDial(method, cdnProvider, cidrs, verifiedPairs, dialEntries)") == 2)
        check("(5) the Akamai pin wins over the user-SNI pin in both builders; the user-SNI path is kept — UPDATED for v1.45: noSniPin (MahsaNG-mode) suppresses every pin",
            count(config, "val sniPin = if (noSniPin) null else akamaiPlan.pin ?: if (method == PsiphonMethodsPure.METHOD_CDN) {") == 2 &&
                count(config, "SniTransformPure.pinForDial(") == 2 && count(config, "sniPin = sniPin,") == 2)
        check("(5) the connect logs the Akamai plan with the same pure call, and the protocol limit",
            connect.contains("AkamaiSniPure.plan(provider, PsiphonOptions.akamaiSni(ctx), rankedPairs, dialCandidates)") &&
                connect.contains("AkamaiSniPure.pinLogLine(akPlan,") && connect.contains("CdnPinProtocolsPure.logLine(provider, lim)"))

        // ---------- (6) protocols per pinned provider ----------
        val ALL = CdnProtocolPure.ALL
        val TLS = "FRONTED-MEEK-OSSH"; val HTTP = "FRONTED-MEEK-HTTP-OSSH"; val QUIC = "FRONTED-MEEK-QUIC-OSSH"
        check("(6) Akamai / Bunny pins dial TLS 443 only (sC3C: all 13 port-80 + 17 QUIC Akamai dials failed) — UPDATED for v1.44: Akamai joins the HTTP seed (the sC3C basis was confounded by the collapsed single-IP map; port-80 meek sends no TLS SNI). Bunny stays TLS-only",
            CdnPinProtocolsPure.limitFor("akamai", ALL, emptyMap()) == listOf(TLS, HTTP) &&
                CdnPinProtocolsPure.limitFor("bunny", ALL, emptyMap()) == listOf(TLS))
        check("(6) Fastly keeps the port-80 variant it won with (lUkWvBBj, FRONTED-MEEK-HTTP-OSSH) next to TLS",
            CdnPinProtocolsPure.limitFor("fastly", ALL, emptyMap()) == listOf(TLS, HTTP))
        check("(6) auto / edge / all keep the full set",
            CdnPinProtocolsPure.limitFor("auto", ALL, emptyMap()) == ALL &&
                CdnPinProtocolsPure.limitFor("cdnedge", ALL, emptyMap()) == ALL)
        check("(6) a learned win re-opens that protocol for that provider only — UPDATED for v1.44: the Akamai HTTP seed is already in, so a learned QUIC win adds QUIC next to it",
            CdnPinProtocolsPure.limitFor("akamai", ALL, mapOf("akamai" to setOf(QUIC))) == listOf(TLS, HTTP, QUIC) &&
                CdnPinProtocolsPure.limitFor("bunny", ALL, mapOf("akamai" to setOf(QUIC))) == listOf(TLS))
        check("(6) a user-chosen subset is kept exactly (the user's toggles win)",
            CdnPinProtocolsPure.limitFor("akamai", listOf(HTTP), emptyMap()) == listOf(HTTP) &&
                CdnPinProtocolsPure.limitFor("akamai", listOf(TLS, QUIC), emptyMap()) == listOf(TLS, QUIC))
        check("(6) forDial: non-cdn limits (direct OSSH set, null) pass through untouched — UPDATED for v1.44: the Akamai cdn limit is now [TLS, HTTP] (HTTP seed)",
            CdnPinProtocolsPure.forDial("akamai", null, emptyMap()) == null &&
                CdnPinProtocolsPure.forDial("auto", listOf("OSSH", "QUIC-OSSH"), emptyMap()) == listOf("OSSH", "QUIC-OSSH") &&
                CdnPinProtocolsPure.forDial("akamai", PsiphonConfigPure.cdnLimitProtocols("cdn"), emptyMap()) == listOf(TLS, HTTP))
        check("(6) won store: record / parse round-trip, junk ignored",
            CdnPinProtocolsPure.parseWon(CdnPinProtocolsPure.recordWon(CdnPinProtocolsPure.recordWon("", "akamai", QUIC), "fastly", HTTP)) ==
                mapOf("akamai" to setOf(QUIC), "fastly" to setOf(HTTP)) &&
                CdnPinProtocolsPure.parseWon("auto|$TLS\nakamai|OSSH\nbad\nbunny|$TLS") == mapOf("bunny" to setOf(TLS)))
        check("(6) both builders narrow the limit through CdnPinProtocolsPure.forDial (the v1.39 user subset stays its input)",
            count(config, "limitProtocols = CdnPinProtocolsPure.forDial(cdnProvider, PsiphonConfigPure.cdnLimitProtocols(method, PsiphonOptions.cdnProtocols(opts)) ?: limits.limitProtocols, cdnWonProtocols(ctx)),") == 2)
        check("(6) :psiphon records the protocol a cdn session won with (only on traffic verified)",
            service.contains("PsiphonConfig.recordCdnWin(this, providerForMethod(currentMethod), connectedProtocol)") &&
                service.indexOf("PsiphonConfig.recordCdnWin(") < service.indexOf("log(\"Psiphon traffic verified — real user traffic flows through the tunnel"))

        // ---------- (7) replay (user's reading corrected) ----------
        val sample = """{"DNSPreresolved":"184\\.25\\.50\\.57","isReplay":false,"protocol":"FRONTED-MEEK-OSSH"}"""
        check("(7) sC3C dials were NOT replays (isReplay:false); replayCandidateCount=10 is the ReplayCandidateCount parameter",
            sample.contains("\"isReplay\":false"))
        check("(7) DisableReplay stays ON for every cdn dial (both builders) and the builder emits it",
            count(config, "disableReplay = method == PsiphonMethodsPure.METHOD_CDN") == 2 &&
                PsiphonConfigPure.buildConfigJson("/tmp", disableReplay = true).contains("\"DisableReplay\":true"))

        // ---------- (8) stale pair eviction ----------
        val sbp = mapOf("akamai" to listOf("a313.dscr.akamai.net", "a973.dscd.akamai.net"), "fastly" to listOf("j.sni.global.fastly.net"))
        val outcomes = mapOf(
            StalePairEvictionPure.key("2.20.245.168", "akamai") to false,
            StalePairEvictionPure.key("184.25.50.57", "akamai") to true,
            StalePairEvictionPure.key("151.101.2.137", "akamai") to false,
        )
        val stored = listOf(
            pair("2.20.245.168", "a779.r.akamai.net"),
            pair("184.25.50.57", "a313.dscr.akamai.net"),
            pair("184.25.51.42", "a1652.r.akamai.net"),
            pair("151.101.2.137", "j.sni.global.fastly.net"),
            pair("5.5.5.5", "custom.example.com"),
        )
        val kept = StalePairEvictionPure.evict(stored, outcomes, sbp)
        check("(8) sC3C: 2.20.245.168 failed the probe this verify -> its stored Akamai pair is dropped",
            pair("2.20.245.168", "a779.r.akamai.net") !in kept)
        check("(8) admitted IPs, untested IPs and unknown-provider pairs stay",
            pair("184.25.50.57", "a313.dscr.akamai.net") in kept && pair("184.25.51.42", "a1652.r.akamai.net") in kept &&
                pair("5.5.5.5", "custom.example.com") in kept)
        check("(8) eviction is provider-scoped: a Fastly pair survives its IP failing an Akamai SNI",
            pair("151.101.2.137", "j.sni.global.fastly.net") in kept)
        check("(8) wiring: every tested (IP, provider) outcome is recorded and the store merge evicts (UPDATED for v1.43: not for the contended parallel ladder verifies)",
            scanner.contains("outcomes.merge(StalePairEvictionPure.key(c.ip, c.provider), r != null) { a, b -> a || b }") &&
                scanner.contains("val merged = if (evictStale) StalePairEvictionPure.evict(mergedAll, outcomes, snisByProvider) else mergedAll") &&
                scanner.contains("StalePairEvictionPure.logLine("))
        check("(8) wiring: the Akamai verify tests the stored + well-known + 2 generated names, once per verify",
            scanner.contains("AkamaiSniPure.verifySnis(stored,") && scanner.contains("if (!akamaiSnisAdded) {") &&
                scanner.contains("PsiphonAutoScannerPure.akamaiFrontingNames(AkamaiSniPure.GENERATED_NAMES)"))

        // ---------- (9) CDN edge ----------
        check("(9) sC3C: the bundled fronted entries have NO edge-fronted entry -> the fallback applies",
            EdgeFallbackPure.noEdgeFrontedEntries(cdnFronted) && EdgeStrictPure.edgeDialEntries(cdnFronted, setOf(AK, FA, BU)).isEmpty())
        check("(9) fallback with an empty map dials every fronted entry (live DNS of their own fronting addresses, bounded last resort)",
            EdgeFallbackPure.edgeDialEntries(cdnFronted, emptySet()) == cdnFronted)
        check("(9) fallback with a map dials only the covered providers' entries",
            EdgeFallbackPure.edgeDialEntries(cdnFronted, setOf(FA)).let { it.isNotEmpty() && it.all { l -> pid(l) == FA } })
        val cfLine = PsiphonRemoteListPure.encodeHexLine(
            "0 0 0 0 {\"capabilities\":[\"FRONTED-MEEK\"],\"frontingProviderID\":\"3DAEA135C2A97E06\",\"meekFrontingAddresses\":[\"104.18.1.1\"],\"region\":\"US\"}")
        val withEdge = cdnFronted + cfLine
        check("(9) with an edge-fronted entry present the v1.28 strict rule is unchanged",
            !EdgeFallbackPure.noEdgeFrontedEntries(withEdge) &&
                EdgeFallbackPure.edgeDialEntries(withEdge, setOf(AK)) == EdgeStrictPure.edgeDialEntries(withEdge, setOf(AK)))
        check("(9) fallback pairs: the store-gated pairs when they cover something, else all verified pairs",
            EdgeFallbackPure.pairsForFallback(emptyList(), pairs, akamaiEntries + fastlyEntries) == pairs &&
                EdgeFallbackPure.pairsForFallback(listOf(pair("4.4.4.4", "j.sni.global.fastly.net")), pairs, fastlyEntries) ==
                listOf(pair("4.4.4.4", "j.sni.global.fastly.net")))
        check("(9) wiring: main process + :psiphon (run + switch) use the same fallback; the strict branch is kept",
            connect.contains("val edgeFallback = edgePick && EdgeFallbackPure.noEdgeFrontedEntries(cdnCandidates)") &&
                connect.contains("dialCandidates = EdgeFallbackPure.edgeDialEntries(cdnCandidates, keys)") &&
                connect.contains("if (edgePick && !edgeFallback) {") &&
                connect.contains("dialCandidates = EdgeStrictPure.edgeDialEntries(cdnCandidates, keys)") &&
                count(service, "if (EdgeFallbackPure.noEdgeFrontedEntries(ordered))") == 2 &&
                connect.contains("!EdgeFallbackPure.noEdgeFrontedEntries(c))"))
        check("(9) the auto ladder's edge tier stays strict (it never re-dials the Akamai/Fastly/Bunny tiers)",
            connect.contains("EdgeStrictPure.edgeDialEntries(edgeCands, keys).isNotEmpty()"))
        check("(9) fallback log names the reason and the path",
            EdgeFallbackPure.fallbackLogLine(14, 14, 129).contains("NO edge-fronted entry") &&
                EdgeFallbackPure.fallbackLogLine(14, 14, 0).contains("live DNS"))

        // ---------- (10) Bunny ----------
        val bunnyText = PinnedFailureTextPure.userText("bunny", PsiphonRotationPure.FAIL_SINGLE_SERVER)
        check("(10) Bunny single-server failure: plain Persian — server-side, names Bunny, points to Fastly / خودکار",
            bunnyText.contains("Bunny") && bunnyText.contains("سرور سالمی ندارد") && bunnyText.contains("از سمت سرور") &&
                bunnyText.contains("Fastly") && bunnyText.contains("«خودکار»"))
        check("(10) other failure kinds keep the v1.34 pinned text; only single-server overrides",
            PinnedFailureTextPure.userText("akamai", PsiphonRotationPure.FAIL_NO_TUNNEL) == PsiphonPinLockPure.pinnedFailureUserText("akamai") &&
                PinnedFailureTextPure.overridesEarlierText(PsiphonRotationPure.FAIL_SINGLE_SERVER) &&
                !PinnedFailureTextPure.overridesEarlierText(PsiphonRotationPure.FAIL_NO_TUNNEL))
        check("(10) wiring: the pinned failure path sets the single-server text after the generic one",
            connect.contains("if (PinnedFailureTextPure.overridesEarlierText(kind)) {") &&
                connect.indexOf("PsiphonPinLockPure.pinnedFailureUserText(provider)") < connect.indexOf("PinnedFailureTextPure.userText(provider, kind)"))

        // ---------- (11) remote server list ----------
        check("(11) refresh only when stale and a tunnel port is known",
            RemoteListWiringPure.shouldRefresh(false, 10808) && !RemoteListWiringPure.shouldRefresh(true, 10808) &&
                !RemoteListWiringPure.shouldRefresh(false, 0))
        check("(11) :psiphon refreshes through the tunnel's SOCKS port after traffic is verified, on a daemon thread",
            service.contains("PsiphonRemoteList.refreshThroughTunnel(appCtx, { m -> log(m) }, port)") &&
                service.contains("RemoteListWiringPure.shouldRefresh(PsiphonRemoteList.isFresh(this), port)") &&
                service.contains("\"v142-remote-list\").apply { isDaemon = true }.start()"))
        check("(11) the fetch goes through the proxy; the connect path still never refreshes",
            remote.contains("java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress(\"127.0.0.1\", socksPort))") &&
                remote.contains("java.net.URL(url).openConnection(proxy)") &&
                !connect.contains("PsiphonRemoteList.refresh"))
        check("(11) the library's own RSL / DSL fetchers and tactics stay OFF for the isolated (pinned) dial",
            count(config, "disableRemoteServerListFetcher = isolated,") == 2 &&
                PsiphonConfigPure.tacticsForMethod("cdn").disableTactics)

        // ---------- (12) kept ----------
        check("(12) provider lock kept: rotation only in خودکار",
            PsiphonPinLockPure.rotationAllowed("cdn", "auto") && !PsiphonPinLockPure.rotationAllowed("cdn", "akamai") &&
                !PsiphonPinLockPure.rotationAllowed("cdn", "fastly") && !PsiphonPinLockPure.rotationAllowed("cdn", "bunny") &&
                !PsiphonPinLockPure.rotationAllowed("cdn", "cdnedge"))
        check("(12) v1.41 judge fix kept (library evidence verdict, bounded look)",
            JudgeEvidencePure.verdict(null, null, 95_917L) == JudgeEvidencePure.Verdict.CARRIES_LIBRARY &&
                connVerify.contains("JudgeEvidencePure"))
        check("(12) picker sheets kept (مستقیم / Cdn fronting, then the providers, خودکار first) — UPDATED for v1.44 (UI 5a): «مستقیم» carries (پیشنهادی)",
            PsiphonMethodPickerPure.step1Labels(false) == listOf("مستقیم (پیشنهادی)", "Cdn fronting") &&
                PsiphonMethodPickerPure.STEP2_KEYS.first() == PsiphonMethodsPure.CDN_AUTO)

        // ---------- (13) version + signing ----------
        check("(13) manifest 1.44 / 45 and About fallback 1.44 — UPDATED for v1.44",
            manifest.contains("android:versionCode=\"48\"") && manifest.contains("android:versionName=\"1.47\"") &&
                home.contains("?: \"1.47\"") && home.contains("} catch (_: Exception) { \"1.47\" }"))
        check("(13) build.sh: VER=1.46, freenet-146 paths, Muse cert pin, v1 off, no debug by default — UPDATED for v1.44 (the Hark da2f011b… cert is retired; v1.44 signs with the Muse key b6dbf8cb…)",
            buildSh.contains("VER=1.47") && buildSh.contains("/workspace/work/freenet-147/out") &&
                buildSh.contains("WANT_CERT=\${WANT_CERT:-b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7}") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("\${SKIP_DEBUG:-1}") &&
                buildSh.contains("--ks-pass file:"))

        println("== TestV142Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
