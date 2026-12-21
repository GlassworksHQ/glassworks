/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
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
    val dp = resources.displayMetrics.density
    // Horizontal, only at its minimum: a taller row (larger text) has a height this doesn't know.
    if (!vertical) return if (row.measuredHeight == row.minimumHeight) measuredHeight - row.measuredHeight + 56f * dp else Float.NaN
    val icon = ((row as? ViewGroup)?.getChildAt(0)?.layoutParams as? ViewGroup.MarginLayoutParams) ?: return Float.NaN
    var linesPx = 0
    var linesCss = 0f
    if (title.visibility != View.GONE) { linesPx += title.layoutParams.height; linesCss += 22.4f }
    if (state.visibility != View.GONE) { linesPx += state.layoutParams.height; linesCss += 14.4f }
    return verticalTileExactPx(measuredHeight, row.measuredHeight, row.paddingTop + row.paddingBottom, icon.height + icon.bottomMargin, linesPx, linesCss, dp)
}

/**
 * A vertical tile's exact height, device px ([tileExactHeightPx]): the [card]'s whole px less its info [row]'s, plus the
 * row's exact height, 10 + 36 + 10 + 10 CSS px and its lines' [linesCss]. [padPx], [iconPx] (the icon and its gap) and
 * [linesPx] are the whole px the view lays the row out from. A row of any other height (a title that wraps, a taller
 * line, another icon slot) has a height this doesn't know: NaN, as for a horizontal row past its minimum.
 */
internal fun verticalTileExactPx(card: Int, row: Int, padPx: Int, iconPx: Int, linesPx: Int, linesCss: Float, dp: Float): Float =
    if (row != padPx + iconPx + linesPx) Float.NaN else card - row + (10f + 36f + 10f + 10f + linesCss) * dp

/**
 * A tile's lines under its icon's shape, exact device px, for where the shape sits ([dev.glassworks.engine.vitro.ui.ExactOrigin.alignTileIconY]):
 * 0 for a horizontal tile, whose row holds the shape alone; a vertical tile's 22.4 px primary line and 14.4 px secondary,
 * as [tileExactHeightPx] counts them. With a fixed info height ([fixedInfo], HA 2026.8's `.vertical.fixed-info-height`:
 * a sections grid's vertical tile whose rows aren't "auto"), ha-tile-info's `.info` column: the primary at least 32 px
 * (`--_tile-info-fixed-primary-min-height`, kept while empty), 2 px (`--_tile-info-fixed-gap`) over the secondary (0 px
 * with hide_state's empty span), the block at least 48 px (`--_tile-info-fixed-min-height`). So 48.4 px, and in two
 * 56 px rows the shape sits at 10 + (100 - 36 - 2 - 48.4) / 2 = 16.8 CSS px.
 */
internal fun TileCardView.tileLinesExactPx(vertical: Boolean, fixedInfo: Boolean, title: View, state: View): Float {
    if (!vertical) return 0f
    val css = if (fixedInfo) {
        maxOf(48f, 32f + 2f + if (state.visibility == View.VISIBLE) 14.4f else 0f)
    } else {
        (if (title.visibility == View.GONE) 0f else 22.4f) + (if (state.visibility == View.GONE) 0f else 14.4f)
    }
    return css * resources.displayMetrics.density
}
