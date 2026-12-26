package app.sally.core

import org.json.JSONObject
import java.net.URI
import kotlin.concurrent.thread

/**
 * The services you connected, and their tools.
 *
 * What a service writes about its tools is only information. Whether Sally asks
 * you first is decided by Gate, and anything that isn't clearly reading asks.
 */
class Connections(private val db: Db, private val vault: Vault, private val modelKey: (String) -> Boolean = { false }) {
    class Tool(val id: String, val server: String, val serverName: String, val name: String, val title: String, val about: String, val schema: JSONObject, val reads: Boolean)

    private class Waiting(val doorway: Doorway)

    private val links = HashMap<String, Mcp>()
    private val waiting = HashMap<String, Waiting>()

    /** True while a sign-in is open in your browser, so the app has to stay awake. */
    val signingIn get() = synchronized(this) { waiting.isNotEmpty() }

    /* ---------- the page ---------- */

    @Synchronized
    fun all(): List<JSONObject> = db.rows("SELECT * FROM servers ORDER BY created_at").map { row ->
        json(
            "id" to row["id"], "name" to row["name"], "address" to row["address"], "host" to URI(row.text("address")!!).host,
            "how" to row["how"], "on" to (row.long("active") == 1L), "trouble" to row["trouble"],
            "state" to if (waiting.containsKey(row.text("id"))) "signing-in" else row["state"],
            "tools" to list(
                db.rows("SELECT * FROM tools WHERE server_id = ? ORDER BY rowid", row["id"]).map {
                    json(
                        "name" to it["name"], "title" to it["title"], "about" to it["about"],
                        "reads" to (it.long("reads") == 1L), "on" to (it.long("active") == 1L),
                    )
                },
            ),
        )
    }

    private fun one(id: String) = all().first { it.getString("id") == id }
    private fun row(id: String) = synchronized(this) { db.rows("SELECT * FROM servers WHERE id = ?", id).firstOrNull() } ?: throw Problem("That connection isn't there any more.", 404)

    fun add(name: String, typed: String, key: String): JSONObject {
        val address = address(typed) ?: throw Problem("That address doesn't look right. It starts with https:// and often ends in /mcp.")
        if (synchronized(this) { db.rows("SELECT 1 FROM servers WHERE address = ?", address) }.isNotEmpty()) throw Problem("You already connected that one.")
        val id = newId()
        val called = name.trim().replace(Regex("\\s+"), " ").take(40).ifEmpty { URI(address).host.removePrefix("mcp.").removePrefix("www.") }
        val clean = key(key)
        if (clean.isNotEmpty()) vault.save(vaultName(id), json("access" to clean).toString())
        synchronized(this) {
            db.run(
                "INSERT INTO servers (id, name, address, how, active, state, created_at) VALUES (?, ?, ?, ?, 1, 'new', ?)",
                id, called, address, if (clean.isEmpty()) "open" else "key", nowText(),
            )
        }
        try {
            look(id)
        } catch (trouble: LinkTrouble.SignIn) {
            if (clean.isNotEmpty()) {
                remove(id)
                throw Problem("$called didn't accept that key. Copy it again, or sign in instead.")
            }
        } catch (trouble: LinkTrouble) {
            remove(id)
            throw Problem(trouble.message!!)
        }
        return one(id)
    }

    fun has(address: String) = synchronized(this) { db.rows("SELECT 1 FROM servers WHERE address = ?", address) }.isNotEmpty()

    /** Notes which plugin brought a connection, so it can go with it. */
    fun belongs(id: String, plugin: String) = synchronized(this) { db.run("UPDATE servers SET plugin = ? WHERE id = ?", plugin, id) }
    fun of(plugin: String) = synchronized(this) { db.rows("SELECT id FROM servers WHERE plugin = ?", plugin) }.map { it.text("id")!! }

    /** Asks for the list of tools again, and says how it went. */
    fun test(id: String): JSONObject {
        try {
            look(id)
        } catch (trouble: LinkTrouble) {
            throw Problem(trouble.message!!)
        }
        return one(id)
    }

    fun change(id: String, data: JSONObject): JSONObject {
        row(id)
        synchronized(this) {
            if (data.has("on")) db.run("UPDATE servers SET active = ? WHERE id = ?", if (data.getBoolean("on")) 1 else 0, id)
            data.optJSONObject("tool")?.let {
                db.run("UPDATE tools SET active = ? WHERE server_id = ? AND name = ?", if (it.getBoolean("on")) 1 else 0, id, it.getString("name"))
            }
        }
        return one(id)
    }

    @Synchronized
    fun remove(id: String) {
        waiting.remove(id)?.doorway?.close()
        links.remove(id)
        db.run("DELETE FROM tools WHERE server_id = ?", id)
        db.run("DELETE FROM servers WHERE id = ?", id)
        vault.clear(vaultName(id))
    }

    /** Opens a sign-in. The answer names the page for your browser, and its host for you to check. */
    fun signIn(id: String): JSONObject {
        val row = row(id)
        val name = row.text("name")!!
        synchronized(this) { waiting.remove(id)?.doorway?.close() }
        val doorway = Doorway()
        try {
            val challenge = try {
                Mcp(row.text("address")!!, name) { null }.tools()
                null
            } catch (wanted: LinkTrouble.SignIn) {
                wanted.challenge
            }
            val door = SignIn(row.text("address")!!, name)
            val started = door.start(challenge, doorway.address)
            synchronized(this) { waiting[id] = Waiting(doorway) }
            thread(isDaemon = true, name = "sign-in") {
                val came = doorway.use { it.wait(WAIT) }
                val word = try {
                    if (came == null) "The sign-in wasn't finished. Try again." else {
                        val keys = door.finish(started, came)
                        // Removed in the meantime? Then the key goes nowhere.
                        val there = synchronized(this) { waiting[id]?.doorway === doorway && db.run("UPDATE servers SET how = 'account' WHERE id = ?", id) == 1 }
                        if (there) {
                            vault.save(vaultName(id), keys.toString())
                            synchronized(this) { links.remove(id) }
                            look(id)
                        }
                        null
                    }
                } catch (trouble: LinkTrouble) {
                    trouble.message
                } catch (error: Exception) {
                    "The sign-in went wrong. Try again."
                }
                synchronized(this) {
                    if (waiting[id]?.doorway === doorway) {
                        waiting.remove(id)
                        if (word != null) db.run("UPDATE servers SET trouble = ? WHERE id = ?", word, id)
                    }
                }
            }
            return json("open" to started.page, "host" to started.host)
        } catch (trouble: LinkTrouble) {
            doorway.close()
            throw Problem(trouble.message!!)
        }
    }

    /* ---------- the tools ---------- */

    private fun look(id: String) {
        val link = link(id)
        val found = try {
            renewing(id) { link.tools() }
        } catch (trouble: LinkTrouble) {
            synchronized(this) {
                db.run(
                    "UPDATE servers SET state = ?, trouble = ? WHERE id = ?",
                    if (trouble is LinkTrouble.SignIn) "sign-in" else "trouble", trouble.message, id,
                )
            }
            throw trouble
        }
        synchronized(this) {
            db.whole {
                val had = db.rows("SELECT name, active FROM tools WHERE server_id = ?", id).associate { it.text("name")!! to it.long("active") }
                db.run("DELETE FROM tools WHERE server_id = ?", id)
                for (tool in found) {
                    // A tool that turns up later stays off until you've seen it.
                    val on = had[tool.name] ?: if (had.isEmpty()) 1L else 0L
                    db.run(
                        "INSERT INTO tools (server_id, name, title, about, schema, reads, active) VALUES (?, ?, ?, ?, ?, ?, ?)",
                        id, tool.name, tool.title?.ifBlank { null } ?: said(tool.name), tool.about, tool.schema.toString(),
                        if (Gate.reads(tool.name, tool.hints)) 1 else 0, on,
                    )
                }
                db.run("UPDATE servers SET state = 'ready', trouble = NULL WHERE id = ?", id)
            }
        }
    }

    @Synchronized
    private fun usable(): List<Tool> = db.rows(
        "SELECT tools.*, servers.name AS server_name FROM tools JOIN servers ON servers.id = tools.server_id " +
            "WHERE tools.active = 1 AND servers.active = 1 AND servers.state = 'ready' ORDER BY servers.created_at, tools.rowid",
    ).map {
        val name = it.text("name")!!
        Tool(
            // The model may only see letters, digits, _ and -, and one name for each tool.
            "t${it.text("server_id")!!.take(4)}_${name.replace(Regex("[^A-Za-z0-9_-]"), "_")}".take(64),
            it.text("server_id")!!, it.text("server_name")!!, name, it.text("title")!!, it.text("about")!!,
            JSONObject(it.text("schema")!!), it.long("reads") == 1L,
        )
    }.distinctBy { it.id }

    /** Which services there are, in a few words for the model. */
    fun names(): List<String> = usable().map { it.serverName }.distinct()

    fun count() = usable().size

    /** The few tools that fit these words best. Each one more costs you tokens in every message. */
    fun fitting(words: String, most: Int = 8): List<Tool> {
        val asked = tokens(words)
        return usable().map { tool ->
            val name = tokens(tool.name + " " + tool.title)
            val score = asked.sumOf { word ->
                (if (word in tokens(tool.serverName)) 4 else 0) + (if (word in name) 3 else 0) + (if (word in tokens(tool.about.take(300))) 1 else 0) as Int
            }
            tool to score
        }.filter { it.second >= 2 }.sortedByDescending { it.second }.take(most).map { it.first }
    }

    fun use(server: String, tool: String, arguments: JSONObject): Mcp.Result {
        val about = synchronized(this) {
            db.rows(
                "SELECT tools.schema FROM tools JOIN servers ON servers.id = tools.server_id " +
                    "WHERE server_id = ? AND tools.name = ? AND tools.active = 1 AND servers.active = 1", server, tool,
            ).firstOrNull()
        } ?: throw LinkTrouble.Failed("That tool is switched off, so nothing was done.")
        return renewing(server) { link(server).call(tool, arguments, JSONObject(about.text("schema")!!)) }
    }

    /* ---------- keys ---------- */

    @Synchronized
    private fun link(id: String): Mcp = links.getOrPut(id) {
        val row = row(id)
        Mcp(row.text("address")!!, row.text("name")!!) { vault.read(vaultName(id))?.let { JSONObject(it).text("access") } }
    }

    /** Runs [work], with a new key when the old one ran out. A call that was refused did nothing, so it may go again. */
    private fun <T> renewing(id: String, work: () -> T): T {
        val keys = vault.read(vaultName(id))?.let { JSONObject(it) }
        val over = keys?.long("until")?.let { it < System.currentTimeMillis() + 60_000 } == true
        if (over) renew(id, keys!!.getString("access"))
        return try {
            work()
        } catch (refused: LinkTrouble.SignIn) {
            val now = vault.read(vaultName(id))?.let { JSONObject(it) }
            if (over || now?.text("refresh") == null || !renew(id, now.getString("access"))) {
                synchronized(this) { db.run("UPDATE servers SET state = 'sign-in', trouble = ? WHERE id = ?", refused.message, id) }
                throw refused
            }
            work()
        }
    }

    private val renewLock = Any()

    /** One at a time: a service may cut Sally off when an old key is used twice. */
    private fun renew(id: String, used: String): Boolean = synchronized(renewLock) {
        val keys = JSONObject(vault.read(vaultName(id)) ?: return false)
        if (keys.getString("access") != used) return true
        val row = row(id)
        val fresh = SignIn(row.text("address")!!, row.text("name")!!).renew(keys) ?: return false
        vault.save(vaultName(id), fresh.toString())
        true
    }

    private fun key(typed: String): String {
        val key = typed.trim().removePrefix("Bearer ").trim()
        if (key.any { it.code !in 33..126 } || key.length > 8_000) throw Problem("That doesn't look like a key. Copy it again, without spaces.")
        if (key.isNotEmpty() && key == vault.read("mika")) throw Problem("That's Mika's Access token. It belongs under Workers, so I haven't sent it anywhere.")
        if (key.isNotEmpty() && modelKey(key)) throw Problem("That's your model key. It belongs under Model, so I haven't sent it anywhere.")
        return key
    }

    companion object {
        private const val WAIT = 10 * 60_000L

        private fun vaultName(id: String) = "connection-$id"

        fun address(typed: String): String? {
            val text = typed.trim()
            val full = if ("://" in text) text else "https://$text"
            val uri = runCatching { URI(SignIn.safe(full)!!) }.getOrNull() ?: return null
            if (uri.fragment != null || ('.' !in uri.host)) return null
            return full
        }

        /** "create_issue" and "createIssue" as "Create issue". */
        fun said(name: String) = Gate.tokens(name).joinToString(" ").replaceFirstChar { it.uppercase() }.ifEmpty { name }

        private val SMALL = setOf("the", "and", "for", "with", "that", "this", "from", "what", "how", "you", "can", "are", "was", "has", "have", "about", "please", "into", "use", "all", "any", "new", "tell", "give")

        private fun tokens(text: String) = Gate.tokens(text).map { it.removeSuffix("s") }.filter { it.length > 2 && it !in SMALL }.toSet()
    }
}
