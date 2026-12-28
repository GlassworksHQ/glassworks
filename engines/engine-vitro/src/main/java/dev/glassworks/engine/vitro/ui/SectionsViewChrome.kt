/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.ViewHeader
import dev.glassworks.engine.vitro.theme.ThemeResolver
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * HA's sections view as a whole (`hui-sections-view.ts`): the `.wrapper`, padded by the column gap and at most
 * `--column-count` columns wide, centered; in it the view's header ([buildViewHeader], `hui-view-header`, `padding-top:
 * var(--row-gap)`), then the `.container` grid, `--row-gap` above and below: the sections ([buildSectionsLayout]) in
 * `--content-column-count` columns, and the sidebar (`hui-view-sidebar`) in one more column at the end. With a single
 * column (`_maxColumns <= 1`) the two stack, the sidebar under the sections at full width, or, when the sidebar labels
 * both tabs, they show one at a time, by HA's tab switcher floating over the bottom ([SidebarTabsView]). A sidebar
 * hidden by its `visibility` takes no column, and the sections take its room (and no tabs show).
 *
 * The view's column count is HA's `_maxColumns` (as many columns of `--column-min-width` as fit, at most `max_columns`),
 * which the view's cards and sections read in `view_columns` conditions ([CardScope.viewColumns]).
 */
internal fun VitroView.buildSectionsView(view: ViewConfig, ctx: VitroCardContext): View {
    val widthDp = sectionsWidthDp()
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val colGap = if (widthDp <= 600) dim("ha-view-sections-narrow-column-gap", 8f) else dim("ha-view-sections-column-gap", 32f)
    val rowGap = dim("ha-view-sections-row-gap", 24f)
    val maxColumns = sectionsMaxColumns(view, ctx, widthDp)
    // Before anything is built: the header, the sidebar and the sections all check `view_columns` against it.
    ctx.scope.viewColumns = maxColumns
    // hui-view-header.ts uses a viewport media query. Only the grid loses the dock width.
    val viewport = this.viewport.widthDp
    val header = buildViewHeader(view, ctx, viewport)
    // The sidebar's cards below the first screen wait for chunks as the sections' do ([SectionSlices]): planned as one
    // column of its sections, stacked, their chunks queued with the sections' by their tops. Planned where it is: beside
    // the sections from the top, or on a single column under them (from where their plan ends, the badges counted
    // there); a sidebar its `visibility` hides now has no place, so its cards wait.
    val sideSteps = ArrayList<Pair<Int, CardStep>>()
    val stacked = maxColumns <= 1
    // `useSidebarTabs`: a single column and a sidebar labelling both tabs (while it shows: [SectionsViewLayout.tabsUsed]).
    // Its tab shows it where the sections start; the content's hides it.
    val tabbed = stacked && view.sidebar?.tabbed == true
    val sideTabChosen = tabbed && viewCache.viewKey(view) in viewCache.sidebarTabs
    // The pinned cards (card-mod `position: fixed`) each part sends to the overlay, by where they start in it.
    val pins = scheduler.pendingPinned
    val sidePinsFrom = pins?.size ?: 0
    val sidebar = view.sidebar?.let { sb ->
        val drawSidebarBackground = HaRelease.has(HaChange.SECTION_SIDEBAR_BACKGROUND, ctx.haConfig())
        val none = dev.glassworks.engine.vitro.model.ViewHeader.NONE
        val sideSections = if (drawSidebarBackground) sb.sections else sb.sections.map { it.copy(background = null) }
        val sideView = view.copy(sections = sideSections, sidebar = null, header = none, badges = if (stacked) emptyList() else view.badges)
        val slicing = scheduler.pendingSteps != null && scheduler.sliceSections && sb.sections.isNotEmpty()
        val sideStart = if (slicing && stacked && !tabbed) {
            IntArray(1).also { sectionSlices(view.copy(sidebar = null, header = none), ctx, { 1 }, rowGap, bottom = it) }[0]
        } else {
            0
        }
        val sideSlices = if (slicing) {
            val hidden = if (ctx.holds(sb.visibility) && (!tabbed || sideTabChosen)) emptySet() else sb.sections.indices.toSet()
            sectionSlices(sideView, ctx, { 1 }, rowGap, gone = hidden, startPx = sideStart, quiet = hidden)
        } else {
            null
        }
        val sideViews = ArrayList<HaGridLayout>()
        // Built first, but numbered after the main grid in CardRouter.viewRoots.
        var cardOffset = view.sections.sumOf { it.cards.size }
        SidebarColumn(context, px(rowGap)).apply {
            for ((i, sec) in sb.sections.withIndex()) {
                // A sidebar section is one column wide, whatever its `column_span` (`hui-view-sidebar`'s flex column),
                // and hidden with the sidebar: its pinned cards leave the overlay with it.
                val inner = buildSection(
                    sec, ctx, 1, cardOffset, sideSlices?.get(i), sideSteps,
                    outerVisibility = sb.visibility, drawBackground = drawSidebarBackground,
                )
                cardOffset += sec.cards.size
                wrapConditions(sec.visibility, inner, ctx, contentShown = { !sectionContentHidden(sec, inner) }, onRecheck = { r -> inner.onChildVisibilityChanged = { snap -> r(snap) } })
                addView(inner, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                sideViews += inner
            }
            wrapConditions(sb.visibility, this, ctx)
            // A sidebar section that hid itself as it built: the ones below come up, as the sections' do.
            if (sideSlices != null) settleHiddenSections(sideView, ctx, { 1 }, rowGap, sideViews, sideSlices, sideSteps, sideStart)
        }
    }
    val contentPinsFrom = pins?.size ?: 0
    var frame: SectionsViewLayout? = null
    val content = buildSectionsLayout(view, ctx, widthDp, sidebarShown = { sidebar != null && sidebar.visibility != View.GONE },
        onColumns = { total -> frame?.columnCount = total }, extraSteps = sideSteps)
    val footer = buildViewFooter(view, ctx)
    // HA's Energy panel sets the maximum to 100% of the space available at each measure.
    val maxPx = if (drawnDashboard() == dev.glassworks.engine.vitro.model.EnergyPanel.PANEL) null
        else dim("ha-view-sections-column-max-width", 500f) * dp
    val built = SectionsViewLayout(context, colGap * dp, px(rowGap), maxPx, content, header, sidebar, tabbed, footer).apply {
        singleColumn = maxColumns <= 1
        // `.content` and `hui-view-sidebar`'s `padding-bottom: calc(var(--ha-space-14) + var(--ha-space-3))`: room for the pill.
        tabsPadPx = px(56f + 12f)
    }
    frame = built
    if (tabbed) {
        // A tab's pinned cards are inside it in HA, so the hidden tab's (`display: none`) aren't drawn: each goes in a
        // box of its tab's in the overlay, which the tabs show and hide.
        if (pins != null) {
            built.sidePins = boxPins(pins, sidePinsFrom, contentPinsFrom)
            built.contentPins = boxPins(pins, contentPinsFrom, pins.size)
        }
        built.tabs = buildSidebarTabs(view, ctx, built)
        // A tab shown or hidden runs or pauses its islands, as a view shown or hidden does.
        built.onTabApplied = { built.post { updateIslandsShown() } }
    }
    // The grid counted its columns as it was built (the sidebar's included): the frame takes the same count.
    content.onChildVisibilityChanged?.invoke(true)
    // The sidebar shown or hidden: the sections take its column or give it back, and its tab shows or goes.
    sidebar?.onShownChanged = { content.onChildVisibilityChanged?.invoke(true); built.sidebarShownChanged() }
    // HA's `_maxColumns` follows the view's width (a rotation, a split screen, a dock), and its grid, its sidebar's place
    // and its `view_columns` conditions with it. The view fills the window after the dock. When a layout
    // finds that the space now fits a different column count than this tree was built for, the view is
    // built again (#1646): rare, and it keeps all of them, and every other reader of the count, agreeing. The build and
    // this check read the same width, so a rebuild settles at once. Asked once per tree, posted; a layout pass at the
    // same count does nothing.
    var asked = false
    built.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (asked) return@addOnLayoutChangeListener
        val w = sectionsWidthDp()
        val viewportNow = this@buildSectionsView.viewport.widthDp
        val headerChanged = view.header.layout == "responsive" && (viewport >= 768) != (viewportNow >= 768)
        if (w <= 0 || (!headerChanged && sectionsMaxColumns(view, ctx, w) == maxColumns)) return@addOnLayoutChangeListener
        asked = true
        post { if (built.isAttachedToWindow) rebuildForColumns(view.index) }
    }
    return built
}

/**
 * The pinned cards [pins] holds from [from] to [to], each put in a box of its own that takes its place in the overlay,
 * so a tab hides its pinned cards without touching their own visibility (their sections' conditions).
 */
private fun VitroView.boxPins(pins: MutableList<Pair<View, FrameLayout.LayoutParams>>, from: Int, to: Int): List<View> =
    (from until to).map { i ->
        val (card, lp) = pins[i]
        fun fill(size: Int) = if (size == ViewGroup.LayoutParams.WRAP_CONTENT) ViewGroup.LayoutParams.WRAP_CONTENT else ViewGroup.LayoutParams.MATCH_PARENT
        val box = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            addView(card, FrameLayout.LayoutParams(fill(lp.width), fill(lp.height)))
        }
        pins[i] = box to lp
        box
    }

/**
 * HA's tab switcher for [view]'s sidebar on a single column ([SidebarTabsView]), in the view's overlay (`position:
 * fixed`): 12 px over the bottom, centered. The tab chosen is the view's ([ViewCache.sidebarTabs], as HA keeps it in the
 * page's history state), and each tab keeps its own scroll, as HA's `_toggleView` restores it.
 */
private fun VitroView.buildSidebarTabs(view: ViewConfig, ctx: VitroCardContext, frame: SectionsViewLayout): SidebarTabsView {
    val sb = view.sidebar!!
    val key = viewCache.viewKey(view)
    // Kept with the tab chosen, so a view built again (a theme, a locale, a column count) keeps both tabs' scrolls.
    val scrollTops = viewCache.sidebarScrolls.getOrPut(key) { IntArray(2) }
    // A sidebar its conditions hide as it's built has no tab: the content's is the one shown when it shows again, as
    // the live hide path leaves it (`_sidebarTabActive = false`).
    if (frame.sidebar?.visibility == View.GONE) viewCache.sidebarTabs -= key
    val chosen = key in viewCache.sidebarTabs
    // This view's own scroll, wherever it is (a view shown later, or cached behind another), never the one on screen.
    fun ownScroll() = generateSequence(frame.parent) { it.parent }.filterIsInstance<android.widget.ScrollView>().firstOrNull()
    val tabs = SidebarTabsView(ctx, sb.contentLabel!!, sb.sidebarLabel!!, chosen) { side ->
        if (side) viewCache.sidebarTabs += key else viewCache.sidebarTabs -= key
        val scroll = ownScroll()
        scroll?.let { scrollTops[if (side) 0 else 1] = it.scrollY }
        frame.sidebarTab = side
        // Once the tab shown is laid out: scrolled before, the other tab's height would clamp it.
        scroll?.let { scrollOnLayout(it, scrollTops[if (side) 1 else 0]) }
    }
    frame.sidebarTab = chosen
    if (frame.footer != null) {
        // In HA `hui-view-footer` sits at z-index 4 above `.sidebar-tabs` (z-index 1): host the tab switcher inside
        // the sections frame right before the footer instead of the overlay so the footer paints and handles taps first.
        frame.hostTabsUnderFooter(tabs, px(12f))
    } else {
        scheduler.pendingPinned?.add(tabs to FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = px(12f)
        })
    }
    return tabs
}

/**
 * The sections view [index] laid out at a width with another column count ([buildSectionsView]): built again, the one
 * on screen now, one kept aside (the cache) when it's shown next.
 */
internal fun VitroView.rebuildForColumns(index: Int) {
    if (index != currentViewIndex || webViewIndex != null) {
        viewCache.staleViews += index
        return
    }
    // HA re-lays its sections out in place, so the page stays about where it was: the new tree keeps the same share of
    // its scroll range, applied once it has laid out with a range to scroll.
    fun range(s: android.widget.ScrollView) = (s.getChildAt(0)?.height ?: 0) - s.height
    val share = currentScroll()?.let { s -> range(s).takeIf { it > 0 }?.let { s.scrollY.toFloat() / it } } ?: 0f
    renderView(index, forceRebuild = true, pushHistory = false, inPlace = true)
    if (share <= 0f) return
    val scroll = currentScroll() ?: return
    scroll.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
        override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, ol: Int, ot: Int, or: Int, ob: Int) {
            val now = range(scroll)
            if (now <= 0) return
            scroll.removeOnLayoutChangeListener(this)
            scroll.scrollTo(0, Math.round(share * now))
        }
    })
}

// Subtract physical pixels before rounding once, both at construction and on resize.
private fun VitroView.sectionsWidthDp() = viewport.css(viewport.widthPx - sidebar.inset).toInt()

/** `hui-sections-view.ts` `_maxColumns`: as many columns of `--column-min-width` as fit [widthDp], at most `max_columns`. */
internal fun VitroView.sectionsMaxColumns(view: ViewConfig, ctx: VitroCardContext, widthDp: Int): Int {
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val colGap = if (widthDp <= 600) dim("ha-view-sections-narrow-column-gap", 8f) else dim("ha-view-sections-column-gap", 32f)
    val minW = dim("ha-view-sections-column-min-width", 320f)
    val fit = kotlin.math.floor((widthDp - 2 * colGap + colGap) / (minW + colGap)).toInt().coerceAtLeast(1)
    return minOf(fit, view.maxColumns).coerceAtLeast(1)
}

/**
 * HA's view header (`hui-view-header.ts`), or null when the view has neither a header card nor badges: the card in
 * `.heading` (at most 700 px wide, `min-height` of an XL line, its markdown aligned by `--card-text-align`) and the
 * badges, laid out by [ViewHeader.layout] ([ViewHeaderLayout]).
 */
internal fun VitroView.buildViewHeader(view: ViewConfig, ctx: VitroCardContext, widthDp: Int): View? {
    val h = view.header
    if (h.card == null && view.badges.isEmpty()) return null
    val row = h.layout == "responsive" && widthDp >= 768 && h.card != null
    val heading = h.card?.let { card ->
        // `.layout.center .heading { --card-text-align: center }`, `start` everywhere else.
        val align = if (h.layout == "center") "center" else "start"
        val cardCtx = VitroCardContext(ctx.session, ctx.scope.withTheme(ctx.theme.copy(vars = ctx.theme.vars + ("card-text-align" to align))))
        val vars = ctx.theme.vars
        // The header isn't in a grid section: its card inherits the view's `--row-height` and `--row-gap`
        // (hui-sections-view.ts:548-549), not a grid's (#3437 review).
        cardCtx.scope.cardVars = cardCtx.scope.cardVars + mapOf(
            "row-height" to (vars["ha-view-sections-row-height"] ?: "56px"),
            "row-gap" to (vars["ha-view-sections-row-gap"] ?: "24px"),
        )
        // `--ha-font-size-xl` is 20 px in HA's theme: the heading at least 28 px.
        val xl = ThemeResolver.parseDimensionDp(vars["ha-font-size-xl"], 20f)
        val condensed = vars["ha-line-height-condensed"]?.trim()?.toFloatOrNull() ?: 1.2f
        FrameLayout(context).apply {
            minimumHeight = px(xl * condensed + 4f)
            val headingCard = wrapVisibility(card, buildCard(card, cardCtx, false), cardCtx)
            clarity?.cardBuilt(scheduler.buildingIndex, view.allSections.sumOf { it.cards.size }, card, headingCard)
            addView(headingCard, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }
    // `--badges-aligmnent`: flex-start, center in the centered layout, flex-end beside the card in the responsive row.
    val badgeGravity = when {
        row -> Gravity.END
        h.layout == "center" -> Gravity.CENTER_HORIZONTAL
        else -> Gravity.START
    }
    // `badges_wrap`: HA's default `wrap` goes on to more rows, `scroll` keeps one scrolling row, but not beside the card.
    val badges = if (view.badges.isEmpty()) null else buildBadgeBar(view.badges, ctx, gravity = badgeGravity or Gravity.CENTER_VERTICAL, wrap = h.badgesWrap != "scroll" || row)
    return ViewHeaderLayout(
        context, heading, badges,
        center = h.layout == "center", row = row, badgesTop = h.badgesPosition == "top",
        gapV = px(16f), gapH = px(8f), headingMax = px(700f),
    )
}

/**
 * `hui-view-header`'s `.layout`, a flex box: a column of the heading and the badges, 16 px apart (the badges first with
 * `badges_position: top`), each at the start or, [center]ed, in the middle; or with [row] (`responsive` from 768 px
 * wide) a row, 8 px apart, the two sharing the width (`flex: 1`, the heading at most [headingMax]) and aligned at the
 * bottom (the top with the badges on top). Hidden (no room, no gap) while the card is hidden and no badge shows.
 */
internal class ViewHeaderLayout(
    context: Context,
    private val heading: ViewGroup?,
    private val badges: View?,
    private val center: Boolean,
    private val row: Boolean,
    private val badgesTop: Boolean,
    private val gapV: Int,
    private val gapH: Int,
    private val headingMax: Int,
) : ViewGroup(context) {
    init {
        heading?.let { addView(it) }
        badges?.let { addView(it) }
    }

    /** `.heading:has(> *[hidden])`: the card inside it hidden hides it. */
    private fun headingShown() = heading != null && heading.getChildAt(0)?.visibility == View.VISIBLE

    /** `badges.every(hidden)`: no pill shows. */
    private fun badgesShown(): Boolean {
        val scroll = badges as? ViewGroup ?: return false
        val pills = scroll.getChildAt(0) as? ViewGroup ?: return false
        return (0 until pills.childCount).any { pills.getChildAt(it).visibility == View.VISIBLE }
    }

    /** `hui-view-header`'s `hidden`: nothing to show. */
    fun shown(): Boolean = headingShown() || badgesShown()

    /** The shown header card container (`.heading` in `hui-view-header`), or null when no header card shows (#2259). */
    internal val headerCardSlot: View?
        get() = heading?.takeIf { headingShown() && it.width > 0 && it.height > 0 }

    private val order get() = listOfNotNull(heading?.takeIf { headingShown() }, badges?.takeIf { badgesShown() }).let { if (badgesTop && !row) it.reversed() else it }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (i in 0 until childCount) if (getChildAt(i) !in order) getChildAt(i).measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.EXACTLY), unspecified)
        val shownNow = order
        var h = 0
        if (row && shownNow.size == 2) {
            // flex: 1 each, from a basis of 0: half the width apiece, the heading capped and the badges taking the rest.
            val half = (w - gapH) / 2
            val headingW = min(half, headingMax)
            heading!!.measure(exactly(headingW), unspecified)
            badges!!.measure(exactly(w - gapH - headingW), unspecified)
            h = max(heading.measuredHeight, badges.measuredHeight)
        } else {
            shownNow.forEachIndexed { i, c ->
                c.measure(exactly(if (c === heading) min(w, headingMax) else w), unspecified)
                h += c.measuredHeight + if (i > 0) gapV else 0
            }
        }
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val shownNow = order
        val asRow = row && shownNow.size == 2
        if (asRow) {
            val h = b - t
            // align-items: flex-end, or flex-start with the badges on top.
            fun top(c: View) = if (badgesTop) 0 else h - c.measuredHeight
            heading!!.layout(0, top(heading), heading.measuredWidth, top(heading) + heading.measuredHeight)
            val bx = heading.measuredWidth + gapH
            badges!!.layout(bx, top(badges), bx + badges.measuredWidth, top(badges) + badges.measuredHeight)
        } else {
            var y = 0
            for (c in shownNow) {
                val x = if (center) (w - c.measuredWidth) / 2 else 0
                c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
                y += c.measuredHeight + gapV
            }
        }
        // `.layout`'s flex row and column start at the inline start: the right, in a right-to-left page. A centered
        // column stays put: CSS centers it either way, and mirroring `(w - cw) / 2`, rounded down, moved it 1 px (#3104).
        if (pageRtl(this) && (asRow || !center)) mirrorChildrenNow(this)
    }

    private fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), MeasureSpec.EXACTLY)
}

/**
 * `hui-view-sidebar`'s `.container`: its sections stacked, `--row-gap` apart (a hidden one takes no gap). Tells
 * [onShownChanged] when its `visibility` conditions show or hide it, so the sections give or take its column.
 */
internal class SidebarColumn(context: Context, rowGapPx: Int) : LinearLayout(context) {
    var onShownChanged: (() -> Unit)? = null

    /** A section's params: they carry its exact-top fraction ([ExactOrigin.ofY]), which its rows round from (#3009). */
    class SectionParams : LinearLayout.LayoutParams, ExactOrigin.CarrierY {
        override var originFractionY = 0f
        internal var remeasureY = false

        constructor(source: ViewGroup.LayoutParams) : super(source)
        constructor(source: LinearLayout.LayoutParams) : super(source)
    }

    init {
        orientation = VERTICAL
        // HA's sections are `overflow: visible`: a card that spills past its section (layout-card's tracks) draws on.
        clipChildren = false
        clipToPadding = false
        showDividers = SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setSize(0, rowGapPx) }
    }

    override fun setVisibility(visibility: Int) {
        val changed = visibility != this.visibility
        super.setVisibility(visibility)
        if (changed) onShownChanged?.invoke()
    }

    override fun checkLayoutParams(p: ViewGroup.LayoutParams?): Boolean = p is SectionParams
    override fun generateLayoutParams(p: ViewGroup.LayoutParams?): LayoutParams = when (p) {
        is LinearLayout.LayoutParams -> SectionParams(p)
        null -> SectionParams(generateDefaultLayoutParams())
        else -> SectionParams(p)
    }

    private var settlingY = false
    private val layOutAgainY = ArrayList<View>()

    override fun measureChildWithMargins(child: View, widthSpec: Int, widthUsed: Int, heightSpec: Int, heightUsed: Int) {
        if (settlingY) {
            val lp = child.layoutParams as? SectionParams
            if (lp == null || !lp.remeasureY) return
            lp.remeasureY = false
        }
        super.measureChildWithMargins(child, widthSpec, widthUsed, heightSpec, heightUsed)
    }

    // Each section's exact-top fraction, which its rows round from: a new one measures them again (#3009). As tall as
    // its sections' exact heights, which [onLayout] moves them by (#3007 review).
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        ExactHeight.settleFractionsY(
            this,
            onLayOutAgain = { c -> if (c !in layOutAgainY) layOutAgainY += c },
            onRemeasure = { c -> (c.layoutParams as? SectionParams)?.remeasureY = true },
        ) {
            settlingY = true
            try {
                super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            } finally {
                settlingY = false
            }
        }
        if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) return
        val grow = ExactHeight.grownBy(this)
        if (grow != 0) setMeasuredDimension(measuredWidth, measuredHeight + grow)
    }

    // A section a fraction of a px tall (a heading's) moves the ones under it as GeckoView does (#3005).
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        ExactHeight.stack(this)
        for (i in layOutAgainY.indices) ExactOrigin.layOutReaders(layOutAgainY[i])
        layOutAgainY.clear()
    }
}

/**
 * The sections view's `.wrapper` and `.container` ([buildSectionsView]): [header] on top, then [content] (the sections
 * grid) and [sidebar], in [columnCount] columns at most `--column-max-width` ([columnMaxPx]) each.
 */
internal class SectionsViewLayout(
    context: Context,
    private val colGap: Float,
    private val rowGap: Int,
    private val columnMaxPx: Float?,
    val content: View,
    val header: View?,
    val sidebar: View?,
    /** The sidebar labels both tabs on a single column: the content and the sidebar each sit in a box the tabs hide. */
    private val tabbable: Boolean = false,
    val footer: ViewFooterLayout? = null,
) : ViewGroup(context), BottomInsetTarget {
    private fun box(child: View): View = if (!tabbable) child else FrameLayout(context).apply {
        clipChildren = false
        clipToPadding = false
        addView(child)
    }

    private val contentBox = box(content)
    private val sideBox = sidebar?.let(::box)

    /** HA's tab switcher ([SidebarTabsView]): shown while the tabs are in use ([tabsUsed]). */
    var tabs: SidebarTabsView? = null
        set(value) {
            field = value
            applyTab()
        }

    /** The content's and the sidebar's pinned cards' boxes in the overlay ([boxPins]): shown with their tab. */
    var contentPins: List<View> = emptyList()
    var sidePins: List<View> = emptyList()

    /** Runs after the tabs show one part and hide the other ([applyTab]). */
    var onTabApplied: (() -> Unit)? = null

    /** The room the content and the sidebar leave under them for the tab switcher, while it's used. */
    var tabsPadPx = 0

    /** Exposed for [InsetScrollView] D-pad scrolling below a sticky footer. */
    internal val rowGapPx: Int get() = rowGap

    /** Tab switcher hosted inside this layout right before [footer] so the footer draws and receives taps on top. */
    internal var inlineTabs: SidebarTabsView? = null
        private set
    private var inlineTabsBottomMarginPx = 0
    private var bottomInsetPx = 0

    internal fun hostTabsUnderFooter(tabsView: SidebarTabsView, bottomMarginPx: Int) {
        inlineTabs = tabsView
        inlineTabsBottomMarginPx = bottomMarginPx
        val idx = footer?.let(::indexOfChild)?.takeIf { it >= 0 } ?: childCount
        addView(tabsView, idx)
    }

    /** The sidebar's tab is the one shown ([tabsUsed]); else the content's. */
    var sidebarTab = false
        set(value) {
            field = value
            applyTab()
            requestLayout()
        }

    /** `useSidebarTabs`: a single column, the sidebar shown, both tabs labelled. */
    fun tabsUsed() = tabbable && singleColumn && sidebarShown()

    /** The sidebar shown or hidden: hidden, its tab goes, and the content's is the one shown (`_sidebarTabActive = false`). */
    fun sidebarShownChanged() {
        if (!sidebarShown() && sidebarTab) {
            sidebarTab = false
            tabs?.choose(false)
        }
        applyTab()
    }

    private fun applyTab() {
        if (!tabbable) return
        val used = tabsUsed()
        contentBox.visibility = if (used && sidebarTab) View.GONE else View.VISIBLE
        sideBox?.visibility = if (used && !sidebarTab) View.GONE else View.VISIBLE
        contentPins.forEach { it.visibility = contentBox.visibility }
        sidePins.forEach { it.visibility = sideBox?.visibility ?: View.VISIBLE }
        onTabApplied?.invoke()
        tabs?.visibility = if (used) View.VISIBLE else View.GONE
    }

    /** `--column-count`: the sections' columns, and the sidebar's while it shows. */
    var columnCount: Int = 1
        set(value) {
            if (field != value) {
                field = value
                requestLayout()
            }
        }

    /** `_maxColumns <= 1`: the sidebar goes under the sections. */
    var singleColumn = false

    init {
        // HA's `.wrapper` and `.container` clip nothing: a card spilling past its section paints over the view's
        // padding (layout-card's tracks wider than a 150 px section), as it did when the sections grid spanned it.
        clipChildren = false
        clipToPadding = false
        header?.let { addView(it) }
        addView(contentBox)
        sideBox?.let { addView(it) }
        footer?.let { addView(it) }
    }

    override fun applyBottomInset(px: Int) {
        if (bottomInsetPx != px) {
            bottomInsetPx = px
            if (inlineTabs != null) requestLayout()
        }
        footer?.bottomInsetPx = px
    }

    private var cover: android.graphics.Rect? = null

    override fun applyBottomCover(area: android.graphics.Rect?) {
        cover = area
        updateStickyFooter()
    }

    /** How far over the bottom [v] sticks, px: [gap], or more where the app covers it there ([BottomCover]), [box] being the part of it that's seen. */
    private fun stickyGap(v: View, box: View, gap: Int): Int {
        val area = cover ?: return gap
        val scroller = parent as? View ?: return gap
        val at = IntArray(2).also(scroller::getLocationInWindow)
        val bottom = at[1] + scroller.height
        val left = at[0] + this.left + v.left + if (box === v) 0 else box.left
        val top = bottom - gap - v.height + if (box === v) 0 else box.top
        return if (area.intersects(left, top, left + box.width, top + box.height)) bottom - area.top else gap
    }

    /**
     * The view's sections in HA's document order, as its card slots go (`hui-grid-section` after `hui-grid-section`):
     * the view's own, hidden ones in place, then the sidebar's while it shows (with the tabs, the shown tab's alone).
     */
    fun sectionsInDocumentOrder(): List<View> {
        // With the tabs, only the tab shown: the other is `display: none`.
        val tabbed = tabsUsed()
        val own = (content as? ViewGroup)?.takeIf { !(tabbed && sidebarTab) }?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty()
        val side = (sidebar as? ViewGroup)?.takeIf { sidebarShown() && !(tabbed && !sidebarTab) }?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty()
        return own + side
    }

    /**
     * Every section in the order they were built: the sidebar's first ([buildSectionsView] builds it before the grid),
     * shown or not, then the grid's. Pinned cards enter the overlay in this order ([pinIfFixed]).
     */
    fun sectionsInBuildOrder(): List<View> {
        val own = (content as? ViewGroup)?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty()
        val side = (sidebar as? ViewGroup)?.let { g -> (0 until g.childCount).map(g::getChildAt) }.orEmpty()
        return side + own
    }

    private fun headerShown() = header != null && header.visibility != View.GONE && (header as? ViewHeaderLayout)?.shown() != false
    private fun sidebarShown() = sidebar != null && sidebar.visibility != View.GONE
    private fun footerShown() = footer != null && footer.visibility != View.GONE && footer.shown()

    private var headerTop = 0
    private var bodyTop = 0
    private var innerLeft = 0
    private var innerWidth = 0

    /** Where the sections' grid starts: [innerLeft], or past the sidebar in a right-to-left page. */
    private var contentLeft = 0
    private var sideTop = 0
    private var sideLeft = 0

    // The tab frame can keep the same whole-px spec while the grid's fraction changes (639 px at 700/701 px).
    private fun contentBounds(start: Double, span: Double) {
        if ((content as? HaGridLayout)?.sectionBounds(start, span) == true && contentBox !== content) contentBox.forceLayout()
    }

    private fun sidebarBounds(start: Double, span: Double) {
        val column = sidebar as? SidebarColumn ?: return
        var changed = false
        for (i in 0 until column.childCount) {
            val grid = column.getChildAt(i) as? HaGridLayout ?: continue
            if (grid.visibility != View.GONE && grid.sectionBounds(start, span)) changed = true
        }
        if (changed) { column.forceLayout(); if (sideBox !== column) sideBox?.forceLayout() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val unspecified = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val cols = columnCount.coerceAtLeast(1)
        // A 24 CSS px gap at 213 dpi is 31.95 px. Cutting every gap to 31 loses nearly
        // three pixels across four columns. Snap the two edges of each box on the page.
        val gap = colGap.toDouble()
        val avail = (width - 2 * gap).coerceAtLeast(0.0)
        val span = columnMaxPx?.let { min(avail, cols * it.toDouble() + (cols - 1) * gap) } ?: avail
        val start = gap + (avail - span) / 2
        innerLeft = ExactOrigin.roundHalfUp(start)
        innerWidth = ExactOrigin.roundHalfUp(start + span) - innerLeft
        contentLeft = innerLeft
        val docked = sidebarShown() && !singleColumn && !tabsUsed()
        if (!docked) { contentBounds(start, span); if (sidebarShown()) sidebarBounds(start, span) }
        var y = 0
        if (headerShown()) {
            header!!.measure(exactly(innerWidth), unspecified)
            headerTop = rowGap
            y = rowGap + header.measuredHeight
        } else {
            header?.measure(exactly(innerWidth), unspecified)
        }
        y += rowGap
        bodyTop = y
        if (tabsUsed()) {
            // One tab at a time, where the content starts, with room under it for the pill.
            contentBox.measure(exactly(innerWidth), unspecified)
            sideBox!!.measure(exactly(innerWidth), unspecified)
            sideTop = bodyTop
            sideLeft = innerLeft
            y += (if (sidebarTab) sideBox.measuredHeight else contentBox.measuredHeight) + tabsPadPx
        } else if (docked) {
            // `[content-start] repeat(content columns, 1fr) [sidebar-start] 1fr`, the column gap between every two: the
            // content's columns and one more, whatever `--column-count` (a sidebar beside sections all hidden: one
            // column's width split in two, as HA's grid does).
            val contentCols = (cols - 1).coerceAtLeast(1)
            val track = ((span - contentCols * gap) / (contentCols + 1)).coerceAtLeast(0.0)
            val body = (span - gap - track).coerceAtLeast(0.0)
            val side = (span - body - gap).coerceAtLeast(0.0)
            val rtl = pageRtl(this)
            val contentStart = if (rtl) start + side + gap else start
            val sideStart = if (rtl) start else start + body + gap
            contentLeft = ExactOrigin.roundHalfUp(contentStart)
            sideLeft = ExactOrigin.roundHalfUp(sideStart)
            contentBounds(contentStart, body)
            sidebarBounds(sideStart, side)
            contentBox.measure(exactly(ExactOrigin.roundHalfUp(contentStart + body) - contentLeft), unspecified)
            sideBox!!.measure(exactly(ExactOrigin.roundHalfUp(sideStart + side) - sideLeft), unspecified)
            sideTop = bodyTop
            y += max(contentBox.measuredHeight, sideBox.measuredHeight)
        } else {
            contentBox.measure(exactly(innerWidth), unspecified)
            y += contentBox.measuredHeight
            if (sidebarShown()) {
                sideBox!!.measure(exactly(innerWidth), unspecified)
                y += rowGap
                sideTop = y
                sideLeft = innerLeft
                y += sideBox.measuredHeight
            }
        }
        y += rowGap
        if (footerShown()) {
            footer!!.measure(exactly(innerWidth), unspecified)
            y += footer.measuredHeight
        } else {
            footer?.measure(exactly(innerWidth), unspecified)
        }
        inlineTabs?.let { t ->
            if (tabsUsed()) {
                t.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.AT_MOST), unspecified)
            } else {
                t.measure(exactly(0), exactly(0))
            }
        }
        ownHeight = y
        val height = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) max(y, MeasureSpec.getSize(heightMeasureSpec)) else y
        setMeasuredDimension(width, height)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (headerShown()) header!!.layout(innerLeft, headerTop, innerLeft + header.measuredWidth, headerTop + header.measuredHeight)
        contentBox.layout(contentLeft, bodyTop, contentLeft + contentBox.measuredWidth, bodyTop + contentBox.measuredHeight)
        if (sidebarShown()) sideBox!!.layout(sideLeft, sideTop, sideLeft + sideBox.measuredWidth, sideTop + sideBox.measuredHeight)
        inlineTabs?.let { tabView ->
            if (tabsUsed()) {
                val scroller = parent as? android.widget.ScrollView
                val viewportH = scroller?.height?.takeIf { it > 0 } ?: (b - t)
                val tabLeft = (r - l - tabView.measuredWidth) / 2
                // HA `.sidebar-tabs`: `bottom: calc(var(--ha-space-3) + var(--safe-area-inset-bottom))`.
                val tabTop = (viewportH - inlineTabsBottomMarginPx - bottomInsetPx - tabView.measuredHeight).coerceAtLeast(0)
                tabView.layout(tabLeft, tabTop, tabLeft + tabView.measuredWidth, tabTop + tabView.measuredHeight)
            } else {
                tabView.layout(0, 0, 0, 0)
            }
        }
        if (footerShown()) {
            val flowTop = footerTop(footer!!, b - t)
            footer.layout(innerLeft, flowTop, innerLeft + footer.measuredWidth, flowTop + footer.measuredHeight)
        } else {
            // Clear `PFLAG_FORCE_LAYOUT` while hidden so a later visibility change on the footer card bubbles
            // `requestLayout()` up to this container and `ViewRootImpl`.
            footer?.layout(0, 0, 0, 0)
        }
        updateStickyFooter()
    }

    /** What the view's own parts take, px, whatever height it's given. */
    private var ownHeight = 0

    /**
     * Where [f] stands in a view [high] px tall: at its end, or at the screen's under a shorter one. Not at the end of what is
     * scrolled on for a card that runs past it ([ReachingScrollView]): Home Assistant's footer then passes over that card.
     */
    private fun footerTop(f: View, high: Int): Int {
        val screen = (parent as? android.widget.ScrollView)?.let { it.height - it.paddingTop - it.ownPaddingBottom } ?: high
        return min(high, max(ownHeight, screen)) - f.measuredHeight
    }

    /**
     * Pins [footer] like `hui-view-footer`'s `:host([sticky]) { position: sticky; bottom: var(--row-gap); }`:
     * `rowGap` above the scroll viewport's bottom, never lower than normal flow at the bottom of `.wrapper` and never
     * above the top of `.wrapper`.
     */
    fun updateStickyFooter() {
        val scroller = parent as? android.widget.ScrollView
        val scrollY = scroller?.scrollY ?: 0
        inlineTabs?.let { tabView ->
            val gap = inlineTabsBottomMarginPx + bottomInsetPx
            tabView.translationY = if (tabsUsed()) (scrollY + gap - stickyGap(tabView, tabView, gap)).toFloat() else 0f
        }
        val f = footer ?: return
        if (!footerShown()) {
            f.translationY = 0f
            return
        }
        val viewportH = scroller?.height?.takeIf { it > 0 } ?: height
        val flowTop = footerTop(f, height)
        val stickyTop = scrollY + viewportH - stickyGap(f, f.card, rowGap) - f.measuredHeight
        val renderedTop = min(flowTop, stickyTop).coerceAtLeast(0)
        f.translationY = (renderedTop - flowTop).toFloat()
    }

    /** The footer's card as it sticks to the screen by itself, and how far it moves up from under what covers it; null while it doesn't. */
    fun footerLifted(): Lifted? {
        val f = footer?.takeIf { footerShown() } ?: return null
        val scroller = parent as? View ?: return null
        val by = stickyGap(f, f.card, rowGap) - rowGap
        if (by <= 0) return null
        val at = IntArray(2).also(scroller::getLocationInWindow)
        val x = at[0] + left + f.left + f.card.left
        val y = at[1] + scroller.height - rowGap - f.height + f.card.top
        return Lifted(android.graphics.Rect(x, y, x + f.card.width, y + f.card.height), by)
    }

    private fun exactly(px: Int) = MeasureSpec.makeMeasureSpec(px.coerceAtLeast(0), MeasureSpec.EXACTLY)
}
