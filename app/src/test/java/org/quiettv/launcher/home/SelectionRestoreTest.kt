package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.prefs.*

class SelectionRestoreTest {
    private val source = "usb:test"
    private val links = List(5) { FavoriteItem("file-$it", "Same title") }
    private val keys = listOf(FAVORITES_SECTION, RECENT_SECTION)

    private fun nav(cursor: HomeCursor, view: SectionView, items: List<FavoriteItem>, limit: Int): CatalogNavigator {
        val settings = SectionSettings(
            order = keys + source,
            views = (keys + source).associateWith { view },
            limits = (keys + source).associateWith { limit },
        )
        val files = items.map { Entry(it.id, it.title, Kind.VIDEO) }
        val disk = Volume(source, "Sample", VolumeStatus.READY, files)
        return CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false)) { paths, full ->
            Sections(items, null, listOf(disk), paths, 3, Access.FULL, settings, fullSection = full, recent = items)
        }.apply { refresh() }
    }

    private fun key(section: String, link: FavoriteItem) =
        if (section == RECENT_SECTION) recentKey(link.id) else favoriteKey(link.id)

    @Test fun reorderedOrReplacedShortcutOpensOnlyItsOwnClippedSection() {
        for (view in SectionView.entries) for (id in keys) {
            val cursor = HomeCursor()
            val active = links[1]
            nav(cursor, view, links, 2).choose(key(id, active))
            val reordered = links.reversed()
            val restored = nav(cursor, view, reordered, 2)
            assertEquals(key(id, active), restored.current.value)
            assertEquals(id, cursor.fullSection)
            assertTrue(moreKey(keys.single { it != id }) in restored.structure.nav)
            restored.choose(SETTINGS)
            assertNull(cursor.fullSection)
            assertFalse(key(id, active) in restored.structure.nav)

            // With a shorter preview the successor at the old index may itself be clipped.
            nav(cursor, view, links, 5).choose(key(id, links[2]))
            val removed = nav(cursor, view, links - links[2], 1)
            assertEquals(key(id, links[3]), removed.current.value)
            assertEquals(id, cursor.fullSection)
            val shortened = nav(cursor, view, links.take(1), 1)
            assertEquals(key(id, links.first()), shortened.current.value)
            assertNull(cursor.fullSection)
            val empty = nav(cursor, view, emptyList(), 1)
            assertEquals(PIN, empty.current.value)
            assertNull(cursor.fullSection)
        }
    }

    @Test fun ordinaryFileUsesItsOwnIdentityAndDoesNotExpandAClippedReplacement() {
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val id = Item.keyOf(source, links[2].id)
            nav(cursor, view, links, 5).choose(id)
            val restored = nav(cursor, view, links.reversed(), 1)
            assertEquals(id, restored.current.value)
            assertEquals(source, cursor.fullSection)
            assertTrue(keys.all { moreKey(it) in restored.structure.nav })

            val second = HomeCursor()
            nav(second, view, links, 5).choose(id)
            val missing = nav(second, view, links - links[2], 1)
            assertNull(second.fullSection)
            assertEquals(Item.keyOf(source, links.first().id), missing.current.value)
        }
    }
}
