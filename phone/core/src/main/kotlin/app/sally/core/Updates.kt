package app.sally.core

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
 * Updates from inside the app. It looks only when you ask, tells the server
 * nothing about the phone, and always ends at Android's own install screen.
 *
 * [home] is a folder on the web that holds update.json and the app files.
 */
class Updates(
    private val home: String,
    private val code: Int,
    private val name: String,
    private val folder: File,
    private val installer: Installer,
) {
    private class Found(val code: Int, val name: String, val file: String, val size: Long, val sha256: String, val news: List<String>)

    private var state = "idle"
    private var found: Found? = null
    private var had = 0L
    private var problem: String? = null
    private var word: String? = null

    /** idle, current, found, downloading, ready or failed. */
    @Synchronized
    fun now(): JSONObject = json(
        "version" to name, "state" to state, "problem" to problem, "word" to word,
        "found" to found?.let { json("version" to it.name, "size" to it.size, "news" to list(it.news)) },
        "had" to had,
    )

    fun check(): JSONObject {
        if (busy()) return now()
        val next = try {
            val told = JSONObject(open("update.json").use { it.inputStream.readBytes().decodeToString() })
            Found(
                told.getInt("code"), told.getString("version"), told.getString("file"), told.getLong("size"),
                told.getString("sha256").lowercase(), told.getJSONArray("news").let { all -> (0 until all.length()).map { all.getString(it) } },
            ).also { require(FILE.matches(it.file) && SHA.matches(it.sha256) && it.size in 1..MAX) }
        } catch (error: Missing) {
            return set("idle", "There are no updates to look at yet.")
        } catch (error: IOException) {
            return set("idle", OFFLINE)
        } catch (error: Exception) {
            return set("idle", "The update list can't be read right now. Try again later.")
        }
        synchronized(this) {
            // Never an older one: Android would refuse it, and the data may be too new for it.
            found = next.takeIf { it.code > code }
            had = 0
        }
        folder.deleteRecursively()
        return set(if (next.code > code) "found" else "current")
    }

    /** Starts the download and returns at once. now() says how far it is. */
    fun download(): JSONObject {
        val wanted = synchronized(this) {
            if (state == "downloading" || state == "ready") return now()
            (found ?: throw Problem("Check for updates first.")).also { state = "downloading"; problem = null; had = 0 }
        }
        Thread({
            try {
                fetch(wanted)
            } catch (error: Missing) {
                set("failed", "That version isn't there any more. Check for updates again.")
            } catch (error: IOException) {
                set("failed", "The download stopped. Check your connection, then try again.")
            } catch (error: Exception) {
                set("failed", "The download didn't work. Try again.")
            }
        }, "update").start()
        return now()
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

    private fun fetch(wanted: Found) {
        folder.deleteRecursively()
        folder.mkdirs()
        val file = File(folder, wanted.file)
        open(wanted.file).use { line ->
            file.outputStream().use { out ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val count = line.inputStream.read(buffer)
                    if (count < 0) break
                    out.write(buffer, 0, count)
                    synchronized(this) { had += count }
                    // More than was promised can't be the right file.
                    if (had > wanted.size) break
                }
            }
        }
        if (had < wanted.size) throw IOException("short")
        if (hash(file) != wanted.sha256) {
            drop("The file arrived damaged, so it was thrown away. Try again.")
        } else {
            installer.problem(file, wanted.code)?.let { drop(it) } ?: set("ready")
        }
    }

    private fun drop(why: String): JSONObject {
        folder.deleteRecursively()
        return set("failed", why)
    }

    private fun busy() = synchronized(this) { state == "downloading" }

    private fun set(next: String, why: String? = null): JSONObject = synchronized(this) {
        state = next
        problem = why
        word = null
        now()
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

    private fun open(file: String): HttpURLConnection {
        val line = URL("$home/$file").openConnection() as HttpURLConnection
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
        const val MAX = 200_000_000L
        const val OFFLINE = "I can't reach the update page. Check your internet connection, then try again."
    }
}
