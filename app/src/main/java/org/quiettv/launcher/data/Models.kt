package org.quiettv.launcher.data

import android.graphics.Bitmap
import android.net.Uri
import kotlinx.coroutines.flow.Flow
import org.quiettv.launcher.favorites.fileTargetOf

/** The declaration order is also the default order within a directory. */
enum class Kind { FOLDER, VIDEO, PHOTO, AUDIO, OTHER }

data class Entry(
    val id: String,
    val title: String,
    val kind: Kind,
    val uri: Uri? = null,
    val durationMs: Long = 0,
    val modified: Long = 0,
    val size: Long = 0,
    val children: List<Entry> = emptyList(),
    val externalAudio: List<Entry> = emptyList(),
    val externalText: List<Entry> = emptyList(),
    val offsetMs: Long = 0,
    val status: VolumeStatus = VolumeStatus.READY,
    val live: org.quiettv.launcher.iptv.LiveChannel? = null,
) {
    // Keep only the derived file token. As a class body property it is never carried over by copy().
    @Volatile private var cachedTarget: String? = null

    internal fun fileTarget(): String =
        cachedTarget ?: fileTargetOf(this).also { cachedTarget = it }
}

enum class VolumeStatus { READY, SCANNING, EMPTY, NO_ACCESS, ERROR }

data class Volume(
    val id: String,
    val title: String,
    val status: VolumeStatus,
    val entries: List<Entry> = emptyList(),
    /** Endpoint identity for saved links. Never an address or credential. */
    val sourceToken: String = "",
)

interface CatalogSource {
    /** Each source owns its volume ID namespace. Entry IDs are relative to the volume. */
    fun volumes(showOther: Boolean): Flow<List<Volume>>
}

data class TvApp(val id: String, val title: String, val icon: Bitmap)

data class NowPlaying(
    val title: String,
    val artist: String,
    val playing: Boolean,
    val previous: (() -> Unit)?,
    val toggle: (() -> Unit)?,
    val next: (() -> Unit)?,
    val source: android.media.session.MediaSession.Token? = null,
)
