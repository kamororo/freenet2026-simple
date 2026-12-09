package com.renamer

import java.io.File
import javax.imageio.ImageIO

/** FreeNet2026(simple) — v1.49 pins (TestV149Model):
 *  The VPN notification wore Android's stock info icon — a blue
 *  circle with a white "i", which reads as an upside-down
 *  exclamation mark (user's 2026-12-09 14:32 screenshot, v1.48
 *  on the phone). Fix: the small icon is the app's own padlock
 *  as a WHITE silhouette (R.drawable.ic_stat_vpn) and the large
 *  icon is the app's own globe, cropped TIGHT
 *  (R.drawable.ic_notification_large). All four VPN notification
 *  builders change (VpnNotification.buildConnected /
 *  buildConnecting, PsiphonVpnService startForeground +
 *  buildLiveNotification); the download icons
 *  (AppUpdateService) and the Disconnecting/Reconnecting icon
 *  (VpnActionService) are untouched, and so are the Disconnect /
 *  Reconnect ACTION icons inside the notifications.
 *  Two rules, pinned here: (1) the small icon is white-only
 *  paint — Android tints small icons, so a colour icon would
 *  render as a blank white circle; (2) the large icon has
 *  see-through corners — the launcher PNG is a fully-opaque
 *  navy square (corners RGB 1,28,83) with the globe small in
 *  the middle, so the large icon is the tight crop of the
 *  adaptive-icon foreground layer (265x265, transparent
 *  corners), NOT the launcher PNG.
 *  NO version pin in this file: the build agent owns the bump
 *  to 1.49 / code 50 (manifest, build.sh, About fallback) and
 *  updates the version-stamp assertions.
 *  Honest limit: the JVM suite pins the resources, the builder
 *  wiring and the corner transparency; the rendered pixels (the
 *  globe with no blue ring around it, on the phone screen) are
 *  Android / phone-only — only a phone screenshot settles them.
 *  See V149Pure.kt. */
object TestV149Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()
    private fun file(rel: String): File = File(src(), rel)
    private fun count(text: String, needle: String): Int = text.split(needle).size - 1

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val vpnNotif = read(S + "VpnNotification.kt")
        val psiphon = read(S + "PsiphonVpnService.kt")

        // ---------- (1) small icon: white padlock silhouette ----------
        val vector = file("res/drawable/ic_stat_vpn.xml")
        check("(1) small-icon vector exists: res/drawable/ic_stat_vpn.xml",
            vector.exists())
        val vectorText = if (vector.exists()) vector.readText() else ""
        check("(1) vector is 24dp, viewport 24x24 (like the other icons)",
            vectorText.contains("<vector") &&
                vectorText.contains("android:width=\"24dp\"") &&
                vectorText.contains("android:height=\"24dp\"") &&
                vectorText.contains("android:viewportWidth=\"24\"") &&
                vectorText.contains("android:viewportHeight=\"24\""))
        val colors = Regex("android:(?:fillColor|strokeColor)=\"([^\"]+)\"")
            .findAll(vectorText).map { it.groupValues[1] }.toSet()
        check("(1) small icon is white-only paint (Android tints small icons)",
            colors.isNotEmpty() && NotifIconPure.smallIconColorsOk(colors))
        check("(1) small icon is FILLED white, not just an outline",
            vectorText.contains("android:fillColor=\"#FFFFFF\""))
        val pathData = Regex("android:pathData=\"([^\"]+)\"")
            .findAll(vectorText).map { it.groupValues[1] }.firstOrNull() ?: ""
        check("(1) vector draws a real padlock (body + shackle + keyhole)",
            pathData.length > 50 && pathData.contains("M18,8") && pathData.contains("M12,17"))

        // ---------- (2) large icon: tight globe, no navy square ----------
        val large = file("res/drawable-xxxhdpi/ic_notification_large.png")
        check("(2) large-icon PNG exists: res/drawable-xxxhdpi/ic_notification_large.png",
            large.exists())
        val img = if (large.exists()) ImageIO.read(large) else null
        check("(2) large icon is the 265x265 tight crop",
            img != null && img.width == NotifIconPure.LARGE_ICON_SIZE_PX &&
                img.height == NotifIconPure.LARGE_ICON_SIZE_PX)
        val cornerAlphas = if (img != null) listOf(
            (img.getRGB(0, 0) ushr 24) and 0xFF,
            (img.getRGB(img.width - 1, 0) ushr 24) and 0xFF,
            (img.getRGB(0, img.height - 1) ushr 24) and 0xFF,
            (img.getRGB(img.width - 1, img.height - 1) ushr 24) and 0xFF) else listOf(1, 1, 1, 1)
        check("(2) large-icon corners are see-through (no blue space around the globe)",
            NotifIconPure.largeIconCornersTransparent(cornerAlphas))
        val centerAlpha = if (img != null) (img.getRGB(img.width / 2, img.height / 2) ushr 24) and 0xFF else 0
        check("(2) large-icon middle is solid (the globe itself, not an empty frame)",
            NotifIconPure.largeIconCenterOpaque(centerAlpha))
        val launcher = file("res/mipmap-xxxhdpi/ic_launcher.png")
        val launcherImg = if (launcher.exists()) ImageIO.read(launcher) else null
        val launcherCorner = if (launcherImg != null) launcherImg.getRGB(0, 0) else 0
        check("(2) large icon is NOT the launcher PNG: the launcher is a fully-opaque navy square",
            large.exists() && launcher.exists() &&
                !large.readBytes().contentEquals(launcher.readBytes()) &&
                ((launcherCorner ushr 24) and 0xFF) == 255 &&
                ((launcherCorner shr 16) and 0xFF) == 1 &&
                ((launcherCorner shr 8) and 0xFF) == 28 &&
                (launcherCorner and 0xFF) == 83)

        // ---------- (3) builders: stock icon gone, app icon in ----------
        val ktFiles = File(src(), S).listFiles { f -> f.name.endsWith(".kt") }?.toList() ?: emptyList()
        check("(3) the stock info icon is gone from the whole source tree",
            ktFiles.none { it.readText().contains("ic_dialog_info") })
        check("(3) VpnNotification: both builders use the white padlock + the tight globe (cached decode)",
            count(vpnNotif, ".setSmallIcon(R.drawable.ic_stat_vpn)") == 2 &&
                count(vpnNotif, ".setLargeIcon(notifLargeIcon(ctx))") == 2 &&
                vpnNotif.contains("fun notifLargeIcon(ctx: Context): Bitmap?") &&
                vpnNotif.contains("BitmapFactory.decodeResource(ctx.resources, R.drawable.ic_notification_large)") &&
                vpnNotif.contains("largeIconCache"))
        check("(3) PsiphonVpnService: both builders use the white padlock + the shared tight globe",
            count(psiphon, ".setSmallIcon(R.drawable.ic_stat_vpn)") == 2 &&
                count(psiphon, ".setLargeIcon(VpnNotification.notifLargeIcon(this))") == 2)
        check("(3) Pure constants name the exact resources the builders use",
            NotifIconPure.SMALL_ICON_RES == "ic_stat_vpn" &&
                NotifIconPure.LARGE_ICON_RES == "ic_notification_large" &&
                vpnNotif.contains("R.drawable." + NotifIconPure.SMALL_ICON_RES) &&
                vpnNotif.contains("R.drawable." + NotifIconPure.LARGE_ICON_RES))

        // ---------- (4) untouched: download / action icons ----------
        val updater = read(S + "AppUpdateService.kt")
        check("(4) AppUpdateService download icons untouched (no app icon, no large icon)",
            updater.contains("android.R.drawable.stat_sys_download") &&
                updater.contains("android.R.drawable.stat_sys_download_done") &&
                !updater.contains("ic_stat_vpn") && !updater.contains("setLargeIcon"))
        val action = read(S + "VpnActionService.kt")
        check("(4) VpnActionService icon untouched",
            action.contains("android.R.drawable.ic_popup_sync") &&
                !action.contains("ic_stat_vpn"))
        check("(4) notification ACTION icons unchanged (Disconnect / Reconnect stay stock)",
            psiphon.contains("android.R.drawable.ic_menu_close_clear_cancel") &&
                psiphon.contains("android.R.drawable.ic_popup_sync"))

        // ---------- (5) pure model: the two rules ----------
        check("(5) smallIconColorsOk: white / transparent pass, any colour fails",
            NotifIconPure.smallIconColorsOk(setOf("#FFFFFF")) &&
                NotifIconPure.smallIconColorsOk(setOf("#FFFFFF", "#00000000")) &&
                !NotifIconPure.smallIconColorsOk(setOf("#FFFFFF", "#1E4F9C")) &&
                !NotifIconPure.smallIconColorsOk(setOf("#000000")))
        check("(5) largeIconCornersTransparent / largeIconCenterOpaque bite",
            NotifIconPure.largeIconCornersTransparent(listOf(0, 0, 0, 0)) &&
                !NotifIconPure.largeIconCornersTransparent(listOf(0, 0, 0, 255)) &&
                NotifIconPure.largeIconCenterOpaque(255) &&
                !NotifIconPure.largeIconCenterOpaque(0))
        check("(5) constants: tight crop 265px, launcher corner RGB 1,28,83",
            NotifIconPure.LARGE_ICON_SIZE_PX == 265 &&
                NotifIconPure.LAUNCHER_CORNER_RGB == 0x011C53)

        println("== TestV149Model: $passed passed, $failed failed ==")
        if (failed > 0) {
            println("== TestV149Model FAILED ==")
            kotlin.system.exitProcess(1)
        }
    }
}
