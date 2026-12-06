package com.renamer

import android.content.Context
import android.net.VpnService
import android.os.Looper
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import org.json.JSONArray
import java.io.BufferedReader
import java.io.StringReader

/**
 * WireGuard connect/disconnect usable from ANY context
 * (SmartConnectService, WidgetToggleActivity), not just
 * WireGuardActivity. It mirrors WireGuardActivity's own
 * logic: same GoBackend singleton (WgBackend), same
 * interface-name sanitising, same prefs (renamer_wg
 * wg_list / wg_active, renamer_widget widget_state).
 *
 * Limits, stated honestly: connect works in the
 * background only when the VPN permission was already
 * granted once (VpnService.prepare == null); otherwise
 * the caller must open WireGuardActivity so the system
 * dialog can appear. Disconnect needs the tunnel that
 * GoBackend tracks; this object keeps its own reference
 * to the last tunnel it started, and falls back to
 * stopping via the activity when it has none.
 */
object WgDirect {
    class DirectTunnel(val displayName: String) : Tunnel {
        val ifaceName: String = displayName.map { c ->
            if (c.isLetterOrDigit() || c in "_=+.-") c else '_'
        }.joinToString("").take(15).ifBlank { "wg" }
        override fun getName(): String = ifaceName
        override fun onStateChange(state: Tunnel.State) {}
    }

    /** Tunnel object for the AmneziaWG backend: same
     *  sanitising as DirectTunnel, so a display name
     *  maps to the same interface name on both engines. */
    class AwgDirectTunnel(val displayName: String) : org.amnezia.awg.backend.Tunnel {
        val ifaceName: String = displayName.map { c ->
            if (c.isLetterOrDigit() || c in "_=+.-") c else '_'
        }.joinToString("").take(15).ifBlank { "wg" }
        override fun getName(): String = ifaceName
        override fun onStateChange(state: org.amnezia.awg.backend.Tunnel.State) {}
    }

    /** Smart detection: is this .conf an AmneziaWG
     *  config? All junk/obfuscation keys are
     *  Interface-level, so only the section before
     *  the first [Peer] is scanned, case-insensitively.
     *  A plain WireGuard .conf has none of these keys
     *  and keeps using the official WireGuard engine. */
    private val AWG_KEYS = setOf(
        "jc", "jmin", "jmax",
        "s1", "s2", "s3", "s4",
        "h1", "h2", "h3", "h4",
        "i1", "i2", "i3", "i4", "i5",
        "headerprotectionkey", "contentpaddingaddition",
        "rekeyaftertime", "rekeytimeout", "rejectaftertime",
        "keepalivetimeout", "maxhandshakeattempts",
        "randomtrailers", "disablecookies"
    )

    fun isAwgConf(conf: String): Boolean {
        return try {
            for (raw in conf.lines()) {
                val line = raw.trim()
                if (line.startsWith("[") && line.endsWith("]")) {
                    if (line.removeSurrounding("[", "]").trim().equals("Peer", ignoreCase = true)) break
                    continue
                }
                val eq = line.indexOf('=')
                if (eq < 0) continue
                val key = line.substring(0, eq).trim().lowercase()
                if (key in AWG_KEYS) return true
            }
            false
        } catch (_: Exception) { false }
    }

    @Volatile private var current: DirectTunnel? = null
    @Volatile private var currentAwg: AwgDirectTunnel? = null

    /** 2.68: the tunnel object
     *  Smart Connect's engine attempts poll for a
     *  fresh handshake. */
    fun currentAwgTunnel(): AwgDirectTunnel? = currentAwg

    fun activeConf(ctx: Context): Pair<String, String>? {
        return try {
            val prefs = ctx.getSharedPreferences("renamer_wg", Context.MODE_PRIVATE)
            val active = prefs.getString("wg_active", null)?.takeIf { it.isNotBlank() } ?: return null
            val arr = JSONArray(prefs.getString("wg_list", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("name") == active) {
                    val conf = o.optString("conf")
                    if (conf.isNotBlank()) return Pair(active, conf)
                }
            }
            null
        } catch (_: Exception) { null }
    }

    fun isUp(ctx: Context): Boolean {
        return try {
            ctx.getSharedPreferences("renamer_widget", Context.MODE_PRIVATE)
                .getBoolean("widget_state_wireguard", false)
        } catch (_: Exception) { false }
    }

    /** Ground truth: is a WireGuard tunnel REALLY
     *  up right now? GoBackend tracks its tunnels
     *  by name, so this covers tunnels started
     *  from the WG section UI as well as from
     *  here. The widget pref (isUp) is NOT ground
     *  truth: it stays true after an abnormal end
     *  (crash, killed process), and that stale
     *  true is exactly what made other sections step
     *  aside on every tap. */
    fun isLive(ctx: Context): Boolean {
        return try {
            WgBackend.get(ctx).runningTunnelNames.isNotEmpty() ||
                AwgBackend.get(ctx).runningTunnelNames.isNotEmpty()
        } catch (_: Exception) { false }
    }

    /** Object-state WireGuard check, for Monitoring.
     *  isLive() counts backend NAME registrations,
     *  which go stale when Android revokes WG's
     *  service for another VPN (e.g. OpenVPN): the
     *  WG page then shows disconnected while
     *  isLive() still says up, because nothing on
     *  that path clears the name registration.
     *  This checks the registered/current tunnel
     *  OBJECTS' states instead — the same rule the
     *  WG page's own poller uses — so a revoked
     *  tunnel reads DOWN even when its name
     *  lingers. isLive() itself is untouched:
     *  other callers rely on its name-set meaning. */
    fun isReallyUp(ctx: Context): Boolean {
        try {
            val wg = WgTunnelRegistry.wgTunnel
            if (wg != null) {
                try {
                    if (WgBackend.get(ctx).getState(wg) == Tunnel.State.UP) return true
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try {
            val awg = WgTunnelRegistry.awgTunnel
            if (awg != null) {
                try {
                    if (AwgBackend.get(ctx).getState(awg) == org.amnezia.awg.backend.Tunnel.State.UP) return true
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try {
            val c = current
            if (c != null) {
                try {
                    if (WgBackend.get(ctx).getState(c) == Tunnel.State.UP) return true
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try {
            val ca = currentAwg
            if (ca != null) {
                try {
                    if (AwgBackend.get(ctx).getState(ca) == org.amnezia.awg.backend.Tunnel.State.UP) return true
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return false
    }

    /** 2.59: names of the tunnels whose OBJECT
     *  state is UP right now (same four objects
     *  isReallyUp checks). The set holds display
     *  names where the object carries one, plus
     *  interface names (registry tunnels are
     *  typed as the backend interface, which has
     *  no displayName). The WG test uses this to
     *  count a live tunnel as healthy WITHOUT
     *  probing it — probing the live tunnel's
     *  endpoint with a second handshake must
     *  never disturb the live session.
     *  Read-only; changes nothing. */
    fun liveTunnelNames(ctx: Context): Set<String> {
        val out = mutableSetOf<String>()
        try {
            val wg = WgTunnelRegistry.wgTunnel
            if (wg != null) {
                try {
                    if (WgBackend.get(ctx).getState(wg) == Tunnel.State.UP) {
                        (wg as? DirectTunnel)?.displayName?.let { out += it }
                        out += wg.name
                    }
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try {
            val awg = WgTunnelRegistry.awgTunnel
            if (awg != null) {
                try {
                    if (AwgBackend.get(ctx).getState(awg) == org.amnezia.awg.backend.Tunnel.State.UP) {
                        (awg as? AwgDirectTunnel)?.displayName?.let { out += it }
                        out += awg.name
                    }
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try {
            val c = current
            if (c != null) {
                try {
                    if (WgBackend.get(ctx).getState(c) == Tunnel.State.UP) out += c.displayName
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        try {
            val ca = currentAwg
            if (ca != null) {
                try {
                    if (AwgBackend.get(ctx).getState(ca) == org.amnezia.awg.backend.Tunnel.State.UP) out += ca.displayName
                } catch (_: Exception) {}
            }
        } catch (_: Exception) {}
        return out
    }

    /** 1.78 (B): the LIVE tunnel's peer endpoint, resolved to
     *  IPs — WireGuard has no local SOCKS proxy, so the speed
     *  test / log display must report the peer endpoint (the
     *  egress: the server the tunnel exits through), never a
     *  direct lookup. egressEndpointIps() is the Context-aware
     *  path: it returns null unless a tunnel is REALLY up
     *  (isReallyUp — object state, not the stale widget pref),
     *  and reads the conf of a live tunnel (a live name first,
     *  else the recorded active tunnel). lastEgress* is the
     *  connect-time record for callers with no Context (the
     *  no-arg exitIpProbe); it is cleared on every disconnect
     *  and on a failed connect, but it cannot see a revocation
     *  by another VPN — the Context-aware path is the correct
     *  one wherever a Context exists. */
    @Volatile var lastEgressIpv4: String? = null
    @Volatile var lastEgressIpv6: String? = null

    /** Last recorded egress IP (v4 preferred), or null when no
     *  WireGuard connect has been recorded / it was cleared. */
    fun lastEgressIp(): String? = lastEgressIpv4 ?: lastEgressIpv6

    /** (v4, v6) of the peer endpoint of the LIVE tunnel, or null
     *  when no tunnel is really up / no endpoint resolves. */
    fun egressEndpointIps(ctx: Context): Pair<String?, String?>? {
        if (!isReallyUp(ctx)) return null
        val live = try { liveTunnelNames(ctx) } catch (_: Exception) { emptySet() }
        val conf: String? = live.firstNotNullOfOrNull { n ->
            try { confByName(ctx, n)?.second } catch (_: Exception) { null }
        } ?: activeConf(ctx)?.second
        if (conf.isNullOrBlank()) return null
        val ips = endpointIpsOfConf(conf)
        if (ips.first == null && ips.second == null) return null
        return ips
    }

    /** Endpoint host of one .conf ([Peer] "Endpoint = host:port")
     *  resolved to (v4, v6). A domain that resolves to both
     *  families reports both; a literal IP reports its own
     *  family only. */
    fun endpointIpsOfConf(conf: String): Pair<String?, String?> {
        val host = parseEndpointHost(conf) ?: return null to null
        return resolveHostIps(host)
    }

    private fun parseEndpointHost(conf: String): String? {
        var inPeer = false
        for (raw in conf.lines()) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                inPeer = line.removeSurrounding("[", "]").trim()
                    .equals("Peer", ignoreCase = true)
                continue
            }
            if (!inPeer) continue
            if (!line.startsWith("Endpoint", ignoreCase = true)) continue
            val eq = line.indexOf('=')
            if (eq < 0) continue
            val v = line.substring(eq + 1).trim()
            if (v.isBlank()) return null
            return stripEndpointPort(v)
        }
        return null
    }

    private fun stripEndpointPort(v: String): String {
        // [ipv6]:port -> ipv6 ; host:port -> host ; a bare IP
        // (v4, or an unbracketed v6 literal with >1 ':') is
        // returned whole — splitting it on ':' would corrupt it.
        if (v.startsWith("[")) {
            val end = v.indexOf(']')
            return if (end > 0) v.substring(1, end) else v
        }
        if (v.count { it == ':' } > 1) return v
        return v.substringBefore(':')
    }

    private fun resolveHostIps(host: String): Pair<String?, String?> {
        val h = host.trim()
        if (h.isBlank()) return null to null
        return try {
            val all = java.net.InetAddress.getAllByName(h)
            val v4 = all.firstOrNull { it is java.net.Inet4Address }?.hostAddress
            val v6 = all.firstOrNull { it is java.net.Inet6Address }?.hostAddress?.substringBefore('%')
            v4 to v6
        } catch (_: Exception) { null to null }
    }

    /** 2.59: the interface name a display name
     *  maps to (same sanitising DirectTunnel
     *  uses), so the WG test can match a live
     *  registry tunnel back to its saved name. */
    fun ifaceNameOf(display: String): String =
        display.map { c -> if (c.isLetterOrDigit() || c in "_=+.-") c else '_' }
            .joinToString("").take(15).ifBlank { "wg" }

    /** Clear a stale widget flag: pref says up
     *  but no tunnel is really running (the
     *  process that owned it is gone). Returns
     *  true when it cleared something. */
    fun clearStaleFlag(ctx: Context): Boolean {
        return try {
            val p = ctx.getSharedPreferences("renamer_widget", Context.MODE_PRIVATE)
            if (p.getBoolean("widget_state_wireguard", false) && !isLive(ctx)) {
                p.edit().putBoolean("widget_state_wireguard", false).apply()
                true
            } else false
        } catch (_: Exception) { false }
    }

    /** Stop the running WireGuard/Amnezia tunnels,
     *  whoever started them (section UI or here).
     *  Stops use the tunnel objects actually
     *  registered with the backends: stopping "by
     *  name" with fresh objects was a silent no-op
     *  (identity check), so it never stopped
     *  anything. Used by the widget "connect any"
     *  takeover (WidgetConnect). */
    fun disconnectAll(ctx: Context, reason: String = "") {
        // 1.72: Monitoring session history — same close
        // as disconnect() (the widget toggle's path).
        // M20 (2.22): the reason rides through to
        // SessionHistory.end when a caller supplies one
        // ("engine_off" from ReviverChain.stopAll); the
        // default path keeps the exact historical call
        // (pinned by the 1.73 tests).
        if (reason.isEmpty()) {
            try { SessionHistory.end(ctx, null, "wireguard") } catch (_: Exception) {}
        } else {
            try { SessionHistory.end(ctx, null, "wireguard", reason) } catch (_: Exception) {}
        }
        // 2.09 — a WG stop ends any attempt/session: the
        // CONNECTING stamp must not hold the card yellow.
        try { QuickConnect.clearAttemptAny(ctx) } catch (_: Exception) {}
        val w = WgTunnelRegistry.wgTunnel
        val a = WgTunnelRegistry.awgTunnel
        try {
            if (w != null) Thread {
                try { WgBackend.get(ctx).setState(w, Tunnel.State.DOWN, null) } catch (_: Throwable) {}
            }.start()
        } catch (_: Throwable) {}
        try {
            if (a != null) Thread {
                try { AwgBackend.get(ctx).setState(a, org.amnezia.awg.backend.Tunnel.State.DOWN, null) } catch (_: Throwable) {}
            }.start()
        } catch (_: Throwable) {}
        try {
            ctx.getSharedPreferences("renamer_widget", Context.MODE_PRIVATE)
                .edit().putBoolean("widget_state_wireguard", false).apply()
        } catch (_: Exception) {}
        current = null
        currentAwg = null
        // 1.78 (B): no tunnel, no egress.
        lastEgressIpv4 = null; lastEgressIpv6 = null
        if (WgTunnelRegistry.wgTunnel === w) WgTunnelRegistry.wgTunnel = null
        if (WgTunnelRegistry.awgTunnel === a) WgTunnelRegistry.awgTunnel = null
    }

    /** First saved tunnel, if any (used when no
     *  active tunnel is recorded). */
    /** 2.81: look up a saved tunnel by name (for the quick-connect
     *  card's exact reconnect — the same tunnel it last connected to,
     *  never the first one). Null when no tunnel has that name. */
    fun confByName(ctx: Context, name: String): Pair<String, String>? {
        return try {
            val prefs = ctx.getSharedPreferences("renamer_wg", Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString("wg_list", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                if (o.optString("name") == name) {
                    val conf = o.optString("conf")
                    if (conf.isNotBlank()) return Pair(name, conf)
                }
            }
            null
        } catch (_: Exception) { null }
    }

    fun firstConf(ctx: Context): Pair<String, String>? {
        return try {
            val prefs = ctx.getSharedPreferences("renamer_wg", Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString("wg_list", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val conf = o.optString("conf")
                if (conf.isNotBlank()) return Pair(o.optString("name"), conf)
            }
            null
        } catch (_: Exception) { null }
    }

    /** First saved AMNEZIA tunnel, if any (used only
     *  by the Smart Connect "amnezia" target). */
    fun firstAwgConf(ctx: Context): Pair<String, String>? {
        return try {
            val prefs = ctx.getSharedPreferences("renamer_wg", Context.MODE_PRIVATE)
            val arr = JSONArray(prefs.getString("wg_list", "[]") ?: "[]")
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val conf = o.optString("conf")
                if (conf.isNotBlank() && isAwgConf(conf)) return Pair(o.optString("name"), conf)
            }
            null
        } catch (_: Exception) { null }
    }

    /** Connect an Amnezia tunnel only: the saved active
     *  tunnel when it is an Amnezia config, else the
     *  first saved Amnezia tunnel (recorded as active,
     *  so the WG section agrees). Returns false when
     *  there is no Amnezia tunnel at all, the
     *  permission dialog is still needed, or the
     *  backend throws. Used ONLY by the Smart Connect
     *  "amnezia" target; the plain "wireguard" target
     *  keeps connectFirstOrActive (any tunnel, engine
     *  auto-detected per config). */
    fun connectFirstOrActiveAwg(ctx: Context): Boolean {
        val active = activeConf(ctx)
        val conf = if (active != null && isAwgConf(active.second)) active
            else firstAwgConf(ctx)?.also { (nm, _) ->
                try {
                    ctx.getSharedPreferences("renamer_wg", Context.MODE_PRIVATE)
                        .edit().putString("wg_active", nm).apply()
                } catch (_: Exception) {}
            } ?: return false
        val ok = connectConf(ctx, conf.first, conf.second)
        // 2.08: no record here — connectConf records itself
        // inside its bring-up thread, only after UP (see there).
        // Recording on `ok` recorded the ATTEMPT (the async path
        // returns true at Thread.start()).
        return ok
    }

    /** Connect the saved active tunnel, falling back
     *  to the first saved tunnel (and recording it as
     *  active, so the WG section agrees). Returns
     *  false when there is no tunnel at all, the
     *  permission dialog is still needed, or
     *  GoBackend throws. */
    fun connectFirstOrActive(ctx: Context): Boolean {
        val conf = activeConf(ctx) ?: firstConf(ctx)?.also { (nm, _) ->
            try {
                ctx.getSharedPreferences("renamer_wg", Context.MODE_PRIVATE)
                    .edit().putString("wg_active", nm).apply()
            } catch (_: Exception) {}
        } ?: return false
        val ok = connectConf(ctx, conf.first, conf.second)
        // 2.08: no record here — connectConf records itself
        // inside its bring-up thread, only after UP (see there).
        return ok
    }

    /** Connect the saved active tunnel. Returns false when
     *  there is no active tunnel, the permission dialog is
     *  still needed, or GoBackend throws. */
    fun connectActive(ctx: Context): Boolean {
        val (name, conf) = activeConf(ctx) ?: return false
        val ok = connectConf(ctx, name, conf)
        // 2.08: no record here — connectConf records itself
        // inside its bring-up thread, only after UP (see there).
        return ok
    }

    /** 1.99 (Bug 1.2) — why the last connectConf call
     *  failed (null when it started / no failure
     *  recorded). The old path swallowed every
     *  bring-up failure and returned true anyway; the
     *  test poll then blamed a persisted pref. */
    @Volatile var lastConnectError: String? = null
        private set

    /** Connect an explicit .conf text (used by the Cloudflare test section). */
    /** 1.98 (G): connect an explicit .conf text DIRECTLY —
     *  bypassing the reviver chain — for the reviver «؟»
     *  hop1 test ONLY. The test must prove the reviver's
     *  OWN WARP identity carries traffic: routing it
     *  through hop1 (itself) would be a loop, not a test.
     *  Also records NOTHING (no QuickConnect last-method,
     *  no SessionHistory) — a diagnostic must never
     *  become the "last method" the card reconnects to. */
    fun connectConfTextDirect(ctx: Context, name: String, conf: String): Boolean =
        connectConf(ctx, name, conf, viaReviverChain = false, recordQuick = false)

    /** 1.99 (Bug 1.2) — the reviver test's connect: like
     *  [connectConfTextDirect] but SYNCHRONOUS about
     *  bring-up — it returns only the backend thread's
     *  real outcome (true = the tunnel object reached
     *  State.UP within [timeoutMs]; false = it never
     *  started, with the reason). The old fire-and-
     *  forget true made "tunnel stopped" the only
     *  verdict a failed start could ever produce. */
    fun connectConfTextDirectSync(ctx: Context, name: String, conf: String, timeoutMs: Long = 10_000): Pair<Boolean, String?> {
        lastConnectError = null
        val ok = connectConf(ctx, name, conf, viaReviverChain = false, recordQuick = false, syncBringUp = true, syncTimeoutMs = timeoutMs)
        return ok to lastConnectError
    }

    /** 1.99 (Bug 1.4) — disconnect, then VERIFY the
     *  teardown synchronously: poll the pre-disconnect
     *  tunnel objects until none is UP (or the timeout
     *  elapses). Returns true when nothing is really up
     *  afterwards. A failed test must never leave a
     *  half-dead tunnel behind to block the retry (or
     *  leave the status-bar VPN icon up). */
    fun disconnectAndWait(ctx: Context, timeoutMs: Long = 5_000): Boolean {
        val awg = currentAwg
        val wg = current
        disconnect(ctx)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            var up = false
            try {
                if (awg != null && AwgBackend.get(ctx).getState(awg) == org.amnezia.awg.backend.Tunnel.State.UP) up = true
            } catch (_: Exception) {}
            try {
                if (wg != null && WgBackend.get(ctx).getState(wg) == Tunnel.State.UP) up = true
            } catch (_: Exception) {}
            if (!up) return true
            try { Thread.sleep(200) } catch (_: Exception) { break }
        }
        return false
    }

    /** AWG's parser throws on unknown attributes and does not know Reserved.
     *  Other apps do use it, so it stays in the saved/displayed text — but
     *  every in-app parse runs on this filtered copy. */
    fun stripReserved(conf: String): String =
        conf.lines().filter { !it.trim().startsWith("Reserved", ignoreCase = true) }.joinToString("\n")

    fun connectConfText(ctx: Context, name: String, conf: String): Boolean =
        connectConf(ctx, name, conf)

    private fun connectConf(ctx: Context, name: String, conf: String, viaReviverChain: Boolean = true, recordQuick: Boolean = true, syncBringUp: Boolean = false, syncTimeoutMs: Long = 10_000): Boolean {
        // N16 (2.22): a stale error from a previous attempt
        // must never be reported for this one — a sync
        // bring-up timeout would surface it otherwise.
        lastConnectError = null
        // 1.99 (Bug 1.2): no fixed 800ms sleep — send STOP
        // and poll (bounded ~5s) until the old service
        // really cleared its running flag; if it never
        // does, fail with the reason instead of starting
        // a tunnel into a still-held TUN (the old fixed
        // sleep let setState(UP) fail into the swallowed
        // catch whenever the old service was slow).
        if (VpnClientService.isRunning) {
            try {
                val stop = android.content.Intent(ctx, VpnClientService::class.java).apply { action = "STOP" ; putExtra("stop_gen", VpnClientService.sessionGen) }
                ctx.startService(stop)
                val deadline = System.currentTimeMillis() + 5_000
                while (VpnClientService.isRunning && System.currentTimeMillis() < deadline) {
                    try { Thread.sleep(200) } catch (_: Exception) { break }
                }
                if (VpnClientService.isRunning) {
                    lastConnectError = "previous VPN still stopping"
                    return false
                }
            } catch (_: Exception) {}
        }
        if (VpnService.prepare(ctx) != null) {
            lastConnectError = "VPN permission needed"
            return false
        }
        // SIMPLE APP: no reviver exists — the direct Amnezia
        // path below always runs (viaReviverChain is ignored).
        // ENGINE FALLBACK (1.76): no WG-backend
        // calls on the connect path at all — see
        // WireGuardActivity. Nothing creates a
        // stock-WG tunnel anymore, so there is
        // nothing to stop here.
        // ENGINE FALLBACK (1.76): every config,
        // plain WireGuard included, goes through
        // the Amnezia engine — see the activity.
        return try {
            val cleanConf = stripReserved(conf).trim()
            // v1.19 (audit BUG-25): the per-app split tunnel —
            // the WG conf carries the mode/set (the same rule as
            // the WARP TUN builder and the Psiphon TUN builder).
            // "only" with an empty set keeps the old behaviour
            // (everything rides the tunnel).
            val finalConf = try {
                SplitTunnelPure.injectWgConf(
                    cleanConf,
                    SplitTunnelStore.readMode(ctx),
                    SplitTunnelStore.readSet(ctx),
                    ctx.packageName)
            } catch (_: Exception) { cleanConf }
            val config = org.amnezia.awg.config.Config.parse(BufferedReader(StringReader(finalConf)))
            // 1.78 (B): record the peer endpoint as the egress
            // (see lastEgressIp) — the display path's no-Context
            // fallback; the Context-aware path re-checks liveness.
            try {
                val (e4, e6) = endpointIpsOfConf(conf)
                lastEgressIpv4 = e4; lastEgressIpv6 = e6
            } catch (_: Exception) {}
            val tunnel = AwgDirectTunnel(name)
            currentAwg = tunnel
            current = null
            WgTunnelRegistry.awgTunnel = tunnel
            Thread {
                try {
                    AwgBackend.get(ctx).setState(tunnel, org.amnezia.awg.backend.Tunnel.State.UP, config)
                    // 2.22 (M25): NO begin here any more — UP
                    // is not proof (a blackholed endpoint also
                    // shows UP), so a row begun at UP ends
                    // CORE_FAILURE when the verify never lands.
                    // The row is begun ONLY at a proven point:
                    // the WG page's verify callback
                    // (WireGuardActivity — fresh handshake
                    // proved), the widget tunExitProbe proof
                    // (WidgetConnect.recordWireGuardProof), and
                    // Smart's WG success point
                    // (SmartConnectService — a documented
                    // deliberate exception: Smart owns the
                    // session and its disconnect-reason
                    // reporting needs the row). Direct /
                    // widget / Smart callers through here
                    // record nothing at UP.
                    // 2.00 — the widget state is a USER
                    // session signal: a diagnostic connect
                    // (recordQuick = false — the hop1 test,
                    // the activation proof) must never write
                    // it, or every widget / isUp() reader
                    // sees the proof tunnel as "WireGuard
                    // on". (The proof itself no longer goes
                    // through this path at all — this gate is
                    // defense in depth.)
                    if (recordQuick) {
                        ctx.getSharedPreferences("renamer_widget", Context.MODE_PRIVATE)
                            .edit().putBoolean("widget_state_wireguard", true).apply()
                    }
                } catch (t: Throwable) {
                    // 1.99 (Bug 1.2/1.4): record the real
                    // failure (the old catch swallowed it)
                    // and best-effort DEREGISTER the failed
                    // tunnel (setState DOWN) — merely
                    // nulling currentAwg left the backend
                    // name registration behind, and the next
                    // retry then read isLive == true from a
                    // dead test tunnel. The name set may
                    // still linger (no removal API exists);
                    // every gate now judges by object state
                    // (isReallyUp), never by the name set.
                    lastConnectError = t.message ?: t.javaClass.simpleName
                    try { AwgBackend.get(ctx).setState(tunnel, org.amnezia.awg.backend.Tunnel.State.DOWN, null) } catch (_: Throwable) {}
                    if (WgTunnelRegistry.awgTunnel === tunnel) WgTunnelRegistry.awgTunnel = null
                    // 1.78 (B): a failed connect leaves no egress —
                    // but only when this tunnel is still the
                    // current one (a newer connect may have
                    // recorded its own egress since).
                    if (currentAwg === tunnel) { lastEgressIpv4 = null; lastEgressIpv6 = null }
                    currentAwg = null
                    ctx.getSharedPreferences("renamer_widget", Context.MODE_PRIVATE)
                        .edit().putBoolean("widget_state_wireguard", false).apply()
                    // 2.08: a failed bring-up must not leave the
                    // card on CONNECTING for the 45s window — the
                    // attempt is over, and no record was written
                    // (the record now happens only after UP).
                    try { QuickConnect.clearAttemptAny(ctx) } catch (_: Exception) {}
                }
            }.start()
            // 2.08: NO record here any more — this ran right after
            // Thread.start(), before bring-up, so a failed WG
            // attempt overwrote the last method with "wireguard"
            // and the card offered to reconnect a dead tunnel.
            // The record now happens inside the thread above,
            // after UP, alongside SessionHistory.begin (and the
            // page wrappers' own post-connect records below are
            // gone for the same reason — connectConf is the
            // choke point for EVERY WgDirect connect).
            // 1.98: skipped for the hop1 test — a diagnostic
            // must never become the card's last method.
            // 1.99 (Bug 1.2): the SYNC path does not return
            // true before bring-up — poll the tunnel OBJECT
            // (identity, never the name) until it reaches
            // State.UP, the backend thread records a
            // failure, or the timeout elapses. The async
            // path (every existing caller) is unchanged.
            if (syncBringUp) {
                val deadline = System.currentTimeMillis() + syncTimeoutMs
                while (System.currentTimeMillis() < deadline) {
                    try {
                        if (AwgBackend.get(ctx).getState(tunnel) == org.amnezia.awg.backend.Tunnel.State.UP) return true
                    } catch (_: Exception) {}
                    if (currentAwg !== tunnel && lastConnectError != null) return false
                    if (currentAwg !== tunnel) {
                        // The backend thread cleared the
                        // tunnel without recording an error
                        // (a newer connect replaced it is
                        // not this call's failure — but for
                        // a sync test call it means THIS
                        // tunnel never came up).
                        return false
                    }
                    try { Thread.sleep(200) } catch (_: Exception) { break }
                }
                if (lastConnectError == null) lastConnectError = "tunnel did not come up"
                return false
            }
            true
        } catch (t: Throwable) {
            lastConnectError = t.message ?: t.javaClass.simpleName
            false
        }
    }

    fun disconnect(ctx: Context, reason: String = "") {
        // 1.72: Monitoring session history — close the
        // session (a user disconnect is a clean end).
        // M20 (2.22): the reason rides through to
        // SessionHistory.end when a caller supplies one
        // ("smart" from SmartConnectService, "engine_off"
        // from ReviverChain.stopAll); the default path
        // keeps the exact historical call (pinned by the
        // 1.73 tests).
        if (reason.isEmpty()) {
            try { SessionHistory.end(ctx, null, "wireguard") } catch (_: Exception) {}
        } else {
            try { SessionHistory.end(ctx, null, "wireguard", reason) } catch (_: Exception) {}
        }
        // 2.09 — a WG stop ends any attempt/session: the
        // CONNECTING stamp must not hold the card yellow.
        try { QuickConnect.clearAttemptAny(ctx) } catch (_: Exception) {}
        val tunnel = current
        val tunnelAwg = currentAwg
        Thread {
            try {
                if (tunnel != null) WgBackend.get(ctx).setState(tunnel, Tunnel.State.DOWN, null)
            } catch (_: Throwable) {}
            try {
                if (tunnelAwg != null) AwgBackend.get(ctx).setState(tunnelAwg, org.amnezia.awg.backend.Tunnel.State.DOWN, null)
            } catch (_: Throwable) {}
            if (tunnel != null && WgTunnelRegistry.wgTunnel === tunnel) WgTunnelRegistry.wgTunnel = null
            if (tunnelAwg != null && WgTunnelRegistry.awgTunnel === tunnelAwg) WgTunnelRegistry.awgTunnel = null
            try {
                ctx.getSharedPreferences("renamer_widget", Context.MODE_PRIVATE)
                    .edit().putBoolean("widget_state_wireguard", false).apply()
            } catch (_: Exception) {}
            }.start()
        current = null
        currentAwg = null
        // 1.78 (B): no tunnel, no egress.
        lastEgressIpv4 = null; lastEgressIpv6 = null
        try {
            ctx.getSharedPreferences("renamer_widget", Context.MODE_PRIVATE)
                .edit().putBoolean("widget_state_wireguard", false).apply()
        } catch (_: Exception) {}
    }
}
