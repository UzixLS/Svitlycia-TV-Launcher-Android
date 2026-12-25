package org.quiettv.launcher.iptv

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal class IptvSession(private val channel: IptvChannel) : Closeable {
    private val policy = IptvPolicy.from(channel)
    val hls = IptvHls(policy)
    private val active = ConcurrentHashMap.newKeySet<IptvOperation>()
    private val closed = AtomicBoolean()
    private val first = AtomicReference<Stream?>()

    inner class Stream(private val op: IptvOperation, val reply: IptvReply) : Closeable {
        fun limitSeconds(seconds: Long) = op.limitSeconds(seconds)

        override fun close() {
            if (active.remove(op)) {
                op.close()
                reply.close()
            } else reply.close()
        }
    }

    fun begin(): Boolean {
        val stream = open(ROOT, 0, -1)
        try {
            val manifest = stream.reply.playlist()
            first.set(stream)
            if (closed.get()) first.getAndSet(null)?.close()
            return manifest
        } catch (e: Exception) {
            stream.close()
            throw e
        }
    }

    fun open(token: String, start: Long, length: Long): Stream {
        if (closed.get()) iptvUnavailable()
        if (token == ROOT) first.getAndSet(null)?.let {
            if (start == 0L && length == -1L) return it
            it.close()
        }
        val uri = when {
            token == ROOT -> policy.require(channel.url)
            token.startsWith(ROOT + "?") -> hls.resolve(hls.remember(policy.require(channel.url)) + token.removePrefix(ROOT))
            else -> hls.resolve(token)
        }
        val op = IptvOperation(policy)
        active.add(op)
        try {
            if (closed.get()) iptvUnavailable()
            op.limitSeconds(12)
            return Stream(op, op.open(uri, start, length))
        } catch (e: Exception) {
            active.remove(op)
            op.close()
            throw e
        }
    }

    override fun close() {
        closed.set(true)
        first.getAndSet(null)?.close()
        active.forEach { it.close() }
        active.clear()
    }

    companion object {
        const val ROOT = "https://iptv.invalid/live"
    }
}

/** All media, manifests, initialization segments and AES key requests use the same checked GET.
 * The player-facing URI, headers, errors and transfer callbacks contain no original URLs. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class IptvDataSource(private val session: IptvSession, private val type: Int?) : BaseDataSource(true) {
    private var network: IptvSession.Stream? = null
    private var input: InputStream? = null
    private var current: Uri? = null
    private var remaining = -1L
    private var consumed = 0L
    private var keyBytes: ByteArray? = null

    override fun open(dataSpec: DataSpec): Long {
        if (input != null || dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET) invalidIptv()
        if (type != null && dataSpec.length > IptvHls.MAX_SEGMENT) iptvTooLarge()
        transferInitializing(dataSpec)
        try {
            val stream = session.open(dataSpec.uri.toString(), dataSpec.position, dataSpec.length)
            network = stream
            // Progressive live streams have no total duration cap. Each HLS transfer does,
            // even if a server sends one byte just before every individual read timeout.
            stream.limitSeconds(when (type) {
                null -> 0L
                C.DATA_TYPE_DRM, C.DATA_TYPE_MANIFEST -> 12L
                else -> 90L
            })
            val reply = stream.reply
            val memory = when (type) {
                C.DATA_TYPE_MANIFEST -> session.hls.parse(reply.uri, reply.bytes(IptvHls.MAX_MANIFEST)).encoded
                C.DATA_TYPE_DRM -> reply.bytes(16).also {
                    keyBytes = it
                    if (it.size != 16) invalidIptv()
                }
                null, C.DATA_TYPE_MEDIA, C.DATA_TYPE_MEDIA_INITIALIZATION -> null
                else -> invalidIptv()
            }
            if (memory != null) {
                stream.close()
                network = null
                input = ByteArrayInputStream(memory)
                remaining = memory.size.toLong()
            } else {
                remaining = if (dataSpec.length >= 0) dataSpec.length else reply.length
                if (type != null && remaining > IptvHls.MAX_SEGMENT) iptvTooLarge()
                input = reply.input
            }
            consumed = 0
            current = dataSpec.uri
            transferStarted(dataSpec)
            // TS providers may declare a finite Content-Length but reject Range.
            // Live playback must never reopen the tail to compute a seek map.
            return if (type == null) C.LENGTH_UNSET.toLong() else remaining
        } catch (e: Exception) {
            close()
            throw safeStreamFailure(e)
        }
    }

    override fun getUri(): Uri? = current

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val stream = input ?: iptvUnavailable()
        if (Thread.currentThread().isInterrupted) iptvUnavailable()
        var requested = if (remaining < 0) length else minOf(length.toLong(), remaining).toInt()
        if (type != null) requested = minOf(requested.toLong(), IptvHls.MAX_SEGMENT - consumed + 1).toInt()
        val n = try { stream.read(buffer, offset, requested) } catch (_: Exception) { iptvUnavailable() }
        if (n < 0 && remaining < 0) return C.RESULT_END_OF_INPUT
        if (n <= 0) iptvUnavailable()
        consumed += n
        if (type != null && consumed > IptvHls.MAX_SEGMENT) iptvTooLarge()
        if (remaining > 0) remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun close() {
        network?.close()
        network = null
        input = null
        keyBytes?.fill(0)
        keyBytes = null
        if (current != null) {
            current = null
            transferEnded()
        }
    }
}
