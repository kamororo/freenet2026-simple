// SimpleSettingsActivity.kt — REDIRECT STUB (v1.2).
//
// v1.1 opened this activity when the user tapped تنظیمات.
// v1.2 reworks navigation: Home and Settings are two panes
// of ONE screen (SimpleHomeActivity), switching with a
// classy left/right slide, and no new page ever opens. This
// file stays only so the activity declaration in the
// manifest (and any stale intent) keeps working: it forwards
// to the home screen showing the settings pane and finishes
// itself. All settings UI lives in
// SimpleHomeActivity.buildSettingsPane now.
package com.renamer

import android.app.Activity
import android.content.Intent
import android.os.Bundle

class SimpleSettingsActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val home = Intent(this, SimpleHomeActivity::class.java).apply {
            putExtra(SimpleHomeActivity.EXTRA_SHOW_SETTINGS, true)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        startActivity(home)
        finish()
    }
}
