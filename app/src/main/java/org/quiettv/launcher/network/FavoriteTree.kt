package org.quiettv.launcher.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteKind
import org.quiettv.launcher.favorites.FavoriteLink
import org.quiettv.launcher.favorites.folderTarget
import org.quiettv.launcher.favorites.valid

/**
 * Traverse only the requested branch. A path for the next listing always comes from a fresh,
 * unambiguous directory row. A restored ZIP cannot supply paths or cause a recursive search.
 */
internal suspend fun favoriteTree(
    volume: Volume, link: FavoriteLink, list: suspend (String) -> List<Entry>,
): Volume {
    require(link.valid() && link.source.startsWith("smb:") && link.source == volume.id &&
        link.sourceToken == volume.sourceToken)
    val folders = if (link.kind == FavoriteKind.FOLDER) link.route + link.target else link.route
    fun status(items: List<Entry>) = if (items.isEmpty()) VolumeStatus.EMPTY else VolumeStatus.READY
    suspend fun visit(path: String, depth: Int, previous: List<Entry>): List<Entry> {
        currentCoroutineContext().ensureActive()
        val entries = list(path)
        val wanted = folders.getOrNull(depth)
        val folder = if (wanted == null) null else entries.singleOrNull {
            it.kind == Kind.FOLDER && folderTarget(it.id) == wanted
        }
        val cache = previous.filter { it.kind == Kind.FOLDER && it.children.isNotEmpty() }.associateBy { it.id }
        return entries.map { item ->
            val old = cache[item.id]
            when {
                item === folder -> {
                    val child = if (path.isEmpty()) item.title else "$path/" + item.title
                    require(item.id == volume.id + "/" + child && item.title !in setOf(".", "..") &&
                        item.title.isNotBlank() && '/' !in item.title && '\\' !in item.title)
                    val children = visit(child, depth + 1, old?.children.orEmpty())
                    item.copy(children = children, status = status(children))
                }
                old != null && item.kind == Kind.FOLDER -> item.copy(children = old.children, status = old.status)
                else -> item
            }
        }
    }
    val entries = visit("", 0, volume.entries)
    return volume.copy(status = status(entries), entries = entries)
}
