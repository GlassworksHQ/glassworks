/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.CssLineBoxSpan
import dev.glassworks.engine.vitro.cards.FeatureColumn
import dev.glassworks.engine.vitro.cards.GeckoSnap
import dev.glassworks.engine.vitro.cards.SpecialRows
import dev.glassworks.engine.vitro.cards.TileLabelColumn
import dev.glassworks.engine.vitro.cards.cssVar
import dev.glassworks.engine.vitro.cards.drawnBaseline
import dev.glassworks.engine.vitro.cards.parseCssFontLength
import dev.glassworks.engine.vitro.cards.parseCssFontWeight
import dev.glassworks.engine.vitro.cards.parseCssLineHeightPx
import dev.glassworks.engine.vitro.cards.tileModHeightCss
import dev.glassworks.engine.vitro.fonts.WebFonts
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.ResolvedTheme

/**
 * Where GeckoView draws what's inside a card that starts between device pixels (#2843). Measured on Firefox 159.0.1,
 * GeckoView's pin, at dpr 1.5 and 1.0 (80 samples each, every fraction of a px and its ties): every border and every
 * icon is drawn at round_half_up(its own exact position), ties up, from its absolute position. Nothing between a card
 * and the page is a layer of its own that would snap from a rounded origin. A card at exact x is drawn at
 * round_half_up(x), with its fraction f = x − round_half_up(x) in [-0.5, 0.5). An element `off` px into it is drawn
 * at round_half_up(x) + [snap] (f, off), which Vitro's whole-px card and whole-px offsets miss by a px when the two
 * fractions add across a half: the w150 second tile of a horizontal stack at 1207.5 has its icon at 1207.5 + 14.5 =
 * 1222, where 1208 + 15 put it at 1223.
 *
 * The parent that places a card knows its exact x: it gives the card f on its layout params ([Carrier]) each time it
 * measures and places it, from its own f ([of]) and the card's exact offset in it ([place]). A whole-px parent
 * between them (a vertical stack, a wrapper) keeps the fraction, so [of] reads the nearest one up the tree. The
 * border stays at round_half_up(x). Layout only: nothing here runs in bind or draw, allocates or asks for a layout.
 */
internal object ExactOrigin {
    /** Layout params that carry their child's origin fraction, set by the parent that places it, each pass. */
    interface Carrier {
        var originFraction: Float
    }

    /** A [Carrier] whose parent also shares the row out: the cell's exact width. */
    interface WidthCarrier : Carrier {
        /** The cell's exact width, device px, as its row shares it; NaN when it isn't known. */
        var exactWidthPx: Float

        /** Whether [exactWidthPx] is a share of an exact width, not of the row's whole px. */
        var widthKnown: Boolean
    }

    /**
     * Layout params that carry their child's exact-top fraction ([ofY]), set by the parent that stacks it as it measures
     * it: a sections grid's cell ([HaGridLayout.LayoutParams]), a sections sidebar's section ([SidebarColumn]).
     */
    interface CarrierY {
        var originFractionY: Float

        /** The exact height its parent stretches the child to, device px; NaN when it doesn't, or can't tell. */
        val exactHeightPx: Float get() = Float.NaN
    }

    /**
     * 1/9600 device px. An app unit (1/60 CSS px) is `densityDpi` of them, so every position GeckoView lays out is a
     * whole number of them, thirds and 40ths of a px included. Rounding happens on those whole numbers, never on a
     * float a hair short of a tie (#2921 review: 1/3 px is 0.33333334 as a Float).
     */
    private const val UNIT = 9600L

    private fun units(px: Double): Long = Math.round(px * UNIT)

    /** [px] to the nearest [UNIT]th, which every position GeckoView lays out is a whole number of: NaN stays NaN. */
    fun whole(px: Double): Double = if (px.isNaN()) px else units(px).toDouble() / UNIT

    private fun halfUp(units: Long): Long = Math.floorDiv(units + UNIT / 2, UNIT)

    fun roundHalfUp(x: Double): Int = halfUp(units(x)).toInt()

    /** [exact] less where it's drawn, round_half_up([exact]): in [-0.5, 0.5). */
    fun fraction(exact: Double): Float {
        val u = units(exact)
        return (u - halfUp(u) * UNIT).toFloat() / UNIT
    }

    /**
     * Where an element [offsetPx] past an origin of fraction [f] is drawn, in px from where the origin is drawn:
     * round_half_up(x + off) − round_half_up(x) for any x of that fraction.
     */
    fun snap(f: Float, offsetPx: Double): Int = halfUp(units(f + offsetPx)).toInt()

    /**
     * [view]'s origin fraction: its own params', else the nearest ancestor's that carries one (a whole-px placement
     * keeps it). 0 at the dashboard ([VitroView]) or the top of the tree.
     */
    fun of(view: View): Float {
        var v: View? = view
        while (v != null && v !is VitroView) {
            (v.layoutParams as? Carrier)?.let { return it.originFraction }
            v = v.parent as? View
        }
        return 0f
    }

    /**
     * [view]'s vertical origin fraction: the exact-top fraction the nearest stacking parent up the tree gave it
     * ([CarrierY]: a grid cell, a sidebar section), 0 at the dashboard. A section placed at 74.4 px rounds its own rows
     * from 0.4, as GeckoView rounds their edges on the page (#3007 review). Layout only, no allocation.
     */
    fun ofY(view: View): Float {
        var v: View? = view
        while (v != null && v !is VitroView) {
            (v.layoutParams as? CarrierY)?.let { return it.originFractionY }
            v = v.parent as? View
        }
        return 0f
    }

    /**
     * The exact height [view] is stretched to by an enclosing [CarrierY] cell (device px), or NaN when none stretches
     * it to that height. Stops at [ExactStackColumn] and enclosing [CardSurface]s (a vertical stack or stack-in-card
     * keeps its child's own height even when both round to the same whole px), and requires the cell's exact height to
     * match [view]'s laid-out height within 1 px (so a card_mod `height:` override never inherits the slot's height).
     */
    internal fun exactCellHeightPx(view: View, measuring: Int = -1): Float {
        val h = if (measuring >= 0) measuring else view.height
        var v: View? = view
        while (v != null && v !is VitroView && (v === view || v.height == h)) {
            if (v !== view && (v is ExactStackColumn || v is CardSurface)) return Float.NaN
            (v.layoutParams as? CarrierY)?.let { c ->
                val exact = c.exactHeightPx
                return if (!exact.isNaN() && kotlin.math.abs(exact - h) < 1f) exact else Float.NaN
            }
            v = v.parent as? View
        }
        return Float.NaN
    }

    /** What [view]'s whole px lack of the exact height it's stretched to ([exactCellHeightPx]), device px: NaN when nobody tells. */
    private fun lostHeightPx(view: View): Float = exactCellHeightPx(view) - view.height

    /**
     * Places [child] [exactOffsetPx] (device px, a fraction of one at times) past [parent]'s left: the whole px it's
     * drawn at from [parent]'s left, and the child's own fraction on its params.
     */
    fun place(parent: View, child: View, exactOffsetPx: Double): Int {
        val exact = of(parent) + exactOffsetPx
        give(child, fraction(exact))
        return roundHalfUp(exact)
    }

    /**
     * Gives [child] its fraction [f]. A new one lays it and what's in it out again (#2921 review): a card whose
     * fraction changes and whose whole-px bounds don't would otherwise keep its content, since View skips measure and
     * layout at the same specs and bounds. Flags only: no layout request up the tree, no allocation.
     */
    fun give(child: View, f: Float, exactWidthPx: Float = Float.NaN, widthKnown: Boolean = false) {
        val c = child.layoutParams as? Carrier ?: return
        // A stack card's exact width (#2919) is read the same way: a new one lays it out again too.
        val p = c as? WidthCarrier
        val sameWidth = p == null || p.exactWidthPx == exactWidthPx || (p.exactWidthPx.isNaN() && exactWidthPx.isNaN())
        if (c.originFraction == f && sameWidth && (p == null || p.widthKnown == widthKnown)) return
        c.originFraction = f
        p?.exactWidthPx = exactWidthPx
        p?.widthKnown = widthKnown
        relayout(child)
    }

    /**
     * Lays [v] and what's in it out again on the next pass, at the same specs and bounds too: flags only, no layout
     * request up the tree, no allocation. For what's read as it measures and lays out (a fraction, an exact width).
     */
    fun relayout(v: View) {
        v.forceLayout()
        if (v is ViewGroup) for (i in 0 until v.childCount) relayout(v.getChildAt(i))
    }

    /**
     * [relayout] for a new vertical fraction, only on what reads it and the views between: a card that reads it as it
     * measures ([MeasuresFromOriginY]) or lays out ([LaysOutFromOriginY]), and down to the grids and stacks in [v]
     * ([HandsOnOriginY]), each of which measures again and lays out only the cards whose own fraction it changes. A card
     * that doesn't read it keeps its measure, stretched in its row too (#3235 review). Whether anything in [v] reads it.
     *
     * Only a card its parent measures again for it ([readsFractionInMeasure]) is marked for layout. One read only as it's
     * laid out goes through [layOutReaders], which clears no marks: they stayed on the views down to the reader, and
     * stopped the next real request in there on its way up (a tile in a stack-in-card whose entity HA removed never
     * measured its "Entity not found").
     */
    fun relayoutY(v: View): Boolean = if (readsFractionInMeasure(v)) markY(v, fractionOnly = true) else laysOutFromY(v)

    /**
     * [relayoutY] for a card about to be measured for the first time in a pass, for whatever reason: a grid or a stack in it
     * measures all of its cards then, not only the ones that read the fraction. For one [readsFractionInMeasure] is true of.
     */
    fun remeasureY(v: View) {
        markY(v, fractionOnly = false)
    }

    private fun laysOutFromY(v: View): Boolean =
        v is LaysOutFromOriginY || v is ViewGroup && (0 until v.childCount).any { laysOutFromY(v.getChildAt(it)) }

    private fun markY(v: View, fractionOnly: Boolean): Boolean {
        if (v is HandsOnOriginY) {
            v.forceLayout()
            if (fractionOnly) v.fractionOnly = true
            return true
        }
        var reads = v is MeasuresFromOriginY || v is LaysOutFromOriginY
        if (v is ViewGroup) for (i in 0 until v.childCount) if (markY(v.getChildAt(i), fractionOnly)) reads = true
        if (reads) v.forceLayout()
        return reads
    }

    /**
     * Lays the [LaysOutFromOriginY] readers in [v] out again at their bounds ([LaysOutFromOriginY.layOutFromOriginY]),
     * for a parent that gave [v] a new fraction or cell exact height without measuring it in that pass. Layout only,
     * nothing measured. When [heightOnly] is true, stops at [ExactStackColumn] and enclosing [CardSurface]s whose
     * children are not stretched vertically by the cell; origin-fraction changes still descend through every container.
     */
    fun layOutReaders(v: View, heightOnly: Boolean = false) {
        if (v is LaysOutFromOriginY) return v.layOutFromOriginY()
        if (heightOnly && (v is ExactStackColumn || v is CardSurface)) return
        if (v is ViewGroup) for (i in 0 until v.childCount) layOutReaders(v.getChildAt(i), heightOnly)
    }

    /**
     * [view]'s exact width, device px, when it spans a cell whose exact width its placing parent knows: a sections cell's
     * [HaGridLayout.LayoutParams.exactWidthCss], a horizontal stack card's [WidthCarrier.exactWidthPx] (#2919: the
     * stack's `flex: 1 1 0` share, 106.5 px where the card is laid out 107), a grid card's column (#4104: 367.5 px, laid
     * out 368, which made its square pictures' rows half a px too tall each). The whole-px paddings and margins between
     * them come off, when they add up to that cell's rounded width; null otherwise, and at the dashboard ([VitroView]).
     * Layout only, no allocation: a view that asks as it measures says how wide ([measuring]), before any is laid out.
     */
    fun exactWidthOf(view: View, measuring: Int = -1): Float? {
        var insets = 0
        var v: View = view
        while (v !is VitroView) {
            val lp = v.layoutParams
            val exact = when (lp) {
                is HaGridLayout.LayoutParams -> lp.exactWidthCss * v.resources.displayMetrics.density
                is WidthCarrier -> lp.exactWidthPx
                // A grid card's column, when the grid knows its own width: else as without it.
                is GridCardLayout.CellParams -> (v.parent as? GridCardLayout)?.exactTrackPx
                else -> null
            }
            if (exact != null) {
                // A height that's asked for after the view's measure, before it's laid out, is of the width it measured.
                val adds = if (measuring < 0) view.width + insets == v.width || kotlin.math.abs(view.measuredWidth + insets - exact) < 1f
                    else kotlin.math.abs(measuring + insets - exact) < 1f
                return if (!exact.isNaN() && adds) exact - insets else null
            }
            if (lp is android.view.ViewGroup.MarginLayoutParams) insets += lp.leftMargin + lp.rightMargin
            val parent = v.parent as? View ?: return null
            insets += parent.paddingLeft + parent.paddingRight
            v = parent
        }
        return null
    }

    /**
     * Whether [exactWidthOf] gives [view] GeckoView's width: a section's cell's, or a row's share of one. A row nobody
     * gave an exact width shares its own whole px ([WidthCarrier.widthKnown]).
     */
    fun knowsWidth(view: View): Boolean {
        val lp = generateSequence(view) { it.parent as? View }.takeWhile { it !is VitroView }
            .map { it.layoutParams }.firstOrNull { it is HaGridLayout.LayoutParams || it is WidthCarrier }
        return lp is HaGridLayout.LayoutParams || lp is WidthCarrier && lp.widthKnown
    }

    /**
     * hui-tile-card's content, from the card's fraction. Its icon is the 1 px border snapped to whole device px, less
     * ha-tile-container's `margin: calc(-1 * var(--ha-card-border-width, 1px))`, plus `.content`'s [padDp] past the
     * card's left (14.5 px at 1.5x), and its name a whole number of px further, so one move of the [content] column
     * puts both where GeckoView draws them: snap(f, offset) less round_half_up(offset), 0 or -1 px. Called right after
     * the card lays its content out, each pass.
     */
    fun alignTile(card: CardSurface, content: View, borderDp: Float, padDp: Float) {
        val f = of(card)
        if (f == 0f) return
        val dp = card.resources.displayMetrics.density
        val offset = card.paddingLeft - borderDp * dp + padDp * dp.toDouble()
        val delta = snap(f, offset) - roundHalfUp(offset)
        if (delta != 0) content.layout(content.left + delta, content.top, content.right + delta, content.bottom)
    }

    /**
     * Aligns a tile's icon glyph, name/state baselines, and `.info` vertical clip from one pure vertical geometry
     * calculation ([tileVerticalGeometry]), snapped once from the card's exact-top fraction ([ofY]).
     */
    fun alignTileY(
        card: View,
        frame: View?,
        glyph: View,
        title: android.widget.TextView,
        state: android.widget.TextView,
        ctx: VitroCardContext,
        containerShiftPx: Float,
        vertical: Boolean,
        fixedInfo: Boolean,
        lines: Pair<Float, Float>,
    ) {
        val column = title.parent as? View
        val row = (frame?.parent as? ViewGroup) ?: (column?.parent as? ViewGroup) ?: return
        var rowTop = 0
        var v: View = row
        while (v !== card) {
            rowTop += v.top
            v = v.parent as? View ?: return
        }
        val dp = ctx.dp
        val features = row.parent as? FeatureColumn
        val rowStart = (row.layoutParams as? CssColumn.RowParams)?.startsPx?.toDouble() ?: containerShiftPx.toDouble()
        val contentTop = rowTop + rowStart
        val cellExact = exactCellHeightPx(card).toDouble()
        val modExact = (card as? CardSurface)?.activeCardMod?.let { tileModHeightCss(it)?.times(dp.toDouble()) } ?: Double.NaN
        val exactCard = if (!cellExact.isNaN()) cellExact else modExact
        val cardDelta = if (!exactCard.isNaN()) exactCard - card.height else 0.0
        val (primaryPx, secondaryPx) = lines
        val showsTitle = title.visibility == View.VISIBLE
        val showsState = state.visibility == View.VISIBLE
        val gapPx = (frame?.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
        val fixedSlot = (card.layoutParams as? HaGridLayout.LayoutParams)?.fixedHeight?.let { it > 0 } == true
        val stretched = if (!vertical) {
            val laidLines = (if (title.visibility != View.GONE) title.height else 0) +
                (if (state.visibility != View.GONE) state.height else 0)
            !exactCard.isNaN() || fixedSlot || row.height > maxOf(row.minimumHeight, laidLines)
        } else {
            !exactCard.isNaN() || fixedSlot ||
                (frame != null && column != null && row.height > row.paddingTop + row.paddingBottom + frame.height + gapPx + column.height)
        }
        val allocated = if (stretched) (features?.infoHeightPx ?: row.height.toDouble()) + cardDelta else Double.NaN
        fun lineSpec(tv: android.widget.TextView, linePx: Float): TileLineSpec {
            val fm = tv.paint.fontMetrics
            val above = CssLineBoxSpan.geckoAbove(-fm.ascent, fm.descent, tv.textSize, linePx, tv.typeface)
            return TileLineSpec(if (tv.visibility == View.GONE) 0.0 else linePx.toDouble(), above.toDouble(), tv.visibility == View.VISIBLE)
        }
        val padTop = if (vertical) (if (row.paddingTop == ctx.px(10f)) 10.0 * dp else row.paddingTop.toDouble()) else 0.0
        val padBottom = if (vertical) (if (row.paddingBottom == ctx.px(10f)) 10.0 * dp else row.paddingBottom.toDouble()) else 0.0
        val insetPx = tileSvgInsetAu(ctx, strutPx((card as? CardSurface)?.activeCardMod?.fontSizeCss, ctx)).toDouble() / GeckoSnap.perPx(dp)
        val layout = tileVerticalGeometry(TileVerticalInput(
            cardFractionY = ofY(card),
            contentTopPx = contentTop,
            allocatedRowHeightPx = allocated,
            vertical = vertical,
            fixedInfo = fixedInfo,
            primary = lineSpec(title, primaryPx),
            secondary = lineSpec(state, secondaryPx),
            svgInsetPx = insetPx,
            dp = dp,
            metrics = TileRowMetrics.ha(dp, vertical, fixedInfo).copy(padTopPx = padTop, padBottomPx = padBottom),
        ))
        if (frame != null) {
            val wrap = glyph.parent as? View
            if (wrap != null) {
                val at = layout.svgTop - (rowTop + frame.top + wrap.top)
                if (glyph.top != at) glyph.layout(glyph.left, at, glyph.right, at + glyph.height)
            }
        }
        if (column == null || column.parent !== row) return
        val colTop = rowTop + column.top
        (column as? TileLabelColumn)?.setVerticalClip(layout.infoClipTop - colTop, layout.infoClipBottom - colTop)
        title.translationY = if (showsTitle) (layout.primaryBaseline - (colTop + title.top + title.drawnBaseline)).toFloat() else 0f
        state.translationY = if (showsState) (layout.secondaryBaseline - (colTop + state.top + state.drawnBaseline)).toFloat() else 0f
    }

    private data class StrutKey(
        val typeface: android.graphics.Typeface,
        val sp: Float,
        val lineAu: Int,
        val dp: Float,
    )

    private var insetPage: ResolvedTheme? = null
    private var insetView: ResolvedTheme? = null
    private var insetInGrid = false
    private var insetPageSp = CssLength.HA_ROOT_FONT_PX
    private var insetPageWeight = 400
    private var insetPageFamily = VitroFonts.HA_DEFAULT
    private var insetPageLineRaw: String? = null
    private var insetPageLineEm = CssLength.HA_ROOT_FONT_PX
    private var insetFastDp = 0f
    private var insetFastFontGen = -1
    private var insetFastAu = 0
    private var insetFastValid = false
    private val insetCache = HashMap<StrutKey, Int>()

    // HA frontend 20261125.6: hui-root.ts:1479 applies haStyle (resources/styles.ts:17-25) under the page theme,
    // and hui-grid-section.ts:223 re-applies haStyle inside hui-view-container (view theme) for cards in a grid
    // section (not header.card, footer.card, other views, or a card's own theme:). Inside hui-grid-section,
    // relative --ha-font-size-m values (em, %, calc()) resolve against hui-root's computed size, not 14 px.
    // Any applied view theme re-declares HA's derived --ha-font-size-m (ElementThemes), while invalid view
    // values (IACVT -> unset) inherit hui-root's computed values rather than HA's defaults.
    private fun pageFontPx(theme: ResolvedTheme, em: Float = CssLength.HA_ROOT_FONT_PX): Float =
        theme.cssVar("ha-font-size-m")?.let { parseCssFontLength(it, em) }?.takeIf { it > 0f } ?: em

    private fun readStrutFont(ctx: VitroCardContext) {
        val scope = ctx.scope
        val page = if (scope.beside != null) scope.build.viewTheme ?: scope.theme else scope.build.pageTheme?.invoke() ?: scope.theme
        val view = scope.build.viewTheme
        val inGrid = scope.beside == null && scope.inGridSection
        if (page === insetPage && view === insetView && inGrid == insetInGrid) return
        insetPage = page
        insetView = view
        insetInGrid = inGrid
        val pageSp = pageFontPx(page)
        val pageWeight = parseCssFontWeight(page.cssVar("ha-font-weight-normal")) ?: 400
        val pageFamily = VitroFonts.familyFor(page)
        val pageLineRaw = page.cssVar("ha-line-height-normal")?.takeIf { parseCssLineHeightPx(it, pageSp, pageSp) != null }
        // Run the hui-grid-section step whenever inside a grid section, even when view === page (plain sections
        // view), so a relative page --ha-font-size-m (e.g. 1.5em) compounds once more as HA's haStyle does.
        val section = if (inGrid) view ?: page else null
        val sectionSp = if (section == null) pageSp else pageFontPx(section, em = pageSp)
        insetPageSp = sectionSp
        insetPageWeight = if (section == null) pageWeight else parseCssFontWeight(section.cssVar("ha-font-weight-normal")) ?: pageWeight
        insetPageFamily = if (section == null) pageFamily else VitroFonts.declaredFamily(section) ?: pageFamily
        val sectionLineRaw = section?.cssVar("ha-line-height-normal")?.takeIf { parseCssLineHeightPx(it, sectionSp, sectionSp) != null }
        if (sectionLineRaw != null) {
            insetPageLineRaw = sectionLineRaw
            insetPageLineEm = sectionSp
        } else {
            insetPageLineRaw = pageLineRaw
            insetPageLineEm = pageSp
        }
        insetFastValid = false
    }

    internal fun strutPx(css: String?, theme: ResolvedTheme? = null): Float? {
        if (css == null) return null
        val em = if (theme == null) CssLength.HA_ROOT_FONT_PX else pageFontPx(theme)
        return parseCssFontLength(css, em)?.takeIf { it > 0f }
    }

    internal fun strutPx(css: String?, ctx: VitroCardContext): Float? {
        if (css == null) return null
        readStrutFont(ctx)
        return parseCssFontLength(css, insetPageSp)?.takeIf { it > 0f }
    }

    /**
     * How far hui-tile-card's 24 px svg sits under its 36 px shape's top, app units ([SpecialRows.iconInsetAu]).
     * ha-state-icon is a flex item of the shape (`.container ::slotted([slot=icon]) { display: flex }`), so its ha-icon is
     * a block whose one line holds the svg (`ha-svg-icon`: `inline-flex`, `vertical-align: middle`) beside the strut of
     * the inherited `haStyle` font (`hui-root`, or `hui-grid-section` in a sections grid). A card-mod font size on ha-card
     * overrides the inherited size for ha-icon (#3303). Cached by resolved host theme, density, and [WebFonts.changeGen].
     */
    fun tileSvgInsetAu(ctx: VitroCardContext, modPx: Float? = null): Int {
        readStrutFont(ctx)
        val fontGen = WebFonts.changeGen
        if (modPx == null && insetFastValid && ctx.dp == insetFastDp && fontGen == insetFastFontGen) return insetFastAu
        val sp = modPx ?: insetPageSp
        val typeface = VitroFonts.typeface(ctx.context, insetPageWeight, sp, fontFamily = insetPageFamily)
        val lineCss = parseCssLineHeightPx(insetPageLineRaw, insetPageLineEm, sp) ?: (1.6f * sp)
        val lineAu = Math.round(lineCss * ctx.dp * GeckoSnap.perPx(ctx.dp))
        val key = StrutKey(typeface, sp, lineAu, ctx.dp)
        val au = insetCache[key] ?: run {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                this.typeface = typeface
                textSize = sp * ctx.dp
            }
            SpecialRows.iconInsetAu(paint, ctx.dp, 36f, lineAu).also {
                if (insetCache.size >= 32) insetCache.clear()
                insetCache[key] = it
            }
        }
        if (modPx == null) {
            insetFastDp = ctx.dp
            insetFastFontGen = fontGen
            insetFastAu = au
            insetFastValid = true
        }
        return au
    }

    /**
     * The name and state lines of a tile whose content [alignTile] just placed, drawn from the content's exact origin
     * (#2230): the same offset unsnapped. GeckoView snaps the icon's box but draws text glyphs at the fraction, so
     * each line gets what the snap took as its draw-time origin ([GeckoCutText.textOriginPx]): −0.5 px for a card at a
     * whole px at 1.5x (14.5 drawn at 15), 0 where the fraction lands the content on a whole px. Layout only.
     */
    fun alignTileText(card: CardSurface, borderDp: Float, padDp: Float, name: View, state: View) {
        val dp = card.resources.displayMetrics.density
        val f = of(card)
        val offset = card.paddingLeft - borderDp * dp + padDp * dp.toDouble()
        val origin = (f + offset - snap(f, offset)).toFloat()
        (name as? GeckoCutText)?.textOriginPx = origin
        (state as? GeckoCutText)?.textOriginPx = origin
    }
}

/** A [HorizontalStackRow]'s child params: a [LinearLayout.LayoutParams] that carries the child's origin fraction. */
internal class CarrierParams : LinearLayout.LayoutParams, ExactOrigin.WidthCarrier {
    override var originFraction = 0f

    override var exactWidthPx = Float.NaN
    override var widthKnown = false

    /** The card's height before the row stretched it. */
    internal val own = OwnHeight()

    constructor(width: Int, height: Int) : super(width, height)
    constructor(source: android.view.ViewGroup.LayoutParams) : super(source)
    constructor(source: LinearLayout.LayoutParams) : super(source)
}
