/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.ViewConfig
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.max
import kotlin.math.min

/**
 * HA's masonry view (`hui-masonry-view.ts`, frontend 20261125.1: 2026.12 reuses its columns, the placement is 2026.11's), the parts that decide where each card goes:
 * - **Columns:** one per `(min-width: 300px)`, `600`, `900` and `1200` query the screen matches, at least one (an
 *   expanded dock takes one column away), and never more than there are cards. `max_columns` is a sections
 *   view option: the masonry view doesn't read it.
 * - **Placement:** card by card, into the first column whose `getCardSize` total is under 5, else the smallest one
 *   ([HaCardSize]). Columns left empty are dropped, so a few small cards share one column.
 */
object HaMasonry {
    /** The column count for a view [widthDp] wide. */
    fun columns(widthDp: Int): Int = max(1, listOf(300, 600, 900, 1200).count { widthDp >= it })

    /** As many as cards can use at [widthDp]: an open sidebar takes one ([docked]). */
    fun available(widthDp: Int, docked: Boolean): Int = max(1, columns(widthDp) - if (docked) 1 else 0)

    /**
     * Each card's column (an index into the columns that keep a card), and how many columns that is, by each card's
     * settled size ([HaCardSize]; [shown]: whether a card shows now, which decides whether the cards inside it have
     * their state).
     */
    fun place(
        cards: List<CardConfig>, widthDp: Int, state: (CardConfig) -> EntityState? = { null },
        docked: Boolean = false, sizesOut: DoubleArray? = null, shown: (CardConfig) -> Boolean = { true },
    ): Pair<IntArray, Int> {
        val n = min(available(widthDp, docked), cards.size)
        if (n == 0) return IntArray(0) to 0
        val sizes = DoubleArray(n)
        val raw = IntArray(cards.size)
        cards.forEachIndexed { i, c ->
            var pick = 0
            for (k in 0 until n) {
                if (sizes[k] < 5) { pick = k; break }
                if (sizes[k] < sizes[pick]) pick = k
            }
            val size = HaCardSize.of(c, shown, state)
            sizesOut?.set(i, size)
            sizes[pick] += size
            raw[i] = pick
        }
        // Empty columns go; the rest keep their order.
        val used = raw.distinct().sorted()
        val remap = used.withIndex().associate { (newIndex, old) -> old to newIndex }
        return IntArray(cards.size) { remap.getValue(raw[it]) } to used.size
    }
}

/**
 * HA's cards whose own `ha-card` style is `height: 100%` (frontend 20261125.1: each card module's styles, the tile's in
 * `tile-card-style.ts`; the sensor card extends the entity card's). The flow cards (`energy-sankey`, `power-sankey`) are only
 * in a grid or a panel, 400 or 500 px elsewhere; a custom card's is its own and unknown, so it keeps its height. These cards
 * also fill a panel view ([fillsPanel]). A card pinned with card-mod's `position: fixed` resolves that
 * 100% against the viewport ([pinnedLayoutParams]). Each type's spec says it (CardSpec.fullHeight); this
 * set of them is what the tests ask.
 */
internal val HA_CARD_FULL_HEIGHT: Set<String> by lazy {
    CardSpecs.types.filterTo(HashSet()) { CardSpecs[it]?.fullHeight == true }
}

/**
 * The masonry view's `#columns`: a row of `flex: 1 0 0` columns, centered, each at most [maxColumnPx] wide: 500 px,
 * or 600 on a page under 600 px, which it asks at each measure.
 *
 * A column can be a fraction of a device px wide: 352.33 in a page 1069 px wide with three. Each one's edges are rounded where
 * they fall, as GeckoView paints them, and its cards are told the exact width ([CarrierParams], as a horizontal stack's
 * are): the height of a button, a gauge or a picture follows from it (#4446).
 */
internal class MasonryColumnsLayout(context: Context, private val maxColumnPx: () -> Int) : LinearLayout(context) {
    init {
        orientation = HORIZONTAL
        gravity = android.view.Gravity.CENTER_HORIZONTAL
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        placed = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED && childCount > 0
        if (placed) {
            // `.column:not(:has(> *:not([hidden]))) { flex-grow: 0 }`: a column whose cards are all hidden takes no
            // room, and the others share it; a card shown again (a visibility change lays this out again) brings its
            // column back.
            fun hasShown(c: View) = c is ViewGroup && (0 until c.childCount).any { c.getChildAt(it).visibility != GONE }
            val shown = (0 until childCount).count { hasShown(getChildAt(it)) }
            val size = MeasureSpec.getSize(widthMeasureSpec)
            // The page's own width is whole px; a masonry card's in a section can be a fraction ([ExactOrigin.exactWidthOf]).
            val known = ExactOrigin.exactWidthOf(this, size)?.takeIf { ExactOrigin.knowsWidth(this) }
            val inner = ExactOrigin.whole((known?.toDouble() ?: size.toDouble()) - paddingLeft - paddingRight).coerceAtLeast(0.0)
            val w = if (shown == 0) 0.0 else min(maxColumnPx().toDouble(), inner / shown)
            // In a parent that wraps it, it's no wider than its columns, and they start at its padding.
            val spare = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) (inner - w * shown) / 2 else 0.0
            // Walk physical edges left to right. Mirroring rounded columns would give the
            // spare pixel to the wrong card and leave its children with the wrong origin.
            val rtl = pageRtl(this)
            var at = ExactOrigin.of(this) + paddingLeft + spare
            for (slot in 0 until childCount) {
                val i = if (rtl) childCount - 1 - slot else slot
                val c = getChildAt(i)
                val lp = c.layoutParams as CarrierParams
                val mine = if (hasShown(c)) w else 0.0
                val left = ExactOrigin.roundHalfUp(at)
                val want = ExactOrigin.roundHalfUp(at + mine) - left
                if (lp.width != want || lp.weight != 0f) { lp.width = want; lp.weight = 0f }
                ExactOrigin.give(c, ExactOrigin.fraction(at), mine.toFloat(), widthKnown = true)
                lefts[i] = left
                at += mine
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Each column's left edge, px from the row's, as of the last measure, if that [placed] them: a width was offered. */
    private var lefts = IntArray(0)
    private var placed = false

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        if (lefts.size < childCount) lefts = lefts.copyOf(childCount)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (!placed) return
        for (i in 0 until childCount) getChildAt(i).let { if (it.left != lefts[i]) it.offsetLeftAndRight(lefts[i] - it.left) }
    }

    override fun generateDefaultLayoutParams() = CarrierParams(0, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?) = if (p is LayoutParams) CarrierParams(p) else CarrierParams(p ?: generateDefaultLayoutParams())
    override fun checkLayoutParams(p: ViewGroup.LayoutParams?) = p is CarrierParams
}

/**
 * HA's sidebar view (`hui-sidebar-view.ts`): from 760 px up, `#main` (`flex-grow: 2`, at most 1620 px) and `#sidebar`
 * (`flex-grow: 1; flex-shrink: 0`, at most 380 px) side by side, centered; each starts at its content's width (CSS's
 * `flex-basis: auto`, the widest a card's content asks for), and the free room is shared 2 : 1, or taken from the
 * main column when there's too little. Narrower, one column with every card in config order.
 */
internal class SidebarColumnsLayout(context: Context, private val main: View, private val sidebar: View) : ViewGroup(context) {
    /** The two columns' left edges, px from this view's, as of the last measure. */
    private val lefts = IntArray(2)

    init {
        addView(main)
        addView(sidebar)
    }

    /**
     * The two widths for [inner] px of room: CSS flexbox with these two items ([widths] is pure for tests). Each
     * column's content width is what it takes when it may take all of [inner] (CSS's max-content, capped at the room:
     * past it, the flexbox ends the same way).
     */
    private fun split(inner: Int): Pair<Double, Double> {
        val room = MeasureSpec.makeMeasureSpec(inner, MeasureSpec.AT_MOST)
        val anyH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        main.measure(room, anyH)
        sidebar.measure(room, anyH)
        val dp = resources.displayMetrics.density.toDouble()
        return widths(inner.toDouble(), main.measuredWidth.toDouble(), sidebar.measuredWidth.toDouble(), 1620 * dp, 380 * dp)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val total = MeasureSpec.getSize(widthMeasureSpec)
        val inner = (total - paddingLeft - paddingRight).coerceAtLeast(0)
        val (m, s) = split(inner)
        // `justify-content: center`.
        val from = paddingLeft + ((inner - m - s) / 2).coerceAtLeast(0.0)
        val rtl = pageRtl(this)
        val edges = doubleArrayOf(from, from + (if (rtl) s else m), from + m + s)
        // A column its cards' own widths decide is only known in whole px; the usual one, with the side at its 380 px, is known.
        val known = s == 380.0 * resources.displayMetrics.density
        val anyH = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for ((i, column) in listOf(main, sidebar).withIndex()) {
            val slot = if (rtl) 1 - i else i
            val start = edges[slot]
            val stop = edges[slot + 1]
            val left = ExactOrigin.roundHalfUp(start)
            lefts[i] = left
            ExactOrigin.give(column, ExactOrigin.fraction(start), if (known) (stop - start).toFloat() else Float.NaN, known)
            column.measure(MeasureSpec.makeMeasureSpec(ExactOrigin.roundHalfUp(stop) - left, MeasureSpec.EXACTLY), anyH)
        }
        setMeasuredDimension(total, paddingTop + paddingBottom + max(main.measuredHeight, sidebar.measuredHeight))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for ((i, column) in listOf(main, sidebar).withIndex()) {
            column.layout(lefts[i], paddingTop, lefts[i] + column.measuredWidth, paddingTop + column.measuredHeight)
        }
    }

    override fun generateDefaultLayoutParams() = CarrierParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: LayoutParams) = CarrierParams(p)
    override fun checkLayoutParams(p: LayoutParams?) = p is CarrierParams

    companion object {
        /**
         * Flexbox for `#main` (grow 2, shrink 1, `min-width: 0`) and `#sidebar` (grow 1, shrink 0) in [inner] px, from
         * their content widths and maximums: (main, sidebar).
         */
        fun widths(inner: Double, mainContent: Double, sideContent: Double, maxMain: Double, maxSide: Double): Pair<Double, Double> {
            // Hypothetical sizes: the bases clamped by max-width.
            var m = min(mainContent, maxMain)
            var s = min(sideContent, maxSide)
            val free = inner - m - s
            if (free >= 0) {
                // Grow 2 : 1, a frozen item's share going to the other.
                var mg = m + free * 2 / 3
                var sg = s + free / 3
                if (sg > maxSide) { mg += sg - maxSide; sg = maxSide }
                if (mg > maxMain) { sg = min(maxSide, sg + (mg - maxMain)); mg = maxMain }
                m = mg
                s = sg
            } else {
                // Only the main column shrinks (`flex-shrink: 0` on the sidebar), down to 0.
                m = max(0.0, m + free)
            }
            return m to s
        }
    }
}

/** HA's sidebar view under 760 px: one column, every card in config order (the parity harness finds it by class). */
internal class SidebarStackLayout(context: Context) : LinearLayout(context) {
    init {
        orientation = VERTICAL
    }

    // The one column is as wide as the page leaves it, and says so to its cards.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) for (i in 0 until childCount) {
            ExactOrigin.give(getChildAt(i), 0f, (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).toFloat(), widthKnown = true)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun generateDefaultLayoutParams() = CarrierParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?) = if (p is LayoutParams) CarrierParams(p) else CarrierParams(p ?: generateDefaultLayoutParams())
    override fun checkLayoutParams(p: ViewGroup.LayoutParams?) = p is CarrierParams
}

/**
 * A masonry or sidebar column: the cards in order, their block margins collapsing as CSS collapses them. The first card
 * it shows gets [firstTopPx] above it, every later shown one [restTopPx] (the bottom margin above already spaces it);
 * a hidden card (GONE) takes no margin, so the card after it can be the first.
 *
 * A column never limits its cards' heights: in HA each card is a block as tall as its content, and the column as tall
 * as its cards. The view's scroller fills the screen (`fillViewport`), so a short view hands the row an exact height,
 * and a column measured within it would hand each card the room left (`AT_MOST`): a card whose background matches its
 * parent (media control's) would stretch to the bottom of the screen and push the cards under it out. The column
 * measures its cards unbounded instead.
 */
internal class CardColumn(context: Context, private val firstTopPx: Int, private val restTopPx: Int) : LinearLayout(context), CullableContainer, HandsOnOriginY {
    /** A card's params: they carry its exact-top fraction ([ExactOrigin.ofY]) in masonry and sidebar columns (#3444). */
    class CardParams : LinearLayout.LayoutParams, ExactOrigin.CarrierY {
        override var originFractionY = 0f
        internal var remeasureY = false

        /** It was expected to report its exact height ([ExactHeight.expected]) and didn't, as of its last measure. */
        internal var notExact = false

        /** One measure through its layout only. A same-height remeasure can change either fraction. */
        private var measuredChild: View? = null
        private var exactAt = -1
        private var mainAt = -1
        private var exact = Double.NaN
        private var main = 0

        fun forgetHeights() {
            measuredChild = null
            exactAt = -1
            mainAt = -1
        }

        /** Two children can have the very same layout params and whole-pixel height. */
        private fun forChild(child: View) {
            if (measuredChild === child) return
            forgetHeights()
            measuredChild = child
        }

        fun exactHeight(child: View): Double {
            forChild(child)
            val h = child.measuredHeight
            if (exactAt != h) {
                exact = ExactHeight.of(child, h)
                exactAt = h
            }
            return exact
        }

        fun mainHeight(child: View): Int {
            forChild(child)
            val h = child.measuredHeight
            if (mainAt != h) {
                main = ExactHeight.mainOf(child, h)
                mainAt = h
            }
            return main
        }

        constructor(source: ViewGroup.LayoutParams) : super(source)
        constructor(source: LinearLayout.LayoutParams) : super(source)
    }

    init {
        orientation = VERTICAL
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is CardParams
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): LayoutParams = when (p) {
        is LinearLayout.LayoutParams -> CardParams(p)
        null -> CardParams(generateDefaultLayoutParams())
        else -> CardParams(p)
    }

    /** The view's culling ([ViewportCull]), once it found this column; null: every card drawn. */
    override var cull: ViewportCull.Column? = null

    override var fractionOnly = false
    private var settlingY = false
    private val layOutAgainY = ArrayList<View>()

    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        val lp = child.layoutParams as? CardParams
        if (settlingY) {
            if (lp == null || !lp.remeasureY) return
            lp.remeasureY = false
            lp.forgetHeights()
        } else if (fractionOnly && !readsFractionInMeasure(child)) {
            if (child.isLayoutRequested && child.isLaidOut && child !in layOutAgainY) layOutAgainY += child
            return
        }
        if (settlingY) return super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
        // The cards over it are measured: it's told where it starts before its own measure, and needs no second one.
        val expected = exactRun && ExactHeight.expected(child)
        if (lp != null && tells) placeFirst(child, lp, exact = expected && !lp.notExact)
        super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
        val exact = if (expected) lp?.exactHeight(child) ?: ExactHeight.of(child, child.measuredHeight) else Double.NaN
        if (expected) lp?.notExact = exact.isNaN()
        if (exact.isNaN()) exactRun = false else exactExtra += exact - child.measuredHeight
    }

    /** What the cards measured so far in this pass are taller by than their whole px, while each reports its exact height. */
    private var exactExtra = 0.0
    private var exactRun = false

    /** Whether this pass tells each card where it starts before it's measured. */
    private var tells = false

    /** As [ExactHeight.giveFractionsY] has it after the measure: a card that isn't [exact] itself starts at a whole px. */
    private fun placeFirst(child: View, lp: CardParams, exact: Boolean) {
        val f = ExactOrigin.fraction(ExactOrigin.ofY(this) + if (exact) exactExtra else 0.0)
        if (lp.originFractionY == f) return
        lp.originFractionY = f
        if (readsFractionInMeasure(child)) ExactOrigin.remeasureY(child)
        else if (ExactOrigin.relayoutY(child) && child.isLaidOut && child !in layOutAgainY) layOutAgainY += child
    }

    // Each gap holds the run before the next one. The cards keep their column parameters
    // and culling state. Both parents stay in the same window throughout the move.
    fun hidePastGaps() {
        var gap: MasonryGap? = null
        var index = 0
        while (index < childCount) {
            val child = getChildAt(index)
            if (gap != null && child !is MasonryGap) {
                detachViewFromParent(index)
                gap.hold(child)
            } else {
                if (child is MasonryGap) gap = child
                index++
            }
        }
        if (gap != null) {
            cull?.onLayout()
            requestLayout()
            invalidate()
        }
    }

    fun restoreAfter(gap: MasonryGap, start: Int) {
        var at = start
        // The move itself tells a card nothing. In a gap that shows they hear that they're shown, as in any view that
        // was GONE: a clock that found itself hidden in there has stopped, and starts only when told.
        gap.visibility = VISIBLE
        while (gap.childCount > 0) {
            val child = gap.takeFirst()
            attachViewToParent(child, at++, child.layoutParams)
        }
    }

    override fun onViewAdded(child: View) {
        super.onViewAdded(child)
        cull?.onLayout()
    }

    override fun onViewRemoved(child: View) {
        super.onViewRemoved(child)
        (child.layoutParams as? CardParams)?.forgetHeights()
        cull?.removed(child)
    }

    override fun drawChild(canvas: android.graphics.Canvas, child: View, drawingTime: Long): Boolean {
        if (cull?.owner?.skips(child) == true) return false
        return super.drawChild(canvas, child, drawingTime)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val unbounded = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        var first = true
        var gap = 0
        val masonry = parent is MasonryColumnsLayout
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as? MarginLayoutParams ?: continue
            (lp as? CardParams)?.forgetHeights()
            // The ha-card shares its top margin with its host and the preceding bottom margin.
            // The frame already includes the inner margin, and the column already left `gap` above it.
            val inner = if (masonry) c.outerMarginFrame()?.paddingTop ?: 0 else 0
            val throughEmpty = !first && gap > lp.bottomMargin
            val want = if (masonry && (inner > 0 || throughEmpty) && firstTopPx >= 0 && lp.bottomMargin >= 0) {
                val shared = if (first) firstTopPx else lp.bottomMargin + restTopPx
                maxOf(inner, shared) - inner - gap
            } else if (first) firstTopPx else restTopPx
            if (lp.topMargin != want) lp.topMargin = want
            // A visible conditional with a hidden child has no content to separate its margins.
            gap = if (c is ConditionalColumn && c.getChildAt(0)?.visibility == GONE) gap + want + lp.bottomMargin else lp.bottomMargin
            first = false
        }
        exactExtra = 0.0
        // Asked only how wide it would like to be, a LinearLayout measures its cards twice, and nothing is placed.
        tells = !fractionOnly && MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY
        exactRun = tells
        super.onMeasure(widthMeasureSpec, unbounded)
        val fy = ExactOrigin.ofY(this)
        ExactHeight.settleFractionsY(
            this,
            fy,
            onLayOutAgain = { c -> if (c !in layOutAgainY) layOutAgainY += c },
            onRemeasure = { c -> (c.layoutParams as? CardParams)?.remeasureY = true },
        ) {
            settlingY = true
            try {
                super.onMeasure(widthMeasureSpec, unbounded)
            } finally {
                settlingY = false
            }
        }
        fractionOnly = false
        // As tall as its cards' exact heights, which [onLayout] moves them by.
        val grow = ExactHeight.grownBy(this, fy)
        if (grow != 0) setMeasuredDimension(measuredWidth, measuredHeight + grow)
    }

    // A card a fraction of a px tall (a heading's 25.6 CSS px title, a vertical tile) moves the ones under it as GeckoView does (#3005, #3444).
    // Each is laid out where it's drawn at once: one laid out at its whole px first and then moved would lay out what's in it
    // again whenever a card comes into the column.
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var at = paddingTop
        ExactHeight.stackEach(this, ExactOrigin.ofY(this), topOf = { at + (it.layoutParams as LayoutParams).topMargin }) { c, by ->
            val lp = c.layoutParams as LayoutParams
            val left = paddingLeft + lp.leftMargin
            val top = at + lp.topMargin
            c.layout(left, top + by, left + c.measuredWidth, top + by + c.measuredHeight)
            at = top + c.measuredHeight + lp.bottomMargin
        }
        for (i in layOutAgainY.indices) ExactOrigin.layOutReaders(layOutAgainY[i])
        layOutAgainY.clear()
    }
}

/** `:host { padding-top: 4px }` and `margin: 0 4px` round the columns, or the theme's `--masonry-view-padding`. */
internal fun VitroView.applyViewPadding(v: View, ctx: VitroCardContext) {
    val own = (ctx.theme.vars["masonry-view-padding"] ?: ctx.theme.vars["vitro-view-padding"])?.let { px(ctx.theme.viewPaddingDp) }
    if (own != null) v.setPadding(own, own, own, own) else v.setPadding(px(4f), px(4f), px(4f), 0)
}

/** The view's `--masonry-view-card-margin` (4px 4px 8px), top, right, bottom, left in dp. */
internal fun VitroView.cardMargin(ctx: VitroCardContext): FloatArray =
    dev.glassworks.engine.vitro.theme.CssLength.parseBox(
        ctx.theme.vars["masonry-view-card-margin"],
        allowNegative = true,
        allowPercent = false,
    )?.toDp(emFontDp = ctx.theme.em)
        ?: floatArrayOf(4f, 4f, 8f, 4f)

/**
 * A masonry or sidebar column ([CardColumn]): the first card it shows has the top margin, the ones after it the
 * collapsed gap (the larger of the bottom and top margins).
 */
internal fun VitroView.cardColumn(ctx: VitroCardContext): CardColumn {
    val m = cardMargin(ctx)
    val collapsed = dev.glassworks.engine.vitro.theme.CssLength.collapsedMargin(m[2], m[0])
    return CardColumn(context, px(m[0]), px(collapsed) - px(m[2]))
}

/**
 * `margin: var(--masonry-view-card-margin, 4px 4px 8px)`, at every width: HA's `max-width: 500px` rule that would take
 * the side margins off is on `.column > *`, which loses to the margin's own `.column > *:not([hidden])` (#3567).
 */
internal fun VitroView.cardMarginParams(ctx: VitroCardContext): LinearLayout.LayoutParams {
    val m = cardMargin(ctx)
    return LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        setMargins(px(m[3]), px(m[0]), px(m[1]), px(m[2]))
    }
}

/** A layout-card view as the card [LayoutCardView] draws: its `type` as `layout_type`, its `layout` and cards. */
internal fun VitroView.layoutViewCard(view: ViewConfig): CardConfig {
    val raw = JSONObject().put("type", "custom:layout-card").put("layout_type", view.type)
    view.raw.optJSONObject("layout")?.let { raw.put("layout", it) }
    raw.put("cards", view.raw.optJSONArray("cards") ?: JSONArray())
    return CardConfig(type = "custom:layout-card", raw = raw, childCards = view.cards)
}
