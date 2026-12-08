package com.renamer

import android.content.Context

/**
 * v1.14 PSIPHON — SharedPreferences wrapper over [PsiphonOptionsPure].
 *
 * Store: "renamer_simple" (this app's store, same as every other pref).
 * Every option in the v1.14 set (PsiphonOptionsPure.optionTable,
 * partitioned by PsiphonMethodsPure.optionsForMethod) has a
 * getter/setter here; the settings page reads/writes through
 * this object only, so the pref keys live in exactly one place.
 *
 * DELETED with the v1.9 ladder (see PsiphonOptionsPure): the old
 * method pin, the chain toggle (every run is chained now), the
 * protocol spinner, the proxy server X, the aggressive toggle,
 * the remembered winning rung. Old stored values linger
 * harmlessly and are never read again.
 */
object PsiphonOptions {

    private fun prefs(ctx: Context) =
        ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)

    // ---------- v1.14 method / CDN provider ----------
    /** The Psiphon method: "auto" (v1.15, first menu option) / "direct" (default) / "cdn" / "conduit".
     *  v1.15: the pick is sanitised with sanitizeMethodOrAuto so "auto" survives as a stored
     *  pick; sanitizeMethod (concrete methods only) would silently rewrite it to "direct". */
    fun psiphonMethod(ctx: Context): String =
        PsiphonMethodsPure.sanitizeMethodOrAuto(
            prefs(ctx).getString(PsiphonOptionsPure.PREF_METHOD_V14, PsiphonOptionsPure.DEFAULT_METHOD_V14) ?: "",
        )
    fun setPsiphonMethod(ctx: Context, v: String) =
        prefs(ctx).edit().putString(
            PsiphonOptionsPure.PREF_METHOD_V14, PsiphonMethodsPure.sanitizeMethodOrAuto(v),
        ).apply()

    /** The CDN provider (method "cdn" only): "auto" (default) / "akamai" / "fastly" / "bunny". */
    fun cdnProvider(ctx: Context): String =
        PsiphonMethodsPure.sanitizeCdnProvider(
            prefs(ctx).getString(PsiphonOptionsPure.PREF_CDN_PROVIDER, PsiphonOptionsPure.DEFAULT_CDN_PROVIDER) ?: "",
        )
    fun setCdnProvider(ctx: Context, v: String) =
        prefs(ctx).edit().putString(
            PsiphonOptionsPure.PREF_CDN_PROVIDER, PsiphonMethodsPure.sanitizeCdnProvider(v),
        ).apply()

    // v1.19 (audit BUG-44): cdnProviderAutoPick deleted — dead option.

    // ---------- mode / exit ----------
    fun egressRegion(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_EGRESS_REGION, PsiphonOptionsPure.DEFAULT_EGRESS_REGION) ?: "auto"
    fun setEgressRegion(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_EGRESS_REGION, v).apply()

    // ---------- ports / LAN ----------
    fun localPort(ctx: Context): Int =
        prefs(ctx).getInt(PsiphonOptionsPure.PREF_LOCAL_PORT, PsiphonConfigPure.DEFAULT_LOCAL_PORT)
    fun setLocalPort(ctx: Context, v: Int) =
        prefs(ctx).edit().putInt(PsiphonOptionsPure.PREF_LOCAL_PORT, v).apply()

    /** v1.19 (audit BUG-43): the HTTP port is DERIVED from the
     *  SOCKS port (local + 2) unless the user explicitly set
     *  one — the old code stored the derived value once, so
     *  changing the SOCKS port left a stale HTTP port behind,
     *  and no build-time validation existed. */
    fun httpPort(ctx: Context): Int {
        val explicit = try {
            prefs(ctx).getBoolean(PsiphonOptionsPure.PREF_HTTP_PORT_EXPLICIT, false)
        } catch (_: Exception) { false }
        return if (explicit) {
            prefs(ctx).getInt(PsiphonOptionsPure.PREF_HTTP_PORT, localPort(ctx) + PsiphonConfigPure.HTTP_PROXY_PORT_OFFSET)
        } else {
            localPort(ctx) + PsiphonConfigPure.HTTP_PROXY_PORT_OFFSET
        }
    }
    fun setHttpPort(ctx: Context, v: Int) =
        prefs(ctx).edit()
            .putInt(PsiphonOptionsPure.PREF_HTTP_PORT, v)
            .putBoolean(PsiphonOptionsPure.PREF_HTTP_PORT_EXPLICIT, true)
            .apply()

    fun lanSharing(ctx: Context): Boolean =
        prefs(ctx).getBoolean(PsiphonOptionsPure.PREF_LAN_SHARING, false)
    fun setLanSharing(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean(PsiphonOptionsPure.PREF_LAN_SHARING, v).apply()

    // ---------- Conduit pairing link ----------
    fun pairingLink(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_PAIRING_LINK, "") ?: ""
    fun setPairingLink(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_PAIRING_LINK, v).apply()

    // ---------- clean IPs ----------
    fun cleanIps(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_CLEAN_IPS, "") ?: ""
    fun setCleanIps(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_CLEAN_IPS, v).apply()
    fun cleanIpMax(ctx: Context): Int =
        prefs(ctx).getInt(PsiphonOptionsPure.PREF_CLEAN_IP_MAX, PsiphonOptionsPure.DEFAULT_CLEAN_IP_MAX)
    fun setCleanIpMax(ctx: Context, v: Int) =
        prefs(ctx).edit().putInt(PsiphonOptionsPure.PREF_CLEAN_IP_MAX, v).apply()

    // v1.19 (audit BUG-56): cleanIpProviders deleted — zero callers.

    // ---------- CDN fronting / SNI ----------
    /** The merged/auto CDN edge-IP store (one per line). */
    fun cdnEdgeIps(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_CDN_EDGE_IPS, "") ?: ""
    fun setCdnEdgeIps(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_CDN_EDGE_IPS, v).apply()

    /** The per-provider edge-IP store (pref key per provider). */
    private fun cdnEdgePrefKey(provider: String): String = when (provider) {
        PsiphonMethodsPure.CDN_AKAMAI -> PsiphonOptionsPure.PREF_CDN_EDGE_AKAMAI
        PsiphonMethodsPure.CDN_FASTLY -> PsiphonOptionsPure.PREF_CDN_EDGE_FASTLY
        PsiphonMethodsPure.CDN_BUNNY -> PsiphonOptionsPure.PREF_CDN_EDGE_BUNNY
        else -> PsiphonOptionsPure.PREF_CDN_EDGE_IPS
    }

    fun cdnEdgeIpsForProvider(ctx: Context, provider: String): String =
        prefs(ctx).getString(cdnEdgePrefKey(provider), "") ?: ""
    fun setCdnEdgeIpsForProvider(ctx: Context, provider: String, v: String) =
        prefs(ctx).edit().putString(cdnEdgePrefKey(provider), v).apply()

    /**
     * The edge IPs the config build uses for [provider]: the
     * provider's own list when the provider is picked (falling
     * back to the shared list filtered to that provider's ranges
     * when the provider list is still empty — old stored values
     * keep working); the shared merged list for "auto" and for
     * v1.16's "cdnedge" (the merged list IS the cdnedge path).
     */
    fun cdnEdgeIpsFor(ctx: Context, provider: String): List<String> {
        val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        if (p == PsiphonMethodsPure.CDN_AUTO || p == PsiphonMethodsPure.CDN_EDGE) {
            return PsiphonOptionsPure.parseCdnEdgeIps(cdnEdgeIps(ctx))
        }
        val own = PsiphonOptionsPure.parseCdnEdgeIps(cdnEdgeIpsForProvider(ctx, p))
        if (own.isNotEmpty()) return own
        return PsiphonOptionsPure.parseCdnEdgeIps(cdnEdgeIps(ctx))
            .filter { CdnPools.detect(it.trim()) == p }
    }

    fun akamaiSni(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_AKAMAI_SNI, "") ?: ""
    fun setAkamaiSni(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_AKAMAI_SNI, v).apply()
    fun fastlySni(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_FASTLY_SNI, "") ?: ""
    fun setFastlySni(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_FASTLY_SNI, v).apply()
    fun bunnySni(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_BUNNY_SNI, "") ?: ""
    fun setBunnySni(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_BUNNY_SNI, v).apply()
    fun meekSni(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_MEEK_SNI, PsiphonOptionsPure.DEFAULT_MEEK_SNI) ?: PsiphonOptionsPure.DEFAULT_MEEK_SNI
    fun setMeekSni(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_MEEK_SNI, v).apply()

    // ---------- v1.44 (bug 4): SNI provenance ----------
    /** Who wrote this provider's stored SNI ("user" / "auto" /
     *  "" = written before v1.44, unknown). Provider: "akamai" /
     *  "fastly" / "bunny" / anything else = meek. */
    fun sniSource(ctx: Context, provider: String): String =
        prefs(ctx).getString(PsiphonOptionsPure.sniSourcePrefKey(provider), "") ?: ""

    /** Write an SNI from the AUTO SCAN — never overwrites a
     *  user-entered value (returns false, value untouched, and
     *  logs nothing here; the caller logs the skip). Writes the
     *  value + marks it app-added. Provider as in [sniSource]. */
    fun setSniFromScan(ctx: Context, provider: String, v: String): Boolean {
        if (!SniProvenancePure.mayScanOverwrite(sniSource(ctx, provider))) return false
        prefs(ctx).edit()
            .putString(PsiphonOptionsPure.sniPrefKey(provider), v)
            .putString(PsiphonOptionsPure.sniSourcePrefKey(provider), SniProvenancePure.AUTO)
            .apply()
        return true
    }

    /** Write an SNI the USER typed in the CDN editor — always
     *  overwrites (it is his value) and marks it user-entered,
     *  so no later scan replaces it. Provider as in [sniSource]. */
    fun setSniFromUser(ctx: Context, provider: String, v: String) {
        prefs(ctx).edit()
            .putString(PsiphonOptionsPure.sniPrefKey(provider), v)
            .putString(PsiphonOptionsPure.sniSourcePrefKey(provider), SniProvenancePure.USER)
            .apply()
    }

    /** Clear a provider's SNI provenance (the value itself is
     *  untouched). Called ONLY from the v1.39 user-values
     *  dialog's Confirm branch — the user consented to the
     *  auto-scan replacing his values, so the scan may write
     *  this SNI again. Never called by the scan itself. */
    fun clearSniSource(ctx: Context, provider: String) {
        prefs(ctx).edit().remove(PsiphonOptionsPure.sniSourcePrefKey(provider)).apply()
    }

    // ---------- v1.44 (bug 8): remote-list refresh resume ----------
    /** The URL index the next remote-list refresh resumes at
     *  (0 = from the top). Same prefs file, new key. */
    fun remoteListResumeIndex(ctx: Context): Int =
        prefs(ctx).getInt("psiphon_remote_list_resume_v144", 0)
    fun setRemoteListResumeIndex(ctx: Context, i: Int) =
        prefs(ctx).edit().putInt("psiphon_remote_list_resume_v144", i).apply()
    // v1.40 (#2b): the user SNI for one provider — the
    // per-provider SNI the user typed in the CDN editor
    // (akamai / fastly / bunny only; auto / edge have no
    // per-provider SNI). The SNI pin for a dial reads it
    // through here, never through meekSni (the generic
    // meek SNI is a different value).
    fun userSniForProvider(ctx: Context, provider: String): String = when (provider.trim().lowercase()) {
        PsiphonMethodsPure.CDN_AKAMAI -> akamaiSni(ctx)
        PsiphonMethodsPure.CDN_FASTLY -> fastlySni(ctx)
        PsiphonMethodsPure.CDN_BUNNY -> bunnySni(ctx)
        else -> ""
    }

    // ---------- v1.39 (H): the user-entered edge IPs per provider ----------
    /** The user-entered IPs for [provider] (raw stored text, one per
     *  line). Written ONLY by the editor / the J-dialog confirm
     *  branch — the scan never touches these keys. */
    fun userEdgeIpsForProvider(ctx: Context, provider: String): String =
        prefs(ctx).getString(PsiphonOptionsPure.userEdgePrefKey(provider), "") ?: ""
    fun setUserEdgeIpsForProvider(ctx: Context, provider: String, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.userEdgePrefKey(provider), v).apply()

    /** The user-entered IPs for [provider] as a list (empty when
     *  the user entered nothing — behaviour is exactly the defaults). */
    fun userEdgeIpsFor(ctx: Context, provider: String): List<String> =
        PsiphonOptionsPure.parseCdnEdgeIps(userEdgeIpsForProvider(ctx, provider))

    /** True when the user entered ANY edge IP for [provider]. */
    fun hasUserEdgeIps(ctx: Context, provider: String): Boolean =
        userEdgeIpsFor(ctx, provider).isNotEmpty()

    // ---------- v1.39 (A #6): CDN protocol toggles ----------
    /** The CDN protocols the user left enabled (default: all three). */
    fun cdnProtocols(ctx: Context): List<String> =
        CdnProtocolPure.parse(prefs(ctx).getString(PsiphonOptionsPure.PREF_CDN_PROTOCOLS, "") ?: "")
    fun setCdnProtocols(ctx: Context, v: List<String>) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_CDN_PROTOCOLS, CdnProtocolPure.encode(v)).apply()

    // ---------- v1.39 (A #13): TLS profile ----------
    /** The TLS profile pick: "auto" (default — the library picks one
     *  at random) or a named profile from SniPinPure.SUPPORTED_TLS_PROFILES. */
    fun tlsProfile(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_TLS_PROFILE, PsiphonOptionsPure.DEFAULT_TLS_PROFILE)
            ?: PsiphonOptionsPure.DEFAULT_TLS_PROFILE
    fun setTlsProfile(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_TLS_PROFILE, v.trim().ifBlank { PsiphonOptionsPure.DEFAULT_TLS_PROFILE }).apply()

    // ---------- v1.23: verified (ip, SNI) pairs ----------
    /** The TLS-verified (ip, SNI) pairs ("ip|sni" one per line)
     *  — the preresolved map's ONLY input for the CDN dial. */
    fun verifiedSniPairs(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_VERIFIED_SNI_PAIRS, "") ?: ""
    fun setVerifiedSniPairs(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_VERIFIED_SNI_PAIRS, v).apply()

    // ---------- v1.27 (item 4): measured pair latencies + last-good pair ----------
    /** "ip|sni|ms|atMs" per line ([CdnFastPathPure.encodeLatencies]) —
     *  the TLS latency each verified pair measured; the dial ranks
     *  its preresolved map by it. Main process only. */
    fun pairLatencies(ctx: Context): String =
        prefs(ctx).getString("psiphon_pair_latency_v127", "") ?: ""
    fun setPairLatencies(ctx: Context, v: String) =
        prefs(ctx).edit().putString("psiphon_pair_latency_v127", v).apply()
    /** The (IP, SNI) pair that last carried a traffic-verified
     *  fronted tunnel ([CdnFastPathPure.encodeLastGood]); the next
     *  dial ranks it first. Main process only. */
    // v1.43 (S8): the last-good pair is PER NETWORK KEY — a winner on
    // one network (Wi-Fi) never leads the dial on another (a SIM).
    // The v1.27 global key is still written (older readers), but the
    // dial reads only the current network's entry.
    // v1.44 (bug 6): the winner is PER NETWORK AND PER PROVIDER —
    // one slot per (network, provider) in
    // "psiphon_last_good_by_net_provider_v144", keyed by
    // WinnerLockPure.slotKey(netKey, providerId). A Bunny win no
    // longer clobbers a Fastly win. The v1.43 single-slot map is
    // read as a legacy fallback (migrated into the v144 slot when
    // its stored provider matches) and then left alone.
    fun lastGoodPair(ctx: Context, provider: String): String {
        val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
        val providerId = PsiphonConfigPure.frontingProviderIdFor(provider) ?: provider.trim().lowercase()
        val map = LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_good_by_net_provider_v144", ""))
        val slot = LastGoodByNetPure.forKey(map, WinnerLockPure.slotKey(key, providerId))
        if (slot.isNotBlank()) return slot
        // Legacy v1.43 single slot: migrate it when its stored
        // provider matches this provider (or it has none).
        val legacy = LastGoodByNetPure.forKey(
            LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_good_by_net_v143", "")), key)
        if (legacy.isBlank()) return ""
        return try {
            val parsed = CdnFastPathPure.parseLastGood(legacy)
            if (parsed == null || parsed.providerId.isBlank() ||
                parsed.providerId == providerId || parsed.providerId.equals(provider, ignoreCase = true)) {
                try {
                    val migrated = LastGoodByNetPure.put(map, WinnerLockPure.slotKey(key, providerId), legacy)
                    prefs(ctx).edit().putString("psiphon_last_good_by_net_provider_v144", LastGoodByNetPure.encode(migrated)).apply()
                } catch (_: Exception) {}
                legacy
            } else ""
        } catch (_: Exception) { "" }
    }
    fun setLastGoodPair(ctx: Context, v: String, provider: String) {
        val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
        val providerId = PsiphonConfigPure.frontingProviderIdFor(provider) ?: provider.trim().lowercase()
        val map = LastGoodByNetPure.put(
            LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_good_by_net_provider_v144", "")),
            WinnerLockPure.slotKey(key, providerId), v)
        prefs(ctx).edit()
            .putString("psiphon_last_good_pair_v127", v)
            .putString("psiphon_last_good_by_net_provider_v144", LastGoodByNetPure.encode(map))
            .apply()
    }

    /** All usable winners on THIS network, providerId -> encoded
     *  LastGood (v1.44 slots; the v1.43 legacy slot is included
     *  under its stored provider when no v144 slot has it). */
    fun lastGoodWinners(ctx: Context): Map<String, String> {
        val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
        val out = WinnerLockPure.winnersForNet(
            LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_good_by_net_provider_v144", "")), key).toMutableMap()
        val legacy = LastGoodByNetPure.forKey(
            LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_good_by_net_v143", "")), key)
        if (legacy.isNotBlank()) {
            try {
                val parsed = CdnFastPathPure.parseLastGood(legacy)
                if (parsed != null && parsed.providerId.isNotBlank() && !out.containsKey(parsed.providerId)) {
                    out[parsed.providerId] = legacy
                }
            } catch (_: Exception) {}
        }
        return out
    }

    /** v1.44 (Feature 4, winner lock): drop THIS network's
     *  winner for THIS provider (it just failed, so the retry
     *  re-scans). Other providers' winners are untouched.
     *  The legacy v127 key is cleared only when it holds
     *  the same value — another network's winner must
     *  never be touched. User edge-IP/SNI prefs are never
     *  written here. */
    fun clearLastGoodPair(ctx: Context, provider: String) {
        val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
        val providerId = PsiphonConfigPure.frontingProviderIdFor(provider) ?: provider.trim().lowercase()
        val (map, removed) = LastGoodByNetPure.remove(
            LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_good_by_net_provider_v144", "")),
            WinnerLockPure.slotKey(key, providerId))
        val edit = prefs(ctx).edit().putString("psiphon_last_good_by_net_provider_v144", LastGoodByNetPure.encode(map))
        // The v1.43 single slot: remove it only when its stored
        // provider matches this provider (another provider's
        // legacy winner must survive for its own migration).
        val legacyMap = LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_good_by_net_v143", ""))
        val legacy = LastGoodByNetPure.forKey(legacyMap, key)
        if (legacy.isNotBlank()) {
            val legacyProvider = try { CdnFastPathPure.parseLastGood(legacy)?.providerId.orEmpty() } catch (_: Exception) { "" }
            if (legacyProvider.isBlank() || legacyProvider == providerId || legacyProvider.equals(provider, ignoreCase = true)) {
                val (m2, _) = LastGoodByNetPure.remove(legacyMap, key)
                edit.putString("psiphon_last_good_by_net_v143", LastGoodByNetPure.encode(m2))
            }
        }
        if (removed.isNotEmpty() && prefs(ctx).getString("psiphon_last_good_pair_v127", "") == removed) {
            edit.remove("psiphon_last_good_pair_v127")
        }
        edit.apply()
    }

    // ---------- v1.45 (Fix 1): the winner's ENTRY ----------
    // The winner slot (above) holds only the (IP, SNI) pair — a
    // direct dial needs the entry hex too, so the library can be
    // handed exactly ONE candidate. Same per-(network, provider)
    // slots (WinnerLockPure.slotKey), same LastGoodByNetPure codec,
    // new prefs key "psiphon_last_entry_by_net_provider_v145".
    // The entry is saved next to the winner (same guard) and
    // cleared with it on failure; it is never a user value and
    // never overwrites one. A stale entry (dropped by a refreshed
    // server list) simply fails the in-candidates check and the
    // dial falls back to the v1.44 lead path.
    fun winnerEntry(ctx: Context, provider: String): String {
        val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
        val providerId = PsiphonConfigPure.frontingProviderIdFor(provider) ?: provider.trim().lowercase()
        return LastGoodByNetPure.forKey(
            LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_entry_by_net_provider_v145", "")),
            WinnerLockPure.slotKey(key, providerId))
    }
    fun setWinnerEntry(ctx: Context, entryHex: String, provider: String) {
        val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
        val providerId = PsiphonConfigPure.frontingProviderIdFor(provider) ?: provider.trim().lowercase()
        val map = LastGoodByNetPure.put(
            LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_entry_by_net_provider_v145", "")),
            WinnerLockPure.slotKey(key, providerId), entryHex)
        prefs(ctx).edit().putString("psiphon_last_entry_by_net_provider_v145", LastGoodByNetPure.encode(map)).apply()
    }
    fun clearWinnerEntry(ctx: Context, provider: String) {
        val key = try { NetworkProfile.currentKey(ctx) } catch (_: Exception) { "unknown" }
        val providerId = PsiphonConfigPure.frontingProviderIdFor(provider) ?: provider.trim().lowercase()
        val (map, _) = LastGoodByNetPure.remove(
            LastGoodByNetPure.decode(prefs(ctx).getString("psiphon_last_entry_by_net_provider_v145", "")),
            WinnerLockPure.slotKey(key, providerId))
        prefs(ctx).edit().putString("psiphon_last_entry_by_net_provider_v145", LastGoodByNetPure.encode(map)).apply()
    }

    // ---------- v1.35 (item A): live-DNS anycast IPs ----------
    /** The IPs the dial SNIs resolved to at connect time and that
     *  passed the TLS check ([DialDiversityPure.encodeLiveDnsIps],
     *  comma-separated) — the dial's pair pick always includes
     *  pairs on these IPs (the CDN's own current anycast answers,
     *  filed alongside the scanned pairs). Main process only. */
    fun liveDnsIps(ctx: Context): String =
        prefs(ctx).getString("psiphon_live_dns_ips_v135", "") ?: ""
    fun setLiveDnsIps(ctx: Context, v: String) =
        prefs(ctx).edit().putString("psiphon_live_dns_ips_v135", v).apply()

    // ---------- UAC toggles ----------
    fun optimizedMode(ctx: Context): Boolean =
        prefs(ctx).getBoolean(PsiphonOptionsPure.PREF_OPTIMIZED_MODE, false)
    fun setOptimizedMode(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean(PsiphonOptionsPure.PREF_OPTIMIZED_MODE, v).apply()
    fun splitTunnelIr(ctx: Context): Boolean =
        prefs(ctx).getBoolean(PsiphonOptionsPure.PREF_SPLIT_TUNNEL_IR, false)
    fun setSplitTunnelIr(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean(PsiphonOptionsPure.PREF_SPLIT_TUNNEL_IR, v).apply()

    // ---------- v1.11 auto-scanner ----------
    /** The Psiphon settings page already ran its one automatic scan. */
    fun autoScanned(ctx: Context): Boolean =
        prefs(ctx).getBoolean(PsiphonOptionsPure.PREF_AUTO_SCANNED, false)
    fun setAutoScanned(ctx: Context, v: Boolean) =
        prefs(ctx).edit().putBoolean(PsiphonOptionsPure.PREF_AUTO_SCANNED, v).apply()

    // ---------- remembered state ----------
    fun lastExitRegion(ctx: Context): String =
        prefs(ctx).getString(PsiphonOptionsPure.PREF_LAST_EXIT_REGION, "") ?: ""
    fun setLastExitRegion(ctx: Context, v: String) =
        prefs(ctx).edit().putString(PsiphonOptionsPure.PREF_LAST_EXIT_REGION, v).apply()
    fun liveRegions(ctx: Context): Set<String> =
        prefs(ctx).getStringSet(PsiphonOptionsPure.PREF_LIVE_REGIONS, emptySet()) ?: emptySet()
    fun setLiveRegions(ctx: Context, v: Set<String>) =
        prefs(ctx).edit().putStringSet(PsiphonOptionsPure.PREF_LIVE_REGIONS, v).apply()
}
