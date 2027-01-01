package app.sally.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * Keeps saved data fit for this version of the app, and in a file you can save.
 *
 * The data carries a number: how many of the steps below it has had. A new
 * version adds a step at the end and never changes an old one, so data of any
 * age finds its way forward.
 */
class Upkeep(private val db: Db, private val steps: List<String> = STEPS) {

    fun moveForward() {
        val had = db.rows("PRAGMA user_version").first().values.first() as Number
        check(had.toInt() <= steps.size) { "This data was saved by a newer Sally." }
        // The first app didn't number its data yet, so look for a table too.
        val used = db.rows("SELECT 1 FROM sqlite_master WHERE name = 'channels'").isNotEmpty()

        for (step in had.toInt() until steps.size) {
            if (used) db.copy("before-step-${step + 1}")
            db.whole {
                steps[step].split(";").filter { it.isNotBlank() }.forEach { db.run(it) }
                db.run("PRAGMA user_version = ${step + 1}")
            }
        }
    }

    /** Chats, jobs, notes and skills. Mika's address and key stay out of it. */
    fun save(app: String): JSONObject = json(
        "sally_copy" to 1,
        "data" to steps.size,
        "app" to app,
        "saved_at" to nowText(),
        "tables" to json(*TABLES.map { table ->
            table to list(db.rows("SELECT * FROM $table").map { row -> json(*row.toList().toTypedArray()) })
        }.toTypedArray()),
    )

    /** Puts a saved copy in place of what's here now. Nothing in it can start by itself. */
    fun bringBack(copy: JSONObject): Int {
        val tables = copy.optJSONObject("tables")
        if (copy.optInt("sally_copy") != 1 || tables == null) throw Problem("That file isn't a copy that Sally saved.")
        if (copy.optInt("data") > steps.size) throw Problem("A newer Sally saved that copy. Update this app first.")
        if (db.rows("SELECT 1 FROM jobs WHERE state IN (${ACTIVE})").isNotEmpty()) {
            throw Problem("Some jobs are still under way. Stop them, or wait for them to end, then try again.")
        }

        db.copy("before-bringing-back")
        try {
            db.whole {
                for (table in TABLES) {
                    // An older copy doesn't know every table. What it leaves out stays.
                    if (!tables.has(table)) continue
                    db.run("DELETE FROM $table")
                    val known = db.rows("PRAGMA table_info($table)").map { it.text("name")!! }
                    for (row in (tables.optJSONArray(table) ?: JSONArray()).objects()) {
                        val names = known.filter { row.has(it) }
                        db.run(
                            "INSERT INTO $table (${names.joinToString()}) VALUES (${names.joinToString { "?" }})",
                            *names.map { name -> row.get(name).takeUnless { it == JSONObject.NULL } }.toTypedArray(),
                        )
                    }
                }
                // A job that never went out stays home. One that did is only looked up.
                db.run(
                    "UPDATE jobs SET state = 'stopped', ask = NULL, answer = NULL, " +
                        "result = 'It came back with a saved copy, so it did not start.' " +
                        "WHERE state IN ($ACTIVE) AND (sent = 0 OR worker != ?)",
                    Jobs.MIKA,
                )
            }
        } catch (error: Exception) {
            throw Problem("That copy is damaged, so nothing was changed.")
        }
        return db.rows("SELECT 1 FROM chats").size
    }

    internal companion object {
        private val TABLES = listOf("channels", "chats", "messages", "notes", "jobs", "steps", "skills", "plugins", "facts", "wishes", "reminders")
        private val ACTIVE = Jobs.ACTIVE.joinToString { "'$it'" }

        /** Only ever add to the end. */
        val STEPS = listOf(
            """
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
            """,
            // What Mika is doing between two steps, and since when. Sally's own reactions.
            """
            ALTER TABLE jobs ADD COLUMN waiting TEXT;
            ALTER TABLE jobs ADD COLUMN waiting_since TEXT;
            ALTER TABLE jobs ADD COLUMN round INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE messages ADD COLUMN sally_reaction TEXT
            """,
            // Connected services and their tools, which a copy in a file leaves out, then skills and plugins.
            """
            CREATE TABLE servers (
                id TEXT PRIMARY KEY, name TEXT NOT NULL, address TEXT NOT NULL, how TEXT NOT NULL,
                active INTEGER NOT NULL, state TEXT NOT NULL, trouble TEXT, plugin TEXT, created_at TEXT NOT NULL
            );
            CREATE TABLE tools (
                server_id TEXT NOT NULL, name TEXT NOT NULL, title TEXT NOT NULL, about TEXT NOT NULL,
                schema TEXT NOT NULL, reads INTEGER NOT NULL, active INTEGER NOT NULL
            );
            CREATE TABLE plugins (
                id TEXT PRIMARY KEY, name TEXT NOT NULL, about TEXT NOT NULL, source TEXT NOT NULL, pin TEXT NOT NULL,
                licence TEXT NOT NULL, mark TEXT NOT NULL, left_out TEXT NOT NULL, created_at TEXT NOT NULL
            );
            CREATE TABLE skills (
                id TEXT PRIMARY KEY, name TEXT NOT NULL, about TEXT NOT NULL, text TEXT NOT NULL, files TEXT NOT NULL,
                plugin TEXT, source TEXT, pin TEXT, licence TEXT NOT NULL, active INTEGER NOT NULL, created_at TEXT NOT NULL
            );
            ALTER TABLE jobs ADD COLUMN call TEXT;
            ALTER TABLE messages ADD COLUMN used TEXT
            """,
            // What each answer cost in tokens, and what you told Sally to remember.
            """
            CREATE TABLE usage (
                id INTEGER PRIMARY KEY AUTOINCREMENT, day TEXT NOT NULL, chat_id TEXT, host TEXT NOT NULL, model TEXT NOT NULL,
                sent INTEGER NOT NULL, got INTEGER NOT NULL, cached INTEGER NOT NULL, guessed INTEGER NOT NULL, parts TEXT
            );
            CREATE INDEX usage_by_day ON usage (day);
            CREATE TABLE facts (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created_at TEXT NOT NULL);
            CREATE TABLE wishes (key TEXT PRIMARY KEY, value TEXT NOT NULL)
            """,
            // The files that a job made: their names and where Mika has them.
            """
            ALTER TABLE jobs ADD COLUMN files TEXT
            """,
            // Sally's reminders, and a photo that came with a message.
            """
            CREATE TABLE reminders (id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, at INTEGER NOT NULL, daily INTEGER NOT NULL);
            ALTER TABLE messages ADD COLUMN image TEXT
            """,
        )
    }
}
