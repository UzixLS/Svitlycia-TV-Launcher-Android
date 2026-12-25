package org.quiettv.launcher.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Synthetic RIFF metadata only, without media samples or Android framework dependencies. */
class AviAudioHeaderTest {
    private fun little(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)

    private fun chunk(type: String, data: ByteArray): ByteArray =
        type.toByteArray() + little(4).putInt(data.size).array() + data + ByteArray(data.size and 1)

    private fun wave(tag: Int = 0x50, layer: Int = 2, extraSize: Int = 22): ByteArray =
        little(40).apply {
            putShort(tag.toShort())
            putShort(2)
            putInt(48000)
            putInt(32000)
            putShort(1)
            putShort(0)
            putShort(extraSize.toShort())
            putShort(layer.toShort())
            putInt(256000)
        }.array()

    private fun stream(kind: String = "auds", format: ByteArray = wave()): ByteArray =
        chunk(
            "LIST",
            "strl".toByteArray() + chunk("strh", kind.toByteArray() + ByteArray(52)) +
                chunk("strf", format),
        )

    @Test fun remapsOnlyKnownLowercaseAvcCompressionInCompleteVideoHeaders() {
        fun picture(tag: String) = little(40).apply {
            putInt(40)
            position(16)
            put(tag.toByteArray())
        }.array()
        for (lower in listOf("h264", "x264")) {
            val video = stream("vids", picture(lower))
            val expected = stream("vids", picture("H264"))
            assertTrue(AviAudioHeader.adapt(video, 0, video.size).isEmpty())
            assertArrayEquals(expected, video)
        }
        val untouched = listOf(
            stream("vids", picture("XVID")), stream("auds", picture("h264")),
            stream("vids", picture("h264").copyOf(39)),
            stream("vids", picture("h264")) + byteArrayOf(1, 2),
        )
        for (item in untouched) {
            val input = item.copyOf()
            AviAudioHeader.adapt(input, 0, input.size)
            assertArrayEquals(item, input)
        }
    }

    @Test fun requestsMultipartInspectionOnlyForACompleteStreamIndexHeader() {
        var requests = 0
        fun scan(bytes: ByteArray) {
            AviAudioHeader.adapt(bytes, 0, bytes.size) { requests++ }
        }
        val table = chunk("indx", ByteArray(40))
        val prefix = "strl".toByteArray() + chunk("strh", "vids".toByteArray() + ByteArray(52))
        val valid = chunk("LIST", prefix + table)
        scan(table)
        scan(chunk("LIST", prefix + chunk("JUNK", table)))
        scan(chunk("LIST", prefix + chunk("indx", ByteArray(39))))
        scan(valid + ByteArray(3))
        assertEquals(0, requests)
        scan(valid + valid)
        assertEquals(1, requests)
    }

    @Test fun changesOnlyLayerTwoTagInsideTheRequestedBody() {
        val pre = ByteArray(7) { 0x50 }
        val post = stream()
        val body = stream()
        val bytes = pre + body + post
        assertEquals(setOf(0), AviAudioHeader.adapt(bytes, pre.size, body.size))
        assertArrayEquals(pre + stream(format = wave(0x55)) + post, bytes)
    }

    @Test fun tracksAreNumberedAcrossUnsupportedStreamsAndDuplicateAudioTracks() {
        val prefix = chunk("avih", ByteArray(56)) + stream("vids") + stream("txts")
        val unrelated = stream(format = wave(0x55))
        val data = prefix + stream() + unrelated + stream()
        assertEquals(setOf(2, 4), AviAudioHeader.adapt(data, 0, data.size))
        assertArrayEquals(prefix + unrelated + unrelated + unrelated, data)
    }

    @Test fun ignoresNonAudioNonLayerTwoAndPayloadMarkers() {
        val data = stream("vids") + stream("txts") + stream(format = wave(0x55)) +
            stream(format = wave(0x01)) + stream(format = wave(layer = 1)) +
            stream(format = wave(layer = 4)) + chunk("JUNK", stream()) +
            chunk("LIST", "movi".toByteArray() + stream())
        unchanged(data)
    }

    @Test fun requiresConsistentWaveFormatExtension() {
        unchanged(stream(format = wave().copyOf(18)))
        unchanged(stream(format = wave(extraSize = 0)))
        unchanged(stream(format = wave(extraSize = 23)))
        unchanged(stream(format = wave(extraSize = 0xffff)))
        unchanged(stream(format = wave().copyOf(39)))
    }

    @Test fun malformedChunkSizesNeverLeavePartialEdits() {
        val valid = stream()
        for (size in listOf(-1, Int.MAX_VALUE)) {
            val malformed = "LIST".toByteArray() + little(4).putInt(size).array()
            unchanged(valid + malformed)
            unchanged(valid + chunk("LIST", "strl".toByteArray() + malformed))
        }
        for (length in 0 until valid.size) unchanged(valid.copyOf(length))
        unchanged(valid + byteArrayOf(1, 2, 3))
    }

    @Test fun ignoresOutOfBoundsSlices() {
        val bytes = stream()
        val original = bytes.copyOf()
        assertTrue(AviAudioHeader.adapt(bytes, -1, bytes.size).isEmpty())
        assertTrue(AviAudioHeader.adapt(bytes, 0, Int.MAX_VALUE).isEmpty())
        assertTrue(AviAudioHeader.adapt(bytes, 3, -1).isEmpty())
        assertTrue(AviAudioHeader.adapt(bytes, Int.MAX_VALUE, 1).isEmpty())
        assertArrayEquals(original, bytes)
    }

    @Test fun oddStreamNamesConsumeTheRiffPadWithoutChangingFileOffsets() {
        val label = "Трек1"
        val bytes = label.toByteArray(charset("windows-1251"))
        val prefix = "strl".toByteArray() + chunk("strh","auds".toByteArray()) + chunk("strf",wave(0x2000))
        val data = chunk("LIST", prefix + chunk("strn",bytes) + chunk("JUNK",ByteArray(12)))
        val expected = chunk("LIST", prefix + chunk("strn",bytes+0.toByte()) + chunk("JUNK",ByteArray(12)))
        val labels = mutableMapOf<Int,String>()
        assertTrue(AviAudioHeader.adapt(data,0,data.size,labels).isEmpty())
        assertEquals(label,labels[0])
        assertArrayEquals(expected,data)
    }

    @Test fun malformedNameDoesNotCommitPartialPaddingEdits() {
        val data = chunk("LIST","strl".toByteArray() + chunk("strn","abc".toByteArray()) + byteArrayOf(1,2))
        unchanged(data)
    }

    private fun unchanged(bytes: ByteArray) {
        val original = bytes.copyOf()
        assertTrue(AviAudioHeader.adapt(bytes, 0, bytes.size).isEmpty())
        assertArrayEquals(original, bytes)
    }
}
