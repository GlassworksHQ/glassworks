/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

/** The lights' noise (#4709): it hides the steps of a dark gradient without dots of its own. */
class GrainTest {
    @Test fun everyValueIsAsFrequentAndItsMeanIsNothing() {
        for (layer in 0..7) {
            val all = (0 until 64).flatMap { y -> (0 until 64).map { x -> Grain.at(x, y, layer) } }
            assertEquals(64, all.toSet().size)
            assertTrue(all.groupBy { it }.values.all { it.size == 64 })
            assertEquals(0f, all.average().toFloat(), 1e-6f)
            assertTrue(all.all { abs(it) < 1f })
        }
        assertEquals(Grain.at(3, 5, 0), Grain.at(67, 133, 0), 0f)
    }

    /** Averaged over 4 by 4 pixels, as the eye does, much less of it is left than of noise that falls anywhere. */
    @Test fun fewDotsClump() {
        fun left(at: (Int, Int) -> Float): Double {
            var all = 0.0
            var sum = 0.0
            for (y in 0 until 60) for (x in 0 until 60) {
                var v = 0f
                for (j in 0..3) for (i in 0..3) v += at(x + i, y + j)
                sum += (v / 16) * (v / 16)
                all += at(x, y) * at(x, y)
            }
            return sqrt(sum / all)
        }
        val white = Dither().let { d -> Array(64) { FloatArray(64) { d.noise() } } }
        for (layer in 0..7) assertTrue("layer $layer", left { x, y -> Grain.at(x, y, layer) } < .13)
        assertTrue(left { x, y -> white[y][x] } > .2)
    }

    /** No stripes: over 8 by 8 pixels the dark part of setup's room has the exact color, also between two steps. Without the noise it hasn't. */
    @Test fun aDarkGradientHasNoStripes() {
        val wash = UplightMath.setup(1440f, 720f)
        val (w, h) = 1122 to 374
        val gain = wash.gain(w, h)
        val c = FloatArray(4)
        fun off(px: ByteArray): Double {
            var sum = 0.0
            var n = 0
            for (y in 40 until 200 step 8) for (x in 400 until 900 step 8) for (channel in 0..2) {
                var d = 0.0
                for (j in y until y + 8) for (i in x until x + 8) {
                    wash.sample(((i + .5f) / w - .5f) * wash.width, (j + .5f) / h * wash.height - wash.above, c)
                    d += (px[(j * w + i) * 4 + channel].toInt() and 255) - (listOf(10, 11, 15)[channel] + c[channel] * gain)
                }
                sum += (d / 64) * (d / 64)
                n++
            }
            return sqrt(sum / n)
        }
        val noisy = off(wash.bake(w, h))
        val even = off(wash.bake(w, h, even = true))
        println("off by $noisy with noise, $even without")
        assertTrue("$noisy, $even without", noisy < .06 && noisy < even / 3)
    }
}
