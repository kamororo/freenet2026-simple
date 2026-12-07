package com.renamer

import android.content.Context
import java.net.InetAddress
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
     *  Never throws; returns the input unchanged on any error. */
    fun filterDemotedPairs(
        ctx: Context,
        pairs: List<PsiphonConfigPure.VerifiedSniPair>,
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        return try {
            val failures = readMeekFailures(ctx)
            if (failures.isEmpty() || pairs.isEmpty()) return pairs
            val groups = LinkedHashMap<String, MutableList<String>>()
            for (p in pairs) groups.getOrPut(p.sni) { ArrayList() } += p.ip
            val kept = MeekDemotionPure.keptIpsBySni(groups, failures, System.currentTimeMillis())
            pairs.filter { p -> p.ip in (kept[p.sni] ?: emptySet()) }
        } catch (_: Exception) { pairs }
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
                    val ips = resolveOneHost(host)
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
     * falls back to library DNS — never a silent fake map).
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
    ): List<PsiphonConfigPure.VerifiedSniPair> {
        val appCtx = ctx.applicationContext
        if (entries.isEmpty()) return emptyList()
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
        val snisByProvider = LinkedHashMap<String, LinkedHashSet<String>>()
        val tokensByProvider = LinkedHashMap<String, List<String>>()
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
                if (storedMatches) {
                    snis += stored
                } else if (provider == PsiphonMethodsPure.CDN_AKAMAI) {
                    snis += PsiphonAutoScannerPure.akamaiFrontingNames(2)
                }
                continue
            }
            PsiphonConfigPure.meekFrontingHostOfEntryJson(json)?.let { snis += it }
        }
        if (snisByProvider.isEmpty()) return emptyList()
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
            try { addIps(PsiphonOptions.cdnEdgeIpsForProvider(appCtx, provider)) } catch (_: Exception) {}
        }
        try { addIps(PsiphonOptions.cleanIps(appCtx)) } catch (_: Exception) {}
        try { addIps(PsiphonOptions.cdnEdgeIps(appCtx)) } catch (_: Exception) {}
        if (ips.isEmpty()) {
            try { log("Psiphon pair verify: no stored edge IPs to verify — the dial has no preresolved map") } catch (_: Exception) {}
            return emptyList()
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
        // now (existing resolveOneHost: direct DNS + system
        // fallback) and offer the answers as candidates with the
        // EXACT SNI + tokens. They are NOT trusted: they enter
        // the same verifyCandidates below, so only an answer that
        // passes the same TLS check (exact SNI + cert-token
        // match) can become a pair. Q7Hf proved this network's
        // DNS is poisoned (mirror hostnames -> 10.10.34.36) — a
        // poisoned answer fails the TLS check and never enters.
        val alreadyHave = candidates.map { "${it.ip}|${it.sni}" }.toSet()
        val resolvedBySni = LinkedHashMap<String, List<String>>()
        for ((_, snis) in snisByProvider) {
            for (sni in snis) {
                if (sni !in resolvedBySni) {
                    resolvedBySni[sni] = try { resolveOneHost(sni) } catch (_: Exception) { emptyList() }
                }
            }
        }
        val dnsExtras = try {
            PsiphonAutoScannerPure.dnsExtraCandidates(snisByProvider, tokensByProvider, resolvedBySni, alreadyHave)
        } catch (_: Exception) { emptyList() }
        if (dnsExtras.isNotEmpty()) {
            try { log("Psiphon pair verify: ${dnsExtras.size} DNS-resolved extra candidates (TLS check still applies)") } catch (_: Exception) {}
            candidates += dnsExtras
        }
        // v1.25 (item 4) — meek-failure demotion with counts +
        // decay (NOT one-strike): an IP that failed the meek dial
        // 3+ times in 24 h is dropped from this dial's candidates,
        // but each SNI keeps at least 2 IPs (floor) so a flaky
        // network can never empty the map. A single failure never
        // demotes (143.244.50.90 failed 302 then connected).
        val dialCandidates = try {
            val groups = LinkedHashMap<String, MutableList<String>>()
            for (c in candidates) groups.getOrPut(c.sni) { ArrayList() } += c.ip
            val kept = MeekDemotionPure.keptIpsBySni(groups, readMeekFailures(appCtx), System.currentTimeMillis())
            val demotedNow = candidates.count { c -> c.ip !in (kept[c.sni] ?: emptySet()) }
            if (demotedNow > 0) {
                try { log("Psiphon pair verify: $demotedNow demoted candidates held back (meek failures, floor ${MeekDemotionPure.FLOOR_PER_SNI} per SNI kept)") } catch (_: Exception) {}
            }
            candidates.filter { c -> c.ip in (kept[c.sni] ?: emptySet()) }
        } catch (_: Exception) { candidates }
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
        val verified = try {
            PsiphonAutoScannerPure.verifyCandidates(
                orderedCandidates,
                { c -> PsiphonAutoScannerPure.tlsVerify(c.ip, c.sni, c.certTokens) },
                budgetMs = budgetMs,
                isCancelled = { SimpleConnect.cancelled },
                stopWhen = { found ->
                    earlyStop && CdnFastPathPure.enoughPerSni(found.map { it.sni }, wantedSnis)
                },
            )
        } catch (_: Exception) {
            emptyList()
        }
        try { recordPairLatencies(appCtx, verified) } catch (_: Exception) {}
        try {
            log("Psiphon pair verify: ${verified.size} pairs verified in ${System.currentTimeMillis() - t0} ms " +
                "(budget ${budgetMs / 1000}s${if (earlyStop) ", early stop at ${CdnFastPathPure.EARLY_STOP_PAIRS_PER_SNI}/SNI" else ""}; " +
                "fastest ${verified.firstOrNull()?.let { "${it.ip} ${it.latencyMs} ms" } ?: "—"})")
        } catch (_: Exception) {}
        val pairs = PsiphonAutoScannerPure.pairsFromVerified(verified)
        // v1.24 (Bug 2): the pair-store read-merge-write is
        // serialised on storeLock (a scan's merge and this
        // connect-time merge can no longer interleave).
        try {
            synchronized(storeLock) {
                val stored = PsiphonConfigPure.parseVerifiedSniPairs(PsiphonOptions.verifiedSniPairs(appCtx))
                val merged = PsiphonConfigPure.mergeVerifiedSniPairs(stored, pairs)
                PsiphonOptions.setVerifiedSniPairs(appCtx, PsiphonConfigPure.encodeVerifiedSniPairs(merged))
            }
            stampPreresolve(appCtx)
        } catch (_: Exception) {}
        try {
            log("Psiphon pair verify: ${pairs.size} (IP, SNI) pairs verified for this dial " +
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

    /** One hostname: direct DNS first, system resolver as the pre-TUN fallback.
     *  v1.19 (S-12): IPv6 answers are skipped — the dial is IPv4-only
     *  (the CLI appends -4; an IPv6 seed could never be dialled). */
    private fun resolveOneHost(host: String): List<String> {
        val direct = try {
            PsiphonAutoScannerPure.resolveHostViaDns(host)
        } catch (_: Exception) {
            emptyList()
        }
        if (direct.isNotEmpty()) return direct.filter { !it.contains(':') }
        return try {
            InetAddress.getAllByName(host).map { it.hostAddress ?: "" }
                .filter { PsiphonOptionsPure.isValidIpOrCidr(it) && !it.contains(':') }.distinct()
        } catch (_: Exception) {
            emptyList()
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
            val future = scanExecutor.submit<ScanReport> { runScan(appCtx, { _, _ -> }, isCancelled) }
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
            scanning.set(false)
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
                { c -> tlsVerifyCached(c.ip, c.sni, c.certTokens) },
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
                    when (p) {
                        PsiphonMethodsPure.CDN_AKAMAI ->
                            if (akamai.isBlank()) PsiphonOptions.setAkamaiSni(appCtx, firstSni)
                        PsiphonMethodsPure.CDN_FASTLY ->
                            if (fastly.isBlank()) PsiphonOptions.setFastlySni(appCtx, firstSni)
                        PsiphonMethodsPure.CDN_BUNNY ->
                            if (bunny.isBlank()) PsiphonOptions.setBunnySni(appCtx, firstSni)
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
            PsiphonAutoScannerPure.tlsVerify(c.ip, c.sni, c.certTokens)
        }, isCancelled = isCancelled)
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
            when (provider) {
                PsiphonMethodsPure.CDN_AKAMAI -> outcome.sni?.let { PsiphonOptions.setAkamaiSni(appCtx, it) }
                PsiphonMethodsPure.CDN_FASTLY -> outcome.sni?.let { PsiphonOptions.setFastlySni(appCtx, it) }
                PsiphonMethodsPure.CDN_BUNNY -> outcome.sni?.let { PsiphonOptions.setBunnySni(appCtx, it) }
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
            { c -> PsiphonAutoScannerPure.tlsVerify(c.ip, c.sni, c.certTokens) },
            isCancelled = isCancelled,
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
        try {
            outcome.meekSni?.let { PsiphonOptions.setMeekSni(appCtx, it) }
            outcome.akamaiSni?.let { PsiphonOptions.setAkamaiSni(appCtx, it) }
            outcome.fastlySni?.let { PsiphonOptions.setFastlySni(appCtx, it) }
            verifiedBunny?.let { PsiphonOptions.setBunnySni(appCtx, it) }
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
                // re-verified within the hour.
                val ms = tlsVerifyCached(ip, host, tokens)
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
                    val ms = tlsVerifyCached(ip, host, tokens)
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
