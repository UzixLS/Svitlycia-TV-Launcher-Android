package org.quiettv.launcher.home

import kotlin.math.max
import kotlin.math.min

/**
 * A strip has one shared baseline. Animate only the rendered window and the destination,
 * independent of the number of hidden files between them. The destination is still the
 * navigator's centered window. An interruption starts with the *visible* slice of each tile.
 */
internal fun stripMotion(
    previous: CatalogFrame, layout: CatalogLayout, origin: Int, offsets: Map<String, Int>,
    anchor: String?, visible: List<Placement>, old: List<Travel>,
): List<Travel> = buildList {
    val t = previous.fraction
    val pan = (origin - previous.origin).coerceIn(-previous.viewport, previous.viewport)
    val before = old.groupBy { it.cell.row.strip }
    val after = visible.groupBy { it.row.strip }
    for (id in before.keys + after.keys) {
        if (id == null) continue
        val source = before[id].orEmpty().mapNotNull { travel ->
            val clip = travel.clip(t)
            val x = travel.x(t)
            if (clip.empty ||
                x + clip.right <= 0f || x + clip.left >= travel.cell.row.columns) null
            else StripStart(travel.cell, x, travel.y(t), clip)
        }.sortedBy { it.left }
        val destination = after[id].orEmpty()
        if (destination.isEmpty()) {
            for (s in source) {
                if (s.cell.key in layout.sections.nav && layout.sections.row(s.cell.key)?.strip != id) continue
                add(Travel(s.cell, s.x, s.y, s.x, s.y - pan, 1f, true, s.clip, s.clip))
            }
        } else if (source.isEmpty()) {
            for (cell in destination) add(Travel(cell, cell.column, cell.y + pan, cell.column, cell.y, 1f, false))
        } else {
            addAll(StripWindow(
                source, destination, previous.layout.sections.nav, layout.sections.nav,
                previous.offsets[id] ?: 0, offsets[id] ?: 0, anchor,
            ).motion())
        }
    }
}

private class StripStart(val cell: Placement, val x: Float, val y: Float, val clip: CellClip) {
    val left get() = x + clip.left
    val right get() = x + clip.right
}

/**
 * First position the shared neighbours and measure the gap between them. The inserted
 * or removed group fills that gap with one moving edge, including on an interruption.
 */
private class StripWindow(
    val source: List<StripStart>,
    val destination: List<Placement>,
    val old: Navigation,
    val new: Navigation,
    val oldOffset: Int,
    val offset: Int,
    anchor: String?,
) {
    private val slots = destination.first().row.columns
    private val targets = destination.associateBy { it.key }
    private val starts = source.associateBy { it.cell.key }
    private val y0 = anchor?.let { starts[it]?.y } ?: source.first().y
    private val y1 = destination.first().y
    private val limit = min(slots, destination.last().column.toInt() + 1).toFloat()
    private val zero = CellClip(left = 1f)
    private val moves = mutableListOf<Travel>()

    // Keep the actual edges for interrupted scrolls: the first or last cell may be partial.
    private val leftEdge = min(0f, source.first().left)
    private val rightEdge = max(source.first().cell.row.columns.toFloat(), source.last().right)

    fun motion(): List<Travel> {
        val retained = source.filter { it.cell.key in new }
        // The row may gain thousands of children. Pack displaced siblings just beyond the
        // viewport, in their original order, instead of flying them across thousands of slots.
        var left = -retained.count { new.locate(it.cell.key)!!.col < offset }
        var right = slots
        for (start in retained) {
            val target = targets[start.cell.key]
            val index = new.locate(start.cell.key)!!.col - offset
            val x = when {
                index < 0 -> left++
                index >= slots -> right++
                else -> index
            }
            moves += Travel(target ?: start.cell, start.x, start.y, x.toFloat(), y1,
                1f, target == null, start.clip, CellClip.FULL)
        }

        val prior = source.mapNotNull { old.locate(it.cell.key)?.col }
        val first = prior.minOrNull() ?: oldOffset
        val last = prior.maxOrNull() ?: oldOffset + slots - 1
        val arriving = destination.filter { it.key !in starts && it.column >= 0f && it.column < slots }
        var incomingLeft = leftEdge - arriving.count { (old.locate(it.key)?.col ?: first) < first }
        var incomingRight = rightEdge
        for (cell in arriving) {
            val index = old.locate(cell.key)?.col
            val start = when {
                index != null && index < first -> StripStart(cell, incomingLeft++, y0, CellClip.FULL)
                index != null && index > last -> StripStart(cell, incomingRight++, y0, CellClip.FULL)
                else -> {
                    // New children emerge from the same edge even when a sibling is
                    // closing on the opposite side of the current selection.
                    var previous = Float.NEGATIVE_INFINITY
                    var edge = leftEdge
                    for (move in moves) {
                        val target = move.x(1f)
                        if (target < cell.column && target > previous) {
                            previous = target
                            edge = move.x(0f) + move.clip(0f).right
                        }
                    }
                    StripStart(cell, edge - 1f, y0, zero)
                }
            }
            moves += Travel(cell, start.x, start.y, cell.column, y1, 1f, false, start.clip, CellClip.FULL)
        }

        val survivors = moves.size
        for (start in source) {
            if (start.cell.key in new) continue
            // A sibling can carry its remaining children *past* the edge during a
            // switch. Folding them at the viewport edge would overlap that sibling.
            var next = Float.POSITIVE_INFINITY
            var priorEdge = Float.NEGATIVE_INFINITY
            for (i in 0 until survivors) {
                val move = moves[i]
                if (move.x(0f) + move.clip(0f).left >= start.right - .0001f) {
                    next = min(next, move.x(1f))
                } else {
                    priorEdge = max(priorEdge, move.x(1f) + 1f)
                }
            }
            if (!next.isFinite()) next = max(limit, priorEdge)
            moves += Travel(start.cell, start.x, start.y, next - 1f, y1, 1f, true, start.clip, zero)
        }
        revealGroups()
        // Unused overscan must never sweep across the viewport. It is still present
        // for the navigation/visibility contract, stationary outside the clipping bounds.
        for (cell in destination) {
            if (cell.key in starts || cell.column >= 0f && cell.column < slots) continue
            moves += Travel(cell, cell.column, y0, cell.column, y1, 1f, false)
        }
        return moves
    }

    /**
     * The provisional zero-width slots mark an insertion or removal point. Restore
     * unit spacing inside each such group and use the same clipping edge across it.
     * Travel clamps only *after* interpolation, so exactly one title at a time
     * can be cut by the edge. A partly revealed tile is retained on a reversal.
     */
    private fun revealGroups() {
        val opening = ArrayList<Int>()
        val closing = ArrayList<Int>()
        for (i in moves.indices) {
            val move = moves[i]
            if (move.clip(1f).empty) closing.add(i)
            else if (move.clip(0f).right - move.clip(0f).left < 1f) opening.add(i)
        }
        opening.sortBy { moves[it].x(1f) }
        closing.sortBy { moves[it].x(0f) }
        if (opening.isNotEmpty()) reveal(opening, true)
        if (closing.isNotEmpty()) reveal(closing, false)
    }

    private fun reveal(indices: List<Int>, opening: Boolean) {
        val spread = if (opening) 1f else 0f
        val folded = 1f - spread
        var first = 0
        while (first < indices.size) {
            val lead = moves[indices[first]]
            val edge = lead.x(folded) + lead.clip(folded).right
            var last = first
            while (last + 1 < indices.size) {
                val current = moves[indices[last]]
                val next = moves[indices[last + 1]]
                // A second partially exposed group has its own moving boundary.
                if (!next.clip(folded).empty || current.clip(spread).right < 1f ||
                    kotlin.math.abs(next.x(spread) - current.x(spread) - 1f) > .0001f ||
                    kotlin.math.abs(next.x(folded) + next.clip(folded).left - edge) > .0001f) break
                last++
            }
            val foldedWidth = if (lead.clip(folded).empty) 0f else lead.clip(folded).right
            val foldedX = if (foldedWidth > 0f) lead.x(folded) else edge
            val finalWidth = moves[indices[last]].clip(spread).right
            for (i in first..last) {
                val move = moves[indices[i]]
                val x = foldedX + (i - first)
                val narrow = CellClip(right = foldedWidth - (i - first))
                val wide = CellClip(right = finalWidth + (last - i))
                moves[indices[i]] = if (opening) {
                    Travel(move.cell, x, move.y(0f), move.x(1f), move.y(1f),
                        leaving = move.leaving, fromClip = narrow, toClip = wide)
                } else {
                    Travel(move.cell, move.x(0f), move.y(0f), x, move.y(1f),
                        leaving = move.leaving, fromClip = wide, toClip = narrow)
                }
            }
            first = last + 1
        }
    }
}
