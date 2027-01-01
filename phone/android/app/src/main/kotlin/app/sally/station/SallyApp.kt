package app.sally.station

import android.app.AlarmManager
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.os.PowerManager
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

/** Why Android should leave Sally running while another app is open, the most worth telling first. */
enum class Work { VOICE, UPDATE, READING, ANSWER, JOBS }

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

    /** Photos that you sent, made small. */
    val photos by lazy { filesDir.resolve("attach") }

    /** The open screen, if there is one. */
    @Volatile var screen: MainActivity? = null

    /** What's under way that must not stop when you leave Sally, and how many of each. */
    private val holds = sortedMapOf<Work, Int>()
    private var shown = ""
    private var pack: VoicePack? = null
    private var voiceWas = "none"
    private var updateWas = "idle"

    /** True while something is under way. */
    val busy: Boolean get() = synchronized(holds) { holds.isNotEmpty() }

    /** Keeps the processor on with the screen off, for work that happens on this phone. */
    private val awake by lazy {
        getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sally:work")
            .apply { setReferenceCounted(false) }
    }

    private val loop = Executors.newSingleThreadScheduledExecutor()
    private var next: ScheduledFuture<*>? = null
    private val notices by lazy { getSystemService(NotificationManager::class.java) }

    override fun onCreate() {
        super.onCreate()
        notices.deleteNotificationChannel("update")
        notices.createNotificationChannels(
            listOf(
                NotificationChannel(WORK, "Working in the background", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(UPDATE, "New versions of Sally", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(NEWS, "Jobs that need you or ended", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(REMIND, "Reminders", NotificationManager.IMPORTANCE_HIGH),
            ),
        )
        updates = Updates(
            BuildConfig.UPDATES, BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME,
            cacheDir.resolve("update"), AndroidInstaller(this), filesDir.resolve("updates.json"),
        )
        // The voice engine is packed for 64-bit phones only.
        pack = if (Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a") VoicePack(voice) else null
        phone = Phone(
            PhoneDb(this), KeyVault(this), BuildConfig.VERSION_NAME, updates, changed = ::changed, build = BuildConfig.BUILD,
            autoChanged = { UpdateJob.plan(this, updates) }, media = media, voices = pack,
            doing = PhoneHands(this), photos = photos,
        )
        phone.reminders.changed = {
            loop.execute(::planReminder)
            if (phone.reminders.next() != null) screen?.askForNotices()
        }
        remind()
        loop.execute { runCatching { phone.tidyPhotos() } }
        updates.watch = ::updateMoved
        pack?.let { voices ->
            voices.watch = { voiceMoved(voices) }
            // Android closed Sally, or you did, in the middle of the download.
            if (voices.unfinished) voices.download()
        }
        UpdateJob.plan(this, updates)
        wake()
    }

    fun hold(work: Work) = synchronized(holds) {
        holds[work] = (holds[work] ?: 0) + 1
        keep()
    }

    fun release(work: Work) = synchronized(holds) {
        val left = (holds[work] ?: 0) - 1
        if (left > 0) holds[work] = left else holds.remove(work)
        keep()
    }

    /** For work there's only one of. */
    fun set(work: Work, on: Boolean) = synchronized(holds) {
        if (on) holds[work] = 1 else holds.remove(work)
        keep()
    }

    /** Gives the screen a moment to take over, say to start reading an answer, before letting go. */
    fun releaseSoon(work: Work) {
        loop.schedule({ release(work) }, 3, TimeUnit.SECONDS)
    }

    /** Starts, changes or ends the service and its notification to match what's under way. */
    private fun keep() {
        if (holds.isEmpty()) {
            if (awake.isHeld) awake.release()
            shown = ""
            JobService.running?.finish()
            return
        }
        // Mika does a job's work herself, so following one needs no lock.
        if (holds.keys.any { it != Work.JOBS }) awake.acquire(LONGEST) else if (awake.isHeld) awake.release()
        if (JobService.running == null) {
            JobService.start(this)
        } else if (told() != shown) {
            notices.notify(1, workNotice())
        }
    }

    private fun voiceMoved(voices: VoicePack) {
        val now = voices.now()
        val state = now.getString("state")
        val changed = synchronized(holds) { (state != voiceWas).also { voiceWas = state } }
        set(Work.VOICE, state == "downloading")
        if (!changed) return
        if (state == "downloading") screen?.askForNotices()
        if (screen?.visible == true) return
        if (state == "ready") news("Sally's new voice is ready", "Open Sally to hear it")
        if (state == "failed") news("The voice download stopped", "Open Sally to go on from where it stopped")
    }

    private fun updateMoved() {
        val now = updates.now()
        val state = now.getString("state")
        val changed = synchronized(holds) { (state != updateWas).also { updateWas = state } }
        set(Work.UPDATE, state == "downloading")
        if (!changed) return
        if (state == "downloading") screen?.askForNotices()
        if (state == "ready") now.optJSONObject("found")?.let { tellUpdate(it.getString("version")) }
        if (state == "failed" && screen?.visible != true) news("The update didn't download", "Open Sally to try again")
    }

    private fun news(title: String, text: String) =
        notices.notify(3, notice(NEWS, title, text).setAutoCancel(true).build())

    /** From the notification: stop the download, and keep what arrived. */
    fun pauseVoice() {
        pack?.pause()
    }

    /** Shows what is due, then sets the alarm for the next one. */
    fun remind(done: () -> Unit = {}) {
        loop.execute {
            runCatching {
                phone.reminders.due().forEach { due ->
                    // A daily one, tapped, starts a chat with its words ready to send.
                    // An action of its own, so it never stands in for another notification's tap.
                    val open = Intent(this, MainActivity::class.java).setAction("$packageName.${if (due.daily) "ASK" else "REMINDER"}")
                    if (due.daily) open.putExtra("words", due.text)
                    val tap = PendingIntent.getActivity(this, due.id.toInt(), open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                    notices.notify(
                        "reminder ${due.id}", 0,
                        notice(REMIND, "Reminder", due.text).setContentIntent(tap).setStyle(Notification.BigTextStyle().bigText(due.text))
                            .setAutoCancel(true).build(),
                    )
                }
                planReminder()
            }
            done()
        }
    }

    /** Android may hold this a few minutes back while the phone sleeps, which costs no battery. */
    private fun planReminder() {
        val alarms = getSystemService(AlarmManager::class.java)
        val wake = PendingIntent.getBroadcast(this, 0, Intent(this, Remind::class.java), PendingIntent.FLAG_IMMUTABLE)
        val next = phone.reminders.next()
        if (next == null) alarms.cancel(wake) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, wake)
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

        set(Work.JOBS, wait != null)
        if (wait != null) {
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
        notices.activeNotifications.filter { it.tag != null && !it.tag.startsWith("reminder ") }.forEach { notices.cancel(it.tag, it.id) }
    }

    /** A newer Sally is out. With Sally open, Settings shows it instead. Only you can install it. */
    fun tellUpdate(version: String) {
        if (screen?.visible == true) return
        val ready = updates.now().optString("state") == "ready"
        val open = PendingIntent.getActivity(
            this, 1, Intent(this, MainActivity::class.java).putExtra(PAGE, "updates"), PendingIntent.FLAG_IMMUTABLE,
        )
        notices.notify(
            2,
            notice(UPDATE, "Sally $version is ${if (ready) "ready to install" else "out"}", "Tap to see what's new")
                .setContentIntent(open).setAutoCancel(true).build(),
        )
    }

    /** How far a download is, in hundredths. */
    private fun far(had: Long, size: Long) = if (size > 0) (had * 100 / size).toInt().coerceIn(0, 100) else 0

    /** What the notification says now, so that it changes only when this does. */
    private fun told(): String = when (val first = holds.keys.firstOrNull()) {
        Work.VOICE -> pack?.now()?.let { "$first ${far(it.getLong("had"), it.getLong("size"))}" }.orEmpty()
        Work.UPDATE -> updates.now().let { now -> "$first ${far(now.getLong("had"), now.optJSONObject("found")?.optLong("size") ?: 0)}" }
        else -> first?.name.orEmpty()
    }

    fun workNotice(): Notification = synchronized(holds) {
        shown = told()
        val far = shown.substringAfter(' ', "0").toIntOrNull() ?: 0
        val made = when (holds.keys.firstOrNull()) {
            Work.VOICE -> notice(WORK, "Downloading Sally's new voice", "$far% of ${(pack?.size ?: 0) / 1_000_000} MB")
                .setProgress(100, far, false).addAction(button("Pause", JobService.PAUSE_VOICE))
            Work.UPDATE -> notice(WORK, "Downloading the new Sally", "$far%").setProgress(100, far, false)
            Work.READING -> notice(WORK, "Sally is reading aloud", "Tap to open her").addAction(button("Stop", JobService.HUSH))
            Work.ANSWER -> notice(WORK, "Sally is writing her answer", "Tap to open her")
            else -> notice(WORK, "Sally is following your jobs", "Tap to see them")
        }
        // A short answer is over before its notification is worth showing. The rest show at once.
        if (Build.VERSION.SDK_INT >= 31 && holds.keys.firstOrNull() != Work.ANSWER) {
            made.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }
        made.setOngoing(true).setOnlyAlertOnce(true).build()
    }

    private fun button(words: String, action: String) = Notification.Action.Builder(
        null as Icon?, words,
        PendingIntent.getService(this, 0, Intent(this, JobService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE),
    ).build()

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
        private const val REMIND = "reminders"

        /** The most the processor is kept on without any sign of progress. */
        private const val LONGEST = 30 * 60 * 1000L
    }
}
