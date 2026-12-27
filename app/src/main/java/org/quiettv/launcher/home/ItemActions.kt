package org.quiettv.launcher.home

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import android.text.format.Formatter
import androidx.core.net.toUri
import org.quiettv.launcher.R
import org.quiettv.launcher.channels.AppChannel
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.*
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.openwith.OpenMediaGrant
import org.quiettv.launcher.player.clock
import org.quiettv.launcher.prefs.Preferences

/** Navigation keys can outlive a file or a publisher's program. Keep only a
 * short-lived identity between key-down and tap/hold, never a catalogue tree.
 * If a newer snapshot is waiting for composition, check that source as well. */
internal fun CatalogNavigator.pressIdentity(
    drives: List<Volume>, pendingDrives: List<Volume>? = null, pendingFeeds: List<AppChannel>? = null,
): String? {
    val key = current.value
    val program = structure.program(key)
    if (program != null) {
        fun identity(card: ChannelCard) = fingerprint(key, card.sourcePackage, card.activityName, card.dataUri)
        val pressed = identity(program.card)
        if (pendingFeeds != null) {
            val fresh = pendingFeeds.singleOrNull { it.key == program.channel }?.cards
                ?.singleOrNull { it.key == program.card.key } ?: return null
            if (identity(fresh) != pressed) return null
        }
        return pressed
    }
    val file = structure.file(key) ?: return key // Shortcuts already have content-bound keys.
    val disk = drives.singleOrNull { it.id == file.volume } ?: return null
    fun identity(volume: Volume, entry: Entry) =
        fingerprint(key, volume.sourceToken, entryTarget(volume.id, entry), entry.uri?.toString().orEmpty())
    val pressed = identity(disk, file.entry)
    if (pendingDrives != null) {
        val fresh = pendingDrives.singleOrNull { it.id == file.volume && it.status == VolumeStatus.READY }
            ?: return null
        val entry = fresh.visibleSiblings(file.parents).singleOrNull { it.id == file.entry.id } ?: return null
        if (identity(fresh, entry) != pressed) return null
    }
    return pressed
}

/** The original, live target remains separate from the opaque persisted shortcut. */
internal class ItemActions(
    val item: FavoriteItem, val link: FavoriteLink? = null, val inFavorites: Boolean = false,
    val inHistory: Boolean = false,
) {
    val id get() = item.id
    val isApp get() = item.kind == FavoriteKind.APP
    val title get() = Favorites.safeTitle(item.title).ifBlank { link?.title ?: "…" }
    val playlistId get() = (item.volume ?: link?.source)?.takeIf { it.isPlaylist() }?.removePrefix("iptv:")
    val canSequence: Boolean get() {
        val volume = item.volume ?: return false
        if (!item.available || !volume.isNetworkSection() && !volume.startsWith("usb:")) return false
        if (item.kind !in setOf(FavoriteKind.FOLDER, FavoriteKind.VIDEO, FavoriteKind.AUDIO)) return false
        if (item.state == FavoriteState.UNLOADED) return volume.isNetworkSection() && link != null
        val file = item.entry ?: return false
        return file.live == null && (file.kind == Kind.FOLDER || file.status == VolumeStatus.READY) &&
            (file.kind != Kind.AUDIO || item.siblings.none { it.externalAudio.any { track -> track.id == file.id } })
    }
    val canOpenWith get() = allowsExternalOpen { OpenMediaGrant.mime(it) != null }
    val canLocate get() = inFavorites && when (item.kind) {
        FavoriteKind.VIDEO, FavoriteKind.AUDIO, FavoriteKind.PHOTO, FavoriteKind.OTHER -> true
        FavoriteKind.FOLDER, FavoriteKind.IPTV_CHANNEL, FavoriteKind.IPTV_GROUP ->
            item.parents.isNotEmpty() || link?.route?.isNotEmpty() == true
        else -> false
    }

    /** Deciding which commands to show must not open the file or wake a network share. */
    internal fun allowsExternalOpen(supported: (Entry) -> Boolean): Boolean {
        val kind = when (item.kind) {
            FavoriteKind.VIDEO -> Kind.VIDEO
            FavoriteKind.AUDIO -> Kind.AUDIO
            FavoriteKind.PHOTO -> Kind.PHOTO
            else -> return false
        }
        val volume = item.volume ?: return false
        if (!item.available || !volume.isNetworkSection() && !volume.startsWith("usb:")) return false
        if (inFavorites || inHistory) {
            if (link == null || link.id != id || link.kind != item.kind ||
                link.source != sourceId(volume) || !link.valid()) return false
            // A saved SMB file may be inside a branch which has not been listed yet.
            // The original file is resolved again before any app is offered a read grant.
            if (item.state == FavoriteState.UNLOADED) return volume.isNetworkSection() && item.entry == null
        }
        val file = item.entry ?: return false
        return item.state == FavoriteState.READY && file.kind == kind && file.live == null &&
            file.status == VolumeStatus.READY && supported(file)
    }

    fun source(channels: List<AppChannel>): String {
        if (isApp) return item.app?.id?.substringBefore('/').orEmpty()
        if (item.channel != null) {
            val label = channels.firstOrNull { it.key == item.channel }?.title.orEmpty()
            return Favorites.safeTitle(label)
        }
        return link?.sourceTitle.orEmpty()
    }

    fun pin(p: Preferences): Preferences = when {
        id in p.favorites -> p.removeFavorite(id)
        item.app != null -> p.toggleFavorite(item.app.id)
        link != null -> p.toggleFavorite(link)
        else -> p
    }

    fun hide(p: Preferences): Preferences = when {
        item.app != null -> p.hide(item.app)
        link != null -> p.hide(link)
        else -> p
    }

    fun info(context: Context, channels: List<AppChannel>): String {
        val lines = mutableListOf(context.getString(item.kind.description()))
        source(channels).takeIf { it.isNotBlank() }?.let(lines::add)
        if (!item.available) lines += context.getString(R.string.favorite_unavailable)
        val app = item.app
        if (app != null) {
            val pkg = ComponentName.unflattenFromString(app.id)?.packageName
            if (pkg != null) runCatching {
                val version = Favorites.safeTitle(context.packageManager.getPackageInfo(pkg, 0).versionName.orEmpty())
                if (version.isNotBlank()) lines += context.getString(R.string.action_version, version)
            }
        }
        val entry = item.entry
        if (entry != null) {
            if (entry.kind == Kind.FOLDER && entry.status == VolumeStatus.READY) {
                lines += context.getString(R.string.action_contents, entry.children.size)
            }
            if (entry.size > 0) lines += context.getString(
                R.string.action_filesize, Formatter.formatFileSize(context, entry.size),
            )
            if (entry.durationMs > 0) lines += context.getString(R.string.action_length, clock(entry.durationMs))
            if (entry.externalAudio.isNotEmpty()) lines += context.getString(R.string.action_voice, entry.externalAudio.size)
        }
        return lines.joinToString("\n")
    }
}

internal fun FavoriteKind.description(): Int = when (this) {
    FavoriteKind.APP -> R.string.action_application
    FavoriteKind.CARD -> R.string.action_card
    FavoriteKind.FOLDER -> R.string.action_directory
    FavoriteKind.VIDEO -> R.string.show_video
    FavoriteKind.AUDIO -> R.string.show_audio
    FavoriteKind.PHOTO -> R.string.show_photo
    FavoriteKind.OTHER -> R.string.action_file
    FavoriteKind.IPTV_CHANNEL -> R.string.action_channel
    FavoriteKind.IPTV_GROUP -> R.string.action_group
}

internal fun openAppDetails(context: Context, app: TvApp): Boolean {
    val component = ComponentName.unflattenFromString(app.id) ?: return false
    return runCatching {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${component.packageName}".toUri()))
        true
    }.getOrDefault(false)
}

/** Called only at the long-press threshold. Never resolve a provider URL or open a file to show a menu. */
internal fun Sections.actions(
    key: String, p: Preferences, drives: List<Volume>, channels: List<AppChannel>,
): ItemActions? {
    favorite(key)?.let { return ItemActions(it, p.favoriteLinks[it.id], true) }
    program(key)?.let { tile ->
        val title = channels.firstOrNull { it.key == tile.channel }?.title.orEmpty()
        val link = Favorites.card(tile.channel, tile.card, title)
        val item = FavoriteItem(link?.id ?: key, tile.title, FavoriteKind.CARD, channel = tile.channel, card = tile.card)
        return ItemActions(item, link)
    }
    val file = file(key)?.takeIf { !it.close && it.status == null } ?: return null
    val drive = drives.firstOrNull { it.id == file.volume } ?: return null
    val link = Favorites.entry(drive, file.entry)
    val kind = link?.kind ?: FavoriteKind.valueOf(file.entry.kind.name)
    return ItemActions(
        FavoriteItem(link?.id ?: key, file.title, kind, volume = file.volume,
            entry = file.entry, parents = file.parents, siblings = file.siblings),
        link,
    )
}
