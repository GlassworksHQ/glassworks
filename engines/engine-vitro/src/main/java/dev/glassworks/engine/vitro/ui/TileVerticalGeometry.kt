/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeResolver

/**
 * HA `ha-tile-container` `.content` `min-height: var(--row-height, 56px)` (`ha-tile-container.ts:139`), in CSS px.
 * Inside a `hui-grid-section` (`inGridSection`), `--row-height` comes from `var(--ha-section-grid-row-height, 56px)`
 * (`hui-grid-section.ts:229`); standalone Bubble pop-up grids (`pop-up/cards/styles.css:11`), view headers/footers,
 * and card-mod supply it via `cardVars["row-height"]`. Outside those, only an explicit theme `--row-height` applies.
 */
internal fun VitroCardContext.tileRowHeightCss(): Float {
    val raw = cardVars["row-height"]
        ?: if (scope.inGridSection) theme.vars["ha-section-grid-row-height"] else theme.vars["row-height"]
    if (raw == null) return 56f
    val resolved = if (CssVarCalls.contains(raw)) ThemeResolver.resolveValue(raw, styleVars(), 0).trim() else raw.trim()
    return ThemeResolver.parseDimensionDp(resolved, 56f)
}

/** One text line inside `ha-tile-info` (or `mushroom-state-info`), exact device px. */
internal data class TileLineSpec(
    /** Line box height in device px (`0.0` when `GONE`). */
    val linePx: Double,
    /** Distance from line top to baseline (`CssLineBoxSpan.geckoAbove`), device px. */
    val abovePx: Double,
    /** Whether the line is visible (`View.VISIBLE`). */
    val visible: Boolean,
)

/** Container box metrics for a tile's `.content` row, exact device px. */
internal data class TileRowMetrics(
    /** Icon shape height (`36 * dp` for HA tile, `iconSizeDp * dp` for Mushroom). */
    val shapeSizePx: Double,
    /** Padding between `ha-tile-icon` box (`48 * dp`) and inner shape (`36 * dp`): `6 * dp`. */
    val iconBoxInsetPx: Double,
    /** Vertical gap between shape and `.info` (`2 * dp` with `fixedInfo`, else `10 * dp`). */
    val gapPx: Double,
    /** Top padding inside `.content` (`10 * dp` vertical, `0.0` horizontal). */
    val padTopPx: Double,
    /** Bottom padding inside `.content` (`10 * dp` vertical, `0.0` horizontal). */
    val padBottomPx: Double,
    /** `.content` CSS `min-height` (`var(--row-height, 56px)` * `dp`). */
    val minRowHeightPx: Double,
) {
    companion object {
        fun ha(dp: Float, vertical: Boolean, fixedInfo: Boolean, minRowHeightDp: Float = 56f): TileRowMetrics = TileRowMetrics(
            shapeSizePx = 36.0 * dp,
            iconBoxInsetPx = 6.0 * dp,
            gapPx = (if (fixedInfo) 2.0 else 10.0) * dp,
            padTopPx = if (vertical) 10.0 * dp else 0.0,
            padBottomPx = if (vertical) 10.0 * dp else 0.0,
            minRowHeightPx = minRowHeightDp * dp.toDouble(),
        )
    }
}

/**
 * Pure vertical layout inputs for one tile info row, all in Android device px (`dp`) relative to the card's top.
 *
 * Non-exact densities (e.g. 520 dpi: Android `3.25` vs Gecko `60/18 = 3.3333`) keep box positions in Android's
 * device px so icons, labels, and badges stay centered inside Vitro's card border; Gecko's `per` enters only via
 * sub-pixel font and strut metrics ([svgInsetPx], [TileLineSpec.abovePx]).
 */
internal data class TileVerticalInput(
    /** Card's exact-top fraction from [ExactOrigin.ofY], in `[-0.5, 0.5)`. */
    val cardFractionY: Float,
    /** Exact `.content` top relative to card top (snapped border + `card_mod` top padding - border CSS var). */
    val contentTopPx: Double,
    /** Exact allocated `.content` height (from grid slot/cell or `card_mod` height), or `NaN` when content-sized. */
    val allocatedRowHeightPx: Double,
    val vertical: Boolean,
    /** HA 2026.8+ `.vertical.fixed-info-height` (32 px primary min, 2 px gap, 48 px info min). */
    val fixedInfo: Boolean,
    val primary: TileLineSpec,
    val secondary: TileLineSpec,
    /** `ExactOrigin.tileSvgInsetAu(...) / GeckoSnap.perPx(dp)`, device px. */
    val svgInsetPx: Double,
    val dp: Float,
    val metrics: TileRowMetrics = TileRowMetrics.ha(dp, vertical, fixedInfo),
    /** Mushroom templates retain their minimum content height even inside a smaller padded slot. */
    val keepNaturalHeight: Boolean = false,
)

/** Card-relative vertical positions and snapped `.info` clip bounds computed by [tileVerticalGeometry]. */
internal data class TileVerticalLayout(
    /** Exact top of the `48 * dp` `ha-tile-icon` box (badge top sits `3 * dp` below this). */
    val iconBoxTopPx: Double,
    /** Exact top of the `36 * dp` icon shape. */
    val shapeTopPx: Double,
    /** Snapped 24 px SVG glyph top, device px from card top. */
    val svgTop: Int,
    /** Snapped primary text baseline, device px from card top. */
    val primaryBaseline: Int,
    /** Snapped secondary text baseline, device px from card top. */
    val secondaryBaseline: Int,
    /** Snapped `.info` clip top, device px from card top. */
    val infoClipTop: Int,
    /** Unsnapped top for laying out wrapped lines before the card is drawn. */
    val infoTopPx: Double,
    /** Snapped `.info` clip bottom, device px from card top. */
    val infoClipBottom: Int,
)

/**
 * Single pure vertical geometry function for a HA (or Mushroom) tile info row. Computes all exact box edges
 * in one coordinate system (Android device px relative to the card top) and snaps each output once with
 * [ExactOrigin.snap] (round half up from [TileVerticalInput.cardFractionY]).
 */
internal fun tileVerticalGeometry(input: TileVerticalInput): TileVerticalLayout {
    val m = input.metrics
    val dp = input.dp.toDouble()
    val f = input.cardFractionY
    val primaryLine = input.primary.linePx
    val secondaryLine = input.secondary.linePx
    val linesSum = primaryLine + secondaryLine

    val shapeTop: Double
    val infoTop: Double
    val infoHeight: Double
    val primaryTop: Double
    val secondaryTop: Double

    if (!input.vertical) {
        val naturalRow = maxOf(m.minRowHeightPx, m.padTopPx + maxOf(m.shapeSizePx, linesSum) + m.padBottomPx)
        val rowHeight = if (input.allocatedRowHeightPx.isNaN()) naturalRow else maxOf(input.allocatedRowHeightPx, naturalRow)
        shapeTop = input.contentTopPx + (rowHeight - m.shapeSizePx) / 2.0
        infoHeight = linesSum
        infoTop = input.contentTopPx + (rowHeight - infoHeight) / 2.0
        primaryTop = infoTop
        secondaryTop = infoTop + primaryLine
    } else {
        val primaryBox: Double
        val innerInfo: Double
        if (input.fixedInfo) {
            primaryBox = if (input.primary.visible) maxOf(32.0 * dp, primaryLine) else 32.0 * dp
            innerInfo = primaryBox + 2.0 * dp + if (input.secondary.visible) secondaryLine else 0.0
            infoHeight = maxOf(48.0 * dp, innerInfo)
        } else {
            primaryBox = primaryLine
            innerInfo = linesSum
            infoHeight = linesSum
        }
        val inner = m.shapeSizePx + m.gapPx + infoHeight
        val natural = m.padTopPx + inner + m.padBottomPx
        val allocated = input.allocatedRowHeightPx
        val room = if (allocated.isNaN()) maxOf(natural, m.minRowHeightPx) else allocated
        val height = if (input.keepNaturalHeight) maxOf(room, natural, m.minRowHeightPx) else room
        shapeTop = input.contentTopPx + m.padTopPx + (height - natural) / 2.0
        infoTop = shapeTop + m.shapeSizePx + m.gapPx
        if (input.fixedInfo) {
            val innerOffset = (infoHeight - innerInfo) / 2.0
            primaryTop = infoTop + innerOffset + (primaryBox - primaryLine) / 2.0
            secondaryTop = infoTop + innerOffset + primaryBox + 2.0 * dp
        } else {
            primaryTop = infoTop
            secondaryTop = infoTop + primaryLine
        }
    }

    return TileVerticalLayout(
        iconBoxTopPx = shapeTop - m.iconBoxInsetPx,
        shapeTopPx = shapeTop,
        svgTop = ExactOrigin.snap(f, shapeTop + input.svgInsetPx),
        primaryBaseline = ExactOrigin.snap(f, primaryTop + input.primary.abovePx),
        secondaryBaseline = ExactOrigin.snap(f, secondaryTop + input.secondary.abovePx),
        infoClipTop = ExactOrigin.snap(f, infoTop),
        infoTopPx = infoTop,
        infoClipBottom = ExactOrigin.snap(f, infoTop + infoHeight),
    )
}
