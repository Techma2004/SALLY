package app.sally.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.net.URLEncoder
import java.util.Base64

/** Why a worker couldn't be asked, in words for the person. */
sealed class WorkerTrouble(message: String) : Exception(message) {
    /** It said no, so nothing happened. */
    class Refused(message: String) : WorkerTrouble(message)

    /** It didn't take Sally's key. Asking again soon would only lock the door. */
    class KeyRefused(message: String) : WorkerTrouble(message)

    /** No answer came. [maybeArrived]: the request may still have got there. */
    class Unreachable(message: String, val maybeArrived: Boolean) : WorkerTrouble(message)

    /** It doesn't have this job. */
    class NoSuchJob(message: String) : WorkerTrouble(message)
}

/** Something a job waits for. */
data class Ask(
    val id: String,
    /** "start": may it begin? "question": the worker asks you. "phone": yours to finish on the phone. */
    val kind: String,
    val title: String,
    /** The worker's or your own words, shown as a quote. */
    val quote: String? = null,
    val effect: String? = null,
    val options: List<String> = emptyList(),
) {
    fun toJson() = json(
        "id" to id, "kind" to kind, "title" to title, "quote" to quote, "effect" to effect, "options" to list(options),
    )

    companion object {
        fun of(text: String?): Ask? = text?.let { JSONObject(it) }?.let { ask ->
            val options = ask.getJSONArray("options")
            Ask(
                ask.getString("id"), ask.getString("kind"), ask.getString("title"), ask.text("quote"),
                ask.text("effect"), (0 until options.length()).map { options.getString(it) },
            )
        }
    }
}

/** What a worker says about a job right now. */
data class Look(
    val state: State,
    val step: String? = null,
    /** How many times the worker has asked its own model what to do next. */
    val round: Int = 0,
    val ask: Ask? = null,
    val result: String? = null,
    val error: String? = null,
    val files: List<MadeFile> = emptyList(),
) {
    enum class State { WORKING, ASKING, DONE, FAILED, STOPPED }
}

/**
 * Mika's own task API, version 1, on this same phone.
 *
 * The address is always this phone (127.0.0.1): only the port can change, so
 * the key can't be sent anywhere else. A job's ID is made here before it's
 * sent. Mika keeps it, so after a lost answer Sally asks about that ID.
 */
class Mika(private val port: Int, private val key: () -> String?, private val timeoutMs: Int = 10_000) {

    data class Phone(val version: String, val abilities: Set<String>)

    fun check(): Phone {
        val answer = call("GET", "")
        if (answer.optInt("api_version") != 1 || !answer.has("capabilities")) {
            throw WorkerTrouble.Refused("Something answered on port $port, but it isn't Mika's task API.")
        }
        val abilities = answer.getJSONArray("capabilities")
        return Phone(
            answer.text("server_version") ?: "unknown",
            (0 until abilities.length()).map { abilities.getString(it) }.toSet(),
        ).also {
            if ("task_recovery" !in it.abilities) {
                throw WorkerTrouble.Refused(
                    "This Mika is too old: it can't look a job up again after a lost connection. Update Mika first."
                )
            }
        }
    }

    fun start(id: String, text: String) {
        call("POST", "/tasks", json("goal" to text, "request_id" to id))
    }

    fun look(id: String): Look {
        val task = call("GET", "/tasks/$id")
        val progress = task.text("progress")

        return when (val status = task.text("status")) {
            "starting", "running" -> Look(Look.State.WORKING, progress, task.optInt("step"))
            "queued" -> Look(Look.State.WORKING, progress ?: "Waiting its turn on the phone")
            "paused" -> Look(Look.State.WORKING, progress ?: "Paused on the phone")
            "waiting_for_answer" -> {
                val question = task.text("question") ?: "Mika needs an answer."
                Look(
                    Look.State.ASKING,
                    ask = Ask(
                        id = mark(question), kind = "question", title = "Mika asks you something", quote = question,
                        options = strings(task.optJSONArray("options")),
                    ),
                )
            }
            "waiting_on_phone" -> {
                val why = listOfNotNull(task.text("app"), task.text("message") ?: task.text("reason") ?: progress)
                    .joinToString(": ")
                Look(
                    Look.State.ASKING,
                    ask = Ask(
                        id = mark("phone $why"), kind = "phone", title = "Finish this on your phone",
                        quote = why.ifEmpty { null },
                        effect = "Mika needs you for this step. Open Mika, or tap its notification. Sally can't do it for you.",
                    ),
                )
            }
            "done" -> Look(Look.State.DONE, result = result(task), files = made(task))
            "failed" -> Look(
                Look.State.FAILED,
                error = if (task.text("failure_kind") == "interrupted") {
                    "Mika was closed during this job. Check what it finished before you start it again."
                } else {
                    task.text("reason") ?: "Mika couldn't finish this."
                },
            )
            "cancelled" -> Look(Look.State.STOPPED)
            else -> throw WorkerTrouble.Refused("Mika answered with a state Sally doesn't know: $status")
        }
    }

    fun answer(id: String, text: String) {
        call("POST", "/tasks/$id/answer", json("text" to text))
    }

    fun add(id: String, text: String) {
        call("POST", "/tasks/$id/steer", json("text" to text))
    }

    fun stop(id: String) {
        call("POST", "/tasks/$id/cancel", JSONObject())
    }

    private fun result(task: JSONObject): String {
        val parts = mutableListOf(task.text("answer")?.takeIf { it.isNotBlank() } ?: "Mika finished, without a message.")
        if (task.has("verified") && !task.optBoolean("verified")) {
            parts += "Mika couldn't confirm that it worked, so check it."
        }
        strings(task.optJSONArray("unconfirmed")).takeIf { it.isNotEmpty() }?.let {
            parts += "Not confirmed: ${it.joinToString("; ")}"
        }
        task.optJSONArray("files")?.objects()?.takeIf { it.isNotEmpty() }?.let { files ->
            parts += "Files: ${files.joinToString(", ") { it.getString("name") }}"
        }
        return parts.joinToString("\n\n")
    }

    private fun made(task: JSONObject): List<MadeFile> = task.optJSONArray("files")?.objects().orEmpty().map {
        MadeFile(it.getString("id"), it.getString("name").take(200), it.optLong("size", -1), it.text("sha256"))
    }

    /** One piece of a file that a job made, starting at [offset]. */
    fun piece(id: String, file: String, offset: Long): ByteArray {
        val part = URLEncoder.encode(file, "UTF-8").replace("+", "%20")
        return Base64.getDecoder().decode(call("GET", "/tasks/$id/files/$part?offset=$offset").getString("data"))
    }

    private fun strings(items: JSONArray?): List<String> =
        items?.let { all -> (0 until all.length()).map { all.get(it).toString() } }.orEmpty()

    private fun mark(text: String) = Integer.toHexString(text.hashCode())

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val token = key() ?: throw WorkerTrouble.KeyRefused("Mika isn't connected yet.")
        val connection = URL("http://127.0.0.1:$port/api/v1$path").openConnection(Proxy.NO_PROXY) as HttpURLConnection

        try {
            connection.requestMethod = method
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4_000
            connection.readTimeout = timeoutMs
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("X-Mika-Client", "Sally")
            // A connection that is never reused is never silently tried twice.
            connection.setRequestProperty("Connection", "close")

            if (body != null) {
                val bytes = body.toString().toByteArray()
                connection.setRequestProperty("Content-Type", "application/json")
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(bytes.size)
                connection.outputStream.use { it.write(bytes) }
            }

            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            val text = stream?.use { it.readNBytesUpTo(MAX_ANSWER) }?.toString(Charsets.UTF_8).orEmpty()
            val answer = runCatching { JSONObject(text) }.getOrNull()
            if (status in 200..299 && answer != null) return answer
            throw trouble(status, answer?.optJSONObject("error"), method)
        } catch (error: ConnectException) {
            throw WorkerTrouble.Unreachable(
                "Nothing answered on port $port of this phone. Open Mika, and check that \"Connect through Wi-Fi\" is on.",
                maybeArrived = false,
            )
        } catch (error: IOException) {
            // Never the exception's own text: it could repeat part of the request.
            throw WorkerTrouble.Unreachable("Mika didn't answer in time.", maybeArrived = method == "POST")
        } finally {
            connection.disconnect()
        }
    }

    private fun trouble(status: Int, error: JSONObject?, method: String): WorkerTrouble {
        val said = error?.text("message")?.take(300)
        return when (status) {
            401 -> WorkerTrouble.KeyRefused("Mika didn't accept the access token. Copy a new one in Mika and connect again.")
            403 -> WorkerTrouble.KeyRefused("Mika doesn't let this app in.")
            429 -> WorkerTrouble.KeyRefused("Too many wrong tries. Mika opens again in about a minute.")
            404 -> WorkerTrouble.NoSuchJob("Mika doesn't have this job.")
            410 -> WorkerTrouble.NoSuchJob("This job was deleted on the phone.")
            400, 405, 406, 409, 413, 415, 503 ->
                WorkerTrouble.Refused(said?.let { "Mika says: $it" } ?: "Mika refused this ($status).")
            else -> WorkerTrouble.Unreachable("Mika gave an answer Sally can't use ($status).", method == "POST")
        }
    }

    private fun java.io.InputStream.readNBytesUpTo(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (out.size() < limit) {
            val count = read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (count < 0) break
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    companion object {
        const val PORT = 8765
        private const val MAX_ANSWER = 1_000_000

        /**
         * The port in whatever was pasted: "8765", "127.0.0.1:8765", the Wi-Fi
         * address Mika shows, or its whole MCP config. The host is dropped on
         * purpose: Mika is on this phone.
         */
        fun portIn(address: String): Int? {
            val text = address.trim()
            if (text.isEmpty()) return PORT
            val found = Regex("^\\d{4,5}$").find(text)?.value
                ?: Regex("(?:\\d{1,3}(?:\\.\\d{1,3}){3}|localhost|\\[::1])(?::(\\d{4,5}))?").find(text)
                    ?.let { it.groupValues[1].ifEmpty { PORT.toString() } }
            return found?.toInt()?.takeIf { it in 1024..65535 }
        }

        /** The key in whatever was pasted: the bare key, "Bearer …", or Mika's MCP config. */
        fun keyIn(pasted: String): String? {
            val text = pasted.trim()
            val key = Regex("Bearer\\s+([^\\s\"'\\\\]+)", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)
                ?: text.trim('"', '\'')
            return key.takeIf { it.length in 8..4096 && it.all { char -> char.code in 33..126 } }
        }
    }
}
