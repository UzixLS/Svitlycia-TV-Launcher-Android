package org.quiettv.launcher.home

import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus

internal fun String.isNetworkSection() = startsWith("smb:")
internal fun String.isPlaylist() = startsWith("iptv:")

data class Playback(
    val volume: String,
    val items: List<Entry>,
    val startIndex: Int,
    val fromBeginning: Boolean = false,
    val playAll: Boolean = false,
    val nextBatch: (suspend () -> Playback?)? = null,
)

/** Shared drawing and navigation identity only. Program actions never enter the file player. */
sealed interface CatalogTile {
    val key: String
    val title: String
}

class Program(val channel: String, val card: ChannelCard, val source: TvApp?) : CatalogTile {
    override val key = keyOf(channel, card.key)
    override val title get() = card.title
    companion object {
        fun keyOf(channel: String, card: String) = "program:${channel.length}:$channel:$card"
    }
}

data class Item(
    val volume: String,
    val entry: Entry,
    val parents: List<String>,
    val siblings: List<Entry>,
    val close: Boolean = false,
    val expanded: Boolean = false,
    val status: VolumeStatus? = null,
    val siblingIndex: Int = -1,
) : CatalogTile {
    override val title get() = entry.title
    override val key = when {
        status != null -> statusKey(volume, entry.id)
        close -> "close:$volume:${entry.id}"
        else -> keyOf(volume, entry.id)
    }
    val depth get() = parents.size
    val isFolder get() = status == null && entry.kind == Kind.FOLDER

    /** A file below a long run of folders may be off-screen. The caller chooses a visible fallback. */
    fun firstChildFileKey(): String? = entry.children.firstOrNull { it.kind != Kind.FOLDER }
        ?.let { keyOf(volume, it.id) }

    /** The player cannot traverse into subfolders or another source. */
    fun queue(): Playback {
        val files = if (volume.isPlaylist()) siblings.filter { it.kind == Kind.VIDEO } else when (entry.kind) {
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
        val target = when {
            expanded || close -> keyOf(volume, entry.id)
            volume.isNetworkSection() && (entry.status != VolumeStatus.READY || entry.children.isEmpty()) ->
                statusKey(volume, entry.id)
            else -> keyOf(volume, entry.children.firstOrNull()?.id ?: entry.id)
        }
        return next to target
    }

    companion object {
        fun statusKey(volume: String, id: String) = "folder-status:$volume:$id"
        fun keyOf(volume: String, id: String) = "item:$volume:$id"
    }
}

object Catalog {
    fun items(volume: Volume, open: List<String>, limit: Int = Int.MAX_VALUE): List<Item> {
        val result = ArrayList<Item>(minOf(volume.entries.size, limit.coerceAtLeast(0)))
        fun addChildren(children: List<Entry>, parents: List<String>) {
            for ((index, file) in children.withIndex()) {
                if (result.size >= limit) return
                val expanded = file.kind == Kind.FOLDER && file.id == open.getOrNull(parents.size)
                val cell = Item(volume.id, file, parents, children, expanded = expanded, siblingIndex = index)
                result.add(cell)
                if (expanded && result.size < limit) {
                    val chain = parents + file.id
                    result.add(cell.copy(parents = chain, close = true))
                    if (result.size >= limit) return
                    if (volume.id.isNetworkSection() && (file.status != VolumeStatus.READY || file.children.isEmpty())) {
                        val status = if (file.status == VolumeStatus.READY) VolumeStatus.EMPTY else file.status
                        result.add(cell.copy(parents = chain, status = status))
                        // Keep a newly confirmed subfolder visible below its parent's retry action.
                        if (status == VolumeStatus.ERROR && result.size < limit && file.children.size == 1 &&
                            file.children.single().id == open.getOrNull(chain.size)) {
                            addChildren(file.children, chain)
                        }
                    } else addChildren(file.children, chain)
                }
            }
        }
        addChildren(volume.entries, emptyList())
        return result
    }

    /** Reuse unchanged branches rather than cloning an entire library on a filter change. */
    private fun filter(files: List<Entry>, types: Set<Kind>, network: Boolean): List<Entry> {
        var changed: ArrayList<Entry>? = null
        files.forEachIndexed { i, file ->
            val visible = if (file.kind == Kind.FOLDER) {
                val children = filter(file.children, types, network)
                when {
                    children.isEmpty() && !network -> null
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
        val selected = raw.filter { it.id !in hidden || it.id.isNetworkSection() || it.id.isPlaylist() }.map { volume ->
            if (volume.status != VolumeStatus.READY || volume.id.isPlaylist()) volume else {
                val entries = filter(volume.entries, types, volume.id.isNetworkSection())
                when {
                    entries.isEmpty() -> volume.copy(entries = entries, status = VolumeStatus.EMPTY)
                    entries === volume.entries -> volume
                    else -> volume.copy(entries = entries)
                }
            }
        }
        // An online network share cannot stand in for a connected but empty USB drive.
        val local = selected.filterNot { it.id.isNetworkSection() || it.id.isPlaylist() }
        val fallback = local.firstOrNull()?.takeIf { local.all { it.status == VolumeStatus.EMPTY } }
        return selected.filter { it.status != VolumeStatus.EMPTY || it.id.isNetworkSection() || it.id.isPlaylist() || it === fallback }
    }
}

/** Navigation has no dependency on Android focus search or the position of a recycled view. */
data class Cell(val row: Int, val col: Int)

class Navigation internal constructor(
    val keys: List<List<String>>, private val blocks: List<Block>,
) {
    constructor(keys: List<List<String>>) : this(keys, emptyList())

    // Each immutable block indexes its own rows. Inserting a preceding folder
    // shifts just its offset, not the positions of thousands of media entries.
    internal class Block(val offset: Int, val rows: Int, val positions: Map<String, Cell>)

    private val positions = buildMap<String, Cell>(keys.sumOf { it.size } - blocks.sumOf { it.positions.size }) {
        var row = 0
        for (block in blocks) {
            while (row < block.offset) {
                this@Navigation.keys[row].forEachIndexed { x, key -> put(key, Cell(row, x)) }
                row++
            }
            row += block.rows
        }
        while (row < this@Navigation.keys.size) {
            this@Navigation.keys[row].forEachIndexed { x, key -> put(key, Cell(row, x)) }
            row++
        }
    }

    fun locate(key: String): Cell? {
        positions[key]?.let { return it }
        for (i in blocks.indices) {
            val block = blocks[i]
            val local = block.positions[key] ?: continue
            return Cell(block.offset + local.row, local.col)
        }
        return null
    }

    operator fun contains(key: String) = key in positions || blocks.any { key in it.positions }

    fun move(key: String, dx: Int, dy: Int, wrapRows: Boolean = false, preferredColumn: Int? = null): String {
        val at = locate(key) ?: return key
        if (dy != 0) {
            // Keep physical row numbers for window anchoring. Only skip inert rows at the destination.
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
