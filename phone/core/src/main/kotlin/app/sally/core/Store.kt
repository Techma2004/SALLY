package app.sally.core

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.util.UUID

const val MAIN = "main"

fun nowText(): String = Instant.now().toString()
fun newId(): String = UUID.randomUUID().toString()

/** Something the person asked for that can't be done, in words for them. */
class Problem(message: String, val status: Int = 400) : Exception(message)

/** Channels, chats and notes, kept on this phone. */
class Store(private val db: Db) {
    init {
        Upkeep(db).moveForward()
        db.run("INSERT OR IGNORE INTO channels (id, name, created_at) VALUES (?, 'Main', ?)", MAIN, nowText())
    }

    /* ---------- channels ---------- */

    fun channels(): List<JSONObject> = db.rows("SELECT * FROM channels ORDER BY id != ?, created_at", MAIN).map {
        val draft = it.text("draft")?.let { text -> json("text" to text, "reply_to" to it.long("draft_reply_to")) }
        json("id" to it["id"], "name" to it["name"], "draft" to draft)
    }

    fun channel(id: String?): String =
        id?.takeIf { db.rows("SELECT 1 FROM channels WHERE id = ?", it).isNotEmpty() } ?: MAIN

    fun addChannel(name: String): JSONObject {
        val id = newId()
        db.run("INSERT INTO channels (id, name, created_at) VALUES (?, ?, ?)", id, named(name, 40), nowText())
        return json("id" to id, "name" to named(name, 40), "draft" to null)
    }

    fun renameChannel(id: String, name: String) = found(
        db.run("UPDATE channels SET name = ? WHERE id = ?", named(name, 40), id), "Channel not found.",
    )

    fun draft(id: String, text: String, replyTo: Long?) = found(
        db.run(
            "UPDATE channels SET draft = ?, draft_reply_to = ? WHERE id = ?",
            text.ifBlank { null }, replyTo.takeIf { text.isNotBlank() }, id,
        ),
        "Channel not found.",
    )

    /** Its chats and jobs move to Main. */
    fun removeChannel(id: String) {
        if (id == MAIN) throw Problem("Main can't be deleted.")
        db.run("UPDATE chats SET channel = ? WHERE channel = ?", MAIN, id)
        db.run("UPDATE jobs SET channel = ? WHERE channel = ?", MAIN, id)
        found(db.run("DELETE FROM channels WHERE id = ?", id), "Channel not found.")
    }

    /* ---------- chats ---------- */

    private fun chat(row: Map<String, Any?>) = json(
        "id" to row["id"], "title" to row["title"], "channel" to row["channel"],
        "pinned" to (row.long("pinned") == 1L), "updated_at" to row["updated_at"],
    )

    fun chats(): List<JSONObject> = db.rows("SELECT * FROM chats ORDER BY updated_at DESC").map(::chat)

    fun chat(id: String): JSONObject = db.rows("SELECT * FROM chats WHERE id = ?", id).firstOrNull()?.let(::chat)
        ?: throw Problem("Conversation not found.", 404)

    /** Chats whose title or words hold all of [words]. */
    fun chats(words: String): List<JSONObject> {
        val wanted = words(words)
        if (wanted.isEmpty()) return chats()
        val held = db.rows("SELECT chat_id, content FROM messages").groupBy({ it.text("chat_id") }, { it.text("content") })
        return chats().filter { chat ->
            val all = (chat.getString("title") + " " + held[chat.getString("id")].orEmpty().joinToString(" ")).lowercase()
            wanted.all { it in all }
        }
    }

    /** The newest messages that hold all of [words], each with its chat's title. */
    fun said(words: String, most: Int = 8): String {
        val wanted = words(words)
        if (wanted.isEmpty()) return ""
        return db.rows("SELECT m.role, m.content, m.created_at, c.title FROM messages m JOIN chats c ON c.id = m.chat_id ORDER BY m.id DESC")
            .asSequence().filter { row -> row.text("content").orEmpty().lowercase().let { text -> wanted.all { it in text } } }.take(most)
            .joinToString("\n") { "${it.text("created_at")?.take(10)}, chat \"${it.text("title")}\", ${if (it.text("role") == "user") "the user" else "you"}: ${it.text("content").orEmpty().replace(Regex("\\s+"), " ").take(300)}" }
    }

    private fun words(text: String) = text.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }

    fun messages(chatId: String): List<JSONObject> =
        db.rows("SELECT * FROM messages WHERE chat_id = ? ORDER BY id", chatId).map {
            json(*listOf("id", "role", "content", "created_at", "reply_to", "reaction", "sally_reaction", "route", "elapsed_ms", "used", "image")
                .map { key -> key to it[key] }.toTypedArray())
                .put("used", it.text("used")?.let { all -> JSONArray(all) } ?: JSONArray())
        }

    fun changeChat(id: String, patch: JSONObject): JSONObject {
        chat(id)
        patch.text("title")?.let { db.run("UPDATE chats SET title = ? WHERE id = ?", named(it, 120), id) }
        if (patch.has("pinned")) {
            db.run("UPDATE chats SET pinned = ? WHERE id = ?", if (patch.optBoolean("pinned")) 1 else 0, id)
        }
        patch.text("channel")?.let {
            db.run("UPDATE chats SET channel = ? WHERE id = ?", channel(it), id)
            db.run("UPDATE jobs SET channel = ? WHERE conversation_id = ?", channel(it), id)
        }
        return chat(id)
    }

    /** Its jobs stay in Tasks. */
    fun removeChat(id: String) {
        db.run("UPDATE jobs SET conversation_id = NULL, message_id = NULL WHERE conversation_id = ?", id)
        db.run("DELETE FROM messages WHERE chat_id = ?", id)
        found(db.run("DELETE FROM chats WHERE id = ?", id), "Conversation not found.")
    }

    fun openChat(id: String?, channel: String?, firstWords: String): String {
        if (id != null) return chat(id).getString("id")
        val made = newId()
        db.run(
            "INSERT INTO chats (id, title, channel, updated_at) VALUES (?, ?, ?, ?)",
            made, firstWords.replace(Regex("\\s+"), " ").trim().take(60), channel(channel), nowText(),
        )
        return made
    }

    fun say(
        chatId: String, role: String, content: String, replyTo: Long? = null, route: String? = null, ms: Long? = null, used: List<String> = emptyList(),
        image: String? = null,
    ): Long {
        val now = nowText()
        db.run("UPDATE chats SET updated_at = ? WHERE id = ?", now, chatId)
        return db.insert(
            "INSERT INTO messages (chat_id, role, content, reply_to, route, elapsed_ms, used, image, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            chatId, role, content, replyTo, route, ms, used.ifEmpty { null }?.let { list(it).toString() }, image, now,
        )
    }

    /** Sally's own reaction to something you wrote. */
    fun sallyReacts(chatId: String, id: Long, emoji: String) {
        db.run("UPDATE messages SET sally_reaction = ? WHERE id = ? AND chat_id = ? AND role = 'user'", emoji, id, chatId)
    }

    /** The question that an answer replies to. */
    fun question(chatId: String, answerId: Long): Long = db.rows(
        "SELECT id FROM messages WHERE chat_id = ? AND role = 'user' AND id < ? ORDER BY id DESC LIMIT 1",
        chatId, answerId,
    ).firstOrNull()?.long("id") ?: throw Problem("That answer can't be tried again.")

    /** An old answer goes once a new one has come. Its jobs stay in Tasks. */
    fun forgetAnswer(chatId: String, answerId: Long) {
        db.run("DELETE FROM messages WHERE id = ? AND chat_id = ? AND role = 'assistant'", answerId, chatId)
    }

    /** A message that got no answer. A chat that was made only for it goes too. */
    fun takeBack(chatId: String, messageId: Long, made: Boolean) {
        db.run("DELETE FROM messages WHERE id = ? AND chat_id = ?", messageId, chatId)
        if (made) db.run("DELETE FROM chats WHERE id = ?", chatId)
    }

    fun react(id: Long, reaction: String?) =
        found(db.run("UPDATE messages SET reaction = ? WHERE id = ?", reaction?.take(16), id), "Message not found.")

    /* ---------- notes ---------- */

    private fun note(row: Map<String, Any?>) = json(
        "id" to row["id"].toString(), "title" to row["title"], "text" to row["text"], "author" to "you",
        "created" to row["created_at"], "source" to "", "private" to (row.long("private") == 1L), "checked" to true,
    )

    fun notes(query: String): List<JSONObject> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return db.rows("SELECT * FROM notes ORDER BY id DESC").filter { row ->
            val all = "${row["title"]} ${row["text"]}".lowercase()
            words.all { it in all }
        }.map(::note)
    }

    fun note(id: String?, title: String?): JSONObject = db.rows(
        "SELECT * FROM notes WHERE id = ? OR lower(title) = ? ORDER BY id DESC LIMIT 1",
        id?.toLongOrNull() ?: -1L, title?.trim()?.lowercase() ?: "\n",
    ).firstOrNull()?.let(::note) ?: throw Problem("There's no note with that name yet.", 404)

    fun addNote(title: String, text: String, private: Boolean): JSONObject {
        if (text.isBlank()) throw Problem("Write something in the note first.")
        val id = db.insert(
            "INSERT INTO notes (title, text, private, created_at) VALUES (?, ?, ?, ?)",
            named(title, 120), text.take(20_000), if (private) 1 else 0, nowText(),
        )
        return note(id.toString(), null)
    }

    /** Adds to the note with this title, or starts it. Gives the title. */
    fun addToNote(title: String, text: String): String {
        val name = named(title, 120)
        val old = db.rows("SELECT id, text FROM notes WHERE lower(title) = ? ORDER BY id DESC LIMIT 1", name.lowercase()).firstOrNull()
        if (old == null) addNote(name, text, false)
        else db.run("UPDATE notes SET text = ? WHERE id = ?", "${old.text("text")}\n${text.trim()}".takeLast(20_000), old.long("id"))
        return name
    }

    /** The photos that messages hold. */
    fun photos(): Set<String> = db.rows("SELECT image FROM messages WHERE image IS NOT NULL").mapNotNull { it.text("image") }.toSet()

    /* ---------- small settings ---------- */

    fun setting(key: String): String? = db.rows("SELECT value FROM settings WHERE key = ?", key).firstOrNull()?.text("value")

    fun setting(key: String, value: String?) {
        if (value == null) db.run("DELETE FROM settings WHERE key = ?", key)
        else db.run("INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)", key, value)
    }

    private fun named(text: String, max: Int) =
        text.trim().take(max).ifEmpty { throw Problem("Give it a name first.") }

    private fun found(changed: Int, problem: String) {
        if (changed == 0) throw Problem(problem, 404)
    }
}
