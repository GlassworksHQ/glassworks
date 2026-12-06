/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.theme.ThemeResolver

/**
 * Whether a card's card_mod [css] sets its `ha-card`'s border style with `!important`, so a container's inline
 * `border: none` (vertical-stack-in-card 1.1.4's `ele.style.border = 'none'`, vertical-stack-in-card.js:235, normal
 * priority) loses to it, as an author `!important` declaration beats a normal inline one in the browser: the card keeps
 * its card_mod border ([CardSurface.makeBorderless]). Only a declaration that sets the style counts (`border`, a side's
 * shorthand, `border-style`, a side's `border-*-style`), and not to `none` or `hidden`: an `!important` width or color
 * alone leaves the inline `none` style, and no border.
 */
internal fun cardModBorderImportant(css: String?): Boolean {
    if (css.isNullOrBlank() || !css.contains("important", ignoreCase = true)) return false
    return ThemeResolver.cssRulesImportant(css).any { (selector, decls) ->
        selector.split(',').any { it.trim().replace(Regex("\\s+"), " ") in CARD_SELECTORS } &&
            decls.any { (name, value, important) ->
                important && STYLE_SETTERS.matches(name.trim().lowercase()) &&
                    value.split(Regex("\\s+")).none { it.equals("none", true) || it.equals("hidden", true) }
            }
    }
}

private val CARD_SELECTORS = setOf("ha-card", ":host", ":host ha-card", ":host > ha-card")
private val STYLE_SETTERS = Regex("^border(-(top|right|bottom|left))?(-style)?$")
