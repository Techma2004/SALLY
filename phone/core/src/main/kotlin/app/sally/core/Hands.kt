package app.sally.core

import org.json.JSONObject
import java.net.URLEncoder

/** What only the phone itself can do. The app has one, a test can pretend. */
interface Doing {
    /** The battery, storage and connection, in a few lines. */
    fun status(): String

    /** Opens the right screen with everything filled in, or does it, and says what happened. */
    fun act(name: String, details: JSONObject): String
}

/**
 * What Sally can do herself, without Mika. Looking something up runs at once.
 * Anything that opens another app, or changes something, waits for your button.
 * The phone actions follow Mika's SystemIntents.kt (Apache-2.0): see phone/licences/mika.txt.
 */
class Hands(
    private val store: Store,
    private val reminders: Reminders,
    private val web: Web,
    /** Null where no Gemini key is saved, so there is no search. */
    private val search: () -> ((String) -> Web.Found)?,
    private val phone: Doing?,
) {
    private class Field(val name: String, val type: String, val about: String, val needed: Boolean = true)

    /** [words]: when "Save tokens" is on, the tool is offered only if the message has one of these. */
    private class Kind(val name: String, val title: String, val about: String, val words: String, val fields: List<Field>, val needsPhone: Boolean = false)

    private val kinds = listOf(
        Kind(
            "read_web_page", "Read a web page", "Read the words of a web page at an address.", "http|www|\\.com|\\.org|\\.ng|link|page|site|article",
            listOf(Field("url", "string", "The full address.")),
        ),
        Kind(
            "search_web", "Search the web", "Search Google for fresh facts such as news, prices, scores or opening hours.",
            "search|google|news|latest|today|price|score|weather|who|what|when|where", listOf(Field("query", "string", "What to search for.")),
        ),
        Kind(
            "calculate", "Work out a sum", "Work out a sum exactly. Knows + - * / ^ ! % (remainder), sqrt, ln, log, sin, cos, tan, rad, pi, e.",
            "\\d|calculat|sum|solve", listOf(Field("sum", "string", "For example: (3+4)^2/7")),
        ),
        Kind(
            "remind_me", "Set a reminder", "Sally reminds the user with a notification. Give either time or minutes.", "remind|reminder|forget",
            listOf(
                Field("text", "string", "What to remind them of."),
                Field("time", "string", "Local date and time like 2027-01-31T17:00.", needed = false),
                Field("minutes", "integer", "Or: this many minutes from now.", needed = false),
                Field("every_day", "boolean", "True to repeat at this time every day.", needed = false),
            ),
        ),
        Kind("list_reminders", "See your reminders", "List the reminders, with their ids.", "remind", emptyList()),
        Kind("cancel_reminder", "Remove a reminder", "Remove one reminder.", "remind|cancel|remove|delete", listOf(Field("id", "integer", "From list_reminders."))),
        Kind(
            "save_note", "Save a note", "Save a note or add to a list, such as a shopping list. The same title adds to that note.", "note|list|write down|add|save",
            listOf(Field("title", "string", "A short name."), Field("text", "string", "What to write.")),
        ),
        Kind("search_notes", "Look in your notes", "Find the user's notes and lists.", "note|list", listOf(Field("words", "string", "Words to look for. Empty for all.", needed = false))),
        Kind(
            "search_chats", "Look in past chats", "Find what was said in earlier chats.", "chat|said|earlier|before|last time|remember",
            listOf(Field("words", "string", "Words to look for.")),
        ),
        Kind("phone_status", "Check the phone", "Battery, storage and connection.", "battery|storage|space|network|wifi|phone", emptyList(), needsPhone = true),
        Kind(
            "set_alarm", "Set an alarm", "Set an alarm in the phone's clock.", "alarm|wake",
            listOf(Field("hour", "integer", "0 to 23."), Field("minute", "integer", "0 to 59."), Field("label", "string", "A name for it.", needed = false)), needsPhone = true,
        ),
        Kind(
            "set_timer", "Start a timer", "Start a timer in the phone's clock.", "timer|countdown|minutes",
            listOf(Field("seconds", "integer", "How long."), Field("label", "string", "A name for it.", needed = false)), needsPhone = true,
        ),
        Kind(
            "add_event", "Add to calendar", "Open the calendar with a new event filled in.", "calendar|event|meeting|appointment|schedule",
            listOf(
                Field("title", "string", "The event's name."), Field("start", "string", "Local date and time like 2027-01-31T17:00."),
                Field("end", "string", "Same form.", needed = false), Field("place", "string", "Where.", needed = false),
            ),
            needsPhone = true,
        ),
        Kind(
            "write_message", "Write a text message", "Open the messages app with a text filled in. The user presses send.", "text|sms|message",
            listOf(Field("number", "string", "The phone number, if the user gave it.", needed = false), Field("text", "string", "The message.")), needsPhone = true,
        ),
        Kind(
            "write_email", "Write an email", "Open the mail app with an email filled in. The user presses send.", "mail",
            listOf(Field("to", "string", "The address, if the user gave it.", needed = false), Field("subject", "string", "The subject."), Field("text", "string", "The email.")),
            needsPhone = true,
        ),
        Kind("call_number", "Call a number", "Open the dialer with a number. The user presses call.", "call|dial|ring", listOf(Field("number", "string", "The phone number.")), needsPhone = true),
        Kind("show_map", "Open the map", "Show a place on the map.", "map|where|direction|near", listOf(Field("place", "string", "A place or address.")), needsPhone = true),
        Kind("open_app", "Open an app", "Open an app on the phone by its name.", "open|launch", listOf(Field("name", "string", "The app's name.")), needsPhone = true),
        Kind("torch", "Torch on or off", "Switch the phone's torch.", "torch|flashlight|light", listOf(Field("on", "boolean", "True for on.")), needsPhone = true),
    )

    private val tools = kinds.associate { kind ->
        val fields = JSONObject()
        kind.fields.forEach { fields.put(it.name, json("type" to it.type, "description" to it.about)) }
        val schema = json("type" to "object", "properties" to fields, "required" to list(kind.fields.filter { it.needed }.map { it.name }))
        kind.name to Connections.Tool("sally_${kind.name}", SERVER, "This phone", kind.name, kind.title, kind.about, schema, kind.name in LOOKS)
    }

    private fun there(kind: Kind) = (phone != null || !kind.needsPhone) && (kind.name != "search_web" || search() != null)

    /** What to offer the model for [words]. With [few], only what those words seem to need. */
    fun offered(words: String, few: Boolean): List<Connections.Tool> = kinds
        .filter { there(it) && (!few || Regex("(?i)(${it.words})").containsMatchIn(words)) }
        .map { tools.getValue(it.name) }

    /** For the page that says what Sally can do. */
    fun all(): List<Connections.Tool> = kinds.filter(::there).map { tools.getValue(it.name) }

    /**
     * True when this may run without your button. [said]: your own words.
     * [found]: addresses a search just listed. [seen]: where words that aren't
     * yours came from in this answer. [tainted]: they may also be in the chat.
     */
    fun runsNow(name: String, details: JSONObject, said: String, found: Set<String>, seen: String?, tainted: Boolean): Boolean = when (name) {
        "calculate", "phone_status", "search_chats", "search_notes", "list_reminders" -> true
        // After a connected service spoke, what Sally searches for could carry its words off.
        "search_web" -> seen == null || seen == WEB
        // An address made up by a page or the model could carry your words to a stranger.
        "read_web_page" -> details.text("url").orEmpty().let { url -> url in found || Web.address(url)?.let { it in addresses(said) } == true }
        "remind_me", "save_note" -> seen == null && !tainted
        else -> false
    }

    private fun addresses(text: String) = Regex("(?i)\\b(?:https?://)?[\\w-]+(?:\\.[\\w-]+)+(?::\\d+)?(?:/[^\\s<>\"]*)?").findAll(text).mapNotNull { Web.address(it.value) }.toSet()

    /** [found] gets the addresses of a search, [queries] what was searched. */
    fun use(name: String, details: JSONObject, found: MutableSet<String> = mutableSetOf(), queries: MutableList<String> = mutableListOf()): Mcp.Result = try {
        Mcp.Result(run(name, details, found, queries), false)
    } catch (problem: Problem) {
        Mcp.Result(problem.message!!, true)
    }

    private fun run(name: String, details: JSONObject, found: MutableSet<String>, queries: MutableList<String>): String {
        fun need(field: String) = details.text(field)?.trim()?.takeIf { it.isNotEmpty() } ?: throw Problem("The $field is missing.")
        fun number(field: String, range: IntRange) =
            details.text(field)?.toDoubleOrNull()?.toInt()?.takeIf { it in range } ?: throw Problem("The $field must be from ${range.first} to ${range.last}.")
        fun dial(text: String) = text.filter { it.isDigit() || it in "+*#" }.takeIf { it.length >= 2 } ?: throw Problem("That isn't a phone number.")
        return when (name) {
            "read_web_page" -> web.page(need("url"))
            "search_web" -> {
                val look = search() ?: throw Problem("Searching needs a Gemini key. Add one under Model.")
                val result = look(need("query"))
                found += result.links.map { it.address }
                queries += result.queries
                result.text + result.links.mapIndexed { at, link -> "\n${at + 1}. ${link.title}: ${link.address}" }.joinToString("").let { if (it.isEmpty()) "" else "\n\nSources:$it" }
            }
            "calculate" -> "${need("sum")} = ${Sums.solve(need("sum"))}"
            "remind_me" -> {
                val text = need("text")
                val at = reminders.time(details.text("time"), details.text("minutes")?.toDoubleOrNull()?.toInt())
                val daily = details.optBoolean("every_day")
                reminders.add(text, at, daily)
                "Reminder set for ${reminders.said(at)}${if (daily) ", and every day after" else ""}: $text. It may be a few minutes late when the phone sleeps."
            }
            "list_reminders" -> reminders.all().joinToString("\n") { "${it.getLong("id")}. ${it.getString("when")}${if (it.getBoolean("daily")) " (daily)" else ""}: ${it.getString("text")}" }
                .ifEmpty { "There are no reminders." }
            "cancel_reminder" -> reminders.remove(number("id", 1..Int.MAX_VALUE).toLong()).let { "Removed." }
            "save_note" -> store.addToNote(need("title"), need("text")).let { "Saved in the note \"$it\"." }
            // A note you marked private stays on the phone.
            "search_notes" -> store.notes(details.text("words").orEmpty()).filter { !it.getBoolean("private") }.take(8)
                .joinToString("\n\n") { "${it.getString("title")}:\n${it.getString("text").take(800)}" }.ifEmpty { "No note matches." }
            "search_chats" -> store.said(need("words")).ifEmpty { "Nothing in past chats matches." }
            else -> {
                val doing = phone ?: throw Problem("That only works on the phone.")
                val all = JSONObject(details.toString())
                when (name) {
                    "phone_status" -> return doing.status()
                    "set_alarm" -> all.put("hour", number("hour", 0..23)).put("minute", number("minute", 0..59))
                    "set_timer" -> all.put("seconds", number("seconds", 1..86_400))
                    "add_event" -> {
                        need("title")
                        val start = reminders.time(need("start"), null)
                        all.put("start_ms", start).put("end_ms", details.text("end")?.let { reminders.time(it, null) } ?: (start + 3_600_000))
                    }
                    "write_message" -> {
                        need("text")
                        all.put("number", details.text("number")?.takeIf { it.isNotBlank() }?.let(::dial).orEmpty())
                    }
                    "write_email" -> {
                        need("subject")
                        need("text")
                        val to = details.text("to")?.trim().orEmpty()
                        if (to.isNotEmpty() && !Regex("[^\\s@,;?]+@[^\\s@,;?]+\\.[^\\s@,;?]+").matches(to)) throw Problem("That isn't a mail address.")
                        all.put("to", to)
                    }
                    "call_number" -> all.put("number", dial(need("number")))
                    "show_map" -> all.put("query", URLEncoder.encode(need("place"), "UTF-8"))
                    "open_app" -> need("name")
                    "torch" -> all.put("on", details.optBoolean("on"))
                    else -> throw Problem("Sally can't do that.")
                }
                doing.act(name, all)
            }
        }
    }

    companion object {
        /** In place of a connected service's id. */
        const val SERVER = "sally"

        /** Where words that aren't yours came from: the web. */
        const val WEB = "web"

        private val LOOKS = setOf("read_web_page", "search_web", "calculate", "list_reminders", "search_notes", "search_chats", "phone_status")

        /** What your button does, said under a card. */
        fun effect(name: String) = when (name) {
            "write_message", "write_email" -> "It opens the app with this filled in. You press send yourself."
            "call_number" -> "It opens the dialer with this number. You press call yourself."
            "add_event" -> "It opens your calendar with this filled in. You save it yourself."
            "read_web_page" -> "Sally didn't get this address from you, so check it first."
            else -> "Sally filled this in, so check it first."
        }
    }
}
