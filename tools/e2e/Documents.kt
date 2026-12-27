package org.quiettv.launcher.e2e

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.view.KeyEvent.*
import java.io.File
import org.quiettv.launcher.R
import org.quiettv.launcher.prefs.Accent
import org.quiettv.launcher.prefs.PreferenceStore
import org.quiettv.launcher.prefs.Preferences

private const val ARCHIVE = "profile.zip"
private const val FIXTURE_PASSWORD = "only-for-local-tests"

/** Return a fresh content URI inside the sandbox. Never read or write shared storage. */
class ArchivePicker : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val file = File(filesDir, ARCHIVE)
        if (intent.getBooleanExtra("export", false)) check(file.createNewFile())
        check(file.exists())
        setResult(RESULT_OK, Intent().setData(Uri.parse("content://$packageName.files/$ARCHIVE")))
        finish()
    }
}

class Documents : ContentProvider() {
    override fun onCreate() = true
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        require(uri.path == "/$ARCHIVE" && mode in listOf("r", "rw"))
        return ParcelFileDescriptor.open(File(checkNotNull(context).filesDir, ARCHIVE), ParcelFileDescriptor.parseMode(mode))
    }
    override fun getType(uri: Uri) = "application/zip"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
                       selectionArgs: Array<out String>?, sortOrder: String?) =
        MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME)).apply { addRow(arrayOf<Any>(ARCHIVE)) }
    override fun insert(uri: Uri, values: ContentValues?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0
}

internal suspend fun Driver.archive(protected: Boolean) {
    val profile = Preferences(language = "en", accent = Accent.CYAN, scale = 1, grid = true)
    load(emptyList(), profile)
    settings("BACKUP")
    choose("export")
    choose("pick")
    if (protected) {
        choose("protect")
        type(FIXTURE_PASSWORD, FIXTURE_PASSWORD)
    } else {
        choose("plain")
        until("plain backup confirmation defaults to cancel") { option?.id == "cancel" }
        choose("savePlain")
    }
    val archive = File(activity.filesDir, ARCHIVE)
    until("completed archive") { option?.id == "ok" && archive.length() > 0 }
    // ZIP AES uses compression method 99 which java.util.zip cannot list on every API.
    net.lingala.zip4j.ZipFile(archive).use { zip ->
        val settings = zip.fileHeaders.single()
        check(settings.fileName == "settings.json" && settings.isEncrypted == protected)
    }
    choose("ok")
    tap(KEYCODE_BACK)
    enlargeText()
    val changed = profile.copy(scale = 2)
    check(model.prefs == changed)
    choose("BACKUP")
    choose("import")
    choose("pick")
    if (protected) {
        type("deliberately-incorrect")
        until("password rejected") { option?.id == "retry" }
        check(model.prefs == changed && PreferenceStore(activity).read() == changed)
        choose("retry")
        type(FIXTURE_PASSWORD)
    }
    until("preview before restore") { choices.any { it.id == "replace" } }
    check(option?.id == "cancel" && model.prefs == changed)
    choose("cancel")
    until("cancelled restore") { option?.id == "import" }
    check(model.prefs == changed && PreferenceStore(activity).read() == changed)
    if (!protected) {
        val bytes = archive.readBytes()
        archive.writeBytes(bytes.copyOf(bytes.size / 2))
        choose("import")
        choose("pick")
        until("truncated archive rejected") { option?.id == "pick" && Scene.help.isNotBlank() &&
            Scene.help.contains(activity.createConfigurationContext(
                android.content.res.Configuration(activity.resources.configuration).apply {
                    setLocale(java.util.Locale.ENGLISH)
                }
            ).getString(R.string.backup_invalid)) }
        check(model.prefs == changed && PreferenceStore(activity).read() == changed)
        archive.writeBytes(bytes)
    } else choose("import")
    choose("pick")
    if (protected) type(FIXTURE_PASSWORD)
    until("second preview defaults to cancel") {
        option?.id == "cancel" && choices.any { it.id == "replace" }
    }
    check(model.prefs == changed && PreferenceStore(activity).read() == changed)
    choose("replace")
    until("committed restore") { option?.id == "ok" && model.prefs == profile }
    check(PreferenceStore(activity).read() == profile)
    choose("ok")
    home()
}
