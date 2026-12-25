package org.quiettv.launcher.home

import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
import org.quiettv.launcher.R

/**
 * File rows share a single display list. A held key only changes the selected key and, at
 * the edge, a short window of cells. An animation never recomposes the whole dashboard.
 */
@Composable
internal fun CatalogViewport(
    navigator: CatalogNavigator, access: Access, onPick: (String) -> Unit, modifier: Modifier,
) {
    val context = LocalContext.current
    val p = palette
    val locale = LocalConfiguration.current.locales[0]
    val frame = navigator.frame
    val geometry = frame.layout.geometry
    val painter = remember(context, geometry, p.light, locale) {
        CatalogPainter(context, p, geometry.density, geometry.font)
    }
    val selection = navigator.current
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
            val start = System.nanoTime()
            while (frame.fraction < 1f) {
                withFrameNanos { now ->
                    val t = ((now - start) / (frame.duration * 1_000_000f)).coerceIn(0f, 1f)
                    frame.fraction = maxOf(frame.fraction, 1f - (1f - t) * (1f - t))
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
                    val width = size.width.toFloat() / it.cell.row.columns
                    val dx = point.x - it.x(t) * width
                    val dy = point.y - it.y(t)
                    !it.leaving && dx >= 0f && dx < width && dy >= 0f && dy < it.cell.height
                }?.cell?.key
                if (key != null) onPick(key)
            }
        }) {
            val active = selection.value
            val t = frame.fraction
            drawIntoCanvas { output ->
                val canvas = output.nativeCanvas
                for (motion in frame.files) {
                    val cell = motion.cell
                    val file = cell.tile ?: continue
                    val y = motion.y(t)
                    val height = cell.height.toFloat()
                    val opacity = motion.alpha(t)
                    if (opacity <= 0f || y >= size.height || y + height <= 0f) continue
                    val row = cell.row as SectionRow.Content
                    val columns = row.columns
                    val width = size.width / columns
                    painter.paint(canvas, file, motion.x(t) * width, y, width, height, columns,
                        row.first, row.last, !motion.leaving && file.key == active, opacity)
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
                    is Program -> file.title
                    is Item -> if (file.status != null) stringResource(folderStatus(file))
                        else remember(cell.key, file.title, close) {
                            val raw = file.title
                            val filename = file.entry.id.substringAfterLast('/')
                            if (file.close) close else if (filename.startsWith("$raw.")) filename else raw
                        }
                }
                Box(
                    Modifier.fillMaxWidth(1f / cell.row.columns)
                        .height(with(density) { cell.height.toDp() })
                        .graphicsLayer {
                            translationX = motion.x(frame.fraction) * size.width
                            translationY = motion.y(frame.fraction)
                        }
                        .semantics {
                            contentDescription = name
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
            key(motion.cell.key) {
                val hidden = motion.leaving || card >= 0 &&
                    (motion.cell.column < 0 || motion.cell.column >= row.columns)
                val width = if (card >= 0) 1f / row.columns else 1f
                val showing by remember(frame, motion) {
                    derivedStateOf { !motion.leaving || frame.fraction < 1f }
                }
                if (showing) Box(
                    Modifier.fillMaxWidth(width).graphicsLayer {
                        val t = frame.fraction
                        translationX = motion.x(t) * size.width
                        translationY = motion.y(t)
                        alpha = motion.alpha(t)
                    }.then(if (hidden) Modifier.clearAndSetSemantics { } else Modifier),
                ) {
                    if (row is SectionRow.Favorites && card >= 0) {
                        FavoriteCard(row, card, selection.value == motion.cell.key, onPick,
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp))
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
                        DashboardRow(row, highlight(row, selection), access, onPick, indicator)
                    }
                }
            }
        }
    }
}
