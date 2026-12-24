package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.*
import org.quiettv.launcher.prefs.Preferences

class NavigationTest {
    private fun file(id: String, kind: Kind = Kind.VIDEO) = Entry(id, id, kind)
    private fun folder(id: String, vararg files: Entry) = Entry(id, id, Kind.FOLDER, children = files.toList())
    private fun volume(vararg files: Entry) = Volume("disk", "Disk", VolumeStatus.READY, files.toList())

    @Test fun folderIsInsertedIntoTheFlatFlowAndDoesNotMoveItsHeader() {
        val root = volume(folder("A", file("A/a")), folder("B", file("B/b")), folder("C", file("C/c")))
        val before = Catalog.items(root, emptyList())
        val (branch, focus) = before[1].toggle()
        val open = Catalog.items(root, branch)
        assertEquals(before[1].key, open[1].key)
        assertTrue(open[2].close)
        assertEquals(focus, open[3].key)
        assertEquals(before[2].key, open[4].key)
        assertEquals(emptyList<String>() to before[1].key, open[2].toggle())
        val next = Catalog.items(root, open[4].toggle().first)
        assertEquals(listOf("A", "B", "C", "C", "C/c"), next.map { it.entry.id })
    }

    @Test fun nestedBackRestoresParentOnly() {
        val root = volume(folder("A", folder("A/B", file("A/B/c"))))
        val cells = Catalog.items(root, listOf("A", "A/B"))
        assertEquals(listOf("A", "A/B"), cells.last().parents)
        assertEquals(listOf("A") to cells[2].key, cells[3].toggle())
    }

    @Test fun pageAndHorizontalStepPreserveLogicalOrderInLargeFolders() {
        val root = volume(*Array(10_000) { file(it.toString()) })
        val grid = Sections(emptyList(), null, listOf(root), emptyMap(), 3, Access.FULL)
        val nav = grid.nav
        fun cell(i: Int) = Item.keyOf("disk", i.toString())
        assertEquals(cell(3), nav.move(cell(2), 1, 0, true))
        assertEquals(cell(2), nav.move(cell(3), -1, 0, true))
        assertEquals(cell(9999), nav.move(cell(9998), 0, 1))
        assertEquals(cell(9998), nav.move(cell(9999), 0, -1, preferredColumn = 2))
        assertEquals(cell(720), nav.move(cell(660), 0, 20))
        assertEquals(cell(9999), nav.move(cell(9999), 1, 0, true))
    }

    @Test fun aTrackQueueNeverIncludesChildFoldersOrOtherKinds() {
        val root = volume(folder("shows", file("shows/a", Kind.AUDIO)), file("v"), file("p", Kind.PHOTO),
            file("a", Kind.AUDIO), file("b", Kind.AUDIO), file("c", Kind.AUDIO))
        val cells = Catalog.items(root, emptyList())
        assertEquals(1, cells[1].queue().items.size)
        val q = cells[4].queue()
        assertEquals(listOf("b", "c"), q.items.drop(q.startIndex).map { it.id })
    }

    @Test fun filteringNeverHidesAnAccessErrorAsAnEmptyDrive() {
        val a = volume(folder("music", file("a", Kind.AUDIO)))
        val blocked = a.copy(id = "another", status = VolumeStatus.NO_ACCESS, entries = emptyList())
        val filtered = Catalog.visible(listOf(a), emptySet(), setOf(Kind.VIDEO))
        assertEquals(VolumeStatus.EMPTY, filtered.single().status)
        assertTrue(filtered.single().entries.isEmpty())
        assertEquals(blocked, Catalog.visible(listOf(a, blocked), emptySet(), setOf(Kind.VIDEO)).single())
        assertTrue(Catalog.visible(listOf(a), setOf(a.id), Kind.entries.toSet()).isEmpty())
    }

    @Test fun favoritesAreLocalOrderedAndUnique() {
        val empty = Preferences()
        assertTrue(empty.favorites.isEmpty())
        val pinned = empty.toggleFavorite("alpha").toggleFavorite("beta").reorder("beta", -1)
        assertEquals(listOf("beta", "alpha"), pinned.favorites)
        assertEquals(pinned, pinned.reorder("beta", -1))
        assertEquals(listOf("alpha"), pinned.toggleFavorite("beta").favorites)
    }
}
