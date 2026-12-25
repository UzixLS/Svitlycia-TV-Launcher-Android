package org.quiettv.launcher.player

import android.view.KeyEvent
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind

internal fun Entry.isLiveChannel() = kind == Kind.VIDEO && live != null

internal fun channelIndex(index: Int, count: Int, direction: Int): Int {
    if (count < 2 || index !in 0 until count || direction == 0) return index
    return when {
        direction > 0 -> if (index == count - 1) 0 else index + 1
        index == 0 -> count - 1
        else -> index - 1
    }
}

internal fun channelStep(code: Int): Int = when (code) {
    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_DPAD_UP,
    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT -> 1
    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_DPAD_DOWN,
    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -1
    else -> 0
}

internal interface PlaybackTarget {
    val index: Int
    val current: Entry
    val live: Boolean get() = current.isLiveChannel()
    val playing: Boolean
    fun toggle()
    fun skip(direction: Int)
    fun seek(step: Long)
}

internal fun isConfirm(code: Int): Boolean =
    code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
        code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A

/**
 * One movement source per gesture. Android's repeat events do not add seeks to the timer.
 * Only primitive values cross this boundary, so virtual time and a fake player can test it on a JVM.
 */
internal class TransportKeys(
    private val player: PlaybackTarget,
    private val exit: () -> Unit,
    private val onPress: (Press?) -> Unit,
) {
    private var held: Press? = null
    private var advanced = false

    fun cancel() {
        held = null
        advanced = false
        onPress(null)
    }

    private fun begin(code: Int, downTime: Long, deviceId: Int, direction: Int, arrow: Boolean) {
        if (held != null) return
        val tapSkips = arrow && player.current.kind == Kind.AUDIO
        held = Press(code, direction, downTime, tapSkips, deviceId, player.index)
        advanced = false
        onPress(held)
        if (!tapSkips) player.seek(direction * 10_000L)
    }

    fun down(code: Int, downTime: Long, deviceId: Int, repeat: Int): Boolean {
        if (player.live) {
            val step = channelStep(code)
            if (step != 0) {
                cancel()
                if (repeat == 0) player.skip(step)
                return true
            }
            // Consume dedicated transport keys without starting a hold timer or touching a live timeline.
            if (code == KeyEvent.KEYCODE_MEDIA_REWIND || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) return true
        }
        val arrow = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT
        if (arrow || code == KeyEvent.KEYCODE_MEDIA_REWIND || code == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD) {
            val left = code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_MEDIA_REWIND
            if (repeat == 0) begin(code, downTime, deviceId, if (left) -1 else 1, arrow)
            return true
        }
        val toggle = isConfirm(code) || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE || code == KeyEvent.KEYCODE_SPACE
        when {
            toggle -> if (repeat == 0) player.toggle()
            code == KeyEvent.KEYCODE_MEDIA_PLAY -> if (repeat == 0 && !player.playing) player.toggle()
            code == KeyEvent.KEYCODE_MEDIA_PAUSE -> if (repeat == 0 && player.playing) player.toggle()
            code == KeyEvent.KEYCODE_MEDIA_STOP -> {
                cancel()
                if (repeat == 0) exit()
            }
            code == KeyEvent.KEYCODE_MEDIA_PREVIOUS || code == KeyEvent.KEYCODE_MEDIA_NEXT -> {
                cancel()
                if (repeat == 0) player.skip(if (code == KeyEvent.KEYCODE_MEDIA_PREVIOUS) -1 else 1)
            }
            else -> return false
        }
        return true
    }

    /** A callback queued for a prior press must not affect a new press, even for the same key. */
    fun tick(token: Press, now: Long): Boolean {
        if (held !== token) return false
        if (player.live || player.index != token.itemIndex) {
            cancel()
            return false
        }
        if (token.isHold(now)) {
            advanced = true
            player.seek(token.seekStep(now))
        }
        return true
    }

    fun up(code: Int, eventTime: Long, deviceId: Int, canceled: Boolean): Boolean {
        val token = held ?: return false
        if (token.code != code || token.deviceId != deviceId || eventTime < token.startedAt) return false
        // Some TV drivers report the original down timestamp again on release.
        val skip = !canceled && !advanced && player.index == token.itemIndex && token.skipsOnRelease(eventTime)
        cancel()
        if (skip) player.skip(token.direction)
        return true
    }
}
