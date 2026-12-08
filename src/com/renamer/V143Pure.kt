package com.renamer

/**
 * FreeNet2026(simple) v1.43 — pure models (JVM-tested in TestV143Model).
 *
 * Source: the v1.42 read-only audit (freenet-142/audit-v142.md, plan §5)
 * and the user's approval of 2026-12-08: many users on weak / slow lines;
 * every method must connect fast, nobody waits long, and reliability on a
 * slow line matters more than shaving seconds.
 *
 *  - [AutoLadderPure]       ONE fixed Psiphon auto ladder (§5.1): WARP+Psiphon →
 *                           Akamai → Fastly → Bunny → Edge, no reorder, no
 *                           demotion, every step tried, per-step budgets, caps.
 *  - [GlobalAutoPure]       global «خودکار» entry points B (no location) and C
 *                           (location chosen) (§5.2).
 *  - [PsiphonEntryPure]     which Psiphon-tab picks run the ladder; manual picks
 *                           stay locked.
 *  - [LadderHoldPure]       in-service redial between steps (TUN + notification
 *                           kept, no failed| flicker) (B11 / S5).
 *  - [RetryVerifyPure]      B5 — the pinned retry dials the verify's output.
 *  - [OwnTeardownPure]      B6 — proven teardown before a reconnect; a pair is
 *                           never forgotten for a failure our own teardown caused.
 *  - [WarpRescanPure]       B7 — in-connect rescan after our own session is gone;
 *                           H2 / H3 rungs get a fallback too.
 *  - [PowerTapPure]         B8 / B15 — a tap during a location switch cancels it;
 *                           the tap log uses captured values.
 *  - [StepAbortPure]        B10 — a scoped WARP step limit that never eats a
 *                           real user cancel.
 *  - [TeardownMarkerPure]   B14 — teardown markers carry the run's invocation.
 *  - [BogonPure]            B16 — poisoned (private / bogon) DNS answers dropped.
 *  - [DisconnectTagPure]    B17 — a disconnect is logged under the live engine.
 *  - [UpdateFallbackPure]   B18 — GitHub API 403 / rate limit → the plain
 *                           releases page, versioned User-Agent.
 *  - [DohCooldownPure]      S3 — DoH skipped per network key for 30 min after a
 *                           double failure.
 *  - [LastGoodByNetPure]    S8 — the last winning (IP, SNI) is per network key.
 *  - [WorkerPoolPure]       S11 — a single-IP dial uses a smaller worker pool.
 *  - [UdpGwArgsPure]        S12 — tun2proxy UDP via Psiphon's udpgw, with a
 *                           safe fallback to TCP-only when it fails.
 *  - [WarmLegPure]          S9 — a warm WARP session is reused as the chain leg
 *                           only after a live traffic check; else a fresh leg.
 */

// ---------------------------------------------------------------------------
// A. The ladder
// ---------------------------------------------------------------------------

object AutoLadderPure {

    enum class StepKind(
        val label: String,
        val labelFa: String,
        val method: String,
        val provider: String,
        val baseBudgetMs: Long,
    ) {
        WARP_PSIPHON("WARP+Psiphon", "وارپ + سایفون", PsiphonMethodsPure.METHOD_DIRECT, PsiphonMethodsPure.CDN_AUTO, 34_000L),
        AKAMAI("Psiphon+Akamai", "سایفون + Akamai", PsiphonMethodsPure.METHOD_CDN, PsiphonMethodsPure.CDN_AKAMAI, 24_000L),
        FASTLY("Psiphon+Fastly", "سایفون + Fastly", PsiphonMethodsPure.METHOD_CDN, PsiphonMethodsPure.CDN_FASTLY, 26_000L),
        BUNNY("Psiphon+Bunny", "سایفون + Bunny", PsiphonMethodsPure.METHOD_CDN, PsiphonMethodsPure.CDN_BUNNY, 12_000L),
        EDGE("Psiphon+Edge", "سایفون + لبهٔ CDN", PsiphonMethodsPure.METHOD_CDN, PsiphonMethodsPure.CDN_EDGE, 20_000L),
    }

    /** The user's exact order — never reordered, never filtered by a
     *  last-winner or demotion store. v1.44 (bug 5) EXCEPTION: the
     *  ORDER table itself is never rewritten, but the ladder RUNS
     *  the step of a usable saved winner first (WINNER_LEADS) —
     *  the winner is the most likely connect, and a stale one is
     *  cleared on failure. Without a winner the order above is
     *  exactly the run order. */
    val ORDER: List<StepKind> = listOf(
        StepKind.WARP_PSIPHON, StepKind.AKAMAI, StepKind.FASTLY, StepKind.BUNNY, StepKind.EDGE)
    const val STEP_COUNT = 5

    /** v1.44 (bug 5): a usable saved winner's step runs first in
     *  the ladder (the ORDER table above is unchanged). */
    const val WINNER_LEADS = true

    /** One-time extension when the step shows progress (judge running or
     *  live bytes on THIS invocation) — the v1.40 TierLivePure grace. */
    const val PROGRESS_EXTENSION_MS = 15_000L
    /** Step 1: the WARP leg (remembered pair; rotation inside). */
    const val WARP_LEG_MS = 12_000L
    /** Step 1: Psiphon over the leg (the cap is the step budget, 34 s). */
    const val CHAIN_PSIPHON_MS = 22_000L
    /** Step 2 short budget: the pinned SNI has one verified IP, or 0 pairs.
     *  v1.44 (bug 3b): 18 s — the 12 s short budget was shorter than a
     *  real Akamai dial needs (the SEQb pinned attempt burned 57 s
     *  across two tries; a dial that is cut at 12 s never proves
     *  anything). The base budget stays 24 s. */
    const val AKAMAI_SHORT_MS = 18_000L
    /** Step 5 short budget: no pair at all (bounded last-resort dial). */
    const val EDGE_LAST_RESORT_MS = 10_000L
    /** Psiphon «خودکار» total cap (worst case 34+24+26+12+20 = 116 s + waits). */
    const val PSIPHON_AUTO_CAP_MS = 150_000L
    /** Global «خودکار» (B): WARP 20 s + ladder 150 s. */
    const val GLOBAL_AUTO_CAP_MS = 170_000L
    /** A step waits at most this long for its own provider's pair verify. */
    const val PAIR_WAIT_MS = 3_000L
    /** Below this much cap left, no further step is started. */
    const val MIN_STEP_MS = 5_000L

    /** The ladder never demotes a provider and never reorders a step. */
    const val DEMOTES = false
    const val REORDERS = false

    data class Step(val n: Int, val kind: StepKind, val region: String)

    /** The five steps, in the fixed order, every one carrying [region]
     *  ("" = auto exit). A set region is NEVER replaced by "". */
    fun steps(region: String): List<Step> {
        val r = normRegion(region)
        return ORDER.mapIndexed { i, k -> Step(i + 1, k, r) }
    }

    fun normRegion(region: String?): String = region?.trim()?.uppercase() ?: ""

    /** The region a step dials — always the step's own (never the auto
     *  exit when a location is set). */
    fun regionForDial(step: Step): String = step.region

    /** The step's own budget (§5.1 table). */
    fun budgetMs(kind: StepKind, akamaiPinIps: Int = -1, zeroPairs: Boolean = false): Long = when (kind) {
        StepKind.AKAMAI -> if (zeroPairs || akamaiPinIps == 1) AKAMAI_SHORT_MS else kind.baseBudgetMs
        StepKind.EDGE -> if (zeroPairs) EDGE_LAST_RESORT_MS else kind.baseBudgetMs
        else -> kind.baseBudgetMs
    }

    /** The step budget clamped to what is left of the cap. */
    fun clampToCap(budgetMs: Long, elapsedMs: Long, capMs: Long): Long =
        minOf(budgetMs, capMs - elapsedMs).coerceAtLeast(0L)

    fun capReached(elapsedMs: Long, capMs: Long): Boolean = capMs - elapsedMs < MIN_STEP_MS

    /** Step 1 split: the Psiphon dial over the leg gets what is left of the
     *  34 s step after the leg (at most 22 s). */
    fun chainDialBudgetMs(stepBudgetMs: Long, legElapsedMs: Long): Long =
        minOf(CHAIN_PSIPHON_MS, stepBudgetMs - legElapsedMs).coerceAtLeast(0L)

    /** Why a step is structurally impossible (null = dial it). A step is
     *  NEVER skipped for having failed before (no demotion). [dialable] -1
     *  means unknown — dialled. */
    fun skipReason(kind: StepKind, hasWarpRecord: Boolean, dialable: Int, region: String): String? {
        if (kind == StepKind.WARP_PSIPHON && !hasWarpRecord) return "no WARP record"
        if (dialable == 0) return if (region.isBlank()) "0 entries for this step" else "0 entries in region ${region.uppercase()}"
        return null
    }

    /** A failed step never ends the tap: the ladder moves on unless the
     *  user cancelled or the cap is spent. */
    fun continuesAfterFailure(cancelled: Boolean, elapsedMs: Long, capMs: Long): Boolean =
        !cancelled && !capReached(elapsedMs, capMs)

    /** Whether the service must hold the TUN for a following step (every
     *  step but the last one that will run). */
    fun holdForNext(stepIndex0: Int, stepsTotal: Int): Boolean = stepIndex0 < stepsTotal - 1

    /** Bunny fail-fast: the first meek 404 (or the service's single-server
     *  verdict) ends the Bunny step at once. */
    fun bunnyFailFast(kind: StepKind, line: String): Boolean =
        kind == StepKind.BUNNY && (SingleServerFailFastPure.isMeek404(line) ||
            line.contains("single server dead on this path"))

    // ----- logging (one clear line per step event) -----

    private fun secs(ms: Long): String = "${(ms.coerceAtLeast(0L) + 500L) / 1000L}s"

    fun stepName(step: Step): String = step.kind.label

    /** "Auto ladder step N/5 <name> start (budget 26s, region US)" */
    fun startLine(step: Step, budgetMs: Long, extra: String = ""): String =
        "Auto ladder step ${step.n}/$STEP_COUNT ${step.kind.label} start (budget ${secs(budgetMs)}, region ${step.region.ifBlank { "auto" }}" +
            (if (extra.isNotBlank()) "; $extra" else "") + ")"

    /** "Auto ladder step N/5 <name> ok (traffic verified, 14s)" */
    fun okLine(step: Step, tookMs: Long, detail: String = "traffic verified"): String =
        "Auto ladder step ${step.n}/$STEP_COUNT ${step.kind.label} ok ($detail, ${secs(tookMs)})"

    /** "Auto ladder step N/5 <name> fail (<reason>, <secs>)" */
    fun failLine(step: Step, reason: String, tookMs: Long): String =
        "Auto ladder step ${step.n}/$STEP_COUNT ${step.kind.label} fail (${reason.ifBlank { "no tunnel" }}, ${secs(tookMs)})"

    /** "Auto ladder step N/5 <name> skip (<reason>, 0s)" */
    fun skipLine(step: Step, reason: String): String =
        "Auto ladder step ${step.n}/$STEP_COUNT ${step.kind.label} skip ($reason, 0s)"

    fun ladderStartLine(mode: String, region: String, skips: List<String>, capMs: Long): String =
        "AutoLadder: start — mode $mode, location ${region.ifBlank { "auto" }}, steps 1..$STEP_COUNT " +
            "(${ORDER.joinToString(" → ") { it.label }})" +
            (if (skips.isNotEmpty()) ", skips: ${skips.joinToString("; ")}" else "") +
            ", total cap ${capMs / 1000}s — fixed order, no demotion, no reorder"

    data class StepResult(val step: Step, val outcome: String, val tookMs: Long)

    fun summaryLine(results: List<StepResult>, totalMs: Long): String =
        "AutoLadder: summary — " + results.joinToString(" · ") {
            "${it.step.n} ${it.step.kind.label} ${it.outcome} ${secs(it.tookMs)}"
        } + " — total ${secs(totalMs)}"

    private val FA_DIGITS = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
    fun faDigits(n: Int): String = n.toString().map { c -> if (c in '0'..'9') FA_DIGITS[c - '0'] else c }.joinToString("")

    /** The notification / status text while a step runs. */
    fun progressFa(step: Step): String =
        "در حال امتحان ${step.kind.labelFa} (${faDigits(step.n)}/${faDigits(STEP_COUNT)})…"

    fun progressEn(step: Step): String =
        "Trying ${step.kind.label} (${step.n}/$STEP_COUNT)…"

    /** The user-facing failure: names the location and every step tried. */
    fun failureUserTextFa(region: String, tried: List<StepResult>): String {
        val where = if (region.isBlank()) "" else " با لوکیشن ${region.uppercase()}"
        val list = tried.joinToString("، ") { it.step.kind.labelFa }
        return "اتصال خودکار$where وصل نشد — امتحان شد: ${list.ifBlank { "هیچ مرحله‌ای (سرور مناسبی نبود)" }}. " +
            "اینترنت را چک کن و دوباره بزن، یا لوکیشن «خودکار» را امتحان کن."
    }

    /** v1.47 (item 3, English audit): the English twin — the
     *  Persian text is byte-identical. */
    fun failureUserTextEn(region: String, tried: List<StepResult>): String {
        val where = if (region.isBlank()) "" else " with location ${region.uppercase()}"
        val list = tried.joinToString(", ") { it.step.kind.label }
        return "Auto connect$where failed — tried: ${list.ifBlank { "no step (no suitable server)" }}. " +
            "Check your connection and try again, or try the “Auto” location."
    }
}

// ---------------------------------------------------------------------------
// B / C. Global «خودکار»
// ---------------------------------------------------------------------------

object GlobalAutoPure {
    enum class Entry {
        /** No location: plain WARP (20 s hard limit), first verified
         *  connection wins; else the Psiphon ladder to the auto exit. */
        B_WARP_THEN_LADDER,
        /** Location X: plain WARP cannot exit at X, so it is not tried; the
         *  ladder runs with every step carrying X (step 1 = WARP→Psiphon
         *  chain exiting at X). */
        C_LADDER_TO_LOCATION,
    }

    const val WARP_STEP_LIMIT_MS = 20_000L

    fun entry(location: String?): Entry =
        if (location.isNullOrBlank()) Entry.B_WARP_THEN_LADDER else Entry.C_LADDER_TO_LOCATION

    /** Plain WARP may be adopted only with no location picked (B9). */
    fun mayAdoptPlainWarp(location: String?): Boolean = location.isNullOrBlank()

    fun ladderRegion(location: String?): String = AutoLadderPure.normRegion(location)

    /** Global auto never reads the stored manual Psiphon method / provider
     *  (B4): the ladder dials each step's own method + provider. */
    const val IGNORES_STORED_PROVIDER = true

    /** S1: the first verified connection wins — no speed race, no second
     *  probe after a working WARP, no reconnect of the winner. */
    fun stopAfterWarp(warpVerified: Boolean): Boolean = warpVerified

    fun capMs(entry: Entry): Long = when (entry) {
        Entry.B_WARP_THEN_LADDER -> AutoLadderPure.GLOBAL_AUTO_CAP_MS
        Entry.C_LADDER_TO_LOCATION -> AutoLadderPure.PSIPHON_AUTO_CAP_MS
    }

    fun planLine(entry: Entry, location: String?): String = when (entry) {
        Entry.B_WARP_THEN_LADDER ->
            "Auto (global): no location — WARP first (hard limit ${WARP_STEP_LIMIT_MS / 1000}s, first verified connection wins), " +
                "else the Psiphon ladder to the auto exit (stored manual Psiphon pick ignored); total cap ${AutoLadderPure.GLOBAL_AUTO_CAP_MS / 1000}s"
        Entry.C_LADDER_TO_LOCATION ->
            "Auto (global): location ${location?.uppercase()} — plain WARP NOT tried (it cannot exit there); " +
                "the Psiphon ladder runs with every step exiting at ${location?.uppercase()} (step 1 = WARP→Psiphon chain); total cap ${AutoLadderPure.PSIPHON_AUTO_CAP_MS / 1000}s"
    }
}

// ---------------------------------------------------------------------------
// Psiphon tab: ladder vs. manual lock
// ---------------------------------------------------------------------------

object PsiphonEntryPure {
    /** Psiphon «خودکار» — the method auto, or cdn with provider auto — runs
     *  the ladder. */
    fun usesLadder(method: String, provider: String): Boolean {
        val m = method.trim().lowercase()
        if (PsiphonMethodsPure.isAutoMethod(m)) return true
        return m == PsiphonMethodsPure.METHOD_CDN &&
            PsiphonMethodsPure.sanitizeCdnProvider(provider) == PsiphonMethodsPure.CDN_AUTO
    }

    /** A manual CDN provider pick stays locked (no fallback to another
     *  provider). */
    fun isManualLock(method: String, provider: String): Boolean =
        method.trim().lowercase() == PsiphonMethodsPure.METHOD_CDN &&
            PsiphonMethodsPure.sanitizeCdnProvider(provider) != PsiphonMethodsPure.CDN_AUTO
}

// ---------------------------------------------------------------------------
// B11 / S5 — in-service redial between steps
// ---------------------------------------------------------------------------

object LadderHoldPure {
    /** Intent extras (main → :psiphon). */
    const val EXTRA_HOLD = "ladder_hold"
    const val EXTRA_REDIAL = "ladder_redial"
    const val EXTRA_NOTIF_TEXT = "ladder_notif_text"
    const val EXTRA_LEG_SOCKS = "leg_socks"

    /** A held service tears itself down when no next step arrives in
     *  time (main process died / ladder ended without a stop). */
    const val HOLD_MAX_MS = 15_000L

    const val STEP_FAILED_PREFIX = "connecting|step-failed|"

    /** The status a held step failure writes: keeps the connecting| prefix
     *  (no failed| flicker in the UI) and names the invocation. */
    fun stepFailedStatus(invocationId: Long, reason: String): String =
        "$STEP_FAILED_PREFIX$invocationId|" + reason.replace("|", "/").take(200)

    /** The step failure for [invocationId], or null when the status is not
     *  a step failure of that invocation. */
    fun stepFailedReason(status: String, invocationId: Long): String? {
        if (!status.startsWith(STEP_FAILED_PREFIX)) return null
        val rest = status.removePrefix(STEP_FAILED_PREFIX)
        val inv = rest.substringBefore('|').toLongOrNull() ?: return null
        if (inv != invocationId) return null
        return rest.substringAfter('|', "")
    }

    fun isStepFailed(status: String): Boolean = status.startsWith(STEP_FAILED_PREFIX)

    /** The service keeps its TUN for the redial only when it holds one, is
     *  not bridged (no live session) and was not stopped. Otherwise the
     *  normal supersede path runs (TUN rebuilt). */
    fun mayRedialInPlace(redialRequested: Boolean, tunFd: Int, bridged: Boolean, connected: Boolean,
                         stopped: Boolean, destroyed: Boolean): Boolean =
        redialRequested && tunFd >= 0 && !bridged && !connected && !stopped && !destroyed

    /** A failure of a run started with hold=true does NOT tear down. */
    fun holdsOnFailure(holdRequested: Boolean, bridged: Boolean): Boolean = holdRequested && !bridged

    /** Main side: the step's give-up (timeout / failure) stops the service
     *  only when no further step follows. */
    fun stopOnGiveUp(hold: Boolean): Boolean = !hold
}

// ---------------------------------------------------------------------------
// B5 — the pinned retry dials the verify's output
// ---------------------------------------------------------------------------

object RetryVerifyPure {
    /** The retry joins the verify (bounded) before its config is built. */
    const val JOIN_VERIFY_MAX_MS = 8_000L

    fun joinsVerify(forceFreshVerify: Boolean): Boolean = forceFreshVerify

    /** The pairs the retry dials: the verify's own output when it finished
     *  (pairs it dropped are gone), else the store re-read. */
    fun <T> pairsForDial(verifyResult: List<T>?, storedNow: List<T>): List<T> = verifyResult ?: storedNow
}

// ---------------------------------------------------------------------------
// B6 — proven teardown; never forget a pair for a self-inflicted failure
// ---------------------------------------------------------------------------

object OwnTeardownPure {
    const val PAIR_KEEP_WINDOW_MS = 3_000L
    const val PROVEN_TEARDOWN_WAIT_MS = 5_000L

    /** A remembered WARP pair may be dropped only when the failed dial
     *  started ≥ 3 s after our own last teardown. */
    fun mayForgetPair(dialStartMs: Long, lastOwnTeardownMs: Long): Boolean =
        lastOwnTeardownMs <= 0L || dialStartMs - lastOwnTeardownMs >= PAIR_KEEP_WINDOW_MS

    /** Our own session is proven gone. */
    fun teardownProven(vpnClientRunning: Boolean, aetherCliAlive: Boolean, psiphonLive: Boolean,
                       vpnTransportPresent: Boolean): Boolean =
        !vpnClientRunning && !aetherCliAlive && !psiphonLive && !vpnTransportPresent
}

// ---------------------------------------------------------------------------
// B7 — WARP rescan + rung fallback
// ---------------------------------------------------------------------------

object WarpRescanPure {
    /** v1.44 (Issue 2) RETIRED: how long the in-connect rescan
     *  waited for our own session to be gone — the old 4 s
     *  poll checked ONLY isAnyVpnOn, never the aether CLI
     *  process or the session-start claim, so the rescan ran
     *  while our own attempt was still up and returned null
     *  (tap 1 failed, tap 2 worked). The rescan now waits
     *  for the PROVEN teardown (OwnTeardownPure, 5 s) via
     *  SimpleConnect.waitOwnTeardown. Kept so the constant
     *  stays source-visible; nothing reads it anymore. */
    const val OWN_VPN_GONE_WAIT_MS = 4_000L

    /** The rung fallback: AETHER ↔ GOOL as before; the H2 / H3 (Xray MASQUE)
     *  rungs now fall back to the AETHER MASQUE session rung. WG has none. */
    // Same strings as WarpFree.RUNG_* (WarpFree is Android-only; the
    // TestV143Model source check pins the equality).
    const val RUNG_AETHER = "aether-masque"
    const val RUNG_H3 = "masque-h3"
    const val RUNG_H2 = "masque-h2"
    const val RUNG_GOOL = "gool"

    fun rungFallback(rung: String): String? = when (rung) {
        RUNG_AETHER -> RUNG_GOOL
        RUNG_GOOL -> RUNG_AETHER
        RUNG_H2, RUNG_H3 -> RUNG_AETHER
        else -> null
    }
}

// ---------------------------------------------------------------------------
// B8 / B15 — the power tap
// ---------------------------------------------------------------------------

object PowerTapPure {
    enum class Branch { IGNORED_DISCONNECTING, CANCEL_SWITCH, CANCEL, DISCONNECT, CONNECT }

    fun branch(disconnecting: Boolean, switchingExit: Boolean, busy: Boolean, connected: Boolean): Branch = when {
        disconnecting -> Branch.IGNORED_DISCONNECTING
        switchingExit -> Branch.CANCEL_SWITCH
        busy -> Branch.CANCEL
        connected -> Branch.DISCONNECT
        else -> Branch.CONNECT
    }

    fun label(b: Branch): String = when (b) {
        Branch.IGNORED_DISCONNECTING -> "ignored-disconnecting"
        Branch.CANCEL_SWITCH -> "cancel-switch"
        Branch.CANCEL -> "cancel"
        Branch.DISCONNECT -> "disconnect"
        Branch.CONNECT -> "connect"
    }

    /** The tap log line, from values captured at tap time (B15). */
    fun logLine(busy: Boolean, disconnecting: Boolean, switching: Boolean, connected: Boolean, live: String, branch: Branch): String =
        "power tap: busy=$busy disconnecting=$disconnecting switching=$switching connected=$connected live=$live branch=${label(branch)}"

    /** awaitPreviousConnectGone kills the previous worker's WARP session
     *  only when that worker was really cancelled. */
    fun mayKillPreviousSession(previousCancelled: Boolean): Boolean = previousCancelled
}

// ---------------------------------------------------------------------------
// B10 — a scoped step abort
// ---------------------------------------------------------------------------

object StepAbortPure {
    /** After a step watchdog fired, the shared cancel flag is cleared again
     *  only when no real user cancel landed meanwhile (cancelSeq unchanged). */
    fun mayClearAfterStepAbort(stepAbortFired: Boolean, cancelSeqAtStart: Long, cancelSeqNow: Long): Boolean =
        stepAbortFired && cancelSeqAtStart == cancelSeqNow
}

// ---------------------------------------------------------------------------
// B14 — teardown markers carry the run's invocation
// ---------------------------------------------------------------------------

object TeardownMarkerPure {
    fun format(nowMs: Long, proven: Boolean, fd: Int, closed: Boolean, invocationId: Long): String =
        TunStopHandshakePure.formatMarker(nowMs, proven, fd, closed) + " inv=$invocationId"

    fun invocationOf(content: String?): Long? =
        content?.let { Regex("\\binv=(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() }

    /** A marker proves the stop of [expectedInvocation] (≤ 0 = any run, e.g.
     *  after a main-process restart). A marker written by another run's
     *  teardown never proves this one. */
    fun provenFor(content: String?, sinceMs: Long, expectedInvocation: Long): Boolean {
        if (!TunStopHandshakePure.markerProven(content, sinceMs)) return false
        if (expectedInvocation <= 0L) return true
        val inv = invocationOf(content) ?: return true
        return inv == expectedInvocation
    }
}

// ---------------------------------------------------------------------------
// B16 — private / bogon DNS answers are poisoned
// ---------------------------------------------------------------------------

object BogonPure {
    private fun octets(ip: String): IntArray? {
        val p = ip.trim().split('.')
        if (p.size != 4) return null
        val out = IntArray(4)
        for (i in 0..3) {
            val v = p[i].toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }

    /** RFC1918, loopback, CGNAT, link-local, "this network", TEST-NETs,
     *  benchmarking, multicast, reserved and broadcast. An unparseable
     *  string is NOT called a bogon (IPv6 handling is the caller's). */
    fun isBogon(ip: String): Boolean {
        val o = octets(ip) ?: return false
        val a = o[0]; val b = o[1]; val c = o[2]
        return a == 0 || a == 10 || a == 127 ||
            (a == 100 && b in 64..127) ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 0 && (c == 0 || c == 2)) ||
            (a == 192 && b == 168) ||
            (a == 198 && (b == 18 || b == 19)) ||
            (a == 198 && b == 51 && c == 100) ||
            (a == 203 && b == 0 && c == 113) ||
            a >= 224
    }

    fun dropBogons(ips: List<String>): List<String> = ips.filter { !isBogon(it) }

    fun poisonedLogLine(host: String, dropped: List<String>): String =
        "Psiphon DNS poisoned: $host -> ${dropped.joinToString(", ")} (private / bogon answer dropped — never a TLS candidate or live-DNS IP)"
}

// ---------------------------------------------------------------------------
// B17 — disconnect log tag
// ---------------------------------------------------------------------------

object DisconnectTagPure {
    /** The AppLog section a disconnect is logged under: the live engine's. */
    fun sectionFor(liveEngineKey: String?): String = when (liveEngineKey) {
        "warp" -> "warp"
        "psiphon" -> "psiphon"
        else -> "simple"
    }
}

// ---------------------------------------------------------------------------
// B18 — update check: 403 / rate limit
// ---------------------------------------------------------------------------

object UpdateFallbackPure {
    fun userAgent(version: String): String = "FreeNet2026-simple-updater/${version.ifBlank { "0" }} (Android)"

    const val API_VERSION_HEADER = "X-GitHub-Api-Version"
    const val API_VERSION = "2022-11-28"

    /** The GitHub API refused: 403 / 429 is the unauthenticated rate limit
     *  (60/h per IP — shared IPs hit it) or an API block. */
    fun apiRefused(code: Int): Boolean = code == 403 || code == 429

    fun isRateLimited(code: Int, remainingHeader: String?): Boolean =
        code == 429 || (code == 403 && remainingHeader?.trim() == "0")

    /** The tag from the GitHub "/<repo>/releases/latest" redirect
     *  (Location: …/releases/tag/<tag>). */
    fun tagFromLatestRedirect(location: String?): String? {
        val l = location?.trim() ?: return null
        val m = Regex("/releases/tag/([^/?#]+)").find(l) ?: return null
        return java.net.URLDecoder.decode(m.groupValues[1], "UTF-8").takeIf { it.isNotBlank() }
    }

    // The URLs themselves live in UpdateCheckPure (the ONE file a GitHub
    // URL may appear in — TestMainSimple's separation check).
    fun expandedAssetsUrl(repo: String, tag: String): String = UpdateCheckPure.expandedAssetsUrl(repo, tag)

    fun downloadUrl(repo: String, tag: String, name: String): String = UpdateCheckPure.releaseDownloadUrl(repo, tag, name)

    /** The asset names in the expanded-assets HTML (hrefs to
     *  /<repo>/releases/download/<tag>/<name>). */
    fun assetNamesFromHtml(html: String, repo: String, tag: String): List<String> {
        val prefix = "/$repo/releases/download/$tag/"
        val out = LinkedHashSet<String>()
        Regex("href=\"([^\"]+)\"").findAll(html).forEach { m ->
            val h = m.groupValues[1]
            val i = h.indexOf(prefix)
            if (i >= 0) {
                val name = h.substring(i + prefix.length).substringBefore('?').substringBefore('#')
                if (name.isNotBlank() && !name.contains('/')) out += java.net.URLDecoder.decode(name, "UTF-8")
            }
        }
        return out.toList()
    }
}

// ---------------------------------------------------------------------------
// S3 — DoH cooldown per network key
// ---------------------------------------------------------------------------

object DohCooldownPure {
    const val COOLDOWN_MS = 30 * 60 * 1000L

    fun record(map: Map<String, Long>, netKey: String, nowMs: Long): Map<String, Long> =
        map.filterValues { it > nowMs } + (netKey.ifBlank { "unknown" } to nowMs + COOLDOWN_MS)

    fun isBlocked(map: Map<String, Long>, netKey: String, nowMs: Long): Boolean =
        (map[netKey.ifBlank { "unknown" }] ?: 0L) > nowMs

    fun logLine(netKey: String): String =
        "Psiphon DoH: both endpoints failed on network “$netKey” — DoH skipped here for ${COOLDOWN_MS / 60000} min (direct DNS + bogon filter instead)"
}

// ---------------------------------------------------------------------------
// S8 — last-good pair per network key
// ---------------------------------------------------------------------------

object LastGoodByNetPure {
    private const val SEP = "\u001f"
    private const val ROW = "\u001e"
    const val MAX_KEYS = 12

    fun decode(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (row in raw.split(ROW)) {
            val k = row.substringBefore(SEP, "")
            val v = row.substringAfter(SEP, "")
            if (k.isNotBlank() && v.isNotBlank()) out[k] = v
        }
        return out
    }

    fun encode(map: Map<String, String>): String =
        map.entries.toList().takeLast(MAX_KEYS).joinToString(ROW) { "${it.key}$SEP${it.value}" }

    fun put(map: Map<String, String>, netKey: String, encodedLastGood: String): Map<String, String> {
        val m = LinkedHashMap(map)
        m.remove(netKey)
        m[netKey] = encodedLastGood
        return m
    }

    /** v1.44 (Feature 4): drop THIS network's entry (the winner
     *  failed, so the retry re-scans). Returns the removed
     *  encoded value ("" when there was none) so the caller
     *  can clear the legacy v127 key only when it holds the
     *  same value. */
    fun remove(map: Map<String, String>, netKey: String): Pair<Map<String, String>, String> {
        val m = LinkedHashMap(map)
        val removed = m.remove(netKey) ?: ""
        return m to removed
    }

    /** Only THIS network's last-good leads; another network's never does. */
    fun forKey(map: Map<String, String>, netKey: String): String = map[netKey] ?: ""
}

// ---------------------------------------------------------------------------
// S11 — worker pool for a single-IP dial
// ---------------------------------------------------------------------------

object WorkerPoolPure {
    const val SINGLE_IP_POOL = 6

    fun forDial(basePool: Int, method: String, distinctPairIps: Int): Int =
        if (method == PsiphonMethodsPure.METHOD_CDN && distinctPairIps == 1) minOf(basePool, SINGLE_IP_POOL) else basePool
}

// ---------------------------------------------------------------------------
// S12 — tun2proxy UDP via Psiphon udpgw
// ---------------------------------------------------------------------------

object UdpGwArgsPure {
    const val FLAG = "--udpgw-server"
    /** A native run that returns this fast (not stopped by us) failed to
     *  start — the :tun host re-runs it without udpgw once. */
    const val QUICK_EXIT_MS = 3_000L

    fun psiphonArgs(port: Int, udpgw: Boolean): String =
        "tun2proxy --proxy socks5://127.0.0.1:$port --dns virtual" +
            (if (udpgw) " $FLAG ${UdpGwPure.UDPGW_SERVER_ADDRESS}" else "") +
            " --verbosity off"

    fun hasUdpgw(args: String): Boolean = args.contains(FLAG)

    fun stripUdpgw(args: String): String =
        Regex("\\s*--udpgw-(server|connections|keepalive)\\s+\\S+").replace(args, "").trim().replace(Regex("\\s+"), " ")

    fun retryWithoutUdpgw(args: String, ranMs: Long, stopRequested: Boolean): Boolean =
        hasUdpgw(args) && !stopRequested && ranMs < QUICK_EXIT_MS
}

// ---------------------------------------------------------------------------
// S9 — warm WARP session as the chain leg
// ---------------------------------------------------------------------------

object WarmLegPure {
    /** The warm session is used only when it passes real traffic right now;
     *  anything else falls back to a fresh leg. */
    fun useWarm(warmTaken: Boolean, trafficCode: Int): Boolean = warmTaken && (trafficCode == 200 || trafficCode == 204)

    fun socksUrl(port: Int): String = "127.0.0.1:$port"
}
