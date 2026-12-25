package org.quiettv.launcher.player

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import org.quiettv.launcher.network.openNetwork
import org.quiettv.launcher.smb.SmbFile

/** The only two operations used by the optional AVI and Matroska index readers. */
internal interface PositionedInput {
    fun size(): Long
    fun read(buffer: ByteBuffer, position: Long): Int
}

internal fun FileChannel.positioned(): PositionedInput = object : PositionedInput {
    override fun size() = this@positioned.size()
    override fun read(buffer: ByteBuffer, position: Long) = this@positioned.read(buffer, position)
}

/** A separate, bounded index pass. It never advances the player's streaming cursor. */
internal class SmbIndexInput(private val file: SmbFile) : PositionedInput {
    private var calls = 1024
    private var budget = 16 * 1024 * 1024
    private val scratch by lazy { ByteArray(8192) }

    override fun size() = file.size

    override fun read(buffer: ByteBuffer, position: Long): Int {
        if (!buffer.hasRemaining()) return 0
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (position < 0L || --calls < 0 || budget <= 0) throw EOFException()
        if (position >= size()) return -1
        val array = if (buffer.hasArray()) buffer.array() else scratch
        val offset = if (buffer.hasArray()) buffer.arrayOffset() + buffer.position() else 0
        val count = minOf(buffer.remaining(), array.size - offset, budget)
        val n = file.readAt(position, array, offset, count)
        if (n !in 1..count) throw EOFException()
        if (buffer.hasArray()) buffer.position(buffer.position() + n) else buffer.put(array, 0, n)
        budget -= n
        return n
    }
}

internal fun canInspect(uri: Uri): Boolean =
    uri.scheme == "smbqt" || (uri.scheme == ContentResolver.SCHEME_CONTENT && uri.authority == MediaStore.AUTHORITY)

/** Blocking, for the loader or a dedicated IO coroutine only. Never try an alternate URI. */
internal fun <T> inspectInput(context: Context, uri: Uri, operation: (PositionedInput) -> T?): T? {
    if (!canInspect(uri)) return null
    return try {
        if (uri.scheme == "smbqt") {
            openNetwork(context, uri).use { operation(SmbIndexInput(it)) }
        } else {
            val file = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
            ParcelFileDescriptor.AutoCloseInputStream(file).use { operation(it.channel.positioned()) }
        }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        null
    }
}
