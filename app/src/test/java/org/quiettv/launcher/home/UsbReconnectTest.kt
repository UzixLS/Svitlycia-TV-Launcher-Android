package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class UsbReconnectTest {
    private val video = Entry("episode", "Episode", Kind.VIDEO)
    private val folder = Entry("folder", "Folder", Kind.FOLDER, children = listOf(video))
    private val a = Volume("usb:a", "First", VolumeStatus.READY, listOf(folder))
    private val b = Volume("usb:b", "Second", VolumeStatus.READY, List(200) { video.copy(id = "movie-$it") })

    private fun navigator(cursor: HomeCursor, view: SectionView, vararg drives: Volume) =
        CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false)) { paths, full ->
            Sections(emptyList(), null, drives.toList(), paths, 3, Access.FULL,
                SectionSettings(views = drives.associate { it.id to view }),
                fullSection = full, previous = cursor.lastFrame?.layout?.sections)
        }.apply { refresh() }

    @Test fun removingADriveDuringAnotherFoldersRevealReleasesItsHeadingAndSiblingsOnSettle() {
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val old = navigator(cursor, view, a, b)
            val key = Item.keyOf(a.id, folder.id)
            old.choose(key)
            old.frame.fraction = 1f
            old.expand(old.structure.file(key)!!)
            old.frame.fraction = .25f
            val focus = old.current.value

            val unplugged = navigator(cursor, view, a)
            val frame = cursor.lastFrame!!
            frame.fraction = .5f
            assertTrue(frame.chrome.any { it.leaving && it.cell.row.sectionId == b.id })
            assertTrue(frame.files.any { it.leaving && it.cell.file?.siblings === b.entries })
            assertFalse(Item.keyOf(b.id, b.entries.first().id) in unplugged.structure.nav)
            val live = frame.cells.filterNot { it.leaving }
            frame.fraction = 1f
            unplugged.refresh()
            assertEquals(focus, unplugged.current.value)
            assertEquals(view.name, live, frame.cells)
            assertEquals(live.filter { it.cell.tile == null }, frame.chrome)
            assertEquals(live.filter { it.cell.tile != null }, frame.files)
        }
    }

    @Test fun sameDriveIdAndFileKeyOnReconnectUseOnlyTheNewEntries() {
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val key = Item.keyOf(b.id, b.entries.first().id)
            val before = navigator(cursor, view, a, b)
            before.choose(key)
            before.frame.fraction = 1f
            val removed = navigator(cursor, view, a)
            val focus = removed.current.value
            assertFalse(key in removed.structure.nav)
            val replacement = b.copy(entries = b.entries.map { it.copy(modified = 42) })
            val next = navigator(cursor, view, a, replacement)
            assertEquals(focus, next.current.value)
            next.choose(key)
            next.frame.fraction = 1f
            val item = next.frame.files.single { it.cell.key == key }.cell.file!!
            assertSame(replacement.entries.first(), item.entry)
            assertSame(replacement.entries, item.siblings)
            assertSame(item, next.structure.file(key))
        }
    }
}
