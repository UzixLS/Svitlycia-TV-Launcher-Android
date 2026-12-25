package org.quiettv.launcher.network

import kotlinx.coroutines.*

/** Confined to the main dispatcher. A folder refresh supersedes reads below it. */
internal class CatalogJobs {
    private val active = mutableMapOf<String, Job>()

    fun cancelBranch(key: String) {
        for (name in active.keys.filter { it == key || it.startsWith("$key/") }) {
            active.remove(name)?.cancel()
        }
    }

    suspend fun quiesce() {
        val pending = active.values.toList()
        active.clear()
        pending.forEach { it.cancel() }
        pending.joinAll()
    }

    fun start(key: String, scope: CoroutineScope, read: suspend () -> Unit) {
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                read()
            } finally {
                if (active[key] === coroutineContext.job) active.remove(key)
            }
        }
        active.put(key, task)?.cancel()
        task.start()
    }

    /** Return the result even if the new tree equals the already displayed one.
     * Retire only old reads on this share, never the caller awaiting navigation. */
    suspend fun <T : Any> favorite(id: String, read: suspend () -> T?, publish: (T) -> Unit): T? = coroutineScope {
        val key = "$id/.favorite"
        val owner = currentCoroutineContext().job
        active.put(key, owner)?.cancel()
        try {
            val result = read() ?: return@coroutineScope null
            ensureActive()
            if (active[key] !== owner) return@coroutineScope null
            active.remove(key)
            cancelBranch(id)
            publish(result)
            result
        } finally {
            if (active[key] === owner) active.remove(key)
        }
    }
}
