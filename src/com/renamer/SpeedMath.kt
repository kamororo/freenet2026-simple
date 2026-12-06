package com.renamer

/**
 * فری‌نت ساده — live-speed rate math, pure (v1.2).
 *
 * Pure JVM (no Android imports): the JVM harness compiles this
 * file for real. The box's live download/upload speeds are the
 * delta of two cumulative byte samples over the time between
 * them; -1 means "unknown, show —" (never a fake number).
 */
object SpeedMath {

    /** KB/s from a byte delta over a time delta; -1 when the
     *  delta is unusable (no baseline yet, clock went
     *  backwards, counters reset, gap under 1 s). */
    fun rateKbps(deltaBytes: Long, deltaMs: Long): Long {
        if (deltaBytes < 0 || deltaMs < 1000) return -1L
        return deltaBytes * 1000 / deltaMs / 1024
    }

    /** (down, up) KB/s from two cumulative (rx, tx) samples;
     *  (-1, -1) when unusable. A counter that went DOWN means
     *  the source reset (new tunnel, reboot) — the caller must
     *  re-baseline instead of showing a negative rate. */
    fun speedsFromSamples(
        prevRx: Long,
        prevTx: Long,
        prevMs: Long,
        rx: Long,
        tx: Long,
        nowMs: Long
    ): Pair<Long, Long> {
        if (prevMs <= 0 || prevRx < 0 || prevTx < 0) return -1L to -1L
        if (rx < prevRx || tx < prevTx) return -1L to -1L
        val down = rateKbps(rx - prevRx, nowMs - prevMs)
        val up = rateKbps(tx - prevTx, nowMs - prevMs)
        if (down < 0 || up < 0) return -1L to -1L
        return down to up
    }

    /** True when the new sample is a counter reset (the caller
     *  must store it as the new baseline, not a rate). */
    fun isReset(prevRx: Long, prevTx: Long, rx: Long, tx: Long): Boolean =
        prevRx >= 0 && prevTx >= 0 && (rx < prevRx || tx < prevTx)
}
