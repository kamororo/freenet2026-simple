package com.renamer

/** 1.81: split tunneling («کدام برنامه‌ها از فیلترشکن استفاده
 *  کنند») — pure logic, no Android imports, so the JVM tests
 *  cover it exactly. Modes reuse the shared drawer's keys
 *  (per_app_mode / per_app_set): "bypass" = every app goes
 *  through the VPN EXCEPT the picked ones; "only" = ONLY the
 *  picked apps go through; "disabled" = every app goes through
 *  (the app's own package is still excluded — see the builders).
 *  One tunnel carries EITHER an allow-list OR a deny-list,
 *  never both: injectWgConf emits exactly one of the two keys. */
object SplitTunnelPure {
    const val MODE_BYPASS = "bypass"
    const val MODE_ONLY = "only"
    const val MODE_DISABLED = "disabled"
    const val KEY_MODE = "per_app_mode"
    const val KEY_SET = "per_app_set"

    /** Persian digits, so counts read naturally in the UI. */
    fun faDigits(s: String): String {
        val out = StringBuilder(s.length)
        for (c in s) out.append(when (c) {
            '0' -> '۰'; '1' -> '۱'; '2' -> '۲'; '3' -> '۳'; '4' -> '۴'
            '5' -> '۵'; '6' -> '۶'; '7' -> '۷'; '8' -> '۸'; '9' -> '۹'
            else -> c
        })
        return out.toString()
    }

    /** One-line state summary for the Settings row + the page header. */
    fun summaryFa(mode: String, count: Int): String = when (mode) {
        MODE_ONLY -> if (count == 0) "فقط انتخاب‌شده‌ها — هنوز برنامه‌ای انتخاب نشده"
            else "فقط ${faDigits(count.toString())} برنامه از فیلترشکن عبور می‌کنند"
        MODE_DISABLED -> "همه برنامه‌ها از فیلترشکن عبور می‌کنند"
        else -> if (count == 0) "همه برنامه‌ها از فیلترشکن عبور می‌کنند"
            else "همه به‌جز ${faDigits(count.toString())} برنامه"
    }

    fun summaryEn(mode: String, count: Int): String = when (mode) {
        MODE_ONLY -> if (count == 0) "Only selected apps — none picked yet"
            else if (count == 1) "Only 1 app uses the VPN"
            else "Only $count apps use the VPN"
        MODE_DISABLED -> "All apps use the VPN"
        else -> if (count == 0) "All apps use the VPN"
            else "All apps except $count"
    }

    private fun stripAppLines(conf: String): String =
        conf.lines().filter { line ->
            val t = line.trim()
            !(t.startsWith("ExcludedApplications", ignoreCase = true) ||
                t.startsWith("IncludedApplications", ignoreCase = true))
        }.joinToString("\n")

    /** Inject the per-app lists into a WireGuard / Amnezia conf's
     *  [Interface] section (the Amnezia GoBackend applies
     *  ExcludedApplications via addDisallowedApplication and
     *  IncludedApplications via addAllowedApplication). Any
     *  pre-existing lines are stripped first, so a saved conf
     *  can never carry two conflicting lists. Emits exactly one
     *  key: bypass -> ExcludedApplications (own package first,
     *  then the picks); only -> IncludedApplications (the picks
     *  only — the own package is never listed, so it never uses
     *  the tunnel); disabled -> ExcludedApplications with the
     *  own package only. An "only" mode with no picks, or a conf
     *  with no [Interface] section, is returned unchanged — a
     *  half-applied list must never break the tunnel. */
    fun injectWgConf(conf: String, mode: String, picked: Set<String>, ownPkg: String): String {
        val clean = picked.map { it.trim() }
            .filter { it.isNotBlank() && it != ownPkg }.toSortedSet()
        val line = when (mode) {
            MODE_ONLY -> {
                if (clean.isEmpty()) return stripAppLines(conf)
                "IncludedApplications = " + clean.joinToString(", ")
            }
            MODE_DISABLED -> "ExcludedApplications = $ownPkg"
            else -> "ExcludedApplications = " + (listOf(ownPkg) + clean).joinToString(", ")
        }
        val stripped = stripAppLines(conf)
        val lines = stripped.lines()
        val idx = lines.indexOfFirst { it.trim() == "[Interface]" }
        if (idx < 0) return conf
        val out = lines.toMutableList()
        out.add(idx + 1, line)
        return out.joinToString("\n")
    }
}
