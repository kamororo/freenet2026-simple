package com.renamer

/**
 * Exit-stamp merge rule — v1.17 items 1(a)+4.
 *
 * Root cause (proven in code): the engine stamps the FINAL hop's exit
 * country on the session row (Psiphon poll loop: country+cc, ip=""),
 * and then QuickConnect.stampExitFromTunnel() probes the exit IP —
 * which, during a Psiphon chain, ConnVerify resolved through the
 * PHONE's DIRECT IP (Iran) because activeTunnel() knew no Psiphon
 * branch. The probe's geo overwrote the engine-stamped NL/US country
 * with Iran. Two fixes land together: (1) ConnVerify.activeTunnel()
 * gains a Psiphon branch so the probe rides the Psiphon SOCKS and
 * returns the real final-hop exit IP; (2) THIS rule — when the open
 * row already has an exitCountry stamped, it is PRESERVED: the probe
 * fills ONLY the IP, and probe geo fills country/cc/city ONLY when
 * they are blank.
 *
 * [merge] is the pure decision stampExitFromTunnel() applies after the
 * probe: given the row's current exit fields and the probe's result,
 * it returns the fields to write. The probe IP is always taken (the
 * engine stamps ip=""); the probe geo is taken ONLY for blank fields.
 */
object ExitStampPure {
    data class ExitFields(val ip: String, val cc: String, val country: String, val city: String)

    fun merge(
        curIp: String,
        curCc: String,
        curCountry: String,
        curCity: String,
        probeIp: String,
        geo: Triple<String, String, String>? // (cc, country, city) or null when the geo probe failed
    ): ExitFields {
        val ip = if (probeIp.isNotBlank()) probeIp else curIp
        val cc = if (curCc.isNotBlank()) curCc else geo?.first ?: ""
        val country = if (curCountry.isNotBlank()) curCountry else geo?.second ?: ""
        val city = if (curCity.isNotBlank()) curCity else geo?.third ?: ""
        return ExitFields(ip, cc, country, city)
    }
}
