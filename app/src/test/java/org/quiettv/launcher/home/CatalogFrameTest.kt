package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import kotlin.math.roundToInt

/** Pure JVM scenarios. Drive the real frame clock fraction explicitly, without sleeps or a UI. */
class CatalogFrameTest {
    private val modes = listOf(
        RowGeometry(1f, 1f, 1, false),
        RowGeometry(2f / 3, 1.3f, 1, true),
        RowGeometry(1f, 1.3f, 2, false),
        RowGeometry(1f, 1f, 3, false),
        RowGeometry(1f, 1.3f, 3, true),
        RowGeometry(2f, 1.15f, 4, true),
        RowGeometry(1f, 1f, 5, true),
    )
    private val RowGeometry.viewport get() = (930 * density).roundToInt()
    private val RowGeometry.lower get() = viewport - margin - height - below(true)
    private fun key(id: String) = Item.keyOf("disk", id)
    private fun movie(id: String) = Entry(id, id, Kind.VIDEO)
    private fun folder(id: String, contents: List<Entry> = listOf(movie("$id/0"))) =
        Entry(id, id, Kind.FOLDER, children = contents)
    private fun large(id: String) = folder(id, List(526) { movie("$id/$it") })

    private fun navigator(
        g: RowGeometry, roots: List<Entry>, initial: String? = null,
        y: Int? = null, opened: List<String> = emptyList(),
    ): CatalogNavigator {
        val volumes = listOf(Volume("disk", "Disk", VolumeStatus.READY, roots))
        val cursor = HomeCursor().apply {
            selected = initial?.let(::key).orEmpty()
            selectedY = y
            if (opened.isNotEmpty()) paths = mapOf("disk" to opened)
        }
        return CatalogNavigator(cursor, g) { paths ->
            Sections(emptyList(), null, volumes, paths, g.columns, Access.FULL)
        }.apply { refresh() }
    }

    private fun CatalogNavigator.press() = expand(requireNotNull(structure.file(current.value)))
    private fun CatalogNavigator.goBack() = back { fail("Unexpected exit at ${current.value}") }

    private fun CatalogFrame.assertPinned(id: String, y: Int, above: String? = null) {
        val key = key(id)
        val message = "${layout.geometry}, anchor=$key, y=$y"
        assertEquals(message, key, anchor)
        val fixed = files.single { it.cell.key == key }
        assertFalse(message, fixed.leaving)
        for (ms in 0..duration) {
            val t = ms.toFloat() / duration
            fraction = t
            assertEquals(message, y.toFloat(), fixed.y(t), 0f)
            assertEquals(message, y, shownY(key))
            assertEquals(message, 1f, fixed.alpha(t), 0f)
            if (above != null) assertEquals(message, y - layout.geometry.height, shownY(above))
        }
    }

    @Test fun lastFolderAfterHundredsOfRowsKeepsItsOwnAndPreviousRowAtAllHeights() {
        for (g in modes) {
            // Place the last folder at the end of a full row so Close has to wrap in every grid.
            val index = (526 / g.columns + 1) * g.columns - 1
            val roots = List(index) { folder("p$it") } + large("late")
            val previous = key("p${index - g.columns}")
            for (y in listOf(g.margin, (g.margin + g.lower) / 2, g.lower)) {
                val nav = navigator(g, roots, "late", y)
                assertEquals(y, nav.frame.shownY(key("late")))
                val above = requireNotNull(nav.frame.shownY(previous))
                assertEquals(y - g.height, above)
                nav.press()
                assertEquals(key("late/0"), nav.current.value)
                val cell = requireNotNull(nav.structure.nav.locate(key("late")))
                assertEquals(Cell(cell.row + 1, 0), nav.structure.nav.locate("close:disk:late"))
                assertEquals(Cell(cell.row + 1 + 1 / g.columns, 1 % g.columns),
                    nav.structure.nav.locate(key("late/0")))
                nav.frame.assertPinned("late", y, previous)
                nav.choose("close:disk:late")
                nav.press()
                nav.frame.assertPinned("late", y, previous)
                assertEquals(key("late"), nav.current.value)
                assertNull(nav.structure.file(key("late/0")))
            }
        }
    }

    @Test fun firstRootStaysPinnedAndFallsBackToTheFirstSubfolderWhenItsMovieIsFarAway() {
        val root = folder("first", List(512) { folder("first/$it") } + movie("first/movie"))
        for (g in modes) {
            val nav = navigator(g, listOf(root), root.id, g.lower)
            assertEquals(g.lower, nav.frame.shownY(key(root.id)))
            nav.press()
            nav.frame.assertPinned(root.id, g.lower)
            assertEquals(key("first/0"), nav.current.value)
            val child = requireNotNull(nav.frame.shownY(nav.current.value))
            assertTrue(child + g.height <= g.viewport)
            nav.top()
            assertEquals(PIN, nav.current.value)
            assertEquals(0, nav.frame.origin)
            assertFalse(requireNotNull(nav.structure.file(key(root.id))).expanded)
            assertNull(nav.structure.file(key("first/0")))
        }
    }

    @Test fun replacingEitherOpenSiblingKeepsTheNewParentInPlaceEvenAsItsGridColumnChanges() {
        val roots = List(537) { folder("p$it") } + listOf(large("A"), large("B"), folder("C"))
        for (g in modes) for ((old, next) in listOf("A" to "B", "B" to "A")) {
            val y = (g.margin + g.lower) / 2
            val nav = navigator(g, roots, next, y, listOf(old))
            val oldCell = requireNotNull(nav.structure.nav.locate(key(next)))
            assertEquals(y, nav.frame.shownY(key(next)))
            nav.press()
            val newCell = requireNotNull(nav.structure.nav.locate(key(next)))
            val travel = nav.frame.files.single { it.cell.key == key(next) }
            assertEquals(oldCell.col.toFloat(), travel.x(0f), 0f)
            assertEquals(newCell.col.toFloat(), travel.x(1f), 0f)
            if (old == "A") {
                assertTrue(oldCell.row - newCell.row >= 100)
                if (g.columns > 1) assertNotEquals(oldCell.col, newCell.col)
            }
            nav.frame.assertPinned(next, y)
            assertEquals(key("$next/0"), nav.current.value)
            assertNull(nav.structure.file(key("$old/0")))
            nav.goBack()
            nav.frame.assertPinned(next, y)
            assertEquals(key(next), nav.current.value)
        }
    }

    @Test fun backClosesOneLevelThenReturnsToDriveStartThenFavoritesBeforeExiting() {
        val inner = large("parent/late")
        val parent = folder("parent", List(531) { folder("parent/f$it") } + inner)
        val roots = listOf(folder("first"), parent, folder("other"))
        for (g in modes) {
            val nav = navigator(g, roots, inner.id, g.lower, listOf(parent.id))
            assertNull(nav.frame.shownY(key(parent.id)))
            nav.press()
            nav.frame.assertPinned(inner.id, g.lower)
            assertEquals(key("parent/late/0"), nav.current.value)
            nav.goBack()
            nav.frame.assertPinned(inner.id, g.lower)
            assertEquals(key(inner.id), nav.current.value)
            assertTrue(requireNotNull(nav.structure.file(key(parent.id))).expanded)
            nav.goBack()
            nav.frame.assertPinned(parent.id, g.margin)
            assertEquals(key(parent.id), nav.current.value)
            nav.goBack()
            assertEquals(key("first"), nav.current.value)
            nav.frame.fraction = 1f
            assertEquals(0, nav.frame.shownY("drive:disk"))
            nav.goBack()
            assertEquals(PIN, nav.current.value)
            assertEquals(0, nav.frame.origin)
            var exits = 0
            nav.back { exits++ }
            assertEquals(1, exits)
        }
    }

    @Test fun okDuringScrollingPinsTheLastDrawnYAndImmediateCommandsDoNotQueue() {
        val roots = List(570) { folder("p$it") }
        for (g in modes) {
            val nav = navigator(g, roots, "p480", g.lower)
            nav.move(0, 1)
            nav.frame.fraction = .36f
            val id = "p${480 + g.columns}"
            assertEquals(key(id), nav.current.value)
            val shown = requireNotNull(nav.frame.shownY(key(id)))
            assertTrue(shown > g.lower && shown + g.height <= g.viewport)
            nav.press()
            assertEquals(shown, nav.frame.shownY(key(id)))
            // Reverse the transition before it has painted its first complete frame.
            repeat(11) {
                nav.frame.fraction = if (it % 2 == 0) .13f else 0f
                nav.choose(key(id))
                nav.press()
                assertEquals(shown, nav.frame.shownY(key(id)))
                assertEquals(it % 2 != 0, requireNotNull(nav.structure.file(key(id))).expanded)
            }
            nav.frame.assertPinned(id, shown)
            nav.top()
            assertEquals(nav.structure.start, nav.current.value)
            assertEquals(0, nav.frame.origin)
        }
    }

    @Test fun okWhenOnlyPartOfAnIncomingTileIsVisibleUsesItsPlannedPosition() {
        val roots = List(570) { folder("p$it") }
        for (g in modes.filter { it.columns > 1 }) {
            val nav = navigator(g, roots, "p480", g.lower)
            nav.move(0, 3)
            val id = "p${480 + 3 * g.columns}"
            assertEquals(key(id), nav.current.value)
            assertTrue(requireNotNull(nav.frame.shownY(key(id))) + g.height > g.viewport)
            nav.press()
            nav.frame.assertPinned(id, g.lower)
        }
    }

    @Test fun heldPageKeysWorkBothWaysWithOnlyTwoVisibleWindowsInMemory() {
        val files = List(4000) { movie("$it") }
        for (g in modes) {
            val nav = navigator(g, files)
            nav.move(0, 1)
            var index = 0
            val bound = 2 * g.columns * (g.viewport / g.height + 4)
            for (direction in listOf(1, -1)) repeat(80) {
                val page = direction * nav.pageSize
                nav.frame.fraction = (it % 5) / 5f
                nav.move(0, page)
                index += page * g.columns
                assertEquals(key("$index"), nav.current.value)
                val incoming = nav.frame.files.single { cell -> cell.cell.key == nav.current.value }
                assertFalse(incoming.leaving)
                assertTrue(incoming.y(1f) in 0f..(g.viewport - g.height).toFloat())
                assertTrue("Unexpected retained cells for $g", nav.frame.files.size <= bound)
            }
            assertEquals(key("0"), nav.current.value)
        }
    }

    @Test fun outgoingCaptionsRetireBeforeReplacementsBecomeReadable() {
        for (g in modes) {
            val nav = navigator(g, listOf(large("A"), large("B")), "B", 3 * g.height, listOf("A"))
            nav.press()
            val old = nav.frame.files.first { it.leaving }
            val fresh = nav.frame.files.first { it.cell.key == key("B/0") }
            for (ms in 0..nav.frame.duration) {
                val t = ms.toFloat() / nav.frame.duration
                assertTrue(old.alpha(t) in 0f..1f && fresh.alpha(t) in 0f..1f)
                assertTrue(minOf(old.alpha(t), fresh.alpha(t)) <= .16f)
            }
            assertEquals(0f, old.alpha(.25f), 0f)
            assertEquals(1f, fresh.alpha(1f), 0f)
        }
    }
}
