package org.quiettv.launcher

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.os.PowerManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import org.quiettv.launcher.data.openApp
import org.quiettv.launcher.home.supportedShortcut
import org.quiettv.launcher.prefs.PreferenceStore

/** Optional Android service. No accessibility events, window data or gestures are requested. */
class ShortcutService : AccessibilityService() {
    internal companion object {
        // The launcher needs its own events, in particular while learning a button.
        var quietTvFocused = false
    }

    private val assignments by lazy { PreferenceStore(this) }
    private val guard by lazy { getSystemService(KeyguardManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val filter = ShortcutFilter()

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = filter.clear()

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (!supportedShortcut(event.keyCode)) return false
        return filter.handle(
            event.keyCode, event.deviceId, event.action, event.repeatCount,
            allowed = !quietTvFocused && event.hasNoModifiers() && !event.isCanceled,
        ) { code ->
            val app = assignments.shortcutMap()[code] ?: return@handle false
            if (power?.isInteractive != true || guard?.isKeyguardLocked != false) return@handle false
            openApp(this, app)
        }
    }
}

/** Consume repeats and release only when we successfully handled the matching press. */
internal class ShortcutFilter {
    private val consumed = mutableSetOf<Pair<Int, Int>>()

    fun clear() = consumed.clear()

    fun handle(code: Int, device: Int, action: Int, repeats: Int, allowed: Boolean, launch: (Int) -> Boolean): Boolean {
        if (!supportedShortcut(code)) return false
        val id = device to code
        if (action == KeyEvent.ACTION_UP) return consumed.remove(id)
        if (action != KeyEvent.ACTION_DOWN) return false
        if (repeats != 0) return id in consumed
        consumed.remove(id)
        if (!allowed || !launch(code)) return false
        consumed.add(id)
        return true
    }
}
