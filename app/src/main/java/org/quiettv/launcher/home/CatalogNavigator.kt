package org.quiettv.launcher.home

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import kotlin.math.roundToInt

/** Position belongs only to the current launcher session. */
internal class HomeCursor {
    var selected by mutableStateOf("")
    var column = 0
    var paths = emptyMap<String, List<String>>()
    var pinned by mutableStateOf(false)
}

/** The space below a folder is reserved while moving onto it, never after it opens. */
internal data class RowGeometry(val density: Float, val font: Float, val columns: Int, val light: Boolean) {
    val margin = (12 * density).roundToInt()
    val height = ((if (columns == 1) 74 else if (light) 246 else 188) * density * font).roundToInt()

    fun below(folder: Boolean) = when {
        !folder -> 0
        columns == 1 -> 2 * height
        else -> height
    }

    fun fitChild(
        structure: Sections, folder: String, preferred: String?, fallback: String,
        y: Int, viewport: Int,
    ): String {
        val origin = structure.nav.locate(folder) ?: return fallback
        fun fits(key: String): Boolean {
            val row = structure.nav.locate(key)?.row ?: return false
            return y + (row - origin.row + 1) * height <= viewport
        }
        // A nested directory might itself contain hundreds of folders before its first movie.
        if (preferred != null && fits(preferred)) return preferred
        return if (fits(fallback)) fallback else folder
    }
}

/**
 * File identity outlives the row it happens to occupy. In a grid the row's first key can
 * change as well. Submit the new model and scroll request together, before measurement.
 */
internal class CatalogNavigator(
    private val cursor: HomeCursor,
    private val scroll: LazyListState,
    private val geometry: RowGeometry,
    private val build: (Map<String, List<String>>) -> Sections,
) {
    var structure by mutableStateOf(build(cursor.paths))
        private set
    val current = derivedStateOf { cursor.selected.takeIf { it in structure.nav } ?: structure.start }
    private val viewport get() = scroll.layoutInfo.viewportSize.height
    private fun visible(row: Int) = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index == row }

    private fun set(key: String, resetColumn: Boolean = true) {
        cursor.selected = key
        if (resetColumn) cursor.column = structure.nav.locate(key)?.col ?: 0
    }

    private fun rebuild(paths: Map<String, List<String>>) {
        if (cursor.paths == paths) return
        cursor.paths = paths
        structure = build(paths)
    }

    fun top(collapse: Boolean = true) {
        if (collapse) rebuild(emptyMap())
        set(structure.start)
        cursor.pinned = false
        scroll.requestScrollToItem(1)
    }

    fun back(exit: () -> Unit) {
        when (val target = structure.back(current.value)) {
            is BackTarget.Collapse -> expand(target.folder)
            is BackTarget.DriveStart -> {
                rebuild(emptyMap())
                set(target.key)
                val cell = structure.nav.locate(target.key) ?: return top()
                cursor.pinned = false
                // The first file can lie below thousands of folders.
                val heading = structure.rows.getOrNull(cell.row - 1) is SectionRow.Drive
                val y = if (heading) (115 * geometry.density).roundToInt() else geometry.margin
                scroll.requestScrollToItem(cell.row, -y)
            }
            BackTarget.Top -> top()
            BackTarget.AtStart -> if (cursor.paths.isNotEmpty()) top() else exit()
        }
    }

    fun expand(node: Item) {
        val key = Item.keyOf(node.volume, node.entry.id)
        val old = structure.nav.locate(key) ?: return
        val oldY = visible(old.row)?.offset?.takeIf { it >= 0 }
        val (path, target) = node.toggle()
        val paths = if (path.isEmpty()) cursor.paths - node.volume else cursor.paths + (node.volume to path)
        rebuild(paths)
        val cell = structure.nav.locate(key) ?: return top()
        val y = oldY ?: geometry.margin
        cursor.pinned = true
        val opening = !node.close && !node.expanded
        set(if (opening) geometry.fitChild(structure, key, node.firstChildFileKey(), target, y, viewport) else target)
        // The extra space at both ends lets a near-first or near-last folder keep exactly
        // this coordinate even when several thousand siblings just disappeared above it.
        scroll.requestScrollToItem(cell.row, -y)
    }

    fun choose(key: String) = set(key)

    fun move(dx: Int, dy: Int) {
        val key = current.value
        val from = structure.row(key)
        val wrap = dx != 0 && geometry.columns > 1 && from is SectionRow.Files
        val next = structure.nav.move(key, dx, dy, wrap, cursor.column)
        val to = structure.row(next)
        if (next == key || wrap && to !is SectionRow.Files) return
        val entered = to is SectionRow.Files &&
            (from !is SectionRow.Files || to.items.first().volume != from.items.first().volume)
        set(next, dx != 0 || entered)
        reveal(next)
    }

    /** Called on a new data set or visual mode, never on a normal expansion or player exit. */
    fun refresh() {
        val key = current.value
        if (key != cursor.selected) set(key)
        if (key == structure.start) top(collapse = false) else reveal(key)
    }

    private fun reveal(key: String) {
        val cell = structure.nav.locate(key) ?: return
        val row = structure.rows[cell.row]
        if (cell.row == 0 || row is SectionRow.Favorites && row.first || row is SectionRow.Media) {
            cursor.pinned = false
            scroll.requestScrollToItem(1)
            return
        }
        val window = viewport
        if (window <= 0) return
        val item = visible(cell.row)
        val height = item?.size ?: when (row) {
            is SectionRow.Files -> geometry.height
            is SectionRow.Favorites -> ((if (geometry.light) 169 else 216) * geometry.density).roundToInt()
            else -> (120 * geometry.density).roundToInt()
        }
        val file = structure.file(key)
        val reserve = geometry.below(file != null && file.isFolder && !file.expanded && !file.close)
        val upper = geometry.margin
        val lower = (window - height - reserve - geometry.margin).coerceAtLeast(upper)
        val y = item?.offset
        if (y != null && y in upper..lower) return
        val above = y?.let { it < upper } ?: (cell.row <= scroll.firstVisibleItemIndex)
        val desired = if (above) upper else lower
        scroll.requestScrollToItem(cell.row, -desired)
    }
}
