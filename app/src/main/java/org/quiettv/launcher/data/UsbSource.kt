package org.quiettv.launcher.data

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import androidx.core.net.toUri
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

internal data class MountedDisk(
    val id: String,
    val title: String,
    val indexName: String?,
    val legacyRoot: String?,
) {
    fun volume(status: VolumeStatus, entries: List<Entry> = emptyList()) =
        Volume(id, title, status, entries)
}

class UsbSource(context: Context) : CatalogSource {
    private val app = context.applicationContext
    private val index = MediaIndex(app.contentResolver)
    private val subtitles = SubtitleFolders(app.contentResolver)

    private data class Indexed(val volume: Volume, val tree: CatalogTree? = null)

    override fun volumes(showOther: Boolean): Flow<List<Volume>> = channelFlow {
        var previous = emptyMap<String, Volume>()
        app.systemEvents(mountFilter()).collectLatest {
            // A new mount snapshot cancels scans even if a disk disappeared mid-query.
            val disks = mountedDisks()
            val access = hasReadAccess()
            val initial = disks.map { disk ->
                if (!access) disk.volume(VolumeStatus.NO_ACCESS)
                else previous[disk.id]?.takeIf { it.title == disk.title }
                    ?: disk.volume(VolumeStatus.SCANNING)
            }
            previous = initial.associateBy { it.id }
            send(initial)
            if (disks.isEmpty() || !access) return@collectLatest

            indexEvents(disks.mapNotNull { it.indexName }.toSet()).collect { immediate ->
                // Coalesce scanner batches without starving updates on large drives.
                if (!immediate) delay(450)
                val indexed = disks.map { disk -> readVolume(disk, showOther) }
                val result = indexed.map { it.volume }
                previous = result.associateBy { it.id }
                send(result)

                // Publish MediaStore immediately. An optional document provider can be slow,
                // revoked or unavailable and must never prevent browsing the actual drive.
                val withExtras = disks.mapIndexed { i, disk ->
                    val (volume, tree) = indexed[i]
                    if (tree == null || volume.status != VolumeStatus.READY) return@mapIndexed volume
                    val captions = subtitles.read(disk)
                    if (captions.isEmpty()) return@mapIndexed volume
                    captions.forEach { tree.caption(it.directory, it.name, it.uri, it.size) }
                    disk.volume(VolumeStatus.READY, tree.entries())
                }
                if (withExtras != result) {
                    previous = withExtras.associateBy { it.id }
                    send(withExtras)
                }
            }
        }
    }.distinctUntilChanged().flowOn(Dispatchers.IO)

    private suspend fun readVolume(disk: MountedDisk, showOther: Boolean): Indexed = try {
        if (disk.indexName == null) {
            Indexed(disk.volume(VolumeStatus.ERROR))
        } else {
            val tree = index.read(disk, showOther)
            val entries = tree.entries()
            val status = if (entries.isEmpty()) VolumeStatus.EMPTY else VolumeStatus.READY
            Indexed(disk.volume(status, entries), tree)
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: SecurityException) {
        Indexed(disk.volume(VolumeStatus.NO_ACCESS))
    } catch (_: RuntimeException) {
        // An unavailable provider or volume must not take down other sections.
        Indexed(disk.volume(VolumeStatus.ERROR))
    }

    private fun mountedDisks(): List<MountedDisk> {
        val manager = app.getSystemService(StorageManager::class.java) ?: return emptyList()
        return manager.storageVolumes.filter { volume ->
            volume.isRemovable && !volume.isEmulated &&
                (volume.state == Environment.MEDIA_MOUNTED || volume.state == Environment.MEDIA_MOUNTED_READ_ONLY)
        }.map { volume ->
            val uuid = volume.uuid
            val name = volume.getDescription(app)
            val indexName = when {
                Build.VERSION.SDK_INT >= 30 -> volume.mediaStoreVolumeName ?: uuid?.lowercase(Locale.ROOT)
                Build.VERSION.SDK_INT >= 29 -> uuid?.lowercase(Locale.ROOT)
                else -> "external"
            }
            val legacyRoot = if (Build.VERSION.SDK_INT < 29 && uuid != null) "/storage/$uuid" else null
            val key = uuid?.lowercase(Locale.ROOT) ?: if (Build.VERSION.SDK_INT >= 30) {
                volume.directory?.path ?: indexName ?: name
            } else name
            MountedDisk("usb:$key", name, indexName, legacyRoot)
        }
    }

    private fun hasReadAccess(): Boolean {
        fun granted(permission: String) = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        return when {
            Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> true
            Build.VERSION.SDK_INT >= 33 -> granted(Manifest.permission.READ_MEDIA_VIDEO) ||
                granted(Manifest.permission.READ_MEDIA_IMAGES) || granted(Manifest.permission.READ_MEDIA_AUDIO)
            else -> granted(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun mountFilter() = IntentFilter().apply {
        addAction(Intent.ACTION_MEDIA_MOUNTED)
        addAction(Intent.ACTION_MEDIA_EJECT)
        addAction(Intent.ACTION_MEDIA_UNMOUNTED)
        addAction(Intent.ACTION_MEDIA_REMOVED)
        addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
        addAction(Intent.ACTION_MEDIA_SCANNER_FINISHED)
        addDataScheme("file")
    }

    private fun indexEvents(names: Set<String>): Flow<Boolean> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                trySend(false)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                // Ignore internal storage artwork and downloads. Legacy providers publish
                // changes against a combined external collection or send no URI at all.
                val source = uri?.pathSegments?.firstOrNull()
                if (source == null || source == "external" || source in names) trySend(false)
            }
        }
        val registered = try {
            app.contentResolver.registerContentObserver(("content://" + MediaStore.AUTHORITY).toUri(), true, observer)
            true
        } catch (_: SecurityException) {
            // Some providers only permit querying their collections. Mount broadcasts still work.
            false
        }
        trySend(true)
        awaitClose {
            if (registered) app.contentResolver.unregisterContentObserver(observer)
        }
    }.conflate()
}
