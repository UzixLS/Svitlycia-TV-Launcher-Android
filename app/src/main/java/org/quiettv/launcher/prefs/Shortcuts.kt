package org.quiettv.launcher.prefs

import android.annotation.SuppressLint
import android.view.KeyEvent

/** Never derive additional bindings from arbitrary codes sent by a remote or a saved setting. */
// These constants are compile-time integers. Some TV firmware sends the dedicated
// key codes on older systems. No post-26 method or field lookup is needed.
@SuppressLint("InlinedApi")
internal enum class ShortcutGroup(val codes: IntRange) {
    FUNCTION(KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12),
    BUTTON(KeyEvent.KEYCODE_BUTTON_1..KeyEvent.KEYCODE_BUTTON_16),
    VIDEO(KeyEvent.KEYCODE_VIDEO_APP_1..KeyEvent.KEYCODE_VIDEO_APP_8),
    FEATURED(KeyEvent.KEYCODE_FEATURED_APP_1..KeyEvent.KEYCODE_FEATURED_APP_4),
    DEMO(KeyEvent.KEYCODE_DEMO_APP_1..KeyEvent.KEYCODE_DEMO_APP_4);

    companion object {
        fun find(code: Int): ShortcutGroup? = entries.firstOrNull { code in it.codes }
    }
}

/** A missing app may be unbound, but a stale picker row must never create a new binding. */
internal fun Map<Int, String>.changeShortcut(code: Int, app: String?, available: Set<String>): Map<Int, String> =
    when {
        ShortcutGroup.find(code) == null -> this
        app == null -> this - code
        app.isBlank() || app !in available -> this
        else -> this + (code to app)
    }
