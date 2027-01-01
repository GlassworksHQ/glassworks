/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.roundToInt

/** Mushroom cards without controls reuse a tile's views, but the vertical state item
 * has `--spacing` (10 px) gap followed by `--card-primary-line-height` (20 px) and `--card-secondary-line-height` (16 px)
 * lines (shared/state-item.ts and state-info.ts). */
internal fun TileCardView.snapMushroomTileIcon(icon: View, badge: View?, title: View, state: View) {
    val sizes = mushroomSizes
    val iconSize = sizes?.iconSizeDp ?: 36f
    val primaryLine = sizes?.primary?.line ?: 20f
    val secondaryLine = sizes?.secondary?.line ?: 16f
    val primary = if (title.visibility == View.VISIBLE) primaryLine else 0f
    val secondary = if (state.visibility == View.VISIBLE) secondaryLine else 0f
    // An empty name takes no line, but only disabling both infos removes the slot and its gap.
    val gap = if (primary + secondary == 0f && MushroomAppearance.of(config.raw).noInfo) 0f else (sizes?.spacingDp ?: 10f)
    val dp = cardContext.dp
    val row = (title.parent as View).parent as View
    val top = GeckoSnap.topIn(row, this) + (row.height - (iconSize + gap + primary + secondary) * dp) / 2f
    // The disc at the px nearest its exact top, a half down the page, and each line's baseline from its own (#4001).
    ((icon.parent as View).parent as? View)?.let { disc -> disc.offsetTopAndBottom(top.roundToInt() - GeckoSnap.topIn(disc, this)) }
    snapMushroomIcon(icon, badge, dp, top, sizes)
    val labels = title.parent as View
    fun line(text: View, y: Float, height: Float) {
        if (height <= 0f || text !is TextView || (text as? GeckoCutText)?.lineBoxShiftPx ?: 0 != 0) return
        val baseline = GeckoSnap.au(y, dp) + GeckoSnap.baselineInLine(text.paint, GeckoSnap.au(height * dp, dp), dp)
        text.baselineAt(GeckoSnap.snap(baseline, dp) - GeckoSnap.topIn(labels, this))
    }
    line(title, top + (iconSize + gap) * dp, primary)
    line(state, top + (iconSize + gap + primary) * dp, secondary)
}

/** Snap each child from the CSS box before rounding the disc. At hdpi its top can
 * be 28.5 px, with the 0.667em symbol at 37.49 and the badge at 24. */
internal fun CardSurface.snapMushroomIcon(icon: View, badge: View?, dp: Float, top: Float, sizes: MushroomSizes? = null) {
    val track = (layoutParams as? HaGridLayout.LayoutParams)?.exactWidthCss?.times(dp)
    val box = track?.takeIf { it.isFinite() && it.roundToInt() == width } ?: width.toFloat()
    // As in ButtonCardGrid, carry the difference between the two inset remainders.
    // CardSurface keeps the border in paddingLeft/Right and truncates CSS padding with ctx.px.
    val correction = activeCardMod.paddingInsets?.let {
        val left = it.left * dp
        val right = it.right * dp
        (left - left.toInt()) - (right - right.toInt())
    } ?: 0f
    // Between borders whose widths differ, the middle is half the difference off.
    val (left, right) = borderEndsPastTopPx
    val center = (box + paddingLeft - paddingRight + correction + left - right) / 2f
    val iconSize = sizes?.iconSizeDp ?: 36f
    val symbolSize = sizes?.iconSymbolSizeDp ?: (iconSize * 0.667f)
    val badgeSize = sizes?.badgeSizeDp ?: 16f
    val radius = iconSize / 2f * dp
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
    val half = symbolSize / 2f * dp
    place(icon, center - half, top + radius - half)
    // `:host([rtl]) .icon ::slotted(*[slot="badge"]) { left: -3px }`: the upper left in a right-to-left page.
    if (badge != null) place(badge, if (pageRtl(this)) center - radius - 3f * dp else center + radius + (3f - badgeSize) * dp, top - 3f * dp)
}
