package com.renamer

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.util.Log

/**
 * Runs tun2proxy in its own OS process (`:tun`, see AndroidManifest).
 * Ported verbatim from MLM v1.2.45
 * (app/src/main/java/com/mlmvpn/scanner/tun/Tun2proxyHostService.kt),
 * package adapted to com.renamer; `Native.runTun2proxy` is
 * [com.therealaleph.mhrv.Native] here.
 *
 * WHY THIS EXISTS
 * ---------------
 * The tun2proxy native core does not let its host process outlive it. A few seconds after a
 * teardown that looks completely clean it calls exit(255) from native code: no signal, no
 * tombstone, no Java exception, nothing in logcat -- ApplicationExitInfo just reports
 * REASON_EXIT_SELF status=255. Nothing in-process can catch or prevent a clean native exit.
 *
 * Because it cannot be prevented, the only real fix is to make it not matter: run tun2proxy
 * somewhere whose death costs nothing. When this process exits(255), Android reaps it and the
 * app's main process -- UI, VPN service, engine state, everything the user is looking at --
 * never notices.
 *
 * WHY A MESSENGER AND NOT startService EXTRAS
 * -------------------------------------------
 * A ParcelFileDescriptor cannot travel in an Intent handed to startService. That Intent is
 * parceled by ActivityManager on its way through, and the platform refuses to serialize file
 * descriptors there ("Not allowed to write file descriptors here"). A bound Messenger is a
 * DIRECT binder transaction between the two processes, which is exactly where fd passing is
 * allowed. Sending the fd the wrong way makes the start throw, the engine abort, and the tunnel
 * come up and drop immediately.
 *
 * OWNERSHIP OF THE TUN FD
 * -----------------------
 * Binder DUPLICATES the descriptor on the way in: the sender keeps its own, this process gets
 * another. Both stay open for the life of the tunnel (the TUN goes down when the last one
 * closes), and tun2proxy always runs with `--close-fd-on-drop false` so it never closes a
 * descriptor it does not own -- the fdsan abort that produces is the one native crash on this
 * app that ever left a readable backtrace.
 */
class Tun2proxyHostService : Service() {

    // v1.19 (audit BUG-23): the crash catcher, first thing.
    override fun onCreate() {
        super.onCreate()
        try { CrashCatcher.install(this) } catch (_: Exception) {}
    }

    companion object {
        const val MSG_START = 1
        const val MSG_STOP = 2
        /** v1.12 BSTa: the host acks a start — the worker is
         *  running with the new fd (or the start was refused).
         *  The client waits up to 15 s for one of these; a bare
         *  send used to return true while the start was ignored. */
        const val MSG_STARTED = 3
        const val MSG_START_FAILED = 4
        /**
         * v1.16 (item 5): the host acks a stop — the worker is
         * DEAD (stopTun2proxy returned) and the TUN's host copy
         * is about to close. The client's stopAndWait proves the
         * :tun worker is gone from this ack (or from the process
         * dying) before the UI reports disconnected. No ack is
         * sent when the host kills its own process instead — the
         * client's onServiceDisconnected is the proof then.
         */
        const val MSG_STOPPED = 5

        /** ParcelFileDescriptor for the TUN. Duplicated by binder; this process owns its copy. */
        const val KEY_TUN_FD = "tun_fd"
        /** Everything for the tun2proxy CLI except `--tun-fd`, which is process-local. */
        const val KEY_CLI_ARGS = "cli_args"
        const val KEY_MTU = "mtu"

        private const val TAG = "Tun2proxyHost"

        /**
         * How long to let tun2proxy unwind by itself before signalling it.
         *
         * Generous for the reason MLM's AetherTunEngine documents: measured on device the natural
         * shutdown finished 3.10s after stop while the grace period was 3.00s, so the
         * cooperative stop fired 90ms before the worker would have exited on its own -- putting
         * a second shutdown into the library while the first was still unwinding.
         */
        private const val GRACE_JOIN_MS = 6_000L
    }

    @Volatile private var worker: Thread? = null
    private var tunPfd: ParcelFileDescriptor? = null
    @Volatile private var running = false

    private val messenger = Messenger(Handler(Looper.getMainLooper()) { msg ->
        when (msg.what) {
            MSG_START -> { start(msg); true }
            MSG_STOP -> {
                // v1.16 (item 5): the stop is acked AFTER the
                // worker is dead, so the client can PROVE the
                // :tun worker is gone (or learn it from the
                // process dying) instead of assuming it.
                // v1.28 (item 9): a user stop is FAST — tun2proxy is
                // signalled at once (no 6 s natural-exit grace: with
                // the TUN still open the worker never exits on its
                // own, so the grace was pure delay — log biRp:
                // disconnect 01:50:28.50 → proven 01:50:34.84 and
                // 01:52:22.48 → 01:52:28.82, 6.3 s each). The join
                // is bounded by DisconnectUiPure.TUN_FAST_STOP_JOIN_MS,
                // then this process ends itself (the VPN side
                // already treats that as the stop proof).
                stopTun2proxy(fast = true)
                try { msg.replyTo?.send(Message.obtain(null, MSG_STOPPED)) } catch (_: Exception) {}
                stopSelf()
                true
            }
            else -> false
        }
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun start(msg: Message) {
        val data = msg.data
        data.classLoader = javaClass.classLoader
        @Suppress("DEPRECATION")
        val pfd = data.getParcelable<ParcelFileDescriptor>(KEY_TUN_FD)
        val baseArgs = data.getString(KEY_CLI_ARGS)
        val mtu = data.getInt(KEY_MTU, 1500)
        val replyTo = msg.replyTo
        if (pfd == null || baseArgs == null) {
            Log.e(TAG, "start missing tun fd or args -- nothing to run")
            try { replyTo?.send(Message.obtain(null, MSG_START_FAILED)) } catch (_: Exception) {}
            return
        }
        // v1.12 BSTa — a start while tun2proxy is already running
        // RESTARTS in place instead of being ignored. The ignore
        // was the false-green hole: the new TUN was never bridged
        // (the old worker kept routing the dead one) while the
        // caller logged "Whole-device routing active" and went
        // green. The stop + start run on a worker thread — the
        // fast stop signals the library at once (no 6 s grace:
        // a stale bridge must die now, not after a grace), then
        // the new worker starts with the new fd/args and acks
        // the client (MSG_STARTED) from inside its thread.
        Thread({
            if (running) {
                Log.w(TAG, "start while tun2proxy already running -- restarting in place (new fd=${pfd.fd})")
                stopTun2proxy(fast = true)
            }
            startWorker(pfd, baseArgs, mtu, replyTo)
        }, "tun2proxy-host-start").start()
    }

    private fun startWorker(pfd: ParcelFileDescriptor, baseArgs: String, mtu: Int, replyTo: Messenger?) {
        tunPfd = pfd
        // The fd NUMBER is process-local, so it is filled in here rather than by the caller.
        // No logging: tun2proxy 0.7.21's log callback panics on a line holding a NUL byte, which
        // a malformed DNS name in an app's query puts there (MLM crashes #1120: every one of its
        // 57 reports of 1.2.43 and 1.2.44). Put in place of the caller's own --verbosity, since
        // tun2proxy refuses the option twice.
        // v1.16 (item 3): the final args come from TunCliArgsPure
        // — the old code built them inline here and NEVER added
        // --close-fd-on-drop false (the KDoc claimed it did), so
        // native closed the fd the host's ParcelFileDescriptor
        // still owned and fdsan aborted the :tun process.
        val cliArgs = TunCliArgsPure.build(baseArgs, pfd.fd)
        Log.i(TAG, "starting tun2proxy in :tun process (fd=${pfd.fd}, mtu=$mtu)")

        running = true
        worker = Thread({
            try {
                // v1.12: ack the client that the worker is running
                // with this fd — sent before the blocking native
                // call, so it proves the worker thread is up (the
                // traffic-verify gate, not this ack, proves the
                // bridge actually routes).
                try { replyTo?.send(Message.obtain(null, MSG_STARTED)) } catch (_: Exception) {}
                val t0 = System.currentTimeMillis()
                val rc = com.therealaleph.mhrv.Native.runTun2proxy(cliArgs, mtu)
                Log.i(TAG, "tun2proxy exited rc=$rc")
                // v1.43 (S12): SAFE FALLBACK — a run with --udpgw-server
                // that returns within 3 s without our stop failed to start
                // (bad option / udpgw setup): re-run ONCE with the same fd
                // and no udpgw (TCP-only, the v1.42 bridge).
                if (worker === Thread.currentThread() &&
                    UdpGwArgsPure.retryWithoutUdpgw(cliArgs, System.currentTimeMillis() - t0, stopRequested = false)) {
                    val plain = UdpGwArgsPure.stripUdpgw(cliArgs)
                    Log.w(TAG, "tun2proxy with udpgw exited after ${System.currentTimeMillis() - t0}ms (rc=$rc) — re-running WITHOUT udpgw")
                    val rc2 = com.therealaleph.mhrv.Native.runTun2proxy(plain, mtu)
                    Log.i(TAG, "tun2proxy (no udpgw) exited rc=$rc2")
                }
            } catch (t: Throwable) {
                Log.e(TAG, "tun2proxy threw: ${t.message}")
            } finally {
                running = false
            }
        }, "tun2proxy-host").apply { start() }
    }

    /**
     * Mirrors the teardown MLM's AetherTunEngine used to perform in-process: let the worker settle on
     * its own first, and only signal the library if it is still up. Two shutdowns racing through
     * the same native teardown is what produced the delayed crash in the first place.
     *
     * If it exits(255) anyway, that now kills only this process.
     *
     * v1.12 BSTa — [fast]: the restart-in-place path (a new start
     * arrived while the old worker still runs). The grace join is
     * skipped and the library is signalled at once: a stale
     * bridge must die NOW so the new worker can take the new fd,
     * not after a 6 s grace during which the new TUN is unrouted.
     * The graceful path (MSG_STOP / onDestroy) keeps the grace.
     */
    private fun stopTun2proxy(fast: Boolean = false) {
        val w = worker
        worker = null
        // v1.19 (audit slice 1 — the icon stays): the host copy
        // of the TUN fd is closed even when no worker exists.
        // The old early return (worker == null) leaked the host
        // fd while still sending MSG_STOPPED — the TUN + the
        // status-bar icon survived the PsiphonVpnService death.
        if (w == null) {
            try { tunPfd?.close() } catch (t: Throwable) { Log.w(TAG, "closing tun pfd (no worker): ${t.message}") }
            tunPfd = null
            return
        }

        if (!fast) {
            val deadline = System.currentTimeMillis() + GRACE_JOIN_MS
            while (System.currentTimeMillis() < deadline) {
                if (!w.isAlive) break
                try { Thread.sleep(50) } catch (_: InterruptedException) { break }
            }
        } else {
            Log.i(TAG, "tun2proxy fast stop (restart in place) -- signalling at once, no grace")
        }

        if (w.isAlive && running) {
            Log.i(TAG, "tun2proxy still running after grace period -- signalling stop")
            val stopper = Thread({
                try { com.github.shadowsocks.bg.Tun2proxy.stop() } catch (t: Throwable) {
                    Log.w(TAG, "Tun2proxy.stop threw: ${t.message}")
                }
            }, "tun2proxy-host-stop").apply { start() }
            try { stopper.join(if (fast) 1_000L else 2_000L) } catch (_: InterruptedException) {}
        }

        try { w.join(if (fast) DisconnectUiPure.TUN_FAST_STOP_JOIN_MS else 4_000L) } catch (_: InterruptedException) {}
        if (w.isAlive) {
            // Closing the TUN under a tun2proxy that is still reading it ended in fdsan's
            // close, and a next start here would be ignored while it runs. This process exists
            // only for it: end it, which lets go of the TUN without a close; the VPN side
            // expects this (exit(255)).
            Log.w(TAG, "tun2proxy thread still alive after join -- ending the :tun process")
            android.os.Process.killProcess(android.os.Process.myPid())
            return
        }

        // Our duplicate of the TUN descriptor. The VPN process still holds its own.
        try { tunPfd?.close() } catch (t: Throwable) { Log.w(TAG, "closing tun pfd: ${t.message}") }
        tunPfd = null
    }

    override fun onDestroy() {
        stopTun2proxy()
        super.onDestroy()
    }
}
