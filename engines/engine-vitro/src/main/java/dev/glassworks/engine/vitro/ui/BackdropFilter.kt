/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.ColorMatrix
import dev.glassworks.engine.vitro.cards.CssFilter

/**
 * `--ha-card-backdrop-filter`, what `ha-card` gives its `backdrop-filter` (#4227): a blur of [blurPx] CSS px (the standard
 * deviation), the color functions [before] it and those [after] it, in the order CSS runs them.
 */
internal class BackdropFilter(val blurPx: Float, val before: List<ColorMatrix>, val after: List<ColorMatrix>) {
    companion object {
        /** `blur(12px) saturate(1.3)`: a name and what's in its brackets, which holds no other brackets. */
        private val FUNCTION = Regex("""\s*([a-z-]+)\(\s*([^()]*?)\s*\)\s*""")
        private val LENGTH = Regex("""([0-9]*\.?[0-9]+)px""")
        private val AMOUNT = Regex("""[0-9]*\.?[0-9]+%?""")

        private val RADIUS = Regex("""([0-9]*\.?[0-9]+)(px|em|rem)?""")
        private val ZERO_PRODUCT = Regex("""blur\(\s*calc\(\s*0\s*\*\s*[0-9]*\.?[0-9]+(?:px|em|rem)\s*\)\s*\)""")

        /** Dialogs need only know if a valid filter blurs. Frosted Glass appends a zero-length calc to its blur. */
        fun hasBlur(css: String?): Boolean {
            if (css == null) return false
            val value = css.trim().lowercase(java.util.Locale.ROOT)
            var at = 0
            var blurs = false
            while (at < value.length) {
                val zero = ZERO_PRODUCT.matchAt(value, at)
                if (zero != null) {
                    at = zero.range.last + 1
                } else {
                    val function = FUNCTION.matchAt(value, at) ?: return false
                    val (name, amount) = function.destructured
                    if (name == "blur" && amount.isNotEmpty()) {
                        val length = RADIUS.matchEntire(amount) ?: return false
                        val radius = length.groupValues[1].toFloatOrNull() ?: return false
                        if (!radius.isFinite() || radius > 0f && length.groupValues[2].isEmpty()) return false
                        if (radius > 0f) blurs = true
                    } else if (name != "blur" && (name !in COLORS || amount.isNotEmpty() && !AMOUNT.matches(amount))) return false
                    at = function.range.last + 1
                }
                while (at < value.length && value[at].isWhitespace()) at++
            }
            return blurs
        }

        /** GeckoView blurs no wider (`MAX_BLUR_RADIUS`, WebRender's picture.rs). */
        private const val WIDEST = 100f

        /** The color functions a real value has. Any other one isn't drawn half: the whole value is a gap. */
        private val COLORS = setOf("saturate", "brightness", "contrast", "grayscale")

        /** [css] with its variables filled in. Null when there's nothing to blur, or something in it that Vitro doesn't draw. */
        fun parse(css: String?): BackdropFilter? {
            val value = css?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
            val parts = ArrayList<Pair<String, String>>(2)
            var at = 0
            while (at < value.length) {
                val m = FUNCTION.find(value, at)?.takeIf { it.range.first == at } ?: return null
                parts += m.groupValues[1] to m.groupValues[2]
                at = m.range.last + 1
            }
            val blur = parts.singleOrNull { it.first == "blur" } ?: return null
            val px = LENGTH.matchEntire(blur.second)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f }?.coerceAtMost(WIDEST) ?: return null
            if (parts.any { (name, amount) -> name != "blur" && (name !in COLORS || amount.isNotEmpty() && !AMOUNT.matches(amount)) }) return null
            val i = parts.indexOf(blur)
            fun colors(from: List<Pair<String, String>>) = from.flatMap { (name, amount) -> CssFilter.steps("$name($amount)") }
            return BackdropFilter(px, colors(parts.subList(0, i)), colors(parts.subList(i + 1, parts.size)))
        }
    }
}
