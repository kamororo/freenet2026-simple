package com.renamer

// ============================================================
// PSIPHON SERVICE — LIBRARY WIRED (v1.9, 2026-12-05)
// ============================================================
// The :psiphon service (UAC's separate-process pattern): Psiphon
// runs in its own OS process (`:psiphon`, see the manifest),
// Messenger IPC to the main process, the psiphontunnel classes
// touched ONLY from this process — the library is GPLv3 and this
// app is closed. The library is the repackaged AAR
// (psiphontunnel-2.0.39-ns.aar: `go.*` -> `pg.*`,
// libgojni.so -> libpgjni.so; see psiphon-pending/README.md).
//
// COPY SOURCES (per block, in the comments below):
//   - Config: MLM buildPsiphonConfig via PsiphonConfig.
//   - Method run: one method per run (v1.14 — the v1.9 ladder of
//     rungs A/E/D/C/P/X is DELETED; a run dials its single
//     picked method — direct / cdn / conduit — with that
//     method's MahsaNG protocol limits and its own timeout +
//     8 s watchdog, then fails honestly. No escalation.)
//   - Region phase: MLM :1310 / Asha :1569 (25 s, chained AND
//     standalone in v1.9).
//   - Chain: MLM startChainTunnel / Asha startChainTunnel —
//     UpstreamProxyURL is in the config JSON (the WARP leg is
//     raised by PsiphonConnect BEFORE this service starts, and
//     every run is chained in v1.14 — v1.21: only direct
//     chains; cdn / conduit dial direct, no upstream).
//   - TUN + tun2socks: Asha's CHAIN shape (MsnGuardVpnService
//     onConnected: "Chain: establishing VPN interface now that
//     tunnel is connected") — the TUN is created in onConnected,
//     AFTER the first tunnel is up, never before the first dial.
//     v1.9 created it first ("Asha's VPN-mode shape"); the 3bFt
//     device log proved that shape dead here: the TUN captured DNS
//     before any tunnel existed (DNS metrics resp 0/0, 55x
//     "resolve canceled") and the detached fd was never closed,
//     so the dead TUN stayed up forever. The bridge is OUR
//     Tun2proxyClient (verified: it bridges TUN ->
//     127.0.0.1:<port> (Psiphon uses port 10808).
//     No badvpn tun2socks, no extra .so.
//
// v1.12 (BSTa false-green, 2026-12-05): the library's
// "connected" is NOT green any more. BSTa showed three
// connects with 0 user bytes on both torn-down tunnels, yet
// the button went green on the status file alone. Now the
// status file says connected only after a real-traffic probe
// passes through the whole path (TUN -> tun2proxy -> SOCKS
// 10808 -> Psiphon -> WARP leg -> internet), a heartbeat
// drops green when traffic stops, and a re-connect over a
// live session tears the stale session down first (the old
// TUN fd was never closed because the run thread was
// already dead when the new start arrived — fds 145 -> 147
// -> 148 — so onStartCommand supersedes on a LIVE SESSION,
// not only on a live run).
// v1.12 (CxkM, standalone-after-scanner): direct methods never
// offer inproxy protocols (PsiphonMethodsPure cap); network
// dial failures fail a method fast (12); the last verified
// server is recorded so move-to-front can be audited.
// v1.14 (2026-12-05): the ladder is GONE — one method per run
// (direct / cdn / conduit, the stored v1.14 pin), always
// chained through the WARP leg. No remembered-rung reads or
// writes (the method is a user setting, not a remembered win);
// the last-verified-server record keeps its `rung` field, which
// now holds the method that carried the session.

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.util.Log
import ca.psiphon.PsiphonTunnel
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Psiphon in its own process. Implements the library's
 * HostService callbacks directly (MLM/Asha do the same in
 * their VpnService); the callbacks below are the library's
 * contract, copied from MLM TunnelVpnService.
 */
class PsiphonVpnService : VpnService(), PsiphonTunnel.HostService {

    companion object {
        const val MSG_START = 1
        const val MSG_STOP = 2
        private const val TAG = "PsiphonVpn"
        private const val MTU = 1500
        private const val NOTIF_ID = 3002
        private const val NOTIF_CHANNEL = "psiphon_status"
        /** Region verification wait inside onConnected (see below). */
        private const val REGION_WAIT_MS = 3_000L
        /** MLM's pause between tearing a method down and re-dialling. */
        private const val METHOD_RESTART_PAUSE_MS = 1_200L
        private const val METHOD_NONE = 0
        private const val METHOD_CONNECTED = 1
        private const val METHOD_EXITED = 2
        /** v1.11: a TUN up with no established tunnel for this long
         *  is torn down by the watchdog (log the teardown). */
        private const val TUN_WATCHDOG_MS = 10_000L
        /** v1.11: how long a fresh startTunneling waits for a
         *  previous controller's async stop() to finish (the
         *  singleton PsiphonTunnel serializes start/stop itself;
         *  past this the start proceeds and lets it throw). */
        private const val TUN_STOP_WAIT_MS = 10_000L
        /** v1.39 (F/B3): heartbeat cadence while verified — one
         *  quick traffic probe this often; freeport's SessionHealth
         *  re-probes every 15 s and 3 misses = dead
         *  (FreeportJudgePure.PROBE_EVERY_MS / TUNNEL_MISSES). The
         *  first failed probe only warns (re-probe after
         *  [HEARTBEAT_RETRY_MS]); the third consecutive failure
         *  drops green. */
        private const val HEARTBEAT_MS = 15_000L
        /** v1.12: pause after a failed heartbeat probe before the
         *  confirm-before-kill re-probe. */
        private const val HEARTBEAT_RETRY_MS = 5_000L
    }

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            // v1.19 (audit BUG-06c): MSG_STOP cancels the dial
            // synchronously (the flag waitForMethod checks), then
            // tears down — a cancel no longer waits for onDestroy.
            MSG_STOP -> { serviceCancelled = true; stopPsiphon(); true }
            else -> false
        }
    })

    /** v1.19 (audit BUG-23): the crash catcher was never installed
     *  anywhere — a main-process crash left no record (the cNBB
     *  04:08:55 relaunch is unprovable because of it). Installed
     *  first thing in every entry point of this app. */
    override fun onCreate() {
        super.onCreate()
        try { CrashCatcher.install(this) } catch (_: Exception) {}
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    // ---- HostService state ----
    /** The config JSON the library reads via getPsiphonConfig(). */
    @Volatile private var currentConfigJson: String = ""
    // v1.23 — the v1.22 `currentTargetEntryHex` field is REMOVED:
    // the sequential single-entry loop is deleted (the parallel
    // dial hands the whole filtered list to the library in one
    // startTunneling), so no run ever has a single target entry
    // any more; the last-entry recording in the tunnel judge
    // is gone with it (the last-SERVER record still works).
    @Volatile private var activeSocksPort: Int = 0
    @Volatile private var connectedRegionCode: String = ""
    @Volatile private var connectedRegionName: String = ""
    /** v1.29 (item 2): bumped by a successful live exit switch — the
     *  notification ticker drops the OLD exit's ping / speeds and
     *  re-measures at once. */
    @Volatile private var notifResetGen: Int = 0

    // ---- state (written by the run thread, read by the callbacks) ----
    @Volatile private var tunnel: PsiphonTunnel? = null
    @Volatile private var tunPfd: ParcelFileDescriptor? = null
    @Volatile private var tunFd: Int = -1
    @Volatile private var currentMethod: String = ""
    @Volatile private var wantedExit: String = ""
    /** v1.15 — the method this run must dial (the "auto" Psiphon-method test's per-attempt override);
     *  null = the stored pin. Set from the start Intent's "method_override" extra, exactly like
     *  [wantedExit], and used at BOTH method-read sites (the start step() line and the run's dial
     *  method at the config rebuild — the run rebuilds its config from the method, so the
     *  override must reach the dial, not just the log line). "auto" never reaches the service
     *  (PsiphonConnect resolves it first); sanitizeMethod guards anyway. */
    @Volatile private var methodOverride: String? = null
    /** v1.21 — the CDN provider this run must enforce (the
     *  "cdn_provider" Intent extra, exactly like
     *  [methodOverride]). The service's own prefs snapshot can
     *  hold the provider from BEFORE the user picked (the same
     *  per-process staleness that lost the method pick in
     *  BCCR), so the Intent value is authoritative and the
     *  prefs read is only the fallback. Null = no override. */
    @Volatile private var cdnProviderOverride: String? = null
    @Volatile private var stopped: Boolean = false
    @Volatile private var connected: Boolean = false
    private var runThread: Thread? = null

    // ---- v1.11: single-flight + generations (3bFt churn) ----
    /** Guards the run start/stop handshake (never held while
     *  taking methodLock/regionLock — no lock inversion). */
    private val runLock = Any()
    /** Guards stopPsiphon's check-then-set so a concurrent second
     *  stop can never re-run the teardown. */
    private val stopLock = Any()
    /** The run generation, bumped on every fresh start. A run
     *  thread / callback stamped with an older gen is stale: its
     *  fail / report / teardown is ignored (the 3bFt log's "rung
     *  C" lines during rung A were run 1's ladder, left alive by
     *  the 60 s timeout that never stopped the service, fighting
     *  run 2 over one tunnel variable, one TUN, one status file). */
    @Volatile private var runGen: Int = 0
    /** True while the live run's run thread is alive. */
    @Volatile private var runRunning: Boolean = false
    /** The gen that started the current controller (stamped in
     *  startOneTunnel, before startTunneling): callbacks from a
     *  superseded controller are ignored. */
    @Volatile private var connectedGen: Int = -1
    /** A tunnel has connected at least once in this run — the
     *  ordering gate: establishTun() refuses while this is false,
     *  so the TUN can never exist before the first onConnected. */
    @Volatile private var everConnected: Boolean = false
    /** v1.40 (#1b): the live-bytes signal was already written
     *  for this run (onBytesTransferred writes it once, the
     *  first time the live tunnel reports received > 0). Reset
     *  in startRun with the other per-run state. */
    @Volatile private var liveBytesSignalled: Boolean = false
    /** tun2proxy is bridging the TUN (a second onConnected with
     *  the TUN already up reuses it instead of rebuilding it,
     *  MLM/Asha). */
    @Volatile private var bridged: Boolean = false
    /** Set in onDestroy: a restart thread must never start a new
     *  run in a destroyed service (a disconnect that lands
     *  mid-restart would otherwise dial AFTER the disconnect). */
    @Volatile private var destroyed: Boolean = false
    /** The in-flight async controller stop (stopPsiphon's thread):
     *  a fresh startTunneling awaits it so a start never
     *  interleaves with the previous controller's stop() on the
     *  singleton PsiphonTunnel. Null when no stop is running. */
    @Volatile private var tunnelStopLatch: CountDownLatch? = null
    /** v1.12 (BSTa): green requires verified traffic — set only
     *  by the verify thread after a real probe passes, never by
     *  onConnected. The status file says connected only then. */
    @Volatile private var trafficVerified: Boolean = false
    /** v1.19 (user item 6 — live exit switching): true while a
     *  switch dial runs. The heartbeat loop skips its probes
     *  (the old controller is stopped) but keeps touching the
     *  heartbeat, and the reconcile never clears a switching
     *  session. */
    @Volatile private var switchingExit: Boolean = false
    /** v1.19 (user item 6): the switch generation — the switch
     *  thread's own staleness stamp (runGen is NOT bumped for a
     *  switch: the heartbeat loop and onConnected's gen checks
     *  must keep seeing the live run). */
    @Volatile private var switchGen: Int = 0
    /** v1.19 (audit BUG-09): the connect generation this run was
     *  started for (from the start Intent's "connect_gen" extra).
     *  A STOP whose gen does not match is stale and ignored. */
    @Volatile private var startedConnectGen: Int = -1
    /** v1.23 (Q7Hf stale-run guard): the (gen, invocation) of
     *  the run this service last ACCEPTED. A second delivery
     *  of the same start (Android redelivered invocation=4
     *  twice at 16:15:39.25 / 16:15:39.53) is a DUPLICATE and
     *  is ignored — it must never supersede the live run. */
    @Volatile private var lastStartedGen: Int = -1
    @Volatile private var lastStartedInvocationId: Long = 0L

    // ---- v1.43 (B11/S5): the auto ladder's in-service redial ----
    /** This run was started as a ladder step that must HOLD the TUN +
     *  notification on failure (a next step follows). */
    @Volatile private var ladderHoldThisRun: Boolean = false
    /** The next start's hold flag (read in onStartCommand, applied in
     *  startRun). */
    @Volatile private var pendingLadderHold: Boolean = false
    /** The gen whose failure is being held (-1 = none). */
    @Volatile private var heldGen: Int = -1
    /** The gen handed off to an in-place redial (its run must exit
     *  without tearing anything down). */
    @Volatile private var handoffGen: Int = -1
    /** startRun keeps the held TUN for this run (redial in place). */
    @Volatile private var keepTunThisRun: Boolean = false
    /** The ladder step's notification text («در حال امتحان Fastly (۳/۵)…»). */
    @Volatile private var ladderNotifText: String = ""
    /** (S9) the chain leg's SOCKS for this run ("" = the fixed 1819). */
    @Volatile private var legSocks: String = ""
    /** (B14) the invocation the CURRENT run was started for — stamped on
     *  its teardown marker. */
    @Volatile private var runInvocationId: Long = 0L
    /** (B14) onDestroy runs its teardown once. */
    private val destroyOnce = java.util.concurrent.atomic.AtomicBoolean(false)
    /** v1.19 (audit BUG-05): the teardown worker thread — the
     *  supersede path joins it (not just the run thread) before
     *  a new run starts, so no stale teardown can close the new
     *  run's TUN fd. */
    @Volatile private var teardownThread: Thread? = null
    /** v1.19 (audit BUG-05): the fd captured at teardown start —
     *  closeTunFd closes ONLY this fd, never whatever tunFd has
     *  become since (a new run's fd). */
    @Volatile private var teardownFd: Int = -1
    /** v1.19 (audit BUG-07): the teardown's start time — a
     *  connected| verdict written after it is a resurrect and is
     *  discarded. */
    @Volatile private var teardownStartMs: Long = 0L
    /** v1.19 (audit BUG-06c): the service-local cancel flag, set
     *  by MSG_STOP — waitForMethod and the dial check it, so a
     *  cancel lands synchronously instead of waiting for the
     *  watchdog. */
    @Volatile private var serviceCancelled: Boolean = false
    /** v1.19 (user item 7): the last onBytesTransferred write
     *  (throttled — the callback fires constantly). */
    @Volatile private var lastBytesWriteMs: Long = 0L
    /** v1.28 (item 15): the latest byte totals for the live
     *  notification (set on EVERY callback, not throttled). */
    @Volatile private var totalSent: Long = -1L
    @Volatile private var totalReceived: Long = -1L
    /** v1.41 (6RyQ): library-counted port-forward bytes received
     *  since this run's tunnel connected (sum of the per-period
     *  BytesTransferred deltas). The judge never calls a tunnel
     *  DEAD while this is >= JudgeEvidencePure.LIVE_RX_FLOOR_BYTES. */
    @Volatile private var rxSinceConnect: Long = 0L
    @Volatile private var notifTicker: Thread? = null
    /** v1.33 (user 14:10: the notification stayed after disconnect):
     *  every notify() and the teardown's removal run under [notifLock];
     *  once [notifSuppressed] is set by a teardown no tick (2 s stats,
     *  10 s ping, switch refresh) may post again. */
    private val notifLock = Any()
    @Volatile private var notifSuppressed: Boolean = false
    /** v1.33: true once startForeground succeeded (log m6rC era: the
     *  manifest type connectedDevice lacked its prerequisite permission on
     *  Android 14+, startForeground threw, and the live notification was a
     *  plain notify() that stopForeground could never remove). */
    @Volatile private var isForegroundNow: Boolean = false

    private fun postNotif(n: Notification) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            synchronized(notifLock) {
                if (NotifPostGatePure.mayPost(notifSuppressed, stopped, trafficVerified)) nm.notify(NOTIF_ID, n)
            }
        } catch (_: Throwable) {}
    }

    /** v1.33: remove this service's notification for good (logged). */
    private fun removeNotif(why: String) {
        synchronized(notifLock) { notifSuppressed = true }
        try { notifTicker?.interrupt() } catch (_: Throwable) {}
        try {
            stopForeground(Service.STOP_FOREGROUND_REMOVE)
        } catch (_: Throwable) {}
        isForegroundNow = false
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            synchronized(notifLock) { nm.cancel(NOTIF_ID) }
        } catch (_: Throwable) {}
        log("Psiphon notification removed ($why) — stopForeground(REMOVE) + cancel $NOTIF_ID; no later tick may re-post it")
    }
    /** v1.12 (CxkM item 4): network-dial failures in the current
     *  method (fail-fast) + in the whole run (the final reason). */
    private val methodFailures = PsiphonMethodsPure.RungFailureCounter()
    // v1.33 (log m6rC): ONE candidate in the iterator (a Bunny pick: 475 -> 1)
    // was re-dialled ~once a second for the whole budget (meek 404 / closed).
    private val singleServerFailFast = SingleServerFailFastPure()
    @Volatile private var runNetworkFailures: Int = 0
    @Volatile private var singleServerFailed: Boolean = false
    /** v1.12 (CxkM item 3): the server this run connected to
     *  (library diagnosticID, from the ConnectedServer notice) —
     *  recorded on verify so the next run can check whether the
     *  library moved it to front. */
    @Volatile private var connectedDiagnosticId: String = ""
    /** v1.12: the connected server's protocol token (SSH / OSSH /
     *  FRONTED-MEEK-OSSH / …), parsed from the same
     *  ConnectedServer notice; "" when the line names none. */
    @Volatile private var connectedProtocol: String = ""
    /**
     * v1.16 (item 6c): the winning candidate's CDN fields,
     * parsed from the same ConnectedServer notice. The library
     * logs the dial's meek address + SNI + fronting provider
     * ID there — the ONLY place they appear (the 1000+ line
     * CandidateServers JSON lists them for every candidate,
     * never for the winner). "" when the dial was not fronted.
     * Last-wins: only the winning candidate's line carries
     * "ConnectedServer:", so the last parse is the winner.
     */
    @Volatile private var connectedMeekDial: String = ""
    @Volatile private var connectedMeekSni: String = ""
    @Volatile private var connectedFrontingId: String = ""
    @Volatile private var connectedDnsPreresolved: String = ""
    /**
     * v1.25 (item 4) — diagnosticID -> the preresolved IP that
     * candidate dialled (from its ConnectingServer JSON's
     * DNSPreresolved). Latest-wins per ID: the SAME ID recurs
     * with DIFFERENT preresolved IPs across candidates (NQ67:
     * U7zyrnXe with 167.82.143.254, 151.101.1.0, 199.232.128.0),
     * so only the most recent mapping is meaningful when the
     * "failed to connect to <id>" line arrives. Bounded (64):
     * a dial has at most ~dozens of live candidates, and the map
     * is per-run (cleared in startRun with the other connected*
     * fields). Accessed only on the library callback thread.
     * v1.35 (item B) — the population was FIXED: the v1.25 code
     * only read ConnectedServer lines (the winner), so a
     * candidate that never connected never entered the map and
     * "failed to connect to <id>" found no IP (0 "meek failure"
     * lines in logs c6Fc + mW6B). The map is now filled from
     * ConnectingServer lines (see onDiagnosticMessage).
     */
    private val diagnosticIpById = LinkedHashMap<String, String>()
    /** v1.35 (item B) — diagnosticID -> the (preresolved IP,
     *  meek host) pair that candidate dialled (from its
     *  ConnectingServer JSON's DNSPreresolved + meekDialAddress
     *  host). Same latest-wins / 64 bound / per-run clearing as
     *  [diagnosticIpById]; the pair-failure hook reads it. */
    private val diagnosticPairById = LinkedHashMap<String, Pair<String, String>>()
    /** v1.25 (item 8) — the region wait is over (the region
     *  arrived, or REGION_WAIT_MS expired). The traffic-verify
     *  thread waits for this before writing `connected|`, so the
     *  probe can run IN PARALLEL with the wait (see onConnected).
     *  Set on the onConnected thread after the wait; the verify
     *  thread also bounds its own wait (REGION_WAIT_MS + 5 s) so
     *  it can never hang if that thread dies. */
    @Volatile private var regionWaitDone: Boolean = false
    /** v1.16 (item 1/6c): the exit IP the library reports via
     *  onClientAddress ("Psiphon exit IP:...") — used by the
     *  main process's exit stamp as a backstop. */
    @Volatile private var connectedExitIp: String = ""

    /**
     * The method's wait gate. The run thread waits on [methodLock]
     * for one method's verdict; onConnected / onExiting /
     * onUpstreamProxyError set [methodResult] and notify. [waitingForMethod]
     * is the guard against a LATE onExiting (from a tunnel we already
     * tore down) being mistaken for the current method's verdict: the
     * callbacks only report while a wait is actually pending.
     */
    private val methodLock = Object()
    @Volatile private var methodResult: Int = METHOD_NONE
    @Volatile private var waitingForMethod: Boolean = false
    private val regionLock = Object()

    /** v1.33 (user 14:08: «قطع» / «اتصال مجدد» did nothing on the
     *  Psiphon notification): the buttons target THIS service — it is the
     *  running, foreground process the notification belongs to — instead
     *  of a cold start of VpnActionService in the main process (MIUI /
     *  Android 14+ could drop that start silently). This service logs the
     *  tap, forwards it to VpnActionService (main process: the full proven
     *  disconnect / the reconnect with the home settings) and, for «قطع»,
     *  stops Psiphon HERE itself when the main process did not within
     *  [NotifActionPure.DISCONNECT_WATCHDOG_MS] or the forward failed. */
    private fun notifActionPending(action: String, requestCode: Int): android.app.PendingIntent {
        val i = Intent(this, PsiphonVpnService::class.java).setAction(action)
        return android.app.PendingIntent.getService(this, requestCode, i,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
    }

    private fun handleNotifAction(action: String) {
        val live = trafficVerified || tunFd >= 0 || tunnel != null
        val label = NotifActionPure.label(action)
        log("Notification action received in :psiphon: $label (session ${if (live) "live" else "not live"}, foreground=$isForegroundNow)")
        val forward = NotifActionPure.forwardAction(action)
        val forwarded = try {
            val fi = Intent(this, VpnActionService::class.java).setAction(forward)
                .putExtra(NotifActionPure.EXTRA_SOURCE, NotifActionPure.SOURCE_PSIPHON)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(fi) else startService(fi)
            true
        } catch (t: Throwable) {
            log("Notification action $label: forward to the main process FAILED (${t.javaClass.simpleName}: ${t.message?.take(120)})")
            false
        }
        if (forwarded) log("Notification action $label: forwarded to the main process (VpnActionService $forward)")
        if (action == NotifActionPure.PSIPHON_NOTIF_DISCONNECT) {
            if (!forwarded || !live) {
                localNotifDisconnect(label, if (!forwarded) "the forward failed" else "no live session")
            } else {
                Thread({
                    try { Thread.sleep(NotifActionPure.DISCONNECT_WATCHDOG_MS) } catch (_: InterruptedException) {}
                    if (NotifActionPure.localStopNeeded(forwarded, stopped)) {
                        localNotifDisconnect(label, "the main process did not stop Psiphon within ${NotifActionPure.DISCONNECT_WATCHDOG_MS / 1000}s")
                    }
                }, "psiphon-notif-watchdog").apply { isDaemon = true }.start()
            }
        } else if (!forwarded) {
            log("Notification action $label: the reconnect needs the main process — opening the app")
            try {
                startActivity(Intent(this, SimpleHomeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Throwable) {}
        }
    }

    private fun localNotifDisconnect(label: String, why: String) {
        log("Notification action $label: stopping Psiphon in :psiphon itself ($why)")
        try { PsiphonConnect.clearStatus(this) } catch (_: Throwable) {}
        try { PsiphonConnect.deleteHeartbeat(this) } catch (_: Throwable) {}
        if (stopped) removeNotif("notification disconnect, nothing left running") else stopPsiphon()
        try { stopSelf() } catch (_: Throwable) {}
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == NotifActionPure.PSIPHON_NOTIF_DISCONNECT || intent?.action == NotifActionPure.PSIPHON_NOTIF_RECONNECT) {
            handleNotifAction(intent.action ?: "")
            return START_NOT_STICKY
        }
        if (intent?.action == "STOP") {
            // v1.19 (audit BUG-09): a STOP whose gen does not
            // match the run this service started for is STALE —
            // a newer connect has started since — and is ignored.
            val stopGen = intent.getIntExtra("stop_gen", -1)
            if (stopGen >= 0 && startedConnectGen >= 0 && stopGen != startedConnectGen) {
                log("Psiphon STOP ignored — stale gen $stopGen (current run gen $startedConnectGen)")
                return START_NOT_STICKY
            }
            stopPsiphon()
            return START_NOT_STICKY
        }
        if (intent?.action == "SWITCH_EXIT") {
            // v1.19 (user item 6 — live exit switching): the new
            // region dials with the TUN + bridge still up. Never
            // tears the TUN down; a failed switch leaves the old
            // session for the main process's revert dial.
            val newExit = intent.getStringExtra("exit") ?: ""
            val switchConfig = intent.getStringExtra("config_json") ?: ""
            val switchId = intent.getLongExtra("switch_id", 0L)
            // v1.21: the switch's provider rides this Intent too —
            // read it here (this branch returns before the normal
            // start's method/provider read below).
            cdnProviderOverride = intent.getStringExtra("cdn_provider")
                ?.let { PsiphonMethodsPure.sanitizeCdnProvider(it) }
            Thread({
                switchExitRun(newExit, switchConfig, switchId)
            }, "psiphon-switch").apply { isDaemon = true; start() }
            return START_NOT_STICKY
        }
        val configJson = intent?.getStringExtra("config_json") ?: run {
            // Fresh run: the service log file is truncated here so
            // the main process's drain never replays a previous
            // run's lines (see PsiphonConnect.drainServiceLog).
            try { serviceLogFile().delete() } catch (_: Exception) {}
            log("Psiphon service start — no config_json, nothing to start")
            fail("no config_json — nothing to start")
            stopSelf()
            return START_NOT_STICKY
        }
        wantedExit = intent.getStringExtra("exit") ?: ""
        // v1.15: the "auto" test dials one concrete method per attempt; the override rides the
        // Intent (see PsiphonConnect.startService). sanitizeMethod guards the "auto" case.
        methodOverride = intent.getStringExtra("method_override")
            ?.let { PsiphonMethodsPure.sanitizeMethod(it) }
        cdnProviderOverride = intent.getStringExtra("cdn_provider")
            ?.let { PsiphonMethodsPure.sanitizeCdnProvider(it) }
        // v1.19 (audit BUG-09 + slice 3 Q1): stamp the connect
        // generation + invocation id this run was started for,
        // and log them — a second concurrent start can never
        // hide in the log again.
        val startGen = intent.getIntExtra("connect_gen", -1)
        val startInvocationId = intent.getLongExtra("invocation_id", 0L)
        // v1.23 — the STALE-RUN GUARD (Q7Hf): accept this start
        // ONLY when its (gen, invocation) matches the main
        // process's current-run descriptor. Android redelivered
        // a STALE start intent first under the edge tap (the
        // service ran the OLD Fastly run's entries) and
        // delivered invocation=4 TWICE (16:15:39.25 /
        // 16:15:39.53). A stale start is ignored entirely — it
        // never dials, never kills anything, never impersonates
        // the current run. A duplicate of the run already
        // started is ignored the same way. The guards log into
        // the EXISTING file (no truncate here — truncating
        // would delete the live run's evidence).
        val runDescriptor = try { PsiphonConnect.readCurrentRun(this) } catch (_: Exception) { null }
        if (!PsiphonRunGuardPure.isCurrentStart(runDescriptor, startGen, startInvocationId)) {
            log("Psiphon service start IGNORED — stale start (gen=$startGen invocation=$startInvocationId; " +
                "current run gen=${runDescriptor?.gen} invocation=${runDescriptor?.invocationId}) — the live run is untouched")
            return START_NOT_STICKY
        }
        if (PsiphonRunGuardPure.isDuplicateStart(lastStartedGen, lastStartedInvocationId, startGen, startInvocationId)) {
            log("Psiphon service start IGNORED — duplicate start for the run already started (gen=$startGen invocation=$startInvocationId) — the live run is untouched")
            return START_NOT_STICKY
        }
        lastStartedGen = startGen
        lastStartedInvocationId = startInvocationId
        // v1.43 (read only for an accepted start) (B11/S5, S9): the ladder flags + the chain leg's SOCKS.
        val ladderRedial = intent.getBooleanExtra(LadderHoldPure.EXTRA_REDIAL, false)
        pendingLadderHold = intent.getBooleanExtra(LadderHoldPure.EXTRA_HOLD, false)
        ladderNotifText = intent.getStringExtra(LadderHoldPure.EXTRA_NOTIF_TEXT) ?: ""
        legSocks = intent.getStringExtra(LadderHoldPure.EXTRA_LEG_SOCKS) ?: ""
        startedConnectGen = startGen
        // Fresh run: truncate the service log file HERE (after
        // the guards, before any accepted-run logging): v1.22
        // truncated AFTER the invocation line, deleting that
        // line from the file — Q7Hf's edge run has no
        // invocation line at its start (it only surfaces at
        // 16:16:47.06, from the redelivery), which hid the
        // stale-start evidence.
        try { serviceLogFile().delete() } catch (_: Exception) {}
        log("Psiphon service start — invocation=$startInvocationId gen=$startGen")
        currentConfigJson = configJson
        startForegroundQuietly()
        // The chain composition is logged by PsiphonConnect (the
        // single mode line); this service logs the method-level
        // events only, so the mode line is never emitted twice.
        // step() is also the START HEARTBEAT the main process
        // waits for: if this line never lands in the file, the
        // process died at launch (see PsiphonConnect's 5 s warn).
        // v1.21: the chain is per-method (direct chains, cdn /
        // conduit dial direct) and the method is the stored
        // v1.14 pin — both are named here so the device log
        // proves them.
        val method = methodOverride ?: try { PsiphonOptions.psiphonMethod(this) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT }
        step("Psiphon service start — method=$method " +
            (if (method == PsiphonMethodsPure.METHOD_DIRECT) "(chained via WARP leg)" else "(direct dial, no WARP leg)") +
            ", exit=${wantedExit.ifBlank { "auto" }}")
        // v1.17 (open question — the BCCR double start): log the
        // startId + flags so the next device log shows whether a
        // second start was a system redelivery (START_FLAG_REDELIVERY
        // / START_FLAG_RETRY) or a second startService request.
        // The service returns START_NOT_STICKY and has no self-start
        // code, so a redelivery flag here would itself be the story.
        log("Psiphon service start — startId=$startId flags=$flags" +
            (if ((flags and START_FLAG_REDELIVERY) != 0) " (REDELIVERY)" else "") +
            (if ((flags and START_FLAG_RETRY) != 0) " (RETRY)" else ""))
        // v1.11 SINGLE-FLIGHT (3bFt churn), v1.12 BSTa widened:
        // a second start while a run runs supersedes it — the
        // old run is torn down and its gen invalidated BEFORE the
        // new run starts, so two runs can never fight over
        // one tunnel variable, one TUN, one status file. v1.12:
        // the check is a LIVE SESSION, not only a live run —
        // after a successful connect the run thread is DEAD,
        // so the old `runThread?.isAlive` check passed while a
        // TUN (fd 145 in BSTa) and its tun2proxy were still up;
        // the new run then bridged a second TUN nobody read and
        // went green on 0 bytes. A live session is: connected,
        // bridged, a TUN fd open, or a controller held. The
        // teardown (tunnel.stop() blocks) runs off the main
        // thread; the new run starts only after the old
        // thread is gone.
        val oldRun: Thread?
        synchronized(runLock) { oldRun = runThread?.takeIf { it.isAlive } }
        val liveSession = connected || bridged || tunFd >= 0 || tunnel != null
        if (LadderHoldPure.mayRedialInPlace(ladderRedial, tunFd, bridged, connected, stopped, destroyed)) {
            // v1.43 (B11/S5): the next auto-ladder step — the TUN (fd
            // kept), the foreground notification and the service stay;
            // only the previous step's CONTROLLER is replaced. No
            // teardown, no "notification removed", no failed| status
            // between steps (audit §1b item 8).
            val oldGen = runGen
            log("Psiphon service: ladder redial IN PLACE — TUN fd $tunFd + notification kept, " +
                "previous controller (gen $oldGen${if (heldGen == oldGen) ", held" else ", still dialling"}) replaced")
            handoffGen = oldGen
            heldGen = -1
            synchronized(methodLock) { methodLock.notifyAll() }
            Thread({
                val t = tunnel
                tunnel = null
                if (t != null) {
                    log("Psiphon method $currentMethod: stopping controller for the ladder redial (library stop follows)")
                    try { t.stop() } catch (_: Exception) {}
                }
                try { oldRun?.join(5_000) } catch (_: InterruptedException) {}
                startRun(configJson, keepTun = true)
            }, "psiphon-ladder-redial").start()
            return START_NOT_STICKY
        }
        if (oldRun != null || liveSession) {
            log("Psiphon service start — superseding the previous run " +
                "(run alive=${oldRun != null}, live session: connected=$connected " +
                "bridged=$bridged tunFd=$tunFd tunnel=${if (tunnel != null) "live" else "null"}; old gen=$runGen)")
            Thread({
                teardownPsiphon(stopService = false)
                try { oldRun?.join(5_000) } catch (_: InterruptedException) {}
                // v1.19 (audit BUG-05): join the TEARDOWN worker
                // too — the old code joined only the run thread,
                // so a stale teardown could close the NEW run's
                // TUN fd after startRun.
                try { teardownThread?.join(5_000) } catch (_: InterruptedException) {}
                startRun(configJson)
            }, "psiphon-restart").start()
        } else {
            startRun(configJson)
        }
        return START_NOT_STICKY
    }

    /**
     * Spawn the run for one connect (runLock held by the caller
     * or uncontended on the first start): bump the generation,
     * reset every piece of per-run state (a stale currentMethod /
     * methodResult / waiting flag is what the 3bFt log read as
     * "rung C" during rung A), and start the thread. Never called
     * for a destroyed service (see [destroyed]).
     */
    private fun startRun(configJson: String, keepTun: Boolean = false) {
        val myGen: Int
        synchronized(runLock) {
            if (destroyed) {
                log("Psiphon start refused — the service is destroyed (a disconnect landed mid-restart)")
                return
            }
            // Airtight single-flight: a run may only spawn when
            // none is alive. The restart path joins the old thread
            // first, so this normally passes; if the join timed out
            // (old run stuck in a blocking library call) the new
            // start is dropped rather than dialling alongside it —
            // the main process's timeout surfaces that, and a later
            // tap starts clean.
            if (runThread?.isAlive == true) {
                log("Psiphon start refused — a run is still running (join timed out, dropping this start)")
                return
            }
            runGen++
            myGen = runGen
            // Fresh-run reset: the old run's state must not leak
            // into the new one.
            // v1.12 BSTa — defensive leak-close: a live TUN must
            // never survive into a fresh run. teardownPsiphon
            // (supersede path above, or the previous run's own
            // stop) normally closed it; if it did not — or a path
            // skipped teardown entirely — the fd is still open
            // here (BSTa: 145 -> 147 -> 148, never a close line).
            // Close it HERE, with its tun2proxy, and log it, so
            // the next device log proves the close between
            // re-connects. tunPfd/tunFd are NOT reset in the block
            // below — this close is the only place that resets
            // them on this path.
            // v1.43 (B11/S5): a ladder redial keeps the held TUN.
            keepTunThisRun = keepTun && tunFd >= 0 && !bridged
            ladderHoldThisRun = pendingLadderHold
            heldGen = -1
            runInvocationId = lastStartedInvocationId
            if (keepTunThisRun) {
                log("Psiphon start — ladder redial keeps TUN fd $tunFd (no close, no rebuild)")
            }
            if (tunFd >= 0 && !keepTunThisRun) {
                val leakedFd = tunFd
                log("Psiphon start — stale TUN fd $leakedFd still open at fresh-run start " +
                    "(leak close, BSTa); closing it and its tun2proxy before the new run")
                try { Tun2proxyClient.stop(this) } catch (_: Exception) {}
                // v1.19 (audit BUG-05): close ONLY the captured
                // fd — the live-field read could close a new
                // run's fd after a supersede.
                closeTunFd(leakedFd)
            }
            stopped = false
            // v1.33: a new run may post its notification again.
            synchronized(notifLock) { notifSuppressed = false }
            connected = false
            everConnected = false
            bridged = false
            trafficVerified = false
            // v1.18 (the button bug): a stale heartbeat file
            // from a previous run must not survive into the
            // new one — liveness is re-proven at traffic
            // verification, never inherited.
            try { PsiphonConnect.deleteHeartbeat(this) } catch (_: Exception) {}
            // v1.40 (#1): the same for the judge signals — a
            // stale judging / live-bytes file from a previous
            // run must not extend a new tier's deadline (the
            // wait loop matches on gen + invocation, but a
            // clean start never leaves the old files around).
            try { PsiphonConnect.deleteJudgeSignals(this) } catch (_: Exception) {}
            liveBytesSignalled = false
            // v1.41: byte totals are per run (accumulated deltas).
            totalSent = -1L
            totalReceived = -1L
            rxSinceConnect = 0L
            runNetworkFailures = 0
            singleServerFailed = false
            connectedDiagnosticId = ""
            connectedProtocol = ""
            // v1.16 (item 6c): the winner's CDN fields are
            // per-run too — a stale meek address would lie
            // about the next run's dial.
            connectedMeekDial = ""
            connectedMeekSni = ""
            connectedFrontingId = ""
            connectedDnsPreresolved = ""
            connectedExitIp = ""
            // v1.25 (items 4+8): the per-run demotion map and the
            // region-wait flag reset with the run.
            diagnosticIpById.clear()
            diagnosticPairById.clear()
            regionWaitDone = false
            methodFailures.reset()
            singleServerFailFast.reset()
            methodResult = METHOD_NONE
            waitingForMethod = false
            currentMethod = ""
            activeSocksPort = 0
            connectedRegionCode = ""
            connectedRegionName = ""
            tunnel = null
            runRunning = true
            runThread = Thread({
                // True only when the run ended with a CONNECTED
                // verdict (the session lives on in onConnected's
                // bridge — the finally must NOT tear it down just
                // because `connected` is still false while the
                // bridge runs).
                var verdictConnected = false
                try { verdictConnected = runMethod(configJson, myGen) } catch (t: Throwable) {
                    Log.e(TAG, "run threw: ${t.message}")
                    failRun(myGen, "run error: ${t.message}")
                } finally {
                    // A run that ended without a CONNECTED
                    // verdict must leave no TUN behind — unless a
                    // newer run has already taken over (gen), in
                    // which case hands off entirely. stopPsiphon
                    // is idempotent; on the failure paths fail()
                    // already called it, so this is the backstop
                    // for the paths that return bare (stopped,
                    // superseded, exception).
                    // v1.43 (B11/S5): a held step failure or a run handed off to
                    // an in-place redial keeps the TUN for the next step.
                    if (myGen == runGen && !verdictConnected && heldGen != myGen && handoffGen != myGen) stopPsiphon()
                    synchronized(runLock) { if (runGen == myGen) runRunning = false }
                }
            }, "psiphon-run").apply { start() }
        }
    }

    /** A VpnService that holds a TUN must be foreground, or the
     *  platform kills it once the app leaves the foreground. The
     *  notification is minimal and never throws: a refused
     *  startForeground must not kill the connect itself. */
    private fun startForegroundQuietly() {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    NOTIF_CHANNEL, "Psiphon", NotificationManager.IMPORTANCE_LOW,
                )
                nm.createNotificationChannel(ch)
            }
            // v1.19 (audit BUG-55): the notification is no longer
            // a dead end — it opens the home activity and offers
            // Disconnect (which stops Psiphon for real via
            // VpnActionReceiver, audit BUG-02). The text is updated
            // on connect (see updateForegroundNotification).
            val homeIntent = android.content.Intent(this, SimpleHomeActivity::class.java).apply {
                flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val homePending = android.app.PendingIntent.getActivity(
                this, 0, homeIntent,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
            // v1.28 (item 15): the buttons run in VpnActionService
            // (main process, foreground) — they work with the app closed.
            val disconnectPending = notifActionPending(NotifActionPure.PSIPHON_NOTIF_DISCONNECT, 11)
            val notif = Notification.Builder(this, NOTIF_CHANNEL)
                .setContentTitle(AppLanguage.v2rayT(this, "سایفون", "Psiphon"))
                .setContentText(ladderNotifText.ifBlank { AppLanguage.v2rayT(this, "در حال اتصال…", "Connecting…") })
                .setSmallIcon(R.drawable.ic_stat_vpn)
                .setLargeIcon(VpnNotification.notifLargeIcon(this))
                .setContentIntent(homePending)
                .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                    AppLanguage.v2rayT(this, NotifTextPure.ACTION_DISCONNECT_FA, "Disconnect"), disconnectPending)
                .setOngoing(true)
                .build()
            var lastErr: Throwable? = null
            for (type in FgsTypePure.psiphonTypeOrder(Build.VERSION.SDK_INT)) {
                try {
                    when (type) {
                        FgsTypePure.TYPE_CONNECTED_DEVICE ->
                            startForeground(NOTIF_ID, notif, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
                        FgsTypePure.TYPE_SPECIAL_USE ->
                            startForeground(NOTIF_ID, notif, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                        else -> startForeground(NOTIF_ID, notif)
                    }
                    isForegroundNow = true
                    log("Psiphon notification: foreground service started (type $type)")
                    lastErr = null
                    break
                } catch (t: Throwable) {
                    lastErr = t
                    log("Psiphon notification: startForeground type $type refused (${t.javaClass.simpleName}: ${t.message?.take(160)})")
                }
            }
            if (lastErr != null) {
                Log.w(TAG, "startForeground refused: ${lastErr.message}")
                log("Psiphon notification: NOT foreground — posted as a plain notification (removed by cancel at teardown)")
                synchronized(notifLock) { notifSuppressed = false }
                try { nm.notify(NOTIF_ID, notif) } catch (_: Throwable) {}
            }
        } catch (t: Throwable) {
            Log.w(TAG, "startForeground refused: ${t.message}")
        }
    }

    /** v1.28 (item 15) — the persistent connection notification:
     *  title = the connected exit country (flag + name) and the
     *  method (وارپ + سایفون / سایفون + akamai …), text = live
     *  ↓ / ↑ speed (from this service's own byte totals) and the
     *  ping (a generate_204 round trip through the live SOCKS,
     *  every 10 s); buttons «قطع» and «اتصال مجدد». Updated every
     *  2 s while the session is live; ends with the teardown. */
    private fun startNotifTicker() {
        if (notifTicker?.isAlive == true) return
        val t = Thread({
            var prevSent = -1L
            var prevRecv = -1L
            var prevAt = 0L
            var down = -1L
            var up = -1L
            var ping = -1L
            var lastPingAt = 0L
            var seenResetGen = notifResetGen
            while (!stopped && !destroyed && trafficVerified) {
                if (seenResetGen != notifResetGen) {
                    // v1.29 (item 2): a live switch landed — nothing of
                    // the old exit may show (ping re-measured now).
                    seenResetGen = notifResetGen
                    down = -1L; up = -1L; ping = -1L; lastPingAt = 0L
                    prevAt = 0L
                }
                val now = System.currentTimeMillis()
                val s = totalSent
                val r = totalReceived
                if (prevAt > 0) {
                    val d = NotifTextPure.rateKbps(prevRecv, r, now - prevAt)
                    val u = NotifTextPure.rateKbps(prevSent, s, now - prevAt)
                    if (d >= 0) down = d
                    if (u >= 0) up = u
                }
                prevSent = s; prevRecv = r; prevAt = now
                if (now - lastPingAt >= NotifTextPure.PING_EVERY_MS) {
                    lastPingAt = now
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    val ok = try { quickProbe() } catch (_: Throwable) { false }
                    if (ok) ping = android.os.SystemClock.elapsedRealtime() - t0
                }
                if (notifSuppressed || stopped || !trafficVerified) break
                try { postNotif(buildLiveNotification(down, up, ping)) } catch (_: Throwable) {}
                try { Thread.sleep(NotifTextPure.TICK_MS) } catch (_: InterruptedException) { break }
            }
        }, "psiphon-notif")
        t.isDaemon = true
        notifTicker = t
        t.start()
    }

    private fun buildLiveNotification(downKbps: Long, upKbps: Long, pingMs: Long): Notification {
        val fa = !AppLanguage.isEnglish(this)
        val code = connectedRegionCode
        val flag = if (code.isNotBlank()) try { GeoFlag.flagEmoji(code) } catch (_: Throwable) { "" } else ""
        val name = connectedRegionName.ifBlank { code }
        val part = try { ConnectTracePure.frontingPartName(connectedFrontingId, connectedMeekSni) } catch (_: Throwable) { "" }
        val method = if (fa) {
            HomeMethodLabelPure.livePsiphonLabel(currentMethod, part, cdnProviderOverride ?: PsiphonMethodsPure.CDN_AUTO)
        } else when (currentMethod) {
            PsiphonMethodsPure.METHOD_DIRECT -> "WARP + Psiphon"
            PsiphonMethodsPure.METHOD_CDN -> if (part.isNotBlank()) "Psiphon + $part" else "Psiphon CDN"
            else -> "Psiphon"
        }
        val homeIntent = android.content.Intent(this, SimpleHomeActivity::class.java).apply {
            flags = android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val homePending = android.app.PendingIntent.getActivity(this, 0, homeIntent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, NOTIF_CHANNEL)
            .setContentTitle(NotifTextPure.title(flag, name, method, fa))
            .setContentText(NotifTextPure.body(downKbps, upKbps, pingMs, fa))
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setLargeIcon(VpnNotification.notifLargeIcon(this))
            .setContentIntent(homePending)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel,
                if (fa) NotifTextPure.ACTION_DISCONNECT_FA else "Disconnect",
                notifActionPending(NotifActionPure.PSIPHON_NOTIF_DISCONNECT, 11))
            .addAction(android.R.drawable.ic_popup_sync,
                if (fa) NotifTextPure.ACTION_RECONNECT_FA else "Reconnect",
                notifActionPending(NotifActionPure.PSIPHON_NOTIF_RECONNECT, 13))
            .build()
    }

    /**
     * The run (v1.14 — the ladder is DELETED). One method per
     * run: the stored v1.14 pin (direct / cdn / conduit) dials
     * once, with that method's MahsaNG protocol limits
     * (PsiphonConfig.buildConfigJsonForRung), its own timeout
     * (methodTimeoutSeconds) and a watchdog (timeout + 8 s).
     * onExiting fails the run at once — there is no next rung
     * to escalate to; the user picks another method, or auto
     * picks again. The upstream is ALWAYS the WARP leg
     * (socks5://127.0.0.1:1819 for direct; blank — direct dial —
     * no upstream — for cdn / conduit, v1.21).
     *
     * v1.39 (B1) — this ORDERING changed: the TUN is now built
     * in startOneTunnel BEFORE the dial (MahsaNG's TUN-first
     * shape, setVpnMode(true)). The v1.11 failure mode (a TUN up
     * with no tunnel — DNS into a TUN nothing read yet, a
     * detached fd never closed) is guarded by the teardown
     * instead: a failed dial's TUN is torn down by failRun ->
     * stopPsiphon, and startRun leak-closes any leftover, so a
     * TUN up with no tunnel never survives into the next run.
     * Returns true only when the method connected (the run
     * thread's finally tears the run down otherwise).
     *
     * REGION (v1.9-fix): the wanted exit is a SERVER FILTER on
     * the method's config (EgressRegion) — the dial starts at
     * once with its normal budget. The old 25 s region phase
     * (first dial at 25 s, then the same dial again unfiltered)
     * is deleted: the device log read it as a pre-dial wait and
     * the user cancelled inside it.
     */
    /** v1.21 — the CDN provider this run enforces, for [method]:
     *  the Intent override wins, the (possibly stale) prefs are
     *  the fallback. Non-cdn methods have no provider pick. */
    private fun providerForMethod(method: String): String =
        if (method == PsiphonMethodsPure.METHOD_CDN) {
            cdnProviderOverride
                ?: try { PsiphonOptions.cdnProvider(this) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO }
        } else {
            PsiphonMethodsPure.CDN_AUTO
        }

    /** v1.21 — the visible failure reason for a provider pick
     *  with zero working candidates (log + failed| status):
     *  names the provider, never falls back. Null when the
     *  pick is auto / edge (those fall back to another exit,
     *  as before). */
    private fun providerFailReason(provider: String, method: String, region: String): String? {
        if (method != PsiphonMethodsPure.METHOD_CDN) return null
        if (provider == PsiphonMethodsPure.CDN_AUTO || provider == PsiphonMethodsPure.CDN_EDGE) return null
        val display = PsiphonMethodsPure.providerDisplayName(provider)
        return if (provider == PsiphonMethodsPure.CDN_BUNNY) {
            // v1.23: the bundled list IS the live snapshot
            // (475 entries, 1 Bunny-fronted, b-cdn.net, US) —
            // this failure only ever means the LOADED list
            // carries no Bunny entry (a rotated snapshot, or
            // the refresh did not download). Never "not a
            // provider".
            "No Bunny-fronted servers in the loaded server list — the bundled live snapshot carries 1, so the loaded list has rotated or the refreshed list did not download"
        } else {
            "No dialable servers for CDN provider $display (method=cdn region=${region.ifBlank { "auto" }}) — not dialling another provider or the WARP chain"
        }
    }

    private fun runMethod(fallbackConfigJson: String, myGen: Int): Boolean {
        // v1.23 — NO run-anchored loop deadline any more: the
        // v1.22 sequential loop is deleted, and with it the
        // loop deadline (run-start + method timeout) whose
        // stale anchor let an attempt die the same second it
        // started (Q7Hf L285: "no verdict in 20s" 0.1 s after
        // ConnectingServer). The dial's deadline is anchored
        // at THIS dial's own start (see waitForMethodUntil
        // below) — never at a value a stale run could have
        // expired already.
        // 1. Server entries (MLM passes the whole file as one
        //    string to startTunneling; ours is the same text).
        //    NO TUN EXISTS YET (see the KDoc above): the dial
        //    below runs SOCKS-only, so DNS resolves direct.
        val allEntries = PsiphonConfig.serverEntries(this)
        if (allEntries.isEmpty()) {
            failRun(myGen, "no server entries (bundled list missing)")
            return false
        }
        // v1.21 — the dial's entries are provider-FILTERED here
        // (the enforcement choke point): a Fastly pick hands
        // startTunneling Fastly-fronted entries ONLY. The method
        // is resolved below, so the filter uses the provider for
        // THIS run's method (non-cdn passes through untouched).
        val entries = PsiphonConfigPure.filterEntriesForDial(
            allEntries,
            methodOverride ?: PsiphonOptions.psiphonMethod(this),
            cdnProviderOverride ?: try { PsiphonOptions.cdnProvider(this) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO })
        // v1.23 — the entries text is built from the DIAL's
        // ordered list (below, after the method is resolved):
        // for cdn that is candidatesForDial (provider +
        // region + last-verified first); direct / conduit use
        // the filtered list as-is.
        step("Psiphon: ${entries.size} server entries loaded" +
            (if (entries.size != allEntries.size) " (provider filter: ${allEntries.size} -> ${entries.size})" else "") +
            " — TUN-first (v1.39: the TUN is created in startOneTunnel before the dial)")
        // v1.12 CxkM item 3 — move-to-front audit: name the last
        // server that carried a VERIFIED session, so a later
        // "moved-to-front 0" in the diagnostics is checkable
        // against it (the library owns the datastore; this log
        // is the evidence whether the win persisted).
        val lastServer = try { PsiphonConnect.readLastServer(this) } catch (_: Exception) { null }
        if (lastServer != null) {
            // v1.23 — the "hoping the library moves it to front"
            // line is DEAD: there is no caller-supplied
            // move-to-front API, and "moved-to-front 0" counts
            // only persisted dial-parameter records. The cdn
            // dial no longer relies on the library's affinity
            // slot at all — the last-verified ENTRY is put
            // first in this run's candidate order explicitly
            // (candidatesForDial move-to-front, the v1.21
            // shape), and the last-verified SERVER record
            // below is only the audit evidence.
            val lastEntry = try { PsiphonConnect.readLastEntry(this) } catch (_: Exception) { null }
            log("Psiphon: last verified server ${lastServer.id} (${lastServer.region}, " +
                "${lastServer.protocol.ifBlank { "?" }}, method ${lastServer.rung})" +
                if (lastEntry != null) " — its entry is first in this run's candidate order (move-to-front, explicit)" else " — no last-verified entry on record, so this run's candidate order has no explicit first entry")
        } else {
            log("Psiphon: no previously verified server on record")
        }
        // v1.12 CxkM item 1 — stale-TUN guard before any dial: no
        // TUN may exist at run start (v1.39: the TUN is built in
        // startOneTunnel, before the dial — a TUN here means the
        // previous run's dial failed or its teardown did not run;
        // close it (and its tun2proxy) now, so no dial or DNS can
        // be swallowed by a dead interface. The dial itself is protected
        // (bindToDevice) and bypasses the TUN by construction — the
        // guard is for device DNS and for a readable log.
        if (tunFd >= 0 && !switchingExit && !keepTunThisRun) {
            log("Psiphon: stale TUN fd $tunFd still up at run start — closing it before dialling")
            try { Tun2proxyClient.stop(this) } catch (_: Exception) {}
            closeTunFd()
        }

        // 2. The method: the run's override (the "auto" test's per-attempt method) wins over the
        // stored v1.14 pin, sanitized (unknown pins fall back to direct — a bad pref can never
        // leave the run with no method at all). A reconnect keeps the method the attempt
        // started with, because the override is per-run, not per-dial.
        val method = methodOverride ?: PsiphonOptions.psiphonMethod(this)
        currentMethod = method
        // The wanted exit rides as a filter on the method's
        // config (v1.9-fix — no region phase, no 25 s wait).
        val egress = PsiphonMethodsPure.egressForRung(wantedExit)
        val timeoutSeconds = PsiphonMethodsPure.methodTimeoutSeconds(method)
        // v1.21 — the upstream is per-method: the WARP leg for
        // direct, NOTHING for cdn / conduit (direct dial).
        val provider = providerForMethod(method)
        // v1.24 (Bug 1, NQ67) — the datastore this dial reads:
        // derived from the SAME (method, provider) as the main
        // process (pure function — the two sides must agree),
        // read-only here (mkdirs only; the main process wiped
        // the isolated dir fresh before startService). Device
        // evidence of isolation: a Bunny pick must log
        // psiphon_data_cdn_bunny, a Fastly pick
        // psiphon_data_cdn_fastly, an Akamai pick
        // psiphon_data_cdn_akamai — and the iterator must then
        // carry ONLY that provider's frontingProviderID.
        try {
            val dataRoot = PsiphonConfig.dataRootDirectory(this, method, provider)
            val suffix = PsiphonConfigPure.isolatedDataRootSuffix(method, provider)
            log("Psiphon datastore: $dataRoot" +
                if (suffix != null) " (isolated — only ${PsiphonMethodsPure.providerDisplayName(provider)} entries can enter this datastore)"
                else " (shared datastore)")
        } catch (_: Exception) {}
        val upstream = PsiphonConfigPure.upstreamForMethod(method, legSocks.ifBlank { PsiphonConnect.WARP_LEG_SOCKS })
        // v1.23 — the DIAL's ordered entries: cdn orders the
        // filtered list (provider + region + last-verified
        // first, the same pure function and inputs as the main
        // process, so both agree deterministically); direct /
        // conduit use the filtered list as-is.
        val dialEntries: List<String> = if (method == PsiphonMethodsPure.METHOD_CDN) {
            val lastEntry = try { PsiphonConnect.readLastEntry(this) } catch (_: Exception) { null }
            val ordered = try {
                PsiphonConfigPure.candidatesForDial(allEntries, method, provider, egress, lastEntry)
            } catch (_: Exception) { emptyList() }
            // v1.26 (CDN-edge bug, rdbx) — the edge pick dials
            // only the entries whose fronting provider has an edge
            // IP in the Intent config's preresolved map: the SAME
            // pure restriction the main process applied before it
            // wrote the run descriptor (so the entry-set tripwire
            // below still matches). No map key = never dialled
            // (the library would resolve the meek host over live
            // DNS — the silent fall to Akamai fronting).
            val base = if (PsiphonMethodsPure.sanitizeCdnProvider(provider) == PsiphonMethodsPure.CDN_EDGE &&
                fallbackConfigJson.isNotBlank()) {
                // v1.28 (item 8): the SAME strict edge rule as the main
                // process (EdgeStrictPure — no Akamai/Fastly/Bunny front).
                // v1.42: no edge-fronted entry in the list -> the same
                // EdgeFallbackPure rule as the main process.
                if (EdgeFallbackPure.noEdgeFrontedEntries(ordered))
                    EdgeFallbackPure.edgeDialEntries(ordered, PsiphonConfigPure.preresolvedProviderKeys(fallbackConfigJson))
                else EdgeStrictPure.edgeDialEntries(ordered,
                    PsiphonConfigPure.preresolvedProviderKeys(fallbackConfigJson))
            } else ordered
            // v1.45 (Fix 1): a winner direct dial — the Intent
            // config carries TargetServerEntry (the winner's entry
            // hex); the dial uses ONLY that entry, validated
            // against this run's own provider+region-filtered
            // list (a stale/forged target falls back to the
            // normal list). The entry-set tripwire below then
            // compares 1 == 1.
            val targetEntry = if (fallbackConfigJson.isNotBlank())
                PsiphonConfigPure.targetServerEntryOf(fallbackConfigJson) else null
            if (targetEntry != null && targetEntry in base) {
                log("Psiphon winner direct dial: single-entry dial (target from the Intent config)")
                listOf(targetEntry)
            } else base
        } else entries
        val entriesText = dialEntries.joinToString("\n").trim()
        // v1.23 — the ENTRY-SET TRIPWIRE: this start must carry
        // the CURRENT run's entries (provider + count + first
        // entry, per the descriptor the main process wrote
        // before startService). A start that passes the (gen,
        // invocation) check but carries another run's entries
        // fails LOUDLY here instead of dialling them (Q7Hf:
        // the stale Fastly start dialled 1 entry under an edge
        // tap). Direct / conduit compare against the filtered
        // list (their descriptor entry count is entries.size).
        val runDescriptor = try { PsiphonConnect.readCurrentRun(this) } catch (_: Exception) { null }
        if (!PsiphonRunGuardPure.entrySetMatches(
                runDescriptor, provider, dialEntries.size,
                dialEntries.firstOrNull()?.take(16) ?: "")) {
            failRun(myGen, "stale run — this start's entry set does not match the current run " +
                "(provider=${PsiphonMethodsPure.providerDisplayName(provider)}, entries=${dialEntries.size}, " +
                "descriptor provider=${runDescriptor?.provider}, entries=${runDescriptor?.entryCount}) — not dialling")
            return false
        }
        step("Psiphon method: ${PsiphonMethodsPure.methodLabel(method)} ($method)" +
            (if (egress.isNotBlank()) " — preferred country $egress (server filter)" else "") +
            (if (method == PsiphonMethodsPure.METHOD_CDN) " — CDN provider ${PsiphonMethodsPure.providerDisplayName(provider)}" else "") +
            (if (upstream.isBlank()) " — direct dial, no upstream proxy" else " — upstream $upstream") +
            " — ${timeoutSeconds}s budget")
        if (stopped || myGen != runGen) return false

        // v1.19 — the zero-candidate defensive check (the main
        // process already checks, but a stale start must never
        // dial an empty iterator either): no dialable servers
        // for this method + region in the loaded list means the
        // dial would loop until the watchdog — fail fast.
        // v1.21: a specific provider pick names the provider in
        // the failure (never a silent switch to another one).
        val dialableHere = try {
            PsiphonConfigPure.dialableCount(entries, method, egress)
        } catch (_: Exception) { -1 }
        if (dialableHere == 0) {
            val reason = providerFailReason(provider, method, egress)
                ?: "No dialable servers for method=$method region=${egress.ifBlank { "auto" }} in ${entries.size} entries — not dialling"
            failOrHold(myGen, reason)
            return false
        }

        // 3. The dial.
        // v1.19 (audit BUG-18): the Intent config is AUTHORITATIVE.
        // The old code rebuilt the config from the :psiphon
        // process's own prefs — a cache that can hold the method /
        // provider / SNI / edge-lists from BEFORE the user picked
        // (the BCCR log: stored cdn, the service ran direct) — and
        // the rebuild also substituted the method timeout (45/60/90 s)
        // for the main process's 120 s establish timeout. The
        // rebuild now runs ONLY when the Intent carried no config
        // (a start with no config_json cannot reach here — it fails
        // in onStartCommand — so this is a backstop, never the path).
        val configJson = if (fallbackConfigJson.isNotBlank()) {
            fallbackConfigJson
        } else try {
            PsiphonConfig.buildConfigJsonForRung(
                this, upstream, method, egress, timeoutSeconds,
                providerOverride = provider,
            )
        } catch (t: Throwable) {
            Log.w(TAG, "method config rebuild failed, using connect-time config: ${t.message}")
            fallbackConfigJson
        }
        currentConfigJson = configJson
        // v1.19 (audit BUG-45): the pool size + tactics are logged
        // from the config ACTUALLY dialled (parsed back from the
        // JSON), not from this process's own prefs — the old line
        // reported intent, not the dialled JSON. The EgressRegion
        // + EstablishTunnelTimeoutSeconds are logged the same way.
        try {
            val poolMatch = Regex("ConnectionWorkerPoolSize\":(\\d+)").find(configJson)
            val poolSize = poolMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: if (PsiphonOptions.optimizedMode(this)) PsiphonConfigPure.OPTIMIZED_WORKER_POOL_SIZE else PsiphonConfigPure.CONNECTION_WORKER_POOL_SIZE
            val egressMatch = Regex("EgressRegion\":\"([^\"]*)\"").find(configJson)
            val timeoutMatch = Regex("EstablishTunnelTimeoutSeconds\":(\\d+)").find(configJson)
            log("Psiphon config (dialled): ConnectionWorkerPoolSize=$poolSize, " +
                "EgressRegion=${egressMatch?.groupValues?.getOrNull(1) ?: "?"} " +
                "(wanted ${egress.ifBlank { "auto" }}), " +
                "EstablishTunnelTimeoutSeconds=${timeoutMatch?.groupValues?.getOrNull(1) ?: "?"}")
        } catch (_: Exception) {}
        // v1.23 — ALL methods dial the same way now: ONE
        // startTunneling over the ordered entries (parallel
        // establishment, the v1.21 shape, peak 12). The v1.22
        // sequential single-entry loop (runCdnDirectAttempts,
        // TargetServerEntry) is DELETED: it capped peak
        // concurrent establish tunnels at 1 (Q7Hf: "peak
        // concurrent establish tunnels: 1" in every attempt,
        // vs 12 in v1.21's win) and its run-anchored loop
        // deadline let a stale run's attempt die the same
        // second it started. The provider filter stays REAL —
        // only the picked provider's entries are passed.
        // The dial's deadline is anchored at THIS dial's own
        // start (dialStartedAtMs + watchdog) — never at a
        // run-anchored value.
        val dialStartedAtMs = System.currentTimeMillis()
        val started = startOneTunnel(entriesText, myGen)
        if (!started) {
            // startTunneling threw before any watchdog existed:
            // without stopping here the service would sit on
            // "Connecting…" forever with a live TUN and no tunnel
            // behind it (MLM startPsiphonTunnel catch). (v1.11:
            // there is no TUN yet at this point at all.)
            failOrHold(myGen, "Psiphon could not start (method $method)")
            return false
        }

        // Wait for the verdict: onConnected, onExiting, or the
        // watchdog (method timeout + 8 s grace, MLM armLadderTimer).
        // v1.23: the watchdog is anchored at THIS dial's own
        // start (attemptDeadlineMs) — a stale run's deadline
        // can never truncate it.
        val watchdogMs = (timeoutSeconds +
            PsiphonMethodsPure.WATCHDOG_GRACE_SECONDS) * 1_000L
        val dialDeadlineMs = PsiphonRunGuardPure.attemptDeadlineMs(dialStartedAtMs, watchdogMs)
        val verdict = waitForMethodUntil(dialDeadlineMs, myGen)
        // v1.43 (B11/S5): handed off to an in-place ladder redial —
        // the redial thread stops this controller; nothing else here.
        if (handoffGen == myGen) return false
        // Gen first (see the dial above): a superseded run
        // must hand off WITHOUT failing — its stopOneTunnel
        // would kill the new run's tunnel.
        if (myGen != runGen) return false
        if (stopped) return false
        if (verdict == METHOD_CONNECTED) {
            // onConnected bridged the TUN and wrote the status;
            // the service now just stays up. The run thread
            // ends here — a later tunnel death arrives via
            // onExiting and stops the service from there.
            step("Psiphon run done — method $method is carrying the tunnel")
            return true
        }

        // Method dead (onExiting, upstream error, or watchdog):
        // tear down ONLY the controller. A watchdog expiry with
        // NO callback at all is logged as such — it is the
        // "never dialled" evidence. There is no next method to
        // escalate to inside this run (v1.14: one method per run).
        if (verdict == METHOD_NONE) {
            // v1.23: log the ACTUAL elapsed seconds, never the
            // slice/budget length — Q7Hf's "no verdict in 20s"
            // was logged 0.1 s after ConnectingServer (a stale
            // run cut short), and the label hid it.
            log("Psiphon method $method: watchdog expired after ${PsiphonRunGuardPure.elapsedSeconds(dialStartedAtMs, System.currentTimeMillis())}s " +
                "(budget ${watchdogMs / 1000}s) with no onConnected/onExiting from the library — no dial verdict arrived")
        } else {
            log("Psiphon method $method exited — no escalation (one method per run)")
        }
        step("Psiphon method $method failed")
        stopOneTunnel(myGen)
        if (stopped || myGen != runGen) return false
        // v1.12 CxkM item 4 — a dead run fails with its real
        // reason, not a generic shrug: when the run's
        // network-dial failures say the network itself blocks
        // the chain's Psiphon leg, say so (the run IS chained
        // in v1.14 — there is no standalone dial left to blame,
        // and no "turn on the WARP chain" hint to give).
        val networkHint = if (runNetworkFailures > 0) {
            " — the Psiphon leg failed $runNetworkFailures× with network errors " +
            "(unreachable / refused / timeout): this network appears to block " +
            "Psiphon servers through the WARP leg; try another method, Wi-Fi or another SIM"
        } else ""
        if (singleServerFailed) {
            failOrHold(myGen, "the only dialable server (single server) kept failing on this CDN path (meek closed / HTTP error) — rotating")
            return false
        }
        failOrHold(myGen, "No Psiphon method connected on this network" +
            (if (egress.isNotBlank()) " with preferred exit $egress (try auto exit)" else "") +
            networkHint +
            " — try Wi-Fi or another SIM")
        return false
    }

    /** One attempt: TUN first (v1.39, MahsaNG), then new tunnel
     *  in VPN mode (setVpnMode(true) — the TUN is bridged by us,
     *  in onConnected, MLM). Returns false when startTunneling
     *  itself throws or this ladder is stale. */
    private fun startOneTunnel(entriesText: String, myGen: Int): Boolean {
        if (myGen != runGen) return false
        // Serialize with an in-flight async controller stop: the
        // singleton PsiphonTunnel's start/stop are synchronized,
        // but a fresh startTunneling must not interleave with the
        // previous controller's stop() unwinding.
        try {
            val latch = tunnelStopLatch
            if (latch != null && latch.count > 0) {
                val cleared = latch.await(TUN_STOP_WAIT_MS, TimeUnit.MILLISECONDS)
                if (!cleared) {
                    log("Psiphon: previous controller stop still running after " +
                        "${TUN_STOP_WAIT_MS / 1000}s — starting anyway (the library serializes start/stop)")
                }
            }
        } catch (_: InterruptedException) {
            return false
        }
        if (myGen != runGen) return false
        return try {
            // v1.39 (B1/B11) — TUN FIRST, MahsaNG verbatim
            // (PsiphonVpnService.kt:194-219): the TUN is built
            // BEFORE startTunneling, with setVpnMode(true) — with
            // setVpnMode(false) the library dialled before Android
            // recognised us as a VPN, so protect()/socket bypass
            // may have been no-ops during our dial. The TUN values
            // are MahsaNG's (UdpGwPure): 10.0.0.1/24, DNS = the
            // tun2socks gateway 10.0.0.2, MTU 1500, session
            // "Psiphon Tunnel". A failed dial's TUN is torn down
            // by failRun -> stopPsiphon, and startRun leak-closes
            // any leftover — a TUN up with no tunnel never
            // survives into the next run. The SSL_CERT_DIR setenv
            // (Asha's — MahsaNG has none) is removed.
            if (tunFd < 0) {
                if (!establishTun()) return false // fail() already called inside
            }
            methodResult = METHOD_NONE
            waitingForMethod = true
            // Stamp the controller's gen BEFORE startTunneling:
            // every callback from here on belongs to this gen.
            connectedGen = myGen
            val t = PsiphonTunnel.newPsiphonTunnel(this)
            t.setVpnMode(true)
            tunnel = t
            step("Psiphon dialling method $currentMethod (startTunneling, ${entriesText.length} chars of server entries)…")
            t.startTunneling(entriesText)
            log("Psiphon tunnel starting (method $currentMethod)…")
            true
        } catch (t: Throwable) {
            waitingForMethod = false
            // The CLASS matters as much as the message: a
            // NoClassDefFoundError / UnsatisfiedLinkError here
            // means the repackaged library (pg.* / libpgjni.so)
            // did not load — a message alone can be empty.
            val why = "${t.javaClass.simpleName}: ${t.message}"
            Log.e(TAG, "startTunneling failed: $why")
            log("Psiphon startTunneling failed (method $currentMethod): $why")
            false
        }
    }

    /** Wait for this method's verdict, up to [watchdogMs] from
     *  NOW. A supersede (gen change) ends the wait at once —
     *  otherwise a stale run would sit here until the watchdog
     *  after its run was already replaced (its `stopped` flag
     *  was reset for the new run, so only the gen tells it it
     *  is stale). */
    /** v1.19 (audit BUG-06c): the wait exits on the service-local
     *  cancel too — a cancel used to wait out the whole watchdog
     *  (the stop only arrived via onDestroy's teardown, async).
     *  MSG_STOP sets serviceCancelled synchronously. */
    private fun waitForMethod(watchdogMs: Long, myGen: Int): Int =
        waitForMethodUntil(System.currentTimeMillis() + watchdogMs, myGen)

    /** v1.23 — the same wait, against an ABSOLUTE deadline
     *  anchored at the attempt's own start (see
     *  [PsiphonRunGuardPure.attemptDeadlineMs]): the caller
     *  computes deadline = attempt start + budget, so a stale
     *  run's deadline can never truncate a new attempt's wait.
     *  [waitForMethod] above is the relative form (deadline =
     *  call time + budget — the call IS the attempt start). */
    private fun waitForMethodUntil(deadlineMs: Long, myGen: Int): Int {
        synchronized(methodLock) {
            while (methodResult == METHOD_NONE && !stopped && !serviceCancelled && myGen == runGen && handoffGen != myGen) {
                val remaining = deadlineMs - System.currentTimeMillis()
                if (remaining <= 0) break
                try { methodLock.wait(250) } catch (_: InterruptedException) { break }
            }
            waitingForMethod = false
            return methodResult
        }
    }

    /** Tear down only the controller (MLM escalateLadder). The
     *  TUN (v1.39: built before the dial) is torn down by the
     *  run's fail/teardown, never here — stop() blocks until the
     *  Go controller has fully unwound, so this runs on the run
     *  thread, never the UI. The method line above the library's
     *  own "stopping Psiphon library" line names the caller: that
     *  string lives in the repackaged wrapper
     *  (ca.psiphon.PsiphonTunnel.stopPsiphon(), javap-verified),
     *  so every such line in the next device log IS one of our
     *  stop() calls. */
    private fun stopOneTunnel(myGen: Int) {
        if (myGen != runGen) return
        val t = tunnel
        tunnel = null
        if (t != null) {
            log("Psiphon method $currentMethod: stopping controller (library stop follows)")
            try { t.stop() } catch (_: Exception) {}
        }
        try { Thread.sleep(METHOD_RESTART_PAUSE_MS) } catch (_: InterruptedException) {}
    }

    /** Report a method verdict to the waiting run thread. Only
     *  while a wait is actually pending (see [waitingForMethod]). */
    private fun reportMethod(result: Int) {
        if (!waitingForMethod) return
        synchronized(methodLock) {
            if (methodResult == METHOD_NONE) {
                methodResult = result
                methodLock.notifyAll()
            }
        }
    }

    // ---- HostService callbacks (MLM TunnelVpnService, copied) ----

    override fun getContext(): Context = this

    override fun getPsiphonConfig(): String = currentConfigJson

    /** The native lib is the repackaged one (libpgjni.so). The
     *  repackage renamed the load name in the class files, but the
     *  mapping is enforced here too, so a stale "gojni" can never
     *  ask the linker for Xray's library. */
    override fun loadLibrary(name: String?) {
        val lib = if (name.isNullOrBlank() || name == "gojni") "pgjni" else name
        System.loadLibrary(lib)
    }

    override fun bindToDevice(fd: Long) {
        if (!protect(fd.toInt())) {
            throw PsiphonTunnel.Exception("protect(fd=$fd) failed")
        }
    }

    override fun onListeningSocksProxyPort(port: Int) {
        // A superseded controller's port must never be bridged.
        if (connectedGen != runGen) return
        activeSocksPort = port
        log("Psiphon SOCKS proxy listening on port $port")
    }

    override fun onListeningHttpProxyPort(port: Int) {
        // v1.17 item 8(c): log the CONFIGURED port next to the
        // actual one. The library binds LocalHttpProxyPort only
        // when LAN sharing sets it in the config; with LAN sharing
        // OFF it picks a RANDOM port (46043, 45089 in the device
        // log — that is EXPECTED, not a bug). With LAN sharing ON
        // the two must match — the device test for that is in the
        // v1.17 record.
        val configured = try { PsiphonOptions.httpPort(this) } catch (_: Exception) { -1 }
        log("Psiphon HTTP proxy listening on port $port (LAN sharing; configured $configured)")
        // v1.19 (audit BUG-24): the ACTUAL port is stored, so the
        // LAN row renders fact (not the configured value) and
        // warns when the two differ with LAN on.
        try {
            java.io.File(filesDir, "psiphon_http_port.txt").writeText("$port")
        } catch (_: Exception) {}
    }

    override fun onConnecting() {
        log("Psiphon: connecting (method $currentMethod)")
    }

    override fun onConnected() {
        step("Psiphon connected — upstream tunnel ready")
        // A late onConnected from a superseded run must not bridge
        // a TUN for a controller that is already being torn down.
        if (connectedGen != runGen) {
            log("Psiphon connected for a superseded run (gen $connectedGen, current $runGen) — ignored")
            return
        }
        // A late onConnected from a controller that was stopped
        // must not bridge a TUN (or write "connected") for a dead
        // run — the connect completed just as the stop landed.
        if (stopped) {
            log("Psiphon connected after the run stopped — ignored")
            return
        }
        // Disarm the watchdog: a working tunnel must never be torn
        // down by the method timer.
        everConnected = true
        reportMethod(METHOD_CONNECTED)

        val port = activeSocksPort
        if (port <= 0) {
            // The SOCKS port arrives via onListeningSocksProxyPort,
            // normally before this callback; if it has not, the
            // bridge has nothing to point at.
            fail("Psiphon connected but no SOCKS port was reported")
            return
        }
        // v1.40 (#1): the judge starts HERE, BEFORE the bridge.
        // It only needs the SOCKS port (checked above) — and the
        // KyTx log proved the bridge delays it: Fastly's
        // onConnected reached the judge 3.3 s late, after the
        // Bunny run had already started, so its judge was stale
        // the instant it started. A bridge failure after this
        // point sets `stopped` (fail() -> teardownPsiphon), and
        // the judge's own re-checks discard any verdict — so an
        // early judge can never verdict a tunnel whose routing
        // failed. The full judge contract is in startTunnelJudge.
        step("Psiphon judging the tunnel with real traffic…")
        startTunnelJudge()
        // Reconnect with the TUN already up: tun2proxy keeps
        // routing (MLM/Asha) — nothing to rebuild.
        if (bridged && tunFd >= 0) {
            log("Psiphon reconnected — tun2proxy still routing, nothing to do")
        } else {
            // v1.39 (B1): TUN-first — the TUN was built in
            // startOneTunnel, before the dial. Reuse it here;
            // establishTun() is only the fallback when the
            // dial started without one (never on the normal path).
            if (tunFd < 0) {
                if (!establishTun()) return // fail() already called inside
            }
            // Bridge the TUN to Psiphon's SOCKS (our Tun2proxyClient,
            // with Psiphon's port).
            // v1.43 (S12): UDP rides Psiphon's own udpgw (127.0.0.1:7300,
            // MahsaNG's value; tun2proxy 0.7.21 in libtun2proxy.so has
            // --udpgw-server) so QUIC / voice / games work instead of
            // timing out. SAFE FALLBACK: a refused start is retried at
            // once without udpgw, and the :tun host re-runs a native run
            // that exits within 3 s without udpgw (Tun2proxyHostService).
            // TCP is unchanged either way.
            val args = UdpGwArgsPure.psiphonArgs(port, udpgw = true)
            var bridgedOk = try {
                Tun2proxyClient.start(this, tunFd, args, MTU)
            } catch (t: Throwable) {
                log("tun2proxy bridge threw: ${t.message}")
                false
            }
            if (bridgedOk) {
                log("tun2proxy: UDP via Psiphon udpgw ${UdpGwPure.UDPGW_SERVER_ADDRESS} (TCP unchanged; falls back to TCP-only if udpgw fails)")
            } else {
                log("tun2proxy: start with udpgw refused — retrying WITHOUT udpgw (TCP-only, the v1.42 bridge)")
                bridgedOk = try {
                    Tun2proxyClient.start(this, tunFd, UdpGwArgsPure.psiphonArgs(port, udpgw = false), MTU)
                } catch (t: Throwable) {
                    log("tun2proxy bridge threw: ${t.message}")
                    false
                }
            }
            if (!bridgedOk) {
                fail("Could not start device routing (tun2proxy)")
                return
            }
            bridged = true
            log("Whole-device routing active via tun2proxy → 127.0.0.1:$port")
            armTunWatchdog(tunFd, runGen)
        }
        connected = true
        // v1.14: no remembered-method writes — the method is a
        // user setting (PsiphonOptions.psiphonMethod), not a
        // remembered win; the last-verified-server record (written
        // by the verify thread below) is the only run memory, and
        // its `rung` field holds this method.

        // v1.40 (#1): the judge already started above, before
        // the bridge — the verdict still lands on its own
        // thread. `connected|` is written only when BOTH the
        // judge passed AND the region arrived-or-wait-expired
        // (the judge thread waits for regionWaitDone — see
        // startTunnelJudge); until the verdict lands the poller
        // reads the previous state (connecting|), never
        // connected|.

        // The exit region usually arrives a moment after this
        // callback; wait briefly so the status the poller reads
        // names the real exit instead of "unverified".
        synchronized(regionLock) {
            if (connectedRegionCode.isBlank()) {
                try { regionLock.wait(REGION_WAIT_MS) } catch (_: InterruptedException) {}
            }
        }
        regionWaitDone = true
        synchronized(regionLock) { regionLock.notifyAll() }
        if (stopped || connectedGen != runGen) return
    }

    /**
     * v1.39 (F/B3) — freeport's judge, replacing the v1.12 gate.
     * Runs off the library callback thread: a REAL HTTPS download
     * through the live SOCKS proxy ([ConnVerify.downloadThroughSocks]:
     * 2 MB / 2.5 s window, then an 8 s dead-check), so a pass proves
     * user traffic flows through the whole path — and the stage
     * string names exactly where a fail died. Stamped with the run's
     * DURABLE identity (connect_gen + invocation — see below):
     * a superseded run's verdict is ignored.
     * On CARRIES: trafficVerified, the status file says connected|,
     * the server is recorded for the move-to-front audit, and the
     * heartbeat is armed. On DEAD: the tunnel is dropped AT ONCE —
     * its lead edge IP is demoted (IP-level, ~10 min, so the next
     * dial never re-dials it — the BA26 hole) and the status becomes
     * failed|dead-tunnel-next|<ip>, so the main process's in-tap
     * retry / ladder tries the NEXT candidate with the dead edge
     * excluded. The tap NEVER fails outright on a dead tunnel.
     */
    private fun startTunnelJudge() {
        // v1.40 (#1a): the judge is stamped with the run's
        // DURABLE identity (connect_gen + invocation, from the
        // start Intent — startedConnectGen /
        // lastStartedInvocationId), NOT with the service-local
        // runGen. runGen lives on the service INSTANCE and
        // resets to 0 on every fresh instance (the service is
        // destroyed + recreated between ladder tiers), so every
        // run's judge read "gen 1" and the check could never
        // tell a stale judge from the live one (KyTx: the live
        // run was gen 6 invocation 7, the finishing judge
        // claimed "gen 1"). A superseded run's judge has a
        // different invocation (same tap) or gen (new tap).
        val myGen = startedConnectGen
        val myInvocationId = lastStartedInvocationId
        val port = activeSocksPort
        // v1.40 (#1b): signal the main process that the judge
        // is running — the tier wait extends the deadline once
        // (the judge grace) for THIS run, so the tier timer
        // cannot kill a live tunnel while the judge runs.
        try { PsiphonConnect.writeJudgingSignal(this, myGen, myInvocationId) } catch (_: Exception) {}
        try { log(JudgeGenPure.judgeStartedLogLine(myGen, myInvocationId)) } catch (_: Exception) {}
        // v1.23 — NO single target entry any more: the parallel
        // dial hands the library the whole ordered list, so
        // there is no "the entry this run dialled" to record.
        // The last-verified SERVER is still recorded below
        // (diagnosticID), and the read path
        // (readLastEntry -> candidatesForDial move-to-front)
        // stays for a stale v1.22 line — inert by its
        // `line in hexLines` guard.
        Thread({
            val (firstBytes, secondBytes) = try {
                ConnVerify.downloadThroughSocks(this, port)
            } catch (t: Throwable) {
                null to null
            }
            if (!JudgeGenPure.isCurrentJudge(myGen, myInvocationId, startedConnectGen, lastStartedInvocationId) || stopped) {
                log(JudgeGenPure.staleLogLine(myGen, myInvocationId, startedConnectGen, lastStartedInvocationId))
                return@Thread
            }
            // v1.41 (6RyQ): the probe is ONE look; the library counts
            // all of the user's traffic. A tunnel whose library byte
            // count proves it carries is never DEAD and never demoted
            // (6RyQ: "DEAD … carried 0 bytes" while the library had
            // counted 95917 received for that same tunnel).
            val libraryRx = rxSinceConnect
            val evidence = JudgeEvidencePure.verdict(firstBytes, secondBytes, libraryRx)
            val verdict = if (evidence == JudgeEvidencePure.Verdict.DEAD)
                FreeportJudgePure.JudgeVerdict.DEAD else FreeportJudgePure.JudgeVerdict.CARRIES
            if (evidence == JudgeEvidencePure.Verdict.CARRIES_LIBRARY) {
                log(JudgeEvidencePure.libraryKeptLogLine(firstBytes, secondBytes, libraryRx))
            }
            if (JudgeEvidencePure.shouldDemote(evidence) && verdict == FreeportJudgePure.JudgeVerdict.DEAD) {
                // The tunnel connected but carried NOTHING (BA26:
                // Fastly 0 received / 1755 sent, Bunny 0/0).
                // Demote the edge that led this dial, then drop
                // the tunnel and hand the main process the
                // next-candidate marker.
                val leadIp = leadEdgeIp()
                val leadSni = leadEdgeSni()
                if (leadIp != null) {
                    try { PsiphonAutoScanner.recordIpFailure(this, leadIp) } catch (_: Exception) {}
                    if (leadSni != null) {
                        try { PsiphonAutoScanner.recordPairFailure(this, leadIp, leadSni) } catch (_: Exception) {}
                    }
                }
                log(JudgeEvidencePure.deadLogLine(firstBytes, secondBytes, libraryRx, leadIp))
                fail("dead-tunnel-next|${leadIp ?: ""}|connected but nothing loads — the tunnel carried no traffic; trying the next candidate")
                return@Thread
            }
            log("Psiphon tunnel judge: CARRIES — the tunnel carried real traffic " +
                "(first look ${firstBytes ?: 0} bytes, dead-check ${secondBytes ?: 0} bytes)")
            // v1.25 (item 8): the probe ran in parallel with the
            // region wait — do NOT write `connected|` until the
            // region arrived or the wait expired, or the exit
            // stamp below would read a blank region and fall back
            // to the pick (the v1.16 exit-label bug). Bounded
            // (REGION_WAIT_MS + 5 s) so a dead onConnected thread
            // can never hang the verdict; the region arriving
            // early also releases the wait.
            val regionDeadlineMs = System.currentTimeMillis() + REGION_WAIT_MS + 5_000L
            synchronized(regionLock) {
                while (!regionWaitDone && connectedRegionCode.isBlank() &&
                    System.currentTimeMillis() < regionDeadlineMs) {
                    try { regionLock.wait(200L) } catch (_: InterruptedException) { break }
                }
            }
            // v1.19 (audit BUG-07): re-check IMMEDIATELY before
            // writing the verdict — the judge takes seconds, and
            // a disconnect in that window used to let this thread
            // write connected| + touch the heartbeat AFTER the
            // teardown (resurrecting a dead session). A verdict
            // written after the teardown started is discarded.
            // v1.40 (#1a): the re-check is the durable identity
            // too (a supersede during the region wait is the
            // same stale verdict as one after the download).
            val stillCurrent = JudgeGenPure.isCurrentJudge(myGen, myInvocationId, startedConnectGen, lastStartedInvocationId)
            if (!stillCurrent || stopped || System.currentTimeMillis() < teardownStartMs) {
                if (!stillCurrent) log(JudgeGenPure.staleLogLine(myGen, myInvocationId, startedConnectGen, lastStartedInvocationId))
                else log("Psiphon tunnel judge finished after the teardown started — verdict discarded (no resurrect)")
                return@Thread
            }
            trafficVerified = true
            val code = connectedRegionCode
            val name = connectedRegionName.ifBlank { PsiphonRegions.name(code) }
            try {
                PsiphonConnect.setStatus(this, connectedStatus(name, code))
            } catch (_: Exception) {}
            // v1.18 (the button bug) — the liveness proof for the
            // main process: the heartbeat file is touched the
            // moment traffic is verified, so a "connected|"
            // status always has a fresh heartbeat beside it.
            // v1.19 (audit BUG-07): the same re-check gates the
            // touch — a late touch resurrected dead sessions.
            // v1.40 (#1a): the durable identity, not runGen.
            if (JudgeGenPure.isCurrentJudge(myGen, myInvocationId, startedConnectGen, lastStartedInvocationId) && !stopped) {
                try { PsiphonConnect.touchHeartbeat(this) } catch (_: Exception) {}
            }
            try {
                PsiphonConnect.recordLastServer(this, PsiphonConnect.LastServer(
                    id = connectedDiagnosticId,
                    region = code,
                    protocol = connectedProtocol,
                    // v1.14: the record's `rung` field holds the
                    // method that carried the session (the ladder
                    // is gone; the field name is kept so the
                    // record file format does not change).
                    rung = currentMethod,
                    timestampMs = System.currentTimeMillis(),
                ))
            } catch (_: Exception) {}
            // v1.23 — the last-verified ENTRY is no longer
            // recorded: under the parallel dial there is no
            // single target entry (see the note at the top of
            // this function). The last-verified SERVER record
            // above stays.
            // v1.42: remember the protocol this pinned CDN provider
            // connected with (CdnPinProtocolsPure — the next pinned
            // dial keeps it next to TLS 443).
            if (currentMethod == PsiphonMethodsPure.METHOD_CDN && connectedProtocol.isNotBlank()) {
                try { PsiphonConfig.recordCdnWin(this, providerForMethod(currentMethod), connectedProtocol) } catch (_: Exception) {}
            }
            // v1.42: the remote server list (PsiphonRemoteList, never
            // called before) refreshes in the background THROUGH this
            // tunnel's SOCKS port when it is absent / > 24 h old —
            // fresh entries (live Bunny / edge servers) serve the
            // NEXT tap; the library's own RSL + tactics stay off for
            // pinned dials (provider lock).
            try {
                val port = activeSocksPort
                if (RemoteListWiringPure.shouldRefresh(PsiphonRemoteList.isFresh(this), port)) {
                    val appCtx = applicationContext
                    Thread({
                        try {
                            log(RemoteListWiringPure.startLine(port))
                            PsiphonRemoteList.refreshThroughTunnel(appCtx, { m -> log(m) }, port)
                        } catch (_: Throwable) {}
                    }, "v142-remote-list").apply { isDaemon = true }.start()
                }
            } catch (_: Exception) {}
            log("Psiphon traffic verified — real user traffic flows through the tunnel " +
                "(exit ${name.ifBlank { "?" }}${if (code.isNotBlank()) " ($code)" else ""})")
            armHeartbeat()
            // v1.28 (item 15): the live connection notification.
            startNotifTicker()
        }, "psiphon-judge").apply { isDaemon = true; start() }
    }

    /**
     * v1.39 (F) — the edge IP that led this dial: the first CIDR
     * IP of the config's preresolved map (the fastest / last-good
     * pair is filed first, so the first CIDR is the edge the
     * library's parallel workers drew first). Null when the dial
     * carried no preresolved map (library-DNS last-resort dial).
     */
    private fun leadEdgeIp(): String? {
        return try {
            val m = Regex("\"DNSResolverPreresolvedIPAddressCIDRs\":\\{\"[^\"]+\":\\[\"([0-9.]+)/")
                .find(currentConfigJson) ?: return null
            m.groupValues.getOrNull(1)?.takeIf { it.isNotBlank() }
        } catch (_: Exception) { null }
    }

    /** v1.39 (F) — the provider's configured SNI for the lead
     *  edge's pair-failure record (the pair demotion needs an
     *  SNI; the IP-level record is written regardless). */
    private fun leadEdgeSni(): String? {
        val provider = try { providerForMethod(currentMethod) } catch (_: Exception) { return null }
        return try {
            when (provider) {
                PsiphonMethodsPure.CDN_AKAMAI -> PsiphonOptions.akamaiSni(this).ifBlank { null }
                PsiphonMethodsPure.CDN_FASTLY -> PsiphonOptions.fastlySni(this).ifBlank { null }
                PsiphonMethodsPure.CDN_BUNNY -> PsiphonOptions.bunnySni(this).ifBlank { null }
                else -> PsiphonOptions.meekSni(this).ifBlank { null }
            }
        } catch (_: Exception) { null }
    }

    /**
     * v1.12 BSTa — one cheap heartbeat probe. v1.39 (K): the probe
     * now tries 443 / HTTPS FIRST (ProbeGatePure) — the old
     * port-80-only probe could kill a tunnel whose egress blocks
     * port 80 while passing 443 (real user traffic is
     * overwhelmingly HTTPS on 443). The port-80 probe stays as the
     * fallback. True only when the tunnel answers with real
     * traffic on either port.
     */
    private fun quickProbe(): Boolean {
        val port = activeSocksPort
        if (port <= 0 || !connected || stopped) return false
        // 443 / HTTPS first (K): a tunnel that carries 443 traffic
        // must not be killed by an 80-only probe failure.
        try {
            if (ConnVerify.httpsProbeThroughSocks(this, port)) return true
        } catch (_: Exception) {}
        val sock = try {
            ConnVerify.socksSocket(this, port, "www.gstatic.com", 80)
        } catch (_: Exception) {
            null
        } ?: return false
        return try {
            sock.soTimeout = 5000
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()
            out.write("GET /generate_204 HTTP/1.1\r\nHost: www.gstatic.com\r\nConnection: close\r\n\r\n"
                .toByteArray(Charsets.UTF_8))
            out.flush()
            val line = java.io.BufferedReader(java.io.InputStreamReader(inp, Charsets.UTF_8)).readLine()
            val code = line?.split(" ")?.getOrNull(1)?.toIntOrNull()
            code != null && code in 100..599
        } catch (_: Exception) {
            false
        } finally {
            try { sock.close() } catch (_: Exception) {}
        }
    }

    /**
     * v1.18 (the button bug) — the liveness proof for the main
     * process: touch the heartbeat file ONLY while this run is
     * still the live, verified one. A stale run's touch would
     * resurrect a dead session as live (the main process reads
     * the file as "the tunnel carries traffic RIGHT NOW").
     */
    private fun touchHeartbeatIfLive(myGen: Int) {
        if (myGen != runGen || stopped || !trafficVerified) return
        // v1.19 (audit BUG-07): never touch after a teardown started.
        if (teardownStartMs > 0L && System.currentTimeMillis() >= teardownStartMs && stopped) return
        try { PsiphonConnect.touchHeartbeat(this) } catch (_: Exception) {}
    }

    /**
     * v1.12 BSTa — the stale-green guard (rule 6). A daemon loop
     * while the session is verified: every [HEARTBEAT_MS] a fresh
     * traffic probe. A pass resets the failure count; the first
     * consecutive failure only warns and re-probes after
     * [HEARTBEAT_RETRY_MS]; the third consecutive failure tears
     * the run down (v1.39: freeport's 3-miss rule —
     * FreeportJudgePure.TUNNEL_MISSES), so green drops by itself
     * (red/failed state + log line), never staying green on a
     * dead tunnel. Stamped with the run gen — a superseded run's
     * loop exits at once.
     */
    private fun armHeartbeat() {
        val myGen = runGen
        Thread({
            var failures = 0
            // v1.41: library-counted traffic since the last beat is
            // proof of life too (the probe is one connection; the
            // user's own traffic is counted by the library).
            var lastBeatRx = rxSinceConnect
            while (myGen == runGen && !stopped && trafficVerified) {
                try { Thread.sleep(HEARTBEAT_MS) } catch (_: InterruptedException) { return@Thread }
                if (myGen != runGen || stopped || !trafficVerified) return@Thread
                // v1.19 (user item 6): during a live exit switch
                // the old controller is stopped — the probe would
                // fail twice and tear the session down. Skip the
                // probe, keep touching the heartbeat (the TUN is
                // still up by design), and resume after the switch.
                if (switchingExit) {
                    touchHeartbeatIfLive(myGen)
                    continue
                }
                // v1.19 (audit BUG-34): Doze must never tear down
                // a live tunnel — two failed probes while the
                // device is idle are a scheduling artifact, not a
                // dead tunnel. Log the idle state, do not fail.
                val idle = try {
                    val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                    pm?.isDeviceIdleMode == true
                } catch (_: Exception) { false }
                val beatRx = rxSinceConnect
                val libraryAlive = JudgeEvidencePure.heartbeatAliveByLibrary(lastBeatRx, beatRx)
                lastBeatRx = beatRx
                if (quickProbe()) {
                    failures = 0
                    // v1.18 — a passing probe re-proves liveness.
                    touchHeartbeatIfLive(myGen)
                    continue
                }
                if (libraryAlive) {
                    log("Psiphon heartbeat: probe failed but the library counted real traffic since the last beat — alive, not counted as a miss")
                    failures = 0
                    touchHeartbeatIfLive(myGen)
                    continue
                }
                if (idle) {
                    log("Psiphon heartbeat: traffic probe failed while the device is idle (Doze) — NOT failing the tunnel")
                    failures = 0
                    continue
                }
                failures++
                if (failures == 1) {
                    log("Psiphon heartbeat: traffic probe failed once — warning, re-checking in ${HEARTBEAT_RETRY_MS / 1000}s")
                    try { Thread.sleep(HEARTBEAT_RETRY_MS) } catch (_: InterruptedException) { return@Thread }
                    if (myGen != runGen || stopped || !trafficVerified) return@Thread
                    if (quickProbe()) {
                        failures = 0
                        // v1.18 — a passing retry probe re-proves liveness.
                        touchHeartbeatIfLive(myGen)
                        continue
                    }
                    failures++
                }
                // v1.39 (F): 3 misses = dead (freeport's rule —
                // the old 2-miss kill tore down tunnels that were
                // only briefly slow). Below 3, warn and re-probe
                // on the next cadence.
                if (failures >= FreeportJudgePure.TUNNEL_MISSES) {
                    log("Psiphon heartbeat: traffic probe failed ${FreeportJudgePure.TUNNEL_MISSES} times in a row — the tunnel is dead; dropping green")
                    fail("tunnel stopped carrying traffic (heartbeat probe failed ${FreeportJudgePure.TUNNEL_MISSES} times)")
                    return@Thread
                }
                log("Psiphon heartbeat: traffic probe failed $failures times in a row — warning, re-checking in ${HEARTBEAT_MS / 1000}s")
            }
        }, "psiphon-heartbeat").apply { isDaemon = true; start() }
    }

    override fun onConnectedServerRegion(region: String?) {
        if (region.isNullOrBlank()) return
        // A superseded run's region must not poison the live run's
        // exit record.
        if (connectedGen != runGen) return
        val code = region.trim().uppercase()
        val name = PsiphonRegions.name(code)
        connectedRegionCode = code
        connectedRegionName = name
        synchronized(regionLock) { regionLock.notifyAll() }
        // The verification line (wanted vs got), exactly as the
        // poller logs it when it already has the status.
        log(ConnectTracePure.exitVerificationLine(wantedExit, code, name))
        try { PsiphonOptions.setLastExitRegion(this, code) } catch (_: Exception) {}
        // The status pref is written LAST by onConnected; when the
        // region lands after that, update it so the record names
        // the real exit.
        // v1.12 BSTa: gated on trafficVerified — a region that
        // lands during the verify window must NOT write
        // connected| for an unverified tunnel (that was the
        // false-green path: onConnectedServerRegion rewrote the
        // status while the probe had not run). The verify thread
        // writes the status itself once the probe passes.
        if (connected && trafficVerified) {
            try { PsiphonConnect.setStatus(this, connectedStatus(name, code)) } catch (_: Exception) {}
        }
    }

    /**
     * v1.16 (item 6c): the connected status, extended with the
     * winning dial's CDN fields so the main process can stamp
     * the exit AND log the one-line connect summary without
     * digging through 1000+ lines of library JSON. Appending
     * fields is safe: every status reader matches
     * startsWith("connected|") or reads parts 1–2 only.
     * Parts: 0 "connected", 1 exit name, 2 exit code, 3 CDN
     * part ("Akamai" / "Fastly" / "Bunny" / "CDN edge IP" /
     * "" when the dial was direct), 4 edge IP/address, 5 SNI,
     * 6 protocol.
     */
    private fun connectedStatus(name: String, code: String): String {
        val part = ConnectTracePure.frontingPartName(connectedFrontingId, connectedMeekSni)
        // v1.27 (item 4): part 7 = the preresolved IP the winning
        // fronted dial used (DNSPreresolved) — the main process
        // caches (IP, SNI) as the last-good pair and dials it
        // first next time. "" for a library-DNS / direct dial.
        val pre = connectedDnsPreresolved.replace("\\", "").trim()
        return "connected|$name|$code|$part|$connectedMeekDial|$connectedMeekSni|$connectedProtocol|$pre"
    }

    override fun onClientAddress(address: String?) {
        if (!address.isNullOrBlank()) {
            // v1.16 (item 1): keep the exit IP — the main
            // process's exit stamp reads it as a backstop.
            connectedExitIp = address.trim()
            log("Psiphon exit IP: $address")
        }
    }

    override fun onClientRegion(region: String?) {
        if (!region.isNullOrBlank()) log("Psiphon region: $region")
    }

    override fun onHomepage(homepage: String?) {
        if (!homepage.isNullOrBlank()) log("Psiphon homepage: $homepage")
    }

    /** Psiphon's live list of countries it can currently egress
     *  from — the only authoritative source for the picker union. */
    override fun onAvailableEgressRegions(regions: MutableList<String>?) {
        val list = regions?.filterNotNull()?.filter { it.isNotBlank() }.orEmpty()
        if (list.isEmpty()) return
        try {
            PsiphonOptions.setLiveRegions(this, list.toSet())
        } catch (_: Exception) {}
        log("Psiphon egress countries available: ${list.size}")
    }

    /** v1.19 (user item 7): the Psiphon-native byte source —
     *  the home box's speeds read it (via VpnNotification) when
     *  a Psiphon session is live, instead of the app-UID counters
     *  (which read 0 in a quiet 2 s window and printed "· KB/s").
     *  Throttled to one write per 2 s; totals, so the reader
     *  takes deltas. */
    override fun onBytesTransferred(sent: Long, received: Long) {
        // v1.41 (6RyQ): the library hands PER-PERIOD DELTAS
        // (tunnel-core tunnel.go: recentBytesSent/Received.Swap(0)
        // per tick) — every reader of these fields and of
        // psiphon_bytes.txt treats them as running totals, so
        // accumulate (v1.19–v1.40 stored the last delta).
        totalSent = JudgeEvidencePure.accumulate(totalSent, sent)
        totalReceived = JudgeEvidencePure.accumulate(totalReceived, received)
        if (everConnected) rxSinceConnect = JudgeEvidencePure.accumulate(rxSinceConnect, received)
        val sent = totalSent
        val received = totalReceived
        // v1.40 (#1b): a ConnectedServer with TotalBytes
        // received > 0 IS live — signal it ONCE, the first
        // time it is seen (independent of the 2 s throttle
        // below, and independent of the judge: the judge's
        // download is not the only traffic the tunnel carries
        // — KyTx's Akamai tunnel had received 30626 / sent
        // 32848 at teardown while the judge had never
        // verdicted). The main process extends the tier
        // deadline once on this signal, so the tier timer
        // stops for a live tunnel. `everConnected` gates it:
        // bytes before onConnected belong to no tunnel.
        if (everConnected && received > 0L && !liveBytesSignalled && TierLivePure.liveTunnelRecognised(true, received)) {
            liveBytesSignalled = true
            try { PsiphonConnect.writeLiveBytesSignal(this, startedConnectGen, lastStartedInvocationId, received, sent) } catch (_: Exception) {}
            try { log("Psiphon live bytes — received $received / sent $sent — the tunnel carries traffic (tier timer stopped)") } catch (_: Exception) {}
        }
        val now = System.currentTimeMillis()
        if (now - lastBytesWriteMs < 2_000L) return
        lastBytesWriteMs = now
        try {
            java.io.File(filesDir, "psiphon_bytes.txt").writeText("$sent|$received|$now")
        } catch (_: Exception) {}
    }

    override fun onDiagnosticMessage(message: String) {
        log("Psiphon: $message")
        // v1.12 CxkM item 4 — fail fast on a dead network: each
        // network-level dial failure counts toward this method's
        // budget (12). At the threshold the method exits at once
        // instead of grinding through 112 candidates to its
        // 45–60 s watchdog. Only while a method is actually being
        // waited on — post-connect diagnostics must never kill a
        // live session. The run-wide count feeds the final
        // failure reason (runMethod).
        if (waitingForMethod && PsiphonMethodsPure.isNetworkDialFailure(message)) {
            runNetworkFailures++
            if (methodFailures.note(message)) {
                log("Psiphon method $currentMethod: ${PsiphonMethodsPure.FAIL_FAST_NETWORK_FAILURES} " +
                    "network dial failures ($runNetworkFailures this run) — failing this method fast " +
                    "(direct dials unreachable on this network)")
                reportMethod(METHOD_EXITED)
            }
        }
        // v1.33 (log m6rC 13:56:44–13:57:16): a run whose iterator holds a
        // SINGLE candidate stops after SingleServerFailFastPure.THRESHOLD
        // failures of it — the main process then rotates to another CDN
        // provider / method instead of waiting out the budget.
        if (waitingForMethod && singleServerFailFast.note(message)) {
            // v1.35: a meek 404 kills on the first 404 (the fronted host is unrouted, not transient).
            // v1.38 (item D): same for a meek 302 — the fronted host redirects, unrouted for meek.
            val killWhy = when {
                singleServerFailFast.lastKillWas404 -> "(meek HTTP 404 — fronted host unrouted) "
                singleServerFailFast.lastKillWasUnrouted -> "(meek HTTP 302 — fronted host redirects, unrouted for meek) "
                else -> "(meek closed / HTTP error from the CDN) "
            }
            log("Psiphon method $currentMethod: the only candidate server failed ${singleServerFailFast.failures}× " +
                killWhy +
                "— single server dead on this path; failing this attempt fast so the tap can rotate")
            singleServerFailed = true
            reportMethod(METHOD_EXITED)
        }
        // v1.35 (item B) — the per-candidate dial map: each
        // ConnectingServer line carries the (preresolved IP, meek
        // host) that candidate dials. v1.25's comment described
        // this mapping but the code only read ConnectedServer
        // lines (the winner) — so "failed to connect to <id>"
        // never found an IP for a candidate that never connected
        // (0 "meek failure" lines in logs c6Fc + mW6B).
        // Latest-wins per ID, bounded (64).
        if (message.contains("ConnectingServer:")) {
            val tail = message.substringAfter(":").trim()
            fun jsonStr(key: String): String =
                Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(tail)?.groupValues?.getOrNull(1).orEmpty()
            val id = jsonStr("diagnosticID")
            val pre = jsonStr("DNSPreresolved").replace("\\", "").trim()
            val dial = jsonStr("meekDialAddress").replace("\\", "").trim()
            if (id.isNotEmpty() && pre.isNotEmpty() &&
                PsiphonOptionsPure.isValidIpOrCidr(pre) && !pre.contains(':') && !pre.contains('/')) {
                diagnosticIpById[id] = pre
                while (diagnosticIpById.size > 64) {
                    diagnosticIpById.remove(diagnosticIpById.keys.first())
                }
                val sniHost = dial.substringBefore(':').trim()
                if (sniHost.isNotEmpty() && PsiphonOptionsPure.isValidSniHost(sniHost)) {
                    diagnosticPairById[id] = pre to sniHost
                    while (diagnosticPairById.size > 64) {
                        diagnosticPairById.remove(diagnosticPairById.keys.first())
                    }
                }
            }
        }
        // v1.12 CxkM item 3 — the connected server's diagnostic
        // ID (and protocol token when the line names one), for
        // the last-verified-server record the next run audits
        // move-to-front against.
        // v1.16 (item 6c): also the winning dial's CDN fields
        // (meek address + SNI + fronting provider ID) — the
        // ONLY place the winner's CDN path appears. And the
        // diagnosticID is now read from the JSON field: the
        // old split-on-whitespace read the whole compact JSON
        // blob as the ID (the BCCR log's winner is
        // L3wGImQf, not the JSON). "ActiveTunnel:" is a
        // second source for the same two fields (same winner).
        if (message.contains("ConnectedServer:") || message.contains("ActiveTunnel:")) {
            val tail = message.substringAfter(":").trim()
            fun jsonStr(key: String): String =
                Regex("\"$key\"\\s*:\\s*\"([^\"]*)\"").find(tail)?.groupValues?.getOrNull(1).orEmpty()
            val id = jsonStr("diagnosticID")
            if (id.isNotEmpty()) {
                connectedDiagnosticId = id
                val proto = jsonStr("protocol")
                if (proto.isNotEmpty()) connectedProtocol = proto
            }
            if (message.contains("ConnectedServer:")) {
                val dial = jsonStr("meekDialAddress")
                if (dial.isNotEmpty()) connectedMeekDial = dial
                val sni = jsonStr("meekSNIServerName")
                if (sni.isNotEmpty()) connectedMeekSni = sni
                val fronting = jsonStr("frontingProviderID")
                if (fronting.isNotEmpty()) connectedFrontingId = fronting
                val pre = jsonStr("DNSPreresolved")
                if (pre.isNotEmpty()) connectedDnsPreresolved = pre
                // v1.25 (item 4): map this candidate's ID to the
                // preresolved IP it dialled, for the failure hook
                // below. Latest-wins (see diagnosticIpById).
                if (id.isNotEmpty() && pre.isNotEmpty()) {
                    val cleanIp = pre.replace("\\", "").trim()
                    if (PsiphonOptionsPure.isValidIpOrCidr(cleanIp) &&
                        !cleanIp.contains(':') && !cleanIp.contains('/')) {
                        diagnosticIpById[id] = cleanIp
                        while (diagnosticIpById.size > 64) {
                            diagnosticIpById.remove(diagnosticIpById.keys.first())
                        }
                    }
                }
            }
        }
        // v1.25 (item 4) — meek-failure demotion hook. The library
        // reports a failed candidate as "failed to connect to
        // <diagnosticID>: ..." and the ConnectingServer JSON for
        // that candidate carries the preresolved IP it dialled
        // (DNSPreresolved). The ID alone is not an IP, so the
        // failure counts only when the ID maps to a preresolved
        // IP (a library-DNS dial has none and counts nothing).
        // One failure never demotes (threshold 3 in 24 h, floor
        // 2 per SNI — see MeekDemotionPure).
        if (message.contains("failed to connect to ")) {
            val failedId = Regex("failed to connect to ([^:,\\s]+)").find(message)
                ?.groupValues?.getOrNull(1).orEmpty()
            val failedIp = if (failedId.isNotEmpty()) diagnosticIpById[failedId] else null
            if (!failedIp.isNullOrBlank()) {
                try { PsiphonAutoScanner.recordMeekFailure(this, failedIp) } catch (_: Exception) {}
                log("Psiphon meek failure: $failedIp (entry $failedId) — counted toward demotion")
            }
            // v1.35 (item B): the same failure demotes the PAIR
            // (IP, meek host) for ~10 min — a meek 404 / 500 /
            // closed pair is not re-dialled in the next tier or tap.
            val failedPair = if (failedId.isNotEmpty()) diagnosticPairById[failedId] else null
            if (failedPair != null) {
                try { PsiphonAutoScanner.recordPairFailure(this, failedPair.first, failedPair.second) } catch (_: Exception) {}
                log("Psiphon pair failure: ${failedPair.first} (${failedPair.second}, entry $failedId) — demoted ~10 min")
            }
        }
        // v1.35 (item B) — connect-but-0-bytes (log c6Fc): a tunnel
        // that connected and then reported TotalBytesTransferred
        // 0/0 carried nothing — demote the pair that dialled it
        // (the winner's ConnectedServer pair when the id matches,
        // else the candidate map).
        val totalBytes = ZeroByteTunnelPure.parseTotalBytes(message)
        if (ZeroByteTunnelPure.isZeroByte(totalBytes)) {
            val zeroId = totalBytes!!.diagnosticId
            val zeroPair = if (zeroId == connectedDiagnosticId && connectedDnsPreresolved.isNotBlank() && connectedMeekDial.isNotBlank()) {
                val host = connectedMeekDial.replace("\\", "").trim().substringBefore(':').trim()
                val ip = connectedDnsPreresolved.replace("\\", "").trim()
                if (PsiphonOptionsPure.isValidSniHost(host) && PsiphonOptionsPure.isValidIpOrCidr(ip) && !ip.contains(':') && !ip.contains('/')) ip to host else null
            } else diagnosticPairById[zeroId]
            if (zeroPair != null) {
                try { PsiphonAutoScanner.recordPairFailure(this, zeroPair.first, zeroPair.second) } catch (_: Exception) {}
                // v1.36 (item C): a tunnel that connected then carried
                // 0 bytes condemns the IP itself, not just the pair —
                // the same IP under another SNI is the same dead edge
                // (log K7wS: 2.21.20.147 died under 15+ SNIs).
                try { PsiphonAutoScanner.recordIpFailure(this, zeroPair.first) } catch (_: Exception) {}
                log("Psiphon pair failure: ${zeroPair.first} (${zeroPair.second}, entry $zeroId) connected but transferred 0 bytes — demoted ~10 min")
            }
        }
        // v1.12 CxkM item 3 — move-to-front audit: the library
        // reports how many known-good servers it prioritised.
        // 0 while we hold a verified server on record means the
        // LIBRARY's iterator did not promote it across sessions
        // (its datastore is library-owned; we never delete/reset
        // it). That is NOT our winner being lost: the app's own
        // last-good winner is kept separately (per network +
        // provider) and leads the next dial. This line is the
        // evidence for the library side, not a fix.
        // v1.23: no TargetServerEntry is set any more (the
        // parallel dial hands the whole list to the library),
        // so the ServerEntryIterator.reset notice appears
        // again; this handler stays as the audit for whether
        // the win persisted across sessions.
        if (message.contains("ServerEntryIterator.reset") && message.contains("moved-to-front 0")) {
            val last = try { PsiphonConnect.readLastServer(this) } catch (_: Exception) { null }
            if (last != null) {
                log("Psiphon: library iterator reset moved-to-front 0 — it did not promote last verified server ${last.id} across sessions (library datastore owns this); the app's own winner is kept separately and leads the next dial")
            }
        }
    }

    override fun onServerAlert(reason: String?, subject: String?, actionURLs: MutableList<String>?) {
        log("Psiphon server alert: ${reason ?: "?"} ${subject ?: ""}")
    }

    override fun onUpstreamProxyError(message: String?) {
        log("Psiphon upstream proxy error: ${message?.take(200) ?: "?"}")
        // The chain leg died: fail at once when a method is
        // still being tried. After a connect, the tunnel death
        // itself arrives via onExiting. The bridge-window mirror
        // of onExiting: a verdict already CONNECTED with the
        // bridge still running means the death must fail the run,
        // never report a method exit whose wait is already over.
        if (!connected) {
            if (methodResult == METHOD_CONNECTED) {
                fail("the Psiphon upstream proxy failed")
                return
            }
            reportMethod(METHOD_EXITED)
        }
    }

    override fun onSocksProxyPortInUse(port: Int) {
        log("Psiphon SOCKS port $port is in use by something else — this attempt cannot listen there")
    }

    override fun onExiting() {
        log("Psiphon exiting")
        if (stopped) return
        // STALE-EXIT GUARD (3bFt churn): stopOneTunnel /
        // stopPsiphon null the handle BEFORE stopping, so a null
        // handle here means this exit belongs to a controller we
        // already tore down — its verdict must never be mistaken
        // for the current method's (the old code reported it).
        // (Residual, documented: an exit delivered AFTER the next
        // method's startOneTunnel re-set the handle is
        // indistinguishable from the live controller's — stop()
        // blocks until the controller unwinds and the 1.2 s
        // restart pause follows it, so no such late exit was
        // observed in 3bFt; the method watchdog bounds the damage
        // if one ever arrives.)
        val live = tunnel
        if (live == null) {
            log("Psiphon exiting (stale — controller already torn down, ignored)")
            return
        }
        tunnel = null
        if (!connected) {
            // The bridge window: the run already holds a
            // CONNECTED verdict (the tunnel died inside
            // onConnected, before `connected` was set), so a method
            // report would be swallowed (the wait is over) — the
            // death must fail the run instead, or onConnected
            // would finish bridging a dead tunnel.
            if (methodResult == METHOD_CONNECTED) {
                fail("the Psiphon tunnel stopped")
                return
            }
            reportMethod(METHOD_EXITED)
            return
        }
        // The controller exiting AFTER a session was established
        // is a silent death: the tunnel is gone, tun2proxy keeps
        // routing into nothing, and without this the app would
        // sit there claiming to be connected.
        fail("the Psiphon tunnel stopped")
    }

    /**
     * Service log (v1.9-fix): this service runs in the :psiphon
     * PROCESS, and SharedPreferences (the AppLog store) are cached per
     * process — the old prefs-based logging here wrote lines the main
     * process's own appends then erased, so the 2026-12-05
     * device log shows ZERO service lines. The service now
     * appends to a PLAIN FILE (filesDir/psiphon_service.log),
     * which the main process drains into AppLog on every poll
     * (PsiphonConnect.drainServiceLog). Logcat keeps the same
     * lines for a live look. Never AppLog from this process.
     */
    private val serviceLogLock = Any()
    private fun serviceLogFile() = java.io.File(filesDir, PsiphonConnect.SERVICE_LOG_FILE)

    private fun log(line: String) {
        Log.i(TAG, line)
        try {
            synchronized(serviceLogLock) {
                serviceLogFile().appendText(line + "\n")
            }
        } catch (_: Exception) {}
    }

    /**
     * A run milestone: the log line AND the progress step
     * the main process's timeout line reports (see
     * PsiphonConnect.lastProgress / timeoutLine). A silent
     * death with no dial line is impossible while these run:
     * every method start, verdict and failure writes one.
     */
    private fun step(text: String) {
        log(text)
        try { PsiphonConnect.setProgress(this, text) } catch (_: Exception) {}
    }

    /**
     * v1.11: create the TUN — called ONLY from onConnected, after
     * the first tunnel is up (the ordering gate). Session
     * "Psiphon", MTU 1500, 0.0.0.0/0, DNS 1.1.1.1 + 8.8.8.8
     * (Asha MsnGuardVpnService). UAC split-tunnel IR is NOT a TUN
     * route: it rides in the config as SplitTunnelRegions=["IR"]
     * (see PsiphonConfig.buildConfigJsonForRung) — the library
     * routes IR destinations direct itself. Returns false (after
     * fail()) when the TUN could not be created.
     *
     * establish() has THREE outcomes, not two — a descriptor, a
     * THROW, or NULL (not prepared / revoked / service not
     * properly declared). NULL used to fall through to "TUN fd
     * invalid" with no cause; it now fails with the reason. A
     * SecurityException here is the signature of the missing
     * manifest BIND_VPN_SERVICE declaration (see the manifest —
     * the service MUST carry
     * android:permission="android.permission.BIND_VPN_SERVICE"
     * + the android.net.VpnService intent filter, like
     * VpnClientService).
     */
    private fun establishTun(): Boolean {
        if (stopped) {
            log("Psiphon TUN requested after the run stopped — refused")
            return false
        }
        // v1.39 (B1): the v1.11 ordering gate is REMOVED — the TUN
        // is now built BEFORE the first dial (MahsaNG: TUN-first),
        // not after the first onConnected. The old gate ("a TUN
        // must never exist before the first onConnected") was the
        // 3bFt DNS-capture fix; the dial is protected
        // (bindToDevice) and bypasses the TUN by construction,
        // and the TUN-first values are MahsaNG's (UdpGwPure).
        val builder = Builder()
            .setSession("Psiphon Tunnel")
            .setMtu(MTU)
            .addAddress(UdpGwPure.TUN_ADDRESS, UdpGwPure.TUN_PREFIX)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(UdpGwPure.TUN_GATEWAY)
        // v1.19 (audit BUG-25): the per-app split tunnel, mirrored
        // from VpnClientService — the Psiphon TUN used to enforce
        // only "our package off the TUN" while WARP enforced the
        // user's mode/set. Same when(mode) branch: "only" allows
        // only the picked apps (plus our own package stays off);
        // "bypass" disallows the picked apps; anything else is
        // the old behaviour (our package off only).
        try {
            val mode = SplitTunnelStore.readMode(this)
            val set = SplitTunnelStore.readSet(this)
            when (mode) {
                SplitTunnelPure.MODE_ONLY -> {
                    for (pkg in set) {
                        if (pkg != packageName) {
                            try { builder.addAllowedApplication(pkg) } catch (_: Exception) {}
                        }
                    }
                    try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
                }
                SplitTunnelPure.MODE_BYPASS -> {
                    builder.addDisallowedApplication(packageName)
                    for (pkg in set) {
                        if (pkg != packageName) {
                            try { builder.addDisallowedApplication(pkg) } catch (_: Exception) {}
                        }
                    }
                }
                else -> builder.addDisallowedApplication(packageName)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "split-tunnel apply failed: ${t.message}")
            try { builder.addDisallowedApplication(packageName) } catch (_: Exception) {}
        }
        tunPfd = try {
            builder.establish()
        } catch (t: Throwable) {
            Log.e(TAG, "TUN establish threw: ${t.javaClass.simpleName}: ${t.message}")
            fail("TUN establish threw (${t.javaClass.simpleName}): ${t.message}")
            return false
        }
        if (tunPfd == null) {
            fail("TUN establish returned null — VPN permission not granted or revoked " +
                "for this app, or the service is not declared as a VPN service " +
                "(grant VPN permission and retry)")
            return false
        }
        tunFd = try { tunPfd?.detachFd() ?: -1 } catch (_: Throwable) { -1 }
        if (tunFd < 0) {
            fail("TUN fd invalid")
            return false
        }
        step("TUN created before Psiphon dial (fd=$tunFd)")
        return true
    }

    /**
     * v1.11 WATCHDOG: a TUN up with no established tunnel within
     * [TUN_WATCHDOG_MS] is torn down (and the teardown is logged).
     * Armed once per fresh bridge, stamped with the fd + gen it was
     * armed for: a newer run or a torn-down TUN is never killed by
     * this thread, and a healthy tunnel (connected + controller
     * live) disarms it. A daemon thread — it never keeps the
     * process alive. The body lives in [runTunWatchdog] (a bare
     * `return` is illegal inside a Thread lambda).
     */
    private fun armTunWatchdog(capturedFd: Int, capturedGen: Int) {
        Thread({ runTunWatchdog(capturedFd, capturedGen) }, "psiphon-tun-watchdog")
            .apply { isDaemon = true; start() }
    }

    private fun runTunWatchdog(capturedFd: Int, capturedGen: Int) {
        try { Thread.sleep(TUN_WATCHDOG_MS) } catch (_: InterruptedException) { return }
        if (capturedGen != runGen) return
        if (tunFd != capturedFd || capturedFd < 0) return
        if (connected && tunnel != null) return // healthy — disarm
        log("Psiphon TUN watchdog: TUN fd $capturedFd is up with no live tunnel " +
            "after ${TUN_WATCHDOG_MS / 1000}s — tearing it down")
        stopPsiphon()
    }

    /**
     * v1.11 (the dead-VPN bug, precisely) — v1.17 CORRECTED: close
     * the TUN's fd with adoptFd(), NOT fromFd(). After detachFd()
     * the ParcelFileDescriptor NO LONGER OWNS the fd — tunPfd?.close()
     * closes NOTHING — so the raw fd must be closed explicitly.
     * fromFd() does NOT do that: it DUPLICATES the fd (dup) and the
     * close() releases only the DUP, leaving the original TUN fd
     * OPEN — the TUN interface stayed up and Android kept the VPN
     * key after disconnect (v1.16 item 5, still broken on device in
     * v1.17 testing). adoptFd() takes ownership of the EXACT fd and
     * its close() releases it. Safe here: tunFd >= 0 implies
     * detachFd() already ran (if the detach threw, tunFd was reset
     * to -1 and fail("TUN fd invalid") ran), so no PFD owns the fd
     * anymore. When detachFd never ran (establish succeeded but
     * the detach threw), the PFD still owns the fd and ITS close
     * releases it. Idempotent: a second call closes nothing.
     * Called from teardownPsiphon AND audited on every exit path —
     * every exit funnels through fail()/stopPsiphon().
     */
    private fun closeTunFd() {
        val fd = tunFd
        tunFd = -1
        closeTunFdCaptured(fd)
    }

    /** v1.19 (audit BUG-05): close ONLY the captured fd — the
     *  live-field read in closeTunFd() could close a NEW run's
     *  fd after a supersede (the teardown worker reads tunFd
     *  late). Returns true when a fd was actually closed. */
    private fun closeTunFd(fdToClose: Int): Boolean {
        if (fdToClose < 0) return false
        // Compare-and-clear: only clear the live field when it
        // still holds THIS fd (a new run's fd is never touched).
        if (tunFd == fdToClose) tunFd = -1
        return closeTunFdCaptured(fdToClose)
    }

    private fun closeTunFdCaptured(fd: Int): Boolean {
        if (fd < 0) return false
        return try {
            ParcelFileDescriptor.adoptFd(fd).close()
            log("Psiphon TUN fd $fd closed")
            true
        } catch (t: Throwable) {
            log("Psiphon TUN fd $fd close failed: ${t.message}")
            false
        } finally {
            try { tunPfd?.close() } catch (_: Exception) {}
            tunPfd = null
        }
    }

    private fun fail(reason: String) {
        try { PsiphonConnect.setStatus(this, "failed|$reason") } catch (_: Exception) {}
        log("Psiphon failed — $reason")
        stopPsiphon()
    }

    /**
     * A run thread's failure: only the live gen may fail the
     * run. A stale run's failure is ignored (its run was
     * already superseded — failing here would tear down the new
     * run's tunnel, the 3bFt L1266 kill).
     */
    private fun failRun(myGen: Int, reason: String) {
        if (myGen != runGen) {
            log("Psiphon: stale run (gen $myGen, current $runGen) — failure '$reason' ignored")
            return
        }
        fail(reason)
    }

    /** v1.43 (B11/S5): a ladder step that holds (hold=true from the main
     *  process, no live bridge) does NOT tear down on failure: the
     *  controller is already stopped, the TUN + foreground notification
     *  stay, and the status says connecting|step-failed|<invocation>|…
     *  (never failed|) for the main process. A watchdog tears the held
     *  service down when no next step arrives in
     *  [LadderHoldPure.HOLD_MAX_MS]. Any other run fails as before. */
    private fun failOrHold(myGen: Int, reason: String) {
        if (myGen != runGen) {
            log("Psiphon: stale run (gen $myGen, current $runGen) — failure '$reason' ignored")
            return
        }
        if (!LadderHoldPure.holdsOnFailure(ladderHoldThisRun, bridged) || stopped || destroyed) {
            fail(reason)
            return
        }
        heldGen = myGen
        try { PsiphonConnect.setStatus(this, LadderHoldPure.stepFailedStatus(runInvocationId, reason)) } catch (_: Exception) {}
        log("Psiphon ladder step failed — $reason — HOLDING the TUN (fd $tunFd) + notification for the next step's in-place redial " +
            "(no teardown; max ${LadderHoldPure.HOLD_MAX_MS / 1000}s)")
        val capturedGen = myGen
        Thread({
            try { Thread.sleep(LadderHoldPure.HOLD_MAX_MS) } catch (_: InterruptedException) { return@Thread }
            if (heldGen == capturedGen && runGen == capturedGen && !stopped && !destroyed) {
                log("Psiphon ladder hold expired (${LadderHoldPure.HOLD_MAX_MS / 1000}s, no next step) — full teardown")
                heldGen = -1
                fail("ladder hold expired — no next step arrived")
            }
        }, "psiphon-ladder-hold").apply { isDaemon = true; start() }
    }

    private fun stopPsiphon() = teardownPsiphon(stopService = true)

    /**
     * Full teardown. Idempotent (stopLock check-then-set): a second
     * call — from the ladder finally, onDestroy, or a duplicate
     * stop — is a no-op. [stopService] false is the supersede path
     * only (the service stays up for the new run; the normal paths
     * stop the foreground + the service itself).
     */
    private fun teardownPsiphon(stopService: Boolean) {
        synchronized(stopLock) {
            if (stopped) return
            stopped = true
        }
        // v1.33: from this instant no stats tick may post the notification.
        synchronized(notifLock) { notifSuppressed = true }
        try { notifTicker?.interrupt() } catch (_: Throwable) {}
        // v1.19 (audit BUG-05/BUG-07): capture the fd + the
        // teardown start NOW, in the sync part — the worker
        // below closes ONLY this fd, and a connected| verdict
        // written after this instant is a resurrect.
        teardownFd = tunFd
        teardownStartMs = System.currentTimeMillis()
        // v1.43 (B14): the marker names the run it tears down.
        val teardownInv = runInvocationId
        heldGen = -1
        // No "connected" state may survive a teardown: the flag is
        // what onConnectedServerRegion reads to rewrite the status
        // file, and QuickConnect.liveMethod reads that file — a
        // stale true here would resurrect a dead session as a live
        // Psiphon connection (and a following WARP leg would see
        // "VPN on"). The status FILE itself is handled by
        // clearConnectingStatus below (connecting| cleared,
        // failed| preserved) and by the caller's setStatus.
        connected = false
        // v1.12 BSTa: no verified state may survive a teardown —
        // the heartbeat loop exits on this, and a later status
        // rewrite is gated on it.
        trafficVerified = false
        activeSocksPort = 0
        synchronized(methodLock) { methodLock.notifyAll() }
        synchronized(regionLock) { regionLock.notifyAll() }
        // tunnel.stop() blocks until the Go controller has fully
        // unwound (MLM), so it goes off-thread — and its
        // completion is latched so a fresh startTunneling never
        // interleaves with it on the singleton PsiphonTunnel.
        val t = tunnel
        tunnel = null
        if (t != null) {
            val latch = CountDownLatch(1)
            tunnelStopLatch = latch
            Thread({
                try { t.stop() } catch (_: Exception) {}
                finally { latch.countDown() }
            }, "psiphon-stop").start()
        }
        // v1.12 BSTa — the TUN-close proof line: closeTunFd logs
        // "Psiphon TUN fd $fd closed" when a TUN was up; when no
        // TUN was up it logs nothing, so say so here — the next
        // device log must prove the close between re-connects
        // either way.
        // v1.16 (item 5): the :tun stop + TUN close + stopSelf
        // now run on a worker thread, PROVEN, instead of
        // fire-and-forget on the caller. The old code sent
        // MSG_STOP and unbound at once, then closed OUR copy of
        // the TUN fd — but the :tun process holds its own
        // Binder-duplicated copy, and while its worker is alive
        // the TUN stays up and Android keeps the VPN key. The
        // worker thread waits (stopAndWait, 12 s) for the host's
        // MSG_STOPPED ack or the :tun process dying, writes the
        // tun-stopped marker for the main process's disconnect
        // wait, and only then closes our fd and stops the
        // service. The caller returns at once (MSG_STOP /
        // onDestroy must never block on this).
        val hadTun = teardownFd >= 0
        try { PsiphonConnect.deleteTunStoppedMarker(this) } catch (_: Exception) {}
        // v1.18 (the button bug): a teardown ends liveness at
        // once — the heartbeat file must not keep reporting
        // the tunnel live while it is being torn down (the
        // main process's stop() deletes it too).
        try { PsiphonConnect.deleteHeartbeat(this) } catch (_: Exception) {}
        val fdToClose = teardownFd
        val worker = Thread({
            val tunProven = try {
                Tun2proxyClient.stopAndWait(this)
            } catch (_: Exception) { false }
            if (tunProven) log("Psiphon teardown — :tun worker proven dead")
            else log("Psiphon teardown — :tun stop NOT proven (timeout); disconnect proceeds anyway")
            // v1.11 (the dead-VPN bug): the raw detached fd is closed
            // HERE — tunPfd?.close() alone closed nothing after
            // detachFd(). Until this runs, the TUN stays up, the VPN
            // icon persists, and later WARP legs see "VPN on".
            // v1.19 (audit BUG-05): ONLY the captured fd.
            val fdClosed = closeTunFd(fdToClose)
            if (!hadTun) log("Psiphon teardown — no TUN was up (nothing to close)")
            bridged = false
            // v1.9-fix: clear ONLY a "connecting|…" state — the old
            // setStatus("") here erased fail()'s "failed|reason"
            // microseconds after it was written, so the main poll
            // could never observe a service-side failure (see
            // PsiphonConnect.clearConnectingStatus).
            try { PsiphonConnect.clearConnectingStatus(this) } catch (_: Exception) {}
            if (stopService) {
                removeNotif("teardown, the connection is stopped")
                stopSelf()
            }
            // v1.19 (user TOP priority — the icon stays): the
            // marker is written ONLY AFTER closeTunFd +
            // stopForeground/stopSelf — v1.16 wrote it BEFORE
            // the fd close, so "proven" lied while our TUN fd
            // was still open and the icon stayed up. The marker
            // carries the fd + the close result.
            try {
                val marker = TeardownMarkerPure.format(
                    System.currentTimeMillis(), tunProven, fdToClose, fdClosed, teardownInv)
                java.io.File(filesDir, PsiphonConnect.TUN_STOPPED_FILE).writeText(marker)
                log("Psiphon teardown — marker written: $marker")
            } catch (_: Exception) {}
        }, "psiphon-teardown")
        teardownThread = worker
        worker.start()
    }

    /**
     * v1.17 item 3 — Android calls this when ANOTHER VPN takes
     * over and revokes ours. Without it the :psiphon service was
     * never told: the status file still said "connected|", the
     * heartbeat probe still worked (it rides the Psiphon SOCKS,
     * which survives a revoke), and the home button stayed green
     * forever. Mirror VpnClientService.onRevoke: clear the status
     * FIRST (so the tick never repaints green from the stale
     * file), end the session row with "permission_revoked", then
     * tear the tunnel down. The WARP path already had onRevoke;
     * this does not touch it.
     */
    override fun onRevoke() {
        super.onRevoke()
        try { log("Psiphon VPN revoked (another VPN took over) — ending session") } catch (_: Exception) {}
        try { PsiphonConnect.clearStatus(this) } catch (_: Exception) {}
        try { SessionHistory.end(applicationContext, "VPN permission revoked", "psiphon", "permission_revoked") } catch (_: Exception) {}
        teardownPsiphon(stopService = true)
    }

    /** v1.19 (user item 6 — live exit switching): the switch run.
     *  The TUN + tun2proxy bridge stay up; only the CONTROLLER
     *  stops and re-dials with the new exit filter, through the
     *  same WARP leg. onConnected takes its bridged-reuse branch
     *  (tun2proxy still routing), establishTun is skipped, and a
     *  fresh tunnel judge writes the new status/stamp.
     *  Traffic IS interrupted while the old controller is down
     *  and the new region dials — only button-stays-green and
     *  TUN-stays-up are achievable. On failure the caller
     *  (PsiphonConnect.switchExit) revert-dials the old exit;
     *  this function never tears the TUN down itself. */
    private fun switchExitRun(newExit: String, newConfigJson: String, switchId: Long) {
        if (!connected || !bridged || tunFd < 0 || stopped || destroyed) {
            log("Psiphon switch refused — no live bridged session (connected=$connected bridged=$bridged tunFd=$tunFd)")
            fail("exit switch refused — no live session to switch")
            return
        }
        if (newConfigJson.isBlank()) {
            log("Psiphon switch refused — no config for the new exit")
            return
        }
        val mySwitchGen = ++switchGen
        switchingExit = true
        val oldExit = wantedExit
        val oldMethod = currentMethod
        log("Psiphon switch: exit $oldExit -> ${newExit.ifBlank { "auto" }} (switch $switchId, gen $mySwitchGen) — TUN stays up, controller re-dials")
        // Stop ONLY the controller (not the TUN, not the bridge).
        val myGen = runGen
        stopOneTunnel(myGen)
        if (myGen != runGen || stopped || destroyed) {
            switchingExit = false
            log("Psiphon switch aborted — the run ended during the controller stop")
            return
        }
        wantedExit = newExit
        currentConfigJson = newConfigJson
        // Re-dial with the new exit. runMethod's stale-TUN guard
        // is skipped while switchingExit (the TUN is expected up),
        // and the config rides from the Intent (BUG-18) — no rebuild.
        val ok = try {
            runMethodSwitch(newConfigJson, myGen, mySwitchGen)
        } catch (t: Throwable) {
            log("Psiphon switch dial threw: ${t.message}")
            false
        }
        switchingExit = false
        // v1.28 (item 13): the verdict for the main process's wait.
        try {
            java.io.File(filesDir, PsiphonConnect.SWITCH_RESULT_FILE)
                .writeText(if (ok) "ok|$switchId" else "fail|$switchId")
        } catch (_: Exception) {}
        if (ok) {
            log("Psiphon switch done — now exiting via ${newExit.ifBlank { "auto" }} (method $oldMethod kept)")
            // v1.29 (item 2): refresh the notification for the NEW exit
            // at once (title from connectedRegionCode, stats reset).
            if (connectedRegionCode.isBlank() && newExit.length == 2) {
                connectedRegionCode = newExit.uppercase()
                connectedRegionName = PsiphonRegions.name(connectedRegionCode)
            }
            notifResetGen++
            try { postNotif(buildLiveNotification(-1L, -1L, -1L)) } catch (_: Throwable) {}
        } else {
            // The main process revert-dials the old exit; leave
            // the TUN + bridge up for it. Do NOT fail() here —
            // failing would tear down the session the revert needs.
            wantedExit = oldExit
            currentConfigJson = try {
                PsiphonConfig.buildConfigJsonForRung(
                    this, PsiphonConfigPure.upstreamForMethod(oldMethod, legSocks.ifBlank { PsiphonConnect.WARP_LEG_SOCKS }), oldMethod,
                    PsiphonMethodsPure.egressForRung(oldExit),
                    PsiphonMethodsPure.methodTimeoutSeconds(oldMethod),
                    providerOverride = providerForMethod(oldMethod))
            } catch (_: Exception) { currentConfigJson }
            log("Psiphon switch to ${newExit.ifBlank { "auto" }} failed — old exit restored for the revert dial")
        }
    }

    /** The switch's runMethod: same dial as runMethod, but the
     *  stale-TUN guard is skipped (the TUN is up by design), the
     *  config is the Intent's (no rebuild), and a failure returns
     *  false WITHOUT fail() — the caller revert-dials instead of
     *  tearing the session down. */
    private fun runMethodSwitch(configJson: String, myGen: Int, mySwitchGen: Int): Boolean {
        // v1.23 — no loop-deadline anchor any more (the
        // sequential loop is deleted — see runMethod); the
        // switch dial's deadline is anchored at the dial's own
        // start, like the connect's.
        val allEntries = PsiphonConfig.serverEntries(this)
        if (allEntries.isEmpty()) {
            log("Psiphon switch: no server entries — switch failed")
            return false
        }
        val method = currentMethod.ifBlank { methodOverride ?: PsiphonMethodsPure.METHOD_DIRECT }
        // v1.21: the switch dials the same filtered entries and
        // the same path as the connect (direct = chained, cdn /
        // conduit = direct dial) — a switch must never silently
        // re-chain or switch provider.
        val switchProvider = providerForMethod(method)
        // v1.24 (Bug 1) — the switch re-dials into the SAME
        // datastore the connect used (same (method, provider)
        // derivation, read-only, no wipe — the union is
        // same-provider, so no leak). The switch config rides
        // from the Intent (BUG-18); this log is the device
        // evidence the derivation agrees.
        try {
            val dataRoot = PsiphonConfig.dataRootDirectory(this, method, switchProvider)
            log("Psiphon datastore (switch): $dataRoot")
        } catch (_: Exception) {}
        val entries = PsiphonConfigPure.filterEntriesForDial(allEntries, method, switchProvider)
        val egress = PsiphonMethodsPure.egressForRung(wantedExit)
        val timeoutSeconds = PsiphonMethodsPure.methodTimeoutSeconds(method)
        // The zero-candidate check, switch-side: a region the
        // method cannot serve fails fast, never loops.
        val dialableHere = try {
            PsiphonConfigPure.dialableCount(entries, method, egress)
        } catch (_: Exception) { -1 }
        if (dialableHere == 0) {
            val reason = providerFailReason(switchProvider, method, egress)
                ?: "no dialable servers for method=$method region=${egress.ifBlank { "auto" }}"
            log("Psiphon switch: $reason — switch failed fast")
            return false
        }
        // v1.23 — the switch dial's ordered entries, like the
        // connect's: cdn orders the filtered list (provider +
        // region + last-verified first); direct / conduit use
        // the filtered list as-is. ONE startTunneling over the
        // whole list (parallel establishment) — the v1.22
        // sequential loop is deleted. The revert-dial of the
        // old exit on failure stays as-is (the caller
        // re-issues SWITCH_EXIT; this function never fails
        // the session itself).
        val switchEntries: List<String> = if (method == PsiphonMethodsPure.METHOD_CDN) {
            val lastEntry = try { PsiphonConnect.readLastEntry(this) } catch (_: Exception) { null }
            val ordered = try {
                PsiphonConfigPure.candidatesForDial(allEntries, method, switchProvider, egress, lastEntry)
            } catch (_: Exception) { emptyList() }
            // v1.26 (CDN-edge bug): same edge restriction as runMethod.
            if (PsiphonMethodsPure.sanitizeCdnProvider(switchProvider) == PsiphonMethodsPure.CDN_EDGE &&
                configJson.isNotBlank()) {
                if (EdgeFallbackPure.noEdgeFrontedEntries(ordered))
                    EdgeFallbackPure.edgeDialEntries(ordered, PsiphonConfigPure.preresolvedProviderKeys(configJson))
                else EdgeStrictPure.edgeDialEntries(ordered,
                    PsiphonConfigPure.preresolvedProviderKeys(configJson))
            } else ordered
        } else entries
        val entriesText = switchEntries.joinToString("\n").trim()
        currentConfigJson = configJson
        step("Psiphon switch: dialling method $method for exit ${egress.ifBlank { "auto" }} (switch $mySwitchGen)")
        if (stopped || myGen != runGen || mySwitchGen != switchGen) return false
        val switchDialStartedAtMs = System.currentTimeMillis()
        val started = startOneTunnel(entriesText, myGen)
        if (!started) {
            log("Psiphon switch: startTunneling failed — switch failed")
            return false
        }
        val watchdogMs = (timeoutSeconds + PsiphonMethodsPure.WATCHDOG_GRACE_SECONDS) * 1_000L
        val switchDeadlineMs = PsiphonRunGuardPure.attemptDeadlineMs(switchDialStartedAtMs, watchdogMs)
        val verdict = waitForMethodUntil(switchDeadlineMs, myGen)
        if (myGen != runGen || mySwitchGen != switchGen) return false
        if (stopped) return false
        if (verdict == METHOD_CONNECTED) {
            step("Psiphon switch: new exit connected")
            return true
        }
        // v1.23: the actual elapsed seconds, never the budget
        // length (see runMethod's watchdog log).
        log("Psiphon switch: new exit did not connect (verdict $verdict, " +
            "${PsiphonRunGuardPure.elapsedSeconds(switchDialStartedAtMs, System.currentTimeMillis())}s elapsed of ${watchdogMs / 1000}s budget)")
        stopOneTunnel(myGen)
        return false
    }

    override fun onDestroy() {
        destroyed = true
        // v1.43 (B14, log SEQb 17:10:04): one stop produced 4x "service
        // destroyed" + 4 teardown markers — the teardown + marker run
        // ONCE per service instance.
        if (!destroyOnce.compareAndSet(false, true)) {
            try { log("Psiphon service onDestroy repeated — ignored (teardown already ran)") } catch (_: Exception) {}
            try { super.onDestroy() } catch (_: Throwable) {}
            return
        }
        try { log("Psiphon service destroyed") } catch (_: Exception) {}
        // v1.19 (user TOP priority): the death marker is written
        // SYNCHRONOUSLY here, before super.onDestroy() — the main
        // process's disconnect proof reads it (service-dead half),
        // and a reaped process can never write it afterwards.
        try {
            java.io.File(filesDir, "psiphon_service_dead").writeText("${System.currentTimeMillis()}")
        } catch (_: Exception) {}
        stopPsiphon()
        // v1.33: the service is gone — nothing of it may stay in the shade.
        try {
            synchronized(notifLock) { notifSuppressed = true }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            synchronized(notifLock) { nm.cancel(NOTIF_ID) }
        } catch (_: Throwable) {}
        super.onDestroy()
    }
}
