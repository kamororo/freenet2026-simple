package com.renamer

/** v1.12 — the one-live-session gate, pure form.
 *
 * The gate never belonged to any one engine — it is the rule that
 * a live session, of ANY engine, refuses a new launch until it is
 * stopped first (tap = disconnect / cancel). It was first written
 * in v1.10 (fix c) inside a per-engine pure helper; it moves here
 * under its own name in v1.12 because SimpleConnect's launch
 * funnels (connectSingle / probeEngine) still enforce it.
 *
 * [live] is the live session's engine key ("warp" / "psiphon" /
 * null when none); [requested] is the engine asking to start.
 * A live session — the SAME engine or another — refuses a new
 * launch: the live one must be stopped first. The check keys on
 * the SERVICE session (SimpleConnect.liveEngine), so a
 * control-plane leg with no service session never passes
 * through this gate. Pure Kotlin so the JVM suite pins it. */
object SessionGatePure {

    /**
     * May [requested] start while [live] is the live session's
     * engine key ("warp" / "psiphon" / null when none)? */
    fun mayStartSession(live: String?, requested: String): Boolean = live == null
}
