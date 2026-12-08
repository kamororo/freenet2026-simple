package com.renamer

/**
 * v1.34 — pure rules (JVM-tested by TestV134Model).
 *
 * Evidence: device log mW6B (2026-12-07 15:11–15:13 Tehran, v1.33,
 * Xiaomi, Wi-Fi). The stored Psiphon pick was «CDN fronting» with
 * provider Fastly; the tap spent 112 s: Fastly/Akamai/Bunny failed
 * before the log window, the visible edge step (server 65gYJy4D)
 * connected the tunnel (meek HTTP/2, ConnectedServer) but carried
 * 0 bytes (SSH channel open got `unexpected packet: <nil>`, meek
 * closed, traffic verify FAILED at socks_connect), the all-fronted
 * step (12 servers, 20 s) failed on every server (meek closed
 * mid-handshake, one meek 404), and direct over the WARP leg
 * connected in 11 s, verified, exit Italy. The CDN fronted-meek
 * endpoints are dead/blocked server-side from this network right
 * now — no code revives a dead relay; the fix is fail-fast + pin
 * lock + a clear per-provider failure, rotation only on auto.
 *
 * - [PsiphonPinLockPure]: the v1.33 pinned-CDN rotation is REMOVED
 *   (user order 2026-12-07). A pinned provider (Akamai / Fastly /
 *   Bunny / edge) locks onto itself only — the v1.28 same-provider
 *   retry, then a loud failure naming the provider. Rotation now
 *   happens ONLY inside the «خودکار» ladder (connectCdnAutoTiers
 *   via CdnFastPathPure.autoTierPlan).
 * - [PsiphonMethodPickerPure]: the home Psiphon pick is two steps —
 *   step 1 (مستقیم / Cdn fronting), step 2 (the CDN provider,
 *   default خودکار) — see SimpleHomeActivity.showPsiphonMethodStep1.
 * - [AwgNativePure]: the AWG native library is "awg-go" (see
 *   AwgBackend.preloadNative) — the harvested GoBackend loads
 *   "wg-go", whose symbols are the plain WireGuard ones, while the
 *   org.amnezia symbols live only in libawg-go.so.
 */
object PsiphonPinLockPure {
    /** Rotation is allowed ONLY when the method is CDN fronting AND
     *  the provider is auto. Every pinned provider (akamai / fastly /
     *  bunny / cdnedge) returns false — it never rotates. */
    fun rotationAllowed(method: String, provider: String): Boolean =
        PsiphonMethodsPure.sanitizeMethod(method) == PsiphonMethodsPure.METHOD_CDN &&
            PsiphonMethodsPure.sanitizeCdnProvider(provider) == PsiphonMethodsPure.CDN_AUTO

    /** The pinned failure line (log): names the provider, the
     *  failure kind, the tap total — and that nothing else is tried. */
    fun pinnedFailureLog(provider: String, kind: String, tapTotalSeconds: Long): String =
        "Psiphon pinned: ${PsiphonMethodsPure.providerDisplayName(provider)} failed " +
            "(${PsiphonRotationPure.failureLabel(kind)}; tap total ${tapTotalSeconds}s) — NOT rotating to another provider or direct"

    /** The user-facing pinned failure text (Persian, like the v1.33
     *  rotation tail it replaces): names the provider and says no
     *  other provider is tried. */
    fun pinnedFailureUserText(provider: String): String =
        "سایفون با ${PsiphonMethodsPure.providerDisplayName(provider)} وصل نشد — سراغ ارائه‌دهندهٔ دیگری نمی‌رود؛ «اسکن خودکار» را در تنظیمات سایفون بزن یا شبکهٔ دیگری امتحان کن"

    /** v1.47 (item 3, English audit): the English twin — the
     *  Persian text is byte-identical. */
    fun pinnedFailureUserTextEn(provider: String): String =
        "Psiphon with ${PsiphonMethodsPure.providerDisplayName(provider)} did not connect — no other provider will be tried; tap “Auto scan” in the Psiphon settings or try another network"
}

/** The home Psiphon pick's two steps (v1.34, user order 2026-12-07).
 *  Step 1: مستقیم / Cdn fronting. Step 2 (only after Cdn fronting):
 *  the CDN provider — خودکار first, the default. Both steps reuse
 *  the app's showOptionPicker style (SimpleHomeActivity); this file
 *  holds only the keys, labels and highlight rules so the JVM tests
 *  can pin them without Android. */
object PsiphonMethodPickerPure {
    /** Step 1 keys, in display order: مستقیم, Cdn fronting. */
    val STEP1_KEYS: List<String> = listOf(PsiphonMethodsPure.METHOD_DIRECT, PsiphonMethodsPure.METHOD_CDN)

    /** v1.44 (UI 5a): «مستقیم» carries "(پیشنهادی)" /
     *  "(recommended)" — direct is the suggested Psiphon
     *  method (it works; the CDN methods are the ones
     *  being fixed). */
    fun step1Labels(english: Boolean): List<String> =
        listOf(if (english) "Direct (recommended)" else "مستقیم (پیشنهادی)", "Cdn fronting")

    /** Step 2 keys: the CDN providers, auto first (the default). */
    val STEP2_KEYS: List<String> = PsiphonMethodsPure.ALL_CDN_PROVIDERS

    /** Step 2 labels: خودکار/Auto, then the provider display names
     *  (Akamai / Fastly / Bunny / edge — providerDisplayName). */
    fun step2Labels(english: Boolean): List<String> =
        STEP2_KEYS.map {
            if (it == PsiphonMethodsPure.CDN_AUTO) (if (english) "Auto" else "خودکار")
            else PsiphonMethodsPure.providerDisplayName(it)
        }

    /** Step 1 highlight: direct → 0, cdn → 1, auto / conduit /
     *  garbage → -1 (nothing highlighted — the BUG-57 rule: never
     *  highlight a row the user never picked; the raw stored value
     *  is compared, NOT the sanitised one — the sanitiser maps
     *  garbage to direct, which would wrongly highlight row 0). */
    fun step1Current(storedMethod: String): Int = when (storedMethod.trim().lowercase()) {
        PsiphonMethodsPure.METHOD_DIRECT -> 0
        PsiphonMethodsPure.METHOD_CDN -> 1
        else -> -1
    }

    /** Step 2 highlight: the stored provider's index (auto = 0;
     *  garbage sanitises to auto). */
    fun step2Current(storedProvider: String): Int =
        STEP2_KEYS.indexOf(PsiphonMethodsPure.sanitizeCdnProvider(storedProvider))

    /** The home flow only offers direct/cdn — anything else
     *  (auto / conduit) sanitises to direct. */
    fun sanitizeStep1(method: String): String =
        if (PsiphonMethodsPure.sanitizeMethodOrAuto(method) == PsiphonMethodsPure.METHOD_CDN) PsiphonMethodsPure.METHOD_CDN
        else PsiphonMethodsPure.METHOD_DIRECT
}

/** The AWG native library (v1.34 fix for a pre-existing v1.33 defect).
 *  The harvested org.amnezia.awg.backend.GoBackend loads "wg-go"
 *  (plain WireGuard core, Java_com_wireguard_* symbols), but the
 *  org.amnezia JNI symbols (Java_org_amnezia_awg_GoBackend_awgTurnOn
 *  etc.) live ONLY in libawg-go.so — and nothing ever loaded it, so
 *  an AWG turn-on would throw UnsatisfiedLinkError. AwgBackend
 *  preloads this library before the first GoBackend is built. */
object AwgNativePure {
    /** The .so name without the "lib" prefix / ".so" suffix. */
    const val NATIVE_LIB: String = "awg-go"
}
