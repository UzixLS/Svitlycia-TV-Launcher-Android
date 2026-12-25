package org.quiettv.launcher.thumbnails

import java.io.ByteArrayInputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelImageBytesTest {
    private val header = "RIFF....WEBP".toByteArray()

    @Test fun earlyCancellationOversizeAndBadMimeSkipReading() {
        val input = header.inputStream()
        assertNull(ChannelImageBytes.read(input, ChannelImageBytes.LIMIT + 1L) { true })
        assertNull(ChannelImageBytes.read(input, -1) { false })
        assertTrue(header.size == input.available())
        assertFalse(ChannelImageBytes.accepts("text/html"))
        assertFalse(ChannelImageBytes.accepts("image/svg+xml"))
        assertTrue(ChannelImageBytes.accepts("Image/WEBP; charset=binary"))
        assertTrue(ChannelImageBytes.accepts(null))
    }

    @Test fun checkSignatureEvenWhenContentLengthIsUnknown() {
        val bytes = header + ByteArray(103)
        val slow = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(3, len))
        }
        assertArrayEquals(bytes, ChannelImageBytes.read(slow, -1) { true })
        assertArrayEquals(bytes, ChannelImageBytes.read(bytes.inputStream(), bytes.size.toLong()) { true })
        assertNull(ChannelImageBytes.read("<html>error</html>".byteInputStream(), -1) { true })
        assertNull(ChannelImageBytes.read(header.copyOf(8).inputStream(), -1) { true })
        assertNull(ChannelImageBytes.read(header.inputStream(), 16) { true })
        assertNull(ChannelImageBytes.read(bytes.inputStream(), 12) { true })
    }

    @Test fun rejectStreamingOverrunAndReactToCancellationBetweenChunks() {
        val huge = header.copyOf(ChannelImageBytes.LIMIT + 1)
        assertNull(ChannelImageBytes.read(huge.inputStream(), -1) { true })
        val input = huge.inputStream()
        var steps = 0
        assertNull(ChannelImageBytes.read(input, -1) { ++steps < 3 })
        assertTrue(input.available() > 0)
    }
}
