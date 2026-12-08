package com.renamer

/**
 * v1.37 — pure rules (JVM-tested by TestV137Model).
 *
 * Evidence: device log mKXh (2026-12-07 18:39–18:41 Tehran, v1.36,
 * Wi-Fi, 4 pinned CDN taps, 0 tunnels).
 *
 * - 18:39:51 + 18:40:02, pinned Akamai: fail-fast in 0 s — "pair
 *   verify: no stored edge IPs to verify — the dial has no
 *   preresolved map", "NO verified (IP, SNI) pairs for this dial —
 *   NOT dialling Akamai". The CDN edge-IP store was EMPTY (0 edge
 *   IPs) because the scan that started at 18:39:44 writes the
 *   store only at completion (after the slow SNI-discovery phase)
 *   and the 30 s sync-scan budget timed out at 18:40:14 ("sync
 *   scan timed out after 30 s — continuing with previous values")
 *   while the scan was still mid-verify.
 * - 18:40:24/25: the scan DID finish — "auto-scan: 94 of 246
 *   candidates verified with TLS", "auto-scan done: 24 clean IPs,
 *   24 CDN edge IPs verified; best: 151.101.1.55, 43.249.75.254,
 *   2.16.168.218" — yet the taps minutes before it read 0. The
 *   scan verified IPs but the store stayed 0 until the end.
 * - 18:40:46, pinned Bunny: 16 pairs verified in 408 ms, 6 in the
 *   map, dialled — server oqH+meb5 failed 6x "meek connection has
 *   closed" on 3 DIFFERENT real IPs (156.146.40.49, 185.40.106.117,
 *   185.93.2.246), 21 s. Bunny's meek path is dead regardless of
 *   IP — no code fix needed there; rotation / pin-lock handles it.
 * - 18:41:50, pinned edge: 51 pairs verified in 5027 ms BUT "edge
 *   pick: 0 of 51 verified pairs are on the user's 0 CDN edge IPs
 *   — only these feed the map" → "NOT dialling edge", 5 s. The
 *   merged store held 24 IPs by then, but the v1.26 edge rule
 *   filters them to non-Akamai/Fastly/Bunny ranges — 0 left — so
 *   the store gate blocked edge COMPLETELY.
 * - ZERO DoH lines in the whole log ("doh|cloudflare-dns|
 *   dns.google" matches nothing) — DoH was invoked (the scan's
 *   pre-resolve calls resolveOneHost, which tries DoH first) but
 *   logs nothing, so the next log cannot tell whether the
 *   pre-resolve's real Akamai IPs (18:39:44: a1679.dscna.akamai.net
 *   -> 23.44.201.143, 23.44.201.142) came from DoH or from direct
 *   DNS; and the pair verify never reached DNS resolution at all
 *   on the pinned path (it returns early on an empty store).
 *
 * - [ScanStreamPure]: the scan streams each verified edge IP into
 *   the stores AS SOON AS it is verified (under the store lock),
 *   never only at scan completion — a tap during a scan sees the
 *   IPs verified so far. Every stream write is logged (count +
 *   IPs). The sync-scan timeout no longer orphans the scan: the
 *   `scanning` guard is released only when the background scan
 *   actually finishes.
 * - [EdgeEmptyStorePure]: the edge store gate applies ONLY when
 *   the store is non-empty. With 0 stored CDN edge IPs the edge
 *   pick uses the verified pairs directly (no store gate).
 * - [LastResortDialPure]: v1.36's 0-pair fail-fast is narrowed —
 *   a tier / pinned provider with 0 verified pairs takes ONE
 *   bounded library-DNS fallback dial (single startTunneling,
 *   ~10 s budget) instead of refusing outright, so a fresh
 *   install (empty stores) can connect via CDN. The ladder still
 *   skips uncovered tiers; only when NO tier has a pair does it
 *   dial the first plan step once as the last resort.
 * - [DohTracePure]: every DoH attempt is traced (endpoint,
 *   answers, failure reason) so the next device log MUST show DoH
 *   lines and name which resolver produced each answer.
 * - [FreshInstallPure]: the fresh-install path (empty stores, no
 *   scan history) — the pair verify resolves the dial SNIs over
 *   DNS (DoH first) as its ONLY candidates instead of returning
 *   early on an empty store, and the tap proceeds (with pairs, or
 *   with the one bounded last-resort dial) instead of failing
 *   fast on every provider.
 */
object ScanStreamPure {

    /** The providers whose verified IPs enter the MERGED edge
     *  store — the same rule as [PsiphonAutoScannerPure.selectCdnEdgeIps]:
     *  only Akamai/Fastly-verified edges dial. (Bunny/Cloudflare
     *  edges live in their own per-provider list only.) */
    fun entersMergedStore(provider: String): Boolean =
        provider == PsiphonMethodsPure.CDN_AKAMAI ||
            provider == PsiphonMethodsPure.CDN_FASTLY

    /** Merge ONE verified IP into a stored list: deduped, capped
     *  at [PsiphonAutoScannerPure.CDN_EDGE_KEEP], arrival order —
     *  the scan's final write re-sorts by measured latency and
     *  re-caps, so the stream is the early (not the final) list.
     *  Never throws; an empty/blank IP changes nothing. */
    fun mergeOne(
        existing: List<String>,
        ip: String,
        keep: Int = PsiphonAutoScannerPure.CDN_EDGE_KEEP,
    ): List<String> {
        val clean = ip.trim()
        if (clean.isEmpty()) return existing
        return (existing + clean).filter { it.isNotEmpty() }.distinct().take(keep)
    }

    /** The log line for one stream write: the IP + both counts.
     *  One line per verified IP (log mKXh: the scan verified 94
     *  IPs while the taps read 0 — the next log shows each one
     *  landing). */
    fun writeLogLine(ip: String, provider: String, mergedCount: Int, providerCount: Int): String =
        "Psiphon auto-scan: stored verified edge IP $ip ($provider) — merged store $mergedCount IPs, $provider list $providerCount IPs"
}

/** The edge pick's store gate (v1.37, item B).
 *
 * Log mKXh 18:41:50: 51 verified pairs, but "0 of 51 verified
 * pairs are on the user's 0 CDN edge IPs — only these feed the
 * map" → NOT dialling edge. The merged store held 24 IPs, but
 * the v1.26/v1.28 strict edge rule filters them to
 * non-Akamai/Fastly/Bunny ranges — 0 left — so the gate blocked
 * edge COMPLETELY. The gate is a refinement for a store that
 * HAS edge IPs; with an empty store there is nothing to gate
 * on, so the verified pairs feed the map directly. The gate
 * still applies in full the moment the store is non-empty. */
object EdgeEmptyStorePure {

    /** True when the store gate applies: only when the user has
     *  stored CDN edge IPs. */
    fun storeGateApplies(edgeIps: Collection<String>): Boolean = edgeIps.isNotEmpty()

    /** The pairs the edge dial files: store-gated when the store
     *  is non-empty, the verified pairs directly when it is empty
     *  (no gate). The gated branch is the unchanged v1.26
     *  [PsiphonConfigPure.edgeScopedPairs] rule. */
    fun edgePairs(
        verifiedPairsAll: List<PsiphonConfigPure.VerifiedSniPair>,
        edgeIps: Collection<String>,
    ): List<PsiphonConfigPure.VerifiedSniPair> =
        if (edgeIps.isEmpty()) verifiedPairsAll
        else PsiphonConfigPure.edgeScopedPairs(verifiedPairsAll, edgeIps)

    /** The log line when the store is empty and the gate is
     *  skipped: the count is the verified pairs, used directly. */
    fun emptyStoreLogLine(verifiedPairs: Int): String =
        "Psiphon edge pick: the edge-IP store is empty — using all $verifiedPairs verified pairs directly (no store gate)"
}

/** The bounded last-resort dial (v1.37, item C).
 *
 * v1.36's 0-pair fail-fast (log K7wS: 64 s, 0 tunnels, every dial
 * to the one poisoned IP) was too absolute: with an empty store
 * it refused every CDN dial, including the library-DNS fallback
 * v1.34 used — so a fresh install (empty stores) could NEVER
 * connect via CDN. The refusal is narrowed, not removed: a tier
 * the ladder did not designate as the last resort still fails
 * fast (the ladder moves to the next tier); every other 0-pair
 * dial takes ONE bounded last-resort dial on library DNS instead
 * of refusing outright. The bound is the v1.36-kept
 * [CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS] (10 s): poisoned
 * DNS can burn at most ~10 s, never 30–60 s. The message says
 * it is a last resort, in Persian, up front. */
object LastResortDialPure {

    /** The last-resort dial is ONE attempt, never a ladder of them. */
    const val MAX_ATTEMPTS = 1

    /** The last-resort budget: the unverified-tier budget (10 s). */
    fun budgetMs(): Long = CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS

    /** Whether a 0-pair dial takes the last-resort path: in tier
     *  mode only when the ladder designated this tier as its
     *  single last resort; a pinned (non-tier) dial always does.
     *  A non-zero pair count never takes it.
     *  v1.38 CORRECTION: the pinned path wires its dials WITH
     *  tierMode=true (connectWithRetry, both attempts), so this
     *  rule as written returns false for every pinned 0-pair dial
     *  — log M8F4 has ZERO "last-resort" lines (pinned Fastly /
     *  Bunny / edge all "NOT dialling" in 15 s). The wired
     *  decision is [PinnedLastResortPure] (it takes the pinned
     *  flag); this function keeps its ladder-only meaning and is
     *  no longer the wired 0-pair branch. */
    fun shouldLastResort(verifiedPairs: Int, tierMode: Boolean, ladderLastResort: Boolean): Boolean =
        verifiedPairs == 0 && (!tierMode || ladderLastResort)

    /** The ladder's single last-resort dial: when NO tier has a
     *  verified pair, the FIRST plan step dials once on library
     *  DNS — never every tier, never a re-run of the ladder.
     *  Null when at least one tier is dialable (no last resort
     *  needed) or the plan is empty. */
    fun ladderLastResortStep(
        plan: List<CdnFastPathPure.TierStep>,
        dialable: List<CdnFastPathPure.TierStep>,
    ): CdnFastPathPure.TierStep? =
        if (dialable.isEmpty()) plan.firstOrNull() else null

    /** The effective wait budget for the dial: a last-resort dial
     *  is clamped to the 10 s bound; any other dial keeps its
     *  budget (the 12 s tier budgets and the direct-over-WARP
     *  budgets are untouched). */
    fun dialBudgetMs(budgetMs: Long, lastResort: Boolean): Long =
        if (lastResort) minOf(budgetMs, CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS) else budgetMs

    /** Persian user-facing message: a last-resort attempt, not a
     *  promise — the dial may still fail on poisoned DNS. */
    fun lastResortMessageFa(providerDisplay: String): String =
        "برای $providerDisplay هیچ IP لبهٔ تأییدشده‌ای نیست — یک تلاش آخر با DNS معمولی (۱۰ ثانیه) انجام می‌شود"

    /** v1.47 (item 3, English audit): the English twin. */
    fun lastResortMessageEn(providerDisplay: String): String =
        "No verified edge IP for $providerDisplay — one last attempt with plain DNS (10 seconds)"

    /** The log line for the last-resort dial: loud, and it names
     *  the bound (one attempt, 10 s). */
    fun logLine(providerDisplay: String): String =
        "Psiphon: NO verified (IP, SNI) pairs for this dial — LAST-RESORT dial of $providerDisplay on library DNS (one attempt, ${CdnFastPathPure.UNVERIFIED_TIER_BUDGET_MS / 1000} s budget; the preresolved map is EMPTY)"
}

/** DoH observability (v1.37, item D).
 *
 * Log mKXh has ZERO DoH lines: [DohPure.resolveHost] returns the
 * answers but says nothing about which endpoint answered, whether
 * an endpoint failed, or whether the cooldown skipped DoH — so
 * the next log cannot tell whether the pre-resolve's real Akamai
 * IPs came from DoH or from direct DNS. This traced variant
 * records one attempt per endpoint tried (in try order) and the
 * caller logs each one. The resolution rule is unchanged: the
 * first endpoint's non-empty A answers win; a failure falls
 * through silently to the next endpoint, then to direct DNS +
 * the system resolver. */
object DohTracePure {

    /** One DoH endpoint tried for one host. [fetchFailed] is true
     *  when the GET itself failed (timeout / non-200 / throw);
     *  false with empty [answers] means the endpoint answered
     *  but with no A records for the host. */
    data class DohAttempt(
        val endpoint: String,
        val answers: List<String>,
        val fetchFailed: Boolean,
    ) {
        val answered: Boolean get() = answers.isNotEmpty()
    }

    /** The traced resolution: the answers (first endpoint's
     *  non-empty A answers, else empty) + every attempt made. */
    data class DohTrace(val host: String, val answers: List<String>, val attempts: List<DohAttempt>)

    /** Resolve [host] over DoH with an injected fetcher (URL ->
     *  body, or null on any failure), tracing every attempt.
     *  Never throws. An invalid hostname fetches nothing (no
     *  attempts) — same rule as [DohPure.resolveHost]. */
    fun resolveHostTraced(host: String, fetchJson: (String) -> String?): DohTrace {
        val h = host.trim()
        if (!PsiphonOptionsPure.isValidSniHost(h)) return DohTrace(h, emptyList(), emptyList())
        val attempts = ArrayList<DohAttempt>()
        for (endpoint in DohPure.ENDPOINTS) {
            val body = try { fetchJson(DohPure.dohUrl(endpoint, h)) } catch (_: Exception) { null }
            val answers = DohPure.parseAnswers(body)
            attempts += DohAttempt(endpoint, answers, fetchFailed = body == null)
            if (answers.isNotEmpty()) return DohTrace(h, answers, attempts)
        }
        return DohTrace(h, emptyList(), attempts)
    }

    /** The log line for one attempt: endpoint, host, outcome.
     *  An answering endpoint names its IPs (the next log can
     *  tell DoH answers from direct-DNS answers); a failure
     *  names its reason. */
    fun attemptLogLine(host: String, attempt: DohAttempt): String {
        val short = attempt.endpoint.removePrefix("https://").substringBefore('/')
        return when {
            attempt.answered ->
                "Psiphon DoH: $short $host -> ${attempt.answers.size} A answers (${attempt.answers.joinToString(", ")})"
            attempt.fetchFailed ->
                "Psiphon DoH: $short $host -> no answer (fetch failed)"
            else ->
                "Psiphon DoH: $short $host -> no A answers"
        }
    }

    /** The log line when DoH is skipped for a host by the
     *  blocked-cooldown (both endpoints failed < 60 s ago). */
    fun cooldownLogLine(host: String): String =
        "Psiphon DoH: skipped for $host — blocked cooldown (both endpoints failed <60 s ago)"

    /** The log line for the fallback source of one hostname's
     *  answers: direct DNS or the system resolver, with the
     *  count — so the next log names the resolver for every
     *  answer, never just the IPs. */
    fun fallbackLogLine(host: String, source: String, ips: List<String>): String =
        if (ips.isEmpty()) "Psiphon DNS: $host -> no answer (DoH + direct DNS + system resolver)"
        else "Psiphon DNS: $host via $source -> ${ips.size} IPs (${ips.joinToString(", ")})"
}

/** The fresh-install path (v1.37, item E).
 *
 * A fresh install has empty stores and no scan history. v1.36
 * failed fast on EVERY provider in that state: the pair verify
 * returned early on an empty store (before resolving any DNS),
 * the edge pick gated on the empty store, and the 0-pair
 * fail-fast refused the dial. v1.37: the verify resolves the
 * dial SNIs over DNS (DoH first) as its ONLY candidates, the
 * edge pick skips the gate on an empty store, and a 0-pair dial
 * takes the one bounded last-resort dial — so a CDN tap can
 * proceed instead of failing fast on every provider. */
object FreshInstallPure {

    /** What a fresh-install tap does. */
    enum class TapOutcome { DIAL_WITH_PAIRS, DIAL_LAST_RESORT, FAIL_FAST }

    /** The tap's outcome from the verified-pair count: pairs →
     *  dial with them; none → one bounded last-resort dial (the
     *  last resort is always enabled on a fresh install);
     *  fail-fast only when the last resort is disabled (never on
     *  a fresh install — it exists so the rule stays total). */
    fun tapOutcome(verifiedPairs: Int, lastResortEnabled: Boolean = true): TapOutcome = when {
        verifiedPairs > 0 -> TapOutcome.DIAL_WITH_PAIRS
        lastResortEnabled -> TapOutcome.DIAL_LAST_RESORT
        else -> TapOutcome.FAIL_FAST
    }

    /** The verify's candidate set: stored edge IPs PLUS the
     *  DNS-resolved extras (DoH first). Empty only when BOTH are
     *  empty — the old early return on an empty store alone is
     *  gone, so a fresh install still has candidates to verify. */
    fun verifyCandidates(storedIps: Collection<String>, dnsExtraIps: Collection<String>): List<String> =
        (storedIps + dnsExtraIps).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
}
