package org.quiettv.launcher.home

/**
 * Only the two windows participate. The navigation index locates an offscreen
 * sibling in constant time, including on a drive with thousands of children.
 * No prior frame or catalogue is retained by the resulting Travel objects.
 */
internal class VerticalMotion(
    private val previous: CatalogFrame, private val layout: CatalogLayout, private val origin: Int,
    private val viewport: Int, private val anchor: String?,
    visible: List<Placement>, live: List<Travel>,
) {
    private val before = previous.layout
    private val t = previous.fraction
    private val boundary = viewport + maxOf(before.step, layout.step) * 2f
    private val pan = (origin - previous.origin).toFloat().coerceIn(-boundary, boundary)
    private val starts = previous.cells.associateBy { it.cell.key }
    private val seam = CellClip(top = 1f)
    private val source = if (anchor == null) null else Window(before, previous.origin, live.map { it.cell })
    private val destination = if (anchor == null) null else Window(layout, origin, visible)

    init {
        if (source != null && destination != null) {
            for (cell in visible) source.include(cell, cell.y)
            for (last in live) destination.include(last.cell, last.y(t))
        }
    }

    /** A directory may insert many screens of rows. The neighbouring block
     * only needs to travel to the last row that is actually animated. Keep
     * its own internal spacing intact and reverse the operation on collapse. */
    private class Window(val layout: CatalogLayout, val origin: Int, cells: List<Placement>) {
        val first = cells.minOfOrNull { it.y } ?: 0f
        val last = cells.maxOfOrNull { it.y + it.height } ?: 0f
        var above = Float.NEGATIVE_INFINITY
        var below = Float.POSITIVE_INFINITY

        fun include(cell: Placement, y: Float) {
            val at = layout.locate(cell.key) ?: return
            val top = layout.top(at.row) - origin
            if (top >= last) below = minOf(below, y)
            if (top + layout.height(at.row) <= first) above = maxOf(above, y + cell.height)
        }

        fun project(top: Int, height: Int, y: Float): Float = when {
            top >= last && below.isFinite() -> last + (y - below).coerceAtLeast(0f)
            top + height <= first && above.isFinite() -> first + (y - above).coerceAtMost(-height.toFloat())
            else -> top.toFloat()
        }
    }

    private fun projected(other: CatalogLayout, at: Int, cell: Placement, y: Float): Float? {
        val slot = other.locate(cell.key) ?: return null
        val top = other.top(slot.row) - at
        val inset = if (cell.favorite >= 0) other.height(slot.row) - cell.height else 0
        val window = if (other === before) source else destination
        if (window != null) return window.project(top + inset, cell.height, y)
        return (top + inset).toFloat().coerceIn(y - boundary, y + boundary)
    }

    /** When an entire strip enters/leaves, it follows its own heading even
     * if the overall scroll offset moved the other way during insertion. */
    fun alignStrip(motion: Travel): Travel {
        if (anchor == null) return motion
        val cell = motion.cell
        val strip = cell.row.strip ?: return motion
        if (motion.leaving) {
            if (layout.sections.strips[strip] != null && layout.sections.row(cell.key)?.strip == strip) {
                val y = projected(layout, origin, cell, motion.y(0f)) ?: return motion
                return motion.atHeight(motion.y(0f), y)
            }
        } else if (previous.cells.none { it.cell.inStrip && it.cell.row.strip == strip && !it.leaving }) {
            val y = projected(before, previous.origin, cell, cell.y) ?: return motion
            return motion.atHeight(y, cell.y)
        }
        return motion
    }

    fun plan(visible: List<Placement>, old: List<Travel>): List<Travel> {
        val prior = old.associateByTo(LinkedHashMap()) { it.cell.key }
        val moving = ArrayList<Travel>(visible.size)
        val outgoing = ArrayList<Travel>()
        val entering = ArrayList<Travel>()
        val fixed = ArrayList<Travel>(1)
        for (cell in visible) {
            val priorMove = prior.remove(cell.key)
            if (priorMove != null) {
                val x = priorMove.x(t)
                val wrap = wrap(cell, x, cell.column)
                val fold = if (priorMove.leaving) gridFold(cell, opening = true) else null
                val path = Travel(cell, x, priorMove.y(t), cell.column, cell.y,
                    fromClip = if (fold == null) priorMove.clip(t) else priorMove.rawClip(t),
                    toClip = fold?.expanded ?: CellClip.FULL, wrap = wrap)
                if (cell.key == anchor) fixed.add(path) else moving.add(path)
                continue
            }
            val wasAt = projected(before, previous.origin, cell, cell.y)
            if (wasAt != null) {
                val x = if (cell.tile != null) before.locate(cell.key)!!.col.toFloat() else cell.column
                moving += Travel(cell, x, wasAt, cell.column, cell.y, wrap = wrap(cell, x, cell.column))
            } else {
                val fold = gridFold(cell, opening = true)
                if (fold != null) {
                    // A second reversal can also revive a completely masked
                    // tile. The frame window omits it from visible exits.
                    val hidden = starts[cell.key]?.takeIf {
                        t < 1f && previous.anchor == fold.parent && it.leaving && it.clip(t).empty
                    }
                    entering += Travel(cell, cell.column, hidden?.y(t) ?: fold.y, cell.column, cell.y,
                        fromClip = hidden?.rawClip(t) ?: fold.collapsed, toClip = fold.expanded)
                    continue
                }
                val edge = boundaryOf(cell, opening = true)
                entering += Travel(cell, cell.column, edge - cell.height, cell.column, cell.y,
                    fromClip = seam)
            }
        }
        for (last in prior.values) {
            val cell = last.cell
            val y = last.y(t)
            val x = last.x(t)
            val clip = last.clip(t)
            if (clip.empty && (anchor == null || previous.anchor != anchor || cell.row.columns < 2)) continue
            val endsAt = projected(layout, origin, cell, y)
            if (endsAt != null) {
                if (clip.empty) continue
                val dest = if (cell.tile != null) layout.locate(cell.key)!!.col.toFloat() else x
                moving += Travel(cell, x, y, dest, endsAt, leaving = true, fromClip = clip,
                    wrap = wrap(cell, x, dest))
            } else {
                val fold = gridFold(cell, opening = false)
                if (fold != null) {
                    val start = if (t < 1f && (previous.anchor == fold.parent || clip != CellClip.FULL)) {
                        last.rawClip(t)
                    } else fold.expanded
                    outgoing += Travel(cell, x, y, cell.column, fold.y, leaving = true,
                        fromClip = start, toClip = fold.collapsed)
                    continue
                }
                if (clip.empty) continue
                val edge = boundaryOf(cell, opening = false)
                outgoing += Travel(cell, x, y, cell.column, edge - cell.height, leaving = true,
                    fromClip = clip, toClip = seam)
            }
        }
        // The parent and its neighbours remain in front of the opening. The
        // viewport also clips the actual rectangles, including transparent gaps.
        return outgoing + entering + moving + fixed
    }

    private class Fold(val parent: String, val y: Float, val collapsed: CellClip, val expanded: CellClip)

    /**
     * A grid insertion moves all following siblings by whole rows plus a
     * horizontal remainder, wrapping at the edge. Reveal the children through
     * exactly that opening. Whole rows move as a single sheet behind the
     * folder. Only the last partial row is revealed from left to right.
     * Clip values are relative to each child and may be outside its bounds.
     */
    private fun gridFold(cell: Placement, opening: Boolean): Fold? {
        val columns = cell.row.columns
        if (anchor == null || columns < 2 || cell.inStrip) return null
        val file = cell.file ?: return null
        val open = (if (opening) destination else source) ?: return null
        val closed = (if (opening) source else destination) ?: return null
        val slot = open.layout.locate(cell.key) ?: return null
        for (id in file.parents.asReversed()) {
            val key = Item.keyOf(file.volume, id)
            val folder = open.layout.sections.file(key) ?: continue
            if (!folder.expanded || closed.layout.sections.file(key)?.expanded != false) continue
            val parent = open.layout.locate(key) ?: continue
            val other = closed.layout.locate(key) ?: continue
            if (other.col != parent.col || closed.layout.sections.rows[other.row].columns != columns) return null
            fun distance(at: Cell) = (at.row - parent.row) * columns + at.col - parent.col
            val index = distance(slot) - 1
            val last = lastDescendant(open.layout, folder) ?: return null
            val count = distance(last)
            if (index !in 0 until count) return null
            val layer = index / columns
            val top = open.layout.top(parent.row) - open.origin
            // Avoid translating an unmaterialised directory through the viewport.
            val available = ((open.last - top) / cell.height).toInt().coerceAtLeast(1)
            val rows = minOf(count / columns, available)
            val remainder = if (layer == rows) count % columns else 0
            val right = if (remainder > 0) (-(index % columns)).toFloat() else 1f
            val closedTop = (if (opening) starts[key]?.y(t) else null)
                ?: (closed.layout.top(other.row) - closed.origin).toFloat()
            val y = closedTop + (slot.row - parent.row - rows) * cell.height
            return Fold(key, y, CellClip(top = (rows - layer).toFloat(), right = right),
                CellClip(top = (-layer).toFloat(), right = right + remainder))
        }
        return null
    }

    // Locate the end without walking the contents, also when a nested
    // folder was expanded before the main one was closed.
    private fun lastDescendant(layout: CatalogLayout, folder: Item): Cell? {
        var current = folder
        while (true) {
            layout.locate(Item.statusKey(current.volume, current.entry.id))?.let { return it }
            val last = current.entry.children.lastOrNull() ?: return null
            val key = Item.keyOf(current.volume, last.id)
            val child = layout.sections.file(key) ?: return null
            if (!child.expanded) return layout.locate(key)
            current = child
        }
    }

    /**
     * All children in a column open from the same boundary. A card's bottom
     * travels from that boundary to its assigned row, with its top clipped to
     * the preceding bottom. Reversing uses exactly the same geometry.
     */
    private fun boundaryOf(cell: Placement, opening: Boolean): Float {
        val other = if (opening) before else layout
        val from = if (opening) previous.origin else origin
        val folder = cell.file
        if (folder != null) {
            for (id in folder.parents.asReversed()) {
                val parent = Item.keyOf(folder.volume, id)
                val at = other.locate(parent) ?: continue
                val top = if (opening) starts[parent]?.y(t) else null
                val y = top ?: (other.top(at.row) - from).toFloat()
                val height = if (cell.column <= at.col) other.height(at.row) else 0
                return (y + height).coerceIn(-cell.height.toFloat(), viewport + cell.height.toFloat())
            }
        }
        // A limit can expose root entries as well as a folder. The former
        // "expand" slot is the seam in the abbreviated section.
        val section = cell.row.sectionId
        if (section != null) {
            val key = moreKey(section)
            val slot = other.locate(key)
            if (slot != null) {
                val top = if (opening) starts[key]?.y(t) else null
                val y = top ?: (other.top(slot.row) - from).toFloat()
                return y + if (cell.column < slot.col) other.height(slot.row) else 0
            }
        }
        return cell.y + if (opening) pan else -pan
    }

    /** A row shift of n cells has a whole-row part and a signed remainder.
     * Cells in the same run must take the same direction around the edge. */
    private fun wrap(cell: Placement, x: Float, dest: Float): Int {
        if (cell.tile == null || cell.row.columns == 1 || x == dest || cell.key == anchor) return 0
        val a = before.locate(cell.key)
        val b = layout.locate(cell.key)
        val width = cell.row.columns
        // A reversal anchors at the rendered position, which may still be
        // close to its original column on the far edge of the previous row.
        if (a != null && b != null && a.col != b.col &&
            before.sections.rows[a.row].columns == width) {
            val shift = (b.row - a.row) * width + b.col - a.col
            return when {
                shift > 0 && dest < x -> 1
                shift < 0 && dest > x -> -1
                else -> 0
            }
        }
        // If a repeat interrupts a wrap, pick the neighbouring copy nearest the
        // final column. The slice on the other edge remains visible until then.
        return when {
            x - dest > width * .5f -> 1
            dest - x > width * .5f -> -1
            else -> 0
        }
    }
}
