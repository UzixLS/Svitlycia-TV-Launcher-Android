package org.quiettv.launcher.home

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.quiettv.launcher.channels.*

internal const val LISTINGS_PERMISSION = "android.permission.READ_TV_LISTINGS"

internal enum class FeedsState { NO_ACCESS, LOADING, AVAILABLE, FAILURE }

/** A specific user gesture opens the picker. At home only pinned channels stay in memory. */
internal class AppFeeds(
    private val context: Context,
    private val scope: CoroutineScope,
    initial: Set<String>,
) {
    private val provider = ChannelProvider(context)
    private var chosen = initial
    private var resumed = false
    private var editing = false
    private var observer: Job? = null

    var status by mutableStateOf(FeedsState.NO_ACCESS)
        private set
    var candidates by mutableStateOf(emptyList<AppChannel>())
        private set
    var selected by mutableStateOf(emptyList<AppChannel>())
        private set

    private fun allowed() =
        context.checkSelfPermission(LISTINGS_PERMISSION) == PackageManager.PERMISSION_GRANTED

    fun foreground(value: Boolean) {
        resumed = value
        refresh()
    }

    fun inspect(value: Boolean) {
        editing = value
        if (!value) candidates = emptyList()
        refresh()
    }

    fun choose(keys: Set<String>) {
        chosen = keys
        selected = (if (editing) candidates else selected).filter { it.key in keys }
        if (!editing) refresh()
    }

    fun open(card: ChannelCard): Boolean {
        if (!allowed()) {
            refresh()
            return false
        }
        if (selected.none { card in it.cards }) return false
        return provider.open(card)
    }

    private fun clear(next: FeedsState) {
        candidates = emptyList()
        selected = emptyList()
        status = next
    }

    /** While paused, stop observing. Keep existing rows for the return focus. */
    fun refresh() {
        observer?.cancel()
        observer = null
        if (!resumed) return
        if (!editing && chosen.isEmpty() || !allowed()) {
            clear(FeedsState.NO_ACCESS)
            return
        }
        if (editing && candidates.isEmpty()) status = FeedsState.LOADING
        observer = scope.launch {
            try {
                provider.observe().conflate().collect {
                    val channels = withContext(Dispatchers.IO) { provider.read() }
                    ensureActive()
                    if (editing) candidates = channels
                    selected = channels.filter { it.key in chosen }
                    status = FeedsState.AVAILABLE
                    // Coalesce bursts while an app updates an entire row.
                    delay(450L)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                clear(if (allowed()) FeedsState.FAILURE else FeedsState.NO_ACCESS)
            }
        }
    }
}
