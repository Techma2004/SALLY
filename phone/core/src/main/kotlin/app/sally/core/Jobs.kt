package app.sally.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Duration
import java.time.Instant
import kotlin.concurrent.thread

/**
 * Every job, from asking you to its result.
 *
 * What you tap is written down first; round() then does the talking to Mika.
 * So nothing is lost when the app closes in between, and nothing is sent twice:
 * a job is marked as sent before it goes out, and after that Sally only ever
 * asks about the same ID.
 */
class Jobs(
    private val db: Db,
    private val mika: () -> Mika?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val use: (call: JSONObject) -> Mcp.Result = { throw LinkTrouble.Failed("Nothing is connected.") },
    private val changed: (job: JSONObject, before: String?) -> Unit = { _, _ -> },
    private val media: Media? = null,
) {
    // How each job's line to Mika is doing. Gone after a restart, which only
    // means Sally looks again at once.
    private class Line(var next: Long = 0, var fails: Int = 0, var lostSince: Long? = null, var missing: Int = 0)

    private val lines = HashMap<String, Line>()

    // After a refused key every try counts against Sally, so all jobs hold.
    private var quietUntil = 0L

    /* ---------- what you do ---------- */

    @Synchronized
    fun add(
        goal: String, worker: String, channel: String, conversationId: String? = null, messageId: Long? = null,
        /** Written by the model, near text that isn't yours, so you see its words before it starts. */
        checkWords: Boolean = false,
        /** Your wish in Settings: ask before every job. */
        alwaysAsk: Boolean = false,
    ): JSONObject {
        val text = goal.trim().take(MAX_GOAL).ifEmpty { throw Problem("Write what the job is first.") }
        if (worker !in LABELS) throw Problem("Sally doesn't know that worker.")
        if (worker == MIKA && mika() == null) throw Problem("Connect Mika first, under Workers.")

        val risks = Gate.risks(text).let { found ->
            if ((checkWords || alwaysAsk) && found.isEmpty()) listOf(Gate.Risk.UNSURE) else found
        }
        val ask = if (risks.isEmpty()) null else Ask(
            id = newId(), kind = "start",
            title = if (risks == listOf(Gate.Risk.UNSURE)) "Let ${LABELS[worker]} do this?"
            else "Let ${LABELS[worker]} ${risks.joinToString(" and ") { it.title }}?",
            quote = text,
            effect = if (checkWords) (risks - Gate.Risk.UNSURE).joinToString("") { it.effect + " " } + "Sally wrote this job, so check its words first."
            else if (alwaysAsk && Gate.risks(text).isEmpty()) "It only looks something up. You chose to be asked every time."
            else risks.joinToString(" ") { it.effect },
        )

        val id = newId()
        val now = nowText()
        db.run(
            "INSERT INTO jobs (id, goal, worker, state, brief, ask, channel, conversation_id, message_id, created_at, " +
                "updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            id, text, worker, if (ask == null) "queued" else "asking",
            if (ask == null) Gate.brief(text, allowed = false) else null, ask?.toJson()?.toString(),
            channel, conversationId, messageId, now, now,
        )
        return job(id).also { changed(it, null) }
    }

    /**
     * One use of a connected tool that you have to allow. You see all of it: the
     * service, the tool and every detail, as they will be sent.
     */
    @Synchronized
    fun addCall(tool: Connections.Tool, arguments: JSONObject, channel: String, conversationId: String, messageId: Long): JSONObject {
        // Sally's own tools say for themselves what your button does.
        val own = tool.server == Hands.SERVER
        val real = if (own) emptyList() else Gate.toolRisks(tool.name) - Gate.Risk.UNSURE
        val ask = Ask(
            id = newId(), kind = "start", title = if (own) "${tool.title}?" else "Let Sally use \"${tool.title}\" in ${tool.serverName}?",
            quote = arguments.keys().asSequence().joinToString("\n") { "$it: ${arguments.get(it)}" }.ifEmpty { "No details." },
            effect = if (own) Hands.effect(tool.name) else real.joinToString("") { it.effect + " " } + "Sally filled this in, so check it first. It goes to ${tool.serverName} as you see it.",
        )
        val id = newId()
        val now = nowText()
        db.run(
            "INSERT INTO jobs (id, goal, worker, state, ask, channel, conversation_id, message_id, call, created_at, updated_at) " +
                "VALUES (?, ?, ?, 'asking', ?, ?, ?, ?, ?, ?, ?)",
            id, "${tool.serverName}: ${tool.title}", TOOLS, ask.toJson().toString(), channel, conversationId, messageId,
            json("server" to tool.server, "server_name" to tool.serverName, "tool" to tool.name, "arguments" to arguments).toString(), now, now,
        )
        return job(id).also { changed(it, null) }
    }

    /** Your answer to "may it start?". [askId] ties it to the question you saw. */
    @Synchronized
    fun decide(id: String, askId: String, allow: Boolean) {
        val job = row(id)
        val ask = Ask.of(job.text("ask"))
        if (job["state"] != "asking" || ask?.kind != "start" || ask.id != askId) {
            throw Problem("That question isn't open any more.", 409)
        }
        if (allow) {
            val brief = if (job["worker"] == TOOLS) null else Gate.brief(job.text("goal")!!, allowed = true)
            set(id, "state" to "queued", "ask" to null, "brief" to brief)
        } else {
            set(id, "state" to "stopped", "ask" to null, "result" to "You refused, so nothing was sent.")
        }
    }

    /** Your answer to a worker's own question. */
    @Synchronized
    fun answer(id: String, askId: String, text: String) {
        val job = row(id)
        val ask = Ask.of(job.text("ask"))
        if (job["state"] != "asking" || ask?.kind != "question" || ask.id != askId) {
            throw Problem("That question isn't open any more.", 409)
        }
        val words = text.trim().take(MAX_ANSWER).ifEmpty { throw Problem("Write an answer first.") }
        step(id, "You answered: $words")
        set(id, "answer" to words, "answer_to" to askId, "state" to "running", "ask" to null)
        line(id).next = 0
    }

    @Synchronized
    fun stop(id: String) {
        val job = row(id)
        val state = job.text("state")
        if (state !in ACTIVE) return
        if (job.long("sent") == 0L) {
            set(id, "state" to "stopped", "ask" to null, "result" to "Stopped before it started.")
            return
        }
        if (job["stop_asked"] != null) return
        set(id, "state" to "stopping", "ask" to null, "answer" to null, "stop_asked" to Instant.ofEpochMilli(clock()).toString())
        line(id).next = 0
    }

    /** Deletes what a job brought back. The job itself stays in the list. */
    @Synchronized
    fun forget(id: String) {
        if (row(id)["state"] in ACTIVE) throw Problem("This job is still under way.")
        db.run("DELETE FROM steps WHERE job_id = ?", id)
        media?.delete(id)
        set(id, "result" to null, "error" to null, "waiting" to null, "files" to null)
    }

    /** One of a job's files, and what it's called. Null when Sally has no copy. */
    fun file(id: String, number: Int): Pair<File, String>? {
        val made = synchronized(this) { made(row(id)) }.getOrNull(number) ?: return null
        return media?.file(id, number)?.let { it to made.name }
    }

    /** Asks Mika once more for the files that didn't arrive. */
    fun fetch(id: String) {
        val job = synchronized(this) { row(id) }
        if (job["state"] != "done") throw Problem("This job has no files to get.")
        val link = mika() ?: throw Problem("Mika isn't connected. Connect it, then try again.")
        if (!bring(id, made(job), link)) throw Problem("Mika couldn't send it. Open Mika, then try again.")
        synchronized(this) { set(id) }
    }

    /** True when every file is here. */
    private fun bring(id: String, made: List<MadeFile>, link: Mika): Boolean =
        made.take(Media.MOST_FILES).mapIndexed { number, one -> media?.fetch(id, number, one, link) == true }.all { it }

    private fun made(row: Map<String, Any?>): List<MadeFile> =
        row.text("files")?.let { JSONArray(it).objects() }.orEmpty()
            .map { MadeFile(it.getString("id"), it.getString("name"), it.getLong("size"), it.text("sha256")) }

    /** Looks at everything again now: you opened the app, or tapped "Check again". */
    @Synchronized
    fun lookNow(newKey: Boolean = false) {
        if (newKey) quietUntil = 0
        for (line in lines.values) {
            line.next = 0
            line.lostSince = line.lostSince?.let { clock() }
        }
    }

    @Synchronized
    fun job(id: String): JSONObject = asJson(row(id))

    @Synchronized
    fun all(): List<JSONObject> =
        db.rows("SELECT * FROM jobs ORDER BY created_at DESC, rowid DESC LIMIT 200").map(::asJson)

    @Synchronized
    fun of(chatId: String): List<JSONObject> =
        db.rows("SELECT * FROM jobs WHERE conversation_id = ? ORDER BY created_at", chatId).map(::asJson)

    @Synchronized
    fun busyWithMika(): Boolean = active().any { it["worker"] == MIKA && it.long("sent") == 1L }

    /* ---------- the work ---------- */

    /** Moves every job on, and says how long to wait. Null: nothing to do until you act. */
    fun round(): Long? {
        val now = clock()
        val waits = mutableListOf<Long>()
        for (id in synchronized(this) { active().map { it.text("id")!! } }) {
            val line = synchronized(this) { line(id) }
            val state = synchronized(this) { row(id) }
            val ask = Ask.of(state.text("ask"))
            if (state["state"] == "asking" && ask?.kind == "start") continue
            if (line.lostSince?.let { now - it > GIVE_UP_MS } == true) continue
            if (line.next <= now) {
                val wait = when (state["worker"]) {
                    OLD_PRACTICE -> retire(id)
                    TOOLS -> useTool(state)
                    else -> follow(state, line)
                }
                line.next = clock() + wait
            }
            if (synchronized(this) { row(id)["state"] } in ACTIVE) waits += maxOf(0L, line.next - clock())
            else synchronized(this) { lines.remove(id) }
        }
        return waits.minOrNull()
    }

    /** A job left by the practice worker, which is gone. It must not reach Mika. */
    private fun retire(id: String): Long = synchronized(this) {
        set(id, "state" to "stopped", "ask" to null, "result" to "The practice worker was removed, so this job was stopped.")
        0L
    }

    // The calls that are out right now. A call isn't sent twice, not even when
    // the app closed before its answer came.
    private val out = mutableSetOf<String>()

    private fun useTool(job: Map<String, Any?>): Long {
        val id = job.text("id")!!
        val call = JSONObject(job.text("call")!!)
        synchronized(this) {
            if (id in out) return 500
            if (job.long("sent") == 1L) {
                fail(id, "Sally was closed before ${call.getString("server_name")} answered, so I don't know whether it worked. Check there before you try again.")
                return 0
            }
            if (db.run("UPDATE jobs SET sent = 1 WHERE id = ? AND state = 'queued' AND sent = 0", id) != 1) return 0
            out += id
            set(id, "state" to "running")
        }
        thread(isDaemon = true, name = "tool") {
            val answer = runCatching { use(call) }
            synchronized(this) {
                out -= id
                val late = if (row(id)["stop_asked"] != null) "It was already on its way when you asked to stop.\n\n" else ""
                val result = answer.getOrNull()
                when {
                    result == null -> fail(id, late + ((answer.exceptionOrNull() as? LinkTrouble)?.message ?: "It went wrong in the app."))
                    result.wrong -> fail(id, "$late${call.getString("server_name")} says it didn't work:\n\n${result.text.take(2_000)}")
                    else -> set(id, "state" to "done", "result" to late + result.text.ifEmpty { "Done. ${call.getString("server_name")} sent no text back." })
                }
            }
        }
        return 500
    }

    /** One step of the talk with Mika. The lock is free while the phone answers. */
    private fun follow(job: Map<String, Any?>, line: Line): Long {
        val id = job.text("id")!!
        val link = mika()
        val wait = quietUntil - clock()

        if (link == null || wait > 0) {
            if (job.long("sent") == 1L) {
                unsure(id, if (link == null) "Mika isn't connected any more. Connect it again to see how this job is doing." else null)
            } else if (link == null) {
                fail(id, "Mika isn't connected, so nothing was sent.")
            }
            return maxOf(wait, 5_000L)
        }

        try {
            if (job.long("sent") == 0L) {
                // Written down before it goes out. If the app dies in between,
                // Sally asks Mika about the ID instead of sending it again.
                val mine = synchronized(this) {
                    db.run("UPDATE jobs SET sent = 1 WHERE id = ? AND state = 'queued' AND sent = 0", id) == 1
                }
                if (!mine) return 0
                link.start(id, job.text("brief")!!)
                synchronized(this) {
                    set(id, "arrived" to 1, *(if (row(id)["state"] == "queued") arrayOf("state" to "running") else emptyArray()))
                }
                return 500
            }

            val look = link.look(id)
            line.fails = 0
            line.lostSince = null
            line.missing = 0
            synchronized(this) { db.run("UPDATE jobs SET arrived = 1 WHERE id = ?", id) }
            return take(id, look, link)
        } catch (trouble: WorkerTrouble) {
            return handle(id, trouble, line, firstTry = job.long("sent") == 0L)
        }
    }

    private fun take(id: String, look: Look, link: Mika): Long {
        val job = synchronized(this) { row(id) }
        val stopping = job["stop_asked"] != null

        when (look.state) {
            Look.State.DONE -> {
                // Outside the lock, because copying a large file takes a while.
                if (media != null && look.files.isNotEmpty()) {
                    synchronized(this) { step(id, "Bringing its files into the chat") }
                    bring(id, look.files, link)
                }
                synchronized(this) {
                    val late = if (stopping) "It had already finished when you asked it to stop.\n\n" else ""
                    val files = look.files.take(Media.MOST_FILES).map {
                        json("id" to it.id, "name" to it.name, "size" to it.size, "sha256" to it.sha256)
                    }
                    set(
                        id, "state" to "done", "ask" to null, "result" to late + look.result,
                        "files" to files.ifEmpty { null }?.let { list(it).toString() },
                    )
                }
            }
            Look.State.FAILED -> fail(id, look.error ?: "Mika couldn't finish this.")
            Look.State.STOPPED -> synchronized(this) {
                set(
                    id, "state" to "stopped", "ask" to null,
                    "result" to if (stopping) "Stopped. What it did before that stays done." else "Stopped in Mika.",
                )
            }
            Look.State.WORKING, Look.State.ASKING -> {
                if (stopping) return stopping(id, job, link)
                if (look.state == Look.State.WORKING) {
                    synchronized(this) {
                        if (row(id)["stop_asked"] != null) return 0
                        told(id, look)
                        if (row(id)["state"] != "running" || row(id)["ask"] != null) {
                            set(id, "state" to "running", "ask" to null, "answer" to null)
                        }
                    }
                    return 1_500
                }
                val ask = look.ask!!
                val answer = job.text("answer")
                if (answer != null && job.text("answer_to") == ask.id) {
                    // Forgotten only after it arrived. A lost answer is sent
                    // again only while Mika still asks this same question.
                    try {
                        link.answer(id, answer)
                    } catch (refused: WorkerTrouble.Refused) {
                        synchronized(this) { step(id, refused.message!!) }
                    }
                    synchronized(this) { set(id, "answer" to null) }
                    return 700
                }
                synchronized(this) {
                    val now = row(id)
                    if (now["stop_asked"] != null) return 0
                    if (now["state"] != "asking" || Ask.of(now.text("ask"))?.id != ask.id) {
                        set(id, "state" to "asking", "ask" to ask.toJson().toString(), "answer" to null)
                    }
                }
                return 2_500
            }
        }
        return 0
    }

    /**
     * Writes down a new step, and what goes on when there is none. Mika counts
     * a round each time she asks her model, and says nothing else until it
     * answers: a new round with the same words means she is thinking.
     */
    private fun told(id: String, look: Look) {
        val before = row(id)
        val last = db.rows("SELECT text FROM steps WHERE job_id = ? ORDER BY id DESC LIMIT 1", id).firstOrNull()?.text("text")
        val fresh = look.step != null && look.step.trim().take(400) != last
        if (fresh) step(id, look.step!!)
        val waiting = when {
            look.round == 0 -> "starting"
            fresh && look.step !in GETTING_READY -> null
            fresh || look.round > (before.long("round") ?: 0) -> "thinking"
            else -> before.text("waiting").takeIf { it != "starting" } ?: "thinking".takeIf { look.step in GETTING_READY }
        }
        if (waiting != before.text("waiting") || look.round.toLong() != before.long("round")) {
            set(id, "round" to look.round, "waiting" to waiting, "waiting_since" to waiting?.let { Instant.ofEpochMilli(clock()).toString() })
        }
    }

    private fun stopping(id: String, job: Map<String, Any?>, link: Mika): Long {
        if (job.long("stop_sent") == 0L) {
            link.stop(id)
            synchronized(this) { set(id, "stop_sent" to 1, "state" to "stopping") }
            return 700
        }
        val since = Duration.between(Instant.parse(job.text("stop_asked")), Instant.ofEpochMilli(clock()))
        synchronized(this) {
            if (since.seconds >= 20) step(id, STILL_FINISHING)
            if (row(id)["state"] != "stopping") set(id, "state" to "stopping")
        }
        return 1_500
    }

    private fun handle(id: String, trouble: WorkerTrouble, line: Line, firstTry: Boolean): Long {
        when (trouble) {
            is WorkerTrouble.Refused -> {
                if (firstTry) {
                    fail(id, "${trouble.message} Nothing was started.")
                    return 0
                }
                line.fails += 1
                unsure(id, trouble.message)
            }

            is WorkerTrouble.KeyRefused -> {
                quietUntil = clock() + QUIET_MS
                if (firstTry) {
                    fail(id, "${trouble.message} Nothing was started.")
                    return 0
                }
                unsure(id, trouble.message)
                return QUIET_MS
            }

            is WorkerTrouble.NoSuchJob -> {
                val job = synchronized(this) { row(id) }
                if (job.long("arrived") == 1L) {
                    fail(id, "Mika doesn't have this job any more, so I can't tell how it ended. Check before you run it again.")
                    return 0
                }
                // It may still be on its way, so one "no" isn't enough.
                line.missing += 1
                if (line.missing < 3) return 3_000
                if (job["stop_asked"] != null) {
                    synchronized(this) { set(id, "state" to "stopped", "result" to "It never reached Mika, so nothing was done.") }
                } else {
                    fail(id, "It never reached Mika, so nothing was done. You can safely run it again.")
                }
                return 0
            }

            is WorkerTrouble.Unreachable -> {
                if (firstTry && !trouble.maybeArrived) {
                    fail(id, "${trouble.message} Nothing was started.")
                    return 0
                }
                line.fails += 1
                val since = line.lostSince ?: clock().also { line.lostSince = it }
                if (firstTry || clock() - since >= LOST_MS) {
                    unsure(id, "I lost contact with Mika, so I don't know how this job is doing. I'll keep asking about this same job.")
                }
            }
        }
        return minOf(30_000L, 1_500L shl minOf(line.fails, 5))
    }

    private fun unsure(id: String, why: String?) = synchronized(this) {
        why?.let { step(id, it) }
        if (row(id)["state"] !in setOf("unknown", "stopping")) set(id, "state" to "unknown", "ask" to null)
    }

    private fun fail(id: String, why: String) =
        synchronized(this) { set(id, "state" to "failed", "ask" to null, "answer" to null, "error" to why) }

    /* ---------- records ---------- */

    private fun line(id: String) = lines.getOrPut(id) { Line() }

    private fun active() = db.rows("SELECT * FROM jobs WHERE state IN (${ACTIVE.joinToString { "'$it'" }}) ORDER BY created_at")

    private fun row(id: String) =
        db.rows("SELECT * FROM jobs WHERE id = ?", id).firstOrNull() ?: throw Problem("Task not found.", 404)

    /** The same words twice in a row are one step. */
    private fun step(id: String, text: String) {
        val words = text.trim().take(400)
        val last = db.rows("SELECT text FROM steps WHERE job_id = ? ORDER BY id DESC LIMIT 1", id).firstOrNull()?.text("text")
        if (words.isEmpty() || words == last) return
        db.run("INSERT INTO steps (job_id, text, created_at) VALUES (?, ?, ?)", id, words, nowText())
        set(id)
    }

    private fun set(id: String, vararg values: Pair<String, Any?>) {
        val before = row(id).text("state")
        val columns = values.joinToString("") { "${it.first} = ?, " }
        db.run("UPDATE jobs SET ${columns}updated_at = ? WHERE id = ?", *values.map { it.second }.toTypedArray(), nowText(), id)
        changed(job(id), before)
    }

    private fun asJson(row: Map<String, Any?>): JSONObject {
        val steps = db.rows("SELECT text, created_at FROM steps WHERE job_id = ? ORDER BY id", row["id"])
        return json(
            "id" to row["id"], "goal" to row["goal"], "worker" to row["worker"],
            "worker_label" to (row.text("call")?.let { JSONObject(it).text("server_name") } ?: LABELS[row.text("worker")] ?: "Removed worker"),
            "state" to row["state"],
            "ask" to Ask.of(row.text("ask"))?.toJson(), "result" to row["result"], "error" to row["error"],
            "channel" to row["channel"], "conversation_id" to row["conversation_id"], "message_id" to row["message_id"],
            "created_at" to row["created_at"], "updated_at" to row["updated_at"],
            "waiting" to row["waiting"], "waiting_since" to row["waiting_since"],
            "steps" to list(steps.map { json("text" to it["text"], "created_at" to it["created_at"]) }),
            "files" to list(
                made(row).mapIndexed { number, one ->
                    json(
                        "number" to number, "name" to one.name, "size" to one.size, "kind" to Media.kind(one.name),
                        "here" to (media?.file(row.text("id")!!, number) != null),
                    )
                },
            ),
        )
    }

    companion object {
        /** Only in old records. No new job can have it. */
        const val OLD_PRACTICE = "practice"
        const val MIKA = "mika"
        const val TOOLS = "tools"
        val LABELS = mapOf(MIKA to "Mika")
        val ACTIVE = setOf("asking", "queued", "running", "stopping", "unknown")
        const val STILL_FINISHING = "Mika got the stop and is still finishing its current step."
        private val GETTING_READY = setOf("Preparing", "准备中", "准备")
        private const val MAX_GOAL = 500
        private const val MAX_ANSWER = 2_000
        private const val LOST_MS = 15_000L
        private const val QUIET_MS = 61_000L
        private const val GIVE_UP_MS = 30 * 60_000L
    }
}
