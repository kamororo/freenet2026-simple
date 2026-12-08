package com.renamer

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * فری‌نت ساده — the whole connect brain (v1.0).
 *
 * Two engines: free WARP, Psiphon (v1.9 — copied from MLM
 * v1.2.45 + Asha v0.8.9; the Psiphon library itself lands separately,
 * see PsiphonLibrary). No Smart, no reviver, no OpenVPN/Firefox. Every
 * blocking call here runs on a WORKER thread — never call these from
 * the UI thread (a WARP fetch can take minutes; a connect up to ~40 s).
 *
 * v1.9 LOGS: every connect logs its mode (auto / warp /
 * psiphon) and its chain composition at the start (ConnectTracePure),
 * and every Psiphon connect logs the one line that proves whether it
 * ran standalone or via the chain (WARP leg 1 + Psiphon leg 2).
 *
 * The WARP headless connect below is WireGuardActivity's
 * connectWarpHeadless (FreeNet 2.27/2.28), moved verbatim except the
 * reviver block at its top (no reviver exists in this app) — the
 * page-tap path and this path must never drift apart.
 *
 * Auto-best race (connectAuto): probe each engine in stored-ping
 * order (best-known first, unknowns last with WARP first). Every
 * engine is measured on ONE common metric — SPEED: best of 3
 * timed generate_204 probes through the session SOCKS (empty
 * body, far under the 65,536-byte cap) for the ping, then a
 * 256 KiB download through the same live session for the speed
 * (RACE_SPEED_PROBE_BYTES — the top-2 ranking probe; with two
 * engines, top-2 is both). The winner is the FASTEST
 * speed, not the lowest ping: every engine is ranked on the
 * same probe, so the comparison is apples-to-apples.
 * Shared 150 s budget. Early exit: a verified speed >= 2 MB/s
 * wins at once. The winner is ADOPTED live after the race
 * (each probe keeps its session; the previous probe's session
 * is stopped before the next probe starts, so the winner's
 * proven session is never killed and re-paid — v1.5); only
 * when the live session is gone or fails one last
 * generate_204 is the winner reconnected from scratch.
 */
object SimpleConnect {

    enum class Engine(val key: String) {
        WARP("warp"),
        /** v1.9 — Psiphon (copied from MLM v1.2.45 + Asha v0.8.9). */
        PSIPHON("psiphon");

        fun faLabel(): String = when (this) {
            WARP -> "وارپ"
            PSIPHON -> "سایفون"
        }

        /** v1.47 (item 3, English audit): the English twin of
         *  [faLabel] — the home info box (refreshBox) used to
         *  show «وارپ» / «سایفون» even in English mode. */
        fun enLabel(): String = when (this) {
            WARP -> "WARP"
            PSIPHON -> "Psiphon"
        }
    }

    /** One probe's verdict: ping (best of 3 generate_204) + speed
     *  (256 KiB download through the live session). -1 = never
     *  passed real traffic / no speed measured. */
    data class ProbeResult(val pingMs: Long, val speedMbps: Double)

    sealed class AutoResult {
        data class Connected(val engine: Engine, val pingMs: Long) : AutoResult()
        object AlreadyConnected : AutoResult()
        object Failed : AutoResult()
    }

    private const val PREFS = "renamer_simple"
    const val METHOD_AUTO = "auto"
    const val METHOD_WARP = "warp"
    /** v1.9 — Psiphon method. */
    const val METHOD_PSIPHON = "psiphon"

    /** Shared race budget + early-exit bar (see the header).
     *  The race compares SPEED; the early-exit bar (2.0 MB/s)
     *  lived in V2rayPure until v1.3 removed that file — the
     *  bar stays, it just lives here now. EARLY_EXIT_MS stays
     *  as the ping the box shows for a probe that never got a
     *  speed number. */
    const val RACE_BUDGET_MS = 150_000L
    const val RACE_EARLY_EXIT_SPEED_MBPS = 2.0
    const val EARLY_EXIT_MS = 150L
    /** Race speed-probe size: 256 KiB. With two engines the
     *  top-2 ranking is both engines, so the race speed leg
     *  itself is the 256 KiB probe. The 64 KiB cap
     *  (FreeSpeedPure.SPEED_PROBE_BYTES) stays for every
     *  other use. */
    const val RACE_SPEED_PROBE_BYTES = 256 * 1024L
    private const val WARP_SLICE_MS = 20_000L
    /** v1.9 — Psiphon's race slice: 60 s, coerced by the remaining
     *  150 s race budget (WARP 20 + Psiphon 60 = 80 nominal, so the
     *  last probe in the order always gets what is left).
     *  Psiphon's own establish timeout is 120 s (MLM); the
     *  race never waits that long for one candidate. */
    private const val PSIPHON_SLICE_MS = 60_000L
    private const val WG_TUNNEL_NAME = "WARP (WireGuard)"

    /** v1.19 — the GLOBAL connect claim (slice 3 Q1 / audit
     *  BUG-31): the old per-engine launchClaim only guarded
     *  connectSingle/probeEngine — connectAutoMethod called
     *  connectOneMethod DIRECTLY, so two concurrent
     *  connectOneMethod invocations could both dial (the cNBB
     *  log's second DK start, invisible in the log). ONE claim
     *  now covers every connect entry. The owner is the worker
     *  THREAD (nested calls on the same thread re-enter via a
     *  depth counter — connectHome → connectSingle → connectPsiphon
     *  is one claim), with a stale-claim force-release (150 s =
     *  the race budget) so a dead worker can never wedge the app
     *  for another 60 s (the cNBB wedge: eight refused taps).
     *  [connectGen] is the connect generation: it bumps on every
     *  NEW top-level connect and stamps every Psiphon start/stop,
     *  so a late re-stop can never kill a fresh connect (BUG-09).
     *  [switchingExit] is the live-exit-switch flag (user item 6):
     *  while a switch runs, the button stays green and the
     *  reconcile/tick never repaints "disconnected". */
    private val connectLock = Any()
    private var connectClaimOwner: Thread? = null
    private var connectClaimDepth = 0
    private var connectClaimSinceMs = 0L
    @Volatile var connectGen = 0
    @Volatile var switchingExit = false
    // v1.43: 200 s — the global «خودکار» cap is 170 s (WARP 20 s +
    // ladder 150 s); a live ladder must never look like a stale claim.
    const val CONNECT_CLAIM_STALE_MS = 200_000L

    fun tryClaimConnect(): Boolean = synchronized(connectLock) {
        val now = System.currentTimeMillis()
        val owner = connectClaimOwner
        if (owner == Thread.currentThread()) {
            connectClaimDepth++
            return true
        }
        if (owner == null || !owner.isAlive || now - connectClaimSinceMs > CONNECT_CLAIM_STALE_MS) {
            // Stale claim (dead worker or past the 150 s race
            // budget) — force-released; the next tap works.
            connectClaimOwner = Thread.currentThread()
            connectClaimDepth = 1
            connectClaimSinceMs = now
            connectGen++
            return true
        }
        false
    }

    fun releaseConnect() {
        synchronized(connectLock) {
            if (connectClaimOwner == Thread.currentThread()) {
                connectClaimDepth--
                if (connectClaimDepth <= 0) {
                    connectClaimOwner = null
                    connectClaimDepth = 0
                }
            }
        }
    }

    /** True while any connect worker holds the claim (a tap
     *  during a stuck start takes the CANCEL branch for real). */
    fun isConnectStarting(): Boolean = synchronized(connectLock) { connectClaimOwner != null }

    /** Tap-to-cancel (v1.3 — INSTANT cancel): set by the Home
     *  activity when the user taps the button mid-connect.
     *  Checked INSIDE every blocking loop (the WG up-wait and
     *  traffic poll, the TUN session loop and verify poll,
     *  waitForTraffic, every ping/speed probe), so a connect
     *  aborts within ~1 s of the tap instead of waiting out
     *  its phase; the tap also kills the live session at once
     *  via [disconnectNow]. A connect that finishes after the
     *  tap is disconnected at once, never left running.
     *  Cleared ONLY by the starter, synchronously on its own
     *  thread, right before it spawns the connect worker
     *  (Home startConnect, the notification CONNECT action) —
     *  never inside a worker, so a clear can never eat a
     *  cancel that arrived after the tap. */
    @Volatile var cancelled: Boolean = false

    fun requestCancel() { synchronized(cancelLock) { cancelled = true; cancelSeq++ } }
    fun clearCancel() { cancelled = false }

    /** v1.32 (log TJsa L287–L328) — the cancel sequence: bumped by every
     *  cancel. A tap that finds a cancelled worker still holding the
     *  connect claim must NOT clear the flag (the v1.31 bug: a connect tap
     *  0.42 s after a cancel tap cleared it, the old worker never saw its
     *  cancel, kept the claim through a 12 s verify + a GOOL fallback, and
     *  every tap was refused "another connect is already starting" until
     *  the app restarted). The new worker waits for the old one to unwind
     *  ([awaitPreviousConnectGone]) and clears the flag only if no newer
     *  cancel landed meanwhile ([clearCancelIfStill]). */
    private val cancelLock = Any()
    @Volatile var cancelSeq: Long = 0L

    fun clearCancelIfStill(seqAtTap: Long): Boolean = synchronized(cancelLock) {
        if (ConnectCancelPure.mayClearCancel(seqAtTap, cancelSeq, isConnectStarting())) {
            cancelled = false
            true
        } else false
    }

    /** Wait (worker thread) until no connect worker holds the claim. The
     *  old worker sees the cancel flag (still set) and unwinds; its live
     *  attempt is stopped so a blocking probe returns at once. */
    fun awaitPreviousConnectGone(ctx: Context, maxMs: Long = ConnectCancelPure.PREV_WORKER_WAIT_MS): Boolean {
        if (!isConnectStarting()) return true
        try {
            AppLog.append(ctx, "simple",
                "اتصال قبلی هنوز در حال توقف است؛ منتظر می‌مانیم (حداکثر ${maxMs / 1000} ثانیه).",
                "A cancelled connect is still unwinding; waiting for it (max ${maxMs / 1000}s) instead of refusing the tap.")
        } catch (_: Exception) {}
        // v1.43 (B8, log SEQb 17:10:15): the previous worker's WARP
        // session is killed ONLY when that worker was really cancelled
        // (the location-switch worker was not, and its WARP died here).
        if (PowerTapPure.mayKillPreviousSession(cancelled)) {
            try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
        }
        val deadline = System.currentTimeMillis() + maxMs
        while (isConnectStarting() && System.currentTimeMillis() < deadline) {
            try { Thread.sleep(150) } catch (_: Exception) { break }
        }
        return !isConnectStarting()
    }

    // ---------- prefs: method + stored pings ----------

    fun method(ctx: Context): String = try {
        // v1.14: the home method key is the source of truth;
        // the old "method" pref is read only as a migration
        // fallback (a v1.13 install that already picked a
        // method keeps it on first launch after the update).
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(PREF_HOME_METHOD, null)
            ?: prefs.getString("method", METHOD_AUTO) ?: METHOD_AUTO
    } catch (_: Exception) { METHOD_AUTO }

    fun setMethod(ctx: Context, method: String) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .putString("method", method)
                .putString(PREF_HOME_METHOD, method)
                .apply()
        } catch (_: Exception) {}
    }

    // ---------- v1.14: home method + exit (the home boxes) ----------

    /** Home method pref: "auto" (default) / "warp" / "psiphon". */
    const val PREF_HOME_METHOD = "home_method"
    /** Home exit pref: "auto" / "normal" / ISO country code. */
    const val PREF_HOME_EXIT = "home_exit"
    /** Home exit "auto" — the app picks the exit itself. */
    const val HOME_EXIT_AUTO = "auto"
    /** Home exit "normal" — plain WARP (the Iran IP), no chain. */
    const val HOME_EXIT_NORMAL = "normal"
    /** First-run setup done pref (see [runFirstRunConnect]). */
    const val PREF_FIRST_RUN_SETUP_DONE = "first_run_setup_done"

    /** The home method the user picked (default auto). */
    fun homeMethod(ctx: Context): String = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PREF_HOME_METHOD, METHOD_AUTO) ?: METHOD_AUTO
    } catch (_: Exception) { METHOD_AUTO }

    fun setHomeMethod(ctx: Context, method: String) {
        val m = when (method) {
            METHOD_WARP, METHOD_PSIPHON -> method
            else -> METHOD_AUTO
        }
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(PREF_HOME_METHOD, m).apply()
        } catch (_: Exception) {}
    }

    /** The home exit the user picked ("auto" / "normal" / ISO code). */
    fun homeExit(ctx: Context): String = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(PREF_HOME_EXIT, HOME_EXIT_AUTO) ?: HOME_EXIT_AUTO
    } catch (_: Exception) { HOME_EXIT_AUTO }

    fun setHomeExit(ctx: Context, exit: String) {
        val e = exit.trim().ifBlank { HOME_EXIT_AUTO }
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(PREF_HOME_EXIT, e).apply()
        } catch (_: Exception) {}
    }

    /** The exit box's default for a method: plain WARP shows
     *  "normal" (the Iran IP); Psiphon and auto show "auto". */
    fun defaultExitForMethod(method: String): String =
        if (method == METHOD_WARP) HOME_EXIT_NORMAL else HOME_EXIT_AUTO

    /** The first-run setup state (see [runFirstRunConnect]),
     *  polled by the home UI: "" (idle) / "warp" (building the
     *  WARP identity) / "scan" (scanning Psiphon) / "pick"
     *  (auto-picking + connecting) / "done" (setup finished). */
    @Volatile var firstRunState: String = ""

    fun isFirstRunSetupDone(ctx: Context): Boolean = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(PREF_FIRST_RUN_SETUP_DONE, false)
    } catch (_: Exception) { false }

    fun setFirstRunSetupDone(ctx: Context, done: Boolean) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putBoolean(PREF_FIRST_RUN_SETUP_DONE, done).apply()
        } catch (_: Exception) {}
    }

    /** What a home connect does, resolved from the method + exit
     *  boxes (pure — see [resolveHomePlan]): PLAIN_WARP is plain
     *  WARP alone; CHAIN is WARP hop 1 + Psiphon hop 2 (the exit
     *  is the ISO code, or "" for auto); AUTO is the app's own
     *  pick (the race — WARP probed first since v1.15). */
    enum class HomePlanKind { PLAIN_WARP, CHAIN, AUTO }
    data class HomePlan(val kind: HomePlanKind, val exit: String)

    fun resolveHomePlan(method: String, exit: String): HomePlan {
        val e = exit.trim()
        return when (method) {
            METHOD_WARP -> when (e) {
                HOME_EXIT_NORMAL, HOME_EXIT_AUTO, "" -> HomePlan(HomePlanKind.PLAIN_WARP, "")
                else -> HomePlan(HomePlanKind.CHAIN, e)
            }
            METHOD_PSIPHON -> HomePlan(HomePlanKind.CHAIN, if (e == HOME_EXIT_AUTO || e == HOME_EXIT_NORMAL) "" else e)
            else -> HomePlan(HomePlanKind.AUTO, if (e == HOME_EXIT_AUTO || e == HOME_EXIT_NORMAL) "" else e)
        }
    }

    /**
     * THE home connect entry point (v1.14 — the home button calls
     * this, never connectSingle/connectAuto directly).
     *
     * v1.15 — THE EXPLICIT PICK OVERRIDES EVERYTHING (user order
     * 2026-12-05 ~20:03 Tehran; the nSzd log): the v1.14 first-run
     * flow (WARP identity → Psiphon scan → auto-pick race) ran on
     * EVERY first tap after a fresh install, so a WARP pick was
     * scanned, raced and chained instead of connecting plain
     * WARP fast — and the chain won with a Netherlands exit. Now
     * the first-run flow runs ONLY when the picked method is
     * خودکار (the fresh-install default). An explicit وارپ or
     * سایفون pick on a fresh install ensures ONLY the WARP
     * identity (the chain's hop 1, or plain WARP itself) and
     * then connects by the plan — NO Psiphon scan, NO race.
     * The first-run flag is set only on a successful connect,
     * so a failure retries the same direct path on the next
     * tap. Returns true only when a session is up and verified.
     * Worker thread only.
     */
    fun connectHome(ctx: Context, onStatus: (String) -> Unit = {}): Boolean {
        if (cancelled) return false
        // v1.30: a new tap may build WARP again (one bounded try per
        // tap), and a stale failure reason from an earlier tap must
        // never show under this one.
        warpBuildFailedThisTap = false
        try { PsiphonConnect.setFailureUserText("") } catch (_: Exception) {}
        // v1.31 (XMBh): THE gate for every WARP build (registration,
        // WARP scan, fetch) — set once per tap from the pick, read by
        // ensureWarpExists. Only وارپ (plain / + exit), سایفون "direct"
        // (= the WARP chain) and خودکار (its race probes WARP) may build;
        // cdn (Akamai/Fastly/Bunny/edge/CDN-auto), conduit and
        // Psiphon-auto never do. The tap is logged with its pick — the
        // XMBh log could not tell which method the 12:10:31 tap used.
        run {
            val hm = try { homeMethod(ctx) } catch (_: Exception) { METHOD_AUTO }
            val pm = try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { "" }
            val ex = try { homeExit(ctx) } catch (_: Exception) { "" }
            warpAllowedThisTap = WarpTriggerGatePure.tapMayBuildWarp(hm, pm)
            try {
                val line = WarpTriggerGatePure.tapLine(hm, pm, ex, warpAllowedThisTap)
                AppLog.append(ctx, "simple", line, line)
            } catch (_: Exception) {}
        }
        if (isFirstRunSetupDone(ctx)) return connectByHomePlan(ctx, onStatus)
        // First tap after a fresh install: the plan decides.
        val plan = resolveHomePlan(homeMethod(ctx), homeExit(ctx))
        if (plan.kind == HomePlanKind.AUTO) return runFirstRunConnect(ctx, onStatus)
        // Explicit pick (وارپ or سایفون). v1.15 built the WARP
        // identity+record here for EVERY explicit pick — a سایفون
        // CDN pick (Akamai/Fastly/Bunny/edge) then sat behind a
        // ~5 min WARP fetch and never dialled when WARP could not be
        // built (xbWd). v1.30: only a pick that really needs WARP
        // (وارپ, وارپ + exit, or Psiphon "direct" = the WARP chain)
        // builds it, bounded by WarpBuildBudgetPure. firstRunState
        // "connect" shows the «در حال اتصال…» label on the first-run
        // card while the connect runs (firstRunLabelFor's else branch).
        val needWarp = try {
            PsiphonWarpGatePure.homePickNeedsWarpUpFront(homeMethod(ctx), PsiphonOptions.psiphonMethod(ctx))
        } catch (_: Exception) { true }
        if (needWarp) {
            firstRunState = "warp"
            if (!ensureWarpExists(ctx, onStatus)) {
                firstRunState = ""
                return false
            }
        } else {
            try {
                AppLog.append(ctx, "simple",
                    "اولین اتصال: روش فقط‌سایفون — وارپ ساخته نمی‌شود و منتظر وارپ نمی‌مانیم.",
                    "First connect: Psiphon-only method — WARP is not built and never waited on.")
            } catch (_: Exception) {}
        }
        firstRunState = "connect"
        val ok = connectByHomePlan(ctx, onStatus)
        if (ok) {
            setFirstRunSetupDone(ctx, true)
            firstRunState = "done"
        } else {
            firstRunState = ""
        }
        return ok
    }

    /** The connect for the stored home method + exit (after the
     *  first-run setup is done). The exit is applied to the
     *  Psiphon egress region before a chain/auto connect, so
     *  the dial filters on it; a plain-WARP connect never
     *  touches it. */
    fun connectByHomePlan(ctx: Context, onStatus: (String) -> Unit = {}): Boolean {
        val plan = resolveHomePlan(homeMethod(ctx), homeExit(ctx))
        return when (plan.kind) {
            HomePlanKind.PLAIN_WARP -> connectSingle(ctx, Engine.WARP, onStatus)
            HomePlanKind.CHAIN -> {
                try { PsiphonOptions.setEgressRegion(ctx, plan.exit) } catch (_: Exception) {}
                // v1.27 (item 2): «وارپ» + an exit country IS the
                // WARP → Psiphon chain: WARP leg first (the same
                // fast standalone path, 4–7 s), then Psiphon over it
                // for the picked region. v1.26 dialled the STORED
                // Psiphon method here — with a stored cdn pick the
                // "chain" was a CDN dial with no WARP leg at all
                // (and with «خودکار» CDN the PD3y shared-datastore
                // dial that never connects). The سایفون home pick
                // keeps the stored Psiphon method (unchanged).
                val psiphonMethod = chainMethodOverride(homeMethod(ctx))
                connectSingle(ctx, Engine.PSIPHON, onStatus, psiphonMethod)
            }
            HomePlanKind.AUTO -> {
                try { PsiphonOptions.setEgressRegion(ctx, plan.exit) } catch (_: Exception) {}
                val result = connectAuto(ctx, onStatus)
                result is AutoResult.Connected || result is AutoResult.AlreadyConnected
            }
        }
    }

    /**
     * The first-run flow (v1.14): on the first connect tap after
     * a fresh install WITH THE METHOD ON خودکار (v1.15 — an
     * explicit وارپ/سایفون pick never enters this flow; see
     * connectHome), in order — (1) firstRunState="warp":
     * create/register the WARP identity FIRST (the existing
     * ensureWarpExists path — no new registration is invented);
     * (2) firstRunState="scan": run the Psiphon auto-scan and
     * auto-fill the Psiphon fields (TLS-verified values only;
     * a failed scan writes nothing — the v1.11 rule); (3)
     * firstRunState="pick": auto-pick the best method and
     * connect (the race — WARP probed first since v1.15, see
     * connectAuto); (4) on a CONNECTED result, mark
     * first_run_setup_done=true and firstRunState="done". On
     * ANY failure the state stays at the failed step and done
     * stays false, so the next tap retries the flow from the
     * top (the WARP step is cheap to re-run — ensureWarpExists
     * returns at once when a record already exists). Every
     * step is logged to AppLog so the device log shows the
     * flow. A cancel at any step aborts the flow and leaves
     * done false.
     */
    fun runFirstRunConnect(ctx: Context, onStatus: (String) -> Unit = {}): Boolean {
        // 1. WARP identity first.
        firstRunState = "warp"
        try {
            AppLog.append(ctx, "simple",
                "اولین اتصال: در حال ساخت وارپ…",
                "First connect: building WARP…")
        } catch (_: Exception) {}
        try { onStatus(AppLanguage.v2rayT(ctx, "در حال ساخت وارپ…", "Building WARP…")) } catch (_: Exception) {}
        if (cancelled) { firstRunState = ""; return false }
        val warpOk = ensureWarpExists(ctx, onStatus)
        if (!warpOk) {
            if (cancelled || !PsiphonWarpGatePure.autoContinuesWithoutWarp(cancelled)) {
                firstRunState = ""
                return false
            }
            // v1.30: a failed (bounded) WARP build no longer ends the
            // auto connect — v1.29 returned here, so Psiphon was never
            // tried (xbWd 04:26:07). The scan and the pick still run;
            // connectAuto falls back to Psiphon CDN (no WARP leg).
            try {
                AppLog.append(ctx, "simple",
                    "اولین اتصال: ساخت وارپ ناموفق بود — بدون وارپ با سایفون ادامه می‌دهم (ضربهٔ بعدی دوباره وارپ را امتحان می‌کند).",
                    "First connect: WARP build failed — continuing with Psiphon without WARP (the next tap retries WARP).")
            } catch (_: Exception) {}
        }
        // 2. The Psiphon auto-scan (VPN-off-only — nothing is
        // connected yet, so the guard passes; a failed scan
        // writes nothing and does NOT block the pick step).
        // v1.25 (item 2d): the background prep may already have
        // left the pairs FRESH (stored + < 1 h + covering +
        // same network) — do NOT re-scan from scratch, use the
        // cached results. The scan still runs when the cache is
        // not FRESH (fresh install, stale pairs, network change).
        firstRunState = "scan"
        val pairsAlreadyReady = try { AutoPrep.pairsReady(ctx) } catch (_: Exception) { false }
        if (pairsAlreadyReady) {
            try {
                AppLog.append(ctx, "simple",
                    "اولین اتصال: جفت‌های سایفون از قبل تازه‌اند — اسکن دوباره انجام نمی‌شود.",
                    "First connect: Psiphon pairs already fresh — skipping the first-run scan.")
            } catch (_: Exception) {}
        } else {
            try {
                AppLog.append(ctx, "simple",
                    "اولین اتصال: در حال اسکن سایفون…",
                    "First connect: scanning Psiphon…")
            } catch (_: Exception) {}
            try { onStatus(AppLanguage.v2rayT(ctx, "در حال اسکن سایفون…", "Scanning Psiphon…")) } catch (_: Exception) {}
        }
        if (cancelled) { firstRunState = ""; return false }
        val scan = if (pairsAlreadyReady) null else try {
            PsiphonAutoScanner.scanAndFillSync(ctx) { cancelled }
        } catch (_: Exception) { null }
        try {
            AppLog.append(ctx, "simple",
                "اولین اتصال: اسکن سایفون ${if (pairsAlreadyReady) "لازم نبود (جفت‌ها تازه بودند)" else if (scan?.verifiedAnything == true) "کامل شد" else "مقداری تأیید نکرد — با مقادیر قبلی ادامه می‌دهم"}.",
                "First connect: Psiphon scan ${if (pairsAlreadyReady) "not needed (pairs were fresh)" else if (scan?.verifiedAnything == true) "done" else "verified nothing — continuing with previous values"}.")
        } catch (_: Exception) {}
        if (cancelled) { firstRunState = ""; return false }
        // 3. Auto-pick + connect (the race — WARP probed first since v1.15).
        firstRunState = "pick"
        try {
            AppLog.append(ctx, "simple",
                "اولین اتصال: در حال انتخاب بهترین روش…",
                "First connect: picking the best method…")
        } catch (_: Exception) {}
        try { onStatus(AppLanguage.v2rayT(ctx, "در حال انتخاب بهترین روش…", "Picking the best method…")) } catch (_: Exception) {}
        val result = connectAuto(ctx, onStatus)
        val connected = result is AutoResult.Connected || result is AutoResult.AlreadyConnected
        if (connected) {
            setFirstRunSetupDone(ctx, true)
            firstRunState = "done"
            try {
                AppLog.append(ctx, "simple",
                    "اولین اتصال کامل شد — وارپ ساخته شد، سایفون اسکن شد، بهترین روش انتخاب و وصل شد.",
                    "First connect done — WARP built, Psiphon scanned, best method picked and connected.")
            } catch (_: Exception) {}
            return true
        }
        // A failed pick leaves the state at "pick" and done
        // false — the next tap retries the whole flow.
        firstRunState = "pick"
        return false
    }

    fun engineForMethod(method: String): Engine? = when (method) {
        METHOD_WARP -> Engine.WARP
        METHOD_PSIPHON -> Engine.PSIPHON
        // A stale saved "v2ray" method (from v1.2) maps to null
        // here — auto, the safe fallback — never a crash.
        else -> null
    }

    fun storedPing(ctx: Context, engine: Engine): Long = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong("ping_${engine.key}", -1L)
    } catch (_: Exception) { -1L }

    fun storePing(ctx: Context, engine: Engine, pingMs: Long) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putLong("ping_${engine.key}", pingMs).apply()
        } catch (_: Exception) {}
    }

    /** Race order: best-known ping first; unknowns last, WARP first
     *  among unknowns (its fetch already proved real traffic). */
    fun preferredOrder(ctx: Context): List<Engine> {
        val known = Engine.values()
            .map { it to storedPing(ctx, it) }
            .filter { it.second >= 0 }
            .sortedBy { it.second }
            .map { it.first }
        val unknown = Engine.values().filter { storedPing(ctx, it) < 0 }
        return known + unknown
    }

    /** The engine of the LIVE session, if any — from the session's
     *  owner, never from a stored last method. */
    fun liveEngine(ctx: Context): Engine? = try {
        when (QuickConnect.liveMethod(ctx)) {
            QuickConnect.M_WARP -> Engine.WARP
            QuickConnect.M_PSIPHON -> Engine.PSIPHON
            // v1.7 (audit — the serious one): a live WG tunnel
            // reads as M_WIREGUARD, and in this app the only WG
            // tunnel that ever exists is WARP's own WG rung
            // ("WARP (WireGuard)"). Before this branch the rung
            // mapped to null, so a connected WG-rung WARP showed
            // «متصل نیست», hid the connected box, and the tap
            // started a SECOND connect instead of disconnecting
            // (isConnected is liveEngine != null). A WG tunnel
            // that is NOT the WARP one still maps to null —
            // there is no other WG engine in this app, so that
            // is the safe side.
            QuickConnect.M_WIREGUARD ->
                if (isWarpWgTunnelUp(ctx)) Engine.WARP else null
            else -> null
        }
    } catch (_: Exception) { null }

    /** True when the live WG tunnel is WARP's own WG rung:
     *  its display name is WG_TUNNEL_NAME, or the iface name
     *  derived from it (WgDirect renames the iface). */
    private fun isWarpWgTunnelUp(ctx: Context): Boolean = try {
        WgDirect.isReallyUp(ctx) && WgDirect.liveTunnelNames(ctx).any {
            it == WG_TUNNEL_NAME || it == WgDirect.ifaceNameOf(WG_TUNNEL_NAME)
        }
    } catch (_: Exception) { false }

    fun isConnected(ctx: Context): Boolean = liveEngine(ctx) != null

    /** True when the VPN permission dialog still has to be shown.
     *  The dialog cannot be shown headlessly — the Home activity
     *  must launch the returned intent and re-invoke the connect
     *  after the user grants it. */
    fun needsVpnPermission(ctx: Context): Boolean = try {
        VpnService.prepare(ctx) != null
    } catch (_: Exception) { false }

    fun vpnPermissionIntent(ctx: Context): Intent? = try {
        VpnService.prepare(ctx)
    } catch (_: Exception) { null }

    // ---------- WARP: build if none ----------

    /** True when at least one free-WARP record exists. Builds one
     *  (background ladder, same as FreeNet's WG section) when none
     *  exists. onStatus receives Persian progress lines for the
     *  waiting message. Worker thread only. */
    /** The enrolled WARP identities the masque rungs build from.
     *  masqueOutbound() returns null while WarpFree.identity is
     *  null, so a fresh process must load them before ANY warp
     *  connect — the fetch loads them, but a later launch with
     *  saved records would otherwise fail every masque rung. */
    fun loadWarpIdentities(ctx: Context) {
        try {
            if (WarpFree.identity == null) WarpFree.identity = WarpIdentity.load(ctx, "main")
        } catch (_: Exception) {}
        try {
            if (WarpFree.goolIdentity == null) WarpFree.goolIdentity = WarpIdentity.load(ctx, "gool")
        } catch (_: Exception) {}
    }

    /**
     * v1.17 item 1(c) — the FIRST-tap WARP identity retry lives HERE,
     * shared by the explicit path (connectHome -> connectByHomePlan ->
     * connectSingle) and the auto path (connectAuto). The auto path
     * used to carry its own "died after enrollment" one-retry; the
     * explicit path had none, so the first tap did not create the
     * identity and only the second tap worked. The fingerprint is
     * [WarpFetchRetryPure.diedAfterEnrollment]: an identity is on
     * disk, but NO record was saved, and the fetch was FAST (< 30 s,
     * i.e. it did not time out) — the account was created but the
     * identity/config write was lost. The retry reuses the saved
     * identity (runFetch short-circuits registration when one is on
     * disk — no second account is created) and completes the write.
     * Bounded to ONE retry; both attempts are logged with the reason
     * (WarpIdentity.lastRegisterError).
     */
    /** v1.30: set when a WARP build failed during the current tap
     *  (reset by connectHome). Later steps of the same tap (the auto
     *  race, the chain's WARP leg, the in-tap retry) then never pay a
     *  second ~2 min build. Main process only. */
    @Volatile var warpBuildFailedThisTap: Boolean = false

    /** v1.31: may the CURRENT tap build WARP at all (registration,
     *  WARP scan, fetch)? Set by connectHome from
     *  WarpTriggerGatePure.tapMayBuildWarp; false outside a tap, so
     *  nothing at launch or in the background can start a build. */
    @Volatile var warpAllowedThisTap: Boolean = false

    /** v1.30: the last WARP-build failure line shown to the user. */
    @Volatile var lastWarpBuildFailureFa: String = ""

    private const val PREF_REKEY_PENDING = "masque_rekey_pending"
    private const val PREF_REKEY_AT = "masque_rekey_at"

    fun ensureWarpExists(ctx: Context, onStatus: (String) -> Unit): Boolean {
        try {
            if (WarpFree.loadAll(ctx).isNotEmpty()) {
                loadWarpIdentities(ctx)
                return true
            }
        } catch (_: Exception) {}
        // v1.31: the central gate — no tap that allows WARP, no build.
        if (!WarpTriggerGatePure.ensureMayBuild(warpAllowedThisTap)) {
            try {
                AppLog.append(ctx, "warp",
                    "ساخت وارپ رد شد: روش این اتصال از وارپ استفاده نمی‌کند.",
                    "WARP build refused: this connect's method does not use WARP (v1.31 gate).")
            } catch (_: Exception) {}
            return false
        }
        // v1.30: one bounded build per tap.
        if (warpBuildFailedThisTap) {
            try {
                AppLog.append(ctx, "warp",
                    "ساخت وارپ در همین ضربه ناموفق بود — دوباره ساخته نمی‌شود.",
                    "WARP build already failed in this tap — not rebuilding.")
            } catch (_: Exception) {}
            return false
        }
        onStatus(AppLanguage.v2rayT(ctx,
            "بار اول اتصال کمی زمان بر است، کمی منتظر بمانید",
            "First connect takes a little while, please wait a moment."))
        // v1.30 (xbWd: "fetch took 309266ms"): ONE overall clock for
        // the whole build — every attempt, the WG rung, the rekey.
        val buildStart = SystemClock.elapsedRealtime()
        val budgetHit = java.util.concurrent.atomic.AtomicBoolean(false)
        // v1.31 (XMBh: enrolled 12:12:34.66, budget gone 12:12:34.67,
        // 0 gateways tested): two phases — registration has its own
        // short cap (WarpBuildPhasePure.REG_BUDGET_MS) and the gateway
        // test gets its OWN 120 s from the moment the identity is ready
        // (WarpFree.registrationDoneAtElapsed).
        val regDoneAt = java.util.concurrent.atomic.AtomicLong(0L)
        fun regDone(): Long {
            if (regDoneAt.get() <= 0L) {
                val t = WarpFree.registrationDoneAtElapsed
                if (t >= buildStart) regDoneAt.compareAndSet(0L, t)
            }
            return regDoneAt.get()
        }
        fun overBudget(): Boolean {
            if (WarpBuildPhasePure.expired(buildStart, regDone(), SystemClock.elapsedRealtime())) budgetHit.set(true)
            return budgetHit.get()
        }
        val stop = { cancelled || overBudget() }
        // v1.30: a re-enrolment scheduled by the previous failed
        // build (MasqueRekeyPure) runs first, inside the budget.
        maybeRunPendingRekey(ctx)
        fun attemptBody(): Boolean {
            val result = try {
                WarpFree.runFetch(ctx,
                    // v1.47 (item 3, English audit): the English
                    // progress text was dropped here (onStatus got
                    // the Persian only) — route both through v2rayT.
                    onProgress = { fa, en -> try { onStatus(AppLanguage.v2rayT(ctx, fa, en)) } catch (_: Exception) {} },
                    isCancelled = stop)
            } catch (_: Exception) { null }
            return when (result) {
                is WarpFree.FetchResult.Success -> true
                is WarpFree.FetchResult.NeedWireGuard -> if (stop()) false else runWgRungHeadless(ctx, result.identity)
                // v1.19 (audit BUG-40): a concurrent-fetch failure
                // is NOT final — another fetch is already running
                // and may land a record. Poll briefly (up to ~10 s)
                // and succeed when a record appears.
                is WarpFree.FetchResult.Failed -> {
                    if (result.en.contains("Another fetch is already running")) {
                        val deadline = System.currentTimeMillis() + 10_000L
                        var appeared = false
                        while (System.currentTimeMillis() < deadline) {
                            if (stop()) break
                            try {
                                if (WarpFree.loadAll(ctx).isNotEmpty()) { appeared = true; break }
                            } catch (_: Exception) {}
                            try { Thread.sleep(500) } catch (_: InterruptedException) { break }
                        }
                        if (appeared) {
                            try {
                                AppLog.append(ctx, "warp",
                                    "دریافت همزمان دیگری در حال اجرا بود — رکورد وارپ ظاهر شد.",
                                    "A concurrent fetch was running — the WARP record appeared.")
                            } catch (_: Exception) {}
                            true
                        } else false
                    } else false
                }
                else -> false
            }
        }
        // v1.30: the attempt runs on its own thread and the connect
        // waits at most the remaining budget (+ a short unwind grace):
        // a registration leg in flight (15 s, not interruptible) can
        // no longer hold the connect past the cap. The fetch thread
        // sees stop() == true and unwinds on its own.
        fun attempt(): Boolean {
            val okRef = java.util.concurrent.atomic.AtomicBoolean(false)
            val done = java.util.concurrent.CountDownLatch(1)
            Thread({
                try { okRef.set(attemptBody()) } catch (_: Throwable) {} finally { done.countDown() }
            }, "warp-build").apply { isDaemon = true; start() }
            // v1.31: wait in short slices and re-read the phase clock
            // (the test budget starts only when registration is done);
            // after the budget flag, a short unwind grace, then go on.
            var finished = false
            var graceEnd = 0L
            while (true) {
                finished = try {
                    done.await(250L, java.util.concurrent.TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) { false }
                if (finished || cancelled) break
                if (overBudget()) {
                    val now = SystemClock.elapsedRealtime()
                    if (graceEnd == 0L) graceEnd = now + WarpBuildBudgetPure.UNWIND_GRACE_MS
                    if (now >= graceEnd) break
                }
            }
            if (!finished) {
                budgetHit.set(true)
                val phase = if (regDone() <= 0L) "registration ${WarpBuildPhasePure.REG_BUDGET_MS / 1000} s"
                    else "gateway test ${WarpBuildPhasePure.TEST_BUDGET_MS / 1000} s"
                try {
                    AppLog.append(ctx, "warp",
                        "مهلت ساخت وارپ ($phase) تمام شد — اتصال دیگر منتظر نمی‌ماند.",
                        "WARP build budget ($phase) reached — the connect stops waiting.")
                } catch (_: Exception) {}
                return false
            }
            return okRef.get()
        }
        val fetchStart = SystemClock.elapsedRealtime()
        var ok = attempt()
        if (!ok && !cancelled) {
            val fetchMs = SystemClock.elapsedRealtime() - fetchStart
            val enrolled = try { WarpIdentity.load(ctx, "main") != null } catch (_: Exception) { false }
            val records = try { WarpFree.loadAll(ctx).size } catch (_: Exception) { 0 }
            val regMs = regDone().let { if (it > 0L) "${it - buildStart}ms" else "not finished" }
            val why = "identity enrolled=$enrolled, records=$records, fetch took ${fetchMs}ms, registration $regMs" +
                (if (budgetHit.get()) ", budget reached" else "") +
                ", connect-ip 400=${ConnectIpStats.count400} on ${ConnectIpStats.distinct400()} gateway(s), 200=${ConnectIpStats.count200}" +
                (WarpIdentity.lastRegisterError?.let { ", lastRegisterError=$it" } ?: "")
            if (WarpFetchRetryPure.diedAfterEnrollment(enrolled, records, fetchMs) &&
                WarpBuildPhasePure.mayRetry(buildStart, regDone(), SystemClock.elapsedRealtime())) {
                try {
                    AppLog.append(ctx, "warp",
                        "دریافت وارپ بعد از ثبت ناموفق بود ($why) — یک بار دیگر تلاش می‌شود.",
                        "WARP fetch died after enrollment ($why) — retrying once.")
                } catch (_: Exception) {}
                ok = attempt()
                if (!ok) {
                    try {
                        AppLog.append(ctx, "warp",
                            "تلاش دوم دریافت وارپ هم ناموفق بود ($why).",
                            "Second WARP fetch attempt also failed ($why).")
                    } catch (_: Exception) {}
                }
            } else {
                try {
                    AppLog.append(ctx, "warp",
                        "دریافت وارپ ناموفق بود ($why).",
                        "WARP fetch failed ($why).")
                } catch (_: Exception) {}
            }
            if (!ok) scheduleRekeyIfWarranted(ctx)
        }
        if (ok) {
            loadWarpIdentities(ctx)
        } else if (!cancelled) {
            // v1.30: honest, bounded failure with a clear Persian line
            // (status + toast via PsiphonConnect.lastFailureUserText).
            warpBuildFailedThisTap = true
            val timedOut = budgetHit.get()
            // v1.38 (item E): the message names the real phase — a
            // registration timeout says 45 s + the endpoint (log M8F4:
            // the fetch died in registration at ~47 s while the line
            // claimed "2 minutes", which is only true for the
            // gateway-test phase). regDone() <= 0 means registration
            // never finished.
            val fa = WarpFailMessagePure.failMessageFa(timedOut, regDone() > 0L)
            val en = WarpFailMessagePure.failMessageEn(timedOut, regDone() > 0L)
            lastWarpBuildFailureFa = fa
            val shown = try { AppLanguage.v2rayT(ctx, fa, en) } catch (_: Exception) { fa }
            try { PsiphonConnect.setFailureUserText(shown) } catch (_: Exception) {}
            try { onStatus(shown) } catch (_: Exception) {}
            try { AppLog.append(ctx, "simple", fa, en) } catch (_: Exception) {}
        }
        return ok
    }

    /** v1.30: after a failed build, schedule ONE MASQUE key
     *  re-enrolment for the next build when the fetch's connect-ip
     *  answers fit MasqueRekeyPure (≥ 6 distinct gateways said 400,
     *  not one 200, at most once per day). */
    private fun scheduleRekeyIfWarranted(ctx: Context) {
        try {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val lastAt = p.getLong(PREF_REKEY_AT, 0L)
            val d400 = ConnectIpStats.distinct400()
            val n200 = ConnectIpStats.count200
            if (MasqueRekeyPure.shouldRekey(d400, n200, lastAt, System.currentTimeMillis())) {
                p.edit().putBoolean(PREF_REKEY_PENDING, true).apply()
                AppLog.append(ctx, "warp",
                    "کلید MASQUE روی $d400 دروازه ۴۰۰ گرفت و هیچ ۲۰۰ نداشت — ساخت بعدی کلید MASQUE را تازه ثبت می‌کند.",
                    "MASQUE key got 400 on $d400 gateways and no 200 — the next build re-enrols the MASQUE key.")
            }
        } catch (_: Exception) {}
    }

    /** v1.30: the scheduled in-place MASQUE re-enrolment (same
     *  device, new P-256 key — WarpIdentity.enrollMasque; never a
     *  second account; the old key is kept when the PATCH fails).
     *  The aether TOML is rewritten from the renewed identity. */
    private fun maybeRunPendingRekey(ctx: Context) {
        try {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!p.getBoolean(PREF_REKEY_PENDING, false)) return
            p.edit().putBoolean(PREF_REKEY_PENDING, false)
                .putLong(PREF_REKEY_AT, System.currentTimeMillis()).apply()
            val existing = WarpIdentity.load(ctx, "main") ?: return
            val ip = try { AetherBridge.enrollIp } catch (_: Exception) { null }
            val sni = try { AetherBridge.enrollSni } catch (_: Exception) { WarpReg.REG_HOST }
            AppLog.append(ctx, "warp",
                "ثبت دوبارهٔ کلید MASQUE (همان دستگاه) به خاطر ۴۰۰های پیاپی…",
                "Re-enrolling the MASQUE key (same device) after repeated 400s…")
            val renewed = WarpIdentity.enrollMasque(ctx, "main", existing, null, ip, sni)
            if (renewed != null) {
                try { AetherBridge.ensureIdentityFile(ctx) } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
    }

    /** The wireguard-udp rung, headless (WireGuardActivity's
     *  tryWireGuardRung, minus its page UI): silent proof first —
     *  the conf runs as a headless Xray wireguard outbound, NO TUN,
     *  no VpnService, no stamp. Only a proven conf is saved, as a
     *  tunnel plus a WARP record, exactly like the page does. */
    private fun runWgRungHeadless(ctx: Context, idn: WarpIdentity.Identity): Boolean {
        val conf = try { WarpFree.buildWgConf(idn) } catch (_: Exception) { return false }
        if (conf.isBlank()) return false
        val silentOk = try { WarpFree.proveWgConfSilent(ctx, conf) } catch (_: Exception) { false }
        if (!silentOk) {
            try {
                AppLog.append(ctx, "warp",
                    "وایرگارد مستقیم: اثبات خاموش ترافیک واقعی را رد نکرد؛ هیچ تونلی شروع نشد.",
                    "Direct WireGuard: silent proof passed no real traffic; no tunnel was started.")
            } catch (_: Exception) {}
            return false
        }
        // Save the tunnel in the WG store (renamer_wg / wg_list),
        // the same store WgDirect.confByName reads.
        try {
            val prefs = ctx.getSharedPreferences("renamer_wg", Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString("wg_list", "[]") ?: "[]")
            var replaced = false
            for (i in 0 until arr.length()) {
                if (arr.getJSONObject(i).optString("name") == WG_TUNNEL_NAME) {
                    arr.getJSONObject(i).put("conf", conf)
                    replaced = true
                }
            }
            if (!replaced) {
                arr.put(JSONObject().apply {
                    put("name", WG_TUNNEL_NAME)
                    put("conf", conf)
                })
            }
            prefs.edit().putString("wg_list", arr.toString()).apply()
        } catch (_: Exception) { return false }
        // The WARP record, verbatim from the page (2.23 d-iii):
        // a fresh id, the old WG record replaced, the active /
        // verified pointers migrated so a live tunnel is never
        // orphaned.
        return try {
            val recName = WarpFree.nextFreeWarpName(WarpFree.loadAll(ctx).map { it.name })
            val rec = WarpFree.WarpRecord(
                id = "warp-${System.currentTimeMillis()}",
                name = recName, rung = WarpFree.RUNG_WG, alpn = "",
                gatewayIp = "engage.cloudflareclient.com", gatewayPort = 2408,
                countryCode = "", colo = "",
                serverSpkiB64 = "", serverSpkiSha256 = "",
                pingMs = -1L, exitCountry = "", exitColo = "",
                createdAt = System.currentTimeMillis(),
                wgTunnelName = WG_TUNNEL_NAME)
            val all = WarpFree.loadAll(ctx).toMutableList()
            val replacedWgId = all.firstOrNull { it.rung == WarpFree.RUNG_WG }?.id
            all.removeAll { it.rung == WarpFree.RUNG_WG }
            all.add(0, rec)
            if (replacedWgId != null) {
                if (WarpFree.activeId(ctx) == replacedWgId) WarpFree.setActiveId(ctx, rec.id)
                if (WarpFree.verifiedId(ctx) == replacedWgId) WarpFree.setVerifiedId(ctx, rec.id)
            }
            WarpFree.saveAll(ctx, all)
            WarpFree.saveLadderWin(ctx, WarpFree.RUNG_WG)
            try {
                AppLog.append(ctx, "warp",
                    "[✓] برندهٔ نردبان: وایرگارد مستقیم (دست‌تکان تازه + ترافیک واقعی)؛ کانفیگ «$recName» ذخیره شد.",
                    "[✓] Ladder winner: direct WireGuard (fresh handshake + real traffic); config “$recName” saved.")
            } catch (_: Exception) {}
            true
        } catch (_: Exception) { false }
    }

    // ---------- disconnect ----------

    /** Stop whatever is running: the service session, a WG tunnel,
     *  the aether session, and the WARP stamps. Best-effort; never
     *  throws. */
    /** v1.43 (B6): when OUR OWN last teardown started — a WARP dial that
     *  fails < 3 s after it never drops the network's remembered pair. */
    @Volatile var lastOwnTeardownMs: Long = 0L

    /** v1.43 (B6): wait (bounded 5 s) until our own session is PROVEN
     *  gone — VpnClientService not running, the aether CLI stopped, no
     *  live Psiphon, no VPN transport. Returns the proof; logs it. */
    fun waitOwnTeardown(ctx: Context, why: String): Boolean {
        val deadline = System.currentTimeMillis() + OwnTeardownPure.PROVEN_TEARDOWN_WAIT_MS
        var proven = false
        while (true) {
            proven = try {
                OwnTeardownPure.teardownProven(
                    VpnClientService.isRunning,
                    AetherBridge.cliProcessAlive,
                    PsiphonLivePure.isPsiphonLive(PsiphonConnect.status(ctx), PsiphonConnect.heartbeatAgeMs(ctx)),
                    !PsiphonConnect.isVpnTransportGone(ctx))
            } catch (_: Exception) { false }
            if (proven || System.currentTimeMillis() >= deadline || cancelled) break
            try { Thread.sleep(150) } catch (_: InterruptedException) { break }
        }
        try {
            AppLog.append(ctx, "simple",
                "توقف جلسهٔ خودمان ($why): ${if (proven) "اثبات شد" else "در ${OwnTeardownPure.PROVEN_TEARDOWN_WAIT_MS / 1000} ثانیه اثبات نشد — ادامه می‌دهیم"}.",
                "Own teardown ($why): ${if (proven) "proven (VpnClientService stopped, aether CLI stopped, no Psiphon, no VPN transport)" else "NOT proven within ${OwnTeardownPure.PROVEN_TEARDOWN_WAIT_MS / 1000}s — continuing"}.")
        } catch (_: Exception) {}
        return proven
    }

    fun disconnect(ctx: Context) {
        lastOwnTeardownMs = System.currentTimeMillis()
        try { if (WgDirect.isReallyUp(ctx)) WgDirect.disconnectAndWait(ctx, 2_000) } catch (_: Exception) {}
        // v1.7 (audit): a WG-rung WARP session's row is section
        // "warp" (opened at its verdict, above) — WgDirect's own
        // end closes section "wireguard" only, so the row would
        // linger open after the disconnect. Ending "warp" here
        // is safe: end() only closes a row of that section, and
        // a TUN WARP row is being torn down anyway (the service
        // STOP ends it too).
        try { SessionHistory.end(ctx, null, "warp") } catch (_: Exception) {}
        try {
            val stop = Intent(ctx, VpnClientService::class.java).apply {
                action = "STOP"; putExtra("stop_gen", VpnClientService.sessionGen)
            }
            ctx.startService(stop)
        } catch (_: Exception) {}
        try { VpnClientService.isRunning = false } catch (_: Exception) {}
        try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
        // v1.16 (item 5): the Psiphon stop is PROVEN — the
        // disconnect waits for the :tun worker's death (or a
        // timeout) before the UI reports disconnected.
        // v1.19 (audit BUG-08): through the shared helper, so
        // the return is never ignored silently.
        try { provenDisconnect(ctx, "disconnect") } catch (_: Exception) {}
        try { WarpFree.setActiveId(ctx, "") } catch (_: Exception) {}
        try { WarpFree.setActiveRung(ctx, "") } catch (_: Exception) {}
        try { WarpFree.setVerifiedId(ctx, "") } catch (_: Exception) {}
        try { QuickConnect.clearConnecting(ctx) } catch (_: Exception) {}
    }

    /** v1.19 (audit BUG-08) — the shared proven-disconnect
     *  helper: every disconnect path waits for the proof and
     *  logs the outcome, so a return value is never ignored
     *  silently again. Returns the proof. */
    fun provenDisconnect(ctx: Context, tag: String): Boolean {
        val proven = try { PsiphonConnect.stopAndWait(ctx) } catch (_: Exception) { false }
        try {
            AppLog.append(ctx, "psiphon",
                "قطع ($tag): ${if (proven) "اثبات شد" else "اثبات نشد"}.",
                "Disconnect ($tag): ${if (proven) "proven" else "NOT proven"}.")
        } catch (_: Exception) {}
        return proven
    }

    /** FAST teardown for the instant cancel (v1.3): like
     *  [disconnect] but with NO waits — the WG stop is the
     *  no-wait [WgDirect.disconnect] (not disconnectAndWait's
     *  2 s poll), and the aether CLI is killed at once (its
     *  wait loop notices the dead process within ~500 ms, so
     *  a stuck session start unblocks instead of burning its
     *  45 s replacement loop). The Home tap calls this on a
     *  worker thread the moment the button is tapped, so the
     *  UI resets at once while the teardown lands.
     *  Best-effort; never throws. */
    /** v1.19 (audit BUG-04): returns TRUE only when the stop
     *  is PROVEN (the system VPN is gone — marker + service
     *  dead + no VPN transport + heartbeat absent). FALSE
     *  means the tunnel may still be up; the caller keeps the
     *  green button and says so. */
    fun disconnectNow(ctx: Context): Boolean {
        // v1.19 (audit BUG-09): the disconnect is stamped with
        // the connect generation at its spawn — a re-stop issued
        // after a NEW connect started is stale and must never
        // kill the fresh session. The status is snapshotted too,
        // so an UNPROVEN stop can restore the green state
        // honestly (BUG-04) instead of lying "disconnected".
        val myGen = connectGen
        val statusBefore = try { PsiphonConnect.status(ctx) } catch (_: Exception) { "" }
        // v1.18 (the button bug) — the disconnect is driven by
        // REALITY, not the status row, and every step is logged
        // so the next device log PROVES the stop happened (the
        // Eyyd log had zero stop lines between the France
        // summary and the next tap — nothing proved the stop
        // was even attempted).
        val wasLive = try { isConnected(ctx) } catch (_: Exception) { false }
        lastOwnTeardownMs = System.currentTimeMillis()
        // v1.43 (B17): the line is logged under the LIVE engine's tag (a
        // WARP disconnect used to read "[psiphon] Disconnect requested").
        val liveKey = try { liveEngine(ctx)?.key } catch (_: Exception) { null }
        try {
            AppLog.append(ctx, DisconnectTagPure.sectionFor(liveKey),
                "قطع درخواست شد (وضعیت قبل از قطع: ${if (wasLive) "وصل" else "قطع"}، موتور: ${liveKey ?: "هیچ"}).",
                "Disconnect requested (state before stop: ${if (wasLive) "live" else "not live"}, engine: ${liveKey ?: "none"}).")
        } catch (_: Exception) {}
        try { WgDirect.disconnect(ctx) } catch (_: Exception) {}
        // v1.7 (audit): same "warp" row close as disconnect()
        // above — WgDirect's end closes "wireguard" only.
        try { SessionHistory.end(ctx, null, "warp") } catch (_: Exception) {}
        try {
            val stop = Intent(ctx, VpnClientService::class.java).apply {
                action = "STOP"; putExtra("stop_gen", VpnClientService.sessionGen)
            }
            ctx.startService(stop)
        } catch (_: Exception) {}
        try { VpnClientService.isRunning = false } catch (_: Exception) {}
        try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
        // v1.16 (item 5) + v1.18: the Psiphon stop is PROVEN —
        // stopAndWait polls for the tun-stopped marker whenever
        // reality says a session is up (status row OR fresh
        // heartbeat — v1.18), so the instant cancel stays
        // instant when nothing is live, and a live session is
        // never reported disconnected on an unproven stop.
        val proven = try { PsiphonConnect.stopAndWait(ctx) } catch (_: Exception) { false }
        try {
            AppLog.append(ctx, "psiphon",
                "توقف سایفون: ${if (proven) "اثبات شد (کارگر tun مرده است)" else "اثبات نشد"}.",
                "Psiphon stop: ${if (proven) "proven (:tun worker dead)" else "NOT proven"}.")
        } catch (_: Exception) {}
        // v1.18 — post-disconnect re-stop: the PROOF, not the
        // old wasLive flag, decides. When the stop was NOT
        // proven the tunnel may still be up (the Eyyd bug —
        // the VPN icon stayed with traffic flowing), so our
        // stop is re-issued once. When the stop WAS proven
        // there is nothing left to re-issue. (The re-stop only
        // targets OUR services — a no-op when they are already
        // down — so another VPN app is never touched. The
        // refresh after this worker finishes reads the real
        // state through the heartbeat fallback, so a tunnel
        // that survived shows green again instead of lying.)
        if (!proven) {
            // v1.19 (audit BUG-09): the re-stop is issued ONLY
            // when no new connect started since this disconnect
            // spawned (myGen == connectGen) — a stale re-stop
            // must never kill a fresh session.
            if (myGen != connectGen) {
                try {
                    AppLog.append(ctx, "psiphon",
                        "توقف دوباره صادر نشد — اتصال جدیدی شروع شده (نسل $myGen کهنه شد).",
                        "Re-stop NOT issued — a new connect started (gen $myGen is stale).")
                } catch (_: Exception) {}
            } else {
                try {
                    AppLog.append(ctx, "psiphon",
                        "توقف سایفون اثبات نشد — توقف دوباره صادر شد.",
                        "Psiphon stop NOT proven — re-issuing our stop once.")
                } catch (_: Exception) {}
                try { PsiphonConnect.stop(ctx, myGen) } catch (_: Exception) {}
                try {
                    val stop = Intent(ctx, VpnClientService::class.java).apply {
                        action = "STOP"; putExtra("stop_gen", VpnClientService.sessionGen)
                    }
                    ctx.startService(stop)
                } catch (_: Exception) {}
                try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
            }
            // v1.19 (audit BUG-04): an UNPROVEN stop must not
            // paint "disconnected" — if the tunnel is STILL
            // carrying traffic, the green state is restored
            // honestly (the pre-stop status snapshot is written
            // back) and the failure is logged loudly. The
            // refresh after this worker finishes then reads the
            // real state instead of lying.
            val stillLive = try {
                val (passes, _) = ConnVerify.socksProbeDetailed(ctx, PsiphonOptions.localPort(ctx))
                passes || VpnClientService.isRunning || WgDirect.isReallyUp(ctx)
            } catch (_: Exception) { false }
            // v1.19: the re-stop gets a short grace, then reality
            // is re-probed — the return value is the FINAL proof,
            // not the first stopAndWait verdict.
            if (!stillLive) {
                try { Thread.sleep(2_500) } catch (_: Exception) {}
                val recheck = try {
                    val (passes, _) = ConnVerify.socksProbeDetailed(ctx, PsiphonOptions.localPort(ctx))
                    passes || VpnClientService.isRunning || WgDirect.isReallyUp(ctx) || isConnected(ctx)
                } catch (_: Exception) { false }
                if (!recheck) {
                    try {
                        AppLog.append(ctx, "psiphon",
                            "توقف سایفون پس از توقف دوباره اثبات شد.",
                            "Psiphon stop proven after the re-stop.")
                    } catch (_: Exception) {}
                    return true
                }
            }
            if (stillLive && statusBefore.startsWith("connected|")) {
                try { PsiphonConnect.setStatus(ctx, statusBefore) } catch (_: Exception) {}
                try {
                    AppLog.append(ctx, "psiphon",
                        "قطع ناموفق — تونل هنوز ترافیک دارد؛ وضعیت «متصل» برگردانده شد (دکمه سبز می‌ماند).",
                        "Disconnect FAILED — tunnel still carries traffic; connected state restored (button stays green).")
                } catch (_: Exception) {}
            }
        }
        try { WarpFree.setActiveId(ctx, "") } catch (_: Exception) {}
        try { WarpFree.setActiveRung(ctx, "") } catch (_: Exception) {}
        try { WarpFree.setVerifiedId(ctx, "") } catch (_: Exception) {}
        try { QuickConnect.clearConnecting(ctx) } catch (_: Exception) {}
        // v1.19: the proof — proven by stopAndWait, or nothing
        // live after the re-stop + grace. Anything else is FALSE.
        val fullyStopped = proven || !try { isConnected(ctx) } catch (_: Exception) { false }
        // v1.33 (user 14:10): a fully stopped connection leaves NO
        // notification in the shade (WARP 3001, :psiphon 3002, action 3201).
        if (fullyStopped) {
            try { VpnNotification.removeAllAfterStop(ctx, "disconnect complete") } catch (_: Exception) {}
        }
        return fullyStopped
    }

    /** v1.19 (user item 6): the live exit switch, main-process
     *  entry. Delegates to PsiphonConnect.switchExit (which
     *  dials the new exit through the same WARP leg and
     *  revert-dials the old one on failure) and maps the
     *  Boolean to the outcome: switched / reverted (still
     *  connected on the old exit) / gave up (disconnected). */
    fun switchExit(ctx: Context, newCode: String): PsiphonSwitchPure.SwitchOutcome {
        // v1.29 (item 1) — ROOT CAUSE of "plain WARP: change location
        // fails, app says the previous connection was kept, but the
        // tunnel is dead (only the VPN key icon)": v1.19–1.28 sent
        // EVERY switch to the :psiphon SWITCH_EXIT path. With plain
        // WARP live there is no Psiphon session: the service refused
        // ("no live bridged session"), fail() tore down, and
        // PsiphonConnect.stop/stopAndWait called
        // AetherBridge.stopSessionTunnel() — plain WARP's OWN masque
        // session — while VpnClientService kept the TUN up and the
        // WARP stamp kept isConnected() true, so the outcome mapped to
        // REVERTED. Now: plan first (LiveSwitchPlanPure); plain WARP
        // (or «عادی» on a chain) is a real reconnect, and REVERTED is
        // reported only after the old session is re-verified alive.
        lastSwitchWasReconnect = false
        val livePsiphon = try { liveEngine(ctx) == Engine.PSIPHON } catch (_: Exception) { false }
        val liveExit = try { SessionHistory.open(ctx)?.exitCc ?: "" } catch (_: Exception) { "" }
        when (LiveSwitchPlanPure.plan(livePsiphon, newCode, liveExit)) {
            LiveSwitchPlanPure.Plan.NOOP -> return PsiphonSwitchPure.SwitchOutcome.SWITCHED
            LiveSwitchPlanPure.Plan.RECONNECT -> return reconnectSwitch(ctx, newCode)
            LiveSwitchPlanPure.Plan.IN_PLACE -> {}
        }
        val switched = try {
            PsiphonConnect.switchExit(ctx, newCode) { line ->
                try { AppLog.append(ctx, "psiphon", line, line) } catch (_: Exception) {}
            }
        } catch (_: Exception) { false }
        val oldAlive = !switched && psiphonSessionVerifiedAlive(ctx)
        val outcome = LiveSwitchPlanPure.outcome(switched, oldAlive)
        if (outcome == PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP) {
            // Honest state: nothing verified alive -> tear EVERYTHING
            // down (no orphan TUN / key icon), the UI shows disconnected.
            try {
                AppLog.append(ctx, "psiphon",
                    "تعویض لوکیشن: اتصال قبلی هم تأیید نشد — قطع کامل (وضعیت «متصل نیست» صادقانه نشان داده می‌شود).",
                    "Location switch: the previous connection did not verify either — full disconnect (honest «not connected»).")
            } catch (_: Exception) {}
            try { VpnActionReceiver.disconnect(ctx) } catch (_: Throwable) {}
        }
        return outcome
    }

    /** v1.29 (item 1): true when the last switch went through the
     *  full reconnect path (the UI words its toast accordingly). */
    @Volatile var lastSwitchWasReconnect = false

    /** v1.29 (item 1): a Psiphon session counts as alive only with
     *  a connected| status AND a fresh heartbeat (the service writes
     *  both only after real traffic passed). */
    private fun psiphonSessionVerifiedAlive(ctx: Context): Boolean = try {
        PsiphonConnect.status(ctx).startsWith("connected|") && PsiphonConnect.isHeartbeatFresh(ctx) &&
            liveEngine(ctx) == Engine.PSIPHON
    } catch (_: Exception) { false }

    /** v1.29 (item 1): the switch between plain WARP and the
     *  WARP+Psiphon chain (either direction) — a proven disconnect,
     *  then the home connect with the NEW exit. On failure the OLD
     *  exit is connected again (really, through the same connect);
     *  if that fails too, everything is torn down so the UI shows
     *  disconnected honestly. Worker thread only. */
    private fun reconnectSwitch(ctx: Context, newCode: String): PsiphonSwitchPure.SwitchOutcome {
        lastSwitchWasReconnect = true
        val oldExit = homeExit(ctx)
        fun log(fa: String, en: String) { try { AppLog.append(ctx, "simple", fa, en) } catch (_: Exception) {} }
        log("تغییر لوکیشن با اتصال مجدد: ${oldExit} → ${newCode} (قطع کامل، سپس اتصال با لوکیشن جدید)",
            "Location change by reconnect: $oldExit -> $newCode (full disconnect, then connect with the new exit)")
        setHomeExit(ctx, newCode)
        try { VpnActionReceiver.disconnect(ctx) } catch (_: Throwable) {}
        val deadline = System.currentTimeMillis() + 10_000L
        while (System.currentTimeMillis() < deadline && isConnected(ctx)) {
            try { Thread.sleep(200) } catch (_: InterruptedException) { break }
        }
        // v1.43 (B6, log SEQb 17:09:51): the new dial used to start 40 ms
        // after a teardown that only checked the connected flag; the
        // WARP core / aether CLI / TUN were still alive and the good
        // pair failed and was dropped. Wait for PROVEN teardown first.
        if (!isConnected(ctx)) waitOwnTeardown(ctx, "location switch")
        if (isConnected(ctx)) {
            // The old session would not die — keep it and say so only
            // if it still really works; the exit pick goes back.
            setHomeExit(ctx, oldExit)
            log("تغییر لوکیشن: قطع اتصال قبلی ثابت نشد — لوکیشن قبلی نگه داشته شد",
                "Location change: the old session did not stop — kept the previous exit")
            return PsiphonSwitchPure.SwitchOutcome.REVERTED
        }
        // (the cancel flag is cleared by the starter — SimpleHomeActivity
        // .startExitSwitch, on the UI thread — never inside a worker)
        val ok = try { connectHome(ctx) {} } catch (_: Throwable) { false }
        if (ok) {
            log("تغییر لوکیشن: با لوکیشن جدید ${newCode} وصل شد", "Location change: connected with the new exit $newCode")
            return PsiphonSwitchPure.SwitchOutcome.SWITCHED
        }
        if (cancelled) {
            setHomeExit(ctx, oldExit)
            try { VpnActionReceiver.disconnect(ctx) } catch (_: Throwable) {}
            return PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP
        }
        // Really restore the old working connection.
        setHomeExit(ctx, oldExit)
        log("تغییر لوکیشن به ${newCode} نشد — اتصال دوباره با لوکیشن قبلی (${oldExit})…",
            "Location change to $newCode failed — reconnecting with the previous exit ($oldExit)…")
        val restored = try { connectHome(ctx) {} } catch (_: Throwable) { false }
        val outcome = LiveSwitchPlanPure.outcome(false, restored && isConnected(ctx))
        if (outcome == PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP) {
            log("اتصال با لوکیشن قبلی هم نشد — قطع کامل", "Reconnecting the previous exit failed too — fully disconnected")
            try { VpnActionReceiver.disconnect(ctx) } catch (_: Throwable) {}
        }
        return outcome
    }

    // ---------- WARP headless connect (moved verbatim) ----------

    fun connectWarpHeadless(ctx: Context, rec: WarpFree.WarpRecord): Boolean {
            return try {
                if (rec.rung == WarpFree.RUNG_WG) connectWarpHeadlessWg(ctx, rec)
                else connectWarpHeadlessTun(ctx, rec)
            } catch (_: Exception) { false }
        }


    /** The WG rung, headless (see connectWarpHeadless).
         *  Already-up (this record's own tunnel, e.g. from
         *  the fetch) skips the dial and goes straight to
         *  the traffic verdict, like the page's alreadyUp
         *  branch. A failed verdict stops the dead tunnel
         *  and clears the stamps, like the page. */
    private fun connectWarpHeadlessWg(ctx: Context, rec: WarpFree.WarpRecord): Boolean {
            val conf = try { WgDirect.confByName(ctx, rec.wgTunnelName)?.second } catch (_: Exception) { null }
                ?: run {
                    try {
                        AppLog.append(ctx, "warp",
                            "«${rec.name}»؛ وصل نیست — تونل وایرگارد این کانفیگ پیدا نشد؛ دوباره دریافت را بزن.",
                            "“${LogLang.enSafe(rec.name, "WARP config")}” not connected — this config's WireGuard tunnel is gone; fetch again.")
                    } catch (_: Exception) {}
                    return false
                }
            val alreadyUp = try {
                WgDirect.isReallyUp(ctx) && WgDirect.liveTunnelNames(ctx).any {
                    it == rec.wgTunnelName || it == WgDirect.ifaceNameOf(rec.wgTunnelName)
                }
            } catch (_: Exception) { false }
            if (!alreadyUp) {
                // v1.3 (instant cancel): never start the dial
                // after the tap — and the up-wait / traffic
                // poll below check the flag every step, so a
                // tap mid-dial aborts at the next check.
                if (cancelled) return false
                val (ok, err) = try {
                    WgDirect.connectConfTextDirectSync(ctx, rec.wgTunnelName, conf, 10_000)
                } catch (_: Exception) { false to "connect failed" }
                if (!ok) {
                    try {
                        AppLog.append(ctx, "warp",
                            "«${rec.name}»؛ وصل نیست — تونل بالا نیامد${if (err != null) ": $err" else ""}.",
                            "“${LogLang.enSafe(rec.name, "WARP config")}” not connected — the tunnel never came up${if (err != null) ": $err" else ""}.")
                    } catch (_: Exception) {}
                    return false
                }
                // The page waits up to 20s here (the
                // permission dialog + the stop-and-retry);
                // the sync bring-up above already waited
                // 10s, so this is only the tail.
                val upStart = System.currentTimeMillis()
                while (System.currentTimeMillis() - upStart < 20_000) {
                    if (cancelled) {
                        try { WgDirect.disconnect(ctx) } catch (_: Exception) {}
                        try { WarpFree.setActiveId(ctx, "") } catch (_: Exception) {}
                        try { WarpFree.setActiveRung(ctx, "") } catch (_: Exception) {}
                        try { WarpFree.setVerifiedId(ctx, "") } catch (_: Exception) {}
                        return false
                    }
                    try { if (WgDirect.isReallyUp(ctx)) break } catch (_: Exception) { break }
                    try { Thread.sleep(500) } catch (_: Exception) { break }
                }
                try {
                    if (!WgDirect.isReallyUp(ctx)) {
                        AppLog.append(ctx, "warp",
                            "«${rec.name}»؛ وصل نیست — تونل بالا نیامد.",
                            "“${LogLang.enSafe(rec.name, "WARP config")}” not connected — the tunnel never came up.")
                        return false
                    }
                } catch (_: Exception) { return false }
            }
            // Traffic is the verdict: poll a direct
            // generate_204 through the tunnel for up to
            // 15s (the page's fresh-handshake window) —
            // bare interface-UP never counts.
            val deadline = System.currentTimeMillis() + 15_000
            var trafficOk = false
            var code = -1
            while (System.currentTimeMillis() < deadline) {
                if (cancelled) {
                    try { WgDirect.disconnect(ctx) } catch (_: Exception) {}
                    try { WarpFree.setActiveId(ctx, "") } catch (_: Exception) {}
                    try { WarpFree.setActiveRung(ctx, "") } catch (_: Exception) {}
                    try { WarpFree.setVerifiedId(ctx, "") } catch (_: Exception) {}
                    return false
                }
                code = generate204Direct(10_000)
                if (code == 200 || code == 204) { trafficOk = true; break }
                try { Thread.sleep(1000) } catch (_: Exception) { break }
            }
            if (!trafficOk) {
                try {
                    AppLog.append(ctx, "warp",
                        "«${rec.name}»؛ وصل نیست — تونل بالا است ولی ترافیک واقعی رد نمی‌شود (کد $code)؛ تونلِ مرده متوقف شد.",
                        "“${LogLang.enSafe(rec.name, "WARP config")}” not connected — the tunnel is up but no real traffic passes (code $code); the dead tunnel was stopped.")
                } catch (_: Exception) {}
                try { WgDirect.disconnectAndWait(ctx, 2_000) } catch (_: Exception) {}
                try { WarpFree.setActiveId(ctx, "") } catch (_: Exception) {}
                try { WarpFree.setActiveRung(ctx, "") } catch (_: Exception) {}
                try { WarpFree.setVerifiedId(ctx, "") } catch (_: Exception) {}
                return false
            }
            WarpFree.setActiveId(ctx, rec.id)
            WarpFree.setActiveRung(ctx, rec.rung)
            WarpFree.setVerifiedId(ctx, rec.id)
            // v1.7 (audit): the WG rung has no service, so its
            // own verdict opens the session row itself — the
            // TUN rungs' rows open at service start, and this
            // rung never had one. Without it the liveEngine
            // WARP mapping above shows a connected box with no
            // row behind it, and the exit country stays "—".
            // Section "warp": the TUN WARP path's row — same
            // byte source (UID counters) and same close path
            // (disconnectNow ends "warp" below). The exit stamp
            // runs right after the row opens (it no-ops with
            // no open row, and the tunnel probe only adds the
            // IP — the country comes from the egress geo).
            try { SessionHistory.begin(ctx, "warp", rec.name, "wireguard", rec.gatewayIp) } catch (_: Exception) {}
            try { QuickConnect.stampExitFromTunnel(ctx) } catch (_: Exception) {}
            // The WG rung has no service, so its own
            // verdict records the box row — exactly like
            // the page's WG branch. Ping FIRST, then the
            // row (diagnosis §7): a direct ping through
            // the live tunnel, best of 3, recorded WITH
            // the proven row when >= 0 — without it the
            // box shows "—" for WARP, because recordProven
            // without a ping clears the stored one. The
            // TUN rungs' ping is handled service-side.
            val wgPing = try { measurePingDirect() } catch (_: Exception) { -1L }
            try {
                if (wgPing >= 0) QuickConnect.recordProven(ctx, QuickConnect.M_WARP, rec.name, wgPing)
                else QuickConnect.recordProven(ctx, QuickConnect.M_WARP, rec.name)
            } catch (_: Exception) {}
            try {
                AppLog.append(ctx, "warp",
                    "[✓] «${rec.name}» وصل شد؛ ترافیک واقعی رد شد.",
                    "[✓] “${LogLang.enSafe(rec.name, "WARP config")}” connected; real traffic passed.")
            } catch (_: Exception) {}
            return true
        }


    /** Stop a half-built TUN attempt: the service session,
     *  the aether session, the WARP stamps. Shared by the
     *  failed-verify path and the cancel path (v1.3). */
    private fun stopWarpTunAttempt(ctx: Context, isSessionRung: Boolean) {
        try {
            val stop = Intent(ctx, VpnClientService::class.java).apply {
                action = "STOP"; putExtra("stop_gen", VpnClientService.sessionGen)
            }
            ctx.startService(stop)
        } catch (_: Exception) {}
        try { VpnClientService.isRunning = false } catch (_: Exception) {}
        if (isSessionRung) try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
        try { WarpFree.setActiveId(ctx, "") } catch (_: Exception) {}
        try { WarpFree.setActiveRung(ctx, "") } catch (_: Exception) {}
        try { WarpFree.setVerifiedId(ctx, "") } catch (_: Exception) {}
    }

    /** v1.8 — one TUN attempt's outcome: connected or hard
     *  failure.
     *
     *  v1.20 (4t4i log): the third outcome — verified-but-
     *  SLOW (the judge's verdict, with the measured speed
     *  for the settle-for-slow pick) — is DELETED. A
     *  traffic-verified tunnel is Ok however slow it is;
     *  slowness is measured afterwards, detached, and never
     *  changes the outcome. */
    sealed class TunResult {
        object Ok : TunResult()
        object Failed : TunResult()
    }

    /** v1.8 — one TUN WARP connect (Freeport items 1+2,
     *  reconciled with the no-slower-connect constraint):
     *  the fast path is EXACTLY as before on the happy path
     *  (same record, same attempt order, same budgets).
     *
     *  v1.20 (4t4i log): the judge-gated rotation and the
     *  settle-for-slow reconnect are DELETED. The judge
     *  killed every working tunnel on the user's network
     *  (all below the 300 KB/s floor; steady state 66–90
     *  KB/s) and the rotation that followed almost always
     *  failed — so a proven tunnel is never rotated for
     *  being slow any more. What remains: one TUN attempt
     *  (which may hunt to the next gateway while the
     *  session never came up — no live tunnel exists then),
     *  then ONE rung fallback on a hard session failure
     *  (BUG-16). A hard failure (no session at all) still
     *  fails at once, exactly as before. Instant cancel
     *  (v1.3) is checked at the top of every loop. The
     *  session-start replacements draw from ONE budget of
     *  MAX_WARP_REPLACEMENTS (3): a connect never burns
     *  more than 3 extra gateways in total. */
    private fun connectWarpHeadlessTun(ctx: Context, rec: WarpFree.WarpRecord): Boolean {
        // v1.9 fix (SBSt): a new connect starts with a clean
        // 400-refusal set — refusals are skipped only for the
        // rest of THIS connect (AetherBridge records them as
        // the session attempts fail with 400).
        try { AetherBridge.clearRefusedMasque() } catch (_: Exception) {}
        // v1.44 (bug 2): the pre-connect scan starts now — the
        // watchdog's 120 s starts when it finishes.
        warpPreConnectScanDone = false
        val budget = FreeportPure.RotationBudget(WarpFree.MAX_WARP_REPLACEMENTS)
        // v1.32: the per-network dial (gateway + SNI + transport) — the
        // network's remembered pair is dialled directly (no scan); a
        // network with no pair gets the SNI scan first (log TJsa: the
        // "mci" pair was replayed on "wifi" and refused with 400).
        var netEpochAtStart = WarpDial.netEpoch
        var dialPrep = try { WarpDial.prepareForConnect(ctx, rec) { cancelled } } catch (_: Throwable) { null }
        var dialScanRan = dialPrep?.source == "scan" || dialPrep == null
        var netRestarts = 0
        // v1.17 item 6(a): the FIRST gateway is the speed scan's
        // winner (recorded speed + fresh latency); the record
        // gateway stays the fallback. The scan runs once per
        // connect, before any session is raised.
        val firstGw = dialPrep?.gw ?: try {
            pickFastestGateway(ctx, rec.gatewayIp) { line ->
                try { AppLog.append(ctx, "warp", line, line) } catch (_: Exception) {}
            }
        } catch (_: Exception) { rec.gatewayIp }
        // v1.44 (bug 2): the pre-connect scan is done (or was
        // skipped — a remembered pair needs no scan). The
        // watchdog's 120 s starts from here; the dial gets its
        // full budget on the FIRST tap, not the scan's leftovers.
        warpPreConnectScanDone = true
        var cur = WarpDialApply.recFor(rec, firstGw, dialPrep?.carrier)
        val tried = mutableSetOf(firstGw)
        // v1.19 (audit BUG-16): one rung fallback on a HARD
        // session failure — the old code retried only the same
        // rung (recs.firstOrNull). Gated on "the session never
        // came up" (not an identity error, not a start refusal):
        // a rung swap cannot fix those, and the shared rotation
        // budget still bounds the whole attempt.
        var rungFallbackTried = false
        // v1.20 (item 6): the rung fallback's GOOL wait cap —
        // set when the fallback switches to GOOL, passed to
        // the next TunOnce call (one inner-WG validation, then
        // fail fast — a dead GOOL fallback never eats ~46 s
        // of the connect budget).
        var goolWaitCapMs: Long? = null
        // v1.43 (B6): the remembered pair is re-dialled once (not dropped)
        // when the failure followed our own teardown within 3 s.
        var ownTeardownRetryUsed = false
        while (true) {
            if (cancelled) return false
            val attemptStartMs = System.currentTimeMillis()
            when (connectWarpHeadlessTunOnce(ctx, cur, budget, excludeGateways = tried, goolWaitCapMs = goolWaitCapMs, netEpochAtStart = netEpochAtStart)) {
                TunResult.Ok -> {
                    // v1.32: the working pair is THIS network's from now on.
                    try {
                        val okGw = try { AetherBridge.lastSessionGateway } catch (_: Exception) { null } ?: cur.gatewayIp
                        val key = dialPrep?.key ?: NetworkProfile.currentKey(ctx)
                        WarpDial.remember(ctx, key, okGw, AetherCli.dialSni, cur.alpn, "connected, real traffic")
                    } catch (_: Exception) {}
                    // v1.17 item 6(a): persist the session's final
                    // gateway on the record when it differs from
                    // the record's (TunOnce saves only its own
                    // internal rotations; the scan winner is its
                    // input, so a no-rotation success would
                    // otherwise leave the record on the old
                    // gateway). Idempotent when TunOnce already
                    // saved the same final gateway.
                    val finalGw = try { AetherBridge.lastSessionGateway } catch (_: Exception) { null } ?: cur.gatewayIp
                    if (finalGw != rec.gatewayIp) {
                        try { WarpFree.updateRecord(ctx, cur.copy(gatewayIp = finalGw)) } catch (_: Exception) {}
                    }
                    return true
                }
                TunResult.Failed -> {
                    if (cancelled) return false
                    val identityError = try { AetherBridge.lastIdentityError } catch (_: Exception) { null }
                    val refused = try {
                        AetherBridge.lastSessionStartRefused
                    } catch (_: Exception) { false }
                    // v1.32: the network changed mid-connect — restart the
                    // dial on the NEW network's pair (or scan it), never
                    // finish on the old network's (log TJsa L285–L305).
                    if (WarpDial.netEpoch != netEpochAtStart && netRestarts < 1 && identityError == null) {
                        netRestarts++
                        netEpochAtStart = WarpDial.netEpoch
                        try { AetherBridge.clearRefusedMasque() } catch (_: Exception) {}
                        dialPrep = try { WarpDial.prepareForConnect(ctx, rec) { cancelled } } catch (_: Throwable) { null }
                        dialScanRan = dialPrep?.source == "scan" || dialPrep == null
                        val gw2 = dialPrep?.gw ?: rec.gatewayIp
                        tried.clear(); tried += gw2
                        cur = WarpDialApply.recFor(rec, gw2, dialPrep?.carrier)
                        continue
                    }
                    // v1.32: a remembered pair that no longer works is
                    // dropped and THIS network is re-scanned once (SNI +
                    // gateway) before the rung fallback.
                    if (!dialScanRan && identityError == null && !refused && !ownTeardownRetryUsed &&
                        !OwnTeardownPure.mayForgetPair(attemptStartMs, lastOwnTeardownMs)) {
                        // v1.43 (B6): this dial started < 3 s after OUR OWN
                        // teardown — the failure is ours, not the pair's.
                        // Keep the pair, wait for the proven teardown, and
                        // re-dial the same pair once.
                        ownTeardownRetryUsed = true
                        try {
                            AppLog.append(ctx, "warp",
                                "جفت ذخیره‌شده نگه داشته شد — شکست ${attemptStartMs - lastOwnTeardownMs}ms بعد از قطع خودمان بود؛ یک بار دوباره همان جفت.",
                                "Remembered WARP pair KEPT — the failed dial started ${attemptStartMs - lastOwnTeardownMs}ms after our own teardown (< ${OwnTeardownPure.PAIR_KEEP_WINDOW_MS / 1000}s); waiting for the proven teardown and re-dialling the same pair once.")
                        } catch (_: Exception) {}
                        try { stopWarpTunAttempt(ctx, cur.rung == WarpFree.RUNG_AETHER || cur.rung == WarpFree.RUNG_GOOL) } catch (_: Exception) {}
                        waitOwnTeardown(ctx, "WARP re-dial after own teardown")
                        if (cancelled) return false
                        try { AetherBridge.clearRefusedMasque() } catch (_: Exception) {}
                        continue
                    }
                    if (!dialScanRan && identityError == null && !refused) {
                        dialScanRan = true
                        val key = dialPrep?.key ?: NetworkProfile.currentKey(ctx)
                        try { WarpDial.forget(ctx, key, "the remembered pair failed") } catch (_: Exception) {}
                        // v1.44 (Issue 2): the old code waited here
                        // only for isAnyVpnOn (<= 4 s) — never for the
                        // aether CLI process or the session-start
                        // claim — so the rescan ran while OUR OWN
                        // attempt was still up: scan() refused with
                        // "SNI scan skipped: a VPN is up" (or every
                        // realTest refused with "a session start is
                        // in flight") and the rescan returned null —
                        // tap 1 failed. Tap 2 worked because the pair
                        // was already forgotten, so the scan ran FIRST,
                        // with nothing up and nothing in flight. Tap 1
                        // takes the tap-2 path now: wait for the PROVEN
                        // teardown first.
                        try { stopWarpTunAttempt(ctx, cur.rung == WarpFree.RUNG_AETHER || cur.rung == WarpFree.RUNG_GOOL) } catch (_: Exception) {}
                        waitOwnTeardown(ctx, "WARP rescan after forgotten pair")
                        if (cancelled) return false
                        var again = try { WarpDial.prepareForConnect(ctx, rec) { cancelled } } catch (_: Throwable) { null }
                        if (cancelled) return false
                        if (again == null) {
                            // v1.44: ONE retry after a second proven
                            // teardown, only when the first rescan came
                            // back empty while something was still up
                            // or in flight (WarpRescanRetryPure) — a
                            // clean empty scan is NOT retried (the
                            // network really has no pair then).
                            val retry = WarpRescanRetryPure.shouldRetryRescan(
                                WarpDial.lastScanSkipped,
                                try { AetherBridge.isSessionStartInFlight() } catch (_: Exception) { false },
                                try { AetherBridge.cliProcessAlive } catch (_: Exception) { false },
                                try { WarpIdentity.isAnyVpnOn(ctx) } catch (_: Exception) { false },
                                0)
                            if (retry) {
                                try {
                                    AppLog.append(ctx, "warp",
                                        "اسکن دوبارهٔ وارپ: اسکن اول خالی برگشت درحالی‌که جلسهٔ خودمان هنوز بالا بود — منتظر توقف اثبات‌شده و یک بار دیگر اسکن می‌کنیم (مسیر ضربهٔ دوم، در ضربهٔ اول).",
                                        WarpRescanRetryPure.retryLogLine())
                                } catch (_: Exception) {}
                                waitOwnTeardown(ctx, "WARP rescan retry after forgotten pair")
                                if (cancelled) return false
                                again = try { WarpDial.prepareForConnect(ctx, rec) { cancelled } } catch (_: Throwable) { null }
                                if (cancelled) return false
                            }
                        }
                        if (again != null) {
                            dialPrep = again
                            try { AetherBridge.clearRefusedMasque() } catch (_: Exception) {}
                            tried += again.gw
                            cur = WarpDialApply.recFor(rec, again.gw, again.carrier)
                            continue
                        }
                    }
                    // v1.43 (B7): the H2 / H3 (Xray MASQUE) rungs get a
                    // fallback too (to the AETHER session rung) — the
                    // log-SEQb H2 record gave up after one attempt.
                    if (!rungFallbackTried && identityError == null && !refused &&
                        WarpRescanPure.rungFallback(cur.rung) != null) {
                        rungFallbackTried = true
                        val alt = WarpRescanPure.rungFallback(cur.rung) ?: WarpFree.RUNG_AETHER
                        // v1.20 (item 5a): the fallback must not
                        // re-enter with a gateway this connect
                        // already saw refuse (400 / TLS) — the
                        // 4t4i log's GOOL fallback re-dialled
                        // 204.2 as its primary right after its
                        // TLS refusal, because the primary is
                        // never filtered by the refusal set.
                        var gw = cur.gatewayIp
                        val refusedNow = try { AetherBridge.refusedMasqueIps() } catch (_: Exception) { emptySet<String>() }
                        if (gw.trim() in refusedNow) {
                            val next = nextJudgeCandidate(ctx, tried)
                            if (next != null) { tried += next; gw = next }
                        }
                        // v1.20 (item 6): a GOOL fallback gets
                        // one inner-WG validation, then fails
                        // fast (GOOL_FALLBACK_WAIT_MS = 20 s).
                        if (alt == WarpFree.RUNG_GOOL) goolWaitCapMs = AetherRungPlan.GOOL_FALLBACK_WAIT_MS
                        try {
                            AppLog.append(ctx, "warp",
                                "جلسهٔ ${cur.rung} بالا نیامد — یک بار با روش دیگر ($alt) تلاش می‌شود.",
                                "The ${cur.rung} session never came up — one fallback try with the other rung ($alt).")
                        } catch (_: Exception) {}
                        cur = cur.copy(rung = alt, gatewayIp = gw)
                        continue
                    }
                    return false
                }
            }
        }
    }

    /**
     * v1.17 item 6(a) — the WARP pre-connect speed scan, shared by
     * the plain-WARP path (connectWarpHeadlessTun) and the chain's
     * WARP leg (PsiphonConnect.raiseWarpLeg). Candidates = the
     * record gateway + the per-network clean list ordered by
     * RECORDED speed (WarpSpeedMemory.ranked) + the seeds, deduped,
     * capped at 6 (WarpGatewayScanPure.orderCandidates); healthy +
     * latency via SharedScanner.tcpSweep with quickScanForConnect's
     * exact parameters (port 443, 1200 ms, maxOpen 5, 20 s budget,
     * 32 concurrency) over exactly that candidate list. The winner
     * is the first healthy candidate in ranked order
     * (WarpGatewayScanPure.pickWinner); when nothing is healthy the
     * record gateway is returned — a scan NEVER fails a connect.
     * The scan line logs the healthy count, the winner, its recorded
     * speed (KB/s, -1 when unmeasured) and its fresh latency.
     * What "speed" means: recorded session speeds + fresh latency,
     * NOT a per-gateway live throughput probe — the live 256 KiB
     * judge measures AFTER the tunnel is up, detached, and never
     * rotates a slow gateway (v1.20).
     */
    /** v1.25 (item 10) — the scan-winner memo: pickFastestGateway's
     *  sweep ran on EVERY repeat connect even though the winner
     *  rarely changes within minutes. The winner is memoised
     *  briefly ([SCAN_MEMO_TTL_MS], keyed by network): a repeat
     *  connect inside the window reuses it without sweeping.
     *  Process-lifetime only (never persisted); a TLS-refused
     *  winner is never served from the memo. */
    @Volatile private var scanMemoWinner: String = ""
    @Volatile private var scanMemoNetworkKey: String = ""
    @Volatile private var scanMemoAtMs: Long = 0L
    private const val SCAN_MEMO_TTL_MS = 120_000L
    // v1.44 (bug 2): the pre-connect scan's completion signal
    // for the direct-WARP watchdog — the 120 s countdown starts
    // when the scan finishes, not when the connect starts.
    // Reset at the start of every connectWarpHeadlessTun, set
    // right after the first-gateway pick (scan or remembered
    // pair). Read only by the Engine.WARP watchdog.
    @Volatile private var warpPreConnectScanDone = false

    // ---------- v1.26 (item 2): manual WARP endpoint rescan ----------
    // The reload icon on the WARP row of the home method dialog
    // re-scans endpoint IPs for the user's EXISTING WARP identity
    // (no new registration): the same TCP sweep + stability
    // re-check the background scanner uses (SharedScanner.tcpSweep
    // / stabilityRecheck / ScanSort), over the WARP gateway pool
    // only (the network's clean list + WarpFree.GATEWAYS + the
    // MASQUE /24 samples — never the general Cloudflare CDN
    // ranges, which are not WARP endpoints). The winner is
    // persisted per network (6 h) and pickFastestGateway dials it
    // first on the next connect; the dial's own failure rotation
    // is unchanged (a dead winner is replaced like any gateway).
    private const val RESCAN_PREFS = "warp_rescan"
    private const val RESCAN_TTL_MS = 6 * 60 * 60 * 1000L
    private val rescanRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    data class WarpRescanResult(
        val winner: String?,
        val latencyMs: Int,
        val healthy: Int,
        val tried: Int,
        /** "connected" / "no-warp" / "running" when refused, else null. */
        val refused: String? = null,
    )

    fun isWarpRescanRunning(): Boolean = rescanRunning.get()

    /** The rescan winner for [networkKey] when still fresh, else null. */
    fun rescanPreferredGateway(ctx: Context, networkKey: String): String? = try {
        val p = ctx.getSharedPreferences(RESCAN_PREFS, Context.MODE_PRIVATE)
        val ip = p.getString("winner", "")?.trim().orEmpty()
        val key = p.getString("network", "") ?: ""
        val at = p.getLong("at", 0L)
        if (ip.isNotEmpty() && key == networkKey && networkKey.isNotBlank() &&
            System.currentTimeMillis() - at in 0..RESCAN_TTL_MS) ip else null
    } catch (_: Exception) { null }

    /** Runs the rescan on a background thread; [onDone] is called
     *  on that thread (the caller posts to the UI). Never throws. */
    fun rescanWarpGateways(ctx: Context, onDone: (WarpRescanResult) -> Unit) {
        val appCtx = ctx.applicationContext
        if (isConnected(appCtx)) { onDone(WarpRescanResult(null, 0, 0, 0, "connected")); return }
        // v1.29 (item 4): no scan while ANY VPN (another app's too) is active.
        if (try { VpnDetect.isAnyVpnActive(appCtx) } catch (_: Throwable) { false }) {
            onDone(WarpRescanResult(null, 0, 0, 0, "vpn")); return
        }
        val hasWarp = try { WarpFree.loadAll(appCtx).isNotEmpty() } catch (_: Exception) { false }
        if (!hasWarp) { onDone(WarpRescanResult(null, 0, 0, 0, "no-warp")); return }
        if (!rescanRunning.compareAndSet(false, true)) { onDone(WarpRescanResult(null, 0, 0, 0, "running")); return }
        Thread({
            var result = WarpRescanResult(null, 0, 0, 0)
            try {
                val key = try { NetworkProfile.currentKey(appCtx) } catch (_: Exception) { "" }
                val saved = try { NetworkProfile.warpCleanList(appCtx, key) } catch (_: Exception) { emptyList() }
                val refused = try { WarpSpeedMemory.tlsRefusedIps(appCtx) } catch (_: Exception) { emptySet<String>() }
                val pool = LinkedHashSet<String>()
                for (ip in saved) pool += ip.trim()
                pool += WarpFree.GATEWAYS
                for (cidr in AetherRungPlan.MASQUE_CIDRS_V4) {
                    val prefix = cidr.substringBefore("/").substringBeforeLast(".")
                    for (off in SharedScanner.MASQUE_SAMPLE_OFFSETS) pool += "$prefix.$off"
                }
                val candidates = pool.map { it.trim() }
                    .filter { it.isNotEmpty() && !it.contains(':') && it !in refused }
                try { AppLog.append(appCtx, "warp",
                    "اسکن دستی آی‌پی وارپ شروع شد: ${candidates.size} کاندید (شبکهٔ «$key»).",
                    "Manual WARP endpoint rescan started: ${candidates.size} candidates (network \u201c$key\u201d).") } catch (_: Exception) {}
                val responders = SharedScanner.tcpSweep(candidates, port = 443, timeoutMs = 1200,
                    maxOpen = 12, budgetMs = 20_000, concurrency = 32)
                val stable = if (responders.isEmpty()) emptyList() else
                    SharedScanner.stabilityRecheck(responders.map { it.ip }, rounds = 3, timeoutMs = 1200, concurrency = 12)
                val ranked = SharedScanner.ScanSort.topByLatency(stable, 10)
                // v1.29 (item 4): a VPN came up during the sweep — the
                // latencies measured the tunnel; save nothing.
                if (try { VpnDetect.isAnyVpnActive(appCtx) } catch (_: Throwable) { false }) {
                    try { AppLog.append(appCtx, "warp",
                        "اسکن دستی آی‌پی وارپ متوقف شد: یک VPN روشن شد — نتیجه ذخیره نشد.",
                        "Manual WARP endpoint rescan aborted: a VPN came up — nothing saved.") } catch (_: Exception) {}
                    result = WarpRescanResult(null, 0, 0, candidates.size, "vpn-aborted")
                    rescanRunning.set(false)
                    try { onDone(result) } catch (_: Exception) {}
                    return@Thread
                }
                val best = ranked.firstOrNull()
                if (best != null) {
                    // v1.44 (bug 7): the rescan winner BECOMES the
                    // remembered pair. The next tap's
                    // prepareForConnect dials the REMEMBERED pair
                    // directly — a winner saved only in RESCAN_PREFS
                    // was ignored whenever a pair was remembered
                    // (the normal case): pickFastestGateway's
                    // rescan branch runs only when dialPrep is
                    // null. The SNI/carrier stay the remembered
                    // pair's (the rescan tests gateway IPs only);
                    // a winner that fails on the next tap is
                    // forgotten by the normal forget+rescan path.
                    // The RESCAN_PREFS write below stays as the
                    // backstop for a network with no pair yet.
                    try {
                        val old = WarpDial.remembered(appCtx, key)
                        WarpDial.remember(appCtx, key, best.ip,
                            old?.sni ?: AetherCli.dialSni, old?.carrier ?: "h2",
                            "manual WARP rescan (fastest ${best.avgLatencyMs?.toInt() ?: 0}ms)")
                    } catch (_: Exception) {}
                    appCtx.getSharedPreferences(RESCAN_PREFS, Context.MODE_PRIVATE).edit()
                        .putString("winner", best.ip).putString("network", key)
                        .putLong("at", System.currentTimeMillis()).apply()
                    // The ranked responders lead the network's clean
                    // list too (fastest first), so the dial's
                    // replacement loop draws from them as well.
                    try {
                        val merged = (ranked.map { it.ip } + saved).distinct()
                        NetworkProfile.saveWarpCleanList(appCtx, key, merged)
                    } catch (_: Exception) {}
                    // The 120 s memo must not shadow the new winner.
                    scanMemoWinner = ""
                    scanMemoAtMs = 0L
                }
                result = WarpRescanResult(best?.ip, best?.avgLatencyMs?.toInt() ?: 0, ranked.size, candidates.size)
                try { AppLog.append(appCtx, "warp",
                    "اسکن دستی آی‌پی وارپ: ${ranked.size} آی‌پی پایدار از ${candidates.size}؛ سریع‌ترین: ${best?.ip ?: "—"} (${best?.avgLatencyMs?.toInt() ?: 0}ms).",
                    "Manual WARP endpoint rescan: ${ranked.size} stable of ${candidates.size}; fastest ${best?.ip ?: "—"} (${best?.avgLatencyMs?.toInt() ?: 0}ms).") } catch (_: Exception) {}
            } catch (_: Throwable) {
            } finally {
                rescanRunning.set(false)
            }
            try { onDone(result) } catch (_: Exception) {}
        }, "warp-rescan").apply { isDaemon = true; start() }
    }

    fun pickFastestGateway(ctx: Context, recordGateway: String, log: (String) -> Unit): String {
        // v1.19 (audit BUG-06a): a cancel tap during the scan
        // returns the record gateway at once — no sweep.
        if (cancelled) return recordGateway
        // v1.26 (item 2): a manual rescan winner (reload icon on
        // the WARP row) on THIS network leads — dialled directly.
        try {
            val nk = NetworkProfile.currentKey(ctx)
            val pref = rescanPreferredGateway(ctx, nk)
            val refusedNow = try { WarpSpeedMemory.tlsRefusedIps(ctx) } catch (_: Exception) { emptySet<String>() }
            if (pref != null && pref !in refusedNow) {
                try { log("WARP speed scan: skipped — manual rescan winner $pref (network $nk); dialling it first") } catch (_: Exception) {}
                // One-shot: once dialled, the normal path takes over
                // (a session that comes up persists its gateway on
                // the record; a dead winner is rotated out by the
                // dial loop and never forced again).
                try { ctx.getSharedPreferences(RESCAN_PREFS, Context.MODE_PRIVATE).edit().clear().apply() } catch (_: Exception) {}
                return pref
            }
        } catch (_: Exception) {}
        // v1.25 (item 10) — skip the pre-connect gateway scan on
        // repeat. TWO short-circuits, both logged, neither of
        // which can fail a connect (the scan never failed one —
        // it falls back to the record gateway):
        //  (a) MEMO: a scan winner from < 120 s ago on the SAME
        //      network is reused without sweeping. A TLS-refused
        //      winner is never served from the memo.
        //  (b) FRESH SAMPLE: the record gateway IS the last
        //      session's gateway (TunOnce persists the session's
        //      final gateway on the record) and it has a fresh
        //      WarpSpeedMemory sample (<= 7-day TTL) — it already
        //      proved itself, so dial it directly, FreeNet-style.
        //      NOT skipped when a warm session sits on a
        //      DIFFERENT gateway (the sweep would have led with
        //      it) or the record gateway is TLS-refused. The scan
        //      still runs on any dial failure (the 45 s /
        //      3-replacement loop + rung fallback are untouched).
        val networkKey = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "" }
        val tlsRefusedEarly = try { WarpSpeedMemory.tlsRefusedIps(ctx) } catch (_: Exception) { emptySet<String>() }
        if (scanMemoWinner.isNotBlank() && networkKey.isNotBlank() &&
            scanMemoNetworkKey == networkKey &&
            System.currentTimeMillis() - scanMemoAtMs < SCAN_MEMO_TTL_MS &&
            scanMemoWinner.trim() !in tlsRefusedEarly) {
            try { log("WARP speed scan: skipped — memoised winner ${scanMemoWinner} (${(System.currentTimeMillis() - scanMemoAtMs) / 1000}s old, same network)") } catch (_: Exception) {}
            return scanMemoWinner
        }
        val recordSpeed = try { WarpSpeedMemory.speedFor(ctx, recordGateway) } catch (_: Exception) { -1.0 }
        val warmGwEarly = try { AetherBridge.peekWarmGateway() } catch (_: Exception) { null }
        if (recordSpeed > 0 && recordGateway.trim() !in tlsRefusedEarly &&
            (warmGwEarly == null || warmGwEarly == recordGateway)) {
            try { log("WARP speed scan: skipped — record gateway $recordGateway has a fresh sample (${recordSpeed.toInt()} KB/s, <= 7-day TTL); dialling it directly") } catch (_: Exception) {}
            scanMemoWinner = recordGateway
            scanMemoNetworkKey = networkKey
            scanMemoAtMs = System.currentTimeMillis()
            return recordGateway
        }
        val cleanList = try { WarpFree.loadCleanList(ctx) } catch (_: Exception) { emptyList() }
        val ranked = try { WarpSpeedMemory.ranked(ctx, cleanList, emptySet()) } catch (_: Exception) { emptyList() }
        // v1.19 (audit BUG-13/S-03): the fresh warm-session
        // gateway leads (it already proved healthy); the record
        // gateway is the fallback, not the leader.
        // v1.19 (audit BUG-37): IPv6 seeds are excluded — the
        // CLI dials -4 and could never use them.
        val warmGw = try { AetherBridge.peekWarmGateway() } catch (_: Exception) { null }
        val seeds = WarpFree.GATEWAYS.filter { !it.contains(':') }
        val candidates = WarpGatewayScanPure.orderCandidates(
            recordGateway, ranked, seeds, warmGateway = warmGw)
        // v1.20 (item 5): persistently TLS-refused gateways
        // (204.2 in the 4t4i log) are never scan candidates —
        // they answer TCP (so the sweep calls them healthy)
        // but refuse every MASQUE dial. The record gateway
        // stays the fallback when nothing else is healthy
        // (the TunOnce primary guard swaps a refused primary
        // for a clean one when one exists).
        val tlsRefused = try { WarpSpeedMemory.tlsRefusedIps(ctx) } catch (_: Exception) { emptySet<String>() }
        val pickCandidates = candidates.filter { it.trim() !in tlsRefused }
        val healthy = try {
            SharedScanner.tcpSweep(pickCandidates, port = 443, timeoutMs = 1200, maxOpen = 5,
                budgetMs = WarpGatewayScanPure.SCAN_BUDGET_MS, concurrency = 32,
                isCancelled = { cancelled })
        } catch (_: Exception) { emptyList() }
        val winner = WarpGatewayScanPure.pickWinner(healthy.map { it.ip }, pickCandidates, recordGateway)
        // v1.25 (item 10): memoise the sweep winner (see above).
        scanMemoWinner = winner
        scanMemoNetworkKey = networkKey
        scanMemoAtMs = System.currentTimeMillis()
        val speedKbps = try { WarpSpeedMemory.speedFor(ctx, winner) } catch (_: Exception) { -1.0 }
        val latencyMs = healthy.firstOrNull { it.ip == winner }?.latencyMs
        try {
            log("WARP speed scan: ${healthy.size} of ${pickCandidates.size} gateways healthy; fastest $winner" +
                (if (speedKbps > 0) " (recorded ${speedKbps.toInt()} KB/s)" else " (unmeasured)") +
                (if (latencyMs != null) ", ${latencyMs}ms" else ""))
        } catch (_: Exception) {}
        return winner
    }

    /** The next gateway for a fallback re-entry — delegated to
     *  [WarpFree.nextRankedGateway] (v1.14: THE single gateway
     *  selector — the chain's WARP leg uses the same one, so a
     *  gateway that failed data-plane validation in one path is
     *  never re-offered in the other within the same run).
     *  Speed memory (previously-fast first) over the clean
     *  list, then a fresh quick scan — always excluding the
     *  gateways the session loop already refused (400 /
     *  TLS-refusal: they answered, but refused the session,
     *  so re-dialling them is wasted effort).
     *  v1.20: the name is kept (two test files anchor on it)
     *  but the judge rotation it served is deleted — the only
     *  remaining caller is the rung fallback's refused-primary
     *  replacement. */
    private fun nextJudgeCandidate(ctx: Context, tried: Set<String>): String? =
        WarpFree.nextRankedGateway(ctx, tried)

    /** One TUN attempt (AETHER/GOOL session rungs +
     *  MASQUE H3/H2), headless — the page's
     *  startWarpService direct branches (see
     *  connectWarpHeadless). v1.8: returns a
     *  [TunResult] instead of a Boolean, so the
     *  wrapper can tell a hard failure from a
     *  success. [budget] is the SHARED rotation
     *  budget: the session-start replacements inside
     *  here draw from MAX_WARP_REPLACEMENTS (3).
     *
     *  v1.20 (4t4i log): the judge kill is gone — a
     *  traffic-verified tunnel returns [TunResult.Ok]
     *  right after the green handover, however slow it
     *  measured (the judge runs detached afterwards,
     *  measurement-only — see
     *  [startWarpPostConnectMeasure]). [excludeGateways]
     *  is the wrapper's tried set: the session-start
     *  replacement loop seeds its exclusion with it, so
     *  it never re-dials a gateway this connect already
     *  used (item 7 — the rotation re-dialled 198.2
     *  seconds after killing a working tunnel on it).
     *  [goolWaitCapMs] caps the GOOL SOCKS wait on the
     *  rung fallback only (item 6 — one inner-WG
     *  validation, then fail fast). */
    private fun connectWarpHeadlessTunOnce(
        ctx: Context,
        rec: WarpFree.WarpRecord,
        budget: FreeportPure.RotationBudget,
        excludeGateways: Set<String> = emptySet(),
        goolWaitCapMs: Long? = null,
        // v1.32: the network epoch at the connect's start — a network
        // change mid-attempt ends this attempt at once.
        netEpochAtStart: Int = WarpDial.netEpoch
    ): TunResult {
            // The page's warpConnect guards, headless: a
            // live WG tunnel or another section's Xray
            // session stops first (bounded waits — the
            // box tap only ever lands here when the card
            // reads DISCONNECTED, so this is a race
            // guard, not the normal path).
            try { if (WgDirect.isReallyUp(ctx)) WgDirect.disconnectAndWait(ctx, 2_000) } catch (_: Exception) {}
            try {
                if (VpnClientService.isRunning) {
                    val stop = Intent(ctx, VpnClientService::class.java).apply {
                        action = "STOP"; putExtra("stop_gen", VpnClientService.sessionGen)
                    }
                    ctx.startService(stop)
                    val deadline = System.currentTimeMillis() + 5_000
                    while (VpnClientService.isRunning && System.currentTimeMillis() < deadline) {
                        if (cancelled) return TunResult.Failed
                        try { Thread.sleep(200) } catch (_: Exception) { break }
                    }
                }
            } catch (_: Exception) {}
            // The page's own clear before startWarpService, kept
            // verbatim (nothing in this app reads the flag).
            try {
                ctx.getSharedPreferences("renamer_smart", Context.MODE_PRIVATE)
                    .edit().putBoolean("smart_owns_vpn", false).apply()
            } catch (_: Exception) {}
            try {
                AppLog.append(ctx, "warp",
                    "تلاش اتصال «${rec.name}»؛ ${rec.rungLabel(ctx)}.",
                    "Connect attempt “${LogLang.enSafe(rec.name, "WARP config")}”; ${rec.rungLabelLog()}.")
            } catch (_: Exception) {}
            var useRec = rec
            val isSessionRung = useRec.rung == WarpFree.RUNG_AETHER || useRec.rung == WarpFree.RUNG_GOOL
            val isGool = useRec.rung == WarpFree.RUNG_GOOL
            val aetherBuilt: String? = if (isSessionRung) {
                // Warm attach first (the page's 1.58
                // shortcut): a still-live session for this
                // record answers a generate_204 in ~1–2s
                // instead of a fresh handshake.
                var warmPort = -1
                val warm = try {
                    AetherBridge.takeWarmSession(useRec.gatewayIp, useRec.alpn, useRec.rung)
                } catch (_: Exception) { null }
                if (warm != null) {
                    val warmCode = try {
                        WarpIdentity.generate204ThroughSocks(warm.port, 2000)
                    } catch (_: Exception) { -1 }
                    if (warmCode == 200 || warmCode == 204) warmPort = warm.port
                }
                if (warmPort <= 0) {
                    // Fresh session, with the page's
                    // in-place IP replacement inside a 45s
                    // cap (the headless shape): a
                    // start refused by the single-flight
                    // claim retries the SAME IP after 2s
                    // instead of burning a replacement on
                    // it; an identity failure is never
                    // replaced (the IP is not the problem).
                    val netKey = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "" }
                    val t0 = System.currentTimeMillis()
                    val triedIps = mutableSetOf(useRec.gatewayIp)
                    // v1.20 (item 7): the wrapper's tried set
                    // (gateways this connect already used) +
                    // the refusal sets seed this loop's
                    // exclusion — the 4t4i log's rotation
                    // re-dialled 198.2 seconds after killing a
                    // working tunnel on it, because this loop
                    // only knew its own picks (its triedIps
                    // started from the NEW gateway only).
                    val refusedNow = try { AetherBridge.refusedMasqueIps() } catch (_: Exception) { emptySet<String>() }
                    val tlsRefusedNow = try { WarpSpeedMemory.tlsRefusedIps(ctx) } catch (_: Exception) { emptySet<String>() }
                    triedIps += excludeGateways
                    triedIps += refusedNow
                    triedIps += tlsRefusedNow
                    // v1.20 (items 5a+7): never START on a
                    // gateway this connect already saw refuse
                    // (400 / TLS) or persistently TLS-refused
                    // — the primary is never filtered by the
                    // refusal sets, so a refused primary would
                    // be dialled once before the loop ever
                    // picks a replacement (the 4t4i GOOL
                    // fallback re-dialled 204.2 as its primary
                    // right after its TLS refusal). No clean
                    // alternative means the attempt fails fast
                    // instead of burning a dial on a gateway
                    // that will refuse again.
                    if (useRec.gatewayIp.trim() in refusedNow || useRec.gatewayIp.trim() in tlsRefusedNow) {
                        val altGw = try { NetworkProfile.nextWarpCleanIp(ctx, netKey, triedIps) }
                            catch (_: Exception) { null }
                            ?: try { SharedScanner.quickScanForConnect(ctx, netKey, triedIps).firstOrNull() }
                            catch (_: Exception) { null }
                        if (altGw == null) return TunResult.Failed
                        triedIps += altGw
                        useRec = useRec.copy(gatewayIp = altGw)
                    }
                    var replacements = 0
                    var sessionOk = false
                    while (!sessionOk) {
                        // v1.3 (instant cancel): the loop-top
                        // check aborts the 45 s replacement hunt
                        // at once; the check after the attempt
                        // stops a session that came up AFTER the
                        // tap from ever reaching the service.
                        if (cancelled || WarpDial.netEpoch != netEpochAtStart) {
                            try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
                            return TunResult.Failed
                        }
                        val carrier = if (replacements == 0) useRec.alpn
                            else try { NetworkProfile.winnerCarrier(ctx, netKey).ifBlank { useRec.alpn } } catch (_: Exception) { useRec.alpn }
                        val ok = try {
                            AetherBridge.startSessionTunnel(ctx, useRec.gatewayIp, { line ->
                                try { AppLog.append(ctx, "warp", line, line) } catch (_: Exception) {}
                            }, preferCarrier = carrier,
                                rung = useRec.rung,
                                // v1.12 (worker-B fold-in, jhS4): the GOOL
                                // inner WG dials the OUTER gateway's IP
                                // on :2408 — the registered endpoint
                                // (162.159.143.174:2408) never handshakes
                                // in any device log since 2026-11-20.
                                // The identity is the shared gool one
                                // (loaded by loadWarpIdentities); the
                                // gateway is the record's CURRENT one
                                // (useRec — the replacement loop may
                                // have rotated it).
                                goolPeer = if (isGool) WarpFree.goolInnerPeerForGateway(WarpFree.goolIdentity, useRec.gatewayIp) else null,
                                maxAttempts = if (replacements == 0) 2 else 1,
                                // v1.20 (item 6): the rung
                                // fallback caps the GOOL wait at
                                // one inner-WG validation (20 s);
                                // every other start keeps 45 s.
                                goolWaitMs = goolWaitCapMs ?: AetherRungPlan.GOOL_SESSION_WAIT_MS)
                        } catch (_: Exception) { false }
                        if (cancelled) {
                            try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
                            return TunResult.Failed
                        }
                        if (ok) { sessionOk = true; break }
                        if (AetherBridge.lastSessionStartRefused && AetherBridge.lastSessionStartRefusedIp == useRec.gatewayIp) {
                            if (System.currentTimeMillis() - t0 > 45_000) break
                            try { Thread.sleep(2000) } catch (_: Exception) { break }
                            continue
                        }
                        if (AetherBridge.lastIdentityError != null) break
                        if (!budget.tryConsume()) break
                        if (System.currentTimeMillis() - t0 > 45_000) break
                        val next = try { NetworkProfile.nextWarpCleanIp(ctx, netKey, triedIps) }
                            catch (_: Exception) { null }
                            ?: try { SharedScanner.quickScanForConnect(ctx, netKey, triedIps).firstOrNull() }
                            catch (_: Exception) { null }
                        if (next == null) break
                        triedIps += next
                        // v1.9 fix (SBSt): a gateway this connect
                        // already saw refuse MASQUE (400) is not
                        // retried — skip it WITHOUT consuming a
                        // replacement (the next pick excludes
                        // triedIps, so this terminates).
                        if (next.trim() in try { AetherBridge.refusedMasqueIps() } catch (_: Exception) { emptySet<String>() }) continue
                        replacements++
                        useRec = useRec.copy(gatewayIp = next)
                    }
                    if (!sessionOk) {
                        val why = AetherBridge.lastSessionError
                            ?: AetherBridge.lastTunnelError ?: AetherBridge.lastIdentityError
                            ?: "the aether tunnel did not come up"
                        val whyEn = AetherBridge.lastSessionErrorEn
                            ?: AetherBridge.lastTunnelError ?: AetherBridge.lastIdentityErrorEn
                            ?: "the aether tunnel did not come up"
                        try {
                            AppLog.append(ctx, "warp",
                                "«${useRec.name}» وصل نشد: $why.",
                                "“${LogLang.enSafe(useRec.name, "WARP config")}” did not connect: $whyEn.")
                        } catch (_: Exception) {}
                        return TunResult.Failed
                    }
                    // The session loop may have hunted to a
                    // different gateway — save it on the
                    // record, like the page does.
                    val finalGw = AetherBridge.lastSessionGateway ?: useRec.gatewayIp
                    useRec = useRec.copy(gatewayIp = finalGw, buildNetwork = netKey)
                    if (finalGw != rec.gatewayIp || netKey != rec.buildNetwork) {
                        try { WarpFree.updateRecord(ctx, useRec) } catch (_: Exception) {}
                    }
                }
                try {
                    // v1.15 (nSzd): the WARP core's own local SOCKS
                    // inbound binds 10809 (warpLocalSocksPort) —
                    // NEVER Psiphon's 10808, or the core fails
                    // "failed to listen TCP on 10808" and dies.
                    VpnConfigBuilder.buildAetherTun(ctx,
                        socksPort = if (warmPort > 0) warmPort else AetherBridge.SESSION_SOCKS_PORT,
                        inboundSocksPort = VpnConfigBuilder.warpLocalSocksPort(ctx))
                } catch (_: Exception) { null }
            } else null
            val link = try { useRec.link() } catch (_: Exception) { "" }
            val built = aetherBuilt ?: try { VpnConfigBuilder.build(ctx, link, socksPortOverride = VpnConfigBuilder.warpLocalSocksPort(ctx)) } catch (_: Exception) { null }
            if (built == null) {
                if (isSessionRung) try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
                try {
                    AppLog.append(ctx, "warp",
                        "«${useRec.name}» وصل نشد: ساخت کانفیگ ناموفق بود.",
                        "“${LogLang.enSafe(useRec.name, "WARP config")}” did not connect: config build failed.")
                } catch (_: Exception) {}
                return TunResult.Failed
            }
            if (!CoreInit.init(ctx.applicationContext)) {
                if (isSessionRung) try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
                try {
                    AppLog.append(ctx, "warp",
                        "«${useRec.name}» وصل نشد: هسته Xray راه‌اندازی نشد.",
                        "“${LogLang.enSafe(useRec.name, "WARP config")}” did not connect: the Xray core failed to start.")
                } catch (_: Exception) {}
                return TunResult.Failed
            }
            val intent = Intent(ctx, VpnClientService::class.java).apply {
                putExtra("config", built)
                putExtra("name", useRec.name)
                putExtra("link", link)
                putExtra("session_tag", "warp")
            }
            VpnClientService.emergencyConfig = null
            try {
                ctx.startService(intent)
            } catch (e: Exception) {
                if (isSessionRung) try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
                try {
                    AppLog.append(ctx, "warp",
                        "«${useRec.name}» وصل نشد: ${e.message ?: ""}.",
                        "“${LogLang.enSafe(useRec.name, "WARP config")}” did not connect: ${e.message ?: ""}.")
                } catch (_: Exception) {}
                return TunResult.Failed
            }
            // Real-traffic verify (the page's 12s poll,
            // 500ms cadence): a fast TUN verifies in ~1s
            // instead of paying a fixed wait.
            // v1.9 fix (SBSt, 13:37:20.87): the probe is
            // PATIENT once the port answers — the old fixed
            // 5 s timeout cut the first request through a
            // cold tunnel (its first TLS handshake can exceed
            // 5 s) while the engine had already validated
            // end-to-end data. While the port is still down
            // the probe fails fast (refused) and the loop
            // retries; once it answers, the attempt gets the
            // whole remaining budget (capped at 20 s).
            val verifyDeadline = System.currentTimeMillis() + 12_000L
            var port = -1
            var code = -2
            var sawHttpAnswer = false
            var proven = false
            while (System.currentTimeMillis() < verifyDeadline) {
                if (WarpDial.netEpoch != netEpochAtStart && !cancelled) {
                    try {
                        AppLog.append(ctx, "warp",
                            "«${useRec.name}»: شبکه وسط بررسی عوض شد؛ این تلاش متوقف شد.",
                            "“${LogLang.enSafe(rec.name, "WARP config")}”: the network changed during the verify; this attempt was stopped.")
                    } catch (_: Exception) {}
                    stopWarpTunAttempt(ctx, isSessionRung)
                    return TunResult.Failed
                }
                if (cancelled) {
                    try {
                        AppLog.append(ctx, "warp",
                            "«${useRec.name}» لغو شد.",
                            "“${LogLang.enSafe(rec.name, "WARP config")}” cancelled.")
                    } catch (_: Exception) {}
                    stopWarpTunAttempt(ctx, isSessionRung)
                    return TunResult.Failed
                }
                port = VpnClientService.sessionSocksPort
                // v1.15: the WARP core binds 10809 now (see
                // warpLocalSocksPort) — the old 10808 fallback
                // would probe a port nothing listens on.
                if (port <= 0) port = try { VpnConfigBuilder.warpLocalSocksPort(ctx) } catch (_: Exception) { -1 }
                if (port > 0) {
                    val probeTimeoutMs = minOf(verifyDeadline - System.currentTimeMillis(), 20_000L)
                        .coerceAtLeast(1_000L).toInt()
                    code = WarpIdentity.generate204ThroughSocks(port, probeTimeoutMs)
                    if (code > 0) sawHttpAnswer = true
                } else {
                    code = -2
                }
                if (code == 200 || code == 204) { proven = true; break }
                try { Thread.sleep(500) } catch (_: Exception) { break }
            }
            if (!proven) {
                // v1.9 fix (SBSt): a -1 from this probe must
                // never mean "no real traffic passes" when the
                // engine already validated end-to-end data
                // (a session rung's start only returns after
                // a real SOCKS CONNECT through it). Only an
                // actual HTTP answer that is not 200/204, or
                // no answer at all with NO engine proof, kills
                // the tunnel. No answer WITH engine proof is
                // INCONCLUSIVE: the tunnel is kept, provided
                // the probed SOCKS port is actually listening
                // (an Xray hop that never came up is still
                // dead, not inconclusive).
                val verdict = FreeportPure.verifyVerdict(code, sawHttpAnswer, isSessionRung)
                val portListening = port > 0 && try { AetherCli.portOccupied(port) } catch (_: Exception) { false }
                if (verdict == FreeportPure.VerifyVerdict.INCONCLUSIVE && portListening) {
                    try {
                        AppLog.append(ctx, "warp",
                            "«${useRec.name}»: بررسی برنامه پاسخی نگرفت ولی موتور ترافیک واقعی را تأیید کرده بود؛ تونل نگه داشته شد.",
                            "“${LogLang.enSafe(useRec.name, "WARP config")}”: the app probe got no answer but the engine already validated real traffic; keeping the tunnel.")
                    } catch (_: Exception) {}
                    proven = true
                } else {
                    val why = if (sawHttpAnswer) "ترافیک واقعی رد نمی‌شود (کد $code)" else "هیچ پاسخی از تونل نیامد (کد $code)"
                    val whyEn = if (sawHttpAnswer) "no real traffic passes (code $code)" else "no answer came back from the tunnel (code $code)"
                    try {
                        AppLog.append(ctx, "warp",
                            "«${useRec.name}»؛ وصل نیست — تونل بالا است ولی $why؛ تونلِ مرده متوقف شد.",
                            "“${LogLang.enSafe(useRec.name, "WARP config")}” not connected — the tunnel is up but $whyEn; the dead tunnel was stopped.")
                    } catch (_: Exception) {}
                    stopWarpTunAttempt(ctx, isSessionRung)
                    return TunResult.Failed
                }
            }
            // v1.9 fix (SBSt) — GREEN BEFORE THE JUDGE: the
            // tunnel passed real traffic (or the engine's
            // end-to-end proof stood while the app probe got
            // no answer), so it is declared connected HERE —
            // the stamps, the proven row, and the
            // WARP_VERIFIED round-trip (the service records
            // the row again and stamps the exit, exactly as
            // for a page tap).
            // v1.20 (4t4i log): the judge below used to
            // ROTATE the session here — and that rotation
            // killed every working tunnel on the user's
            // network before green ever showed (the button
            // stays amber while the connect worker runs, so
            // green needs the worker to RETURN with a live
            // tunnel). The judge is detached now
            // (startWarpPostConnectMeasure) and measures
            // only — this function returns Ok right after
            // the handover, so green appears at once.
            WarpFree.setActiveId(ctx, useRec.id)
            WarpFree.setActiveRung(ctx, useRec.rung)
            try { QuickConnect.recordProven(ctx, QuickConnect.M_WARP, useRec.name) } catch (_: Exception) {}
            try {
                val verified = Intent(ctx, VpnClientService::class.java).apply { action = "WARP_VERIFIED" }
                ctx.startService(verified)
            } catch (_: Exception) {}
            try {
                AppLog.append(ctx, "warp",
                    "[✓] «${useRec.name}» وصل شد؛ ترافیک واقعی رد شد.",
                    "[✓] “${LogLang.enSafe(useRec.name, "WARP config")}” connected; real traffic passed.")
            } catch (_: Exception) {}
            // v1.20 (4t4i log) — the SPEED JUDGE, DETACHED
            // and MEASUREMENT-ONLY: the tunnel is already
            // declared connected above, and this function
            // returns Ok right here — the button goes green
            // the instant the connect worker returns
            // (busy=false), instead of staying amber through
            // up to 16 s of judge probes that used to kill
            // the tunnel before green ever showed (the 4t4i
            // log: every working tunnel died ~5 s after
            // traffic verification, all below the 300 floor).
            // The measurement runs on a daemon thread AFTER
            // the handover (startWarpPostConnectMeasure): one
            // cold 256 KiB probe through the session SOCKS
            // (recorded for gateway ranking only), then a
            // warm re-measurement 30 s later (the session
            // baseline the SpeedGuard/scout arm on — a cold
            // number is never a baseline). Both steps are
            // same-session-guarded (generation + running +
            // tag): a disconnect, a cancel, or a newer
            // connect in between makes them no-ops. Nothing
            // here ever stops, rotates, or re-dials: a slow
            // proven tunnel stays up.
            if (port > 0) {
                try {
                    startWarpPostConnectMeasure(ctx.applicationContext, useRec.gatewayIp, port)
                } catch (_: Exception) {}
            }
            return TunResult.Ok
        }

    /** v1.20 — the detached post-connect speed measurement
     *  (the judge, AFTER the green handover). Spawned by
     *  [connectWarpHeadlessTunOnce] right after traffic
     *  verification, on a daemon thread — the connect worker
     *  itself returns Ok at once, so the button goes green
     *  the instant the worker returns instead of staying
     *  amber through the judge's probes.
     *
     *  Step 1 — cold probe, at once: one 256 KiB download
     *  through the live SOCKS. A real measurement is
     *  recorded for gateway ranking ([WarpJudgePure.
     *  shouldRecordForRanking]); it is NEVER a session
     *  baseline and NEVER a kill/rotate trigger. A failed
     *  probe records nothing.
     *
     *  Step 2 — warm baseline, 30 s after verification: the
     *  same probe again. Only a measurement taken AFTER
     *  the cold window may become the session baseline
     *  ([WarpJudgePure.shouldSaveSessionBaseline]) — the
     *  number the SpeedGuard/scout arm on. It is also
     *  recorded for ranking.
     *
     *  Both steps are same-session-guarded ([WarpJudgePure.
     *  sameSession]: same generation, service running, tag
     *  "warp"). A disconnect, a cancel, a tap, or a newer
     *  connect in between makes the thread a no-op — it
     *  never measures, records, or baselines a session
     *  that is not its own. [appCtx] must be the
     *  application context (the thread outlives the tap).
     *  Never throws; never touches any session state. */
    private fun startWarpPostConnectMeasure(appCtx: Context, gatewayIp: String, socksPort: Int) {
        val verifiedAtMs = System.currentTimeMillis()
        val genAtSpawn = try { VpnClientService.sessionGen } catch (_: Exception) { -1 }
        Thread({
            try {
                val liveNow = {
                    val genNow = try { VpnClientService.sessionGen } catch (_: Exception) { -1 }
                    val running = try { VpnClientService.isRunning } catch (_: Exception) { false }
                    val tag = try { VpnClientService.sessionTag } catch (_: Exception) { null }
                    WarpJudgePure.sameSession(genNow, genAtSpawn, running, tag)
                }
                // Step 1 — cold probe (ranking only).
                if (!liveNow()) return@Thread
                val coldMbps = measureSpeedThroughSocks(socksPort, RACE_SPEED_PROBE_BYTES,
                    timeoutMs = FreeportPure.JUDGE_TIMEOUT_MS)
                val coldKbps = coldMbps * 1024.0
                if (WarpJudgePure.shouldRecordForRanking(coldKbps)) {
                    try { WarpSpeedMemory.record(appCtx, gatewayIp, coldKbps) } catch (_: Exception) {}
                }
                try {
                    AppLog.append(appCtx, "warp",
                        "قاضی سرعت: ${ConnectTracePure.judgeLine(coldKbps, null, FreeportPure.JUDGE_FLOOR_KBPS)}.",
                        "Speed judge: ${ConnectTracePure.judgeLine(coldKbps, null, FreeportPure.JUDGE_FLOOR_KBPS)}.")
                } catch (_: Exception) {}
                // Step 2 — warm baseline at +30 s.
                val waitMs = WarpJudgePure.WARMUP_WINDOW_MS - (System.currentTimeMillis() - verifiedAtMs)
                if (waitMs > 0) {
                    try { Thread.sleep(waitMs) } catch (_: Exception) { return@Thread }
                }
                if (!liveNow()) return@Thread
                val warmMbps = measureSpeedThroughSocks(socksPort, RACE_SPEED_PROBE_BYTES,
                    timeoutMs = FreeportPure.JUDGE_TIMEOUT_MS)
                val warmKbps = warmMbps * 1024.0
                val ageMs = System.currentTimeMillis() - verifiedAtMs
                if (WarpJudgePure.shouldSaveSessionBaseline(ageMs, warmKbps)) {
                    try { WarpSpeedMemory.saveSessionBaseline(appCtx, warmKbps) } catch (_: Exception) {}
                    if (WarpJudgePure.shouldRecordForRanking(warmKbps)) {
                        try { WarpSpeedMemory.record(appCtx, gatewayIp, warmKbps) } catch (_: Exception) {}
                    }
                    try {
                        AppLog.append(appCtx, "warp",
                            "سرعت پایهٔ جلسه (گرم، ${warmKbps.toInt()} KB/s) ذخیره شد.",
                            "Warm session baseline saved (${warmKbps.toInt()} KB/s).")
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
        }, "warp-post-measure").apply { isDaemon = true }.start()
    }


    /** Direct generate_204 with NO proxy (the page's
         *  directGenerate204, headless): while the WG
         *  tunnel is the active VPN the app's own traffic
         *  goes through it, so a 200/204 here is real
         *  traffic through the tunnel. Returns the HTTP
         *  code, or -1. */
    private fun generate204Direct(timeoutMs: Int): Int {
            return try {
                val conn = java.net.URL(XraySpeedtest.TEST_URL).openConnection()
                    as java.net.HttpURLConnection
                conn.connectTimeout = timeoutMs
                conn.readTimeout = timeoutMs
                conn.setRequestProperty("User-Agent", "InternetAzad2026")
                val code = conn.responseCode
                try { conn.disconnect() } catch (_: Exception) {}
                code
            } catch (_: Exception) { -1 }
        }

    // ---------- v1.10 (fix c): one live session at a time ----------
    //
    // A second connect worker starting WARP while another engine is
    // mid-connect (or the reverse) tears the live session down
    // in the service's takeover branch — that is what killed a
    // session on the device (log iTdr: a second worker's WARP
    // session would do the same through the takeover). Every
    // launch funnel — [connectSingle] (Home, notification, auto
    // winner-reconnect) and [probeEngine] (the auto race) —
    // claims first, then checks the live session; a refused
    // launch logs and returns instead of starting. The claim
    // closes the check-then-start window between the live check
    // and the session actually starting; the live check covers
    // sessions already up. Held only across one
    // connectSingle/probeEngine call, always released in
    // finally.
    // v1.19: the per-engine launch claim is now the GLOBAL
    // connect claim (see the header above) — the engine key is
    // kept only for the refusal log line. The old single-slot
    // String claim could not see connectAutoMethod's direct
    // connectOneMethod calls.
    private fun tryClaimLaunch(engine: Engine): Boolean = tryClaimConnect()

    private fun releaseLaunch(engine: Engine) {
        releaseConnect()
    }

    /** The refusal log for a launch the gate turned down, so
     *  the next device log proves the guard fired. */
    private fun logLaunchRefused(ctx: Context, requested: Engine, reasonFa: String, reasonEn: String) {
        try {
            AppLog.append(ctx, "simple",
                "شروع ${requested.faLabel()} رد شد: $reasonFa",
                "Refused to start ${requested.key}: $reasonEn")
        } catch (_: Exception) {}
    }

    /** v1.9 — Psiphon, single connect (manual method choice and the
     *  race's Psiphon probe). v1.21: chained ONLY for the direct
     *  method (hop 1 WARP, hop 2 Psiphon); cdn / conduit dial
     *  direct (no leg). The log callback
     *  writes every Psiphon line into the "psiphon" section of
     *  AppLog (English technical lines, fa == en, like the
     *  engine lines the SBSt log shows). */
    fun connectPsiphon(
        ctx: Context,
        budgetMs: Long = PSIPHON_SLICE_MS,
        onStatus: ((String) -> Unit)? = null,
        methodOverride: String? = null,
    ): Boolean {
        val log: (String) -> Unit = { line ->
            try { AppLog.append(ctx, "psiphon", line, line) } catch (_: Exception) {}
        }
        // v1.27 (item 6): the CDN auto ladder reports its current
        // tier («سایفون: امتحان Akamai (1/4)…») to the home status.
        PsiphonConnect.statusSink = onStatus
        return try {
            PsiphonConnect.connect(ctx, log, budgetMs, methodOverride = methodOverride)
        } catch (_: Exception) { false } finally {
            PsiphonConnect.statusSink = null
        }
    }

    /** Best of 3 timed generate_204 probes through [port] (5 s
     *  each, empty body — far under the 65,536-byte cap). -1 when
     *  no probe passed real traffic. */
    fun measurePingThroughSocks(port: Int): Long {
        if (port <= 0) return -1L
        var best = -1L
        repeat(3) {
            if (cancelled) return best
            try {
                val t0 = SystemClock.elapsedRealtime()
                val code = WarpIdentity.generate204ThroughSocks(port, 5000)
                if (code == 200 || code == 204) {
                    val ms = SystemClock.elapsedRealtime() - t0
                    if (best < 0 || ms < best) best = ms
                }
            } catch (_: Exception) {}
        }
        return best
    }

    /** Connect one engine, measure its ping AND its speed.
     *  Returns ProbeResult(-1, -1.0) when it never passed real
     *  traffic. Worker thread only. The speed leg is the race's
     *  common metric: the same 256 KiB download
     *  (RACE_SPEED_PROBE_BYTES) every engine is ranked on.
     *  [keepSession] (v1.5): when false, the session is stopped
     *  again exactly as before (disconnect + 800 ms settle) —
     *  the winner is reconnected once by the caller. When
     *  true, a scored probe (ping >= 0) LEAVES its session
     *  live and skips the sleep, so the caller can adopt the
     *  proven session instead of re-paying a fresh handshake
     *  (the 1.4 failure: the probe's disconnect killed the
     *  warm session and the fresh reconnect drew a 400).
     *  Failure paths always disconnect — the session is dead
     *  anyway — and a probe with no ping (ping < 0) is not a
     *  live winner candidate, so its session is stopped too. */
    fun probeEngine(ctx: Context, engine: Engine, budgetMs: Long, keepSession: Boolean = false): ProbeResult {
        if (cancelled) return ProbeResult(-1L, -1.0)
        // v1.10 (fix c): the race's per-engine launch —
        // one live session at a time, the same gate as
        // connectSingle. The claim serialises two racing
        // workers; the live check refuses over a session
        // another worker (or the user) already owns.
        if (!tryClaimLaunch(engine)) {
            logLaunchRefused(ctx, engine, "اتصال دیگری در حال شروع است.", "another connect is already starting.")
            return ProbeResult(-1L, -1.0)
        }
        try {
            val live = try { liveEngine(ctx) } catch (_: Exception) { null }
            if (live != null && !SessionGatePure.mayStartSession(live.key, engine.key)) {
                logLaunchRefused(ctx, engine, "یک جلسهٔ ${live.faLabel()} در حال اجراست.", "a ${live.key} session is already live.")
                return ProbeResult(-1L, -1.0)
            }
            return probeEngineBody(ctx, engine, budgetMs, keepSession)
        } finally { releaseLaunch(engine) }
    }

    /** The race probe itself — the body behind [probeEngine]'s
     *  gate (full contract: the KDoc on [probeEngine]). */
    private fun probeEngineBody(ctx: Context, engine: Engine, budgetMs: Long, keepSession: Boolean = false): ProbeResult {
        if (cancelled) return ProbeResult(-1L, -1.0)
        val ok = when (engine) {
            Engine.WARP -> {
                val recs = try { WarpFree.loadAll(ctx) } catch (_: Exception) { mutableListOf() }
                val rec = recs.firstOrNull() ?: return ProbeResult(-1L, -1.0)
                // v1.17 item 6(a): this pick is routed through the
                // same speed scan — connectWarpHeadlessTun runs
                // pickFastestGateway on the record's gateway before
                // raising any session (the single choke point, so
                // the race never pays for two scans). The WG rung
                // keeps its hostname gateway
                // (engage.cloudflareclient.com — not a MASQUE
                // gateway IP, so no scan applies to it).
                connectWarpHeadless(ctx, rec)
            }
            Engine.PSIPHON -> connectPsiphon(ctx, budgetMs)
        }
        if (!ok) {
            try { disconnect(ctx) } catch (_: Exception) {}
            return ProbeResult(-1L, -1.0)
        }
        if (cancelled) {
            try { disconnectNow(ctx) } catch (_: Exception) {}
            return ProbeResult(-1L, -1.0)
        }
        // Psiphon's SOCKS is its own local port (10808) in the
        // :psiphon process — VpnClientService has no session port
        // for it, so read the Psiphon port directly.
        val port = when (engine) {
            Engine.PSIPHON -> PsiphonOptions.localPort(ctx)
            else -> VpnClientService.sessionSocksPort
                .takeIf { it > 0 }
                // v1.15: the WARP core binds 10809 now (see
                // warpLocalSocksPort) — the old 10808 fallback
                // would probe a port nothing listens on.
                ?: try { VpnConfigBuilder.warpLocalSocksPort(ctx) } catch (_: Exception) { -1 }
        }
        // The WG rung has no service SOCKS port: its traffic runs
        // through the WG tunnel itself, so probe it directly.
        val ping = if (engine == Engine.WARP && port <= 0) {
            measurePingDirect()
        } else {
            measurePingThroughSocks(port)
        }
        val speed = if (ping < 0) -1.0
            else if (engine == Engine.WARP && port <= 0) measureSpeedDirect(RACE_SPEED_PROBE_BYTES)
            else measureSpeedThroughSocks(port, RACE_SPEED_PROBE_BYTES)
        if (ping >= 0) storePing(ctx, engine, ping)
        if (keepSession && ping >= 0) {
            // Live session kept for the caller to adopt; no
            // disconnect, no settle sleep.
            return ProbeResult(ping, speed)
        }
        try { disconnect(ctx) } catch (_: Exception) {}
        // Let the disconnect land before the next probe starts —
        // unless the tap already cancelled the round, in which
        // case there is nothing to wait for.
        if (!cancelled) try { Thread.sleep(800) } catch (_: Exception) {}
        return ProbeResult(ping, speed)
    }

    /** Download through the live session's SOCKS port
     *  (FreeSpeedPure's 64 KiB cap by default — the same light
     *  probe; the race passes RACE_SPEED_PROBE_BYTES). Returns
     *  MB/s, or -1 on any failure. */
    fun measureSpeedThroughSocks(port: Int, bytes: Long = FreeSpeedPure.SPEED_PROBE_BYTES, timeoutMs: Long = FreeSpeedPure.SPEED_PROBE_TIMEOUT_MS): Double {
        if (port <= 0) return -1.0
        return try {
            val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS,
                java.net.InetSocketAddress("127.0.0.1", port))
            downloadSpeedMbps(proxy, bytes, timeoutMs)
        } catch (_: Exception) { -1.0 }
    }

    /**
     * v1.16 (item 6c): the upload probe for the connect
     * summary — POST [bytes] to speed.cloudflare.com/__up
     * through the SOCKS proxy, [timeoutMs] cap, 200-only.
     * Returns MB/s (same unit as [measureSpeedThroughSocks'
     * misleading name — megabytes per second), -1 when the
     * probe never completed. The endpoint's behaviour on
     * device is UNVERIFIED — the summary prints "not
     * measured", never a guess. The body is a fixed pattern
     * (no user data); the write loop checks [cancelled] so
     * a disconnect mid-probe aborts at once.
     */
    fun measureUploadThroughSocks(port: Int, bytes: Long = RACE_SPEED_PROBE_BYTES, timeoutMs: Long = 15_000L): Double {
        if (port <= 0 || bytes <= 0) return -1.0
        return try {
            val proxy = java.net.Proxy(java.net.Proxy.Type.SOCKS,
                java.net.InetSocketAddress("127.0.0.1", port))
            val conn = java.net.URL("https://speed.cloudflare.com/__up")
                .openConnection(proxy) as java.net.HttpURLConnection
            conn.connectTimeout = timeoutMs.toInt()
            conn.readTimeout = timeoutMs.toInt()
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.toInt())
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            val start = System.nanoTime()
            conn.outputStream.use { out ->
                val chunk = ByteArray(8192) { (it % 251).toByte() }
                var left = bytes
                while (left > 0) {
                    if (cancelled) return -1.0
                    // v1.25 (item 6): the write loop had NO elapsed
                    // cap — only the `cancelled` check — so on a
                    // stalled upload (jQx8: speeds never measured
                    // 50 s into a Bunny tunnel) out.write could
                    // block until TCP timeout (minutes), because
                    // readTimeout does not bound writes. Cap by
                    // elapsed time, mirroring the download's
                    // deadline. Only shortens a probe; the summary
                    // prints "not measured" either way.
                    if (System.nanoTime() - start > timeoutMs * 1_000_000L) return -1.0
                    val n = minOf(chunk.size.toLong(), left).toInt()
                    out.write(chunk, 0, n)
                    left -= n
                }
                out.flush()
            }
            val code = conn.responseCode
            val secs = (System.nanoTime() - start) / 1e9
            try { conn.inputStream?.close() } catch (_: Exception) {}
            conn.disconnect()
            if (code == 200 && secs > 0) (bytes / 1024.0 / 1024.0) / secs else -1.0
        } catch (_: Exception) { -1.0 }
    }

    /** Same probe with NO proxy (the WG rung's traffic runs
     *  through the WG tunnel itself). */
    private fun measureSpeedDirect(bytes: Long = FreeSpeedPure.SPEED_PROBE_BYTES): Double {
        return try { downloadSpeedMbps(null, bytes) } catch (_: Exception) { -1.0 }
    }

    /** Timed download of at most [bytes]; [proxy] null = direct.
     *  The default is FreeSpeedPure's 64 KiB cap. The URL must
     *  ask for exactly [bytes] — the server sends no more than
     *  that — and the reader caps at the same number, so the
     *  bound holds even if the server ignores the query. */
    private fun downloadSpeedMbps(proxy: java.net.Proxy?, bytes: Long = FreeSpeedPure.SPEED_PROBE_BYTES, timeoutMs: Long = FreeSpeedPure.SPEED_PROBE_TIMEOUT_MS): Double {
        return try {
            val timeoutMsInt = timeoutMs.toInt()
            val url = if (bytes == FreeSpeedPure.SPEED_PROBE_BYTES) FreeSpeedPure.speedProbeUrl()
                else "https://speed.cloudflare.com/__down?bytes=$bytes"
            val conn = java.net.URL(url)
                .openConnection(proxy ?: java.net.Proxy.NO_PROXY) as java.net.HttpURLConnection
            conn.connectTimeout = timeoutMsInt
            conn.readTimeout = timeoutMsInt
            conn.setRequestProperty("User-Agent", "Mozilla/5.0")
            val start = System.nanoTime()
            var read = 0L
            conn.inputStream.use { inp ->
                val buf = ByteArray(32 * 1024)
                while (true) {
                    if (cancelled) return -1.0
                    val n = inp.read(buf)
                    if (n < 0) break
                    read += n
                    if (read >= bytes) break
                    if (System.nanoTime() - start > timeoutMs * 1_000_000L) return -1.0
                }
            }
            val secs = (System.nanoTime() - start) / 1e9
            if (read <= 0 || secs <= 0) -1.0 else (read / 1024.0 / 1024.0) / secs
        } catch (_: Exception) { -1.0 }
    }

    /** Timed generate_204 with NO proxy (the WG rung's traffic
     *  check): while the WG tunnel is the active VPN the app's own
     *  traffic goes through it, so a 200/204 here is real traffic
     *  through the tunnel. Best of 3. */
    private fun measurePingDirect(): Long {
        var best = -1L
        repeat(3) {
            if (cancelled) return best
            try {
                val t0 = SystemClock.elapsedRealtime()
                val code = generate204Direct(10_000)
                if (code == 200 || code == 204) {
                    val ms = SystemClock.elapsedRealtime() - t0
                    if (best < 0 || ms < best) best = ms
                }
            } catch (_: Exception) {}
        }
        return best
    }

    /** Connect ONE engine, fully (verify included), no race.
     *  Used for the manual «روش اتصال» choice. Worker thread.
     *  A cancel at entry, or after the engine returns, stops
     *  the session at once instead of applying the result. */
    /** v1.27 (item 2): the Psiphon method a CHAIN home plan dials —
     *  «وارپ» + exit forces the direct method (= the WARP leg +
     *  Psiphon over it); any other home pick keeps the stored
     *  Psiphon method (null). Pure decision, pinned in TestV127Model. */
    fun chainMethodOverride(homeMethod: String): String? =
        if (homeMethod == METHOD_WARP) PsiphonMethodsPure.METHOD_DIRECT else null

    fun connectSingle(ctx: Context, engine: Engine, onStatus: (String) -> Unit = {}, psiphonMethodOverride: String? = null): Boolean {
        if (cancelled) return false
        // v1.10 (fix c): the manual launch funnel
        // (Home, notification, auto winner-reconnect) — one
        // live session at a time, the same gate as probeEngine.
        // The claim serialises two racing workers; the live
        // check refuses over a session already up. Held across
        // the whole launch (including the WARP build), always
        // released in finally.
        if (!tryClaimLaunch(engine)) {
            logLaunchRefused(ctx, engine, "اتصال دیگری در حال شروع است.", "another connect is already starting.")
            return false
        }
        try {
            val live = try { liveEngine(ctx) } catch (_: Exception) { null }
            if (live != null && !SessionGatePure.mayStartSession(live.key, engine.key)) {
                logLaunchRefused(ctx, engine, "یک جلسهٔ ${live.faLabel()} در حال اجراست.", "a ${live.key} session is already live.")
                return false
            }
            return connectSingleBody(ctx, engine, onStatus, psiphonMethodOverride)
        } finally { releaseLaunch(engine) }
    }

    /** The single-engine connect itself — the body behind
     *  [connectSingle]'s gate (full contract: the KDoc on
     *  [connectSingle]). */
    private fun connectSingleBody(ctx: Context, engine: Engine, onStatus: (String) -> Unit = {}, psiphonMethodOverride: String? = null): Boolean {
        if (cancelled) return false
        // v1.44 (bug 1): a new session file for this tap.
        try { AppLog.beginConnection(ctx, "single ${engine.key}") } catch (_: Exception) {}
        // v1.12 (C item 1): belt-and-braces — connectSingle's gate
        // already refuses over a live session, but liveEngine can
        // read null for a session whose tag QuickConnect does not
        // recognise (see liveMethod); never start a second session
        // over one that is already up. True: a session IS up.
        if (isConnected(ctx)) return true
        // v1.9 (fix H): the background WARP-build scanner gets a
        // sweep check at every connect start — fire-and-forget
        // (sweepIfNeeded submits to its own executor and returns
        // at once), zero connect cost.
        // v1.31: ONLY for a connect that uses WARP (the WARP engine,
        // or Psiphon chained through the WARP leg = direct) — a cdn /
        // conduit Psiphon connect never scans WARP gateways.
        try {
            val chainedSweep = engine == Engine.PSIPHON &&
                PsiphonRunMethodPure.resolve(PsiphonOptions.psiphonMethod(ctx), psiphonMethodOverride) ==
                    PsiphonMethodsPure.METHOD_DIRECT
            if (WarpTriggerGatePure.connectMaySweepWarp(engine == Engine.WARP, chainedSweep) && warpAllowedThisTap)
                SharedScanner.sweepIfNeeded(ctx)
        } catch (_: Exception) {}
        // v1.9 LOGS: the mode is logged at every connect start, so
        // the log alone proves which mode ran (auto logs in
        // connectAuto; single-method logs here).
        try {
            // v1.21: the chain is per-method — only a direct
            // Psiphon run chains (hop 1 WARP, hop 2 Psiphon);
            // cdn / conduit dial direct, no leg.
            val psiphonChained = engine == Engine.PSIPHON &&
                PsiphonRunMethodPure.resolve(PsiphonOptions.psiphonMethod(ctx), psiphonMethodOverride) ==
                    PsiphonMethodsPure.METHOD_DIRECT
            val chain = ConnectTracePure.Chain(
                chained = psiphonChained,
                warpLeg = if (psiphonChained) PsiphonConnect.WARP_LEG_SOCKS else "",
                exit = if (engine == Engine.PSIPHON) (PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx)) ?: "") else "",
            )
            AppLog.append(ctx, "simple",
                ConnectTracePure.connectStartLine(engine.key, chain),
                ConnectTracePure.connectStartLine(engine.key, chain))
        } catch (_: Exception) {}
        val ok = when (engine) {
            Engine.WARP -> {
                if (!ensureWarpExists(ctx, onStatus)) return false
                val recs = try { WarpFree.loadAll(ctx) } catch (_: Exception) { mutableListOf() }
                val rec = recs.firstOrNull() ?: return false
                // v1.19 (audit BUG-14/S-08): the GLOBAL direct-WARP
                // deadline (120 s — the worst legitimate connect
                // is GOOL 90 s + verify 12 s ≈ 105 s). The old
                // path had NO overall deadline (worst ~84 s masque
                // / ~250 s GOOL per invocation, up to 4
                // invocations). A watchdog cancels the connect at
                // the deadline; the loops already check `cancelled`.
                // The deadline covers the connect only, never the
                // first-run fetch above (it can take minutes).
                // v1.44 (bug 2): the deadline covers the connect
                // test ONLY — never the pre-connect scan. The
                // scan (up to 30 s) used to run inside the same
                // 120 s, so a cold first tap could be cancelled
                // just as its dial would have succeeded, while
                // the second tap reused the memoised winner.
                // The watchdog waits for the scan to finish
                // (bounded: SCAN_PHASE_CAP_MS) and only then
                // starts its 120 s.
                val warpDone = java.util.concurrent.atomic.AtomicBoolean(false)
                val warpDeadlineMs = WarpDeadlinePure.CONNECT_DEADLINE_MS
                val watchdogStartedAt = System.currentTimeMillis()
                val watchdog = Thread({
                    var scanDoneAt: Long? = null
                    while (scanDoneAt == null && !warpDone.get() && !cancelled) {
                        if (warpPreConnectScanDone) scanDoneAt = System.currentTimeMillis()
                        else if (System.currentTimeMillis() - watchdogStartedAt >= WarpDeadlinePure.SCAN_PHASE_CAP_MS) break
                        else try { Thread.sleep(WarpDeadlinePure.SCAN_PHASE_POLL_MS) } catch (_: InterruptedException) { return@Thread }
                    }
                    val end = WarpDeadlinePure.countdownStartMs(watchdogStartedAt, scanDoneAt) + warpDeadlineMs
                    while (System.currentTimeMillis() < end) {
                        if (warpDone.get() || cancelled) return@Thread
                        try { Thread.sleep(500) } catch (_: InterruptedException) { return@Thread }
                    }
                    if (!warpDone.get()) {
                        requestCancel()
                        try {
                            AppLog.append(ctx, "warp",
                                "مهلت ۱۲۰ ثانیه‌ای اتصال وارپ تمام شد — اتصال لغو شد.",
                                "Direct-WARP 120 s deadline reached — connect cancelled.")
                        } catch (_: Exception) {}
                    }
                }, "warp-deadline-watchdog").apply { isDaemon = true; start() }
                try {
                    connectWarpHeadless(ctx, rec)
                } finally {
                    warpDone.set(true)
                    try { watchdog.interrupt() } catch (_: Exception) {}
                }
            }
            Engine.PSIPHON -> connectPsiphon(ctx, PSIPHON_SLICE_MS, onStatus, psiphonMethodOverride)
        }
        if (cancelled) {
            try { disconnectNow(ctx) } catch (_: Exception) {}
            return false
        }
        // v1.16 (item 6c): the one-line summary for a
        // plain-WARP connect — same shape as the Psiphon
        // summary (method, exit, speeds), measured on a
        // daemon thread so the connect result is never
        // delayed. The Psiphon summary lives in
        // PsiphonConnect's poll loop (it needs the service's
        // extended status); this one reads the stamped exit
        // from the open session row.
        if (ok && engine == Engine.WARP) {
            Thread({
                val port = try {
                    VpnClientService.sessionSocksPort.takeIf { it > 0 }
                        ?: VpnConfigBuilder.warpLocalSocksPort(ctx)
                } catch (_: Exception) { -1 }
                val sess = try { SessionHistory.open(ctx) } catch (_: Exception) { null }
                val exitName = sess?.exitCountry ?: ""
                val exitCode = sess?.exitCc ?: ""
                val ping = try { measurePingThroughSocks(port) } catch (_: Exception) { -1L }
                val down = try {
                    measureSpeedThroughSocks(port, RACE_SPEED_PROBE_BYTES, 15_000L)
                } catch (_: Exception) { -1.0 }
                val up = try {
                    measureUploadThroughSocks(port, RACE_SPEED_PROBE_BYTES, 15_000L)
                } catch (_: Exception) { -1.0 }
                try {
                    val line = ConnectTracePure.warpConnectSummaryLine(
                        exitName, exitCode, down, up, ping)
                    AppLog.append(ctx, "simple", line, line)
                } catch (_: Exception) {}
            }, "warp-summary").apply { isDaemon = true; start() }
        }
        return ok
    }

    /** ONE generate_204 through [engine]'s still-live session
     *  (v1.5 — the adoption check): the session must still be
     *  the live one AND pass real traffic right now, or the
     *  winner is reconnected from scratch. The port rule
     *  mirrors probeEngine: the WG rung has no service SOCKS
     *  port, so it is probed directly through the tunnel.
     *  NOTE: a live WG tunnel reads as M_WIREGUARD from
     *  liveMethod, never M_WARP, so WARP-liveness is checked
     *  directly here (service "warp" tag OR a really-up WG
     *  tunnel) instead of through liveEngine(). */
    private fun liveSessionPassesTraffic(ctx: Context, engine: Engine): Boolean {
        val live = try {
            when (engine) {
                Engine.WARP -> (VpnClientService.isRunning &&
                    VpnClientService.sessionTag == QuickConnect.M_WARP) ||
                    WgDirect.isReallyUp(ctx)
                // v1.9 — Psiphon lives in its own :psiphon process;
                // VpnClientService never runs for it.
                // v1.19 (audit BUG-33): the SHARED liveness reader
                // (status row OR fresh heartbeat) — a cleared row
                // must never hide a live tunnel from adoption.
                Engine.PSIPHON -> PsiphonLivePure.isPsiphonLive(
                    PsiphonConnect.status(ctx), PsiphonConnect.heartbeatAgeMs(ctx))
            }
        } catch (_: Exception) { false }
        if (!live) return false
        if (cancelled) return false
        val port = when (engine) {
            Engine.PSIPHON -> PsiphonOptions.localPort(ctx)
            else -> VpnClientService.sessionSocksPort
                .takeIf { it > 0 }
                // v1.15: the WARP core binds 10809 now (see
                // warpLocalSocksPort) — the old 10808 fallback
                // would probe a port nothing listens on.
                ?: try { VpnConfigBuilder.warpLocalSocksPort(ctx) } catch (_: Exception) { -1 }
        }
        val code = try {
            if (engine == Engine.WARP && port <= 0) generate204Direct(10_000)
            else if (port > 0) WarpIdentity.generate204ThroughSocks(port, 5000)
            else -1
        } catch (_: Exception) { -1 }
        return code == 200 || code == 204
    }

    /** AUTOMATIC: build WARP if needed, race the two engines,
     *  connect the winner. Worker thread only. onStatus receives
     *  Persian progress lines for the home status line.
     *
     *  v1.15 AUTO-PICK (WARP-first race — the v1.14 chain-first
     *  order was a bug, see the nSzd log): WARP is probed FIRST,
     *  then the chain; both are real-traffic verified to the
     *  v1.12 judge standard, and the winner is the fastest
     *  measured speed (early exit at ≥ 2 MB/s, SUPPRESSED when
     *  an exit is picked — a plain-WARP early exit must never
     *  skip the chain probe that carries the exit choice). The
     *  fixed order replaces preferredOrder for auto — a stored
     *  ping must never let a plain-WARP win skip the chain
     *  probe, because the chain is the only candidate that can
     *  exit where the user asked. The last probe's session is
     *  the live one at adoption, so a chain win is adopted live
     *  (no re-connect — the nSzd 74 s was a chain win that had
     *  to re-connect from scratch); a WARP win re-connects fast.
     *  A gateway whose data-plane validation fails is marked bad
     *  for this session and the leg moves to the next ranked
     *  gateway (the PfbW lesson — see PsiphonConnect.raiseWarpLeg
     *  and WarpFree.nextRankedGateway); a failed gateway is never
     *  retried blindly inside the race. */
    /** v1.30: the auto connect's Psiphon-only branch, used when the
     *  (bounded) WARP build failed. Psiphon CDN fronting — the stored
     *  provider, «خودکار» = the v1.27 tier ladder — with no WARP leg,
     *  so nothing here waits on WARP. Worker thread only. */
    private fun connectAutoPsiphonWithoutWarp(ctx: Context, onStatus: (String) -> Unit): AutoResult {
        try {
            AppLog.append(ctx, "simple",
                "خودکار: وارپ ساخته نشد — اتصال سایفون با CDN فرانتینگ (بدون وارپ)…",
                "Auto: WARP was not built — connecting Psiphon over CDN fronting (no WARP)…")
        } catch (_: Exception) {}
        try {
            onStatus(AppLanguage.v2rayT(ctx,
                "وارپ ساخته نشد — اتصال با سایفون…",
                "WARP not built — connecting with Psiphon…"))
        } catch (_: Exception) {}
        if (cancelled) return AutoResult.Failed
        val ok = try {
            connectSingle(ctx, Engine.PSIPHON, onStatus, PsiphonWarpGatePure.fallbackPsiphonMethod())
        } catch (_: Exception) { false }
        if (cancelled) {
            try { disconnect(ctx) } catch (_: Exception) {}
            return AutoResult.Failed
        }
        if (!ok) return AutoResult.Failed
        val ping = try { QuickConnect.lastPingMs(ctx) } catch (_: Exception) { -1L }
        return AutoResult.Connected(Engine.PSIPHON, ping)
    }

    fun connectAuto(ctx: Context, onStatus: (String) -> Unit): AutoResult {
        // NOTE: no clearCancel() here — the starter clears the
        // flag synchronously before spawning this worker (see
        // the cancelled KDoc); clearing inside the worker could
        // eat a cancel that arrived after the tap.
        if (isConnected(ctx)) return AutoResult.AlreadyConnected
        // v1.44 (bug 1): a new session file for this tap.
        try { AppLog.beginConnection(ctx, "auto") } catch (_: Exception) {}
        // v1.9 (fix H): the background WARP-build scanner gets a
        // sweep check at every connect start — fire-and-forget,
        // zero connect cost. v1.31: only on a tap that may use WARP.
        try { if (warpAllowedThisTap) SharedScanner.sweepIfNeeded(ctx) } catch (_: Exception) {}
        // v1.43 (audit §5.2, user approval 2026-12-08) — global «خودکار»
        // is a FALLBACK CHAIN, not a speed race (the v1.15–v1.42 race
        // probed WARP, tore it down, probed Psiphon with the STORED
        // manual pick, then reconnected the faster one):
        //  B (no location): plain WARP with a 20 s hard limit — the first
        //    verified connection wins (S1); else the fixed Psiphon ladder
        //    to the auto exit, ignoring any stored manual CDN pick (B4).
        //  C (location X): plain WARP is NOT tried (it cannot exit at X —
        //    B9); the ladder runs with every step exiting at X (step 1 =
        //    the WARP→Psiphon chain to X); steps with no server in X are
        //    skipped and logged, never re-targeted to the auto exit.
        val location = try { PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx)) } catch (_: Exception) { null } ?: ""
        val entry = GlobalAutoPure.entry(location)
        fun log(line: String) { try { AppLog.append(ctx, "simple", line, line) } catch (_: Exception) {} }
        try {
            val chain = ConnectTracePure.Chain(
                chained = entry == GlobalAutoPure.Entry.C_LADDER_TO_LOCATION,
                warpLeg = PsiphonConnect.WARP_LEG_SOCKS,
                exit = location,
            )
            AppLog.append(ctx, "simple",
                ConnectTracePure.connectStartLine(ConnectTracePure.MODE_AUTO, chain),
                ConnectTracePure.connectStartLine(ConnectTracePure.MODE_AUTO, chain))
        } catch (_: Exception) {}
        log(GlobalAutoPure.planLine(entry, location))
        if (!tryClaimConnect()) {
            logLaunchRefused(ctx, Engine.WARP, "اتصال دیگری در حال شروع است.", "another connect is already starting.")
            return AutoResult.Failed
        }
        try {
            // The WARP identity (bounded build, v1.30): B dials plain WARP
            // with it; C needs it for step 1's WARP leg. A failed build
            // never ends the tap — the ladder skips step 1 and goes on.
            val warpReady = ensureWarpExists(ctx, onStatus)
            if (!warpReady && cancelled) {
                try {
                    AppLog.append(ctx, "simple", "لغو شد (حین ساخت وارپ).", "Cancelled while building WARP.")
                } catch (_: Exception) {}
                return AutoResult.Failed
            }
            if (!warpReady) {
                log("Auto (global): WARP could not be built — " +
                    (if (entry == GlobalAutoPure.Entry.B_WARP_THEN_LADDER) "plain WARP and " else "") +
                    "ladder step 1 (WARP+Psiphon) are skipped; the Psiphon ladder runs without WARP")
            }
            val tStart = System.currentTimeMillis()
            if (entry == GlobalAutoPure.Entry.B_WARP_THEN_LADDER && warpReady) {
                try {
                    onStatus(AppLanguage.v2rayT(ctx, "در حال اتصال با وارپ…", "Connecting with WARP…"))
                } catch (_: Exception) {}
                log("Auto (global): WARP start (hard limit ${GlobalAutoPure.WARP_STEP_LIMIT_MS / 1000}s)")
                val warpOk = connectWarpStepLimited(ctx, GlobalAutoPure.WARP_STEP_LIMIT_MS)
                val warpSecs = (System.currentTimeMillis() - tStart) / 1000
                if (cancelled) {
                    try { disconnect(ctx) } catch (_: Exception) {}
                    return AutoResult.Failed
                }
                if (GlobalAutoPure.stopAfterWarp(warpOk)) {
                    log("Auto (global): WARP ok (real traffic verified, ${warpSecs}s) — first verified connection wins (no speed race, no Psiphon probe, no reconnect)")
                    startWarpSummary(ctx)
                    return AutoResult.Connected(Engine.WARP, storedPing(ctx, Engine.WARP))
                }
                log("Auto (global): WARP fail (${warpSecs}s) — stopping it (proven) and starting the Psiphon ladder")
                try { disconnect(ctx) } catch (_: Exception) {}
                waitOwnTeardown(ctx, "WARP -> Psiphon ladder")
                if (cancelled) return AutoResult.Failed
            }
            val ladderCap = if (entry == GlobalAutoPure.Entry.B_WARP_THEN_LADDER)
                minOf(AutoLadderPure.PSIPHON_AUTO_CAP_MS, AutoLadderPure.GLOBAL_AUTO_CAP_MS - (System.currentTimeMillis() - tStart))
            else AutoLadderPure.PSIPHON_AUTO_CAP_MS
            val ok = connectPsiphonLadder(ctx, GlobalAutoPure.ladderRegion(location),
                if (entry == GlobalAutoPure.Entry.B_WARP_THEN_LADDER) "global-auto" else "global-auto-location", ladderCap, onStatus)
            if (cancelled) {
                try { disconnect(ctx) } catch (_: Exception) {}
                return AutoResult.Failed
            }
            if (!ok) {
                log("Auto (global): nothing connected (total ${(System.currentTimeMillis() - tStart) / 1000}s) — " +
                    PsiphonConnect.lastFailureUserText.ifBlank { "every step failed" })
                try {
                    AppLog.append(ctx, "simple",
                        "ناموفق بود، دوباره تلاش کنید.",
                        "Failed, please try again.")
                } catch (_: Exception) {}
                return AutoResult.Failed
            }
            val ping = try { QuickConnect.lastPingMs(ctx) } catch (_: Exception) { -1L }
            return AutoResult.Connected(Engine.PSIPHON, ping)
        } finally {
            releaseConnect()
        }
    }

    /** v1.43: the Psiphon ladder entry for global auto — the same
     *  [PsiphonConnect.connectAutoLadder] the Psiphon tab runs, with the
     *  home status line wired. */
    fun connectPsiphonLadder(ctx: Context, region: String, mode: String, capMs: Long, onStatus: ((String) -> Unit)?): Boolean {
        val log: (String) -> Unit = { line ->
            try { AppLog.append(ctx, "psiphon", line, line) } catch (_: Exception) {}
        }
        PsiphonConnect.statusSink = onStatus
        return try {
            PsiphonConnect.connectAutoLadder(ctx, log, region, mode, capMs)
        } catch (_: Exception) { false } finally {
            PsiphonConnect.statusSink = null
        }
    }

    /** v1.43 (B10): plain WARP with a HARD limit. A step watchdog sets the
     *  shared cancel flag at the limit (every WARP loop already checks it)
     *  WITHOUT bumping cancelSeq; afterwards the flag is cleared again
     *  only when no real user cancel landed meanwhile. */
    private fun connectWarpStepLimited(ctx: Context, limitMs: Long): Boolean {
        val rec = try { WarpFree.loadAll(ctx).firstOrNull() } catch (_: Exception) { null } ?: return false
        val seqAtStart = cancelSeq
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        val fired = java.util.concurrent.atomic.AtomicBoolean(false)
        val watchdog = Thread({
            val end = System.currentTimeMillis() + limitMs
            while (System.currentTimeMillis() < end) {
                if (done.get() || cancelled) return@Thread
                try { Thread.sleep(200) } catch (_: InterruptedException) { return@Thread }
            }
            if (!done.get() && !cancelled) {
                fired.set(true)
                cancelled = true
                try {
                    AppLog.append(ctx, "warp",
                        "مهلت ${limitMs / 1000} ثانیه‌ای وارپ (خودکار) تمام شد — سراغ سایفون می‌رویم.",
                        "WARP step hard limit (${limitMs / 1000}s, global auto) reached — moving on to the Psiphon ladder.")
                } catch (_: Exception) {}
            }
        }, "warp-step-limit").apply { isDaemon = true; start() }
        val ok = try { connectWarpHeadless(ctx, rec) } finally {
            done.set(true)
            try { watchdog.interrupt() } catch (_: Exception) {}
        }
        if (fired.get()) {
            synchronized(cancelLock) {
                if (StepAbortPure.mayClearAfterStepAbort(true, seqAtStart, cancelSeq)) cancelled = false
            }
            return false
        }
        return ok
    }

    /** The plain-WARP one-line summary (same as connectSingleBody's). */
    private fun startWarpSummary(ctx: Context) {
        Thread({
            val port = try {
                VpnClientService.sessionSocksPort.takeIf { it > 0 }
                    ?: VpnConfigBuilder.warpLocalSocksPort(ctx)
            } catch (_: Exception) { -1 }
            val sess = try { SessionHistory.open(ctx) } catch (_: Exception) { null }
            val ping = try { measurePingThroughSocks(port) } catch (_: Exception) { -1L }
            if (ping >= 0) storePing(ctx, Engine.WARP, ping)
            val down = try { measureSpeedThroughSocks(port, RACE_SPEED_PROBE_BYTES, 15_000L) } catch (_: Exception) { -1.0 }
            val up = try { measureUploadThroughSocks(port, RACE_SPEED_PROBE_BYTES, 15_000L) } catch (_: Exception) { -1.0 }
            try {
                val line = ConnectTracePure.warpConnectSummaryLine(sess?.exitCountry ?: "", sess?.exitCc ?: "", down, up, ping)
                AppLog.append(ctx, "simple", line, line)
            } catch (_: Exception) {}
        }, "warp-summary").apply { isDaemon = true; start() }
    }

}
