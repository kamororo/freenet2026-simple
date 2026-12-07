package com.renamer

/**
 * v1.31 — pure (JVM-tested) decisions for the "WARP builds by itself
 * and burns the budget on registration" fix (device log XMBh,
 * 2026-12-07 12:10:25–12:12:34 Tehran, v1.30).
 *
 * ROOT CAUSES (log-line evidence in v1.31-build-record.md):
 *  1. AutoPrep (v1.25) started a WARP registration at APP LAUNCH in
 *     home-auto mode (12:10:27.39, 4 s before any tap), with NO clean
 *     IP (a fresh install has an empty clean list), so its only leg was
 *     the direct POST to api.cloudflareclient.com — HttpsURLConnection
 *     walks every resolved address with a 15 s read timeout each:
 *     12:10:27.40 → 12:11:27.94 "Read timed out" (60 s).
 *  2. The tap's fetch verified 162.159.192.1 (SNI devices) in 0.6 s
 *     (12:10:32.47) but its registration WAITED on AutoPrep's per-tag
 *     RegistrationGuard lock for those 60 s; then AutoPrep's "gool"
 *     ensure (again direct-only) held the gool lock another 62 s
 *     (12:11:27.95 → 12:12:29.98). Clean-IP registration itself took
 *     1.4 s + 1.2 s + 1.4 s (12:11:27.96 → 12:11:31.94).
 *  3. ensureWarpExists' one 120 s clock covered registration too, so
 *     it expired 10 ms after the second enrolment (12:12:34.66/.67)
 *     with 0 gateways tested.
 */

/** Which taps (and which background hooks) may start a WARP build:
 *  registration, the clean-IP scan, the free-WARP fetch. */
object WarpTriggerGatePure {
    const val HOME_AUTO = "auto"
    const val HOME_WARP = "warp"
    const val HOME_PSIPHON = "psiphon"

    /** App launch / AutoPrep never builds WARP (no registration, no
     *  WARP scan, no fetch). Only a connect tap may. */
    const val LAUNCH_BUILDS_WARP = false

    /** May a connect tap with this home pick build WARP?
     *  - وارپ (plain, or + exit = the WARP→Psiphon chain): yes.
     *  - سایفون: only when the Psiphon sub-method is "direct" (in this
     *    app direct IS the WARP-chained dial). cdn (Akamai / Fastly /
     *    Bunny / edge / CDN-auto), conduit and Psiphon «اتصال خودکار»:
     *    never.
     *  - خودکار (home auto): yes — its race probes WARP and the chain
     *    (v1.15); a failed build falls through to Psiphon CDN (v1.30).
     *    It builds only on the tap, never at launch (v1.31). */
    fun tapMayBuildWarp(homeMethod: String, storedPsiphonMethod: String): Boolean =
        when (homeMethod) {
            HOME_WARP -> true
            HOME_PSIPHON -> PsiphonMethodsPure.sanitizeMethodOrAuto(storedPsiphonMethod) ==
                PsiphonMethodsPure.METHOD_DIRECT
            HOME_AUTO -> true
            else -> true
        }

    /** The connect-start background WARP gateway sweep (SharedScanner)
     *  runs only for a connect that uses WARP: the WARP engine, or a
     *  Psiphon run chained through the WARP leg (direct). A cdn /
     *  conduit Psiphon connect never scans WARP gateways. */
    fun connectMaySweepWarp(engineIsWarp: Boolean, psiphonChained: Boolean): Boolean =
        engineIsWarp || psiphonChained

    /** The network-change listener's WARP sweep runs only while WARP
     *  is actually in use (a live WARP session / WARP leg, or a WARP
     *  build in progress) — never as idle background work. */
    fun networkChangeMaySweep(warpInUse: Boolean, fetchActive: Boolean): Boolean =
        warpInUse || fetchActive

    /** ensureWarpExists' central gate: a build needs a tap that
     *  allows it (set by connectHome from [tapMayBuildWarp]). */
    fun ensureMayBuild(tapAllowsWarp: Boolean): Boolean = tapAllowsWarp

    /** The one tap line in the log: which pick the tap used and
     *  whether it may build WARP (XMBh could not tell the method). */
    fun tapLine(homeMethod: String, psiphonMethod: String, exit: String, mayBuild: Boolean): String =
        "Tap: home method=$homeMethod, Psiphon method=$psiphonMethod, exit=${exit.ifBlank { "auto" }} → " +
            (if (mayBuild) "WARP may be built on this tap" else "WARP is NOT built on this tap (Psiphon-only pick)")
}

/** Fast WARP registration: short legs, clean IP first, direct last. */
object WarpRegFastPure {
    /** Per-leg cap (connect + TLS + request + reply), wall clock. The
     *  clean-IP legs answered in 1.0–2.1 s in XMBh; v1.30 used 15 s
     *  per socket op, and the direct leg ran 60 s on one call. */
    const val LEG_TIMEOUT_MS = 8_000

    /** Asha's default enroll address — the one XMBh verified
     *  (162.159.192.1, SNI api.devices.cloudflare.com). Used when a
     *  caller has no clean IP, so no call is ever direct-only. */
    const val DEFAULT_CLEAN_IP = "162.159.192.1"

    fun effectiveCleanIp(cleanIp: String?): String =
        cleanIp?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_CLEAN_IP

    const val LEG_CLEAN = "clean-ip"
    const val LEG_CLEAN_ALT_SNI = "clean-ip-devices"
    const val LEG_DIRECT = "direct"
    const val LEG_TUNNEL = "tunnel"

    /** Leg order for one API call. Clean IP (verified SNI) first; the
     *  same IP with the devices SNI next (only when the first leg used
     *  the primary SNI); the hostname (direct) LAST — it is the slow
     *  one on filtered lines; the tunnel only when one is up. Legs run
     *  one after another (never in parallel): a parallel POST /reg
     *  could create two accounts. */
    fun legOrder(cleanIpSniIsPrimary: Boolean, hasTunnel: Boolean): List<String> {
        val out = mutableListOf(LEG_CLEAN)
        if (cleanIpSniIsPrimary) out += LEG_CLEAN_ALT_SNI
        out += LEG_DIRECT
        if (hasTunnel) out += LEG_TUNNEL
        return out
    }

    /** Worst case for one API call (all legs time out). */
    fun worstCaseCallMs(cleanIpSniIsPrimary: Boolean, hasTunnel: Boolean): Long =
        legOrder(cleanIpSniIsPrimary, hasTunnel).size * LEG_TIMEOUT_MS.toLong()

    /** How long the fetch waits for the parallel GOOL registration
     *  after the main one finished (it started at the same time). */
    const val GOOL_JOIN_MS = 25_000L
}

/** v1.31 — the WARP build clock in two phases: registration has its
 *  own short cap, and the gateway test gets its own 120 s that starts
 *  only when the identity is ready (XMBh: one 120 s clock was spent
 *  entirely on registration). */
object WarpBuildPhasePure {
    /** Registration (POST + PATCH enable + PATCH MASQUE, main + gool
     *  in parallel) must finish within this. Normal: ~4 s. */
    const val REG_BUDGET_MS = 45_000L
    /** The gateway test's own budget, from the moment the identity
     *  is ready. */
    const val TEST_BUDGET_MS = 120_000L

    /** regDoneAtMs <= 0 = registration not finished yet. */
    fun expired(buildStartMs: Long, regDoneAtMs: Long, nowMs: Long): Boolean =
        remainingMs(buildStartMs, regDoneAtMs, nowMs) <= 0L

    fun remainingMs(buildStartMs: Long, regDoneAtMs: Long, nowMs: Long): Long =
        if (regDoneAtMs <= 0L) (REG_BUDGET_MS - (nowMs - buildStartMs)).coerceAtLeast(0L)
        else (TEST_BUDGET_MS - (nowMs - regDoneAtMs)).coerceAtLeast(0L)

    fun mayRetry(buildStartMs: Long, regDoneAtMs: Long, nowMs: Long): Boolean =
        remainingMs(buildStartMs, regDoneAtMs, nowMs) >= WarpBuildBudgetPure.MIN_RETRY_LEFT_MS

    /** Upper bound on the whole build as the user sees it. */
    const val MAX_TOTAL_MS = REG_BUDGET_MS + TEST_BUDGET_MS
}
