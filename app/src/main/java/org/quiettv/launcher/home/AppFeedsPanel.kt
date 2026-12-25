package org.quiettv.launcher.home

import android.content.Intent
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import org.quiettv.launcher.R

@Composable
internal fun AppFeedsPanel(model: HomeModel) {
    val context = LocalContext.current
    val owner = LocalActivity.current ?: return
    val feeds = model.feeds
    var denied by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        denied = !granted
        feeds.refresh()
    }
    DisposableEffect(feeds) {
        feeds.inspect(true)
        onDispose { feeds.inspect(false) }
    }
    fun t(id: Int) = context.getString(id)
    fun permissions() {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${owner.packageName}".toUri())
        runCatching { owner.startActivity(intent) }.onFailure {
            Toast.makeText(owner, t(R.string.unavailable), Toast.LENGTH_SHORT).show()
        }
    }
    val entries = feeds.candidates
    val active = model.prefs.channels
    val options = buildList {
        when (feeds.status) {
            FeedsState.NO_ACCESS -> add(Choice("grant", t(R.string.channels_allow)) {
                runCatching { request.launch(LISTINGS_PERMISSION) }.onFailure { denied = true }
            })
            FeedsState.LOADING -> add(Choice("loading", t(R.string.channels_loading)) {})
            FeedsState.FAILURE -> add(Choice("retry", t(R.string.channels_refresh)) { feeds.refresh() })
            FeedsState.AVAILABLE -> {
                for (entry in entries) {
                    val count = if (entry.cards.isEmpty()) t(R.string.channels_wait)
                        else context.getString(R.string.channels_count, entry.cards.size)
                    add(Choice(entry.key, entry.title, count, tick = entry.key in active) {
                        model.update(model.prefs.toggleChannel(entry.key))
                    })
                }
                add(Choice("refresh", t(R.string.channels_refresh)) { feeds.refresh() })
            }
        }
        if (active.any { key -> entries.none { it.key == key } } && feeds.status != FeedsState.LOADING) {
            add(Choice("clear", t(R.string.channels_hide)) { model.update(model.prefs.copy(channels = emptySet())) })
        }
        if (feeds.status != FeedsState.LOADING) {
            add(Choice("permissions", t(R.string.app_access), next = true) { permissions() })
        }
    }
    val help = when (feeds.status) {
        FeedsState.NO_ACCESS -> if (denied) R.string.channels_denied else R.string.channels_about
        FeedsState.LOADING -> R.string.channels_about
        FeedsState.FAILURE -> R.string.channels_error
        FeedsState.AVAILABLE -> if (entries.isEmpty()) R.string.channels_empty else R.string.channels_choose
    }
    key(feeds.status) {
        Options(t(R.string.channels), options, t(help), entries.firstOrNull()?.key,
            positionKey = "main".takeIf { feeds.status == FeedsState.AVAILABLE })
    }
}
