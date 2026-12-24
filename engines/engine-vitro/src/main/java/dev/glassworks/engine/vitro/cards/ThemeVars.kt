/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.widget.TextView
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.styleVars
import dev.glassworks.ui.Inter
import java.util.Locale

/**
 * What `var(--[name])` gives in this card, or null when nothing sets it: a `card_mod` on the card or on one around it,
 * else the theme ([styleVars]). HA's cards read these with a default of their own, which stays the caller's.
 */
internal fun VitroCardContext.cssVar(name: String): String? {
    val set = cardVars[name] ?: theme.vars[name] ?: return null
    val value = if ("var(" in set) ThemeResolver.resolveValue(set, styleVars(), 0).trim() else set.trim()
    return value.takeIf { it.isNotEmpty() && it.lowercase(Locale.ROOT) !in KEYWORDS }
}

/** [cssVar] as a color, or null when it isn't one. */
internal fun VitroCardContext.cssVarColor(name: String): Int? = cssVar(name)?.let(ThemeResolver::parseColor)

/**
 * [cssVar] as a font size in CSS px, or null when it isn't a length: `em` and `%` are of [parent], the size of the text
 * around it. The dashboard's font scale is only in HA's own `--ha-font-size-*`, so it's taken out here: texts add it.
 * `0px` is a size too: the text takes no room.
 */
internal fun VitroCardContext.cssVarFontSize(name: String, parent: Float = 14f): Float? {
    val value = cssVar(name) ?: return null
    val em = parent * theme.fontScale
    // HA's own sizes are a calc() themselves, so one in a theme's calc() is nested: there it's only parentheses.
    val px = if (value.startsWith("calc(", ignoreCase = true)) MdCascade.length("calc" + value.replace("calc(", "(", ignoreCase = true), em, em)
    else CssLength.parse(value)?.toDp(em, em)
    return px?.takeIf { it >= 0f && it.isFinite() }?.let { it / theme.fontScale }
}

/**
 * `ha-tile-info`'s two lines as `--ha-tile-info-primary-*` and `--ha-tile-info-secondary-*` set them, else as HA does:
 * 14 px / 500 on 1.6 over 12 px / 400 on 1.2, in the primary text color. Sizes and lines are CSS px before the
 * dashboard's font scale. [own] is false for a Mushroom card drawn as a tile, whose lines are 20 and 16 px
 * (`--card-primary-line-height`, `--card-secondary-line-height`: Mushroom 5.3.0 src/utils/theme.ts) and which reads none
 * of the variables.
 */
internal class TileInfoStyle(private val ctx: VitroCardContext, private val own: Boolean = true) {
    /** [ha]: the line's height is HA's own for its size, which is what a card's places are worked out with. */
    class Line(val size: Float, val weight: Int, val line: Float, val spacingEm: Float, val color: Int, private val ha: Boolean = true) {
        /** [text]'s line box in GeckoView's app units, [ratio] times its size unless a theme sets it. */
        fun boxAu(text: TextView, ratio: Float, dp: Float): Int =
            GeckoSnap.au((if (ha || size == 0f) ratio else line / size) * text.textSize, dp)
    }

    val primary = line("ha-tile-info-primary", 14f, Inter.MEDIUM, if (own) 22.4f else 20f, 0.1f)
    val secondary = line("ha-tile-info-secondary", 12f, Inter.REGULAR, if (own) 14.4f else 16f, 0.4f)

    private fun line(name: String, size: Float, weight: Int, height: Float, spacing: Float): Line {
        val color = ctx.theme.primaryTextColor
        if (!own) return Line(size, weight, height, spacing / size, color)
        val px = ctx.cssVarFontSize("$name-font-size") ?: size
        val own = ctx.cssVarLine("$name-line-height", px)
        return Line(
            px,
            ctx.cssVar("$name-font-weight")?.let(ThemeResolver::parseFontWeight) ?: weight,
            own ?: if (px == size) height else px * (height / size),
            ctx.spacingEm(ctx.cssVarLength("$name-letter-spacing", px) ?: spacing, px),
            ctx.cssVarColor("$name-color") ?: color,
            ha = own == null,
        )
    }
}

/** [cssVar] as a `line-height` in CSS px before the font scale: a number or a length, for text of [size]. */
private fun VitroCardContext.cssVarLine(name: String, size: Float): Float? =
    cssVar(name)?.toFloatOrNull()?.takeIf { it > 0f }?.let { it * size } ?: cssVarFontSize(name, size)?.takeIf { it > 0f }

/** [cssVar] as a length in CSS px as drawn, negative too; `em` is of a text of [size], which the font scale makes larger. */
private fun VitroCardContext.cssVarLength(name: String, size: Float): Float? =
    CssLength.parse(cssVar(name), allowNegative = true, allowPercent = false)?.toDp(emFontDp = size * theme.fontScale)?.takeIf { it.isFinite() }

/** A `letter-spacing` of [px] CSS px in em of a text of [size]: the font scale makes the text larger, and not the spacing. */
internal fun VitroCardContext.spacingEm(px: Float, size: Float): Float = if (size > 0f) px / (size * theme.fontScale) else 0f

/**
 * This context for a card's title, whose font `ha-card` reads from `--ha-card-header-font-family` (the card's own by
 * default). The calendar card's title doesn't.
 */
internal fun VitroCardContext.headerText(): VitroCardContext {
    val scope = cssVar("ha-card-header-font-family")?.let(scope::withFontFamily) ?: return this
    return if (scope === this.scope) this else VitroCardContext(session, scope)
}

/** What a variable can hold that gives the text around it back. */
private val KEYWORDS = setOf("inherit", "initial", "unset", "revert", "revert-layer")
