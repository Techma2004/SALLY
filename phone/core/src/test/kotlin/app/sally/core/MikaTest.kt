package app.sally.core

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MikaTest {
    @Test
    fun `it finds the port in what Mika shows`() {
        assertEquals(8765, Mika.portIn(""))
        assertEquals(8765, Mika.portIn("127.0.0.1"))
        assertEquals(9001, Mika.portIn("9001"))
        assertEquals(9001, Mika.portIn("http://127.0.0.1:9001/mcp"))
        assertEquals(8765, Mika.portIn("http://192.168.1.20:8765"))
        assertEquals(8765, Mika.portIn("localhost"))
        assertNull(Mika.portIn("https://example.com:8765"))
        assertNull(Mika.portIn("80"))
    }

    @Test
    fun `it finds the key in what Mika copies`() {
        assertEquals("abc-DEF_123456", Mika.keyIn("Bearer abc-DEF_123456"))
        assertEquals("abc-DEF_123456", Mika.keyIn("  abc-DEF_123456\n"))
        assertEquals("abc-DEF_123456", Mika.keyIn("Authorization: Bearer abc-DEF_123456"))
        assertEquals(
            "abc-DEF_123456",
            Mika.keyIn("""{"mcpServers":{"mika":{"url":"http://10.0.0.2:8765/mcp","headers":{"Authorization":"Bearer abc-DEF_123456"}}}}"""),
        )
        assertNull(Mika.keyIn("two words"))
        assertNull(Mika.keyIn(""))
    }

    @Test
    fun `a failed connection says why, and never repeats the key`() = StandIn().use { mika ->
        assertEquals("stand-in", mika.link().check().version)

        val wrong = assertFailsWith<WorkerTrouble.KeyRefused> { mika.link("not-the-key-999").check() }
        assertContains(wrong.message!!, "didn't accept the access token")
        assertFalse("not-the-key-999" in wrong.message!!)

        mika.abilities = listOf("tasks")
        assertContains(assertFailsWith<WorkerTrouble.Refused> { mika.link().check() }.message!!, "too old")

        val port = mika.port
        mika.close()
        val gone = assertFailsWith<WorkerTrouble.Unreachable> { Mika(port, { "key-key-key" }).check() }
        assertFalse(gone.maybeArrived)
        assertContains(gone.message!!, "Connect through Wi-Fi")
        assertEquals(0, mika.origins)
    }

    @Test
    fun `it reads every state Mika has`() = StandIn().use { mika ->
        fun look(vararg values: Pair<String, Any?>) = mika.put("a", *values).let { mika.link().look("a") }

        assertEquals("Reading", look("status" to "running", "progress" to "Reading").step)
        assertEquals(Look.State.WORKING, look("status" to "queued").state)
        assertEquals(Look.State.WORKING, look("status" to "paused").state)
        val question = look("status" to "waiting_for_answer", "question" to "Which Ada?", "options" to list(listOf("Ada O", "Ada B"))).ask!!
        assertEquals(listOf("question", "Which Ada?"), listOf(question.kind, question.quote))
        assertEquals(listOf("Ada O", "Ada B"), question.options)
        assertEquals("phone", look("status" to "waiting_on_phone", "app" to "Bank", "message" to "Confirm it").ask!!.kind)
        assertContains(look("status" to "done", "answer" to "It's sunny", "verified" to false).result!!, "check it")
        assertEquals("No network", look("status" to "failed", "reason" to "No network").error)
        assertContains(look("status" to "failed", "failure_kind" to "interrupted").error!!, "Mika was closed")
        assertEquals(Look.State.STOPPED, look("status" to "cancelled").state)
    }
}
