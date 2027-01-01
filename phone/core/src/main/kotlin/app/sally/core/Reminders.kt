package app.sally.core

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * Sally's own reminders, kept on this phone. The app wakes at the time of the
 * next one and shows what is due.
 */
class Reminders(private val db: Db, private val clock: () -> Long = System::currentTimeMillis, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    class Due(val id: Long, val text: String, val daily: Boolean)

    /** Called after any change, so the app can set its alarm again. */
    var changed: () -> Unit = {}

    private fun now() = ZonedDateTime.ofInstant(Instant.ofEpochMilli(clock()), zone())

    /** [at] like "2027-01-01T17:00", in the phone's own time. [minutes] counts from now instead. */
    fun time(at: String?, minutes: Int?): Long {
        if (minutes != null && minutes > 0) return clock() + minutes * 60_000L
        val asked = at?.trim()?.replace(' ', 'T') ?: throw Problem("Say when to remind you.")
        val local = runCatching { LocalDateTime.parse(asked) }.getOrElse { throw Problem("I can't read the time \"$at\".") }
        val millis = local.atZone(zone()).toInstant().toEpochMilli()
        if (millis < clock() - 60_000) throw Problem("That time has already passed.")
        return millis
    }

    /** "Fri 1 Jan, 17:00" */
    fun said(at: Long): String = Instant.ofEpochMilli(at).atZone(zone()).format(SAID)

    @Synchronized
    fun add(text: String, at: Long, daily: Boolean): Long {
        val words = text.trim().replace(Regex("\\s+"), " ").take(300).ifEmpty { throw Problem("Say what to remind you of.") }
        if (db.rows("SELECT id FROM reminders").size >= MOST) throw Problem("There are $MOST reminders already. Remove one first.")
        val id = db.insert("INSERT INTO reminders (text, at, daily) VALUES (?, ?, ?)", words, at, if (daily) 1 else 0)
        changed()
        return id
    }

    fun all(): List<JSONObject> = db.rows("SELECT * FROM reminders ORDER BY at").map {
        json("id" to it.long("id"), "text" to it["text"], "at" to it.long("at"), "when" to said(it.long("at")!!), "daily" to (it.long("daily") == 1L))
    }

    @Synchronized
    fun remove(id: Long) {
        if (db.run("DELETE FROM reminders WHERE id = ?", id) == 0) throw Problem("That reminder isn't there any more.", 404)
        changed()
    }

    /** When the next one is due, or null. */
    fun next(): Long? = db.rows("SELECT MIN(at) AS at FROM reminders").firstOrNull()?.long("at")

    /** Those due by now. A daily one moves on to its next day, the others go. */
    @Synchronized
    fun due(): List<Due> {
        val found = db.rows("SELECT * FROM reminders WHERE at <= ? ORDER BY at", clock()).map { row ->
            val due = Due(row.long("id")!!, row.text("text")!!, row.long("daily") == 1L)
            if (due.daily) {
                var next = Instant.ofEpochMilli(row.long("at")!!).atZone(zone())
                while (!next.isAfter(now())) next = next.plusDays(1)
                db.run("UPDATE reminders SET at = ? WHERE id = ?", next.toInstant().toEpochMilli(), due.id)
            } else {
                db.run("DELETE FROM reminders WHERE id = ?", due.id)
            }
            due
        }
        if (found.isNotEmpty()) changed()
        return found
    }

    private companion object {
        const val MOST = 100
        val SAID: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", java.util.Locale.ENGLISH)
    }
}
