package app.sally.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.concurrent.thread

/** The phone's core behind a small web server, to try the screens without a phone: gradle serve */
fun main() {
    val phone = Phone(TestDb(), TestVault(), "0.1-try")
    thread(isDaemon = true) {
        while (true) Thread.sleep((phone.round() ?: 200).coerceIn(50, 200))
    }
    // Two services to connect: an open one, and one that wants a sign-in.
    StandInMcp(port = 8768)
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
