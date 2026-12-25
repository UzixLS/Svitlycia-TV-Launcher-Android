package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** Synthetic EBML and 704x396 codec headers. No real picture data. */
@androidx.annotation.OptIn(UnstableApi::class)
class VfwAvcTest {
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun element(id: String, data: ByteArray): ByteArray {
        val count = if (data.size < 0x3fff) {
            byteArrayOf((0x40 or (data.size ushr 8)).toByte(), data.size.toByte())
        } else {
            byteArrayOf((0x20 or (data.size ushr 16)).toByte(), (data.size ushr 8).toByte(), data.size.toByte())
        }
        return hex(id) + count + data
    }

    private fun sample(
        code: String = "H264", number: Int = 1, compressed: Boolean = false,
        pps: String = "68ce3c80", frame: String = "658884",
        payload: ByteArray? = null, extra: ByteArray = byteArrayOf(),
        group: Boolean = false, flags: Int = 0x80, previous: ByteArray = byteArrayOf(),
        biSize: Int = 40, planes: Int = 1, metadata: ByteArray = byteArrayOf(),
    ): ByteArray {
        val privateData = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(biSize)
            putInt(704)
            putInt(396)
            putShort(planes.toShort())
            putShort(24)
            put(code.toByteArray())
        }.array()
        val track = element("d7", byteArrayOf(1)) + element("86", "V_MS/VFW/FOURCC".toByteArray()) +
            element("63a2", privateData + extra) + if (compressed) element("6d80", byteArrayOf()) else byteArrayOf()
        val block = byteArrayOf((number or 128).toByte(), 0, 0, flags.toByte()) +
            (payload ?: hex("000000016742001ef405819fda000001" + pps + "00000001" + frame))
        val item = if (group) element("a0", element("a1", block)) else element("a3", block)
        return element("1a45dfa3", byteArrayOf()) + element("18538067",
            element("1654ae6b", element("ae", track)) + metadata + element("1f43b675", previous + item))
    }

    private fun decode(
        bytes: ByteArray, track: Int = 1, width: Int = 704, height: Int = 396, divxOnly: Boolean = false,
    ): VfwAvc.Configuration? =
        try {
            VfwAvc.Header(bytes, bytes.size.toLong()).inspect(track, width, height, divxOnly)
        } catch (_: IllegalArgumentException) {
            null // Truncated EBML element crossing its declared parent.
        } catch (_: IndexOutOfBoundsException) {
            null // Truncated prefix inside an element.
        }

    @Test fun matchingVideoGetsAnnexBParameterSets() {
        val result = requireNotNull(decode(sample()))
        assertEquals("video/avc", result.mime)
        assertEquals(2, result.csd.size)
        assertArrayEquals(hex("000000016742001ef405819fda"), result.csd[0])
        assertArrayEquals(hex("0000000168ce3c80"), result.csd[1])
        assertNull(decode(sample(), divxOnly = true))
    }

    @Test fun rejectsMismatchesCompressedOrIncompleteStreams() {
        assertNull(decode(sample(number = 2)))
        assertNull(decode(sample(), track = 2))
        assertNull(decode(sample(code = "XVID")))
        assertNull(decode(sample(compressed = true)))
        assertNull(decode(sample(pps = "68")))
        assertNull(decode(sample(frame = "418888")))
        assertNull(decode(sample(), height = 400))
        assertNull(decode(sample(), width = 720))
        val good = sample()
        for (i in good.indices) assertNull(decode(good.copyOf(i)))
    }

    // Rectangular simple profile, 25 ticks/s, one coded I-VOP at tick 0.
    private val layer = hex("000001200084400668b0218ca31f")
    private val picture = hex("000001b610605fef")

    @Test fun mpeg4VfwRequiresMatchingTagAndReturnsTheLayerForSeeking() {
        val other = element("a3", hex("82000080") + picture)
        for (tag in listOf("XVID", "xvid", "DIVX", "DX50")) {
            val block = sample(code = tag, payload = layer + picture, previous = other)
            val result = requireNotNull(decode(block))
            assertEquals("video/x-qt-mpeg4", result.mime)
            assertArrayEquals(layer, result.csd.single())
            val separate = sample(code = tag, extra = layer, payload = picture, group = true, flags = 0)
            assertArrayEquals(layer, requireNotNull(decode(separate)).csd.single())
            assertEquals(tag == "DIVX", decode(block, divxOnly = true) != null)
        }
    }

    @Test fun advancedSimpleProfileWithSequenceAndUserHeaders() {
        // Version 5, VOL control parameters, 24000 ticks/s.
        val config = hex("000001b0f5000001b58913000001000000012008d48d0aee0516043194183f")
        val data = config + hex("000001b258766944000001b610001817fb")
        assertArrayEquals(config, requireNotNull(decode(sample("XVID", payload = data))).csd.single())
    }

    @Test fun wmv3UsesOnlyTheVerifiedFourByteSequenceHeader() {
        val sequence = hex("40018001")
        for ((size, extra) in listOf(40 to sequence, 44 to sequence, 46 to sequence + hex("1234"))) {
            val data = sample("WMV3", payload = byteArrayOf(1, 2), group = true, flags = 0,
                extra = extra, biSize = size)
            val result = requireNotNull(decode(data))
            assertEquals("video/x-qt-wmv3", result.mime)
            assertArrayEquals(sequence, result.csd.single())
            assertNull(decode(data, track = 2))
            assertNull(decode(data, divxOnly = true))
        }
        assertNotNull(decode(sample("WMV3", extra = hex("00018001")))) // Simple profile
        assertNull(decode(sample("WMV3", extra = sequence, planes = 0)))
        assertNull(decode(sample("WMV3", extra = sequence, number = 2)))
        assertNull(decode(sample("WMV3", extra = sequence, compressed = true)))
        assertNull(decode(sample("WMV3", extra = sequence, biSize = 42)))
        assertNull(decode(sample("WMV3", extra = sequence, payload = byteArrayOf())))
        for (invalid in listOf("400180", "4001800100", "80018001", "c0018001", "40018401", "40008001")) {
            assertNull(decode(sample("WMV3", extra = hex(invalid))))
        }
        assertNull(decode(sample("WVC1", extra = sequence)))
    }

    @Test fun skipsOnlyCompleteSegmentChildrenWithoutExceedingTheProbeBudget() {
        fun probe(data: ByteArray, expectedJump: Boolean): VfwAvc.Configuration? {
            var totalRead = 0
            val offsets = mutableListOf<Long>()
            val input = object : PositionedInput {
                override fun size() = data.size.toLong()
                override fun read(buffer: ByteBuffer, position: Long): Int {
                    offsets.add(position)
                    val count = minOf(buffer.remaining(), 8192, data.size - position.toInt())
                    if (count <= 0) return -1
                    buffer.put(data, position.toInt(), count)
                    totalRead += count
                    return count
                }
            }
            val header = requireNotNull(VfwAvc.readHeader(input))
            assertTrue(totalRead <= 256 * 1024 && offsets.size <= 64)
            assertEquals(expectedJump, offsets.any { it > 256 * 1024 })
            return header.inspect(1, 704, 396)
        }
        val attachment = element("1941a469", ByteArray(420_000))
        val movie = sample("XVID", payload = layer + picture, group = true, flags = 0, metadata = attachment)
        assertEquals("video/x-qt-mpeg4", probe(movie, true)?.mime)
        assertEquals("video/avc", probe(sample(metadata = attachment), true)?.mime)
        assertEquals("video/avc", probe(sample(metadata = element("ec", ByteArray(150_000))), false)?.mime)
        assertNull(probe(sample("XVID", payload = picture, metadata = attachment), true))
        assertNull(probe(sample("XVID", payload = layer + picture, number = 2, metadata = attachment), true))
    }

    @Test fun rejectsWrongTrackLacingAndUnverifiedMpeg4Headers() {
        val full = layer + picture
        val other = element("a3", hex("82000080") + full)
        assertNull(decode(sample("XVID", payload = picture, previous = other)))
        assertNull(decode(sample("XVID", payload = full, number = 2)))
        assertNull(decode(sample("XVID", payload = full, compressed = true)))
        assertNull(decode(sample("XVID", payload = full, flags = 0x82)))
        assertNull(decode(sample("H264", payload = full)))
        assertNull(decode(sample("DIV3", payload = full)))
        assertNull(decode(sample("XVID", payload = hex("000001200084400668b4218ca31f") + picture))) // 720px
        assertNull(decode(sample("XVID", payload = layer + hex("000001b610405fef")))) // not coded
        assertNull(decode(sample("XVID", payload = layer + hex("000001b650605fef")))) // P-VOP
        assertNull(decode(sample("XVID", payload = layer + hex("000001b600605fef")))) // missing marker
        assertNull(decode(sample("XVID", payload = layer + layer + picture)))
        assertNull(decode(sample("XVID", payload = picture, extra = full)))
        for (i in 0 until full.size - 1) assertNull(decode(sample("XVID", payload = full.copyOf(i))))
    }
}
