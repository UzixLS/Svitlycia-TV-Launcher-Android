package org.quiettv.launcher.home

import android.graphics.Bitmap
import android.view.KeyEvent as Key
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import org.quiettv.launcher.favorites.*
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
    var lookupState by remember { mutableStateOf(FavoriteLookup.State()) }
    val lookup = remember { FavoriteLookup { lookupState = it } }
    val hold = rememberHoldOk { lookup.cancel() }
    var actions by remember { mutableStateOf<ItemActions?>(null) }
    val pending = lookupState.pending
    val jump = lookupState.jump
    var keep by remember { mutableStateOf<Pair<String, Set<String>>?>(null) }
    var fromFavorite by remember { mutableStateOf(false) }
    val browsing = player == null && menu == null && actions == null
    var liveSelection by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun toast(id: Int) = Toast.makeText(owner, context.getString(id), Toast.LENGTH_SHORT).show()

    fun show(dest: Menu?) {
        initial = null
        menu = dest
        direct = dest == Menu.FAVORITES
    }
    val snapshot = model.volumes
    val originals = remember(snapshot, p.hiddenVolumes, p.types) {
        Catalog.visible(model.volumes, p.hiddenVolumes, p.types)
    }
    val feeds = model.selectedChannels
    val favorites = remember(p.favorites, p.favoriteLinks, model.apps, originals, feeds) {
        Favorites.resolve(p, model.apps, originals, feeds)
    }
    val drives = remember(originals, p.hidden, keep) { Favorites.visible(originals, p, keep) }
    val channels = remember(feeds, p.hidden) { Favorites.visibleChannels(feeds, p) }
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
            light -> 5 - p.scale
            p.scale == 2 -> 2
            else -> 3
        }
        val density = LocalDensity.current.density
        val access = model.access
        val playing = model.playing
        val sources = remember(model.apps) { model.apps.associateBy { it.id.substringBefore('/') } }
        val geometry = RowGeometry(density, p.fontScale, if (p.grid) columns else 1, light)
        val navigator = remember(favorites, playing, drives, geometry, access, p.sections, channels, sources) {
            CatalogNavigator(cursor, geometry, model::expandNetwork) { expanded, full ->
                Sections(favorites, playing, drives, expanded, columns, access, p.sections, p.grid, channels, sources, full)
            }
        }
        LaunchedEffect(navigator) { navigator.refresh() }
        LaunchedEffect(liveSelection, navigator) {
            liveSelection?.let { navigator.selectLiveChannel(it.first, it.second) }
            liveSelection = null
        }
        fun queue(file: Item, shortcut: Boolean = false, restart: Boolean = false) {
            fromFavorite = shortcut
            model.player = file.queue().copy(fromBeginning = restart)
        }
        fun playShortcut(id: String, action: FavoriteAction = FavoriteAction.OPEN) {
            lookup.start(FavoriteRequest(id, action))
        }
        // Feedback and the lookup are independent. Never wait for the hint to appear or finish.
        LaunchedEffect(pending) {
            val request = pending ?: return@LaunchedEffect
            if (model.prefs.favoriteLinks[request.id]?.source?.isNetworkSection() == true) {
                delay(450)
                lookup.slow(request)
            }
        }
        LaunchedEffect(pending) {
            val request = pending ?: return@LaunchedEffect
            if (!lookup.active(request)) return@LaunchedEffect
            val remote = model.prefs.favoriteLinks[request.id]?.source?.isNetworkSection() == true
            try {
                if (remote && !model.revealFavorite(request.id)) {
                    if (lookup.consume(request)) toast(R.string.action_network_failed)
                    return@LaunchedEffect
                }
                // A cancelled or superseded read must not change focus, show errors or start media.
                if (!lookup.active(request)) return@LaunchedEffect
                val prefs = model.prefs
                val fresh = model.volumes !== snapshot || feeds !== model.selectedChannels || p !== prefs
                val all = if (fresh) Catalog.visible(model.volumes, prefs.hiddenVolumes, prefs.types) else originals
                val targets = if (fresh) Favorites.resolve(prefs, model.apps, all, model.selectedChannels) else favorites
                val target = targets.firstOrNull { it.id == request.id && it.state == FavoriteState.READY }
                val entry = target?.entry
                val volume = target?.volume
                when {
                    target == null -> toast(R.string.action_unavailable)
                    target.app != null -> if (!openApp(owner, target.app.id)) toast(R.string.unavailable)
                    target.card != null -> if (!model.playCard(target.card)) toast(R.string.unavailable)
                    entry == null || volume == null -> toast(R.string.action_unavailable)
                    request.action == FavoriteAction.LOCATE || entry.kind == Kind.FOLDER -> {
                        val folder = request.action != FavoriteAction.LOCATE
                        // A hidden folder may be entered via its shortcut for this visit only.
                        keep = if (folder && prefs.hidden.isNotEmpty())
                            volume to (target.parents + entry.id).toSet() else null
                        lookup.defer(request, FavoriteJumpRequest(volume, entry.id, target.parents, target.id, folder))
                    }
                    entry.kind == Kind.OTHER -> toast(R.string.other_detail)
                    else -> {
                        val visible = (if (!fresh && keep == null) drives else Favorites.visible(all, prefs))
                            .firstOrNull { it.id == volume }
                        val siblings = visible?.visibleSiblings(target.parents).orEmpty()
                        // A hidden shortcut itself stays playable. Do not silently include
                        // unrelated hidden media in an audio/photo/live queue.
                        val playlist = siblings.takeIf { list -> list.any { it.id == entry.id } } ?: listOf(entry)
                        queue(Item(volume, entry, target.parents, playlist), true, request.action == FavoriteAction.RESTART)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (lookup.consume(request)) toast(if (remote) R.string.action_network_failed else R.string.action_unavailable)
            } finally {
                lookup.consume(request)
            }
        }
        LaunchedEffect(jump, navigator) {
            val next = jump ?: return@LaunchedEffect
            if (!lookup.consume(next)) return@LaunchedEffect
            val opened = if (next.folder) navigator.jumpToFolder(next.volume, next.parents + next.entry, next.id)
                else navigator.jumpToEntry(next.volume, next.parents, next.entry, next.id)
            if (!opened) {
                keep = null
                toast(R.string.action_locate_failed)
            }
        }
        LaunchedEffect(keep, jump, navigator) {
            val shown = keep ?: return@LaunchedEffect
            if (jump != null) return@LaunchedEffect
            snapshotFlow { navigator.structure.row(navigator.current.value)?.sectionId }
                .first { it != shown.first }
            keep = null
        }
        fun activate(key: String) {
            if (lookup.state.activeId?.let(::favoriteKey) != key) lookup.cancel()
            if (navigator.expandSection(key)) return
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
                navigator.structure.favorite(key) != null -> {
                    navigator.structure.favorite(key)?.let { playShortcut(it.id) }
                }
                key.startsWith("program:") -> {
                    // Re-resolve against the latest provider result when a refresh raced the click.
                    val tile = navigator.structure.program(key)
                    val card = tile?.let { shown ->
                        model.selectedChannels.firstOrNull { it.key == shown.channel }?.cards
                            ?.firstOrNull { it.key == shown.card.key }
                    }
                    if (card == null || !model.playCard(card)) toast(R.string.unavailable)
                }
                key.startsWith("status:") -> {
                    val volume = key.removePrefix("status:")
                    when {
                        volume.isPlaylist() -> model.iptv.refresh(volume.removePrefix("iptv:"))
                        volume.isNetworkSection() -> model.retryNetwork(volume)
                        else -> model.reload()
                    }
                }
                else -> navigator.structure.file(key)?.let { file ->
                    when {
                        file.status != null -> model.expandNetwork(file.entry, true)
                        file.isFolder -> navigator.expand(file)
                        file.entry.kind == Kind.OTHER -> toast(R.string.other_detail)
                        else -> queue(file)
                    }
                }
            }
        }

        fun back() {
            hold.cancel()
            if (lookup.cancel()) return
            val panel = menu
            if (panel != null) {
                initial = panel.name
                menu = if (direct && panel == Menu.FAVORITES) null else panel.parent
            } else navigator.back { if (!isHome) exit() }
        }
        BackHandler(enabled = player == null && actions == null) { back() }

        LaunchedEffect(model.homeRequest) {
            if (model.homeRequest != 0) {
                hold.cancel()
                menu = null
                actions = null
                lookup.cancel()
                keep = null
                navigator.top()
            }
        }
        LaunchedEffect(browsing) { if (browsing) menuFocus.requestFocus() }
        val onConfirm by rememberUpdatedState<(String, Boolean) -> Unit> { key, held ->
            if (browsing && navigator.current.value == key) {
                if (held) {
                    lookup.cancel()
                    actions = navigator.structure.actions(key, model.prefs, drives, channels)
                } else activate(key)
            }
        }

        fun remote(event: Key): Boolean {
            if (!browsing) return false
            val code = event.keyCode
            val horizontal = code == Key.KEYCODE_DPAD_LEFT || code == Key.KEYCODE_DPAD_RIGHT
            val vertical = code == Key.KEYCODE_DPAD_UP || code == Key.KEYCODE_DPAD_DOWN
            val direction = if (code == Key.KEYCODE_DPAD_LEFT || code == Key.KEYCODE_DPAD_UP) -1 else 1
            val dx = if (horizontal) direction else 0
            val dy = if (vertical) direction else 0
            if (event.action == Key.ACTION_UP || event.isCanceled) {
                if (horizontal || vertical) navigator.releaseArrow(dx, dy)
                return p.shortcuts[code] != null && supportedShortcut(code) && event.hasNoModifiers()
            }
            if (!horizontal && !vertical && !Key.isModifierKey(code)) navigator.stopRepeating()
            val shortcut = p.shortcuts[code]
            if (shortcut != null && supportedShortcut(code) && event.hasNoModifiers()) {
                if (event.action == Key.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled) {
                    lookup.cancel()
                    if (!openApp(owner, shortcut)) toast(R.string.unavailable)
                }
                return true
            }
            if (event.action != Key.ACTION_DOWN) return false
            val current = navigator.current.value
            when (code) {
                Key.KEYCODE_DPAD_CENTER, Key.KEYCODE_ENTER, Key.KEYCODE_NUMPAD_ENTER, Key.KEYCODE_BUTTON_A -> {
                    if (event.repeatCount != 0 || event.isCanceled) return true
                    val file = navigator.structure.file(current)
                    val supports = navigator.structure.favorite(current) != null ||
                        navigator.structure.program(current) != null || file != null && !file.close && file.status == null
                    if (supports) hold.begin(event, { onConfirm(current, false) }, { onConfirm(current, true) },
                        feedbackId = navigator.structure.favorite(current)?.id)
                    else activate(current)
                }
                Key.KEYCODE_DPAD_RIGHT, Key.KEYCODE_DPAD_LEFT, Key.KEYCODE_DPAD_DOWN, Key.KEYCODE_DPAD_UP -> {
                    lookup.cancel()
                    navigator.arrow(dx, dy, event.repeatCount, event.eventTime, event.downTime)
                }
                Key.KEYCODE_PAGE_UP, Key.KEYCODE_PAGE_DOWN, Key.KEYCODE_CHANNEL_UP, Key.KEYCODE_CHANNEL_DOWN -> {
                    lookup.cancel()
                    val sign = if (code == Key.KEYCODE_CHANNEL_UP || code == Key.KEYCODE_PAGE_UP) -1 else 1
                    navigator.move(0, sign * navigator.pageSize)
                }
                Key.KEYCODE_MENU -> if (event.repeatCount == 0) {
                    lookup.cancel()
                    show(Menu.SETTINGS)
                }
                else -> return false
            }
            return true
        }

        val latestPick by rememberUpdatedState<(String) -> Unit>(::activate)
        val pick = remember { { key: String -> latestPick(key) } }
        Box(Modifier.fillMaxSize().onPreviewKeyEvent { hold.intercept(it.nativeKeyEvent) }) {
            WallpaperLayer(p, wallpaper)
            Column(
                Modifier.fillMaxSize().padding(horizontal = 96.dp)
                    .focusRequester(menuFocus)
                    .onFocusChanged { if (!it.hasFocus) navigator.stopRepeating() }
                    .onPreviewKeyEvent { remote(it.nativeKeyEvent) }
                    .focusable(enabled = browsing),
            ) {
                val selected = navigator.current
                Header(highlight(SectionRow.Header, selected), pick, loading = lookupState.loadingId != null)
                CatalogViewport(navigator, access, pick, Modifier.fillMaxWidth().weight(1f),
                    model.thumbnails, browsing, pressedId = lookupState.activeId ?: hold.pressedId)
            }
            if (actions == null) menu?.let { panel ->
                MenuPanel(model, panel, wallpaper, initial, { target, focus ->
                    menu = target
                    initial = focus
                }, onPermission) { event, option ->
                    val app = option.app ?: return@MenuPanel
                    hold.begin(event, tap = {
                        if (menu == panel && actions == null && model.apps.any { it.id == app.id }) {
                            if (panel == Menu.FAVORITES) model.update(model.prefs.toggleFavorite(app.id))
                            else if (!openApp(owner, app.id)) toast(R.string.unavailable)
                        }
                    }, hold = {
                        if (menu == panel && actions == null && model.apps.any { it.id == app.id }) {
                            initial = app.id
                            actions = ItemActions(Favorites.app(app),
                                inFavorites = panel == Menu.FAVORITES && app.id in model.prefs.favorites)
                        }
                    })
                }
            }
            actions?.let { target ->
                ActionPanel(model, target, favorites, allowHide = menu != Menu.FAVORITES,
                    dismiss = { actions = null },
                    action = { operation ->
                        actions = null
                        if (target.inFavorites) playShortcut(target.id, operation)
                        else if (operation == FavoriteAction.RESTART) {
                            val key = navigator.current.value
                            val current = navigator.structure.actions(key, model.prefs, drives, channels)
                            val file = navigator.structure.file(key)
                            if (current?.id == target.id && file != null) queue(file, restart = true)
                            else toast(R.string.action_unavailable)
                        }
                    },
                    hidden = {
                        if (target.isApp && menu == Menu.APPS) {
                            val list = Favorites.visibleApps(model.apps, p)
                            val index = list.indexOfFirst { it.id == target.id }
                            initial = (list.getOrNull(index + 1) ?: list.getOrNull(index - 1))?.id
                        }
                        actions = null
                    },
                )
            }
        }
    }

    if (player != null) {
        PlayerScreen(player.items, player.startIndex, testingMuted,
            fromBeginning = player.fromBeginning,
            onLiveChannel = { if (!fromFavorite) liveSelection = player.volume to it }) { model.player = null }
    }
}

/** Only the previously and newly highlighted rows observe a changed value. */
@Composable
internal fun highlight(row: SectionRow, selection: State<String>): String {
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
