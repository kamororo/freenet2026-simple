package com.renamer

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

/** 1.81 (ported to the simple app, v1.1): split tunneling —
 *  «کدام برنامه‌ها از فیلترشکن استفاده کنند». The FIRST row in
 *  Settings. One global setting for ALL VPN sections (warp): the mode + the picked apps are saved at
 *  once (SplitTunnelStore) and applied from the NEXT connect —
 *  changing them never forces a reconnect.
 *
 *  Look: the simple app's own day/night design (SimpleTheme) —
 *  no FreeNet Theme/glass helpers. The app list follows the
 *  Smart Connect picker pattern (search box + checklist,
 *  AppListLoader). */
class SplitTunnelActivity : Activity() {

    private var mode: String = SplitTunnelPure.MODE_BYPASS
    private var picked: MutableSet<String> = mutableSetOf()
    private var apps: List<Pair<String, String>> = emptyList()

    private var summaryView: TextView? = null
    private var onlyHintView: TextView? = null
    private var listBox: LinearLayout? = null
    private var modeRowBypass: LinearLayout? = null
    private var modeRowOnly: LinearLayout? = null
    private var modeCheckBypass: TextView? = null
    private var modeCheckOnly: TextView? = null

    private fun L(fa: String, en: String): String = AppLanguage.t(this, fa, en)
    private fun dp(v: Int): Int = SimpleTheme.dp(this, v)
    private fun fg(): String = SimpleTheme.text(this)
    private fun subFg(): String = SimpleTheme.sub(this)

    /** Small glyph in a tinted circle (drawn, no bitmap asset). */
    private fun glyphView(glyph: String, sizeDp: Int): TextView =
        TextView(this).apply {
            text = glyph
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.parseColor(SimpleTheme.accent(this@SplitTunnelActivity)))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(SimpleTheme.accentSoft(this@SplitTunnelActivity)))
            }
            layoutParams = LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp))
        }

    private fun persist() {
        try { SplitTunnelStore.save(this, mode, picked) } catch (_: Exception) {}
        refreshSummary()
    }

    private fun refreshSummary() {
        val count = picked.size
        summaryView?.text = if (AppLanguage.isEnglish(this))
            SplitTunnelPure.summaryEn(mode, count)
        else SplitTunnelPure.summaryFa(mode, count)
        onlyHintView?.visibility =
            if (mode == SplitTunnelPure.MODE_ONLY && picked.isEmpty()) View.VISIBLE else View.GONE
        refreshModeRows()
    }

    private fun refreshModeRows() {
        val dark = SimpleTheme.isDark(this)
        val selBg = if (dark) "#1E3A24" else "#E6F4EA"
        val selFg = if (dark) "#A5D6A7" else "#14532D"
        val pairs = listOf(
            Triple(modeRowBypass, modeCheckBypass, mode == SplitTunnelPure.MODE_BYPASS),
            Triple(modeRowOnly, modeCheckOnly, mode == SplitTunnelPure.MODE_ONLY)
        )
        for ((row, check, selected) in pairs) {
            row?.background = if (selected) GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(Color.parseColor(selBg))
                setStroke(dp(1), Color.parseColor("#2E9E5B"))
            } else SimpleTheme.roundedOutline(SimpleTheme.card(this), SimpleTheme.line(this), 16, this)
            check?.text = if (selected) "✓" else ""
            check?.setTextColor(Color.parseColor(selFg))
        }
    }

    private fun norm(s: String): String {
        return s.trim().lowercase()
            .replace('\u200C', ' ').replace('\u200D', ' ')
            .replace("ـ", "")
            .replace("آ", "ا").replace("أ", "ا").replace("إ", "ا")
            .replace("ی", "ي").replace("ک", "ك")
    }

    private fun renderList(query: String) {
        val box = listBox ?: return
        box.removeAllViews()
        val q = norm(query)
        val shown = apps.filter { (pkg, label) ->
            if (q.isBlank()) true
            else {
                val hay = norm(label) + " " + norm(pkg)
                val rawHay = (label + " " + pkg).lowercase()
                hay.contains(q) || rawHay.contains(query.trim().lowercase())
            }
        }
        if (shown.isEmpty()) {
            box.addView(TextView(this).apply {
                text = L("اپی با این اسم پیدا نشد.", "No app matches that name.")
                setTextColor(Color.parseColor(subFg()))
                setPadding(0, dp(8), 0, dp(8))
            })
            return
        }
        for ((index, pair) in shown.withIndex()) {
            val (pkg, label) = pair
            if (index > 0) {
                box.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, 1
                    ).apply { setMargins(0, dp(2), 0, dp(2)) }
                    setBackgroundColor(Color.parseColor(SimpleTheme.line(this@SplitTunnelActivity)))
                })
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            row.addView(CheckBox(this).apply {
                isChecked = picked.contains(pkg)
                setOnCheckedChangeListener { _, c ->
                    if (c) picked.add(pkg) else picked.remove(pkg)
                    persist()
                }
            })
            try {
                val icon = packageManager.getApplicationIcon(pkg)
                row.addView(ImageView(this).apply {
                    setImageDrawable(icon)
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor("#14000000"))
                    }
                    setPadding(dp(2), dp(2), dp(2), dp(2))
                    layoutParams = LinearLayout.LayoutParams(dp(32), dp(32)).apply {
                        setMargins(dp(8), 0, dp(8), 0)
                    }
                })
            } catch (_: Exception) {}
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = label; textSize = 15f
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                setTextColor(Color.parseColor(fg()))
            })
            col.addView(TextView(this).apply {
                text = pkg; textSize = 12f
                setTextColor(Color.parseColor(subFg()))
            })
            row.addView(col)
            box.addView(row)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = try { SplitTunnelStore.readMode(this) } catch (_: Exception) { SplitTunnelPure.MODE_BYPASS }
        picked = try { SplitTunnelStore.readSet(this).toMutableSet() } catch (_: Exception) { mutableSetOf() }

        val dir = if (AppLanguage.isLtr(this)) View.LAYOUT_DIRECTION_LTR else View.LAYOUT_DIRECTION_RTL
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = dir
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        root.setOnApplyWindowInsetsListener { v, insets ->
            v.setPadding(
                dp(16) + insets.systemWindowInsetLeft,
                dp(16) + insets.systemWindowInsetTop,
                dp(16) + insets.systemWindowInsetRight,
                dp(16) + insets.systemWindowInsetBottom)
            insets
        }
        val scroll = ScrollView(this).apply {
            background = SimpleTheme.bgDrawable(this@SplitTunnelActivity)
            isFillViewport = true
        }
        scroll.addView(root)

        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(0, 0, 0, dp(4))
            addView(glyphView("⇄", 36))
            addView(TextView(this@SplitTunnelActivity).apply {
                text = L("کدام برنامه‌ها از فیلترشکن استفاده کنند", "Which apps use the VPN")
                textSize = 20f
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                setTextColor(Color.parseColor(fg()))
                layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { setMargins(dp(12), 0, 0, 0) }
            })
        })
        root.addView(TextView(this).apply {
            text = L(
                "انتخاب کن کدام برنامه‌ها با فیلترشکن کار کنند و کدام‌ها بدون آن.",
                "Choose which apps work with the VPN and which without it.")
            textSize = 12f
            setTextColor(Color.parseColor(subFg()))
            setPadding(0, 0, 0, dp(4))
        })
        summaryView = TextView(this).apply {
            textSize = 13f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setTextColor(Color.parseColor(fg()))
            setPadding(0, 0, 0, dp(12))
        }
        root.addView(summaryView)

        fun modeRow(
            icon: String, title: String, desc: String, value: String
        ): Pair<LinearLayout, TextView> {
            val check = TextView(this).apply {
                textSize = 16f
                setTypeface(null, android.graphics.Typeface.BOLD)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                background = SimpleTheme.roundedOutline(
                    SimpleTheme.card(this@SplitTunnelActivity),
                    SimpleTheme.line(this@SplitTunnelActivity), 16, this@SplitTunnelActivity)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, dp(4), 0, dp(4)) }
                setOnClickListener {
                    if (mode != value) {
                        mode = value
                        persist()
                        refreshModeRows()
                    }
                }
            }
            row.addView(glyphView(icon, 36).apply {
                (layoutParams as LinearLayout.LayoutParams).setMargins(0, 0, dp(12), 0)
            })
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = title; textSize = 15f
                setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
                setTextColor(Color.parseColor(fg()))
            })
            col.addView(TextView(this).apply {
                text = desc; textSize = 12f
                setTextColor(Color.parseColor(subFg()))
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(col)
            row.addView(check)
            root.addView(row)
            return row to check
        }

        val bypass = modeRow(
            "⇄",
            L("همه به‌جز انتخاب‌شده‌ها", "All except selected"),
            L("همه برنامه‌ها از فیلترشکن عبور می‌کنند، به‌جز برنامه‌هایی که انتخاب می‌کنی.",
                "Every app goes through the VPN except the ones you pick."),
            SplitTunnelPure.MODE_BYPASS
        )
        modeRowBypass = bypass.first; modeCheckBypass = bypass.second
        val only = modeRow(
            "✓",
            L("فقط انتخاب‌شده‌ها", "Only selected"),
            L("فقط برنامه‌هایی که انتخاب می‌کنی از فیلترشکن عبور می‌کنند.",
                "Only the apps you pick go through the VPN."),
            SplitTunnelPure.MODE_ONLY
        )
        modeRowOnly = only.first; modeCheckOnly = only.second

        onlyHintView = TextView(this).apply {
            text = L(
                "برای این حالت حداقل یک برنامه انتخاب کن — تا وقتی چیزی انتخاب نشده، همه برنامه‌ها از فیلترشکن عبور می‌کنند.",
                "Pick at least one app for this mode — until then, every app goes through the VPN.")
            textSize = 12f
            setTextColor(Color.parseColor(subFg()))
            setPadding(dp(4), dp(8), dp(4), 0)
            visibility = View.GONE
        }
        root.addView(onlyHintView)
        root.addView(TextView(this).apply {
            text = L("از اتصال بعدی اعمال می‌شود.", "Applies from the next connection.")
            textSize = 12f
            setTextColor(Color.parseColor(subFg()))
            setPadding(dp(4), dp(8), dp(4), dp(12))
        })

        root.addView(TextView(this).apply {
            text = L("برنامه‌ها", "Apps")
            textSize = 15f
            setTypeface(android.graphics.Typeface.DEFAULT_BOLD)
            setTextColor(Color.parseColor(fg()))
            setPadding(0, 0, 0, dp(8))
        })
        val searchBox = EditText(this).apply {
            hint = L("جستجوی اسم برنامه…", "Search app name…")
            setSingleLine()
            background = SimpleTheme.roundedOutline(
                SimpleTheme.card(this@SplitTunnelActivity),
                SimpleTheme.line(this@SplitTunnelActivity), 16, this@SplitTunnelActivity)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            setTextColor(Color.parseColor(fg()))
            setHintTextColor(Color.parseColor(subFg()))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    renderList(s.toString())
                }
            })
        }
        root.addView(searchBox)
        listBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(listBox)
        listBox?.addView(TextView(this).apply {
            text = L("در حال بارگذاری…", "Loading…")
            setTextColor(Color.parseColor(subFg()))
            setPadding(0, dp(8), 0, dp(8))
        })
        AppListLoader.loadAsync(this) { list ->
            if (isFinishing || isDestroyed) return@loadAsync
            apps = list
            renderList(searchBox.text.toString())
        }

        refreshSummary()
        setContentView(scroll)
        try {
            window.statusBarColor = Color.parseColor(SimpleTheme.bg(this))
            window.navigationBarColor = Color.parseColor(SimpleTheme.bg(this))
        } catch (_: Exception) {}
    }
}
