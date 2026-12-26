package org.quiettv.launcher.home

/**
 * A folder opens a single window into a list of full-size rows. Only its last
 * visible row can be partial. Interpolate the bottom edge before clamping to
 * each cell. Positions of siblings and scroll movement come from VerticalMotion.
 */
internal fun listReveal(paths: List<Travel>): List<Travel> {
    val groups = paths.filter {
        it.cell.row.columns == 1 && it.cell.file?.parents?.isNotEmpty() == true
    }.groupBy { it.cell.file!!.let { item -> Item.keyOf(item.volume, item.parents.last()) } }
    if (groups.isEmpty()) return paths
    val changed = mutableMapOf<String, Travel>()

    fun stage(rows: List<Travel>, start: Float? = null, end: Float? = null) {
        if (rows.isEmpty()) return
        val h = rows.first().cell.height.toFloat()
        if (h <= 0f || rows.any { it.cell.height.toFloat() != h }) return
        val open = rows.any { !it.leaving }
        val ordered = rows.sortedBy { it.y(if (open) 1f else 0f) }
        // A second OK can expand a nested folder before its parent settles.
        // Its children already occupy slots between these siblings. Keep the
        // individual trajectories instead of packing the siblings over them.
        if (open && ordered.indices.any { i ->
                ordered[i].cell.y != ordered.first().cell.y + h * i
            }) return
        fun edge(t: Float): Float {
            val first = ordered.firstOrNull { !it.clip(t).empty } ?: ordered.first()
            return first.y(t) + first.clip(t).top * h
        }
        val from = start ?: edge(0f)
        val to = end ?: edge(1f)
        val old = ordered.sumOf { it.clip(0f).area.toDouble() }.toFloat()
        val new = ordered.sumOf { it.clip(1f).area.toDouble() }.toFloat()
        for ((i, motion) in ordered.withIndex()) {
            val cell = motion.cell
            changed[cell.key] = Travel(cell, 0f, from + h * i, 0f, to + h * i, leaving = motion.leaving,
                fromClip = CellClip(bottom = old - i), toClip = CellClip(bottom = new - i))
        }
    }

    for (group in groups.values) {
        if (group.none { it.clip(0f).empty || it.clip(1f).empty || it.clip(0f).area < 1f }) continue
        val leaving = group.filter { it.leaving && it.clip(1f).empty }
        val arriving = group.filterNot { it.leaving }
        when {
            arriving.isEmpty() -> stage(leaving)
            leaving.isEmpty() -> stage(arriving)
            // Loaded files replace a single "Reading..." row below the retained Close command.
            leaving.size == 1 && leaving.first().cell.file?.status != null -> {
                val close = arriving.firstOrNull { it.cell.file?.close == true } ?: continue
                val status = leaving.single()
                val height = close.cell.height
                val start = close.y(0f) + close.clip(0f).bottom * height
                val end = close.y(1f) + height
                stage(listOf(close))
                stage(leaving, start, end)
                stage(arriving.filter { it !== close }, start + status.clip(0f).area * height, end)
            }
        }
    }
    return if (changed.isEmpty()) paths else paths.map { changed[it.cell.key] ?: it }
}
