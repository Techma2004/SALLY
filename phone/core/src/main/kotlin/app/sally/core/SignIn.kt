package app.sally.core

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Signs in to a service in your own browser (OAuth 2.1 with PKCE). Your password
 * goes to the service's own page. Sally only gets a key that you can take back.
 */
class SignIn(private val server: String, private val name: String) {
    /** Where to sign in, and what's needed to finish it. */
    class Started(val page: String, val host: String, internal val state: String, internal val secret: String, internal val back: String, internal val about: JSONObject)

    /** Finds the service's sign-in page, and introduces Sally to it. */
    fun start(challenge: String?, back: String): Started {
        val resource = resource(challenge)
        val issuer = resource?.optJSONArray("authorization_servers")?.optString(0)?.takeIf { it.isNotEmpty() }
        // Older servers are their own sign-in service, and say nothing about it.
        val service = service(issuer ?: origin(server), certain = issuer != null) ?: throw LinkTrouble.Failed(
            "$name doesn't say how to sign in. If it gives you an access key, use that instead.",
        )
        val page = safe(service.text("authorization_endpoint"))
        val keys = safe(service.text("token_endpoint"))
        if (page == null || keys == null) throw LinkTrouble.Failed("$name's sign-in page isn't safe to use, so I stopped.")

        val scopes = part(challenge, "scope")
            ?: resource?.optJSONArray("scopes_supported")?.let { all -> (0 until all.length()).joinToString(" ") { all.getString(it) } }?.ifEmpty { null }
        val client = register(service, back, scopes)
        val state = secret()
        val secret = secret()
        val whole = resource?.text("resource")?.takeIf { server.startsWith(it.trimEnd('/')) } ?: server
        val about = json(
            "client_id" to client.getString("client_id"), "client_secret" to client.text("client_secret"),
            "keys" to keys, "resource" to whole, "issuer" to service.text("issuer"),
            "names_itself" to service.optBoolean("authorization_response_iss_parameter_supported"),
        )
        val asked = mutableListOf(
            "response_type" to "code", "client_id" to about.getString("client_id"), "redirect_uri" to back,
            "state" to state, "code_challenge" to coded(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray())),
            "code_challenge_method" to "S256", "resource" to whole,
        )
        scopes?.let { asked += "scope" to it }
        return Started(page + (if ('?' in page) "&" else "?") + form(asked), URI(page).host, state, secret, back, about)
    }

    /** What the browser brought back, turned into a key for this one service. */
    fun finish(started: Started, came: Map<String, String>): JSONObject {
        if (came["state"] != started.state) throw LinkTrouble.Failed("That sign-in wasn't the one I started, so I stopped.")
        val issuer = started.about.text("issuer")
        if ((came["iss"] ?: issuer) != issuer || (came["iss"] == null && started.about.optBoolean("names_itself"))) {
            throw LinkTrouble.Failed("Another service answered the sign-in, so I stopped.")
        }
        if (came["error"] == "access_denied") throw LinkTrouble.Failed("You didn't allow it, so $name isn't connected.")
        val code = came["code"] ?: throw LinkTrouble.Failed("$name didn't finish the sign-in. Try again.")
        return keys(
            started.about, "grant_type" to "authorization_code", "code" to code,
            "redirect_uri" to started.back, "code_verifier" to started.secret,
        )
    }

    /** A new key in place of one that ran out. Null: you have to sign in again. */
    fun renew(keys: JSONObject): JSONObject? {
        val again = keys.text("refresh") ?: return null
        return try {
            keys(keys, "grant_type" to "refresh_token", "refresh_token" to again)
        } catch (refused: Refused) {
            null
        }
    }

    private class Refused(message: String) : Exception(message)

    private fun keys(about: JSONObject, vararg values: Pair<String, String>): JSONObject {
        val asked = values.toMutableList()
        asked += "client_id" to about.getString("client_id")
        asked += "resource" to about.getString("resource")
        about.text("client_secret")?.let { asked += "client_secret" to it }
        val (status, answer) = post(about.getString("keys"), form(asked), "application/x-www-form-urlencoded")
        val key = answer?.text("access_token")
        if (status !in 200..299 || key == null) {
            if (status in 400..499 && values.first().second == "refresh_token") throw Refused("over")
            throw LinkTrouble.Failed("$name didn't finish the sign-in. Try again.")
        }
        val until = answer.long("expires_in")?.let { System.currentTimeMillis() + it * 1_000 }
        return JSONObject(about.toString()).put("access", key).put("until", until ?: JSONObject.NULL)
            .put("refresh", answer.text("refresh_token") ?: about.text("refresh") ?: JSONObject.NULL)
    }

    /* ---------- finding the way ---------- */

    private fun resource(challenge: String?): JSONObject? {
        val uri = URI(server)
        val root = origin(server) + "/.well-known/oauth-protected-resource"
        val places = listOfNotNull(part(challenge, "resource_metadata"), root + uri.path.orEmpty().trimEnd('/'), root).distinct()
        return places.firstNotNullOfOrNull { get(it) }
    }

    private fun service(issuer: String, certain: Boolean): JSONObject? {
        if (safe(issuer) == null) return null
        val root = origin(issuer)
        val path = URI(issuer).path.orEmpty().trimEnd('/')
        val places = listOf(
            "$root/.well-known/oauth-authorization-server$path", "$root/.well-known/openid-configuration$path",
            "$root$path/.well-known/openid-configuration",
        ).distinct()
        // A page may only speak for the service it's found at.
        return places.firstNotNullOfOrNull { place ->
            get(place)?.takeIf { it.text("issuer")?.trimEnd('/') == issuer.trimEnd('/') || (!certain && it.isNull("issuer")) }
        }
    }

    private fun register(service: JSONObject, back: String, scopes: String?): JSONObject {
        val place = safe(service.text("registration_endpoint"))
            ?: throw LinkTrouble.Failed("$name only lets apps sign in that it has approved, and Sally isn't one yet. If it gives you an access key, use that instead.")
        val me = json(
            "client_name" to "Sally", "redirect_uris" to list(listOf(back)), "application_type" to "native",
            "grant_types" to list(listOf("authorization_code", "refresh_token")), "response_types" to list(listOf("code")),
            "token_endpoint_auth_method" to "none",
        )
        scopes?.let { me.put("scope", it) }
        val (status, answer) = post(place, me.toString(), "application/json")
        if (status !in 200..299 || answer?.text("client_id") == null) {
            throw LinkTrouble.Failed("$name didn't accept Sally as an app. Some services only let in apps they've approved. If it gives you an access key, use that instead.")
        }
        return answer
    }

    /* ---------- small things ---------- */

    private fun get(place: String): JSONObject? {
        val at = safe(place) ?: return null
        val (status, answer) = talk(at, null, null)
        return answer.takeIf { status == 200 }
    }

    private fun post(place: String, body: String, kind: String) = talk(place, body, kind)

    private fun talk(place: String, body: String?, kind: String?): Pair<Int, JSONObject?> {
        val line = URL(place).openConnection() as HttpURLConnection
        try {
            line.instanceFollowRedirects = false
            line.connectTimeout = 15_000
            line.readTimeout = 30_000
            line.setRequestProperty("Accept", "application/json")
            line.setRequestProperty("User-Agent", "Sally")
            line.setRequestProperty("MCP-Protocol-Version", Mcp.NEW)
            if (body != null) {
                line.doOutput = true
                line.setRequestProperty("Content-Type", kind)
                line.outputStream.use { it.write(body.toByteArray()) }
            }
            val status = line.responseCode
            val text = (if (status >= 400) line.errorStream else line.inputStream)?.use { it.start(500_000) }
            return status to runCatching { JSONObject(text!!) }.getOrNull()
        } catch (error: IOException) {
            throw LinkTrouble.Failed("I can't reach $name's sign-in. Check your internet connection, then try again.")
        } finally {
            line.disconnect()
        }
    }

    companion object {
        /** Only https, except for this same device. */
        fun safe(address: String?): String? {
            val uri = runCatching { URI(address!!) }.getOrNull() ?: return null
            val fine = uri.userInfo == null && !uri.host.isNullOrEmpty() && (uri.scheme == "https" || (uri.scheme == "http" && uri.host == "127.0.0.1"))
            return address.takeIf { fine }
        }

        private fun origin(address: String) = URI(address).let { "${it.scheme}://${it.rawAuthority}" }

        private fun part(challenge: String?, name: String) =
            challenge?.let { Regex("(?:^|[\\s,])$name=\"([^\"]*)\"").find(it)?.groupValues?.get(1)?.ifEmpty { null } }

        private fun secret() = coded(ByteArray(32).also { SecureRandom().nextBytes(it) })
        private fun coded(bytes: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        private fun form(values: List<Pair<String, String>>) =
            values.joinToString("&") { (name, value) -> "$name=${URLEncoder.encode(value, "UTF-8")}" }
    }
}

/** Waits on this phone for the browser to come back from a sign-in, once. */
class Doorway : AutoCloseable {
    private val socket = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    val address = "http://127.0.0.1:${socket.localPort}/signed-in"

    /** What came back, or null after [wait] or close(). */
    fun wait(wait: Long): Map<String, String>? {
        val end = System.currentTimeMillis() + wait
        while (true) {
            val left = (end - System.currentTimeMillis()).toInt()
            if (left <= 0) return null
            try {
                socket.soTimeout = left
                socket.accept().use { visitor ->
                    visitor.soTimeout = 5_000
                    val asked = visitor.getInputStream().bufferedReader().readLine().orEmpty().split(' ').getOrElse(1) { "" }
                    val fits = asked.startsWith("/signed-in?")
                    visitor.getOutputStream().write(if (fits) DONE else NOTHING)
                    if (fits) {
                        return asked.substringAfter('?').split('&').filter { '=' in it }
                            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                    }
                }
            } catch (late: SocketTimeoutException) {
                continue
            } catch (closed: IOException) {
                if (socket.isClosed) return null
            }
        }
    }

    override fun close() = socket.close()

    private companion object {
        val DONE = page(
            "200 OK",
            "<!doctype html><meta name=viewport content=\"width=device-width\"><title>Sally</title>" +
                "<body style=\"font:18px sans-serif;margin:15vh 24px\"><h1>Go back to Sally</h1><p>You can close this page.</p>" +
                "<p><a href=\"intent://back#Intent;scheme=sally;package=app.sally.station;end\">Open Sally</a></p>",
        )
        val NOTHING = page("404 Not Found", "")

        fun page(status: String, html: String) =
            "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.toByteArray().size}\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n$html".toByteArray()
    }
}
