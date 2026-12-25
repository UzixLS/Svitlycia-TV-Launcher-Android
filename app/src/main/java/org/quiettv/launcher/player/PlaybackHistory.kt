package org.quiettv.launcher.player

import android.content.Context
import androidx.core.content.edit
import org.quiettv.launcher.data.Entry

/** Private storage only. Never write sidecar files or history to the user's drive. */
internal class PlaybackHistory(
    private val read: (String) -> String?,
    private val write: (String, String?) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    companion object {
        fun local(context: Context): PlaybackHistory {
            val store = context.getSharedPreferences("player_positions", Context.MODE_PRIVATE)
            return PlaybackHistory(
                read = { key -> store.getString(key, null) },
                write = { key, value ->
                    store.edit {
                        if (value == null) remove(key) else putString(key, value)
                    }
                },
            )
        }
    }

    // IDs can repeat on different volumes. The URI includes the volume and provider.
    private fun key(entry: Entry) = entry.uri.toString() + "\n" + entry.id

    fun save(entry: Entry, position: Long, duration: Long) {
        if (!resumable(entry.kind, duration) || position !in 1 until duration) {
            clear(entry)
            return
        }
        val fields = listOf(position, now(), entry.size, entry.modified, duration)
        write(key(entry), fields.joinToString(":"))
    }

    /** Read-only menu query. Some providers know the exact duration only after opening. */
    fun hasPosition(entry: Entry): Boolean {
        val record = read(key(entry))?.let(::decode) ?: return false
        return record.canResume(entry.kind, now(), entry.size, entry.modified, record.duration)
    }

    fun restore(entry: Entry, duration: Long): Long {
        val saved = read(key(entry)) ?: return 0
        val record = decode(saved)
        if (record != null && record.canResume(entry.kind, now(), entry.size, entry.modified, duration)) {
            return record.position
        }
        clear(entry)
        return 0
    }

    private fun decode(saved: String): Bookmark? {
        val fields = saved.split(':', limit = 6)
        if (fields.size != 5) return null
        val values = fields.map { it.toLongOrNull() ?: return null }
        return Bookmark(values[0], values[1], values[2], values[3], values[4])
    }

    fun clear(entry: Entry) {
        write(key(entry), null)
    }
}
