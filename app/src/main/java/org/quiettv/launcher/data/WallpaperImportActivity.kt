package org.quiettv.launcher.data

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** Own the picker's temporary grants here. The launcher receives just a result code. */
class WallpaperImportActivity : ComponentActivity() {
    private val transfer by viewModels<WallpaperTransfer>()

    private val picker = registerForActivityResult(OpenDocument()) { uri ->
        if (uri == null) {
            complete(RESULT_CANCELED)
        } else {
            deliver(transfer.start(Wallpaper(applicationContext), uri))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pending = transfer.task
        when {
            pending != null -> deliver(pending)
            // The process died during the copy. Never save or reacquire the original URI.
            savedInstanceState?.getBoolean(COPYING) == true -> complete(RESULT_FIRST_USER)
            savedInstanceState == null -> {
                try {
                    picker.launch(arrayOf("image/*"))
                } catch (_: RuntimeException) {
                    complete(RESULT_FIRST_USER)
                }
            }
            // Otherwise the picker is still open. ActivityResultRegistry will route the result.
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(COPYING, transfer.task != null)
        super.onSaveInstanceState(outState)
    }

    private fun deliver(task: Deferred<Boolean>) {
        lifecycleScope.launch {
            val copied = try {
                task.await()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            complete(if (copied) RESULT_OK else RESULT_FIRST_USER)
        }
    }

    private fun complete(code: Int) {
        setResult(code)
        finish()
    }

    private companion object {
        const val COPYING = "copying"
    }
}

/** Retain the running copy across configuration changes without retaining an Activity. */
internal class WallpaperTransfer : ViewModel() {
    var task: Deferred<Boolean>? = null
        private set

    fun start(wallpaper: Wallpaper, uri: Uri): Deferred<Boolean> =
        task ?: viewModelScope.async { wallpaper.set(uri) }.also { task = it }
}