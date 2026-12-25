package org.quiettv.launcher.smb

import java.io.Closeable
import java.io.IOException

/** Owned by the caller. Never put the endpoint or its credentials in an Entry or URI. */
internal class SmbLocation(
    val host: String,
    val share: String,
    val root: String = "",
    val port: Int = 445,
    val username: String = "",
    val password: CharArray = charArrayOf(),
    val domain: String = "",
)

internal enum class SmbError { INVALID, AUTH, NOT_FOUND, NETWORK, TIMEOUT, IO }

/** SMB exceptions can contain a hostname, UNC path or account. Do not retain the cause. */
internal class SmbException(val reason: SmbError) : IOException(reason.name)

internal interface SmbFile : Closeable {
    val size: Long
    @Throws(IOException::class)
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int
}

internal fun invalid(): Nothing = throw SmbException(SmbError.INVALID)

internal fun validName(name: String): Boolean =
    name.length in 1..255 && name.isNotBlank() && name.last() !in ". " &&
        name.none { it.isISOControl() || it in "\\/:*?\"<>|" }

/** Paths supplied by the UI are decoded once, relative to the configured share root. */
internal fun checkRelative(path: String) {
    if (path.length > 32_000 || path.isNotEmpty() && path.split('/').any { !validName(it) }) invalid()
}

internal fun SmbLocation.remote(path: String): String {
    checkRelative(path)
    if (!validName(share) || port !in 1..65535 || host.length !in 1..255 ||
        host.any { it.isWhitespace() || it.isISOControl() || it in "\\/@?#*\"<>|[]" } ||
        host.all { it == '.' } ||
        (':' in host && (host.count { it == ':' } < 2 || host.any { it !in "0123456789abcdefABCDEF:." })) ||
        username.any { it.isISOControl() } || domain.any { it.isISOControl() } ||
        (username.isEmpty() && password.isNotEmpty()) || (username.isNotEmpty() && username.isBlank())
    ) invalid()
    val base = root.replace('\\', '/').trim('/')
    checkRelative(base)
    val relative = when {
        base.isEmpty() -> path
        path.isEmpty() -> base
        else -> base + "/" + path
    }
    if (relative.length > 32_000) invalid()
    return relative.replace('/', '\\')
}
