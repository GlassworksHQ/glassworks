/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts

/** What a tile's feature draws from the tile's exact top, read as the tile lays out ([readTrendGraphOrigins]). */
internal interface ReadsTileOriginY {
    /** Reads where [card] now sits ([ExactOrigin.ofY]). Layout only, no allocation. */
    fun readOriginY(card: View)
}

/**
 * How many of [card]'s shown feature rows there are from this feature's own down to the card's bottom, its own counted.
 * 0 for a feature beside the info (`features_position: inline`), which is centred in the info row, whose exact height
 * isn't known here, and for a view that isn't in [card].
 */
internal fun View.featureRowsToBottom(card: View): Int {
    var row: View = this
    var column: View = this
    while (true) {
        val up = column.parent as? View ?: return 0
        if (up === card) break
        row = column
        column = up
    }
    val col = column as? ViewGroup ?: return 0
    val at = col.indexOfChild(row)
    // The column's first row is the info row: an inline feature.
    if (at <= 0) return 0
    var rows = 1
    for (i in at + 1 until col.childCount) if (col.getChildAt(i).visibility != View.GONE) rows++
    return rows
}

/**
 * The exact height, device px, of the sections slot [card] fills ([HaGridLayout.LayoutParams.fixedExact]), which its
 * features sit at the bottom of. NaN for a card of its own height (`rows: auto`, a stack), or one card_mod pins or sizes
 * itself: `height` (`auto` too, its content's height, not the slot's), `min-height`, `max-height`.
 */
internal fun exactFeatureSlot(card: View): Double {
    val height = (card.layoutParams as? HaGridLayout.LayoutParams)?.fixedExact ?: return Double.NaN
    val mod = (card as? CardSurface)?.activeCardMod
    return if (mod != null && (mod.positionFixed || mod.fixedHeight != null || mod.minHeight != null || mod.maxHeight != null)) Double.NaN else height.toDouble()
}

/**
 * The card's bottom CSS padding in device px, keeping its exact fractional CSS value when `card_mod` sets one
 * (e.g. `padding-bottom: 5px` = 7.5 device px at 1.5x, where [CardSurface.cssPaddingBottomPx] truncates to 7).
 */
internal fun exactPaddingBottomPx(card: View, ctx: VitroCardContext): Double {
    val surface = card as? CardSurface ?: return 0.0
    val pad = surface.cssPaddingBottomPx
    val modPad = surface.activeCardMod.paddingInsets?.bottom ?: surface.activeCardMod.paddingDp
    return if (modPad != null && ctx.px(modPad) == pad) modPad * ctx.dp.toDouble() else pad.toDouble()
}

/**
 * The − or + of `ha-control-number-buttons` (a `numeric-input` or `target-temperature` feature): its icon centred as
 * [CssCenterBox] has it, and moved the whole px GeckoView moves it by under a card at a fraction of a px (#3457).
 *
 * The 16 px svg is inline in a `<button>`, on a line of the button's own font, so it isn't at the row's middle but
 * [stepIconInsetAu] under its top: 20.85 px at 1.5x, 120.35 under a 2-row tile's top, where GeckoView's own boxes have
 * it. GeckoView rounds that from the tile's exact top, so from a fraction of 0.15 it draws the icon a px lower. The other
 * features' 20 px icons are flex items in the middle of their 42 px, at whole px, which no fraction moves. A whole top
 * draws the icon where the box lays it out, and so does a tile whose exact height isn't known ([exactFeatureSlot]). A
 * thermostat's or humidifier's rows start at a whole px, where the icon is a px lower ([placeStepIcon]).
 */
internal class StepIconBox(private val ctx: VitroCardContext) : CssCenterBox(ctx.context), ReadsTileOriginY {
    override fun readOriginY(card: View) {
        val icon = getChildAt(0) ?: return
        if (card is ThermostatCardView) return (icon as MdiIconView).placeStepIcon(ctx, card, this)
        val shift = shift(card).toFloat()
        if (icon.translationY != shift) icon.translationY = shift
    }

    private fun shift(card: View): Int {
        val f = ExactOrigin.ofY(card)
        // Only HA's own tile: a Mushroom template card's features haven't been read in GeckoView.
        if (f == 0f || card !is TileCardView || !card.isTile) return 0
        val rows = featureRowsToBottom(card)
        val slot = exactFeatureSlot(card)
        if (rows == 0 || slot.isNaN()) return 0
        // ha-tile-container ends [TileCardView.containerMarginPx] past the card (its exact -1 px CSS margin over the
        // Gecko-snapped border), and each feature is 42 px over a 12 px gap, the last over the 12 px padding.
        val top = slot - card.containerMarginPx - exactPaddingBottomPx(card, ctx) - rows * (FEATURE_HEIGHT_CSS + FEATURE_GAP_CSS) * ctx.dp.toDouble()
        val exact = top + stepIconInsetAu(ctx).toDouble() / GeckoSnap.perPx(ctx.dp)
        return ExactOrigin.snap(f, exact) - ExactOrigin.snap(0f, exact)
    }
}

private var stepInsetDp = 0f
private var stepInsetAu = 0

/**
 * How far the step button's svg sits under its row's top, app units: the svg is `vertical-align: middle` on a line of the
 * browser's button font (400, 13.333 px Roboto, `line-height: normal`, whatever the theme), and the button centres that
 * line in the feature's 42 px. 834 app units at 1.5x (20.85 px). Worked out once per density.
 */
internal fun stepIconInsetAu(ctx: VitroCardContext): Int {
    if (ctx.dp == stepInsetDp) return stepInsetAu
    val sizeCss = 40f / 3f
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = VitroFonts.typeface(ctx.context, 400, sizeCss, fontFamily = VitroFonts.HA_DEFAULT)
        textSize = sizeCss * ctx.dp
    }
    val fm = paint.fontMetrics
    val line = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, paint.textSize)[0]
    stepInsetAu = SpecialRows.iconInsetAu(paint, ctx.dp, FEATURE_HEIGHT_CSS, GeckoSnap.au(line, ctx.dp), iconCss = 16f)
    stepInsetDp = ctx.dp
    return stepInsetAu
}

/**
 * An `area-controls` button's icon (`ha-control-button` around a ha-domain-icon or ha-state-icon). The 20 px svg isn't the
 * flex item: its ha-icon is, a block whose one line holds it beside the strut of the card's 14 px font, so it sits
 * 17.95 px into the 42 CSS px button at 1.5x, not at its middle, 16.5. GeckoView rounds that from the card's exact top:
 * 117.45, 309.45 and 213.45 in the compact, picture and vertical cards of run 50898182920. Beside the info the button is
 * 36 CSS px and the icon 13.45 into it.
 */
internal class LineIconBox(private val ctx: VitroCardContext) : FrameLayout(ctx.context), ReadsTileOriginY {
    override fun readOriginY(card: View) {
        val icon = getChildAt(0) ?: return
        val surface = card as? CardSurface ?: return
        val top = GeckoSnap.topIn(this, card)
        // ha-tile-container starts a fraction of a px from where the views do, its -1 px margin past the snapped border.
        val over = surface.drawnBorderBottomPx - ctx.theme.cardBorderWidthDp * ctx.dp
        val exact = top + (over - kotlin.math.floor(over + 0.5f)).toDouble() + inset(height).toDouble() / GeckoSnap.perPx(ctx.dp)
        val at = ExactOrigin.snap(ExactOrigin.ofY(card), exact) - top
        if (icon.top != at) icon.offsetTopAndBottom(at - icon.top)
    }

    private var insetHeight = -1
    private var insetAu = 0

    private fun inset(height: Int): Int {
        if (height == insetHeight) return insetAu
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = VitroFonts.typeface(ctx.context, 500, 14f, fontFamily = VitroFonts.familyFor(ctx.theme))
            textSize = 14f * ctx.dp
        }
        insetAu = SpecialRows.iconInsetAu(paint, ctx.dp, height / ctx.dp, iconCss = 20f)
        insetHeight = height
        return insetAu
    }
}
