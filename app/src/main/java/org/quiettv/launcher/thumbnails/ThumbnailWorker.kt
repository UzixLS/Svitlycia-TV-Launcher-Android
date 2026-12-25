package org.quiettv.launcher.thumbnails

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.home.*
import org.quiettv.launcher.network.openNetwork
import org.quiettv.launcher.player.SmbStream
import org.quiettv.launcher.smb.SmbFile

internal class ThumbnailWorker(private val context: Context) {
    private val channels by lazy { ChannelImages(context) }
    private val extraction = Semaphore(1)

    suspend fun load(tile: CatalogTile, poster: Boolean): Bitmap? = when (tile) {
        is RecentTile -> tile.artwork?.let { load(it, poster) }
        is Program -> channels.read(tile.card, poster)?.let {
            currentCoroutineContext().ensureActive()
            decodeThumbnail(it)
        }
        is Item -> if (tile.entry.live != null) {
            tile.entry.live.program.logo?.let { HttpsImages.read(it) }?.let {
                currentCoroutineContext().ensureActive()
                decodeThumbnail(it)
            }
        } else {
            val job = currentCoroutineContext().job
            val action = { fromFile(tile.entry, job) }
            if (tile.entry.kind == Kind.PHOTO) runInterruptible(block = action)
            else extraction.withPermit { runInterruptible(block = action) }
        }
    }

    private fun fromFile(entry: Entry, job: Job): Bitmap? {
        val uri = entry.uri ?: return null
        val remote = uri.scheme == "smbqt"
        if (!remote && (uri.scheme != "content" || uri.authority != MediaStore.AUTHORITY)) return null
        if (entry.kind == Kind.PHOTO) {
            if (entry.size > MAX_IMAGE) return null
            val bytes = if (remote) {
                openNetwork(context, uri).use { file ->
                    if (file.size !in 1L..MAX_IMAGE.toLong()) return null
                    SmbStream(file).use { it.readBounded(job) }
                }
            } else {
                context.contentResolver.openInputStream(uri)?.use { it.readBounded(job) }
            } ?: return null
            job.ensureActive()
            return decodeThumbnail(bytes)
        }
        if (entry.kind != Kind.VIDEO && entry.kind != Kind.AUDIO) return null
        // Do not call MediaStore.loadThumbnail. Some providers create files on removable storage.
        return if (remote) {
            openNetwork(context, uri, ::previewBudget).use { file ->
                val source = RemotePreview(file, job)
                extract(entry.kind, job) { it.setDataSource(source) }
            }
        } else {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                extract(entry.kind, job) { it.setDataSource(fd.fileDescriptor) }
            }
        }
    }

    private fun extract(
        kind: Kind, job: Job, configure: (MediaMetadataRetriever) -> Unit,
    ): Bitmap? {
        val metadata = MediaMetadataRetriever()
        try {
            job.ensureActive()
            configure(metadata)
            job.ensureActive()
            if (kind == Kind.AUDIO) return metadata.embeddedPicture?.let { decodeThumbnail(it) }
            fun number(key: Int) = metadata.extractMetadata(key)?.toIntOrNull() ?: 0
            val size = imageFrame(
                number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH),
                number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
            )
            // Android 8.0 has no bounded-size frame API. Avoid decoding a full movie frame.
            if (android.os.Build.VERSION.SDK_INT < 27) return null
            val frame = metadata.getScaledFrameAtTime(
                1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size.first, size.second,
            ) ?: return null
            return resize(frame, null)
        } finally {
            metadata.release()
        }
    }
}

private fun java.io.InputStream.readBounded(job: Job): ByteArray? {
    val result = java.io.ByteArrayOutputStream()
    val block = ByteArray(32 * 1024)
    while (true) {
        job.ensureActive()
        val n = read(block)
        if (n < 0) return result.toByteArray()
        if (n == 0 || result.size() + n > MAX_IMAGE) return null
        result.write(block, 0, n)
    }
}

/** Android may read this source on a Binder thread. The transport caps actual SMB bytes separately. */
private class RemotePreview(private val file: SmbFile, private val job: Job) : MediaDataSource() {
    private val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(7)
    private var calls = 256
    override fun getSize() = file.size
    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        if (!job.isActive || System.nanoTime() >= end || --calls < 0) throw IOException("Preview stopped")
        return file.readAt(position, buffer, offset, size)
    }
    override fun close() { file.close() }
}

internal fun decodeThumbnail(data: ByteArray): Bitmap? {
    if (data.isEmpty() || data.size > MAX_IMAGE) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(data, 0, data.size, options)
    options.inSampleSize = thumbnailSample(options.outWidth, options.outHeight) ?: return null
    options.inJustDecodeBounds = false
    val image = BitmapFactory.decodeByteArray(data, 0, data.size, options) ?: return null
    val exif = if (options.outMimeType == "image/jpeg" || options.outMimeType == "image/webp") {
        runCatching { ExifInterface(ByteArrayInputStream(data)) }.getOrNull()
    } else null
    return resize(image, exif)
}

private fun resize(image: Bitmap, exif: ExifInterface?): Bitmap {
    val frame = imageFrame(image.width, image.height)
    val transform = Matrix()
    if (frame.first != image.width || frame.second != image.height) {
        transform.setScale(frame.first.toFloat() / image.width, frame.second.toFloat() / image.height)
    }
    if (exif?.isFlipped == true) transform.postScale(-1f, 1f)
    if (exif != null && exif.rotationDegrees != 0) transform.postRotate(exif.rotationDegrees.toFloat())
    return if (transform.isIdentity) image else Bitmap.createBitmap(image, 0, 0, image.width, image.height, transform, true)
}
