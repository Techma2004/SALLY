package app.sally.core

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
        SCHEMA.trimIndent().split(";").filter { it.isNotBlank() }.forEach { db.run(it) }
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

    fun messages(chatId: String): List<JSONObject> =
        db.rows("SELECT * FROM messages WHERE chat_id = ? ORDER BY id", chatId).map {
            json(*listOf("id", "role", "content", "created_at", "reply_to", "reaction", "route", "elapsed_ms")
                .map { key -> key to it[key] }.toTypedArray())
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

    fun say(chatId: String, role: String, content: String, replyTo: Long? = null, route: String? = null): Long {
        val now = nowText()
        db.run("UPDATE chats SET updated_at = ? WHERE id = ?", now, chatId)
        return db.insert(
            "INSERT INTO messages (chat_id, role, content, reply_to, route, created_at) VALUES (?, ?, ?, ?, ?, ?)",
            chatId, role, content, replyTo, route, now,
        )
    }

    /** The question an old answer replies to. The old answer goes. */
    fun forgetAnswer(chatId: String, answerId: Long): Long {
        val question = db.rows(
            "SELECT id FROM messages WHERE chat_id = ? AND role = 'user' AND id < ? ORDER BY id DESC LIMIT 1",
            chatId, answerId,
        ).firstOrNull()?.long("id") ?: throw Problem("That answer can't be tried again.")
        db.run("DELETE FROM messages WHERE id = ? AND chat_id = ? AND role = 'assistant'", answerId, chatId)
        return question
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

    private companion object {
        const val SCHEMA = """
            CREATE TABLE IF NOT EXISTS channels (
                id TEXT PRIMARY KEY, name TEXT NOT NULL, draft TEXT, draft_reply_to INTEGER, created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS chats (
                id TEXT PRIMARY KEY, title TEXT NOT NULL, channel TEXT NOT NULL,
                pinned INTEGER NOT NULL DEFAULT 0, updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS messages (
                id INTEGER PRIMARY KEY AUTOINCREMENT, chat_id TEXT NOT NULL, role TEXT NOT NULL, content TEXT NOT NULL,
                reply_to INTEGER, reaction TEXT, route TEXT, elapsed_ms INTEGER, created_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS messages_by_chat ON messages (chat_id, id);
            CREATE TABLE IF NOT EXISTS notes (
                id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, text TEXT NOT NULL,
                private INTEGER NOT NULL DEFAULT 0, created_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL);
            CREATE TABLE IF NOT EXISTS jobs (
                id TEXT PRIMARY KEY, goal TEXT NOT NULL, worker TEXT NOT NULL, state TEXT NOT NULL,
                brief TEXT, ask TEXT, answer TEXT, answer_to TEXT,
                sent INTEGER NOT NULL DEFAULT 0, arrived INTEGER NOT NULL DEFAULT 0,
                stop_asked TEXT, stop_sent INTEGER NOT NULL DEFAULT 0,
                result TEXT, error TEXT, channel TEXT NOT NULL, conversation_id TEXT, message_id INTEGER,
                created_at TEXT NOT NULL, updated_at TEXT NOT NULL
            );
            CREATE TABLE IF NOT EXISTS steps (
                id INTEGER PRIMARY KEY AUTOINCREMENT, job_id TEXT NOT NULL, text TEXT NOT NULL, created_at TEXT NOT NULL
            );
            CREATE INDEX IF NOT EXISTS steps_by_job ON steps (job_id, id)
        """
    }
}
