package org.quiettv.launcher.channels

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.database.Cursor
import android.media.tv.TvContract.BaseTvColumns
import android.media.tv.TvContract.Channels
import android.media.tv.TvContract.PreviewPrograms
import android.net.Uri
import android.os.CancellationSignal
import android.provider.BaseColumns
import androidx.core.net.toUri
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Collection and permission prompts belong to the visible home screen. */
class ChannelProvider(context: Context) {
    private val app = context.applicationContext
    private val resolver = app.contentResolver
    private val pm = app.packageManager

    fun observe(): Flow<Unit> = callbackFlow {
        val observer = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) { trySend(Unit) }
        }
        try {
            for (uri in listOf(Channels.CONTENT_URI, PreviewPrograms.CONTENT_URI)) {
                try {
                    resolver.registerContentObserver(uri, true, observer)
                } catch (_: RuntimeException) {
                    // A missing vendor endpoint can still leave the other table usable.
                }
            }
            trySend(Unit)
            awaitClose()
        } finally {
            try { resolver.unregisterContentObserver(observer) } catch (_: RuntimeException) { }
        }
    }.conflate().flowOn(Dispatchers.IO)

    /** No selection or sort arguments. Some TV providers forbid them for a regular app. */
    @Throws(SecurityException::class)
    suspend fun read(titlesOnly: Boolean = false): List<AppChannel> = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val signal = CancellationSignal()
            continuation.invokeOnCancellation { signal.cancel() }
            val rows = ChannelRows(::appLabel)
            try {
                query(Channels.CONTENT_URI, channels, signal) { cursor ->
                    if (cursor.text(2) == Channels.TYPE_PREVIEW) {
                        rows.channel(cursor.getLong(0), cursor.text(1), Channels.TYPE_PREVIEW, cursor.text(3), cursor.text(4))
                    }
                }
                signal.throwIfCanceled()
                if (titlesOnly) {
                    if (continuation.isActive) continuation.resume(rows.result())
                    return@suspendCancellableCoroutine
                }
                val program: (Cursor) -> Unit = { cursor ->
                    rows.program(
                        cursor.getLong(0), cursor.getLong(1), cursor.text(2), cursor.text(3),
                        cursor.text(4), cursor.getLong(5),
                        cursor.optionalText(6), cursor.optionalText(7),
                    )
                }
                if (!query(PreviewPrograms.CONTENT_URI, withArtwork, signal, program)) {
                    // A vendor provider may reject the optional image columns. Keep text-only cards.
                    query(PreviewPrograms.CONTENT_URI, programs, signal, program)
                }
                if (continuation.isActive) continuation.resume(rows.result())
            } catch (denied: SecurityException) {
                if (continuation.isActive) continuation.resumeWithException(denied)
            } catch (_: RuntimeException) {
                if (continuation.isActive) continuation.resume(emptyList())
            }
        }
    }

    private fun Cursor.text(index: Int): String = getString(index).orEmpty()

    private fun Cursor.optionalText(index: Int): String? =
        if (index < columnCount && getType(index) == Cursor.FIELD_TYPE_STRING) getString(index) else null

    private inline fun query(
        uri: Uri, columns: Array<String>, signal: CancellationSignal, row: (Cursor) -> Unit,
    ): Boolean {
        try {
            val result = resolver.query(uri, columns, null, null, null, signal) ?: return false
            result.use { cursor ->
                while (cursor.moveToNext()) {
                    signal.throwIfCanceled()
                    try {
                        row(cursor)
                    } catch (denied: SecurityException) {
                        throw denied
                    } catch (_: RuntimeException) {
                        // One malformed program must not hide another publisher's channels.
                    }
                }
            }
            return true
        } catch (denied: SecurityException) {
            throw denied
        } catch (_: RuntimeException) {
            signal.throwIfCanceled()
            // Keep the channels, even when programs are temporarily unavailable.
            return false
        }
    }

    @Suppress("DEPRECATION")
    private fun appLabel(owner: String): String? = try {
        pm.getApplicationLabel(pm.getApplicationInfo(owner, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    /** Recheck the installed activity at click time. No chooser, fallback browser or grants. */
    @Suppress("DEPRECATION")
    fun open(card: ChannelCard): Boolean {
        val owner = card.sourcePackage
        val link = ChannelLink.parse(owner, card.dataUri) ?: return false
        if (link.data != card.dataUri || link.activity.isNotEmpty()) return false
        val requested = card.activityName
        return try {
            val view = Intent(Intent.ACTION_VIEW, link.data.toUri()).setPackage(owner)
            val activity: ActivityInfo = if (requested.isEmpty()) {
                pm.resolveActivity(view, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo ?: return false
            } else {
                if (!ChannelLink.validActivity(requested)) return false
                pm.getActivityInfo(ComponentName(owner, requested), 0)
            }
            if (activity.packageName != owner || activity.applicationInfo.packageName != owner ||
                (requested.isNotEmpty() && requested != activity.name) ||
                !activity.exported || !activity.enabled || !activity.applicationInfo.enabled ||
                !activity.permission.isNullOrEmpty()
            ) return false
            view.component = ComponentName(owner, activity.name)
            app.startActivity(view.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    private companion object {
        val channels = arrayOf(
            BaseColumns._ID, BaseTvColumns.COLUMN_PACKAGE_NAME, Channels.COLUMN_TYPE,
            Channels.COLUMN_DISPLAY_NAME, Channels.COLUMN_INTERNAL_PROVIDER_ID,
        )
        val programs = arrayOf(
            BaseColumns._ID, PreviewPrograms.COLUMN_CHANNEL_ID, BaseTvColumns.COLUMN_PACKAGE_NAME,
            PreviewPrograms.COLUMN_TITLE, PreviewPrograms.COLUMN_INTENT_URI, PreviewPrograms.COLUMN_WEIGHT,
        )
        val withArtwork = programs + arrayOf(
            PreviewPrograms.COLUMN_THUMBNAIL_URI, PreviewPrograms.COLUMN_POSTER_ART_URI,
        )
    }
}
