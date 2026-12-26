package app.sally.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Reads public projects on GitHub, where skills and plugins live. It only ever reads. */
class Project(private val github: String = "https://api.github.com", private val raw: String = "https://raw.githubusercontent.com") {
    class Place(val repo: String, val ref: String, val path: String)

    /** "github.com/owner/repo", with or without a branch and a folder. */
    fun place(link: String): Place? {
        val uri = runCatching { URI(link.trim().let { if ("://" in it) it else "https://$it" }) }.getOrNull() ?: return null
        if (uri.host?.removePrefix("www.") != "github.com") return null
        val parts = uri.path.trim('/').split('/')
        if (parts.size < 2) throw Problem("That link names no project. Copy the address of the skill's folder on GitHub.")
        val repo = "${parts[0]}/${parts[1].removeSuffix(".git")}"
        if (!Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+").matches(repo)) throw Problem("That link doesn't look right.")
        val rest = if (parts.getOrNull(2) in setOf("tree", "blob")) parts.drop(3) else emptyList()
        return Place(repo, rest.firstOrNull() ?: "HEAD", rest.drop(1).joinToString("/").removeSuffix("SKILL.md").trimEnd('/'))
    }

    /** One exact version of a project, and its files. Later changes don't reach you by themselves. */
    fun at(place: Place): Version {
        val sha = JSONObject(get("$github/repos/${place.repo}/commits/${place.ref}")).getString("sha")
        val tree = JSONObject(get("$github/repos/${place.repo}/git/trees/$sha?recursive=1"))
        if (tree.optBoolean("truncated")) throw Problem("That project is too big for me to look through.")
        return Version(place, sha, (tree.optJSONArray("tree") ?: JSONArray()).objects().filter { it.text("type") == "blob" }.map { it.getString("path") })
    }

    inner class Version(val place: Place, val sha: String, val paths: List<String>) {
        fun read(file: String) = get("$raw/${place.repo}/$sha/" + file.split('/').joinToString("/") { URI(null, null, it, null).rawPath })

        fun link(path: String) = "https://github.com/${place.repo}/tree/${place.ref}/$path".trimEnd('/')

        /** The files in a folder, without the folder's own path. */
        fun inside(path: String) = if (path.isEmpty()) paths else paths.filter { it.startsWith("$path/") }.map { it.removePrefix("$path/") }

        /** The licence in the folder itself, or the one of the whole project. */
        fun licence(path: String): String? =
            (inside(path).firstOrNull(::isLicence)?.let { if (path.isEmpty()) it else "$path/$it" } ?: paths.firstOrNull(::isLicence))?.let(::read)
    }

    fun get(place: String): String {
        val line = URL(place).openConnection() as HttpURLConnection
        try {
            line.instanceFollowRedirects = false
            line.connectTimeout = 15_000
            line.readTimeout = 30_000
            line.setRequestProperty("User-Agent", "Sally")
            val host = URI(place).host
            when (line.responseCode) {
                200 -> return line.inputStream.use { it.start(4_000_000) }
                404, 422 -> throw Problem("There is nothing at that link. Check it, or whether the project is public.")
                403, 429 -> throw Problem("$host says it's too much right now. Wait a while, then try again.")
                else -> throw Problem("$host didn't give me the skill. Try again later.")
            }
        } catch (error: IOException) {
            throw Problem("I can't reach that link. Check your internet connection, then try again.")
        } finally {
            line.disconnect()
        }
    }

    companion object {
        fun isLicence(path: String) = '/' !in path && Regex("(?i)licen[cs]e(\\.(md|txt))?").matches(path)

        /** What a licence is called, and whether it forbids a copy here. */
        fun named(said: String): Pair<String, Boolean> {
            val name = when {
                "Apache License" in said || said.startsWith("Apache-2.0") -> "Apache 2.0"
                "MIT License" in said || said.trim() == "MIT" -> "MIT"
                said.isBlank() -> "None given"
                else -> said.trim().lines().first { it.isNotBlank() }.trim().take(120)
            }
            return name to ("all rights reserved" in said.lowercase() && name !in setOf("Apache 2.0", "MIT") || "proprietary" in said.lowercase())
        }
    }
}
