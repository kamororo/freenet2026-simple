package com.renamer

/**
 * FreeNet2026(simple) — v1.40 pure models.
 *
 * Evidence: device log KyTx (2026-12-08 04:29:47–04:30:28 Tehran,
 * v1.39, Wi-Fi, auto CDN tap, 499 lines,
 * ~/workspace/freenet-135/log-KyTx-v139.txt).
 *
 * What KyTx proved:
 * - The Akamai tunnel Cqzq5Gn7 CONNECTED at 04:29:51.54
 *   (a1889.na.akamai.net:443, preresolved 23.207.210.69) and
 *   carried REAL traffic (TotalBytesTransferred at teardown:
 *   received 30626 / sent 32848) — but the app declared
 *   "Akamai did not connect" at the 12 s tier deadline
 *   (04:29:59.42), while the state was "Psiphon judging the
 *   tunnel with real traffic…". The tier timer measures from
 *   CONNECT START, so the dial (~4 s) + the judge (up to
 *   10.5 s) cannot fit inside 12 s — the tier kills a live
 *   tunnel before the judge can verdict.
 * - The ONLY judge lines in the whole log are "Psiphon tunnel
 *   judge finished for a stale run (gen 1) — ignored"
 *   (04:29:59.80 and 04:30:15.23). The live run was
 *   invocation=7 gen=6 (then invocation=8 gen=6). NO judge
 *   verdict was ever produced for the live run, and NO
 *   "dead-tunnel-next" fired. The Fastly tunnel lUkWvBBj
 *   connected 04:30:10.79 but carried 0 bytes (received 0 /
 *   sent 94) and died the same way — no judge verdict either.
 * - The user's entered IP 185.25.50.89 appears ZERO times in
 *   the log. a277.b.akamai.net appears only in
 *   scanner-values / DoH-skip / tested-only lines — NEVER as
 *   meekSNIServerName on any dial (dials used the entries'
 *   own hostnames: a1889.na.akamai.net, a1992.dscw7.akamai.net,
 *   a1962.r.akamai.net, ...).
 * - The Fastly onConnected thread reached the judge start
 *   3.3 s late (bridge first: "Psiphon connected" 04:30:11.94,
 *   "Whole-device routing active" 04:30:15.21, "judging…"
 *   04:30:15.22) — after the Bunny run had already started,
 *   so its judge was stale the instant it started.
 *
 * What v1.40 changes (and this file pins):
 * (#1) Judge generation + live-tunnel recognition — the judge
 *   is stamped with the run's DURABLE identity (connect_gen +
 *   invocation, from the start Intent) instead of the
 *   service-local runGen (which resets to 1 on every fresh
 *   service instance, so every run's judge read "gen 1" and
 *   the check could never tell a stale judge from the live
 *   one); the judge starts BEFORE the bridge in onConnected
 *   (it only needs the SOCKS port); a ConnectedServer with
 *   TotalBytes received > 0 counts as live and STOPS the tier
 *   timer (the service signals judging-started + live-bytes
 *   files, the main process extends the tier deadline by the
 *   judge grace once); a 0-byte tunnel still gets a DEAD
 *   verdict + next-candidate.
 * (#2) User IP + user SNI reach the dial — user-entered
 *   (IP, SNI) pairs bypass the demotion filters and the
 *   tested-only admission gate (the TLS + meek-probe results
 *   are EVIDENCE, logged, never a gate — the user's explicit
 *   value outranks our heuristic probe), are re-derived fresh
 *   at every dial from the user store (never merged into the
 *   verified-pairs store, so provenance survives), are pinned
 *   into the map selection (always-include, like live-DNS
 *   IPs), and count for tier coverage; the user SNI is sent
 *   as the wire TLS SNI via the stock library's own
 *   hostname-transform config keys
 *   (TransformHostNameProbability + CustomHostNameProbability
 *   + CustomHostNameRegexes — real Config fields in
 *   psiphon-tunnel-core, see SniTransformPure; MLM has no
 *   SNI-pinning mechanism at all — it lets the library
 *   generate a random fronting name and pins only the IP).
 */

/** #1a. The judge's generation: the run's DURABLE identity.
 *
 * The v1.39 judge stamped itself with the service-local
 * [runGen] (PsiphonVpnService, bumped in startRun). That
 * counter lives on the service INSTANCE — and the service is
 * destroyed + recreated between ladder tiers (KyTx:
 * "Psiphon service destroyed" 04:29:59.81, new start
 * 04:29:59.84) — so runGen resets to 0 and EVERY run's judge
 * carries myGen=1. A stale judge from run N and the live
 * run's judge both read gen 1: the check `myGen != runGen`
 * can never tell them apart across instances, and the log
 * line "stale run (gen 1)" names a gen that is NOT the run's
 * gen (the live run was gen 6, invocation 7).
 *
 * The durable identity is the (connect_gen, invocation) pair
 * the MAIN process assigns per run (PsiphonConnect writes it
 * into the run descriptor; the service stamps it from the
 * start Intent's "connect_gen" / "invocation_id" extras into
 * startedConnectGen / lastStartedInvocationId). The invocation
 * is unique per service start; the gen is unique per tap.
 * A judge stamped with it is stale exactly when a NEWER run
 * with a different identity was accepted — in the same
 * instance (supersede updates the fields) or when its own
 * instance was torn down (the `stopped` flag still guards
 * that case, as before). */
object JudgeGenPure {

    /** One run, identified durably across service recreations. */
    data class RunIdentity(val gen: Int, val invocationId: Long)

    /** True when the judge belongs to the CURRENT run (same
     *  gen AND same invocation). A superseded run's judge has
     *  a different invocation (same tap) or a different gen
     *  (new tap) and is stale. */
    fun isCurrentJudge(
        myGen: Int,
        myInvocationId: Long,
        currentGen: Int,
        currentInvocationId: Long,
    ): Boolean = myGen == currentGen && myInvocationId == currentInvocationId

    /** The log line for a judge that finished after its run was
     *  superseded — it names the REAL run identity (gen +
     *  invocation), so the next log never again reads "gen 1"
     *  for a gen-6 run. */
    fun staleLogLine(
        myGen: Int,
        myInvocationId: Long,
        currentGen: Int,
        currentInvocationId: Long,
    ): String =
        "Psiphon tunnel judge finished for a stale run (gen $myGen invocation $myInvocationId " +
            "— current run gen $currentGen invocation $currentInvocationId) — ignored"

    /** The log line when a judge starts, stamped with the run
     *  it belongs to. */
    fun judgeStartedLogLine(gen: Int, invocationId: Long): String =
        "Psiphon tunnel judge started (gen $gen invocation $invocationId)"
}

/** #1a (signal files). The :psiphon service and the main
 *  process share filesDir (like the heartbeat file), so the
 *  service signals the judge / live-bytes state through two
 *  tiny files the main process's tier wait polls. Content is
 *  "gen|invocation|…" — the main process only honours a
 *  signal for ITS OWN invocation, so a stale file from a
 *  previous run can never extend a new tier's deadline. Both
 *  files are deleted at every fresh run start (startRun),
 *  like the heartbeat. */
object JudgeSignalPure {

    const val JUDGING_FILE = "psiphon_judging.txt"
    const val LIVE_BYTES_FILE = "psiphon_live_bytes.txt"

    /** "gen|invocation|startedMs" — written by
     *  startTunnelJudge, the moment the judge starts. */
    fun judgingContent(gen: Int, invocationId: Long, startedMs: Long): String =
        "$gen|$invocationId|$startedMs"

    /** "gen|invocation|received|sent|ms" — written by
     *  onBytesTransferred the first time the live tunnel
     *  reports received > 0. */
    fun liveBytesContent(
        gen: Int,
        invocationId: Long,
        received: Long,
        sent: Long,
        atMs: Long,
    ): String = "$gen|$invocationId|$received|$sent|$atMs"

    /** Parse a signal file's content; null when malformed. */
    fun parseJudging(raw: String?): JudgeGenPure.RunIdentity? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split("|")
        if (parts.size < 3) return null
        val gen = parts[0].toIntOrNull() ?: return null
        val invocation = parts[1].toLongOrNull() ?: return null
        return JudgeGenPure.RunIdentity(gen, invocation)
    }

    /** Parse a live-bytes signal; null when malformed. The
     *  received total is parts[2]. */
    fun parseLiveBytes(raw: String?): Triple<JudgeGenPure.RunIdentity, Long, Long>? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.trim().split("|")
        if (parts.size < 5) return null
        val gen = parts[0].toIntOrNull() ?: return null
        val invocation = parts[1].toLongOrNull() ?: return null
        val received = parts[2].toLongOrNull() ?: return null
        val sent = parts[3].toLongOrNull() ?: return null
        return Triple(JudgeGenPure.RunIdentity(gen, invocation), received, sent)
    }

    /** True when the signal belongs to this run. */
    fun isForRun(identity: JudgeGenPure.RunIdentity?, gen: Int, invocationId: Long): Boolean =
        identity != null && identity.gen == gen && identity.invocationId == invocationId
}

/** #1b. Live-tunnel recognition + the tier deadline.
 *
 * KyTx: the tier budget (12 s) is measured from CONNECT
 * START. The Akamai dial took ~4.3 s to connect and the
 * judge needs up to 10.5 s after that (2.5 s first look +
 * 8 s dead-check) — the verdict cannot land before the
 * deadline, so the tier kills a live tunnel. The Fastly
 * dial took ~11 s, leaving ~1 s — the judge never even
 * started (the bridge delayed it 3.3 s past the kill).
 *
 * The fix: the tier deadline is EXTENDED once, by the judge
 * grace, the moment the service signals that the judge is
 * running OR that the live tunnel carries bytes. A
 * ConnectedServer with TotalBytes received > 0 IS live —
 * the tier timer stops (is extended) for it; only the
 * judge's verdict may then declare the tunnel connected
 * (CARRIES) or dead (DEAD → demote + next candidate). A
 * tunnel that never signals (never connects) keeps its
 * original 12 s budget. */
object TierLivePure {

    /** The judge's worst case (freeport values, verbatim):
     *  2.5 s first look + 8 s dead-check. */
    const val JUDGE_WORST_MS: Long =
        FreeportJudgePure.JUDGE_WINDOW_MS + FreeportJudgePure.DEAD_CHECK_MS

    /** The region wait the judge may still owe after its
     *  download (PsiphonVpnService REGION_WAIT_MS, 3 s) —
     *  it runs CONCURRENTLY with the download, so it adds
     *  nothing in practice; it is counted here anyway so the
     *  grace is a strict upper bound. */
    const val REGION_WAIT_BOUND_MS: Long = 3_000L

    /** The grace: the judge's worst case + the region wait +
     *  margin. The tier deadline is extended by this much,
     *  once, from the moment the signal is seen. */
    const val JUDGE_GRACE_MS: Long = 15_000L

    /** A ConnectedServer with TotalBytes received > 0 counts
     *  as LIVE — the tier timer must stop (be extended) for
     *  it. `connected` is the onConnected / everConnected
     *  state; `receivedBytes` is the library's TotalBytes
     *  received total for THIS tunnel. Library-internal
     *  traffic counts too (the tunnel carries) — only the
     *  judge may declare it connected, but the tier must not
     *  kill it first. */
    fun liveTunnelRecognised(connected: Boolean, receivedBytes: Long): Boolean =
        connected && receivedBytes > 0L

    /** Extend the tier deadline once, when the judge started
     *  or live bytes were seen and no extension was spent
     *  yet. Never twice (the extension is bounded — a dead
     *  judge still ends the tier). */
    fun shouldExtendDeadline(
        judgingStarted: Boolean,
        liveBytesSeen: Boolean,
        alreadyExtended: Boolean,
    ): Boolean = !alreadyExtended && (judgingStarted || liveBytesSeen)

    /** The extended deadline: now + the grace. */
    fun extendedDeadlineMs(nowMs: Long, graceMs: Long = JUDGE_GRACE_MS): Long =
        nowMs + graceMs

    /** The judge's window fits inside the grace with margin:
     *  worst-case download + region wait <= grace. */
    fun judgeWindowFitsGrace(
        graceMs: Long = JUDGE_GRACE_MS,
        judgeWorstMs: Long = JUDGE_WORST_MS,
        regionWaitMs: Long = REGION_WAIT_BOUND_MS,
    ): Boolean = graceMs >= judgeWorstMs + regionWaitMs

    /** The log line when the tier deadline is extended — it
     *  names which signal fired, so the next log proves the
     *  live tunnel stopped the timer. */
    fun extendedLogLine(signal: String, graceSeconds: Long): String =
        "Psiphon: live tunnel ($signal) — tier deadline extended +${graceSeconds}s for the judge verdict"
}

/** #2a. User-entered (IP, SNI) pairs reach the dial.
 *
 * KyTx: the user's IP 185.25.50.89 appears ZERO times —
 * not in the dial, not in the pair verify, not even in the
 * "NOT admitted" lines. The drop points, in order:
 * (1) the verify's demotion filters (meek-failure demotion
 *     + IP demotion) hold a user IP back BEFORE any check —
 *     the log's "51 demoted candidates held back" never
 *     names them, so a demoted user value dies silently;
 * (2) the tested-only admission: [testedVerify] returns
 *     null when the TLS cert-token check fails — SILENTLY
 *     (no log line at all) — and when the meek probe gets
 *     no answer. A user IP whose edge serves a cert that
 *     does not carry our token, or that ignores a bare
 *     GET /, is dropped even though MahsaNG connects with
 *     the same IP + SNI (MahsaNG runs Skip-cert ON);
 * (3) the map selection (top 6/SNI, max 3/IP) can cut a
 *     verified user pair when faster scanned pairs exist.
 *
 * The fix: a user-entered pair is admitted BY USER CHOICE.
 * The TLS + meek-probe results are EVIDENCE — run and
 * logged, including the TLS-fail case that is silent today
 * — never a gate. User pairs bypass the demotion filters,
 * are re-derived fresh at every dial from the user store
 * (never merged into the verified-pairs store, so their
 * provenance survives for the J-flow), lead the dial, are
 * pinned into the map selection (always-include, like the
 * live-DNS IPs), and count for tier coverage. A typo'd IP
 * is still rejected at the door (invalid format); a
 * valid-but-dead IP costs one parallel dial slot out of
 * 12 — the map is a pool, not a single choice, so one dead
 * user IP cannot poison the dial. */
object UserDialPure {

    /** The (IP, SNI) pairs for one provider's user-entered
     *  IPs × the dial SNIs: every user IP is attempted with
     *  every SNI the dial will use. Invalid IPs and invalid
     *  SNIs are dropped (a typo never reaches the dial). */
    fun userPairs(
        userIps: List<String>,
        dialSnis: List<String>,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val ips = userIps.map { it.trim() }.filter {
            it.isNotEmpty() && PsiphonOptionsPure.isValidIpOrCidr(it) &&
                !it.contains(':') && !it.contains('/')
        }.distinct()
        val snis = dialSnis.map { it.trim() }.filter {
            it.isNotEmpty() && PsiphonOptionsPure.isValidSniHost(it)
        }.distinct()
        val out = ArrayList<PsiphonConfigPure.VerifiedSniPair>()
        for (ip in ips) for (sni in snis) {
            val pair = PsiphonConfigPure.VerifiedSniPair(ip, sni)
            if (pair !in out) out += pair
        }
        return out
    }

    /** Admission by user choice: a user-entered pair is
     *  ALWAYS attempted (the evidence below only explains
     *  it). The meek-probe / TLS outcome never vetoes it. */
    fun admitUserPair(ip: String, sni: String): Boolean =
        ip.trim().isNotEmpty() && sni.trim().isNotEmpty()

    /** The evidence log line for one user pair: the TLS
     *  result (latency ms, or FAIL when the handshake /
     *  cert-token check failed) and the meek-probe result
     *  (HTTP status, or no answer) — and the verdict that
     *  the pair is attempted regardless. This is the line
     *  the KyTx log was missing: it proves the user value
     *  was used, and why it did or did not verify. */
    fun userPairEvidenceLogLine(
        ip: String,
        sni: String,
        tlsMs: Long?,
        meekStatus: Int?,
    ): String {
        val tls = if (tlsMs != null) "TLS ok (${tlsMs} ms)" else "TLS FAIL (handshake / cert-token check)"
        val meek = if (meekStatus != null) "meek-probe HTTP $meekStatus" else "meek-probe no answer"
        return "Psiphon user value: $ip ($sni) — $tls; $meek — attempted regardless (user-entered)"
    }

    /** User pairs lead the dial; scanned pairs follow.
     *  Dedup keeps a pair that is both user-entered and
     *  scanned exactly once, in the user position. */
    fun mergeUserPairsFirst(
        userPairs: List<PsiphonConfigPure.VerifiedSniPair>,
        scannedPairs: List<PsiphonConfigPure.VerifiedSniPair>,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val out = ArrayList<PsiphonConfigPure.VerifiedSniPair>()
        for (p in userPairs) if (p !in out) out += p
        for (p in scannedPairs) if (p !in out) out += p
        return out
    }

    /** The user IPs that must be pinned into the map
     *  selection (DialDiversityPure.alwaysIncludeIps) — the
     *  top-6/SNI + max-3/IP caps must never cut them. */
    fun alwaysIncludeUserIps(userPairs: List<PsiphonConfigPure.VerifiedSniPair>): Set<String> =
        userPairs.map { it.ip.trim() }.filter { it.isNotEmpty() }.toSet()
}

/** #2b. The user SNI as the wire TLS SNI — the stock
 *  library's own hostname-transform keys.
 *
 * v1.39's finding ("no stock config key pins the meek TLS
 * SNI") was WRONG — it checked the wrong keys. The stock
 * psiphon-tunnel-core 2.0.39 DOES have a mechanism, and it
 * is three real Config fields (psiphon/config.go):
 * - TransformHostNameProbability (config.go:982-983,
 *   "for testing purposes"): when the coin flip lands, the
 *   meek SNI is replaced by selectHostName()
 *   (dialParameters.go:984-989, frontingDialParameters.go:
 *   SNI configuration block).
 * - CustomHostNameProbability (config.go:1074-1076, same
 *   "for testing" block): when its coin flip lands,
 *   selectHostName() generates from CustomHostNameRegexes
 *   instead of the built-in values list
 *   (dialParameters.go:2469-2485).
 * - CustomHostNameRegexes (config.go:1074-1076): the
 *   regexes selectHostName() generates from.
 * All three are applied from the CONFIG (makeConfigParameters,
 * config.go:2542/2790-2795) — config values are the base
 * layer, tactics overlay on top — so they apply WITH
 * DisableTactics=true (DisableTactics only skips the tactics
 * FETCH, controller.go:151). Both strings are present in the
 * shipped 2.0.39 binary (libgojni.so:
 * TransformHostNameProbability 2 hits, CustomHostNameRegexes
 * 4 hits, CustomHostNameProbability 4 hits).
 *
 * The mechanism's scope, from the Go source:
 * - It applies to FRONTED-MEEK-OSSH and
 *   FRONTED-MEEK-QUIC-OSSH (TunnelProtocolUsesMeekHTTPS /
 *   TunnelProtocolUsesFrontedMeekQUIC, protocol.go:358/376)
 *   — the TLS + QUIC fronted-meek dials. Plain-HTTP
 *   fronted-meek has no TLS and no SNI.
 * - The SNI is replaced; the Host header stays the entry's
 *   fronting host (the switch at dialParameters.go:1578 sets
 *   MeekHostHeader = MeekFrontingHost AFTER the transform
 *   block) and the cert is verified against the ENTRY's
 *   VerifyServerName / VerifyPins, NOT against the (possibly
 *   transformed) SNI (frontingDialParameters.go:
 *   prepareDialConfigs) — so pinning the SNI cannot break
 *   cert verification.
 * - With probability 1.0 on both flips and a single regex
 *   that generates EXACTLY the user SNI (all regex metachars
 *   escaped), every fronted-meek TLS/QUIC dial in that
 *   config sends the user's SNI. The library's own
 *   ConnectingServer / ConnectedServer lines will then show
 *   meekSNIServerName=a277.b.akamai.net (with
 *   meekTransformedHostName=true).
 *
 * MLM has NO SNI-pinning mechanism (the MLM repo,
 * mlmvpn/mlmvpn_android, cloned 2026-12-08; zero hits for
 * user-SNI / SkipCert / DisableSNI / MeekDialParameters /
 * fronting-address rewriting in its Kotlin source). Its own doc
 * (PsiphonCleanIps.kt:47-49) says the core dials "whatever
 * address DNS gives for a generated name like
 * a1014.na.akamai.net, with a random SNI" and pins ONLY
 * the IP via DNSResolverPreresolvedIPAddressCIDRs at
 * probability 1.0 — the shape our app already uses. So
 * there is nothing to port verbatim from MLM; the transform
 * keys above ARE the stock-library mechanism, and they are
 * what v1.40 emits.
 *
 * What is NOT done (still unsafe): rewriting an entry's
 * meekFrontingAddresses to [userSNI]. All 479 bundled
 * entries carry an ed25519 `signature` (re-verified from
 * assets/server_entries.txt); the library verifies it at
 * import (dataStore.go:1358-1380: a bad signature DELETES
 * the entry and skips it) and at dial time
 * (dialParameters.go:1457: VerifySignature aborts the dial
 * params). A rewritten entry would be dropped, not dialled.
 * SniPinPure.ENTRY_REWRITE_SAFE stays false.
 *
 * Scope: the keys are emitted ONLY for a cdn dial of ONE
 * named provider (akamai / fastly / bunny) whose user SNI
 * is set and valid — never for auto / edge / all-fronted
 * tiers (one SNI must never be forced onto another
 * provider's entries), never when the SNI is unset. */
object SniTransformPure {

    /** The three real Config JSON keys (Go field name =
     *  JSON key — `json:",omitempty"` with no explicit
     *  name). */
    const val KEY_TRANSFORM_PROBABILITY = "TransformHostNameProbability"
    const val KEY_CUSTOM_HOSTNAME_PROBABILITY = "CustomHostNameProbability"
    const val KEY_CUSTOM_HOSTNAME_REGEXES = "CustomHostNameRegexes"

    /** Always transform the SNI (deterministic, not a coin
     *  flip per dial — the user asked for THIS SNI). */
    const val TRANSFORM_PROBABILITY = 1.0

    /** Always generate the transformed name from the custom
     *  regexes, never from the built-in values list (whose
     *  random decoy names are what the KyTx log shows as
     *  meekTransformedHostName:true with an unrelated SNI). */
    const val CUSTOM_HOSTNAME_PROBABILITY = 1.0

    /** The providers a pin may be emitted for (a single
     *  named provider — never auto / edge). */
    fun isPinnableProvider(provider: String): Boolean {
        val p = provider.trim().lowercase()
        return p == PsiphonMethodsPure.CDN_AKAMAI ||
            p == PsiphonMethodsPure.CDN_FASTLY ||
            p == PsiphonMethodsPure.CDN_BUNNY
    }

    /** Escape every regex metachar so regen generates
     *  EXACTLY this hostname — an unescaped "." would
     *  generate a RANDOM character there. */
    fun exactHostnameRegex(sni: String): String {
        val sb = StringBuilder()
        for (c in sni.trim()) {
            if (c in "\\.+*?()[]{}^$|") sb.append('\\')
            sb.append(c)
        }
        return sb.toString()
    }

    /** The CustomHostNameRegexes value for a pinned SNI: one
     *  regex, generating exactly that hostname. */
    fun transformRegexes(sni: String): List<String> =
        listOf(exactHostnameRegex(sni))

    /** The same regex, JSON-escaped (each backslash doubled)
     *  for emission inside a JSON string — an unescaped
     *  backslash would make the config JSON invalid (Go's
     *  json.Unmarshal rejects "\." as an escape). The log
     *  line and any human-readable form use the unescaped
     *  [exactHostnameRegex]. */
    fun jsonRegexes(sni: String): List<String> =
        transformRegexes(sni).map { it.replace("\\", "\\\\") }

    /** The SNI to pin for this dial, or null when no pin
     *  applies: the provider must be a single named one,
     *  the SNI must be a valid hostname, and — when the dial
     *  entries are known — it must be one the dial will
     *  actually use (sniMatchesDial against at least one
     *  entry). With NO entries known (the service's backstop
     *  rebuild, which has no entry list), the provider +
     *  validity gate alone applies — the SNI is
     *  provider-scoped by construction (the user entered it
     *  for that provider). */
    fun pinForDial(
        userSni: String,
        provider: String,
        dialEntryJsons: List<String>,
    ): String? {
        val s = userSni.trim()
        if (s.isEmpty()) return null
        if (!isPinnableProvider(provider)) return null
        if (!PsiphonOptionsPure.isValidSniHost(s)) return null
        if (dialEntryJsons.isEmpty()) return s
        for (json in dialEntryJsons) {
            if (PsiphonConfigPure.sniMatchesDial(s, json)) return s
        }
        return null
    }

    /** The log line proving the pin: the provider, the SNI
     *  the dial will send, and the exact keys — so the next
     *  device log shows the user value reaching the library,
     *  and the library's own ConnectingServer lines then
     *  show meekSNIServerName=<sni>. */
    fun sniPinLogLine(providerDisplay: String, sni: String): String =
        "Psiphon SNI pin: $providerDisplay dial sends SNI $sni on fronted-meek TLS " +
            "($KEY_TRANSFORM_PROBABILITY=1.0, $KEY_CUSTOM_HOSTNAME_REGEXES=[${exactHostnameRegex(sni)}]) " +
            "— the library generates the wire SNI from this regex; entries are NOT rewritten (signed)"
}
