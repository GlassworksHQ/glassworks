/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.Space
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.CardRouter
import dev.glassworks.engine.vitro.model.HaCardSize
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

    /** Each built row (grid) or column (horizontal / vertical layouts), for tests. */
    val tracks = ArrayList<LinearLayout>()

    /** The 2D grid child when this layout-card uses `grid-template-areas`, `grid-template-rows`, `grid-area`, or `auto` columns. */
    internal var areaGrid: LayoutCardAreaGrid? = null
        private set

    /** The placed card views of this layout-card (whether in [areaGrid] or [tracks]), for parity dumps. */
    internal fun slotViews(): List<View> =
        areaGrid?.let { g -> (0 until g.childCount).map(g::getChildAt) }
            ?: tracks.flatMap { t -> (0 until t.childCount).map(t::getChildAt) }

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
    ) : ExactRow(context, stretchToTallest = true) {
        // CSS `overflow: visible`: a track wider than the grid (a `1fr` column holding a card's min-content) paints past it.
        init { clipChildren = false; clipToPadding = false }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            super.onLayout(changed, l, t, r, b)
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
     * A grid whose tracks have percentages: its template, gap, each placed view (a card or a filler) with its first
     * track and span, and the width (dp) the fixed sizes were last resolved at. The build only knows the display's
     * width; [onMeasure] resolves the percentages again against the grid's own.
     */
    private var percentTemplate: String? = null
    private var gridGap = 0f
    private var gridRowGap = 0f
    private var gridCols = 0
    private val placed = ArrayList<Triple<View, Int, Int>>()
    /** The grid width (dp) and the cards' min-content widths the track sizes were last resolved at. */
    private var resolvedFor: Pair<Int, List<Int>>? = null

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
    private var placedAtPx = -1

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
        val layout = layoutCardLayout(config.raw)
        val gap = parseGap(layout) ?: ctx.theme.cardGapDp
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
                // Fractional card top margin isn't carried into a GridRow child's originFractionY (L4).
                if (ExactOrigin.fraction(cardMargin[0] * ctx.dp.toDouble()) != 0f) exactModelled = false
                grid = layout
                place = {
                    val now = layoutCardGridNow(ctx, layout).also { gridPlaced = it }
                    val gapNow = now.text("grid-gap") ?: now.text("gap")
                    gridRowGap = parseGap(now, emFontDp) ?: 0f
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
                    resolvedFor = null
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
                }.apply { gravity = Gravity.CENTER_HORIZONTAL; clipChildren = false; clipToPadding = false }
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
        // Its height is exact but with a `%` above or below, or a margin more negative than the padding inside it (#4023).
        if (listOfNotNull(outerMarginBox, outerPaddingBox).any { it.hasVerticalPercent } || outerPadTopDp < 0f || outerPadBottomDp < 0f) exactModelled = false
        setPadding(ctx.px(m[3] + p[3]), ctx.px(outerPadTopDp), ctx.px(m[1] + p[1]), ctx.px(outerPadBottomDp))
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
        val w = widthPx / ctx.dp
        val most = maxCols ?: if (ctx.scope.sidebar.open()) 3 else 4
        val n = floor(w / columnWidthDp).toInt().coerceAtMost(most).coerceAtLeast(1)
        if (n == placedCols && widthPx == placedAtPx) return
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
                val sizes = CardStates(ctx.store)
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
        val inner = w - (paddingLeft + paddingRight) / ctx.dp
        val colW = (inner / used.size.coerceAtLeast(1)).coerceIn(columnWidthDp, columnMaxDp)
        val cm = columnMarginBox?.toDp(percentBasisDp = colW, emFontDp = emFontDp) ?: columnMargin
        row.removeAllViews()
        tracks.clear()
        val edge = CssLength.collapsedMargin(cm[0], cm[2])
        val edgeless = widthDp <= columnMaxCss
        for ((c, views) in used.withIndex()) {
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
                    leftMargin = if (edgeless && c == 0) 0 else ctx.px(cm[3])
                    rightMargin = if (edgeless && c == used.lastIndex) 0 else ctx.px(cm[1])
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
        placedAtPx = widthPx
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
            addView(gridView, ExactStackColumn.CardParams(MATCH_PARENT, WRAP_CONTENT))
            return
        }
        val tracksSpec = parsedCols.ifEmpty { listOf(Track(1f, 0f)) }
        val cols = tracksSpec.size
        // Every grid's cells get exact widths at measure time (CSS tracks, not weights shared after margins).
        percentTemplate = template.ifEmpty { "1fr" }
        gridGap = gap
        gridCols = cols
        var row: LinearLayout? = null
        var used = 0
        fun closeRow() {
            val r = row ?: return
            if (used < cols) {
                val rest = tracksSpec.subList(used, cols)
                // The rest's own gutters too, so the weighted columns keep their widths on a short row.
                val filler = Space(ctx.context)
                r.addView(filler, cellParams(rest.sumOf { it.fixedDp.toDouble() }.toFloat() + gap * (rest.size - 1), rest.sumOf { it.fr.toDouble() }.toFloat(), 1, false, gap))
                placed += Triple(filler, used, cols - used)
            }
            row = null
        }
        for (child in cards) if (!isBreak(child)) {
            val span = spanOf(child, cols)
            // An explicit start line (`grid-column: 3 / 4`, `3 / span 2`, `3`) puts the card in that column.
            val start = startOf(child, cols)?.coerceAtMost(cols - span)
            if (row == null || used + span > cols || (start != null && start < used)) {
                closeRow()
                row = GridRow(ctx.context, (cardMargin[0] + cardMargin[2]) * ctx.dp, ::reportsExactHeight)
                addView(row, ExactStackColumn.CardParams(MATCH_PARENT, WRAP_CONTENT).apply {
                    if (tracks.isNotEmpty()) {
                        topMargin = ctx.px(gridRowGap)
                        exactTopMarginPx = gridRowGap * ctx.dp
                    }
                })
                tracks += row!!
                used = 0
            }
            if (start != null && start > used) {
                val skipped = tracksSpec.subList(used, start)
                val filler = Space(ctx.context)
                placed += Triple(filler, used, start - used)
                row!!.addView(filler, cellParams(
                    skipped.sumOf { it.fixedDp.toDouble() }.toFloat() + gap * (skipped.size - 1),
                    skipped.sumOf { it.fr.toDouble() }.toFloat(), 1, used == 0, gap,
                ))
                used = start
            }
            val spanned = tracksSpec.subList(used, used + span)
            val fixed = spanned.sumOf { it.fixedDp.toDouble() }.toFloat() + gap * (span - 1)
            val weight = spanned.sumOf { it.fr.toDouble() }.toFloat()
            val view = viewOf(child).also { (it.parent as? ViewGroup)?.removeView(it) }
            // A track whose minimum is `auto` is as wide as its cards' min-content at least: a card that can tell asks
            // for it now ([CssMinContent]).
            if (spanned.any { it.autoMin }) CssMinContent.find(view)?.wantMinContent()
            placed += Triple(view, used, span)
            row!!.addView(view, cellParams(fixed, weight, WRAP_CONTENT, used == 0, gap))
            used += span
        }
        closeRow()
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
        val template = percentTemplate
        if (template != null && MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            // Percentages are of this grid's width (a card in a half-width column), not the display's.
            val w = ((MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight) / ctx.dp).toInt()
            val spec = if (w > 0) parseColumns(template, w, gridGap, emFontDp) else emptyList()
            // Only the sizes change here; a track count that depends on the width (auto-fill) keeps its build.
            if (w > 0 && spec.size == gridCols) {
                // The cards' min-content (px, with the frames round them), for the tracks whose minimum is `auto`.
                val autoMin = spec.any { it.autoMin }
                val mins = placed.map { (v, _, _) -> if (autoMin && v !is Space) CssMinContent.widthPx(v) else 0 }
                if (resolvedFor != (w to mins)) {
                    // A card's contribution to its tracks is its min-content plus its margins in them (CSS's outer size).
                    val items = placed.indices.filter { mins[it] > 0 }
                        .map { GridItem(placed[it].second, placed[it].third, mins[it] / ctx.dp + marginX) }
                    val sizes = trackSizes(spec, gridGap, w.toFloat(), items)
                    for ((v, first, span) in placed) {
                        var dp = gridGap * (span - 1) - marginX
                        for (i in first until first + span) dp += sizes[i]
                        (v.layoutParams as? LayoutParams)?.apply {
                            width = ctx.px(dp.coerceAtLeast(0f))
                            weight = 0f
                        }
                    }
                    resolvedFor = w to mins
                }
            }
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
        val line = Regex("""^(\d+)\s*(?:/.*)?$""").find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return (line - 1).takeIf { it in 0 until cols }
    }

    private fun spanOf(child: CardConfig, cols: Int): Int {
        val raw = child.raw.optJSONObject("view_layout")?.optString("grid-column", "").orEmpty().trim()
        val span = Regex("""span\s+(\d+)""").find(raw)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""^(-?\d+)\s*/\s*(-?\d+)$""").find(raw)?.let { m ->
                val a = m.groupValues[1].toInt()
                val b = m.groupValues[2].toInt()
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

        /**
         * The column widths (dp) of a grid [widthDp] wide with [tracks] and [gap], as CSS Grid sizes them
         * (css-grid-1 §11.5–§11.8). A fixed track takes its size. A flexible one (`fr`) starts at its minimum: a
         * fixed one (`minmax(200px, 1fr)`), or for an `auto` minimum ([Track.autoMin]: a bare `1fr`) the largest
         * minimum contribution of the cards in it ([items]). An `auto` track ([Track.autoMax]) starts at its items'
         * min-content, grows toward its items' max-content ([GridItem.maxContentDp]) in §11.6, and shares any leftover
         * free space equally in §11.8 when no flexible (`fr`) track exists.
         */
        fun trackSizes(tracks: List<Track>, gap: Float, widthDp: Float, items: List<GridItem>): FloatArray {
            val n = tracks.size
            val base = FloatArray(n) { if (tracks[it].fr > 0f) tracks[it].minDp else tracks[it].fixedDp }
            fun grows(i: Int) = tracks[i].fr > 0f && tracks[i].autoMin
            for (item in items) {
                // An explicit minimum replaces the automatic one (min-width isn't auto).
                val min = if (item.explicitMinDp > 0f) item.explicitMinDp else item.minContentDp
                if (item.span != 1 || item.first >= n) continue
                val t = tracks[item.first]
                if (grows(item.first) || t.autoMax) base[item.first] = maxOf(base[item.first], min)
                // `minmax(auto, 200px)`: the automatic minimum is clamped by the fixed maximum.
                else if (t.autoMin && t.maxDp > 0f) base[item.first] = maxOf(base[item.first], minOf(min, t.maxDp))
            }
            // §11.5 step 3: a card spanning tracks with no flexible one raises the base sizes of those with an `auto`
            // minimum, by span (fewest first). Its automatic minimum is clamped to the sum of the tracks' fixed maxima
            // (§6.6) when every spanned track has one; what the tracks lack goes to them equally.
            fun fixedMax(i: Int) = if (tracks[i].maxDp > 0f) tracks[i].maxDp else tracks[i].fixedDp
            val spanNoFr = items.filter { it.span > 1 && it.first + it.span <= n }.sortedBy { it.span }
            for (item in spanNoFr) {
                val spanned = item.first until item.first + item.span
                if (spanned.any { tracks[it].fr > 0f }) continue
                val auto = spanned.filter { tracks[it].autoMin && (tracks[it].maxDp > 0f || tracks[it].autoMax) }
                if (auto.isEmpty()) continue
                val gaps = gap * (item.span - 1)
                val allBounded = spanned.all { !tracks[it].autoMax }
                val min = if (item.explicitMinDp > 0f) item.explicitMinDp
                    else if (allBounded) minOf(item.minContentDp, spanned.sumOf { fixedMax(it).toDouble() }.toFloat() + gaps)
                    else item.minContentDp
                var lack = min - (spanned.sumOf { base[it].toDouble() }.toFloat() + gaps)
                while (lack > 1e-3f) {
                    val open = auto.filter { !tracks[it].autoMax && base[it] < tracks[it].maxDp }.ifEmpty { auto }
                    val share = lack / open.size
                    for (i in open) {
                        val add = if (!tracks[i].autoMax && base[i] < tracks[i].maxDp) minOf(share, tracks[i].maxDp - base[i]) else share
                        base[i] += add
                        lack -= add
                    }
                }
            }
            for (item in items) {
                val first = item.first
                val span = item.span
                if (span < 2 || first + span > n || item.explicitMinDp <= 0f) continue
                val flex = (first until first + span).filter(::grows)
                val lack = item.explicitMinDp - ((first until first + span).sumOf { base[it].toDouble() }.toFloat() + gap * (span - 1))
                if (flex.isEmpty() || lack <= 0f) continue
                val factors = flex.sumOf { tracks[it].fr.toDouble() }.toFloat()
                for (i in flex) base[i] += lack * tracks[i].fr / factors
            }
            val space = widthDp - gap * (n - 1)
            // §11.5 growth limits: fixed maxDp, or max-content for `auto` tracks.
            val limit = FloatArray(n) { if (tracks[it].fr == 0f && tracks[it].maxDp > 0f) maxOf(base[it], tracks[it].maxDp) else base[it] }
            for (item in items) {
                if (item.span != 1 || item.first >= n || !tracks[item.first].autoMax) continue
                val maxC = maxOf(item.maxContentDp, if (item.explicitMinDp > 0f) item.explicitMinDp else item.minContentDp)
                limit[item.first] = maxOf(limit[item.first], maxC)
            }
            for (item in spanNoFr) {
                val spanned = item.first until item.first + item.span
                if (spanned.any { tracks[it].fr > 0f }) continue
                val auto = spanned.filter { tracks[it].autoMax }
                if (auto.isEmpty()) continue
                val maxC = maxOf(item.maxContentDp, if (item.explicitMinDp > 0f) item.explicitMinDp else item.minContentDp)
                val lack = maxC - (spanned.sumOf { limit[it].toDouble() }.toFloat() + gap * (item.span - 1))
                if (lack > 1e-3f) {
                    val share = lack / auto.size
                    for (i in auto) limit[i] += share
                }
            }
            // §11.6: the free width goes equally to the tracks below their growth limits, each frozen at its limit.
            var free = space - base.sum()
            while (free > 1e-3f) {
                val open = (0 until n).filter { base[it] < limit[it] }
                if (open.isEmpty()) break
                val share = free / open.size
                for (i in open) {
                    val add = minOf(share, limit[i] - base[i])
                    base[i] += add
                    free -= add
                }
            }
            val flexible = BooleanArray(n) { tracks[it].fr > 0f }
            var fr = 0f
            while (flexible.any { it }) {
                val leftover = space - (0 until n).filter { !flexible[it] }.sumOf { base[it].toDouble() }.toFloat()
                val factors = (0 until n).filter { flexible[it] }.sumOf { tracks[it].fr.toDouble() }.toFloat().coerceAtLeast(1f)
                fr = leftover / factors
                val tooSmall = (0 until n).filter { flexible[it] && fr * tracks[it].fr < base[it] }
                if (tooSmall.isEmpty()) break
                tooSmall.forEach { flexible[it] = false }
            }
            val out = FloatArray(n) { if (flexible[it]) maxOf(base[it], fr * tracks[it].fr) else base[it] }
            // §11.8: stretch `auto` tracks equally to fill remaining free space when no flexible track took it.
            if (tracks.none { it.fr > 0f }) {
                val autoTracks = (0 until n).filter { tracks[it].autoMax }
                val extra = space - out.sum()
                if (autoTracks.isNotEmpty() && extra > 1e-3f) {
                    val add = extra / autoTracks.size
                    for (i in autoTracks) out[i] += add
                }
            }
            return out
        }

        /** CSS `grid-template-columns` as tracks: `1fr 2fr`, `200px 1fr`, `auto`, `repeat(3, 1fr)`, `repeat(auto-fill, minmax(200px, 1fr))`. */
        fun parseColumns(template: String, widthDp: Int, gapDp: Float = 0f, emFontDp: Float = CssLength.HA_ROOT_FONT_PX): List<Track> {
            val out = ArrayList<Track>()
            for (tok in splitTop(template.trim())) {
                val repeat = Regex("""^repeat\(\s*([^,]+)\s*,\s*(.+)\)$""").find(tok)
                if (repeat != null) {
                    val count = repeat.groupValues[1].trim()
                    val inner = splitTop(repeat.groupValues[2].trim()).map { parseTrack(it, widthDp, emFontDp) }
                    val n = count.toIntOrNull() ?: run {
                        // auto-fill / auto-fit: as many repetitions as fit with the gutters between them, each track
                        // at its maximum where that's a fixed size and at its minimum otherwise (css-grid-1 §7.2.3.2:
                        // n x size + (n - 1) x gap at most the width).
                        val minDp = inner.sumOf { t -> (t.maxDp.takeIf { it > 0f } ?: t.minDp.takeIf { it > 0f } ?: t.fixedDp.takeIf { it > 0f } ?: 100f).toDouble() } +
                            gapDp * (inner.size - 1)
                        ((widthDp + gapDp) / (minDp + gapDp)).toInt().coerceAtLeast(1)
                    }
                    repeat(n.coerceIn(1, 24)) { out += inner }
                } else {
                    out += parseTrack(tok, widthDp, emFontDp)
                }
            }
            return out
        }

        /** One track; a percentage is of the grid's width ([widthDp]), a fixed size like `px`, never a share. */
        private fun parseTrack(tok: String, widthDp: Int, emFontDp: Float): Track {
            Regex("""^minmax\(\s*([^,]+)\s*,\s*(.+)\)$""").find(tok)?.let { m ->
                val lo = parseTrack(m.groupValues[1].trim(), widthDp, emFontDp)
                val hi = parseTrack(m.groupValues[2].trim(), widthDp, emFontDp)
                // A flexible maximum shares the free space above the minimum; a fixed one (`50%`, `200px`) is the
                // track's growth limit: it starts at its minimum and grows toward the maximum as the width allows.
                return when {
                    // `minmax(auto, 1fr)` keeps the auto minimum; `minmax(0, 1fr)` and `minmax(200px, 1fr)` a fixed one.
                    hi.fr > 0f -> Track(hi.fr, 0f, lo.fixedDp, autoMin = lo.autoMin)
                    // `minmax(auto, 200px)`: the cards' min-content (clamped to 200) up to 200.
                    hi.fixedDp > 0f && lo.autoMin -> Track(0f, 0f, autoMin = true, maxDp = hi.fixedDp)
                    // An inverted pair (`minmax(300px, 100px)`) is fixed at its minimum: CSS treats a maximum below
                    // the minimum as the minimum.
                    hi.fixedDp > lo.fixedDp -> Track(0f, lo.fixedDp, maxDp = hi.fixedDp)
                    hi.fixedDp > 0f -> Track(0f, lo.fixedDp)
                    else -> lo
                }
            }
            if (tok.equals("auto", ignoreCase = true)) return Track(0f, 0f, autoMin = true, autoMax = true)
            // A bare `1fr` is `minmax(auto, 1fr)` (css-grid-1 §7.2.4): its minimum is the cards' min-content.
            val fr = Regex("""^(\d+(?:\.\d+)?)fr$""").find(tok)?.groupValues?.get(1)?.toFloatOrNull()
            if (fr != null) return Track(fr, 0f, autoMin = true)
            // A unitless 0 is a length: `minmax(0, 1fr)`'s fixed minimum.
            if (Regex("""^0(?:\.0+)?$""").matches(tok)) return Track(0f, 0f)
            val px = Regex("""^(\d+(?:\.\d+)?)px$""").find(tok)?.groupValues?.get(1)?.toFloatOrNull()
            if (px != null) return Track(0f, px)
            val em = Regex("""^(\d+(?:\.\d+)?)em$""").find(tok)?.groupValues?.get(1)?.toFloatOrNull()
            if (em != null) return Track(0f, em * emFontDp)
            val pct = Regex("""^(\d+(?:\.\d+)?)%$""").find(tok)?.groupValues?.get(1)?.toFloatOrNull()
            if (pct != null) return Track(0f, widthDp * pct / 100f)
            return Track(1f, 0f, autoMin = true) // min-content, …
        }

        /** Splits on whitespace (and top-level commas inside `repeat`) outside parentheses. */
        private fun splitTop(s: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var depth = 0
            for (c in s) {
                when {
                    c == '(' -> { depth++; cur.append(c) }
                    c == ')' -> { depth--; cur.append(c) }
                    (c.isWhitespace() || c == ',') && depth == 0 -> { if (cur.isNotEmpty()) { out += cur.toString(); cur.clear() } }
                    else -> cur.append(c)
                }
            }
            if (cur.isNotEmpty()) out += cur.toString()
            return out
        }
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
