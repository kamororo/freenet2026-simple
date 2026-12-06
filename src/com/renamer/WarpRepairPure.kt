package com.renamer

/** v1.12 (WARP repair, jhS4 2026-12-05) — pure repair decisions
 *  for the free-WARP fetch. Pure Kotlin + java.* only, NO Android
 *  imports, so it is JVM-testable (see tests/TestMainSimple.kt).
 *  The Android code only executes these decisions; the rules
 *  live here. Each rule cites the device-log line that proved it.
 *
 *  Rules:
 *  - GOOL inner peer (b): the inner WireGuard must dial the
 *    OUTER gateway that just validated its MASQUE tunnel,
 *    not the API-returned endpoint. jhS4: gool's outer MASQUE
 *    on 162.159.198.2 got connect-ip 200 + validated, but the
 *    inner WG to 162.159.143.174:2408 (the registered
 *    wg_peer_endpoint_v4) timed out twice (15 s each) — and
 *    the same endpoint never answered in any device log since
 *    2026-11-20 (1.60 run 1, 2026-12-02 logs, both apps). The
 *    peer KEY stays the registered one (keys are account-bound,
 *    not IP-bound); only the dial IP changes, to a proven-live
 *    Cloudflare edge that serves WireGuard on 2408 like every
 *    WARP edge. Fallback chain: outer gateway IPv4, else the
 *    registered endpoint host, else engage.cloudflareclient.com.
 *  - H3 probe wait (c): 4 s. jhS4: a healthy H3 exposes SOCKS
 *    within ~1 s of process start (198.1: QUIC handshake
 *    0.38 s, connect-ip 200 at 0.58 s; H2 data-plane validation
 *    takes ~0.25 s once the tunnel is up) — but every H3
 *    attempt in the log stalled the full 8 s wait: either the
 *    QUIC handshake never completes (UDP 1701 throttled) or,
 *    after a 200, aether's data-plane validation never returns
 *    (QUIC DATAGRAM frames — the H3 data plane — dropped
 *    while handshake + streams work). A 200 with no SOCKS in
 *    4 s is a dead data plane; waiting longer never recovered
 *    in this log (9 H3 gateways × ~9 s). H2 keeps 20 s.
 *  - Direct-WG fast skip (d): skip when the fetch's H3
 *    attempts ALL stalled (UDP path dead this fetch) — direct
 *    WireGuard is raw UDP :2408, the same path H3/QUIC just
 *    proved dead — and cap any silent proof at 5 s. jhS4:
 *    "Direct WireGuard: silent proof passed no real traffic;
 *    no tunnel was started" after a ~12 s burn. The flag is
 *    fetch-scoped and fresh for 5 min (the WG rung runs
 *    seconds after the fetch; a later WG-page proof must not
 *    inherit a stale skip).
 *  - Xray cert pin (a): pin the leaf certificate ONLY for a
 *    gateway whose scan TLS failed (no SPKI captured). The
 *    shipped core (Xray v26.10.21, tls/config.go verifyPeerCert)
 *    returns nil at once when the pinned SHA256 matches the
 *    LEAF certificate DER — no chain check — which is exactly
 *    what "peer cert is invalid (against root CAs and
 *    verifyPeerCertByName)" needs: on this network the presented
 *    cert chains to no public root (the JDK scan fails the same
 *    gateways), while aether (verification disabled) connects.
 *    The pin is SHA256 of the full cert DER, NOT the SPKI hash
 *    the scan captures (verifyChain compares GenerateCertHash =
 *    sha256(cert.Raw)). Gateways whose scan TLS succeeded keep
 *    the current verifyPeerCertByName-only behaviour — pinning
 *    them could break working gateways if the uTLS-visible leaf
 *    differs from the JDK-visible one (the 1.46 finding). */
object WarpRepairPure {

    /** WireGuard port for the GOOL inner peer and every
     *  WARP edge. */
    const val WG_PORT = 2408

    /** H3 probe SOCKS wait (see the header rule). */
    const val H3_PROBE_SOCKS_WAIT_MS = 4_000L

    /** H2 probe SOCKS wait (unchanged from 1.5). */
    const val H2_PROBE_SOCKS_WAIT_MS = 20_000L

    /** Silent WG-proof cap: a handshake that has not
     *  answered in 5 s never answers on this network
     *  (jhS4: 12 s burn, no answer). */
    const val DIRECT_WG_PROOF_CAP_MS = 5_000L

    /** How long the fetch's H3-stall evidence may skip
     *  the direct-WG rung after the fetch ends. */
    const val DIRECT_WG_SKIP_FRESH_MS = 300_000L

    /** The SOCKS wait for one aether probe attempt, by
     *  carrier. */
    fun probeSocksWaitMs(carrier: String): Long =
        if (carrier.trim().equals("h3", ignoreCase = true)) H3_PROBE_SOCKS_WAIT_MS
        else H2_PROBE_SOCKS_WAIT_MS

    /** True for a dotted-quad IPv4 host (the outer
     *  gateway the GOOL inner peer may dial). */
    fun isIpv4Host(s: String?): Boolean {
        val t = s?.trim().orEmpty()
        if (t.isEmpty()) return false
        val parts = t.split(".")
        if (parts.size != 4) return false
        return parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } &&
                try { p.toInt() in 0..255 } catch (_: Exception) { false }
        }
    }

    /** The GOOL inner WireGuard peer "<host>:2408" for one
     *  attempt: the OUTER gateway first (proven live in
     *  this session), else the registered endpoint host,
     *  else engage.cloudflareclient.com. A blank outer
     *  gateway or a non-IPv4 outer gateway falls through
     *  to the registered endpoint (never a malformed peer).
     *  [registeredHost] is the wg_peer_endpoint_v4 host
     *  WITHOUT a port (may already carry ":2408" — the port
     *  is stripped); [outerGatewayIp] is the candidate the
     *  outer MASQUE just validated on. */
    fun goolInnerPeerForGateway(registeredHost: String?, outerGatewayIp: String?): String {
        val outer = outerGatewayIp?.trim().orEmpty()
        if (isIpv4Host(outer)) return "$outer:$WG_PORT"
        val reg = registeredHost?.trim().orEmpty().substringBefore(":")
        if (reg.isNotBlank()) return "$reg:$WG_PORT"
        return "engage.cloudflareclient.com:$WG_PORT"
    }

    /** Skip the direct-WireGuard rung when the fetch just
     *  proved raw UDP dead: at least one H3 attempt ran
     *  and every one stalled (no SOCKS), and the evidence
     *  is fresh. No H3 attempts at all means no evidence
     *  (do not skip). */
    fun shouldSkipDirectWg(h3Failed: Int, h3Total: Int, evidenceAgeMs: Long): Boolean {
        if (h3Total <= 0) return false
        if (h3Failed < h3Total) return false
        if (evidenceAgeMs < 0 || evidenceAgeMs > DIRECT_WG_SKIP_FRESH_MS) return false
        return true
    }

    /** SHA256 (lowercase hex) of a DER-encoded certificate
     *  — exactly what Xray's pinnedPeerCertSha256 compares
     *  (tls/config.go GenerateCertHash = sha256(cert.Raw)). */
    fun leafCertSha256Hex(certDer: ByteArray): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(certDer)
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** The cert pin for one Xray masque probe, or null for
     *  no pin. Pin ONLY when the scan recorded no SPKI for
     *  the gateway (its TLS failed — the chain check will
     *  fail too) AND a leaf hash was captured live just now.
     *  [scanSpkiSha256] is the scan's serverSpkiSha256
     *  (blank when the scan TLS failed); [capturedCertSha256]
     *  is the fresh leaf-cert SHA256 hex from the capture
     *  handshake. */
    fun certPinFor(scanSpkiSha256: String?, capturedCertSha256: String?): String? {
        if (!scanSpkiSha256.isNullOrBlank()) return null
        val pin = capturedCertSha256?.trim().orEmpty()
        if (pin.length != 64 || !pin.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return pin.lowercase()
    }
}
