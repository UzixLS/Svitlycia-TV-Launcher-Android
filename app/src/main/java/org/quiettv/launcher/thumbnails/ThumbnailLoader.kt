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
import org.quiettv.launcher.home.RecentTile

/** UI thread owns both lists and the bounded cache. The worker never touches the canvas. */
internal class ThumbnailLoader(context: Context, private val scope: CoroutineScope) {
    private val worker = ThumbnailWorker(context.applicationContext)
    private val permits = Semaphore(3)
    private val jobs = mutableMapOf<String, Job>()
    private val misses = LruCache<String, Long>(96)
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount
    }
    private val window = ThumbnailWindow(cache::get)
    var revision by mutableIntStateOf(0)
        private set

    fun peek(tile: CatalogTile, poster: Boolean): Bitmap? = window.peek(tile, poster)

    fun clear() {
        show(emptyList())
        misses.evictAll()
        cache.evictAll()
        revision++
    }

    /** The caller supplies only visible cells from enabled sections in focus order. */
    fun show(visible: List<CatalogTile>, posters: Set<String> = emptySet()) {
        window.show(visible, posters)
        for (key in jobs.keys.filterNot(window::allows)) jobs.remove(key)?.cancel()
        for (tile in visible) {
            val key = window.activeKey(tile) ?: continue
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
                    if (!window.allows(key)) return@launch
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

/** An overlay or a paused Activity revokes work, not the right to draw a cache hit.
 * The active map is only a fast path for the exact tile and artwork variant.
 * After a pause it holds no entries or directory references. Never perform I/O in peek. */
internal class ThumbnailWindow<T : Any>(private val cached: (String) -> T?) {
    private class Request(val tile: CatalogTile, val poster: Boolean, val key: String)
    private var active: Map<String, Request> = emptyMap()
    private var allowed: Set<String> = emptySet()

    fun show(visible: List<CatalogTile>, posters: Set<String> = emptySet()) {
        active = buildMap {
            for (tile in visible) {
                val poster = tile.key in posters
                val key = requestKey(tile, poster) ?: continue
                put(tile.key, Request(tile, poster, key))
            }
        }
        allowed = active.values.mapTo(hashSetOf()) { it.key }
    }

    fun allows(key: String) = key in allowed

    fun activeKey(tile: CatalogTile) = active[tile.key]?.takeIf { it.tile === tile }?.key

    fun peek(tile: CatalogTile, poster: Boolean): T? {
        val fast = active[tile.key]
        val key = if (fast != null && fast.tile === tile && fast.poster == poster) fast.key
            else requestKey(tile, poster) ?: return null
        return cached(key)
    }
}

internal fun requestKey(tile: CatalogTile, poster: Boolean): String? = when (tile) {
    is RecentTile -> tile.artwork?.let { requestKey(it, poster) }
    is Program -> tile.card.imageKey.takeIf { it.isNotEmpty() }?.let { "app:$poster:$it" }
    is Item -> {
        val entry = tile.entry
        if (tile.close || tile.status != null || entry.kind == Kind.FOLDER || entry.kind == Kind.OTHER ||
            (entry.uri == null && entry.live?.program?.logo == null)) null
        else "file:${entry.kind}:${entry.modified}:${entry.size}:${tile.key}"
    }
}
