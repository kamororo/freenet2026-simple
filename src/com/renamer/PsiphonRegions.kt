package com.renamer

/**
 * v1.9 PSIPHON — egress-region picker, copied from Asha.
 *
 * SOURCE: Asha v0.8.9 `PsiphonRegions.kt` (163 lines) — the picker's
 * country list, names, flags and the union-with-live-list rule. MLM's
 * `PsiphonRegions.kt` has the same 25 countries; MLM's bundled list has
 * one more region than Asha's (26 vs 25) — the union rule below is what
 * surfaces it, from the live list Psiphon reports via
 * onAvailableEgressRegions.
 *
 * ADAPTATIONS (recorded): package com.renamer; prefs name
 * "renamer_simple" (this app's store); BUNDLED counts are Asha's
 * (430-entry list) — the MLM 493-entry list's counts are computed at
 * runtime by [PsiphonConfig] from the asset and merged into the live
 * cache, so the picker never shows a stale count. No country was added
 * or removed.
 *
 * RULES (Asha, verbatim):
 * - [options] = BUNDLED countries UNION the cached live list, sorted by
 *   name; a live region not in BUNDLED still appears.
 * - [detail] shows the bundled count when the region is bundled,
 *   otherwise "Reported available by Psiphon".
 * - [egressRegion] returns null for "auto" or an unknown code — the
 *   config then carries EgressRegion "" (auto).
 */
object PsiphonRegions {

    /** Display name + flag, keyed by ISO code — Asha's list, in order. */
    val NAMES: Map<String, Pair<String, String>> = linkedMapOf(
        "US" to ("United States" to "🇺🇸"),
        "CA" to ("Canada" to "🇨🇦"),
        "DE" to ("Germany" to "🇩🇪"),
        "NL" to ("Netherlands" to "🇳🇱"),
        "GB" to ("United Kingdom" to "🇬🇧"),
        "FR" to ("France" to "🇫🇷"),
        "PL" to ("Poland" to "🇵🇱"),
        "SE" to ("Sweden" to "🇸🇪"),
        "JP" to ("Japan" to "🇯🇵"),
        "SG" to ("Singapore" to "🇸🇬"),
        "IN" to ("India" to "🇮🇳"),
        "ES" to ("Spain" to "🇪🇸"),
        "IT" to ("Italy" to "🇮🇹"),
        "AU" to ("Australia" to "🇦🇺"),
        "DK" to ("Denmark" to "🇩🇰"),
        "FI" to ("Finland" to "🇫🇮"),
        "RS" to ("Serbia" to "🇷🇸"),
        "NO" to ("Norway" to "🇳🇴"),
        "CH" to ("Switzerland" to "🇨🇭"),
        "AT" to ("Austria" to "🇦🇹"),
        "CZ" to ("Czechia" to "🇨🇿"),
        "BE" to ("Belgium" to "🇧🇪"),
        "IE" to ("Ireland" to "🇮🇪"),
        "ID" to ("Indonesia" to "🇮🇩"),
        "RO" to ("Romania" to "🇷🇴"),
    )

    /** Bundled server counts per region (Asha's 430-entry list). */
    val BUNDLED_COUNT: Map<String, Int> = mapOf(
        "US" to 65, "CA" to 65, "DE" to 60, "NL" to 38, "GB" to 31,
        "FR" to 26, "PL" to 18, "SE" to 17, "JP" to 13, "SG" to 12,
        "IN" to 11, "ES" to 10, "IT" to 9, "AU" to 8, "DK" to 7,
        "FI" to 7, "RS" to 5, "NO" to 5, "CH" to 5, "AT" to 4,
        "CZ" to 4, "BE" to 3, "IE" to 3, "ID" to 3, "RO" to 1,
    )

    /** Extra names for regions that may arrive live but are not bundled. */
    val EXTRA_NAMES: Map<String, String> = mapOf(
        "TR" to "Turkey", "BR" to "Brazil", "MX" to "Mexico",
        "KR" to "South Korea", "HK" to "Hong Kong", "TW" to "Taiwan",
        "AE" to "United Arab Emirates", "IL" to "Israel", "ZA" to "South Africa",
        "UA" to "Ukraine", "GR" to "Greece", "PT" to "Portugal",
        "HU" to "Hungary", "SK" to "Slovakia", "HR" to "Croatia",
        "BG" to "Bulgaria", "LT" to "Lithuania", "LV" to "Latvia",
        "EE" to "Estonia", "SI" to "Slovenia", "IS" to "Iceland",
        "NZ" to "New Zealand", "MY" to "Malaysia", "TH" to "Thailand",
        "VN" to "Vietnam", "PH" to "Philippines", "CL" to "Chile",
        "AR" to "Argentina", "CO" to "Colombia", "PE" to "Peru",
        "EG" to "Egypt", "NG" to "Nigeria", "KE" to "Kenya",
        "RU" to "Russia", "CN" to "China", "IR" to "Iran",
    )

    const val AUTO = "auto"

    fun isCode(code: String): Boolean =
        code.length == 2 && code.all { it.isLetter() } && code == code.uppercase()

    fun name(code: String): String =
        NAMES[code]?.first ?: EXTRA_NAMES[code] ?: code

    fun flag(code: String): String = NAMES[code]?.second ?: ""

    /** Bundled countries union the cached live list, sorted by name. */
    fun options(live: Set<String>): List<String> {
        val all = (BUNDLED_COUNT.keys + live.filter { isCode(it) }).toSet()
        return all.sortedBy { name(it) }
    }

    fun detail(code: String): String {
        val count = BUNDLED_COUNT[code]
        return if (count != null) "$count servers in the app"
        else "Reported available by Psiphon"
    }

    /** null for "auto" or an unknown code — the config then carries "". */
    fun egressRegion(pref: String): String? {
        if (pref == AUTO) return null
        val upper = pref.uppercase()
        return if (isCode(upper)) upper else null
    }
}
