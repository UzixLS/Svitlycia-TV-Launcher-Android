package org.quiettv.launcher.player

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.ExtractorInput
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer
import org.quiettv.launcher.network.openNetwork

internal interface LegacyFile : LegacyInput, Closeable

/** Only the already selected item, through its original content grant or saved SMB profile. */
internal fun legacyFile(context: Context, uri: Uri, size: Long): LegacyFile {
    if (!canInspect(uri)) throw IOException()
    if (uri.scheme == "smbqt") {
        val file = openNetwork(context, uri)
        if (file.size != size) {
            file.close()
            throw IOException()
        }
        return object : LegacyFile {
            override fun close() = file.close()
            override fun readAt(position: Long, bytes: ByteArray, size: Int) = file.readAt(position, bytes, 0, size)
        }
    }
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException()
    val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
    try {
        val channel = stream.channel
        if (channel.size() != size) throw IOException()
        return object : LegacyFile {
            override fun close() = stream.close()
            override fun readAt(position: Long, bytes: ByteArray, size: Int) =
                channel.read(ByteBuffer.wrap(bytes, 0, size), position)
        }
    } catch (failure: Throwable) {
        stream.close()
        throw failure
    }
}

/**
 * ProgressiveMediaPeriod throttles consumption using ExtractorInput.position. Ordinary packets
 * therefore consume that input directly. Isolated header/index probes use a second read-only
 * cursor. When a seek changes the packet stream we rejoin the new actual byte position.
 */
@Keep
@androidx.annotation.OptIn(UnstableApi::class)
internal class LegacyCursor(private val length: Long, private val open: () -> LegacyFile) : LegacyInput, Closeable {
    private var side: LegacyFile? = null
    private var stream: ExtractorInput? = null
    private var next = -1L
    private var indirect = 0L
    private var closed = false
    var failed = false
        private set

    @Synchronized
    fun bind(input: ExtractorInput) {
        if (closed || input.length != length || stream != null) throw IOException()
        stream = input
        failed = false
    }

    @Synchronized
    fun unbind() { stream = null }

    @Synchronized
    fun reset() {
        next = -1L
        indirect = 0L
    }

    @Synchronized
    fun rejoin(): Long? {
        if (indirect < 256L * 1024 || next !in 0L until length) return null
        return next.also { reset() }
    }

    @Synchronized
    override fun readAt(position: Long, bytes: ByteArray, size: Int): Int {
        val source = stream ?: return -2
        if (failed || Thread.currentThread().isInterrupted || position < 0 ||
            position > length || size !in 1..bytes.size) return error()
        if (position == length) return -1
        val count = minOf(size.toLong(), length - position).toInt()
        return try {
            val skip = position - source.position
            val n = if (skip in 0L..32768L) {
                if (skip > 0) source.skipFully(skip.toInt())
                val read = source.read(bytes, 0, count)
                reset()
                read
            } else {
                val reader = side ?: open().also { side = it }
                val read = reader.readAt(position, bytes, count)
                if (read > 0) {
                    indirect += read
                    next = position + read
                }
                read
            }
            if (n in 1..count) n else error()
        } catch (_: Exception) {
            error()
        }
    }

    private fun error(): Int {
        failed = true
        return -2
    }

    @Synchronized
    override fun close() {
        closed = true
        stream = null
        val file = side
        side = null
        try { file?.close() } catch (_: Exception) { }
    }
}
