package org.quiettv.launcher.network

import org.quiettv.launcher.smb.SmbLocation

/** Manual input only. Reject embedded credentials, URL options and traversal. */
internal class NetworkAddress(val host: String, val port: Int, val share: String, val root: String) {
    val label: String get() = root.substringAfterLast('/').ifEmpty { share }
    val endpoint: String get() = (if (':' in host) "[$host]" else host) + if (port == 445) "" else ":$port"

    companion object {
        fun parse(input: String): NetworkAddress? {
            val text = input.trim().replace('\\', '/')
            if (text.isEmpty() || text.length > 2048 || text.any { it.isISOControl() || it in "?#" }) return null
            val path = when {
                text.startsWith("smb://", ignoreCase = true) -> text.drop(6)
                text.startsWith("//") -> text.drop(2)
                else -> text
            }.trimEnd('/')
            val parts = path.split('/')
            if (parts.size < 2 || parts.any { it.isBlank() || it == "." || it == ".." }) return null
            val server = parts.first()
            val host = if (server.startsWith('[')) {
                if (']' !in server) return null
                server.substringBefore(']').drop(1).takeIf { ':' in it && it.all { c -> c in "0123456789abcdefABCDEF:." } }
                    ?: return null
            } else {
                server.substringBefore(':').takeIf {
                    it.isNotBlank() && it.all { c -> c.isLetterOrDigit() || c in "-._" }
                } ?: return null
            }
            val suffix = server.drop(host.length + if (server.startsWith('[')) 2 else 0)
            val port = when {
                suffix.isEmpty() -> 445
                suffix.startsWith(':') && suffix.drop(1).all(Char::isDigit) ->
                    suffix.drop(1).toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
                else -> return null
            }
            if (parts.drop(1).any { it.length > 255 || it.any { c -> c in "<>:\"|*" } }) return null
            return NetworkAddress(host, port, parts[1], parts.drop(2).joinToString("/"))
        }
    }
}

internal class NetworkOptions(val id: String, val label: String, val address: String, val login: String, val guest: Boolean) {
    fun withPassword(password: CharArray): SmbLocation? {
        val link = NetworkAddress.parse(address) ?: return null
        val account = if (guest) "" else login.trim()
        if (!guest && (account.isEmpty() || account.length > 255 || account.any { it.isISOControl() || it == '/' } ||
                account.count { it == '\\' } > 1 || account.startsWith('\\') || account.endsWith('\\'))) return null
        val domain = if ('\\' in account) account.substringBefore('\\') else ""
        return SmbLocation(
            host = link.host, port = link.port, share = link.share, root = link.root,
            username = account.substringAfterLast('\\'), domain = domain,
            password = if (guest) charArrayOf() else password,
        )
    }

    /** Old secrets must never follow an edit to another host or account. */
    fun sameAccount(other: NetworkOptions): Boolean {
        val origin = NetworkAddress.parse(address) ?: return false
        val target = NetworkAddress.parse(other.address) ?: return false
        return !guest && !other.guest && login == other.login && origin.host.equals(target.host, true) &&
            origin.port == target.port
    }
}
