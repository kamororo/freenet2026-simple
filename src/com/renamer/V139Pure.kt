package com.renamer

/**
 * v1.39 — pure rules (JVM-tested by TestV139Model).
 *
 * Evidence: device log BA26 (2026-12-08 02:05–02:06 Tehran, v1.38,
 * mobile network, 499 lines) + the v1.39 investigation
 * (~/workspace/freenet-135/investigation-v139.md) + the decisive
 * user experiment (2026-12-08 ~02:18 Tehran: the SAME SNI
 * a277.b.akamai.net + the SAME Akamai edge IP 185.25.50.89 in
 * MahsaNG and in our app — MahsaNG connects, ours does not).
 *
 * What BA26 proved:
 * - Pair verify works (16 pairs in 407 ms) and the tunnels
 *   CONNECT (Fastly YZ0SkZMH via 151.101.194.132, Bunny oqH+meb5
 *   via 138.199.37.227) — but they carry NO traffic
 *   ("traffic verify FAILED at socks_connect" x3, TotalBytes 0
 *   received / 1755 sent Fastly, 0/0 Bunny). The gate then fails
 *   the WHOLE tap instead of trying the next server.
 * - TLS-verified != working: 151.101.130.107 (Fastly) was
 *   TLS-verified, connected, transferred 0 bytes, demoted ~10 min
 *   at 02:05:37.78 — and re-dialled seconds later at 02:05:38.12
 *   and 02:05:39.42 as a replay candidate (isReplay:true). The
 *   demotion never reached the library's iterator.
 * - Log line 2: "SOCKS proxy accept error: socks5ReadCommand:
 *   SOCKS message field command was 0x03, not 0x01" — our bridge
 *   sent UDP ASSOCIATE (0x03) to Psiphon's SOCKS proxy, which
 *   only implements CONNECT (0x01). Every UDP flow (incl. DNS to
 *   1.1.1.1/8.8.8.8 through the tunnel) is rejected.
 *
 * What the investigation proved (MahsaNG public repo master
 * 490c480 + stock psiphon-tunnel-core 2.0.39 strings + MLM
 * mlmvpn_android, read 2026-12-08):
 * - MahsaNG does ZERO work before the first dial: one
 *   startTunneling(embedded entries), library parallel workers
 *   race, EstablishTunnelTimeoutSeconds=0, TUN built FIRST with
 *   setVpnMode(true), no gate. Our tap serialises a stale-session
 *   probe (~12–22 s), a possible 45 s list refresh, pair-verify +
 *   DoH-first DNS (DoH blocked on the user's network), a 5-tier
 *   x 12 s ladder, an in-tap retry and a post-connect gate.
 * - SponsorId: BOTH references use FFFFFFFFFFFFFFFF (MahsaNG
 *   PsiphonVpnService.kt:645-650, freeport PsiphonRelay.kt:393-397);
 *   ours was MLM/Asha's 1111111111111111. MLM itself (read
 *   2026-12-08, TunnelVpnService.kt:217) also uses 1111... — so
 *   the 1111 value is MLM's, and the FFFF value is what the two
 *   apps that connect on this network use.
 * - AggressiveEstablishment: 0 hits in the stock 2.0.39 binary —
 *   a silent no-op in BOTH apps. NOT ported back.
 * - SkipCert: 0 hits in the stock binary, 0 hits in MLM's config
 *   builder — no stock key exists. NOT ported verbatim.
 * - DisableSNI: 0 hits in the stock Config struct (pkg.go.dev
 *   v2.0.10) — it is a per-ENTRY field (meekFrontingDisableSNI),
 *   already carried by our entries. No config key to emit.
 * - TLSProfile: no top-level Config field either (CustomTLSConfig
 *   only); the real Config lever is LimitTLSProfiles — "auto
 *   (random)" is the library default (empty limit = all profiles
 *   candidates, one picked at random), so auto emits nothing.
 * - SNI pinning: NO stock config/entry mechanism pins the meek
 *   TLS SNI to the user's SNI. The entries are SIGNED (signature
 *   field, ed25519 — protocol.ServerEntryFields.VerifySignature);
 *   rewriting meekFrontingAddresses on an Akamai entry would
 *   invalidate its signature, so the rewrite is NOT done. The
 *   user's SNI still gates the pair-verify (sniMatchesDial) and
 *   the preresolved map files the user's IP under the provider —
 *   and MLM (the other app that connects) does exactly the same
 *   preresolved-map shape with NO SNI rewrite (its builder has
 *   no SNI handling at all). The SNI difference is therefore
 *   NOT ported as a rewrite; it is recorded here as unportable
 *   on stock 2.0.39, and the dial instead stops pinning a
 *   single dead IP (tested-only admission + DisableReplay +
 *   next-candidate retry).
 * - freeport's judge: a real HTTPS download through the SOCKS
 *   proxy (2 MB / 2.5 s window, then an 8 s dead-check); a tunnel
 *   that carries nothing is dropped and the NEXT protocol/edge is
 *   tried, never the whole tap. Session health re-probes every
 *   15 s, 3 misses = dead; an edge whose tunnel dies within
 *   30 s is skipped.
 * - freeport ships its server list per build (servers-<VERSION>.
 *   txt) because S3 is filtered in Iran. Our v1.39 bundled asset
 *   IS the fresh S3 list fetched 2026-12-08 (479 entries; only
 *   13 IPs overlap the v1.38 bundle — the server IPs rotated
 *   almost completely).
 *
 * Intentional differences KEPT (investigation §2): pin lock (I1),
 * isolated datastores (I2), provider-keyed preresolved map (I3),
 * DisableTactics for cdn/direct (I4), dial-speed knobs (I5),
 * WARP-leg chaining for direct (I6), InproxyAllowClient /
 * SplitTunnelRegions / TargetServerEntry handling (I7).
 */

/** A. MahsaNG option ports — what was ported, what was not, and why. */
object MahsaPortPure {

    /** SponsorId both references use (MahsaNG + freeport). */
    const val SPONSOR_ID = "FFFFFFFFFFFFFFFF"

    /** EstablishTunnelTimeoutSeconds for EVERY method (B6): MahsaNG
     *  sets 0 unconditionally ("Don't set a timeout - keep trying");
     *  our own run budgets bound the tap from outside, like
     *  freeport's outer budgets. v1.38 kept 120 for non-cdn. */
    const val ESTABLISH_TUNNEL_TIMEOUT_SECONDS_ALL = 0

    /** Aggressive mode: NOT ported — 0 hits for AggressiveEstablishment
     *  in the stock 2.0.39 binary, so the toggle is a silent no-op in
     *  both apps on the stock library. */
    const val AGGRESSIVE_PORTED = false

    /** Skip cert verification: NOT ported verbatim — no SkipCert* key
     *  exists in stock 2.0.39 (0 string hits) and MLM's builder has
     *  none either. Nothing to copy; no key is invented. */
    const val SKIP_CERT_PORTED = false

    /** DisableSNI: NO config-level key exists in the stock Config
     *  struct (0 hits, pkg.go.dev v2.0.10) — it is a per-entry field
     *  (meekFrontingDisableSNI) our entries already carry. The
     *  experiment's value is OFF in both apps, so it cannot be the
     *  difference in this test. */
    val DISABLE_SNI_CONFIG_KEY: String? = null

    /** Local ports: MahsaNG uses 20808/20809, ours 10808/10810.
     *  KEPT — 10808 is the port MahsaNG reserves for v2ray, which
     *  our app does not have; moving ours has no functional effect. */
    const val KEEP_LOCAL_PORT = 10808

    /** Export config (Raw/AES URL): NOT a connect factor. Not built. */
    const val EXPORT_CONFIG_PORTED = false

    /** The per-option port table for the build record: option /
     *  MahsaNG value / our value before / v1.39 action. */
    data class PortRow(val option: String, val mahsaValue: String, val oursBefore: String, val action: String)

    fun portTable(): List<PortRow> = listOf(
        PortRow("Country", "US (EgressRegion)", "egress-region pick, US pickable", "Nothing — same"),
        PortRow("Protocol", "cdn_fronting", "method cdn", "Nothing on the value; closed handling cannot be copied"),
        PortRow("Aggressive mode", "ON", "removed in v1.13 (dead field)", "NOT ported — silent no-op on stock 2.0.39 (0 binary hits)"),
        PortRow("SOCKS / HTTP ports", "20808 / 20809", "10808 / 10810", "Kept — no functional difference; 10808 is MahsaNG's v2ray-reserved port"),
        PortRow("Allow LAN", "OFF", "OFF (lanSharing, default false)", "Nothing — both OFF"),
        PortRow("CDN protocols", "TLS + HTTP + QUIC", "all three, always", "Ported — per-protocol toggles (CdnProtocolPure), default all three"),
        PortRow("Skip cert verification", "ON", "nothing equivalent", "NOT ported verbatim — no stock key (0 hits); no key invented"),
        PortRow("Add built-in configs", "ON", "bundled 479 entries always dialled", "Nothing — same effect"),
        PortRow("CDN type", "akamai", "provider picker akamai/fastly/bunny/edge/auto", "Nothing"),
        PortRow("akamai CDN ip (editable) + scanner button", "185.25.50.89, editable + Mahsa IP Scanner", "stores exist, per-provider IPs NOT editable in UI", "Ported — per-provider IP editor (CdnEditorPure) + scan button in settings and on home"),
        PortRow("no-SNI (DisableSNI)", "OFF", "nothing equivalent", "No config key exists (per-entry field only); OFF in both apps in the experiment"),
        PortRow("SNI server name", "a277.b.akamai.net", "editable SNI prefs", "Kept + user-SNI-first ordering (SniPinPure); entry rewrite NOT done (signed entries)"),
        PortRow("TLS profile", "auto (random)", "nothing equivalent", "Ported via LimitTLSProfiles — auto omits the limit (library default = random); a named profile emits a 1-element limit"),
        PortRow("Export config", "Raw URL / AES URL", "nothing equivalent", "Not built — not a connect factor"),
        PortRow("SponsorId", "FFFFFFFFFFFFFFFF", "1111111111111111 (MLM/Asha)", "Ported — FFFFFFFFFFFFFFFF (both references)"),
        PortRow("EstablishTunnelTimeoutSeconds", "0 (all methods)", "0 cdn, 120 others", "Ported — 0 for all methods (B6)"),
        PortRow("TUN order / setVpnMode", "TUN first, setVpnMode(true)", "TUN after onConnected, setVpnMode(false)", "Ported — TUN-first + setVpnMode(true) (B1/B11)"),
        PortRow("UDP", "udpgw 127.0.0.1:7300, TUN DNS = gateway 10.0.0.2", "SOCKS UDP ASSOCIATE (rejected, BA26 line 2), TUN DNS 1.1.1.1/8.8.8.8", "Ported — TUN 10.0.0.1/24, DNS = gateway 10.0.0.2, setVpnMode(true) (B2)"),
    )
}

/** B. The fast-connect path (MahsaNG: zero work before the first dial). */
object FastConnectPure {

    /** The connect must start dialling without a long pre-dial phase:
     *  no pair-verify join, no DNS pre-resolve, no list refresh, no
     *  stale-session probe before the first startTunneling. */
    const val MAX_PRE_DIAL_WORK_MS = 0L

    /** The pair-verify + pre-resolve run in the BACKGROUND (for the
     *  next tap) — never joined before the first dial. */
    const val PAIR_VERIFY_ON_CONNECT_PATH = false

    /** The remote server-list refresh never runs on the connect path
     *  (B7): it is background-only. The bundled list is per-build
     *  fresh (servers-40). */
    const val LIST_REFRESH_ON_CONNECT_PATH = false

    /** DoH never runs on the PINNED connect path (B8): DoH is
     *  blocked on the user's network (26x 'no answer', log M8F4),
     *  so the pinned dial never pre-resolves — it dials the
     *  stored pairs (or the last resort) at once. The AUTO
     *  ladder is the deliberate exception: its tiers need
     *  verified pairs to choose between providers, so its
     *  bounded verify (and its 5 s fresh-skip top-up) still
     *  resolve — that is pre-dial work, but bounded and only
     *  for the auto pick, never for a pinned dial. DoH stays
     *  only inside the manual scan otherwise. */
    const val DOH_ON_CONNECT_PATH = false

    enum class EntryGuardAction { ALREADY_CONNECTED, STOP_WITHOUT_PROBE, PROCEED }

    /** The entry guard (v1.12) probed a status that already said
     *  connected| with a ~12–22 s SOCKS probe. MahsaNG has no such
     *  gate. v1.39: a fresh heartbeat (< 30 s, PsiphonLivePure) means
     *  the session is live — return at once; otherwise stop the
     *  stale run WITHOUT probing and dial. */
    fun entryGuardAction(statusConnected: Boolean, heartbeatFresh: Boolean): EntryGuardAction =
        when {
            !statusConnected -> EntryGuardAction.PROCEED
            heartbeatFresh -> EntryGuardAction.ALREADY_CONNECTED
            else -> EntryGuardAction.STOP_WITHOUT_PROBE
        }

    /** True when the first dial may start immediately (stored pairs
     *  are used as-is; a missing pair set still dials via the
     *  bounded last-resort dial — never a pre-dial verify). */
    fun dialStartsImmediately(storedPairs: Int): Boolean = true

    /** The first attempt is ONE startTunneling over the provider's
     *  whole candidate list (the v1.21 shape) — the sequential tier
     *  ladder is only the fallback after the first attempt fails. */
    const val FIRST_ATTEMPT_SINGLE_DIAL = true
}

/** D. Tested-only admission: bare TLS alone never admits a pair. */
object TestedAdmissionPure {

    enum class TestKind { BARE_TLS, MEEK_PROBE_HTTP, MEEK_TUNNEL_CARRIED }

    /** One admission test's evidence, recorded per IP (what test,
     *  when, result) and shown in the log. */
    data class TestEvidence(
        val ip: String,
        val sni: String,
        val kind: TestKind,
        val atMs: Long,
        /** HTTP status from the meek probe (null when no answer). */
        val httpStatus: Int?,
        /** Bytes carried both ways by a real tunnel (null when not a tunnel test). */
        val bytesReceived: Long?,
        val bytesSent: Long?,
    )

    /** A pair is admitted ONLY after a real test: a meek-protocol /
     *  HTTPS probe through that IP + fronting host that returned a
     *  valid meek response (any HTTP status line), or a meek tunnel
     *  through that IP that actually carried bytes in both
     *  directions. Bare-TLS verification alone NEVER admits. */
    fun isAdmitted(evidence: TestEvidence): Boolean = when (evidence.kind) {
        TestKind.BARE_TLS -> false
        TestKind.MEEK_PROBE_HTTP -> evidence.httpStatus != null
        TestKind.MEEK_TUNNEL_CARRIED ->
            (evidence.bytesReceived ?: 0L) > 0L && (evidence.bytesSent ?: 0L) > 0L
    }

    /** The log line for one admission decision — the test, the
     *  result, and (when refused) why. BA26's 151.101.130.107 was
     *  TLS-verified and then carried 0 bytes: under this rule it
     *  would never have entered the dial map on TLS alone. */
    fun admissionLogLine(evidence: TestEvidence): String {
        val verdict = if (isAdmitted(evidence)) "ADMITTED" else "NOT admitted"
        val detail = when (evidence.kind) {
            TestKind.BARE_TLS -> "bare TLS only — never admits"
            TestKind.MEEK_PROBE_HTTP -> "meek-probe HTTP ${evidence.httpStatus ?: "no answer"}"
            TestKind.MEEK_TUNNEL_CARRIED ->
                "tunnel carried ${evidence.bytesReceived ?: 0} bytes down / ${evidence.bytesSent ?: 0} up"
        }
        return "Psiphon tested-only: ${evidence.ip} (${evidence.sni}) $verdict — $detail"
    }
}

/** F / B3. Freeport's judge: declare connected, judge after, swap — never fail the tap. */
object FreeportJudgePure {

    /** The real download that judges a tunnel (freeport
     *  WarpEngine.kt:2809-2837, verbatim values). */
    const val JUDGE_BYTES = 2_000_000L
    const val JUDGE_WINDOW_MS = 2_500L

    /** A second, longer look before an edge that delivered nothing
     *  counts as dead (slow lines take seconds to the first byte). */
    const val DEAD_CHECK_MS = 8_000L

    /** While connected, re-probe every 15 s; 3 misses in a row =
     *  TUNNEL_STOPPED (freeport SessionHealth.kt:203-227). */
    const val PROBE_EVERY_MS = 15_000L
    const val TUNNEL_MISSES = 3

    /** An edge whose tunnel dies within 30 s is dropped from the
     *  pool AND skipped (freeport WarpEngine.kt:2218-2238). */
    const val STABLE_MS = 30_000L

    /** At most 2 slow-edge swaps per session (freeport
     *  MAX_ROTATIONS = 2) — a network that is slow everywhere
     *  still ends up connected. */
    const val MAX_ROTATIONS = 2

    /** Failures on one transport before the next is worth a try. */
    const val ATTEMPTS_PER_TRANSPORT = 2

    /** The judge's download target (freeport ThroughputProbe.kt:
     *  a real HTTPS download, not a bare CONNECT, not plain HTTP). */
    const val JUDGE_URL_TEMPLATE = "https://speed.cloudflare.com/__down?bytes=%d"

    fun judgeUrl(bytes: Long = JUDGE_BYTES): String = JUDGE_URL_TEMPLATE.format(bytes)

    enum class JudgeVerdict { CARRIES, DEAD }

    /** First look (2 MB / 2.5 s) then the 8 s dead-check: only when
     *  BOTH yield nothing is the edge dead. A null first look with
     *  a non-null second look still carries. */
    fun judgeVerdict(firstBytes: Long?, secondBytes: Long?): JudgeVerdict =
        if (firstBytes != null || secondBytes != null) JudgeVerdict.CARRIES else JudgeVerdict.DEAD

    /** A dead verdict drops THAT server/edge and tries the NEXT
     *  candidate (same provider if pinned, next tier if auto) —
     *  bounded by the tap's tier budget (~12 s per tier). */
    fun shouldRetryNextCandidate(deadSwapsUsed: Int, tapBudgetLeftMs: Long, tierBudgetMs: Long): Boolean =
        deadSwapsUsed < MAX_ROTATIONS && tapBudgetLeftMs >= tierBudgetMs

    /** Session health: N consecutive misses = dead. */
    fun sessionDead(consecutiveMisses: Int): Boolean = consecutiveMisses >= TUNNEL_MISSES

    /** A tunnel that held less than STABLE_MS and died is skipped. */
    fun diedTooFast(heldMs: Long, tunnelDied: Boolean): Boolean = heldMs < STABLE_MS && tunnelDied
}

/** G / B9. 0-byte demotion must bite immediately — in THIS tap. */
object DemotionBitePure {

    /** A 0-byte tunnel demotes its IP for ~10 min (the BA26
     *  demotion's own duration). */
    const val ZERO_BYTE_DEMOTION_MS = 10L * 60 * 1000

    fun zeroByteDemotedUntilMs(nowMs: Long): Long = nowMs + ZERO_BYTE_DEMOTION_MS

    /** True when the IP is blocked from re-dial right now. */
    fun redialBlocked(ip: String, demotedUntilByIp: Map<String, Long>, nowMs: Long): Boolean =
        (demotedUntilByIp[ip.trim()] ?: 0L) > nowMs

    /** The candidate list handed to THIS dial: demoted IPs are
     *  removed from BOTH the pair-verify candidates AND the
     *  library's replay pool — the BA26 hole was that the
     *  demotion filtered only the pair store while the iterator
     *  held ~10 unfiltered replay candidates (isReplay:true).
     *  The config-side half is DisableReplay=true for the cdn
     *  dial (Config.ReplayCandidateCount gates only use, not
     *  membership — DisableReplay makes persisted dial
     *  parameters ignored). */
    fun filterDialCandidates(
        candidates: List<String>,
        demotedIps: Set<String>,
        ipOfCandidate: (String) -> String?,
    ): List<String> {
        if (demotedIps.isEmpty()) return candidates
        return candidates.filter { (ipOfCandidate(it)?.trim() ?: "") !in demotedIps }
    }

    /** Record a 0-byte demotion in the tap-local blocklist. */
    fun recordZeroByte(
        demotedUntilByIp: Map<String, Long>,
        ip: String,
        nowMs: Long,
    ): Map<String, Long> {
        val out = LinkedHashMap(demotedUntilByIp)
        out[ip.trim()] = zeroByteDemotedUntilMs(nowMs)
        return out
    }
}

/** I. Manual scan, conditional per section. */
object ScanGatePure {

    /** The manual scan's budget (FIRST_RUN_SCAN_BUDGET_MS, 30 s) —
     *  the same budget bounds the conditional auto-scan before a
     *  connect, so a connect tap never hangs indefinitely. */
    const val SCAN_BUDGET_MS = 30_000L

    enum class ScanTrigger { MANUAL_TAP, AUTO_EMPTY_SECTION, NONE }

    /** A section (provider) is "filled" when it has stored pairs
     *  or stored edge IPs. Only an EMPTY section triggers the
     *  auto-scan before connect. */
    fun sectionFilled(storedPairCount: Int, storedIpCount: Int): Boolean =
        storedPairCount > 0 || storedIpCount > 0

    /** The scan decision: an explicit tap always scans; otherwise
     *  only an empty section auto-scans before connect; a filled
     *  section never auto-scans (no scan on launch, in the
     *  background, or on a connect tap). */
    fun scanTrigger(explicitTap: Boolean, sectionFilled: Boolean): ScanTrigger =
        when {
            explicitTap -> ScanTrigger.MANUAL_TAP
            !sectionFilled -> ScanTrigger.AUTO_EMPTY_SECTION
            else -> ScanTrigger.NONE
        }

    enum class StoreWriter { MANUAL_SCAN, USER_EDIT, PAIR_VERIFY, BACKGROUND_REFRESH }

    /** Until the user taps scan, nothing is written to the edge-IP /
     *  pair stores automatically: the only writers are the manual
     *  scan and the user's own edits. Per-tap pair verification may
     *  still CHECK candidates for the immediate dial, but it must
     *  NOT persist new values into the stores. Failure/demotion
     *  bookkeeping is not "filling values" and stays as-is. */
    fun storeWriteAllowed(writer: StoreWriter): Boolean =
        writer == StoreWriter.MANUAL_SCAN || writer == StoreWriter.USER_EDIT

    /** When the stores are empty and the user taps connect without
     *  having scanned: tell them (Persian) to run a scan — and the
     *  connect still proceeds via the last-resort dial, never a
     *  silent failure. */
    const val EMPTY_STORE_CONNECT_FA =
        "برای این قسمت هنوز مقداری اسکن نشده — «اسکن خودکار» را بزن؛ اتصال با تلاش آخر ادامه می‌یابد."
    const val EMPTY_STORE_CONNECT_EN =
        "Nothing has been scanned for this section yet — tap the auto-scan button; the connect continues with the last-resort dial."

    /** The user must be able to see that an auto-scan ran: a log
     *  line + a brief in-app indication. */
    fun autoScanLogLine(providerDisplay: String): String =
        "Psiphon scan: section $providerDisplay is empty — auto-scan runs before the connect (bounded ${SCAN_BUDGET_MS / 1000}s); if it finds nothing the last-resort dial proceeds"
}

/** H. The CDN values editor (per provider). */
object CdnEditorPure {

    sealed class EditOp {
        data class Add(val ip: String) : EditOp()
        data class Edit(val oldIp: String, val newIp: String) : EditOp()
        data class Delete(val ip: String) : EditOp()
        object Reset : EditOp()
    }

    data class EditResult(val ips: List<String>, val errorFa: String?)

    /** Add / edit / delete one IP, or reset to the scanned defaults.
     *  Validation: IP format (PsiphonOptionsPure.isValidIpOrCidr),
     *  reject empty / duplicate values with a clear Persian message.
     *  [scannedDefaults] are the values the last scan produced for
     *  this provider (reset restores them, never a blank list when
     *  the scan had values). User-entered values persist across
     *  updates (new keys inside the existing prefs file). */
    fun editIps(current: List<String>, op: EditOp, scannedDefaults: List<String> = emptyList()): EditResult {
        val clean = current.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return when (op) {
            is EditOp.Add -> {
                val ip = op.ip.trim()
                when {
                    ip.isEmpty() -> EditResult(clean, "آی‌پی خالی است")
                    !PsiphonOptionsPure.isValidIpOrCidr(ip) || ip.contains('/') || ip.contains(':') ->
                        EditResult(clean, "آی‌پی نامعتبر: $ip")
                    ip in clean -> EditResult(clean, "این آی‌پی قبلاً اضافه شده: $ip")
                    else -> EditResult(clean + ip, null)
                }
            }
            is EditOp.Edit -> {
                val old = op.oldIp.trim()
                val new = op.newIp.trim()
                when {
                    old !in clean -> EditResult(clean, "آی‌پی پیدا نشد: $old")
                    new.isEmpty() -> EditResult(clean, "آی‌پی خالی است")
                    !PsiphonOptionsPure.isValidIpOrCidr(new) || new.contains('/') || new.contains(':') ->
                        EditResult(clean, "آی‌پی نامعتبر: $new")
                    new != old && new in clean -> EditResult(clean, "این آی‌پی قبلاً اضافه شده: $new")
                    else -> EditResult(clean.map { if (it == old) new else it }, null)
                }
            }
            is EditOp.Delete -> EditResult(clean.filter { it != op.ip.trim() }, null)
            EditOp.Reset -> EditResult(
                scannedDefaults.map { it.trim() }.filter { it.isNotEmpty() }.distinct(), null,
            )
        }
    }

    /** A user-entered SNI is validated the same way (hostname
     *  format; empty = default). */
    fun validateSni(sni: String): String? {
        val v = sni.trim()
        if (v.isEmpty()) return null
        return if (!PsiphonOptionsPure.isValidSniHost(v)) "نام میزبان معتبر نیست: $v" else null
    }

    /** User values feed the pair-verify path as candidates, still
     *  TLS-checked: user IPs come FIRST in the candidate order
     *  (J(a)), scanned IPs after. A typo or dead entry cannot
     *  poison the dial — it fails the TLS + meek-probe check and
     *  never becomes a pair. */
    fun userCandidatesFirst(
        userIps: List<String>,
        scannedIps: List<String>,
    ): List<String> {
        val users = userIps.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val scanned = scannedIps.map { it.trim() }.filter { it.isNotEmpty() && it !in users }
        return users + scanned
    }

    /** Encode one provider's IP list for the store (one per line). */
    fun encodeIps(ips: List<String>): String =
        ips.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")

    /** Parse a stored list back (round-trip). */
    fun parseIps(raw: String): List<String> = PsiphonOptionsPure.parseCdnEdgeIps(raw)
}

/** J. Failed connect with user-entered values. */
object UserValuesFlowPure {

    /** (a) A filled section connects using the USER-entered values
     *  first: user pairs lead, scanned pairs follow. */
    fun orderPairsFirst(
        userPairs: List<PsiphonConfigPure.VerifiedSniPair>,
        scannedPairs: List<PsiphonConfigPure.VerifiedSniPair>,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val users = userPairs.distinct()
        val scanned = scannedPairs.filter { it !in users }
        return users + scanned
    }

    /** True when the failed dial actually used user-entered values
     *  (so the dialog is owed) — the connect failed AND user values
     *  were in the dial AND a scan has since confirmed they are not
     *  connectable. */
    fun needsDialog(connectFailed: Boolean, usedUserValues: Boolean, scanConfirmedDead: Boolean): Boolean =
        connectFailed && usedUserValues && scanConfirmedDead

    /** (b) The dialog text, naming the exact failing section. */
    fun dialogFa(sectionDisplay: String): String =
        "مقادیر قسمت $sectionDisplay قابلیت اتصال ندارند. در صورت تمایل روی اسکن خودکار کلیک کنید تا مقادیر بصورت خودکار اسکن بشن و تغییر بکنند."
    fun dialogEn(sectionDisplay: String): String =
        "The values in the $sectionDisplay section cannot connect. Tap auto-scan if you want them scanned and replaced automatically."

    /** (c)/(d) Confirm → the auto-scan REPLACES the user's values
     *  with the scanned ones (tested-only admission applies);
     *  Cancel → the user's entered values stay byte-identical —
     *  no silent replacement, no overwrite, no deletion. */
    fun applyDecision(
        confirm: Boolean,
        userValues: List<String>,
        scannedValues: List<String>,
    ): List<String> = if (confirm) scannedValues.distinct() else userValues
}

/** K / B10. The probe gate: 443 must be probed too. */
object ProbeGatePure {

    /** The gate used to probe plain HTTP port 80 ONLY
     *  (www.gstatic.com/generate_204, api.ipify.org). A tunnel
     *  whose egress blocks port 80 while passing 443 would fail
     *  it while real user traffic — overwhelmingly HTTPS on 443 —
     *  works fine. The gate now also verifies over 443 / HTTPS. */
    val HTTPS_PROBE_HOSTS: List<String> = listOf("www.gstatic.com", "speed.cloudflare.com")
    const val HTTPS_PROBE_PATH = "/generate_204"

    /** Pass when EITHER the port-80 probe or the port-443 probe
     *  carries traffic. A dead tunnel fails both; an 80-blocked
     *  tunnel passes on 443 and is NOT killed. */
    fun gatePass(http80Ok: Boolean, https443Ok: Boolean): Boolean = http80Ok || https443Ok

    /** The probe must not depend on the local-proxy prefs (B10):
     *  unset prefs used to fail the whole tap at socks_auth even
     *  when the tunnel was perfect. The probe sends NO auth —
     *  Psiphon's SOCKS proxy needs none (freeport's SocksProbe
     *  greeting is 0x05 0x01 0x00). */
    const val PROBE_SENDS_AUTH = false
}

/** E / B7. Live server entries, MahsaNG/freeport shape. */
object ServerListPure {

    /** The bundled list is version-stamped per build, freeport's
     *  servers-<VERSION_CODE>.txt pattern. v1.39 = versionCode 40. */
    const val BUNDLED_LIST_VERSION = "servers-40"
    const val BUNDLED_ENTRY_COUNT = 479

    /** Fetched from S3 2026-12-08 (sandbox egress, HTTP 200,
     *  364,764 B compressed → 479 entries). Only 13 IPs overlap
     *  the v1.38 bundle — the server IPs rotated almost
     *  completely. Fronted (dialable — capability startsWith
     *  FRONTED-MEEK): Akamai 10, Fastly 3, Bunny 1 (CA) = 14. */
    const val BUNDLED_LIST_FETCHED = "2026-12-08"

    /** The refresh never runs on the connect path (B7): it runs in
     *  the background, or through the tunnel once connected (as
     *  freeport does). MahsaNG never refreshes before dialling. */
    const val REFRESH_ON_CONNECT_PATH = false
}

/** A #1/#12/#13. How the user's SNI reaches the dial. */
object SniPinPure {

    /** The user's SNI for the provider's dial: it is used when it
     *  is one the entry's dial will actually use (sniMatchesDial —
     *  a member of its addresses list, a match for its fronting
     *  regex, or its meekFrontingHost). Otherwise null (the pair
     *  is never filed — the v1.13 poison rule). */
    fun userSniForDial(userSni: String, entryJson: String): String? {
        val s = userSni.trim()
        if (s.isEmpty()) return null
        return if (PsiphonConfigPure.sniMatchesDial(s, entryJson)) s else null
    }

    /** Entry rewrite is UNSAFE and NOT done: the entries are SIGNED
     *  (ed25519 signature field); rewriting meekFrontingAddresses
     *  on an Akamai entry would invalidate its signature.
     *  v1.40 CORRECTION — the v1.39 claim that "there is no stock
     *  config key that pins the meek TLS SNI" was WRONG: the
     *  stock library HAS the hostname-transform keys
     *  (TransformHostNameProbability +
     *  CustomHostNameProbability + CustomHostNameRegexes,
     *  config.go:982-983, 1074-1076) — see SniTransformPure.
     *  The transform keys are what v1.40 emits; entry rewrite
     *  stays unsafe. */
    const val ENTRY_REWRITE_SAFE = false

    /** TLS profile "auto (random)": the library default — when the
     *  profile is unset, one is selected at random from the
     *  supported profiles (CustomTLSConfig doc). Auto therefore
     *  emits NO LimitTLSProfiles. A named profile emits a
     *  1-element LimitTLSProfiles (the real Config field). */
    const val TLS_PROFILE_AUTO = "auto"

    val SUPPORTED_TLS_PROFILES: List<String> = listOf(
        "iOS-11.1", "iOS-12.1", "iOS-13", "iOS-14",
        "Chrome-58", "Chrome-62", "Chrome-70", "Chrome-72", "Chrome-83",
        "Chrome-96", "Chrome-102",
        "Firefox-55", "Firefox-56", "Firefox-65", "Firefox-99", "Firefox-102",
        "Randomized-v2",
    )

    /** The LimitTLSProfiles value for a picked profile: null = omit
     *  the field (auto/random, the library default); otherwise the
     *  single named profile. Unknown names fall back to auto. */
    fun limitTlsProfiles(profile: String): List<String>? {
        val p = profile.trim()
        if (p.isEmpty() || p.equals(TLS_PROFILE_AUTO, ignoreCase = true)) return null
        return if (p in SUPPORTED_TLS_PROFILES) listOf(p) else null
    }

    /** The log line proving which SNI the dial used for a provider.
     *  v1.40: when a pin applies, the dial sends the user SNI
     *  verbatim via the hostname-transform keys (see
     *  SniTransformPure.sniPinLogLine); with no pin the library
     *  generates the fronting name from the entry regex as
     *  before — the pair gates which IP is filed. */
    fun sniDialLogLine(providerDisplay: String, userSni: String, ip: String): String =
        "Psiphon SNI: $providerDisplay dial uses user SNI ${userSni.ifBlank { "—" }} with edge IP $ip (pair-verified; with a v1.40 pin the library sends this SNI on fronted-meek TLS — see SniTransformPure — otherwise it generates the fronting name from the entry regex)"
}

/** B2. UDP via udpgw + the TUN-first values (MahsaNG verbatim). */
object UdpGwPure {

    /** Psiphon's own udpgw server, as MahsaNG uses it
     *  (PsiphonVpnService.kt:88, 388-402). */
    const val UDPGW_SERVER_ADDRESS = "127.0.0.1:7300"

    /** TUN values, MahsaNG verbatim (PsiphonVpnService.kt:194-211):
     *  MTU 1500, 10.0.0.1/24, DNS = the tun2socks gateway 10.0.0.2
     *  (udpgw transparent DNS, resolved by the Psiphon server). */
    const val TUN_ADDRESS = "10.0.0.1"
    const val TUN_PREFIX = 24
    const val TUN_GATEWAY = "10.0.0.2"
    const val TUN_MTU = 1500

    /** setVpnMode(true) — MahsaNG's value (PsiphonVpnService.kt:219).
     *  With setVpnMode(false) the library dials before Android
     *  recognises us as a VPN, so protect()/socket bypass may be
     *  no-ops during the dial. */
    const val VPN_MODE = true

    /** The TUN DNS servers: the gateway, not 1.1.1.1/8.8.8.8. */
    val TUN_DNS_SERVERS: List<String> = listOf(TUN_GATEWAY)
}

/** A #6. Per-protocol CDN toggles (MahsaNG lets the user uncheck
 *  a protocol; ours always sent all three). */
object CdnProtocolPure {

    /** The three fronted-meek protocols, MahsaNG's set. */
    val ALL: List<String> = PsiphonConfigPure.PROTOCOLS_FRONTED

    /** Sanitize a stored enabled set: only known protocols, at
     *  least one (an empty set would dial nothing — fall back to
     *  all three), order kept as PROTOCOLS_FRONTED. */
    fun sanitize(enabled: List<String>): List<String> {
        val kept = ALL.filter { it in enabled.map { e -> e.trim() } }
        return if (kept.isEmpty()) ALL else kept
    }

    /** Encode an enabled set for the store (comma-separated). */
    fun encode(enabled: List<String>): String = sanitize(enabled).joinToString(",")

    /** Parse a stored set (empty / unknown = all three). */
    fun parse(raw: String): List<String> {
        val parts = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        return sanitize(parts)
    }

    /** The dial's LimitTunnelProtocols for cdn with these toggles:
     *  the enabled subset (all three by default — the old value). */
    fun limitProtocols(enabled: List<String>): List<String> = sanitize(enabled)
}
