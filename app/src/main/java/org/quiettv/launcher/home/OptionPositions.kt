package org.quiettv.launcher.home

/** Session state. Store IDs and layout coordinates only, never Choice callbacks, labels or values. */
internal class OptionPositions {
    private val saved = mutableMapOf<Pair<String, String>, OptionPosition>()

    fun read(menu: String, page: String) = saved[menu to page]

    fun save(menu: String, page: String, position: OptionPosition) {
        saved[menu to page] = position
    }

    fun focusAdded(menu: String, id: String) {
        val root = menu to "main"
        val previous = saved[root] ?: return
        saved[root] = previous.copy(selection = id, retargeted = true)
    }
}

internal data class OptionPosition(
    val selection: String, val index: Int,
    val first: String, val firstIndex: Int, val offset: Int, val rowHeight: Int,
    val retargeted: Boolean = false,
) {
    /** The anchor and selection move independently on insertion, removal and reordering. */
    fun restore(count: Int, height: Int, locate: (String) -> Int?): OptionRestore? {
        if (count <= 0) return null
        val same = locate(selection)?.takeIf { it in 0 until count }
        val selected = same ?: index.coerceIn(0, count - 1)
        // When an intermediate row appears or disappears, keeping the old top ID
        // would move the focused item. Prefer its exact position when possible.
        val target = (selected.toLong() - index + firstIndex).coerceIn(0, count - 1L).toInt()
        val top = if (same != null && !retargeted) target
        else locate(first)?.takeIf { it in 0 until count } ?: target
        return OptionRestore(selected, OptionWindow(top, scaledOffset(offset, rowHeight, height)))
    }

    fun selectedIndex(count: Int, locate: (String) -> Int?): Int =
        locate(selection)?.takeIf { it in 0 until count } ?: index.coerceIn(0, (count - 1).coerceAtLeast(0))
}

/** A delayed layout may replace a missing (or initially unset) selection,
 * but it must never move a still-valid selection made by a newer key press. */
internal inline fun canApplyOptionFocus(
    rendered: String, selected: String?, locate: (String) -> Int?,
): Boolean = selected == null || selected == rendered || locate(selected) == null

internal data class OptionRestore(val index: Int, val window: OptionWindow)

/** Preserve the fraction of a cut-off row rather than the old physical pixel count. */
internal fun scaledOffset(offset: Int, oldHeight: Int, height: Int): Int {
    if (oldHeight <= 0 || height <= 0) return 0
    return ((offset.coerceIn(0, oldHeight - 1).toLong() * height + oldHeight / 2) / oldHeight)
        .coerceAtMost(height.toLong() - 1).toInt()
}

internal data class OptionWindow(val first: Int, val offset: Int) {
    /** Keep an already visible selection at exactly the same Y. On resize only
     * scroll the minimum required to fit the selection and respect the end. */
    fun showing(index: Int, count: Int, height: Int, viewport: Int): OptionWindow {
        if (count <= 0 || height <= 0 || viewport <= 0) return this
        val selected = index.coerceIn(0, count - 1).toLong() * height
        val end = (count.toLong() * height - viewport).coerceAtLeast(0L)
        val low = (selected + height - viewport).coerceIn(0L, selected)
        val high = minOf(end, selected)
        val top = (first.toLong() * height + offset).coerceIn(low, high)
        return OptionWindow((top / height).toInt(), (top % height).toInt())
    }
}
