/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Typeface
import dev.glassworks.engine.vitro.compat.MushroomTitleCss
import dev.glassworks.engine.vitro.compat.MushroomTitleCss.Part
import dev.glassworks.engine.vitro.theme.CssColors
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars
import dev.glassworks.ui.Inter
import java.util.Locale
import dev.glassworks.engine.vitro.ui.viewport

/** A text of the title card: sizes in dp, [line] NaN for `normal`, [family] null for the card's. */
internal data class TitleText(val size: Float, val weight: Int, val line: Float, val color: Int, val letter: Float, val family: String? = null)

/**
 * The title card's own look with a card_mod sheet over it, by CSS's cascade ([MushroomTitleCss]). A value that names a
 * variable that doesn't exist is `unset`: the text's inherited one, and no padding.
 */
internal class MushroomTitleStyle(private val ctx: VitroCardContext, css: String?) {
    private val decls = css?.let { MushroomTitleCss.split(ThemeResolver.stripCssComments(it)).first.filterNot(MushroomTitleCss::loses) }.orEmpty()
        .withIndex().sortedWith(compareBy({ it.value.important }, { it.value.weight }, { it.index })).map { it.value }
    private val vars = if (decls.isEmpty()) emptyMap() else ctx.styleVars().let {
        CssVariables(CssVariables.page(it, ctx.theme), ThemeResolver.parseCardMod(css.orEmpty(), it, ctx.theme).declarations)
    }
    private val lengths = PageLengths { ctx.viewport }

    /** True once any applied length read the page's `vw` or `vh` (#4199). */
    val askPage: Boolean get() = lengths.askPage

    private fun length(raw: String, em: Float): Float? = lengths.fluid(raw, em)

    /** [d]'s value with its variables filled in; null when one doesn't exist. */
    private fun value(d: MushroomTitleCss.Decl): String? =
        ThemeResolver.resolveValue(d.value, vars, 0).takeIf { it.isNotEmpty() && !CssVarCalls.contains(it) }?.let(::product)

    /** A length times a number worked out, as Home Assistant's own sizes are written: `calc(20px * var(--ha-font-size-scale))`. */
    private fun product(value: String): String = if (!value.contains("calc(", ignoreCase = true)) value else PRODUCT.replace(value) { m ->
        val (a, unit, b, unit2) = m.destructured
        val product = (a.toFloatOrNull() ?: Float.NaN) * (b.toFloatOrNull() ?: Float.NaN)
        if (product.isNaN() || unit.isNotEmpty() && unit2.isNotEmpty()) m.value else "$product$unit$unit2"
    }

    /** A padding: a share is of the card's width, which only the browser works out. */
    private fun space(raw: String): Float? = if ('%' in raw) null else length(raw, FONT)

    /** The card's padding, dp: [own] is Mushroom's (top, right, bottom, left). */
    fun padding(own: FloatArray): FloatArray {
        val box = own.copyOf()
        for (d in decls) {
            if (d.part != Part.CARD || !d.name.startsWith("padding")) continue
            val v = value(d)
            val side = SIDES.indexOf(d.name.removePrefix("padding-"))
            if (side >= 0) box[side] = if (v == null) 0f else space(v) ?: continue
            else {
                val all = if (v == null) listOf(0f) else CssSelector.splitTopLevel(v, ' ').filter { it.isNotBlank() }.map { space(it) ?: Float.NaN }
                if (all.size !in 1..4 || all.any(Float::isNaN)) continue
                box[0] = all[0]; box[1] = all.getOrElse(1) { all[0] }; box[2] = all.getOrElse(2) { all[0] }; box[3] = all.getOrElse(3) { box[1] }
            }
        }
        return FloatArray(4) { box[it].coerceAtLeast(0f) }
    }

    fun text(part: Part, own: TitleText): TitleText {
        fun <T> pick(name: String, own: T, unset: T, read: (String) -> T?): T {
            val d = decls.lastOrNull { it.part == part && it.name == name } ?: return own
            return read(value(d) ?: return unset) ?: own
        }
        val size = pick("font-size", own.size, FONT) { length(it, FONT)?.takeIf { v -> v >= 0f } }
        return TitleText(
            size = size,
            weight = pick("font-weight", own.weight, Inter.REGULAR, ::weight),
            line = pick("line-height", own.line, size * LINE) { v ->
                if (v.equals("normal", ignoreCase = true)) Float.NaN else v.toFloatOrNull()?.let { it * size } ?: length(v, size)
            },
            color = pick("color", own.color, ctx.theme.primaryTextColor) { if (MushroomTitleCss.inherits(it)) ctx.theme.primaryTextColor else CssColors.parse(it) },
            letter = pick("letter-spacing", own.letter, 0f) { v -> if (v.equals("normal", ignoreCase = true)) 0f else length(v, size) },
            family = pick("font-family", own.family, null) { v -> v.takeUnless(MushroomTitleCss::inherits) },
        )
    }

    companion object {
        /** What the texts inherit: Home Assistant's 14 px on 1.6. */
        private const val FONT = 14f
        private const val LINE = 1.6f
        private val PRODUCT = Regex("""calc\(\s*([\d.+-]+)([a-z]*)\s*\*\s*([\d.+-]+)([a-z]*)\s*\)""", RegexOption.IGNORE_CASE)
        private val SIDES = listOf("top", "right", "bottom", "left")

        fun weight(raw: String): Int? = when (raw.trim().lowercase(Locale.ROOT)) {
            "", "normal" -> Inter.REGULAR
            "bold" -> 700
            else -> raw.trim().toIntOrNull()?.coerceIn(100, 900)
        }

        /** The device px a line of [text] takes. */
        fun linePx(text: TitleText, dp: Float, ascent: Float, descent: Float, textPx: Float, face: Typeface?): Float =
            if (text.line.isNaN()) CssLineBoxSpan.normalLine(ascent, descent, textPx, face)[0] else text.line * dp
    }
}
