package org.quiettv.launcher.home

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.FAVORITES_SECTION
import org.quiettv.launcher.prefs.RECENT_SECTION
import kotlin.math.roundToInt

/** Position belongs only to the current launcher session. */
internal class HomeCursor {
    // A drive snapshot replaces the navigator but not this session. Keep just
    // the most recently shown frame, never the navigator or its data callbacks.
    var lastFrame: CatalogFrame? = null
    val repeat = SmoothRepeat()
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
    var favorite: FavoritePosition? = null
    var recent: FavoritePosition? = null
    var returnTo: FavoriteJump? = null
}

internal data class FavoritePosition(val id: String, val index: Int)
internal data class FavoriteJump(
    val origin: FavoritePosition, val expanded: Boolean, val section: String, val depth: Int,
    val source: ShortcutOrigin = ShortcutOrigin.FAVORITES, val menu: MenuReturn? = null,
)

/** Only navigation keys and open paths, never a snapshot of the catalogue or a persistent location. */
internal data class MenuReturn(
    val selection: String, val paths: Map<String, List<String>>, val full: String?,
    val offsets: Map<String, Int>,
)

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
    private var layout = CatalogLayout(initialSections(), geometry)
    // A navigator is scoped to one immutable catalogue, settings and geometry.
    // Keep one parent index only while browsing its child, never a frame or cursor.
    private class Parent(
        val volume: String, val paths: Map<String, List<String>>, val full: String?, val layout: CatalogLayout,
    )
    private var parentLayout: Parent? = null
    private var viewport = cursor.lastFrame?.takeIf { it.layout.geometry == geometry }?.viewport
        ?: (930 * geometry.density).roundToInt()
    var frame by mutableStateOf(initialFrame())
        private set
    val structure get() = frame.layout.sections
    val current = derivedStateOf { resolveSelection(structure) }
    val pageSize get(): Int {
        val row = structure.row(current.value)
        val height = if (row is SectionRow.Content) geometry.heightFor(row) else geometry.height
        return (viewport / height - 1).coerceAtLeast(2)
    }

    private fun initialSections(): Sections {
        var sections = build(cursor.paths, cursor.fullSection)
        if (cursor.paths.isNotEmpty()) {
            // Hiding the last visible child also removes its ancestors. Shares
            // may similarly publish a new root snapshot after reconnection.
            val paths = cursor.paths.mapValues { (id, path) ->
                path.takeWhile { sections.file(Item.keyOf(id, it))?.expanded == true }
            }.filterValues { it.isNotEmpty() }
            if (paths != cursor.paths) {
                val next = resolveSelection(sections)
                val id = sections.row(next)?.sectionId
                cursor.paths = paths
                sections = build(paths, cursor.fullSection)
                if (id != null && cursor.fullSection == null && next !in sections.nav &&
                    sections.revealTarget(moreKey(id)) != null) {
                    cursor.fullSection = id
                    sections = build(paths, id)
                }
            }
        }
        cursor.fullSection = sections.expandedLimit
        // A refresh or a shorter preview can move the selected file past "More".
        // Prefer its original key to a neighbour; use the neighbour only after removal.
        val volume = cursor.selectedVolume
        if (volume != null && volume != RECENT_SECTION && cursor.pending == null &&
            cursor.selected !in sections.nav && sections.revealTarget(moreKey(volume)) != null) {
            val expanded = build(cursor.paths, volume)
            if (cursor.selected in expanded.nav) {
                cursor.fullSection = volume
                cursor.followStart = false
                return expanded
            }
        }
        val reveal = sections.hiddenShortcutSection() ?: return sections
        cursor.fullSection = reveal
        return build(cursor.paths, reveal)
    }

    // Both rows restore an identity or its nearest successor. Pick that key
    // before comparing it with the preview, so removal can also reveal a row.
    private fun Sections.hiddenShortcutSection(): String? {
        val history = cursor.recent
        val position = history ?: cursor.favorite ?: return null
        val id = if (history != null) RECENT_SECTION else FAVORITES_SECTION
        if (revealTarget(moreKey(id)) == null) return null
        val key = if (history != null) recentAt(position.id, position.index)
            else favoriteAt(position.id, position.index)
        return id.takeIf { key !in nav }
    }

    private fun initialFrame(): CatalogFrame {
        val sections = layout.sections
        val key = resolveSelection(sections)
        val cell = sections.nav.locate(key)
        val origin = if (cell == null) 0 else layout.centeredOrigin(cell.row, viewport, cursor.returnTo?.section)
        cursor.offsets = buildMap {
            for ((id, row) in sections.strips) {
                val selected = if (row === sections.row(key)) cell else
                    cursor.stripSelection[id]?.takeIf { sections.row(it) === row }?.let(sections.nav::locate)
                val offset = row.centeredOffset(selected?.col ?: 0)
                if (offset > 0) put(id, offset)
            }
        }
        // A server can deliver children while the initial opening is still moving.
        // Transfer its current on-screen geometry in this same composition. Waiting
        // for the next resize/effect would draw a fully settled window for one frame.
        return Snapshot.withoutReadObservation {
            val previous = cursor.lastFrame?.takeIf { it.layout.geometry == geometry }
            val anchor = previous?.let { continuation(it, sections) }
            CatalogFrame(layout, origin, viewport, previous.takeIf { anchor != null },
                anchor, cursor.offsets, selected = key, fromSelected = cursor.selected).also { cursor.lastFrame = it }
        }
    }

    private fun continuation(previous: CatalogFrame, sections: Sections): String? {
        // Match the deepest expanded folder shared by both snapshots. Preserve
        // a running close even after the selection has left its former child.
        val before = previous.layout.sections
        for ((volume, path) in cursor.paths) {
            for (id in path.asReversed()) {
                val key = Item.keyOf(volume, id)
                val old = before.file(key) ?: continue
                val new = sections.file(key) ?: continue
                if (old.expanded && new.expanded &&
                    (old.entry.status != new.entry.status ||
                     old.entry.children !== new.entry.children)
                ) return key
            }
        }
        return previous.anchor?.takeIf { previous.fraction < 1f && it in sections.nav }
    }

    private fun resolveSelection(sections: Sections): String {
        val active = cursor.selected
        // A newly discovered earlier section still wins at startup. Within an
        // already loaded drive, keep the same file when its first row changes.
        if (cursor.followStart && cursor.paths.isEmpty() &&
            (sections.file(active) == null || sections.row(sections.start)?.sectionId != cursor.selectedVolume)
        ) return sections.start
        if (active in sections.nav) return active
        cursor.favorite?.let { return sections.favoriteAt(it.id, it.index) }
        cursor.recent?.let { return sections.recentAt(it.id, it.index) }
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

    private var beforeMove: String? = null

    private fun set(key: String, resetColumn: Boolean = true) {
        beforeMove = cursor.selected
        val destination = layout.sections.row(key)?.sectionId
        if (parentLayout?.volume != destination) parentLayout = null
        val previous = cursor.fullSection ?: layout.sections.row(cursor.selected)?.sectionId
        if (previous != null && previous != destination &&
            (previous == cursor.fullSection ||
                previous in layout.sections.settings.limits && previous in cursor.paths)) {
            // A media overlay leaves selection unchanged. Only a genuine move to a
            // different section folds the old window and releases its nested folders.
            rebuild(cursor.paths - previous, null)
            forgetSelection(previous)
        }
        val sections = layout.sections
        val cell = sections.nav.locate(key) ?: return
        val row = sections.rows[cell.row]
        if (cursor.returnTo?.section != destination) cursor.returnTo = null
        cursor.favorite = if (row is SectionRow.Favorites) row.items.getOrNull(cell.col)?.let {
            FavoritePosition(it.id, row.offset + cell.col)
        } else null
        cursor.recent = if (row is SectionRow.Recent) row.items.getOrNull(cell.col)?.let {
            FavoritePosition(it.item.id, row.offset + cell.col)
        } else null
        cursor.followStart = cursor.recent == null && key == sections.start && cursor.paths.isEmpty() && row !is SectionRow.Cards &&
            cursor.favorite == null && cursor.returnTo == null
        cursor.selectedVolume = when (row) {
            is SectionRow.Message -> row.id.takeIf { it.isNotEmpty() }
            is SectionRow.Files -> row.id
            is SectionRow.Recent -> RECENT_SECTION
            is SectionRow.Cards -> {
                cursor.channelSelection[row.id] = ProgramPosition(key, row.offset + cell.col)
                row.id
            }
            else -> null
        }
        // Hiding a file, or closing a confirmed empty network folder, can remove
        // the cursor's key. Resolve neighbours in the full directory, not the
        // truncated preview. The index is captured during flattening in Catalog.
        val item = (row as? SectionRow.Files)?.items?.getOrNull(cell.col)
        cursor.afterRemoval = if (item != null && !item.close && item.status == null)
            sections.neighbours(item) else emptyList()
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

    private fun Sections.neighbours(item: Item): List<String> = buildList {
        var node = item
        while (node.siblingIndex >= 0) {
            val at = node.siblingIndex
            node.siblings.getOrNull(at + 1)?.let { add(Item.keyOf(item.volume, it.id)) }
            node.siblings.getOrNull(at - 1)?.let { add(Item.keyOf(item.volume, it.id)) }
            val parent = node.parents.lastOrNull() ?: break
            val key = Item.keyOf(item.volume, parent)
            add(Item.statusKey(item.volume, parent))
            add(key)
            if (node.siblings.size > 1) break
            node = file(key) ?: break
        }
    }

    // A horizontal row can contain thousands of cells. Bound both the index
    // and its generated strings, including keys made from deeply nested paths.
    private fun canKeepParent(): Boolean {
        var keys = 12_288
        var chars = 512 * 1024
        if (layout.sections.rows.size > keys) return false
        for (row in layout.sections.rows) {
            keys -= row.keys.size
            if (keys < 0) return false
            for (i in row.keys.indices) {
                chars -= row.keys[i].length
                if (chars < 0) return false
            }
        }
        return true
    }

    private fun rebuild(
        paths: Map<String, List<String>>, full: String? = cursor.fullSection,
        prepared: CatalogLayout? = null, opening: String? = null,
    ) {
        if (cursor.paths == paths && cursor.fullSection == full) return
        val saved = parentLayout?.takeIf { it.paths == paths && it.full == full }
        parentLayout = if (opening != null && canKeepParent()) {
            Parent(opening, cursor.paths, cursor.fullSection, layout)
        } else null
        cursor.fullSection?.takeIf { it != full }?.let(::forgetSelection)
        for ((volume, old) in cursor.paths) if (volume.isNetworkSection()) {
            val keep = paths[volume].orEmpty()
            for (id in old.asReversed()) {
                if (id !in keep) layout.sections.file(Item.keyOf(volume, id))?.let {
                    folderChanged(it.entry, false)
                }
            }
        }
        cursor.paths = paths
        layout = prepared ?: saved?.layout ?: CatalogLayout(build(paths, full), geometry)
        cursor.fullSection = layout.sections.expandedLimit
    }

    private fun present(
        origin: Int, anchor: String? = null, animate: Boolean = true, shortcutDirection: Int = 0,
    ) {
        if (layout == frame.layout && origin == frame.origin && viewport == frame.viewport &&
            cursor.offsets == frame.offsets) return
        frame = CatalogFrame(layout, origin, viewport, frame.takeIf { animate }, anchor,
            cursor.offsets, selected = cursor.selected, fromSelected = beforeMove, shortcutDirection = shortcutDirection)
        cursor.lastFrame = frame
    }

    fun resize(height: Int) {
        if (height <= 0 || viewport == height) return
        viewport = height
        refresh()
    }

    fun top() {
        cursor.returnTo = null
        rebuild(emptyMap(), null)
        cursor.offsets = emptyMap()
        cursor.stripSelection.clear()
        cursor.channelSelection.clear()
        set(layout.sections.start)
        present(0)
    }

    fun back(onRecentMenu: (String) -> Unit = {}, exit: () -> Unit) {
        val target = structure.back(current.value)
        val jump = cursor.returnTo
        if (jump != null && (target !is BackTarget.Collapse || target.folder.depth < jump.depth)) {
            cursor.returnTo = null
            val saved = jump.menu
            if (saved != null) {
                rebuild(saved.paths, saved.full)
                cursor.offsets = saved.offsets
                val key = saved.selection.takeIf { it in layout.sections.nav } ?: layout.sections.start
                set(key)
                reveal(key, shortcut = true)
                onRecentMenu(jump.origin.id)
            } else if (jump.source == ShortcutOrigin.RECENT) {
                val key = structure.recentAt(jump.origin.id, jump.origin.index)
                val expanded = jump.expanded || key !in structure.nav
                rebuild(cursor.paths - jump.section, RECENT_SECTION.takeIf { expanded })
                val next = key.takeIf { it in layout.sections.nav } ?: layout.sections.start
                set(next)
                reveal(next, shortcut = true)
            } else {
                val next = structure.favoriteAt(jump.origin.id, jump.origin.index)
                focusFavoriteKey(next, jump.expanded, cursor.paths - jump.section, returning = true)
            }
            return
        }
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

    fun focusFavorite(id: String): Boolean {
        if (structure.favorites.none { it.id == id }) return false
        val previous = structure.row(current.value)?.sectionId
        val paths = if (previous != null && previous in structure.settings.limits) cursor.paths - previous
            else cursor.paths
        return focusFavoriteKey(favoriteKey(id), cursor.fullSection == FAVORITES_SECTION, paths)
    }

    private fun focusFavoriteKey(
        key: String, expanded: Boolean, paths: Map<String, List<String>>, returning: Boolean = false,
    ): Boolean {
        val favorites = layout.sections
        val limit = favorites.settings.limits[FAVORITES_SECTION]
        val beyond = limit != null && favorites.favorites.size > limit &&
            (expanded || favorites.favorites.indexOfFirst { favoriteKey(it.id) == key } >= limit)
        rebuild(paths, FAVORITES_SECTION.takeIf { beyond })
        if (key !in layout.sections.nav) return false
        set(key)
        reveal(key, shortcut = returning)
        return true
    }

    /** A folder shortcut goes inside. "Show in folder" selects the original itself. */
    fun jumpToFolder(
        volume: String, path: List<String>, favoriteId: String, source: ShortcutOrigin = ShortcutOrigin.FAVORITES,
    ): Boolean {
        val entry = path.lastOrNull() ?: return false
        return jump(volume, path, entry, favoriteId, open = true, source)
    }

    fun jumpToEntry(
        volume: String, parents: List<String>, entry: String, favoriteId: String,
        source: ShortcutOrigin = ShortcutOrigin.FAVORITES,
    ): Boolean = jump(volume, parents, entry, favoriteId, open = false, source)

    private fun jump(
        volume: String, path: List<String>, entry: String, favoriteId: String, open: Boolean,
        source: ShortcutOrigin,
    ): Boolean {
        val index = when (source) {
            ShortcutOrigin.FAVORITES -> structure.favorites.indexOfFirst { it.id == favoriteId }
            ShortcutOrigin.RECENT -> structure.recent.indexOfFirst { it.id == favoriteId }
            ShortcutOrigin.MENU -> 0 // This item need not be visible on Home.
        }
        if (index < 0) return false
        val channel = volume.startsWith("channel:")
        if (channel && (open || path.isNotEmpty())) return false
        val paths = if (path.isEmpty()) cursor.paths - volume else cursor.paths + (volume to path)
        val full = volume.takeIf { it in structure.settings.limits }
        // Validate in a candidate layout before changing any visible state. A
        // disconnected source or stale link must leave the favorite selected.
        val candidate = if (paths == cursor.paths && full == cursor.fullSection) layout
            else CatalogLayout(build(paths, full), geometry)
        val key = if (channel) Program.keyOf(volume, entry) else Item.keyOf(volume, entry)
        val original = candidate.sections.file(key)
        if (channel) {
            if (candidate.sections.program(key) == null) return false
        } else {
            if (original == null || original.parents != (if (open) path.dropLast(1) else path)) return false
            if (open && (!original.isFolder || !original.expanded)) return false
        }
        val destination = if (open && original != null) {
            val first = original.entry.children.firstOrNull()?.let { Item.keyOf(volume, it.id) }
            val status = Item.statusKey(volume, entry)
            if (status in candidate.sections.nav) status else
                geometry.childTarget(candidate, key, original.firstChildFileKey(), first ?: key, viewport)
        } else key
        if (destination !in candidate.sections.nav) return false
        val menu = if (source == ShortcutOrigin.MENU)
            MenuReturn(cursor.selected, cursor.paths, cursor.fullSection, cursor.offsets) else null
        val originSection = if (source == ShortcutOrigin.RECENT) RECENT_SECTION else FAVORITES_SECTION
        cursor.returnTo = FavoriteJump(FavoritePosition(favoriteId, index),
            cursor.fullSection == originSection, volume, path.size, source, menu)
        rebuild(paths, full, candidate)
        if (menu == null) offset(originSection, 0)
        set(destination)
        reveal(destination, shortcut = true)
        // The resolver already refreshed the selected share path. Do not fetch it twice.
        if (open && original != null && volume.isNetworkSection() && original.entry.status == VolumeStatus.SCANNING) {
            folderChanged(original.entry, true)
        }
        return true
    }

    private fun forgetSelection(id: String) {
        cursor.stripSelection.remove(id)
        cursor.channelSelection.remove(id)
        offset(id, 0)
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
        val opening = !node.close && !node.expanded
        val directChild = opening && node.parents == cursor.paths[node.volume].orEmpty()
        rebuild(paths, opening = node.volume.takeIf { directChild })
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

    fun stopRepeating() = cursor.repeat.stop()

    fun releaseArrow(dx: Int, dy: Int) = cursor.repeat.release(dx, dy)

    fun arrow(dx: Int, dy: Int, repeatCount: Int, eventTime: Long, downTime: Long) {
        val steps = cursor.repeat.steps(dx, dy, repeatCount, eventTime, downTime)
        if (steps > 0) move(dx, dy, steps)
    }

    fun move(dx: Int, dy: Int) = move(dx, dy, 1)

    private fun move(dx: Int, dy: Int, steps: Int) {
        val key = current.value
        val from = structure.row(key)
        val wrap = dx != 0 && from is SectionRow.Content && from.columns > 1 && from.strip == null
        // Advance over navigation cells, never over raw row numbers (headings
        // have no cells). Commit only once. Stop at an edge before crossing,
        // then land on the adjacent section or wrapped row in the next event.
        var target = key
        for (i in 0 until steps) {
            val next = structure.nav.move(target, dx, dy, wrap, cursor.column)
            if (next == target) break
            val row = structure.row(next) ?: break
            if (row.sectionId != from?.sectionId || dx != 0 && row !== from || from?.sectionId == null) {
                if (i == 0) target = next
                break
            }
            target = next
        }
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
        val key = current.value
        set(key, resetColumn = key != cursor.selected)
        reveal(key, restoring = true)
    }

    private fun reveal(
        key: String, restoring: Boolean = false, anchor: String? = null, shortcut: Boolean = false,
    ) {
        val cell = layout.sections.nav.locate(key) ?: return
        val row = layout.sections.rows[cell.row]
        if (row.strip != null) offset(row.strip, row.centeredOffset(cell.col))
        val origin = layout.centeredOrigin(cell.row, viewport, cursor.returnTo?.section)
        if (shortcut) {
            // Do not fly over intervening sections. Compare rows within one
            // snapshot: opening a path may also collapse a limited favorites row.
            val old = frame.layout
            val from = beforeMove
            val source = from?.let(old::locate)
            val target = old.locate(key)
            val currentSource = from?.let(layout::locate)
            val direction = when {
                source != null && target != null -> target.row.compareTo(source.row)
                currentSource != null -> cell.row.compareTo(currentSource.row)
                else -> origin.compareTo(frame.origin)
            }
            present(origin, animate = false, shortcutDirection = direction)
            return
        }
        val changed = if (frame.layout !== layout) key else null
        present(origin, anchor ?: changed, animate = !restoring)
    }
}
