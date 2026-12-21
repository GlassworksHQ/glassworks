/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt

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
    ctx: VitroCardContext,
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
    if (title.visibility != View.GONE) linesPx += title.layoutParams.height
    if (state.visibility != View.GONE) linesPx += state.layoutParams.height
    val linesCss = tileLinesExactPx(ctx, true, false, title, state) / dp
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
 * ha-tile-info's two line boxes, exact device px: the primary's font (`--ha-font-size-m`, 14 px) on
 * `--ha-line-height-normal` (1.6), and the secondary's (`--ha-font-size-s`, 12 px) on `--ha-line-height-condensed`
 * (1.2), both in the theme's font scale: 22.4 and 14.4 CSS px by default. ha-tile-info sets those sizes itself, so
 * card-mod's `ha-card { font-size }` doesn't reach a tile's lines; a card drawn here that isn't a tile takes it
 * ([modSp]: the primary at it, the secondary at three quarters of it, at least 12). The view lays its lines out at
 * these, rounded ([TileCardView.onCardModApplied]).
 */
internal fun tileLinePx(ctx: VitroCardContext, modSp: Float?): Pair<Float, Float> {
    val primary = ctx.scaledSp(modSp ?: 14f)
    val secondary = ctx.scaledSp(modSp?.let { (it * 0.75f).coerceAtLeast(12f) } ?: 12f)
    return primary * 1.6f * ctx.dp to secondary * 1.2f * ctx.dp
}

/** The primary's line box, whole px as the view lays it out: with a fixed info height, at least its 32 px. */
internal fun tilePrimaryBoxPx(ctx: VitroCardContext, primary: Float, fixedInfo: Boolean): Int =
    if (fixedInfo) maxOf(primary.roundToInt(), ctx.px(32f)) else primary.roundToInt()

/**
 * A tile's lines under its icon's shape, exact device px, for where the shape sits ([dev.glassworks.engine.vitro.ui.ExactOrigin.alignTileIconY]):
 * 0 for a horizontal tile, whose row holds the shape alone; a vertical tile's primary and secondary lines ([tileLinePx]:
 * 22.4 and 14.4 CSS px at the default font, more with a theme's; card-mod's `font-size` doesn't reach them). With a fixed info height ([fixedInfo],
 * HA 2026.8's `.vertical.fixed-info-height`: a sections grid's vertical tile whose rows aren't "auto"), ha-tile-info's
 * `.info` column: the primary at least 32 px (`--_tile-info-fixed-primary-min-height`, 32 while empty), 2 px
 * (`--_tile-info-fixed-gap`) over the secondary (0 px with hide_state's empty span), the block at least 48 px
 * (`--_tile-info-fixed-min-height`). So 48.4 px at the default font, and in two 56 px rows the shape sits at
 * 10 + (100 - 36 - 2 - 48.4) / 2 = 16.8 CSS px.
 */
internal fun TileCardView.tileLinesExactPx(ctx: VitroCardContext, vertical: Boolean, fixedInfo: Boolean, title: View, state: View): Float {
    if (!vertical) return 0f
    val (primary, secondary) = tileLinePx(ctx, null)
    if (!fixedInfo) return (if (title.visibility == View.GONE) 0f else primary) + (if (state.visibility == View.GONE) 0f else secondary)
    val dp = ctx.dp
    val box = if (title.visibility == View.VISIBLE) maxOf(32f * dp, primary) else 32f * dp
    return maxOf(48f * dp, box + 2f * dp + if (state.visibility == View.VISIBLE) secondary else 0f)
}

/**
 * Snaps a tile's icon glyph and name/state baselines from the card's exact-top fraction ([dev.glassworks.engine.vitro.ui.ExactOrigin],
 * #3277, #3298, #3439), for both horizontal and vertical layouts.
 */
internal fun TileCardView.alignTileOriginY(
    ctx: VitroCardContext,
    iconFrame: View?,
    iconBadge: View,
    vertical: Boolean,
    fixedInfo: Boolean,
    title: android.widget.TextView,
    state: android.widget.TextView,
) {
    val shift = containerMarginPx - kotlin.math.floor(containerMarginPx + 0.5f)
    val linesExact = tileLinesExactPx(ctx, vertical, fixedInfo, title, state)
    dev.glassworks.engine.vitro.ui.ExactOrigin.alignTileIconY(this, iconFrame, iconBadge, ctx, shift, linesExact)
    dev.glassworks.engine.vitro.ui.ExactOrigin.alignTileTextY(
        this, title, state, shift, tileLinePx(ctx, null),
        frame = if (vertical) iconFrame else null, fixedInfo = fixedInfo, linesExactPx = linesExact, dp = ctx.dp,
    )
}
