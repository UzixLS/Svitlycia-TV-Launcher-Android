package org.quiettv.launcher.home

import android.view.KeyEvent.*
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.prefs.changeShortcut

class ShortcutPanelTest {
    @Test fun onlyDedicatedShortcutsAreAccepted() {
        val expected = (131..142).toList() + (188..203).toList() + (289..304).toList()
        assertEquals(expected, (-1..600).filter(::supportedShortcut))
        assertTrue(supportedShortcut(190))
        assertFalse(supportedShortcut(Int.MAX_VALUE))
        assertFalse(supportedShortcut(Int.MIN_VALUE))
    }

    @Test fun captureIsExplicitAndRejectsRepeatsOrCanceledEvents() {
        val capture = ShortcutPage.Capture
        val code = KEYCODE_BUTTON_3
        assertSame(ShortcutPage.Overview, ShortcutPage.Overview.capture(code, ACTION_DOWN, 0, false))
        assertSame(capture, capture.capture(code, ACTION_UP, 0, false))
        assertSame(capture, capture.capture(code, ACTION_DOWN, 1, false))
        assertSame(capture, capture.capture(code, ACTION_DOWN, 0, true))
        val picked = capture.capture(code, ACTION_DOWN, 0, false)
        assertEquals(ShortcutPage.PickApp(code), picked)
        assertSame(picked, picked.capture(KEYCODE_VIDEO_APP_3, ACTION_DOWN, 0, false))
    }

    @Test fun allFunctionKeysRejectHeldRepeatsUntilAFreshPress() {
        val capture = ShortcutPage.Capture
        for (code in KEYCODE_F1..KEYCODE_F12) {
            assertSame(capture, capture.capture(code, ACTION_DOWN, 3, false))
            assertSame(capture, capture.capture(code, ACTION_UP, 0, false))
            assertSame(capture, capture.capture(code, ACTION_DOWN, 0, true))
            val picked = capture.capture(code, ACTION_DOWN, 0, false)
            assertEquals(ShortcutPage.PickApp(code), picked)
            assertSame(picked, picked.capture(code, ACTION_DOWN, 1, false))
            assertSame(picked, picked.capture(code, ACTION_UP, 0, false))
        }
    }

    @Test fun functionKeysCanBeLearnedWithoutReplacingOtherMappings() {
        val capture = ShortcutPage.Capture
        val base = mapOf(KEYCODE_BUTTON_3 to "old")
        assertEquals(ShortcutPage.PickApp(KEYCODE_F1), capture.capture(131, ACTION_DOWN, 0, false))
        val next = base.changeShortcut(131, "new", setOf("new"))
        assertEquals("new", next[KEYCODE_F1])
        assertEquals("old", next[KEYCODE_BUTTON_3])
        assertEquals(mapOf(131 to "new"), next.changeShortcut(190, null, emptySet()))
        assertEquals(base, next.changeShortcut(131, null, emptySet()))
    }

    @Test fun systemNavigationAndMediaKeysRemainUnbound() {
        val reserved = listOf(
            KEYCODE_POWER, KEYCODE_TV_POWER, KEYCODE_HOME, KEYCODE_BACK, KEYCODE_MENU, KEYCODE_SETTINGS,
            KEYCODE_VOLUME_UP, KEYCODE_VOLUME_DOWN, KEYCODE_VOLUME_MUTE, KEYCODE_VOICE_ASSIST,
            KEYCODE_DPAD_CENTER, KEYCODE_DPAD_LEFT, KEYCODE_DPAD_RIGHT, KEYCODE_DPAD_UP, KEYCODE_DPAD_DOWN,
            KEYCODE_ENTER, KEYCODE_BUTTON_A, KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_CHANNEL_UP, KEYCODE_CHANNEL_DOWN,
        )
        val original = mapOf(KEYCODE_BUTTON_3 to "old")
        for (code in reserved) {
            assertSame(ShortcutPage.Capture, ShortcutPage.Capture.capture(code, ACTION_DOWN, 0, false))
            assertSame(original, original.changeShortcut(code, "new", setOf("new")))
        }
    }

    @Test fun assigningChangingAndRemovingDoNotAffectOtherButtons() {
        val installed = setOf("alpha", "beta")
        val key = KEYCODE_BUTTON_3
        val first = mapOf(KEYCODE_VIDEO_APP_1 to "beta")
        val added = first.changeShortcut(key, "alpha", installed)
        assertEquals("alpha", added[key])
        val updated = added.changeShortcut(key, "beta", installed)
        assertEquals("beta", updated[key])
        assertEquals("beta", updated[KEYCODE_VIDEO_APP_1])
        assertSame(updated, updated.changeShortcut(key, "removed", installed))
        assertSame(updated, updated.changeShortcut(key, "", installed))
        assertEquals(first, updated.changeShortcut(key, null, emptySet()))
        assertFalse(key in first)
    }
}
