package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

class SmoothRepeatTest {
    @Test fun releasingAPreviousDirectionDoesNotCancelTheNewHold() {
        val input = SmoothRepeat()
        assertEquals(1, input.steps(0, 1, 0, 100, 100))
        assertEquals(1, input.steps(0, -1, 0, 200, 200))
        input.release(0, 1)
        assertEquals(1, input.steps(0, -1, 1, 700, 200))
        input.release(0, -1)
        assertEquals(0, input.steps(0, -1, 2, 800, 200))
    }

    @Test fun frequencyAndAndroidRepeatNumbersDoNotDetermineTravel() {
        fun run(interval: Int): List<Int> {
            val input = SmoothRepeat()
            val down = 700_000L
            assertEquals(1, input.steps(0, 1, 0, down, down))
            assertEquals(1, input.steps(0, 1, 1, down + 500, down))
            return List(12) { block ->
                val begin = 500 + block * 500
                (interval..500 step interval).sumOf { t ->
                    input.steps(0, 1, if (interval == 100) 1 else t + begin, down + begin + t, down)
                }
            }
        }
        val blocks = run(50)
        assertTrue(blocks.first() in 5..7)
        assertTrue(blocks.zipWithNext().all { (a, b) -> b - a in 0..6 })
        assertEquals(listOf(36, 36, 36), blocks.takeLast(3))
        for (rate in listOf(20, 100)) {
            val other = run(rate)
            assertEquals(blocks.sum(), other.sum())
            assertTrue(blocks.zip(other).all { (a, b) -> kotlin.math.abs(a - b) <= 1 })
        }
    }

    @Test fun tapsReleaseReversalAndStaleEventsNeverConsumeAnOldHold() {
        val input = SmoothRepeat()
        repeat(5) {
            val at = it * 40L
            assertEquals(1, input.steps(1, 0, 0, at, at))
        }
        assertEquals(1, input.steps(1, 0, 1, 660L, 160L))
        assertEquals(0, input.steps(1, 0, 2, 660L, 160L))
        assertEquals(0, input.steps(1, 0, 3, 655L, 160L))
        assertEquals(0, input.steps(1, 0, 4, 670L, 160L))
        assertTrue(input.steps(1, 0, 5, 8000L, 160L) in 8..9)
        assertEquals(1, input.steps(-1, 0, 0, 8100L, 8100L))
        assertEquals(0, input.steps(1, 0, 6, 8110L, 160L))
        assertEquals(1, input.steps(-1, 0, 1, 8600L, 8100L))
        assertEquals(0, input.steps(-1, 0, 2, 8610L, 8100L))
        input.stop()
        assertEquals(0, input.steps(-1, 0, 3, 8800L, 8100L))
        assertEquals(1, input.steps(0, 1, 0, 8888L, 8888L))
    }

    private fun catalog(view: SectionView, sizes: List<Int>): CatalogNavigator {
        val disks = sizes.mapIndexed { i, size ->
            Volume("usb:$i", "Disk $i", VolumeStatus.READY,
                List(size) { Entry("f$it", "Film $it", Kind.VIDEO) })
        }
        val order = disks.map { it.id }
        val prefs = SectionSettings(order, order.associateWith { view })
        return CatalogNavigator(HomeCursor(), RowGeometry(1f, 1f, 3, false)) { paths, full ->
            Sections(emptyList(), null, disks, paths, 3, Access.FULL, prefs, fullSection = full)
        }.apply { refresh() }
    }

    @Test fun oneEventCannotSkipTheLastRowOrAnEntireShortSection() {
        for (view in SectionView.entries) {
            val nav = catalog(view, listOf(4, 1, 1, 1, 1, 1))
            fun disk() = nav.structure.row(nav.current.value)!!.sectionId
            val seen = linkedSetOf(disk())
            nav.arrow(0, 1, 0, 0L, 0L)
            seen += disk()
            nav.arrow(0, 1, 1, 500L, 0L)
            seen += disk()
            if (view == SectionView.LIST) {
                nav.arrow(0, 1, 2, 4900L, 0L)
                assertEquals(Item.keyOf("usb:0", "f3"), nav.current.value)
            }
            repeat(3) { i ->
                nav.arrow(0, 1, i + 3, 5000L + i * 100L, 0L)
                seen += disk()
            }
            assertEquals((0 until seen.size).map { "usb:$it" }, seen.toList())
            assertTrue(seen.size >= 4)
        }
    }

    @Test fun gridStopsAtTheEdgeAndPreservesTheColumnWhenMovingVertically() {
        val nav = catalog(SectionView.TILES, listOf(100))
        fun position() = nav.structure.nav.locate(nav.current.value)!!
        nav.arrow(1, 0, 0, 0L, 0L)
        nav.arrow(1, 0, 1, 500L, 0L)
        val first = position()
        assertEquals(2, first.col)
        nav.arrow(1, 0, 2, 5000L, 0L)
        assertEquals(first.row + 1, position().row)
        assertEquals(0, position().col)
        nav.arrow(1, 0, 3, 5100L, 0L)
        assertEquals(first.row + 1, position().row)
        assertEquals(2, position().col)
        nav.arrow(0, 1, 0, 5200L, 5200L)
        nav.arrow(0, 1, 1, 5700L, 5200L)
        nav.arrow(0, 1, 2, 9900L, 5200L)
        assertEquals(2, position().col)
        assertTrue(position().row > first.row + 5)
        val stopped = nav.current.value
        nav.stopRepeating()
        nav.arrow(0, 1, 3, 9950L, 5200L)
        assertEquals(stopped, nav.current.value)
        nav.arrow(0, -1, 0, 10000L, 10000L)
        assertEquals(nav.structure.nav.locate(stopped)!!.row - 1, position().row)
    }
}
