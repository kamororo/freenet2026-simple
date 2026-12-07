package com.renamer

/**
 * v1.30 — pure (JVM-tested) decisions for the WARP-blocks-everything
 * fix (device log xbWd, 2026-12-07 04:20–04:27 Tehran).
 *
 * ROOT CAUSE (code side; the network side is in
 * /workspace/work/freenet-130/v1.30-investigation.md):
 *  - A device with no saved WARP record (records=0 — every reinstall
 *    starts here) ran the FULL free-WARP fetch on every tap before
 *    anything else: registration legs (15 s each) + scan + a 240 s
 *    probe stage + direct-WG proof = 309 266 ms in xbWd.
 *  - connectHome's first-run branch (v1.15) ran ensureWarpExists for
 *    an explicit سایفون pick too, so a CDN (Akamai/Fastly/Bunny/edge)
 *    pick never reached its dial while WARP could not be built.
 *  - The auto path (runFirstRunConnect / connectAuto) returned
 *    Failed when the WARP build failed — Psiphon was never tried.
 *  - The Psiphon «اتصال خودکار» method tries "direct" first, which
 *    is the WARP-chained dial, so raiseWarpLeg ran the same fetch.
 */
object WarpBuildBudgetPure {
    /** Hard cap on ONE WARP build (all attempts of ensureWarpExists,
     *  registration + scan + probe ladder) as seen by the connect.
     *  v1.29 had no cap above the fetch's own clocks (~5 min). */
    const val BUILD_BUDGET_MS = 120_000L

    /** The "died after enrollment" second attempt runs only when at
     *  least this much of the budget is left. */
    const val MIN_RETRY_LEFT_MS = 30_000L

    /** Extra wait for the fetch thread to unwind after the budget
     *  flag is raised (a registration leg in flight is not
     *  interruptible; the connect does not wait for it). */
    const val UNWIND_GRACE_MS = 3_000L

    fun expired(startMs: Long, nowMs: Long, budgetMs: Long = BUILD_BUDGET_MS): Boolean =
        nowMs - startMs >= budgetMs

    fun remainingMs(startMs: Long, nowMs: Long, budgetMs: Long = BUILD_BUDGET_MS): Long =
        (budgetMs - (nowMs - startMs)).coerceAtLeast(0L)

    fun mayRetry(startMs: Long, nowMs: Long, budgetMs: Long = BUILD_BUDGET_MS): Boolean =
        remainingMs(startMs, nowMs, budgetMs) >= MIN_RETRY_LEFT_MS

    /** The user-facing failure line (status + toast). */
    fun failMessageFa(timedOut: Boolean): String =
        if (timedOut)
            "ساخت وارپ در ۲ دقیقه انجام نشد — شبکهٔ شما فعلاً اجازهٔ ساخت وارپ نمی‌دهد. " +
                "روش سایفون (Akamai/Fastly/…) را امتحان کنید یا بعداً دوباره بزنید."
        else
            "ساخت وارپ ناموفق بود — هیچ دروازهٔ وارپ ترافیک واقعی رد نکرد. " +
                "روش سایفون (Akamai/Fastly/…) را امتحان کنید یا بعداً دوباره بزنید."

    fun failMessageEn(timedOut: Boolean): String =
        if (timedOut)
            "WARP could not be built within 2 minutes — this network is not letting WARP through right now. " +
                "Try a Psiphon method (Akamai/Fastly/…) or tap again later."
        else
            "WARP build failed — no WARP gateway passed real traffic. " +
                "Try a Psiphon method (Akamai/Fastly/…) or tap again later."
}

/**
 * v1.30 — which connects may wait on a WARP build. User order
 * (2026-12-07 ~04:29): WARP only for plain WARP and WARP+Psiphon;
 * Psiphon-only modes never wait on WARP build/registration/scan.
 *
 * In this app the Psiphon "direct" method IS the WARP+Psiphon chain
 * (v1.21: only direct chains through the WARP leg), so it keeps its
 * WARP need; cdn / conduit / Psiphon-auto do not wait on WARP.
 */
object PsiphonWarpGatePure {
    const val HOME_AUTO = "auto"
    const val HOME_WARP = "warp"
    const val HOME_PSIPHON = "psiphon"

    /** May the connect for this home pick BUILD WARP up front
     *  (connectHome's first-run explicit-pick branch)? */
    fun homePickNeedsWarpUpFront(homeMethod: String, storedPsiphonMethod: String): Boolean =
        when (homeMethod) {
            HOME_WARP -> true
            HOME_PSIPHON -> PsiphonMethodsPure.sanitizeMethodOrAuto(storedPsiphonMethod) ==
                PsiphonMethodsPure.METHOD_DIRECT
            else -> true // auto: handled by runFirstRunConnect (WARP failure no longer blocks Psiphon)
        }

    /** The Psiphon «اتصال خودکار» method's attempt order: the direct
     *  (WARP-chained) attempt runs only when a WARP record already
     *  exists — it never triggers a WARP build. */
    fun autoMethodOrder(hasWarpRecord: Boolean): List<String> =
        if (hasWarpRecord) PsiphonMethodsPure.AUTO_METHOD_ORDER
        else PsiphonMethodsPure.AUTO_METHOD_ORDER.filter { it != PsiphonMethodsPure.METHOD_DIRECT }

    /** May the chain's WARP leg BUILD a missing WARP record? Only
     *  when the user's pick is WARP-based (وارپ + exit) or the
     *  explicit Psiphon "direct" method (the chain itself) — never
     *  for an attempt inside Psiphon-auto, and never twice in one
     *  tap after a failed build. */
    fun legMayBuildWarp(homeMethod: String, storedPsiphonMethod: String, methodOverride: String?,
                        buildFailedThisTap: Boolean): Boolean {
        if (buildFailedThisTap) return false
        if (homeMethod == HOME_WARP) return true
        if (homeMethod == HOME_PSIPHON) {
            // An override means an attempt inside Psiphon-auto.
            if (methodOverride != null) return false
            return PsiphonMethodsPure.sanitizeMethodOrAuto(storedPsiphonMethod) == PsiphonMethodsPure.METHOD_DIRECT
        }
        // Home auto: the race already built (or failed) WARP before the chain probe.
        return false
    }

    /** Auto home plan: after a failed (bounded) WARP build, does the
     *  connect continue on Psiphon instead of giving up? */
    fun autoContinuesWithoutWarp(cancelled: Boolean): Boolean = !cancelled

    /** The Psiphon method an auto connect dials when WARP is not
     *  available: cdn (no WARP leg). */
    fun fallbackPsiphonMethod(): String = PsiphonMethodsPure.METHOD_CDN
}

/**
 * v1.30 — MASQUE key re-enrolment on repeated connect-ip 400. A
 * gateway answering 400 to CONNECT-IP can mean its edge refuses the
 * device's MASQUE key. The re-enrolment is the existing in-place
 * PATCH (WarpIdentity.enrollMasque: a new P-256 key on the SAME
 * device — never a second account; the old key is kept when it
 * fails). It is conservative on purpose: in xbWd the same identity
 * got 200 on 162.159.199.2:443 and 162.159.198.2:1701, so the 400s
 * were edge/network-side and this rule correctly does NOT fire.
 */
object MasqueRekeyPure {
    /** At least this many distinct gateways answered 400 … */
    const val MIN_DISTINCT_400 = 6
    /** … and not one connect-ip 200 was seen in the same fetch. */
    const val MAX_200 = 0
    /** At most one re-enrolment per day. */
    const val COOLDOWN_MS = 24L * 60L * 60L * 1000L

    fun shouldRekey(distinct400: Int, count200: Int, lastRekeyAtMs: Long, nowMs: Long): Boolean {
        if (distinct400 < MIN_DISTINCT_400) return false
        if (count200 > MAX_200) return false
        if (lastRekeyAtMs > 0L && nowMs - lastRekeyAtMs in 0 until COOLDOWN_MS) return false
        return true
    }
}

/**
 * v1.30 — per-fetch connect-ip answer counters, fed from the aether
 * CLI's output lines ("connect-ip status: NNN" + "using cloudflare
 * edge IP:PORT") and from the Xray masque lane's 400 count. Pure
 * state holder (no Android); reset at every fetch start.
 */
object ConnectIpStats {
    private val lock = Any()
    private val gw400 = HashSet<String>()
    @Volatile var count200: Int = 0
        private set
    @Volatile var count400: Int = 0
        private set
    @Volatile var lastEdge: String = ""

    fun reset() = synchronized(lock) { gw400.clear(); count200 = 0; count400 = 0; lastEdge = "" }

    /** Feed one aether output line. */
    fun onLine(line: String) {
        val edgeIdx = line.indexOf("using cloudflare edge ")
        if (edgeIdx >= 0) {
            lastEdge = line.substring(edgeIdx + "using cloudflare edge ".length).trim()
                .substringBefore(' ').substringBeforeLast(':')
            return
        }
        if (line.contains("connect-ip status: 200")) synchronized(lock) { count200++ }
        else if (line.contains("connect-ip status: 400")) synchronized(lock) {
            count400++
            if (lastEdge.isNotBlank()) gw400 += lastEdge
        }
    }

    /** The Xray masque lane reports its own 400s per gateway. */
    fun addGateway400(ip: String) = synchronized(lock) {
        count400++
        if (ip.isNotBlank()) gw400 += ip.trim()
    }

    fun distinct400(): Int = synchronized(lock) { gw400.size }
}
