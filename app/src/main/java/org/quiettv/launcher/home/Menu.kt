package org.quiettv.launcher.home

import android.app.Activity
import android.content.Intent
import androidx.core.net.toUri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.launch
import org.quiettv.launcher.R
import org.quiettv.launcher.data.*
import org.quiettv.launcher.prefs.*

enum class Menu(val title: Int, val parent: Menu? = null) {
    APPS(R.string.apps), SETTINGS(R.string.settings), FAVORITES(R.string.edit_favorites, SETTINGS),
    THEME(R.string.theme, SETTINGS), SIZE(R.string.text_size, SETTINGS), BACKGROUND(R.string.background, SETTINGS),
    LANGUAGE(R.string.language, SETTINGS), MEDIA(R.string.media, SETTINGS), DRIVES(R.string.drives, MEDIA),
    LAYOUT(R.string.layout, MEDIA), SESSIONS(R.string.remote_players, SETTINGS), ABOUT(R.string.about, SETTINGS),
}

@Composable
fun MenuPanel(
    model: HomeModel, menu: Menu, wallpaper: Wallpaper,
    initial: String?, onMenu: (Menu?, String?) -> Unit,
    permission: () -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalActivity.current ?: return
    val scope = rememberCoroutineScope()
    val p = model.prefs
    fun t(id: Int) = context.getString(id)
    fun fail(id: Int = R.string.unavailable) = Toast.makeText(owner, t(id), Toast.LENGTH_SHORT).show()
    fun choose(value: Preferences) {
        model.update(value)
        onMenu(menu.parent, menu.name)
    }
    val photo = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        when (result.resultCode) {
            Activity.RESULT_OK -> choose(
                model.prefs.copy(backdrop = Backdrop.PHOTO, photoToken = System.currentTimeMillis())
            )
            Activity.RESULT_CANCELED -> Unit
            else -> fail(R.string.bg_fail)
        }
    }
    val modes = listOf(R.string.theme_auto, R.string.theme_light, R.string.theme_dark)
    val fonts = listOf(R.string.text_normal, R.string.text_large, R.string.text_xlarge)
    val backgrounds = listOf(R.string.default_bg, R.string.bg_blue, R.string.bg_green, R.string.bg_gray, R.string.bg_warm, R.string.bg_image)
    val languages = linkedMapOf("" to t(R.string.language_auto), "ru" to "Русский", "uk" to "Українська", "en" to "English")
    val access = when (model.access) {
        Access.NONE -> R.string.no_access
        Access.PARTIAL -> R.string.media_partial
        Access.FULL -> R.string.all_access
    }
    val options = buildList<Choice> {
        fun link(dest: Menu, detail: String = "") {
            add(Choice(dest.name, t(dest.title), detail, next = true) { onMenu(dest, null) })
        }
        fun flag(id: Int, value: Boolean, change: () -> Unit) {
            add(Choice(id.toString(), t(id), t(if (value) R.string.enabled else R.string.disabled), apply = change))
        }
        when (menu) {
            Menu.SETTINGS -> {
                link(Menu.FAVORITES)
                link(Menu.MEDIA)
                link(Menu.THEME, t(modes[p.mode.ordinal]))
                link(Menu.BACKGROUND, t(if (p.backdrop == Backdrop.PHOTO) R.string.bg_photo else backgrounds[p.backdrop.ordinal]))
                link(Menu.SIZE, t(fonts[p.scale]))
                link(Menu.LANGUAGE, languages[p.language].orEmpty())
                link(Menu.SESSIONS)
                add(Choice("android", t(R.string.system_settings), next = true) {
                    if (!openSystemSettings(owner)) fail()
                })
                link(Menu.ABOUT)
            }
            Menu.THEME -> Mode.entries.forEach { mode ->
                add(Choice(mode.name, t(modes[mode.ordinal]), tick = mode == p.mode) {
                    choose(p.copy(mode = mode))
                })
            }
            Menu.SIZE -> fonts.forEachIndexed { index, id ->
                add(Choice(id.toString(), t(id), tick = index == p.scale) { choose(p.copy(scale = index)) })
            }
            Menu.LANGUAGE -> languages.forEach { (code, name) ->
                add(Choice("lang$code", name, tick = p.language == code) { choose(p.copy(language = code)) })
            }
            Menu.BACKGROUND -> Backdrop.entries.forEach { bg ->
                add(Choice(bg.name, t(backgrounds[bg.ordinal]), tick = p.backdrop == bg) {
                    if (bg == Backdrop.PHOTO) {
                        runCatching {
                            photo.launch(Intent(owner, WallpaperImportActivity::class.java))
                        }.onFailure { fail() }
                    } else {
                        if (p.backdrop == Backdrop.PHOTO) scope.launch { wallpaper.remove() }
                        choose(p.copy(backdrop = bg, photoToken = 0))
                    }
                })
            }
            Menu.MEDIA -> {
                link(Menu.LAYOUT, t(if (p.grid) R.string.tiles else R.string.list))
                link(Menu.DRIVES)
                listOf(
                    R.string.show_video to Kind.VIDEO, R.string.show_photo to Kind.PHOTO,
                    R.string.show_audio to Kind.AUDIO, R.string.show_other to Kind.OTHER,
                ).forEach { (id, kind) ->
                    val enabled = kind in p.types
                    flag(id, enabled) {
                        model.update(p.copy(types = if (enabled) p.types - kind else p.types + kind))
                    }
                }
                add(Choice("permit", t(R.string.media_access), t(access), next = true, apply = permission))
                add(Choice("permissions", t(R.string.app_access), next = true) {
                    runCatching {
                        owner.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${owner.packageName}".toUri()))
                    }.onFailure { fail() }
                })
            }
            Menu.LAYOUT -> listOf(R.string.list, R.string.tiles).forEachIndexed { index, id ->
                add(Choice(id.toString(), t(id), tick = p.grid == (index == 1)) { choose(p.copy(grid = index == 1)) })
            }
            Menu.DRIVES -> {
                model.volumes.forEachIndexed { index, volume ->
                    val id = volume.id
                    val visible = id !in p.hiddenVolumes
                    add(Choice(id, "${index + 1}. ${volume.title}", tick = visible) {
                        model.update(p.copy(hiddenVolumes = if (visible) p.hiddenVolumes + id else p.hiddenVolumes - id))
                    })
                }
                if (model.volumes.isEmpty()) add(Choice("empty", t(R.string.connect_drive)) { model.reload() })
            }
            Menu.SESSIONS -> {
                flag(R.string.remote_controls, p.remote) { model.update(p.copy(remote = !p.remote)) }
                add(Choice("access", t(R.string.notification_access),
                    t(if (model.listenerAllowed) R.string.all_access else R.string.no_access), next = true) {
                    if (!openNotificationAccess(owner)) fail()
                })
            }
            Menu.ABOUT -> add(Choice("back", t(R.string.go_back)) { onMenu(menu.parent, menu.name) })
            Menu.FAVORITES, Menu.APPS -> {
                val editing = menu == Menu.FAVORITES
                val installed = model.apps.associateBy { it.id }
                val all = if (editing) p.favorites.mapNotNull(installed::get) + model.apps.filter { it.id !in p.favorites }
                    else model.apps
                for (app in all) {
                    val pinned = app.id in p.favorites
                    val index = if (pinned && editing) "${p.favorites.indexOf(app.id)+1}." else ""
                    add(Choice(app.id, app.title, index, if (editing) pinned else null, app,
                        move = if (pinned && editing) { delta -> model.update(p.reorder(app.id, delta)) } else null,
                    ) {
                        if (editing) model.update(p.toggleFavorite(app.id))
                        else if (!openApp(owner, app.id)) fail()
                    })
                }
                if (all.isEmpty()) add(Choice("empty", t(R.string.no_apps)) { onMenu(null, null) })
            }
        }
    }
    val help = when (menu) {
        Menu.FAVORITES -> t(R.string.manage_favorites)
        Menu.SESSIONS -> t(R.string.access_desc)
        Menu.MEDIA -> t(R.string.media_access_help)
        Menu.ABOUT -> t(R.string.about_text) + "\n\nGNU GPL v3"
        else -> ""
    }
    key(menu) { Options(t(menu.title), options, help, initial) }
}
