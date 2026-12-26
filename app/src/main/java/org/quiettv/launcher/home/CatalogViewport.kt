package org.quiettv.launcher.home

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import org.quiettv.launcher.R
import org.quiettv.launcher.prefs.SectionView
import org.quiettv.launcher.thumbnails.ThumbnailLoader

private fun ThumbnailLoader.picture(row: SectionRow.Content, tile: CatalogTile) =
    if (!row.thumbnails) null else peek(tile, row.compact &&
        (tile is Program || tile is RecentTile && tile.artwork is Program))

/** A moving grid tile can slide beneath a neighbour. Exclude its whole slot,
 * including the gap at the rounded edge, so two labels never share pixels. */
private fun android.graphics.Canvas.excludeFront(
    frame: CatalogFrame, index: Int, width: Float, t: Float,
    left: Float, top: Float, right: Float, bottom: Float,
) {
    for (i in index + 1 until frame.files.size) {
        val front = frame.files[i]
        val height = front.cell.height.toFloat()
        val x = front.x(t)
        val y = front.y(t)
        val wrap = front.continuation(x)
        if (wrap == 0 && (y + height <= top || y >= bottom)) continue
        val clip = front.clip(t)
        if (clip.empty) continue
        val step = width / front.cell.row.columns
        for (piece in 0..(if (wrap == 0) 0 else 1)) {
            val px = x * step + piece * wrap * width
            val py = y - piece * wrap * height
            val x0 = px + step * clip.left
            val x1 = px + step * clip.right
            val y0 = py + height * clip.top
            val y1 = py + height * clip.bottom
            if (x1 > left && x0 < right && y1 > top && y0 < bottom) {
                clipOutRect(x0, y0, x1, y1)
            }
        }
    }
}

/**
 * File rows share a single display list. A held key only changes the selected key and, at
 * the edge, a short window of cells. An animation never recomposes the whole dashboard.
 */
@Composable
internal fun CatalogViewport(
    navigator: CatalogNavigator, access: Access, onPick: (String) -> Unit, modifier: Modifier,
    thumbnails: ThumbnailLoader, visible: Boolean, pressedId: String? = null,
) {
    val context = LocalContext.current
    val p = palette
    val locale = LocalConfiguration.current.locales[0]
    val frame = navigator.frame
    val geometry = frame.layout.geometry
    val painter = remember(context, geometry, p, locale) {
        CatalogPainter(context, p, geometry.density, geometry.font)
    }
    val selection = navigator.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Keep one lifecycle owner of background work. Replacing a navigator must
    // not let the previous composition cancel the new window's requests.
    val activeWindow by rememberUpdatedState(navigator.takeIf { visible })
    LaunchedEffect(lifecycle, thumbnails) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            try {
                // Sample at a window/priority change and when the animation settles.
                // Neither a rendered frame nor a cache update queues more requests.
                snapshotFlow {
                    activeWindow?.let { home ->
                        val current = home.frame
                        Triple(current, home.current.value, current.fraction >= 1f)
                    }
                }.collect { window ->
                    if (window == null) thumbnails.show(emptyList())
                    else {
                        val (cards, posters) = window.first.visibleThumbnails(window.second)
                        thumbnails.show(cards, posters)
                    }
                }
            } finally {
                thumbnails.show(emptyList(), emptySet())
            }
        }
    }
    val density = LocalDensity.current
    val accessibility = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var spoken by remember(accessibility) { mutableStateOf(accessibility.isEnabled) }
    DisposableEffect(accessibility) {
        val listener = AccessibilityManager.AccessibilityStateChangeListener { spoken = it }
        accessibility.addAccessibilityStateChangeListener(listener)
        spoken = accessibility.isEnabled
        onDispose { accessibility.removeAccessibilityStateChangeListener(listener) }
    }
    LaunchedEffect(frame) {
        if (frame.fraction < 1f) {
            // Directory enumeration and building the navigation index can
            // consume more than a frame. Never charge that time to the reveal.
            val began = if (frame.anchor != null || frame.shortcutTransition) withFrameNanos { it } else frame.startedAtNanos
            while (frame.fraction < 1f) {
                withFrameNanos { now ->
                    val t = ((now - began) / (frame.duration * 1_000_000f)).coerceIn(0f, 1f)
                    val eased = if (frame.anchor != null) t * t * (3f - 2f * t) else 1f - (1f - t) * (1f - t)
                    frame.fraction = maxOf(frame.fraction, eased)
                }
            }
        }
    }

    Box(modifier.clipToBounds().onSizeChanged { navigator.resize(it.height) }) {
        Canvas(Modifier.fillMaxSize().pointerInput(navigator, onPick) {
            detectTapGestures { point ->
                val shown = navigator.frame
                val t = shown.fraction
                val key = shown.files.lastOrNull {
                    it.contains(point.x * it.cell.row.columns / size.width, point.y, t)
                }?.cell?.key
                if (key != null) onPick(key)
            }
        }) {
            // Observe memory-cache completion in the draw phase only.
            @Suppress("UNUSED_EXPRESSION")
            thumbnails.revision
            val t = frame.fraction
            val active = frame.highlighted(selection.value, t)
            drawIntoCanvas { output ->
                val canvas = output.nativeCanvas
                for ((index, motion) in frame.files.withIndex()) {
                    val cell = motion.cell
                    val file = cell.tile ?: continue
                    val y = motion.y(t)
                    val height = cell.height.toFloat()
                    val focused = cell.key == active && (!motion.leaving || frame.anchor != null && t < 1f)
                    val opacity = if (focused) 1f else motion.alpha(t) * frame.layout.sections.opacity(cell.key, active)
                    if (opacity <= 0f) continue
                    val mask = motion.clip(t)
                    if (mask.empty) continue
                    val row = cell.row as SectionRow.Content
                    val columns = row.columns
                    val width = size.width / columns
                    val x = motion.x(t)
                    val wrap = motion.continuation(x)
                    for (piece in 0..(if (wrap == 0) 0 else 1)) {
                        val tx = x * width + piece * wrap * size.width
                        val ty = y - piece * wrap * height
                        val left = tx + width * mask.left
                        val right = tx + width * mask.right
                        val top = ty + height * mask.top
                        val bottom = ty + height * mask.bottom
                        if (left >= size.width || right <= 0f || top >= size.height || bottom <= 0f) continue
                        val picture = thumbnails.picture(row, file)
                        val save = canvas.save()
                        try {
                            if (!canvas.clipRect(left, top, right, bottom)) continue
                            if (t < 1f && frame.anchor != null && !cell.inStrip && columns > 1) {
                                canvas.excludeFront(frame, index, size.width, t, left, top, right, bottom)
                            }
                            painter.paint(canvas, file, tx, ty, width, height, row, picture,
                                row.first, row.last, focused, opacity, frame.anchor != null && t < 1f)
                        } finally {
                            canvas.restoreToCount(save)
                        }
                    }
                }
            }
        }

        // Retain full accessible names and actions separately from the truncated drawing.
        val close = stringResource(R.string.close_folder)
        if (spoken) for (motion in frame.files) {
            val cell = motion.cell
            if (motion.leaving || cell.y >= frame.viewport || cell.y + cell.height <= 0 ||
                cell.column < 0 || cell.column >= cell.row.columns) continue
            val file = cell.tile ?: continue
            key(cell.key) {
                val name = when (file) {
                    is RecentTile -> if (file.item.available) file.title else
                        file.title + ", " + stringResource(R.string.favorite_unavailable)
                    is Program -> file.title
                    is Item -> if (file.status != null) stringResource(folderStatus(file))
                        else remember(cell.key, file.title, close) {
                            val raw = file.title
                            val filename = file.entry.id.substringAfterLast('/')
                            if (file.close) close else if (filename.startsWith("$raw.")) filename else raw
                        }
                }
                val row = cell.row as SectionRow.Content
                val label = if (row.thumbnails) {
                    thumbnails.revision
                    if (thumbnails.picture(row, file) != null) stringResource(R.string.with_preview, name) else name
                } else name
                Box(
                    Modifier.fillMaxWidth(1f / cell.row.columns)
                        .height(with(density) { cell.height.toDp() })
                        .graphicsLayer {
                            translationX = motion.x(frame.fraction) * size.width
                            translationY = motion.y(frame.fraction)
                        }
                        .semantics {
                            contentDescription = label
                            selected = cell.key == selection.value
                            role = Role.Button
                            onClick { onPick(cell.key); true }
                        },
                )
            }
        }
        for (motion in frame.chrome) {
            val row = motion.cell.row
            val card = motion.cell.favorite
            val action = row is SectionRow.Content
            key(motion.cell.key) {
                val hidden = motion.leaving || (action || card >= 0) &&
                    (motion.cell.column < 0 || motion.cell.column >= row.columns)
                val width = if (action || card >= 0) 1f / row.columns else 1f
                val showing by remember(frame, motion) {
                    derivedStateOf { !motion.leaving || frame.fraction < 1f }
                }
                if (showing) Box(
                    Modifier.fillMaxWidth(width).graphicsLayer {
                        val t = frame.fraction
                        translationX = motion.x(t) * size.width
                        translationY = motion.y(t)
                        alpha = motion.alpha(t)
                    }.drawWithContent {
                        val mask = motion.clip(frame.fraction)
                        if (!mask.empty) {
                            clipRect(size.width * mask.left, size.height * mask.top,
                                size.width * mask.right, size.height * mask.bottom) {
                                this@drawWithContent.drawContent()
                            }
                        }
                    }.then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier),
                ) {
                    if (action) {
                        ExpandCard(motion.cell.key, motion.cell.key == selection.value, row.columns == 1, onPick,
                            Modifier.fillMaxWidth().height(with(density) { motion.cell.height.toDp() })
                                .padding(if (row.columns == 1) 3.dp else 9.dp))
                    } else if (row is SectionRow.Favorites && card >= 0) {
                        FavoriteCard(row, card, selection.value == motion.cell.key, onPick,
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp)
                                .graphicsLayer { alpha = frame.layout.sections.opacity(motion.cell.key, selection.value) }, pressedId)
                    } else {
                        val id = if (row is SectionRow.Heading) row.id else row.strip
                        val strip = id?.let { frame.layout.sections.strips[it] }
                        val indicator = if (strip == null || strip.keys.size <= strip.columns) "" else {
                            val active = selection.value
                            val sections = frame.layout.sections
                            val place = if (sections.row(active) === strip) sections.nav.locate(active)?.col
                                else null
                            val start = frame.offsets[requireNotNull(strip.strip)] ?: 0
                            val last = minOf(start + strip.columns, strip.keys.size)
                            val range = if (place == null) "${start + 1}–$last" else (place + 1).toString()
                            "‹  $range / ${strip.keys.size}  ›"
                        }
                        val detail = when {
                            strip is SectionRow.Content && strip.compact ||
                                strip is SectionRow.Favorites && strip.view == SectionView.COMPACT -> {
                                val sections = frame.layout.sections
                                val active = selection.value
                                val col = if (sections.row(active) === strip) sections.nav.locate(active)?.col else null
                                when {
                                    col == null -> ""
                                    strip is SectionRow.Favorites -> strip.items.getOrNull(col)?.title.orEmpty()
                                    strip is SectionRow.Content -> {
                                        val tile = strip.items.getOrNull(col)
                                        when {
                                            tile is Item && tile.status != null -> stringResource(folderStatus(tile))
                                            tile is Item && tile.close -> close
                                            else -> tile?.title.orEmpty()
                                        }
                                    }
                                    else -> ""
                                }
                            }
                            else -> ""
                        }
                        DashboardRow(row, highlight(row, selection), access, onPick, indicator, detail,
                            frame.layout.sections, pressedId)
                    }
                }
            }
        }
    }
}
