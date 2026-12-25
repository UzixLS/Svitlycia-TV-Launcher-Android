package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class NetworkMotionTest {
    private val id = "smb:test"
    private val pending = Entry("a", "One", Kind.FOLDER, status = VolumeStatus.SCANNING)
    private val ready = pending.copy(status = VolumeStatus.READY, children =
        List(450) { Entry("a/$it", "Video $it", Kind.VIDEO) })
    private val after = List(12) { Entry("b$it", "Next $it", Kind.FOLDER, status = VolumeStatus.SCANNING) }
    private fun item(name: String) = Item.keyOf(id, name)

    private fun navigator(cursor: HomeCursor, view: SectionView, root: Entry): CatalogNavigator {
        val volumes = listOf(Volume(id, "Share", VolumeStatus.READY, listOf(root) + after))
        val settings = SectionSettings(listOf(id), mapOf(id to view))
        return CatalogNavigator(cursor, RowGeometry(1f, 1f, 3, false)) { paths, full ->
            Sections(emptyList(), null, volumes, paths, 3, Access.FULL, settings, fullSection = full)
        }.apply { refresh() }
    }

    @Test fun serverReplyContinuesTheDrawnWindowIncludingMeasuredHeight() {
        for (view in SectionView.entries) for (progress in listOf(.12f, .5f, 1f)) {
            val cursor = HomeCursor()
            val old = navigator(cursor, view, pending)
            old.resize(745)
            val key = item("a")
            old.expand(old.structure.file(key)!!)
            assertEquals(Item.statusKey(id, "a"), old.current.value)
            old.frame.fraction = progress
            val parent = old.frame.files.first { it.cell.key == key }
            val x = parent.x(progress)
            val y = parent.y(progress)
            val next = navigator(cursor, view, ready)
            assertEquals(745, next.frame.viewport)
            assertEquals(key, next.frame.anchor)
            assertEquals(0f, next.frame.fraction, .0001f)
            assertEquals(item("a/0"), next.current.value)
            val shown = next.frame.files.first { it.cell.key == key }
            assertEquals(x, shown.x(0f), .001f)
            assertEquals(y, shown.y(0f), .001f)
            // There must never be a full-size intermediate snapshot from a speculative height.
            next.resize(745)
            assertEquals(y, shown.y(next.frame.fraction), .001f)
            next.frame.fraction = 1f
            next.back { fail("Unexpected exit") }
            assertEquals(key, next.current.value)
        }
    }

    @Test fun staleResultDoesNotStealFocusAfterCloseOrMovingToAnotherFolder() {
        for (view in SectionView.entries) {
            val cursor = HomeCursor()
            val old = navigator(cursor, view, pending)
            old.expand(old.structure.file(item("a"))!!)
            old.frame.fraction = .4f
            old.back { fail("Unexpected exit") }
            old.choose(item("b0"))
            old.expand(old.structure.file(item("b0"))!!)
            val updated = navigator(cursor, view, ready)
            assertEquals(Item.statusKey(id, "b0"), updated.current.value)
            assertFalse(updated.structure.file(item("a"))!!.expanded)
            assertFalse(item("a/0") in updated.structure.nav)
        }
    }
}
