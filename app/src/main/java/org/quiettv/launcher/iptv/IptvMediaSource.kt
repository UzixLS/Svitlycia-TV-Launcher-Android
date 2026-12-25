package org.quiettv.launcher.iptv

import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.CompositeMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.Allocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor

/**
 * Select HLS or a progressive stream from the first GET, not a filename or Content-Type guess.
 * Both children consume that same open response. No user URL is exposed as a MediaItem.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class IptvMediaSource(private val channel: IptvChannel) : CompositeMediaSource<Int>() {
    private val item = MediaItem.fromUri(IptvSession.ROOT)
    private var child: MediaSource? = null
    private var session: IptvSession? = null
    private var error: IptvException? = null

    override fun getMediaItem() = item

    override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
        super.prepareSourceInternal(mediaTransferListener)
        val current = IptvSession(channel)
        session = current
        val handler = Handler(requireNotNull(Looper.myLooper()))
        val timeout = Runnable {
            if (session === current && child == null) {
                error = IptvException(IptvError.NETWORK, StreamIssue.TIMEOUT)
                current.close()
            }
        }
        handler.postDelayed(timeout, 12_000)
        workers.execute {
            var problem: IptvException? = null
            val hls = try { current.begin() } catch (e: Exception) {
                problem = safeStreamFailure(e)
                null
            }
            handler.removeCallbacks(timeout)
            val posted = handler.post {
                if (session !== current || error != null) return@post
                try {
                    if (hls == null) throw (problem ?: IptvException(IptvError.NETWORK))
                    val ready = if (hls) {
                        val factory = HlsDataSourceFactory { kind -> IptvDataSource(current, kind) }
                        HlsMediaSource.Factory(factory).createMediaSource(item)
                    } else {
                        ProgressiveMediaSource.Factory { IptvDataSource(current, null) }.createMediaSource(item)
                    }
                    child = ready
                    prepareChildSource(0, ready)
                } catch (e: Exception) {
                    current.close()
                    error = safeStreamFailure(e)
                }
            }
            if (!posted) current.close()
        }
    }

    override fun maybeThrowSourceInfoRefreshError() {
        error?.let { throw it }
        super.maybeThrowSourceInfoRefreshError()
    }

    override fun onChildSourceInfoRefreshed(id: Int, mediaSource: MediaSource, newTimeline: Timeline) {
        if (mediaSource === child) refreshSourceInfo(newTimeline)
    }

    override fun createPeriod(id: MediaPeriodId, allocator: Allocator, startPositionUs: Long): MediaPeriod =
        requireNotNull(child).createPeriod(id, allocator, startPositionUs)

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        child?.releasePeriod(mediaPeriod)
    }

    override fun releaseSourceInternal() {
        session?.close()
        session = null
        child = null
        error = null
        super.releaseSourceInternal()
    }

    private companion object {
        val workers = Dispatchers.IO.limitedParallelism(2).asExecutor()
    }
}
