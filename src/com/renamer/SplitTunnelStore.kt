package com.renamer

import android.content.Context

/** 1.81 (ported to the simple app, v1.1): split-tunnel prefs
 *  store. One global setting for ALL VPN sections: the mode +
 *  set live in the shared TUN file ("renamer_vpn", keys
 *  per_app_mode / per_app_set — the same keys VpnClientService
 *  already reads) and are written through to the emergency TUN
 *  file too, so a section reading its own file follows the same
 *  global choice. Only the two split-tunnel keys are written
 *  through, never MTU. Builders read their own section file;
 *  nothing else changes. (v1.1: the third TUN file went away
 *  with the removed engine.) */
object SplitTunnelStore {
    fun readMode(ctx: Context): String =
        ctx.getSharedPreferences(TunPrefs.SHARED, Context.MODE_PRIVATE)
            .getString(SplitTunnelPure.KEY_MODE, SplitTunnelPure.MODE_BYPASS)
            ?: SplitTunnelPure.MODE_BYPASS

    fun readSet(ctx: Context): Set<String> =
        ctx.getSharedPreferences(TunPrefs.SHARED, Context.MODE_PRIVATE)
            .getString(SplitTunnelPure.KEY_SET, "")?.lines()
            ?.filter { it.isNotBlank() }?.toSet() ?: emptySet()

    /** Save the mode + set to every TUN prefs file, so every
     *  section — warp, emergency — reads the same
     *  global choice from its own file. */
    fun save(ctx: Context, mode: String, set: Set<String>) {
        val value = set.sorted().joinToString("\n")
        for (file in listOf(TunPrefs.SHARED, TunPrefs.EMERGENCY)) {
            try {
                ctx.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
                    .putString(SplitTunnelPure.KEY_MODE, mode)
                    .putString(SplitTunnelPure.KEY_SET, value)
                    .apply()
            } catch (_: Exception) {}
        }
    }

    /** One-line state summary in the current app language. */
    fun summaryText(ctx: Context): String {
        val mode = readMode(ctx)
        val count = readSet(ctx).size
        return if (AppLanguage.isEnglish(ctx)) SplitTunnelPure.summaryEn(mode, count)
        else SplitTunnelPure.summaryFa(mode, count)
    }
}
