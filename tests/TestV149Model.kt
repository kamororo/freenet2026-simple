package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.49 pins (TestV149Model), UPDATED for
 *  v1.50 (same convention as the version pins: assertions track
 *  the current release, check labels keep their wording).
 *  v1.49: the VPN notification wore Android's stock info icon —
 *  a blue circle with a white "i", which reads as an upside-down
 *  exclamation mark (user's 2026-12-09 14:32 screenshot, v1.48
 *  on the phone). Fix: the small icon became the app's own
 *  padlock as a WHITE silhouette (R.drawable.ic_stat_vpn) and
 *  the large icon became the app's own globe, cropped TIGHT
 *  (R.drawable.ic_notification_large).
 *  v1.50 SUPERSEDED the icon (user, 2026-12-09 ~16:01 Tehran):
 *  he picked the GLOBE from the small-icon mockups and ordered
 *  the large icon removed — he never asked for two icons. The
 *  notification carries ONE icon now: the small icon, on the
 *  left, a white globe silhouette (R.drawable.ic_stat_globe).
 *  All four VPN notification builders change
 *  (VpnNotification.buildConnected / buildConnecting,
 *  PsiphonVpnService startForeground + buildLiveNotification);
 *  the download icons (AppUpdateService) and the
 *  Disconnecting/Reconnecting icon (VpnActionService) are
 *  untouched, and so are the Disconnect / Reconnect ACTION
 *  icons inside the notifications.
 *  Rules pinned here: (1) the small icon is white-only paint —
 *  Android tints small icons, so a colour icon would render as
 *  a blank white circle; (2) there is NO large icon anywhere —
 *  no setLargeIcon call, no notifLargeIcon helper, no
 *  ic_notification_large resource.
 *  NO version pin in this file: the build agent owns the bump
 *  to 1.50 / code 51 (manifest, build.sh, About fallback) and
 *  updates the version-stamp assertions.
 *  Honest limit: the JVM suite pins the resources, the builder
 *  wiring and the missing large icon; the rendered pixels (the
 *  small white globe on the left, nothing on the right, on the
 *  phone screen) are Android / phone-only — only a phone
 *  screenshot settles them. See V149Pure.kt (updated for v1.50)
 *  and V150Pure.kt. */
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

        // ---------- (1) small icon: white globe silhouette ----------
        val vector = file("res/drawable/ic_stat_globe.xml")
        check("(1) small-icon vector exists: res/drawable/ic_stat_globe.xml",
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
        check("(1) vector draws a real globe (not the old padlock)",
            pathData.length > 50 && pathData.contains("M12 2C6.48 2") &&
                !pathData.contains("M18,8"))

        // ---------- (2) NO large icon: the right-side globe is gone ----------
        val large = file("res/drawable-xxxhdpi/ic_notification_large.png")
        check("(2) large-icon PNG is GONE: res/drawable-xxxhdpi/ic_notification_large.png",
            !large.exists())
        check("(2) no setLargeIcon call in either notification file",
            !vpnNotif.contains("setLargeIcon") && !psiphon.contains("setLargeIcon"))
        check("(2) no notifLargeIcon helper and no large-icon resource reference",
            !vpnNotif.contains("notifLargeIcon") && !psiphon.contains("notifLargeIcon") &&
                !vpnNotif.contains("ic_notification_large") &&
                !psiphon.contains("ic_notification_large"))

        // ---------- (3) builders: stock icon gone, globe in ----------
        val ktFiles = File(src(), S).listFiles { f -> f.name.endsWith(".kt") }?.toList() ?: emptyList()
        check("(3) the stock info icon is gone from the whole source tree",
            ktFiles.none { it.readText().contains("ic_dialog_info") })
        check("(3) VpnNotification: both builders use the white globe, no large icon",
            count(vpnNotif, ".setSmallIcon(R.drawable.ic_stat_globe)") == 2 &&
                !vpnNotif.contains("setLargeIcon"))
        check("(3) PsiphonVpnService: both builders use the white globe, no large icon",
            count(psiphon, ".setSmallIcon(R.drawable.ic_stat_globe)") == 2 &&
                !psiphon.contains("setLargeIcon"))
        check("(3) Pure constants name the exact resource the builders use",
            NotifIconPure.SMALL_ICON_RES == "ic_stat_globe" &&
                vpnNotif.contains("R.drawable." + NotifIconPure.SMALL_ICON_RES))

        // ---------- (4) untouched: download / action icons ----------
        val updater = read(S + "AppUpdateService.kt")
        check("(4) AppUpdateService download icons untouched (no app icon, no large icon)",
            updater.contains("android.R.drawable.stat_sys_download") &&
                updater.contains("android.R.drawable.stat_sys_download_done") &&
                !updater.contains("ic_stat_globe") && !updater.contains("setLargeIcon"))
        val action = read(S + "VpnActionService.kt")
        check("(4) VpnActionService icon untouched",
            action.contains("android.R.drawable.ic_popup_sync") &&
                !action.contains("ic_stat_globe"))
        check("(4) notification ACTION icons unchanged (Disconnect / Reconnect stay stock)",
            psiphon.contains("android.R.drawable.ic_menu_close_clear_cancel") &&
                psiphon.contains("android.R.drawable.ic_popup_sync"))

        // ---------- (5) pure model: the white-only rule ----------
        check("(5) smallIconColorsOk: white / transparent pass, any colour fails",
            NotifIconPure.smallIconColorsOk(setOf("#FFFFFF")) &&
                NotifIconPure.smallIconColorsOk(setOf("#FFFFFF", "#00000000")) &&
                !NotifIconPure.smallIconColorsOk(setOf("#FFFFFF", "#1E4F9C")) &&
                !NotifIconPure.smallIconColorsOk(setOf("#000000")))

        println("== TestV149Model: $passed passed, $failed failed ==")
        if (failed > 0) {
            println("== TestV149Model FAILED ==")
            kotlin.system.exitProcess(1)
        }
    }
}
