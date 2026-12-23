/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.parity

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * A square of the shape check ([ParityGates.worstSsim]) whose only ink is the soft edge of a line just outside it (#3628).
 *
 * GeckoView stretches a chart's canvas by a px when its box isn't a whole number of device px, so an upright line covers
 * .43 .90 .84 .32 of its four columns where Vitro's, in the same place, covers .26 1 1 0. A square that starts on the fourth
 * column holds a faint stripe on one side and nothing on the other, and scores 0.44; one with the line in it, 0.97.
 */
internal object SoftEdge {
    /** The stripe is at most this wide, CSS px: one device px at a density of 1.5, and the sample it shares. */
    const val STRIP_CSS = 1

    /**
     * How faint the stripe is, as a share of the line's own contrast in the same picture (.32 of it was measured), and how
     * far the two pictures may be apart on the line too: a soft edge moves less than this from one column to the next, where
     * a line that's missing, moved by a px, half as strong, wider or shorter differs by half of it or more.
     */
    const val MAX_SHARE = 0.4

    /** How far past the square's border the line is looked at, and how far the square moves to take it in, CSS px. */
    const val LINE_CSS = 2
    const val MOVE_CSS = 4

    /** Luma a flat place may be off by: [ParityGates.FLAT_VARIANCE]'s standard deviation. */
    private const val NOISE = 8.0

    /**
     * How far to move the square of [side] samples at ([x], [y]) so that it holds the line whose soft edge is all it has, or
     * null when that isn't what it has. [a] and [b] are the two pictures' luma, [sw] x [sh] samples, [scale] a CSS px.
     */
    fun move(a: DoubleArray, b: DoubleArray, sw: Int, sh: Int, x: Int, y: Int, side: Int, scale: Int): IntArray? {
        val far = MOVE_CSS * scale
        // Each border as (depth into the square, place along it) -> index, with where the square goes.
        val sides = listOf<Pair<IntArray, (Int, Int) -> Int>>(
            intArrayOf(-far, 0) to { d, t -> (y + t) * sw + x + d },
            intArrayOf(far, 0) to { d, t -> (y + t) * sw + x + side - 1 - d },
            intArrayOf(0, -far) to { d, t -> (y + d) * sw + x + t },
            intArrayOf(0, far) to { d, t -> (y + side - 1 - d) * sw + x + t },
        )
        return sides.firstOrNull { (to, at) ->
            x + to[0] >= 0 && y + to[1] >= 0 && x + to[0] + side <= sw && y + to[1] + side <= sh && onlySoft(a, b, side, scale, at)
        }?.first
    }

    private fun onlySoft(a: DoubleArray, b: DoubleArray, side: Int, scale: Int, at: (Int, Int) -> Int): Boolean {
        val strip = STRIP_CSS * scale
        val ga = ground(a, side, strip, at) ?: return false
        val gb = ground(b, side, strip, at) ?: return false
        val line = LINE_CSS * scale
        var soft = false
        for (t in 0 until side) {
            val la = strongest(a, ga, t, line, at); val lb = strongest(b, gb, t, line, at)
            val most = if (la * lb > 0) max(NOISE, MAX_SHARE * min(abs(la), abs(lb))) else NOISE
            for (d in -line until strip) {
                val da = a[at(d, t)] - ga; val db = b[at(d, t)] - gb
                if (abs(da - db) > most) return false
                if (d < 0) continue
                if (!faint(da, la) || !faint(db, lb)) return false
                if (max(abs(da), abs(db)) > NOISE) soft = true
            }
        }
        return soft
    }

    private fun faint(ink: Double, line: Double) = abs(ink) <= NOISE || (ink * line > 0 && abs(ink) <= MAX_SHARE * abs(line))

    /** The luma of the square without its stripe, or null when that isn't flat: something else is in it. */
    private fun ground(p: DoubleArray, side: Int, strip: Int, at: (Int, Int) -> Int): Double? {
        var sum = 0.0; var squares = 0.0
        for (d in strip until side) for (t in 0 until side) { val v = p[at(d, t)]; sum += v; squares += v * v }
        val n = (side - strip) * side
        val mean = sum / n
        return mean.takeIf { squares / n - mean * mean < ParityGates.FLAT_VARIANCE }
    }

    /** The strongest contrast to [ground] just outside the border at [t]: the line the stripe belongs to. */
    private fun strongest(p: DoubleArray, ground: Double, t: Int, line: Int, at: (Int, Int) -> Int): Double =
        (1..line).map { p[at(-it, t)] - ground }.maxByOrNull { abs(it) }!!
}
