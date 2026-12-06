package com.renamer

/**
 * v1.16 (item 5 — the VPN icon stays on after disconnect) —
 * the :tun stop handshake, pure so the JVM suite pins it.
 *
 * THE BUG: Tun2proxyClient.stop() was fire-and-forget (send
 * MSG_STOP, unbind at once, never wait). Disconnect closed
 * OUR copy of the TUN fd, but the :tun process holds its own
 * Binder-duplicated copy — if its worker was still alive the
 * TUN stayed up and Android kept the VPN key. A disconnect
 * must PROVE the :tun worker is dead before the UI reports
 * disconnected. The proof is one of two events: the host's
 * MSG_STOPPED ack (sent after stopTun2proxy() returns) or the
 * :tun process dying (onServiceDisconnected — the host kills
 * its own process when the worker will not die, and the
 * native core may exit(255) on teardown). A timeout with
 * neither event is UNPROVEN: the disconnect proceeds (bounded
 * — never hangs the UI) but logs that the proof is missing.
 */
object TunStopHandshakePure {

    /** The handshake's outcome: proven dead, or unproven. */
    enum class Proof { PROVEN, UNPROVEN }

    class Handshake {
        var stopSent: Boolean = false
            private set
        var acked: Boolean = false
            private set
        var processDead: Boolean = false
            private set
        var timedOut: Boolean = false
            private set

        fun sendStop() {
            stopSent = true
        }

        /** The host acked the stop (MSG_STOPPED). */
        fun onAck() {
            acked = true
        }

        /** The :tun process went away (onServiceDisconnected). */
        fun onProcessDead() {
            processDead = true
        }

        /** The wait expired with no ack and no death. */
        fun onTimeout() {
            timedOut = true
        }

        /** Proven dead = acked, or the process is gone — either
         *  one suffices, and only after a stop was sent. */
        val proven: Boolean get() = stopSent && (acked || processDead)

        val proof: Proof get() = if (proven) Proof.PROVEN else Proof.UNPROVEN
    }

    /**
     * v1.17 item 2 — the stop marker's CONTENT, not just its
     * timestamp. The :tun teardown writes the marker file
     * "psiphon_tun_stopped" as "<timestampMs> proven|unproven"
     * (proven = the worker was seen dead before the file was
     * written; unproven = the teardown timed out and the worker
     * may still be alive). The v1.16 stopAndWait() polled only
     * the timestamp, so an UNPROVEN marker counted as a proven
     * stop and the UI reported disconnected while the TUN could
     * still be up. [markerProven] returns true ONLY for a fresh
     * marker (timestamp > [sinceMs]) whose word is "proven".
     * A missing, stale, unproven, or malformed marker is NOT
     * proven — the caller must log loudly and retry the stop.
     */
    fun parseMarker(content: String?): Pair<Long, Boolean>? {
        val c = content?.trim() ?: return null
        val parts = c.split(Regex("\\s+"))
        if (parts.size < 2) return null
        val ms = parts[0].toLongOrNull() ?: return null
        return when (parts[1].lowercase()) {
            "proven" -> ms to true
            "unproven" -> ms to false
            else -> null
        }
    }

    fun markerProven(content: String?, sinceMs: Long): Boolean {
        val parsed = parseMarker(content) ?: return false
        return parsed.first > sinceMs && parsed.second
    }

    /** v1.19 — the marker's full content, written by the teardown
     *  worker ONLY AFTER closeTunFd() + stopForeground/stopSelf
     *  (v1.16 wrote it BEFORE the fd close, so "proven" lied
     *  while our TUN fd was still open and the icon stayed up).
     *  Extra tokens are ignored by [parseMarker], so older
     *  readers still parse "<ms> proven|unproven". */
    fun formatMarker(nowMs: Long, proven: Boolean, fd: Int, closed: Boolean): String =
        "$nowMs ${if (proven) "proven" else "unproven"} fd=$fd closed=$closed"
}
