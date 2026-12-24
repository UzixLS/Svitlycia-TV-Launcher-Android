package org.quiettv.launcher.home

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.sp
import org.quiettv.launcher.R

/** Keep both the series name and its episode suffix visible without moving the label on focus. */
@Composable
internal fun MediaTitle(
    item: Item,
    size: Int,
    color: Color,
    modifier: Modifier = Modifier,
    tile: Boolean = false,
) {
    if (item.close) {
        Label(stringResource(R.string.close_folder), size, modifier, color, strong = true, lines = if (tile) 2 else 1)
        return
    }
    val raw = item.entry.title
    val title = raw.replace('\n', ' ').replace('\r', ' ')
    val filename = item.entry.id.substringAfterLast('/')
    val fullName = if (filename.startsWith("$raw.")) filename else raw
    val accessible = modifier.clearAndSetSemantics { contentDescription = fullName }
    val centered = tile && palette.light
    val style = LocalTextStyle.current.copy(
        fontSize = size.sp,
        fontWeight = FontWeight.SemiBold,
        lineHeight = (size * 1.16f).sp,
        textAlign = if (centered) TextAlign.Center else TextAlign.Start,
    )
    if (!tile) {
        Text(title, accessible, color = color, style = style, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        return
    }

    // Android supports middle/start ellipses only on single lines. Measure natural wrapping
    // once per title and width. Only split overflowing titles, at a real text-layout boundary.
    val measurer = rememberTextMeasurer(cacheSize = 0)
    BoxWithConstraints(accessible) {
        val width = constraints.maxWidth
        val split = remember(title, width, style, measurer) {
            val result = measurer.measure(
                text = title, style = style, maxLines = 2,
                constraints = Constraints(maxWidth = width),
            )
            if (result.hasVisualOverflow) result.getLineEnd(0, visibleEnd = true) else 0
        }
        if (split <= 0 || split >= title.length) {
            Text(title, color = color, style = style, maxLines = 2)
        } else {
            Column(horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
                Text(title.take(split), color = color, style = style, maxLines = 1)
                Text(
                    title.drop(split).trimStart(), color = color, style = style,
                    maxLines = 1, overflow = TextOverflow.StartEllipsis,
                )
            }
        }
    }
}
