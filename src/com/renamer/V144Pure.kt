package com.renamer

import java.io.File

/**
 * FreeNet2026(simple) v1.44 — pure parts (no Android imports;
 * pinned by tests/TestV144Model.kt).
 *
 * Evidence: device log Gpr8 (2026-12-08 18:36:42–18:37:37 Tehran,
 * v1.43, Wi-Fi) — 499 lines, every export exactly 499 lines;
 * device log SEQb (Hark v1.42, 2026-12-08 17:05–17:13 Tehran).
 *
 * - [AppLogFilePure]: ISSUE 1 — the log store. AppLog kept the
 *   whole log in ONE SharedPreferences string capped at 500
 *   lines (AppLog.kt CAP = 500, enforced in append(),
 *   appendSync() AND flushMirrored()). Every export is the
 *   last 499 lines: the tap start, the WARP attempt and the
 *   ladder's first steps are gone before anyone reads them
 *   (Gpr8 starts mid-Fastly-dial; the Akamai step never
 *   appears in the window at all). A SharedPreferences
 *   string cannot grow without bound, so the store is now
 *   FILE-backed: append-only lines in the app files dir,
 *   two rotated files (~1 MiB each, ~2 MiB total bound).
 *   The export reads the rotated file first, then the
 *   current one — the tap start is never lost. One
 *   FileOutputStream per append (O_APPEND) is safe across
 *   the app's processes (:psiphon writes too); the shared
 *   lock in AppLog stays the in-process guard.
 * - [WarpRescanRetryPure]: ISSUE 2 — the WARP first tap.
 *   A remembered pair that fails is forgotten and the
 *   network is re-scanned — but the rescan ran while OUR
 *   OWN attempt was still up: the B7 wait polled only
 *   isAnyVpnOn (<= 4 s) and never the aether CLI process
 *   or the session-start claim, so WarpDial.scan() refused
 *   with "SNI scan skipped: a VPN is up" (or every realTest
 *   refused with "a session start is in flight") and the
 *   rescan returned null — tap 1 failed. Tap 2 worked
 *   because the pair was already forgotten on tap 1, so
 *   the scan ran FIRST, with nothing up and nothing in
 *   flight — the tap-2 path. The fix makes tap 1 take
 *   the tap-2 path: wait for the PROVEN teardown first,
 *   and retry the scan once after it.
 * - [AkamaiThinJoinPure]: ISSUE 3 — the Akamai dial used
 *   the STORED thin pair set as-is (v1.39 never joins the
 *   verify before the dial) while the background verify
 *   concurrently proved the pin's only IP dead and dropped
 *   it (SEQb 17:06:18 pin a854.w7.akamai.net on
 *   23.44.201.139; 17:06:26 the verify dropped exactly
 *   that IP — the dial had already hammered it 24 times).
 *   A thin stored set (v1.38 item A: < 3 pairs or < 2
 *   IPs) is now JOINED, bounded, before the config is
 *   built — the same 8 s bound B5 already uses for the
 *   retry. The ladder's Akamai step waits the same bound
 *   for its provider's parallel verify instead of 3 s.
 * - [WinnerLockPure]: FEATURE 4 — the winner lock. S8
 *   saved the ConnectedServer's meekSNIServerName as the
 *   winner SNI — but that is often a TRANSFORMED random
 *   hostname (Gpr8 18:37:14: last-good 169.150.247.35
 *   (www.penmassagesave.net, Bunny)), which matches no
 *   verified pair and no entry's dial, so rankPairs never
 *   found it and the "winner" never led the next dial
 *   (tap 3's fast path shows no last-good lead). The
 *   winner SNI is now the DIAL host (meekDialAddress),
 *   the SNI the pair was verified and filed with.
 *   The lock: the winner leads the dial; a winner-led
 *   dial that fails clears the winner for this network
 *   and the retry re-scans (B5 join). User-entered values
 *   are never touched: when user edge IPs govern the
 *   dial the winner does not lead, is not saved, and is
 *   not cleared — the v1.39 user-values prompt flow is
 *   unchanged.
 */
object AppLogFilePure {

    /** One session file's bound (~1 MiB — a 499-line export is
     *  ~85 KiB, so one file holds ~12 sessions' worth). */
    const val MAX_FILE_BYTES = 1_048_576L

    /** Per-connection files: one per tap ("conn-<epochMs>.txt"),
     *  newest first in the listing; a file that hits the bound
     *  mid-session starts a continuation file (same tap, a
     *  fresh epoch name — the session header line, written only
     *  by beginSession, is what marks a session boundary). */
    const val SESSION_PREFIX = "conn-"
    const val SESSION_SUFFIX = ".txt"

    /** Keep the last 10 session files, at most ~4 MiB total. */
    const val MAX_SESSION_FILES = 10
    const val MAX_TOTAL_BYTES = 4_194_304L

    /** All session files, oldest first. */
    fun sessionFiles(dir: File): List<File> {
        val list = try { dir.listFiles() } catch (_: Exception) { null } ?: return emptyList()
        return list.filter { it.isFile && it.name.startsWith(SESSION_PREFIX) && it.name.endsWith(SESSION_SUFFIX) }
            .sortedBy { it.name }
    }

    /** Start a new session file for a tap (prunes old sessions
     *  first). Never throws; returns null only when the dir
     *  cannot be created. */
    fun beginSession(dir: File): File? {
        return try {
            dir.mkdirs()
            var name = "$SESSION_PREFIX${System.currentTimeMillis()}$SESSION_SUFFIX"
            var n = 2
            while (File(dir, name).exists()) {
                name = "$SESSION_PREFIX${System.currentTimeMillis()}-$n$SESSION_SUFFIX"
                n++
            }
            val f = File(dir, name)
            f.createNewFile()
            // Prune AFTER creating (a prune-then-create order
            // leaves MAX+1 files).
            prune(dir)
            f
        } catch (_: Exception) { null }
    }

    /** The file appends go to: the newest session file, or a
     *  fresh one when there is none / it hit the bound. */
    fun currentSessionFile(dir: File): File? {
        return try {
            dir.mkdirs()
            val files = sessionFiles(dir)
            val last = files.lastOrNull()
            if (last != null && last.length() < MAX_FILE_BYTES) last
            else {
                var name = "$SESSION_PREFIX${System.currentTimeMillis()}$SESSION_SUFFIX"
                var n = 2
                while (File(dir, name).exists()) {
                    name = "$SESSION_PREFIX${System.currentTimeMillis()}-$n$SESSION_SUFFIX"
                    n++
                }
                val f = File(dir, name)
                f.createNewFile()
                // A new part file means a whole file of disk
                // was just added — prune now, not next tap.
                prune(dir)
                f
            }
        } catch (_: Exception) { null }
    }

    /** Drop the oldest session files until at most
     *  MAX_SESSION_FILES remain and the total is within
     *  MAX_TOTAL_BYTES. */
    fun prune(dir: File) {
        try {
            var files = sessionFiles(dir)
            var total = files.sumOf { it.length() }
            while ((files.size > MAX_SESSION_FILES || total > MAX_TOTAL_BYTES) && files.isNotEmpty()) {
                val oldest = files.first()
                total -= oldest.length()
                try { oldest.delete() } catch (_: Exception) {}
                files = files.drop(1)
            }
        } catch (_: Exception) { }
    }

    /** The bound check: a new part file starts BEFORE the
     *  append when the current file would pass the bound. */
    fun needsRotation(currentBytes: Long, lineBytes: Long): Boolean =
        currentBytes > 0 && currentBytes + lineBytes > MAX_FILE_BYTES

    /** Append one line (no trailing newline in [line]) to
     *  the store. Never throws: a failed append is silent
     *  (the logger must never crash a connect). [sync]
     *  fsyncs the write (the crash handler's appendSync
     *  only — a disk write on the UI thread would jank;
     *  the crashing thread is dying anyway). */
    fun append(dir: File, line: String, sync: Boolean = false): Int {
        return try {
            dir.mkdirs()
            val cur = currentSessionFile(dir) ?: return 0
            val bytes = (line + "\n").toByteArray(Charsets.UTF_8)
            java.io.FileOutputStream(cur, true).use { out ->
                out.write(bytes)
                if (sync) out.fd.sync()
            }
            0
        } catch (_: Exception) { 0 }
    }

    /** Append a BATCH of lines in ONE open (the mirror
     *  flush): the caller can drain only after success — a
     *  per-line loop would re-write the lines already
     *  written when a later one fails. A batch over the
     *  file bound still writes whole (one batch over,
     *  bounded by the mirror queue's cap) rather than
     *  splitting a flush in two. */
    fun appendAll(dir: File, lines: List<String>): Int {
        return try {
            dir.mkdirs()
            val cur = currentSessionFile(dir) ?: return 0
            val bytes = lines.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
            java.io.FileOutputStream(cur, true).use { it.write(bytes) }
            0
        } catch (_: Exception) { 0 }
    }

    /** Collapse CONSECUTIVE duplicate lines — same section
     *  and body, different stamps — into one line carrying
     *  the count ("… (×12)"). The Gpr8 log was 37% duplicates
     *  ("completed server entry iteration" 12x, "stopping
     *  Psiphon library" 6x, the iterator-reset audit 15x);
     *  the store keeps every line (the raw file is the
     *  evidence), the VIEW/export collapses them. Non-
     *  consecutive repeats are kept — they are separate
     *  events. A line that does not match the
     *  "[stamp] [section] body" shape collapses on its
     *  whole text. */
    fun collapseDuplicates(text: String): String {
        if (text.isBlank()) return text
        fun bodyOf(line: String): String {
            val first = line.indexOf(']')
            if (first < 0) return line
            val second = line.indexOf(']', first + 1)
            if (second < 0) return line
            return line.substring(second + 1).trim()
        }
        val lines = text.lines()
        val out = ArrayList<String>(lines.size)
        var i = 0
        while (i < lines.size) {
            val body = bodyOf(lines[i])
            var j = i + 1
            while (j < lines.size && bodyOf(lines[j]) == body) j++
            val n = j - i
            out += if (n > 1) "${lines[i]} (×$n)" else lines[i]
            i = j
        }
        return out.joinToString("\n")
    }

    /** The whole stored log, oldest first: every session
     *  file in order, consecutive duplicates collapsed
     *  (see [collapseDuplicates]). One trailing newline
     *  is stripped so the result matches the old
     *  SharedPreferences shape (lines joined by "\n"). */
    fun readAll(dir: File): String {
        return try {
            val parts = ArrayList<String>()
            for (f in sessionFiles(dir)) {
                val t = f.readText(Charsets.UTF_8)
                if (t.isNotBlank()) parts += t
            }
            collapseDuplicates(parts.joinToString("").trimEnd('\n'))
        } catch (_: Exception) { "" }
    }

    /** Line count of the whole store, as the view shows it
     *  (duplicates collapsed — see [readAll]). */
    fun lineCount(dir: File): Int {
        val t = readAll(dir)
        return if (t.isBlank()) 0 else t.lines().size
    }

    /** The store's total bytes on disk. */
    fun totalBytes(dir: File): Long {
        var n = 0L
        for (f in sessionFiles(dir)) n += f.length()
        return n
    }

    /** Delete the whole store (the log view's Clear). */
    fun clear(dir: File) {
        for (f in sessionFiles(dir)) {
            try { f.delete() } catch (_: Exception) {}
        }
    }

    /** Remove only the lines matching [pred] (the
     *  per-section clear) from every session file,
     *  preserving order. Returns how many lines were
     *  removed. */
    fun clearMatching(dir: File, pred: (String) -> Boolean): Int {
        var removed = 0
        for (f in sessionFiles(dir)) {
            try {
                if (!f.exists()) continue
                val lines = f.readLines(Charsets.UTF_8)
                val kept = lines.filter { !pred(it) }
                removed += lines.size - kept.size
                if (kept.isEmpty()) f.delete()
                else if (kept.size != lines.size) f.writeText(kept.joinToString("\n") + "\n", Charsets.UTF_8)
            } catch (_: Exception) { }
        }
        return removed
    }

    /** The one-shot migration of the old SharedPreferences
     *  lines into the file store: the old text (lines
     *  joined by "\n") is appended verbatim, oldest first.
     *  Called once per process, before the first file
     *  append, so an upgrade never loses the pre-1.44 log. */
    fun migrate(dir: File, oldText: String): Int {
        if (oldText.isBlank()) return 0
        var n = 0
        for (line in oldText.lines()) {
            if (line.isBlank()) continue
            append(dir, line)
            n++
        }
        return n
    }
}

/** ISSUE 2 — the WARP rescan retry decision. */
object WarpRescanRetryPure {

    /** Retry the rescan ONCE, after the proven teardown,
     *  when the first rescan came back empty AND something
     *  was still up or in flight at that moment (the scan
     *  was skipped, a session start was in flight, the
     *  aether CLI was still alive, or a VPN was still up).
     *  A rescan that ran clean and found no pair is NOT
     *  retried — the network really has no pair, and a
     *  second identical scan would only burn its budget. */
    fun shouldRetryRescan(
        scanSkipped: Boolean,
        sessionStartInFlight: Boolean,
        cliAlive: Boolean,
        vpnUp: Boolean,
        retriesUsed: Int,
    ): Boolean = retriesUsed == 0 && (scanSkipped || sessionStartInFlight || cliAlive || vpnUp)

    fun retryLogLine(): String =
        "WARP rescan: the first rescan came back empty while our own session was still up — " +
            "waiting for the proven teardown and scanning once more (the tap-2 path, on tap 1)"
}

/** ISSUE 3 — the thin-set verify join decision. */
object AkamaiThinJoinPure {

    /** The join bound: the same 8 s B5 already uses for
     *  the in-tap retry join (RetryVerifyPure.JOIN_VERIFY_MAX_MS).
     *  A verify that needs longer is not waited on — the
     *  dial takes the store re-read, as before. */
    const val JOIN_WAIT_MS = 8_000L

    /** True when the stored set for this dial is thin:
     *  non-empty (an empty set takes the last-resort dial,
     *  not a join) but below the FreshSkipPure bar
     *  (< 3 pairs or < 2 IPs). The v1.38 item-A condition,
     *  shared by the first-attempt join and the ladder wait. */
    fun isThinStoredSet(
        storedPairs: List<PsiphonConfigPure.VerifiedSniPair>,
    ): Boolean = storedPairs.isNotEmpty() && !FreshSkipPure.skipEligible(storedPairs)

    /** The first-attempt join: the stored set is fresh,
     *  covers the dial and matches this network (the same
     *  conditions the ineligible-skip log already checks),
     *  but is thin. Thick sets keep the v1.39 never-join
     *  fast path — the join is Akamai-shaped, not global. */
    fun shouldJoinThinVerify(
        storedPairs: List<PsiphonConfigPure.VerifiedSniPair>,
        fresh: Boolean,
        coversDial: Boolean,
        networkMatches: Boolean,
        forceFreshVerify: Boolean,
    ): Boolean = !forceFreshVerify && fresh && coversDial && networkMatches &&
        isThinStoredSet(storedPairs)

    /** The ladder step's wait for its provider's parallel
     *  verify: the thin bound when the stored set for that
     *  provider is thin, the normal 3 s pair wait otherwise. */
    fun ladderWaitMs(isThin: Boolean, normalWaitMs: Long): Long =
        if (isThin) JOIN_WAIT_MS else normalWaitMs

    fun joinLogLine(providerDisplay: String, pairCount: Int, ipCount: Int): String =
        "Psiphon pair verify: thin stored set for $providerDisplay ($pairCount pair(s) on $ipCount IP(s)) — " +
            "joining the verify (<= ${JOIN_WAIT_MS / 1000}s) before the dial instead of dialling the stale set " +
            "(SEQb: the pin's only IP was dropped by the verify the dial never waited for)"
}

/** FEATURE 4 — the winner lock. */
object WinnerLockPure {

    /** The winner SNI for the save: the DIAL host
     *  (meekDialAddress, e.g. "b-cdn.net") — the SNI the
     *  pair was verified and filed with — NOT the wire
     *  SNI (meekSNIServerName), which the library may
     *  have transformed into a random hostname
     *  (www.penmassagesave.net) that matches no pair and
     *  no entry. Falls back to the wire SNI when the
     *  dial address is blank, invalid, or an IP literal
     *  (an IP is no SNI — a winner saved under it could
     *  never lead, the same failure in another shape). */
    fun dialSniForWinner(meekDialAddress: String, meekSni: String): String {
        val host = meekDialAddress.replace("\\", "").trim().substringBefore(':').trim()
        return if (host.isNotEmpty() && PsiphonOptionsPure.isValidSniHost(host) &&
            !PsiphonOptionsPure.isValidIpOrCidr(host)) host
        else meekSni.trim()
    }

    /** The winner leads the dial: true when a usable
     *  last-good exists for THIS provider, the dial is a
     *  CDN dial, and no user-entered values govern it.
     *  User values (edge IPs in the dial) always win
     *  over the winner — the winner never jumps ahead
     *  of a pair the user entered. */
    fun shouldLead(
        lastGoodUsable: Boolean,
        winnerProviderMatches: Boolean,
        isCdnDial: Boolean,
        hasUserValues: Boolean,
    ): Boolean = lastGoodUsable && winnerProviderMatches && isCdnDial && !hasUserValues

    /** The winner pair first in the dial's pair order,
     *  the rest in their order, deduped. A no-op when
     *  the winner is already first or absent — rankPairs
     *  usually did this already; this is the explicit
     *  lock, pinned here. */
    fun orderWinnerFirst(
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
        winner: CdnFastPathPure.LastGood?,
        nowMs: Long,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        if (winner == null || !CdnFastPathPure.lastGoodUsable(winner, nowMs)) return pairs
        val lead = pairs.filter {
            it.ip.trim() == winner.ip.trim() && it.sni.trim().equals(winner.sni.trim(), ignoreCase = true)
        }
        if (lead.isEmpty()) return pairs
        val first = lead.first()
        return listOf(first) + pairs.filter { it != first }
    }

    /** The winner-led dial failed: clear the winner for
     *  this network and re-scan on the retry (the B5
     *  verify join). Never on a cancel (a cancelled dial
     *  proves nothing about the winner) and never when
     *  user values govern the dial (the winner was not
     *  leading then — nothing of the winner's to clear). */
    fun onWinnerDialFailed(
        winnerLed: Boolean,
        cancelled: Boolean,
        hasUserValues: Boolean,
    ): Boolean = winnerLed && !cancelled && !hasUserValues

    /** The winner is saved only from an AUTOMATIC dial:
     *  never when user-entered values governed it. The
     *  save writes only the last-good keys — user edge
     *  IPs / SNI prefs are never written by winner logic. */
    fun maySaveWinner(hasUserValues: Boolean): Boolean = !hasUserValues

    fun winnerLeadLogLine(winner: CdnFastPathPure.LastGood): String =
        "Psiphon winner lock: ${winner.ip} (${winner.sni}, ${winner.providerId}) leads this dial — " +
            "the winner of the last verified connect on this network; a failure clears it and re-scans"

    fun winnerClearedLogLine(winner: CdnFastPathPure.LastGood): String =
        "Psiphon winner lock: the winner ${winner.ip} (${winner.sni}) failed — cleared for this network; the retry re-scans"

    // ---------- v1.44 (bug 6): per-provider winner slots ----------
    /** The slot key for one winner: network key + provider ID
     *  ("wifi|6B25149BBD58DBA0"). One slot per (network,
     *  provider) — a Bunny win never clobbers a Fastly win
     *  (v1.43 kept one slot per network, so the last win
     *  overwrote every earlier provider's). The provider ID
     *  is the Psiphon frontingProviderID
     *  (PsiphonConfigPure.frontingProviderIdFor) or the
     *  provider string when there is none (auto/edge). */
    fun slotKey(netKey: String, providerId: String): String =
        "${netKey.trim()}|${providerId.trim()}"

    /** The provider ID carried by a slot key of THIS network
     *  (null when the key belongs to another network). */
    fun slotProvider(slotKey: String, netKey: String): String? {
        val prefix = "${netKey.trim()}|"
        return if (slotKey.startsWith(prefix)) slotKey.substring(prefix.length).ifBlank { null }
        else null
    }

    /** The (providerId -> encoded winner) slots of one network
     *  out of a flat by-net map (LastGoodByNetPure format). */
    fun winnersForNet(map: Map<String, String>, netKey: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        for ((k, v) in map) {
            val p = slotProvider(k, netKey) ?: continue
            if (v.isNotBlank()) out[p] = v
        }
        return out
    }

    /** The provider IDs with a USABLE winner (traffic-verified
     *  within the last-good window), most recent first. The
     *  ladder runs the first such provider's step first. */
    fun usableWinnerProviders(winners: Map<String, String>, nowMs: Long): List<String> {
        val parsed = winners.entries.mapNotNull { (id, enc) ->
            val lg = try { CdnFastPathPure.parseLastGood(enc) } catch (_: Exception) { null }
            if (lg != null && CdnFastPathPure.lastGoodUsable(lg, nowMs)) id to lg.atMs else null
        }
        return parsed.sortedByDescending { it.second }.map { it.first }
    }

    fun winnerStepFirstLogLine(provider: String, winner: CdnFastPathPure.LastGood?): String =
        if (winner == null) "Psiphon winner lock: the $provider step runs first — a winner is saved for this network"
        else "Psiphon winner lock: the $provider step runs first — winner ${winner.ip} (${winner.sni}) from the last verified connect on this network; a failure clears it and re-scans"
}

/** v1.44 (bug 2) — the direct-WARP deadline split: the 120 s
 *  deadline covers the CONNECT test only, never the pre-connect
 *  scan. The scan (pickFastestGateway's sweep, up to 30 s) ran
 *  INSIDE the same 120 s as the dial (worst legitimate dial:
 *  GOOL 90 s + verify 12 s ≈ 105 s), so a cold first tap could
 *  eat 30 s of scan and be cancelled just as the dial would
 *  have succeeded — while the second tap reused the memoised
 *  winner (SCAN_MEMO_TTL_MS 120 s) and connected. The watchdog
 *  now waits for the scan to finish (bounded by
 *  SCAN_PHASE_CAP_MS) and only then starts its 120 s. The
 *  scan's own budget (WarpGatewayScanPure.SCAN_BUDGET_MS) is
 *  unchanged; the replacement scans inside TunOnce stay inside
 *  the 120 s (finding a replacement gateway IS the connect
 *  test). A scan answer is never discarded as "late": the
 *  memo is written even when the sweep was cut short by a
 *  cancel (pickFastestGateway writes it unconditionally). */
object WarpDeadlinePure {
    /** The connect-test deadline (unchanged since v1.19). */
    const val CONNECT_DEADLINE_MS = 120_000L
    /** The watchdog waits at most this long for the pre-connect
     *  scan to finish before starting the clock anyway (a stuck
     *  scan must never leave a connect unbounded). */
    const val SCAN_PHASE_CAP_MS = 60_000L
    /** The poll interval while waiting for the scan. */
    const val SCAN_PHASE_POLL_MS = 100L

    /** The instant the 120 s countdown starts, given the
     *  watchdog start and the scan-finish instants (both ms
     *  since epoch). The countdown starts at the scan finish,
     *  or at watchdog-start + the cap when the scan never
     *  finished in time. */
    fun countdownStartMs(watchdogStartedAtMs: Long, scanDoneAtMs: Long?): Long =
        if (scanDoneAtMs != null) scanDoneAtMs
        else watchdogStartedAtMs + SCAN_PHASE_CAP_MS
}

/** v1.44 (bug 3a) — the Akamai session-probe gate: which
 *  HTTP statuses prove a meek handler sits behind the edge
 *  (a real path test, not just an HTTP answer), and which
 *  pairs survive it. The GET probe (meekProbe) admits any
 *  HTTP status; the session probe (a POST with a meek
 *  Content-Type, the shape a real meek client sends) admits
 *  only a meek handler's answers — 200 (session accepted)
 *  or 400 (payload rejected by the meek handler). A non-meek
 *  host answers 404 / 405 / 403 / 502 or nothing. */
object AkamaiSessionProbePure {
    const val SESSION_PROBE_TIMEOUT_MS = 5_000
    /** Total budget for the parallel session-probe fan-out
     *  over the Akamai pairs of one verify (the pairs are
     *  few — the verify early-stops per SNI). */
    const val SESSION_PROBE_FANOUT_BUDGET_MS = 5_000L

    fun meekSessionOk(status: Int?): Boolean = status == 200 || status == 400

    /** The Akamai pair keys (ip|sni) that survive the session
     *  probe: the session-proven ones when ANY proved meek;
     *  otherwise ALL of them — the probe never empties the map
     *  (a probe failure is not proof the edge is dead; the
     *  dial is the final judge). Non-Akamai pairs are never
     *  passed here. */
    fun filterSessionProven(akamaiKeys: List<String>, sessionOkByKey: Map<String, Boolean>): List<String> {
        val proven = akamaiKeys.filter { sessionOkByKey[it] == true }
        return if (proven.isNotEmpty()) proven else akamaiKeys
    }
}

/** v1.44 (bug 4) — SNI provenance: who wrote a stored SNI
 *  value, the user (in the CDN editor) or the app (the auto
 *  scan). The scan NEVER overwrites a user-entered SNI; the
 *  user replaces his own value in the editor, or consents to
 *  a replacement through the v1.39 prompt flow (unchanged).
 *  Values written before v1.44 carry no source (null/blank)
 *  and are treated as app-added — the scan may refresh them
 *  with a verified value; from v1.44 on, every write records
 *  its source, so the ambiguity exists only for legacy values. */
object SniProvenancePure {
    const val USER = "user"
    const val AUTO = "auto"

    /** The scan may overwrite this value: yes when it is
     *  app-added or of unknown (legacy) provenance, never
     *  when the user entered it. */
    fun mayScanOverwrite(source: String?): Boolean =
        source.isNullOrBlank() || source.trim().lowercase() != USER

    fun isUserSource(source: String?): Boolean =
        !source.isNullOrBlank() && source.trim().lowercase() == USER
}

/** v1.44 (bug 8) — the remote-list refresh resume: a short
 *  connection cannot finish the 45 s refresh (S3 + mirrors),
 *  and the old code restarted from URL #1 on the next live
 *  connection — the same slow first URL ate the budget again.
 *  The next untried URL index is persisted, so the next live
 *  connection CONTINUES where the last one stopped (wrapping
 *  around); a successful refresh resets to 0. */
object RemoteListResumePure {
    /** The URL indices to try, starting at [startIndex] and
     *  wrapping around (count=4, start=2 → [2,3,0,1]). */
    fun orderedIndices(count: Int, startIndex: Int): List<Int> {
        if (count <= 0) return emptyList()
        val start = startIndex.mod(count)
        return (0 until count).map { (start + it) % count }
    }

    /** The index the NEXT refresh resumes at, after [tried]
     *  URLs were attempted from [startIndex] (0 = everything
     *  was tried, or nothing was — start from the top). */
    fun nextStartIndex(tried: Int, total: Int, startIndex: Int): Int {
        if (total <= 0 || tried <= 0) return 0
        if (tried >= total) return 0
        return (startIndex + tried) % total
    }
}
