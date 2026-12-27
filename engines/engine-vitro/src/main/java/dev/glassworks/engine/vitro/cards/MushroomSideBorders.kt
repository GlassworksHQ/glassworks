/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.MarginLayoutParams
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import kotlin.math.floor

/*
 * A card_mod border whose sides differ on Mushroom's cards (#4013: `border-left: 4px solid …`). mushroom-card's host and the
 * template card's `.container` have `margin: calc(-1 * var(--ha-card-border-width, 1px))` on every side, whatever the
 * sides' own widths: the content moves in by what a side is wider than that variable. The cards work that out from the top
 * border, half px included ([CardSurface.laidBorderPx]); another side adds its whole px over the top's
 * ([CardSurface.borderPastTopPx]).
 */

/**
 * Places [container] in this card's border: [over] is the top border's width less the variable, px. A template card's row with
 * features stands in a column with them, both in Mushroom's one `.container`: there the column moves in by the sides. [lostTop] and
 * [lostBottom]: what the card's paddings lost to whole px ([uncutPaddingsPx]).
 */
internal fun CardSurface.placeInBorder(container: View, over: Float, lostTop: Float = 0f, lostBottom: Float = 0f) {
    val near = floor(over + 0.5f).toInt()
    val far = -floor(-over + 0.5f).toInt()
    (container as? CssColumn)?.around(over, near, far, lostTop, lostBottom)
    val column = (container.parent as? View)?.takeIf { it !== this }
    val (left, right, bottom) = Triple(borderPastTopPx(LEFT), borderPastTopPx(RIGHT), borderPastTopPx(BORDER_BOTTOM))
    if (column == null) return setMargins(container, near + left, near, far + right, far + bottom)
    setMargins(container, near, near, far, far)
    setMargins(column, left, 0, right, bottom)
}

/**
 * The same for the entity card's column, which lies on the whole surface of a card with an ordinary border: its sides alike and
 * as wide as the variable, less the part of a px GeckoView leaves out ([over] above -1). A thicker one moves the column in, a
 * thinner one or none lets it run out (#4125). In a card as high as its content ([freeHeight]) it reaches past the bottom by what it runs past both
 * borders (#4107).
 */
internal fun CardSurface.placeColumnInSides(column: View, over: Float, freeHeight: Boolean) {
    val apart = borderPastTopPx(LEFT) != 0 || borderPastTopPx(RIGHT) != 0 || borderPastTopPx(BORDER_BOTTOM) != 0
    if (apart || over >= 0.5f || over <= -1f) placeInBorder(column, over) else setMargins(column, 0, 0, 0, if (freeHeight) floor(over + 0.5f).toInt() - floor(-over + 0.5f).toInt() else 0)
}

/** The left and the right border's width over the top's, px: the middle of what's inside them is half their difference off. */
internal val CardSurface.borderEndsPastTopPx: Pair<Int, Int> get() = borderPastTopPx(LEFT) to borderPastTopPx(RIGHT)

/** The left and right borders' width over the top's, px: what a line between them is narrower by. */
internal fun CardSurface.borderAcrossPastTopPx(): Int = borderPastTopPx(LEFT) + borderPastTopPx(RIGHT)

private fun setMargins(v: View, left: Int, top: Int, right: Int, bottom: Int) {
    val lp = v.layoutParams as MarginLayoutParams
    if (lp.leftMargin != left || lp.topMargin != top || lp.rightMargin != right || lp.bottomMargin != bottom) lp.setMargins(left, top, right, bottom)
}

private const val LEFT = 0
private const val RIGHT = 2
internal const val BORDER_BOTTOM = 3
