package org.quiettv.launcher.player

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import org.quiettv.launcher.data.Entry
import org.quiettv.launcher.network.openNetwork
import java.io.InputStream

/** Decode a bounded-size image off the UI thread, including mirrored EXIF orientations. */
private fun decode(resolver: ContentResolver, uri: Uri): Bitmap? =
    decodeStreams { resolver.openInputStream(uri) }

private fun decodeStreams(open: () -> InputStream?): Bitmap? {
    val opts = BitmapFactory.Options().apply {
        inJustDecodeBounds = true
        inSampleSize = 1
    }
    open()?.use { BitmapFactory.decodeStream(it, null, opts) }
    if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
    while (maxOf(opts.outWidth, opts.outHeight) / opts.inSampleSize > 3840 ||
        opts.outWidth.toLong() * opts.outHeight / opts.inSampleSize / opts.inSampleSize > 8_500_000L
    ) {
        opts.inSampleSize = opts.inSampleSize * 2
    }
    opts.inJustDecodeBounds = false
    val bitmap = open()?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
    val exif = runCatching { open()?.use { ExifInterface(it) } }.getOrNull()
    if (exif == null || (!exif.isFlipped && exif.rotationDegrees == 0)) return bitmap
    val transform = Matrix().apply {
        if (exif.isFlipped) postScale(-1f, 1f)
        postRotate(exif.rotationDegrees.toFloat())
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, transform, true)
}

@Composable
internal fun PhotoViewer(queue: List<Entry>, start: Int, onExit: () -> Unit, onOpened: (Entry) -> Unit) {
    var index by remember { mutableIntStateOf(start) }
    var attempt by remember { mutableIntStateOf(0) }
    var showName by remember { mutableStateOf(true) }
    val current = queue[index]
    val context = LocalContext.current.applicationContext
    var image by remember(current, attempt) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(current, attempt) { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    BackHandler(onBack = onExit)
    LaunchedEffect(focus) { focus.requestFocus() }
    LaunchedEffect(current, attempt) {
        showName = true
        image = try {
            runInterruptible(Dispatchers.IO) {
                val uri = current.uri ?: return@runInterruptible null
                if (uri.scheme == "smbqt") {
                    openNetwork(context, uri).use { file -> decodeStreams { SmbStream(file) } }
                } else decode(context.contentResolver, uri)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
        failed = image == null
    }
    LaunchedEffect(current, showName, image) {
        if (showName && image != null) {
            delay(3_000)
            showName = false
        }
    }
    Box(
        Modifier.fillMaxSize().focusRequester(focus).onPreviewKeyEvent {
            val e = it.nativeKeyEvent
            if (e.action != KeyEvent.ACTION_DOWN || e.repeatCount > 0) return@onPreviewKeyEvent false
            when (e.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> index = maxOf(0, index - 1)
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT -> index = minOf(queue.lastIndex, index + 1)
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                    if (failed) attempt++ else showName = !showName
                else -> return@onPreviewKeyEvent false
            }
            true
        }.focusable(),
        contentAlignment = Alignment.Center,
    ) {
        val bitmap = image
        when {
            failed -> PlaybackError(current.title)
            bitmap == null -> CircularProgressIndicator(color = Color.White)
            else -> {
                Image(bitmap.asImageBitmap(), current.title, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                LaunchedEffect(current, bitmap) {
                    if (queue[index] === current) onOpened(current)
                }
                if (showName) {
                    Text(
                        "${index + 1} / ${queue.size}    ${current.title}",
                        Modifier.align(Alignment.BottomCenter).padding(25.dp)
                            .background(Color(0xC4000000), RoundedCornerShape(16.dp))
                            .padding(horizontal = 24.dp, vertical = 10.dp),
                        fontSize = 20.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
