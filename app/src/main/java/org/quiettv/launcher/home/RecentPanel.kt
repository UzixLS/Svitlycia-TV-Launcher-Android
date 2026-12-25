package org.quiettv.launcher.home

import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import org.quiettv.launcher.R
import org.quiettv.launcher.favorites.FavoriteItem

/** The menu always includes the full history, independent of Home visibility and section limits. */
@Composable
internal fun RecentPanel(
    items: List<FavoriteItem>, initial: String?, recording: Boolean, loading: Boolean,
    open: (String) -> Unit, back: () -> Unit,
    focus: (String) -> Unit, confirm: (KeyEvent, Choice) -> Unit,
) {
    val context = LocalContext.current
    fun t(id: Int) = context.getString(id)
    val choices = items.map { item ->
        val kind = t(item.kind.description())
        Choice(item.id, item.title, if (item.available) kind else t(R.string.favorite_unavailable),
            symbol = item.kind.icon(), holdable = true) { open(item.id) }
    }.ifEmpty { listOf(Choice("back", t(R.string.go_back), apply = back)) }
    val help = when {
        loading -> R.string.action_resolving
        !recording -> R.string.recent_off
        items.isEmpty() -> R.string.recent_empty
        else -> R.string.recent_help
    }
    val hint = if (items.isEmpty() || !recording) {
        val path = listOf(R.string.launcher_settings, R.string.sections, R.string.recent).joinToString(" → ") { t(it) }
        t(help) + "\n" + path
    } else t(help)
    Options(t(R.string.recent), choices, hint, initial,
        onFocus = { focus(choices[it].id) }, confirmDown = confirm)
}
