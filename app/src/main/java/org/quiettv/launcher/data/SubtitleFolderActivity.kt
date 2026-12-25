package org.quiettv.launcher.data

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** The system picker may grant temporary write access. Only read access survives this activity. */
class SubtitleFolderActivity : ComponentActivity() {
    private val grant by viewModels<SubtitleGrant>()
    private val picker = registerForActivityResult(StartActivityForResult()) { result ->
        val data = result.data
        val uri = data?.data
        when {
            result.resultCode != RESULT_OK -> complete(RESULT_CANCELED)
            data == null || uri == null || data.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION == 0 ->
                complete(RESULT_FIRST_USER)
            else -> completeWhenReady(grant.start(application, uri))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pending = grant.task
        when {
            pending != null -> completeWhenReady(pending)
            savedInstanceState?.getBoolean(CONNECTING) == true -> complete(RESULT_FIRST_USER)
            savedInstanceState == null -> {
                val tree = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
                )
                try {
                    picker.launch(tree)
                } catch (_: RuntimeException) {
                    complete(NO_PICKER)
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(CONNECTING, grant.task != null)
        super.onSaveInstanceState(outState)
    }

    private fun completeWhenReady(pending: Deferred<Boolean>) {
        lifecycleScope.launch {
            val connected = try {
                pending.await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            complete(if (connected) RESULT_OK else RESULT_FIRST_USER)
        }
    }

    private fun complete(code: Int) {
        setResult(code)
        finish()
    }

    internal companion object {
        const val NO_PICKER = RESULT_FIRST_USER + 1
        const val CONNECTING = "connecting"
    }
}

internal class SubtitleGrant : ViewModel() {
    var task: Deferred<Boolean>? = null
        private set

    fun start(app: Application, uri: Uri): Deferred<Boolean> = task ?: viewModelScope.async(Dispatchers.IO) {
        val path = subtitleTree(uri) ?: return@async false
        val manager = app.getSystemService(StorageManager::class.java) ?: return@async false
        val removable = manager.storageVolumes.any { volume ->
            volume.isRemovable && !volume.isEmulated && path.uuid.equals(volume.uuid, ignoreCase = true) &&
                (volume.state == Environment.MEDIA_MOUNTED || volume.state == Environment.MEDIA_MOUNTED_READ_ONLY)
        }
        removable && SubtitleFolders(app.contentResolver).connect(uri)
    }.also { task = it }
}
