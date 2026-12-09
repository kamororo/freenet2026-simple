package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.39 pins (TestV139Model).
 *
 * Pure JVM: V139Pure (MahsaPortPure, FastConnectPure,
 * TestedAdmissionPure, FreeportJudgePure, DemotionBitePure,
 * ScanGatePure, CdnEditorPure, UserValuesFlowPure, ProbeGatePure,
 * ServerListPure, SniPinPure, UdpGwPure, CdnProtocolPure) + the
 * Android wiring anchors. Evidence: device log BA26 (2026-12-08
 * 02:05–02:06 Tehran, v1.38, mobile network, 499 lines) + the
 * decisive user experiment (2026-12-08 ~02:18 Tehran: the SAME
 * SNI a277.b.akamai.net + the SAME Akamai edge IP 185.25.50.89
 * in MahsaNG and in our app — MahsaNG connects, ours does not)
 * + the v1.39 investigation
 * (~/workspace/freenet-135/investigation-v139.md).
 *
 * What BA26 proved:
 * - Pair verify works (16 pairs in 407 ms) and the tunnels
 *   CONNECT (Fastly YZ0SkZMH via 151.101.194.132, Bunny oqH+meb5
 *   via 138.199.37.227) — but they carry NO traffic ("traffic
 *   verify FAILED at socks_connect" x3, TotalBytes 0 received /
 *   1755 sent Fastly, 0/0 Bunny). The gate then fails the WHOLE
 *   tap instead of trying the next server.
 * - TLS-verified != working: 151.101.130.107 (Fastly) was
 *   TLS-verified, connected, transferred 0 bytes, demoted ~10
 *   min at 02:05:37.78 — and re-dialled seconds later at
 *   02:05:38.12 and 02:05:39.42 as a replay candidate
 *   (isReplay:true). The demotion never reached the library's
 *   iterator.
 * - Log line 2: "SOCKS proxy accept error: socks5ReadCommand:
 *   SOCKS message field command was 0x03, not 0x01" — our bridge
 *   sent UDP ASSOCIATE (0x03) to Psiphon's SOCKS proxy, which
 *   only implements CONNECT (0x01).
 *
 * What v1.39 changes (and this suite pins):
 * (A) MahsaNG option ports — SponsorId FFFFFFFFFFFFFFFF,
 *     establish-timeout 0 for ALL methods, CDN-protocol toggles,
 *     TLS profile via LimitTLSProfiles; Aggressive + SkipCert NOT
 *     ported (silent no-ops / no stock key); ports kept.
 * (B) Fast-connect path — zero pre-dial work: entry guard is
 *     heartbeat-fresh (no SOCKS probe), no list refresh and no
 *     pair-verify join on the connect path, DoH off the connect
 *     path.
 * (D) Tested-only admission — bare TLS alone NEVER admits a pair
 *     into the dial map; only a meek-probe HTTP answer or a
 *     tunnel that carried bytes both ways.
 * (E) Live server entries — the fresh 2026-12-08 bundle (479
 *     entries, servers-40), refresh never on the connect path.
 * (F) Freeport judge — declare connected, judge after with a
 *     real HTTPS download; a dead tunnel drops THAT server and
 *     tries the NEXT candidate, never the whole tap.
 * (G) 0-byte demotion bites immediately — a demoted IP is
 *     removed from the candidate list handed to THIS dial.
 * (H) Editable CDN values — per-provider IP editor (add / edit /
 *     delete / reset, validated, persisted in its own store).
 * (I) Manual scan, conditional per section — no auto-scan when
 *     the section is filled; an empty section auto-scans, bounded,
 *     before its connect; stores written only by the manual scan
 *     or the user's own edits.
 * (J) Failed connect with user values — user values first; on
 *     failure with user values a dialog names the exact section;
 *     Confirm replaces with the scan, Cancel leaves them
 *     byte-identical.
 * (K) Probe gate over 443/HTTPS too — an 80-blocked tunnel that
 *     carries 443 traffic is NOT killed; the probe sends no auth.
 *
 * The Android wiring (TUN-first + setVpnMode(true), the judge,
 * the editor rows, the scan button, the J dialog, the 443 probe)
 * is pinned by exact anchors. v1.34 (pin lock, two-step picker,
 * AWG preload), v1.35–v1.38 are UNTOUCHED except where the new
 * behaviour is intended (see the UPDATED pins). Expect 0 FAIL.
 */
object TestV139Model {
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
        val scannerPure = read(S + "PsiphonAutoScannerPure.kt")
        val service = read(S + "PsiphonVpnService.kt")
        val connVerify = read(S + "ConnVerify.kt")
        val config = read(S + "PsiphonConfig.kt")
        val configPure = read(S + "PsiphonConfigPure.kt")
        val options = read(S + "PsiphonOptions.kt")
        val optionsPure = read(S + "PsiphonOptionsPure.kt")
        val methodsPure = read(S + "PsiphonMethodsPure.kt")
        val v139 = read(S + "V139Pure.kt")

        val hexLines = File(src(), "assets/server_entries.txt").readLines()
            .filter { it.isNotBlank() }
        // The first Akamai-fronted entry of the real bundle — the
        // decisive experiment's provider (a277.b.akamai.net is a
        // member of its fronting regex).
        val akamaiJson = hexLines.mapNotNull { PsiphonConfigPure.decodeServerEntry(it) }
            .first { it.contains("BACEC04E64813F2B") && it.contains("FRONTED-MEEK") }

        // ---------- (A). MahsaNG option ports ----------
        check("(A) the port table covers every screenshot option (18 rows, one per option + SponsorId + timeout + TUN + UDP)",
            MahsaPortPure.portTable().size == 18 &&
                MahsaPortPure.portTable().map { it.option }.toSet().size == 18)
        check("(A) SponsorId is the value BOTH references use (FFFFFFFFFFFFFFFF), not MLM/Asha's 1111…",
            MahsaPortPure.SPONSOR_ID == "FFFFFFFFFFFFFFFF" &&
                PsiphonConfigPure.SPONSOR_ID == "FFFFFFFFFFFFFFFF" &&
                MahsaPortPure.portTable().first { it.option == "SponsorId" }.action.contains("Ported"))
        check("(A) establish-timeout is 0 for ALL methods (B6)",
            MahsaPortPure.ESTABLISH_TUNNEL_TIMEOUT_SECONDS_ALL == 0 &&
                PsiphonConfigPure.establishTimeoutSecondsForMethod("cdn", 120) == 0 &&
                PsiphonConfigPure.establishTimeoutSecondsForMethod("direct", 120) == 0 &&
                PsiphonConfigPure.establishTimeoutSecondsForMethod("conduit", 120) == 0)
        check("(A) the default-built config JSON carries SponsorId FFFF + EstablishTunnelTimeoutSeconds:0",
            PsiphonConfigPure.buildConfigJson("/tmp")
                .contains("\"SponsorId\":\"FFFFFFFFFFFFFFFF\"") &&
                PsiphonConfigPure.buildConfigJson("/tmp")
                    .contains("\"EstablishTunnelTimeoutSeconds\":0"))
        check("(A) Aggressive mode is NOT ported (silent no-op on stock 2.0.39 — 0 binary hits)",
            !MahsaPortPure.AGGRESSIVE_PORTED &&
                MahsaPortPure.portTable().first { it.option == "Aggressive mode" }.action.contains("NOT ported"))
        check("(A) SkipCert is NOT ported verbatim (no stock key exists — nothing invented)",
            !MahsaPortPure.SKIP_CERT_PORTED &&
                MahsaPortPure.portTable().first { it.option == "Skip cert verification" }.action.contains("NOT ported verbatim"))
        check("(A) DisableSNI has no config-level key (per-entry field only; OFF in both apps in the experiment)",
            MahsaPortPure.DISABLE_SNI_CONFIG_KEY == null)
        check("(A) local ports are KEPT (10808/10810 — 10808 is MahsaNG's v2ray-reserved port)",
            MahsaPortPure.KEEP_LOCAL_PORT == 10808 &&
                PsiphonConfigPure.DEFAULT_LOCAL_PORT == 10808)
        check("(A) Export config is NOT built (not a connect factor)",
            !MahsaPortPure.EXPORT_CONFIG_PORTED)
        check("(A) the CDN protocol toggles exist: all three by default, one unchecked dials the subset",
            CdnProtocolPure.ALL == PsiphonConfigPure.PROTOCOLS_FRONTED &&
                CdnProtocolPure.sanitize(listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-QUIC-OSSH")) ==
                    listOf("FRONTED-MEEK-OSSH", "FRONTED-MEEK-QUIC-OSSH") &&
                CdnProtocolPure.sanitize(emptyList()) == CdnProtocolPure.ALL &&
                CdnProtocolPure.sanitize(listOf("bogus")) == CdnProtocolPure.ALL &&
                PsiphonConfigPure.cdnLimitProtocols("cdn", listOf("FRONTED-MEEK-OSSH")) == listOf("FRONTED-MEEK-OSSH") &&
                PsiphonConfigPure.cdnLimitProtocols("direct", listOf("FRONTED-MEEK-OSSH")) == null)
        // UPDATED for v1.42: the user's subset is now the INPUT of
        // CdnPinProtocolsPure.forDial (pinned Akamai/Bunny narrow to
        // TLS 443 + won protocols; a user-chosen subset is kept
        // exactly — pinned in TestV142Model (6)).
        check("(A) the Android builders pass the protocol subset + DisableReplay + LimitTLSProfiles (both builders) (UPDATED for v1.42)",
            config.contains("limitProtocols = CdnPinProtocolsPure.forDial(cdnProvider, PsiphonConfigPure.cdnLimitProtocols(method, PsiphonOptions.cdnProtocols(opts))") &&
                config.contains("disableReplay = method == PsiphonMethodsPure.METHOD_CDN") &&
                config.contains("limitTlsProfiles = SniPinPure.limitTlsProfiles(PsiphonOptions.tlsProfile(opts))"))
        check("(A) the config builder emits DisableReplay + LimitTLSProfiles when asked, omits them otherwise",
            PsiphonConfigPure.buildConfigJson("/tmp", disableReplay = true, limitTlsProfiles = listOf("Chrome-96"))
                .contains("\"DisableReplay\":true") &&
                PsiphonConfigPure.buildConfigJson("/tmp", disableReplay = true, limitTlsProfiles = listOf("Chrome-96"))
                    .contains("\"LimitTLSProfiles\":[\"Chrome-96\"]") &&
                !PsiphonConfigPure.buildConfigJson("/tmp").contains("DisableReplay") &&
                !PsiphonConfigPure.buildConfigJson("/tmp").contains("LimitTLSProfiles"))

        // ---------- (SNI). how the user's SNI reaches the dial ----------
        check("(SNI) the decisive experiment's SNI is a member of the real Akamai entry's fronting regex",
            SniPinPure.userSniForDial("a277.b.akamai.net", akamaiJson) == "a277.b.akamai.net")
        check("(SNI) a SNI that matches nothing the entry dials is never filed (the v1.13 poison rule)",
            SniPinPure.userSniForDial("example.com", akamaiJson) == null &&
                SniPinPure.userSniForDial("", akamaiJson) == null &&
                SniPinPure.userSniForDial("not a host!!", akamaiJson) == null)
        check("(SNI) entry rewrite is UNSAFE and NOT done (entries are signed — ed25519)",
            !SniPinPure.ENTRY_REWRITE_SAFE)
        check("(SNI) TLS profile auto omits LimitTLSProfiles (library default = random); a named profile emits a 1-element limit; unknown falls back to auto",
            SniPinPure.limitTlsProfiles("auto") == null &&
                SniPinPure.limitTlsProfiles("") == null &&
                SniPinPure.limitTlsProfiles("Chrome-96") == listOf("Chrome-96") &&
                SniPinPure.limitTlsProfiles("Chrome-999") == null &&
                SniPinPure.SUPPORTED_TLS_PROFILES.contains("Randomized-v2") &&
                SniPinPure.SUPPORTED_TLS_PROFILES.size >= 10)
        check("(SNI) the dial log line names the provider, the user SNI and the edge IP",
            SniPinPure.sniDialLogLine("Akamai", "a277.b.akamai.net", "185.25.50.89")
                .contains("a277.b.akamai.net") &&
                SniPinPure.sniDialLogLine("Akamai", "a277.b.akamai.net", "185.25.50.89")
                    .contains("185.25.50.89") &&
                SniPinPure.sniDialLogLine("Akamai", "a277.b.akamai.net", "185.25.50.89")
                    .contains("Akamai"))

        // ---------- (B). the fast-connect path ----------
        check("(B) the entry guard: not connected -> proceed; fresh heartbeat -> already connected; stale -> stop WITHOUT probing",
            FastConnectPure.entryGuardAction(false, false) == FastConnectPure.EntryGuardAction.PROCEED &&
                FastConnectPure.entryGuardAction(true, true) == FastConnectPure.EntryGuardAction.ALREADY_CONNECTED &&
                FastConnectPure.entryGuardAction(true, false) == FastConnectPure.EntryGuardAction.STOP_WITHOUT_PROBE)
        check("(B) the dial starts immediately with any stored-pair count (0 pairs still dials via the last resort — never a pre-dial verify on the PINNED path; the auto ladder's bounded verify is the deliberate exception)",
            FastConnectPure.dialStartsImmediately(0) && FastConnectPure.dialStartsImmediately(16) &&
                FastConnectPure.MAX_PRE_DIAL_WORK_MS == 0L &&
                !FastConnectPure.PAIR_VERIFY_ON_CONNECT_PATH &&
                !FastConnectPure.LIST_REFRESH_ON_CONNECT_PATH &&
                !FastConnectPure.DOH_ON_CONNECT_PATH &&
                FastConnectPure.FIRST_ATTEMPT_SINGLE_DIAL)
        check("(B) wiring: the connect entry guard is heartbeat-fresh (no SOCKS probe), the refresh is off the connect path, no pre-resolve join",
            psiphon.contains("fun isHeartbeatFresh") &&
                psiphon.contains("already connected (heartbeat fresh") &&
                psiphon.contains("stale session; stopping it and connecting fresh (no probe)") &&
                !psiphon.contains("PsiphonRemoteList.refreshIfStale") &&
                !psiphon.contains("preResolveThread?.join"))
        check("(B) wiring: the pair-verify runs in the background (testedVerify in the scanner, meek-probe wired in) and the connect path never joins it",
            scanner.contains("fun testedVerify(") &&
                scanner.contains("PsiphonAutoScannerPure.meekProbe(ip, host)") &&
                !psiphon.contains("preResolveThread?.join") &&
                psiphon.contains("fun isHeartbeatFresh"))

        // ---------- (D). tested-only admission ----------
        val tlsOnly = TestedAdmissionPure.TestEvidence("151.101.130.107", "a1065.na.akamai.net", TestedAdmissionPure.TestKind.BARE_TLS, 1L, null, null, null)
        val meekOk = TestedAdmissionPure.TestEvidence("151.101.194.132", "j.sni.global.fastly.net", TestedAdmissionPure.TestKind.MEEK_PROBE_HTTP, 2L, 200, null, null)
        val meekNoAnswer = TestedAdmissionPure.TestEvidence("151.101.194.132", "j.sni.global.fastly.net", TestedAdmissionPure.TestKind.MEEK_PROBE_HTTP, 3L, null, null, null)
        val tunnelCarried = TestedAdmissionPure.TestEvidence("138.199.37.227", "forsonic-sprine-disual.b-cdn.net", TestedAdmissionPure.TestKind.MEEK_TUNNEL_CARRIED, 4L, null, 4096L, 1755L)
        val tunnelZero = TestedAdmissionPure.TestEvidence("151.101.130.107", "a1065.na.akamai.net", TestedAdmissionPure.TestKind.MEEK_TUNNEL_CARRIED, 5L, null, 0L, 1755L)
        check("(D) bare TLS alone NEVER admits — BA26's 151.101.130.107 was TLS-verified and carried 0 bytes",
            !TestedAdmissionPure.isAdmitted(tlsOnly))
        check("(D) a meek-probe HTTP answer admits (any status line = a valid meek response); no answer does not",
            TestedAdmissionPure.isAdmitted(meekOk) && !TestedAdmissionPure.isAdmitted(meekNoAnswer))
        check("(D) a tunnel that carried bytes BOTH ways admits; a 0-byte tunnel does not",
            TestedAdmissionPure.isAdmitted(tunnelCarried) && !TestedAdmissionPure.isAdmitted(tunnelZero))
        check("(D) the admission log line records what test, when, and why (and names the refusal)",
            TestedAdmissionPure.admissionLogLine(tlsOnly).contains("NOT admitted") &&
                TestedAdmissionPure.admissionLogLine(tlsOnly).contains("bare TLS only") &&
                TestedAdmissionPure.admissionLogLine(meekOk).contains("ADMITTED") &&
                TestedAdmissionPure.admissionLogLine(tunnelZero).contains("0 bytes down"))
        check("(D) wiring: the scanner's verify is the tested verify (TLS then the meek probe) on every call site",
            scanner.contains("fun testedVerify(") &&
                scannerPure.contains("fun meekProbe(") &&
                scannerPure.contains("MEEK_PROBE_TIMEOUT_MS = 5_000") &&
                scanner.contains("PsiphonAutoScannerPure.meekProbe(ip, host)"))

        // ---------- (E). live server entries ----------
        check("(E) the bundled list is version-stamped per build (servers-40) with the fresh 2026-12-08 count",
            ServerListPure.BUNDLED_LIST_VERSION == "servers-40" &&
                ServerListPure.BUNDLED_ENTRY_COUNT == 479 &&
                ServerListPure.BUNDLED_LIST_FETCHED == "2026-12-08" &&
                !ServerListPure.REFRESH_ON_CONNECT_PATH &&
                hexLines.size == 479 &&
                PsiphonConfigPure.BUNDLED_ENTRY_COUNT_LIVE == 479)

        // ---------- (F). the freeport judge ----------
        check("(F) the judge values are freeport's verbatim (2 MB / 2.5 s, 8 s dead-check, 15 s re-probe, 3 misses, 30 s stability, 2 rotations)",
            FreeportJudgePure.JUDGE_BYTES == 2_000_000L &&
                FreeportJudgePure.JUDGE_WINDOW_MS == 2_500L &&
                FreeportJudgePure.DEAD_CHECK_MS == 8_000L &&
                FreeportJudgePure.PROBE_EVERY_MS == 15_000L &&
                FreeportJudgePure.TUNNEL_MISSES == 3 &&
                FreeportJudgePure.STABLE_MS == 30_000L &&
                FreeportJudgePure.MAX_ROTATIONS == 2 &&
                FreeportJudgePure.ATTEMPTS_PER_TRANSPORT == 2 &&
                FreeportJudgePure.judgeUrl() == "https://speed.cloudflare.com/__down?bytes=2000000")
        check("(F) the verdict: either look carrying bytes = CARRIES; both empty (null — a 0-byte look returns null, it never yields 0L) = DEAD",
            FreeportJudgePure.judgeVerdict(4096L, null) == FreeportJudgePure.JudgeVerdict.CARRIES &&
                FreeportJudgePure.judgeVerdict(null, 100L) == FreeportJudgePure.JudgeVerdict.CARRIES &&
                FreeportJudgePure.judgeVerdict(null, null) == FreeportJudgePure.JudgeVerdict.DEAD)
        check("(F) a dead verdict retries the NEXT candidate while rotations and the tier budget allow — never the whole tap",
            FreeportJudgePure.shouldRetryNextCandidate(0, 12_000L, 12_000L) &&
                FreeportJudgePure.shouldRetryNextCandidate(1, 24_000L, 12_000L) &&
                !FreeportJudgePure.shouldRetryNextCandidate(2, 24_000L, 12_000L) &&
                !FreeportJudgePure.shouldRetryNextCandidate(0, 5_000L, 12_000L))
        check("(F) session health: 3 misses in a row = dead; 2 = alive. A tunnel that dies within 30 s is skipped.",
            FreeportJudgePure.sessionDead(3) && !FreeportJudgePure.sessionDead(2) &&
                FreeportJudgePure.diedTooFast(5_000L, true) &&
                !FreeportJudgePure.diedTooFast(45_000L, true) &&
                !FreeportJudgePure.diedTooFast(5_000L, false))
        check("(F) wiring: the service judges with a real download and drops the dead edge for the NEXT candidate (dead-tunnel-next)",
            service.contains("private fun startTunnelJudge()") &&
                service.contains("ConnVerify.downloadThroughSocks(this, port)") &&
                service.contains("fail(\"dead-tunnel-next|") &&
                service.contains("fun leadEdgeIp()") &&
                !service.contains("private fun startTrafficVerify()"))

        // ---------- (G). 0-byte demotion bites immediately ----------
        check("(G) a 0-byte tunnel demotes its IP for ~10 min (the BA26 demotion's own duration)",
            DemotionBitePure.ZERO_BYTE_DEMOTION_MS == 10L * 60 * 1000 &&
                DemotionBitePure.zeroByteDemotedUntilMs(1_000L) == 1_000L + 10L * 60 * 1000)
        check("(G) the BA26 hole is closed: 151.101.130.107 demoted at 02:05:37.78 is blocked from re-dial seconds later, and free again after expiry",
            DemotionBitePure.redialBlocked("151.101.130.107", mapOf("151.101.130.107" to 1_000L + 600_000L), 1_004L) &&
                !DemotionBitePure.redialBlocked("151.101.130.107", mapOf("151.101.130.107" to 1_000L + 600_000L), 1_000L + 600_001L) &&
                !DemotionBitePure.redialBlocked("151.101.194.132", mapOf("151.101.130.107" to 1_000L + 600_000L), 1_004L))
        check("(G) the candidate list handed to THIS dial drops demoted IPs (both the pair-verify candidates and the replay pool)",
            DemotionBitePure.filterDialCandidates(
                listOf("151.101.130.107", "151.101.194.132", "138.199.37.227"),
                setOf("151.101.130.107")) { it } ==
                listOf("151.101.194.132", "138.199.37.227") &&
                DemotionBitePure.filterDialCandidates(listOf("1.1.1.1"), emptySet()) { it } == listOf("1.1.1.1"))
        check("(G) recordZeroByte adds the IP to the tap-local blocklist without touching the others",
            DemotionBitePure.recordZeroByte(mapOf("1.2.3.4" to 9_999L), "151.101.130.107", 1_000L) ==
                mapOf("1.2.3.4" to 9_999L, "151.101.130.107" to 1_000L + 600_000L))
        check("(G) wiring: the connect filters the dial candidates by the demoted IPs, and the cdn config carries DisableReplay",
            psiphon.contains("DemotionBitePure.filterDialCandidates(dialCandidates, demoted)") &&
                psiphon.contains("PsiphonAutoScanner.demotedIps(ctx)") &&
                config.contains("disableReplay = method == PsiphonMethodsPure.METHOD_CDN"))

        // ---------- (I). manual scan, conditional per section ----------
        check("(I) the scan budget is 30 s — the same budget bounds the conditional auto-scan, so a connect tap never hangs",
            ScanGatePure.SCAN_BUDGET_MS == 30_000L)
        check("(I) a section is filled when it has stored pairs OR stored edge IPs; empty needs both zero",
            ScanGatePure.sectionFilled(1, 0) && ScanGatePure.sectionFilled(0, 1) &&
                ScanGatePure.sectionFilled(3, 5) && !ScanGatePure.sectionFilled(0, 0))
        check("(I) the trigger: an explicit tap always scans; otherwise only an EMPTY section auto-scans; a filled section never auto-scans",
            ScanGatePure.scanTrigger(true, true) == ScanGatePure.ScanTrigger.MANUAL_TAP &&
                ScanGatePure.scanTrigger(true, false) == ScanGatePure.ScanTrigger.MANUAL_TAP &&
                ScanGatePure.scanTrigger(false, false) == ScanGatePure.ScanTrigger.AUTO_EMPTY_SECTION &&
                ScanGatePure.scanTrigger(false, true) == ScanGatePure.ScanTrigger.NONE)
        check("(I) the only store writers are the manual scan and the user's own edits — pair-verify may check, never persist",
            ScanGatePure.storeWriteAllowed(ScanGatePure.StoreWriter.MANUAL_SCAN) &&
                ScanGatePure.storeWriteAllowed(ScanGatePure.StoreWriter.USER_EDIT) &&
                !ScanGatePure.storeWriteAllowed(ScanGatePure.StoreWriter.PAIR_VERIFY) &&
                !ScanGatePure.storeWriteAllowed(ScanGatePure.StoreWriter.BACKGROUND_REFRESH))
        check("(I) the empty-store connect message tells the user (Persian) to run a scan — and the connect still proceeds via the last resort",
            ScanGatePure.EMPTY_STORE_CONNECT_FA.contains("اسکن خودکار") &&
                ScanGatePure.EMPTY_STORE_CONNECT_FA.contains("تلاش آخر"))
        check("(I) the auto-scan is visible: a log line names the section and the bound",
            ScanGatePure.autoScanLogLine("Akamai").contains("Akamai") &&
                ScanGatePure.autoScanLogLine("Akamai").contains("30"))
        check("(I) wiring: the connect runs the conditional per-section auto-scan (empty section only, bounded, last-resort proceeds)",
            psiphon.contains("ScanGatePure.sectionFilled(sectionPairs.size, sectionIps.size)") &&
                psiphon.contains("ScanGatePure.ScanTrigger.AUTO_EMPTY_SECTION") &&
                psiphon.contains("ScanGatePure.autoScanLogLine(display)") &&
                psiphon.contains("ScanGatePure.EMPTY_STORE_CONNECT_FA"))
        check("(I) wiring: the manual scan is obvious — a scan icon on the home method picker's Psiphon row AND the settings scan row",
            home.contains("اسکن خودکار سایفون") &&
                home.contains("private fun runManualPsiphonScan(") &&
                home.contains("PsiphonAutoScanner.scanAndFill(ctx, guardVpn = true"))

        // ---------- (H). the CDN values editor ----------
        check("(H) add: a valid IP is added; empty / invalid / duplicate are refused with a clear Persian message",
            CdnEditorPure.editIps(emptyList(), CdnEditorPure.EditOp.Add("185.25.50.89")) ==
                CdnEditorPure.EditResult(listOf("185.25.50.89"), null) &&
                CdnEditorPure.editIps(emptyList(), CdnEditorPure.EditOp.Add("")).errorFa == "آی‌پی خالی است" &&
                CdnEditorPure.editIps(emptyList(), CdnEditorPure.EditOp.Add("not-an-ip")).errorFa
                    ?.startsWith("آی‌پی نامعتبر") == true &&
                CdnEditorPure.editIps(listOf("185.25.50.89"), CdnEditorPure.EditOp.Add("185.25.50.89")).errorFa
                    ?.startsWith("این آی‌پی قبلاً اضافه شده") == true)
        check("(H) edit: a valid change replaces the old IP in place; editing a missing IP / to a duplicate / to an invalid IP is refused",
            CdnEditorPure.editIps(listOf("185.25.50.89"), CdnEditorPure.EditOp.Edit("185.25.50.89", "185.25.50.90")) ==
                CdnEditorPure.EditResult(listOf("185.25.50.90"), null) &&
                CdnEditorPure.editIps(listOf("185.25.50.89"), CdnEditorPure.EditOp.Edit("1.2.3.4", "1.2.3.5")).errorFa
                    ?.startsWith("آی‌پی پیدا نشد") == true &&
                CdnEditorPure.editIps(listOf("185.25.50.89", "185.25.50.90"), CdnEditorPure.EditOp.Edit("185.25.50.89", "185.25.50.90")).errorFa
                    ?.startsWith("این آی‌پی قبلاً اضافه شده") == true &&
                CdnEditorPure.editIps(listOf("185.25.50.89"), CdnEditorPure.EditOp.Edit("185.25.50.89", "bad")).errorFa
                    ?.startsWith("آی‌پی نامعتبر") == true)
        check("(H) delete removes exactly that IP; reset restores the scanned defaults (never a blank list when the scan had values)",
            CdnEditorPure.editIps(listOf("185.25.50.89", "185.25.50.90"), CdnEditorPure.EditOp.Delete("185.25.50.89")) ==
                CdnEditorPure.EditResult(listOf("185.25.50.90"), null) &&
                CdnEditorPure.editIps(listOf("9.9.9.9"), CdnEditorPure.EditOp.Reset, listOf("185.25.50.89")) ==
                    CdnEditorPure.EditResult(listOf("185.25.50.89"), null) &&
                CdnEditorPure.editIps(listOf("9.9.9.9"), CdnEditorPure.EditOp.Reset, emptyList()) ==
                    CdnEditorPure.EditResult(emptyList(), null))
        check("(H) the SNI is validated the same way (hostname format; empty = default)",
            CdnEditorPure.validateSni("") == null &&
                CdnEditorPure.validateSni("a277.b.akamai.net") == null &&
                CdnEditorPure.validateSni("not a host!!")?.startsWith("نام میزبان معتبر نیست") == true)
        check("(H) user values feed the pair-verify FIRST, scanned after, de-duplicated — a typo cannot poison the dial (it fails the TLS + meek-probe check)",
            CdnEditorPure.userCandidatesFirst(listOf("185.25.50.89"), listOf("185.25.50.89", "151.101.1.1")) ==
                listOf("185.25.50.89", "151.101.1.1"))
        check("(H) persistence round-trip: encode -> parse returns the same list",
            CdnEditorPure.parseIps(CdnEditorPure.encodeIps(listOf("185.25.50.89", "151.101.1.1"))) ==
                listOf("185.25.50.89", "151.101.1.1") &&
                CdnEditorPure.encodeIps(listOf("185.25.50.89", "185.25.50.89", " ")) == "185.25.50.89")
        check("(H) wiring: per-provider user-IP keys live inside the existing prefs file, and the settings rows open the editor (not a read-only info dialog)",
            optionsPure.contains("PREF_USER_EDGE_AKAMAI = \"psiphon_user_edge_akamai\"") &&
                optionsPure.contains("PREF_USER_EDGE_FASTLY") &&
                optionsPure.contains("PREF_USER_EDGE_BUNNY") &&
                options.contains("fun userEdgeIpsForProvider") &&
                options.contains("fun setUserEdgeIpsForProvider") &&
                home.contains("private fun showCdnIpEditor(") &&
                home.contains("showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_AKAMAI, \"Akamai\")") &&
                home.contains("showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_FASTLY, \"Fastly\")") &&
                home.contains("showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_BUNNY, \"Bunny\")"))
        check("(H) wiring: the CDN-protocol + TLS-profile rows exist in the cdn option list (and in the settings page)",
            methodsPure.contains("PsiphonOptionsPure.PREF_CDN_PROTOCOLS") &&
                methodsPure.contains("PsiphonOptionsPure.PREF_TLS_PROFILE") &&
                home.contains("\"cdnprotocols\"") && home.contains("\"tlsprofile\"") &&
                options.contains("fun cdnProtocols") && options.contains("fun setCdnProtocols") &&
                options.contains("fun tlsProfile") && options.contains("fun setTlsProfile"))

        // ---------- (J). failed connect with user values ----------
        check("(J) user pairs lead, scanned pairs follow, de-duplicated",
            UserValuesFlowPure.orderPairsFirst(
                listOf(pair("185.25.50.89", "a277.b.akamai.net")),
                listOf(pair("185.25.50.89", "a277.b.akamai.net"), pair("151.101.1.1", "j.sni.global.fastly.net"))) ==
                listOf(pair("185.25.50.89", "a277.b.akamai.net"), pair("151.101.1.1", "j.sni.global.fastly.net")))
        check("(J) the dialog is owed ONLY when the connect failed AND user values were in the dial AND a scan confirmed they are dead",
            UserValuesFlowPure.needsDialog(true, true, true) &&
                !UserValuesFlowPure.needsDialog(false, true, true) &&
                !UserValuesFlowPure.needsDialog(true, false, true) &&
                !UserValuesFlowPure.needsDialog(true, true, false))
        check("(J) the dialog names the exact failing section (Akamai / Fastly / Bunny / edge) and offers the auto-scan",
            UserValuesFlowPure.dialogFa("اکامای").contains("اکامای") &&
                UserValuesFlowPure.dialogFa("اکامای").contains("اسکن خودکار") &&
                UserValuesFlowPure.dialogEn("Akamai").contains("Akamai"))
        check("(J) Confirm REPLACES the user's values with the scanned ones; Cancel leaves them byte-identical",
            UserValuesFlowPure.applyDecision(true, listOf("185.25.50.89"), listOf("151.101.1.1")) ==
                listOf("151.101.1.1") &&
                UserValuesFlowPure.applyDecision(false, listOf("185.25.50.89"), listOf("151.101.1.1")) ==
                    listOf("185.25.50.89"))
        check("(J) wiring: the connect arms the pending dialog after a failed user-values dial, and the home shows it after the failed connect",
            psiphon.contains("var pendingUserValuesDialogFa: String") &&
                psiphon.contains("var lastAttemptUsedUserValues: Boolean") &&
                psiphon.contains("fun maybeArmUserValuesDialog") &&
                psiphon.contains("UserValuesFlowPure.dialogFa(display)") &&
                psiphon.contains("fun replaceUserValuesWithScan") &&
                home.contains("private fun showUserValuesDialog()") &&
                home.contains("showUserValuesDialog()"))

        // ---------- (K). the probe gate over 443 too ----------
        check("(K) the gate passes when EITHER the port-80 or the port-443 probe carries traffic; a dead tunnel fails both",
            ProbeGatePure.gatePass(true, false) && ProbeGatePure.gatePass(false, true) &&
                ProbeGatePure.gatePass(true, true) && !ProbeGatePure.gatePass(false, false))
        check("(K) the 443 probe is HTTPS to a generate_204 host; the probe sends NO auth (B10)",
            ProbeGatePure.HTTPS_PROBE_HOSTS.contains("www.gstatic.com") &&
                ProbeGatePure.HTTPS_PROBE_PATH == "/generate_204" &&
                !ProbeGatePure.PROBE_SENDS_AUTH)
        // UPDATED for v1.41: the judge's socksConnect now also passes the
        // look-bounded timeout (timeoutMs = JudgeEvidencePure.socksConnectMs(...)).
        check("(K) wiring: the service probes 443/HTTPS through the SOCKS proxy with no auth, and the judge downloads over 443 (UPDATED for v1.41)",
            connVerify.contains("fun httpsProbeThroughSocks(") &&
                connVerify.contains("socksConnect(ctx, port, host, 443, noAuth = true)") &&
                connVerify.contains("fun downloadThroughSocks(") &&
                connVerify.contains("socksConnect(ctx, port, \"speed.cloudflare.com\", 443, noAuth = true,\n                timeoutMs = JudgeEvidencePure.socksConnectMs(timeoutMs))") &&
                service.contains("ConnVerify.httpsProbeThroughSocks(this, port)"))

        // ---------- (B2). UDP via udpgw + TUN-first ----------
        check("(B2) the TUN values are MahsaNG's verbatim (10.0.0.1/24, DNS = gateway 10.0.0.2, MTU 1500, setVpnMode(true), udpgw 127.0.0.1:7300)",
            UdpGwPure.TUN_ADDRESS == "10.0.0.1" && UdpGwPure.TUN_PREFIX == 24 &&
                UdpGwPure.TUN_GATEWAY == "10.0.0.2" && UdpGwPure.TUN_MTU == 1500 &&
                UdpGwPure.VPN_MODE && UdpGwPure.TUN_DNS_SERVERS == listOf("10.0.0.2") &&
                UdpGwPure.UDPGW_SERVER_ADDRESS == "127.0.0.1:7300")
        check("(B2) wiring: the service builds the TUN FIRST in startOneTunnel with setVpnMode(true), and onConnected reuses it",
            service.contains("t.setVpnMode(true)") &&
                service.contains("TUN created before Psiphon dial (fd=") &&
                service.contains("if (tunFd < 0)") &&
                service.contains("establishTun()") &&
                !service.contains("TUN created after Psiphon connected (fd="))

        // ---------- (v). version stamps ----------
        check("(v) manifest 1.47 / 48 (UPDATED for v1.47)", manifest.contains("android:versionCode=\"51\"") && manifest.contains("android:versionName=\"1.50\""))
        check("(v) build.sh 1.40 / freenet-140 (UPDATED for v1.40)",
            buildSh.contains("v1.50, code 51") && buildSh.contains("VER=1.50") && buildSh.contains("/workspace/work/freenet-150/out") &&
                buildSh.contains("/workspace/work/freenet-150/build") && buildSh.contains("/workspace/work/freenet-150/debug.keystore"))
        check("(v) About fallback 1.47 (UPDATED for v1.47)",
            home.contains("?: \"1.50\"") && home.contains("} catch (_: Exception) { \"1.50\" }"))
        check("(v) the v1.39 pure module lists every section (A–K) and the intentional differences kept",
            v139.contains("MahsaPortPure") && v139.contains("FastConnectPure") &&
                v139.contains("TestedAdmissionPure") && v139.contains("FreeportJudgePure") &&
                v139.contains("DemotionBitePure") && v139.contains("ScanGatePure") &&
                v139.contains("CdnEditorPure") && v139.contains("UserValuesFlowPure") &&
                v139.contains("ProbeGatePure") && v139.contains("ServerListPure") &&
                v139.contains("SniPinPure") && v139.contains("UdpGwPure") &&
                v139.contains("CdnProtocolPure") &&
                v139.contains("Intentional differences KEPT"))

        println("== TestV139Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
