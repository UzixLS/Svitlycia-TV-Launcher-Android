package org.quiettv.launcher.iptv

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

private const val PLAYLIST_JOB = 0x515456
private const val COALESCE_MS = 1_000L

// All scheduler and service callbacks are confined to the application's main thread.
private var running = false
private var scheduledFor: Long? = null

internal object PlaylistJobs {
    private var instance: IptvService? = null

    fun service(context: Context): IptvService {
        check(Looper.myLooper() == Looper.getMainLooper())
        val app = context.applicationContext
        return instance ?: IptvService(
            app,
            CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
            { delay -> plan(app, delay) },
        ).also { instance = it }
    }

    fun plan(context: Context, delayMs: Long?) {
        check(Looper.myLooper() == Looper.getMainLooper())
        // Resubmitting the same id would interrupt the running job. IptvService
        // recalculates the next delay immediately after its finish callback.
        if (running) return
        val app = context.applicationContext
        try {
            val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
            if (delayMs == null) {
                if (scheduler.getPendingJob(PLAYLIST_JOB) != null) scheduler.cancel(PLAYLIST_JOB)
                scheduledFor = null
                return
            }
            val now = SystemClock.elapsedRealtime()
            val wait = delayMs.coerceIn(0L, Long.MAX_VALUE - now)
            val target = now + wait
            val previous = scheduledFor
            // Repeated foreground checks must not postpone an already due job.
            if (previous != null && (previous <= now && wait == 0L ||
                    wait > 0L && kotlin.math.abs(previous - target) < COALESCE_MS) &&
                scheduler.getPendingJob(PLAYLIST_JOB) != null) return

            val info = JobInfo.Builder(PLAYLIST_JOB, ComponentName(app, PlaylistJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .apply { if (wait > 0L) setMinimumLatency(wait) }
                .build()
            scheduledFor = if (scheduler.schedule(info) == JobScheduler.RESULT_SUCCESS) target else null
        } catch (_: RuntimeException) {
            // Foreground checks remain available if a device refuses background scheduling.
            scheduledFor = null
        }
    }
}

class PlaylistJobService : JobService() {
    private var active: JobParameters? = null
    private var owner: IptvService? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (params.jobId != PLAYLIST_JOB || running) return false
        scheduledFor = null
        running = true
        active = params
        // Even a synchronous "nothing due" completion must follow onStartJob's return.
        Handler(Looper.getMainLooper()).post {
            if (active !== params) return@post
            val service = PlaylistJobs.service(this)
            owner = service
            service.beginJob {
                if (active === params) {
                    active = null
                    owner = null
                    jobFinished(params, false)
                    running = false
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        // Stop parameters may be a separate parcel. Invalidate the completion
        // before notifying the service so a late callback cannot finish a retry.
        if (active?.jobId != params.jobId) return false
        active = null
        owner?.endJob()
        owner = null
        running = false
        return true
    }
}
