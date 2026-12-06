package com.renamer

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * فری‌نت ساده — design language (v1.1).
 *
 * The v1.0 warm-paper/teal look is superseded by the approved
 * day/night photos (design-day.jpg / design-night.jpg): a white
 * glossy button with a purple ring in the day, a dark metallic
 * button with a glowing purple neon ring at night. Purple is the
 * accent in BOTH modes now (day #7C3EDD, night #A855F7).
 * Backgrounds are subtle vertical gradients (top → bottom).
 * GREEN / AMBER stay only for the connected / connecting button
 * states (ring + glyph turn green when connected, amber while
 * connecting — the photos show the disconnected purple state).
 */
object SimpleTheme {

    // Day: near-white cool gradient, near-black title, purple accent.
    const val DAY_BG_TOP = "#FAFBFD"
    const val DAY_BG_MID = "#F7F8FA"
    const val DAY_BG_BOTTOM = "#EFEEF3"
    const val DAY_BG = "#F7F8FA"
    const val DAY_CARD = "#FFFFFF"
    const val DAY_TEXT = "#1F2026"
    const val DAY_SUB = "#717276"
    const val DAY_STATUS = "#4A4853"
    const val DAY_LINE = "#E4E4E8"
    const val DAY_ACCENT = "#7C3EDD"
    const val DAY_ACCENT_MID = "#8A3DF0"
    const val DAY_ACCENT_SOFT = "#E5DCF9"
    // The halo colours moved to SimpleHalo (v1.3): the halo is
    // state-aware now (softer purple / amber / green per
    // state), so its colours live with its animation rules.
    // Bottom nav pill — measured from the photo (v1.3):
    // night pill #262338, active segment #3B335C, active
    // text near-white, inactive #8B8899. Day: the v1.2 light
    // pill (unchanged). v1.4: the ACTIVE segment's colour
    // follows the connection state (navActiveBgHex below) —
    // these two are only the DISCONNECTED defaults.
    const val DAY_NAV_BG = "#ECEDF2"
    const val DAY_NAV_ACTIVE_BG = "#E5DCF9"
    const val DAY_NAV_ACTIVE_TEXT = "#4F4466"
    const val DAY_NAV_INACTIVE = "#8A8A92"

    // Night: dark blue-charcoal gradient, white title, neon purple accent.
    const val NIGHT_BG_TOP = "#171A23"
    const val NIGHT_BG_MID = "#14161D"
    const val NIGHT_BG_BOTTOM = "#111217"
    const val NIGHT_BG = "#171A23"
    const val NIGHT_CARD = "#1C1D22"
    const val NIGHT_TEXT = "#F5F6FA"
    const val NIGHT_SUB = "#8A8FA3"
    const val NIGHT_STATUS = "#9B93B8"
    const val NIGHT_LINE = "#2A2C33"
    const val NIGHT_ACCENT = "#A855F7"
    const val NIGHT_ACCENT_MID = "#A855F7"
    const val NIGHT_ACCENT_SOFT = "#2E2B3D"
    const val NIGHT_NAV_BG = "#262338"
    const val NIGHT_NAV_ACTIVE_BG = "#3B335C"
    const val NIGHT_NAV_ACTIVE_TEXT = "#FFFFFF"
    const val NIGHT_NAV_INACTIVE = "#8B8899"

    // Button disc: day white gloss; night dark metallic.
    const val DAY_DISC = "#FFFFFF"
    // Night disc — measured from the EXACT photo
    // (design-night-exact.jpg, v1.3): the disc's inner
    // metal is a dark PURPLE-grey (#34324E, not the
    // neutral #1A1C22 the old photos suggested), rim a
    // touch lighter (#3A3856). The purple tint is the
    // button's own neon light on the metal.
    const val NIGHT_DISC_CENTER = "#34324E"
    const val NIGHT_DISC_RIM = "#3A3856"
    // Neon ring (night): bright core, mid glow, outer halo.
    const val NIGHT_RING_CORE = "#F0D1FF"
    const val NIGHT_RING_MID = "#A855F7"
    const val NIGHT_RING_HALO = "#7C3AED"
    // (NIGHT_HALO_BG moved to SimpleHalo with the other
    // halo colours — see DAY above.)

    const val GREEN = "#22A355"
    const val GREEN_SOFT = "#E7F6EC"
    const val AMBER = "#B7791F"
    const val RED = "#C0392B"

    /** Home title (v1.4): SMALLER (17sp, was 21sp) + a
     *  touch of letter spacing, in Vazirmatn Medium — the
     *  same bundled OFL font, now lighter and more elegant.
     *  Its colour follows the button state (titleColorHex
     *  below) and it wears a VERY thin black outline (the
     *  outline TextView behind it, 1dp FILL_AND_STROKE —
     *  ~0.5dp of black shows around each glyph).
     *  The font ships in assets/fonts (SIL OFL 1.1, see
     *  THIRD_PARTY_NOTICES). */
    const val TITLE_SIZE_SP = 17f
    const val TITLE_LETTER_SPACING = 0.03f
    const val TITLE_OUTLINE_STROKE_DP = 1
    const val TITLE_FONT_ASSET = "fonts/Vazirmatn-Medium.ttf"

    /** Home title colour by state (v1.4): the title wears
     *  the button's own colour — purple disconnected,
     *  YELLOW while connecting, GREEN connected. */
    fun titleColorHex(state: String, dark: Boolean): String = when (state) {
        "connecting" -> "#F59E0B"
        "connected" -> "#34D399"
        else -> if (dark) "#F0D1FF" else "#8A3DF0"
    }

    /** Nav active-segment colour by state (v1.4): the
     *  highlight behind the CURRENT section (خانه /
     *  تنظیمات) follows the connection state — purple
     *  disconnected (as before), PALE yellow while
     *  connecting, PALE green connected (pale/faint, like
     *  the mesh lines), in both modes. */
    fun navActiveBgHex(state: String, dark: Boolean): String = when (state) {
        "connecting" -> if (dark) "#4A3D1F" else "#F6DF9F"
        "connected" -> if (dark) "#1F4A33" else "#BDE8CE"
        else -> if (dark) "#3B335C" else "#E5DCF9"
    }

    /** Settings pane title: 18sp (v1.3) — its OWN size, NOT
     *  the home title's 17sp (v1.4). Only the settings title
     *  stays 18sp, with the rows. */
    const val SETTINGS_TITLE_SIZE_SP = 18f

    /** Bottom nav icon size (dp) — drawn vector icons. */
    const val NAV_ICON_DP = 22

    @Volatile private var cachedTitleTypeface: Typeface? = null
    private var titleTypefaceTried = false

    /** The title typeface, or null when the bundled font
     *  cannot be read (the caller keeps the default then). */
    fun titleTypeface(ctx: Context): Typeface? {
        if (titleTypefaceTried) return cachedTitleTypeface
        titleTypefaceTried = true
        cachedTitleTypeface = try {
            Typeface.createFromAsset(ctx.assets, TITLE_FONT_ASSET)
        } catch (_: Exception) { null }
        return cachedTitleTypeface
    }

    /** Dialog theme: in night mode the dialog window, title
     *  and buttons use the dark Material theme. v1.1 used
     *  the default builder, whose light window turned every
     *  dialog WHITE in night mode. */
    fun dialogTheme(ctx: Context): Int =
        if (isDark(ctx)) android.R.style.Theme_Material_Dialog
        else android.R.style.Theme_Material_Light_Dialog

    /** "day" / "night" — stored in prefs `renamer_simple`, key `theme_mode`.
     *  "auto" follows the system. Default: "auto". */
    fun mode(ctx: Context): String =
        ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
            .getString("theme_mode", "auto") ?: "auto"

    fun setMode(ctx: Context, mode: String) {
        ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
            .edit().putString("theme_mode", mode).apply()
    }

    fun isDark(ctx: Context): Boolean = when (mode(ctx)) {
        "day" -> false
        "night" -> true
        else -> (ctx.resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    }

    fun bg(ctx: Context) = if (isDark(ctx)) NIGHT_BG else DAY_BG
    fun card(ctx: Context) = if (isDark(ctx)) NIGHT_CARD else DAY_CARD
    fun text(ctx: Context) = if (isDark(ctx)) NIGHT_TEXT else DAY_TEXT
    fun sub(ctx: Context) = if (isDark(ctx)) NIGHT_SUB else DAY_SUB
    fun status(ctx: Context) = if (isDark(ctx)) NIGHT_STATUS else DAY_STATUS
    fun line(ctx: Context) = if (isDark(ctx)) NIGHT_LINE else DAY_LINE
    fun accent(ctx: Context) = if (isDark(ctx)) NIGHT_ACCENT else DAY_ACCENT
    fun accentMid(ctx: Context) = if (isDark(ctx)) NIGHT_ACCENT_MID else DAY_ACCENT_MID
    fun accentSoft(ctx: Context) = if (isDark(ctx)) NIGHT_ACCENT_SOFT else DAY_ACCENT_SOFT
    fun navBg(ctx: Context) = if (isDark(ctx)) NIGHT_NAV_BG else DAY_NAV_BG
    fun navActiveBg(ctx: Context) = if (isDark(ctx)) NIGHT_NAV_ACTIVE_BG else DAY_NAV_ACTIVE_BG
    fun navActiveText(ctx: Context) = if (isDark(ctx)) NIGHT_NAV_ACTIVE_TEXT else DAY_NAV_ACTIVE_TEXT
    fun navInactive(ctx: Context) = if (isDark(ctx)) NIGHT_NAV_INACTIVE else DAY_NAV_INACTIVE

    /** Vertical background gradient (top → bottom), per the photos. */
    fun bgDrawable(ctx: Context): GradientDrawable =
        GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, if (isDark(ctx))
            intArrayOf(
                Color.parseColor(NIGHT_BG_TOP),
                Color.parseColor(NIGHT_BG_MID),
                Color.parseColor(NIGHT_BG_BOTTOM))
        else intArrayOf(
            Color.parseColor(DAY_BG_TOP),
            Color.parseColor(DAY_BG_MID),
            Color.parseColor(DAY_BG_BOTTOM)))

    fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun sp(ctx: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, ctx.resources.displayMetrics)

    /** Flat rounded rectangle (no gradient, no shadow). */
    fun rounded(colorHex: String, radiusDp: Int, ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(ctx, radiusDp).toFloat()
        }

    /** Rounded rectangle with a thin outline. */
    fun roundedOutline(fillHex: String, strokeHex: String, radiusDp: Int, ctx: Context): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            setColor(Color.parseColor(fillHex))
            setStroke(dp(ctx, 1), Color.parseColor(strokeHex))
            cornerRadius = dp(ctx, radiusDp).toFloat()
        }

    fun textView(ctx: Context, sizeSp: Float, colorHex: String, bold: Boolean = false): TextView =
        TextView(ctx).apply {
            textSize = sizeSp
            setTextColor(Color.parseColor(colorHex))
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.CENTER
        }

    fun column(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
}
