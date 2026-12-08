package com.renamer

import android.content.Context
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/** Background "really connected?" verifier (2.45).
 *
 *  The connect buttons turn green the moment a
 *  session starts — before the core is up, and
 *  even when the tunnel is up but carries no
 *  traffic (the post-handshake data kill). This
 *  object probes a fresh connection in the
 *  background and writes the verdict into the
 *  central log, and the home button drops its
 *  green when the verdict is DEAD.
 *
 *  The probe runs ONLY when the user turned it
 *  on (the switch on the «لاگ برنامه» page,
 *  off by default). Triggers are one-shots per
 *  connect; a second trigger for the same
 *  session while a probe runs is skipped.
 *  A probe that finds its session gone aborts
 *  silently — a user stop is never reported as
 *  a dead tunnel. A DEAD verdict never stops
 *  the session by itself: a probe failure can
 *  be transient, so stopping stays the user's
 *  tap. */
object ConnVerify {
    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("renamer_verify", Context.MODE_PRIVATE)

    fun isEnabled(ctx: Context): Boolean =
        prefs(ctx).getBoolean("verify_enabled", false)

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("verify_enabled", on).apply()
    }

    /** Start a verification for this session.
     *  False = verifier off, or the same session
     *  is already being verified. */
    fun begin(ctx: Context, kind: String, tag: String, name: String): Boolean {
        if (!isEnabled(ctx)) return false
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        val same = p.getString("verify_state", "") == "UNKNOWN"
            && p.getString("verify_kind", "") == kind
            && p.getString("verify_tag", "") == tag
            && p.getString("verify_name", "") == name
            && now - p.getLong("verify_time", 0L) < 60000
        if (same) return false
        p.edit()
            .putString("verify_state", "UNKNOWN")
            .putString("verify_kind", kind)
            .putString("verify_tag", tag)
            .putString("verify_name", name)
            .putLong("verify_time", now)
            .apply()
        return true
    }

    /** Record a verdict. Ignored when the state
     *  moved on (a stale probe finishing late) or
     *  when it is for another session. */
    fun finish(ctx: Context, kind: String, tag: String, name: String,
               verdict: String, detailFa: String, detailEn: String) {
        val p = prefs(ctx)
        if (p.getString("verify_state", "") != "UNKNOWN") return
        if (p.getString("verify_kind", "") != kind
            || p.getString("verify_tag", "") != tag
            || p.getString("verify_name", "") != name) return
        p.edit().putString("verify_state", verdict).apply()
        // 2.02 (ITEM H-C) — [name] is a config / hop
        // label, a user value: the en slot drops it when
        // it carries Persian script (the fa slot keeps it).
        val nameEn = LogLang.enSafe(name)
        AppLog.append(ctx, kind,
            if (name.isBlank()) "بررسی واقعی اتصال: $detailFa"
            else "بررسی واقعی اتصال «$name»: $detailFa",
            if (nameEn.isBlank()) "Real-connection check: $detailEn"
            else "Real-connection check “$nameEn”: $detailEn")
    }

    private val ipRe = Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$")

    /** Through-tunnel probe via a SOCKS port:
     *  generate_204, then ipify; both are tried
     *  again once after 2s. True when ANY of the
     *  four attempts carries traffic. Two
     *  independent hosts, not one, so a single
     *  blocked probe host cannot fake a death. */
    /** Raw SOCKS5 probe (2.54): Java's own SOCKS
     *  path resolves the target locally and cannot
     *  do proxy auth, so it can fail where real
     *  tunnel traffic succeeds. This client speaks
     *  SOCKS5 itself: domain-form CONNECT (Xray
     *  resolves remotely, exactly like TUN traffic)
     *  + password auth from the local-proxy prefs
     *  when set. Plain HTTP to two hosts; any HTTP
     *  status line means traffic passed. The second
     *  value names the failing stage, so a DEAD
     *  verdict says WHICH layer failed instead of
     *  guessing. Stages: ok, socks_refused (no TCP
     *  to the local proxy), socks_method (bad
     *  greeting), socks_auth (auth required or
     *  failed), socks_connect (CONNECT refused),
     *  http_fail (connected but no HTTP answer). */
    fun socksProbeDetailed(ctx: Context, port: Int): Pair<Boolean, String> {
        fun probeHost(host: String, path: String): Pair<Boolean, String> {
            // 1.78: the SOCKS5 handshake lives in socksConnect()
            // now (shared with the TLS exit-IP fetch); the stage
            // strings the DEAD verdicts report are unchanged.
            val (sock, stage) = socksConnect(ctx, port, host, 80)
            if (sock == null) return Pair(false, stage)
            try {
                sock.soTimeout = 5000
                val out = sock.getOutputStream()
                val inp = sock.getInputStream()
                val http = "GET $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
                out.write(http.toByteArray(Charsets.UTF_8)); out.flush()
                val line = java.io.BufferedReader(java.io.InputStreamReader(inp, Charsets.UTF_8)).readLine()
                    ?: return Pair(false, "http_fail")
                val code = line.split(" ").getOrNull(1)?.toIntOrNull()
                if (code != null && code in 100..599) return Pair(true, "ok")
                return Pair(false, "http_fail")
            } catch (_: Exception) {
                return Pair(false, "http_fail")
            } finally {
                try { sock.close() } catch (_: Exception) {}
            }
        }
        fun once(): Pair<Boolean, String> {
            val a = probeHost("www.gstatic.com", "/generate_204")
            if (a.first) return a
            val b = probeHost("api.ipify.org", "/")
            if (b.first) return b
            val rank = mapOf("socks_refused" to 5, "socks_method" to 4, "socks_auth" to 3,
                "socks_connect" to 2, "http_fail" to 1)
            return if ((rank[a.second] ?: 0) >= (rank[b.second] ?: 0)) a else b
        }
        val first = once()
        if (first.first) return first
        try { Thread.sleep(2000) } catch (_: Exception) {}
        return once()
    }

    // ---------- 1.78 (B): tunnel-exit IP, v4 + v6 ----------
    // BUG (user device test 2026-11-25): connected (tunnel up)
    // (real exit Netherlands/Frankfurt), the speed test showed
    // Iran — and the same in v2ray. ROOT CAUSE: the geo/IP lookup
    // ran from the APP process, which is disallowed from its own
    // VPN (VpnClientService addDisallowedApplication), so it saw
    // the phone's DIRECT IP (Iran), not the tunnel exit.
    //
    // RULE from here on: whenever a tunnel is up, the exit IP +
    // location come from THROUGH that tunnel — via the section's
    // local SOCKS proxy where one exists, else the connected
    // server's egress IP. A direct lookup is NEVER shown as the
    // exit while a tunnel is up: with no usable proxy the answer
    // is null ("—"), never the direct IP. With NO tunnel up, the
    // direct lookup is the correct answer and stays.

    private val ipv6Re = Regex("^[0-9a-fA-F:]+$")

    private fun isIpv6(ip: String): Boolean {
        val s = ip.trim()
        if (!s.contains(":") || !ipv6Re.matches(s)) return false
        return try {
            java.net.InetAddress.getByName(s) is java.net.Inet6Address
        } catch (_: Exception) { false }
    }

    /** Raw SOCKS5 CONNECT, shared by the probe above and the TLS
     *  exit-IP fetch below: domain-form CONNECT (the far end
     *  resolves remotely, exactly like TUN traffic) + password
     *  auth from the local-proxy prefs when set. Returns the
     *  connected socket, or null + the failing stage (same stage
     *  strings as socksProbeDetailed: socks_refused, socks_method,
     *  socks_auth, socks_connect). A null ctx cannot do auth: an
     *  auth-requiring proxy fails closed with socks_auth. */
    private fun socksConnect(ctx: Context?, port: Int, host: String, remotePort: Int,
                           auth: Pair<String, String>? = null, noAuth: Boolean = false,
                           timeoutMs: Int = 5000): Pair<java.net.Socket?, String> {
        var sock: java.net.Socket? = null
        fun closeQuietly() { try { sock?.close() } catch (_: Exception) {} }
        try {
            sock = java.net.Socket()
            try {
                sock.connect(InetSocketAddress("127.0.0.1", port), timeoutMs)
            } catch (_: Exception) {
                return Pair(null, "socks_refused")
            }
            sock.soTimeout = timeoutMs
            val out = sock.getOutputStream()
            val inp = sock.getInputStream()
            fun readByte(): Int {
                val b = inp.read()
                if (b < 0) throw java.io.EOFException()
                return b
            }
            fun readExact(n: Int) {
                var off = 0
                val buf = ByteArray(n)
                while (off < n) {
                    val r = inp.read(buf, off, n - off)
                    if (r < 0) throw java.io.EOFException()
                    off += r
                }
            }
            // v1.39 (B10): the no-auth greeting (freeport's SocksProbe
            // shape: 0x05 0x01 0x00) — Psiphon's SOCKS proxy needs NO
            // auth, and the old greeting offered user/pass, so a
            // server that picked 0x02 sent the probe into the
            // local-proxy prefs branch, which fails CLOSED
            // (socks_auth) when those prefs are unset — even when
            // the tunnel was perfect. With noAuth the prefs are
            // never read and auth is never attempted.
            if (noAuth) {
                out.write(byteArrayOf(0x05, 0x01, 0x00))
            } else {
                out.write(byteArrayOf(0x05, 0x02, 0x00, 0x02))
            }
            out.flush()
            val ver = readByte()
            val method = readByte()
            if (ver != 0x05 || method == 0xFF) { closeQuietly(); return Pair(null, "socks_method") }
            if (method == 0x02) {
                if (noAuth) { closeQuietly(); return Pair(null, "socks_method") }
                // 1.95 — an explicit auth pair (the Firefox branch
                // passes the live mixed-inbound creds) wins over
                // the legacy v2ray prefs: the two proxies have
                // different credentials, and the Firefox proxy's
                // auth is off by default (blank pair = no auth
                // configured, so a server demanding auth fails
                // closed here, exactly like the legacy path).
                val (user, pass) = if (auth != null) {
                    auth
                } else {
                    if (ctx == null) { closeQuietly(); return Pair(null, "socks_auth") }
                    val vp = ctx.getSharedPreferences("renamer_vpn", Context.MODE_PRIVATE)
                    val u = vp.getString("local_proxy_user", "") ?: ""
                    val p = vp.getString("local_proxy_pass", "") ?: ""
                    val enabled = vp.getBoolean("enable_local_proxy", false)
                    if (!enabled || u.isBlank()) { closeQuietly(); return Pair(null, "socks_auth") }
                    u to p
                }
                if (user.isBlank()) { closeQuietly(); return Pair(null, "socks_auth") }
                val ub = user.toByteArray(Charsets.UTF_8)
                val pb = pass.toByteArray(Charsets.UTF_8)
                if (ub.size > 255 || pb.size > 255) { closeQuietly(); return Pair(null, "socks_auth") }
                val req = ByteArray(3 + ub.size + pb.size)
                req[0] = 0x01; req[1] = ub.size.toByte()
                ub.copyInto(req, 2)
                req[2 + ub.size] = pb.size.toByte()
                pb.copyInto(req, 3 + ub.size)
                out.write(req); out.flush()
                val aver = readByte(); val astat = readByte()
                if (aver != 0x01 || astat != 0x00) { closeQuietly(); return Pair(null, "socks_auth") }
            } else if (method != 0x00) {
                closeQuietly(); return Pair(null, "socks_method")
            }
            val hb = host.toByteArray(Charsets.UTF_8)
            val creq = ByteArray(7 + hb.size)
            creq[0] = 0x05; creq[1] = 0x01; creq[2] = 0x00; creq[3] = 0x03
            creq[4] = hb.size.toByte()
            hb.copyInto(creq, 5)
            creq[5 + hb.size] = (remotePort shr 8).toByte()
            creq[6 + hb.size] = remotePort.toByte()
            out.write(creq); out.flush()
            val rver = readByte(); val rep = readByte()
            readByte()
            val atyp = readByte()
            if (rver != 0x05 || rep != 0x00) { closeQuietly(); return Pair(null, "socks_connect") }
            when (atyp) {
                0x01 -> readExact(4)
                0x03 -> { val l = readByte(); readExact(l) }
                0x04 -> readExact(16)
                else -> { closeQuietly(); return Pair(null, "socks_connect") }
            }
            readExact(2)
            return Pair(sock, "ok")
        } catch (_: Exception) {
            closeQuietly()
            return Pair(null, "socks_method")
        }
    }

    /** One HTTPS GET body through a local SOCKS port: TLS over
     *  the raw SOCKS5 socket above, so proxy auth and remote DNS
     *  work exactly like the probe (Java's own SOCKS path cannot
     *  do auth). Null on any failure. */
    private fun socksTlsGet(ctx: Context?, port: Int, host: String, path: String, timeoutMs: Int = 8000,
                          auth: Pair<String, String>? = null): String? {
        val (plain, _) = socksConnect(ctx, port, host, 443, auth)
        if (plain == null) return null
        var ssl: javax.net.ssl.SSLSocket? = null
        return try {
            plain.soTimeout = timeoutMs
            ssl = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory)
                .createSocket(plain, host, 443, true) as javax.net.ssl.SSLSocket
            ssl.soTimeout = timeoutMs
            ssl.startHandshake()
            val out = ssl.outputStream
            out.write(("GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: InternetAzad2026\r\nAccept: */*\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8))
            out.flush()
            val reader = java.io.BufferedReader(java.io.InputStreamReader(ssl.inputStream, Charsets.UTF_8))
            val status = reader.readLine() ?: return null
            val code = status.split(" ").getOrNull(1)?.toIntOrNull() ?: return null
            if (code != 200) return null
            var line: String?
            do {
                line = reader.readLine() ?: return null
            } while (line!!.isNotBlank())
            reader.readText().trim().take(65536).takeIf { it.isNotEmpty() }
        } catch (_: Exception) {
            null
        } finally {
            try { ssl?.close() } catch (_: Exception) {}
            // createSocket(autoClose=true) closes plain with ssl;
            // if the factory threw, plain is still ours to close.
            try { plain.close() } catch (_: Exception) {}
        }
    }

    /** One HTTPS GET body, direct (Proxy.NO_PROXY) — the correct
     *  transport ONLY when no tunnel is up, or when the URL names
     *  a literal IP (a geo lookup OF that IP, not of "my" IP). */
    private fun httpsGetDirect(host: String, path: String, timeoutMs: Int = 8000): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = URL("https://$host$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection
            conn.connectTimeout = timeoutMs
            conn.readTimeout = timeoutMs
            conn.setRequestProperty("User-Agent", "InternetAzad2026")
            if (conn.responseCode != 200) return null
            conn.inputStream.bufferedReader().use { it.readText() }.trim()
                .take(65536).takeIf { it.isNotEmpty() }
        } catch (_: Exception) { null } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /** How the exit IP must be read right now. SOCKS = a local
     *  proxy port carries the lookup through the tunnel;
     *  OPENVPN_EGRESS / WIREGUARD_EGRESS = no local proxy exists,
     *  the connected server's IP IS the exit; NONE = no tunnel,
     *  direct lookup is correct. */
    enum class ExitSource { NONE, SOCKS, OPENVPN_EGRESS, WIREGUARD_EGRESS }

    data class ActiveTunnel(val source: ExitSource, val socksPort: Int = -1, val tag: String? = null,
                          val socksAuth: Pair<String, String>? = null)

    fun activeTunnel(ctx: Context): ActiveTunnel {
        // ONE VPN at a time on Android, but stale flags linger —
        // live service state wins over prefs, and a tunnel that
        // IS up must never fall through to a direct lookup.
        try {
            if (VpnClientService.isRunning) {
                val p = VpnClientService.sessionSocksPort
                if (p > 0) return ActiveTunnel(ExitSource.SOCKS, p, VpnClientService.sessionTag)
                // Up, but the real port is unknown (dynamic port):
                // report the tunnel with no usable proxy — callers
                // show "—", never the direct IP.
                return ActiveTunnel(ExitSource.SOCKS, -1, VpnClientService.sessionTag)
            }
        } catch (_: Exception) {}
        try {
            if (WgDirect.isReallyUp(ctx)) return ActiveTunnel(ExitSource.WIREGUARD_EGRESS, -1, "wireguard")
        } catch (_: Exception) {}
        // v1.17 item 1(a) — the PSIPHON branch. During a Psiphon
        // chain neither VpnClientService nor WgDirect runs (the
        // WARP leg is SOCKS-only; PsiphonVpnService owns its own
        // TUN), so without this the function returned NONE and
        // exitIps()/exitIpProbe() did a DIRECT lookup — the phone's
        // direct IP (Iran) — and stampExitFromTunnel overwrote the
        // engine-stamped NL/US country with Iran. When the Psiphon
        // status file says "connected|", the exit IP rides the
        // Psiphon SOCKS (10808 by default) and is the real
        // final-hop exit.
        try {
            // v1.19 (audit BUG-33): the shared liveness check —
            // a fresh heartbeat is a live Psiphon session even
            // when the status row was cleared (the v1.18 fix).
            val status = try { PsiphonConnect.status(ctx) } catch (_: Exception) { "" }
            val age = try { PsiphonConnect.heartbeatAgeMs(ctx) } catch (_: Exception) { null }
            if (PsiphonLivePure.isPsiphonLive(status, age)) {
                val p = try { PsiphonOptions.localPort(ctx) } catch (_: Exception) { -1 }
                return ActiveTunnel(ExitSource.SOCKS, p, "psiphon")
            }
        } catch (_: Exception) {}
        return ActiveTunnel(ExitSource.NONE)
    }

    /** Exit IP (v4 + v6) + geo for the speed-test panel and any
     *  other exit display. Worker threads only (blocking, ~11s
     *  worst case: the v4, v6 and geo fetches run in parallel).
     *  SOCKS: all three ride the tunnel. Egress (WG): the server
     *  IP is the exit; its geo comes from a literal-IP lookup
     *  (direct is fine there — it looks up THAT IP, not ours).
     *  No tunnel: direct, exactly as before. Null when nothing
     *  usable could be read — the panel shows "—". */
    fun fetchExitGeo(ctx: Context): SpeedTestPanelPure.GeoInfo? {
        val tunnel = activeTunnel(ctx)
        return when (tunnel.source) {
            ExitSource.SOCKS -> {
                if (tunnel.socksPort <= 0) return null
                fetchExitParallel(ctx, tunnel.socksPort, tunnel.socksAuth)
            }
            ExitSource.WIREGUARD_EGRESS -> {
                val (v4, v6) = WgDirect.egressEndpointIps(ctx) ?: return null
                val primary = v4 ?: v6 ?: return null
                combineExit(v4, v6, fetchGeoForIp(primary))
            }
            // SIMPLE APP: no OpenVPN engine ships — activeTunnel
            // never reports this source; the branch exists only
            // because the when is exhaustive over ExitSource.
            ExitSource.OPENVPN_EGRESS -> null
            ExitSource.NONE -> fetchExitParallel(null, -1)
        }
    }
    /** Merge measured IPs with a geo answer into one GeoInfo.
     *  ip = v4 preferred, else v6, else the geo answer's IP.
     *  ipv6 = the measured v6, else the geo IP when it is v6,
     *  else "" ("—" on screen — never a fake value). A geo
     *  failure with known IPs still returns the IPs. */
    private fun combineExit(v4: String?, v6: String?, geo: SpeedTestPanelPure.GeoInfo?): SpeedTestPanelPure.GeoInfo? {
        val ip = v4 ?: v6 ?: geo?.ip?.takeIf { it.isNotBlank() } ?: return null
        val ipv6 = v6 ?: geo?.ip?.takeIf { isIpv6(it) } ?: ""
        if (geo == null) {
            return SpeedTestPanelPure.GeoInfo(
                ip = ip, country = "", countryCode = "", city = "",
                postal = "", timezone = "", lat = null, lon = null, ipv6 = ipv6)
        }
        return geo.copy(ip = ip, ipv6 = ipv6)
    }

    /** (v4, v6) exit IPs via one transport: SOCKS port, or
     *  direct when socksPort <= 0. api.ipify.org answers IPv4,
     *  api6.ipify.org is IPv6-only, so a tunnel with no v6
     *  simply fails that leg (verified against ipify's docs). */
    private fun fetchIps(ctx: Context?, socksPort: Int, auth: Pair<String, String>? = null): Pair<String?, String?> {
        var v4: String? = null
        var v6: String? = null
        val latch = java.util.concurrent.CountDownLatch(2)
        fun get(host: String, path: String): String? =
            if (socksPort > 0) socksTlsGet(ctx, socksPort, host, path, auth = auth)
            else httpsGetDirect(host, path)
        Thread {
            try { v4 = get("api.ipify.org", "/")?.trim()?.takeIf { it.matches(ipRe) } }
            catch (_: Exception) {} finally { latch.countDown() }
        }.apply { isDaemon = true }.start()
        Thread {
            try { v6 = get("api6.ipify.org", "/")?.trim()?.takeIf { isIpv6(it) } }
            catch (_: Exception) {} finally { latch.countDown() }
        }.apply { isDaemon = true }.start()
        try { latch.await(11, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
        return v4 to v6
    }

    /** v4 + v6 + geo in parallel under one ~11s deadline (same
     *  two geo sources the panel used before: api.ip.sb/geoip,
     *  then ip-api.com). */
    private fun fetchExitParallel(ctx: Context?, socksPort: Int, auth: Pair<String, String>? = null): SpeedTestPanelPure.GeoInfo? {
        var geo: SpeedTestPanelPure.GeoInfo? = null
        val latch = java.util.concurrent.CountDownLatch(1)
        fun get(host: String, path: String): String? =
            if (socksPort > 0) socksTlsGet(ctx, socksPort, host, path, auth = auth)
            else httpsGetDirect(host, path)
        Thread {
            try {
                geo = get("api.ip.sb", "/geoip")?.let { SpeedTestPanelPure.parseGeoIpSb(it) }
                    ?: get("ip-api.com", "/json/?fields=status,country,countryCode,city,zip,lat,lon,timezone")
                        ?.let { SpeedTestPanelPure.parseGeoIpApi(it) }
            } catch (_: Exception) {} finally { latch.countDown() }
        }.apply { isDaemon = true }.start()
        val (v4, v6) = fetchIps(ctx, socksPort)
        try { latch.await(2, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
        return combineExit(v4, v6, geo)
    }

    /** Geo of one literal IP (the egress server): a direct fetch
     *  is correct here — the endpoint looks up the IP in the
     *  path, not the caller. Primary api.ip.sb, ip-api fallback
     *  (same two sources the panel used before). */
    private fun fetchGeoForIp(ip: String): SpeedTestPanelPure.GeoInfo? {
        return try {
            httpsGetDirect("api.ip.sb", "/geoip/$ip")
                ?.let { SpeedTestPanelPure.parseGeoIpSb(it) }
                ?: httpsGetDirect("ip-api.com", "/json/$ip?fields=status,country,countryCode,city,zip,lat,lon,timezone")
                    ?.let { SpeedTestPanelPure.parseGeoIpApi(it) }
        } catch (_: Exception) { null }
    }

    /** (v4, v6) exit IPs for the active tunnel, or the direct
     *  IPs when no tunnel is up. Nulls when unknowable. */
    fun exitIps(ctx: Context): Pair<String?, String?> {
        val t = activeTunnel(ctx)
        return when (t.source) {
            ExitSource.SOCKS ->
                if (t.socksPort > 0) fetchIps(ctx, t.socksPort, t.socksAuth) else null to null
            ExitSource.WIREGUARD_EGRESS -> WgDirect.egressEndpointIps(ctx) ?: (null to null)
            // SIMPLE APP: no OpenVPN engine ships — activeTunnel
            // never reports this source (see fetchExitGeo).
            ExitSource.OPENVPN_EGRESS -> null to null
            ExitSource.NONE -> fetchIps(null, -1)
        }
    }

    /** Display exit IP, v4 preferred else v6 — tunnel-aware
     *  (see fetchExitGeo). Null when unknowable; never the
     *  direct IP while a tunnel is up. */
    fun exitIpProbe(ctx: Context): String? {
        val (v4, v6) = exitIps(ctx)
        return v4 ?: v6
    }

    /** Display exit IP (v4 preferred, else v6) — tunnel-aware,
     *  same rule as exitIpProbe(ctx). No-Context form for the
     *  existing callers (AppLog, SessionHistory): without a
     *  Context the SOCKS auth prefs cannot be read (an
     *  auth-requiring proxy fails closed) and WG liveness
     *  cannot be checked (the last recorded egress is used,
     *  cleared on every disconnect). A tunnel that is up
     *  NEVER falls through to a direct lookup here. */
    fun exitIpProbe(): String? {
        try {
            if (VpnClientService.isRunning) {
                val p = VpnClientService.sessionSocksPort
                if (p <= 0) return null
                return socksTlsGet(null, p, "api.ipify.org", "/", 8000)
                    ?.trim()?.takeIf { it.matches(ipRe) }
                    ?: socksTlsGet(null, p, "api6.ipify.org", "/", 8000)
                        ?.trim()?.takeIf { isIpv6(it) }
            }
        } catch (_: Exception) {}
        try {
            WgDirect.lastEgressIp()?.let { return it }
        } catch (_: Exception) {}
        return directExitIpProbe()
    }

    /** Plain direct fetch, the LAST resort of exitIpProbe()
     *  above: reached only when no tunnel is up (every live
     *  tunnel returns before it). It must never be shown as
     *  the exit IP while a tunnel is up — exitIpProbe() is
     *  the display path. */
    private fun directExitIpProbe(): String? {
        val urls = listOf("https://api.ipify.org", "https://checkip.amazonaws.com")
        for (u in urls) {
            try {
                val c = URL(u).openConnection(Proxy.NO_PROXY) as HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                c.requestMethod = "GET"
                if (c.responseCode == 200) {
                    val body = c.inputStream.bufferedReader().use { it.readText() }.trim()
                    if (body.matches(ipRe)) return body
                }
            } catch (_: Exception) {}
        }
        return null
    }

    /** Boolean form kept for the engine paths
     *  (fallback check, watchdog, emergency check). */
    fun socksProbe(ctx: Context, port: Int): Boolean =
        socksProbeDetailed(ctx, port).first

    /** Raw SOCKS5 CONNECT for callers that speak HTTP(S)
     *  themselves (SpeedTest, 2.25 Group F X2-H1): the
     *  connected socket, or null when the proxy cannot be
     *  reached, auth fails, or the CONNECT is refused.
     *  Same auth rule as the probe above: an explicit pair
     *  wins, else the local-proxy prefs (a null ctx fails
     *  closed on auth-requiring proxies). The caller owns
     *  the socket (timeouts, close). */
    fun socksSocket(ctx: Context?, port: Int, host: String, remotePort: Int,
                    auth: Pair<String, String>? = null, noAuth: Boolean = false): java.net.Socket? =
        socksConnect(ctx, port, host, remotePort, auth, noAuth).first

    /**
     * v1.39 (K/ProbeGatePure) — one HTTPS GET /generate_204 through
     * a local SOCKS port, NO auth (Psiphon's SOCKS needs none — B10).
     * True when the tunnel answers with any HTTP status on 443.
     * The old gate probed plain HTTP port 80 ONLY, so a tunnel
     * whose egress blocks port 80 while passing 443 was killed
     * although real user traffic (overwhelmingly HTTPS on 443)
     * works fine. The gate passes when EITHER the 80 probe or
     * this 443 probe carries traffic (ProbeGatePure.gatePass).
     */
    fun httpsProbeThroughSocks(ctx: Context?, port: Int, host: String = "www.gstatic.com"): Boolean {
        val (plain, _) = socksConnect(ctx, port, host, 443, noAuth = true)
        if (plain == null) return false
        var ssl: javax.net.ssl.SSLSocket? = null
        return try {
            plain.soTimeout = 5000
            ssl = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory)
                .createSocket(plain, host, 443, true) as javax.net.ssl.SSLSocket
            ssl.soTimeout = 5000
            ssl.startHandshake()
            val out = ssl.outputStream
            out.write(("GET /generate_204 HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n")
                .toByteArray(Charsets.UTF_8))
            out.flush()
            val line = java.io.BufferedReader(java.io.InputStreamReader(ssl.inputStream, Charsets.UTF_8)).readLine()
                ?: return false
            val code = line.split(" ").getOrNull(1)?.toIntOrNull()
            code != null && code in 100..599
        } catch (_: Exception) {
            false
        } finally {
            try { ssl?.close() } catch (_: Exception) {}
            try { plain.close() } catch (_: Exception) {}
        }
    }

    /**
     * v1.39 (F) — freeport's judge as a real download through the
     * SOCKS proxy (no auth — B10): GET [FreeportJudgePure.judgeUrl]
     * (2 MB) over HTTPS, first look inside
     * [FreeportJudgePure.JUDGE_WINDOW_MS] (2.5 s), then — only when
     * the first look carried NOTHING — a second look inside
     * [FreeportJudgePure.DEAD_CHECK_MS] (8 s, slow lines take
     * seconds to the first byte). Returns (firstBytes, secondBytes),
     * each null when that look carried nothing (the second is null
     * when the first already carried — it never runs). The caller
     * judges with [FreeportJudgePure.judgeVerdict]: CARRIES when
     * EITHER look carried bytes, DEAD only when both carried none.
     * Never throws.
     */
    fun downloadThroughSocks(ctx: Context?, port: Int): Pair<Long?, Long?> {
        // v1.41 (log 6RyQ): the look's OWN deadline governs the SOCKS
        // connect, the TLS handshake and every read. v1.39/v1.40 set
        // soTimeout = 1 s before startHandshake() and broke the body
        // loop on the first 1 s read timeout — a fronted-meek tunnel
        // needs several CDN round trips per TLS handshake, so every
        // look failed and live tunnels were judged DEAD and demoted.
        // A completed handshake through the tunnel is proof by itself
        // (JudgeEvidencePure.lookResult).
        fun oneLook(timeoutMs: Long): Long? {
            val deadline = System.currentTimeMillis() + timeoutMs
            val (plain, _) = socksConnect(ctx, port, "speed.cloudflare.com", 443, noAuth = true,
                timeoutMs = JudgeEvidencePure.socksConnectMs(timeoutMs))
            if (plain == null) return null
            var ssl: javax.net.ssl.SSLSocket? = null
            var handshakeDone = false
            var total = 0L
            return try {
                val leftForHandshake = deadline - System.currentTimeMillis()
                if (leftForHandshake <= 0) return null
                plain.soTimeout = JudgeEvidencePure.handshakeTimeoutMs(leftForHandshake)
                ssl = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory)
                    .createSocket(plain, "speed.cloudflare.com", 443, true) as javax.net.ssl.SSLSocket
                ssl.soTimeout = JudgeEvidencePure.handshakeTimeoutMs(leftForHandshake)
                ssl.startHandshake()
                handshakeDone = true
                val path = FreeportJudgePure.judgeUrl(FreeportJudgePure.JUDGE_BYTES)
                    .removePrefix("https://speed.cloudflare.com")
                val out = ssl.outputStream
                out.write(("GET $path HTTP/1.1\r\nHost: speed.cloudflare.com\r\nConnection: close\r\n\r\n")
                    .toByteArray(Charsets.UTF_8))
                out.flush()
                val inp = ssl.inputStream
                val buf = ByteArray(16 * 1024)
                var headerDone = false
                var head = StringBuilder()
                while (total < FreeportJudgePure.JUDGE_BYTES) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) break
                    ssl.soTimeout = JudgeEvidencePure.readSliceMs(left)
                    val n = try {
                        inp.read(buf)
                    } catch (_: java.net.SocketTimeoutException) {
                        // A slow slice is NOT end-of-stream.
                        if (JudgeEvidencePure.continueAfterReadTimeout(deadline - System.currentTimeMillis())) continue else break
                    } catch (_: Exception) { -1 }
                    if (n < 0) break
                    if (!headerDone) {
                        // Headers may span reads — count only the
                        // body bytes after the blank line.
                        head.append(String(buf, 0, n, Charsets.ISO_8859_1))
                        val sep = head.indexOf("\r\n\r\n")
                        if (sep < 0) continue
                        total += (head.length - (sep + 4)).toLong()
                        headerDone = true
                        head = StringBuilder()
                    } else {
                        total += n.toLong()
                    }
                    if (total > 0) break // any body bytes = carries; no need for the full 2 MB
                }
                JudgeEvidencePure.lookResult(total, handshakeDone)
            } catch (_: Exception) {
                JudgeEvidencePure.lookResult(total, handshakeDone)
            } finally {
                try { ssl?.close() } catch (_: Exception) {}
                try { plain.close() } catch (_: Exception) {}
            }
        }
        val first = try { oneLook(FreeportJudgePure.JUDGE_WINDOW_MS) } catch (_: Exception) { null }
        if (first != null) return first to first
        val second = try { oneLook(FreeportJudgePure.DEAD_CHECK_MS) } catch (_: Exception) { null }
        return first to second
    }

    /** OpenVPN direct session: probe the exit IP
     *  through the TUN. */
    fun verifyOvpn(ctx: Context, kind: String, tag: String, name: String,
                   alive: () -> Boolean) {
        if (!begin(ctx, kind, tag, name)) return
        Thread {
            try {
                if (!alive()) return@Thread
                // 1.78: directExitIpProbe, NOT the display
                // exitIpProbe — for OpenVPN the direct fetch rides
                // the TUN (no disallowed app), so it is a real-
                // traffic proof; the display path must never
                // show a direct result as the exit.
                val ip = directExitIpProbe()
                if (!alive()) return@Thread
                finish(ctx, kind, tag, name,
                    if (ip != null) "PROVEN" else "DEAD",
                    if (ip != null) "واقعاً وصل است (IP خروجی: $ip)"
                    else "وصل نیست — IP خروجی از تونل خوانده نشد",
                    if (ip != null) "really connected (exit IP: $ip)"
                    else "not connected — no exit IP could be read through the tunnel")
            } catch (_: Exception) {}
        }.start()
    }

    /** A session that cannot be probed from
     *  inside the app (OVPN chains: the chain
     *  TUN disallows the app's own traffic).
     *  Records the reason instead of a fake
     *  verdict. */
    fun skip(ctx: Context, kind: String, tag: String, name: String,
             reasonFa: String, reasonEn: String) {
        if (!begin(ctx, kind, tag, name)) return
        finish(ctx, kind, tag, name, "SKIP", reasonFa, reasonEn)
    }
}
