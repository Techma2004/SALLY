package app.sally.core

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.concurrent.thread

/**
 * The model services you gave Sally, and the one she talks with. Each key lies
 * in the phone's protected storage under its provider's id, and goes only to
 * the address it was typed for.
 */
class Providers(
    private val store: Store, private val vault: Vault, private val patience: Long, private val clock: () -> Long,
    private val pauses: List<Long> = Model.PAUSES,
) {
    /** [state]: "ready", "later" (it may work another time), "refused" or "untested". [why]: in plain words. */
    data class One(val id: String, val title: String?, val address: String, val model: String, val state: String, val why: String?, val at: Long) {
        val name get() = title ?: Model.host(address)
    }

    init {
        // Before 0.5 there was one, with its key under "model".
        val address = store.setting(OLD_ADDRESS)
        if (address != null) {
            if (vault.read(OLD) != null && all().isEmpty()) {
                keep(listOf(One(OLD, null, address, store.setting(OLD_MODEL).orEmpty(), "ready", null, clock())))
                store.setting(USED, OLD)
            }
            store.setting(OLD_ADDRESS, null)
            store.setting(OLD_MODEL, null)
        }
    }

    @Synchronized fun all(): List<One> = store.setting(LIST)?.let { JSONArray(it).objects() }.orEmpty().map {
        One(it.getString("id"), it.text("title"), it.getString("address"), it.getString("model"), it.getString("state"), it.text("why"), it.getLong("at"))
    }

    private fun keep(all: List<One>) = store.setting(
        LIST,
        list(all.map { json("id" to it.id, "title" to it.title, "address" to it.address, "model" to it.model, "state" to it.state, "why" to it.why, "at" to it.at) }).toString(),
    )

    @Synchronized private fun put(one: One) =
        keep(all().let { all -> if (all.any { it.id == one.id }) all.map { if (it.id == one.id) one else it } else all + one })

    private fun find(id: String) = all().firstOrNull { it.id == id } ?: throw Problem("That provider isn't here any more.", 404)

    /** The one Sally talks with. */
    fun current(): One? = store.setting(USED)?.let { id -> all().firstOrNull { it.id == id && vault.read(id) != null } }

    fun model(one: One) = Model(one.address, one.model, vault.read(one.id) ?: throw Problem("The key of ${one.name} is gone. Paste it again."), one.title, pauses)

    /** A saved Gemini service and its key, for searching. The one in use comes first. */
    fun gemini(): Pair<One, String>? = (listOfNotNull(current()) + all()).filter { it.state != "refused" && Google.address(it.address) != null }
        .firstNotNullOfOrNull { one -> vault.read(one.id)?.let { one to it } }

    /** What else could answer. Those that refused the key or the model are left out. */
    fun others(than: String) = all().filter { it.id != than && it.state != "refused" }

    /** When one can't answer, Sally may ask the next by herself. Off until you want it, because your chat then goes to another company. */
    var switches: Boolean
        get() = store.setting(SWITCH) == "on"
        set(value) = store.setting(SWITCH, if (value) "on" else null)

    fun owns(key: String) = all().any { vault.read(it.id) == key }

    fun page(tested: String? = null): JSONObject {
        val now = current()
        return json(
            "connected" to (now != null), "id" to now?.id, "title" to now?.title, "address" to now?.address,
            "host" to now?.let { Model.host(it.address) }, "name" to now?.model, "switch" to switches, "tested" to tested,
            "providers" to list(all().map {
                json(
                    "id" to it.id, "title" to it.title, "address" to it.address, "host" to Model.host(it.address), "name" to it.model,
                    "state" to it.state, "why" to it.why, "at" to it.at, "used" to (it.id == now?.id),
                    // Enough to tell two keys apart, and of no use to anyone.
                    "end" to vault.read(it.id)?.takeIf { key -> key.length >= 20 }?.takeLast(4),
                )
            }),
        )
    }

    /** Keeps what you typed first, and tests it then. So a failed test never costs you the key. */
    fun save(id: String?, data: JSONObject): JSONObject {
        val old = id?.let(::find)
        val (address, key) = read(data, old)
        val model = data.text("name")?.trim()?.take(200).orEmpty().ifEmpty { throw Problem("Choose a model first.") }
        val same = old ?: all().firstOrNull { it.address == address && vault.read(it.id) == key }
        if (same == null && all().size >= MOST) throw Problem("That's $MOST providers. Remove one first.")
        val title = data.text("title")?.trim()?.take(60)?.ifEmpty { null }
        val one = One(same?.id ?: fresh(), title, address, model, "untested", null, clock())
        vault.save(one.id, key)
        put(one)
        return test(one.id)
    }

    fun test(id: String): JSONObject {
        val one = find(id)
        try {
            val said = attempt(model(one)) { it.talk(listOf(Model.Turn("user", "Answer with the word ready.")), emptySet()) {} }
            if (said.text.isEmpty()) throw ModelTrouble("The model sent an empty answer. Choose another one.")
            heard(one, null)
        } catch (trouble: ModelTrouble) {
            heard(one, trouble)
        } catch (stopped: Stopped) {
            put(one.copy(state = "untested", why = null, at = clock()))
        }
        if (current() == null && find(id).state != "refused") store.setting(USED, id)
        return page(id)
    }

    /** What a provider's last answer was, in a test or in a chat. */
    fun heard(one: One, trouble: ModelTrouble?) {
        val state = if (trouble == null) "ready" else if (trouble.later) "later" else "refused"
        val now = all().firstOrNull { it.id == one.id } ?: return
        // Changed in the meantime, so this is old news.
        if (now.address != one.address || now.model != one.model) return
        if (state != "ready" || now.state != "ready") put(now.copy(state = state, why = trouble?.message, at = clock()))
    }

    fun use(id: String): JSONObject {
        store.setting(USED, find(id).id)
        return page()
    }

    fun remove(id: String): JSONObject {
        val was = current()?.id
        vault.clear(find(id).id)
        synchronized(this) { keep(all().filter { it.id != id }) }
        if (was == id) store.setting(USED, others(id).let { left -> left.firstOrNull { it.state == "ready" } ?: left.firstOrNull() }?.id)
        return page()
    }

    /** The models a key can use. */
    fun names(data: JSONObject): List<String> {
        val (address, key) = read(data, data.text("id")?.let(::find))
        return try { attempt(Model(address, "", key, data.text("title"))) { it.names() } } catch (stopped: Stopped) { throw Problem("Stopped.") }
    }

    fun stop() {
        trial?.cancel(true)
    }

    private fun fresh() = "model-${(all().mapNotNull { it.id.substringAfter("model-", "").toIntOrNull() }.maxOrNull() ?: 1) + 1}"

    /** The address and key to use. A saved key only ever goes to the service it was typed for. */
    private fun read(data: JSONObject, old: One?): Pair<String, String> {
        val address = Model.address(data.text("address") ?: old?.address.orEmpty())
            ?: throw Problem("That address doesn't look right. It starts with https:// and usually ends in /v1.")
        val typed = data.text("key").orEmpty().trim().removePrefix("Bearer ").trim()
        if (typed.isEmpty()) {
            val kept = old?.takeIf { Model.host(it.address) == Model.host(address) }?.let { vault.read(it.id) }
            return address to (kept ?: throw Problem("Paste your model key first."))
        }
        if (typed.any { it.code !in 33..126 } || typed.length !in 8..4096) throw Problem("That doesn't look like a key. Copy it again, without spaces.")
        if (typed == vault.read("mika")) throw Problem(MIXED)
        if (Model.looksLikeMika(typed) && !data.optBoolean("sure")) throw Problem(MIXED, 409)
        return address to typed
    }

    private class Stopped : Exception()

    @Volatile private var trial: CompletableFuture<*>? = null

    /** Asks the service on a thread of its own, so it ends on time and you can stop it, whatever the connection does. */
    private fun <T> attempt(model: Model, work: (Model) -> T): T {
        val answer = CompletableFuture<T>()
        trial?.cancel(true)
        trial = answer
        thread(isDaemon = true) {
            try { answer.complete(work(model)) } catch (error: Throwable) { answer.completeExceptionally(error) }
        }
        try {
            return answer.get(patience, TimeUnit.SECONDS)
        } catch (error: TimeoutException) {
            answer.cancel(true)
            throw model.late(patience)
        } catch (error: CancellationException) {
            throw Stopped()
        } catch (error: ExecutionException) {
            throw error.cause!!
        } finally {
            if (answer.isCancelled) thread(isDaemon = true) { runCatching { model.hangUp() } }
        }
    }

    private companion object {
        const val MOST = 20
        const val LIST = "providers"
        const val USED = "provider"
        const val SWITCH = "provider_switch"
        const val OLD = "model"
        const val OLD_ADDRESS = "model_address"
        const val OLD_MODEL = "model_name"
        const val MIXED = "That looks like Mika's Access token, not a model key. Sally needs the key of the service, such as Gemini or OpenAI."
    }
}
