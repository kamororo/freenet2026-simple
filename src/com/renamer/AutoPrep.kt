package com.renamer

import android.content.Context
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v1.25 — the auto-mode background prep (user order 2026-12-06
 * ~19:18). On app open in auto mode, while the home screen shows
 * «اتصال بار اول کمی زمانبر هست، صبر کنید», the WARP identity
 * build AND the Psiphon scan run IN PARALLEL in the background;
 * the scan result is cached so a later connect does not re-scan.
 *
 * The two lanes (own threads, joined by a coordinator thread):
 *  (b) WARP IDENTITY — WarpIdentity.ensure(ctx, "main", -1,
 *      cleanIp, REG_HOST) (+ "gool": the GOOL rung fallback in
 *      connectWarpHeadlessTunOnce uses WarpFree.goolIdentity, and
 *      the full fetch creates BOTH tags, so prep ensures both — no new
 *      behaviour, the first-run flow already creates both).
 *      ensure is idempotent and guard-serialised
 *      (RegistrationGuard); it writes only warp_identity*.json
 *      and touches NO connect state (no VpnClientService, no
 *      Xray, no session, no smart_owns_vpn, no connect claim).
 *      It does NOT create a WARP record — that only comes from
 *      the fetch ladder — so identity prep alone never makes
 *      ensureWarpExists's shortcut true on a fresh install.
 *      After success, loadWarpIdentities (as the fetch ladder's
 *      tagged body does). The first-run-done flag is NEVER set
 *      here (only a successful connect sets it; setting it
 *      would make connectHome skip the first-run flow). A
 *      warm session is NEVER stopped here (it would kill a
 *      live session's warm standby).
 *  (c) PSIPHON SCAN — scanAndFillSync (the same auto-scan the
 *      connect path would need; 30 s cap) on the scan executor,
 *      then verifyDialPairs over ALL server entries (the superset
 *      of every provider's dial SNIs) — the step that stamps
 *      preresolve. TRAP: stampPreresolve is written ONLY by
 *      preResolveFrontingHosts and verifyDialPairs, NOT by the
 *      full scan (runScan writes only stampScan) — after a full
 *      scan alone, preresolveFresh is FALSE and the first connect
 *      still pays the 15 s join. Prep MUST leave preresolveFresh
 *      true AND pairsCoverDialSnis true. A 0-result scan (blind
 *      WiFi) is still "prep done" — no loop, no blocking; the
 *      connect uses whatever pairs exist (possibly empty ->
 *      library DNS fallback, as today).
 *
 * If the user taps connect while prep runs, the connect proceeds
 * as today: the prep scan continues on its own executor (or
 * yields to a cancel tap via the existing isCancelled guards),
 * the WARP ensure is guard-serialised against the connect's own
 * ensure/fetch (no second account), and the connect's
 * pair-verify runs alongside the scan (v1.24) and reads whatever
 * pairs exist at its join.
 *
 * Dismiss trigger: the coordinator fires onDone(completed) when
 * BOTH lanes finished — completed=true when neither lane was
 * aborted by a cancel tap. The activity dismisses the message
 * only on completed=true and sets prepDoneThisSession (never
 * shown again in the same session once dismissed, unless prep
 * genuinely restarts — it never restarts in-session: single
 * flight + the session flag).
 */
object AutoPrep {

    private val prepRunning = AtomicBoolean(false)

    /** True once prep completed in this process lifetime (the
     *  message is never shown again in the same session). */
    @Volatile
    var prepDoneThisSession: Boolean = false
        private set

    /** WARP identity readiness (the task's definition):
     *  WarpIdentity.load(ctx, "main") != null AND masqueKeyValid()
     *  (fromJson already guarantees device_id + access_token
     *  non-blank; masqueKeyValid() = MASQUE key present and
     *  expiresAt - now > 7 d). */
    fun identityReady(ctx: Context): Boolean {
        return try {
            WarpIdentity.load(ctx, "main")?.masqueKeyValid() == true
        } catch (_: Exception) { false }
    }

    /** Psiphon pairs readiness (FRESH — see AutoPrepPure):
     *  stored pairs non-empty AND preresolveFresh (< 1 h) AND
     *  pairsCoverDialSnis for the dial's candidates (the same
     *  entry set the connect-time skip path checks: the stored
     *  CDN provider + the egress region) AND the stamped network
     *  key matches the current network. */
    fun pairsReady(ctx: Context): Boolean {
        return try {
            val stored = try {
                PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(ctx))
            } catch (_: Exception) { emptyList() }
            if (stored.isEmpty()) return false
            if (!PsiphonAutoScanner.preresolveFresh(ctx)) return false
            if (!PsiphonAutoScanner.preresolveNetworkMatches(ctx)) return false
            val all = try { PsiphonConfig.serverEntries(ctx) } catch (_: Exception) { emptyList() }
            if (all.isEmpty()) return false
            val provider = try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO }
            val exit = try {
                PsiphonRegions.egressRegion(PsiphonOptions.egressRegion(ctx)) ?: ""
            } catch (_: Exception) { "" }
            val dialEntries = try {
                PsiphonConfigPure.candidatesForDial(all, PsiphonMethodsPure.METHOD_CDN, provider, exit, null)
            } catch (_: Exception) { emptyList() }
            AutoPrepPure.pairsFreshAndCovering(
                storedPairsNonEmpty = true,
                preresolveFresh = true,
                pairsCoverDialSnis = PsiphonConfigPure.pairsCoverDialSnis(stored, dialEntries),
                networkKeyMatches = true,
            )
        } catch (_: Exception) { false }
    }

    /** True when prep has nothing left to do (both lanes' goals
     *  already met) — the message must not show. */
    fun isPrepDone(ctx: Context): Boolean {
        return try {
            !AutoPrepPure.prepNeeded(identityReady(ctx), pairsReady(ctx))
        } catch (_: Exception) { false }
    }

    /** Start the background prep, once per session. Calls [onDone]
     *  on the coordinator (background) thread with completed=true
     *  when both lanes finished without a cancel abort; the caller
     *  posts to the UI thread itself. Returns false when prep was
     *  already running / already done this session (no new work).
     *  Never throws; never blocks the caller. */
    fun startPrep(ctx: Context, onDone: (Boolean) -> Unit): Boolean {
        val appCtx = ctx.applicationContext
        if (prepDoneThisSession) return false
        if (!prepRunning.compareAndSet(false, true)) return false
        Thread({
            var completed = true
            val latch = CountDownLatch(2)
            // Lane (b): WARP identity, own thread.
            Thread({
                try {
                    val cleanIp = try { WarpFree.loadCleanList(appCtx).firstOrNull() } catch (_: Exception) { null }
                    try {
                        WarpIdentity.ensure(appCtx, "main", -1, cleanIp, WarpReg.REG_HOST)
                    } catch (t: Throwable) {
                        try { AppLog.append(appCtx, "simple", "آماده‌سازی وارپ ناموفق بود: ${t.javaClass.simpleName}.", "WARP prep failed: ${t.javaClass.simpleName}.") } catch (_: Exception) {}
                    }
                    try {
                        WarpIdentity.ensure(appCtx, "gool", -1, cleanIp, WarpReg.REG_HOST)
                    } catch (t: Throwable) {
                        try { AppLog.append(appCtx, "simple", "آماده‌سازی وارپ (gool) ناموفق بود: ${t.javaClass.simpleName}.", "WARP prep (gool) failed: ${t.javaClass.simpleName}.") } catch (_: Exception) {}
                    }
                    try { SimpleConnect.loadWarpIdentities(appCtx) } catch (_: Exception) {}
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }, "autoprep-warp").apply { isDaemon = true; start() }
            // Lane (c): Psiphon scan + pair verify, own thread.
            Thread({
                try {
                    val scanOk = try {
                        if (SimpleConnect.cancelled) {
                            false
                        } else {
                            val report = try {
                                PsiphonAutoScanner.scanAndFillSync(appCtx) { SimpleConnect.cancelled }
                            } catch (_: Exception) { null }
                            if (SimpleConnect.cancelled) {
                                completed = false
                                false
                            } else {
                                report != null
                            }
                        }
                    } catch (_: Exception) { false }
                    // The pair verify AFTER the scan: the scan alone
                    // never stamps preresolve (see the KDoc trap).
                    // Runs even when the scan verified nothing
                    // (0-result scan: verify whatever stored IPs
                    // exist; an empty store returns at once).
                    // Skipped only when a cancel aborted the scan.
                    if (!SimpleConnect.cancelled) {
                        try {
                            val entries = try { PsiphonConfig.serverEntries(appCtx) } catch (_: Exception) { emptyList() }
                            if (entries.isNotEmpty()) {
                                // v1.27: the background prep keeps the full
                                // 15 s budget and no early stop (more measured
                                // pairs = a better latency ranking for the dial).
                                PsiphonAutoScanner.verifyDialPairs(appCtx, entries, log = { line ->
                                    try { AppLog.append(appCtx, "psiphon", line, line) } catch (_: Exception) {}
                                }, budgetMs = PsiphonAutoScanner.PRE_RESOLVE_BUDGET_MS, earlyStop = false)
                            }
                        } catch (_: Exception) {}
                    } else {
                        completed = false
                    }
                    if (!scanOk) {
                        try { AppLog.append(appCtx, "psiphon", "آماده‌سازی سایفون مقداری تأیید نکرد — با مقادیر قبلی ادامه می‌دهم.", "Psiphon prep verified nothing — continuing with previous values.") } catch (_: Exception) {}
                    }
                } catch (_: Exception) {
                } finally {
                    latch.countDown()
                }
            }, "autoprep-psiphon").apply { isDaemon = true; start() }
            try {
                latch.await()
            } catch (_: InterruptedException) {
                completed = false
            }
            prepRunning.set(false)
            if (completed) prepDoneThisSession = true
            try {
                onDone(completed)
            } catch (_: Exception) {}
        }, "autoprep-coordinator").apply { isDaemon = true; start() }
        return true
    }
}
