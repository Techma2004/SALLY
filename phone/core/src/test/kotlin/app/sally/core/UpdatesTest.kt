package app.sally.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class UpdatesTest {
    private val app = ByteArray(300_000) { (it % 251).toByte() }
    private var files = mutableMapOf<String, ByteArray>()
    private val heard = mutableListOf<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { call ->
            heard += call.requestHeaders.entries.joinToString { "${it.key}: ${it.value}" }
            val file = files[call.requestURI.path.trim('/')]
            call.sendResponseHeaders(if (file == null) 404 else 200, file?.size?.toLong() ?: -1)
            call.responseBody.use { out -> file?.let(out::write) }
        }
        start()
    }
    private var refusal: String? = null
    private val opened = mutableListOf<File>()
    private val folder = createTempDirectory("sally").toFile()
    private val updates = Updates("http://127.0.0.1:${server.address.port}", 200, "0.2.0", File(folder, "update"), object : Installer {
        override fun problem(file: File, code: Int) = refusal
        override fun open(file: File) = "opened".also { opened += file }
    })

    @AfterTest fun close() { server.stop(0); folder.deleteRecursively() }

    private fun installer() = object : Installer {
        override fun problem(file: File, code: Int) = refusal
        override fun open(file: File) = "opened"
    }

    @Test
    fun `it looks once a day, tells you once, and remembers what it saw`() {
        var now = 100_000_000L
        val home = "http://127.0.0.1:${server.address.port}"
        fun app() = Updates(home, 200, "0.2.0", File(folder, "update"), installer(), File(folder, "wishes.json")) { now }
        val first = app()
        offer()
        assertEquals("0.2.1", first.look())
        assertEquals("found", first.now().getString("state"))
        assertNull(first.look())

        // Started again: still there, and still told.
        val again = app()
        assertEquals("found", again.now().getString("state"))
        now += 25 * 60 * 60 * 1000L
        assertNull(again.look())
    }

    @Test
    fun `a look you did not ask for stays quiet when it fails or is switched off`() {
        assertNull(updates.look())
        assertEquals("idle", updates.now().getString("state"))
        assertTrue(updates.now().isNull("problem"))

        updates.choose(json("tell" to false))
        offer()
        assertNull(updates.look())
        assertEquals("idle", updates.now().getString("state"))
    }

    private fun offer(code: Int = 201, file: String = "sally-0.2.1.apk", bytes: ByteArray = app, change: (JSONObject) -> Unit = {}) {
        val sha = MessageDigest.getInstance("SHA-256").digest(app).joinToString("") { "%02x".format(it) }
        files[file] = bytes
        files["update.json"] = json(
            "code" to code, "version" to "0.2.1", "file" to file, "size" to app.size, "sha256" to sha, "news" to list(listOf("Better")),
        ).also(change).toString().toByteArray()
    }

    private fun download(): JSONObject {
        updates.download()
        repeat(200) { if (updates.now().getString("state") != "downloading") return updates.now() else Thread.sleep(20) }
        error("never ended")
    }

    @Test
    fun `it finds, downloads and hands over a newer version`() {
        offer()
        val found = updates.check()
        assertEquals("found", found.getString("state"))
        assertEquals("Better", found.getJSONObject("found").getJSONArray("news").getString(0))
        assertEquals("ready", download().getString("state"))
        assertEquals("opened", updates.install().getString("word"))
        assertEquals(app.toList(), opened.single().readBytes().toList())
        // Nothing about the phone goes along.
        assertEquals(2, heard.size)
        for (request in heard) {
            assertContains(request, "[Sally]")
            assertFalse("Linux" in request || "Java" in request || "0.2.0" in request, request)
        }
    }

    @Test
    fun `an equal or older version is never offered`() {
        for (code in listOf(200, 6)) {
            offer(code)
            assertEquals("current", updates.check().getString("state"))
            assertFailsWith<Problem> { updates.download() }
        }
    }

    @Test
    fun `it says so when there is no connection, or no update page yet`() {
        assertContains(updates.check().getString("problem"), "no updates")
        server.stop(0)
        assertContains(updates.check().getString("problem"), "internet connection")
    }

    @Test
    fun `a damaged, cut or changed file never reaches the installer`() {
        offer(bytes = app.copyOf().also { it[5] = 0 })
        updates.check()
        assertContains(download().getString("problem"), "damaged")
        offer(bytes = app.copyOf(1000))
        assertContains(download().getString("problem"), "download stopped")
        offer(bytes = app + app)
        assertContains(download().getString("problem"), "damaged")
        assertFailsWith<Problem> { updates.install() }

        offer()
        assertEquals("ready", download().getString("state"))
        File(folder, "update/sally-0.2.1.apk").appendText("x")
        assertContains(updates.install().getString("problem"), "changed after")
        assertEquals(0, opened.size)
    }

    @Test
    fun `a file signed by someone else is refused`() {
        offer()
        updates.check()
        refusal = "not from the same maker"
        assertEquals("not from the same maker", download().getString("problem"))
        assertFalse(File(folder, "update").exists())
    }

    @Test
    fun `an odd update list is refused`() {
        for (file in listOf("../sally.apk", "https://example.com/a.apk", "sally.exe")) {
            offer(file = file)
            assertContains(updates.check().getString("problem"), "can't be read")
        }
        offer { it.put("sha256", "short") }
        assertContains(updates.check().getString("problem"), "can't be read")
    }

    private val home get() = "http://127.0.0.1:${server.address.port}"
    private val android = object : Installer {
        override fun problem(file: File, code: Int) = refusal
        override fun open(file: File) = "opened"
    }
    private fun again() = Updates(home, 200, "0.2.0", File(folder, "update"), android)

    @Test
    fun `mirrors are off at first, come in your order, and GitHub stays last`() {
        val page = updates.now()
        assertFalse(page.getBoolean("mirrored") || page.getBoolean("auto"))
        assertEquals(3, page.getJSONArray("mirrors").length())
        val mine = listOf(json("name" to "Mine", "address" to "https://mirror.example"), json("address" to "https://b.example/x/"))
        updates.choose(json("mirrored" to true, "mirrors" to list(mine)))
        val kept = again().now()
        assertEquals("""[{"address":"https://mirror.example/","name":"Mine"},{"address":"https://b.example/x/","name":"b.example"}]""", sorted(kept))
        assertEquals("127.0.0.1", kept.getString("last"))
        for (bad in listOf("http://mirror.example/", "https://localhost/", "https://me:pw@a.example/", "https://a.example/?x=", "")) {
            assertFailsWith<Problem>(bad) { updates.choose(json("mirrors" to list(listOf(json("address" to bad))))) }
        }
        updates.choose(json("mirrors" to list(listOf<Any>())))
        assertEquals(0, again().now().getJSONArray("mirrors").length())
        assertEquals("GH-Proxy", updates.restore().getJSONArray("mirrors").getJSONObject(0).getString("name"))
    }

    private fun sorted(page: JSONObject) =
        page.getJSONArray("mirrors").objects().joinToString(",", "[", "]") { """{"address":"${it.getString("address")}","name":"${it.getString("name")}"}""" }

    @Test
    fun `a mirror with a wrong file is passed over, and the list never comes from one`() {
        offer()
        updates.check()
        val path = "$home/sally-0.2.1.apk"
        // The mirrors in this test live on the same server, so the usual https rule is written around.
        File(folder, "update.json").writeText(
            json("mirrored" to true, "mirrors" to list(listOf("bad" to "$home/bad/", "good" to "$home/good/").map { json("name" to it.first, "address" to it.second) })).toString(),
        )
        files["bad/$path"] = app.copyOf().also { it[9] = 1 }
        files["good/$path"] = app
        val updates = again().also { it.check() }
        updates.download()
        while (updates.now().getString("state") == "downloading") Thread.sleep(20)
        assertEquals("ready" to "good", updates.now().getString("state") to updates.now().getString("from"))
        files.remove("good/$path")
        File(folder, "update").deleteRecursively()
        val direct = again().also { it.check(); it.download() }
        while (direct.now().getString("state") == "downloading") Thread.sleep(20)
        assertEquals("127.0.0.1", direct.now().getString("from"))
    }

    @Test
    fun `by itself it downloads only when you switched that on, and never installs`() {
        offer()
        assertEquals(null, updates.byItself())
        assertEquals(0, heard.size)
        updates.choose(json("auto" to true))
        assertEquals("0.2.1", updates.byItself())
        // Still there when the app starts again, and no second download.
        val asked = heard.size
        assertEquals("ready", again().now().getString("state"))
        assertEquals("0.2.1", again().byItself())
        assertEquals(asked, heard.size)
        assertEquals(0, opened.size)
    }
}
