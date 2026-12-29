/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.MarginLayoutParams
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut

/**
 * What a tile takes beside its lines, device px, uncut: the card's paddings and borders less ha-tile-container's
 * `margin: calc(-1 * var(--ha-card-border-width, 1px))`, and `.content`'s two 10 px paddings, 36 px icon and 10 px gap
 * (`.vertical`: two 8 px paddings, the icon over the lines).
 */
private fun TileCardView.besideLinesPx(): Double =
    paddingLeft + paddingRight + 2.0 * containerMarginPx + (if (verticalInfo) 16.0 else 66.0) * cardContext.dp

/**
 * The tile's min-content width uncut, for [laid], the one its views add up to in whole px, their lines measured at
 * their own widths. Four lengths cut to whole px made a tile 1.2 CSS px too narrow at 1.33x, and each column of a
 * layout-card start that much too early (#3493). [laid] when something else than the icon and the lines sets it (features).
 */
internal fun TileCardView.tileMinContentExactPx(laid: Int, lines: List<TextView>): Float {
    val icon = iconFrame ?: return laid.toFloat()
    val row = icon.parent as? ViewGroup ?: return laid.toFloat()
    val line = lines.maxOfOrNull { it.measuredWidth } ?: 0
    val outer = tileContainer?.layoutParams as? MarginLayoutParams
    val beside = paddingLeft + paddingRight + (outer?.leftMargin ?: 0) + (outer?.rightMargin ?: 0) + row.paddingLeft + row.paddingRight
    val shape = icon.layoutParams as MarginLayoutParams
    val content = if (verticalInfo) maxOf(shape.width, line) else shape.width + shape.leftMargin + shape.rightMargin + line
    if (inlineFeatures != null || icon.visibility == View.GONE || beside + content != laid) return laid.toFloat()
    val dp = cardContext.dp
    if (verticalInfo) return (besideLinesPx() + maxOf(36.0 * dp, line.toDouble())).toFloat()
    val per = GeckoTextCut.appUnitsPerDevPx(dp)
    return (besideLinesPx() + (lines.maxOfOrNull { GeckoTextCut.cachedAdvances(it.text, it.paint, per).sum() } ?: 0).toDouble() / per).toFloat()
}

/**
 * A fixed text box can recut its state in place. Leave the grid alone when the same title still
 * sets the width, using the line advances from [tileMinContentExactPx]. A vertical tile takes
 * whole measured widths, and features can set their own minimum, so let the grid measure those.
 */
internal fun TileCardView.stateMayResizeColumn(previous: CharSequence): Boolean {
    if (previous === stateView.text || stateView.visibility == View.GONE) return false
    if (verticalInfo || titleView.visibility == View.GONE || config.raw.has("features") || iconFrame?.visibility != View.VISIBLE) return true
    val per = GeckoTextCut.appUnitsPerDevPx(cardContext.dp)
    val title = GeckoTextCut.cachedAdvances(titleView.text, titleView.paint, per).sum()
    fun wider(text: CharSequence) = GeckoTextCut.cachedAdvances(text, stateView.paint, per).sum() > title
    return wider(previous) || wider(stateView.text)
}

/**
 * Tells the lines of a tile [widthPx] wide the exact room they have: one that just fits its column, as wide as the
 * tile's min-content, isn't cut for the part of a px its view is narrower. Not beside inline features: they take half of it.
 */
internal fun TileCardView.giveLinesExactRoom(widthPx: Int) {
    if (inlineFeatures != null) return
    val room = (ExactOrigin.exactWidthOf(this, widthPx) ?: return) - besideLinesPx()
    if (room > 0) for (line in listOf(titleView, stateView)) (line as? GeckoCutText)?.placeExactBox(room.toFloat())
}
