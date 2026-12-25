package org.quiettv.launcher.home

import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus

data class Playback(val volume: String, val items: List<Entry>, val startIndex: Int)

data class Item(
    val volume: String,
    val entry: Entry,
    val parents: List<String>,
    val siblings: List<Entry>,
    val close: Boolean = false,
    val expanded: Boolean = false,
) {
    val key = if (close) "close:$volume:${entry.id}" else keyOf(volume, entry.id)
    val depth get() = parents.size
    val isFolder get() = entry.kind == Kind.FOLDER

    /** A file below a long run of folders may be off-screen. The caller chooses a visible fallback. */
    fun firstChildFileKey(): String? = entry.children.firstOrNull { it.kind != Kind.FOLDER }
        ?.let { keyOf(volume, it.id) }

    /** The player cannot traverse into subfolders or another source. */
    fun queue(): Playback {
        val files = when (entry.kind) {
            Kind.AUDIO, Kind.PHOTO -> siblings.filter { it.kind == entry.kind }
            else -> listOf(entry)
        }
        return Playback(volume, files, files.indexOfFirst { it.id == entry.id }.coerceAtLeast(0))
    }

    /** At most one open sibling. A close cell is part of the child group. */
    fun toggle(): Pair<List<String>, String> {
        val next = when {
            close -> parents.dropLast(1)
            expanded -> parents
            else -> parents + entry.id
        }
        val target = if (expanded || close) entry.id else entry.children.firstOrNull()?.id ?: entry.id
        return next to keyOf(volume, target)
    }

    companion object {
        fun keyOf(volume: String, id: String) = "item:$volume:$id"
    }
}

object Catalog {
    fun items(volume: Volume, open: List<String>): List<Item> = buildList(volume.entries.size) {
        fun addChildren(children: List<Entry>, parents: List<String>) {
            for (file in children) {
                val expanded = file.kind == Kind.FOLDER && file.id == open.getOrNull(parents.size)
                val cell = Item(volume.id, file, parents, children, expanded = expanded)
                add(cell)
                if (expanded) {
                    val chain = parents + file.id
                    add(cell.copy(parents = chain, close = true))
                    addChildren(file.children, chain)
                }
            }
        }
        addChildren(volume.entries, emptyList())
    }

    /** Reuse unchanged branches rather than cloning an entire library on a filter change. */
    private fun filter(files: List<Entry>, types: Set<Kind>): List<Entry> {
        var changed: ArrayList<Entry>? = null
        files.forEachIndexed { i, file ->
            val visible = if (file.kind == Kind.FOLDER) {
                val children = filter(file.children, types)
                when {
                    children.isEmpty() -> null
                    children === file.children -> file
                    else -> file.copy(children = children)
                }
            } else file.takeIf { it.kind in types }
            if (visible !== file && changed == null) {
                changed = ArrayList<Entry>(files.size).apply { addAll(files.subList(0, i)) }
            }
            if (visible != null) changed?.add(visible)
        }
        return changed ?: files
    }

    /** Do not infer partition ownership from a display name or a guessed device path. */
    fun visible(raw: List<Volume>, hidden: Set<String>, types: Set<Kind>): List<Volume> {
        val selected = raw.filter { it.id !in hidden }.map { volume ->
            if (volume.status != VolumeStatus.READY) volume else {
                val entries = filter(volume.entries, types)
                when {
                    entries.isEmpty() -> volume.copy(entries = entries, status = VolumeStatus.EMPTY)
                    entries === volume.entries -> volume
                    else -> volume.copy(entries = entries)
                }
            }
        }
        return selected.filter { it.status != VolumeStatus.EMPTY }.ifEmpty { selected.take(1) }
    }
}

/** Navigation has no dependency on Android focus search or the position of a recycled view. */
data class Cell(val row: Int, val col: Int)

class Navigation(val keys: List<List<String>>) {
    private val positions = buildMap<String, Cell>(keys.sumOf { it.size }) {
        this@Navigation.keys.forEachIndexed { y, row -> row.forEachIndexed { x, key -> put(key, Cell(y, x)) } }
    }
    fun locate(key: String) = positions[key]
    operator fun contains(key: String) = key in positions

    fun move(key: String, dx: Int, dy: Int, wrapRows: Boolean = false, preferredColumn: Int? = null): String {
        val at = positions[key] ?: return key
        if (dy != 0) {
            // Keep physical row numbers for LazyColumn anchoring. Only skip inert rows at the destination.
            val step = if (dy > 0) 1 else -1
            var y = (at.row + dy).coerceIn(keys.indices)
            while (y in keys.indices && keys[y].isEmpty()) y += step
            if (y !in keys.indices || y == at.row) return key
            val enteringDrive = step > 0 && keys[y - 1].isEmpty()
            val x = if (enteringDrive) 0 else preferredColumn ?: at.col
            return keys[y][x.coerceIn(keys[y].indices)]
        }
        val row = keys[at.row]
        val x = at.col + dx
        if (wrapRows) {
            // A passive drive heading is a horizontal boundary. Use Up/Down to switch drives.
            if (x < 0) return keys.getOrNull(at.row - 1)?.lastOrNull() ?: key
            if (x > row.lastIndex) return keys.getOrNull(at.row + 1)?.firstOrNull() ?: key
        }
        return row[x.coerceIn(row.indices)]
    }
}
