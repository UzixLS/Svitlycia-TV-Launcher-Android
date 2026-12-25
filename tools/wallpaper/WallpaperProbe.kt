package org.quiettv.launcher.home

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.launch
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.data.Wallpaper
import org.quiettv.launcher.prefs.Mode
import org.quiettv.launcher.prefs.Preferences

private const val TAG = "QuietTVWallpaper"

class WallpaperProbeActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        val prefs = Preferences(
            mode = if (intent.getBooleanExtra("light", false)) Mode.LIGHT else Mode.DARK,
            scale = intent.getIntExtra("scale", 0).coerceIn(0, 2),
        )
        val wallpaper = Wallpaper(this)
        val saved = File(noBackupFilesDir, "wallpaper.png")
        val initial = saved.lastModified()
        Log.i(TAG, "open previous=$initial")
        var committing = false
        setContent {
            TvSurface(prefs) {
                PictureBrowser(
                    wallpaper, listOf("probe" to VolumeStatus.READY),
                    onChoose = { image ->
                        if (!committing) {
                            committing = true
                            lifecycleScope.launch {
                                val ok = wallpaper.savePreview(image)
                                val read = wallpaper.read()
                                val matches = ok && read != null && read.width == image.width &&
                                    read.height == image.height && read.getPixel(5, 5) == image.getPixel(5, 5)
                                Log.i(TAG, "applied matches=$matches size=${image.width}x${image.height}")
                                finish()
                            }
                        }
                    },
                    onSystem = { error("No system picker in the isolated probe") },
                    onCancel = {
                        Log.i(TAG, "cancel unchanged=${saved.lastModified() == initial}")
                        finish()
                    },
                )
            }
        }
    }
}

/** Private fixtures only. No path or file name comes from outside the probe. */
class FixtureProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri): String = if (uri.lastPathSegment == "3") "image/png" else "image/jpeg"
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val id = uri.lastPathSegment?.toIntOrNull()?.takeIf { it in 1..100 }
            ?: throw FileNotFoundException()
        if (mode != "r") throw FileNotFoundException()
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
        Log.i(TAG, "opened id=$id")
        if (id == 5) Thread.sleep(800)
        val ctx = requireNotNull(context)
        val file = File(ctx.cacheDir, "synthetic-$id")
        if (!file.exists()) {
            when (id) {
                3 -> ctx.assets.open("large.png").use { input ->
                    file.outputStream().use { output -> input.copyTo(output) }
                }
                4 -> file.writeText("invalid JPEG")
                else -> generate(file, id)
            }
        }
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    private fun generate(file: File, id: Int) {
        val image = Bitmap.createBitmap(960, 540, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawColor(Color.rgb(20 + id * 31 % 100, 54 + id * 7 % 80, 120 + id * 3 % 90))
        paint.color = Color.YELLOW
        canvas.drawRect(0f, 0f, 125f, 125f, paint)
        paint.color = Color.CYAN
        canvas.drawRect(835f, 415f, 960f, 540f, paint)
        paint.color = Color.WHITE
        paint.textSize = 110f
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("#$id", 480f, 310f, paint)
        file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
        image.recycle()
        if (id == 2) {
            ExifInterface(file.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
        }
    }
}
