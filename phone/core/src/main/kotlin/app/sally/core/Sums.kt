package app.sally.core

import java.math.BigDecimal
import java.math.MathContext
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/** Works out a sum exactly as written, so Sally never has to guess one. */
object Sums {
    private val functions: Map<String, (Double) -> Double> = mapOf(
        "sqrt" to { x -> kotlin.math.sqrt(x) }, "abs" to { x -> abs(x) }, "ln" to { x -> kotlin.math.ln(x) },
        "log" to { x -> kotlin.math.log10(x) }, "exp" to { x -> kotlin.math.exp(x) },
        // Angles are in radians. rad(30) turns 30 degrees into radians.
        "sin" to { x -> kotlin.math.sin(x) }, "cos" to { x -> kotlin.math.cos(x) }, "tan" to { x -> kotlin.math.tan(x) },
        "asin" to { x -> kotlin.math.asin(x) }, "acos" to { x -> kotlin.math.acos(x) }, "atan" to { x -> kotlin.math.atan(x) },
        "rad" to { x -> Math.toRadians(x) }, "deg" to { x -> Math.toDegrees(x) },
    )

    fun solve(sum: String): String {
        val reader = Reader(sum.take(500).replace("×", "*").replace("÷", "/").replace("−", "-").replace(",", "").replace("**", "^"))
        val value = reader.sum()
        if (!reader.over()) throw Problem("I can't read \"$sum\" as a sum.")
        if (!value.isFinite()) throw Problem("That has no number as its answer.")
        return written(value)
    }

    /** Twelve figures, without the noise that computers add after them. */
    private fun written(value: Double): String {
        if (abs(value) < 1e-12) return "0"
        val round = BigDecimal(value).round(MathContext(12)).stripTrailingZeros()
        return if (abs(value) >= 1e15 || abs(value) < 1e-6) round.toString() else round.toPlainString()
    }

    private class Reader(val text: String) {
        private var at = 0
        private var deep = 0

        private fun skip() {
            while (at < text.length && text[at].isWhitespace()) at++
        }

        private fun take(mark: Char): Boolean {
            skip()
            if (at >= text.length || text[at] != mark) return false
            at++
            return true
        }

        fun over(): Boolean {
            skip()
            return at == text.length
        }

        fun sum(): Double {
            if (++deep > 50) throw Problem("That sum is too deep for me.")
            var value = product()
            while (true) {
                value = when {
                    take('+') -> value + product()
                    take('-') -> value - product()
                    else -> break
                }
            }
            deep--
            return value
        }

        private fun product(): Double {
            var value = signed()
            while (true) {
                value = when {
                    take('*') -> value * signed()
                    take('/') -> value / signed()
                    take('%') -> value % signed()
                    else -> return value
                }
            }
        }

        /** -2^2 is -4, as it is on paper. */
        private fun signed(): Double = when {
            take('-') -> -signed()
            take('+') -> signed()
            else -> power()
        }

        private fun power(): Double {
            val base = whole()
            return if (take('^')) base.pow(signed()) else base
        }

        private fun whole(): Double {
            var value = single()
            while (take('!')) {
                if (value < 0 || value > 170 || value != floor(value)) throw Problem("A factorial needs a whole number from 0 to 170.")
                value = (2..value.toInt()).fold(1.0) { all, next -> all * next }
            }
            return value
        }

        private fun single(): Double {
            if (take('(')) return sum().also { if (!take(')')) throw Problem("A bracket isn't closed.") }
            skip()
            val from = at
            while (at < text.length && (text[at].isDigit() || text[at] == '.')) at++
            if (at > from) return text.substring(from, at).toDoubleOrNull() ?: throw Problem("\"${text.substring(from, at)}\" isn't a number.")
            while (at < text.length && text[at].isLetter()) at++
            return when (val name = text.substring(from, at).lowercase()) {
                "pi", "π" -> Math.PI
                "e" -> Math.E
                else -> {
                    val function = functions[name] ?: throw Problem("I can't read that sum.")
                    if (!take('(')) throw Problem("Put brackets after $name.")
                    function(sum()).also { if (!take(')')) throw Problem("A bracket isn't closed.") }
                }
            }
        }
    }
}
