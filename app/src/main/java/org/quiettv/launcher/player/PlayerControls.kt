package org.quiettv.launcher.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(Color.White.copy(alpha = 0.8f))
                drawCircle(ink, 32.dp.toPx())
                drawCircle(Color(0xFFF9FCFF), 28.dp.toPx())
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
internal fun TrackShortcut(input: PlaybackInput, modifier: Modifier) {
    Row(
        modifier.background(Color(0xB20C1B2B), RoundedCornerShape(14.dp))
            .clickable(onClick = input::openTracks).padding(horizontal = 13.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.KeyboardArrowUp, null, Modifier.size(25.dp), tint = Color.White)
        Text(stringResource(R.string.player_tracks), color = Color.White, fontSize = 17.sp)
    }
}

@Composable
internal fun TrackMenu(choices: List<TrackChoice>, selected: Int, onChoice: (Int) -> Unit) {
    val list = rememberLazyListState()
    val current = selected.coerceIn(choices.indices)
    LaunchedEffect(current) {
        if (list.layoutInfo.visibleItemsInfo.none { it.index == current }) list.scrollToItem(current)
    }
    Box(Modifier.fillMaxSize().background(Color(0x88000000)), contentAlignment = Alignment.Center) {
        LazyColumn(
            state = list,
            modifier = Modifier.width(530.dp).heightIn(max = 425.dp)
                .background(Color(0xFF112234), RoundedCornerShape(24.dp)).padding(18.dp),
        ) {
            items(choices.size) { i ->
                val choice = choices[i]
                val title = stringResource(
                    if (choice.type == C.TRACK_TYPE_AUDIO) R.string.player_sound else R.string.player_subtitles
                )
                val selectedColor = Color(0xFF122333)
                val color = if (current == i) selectedColor else Color.White
                Row(
                    Modifier.fillMaxWidth().background(
                        if (current == i) Color.White else Color.Transparent, RoundedCornerShape(12.dp)
                    ).clickable { onChoice(i) }.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val name = choice.name.ifBlank { stringResource(R.string.player_off) }
                    Text(
                        "$title · $name", Modifier.weight(1f), color,
                        fontSize = 21.sp, lineHeight = 24.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                    if (choice.active) Icon(Icons.Default.Check, null, tint = color)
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
        Text(stringResource(R.string.player_retry), color = Color(0xFFB2E3FF), fontSize = 19.sp)
    }
}
