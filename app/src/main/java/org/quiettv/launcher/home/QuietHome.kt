package org.quiettv.launcher.home

import android.graphics.Bitmap
import android.view.KeyEvent as Key
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import org.quiettv.launcher.R
import org.quiettv.launcher.data.*
import org.quiettv.launcher.player.PlayerScreen
import org.quiettv.launcher.prefs.Backdrop
import org.quiettv.launcher.prefs.Preferences

@Composable
fun QuietHome(
    model: HomeModel, onPermission: () -> Unit, testingMuted: Boolean,
    isHome: Boolean, exit: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalActivity.current ?: return
    val wallpaper = remember { Wallpaper(owner.applicationContext) }
    val p = model.prefs
    val player = model.player
    val menuFocus = remember { FocusRequester() }
    var menu by remember { mutableStateOf<Menu?>(null) }
    var initial by remember { mutableStateOf<String?>(null) }
    var direct by remember { mutableStateOf(false) }
    val cursor = remember { HomeCursor() }
    // Index zero is an optional spacer. Dashboard row indices match lazy list indices.
    val scroll = remember { LazyListState(firstVisibleItemIndex = 1) }
    fun toast(id: Int) = Toast.makeText(owner, context.getString(id), Toast.LENGTH_SHORT).show()

    fun show(dest: Menu?) {
        initial = null
        menu = dest
        direct = dest == Menu.FAVORITES
    }
    val favorites = remember(p.favorites, model.apps) {
        val installed = model.apps.associateBy { it.id }
        p.favorites.mapNotNull(installed::get)
    }
    val drives = remember(model.volumes, p.hiddenVolumes, p.types) {
        Catalog.visible(model.volumes, p.hiddenVolumes, p.types)
    }
    LaunchedEffect(model.volumes) {
        val ids = model.volumes.mapTo(hashSetOf()) { it.id }
        cursor.paths = cursor.paths.filterKeys { it in ids }
        if (player != null && player.volume !in ids) {
            model.player = null
            toast(R.string.drive_removed)
        }
    }

    TvSurface(p) {
        val light = palette.light
        val columns = when {
            !p.grid -> 1
            light -> 5 - p.scale
            p.scale == 2 -> 2
            else -> 3
        }
        val density = LocalDensity.current.density
        val access = model.access
        val playing = model.playing
        val geometry = RowGeometry(density, p.fontScale, columns, light)
        val navigator = remember(favorites, playing, drives, geometry, access) {
            CatalogNavigator(cursor, scroll, geometry) { expanded ->
                Sections(favorites, playing, drives, expanded, columns, access)
            }
        }
        val structure = navigator.structure
        LaunchedEffect(navigator) { navigator.refresh() }
        fun activate(key: String) {
            navigator.choose(key)
            when {
                key == ALL -> show(Menu.APPS)
                key == SETTINGS -> show(Menu.SETTINGS)
                key == NOTIFY -> if (!openNotifications(owner)) toast(R.string.no_panel)
                key == PIN -> show(Menu.FAVORITES)
                key == ACCESS -> onPermission()
                key == "prev" -> model.playing?.previous?.invoke()
                key == "play" -> model.playing?.toggle?.invoke()
                key == "next" -> model.playing?.next?.invoke()
                key.startsWith("app:") -> if (!openApp(owner, key.removePrefix("app:"))) toast(R.string.unavailable)
                key.startsWith("status:") -> model.reload()
                else -> structure.file(key)?.let { file ->
                    when {
                        file.isFolder -> navigator.expand(file)
                        file.entry.kind == Kind.OTHER -> toast(R.string.other_detail)
                        else -> model.player = file.queue()
                    }
                }
            }
        }

        fun back() {
            val panel = menu
            if (panel != null) {
                initial = panel.name
                menu = if (direct && panel == Menu.FAVORITES) null else panel.parent
            } else navigator.back { if (!isHome) exit() }
        }
        BackHandler(enabled = player == null) { back() }

        LaunchedEffect(model.homeRequest) {
            if (model.homeRequest != 0) {
                menu = null
                navigator.top()
            }
        }
        LaunchedEffect(menu, player) {
            if (menu == null && player == null) menuFocus.requestFocus()
        }

        fun remote(event: Key): Boolean {
            if (menu != null || player != null) return false
            val code = event.keyCode
            val shortcut = p.shortcuts[code]
            if (shortcut != null && supportedShortcut(code)) {
                if (event.action == Key.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled) {
                    if (!openApp(owner, shortcut)) toast(R.string.unavailable)
                }
                return true
            }
            if (event.action != Key.ACTION_DOWN) return false
            val current = navigator.current.value
            when (code) {
                Key.KEYCODE_DPAD_CENTER, Key.KEYCODE_ENTER, Key.KEYCODE_NUMPAD_ENTER -> {
                    if (event.repeatCount == 0) activate(current)
                }
                Key.KEYCODE_DPAD_RIGHT, Key.KEYCODE_DPAD_LEFT -> {
                    val dx = if (code == Key.KEYCODE_DPAD_RIGHT) 1 else -1
                    navigator.move(dx, 0)
                }
                Key.KEYCODE_DPAD_DOWN, Key.KEYCODE_DPAD_UP, Key.KEYCODE_PAGE_UP, Key.KEYCODE_PAGE_DOWN,
                Key.KEYCODE_CHANNEL_UP, Key.KEYCODE_CHANNEL_DOWN -> {
                    val sign = if (code == Key.KEYCODE_DPAD_UP || code == Key.KEYCODE_CHANNEL_UP ||
                        code == Key.KEYCODE_PAGE_UP) -1 else 1
                    val page = code != Key.KEYCODE_DPAD_UP && code != Key.KEYCODE_DPAD_DOWN
                    val jump = when {
                        page || event.repeatCount >= 30 -> (scroll.layoutInfo.visibleItemsInfo.size - 1).coerceAtLeast(2)
                        event.repeatCount >= 12 -> 3
                        else -> 1
                    }
                    navigator.move(0, sign * jump)
                }
                Key.KEYCODE_MENU -> if (event.repeatCount == 0) show(Menu.SETTINGS)
                else -> return false
            }
            return true
        }

        val latestPick by rememberUpdatedState<(String) -> Unit>(::activate)
        val pick = remember { { key: String -> latestPick(key) } }
        Box(Modifier.fillMaxSize()) {
            WallpaperLayer(p, wallpaper)
            Column(
                Modifier.fillMaxSize().padding(horizontal = 96.dp)
                    .focusRequester(menuFocus)
                    .onPreviewKeyEvent { remote(it.nativeKeyEvent) }
                    .focusable(enabled = menu == null && player == null),
            ) {
                val selected = navigator.current
                Header(highlight(SectionRow.Header, selected), pick)
                val pinned = cursor.pinned
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    state = scroll,
                    contentPadding = PaddingValues(bottom = 62.dp),
                ) {
                    item(key = "edge:top") {
                        Spacer(Modifier.height(if (pinned) 1080.dp else 0.dp))
                    }
                    items(
                        count = structure.rows.size - 1,
                        key = { index -> structure.rows[index + 1].lazyKey },
                        contentType = { index -> structure.rows[index + 1].javaClass },
                    ) { index ->
                        val row = structure.rows[index + 1]
                        DashboardRow(row, highlight(row, selected), access, columns, pick)
                    }
                    item(key = "edge:bottom") {
                        // Allow the last folder to reserve space for its first child.
                        Spacer(Modifier.height(if (pinned) 1080.dp else if (columns == 1) 210.dp else 340.dp))
                    }
                }
            }
            menu?.let { panel ->
                MenuPanel(model, panel, wallpaper, initial, { target, focus ->
                    menu = target
                    initial = focus
                }, onPermission)
            }
        }
    }

    if (player != null) {
        PlayerScreen(player.items, player.startIndex, testingMuted) { model.player = null }
    }
}

/** Only the previously and newly highlighted rows observe a changed value. */
@Composable
private fun highlight(row: SectionRow, selection: State<String>): String {
    val hit by remember(row, selection) {
        derivedStateOf { selection.value.takeIf { it in row.keys }.orEmpty() }
    }
    return hit
}

@Composable
private fun WallpaperLayer(prefs: Preferences, wallpaper: Wallpaper) {
    val p = palette
    val image by produceState<Bitmap?>(null, prefs.photoToken, prefs.backdrop) {
        value = if (prefs.backdrop == Backdrop.PHOTO) wallpaper.read() else null
    }
    val color = prefs.backgroundColor
    when {
        prefs.backdrop == Backdrop.PHOTO && image != null -> {
            Image(image!!.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(p.canvas.copy(alpha = if (p.light) .72f else .62f)))
        }
        color != null -> Box(Modifier.fillMaxSize().background(backgroundTint(color)))
        !p.light -> Box(Modifier.fillMaxSize().background(
            Brush.radialGradient(listOf(Color(0xFF1B3952), p.canvas),
                center = androidx.compose.ui.geometry.Offset.Zero,
                radius = 1580f * LocalDensity.current.density)
        ))
    }
}
