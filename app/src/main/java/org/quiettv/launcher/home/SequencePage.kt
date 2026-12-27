package org.quiettv.launcher.home

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteState
import org.quiettv.launcher.favorites.Favorites

private fun HomeModel.isCurrent(target: ItemActions): Boolean = when {
    target.inFavorites -> shortcut(target.id, ShortcutOrigin.FAVORITES) == target.link
    target.inHistory -> shortcut(target.id, ShortcutOrigin.RECENT) == target.link
    else -> true
}

private suspend fun HomeModel.prepareSequence(target: ItemActions, recursive: Boolean): PlaySequence? {
    if (!target.canSequence || !isCurrent(target)) return null
    val unloaded = target.item.state == FavoriteState.UNLOADED
    if (unloaded) {
        val origin = if (target.inFavorites) ShortcutOrigin.FAVORITES else ShortcutOrigin.RECENT
        if (!revealFavorite(target.id, origin)) return null
    }
    val volume = volumes.singleOrNull { it.id == target.item.volume && it.status == VolumeStatus.READY } ?: return null
    val preferences = prefs
    return withContext(Dispatchers.Default) {
        val item = if (unloaded) target.link?.let { Favorites.resolveEntry(volume, it) } else target.item
        val selected = if (unloaded) item?.entry else target.currentFile(listOf(volume))
        if (selected == null || item == null) return@withContext null
        val contents = when {
            volume.id.isNetworkSection() && !unloaded -> network.filesForPlayback(volume, selected)
            selected.kind != Kind.FOLDER -> volume.visibleSiblings(item.parents)
            else -> selected.children
        }
        PlaySequence(volume, preferences, selected, contents, recursive, target.inFavorites)
    }
}

@Composable
internal fun SequencePage(
    model: HomeModel, target: ItemActions, recursive: Boolean, cancel: () -> Unit, dismiss: () -> Unit,
) {
    val owner = LocalActivity.current ?: return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val request = remember { model.homeRequest }
    // A remounted USB drive can reuse the same volume ID while the type menu is open.
    val snapshot = remember { model.volumes.singleOrNull { it.id == target.item.volume }?.entries }
    var plan by remember { mutableStateOf<PlaySequence?>(null) }
    var selected by remember { mutableStateOf<Kind?>(null) }
    var cancelled by remember { mutableStateOf(false) }
    fun back() {
        cancelled = true
        cancel()
    }
    fun fail(message: Int) {
        if (cancelled) return
        Toast.makeText(owner, message, Toast.LENGTH_SHORT).show()
        back()
    }
    BackHandler { back() }
    LaunchedEffect(selected) {
        try {
            val queue = plan ?: model.prepareSequence(target, recursive)
                ?: return@LaunchedEffect fail(R.string.action_unavailable)
            if (queue.choices.isEmpty()) return@LaunchedEffect fail(R.string.sequence_empty)
            val kind = selected ?: queue.choices.singleOrNull()
            if (kind == null) {
                plan = queue
                return@LaunchedEffect
            }
            val playback = withContext(Dispatchers.Default) { queue.start(kind, model.network::filesForPlayback) }
            currentCoroutineContext().ensureActive()
            if (cancelled || model.homeRequest != request || model.player != null ||
                lifecycle.currentState != Lifecycle.State.RESUMED || !owner.hasWindowFocus()
            ) return@LaunchedEffect back()
            if (!model.isCurrent(target) || model.volumes.none {
                    it.id == queue.source.id && it.sourceToken == queue.source.sourceToken &&
                        it.status == VolumeStatus.READY && (it.id.isNetworkSection() || it.entries === snapshot)
                }
            ) return@LaunchedEffect fail(R.string.action_unavailable)
            if (playback == null) return@LaunchedEffect fail(R.string.sequence_empty)
            model.openPlayback(playback, fromRecent = false)
            dismiss()
        } catch (_: CancellationException) {
            // A share refresh may cancel just its lookup, leaving this screen alive.
            currentCoroutineContext().ensureActive()
            fail(R.string.action_unavailable)
        } catch (_: Exception) {
            fail(R.string.action_network_failed)
        }
    }

    if (plan != null && selected == null) {
        Options(target.title, listOf(
            Choice("sequence_video", stringResource(R.string.sequence_video)) { selected = Kind.VIDEO },
            Choice("sequence_audio", stringResource(R.string.sequence_audio)) { selected = Kind.AUDIO },
        ), "", "sequence_video")
    } else {
        Options(target.title, listOf(
            Choice("cancel", stringResource(R.string.action_cancel)) { back() },
        ), stringResource(R.string.action_resolving), "cancel")
    }
}
