package org.quiettv.launcher.player

/**
 * A conservative signal for a running video decoder that accepts new samples but
 * produces no output at all. A missing first frame, sparse video or an exhausted
 * source alone is not evidence of a decoder failure. Call on the player thread.
 */
internal class VideoStallGuard {
    private var startMs = -1L
    private var startPosition = 0L
    private var startQueued = 0
    private var lastMs = 0L
    private var lastPosition = 0L
    private var lastProgressMs = 0L
    private var lastInputMs = 0L
    private var lastQueued = 0
    private var lastRendered = 0
    private var lastSkipped = 0
    private var lastDropped = 0
    private var reported = false

    /** Also reset on seek, item, surface or decoder changes between polls. */
    fun reset() {
        startMs = -1L
        reported = false
    }

    /** bufferedMs is remaining playable time, not the absolute buffered position. */
    fun sample(
        nowMs: Long, positionMs: Long, queued: Int, rendered: Int, skipped: Int, dropped: Int,
        bufferedMs: Long, playing: Boolean, eligible: Boolean,
    ): Boolean {
        if (!eligible || !playing || nowMs < 0 || positionMs < 0 || bufferedMs < 2_000 ||
            rendered <= 0 || queued <= 0 || skipped < 0 || dropped < 0) {
            reset()
            return false
        }
        val dt = nowMs - lastMs
        if (startMs < 0 || dt !in 0L..1_500L || positionMs - lastPosition !in 0L..(dt * 3 + 250) ||
            nowMs - lastProgressMs > 1_500 || nowMs - lastInputMs > 2_000 || queued < lastQueued ||
            rendered != lastRendered || skipped != lastSkipped || dropped != lastDropped) {
            startMs = nowMs
            startPosition = positionMs
            startQueued = queued
            lastInputMs = nowMs
            lastProgressMs = nowMs
            reported = false
        } else {
            if (queued > lastQueued) lastInputMs = nowMs
            if (positionMs > lastPosition) lastProgressMs = nowMs
        }
        lastMs = nowMs
        lastPosition = positionMs
        lastQueued = queued
        lastRendered = rendered
        lastSkipped = skipped
        lastDropped = dropped

        // Six samples spread over a long slideshow or arriving in one burst
        // after starvation are not evidence of continuous input.
        val elapsed = nowMs - startMs
        if (reported || nowMs != lastProgressMs || elapsed < 6_000 || positionMs - startPosition < 4_000 ||
            (queued - startQueued) * 1_000L < elapsed) return false
        reported = true
        return true
    }
}
