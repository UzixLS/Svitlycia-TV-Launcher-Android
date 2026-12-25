package org.quiettv.launcher.home

import android.app.AlertDialog
import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import java.util.UUID
import kotlinx.coroutines.*
import org.quiettv.launcher.R
import org.quiettv.launcher.network.*
import org.quiettv.launcher.smb.SmbError
import org.quiettv.launcher.smb.SmbException

private enum class NetworkPage { LIST, EDIT, REMOVE, CHECKING, FAILED, LOCKED }
private enum class Field(val label: Int, val hint: Int) {
    LOCATION(R.string.net_location, R.string.net_location_example),
    LABEL(R.string.net_name, R.string.net_optional),
    USERNAME(R.string.net_user, R.string.net_user_example),
    PASSWORD(R.string.net_password, R.string.net_secret_hint),
}

/** Password fields never enter saved state, the back stack, or a displayed setting value. */
private class Draft(val id: String = UUID.randomUUID().toString(), prior: NetworkOptions? = null) {
    var name by mutableStateOf(prior?.label.orEmpty())
    var address by mutableStateOf(prior?.address.orEmpty())
    var username by mutableStateOf(prior?.login.orEmpty())
    var guest by mutableStateOf(prior?.guest ?: true)
    var secret by mutableStateOf<CharArray?>(if (prior?.guest == false) null else charArrayOf())
    fun original(field: Field) = when (field) {
        Field.LOCATION -> address
        Field.LABEL -> name
        Field.USERNAME -> username
        Field.PASSWORD -> ""
    }
    fun clear() { secret?.fill('\u0000') }
    fun change(field: Field, value: String) {
        when (field) {
            Field.LOCATION -> address = value.trim()
            Field.LABEL -> name = value.trim()
            Field.USERNAME -> username = value.trim()
            Field.PASSWORD -> {
                clear()
                secret = value.toCharArray()
            }
        }
    }
}

/** Native input opens the TV's own keyboard and preserves its standard Back/Done behavior. */
@Composable
private fun NetworkInput(field: Field, draft: Draft, dismiss: () -> Unit) {
    val context = LocalContext.current
    val pad = (24 * LocalDensity.current.density).toInt()
    DisposableEffect(field, draft, pad) {
        val secret = field == Field.PASSWORD
        val input = EditText(context).apply {
            isSingleLine = true
            isSaveEnabled = false
            isLongClickable = !secret
            importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                if (secret) InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            filters = arrayOf(InputFilter.LengthFilter(when (field) {
                Field.LABEL -> 80
                Field.LOCATION -> 2048
                else -> 255
            }))
            setHint(field.hint)
            setText(draft.original(field))
            setSelection(text.length)
        }
        fun accept() { draft.change(field, input.text.toString()) }
        val dialog = AlertDialog.Builder(context)
            .setTitle(field.label)
            .setView(android.widget.FrameLayout(context).apply {
                setPadding(pad, pad / 2, pad, 0)
                addView(input)
            })
            .setPositiveButton(android.R.string.ok) { _, _ -> accept() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { dismiss() }
        input.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) {
                accept()
                dialog.dismiss()
                true
            } else false
        }
        dialog.show()
        input.requestFocus()
        input.post {
            if (input.isAttachedToWindow) {
                (context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
                    .showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        onDispose {
            dialog.setOnDismissListener(null)
            input.text?.clear()
            dialog.dismiss()
        }
    }
}

@Composable
internal fun NetworkFoldersPanel(model: HomeModel, done: () -> Unit) {
    val network = model.network
    val folders by network.folders.collectAsState()
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(NetworkPage.LIST) }
    var selected by remember { mutableStateOf("add") }
    val focusAdded = rememberAddedOptionFocus()
    var draft by remember { mutableStateOf(Draft()) }
    var field by remember { mutableStateOf<Field?>(null) }
    var hint by remember { mutableIntStateOf(0) }
    var work by remember { mutableStateOf<Job?>(null) }
    var allowOffline by remember { mutableStateOf(false) }
    var previous by remember { mutableStateOf(NetworkPage.LIST) }
    val existing = folders.any { it.id == draft.id }
    DisposableEffect(draft) { val current = draft; onDispose { current.clear() } }

    fun go(target: NetworkPage) {
        hint = 0
        page = target
    }
    fun list(key: String) {
        selected = key
        draft = Draft()
        go(NetworkPage.LIST)
    }
    fun back() {
        when (page) {
            NetworkPage.LIST -> done()
            NetworkPage.CHECKING -> {
                work?.cancel()
                go(previous)
            }
            NetworkPage.FAILED -> go(NetworkPage.EDIT)
            NetworkPage.REMOVE -> go(if (draft.address.isBlank()) NetworkPage.LOCKED else NetworkPage.EDIT)
            else -> list(selected)
        }
    }
    BackHandler { back() }
    fun runTask(action: suspend () -> Unit) {
        if (page == NetworkPage.CHECKING) return
        previous = page
        go(NetworkPage.CHECKING)
        work = scope.launch {
            try { action() }
            catch (c: CancellationException) { throw c }
            catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                go(previous)
                hint = R.string.net_store_failure
            }
        }
    }

    fun save(verify: Boolean) {
        val address = NetworkAddress.parse(draft.address)
        if (address == null) {
            hint = R.string.net_invalid
            return
        }
        val options = NetworkOptions(
            draft.id, draft.name.ifBlank { address.label }, draft.address, draft.username, draft.guest,
        )
        if (options.withPassword(charArrayOf()) == null) {
            hint = R.string.net_invalid_user
            return
        }
        val secret = if (draft.guest) charArrayOf() else draft.secret?.copyOf()
        runTask {
            try {
                network.save(options, secret, verify)
                model.thumbnails.clear()
                focusAdded(options.id)
                list(options.id)
            } catch (e: SmbException) {
                currentCoroutineContext().ensureActive()
                go(NetworkPage.FAILED)
                allowOffline = e.reason !in listOf(SmbError.INVALID, SmbError.AUTH)
                hint = when (e.reason) {
                    SmbError.INVALID -> R.string.net_confirm
                    SmbError.AUTH -> R.string.net_auth
                    SmbError.NOT_FOUND -> R.string.net_missing
                    else -> R.string.net_unreachable
                }
            } finally { secret?.fill('\u0000') }
        }
    }

    @Composable fun t(id: Int) = stringResource(id)
    val heading = when (page) {
        NetworkPage.LIST -> t(R.string.network_folders)
        NetworkPage.EDIT -> t(if (existing) R.string.net_edit else R.string.net_add)
        NetworkPage.REMOVE -> t(R.string.net_remove_title)
        NetworkPage.CHECKING -> t(R.string.net_wait)
        NetworkPage.LOCKED -> t(R.string.net_locked)
        NetworkPage.FAILED -> t(R.string.net_failed)
    }
    val options = mutableListOf<Choice>()
    val help = if (hint != 0) t(hint) else when (page) {
        NetworkPage.LIST -> t(R.string.net_about)
        NetworkPage.EDIT -> t(R.string.net_location_example)
        NetworkPage.REMOVE -> t(R.string.net_keep_files)
        NetworkPage.LOCKED -> t(R.string.net_secret_error)
        else -> ""
    }
    when (page) {
        NetworkPage.LIST -> {
            options += Choice("add", t(R.string.net_add), next = true) {
                selected = "add"
                draft = Draft()
                go(NetworkPage.EDIT)
            }
            for (ref in folders) {
                options += Choice(ref.id, ref.label, next = true) {
                    selected = ref.id
                    runTask {
                        val stored = try { network.edit(ref.id) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                        draft = Draft(ref.id, stored)
                        go(if (stored == null) NetworkPage.LOCKED else NetworkPage.EDIT)
                    }
                }
            }
        }
        NetworkPage.EDIT -> {
            options += Choice("host", t(R.string.net_location), draft.address.ifBlank { t(R.string.net_enter) }) {
                hint = 0
                field = Field.LOCATION
            }
            options += Choice("name", t(R.string.net_name), draft.name.ifBlank {
                NetworkAddress.parse(draft.address)?.label ?: t(R.string.net_optional)
            }) { field = Field.LABEL }
            options += Choice("guest", t(R.string.net_guest), tick = draft.guest) {
                draft.guest = !draft.guest
                hint = 0
            }
            if (!draft.guest) {
                options += Choice("user", t(R.string.net_user), draft.username.ifBlank { t(R.string.net_enter) }) {
                    field = Field.USERNAME
                }
                options += Choice("secret", t(R.string.net_password), when {
                    draft.secret == null -> t(R.string.net_saved)
                    draft.secret?.isNotEmpty() == true -> "••••••"
                    else -> t(R.string.net_enter)
                }) { field = Field.PASSWORD }
            }
            options += Choice("save", t(R.string.net_save)) { save(true) }
            if (existing) {
                options += Choice("refresh", t(R.string.net_refresh)) {
                    model.retryNetwork("smb:" + draft.id)
                    list(draft.id)
                }
                options += Choice("remove", t(R.string.net_remove)) { go(NetworkPage.REMOVE) }
            }
        }
        NetworkPage.CHECKING -> options += Choice("cancel", t(android.R.string.cancel)) { back() }
        NetworkPage.FAILED -> {
            options += Choice("edit", t(R.string.net_edit)) { go(NetworkPage.EDIT) }
            if (allowOffline) options += Choice("offline", t(R.string.net_offline)) { save(false) }
        }
        NetworkPage.REMOVE -> {
            options += Choice("cancel", t(android.R.string.cancel)) { back() }
            options += Choice("remove", t(R.string.net_remove)) {
                runTask {
                    network.remove(draft.id)
                    model.thumbnails.clear()
                    val prefs = model.prefs
                    model.update(prefs.copy(sections = prefs.sections.without("smb:" + draft.id)))
                    list("add")
                }
            }
        }
        NetworkPage.LOCKED -> options += Choice("remove", t(R.string.net_remove)) { go(NetworkPage.REMOVE) }
    }
    val initial = when (page) {
        NetworkPage.LIST -> selected
        NetworkPage.EDIT -> "host"
        else -> null
    }
    val position = when (page) {
        NetworkPage.LIST -> "main"
        NetworkPage.EDIT -> "edit:" + draft.id
        else -> null
    }
    key(page) { Options(heading, options, help, initial, positionKey = position) }
    field?.let { NetworkInput(it, draft) { field = null } }
}
