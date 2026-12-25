package org.quiettv.launcher.network

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.VolumeStatus

class NetworkTest {
    @Test fun shareNotationAndNestedUnicodePaths() {
        for (input in listOf(
            "smb://media.local/Наша семья/Видео/2025/", "\\\\media.local\\Наша семья\\Видео\\2025",
            "media.local/Наша семья/Видео/2025",
        )) {
            val parsed = requireNotNull(NetworkAddress.parse(input))
            assertEquals("media.local", parsed.host)
            assertEquals(445, parsed.port)
            assertEquals("Наша семья", parsed.share)
            assertEquals("Видео/2025", parsed.root)
            assertEquals("2025", parsed.label)
        }
    }

    @Test fun explicitPortAndIPv6AreKeptSeparate() {
        val link = requireNotNull(NetworkAddress.parse("smb://[fd00::4]:1234/TV"))
        assertEquals("fd00::4", link.host)
        assertEquals(1234, link.port)
        assertEquals("TV", link.label)
        assertEquals("[fd00::4]:1234", link.endpoint)
        assertEquals(5445, NetworkAddress.parse("192.0.2.1:5445/f")?.port)
    }

    @Test fun embeddedCredentialsAndAmbiguousLinksAreRejected() {
        for (value in listOf(
            "", "//", "server", "server/", "server:/share", "server:0/share", "smb://demo@example.org/videos",
            "smb://demo:password@example.org/videos", "server:65536/share", "server/../media",
            "server/share/../../secrets", "http://server/share", "server//media", "server/share?user=x",
            "smb://server/./media", "server/sh\rare", "a::b/share",
        )) assertNull(value, NetworkAddress.parse(value))
    }

    @Test fun aChangedEndpointOrAccountCannotReuseThePreviousSecret() {
        fun profile(address: String, login: String = "alice", guest: Boolean = false) =
            NetworkOptions("a", "sample", address, login, guest)
        val old = profile("host/videos")
        assertTrue(old.sameAccount(profile("smb://HOST:445/videos/other")))
        assertFalse(old.sameAccount(profile("other/videos")))
        assertFalse(old.sameAccount(profile("host:446/videos")))
        assertFalse(old.sameAccount(profile("host/videos", "bob")))
        assertFalse(old.sameAccount(profile("host/videos", guest = true)))
    }

    @Test fun domainOrGuest() {
        fun profile(login: String, guest: Boolean) = NetworkOptions("id", "TV", "server/TV", login, guest)
            .withPassword(charArrayOf('!'))
        val account = requireNotNull(profile("GROUP\\viewer", false))
        assertEquals("GROUP", account.domain)
        assertEquals("viewer", account.username)
        assertNull(profile("", false))
        assertNull(profile("domain\\", false))
        val guest = requireNotNull(profile("viewer", true))
        assertEquals("", guest.username)
        assertEquals(0, guest.password.size)
    }

    @Test fun lazyFolderReplacementDoesNotAffectSimilarSiblings() {
        fun folder(id: String) = Entry(id, id, Kind.FOLDER, status = VolumeStatus.SCANNING)
        val first = folder("smb:id/disc")
        val nested = folder("smb:id/disc 2/show")
        val second = folder("smb:id/disc 2").copy(children = listOf(nested), status = VolumeStatus.READY)
        val film = Entry("smb:id/disc 2/show/movie", "movie", Kind.VIDEO)
        val list = listOf(first, second)
        val loaded = replaceFolder(list, nested.id, listOf(film), VolumeStatus.READY)
        assertSame(first, loaded.first())
        assertEquals(listOf(film), loaded[1].children[0].children)
        assertSame(list, replaceFolder(list, "smb:id/gone", emptyList(), VolumeStatus.ERROR))
        val empty = replaceFolder(loaded, nested.id, emptyList(), VolumeStatus.EMPTY)
        assertEquals(VolumeStatus.EMPTY, empty[1].children.single().status)
        val closed = replaceFolder(empty, nested.id, emptyList(), VolumeStatus.EMPTY, hide = true)
        assertTrue(closed[1].children.isEmpty())
        assertEquals(VolumeStatus.EMPTY, closed[1].status)
    }
}
