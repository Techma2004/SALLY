package app.sally.core

import org.json.JSONArray
import org.json.JSONObject

/** The few things Sally asks of SQLite, so the same code runs on a phone and in a test. */
interface Db {
    /** Runs one statement and says how many rows it changed. */
    fun run(sql: String, vararg args: Any?): Int
    fun insert(sql: String, vararg args: Any?): Long
    fun rows(sql: String, vararg args: Any?): List<Map<String, Any?>>

    /** Does all of [work], or none of it. */
    fun <T> whole(work: () -> T): T

    /** Puts a copy of everything beside the data, under this name. */
    fun copy(name: String)
}

fun Map<String, Any?>.text(key: String): String? = this[key]?.toString()
fun Map<String, Any?>.long(key: String): Long? = (this[key] as? Number)?.toLong()

// Android's org.json and the desktop one treat null differently. These don't.
fun JSONObject.text(key: String): String? = if (isNull(key)) null else get(key).toString()
fun JSONObject.long(key: String): Long? = if (isNull(key)) null else optLong(key)
fun JSONArray.objects(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

fun json(vararg pairs: Pair<String, Any?>): JSONObject =
    JSONObject().also { for ((key, value) in pairs) it.put(key, value ?: JSONObject.NULL) }

/** The start of a stream, at most [most] bytes. Older Androids have no call for this. */
fun java.io.InputStream.start(most: Int): String {
    val all = java.io.ByteArrayOutputStream()
    val part = ByteArray(8_192)
    while (all.size() < most) {
        val got = read(part, 0, minOf(part.size, most - all.size()))
        if (got < 0) break
        all.write(part, 0, got)
    }
    return all.toByteArray().decodeToString()
}

fun list(items: Iterable<Any?>): JSONArray = JSONArray().also { for (item in items) it.put(item) }

/** Its field names. Android has no keySet here. */
fun JSONObject.fields(): List<String> = keys().asSequence().toList()
