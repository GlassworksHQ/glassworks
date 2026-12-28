/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.EntityRowConfig
import dev.glassworks.engine.vitro.model.RowStateColor
import dev.glassworks.engine.vitro.model.defaultOn
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.LaysOutFromOriginY
import dev.glassworks.engine.vitro.ui.NativeCut
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.ExactHeight
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.CardSpill
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.DrawsInBox
import dev.glassworks.engine.vitro.ui.haWarningColor
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.showTimestampOr
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.bindHoldAction
import dev.glassworks.engine.vitro.ui.bindDoubleTapAction
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.cssNoOptionalLigatures
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.showRelativeOr
import dev.glassworks.engine.vitro.ui.StateDraws

private const val GRID_BOTTOM_CSS = 4f

/** `.entity`'s `margin-bottom`. */
private const val ITEM_BOTTOM_CSS = 12f
private const val TITLE_TOP_CSS = 20f
private const val TITLE_LINE_HEIGHT = 1.2f

/** Native HA `glance` card, in `hui-glance-card`'s order: name on top, icon in the middle, state at the bottom. */
class GlanceCardView(ctx: VitroCardContext, config: CardConfig) : CardSurface(ctx), ExactHeight, LaysOutFromOriginY {
    private val root = Content(ctx.context)
    private val grid: GlanceGrid
    private val titleText = config.title
    private val header: TextView?
    private var titleBaselineAu = 0
    private var wrappedOffsetAu = 0

    /** What the card's items do past its edge ([layoutCard]). */
    private val spill by lazy(LazyThreadSafetyMode.NONE) { CardSpill(grid) }

    override val exactHeightPx: Float
        get() = paddingTop + grid.rowsEnd + GRID_BOTTOM_CSS * ctx.dp + paddingBottom

    override fun onTitleFont() {
        val title = header ?: return
        titleBaselineAu = GeckoSnap.baselineInLine(title.paint, GeckoSnap.au(title.textSize * TITLE_LINE_HEIGHT, ctx.dp), ctx.dp)
    }

    /**
     * hui-glance-card (frontend 20261028.5): ha-card's `.card-header` (20 / 16 / 24 px padding, a 24 px title on
     * 28.8 px lines that wraps, as a block does), then items in a `0 16px 4px` box (16 px on top without a header),
     * each `0 4px` wide with 12 px under it: the name on a 22.4 px line, the 40 px state badge 8 px above and below,
     * the state (as HA formats it, no tile extras) on 22.4 px. [GlanceGrid] puts each edge where the browser does.
     */
    init {
        root.orientation = LinearLayout.VERTICAL
        // A word of the title wider than the card stays whole and runs past the title's box ([CssBlockText]).
        header = titleText?.let {
            cssBlockText(ctx.headerText(), ctx.titleSize(), ctx.titleColor()).apply {
                tag = CARD_TITLE
                text = it
                setCssLetterSpacing(-0.012f)
                setPadding(ctx.px(16f), ctx.px(TITLE_TOP_CSS), ctx.px(16f), ctx.px(24f))
                lineBox(ctx, this, ctx.titleSize(), TITLE_LINE_HEIGHT, gecko = true)
            }
        }
        if (header != null) {
            onTitleFont()
            root.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val showName = config.raw.defaultOn("show_name")
        val showState = config.raw.defaultOn("show_state")
        val showIcon = config.raw.defaultOn("show_icon")
        // Where the grid starts in the browser, device px under the card's content top: under the header's exact
        // height (its lines are 28.8 px, scaled by the theme's font scale as [lineBox] scales them), or under the 16 px
        // `.no-header` padding.
        grid = GlanceGrid(ctx, showName, showIcon, showState) {
            if (header == null) 16f * ctx.dp else {
                val line = ctx.titleSize() * TITLE_LINE_HEIGHT * ctx.theme.fontScale
                (TITLE_TOP_CSS + 24f + if (titleText.orEmpty().collapses()) 0f else line * header.lineCount.coerceAtLeast(1)) * ctx.dp
            }
        }.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.px(16f), if (header == null) ctx.px(16f) else 0, ctx.px(16f), ctx.px(GRID_BOTTOM_CSS))
            // An item narrower than its 24 px icon (two columns of a 150 px stack, #2206) lets the icon out on both
            // sides, centered, as `.entity` (no overflow of its own) does in HA: into the next item and the padding.
            clipChildren = false
            clipToPadding = false
        }
        root.addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // hui-glance-card spreads config over color: "state". An explicit null or empty color reaches state-badge,
        // which colors only lights by default. An entity's own color takes precedence over the card's.
        val cardColor = EntityRowConfig.explicitStateColor(config.raw) ?: RowStateColor.STATE
        val entities = config.entities().filter { it.isEntity }
        val cols = config.raw.optInt("columns", minOf(entities.size.coerceAtLeast(1), 5)).coerceAtLeast(1)

        grid.columns = cols
        entities.chunked(cols).forEach { chunk ->
            val row = grid.addRow()
            for (e in chunk) {
                val icon = MdiIconView(ctx.context)
                val cell = GlanceItem(ctx, icon).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(ctx.px(4f), 0, ctx.px(4f), 0)
                    // Its icon wider than its box draws over its 4 px padding too (#2206).
                    clipToPadding = false
                    // A name or state clips itself at its box's exact edges, up to half a px past its whole-px view
                    // (GeckoCutText.clipAtExactBox): the cell's own clip at the view's bounds would cut that first.
                    clipChildren = false
                    isClickable = true
                    applyHaRipple(this, 8f * ctx.dp, ctx.theme.dark)
                }
                val name = GlanceLine(ctx)
                val state = GlanceLine(ctx)
                val line = name.lineHeightPx.roundToInt()
                if (showName) cell.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, line))
                if (showIcon) cell.addView(icon, LinearLayout.LayoutParams(ctx.px(24f), ctx.px(24f)).apply {
                    topMargin = ctx.px(16f); bottomMargin = ctx.px(16f)
                })
                if (showState) cell.addView(state, LinearLayout.LayoutParams(MATCH_PARENT, line))
                cell.setGuardedClickListener {
                    // `.entity.warning` has no action handler while the entity doesn't exist.
                    if (ctx.store[e.entity] == null && ctx.store.isMissing(e.entity)) return@setGuardedClickListener
                    ctx.performAction(e.tapAction ?: ActionConfig("more-info"), e.entity)
                }
                cell.bindHoldAction(ctx, e.holdAction ?: ActionConfig("more-info"), e.entity)
                // Without its name on screen an item has no text, or its state alone: TalkBack is told both, as they are when
                // it asks. An item that shows its name is read from its texts.
                if (!showName) VitroAccess.role(cell, A11yRole.BUTTON, name = {
                    listOfNotNull(name.text, state.text.takeIf { showState && !e.hidesState }).filter { it.isNotBlank() }.joinToString(", ")
                })
                cell.bindDoubleTapAction(ctx, e.doubleTapAction, e.entity)
                val cellLp = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { bottomMargin = ctx.px(ITEM_BOTTOM_CSS) }
                val glanceCell = GlanceGrid.Cell(cellLp, name.takeIf { showName }, icon.takeIf { showIcon }, state.takeIf { showState }, !e.hidesState)
                if (e.hidesState) state.visibility = View.GONE
                grid.cells += glanceCell
                val cellRipple = cell.background
                var warned = false
                fun warning() = ctx.colorOverride("warning-color") ?: haWarningColor(ctx)
                fun updateColors() {
                    // The positioned .warning::before also covers the text (#4408).
                    val ink = if (warned) {
                        val tint = warning()
                        val opacity = 0.12f * Color.alpha(tint) / 255f
                        (cell.background as GradientDrawable).setColor(withAlpha(tint, opacity))
                        ButtonCardColors.mixColors(ctx.cardInk, tint or Color.BLACK, opacity * 100f)
                    } else ctx.cardInk
                    name.setTextColor(ink)
                    state.setTextColor(ink)
                }
                ctx.onColors(cell) { updateColors() }
                // The cell's tap and hold as built, put aside while it warns and given back as they were.
                var actionsAside: Pair<Boolean, Boolean>? = null
                /**
                 * hui-glance-card's `.entity.warning` while the entity doesn't exist: no action, 8 px all round, 2 px
                 * in from its column (`margin: 0 2px`, none below), `--warning-color` at 12% behind it (4 px corners),
                 * centered in its row (`.entities { align-items: center }`); "Entity not found" for the name,
                 * hui-warning-element's 24 px icon (measured on HA's render: its 8 px padding adds no height there) and
                 * the entity id for the state. Back to the entity once it exists.
                 */
                fun warn(missing: Boolean) {
                    if (missing == warned) return
                    warned = missing
                    glanceCell.warned = missing
                    // A warning says its entity id whatever the entity's own `show_state`.
                    if (e.hidesState) state.visibility = if (missing) View.VISIBLE else View.GONE
                    if (missing) {
                        actionsAside = cell.isClickable to cell.isLongClickable
                        cell.isClickable = false
                        cell.isLongClickable = false
                    } else {
                        actionsAside?.let { (tap, hold) -> cell.isClickable = tap; cell.isLongClickable = hold }
                        actionsAside = null
                    }
                    cell.background = if (missing) GradientDrawable().apply {
                        cornerRadius = 4f * ctx.dp
                    } else cellRipple
                    updateColors()
                    if (missing) cell.setPadding(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f)) else cell.setPadding(ctx.px(4f), 0, ctx.px(4f), 0)
                    cellLp.leftMargin = if (missing) ctx.px(2f) else 0
                    cellLp.rightMargin = cellLp.leftMargin
                    cellLp.bottomMargin = if (missing) 0 else ctx.px(12f)
                    if (!missing) cellLp.topMargin = 0 // GlanceGrid.place() set it while the item warned
                    cellLp.gravity = if (missing) Gravity.CENTER_VERTICAL else Gravity.NO_GRAVITY
                    cell.layoutParams = cellLp
                    (icon.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                        lp.topMargin = ctx.px(if (missing) 0f else 16f)
                        lp.bottomMargin = lp.topMargin
                        icon.layoutParams = lp
                    }
                }
                // `image`: state-badge's `overrideImage`, over the entity's own picture and any icon.
                val own = e.raw?.text("image")
                val color = e.stateColor ?: cardColor
                // hui-glance-card: a timestamp state through hui-timestamp-display ("In 3 hours"), else with
                // `show_last_changed` how long ago the state changed.
                val since: (EntityState, Long) -> String? = { s, now ->
                    s.timestampDisplay(now, e.timeFormat) ?: if (e.lastChanged) s.relativeLastChanged(now / 1000.0) else null
                }
                fun tintOf(s: EntityState?) = HaStateColor.badge(ctx, s, color) {
                    stateColorBrightness(s, HaStateColor.icon(ctx, s, hvacOverRgb = true))
                }
                ctx.onColors(icon) { icon.tintColor = if (warned) warning() else tintOf(ctx.store[e.entity]) }
                observe(e.entity, { StateDraws.mayWait(config) }) { s ->
                    warn(s == null && ctx.store.isMissing(e.entity))
                    if (warned) {
                        cell.setPicture(null, e.entity)
                        icon.setIcon("mdi:alert-outline", warning())
                        name.setTextIfChanged(HaText.ui("ui.card.common.entity_not_found"))
                        ctx.showTimestampOr(state, null, e.entity)
                        return@observe
                    }
                    // Set with a picture too, which it shows until one comes.
                    icon.setIcon(MdiIcons.resolveIconName(e.icon, s), tintOf(s))
                    if (showIcon) cell.setPicture(own ?: EntityRowSupport.rowPictureUrl(e, s), e.entity)
                    val label = e.nameFor(s) ?: s?.displayName ?: e.entity
                    // A fixed-height line: new text never lays the card out, but setting the same one builds its layout again.
                    name.setTextIfChanged(label)
                    ctx.showRelativeOr(state, s, s?.plainState() ?: "…", since)
                }
                row.addView(cell, cellLp)
            }
        }
        addView(root, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** The title and the items, each as tall as it is by itself, also in a card with less room (a section's `rows`). */
    private class Content(context: Context) : LinearLayout(context) {
        override fun measureChildWithMargins(child: View, parentWidthMeasureSpec: Int, widthUsed: Int, parentHeightMeasureSpec: Int, heightUsed: Int) =
            super.measureChildWithMargins(child, parentWidthMeasureSpec, widthUsed, View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), heightUsed)
    }

    override fun layoutCard(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.layoutCard(changed, left, top, right, bottom)
        snapTitle()
        // `ha-card` has no `overflow: hidden`: in a card lower than its title and items they run on past its edge, under
        // the card after it (#4235). Only then: a card that spills has no layer of its own to scroll with.
        val drawn = root.top + grid.bottom - ctx.px(GRID_BOTTOM_CSS) - ctx.px(ITEM_BOTTOM_CSS)
        if (drawn > height - paddingBottom) spill.spill() else spill.unspill()
    }

    /** The title reads the fraction as well as the items: a stack's new one can move it with nothing else changed. */
    override fun layOutFromOriginY() {
        snapTitle()
        grid.layOutFromOriginY()
    }

    private fun snapTitle() {
        val title = header?.takeUnless { titleText.orEmpty().collapses() } ?: return
        val dp = ctx.dp
        val start = GeckoSnap.au(ExactOrigin.ofY(this) + TITLE_TOP_CSS * dp, dp)
        if (title.lineCount == 1) {
            title.baselineAt(GeckoSnap.snap(start + titleBaselineAu, dp))
        } else {
            snapWrappedTitle(title, start - title.paddingTop * GeckoSnap.perPx(dp))
        }
    }

    /**
     * A stack can put the title 0.2 px below its view's padding. Then the first baseline stays
     * at 65 and the next snaps to 109. Keep the fraction in the span so each line rounds once.
     */
    private fun snapWrappedTitle(title: TextView, offsetAu: Int) {
        if (wrappedOffsetAu == offsetAu) return
        wrappedOffsetAu = offsetAu
        val per = GeckoSnap.perPx(ctx.dp).toFloat()
        val first = (titleBaselineAu + offsetAu) / per
        val line = GeckoSnap.au(title.textSize * TITLE_LINE_HEIGHT, ctx.dp) / per
        val run = CssLineBoxSpan.Run(0, 0, first, line - first)
        val span = CssLineBoxSpan(emptyList(), run, cumulative = true, baselineAbove = first)
        // Start from the original title. CssBlockText may have inserted breaks or direction marks.
        title.text = SpannableString(titleText).apply {
            setSpan(span, 0, length, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
        }
        // setText can discard the layout. Refit it at the offered width, even when a long word
        // made the previous view wider than its parent.
        fun fixed(px: Int) = View.MeasureSpec.makeMeasureSpec(px, View.MeasureSpec.EXACTLY)
        // The same size as at the last fraction, and a text as tall asks for no layout: Android would answer from its
        // measure cache, and the title keep neither its breaks nor its direction mark (#3487).
        title.forceLayout()
        title.measure(fixed((title.parent as View).width), fixed(title.height))
    }
}

/** One item of a glance: its icon gives way to the entity's picture, a 40 px `state-badge` round the icon's middle. */
private class GlanceItem(private val ctx: VitroCardContext, private val icon: View) : LinearLayout(ctx.context), DrawsInBox {
    private var picture: RowBadgePicture? = null
    private val pictureBox = Rect()

    fun setPicture(url: String?, entityId: String) {
        if (url == null && picture == null) return
        (picture ?: RowBadgePicture(this) { icon.visibility = if (picture?.hidesIcon == true) View.INVISIBLE else View.VISIBLE }
            .also { picture = it }).bind(ctx, url, entityId)
    }

    /** The picture's box, before there's one too: one that comes later asks for no layout, and the card decides its clip in one. */
    override val drawnBox: Rect?
        get() {
            if (icon.parent !== this) return null
            val size = ctx.px(40f)
            val left = icon.left + (icon.width - size) / 2
            val top = icon.top + (icon.height - size) / 2
            pictureBox.set(left, top, left + size, top + size)
            return pictureBox
        }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val picture = picture ?: return
        drawnBox?.let { picture.draw(canvas, it.left, it.top, it.width()) }
    }
}

/**
 * hui-glance-card's grid of `.entity` items, laid out as the browser lays it: every edge (a 22.4 px line's end, the
 * badge's, a row's) at its exact position from the card's top, rounded once, so the lines are 34 and 33 device px at
 * 1.5x, not 34 each, and nothing drifts down a row at a time. [start] is where the grid's first row starts in the
 * browser, device px under the card's content top (it changes with the header's line count).
 */
internal class GlanceGrid(
    private val ctx: VitroCardContext,
    private val showName: Boolean,
    private val showIcon: Boolean,
    private val showState: Boolean,
    private val start: () -> Float,
) : LinearLayout(ctx.context), LaysOutFromOriginY {
    /**
     * One item: its layout params in its row, and the views it shows; its [state] only as a warning unless it's [stated]. A
     * [warned] item lays itself out.
     */
    class Cell(val lp: LinearLayout.LayoutParams, val name: GlanceLine?, val icon: View?, val state: GlanceLine?, private val stated: Boolean = true) {
        var warned = false
        var nameTop = 0f
        var iconTop = 0f
        var stateTop = 0f
        val showsState: Boolean get() = state != null && (stated || warned)
        /**
         * The columns the item takes of its row, which [lp] gives up while a warning in the row sets exact widths: one
         * (`calc(100% / columns)`), or more where a column is narrower than the item's own padding ([wrapRows]).
         */
        var weight = lp.weight

        /** The item's view, null when it shows no line at all. */
        val view: View? get() = (name ?: icon ?: state)?.parent as? View
    }

    val cells = ArrayList<Cell>()

    /** The card's `columns`. */
    var columns = 1

    /** Another row of `.entities`, a flex row: from the right in a right-to-left page (#3104). */
    fun addRow(): LinearLayout = MirrorLinearLayout(ctx.context).also { row ->
        row.orientation = HORIZONTAL
        row.weightSum = columns.toFloat()
        row.clipChildren = false
        addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /**
     * `.entities { flex-wrap: wrap }`: an `.entity` is `border-box`, so in a very narrow card, where a column is less than its
     * 4 px of padding on both sides, it's those 8 px wide, and as many go on a line as fit (#3712). A warning's own are 16, and
     * 2 px of margin on each side.
     */
    private fun wrapRows(rowWidth: Int) {
        val column = maxOf(rowWidth, 1).toFloat() / columns
        val lines = ArrayList<MutableList<View>>()
        var free = 0f
        for (c in cells) {
            val view = c.view ?: return
            val width = maxOf(column, (if (c.warned) 20f else 8f) * ctx.dp)
            val weight = if (width == column) 1f else width / column
            if (c.weight != weight) {
                c.weight = weight
                if (c.lp.weight != 0f) c.lp.weight = weight
            }
            if (lines.isEmpty() || width > free + 0.01f) {
                lines += ArrayList<View>()
                free = maxOf(rowWidth, 1).toFloat()
            }
            lines.last() += view
            free -= width
        }
        if (lines.size == childCount && lines.indices.all { (getChildAt(it) as ViewGroup).childCount == lines[it].size }) return
        for (r in 0 until childCount) (getChildAt(r) as ViewGroup).removeAllViews()
        while (childCount > lines.size) removeViewAt(childCount - 1)
        while (childCount < lines.size) addRow()
        for ((r, line) in lines.withIndex()) for (view in line) (getChildAt(r) as ViewGroup).addView(view)
    }

    var rowsEnd = Float.NaN
        private set

    /** How many measures have shared the row into [columns] (a test proves a relayout ran them, #2933 review). */
    internal var columnPasses = 0
        private set

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            columnPasses++
            wrapRows(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
            columns(MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight)
        }
        place()
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun layOutFromOriginY() = onLayout(false, left, top, right, bottom)

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        snapIcons()
        alignText()
    }

    /**
     * Each name and state where GeckoView puts its box (#2933): `.entity div`, the item's content box in its
     * `calc(100% / columns)` column of the card's exact width ([ExactOrigin.exactWidthOf]), from the card's exact origin
     * ([ExactOrigin.of]). GeckoView draws the line from the box's exact left, glyphs at fractional positions, and clips it
     * at the box's right; a LinearLayout's whole-px columns put the box up to half a px off (census w150: 887.25 where
     * Vitro's view starts at 887). Each text gets the box's width ([GeckoCutText.exactBox], which cuts it), how far its
     * exact left is from where it's laid out ([GeckoCutText.textOriginPx]) and the exact right to clip at. Layout only:
     * the draw moves and clips the line without remeasuring it.
     */
    private fun alignText() {
        val card = rowGeometry() ?: return
        val dp = ctx.dp
        val fraction = ExactOrigin.ofY(card)
        var above = Int.MIN_VALUE
        for (c in cells) {
            if (c.warned) continue
            val line = c.name ?: c.icon ?: c.state ?: continue
            val cell = line.parent as? ViewGroup ?: continue
            val row = cell.parent as? LinearLayout ?: continue
            if (row.weightSum <= 0f || c.weight <= 0f) continue
            val colW = rowExact / row.weightSum
            val boxLeft = columnLeft(row, cell, c.weight) + c.lp.leftMargin + cell.paddingLeft
            val box = c.weight * colW - c.lp.leftMargin - c.lp.rightMargin - cell.paddingLeft - cell.paddingRight
            place(c.name, card, cardOrigin + boxLeft, box)
            place(c.state, card, cardOrigin + boxLeft, box)
            // Snap each baseline from its own exact top. The name and state share a face and size.
            val text = c.name ?: c.state ?: continue
            if (above == Int.MIN_VALUE) above = GeckoSnap.baselineInLine(text.paint, GeckoSnap.lineAu(text.paint, dp), dp)
            val origin = card.paddingTop - GeckoSnap.topIn(cell, card)
            c.name?.baselineAt(origin + GeckoSnap.snap(GeckoSnap.au(fraction + c.nameTop, dp) + above, dp))
            c.state?.baselineAt(origin + GeckoSnap.snap(GeckoSnap.au(fraction + c.stateTop, dp) + above, dp))
        }
    }

    // The card's row geometry for this layout pass ([rowGeometry]): where a row starts in the card (its left border and
    // hui-glance-card's 16 px), the row's exact width, and the card's exact origin. Fields: a pass allocates nothing.
    private var rowStart = 0f
    private var rowExact = 0f
    private var cardOrigin = 0f

    /**
     * The card this grid is in, with [rowStart], [rowExact] and [cardOrigin] set from it: the row's exact width is the
     * card's (its sections cell's, or its horizontal stack's share, #2919) less its borders and 16 px a side.
     */
    private fun rowGeometry(): CardSurface? {
        var p = parent
        while (p != null && p !is CardSurface) p = p.parent
        val card = p as? CardSurface ?: return null
        val insets = card.contentInsets
        rowStart = insets[0] + 16f * ctx.dp
        rowExact = (ExactOrigin.exactWidthOf(card) ?: card.width.toFloat()) - insets[0] - insets[2] - 2f * 16f * ctx.dp
        cardOrigin = ExactOrigin.of(card)
        return card
    }

    /**
     * The exact left of [cell]'s column in [row], px from the card's laid-out left ([rowGeometry]): `calc(100% /
     * columns)` of the row's exact width per unit of [weight]. A right-to-left row has its first item on the right, as
     * `.entities`' flex row does under `dir="rtl"`, so the columns after the cell come first (#2950 review).
     */
    private fun columnLeft(row: LinearLayout, cell: View, weight: Float): Float {
        var before = 0f
        for (i in 0 until row.indexOfChild(cell)) before += cellWeight(row.getChildAt(i))
        val start = if (pageRtl(row)) row.weightSum - before - weight else before
        return rowStart + start * rowExact / row.weightSum
    }

    /** [v] drawn and clipped where it's laid out again, no longer at an exact box ([place]). */
    private fun release(v: View?) {
        val t = v as? GeckoCutText ?: return
        t.clipAtExactBox = false
        t.textOriginPx = 0f
    }

    /** [v]'s box at [exactLeft] (px from [card]'s laid-out left), [box] px wide ([alignText]). */
    private fun place(v: View?, card: View, exactLeft: Float, box: Float) {
        val t = v as? GeckoCutText ?: return
        var laid = t.compoundPaddingLeft
        var cur: View = t
        while (cur !== card) {
            laid += cur.left
            cur = cur.parent as? View ?: return
        }
        t.placeExactBox(box)
        t.textOriginPx = exactLeft - laid
        t.clipAtExactBox = true
    }

    /** A cell's share of its row: its item's weight, as [Cell.weight] keeps it while a warning sets exact widths. */
    private fun cellWeight(cell: View): Float {
        for (c in cells) {
            val line = c.name ?: c.icon ?: c.state ?: continue
            if (line.parent === cell) return c.weight
        }
        return (cell.layoutParams as? LinearLayout.LayoutParams)?.weight ?: 1f
    }

    /**
     * Each icon's left edge where GeckoView snaps it: the `.entity` boxes are `calc(100% / columns)` of the exact row
     * (fractions of a px), the icon is centered in its box, and GeckoView rounds the icon's left to the nearest device
     * px from the card's exact origin ([ExactOrigin]: a card that starts between device pixels moves it too, #2843); a
     * LinearLayout's whole-px columns put it up to a px away (device parity case w672/m-glance-cover: four of the five
     * icons a px left of HA's). Placed where it's laid out, at whole px: again on the next pass, from where it is.
     */
    private fun snapIcons() {
        val card = rowGeometry() ?: return
        val dp = ctx.dp
        val icon24 = 24f * dp
        val fraction = ExactOrigin.ofY(card)
        for (c in cells) {
            val icon = c.icon ?: continue
            if (c.warned) continue
            val cell = icon.parent as? ViewGroup ?: continue
            val row = cell.parent as? LinearLayout ?: continue
            if (row.weightSum <= 0f || c.lp.weight <= 0f) continue
            val exact = columnLeft(row, cell, c.lp.weight) + c.lp.weight / 2f * rowExact / row.weightSum - icon24 / 2f
            var laidOut = 0
            var v: View = icon
            while (v !== card) {
                laidOut += v.left
                v = v.parent as? View ?: break
            }
            val dx = ExactOrigin.snap(cardOrigin, exact.toDouble()) - laidOut
            // Use the same app-unit grid as the baselines, even where a device px is 44 app units (220 dpi).
            val top = GeckoSnap.snap(GeckoSnap.au(fraction + c.iconTop, dp), dp)
            val dy = card.paddingTop + top - GeckoSnap.topIn(icon, card)
            if (dx != 0 || dy != 0) icon.layout(icon.left + dx, icon.top + dy, icon.right + dx, icon.bottom + dy)
        }
    }

    /**
     * Each line's box as the browser has it, to a fraction of a px: `.entity` is `calc(100% / columns)` of a [rowWidth]
     * px row, less its padding (and a warning's margins), where a LinearLayout gives each column whole px (88 and 87
     * of 175). GeckoView cuts a name at that box ([GeckoCutText.exactBox]): "Route…" in its 75.5 px, not "Router…".
     */
    private fun columns(rowWidth: Int) {
        val rows = LinkedHashMap<LinearLayout, MutableList<Cell>>()
        for (c in cells) {
            val line = c.name ?: c.icon ?: c.state ?: continue
            val cell = line.parent as? View ?: continue
            val row = cell.parent as? LinearLayout ?: continue
            if (row.weightSum <= 0f || c.weight <= 0f) continue
            rows.getOrPut(row) { ArrayList() } += c
        }
        for ((row, rowCells) in rows) {
            // A LinearLayout shares what's left after the items' margins, equally by weight. A warning's margin (`margin:
            // 0 2px`) isn't taken off its own column in CSS (`width: calc(100% / columns - 4px)`), so beside a warning
            // every item gets exact widths from the column edges, and the others keep their whole column: the item
            // beside it isn't 3 px narrower at 1.5x (t-glance-added-to-removed).
            val exact = rowCells.any { it.warned }
            var edge = 0f
            for (c in rowCells) {
                val line = c.name ?: c.icon ?: c.state ?: continue
                val cell = line.parent as View
                val from = rowWidth * edge / row.weightSum
                edge += c.weight
                val to = rowWidth * edge / row.weightSum
                val box = to - from - c.lp.leftMargin - c.lp.rightMargin - cell.paddingLeft - cell.paddingRight
                // A warning isn't placed at an exact box ([alignText] skips it): its lines go back to their own layout
                // and get the warning's box here, the ellipsis with it (t-glance-added-to-removed, #2933).
                if (c.warned) {
                    release(c.name)
                    release(c.state)
                }
                // Once laid out, a text's box comes from the card's exact width ([alignText]): set here again at each
                // measure, it would go back and forth with the layout's and ask for a layout every pass (#2933 review).
                c.name?.let { if (!it.clipAtExactBox) it.exactBox = box }
                c.state?.let { if (!it.clipAtExactBox) it.exactBox = box }
                if (exact) {
                    c.lp.width = (Math.round(to) - Math.round(from) - c.lp.leftMargin - c.lp.rightMargin).coerceAtLeast(0)
                    c.lp.weight = 0f
                } else if (c.lp.weight == 0f) {
                    c.lp.width = 0
                    c.lp.weight = c.weight
                }
            }
        }
    }

    private fun place() {
        val dp = ctx.dp
        val first = cells.firstOrNull()
        val line = (first?.name ?: first?.state)?.lineHeightPx ?: 0f
        var y = start()
        for (r in 0 until childCount) {
            val row = getChildAt(r) as? ViewGroup ?: continue
            val rowCells = cells.filter { c -> (c.name ?: c.icon ?: c.state)?.parent?.parent === row }
            fun px(f: Float) = Math.round(f)
            // An item: the name's line, the badge's 8 px margin and 8 px inside it, the 24 px icon, the same under it, the
            // state's line and the item's 12 px margin.
            fun height(c: Cell) = (if (showName) line else 0f) + (if (showIcon) 56f * dp else 0f) + (if (c.showsState) line else 0f) + 12f * dp
            // A warning item: 8 px round its name, its 24 px icon and its entity id ([c]'s lines are those the card shows).
            val warnedHeight = 2 * 8f * dp + (if (showName) line else 0f) + (if (showIcon) 24f * dp else 0f) + (if (showState) line else 0f)
            // The row is as tall as its tallest item, a warning's margin-box being its own height, and the others are
            // centered in it (`.entities { align-items: center }`): one without its state sits half a line lower.
            val rowHeight = rowCells.maxOfOrNull { if (it.warned) warnedHeight else height(it) } ?: warnedHeight
            for (c in rowCells) {
                if (c.warned) {
                    // A warning lays itself out (8 px all round, centered in its row): the same lines however it came
                    // to warn, so an entity that goes missing draws what a card built without it draws. Its edges are
                    // exact like an item's: 127.2 px tall at 1.5x (127, not the 128 three rounded lines add up to),
                    // its top where the row's height leaves it, rounded once.
                    val pad = 8f * dp
                    val top = y + (rowHeight - warnedHeight) / 2f
                    val cellTop = top + pad
                    val warnNameEnd = cellTop + if (showName) line else 0f
                    val warnIconEnd = warnNameEnd + if (showIcon) 24f * dp else 0f
                    val warnStateEnd = warnIconEnd + if (showState) line else 0f
                    c.lp.gravity = Gravity.TOP // a LinearLayout applies the top margin to TOP only
                    c.lp.topMargin = px(top) - px(y)
                    c.lp.bottomMargin = 0
                    (c.name?.layoutParams as? LinearLayout.LayoutParams)?.height = px(warnNameEnd) - px(cellTop)
                    (c.icon?.layoutParams as? LinearLayout.LayoutParams)?.height = px(warnIconEnd) - px(warnNameEnd)
                    (c.state?.layoutParams as? LinearLayout.LayoutParams)?.height = px(warnStateEnd) - px(warnIconEnd)
                    continue
                }
                val top = y + (rowHeight - height(c)) / 2f
                val nameEnd = top + if (showName) line else 0f
                val iconTop = nameEnd + if (showIcon) 16f * dp else 0f
                val iconEnd = iconTop + if (showIcon) 24f * dp else 0f
                val badgeEnd = iconEnd + if (showIcon) 16f * dp else 0f
                val stateEnd = badgeEnd + if (c.showsState) line else 0f
                val end = stateEnd + 12f * dp
                c.lp.topMargin = px(top) - px(y)
                (c.name?.layoutParams as? LinearLayout.LayoutParams)?.height = px(nameEnd) - px(top)
                (c.icon?.layoutParams as? LinearLayout.LayoutParams)?.let {
                    it.topMargin = px(iconTop) - px(nameEnd)
                    it.height = px(iconEnd) - px(iconTop)
                    it.bottomMargin = px(badgeEnd) - px(iconEnd)
                }
                c.nameTop = top
                c.iconTop = iconTop
                c.stateTop = badgeEnd
                (c.state?.layoutParams as? LinearLayout.LayoutParams)?.height = px(stateEnd) - px(badgeEnd)
                c.lp.bottomMargin = px(end) - px(stateEnd)
            }
            // A row of warnings only: each 8 px all round its name, its 24 px icon and its entity id, no margin.
            y = y + rowHeight
        }
        rowsEnd = y
    }
}

/**
 * One of hui-glance-card's `.entity div` lines: 14 px, centered on one line, `overflow: hidden; text-overflow:
 * ellipsis`. A line that doesn't fit is start-aligned, as CSS aligns a line that overflows (CSS Text 3, `text-align`),
 * and its "…" comes after that: the cut text starts at the div's left edge, not centered in it
 * (t-glance-added-to-removed: the warning's entity id). Where not even its first character fits before the "…"
 * ([EntityRowView.squeezes]), GeckoView drops the marker: the line is clipped at the div's box, so its first letters
 * show cut ("Liv" and "21" in a 150 px card's five columns).
 */
internal class GlanceLine(ctx: VitroCardContext) : GeckoCutText(ctx.context) {
    private var squeezed = false
    private var overflows = false

    init {
        // A name and a state take the page's paragraph: "C° 21.4" in a right-to-left page.
        pageParagraph = true
        val scaled = ctx.scaledSp(14f)
        textSize = scaled
        setTextColor(ctx.cardInk)
        cssTypeface = VitroFonts.typeface(ctx.context, Inter.REGULAR, scaled)
        includeFontPadding = false
        // GeckoView sets these lines without Roboto's "ff" and "ffi" ligatures though the card gives them no letter
        // spacing: HA's "Office Blind" is 72.13 CSS px (its letters apart: 72.08; the ligature: 70.92), so a 50 px
        // column shows "Office…" where Vitro's narrower "Office " fit its space, and a 15 px one "Of" where Vitro's
        // "Off" fit (w324 and w150 m-glance-cover, #1310).
        cssNoOptionalLigatures()
        maxLines = 1
        squeeze(false)
    }

    // Reserve the same scaled line box used to compute the baseline, down to Gecko's app unit.
    val lineHeightPx = if (ctx.scope.normalLines) {
        paint.fontMetrics.let { CssLineBoxSpan.normalLine(-it.ascent, it.descent, paint.textSize, paint.typeface)[0] }
    } else {
        GeckoSnap.lineAu(paint, ctx.dp).toFloat() / GeckoSnap.perPx(ctx.dp)
    }

    private fun squeeze(on: Boolean) {
        squeezed = on
        ellipsize = if (on) null else TextUtils.TruncateAt.END
        setHorizontallyScrolling(on)
        align()
    }

    private fun align() {
        gravity = if (squeezed || overflows) Gravity.START or Gravity.CENTER_VERTICAL else Gravity.CENTER
    }

    private fun check(width: Int) {
        // The box GlanceGrid gives it to a fraction of a px, else its own.
        val box = exactBox ?: (width - compoundPaddingLeft - compoundPaddingRight).toFloat()
        // Android's own cut ([NativeCut]) at that box: which characters stay may be a character or two off Gecko's.
        val keep = if (text.isEmpty() || box <= 0f) GeckoTextCut.WHOLE else keepAt(box)
        val on = text.isNotEmpty() && (box <= 0f || !pageRtl(this) && keep == GeckoTextCut.CLIP)
        val over = text.isNotEmpty() && box > 0f && keep != GeckoTextCut.WHOLE
        if (over != overflows) {
            overflows = over
            if (on == squeezed) align()
        }
        if (on != squeezed) squeeze(on)
    }

    /**
     * [NativeCut.keep] for the text at [box], kept for the next measure: a glance grid measures each line several times a
     * pass, and the cut measures the whole text two to four times (5.3% of the S1's main thread on the heavy view).
     */
    private fun keepAt(box: Float): Int {
        if (box == keptBox && keptSize == paint.textSize && keptFace === paint.typeface && keptSpacing == paint.letterSpacing &&
            keptFeatures == paint.fontFeatureSettings && TextUtils.equals(keptText, text)) return kept
        kept = NativeCut.keep(text, paint, box)
        keptText = text.toString()
        keptBox = box
        keptSize = paint.textSize
        keptFace = paint.typeface
        keptSpacing = paint.letterSpacing
        keptFeatures = paint.fontFeatureSettings
        return kept
    }

    private var kept = GeckoTextCut.WHOLE
    private var keptText: String? = null
    private var keptBox = Float.NaN
    private var keptSize = 0f
    private var keptFace: android.graphics.Typeface? = null
    private var keptSpacing = 0f
    private var keptFeatures: String? = null

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) check(MeasureSpec.getSize(widthMeasureSpec))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onTextChanged(text: CharSequence?, start: Int, lengthBefore: Int, lengthAfter: Int) {
        super.onTextChanged(text, start, lengthBefore, lengthAfter)
        // A fixed-size line isn't measured again for new text.
        if (width > 0) check(width)
    }
}

internal object GlanceCardSpec : CardSpec(
    type = "glance",
    build = { GlanceCardView(ctx, card) },
    masonry = MasonrySize.Static {
        val lines = listOf("show_icon", "show_name", "show_state").count { raw.defaultOn(it) }
        val rows = Math.ceil(card.entities().size / raw.optInt("columns", 5).coerceAtLeast(1).toDouble()).toInt()
        (if (titled()) 2 else 0) + lines * rows
    },
    fullHeight = true,
)
