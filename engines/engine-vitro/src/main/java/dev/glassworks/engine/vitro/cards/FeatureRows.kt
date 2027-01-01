/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.GONE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.theme.CssLength
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.CssColumn
import dev.glassworks.engine.vitro.ui.ErrorCardFill
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssRow
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.tileRowHeightCss

/**
 * `hui-card-features`' `gap: var(--ha-card-feature-gap, 12px) …` between its grid rows. Its host supplies separate bottom
 * padding. The 12 px are for a variable nobody sets: one CSS can't use (`-4px`, `5`, a word) drops the whole declaration,
 * and a grid without a gap has none. A length Vitro can't work out (`calc()`, `2vw`) keeps the 12 px.
 */
internal fun VitroCardContext.featureRowGapCss(): Float {
    val raw = cssVar("ha-card-feature-gap") ?: return FEATURE_GAP_DEFAULT_CSS
    return CssLength.parse(raw, allowPercent = false)?.toDp()
        ?: if ('(' in raw || OTHER_LENGTH.matches(raw)) FEATURE_GAP_DEFAULT_CSS else 0f
}

private const val FEATURE_GAP_DEFAULT_CSS = 12f
private val OTHER_LENGTH = Regex("""\+?(\d+(\.\d+)?|\.\d+)(%|[A-Za-z]+)""")

/** A card nested in a stack loses its grid layout but inherits the section's --column-gap. */
internal val VitroCardContext.featureColumnGapCss: Float
    get() = if (cardLayout == "grid" || viewType == "sections") 8f else 0f

/**
 * `ha-tile-container`'s `.container`: the card's info [row], and its features under it or beside it. It lets no click out but
 * over the info (`.content { pointer-events: none }`), so a button that's off, the gap between two and the edge around them do
 * nothing. The card's own action is on the `.background` behind it all.
 *
 * It takes the touches its features leave, and isn't clickable: TalkBack and a keyboard find nothing new, and a page that
 * scrolls still takes a touch over as it moves.
 */
internal class FeatureColumn(context: Context, private val row: View) : CssColumn(context) {
    var rowGapCss = FEATURE_GAP_DEFAULT_CSS

    /** The place of the feature beside the info (`features_position: inline`). */
    var inlineSlot: View? = null

    /** The rows of two under an inline feature. */
    internal var pairs: List<InlineFeaturePair> = emptyList()

    /** Off for a Mushroom card, which centers what it has no room for. */
    var keepsInfoHeight = true

    /** Exact natural height of [row] when its CSS height isn't a fixed [RowParams.heightPx], e.g. a vertical HA tile. */
    var rowExactPx: (() -> Double)? = null
    private var taken = false

    override fun exactOf(c: View): Double {
        if (c === row && !stretched && childCount > 1) rowExactPx?.invoke()?.takeUnless(Double::isNaN)?.let { return it }
        return super.exactOf(c)
    }

    /** Exact vertical room taken by everything in this column except [row] (features, gaps, and column padding). */
    val featuresHeightPx: Double get() {
        var h = (paddingTop + paddingBottom + lostTopPx + lostBottomPx).toDouble()
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c === row || c.visibility == GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            val css = lp as? RowParams
            h += exactOf(c) + lp.topMargin + lp.bottomMargin + (css?.lostAbovePx ?: 0f) + (css?.lostBelowPx ?: 0f)
        }
        return h
    }

    /**
     * The exact room available to the info row inside this column before [View.keepMinimumHeight] clamping or rounding
     * its margins and the features below it. Uses this column's actual laid-out [height] so a grid slot laid out 1 px
     * shorter than [row]'s minimum height (e.g. 74 px at 213 dpi when `56 * dp = 74.55`) never double-counts that px
     * with `exactCard - card.height`.
     */
    val infoHeightPx: Double get() {
        if (!stretched) return exactOf(row)
        var taken = paddingTop + paddingBottom
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c === row || c.visibility == GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            taken += c.measuredHeight + lp.topMargin + lp.bottomMargin
        }
        val remaining = (height - taken) - lostPx(except = row)
        if (!keepsInfoHeight || taken == 0) return remaining
        val minInfo = (row.layoutParams as? RowParams)?.heightPx?.takeUnless(Float::isNaN)?.toDouble() ?: row.minimumHeight.toDouble()
        return maxOf(remaining, minInfo)
    }

    /**
     * The info is never less than its `min-height` (`.content`): what a slot of fixed height has no room for, inside a border
     * thicker than usual, runs out at the bottom. Android would squeeze the row instead, and center its content higher up.
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (keepsInfoHeight) row.keepMinimumHeight()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) taken = isOutsideInfo(event.x, event.y)
        return taken || super.onTouchEvent(event)
    }

    /**
     * `hui-card-features` is a grid with a row gap, and a feature that draws nothing ([View.GONE]) is still in it, 0 px
     * tall: its gap stays. Each row that shows takes the gaps of the hidden ones above it, and the column those of the
     * last ones. In a row of two the one that shows keeps its half, and the divider stays. Call it once the features know
     * what they draw: it moves what's there, and asks for a layout only if something changed.
     */
    fun syncRows() {
        for (p in pairs) p.line.visibility = if (p.left.visibility == GONE && p.right.visibility == GONE) GONE else VISIBLE
        var gaps = 0
        var lost = 0f
        for (i in 1 until childCount) {
            val row = getChildAt(i)
            val lp = row.layoutParams as LinearLayout.LayoutParams
            val css = lp as? RowParams
            if (row.visibility == GONE) {
                gaps += lp.bottomMargin
                lost += css?.lostBelowPx ?: 0f
                continue
            }
            if (lp.topMargin != gaps) {
                lp.topMargin = gaps
                css?.lostAbovePx = lost
                row.requestLayout()
            }
            gaps = 0
            lost = 0f
        }
        // The top inset is the template card's (`feature-only`, [buildMushroomTemplate]).
        if (paddingBottom != gaps) {
            lostBottomPx = lost
            setPadding(paddingLeft, paddingTop, paddingRight, gaps)
        }
    }

    private fun isOutsideInfo(x: Float, y: Float): Boolean {
        if (childCount < 2 && inlineSlot == null) return false
        if (row.visibility == GONE || y >= row.bottom) return true
        // The info fills its row up to the feature beside it, which stands at the row's end.
        val slot = inlineSlot?.takeIf { it.visibility != GONE } ?: return false
        return if (pageRtl(this)) x < row.left + slot.right else x >= row.left + slot.left
    }
}

/** Measures this again at its minimum height if its parent gave it less. */
internal fun View.keepMinimumHeight() {
    if (visibility != View.GONE && measuredHeight < minimumHeight)
        measure(View.MeasureSpec.makeMeasureSpec(measuredWidth, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(minimumHeight, View.MeasureSpec.EXACTLY))
}

/** ha-tile-container and hui-card-features share these slots across tile and area cards. */
internal fun addFeatureRows(
    ctx: VitroCardContext,
    rootCol: FeatureColumn,
    row: LinearLayout,
    built: List<View>,
    inline: Boolean,
    fixedHeight: Boolean,
    onInline: (View) -> Unit,
): List<InlineFeaturePair> {
    // The info row is already in the column. Each pair after the inline feature occupies one row.
    val rows = if (inline) built.size / 2 else built.size
    if (rows > 1) rootCol.rowGapCss = ctx.featureRowGapCss()
    fun featureLp(natural: Boolean = false) = ctx.cssRow(
        MATCH_PARENT, if (natural) null else FEATURE_HEIGHT_CSS,
        bottom = if (rootCol.childCount == rows) FEATURE_BOTTOM_PAD_CSS else rootCol.rowGapCss,
    ).apply {
        leftMargin = ctx.px(FEATURE_SIDE_PAD_CSS)
        rightMargin = ctx.px(FEATURE_SIDE_PAD_CSS)
    }
    // `.content { min-height: var(--row-height, 56px) }`; a vertical tile's own is made of its lines.
    val rowMinCss = if (rootCol.keepsInfoHeight) ctx.tileRowHeightCss() else 56f
    if (row.minimumHeight == ctx.px(rowMinCss)) row.layoutParams = ctx.cssRow(MATCH_PARENT, rowMinCss, least = true).apply { weight = 1f }

    // `features_position: inline`: HA shows the first feature beside the info (36 px tall, or 42 px with features
    // below in a fixed-height grid), and the rest below it in up to two columns separated by a 1 px divider
    // (`ha-tile-container.ts` `.has-features-below` & `hui-card-features.ts` `.divided`: grid column gap
    // `calc(var(--column-gap, 0px) + 24px)`, divider inset `calc(12px + var(--column-gap, 0px) / 2)` via negative
    // `margin-inline-start` + equal `padding-inline-start` + `border-inline-start: 1px solid` in `border-box`),
    // a lone last feature spanning full width (`.wide { grid-column: 1 / -1 }`).
    val inlinePairs = ArrayList<InlineFeaturePair>()
    if (inline && built.isNotEmpty()) {
        val first = built.first()
        // ha-tile-container.ts sets --feature-columns: 2 on the inline slot too.
        if (first is TileLightColor) first.featureColumns = 2
        val rest = built.drop(1)
        val inlineHeight = if (first is ErrorCardFill) WRAP_CONTENT else ctx.px(if (rest.isNotEmpty() && fixedHeight) 42f else 36f)
        if (rest.size == 1) {
            rootCol.addView(rest[0], featureLp(rest[0] is ErrorCardFill))
        } else if (rest.size >= 2) {
            val colGap = ctx.featureColumnGapCss
            val gapCss = colGap + 24f
            val gutterW = ctx.px(gapCss)
            val inset = ctx.px(12f + colGap / 2f)
            val gapBefore = (gutterW - inset).coerceAtLeast(0)
            val dividerColor = borderNeutralQuiet(ctx)
            val dividerW = CardSurface.borderPx(1f, ctx.dp)
            for (pair in rest.chunked(2)) {
                if (pair.size == 1) {
                    // `.wide { grid-column: 1 / -1 }`: a lone last feature spans the full width.
                    rootCol.addView(pair[0], featureLp(pair[0] is ErrorCardFill))
                } else {
                    pair.filterIsInstance<TileLightColor>().forEach { it.featureColumns = 2 }
                    val naturalRow = pair.any { it is ErrorCardFill }
                    val gutter = MirrorFrameLayout(ctx.context).apply {
                        addView(
                            View(ctx.context).apply { setBackgroundColor(dividerColor) },
                            LayoutParams(dividerW, MATCH_PARENT, Gravity.START).apply { marginStart = gapBefore },
                        )
                    }
                    fun cellLp(v: View) = if (!naturalRow) {
                        LayoutParams(MATCH_PARENT, MATCH_PARENT)
                    } else if (v is ErrorCardFill) {
                        LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.TOP)
                    } else {
                        LayoutParams(MATCH_PARENT, ctx.px(FEATURE_HEIGHT_CSS), Gravity.TOP)
                    }
                    // `.divided` uses `box-sizing: border-box`, so `border-inline-start: 1px solid` shrinks column 2's
                    // content box by `dividerW` and leaves `calc(12px + var(--column-gap, 0px) / 2)` empty on both
                    // sides of the divider (16 px in grid, 12 px in masonry).
                    val rightWrap = MirrorFrameLayout(ctx.context).apply {
                        setPaddingRelative(dividerW, 0, 0, 0)
                        addView(pair[1], cellLp(pair[1]))
                    }
                    val leftWrap = MirrorFrameLayout(ctx.context).apply { addView(pair[0], cellLp(pair[0])) }
                    val wrapH = if (naturalRow) WRAP_CONTENT else MATCH_PARENT
                    val line: MirrorLinearLayout = if (naturalRow) {
                        NaturalFeaturePairRow(ctx.context, pair)
                    } else {
                        MirrorLinearLayout(ctx.context)
                    }
                    line.apply {
                        orientation = LinearLayout.HORIZONTAL
                        addView(leftWrap, LinearLayout.LayoutParams(0, wrapH, 1f))
                        addView(gutter, LinearLayout.LayoutParams(gutterW, MATCH_PARENT))
                        addView(rightWrap, LinearLayout.LayoutParams(0, wrapH, 1f))
                    }
                    inlinePairs += InlineFeaturePair(line, leftWrap, pair[0], rightWrap, pair[1], dividerW, gapCss * ctx.dp)
                    rootCol.addView(line, featureLp(naturalRow))
                }
            }
        }
        val slot = MirrorFrameLayout(ctx.context).apply {
            setPaddingRelative(0, 0, ctx.px(12f), 0)
            addView(first, LayoutParams(MATCH_PARENT, inlineHeight, Gravity.CENTER_VERTICAL))
        }
        rootCol.inlineSlot = slot
        rootCol.pairs = inlinePairs
        onInline(slot)
        row.addView(slot, LinearLayout.LayoutParams(0, inlineHeight))
    } else {
        for (v in built) rootCol.addView(v, featureLp(v is ErrorCardFill))
    }
    return inlinePairs
}

/** A 2-column feature row containing an error feature, carrying its natural exact height for [CssColumn]. */
private class NaturalFeaturePairRow(context: Context, private val pair: List<View>) : MirrorLinearLayout(context), ExactHeight {
    override val exactHeightPx: Float get() = pair.filterIsInstance<ExactHeight>().maxOfOrNull { it.exactHeightPx } ?: Float.NaN
}

/**
 * Keeps the inline [slot] [start] px from its row's start, as wide as it is (`flex: none`): on a tile too narrow for the
 * icon and its gaps beside it, the info (`min-width: 0`) runs under the feature, and the feature isn't pushed out of the
 * card. [MirrorLinearLayout] mirrors where it ends up.
 */
internal fun keepAtRowEnd(slot: View, start: Int) {
    val row = slot.parent as? LinearLayout ?: return
    val before = (0 until row.indexOfChild(slot)).map(row::getChildAt).filter { it.visibility != View.GONE }.sumOf {
        val lp = it.layoutParams as LinearLayout.LayoutParams
        maxOf(lp.width, 0) + lp.marginStart + lp.marginEnd
    }
    (slot.layoutParams as LinearLayout.LayoutParams).leftMargin = (start - row.paddingLeft - before).coerceAtMost(0)
}

/** A row of two under an inline feature, each in its half ([FeatureColumn.syncRows]). */
internal class InlineFeaturePair(
    val line: LinearLayout,
    val leftWrap: FrameLayout,
    val left: View,
    val rightWrap: FrameLayout,
    val right: View,
    val dividerW: Int,
    val gapPx: Float,
)

/** What [buildFeatures] made: the card's column and any inline 2-column feature rows. */
internal class TileFeatureViews(
    val rootCol: FeatureColumn,
    val inlinePairs: List<InlineFeaturePair>,
)
