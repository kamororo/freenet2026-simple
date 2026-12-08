package com.renamer

/**
 * v1.16 (item 6b — the picked CDN method did not run) — the
 * method one Psiphon run must dial, resolved ONCE in the main
 * process and carried to the :psiphon service on the Intent.
 *
 * THE BUG (BCCR log, 2026-12-05 23:14): the main process read
 * the stored pick as "cdn" (the scanner-values line), but the
 * :psiphon service started with method=direct and dialled the
 * full 15-protocol direct set. The service resolved its method
 * by re-reading SharedPreferences in the :psiphon process
 * (`methodOverride ?: PsiphonOptions.psiphonMethod(this)`) —
 * and SharedPreferences are cached per process (the service's
 * own KDoc says so for the AppLog store): a :psiphon process
 * alive since before the user picked CDN still holds the old
 * "direct" snapshot, so the pick is lost between the settings
 * store and the service start. The fix: the main process
 * resolves the method ([resolve]) and the Intent ALWAYS
 * carries it (method_override on every connect, not only the
 * v1.15 auto test) — the service treats the Intent value as
 * authoritative and its prefs read is only a fallback for a
 * start that carries no override.
 */
object PsiphonRunMethodPure {

    /**
     * The method this run must dial: the per-attempt override
     * (the "auto" test's direct/cdn attempt) wins; otherwise
     * the stored pick. Sanitised to a concrete method — a
     * stored "auto" that reaches here (connect() normally
     * routes it to the quick test first) falls back to direct,
     * never to "no method".
     */
    fun resolve(storedMethod: String, methodOverride: String?): String =
        methodOverride?.let { PsiphonMethodsPure.sanitizeMethod(it) }
            ?: PsiphonMethodsPure.sanitizeMethod(storedMethod)

    /** The user-facing label for the resolved method in the connect summary. */
    fun summaryLabel(method: String, english: Boolean = false): String = when (PsiphonMethodsPure.sanitizeMethod(method)) {
        PsiphonMethodsPure.METHOD_CDN -> "CDN fronting"
        PsiphonMethodsPure.METHOD_CONDUIT -> "Conduit"
        else -> if (english) "Direct" else "مستقیم"
    }
}
