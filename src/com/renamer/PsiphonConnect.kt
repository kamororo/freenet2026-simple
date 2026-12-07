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
        val marker = TunStopHandshakePure.markerProven(readTunStoppedMarkerContent(ctx), sinceMs)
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
            if (TunStopHandshakePure.markerProven(readTunStoppedMarkerContent(ctx), sinceMs)) return true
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
        val storedMethod = try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT }
        if (methodOverride == null && PsiphonMethodsPure.isAutoMethod(storedMethod)) {
            return connectAutoMethod(ctx, log, budgetMs, exitOverride)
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
        // v1.33 (log m6rC): a PINNED CDN provider (Akamai / Fastly / Bunny /
        // edge) that fails rotates to the other providers and then to the
        // direct method (OSSH over the WARP leg, only when a WARP record
        // exists) inside the same tap. Bunny has ONE dialable server; it
        // handshook, carried 0 bytes, then the Bunny edge answered the meek
        // relay with 404 — and v1.32 re-dialled that same server until the
        // user cancelled.
        val rotating = runMethod == PsiphonMethodsPure.METHOD_CDN && PsiphonRotationPure.isPinnedProvider(provider)
        val t0 = System.currentTimeMillis()
        val overall = if (rotating) PsiphonRotationPure.overallBudget(budgetMs) else ConnectRetryPure.overallBudget(budgetMs)
        val pinnedDialable = if (rotating) cdnRotationInfo(ctx, exitOverride).counts[provider] ?: -1 else -1
        if (rotating) {
            log("Psiphon: pinned CDN provider ${PsiphonMethodsPure.providerDisplayName(provider)} dials first " +
                "(${pinnedDialable} dialable server${if (pinnedDialable == 1) "" else "s"}) — " +
                "if it fails, the other CDN providers and then direct (WARP leg) are tried within ${overall / 1000}s")
        }
        lastAttemptReachedDial = false
        val first = try {
            connectOneMethod(ctx, log, ConnectRetryPure.firstAttemptBudget(overall), exitOverride, methodOverride,
                tierMode = true)
        } catch (t: Throwable) { log("Psiphon: attempt 1 threw ${t.javaClass.simpleName}"); false }
        if (first) return true
        val elapsed = System.currentTimeMillis() - t0
        if (rotating) {
            val kind = PsiphonRotationPure.failureKind(try { status(ctx) } catch (_: Exception) { "" })
            if (SimpleConnect.cancelled) return false
            if (!PsiphonRotationPure.skipSameProviderRetry(pinnedDialable) &&
                ConnectRetryPure.shouldRetry(lastAttemptReachedDial, SimpleConnect.cancelled, elapsed, overall)) {
                log("Psiphon: attempt 1 did not connect (${elapsed / 1000}s) — retrying ${PsiphonMethodsPure.providerDisplayName(provider)} ONCE " +
                    "with a fresh (IP, SNI) verify (it has $pinnedDialable dialable servers), then rotating")
                try { statusSink?.invoke(AppLanguage.v2rayT(ctx, "تلاش دوم…", "Second attempt…")) } catch (_: Exception) {}
                quiesceService(ctx)
                if (SimpleConnect.cancelled) return false
                val left = overall - (System.currentTimeMillis() - t0)
                val ok = try {
                    connectOneMethod(ctx, log, minOf(left, ConnectRetryPure.FIRST_ATTEMPT_MS), exitOverride, methodOverride,
                        forceFreshVerify = true, tierMode = true)
                } catch (t: Throwable) { log("Psiphon: attempt 2 threw ${t.javaClass.simpleName}"); false }
                log("Psiphon: attempt 2 ${if (ok) "connected" else "failed"} (total ${(System.currentTimeMillis() - t0) / 1000}s)")
                if (ok) return true
                if (SimpleConnect.cancelled) return false
            }
            return rotateAfterPinnedFailure(ctx, log, provider, pinnedDialable, kind, t0, overall, exitOverride)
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
        return ok
    }

    /** v1.33: the dialable count of every CDN tier for [exitOverride]'s
     *  region (auto region when the picked one has no fronted server for
     *  any CDN), whether the edge tier is covered by the user's edge IPs,
     *  and whether the all-fronted tier adds entries (the Cloudflare-fronted
     *  meek entries no specific pick dials). */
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

    /** v1.33: the rotation after a pinned CDN provider failed (see
     *  [PsiphonRotationPure.plan]). Every step is logged with what it dials
     *  and why; the stored pick is never rewritten. */
    private fun rotateAfterPinnedFailure(
        ctx: Context,
        log: (String) -> Unit,
        pinned: String,
        pinnedDialable: Int,
        kind: String,
        t0: Long,
        overall: Long,
        exitOverride: String?,
    ): Boolean {
        val info = cdnRotationInfo(ctx, exitOverride)
        val hasRecord = try { WarpFree.loadAll(ctx).isNotEmpty() } catch (_: Exception) { false }
        val steps = PsiphonRotationPure.plan(pinned, info.counts, info.edgeCovered, info.allFrontedAdds, hasRecord)
        log(PsiphonRotationPure.planLine(pinned, pinnedDialable, kind, steps))
        if (!hasRecord) {
            log("Psiphon rotation: no WARP record on this device — the direct method (OSSH over the WARP leg) is NOT tried from a CDN tap (a CDN tap never builds WARP)")
        }
        val wanted = exitOverride ?: try { PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx)) } catch (_: Exception) { null } ?: ""
        val exitForSteps = if (info.region.isBlank() && wanted.isNotBlank()) "" else exitOverride
        if (info.region.isBlank() && wanted.isNotBlank()) {
            log("Psiphon rotation: the picked exit has no fronted server on any CDN — rotation steps use auto exit")
        }
        for ((i, step) in steps.withIndex()) {
            if (SimpleConnect.cancelled) { log("Psiphon rotation: cancelled"); return false }
            val left = overall - (System.currentTimeMillis() - t0)
            val b = PsiphonRotationPure.stepBudgetMs(step, left)
            if (b <= 0L) {
                log("Psiphon rotation: tap budget (${overall / 1000}s) spent — not tried: " +
                    steps.drop(i).joinToString(", ") { PsiphonRotationPure.stepLabel(it) })
                break
            }
            log("Psiphon rotation step ${i + 1}/${steps.size}: ${PsiphonRotationPure.stepLabel(step)}, budget ${b / 1000}s " +
                "— because ${PsiphonMethodsPure.providerDisplayName(pinned)} failed" +
                (if (i > 0) " and the previous step(s) failed" else ""))
            val labelFa = if (step.kind == PsiphonRotationPure.KIND_DIRECT) "مستقیم (از راه وارپ)" else CdnFastPathPure.tierLabelFa(step.provider)
            tierStatus(ctx, "سایفون: امتحان $labelFa (${i + 1}/${steps.size})…",
                "Psiphon: trying ${PsiphonRotationPure.stepLabel(step)} (${i + 1}/${steps.size})…")
            quiesceService(ctx)
            if (SimpleConnect.cancelled) { log("Psiphon rotation: cancelled"); return false }
            val s0 = System.currentTimeMillis()
            val ok = try {
                if (step.kind == PsiphonRotationPure.KIND_DIRECT) {
                    connectOneMethod(ctx, log, b, exitForSteps, PsiphonMethodsPure.METHOD_DIRECT, tierMode = true)
                } else {
                    connectOneMethod(ctx, log, b, exitForSteps, PsiphonMethodsPure.METHOD_CDN,
                        providerOverride = CdnFastPathPure.providerForTier(step.provider), tierMode = true)
                }
            } catch (t: Throwable) {
                log("Psiphon rotation: ${PsiphonRotationPure.stepLabel(step)} threw ${t.javaClass.simpleName}")
                false
            }
            val took = (System.currentTimeMillis() - s0) / 1000
            if (ok) {
                log("Psiphon rotation: connected via ${PsiphonRotationPure.stepLabel(step)} in ${took}s " +
                    "(tap total ${(System.currentTimeMillis() - t0) / 1000}s) — your pick stays ${PsiphonMethodsPure.providerDisplayName(pinned)}")
                lastNoticeUserText = "${PsiphonMethodsPure.providerDisplayName(pinned)} وصل نشد؛ با $labelFa وصل شد (انتخاب شما عوض نشد)"
                return true
            }
            if (SimpleConnect.cancelled) { log("Psiphon rotation: cancelled"); return false }
            val why = PsiphonRotationPure.failureLabel(PsiphonRotationPure.failureKind(try { status(ctx) } catch (_: Exception) { "" }))
            log("Psiphon rotation: ${PsiphonRotationPure.stepLabel(step)} did not connect (${took}s) — $why — next")
        }
        val userText = "سایفون با ${PsiphonMethodsPure.providerDisplayName(pinned)} و هیچ‌کدام از راه‌های دیگر وصل نشد — «اسکن خودکار» را در تنظیمات سایفون بزن یا شبکهٔ دیگری امتحان کن"
        log("Psiphon rotation: every step failed (tap total ${(System.currentTimeMillis() - t0) / 1000}s) — one background re-verify for the next tap")
        lastFailureUserText = userText
        try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
        try {
            if (!SimpleConnect.cancelled) PsiphonAutoScanner.refreshPairsInBackground(ctx, emptyList(), log, verifyFirst = true)
        } catch (_: Exception) {}
        return false
    }

    /** v1.33: how many service-log lines the last wait loop drained. */
    @Volatile var serviceLogDrainedUpTo: Int = 0

    /** v1.28: true once the current attempt started the :psiphon
     *  service (a fail-fast before the dial leaves it false). */
    @Volatile var lastAttemptReachedDial: Boolean = false

    /** v1.28 (item 13): the service's switch verdict ("ok|<id>" /
     *  "fail|<id>"). */
    const val SWITCH_RESULT_FILE = "psiphon_switch_result"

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
        val startedAt = System.currentTimeMillis()
        lastFailureUserText = ""
        val cdn = PsiphonMethodsPure.METHOD_CDN
        val wantedExit = exitOverride
            ?: PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx))
            ?: ""
        val all = try { PsiphonConfig.serverEntries(ctx) } catch (_: Exception) { emptyList() }
        if (all.isEmpty()) {
            log("Psiphon CDN auto: no server entries (bundled list not installed yet)")
            return false
        }
        fun dialableFor(tier: String, region: String): Int = try {
            PsiphonConfigPure.dialableCount(
                PsiphonConfigPure.filterEntriesForDial(all, cdn, CdnFastPathPure.providerForTier(tier)),
                cdn, region)
        } catch (_: Exception) { -1 }
        var region = wantedExit
        var counts = CdnFastPathPure.AUTO_TIER_ORDER.associateWith { dialableFor(it, region) }
        if (region.isNotBlank() && counts.values.all { it == 0 }) {
            log("Psiphon CDN auto: no fronted server in exit $region for any CDN — falling back to auto exit at once")
            region = ""
            counts = CdnFastPathPure.AUTO_TIER_ORDER.associateWith { dialableFor(it, region) }
        }
        val allFronted = try {
            PsiphonConfigPure.candidatesForDial(all, cdn, PsiphonMethodsPure.CDN_AUTO, region, null)
        } catch (_: Exception) { emptyList() }
        // The pairs: verified ONCE for every tier (short budget,
        // early stop, known-fast IPs first).
        val stored = try {
            PsiphonAutoScanner.filterDemotedPairs(ctx,
                PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
        } catch (_: Exception) { emptyList() }
        val fresh = try {
            stored.isNotEmpty() && PsiphonAutoScanner.preresolveFresh(ctx) &&
                PsiphonConfigPure.pairsCoverDialSnis(stored, allFronted) &&
                PsiphonAutoScanner.preresolveNetworkMatches(ctx)
        } catch (_: Exception) { false }
        if (fresh) {
            log("Psiphon CDN auto: pair verify skipped — fresh (< 1 h) verified pairs cover every tier (${stored.size} pairs)")
        } else if (!SimpleConnect.cancelled) {
            tierStatus(ctx, "سایفون: تأیید آی‌پی‌های CDN…", "Psiphon: verifying CDN IPs…")
            try { PsiphonAutoScanner.verifyDialPairs(ctx, allFronted, log) } catch (t: Throwable) {
                log("Psiphon CDN auto: pair verify threw ${t.javaClass.simpleName} — tiers dial with the stored pairs")
            }
        }
        if (SimpleConnect.cancelled) { log("Psiphon CDN auto: cancelled"); return false }
        val pairsNow = try {
            PsiphonAutoScanner.filterDemotedPairs(ctx,
                PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
        } catch (_: Exception) { emptyList() }
        // The edge tier is dialled only when the user's own CDN
        // edge IPs cover at least one fronted entry (else its dial
        // fails at once by design — v1.26 edge rule).
        val edgeCovered = try {
            // v1.28 (item 8): the same strict edge rule as the edge pick.
            val edgeIps = EdgeStrictPure.edgeOnlyIps(PsiphonOptions.cdnEdgeIpsFor(ctx, PsiphonMethodsPure.CDN_EDGE)) { CdnPools.detect(it) }
            val edgeCands = PsiphonConfigPure.candidatesForDial(all, cdn, PsiphonMethodsPure.CDN_EDGE, region, null)
            val keys = PsiphonConfigPure.verifiedPreresolvedCidrs(
                PsiphonConfigPure.edgeScopedPairs(pairsNow, edgeIps), EdgeStrictPure.edgeOnlyEntries(edgeCands)).keys
            EdgeStrictPure.edgeDialEntries(edgeCands, keys).isNotEmpty()
        } catch (_: Exception) { false }
        val specificUnion = HashSet<String>()
        for (p in listOf(PsiphonMethodsPure.CDN_AKAMAI, PsiphonMethodsPure.CDN_FASTLY, PsiphonMethodsPure.CDN_BUNNY)) {
            try { specificUnion += PsiphonConfigPure.candidatesForDial(all, cdn, p, region, null) } catch (_: Exception) {}
        }
        val allFrontedAdds = allFronted.any { it !in specificUnion }
        // v1.28 (item 10): the last winning tier dials FIRST (user:
        // "auto walked Akamai → Fastly … and ended on Fastly" — every
        // tap re-paid the dead Akamai tier before reaching Fastly).
        val lastWinner = lastAutoTier(ctx)
        val plan = AutoTierMemoryPure.reorder(CdnFastPathPure.autoTierPlan(counts, edgeCovered, allFrontedAdds), lastWinner)
        if (lastWinner != null && plan.firstOrNull()?.tier == lastWinner) {
            log("Psiphon CDN auto: last winning tier ${CdnFastPathPure.tierLabelEn(lastWinner)} dials first")
        }
        log("Psiphon CDN auto: provider ladder " +
            CdnFastPathPure.AUTO_TIER_ORDER.joinToString(" → ") { t ->
                "${CdnFastPathPure.tierLabelEn(t)}(${counts[t] ?: "?"})" +
                    (if (plan.none { it.tier == t }) "[skip]" else "")
            } + " — each tier isolated + fronted-meek only, exit ${region.ifBlank { "auto" }}")
        if (plan.isEmpty()) {
            val userText = "هیچ سرور CDN قابل اتصالی پیدا نشد — در تنظیمات سایفون «اسکن خودکار» را بزن و دوباره امتحان کن"
            log("Psiphon CDN auto: no tier has a dialable fronted entry — nothing to dial")
            lastFailureUserText = userText
            try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
            return false
        }
        val overallMs = if (budgetMs >= 60_000L) maxOf(budgetMs, CdnFastPathPure.AUTO_TOTAL_BUDGET_MS) else budgetMs
        val overallDeadline = startedAt + overallMs
        for ((i, step) in plan.withIndex()) {
            if (SimpleConnect.cancelled) { log("Psiphon CDN auto: cancelled"); return false }
            val left = overallDeadline - System.currentTimeMillis()
            if (left < 5_000L) {
                log("Psiphon CDN auto: overall budget (${overallMs / 1000}s) spent — ${plan.size - i} tier(s) not tried")
                break
            }
            // A tier none of whose entries has a verified pair can
            // only dial through the library's own DNS (poisoned on
            // this network — Q7Hf): it still runs (MahsaNG-style
            // fallback), but with a SHORT budget so it never holds
            // the next, verified tier back.
            val tierCovered = try {
                PsiphonConfigPure.verifiedPreresolvedCidrs(pairsNow,
                    PsiphonConfigPure.candidatesForDial(all, cdn, CdnFastPathPure.providerForTier(step.tier), region, null))
                    .isNotEmpty()
            } catch (_: Exception) { true }
            val tierBudget = minOf(if (tierCovered) step.budgetMs else CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS, left)
            if (!tierCovered) {
                log("Psiphon CDN auto: ${CdnFastPathPure.tierLabelEn(step.tier)} has NO verified (IP, SNI) pair — library-DNS fallback, short budget")
            }
            val t0 = System.currentTimeMillis()
            log("Psiphon CDN auto: tier ${i + 1}/${plan.size} — ${CdnFastPathPure.tierLabelEn(step.tier)} " +
                "(budget ${tierBudget / 1000}s)")
            tierStatus(ctx,
                "سایفون: امتحان ${CdnFastPathPure.tierLabelFa(step.tier)} (${i + 1}/${plan.size})…",
                "Psiphon: trying ${CdnFastPathPure.tierLabelEn(step.tier)} (${i + 1}/${plan.size})…")
            val ok = try {
                connectOneMethod(ctx, log, tierBudget, region, cdn,
                    providerOverride = CdnFastPathPure.providerForTier(step.tier),
                    skipPairVerify = true, tierMode = true)
            } catch (t: Throwable) {
                log("Psiphon CDN auto: tier ${CdnFastPathPure.tierLabelEn(step.tier)} threw ${t.javaClass.simpleName}")
                false
            }
            val took = (System.currentTimeMillis() - t0) / 1000
            if (ok) {
                rememberAutoTier(ctx, step.tier)
                log("Psiphon CDN auto: ${CdnFastPathPure.tierLabelEn(step.tier)} connected in ${took}s " +
                    "(ladder total ${(System.currentTimeMillis() - startedAt) / 1000}s)")
                return true
            }
            if (SimpleConnect.cancelled) { log("Psiphon CDN auto: cancelled"); return false }
            log("Psiphon CDN auto: ${CdnFastPathPure.tierLabelEn(step.tier)} did not connect (${took}s) — next tier")
            quiesceService(ctx)
        }
        val userText = "سایفون از هیچ‌کدام از CDNها (Akamai، Fastly، Bunny، لبهٔ CDN) وصل نشد — «اسکن خودکار» را در تنظیمات سایفون بزن و دوباره امتحان کن"
        log("Psiphon CDN auto: every tier failed (${(System.currentTimeMillis() - startedAt) / 1000}s) — one background re-verify/re-scan for the next tap")
        lastFailureUserText = userText
        try { setStatus(ctx, "failed|$userText") } catch (_: Exception) {}
        try {
            if (!SimpleConnect.cancelled) {
                PsiphonAutoScanner.refreshPairsInBackground(ctx, allFronted, log, verifyFirst = true)
            }
        } catch (_: Exception) {}
        return false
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
            provider == PsiphonMethodsPure.CDN_AUTO) {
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

        // v1.12 BSTa — entry guard: a status file that already
        // says connected| means a session is (or was) live.
        // Probe it with real traffic before starting a fresh
        // ladder over it: a pass means ALREADY CONNECTED (the
        // BSTa re-taps rebuilt a ladder over a live tunnel);
        // a fail means the session is stale — stop it first,
        // then proceed with a fresh connect.
        if (status(ctx).startsWith("connected|")) {
            val (passes, stage) = try {
                ConnVerify.socksProbeDetailed(ctx, PsiphonOptions.localPort(ctx))
            } catch (t: Throwable) {
                false to "probe threw: ${t.message}"
            }
            if (passes) {
                log("Psiphon: already connected (traffic verified through the live session) — no fresh connect")
                return true
            }
            log("Psiphon: status says connected but the live session carries no traffic " +
                "($stage) — stale session; stopping it and connecting fresh")
            stop(ctx)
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
        // v1.22 — the bundled list is a SNAPSHOT: a specific
        // provider pick with zero bundled candidates gets ONE
        // refresh attempt before the visible failure. v1.23:
        // the bundled asset IS the live list (475 entries,
        // Bunny US included), so the refresh is now only a
        // fallback for a list that rotated since the build —
        // a zero here means the loaded list carries none.
        // The refresh is bounded (45 s, S3 then the
        // fronted mirrors) and runs on this worker thread. A
        // refresh that lands reloads the list and the check
        // re-runs; a failed refresh keeps the honest failure
        // below. Auto / edge never take this path (their
        // zero-candidate rule is the region fallback, below).
        // -1 = the list was already fresh (it IS the list the
        // check just ran on); >= 0 = a refresh was attempted.
        var listIsFresh = true
        // v1.29 (item 3): every country is pickable under every CDN
        // now, so "this provider has no server in THIS region" is a
        // normal answer — fail fast with a clear message instead of
        // paying the (up to 45 s) list refresh. The refresh runs only
        // when the provider has no entry at all in the loaded list.
        if (dialable == 0 && runMethod == PsiphonMethodsPure.METHOD_CDN &&
            provider != PsiphonMethodsPure.CDN_AUTO && provider != PsiphonMethodsPure.CDN_EDGE &&
            RegionMissPure.shouldRefreshList(entries.size, dialable)) {
            val refreshResult = try {
                PsiphonRemoteList.refreshIfStale(ctx, log)
            } catch (t: Throwable) {
                log("Psiphon remote list: refresh threw (${t.javaClass.simpleName}) — continuing with the bundled list")
                0
            }
            listIsFresh = refreshResult != 0
            if (refreshResult >= 0) {
                allEntries = PsiphonConfig.serverEntries(ctx)
                entries = PsiphonConfigPure.filterEntriesForDial(allEntries, runMethod, provider)
                dialable = try {
                    PsiphonConfigPure.dialableCount(entries, runMethod, exit)
                } catch (_: Exception) { -1 }
                log("Psiphon: after the server-list refresh: ${entries.size} entries for " +
                    "${PsiphonMethodsPure.providerDisplayName(provider)}, $dialable dialable in region ${exit.ifBlank { "auto" }}")
            }
        }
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
                if (listIsFresh) {
                    "ارائه‌دهندهٔ Bunny در لیست سرورها هیچ سروری ندارد — دوباره امتحان کن"
                } else {
                    "ارائه‌دهندهٔ Bunny در لیست سرورها هیچ سروری ندارد و لیست به‌روز دانلود نشد — اتصال اینترنت را چک کن و دوباره امتحان کن"
                }
            } else {
                "برای ارائه‌دهندهٔ $display در خروج ${exit.ifBlank { "خودکار" }} سرور کارآمدی پیدا نشد — ارائه‌دهندهٔ دیگری امتحان نمی‌شود"
            }
            log("Psiphon: no dialable servers for CDN provider $display (method=cdn region=${exit.ifBlank { "auto" }}) in ${entries.size} entries — NOT dialling another provider, NOT falling back to the WARP chain")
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
        // The pair result rides in [pairResult] (the thread
        // writes it; the config build below reads it after
        // the join).
        val pairResult = arrayOf<List<PsiphonConfigPure.VerifiedSniPair>?>(null)
        // v1.25 (item 2d) — true only when this dial took the
        // cached-pairs skip path below. A dial failure with the
        // cached set (FAILURE (i)) invalidates the stamp so the
        // next tap re-verifies instead of reusing the dead set.
        var usedCachedPairs = false
        val preResolveThread: Thread? = if (runMethod == PsiphonMethodsPure.METHOD_DIRECT) {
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
            // "wifi" (jQx8). A key mismatch forces a re-verify
            // (<= 15 s join) instead of reusing stale pairs.
            if (skipPairVerify) {
                log("Psiphon pair verify: done once for the whole CDN auto ladder — this tier dials the stored pairs (${storedPairs.size})")
                pairResult[0] = storedPairs
                null
            } else if (!forceFreshVerify && storedPairs.isNotEmpty() && PsiphonAutoScanner.preresolveFresh(ctx) &&
                PsiphonConfigPure.pairsCoverDialSnis(storedPairs, cdnCandidates) &&
                PsiphonAutoScanner.preresolveNetworkMatches(ctx)) {
                log("Psiphon pair verify: skipped — fresh (< 1 h) verified (IP, SNI) pairs already cover this dial (${storedPairs.size} pairs)")
                pairResult[0] = storedPairs
                usedCachedPairs = true
                null
            } else {
                Thread({
                    try {
                        pairResult[0] = PsiphonAutoScanner.verifyDialPairs(ctx, cdnCandidates, log)
                    } catch (t: Throwable) {
                        log("Psiphon pair verify threw: ${t.javaClass.simpleName}: ${t.message} — continuing without preresolved pairs")
                        pairResult[0] = emptyList()
                    }
                }, "psiphon-pair-verify").apply { isDaemon = true; start() }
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
        // S-04: join the pre-resolve BEFORE the config is built
        // (the config reads the merged store the pre-resolve writes).
        val upstreamProxyUrl: String
        if (chained) {
            try { AetherBridge.clearRefusedMasque() } catch (_: Exception) {}
            log(ConnectTracePure.phaseLine("Chain: raising WARP leg", 0L, "SOCKS $WARP_LEG_SOCKS"))
            // v1.28 (item 11): a WARP-leg failure is retried inside
            // the tap too (counts as a real attempt).
            lastAttemptReachedDial = true
            val legUp = raiseWarpLeg(ctx, log, startedAt, budgetMs, methodOverride)
            if (!legUp) {
                log("Psiphon: WARP leg failed — chain aborted (Psiphon never started)")
                try { preResolveThread?.join(1_000) } catch (_: Exception) {}
                return false
            }
            try { preResolveThread?.join(PsiphonAutoScanner.PRE_RESOLVE_BUDGET_MS) } catch (_: Exception) {}
            upstreamProxyUrl = "socks5://$WARP_LEG_SOCKS"
            log(ConnectTracePure.phaseLine("Chain: outer leg ready — starting Psiphon through it",
                System.currentTimeMillis() - startedAt))
        } else {
            try { preResolveThread?.join(PsiphonAutoScanner.PRE_RESOLVE_BUDGET_MS) } catch (_: Exception) {}
            upstreamProxyUrl = ""
            log("Psiphon: direct dial — no WARP leg raised, no upstream proxy (the dial goes straight to the fronting CDN)")
        }

        // v1.25 (item 2d) — FAILURE (ii): the pair-verify RAN and
        // the cached IPs failed verification (the merged store
        // still covers nothing for this dial). The dial proceeds
        // with library DNS fallback; a full re-scan runs in the
        // background (verify-first is skipped — it just ran).
        // preResolveThread != null means the verify ran (the skip
        // path leaves it null). The join above bounds the read:
        // the thread finished its store write before it returned.
        if (runMethod == PsiphonMethodsPure.METHOD_CDN && preResolveThread != null && !SimpleConnect.cancelled && !tierMode) {
            try {
                val merged = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx))
                // v1.25 (item 4): coverage is judged on the
                // FILEABLE set (demoted IPs do not count — the
                // dial files the filtered map, not the raw store).
                val filed = PsiphonAutoScanner.filterDemotedPairs(ctx, merged)
                if (!PsiphonConfigPure.pairsCoverDialSnis(filed, cdnCandidates)) {
                    log("Psiphon pair verify: re-verify covers nothing for this dial — a full re-scan runs in the background")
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
        val verifiedPairsAll: List<PsiphonConfigPure.VerifiedSniPair> =
            if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
                pairResult[0] ?: try {
                    // v1.25 (item 4): the read-path demotion filter
                    // (the fallback re-read — pairResult is already
                    // filtered via the skip branch / verifyDialPairs).
                    PsiphonAutoScanner.filterDemotedPairs(ctx,
                        PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx)))
                } catch (_: Exception) { emptyList() }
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
        val verifiedPairs: List<PsiphonConfigPure.VerifiedSniPair> = if (edgePick) {
            // v1.28 (item 8): the edge store is the MERGED store — it
            // also holds the Akamai / Fastly / Bunny scan results, so
            // the v1.26/1.27 edge pick could dial a Fastly-fronted
            // entry through a scanned Fastly IP (user: "edge connected
            // via Fastly"). Edge = only IPs outside those providers'
            // ranges, only entries not fronted by them.
            val edgeIps = try {
                EdgeStrictPure.edgeOnlyIps(PsiphonOptions.cdnEdgeIpsFor(ctx, PsiphonMethodsPure.CDN_EDGE)) { CdnPools.detect(it) }
            } catch (_: Exception) { emptyList() }
            PsiphonConfigPure.edgeScopedPairs(verifiedPairsAll, edgeIps).also {
                log("Psiphon edge pick: ${it.size} of ${verifiedPairsAll.size} verified pairs are on the user's ${edgeIps.size} CDN edge IPs — only these feed the map")
            }
        } else verifiedPairsAll
        var dialCandidates: List<String> = cdnCandidates
        if (edgePick) {
            val edgeOnly = EdgeStrictPure.edgeOnlyEntries(cdnCandidates)
            val keys = PsiphonConfigPure.verifiedPreresolvedCidrs(verifiedPairs, edgeOnly).keys
            dialCandidates = EdgeStrictPure.edgeDialEntries(cdnCandidates, keys)
            log("Psiphon edge pick: ${dialCandidates.size} of ${cdnCandidates.size} fronted entries are edge-fronted (not Akamai/Fastly/Bunny) and covered by an edge IP or IP-literal fronts — the others are NOT dialled (no live-DNS fallback, no major-CDN front)")
            if (dialCandidates.isEmpty()) {
                val userText = "برای «لبهٔ CDN» سرور یا آی‌پی لبهٔ جداگانه‌ای (غیر از Akamai/Fastly/Bunny) پیدا نشد — «اسکن خودکار» را بزن یا ارائه‌دهندهٔ دیگری انتخاب کن"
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
                    val lastGood = CdnFastPathPure.parseLastGood(PsiphonOptions.lastGoodPair(ctx))
                    val picked = CdnFastPathPure.selectDialPairs(verifiedPairs, lat, lastGood, now)
                    val lead = picked.firstOrNull()
                    val leadIsLastGood = lead != null && CdnFastPathPure.lastGoodUsable(lastGood, now) &&
                        lead.ip == lastGood?.ip && lead.sni.equals(lastGood.sni, ignoreCase = true)
                    log("Psiphon fast path: ${picked.size} of ${verifiedPairs.size} verified pairs enter the map " +
                        "(top ${CdnFastPathPure.DIAL_PAIRS_PER_SNI}/SNI by measured latency" +
                        (if (leadIsLastGood) "; last-good ${lead?.ip} (${lead?.sni}) leads" else "") +
                        (if (lead != null && !leadIsLastGood) "; fastest ${lead.ip} ${lat[CdnFastPathPure.key(lead.ip, lead.sni)]?.let { "$it ms" } ?: "(unmeasured)"}" else "") + ")")
                    picked
                } catch (_: Exception) { verifiedPairs }
            } else verifiedPairs
        if (runMethod == PsiphonMethodsPure.METHOD_CDN) {
            if (rankedPairs.isEmpty()) {
                log("Psiphon: NO verified (IP, SNI) pairs for this dial — the preresolved map is EMPTY and the library resolves the meek host itself (DNS may hang on this network; run a scan or reconnect to re-verify)")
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
            // v1.23 — NO TargetServerEntry any more: the v1.22
            // sequential single-entry loop is DELETED (peak 1
            // concurrent tunnel; a stale redelivery ran the old
            // run's entry). The parallel dial hands the whole
            // filtered candidate list to the library in one
            // startTunneling (the v1.21 shape, peak 12) — the
            // provider filter stays real (only the picked
            // provider's entries are passed).
            targetServerEntry = "",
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
        val ok = startService(ctx, configJson, exitForDial, log, runMethod, provider, invocationId)
        if (!ok) {
            log("Psiphon: could not start the :psiphon service")
            try { clearConnectingStatus(ctx) } catch (_: Exception) {}
            return false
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
        val deadline = System.currentTimeMillis() + budgetMs
        while (System.currentTimeMillis() < deadline) {
            val (lines, next) = drainServiceLog(ctx, drained)
            drained = next
            serviceLogDrainedUpTo = next
            for (line in lines) log(line)
            val s = status(ctx)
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
                    if (CdnFastPathPure.isRecordableWinner(cdnPreIp, cdnSni)) {
                        try {
                            val providerId = PsiphonConfigPure.frontingProviderIdFor(provider) ?: cdnPart
                            PsiphonOptions.setLastGoodPair(ctx, CdnFastPathPure.encodeLastGood(
                                CdnFastPathPure.LastGood(cdnPreIp.replace("\\", "").trim(), cdnSni.trim(),
                                    providerId, System.currentTimeMillis())))
                            log("Psiphon fast path: last-good pair cached — ${cdnPreIp.trim()} ($cdnSni, ${cdnPart.ifBlank { provider }})")
                        } catch (_: Exception) {}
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
                log("Psiphon: failed — ${s.removePrefix("failed|")}")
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
        log(PsiphonMethodsPure.timeoutLine(budgetMs / 1000, lastProgress(ctx)))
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
                             methodOverride: String? = null): Boolean {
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
        val legDial = try { if (rec != null) WarpDial.prepareForConnect(ctx, rec) { SimpleConnect.cancelled } else null } catch (_: Throwable) { null }
        var gw = legDial?.gw ?: try { SimpleConnect.pickFastestGateway(ctx, recordGw, log) } catch (_: Exception) { recordGw }
        val rotation = PsiphonMethodsPure.ChainLegRotation()
        // The leg's time cap is half the connect budget (25–60 s)
        // — the Psiphon dial still needs the other half.
        // v1.19 (audit BUG-01/S-01): the deadline is anchored at
        // the LEG's start, not the connect's start — the pre-resolve
        // (up to 15 s) + the speed scan ate the budget before the
        // leg ever started, so a leg could time out having tried
        // zero gateways (deterministic on the auto path). The leg
        // still never runs past the connect's remaining budget.
        val legCapMs = (budgetMs / 2).coerceIn(25_000, 60_000)
        val legStartMs = System.currentTimeMillis()
        val legDeadline = minOf(legStartMs + legCapMs, startedAt + budgetMs)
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

    private fun startService(
        ctx: Context,
        configJson: String,
        exit: String,
        log: (String) -> Unit,
        methodOverride: String,
        cdnProvider: String = PsiphonMethodsPure.CDN_AUTO,
        invocationId: Long = nextInvocationId(),
    ): Boolean {
        return try {
            val intent = Intent().apply {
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
                log("Psiphon: :psiphon service start requested ($name) exit=${exit.ifBlank { "auto" }} invocation=$invocationId gen=${SimpleConnect.connectGen}")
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
        val switchUpstream = PsiphonConfigPure.upstreamForMethod(runMethod, WARP_LEG_SOCKS)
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
                    if (PsiphonMethodsPure.sanitizeCdnProvider(switchProvider) == PsiphonMethodsPure.CDN_EDGE)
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
                    CdnFastPathPure.selectDialPairs(switchPairs,
                        CdnFastPathPure.latencyIndex(CdnFastPathPure.parseLatencies(PsiphonOptions.pairLatencies(ctx)), now),
                        CdnFastPathPure.parseLastGood(PsiphonOptions.lastGoodPair(ctx)), now)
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
