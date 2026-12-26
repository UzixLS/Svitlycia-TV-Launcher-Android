package org.quiettv.launcher.home

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import androidx.core.graphics.withSave
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Kind
import org.quiettv.launcher.data.VolumeStatus
import org.quiettv.launcher.favorites.FavoriteKind
import org.quiettv.launcher.favorites.FavoriteState
import kotlin.math.roundToInt

/** One instance per theme, locale and type scale. All drawing runs on the UI thread. */
internal class CatalogPainter(
    private val context: Context,
    palette: Palette,
    density: Float,
    font: Float,
) {
    private val p = palette
    private val dp = density
    private val sp = density * font
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val focus = androidx.compose.ui.graphics.Paint()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bitmapBounds = RectF()
    private val pictureClip = Path()
    private val closeTitle = context.getString(R.string.close_folder)
    private val unavailable = context.getString(R.string.favorite_unavailable)
    private val semibold = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 600, false)
        else Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private val listName = Face(35, semibold, Paint.Align.LEFT)
    private val listTime = Face(30, Typeface.DEFAULT, Paint.Align.RIGHT)
    private val tileAlign = if (p.light) Paint.Align.CENTER else Paint.Align.LEFT
    private val tileName = Face(if (p.light) 32 else 34, semibold, tileAlign)
    private val tileTime = Face(if (p.light) 26 else 27, Typeface.DEFAULT, tileAlign)
    private val coverName = Face(31, semibold, Paint.Align.CENTER)
    private val coverTime = Face(26, Typeface.DEFAULT, Paint.Align.CENTER)
    private var opacity = 255

    private inner class Face(size: Int, face: Typeface, align: Paint.Align) {
        val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = face
            textSize = size * sp
            textAlign = align
        }
        val step = ink.textSize * 1.16f
        val baseline = -(ink.ascent() + ink.descent()) / 2f
    }

    // Never use Item as a key or retain it here. It contains the directory and all siblings.
    private class Caption(
        val raw: String, val seconds: Long, val width: Int, val name: Face, val threeLines: Boolean,
        val first: String, val second: String?, val third: String?, val time: String, val reserve: Float,
    )

    private val captions = LruCache<String, Caption>(384)

    private fun caption(
        item: CatalogTile, available: Float, tile: Boolean,
        name: Face = if (tile) tileName else listName,
        threeLines: Boolean = item is Program || item is RecentTile && item.artwork is Program,
    ): Caption {
        val raw = when {
            item is Item && item.status != null -> context.getString(folderStatus(item, compact = tile))
            item is Item && item.close -> closeTitle
            else -> item.title
        }
        val seconds = when {
            item is Item && item.status == null -> item.entry.durationMs / 1000
            item is RecentTile && !item.item.available -> -1L
            item is RecentTile -> (item.item.entry?.durationMs ?: 0L) / 1000
            else -> 0L
        }
        val width = available.toInt().coerceAtLeast(1)
        val old = captions.get(item.key)
        if (old != null && old.width == width && old.name === name && old.threeLines == threeLines &&
            old.raw == raw && old.seconds == seconds) return old

        val time = when {
            seconds == -1L -> unavailable
            seconds >= 3600 -> context.getString(R.string.hours_minutes, seconds / 3600, seconds / 60 % 60)
            seconds >= 60 -> context.getString(R.string.minutes, seconds / 60)
            seconds > 0 -> context.getString(R.string.seconds, seconds)
            else -> ""
        }
        val reserve = when {
            tile -> 0f
            item is Item && item.isFolder && !item.close -> 40 * dp
            time.isNotEmpty() -> listTime.ink.measureText(time)
            else -> 0f
        }
        val limit = (width - reserve).toInt().coerceAtLeast(1)
        val ink = name.ink
        val title = raw.replace('\n', ' ').replace('\r', ' ')
        var first = title
        var second: String? = null
        var third: String? = null
        // A short label may borrow a few dp of the tile padding to avoid
        // wrapping a single trailing letter. Keep regular line widths otherwise.
        val singleLineLimit = if (tile) limit + 9 * dp else limit.toFloat()
        if (ink.measureText(title) > singleLineLimit) {
            if (tile) {
                // A channel title can use three lines. Files reserve the last line for duration.
                val layout = StaticLayout.Builder.obtain(title, 0, title.length, ink, limit)
                    .setIncludePad(false).setMaxLines(if (threeLines) 3 else 2).build()
                val cut = layout.getLineEnd(0)
                first = title.take(cut).trimEnd()
                if (threeLines && layout.lineCount > 2) {
                    val next = layout.getLineEnd(1)
                    second = title.substring(cut, next).trim()
                    third = TextUtils.ellipsize(title.drop(next).trimStart(), ink, limit.toFloat(),
                        TextUtils.TruncateAt.END).toString()
                } else {
                    val tail = title.drop(cut).trimStart()
                    if (tail.isNotEmpty()) {
                        val truncate = if (item is Program || item is RecentTile && item.artwork is Program)
                            TextUtils.TruncateAt.END else TextUtils.TruncateAt.START
                        second = TextUtils.ellipsize(tail, ink, limit.toFloat(), truncate).toString()
                    }
                }
            } else {
                first = TextUtils.ellipsize(title, ink, limit.toFloat(), TextUtils.TruncateAt.MIDDLE).toString()
            }
        }
        return Caption(raw, seconds, width, name, threeLines, first, second, third, time, reserve).also {
            captions.put(item.key, it)
        }
    }

    fun paint(
        canvas: Canvas, item: CatalogTile, x: Float, y: Float, width: Float, height: Float,
        row: SectionRow.Content, picture: Bitmap?, first: Boolean, last: Boolean,
        selected: Boolean, alpha: Float, opening: Boolean,
    ) {
        if (width <= 0f || height <= 0f || alpha <= 0f) return
        val save = canvas.save()
        try {
            canvas.translate(x, y)
            if (!canvas.clipRect(0f, 0f, width, height)) return
            opacity = (alpha.coerceAtMost(1f) * 255).roundToInt()
            if (row.columns == 1) canvas.list(item, width, height, first, last, selected, row.thumbnails, picture)
            else {
                // In a narrow strip, centring the new file can push its parent
                // off the left edge before we hand over the highlight. Let the
                // glyph and title stay inside the shrinking visible portion.
                val inset = if (opening && row.strip != null) (-x).coerceIn(0f, .52f * width) else 0f
                canvas.tile(item, width, height, selected, row, picture, inset)
            }
        } finally {
            canvas.restoreToCount(save)
        }
    }

    private fun Paint.tinted(tint: Color): Paint {
        color = tint.toArgb()
        if (opacity < 255) alpha = alpha * opacity / 255
        return this
    }

    private fun Canvas.target(
        x: Float, y: Float, w: Float, h: Float, radius: Float, selected: Boolean,
        background: Color = p.card, outline: Color = p.line,
    ) {
        if (w <= 0f || h <= 0f) return
        withSave {
            translate(x, y)
            val bg = if (selected) {
                p.focus.applyTo(Size(w, h), focus, opacity / 255f)
                focus.asFrameworkPaint()
            } else fill.tinted(background)
            drawRoundRect(0f, 0f, w, h, radius, radius, bg)
            border.strokeWidth = (if (selected) 4 else 2) * dp
            val pad = border.strokeWidth / 2f
            val inner = radius - pad
            drawRoundRect(pad, pad, w - pad, h - pad, inner, inner, border.tinted(if (selected) p.focusLine else outline))
        }
    }

    private fun Canvas.list(
        item: CatalogTile, w: Float, h: Float, first: Boolean, last: Boolean, selected: Boolean,
        thumbnails: Boolean, picture: Bitmap?,
    ) {
        val depth = (item as? Item)?.depth ?: 0
        val nested = depth > 0
        val inset = (depth.coerceAtMost(6) * 38 + 8) * dp
        val left = inset + (if (nested) 22 else 2) * dp
        val right = w - 10 * dp
        val middle = h / 2f
        val fg = if (selected) p.focusText else p.text
        val hint = if (selected) fg else p.secondary
        val radius = 24 * dp
        if (first || last) {
            // The cell clip leaves only the corners on the outside of the section.
            drawRoundRect(0f, if (first) 0f else -radius, w, if (last) h else h + radius,
                radius, radius, fill.tinted(p.panel))
        } else drawRect(0f, 0f, w, h, fill.tinted(p.panel))
        if (nested) {
            drawRect(inset, 0f, w - 8 * dp, h, fill.tinted(p.nested))
            drawRect(inset + 6 * dp, 0f, inset + 10 * dp, h, fill.tinted(p.accent))
        }
        if (!last) drawRect(inset + 90 * dp, h - 1.8f * dp, w - 30 * dp, h - .2f * dp, fill.tinted(p.line))
        if (selected) target(left, 2 * dp, right - left, h - 4 * dp, 16 * dp, true)
        val start = if (thumbnails) {
            artwork(item, picture, left + 76 * dp, middle, 108 * dp, h - 16 * dp, 50 * dp, selected)
            left + 152 * dp
        } else {
            icon(item, left + 24 * dp, middle, 50 * dp, selected)
            left + 100 * dp
        }
        val end = right - 24 * dp
        val label = caption(item, end - 24 * dp - start, false)
        drawText(label.first, start, middle + listName.baseline, listName.ink.tinted(fg))
        if (item is Item && item.isFolder && !item.close) {
            glyph(if (item.expanded) Symbols.down else Symbols.right, end - label.reserve, middle, 40 * dp, hint)
        } else if (label.time.isNotEmpty()) {
            drawText(label.time, end, middle + listTime.baseline, listTime.ink.tinted(hint))
        }
    }

    private fun Canvas.tile(
        item: CatalogTile, w: Float, h: Float, selected: Boolean, row: SectionRow.Content, picture: Bitmap?,
        inset: Float,
    ) {
        if (item is Item && item.depth != 0) {
            val band = if (item.depth % 2 == 1) p.nesting
                else if (p.light) Color(0xFFD8B98D) else Color(0xFF6D69A6)
            drawRect(0f, 0f, w, h, fill.tinted(band))
        }
        val nested = item is Item && (item.close || item.expanded || (item.depth != 0 && !p.light))
        target(9 * dp, 9 * dp, w - 18 * dp, h - 18 * dp, 24 * dp, selected,
            if (nested) p.nested else p.card, if (item is Item && item.expanded) p.accent else p.line)

        if (inset > 0f) {
            clipRect(inset, 0f, w - 16 * dp, h)
            translate(if (p.light || row.compact || row.thumbnails) inset / 2 else inset, 0f)
        }
        if (row.compact || row.thumbnails) {
            cover(item, row, picture, w, h, selected)
            return
        }
        val label = caption(item, w - (if (p.light) 42 else 145) * dp, true)
        val fg = if (selected) p.focusText else p.text
        val lines = when {
            label.third != null -> 3
            label.second != null -> 2
            else -> 1
        }
        val gap = if (p.light) 0f else 4 * dp
        val timeHeight = if (label.time.isEmpty()) 0f else gap + tileTime.step
        val extra = if (p.light) 84 * dp else 0f
        val top = (h - extra - tileName.step * lines - timeHeight) / 2f
        val start = if (p.light) w / 2f else 112 * dp
        if (p.light) icon(item, start - 37.5f * dp, top + 37.5f * dp, 75 * dp, selected)
        else icon(item, 33 * dp, h / 2f, 60 * dp, selected)

        val ink = tileName.ink.tinted(fg)
        val baseline = top + extra + tileName.step / 2f + tileName.baseline
        drawText(label.first, start, baseline, ink)
        if (label.second != null) drawText(label.second, start, baseline + tileName.step, ink)
        if (label.third != null) drawText(label.third, start, baseline + 2 * tileName.step, ink)
        if (label.time.isNotEmpty()) {
            val center = top + extra + lines * tileName.step + gap + tileTime.step / 2f
            drawText(label.time, start, center + tileTime.baseline, tileTime.ink.tinted(if (selected) fg else p.secondary))
        }
    }

    private fun Canvas.cover(
        item: CatalogTile, row: SectionRow.Content, picture: Bitmap?, w: Float, h: Float, selected: Boolean,
    ) {
        val center = w / 2f
        val imageHeight = row.pictureHeight * dp
        val imageBottom = 21 * dp + imageHeight
        artwork(item, picture, center, imageBottom - imageHeight / 2, w - 42 * dp, imageHeight, 76 * dp, selected)
        val label = caption(item, w - 44 * dp, true, coverName,
            !row.compact && (item is Program || item is RecentTile && item.artwork is Program))
        val lines = if (label.third != null) 3 else if (label.second != null) 2 else 1
        val duration = if (label.time.isEmpty()) 0f else coverTime.step
        val textHeight = coverName.step * lines + duration
        val top = (imageBottom + h - 9 * dp - textHeight) / 2f
        val baseline = top + coverName.step / 2f + coverName.baseline
        val ink = coverName.ink.tinted(if (selected) p.focusText else p.text)
        drawText(label.first, center, baseline, ink)
        if (label.second != null) drawText(label.second, center, baseline + coverName.step, ink)
        if (label.third != null) drawText(label.third, center, baseline + coverName.step * 2, ink)
        if (duration > 0) {
            val y = top + textHeight - duration / 2f + coverTime.baseline
            drawText(label.time, center, y, coverTime.ink.tinted(if (selected) p.focusText else p.secondary))
        }
    }

    /** Fit the complete image in its slot. Never crop faces or distort narrow movie posters. */
    private fun Canvas.artwork(
        item: CatalogTile, image: Bitmap?, x: Float, y: Float, w: Float, h: Float, size: Float, selected: Boolean,
    ) {
        if (image == null || image.isRecycled || image.width <= 0 || image.height <= 0) {
            icon(item, x - size / 2, y, size, selected)
            return
        }
        val ratio = minOf(w / image.width, h / image.height)
        if (ratio <= 0f) return
        val dx = image.width * ratio / 2
        val dy = image.height * ratio / 2
        bitmapBounds.set(x - dx, y - dy, x + dx, y + dy)
        bitmapPaint.alpha = opacity
        withSave {
            pictureClip.rewind()
            pictureClip.addRoundRect(bitmapBounds, 10 * dp, 10 * dp, Path.Direction.CW)
            clipPath(pictureClip)
            drawBitmap(image, null, bitmapBounds, bitmapPaint)
        }
    }

    private fun Canvas.icon(item: CatalogTile, x: Float, center: Float, size: Float, selected: Boolean) {
        if (item is Program || item is RecentTile) {
            val recent = (item as? RecentTile)?.item
            val program = item as? Program ?: (item as? RecentTile)?.artwork as? Program
            val icon = program?.source?.icon ?: recent?.app?.icon
            if (icon != null && !icon.isRecycled) {
                bitmapBounds.set(x, center - size / 2, x + size, center + size / 2)
                bitmapPaint.alpha = opacity
                drawBitmap(icon, null, bitmapBounds, bitmapPaint)
            } else {
                val color = when {
                    selected -> p.focusText
                    recent?.available == false -> p.secondary
                    recent?.kind == FavoriteKind.FOLDER || recent?.kind == FavoriteKind.IPTV_GROUP -> p.folder
                    recent?.kind == FavoriteKind.AUDIO -> p.sound
                    recent?.kind == FavoriteKind.PHOTO -> p.photo
                    else -> p.accent
                }
                val symbol = if (recent == null) Symbols.video else Symbols.recent.getValue(recent.kind)
                glyph(symbol, x, center, size, color)
            }
            if (recent != null && recent.state != FavoriteState.READY) {
                val badge = if (recent.available) Symbols.cloud else Symbols.unlinked
                val cx = x + size * .82f
                val cy = center + size * .28f
                drawCircle(cx, cy, size * .26f, fill.tinted(p.panel))
                glyph(badge, cx - size * .20f, cy, size * .40f, p.text)
            }
            return
        }
        if (item !is Item) return
        val symbol = when {
            item.status == VolumeStatus.SCANNING -> Symbols.waiting
            item.status != null -> Symbols.refresh
            item.close -> Symbols.close
            item.isFolder -> if (item.expanded) Symbols.open else Symbols.folder
            item.entry.kind == Kind.PHOTO -> Symbols.photo
            item.entry.kind == Kind.VIDEO -> Symbols.video
            item.entry.kind == Kind.AUDIO -> Symbols.audio
            else -> Symbols.other
        }
        val tint = when {
            selected -> p.focusText
            item.close -> p.accent
            item.isFolder -> p.folder
            item.entry.kind == Kind.PHOTO -> p.photo
            item.entry.kind == Kind.VIDEO -> p.accent
            item.entry.kind == Kind.AUDIO -> p.sound
            else -> p.secondary
        }
        glyph(symbol, x, center, size, tint)
    }

    private fun Canvas.glyph(symbol: Path, x: Float, center: Float, size: Float, color: Color) {
        withSave {
            translate(x, center - size / 2f)
            scale(size / 24f, size / 24f)
            drawPath(symbol, fill.tinted(color))
        }
    }

    /** These Material symbols are flat, filled paths with the same 24-unit viewport. */
    private object Symbols {
        private fun shape(vector: ImageVector) = Path().apply {
            for (node in vector.root) {
                if (node is VectorPath) addPath(node.pathData.toPath().asAndroidPath())
            }
        }

        val waiting = shape(Icons.Rounded.HourglassEmpty)
        val recent = FavoriteKind.entries.associateWith { shape(it.icon()) }
        val cloud = shape(Icons.Rounded.Cloud)
        val unlinked = shape(Icons.Rounded.LinkOff)
        val refresh = shape(Icons.Rounded.Refresh)
        val close = shape(Icons.Rounded.SubdirectoryArrowLeft)
        val folder = shape(Icons.Rounded.Folder)
        val open = shape(Icons.Rounded.FolderOpen)
        val photo = shape(Icons.Rounded.Photo)
        val video = shape(Icons.Rounded.SmartDisplay)
        val audio = shape(Icons.Rounded.MusicNote)
        val other = shape(Icons.Rounded.Description)
        val down = shape(Icons.Rounded.KeyboardArrowDown)
        val right = shape(Icons.AutoMirrored.Rounded.KeyboardArrowRight)
    }
}
