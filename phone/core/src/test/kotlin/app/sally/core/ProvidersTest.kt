package app.sally.core

import org.json.JSONObject
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProvidersTest {
    private val google = StandInGoogle()
    private val first = StandInModel()
    private val second = StandInModel("sk-second-key-0123456789")
    private val db = TestDb()
    private val vault = TestVault()
    private var phone = Phone(db, vault, "test", patience = 2, pauses = listOf(10L, 20L))

    @AfterTest fun close() { google.close(); first.close(); second.close() }

    private fun ask(method: String, path: String, vararg body: Pair<String, Any?>, status: Int = 200): JSONObject {
        val answer = phone.handle(method, path, json(*body).toString())
        assertEquals(status, answer.status, answer.body.toString())
        return answer.body
    }

    private fun add(address: String, key: String, name: String, title: String) =
        ask("POST", "/model", "address" to address, "key" to key, "name" to name, "title" to title)
    private fun addGoogle() = add(google.address, google.key, "gemini-a", "Google Gemini")
    private fun addTwo() {
        add(first.address, first.key, "small-1", "First")
        add(second.address, second.key, "small-1", "Second")
        first.asked.clear()
        second.asked.clear()
    }

    private fun JSONObject.providers() = getJSONArray("providers").objects()
    private fun JSONObject.last() = providers().first { it.getString("id") == getString("tested") }

    private fun say(message: String, vararg more: Pair<String, Any?>): Pair<List<JSONObject>, JSONObject?> {
        val events = mutableListOf<JSONObject>()
        val problem = phone.talk(json("message" to message, *more).toString(), { false }) { events += it }
        return events to problem?.body
    }

    @Test
    fun `Google's newer keys go to Gemini's own address`() {
        assertEquals("ready", addGoogle().last().getString("state"))
        assertEquals("""["gemini-a","gemini-b"]""", ask("POST", "/model/names", "address" to google.address, "key" to google.key).getJSONArray("names").toString())
        assertEquals("Hello there", say("Hi").first.last().getString("answer"))

        val request = google.asked.last()
        assertContains(request.getJSONObject("systemInstruction").toString(), "You are Sally")
        assertEquals(listOf("user"), request.getJSONArray("contents").objects().map { it.getString("role") })
        // Its count holds the thinking too.
        val total = ask("GET", "/usage?days=7").getJSONObject("total")
        assertEquals(100L to 27L, total.getLong("sent") to total.getLong("got"))
        assertEquals("https://generativelanguage.googleapis.com/v1beta", Google.address("https://generativelanguage.googleapis.com/v1beta/openai"))
        assertEquals("https://generativelanguage.googleapis.com/v1beta", Google.address("https://generativelanguage.googleapis.com/v1"))
        assertNull(Google.address("https://api.example.com/v1"))
    }

    @Test
    fun `Gemini's tools work both ways, with its signature sent back`() {
        addGoogle()
        val call = json("functionCall" to json("id" to "g7", "name" to "remember", "args" to json("fact" to "Likes rice")), "thoughtSignature" to "signed-by-google")
        google.script = { request ->
            if ("functionResponse" in request.toString()) listOf(StandInGoogle.said("Noted.", "STOP"))
            else listOf(StandInGoogle.part(json("text" to "hidden plan", "thought" to true)), StandInGoogle.part(call, "STOP"))
        }
        val done = say("Remember that I like rice").first.last()
        assertEquals("Noted.", done.getString("answer"))
        assertContains(done.getJSONArray("used").toString(), "Likes rice")

        val request = google.asked.last()
        val tools = google.asked[google.asked.size - 2].getJSONArray("tools").getJSONObject(0).getJSONArray("functionDeclarations").objects()
        assertTrue(tools.all { it.getString("name").isNotEmpty() && it.getJSONObject("parametersJsonSchema").getString("type") == "object" })
        val (model, answer) = request.getJSONArray("contents").objects().takeLast(2)
        assertEquals("model", model.getString("role"))
        assertEquals(call.toString(), model.getJSONArray("parts").getJSONObject(0).toString())
        assertEquals("user", answer.getString("role"))
        val response = answer.getJSONArray("parts").getJSONObject(0).getJSONObject("functionResponse")
        assertEquals("remember" to "g7", response.getString("name") to response.getString("id"))
    }

    @Test
    fun `a thinking model is asked to answer soon, and a busy one is asked again`() {
        addGoogle()
        say("Hi")
        assertFalse(google.asked.last().has("generationConfig"))

        add(google.address, google.key, "gemini-3.8-flash", "Google Gemini")
        ask("POST", "/model/${ask("GET", "/model").providers().last().getString("id")}/use")
        google.busy = 2
        assertEquals("Hello there", say("Hi").first.last().getString("answer"))
        val wish = google.asked.last().getJSONObject("generationConfig").getJSONObject("thinkingConfig")
        assertEquals("low", wish.getString("thinkingLevel"))

        google.busy = 5
        val problem = say("Hi").second!!.getString("detail")
        assertContains(problem, "too busy")
        assertContains(problem, "Google's code: 503 UNAVAILABLE")
        google.busy = 0

        google.refuse = 429 to "Quota exceeded for free tier, limit: 0, model: gemini-3.8-flash"
        assertContains(say("Hi").second!!.getString("detail"), "gives no free use")
    }

    @Test
    fun `a refusal says what's really wrong, and never blames the wrong thing`() {
        val wrong = add(google.address, "AQ.another-made-up-key-0123456789", "gemini-a", "Google Gemini").last()
        assertEquals("refused", wrong.getString("state"))
        assertContains(wrong.getString("why"), "didn't accept your model key")
        assertFalse("name" in wrong.getString("why") || "AQ." in wrong.getString("why"))

        fun why(status: Int, words: String): Pair<String, String> {
            google.refuse = status to words
            return addGoogle().last().let { it.getString("state") to it.getString("why") }
        }
        for ((status, words, state, says) in listOf(
            listOf(400, "API key not valid. Please pass a valid API key.", "refused", "didn't accept your model key"),
            listOf(400, "User location is not supported for the API use.", "refused", "country"),
            listOf(403, "Permission denied", "refused", "doesn't let it use"),
            listOf(404, "models/gemini-a is not found", "refused", "doesn't know the model"),
            listOf(429, "You exceeded your current quota", "later", "limit is used up"),
            listOf(503, "The model is overloaded.", "later", "too busy"),
            listOf(500, "Internal", "later", "has a problem"),
        )) {
            val (was, text) = why(status as Int, words as String)
            assertEquals(state, was, words)
            assertContains(text, says as String)
            assertContains(text, "Google Gemini")
        }
        google.refuse = null
        google.script = { listOf(json("promptFeedback" to json("blockReason" to "SAFETY"))) }
        assertContains(addGoogle().last().getString("why"), "won't answer")
    }

    @Test
    fun `a test gives up on time, can be stopped, and never costs you the key`() {
        ServerSocket(0, 5, InetAddress.getByName("127.0.0.1")).use { silent ->
            val address = "http://127.0.0.1:${silent.localPort}/v1"
            val begun = System.nanoTime()
            val late = add(address, "sk-kept-key-0123456789", "small-1", "Slow").last()
            assertTrue(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - begun) in 2..4)
            assertEquals("later", late.getString("state"))
            assertContains(late.getString("why"), "Slow got the question but didn't answer in 2 seconds")
            assertEquals("sk-kept-key-0123456789", vault.read(late.getString("id")))
            assertFalse("sk-kept" in late.toString())
            assertEquals("6789", late.getString("end"))

            // The same key again is the same provider, not a second one.
            thread { Thread.sleep(300); phone.handle("POST", "/model/stop", null) }
            val again = System.nanoTime()
            val stopped = add(address, "sk-kept-key-0123456789", "small-2", "Slow")
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - again) < 1_500)
            assertEquals("untested", stopped.last().getString("state"))
            assertEquals(1, stopped.providers().size)
        }
        val gone = add("http://127.0.0.1:9/v1", "sk-other-key-0123456789", "a", "Nobody").last()
        assertContains(gone.getString("why"), "can't reach Nobody")
    }

    @Test
    fun `several providers stay side by side, and each key goes to its own`() {
        addTwo()
        val page = ask("GET", "/model")
        assertEquals(listOf("First" to true, "Second" to false), page.providers().map { it.getString("title") to it.getBoolean("used") })
        say("Hi")
        assertEquals(1 to 0, first.asked.size to second.asked.size)
        assertEquals("Second", ask("POST", "/model/model-3/use").getString("title"))
        assertContains(say("Hi").first.last().getString("route"), "small-1 (127.0.0.1)")
        assertEquals(1 to 1, first.asked.size to second.asked.size)
        assertFalse(first.key in second.headers || second.key in first.headers)

        // Another model with the saved key, without typing it again.
        assertEquals("big-1", ask("PUT", "/model/model-3", "name" to "big-1", "title" to "Second").last().getString("name"))
        assertFalse(second.key in phone.saveCopy() || first.key in phone.saveCopy() || first.address in phone.saveCopy())
        assertContains(ask("POST", "/connections", "address" to "https://x.example/mcp", "key" to second.key, status = 400).getString("detail"), "model key")

        val left = ask("DELETE", "/model/model-3")
        assertEquals("First", left.getString("title"))
        assertNull(vault.read("model-3"))
        assertFalse(ask("DELETE", "/model/model-2").getBoolean("connected"))
    }

    @Test
    fun `the one provider from before stays, with its key`() {
        val store = Store(db)
        store.setting("model_address", first.address)
        store.setting("model_name", "small-1")
        vault.save("model", first.key)
        phone = Phone(db, vault, "test", patience = 2, pauses = listOf(10L, 20L))
        val page = ask("GET", "/model")
        assertTrue(page.getBoolean("connected"))
        assertEquals("small-1", page.providers().single().getString("name"))
        assertEquals("Hello there", say("Hi").first.last().getString("answer"))
        add(second.address, second.key, "small-1", "Second")
        assertEquals(2, Phone(db, vault, "test").handle("GET", "/model", null).body.providers().size)
    }

    @Test
    fun `when one can't answer, you get the others to choose from`() {
        addTwo()
        first.status = 429
        val (events, problem) = say("Hi")
        assertEquals(emptyList(), events)
        assertContains(problem!!.getString("detail"), "First says your limit is used up")
        assertEquals(listOf("Second"), problem.getJSONArray("others").objects().map { it.getString("title") })
        assertEquals(0, second.asked.size)
        assertEquals("later", ask("GET", "/model").providers()[0].getString("state"))
        first.status = 200
        say("Hi")
        assertEquals("ready", ask("GET", "/model").providers()[0].getString("state"))
    }

    @Test
    fun `the next one answers by itself only when you switched that on`() {
        addTwo()
        assertFalse(ask("GET", "/model").getBoolean("switch"))
        ask("PUT", "/model", "switch" to true)
        first.status = 500
        val done = say("Hi").first.last()
        assertEquals("Hello there", done.getString("answer"))
        assertContains(done.getJSONArray("used").toString(), "instead of: First")
        assertEquals("First", ask("GET", "/model").getString("title"))

        // A result that you agreed to send goes to the one you chose, or nowhere.
        val before = second.asked.size
        assertContains(say("Hi", "share" to list(listOf("some-job"))).second!!.getString("detail"), "First")
        assertEquals(before, second.asked.size)
        second.status = 500
        assertContains(say("Hi").second!!.getString("detail"), "others I tried")
    }
}
