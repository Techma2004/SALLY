package app.sally.station

import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.CalendarContract
import app.sally.core.Doing
import app.sally.core.Problem
import org.json.JSONObject

/**
 * What Sally does on the phone herself, each through Android's own screens.
 * The alarm, timer and calendar parts follow Mika's SystemIntents.kt
 * (Apache-2.0): see phone/licences/mika.txt.
 */
class PhoneHands(private val app: SallyApp) : Doing {
    override fun status(): String {
        val battery = app.getSystemService(BatteryManager::class.java)
        val disk = StatFs(Environment.getDataDirectory().path)
        val links = app.getSystemService(ConnectivityManager::class.java)
        val net = links.getNetworkCapabilities(links.activeNetwork)
        val how = when {
            net == null -> "no internet connection"
            net.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "on Wi-Fi"
            net.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "on mobile data"
            else -> "connected"
        }
        return "Battery: ${battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)}%${if (battery.isCharging) ", charging" else ""}. " +
            "Storage: ${disk.availableBytes / 1_000_000_000} GB free of ${disk.totalBytes / 1_000_000_000} GB. Network: $how."
    }

    override fun act(name: String, details: JSONObject): String {
        if (name == "torch") return torch(details.getBoolean("on"))
        // Android only lets an app you're looking at open another.
        val screen = app.screen?.takeIf { it.visible } ?: throw Problem("Open Sally and tap again. Android doesn't let her open apps from the background.")
        fun start(intent: Intent, said: String): String {
            runCatching { screen.startActivity(intent) }.onFailure { throw Problem("No app on this phone can do that.") }
            return said
        }
        fun words(key: String) = details.optString(key)
        return when (name) {
            "set_alarm" -> start(
                Intent(AlarmClock.ACTION_SET_ALARM).putExtra(AlarmClock.EXTRA_HOUR, details.getInt("hour"))
                    .putExtra(AlarmClock.EXTRA_MINUTES, details.getInt("minute")).putExtra(AlarmClock.EXTRA_MESSAGE, words("label"))
                    .putExtra(AlarmClock.EXTRA_SKIP_UI, true),
                "Asked your clock for an alarm at %02d:%02d.".format(details.getInt("hour"), details.getInt("minute")),
            )
            "set_timer" -> start(
                Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH, details.getInt("seconds"))
                    .putExtra(AlarmClock.EXTRA_MESSAGE, words("label")).putExtra(AlarmClock.EXTRA_SKIP_UI, true),
                "Asked your clock for a timer of ${details.getInt("seconds")} seconds.",
            )
            "add_event" -> start(
                Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, words("title"))
                    .putExtra(CalendarContract.Events.EVENT_LOCATION, words("place"))
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, details.getLong("start_ms"))
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, details.getLong("end_ms")),
                "Opened your calendar with the event filled in. Save it there.",
            )
            "write_message" -> start(
                Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(words("number"), "+")}")).putExtra("sms_body", words("text")),
                "Opened your messages with the text filled in. Press send there.",
            )
            "write_email" -> start(
                Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(words("to"), "@")}"))
                    .putExtra(Intent.EXTRA_SUBJECT, words("subject")).putExtra(Intent.EXTRA_TEXT, words("text")),
                "Opened your mail with the email filled in. Press send there.",
            )
            "call_number" -> start(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(words("number"), "+")}")), "Opened the dialer. Press call there.")
            "show_map" -> start(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${words("query")}")), "Opened the map.")
            "open_app" -> {
                val wanted = words("name").trim()
                val all = app.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                    .map { it.loadLabel(app.packageManager).toString() to it.activityInfo.packageName }
                val found = all.filter { it.first.equals(wanted, ignoreCase = true) }
                    .ifEmpty { all.filter { it.first.contains(wanted, ignoreCase = true) } }.distinctBy { it.second }
                if (found.isEmpty()) throw Problem("There's no app called \"$wanted\" on this phone.")
                if (found.size > 1) throw Problem("Which one: ${found.joinToString { it.first }}?")
                val open = app.packageManager.getLaunchIntentForPackage(found[0].second) ?: throw Problem("That app can't be opened.")
                start(open, "Opened ${found[0].first}.")
            }
            else -> throw Problem("Sally can't do that.")
        }
    }

    private fun torch(on: Boolean): String {
        val cameras = app.getSystemService(CameraManager::class.java)
        runCatching {
            val lamp = cameras.cameraIdList.first { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            cameras.setTorchMode(lamp, on)
        }.onFailure { throw Problem("I couldn't switch the torch. Close the camera, then try again.") }
        return if (on) "The torch is on." else "The torch is off."
    }
}
