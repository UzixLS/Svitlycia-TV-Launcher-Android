package org.quiettv.launcher.thumbnails

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.util.LruCache
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.home.CatalogTile
import org.quiettv.launcher.home.Item
import org.quiettv.launcher.home.Program

/** UI thread owns both lists and the bounded cache. The worker never touches the canvas. */
internal class ThumbnailLoader(context: Context, private val scope: CoroutineScope) {
    private val worker = ThumbnailWorker(context.applicationContext)
    private val permits = Semaphore(3)
    private val jobs = mutableMapOf<String, Job>()
    private val misses = LruCache<String, Long>(96)
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private var wanted: Map<String, String> = emptyMap()
    var revision by mutableIntStateOf(0)
        private set

    fun peek(tile: CatalogTile): Bitmap? = wanted[tile.key]?.let { cache.get(it) }

    fun clear() {
        show(emptyList())
        misses.evictAll()
        cache.evictAll()
    }

    /** The caller supplies only visible cells from enabled sections in focus order. */
    fun show(visible: List<CatalogTile>, posters: Set<String> = emptySet()) {
        val next = buildMap {
            for (tile in visible) {
                val key = requestKey(tile, tile.key in posters) ?: continue
                put(tile.key, key)
            }
        }
        val allowed = next.values.toSet()
        for (key in jobs.keys.filterNot { it in allowed }) jobs.remove(key)?.cancel()
        if (next != wanted) {
            wanted = next
            revision++
        }
        for (tile in visible) {
            val key = next[tile.key] ?: continue
            if (cache.get(key) != null || key in jobs) continue
            if (SystemClock.elapsedRealtime() < (misses.get(key) ?: 0L)) continue
            val job = scope.launch(start = CoroutineStart.LAZY) {
                try {
                    // Ignore cards passing through on a held key, without delaying selection.
                    delay(85)
                    val bitmap = permits.withPermit {
                        withContext(Dispatchers.IO) {
                            try {
                                worker.load(tile, tile.key in posters)
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (_: Exception) {
                                null
                            } catch (_: OutOfMemoryError) {
                                null
                            }
                        }
                    }
                    ensureActive()
                    if (key !in wanted.values) return@launch
                    if (bitmap == null) {
                        misses.put(key, SystemClock.elapsedRealtime() + 30_000L)
                    } else {
                        cache.put(key, bitmap)
                        revision++
                    }
                } finally {
                    if (jobs[key] === coroutineContext[Job]) jobs.remove(key)
                }
            }
            jobs[key] = job
            job.start()
        }
    }
}

internal fun requestKey(tile: CatalogTile, poster: Boolean): String? = when (tile) {
    is Program -> tile.card.imageKey.takeIf { it.isNotEmpty() }?.let { "app:$poster:$it" }
    is Item -> {
        val entry = tile.entry
        if (tile.close || tile.status != null || entry.kind == Kind.FOLDER || entry.kind == Kind.OTHER ||
            (entry.uri == null && entry.live?.program?.logo == null)) null
        else "file:${entry.kind}:${entry.modified}:${entry.size}:${tile.key}"
    }
}
