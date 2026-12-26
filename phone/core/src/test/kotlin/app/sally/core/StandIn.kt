package app.sally.core

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import org.json.JSONArray
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.sql.DriverManager
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/** Answers like Mika's task API, version 1, and misbehaves on request. */
class StandIn(var key: String = "test-key-123") : AutoCloseable {
    val tasks = ConcurrentHashMap<String, JSONObject>()
    val starts = mutableListOf<JSONObject>()
    val answers = mutableListOf<String>()
    @Volatile var stops = 0
    @Volatile var origins = 0

    /** Takes the job, then hangs up without an answer. */
    @Volatile var loseStart = false
    /** Hangs up before it even reads the job. */
    @Volatile var dropStart = false
    @Volatile var loseAnswer = false
    @Volatile var stopWorks = true
    @Volatile var abilities = listOf("tasks", "task_steer", "task_recovery")

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
        executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/") { handle(it) }
        start()
    }
    val port: Int get() = server.address.port
    fun link(key: String? = this.key) = Mika(port, { key }, timeoutMs = 1_500)

    fun put(id: String, vararg values: Pair<String, Any?>) {
        tasks[id] = json("task_id" to id, *values)
    }

    private fun handle(call: HttpExchange) {
        if (call.requestHeaders.containsKey("Origin")) origins += 1
        if (call.requestHeaders.getFirst("Authorization") != "Bearer $key") return say(call, 401, "unauthorized")
        if (call.requestHeaders.getFirst("Accept") != "application/json") return say(call, 406, "not_acceptable")
        val path = call.requestURI.path.removePrefix("/api/v1").trim('/').split('/')
        val body = call.requestBody.readBytes().toString(Charsets.UTF_8)

        if (path[0].isEmpty()) {
            return reply(call, 200, json("api_version" to 1, "server_version" to "stand-in", "capabilities" to JSONArray(abilities)))
        }
        val id = path.getOrNull(1)
        if (id == null) {
            if (dropStart) return call.close()
            val data = JSONObject(body)
            starts += data
            val made = data.getString("request_id")
            tasks.putIfAbsent(made, json("task_id" to made, "status" to "running", "progress" to "Opening the page"))
            return if (loseStart) call.close() else reply(call, 201, tasks[made]!!)
        }
        val task = tasks[id] ?: return say(call, 404, "not_found")
        when (path.getOrNull(2)) {
            null -> reply(call, 200, task)
            "answer" -> {
                if (task.getString("status") != "waiting_for_answer") return say(call, 409, "not_waiting")
                answers += JSONObject(body).getString("text")
                put(id, "status" to "running", "progress" to "Got the answer")
                if (loseAnswer) call.close() else reply(call, 200, tasks[id]!!)
            }
            "cancel" -> {
                stops += 1
                if (stopWorks) put(id, "status" to "cancelled")
                reply(call, 202, json("accepted" to true))
            }
        }
    }

    private fun say(call: HttpExchange, status: Int, code: String) =
        reply(call, status, json("error" to json("code" to code, "message" to "stand-in says $code")))

    private fun reply(call: HttpExchange, status: Int, body: JSONObject) {
        val bytes = body.toString().toByteArray()
        call.responseHeaders.add("Content-Type", "application/json")
        call.sendResponseHeaders(status, bytes.size.toLong())
        call.responseBody.use { it.write(bytes) }
    }

    override fun close() = server.stop(0)
}

/** SQLite in memory, or in a file to try a restart. */
class TestDb(file: String = ":memory:") : Db {
    private val link = DriverManager.getConnection("jdbc:sqlite:$file")
    val copies = mutableListOf<String>()

    override fun copy(name: String) { copies += name }

    @Synchronized
    override fun <T> whole(work: () -> T): T {
        link.autoCommit = false
        try {
            return work().also { link.commit() }
        } catch (error: Exception) {
            link.rollback()
            throw error
        } finally {
            link.autoCommit = true
        }
    }

    @Synchronized
    override fun run(sql: String, vararg args: Any?): Int = link.prepareStatement(sql).use {
        args.forEachIndexed { at, value -> it.setObject(at + 1, value) }
        it.executeUpdate()
    }

    @Synchronized
    override fun insert(sql: String, vararg args: Any?): Long {
        run(sql, *args)
        return rows("SELECT last_insert_rowid() AS id").first().long("id")!!
    }

    @Synchronized
    override fun rows(sql: String, vararg args: Any?): List<Map<String, Any?>> = link.prepareStatement(sql).use {
        args.forEachIndexed { at, value -> it.setObject(at + 1, value) }
        val found = it.executeQuery()
        val names = (1..found.metaData.columnCount).map { at -> found.metaData.getColumnLabel(at) }
        buildList { while (found.next()) add(names.associateWith { name -> found.getObject(name) }) }
    }
}

class TestVault : Vault {
    private val keys = mutableMapOf<String, String>()
    override fun save(name: String, key: String) { keys[name] = key }
    override fun read(name: String) = keys[name]
    override fun clear(name: String) { keys.remove(name) }
}

/** Streams answers like a chat-completions service. [script] gets the request and says what to send. */
class StandInModel(var key: String = "sk-test-123456") : AutoCloseable {
    val asked = mutableListOf<JSONObject>()
    @Volatile var status = 200
    @Volatile var script: (JSONObject) -> List<String> = { listOf(text("Hello"), text(" there"), "[DONE]") }
    @Volatile var headers = ""
    @Volatile var complaint = "Incorrect API key provided"

    private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
        executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
        createContext("/v1") { call ->
            headers = call.requestHeaders.entries.joinToString { "${it.key}: ${it.value}" }
            val body = call.requestBody.readBytes().decodeToString()
            val right = call.requestHeaders.getFirst("Authorization") == "Bearer $key"
            when {
                !right || status != 200 -> {
                    val wrong = """{"error":{"message":"$complaint: ${call.requestHeaders.getFirst("Authorization")}"}}""".toByteArray()
                    call.sendResponseHeaders(if (right) status else 401, wrong.size.toLong())
                    call.responseBody.use { it.write(wrong) }
                }
                call.requestURI.path.endsWith("/models") -> {
                    val all = """{"data":[{"id":"small-1"},{"id":"models/big-1"}]}""".toByteArray()
                    call.sendResponseHeaders(200, all.size.toLong())
                    call.responseBody.use { it.write(all) }
                }
                else -> {
                    val request = JSONObject(body)
                    asked += request
                    call.responseHeaders.add("Content-Type", "text/event-stream")
                    call.sendResponseHeaders(200, 0)
                    call.responseBody.use { out ->
                        for (event in script(request)) runCatching { out.write("data: $event\n\n".toByteArray()); out.flush() }
                    }
                }
            }
        }
        start()
    }
    val address get() = "http://127.0.0.1:${server.address.port}/v1"
    override fun close() = server.stop(0)

    companion object {
        fun text(words: String) = json("choices" to list(listOf(json("delta" to json("content" to words))))).toString()
        fun react(emoji: String) = json(
            "choices" to list(listOf(json("delta" to json("tool_calls" to list(listOf(
                json("index" to 5, "function" to json("name" to "react_to_message", "arguments" to json("emoji" to emoji).toString())),
            )))))),
        ).toString()

        fun job(goal: String): List<String> {
            val arguments = json("job" to goal).toString()
            fun part(values: JSONObject) =
                json("choices" to list(listOf(json("delta" to json("tool_calls" to list(listOf(values))))))).toString()
            return listOf(
                part(json("index" to 0, "id" to "x", "function" to json("name" to "give_mika_a_job", "arguments" to arguments.take(6)))),
                part(json("index" to 0, "function" to json("arguments" to arguments.drop(6)))),
                """{"choices":[{"delta":{},"finish_reason":"tool_calls"}]}""", "[DONE]",
            )
        }
    }
}
