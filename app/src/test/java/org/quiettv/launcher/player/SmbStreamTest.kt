package org.quiettv.launcher.player

import java.io.EOFException
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.quiettv.launcher.smb.SmbFile

class SmbStreamTest {
    /** Virtual byte numbers, no network or multi-gigabyte allocation. */
    private class Remote(override val size: Long, val page: Int = 8192) : SmbFile {
        var closed = false
        var calls = 0

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            check(!closed && position in 0 until size)
            calls++
            val n = minOf(length, page, (size - position).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            if (n == 0) return -1
            repeat(n) { buffer[offset + it] = (position + it).toByte() }
            return n
        }

        override fun close() { closed = true }
    }

    @Test fun boundedRequestsAndShortReadsEndAtTheRequestedPosition() {
        val file = Remote(5_000_000_000L, page = 2)
        val start = 4_294_967_296L
        val cursor = SmbStream(file, start, 3)
        val out = ByteArray(9)
        assertEquals(2, cursor.read(out, 1, 7))
        assertEquals(1, cursor.available())
        assertEquals(1, cursor.read(out, 3, 5))
        assertEquals(-1, cursor.read(out))
        assertEquals(0, cursor.read(out, 0, 0))
        assertArrayEquals(byteArrayOf(0, 0, 1, 2, 0, 0, 0, 0, 0), out)
        assertEquals(2, file.calls)
    }

    @Test fun independentPhotoCursorsCanRewindWithoutClosingTheSharedFile() {
        val file = Remote(5_000_000_000L)
        val image = SmbStream(file)
        assertEquals(Int.MAX_VALUE, image.available())
        assertEquals(0L, image.skip(-1))
        assertEquals(255L, image.skip(255))
        image.mark(64)
        assertEquals(255, image.read())
        SmbStream(file).use { assertEquals(0, it.read()) }
        assertFalse(file.closed)
        image.reset()
        assertEquals(255, image.read())
        assertEquals(file.size - 256, image.skip(Long.MAX_VALUE))
        assertEquals(-1, image.read())
        file.close()
        assertTrue(file.closed)
    }

    @Test fun endOfResourceIsValidButPrematureEofFails() {
        val file = Remote(123)
        assertEquals(-1, SmbStream(file, 123).read())
        assertEquals(0, file.calls)
        assertEquals(1L, SmbStream(file, 122, Long.MAX_VALUE).remaining)
        assertThrows(IllegalArgumentException::class.java) { SmbStream(file, 124) }
        assertThrows(EOFException::class.java) { SmbStream(Remote(10, page = 0)).read() }
    }

    @Test fun indexReadsWorkWithSlicedAndDirectBuffersAndNeverMoveTheMovieCursor() {
        val file = Remote(6_000_000_000L)
        val movie = SmbStream(file)
        val index = SmbIndexInput(file)
        val data = ByteArray(15)
        val slice = ByteBuffer.wrap(data, 4, 7).slice().apply { position(2) }
        assertEquals(5, index.read(slice, 4_294_967_297L))
        assertEquals(7, slice.position())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), data.copyOfRange(6, 11))
        val direct = ByteBuffer.allocateDirect(3)
        assertEquals(3, index.read(direct, 9L))
        assertEquals(9, direct.get(0).toInt())
        assertEquals(11, direct.get(2).toInt())
        assertEquals(0, index.read(direct, 9L))
        assertEquals(-1, index.read(ByteBuffer.allocate(1), file.size))
        assertEquals(0, movie.read())
    }

    @Test fun anIndexCannotIssueUnboundedTinyQueries() {
        val file = Remote(1024)
        val index = SmbIndexInput(file)
        val out = ByteBuffer.allocate(1)
        repeat(1024) {
            out.clear()
            assertEquals(1, index.read(out, 0L))
        }
        out.clear()
        assertThrows(EOFException::class.java) { index.read(out, 0L) }
        assertEquals(1024, file.calls)
    }
}
