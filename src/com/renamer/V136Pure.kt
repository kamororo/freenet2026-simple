package com.renamer

import java.net.URLEncoder

/**
 * v1.36 — pure rules (JVM-tested by TestV136Model).
 *
 * Evidence: device log K7wS (2026-12-07 17:34–17:36 Tehran, v1.35,
 * Wi-Fi, Psiphon «CDN fronting» PINNED Akamai — 64 s tap, 0 tunnels).
 * The tap dialled ONE IP — 2.21.20.147 — 33x (DNSPreresolved) across
 * 15+ distinct Akamai hostnames: the network's system DNS returns a
 * single dead/poisoned IP for every Akamai host, and every dial got
 * "meek connection has closed" at once. v1.35's live-DNS top-up made
 * it worse (it resolves via InetAddress.getAllByName — the same
 * poisoned system DNS — so it re-added the same dead IP: "pair
 * verify: 1 DNS-resolved extra candidates"). Attempt 2's fresh pair
 * verify found ZERO pairs ("0 pairs verified in 4244 ms", "NO
 * verified (IP, SNI) pairs — preresolved map EMPTY"), so the library
 * fell back to the same poisoned system DNS and dialled the dead IP
 * ~30 s more. And v1.35's demotion fired per-(IP, SNI): the same dead
 * IP was demoted separately under every SNI while the per-SNI floor
 * kept dead pairs in the verify set ("9 demoted candidates held back,
 * floor 2 per SNI kept").
 *
 * - [DohPure]: DNS-over-HTTPS pair discovery — the dial SNIs resolve
 *   over HTTPS (cloudflare-dns.com, then dns.google — JSON API),
 *   independent of the poisoned system DNS. Only A-record answers
 *   are taken, and they are NEVER trusted as pairs: they enter the
 *   same TLS check (exact SNI + cert-token match) as every other
 *   candidate, exactly as today. A DoH failure (blocked / unreachable)
 *   falls back silently to the current direct-DNS + system path —
 *   DoH must never break the working direct/WARP paths or the scan.
 * - [ZeroPairFailFastPure]: a tier / pinned provider whose pair verify
 *   returned 0 pairs is NOT dialled at all — the library would only
 *   resolve the meek host on poisoned DNS. The auto ladder skips
 *   straight to the next tier; a pinned provider fails at once with a
 *   clear Persian message. A doomed 64 s tap becomes seconds.
 * - Per-IP demotion (the v1.35 [PairDemotionPure] extended, same file,
 *   same store, same ~10 min window): an IP that fails meek under 2+
 *   distinct SNIs — or carries a connect-but-0-bytes tunnel — is
 *   demoted ITSELF, all its (IP, SNI) pairs, and the per-SNI floor
 *   never re-admits a pair whose IP is demoted.
 */
object DohPure {

    /** One DoH endpoint's connect + read budget (~3 s each). */
    const val DOH_TIMEOUT_MS = 3_000

    /** When both DoH endpoints fail for one host, DoH is skipped for
     *  this long instead of paying ~6 s of timeouts per SNI. */
    const val DOH_BLOCKED_COOLDOWN_MS = 60_000L

    /** The DoH endpoints, in try order (both serve dns-json). */
    val ENDPOINTS: List<String> = listOf(
        "https://cloudflare-dns.com/dns-query",
        "https://dns.google/resolve",
    )

    /** The dns-json URL for [host] on [endpoint] (A records only). */
    fun dohUrl(endpoint: String, host: String): String =
        "$endpoint?name=${URLEncoder.encode(host.trim(), "UTF-8")}&type=A"

    /**
     * Parse a dns-json body (cloudflare-dns.com / dns.google):
     * the A-record ("type": 1) answers' data, IPv4 only, in answer
     * order, deduped. AAAA (type 28) and CNAME (type 5) answers are
     * skipped — the dial is IPv4-only and a CNAME's data is a
     * hostname, not an IP. A body with no Answer array, a non-zero
     * Status, or garbage parses to empty — never throws.
     */
    fun parseAnswers(json: String?): List<String> {
        if (json.isNullOrBlank()) return emptyList()
        val answerAt = json.indexOf("\"Answer\"")
        if (answerAt < 0) return emptyList()
        val open = json.indexOf('[', answerAt)
        if (open < 0) return emptyList()
        val close = json.indexOf(']', open)
        if (close < 0) return emptyList()
        val section = json.substring(open + 1, close)
        val out = ArrayList<String>()
        val typeA = Regex("\"type\"\\s*:\\s*1\\b")
        val data = Regex("\"data\"\\s*:\\s*\"([^\"]+)\"")
        for (m in Regex("\\{[^{}]*\\}").findAll(section)) {
            val obj = m.value
            if (!typeA.containsMatchIn(obj)) continue
            val ip = data.find(obj)?.groupValues?.getOrNull(1)?.trim().orEmpty()
            if (ip.isEmpty() || ip.contains(':') || ip.contains('/')) continue
            if (!PsiphonOptionsPure.isValidIpOrCidr(ip)) continue
            if (ip !in out) out += ip
        }
        return out
    }

    /**
     * Resolve [host] over DoH with an injected fetcher (URL -> body,
     * or null on any failure). Tries [ENDPOINTS] in order and returns
     * the first endpoint's non-empty A answers; empty when every
     * endpoint failed or answered nothing. Never throws — a DoH
     * failure is the caller's cue to fall back to direct DNS + the
     * system resolver, never a reason to fail the dial. The answers
     * are DNS answers only: the caller still TLS-verifies each one
     * with the exact SNI before it can become a pair.
     */
    fun resolveHost(host: String, fetchJson: (String) -> String?): List<String> {
        val h = host.trim()
        if (!PsiphonOptionsPure.isValidSniHost(h)) return emptyList()
        for (endpoint in ENDPOINTS) {
            val body = try { fetchJson(dohUrl(endpoint, h)) } catch (_: Exception) { null }
            val answers = parseAnswers(body)
            if (answers.isNotEmpty()) return answers
        }
        return emptyList()
    }
}

/** The 0-verified-pairs fail-fast (v1.36, item B).
 *
 * Log K7wS: the pair verify returned 0 pairs and the dial ran anyway
 * — 64 s, 0 tunnels, every dial to the one poisoned IP. A dial with
 * no verified pair files an empty preresolved map, so the library
 * resolves the meek host itself on this network's poisoned DNS: it
 * cannot connect here, whatever the budget. So it is not dialled:
 * the auto ladder skips the tier, a pinned provider fails at once.
 * The message names the provider (or, for auto, that no CDN had a
 * pair) and points at the scan — the one action that can fix it.
 *
 * v1.37 (item C) NARROWS the fail-fast: the ladder still skips
 * uncovered tiers ([dialableSteps] is unchanged), and a tier dial
 * the ladder did not designate as the last resort still fails
 * fast — but a pinned provider with 0 pairs, and the ladder when
 * NO tier has a pair, now take ONE bounded last-resort dial on
 * library DNS ([LastResortDialPure], 10 s) instead of refusing
 * outright, so a fresh install (empty stores) can connect via CDN.
 * [pinnedMessageFa] still names the provider for the tier backstop;
 * [autoMessageFa] is retained (pinned) for the no-pair auto tap
 * after the last-resort dial also fails.
 */
object ZeroPairFailFastPure {

    /** Persian user-facing message for a pinned provider with 0 verified pairs. */
    fun pinnedMessageFa(providerDisplay: String): String =
        "برای $providerDisplay هیچ IP لبهٔ تأییدشده‌ای نیست — اسکن را اجرا کن یا بعداً دوباره تلاش کن"

    /** v1.47 (item 3, English audit): the English twin. */
    fun pinnedMessageEn(providerDisplay: String): String =
        "No verified edge IP for $providerDisplay — run a scan or try again later"

    /** Persian user-facing message when NO CDN tier has a verified pair. */
    fun autoMessageFa(): String =
        "برای هیچ‌یک از CDNها هیچ IP لبهٔ تأییدشده‌ای نیست — اسکن را اجرا کن یا بعداً دوباره تلاش کن"

    /** v1.47 (item 3, English audit): the English twin. */
    fun autoMessageEn(): String =
        "No verified edge IP for any CDN — run a scan or try again later"

    /**
     * The ladder steps that may dial: only tiers with at least one
     * verified (IP, SNI) pair covering their entries. A tier missing
     * from [coveredByTier] counts as covered (unknown is never
     * silently dropped — the caller only fills the map for tiers it
     * actually checked). Order kept; an empty plan stays empty.
     */
    fun dialableSteps(
        plan: List<CdnFastPathPure.TierStep>,
        coveredByTier: Map<String, Boolean>,
    ): List<CdnFastPathPure.TierStep> =
        plan.filter { coveredByTier[it.tier] != false }
}
