package app.sally.core

import com.sun.net.httpserver.HttpServer
import org.json.JSONObject
import java.io.File
import java.net.InetSocketAddress
import java.security.MessageDigest
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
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
}
