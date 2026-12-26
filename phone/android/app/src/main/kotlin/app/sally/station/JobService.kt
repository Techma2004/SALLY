package app.sally.station

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Tells Android that a job is being followed, so it leaves Sally running while
 * another app is open. The work itself is in SallyApp.
 */
class JobService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as SallyApp
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        startForeground(1, app.workNotice(), type)
        running = this
        asked = false
        // The last job may have ended while the service was starting.
        if (!app.working) finish()
        // After a kill, Android starts it again and the app looks up its jobs.
        return START_STICKY
    }

    fun finish() {
        running = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        running = null
        super.onDestroy()
    }

    companion object {
        @Volatile var running: JobService? = null
        @Volatile private var asked = false

        fun start(context: Context) {
            if (running != null || asked) return
            // Android may refuse while no screen is open. Then Sally goes on
            // for as long as Android lets her, and looks again when you return.
            asked = runCatching { context.startForegroundService(Intent(context, JobService::class.java)) }.isSuccess
        }
    }
}
