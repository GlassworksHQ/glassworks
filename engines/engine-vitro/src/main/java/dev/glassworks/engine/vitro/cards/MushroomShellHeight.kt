/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.View.GONE
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ExactOrigin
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

    /**
     * The middle of the state item, exact px from the top of a card whose content starts at [from] and has [room] px: of the height the
     * [controls] leave, or of its own at the top. Beside them ([beside]), it's the middle of the content's. NaN in a slot too low for it,
     * where its lines are cut already.
     */
    fun headerCentre(from: Float, room: Float, controls: CssColumn, beside: Boolean): Float = when {
        stretched && beside -> from + room / 2
        stretched -> {
            val left = room - if (controls.visibility == GONE) 0f else controls.exactHeightPx
            if (left > headerPx() - 1) from + left / 2 else Float.NaN
        }
        else -> from + (if (beside) uncutPaddingsPx / 2 else 0f) + headerPx() / 2
    }

    override fun exactOf(c: View): Double {
        if (c !== header || stretched && (c.layoutParams as LayoutParams).weight > 0f) return super.exactOf(c)
        val px = headerPx()
        // More than its sizes can lose: something in it has a height this doesn't know, and it keeps its own.
        return if (px.isNaN() || abs(px - c.measuredHeight) > 4) super.exactOf(c) else px.toDouble()
    }
}

/**
 * Ends the controls of this row, [bottom] px high, with it: its exact edges can be a px further apart (or closer) than the controls measured,
 * and what's in them then centres in that.
 */
internal fun ViewGroup.endControlsAt(bottom: Int) {
    for (i in 0 until childCount) {
        val c = getChildAt(i)
        if (c.visibility == GONE || c.layoutParams.height <= 0 || abs(bottom - c.measuredHeight) != 1) continue
        c.offsetTopAndBottom(-c.top)
        c.endAt(bottom)
    }
}

/** card_mod's paddings over and under the card's content before [CardSurface] cut them, device px. */
internal fun CardSurface.uncutPaddingsPx(ctx: VitroCardContext): Pair<Float, Float> {
    val mod = activeCardMod
    fun uncut(css: Float?, px: Int) = if (css != null && ctx.px(css) == px) css * ctx.dp else px.toFloat()
    return uncut(mod.paddingInsets?.top ?: mod.paddingDp, paddingTop) to uncut(mod.paddingInsets?.bottom ?: mod.paddingDp, paddingBottom)
}

/**
 * Puts the letters of the card's two lines on their exact baselines, around the state item's [centre], as GeckoView does: cut to whole px
 * one by one, the lines' box and the letters in it stood up to 1 px too high. The baseline is the font's own whatever its letters (Hebrew
 * ones come from another), and [baselineAt] knows where a line that is too tall for its box draws it.
 */
internal fun alignMushroomLines(
    ctx: VitroCardContext, sizes: MushroomSizes, look: MushroomAppearance, card: View, centre: Float, primary: TextView, secondary: TextView,
) {
    if (centre.isNaN()) return
    val lines = listOf(primary to sizes.primary, secondary to sizes.secondary).filter { it.first.visibility != GONE }.map { (v, l) -> v to ctx.scaledSp(l.line) * ctx.dp }
    val all = lines.fold(0f) { sum, line -> sum + line.second }
    val icon = if (look.layout != "vertical" || look.iconType == "none") 0f else (sizes.iconSizeDp + sizes.spacingDp) * ctx.dp
    var top = centre - (icon + all) / 2 + icon
    val origin = ExactOrigin.ofY(card)
    for ((view, line) in lines) {
        // Split the leading in whole app units. Half a unit can put the baseline on the other side of a tie.
        val above = GeckoSnap.baselineInLine(view.paint, GeckoSnap.au(line, ctx.dp), ctx.dp, view.typeface)
        val base = top + above.toDouble() / GeckoSnap.perPx(ctx.dp)
        view.baselineAt(ExactOrigin.snap(origin, base) - GeckoSnap.topIn(view.parent as View, card))
        top += line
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
