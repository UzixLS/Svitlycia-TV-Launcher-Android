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
    val columns = geometry.columns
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
                val width = size.width.toFloat() / columns
                val t = shown.fraction
                val key = shown.files.lastOrNull {
                    val dx = point.x - it.x(t) * width
                    val dy = point.y - it.y(t)
                    !it.leaving && dx >= 0f && dx < width && dy >= 0f && dy < it.cell.height
                }?.cell?.key
                if (key != null) onPick(key)
            }
        }) {
            val active = selection.value
            val t = frame.fraction
            val width = size.width / columns
            drawIntoCanvas { output ->
                val canvas = output.nativeCanvas
                for (motion in frame.files) {
                    val cell = motion.cell
                    val file = cell.file ?: continue
                    val y = motion.y(t)
                    val height = cell.height.toFloat()
                    val opacity = motion.alpha(t)
                    if (opacity <= 0f || y >= size.height || y + height <= 0f) continue
                    val row = cell.row as SectionRow.Files
                    painter.paint(canvas, file, motion.x(t) * width, y, width, height, columns,
                        row.first, row.last, !motion.leaving && file.key == active, opacity)
                }
            }
        }

        // Retain full accessible names and actions separately from the truncated drawing.
        val close = stringResource(R.string.close_folder)
        if (spoken) for (motion in frame.files) {
            val cell = motion.cell
            if (motion.leaving || cell.y >= frame.viewport || cell.y + cell.height <= 0) continue
            val file = cell.file ?: continue
            key(cell.key) {
                val name = remember(cell.key, file.entry.title, close) {
                    val raw = file.entry.title
                    val filename = file.entry.id.substringAfterLast('/')
                    if (file.close) close else if (filename.startsWith("$raw.")) filename else raw
                }
                Box(
                    Modifier.fillMaxWidth(1f / columns)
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
            key(motion.cell.key) {
                Box(
                    Modifier.fillMaxWidth().graphicsLayer {
                        val t = frame.fraction
                        translationY = motion.y(t)
                        alpha = motion.alpha(t)
                    }.then(if (motion.leaving) Modifier.clearAndSetSemantics { } else Modifier),
                ) {
                    val showing by remember(frame, motion) {
                        derivedStateOf { !motion.leaving || frame.fraction < 1f }
                    }
                    if (showing) {
                        DashboardRow(row, highlight(row, selection), access, onPick)
                    }
                }
            }
        }
    }
}
