package org.quiettv.launcher.iptv

import java.net.URI
import java.nio.charset.Charset
import org.junit.Assert.*
import org.junit.Test

class IptvCatalogTest {
    private val feed = URI("https://media.example.org/guide/catalog.m3u8?secret=1234")
    private val policy = requireNotNull(IptvPolicy.start(feed.toString()))

    private fun read(s: String) = IptvCatalog.read(s.toByteArray(), feed, policy, "Demo")

    @Test fun m3u8CatalogKeepsOrderGroupsAndSafeLogosWithoutInheritingQueryParameters() {
        val text = """
            #EXTM3U
            #EXTINF:-1 tvg-name="fallback" group-title="A, B" tvg-logo="../a.png",News, live
            #EXTVLCOPT:http-referrer=https://secret.example.org
            ../live/master.m3u8?token=abcd
            #EXTINF:0 tvg-name="Второй" tvg-logo="file:///art",
            #EXTGRP:Спорт
            channel
        """.trimIndent()
        val rows = read("\uFEFF" + text)
        assertEquals(2, rows.size)
        val a = rows.first()
        assertEquals("News, live", a.title)
        assertEquals("A, B", a.group)
        assertEquals("https://media.example.org/a.png", a.logo)
        assertEquals("https://media.example.org/live/master.m3u8?token=abcd", a.url)
        assertTrue(a.hls)
        assertFalse(a.httpAllowed)
        assertEquals("Второй", rows.last().title)
        assertEquals("Спорт", rows.last().group)
        assertNull(rows.last().logo)
        assertFalse(rows.last().hls)
        assertEquals("https://media.example.org/guide/channel", rows.last().url)
        assertEquals(rows, read(text))
        assertEquals("IptvChannel", a.toString())
        assertFalse(a.key.contains("abcd"))
        assertEquals(43, a.key.length)
    }

    @Test fun truncatedHlsCannotReplaceAnExistingCatalog() {
        assertTrue(runCatching { read("#EXTM3U\n#EXT-X-TARGETDURATION:5\n") }.isFailure)
        assertFalse(IptvCatalog.validLabel("https://example.org/live?token=abc"))
        assertTrue(IptvCatalog.validLabel("My TV"))
    }

    @Test fun distinguishLiveHlsFromListsAndDecodeLegacyCyrillic() {
        val manifest = "#EXTM3U\n#EXT-X-TARGETDURATION:5\n#EXTINF:5,\nseg.ts\n"
        val stream = read(manifest).single()
        assertTrue(stream.hls)
        assertEquals(feed.toString(), stream.url)
        assertEquals("Demo", stream.title)
        val catalog = "#EXTM3U\n#EXTINF:-1,Пример\n/live\n"
        val entry = IptvCatalog.read(catalog.toByteArray(Charset.forName("windows-1251")), feed, policy, "Demo").single()
        assertEquals("Пример", entry.title)
        assertTrue(entry.snapshotBytes() > entry.key.length + entry.title.length + entry.url.length)
    }

    @Test fun explicitHttpStationDoesNotAllowInsecureRedirectsOrLocalNetwork() {
        val list = read("""
            #EXTM3U
            #EXTINF:-1,Local
            content://media/item
            #EXTINF:0,Network
            smb://nas/movie
            #EXTINF:-1,Public HTTP
            http://media.example.org/channel
            #EXTINF:-1,User
            https://user:pass@media.example.org/channel
            #EXTINF:-1,Private HTTP
            http://192.168.10.11/ch
            #EXTINF:-1,Private
            https://10.0.0.2/channel
            #EXTINF:-1,https://media.example.org/?secret=hidden
            https://media.example.org/safe
        """.trimIndent())
        assertEquals(2, list.size)
        assertEquals("http://media.example.org/channel", list.first().url)
        assertTrue(list.first().httpAllowed)
        assertNull(list.first().allowedOrigin)
        assertNull(IptvPolicy.from(list.first()).resolve(URI(list.first().url), "http://192.168.10.11/ch"))
        assertNull(IptvPolicy.start(feed.toString())!!.resolve(feed, list.first().url))
        assertEquals("Demo 2", list.last().title)
        assertFalse(list.last().httpAllowed)
    }

    @Test fun onlyAnExplicitPrivateLiteralAuthorizesThatExactOrigin() {
        val privateFeed = URI("http://192.168.3.15:8080/tv/list")
        val access = requireNotNull(IptvPolicy.start(privateFeed.toString()))
        assertEquals("http://192.168.3.15:8080", access.allowedOrigin)
        assertNotNull(access.resolve(privateFeed, "../play"))
        assertNull(access.resolve(privateFeed, "http://192.168.3.15:8081/play"))
        assertNull(access.resolve(privateFeed, "http://192.168.3.16:8080/play"))
        assertNull(access.resolve(feed, "http://media.example.org/play"))
        assertNull(policy.resolve(feed, privateFeed.toString()))
        val entry = IptvCatalog.read("#EXTM3U\n#EXTINF:0,T\n/play".toByteArray(), privateFeed, access, "Demo").single()
        assertEquals(access.allowedOrigin, entry.allowedOrigin)
        assertTrue(entry.httpAllowed)
    }

    @Test fun rejectUnsafeInitialUrlsAndOversizeCatalogs() {
        for (url in listOf(
            "http://localhost/a", "https://127.0.0.1/a", "http://169.254.169.254/",
            "http://[::1]/", "http://[fe80::1]/", "http://[::ffff:7f00:1]/", "http://0.0.0.0/",
            "http://0127.0.0.1/", "http://127.1/", "http://127.0.0.1:8123/a", "http://1.2.3.4:65536/",
            "ftp://media.example.org/a", "https://user@example.com", "https://example.org/%0d%0aB",
            "http://test.example.org\\@example.org/", "http://test.example.org/abc#private",
        )) assertNull(url, IptvPolicy.start(url))
        assertNotNull(IptvPolicy.start("https://media.example.org:8443/path"))
        assertEquals(IptvError.INVALID, assertThrows(IptvException::class.java) { read("<html>error</html>") }.reason)
        assertEquals(IptvError.EMPTY, assertThrows(IptvException::class.java) { read("#EXTM3U\n") }.reason)
        assertEquals(IptvError.TOO_LARGE, assertThrows(IptvException::class.java) {
            IptvCatalog.read(ByteArray(IptvCatalog.MAX_BYTES + 1), feed, policy, "Demo")
        }.reason)
    }
}
