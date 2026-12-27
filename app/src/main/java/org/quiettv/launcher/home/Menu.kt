package org.quiettv.launcher.home

import android.content.Intent
import android.view.KeyEvent
import org.quiettv.launcher.favorites.Favorites
import androidx.core.net.toUri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import org.quiettv.launcher.BuildConfig
import org.quiettv.launcher.R
import org.quiettv.launcher.data.*
import org.quiettv.launcher.prefs.*

private const val PROJECT_URL = "https://github.com/UzixLS/Svitlycia-TV-Launcher-Android"

enum class Menu(val title: Int, val parent: Menu? = null) {
    QUICK(R.string.quick_menu),
    APPS(R.string.apps, QUICK), RECENT(R.string.recent, QUICK), SETTINGS(R.string.launcher_settings, QUICK),
    FAVORITES(R.string.edit_favorites, SETTINGS),
    THEME(R.string.theme, SETTINGS), ACCENT(R.string.accent_title, SETTINGS),
    SIZE(R.string.text_size, SETTINGS), BACKGROUND(R.string.background, SETTINGS),
    LANGUAGE(R.string.language, SETTINGS), MEDIA(R.string.media, SETTINGS), DRIVES(R.string.drives, MEDIA),
    SUBTITLE_FOLDERS(R.string.subtitle_folders, MEDIA),
    SHORTCUTS(R.string.shortcuts, SETTINGS),
    GLOBAL_SHORTCUTS(R.string.global_shortcuts, SHORTCUTS),
    HIDDEN(R.string.action_hidden, SETTINGS),
    SECTIONS(R.string.sections, SETTINGS), NETWORK(R.string.network_folders, SETTINGS),
    IPTV(R.string.iptv_title, SETTINGS), CHANNELS(R.string.channels, SETTINGS),
    SESSIONS(R.string.remote_players, SETTINGS), BACKUP(R.string.backup_title, SETTINGS),
    ABOUT(R.string.about, SETTINGS),
}

@Composable
fun MenuPanel(
    model: HomeModel, menu: Menu, wallpaper: Wallpaper,
    initial: String?, onMenu: (Menu?, String?) -> Unit,
    permission: () -> Unit, confirm: ((KeyEvent, Choice) -> Unit)? = null,
) {
    val context = LocalContext.current
    val owner = LocalActivity.current ?: return

    val p = model.prefs
    fun t(id: Int) = context.getString(id)
    fun fail(id: Int = R.string.unavailable) = Toast.makeText(owner, t(id), Toast.LENGTH_SHORT).show()
    fun choose(value: Preferences) {
        model.update(value)
        onMenu(menu.parent, menu.name)
    }
    if (menu == Menu.HIDDEN) {
        HiddenItemsPanel(model) { onMenu(Menu.SETTINGS, Menu.HIDDEN.name) }
        return
    }
    if (menu == Menu.SHORTCUTS) {
        ShortcutPanel(model, { onMenu(Menu.GLOBAL_SHORTCUTS, null) }) {
            onMenu(Menu.SETTINGS, Menu.SHORTCUTS.name)
        }
        return
    }
    if (menu == Menu.GLOBAL_SHORTCUTS) {
        GlobalShortcutPanel { onMenu(Menu.SHORTCUTS, null) }
        return
    }
    if (menu == Menu.ACCENT) {
        AccentPanel(p.accent) { choose(p.copy(accent = it)) }
        return
    }
    if (menu == Menu.BACKGROUND) {
        BackgroundPanel(model, wallpaper, initial) { onMenu(Menu.SETTINGS, Menu.BACKGROUND.name) }
        return
    }
    if (menu == Menu.SECTIONS) {
        SectionsPanel(model)
        return
    }
    if (menu == Menu.NETWORK) {
        NetworkFoldersPanel(model) { onMenu(Menu.SETTINGS, Menu.NETWORK.name) }
        return
    }
    if (menu == Menu.IPTV) {
        IptvPanel(model) { onMenu(Menu.SETTINGS, Menu.IPTV.name) }
        return
    }
    if (menu == Menu.CHANNELS) {
        AppFeedsPanel(model)
        return
    }
    if (menu == Menu.BACKUP) {
        BackupPanel(model) { onMenu(Menu.SETTINGS, Menu.BACKUP.name) }
        return
    }
    if (menu == Menu.SUBTITLE_FOLDERS) {
        SubtitleFolderPanel(model)
        return
    }
    val modes = listOf(R.string.theme_auto, R.string.theme_light, R.string.theme_dark)
    val fonts = listOf(R.string.text_normal, R.string.text_large, R.string.text_xlarge)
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
            Menu.QUICK -> {
                link(Menu.APPS)
                link(Menu.RECENT)
                link(Menu.SETTINGS)
                add(Choice("android", t(R.string.system_settings), next = true) {
                    if (!openSystemSettings(owner)) fail()
                })
            }
            Menu.RECENT -> Unit // Rendered separately so Back can restore a history entry by ID.
            Menu.SETTINGS -> {
                link(Menu.FAVORITES)
                link(Menu.SECTIONS)
                link(Menu.HIDDEN)
                link(Menu.MEDIA)
                link(Menu.NETWORK)
                link(Menu.IPTV)
                link(Menu.CHANNELS)
                link(Menu.THEME, t(modes[p.mode.ordinal]))
                link(Menu.ACCENT, t(p.accent.label()))
                link(Menu.BACKGROUND, t(p.backgroundLabel()))
                link(Menu.SIZE, t(fonts[p.scale]))
                link(Menu.LANGUAGE, languages[p.language].orEmpty())
                link(Menu.SHORTCUTS)
                link(Menu.SESSIONS)
                link(Menu.BACKUP)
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
            Menu.HIDDEN, Menu.SECTIONS, Menu.NETWORK, Menu.IPTV, Menu.CHANNELS, Menu.GLOBAL_SHORTCUTS,
            Menu.SHORTCUTS, Menu.ACCENT, Menu.BACKGROUND, Menu.SUBTITLE_FOLDERS, Menu.BACKUP -> Unit
            Menu.MEDIA -> {
                link(Menu.DRIVES)
                link(Menu.SUBTITLE_FOLDERS)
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
            Menu.DRIVES -> {
                val disks = model.volumes.filterNot { it.id.isNetworkSection() || it.id.startsWith("iptv:") }
                disks.forEachIndexed { index, volume ->
                    val id = volume.id
                    val visible = id !in p.hiddenVolumes
                    add(Choice(id, "${index + 1}. ${volume.title}", tick = visible) {
                        model.update(p.copy(hiddenVolumes = if (visible) p.hiddenVolumes + id else p.hiddenVolumes - id))
                    })
                }
                if (disks.isEmpty()) add(Choice("empty", t(R.string.connect_drive)) { model.reload() })
            }
            Menu.SESSIONS -> {
                flag(R.string.remote_controls, p.remote) { model.update(p.copy(remote = !p.remote)) }
                add(Choice("access", t(R.string.notification_access),
                    t(if (model.listenerAllowed) R.string.all_access else R.string.no_access), next = true) {
                    if (!openNotificationAccess(owner)) fail()
                })
            }
            Menu.ABOUT -> {
                add(Choice("github", PROJECT_URL, next = true) {
                    val link = Intent(Intent.ACTION_VIEW, PROJECT_URL.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
                    if (!owner.tryOpen(link)) fail()
                })
                add(Choice("back", t(R.string.go_back)) { onMenu(menu.parent, menu.name) })
            }
            Menu.FAVORITES, Menu.APPS -> {
                val editing = menu == Menu.FAVORITES
                val installed = model.apps.associateBy { it.id }
                val all = if (editing) p.favorites.mapNotNull(installed::get) + model.apps.filter { it.id !in p.favorites }
                    else Favorites.visibleApps(model.apps, p)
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
        Menu.APPS -> t(R.string.action_hint)
        Menu.FAVORITES -> t(R.string.manage_favorites)
        Menu.SESSIONS -> t(R.string.access_desc)
        Menu.MEDIA -> t(R.string.media_access_help)
        Menu.ABOUT -> {
            val version = context.getString(R.string.action_version, BuildConfig.VERSION_NAME)
            "$version · GNU GPL v3\n\n${t(R.string.about_text)}"
        }
        else -> ""
    }
    // A cancelled choice should reopen on its saved value, not the last previewed alternative.
    val tracksParent = menu != Menu.THEME && menu != Menu.SIZE && menu != Menu.LANGUAGE
    key(menu) {
        Options(t(menu.title), options, help, initial, confirmDown = confirm,
            positionKey = if (tracksParent) "main" else null)
    }
}
