package app.sally.core

import org.json.JSONObject
import java.io.File
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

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
    project: Project = Project(),
    changed: (job: JSONObject, before: String?) -> Unit = { _, _ -> },
    private val clock: () -> Long = System::currentTimeMillis,
    /** Seconds that a test of a model may take. */
    patience: Long = 45,
    /** The commit this app was built from. */
    private val build: String? = null,
    /** You switched looking for updates by itself on or off. */
    private val autoChanged: (Boolean) -> Unit = {},
    /** Waits before asking a busy model again, in milliseconds. */
    pauses: List<Long> = Model.PAUSES,
    /** Where the files that jobs made are kept. Without it they stay with Mika. */
    media: File? = null,
    /** The voice you can download. Null where the phone can't run it. */
    private val voices: VoicePack? = null,
    /** What only the phone can do: alarms, other apps and the like. */
    doing: Doing? = null,
    web: Web = Web(),
    /** Where photos that you send are kept. */
    private val photos: File? = null,
) {
    class Answer(val status: Int, val body: JSONObject)

    private val store = Store(db)
    private val upkeep = Upkeep(db)
    private val providers = Providers(store, vault, patience, clock, pauses)
    private val connections = Connections(db, vault, providers::owns)
    private val skills = Skills(db, project)
    private val plugins = Plugins(db, skills, connections, project)
    private val habits = Habits(db)
    val reminders = Reminders(db, clock)
    private val hands = Hands(store, reminders, web, ::searcher, doing)
    private val finder = web
    val jobs = Jobs(
        db, ::mika, clock,
        use = { call ->
            if (call.getString("server") == Hands.SERVER) hands.use(call.getString("tool"), call.getJSONObject("arguments"))
            else connections.use(call.getString("server"), call.getString("tool"), call.getJSONObject("arguments"))
        },
        changed = changed, media = media?.let(::Media),
    )

    /** A Google search with your own Gemini key, or null without one. */
    private fun searcher(): ((String) -> Web.Found)? = providers.gemini()?.let { (one, key) ->
        { query ->
            finder.search(query, key, one.model).also { found -> found.usage?.let { habits.spent("", Model.host(one.address), one.model, it, JSONObject()) } }
        }
    }

    /** How fast to read aloud, beside the usual speed. */
    fun pace(): Float = when (habits.pace) {
        "slow" -> 0.85f
        "fast" -> 1.2f
        else -> 1f
    }

    /** For the app: a SKILL.md that you chose from your files. */
    fun addSkill(text: String): Answer = try {
        Answer(200, skills.write(null, "", "", text))
    } catch (problem: Problem) {
        Answer(problem.status, json("detail" to problem.message))
    }

    /** Moves everything on. Null: nothing to do until you act. */
    fun round(): Long? = jobs.round() ?: if (connections.signingIn) 1_000 else null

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
        Answer(400, json("detail" to trouble.message, "later" to trouble.later))
    }

    private fun decode(text: String) = URLDecoder.decode(text.replace("+", "%2B"), "UTF-8")

    private fun route(method: String, path: List<String>, query: Map<String, String>, data: JSONObject): JSONObject {
        val id = path.getOrNull(1)
        val action = path.getOrNull(2)
        val ok = json("ok" to true)

        when (path[0]) {
            "health" -> return json("status" to "ok", "name" to "SALLY", "version" to version, "build" to build)
            "system" -> return JSONObject()
            "mika" -> return mikaPage(method, id, data)
            "speech" -> return speechPage(method, id, data)
            "update" -> {
                val page = updates ?: throw Problem("Updates don't work here.")
                return when (id) {
                    "check" -> page.check()
                    "download" -> page.download()
                    "install" -> page.install()
                    "restore" -> page.restore()
                    else -> if (method == "PUT") page.choose(data).also { autoChanged(page.auto || page.tell) } else page.now()
                }
            }

            "model" -> return modelPage(method, id, action, data)
            "settings" -> return habits.page().let { mine ->
                val week = habits.usage(7).getJSONObject("total")
                json(
                    "tokens" to week.getLong("sent") + week.getLong("got"), "facts" to mine.getJSONArray("facts").length(),
                    "style" to listOfNotNull(mine.text("language"), "Your own".takeIf { mine.text("manner") != null }).joinToString(", ").ifEmpty { "Default" },
                    "always_ask" to habits.alwaysAsk, "connections" to connections.names().size, "skills" to skills.names().size,
                    "hands" to habits.hands, "reminders" to reminders.all().size,
                    "voice" to if (speaker() != null) "Supertonic" else "Phone's own",
                )
            }
            "habits" -> return when {
                id == "facts" && method == "DELETE" -> habits.forget(action!!.toLong()).let { habits.page() }
                id == "facts" -> habits.remember(data.text("text").orEmpty()).let { habits.page() }
                method == "PUT" -> habits.change(data)
                else -> habits.page()
            }
            "reminders" -> {
                if (method == "DELETE") reminders.remove(id!!.toLong())
                if (method == "POST") reminders.add(data.text("text").orEmpty(), reminders.time(data.text("time"), null), data.optBoolean("daily"))
                return json("reminders" to list(reminders.all()))
            }
            "abilities" -> return json(
                "on" to habits.hands,
                "items" to list(hands.all().map { json("name" to it.name, "title" to it.title, "about" to it.about, "asks" to !it.reads) }),
            )
            "usage" -> return if (id == null) habits.usage(query["days"]?.toIntOrNull() ?: 7) else habits.usage(id)
            "skills" -> return when {
                id == "look" -> plugins.look(data.text("link").orEmpty())
                id == "install" -> plugins.install(data.text("link").orEmpty(), data.text("mark").orEmpty())
                id == null && method == "POST" -> skills.write(null, data.text("name").orEmpty(), data.text("about").orEmpty(), data.text("text").orEmpty())
                id == null -> json("skills" to list(skills.all()), "plugins" to list(plugins.all()))
                action == "newer" -> plugins.newerSkill(id)
                method == "PATCH" -> ok.also { skills.switch(id, data.getBoolean("on")) }
                method == "PUT" -> skills.write(id, data.text("name").orEmpty(), data.text("about").orEmpty(), data.text("text").orEmpty())
                method == "DELETE" -> ok.also { skills.remove(id) }
                else -> throw Problem("Not found.", 404)
            }
            "plugins" -> return when {
                action == "newer" -> plugins.newer(id!!)
                method == "DELETE" -> ok.also { plugins.remove(id!!) }
                else -> throw Problem("Not found.", 404)
            }
            "connections" -> return when {
                id == null && method == "POST" -> connections.add(data.text("name").orEmpty(), data.text("address").orEmpty(), data.text("key").orEmpty())
                id == null -> json("servers" to list(connections.all()))
                action == "sign-in" -> connections.signIn(id)
                action == "test" -> connections.test(id)
                method == "PATCH" -> connections.change(id, data)
                method == "DELETE" -> ok.also { connections.remove(id) }
                else -> throw Problem("Not found.", 404)
            }
            "chat" -> {
                val events = mutableListOf<JSONObject>()
                chat(data, { false }) { events += it }
                return json("events" to list(events))
            }
            "conversations" -> return when {
                id == null -> json("conversations" to list(store.chats(query["q"].orEmpty())))
                method == "DELETE" -> ok.also {
                    val kept = store.messages(id).mapNotNull { it.text("image") }
                    store.removeChat(id)
                    kept.forEach { name -> photo(name)?.delete() }
                }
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
                    data.getString("goal"), data.text("worker") ?: Jobs.MIKA, store.channel(data.text("channel")),
                    data.text("conversation_id"), data.long("message_id"), alwaysAsk = habits.alwaysAsk,
                )
                id == null -> json("tasks" to list(jobs.all()))
                id == "check" -> ok.also { jobs.lookNow() }
                action == "forget" -> ok.also { jobs.forget(id) }
                action == "fetch" -> ok.also { jobs.fetch(id) }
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
        Answer(
            400,
            json("detail" to trouble.message, "others" to list(providers.current()?.let { providers.others(it.id) }.orEmpty().take(3).map { json("id" to it.id, "title" to it.title, "host" to it.name, "name" to it.model) })),
        )
    }

    /** Removes photos that no message holds, once they're a day old. */
    fun tidyPhotos() {
        val kept = store.photos()
        photos?.listFiles()?.filter { it.name !in kept && it.lastModified() < clock() - 86_400_000 }?.forEach { it.delete() }
    }

    /** A photo that the app saved, and nothing else. */
    private fun photo(name: String): File? = photos?.takeIf { PHOTO.matches(name) }?.resolve(name)?.takeIf { it.isFile }

    /** Sends "start", the words as they come, and "done". */
    private fun chat(data: JSONObject, stopped: () -> Boolean, send: (JSONObject) -> Unit) {
        val old = data.long("retry_of")
        val picture = data.text("image")?.also { if (photo(it) == null) throw Problem("That photo isn't there any more. Add it again.") }
        val message = data.text("message")?.trim()?.take(8_000).orEmpty()
            .ifEmpty { if (picture != null) "What is in this photo?" else throw Problem("Write a message first.") }
        val begun = System.nanoTime()
        val made = data.text("conversation_id") == null
        val chatId = store.openChat(data.text("conversation_id"), data.text("channel"), message)
        val question = old?.let { store.question(chatId, it) } ?: store.say(chatId, "user", message, data.long("reply_to"), image = picture)
        val goals = goals(message)
        val chosen = if (goals == null) providers.current() else null
        // A job needs Mika. Without it, the screen offers to connect.
        val nobody = !goals.isNullOrEmpty() && mika() == null
        var route = when {
            goals != null && !nobody -> "task"
            chosen != null -> origin(chosen)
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
        var thought: Thought? = null
        var instead: String? = null
        val said = try {
            when {
                chosen != null -> {
                    val all = store.messages(chatId).takeWhile { it.getLong("id") <= question }
                    val shared = data.optJSONArray("share")?.let { ids -> (0 until ids.length()).map { ids.getString(it) } }.orEmpty().toSet()
                    val context = Talk.context(
                        all, jobs.of(chatId), shared, mika() != null, LocalDateTime.now().format(NOW), connections.names(), skills.names(), habits.manner, habits.language,
                        habits.remembered(), habits.thrifty, habits.hands,
                        photo = { name -> photo(name)?.let { Base64.getEncoder().encodeToString(it.readBytes()) } },
                    )
                    near = context.near
                    if (shared.isNotEmpty()) route += Talk.FROM_RESULT
                    val onText = { text: String ->
                        start()
                        send(json("type" to "token", "text" to text))
                    }
                    val before = all.dropLast(1).lastOrNull { it.text("role") == "user" }?.text("content").orEmpty()
                    // Your yes to send a result was for the one you chose, so then no other steps in.
                    val line = listOf(chosen) + if (providers.switches && shared.isEmpty()) providers.others(chosen.id).filter { it.state == "ready" } else emptyList()
                    for ((at, one) in line.withIndex()) {
                        try {
                            if (at > 0) route = origin(one)
                            thought = think(one, chatId, context, "$message $before", stopped, onText) {
                                start()
                                send(json("type" to "using", "text" to it))
                            }
                            if (at > 0) instead = chosen.name
                            break
                        } catch (trouble: ModelTrouble) {
                            // Once words are on the screen, nobody else finishes the sentence.
                            if (open || at == line.lastIndex) throw if (at == 0) trouble else ModelTrouble("${trouble.message} The others I tried couldn't answer either.")
                        }
                    }
                    val reply = thought!!.reply
                    reaction = thought.reaction
                    // Your own skills are no stranger's words, but what a service sent may be.
                    if (thought.strange) route += Talk.FROM_TOOLS
                    val wanted = reply.wants.mapNotNull { context.numbered[it] }.filter { it.text("result") != null }
                    if (wanted.isNotEmpty()) {
                        // Nothing leaves yet. The screen asks you, and sends this message again on your yes.
                        route = "share → ${wanted.joinToString(" ") { it.getString("id") }}"
                    } else {
                        proposed = thought.jobs
                    }
                    if (reply.stopped && reply.text.isEmpty()) throw Stopped()
                    if (wanted.isNotEmpty()) {
                        "To answer that, I'd have to read what Mika found for \"${wanted[0].text("goal")}\". It stays on this phone unless you send it."
                    } else reply.text.ifEmpty {
                        if (thought.asked.isNotEmpty()) {
                            val own = thought.asked.all { it.first.server == Hands.SERVER }
                            return@ifEmpty if (own) "It's ready. Tap the button to let me do it." else "Here's what I'd send. It waits for you."
                        }
                        if (proposed.isEmpty()) throw ModelTrouble("The model sent an empty answer. Try again.")
                        if (proposed.size == 1) "Here's the job for Mika." else "Here are the jobs for Mika."
                    }
                }
                goals == null && mika() == null -> NO_MODEL + "Add one in Settings, under Model. I can also hand jobs to Mika, once you connect it."
                goals == null -> NO_MODEL + "Add one in Settings, under Model. Mika has one, so I can hand this over as a job."
                goals.isEmpty() -> "What should I work on? Write it after /task, one job per line."
                nobody -> "Jobs need Mika. Connect it under Workers, then send that again."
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
        // Google asks that a search stays one tap away.
        val searches = thought?.queries.orEmpty().joinToString("") { "\n\n[See \"${it.replace("[", "").replace("]", "")}\" on Google](https://www.google.com/search?q=${URLEncoder.encode(it, "UTF-8")})" }
        val ms = (System.nanoTime() - begun) / 1_000_000
        val used = listOfNotNull(instead?.let { "$INSTEAD$it" }) + thought?.used.orEmpty()
        val answerId = store.say(chatId, "assistant", said + searches, route = route, ms = ms, used = used)
        reaction?.let { store.sallyReacts(chatId, question, it) }
        val channel = store.chat(chatId).getString("channel")
        if (!nobody) goals?.forEach { jobs.add(it, Jobs.MIKA, channel, chatId, answerId, alwaysAsk = habits.alwaysAsk) }
        // The model only proposes. It starts by itself only when it looks
        // something up and nothing but your own words was near it.
        proposed.forEach { jobs.add(it, Jobs.MIKA, channel, chatId, answerId, checkWords = near || thought?.strange == true || strange(it, message), alwaysAsk = habits.alwaysAsk) }
        thought?.asked?.forEach { (tool, details) -> jobs.addCall(tool, details, channel, chatId, answerId) }

        send(
            json(
                "type" to "done", "answer" to said + searches, "message_id" to answerId, "conversation_id" to chatId,
                "route" to route, "elapsed_ms" to ms, "trace" to null, "user_message_id" to question, "reaction" to reaction,
                "used" to list(used),
            ),
        )
    }

    private class Stopped : Exception()

    private fun origin(one: Providers.One) = "model → ${one.model} (${Model.host(one.address)})"

    /** [asked]: tools that wait for your yes. [used]: tools that already looked something up. */
    private class Thought(
        val reply: Model.Reply, val jobs: List<String>, val reaction: String?,
        val asked: List<Pair<Connections.Tool, JSONObject>>, val used: List<String>, val strange: Boolean,
        /** What was searched on Google. */
        val queries: List<String>,
    )

    /**
     * Lets the model look things up in your services before it answers. Only
     * reading runs here. Everything else becomes a card that waits for you.
     */
    private fun think(
        one: Providers.One, chatId: String, context: Talk.Context, words: String, stopped: () -> Boolean, onText: (String) -> Unit, using: (String) -> Unit,
    ): Thought {
        val model = providers.model(one)
        // With one of Mika's results in view, the model gets no tools at all.
        val alone = context.reading
        val mine = if (alone || !habits.hands) emptyList() else hands.offered(words, habits.thrifty)
        val theirs = if (alone) emptyList() else connections.fitting(words)
        var tools = mine + theirs
        var own = context.tools + if (!alone && connections.count() > theirs.size) setOf(Model.Tool.FIND) else emptySet()
        val links = mutableSetOf<String>()
        val queries = mutableListOf<String>()
        val turns = context.turns.toMutableList()
        val jobs = mutableListOf<String>()
        val asked = mutableListOf<Pair<Connections.Tool, JSONObject>>()
        val used = mutableListOf<String>()
        var reaction: String? = null
        var seen: String? = null

        for (round in 1..ROUNDS) {
            if (round == ROUNDS) {
                own = emptySet()
                tools = emptyList()
            }
            val offers = tools.map { Model.Offer(it.id, "${it.serverName}: ${it.about.take(300)}", Mcp.simple(it.schema)) }
            val reply = try { model.talk(turns, own, offers, stopped, onText = onText) } catch (trouble: ModelTrouble) { providers.heard(one, trouble); throw trouble }
            providers.heard(one, null)
            reply.usage?.let { habits.spent(chatId, Model.host(one.address), one.model, it, parts(turns, own, offers)) }
            for (fact in reply.facts) if (seen == null && runCatching { habits.remember(fact) }.getOrDefault(false)) used += "$REMEMBERED$fact"
            reaction = reaction ?: reply.reaction
            jobs += reply.jobs
            val done = Thought(reply, jobs.distinct(), reaction, asked, used.distinct(), seen != null, queries.distinct())
            if (reply.stopped || reply.wants.isNotEmpty() || reply.uses.isEmpty()) return done

            var more = tools
            var looked = false
            val answers = reply.uses.map { use ->
                val tool = tools.firstOrNull { it.id == use.name }
                use to when {
                    use.name == Model.Tool.FIND.called -> {
                        looked = true
                        val fits = connections.fitting(use.details?.text("need").orEmpty())
                        more = mine + (more.filter { it.server != Hands.SERVER } + fits).distinctBy { it.id }.takeLast(MOST_TOOLS)
                        if (fits.isEmpty()) "No connected service has a tool for that." else "Now you can use: " + fits.joinToString { "${it.serverName}: ${it.title}" }
                    }
                    use.name == Model.Tool.OPEN.called -> {
                        looked = true
                        val name = use.details?.text("skill").orEmpty()
                        val text = skills.open(name, use.details?.text("file"))
                        if (text != null) used += "the skill $name"
                        text?.take(MOST_SKILL) ?: "There is no skill with that name."
                    }
                    use.name == Model.Tool.KEEP.called -> (if (seen == null) "Remembered." else "Not now.").also { looked = reply.text.isEmpty() }
                    tool == null -> "The app showed this to the user. Nothing has been done yet."
                    use.details == null -> "Those details weren't valid JSON. Nothing was done.".also { looked = true }
                    tool.server == Hands.SERVER && !habits.alwaysAsk && hands.runsNow(tool.name, use.details, words, links, seen, context.near) -> {
                        if (stopped()) "Stopped." else {
                            looked = true
                            using(tool.title)
                            val result = hands.use(tool.name, use.details, links, queries)
                            if (!result.wrong) used += tool.title
                            if (tool.name == "read_web_page" || tool.name == "search_web") seen = Hands.WEB
                            (if (result.wrong) "It didn't work. " else "") + "<result>\n" + result.text.take(MOST_RESULT).replace(Regex("</?result>"), "") + "\n</result>"
                        }
                    }
                    // One service's words mustn't send anything to another by themselves.
                    tool.server == Hands.SERVER || !tool.reads || habits.alwaysAsk || (seen != null && seen != tool.server) -> {
                        if (asked.size < 3) asked += tool to use.details
                        "It waits for the user, who sees it with a button to allow it. It has NOT run."
                    }
                    stopped() -> "Stopped."
                    else -> {
                        looked = true
                        seen = tool.server
                        used += "${tool.serverName}: ${tool.title}"
                        using("${tool.serverName}: ${tool.title}")
                        try {
                            val result = connections.use(tool.server, tool.name, use.details)
                            (if (result.wrong) "It didn't work. " else "") + "<result>\n" +
                                result.text.take(MOST_RESULT).replace(Regex("</?result>"), "") + "\n</result>"
                        } catch (trouble: LinkTrouble) {
                            "It didn't work: ${trouble.message}"
                        }
                    }
                }
            }
            // Only an emoji came, so ask once more for the words.
            val silent = reply.text.isEmpty() && jobs.isEmpty() && asked.isEmpty()
            if (!looked && !silent) return Thought(reply, jobs.distinct(), reaction, asked, used.distinct(), seen != null, queries.distinct())
            turns += Model.Turn("assistant", "", reply.raw)
            answers.forEach { (use, text) -> turns += Model.Turn("tool", "", json("role" to "tool", "tool_call_id" to use.id, "content" to text)) }
            tools = more
            own = own - Model.Tool.REACT - Model.Tool.KEEP
        }
        error("The last round always returns")
    }

    /** Roughly how many letters each kind of text takes up in one request. */
    private fun parts(turns: List<Model.Turn>, own: Set<Model.Tool>, offers: List<Model.Offer>) = json(
        "rules" to turns.first().text.length, "chat" to turns.drop(1).filter { it.raw == null }.sumOf { it.text.length },
        "tools" to own.sumOf { it.spec.length } + offers.sumOf { it.about.length + it.schema.toString().length },
        "results" to turns.mapNotNull { it.raw }.sumOf { it.toString().length },
    )

    /** A web or mail address that you didn't write yourself. */
    private fun strange(goal: String, message: String) =
        Regex("\\S+[.@]\\S*[a-zA-Z]{2,}\\S*").findAll(goal).any { it.value.trim('.', ',', '"', '\'') !in message }

    /** Only "/task …" or "start a task …" starts work, so a chat never does by accident. */
    private fun goals(message: String): List<String>? {
        val match = TASK.find(message) ?: return null
        return message.substring(match.range.last + 1).lines()
            .map { it.trim(' ', '\t', '-', '*', '•') }.filter { it.isNotEmpty() }.take(5)
    }

    /* ---------- the model services you gave Sally ---------- */

    private fun modelPage(method: String, id: String?, action: String?, data: JSONObject): JSONObject = when {
        id == null && method == "POST" -> providers.save(null, data)
        id == null && method == "PUT" -> providers.apply { switches = data.getBoolean("switch") }.page()
        id == null -> providers.page()
        id == "names" -> json("names" to list(providers.names(data)))
        id == "stop" -> json("ok" to true).also { providers.stop() }
        action == "test" -> providers.test(id)
        action == "use" -> providers.use(id)
        method == "PUT" -> providers.save(id, data)
        method == "DELETE" -> providers.remove(id)
        else -> throw Problem("Not found.", 404)
    }

    /* ---------- the voice that reads aloud ---------- */

    /** The Supertonic speaker to read with. Null: use the phone's own voice. */
    fun speaker(): String? = if (store.setting(VOICE) == SUPERTONIC && voices?.ready == true) {
        store.setting(SPEAKER) ?: VoicePack.SPEAKERS.first()
    } else {
        null
    }

    private fun speechPage(method: String, action: String?, data: JSONObject): JSONObject {
        val pack = voices ?: return json("can" to false)
        when {
            action == "download" && method == "POST" -> pack.download()
            method == "DELETE" -> pack.remove()
            method == "PUT" -> {
                data.text("chosen")?.let { store.setting(VOICE, if (it == SUPERTONIC) SUPERTONIC else null) }
                data.text("speaker")?.let { if (it in VoicePack.SPEAKERS) store.setting(SPEAKER, it) }
            }
        }
        return pack.now().put("can", true).put("chosen", store.setting(VOICE) ?: "phone")
            .put("speaker", store.setting(SPEAKER) ?: VoicePack.SPEAKERS.first()).put("speakers", list(VoicePack.SPEAKERS))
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
                    throw Problem("That looks like a model key, not Mika's Access token. It goes in Settings, under Model. I haven't sent it anywhere.")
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

    companion object {
        /** The names the app gives photos. */
        val PHOTO = Regex("[0-9a-f-]{36}\\.jpg")

        private const val PORT = "mika_port"
        private const val VOICE = "voice"
        private const val SPEAKER = "speaker"
        private const val SUPERTONIC = "supertonic"
        private val NOW: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd, HH:mm (EEEE)", Locale.ENGLISH)
        private const val ROUNDS = 6
        private const val MOST_TOOLS = 16
        private const val MOST_RESULT = 12_000
        private const val REMEMBERED = "remembered: "
        private const val INSTEAD = "instead of: "
        private const val MOST_SKILL = 24_000
        private const val NO_MODEL = "I can't chat yet: I have no AI model. "
        private val TASK = Regex(
            "^\\s*(?:/tasks?\\b|(?:please\\s+)?start\\s+(?:a|this|these)\\s+tasks?\\b(?:\\s+to\\b)?)\\s*:?\\s*",
            RegexOption.IGNORE_CASE,
        )
    }
}
