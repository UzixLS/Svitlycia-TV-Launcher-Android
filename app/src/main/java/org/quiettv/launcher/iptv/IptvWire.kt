package org.quiettv.launcher.iptv

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.Proxy
import java.net.URI
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Authenticator
import okhttp3.CookieJar
import okhttp3.OkHttpClient
import okhttp3.Request
import org.quiettv.launcher.thumbnails.HttpsAddresses

internal class IptvReply(
    val uri: URI, val status: Int, val location: String?, val contentRange: String?, val length: Long,
    stream: InputStream, private val owner: Closeable,
) : Closeable {
    val input = BufferedInputStream(stream, 8192)

    fun bytes(limit: Int): ByteArray {
        if (length > limit) iptvTooLarge()
        val out = ByteArrayOutputStream()
        val block = ByteArray(8192)
        while (length < 0 || out.size() < length) {
            val left = if (length < 0) limit - out.size() + 1 else length.toInt() - out.size()
            val n = input.read(block, 0, minOf(block.size, left))
            if (n == -1 && length < 0) break
            if (n <= 0) iptvUnavailable()
            if (n > limit - out.size()) iptvTooLarge()
            out.write(block, 0, n)
        }
        return out.toByteArray()
    }

    override fun close() { try { owner.close() } catch (_: Exception) { } }
}

/** At most one active request per operation, including the redirect chain. */
internal class IptvOperation(val policy: IptvPolicy) : Closeable {
    private val current = AtomicReference<Closeable?>()
    private val cancelled = AtomicBoolean()
    private var deadline: java.util.concurrent.Future<*>? = null

    @Synchronized
    fun limitSeconds(seconds: Long) {
        deadline?.cancel(false)
        if (!cancelled.get() && seconds > 0) {
            deadline = timers.schedule({ close() }, seconds, TimeUnit.SECONDS)
        }
    }

    fun own(resource: Closeable) {
        current.getAndSet(resource)?.let { try { it.close() } catch (_: Exception) { } }
        if (cancelled.get() || Thread.currentThread().isInterrupted) {
            close()
            iptvUnavailable()
        }
    }

    override fun close() {
        cancelled.set(true)
        limitSeconds(0)
        try { current.getAndSet(null)?.close() } catch (_: Exception) { }
    }

    fun open(initial: URI, start: Long = 0, length: Long = -1): IptvReply {
        if (start < 0 || length < -1 || length == 0L || length > Long.MAX_VALUE - start) invalidIptv()
        val range = when {
            length > 0 -> "bytes=" + start + "-" + (start + length - 1)
            start > 0 -> "bytes=" + start + "-"
            else -> null
        }
        var uri = policy.require(initial.toASCIIString())
        val visited = hashSetOf<URI>()
        repeat(5) {
            if (cancelled.get() || !visited.add(uri)) iptvUnavailable()
            val reply = if (uri.scheme.equals("https", true)) secure(uri, range) else IptvPlain.get(uri, range, this)
            if (reply.status in redirects) {
                reply.close()
                uri = policy.resolve(uri, reply.location ?: iptvUnavailable()) ?: invalidIptv()
            } else {
                if (reply.acceptable(start, length)) return reply
                reply.close()
                if (reply.status in 400..499) throw IptvException(IptvError.NETWORK, StreamIssue.HTTP)
                iptvUnavailable()
            }
        }
        iptvUnavailable()
    }

    private fun IptvReply.acceptable(start: Long, requested: Long): Boolean {
        if (status == 200) return start == 0L
        if (status != 206) return false
        val match = contentRange?.let { partial.matchEntire(it) } ?: return false
        val first = match.groupValues[1].toLongOrNull() ?: return false
        val last = match.groupValues[2].toLongOrNull() ?: return false
        if (first != start || last < first || last == Long.MAX_VALUE) return false
        val count = last - first + 1
        return (length < 0 || length == count) && (requested < 0 || requested == count)
    }

    private fun secure(uri: URI, range: String?): IptvReply {
        val request = Request.Builder().url(uri.toASCIIString())
            .header("Accept-Encoding", "identity").header("User-Agent", "QuietTV")
            .tag(AtomicBoolean::class.java, AtomicBoolean())
            .apply { if (range != null) header("Range", range) }.build()
        val target = request.url
        if (!target.isHttps || target.port != IptvPolicy.port(uri) || target.username.isNotEmpty() ||
            target.password.isNotEmpty()
        ) invalidIptv()
        val literal = IptvPolicy.literal(uri.host)
        if (literal == null && !target.host.equals(uri.host, true) ||
            literal != null && literal != IptvPolicy.literal(target.host)
        ) invalidIptv()
        val call = tls.newCall(request)
        own(Closeable { call.cancel() })
        val reply = call.execute()
        val closer = Closeable {
            call.cancel()
            reply.close()
        }
        if (reply.headers("Content-Encoding").any { !it.equals("identity", true) }) {
            closer.close()
            iptvUnavailable()
        }
        return IptvReply(
            uri, reply.code, reply.headers("Location").singleOrNull(), reply.headers("Content-Range").singleOrNull(),
            reply.body.contentLength(), reply.body.byteStream(), closer,
        )
    }

    private companion object {
        val timers by lazy {
            ScheduledThreadPoolExecutor(1) { task ->
                Thread(task, "IPTV timeouts").apply { isDaemon = true }
            }.apply {
                removeOnCancelPolicy = true
                setKeepAliveTime(15, TimeUnit.SECONDS)
                allowCoreThreadTimeOut(true)
            }
        }
        val redirects = setOf(301, 302, 303, 307, 308)
        val partial = Regex("""bytes ([0-9]+)-([0-9]+)/(?:[0-9]+|\*)""", RegexOption.IGNORE_CASE)
        val tls by lazy {
            OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .dns(HttpsAddresses())
                .cookieJar(CookieJar.NO_COOKIES)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .fastFallback(false)
                .connectTimeout(4, TimeUnit.SECONDS)
                .readTimeout(5, TimeUnit.SECONDS)
                .addNetworkInterceptor { chain ->
                    val request = chain.request()
                    val connection = chain.connection() ?: throw IOException()
                    val peer = connection.socket().inetAddress ?: throw IOException()
                    val route = connection.route()
                    val ip = IptvPolicy.literal(request.url.host)
                    if (request.tag(AtomicBoolean::class.java)?.compareAndSet(false, true) != true ||
                        !request.url.isHttps || route.proxy.type() != Proxy.Type.DIRECT ||
                        route.socketAddress.address != peer || route.socketAddress.port != request.url.port ||
                        (if (ip != null) ip != peer else !HttpsAddresses.allowed(peer)) ||
                        request.header("Cookie") != null || request.header("Authorization") != null ||
                        request.header("Referer") != null || request.header("Proxy-Authorization") != null
                    ) throw IOException()
                    chain.proceed(request)
                }
                .build()
        }
    }
}
