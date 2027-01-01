package app.sally.core

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Adds skills and plugins from a link. A plugin is a folder with skills and
 * connections, in the form that Claude Code uses (.claude-plugin/plugin.json).
 *
 * You see what's inside first, and get exactly that version. Anything that
 * would run as a program is left out and named, because a phone can't run it.
 */
class Plugins(private val db: Db, private val skills: Skills, private val connections: Connections, private val project: Project) {
    private class Server(val name: String, val address: String, val key: Boolean)

    private class Found(
        val name: String, val about: String, val skills: List<Skills.Found>, val servers: List<Server>, val left: List<String>,
        val source: String, val pin: String, val licence: String, val closed: Boolean,
    ) {
        val mark = MessageDigest.getInstance("SHA-256").digest("$name\n$about\n${skills.map { it.mark }}\n${servers.map { "${it.name} ${it.address}" }}".toByteArray())
            .joinToString("") { "%02x".format(it) }

        fun shown() = json(
            "name" to name, "about" to about, "skills" to list(skills.map { it.shown() }), "left" to list(left), "source" to source,
            "servers" to list(servers.map { json("name" to it.name, "address" to it.address, "key" to it.key) }),
            "licence" to licence, "closed" to closed, "empty" to (skills.isEmpty() && servers.isEmpty()), "mark" to mark,
        )
    }

    fun all(): List<JSONObject> = db.rows("SELECT * FROM plugins ORDER BY name COLLATE NOCASE").map {
        json("id" to it["id"], "name" to it["name"], "about" to it["about"], "source" to it["source"], "licence" to it["licence"], "left" to org.json.JSONArray(it.text("left_out")!!))
    }

    /** Shows what's behind a link. Nothing is installed. */
    fun look(link: String): JSONObject {
        val place = project.place(link) ?: return json("skill" to skills.file(link).shown())
        val version = project.at(place)
        if (PLUGIN in version.inside(place.path)) return json("plugin" to plugin(version, place.path).shown())
        if ("SKILL.md" in version.inside(place.path)) return json("skill" to skills.folder(version, place.path).shown())

        fun folders(file: String) = version.inside(place.path).filter { it.endsWith("/$file") }.map { it.removeSuffix("/$file") }
        val plugins = folders(PLUGIN)
        val alone = folders("SKILL.md").filter { skill -> plugins.none { skill.startsWith("$it/") } }
        val found = plugins.map { it to "plugin" } + alone.map { it to "skill" }
        if (found.isEmpty()) throw Problem("I found no skill or plugin there. A skill is a folder with a file called SKILL.md.")
        val root = if (place.path.isEmpty()) "" else "${place.path}/"
        return json(
            "choices" to list(
                // Those with neither skills nor connections come last: on a phone they rarely do anything.
                found.map { (path, kind) ->
                    val thin = kind == "plugin" && version.paths.none { it.startsWith("$root$path/") && (it.endsWith("/SKILL.md") || it.endsWith("/.mcp.json")) }
                    json("name" to path.substringAfterLast('/'), "kind" to kind, "thin" to thin, "link" to version.link(root + path))
                }.sortedWith(compareBy({ it.getBoolean("thin") }, { it.getString("name") })).take(300),
            ),
        )
    }

    /** Installs what you just saw, or says that it changed since. */
    fun install(link: String, mark: String): JSONObject {
        val place = project.place(link)
        val version = place?.let(project::at)
        if (version != null && PLUGIN in version.inside(place.path)) return install(plugin(version, place.path), mark)
        val found = if (version == null) skills.file(link) else skill(version, place.path)
        check(found.closed, found.mark, mark)
        return db.whole { skills.install(found) }
    }

    private fun check(closed: Boolean, now: String, seen: String) {
        if (closed) throw Problem("Its licence doesn't allow a copy in other apps, so I haven't installed it.")
        if (now != seen) throw Problem("It changed since you looked at it. Look again before you install it.", 409)
    }

    private fun install(found: Found, mark: String): JSONObject {
        check(found.closed, found.mark, mark)
        val had = db.rows("SELECT * FROM plugins WHERE name = ?", found.name).firstOrNull()
        if (had != null && had.text("source") != found.source) throw Problem("You already have another plugin called ${found.name}. Remove that one first.")
        val id = had?.text("id") ?: newId()
        db.whole {
            db.run("DELETE FROM plugins WHERE id = ?", id)
            db.run(
                "INSERT INTO plugins (id, name, about, source, pin, licence, mark, left_out, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, found.name, found.about, found.source, found.pin, found.licence, found.mark, list(found.left).toString(), nowText(),
            )
            // A skill that the new version dropped goes too.
            val names = found.skills.map { it.name }
            for (row in skills.rows()) if (row.text("plugin") == id && row.text("name") !in names) skills.remove(row.text("id")!!)
            for (skill in found.skills) skills.install(skill, id)
        }
        val words = mutableListOf<String>()
        for (server in found.servers) {
            if (connections.has(server.address)) continue
            if (server.key) {
                words += "${server.name} needs an access token: add it under Connections, as another MCP server at ${server.address}."
                continue
            }
            try {
                val added = connections.add(server.name, server.address, "")
                connections.belongs(added.getString("id"), id)
                if (added.getString("state") == "sign-in") words += "${server.name} needs you to sign in, under Connections."
            } catch (problem: Problem) {
                words += problem.message!!
            }
        }
        return json("id" to id, "name" to found.name, "words" to list(words))
    }

    /** Takes out the plugin, its skills and the connections it added. */
    fun remove(id: String) {
        for (server in connections.of(id)) connections.remove(server)
        db.whole {
            db.run("DELETE FROM skills WHERE plugin = ?", id)
            db.run("DELETE FROM plugins WHERE id = ?", id)
        }
    }

    /** Looks for a newer version. It goes in only after you've seen it. */
    fun newer(id: String): JSONObject {
        val row = db.rows("SELECT * FROM plugins WHERE id = ?", id).firstOrNull() ?: throw Problem("That plugin isn't there any more.", 404)
        val place = project.place(row.text("source")!!)!!
        val version = project.at(place)
        if (PLUGIN !in version.inside(place.path)) throw Problem("The plugin isn't at its link any more. Yours keeps working.")
        val found = plugin(version, place.path)
        return if (found.mark == row.text("mark")) json("same" to true) else json("plugin" to found.shown())
    }

    fun newerSkill(id: String): JSONObject {
        val row = skills.row(id)
        val source = row.text("source") ?: throw Problem("You wrote this one, so there is nothing to look for.")
        val place = project.place(source)
        val found = if (place == null) skills.file(source) else skill(project.at(place), place.path)
        return if (skills.same(row, found)) json("same" to true) else json("skill" to found.shown())
    }

    private fun skill(version: Project.Version, path: String): Skills.Found {
        if ("SKILL.md" !in version.inside(path)) throw Problem("The skill isn't at its link any more.")
        return skills.folder(version, path)
    }

    private fun plugin(version: Project.Version, path: String): Found {
        val root = if (path.isEmpty()) "" else "$path/"
        val inside = version.inside(path)
        val about = read(version.read(root + PLUGIN))
        val texts = inside.filter { it == "SKILL.md" || it.endsWith("/SKILL.md") }.take(30)
            .map { skills.folder(version, (root + it).removeSuffix("SKILL.md").trimEnd('/')) }
        if (texts.map { it.name }.toSet().size < texts.size) throw Problem("Two skills in that plugin have the same name, so I can't add it.")

        val listed = about.optJSONObject("mcpServers") ?: if (".mcp.json" in inside) read(version.read("$root.mcp.json")).let { it.optJSONObject("mcpServers") ?: it } else JSONObject()
        val servers = mutableListOf<Server>()
        val left = mutableListOf<String>()
        for (name in listed.fields().sorted()) {
            val one = listed.optJSONObject(name) ?: continue
            val address = one.text("url")?.takeIf { '$' !in it }?.let(Connections::address)
            if (address == null) left += "The connection $name, which runs as a program on a computer" else servers += Server(name, address, one.has("headers"))
        }
        fun count(folder: String, one: String, more: String) = inside.count { it.startsWith("$folder/") && it.endsWith(".md") }.let { if (it > 0) left += if (it == 1) "1 $one" else "$it $more" }
        count("commands", "command", "commands")
        count("agents", "agent", "agents")
        if (inside.any { it.startsWith("hooks/") } || about.has("hooks")) left += "Hooks, which run programs by themselves"
        if (texts.any { it.left.isNotEmpty() } || inside.any { it.startsWith("scripts/") || it.startsWith("bin/") }) left += "Scripts and other files, which need Sally on your PC"

        val (licence, closed) = Project.named(version.licence(path) ?: about.text("license").orEmpty())
        return Found(
            skills.name(about.text("name").orEmpty()), about.text("description").orEmpty().take(1_000), texts, servers, left,
            version.link(path), version.sha, licence, closed || texts.any { it.closed },
        )
    }

    private fun read(text: String) = runCatching { JSONObject(text) }.getOrNull() ?: throw Problem("That plugin's own list can't be read, so I can't add it.")

    private companion object {
        const val PLUGIN = ".claude-plugin/plugin.json"
    }
}
