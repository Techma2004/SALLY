package app.sally.station

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import app.sally.core.Phone
import app.sally.core.Updates
import app.sally.core.text
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** Keeps the jobs moving, with or without a screen, and tells you about them. */
class SallyApp : Application() {
    lateinit var phone: Phone
        private set

    lateinit var updates: Updates
        private set

    /** The open screen, if there is one. */
    @Volatile var screen: MainActivity? = null

    /** True while a job is being followed. */
    @Volatile var working = false
        private set

    private val loop = Executors.newSingleThreadScheduledExecutor()
    private var next: ScheduledFuture<*>? = null
    private val notices by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate() {
        super.onCreate()
        notices.createNotificationChannels(
            listOf(
                NotificationChannel(WORK, "Jobs under way", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(NEWS, "Jobs that need you or ended", NotificationManager.IMPORTANCE_HIGH),
            ),
        )
        updates = Updates(
            BuildConfig.UPDATES, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME,
            cacheDir.resolve("update"), AndroidInstaller(this),
        )
        phone = Phone(PhoneDb(this), KeyVault(this), BuildConfig.VERSION_NAME, updates, changed = ::changed)
        wake()
    }

    /** Something may have changed, so look now instead of at the next turn. */
    fun wake() {
        loop.execute(::turn)
    }

    private fun turn() {
        next?.cancel(false)
        // One bad turn must not end the loop. Its text stays out of the log.
        val wait = runCatching { phone.round() }.getOrDefault(5_000L)
        screen?.showTasks()

        working = wait != null
        if (wait == null) {
            JobService.running?.finish()
        } else {
            JobService.start(this)
            screen?.askForNotices()
            next = loop.schedule(::turn, maxOf(wait, 200L), TimeUnit.MILLISECONDS)
        }
    }

    private fun changed(job: JSONObject, before: String?) {
        screen?.showTasks()
        val state = job.getString("state")
        if (state == before || screen?.visible == true) {
            if (state != "asking") notices.cancel(job.getString("id"), 0)
            return
        }
        val title = when (state) {
            "asking" -> "Sally needs you"
            "done" -> "Done"
            "failed" -> "A job didn't finish"
            else -> return
        }
        notices.notify(job.getString("id"), 0, notice(NEWS, title, job.text("goal").orEmpty()).setAutoCancel(true).build())
    }

    fun clearNews() {
        notices.activeNotifications.filter { it.tag != null }.forEach { notices.cancel(it.tag, it.id) }
    }

    fun workNotice(): Notification = notice(WORK, "Sally is following your jobs", "Tap to see them").setOngoing(true).build()

    private fun notice(channel: String, title: String, text: String) = Notification.Builder(this, channel)
        .setSmallIcon(R.drawable.notice)
        .setColor(getColor(R.color.icon_bg))
        .setContentTitle(title)
        .setContentText(text)
        .setContentIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE),
        )

    companion object {
        private const val WORK = "work"
        private const val NEWS = "news"
    }
}
