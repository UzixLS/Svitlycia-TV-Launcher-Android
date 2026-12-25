package org.quiettv.launcher.recent

import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.favorites.FavoriteItem
import org.quiettv.launcher.favorites.FavoriteLink
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.prefs.Preferences

/** No network reads. Like favorites, a missing or ambiguous match is never launched by title. */
internal fun resolveRecent(
    links: List<FavoriteLink>, volumes: List<Volume>, channels: List<AppChannel>,
): List<FavoriteItem> {
    if (links.isEmpty()) return emptyList()
    val pinned = links.asSequence().take(MAX_RECENT).filter { it.canRecord() }.distinctBy { it.id }
        .associateBy { it.id }
    val targets = Favorites.resolve(
        Preferences(favorites = pinned.keys.toList(), favoriteLinks = pinned), emptyList(), volumes, channels,
    )
    val labels = targets.associateTo(mutableMapOf()) { item ->
        item.id to Favorites.safeTitle(item.title).ifBlank { pinned.getValue(item.id).title }
    }

    // Add context only to otherwise identical names. Read a parent caption solely from a
    // resolved catalogue branch, never from a path, provider ID or stored fingerprint.
    fun distinguish(by: (FavoriteItem) -> String) {
        val counts = labels.values.groupingBy { it }.eachCount()
        for (item in targets) {
            val label = labels.getValue(item.id)
            if (counts.getValue(label) == 1) continue
            val suffix = by(item)
            if (suffix.isNotBlank()) labels[item.id] = "$label · $suffix"
        }
    }
    distinguish { pinned.getValue(it.id).sourceTitle }
    distinguish { item ->
        val volume = volumes.singleOrNull { it.id == item.volume } ?: return@distinguish ""
        var children = volume.entries
        var parent = ""
        for (id in item.parents) {
            val folder = children.firstOrNull { it.id == id } ?: return@distinguish ""
            parent = folder.title
            children = folder.children
        }
        Favorites.safeTitle(parent).take(36).dropLastWhile { it.isHighSurrogate() }
    }

    // Use identity order so opening the second of two matches does not swap their suffixes.
    val used = labels.values.toMutableSet()
    for ((label, matches) in labels.entries.groupBy({ it.value }, { it.key })) {
        if (matches.size < 2) continue
        var number = 1
        for (id in matches.sorted()) {
            while (!used.add("$label #$number")) number++
            labels[id] = "$label #$number"
        }
    }
    return targets.map { it.withLabel(labels.getValue(it.id)) }
}

private fun FavoriteItem.withLabel(label: String) = if (title == label) this else FavoriteItem(
    id, label, kind, state, app, volume, entry, parents, siblings, channel, card,
)
