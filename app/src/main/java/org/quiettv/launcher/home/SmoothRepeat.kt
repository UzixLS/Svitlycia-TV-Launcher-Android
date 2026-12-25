package org.quiettv.launcher.home

/**
 * Integrate a rate in cells/second, not cells per Android repeat. No callbacks
 * are posted: a release discards even the fractional part of the last step.
 */
internal class SmoothRepeat {
    private var direction = 0
    private var pressedAt = 0L
    private var previous = 0L
    private var repeating = false
    private var fraction = 0.0

    fun stop() {
        direction = 0
        repeating = false
        fraction = 0.0
    }

    fun release(dx: Int, dy: Int) {
        if (dx + dy * 2 == direction) stop()
    }

    fun steps(dx: Int, dy: Int, repeatCount: Int, eventTime: Long, downTime: Long): Int {
        val key = dx + dy * 2
        if (repeatCount == 0) {
            stop()
            direction = key
            pressedAt = downTime
            previous = eventTime
            return 1
        }
        // A stale repeat cannot restart a finished hold or reverse another key.
        if (direction == 0 || direction != key || downTime != pressedAt || eventTime <= previous) return 0
        val gap = eventTime - previous
        previous = eventTime
        if (!repeating) {
            // The interval before Android starts repeating is a deliberate pause.
            repeating = true
            return 1
        }
        val age = (eventTime - pressedAt).coerceAtLeast(0)
        // Do not catch up on a stalled or sleeping input device in a single jump.
        val interval = minOf(gap, 125L, age)
        fraction += distance(age) - distance(age - interval)
        val whole = fraction.toInt()
        fraction -= whole
        return whole
    }

    /** Integral of smoothstep. Rate and acceleration meet the plateau smoothly. */
    private fun distance(ms: Long): Double {
        val seconds = ms / 1000.0
        val t = (seconds / RAMP).coerceAtMost(1.0)
        return INITIAL * seconds + (MAXIMUM - INITIAL) *
            (RAMP * t * t * t * (1.0 - t / 2) + (seconds - RAMP).coerceAtLeast(0.0))
    }

    private companion object {
        const val INITIAL = 8.0
        const val MAXIMUM = 72.0
        const val RAMP = 4.5
    }
}
