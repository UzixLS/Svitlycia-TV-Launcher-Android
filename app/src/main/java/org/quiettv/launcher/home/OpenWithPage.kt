package org.quiettv.launcher.home

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.data.Volume
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteState
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.openwith.OpenMediaGrant
import org.quiettv.launcher.openwith.Viewer
import org.quiettv.launcher.openwith.stillHandles
import org.quiettv.launcher.openwith.viewers

/** Keep only the selected leaf. A menu left open across a catalogue refresh may no longer be valid. */
internal fun ItemActions.currentFile(volumes: List<Volume>): Entry? {
    val volume = volumes.singleOrNull { it.id == item.volume && it.status == VolumeStatus.READY } ?: return null
    if (item.state == FavoriteState.UNLOADED && link != null) return Favorites.resolveEntry(volume, link)?.entry
    val original = item.entry ?: return null
    val current = volume.visibleSiblings(item.parents).singleOrNull { it.id == original.id } ?: return null
    if (current.kind != original.kind || current.modified != original.modified ||
        current.size != original.size || current.uri != original.uri || current.live != null) return null
    if (link != null && Favorites.entry(volume, current)?.id != link.id) return null
    return current
}

private suspend fun HomeModel.externalFile(target: ItemActions): Entry? {
    if (!target.canOpenWith) return null
    if (target.inFavorites || target.inHistory) {
        val origin = if (target.inFavorites) ShortcutOrigin.FAVORITES else ShortcutOrigin.RECENT
        if (shortcut(target.id, origin) != target.link) return null
        if (target.item.state == FavoriteState.UNLOADED) {
            val current = volumes
            val loaded = withContext(Dispatchers.Default) { target.currentFile(current) }
            if (loaded != null && OpenMediaGrant.isSupported(loaded)) return loaded
            if (!revealFavorite(target.id, origin)) return null
        }
    }
    val snapshot = volumes
    return withContext(Dispatchers.Default) { target.currentFile(snapshot) }
        ?.takeIf(OpenMediaGrant::isSupported)
}

@Composable
internal fun OpenWithPage(
    model: HomeModel, target: ItemActions, onCancel: () -> Unit, dismiss: () -> Unit,
) {
    val owner = LocalActivity.current ?: return
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var candidates by remember(target) { mutableStateOf<List<Viewer>?>(null) }
    var selected by remember(target) { mutableStateOf<Viewer?>(null) }
    var cancelled by remember(target) { mutableStateOf(false) }

    fun cancel() {
        cancelled = true
        onCancel()
    }

    // Only an explicit selection can create a grant. Back, HOME or a detached screen wins a race
    // with an outstanding SMB read, even if a blocking network call returns after cancellation.
    LaunchedEffect(target, selected) {
        val viewer = selected
        fun foreground() = !cancelled && lifecycle.currentState == Lifecycle.State.RESUMED &&
            owner.hasWindowFocus()
        fun fail(message: Int) {
            if (!cancelled) {
                Toast.makeText(owner, context.getString(message), Toast.LENGTH_SHORT).show()
                cancel()
            }
        }
        try {
            val entry = model.externalFile(target)
            if (entry == null) {
                fail(R.string.open_with_unavailable)
            } else if (viewer == null) {
                candidates = viewers(context, entry)
            } else if (!OpenMediaGrant.verify(context, entry)) {
                fail(R.string.open_with_unavailable)
            } else if (!stillHandles(context, entry, viewer.component)) {
                fail(R.string.open_with_error)
            } else {
                val snapshot = model.volumes
                val current = withContext(Dispatchers.Default) { target.currentFile(snapshot) }
                currentCoroutineContext().ensureActive()
                when {
                    !foreground() -> if (!cancelled) cancel()
                    current != entry || model.volumes.singleOrNull { it.id == target.item.volume } !==
                        snapshot.singleOrNull { it.id == target.item.volume } -> fail(R.string.open_with_unavailable)
                    else -> {
                        model.externalViewer.launch(owner, entry, viewer.component)
                        dismiss()
                    }
                }
            }
        } catch (cancelledRead: CancellationException) {
            throw cancelledRead
        } catch (_: Exception) {
            fail(R.string.open_with_error)
        }
    }

    val apps = candidates
    if (apps == null || selected != null) {
        BackHandler(onBack = ::cancel)
        Options(stringResource(R.string.action_open_with),
            listOf(Choice("cancel", stringResource(R.string.action_cancel), apply = ::cancel)),
            stringResource(R.string.open_with_loading), "cancel", positionKey = null)
    } else {
        OpenWithPanel(target.title, apps, onCancel = ::cancel) {
            if (!cancelled && selected == null) selected = it
        }
    }
}
