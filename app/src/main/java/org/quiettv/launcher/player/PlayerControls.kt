package org.quiettv.launcher.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.C
import org.quiettv.launcher.R
import org.quiettv.launcher.data.Kind

/** The player always draws on dark controls. Leave each original control color intact by default. */
internal val LocalPlayerAccent = staticCompositionLocalOf { Color.Unspecified }

@Composable
internal fun playerAccent(original: Color): Color {
    val accent = LocalPlayerAccent.current
    return if (accent == Color.Unspecified) original else accent
}

@Composable
internal fun Progress(session: Playback, accent: Color) {
    Canvas(Modifier.fillMaxWidth().height(16.dp)) {
        val percent = if (session.duration <= 0) 0f
        else (session.position.toFloat() / session.duration).coerceIn(0f, 1f)
        val start = Offset(0f, center.y)
        val end = Offset(size.width, center.y)
        val at = Offset(size.width * percent, center.y)
        drawLine(Color.White.copy(alpha = 0.35f), start, end, 5.dp.toPx(), StrokeCap.Round)
        drawLine(accent, start, at, 5.dp.toPx(), StrokeCap.Round)
        drawCircle(accent, 6.dp.toPx(), at)
    }
}

@Composable
private fun TransportButton(
    icon: ImageVector,
    label: Int,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val ink = Color(0xFF102333)
    val color = if (primary) ink else if (enabled) Color.White else Color.White.copy(alpha = 0.38f)
    Box(
        Modifier.size(66.dp).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (primary) {
            val surface = playerAccent(Color(0xFFF9FCFF))
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(Color.White.copy(alpha = 0.8f))
                drawCircle(ink, 32.dp.toPx())
                drawCircle(surface, 28.dp.toPx())
            }
        }
        Icon(icon, stringResource(label), Modifier.size(if (primary) 36.dp else 40.dp), tint = color)
    }
}

@Composable
internal fun Transport(session: Playback, input: PlaybackInput) {
    val video = session.current.kind == Kind.VIDEO
    Row(horizontalArrangement = Arrangement.spacedBy(17.dp), verticalAlignment = Alignment.CenterVertically) {
        TransportButton(
            if (video) Icons.Default.Replay10 else Icons.Default.SkipPrevious,
            if (video) R.string.player_rewind else R.string.player_previous,
            enabled = video || session.index > 0,
        ) {
            input.touch()
            if (video) session.seek(-10_000) else session.skip(-1)
        }
        TransportButton(
            if (session.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
            if (session.playing) R.string.player_pause else R.string.player_play,
            primary = true,
        ) {
            input.touch()
            session.toggle()
        }
        TransportButton(
            if (video) Icons.Default.Forward10 else Icons.Default.SkipNext,
            if (video) R.string.player_forward else R.string.player_next,
            enabled = video || session.index < session.count - 1,
        ) {
            input.touch()
            if (video) session.seek(10_000) else session.skip(1)
        }
    }
}

@Composable
internal fun TrackShortcut(session: Playback, input: PlaybackInput, modifier: Modifier) {
    val audio = session.choices.any { it.type == C.TRACK_TYPE_AUDIO }
    val text = session.choices.any { it.type == C.TRACK_TYPE_TEXT }
    val title = when {
        audio && text -> R.string.player_tracks
        audio -> R.string.player_sound
        else -> R.string.player_subtitles
    }
    Row(
        modifier.background(Color(0xB20C1B2B), RoundedCornerShape(14.dp))
            .clickable { input.openTracks() }.padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.KeyboardArrowUp, null, Modifier.size(25.dp), tint = playerAccent(Color.White))
        Text(stringResource(title), color = Color.White, fontSize = 17.sp)
    }
}

@Composable
internal fun SoundConfirmed(choice: TrackChoice, modifier: Modifier) {
    Row(
        modifier.padding(start = 36.dp, top = 24.dp).widthIn(max = 490.dp)
            .background(Color(0xE20C1B2B), RoundedCornerShape(14.dp))
            .padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(Icons.Default.Check, null, Modifier.size(25.dp), tint = playerAccent(Color(0xFF91F1D1)))
        Text(
            stringResource(R.string.player_sound) + " " + choice.name, color = Color.White,
            fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

/** Fits four rows with two title lines and a detail line at the largest player font. */
internal object TrackMenuLayout {
    const val heightDp = 448
    const val insetDp = 16
    const val rowPaddingDp = 9
    const val titleLines = 2
    const val titleLineSp = 24
    const val detailsLineSp = 20
}

@Composable
internal fun TrackMenu(choices: List<TrackChoice>, selected: Int, onChoice: (Int) -> Unit) {
    val current = selected.coerceIn(choices.indices)
    val highlight = playerAccent(Color.White)
    val list = rememberLazyListState(initialFirstVisibleItemIndex = current)
    LaunchedEffect(current, choices.size) {
        val viewport = list.layoutInfo
        val row = viewport.visibleItemsInfo.firstOrNull { it.index == current }
        when {
            row == null -> list.scrollToItem(current)
            row.offset < viewport.viewportStartOffset -> list.scrollToItem(current)
            row.offset + row.size > viewport.viewportEndOffset ->
                list.scrollBy((row.offset + row.size - viewport.viewportEndOffset).toFloat())
        }
    }
    Box(Modifier.fillMaxSize().background(Color(0x88000000)), contentAlignment = Alignment.Center) {
        LazyColumn(
            state = list,
            modifier = Modifier.width(610.dp).heightIn(max = TrackMenuLayout.heightDp.dp)
                .background(Color(0xFF112234), RoundedCornerShape(24.dp)).padding(TrackMenuLayout.insetDp.dp),
        ) {
            items(choices.size) { i ->
                val choice = choices[i]
                val title = stringResource(
                    if (choice.type == C.TRACK_TYPE_AUDIO) R.string.player_sound else R.string.player_subtitles
                )
                val color = when {
                    current == i -> Color(0xFF122333)
                    !choice.selectable -> Color(0xFFB4C0CC)
                    else -> Color.White
                }
                Row(
                    Modifier.fillMaxWidth().background(
                        if (current == i) highlight else Color.Transparent, RoundedCornerShape(12.dp)
                    ).clickable(enabled = choice.selectable) { onChoice(i) }
                        .padding(horizontal = 14.dp, vertical = TrackMenuLayout.rowPaddingDp.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val name = choice.name.ifBlank { "· " + stringResource(R.string.player_off) }
                    val details = listOf(
                        when (choice.support) {
                            TrackSupport.NORMAL -> ""
                            TrackSupport.LIMITED -> stringResource(R.string.player_limited)
                            TrackSupport.UNAVAILABLE -> stringResource(R.string.player_unsupported)
                        },
                        if (choice.source > 0) stringResource(R.string.player_external) else "",
                        choice.details,
                    ).filter(String::isNotBlank).joinToString(" · ")
                    Column(Modifier.weight(1f)) {
                        Text(
                            "$title $name", color = color, fontSize = 21.sp, lineHeight = TrackMenuLayout.titleLineSp.sp,
                            maxLines = TrackMenuLayout.titleLines, overflow = TextOverflow.Ellipsis,
                        )
                        if (details.isNotEmpty()) {
                            Text(
                                details, color = color.copy(alpha = 0.85f), fontSize = 16.sp,
                                lineHeight = TrackMenuLayout.detailsLineSp.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    if (choice.active) {
                        val check = if (current == i || !choice.selectable) color else highlight
                        Icon(Icons.Default.Check, null, Modifier.size(27.dp), tint = check)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PlaybackError(title: String) {
    Column(
        Modifier.fillMaxSize().padding(50.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(title, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 27.sp,
            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(20.dp))
        Text(stringResource(R.string.player_error), color = Color.White, fontSize = 22.sp)
        Spacer(Modifier.height(8.dp))
        Text(stringResource(R.string.player_retry), color = playerAccent(Color(0xFFB2E3FF)), fontSize = 19.sp)
    }
}
