package org.quiettv.launcher.home

import android.graphics.Bitmap
import android.view.KeyEvent as Key
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.scrollBy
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
    var open by remember { mutableStateOf(emptyMap<String, List<String>>()) }
    var selected by remember { mutableStateOf("") }
    var preferredCol by remember { mutableIntStateOf(0) }
    val scroll = rememberLazyListState()
    var anchor by remember { mutableStateOf<Pair<String, Int>?>(null) }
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
        open = open.filterKeys { it in ids }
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
        fun sections(expanded: Map<String, List<String>>) =
            Sections(favorites, model.playing, drives, expanded, columns, model.access)
        val structure = remember(favorites, model.playing, drives, columns, open, model.access) { sections(open) }
        val nav = structure.nav
        val active = if (selected in nav) selected else structure.start
        val focusRow = nav.locate(active)?.row ?: 0
        val height = LocalDensity.current.density

        fun select(key: String) {
            selected = key
            preferredCol = nav.locate(key)?.col ?: 0
        }
        fun returnTop() {
            select(structure.start)
            scroll.requestScrollToItem(0)
        }

        // Preserve the expanded folder's screen coordinate when a previously open sibling collapses.
        fun expand(node: Item) {
            val (path, target) = node.toggle()
            val next = open + (node.volume to path)
            val reference = Item.keyOf(node.volume, node.entry.id)
            val oldIndex = nav.locate(reference)?.row?.minus(1)
            val oldPos = scroll.layoutInfo.visibleItemsInfo.firstOrNull { it.index == oldIndex }
            anchor = oldPos?.let { reference to it.offset }
            open = next
            selected = target
            preferredCol = 0
        }

        fun activate(key: String) {
            select(key)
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
                key.startsWith("list:") || key.startsWith("grid:") -> {
                    model.update(p.copy(grid = key.startsWith("grid:")))
                    preferredCol = 0
                }
                else -> structure.file(key)?.let { file ->
                    when {
                        file.isFolder -> expand(file)
                        file.entry.kind == Kind.OTHER -> toast(R.string.other_detail)
                        else -> model.player = file.queue()
                    }
                }
            }
        }

        fun back() {
            val panel = menu
            val file = structure.file(active)
            when {
                panel != null -> {
                    initial = panel.name
                    menu = if (direct && panel == Menu.FAVORITES) null else panel.parent
                }
                file != null && file.expanded -> expand(file)
                file != null && file.parents.isNotEmpty() -> {
                    structure.file(Item.keyOf(file.volume, file.parents.last()))?.let(::expand)
                }
                active != structure.start -> returnTop()
                !isHome -> exit()
            }
        }
        BackHandler(enabled = player == null) { back() }

        LaunchedEffect(model.homeRequest) {
            if (model.homeRequest != 0) {
                menu = null
                open = emptyMap()
                returnTop()
            }
        }
        LaunchedEffect(menu, player) {
            if (menu == null && player == null) menuFocus.requestFocus()
        }

        LaunchedEffect(active, structure, menu, player) {
            if (player != null || menu != null) return@LaunchedEffect
            if (selected != active) select(active)
            val pending = anchor
            if (pending != null) {
                anchor = null
                val at = nav.locate(pending.first)
                if (at != null && at.row > 0) scroll.scrollToItem(at.row - 1, -pending.second)
                preferredCol = nav.locate(active)?.col ?: 0
            }
            if (focusRow == 0 || active == structure.start) {
                scroll.scrollToItem(0)
            } else {
                val row = structure.rows[focusRow]
                val rowHeight = when {
                    row !is SectionRow.Files -> 120f
                    columns == 1 -> 74f * p.fontScale
                    light -> 246f * p.fontScale
                    else -> 188f * p.fontScale
                }
                scroll.reveal(focusRow - 1, (12 * height).toInt(), (rowHeight * height).toInt())
            }
        }

        fun remote(event: Key): Boolean {
            if (event.action != Key.ACTION_DOWN || menu != null || player != null) return false
            val code = event.keyCode
            val current = if (selected in nav) selected else active
            when (code) {
                Key.KEYCODE_DPAD_CENTER, Key.KEYCODE_ENTER, Key.KEYCODE_NUMPAD_ENTER -> {
                    if (event.repeatCount == 0) activate(current)
                }
                Key.KEYCODE_DPAD_RIGHT, Key.KEYCODE_DPAD_LEFT -> {
                    val dx = if (code == Key.KEYCODE_DPAD_RIGHT) 1 else -1
                    val grid = columns > 1 && structure.row(current) is SectionRow.Files
                    val next = nav.move(current, dx, 0, wrapRows = grid)
                    if (!grid || structure.row(next) is SectionRow.Files) select(next)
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
                    val next = nav.move(current, 0, sign * jump, preferredColumn = preferredCol)
                    selected = next
                }
                Key.KEYCODE_MENU -> if (event.repeatCount == 0) show(Menu.SETTINGS)
                else -> return false
            }
            return true
        }

        Box(Modifier.fillMaxSize()) {
            WallpaperLayer(p, wallpaper)
            Column(
                Modifier.fillMaxSize().padding(horizontal = 96.dp)
                    .focusRequester(menuFocus)
                    .onPreviewKeyEvent { remote(it.nativeKeyEvent) }
                    .focusable(enabled = menu == null && player == null),
            ) {
                Header(active, ::activate)
                LazyColumn(
                    Modifier.fillMaxWidth().weight(1f),
                    state = scroll,
                    contentPadding = PaddingValues(bottom = 62.dp),
                ) {
                    items(
                        count = structure.rows.size - 1,
                        key = { index -> structure.rows[index + 1].keys.first() },
                        contentType = { index -> structure.rows[index + 1].javaClass },
                    ) { index ->
                        val row = structure.rows[index + 1]
                        DashboardRow(row, active, p.grid, model.access, columns, ::activate)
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

private suspend fun LazyListState.reveal(index: Int, margin: Int, targetHeight: Int) {
    val info = layoutInfo
    val current = info.visibleItemsInfo.firstOrNull { it.index == index }
    when {
        current == null -> {
            val movingDown = index > (info.visibleItemsInfo.lastOrNull()?.index ?: Int.MAX_VALUE)
            val y = if (movingDown) (info.viewportEndOffset - targetHeight - margin).coerceAtLeast(margin) else margin
            scrollToItem(index, -y)
        }
        current.offset < margin -> scrollBy((current.offset - margin).toFloat())
        current.offset + current.size > info.viewportEndOffset - margin ->
            scrollBy((current.offset + current.size - info.viewportEndOffset + margin).toFloat())
    }
}

@Composable
private fun WallpaperLayer(prefs: Preferences, wallpaper: Wallpaper) {
    val p = palette
    val image by produceState<Bitmap?>(null, prefs.photoToken, prefs.backdrop) {
        value = if (prefs.backdrop == Backdrop.PHOTO) wallpaper.read() else null
    }
    val color = prefs.backdrop.rgb
    when {
        prefs.backdrop == Backdrop.PHOTO && image != null -> {
            Image(image!!.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(p.canvas.copy(alpha = if (p.light) .72f else .62f)))
        }
        color != null -> Box(Modifier.fillMaxSize().background(lerp(Color(color), p.canvas, .55f)))
        !p.light -> Box(Modifier.fillMaxSize().background(
            Brush.radialGradient(listOf(Color(0xFF1B3952), p.canvas),
                center = androidx.compose.ui.geometry.Offset.Zero,
                radius = 1580f * LocalDensity.current.density)
        ))
    }
}
