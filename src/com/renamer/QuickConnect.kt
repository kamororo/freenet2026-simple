package com.renamer

import android.content.Context

/**
 * SIMPLE APP (v1.0): this file is FreeNet's QuickConnect TRIMMED to its
 * record store only. The card UI (connect/disconnect/refresh, the Aurora
 * card, the orb button and its drawables) is deleted — the simple home
 * has its own connect button and connected box. What stays is the proven
 * recording logic: recordProven / stampExitFromTunnel / speedsPair /
 * liveExitCountry / state / isLive / liveMethod, which VpnClientService
 * and the engines call. Branches for engines this app does not ship
 * (OpenVPN, Firefox, proxy-only, reviver test tunnels) are removed.
 *
 * Quick-connect card (2.80): an Aurora card on the Home page, above the
 * tiles, showing the LAST method the user connected with and connecting
 * to it with one tap. The user picked mockup variant 4 (aurora card with
 * status ring + ping) and ordered the colors exactly as in the mockup:
 * a faint aurora gradient (soft purple / teal / pink) over pearl, with a
 * circular power button in a dotted status ring.
 *
 * 2.81: the card also shows the NAME of the config it last connected to
 * (line 2) and live up/down speeds next to the ping (line 3), and it
 * reconnects to EXACTLY that config — never "first" or "best" (except
 * Emergency, which ping-tests and picks the best, like its own page).
 * The config identity is recorded at connect time next to the method:
 * a config link, the WireGuard tunnel name, or the OpenVPN
 * profile name. Emergency records no config at all (its configs are
 * never saved).
 *
 * The last method is recorded at connect time by a one-line hook in each
 * section's own connect path (WireGuard / OpenVPN / Emergency /
 * Smart / Chain). 1.74 (C): free warp records ONLY after its
 * real-traffic verify passes (never at service start — see M_WARP).
 * The card never implements connection logic
 * itself: tapping it reuses each method's EXISTING connect/disconnect
 * path. Live state comes from the app's own composite
 * (VpnClientService.isRunning || WgDirect.isLive || OvpnEngine.isConnected).
 * The ping shown is the method's real last-measured ping when the app has
 * one; when unknown the ping line is hidden — never a fake number.
 * Live speeds come from the SAME source the Monitoring page uses
 * (VpnNotification.currentSpeedsKbps); when unknown they are hidden,
 * never invented.
 */
object QuickConnect {

    const val PREFS = "renamer_settings"
    const val KEY_METHOD = "last_connect_method"
    const val KEY_PING = "last_connect_ping_ms"
    /** 2.11 (Task C) — the ONE in-flight stamp: an encoded
     *  LastConnectionPure.Stamp (method + startedAt + gen +
     *  config). Replaces quick_connecting_since +
     *  quick_connecting_method below, which stay only as
     *  legacy read keys for one release (B8: expiry used to
     *  clear the since-key but leave the method behind). */
    const val KEY_ATTEMPT = "last_connecting"
    /** 2.23 (Group B, d-iv) — the FETCH-SCOPED marker for
     *  the free-WARP fetch's WG rung: set by
     *  WireGuardActivity.tryWireGuardRung just before its
     *  post-proof connectTunnel, cleared on every rung
     *  teardown (finishWarpFetch + disconnectWg fromFetch).
     *  While set, a live WG tunnel is a fetch-owned,
     *  unproven verify — state()/refresh() must not
     *  synthesise a CONNECTING stamp for it (the 2.22
     *  phantom: the failed rung's tunnel stayed UP after
     *  its stamp was cleared, and H10 read the live
     *  method as «در حال اتصال به وایرگارد و امنزیا»).
     *  FETCH-SCOPED: never set on the personal-config
     *  chained path (connectTunnel/connectTunnelChained
     *  never touch it), and the gate ALSO requires no
     *  live attempt stamp — a stamped personal/chained
     *  connect keeps its legitimate CONNECTING even if
     *  a stale marker were ever present. The timestamp
     *  (FETCH_VERIFYING_MAX_AGE_MS freshness) is the
     *  backstop: a process death mid-rung can never
     *  leave a stale marker suppressing a later real
     *  connect past 180s. */
    const val KEY_FETCH_VERIFYING = "warp_fetch_verifying"
    const val KEY_FETCH_VERIFYING_AT = "warp_fetch_verifying_at"
    /** 2.11 (Task C) — when the proven row was written. */
    const val KEY_PROVEN_AT = "last_proven_at_ms"
    @Deprecated("Legacy stamp keys — read only, via currentAttempt(). Use KEY_ATTEMPT.")
    const val KEY_CONNECTING_SINCE = "quick_connecting_since"
    /** 2.09 — the method of the connect currently in flight
     *  (set with the stamp, cleared with it): the card under
     *  CONNECTING shows THIS method, never the stored last
     *  method — the 2026-11-29 report showed a stale
     *  a stale method while the thing actually connecting was
     *  Firefox (its unbounded retry held the card yellow). */
    @Deprecated("Legacy stamp keys — read only, via currentAttempt(). Use KEY_ATTEMPT.")
    const val KEY_CONNECTING_METHOD = "quick_connecting_method"
    /** 2.81: the identity of the exact config last connected to — a
     *  config link, a WireGuard tunnel name, or an OpenVPN
     *  profile name. Empty for Emergency (never saved). */
    const val KEY_CONFIG = "last_connect_config"
    /** 2.81: the card button's green — ONE constant, shared with the
     *  connected tile's green border on Home (fix 6), so the two greens
     *  can never drift apart. */
    const val GREEN_HEX = "#10B981"

    const val M_WIREGUARD = "wireguard"
    /** 1.74 (C): free warp — the MASQUE/WARP path (aether CLI,
     *  WgDirect/WarpConnect area). Recorded ONLY after the
     *  real-traffic verify passes (VpnClientService WARP_VERIFIED
     *  for the MASQUE/AETHER/GOOL rungs, WireGuardActivity's
     *  WG-rung verdict); never at service start. */
    const val M_WARP = WarpLastConnectPure.METHOD_WARP
    const val M_OPENVPN = "openvpn"
    const val M_EMERGENCY = "emergency"
    const val M_SMART = "smart"
    const val M_CHAIN = "chain"
    /** v1.9: «سایفون» — Psiphon in its own :psiphon process
     *  (PsiphonVpnService, its own VpnService — not
     *  VpnClientService). Its liveness is the status the
     *  service writes into prefs, not VpnClientService.
     *  Recorded at its connect-success point, never on tap. */
    const val M_PSIPHON = "psiphon"
    /** 1.85: «فایرفاکس وی‌پی‌ان» — Mozilla's Firefox VPN over MASQUE
     *  (FirefoxVpnService, its own VpnService — not VpnClientService).
     *  Recorded at its connect-success point, never on tap. */
    const val M_FIREFOX = "firefox"
    /** 2.08: «کلادفلر» — the Cloudflare section's own configs
     *  (CloudflareActivity starts VpnClientService with
     *  session_tag="cloudflare"). It had NO constant and NO
     *  liveMethod/shortMethodName branch, so a live Cloudflare
     *  session showed green + «اتصال نامشخص» and the card
     *  afterwards falsely said «آخرین اتصال v2ray». */
    const val M_CLOUDFLARE = "cloudflare"

    const val STATE_CONNECTED = 0
    const val STATE_CONNECTING = 1
    const val STATE_DISCONNECTED = 2

    /** A connect tap shows "connecting" for at most this long; a live
     *  session (or an immediate failure) clears it sooner. */
    const val CONNECTING_WINDOW_MS = 45_000L

    // ---------- recording ----------

    // ---------- 2.11 (Task C): the ONE proven writer ----------
    //
    // recordProven is the ONLY writer of the proven row
    // (KEY_METHOD / KEY_CONFIG / KEY_PING / KEY_PROVEN_AT).
    // Call it ONLY at a proven point (real traffic passed);
    // a failed attempt writes nothing, so the previous
    // proven row survives it. Writing a proven row also
    // ends the attempt: the in-flight stamp goes with it.
    // The config is ALWAYS written (value or cleared) so a
    // stale config from an older session can never be shown
    // under a different method. A negative ping clears the
    // stored ping (unknown — never fake).
    fun recordProven(ctx: Context, method: String, config: String? = null, pingMs: Long = -1L) {
        try {
            val ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_METHOD, method)
                .putLong(KEY_PROVEN_AT, System.currentTimeMillis())
                .remove(KEY_ATTEMPT)
                .remove(KEY_CONNECTING_SINCE).remove(KEY_CONNECTING_METHOD)
            if (pingMs >= 0) ed.putLong(KEY_PING, pingMs) else ed.remove(KEY_PING)
            if (config.isNullOrBlank()) ed.remove(KEY_CONFIG) else ed.putString(KEY_CONFIG, config)
            ed.apply()
        } catch (_: Exception) {}
    }

    /** The proven row as LastConnectionPure sees it, or null
     *  when nothing was ever proven. */
    fun lastProven(ctx: Context): LastConnectionPure.Proven? {
        return try {
            val m = lastMethod(ctx)?.takeIf { it.isNotBlank() } ?: return null
            val at = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_PROVEN_AT, 0L)
            LastConnectionPure.Proven(m, lastConfig(ctx), lastPingMs(ctx), at)
        } catch (_: Exception) { null }
    }

    /** The card/widget's whole input in one read: proven row
     *  + live (non-expired) in-flight stamp. */
    fun lastConnection(ctx: Context): LastConnectionPure.LastConnection =
        LastConnectionPure.LastConnection(lastProven(ctx), currentAttempt(ctx))

    @Deprecated("Use recordProven(). Kept one release so call sites outside Task C keep compiling.")
    fun record(ctx: Context, method: String, config: String? = null) {
        recordProven(ctx, method, config, -1L)
    }

    @Deprecated("Use recordProven(). Kept one release so call sites outside Task C keep compiling.")
    fun recordWithPing(ctx: Context, method: String, pingMs: Long, config: String? = null) {
        recordProven(ctx, method, config, pingMs)
    }

    /** 2.11 (Task C): forget the PROVEN row, but ONLY when the
     *  stored row IS the given one — the generalised un-record
     *  (the old clearRecordIf was WG-only, B10). A tunnel that
     *  proved DEAD after its proven record must not stay the
     *  card's last method. */
    fun clearProvenIf(ctx: Context, method: String, config: String?) {
        try {
            if (lastMethod(ctx) != method) return
            if (config != null && lastConfig(ctx) != config) return
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_METHOD).remove(KEY_CONFIG).remove(KEY_PING).remove(KEY_PROVEN_AT).apply()
        } catch (_: Exception) {}
    }

    fun lastConfig(ctx: Context): String? = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_CONFIG, null)
            ?.takeIf { it.isNotBlank() }
    } catch (_: Exception) { null }

    fun lastMethod(ctx: Context): String? = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_METHOD, null)
    } catch (_: Exception) { null }

    /** v1.29 (item 2): drop ONLY the stored ping (a live exit switch
     *  — the old exit's ping must not show under the new one); the
     *  proven method/config row stays. */
    fun clearPing(ctx: Context) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY_PING).apply()
        } catch (_: Exception) {}
    }

    fun lastPingMs(ctx: Context): Long = try {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getLong(KEY_PING, -1L)
    } catch (_: Exception) { -1L }

    // ---------- live state ----------

    /** 1.99 (Bug 2) — is the reviver test tunnel the ONLY
     *  thing live? The test is a diagnostic, not a user
     *  connection (it records nothing — see WgDirect
     *  connectConfTextDirect recordQuick = false); it must
     *  never light the card green. True when a WG tunnel
     *  is really up and every really-up tunnel name is
     *  the test tunnel's (or the names are empty but a
     *  tunnel object is UP — that is a real session, not
     *  the test, so this stays false then). */
    // SIMPLE APP: no reviver exists, so there is no reviver test tunnel
    // that could fake a live state. Always false.
    private fun isOnlyTestTunnelLive(ctx: Context): Boolean = false

    fun isLive(ctx: Context): Boolean = try {
        // 1.95 (Bug B) — Firefox was missing here: it runs its
        // own FirefoxVpnService, not VpnClientService, so the
        // card never saw it live. CONNECTED only — isLive() counts
        // CONNECTING too, and the card must stay amber until the
        // tunnel is really up (see state() below).
        // 1.99 (Bug 2): the WireGuard term is OBJECT state
        // (WgDirect.isReallyUp — a tunnel object in State.UP),
        // never the backend NAME set (isLive counts name
        // registrations, which linger after Android revokes
        // a WG service — a stale name kept the card green
        // with no live tunnel at all). And a test-tunnel-only
        // live state is NOT live: the reviver test must
        // never light the card.
        VpnClientService.isRunning ||
            (WgDirect.isReallyUp(ctx) && !isOnlyTestTunnelLive(ctx))
    } catch (_: Exception) { false }

    /** 1.99 (Bug 2) — the method of the LIVE session,
     *  derived from the live session's OWNER, never from
     *  the stored lastMethod. Null when nothing is live
     *  or no owner can be identified (a stale live state
     *  must never be attributed to whatever method
     *  happened to be recorded last — that is exactly
     *  how the card "randomly" claimed OpenVPN or
     *  Emergency when the engine was turned on: the
     *  reviver test tunnel made isLive true, and the
     *  card paired it with the stale last method).
     *  A test-tunnel-only live state has NO owner here
     *  (it is not a user connection at all). 2.03: a
     *  WG-chain session (VpnClientService tag
     *  "wireguard", via ReviverChain.startChainedVpn)
     *  maps to M_WIREGUARD, and an unrecognised tag
     *  (e.g. a stale "reviver") maps
     *  to null — never a guessed method. 2.08: tag
     *  "cloudflare" maps to M_CLOUDFLARE (it used to
     *  be in the unrecognised set). v1.3: v2ray is
     *  REMOVED entirely — a live "v2ray" tag (stale,
     *  from an older build) maps to null, never to a
     *  v2ray method that no longer exists. */
    fun liveMethod(ctx: Context): String? {
        return try {
            if (VpnClientService.isRunning) {
                when (VpnClientService.sessionTag) {
                    M_WARP -> M_WARP
                    M_WIREGUARD -> M_WIREGUARD
                    // v1.12 (C item 2): an unrecognised service tag
                    // used to return null here, hiding a live Psiphon
                    // session behind it — fall through to the Psiphon
                    // check instead of swallowing it.
                    // v1.19 (audit BUG-33): the heartbeat fallback
                    // is reachable here too — the old branch fell
                    // through to status-only, so a live Psiphon
                    // session with a cleared row read as null.
                    else -> {
                        val status = try { PsiphonConnect.status(ctx) } catch (_: Exception) { "" }
                        val age = try { PsiphonConnect.heartbeatAgeMs(ctx) } catch (_: Exception) { null }
                        if (PsiphonLivePure.isPsiphonLive(status, age)) M_PSIPHON else null
                    }
                }
            } else if (WgDirect.isReallyUp(ctx) && !isOnlyTestTunnelLive(ctx)) {
                M_WIREGUARD
            } else if (PsiphonConnect.status(ctx).startsWith("connected|")) {
                // v1.9 — Psiphon lives in its own :psiphon process;
                // VpnClientService never runs for it.
                M_PSIPHON
            } else if (PsiphonConnect.isHeartbeatFresh(ctx)) {
                // v1.18 (the button bug) — the status row is not
                // the only proof of a live Psiphon session. The
                // row may have been cleared while the tunnel is
                // still up (the v1.17 reconcile cleared live rows
                // — Eyyd); a fresh heartbeat means the :psiphon
                // service is alive and its tunnel carries traffic
                // RIGHT NOW, so the method is Psiphon even with
                // no row. This is the choke point the whole home
                // UI reads through (liveEngine -> isConnected ->
                // power-tap branch, tick guard, refreshState), so
                // one fallback here makes every state decision
                // read reality instead of the row alone. A stop
                // request deletes the heartbeat file at once, so
                // a disconnect in flight never reads live here.
                M_PSIPHON
            } else {
                null
            }
        } catch (_: Exception) { null }
    }

    /** 1.99 (Bug 2) — line 1 for a CONNECTED card whose
     *  live method is unknown: never the stored last
     *  method, never a guess. (English: "Unknown
     *  connection".) */
    fun unknownLiveText(ctx: Context): String =
        if (AppLanguage.isEnglish(ctx)) "Unknown connection"
        else "اتصال نامشخص"

    // 2.22 (H10): the proven row already verified for the
    // CURRENT live session (method + provenAt). A live
    // session that opens no history row (ProxyOnly) has no
    // persistent session-start reference, so the attempt
    // stamp (45s TTL) bootstraps the verification and this
    // marker sustains it while the session stays live.
    // Cleared whenever nothing is live, so it can never
    // leak across sessions; a new session proves with a
    // new provenAt, which never equals the marker.
    @Volatile private var verifiedProvenAtMs: Long = 0L
    @Volatile private var verifiedLiveMethod: String? = null

    // 2.22 (H10): the transport a Smart-owned session
    // actually runs on, from the stored target. freewarp
    // runs as a VpnClientService "warp" session or, when
    // the record won on the WG rung, as a WgDirect
    // tunnel — either live method matches it. (Same
    // target map Smart's own attempt stamp uses.)
    private fun smartTargetMatchesLive(target: String?, liveMethod: String?): Boolean {
        return when (target) {
            "wireguard", "amnezia" -> liveMethod == M_WIREGUARD
            "freewarp" -> liveMethod == M_WARP || liveMethod == M_WIREGUARD
            "openvpn", "freeopenvpn" -> liveMethod == M_OPENVPN
            "emergency" -> liveMethod == M_EMERGENCY
            "cloudflare" -> liveMethod == M_CLOUDFLARE
            "firefox" -> liveMethod == M_FIREFOX
            else -> false
        }
    }

    // 2.22 (H10): true only when the proven row belongs to
    // the LIVE session — method AND freshness. A proven
    // row from an EARLIER session of the same method must
    // never green the card at service start (the WARP
    // repro: the previous session's row is still stored
    // while the new one verifies for up to 12s).
    // Freshness, in order — first hit wins, and every
    // layer fails SAFE (CONNECTING, never CONNECTED):
    // (1) a live attempt stamp: the proof must be at or
    // after the attempt started; (2) the open history
    // row: the proof must be at or after the session
    // started (2s tolerance — Firefox records proven
    // just BEFORE opening its row, same proof point);
    // (3) the in-memory marker, set when this session
    // was verified earlier (ProxyOnly opens no row, so
    // its long-lived sessions are sustained this way).
    private fun provenMatchesLive(ctx: Context, proven: LastConnectionPure.Proven?, liveMethod: String?): Boolean {
        if (proven == null || liveMethod == null) return false
        if (proven.method != liveMethod) {
            // A "smart" proven row: the live session is
            // Smart-owned only when the flag says so AND
            // the stored target maps to the live transport.
            // A hand-started tunnel of the same transport
            // must never inherit a stale Smart row. (The
            // direct M_SMART == liveMethod case needs no
            // flag — only Smart starts "smart" sessions.)
            if (proven.method != M_SMART) return false
            val prefs = try { ctx.getSharedPreferences("renamer_smart", Context.MODE_PRIVATE) } catch (_: Exception) { null } ?: return false
            if (!prefs.getBoolean("smart_owns_vpn", false)) return false
            val target = try { prefs.getString("smart_target", "v2ray") } catch (_: Exception) { null }
            if (!smartTargetMatchesLive(target, liveMethod)) return false
        }
        val now = System.currentTimeMillis()
        val stamp = try { readAttemptRaw(ctx) } catch (_: Exception) { null }
        if (stamp != null && LastConnectionPure.isStampLive(stamp, now)) {
            return proven.provenAtMs >= stamp.startedAtMs
        }
        val openStart = try { SessionHistory.open(ctx)?.startMs } catch (_: Exception) { null }
        if (openStart != null && openStart > 0L) {
            return proven.provenAtMs >= openStart - 2_000L
        }
        return proven.provenAtMs == verifiedProvenAtMs && liveMethod == verifiedLiveMethod
    }

    fun state(ctx: Context): Int {
        // 2.22 (H10/U-H4): a live service alone is NOT a
        // connection — CONNECTED only when a proven row
        // exists for THIS live session (see
        // provenMatchesLive). The old code returned
        // CONNECTED (and cleared the attempt stamp) on any
        // live tick, so the card went green at service
        // start, before a single byte of traffic had
        // crossed the tunnel — and the stamp was wiped
        // even when it belonged to a DIFFERENT session
        // (plus a SharedPreferences write every second
        // while live). Live but unproven is CONNECTING,
        // and the stamp is left alone: it belongs to the
        // attempt still in flight. The 2.16/2.17 WARP
        // liveness semantics are intact (isLive is
        // unchanged): a WARP session that is live and
        // proven reads CONNECTED, live and unverified
        // reads CONNECTING.
        if (isLive(ctx)) {
            val live = liveMethod(ctx)
            val proven = try { lastProven(ctx) } catch (_: Exception) { null }
            if (provenMatchesLive(ctx, proven, live)) {
                // The attempt SUCCEEDED and the proven row
                // belongs to this session: the CONNECTING
                // stamp goes now — success never cleared it
                // before (only disconnect() did), so a live
                // session kept the 45s CONNECTING window
                // behind it and a later failure inside the
                // window read as "connecting" instead of
                // "disconnected". Only a stamp for THIS
                // method is cleared (U-H4): a foreign or
                // stale stamp is left alone.
                try {
                    val stamp = readAttemptRaw(ctx)
                    if (stamp != null && stamp.method == live) clearAttemptAny(ctx)
                } catch (_: Exception) {}
                verifiedProvenAtMs = proven!!.provenAtMs
                verifiedLiveMethod = live
                return STATE_CONNECTED
            }
            // 2.23 (d-iv) — a live WG tunnel that is a
            // fetch-owned, unproven verify is NOT a
            // connection in flight: the failed rung's
            // tunnel stays UP after its stamp is cleared
            // (backend DOWN is async), and H10 read the
            // live method as «در حال اتصال به وایرگارد و
            // امنزیا» for a tunnel that was never a
            // config and never carried traffic. While the
            // fetch marker is set and no real attempt
            // stamp exists, the card reads DISCONNECTED
            // (proven history), never CONNECTING. A
            // stamped connect — personal, chained, or
            // the fetch's own post-proof connect — keeps
            // its legitimate CONNECTING (the gate needs
            // no live stamp), and any other live method
            // is untouched.
            if (WarpFetchGatePure.shouldSuppressFetchConnecting(
                    live, isFetchVerifying(ctx), currentAttempt(ctx) != null)) {
                return STATE_DISCONNECTED
            }
            return STATE_CONNECTING
        }
        verifiedProvenAtMs = 0L
        verifiedLiveMethod = null
        // 2.11 (Task C): the stamp decides. An expired stamp
        // is cleared here — method AND since together (B8:
        // the old code removed only the since-key and left
        // the method behind for the next read).
        val stamp = readAttemptRaw(ctx)
        if (stamp != null) {
            if (LastConnectionPure.isStampLive(stamp, System.currentTimeMillis())) return STATE_CONNECTING
            try { clearAttemptAny(ctx) } catch (_: Exception) {}
        }
        return STATE_DISCONNECTED
    }

    // ---------- 2.11 (Task C): the ONE in-flight stamp ----------

    /** The ONE stamp writer: every connect entry stamps the
     *  attempt it starts (method + config, gen = previous gen
     *  + 1, monotonically increasing). A new attempt replaces
     *  the old stamp outright (last-writer-wins is correct
     *  HERE — there is exactly one in-flight attempt). */
    fun beginAttempt(ctx: Context, method: String, config: String? = null) {
        try {
            val prev = readAttemptRaw(ctx)
            val gen = (prev?.gen ?: 0L) + 1L
            val stamp = LastConnectionPure.Stamp(
                method, config?.takeIf { it.isNotBlank() },
                System.currentTimeMillis(), gen)
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_ATTEMPT, LastConnectionPure.encodeStamp(stamp))
                .remove(KEY_CONNECTING_SINCE).remove(KEY_CONNECTING_METHOD)
                .apply()
        } catch (_: Exception) {}
    }

    /** The raw stamp, expired or not (state() needs the
     *  expired one to clear it; readers want the live one).
     *  Falls back to the legacy since/method keys for one
     *  release so an attempt stamped just before the
     *  upgrade still reads. */
    private fun readAttemptRaw(ctx: Context): LastConnectionPure.Stamp? {
        return try {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            LastConnectionPure.decodeStamp(prefs.getString(KEY_ATTEMPT, null))
                ?: run {
                    val since = prefs.getLong(KEY_CONNECTING_SINCE, 0L)
                    if (since <= 0L) return null
                    val m = prefs.getString(KEY_CONNECTING_METHOD, null)?.takeIf { it.isNotBlank() }
                        ?: return null
                    LastConnectionPure.Stamp(m, null, since, 0L)
                }
        } catch (_: Exception) { null }
    }

    /** The live in-flight stamp, or null when there is none
     *  (or it expired — an expired stamp is cleared on read). */
    fun currentAttempt(ctx: Context): LastConnectionPure.Stamp? {
        val stamp = readAttemptRaw(ctx) ?: return null
        if (LastConnectionPure.isStampLive(stamp, System.currentTimeMillis())) return stamp
        try { clearAttemptAny(ctx) } catch (_: Exception) {}
        return null
    }

    /** Generation of the live stamp, or -1 when there is none.
     *  Disconnect paths that own a generation clear with it. */
    fun attemptGen(ctx: Context): Long =
        try { currentAttempt(ctx)?.gen ?: -1L } catch (_: Exception) { -1L }

    /** 2.23 (d-iv) — set/clear the fetch-verifying marker
     *  (see KEY_FETCH_VERIFYING). Only the free-WARP
     *  fetch's WG rung writes it. */
    fun setFetchVerifying(ctx: Context, on: Boolean) {
        try {
            val ed = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            if (on) {
                ed.putBoolean(KEY_FETCH_VERIFYING, true)
                    .putLong(KEY_FETCH_VERIFYING_AT, System.currentTimeMillis())
            } else {
                ed.remove(KEY_FETCH_VERIFYING).remove(KEY_FETCH_VERIFYING_AT)
            }
            ed.apply()
        } catch (_: Exception) {}
    }

    /** 2.23 (d-iv) — is a fetch-owned WG verify in flight
     *  RIGHT NOW (marker set AND fresh)? The freshness
     *  bound is the backstop against a stale marker from
     *  a process death mid-rung. */
    fun isFetchVerifying(ctx: Context): Boolean {
        return try {
            val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(KEY_FETCH_VERIFYING, false)) return false
            WarpFetchGatePure.fetchVerifyingFresh(
                prefs.getLong(KEY_FETCH_VERIFYING_AT, 0L),
                System.currentTimeMillis())
        } catch (_: Exception) { false }
    }

    /** Clear the stamp, but ONLY when its generation matches
     *  (B7: generation-blind clears used to kill a newer
     *  attempt). A gen of -1 clears nothing. */
    fun clearAttempt(ctx: Context, gen: Long) {
        try {
            val cur = readAttemptRaw(ctx) ?: return
            if (gen < 0L || cur.gen != gen) return
            clearAttemptAny(ctx)
        } catch (_: Exception) {}
    }

    /** Clear any in-flight stamp, whatever its generation —
     *  user cancel, disconnect, failed attempt, process-start
     *  reconcile. Clears the new key AND both legacy keys. */
    fun clearAttemptAny(ctx: Context) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_ATTEMPT)
                .remove(KEY_CONNECTING_SINCE).remove(KEY_CONNECTING_METHOD).apply()
        } catch (_: Exception) {}
    }

    /** 2.23 (Group B, Group C flag) — clear the in-flight
     *  stamp, but ONLY when it still belongs to [method]
     *  (+ [config] when given). The OVPN retry ladder
     *  calls this from its terminal failure paths:
     *  beginAttempt stamps at tap and the 45s stamp used
     *  to survive a <1s ladder failure, so the home card
     *  kept saying «connecting» for a dead config. The
     *  method+config match keeps a newer attempt —
     *  same section or another — untouched (the
     *  ladder's own retryGen guard covers the re-tap;
     *  this covers a cross-section attempt that
     *  started while the ladder was dying). A null
     *  config matches any config of the method. A
     *  missing/expired stamp is a no-op. Mirrors
     *  clearProvenIf's matching shape. */
    fun clearAttemptIf(ctx: Context, method: String, config: String? = null) {
        try {
            val cur = currentAttempt(ctx) ?: return
            if (cur.method != method) return
            if (config != null && cur.config != config) return
            clearAttemptAny(ctx)
        } catch (_: Exception) {}
    }

    @Deprecated("Use beginAttempt(). Kept one release so call sites outside Task C keep compiling.")
    fun setConnecting(ctx: Context, method: String? = null) {
        if (!method.isNullOrBlank()) beginAttempt(ctx, method, null)
    }

    @Deprecated("Use clearAttemptAny(). Kept one release so call sites outside Task C keep compiling.")
    fun clearConnecting(ctx: Context) {
        clearAttemptAny(ctx)
    }

    @Deprecated("Use clearProvenIf(). Kept one release so call sites outside Task C keep compiling.")
    fun clearRecordIf(ctx: Context, method: String, config: String?) {
        clearProvenIf(ctx, method, config)
    }

    // ---------- ping lookup for a config link ----------

    /** The stored ping (ms) for a config link, or -1 when the app has never
     *  measured it. Keys are XraySpeedtest.dedupKey, like ping_delays.
     *  2.22 (U-H5): the delays live in the "ping_delays" JSON
     *  string (the same object Monitoring reads) — the old
     *  getLong(dedupKey) read a per-key long that is never
     *  written, so every v2ray ping came back -1. */
    fun pingForLink(ctx: Context, link: String?): Long {
        if (link.isNullOrBlank()) return -1L
        return try {
            val key = XraySpeedtest.dedupKey(link)
            val dj = try {
                org.json.JSONObject(ctx.getSharedPreferences("renamer_subs", Context.MODE_PRIVATE)
                    .getString("ping_delays", "{}") ?: "{}")
            } catch (_: Exception) { org.json.JSONObject() }
            val ms = dj.optInt(key, -1)
            if (ms >= 0) ms.toLong() else -1L
        } catch (_: Exception) { -1L }
    }

    /** Persian digits for the ping number in Persian mode ("۱۲۴ms"). */
    fun pingText(ctx: Context, ms: Long): String {
        val s = "${ms}ms"
        return if (AppLanguage.isEnglish(ctx)) s else faDigits(s)
    }

    /** 2.81: the SHORT method name for line 1 — «آخرین اتصال <method>».
     *  WireGuard is just «وایرگارد» here, not «وایرگارد و امنزیا»
     *  (the user's own wording). */
    fun shortMethodName(ctx: Context, method: String?): String {
        val en = AppLanguage.isEnglish(ctx)
        return when (method) {
            // v1.3: v2ray is REMOVED entirely (its method
            // is gone). The old else-branch returned "v2ray"
            // for EVERY unknown method (Cloudflare before its
            // branches, and any future method) — an unknown method
            // is "Unknown connection" now, never a guessed "v2ray".
            M_WIREGUARD -> if (en) "WireGuard" else "وایرگارد"
            // 1.74 (C): the warp section — line 1 reads
            // «آخرین اتصال وارپ رایگان»; line 2 is the
            // record's own name ("free warp").
            M_WARP -> WarpLastConnectPure.displayMethodName(en)
            M_OPENVPN -> "OpenVPN"
            M_EMERGENCY -> if (en) "Emergency" else "اتصال اضطراری"
            M_SMART -> if (en) "Smart Connect" else "اتصال هوشمند"
            M_CHAIN -> if (en) "Double chain" else "زنجیره دوتایی"
            // 1.85: Firefox VPN, same pattern, its own method id.
            M_FIREFOX -> if (en) "Firefox VPN" else "فایرفاکس وی‌پی‌ان"
            // 2.08: Cloudflare had NO branch here, so the card
            // fell through to else -> "v2ray" — the home box
            // said «آخرین اتصال v2ray» after a Cloudflare
            // session. The name is "Cloudflare" in both
            // languages, like the section's own title.
            M_CLOUDFLARE -> "Cloudflare"
            else -> unknownLiveText(ctx)
        }
    }

    /** 2.81: line 1 — «آخرین اتصال <method>» in one line.
     *  2.11 (B11): an unknown method is never dressed up as
     *  «آخرین اتصال v2ray» — line 1 is just "Unknown
     *  connection" / «اتصال نامشخص» on its own. */
    fun line1Text(ctx: Context, method: String): String {
        val known = method in setOf(
            M_WIREGUARD, M_WARP, M_OPENVPN, M_EMERGENCY,
            M_SMART, M_CHAIN, M_FIREFOX, M_CLOUDFLARE)
        if (!known) return unknownLiveText(ctx)
        return if (AppLanguage.isEnglish(ctx)) "Last connection: ${shortMethodName(ctx, method)}"
        else "آخرین اتصال ${shortMethodName(ctx, method)}"
    }

    /** 2.81: the display name for line 2 from a recorded config
     *  identity. A config link becomes its display name; a
     *  tunnel/profile name, or a chain's "hop → hop" detail,
     *  is shown as-is. Null when there is no config to show
     *  (Emergency). */
    fun configDisplayName(ctx: Context, config: String?): String? {
        if (config.isNullOrBlank()) return null
        return try {
            val c = config.trim()
            if (c.startsWith("vless://") || c.startsWith("vmess://") ||
                c.startsWith("trojan://") || c.startsWith("ss://") ||
                c.startsWith("ssr://") || c.startsWith("GROUP::") ||
                c.startsWith("CHAIN::") || c.trimStart().startsWith("{")) {
                XraySpeedtest.displayName(c).takeIf { it.isNotBlank() }
            } else c
        } catch (_: Exception) { config }
    }

    /** 2.81: one speed value, KB/s in — same shape as the widgets
     *  ("1.2 MB/s" / "340 KB/s"), Persian digits in Persian mode. */
    fun formatSpeed(ctx: Context, kbps: Long): String {
        val s = if (kbps >= 1024) String.format(java.util.Locale.US, "%.1f MB/s", kbps / 1024f)
        else "$kbps KB/s"
        return if (AppLanguage.isEnglish(ctx)) s else faDigits(s).replace('.', '٫')
    }

    /** 2.81: line 3's speeds part — "↓ 1.2 MB/s   ↑ 340 KB/s".
     *  Null when the live speeds are unknown (never fake numbers). */
    fun speedsText(ctx: Context): String? {
        return try {
            val (down, up) = VpnNotification.currentSpeedsKbps(ctx)
            if (down < 0 || up < 0) null
            else "↓ ${formatSpeed(ctx, down)}   ↑ ${formatSpeed(ctx, up)}"
        } catch (_: Exception) { null }
    }

    /** 2.25: the live speeds as a pair (down, up) in KB/s —
     *  the same source as speedsText, split so the card
     *  can print upload and download on their own line.
     *  Null when the live speeds are unknown. */
    fun speedsPair(ctx: Context): Pair<Long, Long>? {
        return try {
            val (down, up) = VpnNotification.currentSpeedsKbps(ctx)
            if (down < 0 || up < 0) null else down to up
        } catch (_: Exception) { null }
    }

    /** 2.25: the live session's exit country, or null when
     *  the live session has measured none. The open session
     *  record is the same source Monitoring's exit line
     *  reads (SessionHistory.open). Never invented. */
    fun liveExitCountry(ctx: Context): String? {
        return try {
            SessionHistory.open(ctx)?.exitCountry?.takeIf { it.isNotBlank() }
        } catch (_: Exception) { null }
    }

    /** 2.26 (bugs #1/#6, W4-H5 / X3-M3) — stamp the open
     *  session's exit country from the LIVE tunnel, at the
     *  proven point — the same through-tunnel lookup
     *  Monitoring uses (exitIpProbe + GeoFlag), but fired
     *  here instead of only when Monitoring is open. Runs
     *  on a background thread, once per session (a
     *  non-blank exit is never re-stamped); setExit no-ops
     *  when the session has since changed, so a stale
     *  probe can never stamp a new session. Never invents:
     *  a failed probe stamps nothing and the line stays
     *  "—". No-op when no session is open.
     *  2.27 (Group A, bug #3): the probe is RETRIED, not
     *  single-shot — one slow/failed ipify or geo lookup
     *  used to leave the country "—" for the whole
     *  session, because nothing ever called this again.
     *  Up to 3 attempts, 5 s apart, while the row still
     *  lacks a full exit and the session has not changed;
     *  a later attempt still fills only what is missing.
     *  v1.17 items 1(a)+4 — DEFENSE IN DEPTH: when the open
     *  row already has an exitCountry stamped by the ENGINE
     *  (the Psiphon poll loop stamps the FINAL hop's NL/US
     *  country), it is PRESERVED — the probe fills ONLY the
     *  IP, and probe geo fills country/cc/city ONLY when
     *  they are blank (ExitStampPure.merge). Before this, a
     *  probe geo from the phone's DIRECT IP (Iran) overwrote
     *  the engine-stamped NL/US country. The primary fix is
     *  ConnVerify.activeTunnel()'s Psiphon branch (the probe
     *  now rides the Psiphon SOCKS and returns the real
     *  final-hop exit IP); this merge is the second wall.
     */
    fun stampExitFromTunnel(ctx: Context) {
        try {
            val open = SessionHistory.open(ctx) ?: return
            if (open.exitCountry.isNotBlank() && open.exitIp.isNotBlank()) return
            val startMs = open.startMs
            Thread {
                try {
                    repeat(3) { attempt ->
                        // Stop when the row already has a full
                        // exit (another stamper filled it), or
                        // the session moved on (a stale probe
                        // must never stamp the new session).
                        val cur0 = try { SessionHistory.open(ctx) } catch (_: Exception) { null } ?: return@Thread
                        if (cur0.startMs != startMs) return@Thread
                        if (cur0.exitCountry.isNotBlank() && cur0.exitIp.isNotBlank()) return@Thread
                        val hadCountry = cur0.exitCountry.isNotBlank()
                        val ip = try { ConnVerify.exitIpProbe(ctx) } catch (_: Exception) { null }
                        if (!ip.isNullOrBlank()) {
                            val geo = try { GeoFlag.lookupSync(ip) } catch (_: Exception) { null }
                            val triple = geo?.first
                            // v1.17 items 1(a)+4: fill ONLY what is
                            // missing — an engine-stamped country
                            // (final hop, NL/US) is never overwritten
                            // by probe geo, even when the geo lookup
                            // succeeds (see ExitStampPure.merge).
                            val cur = try { SessionHistory.open(ctx) } catch (_: Exception) { null }
                            val merged = ExitStampPure.merge(
                                curIp = cur?.exitIp ?: "", curCc = cur?.exitCc ?: "",
                                curCountry = cur?.exitCountry ?: "", curCity = cur?.exitCity ?: "",
                                probeIp = ip, geo = triple)
                            SessionHistory.setExit(ctx, merged.ip, merged.cc, merged.country, merged.city, startMs)
                            // Done when the country is known (from
                            // the geo lookup, or from an earlier
                            // engine stamp it preserved); otherwise
                            // try the geo lookup again.
                            if (triple != null || hadCountry) return@Thread
                        }
                        if (attempt < 2) try { Thread.sleep(5_000) } catch (_: Exception) { return@Thread }
                    }
                } catch (_: Exception) {}
            }.apply { isDaemon = true }.start()
        } catch (_: Exception) {}
    }

    private fun faDigits(s: String): String {
        val fa = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
        val out = StringBuilder()
        for (c in s) out.append(if (c in '0'..'9') fa[c - '0'] else c)
        return out.toString()
    }
}
