package com.renamer

/** v1.20 — the WARP judge's DECISION rules, pure Kotlin, no
 *  Android imports, JVM-testable (see TestV120Model).
 *
 *  THE 4t4i LOG (user device test of v1.19, 2026-12-06
 *  05:46:57–05:51:07, WARP standalone) proved the v1.8–v1.19
 *  judge is broken on this user's network: the judge killed
 *  EVERY working tunnel ~5–7 s after «real traffic passed» —
 *  first probes 46–76 KB/s, re-probes 100–168 KB/s, all below
 *  the 300 KB/s floor — while his network's STEADY state is
 *  66–90 KB/s down (the two surviving summaries). The floor
 *  is above what his network can ever do, so the floor can
 *  never pass there. The rotation that followed almost always
 *  failed (204.2 TLS certificate unknown every time; 198.2 /
 *  192.2 connect-ip 400 seconds after serving a working
 *  tunnel; GOOL burning 46 s), so killing the working tunnel
 *  left him with nothing — three taps to connect. Taps 3 and
 *  5 stuck only by luck («no re-probe — accepted» at 46 KB/s;
 *  «settling for the fastest slow one»). The button never went
 *  green because the tunnel was killed ~5 s after traffic
 *  verification, before any stable green state — and green
 *  needs busy=false, which only happens when the connect
 *  worker returns (SimpleHomeActivity.currentState: busy ->
 *  CONNECTING, whatever the service already proved).
 *
 *  v1.20 RULES (the judge is measurement-only from now on):
 *  - A traffic-verified tunnel is NEVER killed for being
 *    slow. A slow working tunnel beats no tunnel. The judge
 *    measures, records the per-gateway speed for future
 *    gateway ranking, and may suggest — never kills, never
 *    rotates. [FreeportPure.confirmJudge] always ACCEPTs.
 *  - GREEN AT TRAFFIC-VERIFIED: the judge runs DETACHED
 *    (SimpleConnect.startWarpPostConnectMeasure), AFTER the
 *    connect worker returns green — never inside the worker.
 *  - COLD-WINDOW: any speed measurement in the first
 *    [WARMUP_WINDOW_MS] after traffic verification is
 *    warm-up, not a verdict. It is recorded for gateway
 *    ranking (the judge's per-gateway number) but NEVER a
 *    session baseline for the SpeedGuard/scout, and NEVER a
 *    kill/rotate trigger. Only a measurement taken AFTER the
 *    warm-up window may become the session baseline.
 *  - ROTATION (of a live tunnel) does not exist any more on
 *    the WARP path: the only remaining gateway hunt is the
 *    session-start replacement loop, which runs only while NO
 *    tunnel is up (the session never came up), so there is no
 *    old tunnel to keep — and it never re-dials a gateway
 *    this connect already tried (the exclusion set is shared
 *    with the wrapper now, v1.20 item 7). A dead tunnel's
 *    replacement still dials the new gateway FIRST and only
 *    switches after the new one is traffic-verified.
 *  - SAME-SESSION GUARD: the detached measurement only ever
 *    touches the session it was spawned for ([sameSession]:
 *    same generation, service running, tag "warp"). A tap, a
 *    disconnect, or a newer connect in between makes it a
 *    no-op — it never measures, records, or baselines a
 *    session that is not its own. */
object WarpJudgePure {

    /** The cold window after traffic verification: a speed
     *  measurement younger than this is warm-up (slow-start
     *  dominates it — the 4t4i log's cold probes were 46–76
     *  KB/s on tunnels that then ran 66–90 KB/s steady). */
    const val WARMUP_WINDOW_MS = 30_000L

    /** True when a measurement taken [ageMs] after traffic
     *  verification is still inside the cold window. */
    fun isColdMeasurement(ageMs: Long): Boolean = ageMs < WARMUP_WINDOW_MS

    /** May this measurement become the live session's baseline
     *  (the number the SpeedGuard/scout arm on)? Only a WARM
     *  real measurement — cold measurements are ranking-only,
     *  never a baseline (v1.20 item 4). A failed probe (< 0)
     *  is never a baseline at any age. */
    fun shouldSaveSessionBaseline(ageMs: Long, speedKbps: Double): Boolean =
        ageMs >= WARMUP_WINDOW_MS && speedKbps >= 0

    /** May this measurement be recorded for gateway ranking
     *  (the per-gateway speed memory)? Any REAL measurement —
     *  cold or warm — is a ranking signal (v1.20 item 1: the
     *  judge "records the baseline for future gateway
     *  ranking"). A failed probe (< 0) proves nothing and is
     *  never recorded. */
    fun shouldRecordForRanking(speedKbps: Double): Boolean = speedKbps >= 0

    /** Is the session the detached measurement is looking at
     *  still the session it was spawned for? The generation
     *  must match, the service must still be running, and the
     *  tag must be "warp" — anything else means the session
     *  was replaced or stopped, and the measurement is a
     *  no-op (it must never measure, record, or baseline a
     *  session that is not its own). */
    fun sameSession(
        genNow: Int,
        genAtSpawn: Int,
        isRunning: Boolean,
        sessionTag: String?
    ): Boolean = isRunning && sessionTag == "warp" && genNow == genAtSpawn
}
