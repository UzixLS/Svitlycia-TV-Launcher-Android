package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class FolderLayoutReuseTest {
    private val source = "usb:test"
    private val episode = Entry("episode", "Episode", Kind.VIDEO)
    private val inner = Entry("inner", "Inner", Kind.FOLDER, children = listOf(episode))
    private val folder = Entry("folder", "Folder", Kind.FOLDER, children = listOf(inner))
    private val other = Entry("other", "Other folder", Kind.FOLDER, children = listOf(episode))
    private val entries = listOf(folder, other)
    private fun key(entry: Entry) = Item.keyOf(source, entry.id)

    private fun navigator(
        cursor: HomeCursor = HomeCursor(), view: SectionView = SectionView.LIST,
        files: List<Entry> = entries, limits: Map<String, Int> = emptyMap(),
    ): CatalogNavigator {
        val settings = SectionSettings(listOf(source), mapOf(source to view), limits = limits)
        val drive = Volume(source, "Drive", VolumeStatus.READY, files)
        return CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false)) { paths, full ->
            Sections(emptyList(), null, listOf(drive), paths, 3, Access.FULL, settings, fullSection = full)
        }.apply { refresh() }
    }

    private fun CatalogNavigator.open(entry: Entry) = expand(requireNotNull(structure.file(key(entry))))

    @Test fun directBackReusesStructureButAlwaysStartsANewTransition() {
        for (view in SectionView.entries) {
            val nav = navigator(view = view)
            val original = nav.frame
            nav.open(folder)
            nav.frame.fraction = .4f
            nav.back { fail("Unexpected exit") }
            assertSame(original.layout, nav.frame.layout)
            assertNotSame(original, nav.frame)
            assertEquals(0f, nav.frame.fraction, 0f)
            assertEquals(key(folder), nav.current.value)
            assertNull(nav.structure.file(key(inner)))
        }
    }

    @Test fun onlyTheNearestParentIsRetainedAndItCanBeRestoredByCloseCell() {
        val nav = navigator()
        val root = nav.frame.layout
        nav.open(folder)
        val first = nav.frame.layout
        nav.open(inner)
        val close = nav.structure.file("close:$source:" + inner.id)!!
        nav.expand(close)
        assertSame(first, nav.frame.layout)
        assertEquals(key(inner), nav.current.value)
        nav.back { fail() }
        assertNotSame(root, nav.frame.layout)
        assertEquals(key(folder), nav.current.value)
    }

    @Test fun closingAfterSnapshotChangeUsesTheNewEntriesAndView() {
        val cursor = HomeCursor()
        val first = navigator(cursor)
        first.open(folder)
        val updated = navigator(cursor, SectionView.COMPACT, listOf(episode, folder))
        updated.back { fail() }
        assertEquals(key(folder), updated.current.value)
        assertNotNull(updated.structure.file(key(episode)))
        assertNull(updated.structure.file(key(other)))
        assertEquals(source, updated.structure.row(updated.current.value)?.strip)
    }

    @Test fun switchingToHiddenSiblingDoesNotRestoreTheWrongLimit() {
        val nav = navigator(limits = mapOf(source to 1))
        nav.open(folder)
        nav.open(other)
        nav.back { fail() }
        assertEquals(key(other), nav.current.value)
        assertEquals(source, nav.structure.expandedLimit)
        assertFalse(nav.structure.file(key(folder))!!.expanded)
        nav.back { fail() }
        assertEquals(moreKey(source), nav.current.value)
    }

    @Test fun oversizedParentIsDiscardedInBothVerticalAndHorizontalViews() {
        for (view in listOf(SectionView.LIST, SectionView.COMPACT)) {
            val nav = navigator(view = view, files = entries + List(20_000) { episode.copy(id = "f$it") })
            val root = nav.frame.layout
            nav.open(folder)
            nav.back { fail() }
            assertNotSame(root, nav.frame.layout)
            assertEquals(key(folder), nav.current.value)
        }
    }
}
