// SPDX-License-Identifier: MIT
package com.renamer

/**
 * v1.48 pure models.
 *
 * One fix, driven by the user's phone screenshot (2026-12-09
 * 04:06 Tehran, v1.47 on the phone): the About dialog was messy.
 *
 * THE LAYOUT (real bug). Row 1 («سازنده:» / «کامیار») was fine,
 * but the Telegram label sat on its own line with the handle
 * below it, and the version was a lone left-aligned «نسخه 1.47»
 * line. Root cause: those two were plain WRAP_CONTENT children
 * of the vertical body, and the app has no supportsRtl — so the
 * body's layoutDirection of RTL is IGNORED and every child lands
 * on the physical left (the v1.27 lesson, which the creator row
 * already dodges with ABSOLUTE left/right rules). Fix: all three
 * rows are RelativeLayouts with the same absolute rules now —
 * label pinned to the row START side, value to the row END side,
 * one line; the handle is 14sp, single-line, never truncated.
 * What the JVM suite CAN pin: the row structure (three
 * RelativeLayout rows, same rules, in order), the single-line
 * handle, and — via [AboutRowFitPure] — that label + value fit
 * the dialog's content width with room to spare. What it CANNOT
 * pin: the rendered pixels — only the phone screenshot settles
 * that the handle sits on one line beside its label.
 *
 * THE WHITE BOX (not a bug — no code change). The same
 * screenshot's dialog is white, which looked like a stock box
 * on a dark app — but pixel-proven, the phone is in DAY mode:
 * the settings cards behind the dialog's dim are white
 * (255 x 0.4 dim = 102), the «تنظیمات» title glyphs are near-
 * black (day text, dimmed), and inside the dialog the title,
 * «کامیار» and the version are dark text while the handle is
 * DAY_ACCENT #7C3EDD — a light dialog theme, not a dark one.
 * The app behind only LOOKED dark because of the dialog's dim
 * layer. The dialog already goes through themedDialog +
 * widenDialog, and its fill is SimpleTheme.card — DAY_CARD
 * white in day mode, NIGHT_CARD #1C1D22 in night mode — i.e.
 * it follows the app's theme exactly like every other dialog.
 * Forcing a dark card here would break day mode (dark text on
 * a dark card). What the JVM suite CAN pin: that showAbout
 * carries no hardcoded fill and goes through widenDialog.
 * Whether the user wants the app itself dark is the
 * «حالت شب/ روز» picker, not this dialog.
 */
object AboutRowFitPure {
    /** Dialog geometry, in dp: the widenDialog side margin
     *  ([DIALOG_SIDE_MARGIN_DP]) plus the About body's own side
     *  padding. A row has to fit in the screen minus both. */
    const val DIALOG_SIDE_MARGIN_DP = 16
    const val BODY_SIDE_PADDING_DP = 20
    /** Minimum breathing room between a row's label and value. */
    const val ROW_GAP_DP = 8

    /** Average glyph advance as a fraction of the text size — a
     *  conservative upper bound, not a measurement: Latin
     *  (Roboto) averages ~0.48em, Persian (Vazirmatn) ~0.55em;
     *  the factors below sit above both, so a row that fits here
     *  fits on the phone with room to spare. */
    const val LATIN_CHAR_EM = 0.50f
    const val PERSIAN_CHAR_EM = 0.60f

    /** Width (dp) a row has to fit in, on a screen that wide. */
    fun contentWidthDp(screenWidthDp: Float): Float =
        screenWidthDp - 2 * DIALOG_SIDE_MARGIN_DP - 2 * BODY_SIDE_PADDING_DP

    /** Width (dp) of one run of text at a size. [isLatin] picks
     *  the Latin factor (the Telegram handle and the version
     *  number are Latin; Persian labels and «کامیار» are not). */
    fun textWidthDp(text: String, sizeSp: Float, isLatin: Boolean): Float =
        text.length * (if (isLatin) LATIN_CHAR_EM else PERSIAN_CHAR_EM) * sizeSp

    /** Width (dp) of one label + value row at the given sizes,
     *  label at [labelSp], value at [valueSp]. */
    fun rowWidthDp(
        label: String, labelSp: Float, labelIsLatin: Boolean,
        value: String, valueSp: Float, valueIsLatin: Boolean
    ): Float =
        textWidthDp(label, labelSp, labelIsLatin) +
            textWidthDp(value, valueSp, valueIsLatin) + ROW_GAP_DP

    /** True when the row fits the dialog's content width on a
     *  screen [screenWidthDp] dp wide. */
    fun fits(
        label: String, labelSp: Float, labelIsLatin: Boolean,
        value: String, valueSp: Float, valueIsLatin: Boolean,
        screenWidthDp: Float
    ): Boolean =
        rowWidthDp(label, labelSp, labelIsLatin, value, valueSp, valueIsLatin) <=
            contentWidthDp(screenWidthDp)
}
