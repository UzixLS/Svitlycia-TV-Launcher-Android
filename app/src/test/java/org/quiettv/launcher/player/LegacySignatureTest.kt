package org.quiettv.launcher.player

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class LegacySignatureTest {
    private fun detect(data: ByteArray, length: Long = data.size.toLong()): LegacySignature? =
        LegacyProbe(confirmedRoutes, length) { dst, at, n ->
            if (n > data.size - at) false
            else { data.copyInto(dst, at, at, at + n); true }
        }.detect()

    private fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
    private fun hex(text: String) = text.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private fun chunk(name: String, data: ByteArray) = name.toByteArray() + le(4).putInt(data.size).array() +
        data + ByteArray(data.size and 1)
    private fun avi(tag: String): ByteArray {
        val audio = chunk("LIST", "strl".toByteArray() + chunk("strh", "auds".toByteArray() + ByteArray(52)))
        val stream = chunk("strh", "vids".toByteArray() + ByteArray(52)) +
            chunk("strf", le(40).putInt(40).put(ByteArray(12)).put(tag.toByteArray()).array())
        val header = chunk("LIST", "hdrl".toByteArray() + audio + chunk("LIST", "strl".toByteArray() + stream))
        return chunk("RIFF", "AVI ".toByteArray() + chunk("JUNK", "DIV3!".toByteArray()) + header)
    }

    @Test fun onlyConfirmedVideoBitmapFormatsEnterAviFallback() {
        assertEquals(LegacySignature(2, 7), detect(avi("DIV3")))
        assertEquals(LegacySignature(2, 7), detect(avi("mp43")))
        assertEquals(LegacySignature(2, 8), detect(avi("VP60")))
        for (code in listOf("XVID", "DIVX", "DX50", "FMP4", "H264", "MJPG", "VP80")) {
            assertNull(detect(avi(code)))
        }
        val truncated = avi("DIV3").dropLast(1).toByteArray()
        assertNull(detect(truncated))
        assertNull(detect(avi("VP60").apply { fill(-1, 16, 20) }))
    }

    private fun asf(tag: String, encrypted: Boolean = false, extension: ByteArray = byteArrayOf()): ByteArray {
        val stream = le(129).apply {
            put(hex("9107dcb7b7a9cf118ee600c00c205365"))
            putLong(129)
            put(hex("c0ef19bc4d5bcf11a8fd00805f5c442b"))
            putInt(64, 51)
            putShort(72, (if (encrypted) 0x8001 else 1).toShort())
            putShort(87, 40)
            putInt(89, 40)
            position(105)
            put(tag.toByteArray())
        }.array()
        val second = if (extension.isEmpty()) byteArrayOf()
            else extension + le(8).putLong(24).array()
        return le(30).put(hex("3026b2758e66cf11a6d900aa0062ce6c"))
            .putLong(30L + stream.size + second.size).putInt(if (extension.isEmpty()) 1 else 2)
            .put(1).put(2).array() + stream + second
    }

    @Test fun asfRequiresClearStreamAndNoEncryptionHeaderAfterVideo() {
        assertEquals(LegacySignature(1, 3), detect(asf("WMV3")))
        assertNull(detect(asf("H264")))
        assertNull(detect(asf("WMV3", encrypted = true)))
        for (guid in listOf("fbb3112223bdd211b4b700a0c955fc6e", "14e68a292226174cb935dae07ee9289c")) {
            assertNull(detect(asf("WMV3", extension = hex(guid))))
        }
    }

    private fun flv(code: Int): ByteArray = hex("464c5601050000000900000000") +
        hex("12000003000000000000000102030000000e") +
        hex("0900000300000000000000") + byteArrayOf((16 + code).toByte(), 0, 0) + hex("0000000e")

    @Test fun onlySorensonFlvUsesTheNewPath() {
        assertEquals(LegacySignature(3, 9), detect(flv(2)))
        assertEquals(LegacySignature(3, 9), detect(flv(2).apply { this[30] = 0 }))
        assertNull(detect(flv(4)))
        assertNull(detect(flv(7)))
        assertNull(detect(flv(2).apply { this[30] = 9 }))
    }

    private fun ps(pack: String, section: String): ByteArray {
        val body = hex("0f000001b32d01e034800015fc" + section + "000001b80000")
        return hex(pack + "000001e000") + body.size.toByte() + body
    }

    @Test fun mpeg1ConfigurationForDecodingAfterRandomAccess() {
        for (matrices in 0..2) {
            val header = ps("000001ba2100010001800101", "12".repeat(64 * matrices))
            if (matrices > 0) header[30] = 0xfe.toByte()
            if (matrices == 2) header[94] = 0x13
            val probe = LegacyProbe(confirmedRoutes, header.size.toLong()) { dst, at, n ->
                header.copyInto(dst, at, at, at + n)
                true
            }
            assertEquals(LegacySignature(4, 10), probe.detect())
            assertArrayEquals(header.copyOfRange(19, header.size - 6), probe.sequenceConfig)
        }
    }

    @Test fun psLeavesVobMpeg2AndElementaryStreamsAlone() {
        val pack = "000001ba2100010001800101"
        assertEquals(LegacySignature(4, 10), detect(ps(pack, "")))
        assertNull(detect(ps("000001ba440004000401000003f8", "")))
        assertNull(detect(ps(pack, "000001b510000000")))
        assertNull(detect(hex("000001b32d01e034800015fc000001b80000")))
    }

    @Test fun unrelatedContainersAreCheapAndTruncatedHeadersDoNotThrow() {
        var pulled = 0
        assertNull(LegacyProbe(confirmedRoutes, 4_000_000_000L) { _, _, n -> pulled += n; true }.detect())
        assertEquals(12, pulled)
        for (header in listOf(asf("WMV3"), avi("VP60"), flv(2), ps("000001ba2100010001800101", ""))) {
            for (size in header.indices) detect(header.copyOf(size), header.size.toLong())
        }
    }

    @Test fun mpeg2RequiresSmallVideoSequenceExtensionAndAnActualMpegAudioHeader() {
        fun pes(type: Int, bytes: String): ByteArray {
            val payload = hex("800000" + bytes)
            return hex("000001") + byteArrayOf(type.toByte(), 0, payload.size.toByte()) + payload
        }
        val pack = hex("000001ba440004000401000003f8")
        val sound = pes(0xc0, "fffd8000000000")
        fun sequence(dimensions: String, extension: String = "148a00010000") =
            pes(0xe0, "000001b3" + dimensions + "23800015fc000001b5" + extension)
        val small = sequence("160120")
        assertEquals(LegacySignature(4, 11), detect(pack + small + pack + sound))
        assertNull(detect(pack + small))
        assertNull(detect(pack + small + pes(0xc0, "0000000000")))
        assertNull(detect(pack + sequence("2d0240") + sound))
        assertNull(detect(pack + sequence("160120", "248a00010000") + sound))
        assertNull(detect(pack + sequence("160120", "148ae0010000") + sound))
        assertNull(detect(pack + small + sound + pes(0xbf, "0100")))
        assertNull(detect(pack + pes(0xbd, "8000") + small + sound))
    }
}
