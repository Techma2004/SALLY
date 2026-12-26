package app.sally.core

import org.json.JSONObject
import java.net.URLDecoder
import java.time.LocalDate

/** Keeps the keys: "mika" and "model". On the phone this is Android's protected storage. */
interface Vault {
    fun save(name: String, key: String)
    fun read(name: String): String?
    fun clear(name: String)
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
        store.setting(PORT)?.toIntOrNull()?.let { port -> vault.read("mika")?.let { key -> Mika(port, { key }) } }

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
    } catch (trouble: ModelTrouble) {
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

            "model" -> return modelPage(method, id, data)
            "chat" -> {
                val events = mutableListOf<JSONObject>()
                chat(data, { false }) { events += it }
                return json("events" to list(events))
            }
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
                action == "forget" -> ok.also { jobs.forget(id) }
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

    /** For the app: the same as "chat/stream", with each event as it happens. Null when it went well. */
    fun talk(body: String, stopped: () -> Boolean, send: (JSONObject) -> Unit): Answer? = try {
        chat(JSONObject(body), stopped, send)
        null
    } catch (problem: Problem) {
        Answer(problem.status, json("detail" to problem.message))
    } catch (trouble: ModelTrouble) {
        Answer(400, json("detail" to trouble.message))
    }

    /** Sends "start", the words as they come, and "done". */
    private fun chat(data: JSONObject, stopped: () -> Boolean, send: (JSONObject) -> Unit) {
        val message = data.text("message")?.trim()?.take(8_000).orEmpty().ifEmpty { throw Problem("Write a message first.") }
        val begun = System.nanoTime()
        val made = data.text("conversation_id") == null
        val chatId = store.openChat(data.text("conversation_id"), data.text("channel"), message)
        val old = data.long("retry_of")
        val question = old?.let { store.question(chatId, it) } ?: store.say(chatId, "user", message, data.long("reply_to"))
        val goals = goals(message)
        val model = if (goals == null) model() else null
        var route = when {
            goals != null -> "task"
            model != null -> "model → ${store.setting(MODEL)} (${Model.host(store.setting(ADDRESS)!!)})"
            else -> "handover"
        }
        var open = false
        fun start() {
            if (!open) send(json("type" to "start", "conversation_id" to chatId, "user_message_id" to question, "route" to route))
            open = true
        }

        var proposed = emptyList<String>()
        var near = false
        var reaction: String? = null
        val said = try {
            when {
                model != null -> {
                    val all = store.messages(chatId).takeWhile { it.getLong("id") <= question }
                    val shared = data.optJSONArray("share")?.let { ids -> (0 until ids.length()).map { ids.getString(it) } }.orEmpty().toSet()
                    val context = Talk.context(all, jobs.of(chatId), shared, mika() != null, LocalDate.now().toString())
                    near = context.near
                    if (shared.isNotEmpty()) route += Talk.FROM_RESULT
                    val onText = { text: String ->
                        start()
                        send(json("type" to "token", "text" to text))
                    }
                    var reply = model.talk(context.turns, context.tools, stopped, onText)
                    reaction = reply.reaction
                    if (reaction != null && reply.text.isEmpty() && reply.jobs.isEmpty() && reply.wants.isEmpty()) {
                        // Only an emoji came. Ask once more, for the words.
                        reply = model.talk(context.turns, context.tools - Model.Tool.REACT, stopped, onText)
                    }
                    val wanted = reply.wants.mapNotNull { context.numbered[it] }.filter { it.text("result") != null }
                    if (wanted.isNotEmpty()) {
                        // Nothing leaves yet. The screen asks you, and sends this message again on your yes.
                        route = "share → ${wanted.joinToString(" ") { it.getString("id") }}"
                    } else {
                        proposed = reply.jobs
                    }
                    if (reply.stopped && reply.text.isEmpty()) throw Stopped()
                    if (wanted.isNotEmpty()) {
                        "To answer that, I'd have to read what Mika found for \"${wanted[0].text("goal")}\". It stays on this phone unless you send it."
                    } else reply.text.ifEmpty {
                        if (proposed.isEmpty()) throw ModelTrouble("The model sent an empty answer. Try again.")
                        if (proposed.size == 1) "Here's the job for Mika." else "Here are the jobs for Mika."
                    }
                }
                goals == null && mika() == null -> NO_MODEL + "Add one in Settings, under Sally's model. I can also hand jobs to Mika, once you connect it."
                goals == null -> NO_MODEL + "Add one in Settings, under Sally's model. Mika has one, so I can hand this over as a job."
                goals.isEmpty() -> "What should I work on? Write it after /task, one job per line."
                goals.size == 1 -> "Here's your job."
                else -> "Here are your ${goals.size} jobs."
            }
        } catch (error: Exception) {
            // Nothing was answered, so the message goes back to where you wrote it.
            if (old == null) store.takeBack(chatId, question, made)
            if (error is Stopped) return
            throw error
        }

        start()
        old?.let { store.forgetAnswer(chatId, it) }
        val ms = (System.nanoTime() - begun) / 1_000_000
        val answerId = store.say(chatId, "assistant", said, route = route, ms = ms)
        reaction?.let { store.sallyReacts(chatId, question, it) }
        val channel = store.chat(chatId).getString("channel")
        goals?.forEach { jobs.add(it, worker(), channel, chatId, answerId) }
        // The model only proposes. It starts by itself only when it looks
        // something up and nothing but your own words was near it.
        proposed.forEach { jobs.add(it, Jobs.MIKA, channel, chatId, answerId, checkWords = near || strange(it, message)) }

        send(
            json(
                "type" to "done", "answer" to said, "message_id" to answerId, "conversation_id" to chatId,
                "route" to route, "elapsed_ms" to ms, "trace" to null, "user_message_id" to question, "reaction" to reaction,
            ),
        )
    }

    private class Stopped : Exception()

    /** A web or mail address that you didn't write yourself. */
    private fun strange(goal: String, message: String) =
        Regex("\\S+[.@]\\S*[a-zA-Z]{2,}\\S*").findAll(goal).any { it.value.trim('.', ',', '"', '\'') !in message }

    /** Only "/task …" or "start a task …" starts work, so a chat never does by accident. */
    private fun goals(message: String): List<String>? {
        val match = TASK.find(message) ?: return null
        return message.substring(match.range.last + 1).lines()
            .map { it.trim(' ', '\t', '-', '*', '•') }.filter { it.isNotEmpty() }.take(5)
    }

    /* ---------- Sally's own model ---------- */

    private fun model(): Model? {
        val address = store.setting(ADDRESS) ?: return null
        return Model(address, store.setting(MODEL) ?: return null, vault.read("model") ?: return null)
    }

    private fun modelPage(method: String, action: String?, data: JSONObject): JSONObject {
        when {
            action == "names" -> {
                val (address, key) = modelKey(data)
                return json("names" to list(trying { Model(address, "", key).names() }))
            }
            method == "PUT" -> {
                val (address, key) = modelKey(data)
                val name = data.text("name")?.trim()?.take(200).orEmpty().ifEmpty { throw Problem("Choose a model first.") }
                val said = trying {
                    Model(address, name, key).talk(listOf(Model.Turn("user", "Answer with the word ready.")), emptySet()) {}
                }
                if (said.text.isEmpty()) throw Problem("The model sent an empty answer. Choose another one.")
                vault.save("model", key)
                store.setting(ADDRESS, address)
                store.setting(MODEL, name)
            }
            method == "DELETE" -> {
                vault.clear("model")
                store.setting(ADDRESS, null)
                store.setting(MODEL, null)
            }
        }
        val address = store.setting(ADDRESS)
        return json(
            "connected" to (model() != null), "address" to address, "host" to address?.let { Model.host(it) },
            "name" to store.setting(MODEL),
        )
    }

    private fun <T> trying(work: () -> T): T = try { work() } catch (trouble: ModelTrouble) { throw Problem(trouble.message!!) }

    /** The address and key to use. A saved key only ever goes to the service it was saved for. */
    private fun modelKey(data: JSONObject): Pair<String, String> {
        val address = Model.address(data.text("address").orEmpty())
            ?: throw Problem("That address doesn't look right. It starts with https:// and usually ends in /v1.")
        val typed = data.text("key").orEmpty().trim().removePrefix("Bearer ").trim()
        if (typed.isEmpty()) {
            val saved = vault.read("model")?.takeIf { store.setting(ADDRESS)?.let { was -> Model.host(was) } == Model.host(address) }
            return address to (saved ?: throw Problem("Paste your model key first."))
        }
        if (typed.any { it.code !in 33..126 } || typed.length !in 8..4096) throw Problem("That doesn't look like a key. Copy it again, without spaces.")
        if (typed == vault.read("mika")) throw Problem(MIXED)
        if (Model.looksLikeMika(typed) && !data.optBoolean("sure")) throw Problem(MIXED, 409)
        return address to typed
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
                if (Model.looksLikeModel(key)) {
                    throw Problem("That looks like a model key, not Mika's Access token. It goes in Settings, under Sally's model. I haven't sent it anywhere.")
                }
                // Mika's whole config also names the port.
                val port = Mika.portIn(address.ifBlank { pasted.takeIf { "://" in it }.orEmpty() })
                    ?: throw Problem("That address doesn't look right. Usually it's 127.0.0.1:${Mika.PORT}.")
                val phone = Mika(port, { key }).check()
                vault.save("mika", key)
                store.setting(PORT, port.toString())
                jobs.lookNow(newKey = true)
                return about().put("version", phone.version)
            }
            "DELETE" -> {
                if (jobs.busyWithMika()) throw Problem("Mika still works on a job. Stop it, or wait for it to end.")
                vault.clear("mika")
                store.setting(PORT, null)
            }
        }
        return about()
    }

    /** The key itself never comes back out. */
    private fun about() = json("connected" to (mika() != null), "port" to (store.setting(PORT)?.toIntOrNull() ?: Mika.PORT))

    private companion object {
        const val PORT = "mika_port"
        const val ADDRESS = "model_address"
        const val MODEL = "model_name"
        const val NO_MODEL = "I can't chat yet: I have no AI model. "
        const val MIXED = "That looks like Mika's Access token, not a model key. A model key comes from the service that runs your model. I haven't sent it anywhere."
        val TASK = Regex(
            "^\\s*(?:/tasks?\\b|(?:please\\s+)?start\\s+(?:a|this|these)\\s+tasks?\\b(?:\\s+to\\b)?)\\s*:?\\s*",
            RegexOption.IGNORE_CASE,
        )
    }
}
