package app.sally.station

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlin.concurrent.thread

/** Once a day on Wi-Fi, when you switched it on: looks for a newer Sally and downloads it. */
class UpdateJob : JobService() {
    override fun onStartJob(job: JobParameters): Boolean {
        val app = application as SallyApp
        thread(name = "update by itself") {
            runCatching { app.updates.byItself()?.let(app::tellUpdate) }
            jobFinished(job, false)
        }
        return true
    }

    /** Wi-Fi went away. Tomorrow is soon enough. */
    override fun onStopJob(job: JobParameters) = false

    companion object {
        private const val ID = 2
        private const val DAY = 24 * 60 * 60 * 1000L

        fun plan(context: Context, on: Boolean) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (!on) return jobs.cancel(ID)
            if (jobs.getPendingJob(ID) != null) return
            val wifi = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            jobs.schedule(
                JobInfo.Builder(ID, ComponentName(context, UpdateJob::class.java))
                    .setRequiredNetwork(wifi).setRequiresBatteryNotLow(true).setPeriodic(DAY).build(),
            )
        }
    }
}
