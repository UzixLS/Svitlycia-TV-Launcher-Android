package org.quiettv.launcher.favorites

import java.security.MessageDigest
import java.util.Base64
import org.quiettv.launcher.channels.ChannelCard
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.smb.SmbLocation

enum class FavoriteKind { APP, FOLDER, VIDEO, AUDIO, PHOTO, OTHER, IPTV_CHANNEL, IPTV_GROUP, CARD }
enum class FavoriteState { READY, UNLOADED, OFFLINE }

/** A short-lived UI result. Only members of the current catalogue can become playback targets. */
class FavoriteItem(
    val id: String,
    val title: String,
    val kind: FavoriteKind = FavoriteKind.APP,
    val state: FavoriteState = FavoriteState.READY,
    val app: TvApp? = null,
    val volume: String? = null,
    val entry: Entry? = null,
    val parents: List<String> = emptyList(),
    val siblings: List<Entry> = emptyList(),
    val channel: String? = null,
    val card: ChannelCard? = null,
) {
    val available get() = state != FavoriteState.OFFLINE
}

/** No path, URL, launch Intent, URI grant, network account or Android database row. */
@ConsistentCopyVisibility
data class FavoriteLink internal constructor(
    val kind: FavoriteKind,
    val title: String,
    val sourceTitle: String,
    val source: String,
    val sourceToken: String,
    val target: String,
    val route: List<String> = emptyList(),
) {
    val id: String = "fav:" + fingerprint(kind.name, source, sourceToken, target, *route.toTypedArray())
    override fun toString() = "FavoriteLink($kind)"
}

internal const val MAX_LINKS = 512
internal const val MAX_ROUTE = 64
internal const val MAX_LABEL = 160
internal const val MAX_SOURCE_LABEL = 80

private val opaque = Regex("[A-Za-z0-9_-]{43}")
private val profile = Regex("(smb|iptv):[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}")

internal fun FavoriteLink.valid(): Boolean {
    if (kind == FavoriteKind.APP || !opaque.matches(target) || !opaque.matches(sourceToken)) return false
    if (title.isBlank() || Favorites.safeTitle(title) != title || sourceTitle.length > MAX_SOURCE_LABEL ||
        Favorites.safeTitle(sourceTitle) != sourceTitle
    ) return false
    if (route.size > MAX_ROUTE || route.toSet().size != route.size || route.any { !opaque.matches(it) }) return false
    if (!source.startsWith("smb:") && route.isNotEmpty()) return false
    return when (kind) {
        FavoriteKind.CARD -> source.startsWith("feed:") && opaque.matches(source.removePrefix("feed:"))
        FavoriteKind.IPTV_CHANNEL, FavoriteKind.IPTV_GROUP -> source.startsWith("iptv:") && profile.matches(source)
        else -> if (source.startsWith("smb:")) {
            profile.matches(source) && sourceTitle == "SMB"
        } else source.startsWith("usb:") && opaque.matches(source.removePrefix("usb:"))
    }
}

/** Fixed field boundaries make a sequence of nested names distinct from a single name. */
internal fun fingerprint(vararg fields: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (field in fields) {
        val bytes = field.toByteArray()
        for (shift in 24 downTo 0 step 8) digest.update((bytes.size ushr shift).toByte())
        digest.update(bytes)
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest())
}

internal fun sourceId(raw: String): String = when {
    raw.startsWith("usb:") -> "usb:" + fingerprint(raw)
    raw.startsWith("channel:") -> "feed:" + fingerprint(raw)
    else -> raw
}

internal fun networkToken(location: SmbLocation) = fingerprint(
    "smb", location.host.lowercase(), location.port.toString(), location.share,
    location.root, location.domain, location.username,
)

internal fun playlistToken(url: String) = fingerprint("iptv", url)
