package com.renamer

import android.content.pm.ServiceInfo
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import libv2ray.CoreController
import libv2ray.Libv2ray
import org.json.JSONObject

/** VpnService that runs the Xray core in TUN mode, like
 *  v2rayNG's VPN mode: the device's traffic goes through
 *  the TUN interface into the core, and out the selected
 *  server.
 *
 *  Fixes for the previous "connecting, then instantly
 *  disconnected" failure:
 *  - The app's own package is excluded from the VPN
 *    (addDisallowedApplication), like v2rayNG does. Without
 *    this, the core's own connection to the proxy server
 *    is routed back into the TUN interface and loops.
 *  - The TUN interface is established on the service's
 *    main thread (onStartCommand), not in a worker thread.
 *  - Any start failure is stored in lastError instead of
 *    vanishing, so the activity can show the real reason.
 */
class VpnClientService : VpnService(), libv2ray.CoreCallbackHandler {
    companion object {
        @Volatile var instance: VpnClientService? = null
        @Volatile var isRunning = false
        @Volatile var currentName: String? = null
        @Volatile var lastError: String? = null
        /** The emergency config currently connected, in
         *  memory only (never saved to prefs or the server
         *  list). Used only to measure its ping again. */
        @Volatile var emergencyConfig: String? = null
        /** The link currently connected (for the
         *  through-tunnel flag measurement only). */
        @Volatile var currentLink: String? = null
        /** The SOCKS inbound port of the RUNNING
         *  session's own config JSON (2.53): probes
         *  must use THIS port, not the configured
         *  one — with a dynamic port the configured
         *  value is 0 and every probe fails, which
         *  falsely condemns healthy sessions. -1
         *  when no session (or port unknown). */
        @Volatile var sessionSocksPort: Int = -1
        /** Which section owns the running session:
         *  "v2ray", "emergency", "chain" or
         *  "smart". This is what stops sections from
         *  lighting each other up: a section's button
         *  is "on" ONLY for its own tag. Set from the
         *  start intent's "session_tag" extra (older
         *  paths fall back to the emergency flag). */
        @Volatile var sessionTag: String? = null
        /** 2.17 (Item C) — has real traffic passed through the
         *  CURRENT chained WireGuard session yet? Stamped ONLY
         *  by a sessionTrafficAlive() success while the session
         *  is a "wireguard" chain (the post-launch probe thread,
         *  the post-launch probe thread.
         *  path). The WG row reads this: TUN-up alone never
         *  lights it. Cleared on every fresh session start,
         *  on STOP and on destroy — a stale proof from an old
         *  session must never light a new row. */
        @Volatile var chainedWgTrafficProven: Boolean = false
        /** 2.12 session generation: bumped on every real start.
         *  A STOP (or destroy) belonging to an older generation
         *  must never clear a newer live session's flags. */
        @Volatile var sessionGen = 0

        /** v1.8 — which session generation the SpeedGuard /
         *  scout threads were armed for. WARP_VERIFIED can
         *  fire twice for one session; the guard and the
         *  scout are long-lived monitors, so each must arm
         *  exactly once per session (a duplicate would
         *  double-refresh / double-probe). */
        @Volatile var warpGuardGen: Int = -1
        @Volatile var warpScoutGen: Int = -1
        /** v1.8 — seamless-refresh attempt timestamps (ms),
         *  for the 4-per-hour cap (FreeportPure). In-memory
         *  only: a process death resets the cap, which is
         *  safe — a fresh process has no flapping history. */
        val warpRefreshAttempts = mutableListOf<Long>()

        /** 2.14 (Item 2, redo) — which in-service teardown
         *  last ended a session, if any: "coreFailed",
         *  "STOP" or "onDestroy". Cleared on a fresh
         *  config start. Read-only evidence for the
         *  [warp-diag] line: when a row reads
         *  isRunning=false with NO teardown recorded
         *  here, the flag was flipped by an
         *  activity-side write, not by the service —
         *  the service itself never clears isRunning
         *  without recording one of these three. */
        @Volatile var lastTeardown: String? = null

        /** 2.14 (Item 2, redo) — the REAL TUN state: true
         *  while this service instance currently holds a
         *  live TUN file descriptor. Unlike isRunning
         *  (a plain boolean any caller can clear without
         *  touching the tunnel), tunPfd is set only by a
         *  successful Builder.establish() and nulled by
         *  every real teardown (STOP, coreFailed,
         *  onDestroy, session takeover), so a
         *  live TUN can never read false here. The
         *  companion can read the private fd: same
         *  class scope. */
        fun isTunUp(): Boolean = try { instance?.tunPfd != null } catch (_: Exception) { false }

        /** Plain-language section name for messages
         *  like "an emergency connection is active". */
        fun sectionLabel(ctx: android.content.Context, tag: String?): String = when (tag) {
            "emergency" -> AppLanguage.v2rayT(ctx, "اضطراری", "emergency")
            "chain" -> AppLanguage.v2rayT(ctx, "زنجیره دوتایی", "Double chain")
            "smart" -> AppLanguage.v2rayT(ctx, "اتصال هوشمند", "Smart connect")
            "warp" -> AppLanguage.v2rayT(ctx, "وارپ", "WARP")
            else -> AppLanguage.v2rayT(ctx, "نامشخص", "Unknown")
        }
    }

    private var controller: CoreController? = null
    private var tunPfd: ParcelFileDescriptor? = null

    // ---------- 2.15 item 1 — core exit-reason capture ----------
    //  (CoreExitReasonPure; see its header for the full
    //  proof.) coreControllerGen is the session generation
    //  that owns `controller` (set together with it in
    //  launchCore). coreStopExpectedFor is the controller
    //  instance whose StopLoop this service called on
    //  purpose — the launch thread's pre-stop only; every
    //  other intentional stop nulls `controller` first, so
    //  its "Core stopped" status can never be mistaken for
    //  this session's death. coreStatusLines is the ring of
    //  the core's OnEmitStatus lines (this library sends
    //  only "Started successfully, running" and "Core
    //  stopped" — the ring is corroboration, the error-log
    //  FILE is the capture). coreStartedAtMs is the
    //  elapsedRealtime when startLoop returned nil (= the
    //  core IS running); 0 = never started. coreLogFile is
    //  this session's error-log file, set in launchCore
    //  before startLoop. All cleared by coreFailed().
    @Volatile private var coreControllerGen = -1
    @Volatile private var coreStopExpectedFor: CoreController? = null
    private val coreStatusLines = ArrayDeque<String>()
    @Volatile private var coreStartedAtMs = 0L
    @Volatile private var coreLogFile: File? = null

    // ---------- 2.22 (H13) — internet-loss detection ----------
    //  The default network going away while a session is live
    //  stamps this flag; a session that dies on it ends
    //  INTERNET_LOST, not CORE_FAILURE (see coreFailed and
    //  onDestroy). Cleared on every fresh start (launchCore)
    //  and when a network comes back (onAvailable) — a later
    //  death is the core's own again. A manual STOP ends via
    //  the STOP branch (MANUAL), never through this flag.
    @Volatile private var internetLostWhileLive = false
    @Volatile private var netCallbackRegistered = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onLost(network: Network) {
            if (isRunning) internetLostWhileLive = true
        }
        override fun onAvailable(network: Network) {
            internetLostWhileLive = false
        }
    }

    private fun snapshotCoreStatusLines(): List<String> =
        synchronized(coreStatusLines) { coreStatusLines.toList() }

    private fun noteCoreStatusLine(line: String) {
        val t = line.trim()
        if (t.isEmpty()) return
        synchronized(coreStatusLines) {
            if (coreStatusLines.lastOrNull() == t) return
            coreStatusLines.addLast(t)
            while (coreStatusLines.size > 8) coreStatusLines.removeFirst()
        }
    }

    /** Compose this session's exit reason from everything
     *  known at failure time (see CoreExitReasonPure):
     *  the thrown exception / init error / config defect,
     *  the core error-log file's tail, the status ring,
     *  and how long the core ran. Never a bare
     *  "core exited". */
    private fun buildExitReason(
        thrown: Throwable? = null,
        initError: String? = null,
        configError: String? = null,
    ): CoreExitReasonPure.ExitReason {
        val logFile = coreLogFile
        return CoreExitReasonPure.describeExit(
            thrown = thrown,
            initError = initError,
            configError = configError,
            logFile = logFile,
            logFileExists = logFile?.exists(),
            statusLines = snapshotCoreStatusLines(),
            startedAtMs = coreStartedAtMs,
            nowMs = SystemClock.elapsedRealtime(),
        )
    }

    /** A "Core stopped" status (or a shutdown callback)
     *  for the CURRENT session's core. The only sender
     *  upstream is StopLoop, and every intentional
     *  StopLoop in this service nulls `controller` first
     *  (STOP, onDestroy, takeovers, heal) or marks its
     *  instance expected (launch-thread pre-stop) — and
     *  StopLoop delivers the status synchronously, so a
     *  previous core's signal can never arrive late under
     *  a new controller. Reaching here therefore means a
     *  stop nobody in this service ordered, and the
     *  session really is dead. The controller-identity
     *  re-check before coreFailed closes the race where
     *  a newer session replaced the controller while the
     *  reason was being composed. */
    private fun noteCoreStopped() {
        try {
            val c = controller
            // 2.22 (N6): a "Core stopped" signal that arrives
            // while an expected stop for ANOTHER controller is
            // still outstanding is that controller's late
            // signal — its stopLoop can hang for seconds while
            // a re-tap already installed a fresh core — never
            // this session's death. Consume the mark: the
            // signal it described has now arrived, so it must
            // not mask a later genuine death either.
            val expected = coreStopExpectedFor
            if (expected != null && expected !== c) {
                coreStopExpectedFor = null
                return
            }
            if (c == null) return
            if (!CoreExitReasonPure.stoppedSignalIsRealDeath(
                    controllerIsCurrent = true,
                    generationMatches = coreControllerGen == sessionGen,
                    stopWasExpected = coreStopExpectedFor === c,
                )) return
            val r = buildExitReason()
            if (controller !== c || coreControllerGen != sessionGen) return
            coreFailed(r.short, r.detail)
        } catch (_: Exception) {}
    }


    // --- VPN status notification (see VpnNotification) ---
    // Refresh runs on a background HandlerThread, never on
    // the UI thread, and only while the VPN is running.
    private var notifThread: HandlerThread? = null
    private var notifHandler: Handler? = null
    private var notifKind = "v2ray"
    private var notifName: String? = null
    private var notifHost: String? = null
    private var notifStarted = false
    // 1.46: true while a warp session's real-traffic
    // verify has not passed yet — the notification
    // shows "connecting", not "connected".
    private var notifConnecting = false

    /** Host of the proxy outbound, best-effort, from the
     *  Xray JSON the service actually receives (the
     *  original config URI is NOT passed to the service,
     *  so parseServer cannot be used here). Covers the
     *  usual shapes: settings.address (vless/trojan/ss
     *  style), settings.vnext[0].address (vmess), and
     *  settings.servers[0].address (shadowsocks). */
    private fun hostFromXrayJson(config: String): String? {
        return try {
            val outbounds = JSONObject(config).optJSONArray("outbounds") ?: return null
            for (i in 0 until outbounds.length()) {
                val ob = outbounds.optJSONObject(i) ?: continue
                if (ob.optString("tag") != "proxy") continue
                val s = ob.optJSONObject("settings") ?: continue
                val direct = s.optString("address", "")
                if (direct.isNotBlank()) return direct
                val vnext = s.optJSONArray("vnext")
                if (vnext != null && vnext.length() > 0) {
                    val a = vnext.optJSONObject(0)?.optString("address", "") ?: ""
                    if (a.isNotBlank()) return a
                }
                val servers = s.optJSONArray("servers")
                if (servers != null && servers.length() > 0) {
                    val a = servers.optJSONObject(0)?.optString("address", "") ?: ""
                    if (a.isNotBlank()) return a
                }
                return null
            }
            null
        } catch (_: Throwable) { null }
    }

    /** Starts the ongoing status notification and the
     *  3-second refresh loop. The service was NOT
     *  foreground before: it becomes foreground here,
     *  with this notification, which also helps it
     *  survive. If startForeground throws (e.g. the
     *  manifest foregroundServiceType entry is missing),
     *  the exception is swallowed and the notification
     *  is posted normally instead — a missing manifest
     *  entry must never break connecting. */
    private fun startNotif(kind: String, name: String?, host: String?) {
        stopNotif()
        // v1.33: a NEW session may post again (stopNotif / a disconnect
        // closed the gate so no late tick re-posts a removed notification).
        VpnNotification.allowPosting()
        notifKind = kind
        notifName = name
        notifHost = host
        notifStarted = true
        // 1.46: a warp session starts as "connecting" —
        // the notification must not read as connected
        // until the activity's real-traffic verify passes
        // (WARP_VERIFIED flips this off).
        notifConnecting = (kind == "warp")
        try {
            val notif = if (notifConnecting)
                VpnNotification.buildConnecting(this, kind, name ?: "")
            else
                VpnNotification.buildConnected(this, kind, name ?: "", host, currentLink)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        VpnNotification.NOTIF_ID, notif,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                    )
                } else {
                    startForeground(VpnNotification.NOTIF_ID, notif)
                }
            } catch (_: Throwable) {
                // Foreground start failed (e.g. no
                // foregroundServiceType in the manifest):
                // keep the notification, drop foreground.
                if (notifConnecting)
                    VpnNotification.showConnecting(this, kind, name ?: "")
                else
                    VpnNotification.showConnected(this, kind, name ?: "", host, currentLink)
            }
        } catch (_: Throwable) {}
        val thread = HandlerThread("vpn-notif").also { it.start() }
        notifThread = thread
        val handler = Handler(thread.looper)
        notifHandler = handler
        val loop = object : Runnable {
            override fun run() {
                if (!isRunning || !notifStarted) return
                try {
                    if (notifConnecting) {
                        VpnNotification.showConnecting(
                            this@VpnClientService, notifKind,
                            notifName ?: ""
                        )
                    } else {
                        VpnNotification.showConnected(
                            this@VpnClientService, notifKind,
                            notifName ?: "", notifHost, currentLink
                        )
                    }
                } catch (_: Throwable) {}
                try { handler.postDelayed(this, 3000) } catch (_: Throwable) {}
            }
        }
        handler.postDelayed(loop, 3000)
    }

    /** Stops the refresh loop and removes the ongoing
     *  notification. Idempotent and safe to call from
     *  any thread (STOP branch, failure branches,
     *  onDestroy). */
    private fun stopNotif() {
        notifStarted = false
        notifConnecting = false
        try { notifHandler?.removeCallbacksAndMessages(null) } catch (_: Throwable) {}
        notifHandler = null
        try { notifThread?.quitSafely() } catch (_: Throwable) {}
        notifThread = null
        try { stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Throwable) {}
        VpnNotification.showDisconnected(this)
    }

    override fun onCreate() {
        super.onCreate()
        // v1.19 (audit BUG-23): the crash catcher, first thing.
        try { CrashCatcher.install(this) } catch (_: Exception) {}
        instance = this
        // 2.22 (H13): watch the default network for the
        // service's lifetime (registerDefaultNetworkCallback
        // needs minSdk 24; this app is 26).
        try {
            val cm = getSystemService(ConnectivityManager::class.java)
            cm?.registerDefaultNetworkCallback(networkCallback)
            netCallbackRegistered = true
        } catch (_: Exception) {}
    }

    /** Establish the TUN interface and start the
     *  core loop for [config]. Used by the normal
     *  start path AND by the engine watchdog's
     *  relaunch — the same code, so a healed session
     *  is exactly a fresh start. Returns false only
     *  when the TUN could not be established (the
     *  core thread's own async failures still stop
     *  the service themselves, exactly as before). */
    private fun coreFailed(reason: String, detail: String? = null) {
        // 2.14 (Item 2c) — capture the tag FIRST: a dead
        // session must not leave a stale sessionTag (or
        // SOCKS port / name / link) behind — the row
        // predicate reads the tag, and the verify loops
        // read the port. The old code nulled none of
        // them, so a core that died after TUN-up left
        // sessionTag="warp" with isRunning=false (2.13
        // device log 01:38) and the next verify could
        // still stamp the dead session.
        val failedTag = sessionTag
        lastError = reason
        isRunning = false
        lastTeardown = "coreFailed"
        // 2.15 item 1 — the detail (core-log tail lines,
        // when the reason builder found any) rides in
        // the SAME AppLog line, after the reason: no new
        // user-visible string is introduced (the detail
        // is technical core-log text, verbatim in both
        // slots, like the reason itself); lastError stays
        // the concise reason so the [warp-diag] line
        // shows it. The existing line format is kept
        // byte-identical when there is no detail.
        val fullReason = if (detail.isNullOrBlank()) reason else "$reason — $detail"
        // 2.14 (Item 2b) — the WHY, into AppLog with the
        // session tag, so the next device log shows why
        // the core died instead of only that the row is
        // off. The reason is a technical string; it rides
        // verbatim in both slots.
        try {
            val section = when (failedTag) {
                "warp" -> "warp"
                "emergency" -> "emergency"
                "chain" -> "chain"
                "smart" -> "smart"
                else -> "v2ray"
            }
            AppLog.append(applicationContext, section,
                "هسته از کار افتاد ($failedTag): $fullReason",
                "Core failed ($failedTag): $fullReason")
        } catch (_: Exception) {}
        // 2.14 (Item 2c) — close this session's history
        // row HERE, with the failure reason, BEFORE the
        // tag is nulled: onDestroy() skips a null tag,
        // so ending it here is the only way the row
        // closes at all. end() no-ops when no row is
        // open and is section-guarded, so a stale call
        // can never close another section's row.
        // 2.22 (H13): a session that dies while the internet
        // is down ends INTERNET_LOST, not CORE_FAILURE — the
        // network callback stamped the loss while it was live.
        try {
            val endReason = if (internetLostWhileLive) SessionReportPure.REASON_INTERNET_LOST else ""
            SessionHistory.end(applicationContext, reason, failedTag, endReason)
        } catch (_: Exception) {}
        try { tunPfd?.close() } catch (_: Throwable) {}
        tunPfd = null
        sessionTag = null
        sessionSocksPort = -1
        currentName = null
        currentLink = null
        emergencyConfig = null
        // 2.15 item 1 — the core-ownership state goes with
        // the session too: a stale controller generation
        // or an expected-stop marker must never survive
        // into the next session and mis-route its "Core
        // stopped" signal (see noteCoreStopped).
        coreControllerGen = -1
        coreStopExpectedFor = null
        coreStartedAtMs = 0L
        coreLogFile = null
        synchronized(coreStatusLines) { coreStatusLines.clear() }
        stopNotif()
        // 2.08: a failed core must not leave the card on
        // CONNECTING for the 45s window — the attempt is over.
        // 2.11 (Task C): the stamp goes (clearAttemptAny); a
        // PROVEN row stays — it was real traffic, and the next
        // proven connect replaces it. The probe gate below
        // never records a core that fails before proving.
        try { QuickConnect.clearAttemptAny(this) } catch (_: Exception) {}
        stopSelf()
    }

    private fun launchCore(
        config: String
    ): Boolean {
        // 2.22 (H15): the generation of THIS launch — the
        // thread below checks it before every destructive
        // step, so a stale launch thread can never kill or
        // steal a fresh session (a re-tap / Smart re-open
        // that bumps sessionGen while this thread is still
        // starting).
        val myGen = sessionGen
        // 2.22 (H13): a fresh session starts with a clean
        // internet-loss flag — a loss from the previous
        // session must not colour this one's death.
        internetLostWhileLive = false
        // Establish the TUN interface here, on the main thread (callers
        // on the main thread for a normal start; the watchdog posts here too).
        // Per-app settings (from the drawer) are applied here:
        // bypass = selected apps are excluded, only = only the
        // selected apps go through the VPN, disabled = all apps
        // go through it (the app itself is always excluded).
        // Per-section TUN settings: v2ray keeps the shared
        // file (unchanged); emergency reads its own file
        // (migrated once from the shared file, then
        // independent). Other sections keep the shared
        // file for now.
        val tunFile = TunPrefs.fileFor(sessionTag)
        TunPrefs.migrateFileIfNeeded(this, tunFile)
        val prefs = getSharedPreferences(tunFile, MODE_PRIVATE)
        val mtu = (prefs.getString("vpn_mtu", null) ?: prefs.getString("mtu", "1500") ?: "1500").toIntOrNull() ?: 1500
        val dns = (prefs.getString("dns", "1.1.1.1,8.8.8.8") ?: "1.1.1.1,8.8.8.8")
            .split(",").map { it.trim() }.filter { it.isNotBlank() }
        val perAppMode = prefs.getString("per_app_mode", "bypass") ?: "bypass"
        val perAppSet = prefs.getString("per_app_set", "")?.lines()
            ?.filter { it.isNotBlank() } ?: emptyList()
        val pfd = try {
            val builder = Builder()
                .setSession("Internet Azad 2026")
                .addAddress("10.0.0.2", 30)
                .addRoute("0.0.0.0", 0)
                .setMtu(mtu)
            for (d in dns.ifEmpty { listOf("1.1.1.1", "8.8.8.8") }) builder.addDnsServer(d)
            when (perAppMode) {
                "only" -> {
                    for (pkg in perAppSet) {
                        if (pkg != packageName) {
                            try { builder.addAllowedApplication(pkg) } catch (_: Exception) {}
                        }
                    }
                }
                "bypass" -> {
                    builder.addDisallowedApplication(packageName)
                    for (pkg in perAppSet) {
                        if (pkg != packageName) {
                            try { builder.addDisallowedApplication(pkg) } catch (_: Exception) {}
                        }
                    }
                }
                else -> builder.addDisallowedApplication(packageName)
            }
            builder.establish()
        } catch (t: Throwable) {
            lastError = "establish failed: ${t.message ?: t.javaClass.simpleName}"
            null
        }
        if (pfd == null) {
            if (lastError == null) lastError = "establish returned null (VPN permission?)"
            // 2.14 (Item 2c) — the establish failure is a
            // dead session too: route it through coreFailed
            // so the tag/port/name are nulled, the reason
            // reaches AppLog and the history row closes —
            // the old tail left sessionTag stale here just
            // like coreFailed did. (tunPfd is null here, so
            // coreFailed's close is a no-op; the attempt
            // stamp clear is the 2.08-consistent behaviour
            // the old tail missed.)
            coreFailed(lastError ?: "establish failed")
            return false
        }
        // 2.22 (M22): close the previous TUN fd before
        // installing the new one — the old code leaked the
        // descriptor on every re-launch (the fd survived
        // until the service died).
        try { tunPfd?.close() } catch (_: Exception) {}
        tunPfd = pfd

        Thread {
            // 2.22 (H15): a stale launch thread must never
            // kill a fresh session — the generation check
            // below gates every destructive step, and the
            // failure helper only coreFaileds when this
            // thread is still the current generation.
            if (myGen != sessionGen) return@Thread
            fun failCurrent(short: String, detail: String?) {
                if (myGen == sessionGen) coreFailed(short, detail)
            }
            try {
                // 2.15 item 1 — the live session's core error-log
                // file (CoreExitReasonPure): the built config's
                // "log" section used to carry only a loglevel, so
                // the live session wrote NO core log file at all
                // and a dead core left nothing but "core exited".
                // The injection runs here, in the one place every
                // caller flows through (build / buildCustom /
                // chained configs), and never overwrites an
                // "error" path the config already carries. The
                // stale file is deleted first so the tail read at
                // failure time belongs to this session.
                val logFile = CoreExitReasonPure.liveLogFile(applicationContext.filesDir)
                coreLogFile = logFile
                CoreExitReasonPure.prepareLogFile(logFile)
                val configWithLog = CoreExitReasonPure.withErrorLog(config, logFile.absolutePath)
                val configError = CoreExitReasonPure.validateConfig(configWithLog)
                if (configError != null) {
                    val r = buildExitReason(configError = configError)
                    failCurrent(r.short, r.detail)
                    return@Thread
                }
                if (!CoreInit.init(applicationContext)) {
                    val r = buildExitReason(initError = CoreInit.lastError)
                    failCurrent(r.short, r.detail)
                    return@Thread
                }
                // Pre-stop the previous core (if any) BEFORE
                // creating the new controller — and mark its
                // instance expected: its synchronous "Core
                // stopped" status must not be read as this
                // session's death (see noteCoreStopped).
                // 2.22 (H15): re-check the generation first —
                // a newer session may have started while this
                // thread waited; its controller is not ours
                // to stop.
                if (myGen != sessionGen) return@Thread
                val prev = controller
                if (prev != null) {
                    coreStopExpectedFor = prev
                    try { prev.stopLoop() } catch (_: Throwable) {}
                }
                val c = Libv2ray.newCoreController(this)
                // 2.22 (H15): and again before installing —
                // a stale thread must never overwrite the
                // fresh session's controller.
                if (myGen != sessionGen) return@Thread
                controller = c
                coreControllerGen = sessionGen
                // 2.22 (N6): clear ONLY the pre-stop mark this
                // launch set (coreStopExpectedFor == prev) — a
                // mark for an older controller (set by a STOP /
                // onDestroy / heal whose stopLoop is still
                // hanging) must survive until its signal
                // arrives, or noteCoreStopped misreads it as
                // this session's death.
                if (coreStopExpectedFor === prev) coreStopExpectedFor = null
                c.startLoop(configWithLog, pfd.fd)
                // 2.15 — startLoop RETURNS once the core is
                // RUNNING; it does NOT block (upstream
                // AndroidLibXrayLite CoreController.doStartLoop:
                // LoadJSONConfig -> core.New -> Start() ->
                // Startup() -> OnEmitStatus "Started
                // successfully, running" -> return nil; every
                // real failure comes back as a THROWN
                // exception: "config error: ...", "core init
                // failed: ...", "startup failed: ...").
                // The 2.08 guard read the return as "the core
                // exited" and coreFailed() every healthy session
                // <1s after start — the 2.14 device log
                // (03:03-03:05, warp + 3 emergency configs, all
                // "core exited" within ~0.5s of a valid start)
                // is that guard firing, not a dying core.
                // 2.00-2.07 stayed silent here (2.6 semantics)
                // and worked. A REAL death now arrives as
                // OnEmitStatus "Core stopped" (StopLoop is its
                // only sender) via noteCoreStopped(), or as a
                // thrown exception below. There is deliberately
                // NO polling monitor: IsRunning flips only
                // inside StopLoop, which this service itself
                // drives, so polling it could never detect a
                // spontaneous death — it could only re-introduce
                // false kills. (And Shutdown() is never called
                // by this library version, so no death
                // detection may be wired to it either.)
                coreStartedAtMs = SystemClock.elapsedRealtime()
                // The thread ends here; the core lives on in
                // the Go runtime until StopLoop.
            } catch (t: Throwable) {
                val r = buildExitReason(thrown = t)
                failCurrent(r.short, r.detail)
            }
        }.start()
        return true
    }

    /** 2.11 (Task C): the config identity the probe-gated
     *  record carries, per tag — the same derivation the
     *  old session-start record used (Emergency stores no config; a chained WG session
     *  takes currentName; Chain keeps the previously
     *  proven config; anything else takes the link).
     *  2.22 (L15): the old recordServiceStart is deleted —
     *  the comment no longer names it. */
    private fun probeConfigFor(tag: String?, link: String?, name: String?): String? = when (tag) {
        "emergency" -> null
        "wireguard" -> name
        else -> link
    }

    /** 2.17 (Item C) — stamp the chained-WG traffic proof,
     *  from any of the three places that observe it (the
     *  post-launch probe thread, the watchdog loop, the heal
     *  success path). Only a live "wireguard" session can
     *  be stamped; anything else is a no-op. */
    private fun noteChainedWgTrafficProven() {
        if (sessionTag == "wireguard" && isRunning) chainedWgTrafficProven = true
    }

    /** One real-traffic check through the LIVE session:
     *  generate_204 through its SOCKS port, 200/204 =
     *  alive. False on any failure (no port, timeout,
     *  non-204) — a blip, or a dead chain. The caller
     *  needs two in a row before it heals. */
    private fun sessionTrafficAlive(): Boolean {
        val port = sessionSocksPort
        if (port <= 0) return false
        return try {
            val code = WarpIdentity.generate204ThroughSocks(port, 5000)
            code == 200 || code == 204
        } catch (_: Exception) { false }
    }

    /** 2.26 (bugs #1/#4, W4-H5) — the same real-traffic
     *  check as sessionTrafficAlive, timed: the elapsed
     *  ms of a passing generate_204 through the live
     *  session, or -1 when it does not pass. This is the
     *  ping source for sessions that carry no v2ray link
     *  (Emergency page path, chained WG) — a real measured
     *  latency through the tunnel, never invented. */
    private fun sessionTrafficPingMs(): Long {
        val port = sessionSocksPort
        if (port <= 0) return -1L
        return try {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val code = WarpIdentity.generate204ThroughSocks(port, 5000)
            if (code == 200 || code == 204) android.os.SystemClock.elapsedRealtime() - t0 else -1L
        } catch (_: Exception) { -1L }
    }

    /** 2.27 (Group A, bugs #1/#3) — the ping feed for the
     *  non-Xray VpnClientService sessions (non-Xray). The Xray sessions get their ping from
     *  the post-launch probe thread; they
     *  have no probe thread and recordProven at their
     *  proven point carries no ping, so the box showed
     *  "—" for ping for the whole session — nothing ever
     *  wrote one. Same cadence as that probe thread
     *  (first try at once, then 3 s apart for 3 tries,
     *  then one try every 15 s) and the same exit: the
     *  first timed through-tunnel generate_204
     *  re-records the proven row WITH the ping and
     *  re-stamps the exit (the engine exit can arrive
     *  late, and the tunnel probe retries inside
     *  stampExitFromTunnel). The thread dies with the
     *  session (generation + tag + [alive] guards) —
     *  never a perpetual prober. [restamp] re-stamps
     *  the engine-known exit (this engine only;
     *  has none — its country comes from the tunnel
     *  probe alone, never guessed from the provider
     *  window). */
    private fun startSessionStatsProver(method: String, alive: () -> Boolean, config: String? = null, restamp: () -> Unit = {}) {
        val gen = sessionGen
        Thread({
            try {
                var attempt = 0
                while (true) {
                    if (!isRunning || sessionGen != gen || sessionTag != method || !alive()) return@Thread
                    val ping = try { sessionTrafficPingMs() } catch (_: Exception) { -1L }
                    if (ping >= 0) {
                        // 1.5 (WARP ping): [config] is the card
                        // name the ping re-record must keep — a
                        // null here would clear it (recordProven
                        // always writes the config, value or
                        // cleared), and warp's card reconnect
                        // matches that name exactly. It
                        // passes none; it stores no config.
                        try { QuickConnect.recordProven(applicationContext, method, config, ping) } catch (_: Exception) {}
                        try { restamp() } catch (_: Exception) {}
                        try { QuickConnect.stampExitFromTunnel(applicationContext) } catch (_: Exception) {}
                        return@Thread
                    }
                    attempt++
                    try { Thread.sleep(if (attempt < 3) 3000 else 15000) } catch (_: Exception) { return@Thread }
                }
            } catch (_: Exception) {}
        }, "stats-prover-$method").apply { isDaemon = true }.start()
    }

    /** v1.8 — log helper for the guard/scout/refresh lines
     *  (the [warp] log, like the connect path). */
    private fun warpGuardLog(fa: String, en: String) {
        try { AppLog.append(applicationContext, "warp", fa, en) } catch (_: Exception) {}
    }

    /** v1.8 — LIVE SPEEDGUARD (Freeport item 3): while a WARP
     *  session is live, watch the real tunnel speed in the
     *  background. Baseline = the judge's measured speed at
     *  connect (WarpSpeedMemory); floor = max(250 KB/s, 35%
     *  of baseline); window 45 s; grace 60 s after connect.
     *  A suspect window (best burst below the floor while the
     *  tunnel is actually being used) is CONFIRMED with a
     *  1 MB probe through the session SOCKS before anything
     *  moves — a failed confirm proves nothing and refreshes
     *  nothing. A confirmed slowdown refreshes the tunnel
     *  UNDER THE SAME TUN (refreshWarpTunnel): the aether CLI
     *  restarts on the same SOCKS port with the next-best
     *  gateway while the Xray TUN service keeps running.
     *  Xray-rung sessions (MASQUE H3/H2, no aether CLI) have
     *  no live refresh — the guard monitors and logs only,
     *  and says so plainly. Cap 4 refreshes/hour. Never
     *  refreshes during a user disconnect/cancel; generation-
     *  guarded; every refresh logged. The thread dies with
     *  the session (generation + tag + isRunning guards). */
    private fun startWarpSpeedGuard() {
        val gen = sessionGen
        val ctx = applicationContext
        Thread({
            try {
                // v1.9 (fix E — SBSt): the baseline can land AFTER
                // WARP_VERIFIED — the settle-for-slow path saves it
                // in the wrapper once the connect returns, while
                // this thread starts at the verdict. Poll up to
                // ~60 s for one to appear before giving up, so a
                // tunnel still gets its guard.
                // v1.19 (audit BUG-11): a previous session's
                // baseline (>= 0) used to be read instantly and
                // FROZEN as this session's floor. The guard now
                // waits for a baseline saved AFTER this guard
                // started (this session's judge), and re-reads
                // it every loop — a value change adopts the new
                // baseline and resets the grace window.
                // v1.20 (4t4i log): the wait is 60 s, not 30 s —
                // the session baseline is measured WARM now, 30 s
                // after traffic verification (a cold number is
                // never a baseline — WarpJudgePure), and the old
                // 30 s wait ended exactly as the warm baseline
                // landed, so the guard never armed on it. The
                // settle-for-slow path that used to save the
                // baseline at connect time is deleted (v1.20).
                val guardStartMs = System.currentTimeMillis()
                var baselineKbps = try { WarpSpeedMemory.loadSessionBaseline(ctx) } catch (_: Exception) { -1.0 }
                var baselineAt = try { WarpSpeedMemory.loadSessionBaselineAt(ctx) } catch (_: Exception) { 0L }
                var waitedMs = 0L
                while (waitedMs < 60_000L) {
                    if (!isRunning || sessionGen != gen || sessionTag != "warp") return@Thread
                    val fresh = baselineKbps >= 0 && baselineAt >= guardStartMs - 2_000L
                    if (fresh) break
                    try { Thread.sleep(500) } catch (_: Exception) { return@Thread }
                    waitedMs += 500L
                    baselineKbps = try { WarpSpeedMemory.loadSessionBaseline(ctx) } catch (_: Exception) { -1.0 }
                    baselineAt = try { WarpSpeedMemory.loadSessionBaselineAt(ctx) } catch (_: Exception) { 0L }
                }
                if (baselineKbps < 0) {
                    warpGuardLog("نگهبان سرعت روشن نشد: سرعت پایه (قاضی) اندازه‌گیری نشده بود.",
                        "SpeedGuard not armed: no judge baseline was measured.")
                    return@Thread
                }
                if (baselineAt < guardStartMs - 2_000L) {
                    warpGuardLog("نگهبان سرعت با سرعت پایهٔ جلسهٔ قبل روشن شد (تازه‌ای اندازه‌گیری نشد).",
                        "SpeedGuard armed with the previous session's baseline (no fresh one was measured).")
                }
                var floorKbps = FreeportPure.speedGuardFloorKbps(baselineKbps)
                var startMs = System.currentTimeMillis()
                val samples = mutableListOf<Pair<Long, Long>>() // (atMs, downKbps)
                var lastXrayLogMs = 0L
                while (true) {
                    try { Thread.sleep(5000) } catch (_: Exception) { return@Thread }
                    if (!isRunning || sessionGen != gen || sessionTag != "warp") return@Thread
                    if (SimpleConnect.cancelled) return@Thread
                    // v1.19 (audit BUG-11): the baseline is
                    // re-read every loop — a fresh judge value
                    // (e.g. after a refresh) replaces the frozen
                    // one and resets the grace window.
                    val freshBaseline = try { WarpSpeedMemory.loadSessionBaseline(ctx) } catch (_: Exception) { -1.0 }
                    if (freshBaseline >= 0 && freshBaseline != baselineKbps) {
                        baselineKbps = freshBaseline
                        floorKbps = FreeportPure.speedGuardFloorKbps(baselineKbps)
                        startMs = System.currentTimeMillis()
                        samples.clear()
                    }
                    val now = System.currentTimeMillis()
                    val (down, _) = try { VpnNotification.currentSpeedsKbps(ctx) } catch (_: Exception) { Pair(-1L, -1L) }
                    if (down >= 0) {
                        samples += now to down
                        samples.removeAll { now - it.first > FreeportPure.SPEEDGUARD_WINDOW_MS }
                    }
                    val gracePassed = now - startMs >= FreeportPure.SPEEDGUARD_GRACE_MS
                    if (!gracePassed || samples.size < 4) continue
                    val maxSample = samples.maxOf { it.second.toDouble() }
                    val avg = samples.sumOf { it.second.toDouble() } / samples.size
                    if (!FreeportPure.speedGuardSuspect(maxSample, avg, floorKbps, true)) continue
                    // Suspect — confirm with a 1 MB probe through the live SOCKS.
                    val port = sessionSocksPort
                    if (port <= 0) { samples.clear(); continue }
                    val confirmMbps = try { SimpleConnect.measureSpeedThroughSocks(port, FreeportPure.SPEEDGUARD_CONFIRM_BYTES) } catch (_: Exception) { -1.0 }
                    val confirmKbps = confirmMbps * 1024.0
                    if (!FreeportPure.speedGuardConfirmed(confirmKbps, floorKbps)) {
                        warpGuardLog("کندی مشکوک تأیید نشد (تست تأیید: ${if (confirmKbps >= 0) "${confirmKbps.toInt()} KB/s" else "ناموفق"})؛ تونل سر جایش ماند.",
                            "Suspected slowdown NOT confirmed (confirm probe: ${if (confirmKbps >= 0) "${confirmKbps.toInt()} KB/s" else "failed"}); tunnel kept.")
                        samples.clear()
                        continue
                    }
                    // Confirmed slow. A refresh needs an aether session to restart.
                    if (!AetherBridge.isSessionRunning) {
                        if (now - lastXrayLogMs > 10 * 60 * 1000L) {
                            lastXrayLogMs = now
                            warpGuardLog("تونل کند تأیید شد (${confirmKbps.toInt()} KB/s زیر ${floorKbps.toInt()} KB/s) ولی این جلسهٔ Xray است — تازه‌سازی زنده فقط برای جلسهٔ aether ممکن است؛ تونل سر جایش ماند.",
                                "Slowdown confirmed (${confirmKbps.toInt()} KB/s below ${floorKbps.toInt()} KB/s) but this is an Xray-rung session — live refresh needs an aether session; tunnel kept.")
                        }
                        samples.clear()
                        continue
                    }
                    warpGuardLog("تونل کند تأیید شد (${confirmKbps.toInt()} KB/s زیر ${floorKbps.toInt()} KB/s)؛ تازه‌سازی زیر همان TUN…",
                        "Slowdown confirmed (${confirmKbps.toInt()} KB/s below ${floorKbps.toInt()} KB/s); refreshing under the same TUN…")
                    val ok = refreshWarpTunnel("speedguard")
                    samples.clear()
                    if (ok) {
                        // Fresh baseline + fresh grace for the new tunnel.
                        baselineKbps = try { WarpSpeedMemory.loadSessionBaseline(ctx) } catch (_: Exception) { -1.0 }
                        if (baselineKbps < 0) return@Thread
                        floorKbps = FreeportPure.speedGuardFloorKbps(baselineKbps)
                        startMs = System.currentTimeMillis()
                    } else if (!isRunning || sessionGen != gen || sessionTag != "warp") {
                        return@Thread
                    }
                }
            } catch (_: Exception) {}
        }, "warp-speedguard").apply { isDaemon = true }.start()
    }

    /** v1.8 — SEAMLESS REFRESH (the item-3 swap path, shared
     *  with the scout): restart the aether CLI on the SAME
     *  SOCKS port (1819) with the next-best gateway while the
     *  Xray TUN service keeps running — the VPN never drops,
     *  traffic only pauses for the CLI restart. [nextGateway]
     *  null picks from the speed memory / clean list. On a
     *  failed restart the PREVIOUS gateway is tried once; if
     *  that fails too the session is stopped cleanly (a
     *  black-holed TUN is worse than a visible disconnect).
     *  Capped at 4 attempts/hour; never runs during a user
     *  disconnect/cancel; generation-guarded. Returns true
     *  only when real traffic passes through the new CLI. */
    private fun refreshWarpTunnel(reason: String, nextGateway: String? = null): Boolean {
        val gen = sessionGen
        val ctx = applicationContext
        if (!isRunning || sessionTag != "warp") return false
        if (SimpleConnect.cancelled) return false
        val now = System.currentTimeMillis()
        val allowed = synchronized(warpRefreshAttempts) {
            val pruned = FreeportPure.pruneRefreshAttempts(warpRefreshAttempts, now)
            warpRefreshAttempts.clear()
            warpRefreshAttempts.addAll(pruned)
            if (!FreeportPure.refreshAllowed(warpRefreshAttempts, now)) false
            else { warpRefreshAttempts += now; true }
        }
        if (!allowed) {
            warpGuardLog("تازه‌سازی انجام نشد: سقف ۴ بار در ساعت پر شده است.",
                "Refresh skipped: the 4-per-hour cap is reached.")
            return false
        }
        val rec = try { WarpFree.loadAll(ctx).firstOrNull { it.id == WarpFree.activeId(ctx) } } catch (_: Exception) { null }
        val curGw = try { AetherBridge.lastSessionGateway } catch (_: Exception) { null }
            ?.takeIf { it.isNotBlank() } ?: rec?.gatewayIp ?: return false
        val tried = setOf(curGw)
        val next = nextGateway?.takeIf { it.isNotBlank() }
            ?: try { WarpSpeedMemory.ranked(ctx, WarpFree.loadCleanList(ctx), tried).firstOrNull() } catch (_: Exception) { null }
            ?: try { NetworkProfile.nextWarpCleanIp(ctx, NetworkProfile.currentKey(ctx), tried) } catch (_: Exception) { null }
            ?: curGw
        warpGuardLog("تازه‌سازی تونل ($reason): $curGw ← $next…",
            "Refreshing tunnel ($reason): $curGw → $next…")
        val rung = rec?.rung?.takeIf { it.isNotBlank() } ?: WarpFree.RUNG_AETHER
        fun startOne(gw: String): Boolean {
            if (!isRunning || sessionGen != gen || sessionTag != "warp") return false
            if (SimpleConnect.cancelled) return false
            // v1.12 (B): the inner WG peer is the OUTER gateway's IP —
            // the registered endpoint never handshakes. Per-gateway:
            // startOne runs for both the new gateway and the fallback.
            val goolPeer = if (rung == WarpFree.RUNG_GOOL) try { WarpFree.goolInnerPeerForGateway(WarpFree.goolIdentity, gw) } catch (_: Exception) { null } else null
            val ok = try {
                AetherBridge.startSessionTunnel(ctx, gw, log = { line -> warpGuardLog(line, line) },
                    preferCarrier = rec?.alpn, rung = rung, goolPeer = goolPeer)
            } catch (_: Exception) { false }
            if (!ok) return false
            if (!isRunning || sessionGen != gen || sessionTag != "warp") return false
            val code = try { WarpIdentity.generate204ThroughSocks(AetherBridge.SESSION_SOCKS_PORT, 5000) } catch (_: Exception) { -1 }
            return code == 200 || code == 204
        }
        if (startOne(next)) {
            // The record follows the new gateway, like the
            // connect path's in-place replacement does.
            try {
                if (rec != null && next != curGw) {
                    WarpFree.updateRecord(ctx, rec.copy(gatewayIp = next))
                    WarpFree.saveCleanGateway(ctx, next)
                }
            } catch (_: Exception) {}
            // v1.20 (item 4): NO fresh baseline here — the
            // probe right after a restart measures a COLD
            // tunnel, and a cold number is never a baseline
            // (WarpJudgePure). The pre-refresh WARM baseline
            // stays: it describes this network, which the
            // refresh did not change, and the guard re-reads
            // it every loop.
            warpGuardLog("تازه‌سازی موفق شد؛ تونل روی $next ترافیک واقعی رد می‌کند.",
                "Refresh succeeded; the tunnel passes real traffic on $next.")
            return true
        }
        // The new gateway failed — one try back on the old one.
        warpGuardLog("تازه‌سازی روی $next جواب نداد؛ برگشت به دروازهٔ قبلی $curGw…",
            "Refresh on $next failed; falling back to the previous gateway $curGw…")
        if (next != curGw && startOne(curGw)) {
            warpGuardLog("برگشت به $curGw موفق شد؛ تونل سر جایش ماند.",
                "Fallback to $curGw succeeded; the tunnel stays.")
            return true
        }
        // Both dead: stop cleanly — a black-holed TUN is worse
        // than a visible disconnect.
        warpGuardLog("تازه‌سازی و برگشت هر دو ناموفق بودند؛ جلسه متوقف شد.",
            "Refresh and fallback both failed; stopping the session.")
        try {
            val stop = Intent(ctx, VpnClientService::class.java).apply {
                action = "STOP"; putExtra("stop_gen", sessionGen)
            }
            ctx.startService(stop)
        } catch (_: Exception) {}
        return false
    }

    /** v1.8 — BACKGROUND SCOUT (Freeport item 4): while a WARP
     *  session is live AND the user's traffic is quiet (below
     *  15 KiB/s for 45 s straight), probe ONE alternative
     *  gateway via a headless Xray masque core — NEVER via
     *  the aether CLI, which would kill the live session
     *  (probeAetherOnce's own warning, 2.22 S-H3). A delay
     *  probe gates a 1 MB speed probe; a candidate that beats
     *  the live baseline by 1.5× swaps in through the item-3
     *  refresh path. Bounded: every 6 min, max 8 rounds per
     *  session, only while quiet. Every probe and every
     *  swap (or non-swap, with its reason) is logged. The
     *  thread dies with the session. */
    private fun startWarpScout() {
        val gen = sessionGen
        val ctx = applicationContext
        Thread({
            try {
                // v1.9 (fix E — SBSt): same 30 s baseline wait as
                // the guard — the settle path saves the baseline
                // after WARP_VERIFIED, so a scout that reads once
                // at start would never arm on a settled tunnel.
                var baselineKbps = try { WarpSpeedMemory.loadSessionBaseline(ctx) } catch (_: Exception) { -1.0 }
                var waitedMs = 0L
                while (baselineKbps < 0 && waitedMs < 30_000L) {
                    if (!isRunning || sessionGen != gen || sessionTag != "warp") return@Thread
                    try { Thread.sleep(500) } catch (_: Exception) { return@Thread }
                    waitedMs += 500L
                    baselineKbps = try { WarpSpeedMemory.loadSessionBaseline(ctx) } catch (_: Exception) { -1.0 }
                }
                if (baselineKbps < 0) {
                    warpGuardLog("جست‌وجوی پس‌زمینه روشن نشد: سرعت پایه (قاضی) اندازه‌گیری نشده بود.",
                        "Background scout not armed: no judge baseline was measured.")
                    return@Thread
                }
                // v1.19 (audit BUG-12): the live speed is
                // re-measured EVERY round — the old code captured
                // it once at arm time and compared every candidate
                // against a stale number.
                var liveMbps = baselineKbps / 1024.0
                var rounds = 0
                var lastRoundMs = 0L
                var quietSinceMs = -1L
                val scoutTried = mutableSetOf<String>()
                while (true) {
                    try { Thread.sleep(5000) } catch (_: Exception) { return@Thread }
                    if (!isRunning || sessionGen != gen || sessionTag != "warp") return@Thread
                    if (SimpleConnect.cancelled) return@Thread
                    val now = System.currentTimeMillis()
                    val (down, up) = try { VpnNotification.currentSpeedsKbps(ctx) } catch (_: Exception) { Pair(-1L, -1L) }
                    if (down >= 0 && up >= 0) {
                        if (down + up < FreeportPure.SCOUT_QUIET_KBPS) {
                            if (quietSinceMs < 0) quietSinceMs = now
                        } else quietSinceMs = -1L
                    }
                    val quietMs = if (quietSinceMs < 0) 0L else now - quietSinceMs
                    if (!FreeportPure.scoutQuietSatisfied(quietMs)) continue
                    if (!FreeportPure.scoutRoundDue(rounds, lastRoundMs, now)) continue
                    // One round — the live speed is measured
                    // fresh (v1.19, audit BUG-12).
                    rounds++
                    lastRoundMs = now
                    quietSinceMs = -1L
                    val liveNow = try { VpnNotification.currentSpeedsKbps(ctx).first / 1024.0 } catch (_: Exception) { -1.0 }
                    if (liveNow > 0) liveMbps = liveNow
                    scoutRound(ctx, gen, liveMbps, scoutTried)
                }
            } catch (_: Exception) {}
        }, "warp-scout").apply { isDaemon = true }.start()
    }

    /** One scout round (see startWarpScout): probe ONE
     *  alternative gateway with a headless Xray masque core
     *  and, only on a clear win, swap through the refresh
     *  path. This function NEVER calls AetherCli — the probe
     *  is a separate Xray process and the live aether CLI
     *  is untouched. Returns true when it swapped. */
    private fun scoutRound(ctx: android.content.Context, gen: Int, liveMbps: Double, scoutTried: MutableSet<String>): Boolean {
        if (!isRunning || sessionGen != gen || sessionTag != "warp") return false
        if (SimpleConnect.cancelled) return false
        val rec = try { WarpFree.loadAll(ctx).firstOrNull { it.id == WarpFree.activeId(ctx) } } catch (_: Exception) { null }
            ?: run {
                warpGuardLog("جست‌وجو رد شد: کانفیگ فعال پیدا نشد.",
                    "Scout round skipped: no active record.")
                return false
            }
        val curGw = try { AetherBridge.lastSessionGateway } catch (_: Exception) { null }
            ?.takeIf { it.isNotBlank() } ?: rec.gatewayIp
        val tried = scoutTried + curGw
        val candidate = try { WarpSpeedMemory.ranked(ctx, WarpFree.loadCleanList(ctx), tried).firstOrNull() } catch (_: Exception) { null }
            ?: try { NetworkProfile.nextWarpCleanIp(ctx, NetworkProfile.currentKey(ctx), tried) } catch (_: Exception) { null }
            ?: run {
                warpGuardLog("جست‌وجو رد شد: دروازهٔ دیگری برای تست نیست.",
                    "Scout round skipped: no other gateway to test.")
                return false
            }
        scoutTried += candidate
        warpGuardLog("جست‌وجو: تست $candidate در برابر جلسهٔ زنده…",
            "Scout: probing $candidate against the live session…")
        try { SimpleConnect.loadWarpIdentities(ctx) } catch (_: Exception) {}
        val idn = WarpFree.identity
        if (idn == null) {
            warpGuardLog("جست‌وجو رد شد: هویت وارپ بارگذاری نشد.",
                "Scout round skipped: WARP identity not loaded.")
            return false
        }
        val tempRec = rec.copy(gatewayIp = candidate)
        val outbound = try { WarpFree.masqueOutboundFor(idn, tempRec) } catch (_: Exception) { null }
        if (outbound == null) {
            warpGuardLog("جست‌وجو رد شد: ساخت outbound برای $candidate ناموفق بود.",
                "Scout round skipped: outbound build failed for $candidate.")
            return false
        }
        // Delay gate first (cheap): a dead candidate never pays for a speed probe.
        val delay = try { XraySpeedtest.measureWarpProbeOutbound(ctx, outbound, "scout-$candidate") } catch (_: Exception) { null }
        if (delay == null || delay.ms < 0) {
            warpGuardLog("جست‌وجو: $candidate جواب نداد (تأخیر رد شد).",
                "Scout: $candidate did not answer (delay probe failed).")
            return false
        }
        val candMbps = try { XraySpeedtest.measureDownloadMbpsOutbound(ctx, outbound, FreeportPure.SPEEDGUARD_CONFIRM_BYTES, 15000) } catch (_: Exception) { -1.0 }
        if (candMbps >= 0) {
            try { WarpSpeedMemory.record(ctx, candidate, candMbps * 1024.0) } catch (_: Exception) {}
        }
        val reason = FreeportPure.scoutSwapReason(candMbps, liveMbps)
        if (reason != null) {
            warpGuardLog("جست‌وجو: بدون تعویض — $candidate ${if (candMbps >= 0) "${(candMbps * 1024).toInt()} KB/s" else "ناموفق"}؛ $reason (زنده: ${(liveMbps * 1024).toInt()} KB/s).",
                "Scout: no swap — $candidate ${if (candMbps >= 0) "${(candMbps * 1024).toInt()} KB/s" else "failed"}; $reason (live: ${(liveMbps * 1024).toInt()} KB/s).")
            return false
        }
        if (!AetherBridge.isSessionRunning) {
            warpGuardLog("جست‌وجو: $candidate سریع‌تر است (${(candMbps * 1024).toInt()} KB/s در برابر ${(liveMbps * 1024).toInt()} KB/s) ولی این جلسهٔ Xray است — تعویض زنده فقط برای جلسهٔ aether ممکن است.",
                "Scout: $candidate is faster (${(candMbps * 1024).toInt()} KB/s vs ${(liveMbps * 1024).toInt()} KB/s) but this is an Xray-rung session — live swap needs an aether session.")
            return false
        }
        warpGuardLog("جست‌وجو: $candidate سریع‌تر است (${(candMbps * 1024).toInt()} KB/s در برابر ${(liveMbps * 1024).toInt()} KB/s)؛ تعویض…",
            "Scout: $candidate is faster (${(candMbps * 1024).toInt()} KB/s vs ${(liveMbps * 1024).toInt()} KB/s); swapping…")
        return refreshWarpTunnel("scout", candidate)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Explicit STOP: the activity sends this when the user
        // taps disconnect. Previously disconnect relied only on
        // stopService(), and if the service's onDestroy was
        // delayed the UI kept showing "connected" and the tap
        // looked like it did nothing. Now the service itself
        // stops the core, closes the TUN and clears the flag,
        // then stops itself.
        if (intent?.action == "STOP") {
            // v1.10: a stale STOP (sent for an older generation —
            // judge rotation, notification disconnect — delivered
            // after a newer session started) must never tear down
            // the new session. Both STOP senders stamp stop_gen
            // (SimpleConnect.stopWarpTunAttempt, VpnActionReceiver
            // notification disconnect); a STOP without the extra
            // still acts (defensive: no current sender omits it).
            // The early return skips the teardown AND stopSelf —
            // a stale STOP must not schedule this service's death
            // while a new session lives in it.
            val stopGen = intent?.getIntExtra("stop_gen", -1) ?: -1
            if (stopGen >= 0 && stopGen != sessionGen) {
                try { android.util.Log.w("VpnClientService", "Ignoring stale STOP for gen $stopGen (current gen $sessionGen)") } catch (_: Exception) {}
                return START_NOT_STICKY
            }
            // Clear the flags at once, on the main
            // thread, but stop the core in the
            // background: stopLoop can block (notably
            // for WireGuard-style cores), and blocking
            // the service's main thread hangs the whole
            // app, which is what the user reported.
            // 2.08: Monitoring session history ends HERE, with
            // the session's own section, BEFORE sessionTag is
            // nulled below — the old code relied on onDestroy(),
            // which runs after STOP already nulled the tag, so
            // end() closed whatever row was open with section
            // null. Guarded on a non-null tag: a STOP with no
            // session must never close another section's live
            // row (e.g. a WG row) through the null-section path.
            val stopTag = sessionTag
            if (stopTag != null) {
                // 2.22 (H11): a STOP ends with a real reason,
                // never "unknown" — a plain STOP is a manual
                // disconnect.
                val stopReason = intent?.getStringExtra("stop_reason")
                    ?.takeIf { it.isNotBlank() } ?: SessionReportPure.REASON_MANUAL
                try { SessionHistory.end(applicationContext, null, stopTag, stopReason) } catch (_: Exception) {}
            }
            // 2.09 — a STOP ends any attempt/session: the
            // CONNECTING stamp must not hold the card yellow.
            try { QuickConnect.clearAttemptAny(this) } catch (_: Exception) {}
            isRunning = false
            // 2.17 (Item C): the session is over — its traffic
            // proof dies with it.
            chainedWgTrafficProven = false
            lastTeardown = "STOP"
            currentName = null
            emergencyConfig = null
            currentLink = null
            sessionTag = null
            sessionSocksPort = -1
            // 1.50: a warp session may own an aether engine tunnel
            // (SOCKS 1819). Stop it with the session.
            // 1.55: the tunnel is the CLI process (no FFI
            // socket protector any more — the child
            // process's sockets are its own). No-op when
            // no aether session exists.
            // SIMPLE APP: no reviver exists, so a session-owned aether tunnel always stops here.
            try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
                        val c = controller
            val pfd = tunPfd
            controller = null
            tunPfd = null
            stopNotif()
            // 2.60: close the TUN fd HERE, on the
            // main thread, before stopping the
            // core in the background. The old order
            // closed it only after stopLoop
            // returned — and stopLoop can hang
            // (notably for a stuck WireGuard-style
            // core), so the service stopped while
            // the fd stayed open in its thread and
            // Android kept showing the VPN key
            // after a chain disconnect. Closing the
            // fd first is instant, and the core's
            // TUN reads then fail and end the core
            // on their own; stopLoop still runs
            // after, for a clean core shutdown.
            try { pfd?.close() } catch (_: Throwable) {}
            // 2.22 (N6): this stop is expected — mark the
            // instance before stopLoop, so its "Core stopped"
            // status is never read as a fresh session's death
            // (noteCoreStopped; the status can land late when
            // stopLoop hangs while a re-tap already installed
            // a new core).
            if (c != null) coreStopExpectedFor = c
            Thread {
                try { c?.stopLoop() } catch (_: Throwable) {}
            }.start()
            stopSelf()
            return START_NOT_STICKY
        }
        // 1.46: the activity's real-traffic verify passed
        // for a warp session — flip the notification from
        // "connecting" to "connected". No config extra is
        // carried, so this sits before the null-config
        // check below.
        if (intent?.action == "WARP_VERIFIED") {
            if (isRunning && sessionTag == "warp") {
                notifConnecting = false
                try {
                    VpnNotification.showConnected(this, "warp",
                        notifName ?: currentName ?: "", notifHost, currentLink)
                } catch (_: Throwable) {}
                // 1.74 (C): the real-traffic verify passed — ONLY
                // NOW does free warp become the card's last
                // connection, with the record's card name
                // ("free warp") as the config. The start hook
                // below deliberately still skips warp (1.45):
                // an unproven session must never be the last
                // method, and its "WARP::<id>" link is not a
                // display name. The WG rung has no service, so
                // its own verdict records it in WireGuardActivity.
                try { QuickConnect.recordProven(this, QuickConnect.M_WARP, currentName) } catch (_: Exception) {}
                try { QuickConnect.stampExitFromTunnel(this) } catch (_: Exception) {}
                // 1.5 (WARP ping): the box ping feed — the same
                // prover WARP uses. The immediate
                // recordProven above (no ping) stays: the box
                // turns green at once, and the prover only adds
                // the ping when one lands — ping first, then the
                // proven row re-recorded WITH that ping, then
                // the speeds baseline seeded in the restamp.
                // Its own retry loop keeps trying (3 s apart,
                // then every 15 s), so no loop is added here.
                // currentName is the card name ("free warp" /
                // "free config"); passing it through keeps the
                // prover from clearing it (see above).
                try {
                    startSessionStatsProver(QuickConnect.M_WARP, { isRunning && sessionTag == "warp" }, currentName) {
                        try { VpnNotification.currentSpeedsKbps(this) } catch (_: Exception) {}
                    }
                } catch (_: Exception) {}
                // v1.8 — the live SpeedGuard + background
                // scout (Freeport items 3+4): armed once per
                // session, only for WARP, only with a judge
                // baseline. No baseline (judge skipped) means
                // no guard — the floor needs a number, and
                // both threads say so in the log and exit.
                try {
                    if (warpGuardGen != sessionGen) {
                        warpGuardGen = sessionGen
                        startWarpSpeedGuard()
                    }
                } catch (_: Exception) {}
                try {
                    if (warpScoutGen != sessionGen) {
                        warpScoutGen = sessionGen
                        startWarpScout()
                    }
                } catch (_: Exception) {}
            }
            return START_NOT_STICKY
        }
        val config = intent?.getStringExtra("config")
        val name = intent?.getStringExtra("name")
        if (config == null) {
            // 2.08: a start with no config is a failed attempt —
            // it must not leave the card on CONNECTING for 45s.
            try { QuickConnect.clearAttemptAny(this) } catch (_: Exception) {}
            stopSelf()
            return START_NOT_STICKY
        }
        lastError = null
        lastTeardown = null
        // 2.17 (Item C): a fresh session has no traffic proof yet.
        chainedWgTrafficProven = false
        // Mark running immediately, on the main thread, so the
        // activity's disconnect check sees the true state even
        // before the core thread finishes starting.
        isRunning = true
        sessionGen++
        currentName = name
        currentLink = intent?.getStringExtra("link")
        sessionTag = intent?.getStringExtra("session_tag")
            ?: if (emergencyConfig != null) "emergency" else "v2ray"
        // 2.08: NO record here any more — this hook ran at service
        // START, before launchCore() proved anything, so a failed
        // attempt overwrote the last method (and its config) with
        // a session that never came up. The record moved to the
        // proven point below (launchCore() == true: the TUN is
        // established and the core thread is launched); the
        // service-internal state above (sessionTag / currentName /
        // currentLink) stays exactly where it is, and
        // SessionHistory.begin below stays at start too — only
        // the QuickConnect record moves. Residual gap, recorded
        // in the build record: a core that fails AFTER the TUN is
        // up (CoreInit failure in the core thread) still leaves
        // this record behind — coreFailed() does not clear the
        // card's last method, and there is no in-service "core
        // is really up" callback to record against.
        // 1.45/1.74 (C): warp is NOT recorded here — a
        // session that only just started has passed no
        // real traffic yet, and its "WARP::<id>" link
        // is not a card name. A VERIFIED warp session
        // records itself at WARP_VERIFIED above (and
        // the WG rung at its own verdict), with the
        // record's card name ("free warp"). Before
        // 1.74 the card had no warp branch at all, so
        // recording here would have fallen back to
        // Emergency on reconnect; now the branch
        // exists, but the start hook stays skipped on
        // purpose — only a proven warp is last.
        // 1.72: Monitoring session history — record the
        // session's start (section = the tag, gateway =
        // the real host from the built config JSON).
        // Pure prefs write, never throws into this path.
        try {
            SessionHistory.begin(applicationContext, sessionTag ?: "v2ray",
                currentName, SessionHistory.protocolFromLink(currentLink),
                hostFromXrayJson(config) ?: SessionHistory.gatewayFromLink(currentLink))
        } catch (_: Exception) {}
        // 2.53: remember the session's REAL socks
        // port from its own config JSON, so probes
        // never guess (or probe port 0) again.
        sessionSocksPort = try {
            val inb = org.json.JSONObject(config).optJSONArray("inbounds")
            var found = -1
            if (inb != null) {
                for (i in 0 until inb.length()) {
                    val o = inb.optJSONObject(i) ?: continue
                    if (o.optString("protocol") == "socks") { found = o.optInt("port", -1); break }
                }
            }
            found
        } catch (_: Exception) { -1 }
        // 2.26 (bug #6) — seed the speeds baseline NOW, at
        // session start, so the first CONNECTED card tick
        // already has a baseline old enough to yield real
        // up/down values instead of the ~2 s seed window.
        try { VpnNotification.currentSpeedsKbps(applicationContext) } catch (_: Exception) {}
        // Through-tunnel flag measurement: once the
        // core is up, query the connection-info URL
        // via the local socks proxy and store the
        // egress country for this config (see GeoFlag).
        Thread {
            try {
                Thread.sleep(4000)
                if (isRunning && currentLink != null) {
                    GeoFlag.measureEgress(applicationContext, currentLink)
                }
            } catch (_: Exception) {}
        }.start()
                // Ongoing status notification (with speed,
        // country and actions). Kind comes from the
        // emergency flag the activity set before
        // starting us; the name extra for emergency is
        // already the generic "اتصال اضطراری", never
        // the real config name, so nothing private leaks
        // into the notification.
        startNotif(
            if (emergencyConfig != null) "emergency"
            else if (sessionTag == "warp") "warp"
            else "v2ray",
            name, hostFromXrayJson(config)
        )
        // 2.11 (Task C, B1): the proven point is the FIRST
        // THROUGH-TUNNEL TRAFFIC, not TUN-up. launchCore()
        // == true only means the TUN is established and the
        // core thread launched — the admitted gap at :1078
        // (a core failing after TUN-up left the record
        // behind) is closed here: the record happens only
        // when sessionTrafficAlive() (generate_204 through
        // the session's own SOCKS port) succeeds, up to 3 tries
        // over ~10s, and only while this generation is still
        // the live one. A false return (establish failed)
        // records nothing, as before. Warp stays skipped
        // here (see above) — only a verified warp is last.
        // 1.5 (WARP ping): the exclusion stays — dropping
        // it is NOT safe: probeConfigFor("warp", ...) falls
        // to its else branch and returns the raw
        // "WARP::<id>" link (WarpFree.kt:234), not a display
        // name, so this thread would overwrite the card
        // name ("free warp") with that raw link. Warp's
        // ping comes from the stats prover started at
        // WARP_VERIFIED instead, not from this thread.
        // Residual edge: with no usable SOCKS port
        // (sessionSocksPort <= 0) no probe can run at all,
        // so TUN-up is the only signal and the record lands
        // there — a core failing after TUN-up then leaves
        // the row, exactly as before.
        val coreLaunched = launchCore(config)
        if (coreLaunched && sessionTag != "warp") {
            val probeGen = sessionGen
            val probeTag = sessionTag
            val probeLink = currentLink
            val probeName = currentName
            val svc = this
            Thread {
                try {
                    Thread.sleep(4000)
                    if (!isRunning || sessionGen != probeGen || sessionTag != probeTag) return@Thread
                    if (sessionSocksPort <= 0) {
                        try {
                            QuickConnect.recordProven(svc, probeTag ?: "v2ray",
                                svc.probeConfigFor(probeTag, probeLink, probeName),
                                QuickConnect.pingForLink(svc, probeLink))
                        } catch (_: Exception) {}
                        try { QuickConnect.stampExitFromTunnel(svc) } catch (_: Exception) {}
                        return@Thread
                    }
                    // 2.26 (bugs #1/#4) — the probe is UNBOUNDED
                    // now: 3 fast tries (~10 s), then one try
                    // every 15 s for the life of the session. The
                    // old thread quit after 3 tries while the
                    // page/watchdog proofs that turn buttons green
                    // run forever — traffic that first passed
                    // after ~20 s never recorded, so the box
                    // stayed yellow. One tiny generate_204 per
                    // try; the thread exits at once when the
                    // session ends. The ping is the timed probe
                    // latency when no stored link ping exists.
                    var attempt = 0
                    while (true) {
                        if (!isRunning || sessionGen != probeGen || sessionTag != probeTag) return@Thread
                        val alivePing = try { svc.sessionTrafficPingMs() } catch (_: Exception) { -1L }
                        if (alivePing >= 0) {
                            try {
                                val storedPing = QuickConnect.pingForLink(svc, probeLink)
                                QuickConnect.recordProven(svc, probeTag ?: "v2ray",
                                    svc.probeConfigFor(probeTag, probeLink, probeName),
                                    if (storedPing >= 0) storedPing else alivePing)
                            } catch (_: Exception) {}
                            // 2.17 (Item C): the chained-WG row
                            // reads this stamp — traffic really
                            // passed through this session.
                            try { svc.noteChainedWgTrafficProven() } catch (_: Exception) {}
                            try { QuickConnect.stampExitFromTunnel(svc) } catch (_: Exception) {}
                            return@Thread
                        }
                        attempt++
                        Thread.sleep(if (attempt < 3) 3000 else 15000)
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
        }

        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
        // 2.22 (H13): stop watching first — a late callback
        // must not stamp the flag after the row is closed.
        if (netCallbackRegistered) {
            try {
                getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(networkCallback)
            } catch (_: Exception) {}
            netCallbackRegistered = false
        }
        stopNotif()
        // 2.08 (Fix 7d): stop_gen race — a STOP followed by a fresh
        // start before onDestroy runs used to kill the NEW session:
        // this tail unconditionally cleared the shared statics
        // (isRunning, sessionTag, controller, tunPfd) and closed
        // whatever SessionHistory row was open. Snapshot the
        // generation (and the controller / TUN / tag) of the session
        // being destroyed at entry; the shared teardown below runs
        // only when nothing newer started since. onDestroy and
        // onStartCommand both run on the main thread, so no fresh
        // start can land between this snapshot and the teardown —
        // the only interleaving is a start that already completed
        // before onDestroy entry, which the snapshot sees. When
        // nothing changed, this behaves exactly as before.
        val destroyGen = sessionGen
        val destroyController = controller
        val destroyPfd = tunPfd
        val destroyTag = sessionTag
        // 1.72: Monitoring session history — close the
        // session (lastError = it ended in error). Only the
        // row this generation opened (its own tag): a null
        // tag after STOP must never close a newer session's row.
        // 2.22 (H13): a session that dies while the internet
        // is down ends INTERNET_LOST, not CORE_FAILURE.
        if (sessionGen == destroyGen && destroyTag != null) {
            try {
                val endReason = if (internetLostWhileLive) SessionReportPure.REASON_INTERNET_LOST else ""
                SessionHistory.end(applicationContext, lastError, destroyTag, endReason)
            } catch (_: Exception) {}
        }
        // 2.11 (Task C): onDestroy ends this generation's
        // attempt too — a stamp left by a killed process
        // must not hold the card on CONNECTING after the
        // service is gone. Generation-gated like the
        // teardown below, so a newer session is untouched.
        if (sessionGen == destroyGen) {
            try { QuickConnect.clearAttemptAny(applicationContext) } catch (_: Exception) {}
        }
        if (sessionGen == destroyGen) {
            isRunning = false
            // 2.17 (Item C): same as the STOP path — the proof
            // dies with the session it belonged to.
            chainedWgTrafficProven = false
            lastTeardown = "onDestroy"
        }
        // 1.50: same aether teardown as the STOP action.
        // SIMPLE APP: no reviver exists; the aether tunnel always stops here.
        try { AetherBridge.stopSessionTunnel() } catch (_: Exception) {}
        // v1.7 (audit): the empty `if (sessionGen ==
        // destroyGen) {}` shell above the real block was dead
        // code (a leftover) — removed; the block below is the
        // only generation-gated statics clear.
        if (sessionGen == destroyGen) {
            currentName = null
            emergencyConfig = null
            sessionTag = null
            sessionSocksPort = -1
        }
        // Only this generation's core + TUN go: a newer session
        // replaced them (identity check), so they are not ours.
        val c = if (sessionGen == destroyGen && controller === destroyController) controller else null
        val pfd = if (sessionGen == destroyGen && tunPfd === destroyPfd) tunPfd else null
        if (c != null) controller = null
        if (pfd != null) tunPfd = null
        // 2.22 (N6): this stop is expected — mark the instance
        // before stopLoop (see the STOP branch above).
        if (c != null) coreStopExpectedFor = c
        Thread {
            try { c?.stopLoop() } catch (_: Throwable) {}
            try { pfd?.close() } catch (_: Throwable) {}
        }.start()
    }

    override fun onRevoke() {
        super.onRevoke()
        lastError = "VPN permission revoked"
        // 2.22 (M24): a revoked permission is not a core
        // failure — the row ends HERE, with its own reason,
        // before stopSelf()'s onDestroy can end it as
        // CORE_FAILURE (the error text would derive that).
        // BLOCKED-PARTIAL: "permission_revoked" is not in
        // SessionReportPure's taxonomy yet (that file belongs
        // to the Monitoring group), so deriveReason still maps
        // it to CORE_FAILURE today — the call site is ready and
        // records correctly the moment the taxonomy gains
        // REASON_PERMISSION_REVOKED. See the group-D notes.
        val tag = sessionTag
        if (tag != null) {
            try { SessionHistory.end(applicationContext, lastError, tag, "permission_revoked") } catch (_: Exception) {}
        }
        stopSelf()
    }

    /** 2.15 item 1 — CORRECTED 1.48 premise: this callback
     *  does NOT carry the core's log lines in this library
     *  version. Upstream (2dust/AndroidLibXrayLite,
     *  libv2ray_main.go) sends exactly TWO strings through
     *  OnEmitStatus: "Started successfully, running" at
     *  start and "Core stopped" from StopLoop. The Xray log
     *  itself goes to the console writer (logcat), which the
     *  app cannot read — so the error-log FILE injected by
     *  launchCore (CoreExitReasonPure) is the real capture
     *  channel, and "Core stopped" is the real death signal
     *  (see noteCoreStopped). Every status line is still
     *  recorded in the ring first, whatever the tag, so the
     *  exit reason can cite it. The warp-keyword AppLog
     *  path below is kept as-is (it fires only if a future
     *  library version ever forwards MASQUE lines here).
     *  Scoped hard: only when this session IS warp, only
     *  lines containing a MASQUE keyword, consecutive
     *  duplicates skipped, everything wrapped so a
     *  logging failure can never disturb the core. */
    @Volatile private var lastWarpCoreLine: String? = null
    private val warpCoreKeywords = listOf(
        "MASQUE:", "connect-ip:", "failed to establish",
        "tunnel closed", "tunnel established",
        "server responded with", "didn't enable datagrams",
        "tunnel can only carry", "WARP needs an address",
        "no address assigned"
    )
    override fun onEmitStatus(code: Long, message: String?): Long {
        try {
            val msg = message ?: return 0
            noteCoreStatusLine(msg)
            if (msg.trim() == CoreExitReasonPure.STATUS_STOPPED) {
                noteCoreStopped()
                return 0
            }
            if (sessionTag != "warp") return 0
            if (!warpCoreKeywords.any { msg.contains(it) }) return 0
            val line = msg.trim()
            if (line.isEmpty() || line == lastWarpCoreLine) return 0
            lastWarpCoreLine = line
            val kept = if (line.length > 400) "…" + line.takeLast(400) else line
            AppLog.append(applicationContext, "warp",
                "لاگ هسته (اتصال): $kept",
                "Core log (connect): $kept")
        } catch (_: Exception) {}
        return 0
    }
    /** 2.15 item 1 — Shutdown() is NEVER called by this
     *  library version (it appears only in the
     *  CoreCallbackHandler interface; the Go side sends
     *  "Core stopped" through OnEmitStatus instead). Wired
     *  defensively to the same guarded handler, so a
     *  future library bump that does call it ends a
     *  genuinely dead session instead of leaving it
     *  green — the guard (noteCoreStopped) is what stops
     *  an unexpected call from killing a live one. */
    override fun shutdown(): Long {
        try { noteCoreStopped() } catch (_: Exception) {}
        return 0
    }
    /** The Go side calls Startup() on every healthy start
     *  (doStartLoop, just before StartLoop returns nil);
     *  the launch thread records the same instant in
     *  coreStartedAtMs, so this stays a no-op. */
    override fun startup(): Long = 0

}
