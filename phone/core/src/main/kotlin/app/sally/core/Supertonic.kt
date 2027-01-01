package app.sally.core

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.text.Normalizer
import java.util.Random

/**
 * Supertonic 3, a voice that runs on the phone. It turns words into sound with
 * four small models and nothing else: no account, and nothing leaves the phone.
 *
 * Written from Supertone's Java example (MIT licence): see phone/licences/supertonic.txt.
 * The model itself is under the OpenRAIL-M licence, which you get with the download.
 */
class Supertonic(folder: File, speaker: String, threads: Int = THREADS) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val sessions = mutableListOf<OrtSession>()
    private val tensors = mutableListOf<OnnxTensor>()

    val sampleRate: Int
    private val chunk: Int
    private val channels: Int
    private val indexer: LongArray
    private val duration: OrtSession
    private val encoder: OrtSession
    private val estimator: OrtSession
    private val vocoder: OrtSession
    private val styleDuration: OnnxTensor
    private val styleText: OnnxTensor

    init {
        val config = JSONObject(File(folder, "onnx/tts.json").readText())
        val sound = config.getJSONObject("ae")
        val latent = config.getJSONObject("ttl")
        sampleRate = sound.getInt("sample_rate")
        chunk = sound.getInt("base_chunk_size") * latent.getInt("chunk_compress_factor")
        channels = latent.getInt("latent_dim") * latent.getInt("chunk_compress_factor")
        val list = JSONArray(File(folder, "onnx/unicode_indexer.json").readText())
        indexer = LongArray(list.length()) { list.getLong(it) }

        val options = OrtSession.SessionOptions()
        try {
            options.setIntraOpNumThreads(threads)
            duration = load(folder, "duration_predictor", options)
            encoder = load(folder, "text_encoder", options)
            estimator = load(folder, "vector_estimator", options)
            vocoder = load(folder, "vocoder", options)
            val style = JSONObject(File(folder, "voice_styles/$speaker.json").readText())
            styleDuration = keep(styleOf(style.getJSONObject("style_dp")))
            styleText = keep(styleOf(style.getJSONObject("style_ttl")))
        } catch (error: Throwable) {
            close()
            throw error
        } finally {
            options.close()
        }
    }

    private fun load(folder: File, name: String, options: OrtSession.SessionOptions): OrtSession =
        env.createSession(File(folder, "onnx/$name.onnx").path, options).also { sessions += it }

    /** One piece of text, a sentence or two, as sound between -1 and 1. */
    fun say(text: String, steps: Int = STEPS, speed: Float = SPEED, noise: Random = Random()): FloatArray {
        val ids = ids(text)
        if (ids.isEmpty()) return FloatArray(0)
        val length = ids.size.toLong()

        return floats(FloatArray(ids.size) { 1f }, 1, 1, length).use { mask ->
            OnnxTensor.createTensor(env, LongBuffer.wrap(ids), longArrayOf(1, length)).use { words ->
                val seconds = duration.run(mapOf("text_ids" to words, "style_dp" to styleDuration, "text_mask" to mask))
                    .use { read(it.get(0) as OnnxTensor)[0] / speed }
                val samples = (seconds * sampleRate).toInt().coerceIn(1, sampleRate * MOST_SECONDS)
                val frames = (samples + chunk - 1) / chunk

                encoder.run(mapOf("text_ids" to words, "style_ttl" to styleText, "text_mask" to mask)).use { encoded ->
                    // Starts as noise, and each step takes some of it away.
                    var latent = FloatArray(channels * frames) { noise.nextGaussian().toFloat() }
                    floats(FloatArray(frames) { 1f }, 1, 1, frames.toLong()).use { frameMask ->
                        floats(floatArrayOf(steps.toFloat()), 1).use { total ->
                            repeat(steps) { step ->
                                floats(latent, 1, channels.toLong(), frames.toLong()).use { noisy ->
                                    floats(floatArrayOf(step.toFloat()), 1).use { now ->
                                        latent = estimator.run(
                                            mapOf(
                                                "noisy_latent" to noisy, "text_emb" to encoded.get(0) as OnnxTensor,
                                                "style_ttl" to styleText, "latent_mask" to frameMask, "text_mask" to mask,
                                                "current_step" to now, "total_step" to total,
                                            ),
                                        ).use { read(it.get(0) as OnnxTensor) }
                                    }
                                }
                            }
                        }
                    }
                    floats(latent, 1, channels.toLong(), frames.toLong()).use { clean ->
                        vocoder.run(mapOf("latent" to clean)).use { wave ->
                            val all = read(wave.get(0) as OnnxTensor)
                            if (all.size > samples) all.copyOf(samples) else all
                        }
                    }
                }
            }
        }
    }

    override fun close() {
        tensors.forEach { it.close() }
        tensors.clear()
        sessions.forEach { it.close() }
        sessions.clear()
    }

    /** The numbers the model reads. A letter it doesn't know is left out. */
    private fun ids(text: String): LongArray {
        val points = prepare(text).codePoints().toArray()
        return points.asSequence().mapNotNull { point -> indexer.getOrNull(point)?.takeIf { it >= 0 } }.toList().toLongArray()
    }

    private fun keep(tensor: OnnxTensor) = tensor.also { tensors += it }

    private fun floats(values: FloatArray, vararg shape: Long): OnnxTensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape)

    private fun read(tensor: OnnxTensor): FloatArray {
        val buffer = tensor.floatBuffer
        return FloatArray(buffer.remaining()).also { buffer.get(it) }
    }

    private fun styleOf(part: JSONObject): OnnxTensor {
        val dims = part.getJSONArray("dims")
        val shape = LongArray(dims.length()) { dims.getLong(it) }
        val values = FloatArray(shape.fold(1L, Long::times).toInt())
        var at = 0
        fun walk(items: JSONArray) {
            for (index in 0 until items.length()) {
                val item = items.get(index)
                if (item is JSONArray) walk(item) else values[at++] = (item as Number).toFloat()
            }
        }
        walk(part.getJSONArray("data"))
        require(at == values.size) { "The voice file is the wrong shape." }
        return OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape)
    }

    companion object {
        /** More steps sound a little cleaner and take longer. */
        const val STEPS = 6
        const val SPEED = 1.05f
        /** Four threads keep a phone quick without warming it for nothing. */
        val THREADS = minOf(4, Runtime.getRuntime().availableProcessors())
        private const val MOST_SECONDS = 60
        private const val PIECE = 240
        private const val JOIN = 160
        private val SENTENCE_END = Regex("(?<=[.!?…。])\\s+")
        /** A full stop that doesn't end a sentence: a title, or the number of a list item. */
        private val NOT_AN_END = Regex("(^|\\s)(Mr|Mrs|Ms|Dr|Prof|St|vs|e\\.g|i\\.e|\\d{1,2})\\.$")

        /** The text as the model was taught to read it, marked with its language. */
        fun prepare(text: String, lang: String = if (mostlyLatin(text)) "en" else "na"): String {
            var words = Normalizer.normalize(text, Normalizer.Form.NFKD)
            val kept = StringBuilder()
            words.codePoints().forEach { point ->
                // Emojis are seen, not said.
                if (point !in 0x1F000..0x1FAFF && point !in 0x2600..0x27BF && point != 0xFE0F && point != 0x200D) kept.appendCodePoint(point)
            }
            words = kept.toString()
            for ((from, to) in PLAIN) words = words.replace(from, to)
            words = words.replace(Regex("\\s+"), " ").replace(Regex(" ([,.!?;:])"), "$1").trim()
            if (words.isNotEmpty() && words.last() !in ".!?;:,'\")]}…。") words += "."
            return "<$lang>$words</$lang>"
        }

        private fun mostlyLatin(text: String): Boolean {
            val letters = text.filter { it.isLetter() }
            return letters.count { it.code < 0x250 } * 2 >= letters.length
        }

        /**
         * A long answer in pieces, so the first words are heard while the rest is
         * still being made. The first piece is one sentence.
         */
        fun pieces(text: String): List<String> {
            val all = mutableListOf<String>()
            for (sentence in text.split("\n").flatMap { sentences(it) }.flatMap { cut(it) }) {
                if (all.size > 1 && all.last().length + sentence.length < JOIN) all[all.lastIndex] = "${all.last()} $sentence" else all += sentence
            }
            return all
        }

        /** One line's sentences. A line with no mark at its end gets one, so it isn't run into the next. */
        private fun sentences(line: String): List<String> {
            val found = mutableListOf<String>()
            for (part in line.trim().split(SENTENCE_END)) {
                if (found.isNotEmpty() && NOT_AN_END.containsMatchIn(found.last())) found[found.lastIndex] = "${found.last()} $part" else found += part
            }
            val said = found.filter { it.any(Char::isLetterOrDigit) }.toMutableList()
            if (said.isNotEmpty() && said.last().last() !in ".!?…。:;,'\")]}") said[said.lastIndex] = said.last() + "."
            return said
        }

        /** A very long sentence is cut at a comma or a space. */
        private fun cut(sentence: String): List<String> {
            if (sentence.length <= PIECE) return listOf(sentence)
            val head = sentence.take(PIECE)
            val comma = head.lastIndexOf(", ").takeIf { it > PIECE / 3 }?.plus(1)
            val space = head.lastIndexOf(' ').takeIf { it > 0 }
            val at = comma ?: space ?: PIECE
            // Cut between words, it mustn't sound like the end of a sentence.
            val first = sentence.take(at).trim() + if (comma == null && space != null) "," else ""
            return listOf(first) + cut(sentence.substring(at).trim())
        }

        private val PLAIN = listOf(
            "–" to "-", "‑" to "-", "—" to "-", "_" to " ", "“" to "\"", "”" to "\"", "‘" to "'", "’" to "'",
            "´" to "'", "`" to "'", "[" to " ", "]" to " ", "|" to " ", "/" to " ", "#" to " ", "→" to " ", "←" to " ",
            "♥" to "", "☆" to "", "♡" to "", "©" to "", "\\" to "", "@" to " at ", "e.g.," to "for example, ", "i.e.," to "that is, ",
        )
    }
}
