package com.renamer

import kotlin.math.roundToInt

/**
 * فری‌نت ساده — the power button's halo, pure (v1.3).
 *
 * v1.3: the halo around the button is ANIMATED at LOW SPEED —
 * one slow turn per [HALO_ANIM_MS] (14 s, like Emergency's
 * slow rotating rim) — a soft 120° arc that circles the disc
 * plus a gently breathing radial glow. It runs in ALL THREE
 * states and in BOTH themes, on a transparent background,
 * and everything stays INSIDE the 300dp view (arc radius
 * 1.34 × disc = 95dp, outer edge 97.8dp < half-view 150dp),
 * so the v1.1 square/clipping can never come back.
 *
 * The halo is STATE-AWARE: its colour is always a SOFTER,
 * more muted version of the button's own colour in that
 * state — purple when disconnected, AMBER while connecting,
 * GREEN when connected — and it eases toward the new colour
 * ([HALO_COLOR_EASE] per animation frame) instead of jumping.
 *
 * Pure JVM (no Android imports): the JVM harness compiles
 * this file for real and pins the animation parameters, the
 * arc fit and the state → halo colour table.
 */
object SimpleHalo {

    /** One full turn of the halo arc, ms — LOW SPEED, the
     *  Emergency screen's slow 14 s rotating rim. */
    const val HALO_ANIM_MS = 14_000L

    /** The rotating arc's radius as a fraction of the disc
     *  radius: 1.34 × 71dp = 95dp — between the ONE ring
     *  (84dp) and the glow's edge (102dp), with its 5dp
     *  stroke the outer edge is 97.8dp — well inside the
     *  300dp view (half-view 150dp). */
    const val HALO_ARC_RADIUS_FACTOR = 1.34f

    /** The arc's sweep (degrees): a soft 120° segment, not
     *  a full ring — a full ring would read as a second
     *  button ring. */
    const val HALO_ARC_SWEEP_DEG = 120f

    /** The arc's stroke width (dp) — thin and soft. */
    const val HALO_ARC_STROKE_DP = 5

    /** The glow breathes between these alpha multipliers
     *  over one animation cycle (gentle, never flashing). */
    const val HALO_BREATHE_MIN = 0.85f
    const val HALO_BREATHE_MAX = 1.0f

    /** Colour transitions ease this far toward the target
     *  per animation frame (~60 fps → the halo settles in
     *  well under a second, with no hard jump). */
    const val HALO_COLOR_EASE = 0.12f

    /** The halo colour for a state: always a SOFTER, more
     *  muted version of the button's own colour in that
     *  state (see the v1.3 build record's table).
     *  [state] is "disconnected" / "connecting" / "connected".
     *  - disconnected (button purple): day #E3D6FA, a soft
     *    visible lavender (pale enough to stay soft, deep
     *    enough to read on a light background); night
     *    #4A3585, a deep muted purple.
     *  - connecting (button AMBER #B7791F/#F59E0B): day
     *    #F6DF9F, a soft amber; night #6B4E1F, muted amber.
     *  - connected (button GREEN #10B981/#34D399): day
     *    #BDE8CE, a soft green; night #1F5C3A, muted green. */
    fun haloColorHex(state: String, dark: Boolean): String = when (state) {
        "connecting" -> if (dark) "#6B4E1F" else "#F6DF9F"
        "connected" -> if (dark) "#1F5C3A" else "#BDE8CE"
        else -> if (dark) "#4A3585" else "#E3D6FA"
    }

    /** The status dot's colour (the small dot beside
     *  «متصل نیست»): RED when disconnected (measured
     *  #DD666A in the photo), AMBER while connecting,
     *  GREEN when connected. */
    fun statusDotHex(state: String): String = when (state) {
        "connecting" -> "#F59E0B"
        "connected" -> "#34D399"
        else -> "#DD666A"
    }

    /** The rotating arc's radius (dp). */
    fun haloArcRadiusDp(): Float =
        SimpleHomeGeometry.DISC_R_DP * HALO_ARC_RADIUS_FACTOR

    /** True when the whole animated arc (radius + stroke)
     *  fits inside the view — the v1.3 guarantee against
     *  the v1.1 square. */
    fun haloArcFitsInsideView(): Boolean =
        haloArcRadiusDp() + HALO_ARC_STROKE_DP < SimpleHomeGeometry.BUTTON_VIEW_DP / 2f

    /** The arc's start angle (degrees) for animation phase
     *  0..1 — one full turn per [HALO_ANIM_MS]. */
    fun haloArcStartDeg(phase: Float): Float = (phase * 360f) % 360f

    /** The glow's breathing multiplier for phase 0..1:
     *  [HALO_BREATHE_MIN]..[HALO_BREATHE_MAX], one gentle
     *  breath per turn. */
    fun haloBreathe(phase: Float): Float {
        val s = kotlin.math.sin(phase * 2f * Math.PI.toFloat())
        return HALO_BREATHE_MIN +
            (HALO_BREATHE_MAX - HALO_BREATHE_MIN) * (0.5f + 0.5f * s)
    }

    /** Linear blend of two #RRGGBB colours, [f] 0..1
     *  (0 = [fromHex], 1 = [toHex]). */
    fun blendHex(fromHex: String, toHex: String, f: Float): String {
        fun ch(hex: String, i: Int): Int =
            hex.substring(i, i + 2).toInt(16)
        val t = f.coerceIn(0f, 1f)
        val r = (ch(fromHex, 1) + (ch(toHex, 1) - ch(fromHex, 1)) * t)
            .roundToInt().coerceIn(0, 255)
        val g = (ch(fromHex, 3) + (ch(toHex, 3) - ch(fromHex, 3)) * t)
            .roundToInt().coerceIn(0, 255)
        val b = (ch(fromHex, 5) + (ch(toHex, 5) - ch(fromHex, 5)) * t)
            .roundToInt().coerceIn(0, 255)
        return "#%02X%02X%02X".format(r, g, b)
    }
}
