package org.quiettv.launcher

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class ShortcutFilterTest {
    private val filter = ShortcutFilter()
    private val code = KeyEvent.KEYCODE_BUTTON_3
    private var launches = 0

    private fun send(button: Int = code, action: Int = KeyEvent.ACTION_DOWN, repeat: Int = 0,
                     device: Int = 1, allowed: Boolean = true, success: Boolean = true) =
        filter.handle(button, device, action, repeat, allowed) { launches++; success }

    @Test fun noSystemControlCanLaunchAnApp() {
        for (c in listOf(
            KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_MUTE,
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_SPACE
        )) assertFalse(send(c))
        assertEquals(0, launches)
    }

    @Test fun repeatsStayWithTheOriginalDeviceUntilRelease() {
        assertTrue(send())
        assertFalse(send(repeat = 1, device = 2))
        assertFalse(send(action = KeyEvent.ACTION_UP, device = 2))
        assertTrue(send(repeat = 1))
        assertTrue(send(action = KeyEvent.ACTION_UP, allowed = false))
        assertFalse(send(action = KeyEvent.ACTION_UP))
        assertEquals(1, launches)
    }

    @Test fun blockAndFailureNeverConsumeTheRelease() {
        assertFalse(send(allowed = false))
        assertEquals(0, launches)
        assertFalse(send(success = false))
        assertFalse(send(repeat = 1))
        assertFalse(send(action = KeyEvent.ACTION_UP))
        assertFalse(send(action = -1))
        assertEquals(1, launches)
    }

    @Test fun interruptClearsOnlyThisServicesState() {
        assertTrue(send())
        filter.clear()
        assertFalse(send(repeat = 1))
        assertFalse(send(action = KeyEvent.ACTION_UP))
        assertTrue(send())
        assertEquals(2, launches)
    }
}
