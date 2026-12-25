package org.quiettv.launcher.thumbnails

import java.io.IOException
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Authenticator
import okhttp3.Call
import okhttp3.Callback
import okhttp3.CookieJar
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.quiettv.launcher.channels.ChannelArtwork

/** Dedicated client, with platform TLS trust and OkHttp hostname verification left intact. */
internal object HttpsImages {
    private const val MAX_REDIRECTS = 3
    private val redirectCodes = setOf(301, 302, 303, 307, 308)
    private val client by lazy {
        OkHttpClient.Builder()
            .dispatcher(Dispatcher().apply {
                maxRequests = 4
                maxRequestsPerHost = 3
            })
            .proxy(Proxy.NO_PROXY)
            .dns(HttpsAddresses())
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .callTimeout(5, TimeUnit.SECONDS)
            .addNetworkInterceptor { chain ->
                // Check the actual TLS peer before sending a GET, including on a reused connection.
                val connection = chain.connection() ?: throw IOException()
                val peer = connection.socket().inetAddress ?: throw IOException()
                val route = connection.route()
                val request = chain.request()
                if (route.proxy.type() != Proxy.Type.DIRECT || route.socketAddress.address != peer ||
                    route.socketAddress.port != 443 || !HttpsAddresses.allowed(peer) ||
                    !request.url.isHttps || request.url.port != 443 ||
                    request.header("Authorization") != null || request.header("Cookie") != null ||
                    request.header("Referer") != null || request.header("Proxy-Authorization") != null
                ) throw IOException()
                chain.proceed(request)
            }
            .build()
    }

    private class Reply(val bytes: ByteArray? = null, val redirect: URI? = null)

    suspend fun read(raw: String): ByteArray? {
        var url = ChannelArtwork.https(raw) ?: return null
        val visited = hashSetOf<URI>()
        repeat(MAX_REDIRECTS + 1) {
            currentCoroutineContext().ensureActive()
            if (!visited.add(url)) return null
            val response = fetch(url) ?: return null
            response.bytes?.let { return it }
            url = response.redirect ?: return null
        }
        return null
    }

    private suspend fun fetch(uri: URI): Reply? {
        val request = Request.Builder()
            .url(uri.toASCIIString())
            .header("Accept", "image/jpeg, image/png, image/webp, image/gif")
            .header("Accept-Encoding", "identity")
            .header("Cache-Control", "no-store")
            .build()
        val target = request.url
        if (!target.isHttps || !target.host.equals(uri.host, true) || target.port != 443 ||
            target.username.isNotEmpty() || target.password.isNotEmpty()
        ) return null
        val call = client.newCall(request)
        return suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation { call.cancel() }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resume(null)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = try {
                        response.use {
                            val reply = readReply(uri, it) { continuation.isActive && !call.isCanceled() }
                            // Do not drain rejected or redirected bodies merely to reuse a connection.
                            if (reply?.bytes == null && it.body.contentLength() != 0L) call.cancel()
                            reply
                        }
                    } catch (_: IOException) {
                        null
                    } catch (_: RuntimeException) {
                        null
                    } catch (_: OutOfMemoryError) {
                        null
                    }
                    if (continuation.isActive) continuation.resume(result)
                }
            })
        }
    }

    private fun readReply(uri: URI, response: Response, active: () -> Boolean): Reply? {
        if (!active()) return null
        if (response.code in redirectCodes) {
            val location = response.headers("Location").singleOrNull() ?: return null
            val target = ChannelArtwork.redirect(uri, location) ?: return null
            return Reply(redirect = target)
        }
        if (response.code != 200 || !ChannelImageBytes.accepts(response.header("Content-Type")) ||
            response.headers("Content-Encoding").any { !it.equals("identity", true) }
        ) return null
        val body = response.body
        val bytes = ChannelImageBytes.read(body.byteStream(), body.contentLength(), active) ?: return null
        return Reply(bytes = bytes)
    }
}
