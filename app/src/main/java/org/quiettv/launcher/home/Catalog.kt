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
    fun items(volume: Volume, open: List<String>): List<Item> = buildList {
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

    private fun filter(files: List<Entry>, types: Set<Kind>): List<Entry> = files.mapNotNull {
        if (it.kind == Kind.FOLDER) {
            val children = filter(it.children, types)
            if (children.isEmpty()) null else it.copy(children = children)
        } else it.takeIf { f -> f.kind in types }
    }

    /** Do not infer partition ownership from a display name or a guessed device path. */
    fun visible(raw: List<Volume>, hidden: Set<String>, types: Set<Kind>): List<Volume> {
        val selected = raw.filter { it.id !in hidden }.map { volume ->
            if (volume.status != VolumeStatus.READY) volume else {
                val entries = filter(volume.entries, types)
                volume.copy(entries = entries, status = if (entries.isEmpty()) VolumeStatus.EMPTY else VolumeStatus.READY)
            }
        }
        return selected.filter { it.status != VolumeStatus.EMPTY }.ifEmpty { selected.take(1) }
    }
}

/** Navigation has no dependency on Android focus search or the position of a recycled view. */
data class Cell(val row: Int, val col: Int)

class Navigation(val keys: List<List<String>>) {
    private val positions = buildMap<String, Cell> {
        this@Navigation.keys.forEachIndexed { y, row -> row.forEachIndexed { x, key -> put(key, Cell(y, x)) } }
    }
    fun locate(key: String) = positions[key]
    operator fun contains(key: String) = key in positions

    fun move(key: String, dx: Int, dy: Int, wrapRows: Boolean = false, preferredColumn: Int? = null): String {
        val at = positions[key] ?: return key
        var y = (at.row + dy).coerceIn(keys.indices)
        var x = if (dy != 0) preferredColumn ?: at.col else at.col + dx
        if (dy == 0 && wrapRows) {
            if (x < 0 && y > 0) { y--; x = keys[y].lastIndex }
            if (x > keys[y].lastIndex && y < keys.lastIndex) { y++; x = 0 }
        }
        return keys[y][x.coerceIn(keys[y].indices)]
    }
}
