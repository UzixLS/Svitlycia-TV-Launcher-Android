package org.quiettv.launcher.home

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import kotlin.math.abs
import kotlin.math.roundToInt

/** Coordinates of the visible window are independent of LazyColumn focus and measurement. */
internal class CatalogLayout(val sections: Sections, val geometry: RowGeometry) {
    private val edges = IntArray(sections.rows.size + 1)

    init {
        with(geometry) {
            for (i in 1 until sections.rows.size) {
                val heightPx = when (val row = sections.rows[i]) {
                    is SectionRow.Files -> height
                    SectionRow.Header -> 0
                    is SectionRow.Drive -> (115 * density).roundToInt()
                    is SectionRow.Message -> ((62 + 44 * font) * density).roundToInt()
                    is SectionRow.Media -> (118 * density).roundToInt()
                    is SectionRow.Favorites -> {
                        val label = if (row.first) 42 + 51 * font else 12f
                        ((label + if (light) 157 else 204) * density).roundToInt()
                    }
                }
                edges[i + 1] = edges[i] + heightPx
            }
        }
    }

    fun top(row: Int) = edges[row]
    fun height(row: Int) = edges[row + 1] - edges[row]

    /** Only materialise cells at the destination and a one-row overscan, even on big jumps. */
    fun visible(origin: Int, viewport: Int): List<Placement> = buildList {
        val margin = geometry.height
        val found = edges.binarySearch(origin - margin, fromIndex = 1)
        val start = if (found >= 0) found else (-found - 2).coerceAtLeast(1)
        for (i in start until sections.rows.size) {
            val y = edges[i] - origin
            if (y >= viewport + margin) break
            val row = sections.rows[i]
            if (row is SectionRow.Files) {
                row.items.forEachIndexed { column, item ->
                    add(Placement(item.key, row, item, column.toFloat(), y.toFloat(), height(i)))
                }
            } else add(Placement(row.lazyKey, row, null, 0f, y.toFloat(), height(i)))
        }
    }
}

internal class Placement(
    val key: String, val row: SectionRow, val file: Item?,
    val column: Float, val y: Float, val height: Int,
)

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
) {
    val duration = if (anchor == null) 118 else 212
    var fraction by mutableFloatStateOf(if (previous == null) 1f else if (anchor == null) .16f else 0f)
    val cells: List<Travel>
    val chrome: List<Travel>
    val files: List<Travel>

    init {
        val visible = layout.visible(origin, viewport)
        val old = previous?.cells?.associateByTo(LinkedHashMap()) { it.cell.key }
        val step = layout.geometry.height.toFloat()
        val pan = if (previous == null || anchor != null) 0f else
            (origin - previous.origin).toFloat().coerceIn(-step * 1.5f, step * 1.5f)
        val t = previous?.fraction ?: 1f
        val incoming = ArrayList<Travel>(visible.size)
        val entries = ArrayList<Travel>(visible.size * 2)
        var fixed: Travel? = null
        for (cell in visible) {
            val last = old?.remove(cell.key)
            val pinned = cell.key == anchor
            val matched = last != null && abs(last.y(t) - cell.y) <= step * 2.5f
            val offset = when {
                pinned || previous == null -> 0f
                anchor != null -> -step * .43f
                else -> pan
            }
            val y0 = if (!pinned && matched) last!!.y(t) else cell.y + offset
            val x0 = if (last != null && (pinned || matched)) last.x(t) else cell.column
            val alpha = when {
                pinned || previous == null -> 1f
                matched -> last!!.alpha(t)
                anchor == null -> 1f
                else -> 0f
            }
            val travel = Travel(cell, x0, y0, cell.column, cell.y, alpha, false)
            if (pinned) fixed = travel else incoming.add(travel)
        }
        // Never keep a chain of old layouts, even under very fast held keys.
        old?.values?.forEach { last ->
            if (!last.leaving && last.alpha(t) > 0) {
                val y = last.y(t)
                val to = if (anchor == null) y - pan else y - step * .4f
                entries.add(Travel(last.cell, last.x(t), y, last.x(t), to, last.alpha(t), true))
            }
        }
        entries.addAll(incoming)
        fixed?.let(entries::add)
        cells = entries
        chrome = entries.filter { it.cell.file == null }
        files = entries.filter { it.cell.file != null }
    }

    fun shownY(key: String) = cells.firstOrNull { it.cell.key == key && !it.leaving }
        ?.y(fraction)?.roundToInt()
}
