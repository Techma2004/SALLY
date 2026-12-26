package app.sally.core

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Why the model couldn't answer. The service's own words stay out: they can repeat part of the key. */
class ModelTrouble(message: String) : Exception(message)

/**
 * The online model Sally talks with, in the common "chat completions" form.
 *
 * It only ever writes: an answer, or a job it proposes. Whether a job may start
 * is decided somewhere else, by plain rules and by you.
 */
class Model(private val address: String, private val name: String, private val key: String) {

    /** [raw]: a message to send as it is, such as the model's own request for a tool. */
    class Turn(val role: String, val text: String, val raw: JSONObject? = null)

    /** A tool of a connected service. */
    class Offer(val name: String, val about: String, val schema: JSONObject)

    /** One request for a tool. [details] is null when they can't be read. */
    class Use(val id: String, val name: String, val details: JSONObject?)

    /** [jobs]: what the model proposes to hand to Mika. [wants]: results it would need to read. [reaction]: an emoji for your message. */
    class Reply(
        val text: String, val jobs: List<String>, val wants: List<Int>, val reaction: String?, val stopped: Boolean,
        /** Everything it asked for, and the message to send back with the answers. */
        val uses: List<Use> = emptyList(), val raw: JSONObject? = null,
        /** Facts to remember about you. */
        val facts: List<String> = emptyList(),
    ) {
        var usage: Usage? = null
    }

    /** Tokens of one request. [guessed]: the service didn't say, so it's counted from the letters. */
    class Usage(val sent: Int, val got: Int, val cached: Int, val guessed: Boolean)

    /** What the model may ask of Sally. Neither does anything by itself. */
    enum class Tool(val called: String, val field: String, val spec: String) {
        JOB(
            "give_mika_a_job", "job",
            """{"type":"function","function":{"name":"give_mika_a_job",
            "description":"Propose a job for Mika, the assistant that can use this phone: search the web, read pages, find files, open apps, send messages. The user sees the job and may have to allow it.",
            "parameters":{"type":"object","properties":{"job":{"type":"string",
            "description":"The whole job in one or two plain sentences, with every name, place and date it needs. Only what the user asked for."}},
            "required":["job"]}}}""",
        ),
        RESULT(
            "ask_to_read_result", "number",
            """{"type":"function","function":{"name":"ask_to_read_result",
            "description":"Ask the user for permission to read the result of one of Mika's finished jobs. Only when their question can't be answered without it.",
            "parameters":{"type":"object","properties":{"number":{"type":"integer","description":"The number of the job."}},
            "required":["number"]}}}""",
        ),
        REACT(
            "react_to_message", "emoji",
            """{"type":"function","function":{"name":"react_to_message",
            "description":"Put one emoji on the user's last message, as people do in a chat. Use it now and then, when it fits. Always write your answer as well.",
            "parameters":{"type":"object","properties":{"emoji":{"type":"string","description":"One emoji."}},
            "required":["emoji"]}}}""",
        ),
        KEEP(
            "remember", "fact",
            """{"type":"function","function":{"name":"remember",
            "description":"Remember one lasting fact or wish of the user, only when they ask you to remember it.",
            "parameters":{"type":"object","properties":{"fact":{"type":"string","description":"One short sentence about the user, complete by itself."}},
            "required":["fact"]}}}""",
        ),
        OPEN(
            "open_skill", "skill",
            """{"type":"function","function":{"name":"open_skill",
            "description":"Read one of the user's skills before you do that kind of work.",
            "parameters":{"type":"object","properties":{"skill":{"type":"string","description":"Its exact name."},
            "file":{"type":"string","description":"One of its other files. Leave it out for the skill itself."}},
            "required":["skill"]}}}""",
        ),
        FIND(
            "look_for_tools", "need",
            """{"type":"function","function":{"name":"look_for_tools",
            "description":"Find tools of the user's connected services that you don't see yet. Say in a few words what you need.",
            "parameters":{"type":"object","properties":{"need":{"type":"string","description":"For example: create a task in Todoist."}},
            "required":["need"]}}}""",
        ),
    }

    /** The models this key can use, or an empty list when the service doesn't say. */
    fun names(): List<String> = open("models", null) { line ->
        if (line.responseCode == 400 && badKey(line)) throw trouble(401)
        if (line.responseCode in setOf(400, 404, 405, 501)) return@open emptyList()
        if (line.responseCode != 200) throw trouble(line.responseCode)
        val all = runCatching { JSONObject(line.inputStream.readBytes().decodeToString()).getJSONArray("data") }.getOrNull()
        all?.objects()?.mapNotNull { it.text("id")?.removePrefix("models/") }?.sorted().orEmpty()
    }

    fun talk(
        turns: List<Turn>, tools: Set<Tool>, offers: List<Offer> = emptyList(), stopped: () -> Boolean = { false }, counting: Boolean = true,
        onText: (String) -> Unit,
    ): Reply {
        val body = json(
            "model" to name, "stream" to true,
            "messages" to list(turns.map { it.raw ?: json("role" to it.role, "content" to it.text) }),
        )
        // Without this most services don't say what an answer cost.
        if (counting) body.put("stream_options", json("include_usage" to true))
        val known = tools.map { JSONObject(it.spec) } + offers.map {
            json("type" to "function", "function" to json("name" to it.name, "description" to it.about, "parameters" to it.schema))
        }
        if (known.isNotEmpty()) body.put("tools", list(known))

        return open("chat/completions", body) { line ->
            val wrongKey = line.responseCode == 400 && badKey(line)
            if (line.responseCode in setOf(400, 422) && counting && !wrongKey) {
                // It may not know that wish. Ask again without it.
                line.disconnect()
                return@open talk(turns, tools, offers, stopped, counting = false, onText = onText)
            }
            if (line.responseCode in setOf(400, 422) && known.isNotEmpty() && !wrongKey && turns.none { it.raw != null }) {
                // Some models can't use tools. They can still talk.
                line.disconnect()
                return@open talk(turns, emptySet(), emptyList(), stopped, counting = false, onText = onText)
            }
            if (line.responseCode != 200) throw trouble(if (wrongKey) 401 else line.responseCode)
            val reply = if (line.contentType.orEmpty().contains("json")) whole(line, tools, offers, onText) else stream(line, tools, offers, stopped, onText)
            // About four letters to a token.
            if (reply.usage == null) reply.usage = Usage(body.toString().length / 4, (reply.text.length + (reply.raw?.toString()?.length ?: 0)) / 4, 0, guessed = true)
            reply
        }
    }

    /** A service that ignores "stream" sends one plain answer. */
    private fun whole(line: HttpURLConnection, tools: Set<Tool>, offers: List<Offer>, onText: (String) -> Unit): Reply {
        val answer = runCatching { JSONObject(line.inputStream.readBytes().decodeToString()) }.getOrElse { throw ModelTrouble(ODD) }
        val message = runCatching { answer.getJSONArray("choices").getJSONObject(0).getJSONObject("message") }.getOrElse { throw ModelTrouble(ODD) }
        val text = withoutThoughts(message.text("content").orEmpty()).trim()
        if (text.isNotEmpty()) onText(text)
        return reply(text, tools, offers, message.optJSONArray("tool_calls")?.objects().orEmpty(), message.text("reasoning_content")).also { it.usage = usage(answer) }
    }

    private fun stream(line: HttpURLConnection, tools: Set<Tool>, offers: List<Offer>, stopped: () -> Boolean, onText: (String) -> Unit): Reply {
        val said = StringBuilder()
        var cost: Usage? = null
        var shown = 0
        val calls = sortedMapOf<Int, JSONObject>()
        val thoughts = StringBuilder()
        var ended = false

        line.inputStream.bufferedReader().use { reader ->
            while (true) {
                if (stopped()) return Reply(withoutThoughts(said.toString()).trim(), emptyList(), emptyList(), null, stopped = true)
                val event = try { reader.readLine() } catch (error: IOException) { null } ?: break
                if (!event.startsWith("data:")) continue
                val data = event.removePrefix("data:").trim()
                if (data == "[DONE]") {
                    ended = true
                    break
                }
                val part = runCatching { JSONObject(data) }.getOrNull() ?: continue
                if (part.has("error") && !part.isNull("error")) throw ModelTrouble("The model service stopped with an error. Try again.")
                usage(part)?.let { cost = it } // It's a running total, so the last one counts.
                val choice = part.optJSONArray("choices")?.optJSONObject(0) ?: continue
                if (choice.text("finish_reason") != null) ended = true
                val delta = choice.optJSONObject("delta") ?: continue

                delta.text("content")?.let { said.append(it) }
                delta.text("reasoning_content")?.let { thoughts.append(it) }
                val visible = withoutThoughts(said.toString())
                if (visible.length > shown) {
                    onText(visible.substring(shown))
                    shown = visible.length
                }
                delta.optJSONArray("tool_calls")?.objects()?.forEachIndexed { at, call ->
                    val whole = calls.getOrPut(call.optInt("index", at)) { json("type" to "function", "function" to json("name" to "", "arguments" to "")) }
                    // Gemini signs its requests here, and wants that back.
                    for (field in listOf("id", "extra_content")) if (!call.isNull(field) && call.get(field) != "") whole.put(field, call.get(field))
                    val function = call.optJSONObject("function") ?: return@forEachIndexed
                    val sofar = whole.getJSONObject("function")
                    function.text("name")?.let { if (sofar.getString("name").isEmpty()) sofar.put("name", it) }
                    function.text("arguments")?.let { sofar.put("arguments", sofar.getString("arguments") + it) }
                }
                if (said.length > MAX_TEXT) break
            }
        }
        val text = withoutThoughts(said.toString()).trim()
        // A job from half an answer may be half a job.
        if (!ended && text.isEmpty()) throw ModelTrouble("The connection to the model dropped. Try again.")
        return reply(text, tools, offers, if (ended) calls.values.toList() else emptyList(), thoughts.toString().ifEmpty { null }).also { it.usage = cost }
    }

    private fun usage(part: JSONObject): Usage? {
        val said = part.optJSONObject("usage") ?: return null
        val sent = said.optInt("prompt_tokens")
        // Thinking counts too. Some services only add it to the total.
        val got = maxOf(said.optInt("completion_tokens"), said.optInt("total_tokens") - sent)
        if (sent + got == 0) return null
        return Usage(sent, got, said.optJSONObject("prompt_tokens_details")?.optInt("cached_tokens") ?: said.optInt("prompt_cache_hit_tokens"), guessed = false)
    }

    /** A call that wasn't offered counts for nothing, whatever the model was told to do. */
    private fun reply(text: String, tools: Set<Tool>, offers: List<Offer>, calls: List<JSONObject>, thoughts: String?): Reply {
        val offered = tools.map { it.called } + offers.map { it.name }
        val real = calls.filter { it.optJSONObject("function")?.text("name") in offered }.take(6)
        val uses = real.mapIndexed { at, call ->
            if (call.isNull("id")) call.put("id", "call_$at")
            if (call.isNull("type")) call.put("type", "function")
            val function = call.getJSONObject("function")
            if (function.text("arguments").isNullOrBlank()) function.put("arguments", "{}")
            Use(call.getString("id"), function.getString("name"), runCatching { JSONObject(function.getString("arguments")) }.getOrNull())
        }
        fun of(tool: Tool) = uses.filter { it.name == tool.called }
            .mapNotNull { it.details?.text(tool.field)?.trim()?.takeIf(String::isNotEmpty) }.distinct().take(3)
        val raw = if (real.isEmpty()) null else json("role" to "assistant", "content" to text.ifEmpty { null }, "tool_calls" to list(real))
        thoughts?.let { raw?.put("reasoning_content", it) }
        return Reply(text, of(Tool.JOB), of(Tool.RESULT).mapNotNull { it.toIntOrNull() }, of(Tool.REACT).firstOrNull(::isEmoji), stopped = false, uses, raw, of(Tool.KEEP))
    }

    /** Some models write their thinking into the answer, between these marks. */
    private fun withoutThoughts(text: String): String {
        val start = text.trimStart()
        if (!start.startsWith("<think>")) return if ("<think>".startsWith(start) && start.isNotEmpty()) "" else text
        return text.substringAfter("</think>", "").trimStart()
    }

    private fun <T> open(path: String, body: JSONObject?, work: (HttpURLConnection) -> T): T {
        val line = URL("$address/$path").openConnection() as HttpURLConnection
        try {
            // The key goes to the address you chose and nowhere else.
            line.instanceFollowRedirects = false
            line.connectTimeout = 15_000
            line.readTimeout = 120_000
            line.setRequestProperty("Authorization", "Bearer $key")
            line.setRequestProperty("User-Agent", "Sally")
            if (body == null && host(address) == "api.anthropic.com") {
                // Its list of models only takes the key this way.
                line.setRequestProperty("x-api-key", key)
                line.setRequestProperty("anthropic-version", "2023-06-01")
            }
            line.setRequestProperty("Accept", if (body == null) "application/json" else "text/event-stream, application/json")
            if (body != null) {
                val bytes = body.toString().toByteArray()
                line.doOutput = true
                line.setRequestProperty("Content-Type", "application/json")
                line.setFixedLengthStreamingMode(bytes.size)
                line.outputStream.use { it.write(bytes) }
            }
            line.responseCode
            return work(line)
        } catch (error: IOException) {
            throw ModelTrouble("I can't reach the model at ${host(address)}. Check your internet connection, then try again.")
        } finally {
            line.disconnect()
        }
    }

    /** Gemini answers 400 for a wrong key. Its text is only looked at, never shown. */
    private fun badKey(line: HttpURLConnection) = runCatching {
        val words = line.errorStream.use { it.start(4_000) }.lowercase()
        "api key" in words || "api_key" in words
    }.getOrDefault(false)

    private fun trouble(status: Int) = ModelTrouble(
        when (status) {
            401, 403 -> "${host(address)} didn't accept your model key. Check it in Settings, under Sally's model."
            400 -> "${host(address)} refused that. Check the model's name in Settings, under Sally's model."
            402 -> "Your account at ${host(address)} has no credit left."
            404 -> "${host(address)} doesn't know the model \"$name\". Choose another in Settings, under Sally's model."
            413 -> "That was too long for the model. Start a new chat, or write less."
            429 -> "${host(address)} says it's too much right now, or your limit is used up. Wait a little, then try again."
            in 300..399 -> "That address points somewhere else, so I didn't send your key on. Check it in Settings, under Sally's model."
            in 500..599 -> "${host(address)} has a problem right now. Try again later."
            else -> "$ODD ($status)"
        },
    )

    companion object {
        private const val MAX_TEXT = 200_000
        private const val ODD = "The model service gave an answer I can't use."

        fun host(address: String): String = runCatching { URI(address).host }.getOrNull().orEmpty()

        /** An address that's safe to send a key to, without a slash at the end. Null when it isn't one. */
        fun address(typed: String): String? {
            val text = typed.trim().trimEnd('/').removeSuffix("/chat/completions")
            val uri = runCatching { URI(if ("://" in text) text else "https://$text") }.getOrNull() ?: return null
            val here = uri.host == "127.0.0.1"
            if (uri.host.isNullOrEmpty() || uri.userInfo != null || uri.query != null || uri.fragment != null) return null
            // Plain http only for a model that runs on this same phone.
            if (uri.scheme != "https" && !(uri.scheme == "http" && here)) return null
            if (!here && '.' !in uri.host) return null
            return uri.toString()
        }

        /** One emoji, and no words. */
        fun isEmoji(text: String) = text.length <= 16 && text.codePointCount(0, text.length) <= 10 &&
            text.none { it.isLetter() || it.isWhitespace() } && text.any { it.code >= 0x203C }

        /** Mika's Access token: 43 letters and digits, with none of the usual starts of a model key. */
        fun looksLikeMika(key: String) = Regex("[A-Za-z0-9_-]{43}").matches(key) && !looksLikeModel(key)

        fun looksLikeModel(key: String) = listOf("sk-", "gsk_", "AIza", "xai-", "pplx-", "nvapi-", "hf_").any { key.startsWith(it) }
    }
}
