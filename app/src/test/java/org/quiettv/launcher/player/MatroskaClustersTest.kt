package org.quiettv.launcher.player

import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import java.nio.file.StandardOpenOption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Only synthetic EBML headers. A sparse test double avoids a multi-gigabyte file on disk. */
class MatroskaClustersTest {
    @get:Rule val folder = TemporaryFolder()

    private fun number(value: Long, width: Int) = ByteArray(width) { i ->
        (value ushr (8 * (width - 1 - i))).toByte()
    }

    private fun header(id: Int, size: Long, width: Int = 1): ByteArray {
        val n = 4 - Integer.numberOfLeadingZeros(id) / 8
        return number(id.toLong(), n) + number(size or (1L shl (7 * width)), width)
    }

    private fun field(id: Int, body: ByteArray) = header(id, body.size.toLong()) + body
    private val ebml = field(0x1A45DFA3, field(0x4282, "matroska".toByteArray()))
    private val info = field(0x1549A966, byteArrayOf())
    private val tags = field(0x1254C367, byteArrayOf())
    private val block = byteArrayOf(0x81.toByte(), 0, 0, 0, 1)
    private fun prefix(bodySize: Long) = ebml + header(0x18538067, bodySize, 8)
    private fun file(body: ByteArray) = prefix(body.size.toLong()) + body

    private fun cluster(ticks: Long, grouped: Boolean = false): ByteArray {
        val data = if (grouped) field(0xA0, field(0xA1, block)) else field(0xA3, block)
        return field(0x1F43B675, field(0xE7, number(ticks, 8)) + data)
    }

    @Test fun followsElementSizesAndKeepsChannelPositionAndKnownPoints() {
        val items = (0..7).map { cluster(it * 1000L) }
        val bytes = file(info + items.reduce { a, b -> a + b } + tags)
        val local = folder.newFile()
        local.writeBytes(bytes)
        val base = prefix(0).size + info.size
        fun point(i: Int) = ClusterPoint(base + i * items.first().size.toLong(), i * 1_000_000L)
        FileChannel.open(local.toPath(), StandardOpenOption.READ).use { channel ->
            channel.position(9)
            val index = requireNotNull(MatroskaClusters.open(channel, 8_000_000))
            assertEquals(point(1), index.known(6_500_000))
            assertEquals(point(3), index.floor(channel, 3_999_999))
            assertEquals(point(3), index.known(3_500_000))
            assertEquals(point(4), index.floor(channel, 4_000_000))
            assertEquals(point(0), index.floor(channel, -1))
            assertEquals(point(7), index.floor(channel, Long.MAX_VALUE))
            assertEquals(9L, channel.position())
        }
    }

    @Test fun respectsNonDefaultScaleVoidElementsAndBlockGroups() {
        val custom = field(0x1549A966, field(0x2AD7B1, number(1_500_000, 4)))
        val gap = field(0xEC, ByteArray(17))
        val data = file(custom + gap + cluster(0) + gap + cluster(2, true) + cluster(4) + tags)
        val channel = Sparse(data)
        val map = requireNotNull(MatroskaClusters.open(channel, 9000L))
        assertEquals(3000L, map.floor(channel, 5999L).timeUs)
        assertEquals(6000L, map.floor(channel, 6000L).timeUs)
    }

    @Test fun requiresTwoRealMonotoneClustersAndFiniteSizes() {
        val truncated = file(info + cluster(0) + cluster(1)).dropLast(1).toByteArray()
        val timestampOnly = field(0x1F43B675, field(0xE7, byteArrayOf(1)))
        val zeroScale = field(0x1549A966, field(0x2AD7B1, byteArrayOf(0)))
        val invalid = listOf(
            byteArrayOf(), truncated, file(info + cluster(0)), file(info + cluster(0) + timestampOnly),
            file(info + cluster(2) + cluster(1)), file(info + cluster(0) + cluster(0)),
            file(info + cluster(0) + cluster(-1)), file(info + cluster(0) + cluster(Long.MAX_VALUE)),
            file(zeroScale + cluster(0) + cluster(1)),
            ebml + header(0x18538067, 127) + info + cluster(0) + cluster(1),
            file(info + header(0x1F43B675, (1L shl 56) - 2, 8) + cluster(0) + cluster(1)),
            file(info + field(0xEC, cluster(0) + cluster(1)) + tags),
        )
        invalid.forEach { assertNull(MatroskaClusters.open(Sparse(it), 9000L)) }
        assertNull(MatroskaClusters.open(Sparse(file(info + cluster(0) + cluster(1))), -1))
    }

    @Test fun searchesUsingLongPositionsAndRejectsAnIsolatedSignatureInFrameData() {
        val step = 256L * 1024 * 1024
        val count = 24
        val prefix = prefix(info.size + step * count + tags.size) + info
        val start = prefix.size.toLong()
        val channel = Sparse(start + step * count + tags.size)
        channel.add(0, prefix)
        repeat(count) { i ->
            val stamp = field(0xE7, number(i * 1000L, 8))
            val blockSize = step - 12 - stamp.size - 9
            val h = header(0x1F43B675, step - 12, 8) + stamp + header(0xA3, blockSize, 8) + block
            channel.add(start + i * step, h)
        }
        channel.add(start + count * step, tags)
        val expected = start + 18 * step
        // Two syntactically valid nested clusters, followed by arbitrary frame data.
        channel.add(expected - 8192, cluster(17_997) + cluster(17_998))
        val map = requireNotNull(MatroskaClusters.open(channel, count * 1_000_000L))
        assertEquals(ClusterPoint(expected, 18_000_000), map.floor(channel, 18_000_000))
        assertTrue(expected > 0xffff_ffffL)
        assertTrue(channel.bytes < 1_048_576)
        val reads = channel.calls
        assertEquals(expected, map.known(18_100_000).position)
        assertEquals(reads, channel.calls)
    }

    @Test fun corruptionAndScanBudgetFallBackToAConfirmedPoint() {
        val length = 8_000_000_000L
        val channel = Sparse(length)
        channel.add(0, prefix(length - prefix(0).size) + info + cluster(0) + cluster(1000))
        val map = requireNotNull(MatroskaClusters.open(channel, 10_000_000L))
        val before = channel.calls
        val earlier = map.known(8_000_000)
        assertEquals(earlier, map.floor(channel, 8_000_000))
        assertTrue(channel.calls - before <= 320)
        assertTrue(channel.bytes < 8_500_000)
    }

    @Test fun supportsShortReadsButRefusesMissingBytes() {
        val bytes = file(info + cluster(0) + cluster(1000))
        assertNotNull(MatroskaClusters.open(Sparse(bytes).apply { maxRead = 7 }, 2_000_000))
        assertNull(MatroskaClusters.open(Sparse(bytes).apply { maxRead = 0 }, 2_000_000))
    }

    private class Sparse(private val length: Long) : FileChannel() {
        constructor(data: ByteArray) : this(data.size.toLong()) { add(0, data) }

        private val data = mutableMapOf<Long, ByteArray>()
        var bytes = 0
        var calls = 0
        var maxRead = Int.MAX_VALUE
        fun add(at: Long, content: ByteArray) { data[at] = content }

        override fun read(dst: ByteBuffer, position: Long): Int {
            calls++
            if (position >= length) return -1
            val count = minOf(dst.remaining().toLong(), length - position, maxRead.toLong()).toInt()
            val out = ByteArray(count)
            data.forEach { (start, content) ->
                val from = maxOf(start, position)
                val to = minOf(position + count, start + content.size)
                if (to > from) content.copyInto(out, (from - position).toInt(), (from - start).toInt(), (to - start).toInt())
            }
            dst.put(out)
            bytes += count
            return count
        }

        override fun size() = length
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
