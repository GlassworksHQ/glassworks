/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.View.GONE
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.abs
import kotlin.math.max

/**
 * mushroom-card's `.container` in the cards [MushroomShellCardView] draws: the state item, and the actions under it, each as high as its
 * CSS sizes say, uncut (#3493). A stack of these cards came out 2 to 7 px short on a phone.
 */
internal class MushroomShellColumn(context: Context) : CssColumn(context) {
    private var header: View? = null
    private var headerPx: () -> Float = { Float.NaN }

    /** [view]'s exact height, device px, is [px]: asked after each measure, as its lines and the controls beside it come and go. */
    fun knowHeader(view: View, px: () -> Float) {
        header = view
        headerPx = px
    }

    override fun exactOf(c: View): Double {
        if (c !== header || stretched && (c.layoutParams as LayoutParams).weight > 0f) return super.exactOf(c)
        val px = headerPx()
        // More than its sizes can lose: something in it has a height this doesn't know, and it keeps its own.
        return if (px.isNaN() || abs(px - c.measuredHeight) > 4) super.exactOf(c) else px.toDouble()
    }
}

/**
 * The state item's exact height, device px (Mushroom 5.5.1 `state-item.ts`, `state-info.ts`): the icon beside the lines or over them,
 * `--spacing` between, and `--spacing` around it. Beside its controls (`layout: horizontal`) the column has that spacing, and the
 * controls may be the taller of the two.
 */
internal fun mushroomHeaderPx(
    ctx: VitroCardContext, sizes: MushroomSizes, look: MushroomAppearance, primary: View, secondary: View, controls: CssColumn,
): Float {
    val spacing = sizes.spacingDp * ctx.dp
    val icon = if (look.iconType == "none") 0f else sizes.iconSizeDp * ctx.dp
    val lines = (if (primary.visibility == GONE) 0f else ctx.scaledSp(sizes.primary.line) * ctx.dp) +
        (if (secondary.visibility == GONE) 0f else ctx.scaledSp(sizes.secondary.line) * ctx.dp)
    val item = if (look.layout == "vertical") icon + (if (icon > 0f && !look.noInfo) spacing else 0f) + lines else max(icon, lines)
    if (look.layout != "horizontal") return item + 2 * spacing
    return if (controls.visibility == GONE) item else max(item, controls.exactHeightPx)
}
