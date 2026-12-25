package org.quiettv.launcher.channels

import java.net.URI
import java.net.URISyntaxException
import java.security.MessageDigest
import java.util.Base64

/** Syntax checks only. Reading the TV catalogue must never perform DNS or open a provider. */
internal object ChannelArtwork {
    private val domainLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val provider = Regex("[A-Za-z0-9_.-]{1,253}")
    private val resource = Regex("/(?:[1-9][0-9]{0,9}|(?:drawable|mipmap|raw)/[a-zA-Z0-9_]+)")
    private val encodedControl = Regex("(?i)%(?:0[0-9a-f]|1[0-9a-f]|7f|5c)")
    private val localDomains = setOf(
        "local", "localhost", "localdomain", "lan", "home", "corp", "intranet", "internal",
        "private", "invalid", "test", "example", "onion", "arpa", "alt",
    )

    fun publicName(host: String): Boolean {
        if (host.length !in 3..253) return false
        val parts = host.lowercase().split('.')
        val tld = parts.last()
        return parts.size >= 2 && parts.all(domainLabel::matches) &&
            (tld.startsWith("xn--") || tld.length >= 2 && tld.all { it in 'a'..'z' }) &&
            tld !in localDomains
    }

    private fun parse(raw: String): URI? {
        if (raw.length !in 1..8192 || raw.any { it <= ' ' || it.isISOControl() || it == '\\' } ||
            encodedControl.containsMatchIn(raw)
        ) return null
        return try {
            URI(raw).takeIf { it.rawUserInfo == null && it.rawFragment == null && !it.isOpaque }
        } catch (_: URISyntaxException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    private fun https(uri: URI): Boolean {
        val host = uri.host ?: return false
        return uri.scheme.equals("https", true) && publicName(host) &&
            (uri.rawAuthority.equals(host, true) || uri.rawAuthority.equals(host + ":443", true))
    }

    fun https(raw: String): URI? = parse(raw)?.takeIf { https(it) }

    fun redirect(from: URI, location: String): URI? {
        val ref = parse(location) ?: return null
        if (!https(from) || location.startsWith("///")) return null
        val resolved = if (location.startsWith("?")) {
            from.toASCIIString().substringBefore('?') + location
        } else {
            from.resolve(ref).toASCIIString()
        }
        return https(resolved)
    }

    fun validated(owner: String, raw: String?): String {
        if (!validPackage(owner) || raw.isNullOrBlank()) return ""
        val uri = parse(raw) ?: return ""
        val authority = uri.rawAuthority ?: return ""
        val valid = when (uri.scheme) {
            "content" -> provider.matches(authority) && !uri.rawPath.isNullOrBlank()
            "android.resource" -> authority == owner && uri.rawQuery == null && resource.matches(uri.rawPath.orEmpty())
            else -> https(uri)
        }
        return if (valid) raw else ""
    }

    fun candidates(card: ChannelCard, poster: Boolean): List<String> {
        val images = if (poster) listOf(card.posterArtUri, card.thumbnailUri)
            else listOf(card.thumbnailUri, card.posterArtUri)
        return images.distinct().map { validated(card.sourcePackage, it) }.filter { it.isNotEmpty() }
    }

    /** Opaque RAM cache identity. Never retain signed image URLs in UI keys or diagnostics. */
    fun cacheKey(owner: String, thumbnail: String, poster: String): String {
        if (thumbnail.isEmpty() && poster.isEmpty()) return ""
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(owner.toByteArray())
        digest.update(0.toByte())
        digest.update(thumbnail.toByteArray())
        digest.update(0.toByte())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest(poster.toByteArray()))
    }
}
