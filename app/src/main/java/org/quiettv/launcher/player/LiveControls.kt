package org.quiettv.launcher.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.quiettv.launcher.R
import org.quiettv.launcher.iptv.StreamIssue

/** Live streams have a channel selector instead of a file position and transport bar. */
@Composable
internal fun LiveControls(session: Playback, input: PlaybackInput, modifier: Modifier) {
    Column(
        modifier.fillMaxWidth().background(
            Brush.verticalGradient(listOf(Color.Transparent, Color(0xDB061220), Color(0xFC030C16)))
        ).padding(start = 52.dp, end = 52.dp, top = 60.dp, bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            val label = when {
                session.loading -> R.string.iptv_connecting
                !session.playing -> R.string.player_pause
                else -> R.string.iptv_live
            }
            Text(
                stringResource(label),
                Modifier.background(Color(0xFF933543), RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 5.dp),
                color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
            )
            Spacer(Modifier.width(20.dp))
            Text(session.current.title, Modifier.weight(1f), color = Color.White,
                fontSize = 28.sp, fontWeight = FontWeight.SemiBold, maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (session.count > 1) {
                Spacer(Modifier.width(18.dp))
                Text("${session.index + 1} / ${session.count}", color = Color.White, fontSize = 19.sp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (session.count > 1) {
                ChangeChannel(-1, session, input)
                Spacer(Modifier.width(16.dp))
                ChangeChannel(1, session, input)
                Spacer(Modifier.width(16.dp))
            }
            when {
                !session.playing -> LiveButton(R.string.iptv_resume) { input.touch(); session.toggle() }
                session.showTrackShortcut -> LiveButton(R.string.iptv_tracks) { input.openTracks() }
                else -> LiveButton(R.string.iptv_back) { input.back() }
            }
        }
    }
}

@Composable
private fun ChangeChannel(delta: Int, session: Playback, input: PlaybackInput) {
    LiveButton(if (delta > 0) R.string.iptv_next else R.string.iptv_previous) {
        input.touch()
        session.skip(delta)
    }
}

@Composable
private fun LiveButton(label: Int, action: () -> Unit) {
    Text(
        stringResource(label), Modifier.background(Color(0xFF263F5B), RoundedCornerShape(10.dp))
            .clickable(onClick = action).padding(horizontal = 15.dp, vertical = 10.dp),
        color = Color.White, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
    )
}

@Composable
internal fun LiveFailure(session: Playback, input: PlaybackInput) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Text(session.current.title, color = Color.White, fontSize = 27.sp,
            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val reason = when (session.streamIssue) {
            StreamIssue.TLS -> R.string.action_tls_failure
            StreamIssue.CONNECT -> R.string.action_network_failure
            StreamIssue.HTTP -> R.string.action_http_failure
            StreamIssue.TIMEOUT -> R.string.action_timeout_failure
            null -> R.string.iptv_failed
        }
        Text(stringResource(reason), color = Color.White, fontSize = 21.sp)
        LiveButton(R.string.iptv_retry) { input.touch(); session.toggle() }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (session.count > 1) {
                ChangeChannel(-1, session, input)
                ChangeChannel(1, session, input)
            }
            LiveButton(R.string.iptv_back) { input.back() }
        }
    }
}
