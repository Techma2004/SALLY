package app.sally.core

import org.json.JSONObject
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory

/** The phone's core behind a small web server, to try the screens without a phone: gradle serve */
fun main() {
    val things = StandInProject()
    things.put(
        "aaa", "LICENSE" to "MIT License", "skills/letters/SKILL.md" to "---\nname: letters\ndescription: When you write a letter\n---\n\nStart with **Dear**.",
        "desk/.claude-plugin/plugin.json" to """{"name":"desk","description":"Desk work"}""",
        "desk/.mcp.json" to """{"mcpServers":{"Desk book":{"url":"http://127.0.0.1:8770/mcp"}}}""",
        "desk/skills/tidy/SKILL.md" to "---\nname: tidy\ndescription: When the desk is messy\n---\n\nBin it.", "desk/skills/tidy/run.sh" to "true",
    )
    // SALLY_GITHUB: another place that answers like GitHub, such as a copy of a real project.
    val project = System.getenv("SALLY_GITHUB")?.let { Project(it, "$it/raw") } ?: things.project
    val updates = Updates("http://127.0.0.1:8771", 1, "0.1-try", createTempDirectory("sally").resolve("update").toFile(), object : Installer {
        override fun problem(file: File, code: Int) = null
        override fun open(file: File) = "Android asks you next."
    })
    // A pretend voice to download, one tiny file.
    val voices = VoicePack(
        createTempDirectory("sally-voice").toFile(), "http://127.0.0.1:8771/voice",
        listOf(VoiceFile("hello.txt", 5, "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824")),
    )
    val pretend = object : Doing {
        override fun status() = "Battery: 80%."
        override fun act(name: String, details: JSONObject) = "Opened."
    }
    val phone = Phone(
        TestDb(), TestVault(), "0.1-try", updates, project = project, media = createTempDirectory("sally-media").toFile(), voices = voices, doing = pretend,
    )
    // A newer version to find, so the screens can show it.
    HttpServer.create(InetSocketAddress("127.0.0.1", 8771), 0).apply {
        createContext("/voice/hello.txt") { call ->
            call.sendResponseHeaders(200, 5)
            call.responseBody.use { it.write("hello".toByteArray()) }
        }
        createContext("/update.json") { call ->
            val bytes = (
                """{"code":2,"version":"0.2-try","file":"sally-0.2.apk","size":1,"sha256":"${"0".repeat(64)}",""" +
                    """"news":["A pretend new thing"]}"""
                ).toByteArray()
            call.sendResponseHeaders(200, bytes.size.toLong())
            call.responseBody.use { it.write(bytes) }
        }
        start()
    }
    thread(isDaemon = true) {
        while (true) Thread.sleep((phone.round() ?: 200).coerceIn(50, 200))
    }
    // Two services to connect: an open one, and one that wants a sign-in.
    StandInMcp(port = 8768)
    StandInMcp(port = 8770)
    StandInMcp(locked = true, port = 8769)
    HttpServer.create(InetSocketAddress("127.0.0.1", 5690), 0).apply {
        createContext("/") { call ->
            val answer = phone.handle(call.requestMethod, call.requestURI.toString(), call.requestBody.readBytes().decodeToString())
            val bytes = answer.body.toString().toByteArray()
            call.sendResponseHeaders(answer.status, bytes.size.toLong())
            call.responseBody.use { it.write(bytes) }
        }
        // One line for each event, and a last one with how it ended.
        createContext("/talk") { call ->
            val body = call.requestBody.readBytes().decodeToString()
            call.sendResponseHeaders(200, 0)
            call.responseBody.use { out ->
                var gone = false
                fun line(value: Any) = runCatching { out.write("$value\n".toByteArray()); out.flush() }.onFailure { gone = true }
                val problem = phone.talk(body, { gone }) { line(it) }
                line(json("status" to (problem?.status ?: 200), "body" to (problem?.body?.toString() ?: "{}")))
            }
        }
        start()
    }
}
