package com.renamer

/**
 * Home "روش اتصال" (method) box display label — v1.17 item 1(b).
 *
 * Rule (user order): when the method is WARP and a COUNTRY (not "normal")
 * is picked, the home method box must DISPLAY "وارپ+سایفون" — the pick
 * means the connect will be a WARP -> Psiphon chain. When the box is
 * TAPPED the picker still offers ONLY خودکار / وارپ / سایفون
 * (showMethodPicker — no "وارپ+سایفون" option is ever added).
 *
 * A country pick is any exit value other than "normal" and "auto":
 * "auto" is the Psiphon/auto default (no country picked), "normal" is
 * the WARP default (no country picked). A stale "auto" under WARP
 * therefore still displays plain "وارپ".
 *
 * The method/exit literals mirror SimpleConnect.METHOD_WARP /
 * METHOD_PSIPHON / HOME_EXIT_NORMAL / HOME_EXIT_AUTO (this file is
 * pure and cannot import the Android classes).
 * v1.47 (item 3, English audit): every label takes an
 * [english] flag now — in English mode the method names read
 * «WARP» / «Psiphon» (never «وارپ» / «سایفون»). The Persian
 * text is byte-identical; only the missing English side was
 * added. The [english] parameters default to false, so the
 * older FA pins keep passing unchanged.
 */
object HomeMethodLabelPure {
    fun label(method: String, exit: String, english: Boolean): String = when (method.trim()) {
        "warp" -> if (isCountryPick(exit)) (if (english) "WARP+Psiphon" else "وارپ+سایفون")
            else (if (english) "WARP" else "وارپ")
        "psiphon" -> if (english) "Psiphon" else "سایفون"
        else -> if (english) "Automatic" else "خودکار"
    }

    /** True when [exit] names a concrete country (a chain pick). */
    fun isCountryPick(exit: String): Boolean {
        val e = exit.trim()
        return e.isNotEmpty() && e != "normal" && e != "auto"
    }

    // ---------- v1.21: the Psiphon method box with sub-method + provider ----------
    //
    // User order 2026-12-06 ~13:19: the box must name the live
    // path, never «وارپ + سایفون» for a CDN-fronted tunnel:
    //   direct  -> «وارپ + سایفون» (the only chained path)
    //   cdn     -> «سایفون + akamai» / «سایفون + bunny» /
    //              «سایفون + fastly» / «سایفون + edge»
    //              (lowercase provider names, exactly as ordered)
    //   conduit -> «سایفون + conduit»
    // A cdn pick of "auto" names no provider, so it renders
    // plain «سایفون» until the live provider is known.
    /** The method-box label for a Psiphon run from its picked
     *  sub-method + provider (used while CONNECTING, when the
     *  live provider is not known yet). */
    fun psiphonLabel(subMethod: String, provider: String, english: Boolean = false): String =
        when (PsiphonMethodsPure.sanitizeMethod(subMethod)) {
            PsiphonMethodsPure.METHOD_DIRECT -> if (english) "WARP + Psiphon" else "وارپ + سایفون"
            PsiphonMethodsPure.METHOD_CDN -> when (PsiphonMethodsPure.sanitizeCdnProvider(provider)) {
                PsiphonMethodsPure.CDN_AKAMAI -> if (english) "Psiphon + akamai" else "سایفون + akamai"
                PsiphonMethodsPure.CDN_FASTLY -> if (english) "Psiphon + fastly" else "سایفون + fastly"
                PsiphonMethodsPure.CDN_BUNNY -> if (english) "Psiphon + bunny" else "سایفون + bunny"
                PsiphonMethodsPure.CDN_EDGE -> if (english) "Psiphon + edge" else "سایفون + edge"
                else -> if (english) "Psiphon" else "سایفون"
            }
            PsiphonMethodsPure.METHOD_CONDUIT -> if (english) "Psiphon + conduit" else "سایفون + conduit"
            else -> if (english) "Psiphon" else "سایفون"
        }

    /** The method-box label while a Psiphon connect is in
     *  flight: the PICKED provider (stored method + provider).
     *  A stored "auto" method has no single honest label — the
     *  test tries direct first, then cdn — so it renders plain
     *  «سایفون» until the live provider lands. */
    fun connectingPsiphonLabel(storedMethod: String, pickedProvider: String, english: Boolean = false): String {
        val m = storedMethod.trim().lowercase()
        return when (m) {
            PsiphonMethodsPure.METHOD_DIRECT,
            PsiphonMethodsPure.METHOD_CDN,
            PsiphonMethodsPure.METHOD_CONDUIT -> psiphonLabel(m, pickedProvider, english)
            else -> if (english) "Psiphon" else "سایفون"
        }
    }

    /** The method-box label for a CONNECTED Psiphon session:
     *  the LIVE provider wins over the pick. [livePart] is the
     *  status file's part 3 (ConnectTracePure.frontingPartName:
     *  "Akamai" / "Fastly" / "Bunny" / "CDN edge IP" / "" when
     *  the dial was not fronted). A blank part means the dial
     *  was direct — «وارپ + سایفون» — unless the stored method
     *  is cdn, where the pick is the fallback; conduit never
     *  renders a provider, whatever the part says. */
    fun livePsiphonLabel(storedMethod: String, livePart: String, pickedProvider: String, english: Boolean = false): String {
        val m = storedMethod.trim().lowercase()
        if (m == PsiphonMethodsPure.METHOD_CONDUIT) return if (english) "Psiphon + conduit" else "سایفون + conduit"
        if (m == PsiphonMethodsPure.METHOD_DIRECT) return if (english) "WARP + Psiphon" else "وارپ + سایفون"
        return when (livePart.trim()) {
            "Akamai" -> if (english) "Psiphon + akamai" else "سایفون + akamai"
            "Fastly" -> if (english) "Psiphon + fastly" else "سایفون + fastly"
            "Bunny" -> if (english) "Psiphon + bunny" else "سایفون + bunny"
            "CDN edge IP" -> if (english) "Psiphon + edge" else "سایفون + edge"
            "" -> if (m == PsiphonMethodsPure.METHOD_CDN) psiphonLabel("cdn", pickedProvider, english)
            else if (english) "WARP + Psiphon" else "وارپ + سایفون"
            else -> if (english) "Psiphon" else "سایفون"
        }
    }

    /** v1.34: the method-box label for a Psiphon pick AT REST
     *  (disconnected, not connecting): the STORED sub-method +
     *  provider, so the box shows what the next tap will dial.
     *  direct → «سایفون — مستقیم» / "Psiphon — direct";
     *  cdn + provider → «سایفون — CDN fronting (Fastly)» (auto →
     *  «خودکار» / "auto"); conduit → «سایفون + conduit»;
     *  auto (the meta-method) → plain «سایفون» (no single honest
     *  label — the auto test tries direct first, then cdn). */
    fun pickedPsiphonLabel(subMethod: String, provider: String, english: Boolean): String {
        val m = PsiphonMethodsPure.sanitizeMethodOrAuto(subMethod)
        return when (m) {
            PsiphonMethodsPure.METHOD_DIRECT -> if (english) "Psiphon — direct" else "سایفون — مستقیم"
            PsiphonMethodsPure.METHOD_CDN -> {
                val p = PsiphonMethodsPure.sanitizeCdnProvider(provider)
                val name = if (p == PsiphonMethodsPure.CDN_AUTO) (if (english) "auto" else "خودکار")
                else PsiphonMethodsPure.providerDisplayName(p)
                if (english) "Psiphon — CDN fronting ($name)" else "سایفون — CDN fronting ($name)"
            }
            PsiphonMethodsPure.METHOD_CONDUIT -> if (english) "Psiphon + conduit" else "سایفون + conduit"
            else -> if (english) "Psiphon" else "سایفون"
        }
    }
}
