package com.renamer

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * v1.9 PSIPHON — connect entry point, called from SimpleConnect.
 *
 * FLOW (copied from MLM startChainTunnel / Asha startChainTunnel,
 * adapted to this tree's WARP leg):
 *  1. Log the connect-start line (mode psiphon + chain composition).
 *  2. Library gate: if the psiphontunnel classes are not on the
 *     classpath yet, log the pending state and return false — the APK
 *     must never pretend Psiphon connected.
 *  3. CHAIN: raise the WARP leg FIRST and WAIT for it — the aether
 *     session is SOCKS-only by construction (AetherBridge has no TUN
 *     code; the Xray TUN belongs to the standalone-WARP path and is
 *     never created for the leg, exactly like MLM/Asha raising their
 *     Rust core in proxy mode with no tun_fd). The leg's SOCKS is
 *     127.0.0.1:1819 (AetherBridge.SESSION_SOCKS_PORT).
 *  4. Start the :psiphon service (string ComponentName — no
 *     compile-time reference to the service class, which lands with
 *     the library step) with the config JSON + mode extras.
 *  5. Poll the status the service writes into a PLAIN FILE
 *     ("psiphon_status.txt" in filesDir) until the connect
 *     timeout — NEVER SharedPreferences across processes:
 *     v1.9's prefs poll could never see the :psiphon process's
 *     verdict (MODE_PRIVATE prefs are cached per process, so
 *     the main process's getString never reloads the file and
 *     its own appends overwrite the service's lines — the
 *     2026-12-05 device log shows ZERO service lines for
 *     exactly this reason, and a connected Psiphon would still
 *     have timed out). The file is the authoritative channel;
 *     the prefs copy is kept only for pre-fix leftovers.
 *     Each poll also drains the service's own log file
 *     ("psiphon_service.log") into AppLog, so the service's
 *     rung/dial lines appear in the pasted device log.
 *  6. On connected: emit the ONE line that proves the mode
 *     (ConnectTracePure.psiphonConnectedLine) + the exit-verification
 *     line, save the exit region, return true.
 *     On timeout the line carries the last known state the
 *     service reported (never a bare timeout).
 *
 * v1.12 (BSTa): "connected" in the status file now means
 * VERIFIED — the service writes it only after a real-traffic
 * probe passes through the whole path (see PsiphonVpnService).
 * connect() also guards its entry: a status file that already
 * says connected| is probed first (already-connected returns
 * true; a stale one is stopped before a fresh connect).
 * v1.12 (CxkM): the last VERIFIED server is recorded
 * ([recordLastServer] / [readLastServer]) so the next run can
 * audit whether the library moved it to front, and the connect
 * start logs the scanner values it dials with in one line.
 *
 * v1.14: EVERY Psiphon run is chained — hop 1 is the WARP leg,
 * hop 2 is Psiphon. The standalone dial path is REMOVED (it
 * timed out at 60 s with zero tunnels on the PfbW device log —
 * the chain connected in 15.41 s; the direct dial has no working
 * route on this network, so keeping it only wasted the user's
 * time). [connect] takes no chain flag: the upstream is always
 * "socks5://127.0.0.1:1819". The WARP leg rotates gateways
 * (ChainLegRotation) — a gateway whose session fails is marked
 * bad and the leg moves to the next ranked gateway instead of
 * re-dialling the same one (the PfbW JP failure: the same
 * gateway retried, then the chain aborted without trying
 * another gateway).
 *
 * v1.21 (user order 2026-12-06 ~13:19): the v1.14 rule is
 * SUPERSEDED — the chain is now per-method. ONLY the direct
 * method chains (hop 1 WARP, hop 2 Psiphon); CDN fronting and
 * conduit dial DIRECT (no leg, upstream ""). The user proved
 * the old rule wrong on device: with method=cdn and a provider
 * picked, every connect still rode the chain and Akamai won
 * every time. RISK, recorded honestly: history says standalone
 * Psiphon failed on this network where chained worked — a
 * direct CDN dial that fails on device must fail VISIBLY, never
 * silently re-chain. [connectOneMethod] logs the dial path
 * (chained vs direct) at every connect start.
 *
 * The :psiphon service itself (HostService callbacks, ladder, region
 * phase, TUN + tun2socks bridge) lives in
 * `psiphon-pending/PsiphonVpnService.kt` until the library step lands.
 */
object PsiphonConnect {

    /** Psiphon connect cap (v1.22 CORRECTION — was 120 s):
     *  the ceiling over the longest run. The cdn method
     *  timeout is 240 s (watchdog 248 s), so the cap must
     *  exceed 248 s; direct (53 s) and conduit (98 s)
     *  watchdogs are unchanged, so their behaviour is
     *  unchanged — the cap is a ceiling, not a target. The
     *  run stays cancellable (the wait loop checks
     *  SimpleConnect.cancelled every poll and stops the
     *  service) and fails visibly at the cap, never hanging
     *  the UI forever. */
    const val CONNECT_TIMEOUT_MS = 260_000L
    /** v1.25 (item 9): 500 -> 200 ms — green is noticed <= 200 ms
     *  after `connected|` instead of <= 500 ms. The poll loop only
     *  reads the status file + drains the log, so the extra
     *  cadence costs nothing measurable. */
    private const val POLL_MS = 200L
    private const val STATUS_KEY = "psiphon_status"
    /** Warn once when the service has not reported start. */
    private const val SERVICE_START_WARN_MS = 5_000L

    /**
     * Cross-process channel (v1.9-fix). Both files live in
     * filesDir, which the :psiphon process shares (same UID,
     * same files) — a plain file is visible to the other
     * process the moment it is written, unlike
     * SharedPreferences (MODE_PRIVATE: cached per process,
     * never reloaded, and each side's read-modify-write
     * erases the other's lines).
     *
     * psiphon_status.txt — ONE line, the latest state:
     *   "connecting|<step>" (service progress),
     *   "connected|<country>|<code>" / "failed|<reason>".
     * psiphon_service.log — the service's own log lines,
     *   appended by the service, drained by the main process
     *   into AppLog (see [drainServiceLog]).
     */
    const val STATUS_FILE = "psiphon_status.txt"
    const val SERVICE_LOG_FILE = "psiphon_service.log"
    private val fileLock = Any()

    private fun statusFile(ctx: Context) = java.io.File(ctx.filesDir, STATUS_FILE)
    private fun serviceLogFile(ctx: Context) = java.io.File(ctx.filesDir, SERVICE_LOG_FILE)

    /** The :psiphon service class name (string — no compile-time dep). */
    const val SERVICE_CLASS = "com.renamer.PsiphonVpnService"

    /** WARP leg SOCKS for the chain (AetherBridge session port). */
    const val WARP_LEG_SOCKS = "127.0.0.1:1819"

    /** v1.21 — the last connect's VISIBLE failure reason, in
     *  Persian, for the home page to show (status line + toast)
     *  instead of the generic «ناموفق بود». Set only by the
     *  provider fail-fast (a specific provider pick with zero
     *  working candidates); cleared at every connect start.
     *  Empty means "no specific reason" — the generic line. */
    @Volatile
    var lastFailureUserText: String = ""
        private set

    /** v1.30: SimpleConnect sets the failure line for a WARP build
     *  that failed (bounded) and clears it at every home tap. */
    fun setFailureUserText(text: String) { lastFailureUserText = text }

    /**
     * v1.39 (J) — the failed-connect-with-user-values dialog state.
     * Set ONLY after a whole tap failed while the dial used
     * user-entered values AND a bounded re-check confirmed none
     * of them still verifies ([PsiphonAutoScanner.reverifyUserPairs]).
     * [pendingUserValuesDialogFa] is the Persian dialog text
     * (empty = no dialog owed); [pendingUserValuesDialogProvider]
     * names the exact section (akamai/fastly/bunny/cdnedge).
     * SimpleHomeActivity reads both after the connect outcome and
     * shows the dialog. Confirm → the activity runs the auto-scan
     * for that section, then calls [replaceUserValuesWithScan]
     * (scan results REPLACE the user's values, tested-only rules
     * apply). Cancel → [dismissUserValuesDialog] (the user's
     * entered values stay byte-identical — nothing is written).
     */
    @Volatile
    var pendingUserValuesDialogFa: String = ""
    @Volatile
    var pendingUserValuesDialogProvider: String = ""

    /** v1.39 (J) — true when the last attempt's dial was led by
     *  user-entered pairs, with the provider + user pairs that
     *  were used (for the post-failure re-check). */
    @Volatile
    var lastAttemptUsedUserValues: Boolean = false
    @Volatile
    var lastAttemptProvider: String = ""
    @Volatile
    var lastAttemptUserPairs: List<PsiphonConfigPure.VerifiedSniPair> = emptyList()

    /** v1.44 (Feature 4, winner lock) — true when the last
     *  attempt's dial was LED by the saved winner (the winner
     *  was first in the map). Read by [clearWinnerIfLed]:
     *  a winner-led dial that fails clears the winner for
     *  this network so the retry re-scans. False when user
     *  values governed the dial (the winner never led). */
    @Volatile
    var lastAttemptWinnerLed: Boolean = false

    /** v1.45 (Fix 1) — true when this dial took the winner
     *  direct-dial path (single candidate, no scan/verify).
     *  Read by [clearWinnerIfLed]: a direct dial that fails
     *  clears the winner's ENTRY slot too (the retry falls
     *  back to the normal scan+ladder path). */
    @Volatile
    var lastAttemptDirectDial: Boolean = false

    /** v1.45 (Fix 1) — the meekHostHeader of the last
     *  ConnectedServer line drained in THIS dial's wait loop.
     *  It identifies the dialled entry, whose hex is saved
     *  next to the winner in the connected branch. Only the
     *  wait loop writes it (the pre-start drain is the
     *  previous run's log and must not poison it). */
    @Volatile
    var lastConnectedHostHeader: String = ""

    /** v1.39 (J/c) — Confirm: the scan's result for [provider]
     *  (the scan store) REPLACES the user's entered values for
     *  that section. Called by the activity AFTER it ran the
     *  auto-scan for the section. */
    fun replaceUserValuesWithScan(ctx: Context, provider: String) {
        try {
            val scanned = PsiphonOptions.cdnEdgeIpsForProvider(ctx, provider)
            PsiphonOptions.setUserEdgeIpsForProvider(ctx, provider, scanned)
        } catch (_: Exception) {}
        pendingUserValuesDialogFa = ""
        pendingUserValuesDialogProvider = ""
    }

    /** v1.39 (J/d) — Cancel: the dialog is dismissed and the user's
     *  entered values stay completely unchanged. */
    fun dismissUserValuesDialog() {
        pendingUserValuesDialogFa = ""
        pendingUserValuesDialogProvider = ""
    }

    /** The status, read FRESH from the file on every call (the
     *  poll loop depends on this — a cached read would never
     *  see the service's verdict). Prefs are only the fallback
     *  for a status written before this fix. */
    fun status(ctx: Context): String {
        try {
            val f = statusFile(ctx)
            if (f.exists()) {
                val line = f.readText().trim().lineSequence().firstOrNull() ?: ""
                if (line.isNotBlank()) return line
            }
        } catch (_: Exception) {}
        return try {
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .getString(STATUS_KEY, "") ?: ""
        } catch (_: Exception) { "" }
    }

    /** Write the status to the file (authoritative) AND prefs
     *  (compat — pre-fix readers). Called from both processes;
     *  the file write is what the other process reads. */
    fun setStatus(ctx: Context, v: String) {
        try { synchronized(fileLock) { statusFile(ctx).writeText(v) } } catch (_: Exception) {}
        try {
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .edit().putString(STATUS_KEY, v).apply()
        } catch (_: Exception) {}
    }

    /** Clear the status (disconnect path): file + prefs. */
    fun clearStatus(ctx: Context) {
        try { synchronized(fileLock) { statusFile(ctx).delete() } } catch (_: Exception) {}
        try {
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .edit().putString(STATUS_KEY, "").apply()
        } catch (_: Exception) {}
    }

    /**
     * v1.16 (item 5) — the tun-stopped marker: the :psiphon
     * service writes it at the END of its teardown (after the
     * :tun stop-and-wait) and deletes it at teardown start.
     * The main process's disconnect wait ([stopAndWait]) polls
     * for a marker NEWER than its stop request — that is the
     * proof the :tun worker is dead (or the process gone)
     * before the UI reports disconnected. Content:
     * "<timestampMs> <proven|unproven>". The file lives in
     * filesDir so both processes see the same copy (prefs are
     * cached per process and cannot carry this).
     */
    const val TUN_STOPPED_FILE = "psiphon_tun_stopped"

    fun writeTunStoppedMarker(ctx: Context, proven: Boolean) {
        try {
            java.io.File(ctx.filesDir, TUN_STOPPED_FILE)
                .writeText("${System.currentTimeMillis()} ${if (proven) "proven" else "unproven"}")
        } catch (_: Exception) {}
    }

    fun deleteTunStoppedMarker(ctx: Context) {
        try { java.io.File(ctx.filesDir, TUN_STOPPED_FILE).delete() } catch (_: Exception) {}
    }

    /** The marker's timestamp, 0 when absent/unreadable. */
    fun readTunStoppedMarkerMs(ctx: Context): Long {
        return try {
            val text = java.io.File(ctx.filesDir, TUN_STOPPED_FILE).readText().trim()
            text.split(Regex("\\s+")).firstOrNull()?.toLongOrNull() ?: 0L
        } catch (_: Exception) { 0L }
    }

    /** The marker's raw content ("<ms> proven|unproven"), null when absent/unreadable. */
    fun readTunStoppedMarkerContent(ctx: Context): String? {
        return try {
            java.io.File(ctx.filesDir, TUN_STOPPED_FILE).readText().trim().takeIf { it.isNotEmpty() }
        } catch (_: Exception) { null }
    }

    /**
     * v1.18 (the button bug) — the Psiphon liveness heartbeat.
     * The :psiphon service touches `psiphon_heartbeat.txt`
     * (epoch ms) the moment traffic is verified and on every
     * passing heartbeat probe (20 s cadence); it deletes the
     * file at teardown start and at run start, and [stop]
     * deletes it too. The file lives in filesDir so both
     * processes see the same copy (prefs are cached per
     * process and cannot carry this). The decision itself
     * lives in [PsiphonLivePure]: fresh (<= 45 s) means the
     * service is alive and its tunnel carries traffic RIGHT
     * NOW; stale or absent means it stopped proving liveness.
     * The heartbeat is the ONLY ground truth the main process
     * has for the Psiphon tunnel — the transport check
     * (isAnyVpnOn) is blind to it (per-UID activeNetwork +
     * our package disallowed from the TUN), which is exactly
     * how the Eyyd log's live status got cleared 1 s after
     * traffic verification.
     */
    const val HEARTBEAT_FILE = "psiphon_heartbeat.txt"

    /** Touch the heartbeat (the :psiphon service, at verify + on each passing probe).
     *  v1.19 (audit BUG-32): atomic — write to a temp file and rename,
     *  so a reader can never see a half-written (unparseable) value. */
    fun touchHeartbeat(ctx: Context) {
        try {
            val dir = ctx.filesDir
            val tmp = java.io.File(dir, "$HEARTBEAT_FILE.tmp")
            tmp.writeText(System.currentTimeMillis().toString())
            tmp.renameTo(java.io.File(dir, HEARTBEAT_FILE))
        } catch (_: Exception) {
            try {
                java.io.File(ctx.filesDir, HEARTBEAT_FILE)
                    .writeText(System.currentTimeMillis().toString())
            } catch (_: Exception) {}
        }
    }

    /** Delete the heartbeat (teardown start, run start, stop). */
    fun deleteHeartbeat(ctx: Context) {
        try { java.io.File(ctx.filesDir, HEARTBEAT_FILE).delete() } catch (_: Exception) {}
    }

    /** The heartbeat's age in ms, null when absent/unreadable. A
     *  future timestamp (clock jump) clamps to 0 — fresh, never
     *  stale. */
    fun heartbeatAgeMs(ctx: Context, nowMs: Long = System.currentTimeMillis()): Long? {
        return try {
            val text = java.io.File(ctx.filesDir, HEARTBEAT_FILE).readText().trim()
            val ms = text.toLongOrNull() ?: return null
            maxOf(0L, nowMs - ms)
        } catch (_: Exception) { null }
    }

    /** True when the :psiphon service proved liveness recently. */
    fun isHeartbeatFresh(ctx: Context, nowMs: Long = System.currentTimeMillis()): Boolean =
        PsiphonLivePure.isHeartbeatFresh(heartbeatAgeMs(ctx, nowMs))

    /**
     * v1.40 (#1) — the judge / live-bytes signals
     * (JudgeSignalPure). The :psiphon service writes them; the
     * main process's tier wait polls them. Same shape as the
     * heartbeat (atomic tmp+rename, files in filesDir, shared
     * across processes). A signal is honoured ONLY for the run
     * that wrote it — the content is "gen|invocation|…" and the
     * wait loop matches on ITS OWN invocation, so a stale file
     * from a previous run can never extend a new tier's
     * deadline. Both files are deleted at every fresh run start
     * (the service's startRun, like deleteHeartbeat).
     */
    fun writeJudgingSignal(ctx: Context, gen: Int, invocationId: Long, startedMs: Long = System.currentTimeMillis()) {
        try {
            val dir = ctx.filesDir
            val tmp = java.io.File(dir, "${JudgeSignalPure.JUDGING_FILE}.tmp")
            tmp.writeText(JudgeSignalPure.judgingContent(gen, invocationId, startedMs))
            tmp.renameTo(java.io.File(dir, JudgeSignalPure.JUDGING_FILE))
        } catch (_: Exception) {}
    }

    fun writeLiveBytesSignal(ctx: Context, gen: Int, invocationId: Long, received: Long, sent: Long, atMs: Long = System.currentTimeMillis()) {
        try {
            val dir = ctx.filesDir
            val tmp = java.io.File(dir, "${JudgeSignalPure.LIVE_BYTES_FILE}.tmp")
            tmp.writeText(JudgeSignalPure.liveBytesContent(gen, invocationId, received, sent, atMs))
            tmp.renameTo(java.io.File(dir, JudgeSignalPure.LIVE_BYTES_FILE))
        } catch (_: Exception) {}
    }

    /** Delete both judge signals (run start, teardown). */
    fun deleteJudgeSignals(ctx: Context) {
        try { java.io.File(ctx.filesDir, JudgeSignalPure.JUDGING_FILE).delete() } catch (_: Exception) {}
        try { java.io.File(ctx.filesDir, JudgeSignalPure.LIVE_BYTES_FILE).delete() } catch (_: Exception) {}
    }

    /** The judging signal's run identity, null when absent/unreadable. */
    fun judgingSignal(ctx: Context): JudgeGenPure.RunIdentity? {
        return try {
            val text = java.io.File(ctx.filesDir, JudgeSignalPure.JUDGING_FILE).readText()
            JudgeSignalPure.parseJudging(text)
        } catch (_: Exception) { null }
    }

    /** The live-bytes signal (identity + received + sent), null when absent/unreadable. */
    fun liveBytesSignal(ctx: Context): Triple<JudgeGenPure.RunIdentity, Long, Long>? {
        return try {
            val text = java.io.File(ctx.filesDir, JudgeSignalPure.LIVE_BYTES_FILE).readText()
            JudgeSignalPure.parseLiveBytes(text)
        } catch (_: Exception) { null }
    }

    /**
     * v1.16 (item 5) — disconnect with PROOF the :tun worker
     * is dead. Calls [stop], then — only when a live Psiphon
     * session was up (status "connected|…") — polls for a
     * tun-stopped marker newer than the stop request, up to
     * [timeoutMs]. Returns true when the worker is proven
     * dead (or no live session existed), false on timeout —
     * the disconnect proceeds anyway (bounded, never hangs)
     * but the missing proof is logged. Must be called OFF the
     * main thread (it sleeps). When no live session existed
     * there is nothing to prove and it returns at once.
     *
     * v1.17 item 2 — the proof is the marker's CONTENT, not
     * just its timestamp: an "unproven" marker (the teardown
     * timed out and the worker may still be alive) does NOT
     * count. On timeout or an unproven marker the stop is
     * retried ONCE (second stop + up to 5 s wait for a fresh
     * marker) and the failure is logged loudly — the v1.16
     * timestamp-only poll let an unproven stop pass as proven.
     * The content decision lives in
     * [TunStopHandshakePure.markerProven].
     *
     * v1.18 (the button bug) — the poll gate is REALITY, not
     * the status row alone: the row may already have been
     * cleared (the v1.17 reconcile cleared live rows — Eyyd),
     * so the gate is the row OR a fresh heartbeat
     * ([PsiphonLivePure.needsStopProof]). A disconnect must
     * PROVE the :tun worker dead whenever a session is (or
     * was just) up; only when NEITHER says live may the stop
     * return at once (nothing to prove, instant cancel stays
     * instant). The liveness is read BEFORE [stop] — stop
     * deletes the heartbeat file.
     */
    /** v1.19 (user TOP priority — the VPN icon stays after disconnect;
     *  audit BUG-04/BUG-10) — disconnect with PROOF the SYSTEM VPN is
     *  gone, not just the :tun worker. The proof is
     *  [DisconnectProofPure]: a fresh "proven" marker (written only
     *  AFTER closeTunFd + stopForeground/stopSelf) AND the :psiphon
     *  service dead AND the heartbeat absent — or, for a crashed
     *  service that never wrote a marker, service dead AND no VPN
     *  transport on any network AND heartbeat absent. A service that
     *  already died returns proven at once (BUG-10: the old code
     *  burned 15 s + 5 s waiting for a marker a crashed service
     *  never writes). On an unproven stop the service log is drained
     *  (the old code never read it — the disconnect path had zero
     *  evidence about the TUN close / service death), the stop is
     *  re-issued once, a bounded 2–3 s grace re-probes reality, and
     *  only a PROVEN stop returns true. */
    fun stopAndWait(ctx: Context, timeoutMs: Long = 15_000L): Boolean {
        val startedAt = System.currentTimeMillis()
        val live = status(ctx).startsWith("connected|") || isHeartbeatFresh(ctx, startedAt)
        stop(ctx)
        if (!live) return true
        // BUG-10: a service that already died has nothing to wait
        // for — a crashed service never writes a marker.
        if (isPsiphonServiceDead(ctx)) {
            logDisconnectProof(ctx, startedAt, "service already dead")
            return isDisconnectProven(ctx, startedAt)
        }
        if (waitForProvenMarker(ctx, startedAt, timeoutMs) && isDisconnectProven(ctx, startedAt)) {
            logDisconnectProof(ctx, startedAt, "proven")
            return true
        }
        // Timeout or unproven: drain the service log (the evidence
        // the old code never read), log loudly, retry the stop once.
        try {
            val (tail, _) = drainServiceLog(ctx, 0)
            for (line in tail) AppLog.append(ctx, "psiphon", line, line)
        } catch (_: Exception) {}
        try {
            AppLog.append(ctx, "psiphon",
                "توقف سایفون اثبات نشد (نشانگر «proven» نیامد) — توقف دوباره صادر شد.",
                "Psiphon stop NOT proven (no \"proven\" marker) — re-issuing the stop once.")
        } catch (_: Exception) {}
        stop(ctx)
        if (waitForProvenMarker(ctx, startedAt, 5_000L) && isDisconnectProven(ctx, startedAt)) {
            logDisconnectProof(ctx, startedAt, "proven on retry")
            return true
        }
        // Bounded grace, then a final reality re-probe: the marker
        // may have been missed while the service still died cleanly.
        try { Thread.sleep(2_500) } catch (_: InterruptedException) {}
        if (isDisconnectProven(ctx, startedAt)) {
            logDisconnectProof(ctx, startedAt, "proven by reality after grace")
            return true
        }
        try {
            AppLog.append(ctx, "psiphon",
                "توقف سایفون بعد از تلاش دوم هم اثبات نشد — ممکن است آیکون VPN در نوار وضعیت بماند.",
                "Psiphon stop still NOT proven after the second stop — the VPN icon may stay in the status bar.")
        } catch (_: Exception) {}
        return false
    }

    /** Is the :psiphon service running? (ActivityManager running
     *  services — the service-dead half of the disconnect proof.) */
    fun isPsiphonServiceDead(ctx: Context): Boolean {
        return try {
            val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                ?: return false
            val services = am.getRunningServices(Int.MAX_VALUE) ?: return false
            services.none { it.service.className == SERVICE_CLASS }
        } catch (_: Exception) { false }
    }

    /** Is any VPN transport present on ANY network? (The per-UID
     *  activeNetwork never shows our own TUN — getAllNetworks is
     *  the correct call. Logged as evidence; a second VPN app's
     *  TUN would also show here, so this is a soft signal, not
     *  the only gate.) */
    fun isVpnTransportGone(ctx: Context): Boolean {
        return try {
            val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return false
            val networks = cm.allNetworks ?: return false
            networks.none { net ->
                val caps = cm.getNetworkCapabilities(net)
                caps?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: Exception) { false }
    }

    /** The four proof inputs, read fresh from the system. */
    fun disconnectProofInputs(ctx: Context, sinceMs: Long): DisconnectProofPure.ProofInputs {
        // v1.43 (B14): a marker written by ANOTHER run's teardown (a
        // superseded run's late marker) never proves this stop.
        val marker = TeardownMarkerPure.provenFor(readTunStoppedMarkerContent(ctx), sinceMs, lastStartedInvocation)
        val serviceDead = isPsiphonServiceDead(ctx)
        val vpnGone = isVpnTransportGone(ctx)
        val heartbeatAbsent = !isHeartbeatFresh(ctx)
        return DisconnectProofPure.ProofInputs(marker, serviceDead, vpnGone, heartbeatAbsent)
    }

    /** The disconnect is proven when the proof inputs say so
     *  (see DisconnectProofPure). */
    fun isDisconnectProven(ctx: Context, sinceMs: Long): Boolean =
        DisconnectProofPure.isProven(disconnectProofInputs(ctx, sinceMs))

    /** One log line with the full proof (all four inputs), so the
     *  next device log PROVES the icon is gone — not just the
     *  worker dead. */
    fun logDisconnectProof(ctx: Context, sinceMs: Long, how: String) {
        try {
            val inputs = disconnectProofInputs(ctx, sinceMs)
            val missing = DisconnectProofPure.missingReasons(inputs)
            AppLog.append(ctx, "psiphon",
                "قطع سایفون اثبات شد ($how): نشانگر=${inputs.markerProven}، سرویس مرده=${inputs.serviceDead}، " +
                    "ترانسپورت VPN نیست=${inputs.vpnTransportGone}، ضربان قلب نیست=${inputs.heartbeatAbsent}" +
                    (if (missing.isNotEmpty()) " — کمبود: ${missing.joinToString("، ")}" else ""),
                "Psiphon disconnect proven ($how): marker=${inputs.markerProven}, serviceDead=${inputs.serviceDead}, " +
                    "vpnTransportGone=${inputs.vpnTransportGone}, heartbeatAbsent=${inputs.heartbeatAbsent}" +
                    (if (missing.isNotEmpty()) " — missing: ${missing.joinToString(", ")}" else ""))
        } catch (_: Exception) {}
    }

    /** Poll for a fresh PROVEN stop marker until [budgetMs] elapses. */
    private fun waitForProvenMarker(ctx: Context, sinceMs: Long, budgetMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + budgetMs
        while (System.currentTimeMillis() < deadline) {
            if (TeardownMarkerPure.provenFor(readTunStoppedMarkerContent(ctx), sinceMs, lastStartedInvocation)) return true
            try { Thread.sleep(200) } catch (_: InterruptedException) { return false }
        }
        return false
    }

    /**
     * Clear the status ONLY while it is still "connecting|…"
     * (v1.9-fix — the service's own teardown must never erase
     * a terminal verdict). The old stopPsiphon() wrote "" right
     * after fail() wrote "failed|reason" — microseconds later,
     * on the same thread — so the main poll (500 ms cadence)
     * could essentially NEVER observe "failed|" and every
     * service-side failure decayed into a bare 60 s timeout.
     * A "connected|"/"failed|" verdict survives teardown and
     * is cleared only by the next connect or the main
     * disconnect path ([clearStatus]).
     */
    fun clearConnectingStatus(ctx: Context) {
        try {
            synchronized(fileLock) {
                val cur = try { statusFile(ctx).readText().trim() } catch (_: Exception) { "" }
                if (cur.startsWith("connecting|")) statusFile(ctx).delete()
            }
        } catch (_: Exception) {}
        try {
            val sp = ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
            if ((sp.getString(STATUS_KEY, "") ?: "").startsWith("connecting|")) {
                sp.edit().putString(STATUS_KEY, "").apply()
            }
        } catch (_: Exception) {}
    }

    /**
     * Service progress (called by the :psiphon service at every
     * ladder step). Writes "connecting|<step>" — but NEVER over
     * a terminal verdict: once the file says connected/failed,
     * progress stops (a late step must not resurrect a dead run).
     */
    fun setProgress(ctx: Context, step: String) {
        try {
            synchronized(fileLock) {
                val cur = try { statusFile(ctx).readText().trim() } catch (_: Exception) { "" }
                if (cur.startsWith("connected|") || cur.startsWith("failed|")) return
                statusFile(ctx).writeText("connecting|$step")
            }
        } catch (_: Exception) {}
    }

    /** The latest progress step the service reported ("" when
     *  it never reported start — the timeout line says so). */
    fun lastProgress(ctx: Context): String {
        val s = status(ctx)
        return if (s.startsWith("connecting|")) s.removePrefix("connecting|") else ""
    }

    /**
     * Drain the service's log file: lines beyond [drained]
     * (the caller's count from the previous drain). The service
     * truncates the file at each start, so a SHORTER file means
     * a fresh run — reset to 0 instead of skipping lines.
     * Returns (new lines, new drained count).
     */
    fun drainServiceLog(ctx: Context, drained: Int): Pair<List<String>, Int> {
        return try {
            val lines = serviceLogFile(ctx).readLines().filter { it.isNotBlank() }
            val from = if (lines.size < drained) 0 else drained
            lines.drop(from) to lines.size
        } catch (_: Exception) {
            emptyList<String>() to drained
        }
    }

    /**
     * v1.12 (CxkM item 3) — the last server that carried a
     * VERIFIED session. One line in filesDir
     * ("psiphon_last_server.txt", shared across processes like
     * the status file): `id|region|protocol|rung|timestampMs`.
     * Written by the :psiphon service only after the traffic
     * probe passes — a connect that never verified never
     * records. Read by the next run's ladder to audit whether
     * the library moved it to front (the datastore itself is
     * library-owned; this record is the evidence).
     */
    const val LAST_SERVER_FILE = "psiphon_last_server.txt"

    data class LastServer(
        val id: String,
        val region: String,
        val protocol: String,
        val rung: String,
        val timestampMs: Long,
    )

    fun recordLastServer(ctx: Context, server: LastServer) {
        try {
            java.io.File(ctx.filesDir, LAST_SERVER_FILE).writeText(
                listOf(server.id, server.region, server.protocol, server.rung, "${server.timestampMs}")
                    .joinToString("|"),
            )
        } catch (_: Exception) {}
    }

    fun readLastServer(ctx: Context): LastServer? {
        return try {
            val line = java.io.File(ctx.filesDir, LAST_SERVER_FILE).readText().trim()
            if (line.isBlank()) return null
            val parts = line.split("|")
            if (parts.size < 5) return null
            LastServer(
                id = parts[0],
                region = parts[1],
                protocol = parts[2],
                rung = parts[3],
                timestampMs = parts[4].toLongOrNull() ?: 0L,
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * v1.22 — the last entry that carried a VERIFIED cdn
     * session, as ONE whole hex line in filesDir
     * ("psiphon_last_entry.txt", same pattern as
     * [LAST_SERVER_FILE]). Written by the :psiphon service
     * only after the traffic probe passes, next to the
     * [recordLastServer] call — a connect that never
     * verified never records. Read by the next run so the
     * last-verified entry is dialled FIRST explicitly
     * (TargetServerEntry), with NO reliance on the
     * library's affinity slot: the library offers no
     * caller-supplied move-to-front API, and
     * "moved-to-front 0" counts only persisted
     * dial-parameter records, not affinity. A stale line
     * (an entry no longer in the list) is ignored by
     * [PsiphonConfigPure.candidatesForDial].
     */
    const val LAST_ENTRY_FILE = "psiphon_last_entry.txt"

    fun recordLastEntry(ctx: Context, hexLine: String) {
        try {
            val line = hexLine.trim()
            if (line.isNotEmpty()) java.io.File(ctx.filesDir, LAST_ENTRY_FILE).writeText(line)
        } catch (_: Exception) {}
    }

    fun readLastEntry(ctx: Context): String? {
        return try {
            java.io.File(ctx.filesDir, LAST_ENTRY_FILE).readText().trim().takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * v1.23 — the CURRENT run's descriptor (the stale-run
     * guard, see PsiphonRunGuardPure): the main process
     * writes it to filesDir immediately BEFORE startService,
     * and the :psiphon service accepts a start ONLY when its
     * (gen, invocation) matches it. A redelivered stale
     * intent (Q7Hf: the edge tap's service ran the OLD
     * Fastly run) never matches and is ignored. The write is
     * synchronous (writeText) — the start that follows it
     * always sees it.
     */
    fun writeCurrentRun(ctx: Context, descriptor: PsiphonRunGuardPure.RunDescriptor) {
        try {
            java.io.File(ctx.filesDir, PsiphonRunGuardPure.CURRENT_RUN_FILE)
                .writeText(PsiphonRunGuardPure.encode(descriptor))
        } catch (_: Exception) {}
    }

    fun readCurrentRun(ctx: Context): PsiphonRunGuardPure.RunDescriptor? {
        return try {
            val raw = java.io.File(ctx.filesDir, PsiphonRunGuardPure.CURRENT_RUN_FILE).readText()
            PsiphonRunGuardPure.parse(raw)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Connect Psiphon — v1.21: chained ONLY for the direct
     * method (hop 1 WARP, hop 2 Psiphon); cdn / conduit dial
     * DIRECT (no leg, upstream ""). [budgetMs] caps
     * the wait (the race passes its slice; a manual connect
     * uses CONNECT_TIMEOUT_MS, 260 s). [exitOverride] is the
     * wanted exit (the home exit picker — null = the stored
     * egress region, "" = auto). [methodOverride] forces this
     * run's method (the v1.15 "auto" test only) — the stored
     * pick is never rewritten.
     *
     * v1.15 — the "auto" Psiphon method (first menu option):
     * when the stored method is "auto" and no override is
     * given, this runs [connectAutoMethod] (a quick test
     * between direct and cdn, first verified winner) instead
     * of one concrete method.
     */
    fun connect(
        ctx: Context,
        log: (String) -> Unit,
        budgetMs: Long = CONNECT_TIMEOUT_MS,
        exitOverride: String? = null,
        methodOverride: String? = null,
    ): Boolean {
        lastNoticeUserText = ""
        // v1.39 (J): a dialog armed by the previous tap is consumed
        // by the activity after the outcome; a new tap starts clean.
        pendingUserValuesDialogFa = ""
        pendingUserValuesDialogProvider = ""
        // v1.39 (F): the dead-tunnel marker is per-tap.
        lastDeadTunnelNextIp = ""
        val storedMethod = try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT }
        val storedProvider = try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO }
        // v1.43 (audit §5, user approval 2026-12-08): Psiphon «خودکار»
        // — the method auto, or cdn with provider auto — is the ONE
        // fixed ladder WARP+Psiphon → Akamai → Fastly → Bunny → Edge
        // (connectAutoLadder). A manual provider pick stays locked
        // (connectWithRetry's pinned branch, unchanged + the B5 fix).
        if (methodOverride == null && PsiphonEntryPure.usesLadder(storedMethod, storedProvider)) {
            val region = exitOverride
                ?: try { PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx)) } catch (_: Exception) { null }
                ?: ""
            return connectAutoLadder(ctx, log, region, "psiphon-auto", AutoLadderPure.PSIPHON_AUTO_CAP_MS)
        }
        return connectWithRetry(ctx, log, budgetMs, exitOverride, methodOverride)
    }

    /** v1.28 (items 6, 11, 13): the user's "fails on the first tap,
     *  works on the second" (Fastly; WARP + exit; some countries).
     *  The second tap differed from the first only in state the
     *  first attempt left behind: freshly verified (IP, SNI) pairs
     *  stored, the library datastore warmed with the region's
     *  entries, the last-good pair cached. So the second attempt now
     *  happens INSIDE the same tap: when the first attempt really
     *  dialled (not a fail-fast with nothing to dial), was not
     *  cancelled and failed, the service is quiesced and ONE more
     *  attempt runs with a forced fresh pair verify (cdn) — the same
     *  thing the user's second tap did. The first attempt gets a
     *  short wait (ConnectRetryPure.FIRST_ATTEMPT_MS — healthy dials
     *  connect in 5–15 s), the one-tap budget is raised to 80 s.
     *  The «خودکار» CDN ladder keeps its own tier logic (it IS a
     *  sequence of attempts) and is not wrapped. */
    private fun connectWithRetry(
        ctx: Context,
        log: (String) -> Unit,
        budgetMs: Long,
        exitOverride: String?,
        methodOverride: String?,
    ): Boolean {
        val runMethod = try { PsiphonRunMethodPure.resolve(PsiphonOptions.psiphonMethod(ctx), methodOverride) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT }
        val provider = try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO }
        if ((runMethod == PsiphonMethodsPure.METHOD_CDN && provider == PsiphonMethodsPure.CDN_AUTO) ||
            !ConnectRetryPure.retryAllowed(budgetMs)) {
            return connectOneMethod(ctx, log, budgetMs, exitOverride, methodOverride)
        }
        // v1.34 (user order 2026-12-07, log mW6B) — PIN LOCK: the v1.33
        // pinned-CDN rotation is REMOVED. A pinned CDN provider (Akamai /
        // Fastly / Bunny / edge) locks onto that provider only: it gets
        // the v1.28 same-provider retry below and then fails loudly,
        // naming the provider — it NEVER rotates to the other providers
        // or to direct-over-WARP. Rotation now happens ONLY inside the
        // «خودکار» ladder (connectCdnAutoTiers, reached from
        // connectOneMethod when the provider is auto), which is
        // unchanged. (v1.33's rotation was the mW6B complaint: a Fastly
        // pick spent 112 s trying edge, all-fronted and direct before
        // connecting — the user wants the pick to stay the pick.)
        val pinned = runMethod == PsiphonMethodsPure.METHOD_CDN && PsiphonRotationPure.isPinnedProvider(provider)
        val t0 = System.currentTimeMillis()
        val overall = ConnectRetryPure.overallBudget(budgetMs)
        val pinnedDialable = if (pinned) cdnRotationInfo(ctx, exitOverride).counts[provider] ?: -1 else -1
        if (pinned) {
            log("Psiphon: pinned CDN provider ${PsiphonMethodsPure.providerDisplayName(provider)} " +
                "(${pinnedDialable} dialable server${if (pinnedDialable == 1) "" else "s"}) — locked on this provider only, no rotation")
        }
        lastAttemptReachedDial = false
        val first = try {
            connectOneMethod(ctx, log, ConnectRetryPure.firstAttemptBudget(overall), exitOverride, methodOverride,
                tierMode = true, pinned = pinned)
        } catch (t: Throwable) { log("Psiphon: attempt 1 threw ${t.javaClass.simpleName}"); false }
        if (first) return true
        val elapsed = System.currentTimeMillis() - t0
        if (pinned) {
            if (SimpleConnect.cancelled) return false
            if (!PsiphonRotationPure.skipSameProviderRetry(pinnedDialable) &&
                ConnectRetryPure.shouldRetry(lastAttemptReachedDial, SimpleConnect.cancelled, elapsed, overall)) {
                // v1.45 (Fix 2B): a failed PINNED Akamai dial
                // retries ONCE in MahsaNG-mode (no SNI pin, no
                // preresolved map, live DNS — the stock-library
                // shape); every other pinned provider keeps the
                // fresh-verify retry.
                val mahsaRetry = MahsaNgModePure.shouldRetryMahsaMode(provider, pinned, true, SimpleConnect.cancelled)
                if (mahsaRetry) {
                    log(MahsaNgModePure.retryLogLine(elapsed / 1000))
                } else {
                    log("Psiphon: attempt 1 did not connect (${elapsed / 1000}s) — retrying ${PsiphonMethodsPure.providerDisplayName(provider)} ONCE " +
                        "with a fresh (IP, SNI) verify (it has $pinnedDialable dialable servers)")
                }
                try { statusSink?.invoke(AppLanguage.v2rayT(ctx, "تلاش دوم…", "Second attempt…")) } catch (_: Exception) {}
                quiesceService(ctx)
                if (SimpleConnect.cancelled) return false
                val left = overall - (System.currentTimeMillis() - t0)
                val ok = try {
                    connectOneMethod(ctx, log, minOf(left, ConnectRetryPure.FIRST_ATTEMPT_MS), exitOverride, methodOverride,
                        forceFreshVerify = !mahsaRetry, tierMode = true, pinned = pinned, mahsaMode = mahsaRetry)
                } catch (t: Throwable) { log("Psiphon: attempt 2 threw ${t.javaClass.simpleName}"); false }
                log("Psiphon: attempt 2 ${if (ok) "connected" else "failed"} (total ${(System.currentTimeMillis() - t0) / 1000}s)")
                if (ok) return true
                if (SimpleConnect.cancelled) return false
            }
            // v1.34 pin lock: the pinned provider failed — fail LOUDLY
            // and finally. No rotation to another provider or direct.
            // A specific fail-fast text from the attempt (zero
            // candidates / region miss / edge) already names the
            // provider and stays; otherwise the generic pinned text
            // below names it.
            val kind = PsiphonRotationPure.failureKind(try { status(ctx) } catch (_: Exception) { "" })
            log(PsiphonPinLockPure.pinnedFailureLog(provider, kind, (System.currentTimeMillis() - t0) / 1000))
            if (lastFailureUserText.isBlank()) {
                // v1.47 (item 3, English audit): was Persian-only.
                val userText = AppLanguage.v2rayT(ctx,
                    PsiphonPinLockPure.pinnedFailureUserText(provider),
                    PsiphonPinLockPure.pinnedFailureUserTextEn(provider))
                lastFailureUserText = userText
                try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
            }
            // v1.42 (sC3C, Bunny): a single-server failure is
            // server-side (the one Bunny entry answers 404) — the
            // user reads that plainly instead of "scan again".
            if (PinnedFailureTextPure.overridesEarlierText(kind)) {
                // v1.47 (item 3, English audit): was Persian-only.
                val userText = AppLanguage.v2rayT(ctx,
                    PinnedFailureTextPure.userText(provider, kind),
                    PinnedFailureTextPure.userTextEn(provider, kind))
                lastFailureUserText = userText
                try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
            }
            try {
                if (!SimpleConnect.cancelled) PsiphonAutoScanner.refreshPairsInBackground(ctx, emptyList(), log, verifyFirst = true)
            } catch (_: Exception) {}
            // v1.39 (J/b): the pinned provider failed with user
            // values — re-check them and arm the dialog if dead.
            try { maybeArmUserValuesDialog(ctx, log) } catch (_: Exception) {}
            return false
        }
        if (!ConnectRetryPure.shouldRetry(lastAttemptReachedDial, SimpleConnect.cancelled, elapsed, overall)) {
            if (lastAttemptReachedDial && !SimpleConnect.cancelled && runMethod == PsiphonMethodsPure.METHOD_CDN) {
                // No retry room: the background refresh the first
                // attempt skipped (tierMode) runs now, for the next tap.
                try { PsiphonAutoScanner.refreshPairsInBackground(ctx, emptyList(), log, verifyFirst = true) } catch (_: Exception) {}
            }
            return false
        }
        log("Psiphon: attempt 1 did not connect (${elapsed / 1000}s) — retrying ONCE inside the same tap" +
            (if (runMethod == PsiphonMethodsPure.METHOD_CDN) " with a fresh (IP, SNI) verify" else " (WARP leg re-raised, warmed datastore)"))
        try { statusSink?.invoke(AppLanguage.v2rayT(ctx, "تلاش دوم…", "Second attempt…")) } catch (_: Exception) {}
        quiesceService(ctx)
        if (SimpleConnect.cancelled) return false
        val left = overall - (System.currentTimeMillis() - t0)
        val ok = try {
            connectOneMethod(ctx, log, left, exitOverride, methodOverride, forceFreshVerify = true)
        } catch (t: Throwable) { log("Psiphon: attempt 2 threw ${t.javaClass.simpleName}"); false }
        log("Psiphon: attempt 2 ${if (ok) "connected" else "failed"} (total ${(System.currentTimeMillis() - t0) / 1000}s)")
        // v1.39 (J/b): attempt 2 failed with user values — re-check
        // them and arm the dialog if dead.
        if (!ok) {
            try { maybeArmUserValuesDialog(ctx, log) } catch (_: Exception) {}
        }
        return ok
    }

    /** v1.33: the dialable count of every CDN tier for [exitOverride]'s
     *  region (auto region when the picked one has no fronted server for
     *  any CDN), whether the edge tier is covered by the user's edge IPs,
     *  and whether the all-fronted tier adds entries (the Cloudflare-fronted
     *  meek entries no specific pick dials).
     *  v1.34: the rotation that consumed the tier counts is removed
     *  (pin lock) — only the PINNED provider's own count is read now
     *  (the same-provider retry decision in [connectWithRetry]). */
    data class CdnRotationInfo(val counts: Map<String, Int>, val region: String, val edgeCovered: Boolean, val allFrontedAdds: Boolean)

    fun cdnRotationInfo(ctx: Context, exitOverride: String?): CdnRotationInfo {
        val cdn = PsiphonMethodsPure.METHOD_CDN
        val all = try { PsiphonConfig.serverEntries(ctx) } catch (_: Exception) { emptyList() }
        val wanted = exitOverride ?: try { PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx)) } catch (_: Exception) { null } ?: ""
        fun countsFor(region: String) = CdnFastPathPure.AUTO_TIER_ORDER.associateWith { tier ->
            try {
                PsiphonConfigPure.dialableCount(
                    PsiphonConfigPure.filterEntriesForDial(all, cdn, CdnFastPathPure.providerForTier(tier)), cdn, region)
            } catch (_: Exception) { -1 }
        }
        var region = wanted
        var counts = countsFor(region)
        if (region.isNotBlank() && counts.values.all { it == 0 }) { region = ""; counts = countsFor(region) }
        val pairs = try {
            PsiphonAutoScanner.filterDemotedPairs(ctx, PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
        } catch (_: Exception) { emptyList() }
        val edgeCovered = try {
            val edgeIps = EdgeStrictPure.edgeOnlyIps(PsiphonOptions.cdnEdgeIpsFor(ctx, PsiphonMethodsPure.CDN_EDGE)) { CdnPools.detect(it) }
            val edgeCands = PsiphonConfigPure.candidatesForDial(all, cdn, PsiphonMethodsPure.CDN_EDGE, region, null)
            val keys = PsiphonConfigPure.verifiedPreresolvedCidrs(
                PsiphonConfigPure.edgeScopedPairs(pairs, edgeIps), EdgeStrictPure.edgeOnlyEntries(edgeCands)).keys
            EdgeStrictPure.edgeDialEntries(edgeCands, keys).isNotEmpty()
        } catch (_: Exception) { false }
        val allFrontedAdds = try {
            val allFronted = PsiphonConfigPure.candidatesForDial(all, cdn, PsiphonMethodsPure.CDN_AUTO, region, null)
            val specific = HashSet<String>()
            for (p in listOf(PsiphonMethodsPure.CDN_AKAMAI, PsiphonMethodsPure.CDN_FASTLY, PsiphonMethodsPure.CDN_BUNNY)) {
                try { specific += PsiphonConfigPure.candidatesForDial(all, cdn, p, region, null) } catch (_: Exception) {}
            }
            allFronted.any { it !in specific }
        } catch (_: Exception) { false }
        return CdnRotationInfo(counts, region, edgeCovered, allFrontedAdds)
    }

    /**
     * v1.39 (J/b) — after a whole tap failed while the dial used
     * user-entered values: re-check those values (bounded, the
     * same tested-only check). When NONE still verifies, the values
     * are confirmed not connectable and the dialog is armed
     * ([pendingUserValuesDialogFa] + provider) for the activity to
     * show AFTER the failed connection, naming the exact section.
     * When any still verifies, no dialog is owed. Never throws.
     * The scan never writes the user store (see J/c+d).
     */
    private fun maybeArmUserValuesDialog(ctx: Context, log: (String) -> Unit) {
        if (!lastAttemptUsedUserValues) return
        val provider = lastAttemptProvider
        val userPairs = lastAttemptUserPairs
        if (provider.isBlank() || userPairs.isEmpty()) return
        val stillOk = try {
            PsiphonAutoScanner.reverifyUserPairs(ctx, provider, userPairs, log)
        } catch (_: Exception) { true }
        if (!stillOk) {
            val display = PsiphonMethodsPure.providerDisplayName(provider)
            pendingUserValuesDialogProvider = provider
            pendingUserValuesDialogFa = UserValuesFlowPure.dialogFa(display)
            log("Psiphon user values: ${userPairs.size} user pair(s) for $display confirmed not connectable — the auto-scan dialog is armed")
        }
    }

    /** v1.33: how many service-log lines the last wait loop drained. */
    @Volatile var serviceLogDrainedUpTo: Int = 0

    /** v1.28: true once the current attempt started the :psiphon
     *  service (a fail-fast before the dial leaves it false). */
    @Volatile var lastAttemptReachedDial: Boolean = false

    /** v1.28 (item 13): the service's switch verdict ("ok|<id>" /
     *  "fail|<id>"). */
    const val SWITCH_RESULT_FILE = "psiphon_switch_result"

    /** v1.39 (F): the dead edge IP of the last dead-tunnel verdict
     *  (failed|dead-tunnel-next|<ip>) in this tap — the in-tap
     *  retry / next tier dials with it excluded. Empty when the
     *  last failure was not a dead tunnel. */
    @Volatile
    var lastDeadTunnelNextIp: String = ""

    /** v1.28 (item 14): a one-shot notice for the UI (e.g. the
     *  picked exit had no server and the dial fell back to auto). */
    @Volatile var lastNoticeUserText: String = ""

    private const val LIVE_PREFS = "renamer_psiphon_live"

    /** v1.28 (item 12): the LIVE session's method, surviving a main-
     *  process restart (the in-memory [activeRunMethod] alone was
     *  lost then, and the switch fell back to the stored method). */
    fun liveRunMethod(ctx: Context): String? = activeRunMethod ?: try {
        if (!status(ctx).startsWith("connected|")) null
        else ctx.getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE).getString("run_method", null)
    } catch (_: Exception) { null }

    private fun persistLiveRunMethod(ctx: Context, method: String) {
        try { ctx.getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE).edit().putString("run_method", method).apply() } catch (_: Exception) {}
    }

    /** v1.28 (item 10): the auto ladder's last winning tier. */
    private fun lastAutoTier(ctx: Context): String? = try {
        AutoTierMemoryPure.decode(ctx.getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE).getString("auto_tier", null),
            System.currentTimeMillis())
    } catch (_: Exception) { null }

    private fun rememberAutoTier(ctx: Context, tier: String) {
        try { ctx.getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE).edit()
            .putString("auto_tier", AutoTierMemoryPure.encode(tier, System.currentTimeMillis())).apply() } catch (_: Exception) {}
    }

    /** v1.35 (item B): the auto ladder's provider demotions,
     *  in the existing LIVE_PREFS file ("renamer_psiphon_live")
     *  — a provider whose tier just failed is skipped at the
     *  start of the next tap for ~10 min. Main process only
     *  (the ladder records and reads); no new prefs file. */
    private const val PREF_PROVIDER_DEMOTIONS = "cdn_provider_demoted_v135"

    fun readProviderDemotions(ctx: Context): Map<String, Long> = try {
        ProviderDemotionPure.decode(ctx.getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE).getString(PREF_PROVIDER_DEMOTIONS, null))
    } catch (_: Exception) { emptyMap() }

    fun recordProviderDemotion(ctx: Context, provider: String) {
        try {
            val updated = ProviderDemotionPure.record(readProviderDemotions(ctx), provider, System.currentTimeMillis())
            ctx.getSharedPreferences(LIVE_PREFS, Context.MODE_PRIVATE).edit()
                .putString(PREF_PROVIDER_DEMOTIONS, ProviderDemotionPure.encode(updated)).apply()
        } catch (_: Exception) {}
    }

    /**
     * v1.15 — the "auto" Psiphon-method test (user order
     * 2026-12-05 ~20:03 Tehran: «اتصال خودکار» — a quick speed
     * test between مستقیم and Cdn fronting, connect whichever
     * is better). A real Psiphon tunnel needs ~10–30 s to
     * establish, so "quick" here means SHORT budgets, not a
     * second of work: each method gets
     * [PsiphonMethodsPure.AUTO_METHOD_BUDGET_MS] (20 s) and
     * the FIRST method that verifies real traffic wins and is
     * adopted at once — a full two-tunnel speed comparison
     * would cost 40–120 s, which is exactly the slowness the
     * user reported. Typical cost is one normal connect
     * (~20–30 s when direct wins); the second method is tried
     * only when the first fails. Each attempt dials its OWN path:
     * WARP leg for the direct attempt only (re-raised per
     * attempt — a failed attempt stops its leg with the service,
     * see connectOneMethod); the cdn attempt dials DIRECT with
     * no leg (v1.21). The stored "auto" pick is never rewritten,
     * and each attempt is logged with its time so the device log
     * shows the test happened.
     */
    fun connectAutoMethod(
        ctx: Context,
        log: (String) -> Unit,
        budgetMs: Long,
        exitOverride: String? = null,
    ): Boolean {
        val testStartedAt = System.currentTimeMillis()
        log("Psiphon: اتصال خودکار — تست سریع مستقیم و CDN فرانتینگ…")
        // v1.30: the direct attempt is the WARP-chained dial — it runs
        // only when a WARP record already exists; Psiphon-auto never
        // waits on a WARP build/registration/scan.
        val hasWarpRecord = try { WarpFree.loadAll(ctx).isNotEmpty() } catch (_: Exception) { false }
        val order = PsiphonWarpGatePure.autoMethodOrder(hasWarpRecord)
        if (!hasWarpRecord) log("Psiphon: اتصال خودکار — وارپ هنوز ساخته نشده؛ تست مستقیم (زنجیرهٔ وارپ) رد شد و مستقیم CDN فرانتینگ امتحان می‌شود.")
        for (candidate in order) {
            if (SimpleConnect.cancelled) {
                log("Psiphon: اتصال خودکار لغو شد.")
                return false
            }
            // v1.19 (audit BUG-20): the per-attempt cap is the
            // candidate method's OWN timeout (45/60/90 s + 8 s
            // watchdog grace), not the flat 20 s test cap — the
            // 20 s cap killed attempts the service would have
            // completed, and the kill also stopped the WARP leg,
            // so the second candidate re-paid pre-resolve + leg
            // scan + leg. A cap-kill is logged distinctly (a
            // "connecting|" status at return means the attempt
            // was killed by the cap, not by a dial failure).
            val attemptBudget = minOf(
                PsiphonMethodsPure.methodTimeoutSeconds(candidate) * 1000L +
                    PsiphonMethodsPure.WATCHDOG_GRACE_SECONDS * 1000L,
                budgetMs)
            val t0 = System.currentTimeMillis()
            log("Psiphon: اتصال خودکار — تست ${if (candidate == PsiphonMethodsPure.METHOD_DIRECT) "مستقیم" else "CDN فرانتینگ"} (حداکثر ${attemptBudget / 1000} ثانیه)…")
            val ok = try {
                connectOneMethod(ctx, log, attemptBudget, exitOverride, candidate)
            } catch (_: Exception) { false }
            val tookSec = (System.currentTimeMillis() - t0) / 1000
            if (ok) {
                log("Psiphon: اتصال خودکار — ${if (candidate == PsiphonMethodsPure.METHOD_DIRECT) "مستقیم" else "CDN فرانتینگ"} برنده شد (وصل در ${tookSec} ثانیه) — همان روش وصل است.")
                return true
            }
            if (status(ctx).startsWith("connecting|")) {
                log("Psiphon: اتصال خودکار — ${if (candidate == PsiphonMethodsPure.METHOD_DIRECT) "مستقیم" else "CDN فرانتینگ"} با حد زمانی تست کشته شد، نه با خطای دایل (وضعیت هنوز connecting است).")
            } else {
                log("Psiphon: اتصال خودکار — ${if (candidate == PsiphonMethodsPure.METHOD_DIRECT) "مستقیم" else "CDN فرانتینگ"} نشد (${tookSec} ثانیه).")
            }
            if (SimpleConnect.cancelled) {
                log("Psiphon: اتصال خودکار لغو شد.")
                return false
            }
        }
        log("Psiphon: اتصال خودکار — نه مستقیم وصل شد نه CDN فرانتینگ (کل تست ${(System.currentTimeMillis() - testStartedAt) / 1000} ثانیه).")
        return false
    }

    /** v1.27 (item 6): where the CDN auto ladder reports its
     *  current tier for the home status line (set by
     *  SimpleConnect.connectPsiphon for the duration of a
     *  connect; null = log only). */
    @Volatile var statusSink: ((String) -> Unit)? = null

    /** v1.27 (item 6): the CDN provider the LIVE cdn session
     *  dialled (the auto ladder's winning tier, or the specific
     *  pick) — the exit switch re-dials on the same provider /
     *  datastore. Null when the live session is not cdn. */
    @Volatile var activeCdnProvider: String? = null

    /** v1.27 (item 2): the method the LIVE session dialled
     *  (direct for a «وارپ» + exit chain even when the stored
     *  Psiphon pick is cdn) — the exit switch re-dials it. */
    @Volatile var activeRunMethod: String? = null

    private fun tierStatus(ctx: Context, fa: String, en: String) {
        try { statusSink?.invoke(AppLanguage.v2rayT(ctx, fa, en)) } catch (_: Exception) {}
    }

    /**
     * v1.27 (items 5+6) — the «خودکار» CDN provider as a ladder
     * of provider tiers, in the user's order: verified Akamai
     * first; if it does not connect, Fastly; then Bunny; then
     * the user's CDN edge IPs; then every remaining fronted-meek
     * entry (CdnFastPathPure.AUTO_TIER_ORDER). Each tier is ONE
     * normal [connectOneMethod] dial with that provider — so it
     * inherits everything a specific pick has: its own wiped
     * isolated datastore, fronted-meek-only LimitTunnelProtocols,
     * RSL/DSL fetchers off, the ranked (last-good + fastest)
     * preresolved map, the traffic gate — with a short budget
     * (CdnFastPathPure.tierBudgetMs). The pairs are verified ONCE
     * up front for every tier (short, early-stop verify), not per
     * tier. Tiers with zero candidates are skipped before dialling.
     * The first tier that verifies real traffic wins; the stored
     * «خودکار» pick is never rewritten. ROOT CAUSE it replaces
     * (log PD3y 00:01:29 / 00:22:31): auto dialled ONE shared-
     * datastore, no-protocol-limit dial — the library iterated
     * 476 datastore entries over OSSH/SSH/QUIC/TLS (ports 22, 53,
     * 554, QUIC SNIs), all blocked; 60 s timeout, or a direct
     * QUIC/SSH "connect" that carried no traffic.
     */
    fun connectCdnAutoTiers(
        ctx: Context,
        log: (String) -> Unit,
        budgetMs: Long,
        exitOverride: String?,
    ): Boolean {
        // v1.43 (B1/B2/B3/B19, audit §1b): the v1.27–v1.42 tier ladder
        // (12 s tiers, last-winner reorder, 10-min provider demotion,
        // 0-pair fail-fast, strict edge tier, full teardown between
        // tiers) is REPLACED by the one fixed ladder below. Kept as a
        // name only, for the (CDN, provider auto) branch of
        // connectOneMethod.
        val region = exitOverride
            ?: try { PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx)) } catch (_: Exception) { null }
            ?: ""
        return connectAutoLadder(ctx, log, region, "psiphon-auto", AutoLadderPure.PSIPHON_AUTO_CAP_MS)
    }

    /** v1.43 (B5): the last background pair verify (thread, provider,
     *  start, result) — the in-tap retry joins it and dials its output. */
    @Volatile private var bgVerifyThread: Thread? = null
    @Volatile private var bgVerifyProvider: String = ""
    @Volatile private var bgVerifyStartedMs: Long = 0L
    @Volatile private var bgVerifyResult: List<PsiphonConfigPure.VerifiedSniPair>? = null
    private const val BG_VERIFY_REUSE_MS = 90_000L

    /** v1.43: step 1 always leaves the Psiphon dial over the leg at least
     *  this much of its 34 s. */
    private const val LADDER_MIN_CHAIN_DIAL_MS = 10_000L

    /** v1.43: what the last ladder step ended on (the fail-line reason). */
    @Volatile var lastStepOutcome: String = ""

    /** v1.43: the last ladder step ended with the :psiphon service HELD
     *  (TUN + notification kept for an in-place redial). False when the
     *  service tore itself down (a failed| verdict) or never started —
     *  the next step then waits for the old instance to be gone first. */
    @Volatile private var lastStepHeld: Boolean = false

    /** v1.43: the step-1 WARP leg must go once the next step's
     *  controller has started (§5.1 "stop the WARP leg only after step
     *  2's controller has started"). */
    @Volatile private var pendingLegStop: Boolean = false

    /** v1.43 (S9): the SOCKS address of the live chain leg — the fixed
     *  1819 session, or a reused warm session's port. */
    @Volatile var activeLegSocks: String = WARP_LEG_SOCKS

    /** v1.43: one ladder step's context for [connectOneMethod]. */
    data class LadderCtx(
        val step: AutoLadderPure.Step,
        /** keep the :psiphon TUN + notification for the next step */
        val hold: Boolean,
        /** a held service from the previous step may be redialled in place */
        val redial: Boolean,
        val stepBudgetMs: Long,
        val notifText: String,
        val stopLegAfterStart: Boolean,
    )

    /**
     * v1.43 — THE Psiphon auto ladder (audit §5.1; user approval
     * 2026-12-08). One fixed order — WARP+Psiphon → Akamai → Fastly →
     * Bunny → Edge — never reordered (no last-winner memory), never
     * filtered (no provider demotion), every step tried until one
     * verifies real traffic, the user cancels, or the cap ([capMs]:
     * 150 s Psiphon «خودکار»; global auto passes what is left of its
     * 170 s) is spent. A step is skipped only when it is structurally
     * impossible (no WARP record for step 1; 0 entries for the step in
     * [region]) — logged, never re-targeted to the auto exit. Budgets
     * per step (34/24/26/12/20 s, short 12/10 s budgets for a single-IP
     * Akamai pin / 0 pairs) are measured from the service start and
     * extended once by 15 s when the step shows progress. Between
     * steps the :psiphon service HOLDS its TUN + notification and the
     * next step redials in place (no disconnect, no failed| flicker).
     * Every step logs "Auto ladder step N/5 <name> start/ok/fail".
     */
    fun connectAutoLadder(
        ctx: Context,
        log: (String) -> Unit,
        region: String,
        mode: String,
        capMs: Long,
    ): Boolean {
        val startedAt = System.currentTimeMillis()
        lastFailureUserText = ""
        lastNoticeUserText = ""
        pendingLegStop = false
        val r = AutoLadderPure.normRegion(region)
        val cdn = PsiphonMethodsPure.METHOD_CDN
        val direct = PsiphonMethodsPure.METHOD_DIRECT
        val all = try { PsiphonConfig.serverEntries(ctx) } catch (_: Exception) { emptyList() }
        if (all.isEmpty()) {
            log("AutoLadder: no server entries (bundled list not installed yet)")
            return false
        }
        val hasWarpRecord = try { WarpFree.loadAll(ctx).isNotEmpty() } catch (_: Exception) { false }
        val liveRegions = try { PsiphonOptions.liveRegions(ctx).map { it.uppercase() }.toSet() } catch (_: Exception) { emptySet() }
        fun dialable(kind: AutoLadderPure.StepKind): Int = try {
            if (kind == AutoLadderPure.StepKind.WARP_PSIPHON) {
                val n = PsiphonConfigPure.dialableCount(
                    PsiphonConfigPure.filterEntriesForDial(all, direct, PsiphonMethodsPure.CDN_AUTO), direct, r)
                // Psiphon's live egress list counts for the chain (the
                // shared datastore holds more than the bundled list).
                if (n == 0 && r.isNotBlank() && r in liveRegions) -1 else n
            } else {
                PsiphonConfigPure.dialableCount(
                    PsiphonConfigPure.filterEntriesForDial(all, cdn, kind.provider), cdn, r)
            }
        } catch (_: Exception) { -1 }
        val steps = run {
            val fixed = AutoLadderPure.steps(r)
            // v1.44 (bug 5): the saved winner's step runs FIRST.
            // The v1.43 fixed order ("never reordered") meant a
            // winner could only lead WITHIN its own step — a
            // Fastly winner still waited behind the 34 s chain
            // step and the 24 s Akamai step. A usable winner
            // (traffic-verified, < 24 h) for this network is the
            // most likely connect, so its step leads; on failure
            // it is cleared (clearWinnerIfLed) and the retry
            // re-scans. Without a winner the fixed order is
            // untouched. Edge has no frontingProviderID, so an
            // Edge winner never reorders (it still leads inside
            // its own step via the fast path).
            try {
                val winners = PsiphonOptions.lastGoodWinners(ctx)
                val usableIds = WinnerLockPure.usableWinnerProviders(winners, System.currentTimeMillis())
                if (usableIds.isEmpty()) fixed
                else {
                    val lead = fixed.firstOrNull { st ->
                        st.kind != AutoLadderPure.StepKind.WARP_PSIPHON &&
                            PsiphonConfigPure.frontingProviderIdFor(st.kind.provider) in usableIds
                    }
                    if (lead == null) fixed
                    else {
                        val id = PsiphonConfigPure.frontingProviderIdFor(lead.kind.provider)
                        val lg = try { CdnFastPathPure.parseLastGood(winners[id] ?: "") } catch (_: Exception) { null }
                        log(WinnerLockPure.winnerStepFirstLogLine(lead.kind.provider, lg))
                        listOf(lead) + fixed.filter { it != lead }
                    }
                }
            } catch (_: Exception) { fixed }
        }
        val skipReasons = steps.associate { st -> st.n to AutoLadderPure.skipReason(st.kind, hasWarpRecord, dialable(st.kind), r) }
        log(AutoLadderPure.ladderStartLine(mode, r,
            steps.mapNotNull { st -> skipReasons[st.n]?.let { "${st.n} ${st.kind.label}: $it" } }, capMs))
        // S2 / B13: one pair verify PER PROVIDER, all started now, in
        // parallel; a step waits <= 3 s for its own provider.
        val verifies = startLadderVerifies(ctx, all, r, log)
        val runnable = steps.filter { skipReasons[it.n] == null }
        val results = ArrayList<AutoLadderPure.StepResult>()
        // held: a service from an earlier step is HELD (TUN + notification
        // up) and the next start redials it in place. dying: an earlier
        // step's service tore itself down (failed| verdict) or was left
        // dialling without a hold — wait for it to be gone first.
        var held = false
        var dying = false
        for (step in steps) {
            if (SimpleConnect.cancelled) { log("AutoLadder: cancelled"); break }
            val skip = skipReasons[step.n]
            if (skip != null) {
                log(AutoLadderPure.skipLine(step, skip))
                results += AutoLadderPure.StepResult(step, "skip", 0L)
                continue
            }
            // A previous step whose service tore itself down (failed|
            // verdict) must be GONE before this start, or the start can
            // land on the dying instance (the v1.27 quiesce, kept for
            // this case only — a held service is redialled in place).
            if (dying) {
                quiesceService(ctx)
                dying = false
                held = false
            }
            val elapsed = System.currentTimeMillis() - startedAt
            if (AutoLadderPure.capReached(elapsed, capMs)) {
                log("AutoLadder: total cap ${capMs / 1000}s reached — steps from ${step.n}/${AutoLadderPure.STEP_COUNT} not started")
                break
            }
            val kind = step.kind
            var zeroPairs = false
            var akamaiPinIps = -1
            var pairNote = ""
            if (kind != AutoLadderPure.StepKind.WARP_PSIPHON) {
                // v1.44 (Issue 3): the Akamai step waits the 8 s
                // join bound for its parallel verify when its
                // stored set is thin (< 3 pairs or < 2 IPs) —
                // the SEQb shape: a thin set dialled while its
                // only IP was being dropped. Thick sets keep 3 s.
                val thinAkamai = try {
                    if (kind.provider != PsiphonMethodsPure.CDN_AKAMAI) false
                    else {
                        val storedBefore = PsiphonAutoScanner.filterDemotedPairs(ctx,
                            PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
                        val entriesBefore = PsiphonConfigPure.candidatesForDial(all, cdn, kind.provider, r, null)
                        val jsons = AkamaiSniPure.akamaiEntryJsons(entriesBefore)
                        val akPairs = storedBefore.filter { AkamaiSniPure.isAkamaiSni(it.sni, PsiphonOptions.akamaiSni(ctx), jsons) }
                        AkamaiThinJoinPure.isThinStoredSet(akPairs)
                    }
                } catch (_: Exception) { false }
                if (thinAkamai) log("AutoLadder: thin stored set for Akamai — the step waits up to ${AkamaiThinJoinPure.JOIN_WAIT_MS / 1000}s for its verify instead of ${AutoLadderPure.PAIR_WAIT_MS / 1000}s (SEQb: the pin's only IP was dropped by the verify the dial never waited for)")
                // v1.45 (Fix 1): a step whose provider has a
                // direct-dial winner skips the verify wait
                // entirely — the step dials the winner's (IP, SNI)
                // directly with no scan and no verify. The full
                // decision re-runs inside connectOneMethod; if it
                // fails there, the step dials the stored pairs as
                // usual (the wait was skipped for nothing).
                val directDialStep = try {
                    directDialFor(ctx, kind.provider, PsiphonConfigPure.candidatesForDial(all, cdn, kind.provider, r, null)) != null
                } catch (_: Exception) { false }
                if (directDialStep) {
                    log("AutoLadder: ${PsiphonMethodsPure.providerDisplayName(kind.provider)} has a direct-dial winner — skipping the verify wait for this step")
                } else {
                    waitLadderVerify(verifies, kind.provider, AkamaiThinJoinPure.ladderWaitMs(thinAkamai, AutoLadderPure.PAIR_WAIT_MS))
                }
                try {
                    val pairsNow = PsiphonAutoScanner.filterDemotedPairs(ctx,
                        PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
                    val entries = PsiphonConfigPure.candidatesForDial(all, cdn, kind.provider, r, null)
                    val userPairs = try { PsiphonAutoScanner.userPairsForDial(ctx, entries, kind.provider) } catch (_: Exception) { emptyList() }
                    val covered = PsiphonConfigPure.verifiedPreresolvedCidrs(pairsNow + userPairs, entries)
                    zeroPairs = covered.isEmpty()
                    if (kind == AutoLadderPure.StepKind.AKAMAI) {
                        akamaiPinIps = AkamaiSniPure.plan(PsiphonMethodsPure.CDN_AKAMAI, PsiphonOptions.akamaiSni(ctx), pairsNow, entries).pinIps
                    }
                    pairNote = if (zeroPairs) "0 verified pairs -> bounded last-resort dial"
                        else "${covered.values.sumOf { it.size }} verified IP(s) in the map" +
                            (if (akamaiPinIps >= 0) ", Akamai pin on $akamaiPinIps IP(s)" else "")
                } catch (_: Exception) {}
            } else {
                pairNote = "WARP leg <= ${AutoLadderPure.WARP_LEG_MS / 1000}s, Psiphon over it <= ${AutoLadderPure.CHAIN_PSIPHON_MS / 1000}s"
            }
            val budget = AutoLadderPure.clampToCap(AutoLadderPure.budgetMs(kind, akamaiPinIps, zeroPairs), elapsed, capMs)
            val laterRunnable = runnable.any { it.n > step.n }
            val hold = laterRunnable && !AutoLadderPure.capReached(elapsed + budget, capMs)
            log(AutoLadderPure.startLine(step, budget, pairNote))
            tierStatus(ctx, AutoLadderPure.progressFa(step), AutoLadderPure.progressEn(step))
            val t0 = System.currentTimeMillis()
            lastStepOutcome = ""
            lastStepHeld = false
            val invBefore = lastStartedInvocation
            val stopLeg = pendingLegStop && kind != AutoLadderPure.StepKind.WARP_PSIPHON
            val ok = try {
                connectOneMethod(ctx, log, budget, r, kind.method,
                    providerOverride = if (kind.method == cdn) kind.provider else null,
                    skipPairVerify = true, tierMode = true,
                    lastResort = zeroPairs && kind.method == cdn,
                    ladder = LadderCtx(step, hold, held, budget, AutoLadderPure.progressFa(step), stopLeg))
            } catch (t: Throwable) {
                lastStepOutcome = "threw ${t.javaClass.simpleName}"
                false
            }
            if (stopLeg && lastStartedInvocation != invBefore) pendingLegStop = false
            val took = System.currentTimeMillis() - t0
            if (ok) {
                log(AutoLadderPure.okLine(step, took))
                results += AutoLadderPure.StepResult(step, "OK", took)
                log(AutoLadderPure.summaryLine(results, System.currentTimeMillis() - startedAt))
                if (pendingLegStop) {
                    pendingLegStop = false
                    try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
                }
                return true
            }
            if (SimpleConnect.cancelled) {
                log(AutoLadderPure.failLine(step, "cancelled", took))
                results += AutoLadderPure.StepResult(step, "cancelled", took)
                break
            }
            log(AutoLadderPure.failLine(step, lastStepOutcome, took))
            results += AutoLadderPure.StepResult(step, "fail", took)
            // Only a step that really started the service changes what is
            // left behind (held, or dying after a failed| verdict).
            if (lastStartedInvocation != invBefore) {
                held = hold && lastStepHeld
                dying = !held
            }
            if (kind == AutoLadderPure.StepKind.WARP_PSIPHON) pendingLegStop = true
            if (!AutoLadderPure.continuesAfterFailure(SimpleConnect.cancelled, System.currentTimeMillis() - startedAt, capMs)) {
                if (!SimpleConnect.cancelled) log("AutoLadder: total cap ${capMs / 1000}s reached after step ${step.n}")
            }
        }
        log(AutoLadderPure.summaryLine(results, System.currentTimeMillis() - startedAt))
        // Nothing connected: the held service (if any) and the step-1
        // leg go now — no orphan TUN, no orphan leg.
        quiesceService(ctx)
        if (pendingLegStop) {
            pendingLegStop = false
            try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
        }
        if (SimpleConnect.cancelled) return false
        // v1.47 (item 3, English audit): was Persian-only.
        val userText = AppLanguage.v2rayT(ctx,
            AutoLadderPure.failureUserTextFa(r, results.filter { it.outcome != "skip" }),
            AutoLadderPure.failureUserTextEn(r, results.filter { it.outcome != "skip" }))
        lastFailureUserText = userText
        try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
        try {
            val allFronted = PsiphonConfigPure.candidatesForDial(all, cdn, PsiphonMethodsPure.CDN_AUTO, r, null)
            PsiphonAutoScanner.refreshPairsInBackground(ctx, allFronted, log, verifyFirst = true)
        } catch (_: Exception) {}
        return false
    }

    /** v1.43 (S2): start one pair verify per CDN provider, in parallel.
     *  A provider whose stored pairs are fresh (< 1 h, same network,
     *  cover its dial SNIs, thick enough) is not re-verified. */
    private fun startLadderVerifies(ctx: Context, all: List<String>, region: String, log: (String) -> Unit): Map<String, Thread> {
        val out = LinkedHashMap<String, Thread>()
        val stored = try {
            PsiphonAutoScanner.filterDemotedPairs(ctx, PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
        } catch (_: Exception) { emptyList() }
        val freshStore = try {
            stored.isNotEmpty() && PsiphonAutoScanner.preresolveFresh(ctx) &&
                PsiphonAutoScanner.preresolveNetworkMatches(ctx) && FreshSkipPure.skipEligible(stored)
        } catch (_: Exception) { false }
        for (p in listOf(PsiphonMethodsPure.CDN_AKAMAI, PsiphonMethodsPure.CDN_FASTLY, PsiphonMethodsPure.CDN_BUNNY)) {
            val entries = try { PsiphonConfigPure.candidatesForDial(all, PsiphonMethodsPure.METHOD_CDN, p, region, null) } catch (_: Exception) { emptyList() }
            if (entries.isEmpty()) continue
            if (freshStore && try { PsiphonConfigPure.pairsCoverDialSnis(stored, entries) } catch (_: Exception) { false }) {
                log("AutoLadder: ${PsiphonMethodsPure.providerDisplayName(p)} pairs are fresh (< 1 h, this network) — no verify needed")
                continue
            }
            out[p] = Thread({
                try {
                    PsiphonAutoScanner.verifyDialPairs(ctx, entries, log, evictStale = false, mergeLiveDns = true)
                } catch (t: Throwable) {
                    log("AutoLadder: ${PsiphonMethodsPure.providerDisplayName(p)} pair verify threw ${t.javaClass.simpleName}")
                }
            }, "ladder-verify-$p").apply { isDaemon = true; start() }
        }
        if (out.isNotEmpty()) {
            log("AutoLadder: pair verify started in parallel for ${out.keys.joinToString(", ") { PsiphonMethodsPure.providerDisplayName(it) }} " +
                "(one pool per provider; a step waits <= ${AutoLadderPure.PAIR_WAIT_MS / 1000}s for its own)")
        }
        return out
    }

    /** v1.43 (S2): a step waits at most 3 s for its provider's verify
     *  (edge: for all of them, 3 s in total), then dials what is stored.
     *  v1.44 (Issue 3): the caller passes the 8 s join bound when the
     *  stored set for the Akamai step is thin — the same SEQb shape
     *  as the first-attempt join. */
    private fun waitLadderVerify(verifies: Map<String, Thread>, provider: String, waitMs: Long = AutoLadderPure.PAIR_WAIT_MS) {
        val threads = if (provider == PsiphonMethodsPure.CDN_EDGE) verifies.values.toList()
            else listOfNotNull(verifies[provider])
        val until = System.currentTimeMillis() + waitMs
        for (t in threads) {
            val left = until - System.currentTimeMillis()
            if (left <= 0) break
            try { t.join(left) } catch (_: InterruptedException) { break }
        }
    }

    /** v1.27: between two auto tiers — make sure the previous
     *  tier's service is stopped (proven when it was live) and
     *  gone (bounded 3 s), so the next tier's start can never
     *  be torn down by the previous one's late teardown. */
    private fun quiesceService(ctx: Context) {
        try { stopAndWait(ctx, 8_000L) } catch (_: Exception) {}
        val until = System.currentTimeMillis() + 3_000L
        while (System.currentTimeMillis() < until) {
            if (try { isPsiphonServiceDead(ctx) } catch (_: Exception) { true }) break
            if (SimpleConnect.cancelled) break
            try { Thread.sleep(100) } catch (_: InterruptedException) { break }
        }
    }

    /** v1.44 (Feature 4, winner lock): a winner-led dial that
     *  FAILED clears the winner for this network, so the retry
     *  re-scans (the B5 verify join) instead of re-dialling the
     *  dead winner. Never on a cancel (a cancelled dial proves
     *  nothing about the winner) and never when user values
     *  governed the dial (the winner was not leading then).
     *  Called at the wait loop's two failure exits (failed|
     *  verdict, budget timeout) — NOT at the cancel exit. */
    private fun clearWinnerIfLed(ctx: Context, log: (String) -> Unit, provider: String) {
        if (!WinnerLockPure.onWinnerDialFailed(lastAttemptWinnerLed, SimpleConnect.cancelled, lastAttemptUsedUserValues)) return
        val winner = try { CdnFastPathPure.parseLastGood(PsiphonOptions.lastGoodPair(ctx, provider)) } catch (_: Exception) { null }
        try { PsiphonOptions.clearLastGoodPair(ctx, provider) } catch (_: Exception) {}
        // v1.45 (Fix 1): a failed DIRECT dial also clears the
        // winner's ENTRY slot (only that provider's slots — other
        // providers are untouched). The retry then re-scans
        // normally; a stale entry can never trap the next tap
        // into dialling a dead server directly again.
        if (lastAttemptDirectDial) {
            try { PsiphonOptions.clearWinnerEntry(ctx, provider) } catch (_: Exception) {}
            if (winner != null) log(WinnerDirectDialPure.directDialFailedLogLine(winner))
        }
        lastAttemptWinnerLed = false
        lastAttemptDirectDial = false
        if (winner != null) log(WinnerLockPure.winnerClearedLogLine(winner))
    }

    /** v1.45 (Fix 1) — the winner direct-dial decision for this
     *  dial (the pure predicate is [WinnerDirectDialPure.
     *  shouldDirectDial]; this is the Android side that reads
     *  the slots). Returns the plan, or null to fall back to the
     *  v1.44 lead path. Conditions, all required:
     *  - a fresh usable winner for (network, provider) that
     *    belongs to THIS provider (same check as the lead path);
     *  - a specific provider (never auto — there is no single
     *    winner to dial — never edge, which keeps the v1.44
     *    lead path);
     *  - NO user-entered edge IPs for this provider at all
     *    (the direct dial skips user-pair derivation entirely,
     *    so it must not run when user values exist);
     *  - the winner's entry hex is recorded AND is in this
     *    dial's provider+region-filtered candidates (the exit
     *    pick is respected; a refreshed server list that
     *    dropped the entry falls back to the lead path);
     *  - the winner IP is not demoted;
     *  - the winner (IP, SNI) actually files into the map this
     *    dial will build (the stock map for Fastly/Bunny, the
     *    pin-aware map for Akamai — a248 pairs file only
     *    through the pin-aware map). */
    private fun directDialFor(ctx: Context, provider: String, candidates: List<String>): WinnerDirectDialPure.DirectDial? {
        val sanitized = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        if (sanitized == PsiphonMethodsPure.CDN_AUTO || sanitized == PsiphonMethodsPure.CDN_EDGE) return null
        val winner = try { CdnFastPathPure.parseLastGood(PsiphonOptions.lastGoodPair(ctx, provider)) } catch (_: Exception) { null } ?: return null
        val now = System.currentTimeMillis()
        val providerMatches = winner.providerId.isBlank() ||
            winner.providerId == PsiphonConfigPure.frontingProviderIdFor(provider) ||
            winner.providerId.equals(provider, ignoreCase = true)
        val hasUserValues = try { PsiphonOptions.userEdgeIpsFor(ctx, provider).isNotEmpty() } catch (_: Exception) { false }
        val entryHex = try { PsiphonOptions.winnerEntry(ctx, provider) } catch (_: Exception) { "" }
        val demoted = try { PsiphonAutoScanner.demotedIps(ctx) } catch (_: Exception) { emptySet() }
        val pair = PsiphonConfigPure.VerifiedSniPair(winner.ip.trim(), winner.sni)
        val pairFilesIntoMap = if (sanitized == PsiphonMethodsPure.CDN_AKAMAI) {
            try {
                AkamaiSniPure.preresolvedWithPin(listOf(pair), listOf(entryHex),
                    null, PsiphonOptions.akamaiSni(ctx)).isNotEmpty()
            } catch (_: Exception) { false }
        } else {
            try { PsiphonConfigPure.verifiedPreresolvedCidrs(listOf(pair), listOf(entryHex)).isNotEmpty() } catch (_: Exception) { false }
        }
        if (!WinnerDirectDialPure.shouldDirectDial(
                winnerUsable = CdnFastPathPure.lastGoodUsable(winner, now),
                providerMatches = providerMatches,
                isCdnDial = true,
                hasUserValues = hasUserValues,
                hasWinnerEntry = entryHex.isNotBlank(),
                entryInCandidates = entryHex.isNotBlank() && entryHex in candidates,
                winnerIpDemoted = winner.ip.trim() in demoted,
                pairFilesIntoMap = pairFilesIntoMap,
            )) return null
        return WinnerDirectDialPure.DirectDial(winner, entryHex, pair)
    }

    /** One Psiphon connect with ONE concrete method — the body
     *  behind [connect] (see its KDoc). [methodOverride] forces
     *  the method for this run only (the "auto" test); null =
     *  the stored pin. */
    fun connectOneMethod(
        ctx: Context,
        log: (String) -> Unit,
        budgetMs: Long = CONNECT_TIMEOUT_MS,
        exitOverride: String? = null,
        methodOverride: String? = null,
        // v1.27 (item 6): the auto ladder's tier provider (null =
        // the stored pick). A non-null value never re-enters the
        // ladder.
        providerOverride: String? = null,
        // v1.27 (item 6): the ladder verified the pairs ONCE for
        // every tier — a tier dials with the stored pairs and
        // never pays its own verify.
        skipPairVerify: Boolean = false,
        // v1.27 (item 6): a tier's failure must not start a
        // background re-scan / re-verify while the next tier
        // dials (the ladder runs ONE refresh after the last tier).
        tierMode: Boolean = false,
        // v1.28 (item 6): the in-tap retry re-verifies the pairs
        // even when the stored ones look fresh (they just failed).
        forceFreshVerify: Boolean = false,
        // v1.37 (item C): the auto ladder's single last-resort
        // dial (UNVERIFIED_TIER_BUDGET_MS, library DNS) — the
        // ladder sets this only when NO tier has a verified pair;
        // a tier dial without it still fails fast on 0 pairs
        // (the ladder moves to the next tier).
        lastResort: Boolean = false,
        // v1.38 (item B): a pinned-provider dial (connectWithRetry's
        // pinned path — tierMode=true in the wiring, but NOT a ladder
        // tier: there is no next tier to move to). A pinned 0-pair
        // dial takes the one bounded last-resort dial instead of
        // failing fast (log M8F4: ZERO "last-resort" lines — the
        // pinned path never reached it).
        pinned: Boolean = false,
        // v1.45 (Fix 2B, MahsaNG-mode): the Akamai retry dial —
        // no SNI pin, no preresolved map, live DNS (the
        // stock-library shape). Set only by connectWithRetry's
        // pinned Akamai attempt 2.
        mahsaMode: Boolean = false,
        // v1.43: a step of the fixed auto ladder (connectAutoLadder) —
        // hold / redial the :psiphon TUN between steps, the step
        // budgets, no exit fallback, no full stop on a step give-up.
        ladder: LadderCtx? = null,
    ): Boolean {
        val startedAt = System.currentTimeMillis()
        lastFailureUserText = ""
        lastAttemptReachedDial = false
        val exit = exitOverride
            ?: PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx))
            ?: ""
        // v1.16 (item 6b): the method is resolved ONCE here, in
        // the main process, and ALWAYS passed to the service as
        // method_override. The service re-reads SharedPreferences
        // in the :psiphon process — a cache that can hold the
        // method from BEFORE the user picked (the BCCR log:
        // stored cdn, the service ran direct) — so the Intent
        // value is now the authority and the service's prefs
        // read is only a fallback for a start with no override.
        val runMethod = PsiphonRunMethodPure.resolve(
            PsiphonOptions.psiphonMethod(ctx), methodOverride)
        log("Psiphon method: ${PsiphonRunMethodPure.summaryLabel(runMethod)} " +
            "(stored ${PsiphonOptions.psiphonMethod(ctx)}" +
            "${if (methodOverride != null) ", override $methodOverride" else ""})")
        // v1.21 — THE GATE (user order 2026-12-06 ~13:19): the
        // chain is per-method, not unconditional. ONLY direct
        // chains through the WARP leg; cdn / conduit dial
        // DIRECT (no leg, upstream ""). The picked CDN provider
        // rides along so the entry filter can enforce it.
        val provider = if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            providerOverride?.let { PsiphonMethodsPure.sanitizeCdnProvider(it) } ?: PsiphonOptions.cdnProvider(ctx)
        } else {
            PsiphonMethodsPure.CDN_AUTO
        }
        // v1.27 (items 5+6): the «خودکار» CDN provider is the
        // provider LADDER — Akamai → Fastly → Bunny → CDN edge IPs
        // → every remaining fronted entry, each an isolated,
        // fronted-meek-only dial with a short budget. (v1.26 dialled
        // auto as ONE shared-datastore, unlimited dial — PD3y.)
        if (runMethod == PsiphonMethodsPure.METHOD_CDN && providerOverride == null &&
            provider == PsiphonMethodsPure.CDN_AUTO && ladder == null) {
            return connectCdnAutoTiers(ctx, log, budgetMs, exitOverride)
        }
        val chained = runMethod == PsiphonMethodsPure.METHOD_DIRECT
        log("Psiphon dial path: " + if (chained) {
            "CHAINED via WARP leg (method direct — the only method that chains)"
        } else {
            "DIRECT dial, no WARP leg (method $runMethod" +
                (if (runMethod == PsiphonMethodsPure.METHOD_CDN) ", CDN provider ${PsiphonMethodsPure.providerDisplayName(provider)}" else "") +
                ") — a failure here NEVER silently re-chains"
        })
        val chain = ConnectTracePure.Chain(
            chained = chained,
            warpLeg = if (chained) WARP_LEG_SOCKS else "",
            exit = exit,
        )
        log(ConnectTracePure.connectStartLine(ConnectTracePure.MODE_PSIPHON, chain))

        // v1.39 (B/FastConnectPure) — the entry guard NO LONGER
        // probes. The v1.12 guard ran a real-traffic SOCKS probe
        // (~12–22 s) on a status that already said connected| —
        // pre-dial work MahsaNG never does. A fresh heartbeat
        // (< 45 s, PsiphonLivePure) means the session is live and
        // its tunnel carries traffic RIGHT NOW — return at once.
        // Otherwise the session is stale: stop it WITHOUT probing
        // and dial. (FastConnectPure.entryGuardAction.)
        if (status(ctx).startsWith("connected|")) {
            if (isHeartbeatFresh(ctx)) {
                log("Psiphon: already connected (heartbeat fresh — the live session carries traffic) — no fresh connect")
                return true
            }
            log("Psiphon: status says connected but the heartbeat is stale — stale session; stopping it and connecting fresh (no probe)")
            stop(ctx)
        } else if (ladder?.redial == true && status(ctx).startsWith("connecting|")) {
            // v1.43 (B11/S5): the previous ladder step's service is HELD
            // (TUN + notification up, controller stopping) — this step
            // redials it in place; it is not an orphan.
            log("Psiphon: ladder step ${ladder.step.n}/${AutoLadderPure.STEP_COUNT} — the previous step's service is held; redialling in place (no teardown)")
        } else if (status(ctx).startsWith("connecting|")) {
            // v1.19 (cNBB supersede): a "connecting|" status with
            // no live main-process claim behind it is an ORPHANED
            // run — the main process died/restarted (the 04:08:55
            // Version line) while the :psiphon service kept
            // looping. Same-process concurrency is claim-guarded,
            // so this can only be an orphan: stop it first (with
            // proof), then proceed with a fresh connect — two runs
            // must never overlap.
            log("Psiphon: stale connecting| status from a previous process — stopping the orphaned run first")
            try { stopAndWait(ctx) } catch (_: Exception) {}
            try { clearConnectingStatus(ctx) } catch (_: Exception) {}
        }

        // Library gate — the honest stop until the AAR lands.
        if (!PsiphonLibrary.present()) {
            log("Psiphon: ${PsiphonLibrary.statusLine()}")
            log("Psiphon: library pending — connect not attempted (see build record)")
            return false
        }
        // v1.21 — the entries are provider-FILTERED before
        // anything dials them (the enforcement choke point):
        // a Fastly pick hands the library Fastly-fronted entries
        // ONLY, never the whole list. The full count is logged
        // so the filter is auditable in the device log.
        var allEntries = PsiphonConfig.serverEntries(ctx)
        if (allEntries.isEmpty()) {
            log("Psiphon: no server entries (bundled list not installed yet)")
            return false
        }
        var entries = PsiphonConfigPure.filterEntriesForDial(allEntries, runMethod, provider)
        log("Psiphon: ${entries.size} server entries loaded" +
            if (entries.size != allEntries.size) {
                " (CDN provider ${PsiphonMethodsPure.providerDisplayName(provider)} filter: ${allEntries.size} -> ${entries.size})"
            } else "")
        // v1.19 — the zero-candidate pre-dial check (cNBB wedge):
        // how many entries can the library actually dial for this
        // method in the picked region? Zero means the dial would
        // loop over an empty iterator until the method timeout
        // (240 s for cdn) — so fail fast HERE, before the
        // pre-resolve and the WARP leg are even paid for. A picked region with no servers
        // falls back to auto AT ONCE, loudly (refusing would
        // strand the user; silently retrying burns 60 s).
        var exitForDial = exit
        var dialable = try {
            PsiphonConfigPure.dialableCount(entries, runMethod, exit)
        } catch (_: Exception) { -1 }
        // v1.39 (B7/E) — the list refresh is GONE from the connect
        // path. The v1.22/v1.29 refresh fetched S3 (filtered in
        // Iran) on the connect path, up to 45 s, before the dial.
        // MahsaNG never refreshes before dialling; freeport ships
        // the list per build (servers-<VERSION>.txt). Our bundled
        // list IS the fresh S3 snapshot fetched 2026-12-08 (479
        // entries, servers-40) and the refresh runs in the
        // background only (ServerListPure). A zero here means the
        // loaded list carries none — the honest failure below.
        // -1 = the list was already fresh (it IS the list the
        // check just ran on).
        var listIsFresh = true
        // v1.21 — a SPECIFIC provider pick with zero working
        // candidates FAILS VISIBLY: the reason names the provider
        // in the log AND in what the user sees (lastFailureUserText
        // -> home status line + toast). NEVER a silent switch to
        // another provider, NEVER a fall back to the chain, NEVER
        // a fall back to another exit. Auto / edge keep the old
        // rule: a picked region with no servers falls back to
        // auto at once, loudly.
        if (dialable == 0 && runMethod == PsiphonMethodsPure.METHOD_CDN &&
            provider != PsiphonMethodsPure.CDN_AUTO && provider != PsiphonMethodsPure.CDN_EDGE) {
            val display = PsiphonMethodsPure.providerDisplayName(provider)
            val userText = if (entries.isNotEmpty() && exit.isNotBlank()) {
                // v1.29 (item 3): the provider HAS servers, just not in
                // the picked country — name both, suggest the way out.
                val exitName = try { PsiphonRegions.name(exit.uppercase()) } catch (_: Exception) { exit }
                AppLanguage.v2rayT(ctx, RegionMissPure.cdnRegionMissFa(display, exit.uppercase(), exitName),
                    RegionMissPure.cdnRegionMissEn(display, exit.uppercase(), exitName))
            } else if (provider == PsiphonMethodsPure.CDN_BUNNY) {
                // v1.23: the bundled asset IS the live list, so
                // it carries the US Bunny entry itself — a zero
                // here means the LOADED list (bundled + refreshed)
                // carries none (the list rotated), never "Bunny
                // is not a fronting provider".
                // v1.47 (item 3, English audit): the Bunny / generic
                // branches were Persian-only — now routed through
                // v2rayT like the region-miss branch above.
                if (listIsFresh) {
                    AppLanguage.v2rayT(ctx,
                        "ارائه‌دهندهٔ Bunny در لیست سرورها هیچ سروری ندارد — دوباره امتحان کن",
                        "Bunny has no servers in the server list — try again")
                } else {
                    AppLanguage.v2rayT(ctx,
                        "ارائه‌دهندهٔ Bunny در لیست سرورها هیچ سروری ندارد و لیست به‌روز دانلود نشد — اتصال اینترنت را چک کن و دوباره امتحان کن",
                        "Bunny has no servers in the server list and the updated list could not be downloaded — check your connection and try again")
                }
            } else {
                AppLanguage.v2rayT(ctx,
                    "برای ارائه‌دهندهٔ $display در خروج ${exit.ifBlank { "خودکار" }} سرور کارآمدی پیدا نشد — ارائه‌دهندهٔ دیگری امتحان نمی‌شود",
                    "No working server found for $display in exit ${exit.ifBlank { "auto" }} — no other provider will be tried")
            }
            log("Psiphon: no dialable servers for CDN provider $display (method=cdn region=${exit.ifBlank { "auto" }}) in ${entries.size} entries — NOT dialling another provider, NOT falling back to the WARP chain")
            lastStepOutcome = "0 entries for $display in ${exit.ifBlank { "auto" }}"
            lastFailureUserText = userText
            try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
            // v1.25 (item 2d) — FAILURE (iii): zero dialable
            // candidates for the pick. The failure stays visible
            // (never re-picked, never re-chained); a full re-scan
            // runs in the background so the next tap has fresh IP
            // stores (a scan cannot invent server entries — the
            // pick itself stays failed until the list changes).
            try {
                if (!SimpleConnect.cancelled && !tierMode) {
                    PsiphonAutoScanner.refreshPairsInBackground(ctx, emptyList(), log, verifyFirst = false)
                }
            } catch (_: Exception) {}
            return false
        }
        // v1.28 (item 14): for direct, Psiphon's live egress list also
        // counts (the shared datastore holds more than the bundled
        // list); a region in neither has no server at all.
        if (dialable == 0 && exit.isNotBlank() && runMethod == PsiphonMethodsPure.METHOD_DIRECT &&
            exit.uppercase() in (try { PsiphonOptions.liveRegions(ctx) } catch (_: Exception) { emptySet() }).map { it.uppercase() }) {
            log("Psiphon: region $exit is not in the bundled list but Psiphon reports it live — dialling it")
            dialable = -1
        }
        if (dialable == 0 && exit.isNotBlank() && ladder != null) {
            // v1.43 (C): a ladder step with a location NEVER falls back
            // to the auto exit — the step is skipped (the ladder logs it).
            lastStepOutcome = "0 entries in region ${exit.uppercase()}"
            log("Psiphon: no dialable servers for method=$runMethod region=$exit — ladder step skipped (NOT re-targeted to the auto exit)")
            return false
        }
        if (dialable == 0 && exit.isNotBlank()) {
            log("Psiphon: no dialable servers for method=$runMethod region=$exit in ${entries.size} entries — NOT dialling; falling back to auto at once")
            exitForDial = ""
            val exitName = try { PsiphonRegions.name(exit) } catch (_: Exception) { exit }
            lastNoticeUserText = AppLanguage.v2rayT(ctx, ExitPickPure.fallbackNoticeFa(exit, exitName), ExitPickPure.fallbackNoticeEn(exit, exitName))
        } else if (dialable >= 0) {
            log("Psiphon: $dialable dialable servers for method=$runMethod region=${exit.ifBlank { "auto" }}" +
                if (runMethod == PsiphonMethodsPure.METHOD_CDN) " provider=${PsiphonMethodsPure.providerDisplayName(provider)}" else "")
        }

        // v1.12 CxkM item 5 — the scanner values this connect
        // dials with, in one line (the CxkM log had no scan
        // trace at all: the values were consumed but invisible).
        // v1.14: the method + CDN provider ride the same line
        // (the dial's limits come from the method, the edge
        // lists from the provider).
        try {
            val clean = PsiphonOptions.cleanIps(ctx).split(',', '\n')
                .map { it.trim() }.filter { it.isNotEmpty() }
            val edge = PsiphonOptions.cdnEdgeIps(ctx).split(',', '\n')
                .map { it.trim() }.filter { it.isNotEmpty() }
            // v1.19 (audit BUG-46): the line reports BOTH counts —
            // the merged store AND the provider-scoped list the
            // build actually uses (the old line logged only the
            // merged count while the build used the scoped one).
            val provider = PsiphonOptions.cdnProvider(ctx)
            val scopedEdge = try {
                PsiphonOptions.cdnEdgeIpsFor(ctx, provider).size
            } catch (_: Exception) { -1 }
            log("Psiphon scanner values: method $runMethod, " +
                "CDN provider $provider, " +
                "${clean.size} clean IPs, ${edge.size} CDN edge IPs (merged) / $scopedEdge provider-scoped, " +
                "meek SNI ${PsiphonOptions.meekSni(ctx).ifBlank { "—" }}, " +
                "Akamai SNI ${PsiphonOptions.akamaiSni(ctx).ifBlank { "—" }}, " +
                "Fastly SNI ${PsiphonOptions.fastlySni(ctx).ifBlank { "—" }}, " +
                "Bunny SNI ${PsiphonOptions.bunnySni(ctx).ifBlank { "—" }}")
        } catch (_: Exception) {}

        // v1.23 — the ordered candidates are computed HERE
        // (before the pre-resolve), because the pair
        // verification pass needs the dial SNIs and the config
        // build needs both the candidates and the pairs.
        // (v1.22 computed them inside the buildConfigJson
        // call, after the pre-resolve.) Non-cdn methods keep
        // the filtered list as-is (no ordering).
        val cdnCandidates: List<String> = if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            try {
                val lastEntry = readLastEntry(ctx)
                PsiphonConfigPure.candidatesForDial(allEntries, runMethod, provider, exitForDial, lastEntry)
            } catch (_: Exception) { emptyList() }
        } else emptyList()

        // v1.45 (Fix 1) — the winner direct dial, decided HERE
        // (before the ScanGate scan and the pair verify, so both
        // are skipped): a fresh usable winner for (network,
        // provider) dials its (IP, SNI) DIRECTLY — no scan, no
        // verify wait, no parallel candidate racing, single
        // candidate, no ladder step-wait. The v1.44 winner only
        // reordered/led and the winner-led tap was SLOWER
        // (12.8 s vs 7.1 s, clear-data log: the library raced
        // ~10 candidates, candidateNumber: 10); the fastest
        // tap-start -> ConnectedServer observed is ~5.8 s with a
        // single candidate (candidateNumber: 0). Honest floor
        // ~6 s — never sub-3 s. On failure the entry slot is
        // cleared and the retry falls back to the normal
        // scan+ladder path (clearWinnerIfLed).
        val directDial: WinnerDirectDialPure.DirectDial? =
            if (runMethod == PsiphonMethodsPure.METHOD_CDN && !mahsaMode) directDialFor(ctx, provider, cdnCandidates) else null
        lastAttemptDirectDial = directDial != null
        lastConnectedHostHeader = ""
        if (directDial != null) log(WinnerDirectDialPure.directDialLogLine(directDial.winner))

        // v1.39 (I/ScanGatePure) — CONDITIONAL auto-scan, per
        // section: a FILLED section NEVER auto-scans (no scan on
        // launch, in the background, or on a connect tap); an
        // EMPTY section (no stored pair whose SNI this provider's
        // entries actually dial, and no edge IPs for it) runs the
        // bounded manual scan (30 s, same tested-only rules)
        // BEFORE the connect attempt. If it finds nothing, the
        // connect still proceeds via the last-resort dial with a
        // clear Persian message. The ladder tiers (tierMode) skip
        // this — the ladder manages its own tiers.
        // v1.45 (Fix 1/2B): a direct dial and a MahsaNG-mode dial
        // never auto-scan — the direct dial needs no scan at all,
        // and the MahsaNG-mode dial needs no pairs.
        if (runMethod == PsiphonMethodsPure.METHOD_CDN && !tierMode && directDial == null && !mahsaMode) {
            val entryJsons = try {
                cdnCandidates.mapNotNull { line -> PsiphonConfigPure.decodeServerEntry(line) }
            } catch (_: Exception) { emptyList() }
            val sectionPairs = try {
                PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx))
                    .filter { p -> entryJsons.any { PsiphonConfigPure.sniMatchesDial(p.sni, it) } }
            } catch (_: Exception) { emptyList() }
            val sectionIps = try { PsiphonOptions.cdnEdgeIpsFor(ctx, provider) } catch (_: Exception) { emptyList() }
            val sectionFilled = ScanGatePure.sectionFilled(sectionPairs.size, sectionIps.size)
            if (ScanGatePure.scanTrigger(explicitTap = false, sectionFilled = sectionFilled) ==
                ScanGatePure.ScanTrigger.AUTO_EMPTY_SECTION) {
                val display = PsiphonMethodsPure.providerDisplayName(provider)
                log(ScanGatePure.autoScanLogLine(display))
                val report = try {
                    PsiphonAutoScanner.scanAndFillSync(ctx)
                } catch (t: Throwable) {
                    log("Psiphon scan: auto-scan threw (${t.javaClass.simpleName}) — the connect proceeds via the last-resort dial")
                    null
                }
                if (report != null && report.verifiedAnything) {
                    log("Psiphon scan: auto-scan verified values for $display — the connect uses them")
                } else {
                    lastNoticeUserText = AppLanguage.v2rayT(ctx, ScanGatePure.EMPTY_STORE_CONNECT_FA, ScanGatePure.EMPTY_STORE_CONNECT_EN)
                    log("Psiphon scan: auto-scan found nothing for $display — the connect still proceeds via the last-resort dial")
                }
            }
        }

        // v1.11 (3bFt): pre-resolve the fronting hostnames over the
        // plain network BEFORE any TUN exists — the dial must never
        // depend on in-TUN DNS. PsiphonAutoScanner writes the
        // verified IPs into PsiphonOptions itself, so the config
        // built below feeds them to the dial as preresolved CIDRs.
        // A scanner failure never aborts the connect.
        // v1.19 (S-04 + S-05 + BUG-41): the pre-resolve runs IN
        // PARALLEL with the WARP leg (it touches only DNS + the
        // merged store; the leg touches only the aether CLI) and
        // is JOINED before the config is built — so the config
        // always sees the resolved IPs, and the leg never waits
        // for DNS. The direct method never uses preresolved IPs,
        // so it skips the pre-resolve entirely (S-05). A fresh
        // (< 1 h) pre-resolve is skipped too (BUG-41/S-10).
        // v1.23 CORRECTION: the CDN dial's pre-resolve is the
        // PAIR VERIFICATION pass ([PsiphonAutoScanner.verifyDialPairs]):
        // the stored edge IPs are TLS-verified against the
        // DIAL's own SNIs and the verified (IP, SNI) pairs feed
        // the preresolved map — the v1.22 "skipped" shape hung
        // on this network's poisoned DNS (Q7Hf: every direct
        // dial silent for 20 s), and the v1.21 range-filed map
        // poisoned the dial (v1.13). It still runs for conduit
        // (map kept) and the settings-page scan is untouched.
        // The pair result rides in [pairResult] (the background
        // thread writes it for the NEXT tap; the config build below
        // reads the STORED pairs — v1.39 never joins the thread).
        val pairResult = arrayOf<List<PsiphonConfigPure.VerifiedSniPair>?>(null)
        // v1.25 (item 2d) — true only when this dial took the
        // cached-pairs skip path below. A dial failure with the
        // cached set (FAILURE (i)) invalidates the stamp so the
        // next tap re-verifies instead of reusing the dead set.
        var usedCachedPairs = false
        val preResolveThread: Thread? = if (runMethod == PsiphonMethodsPure.METHOD_DIRECT) {
            null
        } else if (runMethod == PsiphonMethodsPure.METHOD_CDN && (directDial != null || mahsaMode)) {
            // v1.45 (Fix 1/2B): NO pair-verify thread at all — the
            // direct dial feeds its single winner pair straight
            // into the map; the MahsaNG-mode dial feeds none
            // (live DNS). The dial starts at once.
            if (directDial != null) pairResult[0] = listOf(directDial.pair)
            else pairResult[0] = emptyList()
            if (mahsaMode) log(MahsaNgModePure.dialLogLine())
            null
        } else if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            val storedPairs = try {
                // v1.25 (item 4): the read-path demotion filter —
                // the skip decision (coverage) and the dial both
                // use the FILTERED set, so a dial whose coverage
                // depended on a demoted IP re-verifies instead.
                PsiphonAutoScanner.filterDemotedPairs(ctx,
                    PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
            } catch (_: Exception) { emptyList() }
            // v1.25 (item 3) — FRESH now also requires the stamped
            // network key to match the current network: pairs
            // verified on "mci" do not satisfy the skip path on
            // "wifi" (jQx8). A key mismatch forces a background
            // re-verify instead of reusing stale pairs.
            if (skipPairVerify) {
                log("Psiphon pair verify: done once for the whole CDN auto ladder — this tier dials the stored pairs (${storedPairs.size})")
                pairResult[0] = storedPairs
                null
            } else if (!forceFreshVerify && storedPairs.isNotEmpty() && PsiphonAutoScanner.preresolveFresh(ctx) &&
                PsiphonConfigPure.pairsCoverDialSnis(storedPairs, cdnCandidates) &&
                PsiphonAutoScanner.preresolveNetworkMatches(ctx) &&
                // v1.38 (item A): a fresh set is skippable only with
                // >= 3 pairs on >= 2 IPs (log M8F4: 1 pair on 1 IP
                // was skipped, then dialled 28 s and died on every
                // entry). A thin set re-verifies instead.
                FreshSkipPure.skipEligible(storedPairs)) {
                log("Psiphon pair verify: skipped — fresh (< 1 h) verified (IP, SNI) pairs already cover this dial (${storedPairs.size} pairs)")
                // v1.39 (B8): the live-DNS top-up is GONE from the
                // connect path — it resolves the dial SNIs over
                // DoH-first DNS (blocked on the user's network) and
                // paid seconds before every dial. The top-up runs in
                // the background refresh instead (for the next tap).
                pairResult[0] = try {
                    PsiphonAutoScanner.filterDemotedPairs(ctx,
                        PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
                } catch (_: Exception) { storedPairs }
                usedCachedPairs = true
                null
            } else {
                // v1.38 (item A): the fresh set exists and covers the
                // dial but is too thin to trust (1 pair on 1 IP in log
                // M8F4) — say so; the background re-verify below
                // refreshes it for the next tap instead of this dial
                // waiting for it.
                // v1.44 (Issue 3): the same condition, evaluated ONCE
                // — the thin join below reuses it instead of
                // re-testing the fresh/cover/network rule a third
                // time (the skip branch above already tested it).
                val thinIneligible = !forceFreshVerify && storedPairs.isNotEmpty() && PsiphonAutoScanner.preresolveFresh(ctx) &&
                    PsiphonConfigPure.pairsCoverDialSnis(storedPairs, cdnCandidates) &&
                    PsiphonAutoScanner.preresolveNetworkMatches(ctx)
                if (thinIneligible) {
                    log(FreshSkipPure.ineligibleLogLine(storedPairs.size, FreshSkipPure.distinctIpCount(storedPairs)))
                }
                // v1.39 (B/FastConnectPure): the pair verify runs
                // in the BACKGROUND and is NEVER JOINED before the
                // dial. The v1.38 shape joined it for up to 15 s
                // (PRE_RESOLVE_BUDGET_MS) before the config was
                // built — pre-dial work MahsaNG never does. The
                // dial below uses the STORED pairs (filtered) as-is;
                // the background thread updates the store for the
                // next tap. Per-tap verification may check
                // candidates for the immediate dial, but it must
                // NOT persist new values into the stores
                // (ScanGatePure — only the manual scan and the
                // user's own edits write the stores). The verify
                // thread writes the pair store for the NEXT tap;
                // that is the background refresh's job, not this
                // dial's.
                // v1.44 (Issue 3): ONE exception to never-join —
                // a THIN stored set is joined (bounded 8 s) below.
                // The v1.39 shape dialled the stale thin set while
                // the verify dropped its only IP (SEQb); thick
                // sets still never join.
                // v1.43 (B5, log SEQb 17:06:18): the in-tap RETRY
                // (forceFreshVerify) used to dial the stale pair the
                // fresh verify dropped 8 s later. Now the retry JOINS a
                // verify (bounded RetryVerifyPure.JOIN_VERIFY_MAX_MS):
                // attempt 1's background verify when it ran for this
                // provider (it finished during attempt 1's 28 s), else a
                // fresh one — and dials its OUTPUT.
                val prev = bgVerifyThread
                if (RetryVerifyPure.joinsVerify(forceFreshVerify) && prev != null && bgVerifyProvider == provider &&
                    System.currentTimeMillis() - bgVerifyStartedMs < BG_VERIFY_REUSE_MS) {
                    try { prev.join(RetryVerifyPure.JOIN_VERIFY_MAX_MS) } catch (_: InterruptedException) {}
                    pairResult[0] = bgVerifyResult
                    log("Psiphon pair verify (retry): attempt 1's verify ${if (prev.isAlive) "still running after ${RetryVerifyPure.JOIN_VERIFY_MAX_MS / 1000}s — dialling the store re-read" else "finished — the retry dials ITS output (${bgVerifyResult?.size ?: 0} pairs; dropped pairs are gone)"}")
                    null
                } else {
                    val th = Thread({
                        try {
                            val r = PsiphonAutoScanner.verifyDialPairs(ctx, cdnCandidates, log)
                            pairResult[0] = r
                            bgVerifyResult = r
                        } catch (t: Throwable) {
                            log("Psiphon pair verify threw: ${t.javaClass.simpleName}: ${t.message} — continuing without preresolved pairs")
                            pairResult[0] = emptyList()
                        }
                    }, "psiphon-pair-verify")
                    bgVerifyResult = null
                    bgVerifyProvider = provider
                    bgVerifyStartedMs = System.currentTimeMillis()
                    bgVerifyThread = th
                    th.apply { isDaemon = true; start() }
                    // v1.44 (Issue 3, SEQb 17:06:18–17:06:26): a
                    // THIN stored set is JOINED (bounded 8 s) before
                    // the dial — the v1.39 never-join shape dialled
                    // the stale set while the verify dropped its
                    // only IP (the pin a854.w7.akamai.net on
                    // 23.44.201.139 was hammered 24 times after the
                    // verify proved it dead). Thick sets keep the
                    // never-join fast path — the join fires only
                    // when the set is thin, which in practice is
                    // the Akamai shape (Fastly/Bunny hold ~100
                    // pairs). The dial uses the join's output via
                    // pairResult[0]; a timeout falls back to the
                    // store re-read, as the B5 retry join does.
                    // thinIneligible (above) already proved the set
                    // fresh, covering and on this network — the
                    // join adds only the thinness test
                    // (AkamaiThinJoinPure.shouldJoinThinVerify is
                    // the same decision in pure form, pinned by
                    // TestV144Model).
                    val thinJoin = thinIneligible && AkamaiThinJoinPure.isThinStoredSet(storedPairs)
                    if (RetryVerifyPure.joinsVerify(forceFreshVerify)) {
                        try { th.join(RetryVerifyPure.JOIN_VERIFY_MAX_MS) } catch (_: InterruptedException) {}
                        log("Psiphon pair verify (retry): joined ${if (th.isAlive) "— still running after ${RetryVerifyPure.JOIN_VERIFY_MAX_MS / 1000}s, dialling the store re-read" else "— the retry dials its output (${pairResult[0]?.size ?: 0} pairs)"}")
                        if (th.isAlive) pairResult[0] = null
                        null
                    } else if (thinJoin) {
                        log(AkamaiThinJoinPure.joinLogLine(PsiphonMethodsPure.providerDisplayName(provider), storedPairs.size, FreshSkipPure.distinctIpCount(storedPairs)))
                        try { th.join(AkamaiThinJoinPure.JOIN_WAIT_MS) } catch (_: InterruptedException) {}
                        if (th.isAlive) {
                            log("Psiphon pair verify: thin join timed out after ${AkamaiThinJoinPure.JOIN_WAIT_MS / 1000}s — dialling the stored pairs as before")
                            pairResult[0] = null
                        } else {
                            log("Psiphon pair verify: thin join finished — the dial uses its output (${pairResult[0]?.size ?: 0} pairs; dropped pairs are gone)")
                        }
                        null
                    } else th
                }
            }
        } else if (PsiphonAutoScanner.preresolveFresh(ctx) && PsiphonAutoScanner.preresolveNetworkMatches(ctx)) {
            log("Psiphon pre-resolve: skipped — fresh (< 1 h) results already stored")
            null
        } else {
            Thread({
                try {
                    val resolved = PsiphonAutoScanner.preResolveFrontingHosts(ctx, log)
                    val resolvedCount = resolved.values.sumOf { it.size }
                    log("Psiphon pre-resolve: ${resolved.size} fronting hosts, $resolvedCount IPs resolved")
                } catch (t: Throwable) {
                    log("Psiphon pre-resolve threw: ${t.javaClass.simpleName}: ${t.message} — continuing without preresolved IPs")
                }
            }, "psiphon-preresolve").apply { isDaemon = true; start() }
        }

        // v1.21 — the WARP leg is raised ONLY for the direct
        // method. A refused-gateway list from an earlier run never
        // carries over — a 400/TLS refusal was that session's
        // verdict, not this run's. (clearRefusedMasque is leg-only
        // — it clears the leg's refused-gateway set — so it lives
        // inside the chained branch, not before it.)
        // v1.39 (B): NO join of the pre-resolve / pair-verify
        // thread before the config is built — the dial uses the
        // stored pairs as-is and starts at once (MahsaNG dials
        // immediately). The background thread updates the store
        // for the next tap. (S-04's join is deleted.)
        val upstreamProxyUrl: String
        if (chained) {
            try { AetherBridge.clearRefusedMasque() } catch (_: Exception) {}
            log(ConnectTracePure.phaseLine("Chain: raising WARP leg", 0L, "SOCKS $WARP_LEG_SOCKS"))
            // v1.28 (item 11): a WARP-leg failure is retried inside
            // the tap too (counts as a real attempt).
            lastAttemptReachedDial = true
            val legUp = raiseWarpLeg(ctx, log, startedAt, budgetMs, methodOverride,
                legCapOverrideMs = if (ladder != null) AutoLadderPure.WARP_LEG_MS else null)
            if (!legUp) {
                log("Psiphon: WARP leg failed — chain aborted (Psiphon never started)")
                lastStepOutcome = "warp-leg-failed"
                return false
            }
            upstreamProxyUrl = "socks5://$activeLegSocks"
            log(ConnectTracePure.phaseLine("Chain: outer leg ready — starting Psiphon through it",
                System.currentTimeMillis() - startedAt))
        } else {
            upstreamProxyUrl = ""
            log("Psiphon: direct dial — no WARP leg raised, no upstream proxy (the dial goes straight to the fronting CDN)")
        }

        // v1.25 (item 2d) — FAILURE (ii), v1.39 shape: the stored
        // pairs cover nothing for this dial (judged on the FILEABLE
        // set — demoted IPs do not count). The dial proceeds with
        // the last-resort path below; a full re-scan runs in the
        // background (the background verify thread is already
        // running — this schedules the fuller re-scan for the next
        // tap). No join is paid for this check.
        // v1.45 (Fix 1/2B): skipped on a direct dial and on a
        // MahsaNG-mode dial — neither needs the coverage check.
        if (runMethod == PsiphonMethodsPure.METHOD_CDN && !SimpleConnect.cancelled && !tierMode && directDial == null && !mahsaMode) {
            try {
                val merged = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx))
                // v1.25 (item 4): coverage is judged on the
                // FILEABLE set (demoted IPs do not count — the
                // dial files the filtered map, not the raw store).
                val filed = PsiphonAutoScanner.filterDemotedPairs(ctx, merged)
                if (!PsiphonConfigPure.pairsCoverDialSnis(filed, cdnCandidates)) {
                    log("Psiphon pair verify: stored pairs cover nothing for this dial — a full re-scan runs in the background")
                    PsiphonAutoScanner.refreshPairsInBackground(ctx, cdnCandidates, log, verifyFirst = false)
                }
            } catch (_: Exception) {}
        }

        // VPN permission first (v1.9-fix): Builder.establish()
        // in the service throws SecurityException when the app
        // is not the prepared VPN app — failing HERE, with the
        // reason, beats a silent TUN death inside the service.
        // (The home page already asks for permission before a
        // connect; this is the headless/race path's guard.)
        try {
            if (android.net.VpnService.prepare(ctx) != null) {
                log("Psiphon: VPN permission not granted — grant it from the home page first (Psiphon needs its own TUN)")
                return false
            }
        } catch (t: Throwable) {
            log("Psiphon: VPN permission check threw: ${t.javaClass.simpleName}: ${t.message}")
            return false
        }

        // Region note (v1.9-fix): the region is a SERVER FILTER
        // on the method's config (EgressRegion) — the dial starts
        // at once with its normal budget. There is no 25 s region
        // phase any more; the old line read as a pre-dial wait
        // and the user cancelled inside it.
        if (exitForDial.isNotBlank()) {
            log("Psiphon: preferred exit $exitForDial (server filter on the method — first dial starts at once)")
        }

        // v1.23 — the verified pairs for this dial (the pair
        // thread's result, else the stored pairs it wrote).
        // With no pairs the map is EMPTY and the dial resolves
        // the meek host itself — logged loudly, never silent.
        val verifiedPairsBase: List<PsiphonConfigPure.VerifiedSniPair> =
            if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
                pairResult[0] ?: try {
                    // v1.25 (item 4): the read-path demotion filter
                    // (the fallback re-read — pairResult is already
                    // filtered via the skip branch / verifyDialPairs).
                    PsiphonAutoScanner.filterDemotedPairs(ctx,
                        PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
                } catch (_: Exception) { emptyList() }
            } else emptyList()
        // v1.40 (#2a): the user-entered pairs, re-derived fresh
        // for THIS dial (userPairsForDial — the single source of
        // truth), FIRST. A user pair is in the dial even when it
        // was never verified (never admitted by the tested-only
        // gate, never in the verified store): the J-ordering
        // below only re-orders pairs already in the set, so
        // without this step a never-verified user pair could
        // never appear at all (KyTx: 185.25.50.89 was in no
        // candidate set). A user pair on a demoted IP is still
        // attempted — the user value outranks the demotion
        // (the store re-read above filters demoted pairs; the
        // user re-derivation deliberately does not).
        val verifiedPairsAll: List<PsiphonConfigPure.VerifiedSniPair> =
            if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
                val userPairs = try { PsiphonAutoScanner.userPairsForDial(ctx, cdnCandidates, provider) } catch (_: Exception) { emptyList() }
                UserDialPure.mergeUserPairsFirst(userPairs, verifiedPairsBase)
            } else emptyList()
        // v1.26 (CDN-edge bug, rdbx) — the "CDN edge IPs" pick
        // dials ONLY its own edge IPs: the pairs are scoped to the
        // IPs in the CDN Edge IPs store, and only the entries whose
        // fronting provider HAS such an IP in the map are dialled.
        // An entry with no map key would make the library resolve
        // its meek host over live DNS — the silent fall to Akamai
        // fronting seen in rdbx. Nothing to dial = a VISIBLE
        // failure (never a fallback to auto / Akamai / live DNS).
        val edgePick = runMethod == PsiphonMethodsPure.METHOD_CDN &&
            PsiphonMethodsPure.sanitizeCdnProvider(provider) == PsiphonMethodsPure.CDN_EDGE
        var verifiedPairs: List<PsiphonConfigPure.VerifiedSniPair> = if (edgePick) {
            // v1.28 (item 8): the edge store is the MERGED store — it
            // also holds the Akamai / Fastly / Bunny scan results, so
            // the v1.26/1.27 edge pick could dial a Fastly-fronted
            // entry through a scanned Fastly IP (user: "edge connected
            // via Fastly"). Edge = only IPs outside those providers'
            // ranges, only entries not fronted by them.
            // v1.37 (item B): the store gate applies ONLY when the
            // store is non-empty — with 0 stored edge IPs the v1.26
            // rule blocked edge COMPLETELY (log mKXh 18:41:50: 51
            // verified pairs, 0 on the user's 0 edge IPs, NOT
            // dialling). An empty store means no gate: the verified
            // pairs feed the map directly.
            val edgeIps = try {
                EdgeStrictPure.edgeOnlyIps(PsiphonOptions.cdnEdgeIpsFor(ctx, PsiphonMethodsPure.CDN_EDGE)) { CdnPools.detect(it) }
            } catch (_: Exception) { emptyList() }
            EdgeEmptyStorePure.edgePairs(verifiedPairsAll, edgeIps).also {
                if (EdgeEmptyStorePure.storeGateApplies(edgeIps)) {
                    log("Psiphon edge pick: ${it.size} of ${verifiedPairsAll.size} verified pairs are on the user's ${edgeIps.size} CDN edge IPs — only these feed the map")
                } else {
                    log(EdgeEmptyStorePure.emptyStoreLogLine(verifiedPairsAll.size))
                }
            }
        } else verifiedPairsAll
        // v1.39 (J/a) — a filled section connects using the USER-entered
        // values FIRST: the pairs on the user's own edge IPs for this
        // provider lead the dial, scanned pairs follow. The log shows
        // when a user-entered value is used. The user pairs + provider
        // are recorded for the post-failure dialog (J): when this tap
        // fails, they are re-checked and, if confirmed dead, the
        // activity is offered the auto-scan dialog.
        val userIpsForProvider: List<String> = if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            try { PsiphonOptions.userEdgeIpsFor(ctx, provider) } catch (_: Exception) { emptyList() }
        } else emptyList()
        val userPairsInDial: List<PsiphonConfigPure.VerifiedSniPair> =
            if (userIpsForProvider.isEmpty()) emptyList()
            else verifiedPairs.filter { it.ip.trim() in userIpsForProvider.map { u -> u.trim() }.toSet() }
        if (userPairsInDial.isNotEmpty()) {
            val display = PsiphonMethodsPure.providerDisplayName(provider)
            log("Psiphon user values: ${userPairsInDial.size} user-entered pair(s) lead this dial for $display " +
                "(${userPairsInDial.joinToString { "${it.ip} (${it.sni})" }}) — scanned pairs follow")
            verifiedPairs = UserValuesFlowPure.orderPairsFirst(userPairsInDial, verifiedPairs.filter { it !in userPairsInDial })
        }
        lastAttemptUsedUserValues = userPairsInDial.isNotEmpty()
        lastAttemptProvider = if (runMethod == PsiphonMethodsPure.METHOD_CDN) provider else ""
        lastAttemptUserPairs = userPairsInDial
        // v1.44 (Feature 4): reset every dial — the fast path
        // below sets it only when the winner actually leads;
        // a stale true from an earlier dial would clear a
        // winner that never led this one.
        lastAttemptWinnerLed = false
        var dialCandidates: List<String> = cdnCandidates
        // v1.45 (Fix 1): the direct dial hands the library exactly
        // ONE candidate — the winner's entry. The demotion filter
        // below still runs on it (a demotion that landed after
        // the decision holds the entry back, safely).
        if (directDial != null) dialCandidates = listOf(directDial.entryHex)
        // v1.39 (G/B9) — the 0-byte demotion bites IMMEDIATELY, in
        // THIS tap: demoted IPs are removed from the candidate list
        // handed to the dial (DemotionBitePure), not just from the
        // pair store. BA26 demoted 151.101.130.107 at 02:05:37.78
        // and re-dialled it at 02:05:38.12 / 02:05:39.42 because the
        // library's iterator held it as a replay candidate; the
        // config-side half is DisableReplay=true for the cdn dial.
        if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            val demoted = try { PsiphonAutoScanner.demotedIps(ctx) } catch (_: Exception) { emptySet() }
            if (demoted.isNotEmpty() && dialCandidates.isNotEmpty()) {
                val before = dialCandidates.size
                dialCandidates = DemotionBitePure.filterDialCandidates(dialCandidates, demoted) { line ->
                    try {
                        PsiphonConfigPure.decodeServerEntry(line)?.let { PsiphonConfigPure.ipOfEntryJson(it) }
                    } catch (_: Exception) { null }
                }
                if (dialCandidates.size != before) {
                    log("Psiphon demotion: ${before - dialCandidates.size} demoted-IP candidate(s) held back from this dial (0-byte demotion bites immediately)")
                }
            }
        }
        // v1.42 (sC3C, user order): the server list has NO
        // edge-fronted entry at all (bundled: 13 Akamai + 3 Fastly +
        // 1 Bunny, 0 other) — the strict v1.28 rule below could
        // never dial. Edge then dials the fronted entries through the
        // verified pairs / the user's edge IPs, and with no pair at
        // all through live DNS of the entries' own fronting
        // addresses (the bounded last-resort dial further down).
        // With edge-fronted entries present the strict rule is
        // unchanged.
        val edgeFallback = edgePick && EdgeFallbackPure.noEdgeFrontedEntries(cdnCandidates)
        if (edgeFallback) {
            verifiedPairs = EdgeFallbackPure.pairsForFallback(verifiedPairs, verifiedPairsAll, cdnCandidates)
            val keys = PsiphonConfigPure.verifiedPreresolvedCidrs(verifiedPairs, cdnCandidates).keys
            dialCandidates = EdgeFallbackPure.edgeDialEntries(cdnCandidates, keys)
            log(EdgeFallbackPure.fallbackLogLine(dialCandidates.size, cdnCandidates.size, verifiedPairs.size))
        }
        if (edgePick && !edgeFallback) {
            val edgeOnly = EdgeStrictPure.edgeOnlyEntries(cdnCandidates)
            val keys = PsiphonConfigPure.verifiedPreresolvedCidrs(verifiedPairs, edgeOnly).keys
            dialCandidates = EdgeStrictPure.edgeDialEntries(cdnCandidates, keys)
            log("Psiphon edge pick: ${dialCandidates.size} of ${cdnCandidates.size} fronted entries are edge-fronted (not Akamai/Fastly/Bunny) and covered by an edge IP or IP-literal fronts — the others are NOT dialled (no live-DNS fallback, no major-CDN front)")
            if (dialCandidates.isEmpty()) {
                // v1.47 (item 3, English audit): was Persian-only.
                val userText = AppLanguage.v2rayT(ctx,
                    "برای «لبهٔ CDN» سرور یا آی‌پی لبهٔ جداگانه‌ای (غیر از Akamai/Fastly/Bunny) پیدا نشد — «اسکن خودکار» را بزن یا ارائه‌دهندهٔ دیگری انتخاب کن",
                    "No server or separate edge IP found for “CDN edge” (other than Akamai/Fastly/Bunny) — tap “Auto scan” or pick another provider")
                log("Psiphon: CDN edge pick has no verified edge IP covering any fronted entry — NOT dialling another provider, NOT falling back to live DNS")
                lastFailureUserText = userText
                try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
                try {
                    if (!SimpleConnect.cancelled && !tierMode) {
                        PsiphonAutoScanner.refreshPairsInBackground(ctx, cdnCandidates, log, verifyFirst = true)
                    }
                } catch (_: Exception) {}
                return false
            }
        }
        // v1.27 (item 4) — the FAST PATH: the preresolved map
        // carries only the best verified pairs — the last-good
        // pair first, then the lowest measured TLS latency, at
        // most CdnFastPathPure.DIAL_PAIRS_PER_SNI per SNI. The
        // library's parallel workers each draw an IP from this
        // short list, so the dial races the top few IPs instead
        // of up to 200 mostly slow / meek-dead ones.
        val rankedPairs: List<PsiphonConfigPure.VerifiedSniPair> =
            if (runMethod == PsiphonMethodsPure.METHOD_CDN && verifiedPairs.isNotEmpty()) {
                try {
                    val now = System.currentTimeMillis()
                    val lat = CdnFastPathPure.latencyIndex(
                        CdnFastPathPure.parseLatencies(PsiphonOptions.pairLatencies(ctx)), now)
                    val lastGood = CdnFastPathPure.parseLastGood(PsiphonOptions.lastGoodPair(ctx, provider))
                    // v1.44 (Feature 4, winner lock): the winner
                    // leads ONLY when it is usable, belongs to THIS
                    // provider, the dial is CDN and no user-entered
                    // values govern it (WinnerLockPure.shouldLead).
                    // In particular a user-governed dial passes null
                    // — rankPairs would otherwise put the last-good
                    // ahead of the user pairs ordered first above —
                    // and a cross-provider winner never leads (the
                    // v1.44 store holds one slot per (network,
                    // provider); the stored ID is the Psiphon
                    // provider ID, a legacy cdnPart also matches).
                    val winnerLeads = WinnerLockPure.shouldLead(
                        CdnFastPathPure.lastGoodUsable(lastGood, now),
                        lastGood == null || lastGood.providerId.isBlank() ||
                            lastGood.providerId == PsiphonConfigPure.frontingProviderIdFor(provider) ||
                            lastGood.providerId.equals(provider, ignoreCase = true),
                        runMethod == PsiphonMethodsPure.METHOD_CDN,
                        lastAttemptUsedUserValues)
                    val leadLastGood = if (winnerLeads) lastGood else null
                    // v1.35 (item A): the diversified pick — top 6/SNI
                    // AND at most 3 pairs per single IP, with the
                    // live-DNS anycast IPs always included.
                    // v1.40 (#2a): the user's IPs are always
                    // included too (like the live-DNS IPs) — the
                    // top-6/SNI + max-3/IP caps must never cut a
                    // user-entered pair.
                    val liveDns = try { DialDiversityPure.parseLiveDnsIps(PsiphonOptions.liveDnsIps(ctx)) } catch (_: Exception) { emptySet() }
                    val alwaysIncludeIps = liveDns + UserDialPure.alwaysIncludeUserIps(userPairsInDial)
                    val picked = WinnerLockPure.orderWinnerFirst(
                        DialDiversityPure.selectDiversifiedDialPairs(verifiedPairs, lat, leadLastGood, now, alwaysIncludeIps = alwaysIncludeIps),
                        leadLastGood, now)
                    val lead = picked.firstOrNull()
                    val leadIsLastGood = lead != null && CdnFastPathPure.lastGoodUsable(leadLastGood, now) &&
                        lead.ip == leadLastGood?.ip && lead.sni.equals(leadLastGood.sni, ignoreCase = true)
                    lastAttemptWinnerLed = leadIsLastGood
                    if (leadIsLastGood && lastGood != null) log(WinnerLockPure.winnerLeadLogLine(lastGood))
                    log("Psiphon fast path: ${picked.size} of ${verifiedPairs.size} verified pairs enter the map " +
                        "(top ${CdnFastPathPure.DIAL_PAIRS_PER_SNI}/SNI, max ${DialDiversityPure.MAX_PAIRS_PER_IP}/IP by measured latency" +
                        (if (liveDns.isNotEmpty()) "; live-DNS ${liveDns.size} IP(s) always included" else "") +
                        (if (userPairsInDial.isNotEmpty()) "; user ${UserDialPure.alwaysIncludeUserIps(userPairsInDial).size} IP(s) always included" else "") +
                        (if (leadIsLastGood) "; last-good ${lead?.ip} (${lead?.sni}) leads" else "") +
                        (if (lead != null && !leadIsLastGood) "; fastest ${lead.ip} ${lat[CdnFastPathPure.key(lead.ip, lead.sni)]?.let { "$it ms" } ?: "(unmeasured)"}" else "") + ")")
                    picked
                } catch (_: Exception) { verifiedPairs }
            } else verifiedPairs
        // v1.37 (item C): set when this dial takes the bounded
        // last-resort path below (0 verified pairs) — the wait
        // loop clamps its budget to 10 s (see dialBudgetMs).
        var lastResortDial = false
        if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            if (rankedPairs.isEmpty()) {
                // v1.37 (item C): ZERO verified (IP, SNI) pairs —
                // v1.36 refused outright here (log K7wS: the
                // library would resolve the meek host itself on
                // this network's poisoned DNS for 64 s). A fresh
                // install (empty stores) could then NEVER connect
                // via CDN, so the refusal is NARROWED: a tier dial
                // the ladder did not designate as the last resort
                // still fails fast (the ladder moves to the next
                // tier, and the pin-lock loud failure keeps the
                // 0-pair message naming the provider); every other
                // 0-pair dial takes ONE bounded last-resort dial
                // on library DNS instead — a single startTunneling
                // with the 10 s UNVERIFIED_TIER_BUDGET_MS bound, so
                // poisoned DNS can burn at most ~10 s. The message
                // says it is a last resort, in Persian, up front.
                // lastAttemptReachedDial is set true below (the
                // dial really runs), so connectWithRetry may still
                // spend its one retry on it.
                // v1.38 (item B): the wired decision is
                // PinnedLastResortPure — v1.37's branch
                // (`tierMode && !lastResort`) fired for EVERY pinned
                // 0-pair dial because the pinned path wires
                // tierMode=true, so the last-resort dial never ran
                // (log M8F4: ZERO "last-resort" lines). A pinned
                // 0-pair dial has no next tier to move to, so it
                // takes the last-resort dial like a non-tier dial.
                // v1.45 (Fix 2B): the MahsaNG-mode dial has ZERO
                // verified pairs BY DESIGN — no SNI pin, no
                // preresolved map, live DNS. It is NOT a
                // last-resort dial: it takes the attempt budget
                // (not the 10 s last-resort clamp) and never fails
                // fast here — the library dials the entries' own
                // fronting addresses.
                if (mahsaMode) {
                    log("Psiphon MahsaNG-mode Akamai dial: 0 verified pairs by design — the library resolves the meek host over live DNS (attempt budget, not the 10 s last-resort clamp)")
                } else if (PinnedLastResortPure.zeroPairAction(tierMode, lastResort, pinned) == PinnedLastResortPure.ZeroPairAction.FAIL_FAST) {
                    val display = PsiphonMethodsPure.providerDisplayName(provider)
                    // v1.47 (item 3, English audit): was Persian-only.
                    val userText = AppLanguage.v2rayT(ctx,
                        ZeroPairFailFastPure.pinnedMessageFa(display),
                        ZeroPairFailFastPure.pinnedMessageEn(display))
                    log("Psiphon: NO verified (IP, SNI) pairs for this dial — NOT dialling $display (the preresolved map is EMPTY; the library would resolve the meek host on poisoned DNS)")
                    lastFailureUserText = userText
                    try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
                    return false
                } else {
                    val display = PsiphonMethodsPure.providerDisplayName(provider)
                    lastResortDial = true
                    // v1.47 (item 3, English audit): was Persian-only.
                    val userText = AppLanguage.v2rayT(ctx,
                        LastResortDialPure.lastResortMessageFa(display),
                        LastResortDialPure.lastResortMessageEn(display))
                    log(LastResortDialPure.logLine(display))
                    lastFailureUserText = userText
                }
            } else {
                log("Psiphon: ${rankedPairs.size} verified (IP, SNI) pairs feed the preresolved map for this dial")
            }
            val firstRegion = dialCandidates.firstOrNull()
                ?.let { PsiphonConfigPure.decodeServerEntry(it) }
                ?.let { PsiphonConfigPure.regionOfEntryJson(it) } ?: "?"
            val lastEntry = try { readLastEntry(ctx) } catch (_: Exception) { null }
            val isLastVerified = lastEntry != null && dialCandidates.firstOrNull() == lastEntry.trim()
            log("Psiphon: cdn direct dial — ${dialCandidates.size} ordered candidates" +
                (if (dialCandidates.isNotEmpty()) " (first: $firstRegion" +
                    (if (isLastVerified) ", the last verified entry" else "") + ")" else "") +
                " — handed to the library in ONE startTunneling (parallel establishment, peak ${PsiphonConfigPure.CONNECTION_WORKER_POOL_SIZE})")
        }

        val configJson = PsiphonConfig.buildConfigJson(
            ctx, upstreamProxyUrl, runMethod,
            // v1.45 (Fix 1): the direct dial DOES pass a
            // TargetServerEntry — the winner's entry hex. The
            // v1.23 deletion above was about the SEQUENTIAL
            // single-entry loop (peak 1, stale redelivery); the
            // direct dial keeps the parallel shape (one
            // startTunneling) with exactly ONE candidate in the
            // list AND in the config, so the library can race
            // nothing else (clear-data log: candidateNumber 10
            // cost 12.8 s vs 7.1 s for candidateNumber 2). A
            // normal dial still passes "".
            targetServerEntry = directDial?.entryHex ?: "",
            // v1.45 (Fix 2B): the MahsaNG-mode dial suppresses
            // every SNI pin (noSniPin) — the stock-library shape.
            noSniPin = mahsaMode,
            verifiedPairs = rankedPairs,
            dialEntries = dialCandidates,
            providerOverride = provider,
            // v1.28 (item 14): the dial's exit (after the no-server
            // fallback), never the stored pref.
            egressOverride = exitForDial,
        )
        // v1.17 items 6(b)+8(a): log the pool size + tactics at
        // connect — the proof that optimized mode actually changes
        // the config, and that the dial method's tactics lever is
        // what the record says it is.
        try {
            val poolSize = if (PsiphonOptions.optimizedMode(ctx)) PsiphonConfigPure.OPTIMIZED_WORKER_POOL_SIZE else PsiphonConfigPure.CONNECTION_WORKER_POOL_SIZE
            val tactics = PsiphonConfigPure.tacticsForMethod(runMethod)
            log("Psiphon config: ConnectionWorkerPoolSize=$poolSize" +
                (if (PsiphonOptions.optimizedMode(ctx)) " (optimized)" else " (default)") +
                ", DisableTactics=${tactics.disableTactics}" +
                (if (tactics.initialLimitProtocols.isNotEmpty()) ", initial limit ${tactics.initialLimitProtocols.joinToString("/")} x${tactics.initialLimitCandidateCount}" else ""))
        } catch (_: Exception) {}
        // v1.40 (#2b): log the SNI pin for this dial — the proof
        // that the user's SNI reached the library's config (the
        // same pure gate the builder used, recomputed on the
        // same dial entries). The library's own ConnectingServer
        // / ConnectedServer lines then show
        // meekSNIServerName=<sni> with meekTransformedHostName
        // =true; with no pin this line is silent (the library
        // generates a random fronting name as before).
        if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            try {
                // v1.42: the Akamai plan (same pure call + inputs as
                // the builder) — its pin wins over the user-SNI pin.
                val akPlan = AkamaiSniPure.plan(provider, PsiphonOptions.akamaiSni(ctx), rankedPairs, dialCandidates)
                if (PsiphonMethodsPure.sanitizeCdnProvider(provider) == PsiphonMethodsPure.CDN_AKAMAI) {
                    log(AkamaiSniPure.pinLogLine(akPlan, rankedPairs.map { it.sni }.distinct()))
                }
                val pin = akPlan.pin ?: SniTransformPure.pinForDial(
                    PsiphonOptions.userSniForProvider(ctx, provider), provider, dialCandidates)
                if (pin != null) log(SniTransformPure.sniPinLogLine(PsiphonMethodsPure.providerDisplayName(provider), pin))
                if (CdnPinProtocolsPure.appliesTo(provider)) {
                    val lim = CdnPinProtocolsPure.forDial(provider, PsiphonConfigPure.cdnLimitProtocols(runMethod, PsiphonOptions.cdnProtocols(ctx)), PsiphonConfig.cdnWonProtocols(ctx))
                    if (lim != null) log(CdnPinProtocolsPure.logLine(provider, lim))
                }
            } catch (_: Exception) {}
        }
        setStatus(ctx, "connecting|starting-service")
        // v1.23 — the run descriptor FIRST (the service
        // ignores any start that does not match it — Q7Hf's
        // stale redelivery ran the old Fastly run under the
        // edge tap), then the start itself. The invocation id
        // is generated here so the descriptor and the intent
        // carry the same one.
        val invocationId = nextInvocationId()
        // v1.24 (Bug 1, NQ67) — the datastore is prepared
        // HERE, in the main process, right before the
        // descriptor + startService: a specific-provider CDN
        // dial gets a FRESH isolated datastore (only that
        // provider's entries can ever enter the library's
        // iterator), so a Fastly/Bunny pick can never again
        // connect Akamai from the datastore's replay pool.
        // The service NEVER wipes (its rebuild runs after
        // start — wiping then would destroy the live
        // datastore); it derives the same dir read-only.
        try {
            val datastoreNote = PsiphonConfig.prepareIsolatedDataRoot(ctx, runMethod, provider)
            log("Psiphon datastore: $datastoreNote")
        } catch (_: Exception) {}
        val dialEntriesForDescriptor =
            if (runMethod == PsiphonMethodsPure.METHOD_CDN) dialCandidates else entries
        try {
            writeCurrentRun(ctx, PsiphonRunGuardPure.RunDescriptor(
                gen = SimpleConnect.connectGen,
                invocationId = invocationId,
                method = runMethod,
                provider = provider,
                entryCount = dialEntriesForDescriptor.size,
                firstEntryPrefix = dialEntriesForDescriptor.firstOrNull()?.take(16) ?: "",
                startedAtMs = startedAt,
            ))
        } catch (_: Exception) {}
        lastAttemptReachedDial = true
        // v1.33 (log m6rC L97–L208): the previous attempt's service-log
        // lines are cleared BEFORE this start — the drain below starts at
        // 0 and used to re-read the old run's whole file (same teardown
        // marker 1796639202111 logged twice, with new timestamps).
        try {
            // Lines the service wrote AFTER the last drain (its teardown,
            // a notification action) are imported once, then the file goes.
            val old = serviceLogFile(ctx).let { if (it.exists()) it.readLines().filter { l -> l.isNotBlank() } else emptyList() }
            for (line in ServiceLogDrainPure.undrainedTail(old, serviceLogDrainedUpTo)) log(line)
        } catch (_: Exception) {}
        val svcLogCleared = try {
            val f = serviceLogFile(ctx); !f.exists() || f.delete()
        } catch (_: Exception) { false }
        serviceLogDrainedUpTo = 0
        val svcLinesBefore = if (svcLogCleared) 0 else try {
            serviceLogFile(ctx).readLines().count { it.isNotBlank() }
        } catch (_: Exception) { 0 }
        val ok = startService(ctx, configJson, exitForDial, log, runMethod, provider, invocationId, ladder,
            legSocks = if (chained) activeLegSocks else "")
        if (!ok) {
            log("Psiphon: could not start the :psiphon service")
            lastStepOutcome = "service did not start"
            try { clearConnectingStatus(ctx) } catch (_: Exception) {}
            return false
        }
        // v1.43 (§5.1): the step-1 WARP leg goes only once this (later)
        // step's controller start has been requested.
        if (ladder?.stopLegAfterStart == true && !chained) {
            try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
            log("Psiphon: step-1 WARP leg stopped (step ${ladder.step.n} has started)")
        }

        // Wait for the service's verdict. Every poll drains the
        // service's own log file into this log (the service runs
        // in :psiphon, so its lines only reach the pasted log
        // through this drain) and reads the status FILE fresh.
        // A service that never reports start gets ONE warning at
        // 5 s — then the wait continues, and the timeout line
        // below names the last known state instead of a bare
        // timeout.
        var drained = ServiceLogDrainPure.startOffset(svcLinesBefore, svcLogCleared)
        var warnedNoHeartbeat = false
        // v1.37 (item C): a last-resort dial waits at most the 10 s
        // bound (UNVERIFIED_TIER_BUDGET_MS) — poisoned DNS can burn
        // at most ~10 s, never the 260 s connect budget. Any other
        // dial keeps its budget.
        // v1.43: a ladder step dials its own step budget (the ladder
        // already chose the short 12/10 s budget for a 0-pair / single-
        // IP step); step 1 gets what is left of its 34 s after the leg.
        val dialBudgetMs = if (ladder != null) {
            if (chained) AutoLadderPure.chainDialBudgetMs(ladder.stepBudgetMs, System.currentTimeMillis() - startedAt)
            else budgetMs
        } else LastResortDialPure.dialBudgetMs(budgetMs, lastResortDial)
        // v1.40 (#1b): the deadline is EXTENDABLE, once, by the
        // judge grace — a live tunnel (the service's judging
        // signal or live-bytes signal, matched on THIS
        // invocation) stops the tier timer. KyTx: the Akamai
        // tunnel was live and carrying traffic, but the 12 s
        // tier budget — measured from connect start — fired
        // while the judge was still running (dial ~4 s + judge
        // up to 10.5 s > 12 s). The extension is once per tier
        // and bounded (the judge's verdict still ends the tier);
        // a tunnel that never connects keeps its original
        // budget.
        var deadline = System.currentTimeMillis() + dialBudgetMs
        var deadlineExtended = false
        while (System.currentTimeMillis() < deadline) {
            // v1.40 (#1b): poll the judge signals for THIS run
            // (gen + invocation must match — a stale file from
            // a previous run can never extend this tier).
            if (!deadlineExtended) {
                val nowMs = System.currentTimeMillis()
                val judging = try { judgingSignal(ctx) } catch (_: Exception) { null }
                val liveBytes = try { liveBytesSignal(ctx) } catch (_: Exception) { null }
                val judgingMine = JudgeSignalPure.isForRun(judging, SimpleConnect.connectGen, invocationId)
                val liveMine = liveBytes != null && JudgeSignalPure.isForRun(liveBytes.first, SimpleConnect.connectGen, invocationId)
                if (TierLivePure.shouldExtendDeadline(judgingMine, liveMine, deadlineExtended)) {
                    deadline = TierLivePure.extendedDeadlineMs(nowMs)
                    deadlineExtended = true
                    try {
                        log(TierLivePure.extendedLogLine(
                            if (liveMine) "live bytes (received ${liveBytes?.second ?: 0})" else "judge running",
                            TierLivePure.JUDGE_GRACE_MS / 1000))
                    } catch (_: Exception) {}
                }
            }
            val (lines, next) = drainServiceLog(ctx, drained)
            drained = next
            serviceLogDrainedUpTo = next
            for (line in lines) log(line)
            // v1.45 (Fix 1): capture the meekHostHeader of the
            // ConnectedServer line — it identifies the dialled
            // entry (saved next to the winner in the connected
            // branch). Only lines drained in THIS dial's wait
            // loop count; the last header wins (it is the tunnel
            // that carried).
            for (line in lines) {
                WinnerDirectDialPure.parseMeekHostHeader(line)?.let { lastConnectedHostHeader = it }
            }
            // v1.43 (S6): the Bunny step ends at its first meek 404 /
            // single-server verdict (its one entry is server-side dead).
            if (ladder != null && lines.any { AutoLadderPure.bunnyFailFast(ladder.step.kind, it) }) {
                lastStepOutcome = "meek-404 (server-side, Bunny fail-fast)"
                if (LadderHoldPure.stopOnGiveUp(ladder.hold)) { try { stopAndWait(ctx) } catch (_: Exception) {} }
                else lastStepHeld = true
                return false
            }
            val s = status(ctx)
            // v1.43 (B11/S5): a held step failure — the service keeps its
            // TUN + notification for the next step (no failed| flicker).
            val heldReason = LadderHoldPure.stepFailedReason(s, invocationId)
            if (heldReason != null) {
                lastStepOutcome = heldReason.ifBlank { "no tunnel" }
                lastStepHeld = true
                log("Psiphon: step failed — the service holds the TUN for the next step ($lastStepOutcome)")
                return false
            }
            if (s.startsWith("connected|")) {
                val parts = s.split("|")
                val country = parts.getOrNull(1) ?: ""
                val code = parts.getOrNull(2) ?: ""
                // v1.16 (item 6c): the extended status parts —
                // the winning dial's CDN path ("" when direct).
                val cdnPart = parts.getOrNull(3) ?: ""
                val cdnIp = parts.getOrNull(4) ?: ""
                val cdnSni = parts.getOrNull(5) ?: ""
                val protocol = parts.getOrNull(6) ?: ""
                // v1.27 (item 4): cache the winning (IP, SNI) pair —
                // the next dial ranks it first (last-good).
                val cdnPreIp = parts.getOrNull(7) ?: ""
                activeRunMethod = runMethod
                persistLiveRunMethod(ctx, runMethod)
                if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
                    activeCdnProvider = provider
                    // v1.44 (Feature 4, winner lock): the winner
                    // SNI is the DIAL host (parts[4], the
                    // meekDialAddress — the SNI the pair was
                    // verified and filed with), NOT the wire SNI
                    // (parts[5], meekSNIServerName — the library
                    // may have transformed it into a random
                    // hostname, e.g. www.penmassagesave.net in
                    // Gpr8, that matches no verified pair and no
                    // entry's dial, so rankPairs never found it
                    // and the "winner" never led the next dial).
                    // And the winner is saved ONLY from an
                    // AUTOMATIC dial — never when user-entered
                    // values governed it (maySaveWinner); the
                    // save writes only the last-good keys, never
                    // the user's edge-IP/SNI prefs.
                    val winnerSni = WinnerLockPure.dialSniForWinner(cdnIp, cdnSni)
                    if (WinnerLockPure.maySaveWinner(lastAttemptUsedUserValues) &&
                        CdnFastPathPure.isRecordableWinner(cdnPreIp, winnerSni)) {
                        try {
                            val providerId = PsiphonConfigPure.frontingProviderIdFor(provider) ?: cdnPart
                            PsiphonOptions.setLastGoodPair(ctx, CdnFastPathPure.encodeLastGood(
                                CdnFastPathPure.LastGood(cdnPreIp.replace("\\", "").trim(), winnerSni,
                                    providerId, System.currentTimeMillis())), provider)
                            log("Psiphon winner lock: winner saved — ${cdnPreIp.trim()} ($winnerSni, ${cdnPart.ifBlank { provider }}) leads the next dial on this network")
                        } catch (_: Exception) {}
                        // v1.45 (Fix 1): save the dialled ENTRY next
                        // to the winner — the meekHostHeader from
                        // this dial's ConnectedServer line
                        // identifies it (every header in both v1.44
                        // logs maps to exactly one bundled entry).
                        // No header / no match = no entry saved;
                        // the next tap falls back to the v1.44 lead
                        // path. Saved for EVERY connected dial, not
                        // only direct dials — the next tap's direct
                        // dial needs it.
                        try {
                            val entryHex = WinnerDirectDialPure.entryForHostHeader(dialCandidates, lastConnectedHostHeader)
                            if (entryHex != null) PsiphonOptions.setWinnerEntry(ctx, entryHex, provider)
                        } catch (_: Exception) {}
                    }
                    // v1.45 (Fix 1): the winner tap's tap-start ->
                    // ConnectedServer time (honest floor ~6 s —
                    // the fastest library establish observed is
                    // ~5.8 s; never sub-3 s).
                    if (lastAttemptDirectDial) {
                        log(WinnerDirectDialPure.directDialConnectedLogLine(cdnPreIp.trim(), winnerSni,
                            PsiphonRunGuardPure.elapsedSeconds(startedAt, System.currentTimeMillis())))
                    }
                } else {
                    activeCdnProvider = null
                }
                PsiphonOptions.setLastExitRegion(ctx, code)
                // v1.16 (item 1): stamp the exit ON the Psiphon
                // path. The 22:41 session had no stamp because
                // nothing ever opened a session row for Psiphon
                // (stampExitFromTunnel never ran here) and the
                // label fell back to the pick. begin() is a
                // no-op when the same session is already open;
                // setExit fills what is there; the tunnel probe
                // is the backstop for the IP.
                try {
                    val sess = SessionHistory.open(ctx)
                    if (sess == null || sess.section != "psiphon") {
                        SessionHistory.begin(ctx, "psiphon",
                            PsiphonRunMethodPure.summaryLabel(runMethod),
                            "psiphon", if (chained) WARP_LEG_SOCKS else "")
                    }
                    val startMs = SessionHistory.open(ctx)?.startMs ?: 0L
                    SessionHistory.setExit(ctx, "", code, country, "", startMs)
                } catch (_: Exception) {}
                try { QuickConnect.stampExitFromTunnel(ctx) } catch (_: Exception) {}
                log(ConnectTracePure.psiphonConnectedLine(chain, country, code))
                log(ConnectTracePure.exitVerificationLine(exit, code, country))
                log(ConnectTracePure.phaseLine("Psiphon connected",
                    System.currentTimeMillis() - startedAt,
                    ConnectTracePure.chainDescription(chain)))
                // v1.16 (item 6c): the one-line summary with
                // live speeds, measured on a daemon thread —
                // never delays the connect result. A speed
                // never measured is printed as "not measured",
                // never invented. The thread runs even if the
                // user disconnects mid-probe (the port is dead
                // by then and the probes fail fast).
                val methodLabel = PsiphonRunMethodPure.summaryLabel(runMethod)
                val port = PsiphonOptions.localPort(ctx)
                val sessionStartMs = SessionHistory.open(ctx)?.startMs ?: 0L
                Thread({
                    val ping = try {
                        SimpleConnect.measurePingThroughSocks(port)
                    } catch (_: Exception) { -1L }
                    val down = try {
                        SimpleConnect.measureSpeedThroughSocks(
                            port, SimpleConnect.RACE_SPEED_PROBE_BYTES, 15_000L)
                    } catch (_: Exception) { -1.0 }
                    val up = try {
                        SimpleConnect.measureUploadThroughSocks(
                            port, SimpleConnect.RACE_SPEED_PROBE_BYTES, 15_000L)
                    } catch (_: Exception) { -1.0 }
                    // v1.19 (user item 7): the summary's ping is
                    // ALSO stored — the info box reads
                    // recordProven, and no Psiphon path ever
                    // called it, so the box showed «—» (or a
                    // stale WARP ping). NEVER with -1 (that
                    // REMOVES the stored ping).
                    if (ping >= 0) {
                        try {
                            QuickConnect.recordProven(ctx, QuickConnect.M_PSIPHON, methodLabel, ping)
                        } catch (_: Exception) {}
                    }
                    log(ConnectTracePure.psiphonConnectSummaryLine(
                        methodLabel, country, code, cdnPart, cdnIp,
                        cdnSni, protocol, down, up, ping, chained))
                }, "psiphon-summary").apply { isDaemon = true; start() }
                // v1.19 (user item 7): the Psiphon stats prover —
                // the summary above is single-shot (one slow first
                // probe leaves «—» for the whole session), so a
                // daemon thread measures the ping through the
                // Psiphon SOCKS on a retry cadence (first try at
                // once, then 3 s apart x3, then every 15 s while
                // the session lives) and records the first success
                // via recordProven(M_PSIPHON). Gen/startMs-guarded
                // like VpnClientService's prover: a late ping from
                // a dead session (or the old exit after a live
                // switch) can never overwrite the live value.
                // NEVER records -1.
                Thread({
                    startPsiphonStatsProver(ctx, port, methodLabel, sessionStartMs)
                }, "psiphon-stats-prover").apply { isDaemon = true; start() }
                return true
            }
            if (s.startsWith("failed|")) {
                // v1.39 (F/B3): a dead tunnel is NOT a tap failure —
                // the service's judge demoted the dead edge and the
                // status carries failed|dead-tunnel-next|<ip>. The
                // attempt returns false so the in-tap retry (pinned:
                // same provider, next candidate) or the next ladder
                // tier takes over — with the dead edge excluded by
                // the demotion store the next dial re-reads
                // (filterDemotedPairs + the G-filter on the
                // candidate list). Bounded by the tap's own retry /
                // tier budget (FreeportJudgePure.MAX_ROTATIONS).
                if (s.startsWith("failed|dead-tunnel-next|")) {
                    val deadIp = s.removePrefix("failed|dead-tunnel-next|").split("|").firstOrNull()?.trim() ?: ""
                    lastDeadTunnelNextIp = deadIp
                    log("Psiphon: dead tunnel — connected but carried no traffic; " +
                        "the server/edge ${deadIp.ifBlank { "?" }} was demoted and the next candidate is tried (in-tap retry / next ladder tier)")
                }
                log("Psiphon: failed — ${s.removePrefix("failed|")}")
                lastStepOutcome = if (s.startsWith("failed|dead-tunnel-next|")) "dead-tunnel" else s.removePrefix("failed|").take(80)
                // v1.25 (item 2d) — FAILURE (i): the dial failed
                // with the cached set. Invalidate the stamp (the
                // next tap re-verifies) and refresh in the
                // background — verify first, full re-scan only if
                // the re-verify still covers nothing. Never on a
                // cancel: a cancelled dial proves nothing about
                // the cached set.
                if (runMethod == PsiphonMethodsPure.METHOD_CDN && usedCachedPairs && !SimpleConnect.cancelled && !tierMode) {
                    try { PsiphonAutoScanner.refreshPairsInBackground(ctx, cdnCandidates, log, verifyFirst = true) } catch (_: Exception) {}
                }
                // The service already stopped itself; a chained
                // WARP leg did not stop with it — kill the orphan
                // leg, but keep the failed| verdict (it is cleared
                // only by the next connect or disconnect). A
                // direct dial has no leg to kill.
                if (chained) {
                    try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
                }
                // v1.44 (Feature 4): a winner-led dial that failed
                // clears the winner for this network — the retry
                // re-scans instead of re-dialling it.
                clearWinnerIfLed(ctx, log, provider)
                return false
            }
            if (SimpleConnect.cancelled) {
                // Drain once more: the service may have logged
                // its method verdict in the same moment.
                val (tail, _) = drainServiceLog(ctx, drained)
                for (line in tail) log(line)
                log("Psiphon: cancelled")
                // v1.11 (3bFt): a give-up MUST stop the service —
                // the 14:31:02 timeout returned without stopping
                // it, run 1's ladder stayed alive, and it killed
                // run 2's tunnel two minutes later. stop() also
                // clears the stale "connecting|…" status and the
                // chained WARP leg.
                stop(ctx)
                return false
            }
            if (!warnedNoHeartbeat &&
                System.currentTimeMillis() - startedAt > SERVICE_START_WARN_MS &&
                lastProgress(ctx).isBlank()
            ) {
                warnedNoHeartbeat = true
                log("Psiphon: :psiphon service has not reported start after 5s — " +
                    "it may have died at launch (check logcat for a :psiphon crash, " +
                    "or the manifest BIND_VPN_SERVICE declaration); still waiting for its verdict")
            }
            try { Thread.sleep(POLL_MS) } catch (_: InterruptedException) { stop(ctx); return false }
        }
        // Final drain + the timeout line with the last known
        // state (v1.9-fix (e)): never a bare "timed out".
        val (tail, _) = drainServiceLog(ctx, drained)
        for (line in tail) log(line)
        log(PsiphonMethodsPure.timeoutLine(dialBudgetMs / 1000, lastProgress(ctx)))
        lastStepOutcome = "budget ${dialBudgetMs / 1000}s${if (deadlineExtended) " + ${TierLivePure.JUDGE_GRACE_MS / 1000}s progress extension" else ""} spent, no verified tunnel"
        // v1.43 (B11/S5): a ladder step that holds does NOT stop the
        // service — the next step's start redials it in place (the
        // controller is replaced, the TUN + notification stay).
        if (ladder != null && !LadderHoldPure.stopOnGiveUp(ladder.hold)) {
            log("Psiphon: ladder step give-up — service kept (TUN + notification) for the next step's in-place redial")
            if (chained) pendingLegStop = true
            lastStepHeld = true
            // v1.44 (Feature 4): the step's dial was winner-led
            // and gave up — the winner is cleared for this
            // network (the next tap re-scans); the next tier
            // is a different provider, so it never led there.
            clearWinnerIfLed(ctx, log, provider)
            return false
        }
        // v1.11 (3bFt L855): the 60 s timeout returned WITHOUT
        // stopping the service — run 1's ladder survived the
        // give-up and killed run 2's tunnel. The service (and a
        // chained WARP leg) is stopped here, on every give-up.
        // v1.19 (the wedge): the timeout stops the service FOR
        // REAL — stopAndWait with the full disconnect proof, so
        // the next tap works at once instead of being refused
        // for another 60 s by a run that never died.
        val provenStop = try { stopAndWait(ctx) } catch (_: Exception) { false }
        if (!provenStop) {
            log("Psiphon: the timed-out run did not die cleanly — the next connect may be refused until it does (see the disconnect proof above)")
        }
        // v1.25 (item 2d) — FAILURE (i), timeout form: the dial
        // ran out its budget with the cached set and no win.
        // Same refresh as the failed| branch (never on cancel).
        if (runMethod == PsiphonMethodsPure.METHOD_CDN && usedCachedPairs && !SimpleConnect.cancelled && !tierMode) {
            try { PsiphonAutoScanner.refreshPairsInBackground(ctx, cdnCandidates, log, verifyFirst = true) } catch (_: Exception) {}
        }
        // v1.44 (Feature 4): a winner-led dial that timed out
        // clears the winner for this network — the retry
        // re-scans instead of re-dialling it.
        clearWinnerIfLed(ctx, log, provider)
        return false
    }

    /** The Psiphon stats prover (user item 7) — see the call
     *  site in the connected| branch. Measures the ping through
     *  the Psiphon SOCKS and records the first success via
     *  recordProven(M_PSIPHON, ping). Stops when the session
     *  row closes (startMs changed) or the status leaves
     *  connected| — a prover from a dead session never writes. */
    private fun startPsiphonStatsProver(
        ctx: Context,
        port: Int,
        methodLabel: String,
        sessionStartMs: Long,
    ) {
        var recorded = false
        var tries = 0
        while (true) {
            if (SimpleConnect.cancelled) return
            val sess = try { SessionHistory.open(ctx) } catch (_: Exception) { null }
            if (sess == null || sess.startMs != sessionStartMs) return
            val s = try { status(ctx) } catch (_: Exception) { "" }
            if (!s.startsWith("connected|")) return
            val ping = try {
                SimpleConnect.measurePingThroughSocks(port)
            } catch (_: Exception) { -1L }
            if (ping >= 0) {
                try {
                    QuickConnect.recordProven(ctx, QuickConnect.M_PSIPHON, methodLabel, ping)
                } catch (_: Exception) {}
                recorded = true
            }
            tries++
            if (recorded) {
                // Re-record every 15 s while the session lives
                // (the box's ping stays fresh), still guarded.
                try { Thread.sleep(15_000) } catch (_: InterruptedException) { return }
                recorded = false
            } else if (tries < 4) {
                try { Thread.sleep(3_000) } catch (_: InterruptedException) { return }
            } else {
                try { Thread.sleep(15_000) } catch (_: InterruptedException) { return }
            }
        }
    }

    /**
     * Raise the WARP leg SOCKS-only (no Xray TUN — see the header),
     * WITH gateway rotation (v1.14, the PfbW lesson): a gateway
     * whose session fails is marked bad for this run and the leg
     * moves to the NEXT ranked gateway — never the same gateway
     * twice. The first gateway is the record's (the fetch winner);
     * replacements come from WarpFree.nextRankedGateway (previously
     * fast first, then a fresh quick scan, refusals excluded).
     * The leg's time cap is half the connect budget (25–60 s).
     * Refusal (another session start in flight — the single-flight
     * claim) is NOT a gateway failure: the same gateway is retried
     * once after 2 s. An identity error breaks immediately (a new
     * gateway cannot fix a broken identity). On success the record
     * is updated when the final gateway differs from the record's
     * (the next run starts from the gateway that actually worked).
     * v1.17 item 6(a): the FIRST gateway is the speed scan's
     * winner (recorded speed + fresh latency), not the record's
     * gateway — the record gateway stays the fallback.
     */
    private fun raiseWarpLeg(ctx: Context, log: (String) -> Unit, startedAt: Long, budgetMs: Long,
                             methodOverride: String? = null, legCapOverrideMs: Long? = null): Boolean {
        activeLegSocks = WARP_LEG_SOCKS
        // The leg needs a WARP record. v1.30: it BUILDS one only for
        // a WARP-based pick (وارپ + exit) or the explicit Psiphon
        // "direct" method (the chain itself) — never for the direct
        // attempt inside Psiphon «اتصال خودکار», and never a second
        // time in a tap whose WARP build already failed (xbWd: every
        // retry re-ran the ~5 min fetch). The build itself is bounded
        // by WarpBuildBudgetPure inside ensureWarpExists.
        val hasRecord = try { WarpFree.loadAll(ctx).isNotEmpty() } catch (_: Exception) { false }
        val hasWarp = hasRecord || run {
            val mayBuild = try {
                PsiphonWarpGatePure.legMayBuildWarp(
                    SimpleConnect.homeMethod(ctx), PsiphonOptions.psiphonMethod(ctx),
                    methodOverride, SimpleConnect.warpBuildFailedThisTap)
            } catch (_: Exception) { false }
            if (!mayBuild) {
                log("Chain: no WARP record and this pick does not build WARP — leg skipped (v1.30)")
                false
            } else try {
                SimpleConnect.ensureWarpExists(ctx) { line -> log(line) }
            } catch (_: Exception) { false }
        }
        if (!hasWarp) {
            log("Chain: no WARP gateway available (fetch failed)")
            return false
        }
        val rec = try { WarpFree.loadAll(ctx).firstOrNull() } catch (_: Exception) { null }
        val recordGw = rec?.gatewayIp ?: ""
        if (recordGw.isBlank()) {
            log("Chain: no WARP gateway available (empty record)")
            return false
        }
        // v1.17 item 6(a) — the first gateway is the speed scan's
        // winner; a scan failure falls back to the record gateway
        // (never fail the leg for lack of a scan).
        // v1.32: the per-network dial (gateway + SNI) first — the
        // network's remembered pair, or an SNI scan when it has none.
        // v1.43: in the auto ladder (legCapOverrideMs set) the WARP part
        // of step 1 — a network-pair SNI scan when this network has no
        // remembered pair, then the leg — is bounded by the leg cap from
        // the step start, so Psiphon over the leg keeps its share of the
        // 34 s step.
        val ladderWarpDeadline = if (legCapOverrideMs != null) startedAt + legCapOverrideMs else Long.MAX_VALUE
        val legDial = try {
            if (rec != null) WarpDial.prepareForConnect(ctx, rec) {
                SimpleConnect.cancelled || System.currentTimeMillis() > ladderWarpDeadline
            } else null
        } catch (_: Throwable) { null }
        var gw = legDial?.gw ?: try { SimpleConnect.pickFastestGateway(ctx, recordGw, log) } catch (_: Exception) { recordGw }
        // v1.43 (S9): a warm WARP session (held by the SNI scan's real-
        // traffic test, or a just-verified WARP) is handed over as the
        // leg — ONLY after it passes a live generate_204 right now. Any
        // failure stops it and raises a fresh leg exactly as before.
        try {
            val warmCarrier = legDial?.carrier ?: rec?.alpn ?: "h2"
            val warm = AetherBridge.takeWarmSession(gw, warmCarrier, rec?.rung ?: WarpFree.RUNG_AETHER)
            if (warm != null) {
                val code = try { WarpIdentity.generate204ThroughSocks(warm.port, 5_000) } catch (_: Exception) { -1 }
                if (WarmLegPure.useWarm(true, code)) {
                    activeLegSocks = WarmLegPure.socksUrl(warm.port)
                    log("Chain: WARP leg = the warm session on ${warm.gatewayIp} (SOCKS $activeLegSocks, live check HTTP $code) — handed over, no re-raise (S9)")
                    try {
                        WarpDial.remember(ctx, legDial?.key ?: NetworkProfile.currentKey(ctx), warm.gatewayIp,
                            AetherCli.dialSni, warm.carrier, "chain leg (warm session) verified")
                    } catch (_: Exception) {}
                    return true
                }
                log("Chain: the warm WARP session failed its live check (HTTP $code) — stopped; raising a fresh leg (S9 fallback)")
                try { AetherBridge.stopWarmSession() } catch (_: Exception) {}
                activeLegSocks = WARP_LEG_SOCKS
            }
        } catch (_: Throwable) { activeLegSocks = WARP_LEG_SOCKS }
        val rotation = PsiphonMethodsPure.ChainLegRotation()
        // The leg's time cap is half the connect budget (25–60 s)
        // — the Psiphon dial still needs the other half.
        // v1.19 (audit BUG-01/S-01): the deadline is anchored at
        // the LEG's start, not the connect's start — the pre-resolve
        // (up to 15 s) + the speed scan ate the budget before the
        // leg ever started, so a leg could time out having tried
        // zero gateways (deterministic on the auto path). The leg
        // still never runs past the connect's remaining budget.
        // v1.43: the ladder's step 1 caps the leg at 12 s
        // (AutoLadderPure.WARP_LEG_MS); other callers keep the v1.19 cap.
        val legCapMs = legCapOverrideMs ?: (budgetMs / 2).coerceIn(25_000, 60_000)
        val legStartMs = System.currentTimeMillis()
        // v1.43: the ladder keeps >= LADDER_MIN_CHAIN_DIAL_MS of the step
        // for the Psiphon dial over the leg.
        val legDeadline = if (legCapOverrideMs != null)
            minOf(legStartMs + legCapMs, startedAt + budgetMs - LADDER_MIN_CHAIN_DIAL_MS)
        else minOf(legStartMs + legCapMs, startedAt + budgetMs)
        var refusedRetries = 0
        while (true) {
            // v1.16 (item 2): a cancel tap MUST stop the
            // rotation — the BCCR log's cancel (22:55:45.44)
            // was ignored and two more rotations started
            // after it (22:55:47, 22:55:55) because this loop
            // never read the cancel flag.
            if (SimpleConnect.cancelled) {
                log("Chain: WARP leg cancelled — stopping rotation (no more gateways tried)")
                return false
            }
            if (System.currentTimeMillis() >= legDeadline) {
                log("Chain: WARP leg gave up — leg time cap reached (${rotation.rotationsUsed()} gateway rotation(s))")
                return false
            }
            log(ConnectTracePure.phaseLine("Chain leg 1/2: WARP via $gw",
                System.currentTimeMillis() - startedAt, "SOCKS $WARP_LEG_SOCKS"))
            val up = try {
                AetherBridge.startSessionTunnel(
                    ctx, gw, { line -> log(line) },
                    // v1.19 (audit BUG-17): pass the record's
                    // carrier — the leg used to ignore it (up to
                    // 20/45 s slower on the first attempt).
                    preferCarrier = rec?.alpn,
                    rung = rec?.rung ?: WarpFree.RUNG_AETHER,
                    goolPeer = WarpFree.goolInnerPeerForGateway(WarpFree.goolIdentity, gw),
                    maxAttempts = 2,
                )
            } catch (t: Throwable) {
                log("Chain: WARP leg threw: ${t.message}")
                false
            }
            if (up) {
                log("Chain: WARP leg is carrying the outer leg (exit is the WARP exit, not the app's exit)")
                // The working gateway becomes the record's, so the
                // next run starts from a gateway that actually worked.
                val finalGw = try { AetherBridge.lastSessionGateway } catch (_: Exception) { null } ?: gw
                try {
                    WarpDial.remember(ctx, legDial?.key ?: NetworkProfile.currentKey(ctx), finalGw,
                        AetherCli.dialSni, legDial?.carrier ?: rec?.alpn ?: "h2", "chain leg connected")
                } catch (_: Exception) {}
                if (rec != null && finalGw != rec.gatewayIp) {
                    try { WarpFree.updateRecord(ctx, rec.copy(gatewayIp = finalGw)) } catch (_: Exception) {}
                    log("Chain: WARP record updated to the working gateway $finalGw")
                }
                return true
            }
            // Refusal is a session-start collision, not a gateway
            // failure — retry the SAME gateway once after 2 s
            // (2.25/2.26: the in-flight call owns the tunnel).
            if (AetherBridge.lastSessionStartRefused && AetherBridge.lastSessionStartRefusedIp == gw) {
                if (refusedRetries < 1) {
                    refusedRetries++
                    log("Chain: WARP leg start refused (another session start in flight) — retrying $gw after 2s")
                    // v1.16 (item 2): the 2 s wait is
                    // cancellable — a cancel tap during it
                    // stops the leg instead of retrying.
                    if (!sleepCancellable(2_000)) {
                        log("Chain: WARP leg cancelled during the retry wait")
                        return false
                    }
                    continue
                }
                // v1.19 (audit BUG-36): a second refusal means
                // the gateway was NEVER tried — do NOT mark it
                // bad (the old code marked a never-dialled
                // gateway bad). The leg fails honestly; the
                // in-flight session owns the tunnel.
                log("Chain: WARP leg start refused twice for $gw — the gateway was never dialled, NOT marked bad")
                return false
            }
            // An identity error cannot be fixed by a new gateway.
            if (AetherBridge.lastIdentityError != null) {
                log("Chain: WARP leg identity error (${AetherBridge.lastIdentityError}) — rotation cannot help, leg aborted")
                return false
            }
            // Mark the gateway bad and move to the next ranked one.
            // (Only real dial failures reach here — refusals
            // return above without marking, audit BUG-36.)
            rotation.markFailed(gw)
            log("Chain: WARP leg failed on $gw — marking it bad for this run (${rotation.rotationsUsed()}/${PsiphonMethodsPure.ChainLegRotation.DEFAULT_MAX_EXTRA_GATEWAYS} rotations used)")
            val next = try {
                rotation.nextFromRanked(listOfNotNull(WarpFree.nextRankedGateway(ctx, rotation.triedGateways)))
            } catch (_: Exception) { null }
            if (next == null) {
                // v1.16 (item 2): the ranked pool is exhausted
                // — try untried gateways from the stored
                // records before giving up. The BCCR log's
                // winner (162.159.198.2) was in the record
                // list, which the rotation never consulted
                // (the first gateway comes from the record;
                // replacements came only from the ranked pool
                // + a fresh quick scan). The pool was
                // exhausted, not the records.
                // v1.19 (audit BUG-35): the record-gateway
                // fallback respects the rotation budget — the old
                // code bypassed mayRotate() here and could rotate
                // past the budget.
                val recordGw = if (!rotation.mayRotate()) null else try {
                    WarpFree.loadAll(ctx).map { it.gatewayIp }
                        .filter { it.isNotBlank() && it !in rotation.triedGateways }
                        .firstOrNull()
                } catch (_: Exception) { null }
                if (recordGw != null) {
                    log("Chain: ranked pool exhausted — trying untried record gateway $recordGw")
                    gw = recordGw
                    continue
                }
                log("Chain: WARP leg failed — no more gateways to try (${rotation.triedGateways.size} tried; " +
                    "all gateways refused MASQUE at this moment — transient, retry later)")
                return false
            }
            log("Chain: rotating WARP leg to next gateway $next")
            gw = next
        }
    }

    /**
     * v1.16 (item 2): a sleep that a cancel tap interrupts —
     * sleeps in 100 ms slices and returns false as soon as
     * [SimpleConnect.cancelled] is set (or the thread is
     * interrupted). True when the full [ms] elapsed.
     */
    private fun sleepCancellable(ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            if (SimpleConnect.cancelled) return false
            try { Thread.sleep(100) } catch (_: InterruptedException) { return false }
        }
        return !SimpleConnect.cancelled
    }

    /** Start the :psiphon service by string name (no compile-time dep).
     *  v1.16 (item 6b): [methodOverride] is the resolved method
     *  (never null — connectOneMethod resolves it once) and is
     *  ALWAYS put on the Intent. The service treats it as
     *  authoritative; its own prefs read is only the fallback
     *  for a start with no override. */
    /** One invocation's id, so the next log can tell two
     *  concurrent connectOneMethod calls apart (the cNBB log's
     *  04:09:01.96 DK start came from a second invocation whose
     *  own start lines were never logged — the single-flight
     *  claim below now forbids it, and this id proves it). */
    private val invocationLock = Any()
    private var invocationSeq = 0L

    private fun nextInvocationId(): Long = synchronized(invocationLock) { ++invocationSeq }

    /** v1.43 (B14): the invocation of the last start actually requested
     *  (0 = none in this process) — the teardown marker must name it. */
    @Volatile var lastStartedInvocation: Long = 0L

    private fun startService(
        ctx: Context,
        configJson: String,
        exit: String,
        log: (String) -> Unit,
        methodOverride: String,
        cdnProvider: String = PsiphonMethodsPure.CDN_AUTO,
        invocationId: Long = nextInvocationId(),
        ladder: LadderCtx? = null,
        legSocks: String = "",
    ): Boolean {
        return try {
            val intent = Intent().apply {
                // v1.43 (B11/S5): the ladder's hold / redial flags and the
                // step's notification text; (S9) the chain leg's SOCKS.
                if (ladder != null) {
                    putExtra(LadderHoldPure.EXTRA_HOLD, ladder.hold)
                    putExtra(LadderHoldPure.EXTRA_REDIAL, ladder.redial)
                    putExtra(LadderHoldPure.EXTRA_NOTIF_TEXT, ladder.notifText)
                }
                if (legSocks.isNotBlank()) putExtra(LadderHoldPure.EXTRA_LEG_SOCKS, legSocks)
                component = ComponentName(ctx.packageName, SERVICE_CLASS)
                putExtra("config_json", configJson)
                putExtra("exit", exit)
                putExtra("method_override", methodOverride)
                // v1.21: the provider rides the Intent too — the
                // service enforces the entry filter from THIS
                // value, never from its own (possibly stale)
                // prefs snapshot (the same staleness that lost
                // the method pick in BCCR).
                putExtra("cdn_provider", cdnProvider)
                putExtra("connect_gen", SimpleConnect.connectGen)
                putExtra("invocation_id", invocationId)
            }
            val name = ctx.startService(intent)
            if (name == null) {
                log("Psiphon: :psiphon service did not resolve (library step pending)")
                false
            } else {
                // The ComponentName alone proves the intent
                // resolved — whether the :psiphon PROCESS
                // actually runs is proven by its start heartbeat
                // (the poll loop warns at 5 s without one).
                // The exit + invocation id are logged here so a
                // second concurrent start can never hide again.
                lastStartedInvocation = invocationId
                log("Psiphon: :psiphon service start requested ($name) exit=${exit.ifBlank { "auto" }} invocation=$invocationId gen=${SimpleConnect.connectGen}" +
                    (if (ladder != null) " ladder step ${ladder.step.n}/${AutoLadderPure.STEP_COUNT} hold=${ladder.hold} redial=${ladder.redial}" else ""))
                true
            }
        } catch (t: Throwable) {
            log("Psiphon: startService threw: ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }

    /** Stop the :psiphon service (disconnect path). Fire-and-
     *  forget (the poll loop's cancel/timeout paths use it — the
     *  UI is not reporting disconnected there). The user-facing
     *  disconnect uses [stopAndWait], which PROVES the :tun
     *  worker is dead before the UI reports disconnected.
     *  v1.19 (audit BUG-09): [gen] is the connect generation
     *  this stop belongs to (SimpleConnect.connectGen at the
     *  disconnect's spawn). A stop whose gen no longer matches
     *  the current generation is STALE — a newer connect has
     *  started since — and is skipped entirely (no stopService,
     *  no leg kill, no status clear), so a late re-stop can
     *  never kill a fresh connect. gen < 0 means "any" (the
     *  cancel/timeout paths, which own no generation). The
     *  gen is also stamped on a STOP-action intent the service
     *  validates before tearing down (its onStartCommand
     *  ignores a STOP whose gen does not match the run it
     *  started for). */
    fun stop(ctx: Context, gen: Int = -1) {
        if (gen >= 0 && gen != SimpleConnect.connectGen) {
            try {
                AppLog.append(ctx, "psiphon",
                    "توقف کهنهٔ سایفون نادیده گرفته شد (نسل $gen، نسل فعلی ${SimpleConnect.connectGen}) — اتصال جدید کشته نشد.",
                    "Stale Psiphon stop ignored (gen $gen, current gen ${SimpleConnect.connectGen}) — new connect NOT killed.")
            } catch (_: Exception) {}
            return
        }
        try {
            val stopIntent = Intent().apply {
                component = ComponentName(ctx.packageName, SERVICE_CLASS)
                action = "STOP"
                putExtra("stop_gen", gen)
            }
            ctx.startService(stopIntent)
        } catch (_: Exception) {}
        try {
            val intent = Intent().apply {
                component = ComponentName(ctx.packageName, SERVICE_CLASS)
            }
            ctx.stopService(intent)
        } catch (_: Exception) {}
        try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
        clearStatus(ctx)
        // v1.18 (the button bug): a stop request ends liveness
        // at once — the heartbeat file must not keep reporting
        // the tunnel live after the user asked it to die (the
        // :psiphon teardown deletes it too, at its start).
        deleteHeartbeat(ctx)
    }

    /** Live exit switching (user item 6) — see the header of
     *  PsiphonSwitchPure. The service handles the SWITCH_EXIT
     *  intent: the old controller stops, the TUN + tun2proxy
     *  bridge stay up, the new region dials through the same
     *  WARP leg, onConnected takes its bridged-reuse branch.
     *  This function waits for the new connected| verdict
     *  (same code as the switch), commits the pick ONLY on
     *  success, and on failure revert-dials the OLD exit —
     *  the user is never dropped to disconnected by a failed
     *  switch. Returns true only when the new exit verified.
     *  Worker thread only. */
    fun switchExit(ctx: Context, newCode: String, log: (String) -> Unit): Boolean {
        val oldCode = try {
            val s = status(ctx)
            if (s.startsWith("connected|")) s.split("|").getOrNull(2) ?: "" else ""
        } catch (_: Exception) { "" }
        val oldCountry = try { SessionHistory.open(ctx)?.exitCountry ?: "" } catch (_: Exception) { "" }
        // v1.29 (item 1): the in-place switch needs a LIVE Psiphon
        // session. Without one (plain WARP), sending SWITCH_EXIT made
        // the service fail() and the failure path's stop() killed
        // AetherBridge's session = plain WARP's tunnel. Refuse
        // without touching anything (SimpleConnect routes plain WARP
        // to a real reconnect instead).
        if (!(try { status(ctx).startsWith("connected|") } catch (_: Exception) { false })) {
            log("Psiphon: تغییر لوکیشن درجا رد شد — جلسهٔ سایفون زنده‌ای نیست (به اتصال فعلی دست زده نشد).")
            return false
        }
        // v1.27 (item 2): the LIVE session's method — a «وارپ» +
        // exit chain runs direct even when the stored Psiphon
        // pick is cdn, and its switch must re-dial the chain.
        val runMethod = activeRunMethod ?: try {
            PsiphonRunMethodPure.resolve(PsiphonOptions.psiphonMethod(ctx), null)
        } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT }
        val timeoutMs = (PsiphonMethodsPure.methodTimeoutSeconds(runMethod) +
            PsiphonMethodsPure.WATCHDOG_GRACE_SECONDS) * 1000L
        log("Psiphon: تغییر لوکیشن به $newCode (بدون قطع — تونل سر جایش می‌ماند)…")
        // v1.28 (item 13): the new exit gets ConnectRetryPure.SWITCH_ATTEMPTS
        // tries (a first dial of a cold region often fails where the
        // second succeeds) before the old exit is restored.
        var switched = false
        for (attempt in 1..ConnectRetryPure.SWITCH_ATTEMPTS) {
            if (SimpleConnect.cancelled) break
            if (attempt > 1) log("Psiphon: تغییر لوکیشن — تلاش $attempt برای $newCode…")
            switched = switchDial(ctx, newCode, runMethod, timeoutMs, log)
            if (switched) break
        }
        if (switched) {
            try {
                SimpleConnect.setHomeExit(ctx, newCode)
                PsiphonOptions.setEgressRegion(ctx, newCode)
                val sess = SessionHistory.open(ctx)
                if (sess != null) {
                    // v1.29 (item 2) — ROOT CAUSE of "the exit box still
                    // shows the old country": v1.19–1.28 stamped the NEW
                    // code with the OLD name (sess.exitCountry), and
                    // stampExitFromTunnel never overwrites an existing
                    // name (ExitStampPure.merge). Stamp the new exit's
                    // own code + name (the code the service reported).
                    val code = SwitchRefreshPure.exitCodeAfterSwitch(status(ctx), newCode)
                    val name = SwitchRefreshPure.exitNameAfterSwitch(code) { PsiphonRegions.name(it) }
                    if (code.isNotBlank()) {
                        SessionHistory.setExit(ctx, "", code, name, "", sess.startMs)
                    }
                    QuickConnect.stampExitFromTunnel(ctx)
                }
            } catch (_: Exception) {}
            // v1.29 (item 2): the stats box showed the OLD location's
            // ping (the proven row of the first connect) — clear it
            // and measure through the new exit right away.
            try {
                QuickConnect.clearPing(ctx)
                val methodLabel = PsiphonRunMethodPure.summaryLabel(runMethod)
                val port = PsiphonOptions.localPort(ctx)
                Thread({
                    for (i in 0 until 4) {
                        val ping = try { SimpleConnect.measurePingThroughSocks(port) } catch (_: Exception) { -1L }
                        if (ping >= 0) {
                            if (status(ctx).startsWith("connected|")) {
                                try { QuickConnect.recordProven(ctx, QuickConnect.M_PSIPHON, methodLabel, ping) } catch (_: Exception) {}
                            }
                            break
                        }
                        try { Thread.sleep(2_000) } catch (_: InterruptedException) { break }
                    }
                }, "psiphon-switch-ping").apply { isDaemon = true; start() }
            } catch (_: Exception) {}
            log("Psiphon: لوکیشن به $newCode تغییر کرد.")
            return true
        }
        // Failed switch: revert-dial the OLD exit — the user
        // stays on the old location, never disconnected.
        log("Psiphon: تغییر لوکیشن به $newCode نشد — برگشت به لوکیشن قبلی (${oldCode.ifBlank { "خودکار" }})…")
        val reverted = if (oldCode.isNotBlank() || true) {
            switchDial(ctx, oldCode, runMethod, timeoutMs, log)
        } else false
        if (reverted) {
            log("Psiphon: برگشت به لوکیشن قبلی انجام شد — اتصال قدیمی سر جایش است.")
            return false
        }
        // Both dials failed: the old session is gone. Tear down
        // honestly — the UI must report disconnected, never a
        // phantom green.
        log("Psiphon: برگشت به لوکیشن قبلی هم نشد — اتصال قطع شد.")
        try { stopAndWait(ctx) } catch (_: Exception) {}
        return false
    }

    /** One switch dial: send the SWITCH_EXIT intent with a fresh
     *  config for [code], wait for a connected| verdict with
     *  that code (or any code when [code] is ""/auto). */
    private fun switchDial(
        ctx: Context,
        code: String,
        runMethod: String,
        timeoutMs: Long,
        log: (String) -> Unit,
    ): Boolean {
        val switchId = System.currentTimeMillis()
        // v1.21: the switch dials the SAME path as the connect
        // (direct = chained, cdn / conduit = direct dial).
        val switchUpstream = PsiphonConfigPure.upstreamForMethod(runMethod, activeLegSocks)
        // v1.27 (item 6): a session the auto ladder connected
        // switches on the provider tier that WON (its isolated
        // datastore is the one the live controller uses).
        val switchProvider = if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            activeCdnProvider
                ?: try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO }
        } else {
            PsiphonMethodsPure.CDN_AUTO
        }
        // v1.23 — the switch dials the same way as the
        // connect: NO TargetServerEntry (the v1.22 sequential
        // loop is deleted — the parallel dial hands the whole
        // ordered candidate list for the NEW exit to the
        // library in one startTunneling); the config carries
        // the stored verified pairs for that exit's entries.
        // Direct / conduit pass "" pairs (no map change).
        val switchCandidates = if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            try {
                val lastEntry = readLastEntry(ctx)
                PsiphonConfigPure.candidatesForDial(
                    PsiphonConfig.serverEntries(ctx), runMethod, switchProvider,
                    PsiphonMethodsPure.egressForRung(code), lastEntry,
                ).let { c ->
                    // v1.28 (item 8): an edge session switches on edge fronts only.
                    // v1.42: no edge-fronted entry in the list -> the
                    // edge session's fronted entries (EdgeFallbackPure).
                    if (PsiphonMethodsPure.sanitizeCdnProvider(switchProvider) == PsiphonMethodsPure.CDN_EDGE &&
                        !EdgeFallbackPure.noEdgeFrontedEntries(c))
                        EdgeStrictPure.edgeOnlyEntries(c) else c
                }
            } catch (_: Exception) { emptyList() }
        } else emptyList()
        val switchPairs = if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            try {
                // v1.25 (item 4): the read-path demotion filter —
                // the switch dial files the same filtered map as
                // the connect dial (preresolvedForDial untouched).
                PsiphonAutoScanner.filterDemotedPairs(ctx,
                    PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
            } catch (_: Exception) { emptyList() }
        } else emptyList()
        val configJson = try {
            PsiphonConfig.buildConfigJsonForRung(
                ctx, switchUpstream, runMethod,
                PsiphonMethodsPure.egressForRung(code),
                PsiphonMethodsPure.methodTimeoutSeconds(runMethod),
                targetServerEntry = "",
                verifiedPairs = try {
                    val now = System.currentTimeMillis()
                    // v1.35 (item A): the diversified pick (top 6/SNI,
                    // max 3/IP, live-DNS IPs always included) — the
                    // switch dial files the same map as the connect.
                    val liveDns = try { DialDiversityPure.parseLiveDnsIps(PsiphonOptions.liveDnsIps(ctx)) } catch (_: Exception) { emptySet() }
                    DialDiversityPure.selectDiversifiedDialPairs(switchPairs,
                        CdnFastPathPure.latencyIndex(CdnFastPathPure.parseLatencies(PsiphonOptions.pairLatencies(ctx)), now),
                        CdnFastPathPure.parseLastGood(PsiphonOptions.lastGoodPair(ctx, switchProvider)), now,
                        alwaysIncludeIps = liveDns)
                } catch (_: Exception) { switchPairs },
                dialEntries = switchCandidates,
                providerOverride = switchProvider)
        } catch (t: Throwable) {
            log("Psiphon: ساخت کانفیگ برای تغییر لوکیشن نشد: ${t.message}")
            return false
        }
        try {
            val intent = Intent().apply {
                component = ComponentName(ctx.packageName, SERVICE_CLASS)
                action = "SWITCH_EXIT"
                putExtra("config_json", configJson)
                putExtra("exit", code)
                putExtra("method_override", runMethod)
                putExtra("cdn_provider", switchProvider)
                putExtra("switch_id", switchId)
            }
            ctx.startService(intent)
        } catch (t: Throwable) {
            log("Psiphon: ارسال دستور تغییر لوکیشن نشد: ${t.message}")
            return false
        }
        val deadline = System.currentTimeMillis() + timeoutMs
        var drained = 0
        while (System.currentTimeMillis() < deadline) {
            try {
                val (lines, next) = drainServiceLog(ctx, drained)
                drained = next
                for (line in lines) log(line)
            } catch (_: Exception) {}
            val s = status(ctx)
            if (s.startsWith("connected|")) {
                val got = s.split("|").getOrNull(2) ?: ""
                // v1.29: "auto" accepts any exit (v1.28 compared "auto" with the real code).
                if (LiveSwitchPlanPure.verdictMatches(code, got)) return true
            }
            if (s.startsWith("failed|")) {
                log("Psiphon: تغییر لوکیشن رد شد: ${s.removePrefix("failed|")}")
                return false
            }
            // v1.28 (item 13): the service reports a failed switch dial
            // at once (it never writes failed| for a switch — that
            // would end the session the revert needs), so a dead
            // region costs its dial time, not the full wait.
            val sr = try { java.io.File(ctx.filesDir, SWITCH_RESULT_FILE).readText().trim() } catch (_: Exception) { "" }
            if (sr == "fail|$switchId") {
                log("Psiphon: تغییر لوکیشن به ${code.ifBlank { "خودکار" }} — سرویس شکست دایل را گزارش کرد.")
                return false
            }
            if (SimpleConnect.cancelled) {
                log("Psiphon: تغییر لوکیشن لغو شد.")
                return false
            }
            try { Thread.sleep(500) } catch (_: InterruptedException) { return false }
        }
        log("Psiphon: تغییر لوکیشن به ${code.ifBlank { "خودکار" }} در ${timeoutMs / 1000} ثانیه جواب نداد.")
        return false
    }
}
