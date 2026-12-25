package org.quiettv.launcher.channels

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

private val packageName = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z][a-zA-Z0-9_]*)+")
internal fun validPackage(value: String) = value.length in 3..255 && packageName.matches(value)

/**
 * Accept a narrow subset of Intent.toUri. Never deserialize or forward a publisher's Intent.
 * Only an ACTION_VIEW destination and an optional component in the publishing package survive.
 */
internal class ChannelLink private constructor(val data: String, val activity: String) {
    companion object {
        private const val MARKER = "#Intent;"
        private val component = Regex("[A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)+")
        private val extra = Regex("[SBbcdfils]\\..+")
        private val blocked = setOf(
            "intent", "android-app", "android.resource", "resource", "file", "content", "data", "javascript",
            "blob", "about", "package", "market", "ftp", "smb", "smbqt", "tel", "sms", "smsto", "mailto",
            "geo", "http", "jar", "assets", "asset", "settings",
        )
        private val encodedControl = Regex("(?i)%(?:0[0-9a-f]|1[0-9a-f]|7f|5c)")

        fun validActivity(name: String) = name.length <= 512 && component.matches(name)

        fun parse(owner: String, raw: String): ChannelLink? {
            if (!validPackage(owner) || raw.length !in 1..16_384 || raw.any { it.isISOControl() || it == '\\' }) {
                return null
            }
            val marker = raw.indexOf(MARKER)
            if (marker == -1) return checked(raw, "")
            if (!raw.endsWith(";end") || marker != raw.lastIndexOf(MARKER)) return null
            val prefix = raw.substring(0, marker)
            var activity = ""
            var scheme: String? = null
            val seen = hashSetOf<String>()
            val fields = raw.substring(marker + MARKER.length).removeSuffix("end").removeSuffix(";")
            if (fields.isNotEmpty()) for (field in fields.split(';')) {
                val name = field.substringBefore('=')
                if ('=' !in field || name.isEmpty()) return null
                // Typed extras (including a browser fallback) are never forwarded.
                if (extra.matches(name)) continue
                if (name != "category" && !seen.add(name)) return null
                val value = try {
                    URLDecoder.decode(field.substringAfter('=').replace("+", "%2B"), "UTF-8")
                } catch (_: IllegalArgumentException) {
                    return null
                }
                when (name) {
                    "action" -> if (value != "android.intent.action.VIEW") return null
                    "package" -> if (value != owner) return null
                    "component" -> {
                        if (value.substringBefore('/') != owner || '/' !in value) return null
                        val cls = value.substringAfter('/')
                        activity = if (cls.startsWith('.')) owner + cls else cls
                        if (!validActivity(activity)) return null
                    }
                    "scheme" -> {
                        if (!value.matches(Regex("[A-Za-z][A-Za-z0-9+.\\-]{0,62}"))) return null
                        scheme = value
                    }
                    "category" -> Unit // Do not import categories from another application.
                    "launchFlags" -> {
                        val flags = if (value.startsWith("0x", true)) value.drop(2).toLongOrNull(16)
                            else value.toLongOrNull()
                        // Reject read, write, persistable or prefix URI grants. Drop all other flags.
                        if (flags == null || flags !in 0L..0xffff_ffffL || flags and 0xc3L != 0L) return null
                    }
                    else -> return null // Includes selectors, MIME types and unsupported fields.
                }
            }
            val data = if (prefix.startsWith("intent:")) {
                (scheme ?: return null) + ":" + prefix.removePrefix("intent:")
            } else {
                if (scheme != null) return null
                prefix
            }
            return checked(data, activity)
        }

        private fun checked(value: String, activity: String): ChannelLink? {
            if (encodedControl.containsMatchIn(value)) return null
            val uri = try { URI(value) } catch (_: URISyntaxException) { return null }
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme in blocked || scheme.length !in 2..63 || uri.rawUserInfo != null) return null
            if (scheme == "https") {
                if (uri.host.isNullOrBlank() || (uri.port != -1 && uri.port !in 1..65535)) return null
            } else if (uri.isOpaque) {
                if (uri.rawSchemeSpecificPart.isNullOrBlank() || ':' in uri.rawSchemeSpecificPart.substringBefore('?')) {
                    return null
                }
            } else {
                val authority = uri.rawAuthority
                if (authority == null && uri.rawPath.isNullOrBlank()) return null
                if (authority != null && ('@' in authority || '%' in authority)) return null
            }
            return ChannelLink(value, activity)
        }
    }
}
