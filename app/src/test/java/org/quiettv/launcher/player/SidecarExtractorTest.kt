package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ForwardingTrackOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class SidecarExtractorTest {
    @Test fun positiveDelayStartsCompanionLaterAndNegativeDelaySkipsItsIntro() {
        assertEquals(0L, sidecarPosition(1_000_000L, 2_000_000L))
        assertEquals(8_000_000L, sidecarPosition(10_000_000L, 2_000_000L))
        assertEquals(12_000_000L, sidecarPosition(10_000_000L, -2_000_000L))
        assertEquals(10_000_000L, sidecarPosition(10_000_000L, 0L))
    }

    // Synthetic sync information, 48 kHz at 192 kb/s. No audio payload or media file.
    private val header get() = byteArrayOf(0x0b, 0x77, 0, 0, 0x14, 0x40, 0x40).copyOf(128)

    @Test fun rawAc3SeeksToFrameBoundariesAndUsesTheirActualTimestamps() {
        val map = requireNotNull(ac3SeekMap(header, 2_880_000L))
        assertTrue(map.isSeekable)
        assertEquals(120_000_000L, map.durationUs)
        val point = map.getSeekPoints(60_005_000L).first
        assertEquals(1_440_000L, point.position)
        assertEquals(60_000_000L, map.getTimeUsAtPosition(point.position))
        assertEquals(0L, point.position % 768L)
    }

    @Test fun delayedSourceSeeksInFileTimeAndEmitsSamplesInMovieTime() {
        var fileTime = -1L
        var sampleTime = -1L
        lateinit var movieMap: SeekMap
        val source = object : Extractor {
            private lateinit var track: TrackOutput
            override fun sniff(input: ExtractorInput) = true
            override fun init(output: ExtractorOutput) {
                track = output.track(0, 1)
                output.seekMap(requireNotNull(ac3SeekMap(header, 2_880_000L)))
            }
            override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
            override fun seek(position: Long, timeUs: Long) {
                fileTime = timeUs
                track.sampleMetadata(timeUs, 0, 0, 0, null)
            }
            override fun release() = Unit
        }
        val extractor = SidecarExtractor(source, 2_000_000L)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : ForwardingTrackOutput(DiscardingTrackOutput()) {
                override fun sampleMetadata(
                    timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
                ) {
                    sampleTime = timeUs
                }
            }
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) { movieMap = seekMap }
        })
        val point = movieMap.getSeekPoints(62_000_000L).first
        assertEquals(1_440_000L, point.position)
        assertEquals(62_000_000L, point.timeUs)
        extractor.seek(point.position, point.timeUs)
        assertEquals(60_000_000L, fileTime)
        assertEquals(62_000_000L, sampleTime)
        assertEquals(122_000_000L, movieMap.durationUs)
    }

    @Test fun correctsRoundingOverTwoHoursAt44100HzButNotAfterASeekToZero() {
        val frames = 2L * 3600 * 44_100 / 1536
        val truncated = frames * 34_829
        val expected = frames * 1536 * 1_000_000L / 44_100
        assertTrue(expected - truncated > 190_000)
        assertEquals(expected, rawAc3TimeUs(truncated, 44_100))
        assertEquals(0L, rawAc3TimeUs(0L, 44_100))
        assertEquals(5_120_000L, rawAc3TimeUs(147 * 34_829L, 44_100))
    }

    @Test fun exactFrameDurationsAndOtherExtractorsAreNotAdjusted() {
        for (rate in listOf(0, 32_000, 48_000)) {
            assertEquals(7_200_000_000L, rawAc3TimeUs(7_200_000_000L, rate))
        }
    }

    @Test fun noConstantRateGuessesForUnknownDataOrEnhancedAc3() {
        assertNull(ac3SeekMap(header, -1))
        assertNull(ac3SeekMap(header.copyOf(5), 1024))
        assertNull(ac3SeekMap(ByteArray(128), 1024))
        assertNull(ac3SeekMap(header.apply { this[5] = 0x80.toByte() }, 1024))
    }
}
