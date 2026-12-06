package com.renamer

/**
 * v1.9 LOGS — mode / chain / phase trace lines, pure form.
 *
 * The user's order (2026-12-05 ~04:32): the log must record, on EVERY
 * connect, the mode (auto / warp / psiphon) and the chain
 * composition (chain 1 = WARP, chain 2 = Psiphon with the chosen exit — or
 * standalone), step by step with timing. The SBSt log proved the old log
 * could not answer "which mode was this" (the first [✓] had no judge line
 * at all, and no mode line anywhere).
 *
 * RULES (pure, JVM-tested):
 * - [connectStartLine] is emitted at the top of EVERY connect path
 *   (connectAuto, connectSingle, and every Psiphon entry) before any
 *   engine work starts.
 * - [psiphonConnectedLine] is emitted on EVERY Psiphon connect and is the
 *   ONE line that proves which mode ran: "Psiphon connected standalone"
 *   vs "Psiphon connected via chain (WARP leg ...)" — MLM and Asha both
 *   lack a single VPN-mode line saying this, so we add it (original brief,
 *   STEP 3).
 * - [phaseLine] prefixes every phase step with its elapsed time since the
 *   connect started, so a reader can see where the seconds went.
 * - The chain description is built once by [chainDescription] and reused
 *   by the start line, the connected line and the disconnect line, so the
 *   three can never disagree.
 */
object ConnectTracePure {

    /** Modes the log can name. The engine enum lives in SimpleConnect. */
    const val MODE_AUTO = "auto"
    const val MODE_WARP = "warp"
    const val MODE_PSIPHON = "psiphon"

    /** Chain composition, exactly as the log prints it. */
    data class Chain(
        val chained: Boolean,
        /** The WARP leg's SOCKS address when chained, "" otherwise. */
        val warpLeg: String = "",
        /** The chosen egress region code ("US", "DE", …) or "" for auto. */
        val exit: String = "",
    )

    /** "chain 1 = WARP (127.0.0.1:1819), chain 2 = Psiphon, exit DE" / "standalone". */
    fun chainDescription(chain: Chain): String {
        if (!chain.chained) return "standalone"
        val leg = if (chain.warpLeg.isBlank()) "WARP" else "WARP (${chain.warpLeg})"
        val exit = if (chain.exit.isBlank()) "exit auto" else "exit ${chain.exit}"
        return "chain 1 = $leg, chain 2 = Psiphon, $exit"
    }

    /** Emitted at the top of every connect. Never omit the mode. */
    fun connectStartLine(mode: String, chain: Chain): String =
        "Connect start — mode $mode, ${chainDescription(chain)}"

    /**
     * The one line that proves which Psiphon mode ran. Emitted on EVERY
     * Psiphon connect, in both modes, with the chosen exit and (when
     * chained) the WARP leg and the real exit the server gave us.
     */
    fun psiphonConnectedLine(chain: Chain, exitCountry: String, exitCode: String): String {
        val exit = if (exitCountry.isBlank()) "exit unverified"
        else if (exitCode.isBlank()) "exit $exitCountry"
        else "exit $exitCountry ($exitCode)"
        return if (!chain.chained) {
            "Psiphon connected standalone — $exit"
        } else {
            "Psiphon connected via chain (WARP leg ${chain.warpLeg}) — $exit"
        }
    }

    /** Exit-verification line: did the server give us the exit we picked? */
    fun exitVerificationLine(wanted: String, got: String, gotName: String): String {
        if (wanted.isBlank()) return "Exit country: $gotName ($got)"
        if (wanted.equals(got, ignoreCase = true)) return "Exit country: $gotName ($got) — matched the pick"
        return "Exit country: $gotName ($got) — $wanted was preferred but unavailable"
    }

    /** One phase step with its elapsed time since connect start. */
    fun phaseLine(phase: String, elapsedMs: Long, detail: String = ""): String {
        val t = LogFormatPure.elapsedText(elapsedMs)
        return if (detail.isBlank()) "[$t] $phase" else "[$t] $phase — $detail"
    }

    /** Judge verdict line (v1.9 confirm-before-kill): both probes, the floor.
     *
     *  v1.9 fix (SBSt): the old line ALWAYS printed "— accepted; baseline
     *  saved" on the single-probe path, even when the caller rotated on
     *  it — the log literally read "-1024 KB/s ≥ 300 — accepted" while
     *  rotating, which is arithmetically false. The verdict is now
     *  computed here from the SAME rule as [FreeportPure.confirmJudge],
     *  so the line and the decision can never disagree again:
     *  - ROTATE: both probes are real measurements below the floor.
     *  - ACCEPT on a failed probe: "probe failed — keeping tunnel"
     *    (never "≥ floor", never "accepted" as a speed claim).
     *  - ACCEPT on a real measurement: the true comparison is printed
     *    ("≥ floor — accepted" only when the number really is >= floor;
     *    "below floor, no re-probe — accepted" when it is not).
     *
     *  v1.20 (4t4i log): MEASUREMENT-ONLY. The judge never rotates
     *  and never saves a baseline at connect time (a cold number is
     *  ranking-only — see [WarpJudgePure]; the session baseline is
     *  measured warm, 30 s later, by the detached post-connect
     *  thread). Every branch now says "keeping tunnel": the line
     *  still prints the true comparison against the floor (the
     *  numbers are the ranking signal), but the verdict is always
     *  "keeping tunnel" — "rotating" and "baseline saved" must
     *  never appear in a judge line again. */
    fun judgeLine(firstKbps: Double, secondKbps: Double?, floorKbps: Double): String {
        val floor = "%.0f".format(floorKbps)
        // ACCEPT from here, always (v1.20: confirmJudge never
        // ROTATEs). Every branch prints the true comparison:
        // "≥ floor" appears only when a printed number really is >= floor.
        if (firstKbps < 0) {
            if (secondKbps == null || secondKbps < 0) {
                return "Judge: probe failed (no measurement) — keeping tunnel"
            }
            val second = "%.0f".format(secondKbps)
            return if (secondKbps >= floorKbps) {
                "Judge: first probe failed, re-probe $second KB/s ≥ $floor — keeping tunnel (measured only)"
            } else {
                "Judge: first probe failed, re-probe $second KB/s below $floor — keeping tunnel (measured only)"
            }
        }
        val first = "%.0f".format(firstKbps)
        if (firstKbps >= floorKbps) {
            return if (secondKbps == null) {
                "Judge: $first KB/s ≥ $floor — keeping tunnel (measured only)"
            } else {
                val second = "%.0f".format(secondKbps)
                "Judge: first $first KB/s ≥ $floor, re-probe $second KB/s — keeping tunnel (measured only)"
            }
        }
        // First is a real below-floor measurement; the re-probe either
        // cleared the floor or never confirmed — either way the tunnel
        // stays (v1.20: below the floor is not a verdict any more).
        return if (secondKbps != null && secondKbps >= floorKbps) {
            val second = "%.0f".format(secondKbps)
            "Judge: first $first KB/s, re-probe $second KB/s — re-probe ≥ $floor — keeping tunnel (measured only)"
        } else if (secondKbps != null) {
            val second = "%.0f".format(secondKbps)
            "Judge: first $first KB/s, re-probe $second KB/s — both below $floor — keeping tunnel (measured only)"
        } else {
            "Judge: $first KB/s below $floor, no re-probe — keeping tunnel (measured only)"
        }
    }

    // ---------- v1.16 (item 6c): the one-line connect summary ----------
    //
    // After EVERY connect the log must record ONE clear summary:
    // exactly which method connected (وارپ / سایفون / سایفون روی
    // وارپ / CDN fronting); via CDN, WHICH IP and WHICH SNI it
    // connected through; the user's VPN speed after connect
    // (download, upload, ping); and via CDN fronting, WHICH part
    // connected (Bunny / Akamai / Fastly / CDN edge IP). Before
    // v1.16 the method/chain line existed but the CDN edge IP+SNI
    // were buried in 1000+ lines of library JSON and post-connect
    // speeds were never logged at all. A speed that was never
    // measured is printed as "not measured", never invented.

    /** The CDN provider IDs the library's fronting entries carry. */
    const val FRONTING_AKAMAI_ID = "BACEC04E64813F2B"
    const val FRONTING_FASTLY_ID = "089D05B86ACE8D3B"
    /** v1.25 — Bunny DOES carry a provider ID (its bundled entry
     *  #125, b-cdn.net, US: 6B25149BBD58DBA0 — the v1.23 comment
     *  claiming Bunny carried no provider ID was wrong, and the jQx8 log
     *  proves it: both Bunny wins carried this ID with an EMPTY
     *  meekSNIServerName, so the old SNI fallback never fired
     *  and the summary printed "CDN edge IP". Reuses the
     *  scanner's constant so the two can never drift apart. */
    const val FRONTING_BUNNY_ID = PsiphonAutoScannerPure.BUNNY_PROVIDER_ID

    /**
     * Which CDN part carried a fronted-meek dial, from the winning
     * candidate's frontingProviderID (and, when the library carries
     * no provider ID for it, the SNI host). "" when the dial was
     * not fronted. The Bunny branch MUST come before the SNI
     * check: a Bunny win usually carries NO meekSNIServerName
     * (only 1 of 5 ConnectedServer lines in NQ67 had one), so
     * the SNI fallback is dead for Bunny and the ID is the
     * only signal.
     */
    fun frontingPartName(frontingProviderId: String, sni: String): String {
        val id = frontingProviderId.trim().uppercase()
        if (id == FRONTING_AKAMAI_ID) return "Akamai"
        if (id == FRONTING_FASTLY_ID) return "Fastly"
        if (id == FRONTING_BUNNY_ID) return "Bunny"
        val s = sni.trim().lowercase()
        if (s.isNotEmpty() && ("bunny" in s || "b-cdn" in s)) return "Bunny"
        if (id.isNotEmpty()) return "CDN edge IP"
        return ""
    }

    private fun speedText(downMbps: Double, upMbps: Double, pingMs: Long): String {
        // v1.19 (user item 7): a real slow measurement must never
        // print as "0.0 MB/s" — below 0.1 MB/s print KB/s so a
        // few-KB probe reads as "3 KB/s", not zero.
        fun one(v: Double): String = when {
            v < 0 -> "not measured"
            v < 0.1 -> "%.0f KB/s".format(v * 1024.0)
            else -> "%.1f MB/s".format(v)
        }
        val down = one(downMbps)
        val up = one(upMbps)
        val ping = if (pingMs >= 0) "$pingMs ms" else "not measured"
        return "down $down, up $up, ping $ping"
    }

    private fun exitText(name: String, code: String): String = when {
        name.isBlank() && code.isBlank() -> "exit unverified"
        code.isBlank() -> "exit $name"
        else -> "exit $name ($code)"
    }

    /**
     * The Psiphon summary line. [methodLabel] is the resolved
     * method's label (e.g. "CDN fronting", "مستقیم"); [cdnPart]
     * the fronting part ("Akamai" / "Fastly" / "Bunny" /
     * "CDN edge IP", "" when the dial was not fronted);
     * [cdnIp]/[cdnSni] the edge IP and SNI the dial used
     * ("" when unknown); [protocol] the winning protocol.
     * v1.21: [chained] is the dial path — false renders
     * "direct dial (no WARP leg)" instead of the hardcoded
     * "via chain WARP→Psiphon" (the old line claimed a chain
     * for every run, including direct CDN dials).
     */
    fun psiphonConnectSummaryLine(
        methodLabel: String,
        exitName: String,
        exitCode: String,
        cdnPart: String,
        cdnIp: String,
        cdnSni: String,
        protocol: String,
        downMbps: Double,
        upMbps: Double,
        pingMs: Long,
        chained: Boolean = true,
    ): String {
        val cdn = if (cdnPart.isBlank()) "no fronting (direct)"
        else {
            val via = buildString {
                append(cdnPart)
                if (cdnIp.isNotBlank()) append(" via $cdnIp")
                if (cdnSni.isNotBlank()) append(" (SNI $cdnSni)")
            }
            via
        }
        val proto = if (protocol.isBlank()) "" else ", protocol $protocol"
        val path = if (chained) "via chain WARP→Psiphon" else "direct dial (no WARP leg)"
        return "Connect summary — Psiphon ($methodLabel) $path, " +
            "${exitText(exitName, exitCode)}; CDN: $cdn$proto; " +
            "speed: ${speedText(downMbps, upMbps, pingMs)}"
    }

    /** The plain-WARP summary line (no CDN part, no fronting). */
    fun warpConnectSummaryLine(
        exitName: String,
        exitCode: String,
        downMbps: Double,
        upMbps: Double,
        pingMs: Long,
    ): String =
        "Connect summary — WARP, ${exitText(exitName, exitCode)}; " +
            "speed: ${speedText(downMbps, upMbps, pingMs)}"
}
