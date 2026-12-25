/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

internal const val PRESS_COLOR = "button-card-ripple-color"

/**
 * A press on a button-card (7.1.1, `styles.ts`): `--button-card-ripple-color`, which is the button's color unless the
 * card's styles set one, else `--button-card-ripple-pressed-color` (its docs have that one first; its CSS doesn't), else
 * `ha-ripple`'s own, [none]; at `--button-card-ripple-pressed-opacity`, 0.12 by default.
 */
internal fun buttonCardPress(vars: Map<String, String>, none: Int, color: (String, Map<String, String>) -> Int?): Int {
    val pressed = listOf(PRESS_COLOR, "button-card-ripple-pressed-color").firstNotNullOfOrNull { vars[it] }
    val opacity = vars["button-card-ripple-pressed-opacity"]?.trim()?.toFloatOrNull()?.coerceIn(0f, 1f) ?: 0.12f
    return cardRipple(pressed?.let { color(it, vars) } ?: none, opacity)
}
