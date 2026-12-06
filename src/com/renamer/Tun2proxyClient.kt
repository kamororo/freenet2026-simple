package com.renamer

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.ParcelFileDescriptor
import android.util.Log
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Starts and stops tun2proxy in the `:tun` process, in place of calling `Native.runTun2proxy`
 * in-process. See [Tun2proxyHostService] for why tun2proxy is not allowed to run in the app's
 * own process, and why the TUN descriptor goes over a bound Messenger rather than an Intent.
 *
 * Ported verbatim from MLM v1.2.45
 * (app/src/main/java/com/mlmvpn/scanner/tun/Tun2proxyClient.kt),
 * package adapted to com.renamer.
 */
object Tun2proxyClient {

    private const val TAG = "Tun2proxyClient"
    private const val BIND_TIMEOUT_MS = 5_000L
    /** v1.12 BSTa: how long to wait for the host's MSG_STARTED /
     *  MSG_START_FAILED ack after sending a start. */
    private const val START_ACK_TIMEOUT_MS = 15_000L
    /** v1.16 (item 5): how long stopAndWait waits for the
     *  MSG_STOPPED ack / process death — the host's grace is
     *  6 s, then a 2 s stop-signal join and a 4 s worker join. */
    const val STOP_WAIT_TIMEOUT_MS = 12_000L

    private var connection: ServiceConnection? = null
    @Volatile private var host: Messenger? = null
    /** v1.16 (item 5): the in-flight stopAndWait latch, counted
     *  down by the host's MSG_STOPPED ack or by the :tun
     *  process dying (onServiceDisconnected). */
    @Volatile private var stopLatch: CountDownLatch? = null

    /**
     * Hands the TUN to the `:tun` process. Blocks briefly while the service binds, so call it
     * off the main thread (both callers already run on a background dispatcher).
     *
     * @param rawTunFd a fd this process owns and KEEPS owning. Binder duplicates it for the host
     *   rather than transferring it, so the caller must still close its own during teardown --
     *   the TUN stays up only while at least one descriptor for it is open.
     * @param cliArgs the tun2proxy command line WITHOUT `--tun-fd`; the host fills that in with
     *   its own descriptor number, because fd numbers mean nothing across processes.
     * @return false if the host could not be reached, in which case nothing was started.
     */
    fun start(context: Context, rawTunFd: Int, cliArgs: String, mtu: Int): Boolean {
        val app = context.applicationContext
        val messenger = bind(app) ?: run {
            Log.e(TAG, "could not bind Tun2proxyHostService")
            return false
        }

        // fromFd(), never adoptFd(): adoptFd would make the ParcelFileDescriptor the owner and
        // close the caller's descriptor when released, taking the TUN down under the engine
        // that is still using it.
        val pfd = try {
            ParcelFileDescriptor.fromFd(rawTunFd)
        } catch (t: Throwable) {
            Log.e(TAG, "could not wrap tun fd $rawTunFd: ${t.message}")
            return false
        }

        // v1.12 BSTa — wait for the host's start ack: MSG_STARTED
        // (the worker is running with this fd) or MSG_START_FAILED.
        // A bare send used to return true while the host IGNORED
        // the start (already running) — the new TUN was never
        // bridged, yet the caller logged "Whole-device routing
        // active" and went green on 0 bytes. A timeout or a
        // refusal is now false, and the caller fails the run.
        val ackStarted = java.util.concurrent.atomic.AtomicBoolean(false)
        val ackLatch = CountDownLatch(1)
        val replyMessenger = Messenger(android.os.Handler(android.os.Looper.getMainLooper()) { msg ->
            when (msg.what) {
                Tun2proxyHostService.MSG_STARTED -> {
                    ackStarted.set(true)
                    ackLatch.countDown()
                    true
                }
                Tun2proxyHostService.MSG_START_FAILED -> {
                    ackLatch.countDown()
                    true
                }
                else -> false
            }
        })

        return try {
            val msg = Message.obtain(null, Tun2proxyHostService.MSG_START).apply {
                replyTo = replyMessenger
                data = Bundle().apply {
                    putParcelable(Tun2proxyHostService.KEY_TUN_FD, pfd)
                    putString(Tun2proxyHostService.KEY_CLI_ARGS, cliArgs)
                    putInt(Tun2proxyHostService.KEY_MTU, mtu)
                }
            }
            messenger.send(msg)
            Log.i(TAG, "tun2proxy start sent to :tun process — waiting for start ack")
            val acked = ackLatch.await(START_ACK_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!acked) {
                Log.e(TAG, "tun2proxy start ack timed out after ${START_ACK_TIMEOUT_MS / 1000}s — the bridge is not up")
                return false
            }
            if (!ackStarted.get()) {
                Log.e(TAG, "tun2proxy host refused the start (MSG_START_FAILED)")
                return false
            }
            Log.i(TAG, "tun2proxy start acked by :tun process")
            true
        } catch (t: Throwable) {
            Log.e(TAG, "could not send start to host: ${t.message}")
            false
        } finally {
            // The host has its own duplicate now; this one is ours to drop.
            try { pfd.close() } catch (_: Throwable) {}
        }
    }

    /**
     * Asks the `:tun` process to tear tun2proxy down, and lets go of it.
     *
     * Returns immediately: the teardown runs over there, and so does the exit(255) that may
     * follow it. Callers do not need to wait for or care about either -- that is the point.
     */
    fun stop(context: Context) {
        try { host?.send(Message.obtain(null, Tun2proxyHostService.MSG_STOP)) } catch (t: Throwable) {
            Log.w(TAG, "could not signal host: ${t.message}")
        }
        host = null
        connection?.let {
            try { context.applicationContext.unbindService(it) } catch (t: Throwable) {
                Log.w(TAG, "unbind failed: ${t.message}")
            }
        }
        connection = null
    }

    /**
     * v1.16 (item 5) — like [stop], but PROVES the :tun worker
     * is dead before returning: waits for the host's
     * MSG_STOPPED ack (sent after stopTun2proxy() returns) or
     * for the :tun process to die (onServiceDisconnected —
     * the host kills its own process when the worker will not
     * die, and the native core may exit(255) on teardown).
     * Returns true when the worker is proven dead, false on
     * timeout — the disconnect then proceeds anyway (bounded,
     * never hangs the UI) but the missing proof is logged.
     * MUST be called OFF the main thread: it blocks up to
     * [timeoutMs] (the host's grace is 6 s + joins, so 12 s
     * covers the worst path). True also when no binding ever
     * existed (nothing was started through this client).
     */
    fun stopAndWait(context: Context, timeoutMs: Long = STOP_WAIT_TIMEOUT_MS): Boolean {
        if (host == null && connection == null) return true
        val messenger = host ?: bind(context.applicationContext) ?: return false
        val latch = CountDownLatch(1)
        stopLatch = latch
        val reply = Messenger(android.os.Handler(android.os.Looper.getMainLooper()) { msg ->
            if (msg.what == Tun2proxyHostService.MSG_STOPPED) {
                latch.countDown()
                true
            } else false
        })
        return try {
            try {
                val stopMsg = Message.obtain(null, Tun2proxyHostService.MSG_STOP).apply {
                    replyTo = reply
                }
                messenger.send(stopMsg)
            } catch (t: Throwable) {
                Log.w(TAG, "could not signal host stop: ${t.message}")
                return false
            }
            val done = try {
                latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) { false }
            if (done) Log.i(TAG, "tun2proxy stop proven — :tun worker is dead")
            else Log.w(TAG, "tun2proxy stop NOT proven after ${timeoutMs}ms — worker may still be alive")
            done
        } finally {
            stopLatch = null
            host = null
            connection?.let {
                try { context.applicationContext.unbindService(it) } catch (t: Throwable) {
                    Log.w(TAG, "unbind failed: ${t.message}")
                }
            }
            connection = null
        }
    }

    /**
     * Binds the host service and waits for the connection. The binding is kept for the life of
     * the tunnel, which is also what keeps the `:tun` process alive.
     */
    private fun bind(app: Context): Messenger? {
        host?.let { return it }

        val latch = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                host = service?.let { Messenger(it) }
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                // Expected whenever the native core exits(255) on its way out: the process is
                // gone, we simply forget it. Nothing here needs to react -- not crashing the app
                // is the entire reason tun2proxy lives over there.
                Log.i(TAG, ":tun process went away")
                host = null
                // v1.16 (item 5): the process dying IS the stop
                // proof when no ack arrives (the host kills its
                // own process when the worker will not die).
                stopLatch?.countDown()
            }
        }

        return try {
            val ok = app.bindService(
                Intent(app, Tun2proxyHostService::class.java),
                conn,
                Context.BIND_AUTO_CREATE,
            )
            if (!ok) {
                Log.e(TAG, "bindService returned false")
                try { app.unbindService(conn) } catch (_: Throwable) {}
                return null
            }
            connection = conn
            latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            host
        } catch (t: Throwable) {
            Log.e(TAG, "bind threw: ${t.message}")
            null
        }
    }
}
