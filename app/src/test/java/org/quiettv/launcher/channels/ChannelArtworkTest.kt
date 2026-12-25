package org.quiettv.launcher.channels

import java.net.URI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelArtworkTest {
    private val source = "org.example.tv"
    private val thumb = "https://images.example.com/preview/12.webp?sig=example%2Btest"
    private val poster = "https://posters.example.org/art/12.jpg"

    private fun card(thumbnailUri: String?, posterUri: String?): ChannelCard {
        val rows = ChannelRows { "Example" }
        rows.channel(1, source, "TYPE_PREVIEW", "New", "section")
        rows.program(2, 1, source, "Video", "sample://video/42", 1, thumbnailUri, posterUri)
        return rows.result().single().cards.single()
    }

    @Test fun artworkOrderAndEmptyFallbackAreIndependentOfOpeningTheCard() {
        val item = card(thumb, poster)
        assertEquals(listOf(thumb, poster), ChannelArtwork.candidates(item, poster = false))
        assertEquals(listOf(poster, thumb), ChannelArtwork.candidates(item, poster = true))
        assertEquals(listOf(thumb), ChannelArtwork.candidates(card(thumb, thumb), poster = true))
        assertEquals(listOf(poster), ChannelArtwork.candidates(card("file:///bad", poster), poster = false))
        assertEquals(listOf(thumb), ChannelArtwork.candidates(card(thumb, null), poster = true))
        val noArt = card(null, "  ")
        assertTrue(ChannelArtwork.candidates(noArt, poster = false).isEmpty())
        assertEquals("", noArt.imageKey)
        assertEquals("sample://video/42", noArt.dataUri)
    }

    @Test fun changingEitherLinkOrOwnerChangesOnlyOpaqueImageIdentity() {
        val item = card(thumb, poster)
        assertFalse(item.imageKey.isBlank())
        assertFalse(item.imageKey.contains("example"))
        assertFalse(item.toString().contains("example"))
        assertEquals(item.imageKey, item.copy(title = "Other").imageKey)
        assertNotEquals(item.imageKey, item.copy(sourcePackage = "org.example.other").imageKey)
        assertNotEquals(item.imageKey, card(poster, thumb).imageKey)
        assertNotEquals(item.imageKey, card(thumb + "x", poster).imageKey)
        assertNotEquals(item.imageKey, card(thumb, poster + "?version=2").imageKey)
    }

    @Test fun onlyResourceUrisForThePublisherAndWellFormedContentAuthoritiesSurvive() {
        for (raw in listOf(
            "android.resource://org.example.tv/drawable/art_1", "android.resource://org.example.tv/123456",
            "content://org.example.tv.file_provider/images/12",
        )) assertEquals(raw, ChannelArtwork.validated(source, raw))
        for (raw in listOf(
            "android.resource://org.example.other/drawable/image", "android.resource://org.example.tv/string/value",
            "content://1@org.example.tv/path", "content://org.example.tv:123/path", "content:///path",
            "content://org.example.tv%2Fbad/path", "file:///example.jpg", "data:image/png;base64,test",
            "smb://test/photo", "android.resource://org.example.tv/raw/../image",
        )) assertEquals("", ChannelArtwork.validated(source, raw))
    }

    @Test fun httpsRequiresDnsNameAndStandardPortAndNeverAcceptsCredentials() {
        assertEquals(thumb, ChannelArtwork.validated(source, thumb))
        assertEquals(443, ChannelArtwork.https("https://images.example.com:443/a")?.port)
        for (raw in listOf(
            "http://images.example.com/a", "//images.example.com/path", "https://images.example.com:8443/path",
            "https://127.0.0.1/image", "https://127.1/image", "https://[::1]/image",
            "https://0x7f000001/image", "https://10.12.0.1/", "https://215123123/",
            "https://localhost/", "https://server.home.arpa/", "https://printer.local/photo",
            "https://example.internal/a", "https://user:pass@images.example.com/access",
            "https://images.example.com/a%0d%0aB", "https://images.example.com/a#secret",
            "https://images.example.com\\@untrusted.org/", "https://images.example.com/" + "a".repeat(8192),
        )) assertNull(raw.take(80), ChannelArtwork.https(raw))
    }

    @Test fun checkEveryAbsoluteRelativeOrCrossCdnRedirect() {
        val from = URI(thumb)
        assertEquals(URI(poster), ChannelArtwork.redirect(from, poster))
        assertEquals(URI(poster), ChannelArtwork.redirect(from, poster.removePrefix("https:")))
        assertEquals(URI("https://images.example.com/image.jpg"), ChannelArtwork.redirect(from, "../image.jpg"))
        assertEquals(URI(thumb.substringBefore('?') + "?v=1"), ChannelArtwork.redirect(from, "?v=1"))
        for (location in listOf(
            "", "//server.local/path", "///127.0.0.1/path", "//evil@test.example.com/a", "http://example.org/a",
            "content://org.example.tv/file", "/path%0d%0a", "file:///image", "https://127.0.0.1/path",
        )) assertNull(location, ChannelArtwork.redirect(from, location))
    }
}
