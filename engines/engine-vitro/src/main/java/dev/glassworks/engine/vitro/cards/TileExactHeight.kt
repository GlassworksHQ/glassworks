/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.LinearLayout

/**
 * HA's tile's exact height, device px ([dev.glassworks.engine.vitro.ui.ExactHeight], #2475), for a tile at its own
 * height (in a stack, not a sections grid's fixed rows), with no features and its entity found. NaN otherwise, and for
 * a Mushroom card drawn as a tile.
 *
 * - Horizontal: the info row's 56 CSS px minimum, which holds the 36.8 px info column. 84 px at 1.5x, whole.
 * - Vertical (`.vertical`): 10 px paddings, the 36 px icon, a 10 px gap, then the 22.4 px primary line over the 14.4 px
 *   secondary. GeckoView stacks 102.8 CSS px, 154.2 device px at 1.5x, where the view rounds each line up (34 and 22)
 *   and is 155. In a stack the card is 153.2 px in GeckoView and 154 here (#2475 device run, `tile-vertical-in-stack`).
 *
 * The card's own border and its container's margins are whole px in both ([measureCard]), so only the info row
 * differs: the card's height less the row's whole px, plus the row's exact height. [container] is `ha-tile-container`,
 * its first child the info row ([title] and [state] under the icon when [vertical]). A tile with a fixed info height
 * ([fixedInfo]) is in a grid's fixed rows, whose cell is its height.
 */
internal fun TileCardView.tileExactHeightPx(
    container: LinearLayout?,
    vertical: Boolean,
    fixedInfo: Boolean,
    title: View,
    state: View,
): Float {
    if (!isTile || fixedInfo || container == null || container.childCount != 1 || inlineFeatures != null) return Float.NaN
    if (missingWarning?.visibility == View.VISIBLE) return Float.NaN
    val row = container.getChildAt(0)
    // Horizontal, only at its minimum: a taller row (larger text) has a height this doesn't know.
    if (!vertical && row.measuredHeight != row.minimumHeight) return Float.NaN
    var rowCss = if (vertical) 10f + 36f + 10f + 10f else 56f
    if (vertical && title.visibility != View.GONE) rowCss += 22.4f
    if (vertical && state.visibility != View.GONE) rowCss += 14.4f
    return measuredHeight - row.measuredHeight + rowCss * resources.displayMetrics.density
}
