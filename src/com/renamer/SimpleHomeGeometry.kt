package com.renamer

/**
 * فری‌نت ساده — the power button's geometry, pure (v1.3).
 *
 * v1.4: the GLYPH is 40% SMALLER (0.6 ×) — the user: only
 *   the icon inside the disc, NOT the whole button. The disc
 *   (71dp), the ONE ring (84dp) and the halo stay exactly as
 *   they were; only the glyph scales: arc r ≈ 25dp (0.348 ×
 *   disc), stem pokes 7dp above the arc top, strokes 5dp
 *   core / 8dp glow, stem 4dp. The glyph still sits well
 *   inside the inner disc (r = 60dp).
 *
 * Measured from the photo:
 * - disc Ø ≈ 142dp (r = 71dp), centred on the screen;
 * - ONE ring only (v1.3: the photo's two outer rings are
 *   removed): r ≈ 84dp = 1.18 × disc, a thin bright core
 *   (3dp) over a soft glow (8dp), just outside the disc;
 * - glyph arc r ≈ 25dp = 0.348 × disc (v1.4, was 41dp),
 *   the SAME in day and night; the arc is THICK for its
 *   size (5dp core, 8dp glow);
 * - glyph stem: from 12dp above the arc top down to the
 *   centre, 6dp wide; the gap stays at the TOP (315°/270°);
 * - the soft glow around the button reaches ≈ 102dp =
 *   1.44 × disc — inside the 300dp view (half-view 150dp),
 *   so the v1.1 square/clipping can never come back.
 * The animated halo arc (SimpleHalo) rides at 1.34 × disc
 * (95dp), between the ring and the glow's edge.
 *
 * PowerButtonView draws from these constants, so the code
 * and the test share one truth.
 */
object SimpleHomeGeometry {

    /** The button view's square size (dp). The disc, ring,
     *  glyph, halo arc and glow all live INSIDE this square
     *  — nothing is drawn outside it, so no edge can ever
     *  be clipped. */
    const val BUTTON_VIEW_DP = 300

    /** Disc radius (dp) — the dark metallic disc, the same
     *  in day and night (the photo's button is one design). */
    const val DISC_R_DP = 71

    /** The ONE ring's radius as a fraction of the disc
     *  radius (1.18 × 71dp = 84dp, just outside the disc). */
    const val RING_R_FACTOR = 1.18f

    /** Glyph arc radius as a fraction of the disc radius
     *  (0.348 × 71dp = 24.7dp, both modes — v1.4: 40%
     *  SMALLER, 0.6 × the v1.3 factor 0.58; only the glyph,
     *  the disc/ring/halo are untouched). */
    const val GLYPH_R_FACTOR = 0.348f

    /** How far the stem pokes above the arc top (dp): 7dp
     *  (v1.4: 0.6 × the v1.3 12dp, with the glyph). */
    const val STEM_TOP_EXTRA_DP = 7f

    /** Where the stem ends, as a fraction of the glyph
     *  radius below the centre: 0 (ends at the centre —
     *  measured, the stem stops at the disc centre). */
    const val STEM_BOTTOM_FACTOR = 0f

    /** Power glyph: drawArc start angle (degrees, Android
     *  canvas: 0° = 3 o'clock, clockwise). 315° with a 270°
     *  sweep leaves the 90° gap centred on 270° — the TOP,
     *  where the stem passes through it, exactly like the
     *  photo. */
    const val GLYPH_START_DEG = 315f
    const val GLYPH_SWEEP_DEG = 270f

    /** Glyph stroke widths (dp): a 5dp bright core over an
     *  8dp neon glow (v1.4: 0.6 × the v1.3 8dp / 14dp, with
     *  the glyph — the icon keeps its proportions). */
    const val GLYPH_STROKE_DP = 5
    const val GLYPH_GLOW_STROKE_DP = 8

    /** Glyph stem width (dp): 4dp (v1.4: 0.6 × the v1.3
     *  6dp, with the glyph). */
    const val STEM_STROKE_DP = 4

    /** The ONE ring's strokes (dp): an 8dp soft glow under
     *  a 3dp bright core. */
    const val RING_GLOW_STROKE_DP = 8
    const val RING_CORE_STROKE_DP = 3

    /** Glow radius as a fraction of the disc radius: 1.44
     *  gives the photo's soft glow (≈ 102dp) and still fits
     *  the 300dp view (half-view 150dp) with room to spare. */
    const val HALO_FACTOR = 1.44f

    fun discRadiusDp(): Int = DISC_R_DP

    fun ringRadiusDp(): Float = DISC_R_DP * RING_R_FACTOR

    fun haloRadiusDp(): Float = DISC_R_DP * HALO_FACTOR

    /** Glyph arc radius (dp) — one size, both modes. */
    fun glyphRadiusDp(): Float = DISC_R_DP * GLYPH_R_FACTOR

    /** Stem top offset from the centre (dp, negative =
     *  above): arc top minus the measured extra. */
    fun glyphStemTopDp(): Float =
        -(glyphRadiusDp() + STEM_TOP_EXTRA_DP)

    /** Stem bottom offset from the centre (dp, positive =
     *  below): 0 — ends at the centre. */
    fun glyphStemBottomDp(): Float =
        glyphRadiusDp() * STEM_BOTTOM_FACTOR

    /** True when the whole glow fits inside the view with
     *  room to spare — the v1.2 guarantee against the
     *  v1.1 square. */
    fun haloFitsInsideView(): Boolean = haloRadiusDp() < BUTTON_VIEW_DP / 2f

    /** The glyph gap's centre angle: (start + sweep + the
     *  90° gap / 2) mod 360. 270° = the TOP (12 o'clock). */
    fun glyphGapCenterDeg(): Float =
        (GLYPH_START_DEG + GLYPH_SWEEP_DEG + (360f - GLYPH_SWEEP_DEG) / 2f) % 360f

    fun glyphGapIsAtTop(): Boolean = glyphGapCenterDeg() == 270f
}
