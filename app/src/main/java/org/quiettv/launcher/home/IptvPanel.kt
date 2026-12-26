package org.quiettv.launcher.home

import android.app.AlertDialog
import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import kotlinx.coroutines.*
import org.quiettv.launcher.R
import org.quiettv.launcher.iptv.ChannelCheck
import org.quiettv.launcher.iptv.IptvError
import org.quiettv.launcher.iptv.IptvInterval
import org.quiettv.launcher.iptv.IptvPreset
import org.quiettv.launcher.iptv.IptvRef
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private enum class IptvPage { LIST, PRESETS, DETAIL, EDIT, INTERVAL, REMOVE, SAVING }
private enum class PlaylistField { NAME, LINK }

private val IptvPreset.titleResource: Int
    get() = when (this) {
        IptvPreset.RUSSIAN -> R.string.iptv_russian
        IptvPreset.UKRAINIAN -> R.string.iptv_ukrainian
        IptvPreset.DOCUMENTARY -> R.string.iptv_documentary
        IptvPreset.EDUCATION -> R.string.iptv_education
        IptvPreset.WORLD -> R.string.iptv_world
    }

private class PlaylistDraft(source: IptvRef?) {
    val id = source?.id.orEmpty()
    var name by mutableStateOf(source?.label.orEmpty())
    var url by mutableStateOf<String?>(null)
    var interval by mutableIntStateOf(source?.intervalHours ?: IptvInterval.DAILY.hours)
    var hide by mutableStateOf(source?.hideUnavailable ?: false)
}

/** A stored URL may contain credentials. It is never retrieved for display, even in the editor. */
@Composable
private fun PlaylistInput(field: PlaylistField, draft: PlaylistDraft, dismiss: () -> Unit) {
    val context = LocalContext.current
    val space = (24 * LocalDensity.current.density).toInt()
    DisposableEffect(field, draft, space) {
        val link = field == PlaylistField.LINK
        val input = EditText(context).apply {
            isSingleLine = true
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (link) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_FLAG_CAP_WORDS
            filters = arrayOf(InputFilter.LengthFilter(if (link) 8192 else 80))
            setHint(if (link) R.string.iptv_link_hint else R.string.iptv_name)
            setText(if (link) draft.url.orEmpty() else draft.name)
            setSelection(text.length)
        }
        fun accept() {
            val text = input.text.toString().trim()
            if (link) draft.url = text.ifBlank { null } else draft.name = text
        }
        val panel = AlertDialog.Builder(context)
            .setTitle(if (link) R.string.iptv_link else R.string.iptv_name)
            .setView(FrameLayout(context).apply {
                setPadding(space, space / 2, space, 0)
                addView(input)
            })
            .setPositiveButton(android.R.string.ok) { _, _ -> accept() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        panel.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        panel.setOnDismissListener { dismiss() }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                accept()
                panel.dismiss()
                true
            } else false
        }
        panel.show()
        input.requestFocus()
        input.post {
            if (input.isAttachedToWindow) {
                (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        onDispose {
            panel.setOnDismissListener(null)
            input.text?.clear()
            panel.dismiss()
        }
    }
}

private fun period(hours: Int) = when (IptvInterval.fromHours(hours)) {
    IptvInterval.MANUAL -> R.string.iptv_manual
    IptvInterval.HOURLY -> R.string.iptv_hourly
    IptvInterval.SIX_HOURS -> R.string.iptv_six
    IptvInterval.TWELVE_HOURS -> R.string.iptv_twelve
    IptvInterval.DAILY, null -> R.string.iptv_daily
    IptvInterval.THREE_DAYS -> R.string.iptv_three_days
    IptvInterval.WEEKLY -> R.string.iptv_week
}

private fun issue(error: IptvError): Int = when (error) {
    IptvError.INVALID -> R.string.iptv_invalid
    IptvError.NETWORK -> R.string.iptv_network
    IptvError.TOO_LARGE -> R.string.iptv_too_large
    IptvError.EMPTY -> R.string.iptv_empty
    IptvError.STORAGE -> R.string.iptv_storage
}

@Composable
internal fun IptvPanel(model: HomeModel, done: () -> Unit) {
    val context = LocalContext.current
    val service = model.iptv
    val sources by service.playlists.collectAsState()
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(IptvPage.LIST) }
    var selected by remember { mutableStateOf("add") }
    val focusAdded = rememberAddedOptionFocus()
    var picked by remember { mutableStateOf<IptvPreset?>(null) }
    var draft by remember { mutableStateOf(PlaylistDraft(null)) }
    var field by remember { mutableStateOf<PlaylistField?>(null) }
    var hint by remember { mutableIntStateOf(0) }
    var editFocus by remember { mutableStateOf("name") }
    val ref = sources.firstOrNull { it.id == selected }
    val editing = draft.id.isNotEmpty()
    val enabling = picked?.takeIf { !editing && selected == "presets" }
    val managed = ref?.presetId != null
    fun t(id: Int) = context.getString(id)

    fun status(item: IptvRef): String = when {
        item.phase == 1 -> context.getString(R.string.iptv_checking, item.checked, item.total)
        item.phase == 2 -> context.getString(R.string.iptv_rechecking, item.checked, item.total)
        item.busy -> t(R.string.iptv_refreshing)
        item.error != null -> t(R.string.iptv_error)
        item.pending -> t(R.string.iptv_paused)
        item.check == ChannelCheck.OFF -> context.getString(R.string.iptv_unchecked_short, item.loaded)
        item.check == ChannelCheck.VERIFIED -> context.getString(R.string.iptv_checked_short, item.loaded)
        else -> t(R.string.iptv_incomplete_short)
    }

    fun go(next: IptvPage) {
        hint = 0
        page = next
    }
    fun list() {
        draft = PlaylistDraft(null)
        if (picked == null) go(IptvPage.LIST)
        else {
            selected = "presets"
            go(IptvPage.PRESETS)
        }
    }
    fun back() {
        when (page) {
            IptvPage.LIST -> done()
            IptvPage.PRESETS -> {
                picked = null
                list()
            }
            IptvPage.INTERVAL -> go(IptvPage.EDIT)
            IptvPage.DETAIL -> list()
            IptvPage.SAVING -> Unit
            else -> {
                draft = PlaylistDraft(null)
                if (ref == null) list() else go(IptvPage.DETAIL)
            }
        }
    }
    BackHandler { back() }
    LaunchedEffect(page, ref?.id) {
        if (ref == null && (page == IptvPage.DETAIL || page == IptvPage.REMOVE)) list()
    }

    fun work(action: suspend () -> Unit) {
        if (page == IptvPage.SAVING) return
        val previous = page
        go(IptvPage.SAVING)
        scope.launch {
            try {
                action()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                currentCoroutineContext().ensureActive()
                go(previous)
                hint = if (failure is IllegalArgumentException) R.string.iptv_invalid else R.string.iptv_storage
            }
        }
    }

    fun save() {
        if (!org.quiettv.launcher.iptv.IptvCatalog.validLabel(draft.name.trim())) {
            hint = R.string.iptv_missing_name
            return
        }
        val link = draft.url
        if ((!editing && enabling == null && link.isNullOrBlank()) || link != null &&
            !link.startsWith("https://", true) && !link.startsWith("http://", true)) {
            hint = R.string.iptv_invalid
            return
        }
        work {
            selected = service.save(draft.id, draft.name, link, draft.interval, draft.hide, enabling)
            if (!editing && enabling == null) focusAdded(selected)
            if (link != null) model.thumbnails.clear()
            draft = PlaylistDraft(null)
            go(IptvPage.DETAIL)
        }
    }

    fun edit(item: IptvRef?) {
        draft = PlaylistDraft(item)
        editFocus = "name"
        go(IptvPage.EDIT)
    }
    val title = when (page) {
        IptvPage.LIST -> t(R.string.iptv_title)
        IptvPage.PRESETS -> t(R.string.iptv_presets)
        IptvPage.DETAIL -> ref?.label.orEmpty()
        IptvPage.EDIT -> t(enabling?.titleResource ?: if (editing) R.string.iptv_edit else R.string.iptv_add)
        IptvPage.INTERVAL -> t(R.string.iptv_interval)
        IptvPage.REMOVE -> t(if (managed) R.string.iptv_disable_title else R.string.iptv_remove_title)
        IptvPage.SAVING -> t(R.string.iptv_saving)
    }
    val help = if (hint != 0) t(hint) else when (page) {
        IptvPage.LIST -> t(R.string.iptv_intro)
        IptvPage.PRESETS -> t(R.string.iptv_presets_intro)
        IptvPage.EDIT -> when {
            enabling != null -> context.getString(R.string.iptv_preset_info, enabling.publisher)
            managed -> t(R.string.iptv_preset_edit)
            else -> t(R.string.iptv_filter_hint)
        }
        IptvPage.REMOVE -> if (managed) context.getString(R.string.iptv_disable_hint, ref?.label.orEmpty())
            else ref?.label.orEmpty()
        IptvPage.DETAIL -> if (ref == null) "" else buildString {
            if (ref.phase != 0 || ref.busy) appendLine(status(ref))
            else if (ref.error != null) appendLine(t(issue(ref.error)))
            else if (ref.pending) appendLine(t(R.string.iptv_paused))
            if (ref.lastSuccessMs > 0) {
                val time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                    .withLocale(androidx.compose.ui.platform.LocalConfiguration.current.locales[0])
                    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ref.lastSuccessMs))
                appendLine(context.getString(if (ref.previous) R.string.iptv_prior else R.string.iptv_success, time))
            } else if (ref.loaded == 0) appendLine(t(R.string.iptv_never))
            when (ref.check) {
                ChannelCheck.OFF -> {
                    appendLine(context.getString(R.string.iptv_unchecked, ref.loaded))
                    appendLine(t(R.string.iptv_edit) + " → " + t(R.string.iptv_filter))
                }
                ChannelCheck.INCOMPLETE -> {
                    appendLine(context.getString(R.string.iptv_incomplete, ref.loaded))
                    if (!ref.busy && !ref.pending) appendLine(t(R.string.iptv_check_now))
                }
                ChannelCheck.VERIFIED -> {
                    appendLine(context.getString(R.string.iptv_counts, ref.loaded, ref.hiddenCount))
                    appendLine(t(R.string.iptv_check_limit))
                }
            }
            ref.presetId?.let { append(context.getString(R.string.iptv_publisher, it.publisher) + " · ") }
            append(t(period(ref.intervalHours)))
        }
        else -> ""
    }
    val options = mutableListOf<Choice>()
    when (page) {
        IptvPage.LIST -> {
            options += Choice("add", t(R.string.iptv_add), next = true) {
                selected = "add"
                edit(null)
            }
            options += Choice("presets", t(R.string.iptv_presets), next = true) {
                selected = "presets"
                go(IptvPage.PRESETS)
            }
            for (item in sources) {
                options += Choice(item.id, item.label, status(item), next = true) {
                    selected = item.id
                    go(IptvPage.DETAIL)
                }
            }
        }
        IptvPage.PRESETS -> for (preset in IptvPreset.entries) {
            val active = sources.firstOrNull { it.presetId == preset }
            val name = t(preset.titleResource)
            val status = t(if (active != null) R.string.enabled else R.string.disabled)
            options += Choice(preset.name, name, status, next = true) {
                picked = preset
                if (active == null) {
                    draft = PlaylistDraft(null).also { it.name = name }
                    editFocus = "enable"
                    go(IptvPage.EDIT)
                } else {
                    selected = active.id
                    go(IptvPage.DETAIL)
                }
            }
        }
        IptvPage.DETAIL -> if (ref != null) {
            options += Choice("refresh", t(R.string.iptv_refresh)) {
                service.refresh(ref.id)
                hint = 0
            }
            options += Choice("edit", t(R.string.iptv_edit), next = true) { edit(ref) }
            options += Choice("remove", t(if (managed) R.string.iptv_disable else R.string.iptv_remove), next = true) {
                go(IptvPage.REMOVE)
            }
        }
        IptvPage.EDIT -> {
            if (enabling != null) options += Choice("enable", t(R.string.iptv_enable)) { save() }
            options += Choice("name", t(R.string.iptv_name), draft.name.ifBlank { t(R.string.iptv_enter) }) {
                hint = 0
                field = PlaylistField.NAME
            }
            if (enabling == null) {
                options += Choice("link", t(if (editing) R.string.iptv_replace else R.string.iptv_link), when {
                    draft.url != null -> "••••••"
                    editing -> t(R.string.iptv_saved)
                    else -> t(R.string.iptv_enter)
                }) {
                    hint = 0
                    field = PlaylistField.LINK
                }
            }
            options += Choice("interval", t(R.string.iptv_interval), t(period(draft.interval)), next = true) {
                editFocus = "interval"
                go(IptvPage.INTERVAL)
            }
            options += Choice("hide", t(R.string.iptv_filter), t(if (draft.hide) R.string.enabled else R.string.disabled)) {
                draft.hide = !draft.hide
            }
            if (enabling == null) options += Choice("save", t(R.string.iptv_save)) { save() }
        }
        IptvPage.INTERVAL -> for (interval in IptvInterval.entries) {
            val hours = interval.hours
            options += Choice(hours.toString(), t(period(hours)), tick = draft.interval == hours) {
                draft.interval = hours
                go(IptvPage.EDIT)
            }
        }
        IptvPage.REMOVE -> if (ref != null) {
            options += Choice("cancel", t(android.R.string.cancel)) { back() }
            options += Choice("confirm", t(if (managed) R.string.iptv_disable else R.string.iptv_remove)) {
                work {
                    service.remove(ref.id)
                    model.thumbnails.clear()
                    val prefs = model.prefs
                    model.update(prefs.copy(sections = prefs.sections.without("iptv:" + ref.id)))
                    selected = if (managed) "presets" else "add"
                    list()
                }
            }
        }
        IptvPage.SAVING -> Unit
    }
    val initial = when (page) {
        IptvPage.LIST -> selected
        IptvPage.PRESETS -> picked?.name
        IptvPage.EDIT -> editFocus
        IptvPage.INTERVAL -> draft.interval.toString()
        else -> null
    }
    val position = when (page) {
        IptvPage.LIST -> "main"
        IptvPage.PRESETS -> "presets"
        IptvPage.DETAIL -> "detail:$selected"
        IptvPage.EDIT -> "edit:" + (enabling?.name ?: draft.id)
        else -> null
    }
    key(page) {
        Options(title, options, help, initial, titleLines = if (page == IptvPage.DETAIL) 2 else 1,
            positionKey = position)
    }
    field?.let { PlaylistInput(it, draft) { field = null } }
}
