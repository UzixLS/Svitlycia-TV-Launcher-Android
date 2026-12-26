package org.quiettv.launcher.backup

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.annotation.RequiresApi
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.*

internal class BackupFile(val title: String, val uri: Uri)

/** Storage names stay the same across UI languages. Earlier exports remain in place. */
internal object BackupNames {
    private const val CURRENT = "Svitlycia"
    private const val LEGACY = "QuietTV"
    private val format = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.ROOT)

    fun title(now: LocalDateTime = LocalDateTime.now(), id: UUID = UUID.randomUUID()): String =
        CURRENT + "-" + now.format(format) + "-" + id.toString().take(8) + ".zip"

    fun folder(downloads: String) = "$downloads/$CURRENT/"
    fun legacyFolder(downloads: String) = "$downloads/$LEGACY/"

    fun isBackup(label: String): Boolean =
        (label.startsWith("$CURRENT-") || label.startsWith("$LEGACY-")) &&
            label.endsWith(".zip", ignoreCase = true) && label.none { it.isISOControl() || it == '/' || it == '\\' }
}

/** No filesystem paths enter the archive. A user-selected URI is used once.
 * Incoming names are display labels only and are never interpreted as filenames. */
internal class BackupDocuments(private val app: Context) {
    private val resolver = app.contentResolver

    fun picker(export: Boolean): Intent? {
        val intent = Intent(if (export) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = if (export) MIME else "*/*"
        if (export) intent.putExtra(Intent.EXTRA_TITLE, BackupNames.title())
        // No persistable URI permission, broad external storage or network share access.
        if (intent.resolveActivity(app.packageManager) != null) return intent
        if (export) return null
        // Some TV file managers implement only the older, read-only picker.
        intent.action = Intent.ACTION_GET_CONTENT
        return intent.takeIf { it.resolveActivity(app.packageManager) != null }
    }

    suspend fun read(uri: Uri): ByteArray = withContext(Dispatchers.IO) {
        require(uri.scheme == "content" && !uri.authority.isNullOrEmpty())
        val limit = BackupCodec.MAX_BYTES
        val input = resolver.openInputStream(uri) ?: throw IOException()
        input.use {
            val stream = ByteArrayOutputStream()
            val block = ByteArray(32768)
            while (true) {
                currentCoroutineContext().ensureActive()
                val count = it.read(block)
                if (count < 0) break
                if (count == 0) throw IOException()
                if (count > limit - stream.size()) throw BackupException(BackupError.TOO_LARGE)
                stream.write(block, 0, count)
            }
            stream.toByteArray()
        }
    }

    suspend fun write(destination: Uri?, bytes: ByteArray): String = withContext(Dispatchers.IO) {
        require(bytes.size in 1..BackupCodec.MAX_BYTES)
        if (destination == null) {
            if (Build.VERSION.SDK_INT < 29) throw IOException()
            download(bytes)
        } else {
            require(destination.scheme == "content" && !destination.authority.isNullOrEmpty())
            writeNew(destination, bytes)
            name(destination).orEmpty()
        }
    }

    // ACTION_CREATE_DOCUMENT creates a fresh document. Check again before the first
    // write. A truncating open, nonempty file or an unmeasurable pipe is unsuitable.
    private fun writeNew(uri: Uri, bytes: ByteArray) {
        val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException()
        descriptor.use {
            if (it.statSize != 0L) throw IOException("A new empty document is required")
            ParcelFileDescriptor.AutoCloseOutputStream(it).use { output ->
                output.write(bytes)
                output.flush()
                output.fd.sync()
                if (it.statSize != bytes.size.toLong()) throw IOException("Incomplete backup")
            }
        }
    }

    private fun name(uri: Uri): String? = try {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0)?.filterNot(Char::isISOControl)?.take(160) else null
        }
    } catch (_: RuntimeException) { null }

    @RequiresApi(29)
    private fun download(bytes: ByteArray): String {
        val label = BackupNames.title()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, label)
            put(MediaStore.MediaColumns.MIME_TYPE, MIME)
            put(MediaStore.MediaColumns.RELATIVE_PATH, FOLDER)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException()
        try {
            writeNew(uri, bytes)
            val publish = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            if (resolver.update(uri, publish, null, null) != 1) throw IOException()
        } catch (failure: Throwable) {
            // Only our unpublished insertion can be removed here. A SAF target never is.
            try { resolver.delete(uri, null, null) } catch (_: RuntimeException) { }
            throw failure
        }
        return FOLDER + (name(uri) ?: label)
    }

    suspend fun files(): List<BackupFile> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT < 29) return@withContext emptyList()
        val result = mutableListOf<BackupFile>()
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val fields = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME)
        val conditions = MediaStore.MediaColumns.RELATIVE_PATH + " IN (?, ?) AND " +
            MediaStore.MediaColumns.OWNER_PACKAGE_NAME + "=? AND " + MediaStore.MediaColumns.IS_PENDING + "=0"
        resolver.query(collection, fields, conditions, arrayOf(FOLDER, LEGACY_FOLDER, app.packageName),
            MediaStore.MediaColumns.DATE_ADDED + " DESC")?.use { cursor ->
            while (cursor.moveToNext() && result.size < 512) {
                val label = cursor.getString(1) ?: continue
                if (!BackupNames.isBackup(label)) continue
                result += BackupFile(label, ContentUris.withAppendedId(collection, cursor.getLong(0)))
            }
        }
        result.toList()
    }

    private companion object {
        const val MIME = "application/zip"
        val FOLDER = BackupNames.folder(Environment.DIRECTORY_DOWNLOADS)
        val LEGACY_FOLDER = BackupNames.legacyFolder(Environment.DIRECTORY_DOWNLOADS)
    }
}
