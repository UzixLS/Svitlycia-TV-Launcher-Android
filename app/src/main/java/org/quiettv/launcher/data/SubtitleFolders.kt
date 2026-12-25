package org.quiettv.launcher.data

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

internal data class FolderCaption(val directory: String, val name: String, val size: Long, val uri: Uri)

private const val EXTERNAL_STORAGE = "com.android.externalstorage.documents"
private val diskUuid = Regex("(?i)(?:[a-f0-9]{4}-[a-f0-9]{4}|[a-f0-9]{16}|[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12})")
private fun validName(name: String) = name.isNotEmpty() && name != "." && name != ".." &&
    '/' !in name && '\\' !in name && '\u0000' !in name

/** Only Android's ExternalStorageProvider has this particular removable-disk ID convention. */
internal data class SubtitlePath(val uuid: String, val directory: String) {
    val diskId get() = "usb:$uuid"
}

internal fun subtitlePath(documentId: String): SubtitlePath? {
    val split = documentId.indexOf(':')
    if (split <= 0) return null
    val uuid = documentId.substring(0, split)
    if (!diskUuid.matches(uuid)) return null
    val directory = documentId.substring(split + 1)
    if (directory.isNotEmpty() && !directory.split('/').all(::validName)) return null
    return SubtitlePath(uuid.lowercase(Locale.ROOT), directory)
}

internal fun subtitleTree(uri: Uri): SubtitlePath? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != EXTERNAL_STORAGE ||
        uri.query != null || uri.fragment != null || !DocumentsContract.isTreeUri(uri) ||
        uri.pathSegments.size != 2) return null
    return subtitlePath(DocumentsContract.getTreeDocumentId(uri))
}

internal data class SubtitleFolder(val uri: Uri, val path: SubtitlePath)

/** Queue all explicit roots before descending, so an overlapping grant gets its own two levels. */
internal class SubtitleWalk(private val diskId: String, roots: Collection<String>) {
    class Folder(val root: String, val id: String, val directory: String, val depth: Int)

    private val pending = ArrayDeque<Folder>()
    private val directories = hashSetOf<String>()
    private val files = hashSetOf<String>()

    init {
        for (root in roots) {
            val parsed = subtitlePath(root) ?: continue
            if (parsed.diskId == diskId && directories.add(parsed.directory)) {
                pending.addLast(Folder(root, root, parsed.directory, 0))
            }
        }
    }

    fun next(): Folder? = pending.removeFirstOrNull()

    /** Return true only for a usable caption directly inside this exact directory. */
    fun accept(parent: Folder, id: String, name: String, folder: Boolean, size: Long): Boolean {
        if (!validName(name)) return false
        if (folder && parent.depth >= 2) return false
        if (!folder && (size !in 1..16_777_216L || !Companions.isText(name))) return false
        val path = subtitlePath(id) ?: return false
        if (path.diskId != diskId) return false
        val expected = if (parent.directory.isEmpty()) name else parent.directory + "/" + name
        if (path.directory != expected) return false
        if (!folder) return files.add(expected)
        if (directories.add(expected)) pending.addLast(Folder(parent.root, id, expected, parent.depth + 1))
        return false
    }
}

/** Android's persisted read grants are the only source of truth, including unplugged disks. */
internal class SubtitleFolders(private val resolver: ContentResolver) {
    private fun grants(): List<SubtitleFolder> = resolver.persistedUriPermissions.mapNotNull { permission ->
        if (!permission.isReadPermission) return@mapNotNull null
        val path = subtitleTree(permission.uri) ?: return@mapNotNull null
        SubtitleFolder(permission.uri, path)
    }

    suspend fun connected(): List<SubtitleFolder>? = withContext(Dispatchers.IO) {
        try {
            grants().sortedWith(compareBy({ it.path.uuid }, { it.path.directory }))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            null
        }
    }

    suspend fun connect(uri: Uri): Boolean = withContext(Dispatchers.IO) {
        if (subtitleTree(uri) == null) return@withContext false
        try {
            resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    suspend fun disconnect(folder: SubtitleFolder): Boolean = withContext(Dispatchers.IO) {
        try {
            if (folder in grants()) {
                resolver.releasePersistableUriPermission(folder.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            folder !in grants()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            false
        }
    }

    suspend fun read(disk: MountedDisk): List<FolderCaption> = withContext(Dispatchers.IO) {
        val folders = connected().orEmpty().filter { it.path.diskId == disk.id }
        if (folders.isEmpty()) return@withContext emptyList()
        val roots = folders.associate { DocumentsContract.getTreeDocumentId(it.uri) to it.uri }
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            try {
                continuation.resume(scan(disk.id, roots, signal))
            } catch (error: Exception) {
                continuation.resumeWithException(error)
            }
        }
    }

    private fun scan(diskId: String, roots: Map<String, Uri>, signal: CancellationSignal): List<FolderCaption> {
        val found = mutableListOf<FolderCaption>()
        val walk = SubtitleWalk(diskId, roots.keys)
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE)
        while (true) {
            signal.throwIfCanceled()
            val parent = walk.next() ?: break
            val tree = roots.getValue(parent.root)
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent.id)
            try {
                resolver.query(children, columns, null, null, null, signal)?.use { cursor ->
                    while (cursor.moveToNext()) {
                        signal.throwIfCanceled()
                        val id = cursor.getString(0) ?: continue
                        val name = cursor.getString(1) ?: continue
                        val folder = cursor.getString(2) == Document.MIME_TYPE_DIR
                        val size = if (cursor.isNull(3)) 0 else cursor.getLong(3)
                        if (walk.accept(parent, id, name, folder, size)) {
                            val uri = DocumentsContract.buildDocumentUriUsingTree(tree, id)
                            found.add(FolderCaption(parent.directory, name, size, uri))
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: RuntimeException) {
                // A disconnected directory or a revoked grant must not hide another folder.
                signal.throwIfCanceled()
            }
        }
        return found
    }
}
