package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.34 pins (TestV134Model).
 *
 * Pure JVM: V134Pure (PsiphonPinLockPure, PsiphonMethodPickerPure,
 * AwgNativePure) runs for real, fed with the exact lines of device log mW6B
 * (2026-12-07 15:11–15:13 Tehran, v1.33, Wi-Fi, Psiphon «CDN
 * fronting» pinned to Fastly — 112 s tap, edge connected but 0
 * bytes, all-fronted failed on every server, direct over WARP
 * connected in 11 s, exit Italy). The Android wiring
 * (PsiphonConnect pin lock, SimpleHomeActivity two-step picker,
 * HomeMethodLabelPure picked label) is pinned by exact anchors.
 * The v1.33 rotation plan is kept (documented order) but no
 * connect path calls it in v1.34; the auto ladder
 * (connectCdnAutoTiers) is untouched. Expect 0 FAIL.
 */
object TestV134Model {
    private var passed = 0
    private var failed = 0

    private fun check(name: String, cond: Boolean) {
        if (cond) { passed++; println("PASS: $name") }
        else { failed++; println("FAIL: $name") }
    }

    private fun src(): String = System.getProperty("jvm.src") ?: error("run with -Djvm.src=<tree>")
    private fun read(rel: String): String = File(src(), rel).readText()

    @JvmStatic
    fun main(args: Array<String>) {
        val S = "src/com/renamer/"
        val manifest = read("AndroidManifest.xml")
        val buildSh = read("build.sh")
        val home = read(S + "SimpleHomeActivity.kt")
        val psiphon = read(S + "PsiphonConnect.kt")
        val v133 = read(S + "V133Pure.kt")

        val AK = PsiphonMethodsPure.CDN_AKAMAI
        val FA = PsiphonMethodsPure.CDN_FASTLY
        val BU = PsiphonMethodsPure.CDN_BUNNY
        val ED = PsiphonMethodsPure.CDN_EDGE
        val AU = PsiphonMethodsPure.CDN_AUTO

        // ---------- (A) pin lock: rotation ONLY on auto ----------
        check("(A) rotationAllowed == false for EVERY pinned provider (akamai/fastly/bunny/edge)",
            !PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_CDN, AK) &&
                !PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_CDN, FA) &&
                !PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_CDN, BU) &&
                !PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_CDN, ED))
        check("(A) rotationAllowed == true for auto (cdn + auto)",
            PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_CDN, AU))
        check("(A) rotationAllowed == false for non-cdn methods (direct/conduit never rotate)",
            !PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_DIRECT, AU) &&
                !PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_DIRECT, FA) &&
                !PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_CONDUIT, AU))
        check("(A) garbage sanitises to auto, so it rotates (unknown provider == auto)",
            PsiphonPinLockPure.rotationAllowed(PsiphonMethodsPure.METHOD_CDN, "zzz"))
        val logLine = PsiphonPinLockPure.pinnedFailureLog(FA, PsiphonRotationPure.FAIL_NO_TRAFFIC, 112L)
        check("(A) the pinned failure log names the provider, the kind, the tap total — and that nothing else is tried",
            logLine.contains("Fastly") && logLine.contains("0 bytes") && logLine.contains("112s") &&
                logLine.contains("NOT rotating to another provider or direct"))
        check("(A) the pinned failure text names the provider and says no other provider is tried",
            PsiphonPinLockPure.pinnedFailureUserText(FA).contains("Fastly") &&
                PsiphonPinLockPure.pinnedFailureUserText(BU).contains("Bunny") &&
                PsiphonPinLockPure.pinnedFailureUserText(ED).contains("edge") &&
                PsiphonPinLockPure.pinnedFailureUserText(FA).contains("سراغ ارائه‌دهندهٔ دیگری نمی‌رود"))
        check("(A) the auto ladder is untouched: connectOneMethod still delegates auto to connectCdnAutoTiers",
            psiphon.contains("return connectCdnAutoTiers(ctx, log, budgetMs, exitOverride)"))
        check("(A) the v1.33 rotation plan is KEPT (documented order, pinned by TestV133Model (A)) but no connect path calls it",
            v133.contains("fun plan(") && v133.contains("v1.34") && v133.contains("PIN LOCK") &&
                !psiphon.contains("PsiphonRotationPure.plan("))

        // ---------- (B) the two-step picker (pure rules) ----------
        check("(B) step 1 keys: direct, cdn — in that order",
            PsiphonMethodPickerPure.STEP1_KEYS == listOf(PsiphonMethodsPure.METHOD_DIRECT, PsiphonMethodsPure.METHOD_CDN))
        check("(B) step 1 labels: مستقیم (پیشنهادی) / Cdn fronting (fa), Direct (recommended) / Cdn fronting (en) — UPDATED for v1.44 (UI 5a)",
            PsiphonMethodPickerPure.step1Labels(false) == listOf("مستقیم (پیشنهادی)", "Cdn fronting") &&
                PsiphonMethodPickerPure.step1Labels(true) == listOf("Direct (recommended)", "Cdn fronting"))
        check("(B) step 2 keys: the CDN providers, auto first (the default)",
            PsiphonMethodPickerPure.STEP2_KEYS == PsiphonMethodsPure.ALL_CDN_PROVIDERS &&
                PsiphonMethodPickerPure.STEP2_KEYS.first() == AU)
        check("(B) step 2 labels: خودکار/Auto, then Akamai / Fastly / Bunny / edge",
            PsiphonMethodPickerPure.step2Labels(false) == listOf("خودکار", "Akamai", "Fastly", "Bunny", "edge") &&
                PsiphonMethodPickerPure.step2Labels(true) == listOf("Auto", "Akamai", "Fastly", "Bunny", "edge"))
        check("(B) step 1 highlight: direct → 0, cdn → 1, auto/conduit/garbage → -1 (nothing)",
            PsiphonMethodPickerPure.step1Current(PsiphonMethodsPure.METHOD_DIRECT) == 0 &&
                PsiphonMethodPickerPure.step1Current(PsiphonMethodsPure.METHOD_CDN) == 1 &&
                PsiphonMethodPickerPure.step1Current(PsiphonMethodsPure.METHOD_AUTO) == -1 &&
                PsiphonMethodPickerPure.step1Current(PsiphonMethodsPure.METHOD_CONDUIT) == -1 &&
                PsiphonMethodPickerPure.step1Current("zzz") == -1)
        check("(B) step 2 highlight: auto → 0, akamai → 1, fastly → 2, bunny → 3, edge → 4; garbage → 0",
            PsiphonMethodPickerPure.step2Current(AU) == 0 && PsiphonMethodPickerPure.step2Current(AK) == 1 &&
                PsiphonMethodPickerPure.step2Current(FA) == 2 && PsiphonMethodPickerPure.step2Current(BU) == 3 &&
                PsiphonMethodPickerPure.step2Current(ED) == 4 && PsiphonMethodPickerPure.step2Current("zzz") == 0)
        check("(B) sanitizeStep1: only cdn stays cdn; auto/conduit/direct → direct",
            PsiphonMethodPickerPure.sanitizeStep1(PsiphonMethodsPure.METHOD_CDN) == PsiphonMethodsPure.METHOD_CDN &&
                PsiphonMethodPickerPure.sanitizeStep1(PsiphonMethodsPure.METHOD_AUTO) == PsiphonMethodsPure.METHOD_DIRECT &&
                PsiphonMethodPickerPure.sanitizeStep1(PsiphonMethodsPure.METHOD_CONDUIT) == PsiphonMethodsPure.METHOD_DIRECT)

        // ---------- (C) the at-rest Psiphon label ----------
        check("(C) direct: «سایفون — مستقیم» / \"Psiphon — direct\"",
            HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_DIRECT, AU, false) == "سایفون — مستقیم" &&
                HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_DIRECT, AU, true) == "Psiphon — direct")
        check("(C) cdn + Fastly: «سایفون — CDN fronting (Fastly)»",
            HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_CDN, FA, false) == "سایفون — CDN fronting (Fastly)" &&
                HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_CDN, FA, true) == "Psiphon — CDN fronting (Fastly)")
        check("(C) cdn + auto: «سایفون — CDN fronting (خودکار)» / \"Psiphon — CDN fronting (auto)\"",
            HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_CDN, AU, false) == "سایفون — CDN fronting (خودکار)" &&
                HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_CDN, AU, true) == "Psiphon — CDN fronting (auto)")
        check("(C) cdn + edge / conduit / auto-method fallbacks",
            HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_CDN, ED, false) == "سایفون — CDN fronting (edge)" &&
                HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_CONDUIT, AU, false) == "سایفون + conduit" &&
                HomeMethodLabelPure.pickedPsiphonLabel(PsiphonMethodsPure.METHOD_AUTO, AU, false) == "سایفون")

        // ---------- (W) Android wiring anchors ----------
        val picker = home.substringAfter("private fun showMethodPicker()")
            .substringBefore("private fun showPsiphonMethodStep1()")
        check("(W) the home method picker intercepts a Psiphon pick into step 1 (auto / وارپ keep the one-tap path)",
            picker.contains("if (keys[which] == SimpleConnect.METHOD_PSIPHON) {") &&
                picker.contains("showPsiphonMethodStep1()") &&
                picker.contains("return@showOptionPicker"))
        val step1 = home.substringAfter("private fun showPsiphonMethodStep1()")
            .substringBefore("private fun showCdnProviderStep2()")
        check("(W) step 1 uses the app picker with the Pure step-1 labels/keys/current, saves via applyPsiphonHomePick, opens step 2 for cdn only",
            step1.contains("PsiphonMethodPickerPure.step1Labels(AppLanguage.isEnglish(ctx))") &&
                step1.contains("PsiphonMethodPickerPure.STEP1_KEYS.toTypedArray()") &&
                step1.contains("PsiphonMethodPickerPure.step1Current(") &&
                step1.contains("applyPsiphonHomePick(ctx, picked, toastIfConnected = false)") &&
                step1.contains("showCdnProviderStep2()") &&
                step1.contains("applyPsiphonHomePick(ctx, picked, toastIfConnected = true)"))
        val step2 = home.substringAfter("private fun showCdnProviderStep2()")
            .substringBefore("private fun applyPsiphonHomePick(")
        check("(W) step 2 uses the app picker with the Pure step-2 labels/keys/current, saves the provider, and runs NO provider scan",
            step2.contains("PsiphonMethodPickerPure.step2Labels(AppLanguage.isEnglish(ctx))") &&
                step2.contains("PsiphonMethodPickerPure.STEP2_KEYS.toTypedArray()") &&
                step2.contains("PsiphonMethodPickerPure.step2Current(") &&
                step2.contains("PsiphonOptions.setCdnProvider(ctx, keys[which])") &&
                !step2.contains("runProviderScan("))
        val apply = home.substringAfter("private fun applyPsiphonHomePick(")
            .substringBefore("private fun pickedMethodLabel(")
        check("(W) applyPsiphonHomePick saves home=psiphon + the sub-method, toasts only when connected, repaints",
            apply.contains("setHomeMethod(ctx, SimpleConnect.METHOD_PSIPHON)") &&
                apply.contains("PsiphonOptions.setPsiphonMethod(ctx, subMethod)") &&
                apply.contains("if (toastIfConnected && (try { SimpleConnect.isConnected(ctx) }") &&
                apply.contains("refreshSettingsValues()"))
        val picked = home.substringAfter("private fun pickedMethodLabel(")
            .substringBefore("/** v1.26 (item 2)")
        check("(W) pickedMethodLabel: non-psiphon keeps the plain label; psiphon names the stored sub-method + provider",
            picked.contains("if (method != SimpleConnect.METHOD_PSIPHON) return HomeMethodLabelPure.label(method, exit, AppLanguage.isEnglish(this))") &&
                picked.contains("HomeMethodLabelPure.pickedPsiphonLabel(storedMethod, pickedProvider, AppLanguage.isEnglish(this))"))
        check("(W) refreshHomeBoxes shows the picked label at rest",
            home.contains("?: pickedMethodLabel(method, homeExit(ctx))"))
        check("(W) the pin lock is wired through the Pure helpers (not inline strings)",
            psiphon.contains("PsiphonPinLockPure.pinnedFailureLog(provider, kind, (System.currentTimeMillis() - t0) / 1000))") &&
                psiphon.contains("PsiphonPinLockPure.pinnedFailureUserText(provider)"))

        // ---------- (X) AWG native preload (v1.34 fix) ----------
        // The harvested GoBackend loads "wg-go" (plain WireGuard
        // core); the org.amnezia JNI symbols live only in
        // libawg-go.so, so AwgBackend must preload it before the
        // first GoBackend is built.
        check("(X) AwgNativePure.NATIVE_LIB is awg-go (not wg-go)",
            AwgNativePure.NATIVE_LIB == "awg-go" && AwgNativePure.NATIVE_LIB != "wg-go")
        val awg = read(S + "AwgBackend.kt")
        check("(X) AwgBackend preloads libawg-go.so before the first GoBackend is built",
            awg.contains("System.loadLibrary(AwgNativePure.NATIVE_LIB)") &&
                awg.indexOf("System.loadLibrary(AwgNativePure.NATIVE_LIB)") < awg.indexOf("GoBackend(ctx.applicationContext)"))
        check("(X) AwgBackend documents why: GoBackend loads wg-go, org.amnezia symbols live in libawg-go.so",
            awg.contains("loads \"wg-go\"") && awg.contains("live ONLY in") && awg.contains("libawg-go.so"))

        // ---------- (v) version ----------
        check("(v) manifest 1.47 / 48 (UPDATED for v1.47)", manifest.contains("android:versionCode=\"50\"") && manifest.contains("android:versionName=\"1.49\""))
        check("(v) About fallback 1.47 (UPDATED for v1.47)", home.contains("?: \"1.49\"") && home.contains("} catch (_: Exception) { \"1.49\" }"))
        check("(v) build.sh 1.40 header + paths, release-only signing, NEW key (UPDATED for v1.40)",
            buildSh.contains("v1.49, code 50") && buildSh.contains("VER=1.49") && buildSh.contains("/workspace/work/freenet-149/out") &&
                buildSh.contains("--v1-signing-enabled false") && buildSh.contains("SKIP_DEBUG:-1") &&
                buildSh.contains("b6dbf8cb5d2abe3dbd1bfc5c7fe05fd63e3b823fc718ac4eb2f6af1dbea9e7b7"))

        println("== TestV134Model: passed=$passed failed=$failed ==")
        if (failed > 0 && System.getProperty("jvm.keepgoing") == null) kotlin.system.exitProcess(1)
    }
}
