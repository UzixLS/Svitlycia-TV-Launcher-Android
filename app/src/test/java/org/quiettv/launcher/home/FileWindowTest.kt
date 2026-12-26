package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class FileWindowTest {
    private val source = "usb:test"
    private val smb = "smb:test"
    private val file = Entry("episode", "Episode", Kind.VIDEO)
    private val folder = Entry("folder", "Folder", Kind.FOLDER, children = listOf(file))
    private val disk = Volume(source, "Drive", VolumeStatus.READY, listOf(folder, file.copy(id = "movie")))
    private val share = Volume(smb, "Network", VolumeStatus.READY, listOf(folder))
    private val key = Item.keyOf(source, folder.id)

    private fun sections(
        previous: Sections? = null, volumes: List<Volume> = listOf(disk, share),
        open: String? = null, limit: Int? = null, view: SectionView = SectionView.LIST,
    ) = Sections(
        emptyList(), null, volumes, open?.let { mapOf(it to listOf(folder.id)) }.orEmpty(), 3, Access.FULL,
        SectionSettings(views = mapOf(source to view), limits = limit?.let { mapOf(source to it) }.orEmpty()),
        previous = previous,
    )

    @Test fun changingAnotherVolumePreservesFileIdentityButRecomputesPositions() {
        val old = sections()
        val reordered = sections(old, listOf(share, disk.copy(title = "Other name")), open = smb, view = SectionView.COMPACT)
        assertSame(old.file(key), reordered.file(key))
        val heading = reordered.rows.filterIsInstance<SectionRow.Drive>().single { it.id == source }
        assertEquals("Other name", heading.volume.title)
        assertEquals(source, reordered.row(key)?.strip)
        assertNotEquals(old.nav.locate(key)?.row, reordered.nav.locate(key)?.row)
        assertNotNull(reordered.file(Item.keyOf(smb, file.id)))
        assertNull(reordered.file(Item.keyOf(source, file.id)))
    }

    @Test fun pathAndPreviewChangesRebuildOnlyTheAffectedFileWindow() {
        val clipped = sections(limit = 1)
        assertTrue(moreKey(source) in clipped.nav)
        val all = sections(clipped)
        assertNull(all.revealTarget(moreKey(source)))
        assertNotNull(all.file(Item.keyOf(source, "movie")))
        assertNotSame(clipped.file(key), all.file(key))
        val expanded = sections(all, open = source)
        assertNotSame(all.file(key), expanded.file(key))
        assertTrue(expanded.file(key)!!.expanded)
        val closed = sections(expanded)
        assertNull(closed.file(Item.keyOf(source, file.id)))
        assertSame(clipped.file(Item.keyOf(smb, folder.id)), closed.file(Item.keyOf(smb, folder.id)))
    }

    @Test fun equalReplacementObjectsDoNotRetainOldFilesOrSiblings() {
        val old = sections(open = source)
        val copy = file.copy()
        val x = folder.copy(children = listOf(copy))
        val newList = listOf(x, disk.entries.last().copy())
        val fresh = sections(old, listOf(disk.copy(entries = newList)), source)
        assertNotSame(old.file(key), fresh.file(key))
        assertSame(newList, fresh.file(key)!!.siblings)
        assertSame(copy, fresh.file(Item.keyOf(source, file.id))!!.entry)
        assertNull(fresh.file(Item.keyOf(smb, folder.id)))
    }

    @Test fun unavailableDriveRemovesItsContentsEvenIfEntriesRemainInMemory() {
        val old = sections()
        val offline = sections(old, listOf(disk.copy(status = VolumeStatus.NO_ACCESS)))
        assertFalse(key in offline.nav)
        assertNotSame(old.file(key), sections(offline).file(key))
        val otherDrive = sections(old, listOf(disk.copy(id = "usb:other")))
        assertFalse(key in otherDrive.nav)
        assertEquals("usb:other", otherDrive.file(Item.keyOf("usb:other", folder.id))!!.volume)
    }

    @Test fun sortingTheSameEntriesChangesSiblingPositionsAndOrdering() {
        val first = sections()
        val reversed = disk.entries.reversed()
        val next = sections(first, listOf(disk.copy(entries = reversed)))
        assertEquals(0, first.file(key)!!.siblingIndex)
        assertEquals(1, next.file(key)!!.siblingIndex)
        assertSame(reversed, next.file(key)!!.siblings)
    }

    @Test fun cachedParentStillNotifiesTheShareWhenClosing() {
        val cursor = HomeCursor()
        val notifications = mutableListOf<Pair<Entry, Boolean>>()
        val nav = CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false),
            { entry, open -> notifications.add(entry to open) }) { paths, full ->
            Sections(emptyList(), null, listOf(disk, share), paths, 3, Access.FULL,
                fullSection = full, previous = cursor.lastFrame?.layout?.sections)
        }
        val networkFolder = Item.keyOf(smb, folder.id)
        nav.choose(networkFolder)
        val original = nav.structure
        nav.expand(original.file(networkFolder)!!)
        assertSame(original.file(key), nav.structure.file(key))
        nav.back { fail("Unexpected exit") }
        assertSame(original, nav.structure)
        assertEquals(listOf(folder to true, folder to false), notifications)
        assertEquals(networkFolder, nav.current.value)
    }

    private fun assertNavigationMatchesFlatIndex(sections: Sections) {
        val actual = sections.nav
        val expected = Navigation(sections.rows.map { it.keys })
        for (row in sections.rows) for (key in row.keys) {
            assertTrue(key in actual)
            assertEquals(expected.locate(key), actual.locate(key))
            for (step in listOf(-1, 1)) {
                assertEquals(expected.move(key, 0, step), actual.move(key, 0, step))
                assertEquals(expected.move(key, step, 0, true), actual.move(key, step, 0, true))
            }
        }
        assertFalse("not-present" in actual)
        assertNull(actual.locate("not-present"))
    }

    @Test fun changingRowsBeforeAnIndexedDriveMovesTheIndexButKeepsItsFileRows() {
        val large = disk.copy(entries = List(160) { file.copy(id = "movie-$it") })
        val before = share.copy(entries = listOf(folder.copy(children = listOf(file, file.copy(id = "extra")))))
        val target = Item.keyOf(source, "movie-125")
        for (view in SectionView.entries) {
            val first = sections(null, listOf(before, large), limit = 130, view = view)
            val second = sections(first, listOf(before, large), open = smb, limit = 130, view = view)
            assertSame(first.row(target), second.row(target))
            assertTrue(second.nav.locate(target)!!.row > first.nav.locate(target)!!.row)
            assertEquals(Item.keyOf(source, "movie-130"), second.revealTarget(moreKey(source)))
            assertNavigationMatchesFlatIndex(second)
            val more = sections(second, listOf(large, share), view = view)
            assertFalse(moreKey(source) in more.nav)
            assertNavigationMatchesFlatIndex(more)
        }
    }

    @Test fun indexedAndOrdinarySourcesCanTradePlacesAfterRefresh() {
        val data = List(11) { n ->
            disk.copy(id = "usb:$n", entries = List(if (n == 3) 127 else 140) { file.copy(id = "v$it") })
        }
        val original = sections(volumes = data)
        assertNavigationMatchesFlatIndex(original)
        val next = sections(original, data.reversed())
        assertNavigationMatchesFlatIndex(next)
        val replaced = sections(next, data.map {
            it.copy(entries = it.entries.drop(1) + file.copy(id = "new", title = "Added"))
        })
        for (volume in data) {
            assertFalse(Item.keyOf(volume.id, "v0") in replaced.nav)
            assertEquals("Added", replaced.file(Item.keyOf(volume.id, "new"))!!.title)
        }
        assertNavigationMatchesFlatIndex(replaced)
    }

    @Test fun changedContentWithStableKeysReplacesAllDataAndLaterReorderMovesFocus() {
        val first = disk.copy(entries = List(160) { file.copy(id = "movie-$it") })
        val target = Item.keyOf(source, "movie-125")
        val revised = first.copy(entries = first.entries.map { it.copy(title = "Revised", modified = 2L) })
        for (view in SectionView.entries) {
            val original = sections(volumes = listOf(first), view = view)
            val next = sections(original, listOf(revised), view = view)
            assertSame(revised.entries[125], next.file(target)!!.entry)
            assertSame(revised.entries, next.file(target)!!.siblings)
            assertEquals(original.nav.locate(target), next.nav.locate(target))
            val moved = sections(next, listOf(revised.copy(entries = revised.entries.reversed())), view = view)
            assertNotEquals(next.nav.locate(target), moved.nav.locate(target))
            assertNavigationMatchesFlatIndex(moved)
        }
    }

    @Test fun columnCountAndThumbnailChangesUpdateRowsWithoutReplacingTheFiles() {
        val large = disk.copy(entries = List(140) { file.copy(id = "movie-$it") })
        val target = Item.keyOf(source, "movie-136")
        val first = sections(volumes = listOf(large), view = SectionView.TILES)
        val next = Sections(emptyList(), null, listOf(large), emptyMap(), 2, Access.FULL,
            first.settings.toggleThumbnails(source), previous = first)
        assertSame(first.file(target), next.file(target))
        assertEquals(2, next.row(target)!!.columns)
        assertTrue((next.row(target) as SectionRow.Files).thumbnails)
        assertNavigationMatchesFlatIndex(next)
    }
}
