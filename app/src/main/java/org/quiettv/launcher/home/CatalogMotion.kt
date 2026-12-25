package org.quiettv.launcher.home

/** Normalised bounds in the moving cell. A reveal can start outside it. */
internal data class CellClip(
    val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f,
) {
    val empty get() = left >= right || top >= bottom
    val area get() = if (empty) 0f else (bottom - top) * (right - left)

    companion object {
        val FULL = CellClip()
    }
}

private fun mix(a: Float, b: Float, t: Float) = when {
    t <= 0f -> a
    t >= 1f -> b
    else -> a + (b - a) * t
}

/**
 * A card moves at its normal size. During a folder change only the part inside
 * the opening is drawn. Switching direction snapshots that exact rectangle.
 */
internal class Travel(
    val cell: Placement, private val x0: Float, private val y0: Float,
    private val x1: Float, private val y1: Float, private val fromAlpha: Float = 1f,
    val leaving: Boolean = false,
    private val fromClip: CellClip = CellClip.FULL, private val toClip: CellClip = CellClip.FULL,
    private val wrap: Int = 0,
) {
    private val columns = cell.row.columns
    private val grid = cell.row is SectionRow.Content && !cell.inStrip && columns > 1

    // Move the entire row together. A tile spanning the edge continues on the
    // adjacent row, avoiding diagonal crossings through unrelated cards.
    private fun line(x: Float) = when {
        !grid -> 0
        x >= columns - .5f -> 1
        x < -.5f -> -1
        else -> 0
    }

    fun x(t: Float): Float {
        val raw = mix(x0, x1 + wrap * columns, t)
        return raw - line(raw) * columns
    }

    fun y(t: Float): Float {
        if (!grid) return mix(y0, y1, t)
        val raw = mix(x0, x1 + wrap * columns, t)
        return mix(y0, y1 - wrap * cell.height, t) + line(raw) * cell.height
    }

    /** The part beyond either side is visible at the opposite edge one row away. */
    fun continuation(x: Float) = when {
        !grid -> 0
        x < 0f -> 1
        x > columns - 1f -> -1
        else -> 0
    }

    /** A shared reveal edge can be outside this card when interrupted. */
    fun rawClip(t: Float): CellClip {
        if (fromClip === CellClip.FULL && toClip === CellClip.FULL) return CellClip.FULL
        return CellClip(
            mix(fromClip.left, toClip.left, t),
            mix(fromClip.top, toClip.top, t),
            mix(fromClip.right, toClip.right, t),
            mix(fromClip.bottom, toClip.bottom, t),
        )
    }

    fun clip(t: Float): CellClip {
        if (fromClip === CellClip.FULL && toClip === CellClip.FULL) return CellClip.FULL
        return CellClip(
            mix(fromClip.left, toClip.left, t).coerceIn(0f, 1f),
            mix(fromClip.top, toClip.top, t).coerceIn(0f, 1f),
            mix(fromClip.right, toClip.right, t).coerceIn(0f, 1f),
            mix(fromClip.bottom, toClip.bottom, t).coerceIn(0f, 1f),
        )
    }

    fun alpha(t: Float) = if (leaving && t >= 1f) 0f else fromAlpha

    fun contains(column: Float, y: Float, t: Float): Boolean {
        if (leaving) return false
        val mask = clip(t)
        if (mask.empty) return false
        val x = x(t)
        val top = this.y(t)
        val wrap = continuation(x)
        for (piece in 0..(if (wrap == 0) 0 else 1)) {
            val dx = column - x - piece * wrap * columns
            val dy = (y - top) / cell.height + piece * wrap
            if (dx >= mask.left && dx < mask.right && dy >= mask.top && dy < mask.bottom) return true
        }
        return false
    }

    fun atHeight(start: Float, end: Float) =
        Travel(cell, x0, start, x1, end, fromAlpha, leaving, fromClip, toClip, wrap)
}
