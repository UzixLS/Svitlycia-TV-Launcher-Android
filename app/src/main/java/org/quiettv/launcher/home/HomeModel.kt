package org.quiettv.launcher.home

import android.Manifest.permission.*
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.*
import org.quiettv.launcher.network.NetworkCatalog
import org.quiettv.launcher.openwith.ExternalViewer
import org.quiettv.launcher.favorites.FavoriteLink
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.recent.RecentHistory
import org.quiettv.launcher.iptv.PlaylistJobs
import org.quiettv.launcher.backup.BackupManager
import org.quiettv.launcher.prefs.PreferenceStore
import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.thumbnails.ThumbnailLoader

fun requiredMediaPermissions(): Array<String> = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(READ_MEDIA_AUDIO, READ_MEDIA_VIDEO, READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(READ_MEDIA_AUDIO, READ_MEDIA_VIDEO, READ_MEDIA_IMAGES)
    else -> arrayOf(READ_EXTERNAL_STORAGE)
}

enum class Access { NONE, PARTIAL, FULL }

fun mediaAccess(context: Context): Access {
    val permissions = requiredMediaPermissions()
    val granted = permissions.filter { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    return when {
        granted.isEmpty() -> Access.NONE
        permissions.all { it in granted || it == READ_MEDIA_VISUAL_USER_SELECTED } -> Access.FULL
        else -> Access.PARTIAL
    }
}

class HomeModel(private val app: Application) : AndroidViewModel(app) {
    internal val externalViewer = ExternalViewer(app)
    private val store = PreferenceStore(app)
    internal val network = NetworkCatalog(app, viewModelScope)
    internal val iptv = PlaylistJobs.service(app)
    private val sources: List<CatalogSource> = listOf(UsbSource(app), network, iptv)
    private val sessions = RemoteSessions(app)
    private var scan: Job? = null
    private var remoteJob: Job? = null

    var prefs by mutableStateOf(store.read())
        private set
    private val history = RecentHistory(app)
    internal var recent by mutableStateOf(history.links())
        private set

    internal fun record(link: FavoriteLink?) {
        if (link == null || !prefs.rememberRecent) return
        history.record(link)
        recent = history.links()
    }

    internal fun removeRecent(id: String) {
        history.remove(id)
        recent = history.links()
    }

    internal fun clearRecent() {
        history.clear()
        recent = history.links()
    }

    private var playbackSource: Volume? = null
    private var replayId: String? = null

    internal fun openPlayback(value: Playback, fromRecent: Boolean) {
        playbackSource = volumes.singleOrNull { it.id == value.volume }?.copy(entries = emptyList())
        replayId = if (fromRecent) value.items.getOrNull(value.startIndex)?.id else null
        player = value
    }

    internal fun playbackSourcePresent(): Boolean {
        val source = playbackSource ?: return false
        return volumes.any {
            it.id == source.id && it.sourceToken == source.sourceToken &&
                (it.status == VolumeStatus.READY || it.status == VolumeStatus.SCANNING)
        }
    }

    internal fun opened(entry: Entry) {
        val source = playbackSource ?: return
        val skip = replayId
        replayId = null
        if (entry.id == skip || !prefs.rememberRecent) return
        if (volumes.none { it.id == source.id && it.sourceToken == source.sourceToken }) return
        record(Favorites.entry(source, entry))
    }

    internal val thumbnails = ThumbnailLoader(app, viewModelScope)
    internal val feeds = AppFeeds(app, viewModelScope, prefs.channels)
    val selectedChannels: List<AppChannel> get() = feeds.selected
    fun playCard(card: ChannelCard): Boolean = feeds.open(card)

    var access by mutableStateOf(mediaAccess(app))
        private set
    var listenerAllowed by mutableStateOf(notificationAccess(app))
        private set
    var apps by mutableStateOf(emptyList<TvApp>())
        private set
    var volumes by mutableStateOf(emptyList<Volume>())
        private set
    var playing by mutableStateOf<NowPlaying?>(null)
        private set
    var homeRequest by mutableIntStateOf(0)
        private set
    private var active by mutableStateOf<Playback?>(null)
    var player: Playback?
        get() = active
        set(value) {
            iptv.playing(value?.items?.firstOrNull()?.live != null)
            if (value == null) {
                playbackSource = null
                replayId = null
            }
            active = value
        }

    internal val backup by lazy {
        BackupManager(app, iptv,
            apps = { apps.mapTo(hashSetOf()) { it.id } },
            drives = { volumes.mapNotNullTo(hashSetOf()) { volume -> volume.id.takeIf { it.startsWith("usb:") } } },
            quiesce = { network.quiesce() },
            changed = { replacement ->
                prefs = replacement
                recent = history.links()
                feeds.choose(replacement.channels)
                thumbnails.clear()
                volumes = emptyList()
                reload()
                watchPlayback()
            },
        )
    }

    init {
        viewModelScope.launch {
            DeviceApps(app).observe().flowOn(Dispatchers.IO).collect { apps = it }
        }
        reload()
        watchPlayback()
    }

    override fun onCleared() {
        externalViewer.revoke()
        iptv.playing(false)
        iptv.foreground(false)
    }

    fun home() {
        player = null
        homeRequest++
    }

    fun pause() {
        thumbnails.show(emptyList())
        iptv.foreground(false)
        feeds.foreground(false)
    }

    fun resume() {
        externalViewer.revoke()
        iptv.foreground(true)
        feeds.foreground(true)
        val old = access
        access = mediaAccess(app)
        val hadListener = listenerAllowed
        listenerAllowed = notificationAccess(app)
        // A USB permission refresh must not close folders or reopen connections on a share.
        if (old != access || access == Access.PARTIAL) reload(refreshNetwork = false)
        network.resume()
        if (listenerAllowed != hadListener || prefs.remote && listenerAllowed && remoteJob?.isActive != true) {
            watchPlayback()
        }
    }

    fun update(next: Preferences) {
        val before = prefs
        prefs = next
        store.save(next)
        if (next.channels != before.channels) feeds.choose(next.channels)
        if (next.sections.thumbnails != before.sections.thumbnails || next.channels != before.channels) {
            thumbnails.clear()
        }
        if ((Kind.OTHER in next.types) != (Kind.OTHER in before.types)) reload()
        if (next.remote != before.remote) watchPlayback()
    }

    internal fun shortcut(id: String, origin: ShortcutOrigin): FavoriteLink? =
        if (origin == ShortcutOrigin.FAVORITES) prefs.favoriteLinks[id] else recent.firstOrNull { it.id == id }

    internal suspend fun revealFavorite(id: String, origin: ShortcutOrigin): Boolean {
        val link = shortcut(id, origin) ?: return false
        if (network.revealFavorite(link) == null || shortcut(id, origin) != link) return false
        val fresh = network.snapshot(link.source) ?: return false
        // The combined flow may still hold the previous tree for a frame.
        volumes = volumes.map { if (it.id == link.source) fresh else it }
        return true
    }

    fun retryNetwork(id: String) = network.retry(id)

    fun expandNetwork(entry: Entry, open: Boolean) = network.expand(entry, open)

    fun reload(refreshNetwork: Boolean = true) {
        if (refreshNetwork) network.refresh(Kind.OTHER in prefs.types)
        scan?.cancel()
        scan = viewModelScope.launch {
            val streams = sources.map { it.volumes(Kind.OTHER in prefs.types) }
            combine(streams) { it.toList().flatten() }
                .flowOn(Dispatchers.IO)
                .collect { volumes = it }
        }
    }

    private fun watchPlayback() {
        remoteJob?.cancel()
        if (!prefs.remote || !listenerAllowed) {
            playing = null
            return
        }
        remoteJob = viewModelScope.launch {
            sessions.observe().catch { emit(null) }.collect { playing = it }
        }
    }
}
