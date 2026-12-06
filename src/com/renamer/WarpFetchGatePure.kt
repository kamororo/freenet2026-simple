package com.renamer

/** 2.23 (Group B, WARP build) — pure fetch-gate decisions for
 *  the free-WARP fetch (WG/Amnezia section) and the shared
 *  ladder in WarpFree.runFetchInnerTagged. Pure Kotlin +
 *  java.* only, NO Android imports, so it is JVM-testable
 *  (see tests/TestMain223Warp.kt and TestMain224Warp.kt).
 *  The Android code only executes these decisions; the
 *  rules live here.
 *
 *  Rules:
 *  - free-box tap: a tap while the WG rung verifies REFUSES
 *    (never starts a second fetch, never cancels the rung);
 *    a tap while the ladder still runs CANCELS it; idle
 *    STARTS it.
 *  - fetch-owned CONNECTING suppression: a live WG tunnel
 *    that is a fetch-owned, unproven verify must never
 *    synthesise a CONNECTING stamp — but ONLY when no real
 *    attempt stamp exists (a stamped personal/chained
 *    connect keeps its legitimate CONNECTING).
 *  - fetch-verifying marker: set by tryWireGuardRung only
 *    (fetch-scoped, never on the personal/chained path);
 *    fresh for 180s, so a process death can never leave a
 *    stale marker suppressing a later real connect.
 *  - GOOL verdict (2.24): a GOOL win needs the 204 through
 *    the probe SOCKS AND the engine's own inner-WG evidence
 *    from THIS attempt — the "[inner] validating" line seen
 *    and no inner-failure line. A 204 with no inner line
 *    means the SOCKS that answered was not this GOOL
 *    process's (device log 2026-12-02: a 537ms "win"
 *    through a stale warm MASQUE session on 1820 while
 *    the GOOL process itself had died on the bind error).
 *  - 2.24 REVERTED (2.22 behaviour restored, user order
 *    2026-12-02): the 2.23 scan cache, adaptive stability
 *    rounds and parallel AETHER/GOOL lanes are GONE — the
 *    ladder probes sequentially again (see WarpFree
 *    probeAetherSequential / probeGoolRung and
 *    SharedScanner stabilityRecheck, 3 rounds). Their pure
 *    helpers were deleted with them.
 *    The 1.58 last-winner fast path was NOT removed: it is
 *    byte-identical in the 2.22 backup, i.e. it IS the
 *    previous version's behaviour, and it already saves
 *    exactly one config and returns early. */
object WarpFetchGatePure {

    /** The fetch-verifying marker is fresh for 180s
     *  (a rung verify is ~25s at most; the margin is
     *  for a slow headless proof, never for a leak —
     *  every teardown path clears it explicitly). */
    const val FETCH_VERIFYING_MAX_AGE_MS = 180_000L

    /** What a tap on the free-WARP box does. */
    enum class FreeBoxTap { START, CANCEL, REFUSE_RUNNING }

    /** The free-box tap decision: idle starts a fetch;
     *  a running ladder cancels; a running WG rung
     *  refuses (a second fetch must never start while
     *  the rung verifies, and the rung must never be
     *  cancelled out from under its own verify — the
     *  2.22 aggravator: a re-tap during the rung
     *  started a second fetch, and the first verify
     *  thread's failure branch then tore down the
     *  second fetch's tunnel). */
    fun onFreeBoxTap(fetchRunning: Boolean, rungRunning: Boolean): FreeBoxTap =
        when {
            !fetchRunning -> FreeBoxTap.START
            rungRunning -> FreeBoxTap.REFUSE_RUNNING
            else -> FreeBoxTap.CANCEL
        }

    /** The H10 synthesis gate (QuickConnect.state() +
     *  refresh()): suppress the CONNECTING claim for a
     *  live WG tunnel ONLY when it is a fetch-owned,
     *  unproven verify (marker set) AND no real attempt
     *  stamp exists. A stamped connect — personal,
     *  chained, or the fetch's own post-proof connect —
     *  keeps its legitimate CONNECTING; any other live
     *  method is untouched. */
    fun shouldSuppressFetchConnecting(
        liveMethod: String?,
        fetchVerifying: Boolean,
        hasLiveStamp: Boolean
    ): Boolean =
        liveMethod == "wireguard" && fetchVerifying && !hasLiveStamp

    /** The fetch-verifying marker's freshness: set
     *  recently, never in the future, never zero. */
    fun fetchVerifyingFresh(setAtMs: Long, nowMs: Long): Boolean {
        if (setAtMs <= 0L) return false
        if (nowMs < setAtMs) return false
        return nowMs - setAtMs <= FETCH_VERIFYING_MAX_AGE_MS
    }

    /** 2.24 (GOOL verdict) — the engine logs this line
     *  when its inner WireGuard validation STARTS
     *  ("[*] [inner] validating WireGuard tunnel with
     *  127.0.0.1:<port> (handshake + data-plane)...").
     *  It is the only per-attempt proof that the inner
     *  leg ran at all in THIS process: the outer
     *  MASQUE lines say nothing about the inner WG. */
    fun isGoolInnerValidatingLine(line: String): Boolean =
        line.contains("[inner] validating WireGuard tunnel")

    /** 2.24 (GOOL verdict) — the engine logs this when
     *  its inner WireGuard validation FAILS, either as
     *  the per-attempt line ("[-] inner wireguard
     *  <ip>:2408 attempt N failed: other: [inner]
     *  tunnel failed validation: other: verify
     *  timeout") or as the tunnel-end line ("[-]
     *  MASQUE tunnel ended: other: [inner] tunnel
     *  failed validation: other: verify timeout").
     *  Both carry "inner" + "failed validation". The
     *  outer MASQUE failures ("[outer] tunnel failed
     *  before validation", "masque: h2 connect-ip
     *  status 400") do NOT match — they are outer
     *  failures, not inner ones. */
    fun isGoolInnerFailedLine(line: String): Boolean =
        line.contains("inner") && line.contains("failed validation")

    /** 2.24 (GOOL verdict) — may this GOOL attempt be
     *  declared a winner? ALL THREE must hold:
     *  - the generate_204 through the probe SOCKS
     *    answered 200/204 ([codeOk]);
     *  - the engine's "[inner] validating" line was
     *    seen during THIS attempt ([sawInnerValidating]):
     *    without it the SOCKS that answered was not
     *    this GOOL process's (the 537ms false win:
     *    the process had died on the 1820 bind error
     *    and the 204 went through the stale warm
     *    MASQUE session still listening there);
     *  - NO inner-failure line was seen ([sawInnerFailed]
     *    false): the inner WG already failed its
     *    15s x2 validation inside the binary (device
     *    logs 2026-12-02: inner 162.159.143.174:2408
     *    and 172.66.3.170:2408, attempts 1+2, verify
     *    timeout) — a 204 beside that failure is not
     *    a GOOL win, it is outer-only traffic.
     *  A loser here saves NO config; the rung's
     *  lastGoolError carries the honest reason. */
    fun goolProbeWin(
        codeOk: Boolean,
        sawInnerValidating: Boolean,
        sawInnerFailed: Boolean
    ): Boolean =
        codeOk && sawInnerValidating && !sawInnerFailed

    /** 2.25 (W2-M1) — order the two inner lines by arrival
     *  time, so the verdict is a snapshot of the LATEST inner
     *  state instead of a sticky flag: a LATER "failed
     *  validation" beats an earlier "validating", and a LATER
     *  "validating" beats an earlier failure (the engine
     *  retried and recovered). [lastValidatingAtNs] /
     *  [lastFailedAtNs] are the monotonic arrival times of the
     *  last line of each kind (0 = never seen); the pair is
     *  (validating is latest, failed is latest). Equal times
     *  (both 0 — neither line arrived) give (false, false).
     *  2.26 (W3-L4) — the params are System.nanoTime() values,
     *  not milliseconds; the old `…Ms` names were a trap. */
    fun goolInnerEvidence(
        lastValidatingAtNs: Long,
        lastFailedAtNs: Long
    ): Pair<Boolean, Boolean> =
        (lastValidatingAtNs > lastFailedAtNs) to (lastFailedAtNs > lastValidatingAtNs)
}
