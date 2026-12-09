// SPDX-License-Identifier: MIT
package com.renamer

/**
 * v1.50 pure models.
 *
 * The user picked the GLOBE from the small-icon mockups
 * (2026-12-09 ~16:01 Tehran, "همون ایکون کره زمین توی ماکاپی
 * که لایکش کردم رو بزار") and ordered the large icon removed
 * ("من ازت خواستم دو تا آیکون بزاری؟ آیکون سمت راستی رو حذف
 * کن"). The notification carries ONE icon now: the small icon,
 * on the left — a white globe silhouette
 * (R.drawable.ic_stat_globe), the same globe shape as the globe
 * in the app icon. There is NO large icon any more: no
 * large-icon call in any of the four VPN notification
 * builders, no large-icon helper, no large-icon resource
 * in any density.
 *
 * TWO rules the JVM suite CAN pin:
 * (1) the small icon must be white-only paint — Android tints
 * notification small icons, so any colour in the drawable is
 * discarded and a full-colour icon renders as a blank white
 * circle. [smallIconColorsOk] is that rule.
 * (2) the small icon must be EXACTLY the globe the user picked
 * — not the old padlock, not a different globe. [globePathOk]
 * compares the vector's pathData byte-for-byte against the
 * picked globe. [hasNoLargeIcon] is the no-large-icon rule.
 *
 * What the JVM suite CANNOT pin: the rendered pixels — only a
 * phone screenshot settles that the notification really shows
 * the small white globe on the left and nothing on the right.
 */
object NotifIconV150Pure {
    /** Small-icon drawable: the white globe silhouette. */
    const val SMALL_ICON_RES = "ic_stat_globe"

    /** The picked globe's pathData, byte-for-byte. Any edit to
     *  the vector (a different globe, the old padlock) fails
     *  [globePathOk]. */
    const val GLOBE_PATH_DATA =
        "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-1 17.93c-3.95-.49-7-3.85-7-7.93 0-.62.08-1.21.21-1.79L9 15v1c0 1.1.9 2 2 2v1.93zm6.9-2.54c-.26-.81-1-1.39-1.9-1.39h-1v-3c0-.55-.45-1-1-1H8v-2h2c.55 0 1-.45 1-1V7h2c1.1 0 2-.9 2-2v-.41c2.93 1.19 5 4.06 5 7.41 0 2.08-.8 3.97-2.1 5.39z"

    /** A notification small icon may only carry white (or fully
     *  transparent) paint: Android tints small icons, so any
     *  colour in the drawable is discarded and a full-colour
     *  icon renders as a blank white circle. */
    fun smallIconColorsOk(colors: Set<String>): Boolean =
        colors.all { it == "#FFFFFF" || it == "#FFFFFFFF" || it == "#00000000" }

    /** The vector draws exactly the picked globe — byte-for-byte,
     *  so neither the old padlock nor a different globe passes. */
    fun globePathOk(pathData: String): Boolean = pathData == GLOBE_PATH_DATA

    /** A builder (or a whole file) carries no large icon: no
     *  large-icon call, helper, or resource reference. */
    fun hasNoLargeIcon(text: String): Boolean =
        !text.contains("setLargeIcon") &&
            !text.contains("notifLargeIcon") &&
            !text.contains("ic_notification_large")
}
