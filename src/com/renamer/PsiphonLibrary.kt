package com.renamer

/**
 * v1.9 PSIPHON — library presence check.
 *
 * The Psiphon library (psiphontunnel-2.0.39.aar, repackaged as
 * psiphontunnel-2.0.39-ns.aar per MLM's script) LANDED in v1.9 on
 * 2026-12-05 with the user's explicit approval — see
 * v1.9-build-record.md §6. [present] is true when the library's
 * classes are on the classpath; [PsiphonConnect] still gates on it
 * and refuses to pretend when it is not.
 *
 * The check is a runtime Class.forName on the library's own class
 * (ca.psiphon.PsiphonTunnel — the same name in the original and the
 * repackaged AAR; MLM's repackage renames go.* -> pg.*, never
 * ca.psiphon.*).
 */
object PsiphonLibrary {

    const val TUNNEL_CLASS = "ca.psiphon.PsiphonTunnel"
    const val AAR_VERSION = "psiphontunnel-2.0.39"
    const val REPACKAGED_AAR = "psiphontunnel-2.0.39-ns.aar"

    /** True only when the library's classes are on the classpath. */
    fun present(): Boolean = try {
        Class.forName(TUNNEL_CLASS)
        true
    } catch (_: Throwable) {
        false
    }

    /** One-line status for the log / settings page. */
    fun statusLine(): String =
        if (present()) "Psiphon library present ($AAR_VERSION)"
        else "Psiphon library pending ($REPACKAGED_AAR not installed yet — see build record)"
}
