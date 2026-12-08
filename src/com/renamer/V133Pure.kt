package com.renamer

/**
 * v1.33 — pure rules (JVM-tested by TestV133Model).
 *
 * Evidence: device log m6rC (2026-12-07 13:56:19–13:57:16 Tehran, v1.32,
 * Xiaomi, Wi-Fi). The stored Psiphon pick was «CDN fronting» with provider
 * Bunny; the Bunny filter leaves ONE server (475 -> 1, oqH+meb5 via
 * b-cdn.net, by design since v1.23). That server's meek session handshook
 * (ConnectedServer 13:56:23.58, ClientRegion IR) but carried nothing
 * (direct-tcpip channel dial timeouts, keepalive timeout, 0/0 bytes,
 * verify FAILED at socks_method 13:56:42.24); the in-tap retry dialled the
 * SAME single server again and the Bunny edge answered the meek relay with
 * HTTP 404 (13:56:46.39, 13:57:03.34, 13:57:05.44) until the user cancelled
 * (13:57:16.68). The same server carried verified traffic under v1.25 (log
 * rdbx 20:50:46.88), so the Bunny path itself broke on the CDN/server side;
 * the app's flaw was that a pinned provider never rotated.
 *
 * - [PsiphonRotationPure]: v1.33 — when a PINNED CDN provider failed, the
 *   tap rotated to the other CDN providers (Akamai → Fastly → Bunny → CDN
 *   edge → all fronted CDNs incl. the Cloudflare-fronted meek entries),
 *   then to the Psiphon «direct» method (OSSH over the WARP leg) when a
 *   WARP record already exists — never a WARP build from a CDN tap (v1.31
 *   gate). A pinned provider with ≤ 1 dialable server is not retried
 *   in-tap (the same server cannot answer differently 2 s later).
 *   v1.34 (user order 2026-12-07, log mW6B) — PIN LOCK: the pinned
 *   rotation is REMOVED. A pinned provider locks onto itself only (the
 *   v1.28 same-provider retry, then a loud failure naming the provider);
 *   rotation now happens ONLY inside the «خودکار» ladder
 *   (connectCdnAutoTiers via CdnFastPathPure.autoTierPlan), which never
 *   calls [PsiphonRotationPure.plan]. [plan] and its step helpers are
 *   KEPT (pinned by TestV133Model (A)) as the documented provider order
 *   — no connect path calls them in v1.34. [isPinnedProvider],
 *   [PsiphonRotationPure.skipSameProviderRetry], [PsiphonRotationPure.failureKind]
 *   and [PsiphonRotationPure.failureLabel] are still used by the pinned
 *   path in PsiphonConnect.connectWithRetry.
 * - [SingleServerFailFastPure]: a run whose library iterator holds ONE
 *   candidate stops after [SingleServerFailFastPure.THRESHOLD] failures of
 *   it instead of re-dialling it for the whole budget. v1.35: a meek
 *   HTTP 404 kills it on the FIRST 404 (fronted host unrouted, not
 *   transient — logs m6rC + c6Fc).
 * - [NetKeyMigratePure]: v1.32 replaced the coarse network keys ("mci",
 *   "wifi") with fine keys ("mci:43211:aptel", "wifi:as197207"); the data
 *   stored under the coarse key is read as the fallback of every fine key of
 *   that class (copied into the fine key on its first write), and the
 *   Psiphon pair-freshness stamp compares the network CLASS (the v1.31
 *   rule), so it is not orphaned by an ASN that resolves later or only in
 *   one process.
 * - [ServiceLogDrainPure]: the drain of the :psiphon log must start at the
 *   file's current end when a new attempt starts (log m6rC L97–L208 replayed
 *   attempt 1's lines with new timestamps — same teardown marker
 *   1796639202111 at L77 and L203).
 */

object PsiphonRotationPure {
    /** A pinned provider with this many dialable servers or fewer is not
     *  retried in the same tap after a failure. */
    const val SINGLE_SERVER_MAX = 1

    /** The one-tap budget when rotation may follow (caller ≥ 60 s). */
    const val ROTATION_TOTAL_BUDGET_MS = 150_000L

    /** Below this much time left, no further CDN step starts. */
    const val MIN_STEP_MS = 8_000L

    /** The direct (WARP-leg) step needs at least this much. */
    const val MIN_DIRECT_MS = 25_000L

    /** The direct step's own cap. */
    const val DIRECT_STEP_MS = 45_000L

    const val KIND_CDN = "cdn"
    const val KIND_DIRECT = "direct"

    data class Step(val kind: String, val provider: String, val dialable: Int, val budgetMs: Long)

    fun overallBudget(callerMs: Long): Long =
        if (callerMs >= 60_000L) maxOf(callerMs, ROTATION_TOTAL_BUDGET_MS) else callerMs

    /** True for a concrete provider pick (not auto). */
    fun isPinnedProvider(provider: String): Boolean {
        val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
        return p != PsiphonMethodsPure.CDN_AUTO
    }

    /** Skip the v1.28 same-provider retry: the pinned provider has at most
     *  [SINGLE_SERVER_MAX] dialable servers (the retry would re-dial the very
     *  server that just failed). Unknown (< 0) keeps the retry. */
    fun skipSameProviderRetry(pinnedDialable: Int): Boolean =
        pinnedDialable in 0..SINGLE_SERVER_MAX

    /**
     * The rotation after the pinned provider failed. Order: the auto tier
     * order (Akamai, Fastly, Bunny, CDN edge, all fronted CDNs) minus the
     * pinned provider; a provider with 0 dialable servers is skipped; the
     * edge tier only when [edgeCovered]; the all-fronted tier only when it
     * adds entries the specific providers do not carry; then «direct» (OSSH
     * over the WARP leg) only when [hasWarpRecord] (a CDN tap never builds
     * WARP). A provider missing from [dialable] counts as dialable.
     */
    fun plan(
        pinned: String,
        dialable: Map<String, Int>,
        edgeCovered: Boolean,
        allFrontedAdds: Boolean,
        hasWarpRecord: Boolean,
    ): List<Step> {
        val p = PsiphonMethodsPure.sanitizeCdnProvider(pinned)
        val out = ArrayList<Step>()
        for (tier in CdnFastPathPure.AUTO_TIER_ORDER) {
            val prov = CdnFastPathPure.providerForTier(tier)
            if (prov == p) continue
            val n = dialable[tier] ?: -1
            if (n == 0) continue
            if (tier == PsiphonMethodsPure.CDN_EDGE && !edgeCovered) continue
            if (tier == CdnFastPathPure.TIER_ALL_FRONTED && !allFrontedAdds) continue
            out += Step(KIND_CDN, tier, n, CdnFastPathPure.tierBudgetMs(tier))
        }
        if (hasWarpRecord) out += Step(KIND_DIRECT, PsiphonMethodsPure.METHOD_DIRECT, -1, DIRECT_STEP_MS)
        return out
    }

    /** The budget a step gets with [leftMs] remaining; 0 = do not start it. */
    fun stepBudgetMs(step: Step, leftMs: Long): Long {
        val min = if (step.kind == KIND_DIRECT) MIN_DIRECT_MS else MIN_STEP_MS
        if (leftMs < min) return 0L
        return minOf(step.budgetMs, leftMs)
    }

    const val FAIL_NO_TRAFFIC = "connected-no-traffic"
    const val FAIL_SINGLE_SERVER = "single-server-dead"
    const val FAIL_NO_TUNNEL = "no-tunnel"

    /** Why the pinned attempt failed, from the service's status line. */
    fun failureKind(status: String): String = when {
        status.contains("no user traffic") -> FAIL_NO_TRAFFIC
        status.contains("only dialable") || status.contains("single server") -> FAIL_SINGLE_SERVER
        else -> FAIL_NO_TUNNEL
    }

    fun failureLabel(kind: String): String = when (kind) {
        FAIL_NO_TRAFFIC -> "the tunnel connected but carried no traffic (0 bytes)"
        FAIL_SINGLE_SERVER -> "its only server kept failing (meek closed / HTTP 404)"
        else -> "no tunnel was established"
    }

    fun stepLabel(step: Step): String =
        if (step.kind == KIND_DIRECT) "Psiphon direct (OSSH over the WARP leg)"
        else "CDN ${CdnFastPathPure.tierLabelEn(step.provider)}" +
            (if (step.dialable >= 0) " (${step.dialable} server${if (step.dialable == 1) "" else "s"})" else "")

    fun planLine(pinned: String, pinnedDialable: Int, kind: String, steps: List<Step>): String =
        "Psiphon rotation: pinned CDN provider ${PsiphonMethodsPure.providerDisplayName(pinned)} " +
            "($pinnedDialable dialable server${if (pinnedDialable == 1) "" else "s"}) failed — ${failureLabel(kind)}" +
            (if (skipSameProviderRetry(pinnedDialable)) "; not re-dialling the same server" else "") +
            ". Rotating: " + (if (steps.isEmpty()) "nothing left to try" else steps.joinToString(" → ") { stepLabel(it) }) +
            ". Your pick stays ${PsiphonMethodsPure.providerDisplayName(pinned)}."
}

/** One-candidate fail-fast inside the :psiphon run. */
class SingleServerFailFastPure {
    companion object {
        const val THRESHOLD = 6
        private val COUNT = Regex("CandidateServers:\\s*\\{\\s*\"count\"\\s*:\\s*(\\d+)")

        fun parseCandidateCount(message: String): Int? =
            COUNT.find(message)?.groupValues?.get(1)?.toIntOrNull()

        /** One failure of a candidate: a library "failed to connect to"
         *  line, or a meek relay answered with an HTTP error by the CDN. */
        fun isCandidateFailure(message: String): Boolean =
            message.contains("failed to connect to") ||
                (message.contains("relayRoundTrip") && message.contains("unexpected status code"))

        /** v1.35 (logs m6rC + c6Fc): a meek HTTP 404 means the
         *  fronted host is UNROUTED, not transient — Bunny's single
         *  server answered 404 three times in ~19 s in m6rC while
         *  the run waited out its budget. A 404 ends that server's
         *  attempt at once (see [note]); other status codes (500,
         *  meek closed) still count toward [THRESHOLD].
         *  v1.38 (item D, log M8F4): a meek HTTP 302 is unrouted
         *  like a 404 — the edge answered with a redirect, so the
         *  meek relay can never proceed on that host (M8F4: 302
         *  twice on the Akamai dial, then the run kept re-trying
         *  the same dead host). A 302 kills a single-candidate run
         *  on the first 302, exactly like a 404 (see
         *  [isMeekUnrouted]); on a multi-candidate run it only
         *  counts toward [THRESHOLD]. */
        fun isMeek404(message: String): Boolean =
            message.contains("relayRoundTrip") && message.contains("unexpected status code: 404")

        /** v1.38 (item D): a meek HTTP 302 — the fronted host
         *  redirects instead of serving the meek relay. */
        fun isMeek302(message: String): Boolean =
            message.contains("relayRoundTrip") && message.contains("unexpected status code: 302")

        /** v1.38 (item D): true when the relay answered 404 or 302
         *  — the fronted host is unrouted for meek. */
        fun isMeekUnrouted(message: String): Boolean = isMeek404(message) || isMeek302(message)
    }

    var candidateCount: Int = -1
        private set
    var failures: Int = 0
        private set
    /** True when the kill came from a meek 404 (the service names
     *  it in the fail-fast line — "fronted host unrouted"). */
    var lastKillWas404: Boolean = false
        private set
    /** v1.38 (item D): true when the kill came from a meek 404 OR
     *  302 (the fronted host is unrouted for meek either way). */
    var lastKillWasUnrouted: Boolean = false
        private set

    fun reset() { candidateCount = -1; failures = 0; lastKillWas404 = false; lastKillWasUnrouted = false }

    /** Note one diagnostic line; true when the run must fail fast now.
     *  v1.35: a meek 404 on a SINGLE-candidate run kills it on the
     *  FIRST 404 (no 6× retry of a server whose fronted host is
     *  unrouted). A 404 on a multi-candidate run only counts — the
     *  library moves on to the other candidates in parallel.
     *  v1.38 (item D): same for a meek 302 — a single-candidate run
     *  dies on the first 302; a multi-candidate run only counts it. */
    fun note(message: String): Boolean {
        parseCandidateCount(message)?.let { candidateCount = it }
        if (!isCandidateFailure(message)) return false
        failures++
        lastKillWas404 = isMeek404(message)
        lastKillWasUnrouted = isMeekUnrouted(message)
        if (lastKillWasUnrouted && candidateCount in 1..PsiphonRotationPure.SINGLE_SERVER_MAX) return true
        return candidateCount in 1..PsiphonRotationPure.SINGLE_SERVER_MAX && failures >= THRESHOLD
    }
}

object NetKeyMigratePure {
    /** The v1.31 class of a key ("mci:43211:aptel" → "mci"). */
    fun coarseOf(key: String): String = NetKeyPure.coarseOf(key.trim())

    /** True when [key] is a v1.32 fine key (it has a part after the class). */
    fun isFine(key: String): Boolean = key.trim().contains(':')

    /** The value for [key]: the fine entry, else (for a fine key) the coarse
     *  entry of its class passed through [adapt]. Never another class. */
    fun <T> resolve(store: Map<String, T>, key: String, adapt: (T) -> T = { it }): T? {
        val k = key.trim()
        store[k]?.let { return it }
        if (!isFine(k)) return null
        val c = coarseOf(k)
        return store[c]?.let(adapt)
    }

    /** Which key [resolve] read from: "fine", "coarse" or "none". */
    fun <T> source(store: Map<String, T>, key: String): String {
        val k = key.trim()
        return when {
            store.containsKey(k) -> "fine"
            isFine(k) && store.containsKey(coarseOf(k)) -> "coarse"
            else -> "none"
        }
    }

    /** The Psiphon pair-freshness stamp matches when the network CLASS is the
     *  same (v1.31 rule: "mci" never matches "wifi"; a blank stamp never
     *  matches). */
    fun sameNetworkClass(storedKey: String?, currentKey: String): Boolean {
        val s = storedKey?.trim().orEmpty()
        if (s.isEmpty() || currentKey.isBlank()) return false
        return coarseOf(s) == coarseOf(currentKey)
    }
}

object ServiceLogDrainPure {
    /** Where a new attempt's drain starts: 0 when the service file was
     *  cleared before the start (the v1.33 path), else past the lines that
     *  are already there (they belong to the previous attempt). */
    fun startOffset(linesBeforeStart: Int, clearedBeforeStart: Boolean): Int =
        if (clearedBeforeStart) 0 else linesBeforeStart.coerceAtLeast(0)

    /** The lines of the previous run's file that no drain read yet (only
     *  when the file still holds at least what was drained — a shorter file
     *  is a new run's, never replayed). */
    fun undrainedTail(lines: List<String>, drainedUpTo: Int): List<String> =
        if (drainedUpTo < 0 || lines.size < drainedUpTo) emptyList() else lines.drop(drainedUpTo)
}

/** v1.33 (user 14:10): the notification post gate. A post is allowed only
 *  while no disconnect/teardown suppressed it and (for :psiphon) the session
 *  is live and verified. */
object NotifPostGatePure {
    fun mayPost(suppressed: Boolean): Boolean = !suppressed
    fun mayPost(suppressed: Boolean, stopped: Boolean, verified: Boolean): Boolean =
        !suppressed && !stopped && verified

    /** Every connection notification id the app posts: WARP (main,
     *  VpnNotification 3001), Psiphon (:psiphon, 3002), the action
     *  service's short one (3201). */
    fun idsToClearAfterStop(): List<Int> = listOf(3001, 3002, 3201)
}

/** v1.33 (user 14:08): the notification buttons. */
object NotifActionPure {
    /** Actions of the Psiphon notification, handled by PsiphonVpnService
     *  itself (the running foreground process the notification belongs to). */
    const val PSIPHON_NOTIF_DISCONNECT = "com.renamer.PSIPHON_NOTIF_DISCONNECT"
    const val PSIPHON_NOTIF_RECONNECT = "com.renamer.PSIPHON_NOTIF_RECONNECT"

    /** VpnActionService actions (main process). */
    const val ACT_DISCONNECT = "com.renamer.ACT_DISCONNECT"
    const val ACT_RECONNECT = "com.renamer.ACT_RECONNECT"
    const val ACT_CONNECT = "com.renamer.ACT_CONNECT"

    const val EXTRA_SOURCE = "notif_source"
    const val SOURCE_PSIPHON = "psiphon_notification"
    const val SOURCE_MAIN = "warp_notification"

    /** :psiphon stops itself when the main process has not within this. */
    const val DISCONNECT_WATCHDOG_MS = 8_000L

    /** An action older than this no longer blocks a new tap (a stuck
     *  worker must never make the buttons dead until the app restarts). */
    const val ACTION_STALE_MS = 120_000L

    fun forwardAction(psiphonAction: String): String =
        if (psiphonAction == PSIPHON_NOTIF_RECONNECT) ACT_RECONNECT else ACT_DISCONNECT

    fun label(action: String): String = when (action) {
        PSIPHON_NOTIF_DISCONNECT, ACT_DISCONNECT -> "«قطع» (disconnect)"
        PSIPHON_NOTIF_RECONNECT, ACT_RECONNECT -> "«اتصال مجدد» (reconnect)"
        ACT_CONNECT -> "«اتصال» (connect)"
        else -> "unknown action \"$action\""
    }

    /** After the watchdog: stop locally unless the session is already
     *  stopped (by the main process's STOP). */
    @Suppress("UNUSED_PARAMETER")
    fun localStopNeeded(forwarded: Boolean, stoppedAlready: Boolean): Boolean = !stoppedAlready

    /** A new tap is dropped only while a previous action runs AND is fresh. */
    fun dropTap(running: Boolean, runningSinceMs: Long, nowMs: Long): Boolean =
        running && nowMs - runningSinceMs in 0 until ACTION_STALE_MS
}

/** v1.33: the foreground-service types :psiphon tries, in order. */
object FgsTypePure {
    const val TYPE_CONNECTED_DEVICE = "connectedDevice"
    const val TYPE_SPECIAL_USE = "specialUse"
    const val TYPE_DEFAULT = "manifest"

    fun psiphonTypeOrder(sdk: Int): List<String> = when {
        sdk >= 34 -> listOf(TYPE_CONNECTED_DEVICE, TYPE_SPECIAL_USE)
        sdk >= 29 -> listOf(TYPE_CONNECTED_DEVICE, TYPE_DEFAULT)
        else -> listOf(TYPE_DEFAULT)
    }
}
