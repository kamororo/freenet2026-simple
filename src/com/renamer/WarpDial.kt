package com.renamer

import android.content.Context
import android.os.Build
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.X509TrustManager

/** v1.32 — the per-network WARP dial (gateway IP + TLS SNI + transport).
 *
 *  WHY (log TJsa, v1.31): every MASQUE dial sent SNI www.cloudflare.com
 *  (L99) and IPv4 gateways answered connect-ip 400 on the user's networks
 *  (L79: 400=19 on 13 gateways); the pair that worked on "mci"
 *  (162.159.198.2, L135) was replayed on "wifi" and refused there
 *  (L166–L251). Field intel: Iranian ISPs block masque-h2 by SNI on IPv4;
 *  whitelisted SNIs (chatgpt.com, www.oracle.com, …) pass; IPv6 passes any
 *  SNI.
 *
 *  WHAT:
 *  - [prepareForConnect]: the network's remembered pair is dialled first
 *    with no scan at all (the fast path stays fast); with no pair for THIS
 *    network, [scan] finds one: a cheap parallel TLS-handshake pre-filter
 *    (SNI candidates × the top gateways, 2.5 s timeouts, 8 s cap, IPv6
 *    gateways too when the network has IPv6), then a real-traffic aether
 *    H2 test (connect-ip + generate_204 through SOCKS) of the top few pairs
 *    only. A winning pair stays warm (AetherBridge.holdWarmSession) so the
 *    connect attaches to it.
 *  - the pair is stored per FINE network key (NetworkProfile.currentKey):
 *    an Aptel SIM, an MCI SIM, an Irancell SIM and two Wi-Fi ISPs each get
 *    their own. The WARP identity (account + keys) is shared.
 *  - every decision is logged with the network key and the SNI. */
object WarpDial {
    private const val PREFS = "renamer_warp_dial"
    private const val KEY_PAIRS = "pairs_v132"
    private val storeLock = Any()

    /** Bumped by NetworkMonitor when the network changes while a connect is
     *  starting — the WARP connect loop restarts its dial on the new pair. */
    @Volatile var netEpoch: Int = 0
    fun noteNetworkChanged() { netEpoch++ }

    /** v1.44 (Issue 2): set by [scan] — true when the last scan
     *  was SKIPPED because a VPN was up, false when a scan
     *  actually ran. The rescan retry in SimpleConnect reads
     *  it: a skipped scan means our own attempt was still up
     *  when the rescan ran (the tap-1 failure mode). */
    @Volatile var lastScanSkipped: Boolean = false

    data class Prepared(val key: String, val gw: String, val carrier: String, val sni: String, val source: String)
    data class ScanWin(val gw: String, val sni: String, val carrier: String, val ms: Long)

    private fun log(ctx: Context, fa: String, en: String) {
        try { AppLog.append(ctx, "warp", fa, en) } catch (_: Exception) {}
    }

    // ---- store ----

    fun load(ctx: Context): Map<String, WarpDialStorePure.DialPair> = try {
        WarpDialStorePure.decode(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PAIRS, "") ?: "")
    } catch (_: Exception) { emptyMap() }

    private fun save(ctx: Context, m: Map<String, WarpDialStorePure.DialPair>) {
        try { ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PAIRS, WarpDialStorePure.encode(m)).apply() } catch (_: Exception) {}
    }

    fun remembered(ctx: Context, key: String): WarpDialStorePure.DialPair? =
        WarpDialStorePure.lookup(load(ctx), key, System.currentTimeMillis())

    fun remember(ctx: Context, key: String, gw: String, sni: String, carrier: String, why: String) {
        if (key.isBlank() || gw.isBlank() || !WarpSniPure.isValidSni(sni)) return
        val c = carrier.trim().lowercase().ifBlank { "h2" }
        synchronized(storeLock) {
            val cur = load(ctx)
            val old = cur[key]
            save(ctx, WarpDialStorePure.put(cur, key, WarpDialStorePure.DialPair(gw.trim(), sni.trim().lowercase(), c, System.currentTimeMillis())))
            if (old != null && old.gw == gw.trim() && old.sni == sni.trim().lowercase()) return
        }
        log(ctx, "جفت وارپ برای شبکهٔ «$key» ذخیره شد: $gw + SNI $sni ($c، $why).",
            "WARP dial pair remembered for network “$key”: ${WarpSniPure.pairLabel(gw, sni)} ($c, $why).")
    }

    fun forget(ctx: Context, key: String, why: String) {
        synchronized(storeLock) {
            val cur = load(ctx)
            if (!cur.containsKey(key)) return
            save(ctx, WarpDialStorePure.forget(cur, key))
        }
        log(ctx, "جفت وارپ شبکهٔ «$key» کنار گذاشته شد ($why)؛ دوباره اسکن می‌شود.",
            "WARP dial pair for network “$key” dropped ($why); it is re-scanned.")
    }

    /** Use [sni] on every MASQUE dial from now on. A change of SNI clears the
     *  in-connect 400 set (those refusals were for the OLD SNI). */
    fun applySni(sni: String) {
        val s = if (WarpSniPure.isValidSni(sni)) sni.trim().lowercase() else WarpSniPure.DEFAULT_SNI
        if (AetherCli.dialSni != s) {
            AetherCli.dialSni = s
            try { AetherBridge.clearRefusedMasque() } catch (_: Exception) {}
        }
    }

    /** The fine network key; on Wi-Fi / ethernet the ASN is looked up first
     *  when this network has none cached yet (≤ 2.5 s, once per network). */
    fun networkKey(ctx: Context): String {
        try {
            if (NetKeyPure.needsAsn(NetworkProfile.transportOf(ctx)) && NetworkProfile.cachedAsn(ctx) == null)
                NetworkProfile.resolveAsnBlocking(ctx, 2_500L)
        } catch (_: Exception) {}
        return try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
    }

    private fun ageLabel(at: Long): String {
        val s = ((System.currentTimeMillis() - at) / 1000).coerceAtLeast(0)
        return when { s < 120 -> "${s}s"; s < 7200 -> "${s / 60}m"; s < 172800 -> "${s / 3600}h"; else -> "${s / 86400}d" }
    }

    // ---- connect ----

    /** The dial for a WARP connect on the CURRENT network. Null = no pair
     *  found (the caller keeps its v1.31 gateway pick; the SNI is still set). */
    fun prepareForConnect(ctx: Context, rec: WarpFree.WarpRecord, isCancelled: () -> Boolean): Prepared? {
        val key = networkKey(ctx)
        val coarse = NetKeyPure.coarseOf(key)
        val org = NetworkProfile.lastAsnOrg.takeIf { key.contains(":as") && it.isNotBlank() }?.let { " — $it" } ?: ""
        val p = remembered(ctx, key)
        if (p != null) {
            applySni(p.sni)
            log(ctx, "شمارهٔ شبکه: «$key» (کلاس $coarse)؛ جفت ذخیره‌شدهٔ همین شبکه شماره‌گیری می‌شود: ${p.gw} + SNI ${p.sni} (${p.carrier}، ${ageLabel(p.at)} پیش).",
                "WARP dial: network key “$key” (class $coarse${LogLang.enSafe(org, "")}); remembered pair for THIS network: ${WarpSniPure.pairLabel(p.gw, p.sni)} (${p.carrier}, ${ageLabel(p.at)} old) — dialled directly, no scan.")
            return Prepared(key, p.gw, p.carrier, p.sni, "remembered")
        }
        log(ctx, "شمارهٔ شبکه: «$key» (کلاس $coarse)؛ این شبکه جفت ذخیره‌شده ندارد — اسکن SNI و آی‌پی.",
            "WARP dial: network key “$key” (class $coarse${LogLang.enSafe(org, "")}); no remembered pair for this network — scanning SNI + gateway.")
        try { AetherBridge.ensureIdentityFileForTag(ctx, "main", AetherIdentityToml.MASQUE_FILE_NAME) } catch (_: Exception) {}
        val hint = WarpDialStorePure.latestSni(load(ctx))
        val clean = try { NetworkProfile.warpCleanList(ctx, key) } catch (_: Exception) { emptyList() }
        val win = scan(ctx, key,
            sources = listOf(listOf(rec.gatewayIp), clean, AetherRungPlan.PRIORITY_GATEWAYS, WarpFree.GATEWAYS),
            lastGood = rec.gatewayIp to (hint ?: WarpSniPure.CANDIDATES.first()),
            budgetMs = WarpSniPure.CONNECT_SCAN_BUDGET_MS, isCancelled = isCancelled)
        if (win != null) {
            applySni(win.sni)
            remember(ctx, key, win.gw, win.sni, win.carrier, "SNI scan, real traffic")
            return Prepared(key, win.gw, win.carrier, win.sni, "scan")
        }
        applySni(hint ?: WarpSniPure.CANDIDATES.first())
        log(ctx, "اسکن SNI جفتی پیدا نکرد؛ اتصال با SNI ${AetherCli.dialSni} و انتخاب معمول دروازه ادامه می‌یابد.",
            "SNI scan found no pair; the connect goes on with SNI ${AetherCli.dialSni} and the usual gateway pick.")
        return null
    }

    // ---- build ----

    /** The SNI scan inside a WARP build (WarpFree fetch, before the probe
     *  ladder): the remembered pair of this network first, the fetch's
     *  survivors as gateways. Sets the SNI the ladder dials with. */
    fun scanForBuild(ctx: Context, survivors: List<String>, isCancelled: () -> Boolean): ScanWin? {
        val key = networkKey(ctx)
        val p = remembered(ctx, key)
        val hint = p?.sni ?: WarpDialStorePure.latestSni(load(ctx))
        log(ctx, "ساخت وارپ: شمارهٔ شبکه «$key»؛ اسکن SNI روی ${survivors.size} دروازهٔ پاسخ‌دهنده.",
            "WARP build: network key “$key”; SNI scan over the top of ${survivors.size} answering gateways.")
        val win = scan(ctx, key,
            sources = listOf(listOfNotNull(p?.gw), survivors, AetherRungPlan.PRIORITY_GATEWAYS, WarpFree.GATEWAYS),
            lastGood = p?.let { it.gw to it.sni },
            budgetMs = WarpSniPure.BUILD_SCAN_BUDGET_MS, isCancelled = isCancelled,
            sniHint = hint)
        if (win != null) {
            applySni(win.sni)
            remember(ctx, key, win.gw, win.sni, win.carrier, "build SNI scan")
            // the ladder orders the network's clean list first
            try { NetworkProfile.mergeWarpClean(ctx, key, win.gw) } catch (_: Exception) {}
        } else {
            applySni(hint ?: WarpSniPure.CANDIDATES.first())
            log(ctx, "ساخت وارپ: اسکن SNI جفتی پیدا نکرد؛ نردبان با SNI ${AetherCli.dialSni} ادامه می‌یابد.",
                "WARP build: the SNI scan found no pair; the ladder goes on with SNI ${AetherCli.dialSni}.")
        }
        return win
    }

    // ---- the scan ----

    private fun tlsHandshake(gw: String, sni: String, timeoutMs: Int): WarpSniPure.TlsResult {
        val t0 = System.currentTimeMillis()
        return try {
            val trustAll = object : X509TrustManager {
                override fun checkClientTrusted(c: Array<out X509Certificate>?, a: String?) {}
                override fun checkServerTrusted(c: Array<out X509Certificate>?, a: String?) {}
                override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
            }
            val sc = SSLContext.getInstance("TLS")
            sc.init(null, arrayOf(trustAll), java.security.SecureRandom())
            val sock = sc.socketFactory.createSocket() as javax.net.ssl.SSLSocket
            try {
                sock.connect(InetSocketAddress(gw, 443), timeoutMs)
                sock.soTimeout = timeoutMs
                val params = SSLParameters()
                params.serverNames = listOf(SNIHostName(sni))
                if (Build.VERSION.SDK_INT >= 29) {
                    try { params.applicationProtocols = arrayOf("h2") } catch (_: Throwable) {}
                }
                sock.sslParameters = params
                sock.startHandshake()
                val cert = sock.session.peerCertificates.firstOrNull() as? X509Certificate
                val fp = cert?.let {
                    MessageDigest.getInstance("SHA-256").digest(it.encoded).joinToString("") { b -> "%02x".format(b) }.take(16)
                } ?: ""
                WarpSniPure.TlsResult(gw, sni, true, System.currentTimeMillis() - t0, fp)
            } finally { try { sock.close() } catch (_: Exception) {} }
        } catch (_: Exception) {
            WarpSniPure.TlsResult(gw, sni, false, System.currentTimeMillis() - t0)
        }
    }

    /** One real-traffic test of (gw, sni) through aether H2. A pass keeps
     *  the session warm for the connect. */
    private fun realTest(ctx: Context, gw: String, sni: String): Pair<Boolean, String> {
        if (AetherBridge.isSessionStartInFlight()) return false to "a session start is in flight"
        val port = AetherBridge.PROBE_SOCKS_BASE
        AetherBridge.clearWarmSession()
        val t0 = System.currentTimeMillis()
        val started = AetherCli.start(ctx,
            AetherCli.buildMasqueArgs(port, gw, AetherRungPlan.H2_PORT, true, sni),
            port, WarpSniPure.PAIR_SOCKS_WAIT_MS, AetherBridge.enrollIp, { line ->
                AetherBridge.noteCliLine(line)
                if (line.contains("connect-ip status") || line.contains("tunnel validated") || line.contains("WARN") || line.contains("ERROR"))
                    log(ctx, line, line)
            }, AetherIdentityToml.MASQUE_FILE_NAME, identityTag = WarpRowPure.MAIN_TAG,
            spawnGuard = { !AetherBridge.isSessionStartInFlight() })
        if (!started) {
            val why = if (AetherCli.sawConnectIp400) "connect-ip 400" else AetherCli.lastError.take(120).ifBlank { "no SOCKS" }
            return false to why
        }
        val code = try { WarpIdentity.generate204ThroughSocks(port, WarpSniPure.PAIR_TRAFFIC_TIMEOUT_MS) } catch (_: Exception) { -1 }
        if (code == 200 || code == 204) {
            val sel = AetherCli.lastSelectedGatewayIp.ifBlank { gw }
            AetherBridge.holdWarmSession(port, sel, "h2", WarpFree.RUNG_AETHER)
            return true to "${System.currentTimeMillis() - t0}ms"
        }
        try { AetherCli.stopIfPort(port) } catch (_: Exception) {}
        return false to "tunnel up but generate_204 code $code"
    }

    fun scan(
        ctx: Context,
        key: String,
        sources: List<List<String>>,
        lastGood: Pair<String, String>?,
        budgetMs: Long,
        isCancelled: () -> Boolean,
        sniHint: String? = lastGood?.second
    ): ScanWin? {
        val t0 = System.currentTimeMillis()
        val deadline = t0 + budgetMs
        if (try { WarpIdentity.isAnyVpnOn(ctx) } catch (_: Exception) { false }) {
            lastScanSkipped = true
            log(ctx, "اسکن SNI انجام نشد: یک VPN روشن است.", "SNI scan skipped: a VPN is up (the handshakes would measure the tunnel).")
            return null
        }
        lastScanSkipped = false
        val hasV6 = NetworkProfile.networkHasGlobalV6(ctx)
        val v4 = WarpSniPure.prefilterV4Gateways(sources)
        val v6 = WarpSniPure.prefilterV6Gateways(WarpFree.GATEWAYS, hasV6)
        val snis = WarpSniPure.orderedCandidates(sniHint)
        val tasks = mutableListOf<Pair<String, String>>()
        for (g in v6) for (s in snis.take(WarpSniPure.V6_SNIS)) tasks += g to s
        for (s in snis) for (g in v4) tasks += g to s
        val pool = Executors.newFixedThreadPool(WarpSniPure.PREFILTER_THREADS) { r -> Thread(r, "sni-prefilter").apply { isDaemon = true } }
        val results = mutableListOf<WarpSniPure.TlsResult>()
        try {
            val futs: List<Pair<Pair<String, String>, Future<WarpSniPure.TlsResult>>> =
                tasks.map { t -> t to pool.submit(Callable { tlsHandshake(t.first, t.second, WarpSniPure.PREFILTER_TIMEOUT_MS) }) }
            val pfDeadline = t0 + WarpSniPure.PREFILTER_CAP_MS
            for ((t, f) in futs) {
                if (isCancelled()) break
                val left = pfDeadline - System.currentTimeMillis()
                val r = try { if (left > 0) f.get(left, TimeUnit.MILLISECONDS) else if (f.isDone) f.get() else null } catch (_: Exception) { null }
                results += r ?: WarpSniPure.TlsResult(t.first, t.second, false, WarpSniPure.PREFILTER_TIMEOUT_MS.toLong())
            }
        } finally { pool.shutdownNow() }
        if (isCancelled()) return null
        val okN = results.count { it.ok }
        val okSnis = results.filter { it.ok }.map { it.sni }.distinct()
        val failSnis = snis.filter { s -> results.none { it.sni == s && it.ok } && results.any { it.sni == s } }
        val suspect = WarpSniPure.suspectPairs(results)
        log(ctx, "پیش‌پالایش SNI روی شبکهٔ «$key»: $okN از ${results.size} دست‌دهی TLS موفق (${System.currentTimeMillis() - t0}ms)؛ IPv6 ${if (hasV6) "دارد (${v6.joinToString()})" else "ندارد"}.",
            "SNI pre-filter on network “$key”: $okN of ${results.size} TLS handshakes passed (${System.currentTimeMillis() - t0}ms) over IPv4 ${v4.joinToString()}${if (hasV6) " + IPv6 ${v6.joinToString()}" else " (no IPv6 on this network)"}; passed SNIs: ${okSnis.take(10).joinToString().ifBlank { "none" }}${if (failSnis.isNotEmpty()) "; failed: ${failSnis.take(10).joinToString()}" else ""}${if (suspect.isNotEmpty()) "; suspect (different certificate): ${suspect.take(4).joinToString { it.first + "/" + it.second }}" else ""}.")
        val plan = WarpSniPure.planRealTests(results, snis, lastGood)
        if (plan.isEmpty()) {
            log(ctx, "اسکن SNI: هیچ جفتی برای تست ترافیک نماند.", "SNI scan: no pair left for the real-traffic test.")
            return null
        }
        log(ctx, "اسکن SNI: تست ترافیک واقعی ${plan.size} جفت: ${plan.joinToString("؛ ") { it.first + " + " + it.second }}.",
            "SNI scan: real-traffic test of ${plan.size} pair(s), in order: ${plan.joinToString("; ") { WarpSniPure.pairLabel(it.first, it.second) }}.")
        for ((gw, sni) in plan) {
            if (isCancelled()) return null
            if (System.currentTimeMillis() > deadline) {
                log(ctx, "اسکن SNI: بودجه (${budgetMs / 1000}s) تمام شد.", "SNI scan: budget (${budgetMs / 1000}s) reached.")
                break
            }
            val tt = System.currentTimeMillis()
            val (ok, why) = realTest(ctx, gw, sni)
            if (ok) {
                log(ctx, "[✓] اسکن SNI: $gw + SNI $sni ترافیک واقعی را رد کرد ($why)؛ شبکهٔ «$key».",
                    "[✓] SNI scan: ${WarpSniPure.pairLabel(gw, sni)} passed real traffic ($why) on network “$key” — chosen.")
                return ScanWin(gw, sni, "h2", System.currentTimeMillis() - tt)
            }
            log(ctx, "[✗] اسکن SNI: $gw + SNI $sni — $why.", "[✗] SNI scan: ${WarpSniPure.pairLabel(gw, sni)} — $why.")
        }
        return null
    }
}

/** v1.32 — the record a connect dials with: the chosen gateway, and on the
 *  aether rung the chosen transport (a scanned pair is H2 — the warm
 *  session it left is attached only when the carrier matches). */
object WarpDialApply {
    fun recFor(rec: WarpFree.WarpRecord, gw: String, carrier: String?): WarpFree.WarpRecord {
        val c = carrier?.trim()?.lowercase()
        return if (rec.rung == WarpFree.RUNG_AETHER && (c == "h2" || c == "h3"))
            rec.copy(gatewayIp = gw, alpn = c) else rec.copy(gatewayIp = gw)
    }
}
