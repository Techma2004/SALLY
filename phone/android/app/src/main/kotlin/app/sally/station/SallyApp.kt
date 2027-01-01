package app.sally.station

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import app.sally.core.Phone
import app.sally.core.Updates
import app.sally.core.VoicePack
import app.sally.core.text
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** On the notification about a new version: the page that it opens. */
const val PAGE = "page"

/** Keeps the jobs moving, with or without a screen, and tells you about them. */
class SallyApp : Application() {
    lateinit var phone: Phone
        private set

    lateinit var updates: Updates
        private set

    /** The downloaded voice. */
    val voice by lazy { filesDir.resolve("voice") }

    /** Copies of the files that jobs made. */
    val media by lazy { filesDir.resolve("media") }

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
        notices.deleteNotificationChannel("update")
        notices.createNotificationChannels(
            listOf(
                NotificationChannel(WORK, "Jobs under way", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(UPDATE, "New versions of Sally", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(NEWS, "Jobs that need you or ended", NotificationManager.IMPORTANCE_HIGH),
            ),
        )
        updates = Updates(
            BuildConfig.UPDATES, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME,
            cacheDir.resolve("update"), AndroidInstaller(this), filesDir.resolve("updates.json"),
        )
        phone = Phone(
            PhoneDb(this), KeyVault(this), BuildConfig.VERSION_NAME, updates, changed = ::changed, build = BuildConfig.BUILD,
            autoChanged = { UpdateJob.plan(this, updates) }, media = media,
            // The voice engine is packed for 64-bit phones only.
            voices = if (Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") VoicePack(voice) else null,
        )
        UpdateJob.plan(this, updates)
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

    /** A newer Sally is out. With Sally open, Settings shows it instead. Only you can install it. */
    fun tellUpdate(version: String) {
        if (screen?.visible == true) return
        val ready = updates.now().optString("state") == "ready"
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).putExtra(PAGE, "updates"), PendingIntent.FLAG_IMMUTABLE,
        )
        notices.notify(
            1,
            notice(UPDATE, "Sally $version is ${if (ready) "ready to install" else "out"}", "Tap to see what's new")
                .setContentIntent(open).setAutoCancel(true).build(),
        )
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
        private const val UPDATE = "versions"
    }
}
