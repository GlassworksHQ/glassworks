/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.HaGridLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import kotlin.math.roundToInt

/** Literal CSS `px` height for in-flow card_mod `height:` on a tile (#3444); rejects `auto`, `%`, `vh`, `calc(...)`. */
private val LITERAL_PX_HEIGHT = Regex("""^\s*(\d+(?:\.\d+)?)\s*px\s*$""", RegexOption.IGNORE_CASE)

/** Positive literal CSS `px` height from an in-flow card_mod `height:` declaration, or null. */
internal fun tileModHeightCss(mod: CardModStyle): Float? {
    if (mod.positionFixed) return null
    val raw = mod.fixedHeight ?: return null
    return LITERAL_PX_HEIGHT.matchEntire(raw)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { it > 0f }
}

/**
 * Applies in-flow card_mod `height:` on a tile ([TileCardView.measureCard], #3444): literal `Npx` measures the tile at
 * `round_half_up(N * dp)` EXACTLY; `auto` unbounds the tile so it sizes to its content instead of stretching to a grid
 * slot. All other declarations leave [heightMeasureSpec] unchanged.
 */
internal fun TileCardView.tileHeightSpec(heightMeasureSpec: Int): Int {
    if (!isTile) return heightMeasureSpec
    val mod = activeCardMod
    if (mod.positionFixed || mod.minHeight != null) return heightMeasureSpec
    if (mod.fixedHeight == "auto") return MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    val modCss = tileModHeightCss(mod) ?: return heightMeasureSpec
    return MeasureSpec.makeMeasureSpec(ExactOrigin.roundHalfUp(modCss * cardContext.dp.toDouble()), MeasureSpec.EXACTLY)
}

/**
 * HA's tile's exact content CSS height (info row plus any bottom features) and its laid-out device px sum, for a
 * content-sized tile (not in fixed rows, no inline features, entity found). Null when the info row or any feature
 * doesn't have a standard CSS height.
 */
private fun TileCardView.tileContentCssAndLaid(
    ctx: VitroCardContext,
    container: LinearLayout?,
    vertical: Boolean,
    fixedInfo: Boolean,
    title: View,
    state: View,
): Pair<Float, Int>? {
    if (!isTile || fixedInfo || container == null || container.childCount < 1 || inlineFeatures != null) return null
    if (missingWarning?.visibility == View.VISIBLE) return null
    val row = container.getChildAt(0)
    val dp = resources.displayMetrics.density
    val infoCss: Float = if (!vertical) {
        // Horizontal, only at its minimum: a taller row (larger text) has a height this doesn't know.
        if (row.measuredHeight != row.minimumHeight) return null
        56f
    } else {
        val icon = ((row as? ViewGroup)?.getChildAt(0)?.layoutParams as? ViewGroup.MarginLayoutParams) ?: return null
        var linesPx = 0
        if (title.visibility != View.GONE) linesPx += title.layoutParams.height
        if (state.visibility != View.GONE) linesPx += state.layoutParams.height
        val padPx = row.paddingTop + row.paddingBottom
        val iconPx = icon.height + icon.bottomMargin
        if (row.measuredHeight != padPx + iconPx + linesPx) return null
        10f + 36f + 10f + 10f + tileLinesExactPx(ctx, true, false, title, state) / dp
    }
    var laidPx = row.measuredHeight
    var featuresCss = 0f
    if (container.childCount > 1) {
        val featH = ctx.px(FEATURE_HEIGHT_CSS)
        val featGap = ctx.px(FEATURE_GAP_CSS)
        var shown = 0
        for (i in 1 until container.childCount) {
            val c = container.getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as? ViewGroup.MarginLayoutParams ?: return null
            if (c.measuredHeight != featH || lp.topMargin != 0 || lp.bottomMargin != featGap) return null
            laidPx += c.measuredHeight + lp.bottomMargin
            shown++
        }
        if (shown > 0) {
            featuresCss = shown * (FEATURE_HEIGHT_CSS + FEATURE_GAP_CSS)
        } else {
            if (container.paddingBottom != featGap) return null
            laidPx += container.paddingBottom
            featuresCss = FEATURE_GAP_CSS
        }
    }
    return (infoCss + featuresCss) to laidPx
}

/**
 * HA's tile's exact height, device px ([dev.glassworks.engine.vitro.ui.ExactHeight], #2475, #3444), for a tile at its
 * own height (in a stack, masonry column, `rows: auto`, or panel — with or without bottom features) or with an in-flow
 * literal card_mod `height: Npx`. NaN otherwise, and for a Mushroom card drawn as a tile.
 */
internal fun TileCardView.tileExactHeightPx(
    ctx: VitroCardContext,
    container: LinearLayout?,
    vertical: Boolean,
    fixedInfo: Boolean,
    title: View,
    state: View,
): Float {
    if (!isTile || missingWarning?.visibility == View.VISIBLE) return Float.NaN
    val mod = activeCardMod
    if (mod.positionFixed || mod.minHeight != null) return Float.NaN
    val dp = resources.displayMetrics.density
    tileModHeightCss(mod)?.let { return it * dp }
    if (mod.fixedHeight != null && mod.fixedHeight != "auto") return Float.NaN
    val (contentCss, laidPx) = tileContentCssAndLaid(ctx, container, vertical, fixedInfo, title, state) ?: return Float.NaN
    return measuredHeight - laidPx + contentCss * dp
}

/**
 * The card's exact CSS height in device px for [TrendGraphFeatureView] (#3298, #3444):
 * - in-flow literal card_mod `height: Npx`: `N * dp`;
 * - `height: auto`: content CSS height (`56 + k * 54` for horizontal, `102.8 + k * 54` for vertical, plus card_mod
 *   vertical padding), ignoring any sections slot height;
 * - sections fixed-row slot: [HaGridLayout.LayoutParams.fixedExact];
 * - content-sized tile (`rows: auto`, stack, masonry, unstretched panel): content CSS height plus card_mod padding.
 * NaN when card_mod pins (`fixed`/`absolute`), sets `min-height`, or sets a non-literal `height` (e.g. `calc(...)`).
 * `position: relative` / `sticky` offsets are ignored by the snap.
 */
internal fun TileCardView.tileExactCardHeightPx(): Double {
    if (!isTile || missingWarning?.visibility == View.VISIBLE) return Double.NaN
    val mod = activeCardMod
    if (mod.positionFixed || mod.minHeight != null) return Double.NaN
    val dp = cardContext.dp
    if (mod.fixedHeight != null && mod.fixedHeight != "auto") {
        return tileModHeightCss(mod)?.let { it * dp.toDouble() } ?: Double.NaN
    }
    if (mod.fixedHeight == null) {
        val slotExact = (layoutParams as? HaGridLayout.LayoutParams)?.fixedExact
        if (slotExact != null && !slotExact.isNaN()) return slotExact.toDouble()
    }
    val (contentCss, _) = tileContentCssAndLaid(cardContext, tileContainer, verticalInfo, fixedInfoTitle, titleView, stateView)
        ?: return Double.NaN
    val modTop = mod.paddingInsets?.top ?: mod.paddingDp
    val padTopCss = if (modTop != null && cardContext.px(modTop) == paddingTop) modTop else paddingTop / dp
    val modBot = mod.paddingInsets?.bottom ?: mod.paddingDp
    val padBotCss = if (modBot != null && cardContext.px(modBot) == paddingBottom) modBot else paddingBottom / dp
    return (padTopCss + padBotCss + contentCss) * dp.toDouble()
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
