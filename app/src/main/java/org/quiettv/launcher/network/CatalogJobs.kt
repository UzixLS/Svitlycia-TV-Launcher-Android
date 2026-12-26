package org.quiettv.launcher.network

import kotlinx.coroutines.*

/** Confined to the main dispatcher. A folder refresh supersedes reads below it. */
internal class CatalogJobs {
    private class Work(val job: Job, val children: MutableSet<String> = mutableSetOf()) {
        var readyChild: String? = null
    }
    private val active = mutableMapOf<String, Work>()
    // Superseded jobs lose publication rights immediately but may still be closing IO.
    private val running = mutableSetOf<Job>()

    fun cancelBranch(key: String) {
        active[key.substringBeforeLast('/', "")]?.let { parent ->
            parent.children.remove(key)
            if (parent.readyChild == key) parent.readyChild = null
        }
        for (name in active.keys.filter { it == key || it.startsWith("$key/") }) {
            active.remove(name)?.job?.cancel()
        }
    }

    suspend fun quiesce() {
        val pending = running + active.values.map { it.job }
        active.clear()
        pending.forEach { it.cancel() }
        pending.joinAll()
    }

    fun start(key: String, scope: CoroutineScope, read: suspend (Set<String>) -> Unit) {
        val children = mutableSetOf<String>()
        val task = scope.launch(start = CoroutineStart.LAZY) {
            val owner = coroutineContext.job
            running.add(owner)
            try {
                read(children)
            } finally {
                running.remove(owner)
                if (active[key]?.job === owner) active.remove(key)
            }
        }
        // A cached child can be opened while the older parent listing is still in flight.
        active[key.substringBeforeLast('/', "")]?.let { parent ->
            parent.children.add(key)
            parent.readyChild = null
        }
        active.put(key, Work(task, children))?.job?.cancel()
        task.start()
    }

    // At most one sibling is open. An in-flight read of an old cached listing
    // is not evidence that the child is available when its parent times out.
    fun published(key: String) {
        val parent = active[key.substringBeforeLast('/', "")] ?: return
        if (key in parent.children) parent.readyChild = key
    }

    fun readyChildren(key: String): Set<String> = active[key]?.readyChild?.let { setOf(it) }.orEmpty()

    /** Return the result even if the new tree equals the already displayed one.
     * Retire only old reads on this share, never the caller awaiting navigation. */
    suspend fun <T : Any> favorite(id: String, read: suspend () -> T?, publish: (T) -> Unit): T? = coroutineScope {
        val key = "$id/.favorite"
        val owner = currentCoroutineContext().job
        running.add(owner)
        active.put(key, Work(owner))?.job?.cancel()
        try {
            val result = read() ?: return@coroutineScope null
            ensureActive()
            if (active[key]?.job !== owner) return@coroutineScope null
            active.remove(key)
            cancelBranch(id)
            publish(result)
            result
        } finally {
            running.remove(owner)
            if (active[key]?.job === owner) active.remove(key)
        }
    }
}
