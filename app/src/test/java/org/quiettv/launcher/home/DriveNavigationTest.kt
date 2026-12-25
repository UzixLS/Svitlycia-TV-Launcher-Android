package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus

class DriveNavigationTest {
    private fun file(id: String) = Entry(id, id, Kind.VIDEO)
    private fun folder(id: String, vararg children: Entry) =
        Entry(id, id, Kind.FOLDER, children = children.toList())

    private fun drive(id: String, vararg entries: Entry) =
        Volume(id, "Archive", VolumeStatus.READY, entries.toList())

    private fun key(id: String, drive: String = "d") = Item.keyOf(drive, id)

    private fun sections(
        vararg drives: Volume,
        open: Map<String, List<String>> = emptyMap(),
        columns: Int = 3,
        access: Access = Access.FULL,
    ) = Sections(emptyList(), null, drives.toList(), open, columns, access)

    @Test fun headingsHaveUniqueLayoutKeysAndNoActions() {
        val sections = sections(drive("a", file("same")), drive("b", file("same")))
        val headings = sections.rows.filterIsInstance<SectionRow.Drive>()
        assertEquals(2, headings.size)
        assertTrue(headings.all { it.keys.isEmpty() && it.lazyKey !in sections.nav })
        assertEquals(sections.rows.size, sections.rows.map { it.lazyKey }.distinct().size)
        val a = key("same", "a")
        val b = key("same", "b")
        assertEquals(a, sections.nav.move(sections.start, 0, 1))
        assertEquals(sections.start, sections.nav.move(a, 0, -1))
        assertEquals(b, sections.nav.move(a, 0, 1))
        assertEquals(a, sections.nav.move(b, 0, -1))
        assertEquals(a, sections.nav.move(a, 1, 0, wrapRows = true))
        assertEquals(b, sections.nav.move(b, -1, 0, wrapRows = true))
        assertEquals(a, sections.file(a)?.key)
        assertEquals(b, sections.file(b)?.key)
    }

    @Test fun downFromAnyFavoriteSelectsTheFirstEntryAndSkipsTheHeading() {
        val nav = Navigation(
            listOf(listOf("app:a", "app:b", "app:c"), emptyList(), listOf("0", "1", "2"), listOf("3", "4")),
        )
        assertEquals("0", nav.move("app:c", 0, 1, preferredColumn = 2))
        assertEquals(Cell(2, 0), nav.locate("0"))
        assertEquals("app:c", nav.move("2", 0, -1))
        assertEquals("0", nav.move("app:b", 0, 2, preferredColumn = 1))
        assertEquals("4", nav.move("2", 0, 1))
        assertEquals("2", nav.move("4", 0, -1, preferredColumn = 2))
    }

    @Test fun backOutsideAFolderIgnoresExpandedChildrenAndOtherDrives() {
        val a = drive("a", folder("folder", file("folder/child")), file("first"), file("second"))
        val b = drive("b", folder("folder", file("folder/child")), file("first"), file("second"))
        val sections = sections(a, b, open = mapOf("a" to listOf("folder"), "b" to listOf("folder")))
        val firstOnB = BackTarget.DriveStart(key("folder", "b"))
        assertEquals(firstOnB, sections.back(key("second", "b")))
        assertEquals(firstOnB, sections.back(key("first", "b")))
        assertEquals(BackTarget.Top, sections.back(key("folder", "b")))
        assertEquals(BackTarget.AtStart, sections.back(sections.start))
        assertEquals(BackTarget.Top, sections.back(NOTIFY))
        assertEquals(BackTarget.Top, sections.back(SETTINGS))
        assertEquals(BackTarget.Top, sections.back("disconnected"))
    }

    @Test fun headerHasOnlyNotificationsAndQuickMenuInVisualOrder() {
        val sections = sections()
        val nav = sections.nav
        assertEquals(listOf(NOTIFY, SETTINGS), SectionRow.Header.keys)
        assertFalse("apps" in nav)
        assertEquals(NOTIFY, nav.move(sections.start, 0, -1))
        assertEquals(NOTIFY, nav.move(NOTIFY, -1, 0))
        assertEquals(SETTINGS, nav.move(NOTIFY, 1, 0))
        assertEquals(SETTINGS, nav.move(SETTINGS, 1, 0))
        assertEquals(sections.start, nav.move(SETTINGS, 0, 1))
    }

    @Test fun backOnAChildOrCloseCellClosesOnlyItsEnclosingFolder() {
        val volume = drive("d", folder("A", folder("A/B", file("A/B/one")), file("A/two")))
        val open = mapOf("d" to listOf("A", "A/B"))
        for (columns in listOf(1, 3, 5)) {
            val model = sections(volume, open = open, columns = columns)
            val child = model.back(key("A/B/one")) as BackTarget.Collapse
            assertEquals(key("A/B"), child.folder.key)
            assertEquals(listOf("A") to key("A/B"), child.folder.toggle())
            val close = model.rows.filterIsInstance<SectionRow.Files>().flatMap { it.items }
                .single { it.close && it.entry.id == "A/B" }
            assertEquals(child, model.back(close.key))
            val parent = model.back(key("A/two")) as BackTarget.Collapse
            assertEquals(emptyList<String>() to key("A"), parent.folder.toggle())
        }
    }

    @Test fun rootWithFoldersOnlyGoesToFirstFolderThenFavorites() {
        val volume = drive("d", folder("A", file("A/one")), folder("B", file("B/two")))
        val model = sections(volume, open = mapOf("d" to listOf("B")))
        assertEquals(BackTarget.DriveStart(key("A")), model.back(key("B")))
        assertEquals(BackTarget.Top, model.back(key("A")))
    }

    @Test fun firstChildFallbackIsSeparateFromFirstDirectFile() {
        val nested = Array(450) { folder("A/$it", file("A/$it/nested")) }
        val root = drive("d", folder("A", *nested, file("A/direct")), folder("B", folder("B/1", file("B/1/file"))))
        val first = Catalog.items(root, emptyList())
        assertEquals(key("A/0"), first[0].toggle().second)
        assertEquals(key("A/direct"), first[0].firstChildFileKey())
        assertNull(first[1].firstChildFileKey())
        assertEquals(key("B/1"), first[1].toggle().second)
    }

    @Test fun anUnavailableOrEmptyDriveAlwaysHasAnActionInsteadOfAnOrphanHeading() {
        val empty = drive("d")
        val denied = empty.copy(status = VolumeStatus.NO_ACCESS)
        val access = sections(denied, access = Access.PARTIAL)
        assertEquals(ACCESS, access.nav.move(access.start, 0, 1))
        assertTrue(access.rows.none { it is SectionRow.Drive })
        val model = sections(empty)
        val status = model.nav.move(model.start, 0, 1)
        assertEquals(VolumeStatus.EMPTY, (model.row(status) as SectionRow.Message).status)
        assertEquals(BackTarget.Top, model.back(status))
    }

    @Test fun largeListsReuseUnchangedBranchesAndKeepDistinctKeysForLongTitles() {
        val folder = folder("A", file("A/1"))
        val title = "Очень длинное название ".repeat(10)
        val entries = List(12_000) { Entry("$it", "$title$it", Kind.VIDEO) }
        val root = drive("d", folder).copy(entries = listOf(folder) + entries)
        val visible = Catalog.visible(listOf(root), emptySet(), setOf(Kind.VIDEO)).single()
        assertSame(root, visible)
        val model = sections(visible, columns = 1)
        assertSame(entries.last(), model.file(key("11999"))?.entry)
        assertEquals(key("0"), model.nav.move(key("11999"), 0, -11_999))
        assertEquals(BackTarget.DriveStart(key("A")), model.back(key("11999")))
        val mixed = root.copy(entries = root.entries + Entry("other", "Other", Kind.OTHER))
        val filtered = Catalog.visible(listOf(mixed), emptySet(), setOf(Kind.VIDEO)).single()
        assertSame(folder, filtered.entries.first())
        assertEquals(root.entries.size, filtered.entries.size)
    }
}
