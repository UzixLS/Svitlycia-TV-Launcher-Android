package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.favorites.FavoriteKind
import org.quiettv.launcher.favorites.FavoriteState
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class MixedFavoritesTest {
    private val usb = "usb:test"
    private val share = "smb:test"
    private val playlist = "iptv:test"
    private val feed = "channel:org.example:row:1"
    private val favorites = FavoriteKind.entries.mapIndexed { i, kind ->
        val state = when (kind) {
            FavoriteKind.PHOTO -> FavoriteState.OFFLINE
            FavoriteKind.AUDIO -> FavoriteState.UNLOADED
            else -> FavoriteState.READY
        }
        FavoriteItem(if (i == 0) "org.example/.Open" else "fav:$i", "Same title", kind, state)
    }
    private val files = List(12) { Entry("m$it", "Film $it", Kind.VIDEO) }
    private val channel = AppChannel(feed, "Channel", List(10) { ChannelCard("card:$it", "Program $it") })
    private fun volume(id: String, entries: List<Entry>) = Volume(id, "Test", VolumeStatus.READY, entries)
    private fun folder(id: String, children: List<Entry>) = Entry(id, id, Kind.FOLDER, children = children)
    private fun item(id: String, part: String) = Item.keyOf(id, part)

    private fun catalog(
        cursor: HomeCursor, view: SectionView, items: List<FavoriteItem> = favorites,
        volume: Volume = volume(usb, files), feedData: AppChannel = channel,
        limit: Int = 3, changed: (Entry, Boolean) -> Unit = { _, _ -> },
    ): CatalogNavigator {
        val sections = listOf(FAVORITES_SECTION, volume.id, feed)
        val prefs = SectionSettings(sections, sections.associateWith { view },
            limits = sections.associateWith { limit })
        return CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false), changed) { paths, full ->
            Sections(items, null, listOf(volume), paths, 3, Access.FULL, prefs,
                channels = listOf(feedData), fullSection = full)
        }.apply { refresh() }
    }

    private fun CatalogNavigator.selectedFavorite() = structure.favorite(current.value)
    private fun CatalogNavigator.goBack() = back { fail("Unexpected exit") }

    @Test fun allKindsKeepIdentityAndStateInEveryPresentation() {
        for (view in SectionView.entries) {
            val nav = catalog(HomeCursor(), view)
            assertEquals(favoriteKey(favorites.first().id), nav.current.value)
            val action = moreKey(FAVORITES_SECTION)
            assertNull(nav.structure.favorite(action))
            assertTrue(nav.expandSection(action))
            assertSame(favorites[3], nav.selectedFavorite())
            val rows = nav.structure.rows.filterIsInstance<SectionRow.Favorites>()
            assertEquals(favorites.map { favoriteKey(it.id) }, rows.flatMap { it.keys })
            assertTrue(rows.all { it.view == view })
            for (favorite in favorites) {
                assertTrue(nav.focusFavorite(favorite.id))
                assertSame(favorite, nav.selectedFavorite())
                assertEquals(favorite.state != FavoriteState.OFFLINE, nav.selectedFavorite()?.available)
                assertNull(nav.structure.file(nav.current.value))
                assertNull(nav.structure.program(nav.current.value))
                val row = nav.structure.row(nav.current.value)!!
                if (row.strip != null) {
                    val col = nav.structure.nav.locate(nav.current.value)!!.col
                    val offset = nav.frame.offsets[FAVORITES_SECTION] ?: 0
                    assertTrue(col - offset in 0 until row.columns)
                }
            }
        }
    }

    @Test fun movingFirstFavoriteBeyondLimitAndDeletingMiddleOrLastUsesNearestSurvivor() {
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val old = catalog(cursor, view)
            assertSame(favorites.first(), old.selectedFavorite())
            val reordered = favorites.drop(1).toMutableList().apply { add(5, favorites.first()) }
            val moved = catalog(cursor, view, reordered)
            assertSame(favorites.first(), moved.selectedFavorite())
            assertEquals(FAVORITES_SECTION, cursor.fullSection)
            assertFalse(moreKey(FAVORITES_SECTION) in moved.structure.nav)
            val deleted = catalog(cursor, view, reordered - favorites.first())
            assertSame(reordered[6], deleted.selectedFavorite())
            assertTrue(deleted.focusFavorite(reordered.last().id))
            val trimmed = catalog(cursor, view, reordered.dropLast(1) - favorites.first())
            assertSame(reordered[reordered.lastIndex - 1], trimmed.selectedFavorite())
            val empty = catalog(cursor, view, emptyList())
            assertEquals(PIN, empty.current.value)
            assertNull(cursor.fullSection)
            assertFalse(empty.focusFavorite("stale"))
        }
    }

    @Test fun jumpToHiddenOriginalSelectsItAndBackRestoresEvenAnExpandedFavorite() {
        val data = volume(usb, files.take(6) + folder("outer", listOf(folder("inner", files.drop(6)))))
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val nav = catalog(cursor, view, volume = data)
            val link = favorites[6]
            assertTrue(nav.focusFavorite(link.id))
            assertFalse(nav.jumpToEntry(usb, listOf("outer"), "m9", link.id))
            assertFalse(nav.jumpToFolder(usb, listOf("missing"), link.id))
            assertSame(link, nav.selectedFavorite())
            assertTrue(cursor.paths.isEmpty())
            assertTrue(nav.jumpToEntry(usb, listOf("outer", "inner"), "m9", link.id))
            assertEquals(item(usb, "m9"), nav.current.value)
            assertTrue(nav.structure.file(item(usb, "outer"))!!.expanded)
            val returned = catalog(cursor, view, volume = data)
            returned.goBack()
            assertSame(link, returned.selectedFavorite())
            assertTrue(cursor.paths.isEmpty())
            assertTrue(moreKey(usb) in returned.structure.nav)
            assertEquals(FAVORITES_SECTION, cursor.fullSection)
        }
    }

    @Test fun nestedFolderBackFirstClosesChildThenReturnsToFavorite() {
        for (id in listOf(usb, share, playlist)) {
            val root = folder("root", listOf(folder("nested", files.take(2))))
            val data = volume(id, files.drop(2) + root)
            val nav = catalog(HomeCursor(), SectionView.STRIP, volume = data)
            val origin = favorites[1]
            assertTrue(nav.focusFavorite(origin.id))
            assertTrue(nav.jumpToFolder(id, listOf("root"), origin.id))
            assertEquals(item(id, "nested"), nav.current.value)
            nav.expand(nav.structure.file(nav.current.value)!!)
            assertEquals(item(id, "m0"), nav.current.value)
            nav.goBack()
            assertEquals(item(id, "nested"), nav.current.value)
            nav.goBack()
            assertSame(origin, nav.selectedFavorite())
        }
    }

    @Test fun asynchronousShareLoadingRetainsReturnPointAndReleasesFolderOnBack() {
        val cursor = HomeCursor()
        val events = mutableListOf<Boolean>()
        val pending = folder("root", emptyList()).copy(status = VolumeStatus.SCANNING)
        val nav = catalog(cursor, SectionView.COMPACT, volume = volume(share, listOf(pending))) { _, open -> events.add(open) }
        val origin = favorites[2]
        assertTrue(nav.focusFavorite(origin.id))
        assertTrue(nav.jumpToFolder(share, listOf("root"), origin.id))
        assertEquals(Item.statusKey(share, "root"), nav.current.value)
        val ready = catalog(cursor, SectionView.COMPACT, volume = volume(share, listOf(folder("root", files)))) {
            _, open -> events.add(open)
        }
        assertEquals(item(share, "m0"), ready.current.value)
        ready.goBack()
        assertSame(origin, ready.selectedFavorite())
        assertEquals(listOf(true, false), events)
    }

    @Test fun jumpToProgramBeyondLimitResolvesPublisherKeyAndReturns() {
        val nav = catalog(HomeCursor(), SectionView.COMPACT)
        val link = favorites.last()
        assertTrue(nav.focusFavorite(link.id))
        assertFalse(nav.jumpToEntry(feed, emptyList(), "missing", link.id))
        assertTrue(nav.jumpToEntry(feed, emptyList(), channel.cards[7].key, link.id))
        assertSame(channel.cards[7], nav.structure.program(nav.current.value)?.card)
        nav.goBack()
        assertSame(link, nav.selectedFavorite())
        assertTrue(moreKey(feed) in nav.structure.nav)
    }

    @Test fun hidingLastVisibleItemSelectsNextClippedSiblingOrPredecessorAtEnd() {
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val nav = catalog(cursor, view)
            nav.choose(item(usb, "m2"))
            val remaining = files - files[2]
            val clipped = catalog(cursor, view, volume = volume(usb, remaining))
            assertEquals(item(usb, "m3"), clipped.current.value)
            assertTrue(clipped.expandSection(moreKey(usb)))
            clipped.choose(item(usb, "m11"))
            val last = catalog(cursor, view, volume = volume(usb, remaining.dropLast(1)))
            assertEquals(item(usb, "m10"), last.current.value)
            last.choose(last.structure.programKey(feed, 2)!!)
            val feedNext = catalog(cursor, view, feedData = channel.copy(cards = channel.cards - channel.cards[2]))
            assertSame(channel.cards[3], feedNext.structure.program(feedNext.current.value)?.card)
        }
    }

    @Test fun hidingAnOnlyChildAlsoRemovesItsEmptyAncestorsAndKeepsTheNextNeighbour() {
        val nested = folder("album", listOf(folder("day", listOf(files.last()))))
        val entries = files.take(2) + nested + files.drop(2).dropLast(1)
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val nav = catalog(cursor, view, volume = volume(usb, entries))
            nav.choose(item(usb, "album"))
            nav.expand(nav.structure.file(nav.current.value)!!)
            nav.expand(nav.structure.file(nav.current.value)!!)
            assertEquals(item(usb, "m11"), nav.current.value)
            val changed = catalog(cursor, view, volume = volume(usb, entries - nested))
            assertEquals(item(usb, "m2"), changed.current.value)
            assertTrue(cursor.paths.isEmpty())
            assertTrue(moreKey(usb) in changed.structure.nav)
        }
    }
}
