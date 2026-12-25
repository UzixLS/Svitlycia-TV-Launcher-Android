package org.quiettv.launcher.backup

import org.quiettv.launcher.prefs.Preferences
import org.quiettv.launcher.prefs.SectionSettings
import org.quiettv.launcher.favorites.FavoriteLink
import org.quiettv.launcher.favorites.fingerprint
import org.quiettv.launcher.favorites.sourceId

internal data class BackupSummary(
    val favorites: Int, val shortcuts: Int, val shares: Int, val playlists: Int,
    val channels: Int, val wallpaper: Boolean, val missingApps: Int,
    val missingChannels: Int, val missingDrives: Int, val missingPermissions: Int,
)

internal class MappedProfile(val preferences: Preferences, val summary: BackupSummary)

/** Only publisher-owned IDs are portable. A numeric TV Provider row may belong to
 * another channel on the destination. Match such rows by publisher and a unique
 * title on both sides, or ask the owner to choose the channel again. */
internal fun mapProfile(
    data: BackupData,
    channelNames: Map<String, String>,
    apps: Set<String>,
    drives: Set<String>,
    missingPermissions: Int,
): MappedProfile {
    val source = data.preferences
    val sections = source.sections
    val keys = (sections.order + sections.views.keys + sections.thumbnails + sections.limits.keys + source.channels).toSet()
    val destination = mutableMapOf<String, String?>()
    fun owner(id: String) = id.removePrefix("channel:").substringBefore(':')
    for (id in keys.filter { it.startsWith("channel:") && ":row:" in it }) {
        val label = data.channelNames[id]
        fun matches(item: Map.Entry<String, String>): Boolean =
            label != null && item.value == label && owner(item.key) == owner(id)
        destination[id] = if (label.isNullOrBlank() || data.channelNames.entries.count(::matches) != 1) null
            else channelNames.entries.singleOrNull(::matches)?.key
    }
    fun mapId(key: String) = if (key in destination) destination[key] else key
    val channelKeys = source.channels.mapNotNullTo(linkedSetOf(), ::mapId)
    val missingChannels = source.channels.count { id -> mapId(id) !in channelNames }
    val volumes = (keys + source.hiddenVolumes).filter { it.startsWith("usb:") }.mapTo(mutableSetOf(), ::sourceId)
    val mounted = drives.mapTo(hashSetOf(), ::sourceId)
    // Keep an unresolved numeric row inert, including if the old number is later recycled.
    val replacements = destination.entries.associate { (old, next) ->
        sourceId(old) to (next?.let(::sourceId) ?: "feed:" + fingerprint("unresolved", old))
    }
    fun remap(link: FavoriteLink): FavoriteLink {
        if (link.source.startsWith("usb:")) volumes.add(link.source)
        val next = replacements[link.source] ?: return link
        return link.copy(source = next)
    }
    val favorites = source.favoriteLinks.mapValues { (_, link) -> remap(link) }
    val profile = source.copy(
        favorites = source.favorites.map { favorites[it]?.id ?: it }.distinct(),
        favoriteLinks = favorites.values.associateBy { it.id },
        hidden = source.hidden.values.map(::remap).associateBy { it.id },
        channels = channelKeys,
        sections = SectionSettings(
            order = sections.order.mapNotNull(::mapId).distinct(),
            views = sections.views.entries.mapNotNull { (key, value) -> mapId(key)?.let { it to value } }.toMap(),
            thumbnails = sections.thumbnails.mapNotNullTo(linkedSetOf(), ::mapId),
            limits = sections.limits.entries.mapNotNull { (key, count) -> mapId(key)?.let { it to count } }.toMap(),
        ),
        photoToken = if (data.wallpaper == null) 0 else System.currentTimeMillis(),
    )
    val components = source.favorites.filterNot { it in source.favoriteLinks } + source.shortcuts.values + source.hiddenApps.keys
    val missingApps = components.toSet().count { it !in apps }
    return MappedProfile(profile, BackupSummary(
        source.favorites.size, source.shortcuts.size, data.networks.size, data.playlists.size,
        source.channels.size, data.wallpaper != null, missingApps, missingChannels,
        volumes.count { it !in mounted }, missingPermissions,
    ))
}
