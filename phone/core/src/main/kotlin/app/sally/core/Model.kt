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

    class Turn(val role: String, val text: String)

    /** [jobs]: what the model proposes to hand to Mika. [wants]: results it would need to read. [reaction]: an emoji for your message. */
    class Reply(val text: String, val jobs: List<String>, val wants: List<Int>, val reaction: String?, val stopped: Boolean)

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
    }

    /** The models this key can use, or an empty list when the service doesn't say. */
    fun names(): List<String> = open("models", null) { line ->
        if (line.responseCode == 400 && badKey(line)) throw trouble(401)
        if (line.responseCode in setOf(400, 404, 405, 501)) return@open emptyList()
        if (line.responseCode != 200) throw trouble(line.responseCode)
        val all = runCatching { JSONObject(line.inputStream.readBytes().decodeToString()).getJSONArray("data") }.getOrNull()
        all?.objects()?.mapNotNull { it.text("id")?.removePrefix("models/") }?.sorted().orEmpty()
    }

    fun talk(turns: List<Turn>, tools: Set<Tool>, stopped: () -> Boolean = { false }, onText: (String) -> Unit): Reply {
        val body = json(
            "model" to name, "stream" to true,
            "messages" to list(turns.map { json("role" to it.role, "content" to it.text) }),
        )
        if (tools.isNotEmpty()) body.put("tools", list(tools.map { JSONObject(it.spec) }))

        return open("chat/completions", body) { line ->
            val wrongKey = line.responseCode == 400 && badKey(line)
            if (line.responseCode == 400 && tools.isNotEmpty() && !wrongKey) {
                // Some models can't use tools. They can still talk.
                line.disconnect()
                return@open talk(turns, emptySet(), stopped, onText)
            }
            if (line.responseCode != 200) throw trouble(if (wrongKey) 401 else line.responseCode)
            if (line.contentType.orEmpty().contains("json")) whole(line, tools, onText) else stream(line, tools, stopped, onText)
        }
    }

    /** A service that ignores "stream" sends one plain answer. */
    private fun whole(line: HttpURLConnection, tools: Set<Tool>, onText: (String) -> Unit): Reply {
        val message = runCatching {
            JSONObject(line.inputStream.readBytes().decodeToString()).getJSONArray("choices").getJSONObject(0).getJSONObject("message")
        }.getOrElse { throw ModelTrouble(ODD) }
        val text = withoutThoughts(message.text("content").orEmpty()).trim()
        if (text.isNotEmpty()) onText(text)
        val calls = message.optJSONArray("tool_calls")?.objects().orEmpty().map { it.getJSONObject("function") }
        return reply(text, tools, calls.map { it.text("name").orEmpty() to it.text("arguments").orEmpty() })
    }

    private fun stream(line: HttpURLConnection, tools: Set<Tool>, stopped: () -> Boolean, onText: (String) -> Unit): Reply {
        val said = StringBuilder()
        var shown = 0
        val calls = sortedMapOf<Int, Pair<StringBuilder, StringBuilder>>()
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
                val choice = part.optJSONArray("choices")?.optJSONObject(0) ?: continue
                if (choice.text("finish_reason") != null) ended = true
                val delta = choice.optJSONObject("delta") ?: continue

                delta.text("content")?.let { said.append(it) }
                val visible = withoutThoughts(said.toString())
                if (visible.length > shown) {
                    onText(visible.substring(shown))
                    shown = visible.length
                }
                delta.optJSONArray("tool_calls")?.objects()?.forEachIndexed { at, call ->
                    val (called, arguments) = calls.getOrPut(call.optInt("index", at)) { StringBuilder() to StringBuilder() }
                    val function = call.optJSONObject("function") ?: return@forEachIndexed
                    function.text("name")?.let { if (called.isEmpty()) called.append(it) }
                    function.text("arguments")?.let { arguments.append(it) }
                }
                if (said.length > MAX_TEXT) break
            }
        }
        val text = withoutThoughts(said.toString()).trim()
        // A job from half an answer may be half a job.
        if (!ended && text.isEmpty()) throw ModelTrouble("The connection to the model dropped. Try again.")
        return reply(text, tools, if (ended) calls.values.map { it.first.toString() to it.second.toString() } else emptyList())
    }

    /** A call that wasn't offered counts for nothing, whatever the model was told to do. */
    private fun reply(text: String, tools: Set<Tool>, calls: List<Pair<String, String>>): Reply {
        fun of(tool: Tool) = calls.filter { tool in tools && it.first == tool.called }.mapNotNull { (_, arguments) ->
            runCatching { JSONObject(arguments).text(tool.field) }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct().take(3)
        return Reply(text, of(Tool.JOB), of(Tool.RESULT).mapNotNull { it.toIntOrNull() }, of(Tool.REACT).firstOrNull(::isEmoji), stopped = false)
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
        val words = line.errorStream.use { it.readNBytes(4_000) }.decodeToString().lowercase()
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
