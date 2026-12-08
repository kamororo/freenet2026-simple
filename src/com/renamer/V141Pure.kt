package com.renamer

/*
 * v1.41 — the false-DEAD judge fix (log 6RyQ, 2026-12-08 13:15 Tehran).
 *
 * Evidence (6RyQ): the Fastly tunnel lUkWvBBj was live — the library's
 * own TotalBytesTransferred at teardown read received 95917 / sent 190731,
 * and tunnel-core counts ONLY port-forward payload there (tunnel.go:
 * DialTCPChannel wraps every port-forward conn in bytesTransferredConn,
 * the notice ticker sums recentBytesSent/Received) — i.e. ~96 KB of real
 * user traffic. Yet the app's judge said "DEAD — carried 0 bytes (first
 * look none, dead-check none)", demoted the working edge 90.98.0.16 and
 * re-dialled Fastly on other IPs, none of which handshook (28 s timeout,
 * "Fastly failed").
 *
 * Code cause (ConnVerify.downloadThroughSocks, v1.39/v1.40):
 *   1. ssl.soTimeout = 1_000 BEFORE startHandshake(): a TLS handshake
 *      through a fronted-meek tunnel needs several meek round trips
 *      (each one a CDN HTTP request/response), routinely > 1 s, so the
 *      handshake threw SocketTimeoutException -> look = null.
 *   2. In the body loop a 1 s read timeout was mapped to -1 and BROKE
 *      the loop ("if (n < 0) break") — a timeout was treated as EOF, so
 *      the first body byte had to arrive within 1 s of the request.
 *   Both looks therefore fail on any tunnel slower than ~1 s RTT, which
 *   is every meek tunnel on an Iranian line.
 *
 * Fix: the look's own deadline governs everything (SOCKS connect,
 * handshake, reads); a read timeout re-reads until the deadline; a
 * completed TLS handshake through the tunnel is itself proof of real
 * traffic (the far server's certificate crossed the tunnel). And the
 * verdict is never DEAD while the library has counted real port-forward
 * bytes for this tunnel (>= LIVE_RX_FLOOR_BYTES) — the judge is one
 * probe; the library sees all of the user's traffic.
 *
 * Also: onBytesTransferred receives PER-PERIOD DELTAS (tunnel.go:
 * recentBytesSent.Swap(0) each tick), but the service stored them as
 * if they were totals ("totalSent = sent"), so every consumer that
 * reads them as cumulative totals (notification speeds, widget speeds
 * via psiphon_bytes.txt) saw garbage. They are accumulated now.
 */
object JudgeEvidencePure {

    /** Library-counted port-forward bytes received since the tunnel
     *  connected that prove the tunnel carries real traffic even when
     *  the judge's single probe got nothing. 8 KiB is above one TLS
     *  handshake's certificate chain (the judge's own probe) and far
     *  above SSH keep-alives (which are not port-forward bytes and are
     *  not counted by the library anyway). 6RyQ's live tunnel had
     *  95917 at the verdict. */
    const val LIVE_RX_FLOOR_BYTES = 8_192L

    /** Body-less proof marker: the TLS handshake completed through the
     *  tunnel (certificate received from the far server). */
    const val HANDSHAKE_PROOF_BYTES = 1L

    /** Per-read slice inside a look: a timed-out slice is NOT EOF, the
     *  loop reads again until the look's deadline. */
    const val READ_SLICE_MS = 1_000L

    /** The SOCKS connect (Psiphon replies only after the server-side
     *  dial) may use at most this much of a look. */
    const val SOCKS_CONNECT_CAP_MS = 5_000L

    enum class Verdict { CARRIES_PROBE, CARRIES_LIBRARY, DEAD }

    /** The final verdict: the probe proves it, or the library's own
     *  byte count proves it; only when BOTH are empty is it DEAD. */
    fun verdict(firstBytes: Long?, secondBytes: Long?, libraryRxSinceConnect: Long): Verdict = when {
        (firstBytes ?: 0L) > 0L || (secondBytes ?: 0L) > 0L -> Verdict.CARRIES_PROBE
        libraryRxSinceConnect >= LIVE_RX_FLOOR_BYTES -> Verdict.CARRIES_LIBRARY
        else -> Verdict.DEAD
    }

    /** Only a DEAD verdict may demote the lead edge / pair. */
    fun shouldDemote(v: Verdict): Boolean = v == Verdict.DEAD

    /** The TLS handshake may use the whole remaining look window
     *  (never the old fixed 1 s). At least 1 ms so a socket timeout of
     *  0 (= infinite) can never be set. */
    fun handshakeTimeoutMs(leftMs: Long): Int = leftMs.coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()

    /** One read slice: at most READ_SLICE_MS, never past the deadline,
     *  at least 1 ms. */
    fun readSliceMs(leftMs: Long): Int = leftMs.coerceIn(1L, READ_SLICE_MS).toInt()

    /** SOCKS connect timeout for a look with [leftMs] remaining. */
    fun socksConnectMs(leftMs: Long): Int = leftMs.coerceIn(1L, SOCKS_CONNECT_CAP_MS).toInt()

    /** A timed-out read slice continues the loop while time is left
     *  (the v1.39 code treated it as EOF and broke out). */
    fun continueAfterReadTimeout(leftMs: Long): Boolean = leftMs > 0L

    /** The look's result: body bytes when any arrived, else the
     *  handshake proof when the handshake completed, else null. */
    fun lookResult(bodyBytes: Long, handshakeDone: Boolean): Long? = when {
        bodyBytes > 0L -> bodyBytes
        handshakeDone -> HANDSHAKE_PROOF_BYTES
        else -> null
    }

    /** onBytesTransferred carries per-period DELTAS: accumulate. A
     *  negative / unset running total (-1 = no data yet) starts at 0;
     *  a negative delta is ignored. */
    fun accumulate(runningTotal: Long, delta: Long): Long =
        (if (runningTotal < 0L) 0L else runningTotal) + (if (delta > 0L) delta else 0L)

    /** Heartbeat: the library counted >= LIVE_RX_FLOOR_BYTES of real
     *  traffic between two beats — the tunnel is alive even if the
     *  probe connection failed. */
    fun heartbeatAliveByLibrary(prevRx: Long, curRx: Long): Boolean =
        curRx - prevRx >= LIVE_RX_FLOOR_BYTES

    fun deadLogLine(first: Long?, second: Long?, libraryRx: Long, demotedIp: String?): String =
        "Psiphon tunnel judge: DEAD — the probe got nothing (first look ${first ?: "none"}, " +
            "dead-check ${second ?: "none"}) AND the library counted only $libraryRx bytes of real traffic " +
            "(< $LIVE_RX_FLOOR_BYTES) — dropping this server/edge" +
            (if (demotedIp != null) " (demoted $demotedIp)" else "") + " and trying the next candidate"

    fun libraryKeptLogLine(first: Long?, second: Long?, libraryRx: Long): String =
        "Psiphon tunnel judge: probe inconclusive (first look ${first ?: "none"}, dead-check ${second ?: "none"}) " +
            "but the library counted $libraryRx bytes of real traffic through this tunnel — CARRIES, kept, NOT demoted"
}
