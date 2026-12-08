package com.renamer

import android.content.Context
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.Proxy
import java.net.URL
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * v1.11 PSIPHON AUTO-SCANNER — Android side.
 *
 * TWO JOBS (user order 2026-12-05 ~14:42: the Psiphon settings must
 * AUTOMATICALLY discover and fill SNI meek, Akamai SNI, Fastly SNI,
 * CdnEdgeVips and 10 clean IPs, so the user never hunts them manually):
 *
 *  1. [preResolveFrontingHosts] — the dial-time DNS independence the
 *     3bFt log demands. The TUN worker wires ONE call to it in
 *     [PsiphonConnect.connect] right before startService(...): BEFORE
 *     any TUN exists, the configured fronting hostnames are resolved
 *     over the plain network (direct DNS to 1.1.1.1 / 8.8.8.8, never
 *     the system resolver, so the answer cannot depend on in-TUN
 *     DNS) and the verified IPs are written into the options, so the
 *     next config build feeds them to the dial as preresolved CIDRs
 *     (the corrected [PsiphonAutoScannerPure.configCidrs] shape).
 *     The WARP leg is SOCKS-only (no TUN), so plain sockets here are
 *     direct on this app's own paths; if direct DNS answers nothing,
 *     the system resolver is the fallback — still pre-TUN by the
 *     contract call site, never after the TUN goes up.
 *  2. [scanAndFill] — the full auto-scan (settings page, on demand +
 *     once automatically on first open): discovers candidates from
 *     the CDN range pools + the configured values + the fronting
 *     hostnames' own addresses, verifies each with a REAL TLS
 *     handshake ([PsiphonAutoScannerPure.tlsVerify]), keeps the
 *     fastest verified first (exactly 10 clean IPs), verifies each
 *     SNI hostname the same way, and writes ONLY verified values
 *     into the five settings fields. A failed scan writes nothing
 *     and says so — the previous values stay untouched.
 *
 * No fake verification anywhere: TCP-only answers never count, and
 * nothing unverified is ever written to the settings.
 */
object PsiphonAutoScanner {

    private val scanExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "psiphon-auto-scanner").apply { isDaemon = true }
        }
    private val scanning = AtomicBoolean(false)

    fun isScanning(): Boolean = scanning.get()

    /**
     * v1.24 (Bug 2) — the quick test's OWN executor + guard:
     * it NEVER touches [scanning], is never blocked by it and
     * never blocks it. The full scan (223 candidates, ~54 s
     * on NQ67) used to own the scanner nearly always, and
     * every connect's pair-verify was skipped while it ran —
     * so the scanner fields only ever filled at the END of a
     * long scan, and a tap during one did nothing at all.
     * The quick test verifies STORED IPs only (≤ 40, 10 s
     * budget) on its own thread, streaming each verified IP
     * into the stores as it arrives.
     */
    private val quickTestExecutor: ExecutorService =
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "psiphon-quick-test").apply { isDaemon = true }
        }
    private val quickTesting = AtomicBoolean(false)

    fun isQuickTesting(): Boolean = quickTesting.get()

    /**
     * v1.29 (item 4) — the Scanner section runs ONLY while no VPN
     * is active (this app's or any other app's), so its values
     * measure the plain network. A scan started from the Scanner
     * section passes guardVpn = true: it is refused at once while a
     * VPN is up, and a watcher aborts it the moment one comes up
     * (nothing measured after that point is written).
     */
    @Volatile var vpnAbort: Boolean = false
        private set
    private val vpnWatcherRunning = AtomicBoolean(false)

    /** True when the current guarded scan was aborted by a VPN. */
    private fun abortedByVpn(): Boolean = vpnAbort

    private fun startVpnWatcher(appCtx: Context) {
        vpnAbort = false
        if (!vpnWatcherRunning.compareAndSet(false, true)) return
        Thread({
            try {
                // Let the scan flags settle (the guarded entry sets them right after).
                try { Thread.sleep(300) } catch (_: InterruptedException) {}
                while (scanning.get() || quickTesting.get()) {
                    if (!vpnAbort && VpnDetect.isAnyVpnActive(appCtx)) {
                        vpnAbort = true
                        try {
                            AppLog.append(appCtx, "psiphon",
                                "اسکن متوقف شد: یک VPN روشن شد — نتایج این اسکن ذخیره نمی‌شود.",
                                "Scan aborted: a VPN came up — this scan's results are not saved.")
                        } catch (_: Exception) {}
                    }
                    try { Thread.sleep(VpnScanGatePure.WATCH_INTERVAL_MS) } catch (_: InterruptedException) { break }
                }
            } finally {
                vpnAbort = false
                vpnWatcherRunning.set(false)
            }
        }, "scan-vpn-watcher").apply { isDaemon = true }.start()
    }

    private fun vpnRefusedReport(appCtx: Context, quick: Boolean): ScanReport {
        try {
            AppLog.append(appCtx, "psiphon",
                "اسکن اجرا نشد: یک VPN روشن است — اسکن فقط وقتی هیچ VPNی روشن نیست اجرا می‌شود.",
                "Scan refused: a VPN is on — scans run only while no VPN is active.")
        } catch (_: Exception) {}
        return ScanReport(verifiedAnything = false, error = VpnScanGatePure.ERROR_VPN_ON, quick = quick)
    }

    /**
     * v1.24 (Bug 2) — the ONE lock for every pair-store /
     * edge-list read-merge-write: [verifyDialPairs],
     * [runScan], [runProviderScan] and [quickTest] all merge
     * under it, so a connect's pair-verify can no longer
     * interleave with a scan's merge (the v1.19 BUG-21
     * clobber, now extended to the pair store). Plain set()
     * pref writes need no lock. [preResolveFrontingHosts]
     * keeps its scanning guard — untouched.
     */
    private val storeLock = Any()

    /** The scan's outcome for the settings UI (counts + top values, no secrets). */
    data class ScanReport(
        val verifiedAnything: Boolean,
        val alreadyRunning: Boolean = false,
        val cleanCount: Int = 0,
        val edgeCount: Int = 0,
        val meekSni: String? = null,
        val akamaiSni: String? = null,
        val fastlySni: String? = null,
        val topCleanIps: List<String> = emptyList(),
        val error: String? = null,
        /** v1.24 (Bug 2) — true when this report is the quick
         *  test's (the settings status text branches on it:
         *  "تست سریع شد: N آی‌پی تأیید شد" vs the full-scan
         *  text). */
        val quick: Boolean = false,
    )

    /**
     * CONTRACT (the TUN worker wires this call in PsiphonConnect.
     * connect() right before startService(...)): BEFORE any TUN
     * exists, resolve the configured fronting hostnames over the
     * plain network and write the verified IPs into the options so
     * the next config build feeds them to the dial as preresolved
     * CIDRs. Returns hostname -> resolved IPs (empty list = the host
     * did not resolve). Logs every hostname -> IPs (or failure).
     * Never throws; bounded by PRE_RESOLVE_BUDGET_MS.
     */
    /** v1.19 (audit BUG-47): the scan-result freshness clock.
     *  A scan list older than this is stale — the connect line
     *  logs it and a re-scan is due (the network may have
     *  changed). The pre-resolve has its own shorter TTL (below). */
    const val SCAN_STALE_MS = 24L * 60 * 60 * 1000
    /** v1.19 (audit BUG-41/S-10): the pre-resolve is skipped
     *  when a fresh one ran within this window. */
    const val PRERESOLVE_FRESH_MS = 60L * 60 * 1000

    /** True when a pre-resolve ran within the last hour (the
     *  connect path then skips re-running it — BUG-41). */
    fun preresolveFresh(ctx: Context): Boolean {
        return try {
            val at = ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .getLong("psiphon_preresolve_at_ms", 0L)
            at > 0L && System.currentTimeMillis() - at < PRERESOLVE_FRESH_MS
        } catch (_: Exception) { false }
    }

    /** v1.25 (item 3) — the network key stamped alongside the
     *  pairs. Written by [stampPreresolve] (never alone): the key
     *  of the network the pairs were verified ON. A key stamped
     *  on "mci" must not satisfy the skip path on "wifi"
     *  (jQx8: stale mobile-verified pairs were reused after the
     *  mci->wifi change). A missing key (a pre-v1.25 stamp)
     *  does NOT match — the next connect re-verifies once. */
    private const val PREF_PRERESOLVE_NETWORK_KEY = "psiphon_preresolve_network_key"

    private fun stampPreresolve(ctx: Context) {
        try {
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .edit().putLong("psiphon_preresolve_at_ms", System.currentTimeMillis()).apply()
        } catch (_: Exception) {}
        // v1.25 (item 3): the network key rides the same stamp.
        try {
            val key = NetworkProfile.currentKey(ctx)
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .edit().putString(PREF_PRERESOLVE_NETWORK_KEY, key).apply()
        } catch (_: Exception) {}
    }

    /** v1.25 (item 3) — true when the stamped network key is the
     *  current network's key. False when no key was ever stamped
     *  (pre-v1.25) or the network changed since the stamp. */
    fun preresolveNetworkMatches(ctx: Context): Boolean {
        return try {
            val stored = ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .getString(PREF_PRERESOLVE_NETWORK_KEY, null)?.trim().orEmpty()
            // v1.33: compared by network CLASS (the v1.31 rule). v1.32's
            // fine key ("wifi" → "wifi:as197207" once the ASN resolves —
            // per process, so the :psiphon side and the main side can
            // differ) orphaned every stamp written before the lookup.
            NetKeyMigratePure.sameNetworkClass(stored, NetworkProfile.currentKey(ctx))
        } catch (_: Exception) { false }
    }

    /** v1.25 (item 2d) — invalidate the preresolve stamp (and its
     *  network key) so the NEXT connect re-runs verifyDialPairs
     *  instead of trusting the cached set. Called only on a dial
     *  failure with the cached set (FAILURE (i)) — never on a
     *  cancel, never on success. */
    fun invalidatePreresolve(ctx: Context) {
        try {
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .edit()
                .putLong("psiphon_preresolve_at_ms", 0L)
                .remove(PREF_PRERESOLVE_NETWORK_KEY)
                .apply()
        } catch (_: Exception) {}
    }

    // ---------- v1.25 (item 4): the meek-failure store ----------
    //
    // File-backed (filesDir/psiphon_meek_failures.txt), NOT prefs:
    // the failures are recorded by the :psiphon service process
    // while the verify runs in the main process, and
    // SharedPreferences is not multi-process safe — a file read is
    // always fresh. Format is MeekDemotionPure's "ip=ts1,ts2;…".
    // A lost write between the two processes only delays a
    // demotion by one failure (threshold 3), never corrupts it.

    private const val MEEK_FAILURES_FILE = "psiphon_meek_failures.txt"
    private val meekFailuresLock = Any()

    /** Record one meek failure for [ip] (service hook). Never throws. */
    fun recordMeekFailure(ctx: Context, ip: String) {
        val clean = ip.trim()
        if (clean.isEmpty() || !PsiphonOptionsPure.isValidIpOrCidr(clean) ||
            clean.contains(':') || clean.contains('/')) return
        try {
            synchronized(meekFailuresLock) {
                val now = System.currentTimeMillis()
                val updated = MeekDemotionPure.recordFailure(readMeekFailuresLocked(ctx), clean, now)
                writeMeekFailuresLocked(ctx, updated)
            }
        } catch (_: Exception) {}
    }

    /** The decoded failure map (pruned to the live window by the caller). Never throws. */
    fun readMeekFailures(ctx: Context): Map<String, List<Long>> {
        return try {
            synchronized(meekFailuresLock) { readMeekFailuresLocked(ctx) }
        } catch (_: Exception) { emptyMap() }
    }

    /** The demoted set right now (IPs with >= 3 live failures). Never throws. */
    fun demotedMeekIps(ctx: Context, nowMs: Long = System.currentTimeMillis()): Set<String> {
        return try {
            MeekDemotionPure.demotedIps(readMeekFailures(ctx), nowMs)
        } catch (_: Exception) { emptySet() }
    }

    /** v1.25 (item 4) — the read-path demotion filter, applied
     *  where verified pairs ENTER a dial (PsiphonConnect's
     *  connect + switch paths — both builders then file the
     *  same filtered map, and preresolvedForDial stays exactly
     *  as v1.23 pinned it): a pair whose IP is demoted (>= 3
     *  meek failures in 24 h) is dropped — except the per-SNI
     *  floor (2 IPs), so the map can never be emptied by
     *  demotion alone. Pairs the scans wrote bypass
     *  verifyDialPairs' filter, so this is the choke point
     *  that guarantees a dial never files a demoted IP.
     *  v1.35 (item B): the pair-level demotion runs SECOND —
     *  a pair (IP, SNI) that produced connect-but-0-bytes, a
     *  meek 404 or a meek 500 is dropped for ~10 min (one
     *  strike, short window; per-SNI floor 1). Never throws;
     *  returns the input unchanged on any error. */
    fun filterDemotedPairs(
        ctx: Context,
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        return try {
            if (pairs.isEmpty()) return pairs
            val now = System.currentTimeMillis()
            var out = pairs
            val failures = readMeekFailures(ctx)
            if (failures.isNotEmpty()) {
                val groups = LinkedHashMap<String, MutableList<String>>()
                for (p in out) groups.getOrPut(p.sni) { ArrayList() } += p.ip
                val kept = MeekDemotionPure.keptIpsBySni(groups, failures, now)
                out = out.filter { p -> p.ip in (kept[p.sni] ?: emptySet()) }
            }
            val pairFailures = readPairFailures(ctx)
            if (pairFailures.isNotEmpty() && out.isNotEmpty()) {
                out = PairDemotionPure.filterPairs(out, pairFailures, now)
            }
            out
        } catch (_: Exception) { pairs }
    }

    // ---------- v1.35 (item B): the pair-failure store ----------
    //
    // Same multi-process reason as the v1.25 meek-failure file:
    // the :psiphon service records (a "failed to connect to"
    // line, or a connected tunnel that transferred 0 bytes) and
    // the main process reads at dial time; SharedPreferences is
    // not multi-process safe — a file read is always fresh.
    // Format is PairDemotionPure's "ip|sni=ts1,ts2;…".

    private const val PAIR_FAILURES_FILE = "psiphon_pair_failures.txt"
    private val pairFailuresLock = Any()

    /** Record one pair failure (service hook). Never throws. */
    fun recordPairFailure(ctx: Context, ip: String, sni: String) {
        val cleanIp = ip.trim()
        val cleanSni = sni.trim()
        if (cleanIp.isEmpty() || !PsiphonOptionsPure.isValidIpOrCidr(cleanIp) ||
            cleanIp.contains(':') || cleanIp.contains('/')) return
        if (cleanSni.isEmpty() || !PsiphonOptionsPure.isValidSniHost(cleanSni)) return
        try {
            synchronized(pairFailuresLock) {
                val now = System.currentTimeMillis()
                val updated = PairDemotionPure.recordFailure(readPairFailuresLocked(ctx), cleanIp, cleanSni, now)
                writePairFailuresLocked(ctx, updated)
            }
        } catch (_: Exception) {}
    }

    /** The decoded pair-failure map. Never throws. */
    fun readPairFailures(ctx: Context): Map<String, List<Long>> {
        return try {
            synchronized(pairFailuresLock) { readPairFailuresLocked(ctx) }
        } catch (_: Exception) { emptyMap() }
    }

    /** The demoted pair keys right now. Never throws. */
    fun demotedPairKeys(ctx: Context, nowMs: Long = System.currentTimeMillis()): Set<String> {
        return try {
            PairDemotionPure.demotedKeys(readPairFailures(ctx), nowMs)
        } catch (_: Exception) { emptySet() }
    }

    /** v1.36 (item C) — record one IP-level failure (the service
     *  hook for a connect-but-0-bytes tunnel): the IP itself is
     *  demoted for ~10 min, all its (IP, SNI) pairs. Same file +
     *  lock as the pair store ([PairDemotionPure.recordIpFailure],
     *  an "ip|*" entry). Never throws. */
    fun recordIpFailure(ctx: Context, ip: String) {
        val cleanIp = ip.trim()
        if (cleanIp.isEmpty() || !PsiphonOptionsPure.isValidIpOrCidr(cleanIp) ||
            cleanIp.contains(':') || cleanIp.contains('/')) return
        try {
            synchronized(pairFailuresLock) {
                val now = System.currentTimeMillis()
                val updated = PairDemotionPure.recordIpFailure(readPairFailuresLocked(ctx), cleanIp, now)
                writePairFailuresLocked(ctx, updated)
            }
        } catch (_: Exception) {}
    }

    /** v1.36 (item C) — the IP-demoted set right now (an IP that
     *  failed meek under 2+ SNIs, or a connect-but-0-bytes
     *  tunnel). Never throws. */
    fun demotedIps(ctx: Context, nowMs: Long = System.currentTimeMillis()): Set<String> {
        return try {
            PairDemotionPure.demotedIps(readPairFailures(ctx), nowMs)
        } catch (_: Exception) { emptySet() }
    }

    /**
     * v1.39 (J) — re-check ONLY the user's entered pairs for a
     * provider, after a failed connect that used them: each user
     * (IP, SNI) pair gets the same tested-only check (TLS +
     * meek-probe). Returns true when ANY user pair still verifies
     * (the values may still work — no dialog), false when NONE
     * does (the values are confirmed not connectable — the
     * caller owes the user the J dialog). Bounded (10 s), never
     * throws. The scan never writes the user store — a Confirm
     * replaces it explicitly, a Cancel leaves it byte-identical.
     */
    fun reverifyUserPairs(
        ctx: Context,
        provider: String,
        userPairs: List<PsiphonConfigPure.VerifiedSniPair>,
        log: (String) -> Unit,
    ): Boolean {
        if (userPairs.isEmpty()) return true
        val providerId = try { PsiphonConfigPure.frontingProviderIdFor(provider) } catch (_: Exception) { null }
            ?: return true
        val tokens = try { PsiphonAutoScannerPure.certTokensForFrontingProviderId(providerId) } catch (_: Exception) { emptyList() }
        if (tokens.isEmpty()) return true
        val candidates = userPairs.map {
            PsiphonAutoScannerPure.ScanCandidate(it.ip, provider, it.sni, tokens.first(), tokens)
        }
        val verified = try {
            PsiphonAutoScannerPure.verifyCandidates(
                candidates,
                { c -> testedVerify(c.ip, c.sni, c.certTokens, log) },
                budgetMs = 10_000L,
                isCancelled = { SimpleConnect.cancelled },
            )
        } catch (_: Exception) { emptyList() }
        log("Psiphon user values: re-checked ${userPairs.size} user pair(s) for ${PsiphonMethodsPure.providerDisplayName(provider)} — ${verified.size} still verify")
        return verified.isNotEmpty()
    }

    /** v1.36 (item C) — drop verify candidates the pair demotion
     *  already condemns: a pair (IP, SNI) with a live failure, or
     *  ANY pair of an IP-demoted IP. The per-SNI floor
     *  ([PairDemotionPure.filterPairs]) never re-admits an
     *  IP-demoted pair — the v1.35 verify set kept the dead
     *  2.21.20.147 alive through the meek-failure floor (log K7wS:
     *  "9 demoted candidates held back, floor 2 per SNI kept").
     *  Never throws; returns the input unchanged on any error. */
    private fun dropDemotedCandidates(
        ctx: Context,
        candidates: List<PsiphonAutoScannerPure.ScanCandidate>,
    ): List<PsiphonAutoScannerPure.ScanCandidate> {
        return try {
            if (candidates.isEmpty()) return candidates
            val failures = readPairFailures(ctx)
            if (failures.isEmpty()) return candidates
            val now = System.currentTimeMillis()
            val pairs = candidates.map { PsiphonConfigPure.VerifiedSniPair(it.ip, it.sni) }
            val kept = PairDemotionPure.filterPairs(pairs, failures, now)
            val keptKeys = kept.map { "${it.ip}|${it.sni}" }.toSet()
            candidates.filter { "${it.ip}|${it.sni}" in keptKeys }
        } catch (_: Exception) { candidates }
    }

    private fun readPairFailuresLocked(ctx: Context): Map<String, List<Long>> {
        return try {
            val f = java.io.File(ctx.filesDir, PAIR_FAILURES_FILE)
            if (!f.exists()) emptyMap()
            else PairDemotionPure.decodeFailures(f.readText())
        } catch (_: Exception) { emptyMap() }
    }

    private fun writePairFailuresLocked(ctx: Context, failures: Map<String, List<Long>>) {
        try {
            val pruned = PairDemotionPure.prunedFailures(failures, System.currentTimeMillis())
            val f = java.io.File(ctx.filesDir, PAIR_FAILURES_FILE)
            if (pruned.isEmpty()) {
                if (f.exists()) f.delete()
            } else {
                f.writeText(PairDemotionPure.encodeFailures(pruned))
            }
        } catch (_: Exception) {}
    }

    private fun readMeekFailuresLocked(ctx: Context): Map<String, List<Long>> {
        return try {
            val f = java.io.File(ctx.filesDir, MEEK_FAILURES_FILE)
            if (!f.exists()) emptyMap()
            else MeekDemotionPure.decodeFailures(f.readText())
        } catch (_: Exception) { emptyMap() }
    }

    private fun writeMeekFailuresLocked(ctx: Context, failures: Map<String, List<Long>>) {
        try {
            val pruned = MeekDemotionPure.prunedFailures(failures, System.currentTimeMillis())
            val f = java.io.File(ctx.filesDir, MEEK_FAILURES_FILE)
            if (pruned.isEmpty()) {
                if (f.exists()) f.delete()
            } else {
                f.writeText(MeekDemotionPure.encodeFailures(pruned))
            }
        } catch (_: Exception) {}
    }

    /** The age of the latest scan's stored lists (null when no
     *  scan ever stored one). */
    fun scanAgeMs(ctx: Context): Long? {
        return try {
            val at = ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .getLong("psiphon_scan_at_ms", 0L)
            if (at <= 0L) null else maxOf(0L, System.currentTimeMillis() - at)
        } catch (_: Exception) { null }
    }

    fun stampScan(ctx: Context) {
        try {
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .edit().putLong("psiphon_scan_at_ms", System.currentTimeMillis()).apply()
        } catch (_: Exception) {}
    }

    fun preResolveFrontingHosts(
        ctx: Context,
        log: (String) -> Unit,
        writeMerged: Boolean = true,
        // v1.25 (item 7) — the scan's OWN call. runScan /
        // runProviderScan run with scanning=true (they set it
        // before submitting), so the guard below used to make
        // their pre-resolve ALWAYS return empty ("skipped — a
        // scan is already running") and no full/provider scan
        // ever resolved fronting hostnames into its candidate
        // pool. The guard exists so a CONNECT's pre-resolve
        // cannot clobber a scan's fresh list (BUG-21) — the
        // scan's own call IS the scan, so it is exempt. An
        // outside caller (a connect) still passes false and
        // is still skipped while a scan runs.
        bypassScanGuard: Boolean = false,
    ): Map<String, List<String>> {
        val appCtx = ctx.applicationContext
        try { refreshDohNetKey(appCtx) } catch (_: Exception) {}
        // v1.19 (audit BUG-21): the pre-resolve is serialised on
        // the same `scanning` guard as scanAndFillSync/scanCdnProvider
        // — a connect's pre-resolve used to clobber a scan's fresh
        // verified list with an unguarded read-modify-write, and it
        // wrote DNS-only, never-TLS-verified IPs into the verified
        // store. While a scan runs, the pre-resolve is skipped.
        if (scanning.get() && !bypassScanGuard) {
            try { log("Psiphon pre-resolve: skipped — a scan is already running (its fresh list wins)") } catch (_: Exception) {}
            return emptyMap()
        }
        // v1.19 (audit BUG-06b): a cancel tap during the submit
        // loop stops the pre-resolve at once.
        if (SimpleConnect.cancelled) return emptyMap()
        val result = Collections.synchronizedMap(LinkedHashMap<String, List<String>>())
        val hosts = try {
            PsiphonAutoScannerPure.frontingHostnames(
                PsiphonOptions.meekSni(appCtx),
                PsiphonOptions.akamaiSni(appCtx),
                PsiphonOptions.fastlySni(appCtx),
                bunnySni = PsiphonOptions.bunnySni(appCtx),
            )
        } catch (_: Exception) {
            emptyList()
        }
        if (hosts.isEmpty()) return emptyMap()
        val deadline = System.currentTimeMillis() + PRE_RESOLVE_BUDGET_MS
        val pool: ExecutorService = Executors.newFixedThreadPool(8)
        try {
            for (host in hosts) {
                if (SimpleConnect.cancelled) break
                if (System.currentTimeMillis() >= deadline) {
                    result[host] = emptyList()
                    continue
                }
                pool.submit {
                    // v1.37 (item D): the log rides along, so the
                    // next device log shows every DoH attempt and
                    // names the resolver for each answer (log mKXh
                    // had ZERO DoH lines — the pre-resolve's real
                    // Akamai IPs could have come from DoH or from
                    // direct DNS, and nothing said which).
                    val ips = resolveOneHost(host, log)
                    result[host] = ips
                    try {
                        if (ips.isNotEmpty()) log("Psiphon pre-resolve: $host -> ${ips.joinToString(", ")}")
                        else log("Psiphon pre-resolve: $host -> no answer (direct DNS + system fallback)")
                    } catch (_: Exception) {
                    }
                }
            }
            pool.shutdown()
            try {
                pool.awaitTermination(
                    maxOf(1L, deadline - System.currentTimeMillis()),
                    TimeUnit.MILLISECONDS,
                )
            } catch (_: Exception) {
            }
        } finally {
            pool.shutdownNow()
        }
        if (SimpleConnect.cancelled) return emptyMap()
        val all = result.values.flatten().distinct()
            .filter { PsiphonOptionsPure.isValidIpOrCidr(it) }
        // v1.19 (audit BUG-42): a provider-scoped scan passes
        // writeMerged=false — it returns the map only and never
        // touches the merged store.
        // v1.26 (CDN-edge bug, rdbx + audit BUG-21 note): the
        // DNS answers are NO LONGER written into the merged
        // "CDN Edge IPs" store. They are live-DNS, never
        // TLS-verified, and they turned the edge list into
        // Akamai/Fastly DNS results ("32 edge IPs written to CDN
        // Edge IPs (total 64)") — so a "CDN edge IPs" pick dialled
        // Akamai's DNS answers. Only scanner-verified IPs enter
        // the store now; the resolved map is still RETURNED to
        // the callers (the scans add it to their candidate pool
        // and verify it there). The freshness stamp is kept.
        if (all.isNotEmpty() && writeMerged) {
            try {
                stampPreresolve(appCtx)
                log("Psiphon pre-resolve: ${all.size} IPs resolved — kept as scan candidates only " +
                    "(NOT written to CDN Edge IPs: DNS answers are unverified)")
            } catch (_: Exception) {
            }
        } else if (all.isEmpty()) {
            log("Psiphon pre-resolve: no fronting hostname resolved — preresolved CIDRs unchanged")
        }
        // Preserve the requested order (LinkedHashMap, filled in submit order).
        val ordered = LinkedHashMap<String, List<String>>()
        for (host in hosts) ordered[host] = result[host] ?: emptyList()
        return ordered
    }

    /**
     * v1.35 — the SNIs each candidate entry's dial will use, by
     * provider, with the cert tokens per provider. Extracted
     * verbatim from [verifyDialPairs] so the live-DNS top-up
     * ([topUpLiveDnsPairs]) resolves exactly the same SNIs the
     * full verify would. Entries with meekFrontingDisableSNI
     * (the Cloudflare entry — literal-IP addresses) have no SNI
     * to verify with and are skipped.
     */
    private fun dialSnis(
        entries: List<String>,
        appCtx: Context,
    ): Pair<LinkedHashMap<String, LinkedHashSet<String>>, LinkedHashMap<String, List<String>>> {
        val snisByProvider = LinkedHashMap<String, LinkedHashSet<String>>()
        val tokensByProvider = LinkedHashMap<String, List<String>>()
        var akamaiSnisAdded = false
        for (line in entries) {
            val json = try { PsiphonConfigPure.decodeServerEntry(line) } catch (_: Exception) { null } ?: continue
            val providerId = PsiphonConfigPure.frontingProviderIdOfEntryJson(json) ?: continue
            if (PsiphonConfigPure.meekFrontingDisableSniOfEntryJson(json)) continue
            val provider = PsiphonAutoScannerPure.providerNameForFrontingProviderId(providerId) ?: continue
            val tokens = PsiphonAutoScannerPure.certTokensForFrontingProviderId(providerId)
            if (tokens.isEmpty()) continue
            tokensByProvider[provider] = tokens
            val snis = snisByProvider.getOrPut(provider) { LinkedHashSet() }
            val addresses = PsiphonConfigPure.meekFrontingAddressesOfEntryJson(json)
            if (addresses.isNotEmpty()) {
                snis += addresses
                continue
            }
            val regex = PsiphonConfigPure.meekFrontingRegexOfEntryJson(json)
            if (regex != null) {
                // Akamai: the dial generates a name matching
                // the regex — the stored provider SNI (itself
                // a verified generated name) when it matches,
                // else fresh generated names.
                val stored = when (provider) {
                    PsiphonMethodsPure.CDN_AKAMAI -> try { PsiphonOptions.akamaiSni(appCtx) } catch (_: Exception) { "" }
                    PsiphonMethodsPure.CDN_FASTLY -> try { PsiphonOptions.fastlySni(appCtx) } catch (_: Exception) { "" }
                    PsiphonMethodsPure.CDN_BUNNY -> try { PsiphonOptions.bunnySni(appCtx) } catch (_: Exception) { "" }
                    else -> ""
                }.trim()
                val storedMatches = stored.isNotEmpty() &&
                    try { Regex(regex).matches(stored) } catch (_: Exception) { false }
                if (provider == PsiphonMethodsPure.CDN_AKAMAI) {
                    // v1.42 (sC3C): Akamai verifies the stored SNI (any
                    // valid host — the pin no longer needs a regex
                    // match), the well-known Akamai names
                    // (a248.e.akamai.net, a.akamaized.net) and two
                    // generated a*.akamai.net names — ONCE per verify
                    // (v1.41 drew 2 fresh random names per entry, ~20
                    // SNIs, none ever reused by the dial). The dial
                    // then pins the best verified one (AkamaiSniPure).
                    if (!akamaiSnisAdded) {
                        snis += AkamaiSniPure.verifySnis(stored,
                            PsiphonAutoScannerPure.akamaiFrontingNames(AkamaiSniPure.GENERATED_NAMES))
                        akamaiSnisAdded = true
                    }
                } else if (storedMatches) {
                    snis += stored
                }
                continue
            }
            PsiphonConfigPure.meekFrontingHostOfEntryJson(json)?.let { snis += it }
        }
        return snisByProvider to tokensByProvider
    }

    /**
     * v1.35 (item A) — the live-DNS top-up for the fresh-skip
     * path. When the stored pairs are fresh (< 1 h) the full
     * verify is skipped — but the skip must not mean "no live
     * DNS": resolve each dial SNI right now, TLS-verify ONLY
     * those answers (never the stored IPs), and file the
     * verified ones as pairs ALONGSIDE the scanned pairs.
     * Bounded by [LIVE_DNS_TOP_UP_BUDGET_MS] (5 s) with an
     * early stop at 1 verified pair per SNI — typically 1–2 s.
     * Never throws; a failure only means the dial uses the
     * stored pairs as before.
     */
    fun topUpLiveDnsPairs(
        ctx: Context,
        entries: List<String>,
        log: (String) -> Unit,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val appCtx = ctx.applicationContext
        if (entries.isEmpty() || SimpleConnect.cancelled) return emptyList()
        try { refreshDohNetKey(appCtx) } catch (_: Exception) {}
        return try {
            val (snisByProvider, tokensByProvider) = dialSnis(entries, appCtx)
            if (snisByProvider.isEmpty()) return emptyList()
            // v1.38 (item C): the dial SNIs resolve in PARALLEL (8
            // threads, 10 s total budget) — the sequential loop is
            // what burned ~98 s on the Akamai tap (log M8F4). The
            // log rides along (v1.37 item D): the top-up's DoH
            // attempts are visible in the next device log, like the
            // pair verify's.
            val resolvedBySni = LinkedHashMap<String, List<String>>()
            val snisToResolve = snisByProvider.values.flatten().distinct()
            val resolvedAll = try { resolveHostsParallel(snisToResolve, log) } catch (_: Exception) { emptyMap<String, List<String>>() }
            for ((_, snis) in snisByProvider) {
                for (sni in snis) {
                    if (sni !in resolvedBySni) resolvedBySni[sni] = resolvedAll[sni] ?: emptyList()
                }
            }
            val storedKeys = try {
                PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                    .map { "${it.ip}|${it.sni}" }.toSet()
            } catch (_: Exception) { emptySet() }
            val extrasRaw = try {
                PsiphonAutoScannerPure.dnsExtraCandidates(snisByProvider, tokensByProvider, resolvedBySni, storedKeys)
            } catch (_: Exception) { emptyList() }
            // v1.36 (item C): the top-up's fresh DNS answers are NOT
            // exempt from demotion — a DoH answer on a just-demoted
            // IP is the same dead edge (log K7wS). The per-SNI floor
            // never re-admits an IP-demoted pair (see
            // dropDemotedCandidates).
            // v1.38 (item A): the same verify floor as verifyDialPairs —
            // when the drop would leave zero extras, the least-suspect
            // pairs are restored for the TLS check ONLY.
            val extras = applyVerifyFloor(appCtx, extrasRaw, dropDemotedCandidates(appCtx, extrasRaw), log)
            if (extras.isEmpty()) return emptyList()
            val wantedSnis = snisByProvider.values.flatten().map { it.trim().lowercase() }.toSet()
            val t0 = System.currentTimeMillis()
            val verified = try {
                PsiphonAutoScannerPure.verifyCandidates(
                    extras,
                    { c -> testedVerify(c.ip, c.sni, c.certTokens, log) },
                    budgetMs = LIVE_DNS_TOP_UP_BUDGET_MS,
                    isCancelled = { SimpleConnect.cancelled },
                    stopWhen = { found ->
                        CdnFastPathPure.enoughPerSni(found.map { it.sni }, wantedSnis, perSni = 1)
                    },
                )
            } catch (_: Exception) { emptyList() }
            if (verified.isEmpty()) return emptyList()
            try { recordPairLatencies(appCtx, verified) } catch (_: Exception) {}
            val pairs = PsiphonAutoScannerPure.pairsFromVerified(verified)
            try {
                PsiphonOptions.setLiveDnsIps(appCtx, DialDiversityPure.encodeLiveDnsIps(BogonPure.dropBogons(verified.map { it.ip })))
            } catch (_: Exception) {}
            try {
                synchronized(storeLock) {
                    val stored = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                    val merged = PsiphonConfigPure.mergeVerifiedSniPairs(stored, pairs)
                    PsiphonOptions.setVerifiedSniPairs(appCtx, PsiphonConfigPure.encodeVerifiedSniPairs(merged))
                }
            } catch (_: Exception) {}
            try { log("Psiphon pair verify: live-DNS top-up filed ${pairs.size} pairs in ${System.currentTimeMillis() - t0} ms (fresh skip path)") } catch (_: Exception) {}
            pairs
        } catch (_: Exception) { emptyList() }
    }

    /**
     * v1.40 (#2a) — the user-entered (IP, SNI) pairs for ONE
     * provider's dial, re-derived fresh from the user store
     * (never from the verified-pairs store). Single source of
     * truth for "the user's values for this provider": the
     * connect path calls it in [PsiphonConnect] so a user pair
     * is in the dial even when the verify never admitted it,
     * and [verifyDialPairs] calls it for the same pairs so the
     * two paths can never disagree. A pair is user IP × dial
     * SNI (the SNIs this provider's entries will actually
     * dial, via [dialSnis] — so the SNI is one the dial uses,
     * not a stale stored one). Invalid IPs / SNIs are
     * dropped; an empty user store yields an empty list.
     * The pairs are NOT persisted anywhere (no "verified"
     * claim is made about them — see [UserDialPure]).
     */
    fun userPairsForDial(
        ctx: Context,
        entries: List<String>,
        provider: String,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val appCtx = ctx.applicationContext
        if (entries.isEmpty()) return emptyList()
        val (snisByProvider, _) = try { dialSnis(entries, appCtx) } catch (_: Exception) { return emptyList() }
        val snis = snisByProvider[provider.trim().lowercase()] ?: return emptyList()
        val userIps = try { PsiphonOptions.userEdgeIpsFor(ctx, provider) } catch (_: Exception) { emptyList() }
        return UserDialPure.userPairs(userIps, snis.toList())
    }

    /**
     * v1.40 (#2a) — the evidence check for one user pair:
     * TLS (latency ms, or null when the handshake / cert-token
     * check fails) + the meek probe (HTTP status, or null when
     * the edge does not answer). The result is LOGGED
     * ([UserDialPure.userPairEvidenceLogLine]) and NEVER gates
     * admission — the pair is attempted regardless, by user
     * choice. The v1.39 tested-only path returned null SILENTLY
     * on a TLS failure, so the KyTx log never showed why the
     * user's IP dropped; this line is the proof either way.
     * Runs on a daemon thread (started by [verifyDialPairs])
     * so the dial never waits for it.
     */
    private fun userPairEvidence(
        ip: String,
        sni: String,
        tokens: List<String>,
        log: (String) -> Unit,
    ) {
        val tlsMs = try { tlsVerifyCached(ip, sni, tokens) } catch (_: Exception) { null }
        val status = try { PsiphonAutoScannerPure.meekProbe(ip, sni) } catch (_: Exception) { null }
        try { log(UserDialPure.userPairEvidenceLogLine(ip, sni, tlsMs, status)) } catch (_: Exception) {}
    }

    /**
     * v1.23 — the connect-time pair verification pass.
     *
     * WHY (Q7Hf, v1.22): the CDN dial hung because the library
     * resolved the meek host itself on poisoned DNS, and the
     * stored edge IPs carried no record of WHICH SNI each was
     * verified with — so no preresolved map could be built
     * honestly. This pass closes that gap BEFORE the config
     * is built: for every candidate entry it takes the SNI(s)
     * THAT entry's dial will use (its meekFrontingAddresses,
     * its fronting-address regex via the stored/generated
     * provider SNI, or its meekFrontingHost), TLS-verifies
     * the stored edge + clean IPs against those exact SNIs,
     * and records the verified (ip, SNI) pairs. The config
     * build then files ONLY those pairs into the preresolved
     * map ([PsiphonConfigPure.verifiedPreresolvedCidrs]).
     * Entries with meekFrontingDisableSNI (the Cloudflare
     * entry — literal-IP addresses) have no SNI to verify
     * with and are skipped. Bounded by PRE_RESOLVE_BUDGET_MS;
     * never throws; an empty result is an honest "no pairs
     * verified" (the caller logs it loudly and the dial
     * falls back to the ONE bounded last-resort dial on library
     * DNS (v1.37, item C — 10 s, never a silent fake map).
     * v1.37 (item E): the pair verify NO LONGER returns early
     * when the edge-IP store is empty — a fresh install has no
     * stored IPs, and the DNS answers (DoH first) are the only
     * candidates that can produce pairs; the return fires only
     * when BOTH the store AND the DNS answers are empty.
     * While a settings scan runs, the stored pairs win
     * (same guard as [preResolveFrontingHosts]).
     */
    fun verifyDialPairs(
        ctx: Context,
        entries: List<String>,
        log: (String) -> Unit,
        // v1.27 (item 4): the connect-time verify is SHORT (8 s,
        // was 15 s) and stops EARLY once every dial SNI has
        // CdnFastPathPure.EARLY_STOP_PAIRS_PER_SNI verified pairs;
        // the IPs that were fast before are verified first.
        budgetMs: Long = DIAL_VERIFY_BUDGET_MS,
        earlyStop: Boolean = true,
        // v1.43 (S2): the auto ladder runs one verify PER PROVIDER in
        // parallel — those runs are contended, so a pair that timed
        // out there is NOT evicted (eviction only for completed,
        // non-contended verifies), and the live-DNS IPs are MERGED
        // (each run sees only its own provider's SNIs).
        evictStale: Boolean = true,
        mergeLiveDns: Boolean = false,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val appCtx = ctx.applicationContext
        if (entries.isEmpty()) return emptyList()
        try { refreshDohNetKey(appCtx) } catch (_: Exception) {}
        // v1.24 (Bug 2, NQ67) — the scanning early return is
        // REMOVED: the pair verify ALWAYS runs now (15 s
        // budget, stored IPs only). The old skip ("a scan is
        // already running") fired on EVERY connect in NQ67
        // (L193/L459/L733/L980) because a scan was nearly
        // always running — and with it the pre-resolve was
        // skipped too. A scan running alongside only changes
        // the log line; the pair-store merge below is
        // serialised on storeLock, so the two writers cannot
        // clobber each other.
        if (scanning.get()) {
            try { log("Psiphon pair verify: a scan is running — the pair verify runs alongside the scan (merged under the store lock)") } catch (_: Exception) {}
        }
        if (SimpleConnect.cancelled) return emptyList()
        // The SNIs each candidate entry's dial will use.
        val (snisByProvider, tokensByProvider) = dialSnis(entries, appCtx)
        if (snisByProvider.isEmpty()) return emptyList()
        // v1.40 (#2a): the user-entered pairs for each provider
        // — built from the user store, EXEMPT from the demotion
        // filters and the tested-only admission below (the TLS +
        // meek-probe results are evidence, logged by the
        // evidence thread, never a gate). The store contents
        // are logged per provider, so the next device log
        // PROVES whether the user's value was present at all
        // (KyTx: 185.25.50.89 appeared ZERO times anywhere,
        // and nothing in the log could say whether it was
        // even in the store).
        val userPairsByProvider = LinkedHashMap<String, List<PsiphonConfigPure.VerifiedSniPair>>()
        for ((provider, snis) in snisByProvider) {
            val userIps = try { PsiphonOptions.userEdgeIpsFor(appCtx, provider) } catch (_: Exception) { emptyList() }
            if (userIps.isNotEmpty()) {
                try { log("Psiphon user values: provider $provider user IPs ${userIps.joinToString(", ")} (from psiphon_user_edge_$provider)") } catch (_: Exception) {}
            }
            val pairs = UserDialPure.userPairs(userIps, snis.toList())
            if (pairs.isNotEmpty()) userPairsByProvider[provider] = pairs
        }
        val userPairs = userPairsByProvider.values.flatten()
        if (userPairs.isNotEmpty()) {
            Thread({
                try {
                    for ((provider, pairs) in userPairsByProvider) {
                        val tokens = tokensByProvider[provider] ?: continue
                        for (p in pairs) {
                            if (SimpleConnect.cancelled) return@Thread
                            userPairEvidence(p.ip, p.sni, tokens, log)
                        }
                    }
                } catch (_: Exception) {}
            }, "v140-user-pair-evidence").apply { isDaemon = true }.start()
        }
        // The IPs to verify: the provider-scoped edge lists,
        // the clean IPs, and the merged edge list (dedup,
        // IPv4 only — the dial is IPv4-only, S-12).
        val ips = LinkedHashSet<String>()
        fun addIps(raw: String) {
            for (ip in PsiphonOptionsPure.parseCdnEdgeIps(raw)) {
                val t = ip.trim()
                if (t.isNotEmpty() && PsiphonOptionsPure.isValidIpOrCidr(t) && !t.contains(':') && !t.contains('/')) ips += t
            }
        }
        for (provider in snisByProvider.keys) {
            // v1.39 (H): the USER-entered IPs for this provider go
            // FIRST (J(a) — user values lead the dial). They enter
            // the same tested-only verify below, so a typo or dead
            // entry fails the TLS + meek-probe check and never
            // becomes a pair.
            try { addIps(PsiphonOptions.userEdgeIpsForProvider(appCtx, provider)) } catch (_: Exception) {}
        }
        for (provider in snisByProvider.keys) {
            try { addIps(PsiphonOptions.cdnEdgeIpsForProvider(appCtx, provider)) } catch (_: Exception) {}
        }
        try { addIps(PsiphonOptions.cleanIps(appCtx)) } catch (_: Exception) {}
        try { addIps(PsiphonOptions.cdnEdgeIps(appCtx)) } catch (_: Exception) {}
        // v1.37 (item E): NO early return on an empty store any
        // more. A fresh install has no stored edge IPs, and the
        // old return fired BEFORE the DNS resolution below — so
        // the pinned path never reached DoH at all (log mKXh: the
        // pair verify returned at "no stored edge IPs to verify"
        // and the dial had no preresolved map). The DNS answers
        // below (DoH first) are the only candidates that can
        // produce pairs on a fresh install; they still enter the
        // same TLS check, so a poisoned answer fails it and never
        // becomes a pair. The return below fires only when BOTH
        // the store AND the DNS answers are empty.
        if (ips.isEmpty()) {
            try { log("Psiphon pair verify: no stored edge IPs — the dial SNIs resolve over DNS (DoH first) as the only candidates") } catch (_: Exception) {}
        }
        val candidates = ArrayList<PsiphonAutoScannerPure.ScanCandidate>()
        for ((provider, snis) in snisByProvider) {
            val tokens = tokensByProvider[provider] ?: continue
            for (sni in snis) {
                for (ip in ips) {
                    candidates += PsiphonAutoScannerPure.ScanCandidate(ip, provider, sni, tokens.first(), tokens)
                }
            }
        }
        // v1.25 (item 5) — DNS-resolved IPs as EXTRA candidates
        // alongside the scanner IPs: resolve each dial SNI right
        // now (existing resolveOneHost: DoH first since v1.36,
        // direct DNS + system fallback) and offer the answers as
        // candidates with the EXACT SNI + tokens. They are NOT trusted: they enter
        // the same verifyCandidates below, so only an answer that
        // passes the same TLS check (exact SNI + cert-token
        // match) can become a pair. Q7Hf proved this network's
        // DNS is poisoned (mirror hostnames -> 10.10.34.36) — a
        // poisoned answer fails the TLS check and never enters.
        val alreadyHave = candidates.map { "${it.ip}|${it.sni}" }.toSet()
        // v1.38 (item C): the dial SNIs resolve in PARALLEL (8 threads,
        // 10 s total budget) — log M8F4: the sequential loop burned ~98 s
        // on ~30 hostnames before the dial. The log rides along (v1.37
        // item D): the pair verify's DoH attempts are visible in the
        // next device log.
        val resolvedBySni = LinkedHashMap<String, List<String>>()
        val snisToResolve = snisByProvider.values.flatten().distinct()
        val resolvedAll = try { resolveHostsParallel(snisToResolve, log) } catch (_: Exception) { emptyMap<String, List<String>>() }
        for ((_, snis) in snisByProvider) {
            for (sni in snis) {
                if (sni !in resolvedBySni) resolvedBySni[sni] = resolvedAll[sni] ?: emptyList()
            }
        }
        val dnsExtras = try {
            PsiphonAutoScannerPure.dnsExtraCandidates(snisByProvider, tokensByProvider, resolvedBySni, alreadyHave)
        } catch (_: Exception) { emptyList() }
        // v1.35 (item A): the live-DNS answers are the dial's
        // always-include IPs — record them so the pair pick
        // (DialDiversityPure) always files pairs on them. Only
        // overwritten when DNS actually answered (a DNS outage
        // keeps the last known-good anycast set).
        if (dnsExtras.isNotEmpty()) {
            try {
                // v1.43 (B16): never a bogon live-DNS IP; (S2) merged
                // when the per-provider verifies run in parallel.
                val fresh = BogonPure.dropBogons(dnsExtras.map { it.ip })
                val all = if (mergeLiveDns) (DialDiversityPure.parseLiveDnsIps(PsiphonOptions.liveDnsIps(appCtx)) + fresh) else fresh
                if (all.isNotEmpty()) PsiphonOptions.setLiveDnsIps(appCtx, DialDiversityPure.encodeLiveDnsIps(all))
            } catch (_: Exception) {}
        }
        if (dnsExtras.isNotEmpty()) {
            try { log("Psiphon pair verify: ${dnsExtras.size} DNS-resolved extra candidates (TLS check still applies)") } catch (_: Exception) {}
            candidates += dnsExtras
        }
        // v1.37 (item E): the return fires only when BOTH the
        // store AND the DNS answers are empty — the old return
        // on an empty store alone is gone (a fresh install has
        // no stored IPs but may still verify DNS answers).
        if (candidates.isEmpty()) {
            try { log("Psiphon pair verify: no stored edge IPs and no DNS answers — the dial has no preresolved map") } catch (_: Exception) {}
            return emptyList()
        }
        // v1.40 (#2a): user candidates are EXEMPT from the
        // demotion filters — split them out BEFORE the filters
        // (a user IP demoted by earlier failures is still
        // attempted: the user's explicit value outranks the
        // heuristic demotion, and the KyTx log's "51 demoted
        // candidates held back" never named them, so a
        // demoted user value died silently). The filters below
        // apply to scanned candidates only; the user
        // candidates rejoin FIRST.
        val userKeys = userPairs.map { "${it.ip}|${it.sni}" }.toSet()
        val userCandidates = candidates.filter { "${it.ip}|${it.sni}" in userKeys }
        val scannedCandidates = candidates.filter { "${it.ip}|${it.sni}" !in userKeys }
        // v1.25 (item 4) — meek-failure demotion with counts +
        // decay (NOT one-strike): an IP that failed the meek dial
        // 3+ times in 24 h is dropped from this dial's candidates,
        // but each SNI keeps at least 2 IPs (floor) so a flaky
        // network can never empty the map. A single failure never
        // demotes (143.244.50.90 failed 302 then connected).
        // v1.40: scanned candidates only (see above).
        val meekKept = try {
            val groups = LinkedHashMap<String, MutableList<String>>()
            for (c in scannedCandidates) groups.getOrPut(c.sni) { ArrayList() } += c.ip
            val kept = MeekDemotionPure.keptIpsBySni(groups, readMeekFailures(appCtx), System.currentTimeMillis())
            val demotedNow = scannedCandidates.count { c -> c.ip !in (kept[c.sni] ?: emptySet()) }
            if (demotedNow > 0) {
                try { log("Psiphon pair verify: $demotedNow demoted candidates held back (meek failures, floor ${MeekDemotionPure.FLOOR_PER_SNI} per SNI kept)") } catch (_: Exception) {}
            }
            scannedCandidates.filter { c -> c.ip in (kept[c.sni] ?: emptySet()) }
        } catch (_: Exception) { scannedCandidates }
        // v1.36 (item C): the pair/IP demotion also applies to the
        // verify set — a dead IP must not be TLS re-verified through
        // the meek-failure floor above (log K7wS: the floor kept
        // 2.21.20.147 in the set). The per-SNI floor never re-admits
        // an IP-demoted pair (see dropDemotedCandidates).
        // v1.40: scanned candidates only (see above).
        val dialCandidatesDropped = dropDemotedCandidates(appCtx, meekKept)
        // v1.38 (item A): stage counts, so the next log PROVES where
        // candidates went (log M8F4's "0 pairs in 16 ms" could not tell
        // an empty set from instant TLS failures — no stage counts
        // existed). And the verify floor: when the drop would leave
        // ZERO candidates although the store/DNS produced some (log
        // M8F4: the Akamai dial IP-demoted the store's only IP, so
        // every later verify checked nothing in 0 ms), the
        // least-suspect pairs are restored FOR THE TLS CHECK ONLY.
        try {
            log("Psiphon pair verify: candidates built=${candidates.size} (user ${userCandidates.size} + scanned ${scannedCandidates.size}) after-meek=${meekKept.size} after-drop=${dialCandidatesDropped.size}")
        } catch (_: Exception) {}
        val scannedAfterFloor = applyVerifyFloor(appCtx, meekKept, dialCandidatesDropped, log)
        val dialCandidates = userCandidates + scannedAfterFloor
        // v1.27 (item 4): known-fast IPs first + early stop.
        val latencyNow = try {
            CdnFastPathPure.latencyIndex(
                CdnFastPathPure.parseLatencies(PsiphonOptions.pairLatencies(appCtx)), System.currentTimeMillis())
        } catch (_: Exception) { emptyMap() }
        val orderedCandidates = try {
            CdnFastPathPure.orderByKnownLatency(dialCandidates, { CdnFastPathPure.key(it.ip, it.sni) }, latencyNow)
        } catch (_: Exception) { dialCandidates }
        val wantedSnis = snisByProvider.values.flatten().map { it.trim().lowercase() }.toSet()
        val t0 = System.currentTimeMillis()
        // v1.42 (sC3C): every tested (IP, provider) outcome — a stored
        // pair whose IP was tested THIS verify for its provider and
        // never admitted is dropped from the store below
        // (StalePairEvictionPure). v1.41 kept 2.20.245.168 after it
        // failed the probe and dialled it 3 s later.
        val outcomes = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        val verified = try {
            PsiphonAutoScannerPure.verifyCandidates(
                orderedCandidates,
                { c ->
                    val r = testedVerify(c.ip, c.sni, c.certTokens, log)
                    outcomes.merge(StalePairEvictionPure.key(c.ip, c.provider), r != null) { a, b -> a || b }
                    r
                },
                budgetMs = budgetMs,
                isCancelled = { SimpleConnect.cancelled },
                stopWhen = { found ->
                    earlyStop && CdnFastPathPure.enoughPerSni(found.map { it.sni }, wantedSnis)
                },
            )
        } catch (_: Exception) {
            emptyList()
        }
        // v1.44 (bug 3a): the Akamai session probe — a REAL path
        // test, not just the edge's HTTP answer. The GET probe
        // above admits any HTTP status; SEQb showed admitted
        // pairs (HTTP 400) that then stayed silent after TLS in
        // the dial. Every Akamai pair that passed the GET probe
        // gets a meek SESSION probe (a POST with a meek
        // Content-Type, the shape a real meek client sends); only
        // pairs whose edge answers like a meek handler (200/400)
        // are kept. When NO Akamai pair answers as meek, the
        // GET-admitted pairs are kept as before — the probe never
        // empties the map. Fastly / Bunny / Edge keep the GET
        // probe only. The fan-out is parallel and bounded (5 s).
        // A session-dropped pair is also marked failed in
        // [outcomes], so the stale-eviction below removes it
        // from the store (when evictStale is on).
        val verifiedSession = try {
            val akamai = verified.filter { it.provider == PsiphonMethodsPure.CDN_AKAMAI }
            if (akamai.isEmpty()) verified
            else {
                val keys = akamai.map { "${it.ip}|${it.sni}" }
                val okByKey = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
                val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
                try {
                    for (p in akamai) {
                        pool.submit {
                            val st = try { PsiphonAutoScannerPure.meekSessionProbe(p.ip, p.sni) } catch (_: Exception) { null }
                            okByKey["${p.ip}|${p.sni}"] = AkamaiSessionProbePure.meekSessionOk(st)
                        }
                    }
                    pool.shutdown()
                    try { pool.awaitTermination(AkamaiSessionProbePure.SESSION_PROBE_FANOUT_BUDGET_MS, java.util.concurrent.TimeUnit.MILLISECONDS) } catch (_: Exception) {}
                } finally {
                    pool.shutdownNow()
                }
                val kept = AkamaiSessionProbePure.filterSessionProven(keys, okByKey)
                val keptSet = kept.toSet()
                val dropped = akamai.filter { "${it.ip}|${it.sni}" !in keptSet }
                if (dropped.isNotEmpty()) {
                    try { log("Psiphon pair verify: Akamai session probe — ${akamai.size - dropped.size}/${akamai.size} pair(s) answered as a meek handler; ${dropped.size} dropped (${dropped.joinToString(", ") { "${it.ip} ${it.sni}" }})") } catch (_: Exception) {}
                    for (d in dropped) {
                        try { outcomes[StalePairEvictionPure.key(d.ip, d.provider)] = false } catch (_: Exception) {}
                    }
                } else {
                    try { log("Psiphon pair verify: Akamai session probe — ${akamai.size}/${akamai.size} pair(s) answered as a meek handler (or the probe found none, so the GET-admitted pairs were kept)") } catch (_: Exception) {}
                }
                verified.filter { it.provider != PsiphonMethodsPure.CDN_AKAMAI || "${it.ip}|${it.sni}" in keptSet }
            }
        } catch (_: Exception) { verified }
        try { recordPairLatencies(appCtx, verifiedSession) } catch (_: Exception) {}
        try {
            log("Psiphon pair verify: ${verifiedSession.size} pairs verified in ${System.currentTimeMillis() - t0} ms " +
                "(budget ${budgetMs / 1000}s${if (earlyStop) ", early stop at ${CdnFastPathPure.EARLY_STOP_PAIRS_PER_SNI}/SNI" else ""}; " +
                "fastest ${verifiedSession.firstOrNull()?.let { "${it.ip} ${it.latencyMs} ms" } ?: "—"})")
        } catch (_: Exception) {}
        // v1.40 (#2a): user pairs LEAD the returned list (the
        // dial attempts them first); the store merge writes
        // SCANNED-verified pairs ONLY — a user pair is never
        // persisted as "verified", so its provenance survives
        // (the J-flow re-derives it from the user store at
        // every dial instead of trusting the store).
        val scannedPairs = PsiphonAutoScannerPure.pairsFromVerified(verifiedSession)
        val pairs = UserDialPure.mergeUserPairsFirst(userPairs, scannedPairs)
        // v1.24 (Bug 2): the pair-store read-merge-write is
        // serialised on storeLock (a scan's merge and this
        // connect-time merge can no longer interleave).
        try {
            synchronized(storeLock) {
                val stored = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                val mergedAll = PsiphonConfigPure.mergeVerifiedSniPairs(stored, scannedPairs)
                val merged = if (evictStale) StalePairEvictionPure.evict(mergedAll, outcomes, snisByProvider) else mergedAll
                if (merged.size < mergedAll.size) {
                    try { log(StalePairEvictionPure.logLine(mergedAll.filter { it !in merged })) } catch (_: Exception) {}
                }
                PsiphonOptions.setVerifiedSniPairs(appCtx, PsiphonConfigPure.encodeVerifiedSniPairs(merged))
            }
            stampPreresolve(appCtx)
        } catch (_: Exception) {}
        try {
            log("Psiphon pair verify: ${scannedPairs.size} scanned (IP, SNI) pairs verified" +
                (if (userPairs.isNotEmpty()) " + ${userPairs.size} user-entered pairs (attempted regardless — see the user-value lines above)" else "") +
                " for this dial " +
                "(${snisByProvider.entries.joinToString { "${it.key}: ${it.value.joinToString("/")}" }}) — the preresolved map files ONLY these")
        } catch (_: Exception) {}
        return pairs
    }

    /**
     * v1.25 (item 2d) — the FAILURE refresh, fire-and-forget.
     *
     * The ONLY automatic re-scan triggers (AutoPrepPure.FAILURE):
     * (i) the dial failed with the cached set, (ii) the cached IPs
     * failed verification (zero covering pairs), (iii) zero dialable
     * candidates for the pick. On failure: re-run verifyDialPairs
     * FIRST (fast, stored IPs) — a full re-scan runs ONLY if that
     * still yields zero covering pairs. Runs on a daemon thread and
     * never blocks the caller (the connect already returned); never
     * throws; a cancel tap aborts it via the existing guards. When
     * [verifyFirst] is false the verify already ran (case (ii)) or
     * there is nothing to verify (case (iii)) and the scan runs
     * directly. A 0-result scan is still "done" — no loop.
     */
    fun refreshPairsInBackground(
        ctx: Context,
        entries: List<String>,
        log: (String) -> Unit,
        verifyFirst: Boolean = true,
    ) {
        val appCtx = ctx.applicationContext
        Thread({
            try {
                if (verifyFirst) {
                    invalidatePreresolve(appCtx)
                    try {
                        verifyDialPairs(appCtx, entries, log, PRE_RESOLVE_BUDGET_MS, earlyStop = false)
                    } catch (t: Throwable) {
                        try { log("Psiphon refresh after failure: pair re-verify threw: ${t.javaClass.simpleName}") } catch (_: Exception) {}
                    }
                    val stored = try {
                        PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                    } catch (_: Exception) { emptyList() }
                    // v1.25 (item 4): coverage is judged on the
                    // FILEABLE set (demoted IPs do not count).
                    val filed = try { filterDemotedPairs(appCtx, stored) } catch (_: Exception) { stored }
                    val covers = try {
                        PsiphonConfigPure.pairsCoverDialSnis(filed, entries)
                    } catch (_: Exception) { false }
                    if (covers) {
                        try { log("Psiphon refresh after failure: re-verify covered the dial — no full re-scan") } catch (_: Exception) {}
                        return@Thread
                    }
                    try { log("Psiphon refresh after failure: re-verify still covers nothing — running a full re-scan") } catch (_: Exception) {}
                }
                try {
                    scanAndFill(appCtx,
                        { fa, en -> try { log("Psiphon re-scan: $fa") } catch (_: Exception) {} },
                        { report -> try { log("Psiphon re-scan done: verifiedAnything=${report.verifiedAnything}") } catch (_: Exception) {} },
                    )
                } catch (t: Throwable) {
                    try { log("Psiphon re-scan threw: ${t.javaClass.simpleName}") } catch (_: Exception) {}
                }
            } catch (t: Throwable) {
                try { log("Psiphon refresh after failure threw: ${t.javaClass.simpleName}") } catch (_: Exception) {}
            }
        }, "psiphon-refresh-after-failure").apply { isDaemon = true; start() }
    }

    /** One hostname: DoH first, direct DNS second, system resolver
     *  as the pre-TUN fallback.
     *  v1.36 (item A): DNS-over-HTTPS is tried FIRST — this network's
     *  system DNS returns one dead/poisoned IP for every Akamai host
     *  (log K7wS: 2.21.20.147 for 15+ hostnames), so when DoH answers,
     *  its answers are the ONLY source (the old paths would re-add
     *  the poisoned IP). When DoH answers nothing (blocked /
     *  unreachable), the old direct-DNS + system path runs exactly
     *  as before, silently — DoH never breaks the working direct /
     *  WARP paths or the scan. v1.19 (S-12): IPv6 answers are skipped
     *  — the dial is IPv4-only (the CLI appends -4; an IPv6 seed
     *  could never be dialled).
     *  v1.37 (item D): DoH is OBSERVABLE now — every attempt logs
     *  (endpoint, answers, failure reason) through [log], and the
     *  fallback source is logged too, so the next device log names
     *  the resolver for every answer (log mKXh had ZERO DoH lines:
     *  DoH ran silently and the pair verify never reached DNS at
     *  all on the pinned path). A null [log] keeps the old silent
     *  shape (the quick test has no log sink). */
    private fun resolveOneHost(host: String, log: ((String) -> Unit)? = null): List<String> {
        val h = host.trim()
        // v1.38 (item C): a hostname whose full chain answered nothing
        // < 10 min ago is not re-resolved at all (log M8F4: the same
        // ~25 dead Akamai hostnames were re-resolved on every tap).
        if (h.isNotEmpty() && negativeDnsCache.isNegative(h)) {
            try { log?.invoke("Psiphon DNS: $h -> skipped (negative-cached, dead <10 min ago)") } catch (_: Exception) {}
            return emptyList()
        }
        // v1.43 (B16): a private / bogon answer is a poisoned answer
        // (log SEQb: a248.e.akamai.net -> 10.10.34.36, the sinkhole) —
        // dropped here, logged, never a TLS candidate or live-DNS IP.
        fun clean(ips: List<String>): List<String> {
            val v4 = ips.filter { !it.contains(':') }
            val bad = v4.filter { BogonPure.isBogon(it) }
            if (bad.isNotEmpty()) {
                try { log?.invoke(BogonPure.poisonedLogLine(host, bad)) } catch (_: Exception) {}
            }
            return v4.filter { !BogonPure.isBogon(it) }
        }
        val doh = clean(try { resolveOneHostDoh(host, log) } catch (_: Exception) { emptyList() })
        if (doh.isNotEmpty()) return doh
        val direct = clean(try {
            PsiphonAutoScannerPure.resolveHostViaDns(host)
        } catch (_: Exception) {
            emptyList()
        })
        if (direct.isNotEmpty()) {
            val ips = direct
            try { log?.invoke(DohTracePure.fallbackLogLine(host, "direct DNS", ips)) } catch (_: Exception) {}
            return ips
        }
        val system = clean(try {
            InetAddress.getAllByName(host).map { it.hostAddress ?: "" }
                .filter { PsiphonOptionsPure.isValidIpOrCidr(it) && !it.contains(':') }.distinct()
        } catch (_: Exception) {
            emptyList()
        })
        try { log?.invoke(DohTracePure.fallbackLogLine(host, "system resolver", system)) } catch (_: Exception) {}
        // v1.38 (item C): the full chain answered nothing — remember it
        // briefly so the next tap does not pay the chain again.
        if (system.isEmpty() && h.isNotEmpty()) negativeDnsCache.record(h)
        return system
    }

    /** v1.38 (item C): one shared negative-DNS cache for the whole
     *  process — a hostname whose full chain (DoH + direct + system)
     *  answered nothing is not re-resolved for 10 min. In-memory
     *  only (no prefs key). */
    private val negativeDnsCache = NegativeDnsCache()

    /** v1.38 (item C): resolve several dial SNIs in parallel (8
     *  threads, 10 s total budget) instead of one by one — log M8F4:
     *  the Akamai tap burned ~98 s resolving ~30 hostnames
     *  sequentially (~19 s per dead one) before a 28 s dial. A host
     *  still resolving at the budget reports empty; the negative
     *  cache is consulted inside [resolveOneHost]. */
    private fun resolveHostsParallel(
        hosts: List<String>,
        log: ((String) -> Unit)? = null,
        totalBudgetMs: Long = ParallelDnsPure.DNS_TOTAL_BUDGET_MS,
    ): Map<String, List<String>> =
        ParallelDnsPure.resolveAll(hosts,
            { h -> try { resolveOneHost(h, log) } catch (_: Exception) { emptyList() } },
            totalBudgetMs,
            // v1.38 (item C): a cached-negative host never even gets
            // a resolver thread (resolveOneHost would return empty
            // for it anyway — this is the cheap path).
            isNegative = { h -> try { negativeDnsCache.isNegative(h) } catch (_: Exception) { false } })

    /** v1.38 (item A): the verify's demotion floor, shared by
     *  [verifyDialPairs] and [topUpLiveDnsPairs] — when the demotion
     *  filters would leave the verify with ZERO candidates although
     *  the store/DNS produced some, restore the least-suspect pairs
     *  per SNI for the TLS check ONLY (the dial map still excludes
     *  demoted pairs). Returns the input unchanged when it is
     *  non-empty. */
    private fun applyVerifyFloor(
        ctx: android.content.Context,
        candidates: List<PsiphonAutoScannerPure.ScanCandidate>,
        filtered: List<PsiphonAutoScannerPure.ScanCandidate>,
        log: ((String) -> Unit)?,
    ): List<PsiphonAutoScannerPure.ScanCandidate> {
        if (filtered.isNotEmpty() || candidates.isEmpty()) return filtered
        val restored = try {
            VerifyFloorPure.restoreForCheck(candidates, readPairFailures(ctx), System.currentTimeMillis())
        } catch (_: Exception) { emptyList() }
        if (restored.isEmpty()) return filtered
        try { log?.invoke(VerifyFloorPure.restoreLogLine(restored.size, candidates.size)) } catch (_: Exception) {}
        return restored
    }

    /** v1.36 (item A) — the DoH blocked-cooldown: when both DoH
     *  endpoints fail for one host, DoH is skipped for the next
     *  minute instead of paying ~6 s of timeouts per SNI (the
     *  verify resolves several SNIs in a row). */
    @Volatile private var dohBlockedUntilMs: Long = 0L

    /** v1.43 (S3): the DoH cooldown is PER NETWORK KEY and 30 min long
     *  (log SEQb: both DoH endpoints fail on this network every time —
     *  ~5 s per verify). [dohNetKey] is refreshed by the verify / top-up
     *  / pre-resolve entry points (they hold a Context). In-memory. */
    @Volatile private var dohNetKey: String = "unknown"
    @Volatile private var dohCooldownByNet: Map<String, Long> = emptyMap()

    fun refreshDohNetKey(ctx: Context) {
        dohNetKey = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
    }

    /** v1.36 (item A) — resolve one host over DNS-over-HTTPS
     *  (cloudflare-dns.com, then dns.google — JSON API, see
     *  [DohPure]). Short timeouts (~3 s per endpoint). Never
     *  throws; empty when DoH is blocked or answers nothing (the
     *  caller falls back to direct DNS + the system resolver).
     *  Runs on the caller's background thread (verify / top-up /
     *  scan) — never the UI thread — with the same early-stop
     *  behaviour as the current top-up (the answers feed the same
     *  verifyCandidates fan-out). The answers are DNS answers only:
     *  each one still passes the same TLS check (exact SNI +
     *  cert-token match) before it can become a pair.
     *  v1.37 (item D): every attempt is LOGGED through [log]
     *  ([DohTracePure] — endpoint, answers, failure reason), and
     *  a cooldown skip logs too. Log mKXh had ZERO DoH lines, so
     *  the next log must show whether DoH answered, failed, or
     *  was skipped — never silent again. */
    fun resolveOneHostDoh(host: String, log: ((String) -> Unit)? = null): List<String> {
        if (System.currentTimeMillis() < dohBlockedUntilMs ||
            DohCooldownPure.isBlocked(dohCooldownByNet, dohNetKey, System.currentTimeMillis())) {
            try { log?.invoke(DohTracePure.cooldownLogLine(host)) } catch (_: Exception) {}
            return emptyList()
        }
        val trace = try {
            DohTracePure.resolveHostTraced(host) { url -> dohGet(url) }
        } catch (_: Exception) { DohTracePure.DohTrace(host, emptyList(), emptyList()) }
        for (attempt in trace.attempts) {
            try { log?.invoke(DohTracePure.attemptLogLine(host, attempt)) } catch (_: Exception) {}
        }
        val answers = trace.answers
        if (answers.isEmpty()) {
            dohBlockedUntilMs = System.currentTimeMillis() + DohPure.DOH_BLOCKED_COOLDOWN_MS
            // v1.43 (S3): both endpoints failed — this network skips
            // DoH for 30 min (direct DNS + the bogon filter instead).
            if (trace.attempts.size >= 2) {
                dohCooldownByNet = DohCooldownPure.record(dohCooldownByNet, dohNetKey, System.currentTimeMillis())
                try { log?.invoke(DohCooldownPure.logLine(dohNetKey)) } catch (_: Exception) {}
            }
        }
        return answers
    }

    /** One DoH JSON GET, direct (Proxy.NO_PROXY) — the ConnVerify
     *  httpsGetDirect shape: no proxy, no tunnel leg, system CA
     *  trust (both endpoints serve valid certificates). Never
     *  throws; null on any failure (timeout, non-200, empty body). */
    private fun dohGet(url: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
            conn.connectTimeout = DohPure.DOH_TIMEOUT_MS
            conn.readTimeout = DohPure.DOH_TIMEOUT_MS
            conn.requestMethod = "GET"
            conn.setRequestProperty("Accept", "application/dns-json")
            conn.setRequestProperty("User-Agent", "InternetAzad2026")
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader().use { it.readText() }.trim()
                .take(65536).takeIf { it.isNotEmpty() }
        } catch (_: Exception) { null } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /** v1.19 (S-11): the verified-SNI-triple cache — an exact
     *  (ip, host, token) triple verified within the last hour is
     *  NOT re-verified. Only exact-triple matches count; a
     *  different SNI or token re-verifies from scratch. */
    private val verifiedTriples = Collections.synchronizedMap(HashMap<Triple<String, String, String>, Long>())
    private const val TRIPLE_CACHE_MS = 60L * 60 * 1000

    private fun tripleVerified(ip: String, host: String, token: String): Boolean {
        val at = verifiedTriples[Triple(ip, host, token)] ?: return false
        return System.currentTimeMillis() - at < TRIPLE_CACHE_MS
    }

    private fun markTripleVerified(ip: String, host: String, token: String) {
        verifiedTriples[Triple(ip, host, token)] = System.currentTimeMillis()
    }

    /** TLS-verify with the triple cache (S-11). Returns the
     *  latency, or null when the handshake failed. */
    fun tlsVerifyCached(ip: String, host: String, tokens: List<String>): Long? {
        val token = tokens.firstOrNull() ?: ""
        if (tripleVerified(ip, host, token)) return 0L
        val ms = try {
            PsiphonAutoScannerPure.tlsVerify(ip, host, tokens)
        } catch (_: Exception) { null }
        if (ms != null) markTripleVerified(ip, host, token)
        return ms
    }

    /**
     * v1.39 (D) — the tested-only verifier: TLS first, then the
     * real meek-protocol probe. Returns the TLS latency ONLY when
     * BOTH pass, and logs the per-IP test evidence
     * ([TestedAdmissionPure]) through [log] when given. Bare TLS
     * alone never admits a pair into the stores any more: BA26's
     * 151.101.130.107 was TLS-verified and then carried 0 bytes.
     * Every verifyCandidates site + the direct
     * findVerifiedSniForProvider checks go through here.
     */
    fun testedVerify(
        ip: String,
        host: String,
        tokens: List<String>,
        log: ((String) -> Unit)? = null,
    ): Long? {
        val ms = try { tlsVerifyCached(ip, host, tokens) } catch (_: Exception) { null }
        if (ms == null) return null
        val status = try { PsiphonAutoScannerPure.meekProbe(ip, host) } catch (_: Exception) { null }
        val evidence = TestedAdmissionPure.TestEvidence(
            ip, host, TestedAdmissionPure.TestKind.MEEK_PROBE_HTTP,
            System.currentTimeMillis(), status, null, null,
        )
        try { log?.invoke(TestedAdmissionPure.admissionLogLine(evidence)) } catch (_: Exception) {}
        return if (TestedAdmissionPure.isAdmitted(evidence)) ms else null
    }

    /**
     * The full auto-scan, on a background thread. [onProgress] gets
     * (Persian, English) status lines for the settings row; [onDone]
     * gets the report on the calling thread's executor (the caller
     * posts it to the UI thread itself). Writes ONLY verified values
     * into the five settings fields; a failed scan writes nothing.
     * Sets the "scanned once" flag when it finishes (success or
     * failure — the auto-run must never re-run silently on every
     * open; the manual button always re-runs on demand).
     *
     * v1.14: the "auto" provider pick is stored after a successful
     * full scan (the fastest verified CDN provider), for display.
     */
    fun scanAndFill(
        ctx: Context,
        onProgress: (String, String) -> Unit,
        onDone: (ScanReport) -> Unit,
        guardVpn: Boolean = false,
    ) {
        val appCtx = ctx.applicationContext
        // v1.29 (item 4): the Scanner section never scans through a VPN.
        if (guardVpn && VpnDetect.isAnyVpnActive(appCtx)) {
            onDone(vpnRefusedReport(appCtx, quick = false))
            return
        }
        if (!scanning.compareAndSet(false, true)) {
            onDone(ScanReport(verifiedAnything = false, alreadyRunning = true))
            return
        }
        if (guardVpn) startVpnWatcher(appCtx)
        scanExecutor.submit {
            try {
                val report = if (guardVpn) runScan(appCtx, onProgress) { abortedByVpn() } else runScan(appCtx, onProgress)
                try {
                    PsiphonOptions.setAutoScanned(appCtx, true)
                } catch (_: Exception) {
                }
                onDone(report)
            } catch (t: Throwable) {
                try {
                    PsiphonOptions.setAutoScanned(appCtx, true)
                } catch (_: Exception) {
                }
                try {
                    AppLog.append(appCtx, "psiphon",
                        "اسکن خودکار سایفون ناموفق شد: ${t.javaClass.simpleName} — مقادیر قبلی حفظ شد.",
                        "Psiphon auto-scan failed: ${t.javaClass.simpleName} — previous values kept.")
                } catch (_: Exception) {
                }
                onDone(ScanReport(verifiedAnything = false, error = t.javaClass.simpleName))
            } finally {
                scanning.set(false)
            }
        }
    }

    /**
     * v1.14 — the SYNCHRONOUS full scan, for the first-run flow
     * (SimpleConnect runs it on the connect worker thread, between
     * the WARP-identity step and the auto-pick step). Same scan as
     * [scanAndFill] (same verified-only writes, same "failed scan
     * writes nothing" rule), run on the CALLING thread — no
     * executor hop, no callback. Precondition: the VPN is OFF
     * (the first-run flow runs before any connect; the guard below
     * refuses to scan over a live session, so a stray call can
     * never scan through a tunnel). Returns the report; never
     * throws. [isCancelled] is the connect tap's cancel flag —
     * checked between scan phases and inside the TLS fan-out.
     */
    /** v1.19 (S-06): the first-run sync scan's budget — the
     *  scan never holds the first connect past this. */
    const val FIRST_RUN_SCAN_BUDGET_MS = 30_000L

    fun scanAndFillSync(
        ctx: Context,
        isCancelled: () -> Boolean = { false },
    ): ScanReport {
        val appCtx = ctx.applicationContext
        if (!scanning.compareAndSet(false, true)) {
            return ScanReport(verifiedAnything = false, alreadyRunning = true)
        }
        // v1.37 (item A): true once the scan is on scanExecutor —
        // the finally below releases the guard ONLY when the scan
        // was never submitted (early return / throw before the
        // submit); a submitted scan releases the guard itself
        // when it actually finishes (see the future's finally).
        var submitted = false
        try {
            if (isVpnLive(appCtx)) {
                try {
                    AppLog.append(appCtx, "psiphon",
                        "اسکن خودکار سایفون انجام نشد: VPN روشن است — اسکن فقط وقتی VPN خاموش است اجرا می‌شود.",
                        "Psiphon auto-scan refused: the VPN is on — the scan runs only while the VPN is off.")
                } catch (_: Exception) {
                }
                return ScanReport(verifiedAnything = false, error = "vpn-on")
            }
            if (isCancelled()) return ScanReport(verifiedAnything = false, error = "cancelled")
            // v1.19 (S-06): the first-run sync scan is capped at
            // ~30 s — the old path waited for the whole scan
            // (minutes on a slow network) before the first
            // connect could start. On timeout the caller
            // continues with the previous values.
            // v1.37 (item A): on timeout the scan is NOT orphaned
            // — the future keeps running on scanExecutor and its
            // own finally releases the `scanning` guard when the
            // scan actually finishes. The old shape cleared the
            // guard in scanAndFillSync's finally at once, so a
            // second scan could start on top of the still-running
            // one (log mKXh: the 30 s timeout fired at 18:40:14
            // while the scan ran until 18:40:25). The 30 s budget
            // itself is unchanged (the first connect must not
            // wait minutes) — the stall is fixed because the scan
            // now streams verified IPs into the store as it goes
            // (see streamVerifiedEdgeIp), so the tap that timed
            // out finds a partially-filled store instead of 0.
            val future = scanExecutor.submit<ScanReport> {
                try {
                    runScan(appCtx, { _, _ -> }, isCancelled)
                } finally {
                    scanning.set(false)
                }
            }
            submitted = true
            val report = try {
                future.get(FIRST_RUN_SCAN_BUDGET_MS, TimeUnit.MILLISECONDS)
            } catch (_: java.util.concurrent.TimeoutException) {
                try {
                    AppLog.append(appCtx, "psiphon",
                        "اسکن همگام سایفون بعد از ۳۰ ثانیه متوقف شد — با مقادیر قبلی ادامه می‌دهم.",
                        "Psiphon sync scan timed out after 30 s — continuing with previous values.")
                } catch (_: Exception) {}
                ScanReport(verifiedAnything = false, error = "scan-timeout")
            }
            try {
                PsiphonOptions.setAutoScanned(appCtx, true)
            } catch (_: Exception) {
            }
            return report
        } catch (t: Throwable) {
            try {
                PsiphonOptions.setAutoScanned(appCtx, true)
            } catch (_: Exception) {
            }
            try {
                AppLog.append(appCtx, "psiphon",
                    "اسکن خودکار سایفون ناموفق شد: ${t.javaClass.simpleName} — مقادیر قبلی حفظ شد.",
                    "Psiphon auto-scan failed: ${t.javaClass.simpleName} — previous values kept.")
            } catch (_: Exception) {
            }
            return ScanReport(verifiedAnything = false, error = t.javaClass.simpleName)
        } finally {
            // v1.37 (item A): a submitted scan releases the guard
            // itself when it finishes — clearing here would let a
            // second scan start on top of the still-running one.
            if (!submitted) scanning.set(false)
        }
    }

    /** True when a session is live right now (any engine) — the scan's VPN-off guard. */
    private fun isVpnLive(ctx: Context): Boolean = try {
        VpnClientService.isRunning ||
            PsiphonConnect.status(ctx).startsWith("connected|") ||
            WgDirect.isReallyUp(ctx)
    } catch (_: Exception) {
        false
    }

    /**
     * v1.14 — the per-provider scan (CDN method, provider picker).
     * Scans ONLY [provider]'s family (auto = the full scan) and
     * writes ONLY that provider's verified values: the provider's
     * edge-IP list + its SNI slot. A failed scan writes nothing.
     * Runs on the scanner thread like [scanAndFill]; [onDone] gets
     * the report (with the provider's counts in cleanCount /
     * edgeCount and its verified SNI in the matching slot).
     */
    fun scanCdnProvider(
        ctx: Context,
        provider: String,
        onProgress: (String, String) -> Unit,
        onDone: (ScanReport) -> Unit,
        guardVpn: Boolean = false,
    ) {
        val appCtx = ctx.applicationContext
        val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        // v1.16 (item 7): "cdnedge" is the merged edge list —
        // scanning it IS the full scan (per-provider machinery
        // has no cdnedge pool; the full scan fills the merged
        // list AND every per-provider list).
        if (p == PsiphonMethodsPure.CDN_AUTO || p == PsiphonMethodsPure.CDN_EDGE) {
            scanAndFill(ctx, onProgress, onDone, guardVpn)
            return
        }
        if (guardVpn && VpnDetect.isAnyVpnActive(appCtx)) {
            onDone(vpnRefusedReport(appCtx, quick = false))
            return
        }
        if (!scanning.compareAndSet(false, true)) {
            onDone(ScanReport(verifiedAnything = false, alreadyRunning = true))
            return
        }
        if (guardVpn) startVpnWatcher(appCtx)
        scanExecutor.submit {
            try {
                val report = runProviderScan(appCtx, p, onProgress) { guardVpn && abortedByVpn() }
                onDone(report)
            } catch (t: Throwable) {
                try {
                    AppLog.append(appCtx, "psiphon",
                        "اسکن $p سایفون ناموفق شد: ${t.javaClass.simpleName} — مقادیر قبلی حفظ شد.",
                        "Psiphon $p scan failed: ${t.javaClass.simpleName} — previous values kept.")
                } catch (_: Exception) {
                }
                onDone(ScanReport(verifiedAnything = false, error = t.javaClass.simpleName))
            } finally {
                scanning.set(false)
            }
        }
    }

    /**
     * v1.24 (Bug 2) — the QUICK TEST ("تست سریع"): verifies
     * STORED IPs only (≤ 40 candidates, 10 s budget) on its
     * OWN executor, NEVER touching [scanning] — so it runs
     * while a full scan runs, and a full scan never blocks
     * it. Every verified IP streams into the stores AT ONCE
     * (the provider's edge list + the (IP, SNI) pair store,
     * both under [storeLock]) and [onProgress] reports the
     * running count, so the dialog's rows fill within
     * seconds. [onDone] then writes the clean IPs, the merged
     * edge IPs and any blank SNI slot (first verified SNI per
     * provider) and reports with quick=true. [provider]
     * scopes the test to one provider (null = all); the
     * provider-scoped caller passes only that provider's
     * stored lists. Never throws; a failed quick test writes
     * nothing (the caller still runs the full scan after it).
     */
    fun quickTest(
        ctx: Context,
        provider: String? = null,
        onProgress: (String, String) -> Unit,
        onDone: (ScanReport) -> Unit,
        guardVpn: Boolean = false,
    ) {
        val appCtx = ctx.applicationContext
        val p = provider?.let { PsiphonMethodsPure.sanitizeCdnProvider(it) }
        if (guardVpn && VpnDetect.isAnyVpnActive(appCtx)) {
            onDone(vpnRefusedReport(appCtx, quick = true))
            return
        }
        if (!quickTesting.compareAndSet(false, true)) {
            onDone(ScanReport(verifiedAnything = false, alreadyRunning = true, quick = true))
            return
        }
        if (guardVpn) startVpnWatcher(appCtx)
        quickTestExecutor.submit {
            try {
                val report = runQuickTest(appCtx, p, onProgress, guardVpn)
                onDone(report)
            } catch (t: Throwable) {
                try {
                    AppLog.append(appCtx, "psiphon",
                        "تست سریع سایفون ناموفق شد: ${t.javaClass.simpleName} — مقادیر قبلی حفظ شد.",
                        "Psiphon quick test failed: ${t.javaClass.simpleName} — previous values kept.")
                } catch (_: Exception) {
                }
                onDone(ScanReport(verifiedAnything = false, error = t.javaClass.simpleName, quick = true))
            } finally {
                quickTesting.set(false)
            }
        }
    }

    /** The quick test, on the calling (quick-test executor) thread. */
    private fun runQuickTest(
        appCtx: Context,
        provider: String?,
        onProgress: (String, String) -> Unit,
        guardVpn: Boolean = false,
    ): ScanReport {
        val vpnStop = { guardVpn && abortedByVpn() }
        val scoped = provider != null &&
            provider != PsiphonMethodsPure.CDN_AUTO &&
            provider != PsiphonMethodsPure.CDN_EDGE
        val meek = try { PsiphonOptions.meekSni(appCtx) } catch (_: Exception) { "" }
        val akamai = try { PsiphonOptions.akamaiSni(appCtx) } catch (_: Exception) { "" }
        val fastly = try { PsiphonOptions.fastlySni(appCtx) } catch (_: Exception) { "" }
        val bunny = try { PsiphonOptions.bunnySni(appCtx) } catch (_: Exception) { "" }
        val snis = mapOf(
            PsiphonMethodsPure.CDN_AKAMAI to akamai,
            PsiphonMethodsPure.CDN_FASTLY to fastly,
            PsiphonMethodsPure.CDN_BUNNY to bunny,
            "cloudflare" to meek,
        )
        fun storedList(raw: String): List<String> = try {
            PsiphonOptionsPure.parseCdnEdgeIps(raw)
        } catch (_: Exception) { emptyList() }
        val cleanAll = try {
            PsiphonOptions.cleanIps(appCtx).split(',', '\n').map { it.trim() }
                .filter { it.isNotEmpty() }
        } catch (_: Exception) { emptyList() }
        val mergedAll = storedList(try { PsiphonOptions.cdnEdgeIps(appCtx) } catch (_: Exception) { "" })
        // Provider-scoped: only that provider's stored IPs
        // (clean + merged filtered by range, plus its own
        // per-provider list); unscoped: everything stored.
        fun inScope(ip: String): Boolean =
            !scoped || PsiphonAutoScannerPure.providerOfIp(ip.trim()) == provider
        val clean = cleanAll.filter { inScope(it) }
        val merged = mergedAll.filter { inScope(it) }
        val perProvider = LinkedHashMap<String, List<String>>()
        val providers = if (scoped) listOf(provider!!) else listOf(
            PsiphonMethodsPure.CDN_AKAMAI, PsiphonMethodsPure.CDN_FASTLY,
            PsiphonMethodsPure.CDN_BUNNY)
        for (p in providers) {
            val ips = storedList(try { PsiphonOptions.cdnEdgeIpsForProvider(appCtx, p) } catch (_: Exception) { "" })
            if (ips.isNotEmpty()) perProvider[p] = ips
        }
        // The fronting hosts, resolved fast in parallel (5 s
        // cap — a slow answer must never hold the quick test).
        val hosts = try {
            PsiphonAutoScannerPure.frontingHostnames(meek, akamai, fastly, bunnySni = bunny)
        } catch (_: Exception) { emptyList() }
        val resolved = Collections.synchronizedList(mutableListOf<String>())
        if (hosts.isNotEmpty()) {
            val pool: ExecutorService = Executors.newFixedThreadPool(8)
            try {
                for (host in hosts) {
                    pool.submit {
                        try { resolved += resolveOneHost(host) } catch (_: Exception) {}
                    }
                }
                pool.shutdown()
                try { pool.awaitTermination(5_000, TimeUnit.MILLISECONDS) } catch (_: Exception) {}
            } finally {
                pool.shutdownNow()
            }
        }
        val resolvedIps = resolved.filter { inScope(it) }.distinct()
        val candidates = try {
            PsiphonAutoScannerPure.quickTestCandidates(
                clean, merged, perProvider, snis, resolvedIps)
        } catch (_: Exception) { emptyList() }
        if (candidates.isEmpty()) {
            return ScanReport(verifiedAnything = false, error = "no candidates", quick = true)
        }
        onProgress("تست سریع: در حال بررسی ${candidates.size} آی‌پی ذخیره‌شده…",
            "Quick test: checking ${candidates.size} stored IPs…")
        val accumulated = Collections.synchronizedList(mutableListOf<PsiphonAutoScannerPure.VerifiedIp>())
        val verified = try {
            PsiphonAutoScannerPure.verifyCandidates(
                candidates,
                { c -> testedVerify(c.ip, c.sni, c.certTokens, { msg ->
                    try { AppLog.append(appCtx, "psiphon", msg, msg) } catch (_: Exception) {}
                }) },
                budgetMs = PsiphonAutoScannerPure.QUICK_TEST_BUDGET_MS,
                isCancelled = { SimpleConnect.cancelled || vpnStop() },
                onVerified = { v ->
                    // v1.29 (item 4): nothing measured after a VPN came up is stored.
                    if (vpnStop()) return@verifyCandidates
                    // Stream it into the stores AT ONCE, under
                    // storeLock (the provider's edge list AND
                    // the (IP, SNI) pair store) — the dialog's
                    // refreshRows shows the value as it arrives.
                    try {
                        synchronized(storeLock) {
                            val existing = storedList(try {
                                PsiphonOptions.cdnEdgeIpsForProvider(appCtx, v.provider)
                            } catch (_: Exception) { "" })
                            val mergedList = (existing + v.ip).distinct()
                                .take(PsiphonAutoScannerPure.CDN_EDGE_KEEP)
                            PsiphonOptions.setCdnEdgeIpsForProvider(appCtx, v.provider, mergedList.joinToString("\n"))
                            val storedPairs = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                            val mergedPairs = PsiphonConfigPure.mergeVerifiedSniPairs(
                                storedPairs, PsiphonAutoScannerPure.pairsFromVerified(listOf(v)))
                            PsiphonOptions.setVerifiedSniPairs(appCtx, PsiphonConfigPure.encodeVerifiedSniPairs(mergedPairs))
                            recordPairLatencies(appCtx, listOf(v))
                        }
                    } catch (_: Exception) {}
                    accumulated += v
                    try {
                        onProgress("تست سریع: ${accumulated.size} آی‌پی تأیید شد…",
                            "Quick test: ${accumulated.size} IPs verified…")
                    } catch (_: Exception) {}
                },
            )
        } catch (_: Exception) {
            emptyList()
        }
        if (verified.isEmpty()) {
            try {
                AppLog.append(appCtx, "psiphon",
                    "تست سریع سایفون: هیچ آی‌پی ذخیره‌شده‌ای تأیید نشد — مقادیر قبلی حفظ شد.",
                    "Psiphon quick test: no stored IP verified — previous values kept.")
            } catch (_: Exception) {
            }
            return ScanReport(verifiedAnything = false, error = "nothing verified", quick = true)
        }
        if (vpnStop()) return ScanReport(verifiedAnything = false, error = VpnScanGatePure.ERROR_VPN_ON, quick = true)
        // Final writes: the clean IPs, the merged edge IPs and
        // any BLANK SNI slot (first verified SNI per provider).
        try {
            val cleanIps = PsiphonAutoScannerPure.selectCleanIps(verified)
            if (cleanIps.isNotEmpty()) PsiphonOptions.setCleanIps(appCtx, cleanIps.joinToString(", "))
            val edgeIps = PsiphonAutoScannerPure.selectCdnEdgeIps(verified)
            if (edgeIps.isNotEmpty()) PsiphonOptions.setCdnEdgeIps(appCtx, edgeIps.joinToString("\n"))
            for (p in listOf(
                PsiphonMethodsPure.CDN_AKAMAI,
                PsiphonMethodsPure.CDN_FASTLY,
                PsiphonMethodsPure.CDN_BUNNY,
            )) {
                val firstSni = verified.filter { it.provider == p }
                    .sortedBy { it.latencyMs }.firstOrNull()?.sni?.trim().orEmpty()
                if (firstSni.isNotEmpty() && PsiphonOptionsPure.isValidSniHost(firstSni)) {
                    // v1.44 (bug 4): fills a BLANK SNI only — and
                    // records it as app-added, so a later user
                    // edit is never overwritten by a scan.
                    when (p) {
                        PsiphonMethodsPure.CDN_AKAMAI ->
                            if (akamai.isBlank()) PsiphonOptions.setSniFromScan(appCtx, p, firstSni)
                        PsiphonMethodsPure.CDN_FASTLY ->
                            if (fastly.isBlank()) PsiphonOptions.setSniFromScan(appCtx, p, firstSni)
                        PsiphonMethodsPure.CDN_BUNNY ->
                            if (bunny.isBlank()) PsiphonOptions.setSniFromScan(appCtx, p, firstSni)
                    }
                }
            }
            stampScan(appCtx)
        } catch (_: Exception) {
        }
        try {
            AppLog.append(appCtx, "psiphon",
                "تست سریع سایفون کامل شد: ${verified.size} آی‌پی از ${candidates.size} کاندید ذخیره‌شده با TLS تأیید شد.",
                "Psiphon quick test done: ${verified.size} of ${candidates.size} stored candidates verified with TLS.")
        } catch (_: Exception) {
        }
        return ScanReport(
            verifiedAnything = true,
            cleanCount = PsiphonAutoScannerPure.selectCleanIps(verified).size,
            // N for the "تست سریع شد: N آی‌پی تأیید شد" status
            // is the TOTAL verified count (a Bunny-scoped test
            // verifies Bunny edges, which selectCdnEdgeIps
            // deliberately excludes from the dial list).
            edgeCount = verified.size,
            topCleanIps = PsiphonAutoScannerPure.selectCleanIps(verified).take(3),
            quick = true,
        )
    }

    /** v1.37 (item A) — stream ONE verified edge IP into the
     *  stores AT ONCE, under [storeLock] (the merged edge list +
     *  the provider's edge list + the (IP, SNI) pair store +
     *  latencies) — the quick test's shape, now for the full and
     *  provider scans too. Log mKXh: the scan verified 94 IPs
     *  ("auto-scan: 94 of 246 candidates verified with TLS") yet
     *  the taps at 18:39:51/18:40:02 read 0 stored edge IPs —
     *  because runScan wrote the edge-IP store ONLY at completion
     *  (after the slow SNI-discovery phase) and the 30 s sync-scan
     *  budget timed out first. With this stream a tap during a
     *  scan sees the IPs verified so far. Every write logs (count
     *  + IPs) so the next device log shows each one landing.
     *  The merged store takes Akamai/Fastly-verified IPs only
     *  (the [ScanStreamPure.entersMergedStore] rule — same as
     *  [PsiphonAutoScannerPure.selectCdnEdgeIps]); the
     *  per-provider list takes every provider incl. Bunny. The
     *  stream is arrival-ordered and capped — the scan's final
     *  write still re-sorts by measured latency and re-caps, so
     *  the stream is the early (not the final) list. Nothing is
     *  written when the scan was cancelled (a VPN came up —
     *  the v1.29 rule). Never throws. */
    private fun streamVerifiedEdgeIp(
        appCtx: Context,
        v: PsiphonAutoScannerPure.VerifiedIp,
        isCancelled: () -> Boolean,
    ) {
        if (isCancelled()) return
        try {
            var mergedCount = -1
            var providerCount = -1
            synchronized(storeLock) {
                fun storedList(raw: String): List<String> = try {
                    PsiphonOptionsPure.parseCdnEdgeIps(raw)
                } catch (_: Exception) { emptyList() }
                if (ScanStreamPure.entersMergedStore(v.provider)) {
                    val merged = ScanStreamPure.mergeOne(
                        storedList(try { PsiphonOptions.cdnEdgeIps(appCtx) } catch (_: Exception) { "" }), v.ip)
                    PsiphonOptions.setCdnEdgeIps(appCtx, merged.joinToString("\n"))
                    mergedCount = merged.size
                } else {
                    mergedCount = storedList(try { PsiphonOptions.cdnEdgeIps(appCtx) } catch (_: Exception) { "" }).size
                }
                val own = ScanStreamPure.mergeOne(
                    storedList(try { PsiphonOptions.cdnEdgeIpsForProvider(appCtx, v.provider) } catch (_: Exception) { "" }), v.ip)
                PsiphonOptions.setCdnEdgeIpsForProvider(appCtx, v.provider, own.joinToString("\n"))
                providerCount = own.size
                val storedPairs = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                val mergedPairs = PsiphonConfigPure.mergeVerifiedSniPairs(
                    storedPairs, PsiphonAutoScannerPure.pairsFromVerified(listOf(v)))
                PsiphonOptions.setVerifiedSniPairs(appCtx, PsiphonConfigPure.encodeVerifiedSniPairs(mergedPairs))
                recordPairLatencies(appCtx, listOf(v))
            }
            try {
                AppLog.append(appCtx, "psiphon",
                    ScanStreamPure.writeLogLine(v.ip, v.provider, mergedCount, providerCount),
                    ScanStreamPure.writeLogLine(v.ip, v.provider, mergedCount, providerCount))
            } catch (_: Exception) {
            }
        } catch (_: Exception) {
        }
    }

    /** One provider's scan, on the calling thread. Writes only verified values. */
    private fun runProviderScan(
        appCtx: Context,
        provider: String,
        onProgress: (String, String) -> Unit,
        isCancelled: () -> Boolean = { false },
    ): ScanReport {
        val meek = try { PsiphonOptions.meekSni(appCtx) } catch (_: Exception) { "" }
        val akamai = try { PsiphonOptions.akamaiSni(appCtx) } catch (_: Exception) { "" }
        val fastly = try { PsiphonOptions.fastlySni(appCtx) } catch (_: Exception) { "" }
        val bunny = try { PsiphonOptions.bunnySni(appCtx) } catch (_: Exception) { "" }
        val configuredClean = try {
            PsiphonOptions.cleanIps(appCtx).split(',', '\n').map { it.trim() }
                .filter { it.isNotEmpty() }
        } catch (_: Exception) { emptyList() }
        val configuredCdn = try {
            PsiphonOptions.cdnEdgeIpsFor(appCtx, provider)
        } catch (_: Exception) { emptyList() }

        onProgress("در حال پیدا کردن آدرس‌های فرانت $provider…", "Resolving $provider fronting hosts…")
        val resolvedMap = try {
            // v1.19 (audit BUG-42): a provider-scoped scan must
            // not write the merged store — it returns the map only.
            // v1.25 (item 7): the scan's own pre-resolve — exempt
            // from the scanning guard (see runScan).
            preResolveFrontingHosts(appCtx, { line ->
                try {
                    AppLog.append(appCtx, "psiphon", line, line)
                } catch (_: Exception) {
                }
            }, writeMerged = false, bypassScanGuard = true)
        } catch (_: Exception) {
            emptyMap()
        }
        val resolvedIps = resolvedMap.values.flatten().distinct()

        onProgress("در حال ساخت لیست کاندیدهای $provider…", "Building the $provider candidate list…")
        val pool = try {
            PsiphonAutoScannerPure.candidatePoolForProvider(
                provider, meek, akamai, fastly, bunny,
                configuredClean, configuredCdn, resolvedIps,
            )
        } catch (_: Exception) {
            emptyList()
        }
        if (pool.isEmpty()) {
            return ScanReport(verifiedAnything = false, error = "no candidates")
        }
        onProgress(
            "در حال بررسی ${pool.size} آی‌پی $provider با TLS…",
            "TLS-checking ${pool.size} $provider IPs…",
        )
        val verified = PsiphonAutoScannerPure.verifyCandidates(pool, { c ->
            testedVerify(c.ip, c.sni, c.certTokens, { msg ->
                try { AppLog.append(appCtx, "psiphon", msg, msg) } catch (_: Exception) {}
            })
        }, isCancelled = isCancelled,
            // v1.37 (item A): stream each verified IP into the
            // stores AS SOON AS verified (merged + per-provider +
            // pairs, under the store lock, logged) — the old
            // shape wrote the provider list only at the end.
            onVerified = { v -> streamVerifiedEdgeIp(appCtx, v, isCancelled) })
        // v1.29 (item 4): a VPN came up mid-scan — write nothing.
        if (isCancelled()) return ScanReport(verifiedAnything = false, error = VpnScanGatePure.ERROR_VPN_ON)
        // v1.23 — record the verified (IP, SNI) pairs (same
        // rule as the full scan: the map is built from pairs
        // only). v1.23: the bundled asset IS the live list, so
        // it carries the US Bunny entry itself — the old
        // "bundled list carries no Bunny entry" note is gone;
        // the scan still verifies SNI HOSTS only (only a real
        // dial proves the tunnel).
        // v1.24 (Bug 2): the pair-store read-merge-write
        // is serialised on storeLock (see verifyDialPairs).
        try {
            synchronized(storeLock) {
                val stored = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                val merged = PsiphonConfigPure.mergeVerifiedSniPairs(
                    stored, PsiphonAutoScannerPure.pairsFromVerified(verified))
                PsiphonOptions.setVerifiedSniPairs(appCtx, PsiphonConfigPure.encodeVerifiedSniPairs(merged))
            }
            // v1.27 (item 4): the scan's measured latencies rank the dial map.
            recordPairLatencies(appCtx, verified)
        } catch (_: Exception) {}
        try {
            // v1.23 — the Bunny scan verifies SNI HOSTS only,
            // not servers: only a real dial proves the tunnel
            // (the bundled asset now carries the live US Bunny
            // entry itself, so no refresh is needed to dial it).
            val sniOnlyNote = provider == PsiphonMethodsPure.CDN_BUNNY
            AppLog.append(appCtx, "psiphon",
                "اسکن $provider سایفون: ${verified.size} آی‌پی از ${pool.size} کاندید با TLS تأیید شد." +
                    if (sniOnlyNote) " (فقط میزبان‌های SNI — این میزبان‌های SNI را تأیید می‌کند نه سرورهای Bunny را؛ فقط یک دایل واقعی تونل را ثابت می‌کند.)" else "",
                "Psiphon $provider scan: ${verified.size} of ${pool.size} candidates verified with TLS." +
                    if (sniOnlyNote) " (SNI hosts only — this verifies SNI hostnames, not Bunny servers; only a real dial proves the tunnel.)" else "")
        } catch (_: Exception) {
        }

        // The provider's SNI slot: a hostname counts only when TLS
        // to a verified edge IP of this provider presents the
        // provider's certificate with that SNI.
        onProgress("در حال بررسی SNI $provider…", "Verifying the $provider SNI…")
        val sniCandidates = when (provider) {
            PsiphonMethodsPure.CDN_AKAMAI ->
                listOfNotNull(akamai.trim().takeIf { it.isNotEmpty() }) +
                    PsiphonAutoScannerPure.akamaiFrontingNames(4)
            PsiphonMethodsPure.CDN_FASTLY ->
                listOfNotNull(fastly.trim().takeIf { it.isNotEmpty() }) +
                    PsiphonAutoScannerPure.FASTLY_SNI_HOSTS
            else ->
                listOfNotNull(bunny.trim().takeIf { it.isNotEmpty() }) +
                    PsiphonAutoScannerPure.BUNNY_SNI_HOSTS
        }
        val verifiedSni = verifySniHost(
            candidates = sniCandidates,
            provider = provider,
            token = if (provider == PsiphonMethodsPure.CDN_BUNNY) {
                PsiphonAutoScannerPure.BUNNY_CERT_TOKEN
            } else provider,
            verified = verified,
            resolvedMap = resolvedMap,
            extraTokens = if (provider == PsiphonMethodsPure.CDN_BUNNY) listOf("bunny") else emptyList(),
        )
        val outcome = PsiphonAutoScannerPure.fieldsFromProviderScan(provider, verified, verifiedSni)
        if (!outcome.verifiedAnything) {
            try {
                AppLog.append(appCtx, "psiphon",
                    "اسکن $provider سایفون: هیچ مقداری تأیید نشد — مقادیر قبلی حفظ شد.",
                    "Psiphon $provider scan: nothing verified — previous values kept.")
            } catch (_: Exception) {
            }
            return ScanReport(verifiedAnything = false, error = "nothing verified")
        }
        // Write ONLY this provider's verified values.
        try {
            // v1.44 (bug 4): the scan never overwrites a
            // user-entered SNI — setSniFromScan skips it (and
            // the skip is logged below by the caller).
            when (provider) {
                PsiphonMethodsPure.CDN_AKAMAI -> outcome.sni?.let { PsiphonOptions.setSniFromScan(appCtx, provider, it) }
                PsiphonMethodsPure.CDN_FASTLY -> outcome.sni?.let { PsiphonOptions.setSniFromScan(appCtx, provider, it) }
                PsiphonMethodsPure.CDN_BUNNY -> outcome.sni?.let { PsiphonOptions.setSniFromScan(appCtx, provider, it) }
            }
            if (outcome.edgeIps.isNotEmpty()) {
                PsiphonOptions.setCdnEdgeIpsForProvider(appCtx, provider, outcome.edgeIps.joinToString("\n"))
            }
        } catch (_: Exception) {
        }
        return ScanReport(
            verifiedAnything = true,
            cleanCount = 0,
            edgeCount = outcome.edgeIps.size,
            meekSni = null,
            akamaiSni = if (provider == PsiphonMethodsPure.CDN_AKAMAI) outcome.sni else null,
            fastlySni = if (provider == PsiphonMethodsPure.CDN_FASTLY) outcome.sni else null,
            topCleanIps = outcome.edgeIps.take(3),
        )
    }

    private fun runScan(
        appCtx: Context,
        onProgress: (String, String) -> Unit,
        isCancelled: () -> Boolean = { false },
    ): ScanReport {
        val meek = try { PsiphonOptions.meekSni(appCtx) } catch (_: Exception) { "" }
        val akamai = try { PsiphonOptions.akamaiSni(appCtx) } catch (_: Exception) { "" }
        val fastly = try { PsiphonOptions.fastlySni(appCtx) } catch (_: Exception) { "" }
        val bunny = try { PsiphonOptions.bunnySni(appCtx) } catch (_: Exception) { "" }
        val configuredClean = try {
            PsiphonOptions.cleanIps(appCtx).split(',', '\n').map { it.trim() }
                .filter { it.isNotEmpty() }
        } catch (_: Exception) { emptyList() }
        val configuredCdn = try {
            PsiphonOptionsPure.parseCdnEdgeIps(PsiphonOptions.cdnEdgeIps(appCtx))
        } catch (_: Exception) { emptyList() }

        onProgress("در حال پیدا کردن آدرس‌های فرانت…", "Resolving fronting hosts…")
        val resolvedMap = try {
            // v1.25 (item 7): the scan's own pre-resolve — exempt
            // from the scanning guard, or this call always returns
            // empty (the scan sets scanning=true before it runs).
            preResolveFrontingHosts(appCtx, { line ->
                try {
                    AppLog.append(appCtx, "psiphon", line, line)
                } catch (_: Exception) {
                }
            }, bypassScanGuard = true)
        } catch (_: Exception) {
            emptyMap()
        }
        val resolvedIps = resolvedMap.values.flatten().distinct()

        onProgress("در حال ساخت لیست کاندیدها…", "Building the candidate list…")
        val pool = try {
            PsiphonAutoScannerPure.candidatePool(
                meek, akamai, fastly, configuredClean, configuredCdn, resolvedIps,
                bunnySni = bunny,
            )
        } catch (_: Exception) {
            emptyList()
        }
        try {
            AppLog.append(appCtx, "psiphon",
                "اسکن خودکار سایفون: ${pool.size} آی‌پی کاندید (آکامای/فستلی/کلادفلر + مقادیر فعلی).",
                "Psiphon auto-scan: ${pool.size} candidate IPs (Akamai/Fastly/Cloudflare + current values).")
        } catch (_: Exception) {
        }
        if (pool.isEmpty()) {
            return ScanReport(verifiedAnything = false, error = "no candidates")
        }

        onProgress(
            "در حال بررسی ${pool.size} آی‌پی با TLS…",
            "TLS-checking ${pool.size} IPs…",
        )
        val verified = PsiphonAutoScannerPure.verifyCandidates(
            pool,
            { c -> testedVerify(c.ip, c.sni, c.certTokens, { msg ->
                try { AppLog.append(appCtx, "psiphon", msg, msg) } catch (_: Exception) {}
            }) },
            isCancelled = isCancelled,
            // v1.37 (item A): stream each verified IP into the
            // stores AS SOON AS verified (merged + per-provider +
            // pairs, under the store lock, logged) — the old
            // shape wrote the edge-IP store only at the end
            // (after SNI discovery), so a tap during the scan
            // read 0 (log mKXh 18:39:51/18:40:02).
            onVerified = { v -> streamVerifiedEdgeIp(appCtx, v, isCancelled) },
        )
        // v1.29 (item 4): cancelled (connect cancel / a VPN came up) — write nothing.
        if (isCancelled()) return ScanReport(verifiedAnything = false, error = "cancelled")
        try {
            AppLog.append(appCtx, "psiphon",
                "اسکن خودکار سایفون: ${verified.size} آی‌پی از ${pool.size} کاندید با TLS تأیید شد.",
                "Psiphon auto-scan: ${verified.size} of ${pool.size} candidates verified with TLS.")
        } catch (_: Exception) {
        }
        // v1.23 — record the verified (IP, SNI) pairs: the
        // preresolved map is built from these pairs ONLY
        // (hostname-proven, not range-proven). The SNI rides
        // in VerifiedIp.sni, so a pair is exactly "this IP
        // proved it serves this SNI".
        // v1.24 (Bug 2): the pair-store read-merge-write
        // is serialised on storeLock (see verifyDialPairs).
        try {
            synchronized(storeLock) {
                val stored = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                val merged = PsiphonConfigPure.mergeVerifiedSniPairs(
                    stored, PsiphonAutoScannerPure.pairsFromVerified(verified))
                PsiphonOptions.setVerifiedSniPairs(appCtx, PsiphonConfigPure.encodeVerifiedSniPairs(merged))
            }
            // v1.27 (item 4): the scan's measured latencies rank the dial map.
            recordPairLatencies(appCtx, verified)
        } catch (_: Exception) {}

        // SNI discovery: a hostname counts only when TLS to a verified
        // edge IP of its provider (else its own resolved IP) presents
        // the provider's certificate with that SNI.
        onProgress("در حال بررسی SNIها…", "Verifying the SNI hosts…")
        val verifiedMeek = verifySniHost(
            candidates = listOfNotNull(meek.trim().takeIf { it.isNotEmpty() },
                PsiphonAutoScannerPure.MEEK_SNI_HOST),
            provider = "cloudflare", token = "cloudflare",
            verified = verified, resolvedMap = resolvedMap,
        )
        val verifiedAkamai = verifySniHost(
            candidates = listOfNotNull(akamai.trim().takeIf { it.isNotEmpty() }) +
                PsiphonAutoScannerPure.akamaiFrontingNames(4),
            provider = "akamai", token = "akamai",
            verified = verified, resolvedMap = resolvedMap,
        )
        val verifiedFastly = verifySniHost(
            candidates = listOfNotNull(fastly.trim().takeIf { it.isNotEmpty() }) +
                PsiphonAutoScannerPure.FASTLY_SNI_HOSTS,
            provider = "fastly", token = "fastly",
            verified = verified, resolvedMap = resolvedMap,
        )
        // v1.14: Bunny's SNI slot — same gate as the other providers
        // (a real TLS handshake to a verified Bunny edge, or the
        // host's own resolved IP, presenting a Bunny cert). The
        // candidates are the user's configured SNI first, then the
        // BUNNY_SNI_HOSTS candidates (see their KDoc — device-unproven).
        val verifiedBunny = verifySniHost(
            candidates = listOfNotNull(bunny.trim().takeIf { it.isNotEmpty() }) +
                PsiphonAutoScannerPure.BUNNY_SNI_HOSTS,
            provider = "bunny", token = PsiphonAutoScannerPure.BUNNY_CERT_TOKEN,
            verified = verified, resolvedMap = resolvedMap,
            extraTokens = listOf("bunny"),
        )

        val outcome = PsiphonAutoScannerPure.fieldsFromScan(
            verified, verifiedMeek, verifiedAkamai, verifiedFastly,
            // v1.19 (audit BUG-44): the user's clean-IP setting
            // caps the scan's clean-IP list (was hardcoded 10).
            maxCleanIps = try { PsiphonOptions.cleanIpMax(appCtx) } catch (_: Exception) { PsiphonAutoScannerPure.CLEAN_IP_KEEP },
        )
        if (!outcome.verifiedAnything) {
            try {
                AppLog.append(appCtx, "psiphon",
                    "اسکن خودکار سایفون: هیچ مقداری تأیید نشد — مقادیر قبلی حفظ شد.",
                    "Psiphon auto-scan: nothing verified — previous values kept.")
            } catch (_: Exception) {
            }
            return ScanReport(verifiedAnything = false, error = "nothing verified")
        }

        if (isCancelled()) return ScanReport(verifiedAnything = false, error = "cancelled")
        // Write ONLY the verified fields; anything unverified keeps
        // its previous value (never overwritten with an unverified one).
        // v1.44 (bug 4): the scan never overwrites a user-entered
        // SNI — setSniFromScan skips it; the user's value is
        // replaced only by his own edit or the v1.39 prompt flow.
        try {
            outcome.meekSni?.let { PsiphonOptions.setSniFromScan(appCtx, "meek", it) }
            outcome.akamaiSni?.let { PsiphonOptions.setSniFromScan(appCtx, PsiphonMethodsPure.CDN_AKAMAI, it) }
            outcome.fastlySni?.let { PsiphonOptions.setSniFromScan(appCtx, PsiphonMethodsPure.CDN_FASTLY, it) }
            verifiedBunny?.let { PsiphonOptions.setSniFromScan(appCtx, PsiphonMethodsPure.CDN_BUNNY, it) }
            if (outcome.cdnEdgeIps.isNotEmpty()) {
                PsiphonOptions.setCdnEdgeIps(appCtx, outcome.cdnEdgeIps.joinToString("\n"))
            }
            // v1.16 (item 7): the full scan ALSO fills the
            // per-provider lists. Before this, they were
            // written only by runProviderScan — which nothing
            // ever called with a specific provider — so the
            // Akamai / Fastly / Bunny Edge IPs rows always
            // showed "—" while the merged list had IPs.
            // Partitioned from the same verified set, so the
            // verified-only rule holds for every list.
            PsiphonAutoScannerPure.partitionVerifiedByProvider(verified)
                .forEach { (provider, ips) ->
                    PsiphonOptions.setCdnEdgeIpsForProvider(appCtx, provider, ips.joinToString("\n"))
                }
            if (outcome.cleanIps.isNotEmpty()) {
                PsiphonOptions.setCleanIps(appCtx, outcome.cleanIps.joinToString(", "))
            }
            // v1.19 (audit BUG-47): stamp the scan — the connect
            // line logs the lists' age and a re-scan is due past 24 h.
            stampScan(appCtx)
            // v1.19 (audit BUG-44): the "auto" provider pick is no
            // longer stored — the key/getter are deleted (dead
            // option); the config always re-reads the per-provider
            // lists, so a stale pick could never point a dial at
            // an unverified edge anyway.
        } catch (_: Exception) {
        }
        val top = outcome.cleanIps.take(3)
        try {
            AppLog.append(appCtx, "psiphon",
                "اسکن خودکار سایفون کامل شد: ${outcome.cleanIps.size} آی‌پی تمیز، " +
                    "${outcome.cdnEdgeIps.size} آی‌پی لبهٔ CDN تأیید شد" +
                    (if (top.isNotEmpty()) "؛ بهترین‌ها: ${top.joinToString("، ")}." else "."),
                "Psiphon auto-scan done: ${outcome.cleanIps.size} clean IPs, " +
                    "${outcome.cdnEdgeIps.size} CDN edge IPs verified" +
                    (if (top.isNotEmpty()) "; best: ${top.joinToString(", ")}." else "."),
            )
        } catch (_: Exception) {
        }
        return ScanReport(
            verifiedAnything = true,
            cleanCount = outcome.cleanIps.size,
            edgeCount = outcome.cdnEdgeIps.size,
            meekSni = outcome.meekSni,
            akamaiSni = outcome.akamaiSni,
            fastlySni = outcome.fastlySni,
            topCleanIps = top,
        )
    }

    /**
     * Verify one SNI slot: try each hostname in order; a hostname
     * verifies when a real TLS handshake to a verified edge IP of its
     * provider — or, when none is verified yet, to the hostname's own
     * resolved IP — succeeds with that SNI and presents the
     * provider's certificate. Returns the first verified hostname.
     */
    private fun verifySniHost(
        candidates: List<String>,
        provider: String,
        token: String,
        verified: List<PsiphonAutoScannerPure.VerifiedIp>,
        resolvedMap: Map<String, List<String>>,
        extraTokens: List<String> = emptyList(),
    ): String? {
        val tokens = listOf(token) + extraTokens
        val edgeIps = verified.filter { it.provider == provider }
            .sortedBy { it.latencyMs }.map { it.ip }
        for (host in candidates.distinct()) {
            if (!PsiphonOptionsPure.isValidSniHost(host)) continue
            val dialIps = edgeIps + (resolvedMap[host] ?: emptyList())
            for (ip in dialIps.distinct()) {
                // v1.19 (S-11): an exact verified triple is not
                // re-verified within the hour. v1.39 (D): the
                // tested-only rule — TLS alone never admits.
                val ms = testedVerify(ip, host, tokens)
                if (ms != null) return host
            }
            // No verified edge and no resolved IP yet: resolve the
            // host itself (direct DNS) and try its own addresses.
            if (dialIps.isEmpty()) {
                val own = try {
                    PsiphonAutoScannerPure.resolveHostViaDns(host)
                } catch (_: Exception) {
                    emptyList()
                }
                for (ip in own) {
                    // v1.39 (D): tested-only — see above.
                    val ms = testedVerify(ip, host, tokens)
                    if (ms != null) return host
                }
            }
        }
        return null
    }

    /** Pre-resolve budget on the connect path (DNS is fast when it works). */
    const val PRE_RESOLVE_BUDGET_MS = 15_000L

    /** v1.27 (item 4): the connect-time pair verify's budget
     *  (was PRE_RESOLVE_BUDGET_MS, 15 s — paid before every
     *  non-fresh CDN dial). With the early stop the verify
     *  usually ends in 1–3 s. */
    const val DIAL_VERIFY_BUDGET_MS = 8_000L

    /** v1.35 (item A): the live-DNS top-up's budget (5 s) —
     *  DNS answers only, early stop at 1 verified pair per SNI. */
    const val LIVE_DNS_TOP_UP_BUDGET_MS = 5_000L

    private val latencyLock = Any()

    /** v1.27 (item 4): store the measured TLS latency of every
     *  verified pair (fresh replaces old). Main process only;
     *  never throws. */
    fun recordPairLatencies(ctx: Context, verified: List<PsiphonAutoScannerPure.VerifiedIp>) {
        val fresh = verified.filter { it.sni.isNotBlank() }.map {
            CdnFastPathPure.PairLatency(it.ip, it.sni, it.latencyMs, System.currentTimeMillis())
        }
        if (fresh.isEmpty()) return
        try {
            synchronized(latencyLock) {
                val stored = CdnFastPathPure.parseLatencies(PsiphonOptions.pairLatencies(ctx))
                PsiphonOptions.setPairLatencies(ctx,
                    CdnFastPathPure.encodeLatencies(CdnFastPathPure.mergeLatencies(stored, fresh)))
            }
        } catch (_: Exception) {}
    }
}
