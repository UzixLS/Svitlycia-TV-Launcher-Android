package org.quiettv.launcher.iptv

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import org.quiettv.launcher.thumbnails.HttpsAddresses

/** One explicit HTTP GET over a direct socket. TLS, WebView and the application's cleartext policy
 * are unchanged. No connection reuse, cookies, credentials, proxy, decompression or ambient headers. */
internal object IptvPlain {
    fun get(uri: URI, range: String?, operation: IptvOperation): IptvReply {
        if (!uri.scheme.equals("http", true) || !operation.policy.permits(uri)) invalidIptv()
        val ip = IptvPolicy.literal(uri.host) ?: HttpsAddresses().lookup(uri.host).let { answer ->
            answer.firstOrNull { it is Inet4Address } ?: answer.first()
        }
        val port = IptvPolicy.port(uri)
        val socket = Socket(Proxy.NO_PROXY)
        operation.own(socket)
        socket.soTimeout = 5_000
        socket.connect(InetSocketAddress(ip, port), 4_000)
        if (socket.inetAddress != ip || socket.port != port) iptvUnavailable()
        val path = uri.rawPath.orEmpty().ifEmpty { "/" } + (uri.rawQuery?.let { "?" + it } ?: "")
        val request = buildString {
            append("GET ").append(path).append(" HTTP/1.1\r\nHost: ").append(uri.rawAuthority)
            append("\r\nUser-Agent: QuietTV\r\nAccept: */*\r\nAccept-Encoding: identity\r\nConnection: close\r\n")
            if (range != null) append("Range: ").append(range).append("\r\n")
            append("\r\n")
        }
        if (path.any { it !in '!'..'~' }) invalidIptv()
        socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
        return response(uri, BufferedInputStream(socket.getInputStream()), socket)
    }

    private val status = Regex("""HTTP/1\.[01] ([0-9]{3})(?: .*)?""")
    private val headerName = Regex("[a-z0-9!#$%&'*+.^_\u0060|~-]+")
    private val important = setOf("content-length", "content-range", "location", "content-encoding", "transfer-encoding")

    fun response(uri: URI, input: InputStream, owner: Closeable): IptvReply {
        val code = status.matchEntire(line(input, 1024))?.groupValues?.get(1)?.toInt() ?: iptvUnavailable()
        val headers = hashMapOf<String, String>()
        var remaining = 32_768
        while (true) {
            val value = line(input, minOf(remaining, 8192))
            if (value.isEmpty()) break
            remaining -= value.length + 2
            val key = value.substringBefore(':').lowercase()
            if (':' !in value || !headerName.matches(key)) iptvUnavailable()
            if (key in important && headers.put(key, value.substringAfter(':').trim()) != null) iptvUnavailable()
        }
        if (headers["content-encoding"]?.equals("identity", true) == false) iptvUnavailable()
        val length = headers["content-length"]?.let {
            if (it.isEmpty() || it.any { c -> c !in '0'..'9' }) iptvUnavailable()
            it.toLongOrNull() ?: iptvUnavailable()
        }
        val transfer = headers["transfer-encoding"]
        val stream = when {
            transfer == null -> input
            length != null || !transfer.equals("chunked", true) -> iptvUnavailable()
            else -> Chunks(input)
        }
        return IptvReply(uri, code, headers["location"], headers["content-range"], length ?: -1L, stream, owner)
    }

    private fun line(input: InputStream, max: Int): String {
        val line = StringBuilder()
        while (line.length < max) {
            val c = input.read()
            if (c == 13 && input.read() == 10) return line.toString()
            if (c != 9 && c !in 32..126) iptvUnavailable()
            line.append(c.toChar())
        }
        iptvTooLarge()
    }

    private class Chunks(private val input: InputStream) : InputStream() {
        private var remaining = 0L
        private var needSeparator = false
        private var ended = false
        private val single = ByteArray(1)

        override fun read(): Int =
            if (read(single, 0, 1) == 1) single[0].toInt() and 255 else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (ended) return -1
            if (remaining == 0L) {
                if (needSeparator && line(input, 2).isNotEmpty()) iptvUnavailable()
                val raw = line(input, 512).substringBefore(';')
                if (raw.isEmpty() || raw.any { it.digitToIntOrNull(16) == null }) iptvUnavailable()
                remaining = raw.toLongOrNull(16) ?: iptvUnavailable()
                needSeparator = true
                if (remaining == 0L) {
                    ended = true // The socket closes after this response. No trailers are imported.
                    return -1
                }
            }
            val n = input.read(buffer, offset, minOf(length.toLong(), remaining).toInt())
            if (n <= 0) iptvUnavailable()
            remaining -= n
            return n
        }
    }
}
