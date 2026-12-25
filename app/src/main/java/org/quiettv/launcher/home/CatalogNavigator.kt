package org.quiettv.launcher.home

import androidx.compose.runtime.*
import kotlin.math.roundToInt

/** Position belongs only to the current launcher session. */
internal class HomeCursor {
    var selected by mutableStateOf("")
    var column = 0
    var paths = emptyMap<String, List<String>>()
    var selectedY: Int? = null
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

/** Commands commit a complete window synchronously. Visual interpolation never owns focus. */
internal class CatalogNavigator(
    private val cursor: HomeCursor,
    private val geometry: RowGeometry,
    private val build: (Map<String, List<String>>) -> Sections,
) {
    private var layout = CatalogLayout(build(cursor.paths), geometry)
    private var viewport = (930 * geometry.density).roundToInt()
    var frame by mutableStateOf(CatalogFrame(layout, 0, viewport))
        private set
    val structure get() = frame.layout.sections
    val current = derivedStateOf { cursor.selected.takeIf { it in structure.nav } ?: structure.start }
    val pageSize get() = (viewport / geometry.height - 1).coerceAtLeast(2)

    private fun set(key: String, resetColumn: Boolean = true) {
        cursor.selected = key
        if (resetColumn) cursor.column = layout.sections.nav.locate(key)?.col ?: 0
    }

    private fun rebuild(paths: Map<String, List<String>>) {
        if (cursor.paths == paths) return
        cursor.paths = paths
        layout = CatalogLayout(build(paths), geometry)
    }

    private fun present(origin: Int, anchor: String? = null, animate: Boolean = true) {
        cursor.selectedY = layout.sections.nav.locate(cursor.selected)?.let { layout.top(it.row) - origin }
        if (layout == frame.layout && origin == frame.origin && viewport == frame.viewport) return
        frame = CatalogFrame(layout, origin, viewport, frame.takeIf { animate }, anchor)
    }

    fun resize(height: Int) {
        if (height <= 0 || viewport == height) return
        viewport = height
        refresh()
    }

    fun top() {
        rebuild(emptyMap())
        set(layout.sections.start)
        present(0)
    }

    fun back(exit: () -> Unit) {
        when (val target = structure.back(current.value)) {
            is BackTarget.Collapse -> expand(target.folder)
            is BackTarget.DriveStart -> {
                rebuild(emptyMap())
                set(target.key)
                val cell = layout.sections.nav.locate(target.key) ?: return top()
                val heading = layout.top(cell.row - 1)
                present(heading.coerceAtLeast(0))
            }
            BackTarget.Top -> top()
            BackTarget.AtStart -> if (cursor.paths.isNotEmpty()) top() else exit()
        }
    }

    fun expand(node: Item) {
        val key = Item.keyOf(node.volume, node.entry.id)
        val old = structure.nav.locate(key) ?: return
        val targetY = layout.top(old.row) - frame.origin
        val oldY = frame.shownY(key) ?: targetY
        val (path, target) = node.toggle()
        val paths = if (path.isEmpty()) cursor.paths - node.volume else cursor.paths + (node.volume to path)
        rebuild(paths)
        val next = layout.sections
        val cell = next.nav.locate(key) ?: return top()
        // The parent can be far above the screen when Back closes a long folder.
        // Only in that case, or when scrolling past a clipped edge, bring it back into view.
        val full = 0..(viewport - geometry.height)
        val y = when {
            oldY in full -> oldY
            targetY in full -> targetY
            else -> geometry.margin
        }
        val opening = !node.close && !node.expanded
        set(if (opening) geometry.fitChild(next, key, node.firstChildFileKey(), target, y, viewport) else target)
        // Do not clamp origin: even the first or last item may be pinned in mid-window.
        present(layout.top(cell.row) - y, key)
    }

    fun choose(key: String) {
        if (key in structure.nav) set(key)
    }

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

    /** Preserve session position when media/app metadata refreshes, never write it to disk. */
    fun refresh() {
        val key = current.value
        if (key != cursor.selected) {
            cursor.selectedY = null
            set(key)
        }
        reveal(key, restoring = true)
    }

    private fun reveal(key: String, restoring: Boolean = false) {
        val cell = structure.nav.locate(key) ?: return
        val row = structure.rows[cell.row]
        if (cell.row == 0 || row is SectionRow.Favorites && row.first || row is SectionRow.Media) {
            present(0, animate = !restoring)
            return
        }
        val file = structure.file(key)
        val reserve = geometry.below(file != null && file.isFolder && !file.expanded && !file.close)
        val upper = geometry.margin
        val lower = (viewport - layout.height(cell.row) - reserve - geometry.margin).coerceAtLeast(upper)
        val top = layout.top(cell.row)
        val y = if (restoring) cursor.selectedY ?: (top - frame.origin) else top - frame.origin
        present(top - y.coerceIn(upper, lower), animate = !restoring)
    }
}
