package org.quiettv.launcher.iptv

import java.io.Closeable
import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class IptvHlsTest {
    private val feed = URI("https://media.example.org/stream/main?secret=hidden")
    private val hls = IptvHls(requireNotNull(IptvPolicy.start(feed.toString())))
    private fun parse(text: String) = hls.parse(feed, text.trimIndent().toByteArray())

    @Test fun opaqueManifestLinksResolveForVariantsKeysAndSegments() {
        val master = parse("""
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="sound",URI="english.m3u8?secret=hidden"
            #EXT-X-STREAM-INF:BANDWIDTH=200000,AUDIO="sound"
            /low/index.m3u8?token=hidden
        """)
        assertEquals(URI("https://media.example.org/low/index.m3u8?token=hidden"), master.child)
        val encoded = String(master.encoded)
        assertFalse(encoded.contains("hidden"))
        assertFalse(encoded.contains("example.org"))
        val token = encoded.lineSequence().first { it.startsWith("https:") }
        assertEquals(master.child, hls.resolve(token))
        assertEquals(URI(master.child.toString() + "&_HLS_msn=42"), hls.resolve(token + "?_HLS_msn=42"))
        assertThrows(IptvException::class.java) { hls.resolve(token + "?access=bad") }
        assertThrows(IptvException::class.java) { hls.resolve("https://media.example.org/live") }

        val media = parse("""
            #EXTM3U
            #EXT-X-TARGETDURATION:5
            #EXT-X-KEY:METHOD=AES-128,URI="/key?secret=hidden"
            #EXT-X-MAP:URI="init.mp4?token=hidden"
            #EXTINF:5,private title
            #EXT-X-BYTERANGE:8192@1024
            video.ts?secret=hidden
        """)
        assertTrue(media.encrypted)
        assertEquals(8192L, media.length)
        assertEquals(1024L, media.start)
        assertEquals(URI("https://media.example.org/stream/video.ts?secret=hidden"), media.segment)
        val playlist = String(media.encoded)
        assertFalse(playlist.contains("hidden"))
        assertFalse(playlist.contains("private title"))
        assertTrue(playlist.contains("URI=\"https://iptv.invalid/"))
    }

    @Test fun rejectUntrustedNestedTargetsAndUnsupportedKeyMethods() {
        val media = "#EXTM3U\n#EXT-X-TARGETDURATION:8\n"
        for (extra in listOf(
            "#EXT-X-KEY:METHOD=AES-128,URI=\"http://media.example.org/key\"",
            "#EXT-X-KEY:METHOD=AES-128,URI=\"https://10.2.0.15/key\"",
            "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"/key\"",
            "#EXT-X-MAP:URI=\"file:///private\"",
            "#EXT-X-BYTERANGE:123456789@0",
            "#EXT-X-DEFINE:NAME=\"other\",VALUE=\"abc\"",
        )) assertThrows(IptvException::class.java) { parse(media + extra + "\n#EXTINF:8,\nseg.ts") }
        assertThrows(IptvException::class.java) { parse(media + "#EXTINF:8,\nhttps://127.0.0.1/stream") }
    }

    @Test fun transportStreamNeedsMultipleAlignedPacketsAndAValidHeader() {
        for (size in listOf(188, 192, 204)) {
            val data = ByteArray(size * 3)
            repeat(3) { data[it * size] = 0x47; data[it * size + 3] = 0x10 }
            assertTrue(plausibleIptvSample(data, data.size, false))
            assertTrue(plausibleIptvSample(data, data.size, true))
            data[size + 3] = 0
            assertFalse(plausibleIptvSample(data, data.size, false))
        }
        val mp4 = byteArrayOf(0, 0, 0, 8) + "moof".toByteArray()
        assertTrue(plausibleIptvSample(mp4, mp4.size, true))
        assertFalse(plausibleIptvSample(mp4, mp4.size, false))
        val bad = "<html>error</html>".toByteArray()
        assertFalse(plausibleIptvSample(bad, bad.size, true))
    }

    @Test fun skipAnExplicitGapWithoutMakingAnExtraGetAndKeepTheByteRange() {
        val policy = requireNotNull(IptvPolicy.start(feed.toString()))
        val manifest = """
            #EXTM3U
            #EXT-X-TARGETDURATION:5
            #EXTINF:5,
            #EXT-X-GAP
            #EXT-X-BYTERANGE:128@64
            media.ts
            #EXTINF:5,
            #EXT-X-BYTERANGE:564
            media.ts
        """.trimIndent()
        var calls = 0
        assertTrue(checkIptvStream(policy, feed) { uri, start, length ->
            calls++
            if (uri == feed) reply(manifest.toByteArray())
            else {
                assertEquals(192L, start)
                assertEquals(564L, length)
                reply(packets(), status = 206)
            }
        })
        assertEquals(2, calls)
        assertNull(parse(manifest.substringBeforeLast("#EXTINF")).segment)
    }

    private fun packets() = ByteArray(3 * 188).apply {
        repeat(3) { this[it * 188] = 0x47; this[it * 188 + 3] = 0x10 }
    }

    private fun reply(data: ByteArray, length: Long = data.size.toLong(), status: Int = 200) =
        IptvReply(feed, status, null, null, length, data.inputStream(), Closeable {})

    @Test fun rejectEarlyEofAndOversizeSegmentsButKeepFiniteAndLiveTransportStreams() {
        val data = packets()
        for (segment in listOf(false, true)) {
            assertFalse(reply(data, 1500).sample(segment, false))
            assertTrue(reply(data).sample(segment, false))
            assertTrue(reply(data, -1).sample(segment, false))
        }
        val prefix = data.copyOf(2048)
        assertTrue(reply(prefix, IptvHls.MAX_SEGMENT).sample(true, false))
        assertFalse(reply(prefix, IptvHls.MAX_SEGMENT + 1).sample(true, false))
        assertTrue(reply(prefix, IptvHls.MAX_SEGMENT + 1).sample(false, false))
    }

    @Test fun segmentMustNotBeATextErrorWithAnId3PrefixOrAnHtmlPageInsteadOfEncryptedMedia() {
        val id3 = "ID3".toByteArray() + byteArrayOf(4, 0, 0, 0, 0, 0, 0, -1, -5, 0, 1)
        assertTrue(reply(id3).sample(true, false))
        assertFalse(reply("ID3 unavailable".toByteArray()).sample(true, false))
        val page = "<html>Ошибка</html>".toByteArray().copyOf(64)
        assertFalse(reply(page).sample(true, true))
        assertTrue(reply(ByteArray(64) { (it * 17).toByte() }).sample(true, true))
    }

    @Test fun rangeChecksMatchPlaybackEvenIfTheFirstRequestReturnsTheWholeObject() {
        val bytes = packets()
        val large = IptvHls.MAX_SEGMENT + 1
        assertTrue(reply(bytes, large).sample(true, false, 564))
        assertTrue(reply(bytes, 564, 206).sample(true, false, 564))
        assertTrue(reply(bytes, -1, 206).sample(true, false, 564))
        assertFalse(reply(bytes, large).sample(true, false, 376))
        assertFalse(reply(bytes).sample(true, false, 1024))
        val encrypted = ByteArray(64) { (it * 17).toByte() }
        assertTrue(reply(encrypted, large).sample(true, true, 64))
        assertFalse(reply(encrypted, large).sample(true, true, 63))
    }

    @Test fun checkDoesNotFetchKeysOrRetryOrTryOtherVariants() {
        val policy = requireNotNull(IptvPolicy.start(feed.toString()))
        val opened = mutableListOf<String>()
        var closed = 0
        val healthy = checkIptvStream(policy, feed) { uri, _, _ ->
            opened.add(uri.path)
            val data = when (uri.path) {
                feed.path -> ("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=200000\n/first.m3u8\n" +
                    "#EXT-X-STREAM-INF:BANDWIDTH=500000\n/second.m3u8").toByteArray()
                "/first.m3u8" -> ("#EXTM3U\n#EXT-X-TARGETDURATION:5\n" +
                    "#EXT-X-KEY:METHOD=AES-128,URI=\"/secret\"\n#EXTINF:5,\n/one.ts").toByteArray()
                "/one.ts" -> ByteArray(64) { (it * 17).toByte() }
                else -> throw AssertionError()
            }
            IptvReply(uri, 200, null, null, data.size.toLong(), data.inputStream(), Closeable { closed++ })
        }
        assertTrue(healthy)
        assertEquals(listOf(feed.path, "/first.m3u8", "/one.ts"), opened)
        assertEquals(opened.size, closed)
        var attempts = 0
        assertFalse(checkIptvStream(policy, feed) { uri, _, _ ->
            attempts++
            IptvReply(uri, 200, null, null, -1, "<html>error</html>".byteInputStream(), Closeable { })
        })
        assertEquals(1, attempts)
    }
}
