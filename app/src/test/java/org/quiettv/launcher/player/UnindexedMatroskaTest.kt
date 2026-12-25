package org.quiettv.launcher.player

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import org.junit.Assert.*
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class UnindexedMatroskaTest {
    private class Delegate(val supplied: SeekMap) : Extractor {
        var sought = -1L
        var position = -1L
        var reads = 0

        override fun sniff(input: ExtractorInput) = true
        override fun init(output: ExtractorOutput) { output.seekMap(supplied) }
        override fun seek(position: Long, timeUs: Long) {
            this.position = position
            sought = timeUs
        }
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
            reads++
            return Extractor.RESULT_CONTINUE
        }
        override fun release() = Unit
    }

    private lateinit var timeline: SeekMap
    private val output = object : ExtractorOutput {
        override fun track(id: Int, type: Int) = DiscardingTrackOutput()
        override fun seekMap(seekMap: SeekMap) { timeline = seekMap }
        override fun endTracks() = Unit
    }
    private fun input(position: Long) = DefaultExtractorInput({ _, _, _ -> -1 }, position, 12_000)

    @Test fun neverTouchesAnIndexedMovieOrGuessesAnUnknownDuration() {
        val indexed = object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = 90_000_000L
            override fun getSeekPoints(timeUs: Long) = SeekMap.SeekPoints(SeekPoint.START)
        }
        for (original in listOf(indexed, SeekMap.Unseekable(C.TIME_UNSET))) {
            val delegate = Delegate(original)
            val wrapper = UnindexedMatroska(delegate) { error("unexpected file access") }
            wrapper.init(output)
            assertSame(original, timeline)
            wrapper.seek(50, 60_000_000L)
            assertEquals(50L, delegate.position)
        }
    }

    @Test fun validationFailureKeepsTheOriginalUnseekableTimeline() {
        val original = SeekMap.Unseekable(60_000_000L)
        val wrapper = UnindexedMatroska(Delegate(original)) { null }
        wrapper.init(output)
        assertSame(original, timeline)
    }

    @Test fun onlyTheLoaderRefinesTheOffsetAndOnlyTheLastSeekIsPerformed() {
        val delegate = Delegate(SeekMap.Unseekable(90_000_000L))
        var refined = 0
        val wrapper = UnindexedMatroska(delegate) {
            object : ClusterLocator {
                override fun known(timeUs: Long) = ClusterPoint(300, 0)
                override fun floor(timeUs: Long): ClusterPoint {
                    refined++
                    assertEquals(40_000_000L, timeUs)
                    return ClusterPoint(6_050, 39_500_000L)
                }
            }
        }
        wrapper.init(output)
        assertTrue(timeline.isSeekable)
        assertEquals(90_000_000L, timeline.durationUs)
        assertEquals(300L, timeline.getSeekPoints(45_000_000L).first.position)
        wrapper.seek(300, 19_000_000L)
        wrapper.seek(300, 45_000_000L)
        assertEquals(0, refined)
        val holder = PositionHolder()
        assertEquals(Extractor.RESULT_SEEK, wrapper.read(input(300), holder))
        assertEquals(6_050L, holder.position)
        assertEquals(6_050L, delegate.position)
        assertEquals(45_000_000L, delegate.sought)
        assertEquals(Extractor.RESULT_CONTINUE, wrapper.read(input(holder.position), holder))
        assertEquals(1, refined)
        assertEquals(1, delegate.reads)
    }
}
