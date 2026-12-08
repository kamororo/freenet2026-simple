package com.renamer

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * v1.11 PSIPHON AUTO-SCANNER — pure form (no android.* imports, JVM-testable).
 *
 * WHY (device log https://pb.echo-333.workers.dev/3bFt, 2026-12-05 14:30-14:34):
 * every fronted-meek dial died at DNS — 55x "resolve a*.akamai.net /
 * *.sni.global.fastly.net ... resolve canceled", DNS metrics
 * "resolves 2 | hit 0 | req v4/v6 5/0 | resp 0/0" (then 0/0/0/0 on the
 * second run), final verdict "No Psiphon method connected on this
 * network". The dials happen (rung A, SOCKS 10808 up, tactics
 * requested); DNS kills them. Two compounding causes:
 *
 *  1. THE TUN GOES UP BEFORE PSIPHON DIALS (log "TUN created before
 *     Psiphon (fd=149/137)") and captures DNS into a bridge with no
 *     upstream yet. The TUN worker fixes the ordering; THIS file makes
 *     the dial independent of in-TUN DNS (see [PsiphonAutoScanner]).
 *  2. THE v1.9 PRERESOLVED WIRING COULD NEVER FIRE. [PsiphonConfig]
 *     wrote clean + CDN-edge IPs under the key "akamai" as bare IPs.
 *     MLM's measured shape (PsiphonCleanIps.kt:48, :361-379;
 *     TunnelVpnService.kt:280, :778-795) is different in BOTH halves:
 *     the map is keyed by the CDN's PROVIDER ID — Akamai
 *     BACEC04E64813F2B, Fastly 089D05B86ACE8D3B — and the values are
 *     single-host CIDRs (ip + "/32" / "/128"), with
 *     DNSResolverPreresolvedIPAddressProbability 1.0. A key no entry
 *     ever looks up, holding values that are not CIDRs, is silently
 *     ignored — so the library fell back to live DNS for every
 *     fronting domain, which is exactly what the 3bFt log shows.
 *     [configCidrs] is the corrected shape; [PsiphonConfig] calls it.
 *
 * VERIFICATION RULE (standing, from MLM's tlsTest): a candidate counts
 * as verified ONLY after a real TLS handshake with its SNI succeeds
 * AND the presented certificate is the provider's (cert subject/SANs
 * contain the provider token). TCP-only answers do not count. The
 * scanner never writes unverified values (see [fieldsFromScan]).
 *
 * MLM's own measurement (PsiphonCleanIps.kt header) is the honest
 * limit: IPv4 edges answer TLS and carry nothing — only a real
 * Psiphon tunnel through the address proves it carries traffic.
 * TLS verification is the discovery gate (it finds usable edges);
 * the dial itself is the final proof. Nothing here claims otherwise.
 */
object PsiphonAutoScannerPure {

    // ---------- provider IDs (MLM PsiphonCleanIps.PROVIDERS) ----------
    /** Psiphon's own id for Akamai — the preresolved-map key. */
    const val AKAMAI_PROVIDER_ID = "BACEC04E64813F2B"
    /** Psiphon's own id for Fastly — the preresolved-map key. */
    const val FASTLY_PROVIDER_ID = "089D05B86ACE8D3B"
    /**
     * v1.22 — Psiphon's own id for Bunny (b-cdn.net).
     * VERIFIED from Psiphon's live server list, fetched
     * 2026-12-06 ~15:10 Tehran
     * (https://s3.amazonaws.com/psiphon/web/iohq-waa4-q4dt/server_list_compressed,
     * 361,220 B compressed → 475 entries): entry #125 carries
     * frontingProviderID 6B25149BBD58DBA0 with
     * meekFrontingDomain "b-cdn.net" and meekFrontingHost
     * "zinink-licent-reasing.b-cdn.net" (US, FRONTED-MEEK /
     * FRONTED-MEEK-TACTICS / FRONTED-MEEK-HTTP, signed). v1.23:
     * the bundled asset IS that live list (475 entries), so
     * the Bunny entry ships with the app — no refresh is
     * needed to dial Bunny any more (the on-device refresh
     * stays only as a best-effort fallback). v1.39: the bundle
     * was replaced by the fresh 2026-12-08 snapshot (479
     * entries; the Bunny entry is now
     * "forsonic-sprine-disual.b-cdn.net", CA).
     * The same fetch also found a Cloudflare-fronted entry
     * (#121, 3DAEA135DE39F57F, cdnjs.cloudflare.com, US) —
     * recorded, no picker change (auto/edge already dial it).
     */
    const val BUNNY_PROVIDER_ID = "6B25149BBD58DBA0"
    /** Psiphon's own id for Cloudflare (cdnjs.cloudflare.com) — the live list's #121 entry. */
    const val CLOUDFLARE_PROVIDER_ID = "3DAEA135DE39F57F"

    /** The CDN provider name ("akamai" / "fastly" / "bunny" /
     *  "cloudflare") for a fronting provider ID, or null. */
    fun providerNameForFrontingProviderId(providerId: String): String? = when (providerId.uppercase()) {
        AKAMAI_PROVIDER_ID -> PsiphonMethodsPure.CDN_AKAMAI
        FASTLY_PROVIDER_ID -> PsiphonMethodsPure.CDN_FASTLY
        BUNNY_PROVIDER_ID -> PsiphonMethodsPure.CDN_BUNNY
        CLOUDFLARE_PROVIDER_ID -> "cloudflare"
        else -> null
    }

    /** The cert tokens a TLS verification must accept for a
     *  fronting provider ID (the token the provider's edge
     *  cert carries). Empty when the ID is unknown — the
     *  caller then verifies nothing for it. */
    fun certTokensForFrontingProviderId(providerId: String): List<String> = when (providerId.uppercase()) {
        AKAMAI_PROVIDER_ID -> listOf("akamai")
        FASTLY_PROVIDER_ID -> listOf("fastly")
        BUNNY_PROVIDER_ID -> listOf(PsiphonAutoScannerPure.BUNNY_CERT_TOKEN, "bunny")
        CLOUDFLARE_PROVIDER_ID -> listOf("cloudflare")
        else -> emptyList()
    }

    /** Exactly 10 clean IPs are kept (user order 2026-12-05). */
    const val CLEAN_IP_KEEP = 10
    /** CDN edge IPs kept (the full verified edge set, capped). */
    const val CDN_EDGE_KEEP = 40
    /** v1.24 (Bug 2) — the quick test's wall-clock budget:
     *  the user asked for the scan fields to fill "fast"
     *  (تست سریع) — 10 s of stored-IP verification, then the
     *  fields already show values while the full scan runs. */
    const val QUICK_TEST_BUDGET_MS = 10_000L
    /** v1.24 (Bug 2) — the quick test verifies at most this
     *  many stored candidates (fastest-first order is kept
     *  by the caller's list order; the cap is enforced in
     *  [quickTestCandidates]). */
    const val QUICK_TEST_CANDIDATE_CAP = 40

    /** TLS handshake budget per candidate (MLM tlsTest: 4000 ms). */
    const val TLS_TIMEOUT_MS = 4_000
    /** Direct-DNS budget per query. */
    const val DNS_TIMEOUT_MS = 2_000

    // ---------- fronting hostnames (MLM PsiphonCleanIps.PROVIDERS) ----------

    /** UAC/MLM meek front: the SNI Psiphon's meek front answers to. */
    const val MEEK_SNI_HOST = PsiphonConfigPure.MEEK_SNI_CLOUDFLARE // "cdnjs.cloudflare.com"

    /** Fastly SNI hosts Psiphon itself dials (log 3bFt: j/k.sni.global.fastly.net). */
    val FASTLY_SNI_HOSTS: List<String> = listOf(
        "j.sni.global.fastly.net", "k.sni.global.fastly.net",
        "l.sni.global.fastly.net", "m.sni.global.fastly.net",
    )

    /**
     * v1.14 — Bunny SNI candidates for TLS verification. Bunny has
     * NO entry in MahsaNG at all (spec §4) and no documented
     * Psiphon fronting hostname, so these are CANDIDATES, not
     * copied values: *.b-cdn.net IS BunnyCDN's pull-zone domain
     * by definition (any such host is served by Bunny edges), and
     * both names below are real, public Bunny pull-zone hosts
     * (TMDB's image hosts). They are TLS-PROBE hostnames only —
     * the scanner never sends an HTTP request to them; the
     * handshake + the "b-cdn" cert-token check is the gate, and
     * a failed check writes nothing. Device-unproven (the VM
     * blocks direct TLS outright, so no SNI default could be
     * verified here); the user-configured Bunny SNI, when set,
     * is always tried first. If neither candidate verifies on
     * device, the Bunny scan verifies nothing and writes nothing.
     */
    val BUNNY_SNI_HOSTS: List<String> = listOf(
        "tmdb-image-prod.b-cdn.net", "tmdb-web-image-prod.b-cdn.net",
    )
    /** Cert token for Bunny edges (a Bunny pull-zone cert's SANs contain b-cdn.net). */
    const val BUNNY_CERT_TOKEN = "b-cdn"

    private val AKAMAI_NAME_MID: List<String> = listOf("b", "d", "g", "g2", "na", "r", "w7")

    /**
     * Psiphon's own Akamai fronting names: a([1-9]|1[0-9])([0-9]{2}).
     * (dsc)?(b|d|g|g2|na|r|w7).akamai.net (MLM PsiphonCleanIps).
     * [seed] >= 0 makes the sequence deterministic (the JVM suite
     * pins the shape with a fixed seed); a negative seed uses a
     * fresh random sequence (device scans).
     */
    fun akamaiFrontingNames(count: Int, seed: Long = -1L): List<String> {
        val rnd = if (seed >= 0) java.util.Random(seed) else SecureRandom()
        val out = LinkedHashSet<String>()
        var guard = 0
        while (out.size < count && guard++ < count * 20) {
            val num = 100 + rnd.nextInt(1900)
            val dsc = if (rnd.nextBoolean()) "dsc" else ""
            val mid = AKAMAI_NAME_MID[rnd.nextInt(AKAMAI_NAME_MID.size)]
            out += "a$num.$dsc$mid.akamai.net"
        }
        return out.toList()
    }

    /**
     * Every hostname a dial may need resolved BEFORE any TUN exists:
     * the configured SNI values, the well-known meek/Fastly fronts,
     * and a sample of generated Akamai fronting names (the a*.akamai.net
     * names the log shows the library resolving). The per-tactics names
     * are only known after a tactics fetch, so generated names stand in
     * for them — resolving a handful up front seeds the edge-IP pool
     * the preresolved map then hands to the dial.
     */
    fun frontingHostnames(
        meekSni: String,
        akamaiSni: String,
        fastlySni: String,
        akamaiNames: Int = 4,
        seed: Long = -1L,
        bunnySni: String = "",
    ): List<String> {
        val out = LinkedHashSet<String>()
        for (h in listOf(meekSni.trim(), akamaiSni.trim(), fastlySni.trim(), bunnySni.trim())) {
            if (h.isNotEmpty() && PsiphonOptionsPure.isValidSniHost(h)) out += h
        }
        out += MEEK_SNI_HOST
        out += FASTLY_SNI_HOSTS
        out += akamaiFrontingNames(akamaiNames, seed)
        return out.toList()
    }

    // ---------- DNS wire codec (direct DNS, no system resolver) ----------

    /** One DNS A/AAAA query for [hostname] ([qtype] 1 = A, 28 = AAAA). */
    fun buildDnsQuery(hostname: String, id: Int, qtype: Int = 1): ByteArray {
        val out = ByteArrayOutputStream()
        fun u16(v: Int) { out.write(v shr 8); out.write(v and 0xFF) }
        u16(id and 0xFFFF)
        u16(0x0100) // recursion desired
        u16(1); u16(0); u16(0); u16(0) // QD=1, AN=NS=AR=0
        for (label in hostname.split('.')) {
            out.write(label.length)
            out.write(label.toByteArray(Charsets.US_ASCII))
        }
        out.write(0)
        u16(qtype); u16(1) // QTYPE, QCLASS IN
        return out.toByteArray()
    }

    /** Skip one DNS name at [pos] (labels and/or compression pointers). */
    private fun skipName(bytes: ByteArray, pos: Int): Int {
        var p = pos
        var jumps = 0
        while (p < bytes.size) {
            val len = bytes[p].toInt() and 0xFF
            if (len == 0) return p + 1
            if (len and 0xC0 == 0xC0) {
                // Compression pointer: the name ends here (2 bytes);
                // the target is followed only for reading, never for
                // skipping — one jump is enough for a skip.
                if (jumps++ > 8 || p + 1 >= bytes.size) return bytes.size
                return p + 2
            }
            p += 1 + len
        }
        return bytes.size
    }

    private fun u16(bytes: ByteArray, pos: Int): Int =
        ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)

    /**
     * Parse a DNS response: the A + AAAA answers, in order. Returns
     * empty when the id does not match, the packet is truncated, or
     * there are no address answers. Pure (the JVM suite pins it
     * against a canned response and a local UDP server).
     */
    fun parseDnsResponse(bytes: ByteArray, expectedId: Int): List<String> {
        if (bytes.size < 12) return emptyList()
        if (u16(bytes, 0) != (expectedId and 0xFFFF)) return emptyList()
        val qd = u16(bytes, 4)
        val an = u16(bytes, 6)
        var p = 12
        repeat(qd) {
            p = skipName(bytes, p)
            p += 4 // QTYPE + QCLASS
            if (p > bytes.size) return emptyList()
        }
        val out = ArrayList<String>()
        repeat(an) {
            if (p >= bytes.size) return out
            p = skipName(bytes, p)
            if (p + 10 > bytes.size) return out
            val type = u16(bytes, p)
            val rdLen = u16(bytes, p + 8)
            p += 10
            if (p + rdLen > bytes.size) return out
            when (type) {
                1 -> if (rdLen == 4) {
                    out += bytes.slice(p until p + 4)
                        .joinToString(".") { (it.toInt() and 0xFF).toString() }
                }
                28 -> if (rdLen == 16) {
                    val groups = (0 until 8).map { i ->
                        "%x".format(u16(bytes, p + i * 2))
                    }
                    out += groups.joinToString(":")
                }
            }
            p += rdLen
        }
        return out
    }

    /**
     * Resolve [hostname] with a DNS query sent DIRECTLY to a literal
     * resolver IP (UDP) — never the system resolver, so the answer
     * does not depend on in-TUN DNS. Tries each server in turn, A then
     * AAAA. Returns the addresses, or empty when nothing answered.
     * No live network is needed for the unit test: the JVM suite
     * points this at a local UDP server.
     */
    fun resolveHostViaDns(
        hostname: String,
        dnsServers: List<String> = listOf("1.1.1.1", "8.8.8.8"),
        timeoutMs: Int = DNS_TIMEOUT_MS,
        port: Int = 53,
    ): List<String> {
        if (!PsiphonOptionsPure.isValidSniHost(hostname)) return emptyList()
        val rnd = SecureRandom()
        for (server in dnsServers) {
            for (qtype in listOf(1, 28)) {
                val id = rnd.nextInt(0xFFFF)
                val query = buildDnsQuery(hostname, id, qtype)
                try {
                    DatagramSocket().use { sock ->
                        sock.soTimeout = timeoutMs
                        sock.connect(InetSocketAddress(server, port))
                        sock.send(DatagramPacket(query, query.size))
                        val buf = ByteArray(2048)
                        val resp = DatagramPacket(buf, buf.size)
                        sock.receive(resp)
                        val ips = parseDnsResponse(
                            resp.data.copyOf(resp.length), id)
                        if (ips.isNotEmpty()) return ips
                    }
                } catch (_: Exception) {
                    // Next server / qtype.
                }
            }
        }
        return emptyList()
    }

    // ---------- TLS verification (the ONLY verdict that counts) ----------

    /** Any certificate: what is checked is WHOSE it is, not whether
     *  this phone trusts it (MLM tlsTest's trustAll, verbatim idea). */
    private val trustAll = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
    private val tlsFactory by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustAll), SecureRandom())
        }.socketFactory
    }

    /** The certificate is the provider's: subject or SANs contain [token]. */
    fun certMatchesProvider(cert: X509Certificate?, token: String): Boolean {
        if (cert == null) return false
        val names = (cert.subjectX500Principal?.name.orEmpty()) + " " +
            runCatching {
                cert.subjectAlternativeNames?.joinToString(" ") {
                    it.getOrNull(1)?.toString().orEmpty()
                }
            }.getOrNull().orEmpty()
        return names.contains(token, ignoreCase = true)
    }

    /** The certificate is the provider's: subject or SANs contain [token]. */
    fun isProviderCert(socket: SSLSocket, token: String): Boolean {
        return try {
            val cert = socket.session.peerCertificates.firstOrNull() as? X509Certificate
            certMatchesProvider(cert, token)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * The real TLS handshake: TCP to [ip]:[port], then TLS with [sni]
     * as the SNI. Returns the handshake latency in ms when the
     * handshake succeeds AND the certificate is the provider's
     * ([certToken] — "akamai" / "fastly" / "cloudflare" / "b-cdn");
     * null otherwise (no answer, not TLS, wrong certificate). A
     * TCP-only answer never returns non-null — that is the whole
     * point. The socket is direct ([Proxy.NO_PROXY], MLM tlsTest)
     * so no proxy or VPN leg can answer for the edge.
     * The [certTokens] overload accepts ANY of the tokens (a Bunny
     * edge answers "b-cdn" for a *.b-cdn.net SNI and "bunny" for a
     * Bunny-owned hostname the user configured as their SNI).
     */
    fun tlsVerify(
        ip: String,
        sni: String,
        certToken: String,
        timeoutMs: Int = TLS_TIMEOUT_MS,
        port: Int = 443,
    ): Long? = tlsVerify(ip, sni, listOf(certToken), timeoutMs, port)

    fun tlsVerify(
        ip: String,
        sni: String,
        certTokens: List<String>,
        timeoutMs: Int = TLS_TIMEOUT_MS,
        port: Int = 443,
    ): Long? {
        if (!PsiphonOptionsPure.isValidIpOrCidr(ip) || ip.contains('/')) return null
        if (!PsiphonOptionsPure.isValidSniHost(sni)) return null
        if (certTokens.isEmpty()) return null
        val t0 = System.nanoTime()
        val raw = Socket(Proxy.NO_PROXY)
        return try {
            raw.use {
                raw.connect(InetSocketAddress(InetAddress.getByName(ip), port), timeoutMs)
                raw.soTimeout = timeoutMs
                (tlsFactory.createSocket(raw, sni, port, true) as SSLSocket).use { s ->
                    s.sslParameters = s.sslParameters.apply {
                        serverNames = listOf(SNIHostName(sni))
                    }
                    s.startHandshake()
                    val cert = try {
                        s.session.peerCertificates.firstOrNull() as? X509Certificate
                    } catch (_: Exception) {
                        null
                    }
                    if (cert != null && certTokens.any { certMatchesProvider(cert, it) }) {
                        (System.nanoTime() - t0) / 1_000_000L
                    } else null
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    fun meekProbe(ip: String, sni: String, timeoutMs: Int = MEEK_PROBE_TIMEOUT_MS): Int? {
        if (!PsiphonOptionsPure.isValidIpOrCidr(ip) || ip.contains('/')) return null
        if (!PsiphonOptionsPure.isValidSniHost(sni)) return null
        val raw = Socket(Proxy.NO_PROXY)
        return try {
            raw.use {
                raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeoutMs)
                raw.soTimeout = timeoutMs
                (tlsFactory.createSocket(raw, sni, 443, true) as SSLSocket).use { s ->
                    s.sslParameters = s.sslParameters.apply {
                        serverNames = listOf(SNIHostName(sni))
                    }
                    s.startHandshake()
                    val out = s.outputStream
                    out.write(
                        "GET / HTTP/1.1\r\nHost: $sni\r\nConnection: close\r\n\r\n"
                            .toByteArray(Charsets.US_ASCII),
                    )
                    out.flush()
                    val buf = ByteArray(256)
                    val n = s.inputStream.read(buf)
                    if (n <= 0) null else {
                        val first = String(buf, 0, n, Charsets.US_ASCII)
                            .lineSequence().firstOrNull() ?: ""
                        Regex("HTTP/\\S+\\s+(\\d{3})").find(first)
                            ?.groupValues?.getOrNull(1)?.toIntOrNull()
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** v1.44 (bug 3a) — the REAL path test for an Akamai pair:
     *  the meek-probe (TLS + GET /) proves only that the
     *  edge answers HTTP; it never proves a Psiphon tunnel can
     *  be established through it (SEQb: pairs admitted with
     *  HTTP 400 then stayed silent after TLS in the dial). This
     *  sends the request shape a real meek client sends at
     *  session start — a POST with a meek Content-Type — and
     *  returns the edge's HTTP status. A meek handler answers
     *  200 (session accepted) or 400 (payload rejected by the
     *  meek handler); a non-meek host answers 404 / 405 / 403 /
     *  502 or nothing. Null = no answer. See
     *  AkamaiSessionProbePure.meekSessionOk for the admit set. */
    fun meekSessionProbe(ip: String, sni: String, timeoutMs: Int = MEEK_PROBE_TIMEOUT_MS): Int? {
        if (!PsiphonOptionsPure.isValidIpOrCidr(ip) || ip.contains('/')) return null
        if (!PsiphonOptionsPure.isValidSniHost(sni)) return null
        val raw = Socket(Proxy.NO_PROXY)
        return try {
            raw.use {
                raw.connect(InetSocketAddress(InetAddress.getByName(ip), 443), timeoutMs)
                raw.soTimeout = timeoutMs
                (tlsFactory.createSocket(raw, sni, 443, true) as SSLSocket).use { s ->
                    s.sslParameters = s.sslParameters.apply {
                        serverNames = listOf(SNIHostName(sni))
                    }
                    s.startHandshake()
                    val out = s.outputStream
                    val body = ByteArray(16) // a malformed meek payload — the handler's answer is the signal
                    out.write(
                        ("POST / HTTP/1.1\r\nHost: $sni\r\nContent-Type: application/octet-stream\r\n" +
                            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n")
                            .toByteArray(Charsets.US_ASCII),
                    )
                    out.write(body)
                    out.flush()
                    val buf = ByteArray(256)
                    val n = s.inputStream.read(buf)
                    if (n <= 0) null else {
                        val first = String(buf, 0, n, Charsets.US_ASCII)
                            .lineSequence().firstOrNull() ?: ""
                        Regex("HTTP/\\S+\\s+(\\d{3})").find(first)
                            ?.groupValues?.getOrNull(1)?.toIntOrNull()
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * v1.39 (D) — the real meek-protocol / HTTPS probe: an HTTPS
     * GET to the edge IP with the fronting SNI as the TLS SNI and
     * the Host header. Returns the HTTP status code, or null when
     * the edge does not answer as the fronted host. A bare GET to
     * a fronted meek endpoint returns a 404/403 — that IS a valid
     * meek response (the server answered AS the fronted host);
     * what matters is that the edge answered at all on the meek
     * path. Bare-TLS alone never admits a pair any more (see
     * [TestedAdmissionPure]): BA26's 151.101.130.107 was
     * TLS-verified and then carried 0 bytes. A tunnel that
     * carried bytes both ways is the other admission path (the
     * connect side records it, [TestedAdmissionPure]).
     */
    const val MEEK_PROBE_TIMEOUT_MS = 5_000

    // ---------- candidate pool + verification fan-out ----------

    data class ScanCandidate(
        val ip: String,
        val provider: String, // "akamai" | "fastly" | "cloudflare" | "bunny"
        val sni: String,
        val certToken: String,
        /** Extra cert tokens accepted for this candidate (default: just [certToken]). */
        val certTokens: List<String> = listOf(certToken),
    )

    data class VerifiedIp(
        val ip: String,
        val provider: String,
        val latencyMs: Long,
        /** v1.23 — the SNI this IP was TLS-verified WITH.
         *  The pair (ip, sni) is what the preresolved map is
         *  built from ([PsiphonConfigPure.verifiedPreresolvedCidrs]):
         *  an IP is filed only under a provider whose dial
         *  will use exactly this SNI. "" when unknown (old
         *  callers) — such an entry never yields a pair. */
        val sni: String = "",
    )

    /** Which provider a literal IP belongs to (CdnPools ranges), if any. */
    fun providerOfIp(ip: String): String = CdnPools.detect(ip) ?: "akamai"

    /**
     * The candidate pool, adapted to the user's line: the WARP-style
     * CDN range samples (CdnPools — the same pools the engine's CDN
     * scan uses), the user's own configured clean + CDN-edge IPs, and
     * the IPs the fronting hostnames resolve to right now. Each
     * candidate carries the SNI + cert token its TLS check must use.
     * [meekSni]/[akamaiSni]/[fastlySni] are the values to verify with
     * (configured, else the well-known defaults).
     */
    fun candidatePool(
        meekSni: String,
        akamaiSni: String,
        fastlySni: String,
        configuredClean: List<String>,
        configuredCdn: List<String>,
        resolvedSniIps: List<String>,
        cloudflareLimit: Int = 40,
        akamaiLimit: Int = 60,
        fastlyLimit: Int = 60,
        bunnySni: String = "",
    ): List<ScanCandidate> {
        val meek = meekSni.trim().ifBlank { MEEK_SNI_HOST }
        // No Akamai SNI configured: verify against a generated
        // fronting name (the a*.akamai.net shape the dial itself uses).
        val akamai = akamaiSni.trim().ifBlank { akamaiFrontingNames(1).firstOrNull() ?: "" }
        val fastly = fastlySni.trim().ifBlank { FASTLY_SNI_HOSTS[0] }
        val out = LinkedHashMap<String, ScanCandidate>()
        fun add(ip: String, provider: String, sni: String, token: String, tokens: List<String> = listOf(token)) {
            val clean = ip.trim()
            if (clean.isEmpty() || !PsiphonOptionsPure.isValidIpOrCidr(clean)) return
            if (clean.contains('/')) return // a range is not a dialable edge
            if (!out.containsKey(clean)) out[clean] = ScanCandidate(clean, provider, sni, token, tokens)
        }
        for (ip in CdnPools.candidates("akamai", akamaiLimit)) add(ip, "akamai", akamai, "akamai")
        for (ip in CdnPools.candidates("fastly", fastlyLimit)) add(ip, "fastly", fastly, "fastly")
        for (ip in CdnPools.candidates("cloudflare", cloudflareLimit)) add(ip, "cloudflare", meek, "cloudflare")
        for (ip in CdnPools.candidates("bunny", 60)) {
            add(ip, "bunny", bunnySniFor(bunnySni), BUNNY_CERT_TOKEN, listOf(BUNNY_CERT_TOKEN, "bunny"))
        }
        for (ip in configuredClean + configuredCdn + resolvedSniIps) {
            when (providerOfIp(ip.trim())) {
                "fastly" -> add(ip, "fastly", fastly, "fastly")
                "cloudflare" -> add(ip, "cloudflare", meek, "cloudflare")
                "bunny" -> add(ip, "bunny", bunnySniFor(bunnySni), "bunny", listOf(BUNNY_CERT_TOKEN, "bunny"))
                else -> add(ip, "akamai", akamai, "akamai")
            }
        }
        return out.values.toList()
    }

    /**
     * v1.25 — DNS-resolved IPs as EXTRA dial candidates.
     *
     * The preresolved map must not be the ONLY path: the dial's
     * fronting hostnames resolve (right now) to real edge IPs the
     * scanner never sampled, and those IPs deserve a place in the
     * race ALONGSIDE the scanner IPs. This builds the extra
     * [ScanCandidate]s from an already-resolved map
     * (SNI -> IPs); the caller ([PsiphonAutoScanner.verifyDialPairs])
     * resolves via [resolveOneHost] and feeds EVERY candidate
     * through the SAME [tlsVerify] the scanner applies (exact SNI
     * + cert-token match) — an unverified DNS answer NEVER becomes
     * a pair, because only [verifyCandidates] winners become pairs.
     * Q7Hf proved this network's DNS is poisoned (mirror hostnames
     * -> 10.10.34.36 blackhole): raw DNS answers are never trusted,
     * and if the TLS check is ever skipped this feature must be off.
     * Pure: no network here, only the candidate construction —
     * exact SNI + tokens carried per candidate, dedup against the
     * stored-IP candidates ([alreadyHave] as "ip|sni"), IPv6 and
     * invalid IPs dropped (the dial is IPv4-only, S-12).
     */
    fun dnsExtraCandidates(
        snisByProvider: Map<String, Set<String>>,
        tokensByProvider: Map<String, List<String>>,
        resolvedBySni: Map<String, List<String>>,
        alreadyHave: Set<String>,
    ): List<ScanCandidate> {
        val out = ArrayList<ScanCandidate>()
        val seen = HashSet<String>()
        for ((provider, snis) in snisByProvider) {
            val tokens = tokensByProvider[provider] ?: continue
            if (tokens.isEmpty()) continue
            for (sni in snis) {
                val resolved = resolvedBySni[sni] ?: continue
                for (rawIp in resolved) {
                    val ip = rawIp.trim()
                    if (ip.isEmpty() || ip.contains(':') || ip.contains('/')) continue
                    if (!PsiphonOptionsPure.isValidIpOrCidr(ip)) continue
                    // v1.43 (B16): a private / bogon answer is poisoned
                    // DNS (10.10.34.36 sinkhole) — never a TLS candidate.
                    if (BogonPure.isBogon(ip)) continue
                    val key = "$ip|$sni"
                    if (key in alreadyHave || key in seen) continue
                    seen += key
                    out += ScanCandidate(ip, provider, sni, tokens.first(), tokens)
                }
            }
        }
        return out
    }

    /**
     * v1.14 — the candidate pool for ONE CDN provider (the
     * provider-scoped scanner). [provider] is one of
     * PsiphonMethodsPure.CDN_* ("auto" = the full [candidatePool]).
     * Only that provider's family is scanned: its CdnPools range
     * samples + the configured/resolved IPs whose range proves
     * they belong to it. The SNI is the provider's configured SNI
     * when set, else its well-known default (Akamai: a generated
     * a*.akamai.net name; Fastly: j.sni.global.fastly.net; Bunny:
     * the first BUNNY_SNI_HOSTS entry — see its KDoc, the
     * device-unproven candidate). A provider scan never verifies
     * another provider's edges — the per-provider values it fills
     * are that provider's alone.
     */
    fun candidatePoolForProvider(
        provider: String,
        meekSni: String,
        akamaiSni: String,
        fastlySni: String,
        bunnySni: String,
        configuredClean: List<String>,
        configuredCdn: List<String>,
        resolvedSniIps: List<String>,
    ): List<ScanCandidate> {
        val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        if (p == PsiphonMethodsPure.CDN_AUTO) {
            return candidatePool(meekSni, akamaiSni, fastlySni, configuredClean, configuredCdn, resolvedSniIps)
        }
        val out = LinkedHashMap<String, ScanCandidate>()
        fun add(ip: String, sni: String, token: String, tokens: List<String> = listOf(token)) {
            val clean = ip.trim()
            if (clean.isEmpty() || !PsiphonOptionsPure.isValidIpOrCidr(clean)) return
            if (clean.contains('/')) return
            if (!out.containsKey(clean)) out[clean] = ScanCandidate(clean, p, sni, token, tokens)
        }
        when (p) {
            PsiphonMethodsPure.CDN_AKAMAI -> {
                val sni = akamaiSni.trim().ifBlank { akamaiFrontingNames(1).firstOrNull() ?: "" }
                for (ip in CdnPools.candidates("akamai", 60)) add(ip, sni, "akamai")
                for (ip in configuredClean + configuredCdn + resolvedSniIps) {
                    if (providerOfIp(ip.trim()) == "akamai") add(ip, sni, "akamai")
                }
            }
            PsiphonMethodsPure.CDN_FASTLY -> {
                val sni = fastlySni.trim().ifBlank { FASTLY_SNI_HOSTS[0] }
                for (ip in CdnPools.candidates("fastly", 60)) add(ip, sni, "fastly")
                for (ip in configuredClean + configuredCdn + resolvedSniIps) {
                    if (providerOfIp(ip.trim()) == "fastly") add(ip, sni, "fastly")
                }
            }
            PsiphonMethodsPure.CDN_BUNNY -> {
                val sni = bunnySni.trim().ifBlank { BUNNY_SNI_HOSTS[0] }
                for (ip in CdnPools.candidates("bunny", 60)) {
                    add(ip, sni, BUNNY_CERT_TOKEN, listOf(BUNNY_CERT_TOKEN, "bunny"))
                }
                for (ip in configuredClean + configuredCdn + resolvedSniIps) {
                    if (providerOfIp(ip.trim()) == "bunny") {
                        add(ip, sni, BUNNY_CERT_TOKEN, listOf(BUNNY_CERT_TOKEN, "bunny"))
                    }
                }
            }
        }
        return out.values.toList()
    }

    /** The Bunny SNI to verify with: the user's configured one, else the first candidate. */
    fun bunnySniFor(configuredBunnySni: String): String =
        configuredBunnySni.trim().ifBlank { BUNNY_SNI_HOSTS[0] }

    /**
     * v1.24 (Bug 2) — the QUICK TEST candidate list: STORED
     * IPs only (the user's clean IPs, the merged edge list,
     * the per-provider edge lists, plus IPs the fronting
     * hosts resolve to right now). No CdnPools range samples
     * — those are what make the full scan take ~54 s for 223
     * candidates (NQ67: 17:23:27–17:24:21, only 47/223
     * verified). The provider of an IP from a per-provider
     * list is KNOWN (it came from that list — never
     * re-detected via [providerOfIp]); merged / clean /
     * resolved IPs use [providerOfIp] detection (same as
     * [candidatePool]). The SNI per provider is the
     * configured one from [snis] (keys "akamai" / "fastly" /
     * "bunny" / "cloudflare"), else the well-known default
     * (same as [candidatePool]: Akamai a generated
     * a*.akamai.net name, Fastly j.sni.global.fastly.net,
     * Bunny the first BUNNY_SNI_HOSTS entry, Cloudflare the
     * meek host). Deduped by (ip, sni), capped at [cap]
     * (default [QUICK_TEST_CANDIDATE_CAP]). A provider-scoped
     * caller passes only that provider's lists (the caller
     * scopes; this function never invents a provider).
     */
    fun quickTestCandidates(
        cleanIps: List<String>,
        mergedEdgeIps: List<String>,
        perProviderEdgeIps: Map<String, List<String>>,
        snis: Map<String, String>,
        resolvedSniIps: List<String> = emptyList(),
        cap: Int = QUICK_TEST_CANDIDATE_CAP,
    ): List<ScanCandidate> {
        fun sniFor(provider: String): String {
            val configured = snis[provider]?.trim().orEmpty()
            if (configured.isNotEmpty()) return configured
            return when (provider) {
                PsiphonMethodsPure.CDN_AKAMAI -> akamaiFrontingNames(1).firstOrNull() ?: ""
                PsiphonMethodsPure.CDN_FASTLY -> FASTLY_SNI_HOSTS[0]
                PsiphonMethodsPure.CDN_BUNNY -> BUNNY_SNI_HOSTS[0]
                else -> MEEK_SNI_HOST
            }
        }
        fun tokensFor(provider: String): List<String> = when (provider) {
            PsiphonMethodsPure.CDN_AKAMAI -> listOf("akamai")
            PsiphonMethodsPure.CDN_FASTLY -> listOf("fastly")
            PsiphonMethodsPure.CDN_BUNNY -> listOf(BUNNY_CERT_TOKEN, "bunny")
            else -> listOf("cloudflare")
        }
        val out = LinkedHashMap<String, ScanCandidate>()
        fun add(ip: String, provider: String) {
            val clean = ip.trim()
            if (clean.isEmpty() || !PsiphonOptionsPure.isValidIpOrCidr(clean)) return
            if (clean.contains('/')) return
            val sni = sniFor(provider)
            if (sni.isEmpty()) return
            val key = "$clean|$sni"
            if (!out.containsKey(key)) {
                val tokens = tokensFor(provider)
                out[key] = ScanCandidate(clean, provider, sni, tokens.first(), tokens)
            }
        }
        // Per-provider lists first (provider KNOWN), then the
        // merged / clean / resolved IPs (provider detected).
        for ((provider, ips) in perProviderEdgeIps) {
            val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
            if (p == PsiphonMethodsPure.CDN_AUTO || p == PsiphonMethodsPure.CDN_EDGE) continue
            for (ip in ips) add(ip, p)
        }
        for (ip in mergedEdgeIps) add(ip, providerOfIp(ip.trim()))
        for (ip in cleanIps) add(ip, providerOfIp(ip.trim()))
        for (ip in resolvedSniIps) add(ip, providerOfIp(ip.trim()))
        return out.values.take(cap)
    }

    /**
     * v1.14 — the "auto" provider pick: among the verified edges,
     * the CDN provider (akamai/fastly/bunny) whose fastest edge
     * answered quickest. Cloudflare-meek edges are NOT a provider
     * pick (they are the meek front, not a CDN provider choice).
     * Null when no CDN provider verified anything — the caller
     * then keeps the previous pick (never writes an unverified one).
     */
    fun selectBestProvider(verified: List<VerifiedIp>): String? {
        val best = verified.filter { it.provider in
            listOf(PsiphonMethodsPure.CDN_AKAMAI, PsiphonMethodsPure.CDN_FASTLY, PsiphonMethodsPure.CDN_BUNNY) }
            .groupBy { it.provider }
            .mapValues { (_, v) -> v.minOf { it.latencyMs } }
            .minByOrNull { it.value }
        return best?.key
    }

    /**
     * Verify every candidate with the REAL TLS handshake (the injected
     * [verifier] is [tlsVerify] on device; the JVM suite injects a
     * fake to pin selection without the live network). Returns the
     * verified IPs, fastest first, de-duplicated. Bounded by
     * [budgetMs]; never throws. A candidate the verifier rejects is
     * simply absent — nothing unverified ever reaches the result.
     * [isCancelled] (v1.14, first-run flow): the connect tap's
     * cancel flag — checked between submissions and while awaiting,
     * so a tap aborts the scan instead of burning the whole budget.
     * [onVerified] (v1.24, Bug 2): invoked on the WORKER thread
     * as EACH verification succeeds — the quick test streams
     * verified IPs into the stores (and the dialog) as they
     * arrive instead of waiting for the whole fan-out to end.
     * Defaults to a no-op; existing callers are unaffected.
     */
    fun verifyCandidates(
        candidates: List<ScanCandidate>,
        verifier: (ScanCandidate) -> Long?,
        concurrency: Int = 16,
        budgetMs: Long = 60_000,
        isCancelled: () -> Boolean = { false },
        onVerified: (VerifiedIp) -> Unit = {},
        // v1.27 (item 4): early stop — the await loop ends as
        // soon as this returns true for the verified set so far
        // (default never: every existing caller is unchanged).
        stopWhen: (List<VerifiedIp>) -> Boolean = { false },
    ): List<VerifiedIp> {
        if (candidates.isEmpty()) return emptyList()
        val deadline = System.currentTimeMillis() + budgetMs
        val pool: ExecutorService = Executors.newFixedThreadPool(concurrency)
        val found = Collections.synchronizedList(mutableListOf<VerifiedIp>())
        try {
            // v1.23: distinct by (ip, SNI) — the same IP
            // verified with TWO SNIs (Fastly j + k) is two
            // pairs, and the preresolved map needs both.
            for (c in candidates.distinctBy { it.ip to it.sni }) {
                if (isCancelled() || System.currentTimeMillis() >= deadline) break
                pool.submit {
                    val ms = try { verifier(c) } catch (_: Exception) { null }
                    // v1.23: the SNI rides along — the pair
                    // (ip, sni) is the preresolved map's only
                    // input (hostname-proven, not range-proven).
                    if (ms != null) {
                        val verified = VerifiedIp(c.ip, c.provider, ms, c.sni)
                        found.add(verified)
                        try { onVerified(verified) } catch (_: Exception) {}
                    }
                }
            }
            pool.shutdown()
            // Await in 1 s slices so a cancel lands promptly instead
            // of waiting out the whole remaining budget.
            while (!isCancelled()) {
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) break
                val enough = try { stopWhen(synchronized(found) { found.toList() }) } catch (_: Exception) { false }
                if (enough) break
                try {
                    if (pool.awaitTermination(minOf(200L, left), TimeUnit.MILLISECONDS)) break
                } catch (_: Exception) {
                    break
                }
            }
        } finally {
            pool.shutdownNow()
        }
        return synchronized(found) { found.toList() }.sortedBy { it.latencyMs }.distinctBy { it.ip to it.sni }
    }

    /** v1.23 — the verified (ip, SNI) pairs from a verified
     *  set: only entries that still carry the SNI they were
     *  verified with yield a pair. The preresolved map is
     *  built from these pairs only. */
    fun pairsFromVerified(verified: List<VerifiedIp>): List<PsiphonConfigPure.VerifiedSniPair> =
        verified.filter { it.sni.isNotBlank() }
            .map { PsiphonConfigPure.VerifiedSniPair(it.ip, it.sni) }
            .distinct()

    // ---------- selection: exactly 10 clean IPs, fastest verified first ----------

    /** The clean IPs: the fastest verified, exactly [max] at most.
     *  v1.19 (audit BUG-48): per-provider quotas — ONLY Akamai /
     *  Fastly-verified IPs can dial (configCidrs drops Cloudflare /
     *  Bunny / unknown IPs), so a fastest-10-overall list of
     *  Cloudflare IPs crowded out usable Akamai/Fastly ones.
     *  Cloudflare/Bunny-verified IPs stay in the display-only
     *  partition (partitionVerifiedByProvider), never in the dial list. */
    fun selectCleanIps(verified: List<VerifiedIp>, max: Int = CLEAN_IP_KEEP): List<String> =
        verified.filter { it.provider == PsiphonMethodsPure.CDN_AKAMAI || it.provider == PsiphonMethodsPure.CDN_FASTLY }
            .sortedBy { it.latencyMs }.distinctBy { it.ip }.take(max).map { it.ip }

    /** The CDN edge IPs: the verified edge set, capped.
     *  v1.19 (audit BUG-48): same per-provider rule as
     *  selectCleanIps — only Akamai/Fastly-verified edges dial. */
    fun selectCdnEdgeIps(verified: List<VerifiedIp>, max: Int = CDN_EDGE_KEEP): List<String> =
        verified.filter { it.provider == PsiphonMethodsPure.CDN_AKAMAI || it.provider == PsiphonMethodsPure.CDN_FASTLY }
            .sortedBy { it.latencyMs }.distinctBy { it.ip }.take(max).map { it.ip }

    /**
     * v1.16 (item 7) — the verified IPs partitioned by provider,
     * fastest first, capped at [CDN_EDGE_KEEP] each. The full
     * scan writes the merged list only; without this partition
     * the per-provider rows (Akamai / Fastly / Bunny Edge IPs)
     * could never fill, because nothing ever ran a
     * per-provider scan. Only the three CDN providers are
     * keys (a "cloudflare" meek edge is not a provider list).
     */
    fun partitionVerifiedByProvider(verified: List<VerifiedIp>): Map<String, List<String>> {
        val out = LinkedHashMap<String, List<String>>()
        for (p in listOf(
            PsiphonMethodsPure.CDN_AKAMAI,
            PsiphonMethodsPure.CDN_FASTLY,
            PsiphonMethodsPure.CDN_BUNNY,
        )) {
            val ips = verified.filter { it.provider == p }
                .sortedBy { it.latencyMs }.distinctBy { it.ip }
                .take(CDN_EDGE_KEEP).map { it.ip }
            if (ips.isNotEmpty()) out[p] = ips
        }
        return out
    }

    // ---------- the five settings fields, from verified results only ----------

    /**
     * The scan's outcome, as settings values. A field is present ONLY
     * when the scan verified a value for it: an SNI slot is filled
     * only with a hostname whose TLS check passed ([verifiedMeekSni]
     * etc. are null when unverified), and the IP lists hold verified
     * IPs only. An empty scan produces an all-empty outcome — the
     * caller then writes NOTHING and keeps the previous values.
     */
    data class ScanOutcome(
        val meekSni: String?,
        val akamaiSni: String?,
        val fastlySni: String?,
        val cdnEdgeIps: List<String>,
        val cleanIps: List<String>,
    ) {
        val verifiedAnything: Boolean
            get() = meekSni != null || akamaiSni != null || fastlySni != null ||
                cdnEdgeIps.isNotEmpty() || cleanIps.isNotEmpty()
    }

    /** v1.19 (audit BUG-44): [maxCleanIps] is the user's clean-IP
     *  setting (PsiphonOptions.cleanIpMax) — the scan keeps up to
     *  that many verified clean IPs instead of the hardcoded 10. */
    fun fieldsFromScan(
        verified: List<VerifiedIp>,
        verifiedMeekSni: String?,
        verifiedAkamaiSni: String?,
        verifiedFastlySni: String?,
        maxCleanIps: Int = CLEAN_IP_KEEP,
    ): ScanOutcome = ScanOutcome(
        meekSni = verifiedMeekSni?.takeIf { PsiphonOptionsPure.isValidSniHost(it) },
        akamaiSni = verifiedAkamaiSni?.takeIf { PsiphonOptionsPure.isValidSniHost(it) },
        fastlySni = verifiedFastlySni?.takeIf { PsiphonOptionsPure.isValidSniHost(it) },
        cdnEdgeIps = selectCdnEdgeIps(verified),
        cleanIps = selectCleanIps(verified, maxCleanIps),
    )

    /**
     * The provider-scoped scan's outcome. [sni] is the provider's
     * verified SNI hostname (null when none verified — the caller
     * then writes nothing for the SNI slot); [edgeIps] are the
     * verified edge IPs for that provider, fastest first.
     * [verifiedAnything] false means the scan verified nothing and
     * the caller must write nothing at all.
     */
    data class ProviderScanOutcome(
        val provider: String,
        val sni: String?,
        val edgeIps: List<String>,
    ) {
        val verifiedAnything: Boolean get() = sni != null || edgeIps.isNotEmpty()
    }

    /** The provider-scoped outcome from verified results only. */
    fun fieldsFromProviderScan(
        provider: String,
        verified: List<VerifiedIp>,
        verifiedSni: String?,
    ): ProviderScanOutcome {
        val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        val edges = verified.filter { it.provider == p }
            .sortedBy { it.latencyMs }.distinctBy { it.ip }.take(CDN_EDGE_KEEP).map { it.ip }
        return ProviderScanOutcome(
            provider = p,
            sni = verifiedSni?.takeIf { PsiphonOptionsPure.isValidSniHost(it) },
            edgeIps = edges,
        )
    }

    // ---------- the corrected preresolved-CIDR shape (MLM rung E) ----------

    /** One IP as the single-host CIDR the preresolved map wants. */
    fun toCidr(ip: String): String? {
        val clean = ip.trim()
        if (!PsiphonOptionsPure.isValidIpOrCidr(clean) || clean.contains('/')) return null
        return if (clean.contains(':')) "$clean/128" else "$clean/32"
    }

    /**
     * The preresolved map for the config build (MLM's shape, corrected
     * from v1.9's literal "akamai" key + bare IPs): keyed by the CDN's
     * PROVIDER ID, values single-host CIDRs. An IP is filed under a
     * provider ONLY when its range proves it belongs there
     * (CdnPools.detect == "akamai" / "fastly"); anything else —
     * Cloudflare, Arvan, Bunny, unknown ranges, IPv6 (no v6 ranges
     * exist to prove a provider) — is LEFT OUT of the map, and the
     * library then resolves that provider's fronting domain by live
     * DNS instead (exactly MahsaNG's behaviour, which sets no
     * preresolved map at all).
     *
     * v1.13 (MahsaNG differential — THE breaking difference): the old
     * code defaulted every non-Fastly IP to Akamai ("10 of the 11
     * fronted entries are Akamai-fronted"). The scanner verifies
     * Cloudflare candidates too (up to 40 of them, with the Cloudflare
     * meek SNI) and they flowed into the clean/CDN-edge lists — so
     * the Akamai label routinely held Cloudflare IPs. A fronted-meek
     * dial for an Akamai-fronted entry picks a RANDOM CIDR from the
     * Akamai label; handed a Cloudflare IP it dials it with an Akamai
     * SNI (a*.akamai.net) and the handshake dies (TLS EOF) — the
     * exact CxkM meek failure. On a filtered network the fronted-meek
     * dial is the only path that can work standalone (direct server
     * IPs are blocked), so poisoning it broke standalone while
     * MahsaNG — resolving the real Akamai edge by DNS — connected.
     * v1.14: [provider] scopes the map to the picked CDN provider
     * (PsiphonMethodsPure.CDN_*; "auto" = both keys, the old
     * behaviour). "akamai" files only Akamai-range IPs, "fastly"
     * only Fastly-range IPs.
     * v1.21: the "bunny" early return (emptyMap) is REMOVED —
     * it was the v1.19 map-strip bug (a Bunny pick emptied the
     * map for every provider). Bunny has no provider ID in
     * tunnel-core 2.0.39, so no Bunny IP is ever filed under a
     * key — Bunny edges fall back to live DNS (exactly like
     * Cloudflare/unknown) — but the map itself stays INTACT for
     * the other providers: a bunny pick now files the same
     * Akamai/Fastly map as "auto" (the dial fails fast on the
     * zero-Bunny-entry filter before the map is ever used).
     * v1.16: "cdnedge" (the merged edge list) behaves like "auto"
     * — both keys pass, since the merged list holds both.
     * A provider-scoped map never hands a dial an edge of another
     * provider (the v1.13 poisoning rule, applied per provider).
     * Empty when there is nothing to hand the dial.
     */
    fun configCidrs(
        cleanIps: List<String>,
        cdnEdgeIps: List<String>,
        provider: String = PsiphonMethodsPure.CDN_AUTO,
    ): Map<String, List<String>> {
        val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        val out = LinkedHashMap<String, MutableList<String>>()
        // v1.12 (CxkM): IPv4 first, IPv6 after (stable order). IPv6
        // can no longer appear in the map (no v6 ranges prove a
        // provider), but the ordering is kept as a guard.
        val ordered = (cleanIps + cdnEdgeIps).distinct()
            .sortedBy { if (it.trim().contains(':')) 1 else 0 }
        for (ip in ordered) {
            val cidr = toCidr(ip) ?: continue
            // v1.13: prove the provider by range — never default.
            // A Cloudflare/unknown IP under the Akamai label is a
            // poisoned fronted-meek dial (TLS EOF); leaving it out
            // falls back to live DNS, i.e. MahsaNG's behaviour.
            val key = when (CdnPools.detect(ip.trim())) {
                "akamai" -> AKAMAI_PROVIDER_ID
                "fastly" -> FASTLY_PROVIDER_ID
                else -> continue
            }
            // v1.14: the picked provider scopes the map — an
            // Akamai-picked dial never receives a Fastly CIDR
            // under the Fastly label (and vice versa).
            if (p == PsiphonMethodsPure.CDN_AKAMAI && key != AKAMAI_PROVIDER_ID) continue
            if (p == PsiphonMethodsPure.CDN_FASTLY && key != FASTLY_PROVIDER_ID) continue
            val list = out.getOrPut(key) { ArrayList() }
            if (!list.contains(cidr)) list += cidr
        }
        return out
    }
}
