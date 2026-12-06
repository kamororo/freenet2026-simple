package com.renamer

/**
 * FreeNet2026(simple) v1.28 — the pure (JVM-tested) decisions behind
 * the v1.28 requests. No Android here; the wiring lives in
 * AppUpdater / AppUpdateService / PsiphonConnect /
 * SimpleHomeActivity / PsiphonVpnService / VpnActionService and is
 * pinned by anchors in TestV128Model.
 */

/** Items 1+2: the update dialog / download notification decisions. */
object UpdateDialogPure {
    /** The progress dialog is NEVER dismissable by back / outside tap
     *  (item 1) — only its own buttons close it. */
    const val DIALOG_CANCELABLE = false

    enum class Btn { CANCEL_DOWNLOAD, CLOSE, INSTALL, RETRY }

    /** Which of the dialog's own buttons show in a phase: while
     *  DOWNLOADING only «لغو دانلود» (an explicit cancel keeps the
     *  old version); DONE → install + close; FAILED → retry + close;
     *  IDLE → close. */
    fun buttons(phase: String): Set<Btn> = when (phase) {
        "DOWNLOADING" -> setOf(Btn.CANCEL_DOWNLOAD)
        "DONE" -> setOf(Btn.INSTALL, Btn.CLOSE)
        "FAILED" -> setOf(Btn.RETRY, Btn.CLOSE)
        else -> setOf(Btn.CLOSE)
    }

    /** Item 2: on return to the app the dialog re-attaches while a
     *  download is running (or just finished and was never seen). */
    fun shouldReattach(phase: String, dialogShowing: Boolean, userClosed: Boolean): Boolean =
        !dialogShowing && (phase == "DOWNLOADING" || (phase == "DONE" && !userClosed))

    /** The download notification's text (item 2). */
    fun notifText(percent: Int, doneBytes: Long, totalBytes: Long, fa: Boolean): String {
        fun mb(b: Long) = String.format(java.util.Locale.US, "%.1f", b / (1024.0 * 1024.0))
        val sizes = if (totalBytes > 0) "${mb(doneBytes)} / ${mb(totalBytes)} MB" else "${mb(doneBytes)} MB"
        return if (fa) "$percent٪ — $sizes" else "$percent% — $sizes"
    }

    /** Throttle for notification updates (the platform rate-limits
     *  notify() — at most ~5/s). */
    const val NOTIF_MIN_INTERVAL_MS = 700L
    fun notifDue(lastMs: Long, nowMs: Long, percentChanged: Boolean): Boolean =
        percentChanged && nowMs - lastMs >= NOTIF_MIN_INTERVAL_MS
}

/** Item 3: signing-certificate compare before the installer. */
object UpdateSignPure {
    enum class Verdict { MATCH, MISMATCH, UNKNOWN }

    /** [archive] = SHA-256 hex of the downloaded APK's signer
     *  certificate(s); [installed] = the installed app's signers
     *  PLUS its rotation history. Any overlap = MATCH (Android
     *  accepts an update signed by a cert in the lineage). Empty on
     *  either side = UNKNOWN (never block on a read failure — the
     *  installer stays the judge). */
    fun verdict(archive: Collection<String>, installed: Collection<String>): Verdict {
        val a = archive.map { norm(it) }.filter { it.isNotEmpty() }.toSet()
        val i = installed.map { norm(it) }.filter { it.isNotEmpty() }.toSet()
        if (a.isEmpty() || i.isEmpty()) return Verdict.UNKNOWN
        return if (a.any { it in i }) Verdict.MATCH else Verdict.MISMATCH
    }

    fun norm(hex: String): String = hex.trim().lowercase().replace(":", "").replace(" ", "")

    fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** The error code AppUpdater publishes on a mismatch (the UI
     *  shows [MISMATCH_FA] for it). */
    const val ERROR_SIGNATURE_MISMATCH = "signature_mismatch"
    const val MISMATCH_FA = "نسخه نصب‌شده با کلید دیگری امضا شده؛ یک بار حذف و نصب کنید"
    const val MISMATCH_EN = "The installed version is signed with a different key; uninstall it once, then install"

    fun shortCert(hex: String): String = norm(hex).take(8)
}

/** Item 4: the public Downloads copy. */
object PublicDownloadPure {
    /** MediaStore RELATIVE_PATH (API 29+). */
    const val RELATIVE_PATH = "Download/"
    const val MIME = "application/vnd.android.package-archive"
    fun displayName(version: String): String = UpdateCheckPure.apkFileName(version)
    /** The user-visible location string. */
    fun visiblePath(version: String): String = "Download/" + displayName(version)
    /** Use MediaStore.Downloads (no storage permission) from API 29. */
    fun useMediaStore(sdk: Int): Boolean = sdk >= 29
}

/** Items 6, 11, 13: one internal retry inside one tap. */
object ConnectRetryPure {
    /** The first attempt's wait when a retry may follow: a healthy
     *  dial connects in 5–15 s (logs NQ67 / biRp: 8.6 s, 13.8 s). */
    const val FIRST_ATTEMPT_MS = 28_000L
    /** Below this much time left, no retry is started. */
    const val MIN_RETRY_MS = 15_000L
    /** The one-tap budget is raised to this when the caller gave
     *  >= 60 s, so the retry has room. */
    const val RETRY_TOTAL_BUDGET_MS = 80_000L

    fun overallBudget(callerMs: Long): Long =
        if (callerMs >= 60_000L) maxOf(callerMs, RETRY_TOTAL_BUDGET_MS) else callerMs

    fun firstAttemptBudget(overallMs: Long): Long = minOf(overallMs, FIRST_ATTEMPT_MS)

    /** The retry wrapper applies only to a full one-tap budget (the
     *  home / notification connect, 60 s). A short slice (the auto
     *  race's per-engine probe) keeps its single full attempt. */
    fun retryAllowed(callerMs: Long): Boolean = callerMs >= 60_000L

    /** Retry once only when the first attempt really dialled (a
     *  fail-fast with nothing to dial is never retried), was not
     *  cancelled, and enough budget is left. */
    fun shouldRetry(reachedDial: Boolean, cancelled: Boolean, elapsedMs: Long, overallMs: Long): Boolean =
        reachedDial && !cancelled && overallMs - elapsedMs >= MIN_RETRY_MS

    /** Item 13 (live switch): a failed switch dial is tried once
     *  more for the SAME new exit before the old exit is restored. */
    const val SWITCH_ATTEMPTS = 2
    /** Per switch attempt wait. */
    const val SWITCH_ATTEMPT_MS = 30_000L
}

/** Item 8: the «لبهٔ CDN» pick dials ONLY edge fronts / edge IPs —
 *  never an Akamai / Fastly / Bunny-fronted entry, never an IP in
 *  those providers' ranges. */
object EdgeStrictPure {
    val MAJOR_FRONTING_IDS: Set<String> = setOf(
        ConnectTracePure.FRONTING_AKAMAI_ID,
        ConnectTracePure.FRONTING_FASTLY_ID,
        PsiphonAutoScannerPure.BUNNY_PROVIDER_ID,
    ).map { it.uppercase() }.toSet()

    val MAJOR_CDNS: Set<String> = setOf("akamai", "fastly", "bunny")

    fun isMajorFronting(id: String?): Boolean =
        id != null && id.trim().uppercase() in MAJOR_FRONTING_IDS

    /** The user's edge IPs minus every IP [detect] places in the
     *  Akamai / Fastly / Bunny ranges. */
    fun edgeOnlyIps(ips: Collection<String>, detect: (String) -> String?): List<String> =
        ips.map { it.trim() }.filter { it.isNotEmpty() }
            .filter { ip -> detect(ip.substringBefore('/'))?.lowercase() !in MAJOR_CDNS }

    /** The fronted entries an edge dial may use: no major-provider
     *  fronting ID. */
    fun edgeOnlyEntries(entries: List<String>): List<String> = entries.filter { line ->
        val json = PsiphonConfigPure.decodeServerEntry(line) ?: return@filter false
        !isMajorFronting(PsiphonConfigPure.frontingProviderIdOfEntryJson(json))
    }

    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")

    /** True when every meek fronting address of the entry is an IP
     *  literal (the dial needs no DNS — e.g. the Cloudflare-fronted
     *  entry 3DAEA135… lists 104.18.x / 200.102.x). */
    fun frontsAreIpLiterals(entryLine: String): Boolean {
        val json = PsiphonConfigPure.decodeServerEntry(entryLine) ?: return false
        val addrs = PsiphonConfigPure.meekFrontingAddressesOfEntryJson(json)
        return addrs.isNotEmpty() && addrs.all { IPV4.matches(it.trim()) || it.contains(':') }
    }

    /** The edge dial's entries: edge-only entries that EITHER have
     *  a key in the preresolved map (an edge IP covers them) OR
     *  front through IP literals only (no live DNS involved). The
     *  main process and :psiphon call this with the same inputs. */
    fun edgeDialEntries(candidates: List<String>, mapKeys: Set<String>): List<String> {
        val keys = mapKeys.map { it.uppercase() }.toSet()
        return edgeOnlyEntries(candidates).filter { line ->
            val json = PsiphonConfigPure.decodeServerEntry(line) ?: return@filter false
            val id = PsiphonConfigPure.frontingProviderIdOfEntryJson(json)?.uppercase()
            (id != null && id in keys) || frontsAreIpLiterals(line)
        }
    }

    /** Is the connected session an edge connection? (part 3 of the
     *  status is "CDN edge IP" for a non-major fronting ID). */
    fun isEdgeConnection(statusPart3: String): Boolean = statusPart3.trim() == "CDN edge IP"
}

/** Item 10: the auto ladder remembers its last winning tier and
 *  dials it first next time. */
object AutoTierMemoryPure {
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    fun encode(tier: String, atMs: Long): String = "$tier|$atMs"

    fun decode(raw: String?, nowMs: Long): String? {
        val p = raw?.trim()?.split("|") ?: return null
        if (p.size < 2) return null
        val at = p[1].toLongOrNull() ?: return null
        if (nowMs - at > MAX_AGE_MS || at > nowMs + 60_000L) return null
        return p[0].takeIf { it in CdnFastPathPure.AUTO_TIER_ORDER }
    }

    /** Move the remembered winner's step to the front (when it is
     *  in the plan); the rest keep the user's order. */
    fun reorder(plan: List<CdnFastPathPure.TierStep>, lastWinner: String?): List<CdnFastPathPure.TierStep> {
        if (lastWinner == null) return plan
        val w = plan.firstOrNull { it.tier == lastWinner } ?: return plan
        return listOf(w) + plan.filter { it !== w }
    }
}

/** Items 12 + 14: which exit countries can be picked / switched to. */
object ExitPickPure {
    /** The Psiphon method a home pick actually dials: «وارپ» + an
     *  exit is the WARP chain = direct; «سایفون» = the stored
     *  Psiphon method. */
    fun effectiveMethod(homeMethod: String, storedPsiphonMethod: String): String =
        if (homeMethod == "warp") PsiphonMethodsPure.METHOD_DIRECT else storedPsiphonMethod

    /** The countries the exit picker offers (item 14): the picker's
     *  candidate [options] restricted to countries that can actually
     *  connect for [method]: for direct, Psiphon's live
     *  AvailableEgressRegions ∪ the bundled dialable regions; for
     *  cdn, the bundled fronted regions only (the CDN dial uses an
     *  isolated datastore built from them); conduit / unknown keep
     *  everything. An empty availability set never empties the
     *  list (unknown is not "none"). */
    fun pickable(options: List<String>, method: String, live: Set<String>, bundledDialable: Set<String>): List<String> {
        val avail = availableFor(method, live, bundledDialable) ?: return options
        if (avail.isEmpty()) return options
        return options.filter { it.uppercase() in avail }
    }

    /** null = no restriction. */
    fun availableFor(method: String, live: Set<String>, bundledDialable: Set<String>): Set<String>? {
        val m = method.trim().lowercase()
        val liveU = live.map { it.uppercase() }.toSet()
        val bundledU = bundledDialable.map { it.uppercase() }.toSet()
        return when (m) {
            PsiphonMethodsPure.METHOD_DIRECT -> liveU + bundledU
            PsiphonMethodsPure.METHOD_CDN -> bundledU
            "auto" -> liveU + bundledU
            else -> null
        }
    }

    /** Item 12: the live switch's "has servers" set is built for the
     *  LIVE session's method (a chain is direct even when the stored
     *  Psiphon pick is cdn — the v1.27 bug). */
    fun switchDialable(liveRunMethod: String, live: Set<String>, bundledDialable: Set<String>): Set<String> =
        availableFor(liveRunMethod, live, bundledDialable) ?: emptySet()

    /** Item 14: a connect whose picked exit has no server falls back
     *  to automatic WITH a visible notice (never a silent 53 s wedge
     *  — log biRp 01:52:29 FI). */
    fun fallbackNoticeFa(code: String, name: String): String =
        "کشور ${name.ifBlank { code }} در حال حاضر سرور در دسترس ندارد — به بهترین کشور موجود وصل شد"
    fun fallbackNoticeEn(code: String, name: String): String =
        "${name.ifBlank { code }} has no reachable server right now — connected to the best available country"
}

/** Item 9: instant disconnect — the UI state while the engines are
 *  being torn down in the background. */
object DisconnectUiPure {
    enum class UiState { CONNECTED, CONNECTING, DISCONNECTING, DISCONNECTED }

    /** [teardownInBackground] = the user tapped disconnect and the
     *  proven stop is still running: the UI already shows
     *  DISCONNECTED (the tap is instant), the worker finishes the
     *  proof. */
    fun state(disconnecting: Boolean, teardownInBackground: Boolean, busy: Boolean, connected: Boolean): UiState = when {
        disconnecting -> UiState.DISCONNECTING
        busy -> UiState.CONNECTING
        teardownInBackground -> UiState.DISCONNECTED
        connected -> UiState.CONNECTED
        else -> UiState.DISCONNECTED
    }

    /** The :tun host's stop on a user disconnect: signal at once,
     *  join at most this long, then end the :tun process (the v1.27
     *  6 s natural-exit grace is what the 6.3 s disconnects in log
     *  biRp 01:50:28→34.84 / 01:52:22→28.82 were). */
    const val TUN_FAST_STOP_JOIN_MS = 1_500L
}

/** Item 15: the persistent connection notification's text. */
object NotifTextPure {
    fun speed(kbps: Long, fa: Boolean): String = when {
        kbps < 0 -> "—"
        kbps >= 1024 -> String.format(java.util.Locale.US, "%.1f MB/s", kbps / 1024.0)
        else -> "$kbps KB/s"
    }

    fun title(flag: String, country: String, method: String, fa: Boolean): String {
        val place = listOf(flag, country).filter { it.isNotBlank() }.joinToString(" ")
        val head = if (fa) "متصل" else "Connected"
        return listOf(head + (if (place.isNotBlank()) " — $place" else ""), method)
            .filter { it.isNotBlank() }.joinToString(" · ")
    }

    fun body(downKbps: Long, upKbps: Long, pingMs: Long, fa: Boolean): String {
        val ping = if (pingMs >= 0) "$pingMs ms" else "—"
        return if (fa) "↓ ${speed(downKbps, fa)}   ↑ ${speed(upKbps, fa)}   پینگ $ping"
        else "↓ ${speed(downKbps, fa)}   ↑ ${speed(upKbps, fa)}   ping $ping"
    }

    /** kB/s from two byte totals [dtMs] apart; -1 when unknown. */
    fun rateKbps(prev: Long, cur: Long, dtMs: Long): Long =
        if (prev < 0 || cur < prev || dtMs <= 0) -1 else (cur - prev) * 1000 / dtMs / 1024

    const val TICK_MS = 2_000L
    const val PING_EVERY_MS = 10_000L

    const val ACTION_DISCONNECT_FA = "قطع"
    const val ACTION_RECONNECT_FA = "اتصال مجدد"
}
