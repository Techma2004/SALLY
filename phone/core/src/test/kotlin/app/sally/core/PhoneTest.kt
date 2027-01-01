package app.sally.core

import org.json.JSONObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhoneTest {
    private val mika = StandIn()
    private val vault = TestVault()
    private val phone = Phone(TestDb(), vault, "test")

    @AfterTest fun close() = mika.close()

    private fun ask(method: String, path: String, vararg body: Pair<String, Any?>, status: Int = 200): JSONObject {
        val answer = phone.handle(method, path, json(*body).toString())
        assertEquals(status, answer.status, answer.body.toString())
        return answer.body
    }

    private fun say(message: String, vararg more: Pair<String, Any?>): JSONObject =
        ask("POST", "/chat/stream", "message" to message, *more).getJSONArray("events").getJSONObject(1)

    @Test
    fun `it says plainly that it can't chat, and hands jobs over`() {
        val done = say("How are you?")
        assertContains(done.getString("answer"), "no AI model")
        assertEquals("handover", done.getString("route"))

        val early = say("/task Find a", "conversation_id" to done.getString("conversation_id"))
        assertContains(early.getString("answer"), "Jobs need Mika")
        assertEquals("handover", early.getString("route"))
        assertEquals(0, ask("GET", "/tasks").getJSONArray("tasks").length())

        ask("PUT", "/mika", "address" to "127.0.0.1:${mika.port}", "key" to "Bearer ${mika.key}")
        val jobs = say("/task Find a\n- Send Ada a card", "conversation_id" to done.getString("conversation_id"))
        val tasks = ask("GET", "/tasks").getJSONArray("tasks").objects()
        assertEquals(listOf("Send Ada a card", "Find a"), tasks.map { it.getString("goal") })
        assertEquals(listOf("asking", "queued"), tasks.map { it.getString("state") })
        assertTrue(tasks.all { it.getLong("message_id") == jobs.getLong("message_id") && it.getString("worker") == "mika" })
        val messages = ask("GET", "/conversations/${done.getString("conversation_id")}?user_id=x").getJSONArray("messages")
        assertEquals(6, messages.length())
    }

    @Test
    fun `trying an answer again replaces it`() {
        val first = say("Hello")
        val again = say("Hello", "conversation_id" to first.getString("conversation_id"), "retry_of" to first.getLong("message_id"))
        val messages = ask("GET", "/conversations/${first.getString("conversation_id")}").getJSONArray("messages").objects()
        assertEquals(2, messages.size)
        assertEquals(again.getLong("message_id"), messages.last().getLong("id"))
    }

    @Test
    fun `channels, drafts, pins and reactions are kept`() {
        val made = ask("POST", "/channels", "name" to " Physics ").getString("id")
        ask("PUT", "/channels/$made/draft", "text" to "half a", "reply_to" to 7)
        val chat = say("Hi", "channel" to made)
        ask("PATCH", "/conversations/${chat.getString("conversation_id")}", "pinned" to true, "title" to "Swing")
        ask("PATCH", "/messages/${chat.getLong("message_id")}", "reaction" to "👍")

        val channels = ask("GET", "/channels").getJSONArray("channels").objects()
        assertEquals(listOf("Main", "Physics"), channels.map { it.getString("name") })
        assertEquals(7, channels[1].getJSONObject("draft").getInt("reply_to"))
        ask("DELETE", "/channels/$made")
        val moved = ask("GET", "/conversations").getJSONArray("conversations").getJSONObject(0)
        assertEquals("main", moved.getString("channel"))
        assertTrue(moved.getBoolean("pinned"))
        ask("DELETE", "/channels/main", status = 400)
        ask("DELETE", "/conversations/${moved.getString("id")}")
        ask("GET", "/conversations/${moved.getString("id")}", status = 404)
    }

    @Test
    fun `notes can be found by word and by link`() {
        ask("POST", "/brain/notes", "title" to "Report outline", "text" to "Four parts", "private" to true)
        assertEquals(1, ask("GET", "/brain?q=four%20report").getJSONArray("notes").length())
        assertEquals(0, ask("GET", "/brain?q=nothing").getJSONArray("notes").length())
        assertTrue(ask("GET", "/brain/note?link=report%20outline").getBoolean("private"))
        ask("GET", "/brain/note?link=other", status = 404)
    }

    @Test
    fun `connecting tests first, and never gives the key back`() {
        assertFalse(ask("GET", "/mika").getBoolean("connected"))
        val refused = ask("PUT", "/mika", "address" to "127.0.0.1:${mika.port}", "key" to "Bearer wrong-key-1", status = 400)
        assertContains(refused.getString("detail"), "didn't accept the access token")
        assertEquals(null, vault.read("mika"))

        val about = ask("PUT", "/mika", "address" to "http://127.0.0.1:${mika.port}", "key" to "Bearer ${mika.key}")
        assertTrue(about.getBoolean("connected"))
        assertEquals("stand-in", ask("POST", "/mika/test").getString("version"))
        assertEquals("mika", ask("POST", "/tasks", "goal" to "Find a").getString("worker"))
        phone.jobs.round()
        ask("DELETE", "/mika", status = 400)

        for (path in listOf("/mika", "/tasks", "/health", "/system/stats")) {
            assertFalse(mika.key in ask("GET", path).toString(), path)
        }
    }
}
