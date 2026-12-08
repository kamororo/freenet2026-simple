// SPDX-License-Identifier: MIT
package com.renamer

/**
 * v1.46 pure models.
 *
 * Two UI fixes, both driven by the user's phone screenshots
 * (2026-12-09 01:54 + 01:55 Tehran, v1.45 on the phone):
 *
 * Fix 1 — WARP RESCAN HELP DIALOG THEMING. The "?" next to the
 * WARP reload opens showWarpRescanHelp(), which built its dialog
 * with themedDialog() (the dark Material theme) but — unlike
 * EVERY other dialog in SimpleHomeActivity — showed it WITHOUT
 * widenDialog(). widenDialog is what paints the window with the
 * app's own look: the themed card colour, a hairline outline,
 * 20dp corners, stretched wide to the screen edges minus 16dp
 * per side. Without it the window kept the stock Material
 * dialog box — a medium-grey box, narrower, wrong colour
 * against the dark method-picker sheet (the 01:54 screenshot).
 * Fix: `.show().also { widenDialog(it) }`, the same idiom the
 * About / logs-popup / clear-confirm dialogs use. Title, body
 * and the "باشه" button are byte-identical — styling only.
 * What the JVM suite CAN pin: the dialog-window spec
 * (radius + side margin, shared with widenDialog's constants)
 * and, by source-text wiring, that showWarpRescanHelp goes
 * through widenDialog. What it CANNOT pin: the rendered pixels
 * — the window background is an Android Window attribute, only
 * the phone screenshot settles it.
 *
 * Fix 2 — PSIPHON ROW ICONS BOXED. The v1.44 WARP row wraps
 * its two icons (reload + "?") in ONE thin-bordered rounded
 * box; the Psiphon row built its two icons (magnifier + gear)
 * as two separate 34dp buttons, each with its own accentSoft
 * background — larger and unboxed (the 01:55 screenshot).
 * Fix: both rows now build from the SAME shared helpers —
 * accessoryIconBox (the v1.44 WARP box, extracted verbatim)
 * and accessoryBoxIcon (the 30dp in-box icon) — so the Psiphon
 * row is identical to the WARP row by construction: same box
 * style, same 30dp icon size, same padding and margins. The
 * icons' actions are unchanged (explicit-tap manual scan;
 * the same Psiphon settings panel), and methodRowIcon — the
 * old per-icon builder, now unused — is deleted.
 * What the JVM suite CAN pin: the shared box spec (one spec
 * for both rows) and, by source-text wiring, that both
 * accessories are built from the same helpers with no
 * methodRowIcon left. What it CANNOT pin: the rendered
 * layout — only the phone screenshot settles that.
 */

/** v1.46: the method-picker accessory box spec — ONE spec for both rows. */
object MethodRowAccessoryPure {

    /** The thin-bordered box + the icons inside it, in dp. */
    data class AccessoryBoxSpec(
        /** Box corner radius (roundedOutline radius). */
        val radiusDp: Int,
        /** Box inner padding on every side. */
        val boxPaddingDp: Int,
        /** Each icon's width/height inside the box. */
        val iconSizeDp: Int,
        /** Each icon's inner padding. */
        val iconPaddingDp: Int,
        /** Outer-side margin (card edge side, RTL-aware). */
        val outerMarginDp: Int,
        /** Inner-side margin (label side, RTL-aware). */
        val innerMarginDp: Int,
    )

    /** The v1.44 WARP box, measured from the code: 10dp corners,
     *  4dp box padding, 30dp icons with 6dp padding, 10dp outer /
     *  8dp inner margins. The v1.46 Psiphon box MUST be this. */
    val SHARED_BOX = AccessoryBoxSpec(
        radiusDp = 10,
        boxPaddingDp = 4,
        iconSizeDp = 30,
        iconPaddingDp = 6,
        outerMarginDp = 10,
        innerMarginDp = 8,
    )

    /** Both rows share the box — there is no per-row spec. */
    fun specFor(method: String): AccessoryBoxSpec = SHARED_BOX

    /** The box is identical for the two rows (same style, same
     *  size) — a per-row difference is a bug, not a variant. */
    fun rowsMatch(warp: AccessoryBoxSpec, psiphon: AccessoryBoxSpec): Boolean =
        warp == psiphon
}

/** v1.46: the themed dialog-window spec the WARP help dialog must get. */
object WarpHelpDialogPure {

    /** The window treatment widenDialog applies, in dp — the
     *  same constants every other dialog in the app gets. */
    data class DialogWindowSpec(
        /** Window corner radius (DIALOG_RADIUS_DP). */
        val radiusDp: Int,
        /** Side margin per edge (DIALOG_SIDE_MARGIN_DP). */
        val sideMarginDp: Int,
    )

    /** The app's dialog window: 20dp corners, 16dp per side. */
    val THEMED_WINDOW = DialogWindowSpec(radiusDp = 20, sideMarginDp = 16)

    /** The help dialog is themed exactly when it goes through
     *  the widenDialog window treatment — a themedDialog builder
     *  alone is NOT enough (that was the v1.45 bug: the builder
     *  was themed, the window was still the stock grey box). */
    fun isThemed(widened: Boolean): Boolean = widened
}
