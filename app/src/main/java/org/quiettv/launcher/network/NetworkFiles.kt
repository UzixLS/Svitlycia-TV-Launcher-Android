package org.quiettv.launcher.network

import android.content.Context
import android.net.Uri
import java.io.IOException
import org.quiettv.launcher.smb.SmbFile
import org.quiettv.launcher.smb.SmbTransport

/** Use only the private, previously configured endpoint. Called by background readers. */
@Throws(IOException::class)
internal fun openNetwork(
    context: Context, uri: Uri, byteLimit: ((Long) -> Long)? = null,
): SmbFile {
    val id = uri.authority
    require(uri.scheme == "smbqt" && id != null && uri.encodedAuthority == id && uri.query == null && uri.fragment == null)
    val path = uri.path?.removePrefix("/") ?: throw IOException("Missing media path")
    val profile = try { NetworkStore(context).location(id) } catch (_: Exception) {
        throw IOException("Unable to open network folder")
    }
    return try { SmbTransport.open(profile, path, byteLimit) } finally { profile.password.fill('\u0000') }
}
