package com.renamer

import org.json.JSONArray
import org.json.JSONObject

/**
 * SIMPLE APP (v1.0): moved verbatim from FreeNet's ChainEngine (which is
 * deleted in this app — no chains exist here). The free-WARP
 * wireguard-udp rung proves its .conf through this builder
 * (WarpFree.proveWgConfSilent), so the builder lives on as a pure
 * function. No Android dependency; JVM-testable.
 */
object WgOutboundPure {

    /** 3.07: the same outbound builder from raw .conf
     *  TEXT (no saved tunnel needed), so the free-config
     *  test can probe a freshly fetched config before it
     *  is saved — and so can any other caller that holds
     *  a conf in memory. The parse, the domain-endpoint
     *  pre-resolve and the reserved-bytes handling are
     *  exactly the saved-tunnel path's. */
    fun wgOutboundConf(conf: String, tag: String): JSONObject? {
        return try {
            var section = ""
            var priv = ""
            var addr = ""
            var pub = ""
            var endpoint = ""
            val allowed = mutableListOf<String>()
            var keepAlive = 0
            var psk = ""
            var reservedRaw = ""
            for (raw in conf.lines()) {
                val line = raw.trim()
                if (line.startsWith("[")) {
                    section = line
                    continue
                }
                val kv = line.split("=", limit = 2)
                if (kv.size != 2) continue
                val k = kv[0].trim()
                val v = kv[1].trim()
                when {
                    section.contains("Interface") && k == "PrivateKey" -> priv = v
                    section.contains("Interface") && k == "Address" -> addr = v.split(",").firstOrNull()?.trim() ?: ""
                    section.contains("Peer") && k == "PublicKey" -> pub = v
                    section.contains("Peer") && k == "Endpoint" -> endpoint = v
                    section.contains("Peer") && k == "AllowedIPs" -> allowed += v.split(",").map { it.trim() }.filter { it.isNotBlank() }
                    section.contains("Peer") && k == "PersistentKeepalive" -> keepAlive = v.toIntOrNull() ?: 0
                    section.contains("Peer") && k == "PresharedKey" -> psk = v
                    section.contains("Interface") && k == "Reserved" -> reservedRaw = v
                }
            }
            if (priv.isBlank() || pub.isBlank() || endpoint.isBlank()) return null
            if (addr.isBlank()) addr = "10.0.0.2/32"
            if (allowed.isEmpty()) allowed += "0.0.0.0/0"
            // 2.60: pre-resolve a DOMAIN endpoint to
            // an IP before handing it to Xray. The
            // WireGuard device resolves its peer
            // through Go's resolver, which on
            // Android often cannot use the system
            // DNS — so a domain endpoint silently
            // never handshakes, and the chain (and
            // the WG test, which shares this
            // builder) looks connected but carries
            // no traffic, while the same tunnel
            // connects fine directly (the system
            // backend resolves via Android DNS).
            // WireGuard has no SNI, so pinning the
            // resolved IP is cryptographically
            // safe; on any failure the domain is
            // kept exactly as before. Runs only on
            // chain-start / test threads, never UI.
            val effEndpoint = try {
                val host: String
                val port: String
                if (endpoint.startsWith("[")) {
                    host = endpoint.substringAfter("[").substringBefore("]")
                    port = endpoint.substringAfter("]:", "")
                } else {
                    host = endpoint.substringBeforeLast(":")
                    port = endpoint.substringAfterLast(":", "")
                }
                val isIp = host.matches(Regex("^[0-9]{1,3}(\\.[0-9]{1,3}){3}$")) || host.contains(":")
                if (!isIp && port.isNotBlank()) {
                    val addrs = java.net.InetAddress.getAllByName(host)
                    val v4 = addrs.firstOrNull { it.hostAddress?.contains(".") == true && !it.hostAddress!!.contains(":") }
                    val picked = v4 ?: addrs.firstOrNull()
                    if (picked?.hostAddress != null) {
                        val ip = picked.hostAddress!!
                        if (ip.contains(":")) "[$ip]:$port" else "$ip:$port"
                    } else endpoint
                } else endpoint
            } catch (_: Exception) { endpoint }
            JSONObject().apply {
                put("protocol", "wireguard")
                put("tag", tag)
                put("settings", JSONObject().apply {
                    put("secretKey", priv)
                    put("address", JSONArray().put(addr))
                    put("mtu", 1420)
                    put("peers", JSONArray().put(JSONObject().apply {
                        put("publicKey", pub)
                        put("endpoint", effEndpoint)
                        put("allowedIPs", JSONArray().apply {
                            for (a in allowed) put(a)
                        })
                        if (keepAlive > 0) put("keepAlive", keepAlive)
                        if (psk.isNotBlank()) put("preSharedKey", psk)
                    }))
                    // 2.51: Xray's WireGuard settings take
                    // "reserved" (exactly 3 bytes, base64
                    // in JSON). Our builder dropped it, so
                    // a server expecting reserved bytes
                    // rejected the handshake — the chain
                    // looked connected but carried no
                    // traffic. Conf forms: "1, 2, 3" |
                    // base64 | hex; anything else keeps
                    // the old behaviour (omitted).
                    val reservedB64: String? = try {
                        val bytes: ByteArray? = when {
                            reservedRaw.contains(",") -> {
                                val parts = reservedRaw.split(",").map { it.trim().toIntOrNull() ?: -1 }
                                if (parts.size == 3 && parts.all { it in 0..255 }) {
                                    parts.map { it.toByte() }.toByteArray()
                                } else null
                            }
                            reservedRaw.isNotBlank() -> {
                                try {
                                    val d = android.util.Base64.decode(reservedRaw, android.util.Base64.DEFAULT)
                                    if (d.size == 3) d else null
                                } catch (_: Exception) {
                                    val h = reservedRaw.trim()
                                    if (h.length == 6 && h.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
                                        ByteArray(3) { i -> h.substring(i * 2, i * 2 + 2).toInt(16).toByte() }
                                    } else null
                                }
                            }
                            else -> null
                        }
                        bytes?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
                    } catch (_: Exception) { null }
                    if (reservedB64 != null) put("reserved", reservedB64)
                })
            }
        } catch (_: Exception) { null }
    }
}
