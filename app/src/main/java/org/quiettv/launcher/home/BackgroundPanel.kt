package org.quiettv.launcher.home

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ColorLens
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Wallpaper
import org.quiettv.launcher.data.WallpaperImportActivity
import org.quiettv.launcher.prefs.Backdrop

internal fun Backdrop.labelResource(): Int = when (this) {
    Backdrop.DEFAULT -> R.string.default_bg
    Backdrop.BLUE -> R.string.bg_blue
    Backdrop.GREEN -> R.string.bg_green
    Backdrop.GRAPHITE -> R.string.bg_gray
    Backdrop.SAND -> R.string.bg_warm
    Backdrop.PHOTO -> R.string.bg_photo
    Backdrop.CUSTOM -> R.string.background_custom
}

private enum class Editor { MENU, COLOR, PICTURES }

@Composable
internal fun BackgroundPanel(model: HomeModel, wallpaper: Wallpaper, initial: String?, done: () -> Unit) {
    val context = LocalContext.current
    val owner = LocalActivity.current ?: return
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(Editor.MENU) }
    var cursor by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    val prefs = model.prefs
    fun fail(message: Int) = Toast.makeText(owner, context.getString(message), Toast.LENGTH_SHORT).show()

    // After confirmation the cache update and the preference change must complete together,
    // even if Home dismisses the settings panel before the disk write finishes.
    fun commit(target: Backdrop, rgb: Int = prefs.customRgb, preview: Bitmap? = null) {
        if (saving) return
        saving = true
        scope.launch {
            val success = withContext(NonCancellable) {
                val ok = when {
                    target != Backdrop.PHOTO -> wallpaper.remove()
                    preview != null -> wallpaper.savePreview(preview)
                    else -> true // The system importer has already committed its private copy.
                }
                if (ok) {
                    model.update(model.prefs.copy(
                        backdrop = target,
                        customRgb = rgb,
                        photoToken = if (target == Backdrop.PHOTO) System.currentTimeMillis() else 0L,
                    ))
                }
                ok
            }
            if (isActive) {
                saving = false
                if (success) done() else fail(R.string.background_save_failed)
            }
        }
    }

    val external = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        when (result.resultCode) {
            Activity.RESULT_OK -> commit(Backdrop.PHOTO)
            Activity.RESULT_CANCELED -> Unit
            else -> fail(R.string.bg_fail)
        }
    }
    fun systemPicker() {
        try {
            external.launch(Intent(owner, WallpaperImportActivity::class.java))
        } catch (_: RuntimeException) {
            fail(R.string.unavailable)
        }
    }

    fun back() {
        if (!saving) page = Editor.MENU
    }
    BackHandler(enabled = page != Editor.MENU || saving) { back() }
    if (saving) {
        BackgroundNotice(stringResource(R.string.background_saving))
        return
    }
    when (page) {
        Editor.COLOR -> ColorEditor(prefs.customRgb, { commit(Backdrop.CUSTOM, it) }, ::back)
        Editor.PICTURES -> PictureBrowser(
            wallpaper = wallpaper,
            mounts = model.volumes.map { it.id to it.status },
            onChoose = { commit(Backdrop.PHOTO, preview = it) },
            onSystem = ::systemPicker,
            onCancel = ::back,
        )
        Editor.MENU -> {
            val options = buildList {
                for (bg in Backdrop.entries.filter { it != Backdrop.CUSTOM && it != Backdrop.PHOTO }) {
                    val label = if (bg == Backdrop.DEFAULT) R.string.background_reset else bg.labelResource()
                    add(Choice(
                        bg.name, stringResource(label), tick = prefs.backdrop == bg, swatch = bg.rgb,
                        symbol = if (bg == Backdrop.DEFAULT) Icons.Rounded.RestartAlt else null,
                    ) { commit(bg) })
                }
                add(Choice(
                    Backdrop.CUSTOM.name, stringResource(R.string.background_custom), colorCode(prefs.customRgb),
                    tick = prefs.backdrop == Backdrop.CUSTOM, next = true, symbol = Icons.Rounded.ColorLens,
                ) {
                    cursor = Backdrop.CUSTOM.name
                    page = Editor.COLOR
                })
                add(Choice(
                    Backdrop.PHOTO.name, stringResource(R.string.bg_image), tick = prefs.backdrop == Backdrop.PHOTO,
                    next = true, symbol = Icons.Rounded.Photo,
                ) {
                    cursor = Backdrop.PHOTO.name
                    page = Editor.PICTURES
                })
                add(Choice(
                    "system", stringResource(R.string.background_system), next = true, symbol = Icons.Rounded.FolderOpen,
                    apply = ::systemPicker,
                ))
            }
            Options(stringResource(R.string.background), options, "", cursor)
        }
    }
}
