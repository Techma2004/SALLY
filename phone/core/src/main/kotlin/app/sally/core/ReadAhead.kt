package app.sally.core

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.thread
import kotlin.concurrent.withLock

/**
 * Reads a long text without stopping between its pieces: one thread makes the
 * sound ahead while this one plays it. It starts once enough is made that the
 * next piece should be ready in time.
 */
class ReadAhead(private val rate: Int, private val stopped: () -> Boolean) {
    /**
     * [make] turns a piece into sound, with that many steps. [play] gives sound to
     * the speaker and returns once the speaker has taken it all.
     */
    fun read(pieces: List<String>, make: (piece: String, steps: Int) -> FloatArray, play: (FloatArray) -> Unit) {
        val lock = ReentrantLock()
        val changed = lock.newCondition()
        fun rest() = changed.await(LOOK_MS, TimeUnit.MILLISECONDS)

        val ready = ArrayDeque<FloatArray>()
        var waiting = 0 // Samples made and not yet played.
        var made = 0
        var pace = 0.0 // Seconds of work for each second of sound.
        var readySince = 0L
        var failure: Throwable? = null
        var over = false

        val maker = thread(name = "sally-voice-maker") {
            var steps = Supertonic.STEPS
            try {
                for (piece in pieces) {
                    lock.withLock { while (!over && !stopped() && waiting > rate * MOST_AHEAD_SECONDS) rest() }
                    if (over || stopped()) break
                    val from = System.nanoTime()
                    val sound = make(piece, steps)
                    val took = (System.nanoTime() - from) / 1e9
                    val whole = joined(sound, piece)
                    lock.withLock {
                        pace = took / maxOf(0.1, sound.size.toDouble() / rate)
                        // A slow phone trades a little clearness for fewer waits.
                        if (pace > SLOW) steps = FEWER_STEPS
                        if (made++ == 0) readySince = System.nanoTime()
                        ready.addLast(whole)
                        waiting += whole.size
                        changed.signalAll()
                    }
                }
            } catch (error: Throwable) {
                lock.withLock {
                    failure = error
                    changed.signalAll()
                }
            }
        }

        fun enoughToStart(): Boolean {
            if (made == pieces.size || failure != null) return true
            if (System.nanoTime() - readySince > MOST_HOLD_NANOS) return true
            val next = pieces[made].length / LETTERS_A_SECOND
            return waiting.toDouble() / rate >= pace * next
        }

        try {
            for (at in pieces.indices) {
                val sound = lock.withLock {
                    while (!stopped() && failure == null && (ready.isEmpty() || (at == 0 && !enoughToStart()))) rest()
                    if (stopped()) return
                    if (ready.isEmpty()) throw failure!!
                    ready.removeFirst().also {
                        waiting -= it.size
                        changed.signalAll()
                    }
                }
                play(sound)
            }
        } finally {
            lock.withLock {
                over = true
                changed.signalAll()
            }
            // The model is only ever used by one reading at a time.
            maker.join()
        }
    }

    /** The piece with soft ends, so joins don't click, and the pause that follows it. */
    private fun joined(sound: FloatArray, piece: String): FloatArray {
        val pause = if (piece.endsWith(",") || piece.endsWith(";")) rate / 12 else rate / 5
        val whole = sound.copyOf(sound.size + pause)
        val fade = minOf(rate / 200, sound.size / 2)
        for (i in 0 until fade) {
            val part = i.toFloat() / fade
            whole[i] *= part
            whole[sound.size - 1 - i] *= part
        }
        return whole
    }

    companion object {
        const val FEWER_STEPS = 4
        private const val SLOW = 0.8
        private const val LETTERS_A_SECOND = 15.0
        private const val MOST_AHEAD_SECONDS = 30
        private const val MOST_HOLD_NANOS = 6_000_000_000L
        private const val LOOK_MS = 50L
    }
}
