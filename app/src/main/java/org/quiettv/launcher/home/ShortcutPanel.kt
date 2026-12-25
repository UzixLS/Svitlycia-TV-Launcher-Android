package org.quiettv.launcher.home

import android.content.Context
import android.view.KeyEvent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import org.quiettv.launcher.R
import org.quiettv.launcher.data.TvApp
import org.quiettv.launcher.prefs.ShortcutGroup
import org.quiettv.launcher.prefs.changeShortcut

internal fun supportedShortcut(code: Int): Boolean = ShortcutGroup.find(code) != null

internal sealed interface ShortcutPage {
    data object Overview : ShortcutPage
    data object Capture : ShortcutPage
    data class PickApp(val code: Int) : ShortcutPage

    /** Only the first fresh key down after opening Capture can enter the app picker. */
    fun capture(code: Int, action: Int, repeat: Int, canceled: Boolean): ShortcutPage =
        if (this == Capture && action == KeyEvent.ACTION_DOWN && repeat == 0 &&
            !canceled && supportedShortcut(code)
        ) PickApp(code) else this
}

private fun Context.buttonName(code: Int): String {
    val group = requireNotNull(ShortcutGroup.find(code))
    val label = when (group) {
        ShortcutGroup.FUNCTION -> R.string.shortcut_function
        ShortcutGroup.BUTTON -> R.string.shortcut_button
        ShortcutGroup.VIDEO -> R.string.shortcut_video
        ShortcutGroup.FEATURED -> R.string.shortcut_featured
        ShortcutGroup.DEMO -> R.string.shortcut_demo
    }
    return getString(label, code - group.codes.first + 1, code)
}

@Composable
internal fun ShortcutPanel(model: HomeModel, onGlobal: () -> Unit, done: () -> Unit) {
    val context = LocalContext.current
    val apps = model.apps
    val installed = remember(apps) { apps.associateBy { it.id } }
    val shortcuts = model.prefs.shortcuts
    var page by remember { mutableStateOf<ShortcutPage>(ShortcutPage.Overview) }
    var selected by remember { mutableStateOf("add") }
    val focusAdded = rememberAddedOptionFocus()

    fun back() {
        if (page == ShortcutPage.Overview) done() else page = ShortcutPage.Overview
    }

    fun assign(code: Int, app: String?) {
        val prefs = model.prefs
        val available = model.apps.mapTo(mutableSetOf()) { it.id }
        val updated = prefs.shortcuts.changeShortcut(code, app, available)
        if (updated != prefs.shortcuts) model.update(prefs.copy(shortcuts = updated))
        selected = if (code in updated) "button:$code" else "add"
        if (code in updated) focusAdded(selected)
        page = ShortcutPage.Overview
    }

    BackHandler { back() }
    key(page) {
        when (val current = page) {
            ShortcutPage.Overview -> {
                val choices = buildList<Choice> {
                    add(Choice("add", context.getString(R.string.shortcut_add), symbol = Icons.Rounded.Add) {
                        selected = "add"
                        page = ShortcutPage.Capture
                    })
                    for (code in shortcuts.keys.filter(::supportedShortcut).sorted()) {
                        val app = shortcuts[code]?.let(installed::get)
                        val id = "button:$code"
                        add(Choice(
                            id, context.buttonName(code),
                            value = app?.title ?: context.getString(R.string.shortcut_missing),
                            app = app, next = true,
                        ) {
                            selected = id
                            page = ShortcutPage.PickApp(code)
                        })
                    }
                    add(Choice("global", context.getString(R.string.global_shortcuts), next = true) {
                        selected = "global"
                        onGlobal()
                    })
                }
                Options(
                    context.getString(R.string.shortcuts), choices,
                    context.getString(R.string.shortcut_help), selected,
                )
            }
            ShortcutPage.Capture -> {
                Box(Modifier.fillMaxSize().onPreviewKeyEvent {
                    val event = it.nativeKeyEvent
                    if (page != ShortcutPage.Capture || !event.hasNoModifiers() || !supportedShortcut(event.keyCode)) {
                        if (page == ShortcutPage.Capture && event.action == KeyEvent.ACTION_DOWN &&
                            event.repeatCount == 0 && !event.isCanceled && event.hasNoModifiers() && !event.isSystem &&
                            event.keyCode !in setOf(
                                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP,
                                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_ENTER,
                                KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_A,
                            )
                        ) {
                            // Show only the numeric code during explicit setup. Never store unknown keys.
                            Toast.makeText(context, context.getString(R.string.unsupported_key, event.keyCode),
                                Toast.LENGTH_SHORT).show()
                        }
                        false // Back, volume and other ordinary controls keep their normal behavior.
                    } else {
                        page = page.capture(event.keyCode, event.action, event.repeatCount, event.isCanceled)
                        true
                    }
                }) {
                    Options(
                        context.getString(R.string.shortcut_capture),
                        listOf(Choice("cancel", context.getString(R.string.shortcut_cancel)) { back() }),
                        context.getString(R.string.shortcut_capture_help), null, positionKey = null,
                    )
                }
            }
            is ShortcutPage.PickApp -> {
                val code = current.code
                val previous = shortcuts[code]
                val choices = buildList<Choice> {
                    fun option(app: TvApp) {
                        add(Choice("app:${app.id}", app.title, app = app, tick = app.id == previous) {
                            assign(code, app.id)
                        })
                    }
                    if (previous != null) {
                        val active = installed[previous]
                        if (active != null) option(active)
                        else add(Choice("cancel", context.getString(R.string.shortcut_cancel)) { back() })
                        add(Choice("remove", context.getString(R.string.shortcut_remove), symbol = Icons.Rounded.LinkOff) {
                            assign(code, null)
                        })
                    }
                    apps.filterNot { it.id == previous }.forEach { option(it) }
                    if (isEmpty()) add(Choice("empty", context.getString(R.string.no_apps)) { back() })
                }
                Options(context.buttonName(code), choices, context.getString(R.string.shortcut_pick), null,
                    positionKey = null)
            }
        }
    }
}
