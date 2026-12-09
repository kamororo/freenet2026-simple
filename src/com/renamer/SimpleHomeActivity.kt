package com.renamer

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableString
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * فری‌نت ساده — home + settings, ONE screen (v1.4).
 *
 * ONE design only (Theme 2 + the Settings «تم» section are
 * DELETED, user order): the EXACT purple photo
 * (design-night-exact.jpg) — deep dark-purple mesh (plexus)
 * background; ONE thin neon ring close to the disc; «متصل
 * نیست» + a red dot. Day: the same texture, only the
 * background is light. The two long wave ribbons are deleted
 * too (two long ugly lines).
 *
 * STATE RULE: the button + halo + mesh + title + nav colours
 * follow the state — disconnected PURPLE NEON (paler, softer
 * purple halos), connecting AMBER/YELLOW, connected GREEN —
 * with smooth 600 ms transitions, in BOTH modes and BOTH
 * panes (home + settings share the drawn background). The
 * title wears the button's own colour with a hairline black
 * outline; the nav highlight sits behind the CURRENT section
 * (خانه / تنظیمات) in the state's paler colour.
 *
 * The button is drawn from SimpleHomeGeometry: the whole
 * composition fits INSIDE the 300dp view (transparent
 * background), the glyph gap is at the TOP, and the halo is
 * a SLOW animated arc (14 s per turn, SimpleHalo) + a
 * breathing glow. The glyph is 40% SMALLER than v1.3
 * (0.6 × — only the icon inside the disc, not the button).
 * The nav uses DRAWN home/gear icons (vector drawables).
 * Home and Settings are TWO PANES of this one screen (280ms
 * slide, Back reverses). Title is 17sp Vazirmatn Medium
 * (smaller + more beautiful than v1.3's 21sp), tappable →
 * the Telegram channel. No subtitle line.
 * All dialogs use the night palette in night mode.
 * Settings rows are compact two-line cards (v1.3), with NO
 * chevrons (v1.4).
 *
 * v1.3 fixes (device defects, 2026-12-04):
 * - INSTANT CANCEL: tapping the button mid-connect resets
 *   the UI to disconnected AT ONCE (no «در حال لغو…» wait);
 *   the teardown runs on a worker thread.
 * - Settings rows are compact (15sp/12sp, tighter cards).
 * - v2ray is REMOVED entirely (methods: خودکار/وارپ/سایفون).
 * - Theme labels are شب / روز / خودکار (not تیره / روشن);
 *   the Settings pickers are beautiful custom option rows.
 * - The nav gear is a PROPER gear (teeth attached to the
 *   ring + centre hole) — v1.2's floated like a sun.
 *
 * Connected state: ring + glyph turn GREEN when connected
 * and AMBER while connecting.
 *
 * First launch shows a language picker (فارسی / English)
 * BEFORE anything else; English flips the layout RTL→LTR.
 * The connected box is a structured card (country row +
 * method chip + a 3-cell stats row), same data sources as
 * v1.0 — tunnel exit country only, never the direct IP.
 * Its speeds come from the app UID's live traffic counters
 * (VpnNotification.currentSpeedsKbps) — the TUN counters
 * never move for these engines (the app's own traffic is
 * disallowed from its own VPN), which is why v1.1 showed
 * only the ping and "—" for up/down.
 */
class SimpleHomeActivity : Activity() {

    private lateinit var root: LinearLayout
    private lateinit var paneHost: FrameLayout
    private lateinit var homePane: LinearLayout
    private lateinit var settingsPane: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var titleOutlineView: TextView
    private lateinit var powerButton: PowerButtonView
    private lateinit var statusView: TextView
    private lateinit var boxCard: LinearLayout
    private lateinit var boxCountry: TextView
    private lateinit var boxMethod: TextView
    private lateinit var boxPing: TextView
    private lateinit var boxDown: TextView
    private lateinit var boxUp: TextView
    // v1.14 — home method + exit boxes (the v1.9 chain card is
    // REMOVED). v1.15: BOTH boxes are collapsed summary cards in
    // ONE horizontal row (boxesRow) — each shows only its current
    // pick; tapping one opens its popup (showMethodPicker /
    // showHomeExitPicker). Both share the HOME_BOX_* constants —
    // same margins, padding, corner radius (pinned in
    // TestV115Home).
    private lateinit var boxesRow: LinearLayout
    private lateinit var methodBox: LinearLayout
    private lateinit var homeMethodValue: TextView
    private lateinit var exitBox: LinearLayout
    private lateinit var exitValue: TextView
    // v1.14 — first-run progress card (shown while a connect is
    // in progress and SimpleConnect.firstRunState is warp/scan/
    // pick); hidden when the state becomes "done" or "".
    private lateinit var firstRunCard: LinearLayout
    private lateinit var firstRunLabel: TextView
    private var firstRunPoll: Runnable? = null
    private lateinit var navPill: LinearLayout
    private lateinit var navHomeSeg: LinearLayout
    private lateinit var navSettingsSeg: LinearLayout
    private lateinit var navHomeIcon: ImageView
    private lateinit var navSettingsIcon: ImageView
    private lateinit var navHomeText: TextView
    private lateinit var navSettingsText: TextView

    // Settings pane rows (two-line cards: title above, value below).
    private lateinit var settingsTitleView: TextView
    private lateinit var perAppValue: TextView
    private lateinit var languageValue: TextView
    private lateinit var themeValue: TextView
    /** v1.9 — the Psiphon settings row's value view. */
    private lateinit var psiphonValue: TextView
    private val settingsRowTitles = mutableListOf<TextView>()
    private val settingsRowValues = mutableListOf<TextView>()

    // Status row: the status text + its state dot, plain
    // (dot first, then the text — the photo). The dot's
    // colour follows the state (red / amber / green).
    private lateinit var statusRow: LinearLayout
    private lateinit var statusDotView: View
    // The drawn home background (mesh only — the waves are
    // deleted in v1.4).
    private var homeBg: HomeBackgroundDrawable? = null
    private var currentBgDark = false
    private var currentBgState = ""

    // Connect generation: bumped on every tap / connect
    // start. A worker result whose generation no longer
    // matches is STALE (the user cancelled or tapped again)
    // and must never touch the UI.
    private var connectGen = 0

    // Eased button/dot/title/nav colours (current frame
    // values; the targets come from the state — see
    // applyStateColours). Empty means "not painted yet" —
    // the first apply sets them directly, no animation from
    // nowhere.
    private var currentRingHex = "#F0D1FF"
    private var currentRingMidHex = "#A855F7"
    private var currentHaloHex = "#4A3585"
    private var statusDotHex = "#DD666A"
    private var currentTitleHex = ""
    private var currentNavHex = ""
    private var colorAnimator: ValueAnimator? = null
    private var dotAnimator: ValueAnimator? = null

    private val handler = Handler(Looper.getMainLooper())
    private var busy = false
    /** v1.25 (item 2a) — the auto-prep message is showing on the
     *  status line («اتصال بار اول کمی زمانبر هست، صبر کنید»).
     *  While true, refreshState()/boxTick must NOT overwrite the
     *  status with «متصل نیست». Cleared when prep completes
     *  (dismiss), when a connect starts (the tap supersedes it),
     *  or when a session comes up. */
    private var prepMessageShowing = false
    /** v1.19 (audit BUG-51c/BUG-52): the DISCONNECTING state —
     *  distinct from busy. While true, power taps are IGNORED
     *  entirely (never the cancel branch, never a second
     *  disconnect). Cleared only when the stop is PROVEN (or
     *  proven-failed); the button goes off only then. */
    @Volatile private var disconnecting = false
    /** v1.28 (item 9): the user tapped disconnect — the UI already
     *  shows «متصل نیست» while the proven stop finishes on a worker
     *  (DisconnectUiPure.state). A connect tap meanwhile is queued
     *  and starts the moment the teardown ends. */
    @Volatile private var teardownInBackground = false
    private var connectQueuedAfterTeardown = false
    /** v1.19 (audit BUG-27): true between the VPN-permission
     *  intent and its result — a second tap / a stale result
     *  can never start a connect over a live one. */
    @Volatile private var permissionPending = false
    /** v1.19 (user item 7): the last non-zero (down, up) pair
     *  + when it was seen — one quiet 2 s window must not
     *  print "· KB/s" (a Persian zero) while traffic flows. */
    @Volatile private var heldSpeeds: Pair<Long, Long>? = null
    @Volatile private var heldSpeedsAtMs: Long = 0L
    private var boxTick: Runnable? = null
    private var appliedLang: String? = null

    private enum class Pane { HOME, SETTINGS }
    private var currentPane = Pane.HOME

    companion object {
        private const val REQ_VPN_PERMISSION = 601
        private const val TELEGRAM_URL = "https://t.me/internet_azad_2026"
        const val EXTRA_SHOW_SETTINGS = "show_settings"
        private const val KEY_PANE = "pane"
        /** v1.7 — dialog geometry: side margin and corner
         *  radius, in dp (see widenDialog). */
        const val DIALOG_SIDE_MARGIN_DP = 16
        const val DIALOG_RADIUS_DP = 20
        /** v1.14 — home method/exit boxes: ONE shared set of
         *  dimensions (the old chain card's card style: radius
         *  14, padding 14/10, side margins 8; the method box
         *  sits 12dp below the button). The exit box uses the
         *  SAME constants — the two boxes are identical in size
         *  (pinned in TestV114Home). */
        const val HOME_BOX_TOP_MARGIN_DP = 12
        const val HOME_BOX_SIDE_MARGIN_DP = 8
        const val HOME_BOX_PADDING_H_DP = 14
        const val HOME_BOX_PADDING_V_DP = 10
        const val HOME_BOX_RADIUS_DP = 14
        /** v1.14 — home prefs ("renamer_simple"): the method
         *  box pick ("auto" / "warp" / "psiphon", default
         *  "auto") and the exit pick ("auto" / "normal" / ISO
         *  country code). v1.17 (item 7): the home method box
         *  is the ONLY reader/writer of "home_method" — the
         *  settings «روش اتصال» row is removed. */
        const val PREF_HOME_METHOD = "home_method"
        const val PREF_HOME_EXIT = "home_exit"
        const val HOME_EXIT_AUTO = "auto"
        const val HOME_EXIT_NORMAL = "normal"
    }

    private fun L(fa: String, en: String): String = AppLanguage.t(this, fa, en)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // v1.19 (audit BUG-23): the crash catcher, FIRST — a
        // main-process crash (the cNBB 04:08:55 relaunch) left
        // no record before this.
        try { CrashCatcher.install(this) } catch (_: Exception) {}
        // v1.19 (audit BUG-03): a heartbeat that survived a
        // crash is a false green for up to 45 s. If the
        // :psiphon service is NOT running, its heartbeat +
        // connected| row are stale — clear them before the
        // first refreshState() reads them. (A live service
        // re-touches the heartbeat within 20 s, so this never
        // clears a real session.)
        try {
            val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
            val running = am?.getRunningServices(Int.MAX_VALUE)?.any {
                it.service.className == PsiphonVpnService::class.java.name
            } == true
            if (!running) {
                try { PsiphonConnect.deleteHeartbeat(this) } catch (_: Exception) {}
                val status = try { PsiphonConnect.status(this) } catch (_: Exception) { "" }
                if (status.startsWith("connected|")) {
                    try { PsiphonConnect.clearStatus(this) } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
        try { AppLog.logVersionOnce(this) } catch (_: Exception) {}
        // v1.19 (audit BUG-55): POST_NOTIFICATIONS was declared
        // but NEVER requested at runtime — on Android 13+ the
        // foreground-service notification may never appear.
        // Requested once, at startup; a denial only silences
        // notifications, never the VPN.
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
                    android.content.pm.PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 602)
            }
        } catch (_: Exception) {}
        // First open: the language picker comes FIRST, before
        // anything else (FA/EN only — no Russian).
        if (!AppLanguage.hasLanguageChoice(this)) {
            showFirstLanguagePicker()
            return
        }
        buildUi()
        applyTheme()
        refreshState()
        // Re-open on the settings pane when the old settings
        // activity redirects here, or across a recreate.
        val startPane = when {
            savedInstanceState?.getString(KEY_PANE) == Pane.SETTINGS.name -> Pane.SETTINGS
            intent?.getBooleanExtra(EXTRA_SHOW_SETTINGS, false) == true -> Pane.SETTINGS
            else -> Pane.HOME
        }
        if (startPane == Pane.SETTINGS) showPane(Pane.SETTINGS, animate = false)
        // v1.26 (item 1): every fresh launch checks GitHub (a
        // recreate carries savedInstanceState and never re-asks).
        if (savedInstanceState == null) {
            try { startLaunchUpdateCheck() } catch (_: Exception) {}
        }
    }

    // v1.19 (audit BUG-53): the first-run poll's runnable
    // holds the dead activity and posts across recreate() —
    // stop it (and the box tick) in onDestroy, not just onPause.
    override fun onDestroy() {
        // v1.26: no dialog window may outlive the activity.
        try { AppUpdater.removeListener(updateListener) } catch (_: Exception) {}
        try { updateLaunchDialog?.dismiss() } catch (_: Exception) {}
        try { updateProgressDialog?.dismiss() } catch (_: Exception) {}
        updateLaunchDialog = null
        updateProgressDialog = null
        try { stopFirstRunPoll() } catch (_: Exception) {}
        try { stopBoxTick() } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        try { outState.putString(KEY_PANE, currentPane.name) } catch (_: Exception) {}
    }

    /** Back on the settings pane slides home; back on home
     *  leaves the app, as before. */
    override fun onBackPressed() {
        if (::paneHost.isInitialized && currentPane == Pane.SETTINGS) {
            showPane(Pane.HOME)
            return
        }
        super.onBackPressed()
    }

    /** First-open language menu (FA/EN). Stores the choice and
     *  recreates so the whole page renders in that language. */
    private fun showFirstLanguagePicker() {
        val ctx: Context = this
        val items = arrayOf("فارسی", "English")
        showOptionPicker(ctx, "زبان / Language", items, -1, cancelable = false) { which ->
            try {
                AppLanguage.set(ctx, if (which == 0) "fa" else "en")
            } catch (_: Exception) {}
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        // Language changed in Settings while this page was in
        // the back stack: rebuild so RTL/LTR + strings follow.
        if (appliedLang != null && appliedLang != AppLanguage.lang(this)) {
            recreate()
            return
        }
        if (!::root.isInitialized) return
        applyTheme()
        refreshState()
        refreshSettingsValues()
        startBoxTick()
        // v1.25 (item 2a): the auto-mode background prep — on app
        // open in auto mode, while prep is not yet done.
        maybeStartAutoPrep()
        // v1.26 (item 1): updater — listen, repaint, continue an
        // install the user left for the "unknown apps" grant, and
        // show a launch offer that arrived across a recreate.
        try {
            AppUpdater.addListener(updateListener)
            AppUpdater.blockedSink = { code -> onInstallBlocked(code) }
            refreshUpdateRows()
            bindUpdateProgress(AppUpdater.state)
            // v1.28 (item 2): back from the background — the
            // progress dialog re-attaches to a running download
            // (or to a finished one the user has not seen yet).
            reattachUpdateDialog()
            AppUpdater.resumePendingInstall(this)
            showPendingLaunchOffer()
            // v1.47 (item 4): a mandatory update still
            // uninstalled comes back on return.
            maybeShowMandatoryDialog()
        } catch (_: Exception) {}
    }

    override fun onPause() {
        super.onPause()
        stopBoxTick()
        try { AppUpdater.removeListener(updateListener) } catch (_: Exception) {}
        try { AppUpdater.blockedSink = null } catch (_: Exception) {}
    }

    // ---------- UI (built in code) ----------

    private fun buildUi() {
        val ctx: Context = this
        appliedLang = AppLanguage.lang(ctx)
        root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT)
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(
                SimpleTheme.dp(ctx, 24) + insets.systemWindowInsetLeft,
                SimpleTheme.dp(ctx, 28) + insets.systemWindowInsetTop,
                SimpleTheme.dp(ctx, 24) + insets.systemWindowInsetRight,
                SimpleTheme.dp(ctx, 16) + insets.systemWindowInsetBottom)
            insets
        }
        // The sliding area: home pane + settings pane, one
        // visible at a time. The nav pill sits below it and
        // never moves.
        paneHost = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        // v1.15 (item 7a): the home pane scrolls when its content
        // does not fit one screen (the connected info box was
        // clipped below the screen — the home pane had no
        // ScrollView). fillViewport makes the pane stretch to the
        // viewport height when content fits, so the weights and
        // the title/button spacing are EXACTLY as before; when it
        // overflows, the spacers collapse to 0 and the content
        // stacks naturally, so the user can scroll to the info
        // box. The settings pane already has its own ScrollView —
        // only the home pane is wrapped.
        val homeScroll = ScrollView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
            isFillViewport = true
            isVerticalScrollBarEnabled = false
        }
        homePane = buildHomePane(ctx)
        homeScroll.addView(homePane)
        settingsPane = buildSettingsPane(ctx).apply { visibility = View.GONE }
        paneHost.addView(homeScroll)
        paneHost.addView(settingsPane)
        root.addView(paneHost)
        navPill = buildNavPill(ctx)
        root.addView(navPill)
        setContentView(root)
    }

    /** The home pane: title, power button, status, box. */
    private fun buildHomePane(ctx: Context): LinearLayout {
        val ltr = AppLanguage.isLtr(ctx)
        val pane = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutDirection = if (ltr) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
        }
        // Title (v1.4): SMALLER (17sp) + letter-spaced, in
        // Vazirmatn Medium — tappable: opens the Telegram
        // channel. Its colour follows the button state
        // (purple / yellow / green — painted in
        // applyStateColours) and it wears a VERY thin black
        // outline: a second TextView behind it, drawn in
        // black with FILL_AND_STROKE at 1dp, so ~0.5dp of
        // black shows around each glyph. Both views share
        // text, size, font, spacing and gravity, so the
        // glyphs line up exactly.
        titleOutlineView = SimpleTheme.textView(ctx, SimpleTheme.TITLE_SIZE_SP, "#000000").apply {
            text = "اینترنت آزاد 2026"
            try { SimpleTheme.titleTypeface(ctx)?.let { typeface = it } } catch (_: Exception) {}
            letterSpacing = SimpleTheme.TITLE_LETTER_SPACING
            paint.style = Paint.Style.FILL_AND_STROKE
            paint.strokeWidth = SimpleTheme.dp(ctx, SimpleTheme.TITLE_OUTLINE_STROKE_DP).toFloat()
            gravity = Gravity.CENTER
        }
        titleView = SimpleTheme.textView(ctx, SimpleTheme.TITLE_SIZE_SP, SimpleTheme.text(ctx)).apply {
            text = "اینترنت آزاد 2026"
            try { SimpleTheme.titleTypeface(ctx)?.let { typeface = it } } catch (_: Exception) {}
            letterSpacing = SimpleTheme.TITLE_LETTER_SPACING
            gravity = Gravity.CENTER
            setOnClickListener { openTelegramChannel() }
        }
        val titleRow = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        titleRow.addView(titleOutlineView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        titleRow.addView(titleView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        powerButton = PowerButtonView(ctx).apply {
            setOnClickListener { onPowerTap() }
        }
        // Status: the text + a state dot, plain (dot first,
        // then the text — the photo). The dot's colour follows
        // the state (red / amber / green).
        statusView = SimpleTheme.textView(ctx, 16f, SimpleTheme.status(ctx)).apply {
            text = L("متصل نیست", "Not connected")
        }
        statusDotView = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                SimpleTheme.dp(ctx, 10), SimpleTheme.dp(ctx, 10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#DD666A"))
            }
        }
        statusRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
            layoutDirection = if (ltr) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SimpleTheme.dp(ctx, 4)
            }
        }

        // Connected box — structured card: country row + method
        // chip, divider, 3-cell stats row (ping / ↓ / ↑).
        boxCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = if (ltr) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
        }
        boxCountry = SimpleTheme.textView(ctx, 18f, SimpleTheme.text(ctx), true).apply {
            gravity = Gravity.START
        }
        boxMethod = SimpleTheme.textView(ctx, 14f, SimpleTheme.accent(ctx), true).apply {
            gravity = Gravity.CENTER
            background = SimpleTheme.rounded(SimpleTheme.accentSoft(ctx), 12, ctx)
            setPadding(
                SimpleTheme.dp(ctx, 10), SimpleTheme.dp(ctx, 4),
                SimpleTheme.dp(ctx, 10), SimpleTheme.dp(ctx, 4))
        }
        topRow.addView(boxCountry, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        topRow.addView(boxMethod)
        val divider = View(ctx).apply {
            setBackgroundColor(Color.parseColor(SimpleTheme.line(ctx)))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, SimpleTheme.dp(ctx, 1)).apply {
                topMargin = SimpleTheme.dp(ctx, 10)
                bottomMargin = SimpleTheme.dp(ctx, 10)
            }
        }
        val statsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = if (ltr) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER
        }
        boxPing = SimpleTheme.textView(ctx, 16f, SimpleTheme.text(ctx), true)
        boxDown = SimpleTheme.textView(ctx, 16f, SimpleTheme.text(ctx), true)
        boxUp = SimpleTheme.textView(ctx, 16f, SimpleTheme.text(ctx), true)
        statsRow.addView(statCell(ctx, L("پینگ", "Ping"), boxPing))
        statsRow.addView(statCell(ctx, L("دانلود", "Download"), boxDown))
        statsRow.addView(statCell(ctx, L("آپلود", "Upload"), boxUp))
        boxCard.addView(topRow)
        boxCard.addView(divider)
        boxCard.addView(statsRow)

        // v1.14 — the top gap is ~20% SMALLER: spacerTop takes
        // 0.67 against spacerMid's 1.0, so the top gets
        // 0.67/1.67 ≈ 40% of the free space instead of 50%
        // (a 20% smaller gap between the title and the button).
        // Pinned in TestV114Home.
        val spacerTop = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 0.67f)
        }
        val spacerMid = View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        pane.addView(titleRow)
        pane.addView(spacerTop)
        pane.addView(powerButton, LinearLayout.LayoutParams(
            SimpleTheme.dp(ctx, SimpleHomeGeometry.BUTTON_VIEW_DP),
            SimpleTheme.dp(ctx, SimpleHomeGeometry.BUTTON_VIEW_DP)))
        // The 300dp view already holds ~45dp of empty space
        // below the disc — the status needs only a small gap.
        // v1.7: the exit box is gone (user order 2026-12-05)
        // and the home layout is back to the v1.4 spacing — the
        // button sat 27dp higher before the box absorbed the
        // spacers. v1.14: spacerTop is 0.67 (not 1.0), so the
        // title-to-button gap is ~20% smaller.
        pane.addView(statusRow)
        // v1.14 — first-run progress card (GONE unless a connect
        // is in progress and SimpleConnect.firstRunState is
        // warp/scan/pick), then the method box and the exit box
        // (the chain card is REMOVED).
        firstRunCard = buildFirstRunCard(ctx)
        pane.addView(firstRunCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = SimpleTheme.dp(ctx, HOME_BOX_TOP_MARGIN_DP)
            leftMargin = SimpleTheme.dp(ctx, HOME_BOX_SIDE_MARGIN_DP)
            rightMargin = SimpleTheme.dp(ctx, HOME_BOX_SIDE_MARGIN_DP)
        })
        // v1.15 (item 1): the method box and the exit box sit in
        // ONE horizontal row — two compact boxes side by side,
        // SAME height (both children MATCH_PARENT, so each
        // stretches to the taller one), each showing only its
        // current pick; tapping one opens its popup
        // (showMethodPicker / showHomeExitPicker). The row
        // carries the boxes' old top/side margins (12/8); the
        // exit box is GONE for auto (and when disconnected),
        // and then the method box fills the row alone. The row
        // is BELOW the button, so the title-to-button gap (v1.14:
        // spacerTop 0.67f, button at 40.1% of free space) is
        // unchanged.
        // v1.17 (item 5): the exit box is added FIRST (LEFT),
        // the method box SECOND (RIGHT), with an 8dp gap between
        // them; the row is pinned LTR. The manifest has no
        // android:supportsRtl, so the old RTL request was a
        // no-op and the row rendered LTR — method added first
        // landed LEFT, exit RIGHT, the opposite of what the user
        // asked. Pinning LTR makes the order independent of
        // locale and manifest; the gap is the exit box's
        // rightMargin, so when it is GONE the method box fills
        // the row exactly as before (no stray gap).
        boxesRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SimpleTheme.dp(ctx, HOME_BOX_TOP_MARGIN_DP)
                leftMargin = SimpleTheme.dp(ctx, HOME_BOX_SIDE_MARGIN_DP)
                rightMargin = SimpleTheme.dp(ctx, HOME_BOX_SIDE_MARGIN_DP)
            }
        }
        exitBox = buildExitBox(ctx)
        boxesRow.addView(exitBox, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            rightMargin = SimpleTheme.dp(ctx, 8)
        })
        methodBox = buildMethodBox(ctx)
        boxesRow.addView(methodBox, LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        pane.addView(boxesRow)
        pane.addView(boxCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = SimpleTheme.dp(ctx, 24)
            leftMargin = SimpleTheme.dp(ctx, 8)
            rightMargin = SimpleTheme.dp(ctx, 8)
        })
        pane.addView(spacerMid)
        return pane
    }

    // ---------- v1.14 home method + exit boxes ----------

    /** The home method pick ("renamer_simple" / "home_method"):
     *  "auto" (default) / "warp" / "psiphon". The home method
     *  box is the ONLY place that reads/writes this key (v1.17
     *  item 7 — the settings «روش اتصال» row is removed). */
    private fun homeMethod(ctx: Context): String = try {
        ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
            .getString(PREF_HOME_METHOD, SimpleConnect.METHOD_AUTO) ?: SimpleConnect.METHOD_AUTO
    } catch (_: Exception) { SimpleConnect.METHOD_AUTO }

    /** Stores the home method pick AND resets the exit pick to
     *  that method's default (warp → "normal", psiphon →
     *  "auto"). Also bridges the pick into SimpleConnect's
     *  "method" pref, so the current connect flow keeps reading
     *  the same method until the model worker migrates it to
     *  "home_method". */
    private fun setHomeMethod(ctx: Context, method: String) {
        try {
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .edit().putString(PREF_HOME_METHOD, method).apply()
        } catch (_: Exception) {}
        try { SimpleConnect.setMethod(ctx, method) } catch (_: Exception) {}
        setHomeExit(ctx, defaultExitForMethod(method))
        refreshHomeBoxes()
    }

    /** The exit default for a method: warp → "normal" (plain
     *  WARP, Iran IP), psiphon → "auto", auto → "auto" (the
     *  exit box is hidden for auto, so its value is unused). */
    private fun defaultExitForMethod(method: String): String = when (method) {
        SimpleConnect.METHOD_WARP -> HOME_EXIT_NORMAL
        else -> HOME_EXIT_AUTO
    }

    /** The home exit pick ("renamer_simple" / "home_exit"):
     *  "auto" / "normal" / ISO country code ("DK", "JP", …). */
    private fun homeExit(ctx: Context): String = try {
        ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
            .getString(PREF_HOME_EXIT, HOME_EXIT_AUTO) ?: HOME_EXIT_AUTO
    } catch (_: Exception) { HOME_EXIT_AUTO }

    private fun setHomeExit(ctx: Context, exit: String) {
        try {
            ctx.getSharedPreferences("renamer_simple", Context.MODE_PRIVATE)
                .edit().putString(PREF_HOME_EXIT, exit).apply()
        } catch (_: Exception) {}
    }

    /** v1.15 — the method box, COLLAPSED (item 1, user order
     *  2026-12-05 ~20:03 Tehran): the v1.14 always-open 3-row
     *  card is gone. The box is a summary card exactly like
     *  the exit box (same card style and dimensions — the
     *  shared HOME_BOX_* constants): title «روش اتصال» + the
     *  current pick (خودکار / وارپ / سایفون). Tap opens the
     *  method popup (showMethodPicker — خودکار / وارپ /
     *  سایفون); the pick is repainted by refreshHomeBoxes. */
    private fun buildMethodBox(ctx: Context): LinearLayout {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = SimpleTheme.roundedOutline(
                SimpleTheme.card(ctx), SimpleTheme.line(ctx), HOME_BOX_RADIUS_DP, ctx)
            setPadding(
                SimpleTheme.dp(ctx, HOME_BOX_PADDING_H_DP), SimpleTheme.dp(ctx, HOME_BOX_PADDING_V_DP),
                SimpleTheme.dp(ctx, HOME_BOX_PADDING_H_DP), SimpleTheme.dp(ctx, HOME_BOX_PADDING_V_DP))
            setOnClickListener { showMethodPicker() }
        }
        card.addView(SimpleTheme.textView(ctx, 15f, SimpleTheme.text(ctx)).apply {
            text = L("روش اتصال", "Connection method")
            gravity = Gravity.START
            try { SimpleTheme.titleTypeface(ctx)?.let { typeface = it } } catch (_: Exception) {}
        })
        homeMethodValue = SimpleTheme.textView(ctx, 13f, SimpleTheme.sub(ctx)).apply {
            gravity = Gravity.START
            setPadding(0, SimpleTheme.dp(ctx, 3), 0, 0)
        }
        card.addView(homeMethodValue)
        return card
    }

    /** v1.14 — the exit-country box: title «انتخاب کشور خروجی»
     *  + the current pick. Same dimensions as the method box
     *  (the shared HOME_BOX_* constants). Tap opens the
     *  country list. */
    private fun buildExitBox(ctx: Context): LinearLayout {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = SimpleTheme.roundedOutline(
                SimpleTheme.card(ctx), SimpleTheme.line(ctx), HOME_BOX_RADIUS_DP, ctx)
            setPadding(
                SimpleTheme.dp(ctx, HOME_BOX_PADDING_H_DP), SimpleTheme.dp(ctx, HOME_BOX_PADDING_V_DP),
                SimpleTheme.dp(ctx, HOME_BOX_PADDING_H_DP), SimpleTheme.dp(ctx, HOME_BOX_PADDING_V_DP))
            visibility = View.GONE
            setOnClickListener { showHomeExitPicker() }
        }
        card.addView(SimpleTheme.textView(ctx, 15f, SimpleTheme.text(ctx)).apply {
            text = L("انتخاب کشور خروجی", "Exit country")
            gravity = Gravity.START
            try { SimpleTheme.titleTypeface(ctx)?.let { typeface = it } } catch (_: Exception) {}
        })
        exitValue = SimpleTheme.textView(ctx, 13f, SimpleTheme.sub(ctx)).apply {
            gravity = Gravity.START
            setPadding(0, SimpleTheme.dp(ctx, 3), 0, 0)
        }
        card.addView(exitValue)
        return card
    }

    /** Repaint the home boxes from the prefs: the method
     *  summary (the current pick only — the box is collapsed
     *  since v1.15, the popup holds the options), the exit box
     *  visibility and the exit value. Called on every method/
     *  exit change + refreshState + refreshSettingsValues +
     *  applyTheme.
     *
     *  v1.15 (item 7c): the exit box shows the ACTUAL connected
     *  exit after connect, so it is visible when connected even
     *  for auto (the pick was خودکار, the exit is real). When
     *  disconnected it shows the pick, exactly as before. The
     *  connected exit comes from the open session stamp (the
     *  same flag + country refreshBox shows); before the stamp
     *  lands, the pick label is shown.
     *
     *  v1.17 (item 1(b)): the method label comes from
     *  HomeMethodLabelPure — WARP + a country pick displays
     *  «وارپ+سایفون» (the pick means a WARP -> Psiphon chain);
     *  the picker still offers only خودکار / وارپ / سایفون. */
    private fun refreshHomeBoxes() {
        if (!::methodBox.isInitialized) return
        val ctx: Context = this
        val method = homeMethod(ctx)
        if (::homeMethodValue.isInitialized) {
            // v1.19 (audit BUG-28): when CONNECTED the box shows
            // the LIVE method, not the pref — the old code derived
            // the label from prefs only, so it could lie about
            // what is actually running.
            // v1.21 (user order 2026-12-06 ~13:19): the live
            // Psiphon label names the LIVE provider from the
            // status file's CDN part (part 3) — «سایفون +
            // akamai/fastly/bunny/edge» for a fronted tunnel,
            // «وارپ + سایفون» ONLY for a direct one (the WARP-leg path).
            // The old branch said «وارپ+سایفون» for EVERY live
            // Psiphon session, which is exactly the lie the user
            // reported. While CONNECTING (busy, not yet live)
            // the box shows the PICKED provider instead.
            val liveLabel = try {
                if (SimpleConnect.isConnected(ctx)) {
                    val live = QuickConnect.liveMethod(ctx)
                    when (live) {
                        QuickConnect.M_PSIPHON -> {
                            // v1.28 (item 12): the LIVE run's method — a
                            // «وارپ» + exit chain is direct even when the
                            // stored Psiphon pick is cdn (the screenshot
                            // showed «سایفون» for a WARP chain).
                            val storedMethod = try { PsiphonConnect.liveRunMethod(ctx) ?: PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT }
                            val pickedProvider = try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO }
                            val livePart = try { PsiphonConnect.status(ctx).split("|").getOrNull(3) ?: "" } catch (_: Exception) { "" }
                            HomeMethodLabelPure.livePsiphonLabel(storedMethod, livePart, pickedProvider, AppLanguage.isEnglish(ctx))
                        }
                        // v1.47 (item 3, English audit): was a hardcoded «وارپ».
                        QuickConnect.M_WARP -> L("وارپ", "WARP")
                        else -> null
                    }
                } else if (busy && method == SimpleConnect.METHOD_PSIPHON) {
                    val storedMethod = try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT }
                    val pickedProvider = try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO }
                    HomeMethodLabelPure.connectingPsiphonLabel(storedMethod, pickedProvider, AppLanguage.isEnglish(ctx))
                } else null
            } catch (_: Exception) { null }
            homeMethodValue.text = liveLabel
                // v1.34: at rest the box shows the picked Psiphon
                // sub-method + provider (pickedMethodLabel), not
                // the bare «سایفون» — the next tap's dial is
                // visible without opening the picker.
                ?: pickedMethodLabel(method, homeExit(ctx))
        }
        if (!::exitBox.isInitialized) return
        val connected = try { SimpleConnect.isConnected(ctx) } catch (_: Exception) { false }
        val showExit = connected ||
            method == SimpleConnect.METHOD_WARP || method == SimpleConnect.METHOD_PSIPHON
        exitBox.visibility = if (showExit) View.VISIBLE else View.GONE
        if (showExit) {
            val open = try { SessionHistory.open(ctx) } catch (_: Exception) { null }
            val flag = open?.exitCc?.takeIf { it.isNotBlank() }?.let { code ->
                try { GeoFlag.flagEmoji(code) } catch (_: Exception) { "" }
            } ?: ""
            val country = open?.exitCountry?.takeIf { it.isNotBlank() } ?: ""
            exitValue.text = HomeExitLabelPure.label(
                connected, homeExit(ctx), flag, country, exitLabel(homeExit(ctx)), AppLanguage.isEnglish(ctx))
        }
    }

    /** The exit box's value line: «عادی» for warp's "normal",
     *  «خودکار» for "auto", flag + name for a country code.
     *  v1.44 (UI 5b/5c): «عادی» carries "(آی پی ایران)" and
     *  «خودکار» carries "(پیشنهادی)" — the same suffixes as
     *  the picker rows below, so the box and the list agree. */
    private fun exitLabel(exit: String): String = when (exit) {
        HOME_EXIT_NORMAL -> L("عادی (آی پی ایران)", "Normal (Iran IP)")
        HOME_EXIT_AUTO -> L("خودکار (پیشنهادی)", "Automatic (recommended)")
        else -> {
            val flag = try { PsiphonRegions.flag(exit) } catch (_: Exception) { "" }
            val name = try { PsiphonRegions.name(exit) } catch (_: Exception) { exit }
            if (flag.isBlank()) name else "$flag $name"
        }
    }

    /** The exit picker (the old chain card's country list, same
     *  UI): for وارپ the first row is «عادی» (plain WARP, Iran
     *  IP — the default), for سایفون «خودکار» (the default),
     *  then ALL Psiphon countries (PsiphonRegions.options(live),
     *  flag + name). The pick is stored in "home_exit". */
    private fun showHomeExitPicker() {
        val ctx: Context = this
        val method = homeMethod(ctx)
        val live = try { PsiphonOptions.liveRegions(ctx) } catch (_: Exception) { emptySet() }
        // v1.28 (items 12 + 14): the list shows only countries that
        // can connect for the method the pick will ACTUALLY dial
        // (the live session's method when connected; «وارپ» + exit =
        // the direct chain). FI (log biRp 01:52:29) was offered
        // although neither Psiphon's live list nor the bundled list
        // had a server for it.
        val connectedForPick = try { SimpleConnect.isConnected(ctx) } catch (_: Exception) { false }
        val pickMethod = if (connectedForPick) {
            try { PsiphonConnect.liveRunMethod(ctx) } catch (_: Exception) { null }
                ?: ExitPickPure.effectiveMethod(method, try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT })
        } else {
            ExitPickPure.effectiveMethod(method, try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT })
        }
        // v1.29 (item 3): ONE full list in every Psiphon mode (the
        // user's screenshots — the WARP+Psiphon list), every row
        // selectable; v1.28's per-method filter (ExitPickPure.pickable)
        // hid countries under Akamai / Fastly. A country with no
        // server for the dialled method is handled at connect /
        // switch time with a clear message (RegionMissPure).
        val codes = LocationListPure.pickerCodes(pickMethod)
        val items = ArrayList<String>()
        val keys = ArrayList<String>()
        if (method == SimpleConnect.METHOD_WARP) {
            // v1.44 (UI 5b): «عادی» carries "(آی پی ایران)".
            items += L("عادی (آی پی ایران)", "Normal (Iran IP)")
            keys += HOME_EXIT_NORMAL
        } else {
            // v1.44 (UI 5c): «خودکار» carries "(پیشنهادی)".
            items += L("خودکار (پیشنهادی)", "Automatic (recommended)")
            keys += HOME_EXIT_AUTO
        }
        for (code in codes) {
            val flag = PsiphonRegions.flag(code)
            val name = PsiphonRegions.name(code)
            items += if (flag.isBlank()) name else "$flag $name"
            keys += code
        }
        // v1.19 (audit BUG-57): a stored code no longer in the
        // list highlights NOTHING (-1) instead of row 0 — the
        // old coerceAtLeast(0) highlighted a country the user
        // never picked.
        val current = keys.indexOf(homeExit(ctx))
        showOptionPicker(ctx, L("انتخاب کشور خروجی", "Exit country"), items.toTypedArray(), current) { which ->
            val picked = keys[which]
            // v1.19 (user item 6 — live exit switching): a pick
            // while CONNECTED switches the live leg, without the
            // user disconnecting first. The decision is pure
            // (PsiphonSwitchPure.decidePick) and pinned in tests.
            val connected = try { SimpleConnect.isConnected(ctx) } catch (_: Exception) { false }
            val connecting = busy || disconnecting ||
                try { SimpleConnect.isConnectStarting() } catch (_: Exception) { false }
            val open = try { SessionHistory.open(ctx) } catch (_: Exception) { null }
            val liveExit = open?.exitCc ?: ""
            // v1.28 (item 12): ROOT CAUSE of the screenshot error
            // «این کشور برای روش فعلی سرور ندارد» — v1.19–1.27 built
            // this set from the STORED Psiphon method (cdn → only the
            // few fronted regions: DE yes, most others no) while the
            // live session was the WARP chain (direct). Now: the live
            // run's method, plus Psiphon's live egress list for direct.
            val liveMethodForSwitch = try { PsiphonConnect.liveRunMethod(ctx) } catch (_: Exception) { null } ?: pickMethod
            val dialable = try {
                ExitPickPure.switchDialable(liveMethodForSwitch, live, bundledDialableFor(ctx, liveMethodForSwitch, true))
            } catch (_: Exception) { emptySet() }
            // v1.29 (item 1): plain WARP has no Psiphon controller to
            // re-dial in place — a country pick there (or «عادی» on a
            // chain) is a REAL reconnect (SimpleConnect.switchExit
            // routes it), never the SWITCH_EXIT path that killed the
            // WARP session in v1.28.
            if (connected && !connecting) {
                val livePsiphon = try { SimpleConnect.liveEngine(ctx) == SimpleConnect.Engine.PSIPHON } catch (_: Exception) { false }
                when (LiveSwitchPlanPure.plan(livePsiphon, picked, liveExit)) {
                    LiveSwitchPlanPure.Plan.NOOP -> {
                        if (homeExit(ctx) != picked) { setHomeExit(ctx, picked); refreshHomeBoxes() }
                        return@showOptionPicker
                    }
                    LiveSwitchPlanPure.Plan.RECONNECT -> {
                        startExitSwitch(ctx, picked)
                        return@showOptionPicker
                    }
                    LiveSwitchPlanPure.Plan.IN_PLACE -> { /* the v1.19 in-place switch below */ }
                }
            }
            when (PsiphonSwitchPure.decidePick(picked, liveExit, connected, connecting, dialable)) {
                PsiphonSwitchPure.PickAction.NOOP_SAME_COUNTRY -> { /* same country — nothing to do */ }
                PsiphonSwitchPure.PickAction.SAVE_ONLY -> {
                    setHomeExit(ctx, picked)
                    refreshHomeBoxes()
                }
                PsiphonSwitchPure.PickAction.REFUSE_CONNECTING -> {
                    Toast.makeText(ctx, L("در حال اتصال است — بعد از اتصال دوباره انتخاب کنید", "Still connecting — pick again after it connects"), Toast.LENGTH_SHORT).show()
                }
                PsiphonSwitchPure.PickAction.REFUSE_NO_SERVERS -> {
                    // v1.29 (item 3): every country is listed; one with no
                    // server for the live method says so clearly and the
                    // live connection is left untouched.
                    val nm = try { PsiphonRegions.name(picked) } catch (_: Exception) { picked }
                    Toast.makeText(ctx, L(RegionMissPure.switchNoServerFa(picked, nm), RegionMissPure.switchNoServerEn(picked, nm)), Toast.LENGTH_LONG).show()
                }
                PsiphonSwitchPure.PickAction.SWITCH -> startExitSwitch(ctx, picked)
            }
        }
    }

    /** v1.28 (items 12 + 14): the bundled list's dialable regions
     *  for [method] (cdn: the live / stored provider's fronted
     *  entries; auto: direct ∪ cdn). */
    private fun bundledDialableFor(ctx: Context, method: String, live: Boolean): Set<String> = try {
        val entries = PsiphonConfig.serverEntries(ctx)
        when (method) {
            PsiphonMethodsPure.METHOD_CDN -> {
                val provider = (if (live) PsiphonConnect.activeCdnProvider else null)
                    ?: PsiphonOptions.cdnProvider(ctx)
                PsiphonConfigPure.dialableRegions(entries, PsiphonMethodsPure.METHOD_CDN, provider)
            }
            PsiphonMethodsPure.METHOD_DIRECT -> PsiphonConfigPure.dialableRegions(entries, PsiphonMethodsPure.METHOD_DIRECT)
            else -> PsiphonConfigPure.dialableRegions(entries, PsiphonMethodsPure.METHOD_DIRECT) +
                PsiphonConfigPure.dialableRegions(entries, PsiphonMethodsPure.METHOD_CDN)
        }
    } catch (_: Exception) { emptySet() }

    /** v1.19 (user item 6): the live exit switch. The button
     *  stays green throughout — the "switching" line is written
     *  directly and refreshState() is gated on the switching
     *  flag, so nothing repaints "disconnected" mid-switch.
     *  On failure the old location stays (the revert dial in
     *  PsiphonConnect.switchExit) and the failure is shown. */
    private fun startExitSwitch(ctx: Context, picked: String) {
        // v1.29 (item 1): the switch may run a full reconnect — clear a
        // stale cancel flag HERE (the starter, UI thread), never in the worker.
        SimpleConnect.clearCancel()
        SimpleConnect.switchingExit = true
        setStatus(L("در حال تغییر لوکیشن…", "Switching location…"))
        refreshButton()
        Thread({
            val outcome = try { SimpleConnect.switchExit(ctx, picked) } catch (_: Exception) { PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP }
            runOnUiThread {
                SimpleConnect.switchingExit = false
                val wasReconnect = SimpleConnect.lastSwitchWasReconnect
                when (outcome) {
                    PsiphonSwitchPure.SwitchOutcome.SWITCHED -> {
                        setHomeExit(ctx, picked)
                        // v1.29 (item 2): the stats box must not show the
                        // OLD location's numbers — drop the held speeds
                        // (the ping was cleared + re-measured by the switch).
                        if (SwitchRefreshPure.statsReset(true).dropHeldSpeeds) { heldSpeeds = null; heldSpeedsAtMs = 0L }
                        setStatus(L("متصل شد", "Connected"))
                        refreshState()
                        try { refreshHomeBoxes() } catch (_: Exception) {}
                        val notice = try { PsiphonConnect.lastNoticeUserText } catch (_: Exception) { "" }
                        if (notice.isNotBlank()) {
                            PsiphonConnect.lastNoticeUserText = ""
                            Toast.makeText(ctx, notice, Toast.LENGTH_LONG).show()
                        }
                    }
                    PsiphonSwitchPure.SwitchOutcome.REVERTED -> {
                        // v1.29 (item 1): REVERTED is reported only after the
                        // old connection was re-verified alive.
                        Toast.makeText(ctx,
                            if (wasReconnect) L("تعویض لوکیشن ناموفق بود — دوباره به لوکیشن قبلی وصل شد", "Location switch failed — reconnected to the previous location")
                            else L("تعویض لوکیشن ناموفق بود — همان لوکیشن قبلی حفظ شد", "Location switch failed — kept the previous location"),
                            Toast.LENGTH_LONG).show()
                        refreshState()
                    }
                    PsiphonSwitchPure.SwitchOutcome.FAILED_GAVE_UP -> {
                        val reason = try { PsiphonConnect.lastFailureUserText } catch (_: Exception) { "" }
                        // v1.43 (B8): a tap during the switch cancelled it.
                        if (SimpleConnect.cancelled) {
                            Toast.makeText(ctx, L("تغییر لوکیشن لغو شد", "Location switch cancelled"), Toast.LENGTH_SHORT).show()
                        } else {
                        Toast.makeText(ctx, L("تعویض لوکیشن ناموفق بود و اتصال قطع شد", "Location switch failed and the connection dropped") +
                            if (reason.isNotBlank()) "\n$reason" else "", Toast.LENGTH_LONG).show()
                        }
                        setStatus(L("متصل نیست", "Not connected"))
                        refreshState()
                    }
                }
            }
        }, "simple-exit-switch").apply { isDaemon = true }.start()
    }

    // ---------- v1.14 first-run progress ----------

    /** The first-run progress card: a small card under the
     *  button (same card style as the method/exit boxes) with
     *  a spinner + the Persian label for the current first-run
     *  phase. GONE unless a connect is in progress and
     *  SimpleConnect.firstRunState is warp/scan/pick. */
    private fun buildFirstRunCard(ctx: Context): LinearLayout {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = if (AppLanguage.isLtr(ctx)) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            background = SimpleTheme.roundedOutline(
                SimpleTheme.card(ctx), SimpleTheme.line(ctx), HOME_BOX_RADIUS_DP, ctx)
            setPadding(
                SimpleTheme.dp(ctx, HOME_BOX_PADDING_H_DP), SimpleTheme.dp(ctx, HOME_BOX_PADDING_V_DP),
                SimpleTheme.dp(ctx, HOME_BOX_PADDING_H_DP), SimpleTheme.dp(ctx, HOME_BOX_PADDING_V_DP))
            visibility = View.GONE
        }
        val spinner = ProgressBar(ctx, null, android.R.attr.progressBarStyleSmall).apply {
            isIndeterminate = true
        }
        firstRunLabel = SimpleTheme.textView(ctx, 14f, SimpleTheme.text(ctx)).apply {
            gravity = Gravity.START
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = SimpleTheme.dp(ctx, 10)
            }
        }
        card.addView(spinner)
        card.addView(firstRunLabel)
        return card
    }

    /** The first-run label for a firstRunState value ("" and
     *  "done" hide the card instead — see startFirstRunPoll). */
    private fun firstRunLabelFor(state: String): String = when (state) {
        "warp" -> L("در حال ساخت وارپ…", "Creating WARP…")
        "scan" -> L("در حال اسکن سایفون…", "Scanning Psiphon…")
        "pick" -> L("در حال انتخاب بهترین روش…", "Picking the best method…")
        else -> L("در حال اتصال…", "Connecting…")
    }

    /** Poll SimpleConnect.firstRunState every 500 ms while a
     *  connect is in progress; show the card with the phase
     *  label, hide it when the state becomes "done" or "" (or
     *  the connect ends). */
    private fun startFirstRunPoll() {
        stopFirstRunPoll()
        val poll = object : Runnable {
            override fun run() {
                val state = try { SimpleConnect.firstRunState } catch (_: Exception) { "" }
                if (state.isBlank() || state == "done" || !busy) {
                    try { firstRunCard.visibility = View.GONE } catch (_: Exception) {}
                    firstRunPoll = null
                    return
                }
                try {
                    firstRunLabel.text = firstRunLabelFor(state)
                    firstRunCard.visibility = View.VISIBLE
                } catch (_: Exception) {}
                handler.postDelayed(this, 500)
            }
        }
        firstRunPoll = poll
        handler.post(poll)
    }

    private fun stopFirstRunPoll() {
        firstRunPoll?.let { handler.removeCallbacks(it) }
        firstRunPoll = null
        try { if (::firstRunCard.isInitialized) firstRunCard.visibility = View.GONE } catch (_: Exception) {}
    }

    /** One stats cell: label above the value, centred. */
    private fun statCell(ctx: Context, label: String, valueView: TextView): LinearLayout {
        val cell = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        cell.addView(SimpleTheme.textView(ctx, 12f, SimpleTheme.sub(ctx)).apply { text = label })
        cell.addView(valueView)
        return cell
    }

    /** Bottom pill nav — the PHOTOS' order (LTR inside the
     *  pill): خانه on the LEFT half, تنظیمات on the RIGHT.
     *  63% of screen width (measured 62.4% in the photo).
     *  52dp tall, fully rounded. Drawn vector icons, not text
     *  glyphs. Tapping a segment SLIDES the panes — it never
     *  opens a new activity. The active segment's colour
     *  follows the connection state (navActiveBgHex — purple
     *  / pale yellow / pale green), painted in
     *  updateNavActive. */
    private fun buildNavPill(ctx: Context): LinearLayout {
        val screenW = ctx.resources.displayMetrics.widthPixels
        val widthFactor = 0.63f
        val pill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            gravity = Gravity.CENTER
            background = SimpleTheme.rounded(SimpleTheme.navBg(ctx), 26, ctx)
            layoutParams = LinearLayout.LayoutParams(
                (screenW * widthFactor).toInt(), SimpleTheme.dp(ctx, 52))
        }
        navHomeIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_home)
            layoutParams = LinearLayout.LayoutParams(
                SimpleTheme.dp(ctx, SimpleTheme.NAV_ICON_DP),
                SimpleTheme.dp(ctx, SimpleTheme.NAV_ICON_DP)).apply {
                // The icon sits AFTER the label (to its right),
                // like the photos: «خانه» then the home icon.
                marginStart = SimpleTheme.dp(ctx, 6)
            }
        }
        navSettingsIcon = ImageView(ctx).apply {
            setImageResource(R.drawable.ic_settings)
            layoutParams = LinearLayout.LayoutParams(
                SimpleTheme.dp(ctx, SimpleTheme.NAV_ICON_DP),
                SimpleTheme.dp(ctx, SimpleTheme.NAV_ICON_DP)).apply {
                marginStart = SimpleTheme.dp(ctx, 6)
            }
        }
        navHomeText = SimpleTheme.textView(ctx, 18f, SimpleTheme.navActiveText(ctx), true).apply {
            text = L("خانه", "Home")
        }
        navSettingsText = SimpleTheme.textView(ctx, 18f, SimpleTheme.navInactive(ctx)).apply {
            text = L("تنظیمات", "Settings")
        }
        navHomeSeg = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = SimpleTheme.rounded(
                SimpleTheme.navActiveBgHex("disconnected", SimpleTheme.isDark(ctx)), 20, ctx)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(SimpleTheme.dp(ctx, 5), SimpleTheme.dp(ctx, 5),
                    SimpleTheme.dp(ctx, 2), SimpleTheme.dp(ctx, 5))
            }
            setOnClickListener { showPane(Pane.HOME) }
        }
        navSettingsSeg = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                setMargins(SimpleTheme.dp(ctx, 2), SimpleTheme.dp(ctx, 5),
                    SimpleTheme.dp(ctx, 5), SimpleTheme.dp(ctx, 5))
            }
            setOnClickListener { showPane(Pane.SETTINGS) }
        }
        // Label first, icon second — the photos show
        // «خانه» then the home icon (icon to the right of
        // the text) in each segment.
        navHomeSeg.addView(navHomeText)
        navHomeSeg.addView(navHomeIcon)
        navSettingsSeg.addView(navSettingsText)
        navSettingsSeg.addView(navSettingsIcon)
        pill.addView(navHomeSeg)
        pill.addView(navSettingsSeg)
        return pill
    }

    /** Slide between the panes, like a tab menu: going to
     *  Settings the home pane slides LEFT out and Settings
     *  slides in FROM THE RIGHT; going home is the mirror.
     *  280ms, decelerating — classy, never a new page. */
    private fun showPane(target: Pane, animate: Boolean = true) {
        if (target == currentPane) return
        val out = if (currentPane == Pane.HOME) homePane else settingsPane
        val inn = if (target == Pane.HOME) homePane else settingsPane
        val toSettings = target == Pane.SETTINGS
        val w = try { paneHost.width } catch (_: Exception) { 0 }
        currentPane = target
        updateNavActive()
        if (target == Pane.SETTINGS) refreshSettingsValues()
        if (!animate || w <= 0) {
            out.visibility = View.GONE
            out.translationX = 0f
            out.alpha = 1f
            inn.translationX = 0f
            inn.alpha = 1f
            inn.visibility = View.VISIBLE
            return
        }
        val outX = if (toSettings) -w.toFloat() else w.toFloat()
        inn.visibility = View.VISIBLE
        inn.translationX = -outX
        inn.alpha = 0f
        out.animate()
            .translationX(outX).alpha(0f)
            .setDuration(280)
            .withEndAction {
                out.visibility = View.GONE
                out.translationX = 0f
                out.alpha = 1f
            }.start()
        inn.animate()
            .translationX(0f).alpha(1f)
            .setDuration(280)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    /** Nav active state: the active segment gets the
     *  state's paler colour behind it + active text/icon
     *  colour; the other one goes dim. The colour behind a
     *  segment means "the user is IN this section" — on Home
     *  it sits behind خانه, on Settings behind تنظیمات.
     *  Called on every pane switch + theme apply + state
     *  change (applyStateColours). */
    private fun updateNavActive() {
        try {
            val ctx: Context = this
            val homeActive = currentPane == Pane.HOME
            // The eased state colour; blank on the very first
            // paint — fall back to the disconnected value.
            val activeHex = currentNavHex.ifBlank {
                SimpleTheme.navActiveBgHex(stateKey(), SimpleTheme.isDark(ctx))
            }
            navHomeSeg.background = if (homeActive)
                SimpleTheme.rounded(activeHex, 20, ctx) else null
            navSettingsSeg.background = if (!homeActive)
                SimpleTheme.rounded(activeHex, 20, ctx) else null
            navHomeText.setTextColor(Color.parseColor(
                if (homeActive) SimpleTheme.navActiveText(ctx) else SimpleTheme.navInactive(ctx)))
            navSettingsText.setTextColor(Color.parseColor(
                if (!homeActive) SimpleTheme.navActiveText(ctx) else SimpleTheme.navInactive(ctx)))
            navHomeIcon.setColorFilter(Color.parseColor(
                if (homeActive) SimpleTheme.navActiveText(ctx) else SimpleTheme.navInactive(ctx)))
            navSettingsIcon.setColorFilter(Color.parseColor(
                if (!homeActive) SimpleTheme.navActiveText(ctx) else SimpleTheme.navInactive(ctx)))
        } catch (_: Exception) {}
    }

    private fun openTelegramChannel() {
        try {
            val view = Intent(Intent.ACTION_VIEW, Uri.parse(TELEGRAM_URL))
            val chooser = Intent.createChooser(view,
                L("باز کردن با تلگرام", "Open with Telegram"))
            startActivity(chooser)
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TELEGRAM_URL)))
            } catch (_: Exception) {}
        }
    }

    // ---------- settings pane (was SimpleSettingsActivity) ----------

    /** The settings pane: title + a scrolling list of
     *  two-line cards. Rows: «کدام برنامه‌ها از فیلترشکن
     *  استفاده کنند» (per-app VPN, FIRST — FreeNet's
     *  placement), «زبان» (فارسی/English only),
     *  «حالت شب/ روز» (شب/روز/خودکار), «درباره ما»
     *  (FreeNet's Settings About, exact), «گزارش‌ها (لاگ)».
     *  v1.17 (item 7): NO «روش اتصال» row — the home method
     *  box is the ONLY place for the method pick. v2ray
     *  removed in v1.3. v1.4: NO «تم» row (Theme 2 + the
     *  theme section are deleted) and NO chevrons beside any
     *  row. The log opens as a popup INSIDE the pane (a
     *  dialog with the full log, a plain paste link, copy and
     *  clear) — it never leaves the app. The paste link is
     *  a PLAIN link from the same paste host FreeNet uses
     *  (LogLinkClient) — no encoded-language trace anywhere,
     *  and the manage link is never stored or shown (the API
     *  returns only the view URL). */
    private fun buildSettingsPane(ctx: Context): LinearLayout {
        val ltr = AppLanguage.isLtr(ctx)
        val pane = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutDirection = if (ltr) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT)
        }
        // Settings title has its OWN size (18sp, v1.3) —
        // the home title stays 21sp.
        settingsTitleView = SimpleTheme.textView(ctx, SimpleTheme.SETTINGS_TITLE_SIZE_SP, SimpleTheme.text(ctx)).apply {
            text = L("تنظیمات", "Settings")
            try { SimpleTheme.titleTypeface(ctx)?.let { typeface = it } } catch (_: Exception) {}
        }
        pane.addView(settingsTitleView)
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SimpleTheme.dp(ctx, 16)
            }
        }
        perAppValue = addSettingsRow(ctx, list,
            L("کدام برنامه‌ها از فیلترشکن استفاده کنند", "Which apps use the VPN"), "") {
            startActivity(Intent(ctx, SplitTunnelActivity::class.java))
        }
        // v1.17 (item 7): NO «روش اتصال» row here — the home
        // method box is the ONLY place for the method pick.
        // v1.9 — Psiphon options (the full enumerated set from
        // MLM + Asha + MahsaNG + UAC — see PsiphonOptionsPure).
        psiphonValue = addSettingsRow(ctx, list, L("سایفون", "Psiphon"), "") { showPsiphonSettings() }
        languageValue = addSettingsRow(ctx, list, L("زبان", "Language"), "") { showLanguagePicker() }
        themeValue = addSettingsRow(ctx, list, L("حالت شب/ روز", "Night / day mode"), "") { showThemePicker() }
        // v1.26 (item 1): the updater rows — «بررسی بروزرسانی جدید»
        // and, once a newer APK is downloaded, the install row.
        updateCheckValue = addSettingsRow(ctx, list, L("بررسی بروزرسانی جدید", "Check for a new version"), "") {
            manualUpdateCheck()
        }
        val installValue = addSettingsRow(ctx, list, L("نصب نسخه جدید", "Install the new version"),
            L("دانلود شده — برای نصب بزنید", "Downloaded — tap to install")) {
            AppUpdater.downloadedNewerVersion(ctx)?.let { installDownloaded(it) }
        }
        updateInstallRow = installValue.parent?.parent as? View
        updateInstallTitle = (installValue.parent as? LinearLayout)?.getChildAt(0) as? TextView
        updateInstallRow?.visibility = View.GONE
        addSettingsRow(ctx, list, L("درباره ما", "About us"), "") { showAbout() }
        addSettingsRow(ctx, list, L("گزارش‌ها (لاگ)", "Logs"), "") { showLogPopup() }
        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT)
            addView(list)
        }
        pane.addView(scroll)
        return pane
    }

    /** One settings row — a two-line card: the title on its
     *  own line (full width, never squeezed into a narrow
     *  column) and the live value as a smaller second line
     *  below it, like FreeNet's settings rows. NO chevron
     *  (v1.4 — the user: the arrows beside every row go).
     *  Returns the value TextView so it can be refreshed.
     *  COMPACT (v1.3 — the user said the rows were far too
     *  big): title 15sp, value 13sp, padding 14/10, margin
     *  8, radius 14. */
    private fun addSettingsRow(
        ctx: Context, parent: LinearLayout, title: String, value: String, onTap: () -> Unit
    ): TextView {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutDirection = if (AppLanguage.isLtr(ctx)) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            gravity = Gravity.CENTER_VERTICAL
            background = SimpleTheme.roundedOutline(
                SimpleTheme.card(ctx), SimpleTheme.line(ctx), 14, ctx)
            setPadding(
                SimpleTheme.dp(ctx, 14), SimpleTheme.dp(ctx, 10),
                SimpleTheme.dp(ctx, 14), SimpleTheme.dp(ctx, 10))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = SimpleTheme.dp(ctx, 8)
            }
            setOnClickListener { onTap() }
        }
        val texts = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleView = SimpleTheme.textView(ctx, 15f, SimpleTheme.text(ctx)).apply {
            text = title
            gravity = Gravity.START
            try { SimpleTheme.titleTypeface(ctx)?.let { typeface = it } } catch (_: Exception) {}
        }
        val valueView = SimpleTheme.textView(ctx, 13f, SimpleTheme.sub(ctx)).apply {
            text = value
            gravity = Gravity.START
            setPadding(0, SimpleTheme.dp(ctx, 3), 0, 0)
        }
        texts.addView(titleView)
        texts.addView(valueView)
        settingsRowTitles += titleView
        settingsRowValues += valueView
        row.addView(texts)
        parent.addView(row)
        return valueView
    }

    private fun refreshSettingsValues() {
        if (!::perAppValue.isInitialized) return
        val ctx: Context = this
        perAppValue.text = try { SplitTunnelStore.summaryText(ctx) } catch (_: Exception) { "" }
        // v1.17 (item 7): the settings «روش اتصال» row is gone —
        // the home method box is the only method pick, and it
        // repaints itself (refreshHomeBoxes below).
        languageValue.text = if (AppLanguage.lang(ctx) == "en") "English" else "فارسی"
        // The mode is named شب / روز / خودکار (v1.3) — never
        // «تیره» / «روشن».
        themeValue.text = when (SimpleTheme.mode(ctx)) {
            "night" -> L("شب", "Night")
            "day" -> L("روز", "Day")
            else -> L("خودکار", "Auto")
        }
        // v1.14 — a method change shows/hides the home exit box.
        try { refreshHomeBoxes() } catch (_: Exception) {}
        try { if (::psiphonValue.isInitialized) psiphonValue.text = psiphonSummary(ctx) } catch (_: Exception) {}
    }

    /** v1.14 — one-line summary of the Psiphon setup for the settings row:
     *  the method (مستقیم / Cdn fronting / Conduit) + the CDN
     *  provider when fronting + the library note. */
    private fun psiphonSummary(ctx: Context): String {
        val method = try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { "" }
        val methodLabel = when (method) {
            PsiphonMethodsPure.METHOD_AUTO -> L("اتصال خودکار", "Auto connect")
            PsiphonMethodsPure.METHOD_CDN -> "Cdn fronting"
            PsiphonMethodsPure.METHOD_CONDUIT -> "Conduit"
            else -> L("مستقیم", "Direct")
        }
        // v1.16 (item 6a): the provider is LABELLED — the old
        // "Cdn fronting · خودکار" read as if the METHOD were
        // "خودکار"; the "خودکار" is the CDN PROVIDER (auto).
        val provider = if (method == PsiphonMethodsPure.METHOD_CDN) {
            val p = try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { "" }
            " — " + L("ارائه‌دهنده: ", "Provider: ") + when (p) {
                PsiphonMethodsPure.CDN_AKAMAI -> "Akamai"
                PsiphonMethodsPure.CDN_FASTLY -> "Fastly"
                PsiphonMethodsPure.CDN_BUNNY -> "Bunny"
                PsiphonMethodsPure.CDN_EDGE -> L("CDN Edge IPs", "CDN Edge IPs")
                else -> L("خودکار", "Auto")
            }
        } else ""
        val lib = if (!PsiphonLibrary.present()) L(" · کتابخانه نصب نشده", " · library not installed") else ""
        return "$methodLabel$provider$lib"
    }

    /** v1.17 item 8(b) — the device's LAN IP
     *  (WifiManager.connectionInfo.ipAddress, little-endian),
     *  "" when it cannot be determined (no Wi-Fi / no address /
     *  no permission). Used by the LAN sharing row so the user
     *  sees the address other devices must use. */
    private fun lanIp(ctx: Context): String {
        return try {
            val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
                ?: return ""
            val ip = wm.connectionInfo?.ipAddress ?: 0
            if (ip == 0) return ""
            "${ip and 0xFF}.${(ip shr 8) and 0xFF}.${(ip shr 16) and 0xFF}.${(ip shr 24) and 0xFF}"
        } catch (_: Exception) { "" }
    }

    // ---------- themed dialogs ----------

    /** Every dialog in the app goes through this builder:
     *  in night mode the dialog window, title and buttons
     *  use the dark Material theme — v1.1 used the default
     *  builder, whose light window turned every dialog
     *  WHITE in night mode. */
    private fun themedDialog(ctx: Context): AlertDialog.Builder =
        AlertDialog.Builder(ctx, SimpleTheme.dialogTheme(ctx))

    /** v1.7 — dialog WIDTH (user order 2026-12-05): every
     *  dialog in the app opens on the SAME page (in-place,
     *  as before) but WIDE — the window stretches to the
     *  screen edges minus [DIALOG_SIDE_MARGIN_DP] on each
     *  side, so it lines up with the Settings rows (which
     *  sit 24dp in via the root padding; the dialog sits a
     *  touch closer to the edges, as ordered). Height stays
     *  WRAP_CONTENT — the box is no taller than before.
     *  Corners are ROUNDED ([DIALOG_RADIUS_DP]) and the
     *  window wears the themed card colour with a hairline
     *  outline instead of the theme's plain white
     *  sharp-cornered box. Call AFTER show(): the window
     *  exists only then. Every dialog goes through here:
     *  the option pickers, About, the logs popup, and the
     *  clear-confirm inside it. */
    private fun widenDialog(dialog: AlertDialog) {
        try {
            val w = dialog.window ?: return
            w.setBackgroundDrawable(SimpleTheme.roundedOutline(
                SimpleTheme.card(this), SimpleTheme.line(this),
                DIALOG_RADIUS_DP, this))
            val width = resources.displayMetrics.widthPixels -
                SimpleTheme.dp(this, DIALOG_SIDE_MARGIN_DP) * 2
            w.setLayout(width, WindowManager.LayoutParams.WRAP_CONTENT)
        } catch (_: Exception) {}
    }

    /** A beautiful picker (v1.3): a custom dialog — the title
     *  in 17sp bold, then one rounded row per option (15sp,
     *  12dp vertical padding): the selected row has the
     *  accent-soft background + accent text + a «✓» at the
     *  end; the others are plain text. Coherent purple in
     *  both modes, dark in night mode (themedDialog).
     *  Replaces the stock single-choice list for every
     *  Settings picker (method / language / night-day)
     *  and the first-open language menu. */
    private fun showOptionPicker(
        ctx: Context, title: String, items: Array<String>, current: Int,
        cancelable: Boolean = true,
        // v1.47 (item 2): the method picker shows NO Cancel
        // button (MethodPickerPure.SHOW_CANCEL_BUTTON = false —
        // the box is shorter); every other picker keeps the
        // default (Cancel shown). The picker stays dismissible
        // by outside-tap / back via [cancelable] either way.
        showCancel: Boolean = true,
        // v1.26 (item 2): an optional per-row icon (the method
        // dialog's WARP reload + Psiphon gear). Placed on the
        // row's physical LEFT side; its own tap never picks the row.
        accessory: ((Int, AlertDialog) -> View?)? = null,
        onPick: (Int) -> Unit
    ) {
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (AppLanguage.isLtr(ctx)) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            setPadding(
                SimpleTheme.dp(ctx, 20), SimpleTheme.dp(ctx, 16),
                SimpleTheme.dp(ctx, 20), SimpleTheme.dp(ctx, 8))
        }
        body.addView(SimpleTheme.textView(ctx, 17f, SimpleTheme.text(ctx), true).apply {
            text = title
            gravity = Gravity.START
            setPadding(0, 0, 0, SimpleTheme.dp(ctx, 12))
        })
        // v1.5: the exit picker lists ~70 countries — the body
        // scrolls inside the dialog instead of overflowing it.
        // Short pickers render exactly as before.
        val scroll = ScrollView(ctx).apply { addView(body) }
        val builder = themedDialog(ctx).setView(scroll).setCancelable(cancelable)
        if (cancelable && showCancel) builder.setNegativeButton(L("انصراف", "Cancel"), null)
        val dialog = builder.create()
        for ((index, item) in items.withIndex()) {
            val selected = index == current
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = if (AppLanguage.isLtr(ctx)) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
                background = if (selected) SimpleTheme.rounded(SimpleTheme.accentSoft(ctx), 12, ctx) else null
                setPadding(
                    SimpleTheme.dp(ctx, 14), SimpleTheme.dp(ctx, 12),
                    SimpleTheme.dp(ctx, 14), SimpleTheme.dp(ctx, 12))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = SimpleTheme.dp(ctx, 6)
                }
                setOnClickListener {
                    onPick(index)
                    dialog.dismiss()
                }
            }
            // v1.27 (item 1): the app has no android:supportsRtl, so
            // a layoutDirection of RTL is IGNORED and every row lays
            // out physically LTR (the v1.26 screenshot: the icon sat
            // right next to «وارپ» / «سایفون», and the rows were not
            // right-aligned). Rows are now laid out PHYSICALLY:
            // Persian — [icon]  ……  [text][✓]: the text at the
            // row's RIGHT edge exactly like «خودکار», the icon at
            // the far LEFT with padding from the card edge;
            // English mirrors it — [✓][text]  ……  [icon].
            val rtl = !AppLanguage.isLtr(ctx)
            row.layoutDirection = View.LAYOUT_DIRECTION_LTR
            val label = SimpleTheme.textView(ctx, 15f,
                if (selected) SimpleTheme.accent(ctx) else SimpleTheme.text(ctx), selected).apply {
                text = item
                gravity = (if (rtl) Gravity.RIGHT else Gravity.LEFT) or Gravity.CENTER_VERTICAL
                textAlignment = if (rtl) View.TEXT_ALIGNMENT_VIEW_END else View.TEXT_ALIGNMENT_VIEW_START
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val check = if (selected) SimpleTheme.textView(ctx, 16f, SimpleTheme.accent(ctx), true).apply {
                text = "✓"
                gravity = Gravity.CENTER
            } else null
            val icon = accessory?.invoke(index, dialog)
            if (rtl) {
                icon?.let { row.addView(it) }
                row.addView(label)
                check?.let { row.addView(it) }
            } else {
                check?.let { row.addView(it) }
                row.addView(label)
                icon?.let { row.addView(it) }
            }
            body.addView(row)
        }
        dialog.show()
        widenDialog(dialog)
    }

    private fun showMethodPicker() {
        val ctx: Context = this
        // v2ray removed in v1.3: خودکار / وارپ / سایفون only.
        // v1.9: سایفون joins (copied from MLM + Asha).
        // v1.14: reads/writes the home "home_method" pref —
        // the SAME key the home method box uses.
        val items = arrayOf(L("خودکار", "Automatic"), L("وارپ", "WARP"), L("سایفون", "Psiphon"))
        val keys = arrayOf(
            SimpleConnect.METHOD_AUTO, SimpleConnect.METHOD_WARP,
            SimpleConnect.METHOD_PSIPHON)
        // v1.19 (audit BUG-57): -1 when the stored method is no
        // longer listed (never highlight row 0 by accident).
        val current = keys.indexOf(homeMethod(ctx))
        // v1.26 (item 2): WARP row — reload icon (rescan the
        // existing WARP's endpoint IPs for a faster one);
        // Psiphon row — gear icon (the Psiphon settings panel,
        // the SAME showPsiphonSettings the Settings row opens).
        val accessory = { index: Int, dlg: AlertDialog ->
            when (keys[index]) {
                // v1.44 (UI 5d): the WARP row carries the reload
                // icon + a "?" on the same line, left of it, in
                // one thin-bordered box (warpRescanAccessory).
                SimpleConnect.METHOD_WARP -> warpRescanAccessory(ctx)
                // v1.39 (I) — the Psiphon row carries TWO icons:
                // the MANUAL scan (ic_search, v1.44 — the
                // magnifying glass, not the reload) and the
                // settings gear. The scan is an explicit tap
                // only; nothing auto-runs. v1.46: the two icons
                // sit in the SAME thin-bordered box as the WARP
                // row's icons (psiphonAccessory) — the v1.44
                // screenshot showed them as two separate, larger,
                // unboxed buttons.
                SimpleConnect.METHOD_PSIPHON -> psiphonAccessory(ctx)
                else -> null
            }
        }
        // v1.47 (item 2): NO Cancel button on this picker
        // (MethodPickerPure) — the box is shorter. It stays
        // dismissible by outside-tap and by back (cancelable).
        showOptionPicker(ctx, L("روش اتصال", "Connection method"), items, current,
            showCancel = MethodPickerPure.SHOW_CANCEL_BUTTON, accessory = accessory) { which ->
            // v1.34 (user order 2026-12-07): a Psiphon pick is TWO
            // steps — step 1 (مستقیم / Cdn fronting) then, for Cdn
            // fronting, step 2 (the CDN provider, default خودکار).
            // Auto / وارپ keep the one-tap path below (incl. the
            // connected-defer toast).
            if (keys[which] == SimpleConnect.METHOD_PSIPHON) {
                showPsiphonMethodStep1()
                return@showOptionPicker
            }
            // v1.19 (audit BUG-29): the METHOD picker live-edited
            // prefs while connected — the pick is DEFERRED to the
            // next connect (toast, no repaint from prefs). The
            // EXIT picker stays live (user item 6 — it switches).
            if (try { SimpleConnect.isConnected(ctx) } catch (_: Exception) { false }) {
                setHomeMethod(ctx, keys[which])
                Toast.makeText(ctx, L("از اتصال بعدی اعمال می‌شود", "Applies from the next connection"), Toast.LENGTH_SHORT).show()
                refreshSettingsValues()
                return@showOptionPicker
            }
            setHomeMethod(ctx, keys[which])
            refreshSettingsValues()
        }
    }

    /** v1.34 (user order 2026-12-07) — step 1 of the home Psiphon
     *  pick: a small page (the app's own showOptionPicker style —
     *  same dialog, radius, colours, typography as every other
     *  picker) with two options: مستقیم and Cdn fronting.
     *  مستقیم saves the pick at once; Cdn fronting saves the
     *  method and opens step 2 (the CDN provider). Cancelling
     *  saves nothing — the home method stays as it was. */
    private fun showPsiphonMethodStep1() {
        val ctx: Context = this
        val items = PsiphonMethodPickerPure.step1Labels(AppLanguage.isEnglish(ctx)).toTypedArray()
        val keys = PsiphonMethodPickerPure.STEP1_KEYS.toTypedArray()
        val cur = PsiphonMethodPickerPure.step1Current(try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { "" })
        showOptionPicker(ctx, L("سایفون", "Psiphon"), items, cur) { which ->
            val picked = keys[which]
            if (picked == PsiphonMethodsPure.METHOD_CDN) {
                // The flow is not finished — step 2 follows, so
                // no "applies from the next connection" toast yet.
                applyPsiphonHomePick(ctx, picked, toastIfConnected = false)
                showCdnProviderStep2()
            } else {
                applyPsiphonHomePick(ctx, picked, toastIfConnected = true)
            }
        }
    }

    /** v1.34 — step 2 of the home Psiphon pick: the CDN provider.
     *  Same picker style as step 1 and as the settings provider
     *  row; the default is خودکار (the stored provider, or auto
     *  when nothing was picked before). Cancelling leaves the
     *  provider as it was (the method is already saved as cdn).
     *  Deliberately NO provider scan here: the home pick only saves. */
    private fun showCdnProviderStep2() {
        val ctx: Context = this
        val items = PsiphonMethodPickerPure.step2Labels(AppLanguage.isEnglish(ctx)).toTypedArray()
        val keys = PsiphonMethodPickerPure.STEP2_KEYS.toTypedArray()
        val cur = PsiphonMethodPickerPure.step2Current(try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { "" })
        showOptionPicker(ctx, L("ارائه‌دهندهٔ CDN", "CDN provider"), items, cur) { which ->
            try { PsiphonOptions.setCdnProvider(ctx, keys[which]) } catch (_: Exception) {}
            if (try { SimpleConnect.isConnected(ctx) } catch (_: Exception) { false }) {
                Toast.makeText(ctx, L("از اتصال بعدی اعمال می‌شود", "Applies from the next connection"), Toast.LENGTH_SHORT).show()
            }
            refreshSettingsValues()
        }
    }

    /** v1.34: saves a home Psiphon pick — the home method becomes
     *  psiphon (which resets the exit to its default, as any home
     *  method pick does) and the Psiphon sub-method is stored with
     *  it — then repaints. While connected the pick is deferred to
     *  the next connect (BUG-29 rule — toast, no live re-dial). */
    private fun applyPsiphonHomePick(ctx: Context, subMethod: String, toastIfConnected: Boolean) {
        setHomeMethod(ctx, SimpleConnect.METHOD_PSIPHON)
        try { PsiphonOptions.setPsiphonMethod(ctx, subMethod) } catch (_: Exception) {}
        if (toastIfConnected && (try { SimpleConnect.isConnected(ctx) } catch (_: Exception) { false })) {
            Toast.makeText(ctx, L("از اتصال بعدی اعمال می‌شود", "Applies from the next connection"), Toast.LENGTH_SHORT).show()
        }
        refreshSettingsValues()
    }

    /** v1.34: the at-rest method-box label. For a Psiphon pick it
     *  names the stored sub-method + provider (what the next tap
     *  will dial — «سایفون — مستقیم» / «سایفون — CDN fronting
     *  (Fastly)»); every other method uses the plain
     *  HomeMethodLabelPure label. */
    private fun pickedMethodLabel(method: String, exit: String): String {
        if (method != SimpleConnect.METHOD_PSIPHON) return HomeMethodLabelPure.label(method, exit, AppLanguage.isEnglish(this))
        val storedMethod = try { PsiphonOptions.psiphonMethod(this) } catch (_: Exception) { PsiphonMethodsPure.METHOD_DIRECT }
        val pickedProvider = try { PsiphonOptions.cdnProvider(this) } catch (_: Exception) { PsiphonMethodsPure.CDN_AUTO }
        return HomeMethodLabelPure.pickedPsiphonLabel(storedMethod, pickedProvider, AppLanguage.isEnglish(this))
    }

    /** v1.46 — the ONE thin-bordered box both method rows'
     *  accessory icons sit in (extracted from the v1.44 WARP
     *  box, pixel-identical): accentSoft fill, a 1dp accent
     *  outline, 10dp corners, 4dp padding, the v1.27 physical
     *  margins (a comfortable gap from the card's edge on the
     *  outer side and from the label on the inner side). The
     *  Psiphon row used to build two separate 34dp buttons
     *  with their own backgrounds instead — the 01:55
     *  screenshot showed the mismatch. */
    private fun accessoryIconBox(ctx: Context): LinearLayout =
        LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = SimpleTheme.roundedOutline(SimpleTheme.accentSoft(ctx), SimpleTheme.accent(ctx), 10, ctx)
            setPadding(SimpleTheme.dp(ctx, 4), SimpleTheme.dp(ctx, 4), SimpleTheme.dp(ctx, 4), SimpleTheme.dp(ctx, 4))
            val rtl = !AppLanguage.isLtr(ctx)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = SimpleTheme.dp(ctx, if (rtl) 10 else 8)
                rightMargin = SimpleTheme.dp(ctx, if (rtl) 8 else 10)
            }
        }

    /** v1.46 — one icon INSIDE an [accessoryIconBox] (the
     *  WARP reload's shape, extracted verbatim): 30dp, 6dp
     *  padding, accent tint, NO individual background (the
     *  box is the background), consumes its own tap. */
    private fun accessoryBoxIcon(ctx: Context, res: Int, description: String, onTap: (ImageView) -> Unit): View =
        ImageView(ctx).apply {
            setImageResource(res)
            contentDescription = description
            try { setColorFilter(Color.parseColor(SimpleTheme.accent(ctx))) } catch (_: Exception) {}
            val pad = SimpleTheme.dp(ctx, 6)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(SimpleTheme.dp(ctx, 30), SimpleTheme.dp(ctx, 30))
            isClickable = true
            setOnClickListener { onTap(this) }
        }

    /** v1.44 (UI 5d) — the WARP row's accessory: the reload icon
     *  (rescan the existing WARP's endpoint IPs) PLUS a "?" on
     *  the SAME line, on the LEFT side, next to the reload —
     *  both wrapped in ONE thin-bordered box so the "?" clearly
     *  belongs to the reload. The icons inside the box carry no
     *  individual background (the box is the background).
     *  v1.46: the box + the reload are the shared
     *  [accessoryIconBox] / [accessoryBoxIcon] — the Psiphon
     *  row uses the identical box now. */
    private fun warpRescanAccessory(ctx: Context): View {
        val box = accessoryIconBox(ctx)
        val help = SimpleTheme.textView(ctx, 16f, SimpleTheme.accent(ctx), true).apply {
            text = "?"
            gravity = Gravity.CENTER
            contentDescription = L("این دکمه چیست؟", "What is this button?")
            val pad = SimpleTheme.dp(ctx, 6)
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(SimpleTheme.dp(ctx, 30), SimpleTheme.dp(ctx, 30))
            isClickable = true
            setOnClickListener { showWarpRescanHelp() }
        }
        val reload = accessoryBoxIcon(ctx, R.drawable.ic_reload,
            L("اسکن دوبارهٔ آی‌پی وارپ", "Rescan WARP IPs")) { startWarpRescan(it) }
        box.addView(help)
        box.addView(reload)
        return box
    }

    /** v1.46 — the Psiphon row's accessory: the MANUAL scan
     *  (ic_search) + the settings gear, BOTH in the SAME
     *  thin-bordered box as the WARP row's icons
     *  ([accessoryIconBox] + [accessoryBoxIcon] — same box
     *  style, same 30dp icon size). Actions unchanged: the
     *  scan is an explicit tap only (nothing auto-runs), the
     *  gear opens the same Psiphon settings panel. */
    private fun psiphonAccessory(ctx: Context): View {
        val box = accessoryIconBox(ctx)
        box.addView(accessoryBoxIcon(ctx, R.drawable.ic_search,
            L("اسکن خودکار سایفون", "Auto-scan Psiphon")) { _ -> runManualPsiphonScan() })
        box.addView(accessoryBoxIcon(ctx, R.drawable.ic_settings,
            L("تنظیمات سایفون", "Psiphon settings")) { _ -> showPsiphonSettings(compact = true) })
        return box
    }

    /** v1.44 (UI 5d) — the small in-page explanation the "?"
     *  opens: what the WARP reload icon does. Brief, Persian
     *  first; no navigation, no new page. Wording (bug 7):
     *  Hark's proposal, unchanged — after the bug-7 fix the
     *  rescan winner IS kept for the next connect (it becomes
     *  the remembered pair), so the wording is exactly true.
     *  v1.46: the dialog now goes through [widenDialog] like
     *  every other dialog — it was the ONE themedDialog that
     *  showed without it, so its window kept the stock
     *  Material grey box (the 01:54 screenshot: a light-grey
     *  box clashing with the dark sheet) instead of the app's
     *  dark card colour, rounded corners and wide layout. */
    private fun showWarpRescanHelp() {
        val ctx: Context = this
        themedDialog(ctx)
            .setTitle(L("دکمهٔ اسکن وارپ", "WARP rescan button"))
            .setMessage(L(
                "آی‌پی‌های وارپ رو روی اینترنت فعلیت تست می‌کنه و سریع‌ترین رو برای اتصال بعدی نگه می‌داره.",
                "It tests the WARP IPs on your current network and keeps the fastest one for the next connection."))
            .setPositiveButton(L("باشه", "OK"), null)
            .show().also { widenDialog(it) }
    }

    /** v1.26 (item 2) — the WARP reload icon: rescan the existing
     *  WARP identity's endpoint IPs (SimpleConnect.rescanWarpGateways
     *  — the shared TCP sweep + stability re-check) and report the
     *  result in a toast. The icon spins while the scan runs. */
    private fun startWarpRescan(icon: ImageView) {
        val app = applicationContext
        // v1.29 (item 4): no scan while ANY VPN is active.
        if (VpnDetect.isAnyVpnActive(this)) {
            Toast.makeText(this, L(VpnScanGatePure.BLOCKED_FA, VpnScanGatePure.BLOCKED_EN), Toast.LENGTH_LONG).show()
            return
        }
        if (SimpleConnect.isWarpRescanRunning()) {
            Toast.makeText(this, L("اسکن در حال اجراست…", "A rescan is already running…"), Toast.LENGTH_SHORT).show()
            return
        }
        val spin = android.animation.ObjectAnimator.ofFloat(icon, View.ROTATION, 0f, 360f).apply {
            duration = 900
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
        }
        Toast.makeText(this, L("در حال اسکن آی‌پی‌های وارپ…", "Scanning WARP IPs…"), Toast.LENGTH_SHORT).show()
        spin.start()
        SimpleConnect.rescanWarpGateways(app) { r ->
            runOnUiThread {
                try { spin.cancel(); icon.rotation = 0f } catch (_: Exception) {}
                val msg = when {
                    r.refused == "connected" -> L("اول اتصال را قطع کنید، بعد اسکن کنید", "Disconnect first, then rescan")
                    r.refused == "vpn" -> L(VpnScanGatePure.BLOCKED_FA, VpnScanGatePure.BLOCKED_EN)
                    r.refused == "vpn-aborted" -> L(VpnScanGatePure.ABORTED_FA, VpnScanGatePure.ABORTED_EN)
                    r.refused == "no-warp" -> L("هنوز وارپی ساخته نشده — یک بار با وارپ وصل شوید", "No WARP yet — connect with WARP once first")
                    r.refused == "running" -> L("اسکن در حال اجراست…", "A rescan is already running…")
                    r.winner != null -> L("سریع‌ترین آی‌پی: ${r.winner} (${r.latencyMs}ms) — در اتصال بعدی استفاده می‌شود",
                        "Fastest IP: ${r.winner} (${r.latencyMs}ms) — used on the next connect")
                    else -> L("آی‌پی سالمی پیدا نشد — آی‌پی فعلی حفظ شد", "No healthy IP found — the current one is kept")
                }
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** v1.14 — the Psiphon settings page: GROUPED BY THE NEW
     *  METHOD (user order 2026-12-05, v1.14 spec). The page
     *  shows the auto-scan row (unchanged: runs by itself only
     *  when the VPN is off — v1.12 rule) + the method picker
     *  (مستقیم / Cdn fronting / Conduit, via
     *  PsiphonOptions.psiphonMethod / setPsiphonMethod) and
     *  below it ONLY the option rows returned by
     *  PsiphonMethodsPure.optionsForMethod(method) for the
     *  picked method; switching the method re-groups at once.
     *  The CDN provider row (خودکار / Akamai / Fastly / Bunny,
     *  via PsiphonOptions.cdnProvider / setCdnProvider) belongs
     *  to the Cdn-fronting group. The old rung-pin grouping
     *  (A/E/D/C/P/X boxes) and the shared box are gone — every
     *  option renders through the option-key dispatcher, so a
     *  key the dispatcher does not know is logged, never
     *  rendered as garbage.
     *
     *  Text fields use [showTextInput] with the pure validators,
     *  so an invalid port / SNI / pairing link is refused with
     *  its reason, never saved silently.
     *
     *  v1.13 — AGGRESSIVE ESTABLISHMENT is gone from the config:
     *  the field does not exist in tunnel-core 2.0.39 (v1.12's
     *  always-ON was a silent no-op in the library); the toggle
     *  stays gone from this page and no builder emits the flag.
     */
    /** Normalize a Psiphon option key from
     *  PsiphonMethodsPure.optionsForMethod for the dispatcher:
     *  lowercase, no underscores, no "psiphon" prefix — so
     *  "psiphon_protocol", "protocol" and "PROTOCOL" all match
     *  the same row. */
    private fun normalizePsiphonOptionKey(key: String): String =
        key.lowercase().replace("_", "").removePrefix("psiphon")

    /** v1.26 (item 2): [compact] = opened from the gear on the
     *  home method dialog's Psiphon row — the SAME page (same rows,
     *  same prefs, same scan), as a smaller panel on top of the
     *  home screen (narrower, height capped; the rows scroll). */
    private fun showPsiphonSettings(compact: Boolean = false) {
        val ctx: Context = this
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SimpleTheme.dp(ctx, 8)
            }
        }
        val valueViews = mutableListOf<Pair<TextView, () -> String>>()
        fun row(title: String, value: () -> String, onTap: () -> Unit) {
            val v = addSettingsRow(ctx, list, title, value()) { onTap() }
            valueViews += v to value
        }
        fun refreshRows() {
            for ((v, fn) in valueViews) { try { v.text = fn() } catch (_: Exception) {} }
            try { refreshSettingsValues() } catch (_: Exception) {}
            try { refreshHomeBoxes() } catch (_: Exception) {}
        }
        /** A small explanatory line inside a box (the C box). */
        fun note(text: String) {
            val n = SimpleTheme.textView(ctx, 13f, SimpleTheme.sub(ctx)).apply {
                this.text = text
                gravity = Gravity.START
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = SimpleTheme.dp(ctx, 8)
                }
            }
            list.addView(n)
        }
        val onOff = { on: Boolean -> if (on) L("روشن", "On") else L("خاموش", "Off") }
        // v1.11 — auto-scanner row (user order 2026-12-05): discovers
        // and fills SNI meek, Akamai SNI, Fastly SNI, CDN Edge IPs and
        // 10 clean IPs with real TLS verification, so the user never
        // hunts them manually. Scanning is off the main thread;
        // progress shows in this row.
        var scanStatusFa = if (PsiphonOptions.autoScanned(ctx)) L("اسکن شده", "Scanned")
            else L("هنوز اسکن نشده", "Not scanned yet")
        var scanStatusEn = if (PsiphonOptions.autoScanned(ctx)) "Scanned" else "Not scanned yet"
        // v1.29 (item 4): the scan row reads «disabled» while any VPN is on.
        if (try { VpnDetect.isAnyVpnActive(ctx) } catch (_: Exception) { false }) {
            scanStatusFa = VpnScanGatePure.rowStatus(true, scanStatusFa)
            scanStatusEn = "Disabled — a VPN is on"
        }
        var scanRunning = false
        var runScan: (() -> Unit)? = null
        /** v1.14 — option keys the dispatcher knows (normalized
         *  — see normalizePsiphonOptionKey). A key from
         *  optionsForMethod that is not here is logged, never
         *  rendered. v1.15: the five CDN keys the v1.14 page never
         *  knew (item 6 — the scanner filled them, the connect
         *  used them, but the page logged "Unknown Psiphon option
         *  key" and never rendered them) are here now, so opening
         *  Psiphon settings logs ZERO unknown-key lines. */
        val knownOptionKeys = setOf("protocol", "localport", "localsocksport", "socksport",
            "httpport", "lansharing", "optimizedmode", "meeksni", "akamaisni", "fastlysni",
            "cdnedgeips", "edgeips", "cleanips", "cleanipmax", "maxcleanips", "splittunnelir",
            "pairinglink", "proxyurl", "proxyserver", "cdnprovider",
            "cdnedgeakamai", "cdnedgefastly", "cdnedgebunny", "bunnysni",
            // v1.39 A6/A13: the CDN protocol toggles + TLS profile.
            "cdnprotocols", "tlsprofile")
        /** Rebuild the page for the CURRENT method (v1.12 grouping):
         *  clears the list and re-adds the scan + method rows, the
         *  shared box, and only the picked method's box (all boxes
         *  under auto). Called once at open and on every method
         *  switch. */
        /** Rebuild the page for the CURRENT method (v1.14 grouping):
         *  clears the list and re-adds the scan + method rows and
         *  ONLY the picked method's option rows (from
         *  PsiphonMethodsPure.optionsForMethod). Called once at
         *  open and on every method switch. */
        fun buildRows() {
            list.removeAllViews()
            valueViews.clear()
            // v1.14 — the page is grouped by the NEW Psiphon
            // method (مستقیم / Cdn fronting / Conduit): the scan
            // row + the method picker are always shown, and below
            // them ONLY the option rows returned by
            // PsiphonMethodsPure.optionsForMethod(method).
            val method = try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { "" }
            val options = try { PsiphonMethodsPure.optionsForMethod(method) } catch (_: Exception) { emptyList<String>() }
            fun has(key: String): Boolean =
                options.any { normalizePsiphonOptionKey(it) == key }
            /** One option row, shown only when the picked
             *  method's option list contains [key]. */
            fun optRow(key: String, title: String, value: () -> String, onTap: () -> Unit) {
                if (has(key)) row(title, value, onTap)
            }
            // v1.14 — an option key the dispatcher does not know
            // is logged, never rendered as garbage.
            for (k in options) {
                if (normalizePsiphonOptionKey(k) !in knownOptionKeys) {
                    try { AppLog.append(ctx, "simple", "کلید گزینهٔ سایفون ناشناخته: $k", "Unknown Psiphon option key: $k") } catch (_: Exception) {}
                }
            }
            // Page controls — always shown, above the options.
            row(L("اسکن خودکار", "Auto scan"), { L(scanStatusFa, scanStatusEn) }) {
                runScan?.invoke()
            }
            row(L("روش اتصال سایفون", "Psiphon method"), {
                when (try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { "" }) {
                    PsiphonMethodsPure.METHOD_AUTO -> L("اتصال خودکار", "Auto connect")
                    PsiphonMethodsPure.METHOD_CDN -> "Cdn fronting"
                    PsiphonMethodsPure.METHOD_CONDUIT -> "Conduit"
                    else -> L("مستقیم", "Direct")
                }
            }) {
                // v1.15 — «اتصال خودکار» is the FIRST option (user
                // order 2026-12-05 ~20:03 Tehran): a quick test
                // between مستقیم and Cdn fronting, first verified
                // winner (see PsiphonConnect.connectAutoMethod).
                val items = arrayOf(L("اتصال خودکار", "Auto connect"), L("مستقیم", "Direct"), "Cdn fronting", "Conduit")
                val keys = arrayOf(
                    PsiphonMethodsPure.METHOD_AUTO, PsiphonMethodsPure.METHOD_DIRECT,
                    PsiphonMethodsPure.METHOD_CDN, PsiphonMethodsPure.METHOD_CONDUIT)
                val cur = keys.indexOf(try { PsiphonOptions.psiphonMethod(ctx) } catch (_: Exception) { "" }).coerceAtLeast(0)
                showOptionPicker(ctx, L("روش اتصال سایفون", "Psiphon method"), items, cur) { which ->
                    PsiphonOptions.setPsiphonMethod(ctx, keys[which])
                    buildRows()
                    refreshRows()
                    try { refreshSettingsValues() } catch (_: Exception) {}
                }
            }
            /** The CDN provider value label + picker (v1.14 —
             *  the provider row belongs to the Cdn-fronting
             *  group). */
            fun cdnProviderLabel(): String = when (try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { "" }) {
                PsiphonMethodsPure.CDN_AKAMAI -> "Akamai"
                PsiphonMethodsPure.CDN_FASTLY -> "Fastly"
                PsiphonMethodsPure.CDN_BUNNY -> "Bunny"
                PsiphonMethodsPure.CDN_EDGE -> L("CDN Edge IPs", "CDN Edge IPs")
                else -> L("خودکار", "Auto")
            }
            fun showCdnProviderPicker() {
                val items = arrayOf(L("خودکار", "Auto"), "Akamai", "Fastly", "Bunny",
                    L("CDN Edge IPs", "CDN Edge IPs"))
                val keys = arrayOf(
                    PsiphonMethodsPure.CDN_AUTO, PsiphonMethodsPure.CDN_AKAMAI,
                    PsiphonMethodsPure.CDN_FASTLY, PsiphonMethodsPure.CDN_BUNNY,
                    PsiphonMethodsPure.CDN_EDGE)
                val cur = keys.indexOf(try { PsiphonOptions.cdnProvider(ctx) } catch (_: Exception) { "" }).coerceAtLeast(0)
                showOptionPicker(ctx, L("ارائه‌دهندهٔ CDN", "CDN provider"), items, cur) { which ->
                    PsiphonOptions.setCdnProvider(ctx, keys[which])
                    refreshRows()
                    // v1.39 (I): picking a provider only SAVES the
                    // pick — it never triggers a scan any more
                    // (the v1.16 runProviderScan is deleted). The
                    // scan runs only on the explicit scan tap.
                }
            }
            // v1.14 — every option below renders only when
            // optionsForMethod(method) lists its key. (The old
            // "protocol" row is gone: the method picker IS the
            // protocol choice now — direct / cdn / conduit.)
            optRow("localport", L("پورت محلی SOCKS", "Local SOCKS port"), { "${PsiphonOptions.localPort(ctx)}" }) {
                showTextInput(ctx, L("پورت محلی SOCKS", "Local SOCKS port"),
                    "${PsiphonOptions.localPort(ctx)}", android.text.InputType.TYPE_CLASS_NUMBER) { raw ->
                    val port = raw.trim().toIntOrNull()
                    when {
                        port == null -> L("عدد نیست", "Not a number")
                        PsiphonOptionsPure.validatePort(port) != null ->
                            PsiphonOptionsPure.validatePort(port)!!
                        else -> { PsiphonOptions.setLocalPort(ctx, port); refreshRows(); null }
                    }
                }
            }
            optRow("httpport", L("پورت HTTP", "HTTP port"), { "${PsiphonOptions.httpPort(ctx)}" }) {
                showTextInput(ctx, L("پورت HTTP", "HTTP port"),
                    "${PsiphonOptions.httpPort(ctx)}", android.text.InputType.TYPE_CLASS_NUMBER) { raw ->
                    val port = raw.trim().toIntOrNull()
                    when {
                        port == null -> L("عدد نیست", "Not a number")
                        PsiphonOptionsPure.validatePort(port) != null ->
                            PsiphonOptionsPure.validatePort(port)!!
                        else -> { PsiphonOptions.setHttpPort(ctx, port); refreshRows(); null }
                    }
                }
            }
            optRow("lansharing", L("اشتراک‌گذاری در شبکهٔ محلی", "LAN sharing"), {
                // v1.17 item 8(b): when ON the row shows the LAN
                // proxy address/port other devices must use
                // ("روشن — 192.168.1.5:10810"), not a bare "روشن".
                // v1.19 (audit BUG-24): the ACTUAL port (the
                // service writes psiphon_http_port.txt when it
                // listens), not the configured one — the library
                // ignores LocalHttpProxyPort, so the configured
                // value was a lie. A mismatch warns; no LAN IP
                // says so instead of "— :10810".
                val actualPort = try {
                    java.io.File(filesDir, "psiphon_http_port.txt").readText().trim().toIntOrNull()
                } catch (_: Exception) { null }
                val configuredPort = PsiphonOptions.httpPort(ctx)
                val lanPort = actualPort ?: configuredPort
                val portNote = if (actualPort != null && actualPort != configuredPort)
                    " (${L("پیکربندی‌شده", "configured")} $configuredPort)" else ""
                val ip = lanIp(ctx)
                val ipText = if (ip.isBlank()) L("وای‌فای خاموش است", "Wi-Fi is off") else ip
                PsiphonLanLabelPure.label(PsiphonOptions.lanSharing(ctx), ipText,
                    lanPort, onOff(false), onOff(true)) + portNote
            }) {
                val cur = if (PsiphonOptions.lanSharing(ctx)) 0 else 1
                showOptionPicker(ctx, L("اشتراک‌گذاری در شبکهٔ محلی", "LAN sharing"),
                    arrayOf(L("روشن", "On"), L("خاموش", "Off")), cur) { which ->
                    PsiphonOptions.setLanSharing(ctx, which == 0)
                    refreshRows()
                }
            }
            optRow("optimizedmode", L("حالت بهینه", "Optimized mode"), { onOff(PsiphonOptions.optimizedMode(ctx)) }) {
                val cur = if (PsiphonOptions.optimizedMode(ctx)) 0 else 1
                showOptionPicker(ctx, L("حالت بهینه", "Optimized mode"),
                    arrayOf(L("روشن", "On"), L("خاموش", "Off")), cur) { which ->
                    PsiphonOptions.setOptimizedMode(ctx, which == 0)
                    refreshRows()
                }
            }
            // v1.14 — CDN-fronting options (SNI + edge IPs).
            optRow("meeksni", L("SNI (meek)", "Meek SNI"), { PsiphonOptions.meekSni(ctx) }) {
                showTextInput(ctx, L("SNI (meek)", "Meek SNI"), PsiphonOptions.meekSni(ctx),
                    android.text.InputType.TYPE_CLASS_TEXT) { raw ->
                    val v = raw.trim()
                    when {
                        v.isEmpty() -> L("خالی نباشد", "Must not be empty")
                        !PsiphonOptionsPure.isValidSniHost(v) -> L("نام میزبان معتبر نیست", "Not a valid hostname")
                        else -> { PsiphonOptions.setSniFromUser(ctx, "meek", v); refreshRows(); null }
                    }
                }
            }
            optRow("akamaisni", L("Akamai SNI", "Akamai SNI"), { PsiphonOptions.akamaiSni(ctx).ifBlank { "—" } }) {
                showTextInput(ctx, L("Akamai SNI", "Akamai SNI"), PsiphonOptions.akamaiSni(ctx),
                    android.text.InputType.TYPE_CLASS_TEXT) { raw ->
                    val v = raw.trim()
                    if (v.isNotEmpty() && !PsiphonOptionsPure.isValidSniHost(v))
                        L("نام میزبان معتبر نیست", "Not a valid hostname")
                    else { PsiphonOptions.setSniFromUser(ctx, PsiphonMethodsPure.CDN_AKAMAI, v); refreshRows(); null }
                }
            }
            optRow("fastlysni", L("Fastly SNI", "Fastly SNI"), { PsiphonOptions.fastlySni(ctx).ifBlank { "—" } }) {
                showTextInput(ctx, L("Fastly SNI", "Fastly SNI"), PsiphonOptions.fastlySni(ctx),
                    android.text.InputType.TYPE_CLASS_TEXT) { raw ->
                    val v = raw.trim()
                    if (v.isNotEmpty() && !PsiphonOptionsPure.isValidSniHost(v))
                        L("نام میزبان معتبر نیست", "Not a valid hostname")
                    else { PsiphonOptions.setSniFromUser(ctx, PsiphonMethodsPure.CDN_FASTLY, v); refreshRows(); null }
                }
            }
            // v1.15 (item 6) — Bunny SNI: the scanner fills it
            // (TLS-verified); editable like the other SNIs. The
            // SNI candidates are unverified guesswork (v1.14) —
            // the scanner's TLS+cert gate is the only protection,
            // so a value that never verified stays blank.
            optRow("bunnysni", L("Bunny SNI", "Bunny SNI"), { PsiphonOptions.bunnySni(ctx).ifBlank { "—" } }) {
                showTextInput(ctx, L("Bunny SNI", "Bunny SNI"), PsiphonOptions.bunnySni(ctx),
                    android.text.InputType.TYPE_CLASS_TEXT) { raw ->
                    val v = raw.trim()
                    if (v.isNotEmpty() && !PsiphonOptionsPure.isValidSniHost(v))
                        L("نام میزبان معتبر نیست", "Not a valid hostname")
                    else { PsiphonOptions.setSniFromUser(ctx, PsiphonMethodsPure.CDN_BUNNY, v); refreshRows(); null }
                }
            }
            // v1.16 (item 8): the row shows a COUNT, not the
            // full list — the full list fills the screen (~40
            // IPs); the list itself is seen in the capped
            // dialog on tap.
            optRow("cdnedgeips", L("CDN Edge IPs", "CDN Edge IPs"), {
                val n = PsiphonOptions.cdnEdgeIps(ctx).split(',', '\n').count { it.trim().isNotEmpty() }
                if (n > 0) L("$n آی‌پی", "$n IPs") else "—"
            }) {
                showTextInput(ctx, L("CDN Edge IPs", "CDN Edge IPs"), PsiphonOptions.cdnEdgeIps(ctx),
                    android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) { raw ->
                    val bad = PsiphonOptionsPure.parseCdnEdgeIps(raw)
                        .firstOrNull { !PsiphonOptionsPure.isValidIpOrCidr(it) }
                    if (bad != null) L("آی‌پی نامعتبر: $bad", "Invalid IP: $bad")
                    else { PsiphonOptions.setCdnEdgeIps(ctx, raw.trim()); refreshRows(); null }
                }
            }
            // v1.39 (H) — the per-provider edge IPs: TWO lists per
            // provider now. The SCAN-filled list (the auto-scan
            // writes it) and the USER-entered list (this editor
            // writes it, a separate store — so the app can tell
            // user values from scanned values). The row shows
            // both counts; the tap opens the editor (add / edit /
            // delete one IP, reset to the scanned defaults). User
            // values feed the pair verify as candidates FIRST and
            // are still TLS-checked, so a typo or dead entry
            // cannot poison the dial. The SNI rows are untouched.
            fun edgeCount(provider: String): String {
                val scanned = PsiphonOptions.cdnEdgeIpsForProvider(ctx, provider)
                    .split(',', '\n').count { it.trim().isNotEmpty() }
                val users = try { PsiphonOptions.userEdgeIpsFor(ctx, provider).size } catch (_: Exception) { 0 }
                return when {
                    users > 0 && scanned > 0 -> L("$users آی‌پی شما · $scanned اسکن‌شده", "$users yours · $scanned scanned")
                    users > 0 -> L("$users آی‌پی شما", "$users yours")
                    scanned > 0 -> L("$scanned آی‌پی", "$scanned IPs")
                    else -> "—"
                }
            }
            optRow("cdnedgeakamai", L("Akamai Edge IPs", "Akamai Edge IPs"), { edgeCount(PsiphonMethodsPure.CDN_AKAMAI) }) {
                showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_AKAMAI, "Akamai") { refreshRows() }
            }
            optRow("cdnedgefastly", L("Fastly Edge IPs", "Fastly Edge IPs"), { edgeCount(PsiphonMethodsPure.CDN_FASTLY) }) {
                showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_FASTLY, "Fastly") { refreshRows() }
            }
            optRow("cdnedgebunny", L("Bunny Edge IPs", "Bunny Edge IPs"), { edgeCount(PsiphonMethodsPure.CDN_BUNNY) }) {
                showCdnIpEditor(ctx, PsiphonMethodsPure.CDN_BUNNY, "Bunny") { refreshRows() }
            }
            // v1.39 (A #6) — the CDN protocols the dial offers
            // (MahsaNG lets the user uncheck one; ours always sent
            // all three). Default: all three.
            optRow("cdnprotocols", L("پروتکل‌های CDN", "CDN protocols"), {
                CdnProtocolPure.sanitize(PsiphonOptions.cdnProtocols(ctx)).joinToString(" · ")
            }) {
                val all = CdnProtocolPure.ALL.toTypedArray()
                val enabled = CdnProtocolPure.sanitize(PsiphonOptions.cdnProtocols(ctx))
                val checked = all.map { it in enabled }.toBooleanArray()
                themedDialog(ctx)
                    .setTitle(L("پروتکل‌های CDN", "CDN protocols"))
                    .setMultiChoiceItems(all, checked) { _, which, isChecked -> checked[which] = isChecked }
                    .setPositiveButton(L("باشه", "OK")) { _, _ ->
                        PsiphonOptions.setCdnProtocols(ctx, all.filterIndexed { i, _ -> checked[i] })
                        refreshRows()
                    }
                    .setNegativeButton(L("انصراف", "Cancel"), null)
                    .show()
            }
            // v1.39 (A #13) — the TLS profile pick (MahsaNG: auto
            // (random)). Auto omits LimitTLSProfiles (the library
            // picks one at random); a named profile emits a
            // 1-element limit (SniPinPure).
            optRow("tlsprofile", L("پروفایل TLS", "TLS profile"), {
                val p = PsiphonOptions.tlsProfile(ctx)
                if (p.isBlank() || p.equals(SniPinPure.TLS_PROFILE_AUTO, ignoreCase = true)) L("خودکار (تصادفی)", "Auto (random)") else p
            }) {
                val items = arrayOf(L("خودکار (تصادفی)", "Auto (random)")) + SniPinPure.SUPPORTED_TLS_PROFILES.toTypedArray()
                val keys = arrayOf(SniPinPure.TLS_PROFILE_AUTO) + SniPinPure.SUPPORTED_TLS_PROFILES.toTypedArray()
                val cur = keys.indexOf(PsiphonOptions.tlsProfile(ctx)).coerceAtLeast(0)
                showOptionPicker(ctx, L("پروفایل TLS", "TLS profile"), items, cur) { which ->
                    PsiphonOptions.setTlsProfile(ctx, keys[which])
                    refreshRows()
                }
            }
            // v1.14 — clean-IP options.
            // v1.16 (item 8): the row shows a COUNT, not the
            // full list (same tall-list bug as CDN Edge IPs).
            optRow("cleanips", L("آی‌پی‌های تمیز (E)", "Clean IPs (E)"), {
                val n = PsiphonOptions.cleanIps(ctx).split(',', '\n').count { it.trim().isNotEmpty() }
                if (n > 0) L("$n آی‌پی", "$n IPs") else "—"
            }) {
                showTextInput(ctx, L("آی‌پی‌های تمیز (E)", "Clean IPs (E)"), PsiphonOptions.cleanIps(ctx),
                    android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE) { raw ->
                    val bad = raw.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() }
                        .firstOrNull { !PsiphonOptionsPure.isValidIpOrCidr(it) }
                    if (bad != null) L("آی‌پی نامعتبر: $bad", "Invalid IP: $bad")
                    else { PsiphonOptions.setCleanIps(ctx, raw.trim()); refreshRows(); null }
                }
            }
            optRow("cleanipmax", L("حداکثر آی‌پی تمیز", "Max clean IPs"), { "${PsiphonOptions.cleanIpMax(ctx)}" }) {
                val items = PsiphonOptionsPure.CLEAN_IP_MAX_CHOICES.map { "$it" }.toTypedArray()
                val cur = PsiphonOptionsPure.CLEAN_IP_MAX_CHOICES.indexOf(PsiphonOptions.cleanIpMax(ctx)).coerceAtLeast(0)
                showOptionPicker(ctx, L("حداکثر آی‌پی تمیز", "Max clean IPs"), items, cur) { which ->
                    PsiphonOptions.setCleanIpMax(ctx, PsiphonOptionsPure.CLEAN_IP_MAX_CHOICES[which])
                    refreshRows()
                }
            }
            // v1.16 (item 10): the "clean-IP providers" row
            // is DELETED at the user's order (2026-12-05) —
            // informational only, it did nothing. v1.19 (audit
            // BUG-56) deletes the derived function too.
            // v1.14 — direct options (split-tunnel IR is UAC direct-mode-only).
            optRow("splittunnelir", L("تونل جداگانهٔ ایران", "Split-tunnel IR"), { onOff(PsiphonOptions.splitTunnelIr(ctx)) }) {
                val cur = if (PsiphonOptions.splitTunnelIr(ctx)) 0 else 1
                showOptionPicker(ctx, L("تونل جداگانهٔ ایران", "Split-tunnel IR"),
                    arrayOf(L("روشن", "On"), L("خاموش", "Off")), cur) { which ->
                    PsiphonOptions.setSplitTunnelIr(ctx, which == 0)
                    refreshRows()
                }
            }
            // v1.14 — conduit options.
            optRow("pairinglink", L("لینک جفت‌سازی Conduit (P)", "Conduit pairing link (P)"), {
                PsiphonOptions.pairingLink(ctx).ifBlank { "—" }
            }) {
                showTextInput(ctx, L("لینک جفت‌سازی Conduit (P)", "Conduit pairing link (P)"),
                    PsiphonOptions.pairingLink(ctx), android.text.InputType.TYPE_CLASS_TEXT) { raw ->
                    val v = raw.trim()
                    if (v.isNotEmpty() && !PsiphonOptionsPure.isValidPairingLink(v))
                        L("لینک معتبر نیست (psiphon://pair/… یا https://…/pair/…)", "Invalid link (psiphon://pair/… or https://…/pair/…)")
                    else { PsiphonOptions.setPairingLink(ctx, v); refreshRows(); null }
                }
            }
            // v1.14 — the old proxy-server method (X) is gone
            // with the 7-method system; no proxy row any more.
            // v1.14 — the CDN provider row, from the option list
            // when present (it belongs to the Cdn-fronting group).
            optRow("cdnprovider", L("ارائه‌دهندهٔ CDN", "CDN provider"), { cdnProviderLabel() }) {
                showCdnProviderPicker()
            }
            // v1.14 — the provider row belongs to the
            // Cdn-fronting group even when the option list does
            // not carry it.
            if (method == PsiphonMethodsPure.METHOD_CDN && !has("cdnprovider")) {
                row(L("ارائه‌دهندهٔ CDN", "CDN provider"), { cdnProviderLabel() }) {
                    showCdnProviderPicker()
                }
            }
            // No options for this method: say so (the scan +
            // method rows are the only two value rows then).
            if (valueViews.size <= 2) {
                note(L("گزینهٔ اضافه‌ای ندارد", "No extra options"))
            }
        }
        buildRows()
        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
            addView(list)
        }
        val dialog = themedDialog(ctx)
            .setTitle(L("سایفون", "Psiphon"))
            .setView(scroll)
            .setPositiveButton(L("باشه", "OK"), null)
            .create()
        dialog.show()
        widenDialog(dialog)
        if (compact) {
            try {
                val dm = resources.displayMetrics
                dialog.window?.setLayout((dm.widthPixels * 0.88f).toInt(), WindowManager.LayoutParams.WRAP_CONTENT)
                scroll.post {
                    try {
                        val cap = (dm.heightPixels * 0.6f).toInt()
                        if (scroll.height > cap) {
                            scroll.layoutParams = scroll.layoutParams.apply { height = cap }
                            scroll.requestLayout()
                        }
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {}
        }
        // v1.11 — the scan itself (defined here so it can touch the
        // dialog's rows; the row above only calls it). Off the main
        // thread; every UI touch is posted back and guarded, so
        // closing the dialog mid-scan is safe — the scan finishes in
        // the background and fills the prefs, the rows just stop
        // updating. A failed scan leaves the previous values
        // untouched and says so.
        // v1.12 — the scan measures the PLAIN network, so it never
        // runs through a live VPN: a tap (or the auto-run) while
        // the VPN is on is refused with the waiting note instead
        // of producing wrong values.
        runScan = {
            if (VpnDetect.isAnyVpnActive(ctx)) {
                // v1.29 (item 4): no scan while ANY VPN is active
                // (this app's or another app's) — the values would
                // measure the tunnel, not the network.
                scanStatusFa = VpnScanGatePure.BLOCKED_FA
                scanStatusEn = VpnScanGatePure.BLOCKED_EN
                refreshRows()
                Toast.makeText(ctx, L(scanStatusFa, scanStatusEn), Toast.LENGTH_LONG).show()
            } else if (PsiphonAutoScanner.isQuickTesting()) {
                // v1.24 (Bug 2) — a tap while the quick test runs
                // is NEVER silent any more: the row says so (the
                // old code did nothing at all here).
                scanStatusFa = "تست سریع در حال اجراست…"
                scanStatusEn = "Quick test is running…"
                refreshRows()
            } else if (scanRunning || PsiphonAutoScanner.isScanning()) {
                // v1.24 (Bug 2) — same visibility fix for a
                // running full scan: the row + a toast say so.
                scanStatusFa = "اسکن در حال اجراست…"
                scanStatusEn = "A scan is already running…"
                refreshRows()
                Toast.makeText(ctx, L(scanStatusFa, scanStatusEn), Toast.LENGTH_LONG).show()
            } else {
                // v1.24 (Bug 2) — the QUICK TEST first (stored
                // IPs only, fields stream in within seconds),
                // then the full scan automatically. scanRunning
                // covers the whole chain and clears only at the
                // full scan's onDone. The scan row (and the home
                // method picker's scan icon) call runScan — the
                // ONLY triggers; nothing auto-runs it (v1.39).
                scanRunning = true
                scanStatusFa = "تست سریع در حال اجراست…"
                scanStatusEn = "Quick test is running…"
                refreshRows()
                PsiphonAutoScanner.quickTest(ctx, null, guardVpn = true,
                    onProgress = { fa, en ->
                        runOnUiThread {
                            try {
                                scanStatusFa = fa
                                scanStatusEn = en
                                if (dialog.isShowing) refreshRows()
                            } catch (_: Exception) {
                            }
                        }
                    },
                    onDone = { quickReport ->
                        // v1.29 (item 4): a VPN came up (or was on) — stop the chain.
                        if (quickReport.error == VpnScanGatePure.ERROR_VPN_ON) {
                            runOnUiThread {
                                try {
                                    scanRunning = false
                                    scanStatusFa = VpnScanGatePure.ABORTED_FA
                                    scanStatusEn = VpnScanGatePure.ABORTED_EN
                                    if (dialog.isShowing) {
                                        refreshRows()
                                        Toast.makeText(ctx, L(scanStatusFa, scanStatusEn), Toast.LENGTH_LONG).show()
                                    }
                                } catch (_: Exception) {}
                            }
                            return@quickTest
                        }
                        runOnUiThread {
                            try {
                                scanStatusFa = if (quickReport.verifiedAnything)
                                    "تست سریع شد: ${quickReport.edgeCount} آی‌پی تأیید شد — در حال اسکن کامل…"
                                else "تست سریع چیزی تأیید نکرد — در حال اسکن کامل…"
                                scanStatusEn = if (quickReport.verifiedAnything)
                                    "Quick test done: ${quickReport.edgeCount} IPs verified — full scan running…"
                                else "Quick test verified nothing — full scan running…"
                                if (dialog.isShowing) refreshRows()
                            } catch (_: Exception) {
                            }
                        }
                        PsiphonAutoScanner.scanAndFill(ctx, guardVpn = true,
                onProgress = { fa, en ->
                    runOnUiThread {
                        try {
                            scanStatusFa = fa
                            scanStatusEn = en
                            if (dialog.isShowing) refreshRows()
                        } catch (_: Exception) {
                        }
                    }
                },
                onDone = { report ->
                    runOnUiThread {
                        try {
                            scanRunning = false
                            when {
                                report.error == VpnScanGatePure.ERROR_VPN_ON -> {
                                    scanStatusFa = VpnScanGatePure.ABORTED_FA
                                    scanStatusEn = VpnScanGatePure.ABORTED_EN
                                }
                                report.alreadyRunning -> {
                                    scanStatusFa = "اسکن دیگری در حال اجراست"
                                    scanStatusEn = "Another scan is already running"
                                }
                                report.verifiedAnything -> {
                                    // v1.12 CxkM item 5 — the full
                                    // report, read from the fields
                                    // themselves: clean count · edge
                                    // count · SNIs filled.
                                    val clean = PsiphonOptions.cleanIps(ctx).split(',', '\n')
                                        .count { it.trim().isNotEmpty() }
                                    val edge = PsiphonOptions.cdnEdgeIps(ctx).split(',', '\n')
                                        .count { it.trim().isNotEmpty() }
                                    val snis = listOf(PsiphonOptions.meekSni(ctx),
                                        PsiphonOptions.akamaiSni(ctx),
                                        PsiphonOptions.fastlySni(ctx))
                                        .count { it.isNotBlank() }
                                    scanStatusFa = "اسکن شد: $clean آی‌پی تمیز · $edge آی‌پی CDN · $snis SNI"
                                    scanStatusEn = "Scanned: $clean clean IPs · $edge CDN edge IPs · $snis SNIs"
                                }
                                else -> {
                                    scanStatusFa = "اسکن ناموفق — مقادیر قبلی حفظ شد"
                                    scanStatusEn = "Scan failed — previous values kept"
                                }
                            }
                            if (dialog.isShowing) {
                                refreshRows()
                                Toast.makeText(ctx, L(scanStatusFa, scanStatusEn),
                                    Toast.LENGTH_LONG).show()
                            }
                        } catch (_: Exception) {
                        }
                    }
                })
                })
            }
        }
        // v1.39 (I) — NO auto-scan when this page opens any more.
        // The v1.12 settings-open auto-run is DELETED: the scan
        // runs ONLY when the user explicitly taps the «اسکن خودکار»
        // row (or the home method picker's scan icon) — never on
        // launch, in the background, or on a connect tap. The only
        // automatic scan left is the CONDITIONAL per-section one in
        // PsiphonConnect (an EMPTY section auto-scans, bounded,
        // before its connect attempt). VPN on: the scan row says
        // it waits until the VPN is off (a scan through a live
        // tunnel measures the tunnel, not the network).
        if (SimpleConnect.isConnected(ctx)) {
            scanStatusFa = "منتظر خاموش شدن VPN…"
            scanStatusEn = "Waiting for the VPN to turn off…"
            refreshRows()
        }
    }

    /** A small text-input dialog. [onSave] gets the raw text and
     *  returns null on success, or an error message to show (and
     *  keep the dialog open). */
    /** v1.15 — a read-only info dialog (item 6): shows a
     *  scanned value list (per-provider edge IPs, the clean-IP
     *  providers) in a scrollable text view. Same themed
     *  dialog + widened width as the other dialogs; the value
     *  itself comes from the scan — the auto-scan row re-runs
     *  it. */
    private fun showInfoDialog(ctx: Context, title: String, body: String) {
        val text = TextView(ctx).apply {
            text = body
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
            setPadding(SimpleTheme.dp(ctx, 16), SimpleTheme.dp(ctx, 12),
                SimpleTheme.dp(ctx, 16), SimpleTheme.dp(ctx, 12))
        }
        // v1.16 (item 8): at most 3 lines tall (≈ 3 × 20dp
        // lines + 24dp padding), scrollable INSIDE — the
        // ~40-IP lists filled the whole screen before this.
        val scroll = ScrollView(ctx).apply {
            addView(text)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                SimpleTheme.dp(ctx, 3 * 20 + 24))
        }
        val dialog = themedDialog(ctx)
            .setTitle(title)
            .setView(scroll)
            .setPositiveButton(L("باشه", "OK"), null)
            .create()
        dialog.show()
        widenDialog(dialog)
    }

    private fun showTextInput(
        ctx: Context, title: String, initial: String, inputType: Int,
        onSave: (String) -> String?,
    ) {
        val input = EditText(ctx).apply {
            setText(initial)
            this.inputType = inputType
            // v1.16 (item 9): the EditText is built with the
            // plain Activity ctx (light theme) inside a
            // dark-themed dialog — its text rendered
            // near-black on dark in night mode. Explicit themed
            // colours, like every other dialog content view
            // (the audit found this was the ONLY unthemed one).
            setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
            setHintTextColor(Color.parseColor(SimpleTheme.sub(ctx)))
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(SimpleTheme.dp(ctx, 16), SimpleTheme.dp(ctx, 12),
                SimpleTheme.dp(ctx, 16), SimpleTheme.dp(ctx, 12))
            // v1.16 (item 8): a multiline list never grows
            // past 3 visible lines — it scrolls inside
            // instead of filling the screen.
            if (inputType and android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0) {
                setMaxLines(3)
                isVerticalScrollBarEnabled = true
            }
        }
        val dialog = themedDialog(ctx)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(L("ذخیره", "Save"), null)
            .setNegativeButton(L("انصراف", "Cancel"), null)
            .create()
        dialog.show()
        widenDialog(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
            val err = try { onSave(input.text?.toString() ?: "") } catch (t: Throwable) { t.message }
            if (err == null) dialog.dismiss()
            else try { Toast.makeText(ctx, err, Toast.LENGTH_LONG).show() } catch (_: Exception) {}
        }
    }

    /**
     * v1.39 (H) — the per-provider CDN edge-IP editor (Akamai /
     * Fastly / Bunny / edge): add / edit / delete ONE user-entered
     * IP, reset to the scanned defaults, or view both lists. The
     * user-entered IPs live in their OWN store
     * ([PsiphonOptions.userEdgeIpsForProvider] — the scan never
     * writes it), so the app can tell user values from scanned
     * values (J: user values first, and the post-failure dialog
     * knows which values were the user's). Every change is
     * validated by [CdnEditorPure] (IP format; empty/duplicate
     * refused with a clear Persian message) and the values still
     * go through the tested-only pair verify before they can feed
     * a dial — a typo or dead entry cannot poison it. The SNI
     * rows are untouched. [refreshRows] repaints the settings
     * rows after a change.
     */
    private fun showCdnIpEditor(ctx: Context, provider: String, display: String, refreshRows: () -> Unit) {
        val userIps = { try { PsiphonOptions.userEdgeIpsFor(ctx, provider) } catch (_: Exception) { emptyList() } }
        val scannedIps = {
            try { PsiphonOptionsPure.parseCdnEdgeIps(PsiphonOptions.cdnEdgeIpsForProvider(ctx, provider)) }
            catch (_: Exception) { emptyList() }
        }
        fun save(next: List<String>) {
            PsiphonOptions.setUserEdgeIpsForProvider(ctx, provider, CdnEditorPure.encodeIps(next))
            refreshRows()
        }
        fun applyEdit(op: CdnEditorPure.EditOp) {
            val result = CdnEditorPure.editIps(userIps(), op, scannedIps())
            if (result.errorFa != null) {
                Toast.makeText(ctx, result.errorFa, Toast.LENGTH_LONG).show()
            } else {
                save(result.ips)
                if (op is CdnEditorPure.EditOp.Reset) {
                    Toast.makeText(ctx, L("به مقادیر اسکن‌شده برگشت", "Reset to the scanned values"), Toast.LENGTH_SHORT).show()
                }
            }
        }
        val actions = arrayOf(
            L("افزودن آی‌پی", "Add an IP"),
            L("ویرایش آی‌پی", "Edit an IP"),
            L("حذف آی‌پی", "Delete an IP"),
            L("بازنشانی به اسکن‌شده", "Reset to scanned"),
            L("مشاهدهٔ لیست", "View the list"),
        )
        showOptionPicker(ctx, "$display Edge IPs", actions, -1) { which ->
            when (which) {
                0 -> showTextInput(ctx, L("افزودن آی‌پی ($display)", "Add an IP ($display)"), "",
                    android.text.InputType.TYPE_CLASS_TEXT) { raw ->
                    val result = CdnEditorPure.editIps(userIps(), CdnEditorPure.EditOp.Add(raw.trim()), scannedIps())
                    if (result.errorFa != null) result.errorFa
                    else { save(result.ips); null }
                }
                1 -> {
                    val users = userIps()
                    if (users.isEmpty()) {
                        Toast.makeText(ctx, L("هنوز آی‌پی‌ای وارد نشده", "No IP entered yet"), Toast.LENGTH_LONG).show()
                    } else {
                        showOptionPicker(ctx, L("ویرایش کدام آی‌پی؟", "Edit which IP?"), users.toTypedArray(), 0) { pick ->
                            val old = users[pick]
                            showTextInput(ctx, L("ویرایش آی‌پی", "Edit IP"), old,
                                android.text.InputType.TYPE_CLASS_TEXT) { raw ->
                                val result = CdnEditorPure.editIps(userIps(), CdnEditorPure.EditOp.Edit(old, raw.trim()), scannedIps())
                                if (result.errorFa != null) result.errorFa
                                else { save(result.ips); null }
                            }
                        }
                    }
                }
                2 -> {
                    val users = userIps()
                    if (users.isEmpty()) {
                        Toast.makeText(ctx, L("هنوز آی‌پی‌ای وارد نشده", "No IP entered yet"), Toast.LENGTH_LONG).show()
                    } else {
                        showOptionPicker(ctx, L("حذف کدام آی‌پی؟", "Delete which IP?"), users.toTypedArray(), 0) { pick ->
                            applyEdit(CdnEditorPure.EditOp.Delete(users[pick]))
                        }
                    }
                }
                3 -> applyEdit(CdnEditorPure.EditOp.Reset)
                else -> {
                    val users = userIps()
                    val scanned = scannedIps()
                    showInfoDialog(ctx, "$display Edge IPs",
                        L("آی‌پی‌های شما", "Your IPs") + "\n" +
                            (if (users.isEmpty()) "—" else users.joinToString("\n")) + "\n\n" +
                            L("اسکن‌شده", "Scanned") + "\n" +
                            (if (scanned.isEmpty()) "—" else scanned.joinToString("\n")))
                }
            }
        }
    }

    /**
     * v1.39 (I) — the MANUAL scan, callable from anywhere (the home
     * method picker's Psiphon-row scan icon, the J-dialog Confirm
     * path uses scanAndFillSync directly): the SAME scan the
     * settings row runs (quick test, then the full scan — same
     * tested-only admission, same 30 s budget), with progress /
     * result as toasts. Only an explicit tap ever calls it — no
     * auto-scan on launch, in the background, or on a connect tap
     * (the conditional per-section auto-scan lives in
     * PsiphonConnect). [onDone] gets the final report on the UI
     * thread.
     */
    private fun runManualPsiphonScan(onDone: ((PsiphonAutoScanner.ScanReport) -> Unit)? = null) {
        val ctx: Context = this
        if (VpnDetect.isAnyVpnActive(ctx)) {
            Toast.makeText(ctx, L(VpnScanGatePure.BLOCKED_FA, VpnScanGatePure.BLOCKED_EN), Toast.LENGTH_LONG).show()
            return
        }
        if (PsiphonAutoScanner.isQuickTesting() || PsiphonAutoScanner.isScanning()) {
            Toast.makeText(ctx, L("اسکن در حال اجراست…", "A scan is already running…"), Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(ctx, L("در حال اسکن…", "Scanning…"), Toast.LENGTH_SHORT).show()
        PsiphonAutoScanner.quickTest(ctx, null, guardVpn = true,
            onProgress = { _, _ -> },
            onDone = { quickReport ->
                if (quickReport.error == VpnScanGatePure.ERROR_VPN_ON) {
                    runOnUiThread {
                        Toast.makeText(ctx, L(VpnScanGatePure.ABORTED_FA, VpnScanGatePure.ABORTED_EN), Toast.LENGTH_LONG).show()
                        onDone?.invoke(quickReport)
                    }
                    return@quickTest
                }
                PsiphonAutoScanner.scanAndFill(ctx, guardVpn = true,
                    onProgress = { _, _ -> },
                    onDone = { report ->
                        runOnUiThread {
                            val msg = when {
                                report.error == VpnScanGatePure.ERROR_VPN_ON -> L(VpnScanGatePure.ABORTED_FA, VpnScanGatePure.ABORTED_EN)
                                report.alreadyRunning -> L("اسکن دیگری در حال اجراست", "Another scan is already running")
                                report.verifiedAnything -> {
                                    val edge = try {
                                        PsiphonOptions.cdnEdgeIps(ctx).split(',', '\n').count { it.trim().isNotEmpty() }
                                    } catch (_: Exception) { 0 }
                                    L("اسکن شد — $edge آی‌پی CDN تأیید شد", "Scanned — $edge CDN edge IPs verified")
                                }
                                else -> L("اسکن ناموفق — مقادیر قبلی حفظ شد", "Scan failed — previous values kept")
                            }
                            Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show()
                            try { refreshHomeBoxes() } catch (_: Exception) {}
                            onDone?.invoke(report)
                        }
                    })
            })
    }

    /**
     * v1.39 (J/b-d) — the failed-connect-with-user-values dialog.
     * Shown AFTER a failed connection whose dial used user-entered
     * values, once a bounded re-check confirmed none of them still
     * verifies ([PsiphonConnect.pendingUserValuesDialogFa] +
     * provider). The dialog names the exact section. Confirm
     * (تایید / اسکن خودکار) → the auto-scan runs for that section
     * and REPLACES the user's values with the scanned ones.
     * Cancel (لغو) → the user's entered values stay completely
     * unchanged. Consumed once — a second call without a new
     * failure shows nothing.
     */
    private fun showUserValuesDialog() {
        val fa = try { PsiphonConnect.pendingUserValuesDialogFa } catch (_: Exception) { "" }
        if (fa.isBlank()) return
        val provider = try { PsiphonConnect.pendingUserValuesDialogProvider } catch (_: Exception) { "" }
        try { PsiphonConnect.dismissUserValuesDialog() } catch (_: Exception) {}
        val ctx: Context = this
        themedDialog(ctx)
            .setTitle(L("مقادیر قابل اتصال نیستند", "Values cannot connect"))
            .setMessage(fa)
            .setPositiveButton(L("اسکن خودکار", "Auto scan")) { _, _ ->
                Thread({
                    // v1.44 (bug 4): the user CONSENTED to the
                    // replacement — clear this provider's SNI
                    // provenance first, so the scan may write its
                    // verified SNI over the user's dead one. The
                    // scan itself never clears provenance.
                    try { PsiphonOptions.clearSniSource(ctx, provider) } catch (_: Exception) {}
                    try { PsiphonAutoScanner.scanAndFillSync(ctx) } catch (_: Exception) {}
                    try { PsiphonConnect.replaceUserValuesWithScan(ctx, provider) } catch (_: Exception) {}
                    runOnUiThread {
                        try {
                            Toast.makeText(ctx, L("مقادیر با نتایج اسکن جایگزین شد", "Values were replaced with the scan results"), Toast.LENGTH_LONG).show()
                        } catch (_: Exception) {}
                        try { refreshHomeBoxes() } catch (_: Exception) {}
                    }
                }, "psiphon-user-values-scan").apply { isDaemon = true; start() }
            }
            .setNegativeButton(L("لغو", "Cancel")) { _, _ ->
                // Cancel: the user's entered values stay completely
                // unchanged — nothing is written (J/d).
                try { PsiphonConnect.dismissUserValuesDialog() } catch (_: Exception) {}
            }
            .show()
    }

    private fun showLanguagePicker() {
        val ctx: Context = this
        val items = arrayOf("فارسی", "English")
        val keys = arrayOf("fa", "en")
        val current = keys.indexOf(AppLanguage.lang(ctx)).coerceAtLeast(0)
        showOptionPicker(ctx, L("زبان", "Language"), items, current) { which ->
            try { AppLanguage.set(ctx, keys[which]) } catch (_: Exception) {}
            recreate()
        }
    }

    private fun showThemePicker() {
        val ctx: Context = this
        // The user's exact order: شب، روز، خودکار — never
        // «تیره» / «روشن».
        val items = arrayOf(L("شب", "Night"), L("روز", "Day"), L("خودکار", "Auto"))
        val keys = arrayOf("night", "day", "auto")
        val current = keys.indexOf(SimpleTheme.mode(ctx)).coerceAtLeast(0)
        showOptionPicker(ctx, L("حالت شب/ روز", "Night / day mode"), items, current) { which ->
            SimpleTheme.setMode(ctx, keys[which])
            recreate()
        }
    }

    /** About — three rows, all the SAME row layout: the label at
     *  the row start (right in FA) and the value at the row end
     *  (left in FA), mirrored in English: «سازنده» / «کامیار»,
     *  «کانال تلگرام:» / «@internet_azad_2026» (accent,
     *  underlined, tappable → the t.me chooser "باز کردن با تلگرام"),
     *  «نسخه:» / the version from the package (1.7). Button «باشه».
     *
     *  v1.48 — the Telegram + version rows are the creator row's
     *  layout now: v1.47 showed the Telegram label on its own
     *  line with the handle below it, and the version as a lone
     *  left-aligned «نسخه 1.47» line (04:06 screenshot). Root
     *  cause: those two were plain WRAP_CONTENT children of the
     *  vertical body, and the app has no supportsRtl — so the
     *  body's layoutDirection of RTL is IGNORED and every child
     *  lands on the physical left (the v1.27 lesson, which the
     *  creator row already dodges with ABSOLUTE left/right
     *  rules). All three rows are RelativeLayouts with the same
     *  absolute rules now; the handle is one line at 14sp, never
     *  truncated (see AboutRowFitPure).
     *  The WHITE box in that same screenshot is NOT a bug: the
     *  phone is in DAY mode (pixel-proven — the settings cards
     *  behind the dim are white, the title and «کامیار» are dark
     *  text, the handle is DAY_ACCENT #7C3EDD), so the dialog
     *  correctly wears the light theme (themedDialog +
     *  widenDialog, fill SimpleTheme.card = DAY_CARD white);
     *  the app behind only LOOKED dark because of the dialog's
     *  dim layer. Nothing here forces a dark card — that would
     *  break day mode.
     *
     *  v1.6 — rebuilt AGAIN, because the v1.5 rebuild rendered wrong on
     *  the phone: dex-proven, the v1.5 code was correct (RTL when fa,
     *  all four rows added) — yet the device showed the creator row
     *  swapped, Telegram + version missing, and a full-screen dialog,
     *  while v1.4's wrap-content rows in the same setView pattern were
     *  compact with all rows visible. The v1.5 structure — a bare body
     *  with no LayoutParams, a full-width row with a weighted spacer,
     *  MATCH_PARENT-width children — measures wrong inside
     *  AlertDialog's custom panel on this phone, so none of it
     *  survives here: the body carries explicit LayoutParams
     *  (MATCH_PARENT × WRAP_CONTENT), the creator row is a
     *  RelativeLayout whose two views are pinned with ABSOLUTE
     *  left/right rules (no layout-direction dependence, no
     *  weighted spacer), and every row is WRAP_CONTENT wide. */
    private fun showAbout() {
        val ctx: Context = this
        val ltr = AppLanguage.isLtr(ctx)
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (ltr) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            setPadding(
                SimpleTheme.dp(ctx, 20), SimpleTheme.dp(ctx, 16),
                SimpleTheme.dp(ctx, 20), SimpleTheme.dp(ctx, 4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        // Creator row: label pinned to the row START side, value to
        // the row END side — absolute rules, so the order is the
        // ordered one whatever the runtime direction does.
        val labelRule = if (ltr) RelativeLayout.ALIGN_PARENT_LEFT else RelativeLayout.ALIGN_PARENT_RIGHT
        val valueRule = if (ltr) RelativeLayout.ALIGN_PARENT_RIGHT else RelativeLayout.ALIGN_PARENT_LEFT
        val creatorRow = RelativeLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT)
        }
        creatorRow.addView(SimpleTheme.textView(ctx, 15f, SimpleTheme.sub(ctx)).apply {
            text = L("سازنده: ", "Creator: ")
            gravity = Gravity.START
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT).apply {
                addRule(labelRule)
            }
        })
        creatorRow.addView(SimpleTheme.textView(ctx, 15f, SimpleTheme.text(ctx), true).apply {
            text = L("کامیار", "Kamyar")
            gravity = Gravity.START
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT).apply {
                addRule(valueRule)
            }
        })
        body.addView(creatorRow)
        // v1.48 — Telegram is the SAME row layout as the creator
        // row now: label pinned to the row START side, handle to
        // the row END side, on ONE line. (v1.47: the label sat on
        // its own line with the handle below it.) The handle is
        // one line at 14sp, never truncated: the wide dialog
        // leaves room for label + handle (AboutRowFitPure).
        val telegramRow = RelativeLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SimpleTheme.dp(ctx, 8)
            }
        }
        telegramRow.addView(SimpleTheme.textView(ctx, 15f, SimpleTheme.sub(ctx)).apply {
            text = L("کانال تلگرام:", "Telegram channel:")
            gravity = Gravity.START
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT).apply {
                addRule(labelRule)
            }
        })
        val handle = "@internet_azad_2026"
        telegramRow.addView(SimpleTheme.textView(ctx, 14f, SimpleTheme.accent(ctx), true).apply {
            textDirection = View.TEXT_DIRECTION_LTR
            gravity = Gravity.START
            maxLines = 1
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT).apply {
                addRule(valueRule)
            }
            val spanned = SpannableString(handle)
            spanned.setSpan(UnderlineSpan(), 0, handle.length, 0)
            text = spanned
            paintFlags = paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG
            setOnClickListener {
                try {
                    val view = Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://t.me/internet_azad_2026"))
                    val chooser = Intent.createChooser(view,
                        L("باز کردن با تلگرام", "Open with Telegram"))
                    startActivity(chooser)
                } catch (_: Exception) {}
            }
        })
        body.addView(telegramRow)
        // v1.48 — version row: the same row layout a third time.
        // Label «نسخه:» at the row START side, the version at the
        // row END side, one line. (v1.47: a single left-aligned
        // «نسخه 1.47» line.)
        val versionRow = RelativeLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SimpleTheme.dp(ctx, 12)
            }
        }
        versionRow.addView(SimpleTheme.textView(ctx, 15f, SimpleTheme.sub(ctx)).apply {
            text = L("نسخه:", "Version:")
            gravity = Gravity.START
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT).apply {
                addRule(labelRule)
            }
        })
        versionRow.addView(SimpleTheme.textView(ctx, 15f, SimpleTheme.text(ctx), true).apply {
            // v1.19 (audit BUG-59): the version is read from the
            // package, never hardcoded — the old text said 1.18
            // after the 1.19 stamp had already landed.
            val versionName = try {
                ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "1.50"
            } catch (_: Exception) { "1.50" }
            text = versionName
            gravity = Gravity.START
            layoutParams = RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT).apply {
                addRule(valueRule)
            }
        })
        body.addView(versionRow)
        themedDialog(ctx)
            .setTitle(L("درباره ما", "About us"))
            .setView(body)
            .setPositiveButton(L("باشه", "OK"), null)
            .show().also { widenDialog(it) }
    }

    // ---------- v1.26 (item 1): GitHub in-app updater UI ----------
    // State lives in AppUpdater (process-wide) so a recreate /
    // back never loses or duplicates a download; this activity
    // only shows it. Every dialog is themedDialog + widenDialog
    // (the app's dialog styling) and is dismissed in onDestroy
    // (no window leak across a recreate).

    private var updateCheckValue: TextView? = null
    private var updateInstallRow: View? = null
    private var updateInstallTitle: TextView? = null
    private var updateLaunchDialog: AlertDialog? = null
    /** v1.47 (item 4): the mandatory release still not
     *  installed (in-memory; a fresh launch re-checks). */
    private var mandatoryPendingRelease: UpdateCheckPure.Release? = null
    private var updateProgressDialog: AlertDialog? = null
    private var updateProgressPercent: TextView? = null
    private var updateProgressBar: ProgressBar? = null
    private var updateProgressStatus: TextView? = null
    private var updateProgressInstall: TextView? = null
    private var updateProgressRetry: TextView? = null
    private var updateManualChecking = false

    private val updateListener = object : AppUpdater.Listener {
        override fun onUpdateState(state: AppUpdater.State) {
            if (isFinishing || isDestroyed) return
            bindUpdateProgress(state)
            refreshUpdateRows()
        }
    }

    private fun mb(bytes: Long): String =
        String.format(java.util.Locale.US, "%.1f", bytes / (1024.0 * 1024.0))

    /** Launch check (a fresh launch only — never on a recreate). */
    private fun startLaunchUpdateCheck() {
        AppUpdater.cleanupOnLaunch(this)
        AppUpdater.check(this) { r ->
            if (r is AppUpdater.CheckResult.Available) {
                AppUpdater.pendingLaunchOffer = r.release
                if (!isFinishing && !isDestroyed) showPendingLaunchOffer()
            }
            if (!isFinishing && !isDestroyed) refreshUpdateRows()
        }
    }

    private fun showPendingLaunchOffer() {
        val release = AppUpdater.pendingLaunchOffer ?: return
        if (isFinishing || isDestroyed || !::root.isInitialized) return
        if (updateLaunchDialog?.isShowing == true || updateProgressDialog?.isShowing == true) return
        AppUpdater.pendingLaunchOffer = null
        showUpdateAvailableDialog(release)
    }

    /** «نسخه X منتشر شد» — three buttons: دانلود (in-app),
     *  دانلود از گیت‌هاب (release page in the browser), لغو
     *  (nothing downloads; the next launch asks again).
     *  v1.47 (item 4): a MANDATORY release gets the blocking
     *  dialog instead — this optional dialog is unchanged. */
    private fun showUpdateAvailableDialog(release: UpdateCheckPure.Release) {
        if (release.mandatory) {
            showMandatoryUpdateDialog(release)
            return
        }
        val ctx: Context = this
        val dialog = themedDialog(ctx)
            .setTitle(L("نسخه ${release.version} منتشر شد", "Version ${release.version} is out"))
            .setMessage(L("می‌توانید با کلیک روی گزینه دانلود، نسخه جدید را دریافت کنید",
                "Tap Download to get the new version"))
            .setPositiveButton(L("دانلود", "Download")) { _, _ ->
                updateDialogUserClosed = false
                AppUpdater.startDownload(ctx, release)
                showUpdateProgressDialog(release)
            }
            .setNeutralButton(L("دانلود از گیت‌هاب", "Download from GitHub")) { _, _ ->
                openReleasePage(release)
            }
            .setNegativeButton(L("لغو", "Cancel"), null)
            .create()
        updateLaunchDialog = dialog
        dialog.show()
        widenDialog(dialog)
    }

    /** v1.47 (item 4): the MANDATORY update dialog — BLOCKING.
     *  Shown on launch AND on a manual check when the release
     *  body carries `FORCE-UPDATE: true`. Exactly two buttons
     *  (in-app download + open the release page), NO Cancel,
     *  NOT cancellable (no outside-tap dismiss, back must not
     *  close it). The download / open-page actions are the same
     *  ones the optional dialog uses. A dismiss without the new
     *  version installed (the GitHub button, or backing out of
     *  the installer) re-shows the dialog via
     *  [maybeShowMandatoryDialog] — the only exits are
     *  installing the new version or killing the app. */
    private fun showMandatoryUpdateDialog(release: UpdateCheckPure.Release) {
        val ctx: Context = this
        mandatoryPendingRelease = release
        val dialog = themedDialog(ctx)
            .setTitle(L("نسخه ${release.version} منتشر شد", "Version ${release.version} is out"))
            .setMessage(L(MandatoryUpdatePure.MESSAGE_FA, MandatoryUpdatePure.MESSAGE_EN))
            .setPositiveButton(L(MandatoryUpdatePure.DOWNLOAD_FA, MandatoryUpdatePure.DOWNLOAD_EN)) { _, _ ->
                updateDialogUserClosed = false
                AppUpdater.startDownload(ctx, release)
                showUpdateProgressDialog(release)
            }
            .setNeutralButton(L(MandatoryUpdatePure.GITHUB_FA, MandatoryUpdatePure.GITHUB_EN)) { _, _ ->
                openReleasePage(release)
            }
            .setCancelable(MandatoryUpdatePure.CANCELABLE)
            .create()
        dialog.setCancelable(MandatoryUpdatePure.CANCELABLE)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener {
            if (updateLaunchDialog === dialog) updateLaunchDialog = null
            if (::root.isInitialized) {
                try { root.postDelayed({ maybeShowMandatoryDialog() }, 500) } catch (_: Exception) {}
            }
        }
        updateLaunchDialog = dialog
        dialog.show()
        widenDialog(dialog)
    }

    /** True while a mandatory release is still not installed. */
    private fun mandatoryUnresolved(): Boolean {
        val rel = mandatoryPendingRelease ?: return false
        return try { UpdateCheckPure.isNewer(AppUpdater.installedVersion(this), rel.tag) } catch (_: Exception) { false }
    }

    /** Re-show the mandatory dialog when it is unresolved and
     *  nothing update-related is already on screen (no dialog
     *  showing, no download running). Called after the
     *  mandatory dialog dismisses, after the progress dialog
     *  dismisses, and on resume. */
    private fun maybeShowMandatoryDialog() {
        if (isFinishing || isDestroyed || !::root.isInitialized) return
        if (!mandatoryUnresolved()) {
            mandatoryPendingRelease = null
            return
        }
        if (updateLaunchDialog?.isShowing == true || updateProgressDialog?.isShowing == true) return
        if (AppUpdater.state.phase == AppUpdater.Phase.DOWNLOADING) return
        val rel = mandatoryPendingRelease ?: return
        showMandatoryUpdateDialog(rel)
    }

    private fun openReleasePage(release: UpdateCheckPure.Release?) {
        val url = release?.htmlUrl?.ifBlank { null } ?: UpdateCheckPure.releasesPageUrl()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: Exception) {
            Toast.makeText(this, L("مرورگری برای باز کردن لینک پیدا نشد", "No browser to open the link"), Toast.LENGTH_LONG).show()
        }
    }

    /** The settings row «بررسی بروزرسانی جدید». */
    private fun manualUpdateCheck() {
        val ctx: Context = this
        if (updateManualChecking) return
        val s = AppUpdater.state
        if (s.phase == AppUpdater.Phase.DOWNLOADING) {
            showUpdateProgressDialog(AppUpdater.lastAvailable)
            return
        }
        updateManualChecking = true
        updateCheckValue?.text = L("در حال بررسی…", "Checking…")
        AppUpdater.check(ctx) { r ->
            updateManualChecking = false
            if (isFinishing || isDestroyed) return@check
            refreshUpdateRows()
            when (r) {
                is AppUpdater.CheckResult.Available -> showUpdateAvailableDialog(r.release)
                is AppUpdater.CheckResult.Latest ->
                    Toast.makeText(ctx, L("آخرین نسخه را دارید", "You have the latest version"), Toast.LENGTH_LONG).show()
                is AppUpdater.CheckResult.Error ->
                    Toast.makeText(ctx, L("بررسی بروزرسانی ناموفق بود — اتصال اینترنت را چک کنید",
                        "Update check failed — check your connection"), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Repaint the two update rows in Settings from AppUpdater. */
    private fun refreshUpdateRows() {
        val ctx: Context = this
        val s = AppUpdater.state
        val installed = AppUpdater.installedVersion(ctx)
        updateCheckValue?.let { v ->
            if (!updateManualChecking) v.text = when {
                s.phase == AppUpdater.Phase.DOWNLOADING ->
                    L("در حال دانلود نسخه ${s.version}: ${s.percent}٪", "Downloading ${s.version}: ${s.percent}%")
                else -> L("نسخه فعلی $installed", "Current version $installed")
            }
        }
        val ready = AppUpdater.downloadedNewerVersion(ctx)
        updateInstallRow?.visibility = if (ready != null) View.VISIBLE else View.GONE
        if (ready != null) {
            updateInstallTitle?.text = L("نصب نسخه $ready (دانلود شده)", "Install version $ready (downloaded)")
        }
    }

    private fun installDownloaded(version: String) {
        val ctx: Context = this
        if (!AppUpdater.canInstall(ctx)) {
            Toast.makeText(ctx, L("اجازهٔ «نصب برنامه‌های ناشناس» را برای این برنامه روشن کنید، سپس برگردید",
                "Allow \"Install unknown apps\" for this app, then come back"), Toast.LENGTH_LONG).show()
        }
        if (!AppUpdater.install(ctx, version) { code -> onInstallBlocked(code) }) {
            Toast.makeText(ctx, L("فایل نصب پیدا نشد — دوباره دانلود کنید", "Installer file not found — download again"), Toast.LENGTH_LONG).show()
        }
    }

    private fun updateActionButton(ctx: Context, label: String, onTap: () -> Unit): TextView =
        SimpleTheme.textView(ctx, 15f, SimpleTheme.accent(ctx), true).apply {
            text = label
            gravity = Gravity.CENTER
            background = SimpleTheme.rounded(SimpleTheme.accentSoft(ctx), 12, ctx)
            setPadding(SimpleTheme.dp(ctx, 14), SimpleTheme.dp(ctx, 12), SimpleTheme.dp(ctx, 14), SimpleTheme.dp(ctx, 12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SimpleTheme.dp(ctx, 14)
            }
            setOnClickListener { onTap() }
        }

    /** The waiting dialog: percent, a bar, a status line and —
     *  when finished — «نصب نسخه جدید» UNDER the percent. Closing
     *  it never stops the download (it keeps running and the
     *  Settings rows show it); «لغو دانلود» stops it and keeps
     *  the partial file for a later resume. */
    private fun showUpdateProgressDialog(release: UpdateCheckPure.Release?) {
        val ctx: Context = this
        try { updateProgressDialog?.dismiss() } catch (_: Exception) {}
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = if (AppLanguage.isLtr(ctx)) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
            setPadding(SimpleTheme.dp(ctx, 22), SimpleTheme.dp(ctx, 18), SimpleTheme.dp(ctx, 22), SimpleTheme.dp(ctx, 8))
        }
        val percent = SimpleTheme.textView(ctx, 30f, SimpleTheme.text(ctx), true).apply {
            gravity = Gravity.CENTER
            text = "0%"
        }
        val bar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = SimpleTheme.dp(ctx, 10)
            }
        }
        val status = SimpleTheme.textView(ctx, 13f, SimpleTheme.sub(ctx)).apply {
            gravity = Gravity.CENTER
            setPadding(0, SimpleTheme.dp(ctx, 8), 0, 0)
        }
        val install = updateActionButton(ctx, L("نصب نسخه جدید", "Install the new version")) {
            AppUpdater.state.version.takeIf { it.isNotBlank() }?.let { installDownloaded(it) }
        }.apply { visibility = View.GONE }
        val retry = updateActionButton(ctx, L("ادامهٔ دانلود", "Resume download")) {
            val rel = release ?: AppUpdater.lastAvailable
            updateDialogUserClosed = false
            if (rel != null) AppUpdater.startDownload(ctx, rel) else manualUpdateCheck()
        }.apply { visibility = View.GONE }
        body.addView(percent)
        body.addView(install)
        body.addView(bar)
        body.addView(status)
        body.addView(retry)
        val version = release?.version ?: AppUpdater.state.version
        // v1.28 (item 1): the dialog is NOT dismissable by back or an
        // outside tap (UpdateDialogPure.DIALOG_CANCELABLE = false) —
        // while downloading its only button is «لغو دانلود» (an
        // explicit abort that keeps the installed version); «بستن»
        // appears only once the download is finished or failed.
        val dialog = themedDialog(ctx)
            .setTitle(L("دانلود نسخه $version", "Downloading version $version"))
            .setView(body)
            .setCancelable(UpdateDialogPure.DIALOG_CANCELABLE)
            .setNegativeButton(L("بستن", "Close")) { _, _ -> updateDialogUserClosed = true }
            .setNeutralButton(L("لغو دانلود", "Cancel download")) { _, _ ->
                updateDialogUserClosed = true
                AppUpdater.cancelDownload()
                Toast.makeText(ctx, L("دانلود لغو شد — نسخهٔ فعلی برنامه بدون تغییر می‌ماند",
                    "Download cancelled — the installed version stays as it is"), Toast.LENGTH_LONG).show()
            }
            .create()
        dialog.setCancelable(UpdateDialogPure.DIALOG_CANCELABLE)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener {
            if (updateProgressDialog === dialog) {
                updateProgressDialog = null
                updateProgressPercent = null; updateProgressBar = null
                updateProgressStatus = null; updateProgressInstall = null; updateProgressRetry = null
                // v1.47 (item 4): closing the progress dialog
                // with a mandatory update still uninstalled
                // brings the blocking dialog back (posted, so a
                // progress dialog re-created at once wins).
                if (::root.isInitialized) {
                    try { root.postDelayed({ maybeShowMandatoryDialog() }, 500) } catch (_: Exception) {}
                }
            }
        }
        updateProgressDialog = dialog
        updateProgressPercent = percent
        updateProgressBar = bar
        updateProgressStatus = status
        updateProgressInstall = install
        updateProgressRetry = retry
        dialog.show()
        widenDialog(dialog)
        bindUpdateProgress(AppUpdater.state)
    }

    /** v1.28 (item 1): the user closed the progress dialog with
     *  one of its own buttons (never by back / outside tap). */
    private var updateDialogUserClosed: Boolean
        get() = AppUpdater.dialogUserClosed
        set(v) { AppUpdater.dialogUserClosed = v }

    /** v1.28 (item 2): re-attach the progress dialog on return. */
    private fun reattachUpdateDialog() {
        val s = AppUpdater.state
        val showing = updateProgressDialog?.isShowing == true
        // A DONE adopted from disk at launch never pops the dialog —
        // only a download that finished in this process does.
        val closed = updateDialogUserClosed || (s.phase == AppUpdater.Phase.DONE && !AppUpdater.finishedThisProcess)
        if (UpdateDialogPure.shouldReattach(s.phase.name, showing, closed)) {
            showUpdateProgressDialog(AppUpdater.lastAvailable)
        }
    }

    /** v1.28 (item 3): the downloaded APK is signed with another key
     *  than the installed app — Android would only say "package
     *  conflicts". Say what to do instead. */
    private fun onInstallBlocked(code: String) {
        if (isFinishing || isDestroyed) return
        if (code != UpdateSignPure.ERROR_SIGNATURE_MISMATCH) return
        val ctx: Context = this
        val version = AppUpdater.state.version
        val msg = L(UpdateSignPure.MISMATCH_FA, UpdateSignPure.MISMATCH_EN) + "\n\n" +
            L("فایل نسخهٔ جدید در پوشهٔ دانلود گوشی ذخیره شده است (${PublicDownloadPure.visiblePath(version)}). " +
                "برنامهٔ فعلی را حذف کنید و سپس همان فایل را از برنامهٔ Files نصب کنید.",
                "The new version is saved in the phone's Download folder (${PublicDownloadPure.visiblePath(version)}). " +
                "Uninstall the current app, then install that file from the Files app.")
        val dialog = themedDialog(ctx)
            .setTitle(L("امضای نسخهٔ جدید متفاوت است", "Different signing key"))
            .setMessage(msg)
            .setPositiveButton(L("حذف برنامهٔ فعلی", "Uninstall current app")) { _, _ ->
                try {
                    startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$packageName")))
                } catch (_: Exception) {}
            }
            .setNegativeButton(L("بستن", "Close"), null)
            .create()
        dialog.show()
        widenDialog(dialog)
    }

    private fun bindUpdateProgress(s: AppUpdater.State) {
        val dialog = updateProgressDialog ?: return
        if (!dialog.isShowing) return
        updateProgressPercent?.text = "${s.percent}%"
        updateProgressBar?.progress = s.percent
        updateProgressInstall?.visibility = if (s.phase == AppUpdater.Phase.DONE) View.VISIBLE else View.GONE
        updateProgressRetry?.visibility = if (s.phase == AppUpdater.Phase.FAILED) View.VISIBLE else View.GONE
        // v1.28 (item 1): the buttons per phase (UpdateDialogPure).
        val btns = UpdateDialogPure.buttons(s.phase.name)
        try {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.visibility =
                if (UpdateDialogPure.Btn.CANCEL_DOWNLOAD in btns) View.VISIBLE else View.GONE
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.visibility =
                if (UpdateDialogPure.Btn.CLOSE in btns) View.VISIBLE else View.GONE
        } catch (_: Exception) {}
        val sizes = if (s.total > 0) "${mb(s.done)} / ${mb(s.total)} MB" else "${mb(s.done)} MB"
        updateProgressStatus?.text = when (s.phase) {
            AppUpdater.Phase.DOWNLOADING ->
                if (s.error.startsWith("retry"))
                    L("قطع شبکه — ادامه از همان‌جا… ($sizes)", "Network lost — resuming where it stopped… ($sizes)")
                else L("در حال دانلود… $sizes", "Downloading… $sizes")
            AppUpdater.Phase.DONE -> L("دانلود کامل و تأیید شد", "Download complete and verified")
            AppUpdater.Phase.FAILED ->
                if (s.error == "cancelled") L("دانلود متوقف شد ($sizes) — بعداً از همان‌جا ادامه می‌یابد",
                    "Download stopped ($sizes) — it resumes from there later")
                else L("دانلود ناموفق: ${s.error}", "Download failed: ${s.error}")
            AppUpdater.Phase.IDLE -> L("در انتظار…", "Waiting…")
        }
    }

    // ---------- log popup (inside the settings pane) ----------

    private fun showLogPopup() {
        val ctx: Context = this
        val logText = try { AppLog.text(ctx) } catch (_: Exception) { "" }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                SimpleTheme.dp(ctx, 8), SimpleTheme.dp(ctx, 4),
                SimpleTheme.dp(ctx, 8), SimpleTheme.dp(ctx, 4))
        }
        val logView = TextView(ctx).apply {
            text = if (logText.isBlank()) L("هنوز گزارشی ثبت نشده است.", "No logs recorded yet.") else logText
            textSize = 13f
            setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
            setTextIsSelectable(true)
        }
        val scroll = ScrollView(ctx).apply {
            addView(logView)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                SimpleTheme.dp(ctx, 320))
        }
        val linkView = TextView(ctx).apply {
            text = ""
            textSize = 14f
            setTextColor(Color.parseColor(SimpleTheme.accent(ctx)))
            setTextIsSelectable(true)
            visibility = View.GONE
            setPadding(0, SimpleTheme.dp(ctx, 12), 0, 0)
        }
        body.addView(scroll)
        body.addView(linkView)
        // v1.19 (audit BUG-22): the old code set the link text
        // on a DISMISSED dialog — the URL was never shown. The
        // dialog is created first, the positive button is
        // overridden (so the dialog does NOT dismiss), a spinner
        // shows while the link is created, and the URL is
        // revealed on success. Copy reads the fresh text.
        val dialog = themedDialog(ctx)
            .setTitle(L("گزارش‌ها", "Logs"))
            .setView(body)
            .setPositiveButton(L("ساخت لینک", "Create link"), null)
            .setNeutralButton(L("کپی", "Copy")) { _, _ ->
                val fresh = try { AppLog.text(ctx) } catch (_: Exception) { logText }
                copyToClipboard(ctx, fresh)
                Toast.makeText(ctx, L("کپی شد", "Copied"), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(L("پاک کردن", "Clear")) { _, _ ->
                themedDialog(ctx)
                    .setMessage(L("همهٔ گزارش‌ها پاک شوند؟", "Clear all logs?"))
                    .setPositiveButton(L("پاک کن", "Clear")) { _, _ ->
                        try { AppLog.clear(ctx) } catch (_: Exception) {}
                        Toast.makeText(ctx, L("گزارش‌ها پاک شدند", "Logs cleared"), Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(L("انصراف", "Cancel"), null)
                    .show().also { widenDialog(it) }
            }
            .create().also { dlg ->
                widenDialog(dlg)
                dlg.show()
                // v1.19 (audit BUG-22): the positive button does
                // NOT dismiss the dialog — it creates the link
                // in the background and reveals the URL here.
                dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                    linkView.text = L("در حال ساخت لینک…", "Creating the link…")
                    linkView.visibility = View.VISIBLE
                    val content = try { AppLog.text(ctx) } catch (_: Exception) { "" }
                    Thread({
                        val result = try { LogLinkClient.create(content) } catch (_: Exception) { null }
                        runOnUiThread {
                            when (result) {
                                is LogLinkClient.CreateResult.Ok -> {
                                    linkView.text = result.viewUrl
                                    copyToClipboard(ctx, result.viewUrl)
                                    Toast.makeText(ctx, L("لینک ساخته و کپی شد", "Link created and copied"), Toast.LENGTH_SHORT).show()
                                }
                                else -> {
                                    linkView.visibility = View.GONE
                                    Toast.makeText(ctx, L("ساخت لینک ناموفق بود", "Creating the link failed"), Toast.LENGTH_SHORT).show()
                                }
                            }
                        }
                    }, "simple-log-link").apply { isDaemon = true }.start()
                }
            }
    }

    private fun copyToClipboard(ctx: Context, text: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("log", text))
        } catch (_: Exception) {}
    }

    private fun applyTheme() {
        val ctx: Context = this
        val dark = SimpleTheme.isDark(ctx)
        val state = stateKey()
        // The DRAWN home background (mesh only). Rebuilt when
        // the mode changes; a state change just eases its
        // colours (600 ms) — that easing lives in
        // applyStateColours, so the mesh recolors LIVE while
        // the app stays open.
        if (homeBg == null || currentBgDark != dark) {
            homeBg = HomeBackgroundDrawable(ctx, dark, state)
            root.background = homeBg
            currentBgDark = dark
            currentBgState = state
        }
        statusView.setTextColor(Color.parseColor(SimpleTheme.status(ctx)))
        configureStatusRow(ctx)
        boxCard.background = SimpleTheme.roundedOutline(
            SimpleTheme.card(ctx), SimpleTheme.line(ctx), 20, ctx)
        // v1.14 — the home boxes wear the theme too (their
        // backgrounds are set at build; a mode flip while the
        // activity lives must repaint them, like the box).
        if (::methodBox.isInitialized) {
            methodBox.background = SimpleTheme.roundedOutline(
                SimpleTheme.card(ctx), SimpleTheme.line(ctx), HOME_BOX_RADIUS_DP, ctx)
        }
        if (::exitBox.isInitialized) {
            exitBox.background = SimpleTheme.roundedOutline(
                SimpleTheme.card(ctx), SimpleTheme.line(ctx), HOME_BOX_RADIUS_DP, ctx)
        }
        if (::firstRunCard.isInitialized) {
            firstRunCard.background = SimpleTheme.roundedOutline(
                SimpleTheme.card(ctx), SimpleTheme.line(ctx), HOME_BOX_RADIUS_DP, ctx)
            firstRunLabel.setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
        }
        try { refreshHomeBoxes() } catch (_: Exception) {}
        boxCard.setPadding(
            SimpleTheme.dp(ctx, 16), SimpleTheme.dp(ctx, 16),
            SimpleTheme.dp(ctx, 16), SimpleTheme.dp(ctx, 16))
        boxCountry.setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
        boxMethod.setTextColor(Color.parseColor(SimpleTheme.accent(ctx)))
        boxMethod.background = SimpleTheme.rounded(SimpleTheme.accentSoft(ctx), 12, ctx)
        boxPing.setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
        boxDown.setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
        boxUp.setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
        navPill.background = SimpleTheme.rounded(SimpleTheme.navBg(ctx), 26, ctx)
        updateNavActive()
        if (::settingsTitleView.isInitialized) {
            settingsTitleView.setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
            for (t in settingsRowTitles) t.setTextColor(Color.parseColor(SimpleTheme.text(ctx)))
            for (v in settingsRowValues) v.setTextColor(Color.parseColor(SimpleTheme.sub(ctx)))
        }
        try {
            // The system bars match the background's TOP colour
            // (the drawn gradient's top), not the flat theme bg.
            val topHex = SimpleHomeBackground.bgTopHex(dark)
            window.statusBarColor = Color.parseColor(topHex)
            window.navigationBarColor = Color.parseColor(topHex)
        } catch (_: Exception) {}
        applyStateColours()
        powerButton.invalidate()
    }

    /** The status row: plain, dot first then the text (the
     *  photo's red dot sits at the text's start). */
    private fun configureStatusRow(ctx: Context) {
        if (!::statusRow.isInitialized) return
        statusRow.removeAllViews()
        statusDotView.layoutParams = LinearLayout.LayoutParams(
            SimpleTheme.dp(ctx, 10), SimpleTheme.dp(ctx, 10)).apply {
            marginStart = SimpleTheme.dp(ctx, 8)
            marginEnd = SimpleTheme.dp(ctx, 8)
        }
        statusRow.addView(statusDotView)
        statusRow.addView(statusView)
        statusRow.background = null
        statusRow.setPadding(0, 0, 0, 0)
        updateStatusDot()
    }

    /** Ease the button ring/halo, the status dot, the title
     *  colour, the nav highlight and the background mesh
     *  toward the current state's colours over 600 ms (no
     *  hard jump). Called from applyTheme + refreshButton,
     *  i.e. on every state change. The mesh easing runs
     *  inside HomeBackgroundDrawable.setState — called HERE,
     *  on every state change (v1.4: v1.3 only eased it
     *  inside applyTheme, so while the app stayed open the
     *  mesh kept the disconnected colour through a whole
     *  connect; home + settings share the drawable, so both
     *  panes breathe). */
    private fun applyStateColours() {
        val ctx: Context = this
        val dark = SimpleTheme.isDark(ctx)
        val key = stateKey()
        val ringTarget = when (key) {
            "connected" -> "#34D399"
            "connecting" -> "#F59E0B"
            else -> if (dark) SimpleTheme.NIGHT_RING_CORE else SimpleTheme.DAY_ACCENT_MID
        }
        val ringMidTarget = when (key) {
            "connected" -> "#10B981"
            "connecting" -> "#B7791F"
            else -> if (dark) SimpleTheme.NIGHT_RING_MID else SimpleTheme.DAY_ACCENT_MID
        }
        val haloTarget = SimpleHalo.haloColorHex(key, dark)
        val dotTarget = SimpleHalo.statusDotHex(key)
        val titleTarget = SimpleTheme.titleColorHex(key, dark)
        val navTarget = SimpleTheme.navActiveBgHex(key, dark)
        // First paint: no previous colour — set the title +
        // nav directly, no animation from nowhere.
        if (currentTitleHex.isEmpty()) currentTitleHex = titleTarget
        if (currentNavHex.isEmpty()) currentNavHex = navTarget
        // Ring + mid + halo + title + nav share one 600 ms animator.
        val ringFrom = currentRingHex
        val midFrom = currentRingMidHex
        val haloFrom = currentHaloHex
        val titleFrom = currentTitleHex
        val navFrom = currentNavHex
        if (ringFrom != ringTarget || midFrom != ringMidTarget || haloFrom != haloTarget ||
            titleFrom != titleTarget || navFrom != navTarget) {
            colorAnimator?.cancel()
            colorAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 600
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    val f = a.animatedValue as Float
                    currentRingHex = SimpleHalo.blendHex(ringFrom, ringTarget, f)
                    currentRingMidHex = SimpleHalo.blendHex(midFrom, ringMidTarget, f)
                    currentHaloHex = SimpleHalo.blendHex(haloFrom, haloTarget, f)
                    currentTitleHex = SimpleHalo.blendHex(titleFrom, titleTarget, f)
                    currentNavHex = SimpleHalo.blendHex(navFrom, navTarget, f)
                    paintTitle()
                    updateNavActive()
                    powerButton.invalidate()
                }
                start()
            }
        } else {
            paintTitle()
            updateNavActive()
        }
        // Status dot.
        val dotFrom = statusDotHex
        if (dotFrom != dotTarget) {
            dotAnimator?.cancel()
            dotAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 600
                interpolator = LinearInterpolator()
                addUpdateListener { a ->
                    statusDotHex = SimpleHalo.blendHex(
                        dotFrom, dotTarget, a.animatedValue as Float)
                    updateStatusDot()
                }
                start()
            }
        } else updateStatusDot()
        // The background mesh recolors LIVE with the state.
        if (currentBgState != key) {
            homeBg?.setState(key)
            currentBgState = key
        }
    }

    /** Paint the title in the state's colour (the black
     *  hairline outline behind it never changes). */
    private fun paintTitle() {
        if (!::titleView.isInitialized) return
        if (currentTitleHex.isEmpty()) return
        titleView.setTextColor(Color.parseColor(currentTitleHex))
    }

    /** Paint the state's dot colour (red / amber / green). */
    private fun updateStatusDot() {
        if (!::statusDotView.isInitialized) return
        statusDotView.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(statusDotHex))
        }
    }

    // ---------- the power button (drawn, no image asset) ----------
    //
    // v1.4 geometry — measured from the EXACT photo, not the
    // v1.2 approximations:
    // - the view is a 300dp square and EVERYTHING is drawn
    //   inside it: the disc (r = 71dp), ONE ring only at 84dp
    //   (1.18 × disc — the photo's two outer rings are
    //   REMOVED), the glyph arc (r = 25dp, 0.348 × disc —
    //   v1.4, 40% SMALLER than v1.3's 41dp; ONLY the icon
    //   inside the disc shrank, not the button), 5dp core
    //   over an 8dp glow, gap at the TOP, stem through it
    //   down to the centre) and the soft glow (102dp =
    //   1.44 × disc < 150dp half-view). The animated halo
    //   arc (SimpleHalo: 14 s per turn, 120° sweep) rides
    //   at 95dp (1.34 × disc), between the ring and the
    //   glow's edge.
    // The view background is transparent, the glyph gap is at
    // the TOP, and the colours are the activity's EASED state
    // colours (currentRingHex / currentRingMidHex /
    // currentHaloHex — purple / AMBER / GREEN by state,
    // softer halo than the button).
    // v1.1 drew the halo bigger than its 219dp view, clipped
    // flat at the four edges, which read on the phone as an
    // ugly square plate — the 300dp view + the factors above
    // make that impossible (JVM-pinned).

    private inner class PowerButtonView(ctx: Context) : View(ctx) {
        private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val symbol = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val animHandler = Handler(Looper.getMainLooper())
        private val animTick = object : Runnable {
            override fun run() {
                if (!isAttachedToWindow) return
                invalidate()
                animHandler.postDelayed(this, 33)
            }
        }

        init {
            // The composition is circles on a transparent
            // canvas — the view itself must never paint a
            // square of its own behind them.
            setBackgroundColor(Color.TRANSPARENT)
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            // The slow halo animation runs while the button
            // is on screen (30 fps is plenty for a 14 s turn).
            animHandler.post(animTick)
        }

        override fun onDetachedFromWindow() {
            animHandler.removeCallbacks(animTick)
            super.onDetachedFromWindow()
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            // v1.16 (item 4): the view is a 300×300dp square
            // but the visible button is the disc + halo arc —
            // the outermost hard edge is the arc radius +
            // stroke (≈ 100dp, see SimpleHalo). With no
            // override the whole square fired the click, so a
            // tap AROUND the button (corners ~212dp from the
            // centre) toggled connect/disconnect. Touches
            // outside the button's radius are refused here
            // (false: no click, no pressed state); inside, the
            // normal click path runs.
            if (event.action == android.view.MotionEvent.ACTION_DOWN) {
                val acceptPx = SimpleTheme.dp(context,
                    (SimpleHalo.haloArcRadiusDp() + SimpleHalo.HALO_ARC_STROKE_DP).toInt())
                    .toFloat()
                val dx = event.x - width / 2f
                val dy = event.y - height / 2f
                if (dx * dx + dy * dy > acceptPx * acceptPx) return false
            }
            return super.onTouchEvent(event)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val dark = SimpleTheme.isDark(context)
            // Geometry — the disc radius is FIXED (71dp), not
            // derived from the view size, so the disc never
            // grows with the view and the halo always has room
            // around it.
            val r = SimpleTheme.dp(context,
                SimpleHomeGeometry.DISC_R_DP).toFloat()
            val ringR = SimpleTheme.dp(context,
                SimpleHomeGeometry.ringRadiusDp().toInt()).toFloat()
            val haloR = SimpleTheme.dp(context,
                SimpleHomeGeometry.haloRadiusDp().toInt()).toFloat()
            val haloArcR = SimpleTheme.dp(context,
                SimpleHalo.haloArcRadiusDp().toInt()).toFloat()
            val glyphR = SimpleTheme.dp(context,
                SimpleHomeGeometry.glyphRadiusDp().toInt()).toFloat()
            val innerR = r * 0.85f
            // The slow animation's phase: one full turn per
            // 14 s (SimpleHalo), the same slow cycle as the
            // Emergency screen's rim.
            val phase = ((SystemClock.uptimeMillis() % SimpleHalo.HALO_ANIM_MS).toFloat()
                / SimpleHalo.HALO_ANIM_MS.toFloat())
            val breathe = SimpleHalo.haloBreathe(phase)

            // --- halo glow: a soft radial glow around the
            // disc, fading to transparent at haloR — well
            // inside the view, so no clipped edge anywhere,
            // in either mode. The fade is eased (100% → 35%
            // → 0) so the glow has no visible outer boundary.
            // Its colour is the state's SOFTER colour
            // (currentHaloHex, eased) and it breathes gently
            // with the animation phase.
            val haloCol = Color.parseColor(currentHaloHex)
            val haloMid = Color.argb(
                (90 * breathe).toInt(), Color.red(haloCol),
                Color.green(haloCol), Color.blue(haloCol))
            val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(cx, cy, haloR,
                    intArrayOf(haloCol, haloMid, Color.TRANSPARENT),
                    floatArrayOf(0.45f, 0.8f, 1f), Shader.TileMode.CLAMP)
            }
            canvas.drawCircle(cx, cy, haloR, halo)
            // --- the animated halo arc: a 120° soft arc
            // rotating slowly around the button at haloArcR.
            val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeCap = Paint.Cap.ROUND
                color = haloCol
                alpha = 140
                strokeWidth = SimpleTheme.dp(context, SimpleHalo.HALO_ARC_STROKE_DP).toFloat()
            }
            canvas.drawArc(
                RectF(cx - haloArcR, cy - haloArcR, cx + haloArcR, cy + haloArcR),
                SimpleHalo.haloArcStartDeg(phase), SimpleHalo.HALO_ARC_SWEEP_DEG,
                false, arcPaint)

            // --- outer disc.
            if (dark) {
                // Dark metallic: radial brushed metal, centre
                // darker, rim slightly lighter.
                disc.shader = RadialGradient(cx, cy, r,
                    intArrayOf(
                        Color.parseColor(SimpleTheme.NIGHT_DISC_CENTER),
                        Color.parseColor(SimpleTheme.NIGHT_DISC_RIM)),
                    floatArrayOf(0.55f, 1f), Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, r, disc)
                disc.shader = null
                // Brushed metal: concentric rings only — the
                // night photo's machined disc has no radial
                // spokes (a streak pass read as a sunburst in
                // the mockup check and was removed).
                val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = Color.argb(28, 255, 255, 255)
                    strokeWidth = SimpleTheme.dp(context, 1).toFloat()
                }
                for (f in floatArrayOf(0.35f, 0.55f, 0.75f, 0.92f)) {
                    canvas.drawCircle(cx, cy, r * f, brush)
                }
                // Diagonal sheen — the night photo's metal has
                // light play across the disc, not a flat fill.
                // Clipped to the disc, very faint.
                val sheen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    shader = android.graphics.LinearGradient(cx - r, cy - r, cx + r, cy + r,
                        intArrayOf(Color.TRANSPARENT, Color.argb(16, 255, 255, 255), Color.TRANSPARENT),
                        floatArrayOf(0f, 0.45f, 1f), android.graphics.Shader.TileMode.CLAMP)
                }
                canvas.save()
                canvas.clipPath(android.graphics.Path().apply {
                    addCircle(cx, cy, r, android.graphics.Path.Direction.CW)
                })
                canvas.drawRect(cx - r, cy - r, cx + r, cy + r, sheen)
                canvas.restore()
                // Thin bright rim highlight on the upper-left arc.
                val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = Color.argb(70, 255, 255, 255)
                    strokeWidth = SimpleTheme.dp(context, 1).toFloat()
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), 180f, 110f, false, rim)
            } else {
                // Day: soft drop shadow, then a white disc with a
                // very subtle radial lightening toward upper-left.
                val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#DFDFE4")
                    alpha = 140
                }
                canvas.drawCircle(cx, cy + SimpleTheme.dp(context, 4), r, shadow)
                disc.shader = RadialGradient(cx - r * 0.3f, cy - r * 0.3f, r * 1.4f,
                    intArrayOf(Color.WHITE, Color.parseColor("#F2F2F5")),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, r, disc)
                disc.shader = null
            }

            // --- ring: the state's colours, eased
            // (currentRingHex = bright core, currentRingMidHex
            // = the neon mid). ONE ring only (the photo's two
            // outer rings are removed).
            val ringGlowDp = SimpleHomeGeometry.RING_GLOW_STROKE_DP
            val ringCoreDp = SimpleHomeGeometry.RING_CORE_STROKE_DP
            if (dark) {
                ring.color = Color.parseColor(currentRingMidHex)
                ring.alpha = 90
                ring.strokeWidth = SimpleTheme.dp(context, ringGlowDp).toFloat()
                canvas.drawCircle(cx, cy, ringR, ring)
                ring.color = Color.parseColor(currentRingHex)
                ring.alpha = 255
                ring.strokeWidth = SimpleTheme.dp(context, ringCoreDp).toFloat()
                canvas.drawCircle(cx, cy, ringR, ring)
            } else {
                ring.color = Color.parseColor(currentRingHex)
                ring.alpha = 255
                ring.strokeWidth = SimpleTheme.dp(context, ringCoreDp).toFloat()
                canvas.drawCircle(cx, cy, ringR, ring)
            }

            // --- inner raised disc (the photos' layered
            // button: the glyph sits on a smaller disc that
            // stands proud of the outer disc). v1.2's first
            // render drew one flat disc — the mockup check
            // caught the missing layer.
            if (dark) {
                disc.shader = RadialGradient(cx, cy, innerR,
                    intArrayOf(
                        Color.parseColor("#363652"),
                        Color.parseColor("#2E2C46")),
                    floatArrayOf(0.4f, 1f), Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, innerR, disc)
                disc.shader = null
                val innerRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = Color.argb(60, 255, 255, 255)
                    strokeWidth = SimpleTheme.dp(context, 1).toFloat()
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawArc(RectF(cx - innerR, cy - innerR, cx + innerR, cy + innerR),
                    180f, 110f, false, innerRim)
            } else {
                val innerShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.parseColor("#DFDFE4")
                    alpha = 140
                }
                canvas.drawCircle(cx, cy + SimpleTheme.dp(context, 4), innerR, innerShadow)
                disc.shader = RadialGradient(cx - innerR * 0.3f, cy - innerR * 0.3f, innerR * 1.4f,
                    intArrayOf(Color.WHITE, Color.parseColor("#F4F4F7")),
                    floatArrayOf(0f, 1f), Shader.TileMode.CLAMP)
                canvas.drawCircle(cx, cy, innerR, disc)
                disc.shader = null
                val innerHi = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    color = Color.argb(90, 255, 255, 255)
                    strokeWidth = SimpleTheme.dp(context, 1).toFloat()
                    strokeCap = Paint.Cap.ROUND
                }
                canvas.drawArc(RectF(cx - innerR, cy - innerR, cx + innerR, cy + innerR),
                    180f, 110f, false, innerHi)
            }

            // --- power glyph: 270° arc + stem. The gap is at
            // the TOP (start 315°, sweep 270° — see
            // SimpleHomeGeometry) and the stem passes through
            // it, exactly like the photo. v1.4: the glyph is
            // 40% SMALLER (25dp arc, 5dp core over an 8dp
            // glow) — only the icon inside the disc, not the
            // button — and the same in day and night.
            val glyphGlowDp = SimpleHomeGeometry.GLYPH_GLOW_STROKE_DP
            val glyphCoreDp = SimpleHomeGeometry.GLYPH_STROKE_DP
            val stemDp = SimpleHomeGeometry.STEM_STROKE_DP
            val arc = RectF(cx - glyphR, cy - glyphR, cx + glyphR, cy + glyphR)
            val stemTop = cy + SimpleTheme.dp(context,
                SimpleHomeGeometry.glyphStemTopDp().toInt()).toFloat()
            val stemBottom = cy + SimpleTheme.dp(context,
                SimpleHomeGeometry.glyphStemBottomDp().toInt()).toFloat()
            if (dark) {
                // Neon glow under the bright core.
                symbol.color = Color.parseColor(currentRingMidHex)
                symbol.alpha = 180
                symbol.strokeWidth = SimpleTheme.dp(context, glyphGlowDp).toFloat()
                canvas.drawArc(arc, SimpleHomeGeometry.GLYPH_START_DEG, SimpleHomeGeometry.GLYPH_SWEEP_DEG, false, symbol)
                canvas.drawLine(cx, stemTop, cx, stemBottom, symbol)
            } else {
                // Day: a soft glow under the glyph, like the
                // day photo (the glyph is not flat).
                symbol.color = Color.parseColor(currentRingMidHex)
                symbol.alpha = 70
                symbol.strokeWidth = SimpleTheme.dp(context, 8).toFloat()
                canvas.drawArc(arc, SimpleHomeGeometry.GLYPH_START_DEG, SimpleHomeGeometry.GLYPH_SWEEP_DEG, false, symbol)
                canvas.drawLine(cx, stemTop, cx, stemBottom, symbol)
            }
            symbol.color = Color.parseColor(currentRingHex)
            symbol.alpha = 255
            symbol.strokeWidth = SimpleTheme.dp(context, glyphCoreDp).toFloat()
            canvas.drawArc(arc, SimpleHomeGeometry.GLYPH_START_DEG, SimpleHomeGeometry.GLYPH_SWEEP_DEG, false, symbol)
            // The stem is drawn with its own width (a touch
            // thinner than the arc).
            symbol.strokeWidth = SimpleTheme.dp(context, stemDp).toFloat()
            canvas.drawLine(cx, stemTop, cx, stemBottom, symbol)
        }
    }

    /** v1.19 (audit BUG-52): DISCONNECTING is its own state —
     *  neutral/grey, NOT amber CONNECTING (the button must not
     *  look like it is connecting while it is stopping). */
    private enum class State { DISCONNECTED, CONNECTING, CONNECTED, DISCONNECTING }

    private fun currentState(): State = when (DisconnectUiPure.state(
        disconnecting, teardownInBackground, busy,
        !teardownInBackground && SimpleConnect.isConnected(this))) {
        DisconnectUiPure.UiState.DISCONNECTING -> State.DISCONNECTING
        DisconnectUiPure.UiState.CONNECTING -> State.CONNECTING
        DisconnectUiPure.UiState.CONNECTED -> State.CONNECTED
        DisconnectUiPure.UiState.DISCONNECTED -> State.DISCONNECTED
    }

    /** "disconnected" / "connecting" / "connected" /
     *  "disconnecting" — the key the halo / background / dot
     *  colour tables use. */
    private fun stateKey(): String = when (currentState()) {
        State.CONNECTED -> "connected"
        State.CONNECTING -> "connecting"
        State.DISCONNECTING -> "disconnecting"
        else -> "disconnected"
    }

    // ---------- tap / connect flow ----------

    private fun onPowerTap() {
        // v1.12 BSTa — the tap decision, in the log: the 16:11:51 /
        // 16:12:07 re-taps could not be told apart from a fresh
        // connect afterwards (disconnectNow logs nothing), so the
        // branch taken here is recorded with the state it saw.
        try {
            val live = try { SimpleConnect.liveEngine(this) } catch (_: Exception) { null }
            val connected = SimpleConnect.isConnected(this)
            // v1.43 (B15, log SEQb 17:10:17): the values are CAPTURED
            // here — the log thread used to read `busy` after the
            // cancel had already reset it ("busy=false … branch=cancel").
            val busyNow = busy
            val disconnectingNow = disconnecting
            val switchingNow = SimpleConnect.switchingExit
            val branch = PowerTapPure.branch(disconnectingNow, switchingNow, busyNow, connected)
            val line = PowerTapPure.logLine(busyNow, disconnectingNow, switchingNow, connected, live?.faLabel() ?: "none", branch)
            // v1.19 (audit BUG-54): the tap log goes to a daemon
            // thread — AppLog.append rewrites the whole 500-line
            // prefs file and used to run on the UI thread.
            Thread({
                try { AppLog.append(this, "simple", line, line) } catch (_: Exception) {}
            }, "simple-tap-log").apply { isDaemon = true }.start()
        } catch (_: Exception) {}
        // v1.19 (audit BUG-51c): a tap WHILE disconnecting is
        // IGNORED entirely — the cNBB two-tap bug: the second tap
        // read busy=true and took the CANCEL branch 1.7 s after
        // the disconnect tap, issuing a second disconnect request.
        if (disconnecting) return
        // v1.43 (B8, log SEQb 17:10:15–17:10:17): a tap DURING a
        // location switch is ONE action — cancel the switch. It used to
        // read busy=false and take the CONNECT branch (which killed the
        // switch's WARP), and the next tap cancelled everything.
        if (SimpleConnect.switchingExit && !busy) {
            connectGen++
            SimpleConnect.requestCancel()
            setStatus(L("متصل نیست", "Not connected"))
            refreshButton()
            Thread({
                try { SimpleConnect.disconnectNow(this) } catch (_: Exception) {}
            }, "simple-cancel-switch").apply { isDaemon = true }.start()
            return
        }
        // v1.28 (item 9): a tap while the background teardown still
        // runs is a CONNECT — queued, started when the stop lands.
        if (teardownInBackground && !busy) {
            connectQueuedAfterTeardown = true
            setStatus(L("در حال اتصال…", "Connecting…"))
            return
        }
        if (busy) {
            // INSTANT CANCEL (v1.3): the UI resets to
            // disconnected AT ONCE — the user must see
            // «متصل نیست» the moment he taps, not after a
            // probe or a phase finishes. The teardown runs
            // on a worker thread and never blocks the tap.
            // The generation bump also makes the in-flight
            // connect worker's result STALE, so it can never
            // paint "Connected" over the cancel.
            connectGen++
            SimpleConnect.requestCancel()
            busy = false
            // v1.14 — the first-run card hides at once with the
            // cancel (its poll stops itself when busy is false,
            // but the card must not linger one more tick).
            stopFirstRunPoll()
            try { boxCard.visibility = View.GONE } catch (_: Exception) {}
            setStatus(L("متصل نیست", "Not connected"))
            refreshButton()
            Thread({
                try { SimpleConnect.disconnectNow(this) } catch (_: Exception) {}
            }, "simple-cancel").apply { isDaemon = true }.start()
            return
        }
        if (SimpleConnect.isConnected(this)) {
            // v1.18 (the button bug) — isConnected reads REALITY,
            // not the status row alone (liveMethod's heartbeat
            // fallback): when a tunnel is up but the row was
            // cleared, this branch still takes disconnect — a tap
            // on a live tunnel NEVER starts a second connect
            // over it (Eyyd: the tap took "connect" while the
            // France tunnel was still up).
            // v1.19 (audit BUG-04/BUG-51c): the button goes off
            // ONLY when the stop is PROVEN (disconnectNow returns
            // the proof). On an UNPROVEN stop the green comes
            // BACK — the old code painted "disconnected" on an
            // unproven stop while the TUN was still up.
            // v1.28 (item 9): INSTANT disconnect — the UI shows
            // «متصل نیست» at once; the proven stop (VPN + engines)
            // runs on the worker below. Only an UNPROVEN stop
            // brings the green back (v1.19 BUG-04 rule kept).
            teardownInBackground = true
            connectQueuedAfterTeardown = false
            stopFirstRunPoll()
            try { boxCard.visibility = View.GONE } catch (_: Exception) {}
            setStatus(L("متصل نیست", "Not connected"))
            refreshButton()
            Thread({
                val proven = try { SimpleConnect.disconnectNow(this) } catch (_: Exception) { false }
                runOnUiThread {
                    busy = false
                    disconnecting = false
                    teardownInBackground = false
                    stopFirstRunPoll()
                    val queued = connectQueuedAfterTeardown
                    connectQueuedAfterTeardown = false
                    if (proven && queued && !SimpleConnect.isConnected(this)) {
                        refreshState()
                        onPowerTap()
                        return@runOnUiThread
                    }
                    if (!proven) {
                        try {
                            AppLog.append(this, "simple",
                                "قطع کردن ثابت نشد — وی‌پی‌ان هنوز وصل است، دکمه سبز می‌ماند.",
                                "disconnect failed — still connected, button stays green")
                        } catch (_: Exception) {}
                        Toast.makeText(this, L("قطع کامل نشد — هنوز وصل است", "Disconnect did not complete — still connected"), Toast.LENGTH_SHORT).show()
                    }
                    refreshState()
                }
            }, "simple-disconnect").apply { isDaemon = true }.start()
            return
        }
        if (SimpleConnect.needsVpnPermission(this)) {
            val intent = SimpleConnect.vpnPermissionIntent(this)
            if (intent != null) {
                try {
                    // v1.19 (audit BUG-27): the permission result
                    // must not start a connect over a live session.
                    permissionPending = true
                    startActivityForResult(intent, REQ_VPN_PERMISSION)
                    return
                } catch (_: Exception) {}
            }
        }
        startConnect()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VPN_PERMISSION) {
            // v1.19 (audit BUG-27): the result is honoured only
            // while the permission request is still pending and
            // no connect / live session appeared meanwhile.
            val pending = permissionPending
            permissionPending = false
            if (!pending) return
            if (resultCode == RESULT_OK) {
                if (!busy && !SimpleConnect.isConnected(this)) startConnect()
            } else setStatus(L("دسترسی VPN داده نشد", "VPN permission not granted"))
        }
    }

    private fun startConnect() {
        // v1.19 (audit BUG-27): the entry guard — a connect
        // started while one is already running (a double tap
        // through the permission result, a stale result) is
        // refused instead of stacking a second worker.
        if (busy || disconnecting) return
        // Clear the cancel flag SYNCHRONOUSLY, on the UI
        // thread, BEFORE spawning the worker — the worker
        // never clears it (a clear inside the worker would
        // race with a tap and swallow the cancel).
        // v1.32 (log TJsa): EXCEPT while a cancelled worker still
        // holds the connect claim — clearing then let the old worker
        // ignore its cancel and every following tap was refused. The
        // new worker waits for it and clears the flag itself, only if
        // no newer cancel landed (sequence-checked under the lock).
        val prevWorkerAlive = SimpleConnect.isConnectStarting()
        val cancelSeqAtTap = SimpleConnect.cancelSeq
        if (!prevWorkerAlive) SimpleConnect.clearCancel()
        connectGen++
        val gen = connectGen
        busy = true
        // v1.25 (item 2a): a connect tap supersedes the auto-prep
        // message — clear it (prep keeps running in the background).
        prepMessageShowing = false
        refreshButton()
        // v1.21: the method box repaints AT TAP TIME, so it
        // shows the PICKED provider while connecting (the 2 s
        // tick only calls refreshBox, and no refreshHomeBoxes
        // ran mid-connect before — the box kept the old label
        // until the connect finished).
        try { refreshHomeBoxes() } catch (_: Exception) {}
        setStatus(L("در حال اتصال…", "Connecting…"))
        // v1.14 — the first-run card polls
        // SimpleConnect.firstRunState while this connect runs.
        startFirstRunPoll()
        Thread({
            // v1.12 BSTa — re-check on the worker: the UI thread
            // saw disconnected when the tap landed, but a live
            // session may have come up (or never gone down) since.
            // Connecting over it would rebuild a ladder over a
            // live tunnel; report AlreadyConnected instead (the
            // entry guard in PsiphonConnect is the second line of
            // defence). connectAuto already guards the same way;
            // this covers the single-engine path too.
            if (prevWorkerAlive) {
                val gone = SimpleConnect.awaitPreviousConnectGone(this)
                val cleared = gone && SimpleConnect.clearCancelIfStill(cancelSeqAtTap)
                if (!cleared) {
                    try {
                        AppLog.append(this, "simple",
                            "اتصال قبلی متوقف نشد؛ این ضربه اجرا نشد — دوباره بزنید.",
                            "The previous connect did not unwind in time (or a new cancel landed); this tap was not started.")
                    } catch (_: Exception) {}
                    statusView.post {
                        if (gen != connectGen) return@post
                        busy = false
                        stopFirstRunPoll()
                        setStatus(L("اتصال قبلی هنوز در حال توقف است؛ دوباره بزنید", "The previous connect is still stopping; tap again"))
                        refreshState()
                    }
                    return@Thread
                }
            }
            val result: SimpleConnect.AutoResult? = try {
                if (SimpleConnect.isConnected(this)) {
                    SimpleConnect.AutoResult.AlreadyConnected
                } else {
                    // v1.14 — the home button calls connectHome
                    // only: first-run setup (WARP → scan → pick)
                    // on a fresh install, then the home method +
                    // exit boxes. No direct connectSingle /
                    // connectAuto calls from the UI any more.
                    val ok = SimpleConnect.connectHome(this) { line ->
                        runOnUiThread { if (busy) setStatus(line) }
                    }
                    // v1.19 (user item 7): the ping is read from
                    // the proven row the connect just wrote — the
                    // old code fabricated -1L here, throwing away
                    // the measured ping.
                    if (ok) SimpleConnect.AutoResult.Connected(
                        SimpleConnect.liveEngine(this) ?: SimpleConnect.Engine.WARP,
                        try { QuickConnect.lastPingMs(this) } catch (_: Exception) { -1L })
                    else SimpleConnect.AutoResult.Failed
                }
            } catch (_: Exception) { SimpleConnect.AutoResult.Failed }
            runOnUiThread {
                // A cancel (or a newer connect) already reset
                // the UI — a stale result must never paint
                // "Connected" over it.
                if (gen != connectGen) return@runOnUiThread
                busy = false
                // v1.14 — the connect is over; the first-run card
                // hides (its poll also stops itself on "done"/"").
                stopFirstRunPoll()
                when (result) {
                    is SimpleConnect.AutoResult.Connected -> {
                        setStatus(L("متصل شد", "Connected"))
                        refreshState()
                        // v1.28 (item 14): the picked exit had no server —
                        // say so (the dial fell back to the best country).
                        val notice = try { PsiphonConnect.lastNoticeUserText } catch (_: Exception) { "" }
                        if (notice.isNotBlank()) {
                            PsiphonConnect.lastNoticeUserText = ""
                            Toast.makeText(this, notice, Toast.LENGTH_LONG).show()
                        }
                    }
                    is SimpleConnect.AutoResult.AlreadyConnected -> {
                        setStatus(L("متصل شد", "Connected"))
                        refreshState()
                    }
                    else -> {
                        // v1.21: a provider fail-fast names its
                        // reason HERE (status line + toast), not
                        // just in the log — e.g. a Bunny pick with
                        // no Bunny-fronted servers, or a Fastly
                        // pick with no Fastly servers for the exit.
                        val reason = try { PsiphonConnect.lastFailureUserText } catch (_: Exception) { "" }
                        if (reason.isNotBlank()) {
                            setStatus(reason)
                            try { Toast.makeText(this, reason, Toast.LENGTH_LONG).show() } catch (_: Exception) {}
                        } else {
                            setStatus(L("ناموفق بود، دوباره تلاش کنید", "Failed, please try again"))
                        }
                        refreshState()
                        // v1.39 (J/b) — AFTER the failed connection:
                        // if the dial used user-entered values and
                        // the bounded re-check confirmed none of
                        // them still verifies, PsiphonConnect armed
                        // the pending dialog — show it (it names the
                        // exact section and offers the auto-scan).
                        // No pending dialog → this is a no-op.
                        try { showUserValuesDialog() } catch (_: Exception) {}
                    }
                }
            }
        }, "simple-connect").apply { isDaemon = true }.start()
    }

    // ---------- status + connected box ----------

    private fun setStatus(line: String) {
        try { statusView.text = line } catch (_: Exception) {}
    }

    private fun refreshButton() {
        try { powerButton.invalidate() } catch (_: Exception) {}
        // A state change also eases the button/dot/line
        // colours toward the new state's colours.
        try { applyStateColours() } catch (_: Exception) {}
    }

    /**
     * v1.18 (the button bug) — resume/tick re-check, REWRITTEN.
     * The v1.17 version cleared whenever the live engine was
     * PSIPHON and isAnyVpnOn() said no VPN was up — but that
     * check is blind to our own Psiphon TUN (per-UID
     * activeNetwork + our package disallowed from the TUN), so
     * it cleared a live, traffic-verified status 1 s after
     * verification (Eyyd) and the button could never go green.
     * The clear decision now reads the :psiphon heartbeat
     * ([PsiphonLivePure.mayClearStale]): a "connected|" status
     * is cleared ONLY when the service has stopped proving
     * liveness (heartbeat stale or absent — a dead :psiphon
     * process, a crash, a stale file). A fresh heartbeat means
     * the tunnel carries traffic RIGHT NOW and the status is
     * never touched. The revoke case still needs nothing here
     * — onRevoke() clears the status first, before teardown.
     */
    private fun reconcileStalePsiphon() {
        // v1.19 (user item 6): during a live exit switch the
        // heartbeat WILL go stale (the old controller is stopped)
        // — the reconcile must never clear a switching session.
        if (SimpleConnect.switchingExit) return
        try {
            val live = SimpleConnect.liveEngine(this)
            if (live == SimpleConnect.Engine.PSIPHON) {
                val status = try { PsiphonConnect.status(this) } catch (_: Exception) { "" }
                val age = try { PsiphonConnect.heartbeatAgeMs(this) } catch (_: Exception) { null }
                if (PsiphonLivePure.mayClearStale(status, age)) {
                    try { AppLog.append(this, "psiphon",
                        "وضعیت سایفون کهنه بود (سرویس سایفون دیگر زنده بودن را ثابت نمی‌کند) — پاک شد.",
                        "Stale Psiphon status (the :psiphon service stopped proving liveness) — cleared.") } catch (_: Exception) {}
                    PsiphonConnect.clearStatus(this)
                }
            }
        } catch (_: Exception) {}
    }

    private fun refreshState() {
        // v1.17 item 3: clear a stale Psiphon status BEFORE the
        // repaint below reads it (covers onResume).
        reconcileStalePsiphon()
        refreshButton()
        // v1.14 — the home boxes follow the method, not the
        // connection state.
        try { refreshHomeBoxes() } catch (_: Exception) {}
        // v1.28 (item 9): during the background teardown the
        // session is already "gone" for the UI.
        val live = if (teardownInBackground) null else try { SimpleConnect.liveEngine(this) } catch (_: Exception) { null }
        if (live == null) {
            boxCard.visibility = View.GONE
            // v1.19 (user item 6): never overwrite the
            // "switching location…" line with "not connected".
            // v1.25 (item 2a): never overwrite the auto-prep
            // message either — it owns the status line while it shows.
            if (!busy && !SimpleConnect.switchingExit && !prepMessageShowing) setStatus(L("متصل نیست", "Not connected"))
            return
        }
        // A live session supersedes the prep message.
        prepMessageShowing = false
        boxCard.visibility = View.VISIBLE
        if (!busy && !SimpleConnect.switchingExit) setStatus(L("متصل شد", "Connected"))
        refreshBox()
    }

    /**
     * v1.25 (item 2a) — the auto-mode background prep (user order
     * 2026-12-06 ~19:18). On app open, when the method is خودکار
     * and prep is not yet done (WARP identity not ready, or
     * Psiphon pairs not FRESH), show the user's exact wording
     * «اتصال بار اول کمی زمانبر هست، صبر کنید» on the status
     * line while the WARP identity + Psiphon scan run in parallel
     * in the background (AutoPrep). It is a message only — it
     * never blocks the connect button (a tap clears it and
     * connects as today; prep continues in the background).
     * DISMISS trigger: AutoPrep.onDone(completed=true) — both
     * lanes finished. Never shown again in the same session once
     * dismissed (AutoPrep.prepDoneThisSession), unless prep
     * genuinely restarts. Not shown when the method is not auto,
     * when prep is already done, or while a session is live.
     */
    private fun maybeStartAutoPrep() {
        try {
            if (AutoPrep.prepDoneThisSession) return
            if (prepMessageShowing) return
            if (SimpleConnect.homeMethod(this) != SimpleConnect.METHOD_AUTO) return
            if (SimpleConnect.liveEngine(this) != null) return
            if (AutoPrep.isPrepDone(this)) return
            prepMessageShowing = true
            setStatus(L(AutoPrepPure.PREP_MESSAGE_FA, AutoPrepPure.PREP_MESSAGE_EN))
            val started = AutoPrep.startPrep(this) { completed ->
                runOnUiThread {
                    if (completed) {
                        prepMessageShowing = false
                        refreshState()
                    }
                    // Not completed (a cancel aborted prep): the
                    // message was already cleared by the connect
                    // tap; the session flag stays unset so a later
                    // onResume can retry prep.
                }
            }
            if (!started) {
                // Already running (or done between the checks) —
                // keep the message until its onDone dismisses it;
                // if nothing is actually running, drop it.
                if (AutoPrep.prepDoneThisSession) {
                    prepMessageShowing = false
                    refreshState()
                }
            }
        } catch (_: Exception) {
            prepMessageShowing = false
        }
    }

    /** The box shows tunnel values only. Exit country comes from
     *  the tunnel stamp (never the direct IP); ping + up/down from
     *  the session record; anything not stamped yet shows "—". */
    private fun refreshBox() {
        val ctx: Context = this
        val live = try { SimpleConnect.liveEngine(ctx) } catch (_: Exception) { null } ?: return
        // Exit country + code from the open session row (stamped from
        // the live tunnel by stampExitFromTunnel, never the direct IP).
        val open = try { SessionHistory.open(ctx) } catch (_: Exception) { null }
        val country = open?.exitCountry?.takeIf { it.isNotBlank() }
        boxCountry.text = run {
            // v1.16 (item 1): the SAME refined label rule as
            // the exit box — «به‌صورت خودکار به {country}
            // متصل شد» ONLY when the exit pick is خودکار; a
            // user-picked exit shows just the country name.
            // ("—" when the session has no exit stamp yet.)
            val flag = open?.exitCc?.takeIf { it.isNotBlank() }?.let { code ->
                try { GeoFlag.flagEmoji(code) } catch (_: Exception) { "" }
            } ?: ""
            HomeExitLabelPure.label(true, homeExit(ctx), flag, country ?: "", "—", AppLanguage.isEnglish(ctx))
        }
        // v1.47 (item 3, English audit): was live.faLabel() —
        // «وارپ» / «سایفون» even in English mode.
        boxMethod.text = if (AppLanguage.isEnglish(ctx)) live.enLabel() else live.faLabel()
        // v1.19 (user item 7): the ping decision is pure
        // (PsiphonPingPure) — a stale WARP ping must NEVER show
        // under «سایفون». The stored method + the session's
        // startMs gate the value; before the first probe lands
        // the prover is still retrying (never a settled «—»).
        val storedMethod = try { QuickConnect.lastMethod(ctx) } catch (_: Exception) { null }
        val storedPing = try { QuickConnect.lastPingMs(ctx) } catch (_: Exception) { -1L }
        val liveMethod = try { QuickConnect.liveMethod(ctx) } catch (_: Exception) { null }
        val sessionGen = try { open?.startMs ?: 0L } catch (_: Exception) { 0L }
        val pingGen = if (storedMethod == QuickConnect.M_PSIPHON) sessionGen else -1L
        val pingDecision = PsiphonPingPure.decidePingToShow(
            storedMethod, storedPing, liveMethod, -1L, sessionGen, pingGen)
        boxPing.text = PsiphonPingPure.pingText(pingDecision)
        val speeds = try { QuickConnect.speedsPair(ctx) } catch (_: Exception) { null }
        // v1.19 (user item 7): hold the last NON-ZERO pair for
        // ~10 s — one quiet 2 s window used to print "· KB/s"
        // (a Persian zero) while traffic was flowing.
        val now = System.currentTimeMillis()
        val shown = when {
            speeds != null && (speeds.first > 0 || speeds.second > 0) -> {
                heldSpeeds = speeds; heldSpeedsAtMs = now; speeds
            }
            heldSpeeds != null && now - heldSpeedsAtMs <= 10_000L -> heldSpeeds
            else -> speeds
        }
        boxDown.text = shown?.first?.let { QuickConnect.formatSpeed(ctx, it) } ?: "—"
        boxUp.text = shown?.second?.let { QuickConnect.formatSpeed(ctx, it) } ?: "—"
    }

    private fun startBoxTick() {
        stopBoxTick()
        val tick = object : Runnable {
            override fun run() {
                try {
                    // v1.17 item 3: the stale-green guard below
                    // reads isConnected, which trusts the Psiphon
                    // status file — clear a stale status FIRST,
                    // or the guard never fires on a dead TUN.
                    reconcileStalePsiphon()
                    // v1.12 BSTa — stale-green guard (UI half): the
                    // tick used to refresh the box only while
                    // connected, so a dead tunnel kept its green
                    // button until the next onResume. When the box
                    // is still visible but nothing is live any
                    // more, repaint the whole state (button +
                    // status + box) at once.
                    // v1.19 (audit BUG-54): ONE liveEngine() read
                    // per tick — the old code called isConnected()
                    // twice per iteration (each reads the status
                    // file + the heartbeat).
                    val connectedNow = !teardownInBackground && SimpleConnect.isConnected(this@SimpleHomeActivity)
                    if (!busy && boxCard.visibility == View.VISIBLE && !connectedNow) {
                        refreshState()
                    } else if (connectedNow) {
                        refreshBox()
                    } else if (busy) {
                        // v1.21: repaint the method box while a
                        // connect is in flight (picked provider),
                        // not only at tap time.
                        try { refreshHomeBoxes() } catch (_: Exception) {}
                    }
                } catch (_: Exception) {}
                handler.postDelayed(this, 2000)
            }
        }
        boxTick = tick
        handler.postDelayed(tick, 2000)
    }

    private fun stopBoxTick() {
        boxTick?.let { handler.removeCallbacks(it) }
        boxTick = null
    }
}
