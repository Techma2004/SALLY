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
        // Every speaker with a few step counts, to weigh speed against clearness.
        val tries = listOf(4, Supertonic.STEPS, 8).flatMap { steps -> VoicePack.SPEAKERS.map { it to steps } }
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

        // A whole answer, with Sally's four threads and with one, as a slower phone might manage.
        val pieces = Supertonic.pieces(ANSWER)
        File(folder, "pieces.txt").writeText(pieces.joinToString("\n"))
        for (threads in listOf(Supertonic.THREADS, 1)) {
            Supertonic(pack.where, "F1", threads).use { voice ->
                for (steps in listOf(Supertonic.STEPS, ReadAhead.FEWER_STEPS)) {
                    val made = mutableListOf<Double>()
                    var seconds = 0.0
                    for (piece in pieces) {
                        val from = System.nanoTime()
                        seconds += voice.say(piece, steps, noise = Random(7)).size.toDouble() / voice.sampleRate
                        made += (System.nanoTime() - from) / 1e9
                    }
                    // Before, each piece was only made once half a second of the last was left.
                    val before = made.drop(1).sumOf { maxOf(0.0, it - 0.5) }
                    times.appendLine(
                        "speed: Supertonic, $threads threads, $steps steps: %.1f s of speech made in %.1f s; the old way was silent for %.1f s"
                            .format(seconds, made.sum(), before),
                    )
                }
                times.appendLine(playedAhead(voice, pieces, threads))
            }
        }
        File(folder, "times.txt").writeText(times.toString())
    }

    /** The real ReadAhead, into a stand-in speaker that holds a second and plays in real time. */
    private fun playedAhead(voice: Supertonic, pieces: List<String>, threads: Int): String {
        val started = System.nanoTime()
        var first = 0.0
        var until = 0L
        var dry = 0L
        ReadAhead(voice.sampleRate) { false }.read(pieces, { piece, steps -> voice.say(piece, steps, noise = Random(7)) }) { sound ->
            val now = System.nanoTime()
            if (until == 0L) first = (now - started) / 1e9 else if (now > until) dry += now - until
            until = maxOf(until, now) + sound.size * 1_000_000_000L / voice.sampleRate
            val wait = (until - System.nanoTime()) / 1_000_000 - 1000
            if (wait > 0) Thread.sleep(wait)
        }
        return "speed: read ahead, $threads threads: first words after %.1f s, then silent for %.1f s".format(first, dry / 1e9)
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
        const val ANSWER = "$WORDS Before you go, charge your phone and take the notes from yesterday, " +
            "because the lecturer may ask about them. If the bus is late, send a short message to the group " +
            "so nobody waits for you. After the class you can rest and eat something.\n" +
            "Then we will look at your assignment together\n" +
            "It has three questions, and the second one is the hardest."
    }
}
