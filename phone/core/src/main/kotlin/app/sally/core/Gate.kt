package app.sally.core

import org.json.JSONObject

/**
 * Decides whether Sally must ask before a job starts.
 *
 * Plain rules, so it works without an AI model and nobody can talk it round.
 * It leans towards asking: only a job that clearly just looks something up
 * starts by itself. What a worker writes is never read here, so a worker can't
 * approve its own job.
 */
object Gate {
    enum class Risk(val title: String, val effect: String) {
        PAY("spend money", "It could spend money. Sally doesn't pay for you: a payment is yours to finish."),
        CALL("make a call", "It would call someone."),
        REACH("reach another person", "Other people could see it, and it can't be taken back."),
        DELETE("delete something", "What it deletes may be gone for good."),
        INSTALL("install or download something", "It would add or change software or files."),
        UNSURE("do this", "I can't tell whether this only looks something up, so I'm asking first."),
    }

    private fun words(vararg words: String) =
        Regex("\\b(?:${words.joinToString("|")})\\b", RegexOption.IGNORE_CASE)

    private val rules = listOf(
        Risk.PAY to words(
            "pay(?:s|ing|ment)?", "buy(?:ing)?", "purchase", "order(?:ing)?", "book(?:ing)?", "reserve",
            "subscribe", "renew", "donate", "transfer", "top[ -]?up", "recharge", "withdraw", "deposit",
            "check ?out", "bet", "tip",
        ),
        Risk.CALL to words("call(?:ing)?", "dial", "ring", "phone (?!number|battery|settings|storage|model)\\w+", "video ?call"),
        Risk.REACH to words(
            "send(?! me\\b)", "text(?! me\\b)", "message", "sms", "reply", "respond", "answer (?:him|her|them)",
            "e-?mail(?! me\\b)", "post", "publish", "comment", "tweet", "share", "forward", "invite", "dm",
            "notify", "tell(?! me\\b)", "inform", "remind(?! me\\b)", "greet", "submit", "upload", "apply",
            "rsvp", "react", "like", "follow", "accept", "join", "let \\w+ know",
        ),
        Risk.DELETE to words(
            "delete", "remove", "erase", "clear", "wipe", "uninstall", "trash", "empty", "reset", "format",
            "discard", "unsubscribe", "block", "cancel", "overwrite",
        ),
        Risk.INSTALL to words("install", "reinstall", "download", "update", "upgrade", "sideload"),
        Risk.UNSURE to words(
            "change", "edit", "rename", "move", "set", "turn (?:on|off)", "enable", "disable", "switch",
            "create", "make", "add", "save", "write", "type", "fill", "sign", "log ?in", "schedule", "tap",
            "press", "click", "play", "take", "record", "start", "run", "do it",
        ),
    )

    private val polite = Regex(
        "^\\s*(?:(?:please|pls|kindly|abeg|hey|hi|ok|okay|mika|sally|can you|could you|would you|will you|" +
            "i want you to|help me(?: to)?|go(?: and)?)\\b[\\s,:]*)+",
        RegexOption.IGNORE_CASE,
    )
    private val looking = Regex(
        "^(?:find|search|look|check|read|show|list|what(?:'?s|s)?|which|who(?:'?s)?|when(?:'?s)?|where(?:'?s)?|" +
            "how|why|is|are|does|did|count|compare|summari[sz]e|tell me|give me|get me|get the|open|explain|" +
            "translate|calculate|see|view|scan|describe|research|google|browse)\\b",
        RegexOption.IGNORE_CASE,
    )

    /** What a job may do that you'd want to know first. Empty: it only looks something up. */
    fun risks(goal: String): List<Risk> {
        val found = rules.filter { (_, words) -> words.containsMatchIn(goal) }.map { it.first }
        if (found.any { it != Risk.UNSURE }) return found - Risk.UNSURE
        if (found.isEmpty() && looking.containsMatchIn(goal.replace(polite, ""))) return emptyList()
        return listOf(Risk.UNSURE)
    }

    private val readVerbs = setOf(
        "get", "list", "search", "find", "read", "fetch", "query", "lookup", "view", "describe", "count", "retrieve", "show", "resolve",
    )
    private val changing = setOf(
        "create", "delete", "remove", "update", "send", "write", "replace", "set", "add", "edit", "run", "execute", "upsert", "insert",
        "post", "publish", "merge", "move", "archive", "invite", "pay", "buy", "install", "upload", "submit", "cancel", "patch", "put", "do",
    )

    /** "getIssue_by-id" as get, issue, by, id. */
    fun tokens(text: String): List<String> =
        text.replace(Regex("([a-z0-9])([A-Z])"), "$1 $2").lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /**
     * True for a connected tool that clearly only reads. The name decides, and
     * the service's own hints can only make Sally ask more, never less.
     */
    fun reads(tool: String, hints: JSONObject): Boolean {
        val words = tokens(tool)
        if (hints.has("readOnlyHint") && !hints.optBoolean("readOnlyHint")) return false
        if (hints.optBoolean("destructiveHint") && !hints.optBoolean("readOnlyHint")) return false
        if (words.any { it in changing }) return false
        // "get_issue" starts with it, "docs_search" ends with it.
        return words.firstOrNull() in readVerbs || words.lastOrNull() in readVerbs
    }

    /** What a tool that changes something could do. */
    fun toolRisks(tool: String): List<Risk> = risks(tokens(tool).joinToString(" "))

    /** The exact words a worker gets: yours, and how far your answer reaches. */
    fun brief(goal: String, allowed: Boolean): String = goal + if (allowed) {
        "\n\n(From Sally: the user allowed this job once, as written above. Do nothing beyond it. " +
            "If it needs more than that, stop and ask.)"
    } else {
        "\n\n(From Sally: this job is only for reading or looking something up. If it would need to send, " +
            "post, call, pay, delete, install or change anything, don't. Stop and say what it needs.)"
    } + "\n(If the job finds or makes a file for the user, such as a picture, video or recording, share it so Sally can show it.)"
}
