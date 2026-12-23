/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.HaGridLayout
import kotlin.math.roundToInt

/** Mushroom cards without controls reuse a tile's views, but the vertical state item
 * has a 10 px gap followed by 20 and 16 px lines (shared/state-item.ts and state-info.ts). */
internal fun TileCardView.snapMushroomTileIcon(icon: View, badge: View?, title: View, state: View) {
    val primary = if (title.visibility == View.VISIBLE) 20 else 0
    val secondary = if (state.visibility == View.VISIBLE) 16 else 0
    // An empty name takes no line, but only disabling both infos removes the slot and its gap.
    val gap = if (primary + secondary == 0 && MushroomAppearance.of(config.raw).noInfo) 0 else 10
    val dp = cardContext.dp
    val row = (title.parent as View).parent as View
    val top = GeckoSnap.topIn(row, this) + (row.height - (36 + gap + primary + secondary) * dp) / 2f
    snapMushroomIcon(icon, badge, dp, top)
}

/** Snap each child from the CSS box before rounding the disc. At hdpi its top can
 * be 28.5 px, with the 0.667em symbol at 37.49 and the badge at 24. */
internal fun CardSurface.snapMushroomIcon(icon: View, badge: View?, dp: Float, top: Float) {
    val track = (layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss?.times(dp)
    val box = track?.takeIf { it.isFinite() && it.roundToInt() == width } ?: width.toFloat()
    // As in ButtonCardGrid, carry the difference between the two inset remainders.
    // CardSurface keeps the border in paddingLeft/Right and truncates CSS padding with ctx.px.
    val correction = activeCardMod.paddingInsets?.let {
        val left = it.left * dp
        val right = it.right * dp
        (left - left.toInt()) - (right - right.toInt())
    } ?: 0f
    val center = (box + paddingLeft - paddingRight + correction) / 2f
    val radius = 18f * dp
    fun place(child: View, x: Float, y: Float) {
        if (child.visibility != View.VISIBLE) return
        var left = 0
        var node = child
        while (node !== this) {
            left += node.left
            node = node.parent as? View ?: return
        }
        child.offsetLeftAndRight(x.roundToInt() - left)
        child.offsetTopAndBottom(y.roundToInt() - GeckoSnap.topIn(child, this))
    }
    val half = radius * 0.667f
    place(icon, center - half, top + radius - half)
    if (badge != null) place(badge, center + radius + (3 - 16) * dp, top - 3 * dp)
}
