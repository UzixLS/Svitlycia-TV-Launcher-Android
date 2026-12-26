package org.quiettv.launcher.openwith

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.compareNames

internal data class Viewer(val component: ComponentName, val label: String, val icon: Bitmap?)

// AOSP TV registers a fallback activity which only explains that no viewer is installed.
internal fun viewerActivity(name: String): Boolean =
    name.substringAfterLast('.') != "Stubs\$MediaStub"

/** The discovery intent never contains a capability or any part of the actual file's path. */
@Suppress("DEPRECATION")
private fun Context.handlers(entry: Entry, recipient: String? = null): List<ResolveInfo> {
    val media = SharedMedia.from(entry) ?: return emptyList()
    val address = Uri.Builder().scheme("content").authority("$packageName.openmedia")
        .appendPath("preview").appendPath(media.uriName).build()
    val target = Intent(Intent.ACTION_VIEW).setDataAndType(address, media.mime).setPackage(recipient)
    return packageManager.queryIntentActivities(target, PackageManager.MATCH_DEFAULT_ONLY).filter {
        val info = it.activityInfo ?: return@filter false
        viewerActivity(info.name) && info.exported && info.enabled && info.applicationInfo.enabled &&
            info.packageName != packageName &&
            (info.permission.isNullOrEmpty() || checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)
    }
}

internal suspend fun viewers(context: Context, entry: Entry): List<Viewer> = withContext(Dispatchers.IO) {
    val pm = context.packageManager
    // Several activities belonging to the same player may handle a MIME type. Keep Android's best match.
    context.handlers(entry).distinctBy { it.activityInfo.packageName }.map { info ->
        currentCoroutineContext().ensureActive()
        val activity = info.activityInfo
        val component = ComponentName(activity.packageName, activity.name)
        val label = try { pm.getApplicationLabel(activity.applicationInfo).toString() }
            catch (_: RuntimeException) { component.packageName }
        val icon = try { info.loadIcon(pm)?.toBitmap(112, 112) } catch (_: RuntimeException) { null }
        Viewer(component, label, icon)
    }.sortedWith { a, b -> compareNames(a.label, b.label) }
}

internal suspend fun stillHandles(context: Context, entry: Entry, receiver: ComponentName): Boolean =
    withContext(Dispatchers.IO) {
        context.handlers(entry, receiver.packageName).any {
            it.activityInfo.name == receiver.className && it.activityInfo.packageName == receiver.packageName
        }
    }

/**
 * Held by the launcher ViewModel, never saved to disk or bundled into instance state. Returning to the
 * launcher ends the grant even for singleTask viewers that do not return an Activity result.
 */
internal class ExternalViewer(private val app: Context) {
    private var active: Uri? = null

    fun launch(owner: Activity, entry: Entry, receiver: ComponentName) {
        val mime = requireNotNull(OpenMediaGrant.mime(entry))
        revoke()
        val uri = OpenMediaGrant.create(app, entry, receiver.packageName)
        active = uri
        try {
            owner.startActivity(Intent(Intent.ACTION_VIEW).apply {
                component = receiver
                setDataAndType(uri, mime)
                clipData = ClipData.newRawUri(null, uri)
                flags = Intent.FLAG_GRANT_READ_URI_PERMISSION
            })
        } catch (failure: RuntimeException) {
            revoke()
            throw failure
        }
    }

    fun revoke() {
        val uri = active ?: return
        active = null
        OpenMediaGrant.revoke(app, uri)
    }
}
