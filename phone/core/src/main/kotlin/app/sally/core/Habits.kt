package app.sally.core

import org.json.JSONObject
import java.time.LocalDate

/** How you want Sally to be, what she remembers about you, and what her answers cost. All of it stays on the phone. */
class Habits(private val db: Db, private val today: () -> LocalDate = LocalDate::now) {

    /* ---------- how you want her ---------- */

    val manner get() = wish("manner")
    val language get() = wish("language")

    /** Asks before every job and tool, also the ones that only look something up. */
    val alwaysAsk get() = wish("always_ask") == "yes"

    /** Sends the model less of the chat, and asks for short answers. */
    val thrifty get() = wish("save_tokens") == "yes"

    /** False when you don't want Sally to do things on the phone or the web herself. */
    val hands get() = wish("hands") != "off"

    /** How fast she reads aloud: "slow", "" or "fast". */
    val pace get() = wish("pace").orEmpty()

    private fun wish(key: String) = db.rows("SELECT value FROM wishes WHERE key = ?", key).firstOrNull()?.text("value")

    private fun wish(key: String, value: String?) {
        if (value.isNullOrBlank()) db.run("DELETE FROM wishes WHERE key = ?", key)
        else db.run("INSERT OR REPLACE INTO wishes (key, value) VALUES (?, ?)", key, value)
    }

    fun page(): JSONObject = json("manner" to manner, "language" to language, "always_ask" to alwaysAsk, "save_tokens" to thrifty, "hands" to hands, "pace" to pace, "facts" to list(facts()))

    fun change(data: JSONObject): JSONObject {
        if (data.has("manner")) wish("manner", data.text("manner")?.trim()?.take(1_500))
        if (data.has("language")) wish("language", data.text("language")?.trim()?.take(40))
        if (data.has("always_ask")) wish("always_ask", if (data.getBoolean("always_ask")) "yes" else null)
        if (data.has("save_tokens")) wish("save_tokens", if (data.getBoolean("save_tokens")) "yes" else null)
        if (data.has("hands")) wish("hands", if (data.getBoolean("hands")) null else "off")
        if (data.has("pace")) wish("pace", data.text("pace")?.takeIf { it == "slow" || it == "fast" })
        return page()
    }

    /* ---------- what she remembers ---------- */

    private fun facts() = db.rows("SELECT id, text FROM facts ORDER BY id").map { json("id" to it["id"], "text" to it["text"]) }

    /** The newest ones, for the model. */
    fun remembered(): List<String> = facts().takeLast(MOST).map { it.getString("text") }

    /** False when she knew it already. */
    fun remember(text: String): Boolean {
        val fact = text.trim().replace(Regex("\\s+"), " ").take(300).ifEmpty { throw Problem("Write what Sally should remember.") }
        val had = facts()
        if (had.any { it.getString("text").equals(fact, ignoreCase = true) }) return false
        if (had.size >= MOST) throw Problem("Sally can remember $MOST things. Remove one first.")
        db.run("INSERT INTO facts (text, created_at) VALUES (?, ?)", fact, nowText())
        return true
    }

    fun forget(id: Long) {
        db.run("DELETE FROM facts WHERE id = ?", id)
    }

    /* ---------- what it costs ---------- */

    fun spent(chat: String, host: String, model: String, usage: Model.Usage, parts: JSONObject) {
        db.run(
            "INSERT INTO usage (day, chat_id, host, model, sent, got, cached, guessed, parts) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            today().toString(), chat, host, model, usage.sent, usage.got, usage.cached, if (usage.guessed) 1 else 0, parts.toString(),
        )
        db.run("DELETE FROM usage WHERE day < ?", today().minusDays(400).toString())
    }

    /** Totals for the last [days] days, by day, service and model. */
    fun usage(days: Int): JSONObject {
        val since = today().minusDays(days.coerceIn(1, 400) - 1L).toString()
        fun by(columns: String) = db.rows("SELECT $columns, $SUMS FROM usage WHERE day >= ? GROUP BY $columns ORDER BY sent + got DESC", since).map { row -> json(*row.toList().toTypedArray()) }
        val total = db.rows("SELECT $SUMS FROM usage WHERE day >= ?", since).first()
        return json("since" to since, "total" to json(*total.toList().toTypedArray()), "days" to list(by("day")), "models" to list(by("host, model")))
    }

    /** One chat: everything so far, and what the last question to the model was made of. */
    fun usage(chat: String): JSONObject {
        val total = db.rows("SELECT $SUMS FROM usage WHERE chat_id = ?", chat).first()
        val last = db.rows("SELECT * FROM usage WHERE chat_id = ? ORDER BY id DESC LIMIT 1", chat).firstOrNull()
        return json(
            "total" to json(*total.toList().toTypedArray()),
            "last" to last?.let { json("host" to it["host"], "model" to it["model"], "sent" to it["sent"], "parts" to JSONObject(it.text("parts") ?: "{}")) },
        )
    }

    private companion object {
        const val MOST = 60
        const val SUMS = "COALESCE(SUM(sent), 0) AS sent, COALESCE(SUM(got), 0) AS got, COALESCE(SUM(cached), 0) AS cached, " +
            "COUNT(*) AS calls, COALESCE(SUM(guessed), 0) AS guessed"
    }
}
