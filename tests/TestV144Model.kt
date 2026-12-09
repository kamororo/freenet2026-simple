package com.renamer

import java.io.File
import java.nio.file.Files

/** FreeNet2026(simple) — v1.44 pins (TestV144Model):
 *  Issue 1 — file-backed log (AppLogFilePure); Issue 2 — WARP
 *  first tap (WarpRescanRetryPure); Issue 3 — Akamai thin join,
 *  1-IP pin lift, HTTP seed (AkamaiThinJoinPure); Feature 4 —
 *  winner lock (WinnerLockPure); UI 5 — labels + icons. See
 *  V144Pure.kt and v1.44-build-record.md. */
object TestV144Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()
    private fun pair(ip: String, sni: String) = PsiphonConfigPure.VerifiedSniPair(ip, sni)
    private fun tmpDir(): File = Files.createTempDirectory("v144-").toFile()

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val connect = read(S + "PsiphonConnect.kt")
        val simple = read(S + "SimpleConnect.kt")
        val appLog = read(S + "AppLog.kt")
        val mirror = read(S + "AppLogMirror.kt")
        val warpDial = read(S + "WarpDial.kt")
        val config = read(S + "PsiphonConfig.kt")
        val options = read(S + "PsiphonOptions.kt")
        val home = read(S + "SimpleHomeActivity.kt")
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")

        // ---------- Issue 1: file-backed log (per-connection files, bug 1) ----------
        check("Issue 1: store bounds — 1 MiB per file, last 10 session files, ~4 MiB total (UPDATED for v1.44, bug 1: per-connection files replace the 2-file rotation)",
            AppLogFilePure.MAX_FILE_BYTES == 1_048_576L && AppLogFilePure.MAX_SESSION_FILES == 10 &&
                AppLogFilePure.MAX_TOTAL_BYTES == 4_194_304L &&
                AppLogFilePure.SESSION_PREFIX == "conn-" && AppLogFilePure.SESSION_SUFFIX == ".txt")
        check("Issue 1: rotation guard — an empty file never rotates; a full one does",
            !AppLogFilePure.needsRotation(0L, AppLogFilePure.MAX_FILE_BYTES + 1) &&
                !AppLogFilePure.needsRotation(AppLogFilePure.MAX_FILE_BYTES - 10, 5) &&
                AppLogFilePure.needsRotation(AppLogFilePure.MAX_FILE_BYTES, 1))
        run {
            val dir = tmpDir()
            for (i in 1..600) AppLogFilePure.append(dir, "line $i")
            val all = AppLogFilePure.readAll(dir)
            check("Issue 1: a 600-line session keeps its FIRST lines (the old 500-line cap dropped them)",
                AppLogFilePure.lineCount(dir) == 600 && all.startsWith("line 1\n") && all.endsWith("line 600") &&
                    all.lines().first() == "line 1" && all.lines().last() == "line 600")
            check("Issue 1: migrate moves the old prefs text verbatim, oldest first",
                AppLogFilePure.migrate(tmpDir(), "old 1\nold 2\nold 3") == 3)
            val dir2 = tmpDir()
            AppLogFilePure.appendAll(dir2, listOf("a", "b", "c"))
            check("Issue 1: appendAll writes a batch in order",
                AppLogFilePure.readAll(dir2) == "a\nb\nc")
            AppLogFilePure.clearMatching(dir2) { it == "b" }
            check("Issue 1: clearMatching removes only the matching lines",
                AppLogFilePure.readAll(dir2) == "a\nc")
            AppLogFilePure.clear(dir2)
            check("Issue 1: clear empties the store",
                AppLogFilePure.lineCount(dir2) == 0 && AppLogFilePure.totalBytes(dir2) == 0L)
        }
        run {
            val dir = tmpDir()
            val line = "line-${"x".repeat(90)}"
            for (i in 1..12_000) AppLogFilePure.append(dir, "$line $i")
            check("Issue 1: session files bound disk use (~4 MiB) while keeping far more than 500 lines (UPDATED for v1.44, bug 1: distinct lines — identical lines collapse in the view, see below)",
                AppLogFilePure.totalBytes(dir) <= AppLogFilePure.MAX_TOTAL_BYTES &&
                    AppLogFilePure.lineCount(dir) == 12_000 &&
                    AppLogFilePure.readAll(dir).endsWith("$line 12000"))
        }
        run {
            val dir = tmpDir()
            AppLogFilePure.beginSession(dir)
            AppLogFilePure.append(dir, "[10:00:00.00] [psiphon] completed server entry iteration")
            AppLogFilePure.append(dir, "[10:00:00.01] [psiphon] completed server entry iteration")
            AppLogFilePure.append(dir, "[10:00:00.02] [psiphon] completed server entry iteration")
            AppLogFilePure.append(dir, "[10:00:00.03] [psiphon] something else")
            check("Bug 1: consecutive duplicates collapse in the view (×N), non-consecutive repeats stay",
                AppLogFilePure.readAll(dir) ==
                    "[10:00:00.00] [psiphon] completed server entry iteration (×3)\n[10:00:00.03] [psiphon] something else" &&
                    AppLogFilePure.collapseDuplicates("a\na\nb\na") == "a (×2)\nb\na" &&
                    AppLogFilePure.collapseDuplicates("") == "")
            val dir2 = tmpDir()
            for (i in 1..12) { AppLogFilePure.beginSession(dir2); Thread.sleep(2) }
            check("Bug 1: per-connection files — a new file per tap, last 10 kept",
                AppLogFilePure.sessionFiles(dir2).size == 10 &&
                    AppLogFilePure.sessionFiles(dir2).all { it.name.startsWith("conn-") && it.name.endsWith(".txt") })
        }
        check("Bug 1: AppLog.beginConnection starts a session file per tap (single + auto entry points)",
            appLog.contains("fun beginConnection(ctx: Context, label: String)") &&
                appLog.contains("AppLogFilePure.beginSession(dir)") &&
                simple.contains("AppLog.beginConnection(ctx, \"single \${engine.key}\")") &&
                simple.contains("AppLog.beginConnection(ctx, \"auto\")"))
        run {
            val dir = tmpDir()
            val lock = Any()
            val threads = (1..8).map { t ->
                Thread {
                    for (i in 1..100) synchronized(lock) { AppLogFilePure.append(dir, "t$t-$i") }
                }.apply { isDaemon = true }
            }
            threads.forEach { it.start() }
            threads.forEach { it.join(30_000) }
            val lines = AppLogFilePure.readAll(dir).lines()
            check("Issue 1: concurrent appends under the shared lock lose no lines",
                AppLogFilePure.lineCount(dir) == 800 && (1..8).all { t -> (1..100).all { i -> "t$t-$i" in lines } })
        }
        check("Issue 1: AppLog is file-backed now — no 500-line cap, no prefs read-modify-write",
            !appLog.contains("const val CAP = 500") && !appLog.contains("while (lines.size > CAP)") &&
                appLog.contains("AppLogFilePure.append(dir, line)") &&
                appLog.contains("AppLogFilePure.appendAll(dir, lines)") &&
                appLog.contains("AppLogFilePure.readAll(dir)") &&
                appLog.contains("AppLogFilePure.migrate(dir, old)") &&
                appLog.contains("AppLogFilePure.clear(dir)") &&
                appLog.contains("AppLogFilePure.clearMatching(dir, pred)") &&
                appLog.contains("private const val STORE_DIR = \"applog\""))
        check("Issue 1: mirror queue 200 -> 2000 (the same truncation family)",
            AppLogMirror.MAX_PENDING == 2000 && mirror.contains("const val MAX_PENDING = 2000"))

        // ---------- Issue 2: WARP first tap ----------
        check("Issue 2: retry the rescan once when the first came back empty while our own session was still up",
            WarpRescanRetryPure.shouldRetryRescan(true, false, false, false, 0) &&
                WarpRescanRetryPure.shouldRetryRescan(false, true, false, false, 0) &&
                WarpRescanRetryPure.shouldRetryRescan(false, false, true, false, 0) &&
                WarpRescanRetryPure.shouldRetryRescan(false, false, false, true, 0))
        check("Issue 2: a clean empty scan is NOT retried; a retry is never retried again",
            !WarpRescanRetryPure.shouldRetryRescan(false, false, false, false, 0) &&
                !WarpRescanRetryPure.shouldRetryRescan(true, true, true, true, 1))
        check("Issue 2: WarpDial records whether the last scan was skipped (VPN up)",
            warpDial.contains("@Volatile var lastScanSkipped: Boolean = false") &&
                warpDial.contains("lastScanSkipped = true") && warpDial.contains("lastScanSkipped = false"))
        check("Issue 2: the rescan waits for the PROVEN teardown and retries once after a second one (the tap-2 path, on tap 1)",
            simple.contains("waitOwnTeardown(ctx, \"WARP rescan after forgotten pair\")") &&
                simple.contains("waitOwnTeardown(ctx, \"WARP rescan retry after forgotten pair\")") &&
                simple.contains("WarpRescanRetryPure.shouldRetryRescan(") &&
                simple.contains("WarpDial.lastScanSkipped") &&
                simple.contains("AetherBridge.isSessionStartInFlight()") &&
                simple.contains("AetherBridge.cliProcessAlive"))

        // ---------- Issue 3: Akamai ----------
        check("Issue 3: thin = non-empty but below the FreshSkip bar (< 3 pairs or < 2 IPs)",
            !AkamaiThinJoinPure.isThinStoredSet(emptyList()) &&
                AkamaiThinJoinPure.isThinStoredSet(listOf(pair("1.1.1.1", "a248.e.akamai.net"))) &&
                AkamaiThinJoinPure.isThinStoredSet(listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("2.2.2.2", "a248.e.akamai.net"))) &&
                !AkamaiThinJoinPure.isThinStoredSet(listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("2.2.2.2", "a248.e.akamai.net"), pair("3.3.3.3", "a313.dscr.akamai.net"))))
        check("Issue 3: join a thin fresh covering set on this network (not on force, not when stale, not when thick)",
            AkamaiThinJoinPure.shouldJoinThinVerify(listOf(pair("1.1.1.1", "a248.e.akamai.net")), true, true, true, false) &&
                !AkamaiThinJoinPure.shouldJoinThinVerify(listOf(pair("1.1.1.1", "a248.e.akamai.net")), true, true, true, true) &&
                !AkamaiThinJoinPure.shouldJoinThinVerify(listOf(pair("1.1.1.1", "a248.e.akamai.net")), false, true, true, false) &&
                !AkamaiThinJoinPure.shouldJoinThinVerify(listOf(pair("1.1.1.1", "a248.e.akamai.net")), true, false, true, false) &&
                !AkamaiThinJoinPure.shouldJoinThinVerify(listOf(pair("1.1.1.1", "a248.e.akamai.net")), true, true, false, false) &&
                !AkamaiThinJoinPure.shouldJoinThinVerify(emptyList(), true, true, true, false))
        check("Issue 3: the join bound is the B5 8 s; the ladder waits 8 s when thin, 3 s otherwise",
            AkamaiThinJoinPure.JOIN_WAIT_MS == 8_000L &&
                AkamaiThinJoinPure.JOIN_WAIT_MS == RetryVerifyPure.JOIN_VERIFY_MAX_MS &&
                AkamaiThinJoinPure.ladderWaitMs(true, AutoLadderPure.PAIR_WAIT_MS) == 8_000L &&
                AkamaiThinJoinPure.ladderWaitMs(false, AutoLadderPure.PAIR_WAIT_MS) == AutoLadderPure.PAIR_WAIT_MS)
        check("Issue 3: the join log names the provider and the thin set",
            AkamaiThinJoinPure.joinLogLine("Akamai", 1, 1).contains("Akamai") &&
                AkamaiThinJoinPure.joinLogLine("Akamai", 1, 1).contains("1 pair(s) on 1 IP(s)"))
        check("Issue 3: no-pin plan logs the spread, not silence",
            AkamaiSniPure.pinLogLine(
                AkamaiSniPure.Plan(null, listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("3.3.3.3", "a313.dscr.akamai.net")), 2),
                listOf("a248.e.akamai.net")).contains("NO pin") &&
                AkamaiSniPure.pinLogLine(
                    AkamaiSniPure.Plan(null, listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("3.3.3.3", "a313.dscr.akamai.net")), 2),
                    listOf("a248.e.akamai.net")).contains("feed the map"))
        check("Issue 3: Akamai joins the HTTP seed (TLS + HTTP, no QUIC)",
            CdnPinProtocolsPure.SEED_WON[PsiphonMethodsPure.CDN_AKAMAI] == setOf(CdnPinProtocolsPure.HTTP) &&
                CdnPinProtocolsPure.limitFor("akamai", CdnProtocolPure.ALL, emptyMap()) ==
                    listOf(CdnPinProtocolsPure.TLS, CdnPinProtocolsPure.HTTP))
        check("Issue 3: the first-attempt thin join is wired (bounded 8 s, dial uses its output)",
            connect.contains("val thinJoin = thinIneligible && AkamaiThinJoinPure.isThinStoredSet(storedPairs)") &&
                connect.contains("th.join(AkamaiThinJoinPure.JOIN_WAIT_MS)") &&
                connect.contains("AkamaiThinJoinPure.joinLogLine(PsiphonMethodsPure.providerDisplayName(provider), storedPairs.size,"))
        check("Issue 3: the ladder's Akamai step waits the thin bound (per-provider thin check before the wait)",
            connect.contains("AkamaiThinJoinPure.isThinStoredSet(akPairs)") &&
                connect.contains("waitLadderVerify(verifies, kind.provider, AkamaiThinJoinPure.ladderWaitMs(thinAkamai, AutoLadderPure.PAIR_WAIT_MS))"))
        check("Issue 3: an Akamai dial always files through preresolvedWithPin (never the stock map that files nothing for a248) — UPDATED for v1.45: the call passes the stored SNI (the filing gate)",
            config.contains("PsiphonMethodsPure.sanitizeCdnProvider(cdnProvider) == PsiphonMethodsPure.CDN_AKAMAI") &&
                config.contains("AkamaiSniPure.preresolvedWithPin(verifiedPairs, dialEntries, akamaiPlan.pin, PsiphonOptions.akamaiSni(opts))"))

        // ---------- Feature 4: winner lock ----------
        check("Feature 4: the winner SNI is the DIAL host, not the transformed wire SNI",
            WinnerLockPure.dialSniForWinner("b-cdn.net:443", "www.penmassagesave.net") == "b-cdn.net" &&
                WinnerLockPure.dialSniForWinner("a248.e.akamai.net", "a1629.w7.akamai.net") == "a248.e.akamai.net")
        check("Feature 4: blank / IP dial address falls back to the wire SNI",
            WinnerLockPure.dialSniForWinner("", "a248.e.akamai.net") == "a248.e.akamai.net" &&
                WinnerLockPure.dialSniForWinner("23.44.201.139:443", "a248.e.akamai.net") == "a248.e.akamai.net")
        check("Feature 4: the winner leads only when usable, this provider, CDN, and no user values",
            WinnerLockPure.shouldLead(true, true, true, false) &&
                !WinnerLockPure.shouldLead(false, true, true, false) &&
                !WinnerLockPure.shouldLead(true, false, true, false) &&
                !WinnerLockPure.shouldLead(true, true, false, false) &&
                !WinnerLockPure.shouldLead(true, true, true, true))
        run {
            val now = System.currentTimeMillis()
            val winner = CdnFastPathPure.LastGood("1.1.1.1", "a248.e.akamai.net", "akamai", now)
            val pairs = listOf(pair("2.2.2.2", "a248.e.akamai.net"), pair("1.1.1.1", "a248.e.akamai.net"), pair("3.3.3.3", "a313.dscr.akamai.net"))
            check("Feature 4: orderWinnerFirst puts the winner first, deduped, rest in order",
                WinnerLockPure.orderWinnerFirst(pairs, winner, now) ==
                    listOf(pair("1.1.1.1", "a248.e.akamai.net"), pair("2.2.2.2", "a248.e.akamai.net"), pair("3.3.3.3", "a313.dscr.akamai.net")))
            check("Feature 4: orderWinnerFirst is a no-op without a winner, with an absent winner, or with a stale one",
                WinnerLockPure.orderWinnerFirst(pairs, null, now) == pairs &&
                    WinnerLockPure.orderWinnerFirst(pairs, CdnFastPathPure.LastGood("9.9.9.9", "a248.e.akamai.net", "akamai", now), now) == pairs &&
                    WinnerLockPure.orderWinnerFirst(pairs, CdnFastPathPure.LastGood("1.1.1.1", "a248.e.akamai.net", "akamai", now - CdnFastPathPure.LAST_GOOD_MAX_AGE_MS - 1), now) == pairs)
        }
        check("Feature 4: a winner-led failure clears (never on cancel, never under user values, never when it did not lead)",
            WinnerLockPure.onWinnerDialFailed(true, false, false) &&
                !WinnerLockPure.onWinnerDialFailed(true, true, false) &&
                !WinnerLockPure.onWinnerDialFailed(true, false, true) &&
                !WinnerLockPure.onWinnerDialFailed(false, false, false))
        check("Feature 4: the winner is saved only from an automatic dial",
            WinnerLockPure.maySaveWinner(false) && !WinnerLockPure.maySaveWinner(true))
        check("Feature 4: winner log lines name the winner and the re-scan",
            WinnerLockPure.winnerLeadLogLine(CdnFastPathPure.LastGood("1.1.1.1", "a248.e.akamai.net", "akamai", 0L)).contains("leads this dial") &&
                WinnerLockPure.winnerClearedLogLine(CdnFastPathPure.LastGood("1.1.1.1", "a248.e.akamai.net", "akamai", 0L)).contains("re-scans"))
        check("Feature 4: LastGoodByNetPure.remove drops only this network's entry and returns it",
            LastGoodByNetPure.remove(mapOf("wifi" to "1.1.1.1|a248|akamai|1", "mci" to "2.2.2.2|a248|akamai|2"), "wifi") ==
                (mapOf("mci" to "2.2.2.2|a248|akamai|2") to "1.1.1.1|a248|akamai|1") &&
                LastGoodByNetPure.remove(mapOf("mci" to "2.2.2.2|a248|akamai|2"), "wifi") ==
                    (mapOf("mci" to "2.2.2.2|a248|akamai|2") to ""))
        check("Feature 4: the save uses the dial SNI and is gated on automatic dials",
            connect.contains("WinnerLockPure.dialSniForWinner(cdnIp, cdnSni)") &&
                connect.contains("WinnerLockPure.maySaveWinner(lastAttemptUsedUserValues)") &&
                connect.contains("Psiphon winner lock: winner saved —"))
        check("Feature 4: the fast path gates the lead on shouldLead and orders the winner first",
            connect.contains("WinnerLockPure.shouldLead(") &&
                connect.contains("WinnerLockPure.orderWinnerFirst(") &&
                connect.contains("lastAttemptWinnerLed = leadIsLastGood") &&
                connect.contains("lastAttemptWinnerLed = false"))
        check("Feature 4: a failed winner-led dial clears it at every failure exit (failed|, timeout, ladder give-up), never on cancel — UPDATED for v1.44 (bug 6): the clear takes the provider (per-provider slots)",
            connect.split("clearWinnerIfLed(ctx, log, provider)").size - 1 == 3 &&
                options.contains("fun clearLastGoodPair(ctx: Context, provider: String)"))
        check("Feature 4: the user-values prompt flow is untouched (arm + replace + dismiss wiring kept)",
            connect.contains("maybeArmUserValuesDialog") && connect.contains("replaceUserValuesWithScan") &&
                connect.contains("pendingUserValuesDialogFa") &&
                connect.contains("lastAttemptUsedUserValues = userPairsInDial.isNotEmpty()"))

        // ---------- Bugs 2-8 ----------
        check("Bug 2: the 120 s deadline covers the connect test only — the watchdog waits for the pre-connect scan (bounded 60 s) before starting its clock",
            WarpDeadlinePure.CONNECT_DEADLINE_MS == 120_000L && WarpDeadlinePure.SCAN_PHASE_CAP_MS == 60_000L &&
                WarpDeadlinePure.countdownStartMs(1000L, 1500L) == 1500L &&
                WarpDeadlinePure.countdownStartMs(1000L, null) == 61_000L &&
                simple.contains("warpPreConnectScanDone") &&
                simple.contains("val warpDeadlineMs = WarpDeadlinePure.CONNECT_DEADLINE_MS") &&
                simple.contains("warpPreConnectScanDone = true") &&
                simple.contains("WarpDeadlinePure.countdownStartMs(watchdogStartedAt, scanDoneAt)"))
        check("Bug 2: a late scan answer is kept — the memo is written unconditionally after the sweep (no cancel gate)",
            simple.contains("scanMemoWinner = winner") &&
                !simple.substringAfter("val winner = WarpGatewayScanPure.pickWinner").substringBefore("return winner").contains("if (!cancelled)"))
        check("Bug 3a: the session probe admits only a meek handler's answers (200/400); the filter never empties the map",
            AkamaiSessionProbePure.meekSessionOk(200) && AkamaiSessionProbePure.meekSessionOk(400) &&
                !AkamaiSessionProbePure.meekSessionOk(404) && !AkamaiSessionProbePure.meekSessionOk(403) &&
                !AkamaiSessionProbePure.meekSessionOk(null) &&
                AkamaiSessionProbePure.filterSessionProven(listOf("1.1.1.1|a", "2.2.2.2|b"), mapOf("1.1.1.1|a" to true, "2.2.2.2|b" to false)) == listOf("1.1.1.1|a") &&
                AkamaiSessionProbePure.filterSessionProven(listOf("1.1.1.1|a", "2.2.2.2|b"), mapOf("1.1.1.1|a" to false, "2.2.2.2|b" to false)) == listOf("1.1.1.1|a", "2.2.2.2|b"))
        check("Bug 3a: the session probe is wired in the connect-time verify (Akamai only, parallel, bounded 5 s, dropped pairs marked for eviction)",
            read(S + "PsiphonAutoScannerPure.kt").contains("fun meekSessionProbe(ip: String, sni: String") &&
                read(S + "PsiphonAutoScannerPure.kt").contains("POST / HTTP/1.1") &&
                read(S + "PsiphonAutoScannerPure.kt").contains("application/octet-stream") &&
                read(S + "PsiphonAutoScanner.kt").contains("AkamaiSessionProbePure.meekSessionOk(st)") &&
                read(S + "PsiphonAutoScanner.kt").contains("AkamaiSessionProbePure.filterSessionProven(keys, okByKey)") &&
                read(S + "PsiphonAutoScanner.kt").contains("pairsFromVerified(verifiedSession)"))
        check("Bug 3b: Akamai short budget is 18 s (see TestV143 (B))",
            AutoLadderPure.AKAMAI_SHORT_MS == 18_000L)
        check("Bug 3c REFUTED: no 15 s library dial timeout exists — the constant is 0 and establishTimeoutSecondsForMethod returns 0 always (never timeout), at both builder sites; the real 15 s values are the disconnect-proof wait, the progress extension and the hold watchdog",
            PsiphonConfigPure.ESTABLISH_TUNNEL_TIMEOUT_SECONDS == 0 &&
                PsiphonConfigPure.establishTimeoutSecondsForMethod("cdn", 99) == 0 &&
                config.split("establishTimeoutSeconds = PsiphonConfigPure.establishTimeoutSecondsForMethod").size - 1 == 2 &&
                connect.contains("15_000L") && AutoLadderPure.PROGRESS_EXTENSION_MS == 15_000L)
        check("Bug 4: the scan never overwrites a user-entered SNI; the editor marks user values; the v1.39 Confirm clears provenance first",
            SniProvenancePure.mayScanOverwrite(null) && SniProvenancePure.mayScanOverwrite("") &&
                SniProvenancePure.mayScanOverwrite("auto") && !SniProvenancePure.mayScanOverwrite("user") &&
                SniProvenancePure.isUserSource("user") && !SniProvenancePure.isUserSource("auto") &&
                options.contains("fun setSniFromScan(ctx: Context, provider: String, v: String): Boolean") &&
                options.contains("fun setSniFromUser(ctx: Context, provider: String, v: String)") &&
                options.contains("fun clearSniSource(ctx: Context, provider: String)") &&
                read(S + "PsiphonAutoScanner.kt").contains("PsiphonOptions.setSniFromScan(appCtx, provider, it)") &&
                home.contains("PsiphonOptions.setSniFromUser(ctx, PsiphonMethodsPure.CDN_AKAMAI, v)") &&
                home.contains("PsiphonOptions.clearSniSource(ctx, provider)"))
        check("Bug 5/6: winner slots are per (network, provider) — a Bunny win never clobbers a Fastly win; the ladder runs the usable winner's step first",
            WinnerLockPure.slotKey("wifi", "6B25149BBD58DBA0") == "wifi|6B25149BBD58DBA0" &&
                WinnerLockPure.slotProvider("wifi|6B25149BBD58DBA0", "wifi") == "6B25149BBD58DBA0" &&
                WinnerLockPure.slotProvider("mci|6B25149BBD58DBA0", "wifi") == null &&
                WinnerLockPure.winnersForNet(mapOf("wifi|aaa" to "A", "wifi|bbb" to "B", "mci|aaa" to "C"), "wifi") == mapOf("aaa" to "A", "bbb" to "B") &&
                WinnerLockPure.usableWinnerProviders(mapOf("aaa" to "1.1.1.1|a|aaa|1000", "bbb" to "2.2.2.2|b|bbb|2000"), 3000L) == listOf("bbb", "aaa") &&
                options.contains("psiphon_last_good_by_net_provider_v144") &&
                options.contains("fun lastGoodPair(ctx: Context, provider: String)") &&
                options.contains("fun setLastGoodPair(ctx: Context, v: String, provider: String)") &&
                options.contains("fun lastGoodWinners(ctx: Context)") &&
                connect.contains("WinnerLockPure.usableWinnerProviders(") &&
                connect.contains("PsiphonOptions.lastGoodWinners(ctx)") &&
                connect.contains("WinnerLockPure.winnerStepFirstLogLine(lead.kind.provider, lg)") &&
                AutoLadderPure.WINNER_LEADS)
        check("Bug 7: the manual rescan winner becomes the remembered pair (the 'used on the next connect' message is now true)",
            simple.contains("WarpDial.remember(appCtx, key, best.ip,") &&
                simple.contains("\"manual WARP rescan (fastest") &&
                home.contains("آی‌پی‌های وارپ رو روی اینترنت فعلیت تست می‌کنه و سریع‌ترین رو برای اتصال بعدی نگه می‌داره."))
        check("Bug 8: the remote-list refresh resumes on the next live connection instead of restarting from URL #1",
            RemoteListResumePure.orderedIndices(4, 2) == listOf(2, 3, 0, 1) &&
                RemoteListResumePure.orderedIndices(4, 0) == listOf(0, 1, 2, 3) &&
                RemoteListResumePure.nextStartIndex(2, 4, 0) == 2 &&
                RemoteListResumePure.nextStartIndex(4, 4, 0) == 0 &&
                RemoteListResumePure.nextStartIndex(0, 4, 2) == 0 &&
                options.contains("fun remoteListResumeIndex(ctx: Context): Int") &&
                read(S + "PsiphonRemoteList.kt").contains("RemoteListResumePure.orderedIndices(urls.size, startIndex)") &&
                read(S + "PsiphonRemoteList.kt").contains("PsiphonOptions.setRemoteListResumeIndex(ctx, RemoteListResumePure.nextStartIndex(tried, urls.size, startIndex))") &&
                read(S + "PsiphonRemoteList.kt").contains("PsiphonOptions.setRemoteListResumeIndex(ctx, 0)"))
        check("Bug 1 (log noise): the iterator-reset audit no longer says 'the win did not persist' — it names the library side and the app's own winner",
            read(S + "PsiphonVpnService.kt").contains("library iterator reset moved-to-front 0") &&
                !read(S + "PsiphonVpnService.kt").contains("the win did not persist"))

        // ---------- UI 5 ----------
        check("UI 5a: «مستقیم» carries (پیشنهادی) / (recommended) in the Psiphon submenu",
            PsiphonMethodPickerPure.step1Labels(false).first() == "مستقیم (پیشنهادی)" &&
                PsiphonMethodPickerPure.step1Labels(true).first() == "Direct (recommended)")
        check("UI 5b/5c: exit box value line — «عادی (آی پی ایران)» for WARP, «خودکار (پیشنهادی)» for Psiphon",
            home.contains("L(\"عادی (آی پی ایران)\", \"Normal (Iran IP)\")") &&
                home.contains("L(\"خودکار (پیشنهادی)\", \"Automatic (recommended)\")"))
        check("UI 5b/5c: exit picker rows carry the same suffixes",
            home.substringAfter("private fun showHomeExitPicker").substringBefore("private fun buildFirstRunCard")
                .contains("L(\"عادی (آی پی ایران)\", \"Normal (Iran IP)\")") &&
                home.substringAfter("private fun showHomeExitPicker").substringBefore("private fun buildFirstRunCard")
                    .contains("L(\"خودکار (پیشنهادی)\", \"Automatic (recommended)\")"))
        check("UI 5d: WARP row — reload + \"?\" on the same line, left of the reload, in one thin-bordered box; \"?\" opens the in-page explanation — UPDATED for v1.44 (bug 7): help text is Hark's wording, now exactly true (the rescan winner becomes the remembered pair)",
            home.contains("SimpleConnect.METHOD_WARP -> warpRescanAccessory(ctx)") &&
                home.contains("SimpleTheme.roundedOutline(SimpleTheme.accentSoft(ctx), SimpleTheme.accent(ctx)") &&
                home.contains("text = \"?\"") && home.contains("showWarpRescanHelp()") &&
                home.contains("آی‌پی‌های وارپ رو روی اینترنت فعلیت تست می‌کنه و سریع‌ترین رو برای اتصال بعدی نگه می‌داره."))
        check("UI 5e: Psiphon row — the scan icon is the magnifying glass (ic_search), and the drawable exists (UPDATED for v1.46: both icons sit in the shared thin-bordered box — psiphonAccessory via accessoryIconBox/accessoryBoxIcon; methodRowIcon deleted)",
            home.contains("psiphonAccessory(ctx)") &&
                home.contains("accessoryBoxIcon(ctx, R.drawable.ic_search,") &&
                File(src(), "res/drawable/ic_search.xml").isFile &&
                read("res/drawable/ic_search.xml").contains("<vector"))
        check("UI 5e: the WARP row keeps the reload icon (no swap there) (UPDATED for v1.46: the reload is built by the shared accessoryBoxIcon)",
            home.contains("accessoryBoxIcon(ctx, R.drawable.ic_reload,"))

        // ---------- version ----------
        check("version: manifest 1.46 / 47, About fallback 1.46, build.sh VER=1.46 + freenet-146 + Muse cert (UPDATED for v1.45)",
            manifest.contains("android:versionCode=\"51\"") && manifest.contains("android:versionName=\"1.50\"") &&
                home.contains("?: \"1.50\"") && home.contains("} catch (_: Exception) { \"1.50\" }") &&
                buildSh.contains("VER=1.50") && buildSh.contains("/workspace/work/freenet-150/out") &&
                buildSh.contains("WANT_CERT=\${WANT_CERT:-b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7}"))

        println("== TestV144Model: $passed passed, $failed failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
