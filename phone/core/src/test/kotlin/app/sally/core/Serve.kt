package app.sally.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlin.concurrent.thread

/** The phone's core behind a small web server, to try the screens without a phone: gradle serve */
fun main() {
    val phone = Phone(TestDb(), TestVault(), "0.1-try")
    thread(isDaemon = true) {
        while (true) Thread.sleep((phone.jobs.round() ?: 200).coerceIn(50, 200))
    }
    HttpServer.create(InetSocketAddress("127.0.0.1", 5690), 0).apply {
        createContext("/") { call ->
            val answer = phone.handle(call.requestMethod, call.requestURI.toString(), call.requestBody.readBytes().decodeToString())
            val bytes = answer.body.toString().toByteArray()
            call.sendResponseHeaders(answer.status, bytes.size.toLong())
            call.responseBody.use { it.write(bytes) }
        }
        start()
    }
}
