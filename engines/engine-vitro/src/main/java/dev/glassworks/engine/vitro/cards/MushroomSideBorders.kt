/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import dev.glassworks.engine.vitro.ui.CardSurface
import kotlin.math.floor

/*
 * A card_mod border whose sides differ on Mushroom's cards (#4013: `border-left: 4px solid …`). mushroom-card's host and the
 * template card's `.container` have `margin: calc(-1 * var(--ha-card-border-width, 1px))` on every side, whatever the
 * sides' own widths: the content moves in by what a side is wider than that variable. The cards work that out from the top
 * border, half px included ([CardSurface.drawnBorderPx]); another side adds its whole px over the top's
 * ([CardSurface.borderPastTopPx]).
 */

/** Places [container] in this card's border: [over] is the top border's width less the variable, px. */
internal fun CardSurface.placeInBorder(container: View, over: Float) {
    val near = floor(over + 0.5f).toInt()
    val far = -floor(-over + 0.5f).toInt()
    setMargins(container, near + borderPastTopPx(LEFT), near, far + borderPastTopPx(RIGHT), far + borderPastTopPx(BORDER_BOTTOM))
}

/**
 * The same for a column that lies on a plain card's whole surface, [plain] px of border and all: it only moves for sides
 * that differ.
 */
internal fun CardSurface.placeColumnInSides(column: View, plain: Int) {
    val sides = drawnBorderSides
    val apart = sides.any { it != sides[0] }
    fun by(side: Int) = if (apart) sides[side] - plain else 0
    setMargins(column, by(LEFT), by(TOP), by(RIGHT), by(BORDER_BOTTOM))
}

/** The left and right borders' width over the top's, px: what a line between them is narrower by. */
internal fun CardSurface.borderAcrossPastTopPx(): Int = borderPastTopPx(LEFT) + borderPastTopPx(RIGHT)

private fun setMargins(v: View, left: Int, top: Int, right: Int, bottom: Int) {
    val lp = v.layoutParams as MarginLayoutParams
    if (lp.leftMargin != left || lp.topMargin != top || lp.rightMargin != right || lp.bottomMargin != bottom) lp.setMargins(left, top, right, bottom)
}

private const val LEFT = 0
private const val TOP = 1
private const val RIGHT = 2
internal const val BORDER_BOTTOM = 3
