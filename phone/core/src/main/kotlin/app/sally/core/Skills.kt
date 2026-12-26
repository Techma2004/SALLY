package app.sally.core

import org.json.JSONObject
import java.security.MessageDigest

/**
 * Skills: written instructions for one kind of work, in the open SKILL.md form
 * (agentskills.io). The model sees each name and description, and opens the
 * whole text only when it needs it.
 *
 * A skill is words. It can't run anything, switch on a tool or say yes for you.
 */
class Skills(private val db: Db, private val project: Project) {
    class Found(
        val name: String, val about: String, val text: String, val files: JSONObject, val left: List<String>,
        val source: String, val pin: String?, val licence: String, val closed: Boolean, val tools: String?,
    ) {
        fun shown() = json(
            "name" to name, "about" to about, "text" to text, "files" to list(files.fields().sorted()), "left" to list(left),
            "source" to source, "licence" to licence, "closed" to closed, "tools" to tools, "mark" to mark,
        )

        /** Changes when anything in it changes, so you install exactly what you saw. */
        val mark = MessageDigest.getInstance("SHA-256").digest("$name\n$about\n$text\n${files.fields().sorted().map { files.getString(it) }}".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }

    fun all(): List<JSONObject> = rows().map {
        json(
            "id" to it["id"], "name" to it["name"], "about" to it["about"], "text" to it["text"], "source" to it["source"],
            "licence" to it["licence"], "on" to (it.long("active") == 1L), "plugin" to it["plugin"], "files" to list(JSONObject(it.text("files")!!).fields().sorted()),
        )
    }

    fun rows() = db.rows("SELECT * FROM skills ORDER BY name COLLATE NOCASE")
    fun row(id: String) = db.rows("SELECT * FROM skills WHERE id = ?", id).firstOrNull() ?: throw Problem("That skill isn't there any more.", 404)

    /** The names and descriptions for the model. */
    fun names(): List<Pair<String, String>> = rows().filter { it.long("active") == 1L }.take(30)
        .map { it.text("name")!! to it.text("about")!!.replace(Regex("\\s+"), " ").take(250) }

    /** What the model gets when it opens a skill, or one of its files. */
    fun open(name: String, file: String?): String? {
        val row = rows().firstOrNull { it.long("active") == 1L && it.text("name") == name } ?: return null
        val files = JSONObject(row.text("files")!!)
        if (!file.isNullOrBlank()) return files.text(file.removePrefix("./")) ?: "This skill has no file with that name."
        return row.text("text")!! + if (files.length() == 0) "" else "\n\nIts other files: ${files.fields().sorted().joinToString()}"
    }

    /* ---------- your own ---------- */

    /** Saves a skill that you wrote or pasted. A pasted SKILL.md brings its own name. */
    fun write(id: String?, name: String, about: String, text: String): JSONObject {
        val (top, body) = split(text)
        val called = name(top["name"] ?: name)
        val said = (top["description"] ?: about).trim().take(1_000).ifEmpty { throw Problem("Say in a line when Sally should use it.") }
        val words = body.trim().take(MOST).ifEmpty { throw Problem("Write what Sally should do.") }
        if (rows().any { it.text("name") == called && it["id"] != id }) throw Problem("You already have a skill called $called.")
        if (id == null) keep(newId(), called, said, words, JSONObject(), null, null, "Your own")
        else {
            row(id)
            db.run("UPDATE skills SET name = ?, about = ?, text = ? WHERE id = ?", called, said, words, id)
        }
        return all().first { it.getString("name") == called }
    }

    fun switch(id: String, on: Boolean) {
        row(id)
        db.run("UPDATE skills SET active = ? WHERE id = ?", if (on) 1 else 0, id)
    }

    fun remove(id: String) {
        db.run("DELETE FROM skills WHERE id = ?", id)
    }

    private fun keep(id: String, name: String, about: String, text: String, files: JSONObject, source: String?, pin: String?, licence: String) {
        db.run(
            "INSERT INTO skills (id, name, about, text, files, source, pin, licence, active, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?)",
            id, name, about, text, files.toString(), source, pin, licence, nowText(),
        )
    }

    /* ---------- from a link ---------- */

    /** Installs what you just saw. A plugin's skills carry its id. */
    fun install(found: Found, plugin: String? = null): JSONObject {
        val had = rows().firstOrNull { it.text("name") == found.name }
        if (had != null && had.text("source") != found.source) throw Problem("You already have another skill called ${found.name}. Remove that one first.")
        if (had != null) remove(had.text("id")!!)
        keep(had?.text("id") ?: newId(), found.name, found.about, found.text, found.files, found.source, found.pin, found.licence)
        db.run("UPDATE skills SET plugin = ? WHERE name = ?", plugin, found.name)
        return all().first { it.getString("name") == found.name }
    }

    /** Whether what's there now is what you have. */
    fun same(row: Map<String, Any?>, found: Found) =
        found.text == row.text("text") && found.about == row.text("about") && JSONObject(row.text("files")!!).let { had -> had.fields().toSet() == found.files.fields().toSet() && had.fields().all { had.get(it) == found.files.get(it) } }

    fun folder(version: Project.Version, path: String): Found {
        val root = if (path.isEmpty()) "" else "$path/"
        val inside = version.inside(path)
        val texts = inside.filter { it != "SKILL.md" && !Project.isLicence(it) && (it.endsWith(".md") || it.endsWith(".txt")) }.take(20)
        val files = JSONObject()
        for (file in texts) files.put(file, version.read(root + file).take(MOST))
        val left = inside.filter { it != "SKILL.md" && !Project.isLicence(it) && it !in texts }
        return parse(version.read("${root}SKILL.md"), files, left, version.link(path), version.sha, version.licence(path))
    }

    fun file(link: String): Found {
        val at = SignIn.safe(link.trim()) ?: throw Problem("That link doesn't look right. It starts with https://.")
        return parse(project.get(at), JSONObject(), emptyList(), at, null, null)
    }

    private fun parse(whole: String, files: JSONObject, left: List<String>, source: String, pin: String?, licence: String?): Found {
        val (top, body) = split(whole)
        if (top["name"] == null || top["description"] == null) throw Problem("That file isn't a skill: it has no name and description at the top.")
        val (kind, closed) = Project.named(licence ?: top["license"].orEmpty())
        return Found(
            name(top["name"]!!), top["description"]!!.take(1_000), body.trim().take(MOST), files, left, source, pin, kind,
            closed, tools = top["allowed-tools"]?.take(300),
        )
    }

    fun name(typed: String): String =
        Gate.tokens(typed).joinToString("-").take(64).ifEmpty { throw Problem("Give the skill a name.") }

    companion object {
        const val MOST = 60_000

        /** The lines between "---" at the top, and the text under them. */
        fun split(whole: String): Pair<Map<String, String>, String> {
            val lines = whole.removePrefix("\uFEFF").replace("\r\n", "\n").lines()
            val end = lines.drop(1).indexOfFirst { it.trim() == "---" } + 1
            if (lines.firstOrNull()?.trim() != "---" || end < 1) return emptyMap<String, String>() to whole
            val top = LinkedHashMap<String, String>()
            var last: String? = null
            for (line in lines.subList(1, end)) {
                val field = Regex("^([A-Za-z][A-Za-z0-9_-]*):\\s*(.*)$").find(line)
                if (field != null) {
                    last = field.groupValues[1].lowercase()
                    top[last] = field.groupValues[2].trim().takeIf { it !in setOf(">", "|", ">-", "|-") }.orEmpty()
                } else if (last != null && line.startsWith(" ")) {
                    top[last] = (top[last] + " " + line.trim()).trim()
                }
            }
            return top.mapValues { it.value.removeSurrounding("\"").removeSurrounding("'") }.filterValues { it.isNotEmpty() } to
                lines.drop(end + 1).joinToString("\n")
        }
    }
}
