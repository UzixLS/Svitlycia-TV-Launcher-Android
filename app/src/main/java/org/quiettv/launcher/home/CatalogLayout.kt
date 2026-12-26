package org.quiettv.launcher.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.prefs.SectionView
import kotlin.math.roundToInt

/** Coordinates of the visible window are independent of LazyColumn focus and measurement. */
internal class CatalogLayout(val sections: Sections, val geometry: RowGeometry) {
    private val edges = IntArray(sections.rows.size + 1)
    private val headings = HashMap<String, Int>()
    val step: Int

    init {
        var tallest = 0
        with(geometry) {
            for (i in 1 until sections.rows.size) {
                val section = sections.rows[i]
                if (section is SectionRow.Heading || section is SectionRow.Media ||
                    section is SectionRow.Favorites && section.strip != null) {
                    headings[section.lazyKey] = i
                }
                val heightPx = when (val row = sections.rows[i]) {
                    is SectionRow.Content -> heightFor(row).also { tallest = maxOf(tallest, it) }
                    SectionRow.Header -> 0
                    is SectionRow.Heading -> (115 * density).roundToInt()
                    is SectionRow.Message -> ((62 + 44 * font) * density).roundToInt()
                    is SectionRow.Media -> (118 * density).roundToInt()
                    is SectionRow.Favorites -> {
                        val label = if (row.first) 42 + 51 * font else 12f
                        val card = when {
                            row.view == SectionView.LIST -> 98 * font
                            row.view == SectionView.COMPACT && row.items.isNotEmpty() -> compactAppHeight(font)
                            light -> 157f
                            else -> 204f
                        }
                        ((label + card) * density).roundToInt()
                    }
                }
                edges[i + 1] = edges[i] + heightPx
            }
        }
        step = if (tallest == 0) geometry.height else tallest
    }

    fun top(row: Int) = edges[row]
    fun height(row: Int) = edges[row + 1] - edges[row]
    internal fun locate(key: String) = sections.nav.locate(key) ?: headings[key]?.let { Cell(it, 0) }
    val contentHeight get() = edges.last()

    fun centeredOrigin(row: Int, viewport: Int, shortcutSection: String? = null): Int {
        if (row == 0) return 0
        val section = sections.rows[row]
        val inset = if (section is SectionRow.Favorites) {
            ((if (section.first) 42 + 51 * geometry.font else 12f) * geometry.density).roundToInt()
        } else 0
        val header = ((if (geometry.light) 148 else 146) * geometry.density).roundToInt()
        val center = (viewport - header) / 2
        val target = top(row) + (height(row) + inset) / 2 - center
        val maxScroll = (contentHeight + geometry.margin - viewport).coerceAtLeast(0)
        // Keep the entire cell visible even when the viewport is unusually small.
        // While visiting a shortcut, keep the preceding section's tail (especially
        // a detached "Show more" button) above the viewport if there is room.
        // Ordinary scrolling, the bottom bound and the selected cell keep priority.
        val sectionStart = if (shortcutSection != null && section.sectionId == shortcutSection) {
            val heading = headings["drive:$shortcutSection"] ?: headings["heading:$shortcutSection"]
            heading?.let(::top) ?: 0
        } else 0
        val lower = (edges[row + 1] - viewport).coerceAtLeast(sectionStart)
        return target.coerceIn(lower, maxOf(lower, top(row))).coerceIn(0, maxScroll)
    }

    /** Only materialise cells at the destination and a one-row overscan, even on big jumps. */
    fun visible(origin: Int, viewport: Int, offsets: Map<String, Int>): List<Placement> = buildList {
        val margin = step
        val found = edges.binarySearch(origin - margin, fromIndex = 1)
        val start = if (found >= 0) found else (-found - 2).coerceAtLeast(1)
        for (i in start until sections.rows.size) {
            val y = edges[i] - origin
            if (y >= viewport + margin) break
            val row = sections.rows[i]
            if (row.strip != null) {
                val startColumn = offsets[row.strip] ?: 0
                val favorites = row is SectionRow.Favorites
                val inset = if (favorites) ((42 + 51 * geometry.font) * geometry.density).roundToInt() else 0
                if (favorites) add(Placement(row.lazyKey, row, null, 0f, y.toFloat(), inset))
                // Include one tile on either side while the window moves. A strip may be huge.
                val range = maxOf(0, startColumn - 1)..minOf(row.keys.lastIndex, startColumn + row.columns)
                for (j in range) {
                    val file = (row as? SectionRow.Content)?.items?.getOrNull(j)
                    add(Placement(row.keys[j], row, file, (j - startColumn).toFloat(),
                        (y + inset).toFloat(), height(i) - inset, if (favorites) j else -1))
                }
            } else if (row is SectionRow.Content) {
                row.keys.forEachIndexed { column, key ->
                    add(Placement(key, row, row.items.getOrNull(column), column.toFloat(), y.toFloat(), height(i)))
                }
            } else add(Placement(row.lazyKey, row, null, 0f, y.toFloat(), height(i)))
        }
    }
}

internal class Placement(
    val key: String, val row: SectionRow, val tile: CatalogTile?,
    val column: Float, val y: Float, val height: Int, val favorite: Int = -1,
) {
    val file get() = tile as? Item
    val inStrip get() = row.strip != null && (row is SectionRow.Content || favorite >= 0)
}

/**
 * A transition stores just the two visible windows. Common keys interpolate from the last
 * rendered coordinates. New actions can interrupt it immediately, without a scroll queue.
 */
internal class CatalogFrame(
    val layout: CatalogLayout, val origin: Int, val viewport: Int,
    previous: CatalogFrame? = null, val anchor: String? = null,
    val offsets: Map<String, Int> = emptyMap(),
    val selected: String? = null, fromSelected: String? = null,
    shortcutDirection: Int = 0,
) {
    val shortcutTransition = previous == null && shortcutDirection != 0
    // Measure from the input event, not the next recomposition. Repeated keys
    // may replace a window before its LaunchedEffect gets a second frame.
    val startedAtNanos = System.nanoTime()
    val duration = when {
        shortcutTransition -> 110
        anchor != null -> 260
        previous != null && previous.fraction < 1f -> 88
        else -> 122
    }
    private var progress by mutableFloatStateOf(if (previous == null && !shortcutTransition) 1f else 0f)
    var fraction: Float
        get() = progress
        set(value) {
            // Until the last tick, interrupted reveals need the exiting cells.
            // Afterwards even one old heading or sibling list can pin a whole drive.
            if (value >= 1f && cells.any { it.leaving }) {
                cells = cells.filterNot { it.leaving }
                if (files.any { it.leaving }) files = files.filterNot { it.leaving }
                if (chrome.any { it.leaving }) chrome = chrome.filterNot { it.leaving }
            }
            progress = value
        }
    var cells: List<Travel>
        private set
    // Unlike the canvas, chrome is consumed in composition. Recompose only
    // when an outgoing row is removed, never on every tick.
    var chrome by mutableStateOf<List<Travel>>(emptyList())
        private set
    var files: List<Travel>
        private set

    init {
        val visible = layout.visible(origin, viewport, offsets)
        cells = if (previous == null) {
            // A shortcut changes the whole window. Only destination cells
            // participate, moving together by the same small distance.
            val shift = 7f * layout.geometry.density * shortcutDirection.coerceIn(-1, 1)
            // The one-row overscan is for continuous scrolling only. Sliding it in
            // here would briefly expose text from the previous section at the edge.
            val window = if (shortcutTransition) visible.filter { it.y < viewport && it.y + it.height > 0 } else visible
            window.map { Travel(it, it.column, it.y + shift, it.column, it.y) }
        } else {
            val t = previous.fraction
            // Exclude the opposite representation when a user changes a view setting.
            // Neither chrome nor semantics may see duplicate identities.
            val live = previous.cells.filterNot { it.leaving }
            val old = if (t >= 1f) live else {
                val retiring = previous.cells.filter {
                    it.leaving && (anchor != null || previous.anchor != null || it.cell.inStrip) &&
                        it.clip(t).area * it.cell.height >= 1f && it.y(t) < previous.viewport &&
                        it.y(t) + it.cell.height > 0f
                }
                // Earlier exits are behind the newest ones. Never accumulate
                // an unbounded chain on a sequence of interrupted openings.
                live + retiring.takeLast(maxOf(live.size, visible.size))
            }
            val types = visible.associate { it.key to it.inStrip }
            val compatible = old.filter { (types[it.cell.key] ?: it.cell.inStrip) == it.cell.inStrip }
            val main = VerticalMotion(previous, layout, origin, viewport, anchor, visible, live)
            val vertical = main.plan(visible.filterNot { it.inStrip }, compatible.filterNot { it.cell.inStrip })
            val strips = stripMotion(previous, layout, origin, offsets, anchor,
                visible.filter { it.inStrip }, compatible.filter { it.cell.inStrip })
            val rows = if (anchor != null || previous.anchor != null && t < 1f) listReveal(vertical) else vertical
            rows + strips.map { main.alignStrip(it) }
        }
        chrome = cells.filter { it.cell.tile == null }
        files = cells.filter { it.cell.tile != null }
    }

    // Capture only the painted key. Holding the previous frame would retain
    // every preceding layout when the same folder is opened repeatedly.
    private val previousFocus = if (anchor == null || previous == null) null else
        (fromSelected ?: previous.selected)?.let { previous.highlighted(it, previous.fraction) }

    private fun Travel.exposed(t: Float): Float {
        val box = clip(t)
        if (box.empty) return 0f
        val top = y(t)
        val height = cell.height
        val bottom = minOf(viewport.toFloat(), top + box.bottom * height)
        val visibleHeight = (bottom - maxOf(0f, top + box.top * height)).coerceAtLeast(0f)
        val left = x(t)
        val right = minOf(cell.row.columns.toFloat(), left + box.right)
        return (right - maxOf(0f, left + box.left)).coerceAtLeast(0f) * visibleHeight / height
    }

    /** Hand over the highlight once the destination can be read. A closing
     * folder can still be outside the viewport when the first frame is drawn. */
    fun highlighted(active: String, t: Float): String {
        if (anchor == null || t >= 1f || active != selected) return active
        val next = files.firstOrNull { !it.leaving && it.cell.key == active } ?: return active
        val entering = next.exposed(t)
        if (entering >= .91f) return active
        val from = previousFocus ?: anchor
        val prior = files.firstOrNull { it.cell.key == from } ?: return active
        return if (prior.exposed(t) > entering) from else active
    }

    fun shownY(key: String) = cells.firstOrNull { it.cell.key == key && !it.leaving }
        ?.y(fraction)?.roundToInt()
}

internal fun compactAppHeight(font: Float) = 116f + 80f * font

/** No layout overscan, outgoing cells or not-yet-visible incoming cells reach the loader. */
internal fun CatalogFrame.visibleThumbnails(active: String): Pair<List<CatalogTile>, Set<String>> {
    val selected = layout.sections.row(active)
    val visible = ArrayList<CatalogTile>()
    val posters = mutableSetOf<String>()
    var priority = 0
    val t = fraction
    for (motion in files) {
        val cell = motion.cell
        val row = cell.row as? SectionRow.Content ?: continue
        if (!row.thumbnails || motion.leaving || motion.alpha(t) <= 0f) continue
        val mask = motion.clip(t)
        if (mask.empty) continue
        if (cell.column < 0 || cell.column >= row.columns || cell.y >= viewport || cell.y + cell.height <= 0) continue
        val x = motion.x(t)
        val y = motion.y(t)
        if (x + mask.right <= 0 || x + mask.left >= row.columns ||
            y + cell.height * mask.top >= viewport || y + cell.height * mask.bottom <= 0) continue
        val tile = cell.tile ?: continue
        when (tile) {
            is Program -> if (row.compact) posters.add(tile.key)
            is RecentTile -> {
                if (tile.artwork == null) continue
                if (row.compact && tile.artwork is Program) posters.add(tile.key)
            }
            is Item -> if (tile.status != null || tile.close || tile.entry.kind == Kind.FOLDER ||
                tile.entry.kind == Kind.OTHER) continue
        }
        when {
            cell.key == active -> { visible.add(0, tile); priority++ }
            row === selected -> visible.add(priority++, tile)
            else -> visible.add(tile)
        }
    }
    return visible to posters
}
