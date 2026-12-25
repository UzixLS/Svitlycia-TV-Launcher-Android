package org.quiettv.launcher.data

import android.content.ContentResolver
import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.BaseColumns
import android.provider.MediaStore
import android.provider.MediaStore.Files.FileColumns
import android.provider.MediaStore.MediaColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/** The legacy external collection combines all disks, including internal shared storage. */
internal fun legacyDirectory(path: String, root: String): String? {
    if (root.isBlank() || !path.startsWith("$root/", ignoreCase = true)) return null
    return path.substring(root.length + 1).substringBeforeLast('/', "")
}

/** Keep classified media on the fast path. Files-only rows must be readable regular
 * files before they may appear as videos or be attached as sidecar captions. */
internal inline fun indexedMediaKind(type: Int, name: String, showOther: Boolean, readable: () -> Boolean): Kind? =
    when (type) {
        FileColumns.MEDIA_TYPE_VIDEO -> Kind.VIDEO
        FileColumns.MEDIA_TYPE_IMAGE -> Kind.PHOTO
        FileColumns.MEDIA_TYPE_AUDIO -> Kind.AUDIO
        else -> {
            val movie = type == FileColumns.MEDIA_TYPE_NONE && name.endsWith(".ogm", ignoreCase = true)
            when {
                !movie && !showOther && !Companions.isText(name) -> null
                !readable() -> null
                movie -> Kind.VIDEO
                else -> Kind.OTHER
            }
        }
    }

internal class MediaIndex(private val resolver: ContentResolver) {
    // All queries run on UsbSource's IO dispatcher, with cancellation wired to the provider.
    suspend fun read(disk: MountedDisk, showOther: Boolean): CatalogTree =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                continuation.resume(query(disk, showOther, signal))
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            }
        }

    @Suppress("DEPRECATION")
    private fun query(disk: MountedDisk, showOther: Boolean, signal: CancellationSignal): CatalogTree {
        val volume = requireNotNull(disk.indexName)
        val modern = Build.VERSION.SDK_INT >= 29
        if (!modern) requireNotNull(disk.legacyRoot)
        val collection = MediaStore.Files.getContentUri(volume)
        val video = MediaStore.Video.Media.getContentUri(volume)
        val audio = MediaStore.Audio.Media.getContentUri(volume)
        val photo = MediaStore.Images.Media.getContentUri(volume)
        val columns = arrayOf(
            BaseColumns._ID,
            FileColumns.MEDIA_TYPE,
            MediaColumns.DISPLAY_NAME,
            if (modern) MediaColumns.RELATIVE_PATH else MediaColumns.DATA,
            MediaColumns.DATE_MODIFIED,
            MediaColumns.SIZE,
            MediaStore.Video.VideoColumns.DURATION,
        )
        val types = listOf(FileColumns.MEDIA_TYPE_VIDEO, FileColumns.MEDIA_TYPE_IMAGE, FileColumns.MEDIA_TYPE_AUDIO)
        val extraTypes = listOf("%.srt", "%.ass", "%.ssa", "%.vtt", "%.ogm")
        val selection = if (showOther) null else {
            FileColumns.MEDIA_TYPE + " IN (" + types.joinToString() + ") OR " +
                extraTypes.joinToString(" OR ") { MediaColumns.DISPLAY_NAME + " LIKE ?" }
        }
        val tree = CatalogTree()
        val rows = resolver.query(collection, columns, selection, if (showOther) null else extraTypes.toTypedArray(), null, signal)
            ?: error("No media cursor")
        rows.use { cursor ->
            while (cursor.moveToNext()) {
                signal.throwIfCanceled()
                val name = cursor.getString(2) ?: continue
                val directory = if (modern) {
                    cursor.getString(3).orEmpty()
                } else {
                    val file = cursor.getString(3) ?: continue
                    legacyDirectory(file, requireNotNull(disk.legacyRoot)) ?: continue
                }
                val type = cursor.getInt(1)
                // Some MediaProviders index OGM only in Files. Keep the provider's original URI.
                val base = when (type) {
                    FileColumns.MEDIA_TYPE_VIDEO -> video
                    FileColumns.MEDIA_TYPE_AUDIO -> audio
                    FileColumns.MEDIA_TYPE_IMAGE -> photo
                    else -> collection
                }
                val uri = ContentUris.withAppendedId(base, cursor.getLong(0))
                val kind = indexedMediaKind(type, name, showOther) { readableFile(uri, signal) } ?: continue
                if (kind == Kind.OTHER) {
                    if (Companions.isText(name)) tree.caption(directory, name, uri, cursor.getLong(5))
                    if (!showOther) continue
                }
                tree.add(
                    directory, name, kind, uri,
                    durationMs = cursor.getLong(6),
                    modified = cursor.getLong(4) * 1000L,
                    size = cursor.getLong(5),
                )
            }
        }
        signal.throwIfCanceled()
        return tree
    }

    /** Index rows for directories and inaccessible documents must not appear as files. */
    private fun readableFile(uri: Uri, signal: CancellationSignal): Boolean = try {
        resolver.openFileDescriptor(uri, "r", signal)?.use {
            OsConstants.S_ISREG(Os.fstat(it.fileDescriptor).st_mode)
        } == true
    } catch (_: IOException) {
        false
    } catch (_: ErrnoException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}
