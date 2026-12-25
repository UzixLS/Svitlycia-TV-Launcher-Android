package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap

/**
 * AVI interleaves audio and video in physical order. Media3 takes the earlier
 * file offset across streams. When that is a sound chunk just before a picture
 * key, its video reader rounds the chunk number back to the *previous* key but
 * starts consuming data here. This shifts every following picture by a GOP.
 *
 * Detect a proven inversion: a packet with a later PTS physically precedes the
 * keyframe bracketing the same target. Start on that key instead. Both offsets
 * come from the already parsed idx1. No disk access or decoder retries.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class AviSeekMap(private val delegate: SeekMap) : SeekMap by delegate {
    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        val normal = delegate.getSeekPoints(timeUs)
        val packet = normal.first
        if (normal.second != packet || packet.position <= 0L || packet.timeUs <= 0L ||
            timeUs - packet.timeUs !in 0L..150_000L
        ) return normal
        // At an earlier time the video point may precede the interleaved audio.
        // Its second endpoint then exposes the exact key that would be missed.
        val range = delegate.getSeekPoints((timeUs - 1_000_000L).coerceAtLeast(0L))
        val key = range.second
        if (range.first.position >= packet.position || key.position <= packet.position ||
            key.timeUs >= packet.timeUs || key.timeUs <= range.first.timeUs ||
            timeUs - key.timeUs !in 0L..1_000_000L
        ) return normal
        return SeekMap.SeekPoints(key)
    }
}
