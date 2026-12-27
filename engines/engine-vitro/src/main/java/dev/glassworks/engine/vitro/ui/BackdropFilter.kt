/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.ColorMatrix
import dev.glassworks.engine.vitro.cards.CssFilter
import dev.glassworks.engine.vitro.theme.CssShadow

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

        private val FILTER = Regex("""([a-z-]+)\(([^()]*(?:\([^()]*\)[^()]*)*)\)\s*""")
        private val RADIUS = Regex("""(\+?(?:\d*\.)?\d+(?:e[+-]?\d+)?)(px|r?em|r?ex|r?ch|r?cap|r?ic|r?lh|[sld]?v(?:w|h|i|b|min|max)|cq(?:w|h|i|b|min|max)|cm|mm|q|in|pt|pc)?""")
        private val ANGLE = Regex("""[+-]?(?:\d*\.)?\d+(?:deg|grad|rad|turn)|0""")

        /** Null for an invalid filter so a sheet can take the dialog's fallback. `none` and zero blur override it. */
        fun hasBlur(css: String?): Boolean? {
            val value = css?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
            if (value.isEmpty()) return null
            if (value == "none") return false
            var at = 0
            var blurs = false
            while (at < value.length) {
                val function = FILTER.matchAt(value, at) ?: return null
                val name = function.groupValues[1]
                val arg = function.groupValues[2].trim()
                when (name) {
                    "blur" -> if ((radius(arg) ?: return null) > 0f) blurs = true
                    "hue-rotate" -> if (arg.isNotEmpty() && !ANGLE.matches(arg)) return null
                    "drop-shadow" -> if (CssShadow.read(arg)?.singleOrNull()?.let { !it.inset && it.lengths.size <= 3 } != true) return null
                    in COLORS, "opacity", "invert", "sepia" -> if (arg.isNotEmpty() && !AMOUNT.matches(arg.removePrefix("+"))) return null
                    else -> return null
                }
                at = function.range.last + 1
            }
            return blurs
        }

        /** Only the sign matters. Frosted Glass appends a length multiplied by zero. */
        private fun radius(arg: String): Float? {
            if (arg.isEmpty()) return 0f
            val calc = arg.startsWith("calc(") && arg.endsWith(')')
            val parts = if (calc) arg.substring(5, arg.lastIndex).split('*').map { it.trim() } else listOf(arg)
            if (parts.size !in 1..2) return null
            var result = 1f
            var units = 0
            for (part in parts) {
                val length = RADIUS.matchEntire(part) ?: return null
                result *= length.groupValues[1].toFloatOrNull() ?: return null
                if (length.groupValues[2].isNotEmpty()) units++
            }
            return result.takeIf { it.isFinite() && (units == 1 || it == 0f && !calc) }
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
