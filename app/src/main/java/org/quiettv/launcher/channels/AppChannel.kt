package org.quiettv.launcher.channels

import java.net.URLEncoder
import org.quiettv.launcher.data.compareNames

data class AppChannel(val key: String, val title: String, val cards: List<ChannelCard>) {
    override fun toString() = "AppChannel(cards=" + cards.size + ")"
}

data class ChannelCard(
    val key: String,
    val title: String,
    internal val sourcePackage: String = "",
    internal val dataUri: String = "",
    internal val activityName: String = "",
    internal val thumbnailUri: String = "",
    internal val posterArtUri: String = "",
) {
    val imageKey: String = ChannelArtwork.cacheKey(sourcePackage, thumbnailUri, posterArtUri)

    override fun toString() = "ChannelCard"
}

/** Collect channels before programs. Never join on a display name, app label or package alone. */
internal class ChannelRows(private val label: (String) -> String?) {
    private class Row(val owner: String, val title: String, val provider: String?) {
        val cards = mutableListOf<Program>()
    }

    private class Program(
        val id: Long, val weight: Long, val title: String, val link: ChannelLink,
        val thumbnail: String, val poster: String,
    )
    private val rows = linkedMapOf<Long, Row>()
    private val seen = hashSetOf<Long>()
    private val labels = mutableMapOf<String, String>()
    private val providerCounts = mutableMapOf<String, Int>()

    fun channel(id: Long, owner: String, type: String, name: String, internalId: String?) {
        if (type != "TYPE_PREVIEW" || id <= 0L || !validPackage(owner) || id in rows) return
        val app = labels.getOrPut(owner) { clean(label(owner).orEmpty()).ifBlank { owner } }
        val display = clean(name)
        val title = if (display.isBlank() || display == app) app else app + " · " + display
        val provider = internalId?.takeIf { it.isNotBlank() && it.length <= 512 }?.let {
            "channel:" + owner + ":provider:" + URLEncoder.encode(it, "UTF-8")
        }
        if (provider != null) providerCounts[provider] = (providerCounts[provider] ?: 0) + 1
        rows[id] = Row(owner, title, provider)
    }

    fun program(
        id: Long, channelId: Long, owner: String, title: String, raw: String, weight: Long,
        thumbnail: String? = null, poster: String? = null,
    ) {
        val row = rows[channelId] ?: return
        if (owner != row.owner || id <= 0L || id in seen) return
        val text = clean(title)
        if (text.isEmpty()) return
        val link = ChannelLink.parse(owner, raw) ?: return
        seen.add(id)
        row.cards.add(Program(id, weight, text, link, ChannelArtwork.validated(owner, thumbnail),
            ChannelArtwork.validated(owner, poster)))
    }

    fun result(): List<AppChannel> = rows.map { (id, row) ->
        val key = row.provider?.takeIf { providerCounts[it] == 1 } ?: "channel:" + row.owner + ":row:" + id
        val cards = row.cards.sortedWith(compareByDescending<Program> { it.weight }.thenBy { it.id }).map {
            ChannelCard(
                key + ":card:" + it.id, it.title, row.owner, it.link.data, it.link.activity, it.thumbnail, it.poster,
            )
        }
        AppChannel(key, row.title, cards)
    }.sortedWith { a, b -> compareNames(a.title, b.title).takeIf { it != 0 } ?: a.key.compareTo(b.key) }

    private fun clean(value: String): String = value.take(512).map {
        if (it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069') ' ' else it
    }.joinToString("").trim()
}
