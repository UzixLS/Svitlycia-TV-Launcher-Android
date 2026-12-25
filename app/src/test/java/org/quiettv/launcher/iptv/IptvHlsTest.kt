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
