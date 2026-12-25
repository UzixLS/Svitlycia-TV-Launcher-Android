package org.quiettv.launcher.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.storage.StorageManager
import android.provider.BaseColumns
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal data class PictureFolder(
    val volume: String,
    val path: String?,
    val device: String,
    val directory: String,
    val count: Int,
) {
    // The same folder name can exist independently on multiple disks.
    val id: String = volume + ":" + (path?.let { "/$it" } ?: "-")
}

/** Pre-Q exposes a complete file path. On Q+ this is already the relative parent path. */
internal fun picturePath(raw: String?, modern: Boolean): String? =
    if (modern) raw else raw?.substringBeforeLast('/', "")

internal data class Picture(val id: Long, val name: String) {
    fun uri(folder: PictureFolder): Uri =
        ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(folder.volume), id)
}

internal fun imagePermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 ->
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_IMAGES)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

/** Independently indexes pictures. The movie list's filters and hidden drives do not apply here. */
internal class PictureCatalog(private val context: Context) {
    private val storage = context.getSystemService(StorageManager::class.java)
    private val modern = Build.VERSION.SDK_INT >= 29

    fun canReadImages() = imagePermissions().any {
        context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED
    }

    /** Fetch paths only. No bitmaps or per-file labels are loaded for unvisited folders. */
    @Suppress("DEPRECATION")
    suspend fun folders(): List<PictureFolder> = query { signal ->
        val volumes = if (Build.VERSION.SDK_INT >= 29) {
            MediaStore.getExternalVolumeNames(context).sorted()
        } else listOf("external")
        val labels = storage?.storageVolumes.orEmpty().associate { volume ->
            val key = when {
                Build.VERSION.SDK_INT >= 30 -> volume.mediaStoreVolumeName
                volume.isPrimary -> "external_primary"
                else -> volume.uuid?.lowercase(Locale.ROOT)
            }
            key to volume.getDescription(context)
        }
        val result = mutableListOf<PictureFolder>()
        var failed: RuntimeException? = null
        for (volume in volumes) {
            signal.throwIfCanceled()
            val counts = mutableMapOf<String?, Int>()
            try {
                val pathColumn = if (modern) MediaColumns.RELATIVE_PATH else MediaColumns.DATA
                rows(volume, arrayOf(pathColumn), null, null, signal) { cursor ->
                    val raw = cursor.getString(0)
                    val path = picturePath(raw, modern)
                    counts[path] = (counts[path] ?: 0) + 1
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: RuntimeException) {
                // A drive can disappear while another remains usable.
                signal.throwIfCanceled()
                failed = error
                continue
            }
            for ((path, count) in counts) {
                val device = if (modern) labels[volume] else {
                    path?.takeIf { it.startsWith('/') }?.let { storage?.getStorageVolume(File(it))?.getDescription(context) }
                }
                val directory = if (modern) path.orEmpty().trim('/') else path.orEmpty().substringAfterLast('/')
                result.add(PictureFolder(volume, path, device ?: volume, directory, count))
            }
        }
        if (result.isEmpty()) failed?.let { throw it }
        result.sortedWith { a, b ->
            compareNames(a.device, b.device).takeIf { it != 0 } ?: compareNames(a.directory, b.directory)
        }
    }

    @Suppress("DEPRECATION")
    suspend fun pictures(folder: PictureFolder): List<Picture> = query { signal ->
        val result = ArrayList<Picture>(folder.count)
        val columns = arrayOf(
            BaseColumns._ID, MediaColumns.DISPLAY_NAME,
            if (modern) MediaColumns.RELATIVE_PATH else MediaColumns.DATA,
        )
        val selection = when {
            !modern -> null
            folder.path == null -> MediaColumns.RELATIVE_PATH + " IS NULL"
            else -> MediaColumns.RELATIVE_PATH + " = ?"
        }
        val args = if (modern && folder.path != null) arrayOf(folder.path) else null
        rows(folder.volume, columns, selection, args, signal) { cursor ->
            val raw = cursor.getString(2)
            val path = picturePath(raw, modern)
            if (path == folder.path) {
                val id = cursor.getLong(0)
                val name = cursor.getString(1)?.takeIf(String::isNotBlank) ?: id.toString()
                result.add(Picture(id, name))
            }
        }
        result.sortWith { a, b -> compareNames(a.name, b.name).takeIf { it != 0 } ?: a.id.compareTo(b.id) }
        result
    }

    private fun rows(
        volume: String, columns: Array<String>, where: String?, args: Array<String>?,
        signal: CancellationSignal, consume: (Cursor) -> Unit,
    ) {
        val uri = MediaStore.Images.Media.getContentUri(volume)
        val cursor = context.contentResolver.query(uri, columns, where, args, null, signal)
            ?: error("No image cursor")
        cursor.use {
            while (it.moveToNext()) {
                signal.throwIfCanceled()
                consume(it)
            }
        }
    }

    private suspend fun <T> query(action: (CancellationSignal) -> T): T = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                continuation.resume(action(signal))
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            }
        }
    }
}
