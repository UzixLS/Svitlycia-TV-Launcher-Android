package org.quiettv.launcher.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import org.quiettv.launcher.network.openNetwork
import org.quiettv.launcher.smb.SmbError
import org.quiettv.launcher.smb.SmbException
import org.quiettv.launcher.smb.SmbFile

/** Used as DefaultDataSource's fallback only. Never send an unknown URI to an HTTP client. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class SmbDataSource private constructor(private val context: Context) : BaseDataSource(true) {
    class Factory(context: Context) : DataSource.Factory {
        private val app = context.applicationContext
        override fun createDataSource(): DataSource = SmbDataSource(app)
    }

    private var file: SmbFile? = null
    private var stream: SmbStream? = null
    private var current: Uri? = null

    override fun open(dataSpec: DataSpec): Long {
        if (file != null || dataSpec.uri.scheme != "smbqt" || dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) {
            throw FileNotFoundException()
        }
        transferInitializing(dataSpec)
        val remote = networkCall { openNetwork(context, dataSpec.uri) }
        try {
            if (dataSpec.position > remote.size) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            val cursor = SmbStream(remote, dataSpec.position, dataSpec.length)
            stream = cursor
            current = dataSpec.uri
            file = remote
            transferStarted(dataSpec)
            return if (dataSpec.length == C.LENGTH_UNSET.toLong()) cursor.remaining else dataSpec.length
        } finally {
            if (file == null) remote.close()
        }
    }

    override fun getUri(): Uri? = current

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val cursor = stream ?: throw EOFException()
        val n = networkCall { cursor.read(buffer, offset, length) }
        if (n > 0) bytesTransferred(n)
        return n
    }

    override fun close() {
        val remote = file ?: return
        stream = null
        file = null
        current = null
        try {
            remote.close()
        } finally {
            transferEnded()
        }
    }

    private inline fun <T> networkCall(action: () -> T): T = try {
        action()
    } catch (failure: SmbException) {
        // Media3 treats a missing resource as terminal. Do not retry bad credentials.
        when (failure.reason) {
            SmbError.INVALID, SmbError.AUTH, SmbError.NOT_FOUND -> throw FileNotFoundException(failure.reason.name)
            else -> throw failure
        }
    } catch (_: CancellationException) {
        throw InterruptedIOException()
    }
}

/** A bounded, non-owning cursor. Photo decoding creates multiple cursors over one file. */
internal class SmbStream(
    private val file: SmbFile, start: Long = 0L, length: Long = -1L,
) : InputStream() {
    private var position = start
    private var marked = start
    private val end = if (length < 0L) file.size else start + minOf(length, file.size - start)
    private val single = ByteArray(1)
    val remaining get() = end - position

    init {
        require(start in 0..file.size && length >= -1L)
    }

    override fun read(): Int =
        if (read(single, 0, 1) < 0) -1 else single[0].toInt() and 255

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || length < 0 || offset > buffer.size - length) throw IndexOutOfBoundsException()
        if (length == 0) return 0
        if (remaining == 0L) return -1
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val count = minOf(remaining, length.toLong()).toInt()
        val n = file.readAt(position, buffer, offset, count)
        if (n !in 1..count) throw EOFException()
        position += n
        return n
    }

    override fun available() = minOf(remaining, Int.MAX_VALUE.toLong()).toInt()

    override fun skip(n: Long): Long {
        val skipped = n.coerceIn(0L, remaining)
        position += skipped
        return skipped
    }

    override fun markSupported() = true
    override fun mark(readlimit: Int) { marked = position }
    override fun reset() { position = marked }
}
