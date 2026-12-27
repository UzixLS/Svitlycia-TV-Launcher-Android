package org.quiettv.launcher.favorites

import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.prefs.Preferences

private val unsafe = Regex(
    """(?i)(?:[/\\@?=]|%[a-f0-9]{2}|#Intent|(?:https?|content|file|intent|smb|smbqt|data|javascript|ftp|rtsp|mailto):|""" +
        """(?:^|[\s:])(?:bearer|password|passwd|secret|token|key|auth|пароль|токен)[\s:]|""" +
        """[a-z0-9-]+\.(?!(?:mkv|avi|mp[234]|m4[av]|webm|mov|flv|wmv|ts|m2ts|flac|wav|ogg|aac|jpe?g|png|webp|gif|bmp|heic|avif)\b)[a-z]{2,}\b|""" +
        """\d{1,3}(?:\.\d{1,3}){3}|(?:[0-9a-f]{0,4}:){3}|[a-z0-9_-]{32,})""",
)

private fun String.label(limit: Int): String {
    if (length > 4096 || unsafe.containsMatchIn(this)) return ""
    val cleaned = filterNot {
        it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' || it == '\uFFFE' || it == '\uFFFF'
    }.trim()
    if (unsafe.containsMatchIn(cleaned)) return ""
    var i = 0
    while (i < cleaned.length) {
        val c = cleaned[i++]
        if (c.isLowSurrogate() || c.isHighSurrogate() &&
            (i == cleaned.length || !cleaned[i++].isLowSurrogate())) return ""
    }
    if (cleaned.length <= limit) return cleaned
    val left = cleaned.take(limit - 33).dropLastWhile { it.isHighSurrogate() }
    val right = cleaned.takeLast(32).dropWhile { it.isLowSurrogate() }
    return "$left…$right"
}

private fun Volume.token(): String = if (id.startsWith("usb:")) fingerprint("disk", id) else sourceToken

/** A lazy folder walk has no materialized child tree to pass to visible(). */
internal fun Volume.hiddenFileTargets(prefs: Preferences): Set<String> {
    if (prefs.hidden.isEmpty()) return emptySet()
    val key = sourceId(id)
    val token = token()
    return prefs.hidden.values.filter { it.source == key && it.sourceToken == token }.mapTo(hashSetOf()) { it.target }
}

private fun kind(volume: String, entry: Entry): FavoriteKind = if (volume.startsWith("iptv:")) {
    if (entry.kind == Kind.FOLDER) FavoriteKind.IPTV_GROUP else FavoriteKind.IPTV_CHANNEL
} else FavoriteKind.valueOf(entry.kind.name)

internal fun folderTarget(id: String) = fingerprint("folder", id)

/** IPTV IDs already contain the playlist's digest of the stream URL, title and group. */
internal fun entryTarget(volume: String, entry: Entry): String = when {
    volume.startsWith("iptv:") -> entry.live?.identity ?: entry.id.substringAfterLast('/')
    else -> entry.fileTarget()
}

internal fun fileTargetOf(entry: Entry): String = when {
    entry.kind == Kind.FOLDER -> folderTarget(entry.id)
    else -> fingerprint(entry.kind.name, entry.id, entry.size.toString(), entry.modified.toString())
}

private fun cardTarget(card: ChannelCard) =
    fingerprint("program", card.sourcePackage, card.activityName, card.dataUri, card.title)

private fun smbParents(volume: String, id: String): List<String>? {
    if (!id.startsWith("$volume/")) return null
    val result = mutableListOf<String>()
    var at = volume.length + 1
    while (true) {
        val next = id.indexOf('/', at)
        if (next == -1) return result.takeIf { at < id.length }
        if (at == next || result.size == MAX_ROUTE) return null
        result += folderTarget(id.take(next))
        at = next + 1
    }
}

/** Only SMB links carry every ancestor. A saved folder targets the folder itself,
 * so its contents need not be visited unless a different link goes through it. */
private class VolumeTargets(volume: Volume, wanted: List<FavoriteLink>) {
    private val id = volume.id
    private val token = volume.token()
    val links = wanted.filter { it.sourceToken == token }
    private val byKind = links.groupBy { it.kind }.mapValues { (_, rows) -> rows.associateBy { it.target } }
    private val ancestors = if (id.startsWith("smb:")) links.flatMapTo(hashSetOf()) { it.route } else null

    fun key(item: Entry): String? = when {
        item.kind == Kind.FOLDER && !ancestors.isNullOrEmpty() -> item.fileTarget()
        kind(id, item) in byKind -> entryTarget(id, item)
        else -> null
    }

    fun match(item: Entry, key: String?) = key?.let { byKind[kind(id, item)]?.get(it) }
    fun descend(key: String?) = ancestors == null || key != null && key in ancestors
}

/** Resolve from fresh in-memory entries. Display captions and database row numbers are never launch data. */
object Favorites {
    fun safeTitle(value: String): String = value.label(MAX_LABEL)

    fun app(app: TvApp) = FavoriteItem(app.id, app.title, app = app)

    fun entry(volume: Volume, entry: Entry): FavoriteLink? {
        val id = volume.id
        val route = when {
            id.startsWith("smb:") -> smbParents(id, entry.id) ?: return null
            id.startsWith("usb:") -> emptyList()
            id.startsWith("iptv:") && entry.id.startsWith("$id/") &&
                (entry.kind == Kind.FOLDER || entry.kind == Kind.VIDEO) -> emptyList()
            else -> return null
        }
        val sourceTitle = if (id.startsWith("smb:")) "SMB" else volume.title.label(MAX_SOURCE_LABEL)
        return FavoriteLink(
            kind(id, entry), safeTitle(entry.title).ifEmpty { "…" }, sourceTitle,
            sourceId(id), volume.token(), entryTarget(id, entry), route,
        ).takeIf { it.valid() }
    }

    fun card(channel: String, card: ChannelCard, sourceTitle: String = ""): FavoriteLink? {
        if (!channel.startsWith("channel:") || card.sourcePackage.isBlank() || card.dataUri.isBlank() ||
            channel.substringAfter(':').substringBefore(':') != card.sourcePackage ||
            !card.key.startsWith("$channel:card:")
        ) return null
        return FavoriteLink(
            FavoriteKind.CARD, safeTitle(card.title).ifEmpty { "…" }, sourceTitle.label(MAX_SOURCE_LABEL),
            sourceId(channel), fingerprint("publisher", card.sourcePackage), cardTarget(card),
        ).takeIf { it.valid() }
    }

    fun resolve(
        p: Preferences, apps: List<TvApp>, volumes: List<Volume>, channels: List<AppChannel>,
    ): List<FavoriteItem> {
        if (p.favorites.isEmpty()) return emptyList()
        val installed = apps.associateBy { it.id }
        val links = p.favoriteLinks.values.groupBy { it.source }
        val results = mutableMapOf<String, FavoriteItem>()
        if (links.isNotEmpty()) {
            val disks = volumes.groupBy { sourceId(it.id) }
            val feeds = channels.groupBy { sourceId(it.key) }
            for ((source, wanted) in links) {
                disks[source]?.singleOrNull()?.let { resolveVolume(it, wanted, results) }
                feeds[source]?.singleOrNull()?.let { resolveChannel(it, wanted, results) }
            }
        }
        return p.favorites.mapNotNull { id ->
            val link = p.favoriteLinks[id]
            when {
                link != null -> results[id] ?: FavoriteItem(id, link.title, link.kind, FavoriteState.OFFLINE)
                id.startsWith("fav:") -> null
                else -> installed[id]?.let(::app)
                    ?: FavoriteItem(id, id.substringBefore('/'), state = FavoriteState.OFFLINE)
            }
        }
    }

    private fun resolveChannel(
        feed: AppChannel, wanted: List<FavoriteLink>, results: MutableMap<String, FavoriteItem>,
    ) {
        val targets = wanted.associateBy { it.target }
        for (card in feed.cards) {
            val link = targets[cardTarget(card)] ?: continue
            if (Favorites.card(feed.key, card)?.id != link.id || link.id in results) continue
            results[link.id] = FavoriteItem(link.id, card.title, link.kind, channel = feed.key, card = card)
        }
    }

    internal fun resolveEntry(volume: Volume, link: FavoriteLink): FavoriteItem? {
        val result = mutableMapOf<String, FavoriteItem>()
        resolveVolume(volume, listOf(link), result)
        return result[link.id]?.takeIf { it.state == FavoriteState.READY }
    }

    private fun resolveVolume(
        volume: Volume, wanted: List<FavoriteLink>, results: MutableMap<String, FavoriteItem>,
    ) {
        val network = volume.id.startsWith("smb:")
        if (volume.status == VolumeStatus.SCANNING && network) {
            for (link in wanted) results[link.id] = link.pending(volume.id)
            return
        }
        if (volume.status != VolumeStatus.READY) return
        val targets = VolumeTargets(volume, wanted)
        if (targets.links.isEmpty()) return
        val pending = hashSetOf<String>()
        val duplicate = hashSetOf<String>()
        val path = mutableListOf<String>()
        fun walk(items: List<Entry>) {
            for (item in items) {
                val key = targets.key(item)
                val link = targets.match(item, key)
                if (link != null && entry(volume, item)?.id == link.id) {
                    if (link.id in results) duplicate.add(link.id)
                    results[link.id] = FavoriteItem(
                        link.id, item.title, link.kind, volume = volume.id, entry = item,
                        parents = path.toList(), siblings = items,
                    )
                }
                if (item.kind == Kind.FOLDER && targets.descend(key)) {
                    if (network && item.status == VolumeStatus.SCANNING && key != null) pending.add(key)
                    if (item.children.isNotEmpty()) {
                        path += item.id
                        walk(item.children)
                        path.removeAt(path.lastIndex)
                    }
                }
            }
        }
        walk(volume.entries)
        duplicate.forEach(results::remove)
        if (pending.isNotEmpty()) for (link in targets.links) {
            if (link.id !in results && link.route.any { it in pending }) results[link.id] = link.pending(volume.id)
        }
    }

    private fun FavoriteLink.pending(volume: String) =
        FavoriteItem(id, title, kind, FavoriteState.UNLOADED, volume = volume)

    fun visibleApps(apps: List<TvApp>, p: Preferences) =
        if (p.hiddenApps.isEmpty()) apps else apps.filterNot { it.id in p.hiddenApps }

    fun visibleChannels(channels: List<AppChannel>, p: Preferences): List<AppChannel> {
        if (p.hidden.isEmpty()) return channels
        val hidden = p.hidden.values.filter { it.kind == FavoriteKind.CARD }.groupBy { it.source }
        if (hidden.isEmpty()) return channels
        return channels.map { feed ->
            val ids = hidden[sourceId(feed.key)]?.mapTo(hashSetOf()) { it.target } ?: return@map feed
            val cards = feed.cards.filterNot { cardTarget(it) in ids }
            if (cards.size == feed.cards.size) feed else feed.copy(cards = cards)
        }
    }

    fun visible(
        volumes: List<Volume>, p: Preferences, keep: Pair<String, Set<String>>? = null,
    ): List<Volume> {
        if (p.hidden.isEmpty()) return volumes
        val hidden = p.hidden.values.filter { it.kind != FavoriteKind.CARD }.groupBy { it.source }
        if (hidden.isEmpty()) return volumes
        return volumes.map { volume ->
            val links = hidden[sourceId(volume.id)] ?: return@map volume
            val targets = VolumeTargets(volume, links)
            if (targets.links.isEmpty()) return@map volume
            val retained = keep?.takeIf { it.first == volume.id }?.second.orEmpty()
            fun filter(entries: List<Entry>): List<Entry> {
                var changed: ArrayList<Entry>? = null
                for ((i, item) in entries.withIndex()) {
                    val key = targets.key(item)
                    val next = when {
                        item.id !in retained && targets.match(item, key) != null -> null
                        item.children.isEmpty() || !targets.descend(key) -> item
                        else -> {
                            val children = filter(item.children)
                            when {
                                children === item.children -> item
                                children.isEmpty() && item.id !in retained -> null
                                else -> item.copy(children = children)
                            }
                        }
                    }
                    if (changed == null && next !== item) {
                        changed = ArrayList<Entry>(entries.size).apply { addAll(entries.subList(0, i)) }
                    }
                    if (next != null) changed?.add(next)
                }
                return changed ?: entries
            }
            val items = filter(volume.entries)
            if (items === volume.entries) volume else volume.copy(
                entries = items, status = if (items.isEmpty()) VolumeStatus.EMPTY else volume.status,
            )
        }
    }
}
