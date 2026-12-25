package org.quiettv.launcher.backup

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import java.io.Closeable
import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.quiettv.launcher.channels.ChannelProvider
import org.quiettv.launcher.data.Wallpaper
import org.quiettv.launcher.home.Access
import org.quiettv.launcher.home.LISTINGS_PERMISSION
import org.quiettv.launcher.home.mediaAccess
import org.quiettv.launcher.data.notificationAccess
import org.quiettv.launcher.iptv.*
import org.quiettv.launcher.network.NetworkStore
import org.quiettv.launcher.prefs.*
import org.quiettv.launcher.recent.discardRecent

/** A confirmed import consumes exactly the bytes inspected earlier. Never read a
 * provider again after review, including when a user swaps the document or drive. */
internal class BackupPreview(
    private var data: BackupData?, internal val mapped: MappedProfile,
) : Closeable {
    val summary: BackupSummary get() = mapped.summary
    @Synchronized fun take(): BackupData = checkNotNull(data).also { data = null }
    @Synchronized override fun close() {
        data?.close()
        data = null
    }
}

internal class BackupManager(
    context: Context,
    private val iptv: IptvService,
    private val apps: () -> Set<String> = { emptySet() },
    private val drives: () -> Set<String> = { emptySet() },
    private val quiesce: suspend () -> Unit = {},
    private val changed: (Preferences) -> Unit = {},
) {
    private val app = context.applicationContext
    private val documents = BackupDocuments(app)
    val availableDownloads: Boolean get() = Build.VERSION.SDK_INT >= 29
    fun picker(export: Boolean): Intent? = documents.picker(export)
    suspend fun files(): List<BackupFile> = documents.files()
    suspend fun write(destination: Uri?, encrypted: ByteArray): String = documents.write(destination, encrypted)

    private fun canReadChannels() =
        app.checkSelfPermission(LISTINGS_PERMISSION) == PackageManager.PERMISSION_GRANTED

    private suspend fun channels(p: Preferences): Map<String, String> {
        if (p.channels.isEmpty() || !canReadChannels()) return emptyMap()
        return try {
            ChannelProvider(app).read(titlesOnly = true).associate { it.key to it.title }
        } catch (_: SecurityException) {
            emptyMap()
        }
    }

    private fun image(bytes: ByteArray): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..1920 || bounds.outHeight !in 1..1080 || bounds.outMimeType != "image/png") {
            throw BackupException(BackupError.INVALID)
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: throw BackupException(BackupError.INVALID)
    }

    /** Read actual encrypted records, not the available/online rows of the Home screen. */
    suspend fun encrypt(password: CharArray): ByteArray = operation.withLock {
        val playlists = iptv.configuration().map {
            BackupPlaylist(it.id, it.label, it.url, it.intervalHours, it.hideUnavailable)
        }
        withContext(Dispatchers.IO) {
            val prefs = PreferenceStore(app).read()
            val records = NetworkStore(app)
            val shares = mutableListOf<BackupNetwork>()
            var wallpaper: ByteArray? = null
            try {
                for (ref in records.verifiedIndex()) {
                    val options = records.edit(ref.id)
                    val secret = if (options.guest) charArrayOf() else
                        records.retainedPassword(options) ?: throw IOException("Missing share credentials")
                    shares += BackupNetwork(options, secret)
                }
                if (prefs.backdrop == Backdrop.PHOTO) {
                    wallpaper = Wallpaper(app).export(BackupCodec.MAX_WALLPAPER_BYTES)
                    image(wallpaper).recycle()
                }
                val titles = channels(prefs).filterKeys { it in prefs.channels }
                BackupCodec.encode(BackupData(prefs, shares, playlists, wallpaper, titles), password)
            } finally {
                for (share in shares) share.password.fill(0.toChar())
                wallpaper?.fill(0)
            }
        }
    }

    // A provider can change between the prompt and the password attempt. decode()
    // validates the content and password mode again on the second read.
    suspend fun requiresPassword(source: Uri): Boolean = withContext(Dispatchers.IO) {
        val file = documents.read(source)
        try { BackupCodec.requiresPassword(file) } finally { file.fill(0) }
    }

    suspend fun inspect(source: Uri, password: CharArray): BackupPreview {
        val installed = apps()
        val mounted = drives()
        var data: BackupData? = null
        try {
            return withContext(Dispatchers.IO) {
                val file = documents.read(source)
                val decoded = try { BackupCodec.decode(file, password) } finally { file.fill(0) }
                data = decoded
                decoded.wallpaper?.let { image(it).recycle() }
                val prefs = decoded.preferences
                val missing = listOf(
                    prefs.channels.isNotEmpty() && !canReadChannels(),
                    prefs.remote && !notificationAccess(app),
                    mediaAccess(app) != Access.FULL,
                ).count { it }
                BackupPreview(decoded, mapProfile(decoded, channels(prefs), installed, mounted, missing))
            }
        } catch (failure: Throwable) {
            data?.close()
            throw failure
        }
    }

    /** Confirmed operation only. No Keystore entry, background job or share is
     * created by inspection. Finish a committed change even if the UI disappears. */
    suspend fun restore(preview: BackupPreview) = operation.withLock {
        val mapped = preview.mapped.preferences
        preview.take().use { data ->
            val old = ProfileSlots.active(app)
            val slot = ProfileSlots.inactive(app)
            var switched = false
            try {
                val loaded = withContext(Dispatchers.IO) { stage(slot, mapped, data) }
                currentCoroutineContext().ensureActive()
                withContext(NonCancellable + Dispatchers.Main.immediate) {
                    quiesce()
                    try {
                        iptv.replaceProfile(loaded) {
                            withContext(Dispatchers.IO) { ProfileSlots.commit(app, slot) }
                            switched = true
                        }
                    } finally {
                        changed(if (switched) mapped else PreferenceStore(app).read())
                    }
                }
            } finally {
                // Inactive data is never read. Retry cleanup before the next stage
                // if interrupted during deletion. Never clean the active slot.
                withContext(NonCancellable + Dispatchers.IO) {
                    try { discard(if (switched) old else slot) } catch (_: Exception) { }
                }
            }
        }
    }

    private suspend fun stage(slot: String, prefs: Preferences, data: BackupData): List<IptvSnapshot> {
        discard(slot)
        val store = PreferenceStore(app, slot)
        store.stage(prefs)
        check(store.read() == prefs)
        data.wallpaper?.let { bytes ->
            val bitmap = image(bytes)
            val wallpaper = Wallpaper(app, slot)
            try {
                check(wallpaper.savePreview(bitmap))
                val saved = checkNotNull(wallpaper.read())
                try { check(saved.width == bitmap.width && saved.height == bitmap.height) }
                finally { saved.recycle() }
            } finally { bitmap.recycle() }
        }
        val network = NetworkStore(app, slot)
        for (share in data.networks) {
            val options = share.options
            network.save(options, share.password)
            val read = network.edit(options.id)
            check(read.label == options.label && read.address == options.address &&
                read.login == options.login && read.guest == options.guest)
            if (!read.guest) {
                val value = checkNotNull(network.retainedPassword(read))
                try { check(value.contentEquals(share.password)) } finally { value.fill(0.toChar()) }
            }
        }
        check(network.verifiedIndex().map { it.id } == data.networks.map { it.options.id })
        val streams = IptvStore(app, slot = slot)
        val next = data.playlists.map { IptvSnapshot(it.id, it.label, it.url, it.intervalHours, it.hideUnavailable) }
        for (item in next) streams.save(item)
        check(streams.load(strict = true).associateBy { it.id } == next.associateBy { it.id })
        return next
    }

    private suspend fun discard(slot: String) {
        require(ProfileSlots.inactive(app) == slot)
        discardRecent(app, slot)
        PreferenceStore(app, slot).discard()
        NetworkStore(app, slot).discard()
        IptvStore(app, slot = slot).discard()
        IptvStore(app, pending = true, slot = slot).discard()
        File(app.noBackupFilesDir, "iptv-progress" + slot).listFiles()?.forEach { file ->
            if (file.isFile && (file.name.endsWith(".state") || file.name.endsWith(".tmp"))) file.delete()
        }
        check(Wallpaper(app, slot).remove())
    }

    companion object {
        private val operation = Mutex()
    }
}
