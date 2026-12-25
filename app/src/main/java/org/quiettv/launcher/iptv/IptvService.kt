package org.quiettv.launcher.iptv

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.quiettv.launcher.data.*

/** Only the playback and thumbnail adapters can read the address. */
class LiveChannel internal constructor(
    internal val program: IptvChannel, internal val client: IptvClient,
) {
    override fun toString() = "LiveChannel"
}

/** The Activity and JobService share one coordinator confined to the main dispatcher.
 * Each download or check gets exclusive network access. Snapshots and edits commit
 * under a separate lock so editing one list never waits on another provider. */
internal class IptvService(
    context: Context, private val scope: CoroutineScope,
    private val plan: (Long?) -> Unit,
) : CatalogSource {
    private val store = IptvStore(context)
    private val checkpoints = IptvCheckpoint(context)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val refs = MutableStateFlow<List<IptvRef>>(emptyList())
    val playlists = refs.asStateFlow()
    private val data = MutableStateFlow<List<Volume>>(emptyList())
    override fun volumes(showOther: Boolean): Flow<List<Volume>> = data.asStateFlow()
    private val sessions = linkedMapOf<String, Session>()
    private val loaded = CompletableDeferred<Unit>()
    private val writable = Mutex()
    private val access = Mutex()
    private var foreground = false
    private var isPlaying = false
    private var online = connected()
    private val ready = MutableStateFlow(false)
    private var finishJob: (() -> Unit)? = null
    private var observing = false
    private var tickQueued = false

    private class Session(var saved: IptvSnapshot) {
        val client = IptvClient()
        var task: Job? = null
        var info = RefreshProgress()
        var retryAfter = 0L
        var volume: Volume? = null
        var generation = 0L
        var queued = false
        var pending: IptvPass? = null

        suspend fun cancel() {
            generation++
            queued = false
            task?.cancelAndJoin()
            task = null
            info = RefreshProgress()
        }

        fun nextDelay(now: Long): Long? {
            if (task != null) return 0L
            val period = saved.intervalHours
            if (pending == null && period == 0) return null
            val due = if (pending != null || isDue(period, saved.lastSuccessMs, now)) 0L
                else saved.lastSuccessMs - now + period * 3_600_000L
            return maxOf(due, retryAfter - now)
        }
    }

    private fun connected() = try { connectivity?.activeNetwork != null } catch (_: SecurityException) { true }

    private val networks = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onLost(network: Network) = changed()
        private fun changed() {
            scope.launch {
                val before = online
                online = connected()
                if (online && !before) sessions.values.forEach { it.retryAfter = 0 }
                updateAccess()
            }
        }
    }

    private fun observe(enable: Boolean) {
        if (observing == enable) return
        try {
            if (enable) connectivity?.registerDefaultNetworkCallback(networks)
            else connectivity?.unregisterNetworkCallback(networks)
            observing = enable
        } catch (_: RuntimeException) {
            // Foreground checks still handle reconnection without a callback.
        }
    }

    init {
        scope.launch {
            try {
                val stored = withContext(Dispatchers.IO) { store.load() }
                for (saved in stored) {
                    val session = Session(saved)
                    session.pending = try { checkpoints.resume(saved) } catch (_: IOException) { null }
                    val display = if (saved.channels.isEmpty()) session.pending?.snapshot ?: saved else saved
                    session.volume = withContext(Dispatchers.Default) { volume(display, session.client) }
                    sessions[saved.id] = session
                }
                publish()
            } catch (_: IOException) {
                // A failed read must never trigger deletion or replacement of private files.
            } finally { loaded.complete(Unit) }
            try {
                while (isActive) {
                    online = connected()
                    updateAccess()
                    delay(30_000)
                }
            } finally { observe(false) }
        }
    }

    fun foreground(value: Boolean) {
        foreground = value
        if (value) online = connected()
        updateAccess()
    }

    fun playing(value: Boolean) {
        isPlaying = value
        updateAccess()
    }

    fun beginJob(finish: () -> Unit) {
        finishJob = finish
        online = connected()
        updateAccess()
    }

    fun endJob() {
        finishJob = null
        updateAccess()
    }

    private fun updateAccess() {
        ready.value = (foreground || finishJob != null) && !isPlaying && online
        if (!loaded.isCompleted) return
        observe(sessions.isNotEmpty() && (foreground || finishJob != null))
        if (tickQueued) return
        tickQueued = true
        scope.launch {
            // Run after any commit or synchronous completion that requested this tick.
            yield()
            writable.withLock {
                tickQueued = false
                val now = System.currentTimeMillis()
                if (ready.value) for ((_, session) in sessions) {
                    if (!session.queued && session.task == null && session.nextDelay(now) == 0L) {
                        enqueue(session, resume = true)
                    }
                }
                val next = sessions.values.mapNotNull { it.nextDelay(now) }.minOrNull()
                if (!ready.value || next != 0L) {
                    finishJob?.invoke()
                    finishJob = null
                    ready.value = foreground && !isPlaying && online
                    observe(sessions.isNotEmpty() && foreground)
                }
                // During live playback a background wake-up would compete for a single
                // subscription. Closing playback calls updateAccess immediately.
                plan(if (isPlaying && next != null) maxOf(15 * 60_000L, next) else next)
            }
        }
    }

    private fun publish() {
        data.value = sessions.values.mapNotNull { it.volume }
        progress()
    }

    private fun progress() {
        refs.value = sessions.values.map { session ->
            val saved = session.saved
            val display = if (saved.channels.isEmpty()) session.pending?.snapshot ?: saved else saved
            val state = session.info
            IptvRef(saved.id, saved.label, saved.intervalHours, saved.hideUnavailable,
                saved.lastSuccessMs, session.queued || session.task != null, state.error,
                display.channels.size - display.hidden.size, display.hidden.size, state.phase, state.checked, state.total,
                IptvPreset.find(saved))
        }
    }

    suspend fun save(
        id: String, label: String, url: String?, intervalHours: Int, hideUnavailable: Boolean,
        preset: IptvPreset? = null,
    ): String {
        loaded.await()
        require(preset == null || id.isEmpty() && url == null)
        require(intervalHours in setOf(0, 1, 6, 12, 24, 72, 168))
        val name = label.trim()
        require(IptvCatalog.validLabel(name))
        return writable.withLock {
            // A second confirmation while storage was loading must not create another subscription.
            preset?.activeId(sessions.values.asSequence().map { it.saved })?.let { return@withLock it }
            val current = if (id.isEmpty()) null else requireNotNull(sessions[id])
            val old = current?.saved
            val address = preset?.url ?: url?.trim() ?: requireNotNull(old).url
            require((current?.client ?: IptvClient()).validate(address))
            val key = old?.id ?: preset?.newId() ?: UUID.randomUUID().toString()
            require(old != null || key !in sessions)
            val replace = old == null || address != old.url
            val checking = current?.pending?.snapshot?.takeUnless { replace || hideUnavailable }
            val reload = replace || hideUnavailable && old?.hideUnavailable != true ||
                current?.task != null && current.pending == null
            val value = IptvSnapshot(key, name, address, intervalHours, hideUnavailable,
                checking?.lastSuccessMs ?: old?.lastSuccessMs ?: 0L,
                checking?.channels ?: old?.channels.orEmpty(),
                if (hideUnavailable) old?.hidden.orEmpty() else emptySet())
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { store.save(value) }
                val session = current ?: Session(value)
                session.cancel()
                session.saved = value
                sessions[key] = session
                if (replace || !hideUnavailable) {
                    session.pending = null
                    try { checkpoints.remove(key) } catch (_: IOException) { }
                } else session.pending = try { checkpoints.resume(value) } catch (_: IOException) { null }
                val display = if (value.channels.isEmpty()) session.pending?.snapshot ?: value else value
                session.volume = withContext(Dispatchers.Default) { volume(display, session.client) }
                session.retryAfter = 0L
                publish()
                if (reload) enqueue(session, resume = false)
                updateAccess()
            }
            key
        }
    }

    suspend fun remove(id: String) {
        loaded.await()
        writable.withLock {
            val session = sessions[id] ?: return
            withContext(NonCancellable) {
                session.cancel()
                try {
                    checkpoints.remove(id)
                    withContext(Dispatchers.IO) { store.remove(id) }
                    sessions.remove(id)
                } finally {
                    publish()
                    updateAccess()
                }
            }
        }
    }

    // Cancellation closes the active GET. A pause is never counted as a failure.
    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun <T : Any> whenIdle(action: suspend () -> T): T =
        ready.mapLatest { allowed ->
            if (!allowed) null else access.withLock {
                if (!ready.value) null else action()
            }
        }.filterNotNull().first()

    fun refresh(id: String) {
        val session = sessions[id] ?: return
        if (session.queued) return
        // Make the pending command observable immediately, even when called from
        // a flow collector that is still publishing the preceding commit.
        session.queued = true
        progress()
        scope.launch {
            writable.withLock {
                if (!session.queued || sessions[id] !== session) return@withLock
                session.cancel()
                enqueue(session, resume = false)
                updateAccess()
            }
        }
    }

    private fun enqueue(session: Session, resume: Boolean) {
        val token = session.generation
        val before = session.saved
        val id = before.id
        val client = session.client
        val task = scope.launch(start = CoroutineStart.LAZY) {
            var issue: IptvError? = null
            try {
                val resumed = session.pending?.takeIf { resume }
                if (before.channels.isEmpty() && resumed == null) {
                    session.volume = Volume("iptv:$id", before.label, VolumeStatus.SCANNING)
                    publish()
                }
                if (!online) throw IptvException(IptvError.NETWORK)
                val value = resumed?.snapshot ?: run {
                    val channels = whenIdle { client.load(before.url, before.label) }
                    if (channels.isEmpty()) throw IptvException(IptvError.EMPTY)
                    before.copy(channels = channels, hidden = emptySet())
                }
                val completed = if (value.hideUnavailable) {
                    val pass = resumed ?: checkpoints.start(value)
                    session.pending = pass
                    if (before.channels.isEmpty()) {
                        session.volume = withContext(Dispatchers.Default) { volume(pass.snapshot, client) }
                        publish()
                    }
                    val hidden = pass.check({ channel ->
                        delay(180)
                        whenIdle { client.check(channel) }
                    }) {
                        session.info = it
                        progress()
                    }
                    pass.snapshot.copy(hidden = hidden)
                } else value
                val now = System.currentTimeMillis()
                val timestamp = if (value.hideUnavailable) maxOf(now, completed.lastSuccessMs) else now
                persist(session, token, completed.copy(lastSuccessMs = timestamp))
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (e: IptvException) {
                issue = e.reason
            } catch (_: IOException) {
                issue = IptvError.STORAGE
            } catch (_: Exception) {
                issue = IptvError.NETWORK
            } finally {
                if (session.generation == token && session === sessions[id]) {
                    session.task = null
                    session.info = RefreshProgress(error = issue)
                    session.retryAfter = if (issue == null) 0L else System.currentTimeMillis() + 10 * 60_000
                    if (issue != null && session.saved.channels.isEmpty() && session.pending == null) {
                        session.volume = Volume("iptv:$id", before.label, VolumeStatus.ERROR)
                    }
                    publish()
                    updateAccess()
                }
            }
        }
        session.task = task
        progress()
        task.start()
    }

    private suspend fun persist(session: Session, token: Long, snapshot: IptvSnapshot) {
        val display = withContext(Dispatchers.Default) { volume(snapshot, session.client) }
        writable.withLock {
            if (session.generation != token) throw CancellationException()
            withContext(NonCancellable) {
                withContext(Dispatchers.IO) { store.save(snapshot) }
                session.saved = snapshot
                session.volume = display
                session.pending = null
                if (snapshot.hideUnavailable) {
                    try { checkpoints.remove(snapshot.id) } catch (_: IOException) { }
                }
                publish()
            }
        }
    }

    /** Export verified saved connection details only. Do not fetch a playlist for this. */
    suspend fun configuration(): List<IptvSnapshot> {
        loaded.await()
        return writable.withLock {
            withContext(Dispatchers.IO) { store.load(strict = true, settingsOnly = true) }
        }
    }

    /** Publication shares the same commit lock as edits and background refreshes.
     * No previous-generation check can write to the newly activated profile. */
    suspend fun replaceProfile(next: List<IptvSnapshot>, switch: suspend () -> Unit) {
        loaded.await()
        writable.withLock {
            val replacements = next.map { item ->
                Session(item).also { it.volume = Volume("iptv:" + item.id, item.label, VolumeStatus.SCANNING) }
            }
            val active = sessions.values.filter { it.task != null || it.queued }
            for (session in sessions.values) session.cancel()
            try {
                switch()
            } catch (failure: Exception) {
                for (session in active) enqueue(session, resume = true)
                publish()
                updateAccess()
                throw failure
            }
            sessions.clear()
            for (session in replacements) sessions[session.saved.id] = session
            publish()
            for (session in replacements) enqueue(session, resume = false)
            updateAccess()
        }
    }

    private fun volume(snapshot: IptvSnapshot, client: IptvClient): Volume {
        val id = "iptv:" + snapshot.id
        val items = mutableListOf<Entry>()
        val groups = linkedMapOf<String, MutableList<Entry>>()
        for (program in snapshot.channels) {
            if (program.key in snapshot.hidden) continue
            val entry = Entry("$id/" + program.key, program.title, Kind.VIDEO,
                modified = snapshot.lastSuccessMs, live = LiveChannel(program, client))
            if (program.group.isBlank()) items.add(entry)
            else groups.getOrPut(program.group) { mutableListOf() }.add(entry)
        }
        val root = groups.map { (name, children) ->
            Entry("$id/group/" + iptvId(name), name, Kind.FOLDER, children = children)
        } + items
        val status = when {
            root.isNotEmpty() -> VolumeStatus.READY
            snapshot.channels.isEmpty() -> VolumeStatus.ERROR
            else -> VolumeStatus.EMPTY
        }
        return Volume(id, snapshot.label, status, root)
    }
}
