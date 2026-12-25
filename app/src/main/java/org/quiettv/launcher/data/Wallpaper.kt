package org.quiettv.launcher.data

import android.content.Context
import org.quiettv.launcher.backup.ProfileSlots
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Store only a bounded copy. No persistent permission or original USB disk is required. */
class Wallpaper(context: Context, private val slot: String? = null) {
    private val app = context.applicationContext
    private val cache get() = AtomicFile(File(app.noBackupFilesDir, "wallpaper.png" + (slot ?: ProfileSlots.active(app))))

    internal suspend fun export(maxBytes: Int): ByteArray = withContext(Dispatchers.IO) {
        cacheLock.withLock {
            cache.openRead().use { file ->
                val length = file.channel.size()
                if (length !in 1..maxBytes.toLong()) throw IOException("Invalid image size")
                ByteArray(length.toInt()).also { java.io.DataInputStream(file).readFully(it) }
            }
        }
    }

    suspend fun set(uri: Uri): Boolean {
        val image = preview(uri) ?: return false
        return try {
            savePreview(image)
        } finally {
            image.recycle()
        }
    }

    /** Preview is in memory only. Neither browsing nor cancellation touches the saved copy. */
    internal suspend fun preview(uri: Uri): Bitmap? = access(null, decodeLock) {
        if (uri.scheme != "content" ||
            (uri.authority != MediaStore.AUTHORITY && !DocumentsContract.isDocumentUri(app, uri))
        ) return@access null

        val job = currentCoroutineContext()
        val image = if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(app.contentResolver, uri)
            ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                job.ensureActive()
                val (width, height) = wallpaperSize(info.size.width, info.size.height)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize(width, height)
            }
        } else {
            decodeLegacy(uri)
        }
        // Native decoding may finish after the focus moved. No UI has seen this bitmap yet.
        if (!job.isActive) {
            image.recycle()
            job.ensureActive()
        }
        image
    }

    /** Commit exactly what the user saw, even if the original disappeared or was replaced. */
    internal suspend fun savePreview(image: Bitmap): Boolean = access(false) {
        currentCoroutineContext().ensureActive()
        require(image.width <= 1920 && image.height <= 1080)
        val file = cache
        val out = file.startWrite()
        try {
            check(image.compress(Bitmap.CompressFormat.PNG, 100, out))
            currentCoroutineContext().ensureActive()
            file.finishWrite(out)
        } catch (failure: Throwable) {
            file.failWrite(out)
            throw failure
        }
        true
    }

    suspend fun read(): Bitmap? = access(null) {
        cache.openRead().use { BitmapFactory.decodeStream(it) }
    }

    suspend fun remove(): Boolean = access(false) {
        val file = cache
        file.delete()
        !file.baseFile.exists()
    }

    private suspend fun decodeLegacy(uri: Uri): Bitmap {
        fun stream() = app.contentResolver.openInputStream(uri) ?: throw IOException("Missing image")
        val exif = stream().use { ExifInterface(it) }
        currentCoroutineContext().ensureActive()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        stream().use { BitmapFactory.decodeStream(it, null, bounds) }
        val rotate = exif.rotationDegrees
        val swap = rotate == 90 || rotate == 270
        val width = if (swap) bounds.outHeight else bounds.outWidth
        val height = if (swap) bounds.outWidth else bounds.outHeight
        val options = BitmapFactory.Options().apply { inSampleSize = wallpaperSample(width, height) }
        currentCoroutineContext().ensureActive()
        val source = stream().use { BitmapFactory.decodeStream(it, null, options) }
            ?: throw IOException("Unable to decode image")
        if (rotate == 0 && !exif.isFlipped) return source
        val matrix = Matrix().apply {
            if (exif.isFlipped) postScale(-1f, 1f)
            postRotate(rotate.toFloat())
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true).also {
            if (it !== source) source.recycle()
        }
    }

    private suspend fun <T> access(
        fallback: T, lock: Mutex = cacheLock, action: suspend () -> T,
    ): T = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                fallback
            } catch (_: RuntimeException) {
                // A stale grant, unplugged disk, or corrupt image leaves the previous file intact.
                fallback
            } catch (_: OutOfMemoryError) {
                fallback
            }
        }
    }

    private companion object {
        // Keep at most one large decode active, without blocking saved background reads.
        val decodeLock = Mutex()
        val cacheLock = Mutex()
    }
}

internal fun wallpaperSize(width: Int, height: Int): Pair<Int, Int> {
    require(width > 0 && height > 0)
    val ratio = minOf(1.0, 1920.0 / width, 1080.0 / height)
    return (width * ratio).roundToInt().coerceAtLeast(1) to (height * ratio).roundToInt().coerceAtLeast(1)
}

internal fun wallpaperSample(width: Int, height: Int): Int {
    require(width > 0 && height > 0)
    var sample = 1
    while (width > 1920L * sample || height > 1080L * sample) sample *= 2
    return sample
}
