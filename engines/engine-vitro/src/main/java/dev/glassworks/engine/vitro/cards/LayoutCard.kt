/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Space
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.LayoutGrids
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.ExactRow
import dev.glassworks.engine.vitro.ui.ExactStackColumn
import dev.glassworks.engine.vitro.ui.SpillsPastEdges
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.holds
import dev.glassworks.engine.vitro.ui.mirrorChildren
import dev.glassworks.engine.vitro.ui.styleVars
import org.json.JSONObject
import kotlin.math.floor
import dev.glassworks.engine.vitro.ui.FollowsViewport
import dev.glassworks.engine.vitro.ui.viewport

/**
 * Native `custom:layout-card`. `layout_type: custom:grid-layout` (or `grid`) reads `layout: { grid-template-columns,
 * grid-gap / gap }` and each card's `view_layout: { grid-column }`; the column layouts (masonry,
 * horizontal, vertical) place the cards into columns as layout-card does ([placeColumns]). The children keep their
 * own surfaces, as in HA.
 */
class LayoutCardView(
    private val ctx: VitroCardContext,
    private val config: CardConfig,
    private val build: CardBuilder,
    /** A width to count from in place of the page's (a view over the screensaver, tests). */
    widthDp: Int? = null,
) : ExactStackColumn(ctx.context), SpillsPastEdges, FollowsViewport {
    private val fixedWidthDp = widthDp
    private val widthDp: Int get() = fixedWidthDp ?: ctx.viewport.widthDp

    /** Each built row (grid), 2D area grid, or column (horizontal / vertical layouts), for tests and parity dumps. */
    val tracks = ArrayList<ViewGroup>()

    /** The 2D grid child when this layout-card uses `grid-template-areas`, `grid-template-rows`, `grid-area`, or `auto` columns. */
    internal var areaGrid: LayoutCardAreaGrid? = null
        private set

    /**
     * A row of the grid layout. A grid item is `align-self: stretch`: its cards are measured at their own height, then
     * each is made as tall as the row's tallest (a tile beside a taller card grows to it, as in HA). The fillers
     * ([Space]) that keep an incomplete row's free tracks are left as they are. Stretching here, not with
     * `MATCH_PARENT`, keeps a row with one card and a filler at the card's height: a horizontal LinearLayout that isn't
     * measured exactly sizes such a row by its fixed-height children only and would shrink the card to them.
     */
    class GridRow(
        context: Context,
        private val exactVerticalMarginPx: Float = Float.NaN,
        private val exactEnabled: () -> Boolean = { true },
        private val lostTopPx: Float = 0f,
    ) : ExactRow(context, stretchToTallest = true) {
        /** A card's params where the margin above it isn't whole px ([lostTopPx]): they carry the fraction of its own top. */
        private class CellParams(source: LinearLayout.LayoutParams) : LayoutCellParams(source), ExactOrigin.CarrierY {
            override var originFractionY = 0f
        }

        override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = if (lostTopPx == 0f) p is LayoutCellParams else p is CellParams
        override fun generateLayoutParams(p: ViewGroup.LayoutParams?): LinearLayout.LayoutParams =
            super.generateLayoutParams(p).let { if (lostTopPx == 0f) LayoutCellParams(it) else CellParams(it) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (lostTopPx != 0f) {
                val f = ExactOrigin.fraction(ExactOrigin.ofY(this).toDouble() + lostTopPx)
                for (i in 0 until childCount) (getChildAt(i).layoutParams as? CellParams)?.originFractionY = f
            }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }

        // CSS `overflow: visible`: a track wider than the grid (a `1fr` column holding a card's min-content) paints past it.
        init { clipChildren = false; clipToPadding = false }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
            if (lostTopPx != 0f) for (i in 0 until childCount) {
                val c = getChildAt(i)
                val whole = (c.layoutParams as MarginLayoutParams).topMargin
                c.offsetTopAndBottom(ExactOrigin.snap(ExactOrigin.ofY(this), whole.toDouble() + lostTopPx) - whole)
            }
            mirrorChildren(this)
        }

        override fun reportsExactHeight(): Boolean = exactEnabled()

        override fun countsChild(child: View): Boolean = child !is Space

        override fun childVerticalMarginPx(child: View): Double =
            if (exactVerticalMarginPx.isNaN()) super.childVerticalMarginPx(child) else exactVerticalMarginPx.toDouble()
    }

    /**
     * The empty host a pinned card (card-mod `position: fixed`) leaves where it was: its card draws in the view's
     * overlay. In the grid layout it keeps its cell and margins, as in HA (2026-11-25, fake HA: a 12 px row and its
     * gaps). In a column its margins collapse through it as an empty block's do: between two cards it takes no space,
     * and at a column's start or end it only raises the edge margin to the larger of the top and bottom margins.
     */
    class PinnedSlot(context: Context) : View(context), ExactHeight {
        override val exactHeightPx: Float = 0f

        // No content: zero height whatever its row offers (a bare View would take all of an AT_MOST height).
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
            setMeasuredDimension(getDefaultSize(0, widthMeasureSpec), 0)
    }

    /**
     * A grid's template, gap, and each placed view (a card or a filler) with its first track and span. The build only
     * knows the display's width; [onMeasure] sizes the tracks for the grid's own ([placeInTracks]).
     */
    private var percentTemplate: String? = null
    private var gridGap = 0f
    internal var gridRowGap = 0f
        private set
    private var gridCols = 0
    private var gridTracks: List<Track> = emptyList()
    private var gridCards: List<GridCard> = emptyList()
    private val placed = ArrayList<Triple<View, Int, Int>>()
    /** The box and the cards' min-content widths the cells were last placed for; for the column layouts, just the box. */
    private var placedFor: Pair<LayoutCells, List<Float>>? = null

    /** A column layout's mode ("masonry", "horizontal", "vertical"), or null for the grid. */
    private var columnMode: String? = null
    private var columnMargin = floatArrayOf(4f, 4f, 8f, 4f)
    private var columnMarginBox: CssLength.Box? = null
    private var columnWidthDp = 300f
    private var columnMaxDp = 500f
    /** `--column-max-width` as configured: layout-card's media query compares the screen's width with it. */
    private var columnMaxCss = 500f
    /** `max_cols`; null (unset, or 0, which layout-card reads as unset): 4, or 3 beside Home Assistant's open sidebar. */
    private var maxCols: Int? = null
    private var minHeight = 5
    /** The column layout's cards (a break as null), in order, built once. */
    private val columnCards = ArrayList<Pair<CardConfig, View?>>()
    private var columnRow: LinearLayout? = null
    private var placedCols = -1
    private var placedAtCss = -1f
    /** The columns' width and their cards' own margins (top, right, bottom, left), CSS px, as last dealt. */
    private var columnCss = 0f
    private var columnCardMargin = columnMargin

    /** The grid's card margin (top, right, bottom, left, dp), inside each track; none for the column layouts. */
    private var cardMargin = floatArrayOf(0f, 0f, 0f, 0f)
    private val marginX get() = cardMargin[1] + cardMargin[3]

    /** Outer margin/padding specs for resolving `%` against `:host`'s measured width. */
    private var outerMarginBox: CssLength.Box? = null
    private var outerPaddingBox: CssLength.Box? = null
    private var hasPercentOuterBox = false
    private val emFontDp = CssLength.HA_ROOT_FONT_PX * ctx.theme.fontScale

    /** Outer vertical margin + padding in CSS dp (for exact fractional padding deltas). */
    private var outerPadTopDp = 0f
    private var outerPadBottomDp = 0f
    private var outerPadLeftDp = 0f
    private var outerPadRightDp = 0f

    /** True when this layout-card has a non-zero vertical `layout.margin` (which can collapse inside a parent column). */
    internal var hasVerticalLayoutMargin = false
        private set

    private val children = config.childCards

    /** The cards it shows, as the sidebar and the window are now ([layoutCardShows]). */
    private var cards = children.filter { layoutCardShows(ctx, it) }

    /** The view of each card shown now. */
    private val built = java.util.IdentityHashMap<CardConfig, View>()
    private fun viewOf(card: CardConfig): View = built.getOrPut(card) { build(card) }

    /** The sidebar's dock as the columns were last dealt. */
    private var dock = ctx.scope.sidebar.dock()

    /** Puts the cards of [cards] in place: the grid's cells, or what the columns are dealt from. */
    private var place: () -> Unit = {}

    /** The window or the sidebar changed (`_placeCards`, `_makeLayout`): the cards shown now, where they weren't. */
    private fun showAgain() {
        val now = children.filter { layoutCardShows(ctx, it) }
        if (now == cards) return
        for (card in cards) if (now.none { it === card }) built.dropHidden(card)
        cards = now
        place()
        requestLayout()
    }

    // The width a card's `show.mediaquery` asks about: a turned tablet, a split screen.
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration?) {
        super.onConfigurationChanged(newConfig)
        showAgain()
    }

    /** The grid's layout, and as it was placed in the window then ([layoutCardGridNow]). */
    private var grid: JSONObject? = null
    private var gridPlaced: JSONObject? = null

    /** The first and last column's sides depend on it too ([placeColumns]), and a grid's `mediaquery`. */
    override fun viewportChanged() {
        placedCols = -1
        showAgain()
        if (grid?.let { layoutCardGridNow(ctx, it).toString() } != gridPlaced?.toString()) place()
        requestLayout()
    }

    // What changed while it was off the page.
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        showAgain()
    }

    /** False when config or layout specifies heights/gaps/margins this view doesn't model exactly (#3510). */
    private var exactModelled = true
    private var lastExactEnabled: Boolean? = null

    private fun hasHiddenChild(): Boolean = if (columnMode != null) {
        columnCards.any { (_, v) -> v != null && v.visibility == View.GONE }
    } else if (areaGrid != null) {
        areaGrid!!.hasHiddenChild()
    } else {
        placed.any { (v, _, _) -> v !is Space && v.visibility == View.GONE }
    }

    override fun paddingTopDeltaPx(): Double = outerPadTopDp * ctx.dp.toDouble() - paddingTop
    override fun paddingBottomDeltaPx(): Double = outerPadBottomDp * ctx.dp.toDouble() - paddingBottom
    override fun reportsExactHeight(): Boolean = exactModelled && !hasHiddenChild()

    /** A grid cell's layout params: [fixedDp] of tracks and gutters less the card's side margins, and its margins. */
    private fun cellParams(fixedDp: Float, weight: Float, height: Int, first: Boolean, gap: Float): LayoutParams =
        LayoutParams(ctx.px((fixedDp - marginX).coerceAtLeast(0f)), height, weight).apply {
            setMargins(ctx.px(cardMargin[3]), ctx.px(cardMargin[0]), ctx.px(cardMargin[1]), ctx.px(cardMargin[2]))
            // Both sides: with only a start margin Android takes the right one as 0.
            if (!first) { marginStart = ctx.px(cardMargin[3] + gap); marginEnd = ctx.px(cardMargin[1]) }
        }

    init {
        orientation = VERTICAL
        // layout-card's grid and columns are plain boxes with `overflow: visible`: a track or column wider than the card
        // (a `1fr` track at its cards' min-content, a column of `width: 200` in 150 px) draws past the card's edges.
        clipChildren = false
        clipToPadding = false
        val layoutType = config.raw.optString("layout_type", "custom:masonry-layout").removePrefix("custom:")
        val layout = LayoutGrids.layoutOf(config.raw)
        val gap = rowGap(gapText(layout, ctx.styleVars())) ?: ctx.theme.cardGapDp
        val mod = ThemeResolver.cardStyleForLayout(config.raw, ctx.styleVars(), ctx.theme)
        if (hasFixedHeight(config) || mod.positionFixed || mod.fixedHeight != null || mod.minHeight != null || mod.maxHeight != null ||
            UNMODELLED_LAYOUT_KEYS.any { layout.text(it) != null } ||
            cards.any(::hasUnmodelledViewLayout)
        ) {
            exactModelled = false
        }
        when (layoutType) {
            // grid-layout: `#root { margin: var(--layout-margin); padding: var(--layout-padding) }` (layout.margin
            // and layout.padding, default 0 4 and 4 0), only the layout's own `grid-gap`, and every card in
            // `margin: var(--masonry-view-card-margin, 4px 4px 8px)` inside its track.
            "grid-layout", "grid" -> {
                val rawMargin = layout.cssBoxText("margin")
                val rawPadding = layout.cssBoxText("padding")
                val rawCardMargin = ctx.theme.vars["masonry-view-card-margin"]?.takeIf { it.isNotBlank() }
                val parsedMargin = CssLength.parseBox(rawMargin, allowNegative = true, allowPercent = true)
                val parsedPadding = CssLength.parseBox(rawPadding, allowNegative = false, allowPercent = true)
                val parsedCardMargin = CssLength.parseBox(rawCardMargin, allowNegative = true, allowPercent = false)
                if ((rawMargin != null && parsedMargin == null) ||
                    (rawPadding != null && parsedPadding == null) ||
                    (rawCardMargin != null && parsedCardMargin == null) ||
                    parsedCardMargin?.hasNegative == true
                ) {
                    exactModelled = false
                }
                outerMarginBox = parsedMargin
                outerPaddingBox = parsedPadding
                hasPercentOuterBox = parsedMargin?.hasPercent == true || parsedPadding?.hasPercent == true
                applyOuterBox(this.widthDp.toFloat())
                cardMargin = parsedCardMargin?.toDp(emFontDp = emFontDp) ?: floatArrayOf(4f, 4f, 8f, 4f)
                grid = layout
                place = {
                    val now = layoutCardGridNow(ctx, layout).also { gridPlaced = it }
                    val gapNow = gapText(now, ctx.styleVars())
                    gridRowGap = rowGap(gapNow, emFontDp) ?: 0f
                    val rowsNow = now.text("grid-template-rows")
                    if (gapNow != null && !PX_GAPS.matches(gapNow) ||
                        (rowsNow != null && !LayoutCardAreaGrid.isModelledRowTracks(rowsNow)) ||
                        UNMODELLED_LAYOUT_KEYS.any { now.text(it) != null }
                    ) {
                        exactModelled = false
                    }
                    areaGrid?.removeAllViews()
                    areaGrid = null
                    removeAllViews()
                    tracks.clear()
                    placed.clear()
                    placedFor = null
                    buildGrid(now, columnGap(gapNow, emFontDp) ?: gridRowGap, this.widthDp)
                }
                place()
            }
            else -> {
                // The column layouts (masonry, horizontal, vertical): the cards are built now and placed into columns
                // once the card knows its width ([placeColumns]).
                columnMode = when (layoutType) {
                    "vertical-layout", "vertical" -> "vertical"
                    "horizontal-layout", "horizontal" -> "horizontal"
                    else -> "masonry"
                }
                val rawMargin = layout.cssBoxText("margin")
                val rawPadding = layout.cssBoxText("padding")
                val rawColMargin = layout.cssBoxText("card_margin")
                val rawThemeMargin = ctx.theme.vars["masonry-view-card-margin"]?.takeIf { it.isNotBlank() }
                val parsedMargin = CssLength.parseBox(rawMargin, allowNegative = true, allowPercent = true)
                val parsedPadding = CssLength.parseBox(rawPadding, allowNegative = false, allowPercent = true)
                val parsedColMargin = CssLength.parseBox(rawColMargin, allowNegative = true, allowPercent = true)
                val parsedThemeMargin = CssLength.parseBox(rawThemeMargin, allowNegative = true, allowPercent = true)
                val activeColMargin = parsedColMargin ?: parsedThemeMargin
                if ((rawMargin != null && parsedMargin == null) ||
                    (rawPadding != null && parsedPadding == null) ||
                    (rawColMargin != null && parsedColMargin == null) ||
                    (rawColMargin == null && rawThemeMargin != null && parsedThemeMargin == null) ||
                    activeColMargin?.hasPercent == true || activeColMargin?.hasNegative == true
                ) {
                    exactModelled = false
                }
                outerMarginBox = parsedMargin
                outerPaddingBox = parsedPadding
                hasPercentOuterBox = parsedMargin?.hasPercent == true || parsedPadding?.hasPercent == true
                applyOuterBox(this.widthDp.toFloat())
                columnMarginBox = activeColMargin
                columnMargin = activeColMargin?.takeUnless { it.hasPercent }?.toDp(emFontDp = emFontDp)
                    ?: floatArrayOf(4f, 4f, 8f, 4f)
                // `--column-width` (layout.width, 300) and `--column-max-width` (max_width, else 1.5 x width, else 500).
                columnWidthDp = layout.optDouble("width", Double.NaN).takeIf { !it.isNaN() && it > 0 }?.toFloat() ?: 300f
                columnMaxDp = layout.optDouble("max_width", Double.NaN).takeIf { !it.isNaN() && it > 0 }?.toFloat()
                    ?: if (layout.has("width")) kotlin.math.ceil(1.5f * columnWidthDp) else 500f
                columnMaxCss = columnMaxDp
                // An inverted pair (`width: 400, max_width: 350`): CSS's minmax() takes the larger as the max too.
                if (columnMaxDp < columnWidthDp) columnMaxDp = columnWidthDp
                // `max_cols || …` and `min_height || 5`: a 0 is the default.
                maxCols = layout.optInt("max_cols", 0).takeIf { it != 0 }
                minHeight = layout.optInt("min_height", 0).takeIf { it != 0 } ?: 5
                place = {
                    // The cards that stay are moved by the next layout, at once: one taken out here would lose its page.
                    columnCards.clear()
                    for (c in cards) columnCards += c to (if (isBreak(c)) null else viewOf(c))
                    placedCols = -1
                }
                place()
                // Nested layout-card with vertical layout.margin may collapse with this column's card margin in HA (L5).
                if (columnCards.any { (_, v) -> unwrapLayoutCard(v)?.hasVerticalLayoutMargin == true }) {
                    exactModelled = false
                }
                columnRow = object : ExactRow(ctx.context, stretchToTallest = false) {
                    override fun reportsExactHeight(): Boolean = this@LayoutCardView.reportsExactHeight()
                    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is LayoutCellParams
                    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): LayoutParams = LayoutCellParams(super.generateLayoutParams(p))
                    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                        super.onLayout(changed, l, t, r, b)
                        mirrorChildren(this)
                    }
                }.apply { clipChildren = false; clipToPadding = false }
                addView(columnRow, ExactStackColumn.CardParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
    }

    /** Applies `#root` / `#columns` margin + padding for [hostWidthDp] (containing block width for `%`). */
    private fun applyOuterBox(hostWidthDp: Float) {
        val m = outerMarginBox?.toDp(percentBasisDp = hostWidthDp, emFontDp = emFontDp) ?: floatArrayOf(0f, 4f, 0f, 4f)
        val p = outerPaddingBox?.toDp(percentBasisDp = hostWidthDp, emFontDp = emFontDp) ?: floatArrayOf(4f, 0f, 4f, 0f)
        hasVerticalLayoutMargin = m[0] != 0f || m[2] != 0f
        outerPadTopDp = m[0] + p[0]
        outerPadBottomDp = m[2] + p[2]
        outerPadLeftDp = m[3] + p[3]
        outerPadRightDp = m[1] + p[1]
        // Its height is exact but with a `%` above or below, or a margin more negative than the padding inside it (#4023).
        if (listOfNotNull(outerMarginBox, outerPaddingBox).any { it.hasVerticalPercent } || outerPadTopDp < 0f || outerPadBottomDp < 0f) exactModelled = false
        setPadding(ctx.px(outerPadLeftDp), ctx.px(outerPadTopDp), ctx.px(outerPadRightDp), ctx.px(outerPadBottomDp))
    }

    private fun isBreak(c: CardConfig) = c.type == CardRouter.LAYOUT_BREAK || c.type == "custom:layout-break"

    /**
     * layout-card's column layouts at [widthPx]: `floor(width / column width)` columns, at most `max_cols` (4, or 3 with
     * the sidebar open; one that opens or closes changes the width, so this asks again), the cards dealt by the mode (masonry: into the first column under `min_height` card-size units, else the shortest;
     * horizontal: round robin, `view_layout.column` and breaks restart it; vertical: one column until each break),
     * empty columns dropped, the rest `minmax(width, max_width)` wide and centered. In a column the cards' margins
     * collapse as blocks: `--card-margin` around each, the larger of the bottom and top margins between two. On a screen
     * no wider than one column's maximum, the first column's cards have no left margin and the last's no right one.
     */
    private fun placeColumns(widthPx: Int) {
        val row = columnRow ?: return
        val box = LayoutCells.of(this, widthPx, outerPadLeftDp, outerPadRightDp)
        val w = LayoutCells.cssPx(box.hostPx, ctx.dp)
        val most = maxCols ?: if (ctx.scope.sidebar.open()) 3 else 4
        val n = floor(w / columnWidthDp).toInt().coerceAtMost(most).coerceAtLeast(1)
        if (n == placedCols && w == placedAtCss) return placeInColumns(box, widthPx)
        val cols = List(n) { ArrayList<View>() }
        when (columnMode) {
            "vertical" -> {
                var r = 1
                for ((c, v) in columnCards) {
                    c.raw.optJSONObject("view_layout")?.optInt("column", 0)?.takeIf { it > 0 }?.let { r = it }
                    if (v != null) cols[(r - 1) % n] += v
                    if (v == null) r += 1
                }
            }
            "horizontal" -> {
                var o = 0
                for ((c, v) in columnCards) {
                    o += 1
                    c.raw.optJSONObject("view_layout")?.optInt("column", 0)?.takeIf { it > 0 }?.let { o = it }
                    if (v != null) cols[(o - 1) % n] += v else o = 0
                }
            }
            else -> {
                val length = DoubleArray(n)
                val sizes = CardStates(ctx.store, haConfig = ctx.haConfig())
                for ((c, v) in columnCards) {
                    if (v == null) continue
                    var pick = 0
                    for (k in 0 until n) {
                        if (length[k] > 0 && length[k] < minHeight) { pick = k; break }
                        if (length[k] < length[pick]) pick = k
                    }
                    cols[pick] += v
                    length[pick] += HaCardSize.of(c, { shownNow(ctx, it) }, sizes)
                }
            }
        }
        val used = cols.filter { it.isNotEmpty() }
        val colW = (box.widthCss(ctx.dp) / used.size.coerceAtLeast(1)).coerceIn(columnWidthDp, columnMaxDp)
        val cm = columnMarginBox?.toDp(percentBasisDp = colW, emFontDp = emFontDp) ?: columnMargin
        row.removeAllViews()
        tracks.clear()
        val edge = CssLength.collapsedMargin(cm[0], cm[2])
        for (views in used) {
            val col = object : ExactStackColumn(ctx.context) {
                override fun reportsExactHeight(): Boolean = this@LayoutCardView.reportsExactHeight()
            }
            // Pinned slots ([PinnedSlot]) take no space: they go in with no size and no margins (so they attach and
            // detach with the column, and their visibility listener with them), and a slot's margins count only at
            // the edges, on the first and last card.
            val cards = views.filter { it !is PinnedSlot }
            val slotFirst = views.first() is PinnedSlot
            val slotLast = views.last() is PinnedSlot
            var k = -1
            for (v in views) {
                (v.parent as? ViewGroup)?.removeView(v)
                if (v is PinnedSlot) {
                    col.addView(v, ExactStackColumn.CardParams(MATCH_PARENT, 0))
                    continue
                }
                k++
                val topDp = when {
                    k > 0 -> CssLength.collapsedMargin(cm[2], cm[0]) - cm[2]
                    slotFirst -> edge
                    else -> cm[0]
                }
                val botDp = if (k == cards.lastIndex && slotLast) edge else cm[2]
                col.addView(v, ExactStackColumn.CardParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    topMargin = ctx.px(topDp)
                    bottomMargin = ctx.px(botDp)
                    exactTopMarginPx = topDp * ctx.dp
                    exactBottomMarginPx = botDp * ctx.dp
                })
            }
            tracks += col
            row.addView(col, LayoutParams(ctx.px(colW), WRAP_CONTENT))
        }
        placedCols = n
        placedAtCss = w
        columnCss = colW
        columnCardMargin = cm
        placedFor = null
        placeInColumns(box, widthPx)
    }

    /** Puts the columns side by side in the middle of [box], each as wide as its cards: their side margins are the same all the way down. */
    private fun placeInColumns(box: LayoutCells, widthPx: Int) {
        if (placedFor?.first == box) return
        val dp = ctx.dp.toDouble()
        val colPx = columnCss * dp
        val start = (box.right - box.left - tracks.size * colPx) / 2
        val edgeless = widthDp <= columnMaxCss
        // `:first-child` has no left margin and `:last-child` no right one, which a right-to-left page doesn't swap.
        box.place(this, widthPx, columnRow!!, tracks.mapIndexed { c, col ->
            LayoutCells.Cell(
                col, start + c * colPx, start + (c + 1) * colPx,
                if (edgeless && c == 0) 0.0 else columnCardMargin[3] * dp,
                if (edgeless && c == tracks.lastIndex) 0.0 else columnCardMargin[1] * dp,
            )
        })
        placedFor = box to emptyList()
    }

    /** Sizes the grid's tracks for [box] and puts every card in its own: the tracks, gaps and margins uncut. */
    private fun placeInTracks(template: String, box: LayoutCells, widthPx: Int) {
        // Percentages are of this grid's width (a card in a half-width column), not the display's.
        val w = box.widthCss(ctx.dp)
        val spec = if (w > 0f) LayoutCardTracks.parseColumns(template, w, gridGap, emFontDp) else emptyList()
        // Only the sizes change here; a track count that depends on the width (auto-fill) keeps its build.
        if (w <= 0f || spec.size != gridCols) return
        // The cards' min-content (px, with the frames round them), for the tracks whose minimum is `auto`.
        val autoMin = spec.any { it.autoMin }
        val mins = placed.map { (v, _, _) -> if (autoMin && v !is Space && v.visibility != View.GONE) CssMinContent.exactWidthPx(v) else 0f }
        if (placedFor == box to mins) return
        // A card's contribution to its tracks is its min-content plus its margins in them (CSS's outer size).
        val items = placed.indices.filter { mins[it] > 0 }
            .map { GridItem(placed[it].second, placed[it].third, mins[it] / ctx.dp + marginX) }
        val sizes = trackSizes(spec, gridGap, w, items)
        val dp = ctx.dp.toDouble()
        val starts = DoubleArray(sizes.size)
        for (i in 1 until sizes.size) starts[i] = starts[i - 1] + (sizes[i - 1] + gridGap) * dp
        for ((row, cells) in placed.filter { it.first.visibility != View.GONE }.groupBy { it.first.parent as? GridRow }) if (row != null) box.place(this, widthPx, row, cells.map { (v, first, span) ->
            val last = first + span - 1
            LayoutCells.Cell(v, starts[first], starts[last] + sizes[last] * dp, cardMargin[3] * dp, cardMargin[1] * dp)
        })
        placedFor = box to mins
    }

    /**
     * One grid track: a share of the free width ([fr]) or a fixed width in dp, at least [minDp] wide. [autoMin]: its
     * minimum is `auto` (a bare `1fr` is `minmax(auto, 1fr)`), so it never goes below the min-content of a card in it.
     * [maxDp]: a fixed maximum above the minimum (`minmax(100px, 300px)`, `minmax(auto, 200px)`), the track's growth
     * limit; [fixedDp] is then its minimum, and the track grows toward [maxDp] only as far as the free width allows.
     */
    data class Track(
        val fr: Float,
        val fixedDp: Float,
        val minDp: Float = 0f,
        val autoMin: Boolean = false,
        val maxDp: Float = 0f,
        val autoMax: Boolean = false,
    )

    /**
     * A card in the grid, for [trackSizes]: its first track and span, its min-content width, max-content width (for
     * `auto` tracks), and an explicit minimum width (CSS `min-width`; 0: auto), all in dp with its margins.
     */
    data class GridItem(
        val first: Int,
        val span: Int,
        val minContentDp: Float,
        val explicitMinDp: Float = 0f,
        val maxContentDp: Float = minContentDp,
    )

    private fun buildGrid(layout: JSONObject, gap: Float, widthDp: Int) {
        val template = layout.optString("grid-template-columns", "").ifEmpty { config.raw.optString("grid-template-columns", "") }
        val areasRaw = layout.text("grid-template-areas")
        val rowsRaw = layout.text("grid-template-rows")
        val parsedCols = parseColumns(template, widthDp, gap, emFontDp)
        val usesAreaGrid = areasRaw != null || rowsRaw != null ||
            parsedCols.any { it.autoMax } ||
            cards.any { !isBreak(it) && it.raw.optJSONObject("view_layout")?.text("grid-area") != null }
        if (usesAreaGrid) {
            percentTemplate = null
            gridGap = gap
            val gridView = LayoutCardAreaGrid(
                ctx = ctx,
                colTemplate = template,
                rowTemplate = rowsRaw.orEmpty(),
                areasRaw = areasRaw.orEmpty(),
                colGapDp = gap,
                rowGapDp = gridRowGap,
                emFontDp = emFontDp,
                cardMargin = cardMargin,
                exactEnabled = ::reportsExactHeight,
            )
            val colCount = maxOf(parsedCols.size, LayoutCardAreaGrid.parseAreas(areasRaw)?.firstOrNull()?.size ?: 0).coerceAtLeast(1)
            for (child in cards) if (!isBreak(child)) {
                val vl = child.raw.optJSONObject("view_layout")
                val areaRaw = vl?.text("grid-area")
                val start = startOf(child, colCount)
                val span = spanOf(child, colCount)
                gridView.addEntry(viewOf(child), areaRaw, start, span)
            }
            gridView.requestMinContentForAuto()
            areaGrid = gridView
            tracks += gridView
            addView(gridView, ExactStackColumn.CardParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        val tracksSpec = parsedCols.ifEmpty { listOf(Track(1f, 0f)) }
        val cols = tracksSpec.size
        // Every grid's cells get exact widths at measure time (CSS tracks, not weights shared after margins).
        percentTemplate = template.ifEmpty { "1fr" }
        gridGap = gap
        gridCols = cols
        gridTracks = tracksSpec
        gridCards = cards.filter { !isBreak(it) }.map { child ->
            val span = spanOf(child, cols)
            GridCard(viewOf(child), startOf(child, cols)?.coerceAtMost(cols - span), span)
        }
        dealGrid()
    }

    /**
     * Deals the grid's cards into its rows ([dealRows]). Again when one hides or shows, and only then: a card whose row
     * doesn't change stays in it, so what it's doing (a fade, a stream) goes on.
     */
    private fun dealGrid() {
        for (c in gridCards) c.dealt = c.view.visibility != View.GONE
        placedFor = null
        placed.clear()
        val rows = dealRows(gridCards, gridCols)
        // First out what isn't in its row any more, the free tracks' fillers too: what's left is in its order.
        for ((r, t) in tracks.withIndex()) for (i in t.childCount - 1 downTo 0) {
            val v = t.getChildAt(i)
            if (rows.getOrNull(r)?.none { it.card?.view === v } != false) t.removeViewAt(i)
        }
        while (tracks.size > rows.size) removeView(tracks.removeAt(tracks.lastIndex))
        for ((r, cells) in rows.withIndex()) {
            val row = tracks.getOrNull(r) ?: GridRow(ctx.context, (cardMargin[0] + cardMargin[2]) * ctx.dp, ::reportsExactHeight, cardMargin[0] * ctx.dp - ctx.px(cardMargin[0])).also {
                addView(it, ExactStackColumn.CardParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (r > 0) {
                        topMargin = ctx.px(gridRowGap)
                        exactTopMarginPx = gridRowGap * ctx.dp
                    }
                })
                tracks += it
            }
            for ((at, cell) in cells.withIndex()) {
                val view = cell.card?.view ?: Space(ctx.context)
                placed += Triple(view, cell.first, cell.span)
                val spanned = gridTracks.subList(cell.first, cell.first + cell.span)
                // A track whose minimum is `auto` is as wide as its cards' min-content at least: a card that can tell asks
                // for it now ([CssMinContent]).
                if (cell.card != null && spanned.any { it.autoMin }) CssMinContent.find(view)?.wantMinContent()
                if (view.parent === row) continue
                (view.parent as? ViewGroup)?.removeView(view)
                row.addView(view, at, cellParams(
                    spanned.sumOf { it.fixedDp.toDouble() }.toFloat() + gridGap * (cell.span - 1), spanned.sumOf { it.fr.toDouble() }.toFloat(),
                    if (cell.card == null) 1 else WRAP_CONTENT, cell.first == 0, gridGap,
                ))
            }
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (hasPercentOuterBox && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            applyOuterBox(MeasureSpec.getSize(widthMeasureSpec) / ctx.dp)
        }
        // The columns follow the sidebar as well (base-column-layout.ts); a grid doesn't. After this pass: it moves views.
        if (columnMode != null && ctx.scope.sidebar.dock() != dock) {
            dock = ctx.scope.sidebar.dock()
            ctx.main.post(::showAgain)
        }
        if (columnMode != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            placeColumns(MeasureSpec.getSize(widthMeasureSpec))
        }
        // A card that hid or showed: by CSS it takes no cell while hidden, and the ones after it move.
        if (percentTemplate != null && gridCards.any { it.dealt != (it.view.visibility != View.GONE) }) dealGrid()
        val template = percentTemplate
        if (template != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            placeInTracks(template, LayoutCells.of(this, width, outerPadLeftDp, outerPadRightDp), width)
        }
        val wantExact = reportsExactHeight()
        if (lastExactEnabled != null && lastExactEnabled != wantExact) {
            columnRow?.forceLayout()
            areaGrid?.forceLayout()
            for (t in tracks) t.forceLayout()
        }
        lastExactEnabled = wantExact
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun hasUnmodelledViewLayout(child: CardConfig): Boolean {
        val vl = child.raw.optJSONObject("view_layout") ?: return false
        for (k in vl.keys()) {
            if (k.startsWith("grid", ignoreCase = true) && !k.equals("grid-column", ignoreCase = true) && !k.equals("grid-area", ignoreCase = true)) return true
        }
        return false
    }

    private fun unwrapLayoutCard(view: View?): LayoutCardView? {
        var v = view
        while (v != null) {
            if (v is LayoutCardView) return v
            val g = v as? ViewGroup ?: return null
            if (g.childCount != 1) return null
            v = g.getChildAt(0)
        }
        return null
    }

    /** The 0-based column of an explicit `grid-column` start line, or null for automatic placement. */
    private fun startOf(child: CardConfig, cols: Int): Int? {
        val raw = child.raw.optJSONObject("view_layout")?.optString("grid-column", "").orEmpty().trim()
        val line = Regex("""^(\d+)\s*(?:/.*)?$""").find(raw)?.let { LayoutCardAreaGrid.gridLineNumber(it.groupValues[1]) } ?: return null
        return (line - 1).takeIf { it in 0 until cols }
    }

    private fun spanOf(child: CardConfig, cols: Int): Int {
        val raw = child.raw.optJSONObject("view_layout")?.optString("grid-column", "").orEmpty().trim()
        val span = Regex("""span\s+(\d+)""").find(raw)?.let { LayoutCardAreaGrid.gridLineNumber(it.groupValues[1]) }
            ?: Regex("""^(-?\d+)\s*/\s*(-?\d+)$""").find(raw)?.let { m ->
                val a = LayoutCardAreaGrid.gridLineNumber(m.groupValues[1])
                val b = LayoutCardAreaGrid.gridLineNumber(m.groupValues[2])
                val end = if (b < 0) cols + 2 + b else b
                (end - a).takeIf { it > 0 }
            }
            ?: 1
        return span.coerceIn(1, cols)
    }

    companion object {
        private val UNMODELLED_LAYOUT_KEYS = listOf(
            "height", "min-height", "max-height",
            "grid-auto-rows",
            "row-gap", "grid-row-gap",
        )
        private val PX_GAPS = Regex("""^\s*(?:0(?:\.0+)?(?:px)?|\d+(?:\.\d+)?px)(?:\s+(?:0(?:\.0+)?(?:px)?|\d+(?:\.\d+)?px))?\s*$""", RegexOption.IGNORE_CASE)

        /** CSS Grid Level 1 track sizing (§11.5–§11.8); implemented in [LayoutCardTracks]. */
        fun trackSizes(tracks: List<Track>, gap: Float, widthDp: Float, items: List<GridItem>): FloatArray =
            LayoutCardTracks.trackSizes(tracks, gap, widthDp, items)

        /** CSS `grid-template-columns` parsing; implemented in [LayoutCardTracks]. */
        fun parseColumns(template: String, widthDp: Int, gapDp: Float = 0f, emFontDp: Float = CssLength.HA_ROOT_FONT_PX): List<Track> =
            LayoutCardTracks.parseColumns(template, widthDp.toFloat(), gapDp, emFontDp)
    }
}

/**
 * Whether [c] shows now, by its `visibility` and a conditional's `conditions` (as VitroView's `shownNow`): a card
 * inside one that doesn't has no state object, which its masonry weight follows ([HaCardSize.of]).
 */
internal fun shownNow(ctx: VitroCardContext, c: CardConfig): Boolean = ctx.holds(c.visibility + c.conditionalConditions())

internal object LayoutCardSpec : CardSpec(
    type = "custom:layout-card",
    build = { layoutCardConfig(card).let { if (!it.raw.isNull("layout_type")) LayoutCardView(ctx, it, childBuilder) else MasonryLayoutCard(ctx, it, childBuilder) } },
)
