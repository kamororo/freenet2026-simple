package com.renamer

/** v1.8 — the Freeport WARP items' DECISION logic, pure Kotlin +
 *  java.* only, NO Android imports, so it is JVM-testable (see
 *  TestMainSimple.kt). The Android code (SimpleConnect,
 *  VpnClientService, WarpFree) only executes these decisions; the
 *  numbers and the rules live here.
 *
 *  Source of the numbers: Freeport 3.2.21 (WarpEngine.kt,
 *  reviewed 2026-12-05 — see ~/workspace/tools/freeport-review/
 *  review-fa.md). Freeport's code is AGPL-3.0 and is NOT copied
 *  — only the ideas and the published constants are reused, with
 *  our own implementation on our own engines.
 *
 *  HARD CONSTRAINTS (user order 2026-12-05): (1) nothing here may
 *  slow down the app or the connection — the fast path stays
 *  exactly as-is on the happy path; (2) every shipped item is
 *  really implemented, pinned by a JVM test (see the v1.8 build
 *  record for what was left out and why). */
object FreeportPure {

    // ---------- item 2: the speed judge before handover ----------
    /** Freeport's judge floor: the reference speed a measured
     *  gateway is compared against in the log (WG-warm: 120 —
     *  we have no warm-WG judge, so one floor for every TUN
     *  rung). v1.20 (4t4i log): the floor is a MEASUREMENT
     *  reference only — it NEVER decides anything any more. A
     *  proven tunnel is never killed or rotated for measuring
     *  below it (the user's network runs 66–90 KB/s steady,
     *  so the 300 floor could never pass there, and the judge
     *  killed every working tunnel on it). See [WarpJudgePure].
     *  The floor is still the scout's swap bar (a candidate
     *  must clear it to be worth swapping to). */
    const val JUDGE_FLOOR_KBPS = 300.0
    /** The judge probe is the race's own 256 KiB probe
     *  (SimpleConnect.RACE_SPEED_PROBE_BYTES) — no new probe
     *  size, no new URL. */
    const val JUDGE_PROBE_BYTES = 256L * 1024L
    /** The judge must sit INSIDE the existing 12 s verify
     *  budget, not add seconds on top of it. When the verify
     *  already ate all but this much of the budget, the judge
     *  is SKIPPED (the gateway is accepted — a slow verify is
     *  not proof of a slow gateway) instead of stretching the
     *  connect. 3 s is enough to tell >= 300 KB/s from far
     *  slower: 256 KiB at the floor takes ~0.85 s.
     *
     *  SUPERSEDED (v1.9 fix, SBSt log 2026-12-05): the shared
     *  budget is what killed three proven tunnels. The first
     *  probe consumed the remaining verify budget, the
     *  re-probe gate (this constant) never opened, and a
     *  failed first probe (-1 → -1024 KB/s) rotated on its
     *  own. The judge now owns its own reserved budget
     *  ([JUDGE_TOTAL_BUDGET_MS]): the first probe is capped
     *  at [JUDGE_TIMEOUT_MS] and the re-probe ALWAYS runs
     *  when the first is below the floor — no gate. Kept
     *  only so old callers still compile; nothing reads it
     *  any more. */
    const val JUDGE_MIN_BUDGET_MS = 3_000L
    /** The judge probe's own timeout cap, even when the
     *  verify budget has more left (FreeSpeedPure's 8 s). */
    const val JUDGE_TIMEOUT_MS = 8_000L
    /** The judge's OWN reserved budget (v1.9 fix): first
     *  probe (<= [JUDGE_TIMEOUT_MS]) + re-probe (<=
     *  [JUDGE_TIMEOUT_MS]). The judge no longer draws on
     *  the verify budget, so a slow verify can never starve
     *  the re-probe again. Worst case 16 s, only on the slow
     *  path (a fast first probe ends the judge in ~1 s).
     *
     *  v1.20: nothing reads this any more — the judge runs
     *  detached after the handover and caps EACH probe at
     *  [JUDGE_TIMEOUT_MS] (one cold probe + one warm probe
     *  30 s later). Kept so old callers still compile. */
    const val JUDGE_TOTAL_BUDGET_MS = 16_000L

    /** The judge's verdict on one measured speed (KB/s, -1 =
     *  unmeasured / probe failed).
     *
     *  v1.9 fix (SBSt): a FAILED probe counts as NOTHING,
     *  never as below the floor — the gateway proved nothing,
     *  and a failed measurement must never rotate a tunnel
     *  the engine already validated (three proven tunnels
     *  died on -1024 KB/s).
     *
     *  v1.20 (4t4i log): MEASUREMENT-ONLY. The judge ACCEPTs
     *  every speed — the ROTATE verdict is deleted. A real
     *  measurement below the floor used to rotate; on the
     *  user's network EVERY working tunnel measured below
     *  the floor (46–76 KB/s cold, 100–168 KB/s re-probe,
     *  steady state 66–90 KB/s), so the judge killed every
     *  tunnel it measured and the rotation that followed
     *  almost always failed, leaving him with nothing. A
     *  slow working tunnel beats no tunnel: the judge
     *  records the speed for gateway ranking and the caller
     *  keeps the tunnel. See [WarpJudgePure]. */
    enum class JudgeVerdict { ACCEPT }
    fun judge(speedKbps: Double): JudgeVerdict = JudgeVerdict.ACCEPT
    fun isBelowFloor(speedKbps: Double): Boolean = speedKbps < JUDGE_FLOOR_KBPS
    /** True when the value is a real measurement at all
     *  (a failed probe is < 0 and proves nothing). */
    fun isMeasured(speedKbps: Double): Boolean = speedKbps >= 0

    /** v1.9 — CONFIRM-BEFORE-KILL (SBSt log, 2026-12-05). A first
     *  below-floor probe on a fresh H2 tunnel is dominated by
     *  slow-start: the same gateway measured 229 / 96 / 172 KB/s
     *  cold, and the v1.8 judge killed five proven tunnels on that
     *  one probe. The caller re-probed once on the warmed tunnel;
     *  ROTATE only when BOTH probes are REAL measurements below
     *  the floor.
     *
     *  v1.9 fix (SBSt, second half): a failed probe NEVER
     *  rotates — with or without a second probe. A null second
     *  probe no longer "keeps the old behaviour" (rotate on
     *  the single probe): the re-probe is mandatory in the
     *  caller now, and a missing re-probe means "unconfirmed",
     *  not "slow". ROTATE iff first >= 0 AND first < floor AND
     *  second != null AND second >= 0 AND second < floor.
     *
     *  v1.20 (4t4i log): MEASUREMENT-ONLY — the whole
     *  confirm-before-kill ladder is deleted. The re-probe
     *  "confirmation" still killed every working tunnel on
     *  the user's network (both probes below the floor is the
     *  NORMAL case there: 46–76 / 100–168 KB/s), and the
     *  rotation it triggered almost always failed. This
     *  function now ALWAYS returns ACCEPT: whatever the
     *  probes measured, the proven tunnel stays. The
     *  parameters are kept so the callers and the pins keep
     *  compiling — the values still feed the log line
     *  ([ConnectTracePure.judgeLine]) and the ranking record.
     *  See [WarpJudgePure]. */
    fun confirmJudge(firstKbps: Double, secondKbps: Double?): JudgeVerdict =
        JudgeVerdict.ACCEPT

    /** v1.9 fix (SBSt, 13:37:20.87) — the app-level verify
     *  probe's verdict. The aether engine validates end-to-end
     *  data before it exposes SOCKS, and the session start only
     *  returns after a real SOCKS CONNECT through it — so for
     *  a session rung the tunnel is ALREADY proven by the
     *  engine. The app-level generate_204 is a second, weaker
     *  check (it also needs the Xray core's SOCKS hop, and its
     *  first request through a cold tunnel can exceed its
     *  timeout). Its failure modes must not be conflated:
     *  - 200/204: PROVEN (real traffic, as before).
     *  - any OTHER HTTP answer: DEAD (the server answered —
     *    real evidence the tunnel does not carry traffic).
     *  - NO answer at all (-1, never an HTTP code) while the
     *    engine validated: INCONCLUSIVE — the probe measured
     *    nothing, so it must never mean "no real traffic
     *    passes". The caller keeps the tunnel (and still
     *    requires the probed port to be listening, so a never
     *    started Xray hop is still DEAD).
     *  - NO answer and no engine proof: DEAD (nothing proved
     *    anything). */
    enum class VerifyVerdict { PROVEN, DEAD, INCONCLUSIVE }
    fun verifyVerdict(lastCode: Int, sawHttpAnswer: Boolean, engineValidated: Boolean): VerifyVerdict {
        if (lastCode == 200 || lastCode == 204) return VerifyVerdict.PROVEN
        if (sawHttpAnswer) return VerifyVerdict.DEAD
        if (engineValidated) return VerifyVerdict.INCONCLUSIVE
        return VerifyVerdict.DEAD
    }

    // ---------- item 1: gateway rotation + speed memory ----------
    // v1.20 (4t4i log): the JUDGE-gated rotation is deleted —
    // a proven tunnel is never rotated for being slow. What
    // remains of "rotation" is the session-start replacement
    // loop (a session that never came up hunts to the next
    // gateway while nothing is live) and the settle helper
    // below, kept as a pure utility. The speed memory still
    // ranks gateways for the next connect.
    /** One measured gateway speed, per network. */
    data class SpeedSample(val kbps: Double, val atMs: Long)
    /** Per-network cap for the speed memory (same cap as the
     *  clean list — one entry per gateway, no unbounded growth). */
    const val SPEED_MEMORY_MAX_PER_NETWORK = 16
    /** A measured speed older than this is forgotten (Freeport's
     *  Tuner TTL is 7 days; a gateway's speed a week ago is not
     *  evidence about today). */
    const val SPEED_MEMORY_TTL_MS = 7L * 24 * 60 * 60 * 1000

    /** Record one measured speed: per-network map, most-recent
     *  wins per IP, expired entries pruned, capped at
     *  [SPEED_MEMORY_MAX_PER_NETWORK] (oldest dropped first).
     *  Pure — the Android wrapper (WarpSpeedMemory) only
     *  serialises the map. */
    fun recordSpeed(
        store: Map<String, Map<String, SpeedSample>>,
        networkKey: String,
        ip: String,
        kbps: Double,
        nowMs: Long
    ): Map<String, Map<String, SpeedSample>> {
        val key = networkKey.trim()
        val cleanIp = ip.trim()
        if (key.isEmpty() || cleanIp.isEmpty() || kbps < 0) return store
        val out = store.toMutableMap()
        val net = (out[key] ?: emptyMap()).toMutableMap()
        net[cleanIp] = SpeedSample(kbps, nowMs)
        val pruned = net.entries
            .filter { nowMs - it.value.atMs <= SPEED_MEMORY_TTL_MS }
            .sortedByDescending { it.value.atMs }
            .take(SPEED_MEMORY_MAX_PER_NETWORK)
            .associate { it.key to it.value }
        out[key] = pruned
        return out
    }

    /** Rotation order for the next candidate: previously-FAST
     *  gateways first (measured speed, fastest first), then
     *  clean-list gateways with no measurement yet (in clean
     *  order — most-recent first), never a tried IP, never a
     *  duplicate. A gateway measured SLOW is not excluded — it
     *  simply sorts after every faster one and after the
     *  unmeasured ones, so a network with only slow gateways
     *  still rotates through them instead of failing.
     *
     *  v1.9 fix (SBSt): [refused400] — gateways that answered
     *  MASQUE connect-ip 400 in THIS connect — are excluded
     *  outright, like tried IPs. A 400 is a refusal, not a
     *  measurement: the gateway will refuse again immediately,
     *  and the log proved rotations landing on 188.114.97.1 /
     *  162.159.192.1 right after they refused. The set is
     *  per-connect (the caller clears it on a new connect), so
     *  a gateway is only skipped until the next connect. */
    fun rankedGateways(
        store: Map<String, Map<String, SpeedSample>>,
        networkKey: String,
        cleanList: List<String>,
        tried: Set<String>,
        nowMs: Long,
        refused400: Set<String> = emptySet()
    ): List<String> {
        val net = (store[networkKey.trim()] ?: emptyMap())
            .filter { nowMs - it.value.atMs <= SPEED_MEMORY_TTL_MS }
        val measured = net.entries
            .filter { it.key !in tried && it.key !in refused400 }
            .sortedByDescending { it.value.kbps }
            .map { it.key }
        val out = mutableListOf<String>()
        for (ip in measured) {
            val t = ip.trim()
            if (t.isNotEmpty() && t !in out) out += t
        }
        for (ip in cleanList) {
            val t = ip.trim()
            if (t.isNotEmpty() && t !in tried && t !in refused400 && t !in out) out += t
        }
        return out
    }

    /** Settle-for-slow (Freeport's settleForSlow — a slow
     *  connection beats none): of the gateways the judge
     *  measured below the floor, the fastest one, or null
     *  when nothing was measured at all.
     *
     *  v1.20 (4t4i log): the settle-for-slow RECONNECT is
     *  deleted — with no judge kill there is no slow tunnel
     *  to settle for; the proven tunnel simply stays. This
     *  pure helper stays (and stays pinned) as the ranking
     *  pick for "fastest measured slow gateway", used by the
     *  log line's wording only. */
    fun bestSlow(measuredKbps: Map<String, Double>): String? =
        measuredKbps.entries
            .filter { it.value >= 0 }
            .maxByOrNull { it.value }
            ?.key

    /** The shared rotation budget (item 1): the session-start
     *  replacement loop draws from [WarpFree.MAX_WARP_REPLACEMENTS]
     *  (3) — a connect can never burn more than 3 extra
     *  gateways in total, whatever fails. A fresh budget is
     *  full; each replacement consumes one; when it is empty
     *  the connect fails instead of hunting further.
     *
     *  v1.20: the judge rotation used to draw from this same
     *  budget — it is deleted, so the budget now bounds the
     *  session-start hunt only. */
    class RotationBudget(val max: Int) {
        var used: Int = 0
            private set
        val remaining: Int get() = (max - used).coerceAtLeast(0)
        /** Consume one rotation; false when the budget is empty. */
        fun tryConsume(): Boolean {
            if (used >= max) return false
            used++
            return true
        }
    }

    // ---------- item 3: live SpeedGuard + seamless refresh ----------
    /** Freeport's guard floor: 35% of the baseline speed the
     *  WARMED post-connect probe measured (see
     *  [WarpJudgePure] — a cold connect-time number is never
     *  a baseline any more).
     *
     *  v1.20 (4t4i log): RELATIVE-ONLY. The old floor was
     *  max(250 KB/s, 35% of baseline) — the absolute 250 is
     *  the same broken assumption as the judge's 300 floor:
     *  on the user's network a working tunnel runs 66–90
     *  KB/s steady, so with a 46 KB/s baseline the guard
     *  would suspect every live session after its 60 s grace
     *  (best burst < 250 while the tunnel is being used) and
     *  refresh it away — the same kill, one minute later.
     *  A floor must be relative to what THIS network can do:
     *  35% of the session's own warmed baseline. On a fast
     *  network nothing changes (5000 KB/s baseline -> 1750
     *  floor, as before); on a slow network the guard can
     *  only fire on a genuine degradation below a third of
     *  the session's own speed, never on "slow" being the
     *  ceiling. The absolute floor constant is deleted. */
    const val SPEEDGUARD_FRACTION = 0.35
    /** The guard's window: 45 s of samples. */
    const val SPEEDGUARD_WINDOW_MS = 45_000L
    /** Grace after (re)connect before the guard may suspect
     *  anything (Freeport: 60 s, 180 s for WG — our guard is
     *  TUN-only, so one 60 s grace). */
    const val SPEEDGUARD_GRACE_MS = 60_000L
    /** Freeport's "still alive" bar: a window average at or
     *  below this is idle, not slow — the guard must not fire
     *  on a quiet tunnel (that is the scout's territory). */
    const val SPEEDGUARD_ALIVE_AVG_KBPS = 25.0
    /** The confirm probe is Freeport's 1 MB / 2 s probe. */
    const val SPEEDGUARD_CONFIRM_BYTES = 1024L * 1024L
    /** At most this many seamless refreshes per rolling hour
     *  (Freeport's cap — a flapping tunnel must not refresh
     *  forever). */
    const val SPEEDGUARD_MAX_REFRESHES_PER_HOUR = 4
    const val SPEEDGUARD_REFRESH_WINDOW_MS = 60L * 60 * 1000

    fun speedGuardFloorKbps(baselineKbps: Double): Double =
        SPEEDGUARD_FRACTION * baselineKbps

    /** Freeport's suspect rule, on one 45 s window: the best
     *  burst in the window is below the floor AND the window
     *  average is above the alive bar (the tunnel is being
     *  USED and is slow — not idle) AND the grace has passed.
     *  [maxSampleKbps] is the fastest single sample in the
     *  window (the best 2 s burst, approximated by our 5 s
     *  samples); [avgKbps] the window average. A suspect still
     *  needs the 1 MB confirm probe — this function only says
     *  "look closer". */
    fun speedGuardSuspect(
        maxSampleKbps: Double,
        avgKbps: Double,
        floorKbps: Double,
        gracePassed: Boolean
    ): Boolean {
        if (!gracePassed) return false
        if (avgKbps <= SPEEDGUARD_ALIVE_AVG_KBPS) return false
        if (maxSampleKbps >= floorKbps) return false
        return true
    }

    /** The confirm probe's verdict: confirmed slow only when
     *  the 1 MB probe also measures below the floor. A probe
     *  failure (-1) does NOT confirm — a failed probe proves
     *  nothing about the tunnel, and refreshing on it would
     *  kill a live session for a measurement error. */
    fun speedGuardConfirmed(confirmKbps: Double, floorKbps: Double): Boolean =
        confirmKbps >= 0 && confirmKbps < floorKbps

    /** Refresh cap: fewer than 4 refresh attempts in the last
     *  rolling hour. [attemptsMs] are the attempt timestamps
     *  (oldest-first or not — only the last hour matters). */
    fun refreshAllowed(attemptsMs: List<Long>, nowMs: Long): Boolean {
        val recent = attemptsMs.count { nowMs - it < SPEEDGUARD_REFRESH_WINDOW_MS }
        return recent < SPEEDGUARD_MAX_REFRESHES_PER_HOUR
    }
    fun pruneRefreshAttempts(attemptsMs: List<Long>, nowMs: Long): List<Long> =
        attemptsMs.filter { nowMs - it < SPEEDGUARD_REFRESH_WINDOW_MS }

    // ---------- item 4: background scout ----------
    /** Freeport's quiet bar: the scout probes only while the
     *  user's own traffic stays below this for the whole quiet
     *  window — a probe must never compete with real use. */
    const val SCOUT_QUIET_KBPS = 15L
    const val SCOUT_QUIET_MS = 45_000L
    /** One round every 6 minutes, at most 8 rounds per session
     *  (Freeport's numbers). */
    const val SCOUT_INTERVAL_MS = 6L * 60 * 1000
    const val SCOUT_MAX_ROUNDS = 8
    /** The swap margin: the candidate must beat the live
     *  session by this factor, not just by a hair — a swap
     *  costs a CLI restart, so a 5% win is not worth it. */
    const val SCOUT_SWAP_MARGIN = 1.5

    /** Is the quiet window satisfied (continuous quiet for the
     *  whole [SCOUT_QUIET_MS])? */
    fun scoutQuietSatisfied(continuousQuietMs: Long): Boolean =
        continuousQuietMs >= SCOUT_QUIET_MS

    /** Is another scout round due? Bounded rounds, spaced by
     *  the interval, only while the session is still the one
     *  the scout started on (the caller checks the session). */
    fun scoutRoundDue(roundsDone: Int, lastRoundMs: Long, nowMs: Long): Boolean {
        if (roundsDone >= SCOUT_MAX_ROUNDS) return false
        if (roundsDone > 0 && nowMs - lastRoundMs < SCOUT_INTERVAL_MS) return false
        return true
    }

    /** The scout's swap verdict, as a reason string — null
     *  means SWAP. A candidate must clear three bars: it
     *  measured at all, it is above the judge floor, and it
     *  beats the live baseline by the margin. Anything else
     *  is logged with the reason and the live session stays. */
    fun scoutSwapReason(candidateMbps: Double, liveMbps: Double): String? {
        if (candidateMbps < 0) return "candidate probe failed"
        if (liveMbps < 0) return "live speed unknown"
        if (candidateMbps * 1024.0 < JUDGE_FLOOR_KBPS) return "candidate below floor"
        if (candidateMbps < liveMbps * SCOUT_SWAP_MARGIN) return "margin too small"
        return null
    }
    fun scoutShouldSwap(candidateMbps: Double, liveMbps: Double): Boolean =
        scoutSwapReason(candidateMbps, liveMbps) == null

    // ---------- item 5: parallel multi-protocol scan ----------
    /** Stage B lanes. The AETHER lane owns the single aether
     *  CLI process; the two Xray lanes are independent
     *  headless-Xray processes; GOOL shares the CLI, so it
     *  stays SEQUENTIAL after the AETHER lane (never parallel
     *  with it). The auto race in connectAuto stays
     *  SEQUENTIAL too (one TUN/service — two sessions cannot
     *  coexist); only the fetch's rungs go parallel. */
    enum class FetchLane { AETHER, XRAY_H3, XRAY_H2, GOOL_AFTER_AETHER }

    /** Rung names are string literals here (not WarpFree's
     *  constants): this file must stay free of Android-bound
     *  types so the JVM suite can compile it alone. The
     *  values are WarpFree.RUNG_AETHER / RUNG_H3 / RUNG_H2 /
     *  RUNG_GOOL, and the JVM pins assert the mapping
     *  against those same strings. */
    fun fetchLaneFor(rung: String): FetchLane? = when (rung) {
        "aether-masque" -> FetchLane.AETHER
        "masque-h3" -> FetchLane.XRAY_H3
        "masque-h2" -> FetchLane.XRAY_H2
        "gool" -> FetchLane.GOOL_AFTER_AETHER
        else -> null
    }

    /** The lanes that run in PARALLEL for one fetch, in rung
     *  order. GOOL is never in this list — it runs after. */
    fun parallelLanes(rungs: List<String>): List<FetchLane> =
        rungs.mapNotNull { fetchLaneFor(it) }
            .filter { it != FetchLane.GOOL_AFTER_AETHER }
            .distinct()

    /** First-win: of the lanes that finished with a win, the
     *  one that finished FIRST (smallest completion time) is
     *  the fetch winner; the others' wins are discarded (one
     *  config per fetch). Ties break to the earlier rung in
     *  the fetch order. */
    fun firstWin(
        wins: List<Triple<String, Long, Int>> // (rung, finishedAtMs, orderIndex)
    ): String? =
        wins.sortedWith(compareBy({ it.second }, { it.third }))
            .firstOrNull()?.first

    // ---------- item 7: WG stale timeout (stock env var) ----------
    /** Stock aether 2.4.0 reads AETHER_WG_STALE_SECS (default
     *  10); Freeport's patch raised the default to 30. We set
     *  the stock variable — no core patch, same effect. */
    const val AETHER_WG_STALE_SECS = "30"

    // ---------- items left out (recorded here so the record
    //  and the tests agree on WHY — see v1.8 build record) ----
    /** WARP_BLOCK_QUIC, TCP congestion control, WG packet
     *  mode, Swift/Smart scan modes, WG port roaming: all
     *  PATCH-ONLY in stock aether 2.4.0 (zero hits in the
     *  stock binary/source). The ranked pool's core also[9]
     *  is patch-only too; the log-harvest workaround was
     *  left out because our fetch never runs a scan-mode CLI
     *  (forced-peer probes only), so the "[+] candidate ok"
     *  lines it would harvest never appear — scraping a log
     *  that is not produced is not an implementation. */
    const val LEFT_OUT_PATCH_ONLY =
        "block-quic/tcp-cc/packet-mode/swift/smart/port-roaming/ranked-pool-core"
}
