package org.quiettv.launcher.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.quiettv.launcher.R

private val Lilac = Color(0xFFD8C3FF)

@Composable
internal fun AudioViewer(session: Playback, input: PlaybackInput) {
    val accent = playerAccent(Lilac)
    Box(Modifier.fillMaxSize().background(Color(0xFF0A1423))) {
        Canvas(Modifier.fillMaxSize()) {
            val axis = Offset(size.width * 0.254f, size.height * 0.49f)
            drawRect(Brush.radialGradient(listOf(Color(0xFF49437A), Color.Transparent), Offset.Zero, size.width * 0.8f))
            drawRect(
                Brush.radialGradient(
                    listOf(Color(0xFF344D70), Color.Transparent),
                    Offset(size.width * 0.25f, size.height), size.width * 0.56f,
                )
            )
            repeat(13) {
                drawCircle(Color(0x0CFFFFFF), (175 + 13 * it).dp.toPx(), axis, style = Stroke(1.dp.toPx()))
            }
            drawCircle(
                Brush.radialGradient(
                    listOf(Color(0x9900091A), Color(0xBB00091A), Color.Transparent),
                    axis, 204.dp.toPx(),
                ),
                204.dp.toPx(), axis,
            )
        }
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(.508f),
                contentAlignment = Alignment.Center,
            ) { Record() }
            Column(Modifier.weight(1f).padding(end = 90.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.player_music), fontWeight = FontWeight.SemiBold, color = accent, fontSize = 18.sp)
                    Text(
                        "   •   " + stringResource(R.string.player_track, session.index + 1, session.count),
                        color = Color(0xFFDDE0EC), fontSize = 18.sp,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    session.current.title, color = Color.White, fontWeight = FontWeight.SemiBold,
                    fontSize = 35.sp, lineHeight = 42.sp, maxLines = 3, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(27.dp))
                Progress(session, accent)
                Spacer(Modifier.height(5.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(clock(session.position), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                    Text(clock(session.duration), color = Color(0xFFDDE0EC), fontSize = 19.sp)
                }
                Spacer(Modifier.height(24.dp))
                Box(Modifier.align(Alignment.CenterHorizontally)) { Transport(session, input) }
            }
        }
        if (session.showTrackShortcut && input.menuIndex == null) {
            TrackShortcut(session, input, Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = 36.dp))
        }
    }
}

@Composable
private fun Record() {
    Box(Modifier.size(336.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val dark = Color(0xFF0A1124)
            val haze = Color(0xFF384A67)
            val rim = Color(0xFF627DA9)
            val ring = Stroke(1.dp.toPx())
            drawCircle(dark)
            drawCircle(rim, 167.dp.toPx(), style = ring)
            drawCircle(Brush.sweepGradient(listOf(dark, haze, dark, dark, dark, haze, dark, dark, dark)), 163.dp.toPx())
            repeat(47) { drawCircle(Color(0x506985A9), (68 + it * 2).dp.toPx(), style = ring) }
            drawCircle(dark, 66.dp.toPx())
            drawCircle(Brush.linearGradient(listOf(Color(0xFFFFE6FE), Lilac, Color(0xFF7771D4))), 60.dp.toPx())
            drawCircle(Color(0x40363476), 54.dp.toPx(), style = ring)
        }
        Icon(Icons.Default.MusicNote, null, Modifier.size(82.dp), tint = Color(0xFF181F3A))
    }
}
