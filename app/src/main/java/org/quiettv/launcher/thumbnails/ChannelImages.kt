package org.quiettv.launcher.thumbnails

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import androidx.core.net.toUri
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.quiettv.launcher.channels.ChannelArtwork
import org.quiettv.launcher.channels.ChannelCard

/** Called on demand for a visible card. No disk cache, grants, or image prefetch. */
internal class ChannelImages(context: Context) {
    private val app = context.applicationContext

    suspend fun read(card: ChannelCard, poster: Boolean): ByteArray? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(12_000L) {
            for (raw in ChannelArtwork.candidates(card, poster)) {
                currentCoroutineContext().ensureActive()
                val image = try {
                    withTimeoutOrNull(6_000L) {
                        if (ChannelArtwork.https(raw) != null) HttpsImages.read(raw)
                        else readLocal(card.sourcePackage, raw.toUri())
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: IOException) {
                    null
                } catch (_: RuntimeException) {
                    null
                }
                if (image != null) return@withTimeoutOrNull image
            }
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun ownsProvider(owner: String, uri: Uri): Boolean {
        val authority = uri.authority ?: return false
        val provider = app.packageManager.resolveContentProvider(authority, 0) ?: return false
        return provider.packageName == owner && provider.applicationInfo.packageName == owner &&
            provider.enabled && provider.applicationInfo.enabled && provider.exported &&
            authority in provider.authority.orEmpty().split(';')
    }

    private suspend fun readLocal(owner: String, uri: Uri): ByteArray? =
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            val opened = AtomicReference<Closeable?>()
            continuation.invokeOnCancellation {
                // Cancellation can originate on the UI thread. Keep Binder calls off that thread
                // and off the two workers that may themselves be waiting on the provider.
                abortIo.execute {
                    try { opened.getAndSet(null)?.close() } catch (_: Exception) { }
                    try { signal.cancel() } catch (_: RuntimeException) { }
                }
            }
            // A slow third-party provider must not block other jobs or keep the caller waiting.
            providerIo.execute {
                if (!continuation.isActive) return@execute
                val resolver = app.contentResolver
                val bytes = try {
                    when {
                        uri.scheme == "android.resource" && uri.authority == owner -> resolver.openInputStream(uri)?.use { input ->
                            opened.set(input)
                            ChannelImageBytes.read(input, -1) { continuation.isActive }
                        }
                        uri.scheme == "content" && ownsProvider(owner, uri) && continuation.isActive ->
                            resolver.openAssetFileDescriptor(uri, "r", signal)?.use { descriptor ->
                                opened.set(descriptor)
                                if (!continuation.isActive) return@use null
                                val length = descriptor.length
                                descriptor.createInputStream().use { input ->
                                    ChannelImageBytes.read(input, length) { continuation.isActive }
                                }
                            }
                        else -> null
                    }
                } catch (_: Exception) {
                    null
                } catch (_: OutOfMemoryError) {
                    null
                } finally {
                    opened.set(null)
                }
                if (continuation.isActive) continuation.resume(bytes)
            }
        }

    private companion object {
        val providerIo = Dispatchers.IO.limitedParallelism(2).asExecutor()
        val abortIo = Dispatchers.IO.asExecutor()
    }
}
