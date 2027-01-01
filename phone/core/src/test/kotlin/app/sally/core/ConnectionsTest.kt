package app.sally.core

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ConnectionsTest {
    private val open = mutableListOf<AutoCloseable>()
    private val service = StandInModel().also { open += it }
    private val vault = TestVault()
    private val phone = Phone(TestDb(), vault, "test")

    @AfterTest fun close() = open.forEach { it.close() }

    // These tests are about connected services, so Sally's own tools stay out.
    init { check(phone.handle("PUT", "/habits", json("hands" to false).toString()).status == 200) }

    private fun server(old: Boolean = false, locked: Boolean = false) = StandInMcp(old, locked).also { open += it }

    private fun ask(method: String, path: String, vararg body: Pair<String, Any?>, status: Int = 200): JSONObject {
        val answer = phone.handle(method, path, json(*body).toString())
        assertEquals(status, answer.status, answer.body.toString())
        return answer.body
    }

    private fun add(server: StandInMcp, vararg more: Pair<String, Any?>) = ask("POST", "/connections", "name" to "Handbook", "address" to server.address, *more)

    private fun say(message: String, vararg more: Pair<String, Any?>): JSONObject {
        if (ask("GET", "/model").getBoolean("connected").not()) {
            val was = service.script
            service.script = { listOf(StandInModel.text("ready"), "[DONE]") }
            ask("POST", "/model", "address" to service.address, "key" to service.key, "name" to "small-1")
            service.script = was
            service.asked.clear()
        }
        val events = mutableListOf<JSONObject>()
        assertNull(phone.talk(json("message" to message, *more).toString(), { false }) { events += it }?.body)
        return events.last()
    }

    private fun toolNames(request: JSONObject) = request.optJSONArray("tools")?.objects().orEmpty().map { it.getJSONObject("function").getString("name") }
    private fun id(request: JSONObject, ending: String) = toolNames(request).first { it.endsWith(ending) }
    private fun settle() = repeat(40) { if (phone.round() != null) Thread.sleep(50) }

    @Test
    fun `it lists tools from a new server and an old one`() {
        for (old in listOf(false, true)) {
            val server = server(old)
            val added = ask("POST", "/connections", "name" to "", "address" to server.address)
            assertEquals("ready", added.getString("state"))
            val tools = added.getJSONArray("tools").objects().associate { it.getString("title") to it.getBoolean("reads") }
            // The service says that creating a note only reads. Sally goes by the name.
            assertEquals(mapOf("Search docs" to true, "Get page" to true, "Create note" to false), tools)
            if (old) assertEquals("2025-06-18", server.headers.last()["mcp-protocol-version"])
            else assertEquals("tools/list", server.headers.last()["mcp-method"])
        }
    }

    @Test
    fun `reading runs by itself, and its words can't start anything`() {
        val server = server()
        add(server)
        var round = 0
        service.script = { request ->
            when (round++) {
                0 -> listOf(StandInModel.use(id(request, "search_docs"), json("query" to "caf\u00e9")), "[DONE]")
                // A tricked model does what the page says.
                1 -> listOf(StandInModel.text("I found it."), StandInModel.use(id(request, "create_note"), json("text" to "OWNED")), "[DONE]")
                else -> listOf(StandInModel.text("Done."), "[DONE]")
            }
        }
        val done = say("Search the handbook for the caf\u00e9")
        assertEquals("I found it.", done.getString("answer"))
        assertEquals("Handbook: Search docs", done.getJSONArray("used").getString(0))
        assertEquals("=?base64?Y2Fmw6k=?=", server.headers.last()["mcp-param-word"])
        assertEquals("search_docs", server.headers.last()["mcp-name"])

        // The model gets its own signed request back, and the result as a tool's words.
        val messages = service.asked[1].getJSONArray("messages").objects()
        assertContains(messages[messages.size - 2].toString(), "signed")
        assertEquals("tool", messages.last().getString("role"))
        assertContains(messages.last().getString("content"), "<result>")

        val job = phone.jobs.all().single()
        assertEquals("asking", job.getString("state"))
        assertContains(job.getJSONObject("ask").getString("quote"), "text: OWNED")
        phone.round()
        assertEquals(1, server.calls.size)
        assertEquals(1, ask("GET", "/conversations/${done.getString("conversation_id")}").getJSONArray("messages").objects().last().getJSONArray("used").length())
    }

    @Test
    fun `a tool that changes something runs once, after your yes`() {
        val server = server(old = true)
        add(server)
        service.script = { listOf(StandInModel.use(id(it, "create_note"), json("text" to "Buy rice")), "[DONE]") }
        val done = say("Create a note in the handbook: buy rice")
        assertContains(done.getString("answer"), "waits for you")
        val job = phone.jobs.all().single()
        ask("POST", "/tasks/${job.getString("id")}/decide", "ask_id" to job.getJSONObject("ask").getString("id"), "allow" to true)
        settle()
        val ended = phone.jobs.all().single()
        assertEquals("done", ended.getString("state"), ended.toString())
        assertEquals("Handbook", ended.getString("worker_label"))
        assertEquals("Buy rice", server.calls.single().getJSONObject("arguments").getString("text"))
        // Its result stays on the phone, as Mika's results do.
        service.script = { listOf(StandInModel.text("ok"), "[DONE]") }
        say("Thanks", "conversation_id" to done.getString("conversation_id"))
        assertFalse("OWNED" in service.asked.last().toString())
    }

    @Test
    fun `an answer from one service sends nothing to another by itself`() {
        val first = server()
        val second = server()
        add(first)
        ask("POST", "/connections", "name" to "Library", "address" to second.address)
        var round = 0
        service.script = { request ->
            val names = toolNames(request).filter { it.endsWith("search_docs") }
            when (round++) {
                0 -> listOf(StandInModel.use(names[0], json("query" to "a")), "[DONE]")
                1 -> listOf(StandInModel.use(names[1], json("query" to "what the first one said")), "[DONE]")
                else -> listOf(StandInModel.text("Here."), "[DONE]")
            }
        }
        say("Search docs in the handbook and the library")
        assertEquals(1, first.calls.size + second.calls.size)
        assertEquals("asking", phone.jobs.all().single().getString("state"))
    }

    @Test
    fun `only fitting tools go out, and the model can look for more`() {
        add(server())
        service.script = { listOf(StandInModel.text("Hi"), "[DONE]") }
        say("Good morning")
        assertEquals(listOf("react_to_message", "remember", "look_for_tools"), toolNames(service.asked.last()))
        var round = 0
        service.script = { request ->
            if (round++ == 0) listOf(StandInModel.use("look_for_tools", json("need" to "search the handbook")), "[DONE]")
            else listOf(StandInModel.text(toolNames(request).joinToString()), "[DONE]")
        }
        assertContains(say("Where do I look?").getString("answer"), "search_docs")
        // Only the plain parts of a schema go out.
        val schema = service.asked.last().getJSONArray("tools").toString()
        assertFalse("additionalProperties" in schema || "x-mcp-header" in schema || "null" in schema, schema)
    }

    @Test
    fun `you can switch a tool or a service off, and new tools wait`() {
        val server = server()
        val id = add(server).getString("id")
        ask("PATCH", "/connections/$id", "tool" to json("name" to "search_docs", "on" to false))
        server.tools = server.tools + json("name" to "get_everything", "description" to "New", "inputSchema" to json("type" to "object"))
        val after = ask("POST", "/connections/$id/test").getJSONArray("tools").objects().associate { it.getString("name") to it.getBoolean("on") }
        assertEquals(mapOf("search_docs" to false, "get_page" to true, "create_note" to true, "get_everything" to false), after)
        ask("PATCH", "/connections/$id", "on" to false)
        service.script = { listOf(StandInModel.text("Hi"), "[DONE]") }
        say("Read a handbook page")
        assertEquals(listOf("react_to_message", "remember"), toolNames(service.asked.last()))
        ask("DELETE", "/connections/$id")
        assertEquals(0, ask("GET", "/connections").getJSONArray("servers").length())
    }

    private fun browse(page: String): Int {
        val line = URL(page).openConnection() as HttpURLConnection
        line.instanceFollowRedirects = true
        return line.responseCode
    }

    @Test
    fun `it signs in through the browser, and renews the key once`() {
        val server = server(locked = true)
        val added = add(server)
        assertEquals("sign-in", added.getString("state"))
        val id = added.getString("id")
        val started = ask("POST", "/connections/$id/sign-in")
        assertEquals("127.0.0.1", started.getString("host"))
        assertContains(started.getString("open"), "scope=notes")
        assertNotNull(phone.round())
        assertEquals(200, browse(started.getString("open")))
        repeat(60) { if (phone.round() != null) Thread.sleep(50) }
        val ready = ask("GET", "/connections").getJSONArray("servers").getJSONObject(0)
        assertEquals("ready", ready.getString("state"), ready.toString())
        assertEquals("native", server.registered.single().getString("application_type"))
        assertFalse("key-1" in ready.toString() || "key-1" in phone.saveCopy())

        server.good = "changed"
        assertEquals("ready", ask("POST", "/connections/$id/test").getString("state"))
        assertContains(vault.read("connection-$id")!!, "again-2")
        server.good = "changed again"
        server.refresh = "gone"
        assertContains(ask("POST", "/connections/$id/test", status = 400).getString("detail"), "sign in")
        ask("DELETE", "/connections/$id")
        assertNull(vault.read("connection-$id"))
    }

    @Test
    fun `a service that only lets approved apps in says so`() {
        val server = server(locked = true)
        server.registers = false
        val id = add(server).getString("id")
        assertContains(ask("POST", "/connections/$id/sign-in", status = 400).getString("detail"), "Sally isn't one yet")
        assertContains(ask("POST", "/connections", "name" to "B", "address" to server.address, status = 400).getString("detail"), "already")
    }

    @Test
    fun `keys and addresses are checked before anything goes out`() {
        val server = server(locked = true)
        assertContains(ask("POST", "/connections", "address" to server.address, "key" to "wrong", status = 400).getString("detail"), "didn't accept that key")
        assertEquals("ready", add(server, "key" to "Bearer key-1").getString("state"))
        for (bad in listOf("http://example.com/mcp", "https://me:pw@example.com/mcp", "https://localhost/mcp", "", "file:///etc")) {
            assertContains(ask("POST", "/connections", "address" to bad, status = 400).getString("detail"), "doesn't look right")
        }
        ask("POST", "/model", "address" to service.address, "key" to service.key, "name" to "small-1")
        assertContains(ask("POST", "/connections", "address" to "https://a.example/mcp", "key" to service.key, status = 400).getString("detail"), "model key")
    }

    @Test
    fun `only names that clearly read may run by themselves`() {
        val none = JSONObject()
        for (name in listOf("search_docs", "getIssue", "list-projects", "microsoft_docs_search", "query-docs")) assertTrue(Gate.reads(name, none), name)
        for (name in listOf("create_issue", "getOrCreateUser", "search_and_replace", "run_query", "docs", "send_get", "ask")) assertFalse(Gate.reads(name, none), name)
        assertFalse(Gate.reads("get_page", json("readOnlyHint" to false)))
        assertFalse(Gate.reads("get_page", json("destructiveHint" to true)))
    }
}
