package org.quiettv.launcher.player

import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic EBML, sequence parameters for 704x396 and a slice marker. No picture data. */
@androidx.annotation.OptIn(UnstableApi::class)
class VfwAvcTest {
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private fun element(id: String, data: ByteArray) = hex(id) +
        byteArrayOf(0x40, data.size.toByte()) + data

    private fun sample(
        code: String = "H264", number: Int = 1, compressed: Boolean = false,
        pps: String = "68ce3c80", frame: String = "658884",
    ): ByteArray {
        val privateData = ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(40)
            putInt(704)
            putInt(396)
            putInt(0)
            put(code.toByteArray())
        }.array()
        val track = element("d7", byteArrayOf(1)) + element("86", "V_MS/VFW/FOURCC".toByteArray()) +
            element("63a2", privateData) + if (compressed) element("6d80", byteArrayOf()) else byteArrayOf()
        val block = byteArrayOf((number or 128).toByte(), 0, 0, 0x80.toByte()) +
            hex("000000016742001ef405819fda000001" + pps + "00000001" + frame)
        return element("1a45dfa3", byteArrayOf()) + element("18538067",
            element("1654ae6b", element("ae", track)) + element("1f43b675", element("a3", block)))
    }

    private fun decode(bytes: ByteArray, track: Int = 1, width: Int = 704, height: Int = 396): List<ByteArray>? =
        try {
            VfwAvc.Header(bytes, bytes.size.toLong()).inspect(track, width, height)
        } catch (_: IllegalArgumentException) {
            null // Truncated EBML element crossing its declared parent.
        } catch (_: IndexOutOfBoundsException) {
            null // Truncated prefix inside an element.
        }

    @Test fun matchingVideoGetsAnnexBParameterSets() {
        val result = requireNotNull(decode(sample()))
        assertEquals(2, result.size)
        assertArrayEquals(hex("000000016742001ef405819fda"), result[0])
        assertArrayEquals(hex("0000000168ce3c80"), result[1])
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
}
