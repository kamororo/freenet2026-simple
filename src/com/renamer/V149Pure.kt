// SPDX-License-Identifier: MIT
package com.renamer

/**
 * v1.49 pure models.
 *
 * One fix, driven by the user's phone screenshot (2026-12-09
 * 14:32 Tehran, v1.48 on the phone): the VPN notification wore
 * Android's stock info icon — a blue circle with a white "i",
 * which reads as an upside-down exclamation mark — instead of
 * the app's own icon.
 *
 * THE ICON (real bug). All four VPN notification builders
 * (VpnNotification.buildConnected / buildConnecting,
 * PsiphonVpnService startForeground + buildLiveNotification)
 * used the stock Android info icon as the small icon.
 * Fix: the small icon is now the app's own padlock as a WHITE
 * silhouette (R.drawable.ic_stat_vpn), and the large icon is
 * the app's own globe (R.drawable.ic_notification_large).
 *
 * TWO rules the JVM suite CAN pin:
 * (1) the small icon must be white-only paint — Android tints
 * notification small icons, so any colour in the drawable is
 * discarded and a full-colour icon renders as a blank white
 * circle. [smallIconColorsOk] is that rule.
 * (2) the large icon must have see-through corners — that is
 * the whole "no blue space" fix. The launcher PNG
 * (res/mipmap-xxxhdpi/ic_launcher.png) is a FULLY-OPAQUE navy
 * square (corners RGB 1,28,83) with the globe small in the
 * middle, so showing it — even circle-cropped — leaves a navy
 * ring around the globe. The large icon is instead the tight
 * crop of the adaptive-icon foreground layer
 * (res/mipmap-xxxhdpi/ic_launcher_foreground.png, artwork
 * bbox 83,83,348,348): just the globe, 265x265, transparent
 * corners. [largeIconCornersTransparent] /
 * [largeIconCenterOpaque] are that rule.
 *
 * What the JVM suite CANNOT pin: the rendered pixels — only a
 * phone screenshot settles that the notification really shows
 * the globe with no blue ring around it.
 */
object NotifIconPure {
    /** Small-icon drawable: the white padlock silhouette. */
    const val SMALL_ICON_RES = "ic_stat_vpn"
    /** Large-icon drawable: the tight globe crop. */
    const val LARGE_ICON_RES = "ic_notification_large"
    /** Pixel size of the tight large icon (foreground-layer crop). */
    const val LARGE_ICON_SIZE_PX = 265
    /** The launcher PNG's corner colour (RGB 1,28,83) — the navy
     *  square that used to ring the globe. */
    const val LAUNCHER_CORNER_RGB = 0x011C53

    /** A notification small icon may only carry white (or fully
     *  transparent) paint: Android tints small icons, so any
     *  colour in the drawable is discarded and a full-colour
     *  icon renders as a blank white circle. */
    fun smallIconColorsOk(colors: Set<String>): Boolean =
        colors.all { it == "#FFFFFF" || it == "#FFFFFFFF" || it == "#00000000" }

    /** The tight large icon must have see-through corners — that
     *  is the whole fix: no navy square around the globe. */
    fun largeIconCornersTransparent(cornerAlphas: List<Int>): Boolean =
        cornerAlphas.size == 4 && cornerAlphas.all { it == 0 }

    /** ...and a solid middle — the globe itself, not an empty frame. */
    fun largeIconCenterOpaque(centerAlpha: Int): Boolean = centerAlpha == 255
}
