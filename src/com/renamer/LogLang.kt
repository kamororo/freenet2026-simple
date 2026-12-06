package com.renamer

/** 2.01 (ITEM 8) — the LOG language rule, pure (no Android
 *  imports) so the JVM suite tests it directly.
 *
 *  Logs are a debugging record the user pastes to the
 *  developer, so they are NOT written in the UI language:
 *   - app language Persian  -> logs in ENGLISH
 *   - app language Russian  -> logs in RUSSIAN
 *   - app language English (or anything else) -> logs in ENGLISH
 *  The rule lives here, in one place; AppLog.append /
 *  appendSync both resolve through it, so every line the
 *  app writes — reviver, engines, sections — follows it.
 *  Aether CLI lines are already English and pass through
 *  untouched (their fa == en == the engine's own text).
 *
 *  Russian: an explicit ru string wins when the caller
 *  has one; otherwise [ruMap] (AppLanguage.t, the RU map
 *  with English fallback) supplies it — so an unmapped
 *  line logs in English, never in Persian.
 *  English fallback: when the English text itself is
 *  blank, the Persian text is the last resort (a line
 *  with no English form at all still gets written). */
object LogLang {
    /** The language a stored log line is written in for
     *  an app language ("fa" / "en" / "ru"). */
    fun logLang(appLang: String): String = when (appLang) {
        "fa" -> "en"
        "ru" -> "ru"
        else -> "en"
    }

    /** Resolve one log line's text from its fa/en/ru
     *  forms under [appLang]. [ruMap] is consulted only
     *  under Russian, only when no explicit ru is given. */
    fun logText(
        appLang: String,
        fa: String,
        en: String,
        ru: String = "",
        ruMap: ((String, String) -> String)? = null,
    ): String {
        return when (logLang(appLang)) {
            "ru" -> when {
                ru.isNotBlank() -> ru
                ruMap != null -> {
                    val mapped = try { ruMap(fa, en) } catch (_: Exception) { "" }
                    when {
                        mapped.isNotBlank() -> mapped
                        en.isNotBlank() -> en
                        else -> fa
                    }
                }
                en.isNotBlank() -> en
                else -> fa
            }
            else -> if (en.isNotBlank()) en else fa
        }
    }

    /** English-log form of a user value (config /
     *  tunnel / profile / app / network name): the value
     *  itself when it carries no Persian script, else
     *  [fallback] — a Persian name must never leak into
     *  the English log line (LogLang.logText picks the
     *  en slot verbatim under a Persian UI). */
    fun enSafe(text: String?, fallback: String = ""): String =
        if (text.isNullOrBlank() || containsPersian(text)) fallback else text

    /** True when [text] holds any Persian/Arabic-script
     *  letter — the test's "no Persian in logs" check,
     *  and the call sites that must keep a Persian-only
     *  value out of an English log line. */
    fun containsPersian(text: String): Boolean {
        for (c in text) {
            if (c in '\u0600'..'\u06FF' || c in '\uFB50'..'\uFDFF' || c in '\uFE70'..'\uFEFF') return true
        }
        return false
    }
}
