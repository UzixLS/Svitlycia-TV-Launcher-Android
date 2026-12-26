package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.iptv.IptvChannel
import org.quiettv.launcher.iptv.IptvClient
import org.quiettv.launcher.iptv.LiveChannel
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.recent.resolveRecent

class OpenWithTest {
    private val usb = "usb:0001-0002"
    private val share = "smb:3bdd0604-81f1-46d3-a072-8de6ca9fa915"
    private val video = Entry("Example.mkv", "Example", Kind.VIDEO, size = 123)
    private fun direct(file: Entry, volume: String = usb, kind: FavoriteKind = FavoriteKind.VIDEO) =
        ItemActions(FavoriteItem(file.id, file.title, kind, volume = volume, entry = file))

    @Test fun onlySupportedFilesAreOfferedFromCatalogFavoritesAndHistory() {
        for (source in listOf(usb, share)) {
            for ((type, name) in listOf(Kind.VIDEO to "film.mkv", Kind.AUDIO to "song.flac", Kind.PHOTO to "photo.jpg")) {
                val path = if (source == usb) name else "$share/$name"
                val file = Entry(path, "Example", type, size = 500)
                val disk = Volume(source, "Library", VolumeStatus.READY, listOf(file), "a".repeat(43))
                val link = requireNotNull(Favorites.entry(disk, file))
                val prefs = Preferences(favorites = listOf(link.id), favoriteLinks = mapOf(link.id to link))
                val favorite = Favorites.resolve(prefs, emptyList(), listOf(disk), emptyList()).single()
                val recent = resolveRecent(listOf(link), listOf(disk), emptyList()).single()
                for (target in listOf(
                    direct(file, source, link.kind),
                    ItemActions(favorite, link, inFavorites = true),
                    ItemActions(recent, link, inHistory = true),
                )) {
                    assertTrue(target.allowsExternalOpen { it === file })
                    assertFalse(target.allowsExternalOpen { false })
                }
            }
        }
    }

    @Test fun unloadedSmbFileCanBeResolvedOnlyFromItsMatchingSavedLink() {
        val file = video.copy(id = "$share/Series/Example.mkv")
        val disk = Volume(share, "Library", VolumeStatus.READY, sourceToken = "a".repeat(43))
        val link = requireNotNull(Favorites.entry(disk, file))
        val pending = resolveRecent(listOf(link), listOf(disk.copy(status = VolumeStatus.SCANNING)), emptyList()).single()
        assertEquals(FavoriteState.UNLOADED, pending.state)
        assertTrue(ItemActions(pending, link, inHistory = true).canOpenWith)
        assertTrue(ItemActions(pending, link, inFavorites = true).canOpenWith)
        assertFalse(ItemActions(pending, link).canOpenWith)
        assertFalse(ItemActions(pending, inHistory = true).canOpenWith)
        val changed = requireNotNull(Favorites.entry(disk, file.copy(size = 456)))
        assertFalse(ItemActions(pending, changed, inHistory = true).canOpenWith)
        val offline = resolveRecent(listOf(link), emptyList(), emptyList()).single()
        assertFalse(ItemActions(offline, link, inFavorites = true).canOpenWith)
        val other = FavoriteItem(link.id, file.title, link.kind, FavoriteState.UNLOADED, volume = usb)
        assertFalse(ItemActions(other, link, inFavorites = true).canOpenWith)
    }

    @Test fun nonFilesStreamsWrongKindsAndBrokenSourcesNeverReachTheMimeProbe() {
        val live = LiveChannel(IptvChannel("sample", "TV", "", null, "https://example.org", false), IptvClient())
        val blocked = listOf(
            direct(video, "iptv:sample"), direct(video, "channel:sample"), direct(video, "other"),
            direct(video.copy(live = live)), direct(video.copy(status = VolumeStatus.ERROR)),
            direct(video.copy(kind = Kind.FOLDER)), direct(video.copy(kind = Kind.AUDIO)),
            ItemActions(FavoriteItem("gone", "Offline", FavoriteKind.VIDEO, FavoriteState.OFFLINE,
                volume = usb, entry = video)),
        ) + FavoriteKind.entries.filterNot {
            it == FavoriteKind.AUDIO || it == FavoriteKind.PHOTO || it == FavoriteKind.VIDEO
        }.map { direct(video, kind = it) }
        for (target in blocked) assertFalse(target.allowsExternalOpen { error("Unexpected MIME lookup") })
    }

    @Test fun appLabelsAreSingleLineAndHaveAPackageFallback() {
        assertEquals("Player", externalLabel("  \u202ePla\nyer\u2069  ", "org.example"))
        assertEquals("org.example", externalLabel(" \n\u0000 ", "org.example"))
        assertEquals("a".repeat(159), externalLabel("a".repeat(159) + "📺", "org.example"))
    }
}
