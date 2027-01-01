package app.sally.core

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Downloads the real voice and has it speak, as the phone would. It only runs
 * when SALLY_VOICE_TRY names a folder, because the download is large.
 */
class VoiceTryTest {
    @Test
    fun `the downloaded voice says a few sentences`() {
        val folder = File(System.getenv("SALLY_VOICE_TRY") ?: return)
        val pack = VoicePack(File(folder, "voice"))
        pack.get()
        assertTrue(pack.ready, pack.now().toString())

        val times = StringBuilder()
        // Every speaker, and one of them with fewer and more steps, to weigh speed against clearness.
        val tries = VoicePack.SPEAKERS.map { it to Supertonic.STEPS } + listOf("F1" to 4, "F1" to 8)
        for ((speaker, steps) in tries) {
            val loading = System.nanoTime()
            Supertonic(pack.where, speaker).use { voice ->
                val loaded = (System.nanoTime() - loading) / 1e9
                val started = System.nanoTime()
                val parts = Supertonic.pieces(WORDS).map { voice.say(it, steps = steps, noise = Random(7)) }
                val took = (System.nanoTime() - started) / 1e9
                val sound = FloatArray(parts.sumOf { it.size })
                parts.fold(0) { at, part -> part.copyInto(sound, at); at + part.size }

                val seconds = sound.size.toDouble() / voice.sampleRate
                val loudness = sqrt(sound.sumOf { (it * it).toDouble() } / sound.size)
                times.appendLine(
                    "$speaker, $steps steps: loaded in %.1f s, %.1f s of speech made in %.1f s, loudness %.3f"
                        .format(loaded, seconds, took, loudness),
                )
                assertTrue(sound.all { it.isFinite() }, speaker)
                assertTrue(seconds > 4, "$speaker spoke for $seconds s")
                assertTrue(loudness > 0.01, "$speaker is nearly silent: $loudness")
                write(File(folder, "sample-$speaker-$steps.wav"), sound, voice.sampleRate)
            }
        }
        File(folder, "times.txt").writeText(times.toString())
    }

    private fun write(file: File, sound: FloatArray, rate: Int) {
        val data = sound.size * 2
        val bytes = ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN)
        bytes.put("RIFF".toByteArray()).putInt(36 + data).put("WAVEfmt ".toByteArray())
        bytes.putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
        bytes.put("data".toByteArray()).putInt(data)
        for (sample in sound) bytes.putShort((sample.coerceIn(-1f, 1f) * 32767).toInt().toShort())
        file.writeBytes(bytes.array())
    }

    private companion object {
        const val WORDS = "Hello, I'm Sally. This is how I sound when I read to you. " +
            "Your meeting is on Tuesday at half past ten, and the weather should be warm."
    }
}
