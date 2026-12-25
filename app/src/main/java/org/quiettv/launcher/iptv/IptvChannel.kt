package org.quiettv.launcher.iptv

import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

internal enum class IptvError { INVALID, NETWORK, TOO_LARGE, EMPTY, STORAGE }

internal const val IPTV_SNAPSHOT_LIMIT = 10 * 1024 * 1024

internal fun IptvChannel.snapshotBytes(): Int = listOf(key, title, group, url, logo, allowedOrigin)
    .sumOf { it?.toByteArray()?.size ?: 0 }

internal class IptvException(val reason: IptvError) : IOException(reason.name)

internal data class IptvChannel(
    val key: String,
    val title: String,
    val group: String,
    val logo: String?,
    val url: String,
    val hls: Boolean,
    val allowedOrigin: String? = null,
    val httpAllowed: Boolean = false,
) {
    override fun toString() = "IptvChannel"
}

internal fun iptvId(vararg parts: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        digest.update(part.toByteArray())
        digest.update(0.toByte())
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest())
}

internal fun invalidIptv(): Nothing = throw IptvException(IptvError.INVALID)
internal fun iptvTooLarge(): Nothing = throw IptvException(IptvError.TOO_LARGE)
internal fun iptvUnavailable(): Nothing = throw IptvException(IptvError.NETWORK)
