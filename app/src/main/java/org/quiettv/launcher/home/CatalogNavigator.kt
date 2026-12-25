package org.quiettv.launcher.home

import androidx.compose.runtime.*
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.VolumeStatus
import kotlin.math.roundToInt

/** Position belongs only to the current launcher session. */
internal class HomeCursor {
    var selected by mutableStateOf("")
    var column = 0
    var paths = emptyMap<String, List<String>>()
    var selectedY: Int? = null
    var offsets = emptyMap<String, Int>()
    val stripSelection = mutableMapOf<String, String>()
    val channelSelection = mutableMapOf<String, ProgramPosition>()
    var pending: PendingFocus? = null
    var followStart = false
    var selectedVolume: String? = null
    var afterRemoval: List<String> = emptyList()
}

/** Keep the publisher key across refreshes and the former index if the program went away. */
internal data class ProgramPosition(val key: String, val index: Int)

/** Identity of the loading cell. Never steal the cursor if the viewer has moved on. */
internal data class PendingFocus(val volume: String, val folder: String?)

/** The space below a folder is reserved while moving onto it, never after it opens. */
internal data class RowGeometry(val density: Float, val font: Float, val columns: Int, val light: Boolean) {
    val margin = (12 * density).roundToInt()
    val height = heightFor(columns)
    fun heightFor(count: Int) = ((if (count == 1) 74 else if (light) 246 else 188) * density * font).roundToInt()

    /** Leave the picture slot in place when a cache miss shows the generic icon. */
    fun heightFor(row: SectionRow.Content): Int {
        if (row.columns == 1 || !row.compact && !row.thumbnails) return heightFor(row.columns)
        return ((row.pictureHeight + 48 + row.captionHeight * font) * density).roundToInt()
    }

    fun below(folder: Boolean, count: Int = columns) = when {
        !folder -> 0
        count == 1 -> 2 * heightFor(count)
        else -> heightFor(count)
    }

    fun fitChild(
        structure: Sections, folder: String, preferred: String?, fallback: String,
        y: Int, viewport: Int,
    ): String {
        val origin = structure.nav.locate(folder) ?: return fallback
        val rowHeight = heightFor(structure.rows[origin.row] as? SectionRow.Content ?: return fallback)
        fun fits(key: String): Boolean {
            val row = structure.nav.locate(key)?.row ?: return false
            return y + (row - origin.row + 1) * rowHeight <= viewport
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
    private val folderChanged: (Entry, Boolean) -> Unit = { _, _ -> },
    private val build: (Map<String, List<String>>) -> Sections,
) {
    private var layout = CatalogLayout(build(cursor.paths), geometry)
    private var viewport = (930 * geometry.density).roundToInt()
    var frame by mutableStateOf(initialFrame())
        private set
    val structure get() = frame.layout.sections
    val current = derivedStateOf { resolveSelection(structure) }
    val pageSize get(): Int {
        val row = structure.row(current.value)
        val height = if (row is SectionRow.Content) geometry.heightFor(row) else geometry.height
        return (viewport / height - 1).coerceAtLeast(2)
    }

    // A rescan can move a visible item by thousands of rows. Build the first frame directly
    // around its stored position, without painting the top of the library for one frame.
    private fun initialFrame(): CatalogFrame {
        val sections = layout.sections
        val key = resolveSelection(sections)
        val cell = sections.nav.locate(key)
        val y = cursor.selectedY
        val origin = if (cell == null || y == null || key == sections.start ||
            cell.row == 0 || sections.rows[cell.row] is SectionRow.Media) 0 else layout.top(cell.row) - y
        cursor.offsets = buildMap {
            for ((id, row) in sections.strips) {
                val selected = cursor.stripSelection[id]?.let { sections.nav.locate(it) }
                val offset = cursor.offsets[id] ?: 0
                val count = row.keys.size
                val max = if (selected == null || row !is SectionRow.Files) (count - row.columns).coerceAtLeast(0)
                    else count - 1
                val visible = if (selected != null && row is SectionRow.Cards) {
                    offset.coerceIn(maxOf(0, selected.col + 1 - row.columns), selected.col)
                } else offset
                if (visible > 0 && max > 0) put(id, minOf(max, visible))
            }
        }
        return CatalogFrame(layout, origin, viewport, offsets = cursor.offsets)
    }

    private fun resolveSelection(sections: Sections): String {
        val active = cursor.selected
        if (cursor.followStart && cursor.paths.isEmpty()) return sections.start
        if (active in sections.nav) return active
        cursor.afterRemoval.firstOrNull { it in sections.nav }?.let { return it }
        val pending = cursor.pending ?: cursor.selectedVolume?.let { PendingFocus(it, null) } ?: return sections.start
        rememberedProgram(sections, pending.volume)?.let { return it }
        val parent = pending.folder?.let { sections.file(Item.keyOf(pending.volume, it)) }
        if (parent != null) {
            val key = parent.entry.children.firstOrNull()?.let { Item.keyOf(parent.volume, it.id) }
            return key?.takeIf { it in sections.nav } ?: parent.key
        }
        return sections.rows.firstOrNull { row ->
            row is SectionRow.Files && row.first && row.items.first().volume == pending.volume ||
                row is SectionRow.Message && row.id == pending.volume
        }?.keys?.first() ?: sections.start
    }

    private fun rememberedProgram(sections: Sections, id: String): String? {
        val old = cursor.channelSelection[id] ?: return null
        return old.key.takeIf { sections.program(it)?.channel == id } ?: sections.programKey(id, old.index)
    }

    private fun set(key: String, resetColumn: Boolean = true) {
        val sections = layout.sections
        val cell = sections.nav.locate(key) ?: return
        val row = sections.rows[cell.row]
        cursor.followStart = key == sections.start && cursor.paths.isEmpty() && row !is SectionRow.Cards
        cursor.selectedVolume = when (row) {
            is SectionRow.Message -> row.id.takeIf { it.isNotEmpty() }
            is SectionRow.Files -> row.items[cell.col].volume
            is SectionRow.Cards -> {
                cursor.channelSelection[row.id] = ProgramPosition(key, row.offset + cell.col)
                row.id
            }
            else -> null
        }
        // A confirmed empty network folder disappears on close. Select its next sibling,
        // or the preceding one at the end, before falling back to the enclosing directory.
        val item = (row as? SectionRow.Files)?.items?.get(cell.col)
        cursor.afterRemoval = if (item != null && item.isFolder && !item.expanded && !item.close &&
            item.entry.status == VolumeStatus.EMPTY && item.volume.isNetworkSection()) {
            val at = item.siblings.indexOfFirst { it.id == item.entry.id }
            val parent = item.parents.lastOrNull()
            listOfNotNull(
                item.siblings.getOrNull(at + 1)?.let { Item.keyOf(item.volume, it.id) },
                item.siblings.getOrNull(at - 1)?.let { Item.keyOf(item.volume, it.id) },
                parent?.let { Item.statusKey(item.volume, it) },
                parent?.let { Item.keyOf(item.volume, it) },
            )
        } else emptyList()
        cursor.pending = when {
            row is SectionRow.Message && row.id.isNotEmpty() -> PendingFocus(row.id, null)
            item?.status != null -> PendingFocus(item.volume, item.entry.id)
            else -> null
        }
        if (row.strip != null) {
            cursor.stripSelection[row.strip] = key
            cursor.column = 0
        } else if (resetColumn) cursor.column = cell.col
        cursor.selected = key
    }

    private fun rebuild(paths: Map<String, List<String>>) {
        if (cursor.paths == paths) return
        for ((volume, old) in cursor.paths) if (volume.isNetworkSection()) {
            val keep = paths[volume].orEmpty()
            for (id in old.asReversed()) {
                if (id !in keep) layout.sections.file(Item.keyOf(volume, id))?.let {
                    folderChanged(it.entry, false)
                }
            }
        }
        cursor.paths = paths
        layout = CatalogLayout(build(paths), geometry)
    }

    private fun present(origin: Int, anchor: String? = null, animate: Boolean = true) {
        cursor.selectedY = layout.sections.nav.locate(cursor.selected)?.let { layout.top(it.row) - origin }
        if (layout == frame.layout && origin == frame.origin && viewport == frame.viewport &&
            cursor.offsets == frame.offsets) return
        frame = CatalogFrame(layout, origin, viewport, frame.takeIf { animate }, anchor, cursor.offsets)
    }

    fun resize(height: Int) {
        if (height <= 0 || viewport == height) return
        viewport = height
        refresh()
    }

    fun top() {
        rebuild(emptyMap())
        cursor.offsets = emptyMap()
        cursor.stripSelection.clear()
        cursor.channelSelection.clear()
        set(layout.sections.start)
        present(0)
    }

    fun back(exit: () -> Unit) {
        when (val target = structure.back(current.value)) {
            is BackTarget.Collapse -> expand(target.folder)
            is BackTarget.DriveStart -> {
                rebuild(emptyMap())
                cursor.offsets = emptyMap()
                cursor.stripSelection.clear()
                cursor.channelSelection.clear()
                set(target.key)
                val cell = layout.sections.nav.locate(target.key) ?: return top()
                val heading = layout.top(cell.row - 1)
                present(heading.coerceAtLeast(0))
            }
            BackTarget.Top -> top()
            BackTarget.AtStart -> if (cursor.paths.isNotEmpty()) top() else exit()
        }
    }

    private fun offset(id: String, column: Int) {
        if ((cursor.offsets[id] ?: 0) != column) {
            cursor.offsets = if (column > 0) cursor.offsets + (id to column) else cursor.offsets - id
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
        val row = next.rows[cell.row]
        // The parent can be far above the screen when Back closes a long folder.
        val full = 0..(viewport - layout.height(cell.row))
        val y = when {
            oldY in full -> oldY
            targetY in full -> targetY
            else -> geometry.margin
        }
        val opening = !node.close && !node.expanded
        val preferred = if (opening) node.firstChildFileKey() else null
        val destination = when {
            row.strip != null -> {
                val oldX = old.col - (frame.offsets[row.strip] ?: 0)
                val lastSlot = row.columns - if (opening) 3 else 1
                val x = if (oldX in 0 until row.columns) minOf(oldX, lastSlot, cell.col) else 0
                offset(row.strip, cell.col - x)
                val candidate = preferred?.let { next.nav.locate(it) }
                if (preferred != null && candidate != null && candidate.col - cell.col + x < row.columns) preferred else target
            }
            opening -> geometry.fitChild(next, key, preferred, target, y, viewport)
            else -> target
        }
        set(destination)
        // Do not clamp origin: even the first or last item may be pinned in mid-window.
        present(layout.top(cell.row) - y, key)
        if (opening && node.volume.isNetworkSection()) folderChanged(node.entry, true)
    }

    fun selectLiveChannel(volume: String, entry: String) {
        val key = Item.keyOf(volume, entry)
        if (!volume.isPlaylist() || key !in structure.nav) return
        set(key, resetColumn = true)
        reveal(key)
    }

    fun choose(key: String) {
        if (key in structure.nav) set(key)
    }

    fun horizontal(direction: Int, repeats: Int) {
        val row = structure.row(current.value) ?: return
        val step = when {
            row.strip == null -> 1
            repeats >= 30 -> row.columns * 3
            repeats >= 12 -> row.columns
            else -> 1
        }
        move(direction * step, 0)
    }

    fun move(dx: Int, dy: Int) {
        val key = current.value
        val from = structure.row(key)
        val wrap = dx != 0 && from is SectionRow.Content && from.columns > 1 && from.strip == null
        val target = structure.nav.move(key, dx, dy, wrap, cursor.column)
        val to = structure.row(target) ?: return
        if (target == key || wrap && to !is SectionRow.Content) return
        val enteringChannel = to is SectionRow.Cards && (from !is SectionRow.Cards || from.id != to.id)
        val next = when {
            dy != 0 && enteringChannel -> rememberedProgram(structure, to.id)
                ?: if (to.strip != null) to.keys.first() else target
            dy != 0 && to.strip != null && from !== to ->
                cursor.stripSelection[to.strip]?.takeIf { structure.row(it) === to } ?: to.keys.first()
            else -> target
        }
        val entered = enteringChannel || to is SectionRow.Files &&
            (from !is SectionRow.Files || to.items.first().volume != from.items.first().volume)
        set(next, dx != 0 || entered)
        reveal(next)
    }

    /** Preserve session position when media/app metadata refreshes, never write it to disk. */
    fun refresh() {
        // A disabled or revoked channel must leave no active or restorable program.
        cursor.channelSelection.keys.removeAll { structure.programKey(it, 0) == null }
        cursor.stripSelection.keys.removeAll { it !in structure.strips }
        // A reconnected share has a new root snapshot. A previously open path must
        // not expose a perpetual loading cell when that request no longer exists.
        if (cursor.paths.keys.any { it.isNetworkSection() }) {
            cursor.paths = cursor.paths.mapValues { (id, path) ->
                if (!id.isNetworkSection()) path else path.takeWhile {
                    structure.file(Item.keyOf(id, it))?.expanded == true
                }
            }.filterValues { it.isNotEmpty() }
        }
        val key = current.value
        val asyncChild = cursor.pending?.folder != null && key != cursor.selected
        if (key != cursor.selected) {
            if (cursor.pending == null && cursor.afterRemoval.isEmpty()) cursor.selectedY = null
            set(key)
        } else set(key, resetColumn = false)
        reveal(key, restoring = true, asyncChild = asyncChild)
    }

    private fun reveal(key: String, restoring: Boolean = false, asyncChild: Boolean = false) {
        val cell = structure.nav.locate(key) ?: return
        val row = structure.rows[cell.row]
        val file = structure.file(key)
        val opening = !asyncChild && file != null && file.isFolder && !file.expanded && !file.close
        if (row.strip != null) {
            val reserve = if (opening) 2 else 0
            val left = (cell.col + 1 + reserve - row.columns).coerceAtLeast(0)
            val old = cursor.offsets[row.strip] ?: 0
            offset(row.strip, old.coerceIn(left, cell.col))
        }
        if (cell.row == 0 || row is SectionRow.Media || structure.row(structure.start) === row) {
            present(0, animate = !restoring)
            return
        }
        val reserve = when {
            row.strip != null || !opening -> 0
            row.columns == 1 -> layout.height(cell.row) * 2
            else -> layout.height(cell.row)
        }
        // Keep the selected compact title and its section name above the cards.
        val upper = if (row is SectionRow.Content && row.compact) layout.height(cell.row - 1)
            else geometry.margin
        val lower = (viewport - layout.height(cell.row) - reserve - geometry.margin).coerceAtLeast(upper)
        val top = layout.top(cell.row)
        val y = if (restoring) cursor.selectedY ?: (top - frame.origin) else top - frame.origin
        present(top - y.coerceIn(upper, lower), animate = !restoring)
    }
}
