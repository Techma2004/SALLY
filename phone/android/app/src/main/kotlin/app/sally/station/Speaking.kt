package app.sally.station

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import app.sally.core.ReadAhead
import app.sally.core.Supertonic
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Reads with the downloaded voice. The sound is made a piece at a time, ahead of
 * what's playing, so the first words come soon and the rest follows on.
 */
class Speaking(private val folder: File) {
    private val work = Executors.newSingleThreadExecutor()
    private val turn = AtomicInteger()

    @Volatile private var playing: AudioTrack? = null

    // Only the worker thread touches these. Loading takes a moment, so it stays.
    private var model: Supertonic? = null
    private var speaker: String? = null

    /** [done] after the last word. [failed] when this phone can't run the voice. Neither after stop(). */
    fun say(text: String, who: String, pace: Float, done: () -> Unit, failed: () -> Unit) {
        val mine = stop()
        work.execute {
            if (turn.get() != mine) return@execute
            var track: AudioTrack? = null
            try {
                val voice = load(who)
                val out = player(voice.sampleRate).also { track = it }
                playing = out
                out.play()
                var written = 0
                ReadAhead(voice.sampleRate) { turn.get() != mine }.read(
                    Supertonic.pieces(text),
                    make = { piece, steps -> voice.say(piece, steps = steps, speed = Supertonic.SPEED * pace) },
                ) { sound ->
                    // Ahead of the threads making the sound, so the speaker isn't kept waiting.
                    Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
                    written += play(out, sound, mine)
                }
                // Silence after the words, so even a short reading fills the speaker enough to start.
                play(out, FloatArray(out.bufferSizeInFrames), mine)
                // Waits for the speaker to finish, but never forever.
                var last = -1
                var still = 0
                while (turn.get() == mine && out.playbackHeadPosition < written && still < 50) {
                    Thread.sleep(40)
                    val now = out.playbackHeadPosition
                    still = if (now == last) still + 1 else 0
                    last = now
                }
                if (turn.get() == mine) done()
            } catch (error: Throwable) {
                // Too little memory, or an engine that won't start here.
                unload()
                if (turn.get() == mine) failed()
            } finally {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
                playing = null
                track?.release()
            }
        }
    }

    /** Quiet now. Gives the number of the new turn. */
    fun stop(): Int {
        val next = turn.incrementAndGet()
        runCatching { playing?.run { pause(); flush() } }
        return next
    }

    fun close() {
        stop()
        work.execute(::unload)
        work.shutdown()
    }

    private fun load(who: String): Supertonic {
        model?.takeIf { speaker == who }?.let { return it }
        unload()
        return Supertonic(folder, who).also { model = it; speaker = who }
    }

    private fun unload() {
        model?.close()
        model = null
    }

    private fun play(out: AudioTrack, sound: FloatArray, mine: Int): Int {
        var at = 0
        while (at < sound.size && turn.get() == mine) {
            val took = out.write(sound, at, minOf(out.sampleRate / 10, sound.size - at), AudioTrack.WRITE_BLOCKING)
            if (took <= 0) break
            at += took
        }
        return at
    }

    private fun player(rate: Int): AudioTrack {
        val format = AudioFormat.Builder()
            .setSampleRate(rate)
            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val least = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(format)
            // A second of sound, at four bytes a sample.
            .setBufferSizeInBytes(maxOf(least, rate * 4))
            .build()
    }
}
