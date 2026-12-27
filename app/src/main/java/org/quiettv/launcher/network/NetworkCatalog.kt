package org.quiettv.launcher.network

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.quiettv.launcher.data.*
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.smb.*

/** Only the directory being opened is listed. No network discovery or recursive scans. */
internal class NetworkCatalog(context: Context, private val scope: CoroutineScope) : CatalogSource {
    private val store = NetworkStore(context)
    private val state = MutableStateFlow(emptyList<Volume>())
    private val jobs = CatalogJobs()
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
            if (only == null || only == volume || state.value.none { it.id == volume }) jobs.cancelBranch(volume)
        }
        for (volume in state.value) {
            if (volume.id == only || only == null || volume.id !in old) load(volume.id, "")
        }
        retryAfter = SystemClock.elapsedRealtime() + 30_000L
    }

    suspend fun quiesce() = jobs.quiesce()

    fun retry(id: String) {
        if (state.value.any { it.id == id }) refresh(other, id)
    }

    fun snapshot(id: String): Volume? = state.value.singleOrNull { it.id == id }

    /** Main-dispatcher entry point. Refresh/quiesce cancels the entire operation, including its IO. */
    suspend fun revealFavorite(link: FavoriteLink): FavoriteItem? {
        val id = link.source
        if (!id.startsWith("smb:") || !link.valid()) return null
        val volume = snapshot(id) ?: return null
        if (volume.sourceToken.isNotEmpty() && volume.sourceToken != link.sourceToken) return null
        val uuid = id.removePrefix("smb:")
        val includeOther = other
        return try {
            jobs.favorite(id, read = {
                val loaded = withContext(Dispatchers.IO) {
                    val location = store.location(uuid)
                    try {
                        if (networkToken(location) != link.sourceToken) return@withContext null
                        val tree = favoriteTree(volume.copy(sourceToken = link.sourceToken), link) { path ->
                            SmbSource.list(location, uuid, path, includeOther)
                        }
                        tree to Favorites.resolveEntry(tree, link)
                    } finally {
                        location.password.fill('\u0000')
                    }
                }
                loaded.takeIf { snapshot(id) != null }
            }, publish = { (fresh, _) ->
                knownEmpty.removeAll { it.startsWith("$id/") }
                state.value = state.value.map { if (it.id == id) fresh else it }
            })?.second
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /** One read for the player, with no side effects on the open folders or their focus. */
    suspend fun filesForPlayback(volume: Volume, selected: Entry): List<Entry> {
        val id = volume.id
        require(id.startsWith("smb:") && selected.id.startsWith("$id/"))
        val relative = selected.id.removePrefix("$id/")
        val path = if (selected.kind == Kind.FOLDER) relative else relative.substringBeforeLast('/', "")
        val uuid = id.removePrefix("smb:")
        check(snapshot(id)?.sourceToken == volume.sourceToken)
        val files = withContext(Dispatchers.IO) {
            val location = store.location(uuid)
            try {
                check(networkToken(location) == volume.sourceToken)
                SmbSource.list(location, uuid, path)
            } finally {
                location.password.fill('\u0000')
            }
        }
        check(snapshot(id)?.sourceToken == volume.sourceToken)
        return files
    }

    fun resume() {
        if (SystemClock.elapsedRealtime() < retryAfter) return
        state.value.filter { it.status == VolumeStatus.ERROR }.forEach { retry(it.id) }
    }

    fun expand(folder: Entry, open: Boolean) {
        if (folder.kind != Kind.FOLDER || !folder.id.startsWith("smb:")) return
        val id = folder.id.substringBefore('/')
        val path = folder.id.substringAfter('/', "")
        val volume = snapshot(id) ?: return
        if (path.isEmpty()) return
        jobs.cancelBranch(folder.id)
        if (!open) {
            if ('/' in path) {
                val next = releaseFailedChild(volume.entries, folder.id)
                if (next !== volume.entries) {
                    state.value = state.value.map { if (it === volume) it.copy(entries = next) else it }
                    return
                }
            }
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

    private fun load(id: String, path: String) {
        val key = if (path.isEmpty()) id else "$id/$path"
        val uuid = id.removePrefix("smb:")
        val includeOther = other
        val expected = if (path.isEmpty()) null else snapshot(id)?.sourceToken
        jobs.start(key, scope) { opened ->
            try {
                val (files, token) = withContext(Dispatchers.IO) {
                    val location = store.location(uuid)
                    try { SmbSource.list(location, uuid, path, includeOther) to networkToken(location) }
                    finally { location.password.fill('\u0000') }
                }
                currentCoroutineContext().ensureActive()
                change(id, path, files, if (files.isEmpty()) VolumeStatus.EMPTY else VolumeStatus.READY, token, opened)
                if (token == expected && files.isNotEmpty()) jobs.published(key)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                val ready = if (expected.isNullOrEmpty()) emptySet() else jobs.readyChildren(key)
                change(id, path, emptyList(), VolumeStatus.ERROR, expected, ready)
            }
        }
    }

    private fun change(
        id: String, path: String, files: List<Entry>, status: VolumeStatus, token: String? = null,
        opened: Set<String> = emptySet(),
    ) {
        val children = files.filterNot { it.id in knownEmpty }
        val visibleStatus = if (status == VolumeStatus.READY && children.isEmpty()) VolumeStatus.EMPTY else status
        state.value = state.value.map { volume ->
            when {
                volume.id != id -> volume
                path.isEmpty() -> volume.copy(entries = children, status = visibleStatus, sourceToken = token.orEmpty())
                token != null && volume.sourceToken != token -> volume
                else -> volume.copy(entries = replaceFolder(
                    volume.entries, "$id/$path", children, visibleStatus, "$id/$path" in knownEmpty, opened,
                ))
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
                currentCoroutineContext().ensureActive()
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
    opened: Set<String> = emptySet(),
): List<Entry> = editFolder(entries, key) { old ->
    if (hide) return@editFolder null
    val children = when {
        opened.isEmpty() -> files
        // A failed listing cannot confirm any old sibling. Only a child read
        // successfully since this request started can remain on screen.
        status == VolumeStatus.ERROR -> old.children.filter {
            it.id in opened && it.kind == Kind.FOLDER && it.status == VolumeStatus.READY && it.children.isNotEmpty()
        }
        else -> {
            val newer = old.children.filter { it.kind == Kind.FOLDER && it.id in opened }.associateBy { it.id }
            files.map { item ->
                val latest = newer[item.id]
                if (latest != null && item.kind == Kind.FOLDER) {
                    item.copy(status = latest.status, children = latest.children)
                } else item
            }
        }
    }
    old.copy(children = children, status = status)
}

internal fun releaseFailedChild(entries: List<Entry>, key: String) =
    editFolder(entries, key.substringBeforeLast('/')) { parent ->
        if (parent.status == VolumeStatus.ERROR && parent.children.any { it.id == key }) {
            parent.copy(children = emptyList())
        } else parent
    }

private fun editFolder(entries: List<Entry>, key: String, edit: (Entry) -> Entry?): List<Entry> {
    val index = entries.indexOfFirst { it.kind == Kind.FOLDER && (it.id == key || key.startsWith(it.id + "/")) }
    if (index < 0) return entries
    val old = entries[index]
    val updated = if (old.id == key) {
        edit(old) ?: return entries.toMutableList().apply { removeAt(index) }
    } else {
        val children = editFolder(old.children, key, edit)
        if (children === old.children) return entries
        old.copy(children = children, status = if (children.isEmpty()) VolumeStatus.EMPTY else old.status)
    }
    if (updated === old) return entries
    return entries.toMutableList().also { it[index] = updated }
}
