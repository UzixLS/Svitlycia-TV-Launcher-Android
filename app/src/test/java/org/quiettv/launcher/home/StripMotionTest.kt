package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.prefs.SectionView

/** Sample the real transitions at deterministic fractions. A slice is the portion of a
 * card inside both its animated clip rectangle and the visible strip. */
class StripMotionTest {
    private val disk = "usb:test"
    private fun key(id: String) = Item.keyOf(disk, id)
    private fun movies(prefix: String, count: Int) = List(count) { Entry("$prefix:$it", "Movie", Kind.VIDEO) }
    private fun folder(id: String, children: List<Entry> = movies(id, 530)) =
        Entry(id, id, Kind.FOLDER, children = children)

    private fun navigator(slots: Int, roots: List<Entry>, initial: String): CatalogNavigator {
        val view = if (slots == 6) SectionView.COMPACT else SectionView.STRIP
        val prefs = SectionSettings(listOf(disk), mapOf(disk to view), setOf(disk))
        val cursor = HomeCursor().also { it.selected = key(initial) }
        val geometry = RowGeometry(2f / 3, 1.15f, slots.coerceAtMost(5), slots % 2 == 0)
        return CatalogNavigator(cursor, geometry) { paths, full ->
            Sections(emptyList(), null, listOf(Volume(disk, "Test", VolumeStatus.READY, roots)), paths,
                geometry.columns, Access.FULL, prefs, fullSection = full)
        }.apply {
            refresh()
            frame.fraction = 1f
        }
    }

    private data class Slice(val key: String, val x: Float, val y: Float, val left: Float, val right: Float)

    private fun CatalogFrame.slices(at: Float): List<Slice> = files.mapNotNull { item ->
        if (item.cell.row.strip == null || item.alpha(at) <= 0f) return@mapNotNull null
        val x = item.x(at)
        val clip = item.clip(at)
        val l = (x + clip.left).coerceAtLeast(0f)
        val r = (x + clip.right).coerceAtMost(item.cell.row.columns.toFloat())
        if (clip.empty || r - l <= .00001f) return@mapNotNull null
        assertEquals(1f, item.alpha(at), 0f)
        Slice(item.cell.key, x, item.y(at), l, r)
    }.sortedBy { it.left }

    private fun CatalogFrame.checkStrip(slots: Int) {
        for (tick in 0..20) {
            val shown = slices(tick / 20f)
            assertTrue(shown.isNotEmpty())
            assertEquals(0f, shown.first().left, .0001f)
            assertEquals(slots.toFloat(), shown.last().right, .0001f)
            for ((a, b) in shown.zipWithNext()) {
                assertEquals("gap or overlap at tick $tick/$slots: $shown", a.right, b.left, .0001f)
                assertEquals(a.y, b.y, .01f)
            }
        }
        assertEquals(files.size, files.map { it.cell.key }.distinct().size)
    }

    private fun CatalogNavigator.change(slots: Int, action: CatalogNavigator.() -> Unit) {
        val old = frame
        val before = old.slices(old.fraction)
        action()
        if (old === frame) return
        assertEquals("interrupted strip, slots=$slots", before, frame.slices(0f))
        frame.checkStrip(slots)
    }

    private fun CatalogNavigator.toggle(id: String) = expand(requireNotNull(structure.file(key(id))))
    private fun CatalogNavigator.closeFolder() = back { fail("Unexpected exit") }

    @Test fun hundredsOfChildrenOpenFromTheActualFolderEdgeAndPushSiblingsPastTheScreen() {
        for (slots in 3..6) {
            val nav = navigator(slots, movies("left", 14) + folder("A") + movies("right", 17), "A")
            val parent = ((slots - 1) / 2).toFloat()
            nav.change(slots) { toggle("A") }
            val first = nav.frame.files.single { it.cell.key == key("A:0") }
            val peer = nav.frame.files.single { it.cell.key == key("right:0") }
            // Close occupies the first child slot. The movie sits one whole slot
            // behind it even before the shared boundary exposes the first pixel.
            assertEquals(parent + 2f, first.x(0f), 0f)
            assertTrue(first.clip(0f).empty)
            assertEquals(parent, first.x(1f), 0f)
            assertEquals(slots.toFloat(), peer.x(1f), 0f)
            assertEquals(1f, peer.alpha(.8f), 0f)
            assertTrue(nav.frame.files.size <= 2 * slots + 2)
            nav.frame.fraction = 1f
            nav.change(slots) { closeFolder() }
            assertEquals(key("A"), nav.current.value)
        }
    }

    @Test fun eitherParentOrFileRemainsHighlightedWhileCentringAndClosing() {
        for (slots in 3..6) {
            val nav = navigator(slots, listOf(folder("A")) + movies("right", 17), "A")
            for (opening in listOf(true, false)) {
                if (opening) nav.toggle("A") else nav.closeFolder()
                val keys = (0..100).map {
                    val t = it / 100f
                    val painted = nav.frame.highlighted(nav.current.value, t)
                    val visible = nav.frame.slices(t).single { part -> part.key == painted }
                    assertTrue("unreadable $slots @ $t", visible.right - visible.left >= .49f)
                    painted
                }
                if (opening) assertEquals(key("A"), keys.first())
                if (!opening && slots == 3) assertEquals(key("A:0"), keys.first())
                assertEquals(nav.current.value, keys.last())
                val expected = if (keys.first() == keys.last()) 0 else 1
                assertEquals(expected, keys.zipWithNext().count { it.first != it.second })
                nav.frame.fraction = 1f
            }
        }
    }

    private fun CatalogFrame.checkReveal(opening: Boolean) {
        val group = files.filter { move ->
            val file = move.cell.file ?: return@filter false
            file.parents.lastOrNull() == "A" && (move.clip(0f).empty || move.clip(1f).empty ||
                move.clip(0f).area < 1f || move.clip(1f).area < 1f)
        }.sortedBy { it.x(if (opening) 1f else 0f) }
        assertTrue(group.isNotEmpty())
        var prior = if (opening) 0f else Float.MAX_VALUE
        for (tick in 0..100) {
            val t = tick / 100f
            var covered = 0f
            var reachedEdge = false
            for (move in group) {
                val clip = move.clip(t)
                assertEquals(0f, clip.left, 0f)
                if (reachedEdge) assertEquals("a later card opened too soon at tick $tick", 0f, clip.right, .0001f)
                covered += clip.right
                if (clip.right < .9999f) reachedEdge = true
            }
            if (opening) assertTrue(covered >= prior) else assertTrue(covered <= prior)
            prior = covered
        }
    }

    @Test fun oneBoundaryExposesWholeTitlesInOrderAndRetractsFromTheRight() {
        for (slots in 3..6) for (index in listOf(0, 10)) {
            val roots = movies("before", index) + folder("A", movies("A", 3)) + movies("after", 10)
            val nav = navigator(slots, roots, "A")
            nav.change(slots) { toggle("A") }
            nav.frame.checkReveal(true)
            nav.frame.fraction = 1f
            nav.change(slots) { closeFolder() }
            nav.frame.checkReveal(false)
            nav.frame.fraction = .39f
            nav.change(slots) { toggle("A") }
            nav.frame.checkReveal(true)
            nav.frame.fraction = .42f
            nav.change(slots) { closeFolder() }
            nav.frame.checkReveal(false)
        }
    }

    @Test fun firstAndLastFoldersKeepTheirRenderedPositionOnImmediateReversal() {
        for (slots in 3..6) for (right in listOf(false, true)) for (t in listOf(0f, .09f, .4f, .95f)) {
            val media = movies("other", 30)
            val roots = if (right) media + folder("A") else listOf(folder("A")) + media
            val nav = navigator(slots, roots, "A")
            nav.change(slots) { toggle("A") }
            nav.frame.fraction = t
            nav.change(slots) { closeFolder() }
            nav.frame.fraction = .38f
            nav.change(slots) { toggle("A") }
            nav.frame.fraction = .17f
            nav.change(slots) { closeFolder() }
        }
    }

    @Test fun enteringANestedFolderAndReturningStartsAtEachVisibleClippedEdge() {
        val inner = folder("nested")
        val roots = movies("before", 14) + folder("A", listOf(inner)) + movies("after", 10)
        for (slots in 3..6) {
            val nav = navigator(slots, roots, "A")
            nav.change(slots) { toggle("A") }
            nav.frame.fraction = .51f
            nav.change(slots) { toggle("nested") }
            nav.frame.fraction = .33f
            nav.change(slots) { closeFolder() }
            nav.frame.fraction = .26f
            nav.change(slots) { closeFolder() }
            assertEquals(key("A"), nav.current.value)
        }
    }

    @Test fun delayedShareReplacesTheScanningCellWithoutJumpingOrOverlayingItsNeighbours() {
        val share = "smb:test"
        val parent = Item.keyOf(share, "A")
        for (slots in 3..6) {
            val view = if (slots == 6) SectionView.COMPACT else SectionView.STRIP
            val prefs = SectionSettings(listOf(share), mapOf(share to view))
            val geometry = RowGeometry(1f, 1f, slots.coerceAtMost(5), false)
            fun layout(folder: Entry, open: Boolean): CatalogLayout {
                val roots = movies("before", 24) + folder + movies("after", 12)
                val paths = if (open) mapOf(share to listOf(folder.id)) else emptyMap()
                val sections = Sections(emptyList(), null,
                    listOf(Volume(share, "Test", VolumeStatus.READY, roots)), paths,
                    geometry.columns, Access.FULL, prefs)
                return CatalogLayout(sections, geometry)
            }
            val pending = folder("A", emptyList()).copy(status = VolumeStatus.SCANNING)
            val start = 24 - (slots - 1) / 2
            val before = CatalogFrame(layout(pending, false), 0, 900, offsets = mapOf(share to start))
            val loading = CatalogFrame(layout(pending, true), 0, 900, before, parent, mapOf(share to start + 2))
            for (at in listOf(.03f, .35f, .86f, 1f)) {
                loading.fraction = at
                val loaded = CatalogFrame(layout(folder("A"), true), 0, 900, loading, parent,
                    mapOf(share to start + 2))
                assertEquals(loading.slices(at), loaded.slices(0f))
                loaded.checkStrip(slots)
                assertFalse(loaded.slices(1f).any { it.key == Item.statusKey(share, "A") })
            }
        }
    }

    @Test fun replacingASiblingAndInterruptingWithArrowsDoesNotDiscardMovingNeighbours() {
        val roots = movies("before", 12) + folder("A") + folder("B") + movies("after", 16)
        for (slots in 3..6) for ((from, to) in listOf("A" to "B", "B" to "A")) {
            val nav = navigator(slots, roots, from)
            nav.change(slots) { toggle(from) }
            nav.frame.fraction = .27f
            nav.change(slots) { choose(key(to)) }
            nav.frame.fraction = .65f
            nav.change(slots) { toggle(to) }
            nav.frame.fraction = .24f
            nav.change(slots) { move(1, 0) }
            nav.frame.fraction = .42f
            nav.change(slots) { closeFolder() }
            assertEquals(key(to), nav.current.value)
        }
    }
}
