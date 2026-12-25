package org.quiettv.launcher.backup

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Two private configuration slots. The empty suffix is the original installation.
 * The selector is the only commit point. It changes after every staged store is
 * durable and readable, so a failed import cannot mix two different profiles.
 */
internal object ProfileSlots {
    private const val OTHER = ".alternate"
    @Volatile private var selected: String? = null

    private fun pointer(app: Context) = AtomicFile(File(app.noBackupFilesDir, "profile-slot"))

    fun active(app: Context): String = selected ?: synchronized(this) {
        selected ?: read(pointer(app)).also { selected = it }
    }

    fun inactive(app: Context): String = if (active(app).isEmpty()) OTHER else ""

    private fun read(file: AtomicFile): String = try {
        file.openRead().use {
            val value = it.read()
            if (value !in 0..1 || it.read() != -1) throw IOException("Invalid profile selector")
            if (value == 1) OTHER else ""
        }
    } catch (_: FileNotFoundException) {
        ""
    }

    @Synchronized fun commit(app: Context, next: String) {
        check(next == inactive(app))
        val marker = pointer(app)
        val out = marker.startWrite()
        try {
            out.write(if (next == OTHER) 1 else 0)
            out.fd.sync()
            marker.finishWrite(out)
        } catch (error: Throwable) {
            marker.failWrite(out)
            throw error
        }
        // Some Android implementations report a failed rename only through logs.
        if (read(marker) != next) throw IOException("Profile switch failed")
        selected = next
    }
}
