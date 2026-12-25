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
import androidx.compose.ui.platform.LocalDensity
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
            stringResource(R.string.background_access_help), null, positionKey = null,
        )
        return
    }

    var folderId by remember { mutableStateOf<String?>(null) }
    var currentFolder by remember { mutableStateOf<String?>(null) }
    fun back() {
        when {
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
                folderId = null
            }
        }
        val root = stringResource(R.string.background_root)
        val choices = remember(data, root) {
            IndexedChoices(data.size, stableId = { data[it].id }) { index, id ->
                val album = data[index]
                Choice(
                    id, album.directory.ifBlank { root }, album.device + "  ·  " + album.count,
                    symbol = Icons.Rounded.Folder, next = true,
                ) {
                    folderId = album.id
                    currentFolder = album.id
                }
            }
        }
        val initial = currentFolder?.let { key -> data.indexOfFirst { it.id == key }.toString() }
        key("folders") { Options(albums, choices, "", initial, positionKey = "albums") }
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
    key(folder.id, mounts, refresh) { PictureFiles(wallpaper, folder, pictures, onChoose) }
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
        stringResource(if (failed) R.string.background_error else R.string.background_empty), null, positionKey = null,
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

/** A new request object distinguishes A → B → A, including late completions and retries. */
internal class PictureSelection<T : Any>(initial: Int = 0) {
    class Request(val index: Int)

    var request by mutableStateOf(Request(initial))
        private set
    var image by mutableStateOf<T?>(null)
        private set
    var loading by mutableStateOf(true)
        private set
    var confirming by mutableStateOf(false)
        private set

    fun focus(index: Int) {
        if (index == request.index) return
        start(index)
    }

    private fun start(index: Int) {
        request = Request(index)
        image = null
        loading = true
        confirming = false
    }

    fun complete(forRequest: Request, result: T?) {
        if (forRequest !== request || !loading) return
        image = result
        loading = false
        if (result == null) confirming = false
    }

    fun open(index: Int) {
        focus(index)
        if (!loading && image == null) start(index) else confirming = true
    }

    fun cancel() { confirming = false }
}

@Composable
private fun PictureFiles(
    wallpaper: Wallpaper, folder: PictureFolder, pictures: List<Picture>, onChoose: (Bitmap) -> Unit,
) {
    val page = "pictures:" + folder.id
    val saved = savedOption(page)
    val selection = remember {
        val index = saved?.selectedIndex(pictures.size) { key ->
            val id = key.toLongOrNull()
            pictures.indexOfFirst { it.id == id }.takeIf { it >= 0 }
        } ?: 0
        PictureSelection<Bitmap>(index)
    }
    val request = selection.request
    val focused = pictures[request.index]
    val choices = remember(pictures) {
        IndexedChoices(pictures.size, stableId = { pictures[it].id.toString() }) { index, id ->
            Choice(id, pictures[index].name, symbol = Icons.Rounded.Photo) { selection.open(index) }
        }
    }

    // One in-memory image serves both the inline preview and explicit confirmation.
    // Leaving the folder or moving focus cancels the effect, without any disk write.
    LaunchedEffect(request) {
        selection.complete(request, wallpaper.preview(focused.uri(folder)))
    }
    BackHandler(enabled = selection.confirming) { selection.cancel() }
    val image = selection.image
    if (selection.confirming) {
        if (image == null) BackgroundNotice(stringResource(R.string.background_loading_picture))
        else PictureConfirmation(focused, image, onChoose, selection::cancel)
        return
    }

    Options(
        folder.directory.ifBlank { folder.device }, choices,
        stringResource(R.string.background_browse_hint), request.index.toString(),
        onFocus = selection::focus, positionKey = page,
    ) {
        Column(
            Modifier.fillMaxSize().background(palette.canvas).padding(horizontal = 48.dp, vertical = 44.dp),
            verticalArrangement = Arrangement.spacedBy(26.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Label(stringResource(R.string.background_preview), 42, Modifier.weight(1f), strong = true)
                Label("${request.index + 1} / ${pictures.size}", 32, color = palette.secondary)
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (image != null) {
                    Image(image.asImageBitmap(), focused.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                } else if (selection.loading) {
                    Label(stringResource(R.string.background_loading_picture), 34, color = palette.secondary)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Label(stringResource(R.string.bg_fail), 36, strong = true, lines = 2)
                        Spacer(Modifier.height(20.dp))
                        Label(stringResource(R.string.background_retry_picture), 32, color = palette.secondary)
                    }
                }
            }
            Box(Modifier.fillMaxWidth().height(86.dp * LocalDensity.current.fontScale), contentAlignment = Alignment.Center) {
                Label(focused.name, 34, lines = 2)
            }
        }
    }
}

@Composable
private fun PictureConfirmation(
    picture: Picture, image: Bitmap, apply: (Bitmap) -> Unit, back: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var confirm by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    Column(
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
            image.asImageBitmap(), picture.name, Modifier.fillMaxWidth().weight(1f).pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            }, contentScale = ContentScale.Fit,
        )
        Row(
            Modifier.fillMaxWidth().background(palette.panel)
                .padding(horizontal = 80.dp, vertical = 32.dp),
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
