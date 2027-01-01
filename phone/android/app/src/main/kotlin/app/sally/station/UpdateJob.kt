package app.sally.station

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.sally.core.Updates
import kotlin.concurrent.thread

/** Once a day: looks for a newer Sally, tells you, and with auto-update on downloads it on Wi-Fi. */
class UpdateJob : JobService() {
    override fun onStartJob(job: JobParameters): Boolean {
        val app = application as SallyApp
        thread(name = "update by itself") {
            runCatching { app.updates.look()?.let(app::tellUpdate) }
            jobFinished(job, false)
        }
        return true
    }

    /** The network went away. Tomorrow is soon enough. */
    override fun onStopJob(job: JobParameters) = false

    companion object {
        private const val DOWNLOAD = 2
        private const val LOOK = 3
        private const val DAY = 24 * 60 * 60 * 1000L

        fun plan(context: Context, updates: Updates) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            // Downloading waits for Wi-Fi. Only looking is tiny, so any connection will do.
            val wanted = if (updates.auto) DOWNLOAD else if (updates.tell) LOOK else null
            for (other in listOf(DOWNLOAD, LOOK)) if (other != wanted) jobs.cancel(other)
            if (wanted == null || jobs.getPendingJob(wanted) != null) return

            val job = JobInfo.Builder(wanted, ComponentName(context, UpdateJob::class.java)).setPeriodic(DAY)
            if (wanted == DOWNLOAD) {
                val wifi = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .build()
                job.setRequiredNetwork(wifi).setRequiresBatteryNotLow(true)
            } else {
                job.setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            }
            jobs.schedule(job.build())
        }
    }
}
