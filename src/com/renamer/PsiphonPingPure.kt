package com.renamer

/**
 * v1.19 (user item 7 — «پینگ توی روش سایفون هم بعضی وقتا باگ داره
 * توی باکسش پینگ نشون داده نمیشه») — the Psiphon ping decision,
 * pure so the JVM suite pins it.
 *
 * THE BUG: the ping was measured twice (connect summary, auto race)
 * and stored NOWHERE the info box reads. The box reads
 * QuickConnect.lastPingMs (renamer_settings/last_connect_ping_ms),
 * written ONLY by QuickConnect.recordProven — and no Psiphon path
 * ever called recordProven with M_PSIPHON. So a fresh install showed
 * «—» on every Psiphon connect, and after a WARP session the box
 * showed the OLD WARP ping under «سایفون» (present but the wrong
 * method's value) — until a WARP connect with no ping cleared it
 * (recordProven's pingMs=-1 REMOVES the stored ping).
 *
 * THE FIX: a Psiphon stats prover (main process, gen/startMs-guarded,
 * like VpnClientService.startSessionStatsProver) measures the ping
 * through the Psiphon SOCKS and calls recordProven(M_PSIPHON, ping)
 * on the first success — NEVER with -1. The decision below is what
 * the box shows: a stored ping counts ONLY when it belongs to the
 * live method and the live session generation; anything else is «—»
 * (or a clearly-marked leg-only fallback, never a bare number that
 * pretends to be the Psiphon ping).
 */
object PsiphonPingPure {

    /** What the info box shows for the ping line. */
    enum class PingShow { VALUE, FALLBACK_MARKED, DASH }

    data class PingDecision(val show: PingShow, val pingMs: Long, val retry: Boolean)

    /**
     * Decide what to show. [storedMethod] / [storedPingMs] are what
     * recordProven last stored; [liveMethod] is the live engine key
     * ("psiphon" / "warp" / null); [legFallbackMs] is the WARP-leg
     * latency, -1 when unknown; [sessionGen] / [pingGen] are the
     * session generation the ping was measured under vs the live one.
     */
    fun decidePingToShow(
        storedMethod: String?,
        storedPingMs: Long,
        liveMethod: String?,
        legFallbackMs: Long,
        sessionGen: Long,
        pingGen: Long,
    ): PingDecision {
        if (liveMethod != "psiphon") {
            // Not a Psiphon session — this helper does not decide
            // other methods' pings.
            return PingDecision(PingShow.DASH, -1L, false)
        }
        if (storedMethod == "psiphon" && storedPingMs >= 0 && pingGen == sessionGen) {
            return PingDecision(PingShow.VALUE, storedPingMs, false)
        }
        // No own ping yet (or a stale one from a previous session):
        // keep retrying — the prover retries on its cadence, so the
        // box must never settle on «—» while the tunnel is up.
        if (legFallbackMs >= 0) {
            return PingDecision(PingShow.FALLBACK_MARKED, legFallbackMs, true)
        }
        return PingDecision(PingShow.DASH, -1L, true)
    }

    /** The ping line's text: a value is "157 ms"; a fallback is
     *  marked ("~90 ms" — leg-only, not the Psiphon ping); a dash
     *  is «—» and only before the first probe lands. */
    fun pingText(decision: PingDecision): String = when (decision.show) {
        PingShow.VALUE -> "${decision.pingMs} ms"
        PingShow.FALLBACK_MARKED -> "~${decision.pingMs} ms"
        PingShow.DASH -> "—"
    }
}
