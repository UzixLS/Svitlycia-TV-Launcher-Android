package org.quiettv.launcher.recent

import android.content.Context
import androidx.core.content.edit
import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.StringReader
import java.io.StringWriter
import org.quiettv.launcher.backup.ProfileSlots
import org.quiettv.launcher.favorites.FavoriteKind
import org.quiettv.launcher.favorites.FavoriteLink
import org.quiettv.launcher.favorites.MAX_ROUTE
import org.quiettv.launcher.favorites.valid

internal const val MAX_RECENT = 40
private const val KEY = "links"
private const val MAX_CHARS = 192 * 1024

private fun Context.recent(slot: String) = getSharedPreferences("recent" + slot, Context.MODE_PRIVATE)

/** The inactive profile is cleared before a restore and the previous profile after a successful switch. */
@android.annotation.SuppressLint("UseKtx")
internal fun discardRecent(app: Context, slot: String) {
    require(slot == ProfileSlots.inactive(app))
    check(app.recent(slot).edit().clear().commit())
}

internal fun FavoriteLink.canRecord() = kind != FavoriteKind.OTHER && valid()

/**
 * Private per-profile shortcuts only. Never persist an Entry, channel intent, URI, playback position,
 * or a raw parent path. Resolve the current slot for every operation, including after profile import.
 */
internal class RecentHistory internal constructor(
    private val read: () -> String?,
    private val write: (String?) -> Unit,
) {
    constructor(context: Context) : this(
        { context.recent(ProfileSlots.active(context)).getString(KEY, null) },
        { encoded -> context.recent(ProfileSlots.active(context)).edit { putString(KEY, encoded) } },
    )

    private var cached: String? = null
    private var current = emptyList<FavoriteLink>()

    fun links(): List<FavoriteLink> = synchronized(ProfileSlots) {
        val raw = read()
        if (cached != raw) {
            current = if (raw == null) emptyList() else decode(raw)
            cached = raw
        }
        current
    }

    fun record(link: FavoriteLink) {
        if (!link.canRecord()) return
        synchronized(ProfileSlots) {
            val old = links()
            if (old.firstOrNull() == link) return
            save(listOf(link) + old.filterNot { it.id == link.id }.take(MAX_RECENT - 1))
        }
    }

    fun remove(id: String) {
        synchronized(ProfileSlots) {
            val old = links()
            if (old.any { it.id == id }) save(old.filterNot { it.id == id })
        }
    }

    fun clear() {
        synchronized(ProfileSlots) { save(emptyList()) }
    }

    private fun save(items: List<FavoriteLink>) {
        val encoded = if (items.isEmpty()) null else encode(items)
        write(encoded)
        current = items
        cached = encoded
    }

    private fun encode(items: List<FavoriteLink>): String {
        val out = StringWriter()
        JsonWriter(out).use { writer ->
            writer.beginArray()
            for (link in items) {
                writer.beginArray()
                writer.value(link.kind.name).value(link.title).value(link.sourceTitle)
                writer.value(link.source).value(link.sourceToken).value(link.target)
                for (folder in link.route) writer.value(folder)
                writer.endArray()
            }
            writer.endArray()
        }
        return out.toString()
    }

    private fun decode(raw: String): List<FavoriteLink> {
        if (raw.length > MAX_CHARS) return emptyList()
        return try {
            JsonReader(StringReader(raw)).use { reader ->
                reader.strictness = Strictness.STRICT
                fun text(): String {
                    require(reader.peek() == JsonToken.STRING)
                    return reader.nextString()
                }
                val unique = linkedMapOf<String, FavoriteLink>()
                reader.beginArray()
                var count = 0
                while (reader.hasNext()) {
                    require(++count <= MAX_RECENT)
                    reader.beginArray()
                    val kind = FavoriteKind.valueOf(text())
                    val item = FavoriteLink(kind, text(), text(), text(), text(), text(), buildList {
                        while (reader.hasNext()) {
                            require(size < MAX_ROUTE)
                            add(text())
                        }
                    })
                    reader.endArray()
                    if (item.canRecord() && item.id !in unique) unique[item.id] = item
                }
                reader.endArray()
                require(reader.peek() == JsonToken.END_DOCUMENT)
                unique.values.toList()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}
