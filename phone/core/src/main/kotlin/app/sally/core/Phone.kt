package app.sally.core

import org.json.JSONObject
import java.net.URLDecoder

/** Keeps Mika's key. On the phone this is Android's protected storage. */
interface Vault {
    fun save(key: String)
    fun read(): String?
    fun clear()
}

/**
 * Sally's server, inside the app. The screens ask it the same questions they
 * ask the PC's server, so both use the same screens.
 */
class Phone(
    db: Db,
    private val vault: Vault,
    private val version: String,
    private val updates: Updates? = null,
    changed: (job: JSONObject, before: String?) -> Unit = { _, _ -> },
    clock: () -> Long = System::currentTimeMillis,
) {
    class Answer(val status: Int, val body: JSONObject)

    private val store = Store(db)
    private val upkeep = Upkeep(db)
    val jobs = Jobs(db, ::mika, clock, changed)

    private fun mika(): Mika? =
        store.setting(PORT)?.toIntOrNull()?.let { port -> vault.read()?.let { key -> Mika(port, { key }) } }

    fun handle(method: String, target: String, body: String?): Answer = try {
        val data = if (body.isNullOrBlank()) JSONObject() else JSONObject(body)
        val query = target.substringAfter('?', "").split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to decode(it.substringAfter('=')) }
        val path = target.substringBefore('?').trim('/').split('/').map(::decode)
        Answer(200, route(method, path, query, data))
    } catch (problem: Problem) {
        Answer(problem.status, json("detail" to problem.message))
    } catch (trouble: WorkerTrouble) {
        Answer(400, json("detail" to trouble.message))
    }

    private fun decode(text: String) = URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")

    private fun route(method: String, path: List<String>, query: Map<String, String>, data: JSONObject): JSONObject {
        val id = path.getOrNull(1)
        val action = path.getOrNull(2)
        val ok = json("ok" to true)

        when (path[0]) {
            "health" -> return json("status" to "ok", "name" to "SALLY", "version" to version)
            "system" -> return JSONObject()
            "mika" -> return mikaPage(method, id, data)
            "update" -> {
                val page = updates ?: throw Problem("Updates don't work here.")
                return when (id) {
                    "check" -> page.check()
                    "download" -> page.download()
                    "install" -> page.install()
                    else -> page.now()
                }
            }

            "chat" -> return chat(data)
            "conversations" -> return when {
                id == null -> json("conversations" to list(store.chats()))
                method == "DELETE" -> ok.also { store.removeChat(id) }
                method == "PATCH" -> store.changeChat(id, data)
                else -> json("conversation" to store.chat(id), "messages" to list(store.messages(id)))
            }
            "messages" -> {
                store.react(id!!.toLong(), data.text("reaction"))
                return ok
            }
            "channels" -> return when {
                id == null && method == "POST" -> store.addChannel(data.getString("name"))
                id == null -> json("channels" to list(store.channels()))
                action == "draft" -> ok.also { store.draft(id, data.text("text").orEmpty(), data.long("reply_to")) }
                method == "PATCH" -> ok.also { store.renameChannel(id, data.getString("name")) }
                method == "DELETE" -> ok.also { store.removeChannel(id) }
                else -> throw Problem("Not found.", 404)
            }

            "tasks" -> return when {
                id == null && method == "POST" -> jobs.add(
                    data.getString("goal"), data.text("worker") ?: worker(), store.channel(data.text("channel")),
                    data.text("conversation_id"), data.long("message_id"),
                )
                id == null -> json("tasks" to list(jobs.all()))
                id == "check" -> ok.also { jobs.lookNow() }
                action == "stop" -> ok.also { jobs.stop(id) }
                action == "decide" -> ok.also { jobs.decide(id, data.text("ask_id").orEmpty(), data.optBoolean("allow")) }
                action == "answer" -> ok.also { jobs.answer(id, data.text("ask_id").orEmpty(), data.text("text").orEmpty()) }
                else -> throw Problem("Not found.", 404)
            }

            "brain" -> return when (id) {
                null -> json("inbox" to list(emptyList()), "agents" to list(emptyList()), "notes" to list(store.notes(query["q"].orEmpty())))
                "note" -> store.note(query["id"], query["link"])
                "notes" -> store.addNote(data.getString("title"), data.getString("text"), data.optBoolean("private"))
                else -> throw Problem("Not found.", 404)
            }
        }
        throw Problem("Not found.", 404)
    }

    /** Jobs go to Mika once it's connected, and to practice before that. */
    private fun worker() = if (mika() == null) Jobs.PRACTICE else Jobs.MIKA

    /* ---------- a copy of everything ---------- */

    fun saveCopy(): String = upkeep.save(version).toString()

    fun bringBack(text: String): Answer = try {
        val copy = runCatching { JSONObject(text) }.getOrElse { throw Problem("That file isn't a copy that Sally saved.") }
        // Nothing may move a job while its record is being replaced.
        val chats = synchronized(jobs) { upkeep.bringBack(copy) }
        Answer(200, json("chats" to chats))
    } catch (problem: Problem) {
        Answer(problem.status, json("detail" to problem.message))
    }

    /* ---------- chat ---------- */

    /** The events the screens expect from a chat, all at once: there is no model to wait for. */
    private fun chat(data: JSONObject): JSONObject {
        val message = data.text("message")?.trim()?.take(8_000).orEmpty().ifEmpty { throw Problem("Write a message first.") }
        val started = System.nanoTime()
        val chatId = store.openChat(data.text("conversation_id"), data.text("channel"), message)
        val question = data.long("retry_of")?.let { store.forgetAnswer(chatId, it) }
            ?: store.say(chatId, "user", message, data.long("reply_to"))

        val goals = goals(message)
        val answer = when {
            goals == null && mika() == null -> "I can't chat yet: this app has no AI model inside. I can hand jobs to Mika, so connect it first."
            goals == null -> "I can't chat yet: this app has no AI model inside. Mika has one, so I can hand this over as a job."
            goals.isEmpty() -> "What should I work on? Write it after /task, one job per line."
            else -> ""
        }
        val route = if (goals == null) "handover" else "task"
        val answerId: Long
        val said: String

        if (goals.isNullOrEmpty()) {
            said = answer
            answerId = store.say(chatId, "assistant", said, route = route)
        } else {
            val channel = store.chat(chatId).getString("channel")
            said = if (goals.size == 1) "Here's your job." else "Here are your ${goals.size} jobs."
            answerId = store.say(chatId, "assistant", said, route = route)
            goals.forEach { jobs.add(it, worker(), channel, chatId, answerId) }
        }

        val ms = (System.nanoTime() - started) / 1_000_000
        val done = json(
            "type" to "done", "answer" to said, "message_id" to answerId, "conversation_id" to chatId,
            "route" to route, "elapsed_ms" to ms, "trace" to null,
        )
        val start = json("type" to "start", "conversation_id" to chatId, "user_message_id" to question, "route" to route)
        return json("events" to list(listOf(start, done)))
    }

    /** Only "/task …" or "start a task …" starts work, so a chat never does by accident. */
    private fun goals(message: String): List<String>? {
        val match = TASK.find(message) ?: return null
        return message.substring(match.range.last + 1).lines()
            .map { it.trim(' ', '\t', '-', '*', '•') }.filter { it.isNotEmpty() }.take(5)
    }

    /* ---------- connecting Mika ---------- */

    private fun mikaPage(method: String, action: String?, data: JSONObject): JSONObject {
        if (action == "test") {
            val phone = (mika() ?: throw Problem("Mika isn't connected yet.")).check()
            jobs.lookNow(newKey = true)
            return about().put("version", phone.version)
        }
        when (method) {
            "PUT" -> {
                val pasted = data.text("key").orEmpty()
                val address = data.text("address").orEmpty()
                val key = Mika.keyIn(pasted)
                    ?: throw Problem("That doesn't look like Mika's access token. Copy it in Mika and paste it here.")
                // Mika's whole config also names the port.
                val port = Mika.portIn(address.ifBlank { pasted.takeIf { "://" in it }.orEmpty() })
                    ?: throw Problem("That address doesn't look right. Usually it's 127.0.0.1:${Mika.PORT}.")
                val phone = Mika(port, { key }).check()
                vault.save(key)
                store.setting(PORT, port.toString())
                jobs.lookNow(newKey = true)
                return about().put("version", phone.version)
            }
            "DELETE" -> {
                if (jobs.busyWithMika()) throw Problem("Mika still works on a job. Stop it, or wait for it to end.")
                vault.clear()
                store.setting(PORT, null)
            }
        }
        return about()
    }

    /** The key itself never comes back out. */
    private fun about() = json("connected" to (mika() != null), "port" to (store.setting(PORT)?.toIntOrNull() ?: Mika.PORT))

    private companion object {
        const val PORT = "mika_port"
        val TASK = Regex(
            "^\\s*(?:/tasks?\\b|(?:please\\s+)?start\\s+(?:a|this|these)\\s+tasks?\\b(?:\\s+to\\b)?)\\s*:?\\s*",
            RegexOption.IGNORE_CASE,
        )
    }
}
