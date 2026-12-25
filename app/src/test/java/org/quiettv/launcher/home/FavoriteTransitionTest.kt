package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.favorites.FavoriteKind
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class FavoriteTransitionTest {
    private val share = "smb:test"
    private val shortcut = FavoriteItem("fav:folder", "Season", FavoriteKind.FOLDER)
    private val bookmarks = List(4) { FavoriteItem("app$it", "App $it") } + shortcut
    private val path = listOf("series", "season")
    private fun key(id: String) = Item.keyOf(share, id)
    private fun movie(id: String) = Entry(id, id, Kind.VIDEO)
    private fun folder(id: String, children: List<Entry>) = Entry(id, id, Kind.FOLDER, children = children)
    private val episodes = listOf(movie("first"), folder("bonus", listOf(movie("extra")))) +
        List(33) { movie("episode$it") }
    private val series = folder("series", listOf(folder("season", episodes)))
    private val target = Volume(share, "Share", VolumeStatus.READY, listOf(movie("other"), series))
    private val intervening = Volume("usb:abc", "Disk", VolumeStatus.READY, List(3000) { movie("film$it") })

    private fun navigator(view: SectionView, reverse: Boolean, limited: Boolean): CatalogNavigator {
        val sections = listOf(FAVORITES_SECTION, intervening.id, share)
        val settings = SectionSettings(
            order = if (reverse) sections.reversed() else sections,
            views = mapOf(FAVORITES_SECTION to SectionView.TILES, intervening.id to SectionView.LIST, share to view),
            limits = if (limited) mapOf(FAVORITES_SECTION to 2, share to 1) else emptyMap(),
        )
        return CatalogNavigator(HomeCursor(), RowGeometry(1.5f, 1f, 3, false)) { expanded, full ->
            Sections(bookmarks, null, listOf(intervening, target), expanded, 3, Access.FULL, settings,
                fullSection = full)
        }.apply {
            refresh()
            assertTrue(focusFavorite(shortcut.id))
            frame.fraction = 1f
        }
    }

    private fun assertHandoff(nav: CatalogNavigator, key: String, direction: Int) {
        val frame = nav.frame
        assertEquals(key, nav.current.value)
        assertTrue(frame.shortcutTransition)
        assertNull(frame.anchor)
        assertEquals(110, frame.duration)
        assertEquals(0f, frame.fraction, 0f)
        val destination = frame.layout.visible(frame.origin, frame.viewport, frame.offsets)
        val onScreen = destination.filter { it.y < frame.viewport && it.y + it.height > 0 }
        assertEquals(onScreen.map { it.key }, frame.cells.map { it.cell.key })
        assertTrue(frame.cells.any { it.cell.row === nav.structure.row(key) })
        val distance = direction * 7f * frame.layout.geometry.density
        for (t in listOf(0f, .32f, .7f, 1f)) {
            assertEquals(key, frame.highlighted(key, t))
            for (move in frame.cells) {
                assertFalse(move.leaving)
                assertEquals(1f, move.alpha(t), 0f)
                assertEquals(CellClip.FULL, move.clip(t))
                assertEquals(move.cell.column, move.x(t), 0f)
                assertEquals(move.cell.y + distance * (1f - t), move.y(t), .001f)
            }
        }
    }

    @Test fun directJumpAndImmediateBackUseOnlyDestinationCellsInEitherSectionOrder() {
        for (reverse in listOf(false, true)) for (view in SectionView.entries) {
            for (limited in listOf(false, true)) {
                val nav = navigator(view, reverse, limited)
                val direction = if (reverse) -1 else 1
                assertTrue(nav.jumpToFolder(share, path, shortcut.id))
                assertHandoff(nav, key("first"), direction)
                // No clock tick in between. Back must not replay or retain the outgoing folder.
                nav.back { fail("Unexpected launcher exit") }
                assertHandoff(nav, favoriteKey(shortcut.id), -direction)
            }
        }
    }

    @Test fun locatingAnEntryWithAnUnchangedLayoutAlsoSkipsIntermediateRows() {
        val nav = navigator(SectionView.LIST, reverse = false, limited = false)
        val original = nav.frame.layout
        assertTrue(nav.jumpToEntry(share, emptyList(), "other", shortcut.id))
        assertSame(original, nav.frame.layout)
        assertHandoff(nav, key("other"), 1)
        nav.frame.fraction = 1f
        val still = nav.frame
        assertTrue(nav.jumpToEntry(share, emptyList(), "other", shortcut.id))
        assertSame(still, nav.frame)
        nav.back { fail("Unexpected launcher exit") }
        assertHandoff(nav, favoriteKey(shortcut.id), -1)
    }

    @Test fun nearSectionStartAVisitNeverShowsThePreviousExpandButtonEvenOnTheFirstFrame() {
        val cursor = HomeCursor()
        val geometry = RowGeometry(1f, 1f, 3, true)
        val root = Volume(share, "Share", VolumeStatus.READY, listOf(folder("season", episodes)))
        val options = SectionSettings(
            order = listOf(FAVORITES_SECTION, intervening.id, share),
            limits = mapOf(intervening.id to 5),
            views = mapOf(share to SectionView.LIST),
        )
        fun build() = CatalogNavigator(cursor, geometry) { expanded, full ->
            Sections(bookmarks, null, listOf(intervening, root), expanded, 3, Access.FULL, options,
                fullSection = full)
        }
        val nav = build()
        nav.refresh()
        assertTrue(nav.focusFavorite(shortcut.id))
        assertTrue(nav.jumpToFolder(share, listOf("season"), shortcut.id))
        val frame = nav.frame
        val heading = requireNotNull(frame.layout.locate("drive:$share"))
        val row = requireNotNull(frame.layout.locate(key("first"))).row
        assertTrue(frame.layout.centeredOrigin(row, frame.viewport) < frame.layout.top(heading.row))
        assertEquals(frame.layout.top(heading.row), frame.origin)
        assertTrue(frame.cells.all { it.cell.row.sectionId == share })
        // A metadata refresh must not cause another vertical jump.
        val refreshed = build()
        refreshed.refresh()
        assertEquals(frame.origin, refreshed.frame.origin)
        refreshed.back { fail("Unexpected launcher exit") }
        assertEquals(favoriteKey(shortcut.id), refreshed.current.value)
    }

    @Test fun childFolderStillUsesNormalRevealAndBackClosesOneLevelFirst() {
        val nav = navigator(SectionView.TILES, reverse = false, limited = true)
        assertTrue(nav.jumpToFolder(share, path, shortcut.id))
        nav.frame.fraction = 1f
        nav.choose(key("bonus"))
        nav.expand(requireNotNull(nav.structure.file(nav.current.value)))
        assertFalse(nav.frame.shortcutTransition)
        assertEquals(key("bonus"), nav.frame.anchor)
        assertEquals(key("extra"), nav.current.value)
        nav.back { fail("Unexpected launcher exit") }
        assertFalse(nav.frame.shortcutTransition)
        assertEquals(key("bonus"), nav.frame.anchor)
        assertEquals(key("bonus"), nav.current.value)
        nav.back { fail("Unexpected launcher exit") }
        assertHandoff(nav, favoriteKey(shortcut.id), -1)
    }
}
