package org.quiettv.launcher.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.prefs.SectionView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Coordinates of the visible window are independent of LazyColumn focus and measurement. */
internal class CatalogLayout(val sections: Sections, val geometry: RowGeometry) {
    private val edges = IntArray(sections.rows.size + 1)
    val step: Int

    init {
        var tallest = 0
        with(geometry) {
            for (i in 1 until sections.rows.size) {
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
    val contentHeight get() = edges.last()

    fun centeredOrigin(row: Int, viewport: Int): Int {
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
        val lower = (edges[row + 1] - viewport).coerceAtLeast(0)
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
}

internal class Travel(
    val cell: Placement, private val x0: Float, private val y0: Float,
    private val x1: Float, private val y1: Float, private val fromAlpha: Float, val leaving: Boolean,
) {
    fun x(t: Float) = x0 + (x1 - x0) * t
    fun y(t: Float) = y0 + (y1 - y0) * t
    // Retire outgoing captions in the first ~28 ms. Their replacements start moving
    // immediately but become legible only once the old text has left the same pixels.
    fun alpha(t: Float) = when {
        leaving -> fromAlpha * (1f - 4f * t).coerceAtLeast(0f)
        fromAlpha == 0f -> ((t - .12f) * 1.6f).coerceIn(0f, 1f)
        else -> fromAlpha + (1f - fromAlpha) * t
    }
}

/**
 * A transition stores just the two visible windows. Common keys interpolate from the last
 * rendered coordinates. New actions can interrupt it immediately, without a scroll queue.
 */
internal class CatalogFrame(
    val layout: CatalogLayout, val origin: Int, val viewport: Int,
    previous: CatalogFrame? = null, val anchor: String? = null,
    val offsets: Map<String, Int> = emptyMap(),
) {
    // Measure from the input event, not the next recomposition. Repeated keys
    // may replace a window before its LaunchedEffect gets a second frame.
    val startedAtNanos = System.nanoTime()
    val duration = when {
        anchor != null -> 184
        previous != null && previous.fraction < 1f -> 88
        else -> 122
    }
    var fraction by mutableFloatStateOf(if (previous == null) 1f else 0f)
    val cells: List<Travel>
    val chrome: List<Travel>
    val files: List<Travel>

    init {
        val visible = layout.visible(origin, viewport, offsets)
        val old = previous?.cells?.associateByTo(LinkedHashMap()) { it.cell.key }
        val step = layout.step.toFloat()
        val pan = if (previous == null || anchor != null) 0f else
            (origin - previous.origin).toFloat().coerceIn(-step * 1.5f, step * 1.5f)
        val t = previous?.fraction ?: 1f
        val incoming = ArrayList<Travel>(visible.size)
        val entries = ArrayList<Travel>(visible.size * 2)
        for (cell in visible) {
            val last = old?.remove(cell.key)
            val matched = last != null && abs(last.y(t) - cell.y) <= maxOf(step * 2.5f, viewport.toFloat())
            val strip = cell.row.strip?.takeIf { cell.row is SectionRow.Content || cell.favorite >= 0 }
            val offset = when {
                previous == null -> 0f
                strip != null && anchor != null -> 0f
                anchor != null -> -step * .43f
                else -> pan
            }
            val y0 = if (matched) last!!.y(t) else cell.y + offset
            val x0 = when {
                matched -> last!!.x(t)
                strip == null || previous == null -> cell.column
                anchor != null -> cell.column - .5f
                else -> {
                    val distance = (offsets[strip] ?: 0) - (previous.offsets[strip] ?: 0)
                    cell.column + distance.coerceIn(-1, 1)
                }
            }
            val alpha = when {
                previous == null -> 1f
                matched -> last!!.alpha(t)
                anchor == null -> 1f
                else -> 0f
            }
            val travel = Travel(cell, x0, y0, cell.column, cell.y, alpha, false)
            incoming.add(travel)
        }
        // Never keep a chain of old layouts, even under very fast held keys.
        old?.values?.forEach { last ->
            if (!last.leaving && last.alpha(t) > 0) {
                val y = last.y(t)
                val to = if (anchor == null) y - pan else if (last.cell.row.strip != null) y else y - step * .4f
                entries.add(Travel(last.cell, last.x(t), y, last.x(t), to, last.alpha(t), true))
            }
        }
        entries.addAll(incoming)
        cells = entries
        chrome = entries.filter { it.cell.tile == null }
        files = entries.filter { it.cell.tile != null }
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
        if (cell.column < 0 || cell.column >= row.columns || cell.y >= viewport || cell.y + cell.height <= 0) continue
        val x = motion.x(t)
        val y = motion.y(t)
        if (x + 1 <= 0 || x >= row.columns || y >= viewport || y + cell.height <= 0) continue
        val tile = cell.tile ?: continue
        when (tile) {
            is Program -> if (row.compact) posters.add(tile.key)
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
