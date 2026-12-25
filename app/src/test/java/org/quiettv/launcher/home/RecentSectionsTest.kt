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
import org.quiettv.launcher.prefs.RECENT_SECTION
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class RecentSectionsTest {
    private val feed = "channel:demo:row:1"
    private val cards = List(10) { ChannelCard("card$it", "Show $it", "org.example.demo",
        posterArtUri = "https://example.org/$it") }
    private val programs = listOf(AppChannel(feed, "Shows", cards))
    private fun program(i: Int, state: FavoriteState = FavoriteState.READY) =
        FavoriteItem("fav:$i", cards[i].title, FavoriteKind.CARD, state, channel = feed, card = cards[i])
    private val history = cards.indices.map { program(it) }
    private val order = listOf(RECENT_SECTION, FAVORITES_SECTION, feed)

    private fun sections(
        entries: List<FavoriteItem> = history,
        prefs: SectionSettings = SectionSettings(order),
        channels: List<AppChannel> = programs,
        volumes: List<Volume> = emptyList(),
        full: String? = null,
    ) = Sections(history.take(1), null, volumes, emptyMap(), 3, Access.FULL, prefs,
        channels = channels, fullSection = full, recent = entries)

    @Test fun recentIsOptionalOrderedAndUsesSeparateIdentityEvenForTheSameFavorite() {
        val empty = sections(emptyList())
        assertFalse(empty.rows.any { it.sectionId == RECENT_SECTION })
        assertEquals(empty.start, empty.recentAt("gone", 8))
        val s = sections()
        assertTrue(s.rows[1] === SectionRow.RecentHeading)
        assertEquals(recentKey(history.first().id), s.start)
        assertEquals(3, s.strips.getValue(RECENT_SECTION).columns)
        val favorite = favoriteKey(history.first().id)
        assertNotEquals(favorite, s.start)
        assertSame(history.first(), s.favorite(favorite))
        assertSame(history.first(), s.recent(s.start))
        assertNull(s.recent(favorite))
        assertNull(s.favorite(s.start))
        assertNull(s.file(s.start))
        assertNull(s.program(s.start))
        assertEquals(recentKey(history.last().id), s.recentAt("gone", 999))
        assertEquals(s.start, s.recentAt("gone", -1))
        val moved = sections(prefs = SectionSettings(order.reversed()))
        assertTrue(moved.rows.last() is SectionRow.Recent)
    }

    @Test fun allPresentationsLimitOnlyTheRecentSectionAndKeepTheFirstHiddenTarget() {
        for (view in SectionView.entries) {
            val prefs = SectionSettings(order).withView(RECENT_SECTION, view).withLimit(RECENT_SECTION, 3)
            val s = sections(prefs = prefs)
            val rows = s.rows.filterIsInstance<SectionRow.Recent>()
            val action = moreKey(RECENT_SECTION)
            val target = recentKey(history[3].id)
            assertEquals(history.take(3).map { recentKey(it.id) } + action, rows.flatMap { it.keys })
            assertEquals(target, s.revealTarget(action))
            assertEquals(target, s.recentAt(history[3].id, 1))
            assertNull(s.recent(action))
            assertNull(s.recent(target))
            assertTrue(rows.all { !it.thumbnails })
            assertTrue(s.opacity(recentKey(history[2].id), s.start) < 1f)
            assertEquals(1f, s.opacity(s.start, s.start), 0f)
            val expanded = sections(prefs = prefs, full = RECENT_SECTION)
            assertFalse(action in expanded.nav)
            assertSame(history[3], expanded.recent(target))
            assertEquals(history, expanded.rows.filterIsInstance<SectionRow.Recent>()
                .flatMap { row -> row.items.map { it.item } })
        }
    }

    @Test fun compactLoadsOnlySixVisibleEnabledPostersAndSkipsUnavailableOrDisabledSources() {
        val prefs = SectionSettings(order).withView(RECENT_SECTION, SectionView.COMPACT)
        fun cards(s: Sections): Pair<List<CatalogTile>, Set<String>> {
            val layout = CatalogLayout(s, RowGeometry(1f, 1f, 3, false))
            return CatalogFrame(layout, 0, 800).visibleThumbnails(s.start)
        }
        assertTrue(cards(sections(prefs = prefs)).first.isEmpty())
        val previews = prefs.toggleThumbnails(RECENT_SECTION)
        val (visible, posters) = cards(sections(prefs = previews))
        assertEquals(history.take(6).map { recentKey(it.id) }, visible.map { it.key })
        assertEquals(visible.map { it.key }.toSet(), posters)
        assertTrue(cards(sections(prefs = previews, channels = emptyList())).first.isEmpty())
        val mixed = listOf(program(0, FavoriteState.OFFLINE), program(1, FavoriteState.UNLOADED), program(2))
        val hidden = listOf(AppChannel(feed, "Shows", this.cards.take(2)))
        assertTrue(cards(sections(mixed, previews, hidden)).first.isEmpty())
        assertEquals(listOf(recentKey(mixed[2].id)), cards(sections(mixed, previews)).first.map { it.key })
    }

    @Test fun folderAndFilteredOrDetachedFilesHaveNoArtworkSource() {
        val disk = "usb:test"
        val file = Entry("episode", "Episode", Kind.VIDEO)
        val other = Entry("other", "Other", Kind.AUDIO)
        val branch = Entry("folder", "Shows", Kind.FOLDER, children = listOf(file, other))
        val volume = Volume(disk, "Disk", VolumeStatus.READY, listOf(branch))
        val folder = FavoriteItem("folder", "Shows", FavoriteKind.FOLDER, volume = disk, entry = branch)
        val movie = FavoriteItem("episode", "Episode", FavoriteKind.VIDEO, volume = disk, entry = file,
            parents = listOf(branch.id), siblings = branch.children)
        fun artwork(vararg volumes: Volume) =
            sections(listOf(folder, movie), volumes = volumes.toList()).rows.filterIsInstance<SectionRow.Recent>()
                .flatMap { row -> row.items.map { it.artwork } }
        assertNull(artwork(volume)[0])
        assertSame(file, (artwork(volume)[1] as Item).entry)
        assertNull(artwork()[1])
        assertNull(artwork(volume.copy(status = VolumeStatus.NO_ACCESS))[1])
        assertNull(artwork(volume.copy(entries = listOf(branch.copy(children = listOf(other)))))[1])
    }
}
