package org.quiettv.launcher.favorites

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.iptv.iptvId
import org.quiettv.launcher.prefs.Preferences

class FavoritesTest {
    private val app = "org.example.tv/org.example.tv.Main"
    private val movie = Entry("Series/Episode 1.mkv", "Episode 1", Kind.VIDEO, size = 123, modified = 12345)
    private val second = Entry("Series/Episode 2.mkv", "Episode 2", Kind.VIDEO, size = 888)
    private val folder = Entry("Series", "Series", Kind.FOLDER, children = listOf(movie, second))
    private val usb = Volume("usb:0123-4567", "USB", VolumeStatus.READY, listOf(folder))
    private val channel = "channel:org.example.tv:row:19"
    private val card = ChannelCard("$channel:card:8", "Talks", "org.example.tv", "demo://clip/18?token=sample")
    private val feed = AppChannel(channel, "Example", listOf(card))
    private val clip = requireNotNull(Favorites.card(channel, card))
    private val film = requireNotNull(Favorites.entry(usb, movie))
    private val series = requireNotNull(Favorites.entry(usb, folder))

    private fun resolve(p: Preferences, disks: List<Volume> = listOf(usb), feeds: List<AppChannel> = listOf(feed)) =
        Favorites.resolve(p, emptyList(), disks, feeds)

    @Test fun migrateLegacyComponentsReorderAcrossKindsAndRemoveOnlyShortcut() {
        val old = Preferences(favorites = listOf(app))
        val current = old.toggleFavorite(film).toggleFavorite(clip).toggleFavorite(series).reorder(clip.id, -1)
        assertEquals(listOf(app, clip.id, film.id, series.id), current.favorites)
        val rows = resolve(current)
        assertEquals(current.favorites, rows.map { it.id })
        assertEquals(FavoriteState.OFFLINE, rows.first().state)
        assertEquals(FavoriteKind.APP, rows.first().kind)
        assertSame(card, rows[1].card)
        assertSame(movie, rows[2].entry)
        assertEquals(listOf(folder.id), rows[2].parents)
        assertSame(folder.children, rows[2].siblings)
        assertSame(folder, rows[3].entry)
        assertTrue(rows[3].parents.isEmpty())
        assertEquals(old, current.toggleFavorite(clip).removeFavorite(film.id).removeFavorite(series.id))
        assertEquals(listOf(movie, second), folder.children)
    }

    @Test fun disconnectedChangedAmbiguousAndReplacedTargetsCannotLaunch() {
        val saved = Preferences().toggleFavorite(film)
        val absent = listOf(
            emptyList(),
            listOf(usb.copy(id = "usb:0000-0000")),
            listOf(usb, usb),
            listOf(usb.copy(status = VolumeStatus.NO_ACCESS)),
            listOf(usb.copy(entries = listOf(folder.copy(children = listOf(movie, movie))))),
            listOf(usb.copy(entries = listOf(folder.copy(children = listOf(movie.copy(size = 124)))))),
            listOf(usb.copy(entries = listOf(folder.copy(children = listOf(movie.copy(modified = 42)))))),
        )
        for (disks in absent) {
            val item = resolve(saved, disks).single()
            assertFalse(item.available)
            assertNull(item.entry)
            assertEquals(movie.title, item.title)
        }
        assertSame(movie, resolve(saved).single().entry)
    }

    @Test fun repeatedFileLookupsReuseOnlyTheCurrentEntryTokenAndKeepIptvSeparate() {
        val token = entryTarget(usb.id, movie)
        assertSame(token, entryTarget(usb.id, movie))
        assertEquals(token, entryTarget(usb.id, movie.copy(title = "Other label")))
        for (changed in listOf(
            movie.copy(id = second.id), movie.copy(kind = Kind.AUDIO),
            movie.copy(size = 1), movie.copy(modified = 42),
        )) assertNotEquals(token, entryTarget(usb.id, changed))
        val playlist = "iptv:01234567-0000-4000-8000-0123456789ab"
        val key = iptvId("station")
        val station = movie.copy(id = "$playlist/$key")
        val file = entryTarget(usb.id, station)
        assertNotEquals(key, file)
        assertEquals(key, entryTarget(playlist, station))
        assertSame(file, entryTarget(usb.id, station))
    }

    @Test fun hideAffectsOnlyTheOriginalAndPrunesEmptyParents() {
        val initial = Preferences().toggleFavorite(film)
        val disks = listOf(usb)
        assertSame(disks, Favorites.visible(disks, initial))
        val hidden = initial.hide(film).hide(requireNotNull(Favorites.entry(usb, second)))
        assertSame(movie, resolve(hidden).single().entry)
        assertEquals(VolumeStatus.EMPTY, Favorites.visible(disks, hidden).single().status)
        val one = hidden.unhide(film.id)
        assertEquals(listOf(movie), Favorites.visible(disks, one).single().entries.single().children)
        val collapsed = one.hide(series)
        assertTrue(Favorites.visible(disks, collapsed).single().entries.isEmpty())
        val kept = Favorites.visible(disks, collapsed, usb.id to setOf(folder.id))
        assertEquals(listOf(movie), kept.single().entries.single().children)
        assertEquals(2, folder.children.size)
        assertEquals(2, collapsed.removeFavorite(film.id).hidden.size)
    }

    @Test fun smbLookupAndHidingOnlyVisitBranchesOnSavedRoutes() {
        val id = "smb:01234567-0000-4000-8000-0123456789ab"
        val unrelated = object : AbstractList<Entry>() {
            override val size = 1000
            override fun get(index: Int): Entry = error("Unrelated directory was scanned")
        }
        val other = Entry("$id/Other", "Other", Kind.FOLDER, children = unrelated)
        val episode = movie.copy(id = "$id/Series/Season/Episode 1.mkv")
        val season = Entry("$id/Series/Season", "Season", Kind.FOLDER, children = listOf(episode))
        val parent = folder.copy(id = "$id/Series", children = listOf(season))
        val disk = Volume(id, "SMB", VolumeStatus.READY, listOf(other, parent), "t".repeat(43))
        val file = requireNotNull(Favorites.entry(disk, episode))
        val directory = requireNotNull(Favorites.entry(disk, other))
        val p = Preferences().toggleFavorite(directory).toggleFavorite(file).hide(file)
        val resolved = resolve(p, listOf(disk))
        assertSame(other, resolved.first().entry)
        assertSame(episode, resolved.last().entry)
        assertEquals(listOf(parent.id, season.id), resolved.last().parents)
        assertSame(other, Favorites.visible(listOf(disk), p).single().entries.single())

        val pending = parent.copy(status = VolumeStatus.SCANNING, children = emptyList())
        val unloaded = disk.copy(entries = listOf(other, pending))
        assertEquals(FavoriteState.UNLOADED, resolve(p, listOf(unloaded)).last().state)
        val duplicate = parent.copy(children = listOf(season, season))
        val ambiguous = disk.copy(entries = listOf(other, duplicate))
        assertEquals(FavoriteState.OFFLINE, resolve(p, listOf(ambiguous)).last().state)
    }

    @Test fun cardsFollowTheirPublishedLinkAndNeverReuseAnUnrelatedRow() {
        val stored = Preferences().toggleFavorite(clip).hide(clip)
        val renumbered = card.copy(key = "$channel:card:1234")
        val unrelated = card.copy(dataUri = "demo://clip/other")
        val updated = listOf(feed.copy(cards = listOf(renumbered, unrelated)))
        assertSame(renumbered, resolve(stored, feeds = updated).single().card)
        assertEquals(listOf(unrelated), Favorites.visibleChannels(updated, stored).single().cards)
        assertFalse(resolve(stored, feeds = listOf(feed.copy(cards = listOf(unrelated)))).single().available)
        assertNull(Favorites.card(channel, card.copy(sourcePackage = "org.example.elsewhere")))
        assertNull(Favorites.card(channel, card.copy(dataUri = "")))
        assertFalse(clip.toString().contains("demo"))
    }

    @Test fun playlistGroupsAndSourceChangesUseSeparateIdentities() {
        val id = "iptv:01234567-0000-4000-8000-0123456789ab"
        val channel = Entry("$id/" + iptvId("station"), "Talk", Kind.VIDEO)
        val group = Entry("$id/group/" + iptvId("News"), "News", Kind.FOLDER, children = listOf(channel))
        val volume = Volume(id, "TV", VolumeStatus.READY, listOf(group), playlistToken("https://tv.example.org/1"))
        val station = requireNotNull(Favorites.entry(volume, channel))
        val category = requireNotNull(Favorites.entry(volume, group))
        val p = Preferences().toggleFavorite(station).toggleFavorite(category).hide(station)
        assertEquals(listOf(FavoriteKind.IPTV_CHANNEL, FavoriteKind.IPTV_GROUP),
            resolve(p, listOf(volume)).map { it.kind })
        assertTrue(Favorites.visible(listOf(volume), p).single().entries.isEmpty())
        val changed = volume.copy(sourceToken = playlistToken("https://tv.example.org/2"))
        assertTrue(resolve(p, listOf(changed)).none { it.available })
        assertSame(changed, Favorites.visible(listOf(changed), p).single())
    }

    @Test fun offlineLabelsPreserveOrdinaryFilenamesButRejectAddressesPathsAndCredentials() {
        for (label in listOf("Movie.avi", "item.mkv", "Photo.jpg", "Game #1", "100%", "Документальні")) {
            assertEquals(label, Favorites.safeTitle(label))
        }
        for (secret in listOf("https://tv.example.org/path", "content://media/1", "a/b", "secret=abc",
                "token: sample", "demo@example.org", "10.0.0.1", "nas.local", "file%3A%2F%2Fdisk")) {
            assertEquals("", Favorites.safeTitle(secret))
        }
        val long = List(25) { "Длинное имя" }.joinToString(" ") + " 18.mkv"
        assertTrue(Favorites.safeTitle(long).endsWith(" 18.mkv"))
        assertTrue(Favorites.safeTitle(long).length <= 160)
    }
}
