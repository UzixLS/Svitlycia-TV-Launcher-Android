package org.quiettv.launcher.iptv

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.MediaSource
import java.net.URI
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal class IptvClient(
    // Substitute the GET boundary in offline tests, keeping timeout, exception and retry handling intact.
    private val probe: ((URI, Long, Long) -> IptvReply)? = null,
) {
    fun validate(url: String): Boolean = IptvPolicy.start(url.trim()) != null

    suspend fun load(url: String, label: String = "HLS"): List<IptvChannel> {
        val raw = url.trim()
        val policy = IptvPolicy.start(raw) ?: invalidIptv()
        return request(policy, 20_000L) { operation ->
            operation.open(policy.require(raw)).use { response ->
                IptvCatalog.read(response.bytes(IptvCatalog.MAX_BYTES), response.uri, policy, label)
            }
        }
    }

    /** One pass. No HEAD, retry, parallel checks, key requests or background polling. */
    suspend fun check(channel: IptvChannel): Boolean = try {
        val policy = IptvPolicy.from(channel)
        request(policy, 12_000L) { operation ->
            checkIptvStream(policy, policy.require(channel.url), probe ?: operation::open)
        }
    } catch (_: IptvException) {
        false
    }

    /** Construction is synchronous. Network activity starts only when Media3 prepares this source. */
    @androidx.annotation.OptIn(UnstableApi::class)
    fun source(channel: IptvChannel): MediaSource = IptvMediaSource(channel)

    private suspend fun <T : Any> request(policy: IptvPolicy, timeout: Long, action: (IptvOperation) -> T): T =
        withTimeoutOrNull(timeout) {
            suspendCancellableCoroutine<T> { continuation ->
                val op = IptvOperation(policy)
                continuation.invokeOnCancellation { op.close() }
                workers.execute {
                    if (!continuation.isActive) return@execute
                    try {
                        val value = op.use(action)
                        if (continuation.isActive) continuation.resume(value)
                    } catch (e: Exception) {
                        if (continuation.isActive) {
                            continuation.resumeWithException(e as? IptvException ?: IptvException(IptvError.NETWORK))
                        }
                    }
                }
            }
        } ?: iptvUnavailable()

    private companion object {
        val workers = Dispatchers.IO.limitedParallelism(2).asExecutor()
    }
}

internal fun checkIptvStream(
    policy: IptvPolicy, initial: URI, open: (URI, Long, Long) -> IptvReply,
): Boolean {
    val playlist = IptvHls(policy)
    var uri = initial
    val visited = hashSetOf<URI>()
    repeat(2) { depth ->
        if (!visited.add(uri)) return false
        val manifest = open(uri, 0, -1).use { response ->
            if (response.uri != uri && !visited.add(response.uri)) return false
            if (!response.playlist()) return depth == 0 && response.sample(false, false)
            playlist.parse(response.uri, response.bytes(IptvHls.MAX_MANIFEST))
        }
        val next = manifest.child
        if (next != null) {
            uri = next
        } else {
            val segment = manifest.segment ?: return false
            if (!visited.add(segment)) return false
            return open(segment, manifest.start, manifest.length).use { response ->
                response.sample(true, manifest.encrypted, manifest.length)
            }
        }
    }
    return false
}

/** Peek into a stream without consuming the bytes needed by Media3. */
internal fun IptvReply.playlist(): Boolean {
    input.mark(64)
    val bytes = ByteArray(32)
    val n = readSample(bytes)
    input.reset()
    return String(bytes, 0, n, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("#EXTM3U")
}

private fun IptvReply.readSample(data: ByteArray, limit: Long = length): Int {
    val size = if (limit < 0) data.size else minOf(limit, data.size.toLong()).toInt()
    var total = 0
    while (total < size) {
        val count = input.read(data, total, size - total)
        if (count <= 0) break
        total += count
    }
    return total
}

internal fun IptvReply.sample(segment: Boolean, encrypted: Boolean, range: Long = -1L): Boolean {
    // At byte zero the server may return the entire object with HTTP 200.
    // Bound the probe to the same segment length the player will consume.
    if (range > 0 && length in 0 until range) return false
    val limit = if (range > 0) range else length
    if (segment && limit > IptvHls.MAX_SEGMENT) return false
    val bytes = ByteArray(if (encrypted) 256 else 2048)
    val n = readSample(bytes, limit)
    if (n < minOf(limit, bytes.size.toLong())) return false
    if (encrypted) {
        // Probe ciphertext only. The player's HLS support handles any permitted key during playback.
        val prefix = String(bytes, 0, minOf(n, 64), Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        if (prefix.startsWith("<html", true) || prefix.startsWith("<!doctype", true) ||
            prefix.startsWith("<?xml", true) || prefix.startsWith("#EXTM3U")) return false
        return n >= 32 && (limit < 0 || limit % 16 == 0L) && (0 until n).any { bytes[it] < 0 }
    }
    return plausibleIptvSample(bytes, n, segment)
}

internal fun plausibleIptvSample(bytes: ByteArray, count: Int, segment: Boolean): Boolean {
    if (count !in 8..bytes.size) return false
    fun byte(i: Int) = bytes[i].toInt() and 255
    fun sync(i: Int) = byte(i) == 0x47 && byte(i + 1) and 128 == 0 && byte(i + 3) and 0x30 != 0
    for (spacing in intArrayOf(188, 192, 204)) {
        for (start in 0..minOf(1024, count - 2 * spacing - 4)) {
            if (sync(start) && sync(start + spacing) && sync(start + 2 * spacing)) return true
        }
    }
    if (!segment) return false
    if (String(bytes, 4, 4, Charsets.US_ASCII) in setOf("styp", "moof", "ftyp", "sidx", "emsg", "mdat")) {
        val box = (byte(0) shl 24) or (byte(1) shl 16) or (byte(2) shl 8) or byte(3)
        return box in 8..IptvHls.MAX_SEGMENT.toInt()
    }
    if (String(bytes, 0, 3, Charsets.US_ASCII) == "ID3") {
        // A complete header has a version and a four-byte synchsafe tag length.
        return count >= 10 && byte(3) in 2..4 && byte(4) != 0xff && (6..9).all { byte(it) < 128 }
    }
    return byte(0) == 0xff && byte(1) and 0xe0 == 0xe0 || byte(0) == 0x0b && byte(1) == 0x77
}
