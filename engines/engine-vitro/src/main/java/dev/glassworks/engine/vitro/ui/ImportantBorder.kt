/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import dev.glassworks.engine.vitro.theme.CardModClasses
import dev.glassworks.engine.vitro.theme.CssDropped
import dev.glassworks.engine.vitro.theme.ThemeResolver

/**
 * Which sides of a card's `ha-card` its card_mod [css] gives a border style with `!important`, left, top, right,
 * bottom. A container's inline `border: none` (vertical-stack-in-card 1.1.4's `ele.style.border = 'none'`,
 * vertical-stack-in-card.js:235, normal priority) loses to those, as an author `!important` declaration beats a normal
 * inline one in the browser, so those sides keep their card_mod border and the others lose theirs
 * ([CardSurface.makeBorderless]). Only a declaration that sets a style counts (`border` and `border-style` for every
 * side, a side's shorthand or `border-*-style` for that side), and not to `none` or `hidden`: an `!important` width or
 * color alone leaves the inline `none` style, and no border. A later `!important` declaration for a side wins.
 */
internal fun importantBorderSides(css: String?): BooleanArray {
    val kept = BooleanArray(4)
    if (css.isNullOrBlank() || !css.contains("important", ignoreCase = true)) return kept
    for ((selector, decls) in ThemeResolver.cssRulesImportant(css)) {
        if (selector.split(',').none { it.trim().replace(WHITESPACE, " ") in CARD_SELECTORS }) continue
        for ((name, value, important) in decls) {
            if (!important) continue
            val m = STYLE_SETTERS.matchEntire(name.trim().lowercase()) ?: continue
            val on = value.split(WHITESPACE).none { it.equals("none", true) || it.equals("hidden", true) }
            when (val side = m.groupValues[2]) {
                "" -> kept.fill(on)
                else -> kept[SIDES.indexOf(side)] = on
            }
        }
    }
    return kept
}

/**
 * The border on a card's surface drawable [d] (its [HaCardDrawable], also inside a [LayerDrawable]) cut down to [widths]
 * (left, top, right, bottom, px) in [colors]: no border at all when every width is 0. The fill and radius stay
 * ([CardSurface.makeBorderless]).
 */
internal fun keepBorderSides(d: Drawable?, widths: IntArray, colors: IntArray?) {
    when (d) {
        is HaCardDrawable -> (d.mutate() as HaCardDrawable).apply { setStroke(0, Color.TRANSPARENT); setBorderSides(widths.takeIf { w -> w.any { it > 0 } }, colors) }
        is LayerDrawable -> for (i in 0 until d.numberOfLayers) keepBorderSides(d.getDrawable(i), widths, colors)
    }
}

/**
 * Whether [css] sets [name] on the card's `ha-card` / `:host` with `!important` (ignoring dropped invalid values).
 * An author `!important` declaration beats an inline container reset (`stack-in-card` / `vertical-stack-in-card`).
 */
internal fun hasImportantProp(css: String?, name: String): Boolean = hasImportantProp(css, setOf(name))

/** [hasImportantProp] for any property in [names] (e.g. `background`, `background-color`, `background-image`). */
internal fun hasImportantProp(css: String?, names: Set<String>): Boolean {
    if (css.isNullOrBlank() || !css.contains("important", ignoreCase = true)) return false
    for ((selector, decls) in ThemeResolver.cssRulesImportant(css)) {
        if (selector.split(',').none { it.trim().replace(WHITESPACE, " ") in CARD_SELECTORS }) continue
        for ((name, value, important) in decls) {
            if (!important) continue
            val key = name.trim().lowercase()
            if (key in names && value.isNotBlank() && CssDropped.keeps(key, value)) return true
        }
    }
    return false
}

internal val IMPORTANT_BG_PROPS = setOf("background", "background-color", "background-image")

private val CARD_SELECTORS = setOf("ha-card", ":host", ":host ha-card", ":host > ha-card", CardModClasses.INLINE_CARD_SELECTOR, CardModClasses.CLASS_CARD_SELECTOR)
private val STYLE_SETTERS = Regex("^border(-(top|right|bottom|left))?(-style)?$")
private val WHITESPACE = Regex("\\s+")

/** The view's side order (left, top, right, bottom), as CardSurface keeps a border's sides. */
private val SIDES = listOf("left", "top", "right", "bottom")
