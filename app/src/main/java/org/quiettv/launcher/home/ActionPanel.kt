package org.quiettv.launcher.home

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.favorites.*
import org.quiettv.launcher.player.PlaybackHistory
import org.quiettv.launcher.prefs.Preferences

internal fun Volume.visibleSiblings(parents: List<String>): List<Entry> {
    var files = entries
    for (id in parents) files = files.firstOrNull { it.id == id }?.children ?: return emptyList()
    return files
}

private enum class ActionPage { MENU, INFO, MOVE, HIDE, OPEN_WITH, SEQUENCE }

@Composable
internal fun ActionPanel(
    model: HomeModel, target: ItemActions, favorites: List<FavoriteItem>,
    dismiss: () -> Unit, action: (FavoriteAction) -> Unit, hidden: () -> Unit,
    allowHide: Boolean = true,
) {
    val context = LocalContext.current
    val owner = LocalActivity.current ?: return
    fun t(id: Int) = context.getString(id)
    fun toast(id: Int) = Toast.makeText(owner, t(id), Toast.LENGTH_SHORT).show()
    val p = model.prefs
    val item = target.item
    val saved = target.id in p.favorites
    var page by remember(target) { mutableStateOf(ActionPage.MENU) }
    var recursive by remember(target) { mutableStateOf(false) }
    var selected by remember(target) { mutableStateOf("info") }
    val recorded by produceState(false, target) {
        val entry = item.entry
        if (entry != null && item.kind == FavoriteKind.VIDEO && entry.live == null) {
            value = withContext(Dispatchers.IO) { PlaybackHistory.local(context).hasPosition(entry) }
        }
    }
    fun closePage() {
        if (page == ActionPage.MENU) dismiss() else page = ActionPage.MENU
    }
    fun commit(next: Preferences, message: Int) {
        if (next == model.prefs) toast(R.string.action_failed)
        else {
            model.update(next)
            toast(message)
        }
    }

    BackHandler { closePage() }
    key(page) {
        when (page) {
            ActionPage.SEQUENCE -> SequencePage(model, target, recursive, cancel = ::closePage, dismiss = dismiss)
            ActionPage.OPEN_WITH -> OpenWithPage(model, target, onCancel = ::closePage, dismiss = dismiss)
            ActionPage.INFO -> {
                val detail = remember(target) { target.info(context, model.selectedChannels) }
                Options(target.title, listOf(Choice("back", t(R.string.go_back)) { closePage() }),
                    detail, "back", titleLines = 3)
            }
            ActionPage.HIDE -> {
                Options(t(R.string.action_hide_prompt), listOf(
                    Choice("cancel", t(R.string.action_cancel)) { closePage() },
                    Choice("hide", t(R.string.action_hide), symbol = Icons.Rounded.VisibilityOff) {
                        commit(target.hide(model.prefs), R.string.action_dismissed)
                        hidden()
                    },
                ), target.title + "\n" + t(R.string.action_hide_help), "cancel")
            }
            ActionPage.MOVE -> MoveFavorite(target, favorites) { to ->
                val latest = model.prefs
                val at = latest.favorites.indexOf(target.id)
                if (at >= 0 && to in latest.favorites.indices) model.update(latest.reorder(target.id, to - at))
                dismiss()
            }
            ActionPage.MENU -> {
                val rows = mutableListOf<Choice>()
                rows += Choice("info", t(R.string.action_info), next = true, symbol = Icons.Rounded.Info) {
                    selected = "info"
                    page = ActionPage.INFO
                }
                if (recorded && !target.inHistory) {
                    rows += Choice("start", t(R.string.action_restart), symbol = Icons.Rounded.Replay) {
                        action(FavoriteAction.RESTART)
                    }
                }
                if (target.canSequence) {
                    val folder = item.kind == FavoriteKind.FOLDER
                    val label = if (folder) R.string.sequence_folder else R.string.sequence_here
                    rows += Choice("sequence", t(label), symbol = Icons.Rounded.PlayArrow) {
                        selected = "sequence"
                        recursive = false
                        page = ActionPage.SEQUENCE
                    }
                    if (folder) {
                        rows += Choice("sequence_tree", t(R.string.sequence_tree),
                            symbol = Icons.AutoMirrored.Rounded.PlaylistPlay) {
                            selected = "sequence_tree"
                            recursive = true
                            page = ActionPage.SEQUENCE
                        }
                    }
                }
                if (target.canOpenWith) {
                    rows += Choice("open_with", t(R.string.action_open_with), next = true,
                        symbol = Icons.AutoMirrored.Rounded.OpenInNew) {
                        selected = "open_with"
                        page = ActionPage.OPEN_WITH
                    }
                }
                if (saved || item.app != null || target.link != null) {
                    rows += Choice("pin", t(if (saved) R.string.action_unpin else R.string.action_pin),
                        symbol = if (saved) Icons.Rounded.Star else Icons.Rounded.StarBorder) {
                        commit(target.pin(model.prefs), if (saved) R.string.action_removed else R.string.action_saved)
                        dismiss()
                    }
                }
                if (target.inFavorites && favorites.size > 1) {
                    rows += Choice("move", t(R.string.action_move), next = true, symbol = Icons.Rounded.SwapVert) {
                        selected = "move"
                        page = ActionPage.MOVE
                    }
                }
                if (target.canLocate) {
                    rows += Choice("locate", t(R.string.action_locate), symbol = Icons.Rounded.FolderOpen) {
                        action(FavoriteAction.LOCATE)
                    }
                }
                item.app?.let { app ->
                    rows += Choice("settings", t(R.string.action_settings), next = true, symbol = Icons.Rounded.Settings) {
                        if (openAppDetails(owner, app)) dismiss() else toast(R.string.unavailable)
                    }
                }
                val id = target.playlistId
                val subscription = target.link
                if (id != null && (subscription == null || model.volumes.any { volume ->
                        volume.id == subscription.source && volume.sourceToken == subscription.sourceToken
                    })
                ) {
                    val refs by model.iptv.playlists.collectAsState()
                    val ref = refs.firstOrNull { it.id == id }
                    if (ref != null) {
                        var submitted by remember(target) { mutableStateOf(false) }
                        val status = when {
                            ref.phase == 1 -> context.getString(R.string.iptv_checking, ref.checked, ref.total)
                            ref.phase == 2 -> context.getString(R.string.iptv_rechecking, ref.checked, ref.total)
                            ref.busy -> t(R.string.iptv_refreshing)
                            ref.error != null -> t(R.string.iptv_error)
                            ref.pending -> t(R.string.iptv_paused)
                            submitted -> t(R.string.action_refreshed)
                            else -> ""
                        }
                        rows += Choice("refresh", t(R.string.action_refresh), status, symbol = Icons.Rounded.Refresh) {
                            if (!ref.busy && model.iptv.playlists.value.any { it.id == id && !it.busy }) {
                                model.iptv.refresh(id)
                                submitted = true
                            }
                        }
                    }
                }
                if (target.inHistory) {
                    rows += Choice("remove", t(R.string.recent_remove), symbol = Icons.Rounded.DeleteOutline) {
                        model.removeRecent(target.id)
                        toast(R.string.recent_removed)
                        dismiss()
                    }
                } else if (!target.inFavorites && allowHide && (item.app != null || target.link != null)) {
                    rows += Choice("hide", t(R.string.action_hide), next = true, symbol = Icons.Rounded.VisibilityOff) {
                        selected = "hide"
                        page = ActionPage.HIDE
                    }
                }
                val help = listOfNotNull(
                    t(item.kind.description()),
                    target.source(model.selectedChannels).takeIf { it.isNotBlank() && !target.isApp },
                    t(R.string.favorite_unavailable).takeUnless { item.available },
                ).joinToString(" · ")
                Options(target.title, rows, help, selected, titleLines = 2)
            }
        }
    }
}

@Composable
private fun MoveFavorite(target: ItemActions, favorites: List<FavoriteItem>, save: (Int) -> Unit) {
    val context = LocalContext.current
    val from = favorites.indexOfFirst { it.id == target.id }
    if (from < 0) {
        LaunchedEffect(Unit) { save(-1) }
        return
    }
    var to by remember(target) { mutableIntStateOf(from) }
    val at = to.coerceIn(favorites.indices)
    val choices = favorites.toMutableList().apply { add(at, removeAt(from)) }.mapIndexed { index, item ->
        val label = Favorites.safeTitle(item.title).ifBlank { "…" }
        Choice(item.id, label, (index + 1).toString(), app = item.app,
            symbol = when {
                item.id == target.id -> Icons.Rounded.SwapVert
                !item.available -> Icons.Rounded.LinkOff
                item.app != null -> null
                else -> item.kind.icon()
            }) { save(index) }
    }
    Options(
        context.getString(R.string.action_position, at + 1, choices.size),
        choices, context.getString(R.string.action_move_help), target.id,
        reorder = { delta -> to = (to + delta).coerceIn(choices.indices) },
    )
}

@Composable
internal fun HiddenItemsPanel(model: HomeModel, exit: () -> Unit) {
    val p = model.prefs
    val context = LocalContext.current
    fun t(id: Int) = context.getString(id)
    val rows = mutableListOf<Choice>()
    var index by remember { mutableIntStateOf(0) }
    fun row(id: String, name: String, section: String) {
        val position = rows.size
        rows += Choice(id, name, section, symbol = Icons.Rounded.VisibilityOff) {
            index = position
            model.update(model.prefs.unhide(id))
            Toast.makeText(context, t(R.string.action_shown), Toast.LENGTH_SHORT).show()
        }
    }
    p.hiddenApps.forEach { (id, name) -> row(id, name, t(R.string.apps)) }
    p.hidden.forEach { (id, link) -> row(id, link.title, link.sourceTitle.ifBlank { t(link.kind.description()) }) }
    val empty = rows.isEmpty()
    if (empty) rows += Choice("back", t(R.string.go_back), apply = exit)
    Options(t(R.string.action_hidden), rows, t(if (empty) R.string.action_hidden_empty else R.string.action_restore_help),
        rows[index.coerceIn(rows.indices)].id)
}
