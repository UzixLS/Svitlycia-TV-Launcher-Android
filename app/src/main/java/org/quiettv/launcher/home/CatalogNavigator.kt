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
    var fullSection: String? = null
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

/** Layout sizes in physical pixels. */
internal data class RowGeometry(val density: Float, val font: Float, val columns: Int, val light: Boolean) {
    val margin = (12 * density).roundToInt()
    val height = heightFor(columns)
    fun heightFor(count: Int) = ((if (count == 1) 74 else if (light) 246 else 188) * density * font).roundToInt()

    /** Leave the picture slot in place when a cache miss shows the generic icon. */
    fun heightFor(row: SectionRow.Content): Int {
        if (row.columns == 1 || !row.compact && !row.thumbnails) return heightFor(row.columns)
        return ((row.pictureHeight + 48 + row.captionHeight * font) * density).roundToInt()
    }

    fun childTarget(layout: CatalogLayout, folder: String, preferred: String?, fallback: String, viewport: Int): String {
        if (preferred == null) return fallback
        val origin = layout.sections.nav.locate(folder) ?: return fallback
        val candidate = layout.sections.nav.locate(preferred) ?: return fallback
        val row = layout.sections.rows[origin.row]
        // A directory may start with thousands of subfolders. Never jump past a
        // full screen of them merely to prioritize the first playable item.
        val near = if (row.strip != null) candidate.col - origin.col < row.columns
            else layout.top(candidate.row) + layout.height(candidate.row) - layout.top(origin.row) <= viewport
        return if (near) preferred else fallback
    }
}

internal fun SectionRow.centeredOffset(column: Int) =
    (column - (columns - 1) / 2).coerceIn(0, (keys.size - columns).coerceAtLeast(0))

/** Commands commit a complete window synchronously. Visual interpolation never owns focus. */
internal class CatalogNavigator(
    private val cursor: HomeCursor,
    private val geometry: RowGeometry,
    private val folderChanged: (Entry, Boolean) -> Unit = { _, _ -> },
    private val build: (Map<String, List<String>>, String?) -> Sections,
) {
    private var layout = CatalogLayout(build(cursor.paths, cursor.fullSection), geometry)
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

    private fun initialFrame(): CatalogFrame {
        val sections = layout.sections
        val key = resolveSelection(sections)
        val cell = sections.nav.locate(key)
        val origin = if (cell == null) 0 else layout.centeredOrigin(cell.row, viewport)
        cursor.offsets = buildMap {
            for ((id, row) in sections.strips) {
                val selected = if (row === sections.row(key)) cell else
                    cursor.stripSelection[id]?.takeIf { sections.row(it) === row }?.let(sections.nav::locate)
                val offset = row.centeredOffset(selected?.col ?: 0)
                if (offset > 0) put(id, offset)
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
            row is SectionRow.Files && row.first && row.id == pending.volume ||
                row is SectionRow.Message && row.id == pending.volume
        }?.keys?.first() ?: sections.start
    }

    private fun rememberedProgram(sections: Sections, id: String): String? {
        val old = cursor.channelSelection[id] ?: return null
        return old.key.takeIf { sections.row(it)?.sectionId == id } ?: sections.programKey(id, old.index)
    }

    private fun set(key: String, resetColumn: Boolean = true) {
        val destination = layout.sections.row(key)?.sectionId
        val previous = cursor.fullSection ?: layout.sections.row(cursor.selected)?.sectionId
        if (previous != null && previous != destination &&
            (previous == cursor.fullSection ||
                previous in layout.sections.settings.limits && previous in cursor.paths)) {
            // A media overlay leaves selection unchanged. Only a genuine move to a
            // different section folds the old window and releases its nested folders.
            rebuild(cursor.paths - previous, null)
            cursor.stripSelection.remove(previous)
            cursor.channelSelection.remove(previous)
            offset(previous, 0)
        }
        val sections = layout.sections
        val cell = sections.nav.locate(key) ?: return
        val row = sections.rows[cell.row]
        cursor.followStart = key == sections.start && cursor.paths.isEmpty() && row !is SectionRow.Cards
        cursor.selectedVolume = when (row) {
            is SectionRow.Message -> row.id.takeIf { it.isNotEmpty() }
            is SectionRow.Files -> row.id
            is SectionRow.Cards -> {
                cursor.channelSelection[row.id] = ProgramPosition(key, row.offset + cell.col)
                row.id
            }
            else -> null
        }
        // A confirmed empty network folder disappears on close. Select its next sibling,
        // or the preceding one at the end, before falling back to the enclosing directory.
        val item = (row as? SectionRow.Files)?.items?.getOrNull(cell.col)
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

    private fun rebuild(paths: Map<String, List<String>>, full: String? = cursor.fullSection) {
        if (cursor.paths == paths && cursor.fullSection == full) return
        for ((volume, old) in cursor.paths) if (volume.isNetworkSection()) {
            val keep = paths[volume].orEmpty()
            for (id in old.asReversed()) {
                if (id !in keep) layout.sections.file(Item.keyOf(volume, id))?.let {
                    folderChanged(it.entry, false)
                }
            }
        }
        cursor.paths = paths
        cursor.fullSection = full
        layout = CatalogLayout(build(paths, full), geometry)
    }

    private fun present(origin: Int, anchor: String? = null, animate: Boolean = true) {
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
        rebuild(emptyMap(), null)
        cursor.offsets = emptyMap()
        cursor.stripSelection.clear()
        cursor.channelSelection.clear()
        set(layout.sections.start)
        present(0)
    }

    fun back(exit: () -> Unit) {
        val target = structure.back(current.value)
        val full = cursor.fullSection
        if (target is BackTarget.Collapse) {
            expand(target.folder)
        } else if (full != null) {
            val currentKey = current.value
            rebuild(cursor.paths - full, null)
            val action = moreKey(full)
            val destination = when {
                action in layout.sections.nav -> action
                currentKey in layout.sections.nav -> currentKey
                else -> layout.sections.start
            }
            set(destination)
            reveal(destination, anchor = action)
        } else when (target) {
            is BackTarget.DriveStart -> {
                rebuild(emptyMap())
                cursor.offsets = emptyMap()
                cursor.stripSelection.clear()
                cursor.channelSelection.clear()
                set(target.key)
                reveal(target.key)
            }
            BackTarget.Top -> top()
            BackTarget.AtStart -> if (cursor.paths.isNotEmpty()) top() else exit()
            is BackTarget.Collapse -> Unit
        }
    }

    /** Replace the action with the first omitted item in the very same position. */
    fun expandSection(key: String): Boolean {
        val target = structure.revealTarget(key) ?: return false
        val id = structure.row(key)?.sectionId ?: return false
        if (cursor.selected != key) set(key)
        rebuild(cursor.paths, id)
        if (target !in layout.sections.nav) {
            top()
            return true
        }
        set(target)
        reveal(target, anchor = key)
        return true
    }

    private fun offset(id: String, column: Int) {
        if ((cursor.offsets[id] ?: 0) != column) {
            cursor.offsets = if (column > 0) cursor.offsets + (id to column) else cursor.offsets - id
        }
    }

    fun expand(node: Item) {
        val key = Item.keyOf(node.volume, node.entry.id)
        if (key !in structure.nav) return
        val (path, target) = node.toggle()
        val paths = if (path.isEmpty()) cursor.paths - node.volume else cursor.paths + (node.volume to path)
        rebuild(paths)
        val opening = !node.close && !node.expanded
        val destination = if (opening) geometry.childTarget(layout, key, node.firstChildFileKey(), target, viewport)
            else target
        // A visible folder temporarily shows all siblings. The viewer may then
        // choose a sibling beyond the limit. Keep that parent visible on Back.
        if (destination !in layout.sections.nav && layout.sections.revealTarget(moreKey(node.volume)) != null) {
            rebuild(paths, node.volume)
        }
        if (destination !in layout.sections.nav) return top()
        set(destination)
        reveal(destination, anchor = key)
        if (opening && node.volume.isNetworkSection()) folderChanged(node.entry, true)
    }

    fun selectLiveChannel(volume: String, entry: String) {
        if (!volume.isPlaylist()) return
        val key = Item.keyOf(volume, entry)
        if (key !in structure.nav) {
            if (structure.revealTarget(moreKey(volume)) == null) return
            val previous = cursor.fullSection
            rebuild(cursor.paths, volume)
            if (key !in layout.sections.nav) {
                rebuild(cursor.paths, previous)
                return
            }
        }
        set(key)
        reveal(key)
    }

    fun choose(key: String) {
        if (key in structure.nav && cursor.selected != key) {
            set(key)
            reveal(key)
        }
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
        val entered = to.sectionId != from?.sectionId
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
        set(key, resetColumn = key != cursor.selected)
        reveal(key, restoring = true)
    }

    private fun reveal(key: String, restoring: Boolean = false, anchor: String? = null) {
        val cell = layout.sections.nav.locate(key) ?: return
        val row = layout.sections.rows[cell.row]
        if (row.strip != null) offset(row.strip, row.centeredOffset(cell.col))
        val changed = if (frame.layout !== layout) key else null
        present(layout.centeredOrigin(cell.row, viewport), anchor ?: changed, animate = !restoring)
    }
}
