package org.quiettv.launcher.iptv

import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URISyntaxException
import org.quiettv.launcher.channels.ChannelArtwork
import org.quiettv.launcher.thumbnails.HttpsAddresses

/** A public URL never grants access to the LAN, even through redirects, sub-playlists or DNS. */
internal class IptvPolicy(val allowedOrigin: String?, val httpAllowed: Boolean) {
    fun originFor(uri: URI): String? = allowedOrigin?.takeIf { it == origin(uri) }

    fun permits(uri: URI): Boolean {
        if (uri.host == null) return false
        if (!uri.scheme.equals("https", true) && !(httpAllowed && uri.scheme.equals("http", true))) return false
        val ip = literal(uri.host) ?: return ChannelArtwork.publicName(uri.host)
        return HttpsAddresses.allowed(ip) || lan(ip) && allowedOrigin == origin(uri)
    }

    fun resolve(base: URI, link: String): URI? {
        val relative = parse(link) ?: return null
        if (link.startsWith("///")) return null
        val resolved = try {
            if (link.startsWith('?')) URI(base.toASCIIString().substringBefore('?') + link)
            else base.resolve(relative)
        } catch (_: Exception) {
            return null
        }
        val checked = absolute(resolved.toASCIIString()) ?: return null
        if (base.scheme.equals("https", true) && !checked.scheme.equals("https", true)) return null
        return checked.takeIf(::permits)
    }

    fun require(raw: String): URI = absolute(raw)?.takeIf(::permits) ?: invalidIptv()

    companion object {
        private val encodedControl = Regex("(?i)%(?:0[0-9a-f]|1[0-9a-f]|7f|5c)")
        private val ipv6 = Regex("[0-9a-fA-F:]{2,45}")

        fun start(raw: String): IptvPolicy? {
            val uri = absolute(raw) ?: return null
            val explicitLan = literal(uri.host)?.takeIf(::lan)?.let { origin(uri) }
            return IptvPolicy(explicitLan, uri.scheme.equals("http", true)).takeIf { it.permits(uri) }
        }

        // A public child of a LAN playlist cannot transfer the parent's LAN access to a redirect.
        fun from(channel: IptvChannel): IptvPolicy {
            val initial = start(channel.url) ?: return IptvPolicy(null, false)
            return IptvPolicy(
                initial.allowedOrigin?.takeIf { it == channel.allowedOrigin },
                initial.httpAllowed && channel.httpAllowed,
            )
        }

        private fun parse(raw: String): URI? {
            if (raw.length !in 1..8192 || raw.any { it <= ' ' || it.isISOControl() || it == '\\' } ||
                encodedControl.containsMatchIn(raw)
            ) return null
            return try {
                URI(raw).takeIf { !it.isOpaque && it.rawUserInfo == null && it.rawFragment == null }
            } catch (_: URISyntaxException) {
                null
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        private fun absolute(raw: String): URI? {
            val uri = parse(raw) ?: return null
            val host = uri.host ?: return null
            if (!uri.scheme.equals("http", true) && !uri.scheme.equals("https", true)) return null
            if (uri.port != -1 && uri.port !in 1..65535) return null
            val authority = if (uri.port == -1) host else host + ":" + uri.port
            if (!uri.rawAuthority.equals(authority, true)) return null
            if (!ChannelArtwork.publicName(host) && literal(host) == null) return null
            return uri.takeIf { it.toASCIIString().length <= 8192 }
        }

        fun port(uri: URI) = if (uri.port >= 0) uri.port else if (uri.scheme.equals("https", true)) 443 else 80

        private fun origin(uri: URI) = uri.scheme.lowercase() + "://" + uri.host.lowercase() + ":" + port(uri)

        /** Never call a resolver for a non-literal name here. */
        fun literal(host: String): InetAddress? {
            val value = host.removeSurrounding("[", "]")
            if (':' in value && ipv6.matches(value)) {
                return try { InetAddress.getByName(value) as? Inet6Address } catch (_: Exception) { null }
            }
            if (value.length !in 7..15 || value.any { it != '.' && it !in '0'..'9' }) return null
            val parts = value.split('.')
            if (parts.size != 4) return null
            val bytes = ByteArray(4)
            for ((i, part) in parts.withIndex()) {
                val n = part.toIntOrNull() ?: return null
                if (n !in 0..255 || n.toString() != part) return null
                bytes[i] = n.toByte()
            }
            return InetAddress.getByAddress(bytes)
        }

        private fun lan(address: InetAddress): Boolean {
            val bytes = address.address
            val a = bytes[0].toInt() and 255
            val b = bytes[1].toInt() and 255
            return if (bytes.size == 16) a == 0xfc || a == 0xfd
                else a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168
        }
    }
}
