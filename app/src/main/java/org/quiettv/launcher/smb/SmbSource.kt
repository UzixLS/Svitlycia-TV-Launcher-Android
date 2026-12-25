package org.quiettv.launcher.smb

import android.net.Uri
import com.hierynomus.msfscc.FileAttributes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.quiettv.launcher.data.Companions
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.data.compareNames

/** A request lists exactly one folder. Only opening a child can trigger another request. */
internal object SmbSource {
    suspend fun list(
        location: SmbLocation, id: String, path: String = "", showOther: Boolean = false,
    ): List<Entry> = runInterruptible(Dispatchers.IO) {
        val catalog = SmbCatalog(id, path, showOther)
        SmbTransport.visit(location, path) { row ->
            val attributes = row.fileAttributes
            if (attributes and ignored == 0L) {
                catalog.add(
                    row.fileName, attributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L,
                    row.endOfFile, row.lastWriteTime.toEpochMillis(),
                )
            }
        }
        catalog.entries()
    }

    private val ignored = FileAttributes.FILE_ATTRIBUTE_REPARSE_POINT.value or
        FileAttributes.FILE_ATTRIBUTE_HIDDEN.value or FileAttributes.FILE_ATTRIBUTE_SYSTEM.value
}

/** Entry IDs are unique across configured shares. Only the opaque ID and display path go into URIs. */
internal class SmbCatalog(
    private val id: String,
    path: String,
    private val showOther: Boolean,
    private val uri: (String) -> Uri? = { relative ->
        Uri.Builder().scheme("smbqt").authority(id).path("/" + relative).build()
    },
) {
    private val prefix = if (path.isEmpty()) "" else path + "/"
    private val items = linkedMapOf<String, Entry>()
    private val captions = mutableListOf<Entry>()

    init {
        if (!uuid.matches(id)) invalid()
        checkRelative(path)
    }

    fun add(name: String, directory: Boolean, size: Long, modified: Long) {
        if (!validName(name) || name.startsWith('.') || prefix.length + name.length > 32_000) return
        val relative = prefix + name
        val key = "smb:" + id + "/" + relative
        if (directory) {
            items[key] = Entry(key, name, Kind.FOLDER, status = VolumeStatus.SCANNING)
            return
        }
        val kind = when (name.substringAfterLast('.', "").lowercase()) {
            in video -> Kind.VIDEO
            in photo -> Kind.PHOTO
            in audio -> Kind.AUDIO
            else -> Kind.OTHER
        }
        val caption = kind == Kind.OTHER && Companions.isText(name) && size in 1..16_777_216L
        if (kind == Kind.OTHER && !caption && !showOther) return
        val title = if (kind == Kind.OTHER) name else name.substringBeforeLast('.').ifBlank { name }
        val item = Entry(
            key, title, kind, uri(relative),
            modified = modified.coerceAtLeast(0L), size = size.coerceAtLeast(0L),
        )
        if (caption) captions.add(item.copy(title = name.substringBeforeLast('.')))
        if (kind != Kind.OTHER || showOther) items[key] = item
    }

    fun entries(): List<Entry> {
        val attached = Companions.attach(items.values, captions)
        return items.values.map { attached[it.id] ?: it }.sortedWith { a, b ->
            val type = a.kind.compareTo(b.kind)
            if (type != 0) type else compareNames(a.title, b.title).takeIf { it != 0 } ?: a.id.compareTo(b.id)
        }
    }

    private companion object {
        val uuid = Regex("(?i)[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")
        val video = setOf(
            "avi", "divx", "mkv", "mp4", "mov", "m4v", "webm", "3gp", "3g2", "ts", "m2ts", "mts",
            "m2v", "mpg", "mpeg", "vob", "flv", "f4v", "ogv", "ogm", "asf", "wmv",
        )
        val photo = setOf(
            "jpg", "jpeg", "jpe", "jfif", "png", "webp", "heic", "heif", "avif", "bmp", "gif",
        )
        val audio = setOf(
            "mp3", "mp2", "m4a", "m4b", "aac", "wav", "flac", "ogg", "oga", "opus", "wma",
            "ac3", "eac3", "ec3", "dts", "dtshd", "mka", "truehd", "thd", "amr", "aiff",
        )
    }
}
