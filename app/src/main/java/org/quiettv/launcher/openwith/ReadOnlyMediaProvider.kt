package org.quiettv.launcher.openwith

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.CancellationSignal
import android.os.Handler
import android.os.HandlerThread
import android.os.OperationCanceledException
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.ProxyFileDescriptorCallback
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import androidx.core.net.toUri
import java.io.FileNotFoundException
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.network.openNetwork

/** The explicit viewer intent supplies the Android grant. No durable or package-wide permission is issued here. */
internal object OpenMediaGrant {
    private const val LIFETIME_MS = 12L * 60 * 60 * 1000
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var current: MediaAccess? = null
    private var timeout: Job? = null

    fun mime(entry: Entry): String? = SharedMedia.from(entry)?.mime

    fun isSupported(entry: Entry) = mime(entry) != null

    /** Invoked only after a viewer is chosen. Do not query or connect while populating menus. */
    suspend fun verify(context: Context, entry: Entry): Boolean {
        val result = runInterruptible(Dispatchers.IO) {
            val media = SharedMedia.from(entry) ?: return@runInterruptible false
            try {
                media.connect(context.applicationContext, null, probe = true).use { input ->
                    input.size > 0 && (media.size == 0L || media.size == input.size) &&
                        input.read(0, 1, ByteArray(1)) { !Thread.currentThread().isInterrupted } == 1
                }
            } catch (_: Exception) {
                false
            }
        }
        // A cancelled transport operation is a read error unless the UI itself was cancelled.
        currentCoroutineContext().ensureActive()
        return result
    }

    @Synchronized
    fun create(context: Context, entry: Entry, recipient: String): Uri {
        val media = requireNotNull(SharedMedia.from(entry))
        val app = context.applicationContext
        @Suppress("DEPRECATION")
        val uid = app.packageManager.getPackageUid(recipient, 0)
        require(uid >= 0 && uid != Process.myUid())
        val address = media.newUri(app.packageName)
        val session = MediaAccess(address, media, recipient, uid, SystemClock.elapsedRealtime() + LIFETIME_MS) { source ->
            io.launch { try { source.close() } catch (_: Exception) { } }
        }
        current?.let { revoke(app, it.uri.toUri()) }
        current = session
        val uri = address.toUri()
        timeout = io.launch {
            delay(LIFETIME_MS)
            revoke(app, uri)
        }
        return uri
    }

    @Synchronized
    fun revoke(context: Context, uri: Uri) {
        val session = current?.takeIf { it.uri == uri.toString() } ?: return
        current = null
        timeout?.cancel()
        timeout = null
        session.revoke()
        // Clear activity/ClipData grants too. The random path is unique to this one dispatch.
        try { context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        catch (_: RuntimeException) { /* The in-process capability has already been invalidated. */ }
    }

    internal fun resolve(context: Context, uri: Uri, caller: String?): MediaAccess? {
        val session = current ?: return null
        val uid = Binder.getCallingUid()
        val name = caller ?: context.packageManager.getPackagesForUid(uid)?.singleOrNull()
        val permission = context.checkUriPermission(
            uri, Binder.getCallingPid(), uid, Intent.FLAG_GRANT_READ_URI_PERMISSION,
        ) == PackageManager.PERMISSION_GRANTED
        return session.takeIf { it.permits(uri.toString(), uid, name, permission, SystemClock.elapsedRealtime()) }
    }
}

/** Executed with the source application's identity, never an external caller's identity. */
private fun SharedMedia.connect(app: Context, signal: CancellationSignal?, probe: Boolean = false): MediaInput {
    signal?.throwIfCanceled()
    val uri = address.toUri()
    if (network) {
        // Limit even SMB read-ahead for a one-byte availability probe.
        val source = if (probe) openNetwork(app, uri) { 1L } else openNetwork(app, uri)
        return MediaInput(source.size, source, source::readAt)
    }
    val local = app.contentResolver.openFileDescriptor(uri, "r", signal) ?: throw IOException()
    try {
        val stat = Os.fstat(local.fileDescriptor)
        if (!OsConstants.S_ISREG(stat.st_mode)) throw IOException()
        return MediaInput(stat.st_size, local) { position, bytes, offset, length ->
            Os.pread(local.fileDescriptor, bytes, offset, length, position)
        }
    } catch (error: Throwable) {
        local.close()
        throw error
    }
}

/**
 * Each accepted open has its own cursor-free handle and is tied to one in-memory capability.
 * Even local files use a proxy. No physical pathname or reusable underlying FD crosses processes.
 */
class ReadOnlyMediaProvider : ContentProvider() {
    override fun onCreate() = true

    private fun access(uri: Uri): MediaAccess? = try {
        OpenMediaGrant.resolve(requireNotNull(context), uri, callingPackage)
    } catch (_: RuntimeException) {
        null
    }

    override fun getType(uri: Uri): String? = access(uri)?.media?.mime

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor {
        val media = access(uri)?.media ?: throw SecurityException()
        val fields = linkedMapOf<String, Any?>(
            OpenableColumns.DISPLAY_NAME to media.displayName,
            OpenableColumns.SIZE to media.size.takeIf { it > 0L },
            MediaStore.MediaColumns.MIME_TYPE to media.mime,
        )
        val names = projection?.asSequence()?.filter { it in fields }?.distinct()?.toList()
            ?: fields.keys.toList()
        return MatrixCursor(names.toTypedArray(), 1).apply {
            addRow(names.map { fields[it] })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = openFile(uri, mode, null)

    override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        signal?.throwIfCanceled()
        val session = access(uri) ?: throw FileNotFoundException()
        val slot = session.reserve(mode, SystemClock.elapsedRealtime()) ?: throw FileNotFoundException()
        val identity = Binder.clearCallingIdentity()
        var delivered = false
        try {
            signal?.setOnCancelListener { slot.close() }
            signal?.throwIfCanceled()
            val app = requireNotNull(context).applicationContext
            val storage = app.getSystemService(StorageManager::class.java) ?: throw IOException()
            val proxy = MediaProxy(app, session.media, slot, signal)
            val fd = storage.openProxyFileDescriptor(
                ParcelFileDescriptor.MODE_READ_ONLY, proxy, ProxyWorkers.next(),
            )
            if (!slot.active(SystemClock.elapsedRealtime())) {
                fd.close()
                signal?.throwIfCanceled()
                throw IOException()
            }
            delivered = true
            return fd
        } catch (cancelled: OperationCanceledException) {
            throw cancelled
        } catch (_: Exception) {
            throw FileNotFoundException()
        } finally {
            if (!delivered) slot.close()
            Binder.restoreCallingIdentity(identity)
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri = throw SecurityException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw SecurityException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw SecurityException()
}

/** Bounded even if a viewer keeps stale descriptors after several launches. */
private object ProxyWorkers {
    private val workers = List(4) { Handler(HandlerThread("OpenMedia-$it").apply { start() }.looper) }
    private val index = AtomicInteger()
    fun next(): Handler = workers[index.getAndIncrement() and 3]
}

private class MediaProxy(
    private val app: Context,
    private val media: SharedMedia,
    private val slot: MediaAccess.Slot,
    private val signal: CancellationSignal?,
) : ProxyFileDescriptorCallback() {
    private fun active() = slot.active(SystemClock.elapsedRealtime()) && signal?.isCanceled != true

    private fun reader() = slot.reader(SystemClock::elapsedRealtime) { media.connect(app, signal) }

    private inline fun <T> guarded(operation: () -> T): T {
        if (!active()) throw ErrnoException("read", OsConstants.EBADF)
        return try {
            operation()
        } catch (_: Exception) {
            throw ErrnoException("read", OsConstants.EIO)
        }
    }

    override fun onGetSize(): Long = guarded {
        media.size.takeIf { it > 0 } ?: reader().size
    }

    override fun onRead(offset: Long, size: Int, data: ByteArray): Int = guarded {
        reader().read(offset, size, data, ::active)
    }

    override fun onWrite(offset: Long, size: Int, data: ByteArray): Int =
        throw ErrnoException("write", OsConstants.EBADF)

    override fun onRelease() {
        slot.close()
    }
}
