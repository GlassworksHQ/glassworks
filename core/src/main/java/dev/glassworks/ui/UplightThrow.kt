/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui

import dev.glassworks.theme.Themes
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The light that a lamp's own line throws up the glass, on top of the room's ([UplightMath.Wash]): a pale core, the first
 * color, and the second further out, one falloff for all three, as on the Manage page. In px, for a lamp at its brightest;
 * [Uplight] makes it smaller below that. Pure.
 *
 * [width], [above] and [below] bound the picture, from the line. [under]: the line stands under something in the middle of
 * the glass, not at its foot, so a little of the light falls below it too.
 */
data class UplightThrow(
    val width: Float, val above: Float, val below: Float, val under: Boolean,
    /** How thick the line is. */
    val thick: Float,
    /** The line's two halves, and the light's first color and the one further out. */
    val light: LampLight,
    /** How much sooner the light falls away below a hanging line than above it. */
    val fallBelow: Float = 4.6f,
) {
    /** Premultiplied RGBA. An [even] one has no noise ([Grain]). */
    fun bake(w: Int, h: Int, even: Boolean = false): ByteArray {
        val px = ByteArray(w * h * 4)
        val a = light.paleA(PALE)
        val core = light.paleA(CORE_PALE)
        val fall = UplightMath.falloffTable
        fun at(x: Float, y: Float): Float { val r = sqrt(x * x + y * y) * (fall.size - 1); if (r >= fall.size - 1) return 0f; val i = r.toInt(); return fall[i] + (r - i) * (fall[i + 1] - fall[i]) }
        for (j in 0 until h) {
            val over = above - (j + .5f) / h * (above + below)
            // Below the line it's gone sooner.
            val y = if (over < 0f) -over * (if (under) fallBelow else 1f) else over
            val ends = if (under && over < 0f) 1f - Soft.smoothstep((-over / below - .45f) / .55f) else 1f
            for (i in 0 until w) {
                val x = ((i + .5f) / w - .5f) * width
                val c1 = CORE * at(x / (width * .20f), y / (above * .24f))
                val a1 = FIRST * at((x + width * .03f) / (width * .42f), y / (above * .62f))
                val b1 = SECOND * at((x - width * .04f) / (width * .50f), y / (above * .98f))
                if (c1 + a1 + b1 <= 0f) continue
                val o = (j * w + i) * 4
                // Each lies on the one before, the core on top.
                val ka = (1 - c1) * a1
                val kb = (1 - c1) * (1 - a1) * b1
                val sum = (c1 + ka + kb) * ends
                // It lies on the room's light, which has the first four places in the noise and most of what both need.
                fun step(v: Float, n: Int) = (v + if (even) 0f else .5f * Grain.at(i, j, 4 + n)).roundToInt().coerceIn(0, 255)
                val alpha = step(sum * 255f, 3)
                for (n in 0..2) {
                    val s = 16 - 8 * n
                    val v = ((core shr s and 255) * c1 + (a shr s and 255) * ka + (light.b shr s and 255) * kb) * ends
                    px[o + n] = min(step(v, n), alpha).toByte()
                }
                px[o + 3] = alpha.toByte()
            }
        }
        return px
    }

    companion object {
        private const val CORE = .72f
        private const val FIRST = .62f
        private const val SECOND = .36f
        private const val PALE = .10f
        private const val CORE_PALE = .80f

        /** Glows as the color itself does: a pale home's lamp stays pale. */
        private fun lit(c: Int): Int {
            val glows = UplightMath.asLight(c) ?: return c
            return if (glows == c) c else Themes.mix(glows, c, .55f)
        }

        /**
         * The lamp of a home whose colors are [a], [middle] and [b]. Far apart they'd turn green or gray between them: then the
         * lamp has the first alone, a little deeper further out, and the second is only in the room.
         */
        fun colors(a: Int, middle: Int, b: Int): LampLight {
            val first = lit(a)
            val second = lit(b)
            val far = abs(UplightMath.hue(first) - UplightMath.hue(second)).let { min(it, 360f - it) } > 70f
            return LampLight(first, if (far) UplightMath.deepened(Themes.mix(first, lit(middle), .45f), 1.45) else second)
        }
    }
}
