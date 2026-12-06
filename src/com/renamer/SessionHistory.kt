package com.renamer

import android.content.Context
import android.net.TrafficStats
import android.os.Process
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Monitoring 1.72 — session history, live counters and
 *  the pure helpers behind them.
 *
 *  What it records: one record per real tunnel session
 *  (v2ray / smart / emergency / cloudflare / warp through
 *  VpnClientService, wireguard/amnezia through WgDirect,
 *  openvpn through OvpnEngine). A record holds ONLY what
 *  the app already knows or measured itself: section,
 *  config/tunnel/profile NAME (never a config link, key
 *  or password), protocol, gateway host, start/end time,
 *  bytes through the tunnel interfaces, exit IP + country
 *  (measured through the tunnel, see below), latency
 *  samples (generate_204 through the tunnel) and peak
 *  speeds. Nothing is invented: a field with no data
 *  stays blank and the UI shows "—" for it.
 *
 *  Where the numbers come from:
 *   - bytes: /proc/net/dev, tunnel interfaces only
 *     (tun|wg|awg|amnezia|ovpn|ppp) — the same source
 *     WidgetCard.totalTunnelBytes() and
 *     VpnNotification.currentSpeedsKbps() already read.
 *     parseTunnelBytes() is the pure parser both share
 *     now; WidgetCard delegates to it. EXCEPTION —
 *     the "warp" (MASQUE) section, 1.73 (D): its real
 *     traffic is the aether CLI's MASQUE stream, which
 *     runs as a child of the app (same UID) and is
 *     excluded from the VPN (the app's own package is
 *     disallowed from the TUN), so it bypasses tun0
 *     entirely and the TUN counters never move while
 *     the tunnel carries real traffic (the user saw
 *     52.5 KB/s in the status bar with 0 B here).
 *     A warp session therefore reads the app UID's
 *     counters (TrafficStats.getUidRxBytes/TxBytes —
 *     the CLI's sockets are tagged with the app UID),
 *     falling back to the TUN counters when the
 *     platform does not provide UID stats. See
 *     selectSessionBytes() / sessionBytesSplit().
 *     Every other section keeps the TUN counters.
 *   - live speeds: VpnNotification.currentSpeedsKbps(),
 *     sampled by the Monitoring page's poller.
 *   - exit IP: ConnVerify.exitIpProbe() (plain fetch,
 *     rides the TUN while a session is live) + geo via
 *     GeoFlag.lookupSync(); v2ray sessions ALSO have the
 *     through-tunnel egress GeoFlag.measureEgress() stores
 *     per config — the page prefers that when present.
 *   - latency: GET https://www.gstatic.com/generate_204
 *     (the same address the ping routes use), timed.
 *   - drops/reconnects: counted, not guessed. A session
 *     counts as a DROP when it ends with an error or
 *     lasted under FLAP_MS. A session counts as a
 *     RECONNECT when it starts within QUICK_RESTART_MS
 *     of the previous session's end (same section, or
 *     while another session was still open and got
 *     superseded). Both counters live in prefs and are
 *     shown as totals, never per-session blame.
 *   - a session under MIN_KEEP_MS with zero bytes is
 *     NOT stored (a failed tap, not a session) — but it
 *     still counts as a drop when it ended in error.
 *
 *  Storage: prefs "renamer_monitor_sessions" —
 *  "sessions" (JSON array, newest first, cap 30),
 *  "open" (the currently-open session, if any),
 *  "rev" (bumped on every mutation, so the page knows
 *  when to rebuild the history list), today/total byte
 *  counters and the drops/reconnects counters. No new
 *  permissions, no background service, no files.
 *
 *  Honesty rule: every public function here is wrapped
 *  so it can never throw into a connect/disconnect
 *  path — the recorders are called from engine hooks
 *  and must be invisible when they fail. */
object SessionHistory {

    const val PREFS = "renamer_monitor_sessions"
    const val KEY_SESSIONS = "sessions"
    const val KEY_OPEN = "open"
    const val KEY_REV = "rev"
    const val KEY_TODAY_DATE = "today_date"
    const val KEY_TODAY_RX = "today_rx"
    const val KEY_TODAY_TX = "today_tx"
    const val KEY_TOTAL_RX = "total_rx"
    const val KEY_TOTAL_TX = "total_tx"
    const val KEY_DROPS = "drops"
    const val KEY_RECONNECTS = "reconnects"
    /** 2.21 (ITEM 6) — the reviver engine on/off event
     *  log, same prefs store as the sessions: JSON array
     *  of {on, at, origin}, newest first, cap 30. */
    const val KEY_ENGINE_EVENTS = "engine_events"
    const val MAX_ENGINE_EVENTS = 30
    const val MAX_SESSIONS = 30
    const val MAX_LATENCY_SAMPLES = 30
    const val QUICK_RESTART_MS = 90_000L
    const val FLAP_MS = 10_000L
    const val MIN_KEEP_MS = 5_000L

    /** 2.22 (U-H3): ONE lock for every session mutation
     *  (begin/end/finishClosed/noteLive/recordLatency/
     *  recordPeak/setExit/markOpenViaReviver/
     *  stampEngineOffOnLatest) — the same pattern as
     *  AppLogMirror's synchronized(lock). The poller, the
     *  engine hooks and the widget paths all touch the
     *  same prefs store from different threads; without
     *  the lock two of them can interleave a read-modify-
     *  write and lose a row (or close the wrong one).
     *  Nested calls from the same thread re-enter the
     *  monitor (begin -> finishClosed, noteLive -> end). */
    private val lock = Any()

    data class Session(
        val section: String,
        val name: String,
        val protocol: String,
        val gateway: String,
        val startMs: Long,
        val endMs: Long, // 0 = still open
        val rxBytes: Long,
        val txBytes: Long,
        val exitIp: String,
        val exitCc: String,
        val exitCountry: String,
        val exitCity: String,
        val latencyAvgMs: Long,
        val latencyMinMs: Long,
        val latencyMaxMs: Long,
        val latencySamples: List<Int>,
        val downPeakKbps: Long,
        val upPeakKbps: Long,
        val quickRestart: Boolean,
        val endedWithError: Boolean,
        val errorText: String,
        // 2.21 (ITEM 6) — the complete-report fields.
        // disconnectReason is a SessionReportPure code
        // ("" = not recorded by any path yet — old rows
        // decode to "" and the report says "unknown"
        // instead of guessing). viaReviver = the connect
        // went via the reviver engine. engineOnMs /
        // engineOffMs = when the engine was turned on /
        // off around this session (0 = not known).
        val disconnectReason: String = "",
        val viaReviver: Boolean = false,
        val engineOnMs: Long = 0L,
        val engineOffMs: Long = 0L,
        // Internal only: session byte-source baselines
        // taken at begin(); never exported, never shown.
        // (1.73 (D): the source is per-section — the TUN
        // counters, or the app-UID counters for warp;
        // see sessionBytesSplit().)
        val baseRx: Long = 0L,
        val baseTx: Long = 0L
    ) {
        val bytes: Long get() = rxBytes + txBytes
        val durationMs: Long get() = if (endMs > startMs) endMs - startMs else 0L
        val isOpen: Boolean get() = endMs == 0L
    }

    // ---------------------------------------------------------------------------------------------
    // Pure helpers (no Context — JVM-tested in TestMain172).
    // ---------------------------------------------------------------------------------------------

    /** (rx, tx) bytes across the tunnel interfaces in
     *  /proc/net/dev lines. Unknown/short lines are
     *  skipped, never counted. */
    fun parseTunnelBytes(lines: List<String>): Pair<Long, Long> {
        var rx = 0L
        var tx = 0L
        for (line in lines) {
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val name = line.substring(0, colon).trim()
            if (!name.startsWith("tun") && !name.startsWith("wg") &&
                !name.startsWith("awg") && !name.startsWith("amnezia") &&
                !name.startsWith("ovpn") && !name.startsWith("ppp")) continue
            val parts = line.substring(colon + 1).trim().split(Regex("\\s+"))
            if (parts.size < 9) continue
            rx += parts[0].toLongOrNull() ?: 0L
            tx += parts[8].toLongOrNull() ?: 0L
        }
        return rx to tx
    }

    /** Live tunnel bytes right now (rx, tx). 0/0 when
     *  /proc/net/dev cannot be read. */
    fun tunnelBytesSplit(): Pair<Long, Long> = try {
        parseTunnelBytes(File("/proc/net/dev").readLines())
    } catch (_: Exception) { 0L to 0L }

    // ---------------------------------------------------------------------------------------------
    // 1.73 (D) — the MASQUE byte source.
    //
    // ROOT CAUSE (device report 2026-11-21 ~04:29):
    // a live free-warp session showed duration, ping
    // and exit IP correctly but «مصرف این نشست: 0»
    // and an empty live graph, while the status bar
    // showed 52.5 KB/s of real traffic. Every byte
    // display read the /proc/net/dev TUN counters
    // (tun0), and for a MASQUE session those counters
    // NEVER move: the tunnel's real traffic is the
    // aether CLI's MASQUE/QUIC stream to Cloudflare,
    // and the CLI is a child process of the app — the
    // same UID — which the VpnService builder
    // disallows from the VPN, so the CLI's traffic
    // bypasses tun0 entirely. The app's own traffic
    // (including every Monitoring probe) is excluded
    // the same way. Only OTHER apps' traffic crosses
    // tun0 — and a user watching the Monitoring page
    // generates none of that. So live bytes, stored
    // bytes, today/total and the graph (a delta of
    // the same counters) all read 0 together, while
    // duration/ping/exit/reconnects — which never
    // touch those counters — all land.
    //
    // FIX: a warp session measures the APP UID's
    // counters instead (TrafficStats.getUidRxBytes /
    // getUidTxBytes). The CLI's sockets are tagged
    // with the app UID, so its MASQUE traffic — the
    // tunnel's real, outer traffic, i.e. what the
    // status bar and the carrier meter — IS counted
    // there, and it moves whenever the tunnel carries
    // traffic. The only contamination is the app's
    // own direct traffic (probes, geo lookups, a
    // subscription fetch mid-session — kilobytes).
    // When the platform does not provide UID stats
    // (both calls return -1) the TUN counters are
    // used instead, i.e. the old behaviour. Every
    // other section keeps the TUN counters untouched.
    // ---------------------------------------------------------------------------------------------

    /** This UID's cumulative (rx, tx) bytes since
     *  boot, or (-1, -1) when the platform does not
     *  provide per-UID stats. Never throws. */
    fun uidBytesSplit(): Pair<Long, Long> = try {
        val uid = Process.myUid()
        val rx = TrafficStats.getUidRxBytes(uid)
        val tx = TrafficStats.getUidTxBytes(uid)
        if (rx < 0 || tx < 0) -1L to -1L else rx to tx
    } catch (_: Exception) { -1L to -1L }

    /** Pure selector (JVM-tested in TestMain173D):
     *  which cumulative counter pair is this
     *  session's byte source. "warp" reads the UID
     *  counters when the platform provides them;
     *  anything else — and warp when UID stats are
     *  unavailable — reads the TUN counters. */
    fun selectSessionBytes(
        section: String,
        uidAvailable: Boolean,
        uidRx: Long,
        uidTx: Long,
        tunRx: Long,
        tunTx: Long
    ): Pair<Long, Long> =
        if (section == "warp" && uidAvailable) uidRx to uidTx else tunRx to tunTx

    /** Cumulative (rx, tx) for [section]'s byte source
     *  right now. 0/0 only when both sources fail. */
    fun sessionBytesSplit(section: String): Pair<Long, Long> = try {
        val (trx, ttx) = tunnelBytesSplit()
        val (urx, utx) = if (section == "warp") uidBytesSplit() else -1L to -1L
        selectSessionBytes(section, urx >= 0 && utx >= 0, urx, utx, trx, ttx)
    } catch (_: Exception) { 0L to 0L }

    /** (down, up) KB/s from two cumulative (rx, tx)
     *  samples; (-1, -1) when unusable (no previous
     *  sample, gap under 1s, clock backwards, a
     *  counter reset). Pure — JVM-tested in
     *  TestMain173D. The Monitoring poller feeds it
     *  with the open session's own bytes, so the
     *  live graph is the delta of exactly the numbers
     *  the «مصرف این نشست» line shows. */
    fun speedFromSamples(
        prevRx: Long,
        prevTx: Long,
        prevMs: Long,
        rx: Long,
        tx: Long,
        nowMs: Long
    ): Pair<Long, Long> {
        if (prevMs <= 0) return -1L to -1L
        val down = rateKbps(rx - prevRx, nowMs - prevMs)
        val up = rateKbps(tx - prevTx, nowMs - prevMs)
        if (down < 0 || up < 0) return -1L to -1L
        return down to up
    }

    /** KB/s from a byte delta over a time delta; -1 when
     *  the delta is unusable (no baseline yet, clock went
     *  backwards, counters reset). */
    fun rateKbps(deltaBytes: Long, deltaMs: Long): Long {
        if (deltaBytes < 0 || deltaMs < 1000) return -1L
        return deltaBytes * 1000 / deltaMs / 1024
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
        bytes < 1024 * 1024 * 1024 -> String.format(Locale.US, "%.1f MB", bytes / 1048576.0)
        else -> String.format(Locale.US, "%.1f GB", bytes / 1073741824.0)
    }

    /** 2.22 (L18/U-L5): a negative input (clock moved
     *  back while a session is open) clamps to 0 — a
     *  duration never prints as "-5s". */
    fun formatDuration(ms: Long): String {
        val s = maxOf(0L, ms) / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        return when {
            h > 0 -> "${h}h ${m}m"
            m > 0 -> "${m}m"
            else -> "${s}s"
        }
    }

    /** "HH:mm" for a millis timestamp. */
    fun formatClock(millis: Long): String = try {
        SimpleDateFormat("HH:mm", Locale.US).format(Date(millis))
    } catch (_: Exception) { "" }

    /** "yyyy-MM-dd" for a millis timestamp (local day). */
    fun dayKey(millis: Long): String = try {
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))
    } catch (_: Exception) { "" }

    /** "2026-11-21 02:31" — the history row's date. */
    fun formatDayTime(millis: Long): String = try {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(millis))
    } catch (_: Exception) { "" }

    /** Protocol from a config link's scheme, or "" when
     *  the link is null, has no scheme, or its scheme is
     *  not a tunnel protocol the app knows. Never returns
     *  the link itself. */
    fun protocolFromLink(link: String?): String {
        if (link.isNullOrBlank()) return ""
        val scheme = link.substringBefore("://", "").trim().lowercase(Locale.US)
        if (scheme.isEmpty() || scheme.contains(" ") || scheme.contains("@")) return ""
        return when (scheme) {
            "vless", "vmess", "trojan", "trojan-go", "ss", "shadowsocks",
            "hysteria2", "hysteria", "tuic", "socks", "http", "wireguard" -> scheme
            else -> ""
        }
    }

    /** Gateway host from a config link ("uuid@host:port"
     *  form), or "" when it cannot be read. vmess links
     *  carry a base64 blob, not a host — they return ""
     *  here; the v2ray engine hook passes the real host
     *  from the built config JSON instead. Never returns
     *  the link itself. */
    fun gatewayFromLink(link: String?): String {
        if (link.isNullOrBlank()) return ""
        return try {
            val after = link.substringAfter("://", "")
            if (after.isBlank() || after == link) return ""
            val hostPart = after.substringAfterLast("@", "")
            if (hostPart.isBlank()) return ""
            val host = hostPart.substringBefore(":").substringBefore("?")
                .substringBefore("/").substringBefore("#").trim()
            if (host.isBlank() || host.contains(" ") || host == after) "" else host
        } catch (_: Exception) { "" }
    }

    /** Gateway host from a WireGuard/Amnezia config text
     *  ("Endpoint = host:port"), or "" when absent. */
    fun gatewayFromWgConf(conf: String?): String {
        if (conf.isNullOrBlank()) return ""
        return try {
            for (raw in conf.lines()) {
                val line = raw.trim()
                if (!line.startsWith("Endpoint", ignoreCase = true)) continue
                val value = line.substringAfter("=", "").trim()
                if (value.isBlank()) continue
                val host = value.substringBefore(":").trim()
                if (host.isNotBlank() && !host.contains(" ")) return host
            }
            ""
        } catch (_: Exception) { "" }
    }

    /** (avg, min, max) latency in ms; (0, 0, 0) when no
     *  samples exist yet — callers check isEmpty first
     *  and show "not measured". */
    fun latencyStats(samples: List<Int>): Triple<Long, Long, Long> {
        if (samples.isEmpty()) return Triple(0L, 0L, 0L)
        var sum = 0L
        var min = Int.MAX_VALUE
        var max = Int.MIN_VALUE
        for (s in samples) {
            sum += s
            if (s < min) min = s
            if (s > max) max = s
        }
        return Triple(sum / samples.size, min.toLong(), max.toLong())
    }

    /** True when a session that starts [gapMs] after the
     *  previous session's end counts as a reconnect:
     *  a positive gap under 90s (0 = superseded while
     *  still open, which is also a reconnect). */
    fun isQuickRestart(gapMs: Long): Boolean = gapMs in 0..QUICK_RESTART_MS

    /** True when a session this short counts as a flap
     *  (a drop) even without an error. */
    fun isFlap(durationMs: Long): Boolean = durationMs in 1 until FLAP_MS

    /** A session is worth keeping in history when it
     *  lasted at least 5s or moved any bytes. Shorter,
     *  zero-byte attempts (a failed tap) are dropped
     *  from history — they still count as a drop when
     *  they ended in error (see end()). */
    fun shouldKeep(durationMs: Long, bytes: Long): Boolean =
        durationMs >= MIN_KEEP_MS || bytes > 0

    /** Today's counters after a day rollover: the stored
     *  date differs from today, so today resets to zero
     *  (totals are untouched). Returns (todayRx, todayTx). */
    fun rolloverToday(storedDate: String, todayDate: String, rx: Long, tx: Long): Pair<Long, Long> =
        if (storedDate.isBlank() || storedDate == todayDate) rx to tx else 0L to 0L

    /** Section display name (smart/emergency/warp get a real
     *  name instead of the raw tag; an unknown section shows
     *  its raw tag). 1.92: ru is the
     *  global Russian choice — checked first. */
    fun sectionDisplay(section: String, fa: Boolean, ru: Boolean = false): String = when (section) {
        "smart" -> if (ru) "Умное" else if (fa) "هوشمند" else "Smart"
        "emergency" -> if (ru) "Экстренное" else if (fa) "اضطراری" else "Emergency"
        "cloudflare" -> if (ru) "Клаудфлер" else if (fa) "کلودفلر" else "Cloudflare"
        "warp" -> if (ru) "WARP" else if (fa) "وارپ" else "Warp"
        "wireguard" -> if (ru) "WireGuard" else if (fa) "وایرگارد" else "WireGuard"
        "openvpn" -> "OpenVPN"
        // 2.22 (H16): a chain session renders its own
        // name, never the raw "chain" tag.
        "chain" -> if (ru) "Двойная цепочка" else if (fa) "زنجیره دوتایی" else "Double chain"
        else -> section
    }

    /** 2.03 (item 7) — the stored free-OpenVPN entry's
     *  brand name must NEVER be stored in a session
     *  record (or rendered from one). The history row
     *  is "OpenVPN • <name> • 15s", so a raw stored
     *  name leaks the brand there, in the detail /
     *  share text and in the live card. The stored
     *  profile keeps its name (invisible); only the
     *  SESSION record is neutralised — at the write
     *  path ([begin]) and at the read path ([decode],
     *  for rows stored by older builds, e.g. the
     *  2026-11-28 00:50 row). Exact match -> "" (the
     *  row shows just "OpenVPN"); a legacy
     *  "TunnelBear <country>" name keeps only the
     *  country part. 2.22 (H9): the same holds for the
     *  pre-2.18 site name (stored as "<name> <CC>
     *  <TCP|UDP> <port>") — exact -> "", prefix ->
     *  the rest. Pure — no Context, no new
     *  dependency (the literal is deliberate: this
     *  must not pull in TunnelBear.kt). */
    fun sanitizeSessionName(name: String?): String {
        val n = name?.trim() ?: ""
        if (n.isEmpty()) return ""
        if (n.equals("TunnelBear", ignoreCase = true)) return ""
        if (n.startsWith("TunnelBear ", ignoreCase = true))
            return n.substring("TunnelBear ".length).trim()
        // 2.22 (H9): the pre-2.18 site name, stored the
        // same way (exact, or "<name> <CC> <TCP|UDP>
        // <port>") — the same strip as above, exact -> "",
        // prefix -> the rest ("JP TCP 443" keeps only the
        // country/protocol/port, never the name).
        if (n.equals("VPN Gate", ignoreCase = true)) return ""
        if (n.startsWith("VPN Gate ", ignoreCase = true))
            return n.substring("VPN Gate ".length).trim()
        return n
    }

    // ---------------------------------------------------------------------------------------------
    // JSON (pure — JVM-tested round-trip).
    // ---------------------------------------------------------------------------------------------

    fun encode(s: Session): JSONObject = JSONObject().apply {
        put("section", s.section)
        put("name", s.name)
        put("protocol", s.protocol)
        put("gateway", s.gateway)
        put("startMs", s.startMs)
        put("endMs", s.endMs)
        put("rx", s.rxBytes)
        put("tx", s.txBytes)
        put("exitIp", s.exitIp)
        put("exitCc", s.exitCc)
        put("exitCountry", s.exitCountry)
        put("exitCity", s.exitCity)
        put("latAvg", s.latencyAvgMs)
        put("latMin", s.latencyMinMs)
        put("latMax", s.latencyMaxMs)
        val arr = JSONArray()
        for (v in s.latencySamples) arr.put(v)
        put("latSamples", arr)
        put("downPeak", s.downPeakKbps)
        put("upPeak", s.upPeakKbps)
        put("quickRestart", s.quickRestart)
        put("endedWithError", s.endedWithError)
        put("errorText", s.errorText)
        put("reason", s.disconnectReason)
        put("viaReviver", s.viaReviver)
        put("engOnMs", s.engineOnMs)
        put("engOffMs", s.engineOffMs)
        put("baseRx", s.baseRx)
        put("baseTx", s.baseTx)
    }

    /** Null when the object is not a session at all
     *  (missing/zero start time, blank section). A
     *  corrupt entry never kills the whole list —
     *  decodeList() skips it. */
    fun decode(obj: JSONObject): Session? {
        return try {
        val start = obj.optLong("startMs", 0L)
        val section = obj.optString("section", "")
        if (start <= 0L || section.isBlank()) return null
        val samples = mutableListOf<Int>()
        val arr = obj.optJSONArray("latSamples")
        if (arr != null) for (i in 0 until arr.length()) samples += arr.optInt(i)
        Session(
            section = section,
            name = sanitizeSessionName(obj.optString("name", "")),
            protocol = obj.optString("protocol", ""),
            gateway = obj.optString("gateway", ""),
            startMs = start,
            endMs = obj.optLong("endMs", 0L),
            rxBytes = obj.optLong("rx", 0L),
            txBytes = obj.optLong("tx", 0L),
            exitIp = obj.optString("exitIp", ""),
            exitCc = obj.optString("exitCc", ""),
            exitCountry = obj.optString("exitCountry", ""),
            exitCity = obj.optString("exitCity", ""),
            latencyAvgMs = obj.optLong("latAvg", 0L),
            latencyMinMs = obj.optLong("latMin", 0L),
            latencyMaxMs = obj.optLong("latMax", 0L),
            latencySamples = samples,
            downPeakKbps = obj.optLong("downPeak", 0L),
            upPeakKbps = obj.optLong("upPeak", 0L),
            quickRestart = obj.optBoolean("quickRestart", false),
            endedWithError = obj.optBoolean("endedWithError", false),
            errorText = obj.optString("errorText", ""),
            disconnectReason = obj.optString("reason", ""),
            viaReviver = obj.optBoolean("viaReviver", false),
            engineOnMs = obj.optLong("engOnMs", 0L),
            engineOffMs = obj.optLong("engOffMs", 0L),
            baseRx = obj.optLong("baseRx", 0L),
            baseTx = obj.optLong("baseTx", 0L)
        )
        } catch (_: Exception) { null }
    }

    fun encodeList(list: List<Session>): String {
        val arr = JSONArray()
        for (s in list) arr.put(encode(s))
        return arr.toString()
    }

    /** Newest first, corrupt entries skipped, capped at
     *  MAX_SESSIONS. Blank/corrupt input -> empty list. */
    fun decodeList(json: String): List<Session> {
        if (json.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            val out = mutableListOf<Session>()
            for (i in 0 until arr.length()) {
                val s = decode(arr.optJSONObject(i) ?: continue) ?: continue
                out += s
                if (out.size >= MAX_SESSIONS) break
            }
            out
        } catch (_: Exception) { emptyList() }
    }

    // ---------------------------------------------------------------------------------------------
    // Shareable session summary (pure — JVM-tested).
    // Never contains a config link, key or password:
    // the record never stores one.
    // ---------------------------------------------------------------------------------------------

    /** 1.92: ru is the global Russian choice — checked
     *  first, fa/en keep their old behaviour. */
    fun exportText(s: Session, fa: Boolean, ru: Boolean = false): String {
        val sb = StringBuilder()
        sb.append(
            if (ru) "Сводка сессии — ${sectionDisplay(s.section, false, true)}"
            else if (fa) "خلاصه نشست — ${sectionDisplay(s.section, true)}"
            else "Session summary — ${sectionDisplay(s.section, false)}").append("\n")
        if (s.name.isNotBlank()) sb.append(if (ru) "Имя: " else if (fa) "نام: " else "Name: ").append(s.name).append("\n")
        if (s.protocol.isNotBlank()) sb.append(if (ru) "Протокол: " else if (fa) "پروتکل: " else "Protocol: ").append(s.protocol).append("\n")
        if (s.gateway.isNotBlank()) sb.append(if (ru) "Сервер: " else if (fa) "سرور: " else "Gateway: ").append(s.gateway).append("\n")
        sb.append(if (ru) "Начало: " else if (fa) "شروع: " else "Started: ").append(formatDayTime(s.startMs)).append("\n")
        if (s.isOpen) {
            sb.append(if (ru) "Статус: всё ещё подключено" else if (fa) "وضعیت: هنوز متصل است" else "Status: still connected").append("\n")
            sb.append(if (ru) "Длительность: " else if (fa) "مدت تا حالا: " else "Duration so far: ")
                .append(formatDuration(System.currentTimeMillis() - s.startMs)).append("\n")
        } else {
            sb.append(if (ru) "Длительность: " else if (fa) "مدت: " else "Duration: ").append(formatDuration(s.durationMs)).append("\n")
        }
        // 2.21 (ITEM 6) — the complete report: disconnect
        // time, disconnect reason (only a RECORDED code —
        // a blank/unknown reason adds no line here, so
        // the 1.92 pins on old rows stay exact), whether
        // the connect went via the reviver engine, and
        // the engine's on/off times when known.
        if (!s.isOpen) {
            sb.append(if (ru) "Отключено: " else if (fa) "قطع: " else "Disconnected: ").append(formatDayTime(s.endMs)).append("\n")
        }
        if (SessionReportPure.isKnownReason(s.disconnectReason)) {
            sb.append(if (ru) "Причина отключения: " else if (fa) "دلیل قطع: " else "Disconnect reason: ")
                .append(SessionReportPure.reasonText(s.disconnectReason, fa, ru)).append("\n")
        }
        // 2.26 (mechanism silence) — the session detail never
        // says it went via the engine, and never lists the
        // engine's on/off timestamps. The fields stay recorded
        // (viaReviver / engineOnMs / engineOffMs); only the
        // display drops them.
        sb.append(if (ru) "Трафик: " else if (fa) "مصرف: " else "Data: ").append(formatBytes(s.bytes))
            .append(" (↓ ").append(formatBytes(s.rxBytes))
            .append(" / ↑ ").append(formatBytes(s.txBytes)).append(")\n")
        if (s.exitIp.isNotBlank() || s.exitCountry.isNotBlank()) {
            sb.append(if (ru) "Выход: " else if (fa) "خروج: " else "Exit: ")
            if (s.exitCountry.isNotBlank()) sb.append(s.exitCountry).append(" ")
            if (s.exitIp.isNotBlank()) sb.append(s.exitIp)
            sb.append("\n")
        } else {
            sb.append(if (ru) "Выход: не измерен" else if (fa) "خروج: اندازه‌گیری نشده" else "Exit: not measured").append("\n")
        }
        if (s.latencySamples.isNotEmpty()) {
            sb.append(if (ru) "Пинг: сред. " else if (fa) "پینگ: میانگین " else "Latency: avg ")
                .append(s.latencyAvgMs).append("ms")
                .append(if (ru) ", мин. " else if (fa) "، کمترین " else ", min ").append(s.latencyMinMs).append("ms")
                .append(if (ru) ", макс. " else if (fa) "، بیشترین " else ", max ").append(s.latencyMaxMs).append("ms\n")
        } else {
            sb.append(if (ru) "Пинг: не измерен" else if (fa) "پینگ: اندازه‌گیری نشده" else "Latency: not measured").append("\n")
        }
        if (s.downPeakKbps > 0 || s.upPeakKbps > 0) {
            sb.append(if (ru) "Пиковая скорость: ↓ " else if (fa) "بیشترین سرعت: ↓ " else "Peak speed: ↓ ")
                .append(s.downPeakKbps).append(" KB/s / ↑ ")
                .append(s.upPeakKbps).append(" KB/s\n")
        }
        if (s.quickRestart) sb.append(if (ru) "Переподключено после короткого обрыва" else if (fa) "وصل مجدد پس از قطع کوتاه" else "Reconnected after a short drop").append("\n")
        if (s.endedWithError) {
            sb.append(if (ru) "Завершено с ошибкой" else if (fa) "پایان با خطا" else "Ended with an error")
            if (s.errorText.isNotBlank()) sb.append(": ").append(s.errorText)
            sb.append("\n")
        }
        return sb.toString().trimEnd()
    }

    // ---------------------------------------------------------------------------------------------
    // Persistence (Context — device only, never throws).
    // ---------------------------------------------------------------------------------------------

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun open(ctx: Context): Session? = try {
        val raw = prefs(ctx).getString(KEY_OPEN, "") ?: ""
        if (raw.isBlank()) null else decode(JSONObject(raw))?.also {
            // 2.03 (item 7): a legacy stored record still
            // carrying the brand in its "name" field is
            // rewritten neutral on first read, so the
            // STORED label itself is scrubbed, not just
            // the in-memory copy.
            try {
                val obj = JSONObject(raw)
                if (sanitizeSessionName(obj.optString("name", "")) != obj.optString("name", ""))
                    prefs(ctx).edit().putString(KEY_OPEN, encode(it).toString()).apply()
            } catch (_: Exception) {}
        }
    } catch (_: Exception) { null }

    fun list(ctx: Context): List<Session> = try {
        val raw = prefs(ctx).getString(KEY_SESSIONS, "") ?: ""
        val decoded = decodeList(raw)
        // 2.03 (item 7): same stored-label rewrite as
        // open(), for the history list (e.g. the
        // 2026-11-28 00:50 row) — only when a stored
        // "name" actually needs sanitising.
        try {
            val arr = JSONArray(raw)
            var needs = false
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (sanitizeSessionName(o.optString("name", "")) != o.optString("name", "")) { needs = true; break }
            }
            if (needs) prefs(ctx).edit().putString(KEY_SESSIONS, encodeList(decoded)).apply()
        } catch (_: Exception) {}
        decoded
    } catch (_: Exception) { emptyList() }

    fun rev(ctx: Context): Int = try {
        prefs(ctx).getInt(KEY_REV, 0)
    } catch (_: Exception) { 0 }

    fun counters(ctx: Context): Pair<Long, Long> = try {
        val p = prefs(ctx)
        p.getLong(KEY_DROPS, 0L) to p.getLong(KEY_RECONNECTS, 0L)
    } catch (_: Exception) { 0L to 0L }

    /** 2.22 (Monitoring redesign): "پاک کردن تاریخچه"
     *  — wipes the whole history store (finished
     *  sessions, the open row, the engine event log,
     *  the drops/reconnects counters and the byte
     *  totals) and bumps KEY_REV so the page rebuilds
     *  its history lists. Under the same lock as every
     *  other mutation, so a concurrent begin/end
     *  cannot resurrect a cleared row. This touches
     *  ONLY this store — the AppLog lines are a
     *  different store and are NOT cleared. Never
     *  throws. */
    fun clearAll(ctx: Context) {
        synchronized(lock) {
            try {
                val r = rev(ctx)
                prefs(ctx).edit().clear().putInt(KEY_REV, r + 1).apply()
            } catch (_: Exception) {}
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 2.21 (ITEM 6) — the reviver engine on/off event log.
    // Same prefs store as the sessions, no new store:
    // KEY_ENGINE_EVENTS, JSON array, newest first, cap
    // MAX_ENGINE_EVENTS. Written by ReviverState (every
    // real on/off change, origin stored, never shown —
    // see SessionReportPure). Read by Monitoring (the
    // reviver card's event log) and by begin()/end()
    // for the session's engine on/off times.
    // ---------------------------------------------------------------------------------------------

    /** Append one engine event (newest first, capped).
     *  Never throws; a corrupt stored list restarts
     *  from this event alone. 2.25 (M2-M5): under the
     *  same shared lock as every other mutator — the
     *  read-modify-write on KEY_ENGINE_EVENTS used to
     *  run unlocked, so a toggle racing a clear could
     *  silently drop an engine on/off event. */
    fun recordEngineEvent(ctx: Context, on: Boolean, origin: String) {
        synchronized(lock) {
        try {
            val atMs = System.currentTimeMillis()
            val kept = engineEvents(ctx).toMutableList()
            kept.add(0, SessionReportPure.EngineEvent(on, atMs, origin))
            while (kept.size > MAX_ENGINE_EVENTS) kept.removeAt(kept.size - 1)
            val arr = JSONArray()
            for (e in kept) {
                arr.put(JSONObject().apply {
                    put("on", e.on)
                    put("at", e.atMs)
                    put("origin", e.origin)
                })
            }
            prefs(ctx).edit().putString(KEY_ENGINE_EVENTS, arr.toString()).apply()
        } catch (_: Exception) {}
        }
    }

    /** The engine event log, newest first. Corrupt
     *  entries are skipped, never fatal. */
    fun engineEvents(ctx: Context): List<SessionReportPure.EngineEvent> {
        return try {
            val raw = prefs(ctx).getString(KEY_ENGINE_EVENTS, "") ?: ""
            if (raw.isBlank()) return emptyList()
            val arr = JSONArray(raw)
            val out = mutableListOf<SessionReportPure.EngineEvent>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val at = o.optLong("at", 0L)
                if (at <= 0L) continue
                out += SessionReportPure.EngineEvent(
                    on = o.optBoolean("on", false),
                    atMs = at,
                    origin = o.optString("origin", ""))
                if (out.size >= MAX_ENGINE_EVENTS) break
            }
            out
        } catch (_: Exception) { emptyList() }
    }

    /** The newest engine-ON time, or 0 when the log
     *  holds no ON event yet. */
    fun lastEngineOnMs(ctx: Context): Long = try {
        SessionReportPure.lastEngineOnMs(engineEvents(ctx))
    } catch (_: Exception) { 0L }

    /** The newest engine-OFF time, or 0 when the log
     *  holds no OFF event yet. */
    fun lastEngineOffMs(ctx: Context): Long = try {
        SessionReportPure.lastEngineOffMs(engineEvents(ctx))
    } catch (_: Exception) { 0L }

    /** 2.22 (L19): the engine-off time that belongs to a
     *  session — pure, JVM-tested. An OFF counts only
     *  when the engine STAYED off afterwards: an OFF
     *  followed by an ON before the session's end (or
     *  now, for an open session) is ignored — the report
     *  must not show a stale off-time for a session that
     *  ended with the engine back on. [endMs] 0 = the
     *  session is still open (bound = [nowMs]). */
    fun engineOffMsForEvents(
        events: List<SessionReportPure.EngineEvent>,
        startMs: Long,
        endMs: Long,
        nowMs: Long
    ): Long {
        val bound = if (endMs > 0L) endMs else nowMs
        return events
            .filter { !it.on && it.atMs >= startMs }
            .filter { off -> events.none { it.on && it.atMs > off.atMs && it.atMs <= bound } }
            .maxOfOrNull { it.atMs } ?: 0L
    }

    /** The engine-off time that belongs to [s]: the
     *  newest OFF event at or after the session started
     *  (the engine went off during the session), or 0
     *  when the engine never went off after the start. */
    private fun engineOffMsFor(ctx: Context, s: Session): Long {
        return try {
            engineOffMsForEvents(engineEvents(ctx), s.startMs, s.endMs, System.currentTimeMillis())
        } catch (_: Exception) { 0L }
    }

    /** 2.21 (ITEM 6) — mark the open session as having
     *  gone via the reviver engine (FreeOvpnConnect
     *  calls this after a successful box connect; the
     *  begin() path already resolves the same value,
     *  this covers the headless/late-CONNECTED order).
     *  No-op when no session is open. */
    fun markOpenViaReviver(ctx: Context, viaReviver: Boolean, engineOnMs: Long) {
        synchronized(lock) {
            try {
                val o = open(ctx) ?: return
                val updated = o.copy(
                    viaReviver = o.viaReviver || viaReviver,
                    engineOnMs = if (o.engineOnMs > 0L) o.engineOnMs else engineOnMs)
                prefs(ctx).edit().putString(KEY_OPEN, encode(updated).toString()).apply()
            } catch (_: Exception) {}
        }
    }

    /** 2.21 (ITEM 6) — stamp an engine-off time onto
     *  the newest finished session when the engine went
     *  off just after it ended (within 2 min): the
     *  toggle-off flow ends the session first and turns
     *  the engine off second (auto-off), so end() alone
     *  can never see the off event. No-op otherwise. */
    fun stampEngineOffOnLatest(ctx: Context, atMs: Long) {
        synchronized(lock) {
            try {
                val stored = list(ctx).toMutableList()
                val idx = stored.indexOfFirst {
                    it.engineOffMs == 0L && it.endMs > 0L &&
                        atMs >= it.endMs && atMs - it.endMs < 120_000L
                }
                if (idx < 0) return
                stored[idx] = stored[idx].copy(engineOffMs = atMs)
                prefs(ctx).edit().putString(KEY_SESSIONS, encodeList(stored)).apply()
            } catch (_: Exception) {}
        }
    }

    /** (todayRx, todayTx, totalRx, totalTx) — today
     *  rolls over to zero when the stored date is not
     *  today. */
    fun totals(ctx: Context): LongArray = try {
        val p = prefs(ctx)
        val today = dayKey(System.currentTimeMillis())
        val stored = p.getString(KEY_TODAY_DATE, "") ?: ""
        val (tRx, tTx) = rolloverToday(stored, today,
            p.getLong(KEY_TODAY_RX, 0L), p.getLong(KEY_TODAY_TX, 0L))
        longArrayOf(tRx, tTx, p.getLong(KEY_TOTAL_RX, 0L), p.getLong(KEY_TOTAL_TX, 0L))
    } catch (_: Exception) { longArrayOf(0L, 0L, 0L, 0L) }

    /** Live bytes of the open session right now
     *  (rx, tx), from the baselines taken at begin().
     *  0/0 when no session is open. */
    fun openBytesNow(ctx: Context): Pair<Long, Long> {
        return try {
            val o = open(ctx) ?: return 0L to 0L
            val (rx, tx) = sessionBytesSplit(o.section)
            maxOf(0L, rx - o.baseRx) to maxOf(0L, tx - o.baseTx)
        } catch (_: Exception) { 0L to 0L }
    }

    /** Start a session. If one is already open it is
     *  closed first (superseded — a reconnect, not a
     *  drop: the old session simply ended unobserved).
     *  No-op when section is blank. */
    fun begin(ctx: Context, section: String, name: String?, protocol: String?, gateway: String?,
              viaReviver: Boolean? = null, engineOnMs: Long = 0L) {
        synchronized(lock) {
            try {
                if (section.isBlank()) return
                // 2.21 (ITEM 6) — whether this connect went
                // via the reviver engine: an explicit value
                // wins; otherwise the engine being ON at
                // connect time is the honest proxy (a chain-2
                // connect with the engine on rides hop 1).
                // The engine-on time is the newest ON event
                // when the caller did not pass one. The
                // engine-ON read is a DIRECT prefs read, not
                // a ReviverState call: this file must stay
                // compilable standalone (jvm192-session-ru
                // compiles SessionHistory.kt alone, and
                // ReviverState drags in half the tree). The
                // pref name/key ARE ReviverState.PREFS /
                // KEY_ON ("renamer_reviver" / "reviver_on") —
                // if they ever move, this read moves with
                // them (Monitoring.kt reads other sections'
                // prefs the same way).
                val resolvedVia = viaReviver ?: try {
                    ctx.getSharedPreferences("renamer_reviver", Context.MODE_PRIVATE)
                        .getBoolean("reviver_on", false)
                } catch (_: Exception) { false }
                val resolvedEngOn = if (engineOnMs > 0L) engineOnMs
                    else if (resolvedVia) lastEngineOnMs(ctx) else 0L
                val p = prefs(ctx)
                val now = System.currentTimeMillis()
                val prev = open(ctx)
                var quickRestart = false
                if (prev != null) {
                    val newName = sanitizeSessionName(name)
                    val newGw = gateway ?: ""
                    // 2.22 (U-L4): merge ONLY when the new
                    // report does not contradict the open row.
                    // A blank on either side is "unknown", not
                    // a mismatch (the poller reports no gateway;
                    // the hook reports the real one) — but a
                    // different non-blank name/gateway IS a
                    // different session: a fast switch under 2s
                    // must close the old row and open a fresh
                    // one instead of keeping the first config's
                    // name in history.
                    val sameIdentity = prev.section == section &&
                        (prev.name.isBlank() || newName.isBlank() || newName == prev.name) &&
                        (prev.gateway.isBlank() || newGw.isBlank() || newGw == prev.gateway)
                    // Same session re-reported within 2s (the
                    // engine hook and the page's poller racing
                    // on the same connect): keep the one
                    // record, fill in blanks, do NOT close and
                    // reopen it (that would fake a reconnect).
                    if (sameIdentity && now - prev.startMs < 2_000) {
                        val merged = prev.copy(
                            name = sanitizeSessionName(if (prev.name.isBlank()) name ?: "" else prev.name),
                            protocol = if (prev.protocol.isBlank()) protocol ?: "" else prev.protocol,
                            gateway = if (prev.gateway.isBlank()) gateway ?: "" else prev.gateway,
                            viaReviver = prev.viaReviver || resolvedVia,
                            engineOnMs = if (prev.engineOnMs > 0L) prev.engineOnMs else resolvedEngOn)
                        p.edit().putString(KEY_OPEN, encode(merged).toString()).apply()
                        return
                    }
                    // Close the superseded session the same
                    // way end() would, minus the error path.
                    // 1.73 (D): the closing session's own
                    // byte source (its section decides).
                    val (rx, tx) = sessionBytesSplit(prev.section)
                    val r = maxOf(0L, rx - prev.baseRx)
                    val t = maxOf(0L, tx - prev.baseTx)
                    val closed = prev.copy(endMs = now, rxBytes = r, txBytes = t)
                    // 2.21 (ITEM 6) — a session superseded by a
                    // new connect ended because the user
                    // connected to another config.
                    // 2.22 (L20): REASON_SWITCHED only when the
                    // new connect really IS a different session
                    // (another section, or a contradicting
                    // non-blank name/gateway). A same-identity
                    // re-report past the 2s merge window is a
                    // reconnect, not a switch — its reason stays
                    // blank (honestly "unknown", never guessed).
                    val switched = prev.section != section ||
                        (newName.isNotBlank() && prev.name.isNotBlank() && newName != prev.name) ||
                        (newGw.isNotBlank() && prev.gateway.isNotBlank() && newGw != prev.gateway)
                    // 2.22 (D5 restore): the two branches are
                    // spelled out so the supersede-close reason
                    // reads literally — a genuine switch closes
                    // SWITCHED, a same-identity re-report past
                    // the merge window closes with a blank
                    // reason (honestly "unknown"). Same
                    // behaviour as the conditional expression;
                    // the frozen jvm221mon D5 pins the literal.
                    if (switched) {
                        finishClosed(ctx, p, closed, endedWithError = false, errorText = "",
                            reason = SessionReportPure.REASON_SWITCHED)
                    } else {
                        finishClosed(ctx, p, closed, endedWithError = false, errorText = "",
                            reason = "")
                    }
                    // Gap 0 (still open when the new one
                    // started) is a reconnect by definition.
                    quickRestart = true
                } else {
                    val last = list(ctx).firstOrNull()
                    if (last != null && last.endMs > 0) {
                        quickRestart = isQuickRestart(now - last.endMs)
                    }
                }
                // 1.73 (D): baseline from this session's
                // own byte source (UID counters for warp,
                // TUN counters otherwise).
                val (rx, tx) = sessionBytesSplit(section)
                val sess = Session(
                    section = section,
                    name = sanitizeSessionName(name),
                    protocol = protocol ?: "",
                    gateway = gateway ?: "",
                    startMs = now,
                    endMs = 0L,
                    rxBytes = 0L,
                    txBytes = 0L,
                    exitIp = "",
                    exitCc = "",
                    exitCountry = "",
                    exitCity = "",
                    latencyAvgMs = 0L,
                    latencyMinMs = 0L,
                    latencyMaxMs = 0L,
                    latencySamples = emptyList(),
                    downPeakKbps = 0L,
                    upPeakKbps = 0L,
                    quickRestart = quickRestart,
                    endedWithError = false,
                    errorText = "",
                    viaReviver = resolvedVia,
                    engineOnMs = resolvedEngOn,
                    baseRx = rx,
                    baseTx = tx
                )
                val ed = p.edit()
                ed.putString(KEY_OPEN, encode(sess).toString())
                if (quickRestart) ed.putLong(KEY_RECONNECTS, p.getLong(KEY_RECONNECTS, 0L) + 1)
                ed.putInt(KEY_REV, p.getInt(KEY_REV, 0) + 1)
                ed.apply()
            } catch (_: Exception) {}
        }
    }

    /** Close the open session, if any. [errorText] is
     *  the engine's last error (short, human-readable);
     *  blank/null means a clean end. When [section] is
     *  given, only a session of that section is closed
     *  — a WireGuard disconnect must never close a live
     *  v2ray record (and vice versa). */
    fun end(ctx: Context, errorText: String?, section: String? = null, reason: String = "") {
        synchronized(lock) {
            try {
                val p = prefs(ctx)
                val o = open(ctx) ?: return
                if (section != null && o.section != section) return
                // 1.73 (D): the closing session's own byte
                // source (its section decides).
                val (rx, tx) = sessionBytesSplit(o.section)
                val closed = o.copy(
                    endMs = System.currentTimeMillis(),
                    rxBytes = maxOf(0L, rx - o.baseRx),
                    txBytes = maxOf(0L, tx - o.baseTx),
                    // 2.21 (ITEM 6) — the engine-off time
                    // when the engine went off during this
                    // session (an off just AFTER the end is
                    // stamped by stampEngineOffOnLatest).
                    engineOffMs = engineOffMsFor(ctx, o)
                )
                val (avg, min, max) = latencyStats(closed.latencySamples)
                val withLat = closed.copy(
                    latencyAvgMs = avg, latencyMinMs = min, latencyMaxMs = max)
                finishClosed(ctx, p, withLat,
                    endedWithError = !errorText.isNullOrBlank(),
                    errorText = errorText?.take(120) ?: "",
                    reason = reason)
            } catch (_: Exception) {}
        }
    }

    /** Shared tail of begin()-supersede and end():
     *  drop accounting, keep/drop rule, counters,
     *  history prepend (newest first, capped), rev. */
    private fun finishClosed(
        ctx: Context,
        p: android.content.SharedPreferences,
        closed: Session,
        endedWithError: Boolean,
        errorText: String,
        reason: String = ""
    ) {
        synchronized(lock) {
            try {
                // 2.21 (ITEM 6) — the stored disconnect
                // reason: a recorded code wins, otherwise
                // the honest derivation (error -> core
                // failure, clean end with no code -> unknown,
                // never a guessed manual disconnect).
                val final = closed.copy(
                    endedWithError = endedWithError, errorText = errorText,
                    disconnectReason = SessionReportPure.deriveReason(endedWithError, reason))
                // 2.22 (L20): a superseded session (closed
                // because the user switched to another config)
                // is NOT a drop, however short it was — a fast
                // switch is a switch, not a failure. The flap
                // rule still counts a short session that ended
                // on its own (or in error).
                val isDrop = endedWithError ||
                    (isFlap(final.durationMs) &&
                        final.disconnectReason != SessionReportPure.REASON_SWITCHED)
                val ed = p.edit()
                ed.remove(KEY_OPEN)
                if (isDrop) ed.putLong(KEY_DROPS, p.getLong(KEY_DROPS, 0L) + 1)
                if (shouldKeep(final.durationMs, final.bytes)) {
                    val list = list(ctx).toMutableList()
                    list.add(0, final)
                    while (list.size > MAX_SESSIONS) list.removeAt(list.size - 1)
                    ed.putString(KEY_SESSIONS, encodeList(list))
                    // Counters only for kept sessions (a
                    // discarded <5s zero-byte attempt moved
                    // ~0 bytes anyway).
                    val today = dayKey(System.currentTimeMillis())
                    val stored = p.getString(KEY_TODAY_DATE, "") ?: ""
                    val (tRx, tTx) = rolloverToday(stored, today,
                        p.getLong(KEY_TODAY_RX, 0L), p.getLong(KEY_TODAY_TX, 0L))
                    ed.putString(KEY_TODAY_DATE, today)
                    ed.putLong(KEY_TODAY_RX, tRx + final.rxBytes)
                    ed.putLong(KEY_TODAY_TX, tTx + final.txBytes)
                    ed.putLong(KEY_TOTAL_RX, p.getLong(KEY_TOTAL_RX, 0L) + final.rxBytes)
                    ed.putLong(KEY_TOTAL_TX, p.getLong(KEY_TOTAL_TX, 0L) + final.txBytes)
                }
                ed.putInt(KEY_REV, p.getInt(KEY_REV, 0) + 1)
                ed.apply()
            } catch (_: Exception) {}
        }
    }

    /** Idempotent observer for the Monitoring page's
     *  poller (and any other observer): reconcile the
     *  open session with the live section right now.
     *  [section] null means nothing is live. Unknown
     *  name/protocol/gateway stay blank — the engine
     *  hooks record the real values on the normal path;
     *  this is only the safety net for paths they miss. */
    fun noteLive(ctx: Context, section: String?, name: String?, protocol: String?, gateway: String?) {
        synchronized(lock) {
            try {
                val o = open(ctx)
                when {
                    section.isNullOrBlank() -> {
                        if (o != null) end(ctx, null)
                    }
                    o == null -> begin(ctx, section, name, protocol, gateway)
                    o.section != section -> {
                        end(ctx, null)
                        begin(ctx, section, name, protocol, gateway)
                    }
                    else -> Unit // same session, still live
                }
            } catch (_: Exception) {}
        }
    }

    /** Append one latency sample (ms) to the open
     *  session; no-op when none is open. 2.22 (U-M8):
     *  [startMs] is the session the caller probed for —
     *  when the open row's start no longer matches (the
     *  user cut the connection and connected to another
     *  config mid-probe) the sample is dropped instead
     *  of landing on the new session's row. */
    fun recordLatency(ctx: Context, ms: Int, startMs: Long) {
        synchronized(lock) {
            try {
                val o = open(ctx) ?: return
                if (o.startMs != startMs) return
                if (ms < 0) return
                val samples = (o.latencySamples + ms).takeLast(MAX_LATENCY_SAMPLES)
                val (avg, min, max) = latencyStats(samples)
                val updated = o.copy(
                    latencySamples = samples,
                    latencyAvgMs = avg, latencyMinMs = min, latencyMaxMs = max)
                prefs(ctx).edit().putString(KEY_OPEN, encode(updated).toString()).apply()
            } catch (_: Exception) {}
        }
    }

    /** Peak live speeds (KB/s) into the open session. */
    fun recordPeak(ctx: Context, downKbps: Long, upKbps: Long) {
        synchronized(lock) {
            try {
                val o = open(ctx) ?: return
                if (downKbps < 0 || upKbps < 0) return
                val updated = o.copy(
                    downPeakKbps = maxOf(o.downPeakKbps, downKbps),
                    upPeakKbps = maxOf(o.upPeakKbps, upKbps))
                prefs(ctx).edit().putString(KEY_OPEN, encode(updated).toString()).apply()
            } catch (_: Exception) {}
        }
    }

    /** Exit IP + geo into the open session (measured
     *  through the tunnel by the caller). 2.22 (U-M8):
     *  [startMs] is the session the caller probed for —
     *  a stale probe never stamps the new session's
     *  exit (e.g. the previous session's country under
     *  the new session's row). */
    fun setExit(ctx: Context, ip: String, cc: String, country: String, city: String, startMs: Long) {
        synchronized(lock) {
            try {
                val o = open(ctx) ?: return
                if (o.startMs != startMs) return
                if (ip.isBlank() && country.isBlank()) return
                val updated = o.copy(exitIp = ip, exitCc = cc, exitCountry = country, exitCity = city)
                prefs(ctx).edit().putString(KEY_OPEN, encode(updated).toString()).apply()
            } catch (_: Exception) {}
        }
    }
}
