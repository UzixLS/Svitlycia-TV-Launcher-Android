package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.avi.AviExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.Mp4Extractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

@androidx.annotation.OptIn(UnstableApi::class)
class AviExtractorTest {
    private class Other : Extractor {
        override fun sniff(input: ExtractorInput) = false
        override fun init(output: ExtractorOutput) = Unit
        override fun read(input: ExtractorInput, seekPosition: PositionHolder) = Extractor.RESULT_END_OF_INPUT
        override fun seek(position: Long, timeUs: Long) = Unit
        override fun release() = Unit
    }

    @Suppress("DEPRECATION")
    @Test fun exactAviSignaturePrecedesLooseElementaryStreamDetectors() {
        val first = Other()
        val second = Other()
        val last = Other()
        val defaults = ExtractorsFactory { arrayOf(first, second, AviExtractor(), last) }
        val ordered = AviExtractorsFactory(defaults).createExtractors()
        assertEquals(4, ordered.size)
        assertSame(first, ordered[1])
        assertSame(second, ordered[2])
        assertSame(last, ordered[3])
        val detector = ordered.first()
        assertTrue(detector.sniff(header("RIFF", "AVI ")))
        assertFalse(detector.sniff(header("RIFF", "WAVE")))
        assertFalse(detector.sniff(header("RIFF", "AVIF")))
        assertFalse(detector.sniff(header("JUNK", "AVI ")))
    }

    @Test fun keepsFactoryWithoutAviIntact() {
        val other = Other()
        val defaults = ExtractorsFactory { arrayOf(other) }
        assertSame(other, AviExtractorsFactory(defaults).createExtractors().single())
    }

    @Suppress("DEPRECATION")
    @Test fun matroskaHeaderStillReachesTheOriginalMkvExtractor() {
        // EBML header with DocType "matroska", followed by an empty Segment.
        val bytes = byteArrayOf(0x1a, 0x45, 0xdf.toByte(), 0xa3.toByte(), 0x8b.toByte()) +
            byteArrayOf(0x42, 0x82.toByte(), 0x88.toByte()) + "matroska".toByteArray() +
            byteArrayOf(0x18, 0x53, 0x80.toByte(), 0x67, 0x80.toByte())
        verifyOrderingAndSniff(bytes, MatroskaExtractor(), Mp4Extractor())
    }

    @Suppress("DEPRECATION")
    @Test fun mp4HeaderStillReachesTheOriginalMp4Extractor() {
        // ISO BMFF ftyp box with compatible brands, followed by an empty mdat.
        val bytes = byteArrayOf(0, 0, 0, 24) + "ftypisom".toByteArray() +
            byteArrayOf(0, 0, 2, 0) + "isommp42".toByteArray() +
            byteArrayOf(0, 0, 0, 8) + "mdat".toByteArray()
        verifyOrderingAndSniff(bytes, Mp4Extractor(), MatroskaExtractor())
    }

    @Suppress("DEPRECATION")
    private fun verifyOrderingAndSniff(bytes: ByteArray, expected: Extractor, next: Extractor) {
        val defaults = ExtractorsFactory { arrayOf(expected, AviExtractor(), next) }
        val ordered = AviExtractorsFactory(defaults).createExtractors()
        assertEquals(3, ordered.size)
        assertSame(expected, ordered[1])
        assertSame(next, ordered[2])
        val input = input(bytes)
        assertFalse(ordered[0].sniff(input))
        input.resetPeekPosition()
        assertTrue(ordered[1].sniff(input))
    }

    private fun header(marker: String, kind: String): ExtractorInput =
        input(marker.toByteArray() + byteArrayOf(4, 0, 0, 0) + kind.toByteArray())

    private fun input(bytes: ByteArray): ExtractorInput {
        val stream = bytes.inputStream()
        return DefaultExtractorInput({ buffer, offset, length -> stream.read(buffer, offset, length) }, 0, bytes.size.toLong())
    }
}
