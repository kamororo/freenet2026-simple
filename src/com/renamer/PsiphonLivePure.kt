package com.renamer

/**
 * v1.18 (the button bug — «بازم خاموشش کردم وصل مونده» /
 * «وصل شده اما دکمه سبز نشده») — the Psiphon liveness
 * decision, pure so the JVM suite pins it.
 *
 * THE BUG (Eyyd device log, 2026-12-06): the UI state and the
 * real VPN state were decoupled in BOTH directions. The tunnel
 * came up (TUN fd=140 at 03:08:39.46, traffic verified at
 * 03:08:43.11, exit France) — and ONE SECOND later, at
 * 03:08:43.15, reconcileStalePsiphon() cleared the live status
 * («Stale Psiphon status (no VPN transport up) — cleared.»),
 * then again before each later connect summary. The button
 * could never go green on the Psiphon path, and the app's own
 * state believed «connected=false live=none» while the tunnel
 * was up — so a power tap took the CONNECT branch and started
 * a second connect over a live tunnel, and a disconnect saw
 * «no live session» and skipped the proof that the :tun
 * worker was dead.
 *
 * THE ROOT CAUSE, in two halves:
 *  1. reconcileStalePsiphon() asked WarpIdentity.isAnyVpnOn(),
 *     which checks VpnClientService.isRunning (false on the
 *     Psiphon path — the TUN is owned by PsiphonVpnService in
 *     the :psiphon process) and TRANSPORT_VPN on the ACTIVE
 *     network. The active network is per-UID: our own package
 *     is disallowed from the TUN (addDisallowedApplication),
 *     so the default network for OUR process stays WiFi and
 *     the check NEVER sees our own Psiphon TUN. The check is
 *     blind to the very tunnel it judges.
 *  2. Every state decision downstream (power-tap branch,
 *     stopAndWait's proof gate, disconnectNow's re-stop) read
 *     the same status row the blind check had just cleared.
 *
 * THE FIX — a heartbeat file as the ground truth. The
 * :psiphon service touches `psiphon_heartbeat.txt` (epoch ms)
 * the moment traffic is verified and on every passing
 * heartbeat probe (20 s cadence); it deletes the file at
 * teardown start and at run start, and the main process's
 * stop() deletes it too. A "connected|" status with a fresh
 * heartbeat is PROOF of a live, traffic-carrying tunnel and
 * must NEVER be cleared; a status whose heartbeat is stale
 * or absent is genuinely dead (the service stopped proving
 * liveness) and may be cleared. The transport check is no
 * longer a decision input for clearing — a wrongly-kept
 * stale row is far less harmful than a wrongly-cleared live
 * one (a kept row shows green on a dead tunnel until the
 * heartbeat goes stale; a cleared live row makes disconnect
 * impossible and the button permanently wrong).
 *
 * Freshness window: the heartbeat probes every 20 s and a
 * probe takes up to 5 s, so a live service touches the file
 * at least every 25 s. 45 s (2x cadence + margin) leaves room
 * for scheduling jitter and a slow probe, and still clears a
 * genuinely dead service within a minute.
 */
object PsiphonLivePure {

    /** A heartbeat younger than this means the :psiphon service
     *  is alive and its tunnel is carrying traffic right now. */
    const val HEARTBEAT_FRESH_MS = 45_000L

    /** True when the heartbeat age proves a live service. A
     *  missing file (null age — never touched, or deleted by a
     *  teardown/stop) is NOT fresh; a future timestamp (clock
     *  jump) clamps to fresh, never to stale. */
    fun isHeartbeatFresh(ageMs: Long?): Boolean {
        val age = ageMs ?: return false
        return age <= HEARTBEAT_FRESH_MS
    }

    /**
     * The reconcile decision: may a "connected|" status be
     * cleared as stale? Only when the service has stopped
     * proving liveness (heartbeat stale or absent). A fresh
     * heartbeat means the tunnel is live RIGHT NOW — clearing
     * is forbidden, whatever any transport check says.
     * A non-"connected|" status is never cleared here (the
     * "connecting|" path has its own timeout; "failed|" is a
     * verdict that survives teardown).
     */
    fun mayClearStale(status: String, heartbeatAgeMs: Long?): Boolean {
        if (!status.startsWith("connected|")) return false
        return !isHeartbeatFresh(heartbeatAgeMs)
    }

    /**
     * The power-tap branch, from reality instead of the status
     * row alone: a fresh heartbeat means a tunnel is up even
     * when the row says otherwise (a cleared row must never
     * start a second connect over a live tunnel).
     */
    fun tapBranch(busy: Boolean, statusConnected: Boolean, heartbeatAgeMs: Long?): String {
        if (busy) return "cancel"
        if (statusConnected || isHeartbeatFresh(heartbeatAgeMs)) return "disconnect"
        return "connect"
    }

    /**
     * The stopAndWait proof gate: the disconnect must PROVE
     * the :tun worker dead whenever reality says a session
     * is (or was just) up — the status row OR a fresh
     * heartbeat. Only when NEITHER says live may the stop
     * return at once (nothing to prove, instant cancel stays
     * instant).
     */
    fun needsStopProof(statusConnected: Boolean, heartbeatAgeMs: Long?): Boolean {
        if (statusConnected) return true
        return isHeartbeatFresh(heartbeatAgeMs)
    }

    /** v1.19 (audit BUG-33) — ONE shared liveness reader: a
     *  Psiphon session is live when the status row says
     *  "connected|" OR the heartbeat is fresh. Both liveness
     *  readers (ConnVerify.activeTunnel, liveSessionPassesTraffic)
     *  and liveMethod's unrecognised-tag branch use this, so a
     *  cleared row can never hide a live tunnel again. */
    fun isPsiphonLive(status: String, heartbeatAgeMs: Long?): Boolean =
        status.startsWith("connected|") || isHeartbeatFresh(heartbeatAgeMs)
}
