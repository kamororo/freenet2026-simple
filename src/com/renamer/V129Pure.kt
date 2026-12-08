package com.renamer

/**
 * v1.29 — pure logic for the four v1.29 requests
 * (/workspace/work/freenet-129-requests.md). Pinned by
 * tests/TestV129Model.kt. No Android types here.
 */

/** Item 3: the exit-country list. v1.28 filtered it per Psiphon
 *  method (Akamai showed some countries, Fastly others). The user's
 *  order (screenshots 1000020354/55/56, the WARP+Psiphon list) is ONE
 *  full list, the same in every Psiphon mode (Akamai, Fastly, Bunny,
 *  CDN edge, direct, auto, WARP+Psiphon), every row selectable. A
 *  country with no server for the dialled method is handled at
 *  connect/switch time with a clear message, never hidden. */
object LocationListPure {
    /** The screenshots' list, in their order (sorted by English
     *  name). Finland is NOT in it (v1.28: Psiphon has no FI server —
     *  log biRp 01:52:29). */
    val FULL: List<String> = listOf(
        "AU", "AT", "BE", "CA", "CZ", "DK", "FR", "DE", "IN", "ID", "IE", "IT",
        "JP", "NL", "NO", "PL", "RO", "RS", "SG", "ES", "SE", "CH", "GB", "US",
    )

    /** The picker's country rows for ANY method (the method is
     *  accepted only to make the "no per-method filter" rule
     *  explicit and testable). */
    @Suppress("UNUSED_PARAMETER")
    fun pickerCodes(method: String): List<String> = FULL

    fun isListed(code: String): Boolean = code.trim().uppercase() in FULL
}

/** Item 3: the clear Persian messages for a country that has no
 *  server for the method / CDN at connect or switch time, and the
 *  fail-fast rule (never a silent 53 s dial on 0 candidates). */
object RegionMissPure {
    /** A specific CDN provider pick ([providerDisplay]) whose
     *  provider has servers but none in [code]: fail at once with
     *  this message (v1.21 rule kept: never another provider, never
     *  another exit silently). */
    fun cdnRegionMissFa(providerDisplay: String, code: String, name: String): String {
        val where = name.ifBlank { code }.ifBlank { "این کشور" }
        return "کشور $where روی $providerDisplay سرور ندارد — یک کشور دیگر یا «خودکار» را انتخاب کنید"
    }
    fun cdnRegionMissEn(providerDisplay: String, code: String, name: String): String {
        val where = name.ifBlank { code }.ifBlank { "This country" }
        return "$where has no $providerDisplay server — pick another country or Automatic"
    }

    /** The live switch refused because the picked country has no
     *  server for the live session's method: the old connection is
     *  untouched. */
    fun switchNoServerFa(code: String, name: String): String =
        "کشور ${name.ifBlank { code }} برای روش فعلی سرور ندارد — اتصال فعلی حفظ شد"
    fun switchNoServerEn(code: String, name: String): String =
        "${name.ifBlank { code }} has no server for the current method — the current connection is kept"

    /** Fail fast: the (bounded, up to 45 s) server-list refresh is
     *  worth running only when the provider has NO entry at all in
     *  the loaded list. When it has entries in other regions, the
     *  region is the problem, not the list — fail at once. */
    fun shouldRefreshList(providerEntryCount: Int, regionDialable: Int): Boolean =
        regionDialable == 0 && providerEntryCount == 0

    /** Never dial a region with 0 candidates: true = do not dial. */
    fun mustNotDial(regionDialable: Int): Boolean = regionDialable == 0
}

/** Item 1: what a pick in the exit box does while CONNECTED. The
 *  in-place Psiphon switch (SWITCH_EXIT) exists only for a live
 *  Psiphon session; plain WARP has no Psiphon controller to re-dial.
 *  v1.28 sent plain WARP down the Psiphon path anyway: the :psiphon
 *  service refused ("no live bridged session"), its fail() teardown
 *  and PsiphonConnect.stop/stopAndWait called
 *  AetherBridge.stopSessionTunnel() — which killed plain WARP's own
 *  masque session — while VpnClientService kept the TUN (VPN key
 *  icon) and the stale WARP stamp made isConnected() true, so the UI
 *  said «همان لوکیشن قبلی حفظ شد» over a dead tunnel. */
object LiveSwitchPlanPure {
    enum class Plan { NOOP, IN_PLACE, RECONNECT }

    const val NORMAL = "normal"
    const val AUTO = "auto"

    /** [livePsiphon] = the live engine is the Psiphon service (a
     *  WARP+Psiphon chain or a Psiphon pick); false = plain WARP.
     *  [liveExitCode] is the live Psiphon exit (only used for the
     *  same-country no-op of a Psiphon session). */
    fun plan(livePsiphon: Boolean, picked: String, liveExitCode: String): Plan {
        val p = picked.trim()
        val pu = p.uppercase()
        if (!livePsiphon) {
            // Plain WARP: «عادی» is what is live already; a country
            // needs the WARP+Psiphon chain = a real reconnect.
            return if (p.equals(NORMAL, ignoreCase = true) || p.isEmpty()) Plan.NOOP else Plan.RECONNECT
        }
        // A live Psiphon session.
        if (p.equals(NORMAL, ignoreCase = true)) return Plan.RECONNECT // chain -> plain WARP
        if (pu.length == 2 && pu == liveExitCode.trim().uppercase()) return Plan.NOOP
        return Plan.IN_PLACE
    }

    /** After a failed switch: REVERTED may be reported ONLY when
     *  the old connection was re-verified alive; otherwise the
     *  session is torn down and reported as disconnected (never a
     *  false connected state). */
    fun outcome(newOk: Boolean, oldVerifiedAlive: Boolean): PsiphonSwitchPure.SwitchOutcome = when {
        newOk -> PsiphonSwitchPure.SwitchOutcome.SWITCHED
        oldVerifiedAlive -> PsiphonSwitchPure.SwitchOutcome.REVERTED
        else -> PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP
    }

    /** The in-place switch's verdict wait: [code] "auto" / "" accepts
     *  any connected exit (v1.28 compared "AUTO" with the real code
     *  and never matched). */
    fun verdictMatches(code: String, gotCode: String): Boolean {
        val c = code.trim()
        if (c.isEmpty() || c.equals(AUTO, ignoreCase = true)) return true
        return gotCode.trim().equals(c, ignoreCase = true)
    }
}

/** Item 2: what the home boxes and the notification show after a
 *  live switch. v1.28 kept the OLD country name
 *  (SessionHistory.setExit(…, sess.exitCountry …)) and the old
 *  connect's ping (QuickConnect proven row) / held speeds. */
object SwitchRefreshPure {
    /** The exit code to stamp: the code the service reported in its
     *  connected| status (index 2), else the requested code. */
    fun exitCodeAfterSwitch(statusLine: String, requested: String): String {
        val got = if (statusLine.startsWith("connected|")) statusLine.split("|").getOrNull(2)?.trim().orEmpty() else ""
        if (got.length == 2) return got.uppercase()
        val r = requested.trim().uppercase()
        return if (r.length == 2 && r.all { it.isLetter() }) r else ""
    }

    /** The country NAME to stamp for [code] — never the old one. */
    fun exitNameAfterSwitch(code: String, nameOf: (String) -> String): String =
        if (code.isBlank()) "" else nameOf(code).ifBlank { code }

    /** The stats box after a switch: ping unknown until re-measured
     *  through the new exit, held speeds dropped. */
    data class StatsReset(val clearPing: Boolean, val dropHeldSpeeds: Boolean, val pingNow: Boolean)
    fun statsReset(switched: Boolean): StatsReset =
        if (switched) StatsReset(clearPing = true, dropHeldSpeeds = true, pingNow = true)
        else StatsReset(clearPing = false, dropHeldSpeeds = false, pingNow = false)
}

/** Item 4: the Scanner section runs only while NO VPN is active. */
object VpnScanGatePure {
    const val ERROR_VPN_ON = "vpn-on"
    const val WATCH_INTERVAL_MS = 1_000L

    /** v1.47 (item 1): the toast is ONE short line — the old
     *  sentence was cut off mid-word on the phone (the 02:35
     *  screenshot: «…برای اسکن دقی»). The gate is unchanged
     *  (scan stays disabled while a VPN is on); only the
     *  message is shorter, in both languages. */
    const val BLOCKED_FA = "اسکن غیرفعال است: VPN روشن است"
    const val BLOCKED_EN = "Scan disabled: a VPN is on"
    const val ABORTED_FA = "اسکن متوقف شد: یک VPN روشن شد — نتایج ذخیره نشد. بعد از خاموش کردن VPN دوباره اسکن کنید."
    const val ABORTED_EN = "Scan stopped: a VPN came up — results were not saved. Scan again after turning the VPN off."

    /** Any VPN: our own live/connecting session, or TRANSPORT_VPN on
     *  the active network or on any network. */
    fun vpnActive(ownSessionLive: Boolean, activeNetworkVpn: Boolean, anyNetworkVpn: Boolean): Boolean =
        ownSessionLive || activeNetworkVpn || anyNetworkVpn

    /** May a scan start now? */
    fun mayScan(vpnActive: Boolean): Boolean = !vpnActive

    /** The scan row's status text when a VPN is on. */
    fun rowStatus(vpnActive: Boolean, idleFa: String): String = if (vpnActive) "غیرفعال — VPN روشن است" else idleFa

    /** The finished-scan text for an aborted/refused report. */
    fun reportTextFa(error: String?, quick: Boolean): String? =
        if (error == ERROR_VPN_ON) ABORTED_FA else null
}
