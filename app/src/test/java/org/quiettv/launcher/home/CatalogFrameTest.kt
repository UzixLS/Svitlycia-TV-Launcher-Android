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
    private fun key(id: String) = Item.keyOf("disk", id)
    private fun movie(id: String) = Entry(id, id, Kind.VIDEO)
    private fun folder(id: String, contents: List<Entry> = listOf(movie("$id/0"))) =
        Entry(id, id, Kind.FOLDER, children = contents)
    private fun large(id: String) = folder(id, List(526) { movie("$id/$it") })

    private fun navigator(
        g: RowGeometry, roots: List<Entry>, initial: String? = null,
        opened: List<String> = emptyList(),
    ): CatalogNavigator {
        val volumes = listOf(Volume("disk", "Disk", VolumeStatus.READY, roots))
        val cursor = HomeCursor().apply {
            selected = initial?.let(::key).orEmpty()
            if (opened.isNotEmpty()) paths = mapOf("disk" to opened)
        }
        return CatalogNavigator(cursor, g) { paths, full ->
            Sections(emptyList(), null, volumes, paths, g.columns, Access.FULL, fullSection = full)
        }.apply { refresh() }
    }

    private fun CatalogNavigator.press() = expand(requireNotNull(structure.file(current.value)))
    private fun CatalogNavigator.goBack() = back { fail("Unexpected exit at ${current.value}") }

    private fun CatalogNavigator.assertCentered() {
        val key = current.value
        val g = frame.layout.geometry
        val row = requireNotNull(structure.nav.locate(key)).row
        val y = frame.layout.top(row) - frame.origin
        val h = frame.layout.height(row)
        val center = (frame.viewport - ((if (g.light) 148 else 146) * g.density).roundToInt()) / 2
        val bottom = maxOf(0, frame.layout.contentHeight + g.margin - frame.viewport)
        assertTrue("Scroll bounds $g", frame.origin in 0..bottom)
        assertTrue("Clipped $key $g", y >= 0 && y + h <= frame.viewport)
        val desired = frame.layout.top(row) + h / 2 - center
        assertEquals("Center $g $key", desired.coerceIn(0, bottom), frame.origin)
        val motion = frame.files.single { !it.leaving && it.cell.key == key }
        assertEquals(y.toFloat(), motion.y(1f), .001f)
    }

    @Test fun lastFolderAfterHundredsOfRowsMovesContinuouslyFromBottomToCenteredChildAndBack() {
        for (g in modes) {
            val index = (526 / g.columns + 1) * g.columns - 1
            val roots = List(index) { folder("p$it") } + large("late")
            val nav = navigator(g, roots, "late")
            val parent = key("late")
            nav.assertCentered()
            assertEquals(g.viewport - g.margin - g.height, nav.frame.shownY(parent))
            val initial = requireNotNull(nav.frame.shownY(parent))
            nav.press()
            assertEquals(key("late/0"), nav.current.value)
            val cell = requireNotNull(nav.structure.nav.locate(parent))
            assertEquals(Cell(cell.row + 1, 0), nav.structure.nav.locate("close:disk:late"))
            assertEquals(Cell(cell.row + 1 + 1 / g.columns, 1 % g.columns),
                nav.structure.nav.locate(key("late/0")))
            nav.assertCentered()
            val opening = nav.frame.files.single { it.cell.key == parent }
            assertEquals(initial.toFloat(), opening.y(0f), .001f)
            var previous = opening.y(0f)
            for (ms in 1..nav.frame.duration) {
                val now = opening.y(ms.toFloat() / nav.frame.duration)
                assertTrue(now <= previous)
                previous = now
            }
            nav.frame.fraction = 1f
            nav.choose("close:disk:late")
            nav.press()
            assertEquals(parent, nav.current.value)
            assertNull(nav.structure.file(key("late/0")))
            nav.assertCentered()
        }
    }

    @Test fun firstRootChoosesFirstSubfolderWhenItsMovieIsFarAway() {
        val root = folder("first", List(512) { folder("first/$it") } + movie("first/movie"))
        for (g in modes) {
            val nav = navigator(g, listOf(root), root.id)
            assertEquals(0, nav.frame.origin)
            nav.press()
            assertEquals(key("first/0"), nav.current.value)
            nav.assertCentered()
            nav.top()
            assertEquals(PIN, nav.current.value)
            assertEquals(0, nav.frame.origin)
            assertFalse(requireNotNull(nav.structure.file(key(root.id))).expanded)
            assertNull(nav.structure.file(key("first/0")))
        }
    }

    @Test fun replacingEitherOpenSiblingStartsAtLastRenderedCoordinatesAndCentersNewSelection() {
        val roots = List(537) { folder("p$it") } + listOf(large("A"), large("B"), folder("C"))
        for (g in modes) for ((old, next) in listOf("A" to "B", "B" to "A")) {
            val nav = navigator(g, roots, next, listOf(old))
            val oldCell = requireNotNull(nav.structure.nav.locate(key(next)))
            val y = requireNotNull(nav.frame.shownY(key(next)))
            nav.press()
            val newCell = requireNotNull(nav.structure.nav.locate(key(next)))
            val travel = nav.frame.files.single { it.cell.key == key(next) }
            assertEquals(oldCell.col.toFloat(), travel.x(0f), 0f)
            assertEquals(newCell.col.toFloat(), travel.x(1f), 0f)
            assertEquals(y.toFloat(), travel.y(0f), .001f)
            if (old == "A") {
                assertTrue(oldCell.row - newCell.row >= 100)
                if (g.columns > 1) assertNotEquals(oldCell.col, newCell.col)
            }
            assertEquals(key("$next/0"), nav.current.value)
            assertNull(nav.structure.file(key("$old/0")))
            nav.assertCentered()
            nav.goBack()
            assertEquals(key(next), nav.current.value)
            nav.assertCentered()
        }
    }

    @Test fun backClosesOneLevelThenReturnsToDriveStartThenFavoritesBeforeExiting() {
        val inner = large("parent/late")
        val parent = folder("parent", List(531) { folder("parent/f$it") } + inner)
        val roots = listOf(folder("first"), parent, folder("other"))
        for (g in modes) {
            val nav = navigator(g, roots, inner.id, listOf(parent.id))
            assertNull(nav.frame.shownY(key(parent.id)))
            nav.press()
            assertEquals(key("parent/late/0"), nav.current.value)
            nav.assertCentered()
            nav.goBack()
            assertEquals(key(inner.id), nav.current.value)
            nav.assertCentered()
            assertTrue(requireNotNull(nav.structure.file(key(parent.id))).expanded)
            nav.goBack()
            assertEquals(key(parent.id), nav.current.value)
            nav.assertCentered()
            nav.goBack()
            assertEquals(key("first"), nav.current.value)
            nav.assertCentered()
            nav.goBack()
            assertEquals(PIN, nav.current.value)
            assertEquals(0, nav.frame.origin)
            var exits = 0
            nav.back { exits++ }
            assertEquals(1, exits)
        }
    }

    @Test fun okDuringScrollingContinuesFromLastDrawnYAndImmediateCommandsDoNotQueue() {
        val roots = List(570) { folder("p$it") }
        for (g in modes) {
            val nav = navigator(g, roots, "p480")
            nav.move(0, 1)
            nav.frame.fraction = .36f
            val id = "p${480 + g.columns}"
            assertEquals(key(id), nav.current.value)
            val shown = requireNotNull(nav.frame.shownY(key(id)))
            nav.press()
            assertEquals(shown, nav.frame.shownY(key(id)))
            repeat(11) {
                nav.frame.fraction = if (it % 2 == 0) .13f else 0f
                val at = nav.frame.shownY(key(id))
                nav.choose(key(id))
                nav.press()
                assertEquals(at, nav.frame.shownY(key(id)))
                assertEquals(it % 2 != 0, requireNotNull(nav.structure.file(key(id))).expanded)
                nav.assertCentered()
            }
            nav.top()
            assertEquals(nav.structure.start, nav.current.value)
            assertEquals(0, nav.frame.origin)
        }
    }

    @Test fun okDuringPageJumpImmediatelyOpensTheNewTarget() {
        val roots = List(570) { folder("p$it") }
        for (g in modes.filter { it.columns > 1 }) {
            val nav = navigator(g, roots, "p480")
            nav.move(0, 3)
            val id = "p${480 + 3 * g.columns}"
            assertEquals(key(id), nav.current.value)
            nav.press()
            assertEquals(key("$id/0"), nav.current.value)
            nav.assertCentered()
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
            val nav = navigator(g, listOf(large("A"), large("B")), "B", listOf("A"))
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
