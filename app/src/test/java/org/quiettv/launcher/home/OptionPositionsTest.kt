package org.quiettv.launcher.home

import org.junit.Assert.*
import org.junit.Test

class OptionPositionsTest {
    private val rows = List(25) { "entry$it" }

    private fun OptionPosition.restoreIn(keys: List<String>, pixels: Int = 90): OptionRestore? =
        restore(keys.size, pixels) { id -> keys.indexOf(id).takeIf { it >= 0 } }

    private val parent = OptionPosition(rows[13], 13, rows[7], 7, 23, 90)

    @Test fun delayedLayoutCannotUndoAnyOfThreeQuickStepsInEitherDirection() {
        val choices = rows.take(6)
        var selected: String? = null
        fun layout(rendered: String) {
            if (canApplyOptionFocus(rendered, selected) { choices.indexOf(it).takeIf { i -> i >= 0 } }) {
                selected = rendered
            }
        }
        layout(choices.first())
        assertEquals(choices.first(), selected)
        for (index in listOf(1, 2, 3, 2, 1, 0)) {
            val earlier = requireNotNull(selected)
            selected = choices[index]
            layout(earlier)
            assertEquals(choices[index], selected)
        }
        selected = "removed"
        layout(choices.last())
        assertEquals(choices.last(), selected)
    }

    @Test fun nestedPagesKeepIndependentSelectionAndPartialTopRowsForOneOpenSession() {
        val session = OptionPositions()
        val quick = OptionPosition("SETTINGS", 2, "APPS", 0, 0, 90)
        val child = OptionPosition("limit", 6, "show", 0, 18, 90)
        val sibling = OptionPosition("mode", 1, "list", 0, 0, 90)
        session.save("QUICK", "main", quick)
        session.save("SETTINGS", "main", parent)
        session.save("SECTIONS", "section:recent", child)
        session.save("SECTIONS", "section:usb", sibling)
        assertSame(child, session.read("SECTIONS", "section:recent"))
        assertSame(sibling, session.read("SECTIONS", "section:usb"))
        assertSame(quick, session.read("QUICK", "main"))
        val restored = requireNotNull(session.read("SETTINGS", "main")?.restoreIn(rows))
        assertEquals(13, restored.index)
        assertEquals(OptionWindow(7, 23), restored.window.showing(restored.index, rows.size, 90, 660))
        assertNull(OptionPositions().read("SETTINGS", "main"))
    }

    @Test fun translatedLabelsAndChangedValuesNeverServeAsKeys() {
        val english = rows.map { Choice(it, "Option", "Off") {} }
        val ukrainian = rows.map { Choice(it, "Пункт", "Увімкнено") {} }
        assertEquals(parent.restoreIn(english.map { it.id }), parent.restoreIn(ukrainian.map { it.id }))
    }

    @Test fun insertingRowsBeforeTheWindowKeepsBothLogicalRowsAtTheirOldScreenCoordinates() {
        val keys = listOf("earlier", "another") + rows
        val restored = requireNotNull(parent.restoreIn(keys))
        assertEquals(15, restored.index)
        assertEquals(OptionWindow(9, 23), restored.window)
        assertEquals(6 * 90 - 23, (restored.index - restored.window.first) * 90 - restored.window.offset)
    }

    @Test fun changedRowsInsideTheWindowDoNotDisplaceTheSelection() {
        for (keys in listOf(rows - rows[10], rows.take(9) + "new" + rows.drop(9))) {
            val restored = requireNotNull(parent.restoreIn(keys))
            assertEquals(parent.selection, keys[restored.index])
            assertEquals(6, restored.index - restored.window.first)
            assertEquals(23, restored.window.offset)
        }
    }

    @Test fun removedFocusSelectsItsSuccessorOrTheLastRemainingItem() {
        val removed = rows - parent.selection
        val next = requireNotNull(parent.restoreIn(removed))
        assertEquals(rows[14], removed[next.index])
        assertEquals(OptionWindow(7, 23), next.window)
        val short = requireNotNull(parent.restoreIn(rows.take(5)))
        assertEquals(4, short.index)
        assertEquals(OptionWindow(0, 0), short.window.showing(short.index, 5, 90, 620))
        assertNull(parent.restoreIn(emptyList()))
    }

    @Test fun removingTopAnchorPreservesTheSelectedRowsRelativeOffset() {
        val keys = rows - parent.first
        val restored = requireNotNull(parent.restoreIn(keys))
        assertEquals(12, restored.index)
        assertEquals(OptionWindow(6, 23), restored.window)
    }

    @Test fun scaleChangePreservesFractionThenRevealsOnlyTheMissingPart() {
        val larger = requireNotNull(parent.restoreIn(rows, 135))
        assertEquals(OptionWindow(7, 35), larger.window)
        assertEquals(larger.window, larger.window.showing(13, rows.size, 135, 940))
        val small = larger.window.showing(13, rows.size, 135, 580)
        assertEquals(580, (13 - small.first + 1) * 135 - small.offset)
        assertEquals(OptionWindow(7, 0), larger.window.showing(7, rows.size, 135, 580))
        assertEquals(OptionWindow(13, 0), small.showing(13, rows.size, 135, 75))
        assertEquals(0, scaledOffset(91, 0, 135))
        assertEquals(89, scaledOffset(999, 90, 90))
    }

    @Test fun fittingTheLastPageRetainsItsRealPartialOffsetRatherThanResettingToTheSelection() {
        val end = OptionWindow(17, 81).showing(24, 25, 90, 679)
        assertEquals(OptionWindow(17, 41), end)
        assertEquals(end, end.showing(24, 25, 90, 679))
        val many = OptionWindow(0, 0).showing(Int.MAX_VALUE - 1, Int.MAX_VALUE, 240, 720)
        assertEquals(OptionWindow(Int.MAX_VALUE - 3, 0), many)
    }

    @Test fun successfulCreationOverridesAddOnlyForItsOwnParentPage() {
        val positions = OptionPositions()
        val add = OptionPosition("add", 0, "add", 0, 0, 90)
        positions.save("IPTV", "main", add)
        positions.save("NETWORK", "main", add)
        positions.save("IPTV", "edit:one", parent)
        positions.focusAdded("IPTV", "new")
        val created = requireNotNull(positions.read("IPTV", "main"))
        val keys = listOf("add", "old", "new")
        assertEquals(2, created.restoreIn(keys)?.index)
        assertEquals(0, created.restoreIn(keys.dropLast(1))?.index)
        assertSame(parent, positions.read("IPTV", "edit:one"))
        assertSame(add, positions.read("NETWORK", "main"))
    }

    @Test fun largeAlbumListsFindStableIdsWithoutConstructingOffscreenRows() {
        var allocated = 0
        val options = IndexedChoices(100_000, stableId = { "album" + (it + 1) }) { _, id ->
            allocated++
            Choice(id, "Album") {}
        }
        assertEquals(87_001, options.storedIndex("album87002", 87_001))
        assertEquals("album87002", options.storedId(87_001))
        assertEquals(12, options.storedIndex("album13", 11))
        assertEquals(0, allocated)
    }
}
