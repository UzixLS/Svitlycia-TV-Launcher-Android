package org.quiettv.launcher.home

import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import org.quiettv.launcher.R
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.favorites.Favorites
import org.quiettv.launcher.openwith.Viewer

/** An installed app supplies its own display name. Keep it on one line in the chooser. */
internal fun externalLabel(label: String, packageName: String): String =
    label.take(160).dropLastWhile { it.isHighSurrogate() }
        .filterNot { it.isISOControl() || it in '\u202A'..'\u202E' || it in '\u2066'..'\u2069' }
        .trim().ifBlank { packageName }

/** A single match still requires OK. No preference or last-used app is stored. */
@Composable
internal fun OpenWithPanel(
    title: String, apps: List<Viewer>, onCancel: () -> Unit, onSelect: (Viewer) -> Unit,
) {
    BackHandler(onBack = onCancel)
    val recipients = remember(apps) {
        apps.distinctBy { it.component }.map { app ->
            app to externalLabel(app.label, app.component.packageName)
        }
    }
    val counts = remember(recipients) { recipients.groupingBy { it.second.lowercase() }.eachCount() }
    val choices = recipients.map { (app, label) ->
        val id = app.component.flattenToString()
        val native = app.icon?.let { TvApp(id, label, it) }
        val suffix = if (counts.getValue(label.lowercase()) > 1) app.component.packageName else ""
        Choice(id, label, suffix, app = native,
            symbol = if (native == null) Icons.Rounded.Apps else null) { onSelect(app) }
    } + Choice("cancel", stringResource(R.string.action_cancel), apply = onCancel)
    val hint = stringResource(if (recipients.isEmpty()) R.string.open_with_none else R.string.open_with_hint)
    val file = Favorites.safeTitle(title)
    Options(
        stringResource(R.string.action_open_with), choices,
        if (file.isEmpty()) hint else "$file\n$hint", choices.first().id, positionKey = null,
    )
}
