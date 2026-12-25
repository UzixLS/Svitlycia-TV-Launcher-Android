package org.quiettv.launcher.player

import java.nio.ByteBuffer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClassicMovTest {
    @Test fun droppedVisualEntryCanBeDistinguishedFromAudioOnlyMp4() {
        val box = java.nio.ByteBuffer.allocate(102)
        box.putInt(0, 102).putInt(4, 0x73747364).putInt(12, 1)
        box.putInt(16, 86).putInt(20, 0x61763031).putShort(48, 7680).putShort(50, 4320)
        org.junit.Assert.assertTrue(MovBoxes.videoDescription(box.array(), 102))
        org.junit.Assert.assertFalse(MovBoxes.videoDescription(box.array(), 101))
        org.junit.Assert.assertFalse(MovBoxes.videoDescription(box.putInt(20, 0x6d703461).array(), 102))
        org.junit.Assert.assertFalse(MovBoxes.videoDescription(box.putInt(20, 0x61763031).putInt(48, 0).array(), 102))
    }

    private fun box(id: String, data: ByteArray): ByteArray =
        ByteBuffer.allocate(data.size + 8).putInt(data.size + 8).put(id.toByteArray()).put(data).array()

    private fun movie(version: Int = 1, entry: String = "mp4a", child: String = "wave"): ByteArray {
        val audio = ByteArray(44).also { it[9] = version.toByte() }
        val nested = box("esds", ByteArray(22))
        val desc = box(entry, audio + box(child, box("frma", "mp4a".toByteArray()) + nested))
        val stsd = box("stsd", ByteBuffer.allocate(8).putInt(0).putInt(1).array() + desc)
        return listOf("stbl", "minf", "mdia", "trak", "moov").fold(stsd) { childBox, type ->
            box(type, childBox)
        }
    }

    @Test fun classicAudioRequiresARealSampleDescription() {
        assertTrue(MovBoxes.quickTimeAudio(movie()))
        assertFalse(MovBoxes.quickTimeAudio(movie(version = 0)))
        assertFalse(MovBoxes.quickTimeAudio(movie(entry = "enca")))
        assertFalse(MovBoxes.quickTimeAudio(movie(child = "free")))
        assertFalse(MovBoxes.quickTimeAudio(box("mdat", movie())))
    }

    @Test fun ignoreMalformedAndTruncatedBoxes() {
        val original = movie()
        for (i in original.indices) assertFalse(MovBoxes.quickTimeAudio(original.copyOf(i)))
        for (size in listOf(0, 1, 7, -1, Int.MAX_VALUE)) {
            val malformed = original.copyOf()
            ByteBuffer.wrap(malformed).putInt(8, size)
            assertFalse(MovBoxes.quickTimeAudio(malformed))
        }
    }
}
