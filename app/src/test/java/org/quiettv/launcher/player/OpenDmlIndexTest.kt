package org.quiettv.launcher.player

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenDmlIndexTest {
    @Test fun combinesAvixIndexesWithUnsignedDeltasAndLongBaseOffsets() {
        val file = Fixture()
        val tracks = requireNotNull(file.parse())
        assertEquals(2, tracks.size)
        val video = tracks[0]
        val audio = tracks[1]
        assertEquals(0, video.id)
        assertTrue(video.video)
        assertArrayEquals(file.video, video.offsets)
        assertArrayEquals(intArrayOf(3, -4, 4), video.sizes)
        assertTrue(video.offsets[1] - video.offsets[0] > Int.MAX_VALUE)
        assertTrue(video.offsets[2] > 0xffff_ffffL)
        assertEquals(1001L, video.scale)
        assertEquals(30_000L, video.rate)
        assertEquals(3L, video.length)
        assertEquals(1, audio.id)
        assertFalse(audio.video)
        assertArrayEquals(file.audio, audio.offsets)
        assertArrayEquals(intArrayOf(4, 4, 4), audio.sizes)
        assertEquals(2, audio.sampleSize)
        assertEquals(7L, audio.start)
        assertEquals(6L, audio.length)
        assertTrue(file.disk.readBytes < 4096)
    }

    @Test fun allowsDroppedVideoFramesWithoutLosingTheirTimeSlot() {
        val file = Fixture(drop = true)
        val track = requireNotNull(file.parse()).first()
        assertArrayEquals(intArrayOf(3, 0, 4), track.sizes)
        assertArrayEquals(file.video, track.offsets)
    }

    @Test fun allowsOnlyOneCompleteTrailingJunkWithCorrectPadding() {
        assertNotNull(Fixture(junk = 1782).parse())
        assertNotNull(Fixture(junk = 9).parse())
        val short = Fixture(junk = 1782)
        short.disk.total--
        assertNull(short.parse())
        val garbage = Fixture(junk = 1782)
        garbage.disk.total++
        assertNull(garbage.parse())
        val wrongType = Fixture(junk = 1782)
        wrongType.disk.put(wrongType.end, "FAKE".toByteArray())
        assertNull(wrongType.parse())
    }

    @Test fun requiresActualAvixAndMediaInsideMovi() {
        val badForm = Fixture()
        badForm.disk.put(badForm.second + 8, "AVI ".toByteArray())
        assertNull(badForm.parse())
        val noAvix = Fixture()
        noAvix.disk.total = noAvix.second
        assertNull(noAvix.parse())
        val bogusList = Fixture()
        bogusList.disk.put(bogusList.second + 20, "fake".toByteArray())
        assertNull(bogusList.parse())
        val mismatched = Fixture()
        // Interior headers are checked just in time by OpenDmlPlayback.read.
        mismatched.disk.put(mismatched.video[0], "01wb".toByteArray())
        assertNull(mismatched.parse())
    }

    @Test fun rejectsUnsupportedIndexesBogusCountsOrUntrustedOffsets() {
        fun rejected(edit: Fixture.() -> Unit) = assertNull(Fixture().apply(edit).parse())
        rejected { disk.i32(ix + 8, 0x01010003) } // Two-field index.
        rejected { disk.i32(ix + 12, 1_400_001) }
        rejected { disk.i32(ix + 12, -1) }
        rejected { disk.i32(ix + 12, 3) } // Does not fit cb.
        rejected { disk.i32(ix + 4, 0x7fff_ffff) }
        rejected { disk.i64(ix + 20, Long.MAX_VALUE) }
        rejected { disk.i64(ix + 20, -1L) }
        rejected { disk.i32(ix + 40, 0) } // Overlaps first sample.
        rejected { disk.i32(ix + 36, 0x7fff_ffff) } // Crosses movi.
        rejected { disk.i32(ix + 48 + 36, 0) } // Empty audio.
        rejected { disk.put(ix + 16, "01wb".toByteArray()) }
        rejected { disk.put(ix, "ix01".toByteArray()) }
        rejected { disk.i64(ix + 96 + 20, ix + 8) } // Points into an index.
        rejected { header.putInt(64 + 12 + 64 + 8, 0x00010004) }
        rejected { header.putInt(64 + 12 + 8 + 24, 0) } // Zero sample rate.
    }

    @Test fun boundsChecksInputSliceAndToleratesLegitimateShortReads() {
        val file = Fixture()
        file.disk.maxRead = 3
        assertNotNull(file.parse())
        val data = file.header.array()
        assertNull(OpenDmlIndex.parse(data, -1, data.size, file.disk))
        assertNull(OpenDmlIndex.parse(data, 0, Int.MAX_VALUE, file.disk))
        assertNull(OpenDmlIndex.parse(data, 1, data.size, file.disk))
        file.disk.maxRead = 0
        assertNull(file.parse())
    }

    /**
     * Three sparse RIFF forms. Physical ix## chunks are all in the last movi.
     * Each first leaf spans the 2 GiB boundary. Each second leaf has dwOffset=0.
     */
    private class Fixture(private val drop: Boolean = false, junk: Int? = null) {
        val second = 2_147_482_244L
        private val third = 4_294_963_000L
        val video = longArrayOf(412L, second + 8192, third + 8192)
        val audio = LongArray(3) { video[it] + if (it == 1 && drop) 8 else 12 }
        val ix = video[2] + 24
        val end = ix + 48 * 2 + 40 * 2
        val disk = Sparse(end + if (junk == null) 0 else 8 + junk + (junk and 1))
        val header: ByteBuffer = le(376).apply {
            put("avih".toByteArray()).putInt(56).put(ByteArray(56))
            put(stream(0, false))
            put(stream(1, true))
        }

        init {
            fun segment(at: Long, until: Long, data: Long) {
                val form = if (at == 0L) "AVI " else "AVIX"
                disk.put(at, chunk("RIFF", until - at - 8) + form.toByteArray())
                val list = if (at == 0L) {
                    disk.put(12, chunk("LIST", 380) + "hdrl".toByteArray() + header.array())
                    400L
                } else at + 12
                disk.put(list, chunk("LIST", until - list - 8) + "movi".toByteArray())
                if (list + 12 < data) disk.put(list + 12, chunk("JUNK", data - list - 20))
            }
            segment(0, second, video[0])
            segment(second, third, video[1])
            segment(third, end, video[2])
            for (i in 0..2) {
                disk.put(video[i], chunk("00dc", if (i == 0) 3 else if (drop && i == 1) 0 else 4))
                disk.put(audio[i], chunk("01wb", 4))
                if (i != 2) disk.put(audio[i] + 12, chunk("JUNK", (if (i == 0) second else third) - audio[i] - 20))
            }
            disk.put(ix, leaf(0, video, false))
            disk.put(ix + 48, leaf(1, audio, false))
            disk.put(ix + 96, leaf(0, video, true))
            disk.put(ix + 136, leaf(1, audio, true))
            if (junk != null) disk.put(end, chunk("JUNK", junk.toLong()))
        }

        fun parse(): List<OpenDmlTrack>? {
            val slice = ByteArray(7) + header.array() + ByteArray(3)
            return OpenDmlIndex.parse(slice, 7, header.capacity(), disk)
        }

        private fun le(length: Int) = ByteBuffer.allocate(length).order(ByteOrder.LITTLE_ENDIAN)
        private fun chunk(id: String, size: Long) = le(8).put(id.toByteArray()).putInt(size.toInt()).array()

        private fun stream(id: Int, sound: Boolean): ByteArray {
            val h = le(56).apply {
                put((if (sound) "auds" else "vids").toByteArray())
                putInt(20, if (sound) 1 else 1001)
                putInt(24, if (sound) 48000 else 30_000)
                putInt(28, if (sound) 7 else 0)
                putInt(32, if (sound) 6 else 3)
                putInt(44, if (sound) 2 else 0)
            }
            // One reserved entry tests nEntriesInUse vs allocated capacity.
            val idx = le(72).apply {
                putInt(4).putInt(2).put((if (sound) "01wb" else "00dc").toByteArray())
                position(24)
                putLong(ix + id * 48).putInt(48).putInt(2)
                putLong(ix + 96 + id * 40).putInt(40).putInt(1)
            }
            return chunk("LIST", 148) + "strl".toByteArray() + chunk("strh", 56) + h.array() +
                chunk("indx", 72) + idx.array()
        }

        private fun leaf(id: Int, positions: LongArray, last: Boolean): ByteArray {
            val n = if (last) 1 else 2
            val base = if (last) positions[2] + 8 else if (id == 0) positions[0] + 8 else 4L
            return le(32 + 8 * n).apply {
                put(chunk("ix0$id", 24L + n * 8))
                putInt(0x01000002).putInt(n)
                put((if (id == 0) "00dc" else "01wb").toByteArray())
                putLong(base).putInt(0)
                repeat(n) { i ->
                    val slot = if (last) 2 else i
                    putInt((positions[slot] + 8 - base).toInt())
                    putInt(when {
                        id == 0 && slot == 0 -> 3
                        id == 0 && slot == 1 -> Int.MIN_VALUE or if (drop) 0 else 4
                        else -> 4
                    })
                }
            }.array()
        }
    }

    /** In-memory, positional, read-only view. Unwritten ranges are sparse holes. */
    private class Sparse(var total: Long) : FileChannel() {
        private val data = mutableMapOf<Long, ByteArray>()
        var readBytes = 0
        var maxRead = Int.MAX_VALUE
        fun put(at: Long, bytes: ByteArray) { data[at] = bytes }
        fun i32(at: Long, value: Int) = put(at, ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array())
        fun i64(at: Long, value: Long) = put(at, ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(value).array())

        override fun read(dst: ByteBuffer, position: Long): Int {
            if (position >= total) return -1
            val count = minOf(dst.remaining().toLong(), total - position, maxRead.toLong()).toInt()
            val out = ByteArray(count)
            data.forEach { (start, content) ->
                val from = maxOf(start, position)
                val to = minOf(position + count, start + content.size)
                if (to > from) content.copyInto(out, (from - position).toInt(), (from - start).toInt(), (to - start).toInt())
            }
            dst.put(out)
            readBytes += count
            return count
        }

        override fun size() = total
        override fun implCloseChannel() = Unit
        override fun position(): Long = error("No shared cursor")
        override fun position(newPosition: Long): FileChannel = error("No shared cursor")
        override fun read(dst: ByteBuffer): Int = error("Positional reads only")
        override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int): Long = error("No scatter reads")
        override fun write(src: ByteBuffer): Int = error("Read only")
        override fun write(src: ByteBuffer, position: Long): Int = error("Read only")
        override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long = error("Read only")
        override fun truncate(size: Long): FileChannel = error("Read only")
        override fun transferFrom(src: ReadableByteChannel, position: Long, count: Long): Long = error("Read only")
        override fun transferTo(position: Long, count: Long, target: WritableByteChannel): Long = error("No copying")
        override fun force(metaData: Boolean): Unit = error("Read only")
        override fun map(mode: FileChannel.MapMode, position: Long, size: Long): MappedByteBuffer = error("No mapping")
        override fun lock(position: Long, size: Long, shared: Boolean): FileLock = error("No locks")
        override fun tryLock(position: Long, size: Long, shared: Boolean): FileLock = error("No locks")
    }
}
