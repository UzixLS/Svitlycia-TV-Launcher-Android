package org.quiettv.launcher.player

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay

/** Bridges Android key events and Compose's timer to a single transport state machine. */
internal class PlaybackInput(private val session: Playback, private val exit: () -> Unit) {
    var menuIndex by mutableStateOf<Int?>(null)
        private set
    var press by mutableStateOf<Press?>(null, referentialEqualityPolicy())
        private set
    var lastInteraction by mutableLongStateOf(SystemClock.uptimeMillis())
        private set
    private val transport = TransportKeys(session, exit) { press = it }

    fun touch() {
        lastInteraction = SystemClock.uptimeMillis()
    }

    fun cancelPress() = transport.cancel()

    fun openTracks() {
        cancelPress()
        touch()
        if (session.choices.isNotEmpty()) menuIndex = 0
    }

    fun back() {
        if (menuIndex != null) {
            menuIndex = null
            touch()
        } else {
            cancelPress()
            exit()
        }
    }

    fun choose(index: Int) {
        session.choices.getOrNull(index)?.let { session.select(it) }
        menuIndex = null
        touch()
    }

    suspend fun repeatWhileHeld(held: Press) {
        delay((held.startedAt + HOLD_MS - SystemClock.uptimeMillis()).coerceAtLeast(0))
        while (transport.tick(held, SystemClock.uptimeMillis())) {
            touch()
            delay(240)
        }
    }

    fun handle(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_UP) {
            val handled = transport.up(code, event.eventTime, event.deviceId, event.isCanceled)
            if (handled) touch()
            return handled
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val menu = menuIndex
        if (menu != null) {
            when {
                code == KeyEvent.KEYCODE_DPAD_DOWN -> menuIndex = (menu + 1).coerceAtMost(session.choices.lastIndex.coerceAtLeast(0))
                code == KeyEvent.KEYCODE_DPAD_UP -> menuIndex = (menu - 1).coerceAtLeast(0)
                isConfirm(code) -> if (event.repeatCount == 0) choose(menu)
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> back()
                else -> return false
            }
            return true
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU,
            KeyEvent.KEYCODE_CAPTIONS, KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK ->
                if (event.repeatCount == 0) openTracks()
            KeyEvent.KEYCODE_DPAD_DOWN -> Unit
            else -> if (!transport.down(code, event.downTime, event.deviceId, event.repeatCount)) return false
        }
        touch()
        return true
    }
}
