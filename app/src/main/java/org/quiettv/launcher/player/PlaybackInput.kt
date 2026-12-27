package org.quiettv.launcher.player

import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.media3.common.C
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

    fun openTracks(type: Int? = null) {
        cancelPress()
        touch()
        menuIndex = trackMenuStart(session.choices, type)
    }

    fun syncChoices() {
        val current = menuIndex ?: return
        menuIndex = if (session.choices.isEmpty()) null else current.coerceIn(session.choices.indices)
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
        val choice = session.choices.getOrNull(index) ?: return
        if (!choice.selectable) return
        session.select(choice)
        menuIndex = null
        touch()
    }

    suspend fun repeatWhileHeld(held: Press) {
        while (true) {
            delay(transport.waitForTick(held, SystemClock.uptimeMillis()) ?: return)
            if (!transport.tick(held, SystemClock.uptimeMillis())) return
            touch()
        }
    }

    fun handle(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (session.awaitingQueue) {
            if (code == KeyEvent.KEYCODE_MEDIA_STOP) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) exit()
                return true
            }
            return when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_SPACE -> true
                else -> isConfirm(code) || channelStep(code) != 0
            }
        }
        if (event.action == KeyEvent.ACTION_UP) {
            val handled = transport.up(code, event.eventTime, event.deviceId, event.isCanceled, event.downTime)
            if (handled) touch()
            return handled
        }
        if (event.action != KeyEvent.ACTION_DOWN) return false
        // Keep D-pad control of the track selector. Dedicated channel keys may dismiss it.
        if (session.live && channelStep(code) != 0 && (menuIndex == null ||
                code == KeyEvent.KEYCODE_CHANNEL_UP || code == KeyEvent.KEYCODE_CHANNEL_DOWN)) {
            menuIndex = null
            touch()
            return transport.down(code, event.downTime, event.deviceId, event.repeatCount)
        }
        val menu = menuIndex
        if (menu != null) {
            when {
                code == KeyEvent.KEYCODE_DPAD_DOWN -> menuIndex = (menu + 1).coerceAtMost(session.choices.lastIndex.coerceAtLeast(0))
                code == KeyEvent.KEYCODE_DPAD_UP -> menuIndex = (menu - 1).coerceAtLeast(0)
                isConfirm(code) -> if (event.repeatCount == 0) choose(menu)
                code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT -> back()
                code == KeyEvent.KEYCODE_MENU -> if (event.repeatCount == 0) back()
                code == KeyEvent.KEYCODE_CAPTIONS -> if (event.repeatCount == 0) openTracks(C.TRACK_TYPE_TEXT)
                code == KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> if (event.repeatCount == 0) openTracks(C.TRACK_TYPE_AUDIO)
                else -> return false
            }
            return true
        }
        if (session.live && isConfirm(code) && session.playing && !session.failed) {
            if (event.repeatCount == 0) {
                if (session.showTrackShortcut) openTracks() else touch()
            }
            return true
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU -> if (event.repeatCount == 0) openTracks()
            KeyEvent.KEYCODE_CAPTIONS -> if (event.repeatCount == 0) openTracks(C.TRACK_TYPE_TEXT)
            KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK -> if (event.repeatCount == 0) openTracks(C.TRACK_TYPE_AUDIO)
            KeyEvent.KEYCODE_DPAD_DOWN -> Unit
            else -> if (!transport.down(code, event.downTime, event.deviceId, event.repeatCount, event.eventTime)) return false
        }
        touch()
        return true
    }
}
