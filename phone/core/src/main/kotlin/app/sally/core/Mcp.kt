package app.sally.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64

/** Why a connection didn't work, in Sally's own words. */
sealed class LinkTrouble(message: String) : Exception(message) {
    /** The service wants you to sign in. [challenge] is its WWW-Authenticate line. */
    class SignIn(val challenge: String?, message: String) : LinkTrouble(message)
    class Failed(message: String) : LinkTrouble(message)

    /** The line broke after the call went out, so it may have worked. */
    class Lost(message: String) : LinkTrouble(message)
}

/**
 * Talks to one remote MCP server over HTTPS (modelcontextprotocol.io).
 *
 * Since 2026-07-28 each request stands on its own. Older servers want a
 * handshake first, so a server that doesn't know the new form gets the old one.
 * The official Kotlin SDK does the same, but brings Ktor and more with it; this
 * app only lists tools and calls them.
 */
class Mcp(private val address: String, private val name: String, private val key: () -> String?) {
    class Tool(val name: String, val title: String?, val about: String, val schema: JSONObject, val hints: JSONObject)
    class Result(val text: String, val wrong: Boolean)

    private class Old(val version: String, val session: String?)

    // Which form this server speaks. Null until the first answer.
    @Volatile private var old: Old? = null
    private var count = 0

    fun tools(): List<Tool> {
        val found = mutableListOf<Tool>()
        var next: String? = null
        for (page in 1..10) {
            val part = ask("tools/list", if (next == null) json() else json("cursor" to next))
            for (tool in part.optJSONArray("tools")?.objects().orEmpty()) {
                val called = tool.text("name")?.takeIf { it.isNotBlank() && it.length <= 200 } ?: continue
                found += Tool(
                    called, (tool.text("title") ?: tool.optJSONObject("annotations")?.text("title"))?.take(80),
                    tool.text("description").orEmpty().take(1_000), tool.optJSONObject("inputSchema") ?: json("type" to "object"),
                    tool.optJSONObject("annotations") ?: JSONObject(),
                )
            }
            next = part.text("nextCursor") ?: break
        }
        return found.distinctBy { it.name }.take(MOST_TOOLS)
    }

    fun call(tool: String, arguments: JSONObject, schema: JSONObject): Result {
        val answer = ask("tools/call", json("name" to tool, "arguments" to arguments), headers(schema, arguments))
        if (answer.text("resultType") == "input_required") {
            throw LinkTrouble.Failed("$name asked for more details in a form that Sally can't show yet. Nothing was finished.")
        }
        val parts = answer.optJSONArray("content")?.objects().orEmpty().map { part ->
            when (part.text("type")) {
                "text" -> part.text("text").orEmpty()
                "resource" -> part.optJSONObject("resource")?.text("text") ?: "[A file]"
                "resource_link" -> "[${part.text("name") ?: "A file"}](${part.text("uri")})"
                "image" -> "[A picture]"
                "audio" -> "[A sound]"
                else -> ""
            }
        }
        val text = parts.filter { it.isNotBlank() }.joinToString("\n\n")
            .ifEmpty { if (answer.isNull("structuredContent")) "" else answer.get("structuredContent").toString() }
        return Result(text.take(MOST_TEXT), answer.optBoolean("isError"))
    }

    /* ---------- one request ---------- */

    private fun ask(method: String, params: JSONObject, more: Map<String, String> = emptyMap()): JSONObject {
        old?.let { known ->
            val (status, answer) = send(method, params, more, known)
            // It forgot the session, so start a new one, once.
            if (status != 404 || known.session == null) return result(status, answer)
            return result(send(method, params, more, handshake()))
        }
        val (status, answer) = send(method, params, more, null)
        val code = answer?.optJSONObject("error")?.optInt("code")
        if (answer?.has("result") == true || code in NEW_ERRORS || status == 429 || status >= 500) return result(status, answer)
        return result(send(method, params, more, handshake()))
    }

    private fun handshake(): Old {
        val hello = json("protocolVersion" to OLD, "capabilities" to JSONObject(), "clientInfo" to ME)
        var session: String? = null
        val (status, answer) = send("initialize", hello, emptyMap(), Old(OLD, null)) { session = it.getHeaderField("Mcp-Session-Id") }
        val agreed = Old(result(status, answer).text("protocolVersion") ?: OLD, session)
        send("notifications/initialized", null, emptyMap(), agreed)
        old = agreed
        return agreed
    }

    private fun result(got: Pair<Int, JSONObject?>) = result(got.first, got.second)

    private fun result(status: Int, answer: JSONObject?): JSONObject {
        answer?.optJSONObject("result")?.let { return it }
        val code = answer?.optJSONObject("error")?.optInt("code")
        throw LinkTrouble.Failed(
            when {
                code == -32602 -> "$name didn't accept those details."
                code == -32022 -> "$name needs a newer Sally."
                code != null -> "$name answered with an error ($code)."
                status == 404 || status == 405 -> "There is no MCP server at that address."
                status == 429 -> "$name says it's too much right now. Wait a little, then try again."
                status >= 500 -> "$name has a problem right now. Try again later."
                status in 300..399 -> "That address points somewhere else, so I stopped. Check it with the service's own page."
                else -> "$name gave an answer that isn't MCP."
            },
        )
    }

    private fun send(
        method: String, params: JSONObject?, more: Map<String, String>, form: Old?, seen: (HttpURLConnection) -> Unit = {},
    ): Pair<Int, JSONObject?> {
        val telling = method.startsWith("notifications/")
        val id = synchronized(this) { ++count }
        val body = json("jsonrpc" to "2.0", "method" to method)
        if (!telling) body.put("id", id)
        if (params != null) {
            val whole = JSONObject(params.toString())
            if (form == null) {
                whole.put(
                    "_meta",
                    json(
                        "io.modelcontextprotocol/protocolVersion" to NEW, "io.modelcontextprotocol/clientInfo" to ME,
                        "io.modelcontextprotocol/clientCapabilities" to JSONObject(),
                    ),
                )
            }
            body.put("params", whole)
        }

        val line = URL(address).openConnection() as HttpURLConnection
        var sent = false
        try {
            line.instanceFollowRedirects = false
            line.connectTimeout = 15_000
            line.readTimeout = 60_000
            line.requestMethod = "POST"
            line.doOutput = true
            line.setRequestProperty("Content-Type", "application/json")
            line.setRequestProperty("Accept", "application/json, text/event-stream")
            line.setRequestProperty("User-Agent", "Sally")
            line.setRequestProperty("MCP-Protocol-Version", form?.version ?: NEW)
            if (form == null) {
                line.setRequestProperty("Mcp-Method", method)
                if (method == "tools/call") line.setRequestProperty("Mcp-Name", plain(params!!.getString("name")))
                more.forEach { (header, value) -> line.setRequestProperty(header, value) }
            }
            form?.session?.let { line.setRequestProperty("Mcp-Session-Id", it) }
            key()?.let { line.setRequestProperty("Authorization", "Bearer $it") }
            val bytes = body.toString().toByteArray()
            line.setFixedLengthStreamingMode(bytes.size)
            line.outputStream.use {
                sent = true
                it.write(bytes)
            }
            val status = line.responseCode
            seen(line)
            if (status == 401) throw LinkTrouble.SignIn(line.getHeaderField("WWW-Authenticate"), "$name wants you to sign in.")
            if (status == 403) throw LinkTrouble.Failed("$name doesn't allow that for you, or for apps like Sally.")
            if (telling) return status to null
            return status to read(line, status, id)
        } catch (error: IOException) {
            val why = "I can't reach $name. Check your internet connection, then try again."
            throw if (sent && method == "tools/call") LinkTrouble.Lost("I lost the connection to $name, so I don't know whether it worked. Check there before you try again.")
            else LinkTrouble.Failed(why)
        } finally {
            line.disconnect()
        }
    }

    private fun read(line: HttpURLConnection, status: Int, id: Int): JSONObject? {
        val stream = (if (status >= 400) line.errorStream else line.inputStream) ?: return null
        val reader = stream.bufferedReader()
        if (!line.contentType.orEmpty().startsWith("text/event-stream")) {
            return runCatching { JSONObject(reader.limited()) }.getOrNull()
        }
        // News about the call can come first. Only the answer to this request counts.
        var data = StringBuilder()
        var size = 0
        while (true) {
            val text = reader.readLine() ?: return null
            size += text.length
            if (size > MOST_ANSWER) throw LinkTrouble.Failed("$name sent more than Sally can take.")
            if (text.startsWith("data:")) data.append(text.removePrefix("data:").removePrefix(" ")).append('\n')
            if (text.isNotEmpty() || data.isEmpty()) continue
            val message = runCatching { JSONObject(data.toString()) }.getOrNull()
            data = StringBuilder()
            if (message != null && message.text("id") == id.toString() && (message.has("result") || message.has("error"))) return message
        }
    }

    private fun BufferedReader.limited(): String {
        val text = StringBuilder()
        val part = CharArray(8_192)
        while (true) {
            val got = read(part)
            if (got < 0) return text.toString()
            text.appendRange(part, 0, got)
            if (text.length > MOST_ANSWER) throw LinkTrouble.Failed("$name sent more than Sally can take.")
        }
    }

    companion object {
        const val NEW = "2026-07-28"
        private const val OLD = "2025-11-25"
        private const val MOST_TOOLS = 200
        private const val MOST_TEXT = 40_000
        private const val MOST_ANSWER = 4_000_000
        private val NEW_ERRORS = setOf(-32020, -32021, -32022)
        private val ME get() = json("name" to "Sally", "version" to "1")

        /** Details that a server wants to see in the headers too. */
        private fun headers(schema: JSONObject, values: JSONObject): Map<String, String> {
            val found = mutableMapOf<String, String>()
            val fields = schema.optJSONObject("properties") ?: return found
            for (field in fields.keys()) {
                val about = fields.optJSONObject(field) ?: continue
                val value = values.opt(field) ?: continue
                val header = about.text("x-mcp-header")
                if (header != null && Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+").matches(header) && (value is String || value is Boolean || value is Int || value is Long)) {
                    found["Mcp-Param-$header"] = plain(value.toString())
                } else if (value is JSONObject) {
                    found += headers(about, value)
                }
            }
            return found
        }

        private fun plain(value: String): String {
            val safe = value.all { it.code in 0x20..0x7E } && value == value.trim() && !(value.startsWith("=?base64?") && value.endsWith("?="))
            return if (safe) value else "=?base64?${Base64.getEncoder().encodeToString(value.toByteArray())}?="
        }

        /**
         * A schema with only the parts that every model service takes: some
         * refuse a request for one word they don't know.
         */
        fun simple(schema: JSONObject, whole: JSONObject = schema, depth: Int = 0): JSONObject {
            if (depth > 6) return json("type" to "string")
            schema.text("\$ref")?.let { ref ->
                var at: Any? = whole
                ref.removePrefix("#/").split("/").forEach { at = (at as? JSONObject)?.opt(it) }
                return (at as? JSONObject)?.let { simple(it, whole, depth + 1) } ?: json("type" to "string")
            }
            for (choice in listOf("anyOf", "oneOf", "allOf")) {
                val real = schema.optJSONArray(choice)?.let { all -> (0 until all.length()).mapNotNull { all.optJSONObject(it) } }
                    ?.firstOrNull { it.text("type") != "null" } ?: continue
                if (!schema.has("properties")) return simple(real, whole, depth + 1).also { it.about(schema) }
            }
            val kinds = schema.optJSONArray("type")
            val kind = if (kinds == null) schema.text("type") else (0 until kinds.length()).map { kinds.getString(it) }.firstOrNull { it != "null" }
            val clean = json("type" to (kind ?: if (schema.has("properties")) "object" else "string"))
            clean.about(schema)
            schema.optJSONArray("enum")?.let { all ->
                val words = (0 until all.length()).mapNotNull { all.opt(it) as? String }
                if (words.isNotEmpty()) clean.put("enum", list(words))
            }
            if (clean.text("type") == "array") clean.put("items", simple(schema.optJSONObject("items") ?: json("type" to "string"), whole, depth + 1))
            if (clean.text("type") == "object") {
                val fields = schema.optJSONObject("properties") ?: JSONObject()
                val kept = JSONObject()
                for (field in fields.keys()) fields.optJSONObject(field)?.let { kept.put(field, simple(it, whole, depth + 1)) }
                clean.put("properties", kept)
                val needed = schema.optJSONArray("required") ?: JSONArray()
                val real = (0 until needed.length()).map { needed.optString(it) }.filter { kept.has(it) }
                if (real.isNotEmpty()) clean.put("required", list(real))
            }
            return clean
        }

        private fun JSONObject.about(from: JSONObject) {
            from.text("description")?.let { put("description", it.take(300)) }
        }
    }
}
