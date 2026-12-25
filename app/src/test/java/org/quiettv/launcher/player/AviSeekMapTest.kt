package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class AviSeekMapTest {
    private val video = SeekPoint(24_000_000L, 500_000L)
    private val previous = SeekPoint(12_000_000L, 210_000L)
    private val target = 24_200_000L
    private val sound = SeekPoint(24_180_000L, 492_000L)

    private fun corrected(normal: SeekMap.SeekPoints, earlier: SeekMap.SeekPoints): SeekMap.SeekPoints {
        val delegate = object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = 50_000_000L
            override fun getSeekPoints(timeUs: Long) = if (timeUs == target) normal else earlier
        }
        val map = AviSeekMap(delegate)
        assertEquals(delegate.durationUs, map.durationUs)
        return map.getSeekPoints(target)
    }

    @Test fun startFromThePictureKeyWhenSoundCrossesItInReverseTimeOrder() {
        val result = corrected(SeekMap.SeekPoints(sound), SeekMap.SeekPoints(previous, video))
        assertEquals(video, result.first)
        assertEquals(video, result.second)
    }

    @Test fun keepNormalOrderAndAmbiguousOrUnbracketedStreamsUntouched() {
        val normal = SeekMap.SeekPoints(sound)
        for (pair in listOf(
            SeekMap.SeekPoints(previous),
            SeekMap.SeekPoints(previous, SeekPoint(24_240_000L, video.position)),
            SeekMap.SeekPoints(previous, SeekPoint(24_000_000L, sound.position - 1)),
            SeekMap.SeekPoints(previous, SeekPoint(21_000_000L, video.position)),
        )) assertSame(normal, corrected(normal, pair))
        val bracket = SeekMap.SeekPoints(sound, SeekPoint(24_300_000L, 509_000L))
        assertSame(bracket, corrected(bracket, SeekMap.SeekPoints(previous, video)))
        val early = SeekMap.SeekPoints(SeekPoint(0L, 0L))
        assertSame(early, corrected(early, SeekMap.SeekPoints(previous, video)))
    }
}
