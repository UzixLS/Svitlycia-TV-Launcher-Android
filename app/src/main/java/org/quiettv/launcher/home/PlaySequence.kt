package org.quiettv.launcher.home

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.hiddenFileTargets
import org.quiettv.launcher.prefs.Preferences

/**
 * Each source already orders its full directory naturally. Preserve that order within a type,
 * without looking at the flattened, expanded, or limited rows that happen to be on screen.
 */
internal class PlaySequence(
    volume: Volume,
    prefs: Preferences,
    selected: Entry,
    contents: List<Entry>,
    recursive: Boolean,
    explicitFavorite: Boolean = false,
) {
    val source = volume.copy(entries = emptyList())
    private val hidden = volume.hiddenFileTargets(prefs)
    private val allowed = listOf(Kind.VIDEO, Kind.AUDIO).filter {
        it in prefs.types && (selected.kind == Kind.FOLDER || selected.kind == it)
    }

    private fun visible(entry: Entry) = hidden.isEmpty() || entry.fileTarget() !in hidden

    // Sidecars remain attached to their movie. Even a hidden movie's track isn't a separate song.
    private fun files(entries: List<Entry>, start: Entry? = null, favorite: Boolean = false): List<Entry> {
        val tracks = entries.flatMapTo(hashSetOf()) { it.externalAudio.map(Entry::id) }
        val playable = entries.filter {
            it.kind in allowed && it.status == VolumeStatus.READY && it.live == null && it.id !in tracks &&
                (favorite && it.id == start?.id || visible(it))
        }
        if (start == null) return playable
        val index = playable.indexOfFirst { it.id == start.id && it.fileTarget() == start.fileTarget() }
        return if (index < 0) emptyList() else playable.drop(index)
    }

    // Re-entrant continuation: a cancelled read never consumes a directory.
    private class Pending(val folder: Entry, val rest: Pending?)

    private fun children(entries: List<Entry>, parent: Entry, rest: Pending?): Pending? {
        var next = rest
        for (dir in entries.asReversed()) {
            if (dir.kind != Kind.FOLDER || !visible(dir)) continue
            if (source.id.isNetworkSection() && dir.id.substringBeforeLast('/') != parent.id) continue
            next = Pending(dir, next)
        }
        return next
    }

    private val initial: List<Entry>
    private val pending: Pending?
    val choices: List<Kind>

    init {
        var next = if (recursive && selected.kind == Kind.FOLDER) children(contents, selected, null) else null
        initial = buildList {
            addAll(files(contents, selected.takeUnless { it.kind == Kind.FOLDER }, explicitFavorite))
            if (!source.id.isNetworkSection() && next != null) {
                val seen = hashSetOf(selected.id)
                while (true) {
                    val node = next ?: break
                    next = node.rest
                    val folder = node.folder
                    if (!seen.add(folder.id)) continue
                    addAll(files(folder.children))
                    next = children(folder.children, folder, next)
                }
            }
        }
        pending = next
        // Unknown SMB descendants must not be scanned just to decide which menu to show.
        choices = allowed.filter { kind -> pending != null || initial.any { it.kind == kind } }
    }

    suspend fun start(kind: Kind, list: suspend (Volume, Entry) -> List<Entry>): Playback? {
        require(kind in allowed)
        return batch(kind, initial, pending, false, list)
    }

    private suspend fun batch(
        kind: Kind, files: List<Entry>, pending: Pending?, continuation: Boolean,
        list: suspend (Volume, Entry) -> List<Entry>,
    ): Playback? {
        var items = files.filter { it.kind == kind }
        var rest = pending
        while (items.isEmpty()) {
            val node = rest ?: return null
            currentCoroutineContext().ensureActive()
            val entries = list(source, node.folder)
            currentCoroutineContext().ensureActive()
            items = files(entries).filter { it.kind == kind }
            rest = children(entries, node.folder, node.rest)
        }
        val next = rest
        return Playback(source.id, items, 0, fromBeginning = continuation, playAll = true,
            nextBatch = if (next == null) null else suspend { batch(kind, emptyList(), next, true, list) })
    }
}
