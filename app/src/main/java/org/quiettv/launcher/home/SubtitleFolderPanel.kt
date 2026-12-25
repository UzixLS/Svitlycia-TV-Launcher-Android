package org.quiettv.launcher.home

import android.app.Activity
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.quiettv.launcher.R
import org.quiettv.launcher.data.SubtitleFolder
import org.quiettv.launcher.data.SubtitleFolderActivity
import org.quiettv.launcher.data.SubtitleFolders

@Composable
internal fun SubtitleFolderPanel(model: HomeModel) {
    val context = LocalContext.current
    val folders = remember(context) { SubtitleFolders(context.applicationContext.contentResolver) }
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var connected by remember { mutableStateOf<List<SubtitleFolder>>(emptyList()) }
    var loaded by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<SubtitleFolder?>(null) }
    var busy by remember { mutableStateOf(false) }
    var initial by remember { mutableStateOf("add") }

    fun title(folder: SubtitleFolder) = folder.path.directory.ifEmpty { context.getString(R.string.subtitle_root) }
    fun device(folder: SubtitleFolder) =
        model.volumes.firstOrNull { it.id == folder.path.diskId }?.title ?: folder.path.uuid

    fun notice(id: Int) = Toast.makeText(context, context.getString(id), Toast.LENGTH_LONG).show()

    LaunchedEffect(revision) {
        val grants = folders.connected()
        if (grants == null) notice(R.string.subtitle_grant_error) else connected = grants
        loaded = true
    }
    val picker = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        when (result.resultCode) {
            Activity.RESULT_OK -> {
                revision++
                model.reload()
            }
            Activity.RESULT_CANCELED -> Unit
            SubtitleFolderActivity.NO_PICKER -> notice(R.string.subtitle_no_picker)
            else -> notice(R.string.subtitle_folder_error)
        }
    }

    val folder = removing
    BackHandler(enabled = folder != null) { if (!busy) removing = null }
    if (folder != null) {
        val help = device(folder) + "  ·  " + folder.path.uuid + "\n" + title(folder) +
            "\n\n" + context.getString(R.string.subtitle_disconnect_help)
        Options(
            context.getString(R.string.subtitle_disconnect_title),
            listOf(
                Choice("back", context.getString(R.string.go_back)) { if (!busy) removing = null },
                Choice("remove", context.getString(R.string.subtitle_disconnect)) {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            // Refresh the index even if Home dismisses this menu during the Binder call.
                            val released = withContext(NonCancellable) {
                                folders.disconnect(folder).also { if (it) model.reload() }
                            }
                            if (isActive) {
                                if (!released) notice(R.string.subtitle_grant_error)
                                initial = "add"
                                connected = connected.filterNot { released && it == folder }
                                revision++
                                removing = null
                                busy = false
                            }
                        }
                    }
                },
            ), help, "back", positionKey = null,
        )
        return
    }

    val choices = buildList {
        add(Choice("add", context.getString(R.string.subtitle_add_folder), symbol = Icons.Rounded.Add) {
            initial = "add"
            try {
                picker.launch(Intent(context, SubtitleFolderActivity::class.java))
            } catch (_: RuntimeException) {
                notice(R.string.subtitle_no_picker)
            }
        })
        for (access in connected) {
            val id = access.uri.toString()
            add(Choice(id, title(access), device(access), next = true, symbol = Icons.Rounded.Folder) {
                initial = id
                removing = access
            })
        }
    }
    Options(
        context.getString(R.string.subtitle_folders), choices,
        context.getString(R.string.subtitle_folder_help), initial,
        positionKey = "main".takeIf { loaded },
    )
}
