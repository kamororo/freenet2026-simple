package com.renamer

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorCompletionService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * v1.38 — pure rules (JVM-tested by TestV138Model).
 *
 * Evidence: device log M8F4 (2026-12-07 19:13–19:29 Tehran, v1.37,
 * Wi-Fi, 4 pinned CDN taps + 3 WARP taps, 0 ConnectedServer).
 *
 * - 19:13:55, pinned Akamai: "pair verify: skipped — fresh (< 1 h)
 *   verified (IP, SNI) pairs already cover this dial (1 pairs)" —
 *   ONE pair on ONE IP (95.100.0.16) was trusted blindly, then
 *   dialled for 28 s and failed on every entry (302, TLS timeout,
 *   meek closed, QUIC timeout, TCP i/o timeout). A 1-pair set is
 *   not a fresh set — it is a single point of failure.
 * - 19:15:32, AutoPrep verify: "0 pairs verified in 16 ms (budget
 *   15s)". 19:19:04 / 19:19:24, connect-time verifies: "0 pairs
 *   verified in 1 ms / 0 ms (budget 8s)". A 16 ms verify cannot
 *   have run a single TLS handshake (network RTT ~115 ms) — the
 *   candidate set reaching verifyCandidates was empty. The
 *   silencer is the demotion chain: the Akamai dial recorded pair
 *   failures for 95.100.0.16 under 10+ distinct SNIs, so the
 *   v1.36 2+-SNIs rule IP-demoted the store's ONLY IP — and the
 *   v1.36 floor NEVER re-admits an IP-demoted pair, so every later
 *   verify (Bunny, Fastly, edge) checked nothing in 0 ms. The
 *   verify had no stage counts, so the log could not prove it.
 * - 19:17:32 / 19:17:57 / 19:18:29, pinned Fastly / Bunny / edge:
 *   "NO verified (IP, SNI) pairs for this dial — NOT dialling"
 *   with ZERO "last-resort" lines in the whole log. v1.37 fix C
 *   claimed the pinned path takes the last-resort dial — but
 *   connectWithRetry wires pinned dials WITH tierMode=true, and
 *   the 0-pair branch `tierMode && !lastResort` returns before
 *   the last-resort dial; LastResortDialPure.shouldLastResort
 *   models a pinned dial as NON-tier (!tierMode), so the model
 *   and the wiring disagree and the dial never runs.
 * - 19:14:15–19:15:32, the Akamai tap: ~98 s resolving ~30 Akamai
 *   hostnames SEQUENTIALLY (~19 s per dead one: DoH timeouts +
 *   direct DNS + the unbounded system resolver), then a 28 s dial
 *   on ONE IP — tap total 127 s. The same ~25 dead hostnames
 *   (a1375, a804, a1509, a1302, …) were re-resolved on EVERY tap
 *   (19:18:52, 19:19:02, 19:19:24, 19:19:34, 19:20:54, 19:21:26,
 *   19:22:29, 19:22:43, 19:29:13).
 * - 19:15:36.90 + 19:15:59.29: "unexpected status code: 302 instead
 *   of 200" (2x) — the edge answered with a redirect, so the meek
 *   relay can never proceed on that host; the run kept re-trying
 *   the same dead host (a 404 kills a single-server run on the
 *   first 404 since v1.35; a 302 did not).
 * - WARP ×3, identical: scan finds 20 stable Cloudflare IPs
 *   (162.159.x.x, ~115–120 ms) but "no gateway verified with real
 *   traffic"; wide sweep 3810 IPs, 20 answered TCP; "WARP fetch
 *   failed (identity enrolled=false, records=0, fetch took ~47 s,
 *   registration not finished, budget reached, connect-ip 400=0 on
 *   0 gateway(s), 200=0)". The fetch died in the registration-IP
 *   verification (verifyEnrollIpRegShaped): no (IP, SNI) pair
 *   answered the registration-shaped probe in ~38 s of waves, the
 *   wide-sweep fallback started at ~38 s, and the 45 s REG budget
 *   killed the wait at ~47 s — POST /v0a4471/reg never ran, and
 *   Stage B (gateway test) never started, so connect-ip is 0/0.
 *   The message still claimed "2 minutes" (the 120 s BUILD budget
 *   — only true for the gateway-test phase).
 *
 * - [FreshSkipPure]: a fresh set is skippable only with >= 3 pairs
 *   on >= 2 distinct IPs — a 1-pair set re-verifies instead of
 *   being trusted blindly.
 * - [VerifyFloorPure]: when the demotion filters would leave the
 *   verify with ZERO candidates although the store/DNS produced
 *   some, the least-recently-failed pair per SNI is restored FOR
 *   THE TLS CHECK ONLY (the dial map still excludes demoted pairs)
 *   — the verify measures instead of reporting "0 pairs in 0 ms".
 * - [PinnedLastResortPure]: the wired 0-pair decision — a pinned
 *   0-pair dial takes the one bounded last-resort dial (it has no
 *   next tier to move to); a ladder tier without the designation
 *   still fails fast.
 * - [ParallelDnsPure] + [NegativeDnsCache]: dial SNIs resolve in
 *   parallel (8 threads, 10 s total budget); a hostname whose full
 *   chain answered nothing is negative-cached for 10 min.
 * - [WarpVerifyBudgetPure] + [WarpVerifyCandidatesPure]: the
 *   enroll-IP verify runs on the REG-phase deadline (45 s budget
 *   minus one worst-case POST leg set, 24 s) instead of the 240 s
 *   fetch deadline, and probes the background scan's cached TCP
 *   responders as well as the hardcoded seeds.
 * - [WarpFailMessagePure]: the WARP failure line names the real
 *   phase — a registration timeout says 45 s + the endpoint,
 *   never "2 minutes".
 */
object FreshSkipPure {

    /** A fresh set needs at least this many verified pairs to be trusted without re-verifying. */
    const val MIN_PAIRS_FOR_SKIP = 3

    /** … on at least this many distinct IPs (one IP is a single point of failure). */
    const val MIN_IPS_FOR_SKIP = 2

    /** Distinct IPs in a stored pair set. */
    fun distinctIpCount(pairs: List<PsiphonConfigPure.VerifiedSniPair>): Int =
        pairs.map { it.ip.trim() }.filter { it.isNotEmpty() }.distinct().size

    /** True when the stored set is thick enough to skip the verify:
     *  enough pairs AND enough distinct IPs. Log M8F4: 1 pair on 1 IP
     *  (95.100.0.16) was skipped, then dialled 28 s and died on every
     *  entry — a 1-pair set never skips. */
    fun skipEligible(pairs: List<PsiphonConfigPure.VerifiedSniPair>): Boolean =
        pairs.size >= MIN_PAIRS_FOR_SKIP && distinctIpCount(pairs) >= MIN_IPS_FOR_SKIP

    /** The log line when the fresh set exists and covers the dial but is too thin to trust. */
    fun ineligibleLogLine(pairCount: Int, ipCount: Int): String =
        "Psiphon pair verify: fresh skip refused — only $pairCount verified pair(s) on $ipCount IP(s) " +
            "(need $MIN_PAIRS_FOR_SKIP pairs on $MIN_IPS_FOR_SKIP IPs) — re-verifying instead of trusting the thin set"
}

/** The verify's demotion floor (v1.38, item A).
 *
 * Log M8F4: the Akamai dial demoted the store's ONLY IP (95.100.0.16)
 * under 10+ SNIs, and the v1.36 floor NEVER re-admits an IP-demoted
 * pair — so every later verify (Bunny 1 ms, Fastly 0 ms) ran with an
 * EMPTY candidate set and checked nothing. The dial map still excludes
 * demoted pairs (see [PsiphonAutoScanner.filterDemotedPairs] — that
 * rule is unchanged); this floor applies ONLY to the verify's TLS
 * CHECK: when the filters would leave zero candidates although the
 * store/DNS produced some, the least-recently-failed pair per SNI is
 * restored for the check. A TLS handshake on a demoted IP is cheap,
 * it is the only way to measure whether the IP recovered, and a pair
 * that passes TLS is filed with a fresh latency for the next tap
 * (after its demotion window expires the dial can use it again).
 * A pair that never failed under its own SNI (IP-demoted only)
 * restores first — it is the least suspect.
 */
object VerifyFloorPure {

    /** Pairs restored per SNI when the verify set would otherwise be empty. */
    const val FLOOR_PER_SNI = 1

    /** The least-suspect demoted pairs, 1 per SNI (oldest last failure
     *  first; a pair with no failure under its own SNI sorts first with
     *  lastFailureMs == 0). Empty when nothing is demoted (the caller
     *  only calls this when the filtered set came out empty) or when the
     *  input is empty. Never throws. */
    fun restoreForCheck(
        candidates: List<PsiphonAutoScannerPure.ScanCandidate>,
        failures: Map<String, List<Long>>,
        nowMs: Long,
        floorPerSni: Int = FLOOR_PER_SNI,
    ): List<PsiphonAutoScannerPure.ScanCandidate> {
        if (candidates.isEmpty()) return emptyList()
        val bySni = LinkedHashMap<String, MutableList<PsiphonAutoScannerPure.ScanCandidate>>()
        for (c in candidates) {
            if (!PairDemotionPure.isDemoted(failures, c.ip, c.sni, nowMs)) continue
            bySni.getOrPut(c.sni.trim().lowercase()) { ArrayList() } += c
        }
        if (bySni.isEmpty()) return emptyList()
        val out = ArrayList<PsiphonAutoScannerPure.ScanCandidate>()
        for ((_, group) in bySni) {
            out += group.sortedBy { PairDemotionPure.lastFailureMs(failures, it.ip, it.sni, nowMs) }
                .take(floorPerSni.coerceAtLeast(1))
        }
        return out
    }

    /** The log line when the floor restores pairs for the check. */
    fun restoreLogLine(restored: Int, total: Int): String =
        "Psiphon pair verify: demotion would leave 0 candidates — restoring $restored of $total " +
            "least-suspect pair(s) for the TLS check ONLY (the dial map still excludes demoted pairs)"
}

/** The wired 0-pair decision (v1.38, item B).
 *
 * v1.37's [LastResortDialPure.shouldLastResort] models a pinned dial
 * as NON-tier (!tierMode) — but connectWithRetry wires pinned dials
 * WITH tierMode=true (both attempts), so the 0-pair branch
 * `tierMode && !lastResort` fired for every pinned 0-pair dial and
 * the last-resort dial NEVER ran (log M8F4: ZERO "last-resort" lines;
 * pinned Fastly / Bunny / edge all "NOT dialling" in 15 s). The
 * wired decision needs the pinned flag: a pinned 0-pair dial takes
 * the one bounded last-resort dial — it has no next tier to move to,
 * and refusing outright leaves a fresh install with no dial at all.
 * A ladder tier the ladder did not designate still fails fast (the
 * ladder moves to the next tier); the ladder-designated dial takes it.
 */
object PinnedLastResortPure {

    /** What a 0-pair dial does. */
    enum class ZeroPairAction { FAIL_FAST, LAST_RESORT }

    /** The 0-pair decision from the dial's wiring: [tierMode] (a ladder
     *  tier dial), [ladderLastResort] (the ladder designated this tier as
     *  its single last resort), [pinned] (a pinned-provider dial from
     *  connectWithRetry — tierMode=true in the wiring, but it is NOT a
     *  ladder tier: there is no next tier to move to). */
    fun zeroPairAction(tierMode: Boolean, ladderLastResort: Boolean, pinned: Boolean): ZeroPairAction =
        if (!tierMode || ladderLastResort || pinned) ZeroPairAction.LAST_RESORT else ZeroPairAction.FAIL_FAST
}

/** Negative DNS cache (v1.38, item C).
 *
 * Log M8F4: the same ~25 dead Akamai hostnames (a1375, a804, a1509,
 * a1302, a713, a706, a997, … — removed from DNS) were re-resolved on
 * EVERY tap (19:18:52, 19:19:02, 19:19:24, 19:19:34, 19:20:54,
 * 19:21:26, 19:22:29, 19:22:43, 19:29:13), each paying the full
 * DoH + direct-DNS + system-resolver chain. A hostname whose full
 * chain answered nothing is cached as negative for 10 min (the same
 * window as the pair demotion) — long enough to skip the repeats of
 * one session, short enough that a recovered hostname is retried
 * soon. In-memory only (no prefs key); thread-safe; positive answers
 * are never cached (DNS answers change).
 */
class NegativeDnsCache(private val ttlMs: Long = NEGATIVE_CACHE_TTL_MS) {

    companion object {
        /** A dead hostname is not re-resolved for this long. */
        const val NEGATIVE_CACHE_TTL_MS = 10L * 60 * 1000
    }

    private val lock = Any()
    private val negatives = LinkedHashMap<String, Long>()

    /** True when [host] is negative-cached and the entry is still live
     *  (an expired entry is dropped and reports false). */
    fun isNegative(host: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val key = host.trim().lowercase()
        if (key.isEmpty()) return false
        synchronized(lock) {
            val at = negatives[key] ?: return false
            if (nowMs - at >= ttlMs) {
                negatives.remove(key)
                return false
            }
            return true
        }
    }

    /** Record [host] as negative at [nowMs] (overwrites an older entry). */
    fun record(host: String, nowMs: Long = System.currentTimeMillis()) {
        val key = host.trim().lowercase()
        if (key.isEmpty()) return
        synchronized(lock) { negatives[key] = nowMs }
    }

    /** Drop expired entries (housekeeping; [isNegative] also drops lazily). */
    fun prune(nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val it = negatives.entries.iterator()
            while (it.hasNext()) if (nowMs - it.next().value >= ttlMs) it.remove()
        }
    }

    /** Live entries right now (test hook). */
    fun size(nowMs: Long = System.currentTimeMillis()): Int {
        prune(nowMs)
        synchronized(lock) { return negatives.size }
    }
}

/** Parallel DNS fan-out (v1.38, item C).
 *
 * Log M8F4: the Akamai tap burned ~98 s resolving ~30 hostnames
 * SEQUENTIALLY (~19 s per dead one) before a 28 s dial — tap total
 * 127 s. The fan-out resolves every dial SNI on pool threads (8,
 * like the scan's pre-resolve) and collects until the total budget
 * (10 s): a hostname still resolving at the budget reports empty,
 * and its thread is interrupted (a blocking system-resolver call
 * may linger on a daemon thread — it never blocks the caller).
 * Pure: the [resolver] is injected, so the JVM test drives this
 * exact fan-out with fake slow resolvers (no network, no Android).
 */
object ParallelDnsPure {

    /** The whole fan-out's budget: all dial SNIs resolve within this, or report empty. */
    const val DNS_TOTAL_BUDGET_MS = 10_000L

    /** Pool threads (same as the scan's pre-resolve). */
    const val PARALLELISM = 8

    /** Deduped, trimmed hostnames in first-seen order. */
    fun plan(hosts: List<String>): List<String> =
        hosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()

    /** Resolve every host in [hosts] with [resolver], in parallel,
     *  within [totalBudgetMs]. The result maps EVERY planned host
     *  (a host still resolving at the budget maps to empty — never
     *  absent). Never throws; a throwing resolver reports empty for
     *  its host. [isNegative] (default: never) marks a host as a
     *  cached negative — it is mapped to empty WITHOUT calling the
     *  resolver (the scanner passes its [NegativeDnsCache] here). */
    fun resolveAll(
        hosts: List<String>,
        resolver: (String) -> List<String>,
        totalBudgetMs: Long = DNS_TOTAL_BUDGET_MS,
        isNegative: (String) -> Boolean = { false },
    ): Map<String, List<String>> {
        val wanted = plan(hosts)
        if (wanted.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, List<String>>()
        val live = wanted.filter { h -> try { !isNegative(h) } catch (_: Exception) { true } }
        for (h in wanted) if (h !in live) out[h] = emptyList()
        if (live.isEmpty()) return out
        val pool = Executors.newFixedThreadPool(PARALLELISM.coerceIn(1, live.size))
        try {
            val completion = ExecutorCompletionService<Pair<String, List<String>>>(pool)
            for (h in live) {
                completion.submit(Callable {
                    h to try { resolver(h) } catch (_: Exception) { emptyList() }
                })
            }
            val deadline = System.currentTimeMillis() + totalBudgetMs.coerceAtLeast(0L)
            var remaining = live.size
            while (remaining > 0) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                val fut = try {
                    completion.poll(left, TimeUnit.MILLISECONDS)
                } catch (_: Exception) { null } ?: break
                remaining--
                val (h, ips) = try { fut.get() } catch (_: Exception) { continue }
                out[h] = ips
            }
            for (h in live) if (h !in out) out[h] = emptyList()
            return out
        } finally {
            pool.shutdownNow()
        }
    }
}

/** The enroll-IP verify's budget inside the REG phase (v1.38, item E).
 *
 * Log M8F4: verifyEnrollIpRegShaped ran on the 240 s fetch deadline
 * (probeEnd 40 s + a 45 s sweep fallback) while the REG budget killed
 * the wait at 45 s — the sweep fallback could never complete and the
 * POST /v0a4471/reg never ran on any of the 3 taps. The TOTAL REG
 * budget is UNCHANGED (45 s); only the verify's share is capped so
 * the registration POST keeps one full worst-case leg set (all legs
 * timing out: clean-IP + clean-IP-devices + direct = 24 s). A
 * slow-but-working enrollment keeps the same 45 s total — the time
 * is reallocated from the verify's redundant sweep to the POST.
 */
object WarpVerifyBudgetPure {

    /** The POST's reserve inside the REG budget: one worst-case API call. */
    fun postReserveMs(): Long = WarpRegFastPure.worstCaseCallMs(true, false)

    /** The enroll-IP verify's deadline: the fetch's own deadline, but
     *  never past REG budget minus the POST reserve. */
    fun verifyDeadlineMs(fetchStartMs: Long, fetchDeadlineMs: Long): Long =
        minOf(fetchDeadlineMs, fetchStartMs + WarpBuildPhasePure.REG_BUDGET_MS - postReserveMs())
}

/** The enroll-probe's candidate order (v1.38, item E).
 *
 * Log M8F4: on a fresh install the clean list is empty and there is
 * no winner gateway — but the fetch's own scan had already found 20
 * stable 162.159.x.x IPs (several outside the hardcoded GATEWAYS
 * seeds: 162.159.196.75, 162.159.196.254, 162.159.195.16, …), and
 * the verify never probed them: it probed only the seeds, then ran
 * a redundant 3810-IP wide sweep to re-discover the same IPs. The
 * background scan's cached TCP responders lead the priority wave
 * after the winner + clean list (deduped, first-seen order).
 */
object WarpVerifyCandidatesPure {

    /** Priority IPs for the enroll-probe waves: winner gateway, saved
     *  clean list, scan's cached responders — deduped, blanks dropped. */
    fun priorityIps(
        winnerGateway: String,
        cleanList: List<String>,
        scanResponders: List<String>,
    ): List<String> =
        (listOf(winnerGateway) + cleanList + scanResponders)
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}

/** The phase-accurate WARP failure line (v1.38, item E).
 *
 * Log M8F4: the fetch died in the REGISTRATION phase at ~47 s while
 * the user-facing line claimed "2 minutes" (WarpBuildBudgetPure's
 * BUILD_BUDGET_MS, 120 s) — the 2-minute text is only true for the
 * gateway-test phase (TEST_BUDGET_MS, 120 s). A registration timeout
 * names its real budget (45 s) and the endpoint that never answered
 * (api.cloudflareclient.com, POST /v0a4471/reg). The non-timeout and
 * test-phase texts are WarpBuildBudgetPure's, unchanged.
 */
object WarpFailMessagePure {

    /** The registration endpoint, in text (WarpReg.REG_HOST —
     *  WarpReg is not a JVM-compiled module, so the pure message
     *  carries the literal; TestV138Model anchors it against
     *  WarpReg.kt so a rename cannot drift the message). */
    const val REG_HOST = "api.cloudflareclient.com"

    /** Persian failure line: [timedOut] is the budget flag,
     *  [registrationFinished] is true once the identity is ready
     *  (the gateway test's own budget is running then). */
    fun failMessageFa(timedOut: Boolean, registrationFinished: Boolean): String = when {
        !timedOut -> WarpBuildBudgetPure.failMessageFa(false)
        registrationFinished -> WarpBuildBudgetPure.failMessageFa(true)
        // Persian digits, like v1.30's "۲ دقیقه" (not the Latin
        // "45" a REG_BUDGET_MS/1000 interpolation would give);
        // the 45 s must stay in step with REG_BUDGET_MS.
        else -> "ثبت‌نام وارپ در ۴۵ ثانیه تمام نشد — " +
            "سرور ثبت‌نام ($REG_HOST) جواب نداد. " +
            "روش سایفون (Akamai/Fastly/…) را امتحان کنید یا بعداً دوباره بزنید."
    }

    /** English failure line (same phases). */
    fun failMessageEn(timedOut: Boolean, registrationFinished: Boolean): String = when {
        !timedOut -> WarpBuildBudgetPure.failMessageEn(false)
        registrationFinished -> WarpBuildBudgetPure.failMessageEn(true)
        else -> "WARP registration did not finish within ${WarpBuildPhasePure.REG_BUDGET_MS / 1000} seconds — " +
            "the registration server ($REG_HOST) did not answer. " +
            "Try a Psiphon method (Akamai/Fastly/…) or tap again later."
    }
}
