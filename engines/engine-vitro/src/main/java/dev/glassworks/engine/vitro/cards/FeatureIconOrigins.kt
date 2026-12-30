/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Paint
import android.view.View
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts

/** A feature's icon, CSS px. */
private const val ICON_CSS = 20f

/** How far this view is laid out under [card]'s top, device px. */
private fun View.laidTopIn(card: View): Int {
    var top = 0
    var v: View = this
    while (v !== card) {
        top += v.top
        v = v.parent as? View ?: return top
    }
    return top
}

/**
 * The exact top of the feature row this view fills, device px under [card]'s, or NaN on a card not measured in Gecko (a
 * Mushroom template card). A tile's container reaches [TileCardView.containerMarginPx] past the card, so its rows below the
 * info start that far off a whole px, half a px at 1.5x, in a slot, in a stack or at `rows: auto`; they're laid out at the
 * nearest. Its inline row and the thermostat's and humidifier's rows ([CardFeaturesBox]) start where they're laid out. An
 * area card's container starts [AreaCardView.containerOverPx] into the card, beside its name as under it.
 */
private fun View.exactRowTop(card: View): Double {
    val laid = laidTopIn(card).toDouble()
    return when {
        card is ThermostatCardView -> laid
        card is AreaCardView -> laid + ExactOrigin.fraction(card.containerOverPx.toDouble())
        card !is TileCardView || !card.isTile -> Double.NaN
        featureHeightToBottomCss(card) == 0f -> laid
        else -> laid + ExactOrigin.fraction(-card.containerMarginPx.toDouble())
    }
}

/**
 * Draws this icon where Gecko draws HA's (#3459): [insetPx] under the top of its [row], rounded once from [card]'s exact
 * top ([ExactOrigin.ofY]), a half down the page. The layout alone rounds the row and the inset apart: a px high in a
 * thermostat's row, which starts at a whole px where its icons are at a half. Layout only, no allocation.
 */
private fun MdiIconView.placeInRow(card: View, row: View, insetPx: Double) {
    val top = row.exactRowTop(card)
    val shift = if (top.isNaN()) 0f else (ExactOrigin.snap(ExactOrigin.ofY(card), top + insetPx) - laidTopIn(card)).toFloat()
    if (translationY != shift) translationY = shift
}

/**
 * How far a feature's icons sit into its row, device px, for the row's height. A plain `ha-svg-icon` is a flex item, in the
 * row's middle. The svg of an `ha-icon` (an attribute mode's icon) is inline on a line of the feature's 14 px font, under
 * the line's middle ([SpecialRows.iconInsetAu]): 17.95 px into 42 CSS px at 1.5x, where the middle is 16.5.
 *
 * That line is in [family]. Null is the card's font, the theme's or its own (`ha-card { font-family }`): an attribute mode's
 * options inherit it (ha-control-select.ts sets a style and a weight, no family). `ha-control-button` sets the theme's body
 * font itself (ha-control-button.ts:62, `font-family: var(--ha-font-family-body)`), whatever the card's is ([LineIconBox]).
 */
internal class FeatureIconInsets(private val ctx: VitroCardContext, private val family: String? = null) {
    private var rowPx = -1
    private var plain = 0.0
    private var inline = 0.0
    private val paint by lazy {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = VitroFonts.typeface(ctx.context, ctx.pageWeight(PageWeight.MEDIUM), 14f, fontFamily = family)
            textSize = ctx.pageCssPx(PageSize.M) * ctx.dp
        }
    }

    private fun read(row: View) {
        if (row.height == rowPx) return
        rowPx = row.height
        // The row's CSS height: 42, or 36 beside a tile's info.
        val css = Math.round(row.height / ctx.dp).toFloat()
        plain = (css - ICON_CSS) / 2.0 * ctx.dp
        inline = SpecialRows.iconInsetAu(paint, ctx.dp, css, iconCss = ICON_CSS).toDouble() / GeckoSnap.perPx(ctx.dp)
    }

    fun place(icon: MdiIconView, card: View, row: View, haIcon: Boolean = false) {
        read(row)
        icon.placeInRow(card, row, if (haIcon) inline else plain)
    }
}

/** The − or +'s icon on a thermostat's or humidifier's card, [stepIconInsetAu] into its row as on a tile. */
internal fun MdiIconView.placeStepIcon(ctx: VitroCardContext, card: ThermostatCardView, row: View) =
    placeInRow(card, row, stepIconInsetAu(ctx).toDouble() / GeckoSnap.perPx(ctx.dp))
