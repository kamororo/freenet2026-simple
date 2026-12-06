package com.renamer

/** v1.25 — the auto-mode background-prep contract (user order
 * 2026-12-06 ~19:18: «اتصال بار اول کمی زمانبر هست، صبر کنید» while
 * the WARP identity AND the Psiphon scans run in parallel in the
 * background; the scan result is cached so a later connect does not
 * re-scan; re-scan ONLY on failure).
 *
 * Pure half (JVM-tested): the message text, the prep-needed
 * decision, and the verbatim FRESH / FAILURE definitions. The
 * Android half is [AutoPrep]: the two background lanes, the
 * single-flight guard, and the session-dismiss rule.
 *
 * FRESH (v1.25) — the cached Psiphon pairs satisfy the connect-time
 * skip path ([PsiphonConnect.kt:985-992]) with NO re-scan:
 *   stored pairs non-empty
 *   AND preresolveFresh (< 1 h, PRERESOLVE_FRESH_MS)
 *   AND pairsCoverDialSnis (every dial SNI has >= 1 pair)
 *   AND the stamped network key matches the current network
 *       (a key stamped on "mci" does NOT satisfy the skip path
 *       on "wifi").
 *
 * FAILURE (v1.25) — the ONLY triggers for automatic re-scan:
 *   (i)   the dial fails with the cached set (no ConnectedServer
 *         within budget / candidates exhausted without a win);
 *   (ii)  cached IPs fail verification (verifyDialPairs returns
 *         zero covering pairs);
 *   (iii) zero dialable candidates for the pick.
 * On failure: re-run verifyDialPairs first (fast, stored IPs);
 * full re-scan only if that still yields zero covering pairs.
 * A 0-result scan (blind WiFi) is still "prep done" — no loop,
 * no blocking; the connect uses whatever pairs exist (possibly
 * empty -> library DNS fallback, as today).
 */
object AutoPrepPure {

    /** The user's exact wording (2026-12-06 ~19:18). Shown on the
     *  home screen while prep runs, only in auto mode, only while
     *  prep is not yet done. Never blocks the connect button. */
    const val PREP_MESSAGE_FA = "اتصال بار اول کمی زمانبر هست، صبر کنید"

    /** English twin for the L(fa, en) status mechanism. */
    const val PREP_MESSAGE_EN = "First connect takes a bit — please wait."

    /** True when the cached pairs satisfy FRESH (see the KDoc above). */
    fun pairsFreshAndCovering(
        storedPairsNonEmpty: Boolean,
        preresolveFresh: Boolean,
        pairsCoverDialSnis: Boolean,
        networkKeyMatches: Boolean,
    ): Boolean = storedPairsNonEmpty && preresolveFresh && pairsCoverDialSnis && networkKeyMatches

    /** True when prep still has work to do: the WARP identity is
     *  not ready, or the pairs are not FRESH. False means "prep
     *  done" — the message must not show. */
    fun prepNeeded(identityReady: Boolean, pairsReady: Boolean): Boolean =
        !identityReady || !pairsReady
}
