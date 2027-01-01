package app.sally.core

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import kotlin.concurrent.thread

/** One file of the voice: its size, the fingerprint it must have, and where it is if not with the rest. */
data class VoiceFile(val path: String, val size: Long, val print: String, val from: String? = null)

/**
 * The Supertonic voice that you can download. Every file is pinned to one
 * version and checked against its fingerprint, so what runs on the phone is what
 * was tried. Until you ask for it, nothing is fetched.
 */
class VoicePack(
    private val folder: File,
    private val home: String = HOME,
    private val files: List<VoiceFile> = FILES,
) {
    private var had = 0L
    private var busy = false
    private var stop = false
    private var problem: String? = null

    val size = files.sumOf { it.size }

    /** True once every file has arrived and been checked. */
    val ready: Boolean
        get() = File(folder, DONE).isFile && files.all { File(folder, it.path).length() == it.size }

    val where: File get() = folder

    @Synchronized
    fun now(): JSONObject = json(
        "state" to if (busy) "downloading" else if (ready) "ready" else if (problem != null) "failed" else "none",
        "size" to size, "had" to had, "problem" to problem,
    )

    /** Starts the download and returns at once. now() says how far it is. */
    fun download(): JSONObject {
        synchronized(this) {
            if (busy || ready) return now()
            busy = true
            stop = false
            problem = null
            had = 0
        }
        thread(name = "voice") { get() }
        return now()
    }

    /** Fetches what's missing. A file that already arrived whole is kept. */
    fun get() {
        var why: String? = null
        try {
            File(folder, DONE).delete()
            for (file in files) fetch(file)
            File(folder, DONE).writeText("ok")
        } catch (error: Stopped) {
            why = null
        } catch (error: Damaged) {
            why = "A file arrived damaged, so it was thrown away. Try again."
        } catch (error: IOException) {
            why = "The download stopped. Check your connection and the free space, then try again."
        } catch (error: Exception) {
            why = "The download didn't work. Try again."
        } finally {
            synchronized(this) {
                busy = false
                problem = why
            }
        }
    }

    @Synchronized
    fun remove(): JSONObject {
        if (busy) {
            stop = true
            return now()
        }
        folder.deleteRecursively()
        had = 0
        problem = null
        return now()
    }

    private fun fetch(file: VoiceFile) {
        val target = File(folder, file.path)
        if (target.length() == file.size && matches(target, file)) {
            synchronized(this) { had += file.size }
            return
        }
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        val line = URL("${file.from ?: home}/${file.path}").openConnection() as HttpURLConnection
        try {
            line.connectTimeout = 15_000
            line.readTimeout = 30_000
            line.setRequestProperty("User-Agent", "Sally")
            if (line.responseCode != 200) throw IOException("answer ${line.responseCode}")
            var count = 0L
            line.inputStream.use { from ->
                part.outputStream().use { to ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = from.read(buffer)
                        if (read < 0) break
                        if (synchronized(this) { stop }) throw Stopped()
                        count += read
                        // More than was promised can't be the right file.
                        if (count > file.size) throw Damaged()
                        to.write(buffer, 0, read)
                        synchronized(this) { had += read }
                    }
                }
            }
            if (count < file.size) throw IOException("short")
            if (!matches(part, file)) throw Damaged()
            target.delete()
            if (!part.renameTo(target)) throw IOException("rename")
        } finally {
            part.delete()
            line.disconnect()
            if (synchronized(this) { stop }) folder.deleteRecursively()
        }
    }

    /** A 64-letter fingerprint is the file's SHA-256. A 40-letter one is Git's own, used for the small files. */
    private fun matches(found: File, file: VoiceFile): Boolean {
        val git = file.print.length == 40
        val digest = MessageDigest.getInstance(if (git) "SHA-1" else "SHA-256")
        if (git) digest.update("blob ${found.length()}\u0000".toByteArray())
        found.inputStream().use { from ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = from.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) } == file.print
    }

    private class Stopped : IOException()
    private class Damaged : IOException()

    companion object {
        private const val DONE = "checked"

        // Supertone's own Supertonic 3, held at one version.
        private const val HOME = "https://huggingface.co/Supertone/supertonic-3/resolve/3cadd1ee6394adea1bd021217a0e650ede09a323"

        // Three of its four models are a quarter of the size in soniqo's int8 copy,
        // and sound as good. Its fourth, the vocoder, turns speech into noise.
        private const val SMALL = "https://huggingface.co/soniqo/Supertonic-3-ONNX-INT8/resolve/11f5965fd0bc7dfb191a16d83772fc658a3c03d8"
        val SPEAKERS = listOf("F1", "F2", "M1", "M2")
        val FILES = listOf(
            VoiceFile("LICENSE", 15_007, "1e2cbe6cef94c8cdf3ed1fcebc0f5317ca7ad5a1"),
            VoiceFile("onnx/tts.json", 8_253, "28575b0793c92607a0f0a292550df9bd17709a79"),
            VoiceFile("onnx/unicode_indexer.json", 277_676, "3aaf4d33024aff0be455633c24b3636b3a810150"),
            VoiceFile("onnx/duration_predictor.onnx", 1_281_963, "e83ca3cadfcd91a3919c4dc62280cbfbe28c57a71319e7539e792a8d756bfe9e", SMALL),
            VoiceFile("onnx/text_encoder.onnx", 9_805_085, "40cec03cc9944f1718a24b46089e4c56af7ada8972bf0f54b6e145ed6eeb595d", SMALL),
            VoiceFile("onnx/vocoder.onnx", 101_424_195, "085de76dd8e8d5836d6ca66826601f615939218f90e519f70ee8a36ed2a4c4ba"),
            VoiceFile("onnx/vector_estimator.onnx", 65_360_765, "23a2100f2984e0af8705a99664eded73979b6ef2398e8b28f3f65afe5b856846", SMALL),
            VoiceFile("voice_styles/F1.json", 292_046, "421365f307ed1535d8da16845031d0e9fa3e60c5"),
            VoiceFile("voice_styles/F2.json", 292_423, "b09a3a433df8a4856d1d7d64736a56ddf37a4ea3"),
            VoiceFile("voice_styles/M1.json", 291_748, "bddfff85a7c4c140c11620bd7005d86681dccdac"),
            VoiceFile("voice_styles/M2.json", 292_055, "602ff6c4d6d48cdb71c37461f7c175d71fe8b34b"),
        )
    }
}
