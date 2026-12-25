package org.quiettv.launcher.home

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.text.InputFilter
import android.text.InputType
import android.text.TextUtils
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import org.quiettv.launcher.R
import org.quiettv.launcher.backup.*

private enum class BackupPage { HOME, EXPORT, PROTECTION, PLAIN_CONFIRM, IMPORT, FILES, REVIEW, BUSY, RESULT }

// No URI, password or archive goes into a saved state bundle or navigation arguments.
private class PasswordRequest(val source: Uri? = null, val destinationPicker: Intent? = null)

@Composable
private fun PasswordDialog(request: PasswordRequest, cancel: () -> Unit, accept: (CharArray) -> Unit) {
    val context = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    val export = request.source == null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(context, request, lifecycle) {
        val padding = (20 * density).toInt()
        fun field(hintId: Int, next: Boolean = false) = EditText(context).apply {
            isSingleLine = true
            isSaveEnabled = false
            isLongClickable = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            if (Build.VERSION.SDK_INT >= 30) {
                importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
            }
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                if (next) EditorInfo.IME_ACTION_NEXT else EditorInfo.IME_ACTION_DONE
            // Leave room for an invalid overlong paste, so we never silently accept a truncated password.
            filters = arrayOf(InputFilter.LengthFilter(BackupCodec.MAX_PASSWORD + 2))
            setHint(hintId)
        }
        val password = field(R.string.backup_password, export)
        val repeat = if (export) field(R.string.backup_repeat) else null
        val note = TextView(context).apply {
            setText(if (export) R.string.backup_password_length else R.string.backup_unlock_help)
        }
        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding / 2, padding, 0)
            addView(note)
            addView(password)
            if (repeat != null) addView(repeat)
        }
        val dialog = AlertDialog.Builder(context)
            .setTitle(if (export) R.string.backup_set_password else R.string.backup_unlock)
            .setView(ScrollView(context).apply { addView(form) })
            .setPositiveButton(R.string.backup_continue, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        var submitted = false
        fun clearInputs() {
            password.text?.clear()
            repeat?.text?.clear()
        }
        fun submit() {
            if (submitted) return
            val editable = password.text
            val secret = CharArray(editable.length)
            TextUtils.getChars(editable, 0, editable.length, secret, 0)
            when {
                secret.isEmpty() || !BackupCodec.validPassword(secret) -> {
                    secret.fill('\u0000')
                    note.setText(R.string.backup_password_length)
                    password.requestFocus()
                }
                repeat != null && !TextUtils.equals(editable, repeat.text) -> {
                    secret.fill('\u0000')
                    note.setText(R.string.backup_mismatch)
                    repeat.text.clear()
                    repeat.requestFocus()
                }
                else -> {
                    submitted = true
                    clearInputs()
                    dialog.dismiss()
                    // Ownership transfers to the operation, which clears it in a finally block.
                    accept(secret)
                }
            }
        }
        dialog.setOnDismissListener {
            clearInputs()
            if (!submitted) cancel()
        }
        password.setOnEditorActionListener { _, action, _ ->
            when (action) {
                EditorInfo.IME_ACTION_NEXT -> repeat?.requestFocus() == true
                EditorInfo.IME_ACTION_DONE -> {
                    if (repeat != null) repeat.requestFocus() else submit()
                    true
                }
                else -> false
            }
        }
        repeat?.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_DONE) { submit(); true } else false
        }
        dialog.show()
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                clearInputs()
                dialog.dismiss()
            }
        }
        lifecycle.addObserver(observer)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { submit() }
        password.requestFocus()
        password.post {
            if (password.isAttachedToWindow) {
                context.getSystemService(InputMethodManager::class.java)
                    ?.showSoftInput(password, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        onDispose {
            lifecycle.removeObserver(observer)
            dialog.setOnDismissListener(null)
            clearInputs()
            dialog.dismiss()
        }
    }
}

@Composable
private fun BackupCounts(summary: BackupSummary) {
    Column(
        Modifier.fillMaxSize().background(palette.card).padding(58.dp),
        verticalArrangement = Arrangement.SpaceEvenly,
    ) {
        @Composable fun field(label: Int, value: Any) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Label(stringResource(label), 32, Modifier.weight(1f), color = palette.secondary)
                Label(value.toString(), 34, strong = true)
            }
        }
        Label(stringResource(R.string.backup_contents), 42, strong = true)
        field(R.string.favorites, summary.favorites)
        field(R.string.shortcuts, summary.shortcuts)
        field(R.string.network_folders, summary.shares)
        field(R.string.iptv_title, summary.playlists)
        field(R.string.channels, summary.channels)
        field(R.string.backup_photo, stringResource(if (summary.wallpaper) R.string.backup_yes else R.string.backup_no))
        Spacer(Modifier.fillMaxWidth().height(2.dp).background(palette.line))
        Label(stringResource(R.string.backup_missing), 38, strong = true)
        field(R.string.backup_apps, summary.missingApps)
        field(R.string.channels, summary.missingChannels)
        field(R.string.backup_drives, summary.missingDrives)
        field(R.string.backup_permissions, summary.missingPermissions)
    }
}

private fun problem(cause: Exception, fallback: Int) = when ((cause as? BackupException)?.reason) {
    BackupError.PASSWORD -> R.string.backup_wrong_password
    BackupError.INVALID -> R.string.backup_invalid
    BackupError.UNSUPPORTED -> R.string.backup_unsupported
    BackupError.TOO_LARGE -> R.string.backup_too_large
    BackupError.CRYPTO -> R.string.backup_crypto_error
    null -> fallback
}

@Composable
internal fun BackupPanel(model: HomeModel, done: () -> Unit) {
    val context = LocalContext.current
    val manager = model.backup
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var page by remember { mutableStateOf(BackupPage.HOME) }
    var cursor by remember { mutableStateOf("export") }
    var notice by remember { mutableIntStateOf(0) }
    var request by remember { mutableStateOf<PasswordRequest?>(null) }
    var retrySource by remember { mutableStateOf<Uri?>(null) }
    var files by remember { mutableStateOf(emptyList<BackupFile>()) }
    var preview by remember { mutableStateOf<BackupPreview?>(null) }
    var allowNetwork by remember { mutableStateOf(false) }
    var destinationPicker by remember { mutableStateOf<Intent?>(null) }
    var pendingArchive by remember { mutableStateOf<ByteArray?>(null) }
    var savedName by remember { mutableStateOf("") }

    fun t(id: Int) = context.getString(id)
    fun clear() {
        request = null
        retrySource = null
        destinationPicker = null
        pendingArchive?.fill(0)
        pendingArchive = null
        preview?.close()
        preview = null
        allowNetwork = false
        files = emptyList()
        savedName = ""
    }
    fun go(next: BackupPage, message: Int = 0) {
        retrySource = null
        if (next != BackupPage.PROTECTION && next != BackupPage.PLAIN_CONFIRM) destinationPicker = null
        page = next
        notice = message
    }
    fun chooseProtection(intent: Intent?) {
        destinationPicker = intent
        go(BackupPage.PROTECTION)
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            // A file picker legitimately stops the activity, but a decrypted review
            // should never be left waiting in the background.
            if (event == Lifecycle.Event.ON_STOP && (page == BackupPage.REVIEW || retrySource != null)) {
                clear()
                go(BackupPage.HOME)
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            clear()
        }
    }
    fun back() {
        when (page) {
            BackupPage.HOME -> done()
            BackupPage.BUSY -> Unit
            BackupPage.PROTECTION -> go(BackupPage.EXPORT)
            BackupPage.PLAIN_CONFIRM -> go(BackupPage.PROTECTION)
            BackupPage.FILES -> { clear(); go(BackupPage.IMPORT) }
            else -> { clear(); go(BackupPage.HOME) }
        }
    }
    BackHandler { back() }

    // Start immediately so ownership of a transient password or preview never dangles
    // between accepting the dialog and a possible disposal of its composition.
    fun run(failure: Int, returning: BackupPage, source: Uri? = null, block: suspend () -> Unit) {
        go(BackupPage.BUSY)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                ensureActive()
                clear()
                go(returning, problem(e, failure))
                if (source != null && e is BackupException && e.reason == BackupError.PASSWORD &&
                    lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    retrySource = source
                }
            }
        }
    }

    fun write(uri: Uri?, bytes: ByteArray) {
        run(R.string.backup_write_failed, BackupPage.EXPORT) {
            val name = try {
                withContext(NonCancellable) { manager.write(uri, bytes) }
            } finally { bytes.fill(0) }
            currentCoroutineContext().ensureActive()
            savedName = name
            go(BackupPage.RESULT, R.string.backup_saved)
        }
    }

    fun inspect(source: Uri, password: CharArray? = null) {
        run(R.string.backup_read_failed, BackupPage.IMPORT, source) {
            if (password == null && manager.requiresPassword(source)) {
                currentCoroutineContext().ensureActive()
                files = emptyList()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    go(BackupPage.IMPORT)
                    request = PasswordRequest(source = source)
                } else go(BackupPage.HOME)
                return@run
            }
            val result = try { manager.inspect(source, password ?: CharArray(0)) }
                finally { password?.fill('\u0000') }
            if (!currentCoroutineContext().isActive || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                result.close()
                if (currentCoroutineContext().isActive) go(BackupPage.HOME)
            } else {
                preview = result
                files = emptyList()
                allowNetwork = false
                go(BackupPage.REVIEW)
            }
        }
    }

    val picker = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        if (page != BackupPage.BUSY) return@rememberLauncherForActivityResult
        val bytes = pendingArchive
        pendingArchive = null
        val uri = result.data?.data?.takeIf { it.scheme == "content" }
        if (result.resultCode != Activity.RESULT_OK || uri == null) {
            bytes?.fill(0)
            val message = if (result.resultCode == Activity.RESULT_CANCELED)
                R.string.backup_cancelled else R.string.backup_no_picker
            go(if (bytes != null) BackupPage.EXPORT else BackupPage.IMPORT, message)
        } else if (bytes != null) {
            write(uri, bytes)
        } else {
            inspect(uri)
        }
    }

    fun pick(intent: Intent, bytes: ByteArray? = null) {
        go(BackupPage.BUSY)
        pendingArchive = bytes
        try {
            picker.launch(intent)
        } catch (_: RuntimeException) {
            clear()
            go(if (bytes != null) BackupPage.EXPORT else BackupPage.IMPORT, R.string.backup_no_picker)
        }
    }

    fun createArchive(destination: Intent?, password: CharArray) {
        run(R.string.backup_export_failed, BackupPage.EXPORT) {
            val bytes = try { manager.encrypt(password) } finally { password.fill('\u0000') }
            if (!currentCoroutineContext().isActive || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                bytes.fill(0)
                if (currentCoroutineContext().isActive) go(BackupPage.HOME)
            } else if (destination != null) {
                pick(destination, bytes)
            } else {
                write(null, bytes)
            }
        }
    }

    fun restore() {
        val current = preview ?: return
        preview = null
        run(R.string.backup_restore_failed, BackupPage.IMPORT) {
            try {
                // Commit only after explicit confirmation, even if the Home key closes the UI.
                withContext(NonCancellable) { manager.restore(current) }
            } finally { current.close() }
            currentCoroutineContext().ensureActive()
            go(BackupPage.RESULT, R.string.backup_restored)
        }
    }

    val options = mutableListOf<Choice>()
    var title = R.string.backup_title
    var help = ""
    var initial: String? = null
    val counts = preview?.summary
    fun cancel() {
        options += Choice("cancel", t(android.R.string.cancel)) { back() }
    }
    when (page) {
        BackupPage.HOME -> {
            initial = cursor
            help = t(R.string.backup_intro)
            options += Choice("export", t(R.string.backup_export), next = true) {
                cursor = "export"
                go(BackupPage.EXPORT)
            }
            options += Choice("import", t(R.string.backup_import), next = true) {
                cursor = "import"
                go(BackupPage.IMPORT)
            }
        }
        BackupPage.EXPORT, BackupPage.IMPORT -> {
            val export = page == BackupPage.EXPORT
            title = if (export) R.string.backup_export else R.string.backup_import
            val intent = remember(manager, export) {
                try { manager.picker(export) } catch (_: RuntimeException) { null }
            }
            val info = when {
                notice != 0 -> t(notice)
                intent == null -> t(R.string.backup_no_picker)
                else -> ""
            }
            help = if (intent == null && !manager.availableDownloads) info
                else listOf(info, t(if (export) R.string.backup_new_only else R.string.backup_import_help))
                    .filter { it.isNotEmpty() }.joinToString("\n")
            if (!export && retrySource != null) {
                initial = "retry"
                options += Choice("retry", t(R.string.backup_retry_password), next = true) {
                    retrySource?.let { uri ->
                        go(BackupPage.IMPORT)
                        request = PasswordRequest(source = uri)
                    }
                }
            }
            if (intent != null) {
                options += Choice("pick", t(R.string.backup_pick), next = true) {
                    if (export) chooseProtection(intent) else pick(intent)
                }
            }
            if (manager.availableDownloads) {
                if (export) {
                    options += Choice("downloads", t(R.string.backup_new_download), next = true) {
                        chooseProtection(null)
                    }
                } else {
                    options += Choice("downloads", t(R.string.backup_downloads), next = true) {
                        run(R.string.backup_read_failed, BackupPage.IMPORT) {
                            val items = manager.files()
                            currentCoroutineContext().ensureActive()
                            files = items
                            go(BackupPage.FILES)
                        }
                    }
                }
            }
            cancel()
        }
        BackupPage.PROTECTION -> {
            title = R.string.backup_protection
            help = t(R.string.backup_protection_help)
            initial = "protect"
            options += Choice("protect", t(R.string.backup_protect), next = true) {
                request = PasswordRequest(destinationPicker = destinationPicker)
            }
            options += Choice("plain", t(R.string.backup_plain), next = true) {
                go(BackupPage.PLAIN_CONFIRM)
            }
            cancel()
        }
        BackupPage.PLAIN_CONFIRM -> {
            title = R.string.backup_plain_title
            help = t(R.string.backup_plain_warning)
            initial = "cancel"
            cancel()
            options += Choice("savePlain", t(R.string.backup_plain_confirm)) {
                createArchive(destinationPicker, CharArray(0))
            }
        }
        BackupPage.FILES -> {
            title = R.string.backup_downloads
            help = t(if (files.isEmpty()) R.string.backup_none else R.string.backup_current_install)
            files.forEachIndexed { index, file ->
                options += Choice(index.toString(), file.title, next = true) {
                    inspect(file.uri)
                }
            }
            cancel()
        }
        BackupPage.REVIEW -> if (counts != null) {
            title = R.string.backup_review
            val network = counts.shares > 0 || counts.playlists > 0
            initial = "cancel"
            help = t(if (network) R.string.backup_confirm_network else R.string.backup_confirm)
            cancel()
            if (network) {
                options += Choice("consent", t(R.string.backup_consent),
                    t(if (allowNetwork) R.string.enabled else R.string.disabled), tick = allowNetwork) {
                    allowNetwork = !allowNetwork
                }
            }
            if (!network || allowNetwork) {
                options += Choice("replace", t(R.string.backup_replace)) {
                    if (!network || allowNetwork) restore()
                }
            }
        }
        BackupPage.BUSY -> help = t(R.string.backup_work)
        BackupPage.RESULT -> {
            title = notice
            help = if (notice == R.string.backup_restored) t(R.string.backup_grants)
                else context.getString(R.string.backup_success, savedName).trimStart()
            options += Choice("ok", t(android.R.string.ok)) { back() }
        }
    }
    key(page, retrySource != null) {
        if (page == BackupPage.REVIEW && counts != null) {
            Options(t(title), options, help, initial, positionKey = null, preview = { BackupCounts(counts) })
        } else {
            // Never retain an archive location, password prompt, or consent decision.
            val position = when (page) {
                BackupPage.HOME, BackupPage.EXPORT -> page.name
                BackupPage.IMPORT -> page.name.takeIf { retrySource == null }
                else -> null
            }
            Options(t(title), options, help, initial, positionKey = position)
        }
    }
    request?.let { input ->
        PasswordDialog(input, cancel = { request = null }) { password ->
            request = null
            if (input.source != null) inspect(input.source, password)
            else createArchive(input.destinationPicker, password)
        }
    }
}
