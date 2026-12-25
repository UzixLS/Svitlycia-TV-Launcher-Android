package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus

class GridMotionTest {
    private fun key(id: String) = Item.keyOf("disk", id)

    private fun open(columns: Int, column: Int, inserted: Int): CatalogNavigator {
        fun movie(id: String) = Entry(id, id, Kind.VIDEO)
        val folder = Entry("root", "root", Kind.FOLDER, children = List(inserted - 1) { movie("child$it") })
        val roots = List(column) { movie("before$it") } + folder + List(columns) { movie("after$it") }
        val volumes = listOf(Volume("disk", "Disk", VolumeStatus.READY, roots))
        val cursor = HomeCursor().apply { selected = key("root") }
        return CatalogNavigator(cursor, RowGeometry(1f, 1f, columns, false)) { paths, full ->
            Sections(emptyList(), null, volumes, paths, columns, Access.FULL, fullSection = full)
        }.apply {
            refresh()
            expand(requireNotNull(structure.file(current.value)))
        }
    }

    private data class Rect(val key: String, val x0: Float, val x1: Float, val y0: Float, val y1: Float)

    // Include both fragments of a tile passing through the right/left edge.
    private fun rectangles(frame: CatalogFrame, t: Float) = buildList {
        for (move in frame.files) {
            val mask = move.clip(t)
            if (mask.empty) continue
            val columns = move.cell.row.columns
            val x = move.x(t)
            val h = move.cell.height
            val continuation = move.continuation(x)
            for (part in 0..(if (continuation == 0) 0 else 1)) {
                val dx = x + part * continuation * columns
                val dy = move.y(t) - part * continuation * h
                val x0 = maxOf(0f, dx + mask.left)
                val x1 = minOf(columns.toFloat(), dx + mask.right)
                val y0 = maxOf(0f, dy + mask.top * h)
                val y1 = minOf(frame.viewport.toFloat(), dy + mask.bottom * h)
                if (x1 > x0 && y1 > y0) add(Rect(move.cell.key, x0, x1, y0, y1))
            }
        }
    }

    private fun checkGrid(frame: CatalogFrame) {
        for (i in 0..20) {
            val t = i / 20f
            val rects = rectangles(frame, t)
            for ((j, a) in rects.withIndex()) for (k in 0 until j) {
                val b = rects[k]
                val w = minOf(a.x1, b.x1) - maxOf(a.x0, b.x0)
                val h = minOf(a.y1, b.y1) - maxOf(a.y0, b.y0)
                if (w > .0001f && h > .001f) fail("Overlap at $t between $a and $b")
            }
        }
    }

    @Test fun lastChildTracksTheExposedWidthOfItsNeighbourOnBothLegs() {
        val nav = open(3, 0, 4)
        val forward = nav.frame
        forward.fraction = .62f
        nav.back { fail("Unexpected exit") }
        for (i in 0..20) {
            val t = i / 20f
            for ((frame, extent) in listOf(forward to t, nav.frame to .62f * (1f - t))) {
                val child = frame.files.single { it.cell.key == key("child2") }
                val next = frame.files.single { it.cell.key == key("after0") }
                assertEquals(extent, child.clip(t).right, .0001f)
                assertEquals(next.x(t), child.x(t) + child.clip(t).right, .0001f)
                assertEquals(next.y(t), child.y(t), .001f)
            }
        }
    }

    @Test fun openingAndClosingFromAnyColumnKeepChildrenAndNeighboursDisjoint() {
        for (columns in 2..5) for (column in 0 until columns) {
            for (inserted in 2..(columns * 2 + 1)) {
                val nav = open(columns, column, inserted)
                checkGrid(nav.frame)
                nav.frame.fraction = 1f
                nav.back { fail("Unexpected exit") }
                checkGrid(nav.frame)
            }
        }
    }

    @Test fun interruptedReversalKeepsTheSharedRevealEdgeEvenAcrossWrappedTiles() {
        for (amount in listOf(.17f, .43f, .76f)) {
            for (inserted in 2..7) {
                val nav = open(3, 0, inserted)
                val forward = nav.frame
                forward.fraction = amount
                nav.back { fail("Unexpected exit") }
                checkGrid(nav.frame)
                for (move in nav.frame.files) {
                    val prior = forward.files.single { it.cell.key == move.cell.key }
                    assertEquals(prior.x(amount), move.x(0f), .0001f)
                    assertEquals(prior.y(amount), move.y(0f), .001f)
                    assertEquals(prior.clip(amount), move.clip(0f))
                }
            }
        }
    }

    @Test fun reopeningRevivesMaskedTilesAtTheSameSharedEdge() {
        val nav = open(3, 0, 8)
        val initial = nav.frame
        initial.fraction = .48f
        nav.back { fail("Unexpected exit") }
        nav.frame.fraction = .4f
        nav.expand(requireNotNull(nav.structure.file(nav.current.value)))
        checkGrid(nav.frame)
        val priorExtent = .48f * .6f
        for (i in 0..10) {
            val t = i / 10f
            val extent = priorExtent + t * (1f - priorExtent)
            for (move in nav.frame.files.filter { it.cell.file?.depth == 1 }) {
                val original = initial.files.single { it.cell.key == move.cell.key }
                assertEquals(original.y(extent), move.y(t), .001f)
                assertEquals(original.clip(extent).area, move.clip(t).area, .0001f)
            }
        }
    }
}
