package app.sally.station

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder

/**
 * Tells Android that something is under way, like a job, an answer or a
 * download, so it leaves Sally running while another app is open or the screen
 * is off. The work itself is in SallyApp.
 */
class JobService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as SallyApp
        // A button on the notification.
        if (intent?.action == PAUSE_VOICE || intent?.action == HUSH) {
            if (intent.action == PAUSE_VOICE) app.pauseVoice() else app.screen?.stopReading()
            if (running == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        startForeground(1, app.workNotice(), type)
        running = this
        asked = false
        // The work may have ended while the service was starting.
        if (!app.busy) finish()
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
        const val PAUSE_VOICE = "app.sally.station.PAUSE_VOICE"
        const val HUSH = "app.sally.station.HUSH"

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
