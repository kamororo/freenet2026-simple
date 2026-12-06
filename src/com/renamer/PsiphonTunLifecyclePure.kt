package com.renamer

/**
 * v1.11 PSIPHON TUN LIFECYCLE — pure model of PsiphonVpnService's
 * TUN / tunnel / run rules (device log 3bFt, 2026-12-05). Android-free
 * so the JVM suite can drive it; the service implements the same
 * rules with the real Android effects (Builder.establish,
 * adoptFd + close, tunnel start/stop) around them. The field names mirror
 * the service's so a pin reads as the service's rule.
 *
 * THE RULES (each is a 3bFt failure):
 *  1. ORDERING — the TUN is NEVER created before the first
 *     onConnected. Before any tunnel exists the TUN captures DNS
 *     (1.1.1.1 / 8.8.8.8 via 0.0.0.0/0) with nothing reading it,
 *     so every fronted-meek dial dies at "resolve canceled"
 *     (DNS metrics resp 0/0). tryCreateTun() refuses until
 *     everConnected.
 *  2. DETACHED FD — establish() returns a ParcelFileDescriptor;
 *     detachFd() hands the raw fd to the caller and the PFD no
 *     longer owns it, so PFD.close() closes NOTHING afterwards.
 *     Only an explicit raw-fd close releases the TUN (Tun2proxy-
 *     Client's KDoc: the caller must still close its own during
 *     teardown). closeTunFd() closes exactly one fd, exactly once,
 *     on EVERY exit path (failure, cancel, timeout, disconnect,
 *     onDestroy) — otherwise the dead TUN stays up, the VPN icon
 *     persists, and later WARP legs see "VPN on" and fail.
 *  3. SINGLE-FLIGHT — one ladder at a time. A second start while
 *     one runs supersedes it: the old gen is invalidated, and a
 *     stale ladder's fail / report / teardown is ignored
 *     (3bFt: run 1's ladder, left alive by the 60 s timeout that
 *     never stopped the service, logged "rung C" while run 2 was
 *     on rung A and killed run 2's tunnel).
 *  4. LATE CALLBACKS — a stale onExiting (from a controller already
 *     torn down) must never be mistaken for the current rung's
 *     verdict: it reports only while a wait is pending for the
 *     live gen with no verdict recorded yet. A tunnel death inside
 *     onConnected's bridge window (verdict already CONNECTED,
 *     connected flag not yet set) must FAIL the run, never be
 *     swallowed as an escalate.
 *  5. WATCHDOG — a TUN up with no established tunnel within
 *     [TUN_WATCHDOG_MS] is torn down (and the teardown is logged
 *     by the service). No "VPN on" state (TUN up OR status file
 *     saying connected) may survive a failed attempt.
 *  6. v1.12 (BSTa, 2026-12-05 — the false green): GREEN means
 *     VERIFIED TRAFFIC, never the library's "connected" alone.
 *     The library's LivenessTest is its own probe (66/46/57 KB
 *     down on all three BSTa connects) while TotalBytesTransferred
 *     stayed 0/0 — zero user bytes through tunnels the app showed
 *     green. The status file says connected ONLY after a real
 *     user-traffic probe passes through the whole path (domain-form
 *     SOCKS CONNECT for a real host, i.e. remote DNS, never an IP
 *     literal and never the LivenessTest). A failed probe fails the
 *     run loudly and tears the tunnel down. While verified, a
 *     heartbeat re-probes: the first failed probe only warns, the
 *     second consecutive failure drops green (teardown). A fresh
 *     connect over a session whose status says connected first
 *     re-probes it: traffic passing means ALREADY_CONNECTED (no
 *     fresh ladder over a live tunnel); no traffic means the stale
 *     session is torn down first. AND the re-connect hole BSTa
 *     proved: after a successful connect the ladder thread is
 *     DEAD, so the old single-flight check (ladder alive?) saw
 *     nothing to supersede — the live SESSION (TUN fd 145,
 *     tun2proxy still bridging it) was never torn down, the new
 *     start's tun2proxy start was ignored ("already running" in
 *     the :tun host), and the new TUN (fd 147, then 148) was never
 *     bridged — green, 0 bytes. A fresh start supersedes a LIVE
 *     SESSION, not just a live ladder: startRun() closes any live
 *     TUN first (counted in [tunClosedOnSupersede]).
 */
class PsiphonTunLifecyclePure {

    /** The TUN's ownership state. DETACHED_RAW_FD means establish()
     *  returned a descriptor whose fd was detached: the PFD no
     *  longer owns it, so only an explicit raw-fd close releases
     *  the TUN. */
    enum class TunState { ABSENT, OWNED_BY_PFD, DETACHED_RAW_FD }

    /** One rung's verdict, as the ladder's wait gate sees it. */
    enum class RungVerdict { NONE, CONNECTED, EXITED }

    /** What onExiting decides (the service applies the consequence:
     *  REPORTED escalates, FAIL_* tears the run down, IGNORED_*
     *  touches nothing). */
    enum class ExitVerdict {
        REPORTED, IGNORED_NOT_WAITING, IGNORED_STALE,
        IGNORED_STOPPED, FAIL_BRIDGE_WINDOW, FAIL_CONNECTED
    }

    /** Every exit path the service can take out of a run. */
    enum class ExitPath { FAILURE, CANCEL, TIMEOUT, DISCONNECT, ON_DESTROY }

    /** What a heartbeat probe decides (v1.12 rule 6): the first
     *  failed probe only warns (a transient can fail once); the
     *  second consecutive failure drops green. NOT_RUNNING is a
     *  heartbeat tick with nothing verified to guard. */
    enum class HeartbeatVerdict { STILL_GREEN, WARN_FIRST_FAILURE, DROP_GREEN, NOT_RUNNING }

    /** What a fresh connect attempt over a session whose status
     *  file already says connected decides (v1.12 rule 6): a
     *  traffic-passing session is ALREADY_CONNECTED (no fresh
     *  ladder over a live tunnel); a dead one is torn down first
     *  (STALE_TEAR_DOWN) and the fresh connect may proceed. */
    enum class ReconnectVerdict { NO_LIVE_SESSION, ALREADY_CONNECTED, STALE_TEAR_DOWN }

    companion object {
        /** TUN up with no established tunnel for this long is torn down. */
        const val TUN_WATCHDOG_MS = 10_000L
    }

    // ---- state (same names as PsiphonVpnService) ----
    var tunState: TunState = TunState.ABSENT
        private set
    /** The detached raw fd is still open (the leak: true after a
     *  stop that only closed the PFD). */
    var rawFdOpen: Boolean = false
        private set
    var pfdOpen: Boolean = false
        private set
    /** How many times the raw fd was actually closed (idempotence:
     *  at most one per fd). */
    var closeCalls: Int = 0
        private set
    /** A controller instance exists and has not been stopped. */
    var tunnelLive: Boolean = false
        private set
    /** The bridge finished and the session is up. */
    var connected: Boolean = false
        private set
    /** A tunnel has connected at least once in this run (the
     *  ordering gate: the TUN may only be created after this). */
    var everConnected: Boolean = false
        private set
    /** The status file says connected|… (what QuickConnect.
     *  liveMethod reads — a stale "connected|" reads as a live
     *  Psiphon session). v1.12: set ONLY by [markVerified], never
     *  by the bridge — the bridge alone is not proof of traffic. */
    var statusConnected: Boolean = false
        private set
    /** v1.12 rule 6 — a real user-traffic probe passed through
     *  the whole path for the live run (domain-form SOCKS
     *  CONNECT, remote DNS). Only then may the status file say
     *  connected. */
    var verified: Boolean = false
        private set
    /** v1.12 rule 6 — consecutive failed heartbeat probes for
     *  the live run (first only warns; second drops green). */
    var heartbeatFailures: Int = 0
        private set
    /** v1.12 rule 6 — how many live TUNs a fresh start had to
     *  close because the previous session outlived its ladder
     *  (BSTa: fd 145 was never closed — the ladder was dead, so
     *  the old single-flight check saw nothing to supersede). */
    var tunClosedOnSupersede: Int = 0
        private set
    var stopped: Boolean = false
        private set
    /** The run generation (bumped on every fresh start). */
    var runGen: Int = 0
        private set
    /** The gen of the currently live run (-1 = none). */
    var liveGen: Int = -1
        private set
    var ladderRunning: Boolean = false
        private set
    var waitingForRung: Boolean = false
        private set
    var rungResult: RungVerdict = RungVerdict.NONE
        private set
    var watchdogFired: Boolean = false
        private set
    /** Ordering violations attempted (tryCreateTun before any
     *  connect) — must stay 0 in every legal drive. */
    var orderingViolationAttempts: Int = 0
        private set

    /** True when [gen] is the currently live run. */
    fun isLiveRun(gen: Int): Boolean = ladderRunning && gen == runGen

    /**
     * True when a SESSION is live even though its ladder is
     * already gone (v1.12 BSTa: the ladder thread ends on a
     * successful connect, but the TUN + bridge + controller
     * stay up — that session is what a fresh start must
     * supersede, not just a live ladder).
     */
    fun sessionLive(): Boolean = connected || tunState != TunState.ABSENT

    /**
     * Single-flight start: a fresh run. When a ladder is already
     * running the old gen is invalidated (its fail / report /
     * teardown is ignored from here on) and the new gen takes over.
     * Per-run state is reset so nothing leaks across runs (the
     * 3bFt "rung C" labels were a stale ladder's currentRung).
     * v1.12 (BSTa): a LIVE SESSION's TUN is closed FIRST — a
     * fresh start over a connected session whose ladder already
     * ended (the normal case after a successful connect) must
     * never leave the old TUN up: the old fd leaked (145 was
     * never closed), the old tun2proxy kept bridging it, and the
     * new TUN was never bridged.
     */
    fun startRun(): Int {
        if (tunState != TunState.ABSENT) {
            closeTunFd()
            tunClosedOnSupersede++
        }
        runGen++
        liveGen = runGen
        ladderRunning = true
        stopped = false
        connected = false
        everConnected = false
        statusConnected = false
        verified = false
        heartbeatFailures = 0
        waitingForRung = false
        rungResult = RungVerdict.NONE
        tunnelLive = false
        return runGen
    }

    /** The ladder thread finishing: only the live gen may clear the
     *  flag — a stale ladder's exit must not clear the new run. */
    fun endRun(gen: Int) {
        if (gen == runGen) ladderRunning = false
    }

    /**
     * Rule 1 (ordering): the TUN may only be created after the first
     * onConnected. Before that it is refused (and the refusal is
     * counted). After it, the TUN is created (owned by the PFD
     * until detachFd). A second call reuses the existing TUN.
     */
    fun tryCreateTun(): Boolean {
        if (tunState != TunState.ABSENT) return true
        if (!everConnected) {
            orderingViolationAttempts++
            return false
        }
        tunState = TunState.OWNED_BY_PFD
        pfdOpen = true
        return true
    }

    /** detachFd(): the PFD hands the raw fd over and no longer owns
     *  it — from here only closeTunFd()'s raw close releases the TUN. */
    fun detachFd() {
        if (tunState == TunState.OWNED_BY_PFD) {
            tunState = TunState.DETACHED_RAW_FD
            rawFdOpen = true
        }
    }

    /**
     * Rule 2 (the leak fix): close the raw fd explicitly when it is
     * open (after detachFd the PFD close alone releases nothing),
     * else close the PFD when it still owns the fd. Idempotent:
     * a second call closes nothing and counts nothing.
     */
    fun closeTunFd(): Boolean {
        var closedAnything = false
        if (rawFdOpen) {
            rawFdOpen = false
            closeCalls++
            closedAnything = true
        }
        if (pfdOpen) {
            pfdOpen = false
            closedAnything = true
        }
        if (closedAnything) tunState = TunState.ABSENT
        return closedAnything
    }

    /** The ladder starts waiting for one rung's verdict. */
    fun beginWait(gen: Int): Boolean {
        if (gen != runGen || stopped) return false
        waitingForRung = true
        rungResult = RungVerdict.NONE
        return true
    }

    /**
     * Rule 4 (late callbacks): a verdict is recorded only while a
     * wait is actually pending, for the live gen, with no verdict
     * recorded yet. Anything else is a late / stale callback and is
     * ignored.
     */
    fun reportRung(gen: Int, result: RungVerdict): Boolean {
        if (!waitingForRung) return false
        if (gen != runGen) return false
        if (rungResult != RungVerdict.NONE) return false
        rungResult = result
        return true
    }

    /** The ladder's wait returning: the wait is consumed (a later
     *  callback can no longer report for this rung). */
    fun consumeWait(gen: Int): RungVerdict {
        waitingForRung = false
        return if (gen == runGen) rungResult else RungVerdict.NONE
    }

    /** A controller instance was started for this run's gen. */
    fun onTunnelStarted(gen: Int) {
        if (gen == runGen) tunnelLive = true
    }

    /** A controller instance was stopped (its handle is gone). */
    fun onTunnelStopped() {
        tunnelLive = false
    }

    /**
     * onConnected: the upstream tunnel is ready. The ladder's wait
     * is released with CONNECTED; the TUN is then created (rule 1)
     * and bridged. Returns false when this onConnected belongs to a
     * superseded run (its gen is stale) or no tunnel is live.
     */
    fun onConnected(gen: Int): Boolean {
        if (gen != runGen || stopped || !tunnelLive) return false
        everConnected = true
        reportRung(gen, RungVerdict.CONNECTED)
        return true
    }

    /**
     * The bridge after onConnected: create the TUN (rule 1) and mark
     * the session connected. Returns false when the TUN could not be
     * created (ordering refusal — the caller fails the run).
     * v1.12: the bridge sets [connected] (the session exists) but
     * NOT [statusConnected] — the status file says connected only
     * after [markVerified] (a real user-traffic probe passed). The
     * bridge alone is not proof of traffic (BSTa: three bridges,
     * 0 user bytes, green).
     */
    fun bridgeTun(): Boolean {
        if (!tryCreateTun()) return false
        detachFd()
        connected = true
        return true
    }

    /**
     * v1.12 rule 6 — the traffic gate: only after a real
     * user-traffic probe passed through the whole path (domain-form
     * SOCKS CONNECT for a real host, i.e. remote DNS — never an IP
     * literal, never the library's LivenessTest) may the status
     * file say connected. Requires a live connected run; a stale
     * or stopped run can never verify. Returns false otherwise.
     */
    fun markVerified(): Boolean {
        if (stopped || !connected || !tunnelLive) return false
        verified = true
        statusConnected = true
        return true
    }

    /** v1.12 rule 6 — the probe failed: the run fails loudly (the
     *  caller tears the tunnel down); the status never said
     *  connected, so no green ever showed. */
    fun verifyFailed() {
        stopRun()
    }

    /**
     * v1.12 rule 6 — one heartbeat tick while verified: [probeOk]
     * is whether a fresh traffic probe just passed. A pass resets
     * the failure count; the first consecutive failure only warns;
     * the second tears the run down (green drops by itself).
     * NOT_RUNNING when nothing verified is left to guard.
     */
    fun heartbeatTick(probeOk: Boolean): HeartbeatVerdict {
        if (!verified || !connected || stopped) return HeartbeatVerdict.NOT_RUNNING
        if (probeOk) {
            heartbeatFailures = 0
            return HeartbeatVerdict.STILL_GREEN
        }
        heartbeatFailures++
        if (heartbeatFailures == 1) return HeartbeatVerdict.WARN_FIRST_FAILURE
        stopRun()
        return HeartbeatVerdict.DROP_GREEN
    }

    /**
     * v1.12 rule 6 — a fresh connect attempt over a session whose
     * status file already says connected: [trafficPasses] is a
     * fresh probe through the live session. Passing traffic means
     * ALREADY_CONNECTED (no fresh ladder over a live tunnel);
     * dead traffic tears the stale session down first
     * (STALE_TEAR_DOWN) and the fresh connect may proceed.
     */
    fun connectAttemptWhileLive(trafficPasses: Boolean): ReconnectVerdict {
        if (!statusConnected) return ReconnectVerdict.NO_LIVE_SESSION
        if (trafficPasses) return ReconnectVerdict.ALREADY_CONNECTED
        stopRun()
        return ReconnectVerdict.STALE_TEAR_DOWN
    }

    /**
     * onExiting, with the service's guards. [tunnelHandleLive] is
     * whether the service still holds a controller handle: a
     * controller we already tore down (handle nulled before
     * stopping) reports a stale exit that must be ignored.
     */
    fun onExiting(gen: Int, tunnelHandleLive: Boolean): ExitVerdict {
        if (stopped) return ExitVerdict.IGNORED_STOPPED
        if (!tunnelHandleLive) return ExitVerdict.IGNORED_STALE
        tunnelLive = false
        if (!connected) {
            // The bridge window: the ladder already holds a
            // CONNECTED verdict, so a rung report would be
            // swallowed (the wait is over) — the death must fail
            // the run instead, or the bridge would route into a
            // dead SOCKS.
            if (rungResult == RungVerdict.CONNECTED) return ExitVerdict.FAIL_BRIDGE_WINDOW
            return if (reportRung(gen, RungVerdict.EXITED)) ExitVerdict.REPORTED
            else ExitVerdict.IGNORED_NOT_WAITING
        }
        return ExitVerdict.FAIL_CONNECTED
    }

    /**
     * Rule 5 (watchdog): a TUN up with no established tunnel is
     * torn down. Fires only for the TUN / run it was armed for
     * (the service stamps the fd + gen); a healthy tunnel disarms it.
     */
    fun watchdogCheck(): Boolean {
        if (tunState == TunState.ABSENT) return false
        if (connected && tunnelLive) return false
        watchdogFired = true
        stopRun()
        return true
    }

    /**
     * Rule 3 (single-flight): a stale ladder's failure is ignored —
     * it must never tear down the run that superseded it.
     */
    fun failRun(gen: Int): Boolean {
        if (gen != runGen) return false
        stopRun()
        return true
    }

    /**
     * Full teardown (fail / stop / disconnect / destroy): the
     * controller stops, the TUN fd is closed (rule 2), the wait is
     * released, and no "connected" state survives. Idempotent.
     */
    fun stopRun() {
        if (stopped && tunState == TunState.ABSENT && !statusConnected) return
        stopped = true
        waitingForRung = false
        tunnelLive = false
        connected = false
        statusConnected = false
        verified = false
        heartbeatFailures = 0
        closeTunFd()
    }

    /** Rule 5 (no "VPN on" survives): the TUN is down AND the status
     *  file no longer says connected. */
    fun vpnOn(): Boolean = tunState != TunState.ABSENT || statusConnected

    /** One exit path's teardown (all five funnel to stopRun). */
    fun tearDownForExit(@Suppress("UNUSED_PARAMETER") path: ExitPath) {
        stopRun()
    }
}
