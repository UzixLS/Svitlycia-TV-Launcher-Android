package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.*
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.prefs.*

class RecentNavigationTest {
    private val source = "usb:test"
    private val file = Entry("episode", "Episode", Kind.VIDEO)
    private val nested = Entry("inside", "Folder", Kind.FOLDER, children = listOf(file))
    private val outer = Entry("parent", "Series", Kind.FOLDER, children = listOf(nested))
    private val disk = Volume(source, "Disk", VolumeStatus.READY,
        List(17) { Entry("sample$it", "Sample", Kind.VIDEO) } + outer)
    private val links = listOf(
        FavoriteItem("folder", "Series", FavoriteKind.FOLDER),
        FavoriteItem("same", "Episode", FavoriteKind.VIDEO),
    )
    private val fileKey = Item.keyOf(source, file.id)
    private val parents = listOf(outer.id, nested.id)

    private fun nav(view: SectionView, visible: Boolean = true): CatalogNavigator {
        val prefs = SectionSettings(
            order = listOf(FAVORITES_SECTION, RECENT_SECTION, source),
            views = mapOf(RECENT_SECTION to view, source to view),
            limits = mapOf(RECENT_SECTION to 1, source to 2),
        )
        return CatalogNavigator(HomeCursor(), RowGeometry(1f, 1f, 3, false)) { expanded, full ->
            Sections(listOf(links.last()), null, listOf(disk), expanded, 3, Access.FULL, prefs,
                fullSection = full, recent = if (visible) links else emptyList())
        }.apply { refresh() }
    }

    @Test fun visibleRowReopensNestedPathAndReturnsToRecentInsteadOfSameFavorite() {
        for (view in SectionView.entries) {
            val nav = nav(view)
            assertFalse(fileKey in nav.structure.nav)
            assertTrue(nav.expandSection(moreKey(RECENT_SECTION)))
            assertEquals(recentKey("same"), nav.current.value)
            assertTrue(nav.jumpToEntry(source, parents, file.id, "same", ShortcutOrigin.RECENT))
            assertEquals(fileKey, nav.current.value)
            assertTrue(nav.structure.file(Item.keyOf(source, nested.id))!!.expanded)
            nav.back { fail("Unexpected launcher exit") }
            assertEquals(recentKey("same"), nav.current.value)
            assertFalse(fileKey in nav.structure.nav)
        }
    }

    @Test fun hiddenHistoryMenuRestoresItsRowAndTheUnderlyingHeader() {
        for (view in SectionView.entries) {
            val nav = nav(view, visible = false)
            nav.choose(SETTINGS)
            assertTrue(nav.jumpToEntry(source, parents, file.id, "same", ShortcutOrigin.MENU))
            assertEquals(fileKey, nav.current.value)
            var selected = ""
            nav.back({ selected = it }) { fail("Unexpected launcher exit") }
            assertEquals("same", selected)
            assertEquals(SETTINGS, nav.current.value)
            assertTrue(nav.structure.recent.isEmpty())
            assertFalse(fileKey in nav.structure.nav)
        }
    }

    @Test fun hiddenHistoryMenuRestoresTheOriginalExpandedDirectory() {
        val nav = nav(SectionView.LIST, visible = false)
        assertTrue(nav.expandSection(moreKey(source)))
        nav.choose(Item.keyOf(source, outer.id))
        nav.expand(requireNotNull(nav.structure.file(nav.current.value)))
        val saved = nav.current.value
        assertTrue(nav.jumpToEntry(source, parents, file.id, "same", ShortcutOrigin.MENU))
        assertEquals(fileKey, nav.current.value)
        nav.back({ assertEquals("same", it) }) { fail() }
        assertEquals(saved, nav.current.value)
        assertTrue(nav.structure.file(Item.keyOf(source, outer.id))!!.expanded)
        assertFalse(nav.structure.file(Item.keyOf(source, nested.id))!!.expanded)
    }

    @Test fun folderAndNestedBackRestoreTheOriginalRecentPosition() {
        val nav = nav(SectionView.TILES)
        nav.choose(recentKey("folder"))
        assertTrue(nav.jumpToFolder(source, listOf(outer.id), "folder", ShortcutOrigin.RECENT))
        val inside = Item.keyOf(source, nested.id)
        assertEquals(inside, nav.current.value)
        nav.expand(requireNotNull(nav.structure.file(inside)))
        assertEquals(fileKey, nav.current.value)
        nav.back { fail() }
        assertEquals(inside, nav.current.value)
        nav.back { fail() }
        assertEquals(recentKey("folder"), nav.current.value)
    }

    @Test fun disappearedTargetsDoNotStealTheSourceCursor() {
        val nav = nav(SectionView.COMPACT)
        nav.choose(recentKey("folder"))
        assertFalse(nav.jumpToEntry("usb:absent", parents, file.id, "folder", ShortcutOrigin.RECENT))
        assertFalse(nav.jumpToEntry(source, parents, "missing", "folder", ShortcutOrigin.RECENT))
        assertEquals(recentKey("folder"), nav.current.value)
    }
}
