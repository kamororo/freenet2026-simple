package com.renamer

import android.content.Context
import org.json.JSONObject

/** v1.8 — the per-network gateway speed memory (item 1): every
 *  gateway the judge measures gets its speed recorded, per
 *  network, so the next rotation prefers previously-fast
 *  gateways instead of trying the clean list blind. The
 *  decisions (record / rank / prune / cap) live in
 *  [FreeportPure]; this object only serialises the map to
 *  SharedPreferences ("renamer_warp_speeds", JSON:
 *  {"<networkKey>": {"<ip>": [kbps, atMs]}}). Capped at 16
 *  gateways per network, 7-day TTL — the same bounds as the
 *  pure layer, so a stale install can never grow the store
 *  without bound. Also holds the live session's baseline
 *  speed (the judge's number, KB/s) that the SpeedGuard and
 *  the scout compare against — written at connect time,
 *  read by the service at WARP_VERIFIED. Best-effort; never
 *  throws. */
object WarpSpeedMemory {
    private const val PREFS = "renamer_warp_speeds"
    private const val KEY_STORE = "speed_store"
    private const val KEY_BASELINE = "session_baseline_kbps"
    private const val KEY_BASELINE_AT = "session_baseline_at_ms"

    private fun loadStore(ctx: Context): Map<String, Map<String, FreeportPure.SpeedSample>> {
        return try {
            val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_STORE, "{}") ?: "{}"
            val root = JSONObject(raw)
            val out = mutableMapOf<String, Map<String, FreeportPure.SpeedSample>>()
            val nets = root.keys()
            while (nets.hasNext()) {
                val net = nets.next()
                val obj = root.optJSONObject(net) ?: continue
                val ips = mutableMapOf<String, FreeportPure.SpeedSample>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val ip = keys.next()
                    val arr = obj.optJSONArray(ip) ?: continue
                    if (arr.length() < 2) continue
                    ips[ip] = FreeportPure.SpeedSample(arr.optDouble(0, -1.0), arr.optLong(1, 0L))
                }
                out[net] = ips
            }
            out
        } catch (_: Exception) { emptyMap() }
    }

    private fun saveStore(ctx: Context, store: Map<String, Map<String, FreeportPure.SpeedSample>>) {
        try {
            val root = JSONObject()
            for ((net, ips) in store) {
                val obj = JSONObject()
                for ((ip, s) in ips) {
                    obj.put(ip, org.json.JSONArray().apply {
                        put(s.kbps)
                        put(s.atMs)
                    })
                }
                root.put(net, obj)
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_STORE, root.toString()).apply()
        } catch (_: Exception) {}
    }

    /** Record one measured gateway speed for the current network. */
    fun record(ctx: Context, ip: String, kbps: Double) {
        try {
            val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "" }
            val next = FreeportPure.recordSpeed(viewFor(loadStore(ctx), key), key, ip, kbps,
                System.currentTimeMillis())
            saveStore(ctx, next)
        } catch (_: Exception) {}
    }

    /** v1.33: a fine key with no samples reads its coarse class's v1.31
     *  samples (the first record copies them into the fine key). */
    private fun viewFor(store: Map<String, Map<String, FreeportPure.SpeedSample>>, key: String):
        Map<String, Map<String, FreeportPure.SpeedSample>> {
        if (NetKeyMigratePure.source(store, key) != "coarse") return store
        val c = NetKeyMigratePure.resolve(store, key) ?: return store
        return store + (key to c)
    }

    /** Rotation order for the current network: previously-fast
     *  gateways first, then unmeasured clean-list gateways,
     *  never a tried IP. */
    fun ranked(ctx: Context, cleanList: List<String>, tried: Set<String>): List<String> {
        return try {
            val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "" }
            FreeportPure.rankedGateways(viewFor(loadStore(ctx), key), key, cleanList, tried,
                System.currentTimeMillis())
        } catch (_: Exception) {
            cleanList.filter { it.trim().isNotEmpty() && it !in tried }
        }
    }

    /** v1.17 item 6(a) — the RECORDED speed (KB/s) for one
     *  gateway on the current network, -1 when unmeasured or
     *  expired. Only for the scan's log line (the pick itself
     *  comes from [ranked]); the live speed judge after connect
     *  is what measures throughput for real.
     *  v1.19 (audit BUG-39): the KDoc already promised a TTL —
     *  now it is enforced: a sample older than
     *  [FreeportPure.SPEED_MEMORY_TTL_MS] (7 days) returns -1.
     *  The ranked() path already applied the TTL; speedFor did not. */
    fun speedFor(ctx: Context, ip: String): Double {
        return try {
            val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "" }
            val sample = NetKeyMigratePure.resolve(loadStore(ctx), key)?.get(ip.trim()) ?: return -1.0
            if (sample.atMs <= 0L) return -1.0
            val ageMs = System.currentTimeMillis() - sample.atMs
            if (ageMs < 0L || ageMs > FreeportPure.SPEED_MEMORY_TTL_MS) -1.0 else sample.kbps
        } catch (_: Exception) { -1.0 }
    }

    /** The live session's baseline speed (KB/s, -1 when the
     *  judge never measured one — e.g. the judge was skipped
     *  because the verify ate the budget). */
    fun saveSessionBaseline(ctx: Context, kbps: Double) {
        try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_BASELINE, kbps.toString())
                .putLong(KEY_BASELINE_AT, System.currentTimeMillis()).apply()
        } catch (_: Exception) {}
    }

    fun loadSessionBaseline(ctx: Context): Double {
        return try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_BASELINE, null)?.toDoubleOrNull() ?: -1.0
        } catch (_: Exception) { -1.0 }
    }

    /** v1.19 (audit BUG-11/12): when the session baseline was
     *  saved — the guard/scout accept only a baseline saved
     *  for THIS session, never a previous session's frozen
     *  value read instantly at guard start. */
    fun loadSessionBaselineAt(ctx: Context): Long {
        return try {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_BASELINE_AT, 0L)
        } catch (_: Exception) { 0L }
    }

    // ---------- v1.20 (item 5): persistent TLS refusals ----------
    //
    // A gateway that refuses the TLS handshake (204.2 in the
    // 4t4i log — «TLS certificate unknown» on every attempt)
    // is recorded here, per network, so it stays excluded
    // from rotation candidates across connects (the
    // in-connect refusedMasque set is cleared at every
    // connect start). Decisions live in [WarpTlsRefusalPure];
    // this object only serialises the map to the same prefs
    // file (KEY_TLS_REFUSALS, JSON: {"<networkKey>":
    // {"<ip>": [tsMs, tsMs]}}). Best-effort; never throws.
    private const val KEY_TLS_REFUSALS = "tls_refusals"

    private fun loadTlsRefusals(ctx: Context): Map<String, Map<String, List<Long>>> {
        return try {
            val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_TLS_REFUSALS, "{}") ?: "{}"
            val root = JSONObject(raw)
            val out = mutableMapOf<String, Map<String, List<Long>>>()
            val nets = root.keys()
            while (nets.hasNext()) {
                val net = nets.next()
                val obj = root.optJSONObject(net) ?: continue
                val ips = mutableMapOf<String, List<Long>>()
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val ip = keys.next()
                    val arr = obj.optJSONArray(ip) ?: continue
                    val stamps = mutableListOf<Long>()
                    for (i in 0 until arr.length()) stamps += arr.optLong(i, 0L)
                    ips[ip] = stamps.filter { it > 0L }
                }
                out[net] = ips
            }
            out
        } catch (_: Exception) { emptyMap() }
    }

    private fun saveTlsRefusals(ctx: Context, refusals: Map<String, Map<String, List<Long>>>) {
        try {
            val root = JSONObject()
            for ((net, ips) in refusals) {
                val obj = JSONObject()
                for ((ip, stamps) in ips) {
                    obj.put(ip, org.json.JSONArray().apply {
                        for (ts in stamps) put(ts)
                    })
                }
                root.put(net, obj)
            }
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_TLS_REFUSALS, root.toString()).apply()
        } catch (_: Exception) {}
    }

    /** Record one TLS refusal for [ip] on the current
     *  network (call site: AetherBridge, next to the
     *  in-connect refusedMasque recording). */
    fun recordTlsRefusal(ctx: Context, ip: String) {
        try {
            val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "" }
            val now = System.currentTimeMillis()
            val perNet = loadTlsRefusals(ctx).toMutableMap()
            val next = WarpTlsRefusalPure.record(perNet[key] ?: emptyMap(), ip, now)
            perNet[key] = WarpTlsRefusalPure.prune(next, now)
            saveTlsRefusals(ctx, perNet)
        } catch (_: Exception) {}
    }

    /** The gateways excluded from rotation candidates RIGHT
     *  NOW on the current network (repeated TLS failures
     *  inside 24 h). */
    fun tlsRefusedIps(ctx: Context): Set<String> {
        return try {
            val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "" }
            val perNet = loadTlsRefusals(ctx)
            WarpTlsRefusalPure.excludedIps(perNet[key] ?: emptyMap(), System.currentTimeMillis())
        } catch (_: Exception) { emptySet() }
    }
}
