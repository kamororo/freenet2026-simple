package com.renamer

/**
 * First-tap WARP identity retry — v1.17 item 1(c).
 *
 * Symptom: with WARP picked explicitly, the FIRST connect tap did NOT
 * create the WARP identity; the SECOND tap did. The auto path
 * (connectAuto) already carried the fix for this shape — the "died
 * after enrollment" one-retry — but the EXPLICIT path
 * (connectHome -> connectByHomePlan -> connectSingle -> ensureWarpExists)
 * had no such retry. The retry now lives INSIDE ensureWarpExists()
 * itself (shared by both paths; connectAuto's duplicate is removed).
 *
 * Fingerprint (same as the old connectAuto rule): the fetch died AFTER
 * enrolling — an identity is on disk, but NO record was saved, and the
 * whole fetch was FAST (< [FAST_FETCH_MS], i.e. it did not time out).
 * That means the account was created but the identity/config write was
 * lost; retrying ONCE reuses the saved identity (runFetch short-circuits
 * registration when an identity is on disk — no second account is
 * created) and completes the write. The retry is bounded to
 * [MAX_RETRIES] = 1, same as before.
 */
object WarpFetchRetryPure {
    /** A fetch that died this fast did not time out — it died mid-write. */
    const val FAST_FETCH_MS = 30_000L

    /** One retry only, same bound as the old connectAuto rule. */
    const val MAX_RETRIES = 1

    fun diedAfterEnrollment(identityEnrolled: Boolean, recordCount: Int, fetchMs: Long): Boolean =
        identityEnrolled && recordCount == 0 && fetchMs < FAST_FETCH_MS
}
