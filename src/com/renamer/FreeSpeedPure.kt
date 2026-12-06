package com.renamer

/**
 * 2.27 (Group D) — pure helpers for the free-config
 * speed test: the Telegram gate, the data-efficient speed
 * probe bound, and the sort-by-speed order.
 * (v1.3: the v2ray free-config import that used these
 * helpers is removed; the pure probe helpers stay —
 * they are engine-neutral and the WARP path uses them.)
 *
 * Pure JVM (no Android imports): the JVM harness
 * compiles this file for real and asserts the
 * behaviour below; the Activities call the same
 * constants / functions on the device.
 *
 * (a) TELEGRAM GATE — every free config is checked
 * before it is added: can it open Telegram? The
 * check is REAL TRAFFIC through the config, not a
 * ping: the caller passes the same through-tunnel
 * measurement the ping test uses
 * (XraySpeedtest.measureOneWithUrl, via the
 * config's own outbound, or its ViaHop1 twin while
 * the reviver is on) against TELEGRAM_PROBE_URL —
 * a full TLS request through the tunnel that only
 * succeeds when real traffic comes back. A config
 * that fails the probe is dropped, never added.
 * applyTelegramGate is the pure shape of that
 * gate (the probe itself is injected, so the
 * harness drives it with a mock pass/fail probe);
 * FreeConfigs.pingStreamingFree applies the real
 * probe as its filterCheck in EVERY fetch mode.
 *
 * (g) DATA EFFICIENCY — the post-add speed test
 * downloads at most SPEED_PROBE_BYTES (64 KiB)
 * per config: the probe URL asks the server for
 * exactly that many bytes
 * (__down?bytes=65536) AND the reader stops at
 * the same cap, so a slow or lying server cannot
 * push more through. 15 configs cost at most
 * 15 x 64 KiB = 960 KiB of body bytes in total
 * (plus TLS/HTTP handshake + headers only — no
 * further payload). The old per-config speed
 * probe (XraySpeedtest.measureDownloadMbps)
 * downloads 2 MB per config — 30 MB for a full
 * batch — and is NOT used here.
 * boundedReadBytes is the exact read-loop rule
 * the Android probe uses, run here over an
 * in-memory stream so the harness measures the
 * real cap instead of trusting the constant.
 */
object FreeSpeedPure {

    /** The Telegram probe target: a real HTTPS
     *  request through the config. A 200/204-style
     *  success (measureOneWithUrl >= 0) means real
     *  traffic came back through the tunnel. */
    const val TELEGRAM_PROBE_URL = "https://telegram.org"

    /** Per-config speed-probe body cap, in bytes.
     *  64 KiB: big enough to time (tens of KB/s
     *  still separate fast from slow over the
     *  8 s timeout), small enough to stay cheap. */
    const val SPEED_PROBE_BYTES = 65536L

    /** Per-config speed-probe wall timeout. */
    const val SPEED_PROBE_TIMEOUT_MS = 8000L

    /** The speed-probe URL: Cloudflare's speed
     *  test, asked for exactly SPEED_PROBE_BYTES.
     *  The server sends no more than this many
     *  body bytes; the reader caps at the same
     *  number, so the bound holds even if the
     *  server ignores the query. */
    fun speedProbeUrl(): String =
        "https://speed.cloudflare.com/__down?bytes=$SPEED_PROBE_BYTES"

    /** Worst-case body bytes for a whole post-add
     *  speed run over [configCount] configs. */
    fun probeBudgetBytes(configCount: Int): Long =
        configCount * SPEED_PROBE_BYTES

    /**
     * The exact bounded read loop the Android
     * speed probe uses, over a byte array that
     * stands in for the download stream: read in
     * 32 KiB chunks and stop the moment the cap
     * is reached (or the stream ends). Returns
     * the bytes actually taken — never more than
     * [cap], whatever the stream offers.
     */
    fun boundedReadBytes(streamBytes: ByteArray, cap: Long = SPEED_PROBE_BYTES): Long {
        var taken = 0L
        var pos = 0
        val chunk = 32 * 1024
        while (pos < streamBytes.size && taken < cap) {
            val want = minOf(chunk.toLong(), cap - taken, (streamBytes.size - pos).toLong())
            if (want <= 0) break
            pos += want.toInt()
            taken += want
        }
        return taken
    }

    /** One config's speed-probe result: KB/s, or
     *  a value <= 0 when the probe failed (the
     *  config carried no measurable download). */
    data class SpeedResult(val cfg: String, val kbps: Double)

    /**
     * Sort-by-speed order (f): fastest first;
     * configs whose probe failed (kbps <= 0)
     * go last, in their original relative order.
     * Stable: equal speeds keep input order.
     */
    fun sortBySpeed(results: List<SpeedResult>): List<SpeedResult> {
        val ok = results.filter { it.kbps > 0 }.sortedByDescending { it.kbps }
        val failed = results.filter { it.kbps <= 0 }
        return ok + failed
    }
}
