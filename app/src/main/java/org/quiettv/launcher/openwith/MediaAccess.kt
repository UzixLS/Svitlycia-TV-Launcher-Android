package org.quiettv.launcher.openwith

import java.io.Closeable
import java.io.IOException
import java.net.URI
import java.security.SecureRandom
import java.text.Normalizer
import java.util.Base64
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.smb.checkRelative

/** The source address, parent folders and sidecars stay in this process. */
internal class SharedMedia private constructor(
    val address: String,
    val network: Boolean,
    val size: Long,
    val mime: String,
    val uriName: String,
    leaf: String,
) {
    // Display text is only requested after authorization. Never include it in the URI or discovery intent.
    val displayName by lazy { safeFileLabel(leaf, uriName) }

    fun newUri(packageName: String): String {
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
        return "content://$packageName.openmedia/$token/$uriName"
    }

    companion object {
        private val random by lazy { SecureRandom() }
        private val mediaStore = Regex(
            "content://media/([a-zA-Z0-9_-]{1,80})/(video/media|images/media|audio/media|file)/([0-9]{1,19})"
        )
        private val profile = Regex("[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

        private fun formats(vararg types: Pair<String, String>) = buildMap {
            for ((type, extensions) in types) for (ext in extensions.split(' ')) put(ext, type)
        }

        // Keep only known extensions in a public name. Never infer the name from a path supplied by a caller.
        private val video = formats(
            "video/mp4" to "mp4 m4v f4v", "video/x-matroska" to "mkv", "video/x-msvideo" to "avi divx",
            "video/quicktime" to "mov", "video/webm" to "webm", "video/3gpp" to "3gp 3gpp",
            "video/3gpp2" to "3g2 3gpp2", "video/mp2t" to "ts mts m2ts", "video/mpeg" to "mpg mpeg m2v vob",
            "video/x-flv" to "flv", "video/ogg" to "ogv ogm ogg", "video/x-ms-asf" to "asf",
            "video/x-ms-wmv" to "wmv", "video/avc" to "h264 264", "video/hevc" to "hevc h265 265",
        )
        private val audio = formats(
            "audio/mpeg" to "mp3 mp2 mp1", "audio/mp4" to "m4a m4b mp4", "audio/aac" to "aac adts",
            "audio/wav" to "wav wave", "audio/flac" to "flac", "audio/ogg" to "ogg oga opus ogm",
            "audio/x-ms-wma" to "wma", "audio/ac3" to "ac3", "audio/eac3" to "eac3 ec3",
            "audio/vnd.dts" to "dts", "audio/vnd.dts.hd" to "dtshd", "audio/x-matroska" to "mka",
            "audio/true-hd" to "truehd thd", "audio/amr" to "amr", "audio/x-aiff" to "aiff aif",
            "audio/webm" to "webm", "audio/3gpp" to "3gp 3ga", "audio/amr-wb" to "awb",
        )
        private val image = formats(
            "image/jpeg" to "jpeg jpg jfif jpe", "image/png" to "png", "image/webp" to "webp",
            "image/heic" to "heic", "image/heif" to "heif", "image/avif" to "avif", "image/bmp" to "bmp",
            "image/gif" to "gif", "image/tiff" to "tif tiff", "image/x-adobe-dng" to "dng",
        )

        fun from(entry: Entry): SharedMedia? {
            if (entry.live != null || entry.status != VolumeStatus.READY) return null
            return parse(entry.kind, entry.id, entry.uri?.toString() ?: return null, entry.size)
        }

        internal fun parse(kind: Kind, id: String, address: String, size: Long): SharedMedia? {
            if (size < 0 || id.isBlank()) return null
            val types = when (kind) {
                Kind.VIDEO -> video
                Kind.PHOTO -> image
                Kind.AUDIO -> audio
                else -> return null
            }
            val leaf = id.substringAfterLast('/')
            val extension = leaf.substringAfterLast('.', "").lowercase()
            val network = address.startsWith("smbqt://")
            if (network) {
                val uri = try { URI(address) } catch (_: Exception) { return null }
                val authority = uri.rawAuthority ?: return null
                val path = uri.path ?: return null
                if (!profile.matches(authority) || uri.rawQuery != null || uri.rawFragment != null ||
                    uri.rawPath.orEmpty().contains("%2F", ignoreCase = true) || !path.startsWith('/') ||
                    id != "smb:" + authority + path || extension !in types
                ) return null
                try { checkRelative(path.substring(1)) } catch (_: IOException) { return null }
            } else {
                val (_, volume, collection, row) = mediaStore.matchEntire(address)?.groupValues ?: return null
                if (volume.equals("internal", true) || volume.equals("external_primary", true) ||
                    (row.toLongOrNull() ?: 0L) <= 0L
                ) return null
                val matches = when (collection) {
                    "video/media" -> kind == Kind.VIDEO
                    "audio/media" -> kind == Kind.AUDIO
                    "images/media" -> kind == Kind.PHOTO
                    "file" -> kind == Kind.VIDEO && extension == "ogm"
                    else -> false
                }
                if (!matches) return null
            }
            // MediaStore can classify a genuine media file that has no recognized extension.
            val mime = types[extension] ?: when (kind) {
                Kind.VIDEO -> "video/*"
                Kind.PHOTO -> "image/*"
                else -> "audio/*"
            }
            return SharedMedia(address, network, size, mime, if (extension in types) "media.$extension" else "media", leaf)
        }
    }
}

private val sensitive = Regex(
    """[/:\\@?=%&;|<>"]|#(?!\d+\b)|[\p{Cc}\p{Cf}]|[\p{L}\d-]+\.[\p{L}]{2,}(?![\p{L}\d])|""" +
        """(?:^|[^\p{L}\d])(?:login|user(?:name)?|pass(?:word|wd)?|pwd|auth|bearer|token|key|secret|sig(?:nature)?|""" +
        """пароль|логин|токен|логін|ключ)(?:$|[^\p{L}\d])|[a-f0-9]{20,}|[a-z0-9_-]{24,}""",
    RegexOption.IGNORE_CASE,
)

/** Work only from the last component that the catalog recorded. Never use a URI, an alias or a free-form title. */
private fun safeFileLabel(leaf: String, fallback: String): String {
    val suffix = fallback.removePrefix("media")
    if (suffix.isEmpty() || leaf.length > 512) return fallback
    var stem = leaf.dropLast(suffix.length).trim()
    while (stem.endsWith(suffix, ignoreCase = true)) stem = stem.dropLast(suffix.length).trimEnd()
    if (stem.startsWith('.') || stem.endsWith('.') || stem.none { it.isLetterOrDigit() }) return fallback
    val normalized = Normalizer.normalize(stem, Normalizer.Form.NFKC)
    if (sensitive.containsMatchIn(normalized) || Favorites.safeTitle(normalized).isEmpty()) return fallback
    val clean = Favorites.safeTitle(stem).ifEmpty { return fallback }
    // Preserve the episode suffix and avoid splitting a surrogate pair or exceeding a typical filename limit.
    val limit = if (clean.toByteArray().size > 228) 75 else 118
    if (clean.length <= limit) return clean + suffix
    val start = clean.take(limit - 29).dropLastWhile { it.isHighSurrogate() }
    val end = clean.takeLast(28).dropWhile { it.isLowSurrogate() }
    return start + "…" + end + suffix
}

/** A read can be shorter than the kernel request, e.g. at the edge of the SMB read-ahead window. */
internal class MediaInput(
    val size: Long,
    private val handle: Closeable,
    private val readAt: (Long, ByteArray, Int, Int) -> Int,
) : Closeable by handle {
    fun read(position: Long, length: Int, bytes: ByteArray, active: () -> Boolean): Int {
        if (position < 0 || length !in 0..bytes.size || !active()) throw IOException()
        if (position >= size) return 0
        val required = minOf(length.toLong(), size - position).toInt()
        var count = 0
        while (count < required) {
            val n = readAt(position + count, bytes, count, required - count)
            if (n !in 1..required - count || !active()) throw IOException()
            count += n
        }
        return count
    }
}

/** Both the framework grant and the in-memory binding must match. A path is never decoded into a target. */
internal class MediaAccess(
    val uri: String,
    val media: SharedMedia,
    private val recipient: String,
    private val uid: Int,
    private val expires: Long,
    private val closeInput: (MediaInput) -> Unit,
) {
    private val open = mutableSetOf<Slot>()
    @Volatile private var revoked = false

    fun permits(address: String, caller: Int, packageName: String?, readGranted: Boolean, now: Long) =
        readGranted && address == uri && uid == caller && packageName == recipient && valid(now)

    private fun valid(now: Long) = !revoked && now < expires

    @Synchronized fun reserve(mode: String, now: Long): Slot? =
        if (mode == "r" && valid(now) && open.size < 4) Slot().also { open.add(it) } else null

    fun revoke() {
        val slots = synchronized(this) {
            revoked = true
            open.toList()
        }
        slots.forEach(Slot::close)
    }

    /** Access is serialized by the proxy's handler, except cancellation which can occur at any time. */
    inner class Slot internal constructor() : Closeable {
        @Volatile private var released = false
        @Volatile private var input: MediaInput? = null

        fun active(now: Long) = !released && valid(now)

        fun reader(now: () -> Long, connect: () -> MediaInput): MediaInput {
            if (!active(now())) throw IOException()
            input?.let { return it }
            val source = connect() // Never hold the access lock while opening a file or a network socket.
            synchronized(this@MediaAccess) {
                if (active(now()) && input == null && source.size > 0 &&
                    (media.size == 0L || media.size == source.size)
                ) {
                    input = source
                    return source
                }
            }
            closeInput(source)
            throw IOException()
        }

        override fun close() {
            val source = synchronized(this@MediaAccess) {
                released = true
                open.remove(this)
                input.also { input = null }
            }
            if (source != null) closeInput(source)
        }
    }
}
