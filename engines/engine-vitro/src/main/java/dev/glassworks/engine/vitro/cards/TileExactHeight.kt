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
import kotlin.math.abs
import kotlin.math.roundToInt

/** Literal CSS `px` length for card_mod `height:` / `min-height:` on a tile (#3444). */
private val LITERAL_PX_HEIGHT = Regex("""^\s*(\d+(?:\.\d+)?)\s*px\s*$""", RegexOption.IGNORE_CASE)

/** Percentage `height:` (acts as `auto` under an auto-height parent per CSS 2.1 §10.5). */
private val PERCENT_HEIGHT = Regex("""^\s*(\d+(?:\.\d+)?)\s*%\s*$""")

private fun tileModPx(raw: String?): Float? =
    raw?.let { LITERAL_PX_HEIGHT.matchEntire(it)?.groupValues?.get(1)?.toFloatOrNull()?.takeIf { v -> v > 0f } }

/** Positive literal CSS `px` height from an in-flow card_mod `height:` declaration (none when `max-height` caps it or is non-literal). */
internal fun tileModHeightCss(mod: CardModStyle): Float? {
    if (mod.positionFixed) return null
    val px = tileModPx(mod.fixedHeight) ?: return null
    return if (maxHeightCaps(mod, px.toDouble())) null else px
}

/** Layout-affecting card_mod sizing fields tracked by [TileCardView.onCardModApplied] (#3481). */
internal data class TileModSizing(
    val fixedHeight: String? = null,
    val minHeight: String? = null,
    val maxHeight: String? = null,
    val positionFixed: Boolean = false,
)

internal fun CardModStyle.tileSizing() = TileModSizing(fixedHeight, minHeight, maxHeight, positionFixed)

/** True when card_mod `min-height` is non-literal or exceeds [cardCss] (CSS px), so it can grow the card. */
internal fun minHeightExceeds(mod: CardModStyle, cardCss: Double): Boolean {
    val raw = mod.minHeight ?: return false
    val px = tileModPx(raw) ?: return true
    return px.toDouble() > cardCss
}

/** True when card_mod `max-height` is non-literal or below [cardCss] (CSS px), so it can shrink the card. */
internal fun maxHeightCaps(mod: CardModStyle, cardCss: Double): Boolean {
    val raw = mod.maxHeight ?: return false
    val px = tileModPx(raw) ?: return true
    return px.toDouble() < cardCss
}

/**
 * Applies in-flow card_mod `height:` on a tile ([TileCardView.measureCard], #3444): literal `Npx` measures the tile at
 * `round_half_up(N * dp)` EXACTLY; `auto` unbounds the tile so it sizes to its content instead of stretching to a grid
 * slot. Leaves [heightMeasureSpec] unchanged when `max-height` caps the height (or is non-literal) or `min-height` can
 * exceed the height.
 */
internal fun TileCardView.tileHeightSpec(heightMeasureSpec: Int): Int {
    if (!isTile) {
        return if (mushroomCardFillsContainer) heightMeasureSpec else MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    }
    val mod = activeCardMod
    if (mod.positionFixed) return heightMeasureSpec
    if (mod.fixedHeight == "auto") {
        if (mod.minHeight != null || mod.maxHeight != null) return heightMeasureSpec
        return MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
    }
    val modCss = tileModHeightCss(mod) ?: return heightMeasureSpec
    if (minHeightExceeds(mod, modCss.toDouble())) return heightMeasureSpec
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
    if (!isTile || fixedInfo || container == null || container.childCount < 1) return null
    if (missingWarning?.visibility == View.VISIBLE) return null
    val row = container.getChildAt(0)
    val dp = resources.displayMetrics.density
    var linesPx = 0
    if (title.visibility != View.GONE) linesPx += title.layoutParams.height
    if (state.visibility != View.GONE) linesPx += state.layoutParams.height
    val infoCss: Float = if (!vertical) {
        // Taller text can set the row height here too. Keep its fraction for the cards below (#4721).
        when (row.measuredHeight) {
            linesPx -> maxOf(56f, visibleTileLinesPx(ctx, title, state) / dp)
            row.minimumHeight -> 56f
            else -> return null
        }
    } else {
        val icon = ((row as? ViewGroup)?.getChildAt(0)?.layoutParams as? ViewGroup.MarginLayoutParams) ?: return null
        val padPx = row.paddingTop + row.paddingBottom
        val iconPx = icon.height + icon.bottomMargin
        if (row.measuredHeight != padPx + iconPx + linesPx) return null
        10f + 36f + 10f + 10f + visibleTileLinesPx(ctx, title, state) / dp
    }
    val (featuresCss, featuresPx) = featuresCssAndLaid(ctx, container) ?: return null
    return (infoCss + featuresCss) to row.measuredHeight + featuresPx
}

/** The features under the info in [container], CSS px, and as laid out in whole px. Null when one isn't 42 px over a 12 px gap. */
internal fun featuresCssAndLaid(ctx: VitroCardContext, container: LinearLayout): Pair<Float, Int>? {
    var laidPx = 0
    var featuresCss = 0f
    if (container.childCount > 1) {
        val featH = ctx.px(FEATURE_HEIGHT_CSS)
        val featGap = ctx.px(FEATURE_GAP_CSS)
        // One that draws nothing leaves its gap, over the next one or at the end ([FeatureColumn.syncRows]).
        var gaps = 0
        for (i in 1 until container.childCount) {
            val c = container.getChildAt(i)
            val lp = c.layoutParams as? ViewGroup.MarginLayoutParams ?: return null
            featuresCss += FEATURE_GAP_CSS
            if (c.visibility == View.GONE) {
                gaps += featGap
                continue
            }
            if (c.measuredHeight != featH || lp.topMargin != gaps || lp.bottomMargin != featGap) return null
            laidPx += lp.topMargin + c.measuredHeight + lp.bottomMargin
            featuresCss += FEATURE_HEIGHT_CSS
            gaps = 0
        }
        if (container.paddingBottom != gaps) return null
        laidPx += gaps
    }
    return featuresCss to laidPx
}

/** Whether a card_mod `height:` leaves the card its content's: none, `auto`, or a percentage under a parent of auto height. */
internal fun autoHeight(height: String?): Boolean = height == null || height == "auto" || PERCENT_HEIGHT.matches(height)

internal fun TileCardView.verticalPaddingCss(mod: CardModStyle, dp: Float): Float {
    val modTop = mod.paddingInsets?.top ?: mod.paddingDp
    val padTopCss = if (modTop != null && cardContext.px(modTop) == paddingTop) modTop else paddingTop / dp
    val modBot = mod.paddingInsets?.bottom ?: mod.paddingDp
    val padBotCss = if (modBot != null && cardContext.px(modBot) == paddingBottom) modBot else paddingBottom / dp
    return padTopCss + padBotCss
}

/**
 * HA's tile's exact height, device px ([dev.glassworks.engine.vitro.ui.ExactHeight], #2475, #3444), for a tile at its
 * own height (in a stack, masonry column, `rows: auto`, or panel — with or without bottom features) or with an in-flow
 * literal card_mod `height: Npx`. Percentage heights act as `auto` under an auto-height parent; `min-height` skips only
 * when non-literal or exceeding the card's CSS height; `max-height` skips only when non-literal or below it. NaN
 * otherwise. A Mushroom card's: [mushroomExactHeightPx].
 */
internal fun TileCardView.tileExactHeightPx(
    ctx: VitroCardContext,
    container: LinearLayout?,
    vertical: Boolean,
    fixedInfo: Boolean,
    title: View,
    state: View,
): Float {
    if (missingWarning?.visibility == View.VISIBLE) return Float.NaN
    if (!isTile) return mushroomExactHeightPx()
    val mod = activeCardMod
    if (mod.positionFixed) return Float.NaN
    val dp = resources.displayMetrics.density
    tileModHeightCss(mod)?.let { h -> return if (minHeightExceeds(mod, h.toDouble())) Float.NaN else h * dp }
    if (!autoHeight(mod.fixedHeight)) return Float.NaN
    val (contentCss, _) = tileContentCssAndLaid(ctx, container, vertical, fixedInfo, title, state) ?: return Float.NaN
    val padCss = verticalPaddingCss(mod, dp)
    val cardCss = (padCss + contentCss).toDouble()
    if (minHeightExceeds(mod, cardCss) || maxHeightCaps(mod, cardCss)) return Float.NaN
    // CSS height: snapped top + bottom borders less ha-tile-container's `-1 * var(--ha-card-border-width, 1px)`
    // margins on both ends, plus vertical padding and content (153.2 at 1.5x, 178.4 at 1.75x, 230.8 at 2.25x,
    // 268.6 at 2.625x; 54 * dp when borderless inside vertical-stack-in-card).
    val borderNet = containerMarginPx + (laidBorderBottomPx - cardTheme.cardBorderWidthDp * dp)
    return borderNet + (padCss + contentCss) * dp
}

/**
 * The card's exact CSS height in device px for [TrendGraphFeatureView] (#3298, #3444):
 * - in-flow literal card_mod `height: Npx`: `N * dp`;
 * - `height: auto` (or percentage height under an auto-height parent): content CSS height plus card_mod padding;
 * - sections fixed-row slot (or `height: 100%` inside one): [HaGridLayout.LayoutParams.fixedExact];
 * - content-sized tile (`rows: auto`, stack, masonry, unstretched panel): content CSS height plus card_mod padding.
 * NaN when card_mod pins (`fixed`/`absolute`), sets a `max-height` below the card's CSS height (or non-literal), sets
 * a `min-height` that exceeds the card's CSS height (or is non-literal), or sets a non-literal `height` (e.g. `calc(...)`).
 */
internal fun TileCardView.tileExactCardHeightPx(): Double {
    if (!isTile || missingWarning?.visibility == View.VISIBLE) return Double.NaN
    val mod = activeCardMod
    if (mod.positionFixed) return Double.NaN
    val dp = cardContext.dp
    val slotExact = (layoutParams as? HaGridLayout.LayoutParams)?.fixedExact?.takeUnless { it.isNaN() }?.toDouble()
    val fixed = mod.fixedHeight
    fun contentHeightPx(): Double {
        val (contentCss, _) = tileContentCssAndLaid(cardContext, tileContainer, verticalInfo, fixedInfoTitle, titleView, stateView)
            ?: return Double.NaN
        return (verticalPaddingCss(mod, dp) + contentCss) * dp.toDouble()
    }
    val cardHeightPx: Double = when {
        tileModHeightCss(mod) != null -> tileModHeightCss(mod)!! * dp.toDouble()
        fixed == "auto" -> contentHeightPx()
        fixed != null && PERCENT_HEIGHT.matches(fixed) -> when {
            slotExact == null -> contentHeightPx()
            PERCENT_HEIGHT.matchEntire(fixed)?.groupValues?.get(1)?.toFloatOrNull() == 100f -> slotExact
            else -> Double.NaN
        }
        fixed != null -> Double.NaN
        slotExact != null -> slotExact
        else -> contentHeightPx()
    }
    if (cardHeightPx.isNaN() || minHeightExceeds(mod, cardHeightPx / dp) || maxHeightCaps(mod, cardHeightPx / dp)) return Double.NaN
    return cardHeightPx
}

/**
 * ha-tile-info's two line boxes, exact device px: the primary's font (`--ha-font-size-m`, 14 px) on
 * `--ha-line-height-normal` (1.6), and the secondary's (`--ha-font-size-s`, 12 px) on `--ha-line-height-condensed`
 * (1.2), both in the theme's font scale: 22.4 and 14.4 CSS px by default, or as [style] has them. Both ha-tile-info
 * and Mushroom's mushroom-state-info set their own sizes, so card-mod's `ha-card { font-size }` never scales them
 * (#3310).
 */
internal fun tileLinePx(ctx: VitroCardContext, style: TileInfoStyle): Pair<Float, Float> =
    ctx.scaledSp(style.primary.line) * ctx.dp to ctx.scaledSp(style.secondary.line) * ctx.dp

/** A theme can change the line boxes through either font size or line height. */
internal fun TileCardView.hasCustomLines(): Boolean =
    abs(cardContext.scaledSp(infoStyle.primary.line) - 22.4f) >= 0.001f ||
        abs(cardContext.scaledSp(infoStyle.secondary.line) - 14.4f) >= 0.001f

/**
 * The secondary line's box, whole px. Under a primary, when the lines set the tile's height, it ends where they do
 * together: 33.6 and 21.6 px at 1.5x are 55.2, 55 and not 34 + 22. The tile over them is 153.2 px in a stack, where 154
 * put both lines a px low (#3502). In a fixed info height each line is centred in a box of its own.
 */
internal fun TileCardView.tileSecondaryBoxPx(underPrimary: Boolean): Int {
    val (first, second) = tileLinePx(cardContext, infoStyle)
    val together = underPrimary && isTile && (verticalInfo || hasCustomLines())
    return if (together) (first + second).roundToInt() - first.roundToInt() else second.roundToInt()
}

/** A tile's state line as tall as its name leaves it ([tileSecondaryBoxPx]): an empty name takes no line. */
internal fun TileCardView.fitStateLine() {
    if (!isTile || fixedInfoTitle) return
    val lp = stateView.layoutParams ?: return
    val px = tileSecondaryBoxPx(underPrimary = titleView.visibility != View.GONE)
    if (lp.height == px) return
    lp.height = px
    stateView.layoutParams = lp
}

/** The primary's line box, whole px as the view lays it out: with a fixed info height, at least its 32 px. */
internal fun tilePrimaryBoxPx(ctx: VitroCardContext, primary: Float, fixedInfo: Boolean): Int =
    if (fixedInfo) maxOf(primary.roundToInt(), ctx.px(32f)) else primary.roundToInt()

private fun TileCardView.visibleTileLinesPx(ctx: VitroCardContext, title: View, state: View): Float {
    val (primary, secondary) = tileLinePx(ctx, infoStyle)
    return (if (title.visibility == View.GONE) 0f else primary) + (if (state.visibility == View.GONE) 0f else secondary)
}

/**
 * A tile's lines under its icon's shape, exact device px, for where the shape sits ([ExactOrigin.alignTileY]):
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
    if (!fixedInfo) return visibleTileLinesPx(ctx, title, state)
    val (primary, secondary) = tileLinePx(ctx, infoStyle)
    val dp = ctx.dp
    val box = if (title.visibility == View.VISIBLE) maxOf(32f * dp, primary) else 32f * dp
    return maxOf(48f * dp, box + 2f * dp + if (state.visibility == View.VISIBLE) secondary else 0f)
}

/**
 * Snaps a tile's icon glyph and name/state baselines from the card's exact-top fraction ([ExactOrigin.alignTileY],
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
    ExactOrigin.alignTileY(
        this, iconFrame, iconBadge, title, state, ctx, shift,
        vertical = vertical, fixedInfo = fixedInfo,
        lines = tileLinePx(ctx, infoStyle), linesExactPx = tileLinesExactPx(ctx, vertical, fixedInfo, title, state),
    )
}

/**
 * CSS `max-content` width for sidebar flex sizing (`hui-sidebar-view` `#main` / `#sidebar`, `flex-basis: auto`, #4360).
 * A horizontal tile or Mushroom card puts its info column in a `LinearLayout` with `width = 0, weight = 1f`, which
 * Android measures at 0 under `AT_MOST`, losing the label text's width; this measures the info row's unwrapped width
 * plus the card's borders and padding directly.
 */
internal fun TileCardView.tilePreferredWidthPx(minWidthPx: Int): Int {
    fun ViewGroup.MarginLayoutParams.horizontalMargins(): Int =
        if (isMarginRelative) marginStart + marginEnd else leftMargin + rightMargin

    // Measure unwrapped text directly without calling TextView.measure(UNSPECIFIED), so GeckoCutText's cut state and
    // memoization are not disturbed during SidebarColumnsLayout's AT_MOST sizing pass (#4360).
    fun unwrappedWidth(view: View): Int {
        val tv = view as? android.widget.TextView ?: return 0
        val raw = tv.text
        if (raw.isNullOrEmpty()) return tv.compoundPaddingLeft + tv.compoundPaddingRight
        val method = tv.transformationMethod
        val inner = if (dev.glassworks.engine.vitro.ui.GeckoCutTransforms.isCut(method)) {
            dev.glassworks.engine.vitro.ui.GeckoCutTransforms.cutInner(method)
        } else {
            method
        }
        val whole = inner?.getTransformation(raw, tv) ?: raw
        return kotlin.math.ceil(android.text.Layout.getDesiredWidth(whole, tv.paint).toDouble()).toInt() +
            tv.compoundPaddingLeft + tv.compoundPaddingRight
    }

    val row: LinearLayout
    val iconView: View?
    val labelsView: View
    val primary: View
    val secondary: View
    val outer: View
    val m = mushroom
    if (m != null) {
        row = m.row
        iconView = row.getChildAt(0)
        labelsView = row.getChildAt(1)
        primary = m.primary
        secondary = m.secondary
        outer = if (row.parent === this) row else row.parent as View
    } else {
        labelsView = titleView.parent as? View ?: return minWidthPx
        row = labelsView.parent as? LinearLayout ?: return minWidthPx
        iconView = iconFrame
        primary = titleView
        secondary = stateView
        outer = (tileContainer ?: mushroomColumn) ?: return minWidthPx
    }
    val linesW = listOf(primary, secondary).filter { it.visibility != View.GONE }.maxOfOrNull(::unwrappedWidth) ?: 0
    val iconW = iconView?.takeIf { it.visibility != View.GONE }?.let { v ->
        val lp = v.layoutParams as ViewGroup.MarginLayoutParams
        lp.width.coerceAtLeast(0) + lp.horizontalMargins()
    } ?: 0
    val labelsMargins = (labelsView.layoutParams as? ViewGroup.MarginLayoutParams)?.horizontalMargins() ?: 0
    val inlineW = if (inlineFeatures?.visibility == View.VISIBLE) surfaceContext.px(12f) else 0
    val innerW = if (row.orientation == LinearLayout.VERTICAL) {
        maxOf(iconW, linesW)
    } else {
        iconW + labelsMargins + linesW + inlineW
    }
    val rowW = row.paddingStart + row.paddingEnd + innerW
    val outerMargins = (outer.layoutParams as? ViewGroup.MarginLayoutParams)?.horizontalMargins() ?: 0
    return maxOf(minWidthPx, paddingLeft + paddingRight + outerMargins + rowW)
}
