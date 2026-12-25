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

    @Test fun part2UsesFallbackOnlyForDeclaredMicrosoftAdpcm() {
        fun sample(tag: Int, first: Boolean): ByteArray {
            val wave = le(50).apply {
                putShort(tag.toShort())
                putShort(2)
                putInt(48000)
                putInt(48282)
                putShort(1024)
                putShort(4)
                putShort(32)
            }.array()
            val audio = chunk("LIST", "strl".toByteArray() + chunk("strh", "auds".toByteArray() + ByteArray(52)) +
                chunk("strf", wave))
            val video = chunk("LIST", "strl".toByteArray() + chunk("strh", "vids".toByteArray() + ByteArray(52)) +
                chunk("strf", le(40).putInt(40).put(ByteArray(12)).put("XVID".toByteArray()).array()))
            val streams = if (first) audio + video else video + audio
            return chunk("RIFF", "AVI ".toByteArray() + chunk("LIST", "hdrl".toByteArray() + streams))
        }
        for (first in listOf(true, false)) {
            assertEquals(LegacySignature(LEGACY_AVI, 12), detect(sample(2, first)))
            for (tag in listOf(1, 0x11, 0x55, 0x2000)) assertNull(detect(sample(tag, first)))
        }
    }

    @Test fun onlyConfirmedVideoBitmapFormatsEnterAviFallback() {
        assertEquals(LegacySignature(2, 6), detect(avi("MP42")))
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

    private fun bos(packet: ByteArray, serial: Int = 1): ByteArray {
        val count = packet.size / 255 + 1
        val lace = ByteArray(count) { 0xff.toByte() }
        lace[count - 1] = (packet.size % 255).toByte()
        // The probe checks structure. FFmpeg verifies the CRC when opening the stream.
        return le(27).put("OggS".toByteArray()).put(0).put(2).putLong(0).putInt(serial)
            .putInt(0).putInt(0).put(count.toByte()).array() + lace + packet
    }

    private fun ogm(tag: String = "XVID") = le(53)
        .put("\u0001video\u0000\u0000\u0000".toByteArray()).put(tag.toByteArray())
        .putInt(52).putLong(400000).putLong(1).putInt(1).putLong(0).putInt(640).putInt(360).array()

    @Test fun ogmIdentifiesVideoEvenAfterOtherLogicalStreams() {
        val audio = bos("\u0001vorbis".toByteArray() + ByteArray(23))
        val mp3 = bos("\u0001audio\u0000\u0000\u00000055".toByteArray() + ByteArray(40))
        val signature = LegacySignature(6, 12)
        for (tag in listOf("XVID", "DivX", "DX50", "FMP4", "mp4v")) {
            val video = bos(ogm(tag), serial = 2)
            assertEquals(signature, detect(video + audio))
            assertEquals(signature, detect(audio + video))
            assertEquals(signature, detect(mp3 + video))
        }
        assertEquals(signature, detect(bos(ogm() + ByteArray(250))))
        val dshow = le(184).apply {
            put("\u0001Direct Show Samples embedded in Ogg".toByteArray())
            position(68)
            put("XVID".toByteArray())
            putInt(96, 0x05589f80)
            putLong(164, 400000L)
            putInt(176, 640)
            putInt(180, 360)
        }
        assertEquals(signature, detect(bos(dshow.array())))
    }

    @Test fun ogmRequiresAMatchingVideoHeaderInsideTheFirstPacketOfABosPage() {
        val audio = bos("\u0001vorbis".toByteArray() + ogm())
        assertNull(detect(audio))
        assertNull(detect(bos("\u0080theora".toByteArray() + ogm())))
        assertNull(detect(bos("OpusHead".toByteArray() + ogm())))
        assertNull(detect(bos(ogm("H264"))))
        assertNull(detect(bos(ogm("DIV3"))))
        assertNull(detect(bos(ogm().apply { fill(0, 17, 25) })))
        assertNull(detect(bos(ogm().apply { fill(-1, 45, 49) })))
        assertNull(detect(bos(ogm().copyOf(49))))
        assertNull(detect(audio + bos(ogm()).apply { this[5] = 0 }))
        assertNull(detect(bos(ogm()).apply { this[4] = 1 }))
        assertNull(detect(bos(ogm()).apply { this[27] = -1 }))
        val page = bos(ogm())
        for (length in page.indices) assertNull(detect(page.copyOf(length), page.size.toLong()))
        assertNull(LegacyProbe(LegacyRoutes(), page.size.toLong()) { _, _, _ -> error("disabled") }.detect())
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

    @Test fun cdxaNeedsFormTwoSectorsAndARecognizedMpeg1Program() {
        val raw = ByteArray(2352)
        raw.fill(0xff.toByte(), 1, 11)
        raw[15] = 2
        raw[18] = 32
        raw[22] = 32
        val video = raw.copyOf()
        ps("000001ba2100010001800101", "").copyInto(video, 24)
        val good = chunk("RIFF", "CDXA".toByteArray() + chunk("fmt ", ByteArray(16)) + chunk("data", raw + video))
        assertEquals(LegacySignature(LEGACY_PS, 10), detect(good))
        assertNull(detect(good.copyOf().apply { set(44 + 18, 0) }))
        assertNull(detect(good.copyOf().apply { set(44 + 2352 + 15, 1) }))
        assertNull(detect(good.copyOf().apply { set(44 + 2352 + 24, 1) }))
    }

    @Test fun vcdPaddingOnlyAtSectorBoundariesBeforeValidatedPacks() {
        val pack = "000001ba2100010001800101"
        val body = 2324 - 20 - 12 - 6
        val sector = hex(pack + "000001be") + byteArrayOf((body shr 8).toByte(), body.toByte()) +
            ByteArray(body) + ByteArray(20)
        val video = sector + ps(pack, "")
        assertEquals(LegacySignature(LEGACY_PS, 10), detect(video))
        assertNull(detect(video.copyOf().apply { set(2323, 5) }))
        assertNull(detect(video.copyOf().apply { set(2324 + 8, 0) }))
        assertNull(detect(sector + byteArrayOf(0) + ps(pack, "")))
        assertNull(detect(sector))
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
