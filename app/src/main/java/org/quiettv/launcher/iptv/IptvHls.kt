package org.quiettv.launcher.iptv

import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** URL-bearing HLS tags and segment lines must pass the same policy as the first request.
 * Media3 only receives opaque, per-player lookup keys. Unknown keys never fall back to HTTP. */
internal class IptvHls(private val policy: IptvPolicy) {
    private val targets = LinkedHashMap<String, URI>(128, 0.75f, true)
    private var size = 0

    @Synchronized
    fun remember(uri: URI): String {
        if (!policy.permits(uri)) invalidIptv()
        val raw = uri.toASCIIString()
        val extension = uri.path.orEmpty().substringAfterLast('.', "").lowercase().takeIf { it in suffixes }
        val token = "https://iptv.invalid/" + iptvId(raw) + (extension?.let { "." + it } ?: "")
        if (targets.put(token, uri) == null) size += raw.length
        while (targets.size > 16_384 || size > 8 * 1024 * 1024) {
            val first = targets.entries.iterator()
            size -= first.next().value.toASCIIString().length
            first.remove()
        }
        return token
    }

    @Synchronized
    fun resolve(token: String): URI {
        val uri = targets[token.substringBefore('?')] ?: invalidIptv()
        val query = token.substringAfter('?', "")
        if (query.isEmpty()) return uri
        if (query.length > 128 || query.split('&').any { !lowLatency.matches(it) }) invalidIptv()
        return policy.require(uri.toASCIIString() + (if (uri.rawQuery == null) "?" else "&") + query)
    }

    class Manifest(
        val encoded: ByteArray, val child: URI?, val segment: URI?,
        val encrypted: Boolean, val start: Long, val length: Long,
    )

    fun parse(base: URI, data: ByteArray): Manifest {
        if (data.size > MAX_MANIFEST) iptvTooLarge()
        val text = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString().removePrefix("\uFEFF")
        } catch (_: CharacterCodingException) {
            invalidIptv()
        }
        if (!IptvCatalog.isHls(text)) invalidIptv()
        val output = StringBuilder()
        var child: URI? = null
        var segment: URI? = null
        var streamInfo = false
        var awaiting = false
        var gap = false
        var sawSegment = false
        var nextOffset = 0L
        var encrypted = false
        var firstEncrypted = false
        var start = 0L
        var length = -1L
        var refs = 0
        fun resolveLink(raw: String): URI {
            if (++refs > 8192) iptvTooLarge()
            return policy.resolve(base, raw) ?: invalidIptv()
        }
        for (raw in text.lineSequence()) {
            if (raw.length > 16_384 || output.length > MAX_MANIFEST * 2) iptvTooLarge()
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.any { it.isISOControl() && it != '\t' }) invalidIptv()
            if (!line.startsWith('#')) {
                val target = resolveLink(line)
                if (streamInfo && child == null) child = target
                if (awaiting && segment == null) {
                    sawSegment = true
                    // Keep the GAP in the playlist for Media3, but never probe an
                    // explicitly unavailable segment. Implicit offsets still advance.
                    if (gap) {
                        nextOffset = if (length > 0) start + length else 0L
                        start = 0L
                        length = -1L
                    } else {
                        segment = target
                        firstEncrypted = encrypted
                    }
                }
                output.appendLine(remember(target))
                streamInfo = false
                awaiting = false
                gap = false
                continue
            }
            if (!line.startsWith("#EXT")) continue
            val tag = line.substringBefore(':')
            when (tag) {
                "#EXT-X-STREAM-INF" -> streamInfo = true
                "#EXT-X-GAP" -> gap = true
                "#EXTINF" -> {
                    awaiting = true
                    output.appendLine(line.substringBefore(',') + ",")
                    continue
                }
                "#EXT-X-BYTERANGE" -> if (segment == null) {
                    val value = line.substringAfter(':')
                    length = value.substringBefore('@').toLongOrNull() ?: invalidIptv()
                    start = if ('@' in value) value.substringAfter('@').toLongOrNull() ?: invalidIptv() else nextOffset
                    if (start < 0 || length !in 1..MAX_SEGMENT || length > Long.MAX_VALUE - start) invalidIptv()
                }
                "#EXT-X-KEY", "#EXT-X-SESSION-KEY" -> {
                    val method = encryption.find(line)?.groupValues?.get(1) ?: invalidIptv()
                    if (method != "NONE" && method != "AES-128") invalidIptv()
                    if (method == "AES-128" && !link.containsMatchIn(line)) invalidIptv()
                    if ("KEYFORMAT=" in line && "KEYFORMAT=\"identity\"" !in line) invalidIptv()
                    if (tag == "#EXT-X-KEY") encrypted = method == "AES-128"
                }
                "#EXT-X-DEFINE", "#EXT-X-CONTENT-STEERING" -> invalidIptv()
                "#EXT-X-SESSION-DATA" -> continue
            }
            val safe = link.replace(line) { m ->
                m.groupValues[1] + "URI=\"" + remember(resolveLink(m.groupValues[2])) + "\""
            }
            if (unhandled.containsMatchIn(safe.replace("https://iptv.invalid/", ""))) invalidIptv()
            output.appendLine(safe)
        }
        if (child == null && !sawSegment) invalidIptv()
        return Manifest(output.toString().toByteArray(), child, segment, firstEncrypted, start, length)
    }

    companion object {
        const val MAX_MANIFEST = 1024 * 1024
        const val MAX_SEGMENT = 64L * 1024 * 1024
        private val link = Regex("""([:,]\s*)URI="([^"]+)"""")
        private val encryption = Regex("""[:,]\s*METHOD=([^,]+)""")
        private val unhandled = Regex("(?i)[a-z][a-z0-9+.-]*://")
        private val lowLatency = Regex("""_HLS_(?:(?:msn|part)=[0-9]{1,19}|skip=(?:YES|v2))""")
        private val suffixes = setOf("m3u8", "ts", "aac", "mp4", "m4s", "vtt", "webvtt", "ac3", "ec3", "mp3")
    }
}
