package org.quiettv.launcher.iptv

import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import org.quiettv.launcher.channels.ChannelArtwork

internal object IptvCatalog {
    const val MAX_BYTES = 6 * 1024 * 1024
    const val CHANNEL_LIMIT = 20_000
    private val attr = Regex("""(?:^|\s)([A-Za-z0-9_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s]+))""")
    private val controls = Regex("""[\p{Cntrl}\u202a-\u202e\u2066-\u2069]""")
    private val urlLike = Regex("""(?i)(?:[a-z][a-z0-9+.-]*://|(?:token|pass(?:word)?|secret|key)=)""")
    private val hls = setOf(
        "#EXT-X-STREAM-INF", "#EXT-X-TARGETDURATION", "#EXT-X-MEDIA-SEQUENCE", "#EXT-X-PART",
        "#EXT-X-PLAYLIST-TYPE", "#EXT-X-I-FRAME-STREAM-INF", "#EXT-X-ENDLIST",
    )

    fun isHls(text: String): Boolean = text.trimStart('\uFEFF', ' ', '\t', '\n', '\r').startsWith("#EXTM3U") &&
        text.lineSequence().any { it.trimStart().substringBefore(':') in hls }

    fun validLabel(value: String): Boolean =
        value.length in 1..80 && !urlLike.containsMatchIn(value) && !controls.containsMatchIn(value)

    private fun clean(value: String): String {
        if (urlLike.containsMatchIn(value)) return ""
        return value.take(256).replace(controls, " ").trim()
    }

    private fun decode(bytes: ByteArray): String = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (_: CharacterCodingException) {
        String(bytes, Charset.forName("windows-1251"))
    }.removePrefix("\uFEFF")

    fun read(bytes: ByteArray, base: URI, policy: IptvPolicy, label: String): List<IptvChannel> {
        if (bytes.size > MAX_BYTES) iptvTooLarge()
        val text = decode(bytes)
        if ('\u0000' in text || !policy.permits(base)) invalidIptv()
        val fallback = clean(label).ifEmpty { "IPTV" }
        // An explicitly listed HTTP station is a new top-level stream, independent
        // of a secured catalogue. Never transfer its query, headers or LAN access.
        val stations = IptvPolicy(policy.allowedOrigin, httpAllowed = true)
        fun channel(uri: URI, title: String, group: String, logo: String?, isHls: Boolean): IptvChannel {
            val url = uri.toASCIIString()
            return IptvChannel(
                iptvId(url, group, title), title, group, logo, url, isHls,
                policy.originFor(uri),
                uri.scheme.equals("http", true),
            )
        }
        if (isHls(text)) {
            IptvHls(policy).parse(base, bytes)
            return listOf(channel(base, fallback, "", null, true))
        }

        val channels = linkedMapOf<String, IptvChannel>()
        var group = ""
        var title = ""
        var logo: String? = null
        var declared = false
        var count = 0
        var snapshotSize = 0
        for (raw in text.lineSequence()) {
            if (++count > 150_000 || raw.length > 16_384) iptvTooLarge()
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXTM3U", true) -> declared = true
                line.startsWith("#EXTINF:", true) -> {
                    declared = true
                    val split = titleSeparator(line)
                    val tags = attr.findAll(line.substring(0, split)).associate { match ->
                        match.groupValues[1].lowercase() to match.groupValues.drop(2).firstOrNull { it.isNotEmpty() }.orEmpty()
                    }
                    val display = if (split < line.length) line.substring(split + 1) else ""
                    title = clean(display).ifEmpty { clean(tags["tvg-name"].orEmpty()) }
                    group = clean(tags["group-title"].orEmpty())
                    logo = tags["tvg-logo"]?.let { policy.resolve(base, it) }?.toASCIIString()
                        ?.takeIf { ChannelArtwork.https(it) != null }
                }
                line.startsWith("#EXTGRP:", true) -> group = clean(line.substringAfter(':'))
                line.startsWith('#') -> Unit // Never import HTTP headers, cookies, DRM or player commands.
                else -> {
                    val uri = if (line.startsWith("http://", true)) {
                        try { stations.require(line) } catch (_: IptvException) { null }
                    } else policy.resolve(base, line)
                    if (uri != null && declared) {
                        val item = channel(
                            uri, title.ifEmpty { fallback.take(249) + " " + (channels.size + 1) }, group, logo,
                            uri.path.orEmpty().endsWith(".m3u8", true),
                        )
                        if (channels.putIfAbsent(item.key, item) == null) {
                            snapshotSize += item.snapshotBytes()
                            if (channels.size > CHANNEL_LIMIT || snapshotSize > IPTV_SNAPSHOT_LIMIT) iptvTooLarge()
                        }
                    }
                    group = ""
                    title = ""
                    logo = null
                }
            }
        }
        if (!declared) invalidIptv()
        if (channels.isEmpty()) throw IptvException(IptvError.EMPTY)
        return channels.values.toList()
    }

    private fun titleSeparator(line: String): Int {
        var quote = '\u0000'
        for ((i, c) in line.withIndex()) {
            if (quote != '\u0000') {
                if (c == quote) quote = '\u0000'
            } else if (c == '"' || c == '\'') quote = c
            else if (c == ',') return i
        }
        return line.length
    }
}
