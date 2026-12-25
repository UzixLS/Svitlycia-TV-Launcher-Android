package org.quiettv.launcher.thumbnails

import java.io.EOFException
import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.home.Item
import org.quiettv.launcher.home.Program
import org.quiettv.launcher.smb.SmbReadAllowance
import org.quiettv.launcher.smb.SmbReader

class ThumbnailLimitsTest {
    @Test fun samplesBeforeDecodingAndPreservesAspect() {
        assertNull(thumbnailSample(0, 40))
        assertNull(thumbnailSample(Int.MAX_VALUE, Int.MAX_VALUE))
        assertNull(thumbnailSample(28000, 22000))
        assertEquals(1, thumbnailSample(240, 360))
        assertEquals(8, thumbnailSample(5760, 3840))
        assertEquals(320 to 480, imageFrame(2000, 3000))
        assertEquals(480 to 270, imageFrame(1920, 1080))
        assertEquals(4 to 7, imageFrame(4, 7))
        assertEquals(1 to 480, imageFrame(1, 12000))
    }

    @Test fun smbProbesNeverRequestAnEntireVideo() {
        for (size in listOf(0L, 1L, 384L, 80_123L, 3_000_000L, Long.MAX_VALUE)) {
            val cap = previewBudget(size)
            if (size == 0L) assertEquals(0L, cap) else assertTrue(cap < size)
            assertTrue(cap in 0L..MAX_PROBE)
        }
        val count = SmbReadAllowance(140L)
        assertEquals(35, count.request(35))
        assertEquals(105, count.request(512_000))
        assertThrows(EOFException::class.java) { count.request(1) }
    }

    @Test fun readAheadAndBackwardSeeksShareOneBudget() {
        val size = 10L * 1024 * 1024
        val budget = SmbReadAllowance(previewBudget(size))
        var bytes = 0L
        SmbReader(size, {}) { _, _, _, count ->
            budget.request(count).also { bytes += it }
        }.use { file ->
            val memory = ByteArray(4096)
            runCatching {
                for (i in 0..40) {
                    file.readAt(if (i % 2 == 0) 0 else size / 2, memory, 0, memory.size)
                }
            }
        }
        assertEquals(MAX_PROBE, bytes)
    }

    @Test fun absentImagesUseNoCacheKeyAndVariantsCannotLeakAcrossCards() {
        val file = Entry("folder", "folder", Kind.FOLDER)
        assertNull(requestKey(Item("volume", file, emptyList(), emptyList()), true))
        val card = ChannelCard("card", "example", "org.example.app")
        fun key(c: ChannelCard, poster: Boolean = true) = requestKey(Program("private", c, null), poster)
        assertNull(key(card))
        val a = card.copy(thumbnailUri = "https://cdn.example.org/thumb", posterArtUri = "https://cdn.example.org/cover")
        assertNotNull(key(a))
        assertNotEquals(key(a), key(a, false))
        assertNotEquals(key(a), key(a.copy(posterArtUri = "https://cdn.example.org/new")))
        assertNotEquals(key(a), key(a.copy(sourcePackage = "org.example.new")))
        assertFalse(key(a).toString().contains("https"))
    }
}
