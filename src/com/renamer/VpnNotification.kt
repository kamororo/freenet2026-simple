package com.renamer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.TrafficStats
import android.os.Build
import android.os.Process
import org.json.JSONObject
import java.io.File

/**
 * Ongoing VPN status notification for VpnClientService
 * (v2ray / emergency connects).
 *
 * What it shows, per the user's request:
 * - the connected config's name (title),
 * - which kind it is (v2ray / emergency / WireGuard /
 *   OpenVPN — the kind label, not the config's secrets),
 * - the country/city of the config's IP (from the same
 *   cached geo lookup GeoFlag uses; never a live network
 *   call from the refresh loop),
 * - the current speed of the VPN tunnel.
 *
 * Speed measurement and its limits (read this before
 * trusting the number):
 * - v1.2: it reads the app's own UID byte counters
 *   (TrafficStats.getUidRxBytes/TxBytes). The Xray core,
 *   the aether CLI and the WG cores all run under
 *   this app's UID, so their tunnel traffic is counted
 *   here. The old /proc/net/dev TUN read is kept as a
 *   fallback for devices whose kernel does not track
 *   per-UID bytes (returns -1). WHY the change: the app
 *   disallows its own UID from its own VPN, so the cores'
 *   traffic never crosses tun0 — the TUN counters stayed
 *   flat and the home box showed "—" for up/down forever
 *   (v1.1 defect). The WG rung's interface name never
 *   matched the TUN prefix filter either.
 * - The rate is (delta bytes / delta seconds / 1024),
 *   i.e. total tunnel throughput, down + up combined.
 * - It is NOT per-config: it is all tunnel traffic of
 *   this app. It also includes the app's own small direct
 *   traffic (log links, sub refreshes) — that noise is
 *   tiny next to tunnel traffic, and the number is never
 *   the device's raw/direct speed.
 * - The first call only establishes a baseline and
 *   returns -1 (shown as "—"); the first real value
 *   appears on the next refresh (~3 seconds later).
 * - On any read/parse failure it returns -1 and the
 *   caller shows "—" instead of a number. It never
 *   throws and never blocks the UI thread (the service
 *   refreshes it from a background handler thread).
 *
 * Disconnected state: showDisconnected() CANCELS the
 * ongoing notification and leaves no notification
 * behind, so a stale "connected" notification can never
 * linger after a disconnect. Trade-off, stated plainly:
 * once disconnected there is no notification left to tap
 * "Connect" on — reconnecting is done by reopening the
 * app (or via Smart Connect). If a persistent
 * "disconnected, tap to connect" notification is wanted
 * later, it is a one-line change inside showDisconnected
 * (build a non-ongoing notification with only the
 * Connect action instead of cancelling).
 */
object VpnNotification {
    const val CHANNEL_ID = "vpn_status"
    const val NOTIF_ID = 3001

    const val ACTION_DISCONNECT = "com.renamer.VPN_DISCONNECT"
    const val ACTION_CONNECT = "com.renamer.VPN_CONNECT"
    const val ACTION_RESTART = "com.renamer.VPN_RESTART"

    private val speedLock = Any()
    private var lastBytes: Long = -1
    private var lastTimeMs: Long = 0

    /** Hosts for which a background GeoFlag.lookup has
     *  already been triggered this process lifetime, so
     *  the refresh loop never spams lookups. */
    private val lookupTriggered = mutableSetOf<String>()

    /** v1.49 — the notification's large icon: the app's own icon,
     *  cropped TIGHT to the globe (R.drawable.ic_notification_large,
     *  from the adaptive-icon foreground layer — NOT the launcher
     *  PNG, which is a fully-opaque navy square with the globe
     *  small in the middle and would show a blue ring around the
     *  globe). Decoded once and cached: the Psiphon live
     *  notification is rebuilt every 2 s, and re-decoding a
     *  265x265 PNG on every tick would be pure waste. */
    @Volatile private var largeIconCache: Bitmap? = null
    private var largeIconTried = false

    fun notifLargeIcon(ctx: Context): Bitmap? {
        synchronized(this) {
            largeIconCache?.let { return it }
            if (largeIconTried) return null
            largeIconTried = true
            return try {
                BitmapFactory.decodeResource(ctx.resources, R.drawable.ic_notification_large)
                    ?.also { largeIconCache = it }
            } catch (_: Throwable) { null }
        }
    }

    fun kindLabel(ctx: Context, kind: String): String = when (kind) {
        "emergency" -> AppLanguage.v2rayT(ctx, "اتصال اضطراری", "Emergency")
        "wireguard" -> AppLanguage.v2rayT(ctx, "وایرگارد و امنزیا", "WireGuard & Amnezia")
        "openvpn" -> "OpenVPN"
        "warp" -> AppLanguage.v2rayT(ctx, "وارپ", "WARP")
        else -> AppLanguage.v2rayT(ctx, "نامشخص", "Unknown")
    }

    /** Live status line. kind is the DISPLAY label
     *  (see kindLabel). Unknown location is passed as
     *  "—" by the caller and shown as-is; unknown speed
     *  (speedKbps < 0) is shown as "—" too. */
    fun statusLine(speedKbps: Long, country: String, city: String, kind: String): String {
        val location = when {
            country.isBlank() -> null
            city.isBlank() -> country
            else -> "$country، $city"
        }
        val speed = if (speedKbps < 0) "—"
            else "$speedKbps کیلوبایت بر ثانیه"
        val parts = mutableListOf(kind)
        if (location != null) parts += location
        parts += speed
        return parts.joinToString(" • ")
    }

    /** Same line, in the user's selected language
     *  (English gets "KB/s" and a comma separator;
     *  1.92: Russian gets "КБ/с" and a comma separator
     *  instead of the Persian line). */
    fun statusLine(ctx: Context, speedKbps: Long, country: String, city: String, kind: String): String {
        if (AppLanguage.isRussian(ctx)) {
            val location = when {
                country.isBlank() -> null
                city.isBlank() -> country
                else -> "$country, $city"
            }
            val speed = if (speedKbps < 0) "—" else "$speedKbps КБ/с"
            val parts = mutableListOf(kind)
            if (location != null) parts += location
            parts += speed
            return parts.joinToString(" • ")
        }
        if (!AppLanguage.v2rayIsEnglish(ctx)) return statusLine(speedKbps, country, city, kind)
        val location = when {
            country.isBlank() -> null
            city.isBlank() -> country
            else -> "$country, $city"
        }
        val speed = if (speedKbps < 0) "—" else "$speedKbps KB/s"
        val parts = mutableListOf(kind)
        if (location != null) parts += location
        parts += speed
        return parts.joinToString(" • ")
    }

    private val splitLock = Any()

    /** Tunnel byte counters: the app's own UID counters
     *  first (TrafficStats — the Xray core, aether CLI and
     *  WG cores all run under this UID, so their
     *  tunnel traffic is counted), /proc/net/dev TUN sum as
     *  fallback when the kernel does not track per-UID
     *  bytes (returns -1). Returns (rx, tx, found).
     *  v1.2 — the TUN-only read was the box-speed defect:
     *  the app's own traffic bypasses tun0, so the TUN
     *  counters never moved and up/down stayed "—". */
    private fun tunnelBytes(): Triple<Long, Long, Boolean> {
        try {
            val uid = Process.myUid()
            val rx = TrafficStats.getUidRxBytes(uid)
            val tx = TrafficStats.getUidTxBytes(uid)
            if (rx >= 0 && tx >= 0) return Triple(rx, tx, true)
        } catch (_: Exception) {}
        // Fallback: TUN interfaces from /proc/net/dev.
        return try {
            var rx = 0L
            var tx = 0L
            var found = false
            for (line in File("/proc/net/dev").readLines()) {
                val trimmed = line.trim()
                if (!trimmed.contains(":")) continue
                val iface = trimmed.substringBefore(":").trim()
                if (!(iface.startsWith("tun") || iface.startsWith("wg") ||
                    iface.startsWith("awg") || iface.startsWith("amnezia") ||
                    iface.startsWith("ovpn") || iface.startsWith("ppp"))) continue
                val fields = trimmed.substringAfter(":").trim().split(Regex("\\s+"))
                if (fields.size < 9) continue
                val r = fields[0].toLongOrNull() ?: continue
                val t = fields[8].toLongOrNull() ?: continue
                rx += r; tx += t; found = true
            }
            Triple(rx, tx, found)
        } catch (_: Exception) {
            Triple(0L, 0L, false)
        }
    }

    /** Current tunnel throughput split into down/up KB/s, or
     *  (-1, -1) when unknown (the first call only establishes
     *  the baseline, like currentSpeedKbps). Same source and
     *  same limits: app-UID traffic (tunnel + the app's own
     *  small direct traffic), not per-config. The
     *  baseline lives in SharedPreferences so it survives
     *  process death: the 2.33 in-memory baseline was wiped
     *  whenever the provider process died, so speeds stayed
     *  dashes forever. Calls closer than 1s apart return
     *  unknown WITHOUT moving the baseline, so a burst of
     *  widget updates cannot produce absurd rates.
     *  Safe to call from any thread; never throws. */
    /** v1.19 (user item 7 + audit BUG-55): when a Psiphon
     *  session is live, the speeds come from the Psiphon-native
     *  byte totals (onBytesTransferred, "psiphon_bytes.txt") —
     *  the app-UID counters read 0 in a quiet 2 s window and
     *  printed "· KB/s" while traffic flowed. The Psiphon
     *  totals are tunnel bytes, not this app's UID. */
    fun currentSpeedsKbps(ctx: Context): Pair<Long, Long> {
        try {
            val psiphon = readPsiphonBytes(ctx)
            if (psiphon != null) {
                val (rx, tx, atMs) = psiphon
                if (System.currentTimeMillis() - atMs < 30_000L) {
                    val now = System.currentTimeMillis()
                    synchronized(splitLock) {
                        val prefs = ctx.getSharedPreferences("renamer_widget_speeds", Context.MODE_PRIVATE)
                        val prevRx = prefs.getLong("prx", -1)
                        val prevTx = prefs.getLong("ptx", -1)
                        val prevT = prefs.getLong("pt", 0)
                        if (prevRx < 0 || prevT <= 0 || rx < prevRx || tx < prevTx) {
                            prefs.edit().putLong("prx", rx).putLong("ptx", tx).putLong("pt", now).apply()
                            return Pair(-1L, -1L)
                        }
                        val dt = now - prevT
                        if (dt < 1000) return Pair(-1L, -1L)
                        val down = (rx - prevRx) * 1000 / dt / 1024
                        val up = (tx - prevTx) * 1000 / dt / 1024
                        prefs.edit().putLong("prx", rx).putLong("ptx", tx).putLong("pt", now).apply()
                        return Pair(down.coerceAtLeast(0), up.coerceAtLeast(0))
                    }
                }
            }
        } catch (_: Exception) {}
        return try {
            val (rx, tx, found) = tunnelBytes()
            if (!found) return Pair(-1L, -1L)
            val now = System.currentTimeMillis()
            synchronized(splitLock) {
                val prefs = ctx.getSharedPreferences("renamer_widget_speeds", Context.MODE_PRIVATE)
                val prevRx = prefs.getLong("rx", -1)
                val prevTx = prefs.getLong("tx", -1)
                val prevT = prefs.getLong("t", 0)
                if (prevRx < 0 || prevT <= 0 || rx < prevRx || tx < prevTx) {
                    prefs.edit().putLong("rx", rx).putLong("tx", tx).putLong("t", now).apply()
                    return Pair(-1L, -1L)
                }
                val dt = now - prevT
                if (dt < 1000) return Pair(-1L, -1L)
                val down = (rx - prevRx) * 1000 / dt / 1024
                val up = (tx - prevTx) * 1000 / dt / 1024
                prefs.edit().putLong("rx", rx).putLong("tx", tx).putLong("t", now).apply()
                Pair(down.coerceAtLeast(0), up.coerceAtLeast(0))
            }
        } catch (_: Exception) {
            Pair(-1L, -1L)
        }
    }

    /** v1.19 (audit BUG-55): ONE speed baseline — the old
     *  in-memory currentSpeedKbps() kept a second baseline
     *  that stole samples from the prefs baseline (each
     *  consumer's read reset the other's delta). The
     *  no-ctx overload now reads the same prefs baseline
     *  via a cached application context when available, and
     *  -1 otherwise. */
    private var appCtxRef: android.content.Context? = null
    fun setAppContext(ctx: android.content.Context) { appCtxRef = ctx.applicationContext }
    fun currentSpeedKbps(): Long {
        val ctx = appCtxRef ?: return -1
        return try {
            currentSpeedsKbps(ctx).let { (down, up) ->
                if (down < 0 || up < 0) -1 else down + up
            }
        } catch (_: Throwable) { -1 }
    }

    /** The Psiphon-native byte totals written by
     *  PsiphonVpnService.onBytesTransferred, or null. */
    private fun readPsiphonBytes(ctx: android.content.Context): Triple<Long, Long, Long>? {
        return try {
            val raw = java.io.File(ctx.filesDir, "psiphon_bytes.txt").readText().trim()
            val parts = raw.split("|")
            if (parts.size < 3) return null
            val sent = parts[0].toLongOrNull() ?: return null
            val received = parts[1].toLongOrNull() ?: return null
            val atMs = parts[2].toLongOrNull() ?: return null
            Triple(received, sent, atMs)
        } catch (_: Exception) { null }
    }

    /** Cached geo result for a host, read DIRECTLY from
     *  the geo_cache JSON (same format GeoFlag writes:
     *  host -> "CC|Country|City"). Returns null when not
     *  cached yet. Never does a network call. */
    fun cachedLocation(ctx: Context, host: String?): Triple<String, String, String>? {
        if (host.isNullOrBlank()) return null
        return try {
            val raw = ctx.getSharedPreferences("renamer_vpn", Context.MODE_PRIVATE)
                .getString("geo_cache_v2", "") ?: ""
            if (raw.isBlank()) return null
            val value = JSONObject(raw).optString(host, "")
            if (value.isBlank()) return null
            val parts = value.split("|")
            if (parts.size < 3) return null
            Triple(parts[0], parts[1], parts[2])
        } catch (_: Exception) { null }
    }

    /** Triggers a background GeoFlag.lookup for this host
     *  at most once per process, so a later refresh can
     *  show the country/city from cache. Never blocks. */
    fun ensureLookup(ctx: Context, host: String?) {
        if (host.isNullOrBlank()) return
        synchronized(lookupTriggered) {
            if (!lookupTriggered.add(host)) return
        }
        try { GeoFlag.lookup(ctx, host) { _, _, _ -> } } catch (_: Throwable) {}
    }

    private fun ensureChannel(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        AppLanguage.v2rayT(ctx, "وضعیت VPN", "VPN Status"),
                        NotificationManager.IMPORTANCE_LOW
                    )
                )
            }
        } catch (_: Throwable) {}
    }

    /** v1.28 (item 15): the buttons start VpnActionService (a
     *  foreground service in the main process) instead of a bare
     *  broadcast — «قطع» and «اتصال مجدد» work with the app closed. */
    fun actionIntent(ctx: Context, action: String, requestCode: Int): PendingIntent = when (action) {
        ACTION_DISCONNECT -> VpnActionService.pendingIntent(ctx, VpnActionService.ACTION_DISCONNECT, requestCode)
        ACTION_RESTART -> VpnActionService.pendingIntent(ctx, VpnActionService.ACTION_RECONNECT, requestCode)
        else -> VpnActionService.pendingIntent(ctx, VpnActionService.ACTION_CONNECT, requestCode)
    }

    /** v1.28 (item 15): the last non-negative speed pair, held for
     *  10 s so a quiet / stolen sample window does not flash "—". */
    @Volatile private var heldDown = -1L
    @Volatile private var heldUp = -1L
    @Volatile private var heldAtMs = 0L

    fun heldSpeeds(ctx: Context): Pair<Long, Long> {
        val (d, u) = try { currentSpeedsKbps(ctx) } catch (_: Throwable) { Pair(-1L, -1L) }
        val now = System.currentTimeMillis()
        if (d >= 0 && u >= 0) { heldDown = d; heldUp = u; heldAtMs = now; return Pair(d, u) }
        return if (now - heldAtMs <= 10_000L) Pair(heldDown, heldUp) else Pair(-1L, -1L)
    }

    /** Builds (but does not post) the connected
     *  notification. The service passes this to
     *  startForeground; showConnected posts it directly. */
    /** Egress measurement for the connected link,
     *  read directly from the geo_egress JSON. */
    fun egressLocation(ctx: Context, link: String?): Triple<String, String, String>? {
        if (link.isNullOrBlank()) return null
        return try { GeoFlag.egressFor(ctx, link) } catch (_: Exception) { null }
    }

    fun buildConnected(ctx: Context, kind: String, configName: String, host: String?, link: String? = null): Notification {
        ensureChannel(ctx)
        val label = kindLabel(ctx, kind)
        val title = configName.ifBlank { label }
        val cached = egressLocation(ctx, link) ?: cachedLocation(ctx, host)
        if (cached == null) ensureLookup(ctx, host)
        val country = cached?.second ?: "—"
        val city = cached?.third ?: ""
        // v1.28 (item 15): title = connected location (the session's
        // exit stamp first — the tunnel's real exit), text = live
        // down / up speed + ping (NotifTextPure).
        val fa = !AppLanguage.isEnglish(ctx)
        val open = try { SessionHistory.open(ctx) } catch (_: Throwable) { null }
        val exitName = open?.exitCountry?.takeIf { it.isNotBlank() } ?: country.takeIf { it != "—" } ?: ""
        val flag = open?.exitCc?.takeIf { it.isNotBlank() }?.let { try { GeoFlag.flagEmoji(it) } catch (_: Throwable) { "" } } ?: ""
        val (down, up) = heldSpeeds(ctx)
        val ping = try { QuickConnect.lastPingMs(ctx) } catch (_: Throwable) { -1L }
        val text = NotifTextPure.body(down, up, ping, fa)
        val liveTitle = NotifTextPure.title(flag, exitName, label, fa)
        val openApp = Intent(ctx, SimpleHomeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openFlags = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            PendingIntent.FLAG_IMMUTABLE else 0) or PendingIntent.FLAG_UPDATE_CURRENT
        val content = PendingIntent.getActivity(ctx, 0, openApp, openFlags)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(ctx, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
        }
        return builder
            .setContentTitle(liveTitle)
            .setContentText(text)
            .setSubText(title)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setLargeIcon(notifLargeIcon(ctx))
            .setContentIntent(content)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // v1.19 (audit BUG-55): no Connect action on an
            // already-connected notification — it was pointless.
            .addAction(0, AppLanguage.v2rayT(ctx, NotifTextPure.ACTION_DISCONNECT_FA, "Disconnect"),
                actionIntent(ctx, ACTION_DISCONNECT, 1))
            .addAction(0, AppLanguage.v2rayT(ctx, NotifTextPure.ACTION_RECONNECT_FA, "Reconnect"),
                actionIntent(ctx, ACTION_RESTART, 3))
            .build()
    }

    /** v1.33 (user 14:10: the notification stayed after an in-app
     *  disconnect): once a disconnect removed the notification, no late
     *  refresh tick may re-post it. [allowPosting] re-opens the gate when a
     *  NEW session starts (VpnClientService.startNotif). Every post and the
     *  cancel run under [postLock], so a tick that already passed its own
     *  isRunning check cannot land after the cancel. */
    private val postLock = Any()
    @Volatile private var postSuppressed = false

    /** The :psiphon service's own live notification id (PsiphonVpnService). */
    const val PSIPHON_NOTIF_ID = 3002
    /** VpnActionService's short "Disconnecting… / Reconnecting…" one. */
    const val ACTION_NOTIF_ID = 3201

    fun allowPosting() { synchronized(postLock) { postSuppressed = false } }

    fun isPostingSuppressed(): Boolean = postSuppressed

    /** Posts/updates the ongoing connected notification. */
    fun showConnected(ctx: Context, kind: String, configName: String, host: String?, link: String? = null) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val n = buildConnected(ctx, kind, configName, host, link)
            synchronized(postLock) { if (NotifPostGatePure.mayPost(postSuppressed)) nm.notify(NOTIF_ID, n) }
        } catch (_: Throwable) {}
    }

    /** 1.46: the "connecting" notification for a WARP
     *  session whose real-traffic verify has not passed
     *  yet. The service is foreground (Android requires
     *  a notification), but it must NOT read as
     *  "connected": title is the config name, text is
     *  plainly "connecting". The activity flips it to
     *  the connected notification with WARP_VERIFIED. */
    fun buildConnecting(ctx: Context, kind: String, configName: String): Notification {
        ensureChannel(ctx)
        val label = kindLabel(ctx, kind)
        val title = configName.ifBlank { label }
        val text = AppLanguage.v2rayT(ctx, "در حال اتصال…", "Connecting…")
        val openApp = Intent(ctx, SimpleHomeActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openFlags = (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            PendingIntent.FLAG_IMMUTABLE else 0) or PendingIntent.FLAG_UPDATE_CURRENT
        val content = PendingIntent.getActivity(ctx, 0, openApp, openFlags)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(ctx, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(ctx)
        }
        return builder
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_stat_vpn)
            .setLargeIcon(notifLargeIcon(ctx))
            .setContentIntent(content)
            .setOngoing(true)
            .addAction(0, AppLanguage.v2rayT(ctx, "قطع", "Disconnect"),
                actionIntent(ctx, ACTION_DISCONNECT, 1))
            .build()
    }

    fun showConnecting(ctx: Context, kind: String, configName: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val n = buildConnecting(ctx, kind, configName)
            synchronized(postLock) { if (NotifPostGatePure.mayPost(postSuppressed)) nm.notify(NOTIF_ID, n) }
        } catch (_: Throwable) {}
    }

    /** Cancels the ongoing notification and leaves NO
     *  notification behind (see the class comment for
     *  the trade-off and the one-line alternative). */
    fun showDisconnected(ctx: Context) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            synchronized(postLock) {
                postSuppressed = true
                nm.cancel(NOTIF_ID)
            }
        } catch (_: Throwable) {}
    }

    /** v1.33: the connection is fully stopped — remove EVERY connection
     *  notification of the app, whichever process posted it: the WARP one
     *  (3001, main), the :psiphon one (3002 — same package, so the main
     *  process may cancel it; the system ignores the cancel only while it
     *  is still a live foreground-service notification) and a leftover
     *  action notification (3201). Logged. */
    fun removeAllAfterStop(ctx: Context, why: String) {
        try {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            synchronized(postLock) {
                postSuppressed = true
                for (id in NotifPostGatePure.idsToClearAfterStop()) try { nm.cancel(id) } catch (_: Throwable) {}
            }
            AppLog.append(ctx, "simple",
                "اعلان اتصال حذف شد ($why).",
                "Connection notification removed (ids ${NotifPostGatePure.idsToClearAfterStop().joinToString("/")}) — $why.")
        } catch (_: Throwable) {}
    }
}
