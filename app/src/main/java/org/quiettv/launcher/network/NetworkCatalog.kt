package org.quiettv.launcher.network

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.quiettv.launcher.data.*
import org.quiettv.launcher.smb.*

/** Only the directory being opened is listed. No network discovery or recursive scans. */
internal class NetworkCatalog(context: Context, private val scope: CoroutineScope) : CatalogSource {
    private val store = NetworkStore(context)
    private val state = MutableStateFlow(emptyList<Volume>())
    private val jobs = mutableMapOf<String, Job>()
    private val knownEmpty = mutableSetOf<String>()
    private var other = false
    private var retryAfter = 0L
    val folders = MutableStateFlow(emptyList<NetworkRef>())

    override fun volumes(showOther: Boolean): Flow<List<Volume>> = state.asStateFlow()

    fun refresh(showOther: Boolean, only: String? = null) {
        if (only == null) knownEmpty.clear() else knownEmpty.removeAll { it.startsWith("$only/") }
        other = showOther
        val refs = store.list()
        folders.value = refs
        val old = state.value.associateBy { it.id }
        state.value = refs.map { ref ->
            val id = "smb:" + ref.id
            if (only != null && id != only && id in old) old.getValue(id)
            else Volume(id, ref.label, VolumeStatus.SCANNING)
        }
        for (volume in old.keys) {
            if (only == null || only == volume || state.value.none { it.id == volume }) cancel(volume)
        }
        for (volume in state.value) {
            if (volume.id == only || only == null || volume.id !in old) load(volume.id, "")
        }
        retryAfter = SystemClock.elapsedRealtime() + 30_000L
    }

    suspend fun quiesce() {
        val active = jobs.values.toList()
        jobs.clear()
        active.forEach { it.cancel() }
        active.joinAll()
    }

    fun retry(id: String) {
        if (state.value.any { it.id == id }) refresh(other, id)
    }

    fun resume() {
        if (SystemClock.elapsedRealtime() < retryAfter) return
        state.value.filter { it.status == VolumeStatus.ERROR }.forEach { retry(it.id) }
    }

    fun expand(folder: Entry, open: Boolean) {
        if (folder.kind != Kind.FOLDER || !folder.id.startsWith("smb:")) return
        val id = folder.id.substringBefore('/')
        val path = folder.id.substringAfter('/', "")
        if (path.isEmpty() || state.value.none { it.id == id }) return
        cancel(folder.id)
        if (!open) {
            // Let the viewer see the empty message first. Forget this cache on explicit refresh.
            if (folder.status == VolumeStatus.EMPTY && folder.children.isEmpty()) {
                knownEmpty.add(folder.id)
                change(id, path, emptyList(), VolumeStatus.EMPTY)
            }
            return
        }
        // Keep the last listing while refreshing an already populated directory.
        if (folder.children.isEmpty()) change(id, path, emptyList(), VolumeStatus.SCANNING)
        load(id, path)
    }

    private fun cancel(key: String) {
        for (name in jobs.keys.filter { it == key || it.startsWith("$key/") }) jobs.remove(name)?.cancel()
    }

    private fun load(id: String, path: String) {
        val key = if (path.isEmpty()) id else "$id/$path"
        val uuid = id.removePrefix("smb:")
        val includeOther = other
        jobs[key] = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val files = withContext(Dispatchers.IO) {
                    val location = store.location(uuid)
                    try { SmbSource.list(location, uuid, path, includeOther) }
                    finally { location.password.fill('\u0000') }
                }
                ensureActive()
                change(id, path, files, if (files.isEmpty()) VolumeStatus.EMPTY else VolumeStatus.READY)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                change(id, path, emptyList(), VolumeStatus.ERROR)
            } finally {
                if (jobs[key] == coroutineContext[Job]) jobs.remove(key)
            }
        }
        jobs.getValue(key).start()
    }

    private fun change(id: String, path: String, files: List<Entry>, status: VolumeStatus) {
        val children = files.filterNot { it.id in knownEmpty }
        val visibleStatus = if (status == VolumeStatus.READY && children.isEmpty()) VolumeStatus.EMPTY else status
        state.value = state.value.map { volume ->
            when {
                volume.id != id -> volume
                path.isEmpty() -> volume.copy(entries = children, status = visibleStatus)
                else -> volume.copy(entries = replaceFolder(volume.entries, "$id/$path", children, visibleStatus, "$id/$path" in knownEmpty))
            }
        }
    }

    suspend fun edit(id: String): NetworkOptions = withContext(Dispatchers.IO) { store.edit(id) }

    /** Verification runs on the IO dispatcher. A failed check is never silently accepted. */
    suspend fun save(options: NetworkOptions, secret: CharArray?, test: Boolean) {
        withContext(Dispatchers.IO) {
            val value = secret ?: store.retainedPassword(options) ?: throw SmbException(SmbError.INVALID)
            try {
                val location = options.withPassword(value) ?: throw SmbException(SmbError.INVALID)
                if (test) SmbTransport.check(location)
                ensureActive()
                store.save(options, value)
            } finally {
                value.fill('\u0000')
            }
        }
        refresh(other, "smb:" + options.id)
    }

    suspend fun remove(id: String) {
        withContext(Dispatchers.IO) { store.remove(id) }
        refresh(other, "smb:$id")
    }
}

internal fun replaceFolder(
    entries: List<Entry>, key: String, files: List<Entry>, status: VolumeStatus, hide: Boolean = false,
): List<Entry> {
    val index = entries.indexOfFirst { it.kind == Kind.FOLDER && (it.id == key || key.startsWith(it.id + "/")) }
    if (index < 0) return entries
    val old = entries[index]
    if (hide && old.id == key) return entries.toMutableList().apply { removeAt(index) }
    val updated = if (old.id == key) old.copy(children = files, status = status) else {
        val children = replaceFolder(old.children, key, files, status, hide)
        if (children === old.children) return entries
        old.copy(children = children, status = if (children.isEmpty()) VolumeStatus.EMPTY else old.status)
    }
    return entries.toMutableList().also { it[index] = updated }
}
