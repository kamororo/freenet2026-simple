package com.renamer

import java.io.File

/** FreeNet2026(simple) — v1.47 pins (TestV147Model):
 *  Fix 1 — the VPN-on scan toast is one short line now: the old
 *  sentence was cut off mid-word on the phone (02:35 screenshot:
 *  «…برای اسکن دقی»). Fix: VpnScanGatePure BLOCKED_FA/EN are the
 *  short lines «اسکن غیرفعال است: VPN روشن است» / «Scan
 *  disabled: a VPN is on». Gate unchanged.
 *  Fix 2 — the method picker lost its Cancel button: the box is
 *  shorter, still dismissible by outside-tap / back (standard
 *  cancellable dialog). Fix: showMethodPicker passes
 *  showCancel = MethodPickerPure.SHOW_CANCEL_BUTTON (false);
 *  showOptionPicker gates its Cancel button on it; every other
 *  picker keeps the default (Cancel shown).
 *  Fix 3 — English audit: method rows said «وارپ» / «سایفون»
 *  in English mode, and several user-facing labels + failure
 *  texts were Persian-only. Fix: the Pure label functions take
 *  an English flag (HomeMethodLabelPure, HomeExitLabelPure,
 *  SimpleConnect.Engine, PsiphonRunMethodPure), the FA-only
 *  failure texts gained English twins (PsiphonPinLockPure,
 *  PinnedFailureTextPure, AutoLadderPure, ZeroPairFailFastPure,
 *  LastResortDialPure) routed at their call sites, and the
 *  Activity call sites pass the language through. No Persian
 *  text changed — only the missing English side was added.
 *  Fix 4 — mandatory updates: a release body line exactly
 *  `FORCE-UPDATE: true` (case-insensitive, trimmed) marks that
 *  release mandatory; absent = optional. The flag is parsed at
 *  check time (UpdateCheckPure.mandatoryFromReleaseBody) and
 *  carried on Release.mandatory — never baked into the APK, so
 *  v1.47 itself is optional (its release body carries no
 *  marker). A mandatory update shows the blocking dialog
 *  (MandatoryUpdatePure: two buttons, not cancellable); an
 *  optional update keeps the exact current dialog (three
 *  buttons, cancellable).
 *  Honest limit: the JVM suite pins the strings, specs,
 *  parser and source wiring; the rendered pixels (toast
 *  length on screen, picker height, dialog layout) and the
 *  real GitHub release body are Android / phone-only — the
 *  mandatory dialog is only exercisable on the phone once a
 *  future release carries the marker.
 *  See V147Pure.kt. */
object TestV147Model {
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
        val home = read(S + "SimpleHomeActivity.kt")
        val updater = read(S + "AppUpdater.kt")
        val psiphon = read(S + "PsiphonConnect.kt")
        val simple = read(S + "SimpleConnect.kt")
        val manifest = read("AndroidManifest.xml")

        val picker = home.substringAfter("private fun showMethodPicker()")
            .substringBefore("private fun showPsiphonMethodStep1()")
        val optionPicker = home.substringAfter("private fun showOptionPicker(")
            .substringBefore("private fun showMethodPicker()")
        val optionalFn = home.substringAfter("private fun showUpdateAvailableDialog(")
            .substringBefore("private fun showMandatoryUpdateDialog(")
        val mandatoryFn = home.substringAfter("private fun showMandatoryUpdateDialog(")
            .substringBefore("private fun openReleasePage(")

        // ---------- (0) version ----------
        check("(0) manifest bumped to 1.47 / 48",
            manifest.contains("android:versionCode=\"49\"") && manifest.contains("android:versionName=\"1.48\""))

        // ---------- (1) VPN-on scan toast: one short line ----------
        check("(1) BLOCKED strings are the exact short lines",
            VpnScanGatePure.BLOCKED_FA == "اسکن غیرفعال است: VPN روشن است" &&
                VpnScanGatePure.BLOCKED_EN == "Scan disabled: a VPN is on")
        check("(1) both lines fit a single toast line (<= 60 chars)",
            VpnScanGatePure.BLOCKED_FA.length <= 60 && VpnScanGatePure.BLOCKED_EN.length <= 60)
        check("(1) the gate is unchanged: scan stays disabled while a VPN is on",
            !VpnScanGatePure.mayScan(true) && VpnScanGatePure.mayScan(false))
        check("(1) the toast site still routes the pair through L()",
            home.contains("L(VpnScanGatePure.BLOCKED_FA, VpnScanGatePure.BLOCKED_EN)"))

        // ---------- (2) method picker: no Cancel, still cancellable ----------
        check("(2) picker spec: NO Cancel button, still cancellable",
            !MethodPickerPure.SHOW_CANCEL_BUTTON && MethodPickerPure.CANCELABLE)
        check("(2) showOptionPicker gained a showCancel flag (default true) and gates its Cancel button on it",
            optionPicker.contains("showCancel: Boolean = true") &&
                optionPicker.contains("if (cancelable && showCancel) builder.setNegativeButton(L(\"انصراف\", \"Cancel\"), null)") &&
                optionPicker.contains(".setCancelable(cancelable)"))
        check("(2) showMethodPicker passes showCancel = MethodPickerPure.SHOW_CANCEL_BUTTON (false)",
            picker.contains("showCancel = MethodPickerPure.SHOW_CANCEL_BUTTON"))
        check("(2) no other picker passes showCancel — the Psiphon steps keep the default (Cancel shown)",
            !home.substringAfter("private fun showPsiphonMethodStep1()")
                .substringBefore("private fun applyPsiphonHomePick").contains("showCancel") &&
                !home.substringAfter("private fun showCdnProviderStep2()")
                    .substringBefore("private fun applyPsiphonHomePick").contains("showCancel"))

        // ---------- (3) English audit: method labels ----------
        check("(3) label(): warp/psiphon read WARP/Psiphon in English, Persian unchanged",
            HomeMethodLabelPure.label("warp", "NL", true) == "WARP+Psiphon" &&
                HomeMethodLabelPure.label("warp", "normal", true) == "WARP" &&
                HomeMethodLabelPure.label("psiphon", "NL", true) == "Psiphon" &&
                HomeMethodLabelPure.label("warp", "NL", false) == "وارپ+سایفون" &&
                HomeMethodLabelPure.label("warp", "normal", false) == "وارپ" &&
                HomeMethodLabelPure.label("psiphon", "NL", false) == "سایفون")
        check("(3) psiphonLabel(): every branch has its English side, Persian unchanged",
            HomeMethodLabelPure.psiphonLabel("direct", "auto", true) == "WARP + Psiphon" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "akamai", true) == "Psiphon + akamai" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "fastly", true) == "Psiphon + fastly" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "bunny", true) == "Psiphon + bunny" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "cdnedge", true) == "Psiphon + edge" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "auto", true) == "Psiphon" &&
                HomeMethodLabelPure.psiphonLabel("conduit", "auto", true) == "Psiphon + conduit" &&
                // "auto" sanitises to direct (PsiphonMethodsPure
                // sanitizeMethod — pre-existing rule, unchanged).
                HomeMethodLabelPure.psiphonLabel("auto", "auto", true) == "WARP + Psiphon" &&
                HomeMethodLabelPure.psiphonLabel("direct", "auto") == "وارپ + سایفون" &&
                HomeMethodLabelPure.psiphonLabel("cdn", "akamai") == "سایفون + akamai")
        check("(3) connectingPsiphonLabel() / livePsiphonLabel(): English side, Persian unchanged",
            HomeMethodLabelPure.connectingPsiphonLabel("cdn", "fastly", true) == "Psiphon + fastly" &&
                HomeMethodLabelPure.connectingPsiphonLabel("direct", "auto", true) == "WARP + Psiphon" &&
                HomeMethodLabelPure.connectingPsiphonLabel("auto", "fastly", true) == "Psiphon" &&
                HomeMethodLabelPure.livePsiphonLabel("cdn", "Akamai", "fastly", true) == "Psiphon + akamai" &&
                HomeMethodLabelPure.livePsiphonLabel("cdn", "CDN edge IP", "akamai", true) == "Psiphon + edge" &&
                HomeMethodLabelPure.livePsiphonLabel("direct", "", "auto", true) == "WARP + Psiphon" &&
                HomeMethodLabelPure.livePsiphonLabel("conduit", "Akamai", "akamai", true) == "Psiphon + conduit" &&
                HomeMethodLabelPure.livePsiphonLabel("auto", "", "auto", true) == "WARP + Psiphon" &&
                HomeMethodLabelPure.livePsiphonLabel("cdn", "", "fastly", true) == "Psiphon + fastly" &&
                HomeMethodLabelPure.livePsiphonLabel("cdn", "Akamai", "fastly") == "سایفون + akamai" &&
                HomeMethodLabelPure.livePsiphonLabel("conduit", "Akamai", "akamai") == "سایفون + conduit")
        check("(3) pickedPsiphonLabel(): conduit + fallback read English, Persian unchanged",
            HomeMethodLabelPure.pickedPsiphonLabel("conduit", "auto", true) == "Psiphon + conduit" &&
                HomeMethodLabelPure.pickedPsiphonLabel("auto", "auto", true) == "Psiphon" &&
                HomeMethodLabelPure.pickedPsiphonLabel("direct", "auto", true) == "Psiphon — direct" &&
                HomeMethodLabelPure.pickedPsiphonLabel("conduit", "auto", false) == "سایفون + conduit" &&
                HomeMethodLabelPure.pickedPsiphonLabel("auto", "auto", false) == "سایفون")
        check("(3) HomeExitLabelPure: auto-connected line reads English, Persian unchanged",
            HomeExitLabelPure.label(true, "auto", "🇺🇸", "United States", "خودکار", true) ==
                "Automatically connected to 🇺🇸 United States" &&
                HomeExitLabelPure.label(true, "auto", "🇺🇸", "United States", "خودکار") ==
                "به‌صورت خودکار به 🇺🇸 United States متصل شد" &&
                HomeExitLabelPure.label(true, "US", "🇺🇸", "United States", "🇺🇸 United States", true) ==
                "🇺🇸 United States")
        val enLabelFn = simple.substringAfter("fun enLabel(): String = when (this) {").substringBefore("}")
        check("(3) Engine labels: enLabel is WARP/Psiphon, faLabel unchanged (source pin — Engine lives in SimpleConnect.kt)",
            enLabelFn.contains("WARP -> \"WARP\"") && enLabelFn.contains("PSIPHON -> \"Psiphon\"") &&
                simple.contains("fun faLabel(): String = when (this) {") &&
                simple.substringAfter("fun faLabel(): String = when (this) {").substringBefore("}")
                    .contains("WARP -> \"وارپ\"") &&
                home.contains("boxMethod.text = if (AppLanguage.isEnglish(ctx)) live.enLabel() else live.faLabel()"))
        check("(3) summaryLabel(): direct reads \"Direct\" in English, «مستقیم» in Persian",
            PsiphonRunMethodPure.summaryLabel("direct", true) == "Direct" &&
                PsiphonRunMethodPure.summaryLabel("direct") == "مستقیم" &&
                PsiphonRunMethodPure.summaryLabel("cdn", true) == "CDN fronting")

        // ---------- (3) English audit: failure texts ----------
        check("(3) pinnedFailureUserTextEn names the provider and says no rotation",
            PsiphonPinLockPure.pinnedFailureUserTextEn("akamai").contains("Akamai") &&
                PsiphonPinLockPure.pinnedFailureUserTextEn("akamai").contains("no other provider will be tried") &&
                PsiphonPinLockPure.pinnedFailureUserText("akamai").contains("سراغ ارائه‌دهندهٔ دیگری نمی‌رود"))
        check("(3) PinnedFailureTextPure.userTextEn: single-server + fallback branches",
            PinnedFailureTextPure.userTextEn("bunny", PsiphonRotationPure.FAIL_SINGLE_SERVER)
                .contains("server-side problem") &&
                PinnedFailureTextPure.userTextEn("akamai", "other")
                .contains("no other provider will be tried") &&
                PinnedFailureTextPure.userText("bunny", PsiphonRotationPure.FAIL_SINGLE_SERVER)
                .contains("این مشکل از سمت سرور است"))
        check("(3) AutoLadder failureUserTextEn names the location + tried steps",
            AutoLadderPure.failureUserTextEn("NL", emptyList()).contains("Auto connect with location NL failed") &&
                AutoLadderPure.failureUserTextEn("", emptyList()).contains("no step (no suitable server)") &&
                AutoLadderPure.failureUserTextFa("NL", emptyList()).contains("اتصال خودکار با لوکیشن NL وصل نشد"))
        check("(3) ZeroPairFailFastPure + LastResortDialPure English twins",
            ZeroPairFailFastPure.pinnedMessageEn("Akamai").contains("No verified edge IP for Akamai") &&
                ZeroPairFailFastPure.autoMessageEn().contains("No verified edge IP for any CDN") &&
                LastResortDialPure.lastResortMessageEn("Akamai")
                    .contains("one last attempt with plain DNS (10 seconds)") &&
                ZeroPairFailFastPure.pinnedMessageFa("Akamai").contains("اسکن را اجرا کن") &&
                LastResortDialPure.lastResortMessageFa("Akamai").contains("تلاش آخر"))

        // ---------- (3) English audit: sweep — no bare Persian method literal left in the picker ----------
        check("(3) sweep: every «وارپ» / «سایفون» literal in showMethodPicker sits inside an L() call",
            picker.split("\"وارپ\"").size - 1 == picker.split("L(\"وارپ\", \"WARP\")").size - 1 &&
                picker.split("\"سایفون\"").size - 1 == picker.split("L(\"سایفون\", \"Psiphon\")").size - 1 &&
                picker.contains("arrayOf(L(\"خودکار\", \"Automatic\"), L(\"وارپ\", \"WARP\"), L(\"سایفون\", \"Psiphon\"))"))
        check("(3) wiring: the live WARP label, the info-box method and the exit label all pass the language through",
            home.contains("QuickConnect.M_WARP -> L(\"وارپ\", \"WARP\")") &&
                home.contains("boxMethod.text = if (AppLanguage.isEnglish(ctx)) live.enLabel() else live.faLabel()") &&
                home.contains("HomeExitLabelPure.label(\n                connected, homeExit(ctx), flag, country, exitLabel(homeExit(ctx)), AppLanguage.isEnglish(ctx))") &&
                home.contains("HomeExitLabelPure.label(true, homeExit(ctx), flag, country ?: \"\", \"—\", AppLanguage.isEnglish(ctx))") &&
                home.contains("HomeMethodLabelPure.livePsiphonLabel(storedMethod, livePart, pickedProvider, AppLanguage.isEnglish(ctx))") &&
                home.contains("HomeMethodLabelPure.connectingPsiphonLabel(storedMethod, pickedProvider, AppLanguage.isEnglish(ctx))"))
        check("(3) wiring: the failure texts are routed through v2rayT at their call sites",
            psiphon.contains("PsiphonPinLockPure.pinnedFailureUserTextEn(provider)") &&
                psiphon.contains("PinnedFailureTextPure.userTextEn(provider, kind)") &&
                psiphon.contains("AutoLadderPure.failureUserTextEn(r, results.filter") &&
                psiphon.contains("ZeroPairFailFastPure.pinnedMessageEn(display)") &&
                psiphon.contains("LastResortDialPure.lastResortMessageEn(display)") &&
                psiphon.contains("Bunny has no servers in the server list") &&
                psiphon.contains("No server or separate edge IP found for") &&
                simple.contains("onProgress = { fa, en -> try { onStatus(AppLanguage.v2rayT(ctx, fa, en)) }"))

        // ---------- (4) mandatory marker parsing ----------
        check("(4) marker present → mandatory",
            UpdateCheckPure.mandatoryFromReleaseBody("v1.48 notes\nFORCE-UPDATE: true\nSHA-256: abc"))
        check("(4) marker absent → optional (default)",
            !UpdateCheckPure.mandatoryFromReleaseBody("v1.48 notes\nSHA-256: abc") &&
                !UpdateCheckPure.mandatoryFromReleaseBody(null) &&
                !UpdateCheckPure.mandatoryFromReleaseBody("") &&
                !UpdateCheckPure.mandatoryFromReleaseBody("   \n  "))
        check("(4) case variants: \"force-update: TRUE\" / \"Force-Update: True\" count",
            UpdateCheckPure.mandatoryFromReleaseBody("force-update: TRUE") &&
                UpdateCheckPure.mandatoryFromReleaseBody("Force-Update: True"))
        check("(4) whitespace variants: surrounding spaces + no space after the colon count",
            UpdateCheckPure.mandatoryFromReleaseBody("  FORCE-UPDATE: true  ") &&
                UpdateCheckPure.mandatoryFromReleaseBody("FORCE-UPDATE:true"))
        check("(4) marker false → optional; a longer sentence is not a marker",
            !UpdateCheckPure.mandatoryFromReleaseBody("FORCE-UPDATE: false") &&
                !UpdateCheckPure.mandatoryFromReleaseBody("FORCE-UPDATE: true for everyone, please update") &&
                !UpdateCheckPure.mandatoryFromReleaseBody("please set FORCE-UPDATE: true in the body") &&
                !UpdateCheckPure.mandatoryFromReleaseBody("FORCE-UPDATE: trueish"))
        check("(4) Release.mandatory defaults to false and carries true when set",
            !UpdateCheckPure.Release("v1.47", "1.47", "https://example.invalid", null).mandatory &&
                UpdateCheckPure.Release("v1.48", "1.48", "https://example.invalid", null, mandatory = true).mandatory)
        check("(4) wiring: the API check parses the body marker into the Release; the fallback has no body (absent = optional)",
            updater.contains("UpdateCheckPure.mandatoryFromReleaseBody(json.optString(\"body\", \"\"))") &&
                updater.contains("mandatory stays false (absent"))

        // ---------- (4) mandatory dialog spec ----------
        check("(4) mandatory spec: exact FA+EN message, exact button labels, 2 buttons, NOT cancellable",
            MandatoryUpdatePure.MESSAGE_FA == "برای ادامه استفاده از برنامه باید نسخه جدید برنامه را دانلود و نصب بکنید" &&
                MandatoryUpdatePure.MESSAGE_EN == "To continue using the app, you must download and install the new version." &&
                MandatoryUpdatePure.DOWNLOAD_FA == "دانلود" && MandatoryUpdatePure.DOWNLOAD_EN == "Download" &&
                MandatoryUpdatePure.GITHUB_FA == "دانلود از گیت‌هاب" && MandatoryUpdatePure.GITHUB_EN == "Download from GitHub" &&
                MandatoryUpdatePure.BUTTON_COUNT == 2 && !MandatoryUpdatePure.CANCELABLE)
        check("(4) optional spec unchanged: 3 buttons, cancellable",
            MandatoryUpdatePure.OPTIONAL_BUTTON_COUNT == 3 && MandatoryUpdatePure.OPTIONAL_CANCELABLE)
        check("(4) wiring: the available-update dialog branches on release.mandatory",
            optionalFn.contains("if (release.mandatory)") &&
                optionalFn.contains("showMandatoryUpdateDialog(release)"))
        check("(4) wiring: the mandatory dialog is non-cancellable, has exactly the two buttons and NO Cancel",
            mandatoryFn.contains(".setCancelable(MandatoryUpdatePure.CANCELABLE)") &&
                mandatoryFn.contains("dialog.setCancelable(MandatoryUpdatePure.CANCELABLE)") &&
                mandatoryFn.contains("dialog.setCanceledOnTouchOutside(false)") &&
                mandatoryFn.contains("L(MandatoryUpdatePure.DOWNLOAD_FA, MandatoryUpdatePure.DOWNLOAD_EN)") &&
                mandatoryFn.contains("L(MandatoryUpdatePure.GITHUB_FA, MandatoryUpdatePure.GITHUB_EN)") &&
                mandatoryFn.contains("L(MandatoryUpdatePure.MESSAGE_FA, MandatoryUpdatePure.MESSAGE_EN)") &&
                !mandatoryFn.contains("setNegativeButton") &&
                mandatoryFn.contains("AppUpdater.startDownload(ctx, release)") &&
                mandatoryFn.contains("openReleasePage(release)"))
        check("(4) wiring: the optional dialog is UNCHANGED — three buttons incl. Cancel, still dismissible",
            optionalFn.contains(".setNegativeButton(L(\"لغو\", \"Cancel\"), null)") &&
                optionalFn.contains(".setPositiveButton(L(\"دانلود\", \"Download\"))") &&
                optionalFn.contains(".setNeutralButton(L(\"دانلود از گیت‌هاب\", \"Download from GitHub\"))") &&
                !optionalFn.contains("setCancelable(false)"))
        check("(4) wiring: an unresolved mandatory release re-shows (dismiss hooks + onResume + download guard)",
            home.contains("mandatoryPendingRelease = release") &&
                home.contains("private fun maybeShowMandatoryDialog()") &&
                home.contains("AppUpdater.state.phase == AppUpdater.Phase.DOWNLOADING") &&
                home.contains("root.postDelayed({ maybeShowMandatoryDialog() }, 500)") &&
                home.substringAfter("override fun onResume()").substringBefore("override fun onPause()")
                    .contains("maybeShowMandatoryDialog()"))

        println("== TestV147Model: $passed passed, $failed failed ==")
        if (failed > 0) kotlin.system.exitProcess(1)
    }
}
