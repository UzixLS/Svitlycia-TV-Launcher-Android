package org.quiettv.launcher.player

import android.os.Build
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun VideoViewer(session: Playback, input: PlaybackInput, show: Boolean) {
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { context ->
                PlayerView(context).apply {
                    // Android 14 can otherwise size the SurfaceView before Compose has settled.
                    if (Build.VERSION.SDK_INT == 34) setEnableComposeSurfaceSyncWorkaround(true)
                    useController = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    isFocusable = false
                    isClickable = false
                }
            },
            modifier = Modifier.fillMaxSize(),
            update = { it.player = session.engine },
            onRelease = { it.player = null },
        )
        Box(Modifier.fillMaxSize().clickable { input.touch() })
        if (!show) return@Box
        if (session.live) {
            LiveControls(session, input, Modifier.align(Alignment.BottomCenter))
            return@Box
        }
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(248.dp)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xCC04111F), Color(0xF5030C16))))
                .padding(start = 58.dp, end = 58.dp, bottom = 38.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Bottom,
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    session.current.title, Modifier.weight(1f), color = Color.White,
                    fontWeight = FontWeight.SemiBold, fontSize = 29.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.width(20.dp))
                Text(clock(session.position), color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("   /   " + clock(session.duration), color = Color(0xFFDCE5ED), fontSize = 19.sp)
            }
            Spacer(Modifier.height(11.dp))
            Progress(session, playerAccent(Color(0xFFB1E7FF)))
            Spacer(Modifier.height(20.dp))
            Transport(session, input)
        }
        if (session.showTrackShortcut && input.menuIndex == null) {
            TrackShortcut(session, input, Modifier.align(Alignment.TopEnd).padding(top = 24.dp, end = 36.dp))
        }
    }
}
