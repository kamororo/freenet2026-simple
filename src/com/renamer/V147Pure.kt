// SPDX-License-Identifier: MIT
package com.renamer

/**
 * v1.47 pure models.
 *
 * Four fixes, all driven by the user's phone screenshots
 * (2026-12-09 02:35–02:43 Tehran, v1.46 on the phone):
 *
 * Fix 1 — VPN-ON SCAN TOAST TRUNCATED. The toast shown when the
 * Psiphon magnifier (scan) is tapped while a VPN is on was cut
 * off mid-sentence. Fix: the VpnScanGatePure BLOCKED strings
 * (V129Pure) are now one short line in both languages
 * («اسکن غیرفعال است: VPN روشن است» / «Scan disabled: a VPN
 * is on»). The gate is unchanged — only the message.
 * What the JVM suite CAN pin: the exact strings and their
 * length (one toast line). What it CANNOT pin: the rendered
 * pixels — only the phone settles that the toast shows in full.
 *
 * Fix 2 — METHOD PICKER CANCEL REMOVED. showMethodPicker's box
 * carried an «انصراف» / «Cancel» button at the bottom (from
 * showOptionPicker's generic cancelable path). Fix: the method
 * picker no longer shows it ([MethodPickerPure.SHOW_CANCEL_BUTTON]
 * = false); the picker stays dismissible by outside-tap and by
 * back ([MethodPickerPure.CANCELABLE] = true — the standard
 * cancellable dialog). Every other picker is unchanged: they
 * still pass the showOptionPicker default (Cancel shown).
 * What the JVM suite CAN pin: this spec, and by source-text
 * wiring that showMethodPicker passes it and showOptionPicker
 * gates its Cancel button on it. What it CANNOT pin: the
 * rendered box height — only the phone screenshot settles it.
 *
 * Fix 3 — ENGLISH AUDIT. Method rows still said «وارپ» /
 * «سایفون» in English mode, and several user-facing labels and
 * failure texts were Persian-only. Fix: the Pure label
 * functions take an English flag now (HomeMethodLabelPure,
 * HomeExitLabelPure, SimpleConnect.Engine, PsiphonRunMethodPure)
 * and the FA-only failure texts gained English twins
 * (PsiphonPinLockPure, PinnedFailureTextPure, AutoLadderPure,
 * ZeroPairFailFastPure, LastResortDialPure) routed at their
 * call sites. No Persian text changed — only the missing
 * English side was added.
 * What the JVM suite CAN pin: the English rendering of every
 * string touched. What it CANNOT pin: the rendered UI — only
 * the phone settles that every row reads English.
 *
 * Fix 4 — MANDATORY UPDATES. A release body line exactly
 * `FORCE-UPDATE: true` (case-insensitive, trimmed) marks that
 * release mandatory; absent = optional. The flag is parsed
 * from the release body at check time (UpdateCheckPure
 * [UpdateCheckPure.mandatoryFromReleaseBody]) and carried on
 * [UpdateCheckPure.Release.mandatory] — it is NEVER baked
 * into the APK, so v1.47 itself is optional (its release body
 * carries no marker, per the user's 2026-12-09 choice) and a
 * future release becomes mandatory by its own body line. A
 * mandatory update shows [MandatoryUpdatePure]'s blocking
 * dialog (two buttons, not cancellable); an optional update
 * keeps the exact current dialog (three buttons, cancellable).
 * What the JVM suite CAN pin: the marker parsing (present /
 * absent / case / whitespace / false variants), the dialog
 * specs, and by source-text wiring that the Activity branches
 * on release.mandatory. What it CANNOT pin: the real GitHub
 * release body, or the rendered dialog — the mandatory dialog
 * is only exercisable on the phone once a future release
 * carries the marker.
 */

/** v1.47 (item 2): the connection-method picker's Cancel spec. */
object MethodPickerPure {

    /** The method picker shows NO Cancel button (the box is shorter). */
    const val SHOW_CANCEL_BUTTON = false

    /** …but it stays a standard cancellable dialog: an outside
     *  tap and the back button still dismiss it. */
    const val CANCELABLE = true
}

/** v1.47 (item 4): the mandatory-update dialog spec. */
object MandatoryUpdatePure {

    /** The blocking message — exact wording, both languages. */
    const val MESSAGE_FA = "برای ادامه استفاده از برنامه باید نسخه جدید برنامه را دانلود و نصب بکنید"
    const val MESSAGE_EN = "To continue using the app, you must download and install the new version."

    /** Button 1: the in-app download. */
    const val DOWNLOAD_FA = "دانلود"
    const val DOWNLOAD_EN = "Download"

    /** Button 2: the release page in the browser. */
    const val GITHUB_FA = "دانلود از گیت‌هاب"
    const val GITHUB_EN = "Download from GitHub"

    /** Exactly two buttons — there is NO Cancel button. */
    const val BUTTON_COUNT = 2

    /** NOT cancellable: no outside-tap dismiss, back must not close it. */
    const val CANCELABLE = false

    /** The optional dialog, unchanged: three buttons, dismissible. */
    const val OPTIONAL_BUTTON_COUNT = 3
    const val OPTIONAL_CANCELABLE = true
}
