package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.50 pins (TestV150Model):
 *  The user picked the GLOBE from the small-icon mockups
 *  (2026-12-09 ~16:01 Tehran) and ordered the large icon
 *  removed — he never asked for two icons. The notification
 *  carries ONE icon now: the small icon, on the left, a white
 *  globe silhouette (R.drawable.ic_stat_globe). All four VPN
 *  notification builders change (VpnNotification.buildConnected
 *  / buildConnecting, PsiphonVpnService startForeground +
 *  buildLiveNotification): small icon is the globe, and there
 *  is no setLargeIcon call, no notifLargeIcon helper, no
 *  ic_notification_large resource in any density. The download
 *  icons (AppUpdateService) and the Disconnecting/Reconnecting
 *  icon (VpnActionService) are untouched, and so are the
 *  Disconnect / Reconnect ACTION icons inside the
 *  notifications.
 *  Rules pinned here: (1) the small icon is EXACTLY the picked
 *  globe — pathData byte-for-byte — and white-only paint;
 *  (2) no large icon anywhere (res tree + whole source tree);
 *  (3) the old padlock (ic_stat_vpn) is gone from the shipped
 *  code and the stock info icon (ic_dialog_info) is gone too.
 *  NO version pin in this file: the build agent owns the bump
 *  to 1.50 / code 51 (manifest, build.sh, About fallback) and
 *  updates the version-stamp assertions.
 *  Honest limit: the JVM suite pins the resources, the builder
 *  wiring and the missing large icon; the rendered pixels (the
 *  small white globe on the left, nothing on the right, on the
 *  phone screen) are Android / phone-only — only a phone
 *  screenshot settles them. See V150Pure.kt. */
object TestV150Model {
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

    private fun allKt(): List<File> =
        File(src(), "src").walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList()

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val vpnNotif = read(S + "VpnNotification.kt")
        val psiphon = read(S + "PsiphonVpnService.kt")
        val ktFiles = allKt()

        // ---------- (1) small icon: EXACTLY the picked globe ----------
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
            colors.isNotEmpty() && NotifIconV150Pure.smallIconColorsOk(colors))
        check("(1) small icon is FILLED white, not just an outline",
            vectorText.contains("android:fillColor=\"#FFFFFF\""))
        val pathData = Regex("android:pathData=\"([^\"]+)\"")
            .findAll(vectorText).map { it.groupValues[1] }.firstOrNull() ?: ""
        check("(1) vector pathData is EXACTLY the picked globe, byte-for-byte",
            NotifIconV150Pure.globePathOk(pathData))

        // ---------- (2) NO large icon anywhere ----------
        val resHasLarge = File(src(), "res").walkTopDown()
            .any { it.name.contains("ic_notification_large") }
        check("(2) no large-icon resource in ANY res density (res tree scan)",
            !resHasLarge)
        // V150Pure itself is excluded from the scan: the rule's
        // own implementation necessarily contains the literals
        // it searches for — they are the rule's data, not a
        // violation. (Its doc text was also kept literal-free.)
        val ktElsewhere = ktFiles.filter { it.name != "V150Pure.kt" }
        check("(2) no large icon in the whole source tree (no setLargeIcon / helper / resource)",
            ktElsewhere.none { f ->
                !NotifIconV150Pure.hasNoLargeIcon(f.readText())
            } && !vpnNotif.contains("largeIconCache"))
        check("(2) both notification files pass hasNoLargeIcon on their own text",
            NotifIconV150Pure.hasNoLargeIcon(vpnNotif) &&
                NotifIconV150Pure.hasNoLargeIcon(psiphon))

        // ---------- (3) builders: globe in, old icons gone ----------
        check("(3) VpnNotification: both builders use the white globe",
            count(vpnNotif, ".setSmallIcon(R.drawable.ic_stat_globe)") == 2)
        check("(3) PsiphonVpnService: both builders use the white globe",
            count(psiphon, ".setSmallIcon(R.drawable.ic_stat_globe)") == 2)
        check("(3) the stock info icon is gone from the whole source tree",
            ktFiles.none { it.readText().contains("ic_dialog_info") })
        check("(3) the old padlock is gone from the whole source tree",
            ktFiles.none { it.readText().contains("ic_stat_vpn") })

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

        // ---------- (5) pure model: the three rules ----------
        check("(5) smallIconColorsOk: white / transparent pass, any colour fails",
            NotifIconV150Pure.smallIconColorsOk(setOf("#FFFFFF")) &&
                NotifIconV150Pure.smallIconColorsOk(setOf("#FFFFFF", "#00000000")) &&
                !NotifIconV150Pure.smallIconColorsOk(setOf("#FFFFFF", "#1E4F9C")) &&
                !NotifIconV150Pure.smallIconColorsOk(setOf("#000000")))
        check("(5) globePathOk: exact globe passes, old padlock and any edit fail",
            NotifIconV150Pure.globePathOk(NotifIconV150Pure.GLOBE_PATH_DATA) &&
                !NotifIconV150Pure.globePathOk(
                    "M18,8h-1V6c0,-2.76 -2.24,-5 -5,-5S7,3.24 7,6v2H6c-1.1,0 -2,0.9 -2,2v10c0,1.1 0.9,2 2,2h12c1.1,0 2,-0.9 2,-2V10c0,-1.1 -0.9,-2 -2,-2zM12,17c-1.1,0 -2,-0.9 -2,-2s0.9,-2 2,-2 2,0.9 2,2 -0.9,2 -2,2zM15.1,8H8.9V6c0,-1.71 1.39,-3.1 3.1,-3.1 1.71,0 3.1,1.39 3.1,3.1V8z") &&
                !NotifIconV150Pure.globePathOk(
                    NotifIconV150Pure.GLOBE_PATH_DATA + " ") &&
                !NotifIconV150Pure.globePathOk(""))
        check("(5) hasNoLargeIcon: clean text passes, any large-icon trace fails",
            NotifIconV150Pure.hasNoLargeIcon("builder.setSmallIcon(R.drawable.ic_stat_globe)") &&
                !NotifIconV150Pure.hasNoLargeIcon(".setLargeIcon(notifLargeIcon(ctx))") &&
                !NotifIconV150Pure.hasNoLargeIcon("fun notifLargeIcon(ctx: Context): Bitmap?") &&
                !NotifIconV150Pure.hasNoLargeIcon("R.drawable.ic_notification_large"))
        check("(5) constants: small icon is ic_stat_globe",
            NotifIconV150Pure.SMALL_ICON_RES == "ic_stat_globe")

        println("== TestV150Model: $passed passed, $failed failed ==")
        if (failed > 0) {
            println("== TestV150Model FAILED ==")
            kotlin.system.exitProcess(1)
        }
    }
}
