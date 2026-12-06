package com.renamer

/** 1.95 — the WARP record country rule (user order 2026-11-27).
 *
 *  THE BUG: a delivered "free warp" row showed a GB flag and its
 *  details dialog said "gateway country: Britain (LHR)" while the
 *  exit country was Iran (FRA). Both came from the record's
 *  countryCode, which the scan had set from a Cloudflare trace's
 *  `loc=` — and `loc` is the geo of the REQUESTER's IP at scan
 *  time (whatever network/VPN was active then), NOT the WARP
 *  gateway. Only `colo` (LHR) describes the edge itself, and
 *  `colo` is not a country. The true egress is measured
 *  separately, through the tunnel (fetchTraceFullThroughSocks),
 *  and is IR via FRA.
 *
 *  THE RULE, enforced here and at every record-creation site:
 *   - a WARP record's country is its MEASURED EXIT country
 *     (exitCountry) when one has been measured, otherwise
 *     BLANK (no country). Never the scan-time trace `loc`.
 *   - the details dialog has NO "gateway country" line at all:
 *     its only country source was the trace loc, so it could
 *     only ever lie; the measured "exit country" line is the
 *     only country shown (see showWarpDetails).
 *   - the row shows NO flag at all (see warpRow).
 *
 *  Pure Kotlin, no Android imports, so it is JVM-testable
 *  (see tests/TestMain195Warp.kt). */
object WarpCountryPure {

    /** Normalise a country code: trimmed, upper-cased, exactly
     *  two ASCII letters — anything else (blank, "GBR", a colo
     *  like "LHR", garbage) is no country. */
    fun normalizeCountryCode(cc: String?): String {
        val c = cc?.trim()?.uppercase() ?: ""
        return if (c.length == 2 && c.all { it in 'A'..'Z' }) c else ""
    }

    /** The country to store on a WARP record.
     *
     *  [traceLoc] is the scan-time Cloudflare trace `loc=` — it
     *  is accepted as a parameter ONLY so a call site cannot
     *  silently pass it through as the country; it is IGNORED
     *  here, always. [exitCountry] is the country measured
     *  through the tunnel after a connect (or a previously
     *  measured one carried on the record). Returns the
     *  normalised exit country, or "" when none was measured. */
    @Suppress("UNUSED_PARAMETER")
    fun resolveRecordCountry(traceLoc: String?, exitCountry: String?): String =
        normalizeCountryCode(exitCountry)
}
