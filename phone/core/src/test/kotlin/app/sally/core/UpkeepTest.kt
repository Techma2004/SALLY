package app.sally.core

import org.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class UpkeepTest {
    private val first = "CREATE TABLE channels (id TEXT); CREATE TABLE things (name TEXT)"
    private val second = "ALTER TABLE things ADD COLUMN size INTEGER NOT NULL DEFAULT 5"

    private fun version(db: Db) = (db.rows("PRAGMA user_version").first().values.first() as Number).toInt()

    @Test
    fun `old data moves forward, with a copy made first`() {
        val db = TestDb()
        Upkeep(db, listOf(first)).moveForward()
        db.run("INSERT INTO things (name) VALUES ('kept')")
        assertEquals(emptyList(), db.copies)

        Upkeep(db, listOf(first, second)).moveForward()
        assertEquals(listOf("before-step-2"), db.copies)
        assertEquals(mapOf<String, Any?>("name" to "kept", "size" to 5), db.rows("SELECT * FROM things").single())
        Upkeep(db, listOf(first, second)).moveForward()
        assertEquals(1, db.copies.size)
        assertEquals(2, version(db))
    }

    @Test
    fun `a step that fails changes nothing`() {
        val db = TestDb()
        Upkeep(db, listOf(first)).moveForward()
        db.run("INSERT INTO things (name) VALUES ('kept')")
        assertFailsWith<Exception> { Upkeep(db, listOf(first, "DELETE FROM things; NOT SQL")).moveForward() }
        assertEquals(1, version(db))
        assertEquals(1, db.rows("SELECT * FROM things").size)
    }

    @Test
    fun `an older app refuses newer data`() {
        val db = TestDb()
        Upkeep(db, listOf(first, second)).moveForward()
        assertFailsWith<IllegalStateException> { Upkeep(db, listOf(first)).moveForward() }
    }

    @Test
    fun `data from the first app, which had no number, is kept`() {
        val db = TestDb()
        Upkeep(db, Upkeep.STEPS.take(1)).moveForward()
        db.run("INSERT INTO notes (title, text, created_at) VALUES ('Old', 'note', 'then')")
        db.run("PRAGMA user_version = 0")
        assertEquals(1, Store(db).notes("").size)
        assertEquals("before-step-1", db.copies.first())
        assertEquals(Upkeep.STEPS.size, version(db))
    }

    @Test
    fun `a saved copy comes back whole, without Mika's key`() = StandIn().use { mika ->
        val old = Phone(TestDb(), TestVault(), "0.1")
        old.handle("PUT", "/mika", json("address" to "127.0.0.1:${mika.port}", "key" to mika.key).toString())
        old.handle("POST", "/chat/stream", json("message" to "/task Send Ada a card\nFind the news").toString())
        old.handle("POST", "/brain/notes", json("title" to "Plan", "text" to "Four parts").toString())
        val copy = old.saveCopy()
        assertFalse(mika.key in copy || mika.port.toString() in copy)

        val fresh = Phone(TestDb(), TestVault(), "0.2")
        fresh.handle("POST", "/chat/stream", json("message" to "Goes away").toString())
        assertEquals(1, fresh.bringBack(copy).body.getInt("chats"))
        val chat = fresh.handle("GET", "/conversations", null).body.getJSONArray("conversations").getJSONObject(0)
        assertEquals("/task Send Ada a card Find the news", chat.getString("title"))
        val jobs = fresh.jobs.all()
        assertEquals(setOf("stopped"), jobs.map { it.getString("state") }.toSet())
        assertContains(jobs[0].getString("result"), "did not start")
        assertEquals(null, fresh.jobs.round())
        assertEquals(0, mika.starts.size)
        assertEquals(1, fresh.handle("GET", "/brain", null).body.getJSONArray("notes").length())
    }

    @Test
    fun `a wrong or damaged copy changes nothing`() {
        val phone = Phone(TestDb(), TestVault(), "0.2")
        phone.handle("POST", "/chat/stream", json("message" to "Stays").toString())
        fun refused(text: String, why: String) {
            val answer = phone.bringBack(text)
            assertEquals(400, answer.status)
            assertContains(answer.body.getString("detail"), why)
            assertEquals(1, phone.handle("GET", "/conversations", null).body.getJSONArray("conversations").length())
        }
        refused("not json", "isn't a copy")
        refused("{}", "isn't a copy")
        refused(JSONObject(phone.saveCopy()).put("data", 99).toString(), "newer Sally")
        refused("""{"sally_copy":1,"data":1,"tables":{"chats":[{"id":"x"}]}}""", "damaged")
        StandIn().use { mika ->
            phone.handle("PUT", "/mika", json("address" to "127.0.0.1:${mika.port}", "key" to mika.key).toString())
            phone.handle("POST", "/tasks", json("goal" to "Call Dad").toString())
            refused(phone.saveCopy(), "still under way")
        }
    }
}
