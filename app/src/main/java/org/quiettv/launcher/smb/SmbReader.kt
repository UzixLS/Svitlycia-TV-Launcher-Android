package org.quiettv.launcher.smb

import java.io.Closeable
import java.io.EOFException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One bounded read-ahead window per open file. Small extractor reads and peeks
 * share a request. Large reads go directly to the caller's buffer.
 */
internal class SmbReader(
    override val size: Long,
    private val connection: Closeable,
    private val read: (ByteArray, Long, Int, Int) -> Int,
) : SmbFile {
    private val closed = AtomicBoolean()
    private var window: ByteArray? = null
    private var base = 0L
    private var available = 0

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int = sanitized {
        if (closed.get()) throw SmbException(SmbError.IO)
        if (position < 0 || offset < 0 || length < 0 || offset > buffer.size - length) invalid()
        if (length == 0) return@sanitized 0
        if (position >= size) return@sanitized -1

        val distance = position - base
        if (distance in 0L until available.toLong()) {
            val from = distance.toInt()
            val n = minOf(length, available - from)
            window!!.copyInto(buffer, offset, from, from + n)
            return@sanitized n
        }
        // AVI and Matroska index probes often need only a few header bytes far
        // from the previous position. Do not fetch a streaming window per probe.
        val probe = length <= 512 && available > 0 && position != base + available
        val count = minOf(if (probe) 8192L else READ_SIZE.toLong(), size - position).toInt()
        val direct = length >= count
        val destination = if (direct) buffer else window ?: ByteArray(READ_SIZE).also { window = it }
        available = 0
        val received = read(destination, position, if (direct) offset else 0, count)
        if (closed.get() || received !in 1..count) throw EOFException()
        if (direct) return@sanitized received
        base = position
        available = received
        val n = minOf(length, received)
        destination.copyInto(buffer, offset, 0, n)
        n
    }

    override fun close() {
        // Do not wait for the read lock: disconnecting can unblock an outstanding read.
        if (closed.compareAndSet(false, true)) sanitized { connection.close() }
    }
}

/** Constrain thumbnail transport requests below read-ahead, even on backward seeks. */
internal class SmbReadAllowance(private var remaining: Long) {
    fun request(count: Int): Int {
        if (remaining <= 0L || count <= 0) throw EOFException()
        val accepted = minOf(count.toLong(), remaining).toInt()
        remaining -= accepted
        return accepted
    }
}
