// SPDX-License-Identifier: MIT
package com.renamer

/**
 * v1.49 pure models — UPDATED for v1.50 (same convention as the
 * version pins: assertions track the current release).
 *
 * v1.49 (user's phone screenshot 2026-12-09 14:32 Tehran, v1.48
 * on the phone): the VPN notification wore Android's stock info
 * icon — a blue circle with a white "i", which reads as an
 * upside-down exclamation mark — instead of the app's own icon.
 * Fix: the small icon became the app's own padlock as a WHITE
 * silhouette (the padlock vector), and the large icon became
 * the app's own globe (the tight globe PNG).
 *
 * v1.50 SUPERSEDED the icon (user, 2026-12-09 ~16:01 Tehran):
 * he picked the GLOBE from the small-icon mockups ("همون ایکون
 * کره زمین توی ماکاپی که لایکش کردم رو بزار") and ordered the
 * large icon removed — he never asked for two icons ("من ازت
 * خواستم دو تا آیکون بزاری؟ آیکون سمت راستی رو حذف کن"). The
 * notification carries ONE icon now: the small icon, on the
 * left, a white globe silhouette (R.drawable.ic_stat_globe).
 * There is NO large icon any more — no large-icon call,
 * helper, or resource remains.
 *
 * ONE rule the JVM suite CAN pin: the small icon must be
 * white-only paint — Android tints notification small icons,
 * so any colour in the drawable is discarded and a full-colour
 * icon renders as a blank white circle. [smallIconColorsOk]
 * is that rule.
 *
 * What the JVM suite CANNOT pin: the rendered pixels — only a
 * phone screenshot settles that the notification really shows
 * the small white globe on the left and nothing on the right.
 */
object NotifIconPure {
    /** Small-icon drawable: the white globe silhouette (v1.50). */
    const val SMALL_ICON_RES = "ic_stat_globe"

    /** A notification small icon may only carry white (or fully
     *  transparent) paint: Android tints small icons, so any
     *  colour in the drawable is discarded and a full-colour
     *  icon renders as a blank white circle. */
    fun smallIconColorsOk(colors: Set<String>): Boolean =
        colors.all { it == "#FFFFFF" || it == "#FFFFFFFF" || it == "#00000000" }
}
