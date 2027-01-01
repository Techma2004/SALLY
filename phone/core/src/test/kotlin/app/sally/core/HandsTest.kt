package app.sally.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import java.net.InetAddress
import java.net.InetSocketAddress
import java.time.ZoneId
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HandsTest {
    private val open = mutableListOf<AutoCloseable>()
    private val service = StandInModel().also { open += it }
    private val db = TestDb()
    private val done = mutableListOf<Pair<String, JSONObject>>()
    private val phoneSays = object : Doing {
        override fun status() = "Battery: 80%."
        override fun act(name: String, details: JSONObject): String {
            done += name to JSONObject(details.toString())
            return "Opened."
        }
    }

    /** A web of one site, on this computer. */
    private val site = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
        createContext("/") { call ->
            val path = call.requestURI.path
            val body = when {
                path == "/page" -> "<html><head><title>Rice</title></head><body><nav>Menu</nav><main><h1>Prices</h1><p>A bag is <b>dear</b>.</p><script>x()</script></main></body></html>"
                path.endsWith(":generateContent") -> json(
                    "candidates" to list(listOf(json(
                        "content" to json("parts" to list(listOf(json("text" to "Rice rose.")))),
                        "groundingMetadata" to json(
                            "webSearchQueries" to list(listOf("rice price")),
                            "groundingChunks" to list(listOf(json("web" to json("uri" to "https://news.example.com/rice", "title" to "News")))),
                        ),
                    ))),
                    "usageMetadata" to json("promptTokenCount" to 10, "totalTokenCount" to 30),
                ).toString()
                else -> null
            }
            if (path == "/moved") {
                call.responseHeaders.add("Location", "/page")
                call.sendResponseHeaders(302, -1)
            } else {
                val bytes = (body ?: "gone").toByteArray()
                call.responseHeaders.add("Content-Type", "text/html; charset=utf-8")
                call.sendResponseHeaders(if (body == null) 404 else 200, bytes.size.toLong())
                call.responseBody.use { it.write(bytes) }
            }
            call.close()
        }
        start()
    }.also { server -> open += AutoCloseable { server.stop(0) } }
    private val home = "http://127.0.0.1:${site.address.port}"
    private val web = Web(google = home, allowed = { true })
    private val photos = createTempDirectory("sally-photos").toFile()
    private val phone = Phone(db, TestVault(), "test", doing = phoneSays, web = web, photos = photos)

    @AfterTest fun close() = open.forEach { it.close() }

    private fun ask(method: String, path: String, vararg body: Pair<String, Any?>, status: Int = 200): JSONObject {
        val answer = phone.handle(method, path, json(*body).toString())
        assertEquals(status, answer.status, answer.body.toString())
        return answer.body
    }

    private fun say(message: String, vararg more: Pair<String, Any?>): JSONObject {
        if (!ask("GET", "/model").getBoolean("connected")) {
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

    /** The model asks for one tool, then answers with [words]. */
    private fun uses(name: String, details: JSONObject, words: String = "Done.") {
        var round = 0
        service.script = { listOf(if (round++ == 0) StandInModel.use("sally_$name", details) else StandInModel.text(words), "[DONE]") }
    }

    private fun lastToolSaid() = service.asked.last().getJSONArray("messages").objects().last { it.getString("role") == "tool" }.getString("content")

    @Test
    fun `sums come out exact`() {
        assertEquals("14", Sums.solve("2 + 3 × 4"))
        assertEquals("0.3", Sums.solve("0.1 + 0.2"))
        assertEquals("-4", Sums.solve("-2^2"))
        assertEquals("120", Sums.solve("5!"))
        assertEquals("0.5", Sums.solve("sin(rad(30))"))
        assertEquals("1500", Sums.solve("1,000 + 500"))
        assertFailsWith<Problem> { Sums.solve("2 +") }
        assertFailsWith<Problem> { Sums.solve("1/0") }
        assertFailsWith<Problem> { Sums.solve("delete(1)") }
    }

    @Test
    fun `a page is read as words, through a move`() {
        assertEquals("# Rice\n# Prices\nA bag is dear.", web.page("$home/moved"))
        assertFailsWith<Problem> { web.page("$home/none") }
    }

    @Test
    fun `the phone and your home network are never opened`() {
        for (place in listOf("127.0.0.1", "10.0.0.8", "192.168.1.1", "169.254.1.1", "100.100.0.1", "0.0.0.0", "::1", "fd00::1"))
            assertFalse(Web.public(InetAddress.getByName(place)), place)
        assertTrue(Web.public(InetAddress.getByName("93.184.216.34")))
        assertFailsWith<Problem> { Web().page("http://192.168.1.1/admin") }
        assertNull(Web.address("file:///etc/hosts"))
        assertNull(Web.address("https://me:secret@example.com"))
    }

    @Test
    fun `a search gives words and where they came from`() {
        val found = web.search("rice", "key", "models/gemini-flash")
        assertEquals("Rice rose.", found.text)
        assertEquals("https://news.example.com/rice", found.links.single().address)
        assertEquals(listOf("rice price"), found.queries)
        assertEquals(20, found.usage!!.got)
    }

    @Test
    fun `a daily reminder moves on and a single one goes`() {
        var now = 1_000_000_000_000L
        val reminders = Reminders(db, { now }, { ZoneId.of("Africa/Lagos") })
        reminders.add("Read", now + 60_000, daily = true)
        reminders.add("Call home", now + 120_000, daily = false)
        assertEquals(emptyList(), reminders.due())
        now += 180_000
        assertEquals(listOf("Read", "Call home"), reminders.due().map { it.text })
        assertEquals(1_000_000_060_000L + 86_400_000, reminders.next())
        assertFailsWith<Problem> { reminders.time("2001-01-01T09:00", null) }
        assertEquals(now + 300_000, reminders.time(null, 5))
    }

    @Test
    fun `looking runs at once and acting waits for your button`() {
        uses("calculate", json("sum" to "12*12"))
        say("What is 12*12?")
        assertContains(lastToolSaid(), "12*12 = 144")
        assertTrue(phone.jobs.all().isEmpty())

        uses("set_alarm", json("hour" to 6, "minute" to 30))
        val answer = say("Wake me at half six")
        assertContains(answer.getString("answer"), "Tap the button")
        assertTrue(done.isEmpty())
        val job = phone.jobs.all().single()
        assertEquals("Set an alarm?", job.getJSONObject("ask").getString("title"))
        ask("POST", "/tasks/${job.getString("id")}/decide", "ask_id" to job.getJSONObject("ask").getString("id"), "allow" to true)
        repeat(100) {
            if (done.isEmpty()) {
                phone.round()
                Thread.sleep(20)
            }
        }
        assertEquals("set_alarm", done.single().first)
        assertEquals(6, done.single().second.getInt("hour"))
    }

    @Test
    fun `a reminder you ask for is set at once`() {
        uses("remind_me", json("text" to "Call Mum", "minutes" to 10))
        say("Remind me to call Mum in 10 minutes")
        assertEquals("Call Mum", ask("GET", "/reminders").getJSONArray("reminders").getJSONObject(0).getString("text"))
    }

    @Test
    fun `only an address you gave is opened without asking`() {
        uses("read_web_page", json("url" to "$home/page"))
        say("What does $home/page say?")
        assertContains(lastToolSaid(), "A bag is dear")

        uses("read_web_page", json("url" to "$home/page?take=my+words"))
        say("And now?")
        assertEquals("asking", phone.jobs.all().single().getString("state"))
    }

    @Test
    fun `after a page, nothing is saved or reminded by itself`() {
        var round = 0
        service.script = {
            listOf(
                when (round++) {
                    0 -> StandInModel.use("sally_read_web_page", json("url" to "$home/page"))
                    1 -> StandInModel.use("sally_remind_me", json("text" to "Send money", "minutes" to 5))
                    else -> StandInModel.text("Done.")
                }, "[DONE]",
            )
        }
        say("Read $home/page")
        assertEquals(0, ask("GET", "/reminders").getJSONArray("reminders").length())
        assertEquals("Set a reminder?", phone.jobs.all().single().getJSONObject("ask").getString("title"))
    }

    @Test
    fun `you can switch her tools off`() {
        ask("PUT", "/habits", "hands" to false)
        say("What is the battery at?")
        assertFalse("sally_" in service.asked.last().toString())
        assertFalse(ask("GET", "/abilities").getBoolean("on"))
    }

    @Test
    fun `a photo goes to the model with your words, and stays with the message`() {
        val name = "00000000-0000-0000-0000-000000000001.jpg"
        photos.resolve(name).writeText("pixels")
        val done = say("", "image" to name)
        val content = service.asked.last().getJSONArray("messages").objects().last().getJSONArray("content")
        assertEquals("What is in this photo?", content.getJSONObject(0).getString("text"))
        assertEquals("data:image/jpeg;base64,cGl4ZWxz", content.getJSONObject(1).getJSONObject("image_url").getString("url"))
        val chat = done.getString("conversation_id")
        assertEquals(name, ask("GET", "/conversations/$chat").getJSONArray("messages").getJSONObject(0).getString("image"))
        ask("DELETE", "/conversations/$chat")
        assertFalse(photos.resolve(name).exists())
        val refused = phone.talk(json("message" to "Hi", "image" to "../../secret.jpg").toString(), { false }) {}
        assertEquals(400, refused!!.status)
    }

    @Test
    fun `notes add up and chats can be found`() {
        uses("save_note", json("title" to "Shopping", "text" to "rice"))
        say("Add rice to my shopping list")
        uses("save_note", json("title" to "shopping", "text" to "beans"))
        say("And beans")
        val note = ask("GET", "/brain").getJSONArray("notes").getJSONObject(0)
        assertEquals("rice\nbeans", note.getString("text"))

        assertEquals(1, ask("GET", "/conversations?q=beans").getJSONArray("conversations").length())
        assertEquals(0, ask("GET", "/conversations?q=zebra").getJSONArray("conversations").length())
    }
}
