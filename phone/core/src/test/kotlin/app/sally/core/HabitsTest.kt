package app.sally.core

import org.json.JSONObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HabitsTest {
    private val service = StandInModel()
    private val phone = Phone(TestDb(), TestVault(), "test")

    @AfterTest fun close() = service.close()

    private fun ask(method: String, path: String, vararg body: Pair<String, Any?>): JSONObject {
        val answer = phone.handle(method, path, json(*body).toString())
        assertEquals(200, answer.status, answer.body.toString())
        return answer.body
    }

    private fun say(text: String): JSONObject {
        val events = mutableListOf<JSONObject>()
        assertNull(phone.talk(json("message" to text).toString(), { false }) { events += it })
        return events.last()
    }

    private fun connect() = ask("POST", "/model", "address" to service.address, "key" to service.key, "name" to "small-1")

    @Test
    fun `she follows your wishes and remembers what you asked`() {
        connect()
        ask("PUT", "/habits", "manner" to "Short and funny", "language" to "French")
        service.script = { listOf(StandInModel.use("remember", json("fact" to "The user studies at night.")), StandInModel.text("I will."), "[DONE]") }
        val done = say("Remember that I study at night")
        assertEquals("remembered: The user studies at night.", done.getJSONArray("used").getString(0))
        assertFalse("with tools" in done.getString("route"))

        say("Hello")
        val rules = service.asked.last().getJSONArray("messages").getJSONObject(0).getString("content")
        for (part in listOf("in French", "Short and funny", "- The user studies at night.")) assertContains(rules, part)
        // The same thing twice is one memory.
        val facts = ask("GET", "/habits").getJSONArray("facts")
        assertEquals(1, facts.length())
        assertContains(phone.saveCopy(), "studies at night")
        ask("DELETE", "/habits/facts/${facts.getJSONObject(0).getLong("id")}")
        assertEquals(0, ask("GET", "/habits").getJSONArray("facts").length())
    }

    @Test
    fun `tokens are counted as the service says, or guessed`() {
        connect()
        val cost = json("choices" to list(emptyList()), "usage" to json("prompt_tokens" to 900, "completion_tokens" to 20, "total_tokens" to 950, "prompt_tokens_details" to json("cached_tokens" to 300)))
        service.script = { listOf(StandInModel.text("Hi"), cost.toString(), "[DONE]") }
        val chat = say("Hello").getString("conversation_id")
        val one = ask("GET", "/usage/$chat")
        assertEquals(listOf(900, 50, 300, 1, 0), listOf("sent", "got", "cached", "calls", "guessed").map { one.getJSONObject("total").getInt(it) })
        assertTrue(one.getJSONObject("last").getJSONObject("parts").getInt("rules") > 100)

        service.script = { listOf(StandInModel.text("Hi"), "[DONE]") }
        say("Hello again")
        val week = ask("GET", "/usage?days=7")
        assertEquals(1, week.getJSONObject("total").getInt("guessed"))
        assertEquals(2, week.getJSONArray("days").getJSONObject(0).getInt("calls"))
        assertEquals("small-1", week.getJSONArray("models").getJSONObject(0).getString("model"))
    }

    @Test
    fun `asking every time covers jobs that only look something up`() {
        ask("PUT", "/habits", "always_ask" to true)
        assertTrue(ask("GET", "/habits").getBoolean("always_ask"))
        StandIn().use { mika ->
            ask("PUT", "/mika", "address" to "http://127.0.0.1:${mika.port}", "key" to mika.key)
            val job = ask("POST", "/tasks", "goal" to "Find the news")
            assertContains(job.toString(), "You chose to be asked every time")
            ask("PUT", "/habits", "always_ask" to false)
            assertFalse("You chose" in ask("POST", "/tasks", "goal" to "Find the weather").toString())
        }
    }
}
