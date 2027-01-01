package app.sally.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** A stand-in voice and a stand-in speaker that plays in real time. */
class ReadAheadTest {
    private val rate = 1000

    /** Like the phone's speaker: holds 50 ms, and remembers how long it ran dry. */
    private class Loudspeaker {
        var dry = 0L
        var played = 0
        private var until = 0L
        fun play(sound: FloatArray) {
            val now = System.nanoTime()
            if (until != 0L && now > until) dry += now - until
            until = maxOf(until, now) + sound.size * 1_000_000L
            played++
            val wait = (until - System.nanoTime()) / 1_000_000 - 50
            if (wait > 0) Thread.sleep(wait)
        }
    }

    private val pieces = List(5) { "Abc" }

    @Test
    fun `the next piece is made while this one plays`() {
        val speaker = Loudspeaker()
        // 200 ms of sound and a 200 ms pause, made in 250 ms.
        ReadAhead(rate) { false }.read(pieces, { _, _ -> Thread.sleep(250); FloatArray(200) { 0.5f } }, speaker::play)
        assertEquals(5, speaker.played)
        assertTrue(speaker.dry < 100_000_000, "silent for ${speaker.dry / 1_000_000} ms between pieces")
    }

    @Test
    fun `a slow phone gets fewer steps after the first piece`() {
        val asked = mutableListOf<Int>()
        ReadAhead(rate) { false }.read(pieces.take(3), { _, steps -> asked += steps; Thread.sleep(220); FloatArray(200) }) {}
        assertEquals(listOf(Supertonic.STEPS, ReadAhead.FEWER_STEPS, ReadAhead.FEWER_STEPS), asked)
    }

    @Test
    fun `stop ends the playing and the making`() {
        var stopped = false
        var made = 0
        var played = 0
        ReadAhead(rate) { stopped }.read(List(50) { "Abc" }, { _, _ -> made++; Thread.sleep(20); FloatArray(100) }) {
            played++
            stopped = true
        }
        assertEquals(1, played)
        assertTrue(made < 50, "made $made")
    }

    @Test
    fun `a voice that breaks down is reported`() {
        var made = 0
        var played = 0
        assertFailsWith<IllegalStateException> {
            ReadAhead(rate) { false }.read(pieces, { _, _ -> check(made++ == 0) { "no memory" }; FloatArray(100) }) { played++ }
        }
        assertEquals(1, played)
    }
}
