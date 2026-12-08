// SPDX-License-Identifier: MIT
package com.renamer

/**
 * v1.45 pure models.
 *
 * Two fixes, both driven by the v1.44 clear-data log
 * (log-2hds-v144-cleardata.txt, 2026-12-08 21:12-21:15 Tehran):
 *
 * Fix 1 — WINNER DIRECT DIAL. The v1.44 winner only reorders the
 * ladder step and leads the pair ranking; it does not skip the
 * scan/verify or dial directly. Measured: tap 1 Fastly (no winner)
 * 21:13:38.89 -> ConnectedServer 21:13:45.99 = 7.1 s; tap 2 Fastly
 * (winner-led, SAME server 90.98.0.16) 21:14:09.17 -> 21:14:21.99
 * = 12.8 s — SLOWER. The pre-dial work was only ~0.36 s; the
 * slowness is IN the dial: tap 2's ConnectedServer carried
 * candidateNumber: 10 (tap 1: 2) — the library raced ~10
 * candidates ~1 s apart and connected at 21:14:21.99. The fastest
 * tap-start -> ConnectedServer in ZKDr is ~5.8 s with
 * candidateNumber: 0 (a single candidate). The win comes from
 * handing the library exactly ONE candidate, not from reordering.
 * So a fresh usable winner now dials its (IP, SNI) DIRECTLY: no
 * scan, no verify wait, no parallel candidate racing, single
 * candidate, no ladder step-wait. Honest floor: the fastest
 * library establish observed is ~5.8 s, so ~6 s — NEVER
 * sub-3-seconds anywhere.
 *
 * Fix 2 — AKAMAI SSH HANDSHAKE FAILURE. Two independent defects:
 * (A) the pinned retry joined a still-running verify, the store
 * re-read admitted ALL 80 stored pairs (all providers), the
 * Akamai filter found none, and AkamaiSniPure.plan() returned
 * the UNFILTERED list with pin=null — preresolvedWithPin then
 * filed Cloudflare/Fastly/Bunny IPs under the Akamai provider
 * ID. Attempt 2 dialled ZERO real Akamai IPs (ConnectingServer
 * lines prove it). The filing gate in V142Pure is the fix.
 * (B) attempt 1 (pinned a398.dscb.akamai.net on 4 REAL Akamai
 * IPs) still failed every dial at the SSH handshake ("meek
 * connection has closed"). The meek HTTP session probe (POST,
 * 200/400 = meek handler) CANNOT predict this — it only tests
 * HTTP, and Akamai's generic 400 (AkamaiGHost) fools the admit
 * set. The discriminating experiment is the MahsaNG-mode dial:
 * no SNI pin, no preresolved map, live DNS, the stock-library
 * shape — tried once when the pinned Akamai dial fails. If it
 * connects, the pin/map was the breaker; if it fails identically,
 * the entries/fronting hosts are the prime suspect and the next
 * step is a fresh server list via the remote-list refresh, not
 * more dial tweaks.
 */

/** v1.45 (Fix 1): the winner-direct-dial decision and its log lines. */
object WinnerDirectDialPure {

    /** One direct-dial plan: the winner, its entry, and its pair. */
    data class DirectDial(
        val winner: CdnFastPathPure.LastGood,
        val entryHex: String,
        val pair: PsiphonConfigPure.VerifiedSniPair,
    )

    /**
     * The decision. ALL conditions must hold; any failure falls back
     * to the v1.44 lead path (winner reorders + leads the ranking,
     * normal scan+verify):
     * - [winnerUsable]: the winner is fresh (< 24 h) — same
     *   CdnFastPathPure.lastGoodUsable check as the lead path.
     * - [providerMatches]: the winner belongs to this provider
     *   (same check as WinnerLockPure.shouldLead).
     * - [isCdnDial]: runMethod == CDN (direct dial is a CDN-only
     *   shape; WARP/direct never reach it).
     * - [hasUserValues]: this provider has NO user-entered edge
     *   IPs at all — stricter than shouldLead's in-dial check,
     *   because the direct dial skips user-pair derivation entirely.
     *   User values are NEVER overwritten (v1.44 guard, kept).
     * - [hasWinnerEntry]: the winner's entry hex is recorded.
     * - [entryInCandidates]: the entry is in this dial's
     *   provider+region-filtered candidates (the exit pick is
     *   respected; a refreshed list that dropped the entry falls
     *   back to the lead path).
     * - [winnerIpDemoted]: the winner IP is in the demoted set.
     * - [pairFilesIntoMap]: verifiedPreresolvedCidrs([winnerPair],
     *   [winnerEntry]) is non-empty — the winner SNI matches the
     *   entry's dial, so the preresolved map actually files the IP
     *   (otherwise the dial would fall back to live DNS, poisoned).
     */
    fun shouldDirectDial(
        winnerUsable: Boolean,
        providerMatches: Boolean,
        isCdnDial: Boolean,
        hasUserValues: Boolean,
        hasWinnerEntry: Boolean,
        entryInCandidates: Boolean,
        winnerIpDemoted: Boolean,
        pairFilesIntoMap: Boolean,
    ): Boolean {
        if (!winnerUsable) return false
        if (!providerMatches) return false
        if (!isCdnDial) return false
        if (hasUserValues) return false
        if (!hasWinnerEntry) return false
        if (!entryInCandidates) return false
        if (winnerIpDemoted) return false
        if (!pairFilesIntoMap) return false
        return true
    }

    /** The log line written when a tap takes the direct-dial path. */
    fun directDialLogLine(winner: CdnFastPathPure.LastGood): String =
        "Psiphon winner direct dial: ${winner.ip} (${winner.sni}) — single candidate, no scan, no verify wait"

    /** The log line written in the connected branch for a winner tap:
     *  tap-start -> ConnectedServer time. The honest floor is ~6 s
     *  (fastest library establish observed ~5.8 s) — never sub-3 s. */
    fun directDialConnectedLogLine(ip: String, sni: String, seconds: Long): String =
        "Psiphon winner direct dial: $ip ($sni) connected in ${seconds}s"

    /** The log line written when a direct dial fails and its slot is
     *  cleared — the retry falls back to the normal scan+ladder path. */
    fun directDialFailedLogLine(winner: CdnFastPathPure.LastGood): String =
        "Psiphon winner direct dial failed — cleared the ${winner.providerId} winner slot; the retry falls back to the normal scan+ladder path"

    /**
     * Extract the "meekHostHeader" value from a ConnectedServer log
     * line (the library's JSON: "meekHostHeader":"www.xxx.com").
     * The header identifies the dialled entry: every ConnectedServer
     * line in both v1.44 logs maps its meekHostHeader to exactly one
     * bundled entry via that entry's meekFrontingHosts (33 hosts,
     * all distinct, zero duplicates).
     */
    fun parseMeekHostHeader(line: String): String? {
        val m = Regex("\"meekHostHeader\"\\s*:\\s*\"([^\"]+)\"").find(line) ?: return null
        return m.groupValues[1].takeIf { it.isNotBlank() }
    }

    /**
     * Find the entry hex whose meekFrontingHosts contain [hostHeader]
     * (case-insensitive — host headers are DNS names). Returns null
     * when no dialled entry matches (then no entry is recorded and
     * the next tap falls back to the v1.44 lead path).
     */
    fun entryForHostHeader(dialEntries: List<String>, hostHeader: String): String? {
        val want = hostHeader.trim().lowercase()
        if (want.isBlank()) return null
        for (hex in dialEntries) {
            val json = PsiphonConfigPure.decodeServerEntry(hex) ?: continue
            val hosts = PsiphonConfigPure.meekFrontingHostsOfEntryJson(json)
            if (hosts.any { it.trim().lowercase() == want }) return hex
        }
        return null
    }
}

/** v1.45 (Fix 2B): the MahsaNG-mode Akamai dial. */
object MahsaNgModePure {

    /** The retry shape: no SNI pin, no preresolved map, live DNS,
     *  the stock-library shape (MahsaNG's Akamai connects on the
     *  same phone/network/time — the pin/map is the suspect). */
    fun shouldRetryMahsaMode(
        provider: String,
        pinned: Boolean,
        attemptFailed: Boolean,
        cancelled: Boolean,
    ): Boolean {
        if (cancelled) return false
        if (!attemptFailed) return false
        if (!pinned) return false
        return PsiphonMethodsPure.sanitizeCdnProvider(provider) == PsiphonMethodsPure.CDN_AKAMAI
    }

    /** The attempt-2 log line (distinct from the fresh-verify retry). */
    fun retryLogLine(elapsedSeconds: Long): String =
        "Psiphon: attempt 1 did not connect (${elapsedSeconds}s) — retrying Akamai ONCE in MahsaNG-mode " +
            "(no SNI pin, no preresolved map, live DNS — the stock-library shape)"

    /** The dial-start line inside connectOneMethod for a MahsaNG-mode
     *  dial (it skips the verify entirely, so the normal verify
     *  lines never appear). */
    fun dialLogLine(): String =
        "Psiphon MahsaNG-mode Akamai dial: no SNI pin, no preresolved map, live DNS — the stock-library shape"
}
