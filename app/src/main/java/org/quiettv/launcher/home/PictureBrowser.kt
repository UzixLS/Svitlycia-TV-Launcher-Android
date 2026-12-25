package org.quiettv.launcher.home

import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Photo
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Picture
import org.quiettv.launcher.data.PictureCatalog
import org.quiettv.launcher.data.PictureFolder
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.data.Wallpaper
import org.quiettv.launcher.data.imagePermissions
import kotlinx.coroutines.CancellationException

@Composable
internal fun PictureBrowser(
    wallpaper: Wallpaper,
    mounts: List<Pair<String, VolumeStatus>>,
    onChoose: (Bitmap) -> Unit,
    onSystem: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val catalog = remember(context) { PictureCatalog(context) }
    var refresh by remember { mutableIntStateOf(0) }
    val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { refresh++ }
    val readable = remember(catalog, refresh) { catalog.canReadImages() }
    val request = { permission.launch(imagePermissions()) }

    if (!readable) {
        Options(
            stringResource(R.string.background_albums),
            listOf(
                Choice("permission", stringResource(R.string.background_allow), apply = request),
                Choice("system", stringResource(R.string.background_system), apply = onSystem),
                Choice("cancel", stringResource(R.string.go_back), apply = onCancel),
            ),
            stringResource(R.string.background_access_help), null,
        )
        return
    }

    var folderId by remember { mutableStateOf<String?>(null) }
    var currentFolder by remember { mutableStateOf<String?>(null) }
    var pictureId by remember { mutableStateOf<Long?>(null) }
    var currentPicture by remember { mutableStateOf<Long?>(null) }
    fun back() {
        when {
            pictureId != null -> pictureId = null
            folderId != null -> folderId = null
            else -> onCancel()
        }
    }
    BackHandler { back() }

    // Keep folder navigation independent from the launcher's movie list and its filters.
    val folders = key(catalog, mounts, refresh) { loadPictures { catalog.folders() } }
    val albums = stringResource(R.string.background_albums)
    if (folders == null) {
        BackgroundNotice(stringResource(R.string.background_loading))
        return
    }
    val data = folders.getOrNull()
    val folder = data?.firstOrNull { it.id == folderId }
    if (folderId == null || folder == null) {
        if (data.isNullOrEmpty()) {
            UnavailablePictures(folders.isFailure, { refresh++ }, request, onSystem, ::back)
            return
        }
        if (folderId != null) {
            LaunchedEffect(Unit) {
                pictureId = null
                folderId = null
            }
        }
        val root = stringResource(R.string.background_root)
        val choices = remember(data, root) {
            IndexedChoices(data.size) { index, id ->
                val album = data[index]
                Choice(
                    id, album.directory.ifBlank { root }, album.device + "  ·  " + album.count,
                    symbol = Icons.Rounded.Folder, next = true,
                ) {
                    folderId = album.id
                    currentFolder = album.id
                    currentPicture = null
                }
            }
        }
        val initial = currentFolder?.let { key -> data.indexOfFirst { it.id == key }.toString() }
        key("folders") { Options(albums, choices, "", initial) }
        return
    }

    val result = key(folder.id, mounts, refresh) { loadPictures { catalog.pictures(folder) } }
    if (result == null) {
        BackgroundNotice(stringResource(R.string.background_loading))
        return
    }
    val pictures = result.getOrNull()
    if (pictures.isNullOrEmpty()) {
        UnavailablePictures(result.isFailure, { refresh++ }, request, onSystem, ::back)
        return
    }
    val choices = remember(pictures) {
        IndexedChoices(pictures.size) { index, id ->
            val photo = pictures[index]
            Choice(id, photo.name, symbol = Icons.Rounded.Photo) {
                pictureId = photo.id
                currentPicture = photo.id
            }
        }
    }
    val rememberedIndex = remember(pictures, currentPicture) {
        currentPicture?.let { id -> pictures.indexOfFirst { it.id == id } }
    }
    val selected = if (pictureId != null && rememberedIndex != null) pictures.getOrNull(rememberedIndex) else null
    if (selected == null) {
        Options(
            folder.directory.ifBlank { folder.device }, choices,
            stringResource(R.string.background_browse_hint), rememberedIndex?.toString(),
        )
    } else {
        PicturePreview(wallpaper, folder, selected, onChoose, ::back)
    }
}

@Composable
private fun <T> loadPictures(query: suspend () -> List<T>): Result<List<T>>? {
    val result by produceState<Result<List<T>>?>(null) {
        value = try {
            Result.success(query())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            Result.failure(error)
        }
    }
    return result
}

@Composable
private fun UnavailablePictures(
    failed: Boolean,
    retry: () -> Unit,
    permission: () -> Unit,
    system: () -> Unit,
    back: () -> Unit,
) {
    Options(
        stringResource(R.string.background_albums),
        listOf(
            Choice("retry", stringResource(R.string.background_retry), apply = retry),
            Choice("access", stringResource(R.string.background_allow), apply = permission),
            Choice("system", stringResource(R.string.background_system), apply = system),
            Choice("back", stringResource(R.string.go_back), apply = back),
        ),
        stringResource(if (failed) R.string.background_error else R.string.background_empty), null,
    )
}

@Composable
internal fun BackgroundNotice(message: String) {
    Box(
        Modifier.fillMaxSize().background(palette.panel).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) awaitPointerEvent().changes.forEach { it.consume() }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        Label(message, 42, strong = true)
    }
}

@Composable
private fun PicturePreview(
    wallpaper: Wallpaper, folder: PictureFolder, picture: Picture, apply: (Bitmap) -> Unit, back: () -> Unit,
) {
    var loading by remember(picture.id) { mutableStateOf(true) }
    val result by produceState<Bitmap?>(null, picture.id) {
        value = wallpaper.preview(picture.uri(folder))
        loading = false
    }
    val image = result
    if (loading) {
        BackgroundNotice(stringResource(R.string.background_loading))
        return
    }
    if (image == null) {
        Options(
            stringResource(R.string.background_preview),
            listOf(Choice("back", stringResource(R.string.go_back), apply = back)),
            stringResource(R.string.bg_fail), null,
        )
        return
    }
    val focus = remember { FocusRequester() }
    var confirm by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Box(
        Modifier.fillMaxSize().background(palette.canvas)
            .focusRequester(focus).onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                val down = event.action == KeyEvent.ACTION_DOWN
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> if (down) confirm = true
                    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> if (down) confirm = false
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_BUTTON_A -> if (down && event.repeatCount == 0) {
                        if (confirm) apply(image) else back()
                    }
                    else -> return@onPreviewKeyEvent false
                }
                true
            }.focusable(),
    ) {
        Image(
            image.asImageBitmap(), picture.name, Modifier.fillMaxSize().pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }, contentScale = ContentScale.Crop,
        )
        Box(Modifier.fillMaxSize().background(palette.canvas.copy(alpha = if (palette.light) .72f else .62f)))
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(palette.panel)
                .padding(horizontal = 80.dp, vertical = 56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            Label(picture.name, 34, Modifier.weight(1f), lines = 2)
            for (primary in listOf(true, false)) {
                val active = confirm == primary
                val label = stringResource(if (primary) R.string.background_apply else R.string.background_cancel)
                Box(
                    Modifier.width(350.dp).height(104.dp).target(
                        active, { if (primary) apply(image) else back() }, fill = palette.card, outline = palette.line,
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    Label(label, 34, color = if (active) palette.focusText else palette.text, strong = true)
                }
            }
        }
    }
}
