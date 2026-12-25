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

    @Test fun exchangingSiblingsUsesMovingClipsWithNoBlendedText() {
        for (g in modes) {
            val nav = navigator(g, listOf(large("A"), large("B")), "B", listOf("A"))
            nav.press()
            val old = nav.frame.files.first { it.leaving && it.cell.file?.parents == listOf("A") }
            val fresh = nav.frame.files.first { it.cell.key == key("B/0") }
            assertTrue(fresh.clip(0f).empty)
            assertTrue(old.clip(1f).empty)
            assertEquals(CellClip.FULL, old.clip(0f))
            assertEquals(CellClip.FULL, fresh.clip(1f))
            for (ms in 1 until nav.frame.duration) {
                val t = ms.toFloat() / nav.frame.duration
                assertEquals(1f, old.alpha(t), 0f)
                assertEquals(1f, fresh.alpha(t), 0f)
                val before = (ms - 1f) / nav.frame.duration
                assertTrue(old.clip(t).area <= old.clip(before).area + .0001f)
                assertTrue(fresh.clip(t).area >= fresh.clip(before).area - .0001f)
            }
            assertEquals(key("B"), nav.frame.highlighted(nav.current.value, 0f))
            assertEquals(nav.current.value, nav.frame.highlighted(nav.current.value, 1f))
        }
    }

    @Test fun listUnfoldsFromParentAndEveryEdgeTouchesItsNeighbourThroughReversal() {
        val g = modes.first()
        val nav = navigator(g, listOf(folder("A"), folder("B"), folder("C")), "A")
        nav.press()
        fun checkSeams(frame: CatalogFrame) {
            val inOrder = listOf(key("A"), "close:disk:A", key("A/0"), key("B"))
                .mapNotNull { k -> frame.files.singleOrNull { it.cell.key == k } }
            for (i in 0..40) {
                val t = i / 40f
                val drawn = inOrder.filterNot { it.clip(t).empty }
                assertTrue(drawn.count { it.clip(t).area < 1f } <= 1)
                for ((above, below) in drawn.zipWithNext()) {
                    val bottom = above.y(t) + above.clip(t).bottom * above.cell.height
                    val top = below.y(t) + below.clip(t).top * below.cell.height
                    assertEquals("Frame $i after ${above.cell.key}", bottom, top, .001f)
                }
            }
        }
        checkSeams(nav.frame)
        val opening = nav.frame
        opening.fraction = .38f
        nav.goBack()
        checkSeams(nav.frame)
        for (incoming in nav.frame.files) {
            val prior = opening.files.single { it.cell.key == incoming.cell.key }
            assertEquals(prior.y(.38f), incoming.y(0f), .001f)
            assertEquals(prior.clip(.38f), incoming.clip(0f))
        }
    }

    @Test fun gridWrapShowsBothEdgesOfTheSameTileAndReversesFromTheRenderedSlice() {
        val g = RowGeometry(1f, 1f, 3, false)
        val nav = navigator(g, listOf(folder("A"), folder("B"), folder("C")), "A")
        nav.press()
        val frame = nav.frame
        val moving = frame.files.single { it.cell.key == key("C") }
        val incoming = frame.files.single { it.cell.key == key("A/0") }
        assertEquals(2f, moving.x(0f), 0f)
        assertEquals(1f, moving.x(1f), 0f)
        assertFalse(incoming.contains(incoming.x(0f) + .5f, incoming.y(0f) + 1, 0f))
        val t = .2f
        assertEquals(-1, moving.continuation(moving.x(t)))
        assertTrue(moving.contains(2.85f, moving.y(t) + 1f, t))
        assertTrue(moving.contains(.15f, moving.y(t) + moving.cell.height + 1f, t))
        frame.fraction = t
        nav.goBack()
        val reverse = nav.frame.files.single { it.cell.key == key("C") }
        assertEquals(moving.x(t), reverse.x(0f), .001f)
        assertEquals(moving.y(t), reverse.y(0f), .001f)
        assertEquals((moving.x(t) + 2f) / 2f, reverse.x(.5f), .001f)
        assertEquals(2f, reverse.x(1f), .001f)
    }

    @Test fun largeFolderPushesTheNextRootJustPastTheLastMaterialisedChild() {
        val nav = navigator(modes.first(), listOf(large("A"), folder("B")), "A")
        nav.press()
        val frame = nav.frame
        val children = frame.files.filter { it.cell.file?.depth == 1 }
        val sibling = frame.files.single { it.cell.key == key("B") }
        for (i in 0..20) {
            val t = i / 20f
            val last = children.filterNot { it.clip(t).empty }.maxByOrNull { it.y(t) }
            val edge = if (last == null) {
                val parent = frame.files.single { it.cell.key == key("A") }
                parent.y(t) + parent.cell.height
            } else last.y(t) + last.clip(t).bottom * last.cell.height
            assertEquals(edge, sibling.y(t), .001f)
        }
    }

    @Test fun activeSelectionCanChangeWithoutReplacingTheFrame() {
        val nav = navigator(modes.first(), listOf(folder("A"), folder("B")), "A")
        nav.press()
        val frame = nav.frame
        assertEquals(key("A"), frame.highlighted(nav.current.value, .1f))
        assertEquals(key("B"), frame.highlighted(key("B"), .1f))
        assertEquals(key("A/0"), frame.highlighted(nav.current.value, .98f))
        val close = frame.files.single { it.cell.file?.close == true }
        val file = frame.files.single { it.cell.key == key("A/0") }
        assertTrue(close.contains(.5f, close.y(.25f) + 1f, .25f))
        assertFalse(close.contains(.5f, close.y(.25f) + close.cell.height * .9f, .25f))
        assertTrue(file.clip(.25f).empty)
        assertFalse(file.contains(.5f, file.y(.25f) + 1f, .25f))
        assertTrue(file.contains(.5f, file.y(.8f) + 5f, .8f))
    }
}
