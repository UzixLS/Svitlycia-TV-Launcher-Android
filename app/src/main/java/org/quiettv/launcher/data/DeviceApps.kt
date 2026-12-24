package org.quiettv.launcher.data

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

private val launcherCategories = listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)

private fun launcherIntent(category: String) = Intent(Intent.ACTION_MAIN).addCategory(category)

internal fun Context.tryOpen(intent: Intent): Boolean = try {
    startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
} catch (_: RuntimeException) {
    // Missing, disabled, restricted or removed since the menu was loaded.
    false
}

class DeviceApps(context: Context) {
    private val app = context.applicationContext

    fun observe(): Flow<List<TvApp>> = app.systemEvents(
        IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        },
    ).map { loadApps() }.flowOn(Dispatchers.IO)

    @Suppress("DEPRECATION")
    private suspend fun loadApps(): List<TvApp> {
        val pm = app.packageManager
        val apps = mutableListOf<TvApp>()
        val seen = mutableSetOf<String>()
        val tvPackages = mutableSetOf<String>()
        for (category in launcherCategories) {
            val candidates = pm.queryIntentActivities(launcherIntent(category), 0)
            for (info in candidates) {
                currentCoroutineContext().ensureActive()
                val activity = info.activityInfo ?: continue
                val pkg = activity.packageName
                if (pkg == app.packageName || !activity.exported) continue
                if (category == Intent.CATEGORY_LEANBACK_LAUNCHER) tvPackages.add(pkg)
                else if (pkg in tvPackages) continue
                val id = ComponentName(pkg, activity.name).flattenToString()
                if (!seen.add(id)) continue
                val title = try {
                    info.loadLabel(pm).toString().trim().ifEmpty { pkg }
                } catch (_: RuntimeException) {
                    pkg
                }
                apps += TvApp(id, title, info.bitmap(pm))
            }
        }
        return apps.sortedWith { a, b ->
            compareNames(a.title, b.title).takeIf { it != 0 } ?: a.id.compareTo(b.id)
        }
    }

    private fun ResolveInfo.bitmap(pm: PackageManager): Bitmap = try {
        (loadIcon(pm) ?: pm.defaultActivityIcon).render()
    } catch (_: RuntimeException) {
        pm.defaultActivityIcon.render()
    }

    // Drawing the system drawable preserves the platform's mask for adaptive icons.
    private fun Drawable.render(): Bitmap {
        val side = 144
        val bitmap = createBitmap(side, side)
        val width = intrinsicWidth.takeIf { it > 0 } ?: side
        val height = intrinsicHeight.takeIf { it > 0 } ?: side
        val scale = side.toFloat() / maxOf(width, height)
        val dx = ((side - width * scale) / 2).roundToInt()
        val dy = ((side - height * scale) / 2).roundToInt()
        val original = copyBounds()
        try {
            setBounds(dx, dy, side - dx, side - dy)
            draw(Canvas(bitmap))
        } finally {
            bounds = original
        }
        return bitmap
    }
}

@Suppress("DEPRECATION")
fun openApp(context: Context, id: String): Boolean {
    val component = ComponentName.unflattenFromString(id) ?: return false
    if (component.packageName == context.packageName) return false
    for (category in launcherCategories) {
        val intent = launcherIntent(category).setPackage(component.packageName)
        val canLaunch = context.packageManager.queryIntentActivities(intent, 0).any {
            it.activityInfo?.name == component.className && it.activityInfo.exported
        }
        if (canLaunch) {
            return context.tryOpen(
                intent.setComponent(component).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
            )
        }
    }
    return false
}
