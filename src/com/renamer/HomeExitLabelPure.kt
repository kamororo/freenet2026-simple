package com.renamer

/**
 * v1.15 — the exit box's label (item 7c, user order 2026-12-05
 * ~20:14 Tehran): after connect the box shows the ACTUAL
 * connected exit (from the open session stamp — the same
 * flag + country refreshBox shows), not the pick. Pure, so the
 * JVM suite pins it.
 *
 * v1.16 — REFINED RULE (user order 2026-12-05 ~22:46 Tehran):
 * «به‌صورت خودکار به {country} متصل شد» ONLY when the exit
 * pick is خودکار; when the user picked the exit himself the
 * box shows JUST the country name (e.g. «آلمان»; عادی →
 * «ایران») — no «متصل شد» phrasing. Same rule in the lower
 * info box. Applies to WARP and Psiphon alike.
 *
 * - disconnected, or connected but no stamp yet: the pick
 *   label (عادی / خودکار / country) — exactly as before.
 * - connected with a stamp, pick was auto:
 *   «به‌صورت خودکار به {flag} {country} متصل شد»
 * - connected with a stamp, pick was a country / normal:
 *   «{flag} {country}» — just the country name.
 */
object HomeExitLabelPure {
    fun label(
        connected: Boolean,
        exitPick: String,
        connectedFlag: String,
        connectedCountry: String,
        pickLabel: String,
    ): String {
        if (!connected) return pickLabel
        val country = connectedCountry.trim()
        if (country.isEmpty()) return pickLabel
        val where = (connectedFlag.trim().let { if (it.isEmpty()) "" else "$it " }) + country
        return if (exitPick.trim() == "auto") "به‌صورت خودکار به $where متصل شد"
            else where
    }
}
