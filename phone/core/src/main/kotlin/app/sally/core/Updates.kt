package app.sally.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** The part of an update that only Android can do. */
interface Installer {
    /** Null when Android may put this file over the app. Otherwise why not, in words for the person. */
    fun problem(file: File, code: Int): String?

    /** Opens Android's own install screen, or first the setting that allows it. Returns what to say. */
    fun open(file: File): String
}

/**
 * Updates from inside the app. It looks when you ask, or once a day when you
 * switched that on. It tells the server nothing about the phone, and always
 * ends at Android's own install screen.
 *
 * [home] is a folder on the web that holds update.json and the app files. The
 * list always comes from there. The app file itself may come over a mirror, a
 * site run by someone else, so its fingerprint has to match the one in the list
 * and Android has to find Sally's own signature on it. [wishes] keeps what you
 * chose here.
 */
class Updates(
    private val home: String,
    private val code: Int,
    private val name: String,
    private val folder: File,
    private val installer: Installer,
    private val wishes: File = File(folder.path + ".json"),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Found(val code: Int, val name: String, val file: String, val size: Long, val sha256: String, val news: JSONArray, val notes: JSONArray)

    private data class Mirror(val name: String, val address: String)

    /** Told when a download starts, moves on and ends. */
    @Volatile var watch: () -> Unit = {}

    private var state = "idle"
    private var found: Found? = null
    private var had = 0L
    private var problem: String? = null
    private var word: String? = null
    private var from: String? = null
    private var chosen = runCatching { JSONObject(wishes.readText()) }.getOrElse { JSONObject() }

    init {
        // Downloaded earlier, perhaps by itself. It's checked again before the install.
        runCatching {
            val was = read(JSONObject(File(folder, KEPT).readText()))
            if (was.code > code && File(folder, was.file).length() == was.size) {
                found = was
                had = was.size
                state = "ready"
            }
        }
        // Seen earlier and not downloaded: Settings still says it's there.
        if (found == null) {
            runCatching {
                val was = read(chosen.getJSONObject("latest"))
                if (was.code > code) {
                    found = was
                    state = "found"
                }
            }
        }
    }

    /** idle, current, found, downloading, ready or failed. */
    @Synchronized
    fun now(): JSONObject = json(
        "version" to name, "state" to state, "problem" to problem, "word" to word,
        "found" to found?.let { json("version" to it.name, "size" to it.size, "news" to it.news, "notes" to it.notes) },
        "had" to had, "from" to from, "auto" to auto, "tell" to tell, "mirrored" to mirrored,
        "mirrors" to list(mirrors().map { json("name" to it.name, "address" to it.address) }), "last" to host(home),
    )

    /** Looks once a day and downloads on Wi-Fi. Off until you want it. */
    val auto get() = synchronized(this) { chosen.optBoolean("auto") }

    /** Looks once a day and says when there's a newer Sally. On until you switch it off. */
    val tell get() = synchronized(this) { chosen.optBoolean("tell", true) }
    private val mirrored get() = chosen.optBoolean("mirrored")
    private fun mirrors(): List<Mirror> =
        chosen.optJSONArray("mirrors")?.objects()?.map { Mirror(it.getString("name"), it.getString("address")) } ?: PRESETS

    /** Changes "auto", "tell", "mirrored" or the whole list of "mirrors", in the order to try them. */
    @Synchronized
    fun choose(data: JSONObject): JSONObject {
        for (key in listOf("auto", "tell", "mirrored")) if (data.has(key)) chosen.put(key, data.getBoolean(key))
        data.optJSONArray("mirrors")?.let { all ->
            if (all.length() > 10) throw Problem("Ten mirrors is the most.")
            val clean = all.objects().map { one ->
                val address = one.text("address").orEmpty().trim().trimEnd('/') + "/"
                if (!ADDRESS.matches(address)) throw Problem("A mirror's address starts with https://, like https://mirror.example/.")
                json("name" to (one.text("name")?.trim()?.take(40)?.ifEmpty { null } ?: host(address)), "address" to address)
            }
            chosen.put("mirrors", list(clean.distinctBy { it.getString("address") }))
        }
        return keep()
    }

    @Synchronized
    fun restore(): JSONObject {
        chosen.remove("mirrors")
        return keep()
    }

    private fun keep(): JSONObject {
        wishes.parentFile?.mkdirs()
        wishes.writeText(chosen.toString())
        return now()
    }

    /** What the phone does by itself on Wi-Fi: looks, and downloads. Null, or the version that is ready to install. */
    fun byItself(): String? {
        if (!auto || busy()) return null
        val before = synchronized(this) { found?.name.takeIf { state == "ready" } }
        if (before == null) {
            check()
            val wanted = synchronized(this) { found?.takeIf { state == "found" }?.also { state = "downloading"; had = 0 } } ?: return null
            get(wanted)
        }
        return synchronized(this) { found?.name.takeIf { state == "ready" } }
    }

    /**
     * The look that needs no button, at most once a day. With auto-update on it also
     * downloads. The first time it finds a version, it gives its number, so you're
     * told once. Null the rest of the time.
     */
    fun look(): String? {
        val version = when {
            auto -> byItself()
            tell -> quietly()
            else -> null
        } ?: return null
        synchronized(this) {
            if (chosen.optString("told") == version) return null
            chosen.put("told", version)
            keep()
        }
        return version
    }

    /** Looks without saying anything when it can't, so the page never shows a fault you didn't ask for. */
    private fun quietly(): String? {
        synchronized(this) {
            if (state == "downloading" || state == "ready") return null
            if (clock() - chosen.optLong("looked") < A_DAY) return found?.name
        }
        val next = runCatching { ask() }.getOrNull() ?: return null
        synchronized(this) {
            if (state == "downloading" || state == "ready") return null
            take(next)
            return found?.name
        }
    }

    private fun ask(): Found = read(JSONObject(open("$home/update.json").use { it.inputStream.readBytes().decodeToString() }))

    /** Keeps what the update list said. Never an older one: Android would refuse it, and the data may be too new for it. */
    private fun take(next: Found): Unit = synchronized(this) {
        found = next.takeIf { it.code > code }
        had = 0
        chosen.put("looked", clock())
        if (found == null) chosen.remove("latest") else chosen.put("latest", told(next))
        keep()
        state = if (found == null) "current" else "found"
        problem = null
        word = null
    }

    private fun told(one: Found) = json(
        "code" to one.code, "version" to one.name, "file" to one.file, "size" to one.size,
        "sha256" to one.sha256, "news" to one.news, "notes" to one.notes,
    )

    private fun read(told: JSONObject) = Found(
        told.getInt("code"), told.getString("version"), told.getString("file"), told.getLong("size"),
        told.getString("sha256").lowercase(), told.getJSONArray("news"), told.optJSONArray("notes") ?: JSONArray(),
    ).also { require(FILE.matches(it.file) && SHA.matches(it.sha256) && it.size in 1..MAX) }

    fun check(): JSONObject {
        if (busy()) return now()
        val next = try {
            ask()
        } catch (error: Missing) {
            return set("idle", "There are no updates to look at yet.")
        } catch (error: IOException) {
            return set("idle", OFFLINE)
        } catch (error: Exception) {
            return set("idle", "The update list can't be read right now. Try again later.")
        }
        folder.deleteRecursively()
        take(next)
        return now()
    }

    /** Starts the download and returns at once. now() says how far it is. */
    fun download(): JSONObject {
        val wanted = synchronized(this) {
            if (state == "downloading" || state == "ready") return now()
            (found ?: throw Problem("Check for updates first.")).also { state = "downloading"; problem = null; had = 0 }
        }
        watch()
        Thread({ get(wanted) }, "update").start()
        return now()
    }

    /** Tries each mirror you switched on, in your order, and GitHub itself last. */
    private fun get(wanted: Found) {
        val direct = "$home/${wanted.file}"
        val places = synchronized(this) { if (mirrored) mirrors() else emptyList() }.map { it.name to it.address + direct } + (host(home) to direct)
        for ((at, place) in places.withIndex()) {
            val why = try {
                fetch(wanted, place.second)
            } catch (error: Missing) {
                "That version isn't there any more. Check for updates again."
            } catch (error: IOException) {
                "The download stopped. Check your connection, then try again."
            } catch (error: Exception) {
                "The download didn't work. Try again."
            }
            if (why == null) {
                synchronized(this) { from = place.first }
                set("ready")
                return
            }
            folder.deleteRecursively()
            if (at == places.lastIndex) set("failed", why)
        }
    }

    fun install(): JSONObject {
        val wanted = synchronized(this) { found.takeIf { state == "ready" } } ?: throw Problem("Download the update first.")
        val file = File(folder, wanted.file)
        // Looked at again right before it's used, not only after the download.
        if (hash(file) != wanted.sha256) return drop("The file changed after the download, so it was thrown away. Download it again.")
        installer.problem(file, wanted.code)?.let { return drop(it) }
        val said = installer.open(file)
        synchronized(this) { word = said }
        return now()
    }

    /** Android says how the install went, when it didn't work. */
    fun ended(why: String) {
        synchronized(this) { word = why }
    }

    /** Downloads from one place. Null when the file is there and is what it should be, otherwise why not. */
    private fun fetch(wanted: Found, place: String): String? {
        folder.deleteRecursively()
        folder.mkdirs()
        synchronized(this) { had = 0 }
        val file = File(folder, wanted.file)
        open(place).use { line ->
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = line.inputStream.read(buffer)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                    synchronized(this) { had += count }
                    watch()
                    // More than was promised can't be the right file.
                    if (had > wanted.size) break
                }
            }
        }
        if (had < wanted.size) throw IOException("short")
        if (hash(file) != wanted.sha256) return "The file arrived damaged, so it was thrown away. Try again."
        installer.problem(file, wanted.code)?.let { return it }
        File(folder, KEPT).writeText(told(wanted).toString())
        return null
    }

    private fun drop(why: String): JSONObject {
        folder.deleteRecursively()
        return set("failed", why)
    }

    private fun busy() = synchronized(this) { state == "downloading" }

    private fun set(next: String, why: String? = null): JSONObject {
        synchronized(this) {
            state = next
            problem = why
            word = null
        }
        watch()
        return now()
    }

    private fun hash(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private class Missing : IOException()

    private fun open(address: String): HttpURLConnection {
        val line = URL(address).openConnection() as HttpURLConnection
        line.connectTimeout = 10_000
        line.readTimeout = 20_000
        // Android's usual name for itself tells the phone's model and version.
        line.setRequestProperty("User-Agent", "Sally")
        line.setRequestProperty("Cache-Control", "no-cache")
        if (line.responseCode == 200) return line
        val status = line.responseCode
        line.disconnect()
        throw if (status == 404) Missing() else IOException("answer $status")
    }

    private inline fun <T> HttpURLConnection.use(work: (HttpURLConnection) -> T): T =
        try { work(this) } finally { disconnect() }

    private companion object {
        val FILE = Regex("sally-[0-9.]+\\.apk")
        val SHA = Regex("[0-9a-f]{64}")
        val ADDRESS = Regex("https://[A-Za-z0-9.-]+\\.[A-Za-z]{2,}(:[0-9]{1,5})?(/[A-Za-z0-9._~/-]*)?/")
        const val KEPT = "ready.json"
        const val A_DAY = 20 * 60 * 60 * 1000L // A little short, so a daily look is never skipped.
        // Public copies of GitHub's downloads, run by others. The list is from Mika's UpdateMirrors.kt, Apache-2.0: see phone/licences/mika.txt.
        // They are used only when you switch mirrors on.
        val PRESETS = listOf(
            Mirror("GH-Proxy", "https://gh-proxy.com/"), Mirror("GhFast", "https://ghfast.top/"), Mirror("GhProxy.net", "https://ghproxy.net/"),
        )
        fun host(address: String) = URL(address).host.removePrefix("www.")
        const val MAX = 200_000_000L
        const val OFFLINE = "I can't reach the update page. Check your internet connection, then try again."
    }
}
