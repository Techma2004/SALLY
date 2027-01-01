package app.sally.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VoiceTest {
    private val served = mutableMapOf<String, ByteArray>()
    private val asked = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { call ->
            val path = call.requestURI.path.trim('/')
            asked += path
            val bytes = served[path]
            call.sendResponseHeaders(if (bytes == null) 404 else 200, bytes?.size?.toLong() ?: -1)
            call.responseBody.use { out -> bytes?.let(out::write) }
        }
        start()
    }
    private val folder = createTempDirectory("sally").toFile()

    @AfterTest fun close() { server.stop(0); folder.deleteRecursively() }

    private val model = "a pretend model".toByteArray()
    private val words = "pretend words".toByteArray()

    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    private fun git(bytes: ByteArray) = MessageDigest.getInstance("SHA-1")
        .digest("blob ${bytes.size}\u0000".toByteArray() + bytes).joinToString("") { "%02x".format(it) }

    private val files = listOf(
        VoiceFile("onnx/model.onnx", model.size.toLong(), sha256(model)),
        VoiceFile("words.json", words.size.toLong(), git(words)),
    )

    private fun pack() = VoicePack(File(folder, "voice"), "http://127.0.0.1:${server.address.port}", files)

    private fun offer() {
        served["onnx/model.onnx"] = model
        served["words.json"] = words
    }

    @Test
    fun `the voice arrives whole, is checked, and can be removed`() {
        offer()
        val pack = pack()
        assertFalse(pack.ready)
        assertEquals("none", pack.now().getString("state"))
        pack.get()

        assertTrue(pack.ready)
        assertEquals((model.size + words.size).toLong(), pack.now().getLong("had"))
        assertContentEquals(model, File(pack.where, "onnx/model.onnx").readBytes())
        assertTrue(pack().ready)
        pack.remove()
        assertFalse(pack.ready)
        assertFalse(pack.where.exists())
    }

    @Test
    fun `a changed file is thrown away, and only it is fetched again`() {
        offer()
        served["words.json"] = "PRETEND words".toByteArray()
        val pack = pack()
        pack.get()
        assertFalse(pack.ready)
        assertEquals("failed", pack.now().getString("state"))
        assertTrue(pack.now().getString("problem").contains("damaged"))
        assertFalse(File(pack.where, "words.json").exists())

        offer()
        asked.clear()
        pack.get()
        assertTrue(pack.ready)
        assertEquals(listOf("words.json"), asked)
    }

    @Test
    fun `the real voice is pinned and of the size the notes say`() {
        assertTrue(VoicePack.FILES.all { it.print.length == 40 || it.print.length == 64 })
        assertEquals(179_341_216L, VoicePack(folder).size)
    }

    @Test
    fun `text is tidied and marked with its language before it is spoken`() {
        assertEquals("<en>Well done, see you at 10.</en>", Supertonic.prepare("Well done 🎉 , see  you at 10"))
        assertEquals("<en>\"Yes\" - it's here!</en>", Supertonic.prepare("“Yes” — it’s here!"))
        assertTrue(Supertonic.prepare("Привет").startsWith("<na>"))
    }

    @Test
    fun `a long answer is cut at sentences, with a short first piece`() {
        val pieces = Supertonic.pieces("Hi there. " + "This is a sentence about tides. ".repeat(20) + "\n- One\n- Two")
        assertEquals("Hi there.", pieces.first())
        assertTrue(pieces.size > 3)
        assertTrue(pieces.all { it.length <= 250 })
        assertTrue(Supertonic.pieces("word ".repeat(200)).all { it.length <= 240 })
        assertEquals(emptyList(), Supertonic.pieces(" - \n ... "))
    }

    @Test
    fun `you choose the voice, and the phone's own reads until Supertonic is here`() {
        offer()
        val pack = pack()
        val phone = Phone(TestDb(), TestVault(), "test", voices = pack)
        fun ask(method: String, path: String, body: JSONObject? = null) = phone.handle(method, path, body?.toString()).body

        assertEquals("phone", ask("GET", "/speech").getString("chosen"))
        ask("PUT", "/speech", json("chosen" to "supertonic", "speaker" to "M1"))
        assertNull(phone.speaker())
        pack.get()
        assertNotNull(phone.speaker())
        assertEquals("M1", phone.speaker())
        assertEquals("Supertonic", ask("GET", "/settings").getString("voice"))
        ask("PUT", "/speech", json("chosen" to "phone"))
        assertNull(phone.speaker())
        assertFalse(Phone(TestDb(), TestVault(), "test").handle("GET", "/speech", null).body.getBoolean("can"))
    }
}
