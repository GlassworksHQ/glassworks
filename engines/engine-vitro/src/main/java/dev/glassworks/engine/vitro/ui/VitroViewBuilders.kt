/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.OnAttachStateChangeListener
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout.LayoutParams
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MushroomTitleCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.ActionConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView.Companion.badgeIconColor
import dev.glassworks.engine.vitro.ui.VitroView.Companion.badgeLines
import dev.glassworks.engine.vitro.ui.VitroView.Companion.FIRST_SCREEN_SHARE
import dev.glassworks.engine.vitro.ui.VitroView.Companion.playsLiveVideo
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject

/**
 * Sends a `position: fixed` card to the current view's overlay instead of the scrolling layout. False (and
 * nothing happens) for every other card, or outside a view build.
 */
internal fun VitroView.pinIfFixed(
    card: CardConfig,
    ctx: VitroCardContext,
    sectionVisibility: List<VisibilityCondition> = emptyList(),
    layout: String? = null,
): Boolean {
    val sink = scheduler.pendingPinned ?: return false
    val mod = ThemeResolver.parseCardMod(card.raw.optJSONObject("card_mod"), ctx.theme.vars)
    if (!mod.positionFixed) return false
    // A fixed card still lives in its section: when the section hides, so does the card.
    val view = wrapVisibility(card, buildCard(card, ctx, fillViewport = false, layout = layout), ctx, sectionVisibility)
    sink += view to pinnedLayoutParams(mod, fillsHeight = CardSpecs[card.type]?.fullHeight == true)
    return true
}

/** A subview's back arrow and title: back to `back_path`, else to the view it was opened from. */
internal fun VitroView.subviewBackRow(view: ViewConfig, ctx: VitroCardContext, pad: Int): View {
    val backRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(pad, pad, pad, px(4f))
        isClickable = true
        setOnClickListener {
            val pageBack = pageBack
            when {
                view.backPath != null -> ctx.navigate(view.backPath)
                // A page's own history is the one back walks: this view's stack mirrors it, and replaying that
                // after the page's is exhausted would revisit views already gone back through.
                pageBack != null -> if (!pageBack()) ctx.navigate("/")
                viewBackStack.isNotEmpty() -> goBack()
                else -> ctx.navigate("/")
            }
        }
    }
    backRow.addView(TextView(context).apply {
        text = "←  ${view.title}"
        textSize = 18f
        setTextColor(ctx.theme.primaryTextColor)
        cssTypeface = VitroFonts.typeface(context, Inter.MEDIUM, 18f)
    })
    return backRow
}

/** HA's view `badges`: a centered, scrollable row of live entity pills above the cards. */
internal fun VitroView.buildBadgeBar(badges: List<CardConfig>, ctx: VitroCardContext, fixedHeight: Boolean = false): View {
    // isFillViewport makes the row at least as wide as the screen, so CENTER gravity centers the pills
    // while they fit; once they don't, the row grows and scrolls.
    val row = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(px(8f), 0, px(8f), 0)
    }
    badges.forEachIndexed { idx, badge ->
        val pill = buildBadge(badge, ctx, fixedHeight) ?: return@forEachIndexed
        row.addView(wrapVisibility(badge, pill, ctx), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            if (idx > 0) marginStart = px(8f)
        })
    }
    val scroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
    }
    scroll.addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    return scroll
}

/** One badge; [fixedHeight]: ha-badge's `height: var(--ha-badge-size, 36px)`, as a sections view draws it. */
internal fun VitroView.buildBadge(badge: CardConfig, ctx: VitroCardContext, fixedHeight: Boolean = false): View? {
    val eid = badge.entity ?: return null
    val theme = ctx.theme
    val pill = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        if (fixedHeight) {
            minimumHeight = px(36f)
            setPadding(px(12f), 0, px(12f), 0)
        } else {
            minimumHeight = px(38f)
            setPadding(px(12f), px(6f), px(12f), px(6f))
        }
        // ha-badge's `.badge`: ha-card's background and border, painted as ha-card's are (HaCardDrawable).
        background = HaCardDrawable().apply {
            cornerRadius = 999f * dp
            setColor(theme.cardBackgroundColor)
            setStroke(px(1f).coerceAtLeast(1), theme.cardBorderColor)
        }
        isClickable = true
    }
    val showIcon = badge.raw.optBoolean("show_icon", true)
    val icon = MdiIconView(context)
    if (showIcon) pill.addView(icon, LinearLayout.LayoutParams(px(18f), px(18f)).apply { marginEnd = px(8f) })
    fun line(sp: Float, weight: Int, color: Int) = TextView(context).apply {
        textSize = sp
        cssTypeface = VitroFonts.typeface(context, weight, sp)
        setTextColor(color)
        includeFontPadding = false
        maxLines = 1
    }
    // HA 2026 stacks the name above the state when the name shows; otherwise the state stands alone.
    val nameView = line(10f, Inter.REGULAR, theme.secondaryTextColor)
    val stateView = line(12f, Inter.MEDIUM, theme.primaryTextColor)
    val texts = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        addView(nameView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        addView(stateView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = px(1f) })
    }
    pill.addView(texts, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    val render = { s: EntityState? ->
        val (name, state) = badgeLines(badge, s)
        nameView.text = name.orEmpty()
        nameView.visibility = if (name != null && state != null) VISIBLE else GONE
        // hui-entity-badge draws its state with state-display: a timestamp relative ("In 3 hours").
        if (state != null) ctx.showTimestampOr(stateView, s, state, anyDomain = true) else stateView.text = name.orEmpty()
        // Neither line asked for: no text slot at all.
        texts.visibility = if (name == null && state == null) GONE else VISIBLE
        // An icon-only badge is still a button: named after its entity for TalkBack.
        pill.contentDescription = if (name == null && state == null) s?.displayName ?: eid else null
        if (showIcon) icon.setIcon(MdiIcons.resolveIconName(badge.icon, s), badgeIconColor(theme, s))
    }
    // What it last drew: the state, and HA's display data then (a renotify re-sends the same state object).
    var rendered = store[eid]
    var renderedDisplay = store.displayGeneration
    render(rendered)
    val tap = ActionConfig.parse(badge.raw.optJSONObject("tap_action"), "more-info")
    pill.setOnClickListener { ctx.performAction(tap, eid) }
    pill.bindHoldAction(ctx, ActionConfig.parse(badge.raw.optJSONObject("hold_action"), "none"), eid)
    pill.bindDoubleTapAction(ctx, ActionConfig.doubleTap(badge.raw), eid)
    fun redraw() {
        rendered = store[eid]
        renderedDisplay = store.displayGeneration
        render(rendered)
    }
    fun subscribe() = store.subscribe(eid) { _ -> ctx.main.post { redraw() } }
    // Listening from the build, ended by a detach or by a drop before any attach ([wrapConditions] says why).
    var unsub: (() -> Unit)? = subscribe()
    pill.endOnDrop {
        unsub?.invoke()
        unsub = null
    }
    object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            // Back after a detach: listen again. Show what changed since it last drew, if anything did: its state, or
            // HA's names and icons for the same state (a renotify that came while it heard nothing).
            if (unsub == null) unsub = subscribe()
            if (store[eid] !== rendered || store.displayGeneration != renderedDisplay) redraw()
        }
        override fun onViewDetachedFromWindow(v: View) {
            unsub?.invoke()
            unsub = null
        }
    }.let { l ->
        pill.addOnAttachStateChangeListener(l)
        // Already in the window (wrapped where it stands): it listens now.
        if (pill.isAttachedToWindow) l.onViewAttachedToWindow(pill)
    }
    return pill
}

/**
 * HA's sections view (`hui-sections-view.ts`): horizontal padding of `--ha-view-sections-column-gap` (the
 * narrow gap at 600 px and below), as many columns of at least `--ha-view-sections-column-min-width` as fit
 * (at most `max_columns`, and no more than the sections need), each at most
 * `--ha-view-sections-column-max-width` wide and centered, `--ha-view-sections-row-gap` between sections
 * and above and below them. A hidden section takes no room: one whose `visibility` conditions fail, or whose
 * cards are all hidden (`hui-section.ts`, `_updateVisibility`: a conditional card's `hidden`). The columns count
 * only the sections still shown (`_computeSectionsCount`, `--content-column-count`), live, as a section is
 * dropped or comes back.
 *
 * In a view build, the cards below the first screen are added later, a few at a time between frames, as a masonry
 * view's are ([SectionSlices], [SlicedBuild]).
 */
internal fun VitroView.buildSectionsLayout(view: ViewConfig, ctx: VitroCardContext, widthDp: Int): View {
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val narrow = widthDp <= 600
    val colGap = if (narrow) dim("ha-view-sections-narrow-column-gap", 8f) else dim("ha-view-sections-column-gap", 32f)
    val rowGap = dim("ha-view-sections-row-gap", 24f)
    val maxW = dim("ha-view-sections-column-max-width", 500f)
    val minW = dim("ha-view-sections-column-min-width", 320f)
    val fit = kotlin.math.floor((widthDp - 2 * colGap + colGap) / (minW + colGap)).toInt().coerceAtLeast(1)
    val maxColumns = minOf(fit, view.maxColumns).coerceAtLeast(1)
    // HA: `max(min(columns that fit, sections' span), 1)`, the span of the sections that show.
    fun columnsFor(shownSpan: Int) = minOf(maxColumns, shownSpan).coerceAtLeast(1)
    var cols = columnsFor(view.sections.sumOf { it.columnSpan })
    val grid = HaGridLayout(context, cols, px(colGap), px(rowGap), stretch = false).apply {
        setPadding(px(colGap), px(rowGap), px(colGap), px(rowGap))
        maxContentWidth = px(cols * maxW + (cols - 1) * colGap)
    }
    // Which cards wait for a chunk: only in a view build, which collects them ([BuildScheduler.pendingSteps]).
    val slices = if (scheduler.pendingSteps != null && scheduler.sliceSections) sectionSlices(view, ctx, ::columnsFor, rowGap) else null
    // The cards left for later, each with its band's planned top ([SectionSlices.queueAt]).
    val steps = ArrayList<Pair<Int, CardStep>>()
    val sectionViews = ArrayList<HaGridLayout>()
    for ((i, sec) in view.sections.withIndex()) {
        val span = sec.columnSpan.coerceIn(1, cols)
        val inner = buildSection(sec, ctx, span, slices?.get(i), steps)
        var recheck: (() -> Unit)? = null
        wrapConditions(
            sec.visibility, inner, ctx,
            contentShown = { !sectionContentHidden(sec, inner) },
            onRecheck = { recheck = it },
        )
        // A card of the section shown or hidden: the section drops out of the grid or comes back.
        inner.onChildVisibilityChanged = { recheck?.invoke() }
        sectionViews += inner
        grid.addView(inner, HaGridLayout.LayoutParams(span))
    }
    // Sections that showed no card at build leave the grid before its first layout, and so do their columns.
    fun applyColumns() {
        val next = columnsFor(view.sections.indices.sumOf { i -> if (sectionViews[i].visibility == GONE) 0 else view.sections[i].columnSpan })
        if (next == cols) return
        cols = next
        grid.columns = next
        grid.maxContentWidth = px(next * maxW + (next - 1) * colGap)
        view.sections.forEachIndexed { i, sec ->
            val span = sec.columnSpan.coerceIn(1, next)
            sectionViews[i].columns = 12 * span
            sectionViews[i].layoutParams = HaGridLayout.LayoutParams(span)
        }
    }
    applyColumns()
    grid.onChildVisibilityChanged = ::applyColumns
    // Down the view, not section by section: a section beside a long one gets its cards as their rows come, not after
    // the long one's last. Each section's own cards stay in config order (their tops only grow), and a band's cards
    // stay together, so a chunk still never splits a row ([CardStep.joinsNext]).
    scheduler.pendingSteps?.addAll(steps.sortedBy { it.first }.map { it.second })
    return grid
}

/**
 * `hui-section.ts`: a section whose cards are all hidden is hidden itself (`content.length > 0 && every hidden`):
 * no cell in the sections grid. A section without cards stays, and so does one with a title, which shows.
 */
internal fun VitroView.sectionContentHidden(section: SectionConfig, grid: HaGridLayout): Boolean =
    section.title == null && grid.childCount > 0 && (0 until grid.childCount).all { grid.getChildAt(it).visibility == GONE }

/**
 * Which cards of one section of a sections view its build leaves for later ([later]: a chunk makes them, [SlicedBuild]),
 * which of those its chunk must make with the next one ([joinsNext]: they share a grid row), where a chunk queues them
 * ([queueAt]: their band's planned top in the view, the whole view's cards in that order), which are pinned
 * ([pinned]: card-mod `position: fixed`, [pinIfFixed]), and the height a placeholder of a card with `rows: auto` holds
 * until it's made ([autoHeightPx]). Indexed as the section's cards.
 */
internal class SectionSlices(
    val later: BooleanArray,
    val joinsNext: BooleanArray,
    val queueAt: IntArray,
    val pinned: BooleanArray,
    val autoHeightPx: (Int) -> Int,
)

/**
 * Which cards of a sections view wait for a chunk ([SectionSlices]), as [buildMasonryLayout] decides it for a masonry
 * view: the grid is planned from the config, as the build will lay it out, and a card is made in the first pass when
 * its grid row starts within [FIRST_SCREEN_SHARE] of the viewport. The plan is the layout's own placement
 * ([HaCssGrid.place] on each card's [HaGridSize], the sections grid's as [buildSectionsLayout] counts its columns
 * once the sections hidden now have left), with each row as tall as its tallest card: a card with fixed rows takes
 * its exact height, a card with `rows: auto` its masonry size (HA's `getCardSize`, 50 px a unit, the same estimate
 * the masonry cut uses), and a section's title a line. Only the cut rides on the estimates: what is built is the same.
 *
 * The cut never splits a grid row, nor rows a card spans together (a band): a card made later in a row would change
 * its height, and stretch the cards made before it again. A band that runs on more than a screen past the cut (a
 * section of staggered multi-row cards shares a row from one card to the next, all the way down) is cut at each card's
 * own row instead, and its chunks split it too ([BuildScheduler.JOINED_OVERRUN]): a row stretched once more beats a
 * section made in one frame. Bands are consecutive cards in config order because HA's grid places them sparsely
 * ([HaCssGrid.place]: the cursor never goes back), so a card's first row is never above the one before it; a grid
 * that packed densely (`grid-auto-flow: dense`) would need its row intervals merged instead. Rows are grouped by the
 * planned sizes: a card that turns out another size (HA's error card, a collapsible card in an island, an island's
 * own `getGridOptions` answer) can shift the rows after it, which costs a row stretched once more, never the layout.
 *
 * Every card of a band with a live camera is made at once, so its stream starts with the view, as in
 * [buildMasonryLayout]. A card hidden now ([shownNow]) goes with the band before it; a section hidden now has no
 * place, so its cards wait (but a live camera's). A pinned card is never left for later ([pinIfFixed]): it's built for
 * the overlay, and its empty slot is in the grid from the first pass.
 */
internal fun VitroView.sectionSlices(view: ViewConfig, ctx: VitroCardContext, columnsFor: (Int) -> Int, viewRowGapDp: Float): List<SectionSlices> {
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val gapDp = dim("ha-section-grid-row-gap", 8f)
    val rowHeightDp = dim("ha-section-grid-row-height", 56f)
    val sections = view.sections
    val shownCards = sections.map { s -> BooleanArray(s.cards.size) { shownNow(s.cards[it], ctx) } }
    // As the build will find them: a section's conditions, then whether it shows a card ([sectionContentHidden]).
    val sectionShown = sections.mapIndexed { i, s ->
        conditionsHoldNow(s.visibility, ctx) && !(s.title == null && s.cards.isNotEmpty() && shownCards[i].none { it })
    }
    val cols = columnsFor(sections.indices.sumOf { if (sectionShown[it]) sections[it].columnSpan else 0 })
    val pinned = sections.map { s ->
        BooleanArray(s.cards.size) { ThemeResolver.parseCardMod(s.cards[it].raw.optJSONObject("card_mod"), vars).positionFixed }
    }
    // Only for the cards with `rows: auto` (a placeholder's height, the plan's row), once.
    val autoHeights = sections.map { s -> IntArray(s.cards.size) { -1 } }
    fun autoHeight(i: Int, k: Int): Int = autoHeights[i][k].takeIf { it >= 0 }
        ?: px((HaCardSize.of(sections[i].cards[k], { shownNow(it, ctx) }, ::peekState) * 50.0).toFloat()).also { autoHeights[i][k] = it }

    // Each shown section's grid as planned: its rows' tops, its height, and each card's first and last row.
    class Planned(val rowTops: IntArray, val height: Int, val firstRow: IntArray, val lastRow: IntArray)
    val planned = sections.mapIndexed { i, sec ->
        if (!sectionShown[i]) return@mapIndexed null
        val columns = 12 * sec.columnSpan.coerceIn(1, cols)
        val spans = ArrayList<Pair<Int, Int>>()
        val heights = ArrayList<Int>()
        val owners = ArrayList<Int>()
        if (sec.title != null) {
            spans += columns to 1
            heights += px(SECTION_TITLE_DP)
            owners += -1
        }
        sec.cards.forEachIndexed { k, card ->
            if (!shownCards[i][k]) return@forEachIndexed
            if (pinned[i][k]) {
                // Its empty slot: a whole row, no height.
                spans += columns to 1
                heights += 0
            } else {
                val size = HaGridSize.of(card, peekState(card))
                spans += (size.columns?.coerceAtMost(columns) ?: columns) to (size.rows ?: 1)
                heights += size.rowSize?.let { r -> px((r * (rowHeightDp + gapDp) - gapDp).toFloat().coerceAtLeast(0f)) } ?: autoHeight(i, k)
            }
            owners += k
        }
        val cells = HaCssGrid.place(columns, spans)
        val rowCount = cells.withIndex().maxOfOrNull { (n, c) -> c.first + spans[n].second } ?: 0
        val rows = HaCssGrid.rows(rowCount, cells.indices.map { HaCssGrid.Item(cells[it].first, spans[it].second, heights[it]) }, px(gapDp))
        val tops = IntArray(rowCount)
        var y = 0
        for (r in 0 until rowCount) {
            tops[r] = y
            y += rows[r] + if (r < rowCount - 1) px(gapDp) else 0
        }
        val first = IntArray(sec.cards.size) { -1 }
        val last = IntArray(sec.cards.size) { -1 }
        owners.forEachIndexed { n, k ->
            if (k < 0) return@forEachIndexed
            first[k] = cells[n].first
            last[k] = cells[n].first + spans[n].second - 1
        }
        Planned(tops, y, first, last)
    }

    // The sections grid as planned: each section's top in the view.
    val shown = sections.indices.filter { sectionShown[it] }
    val outerCells = HaCssGrid.place(cols, shown.map { sections[it].columnSpan.coerceIn(1, cols) to 1 })
    val outerCount = outerCells.maxOfOrNull { it.first + 1 } ?: 0
    val outerRows = HaCssGrid.rows(outerCount, shown.indices.map { HaCssGrid.Item(outerCells[it].first, 1, planned[shown[it]]!!.height) }, px(viewRowGapDp))
    val outerTops = IntArray(outerCount)
    // The badges above the grid (36 px and the row gap over them), then the grid's own top padding.
    var y = (if (view.badges.isNotEmpty()) px(viewRowGapDp + 36f) else 0) + px(viewRowGapDp)
    for (r in 0 until outerCount) {
        outerTops[r] = y
        y += outerRows[r] + px(viewRowGapDp)
    }
    val sectionTop = IntArray(sections.size)
    shown.forEachIndexed { n, i -> sectionTop[i] = outerTops[outerCells[n].first] }

    val viewportPx = if (height > 0) height else resources.displayMetrics.heightPixels
    val cut = viewportPx * FIRST_SCREEN_SHARE
    return sections.mapIndexed { i, sec ->
        val n = sec.cards.size
        val plan = planned[i]
        val band = IntArray(n)
        val later = BooleanArray(n)
        // Hidden now: queued after every card that has a place.
        val queueAt = IntArray(n) { Int.MAX_VALUE }
        if (plan == null) {
            // No place now: each card on its own, after the first screen (a live camera's stream starts at once).
            for (k in 0 until n) {
                band[k] = k
                later[k] = !playsLiveVideo(sec.cards[k])
            }
        } else {
            // Bands: cards in config order (the grid's cursor only moves on), a new one at a row past the band's rows.
            var current = -1
            var bandEnd = -1
            val bandTops = ArrayList<Int>()
            val bandBottoms = ArrayList<Int>()
            for (k in 0 until n) {
                val first = plan.firstRow[k]
                if (first >= 0 && (current < 0 || first > bandEnd)) {
                    current++
                    bandTops += sectionTop[i] + plan.rowTops[first]
                    bandBottoms += sectionTop[i] + plan.rowTops[first]
                } else if (current < 0) {
                    current = 0
                    bandTops += sectionTop[i]
                    bandBottoms += sectionTop[i]
                }
                if (plan.lastRow[k] >= 0) bandBottoms[current] = maxOf(bandBottoms[current], sectionTop[i] + plan.rowTops[plan.lastRow[k]])
                bandEnd = maxOf(bandEnd, plan.lastRow[k])
                band[k] = current
            }
            val live = BooleanArray(bandTops.size)
            for (k in 0 until n) if (playsLiveVideo(sec.cards[k])) live[band[k]] = true
            for (k in 0 until n) {
                val b = band[k]
                // A band running on past a screen below the cut: each card by its own row.
                val ownTop = plan.firstRow[k].takeIf { it >= 0 }?.let { sectionTop[i] + plan.rowTops[it] }
                val cutInside = bandBottoms[b] > cut + viewportPx && ownTop != null && ownTop >= cut
                later[k] = (bandTops[b] >= cut || cutInside) && !live[b]
                queueAt[k] = bandTops[b]
            }
        }
        // The next card the build leaves for later, past the pinned ones (no step of their own).
        val joinsNext = BooleanArray(n)
        for (k in 0 until n) {
            if (!later[k] || pinned[i][k]) continue
            val next = (k + 1 until n).firstOrNull { !pinned[i][it] } ?: continue
            joinsNext[k] = later[next] && band[next] == band[k]
        }
        SectionSlices(later, joinsNext, queueAt, pinned[i]) { k -> autoHeight(i, k) }
    }
}

/**
 * Whether [card] can hide itself as it's built or later, which no condition of its own says ([buildSection]):
 * auto-entities and entity-filter with `show_empty: false` (nothing to show), button-card with `hidden`, or a
 * conditional holding one of those. A stack stays, whatever its cards do.
 */
internal fun mayHideItself(card: CardConfig): Boolean = when (card.type) {
    "custom:auto-entities" -> !card.raw.optBoolean("show_empty", true)
    "entity-filter" -> card.raw.opt("show_empty") == false
    "custom:button-card" -> card.raw.has("hidden")
    "conditional" -> card.childCards.any(::mayHideItself)
    else -> false
}

/** A section's title as the plan counts it ([sectionSlices]): one line of 15 px text. */
private const val SECTION_TITLE_DP = 20f

/**
 * HA's grid section (`hui-grid-section.ts`): a 12-column grid per section column with
 * `--ha-section-grid-row-gap` / `--ha-section-grid-column-gap` between cards. A card spans its
 * [HaGridSize] columns, and a card with a fixed number of rows spans that many `--ha-section-grid-row-height`
 * rows; the other cards stretch to their grid area ([HaGridLayout]).
 *
 * A card [slices] leaves for later holds its grid slot with a placeholder (an empty view) of the span and rows it's
 * planned to take until its chunk makes it and puts it there ([CardStep], queued in [steps]): a card with fixed rows
 * is exactly as tall as the placeholder, so nothing around it moves, and a card with `rows: auto` holds its planned
 * height until then. The placeholder follows the card's conditions ([wrapVisibility]), so it's hidden when the card
 * would be, now and while it waits, and the section shows or hides as it will ([sectionContentHidden] reads the
 * placeholders as the cards they stand for).
 *
 * A card can also hide itself as it's built ([mayHideItself]: auto-entities or entity-filter with `show_empty: false`
 * and nothing to show, button-card's `hidden`), which no condition says. A section without a title hides when all its
 * cards do, and the view counts its columns again, so a placeholder shown for such a card could show the section
 * until its chunk, and change the view's columns mid-build. So until something in the section is sure to show (a card
 * built and shown, a pinned card's slot, the placeholder of a card shown now that can't hide itself), such a card is
 * built in the first pass. A section of cards that all hide themselves is built whole, as a build of every card in
 * one pass makes it. A card hidden by its conditions still waits: its placeholder is hidden too.
 */
internal fun VitroView.buildSection(
    section: SectionConfig,
    ctx: VitroCardContext,
    span: Int,
    slices: SectionSlices? = null,
    steps: MutableList<Pair<Int, CardStep>>? = null,
): HaGridLayout {
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val rowGap = dim("ha-section-grid-row-gap", 8f)
    val colGap = dim("ha-section-grid-column-gap", 8f)
    val rowHeight = dim("ha-section-grid-row-height", 56f)
    val columns = 12 * span
    // Its cards are drawn only near the viewport ([ViewportCull]).
    val grid = HaGridLayout(context, columns, px(colGap), px(rowGap), stretch = true).apply { cullsChildren = true }
    // A card that throws past its own guards (CardSurface's, or the ContainedCard round every other card) still
    // becomes HA's error card in its slot: the grid is the last line.
    val slotCards = java.util.IdentityHashMap<View, CardConfig>()
    grid.onChildFailed = { child ->
        val card = slotCards.remove(child)
        val i = grid.indexOfChild(child)
        if (card != null && i >= 0) {
            val lp = child.layoutParams
            grid.removeViewAt(i)
            releaseBuildListeners(child)
            // Its visibility conditions still hold: a hidden card stays hidden as the error card.
            grid.addView(wrapVisibility(card, errorCard(card, ctx), ctx), i, lp)
            grid.childVisibilityChanged()
        }
    }
    section.title?.let { title ->
        grid.addView(TextView(context).apply {
            text = title
            textSize = 15f
            setTextColor(ctx.theme.primaryTextColor)
            cssTypeface = VitroFonts.typeface(context, Inter.MEDIUM, 15f)
            setPadding(px(4f), 0, px(4f), 0)
        }, HaGridLayout.LayoutParams(columns, full = true))
    }
    fun heightCss(rowSize: Double?) = rowSize?.let { r -> (r * (rowHeight + rowGap) - rowGap).toFloat().coerceAtLeast(0f) }
    /** [size]'s slot: `grid-row: span var(--row-size, 1)`, a card with a fixed number of rows spans them. */
    fun slotParams(size: HaGridSize) =
        HaGridLayout.LayoutParams(size.columns?.coerceAtMost(columns) ?: columns, heightCss(size.rowSize)?.let { px(it) }, size.rows ?: 1, full = size.columns == null)

    /** [card] built for its slot, its layout params set, wired as its slot needs. */
    fun slotCard(card: CardConfig): View {
        // An island in the slot is told its layout and height, as hui-card tells its card. A Mushroom card with
        // collapsible controls has a row more while its entity is active (`getGridOptions`), which HA's grid redraws
        // as the state changes: a native card's slot follows it ([followMushroomRows]). An island can't be told a
        // new height yet, so there the card's own height decides it.
        val collapsible = card.type in HaGridSize.MUSHROOM_BASE_CARDS && card.raw.optBoolean("collapsible_controls") &&
            card.raw.optJSONObject("grid_options")?.has("rows") != true && card.raw.optJSONObject("layout_options")?.has("grid_rows") != true
        val planned = HaGridSize.of(card, stateForBuild(card))
        // A collapsible card's island sizes itself, until it answers getGridOptions (which follows its state).
        val islandAnswered = dev.glassworks.engine.vitro.compat.IslandCardSizes.gridOptions(card.raw) != null
        val islandGrid = dev.glassworks.engine.vitro.cards.IslandGrid(
            if (collapsible && !islandAnswered) null else heightCss(planned.rowSize),
            if (collapsible && !islandAnswered) null else planned.rowSize,
            planned.columns,
        )
        val built = buildCard(card, ctx, fillViewport = false, layout = "grid", islandGrid = islandGrid)
        val inIsland = collapsible && !islandAnswered && islandsIn(built).isNotEmpty()
        // A card that failed to build takes hui-error-card's size (its grid_options still apply), as in HA: never what
        // the card answered in its island before (IslandCardSizes, by its config), which isn't the error card's.
        val size = when {
            built is ErrorCardView -> HaGridSize.of(card.copy(type = ErrorCardView.TYPE), stateForBuild(card), element = null)
            inIsland -> planned.copy(rows = null)
            else -> planned
        }
        val cardView = wrapVisibility(card, built, ctx)
        slotCards[cardView] = card
        cacheCardAsLayer(cardView, card, ctx)
        startCamerasEarly(cardView)
        val lp = slotParams(size)
        cardView.layoutParams = lp
        // An island's own card answers getGridOptions, as HA's grid section asks hui-card on each render: its slot
        // follows the answer (Bubble Card's fraction of a row, a Mushroom template card's row per feature, HA's
        // error card when the card's setConfig refused its config), and the page's slot height with it.
        (islandsIn(built).singleOrNull() as? dev.glassworks.engine.vitro.cards.WebIslandCardView)
            ?.takeIf { it.config.raw.toString() == card.raw.toString() }
            ?.let { island ->
                island.onGridOptions = { options ->
                    val next = HaGridSize.of(card, stateForBuild(card), options)
                    val nextSpan = next.columns?.coerceAtMost(columns) ?: columns
                    val nextCss = heightCss(next.rowSize)
                    val now = cardView.layoutParams as? HaGridLayout.LayoutParams
                    val nextFixed = nextCss?.let { px(it) }
                    if (now == null || now.span != nextSpan || now.fixedHeight != nextFixed || now.rowSpan != (next.rows ?: 1) || now.full != (next.columns == null)) {
                        cardView.layoutParams = HaGridLayout.LayoutParams(nextSpan, nextFixed, next.rows ?: 1, next.columns == null)
                    }
                    island.setGridSlot(dev.glassworks.engine.vitro.cards.IslandGrid(nextCss, next.rowSize, next.columns))
                }
            }
        if (collapsible && !inIsland && built !is ErrorCardView) followMushroomRows(card, cardView, lp.span, size.columns == null, size.rows) { r -> px(r * (rowHeight + rowGap) - rowGap) }
        return cardView
    }

    // Whether something in the section is sure to show: only then may a card that could hide itself wait. A section with
    // a title always shows, and one whose own conditions fail is hidden whatever its cards do.
    var oneShows = section.title != null || !conditionsHoldNow(section.visibility, ctx)
    // The card before was built early (it could hide itself) and shares a grid row with this one: this one comes too.
    var forcedRow = false
    for ((k, card) in section.cards.withIndex()) {
        // The plan knows which cards are pinned: no card-mod parsed again for the others.
        if ((slices == null || slices.pinned[k]) && pinIfFixed(card, ctx, section.visibility, layout = "grid")) {
            // HA keeps the fixed card's grid slot (empty, but it still takes a row gap) while it's shown.
            val pinnedSlot = wrapVisibility(card, View(context), ctx)
            grid.addView(pinnedSlot, HaGridLayout.LayoutParams(columns, full = true))
            if (pinnedSlot.visibility != GONE) oneShows = true
            continue
        }
        val later = steps != null && slices != null && slices.later[k]
        // A card hidden by its conditions is hidden built or not: only a card shown now may turn out hidden by itself.
        if (!later || forcedRow || (!oneShows && mayHideItself(card) && shownNow(card, ctx))) {
            val v = slotCard(card)
            grid.addView(v)
            if (v.visibility != GONE) oneShows = true
            forcedRow = later && slices!!.joinsNext[k]
            continue
        }
        // Below the first screen: a placeholder holds the slot the card is planned to take until its chunk, shown or
        // hidden by the card's conditions.
        val lp = slotParams(HaGridSize.of(card, stateForBuild(card)))
        val slot = View(context).apply {
            layoutParams = lp
            if (lp.fixedHeight == null) minimumHeight = slices!!.autoHeightPx(k)
        }
        val held = wrapVisibility(card, slot, ctx)
        grid.addView(held)
        // Shown now, and it can't hide itself: the section shows.
        if (held.visibility != GONE && !mayHideItself(card)) oneShows = true
        steps!! += slices!!.queueAt[k] to CardStep(card, { slotCard(card) }, { v ->
            val at = grid.indexOfChild(held)
            if (at < 0) {
                // Its section is gone from the tree: the card never shows, and lets go of what it opened.
                releaseBuildListeners(v)
                releaseIslandsIn(v)
                return@CardStep
            }
            val was = held.visibility
            grid.removeViewAt(at)
            // What the placeholder listened to (its conditions) ends with it, attached or not.
            releaseBuildListeners(held)
            grid.addView(v, at)
            // It hid itself as it was built: the section and the view's columns check again.
            if (v.visibility != was) grid.childVisibilityChanged()
        }, joinsNext = slices.joinsNext[k])
    }
    return grid
}

/**
 * A Mushroom card with `collapsible_controls` in a sections grid: its slot takes the rows `getGridOptions` gives
 * for each state of its entity (the controls' row only while it's active, [HaGridSize.mushroomGrid]), as HA's grid
 * sizes it again on every state. [rows] is the slot's rows as built; [height] gives the px a number of rows spans.
 */
internal fun VitroView.followMushroomRows(card: CardConfig, slot: View, span: Int, full: Boolean, rows: Int?, height: (Int) -> Int) {
    val eid = card.entity ?: return
    var current = rows
    fun update() {
        val next = HaGridSize.of(card, store[eid]).rows
        if (next == current) return
        current = next
        slot.layoutParams = HaGridLayout.LayoutParams(span, next?.let(height), next ?: 1, full)
    }
    fun subscribe() = store.subscribe(eid) { _ -> post { update() } }
    // Listening from the build, ended by a detach or by a drop before any attach ([wrapConditions] says why).
    var unsub: (() -> Unit)? = subscribe()
    slot.endOnDrop {
        unsub?.invoke()
        unsub = null
    }
    object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            // Back after a detach: listen again, and take the rows of what changed meanwhile.
            if (unsub == null) {
                unsub = subscribe()
                update()
            }
        }
        override fun onViewDetachedFromWindow(v: View) {
            unsub?.invoke()
            unsub = null
        }
    }.let { l ->
        slot.addOnAttachStateChangeListener(l)
        // Already in the window (wrapped where it stands): it listens now.
        if (slot.isAttachedToWindow) l.onViewAttachedToWindow(slot)
    }
}

/**
 * HA's masonry view: the cards dealt into columns by [HaMasonry], the columns at most 500 px wide and centered
 * ([MasonryColumnsLayout]), `#columns { margin: 0 4px }` under the view's 4 px top padding, and each card in
 * `--masonry-view-card-margin` (4px 4px 8px; no side margins at 500 px and narrower). A theme's
 * `--masonry-view-padding` (Vitro's own) replaces the view's padding.
 */
internal fun VitroView.buildMasonryLayout(cards: List<CardConfig>, ctx: VitroCardContext, widthDp: Int): View {
    // A pinned card (card-mod `position: fixed`) goes to the overlay first: it takes no column and no weight.
    val placed = cards.withIndex().filter { (_, card) -> !pinIfFixed(card, ctx) }
    val (placement, count) = HaMasonry.place(placed.map { it.value }, widthDp, ::stateForBuild) { shownNow(it, ctx) }
    val row = MasonryColumnsLayout(context, px(if (widthDp < 600) 600f else 500f)).apply { applyViewPadding(this, ctx) }
    val columns = (0 until count).map { cardColumn(ctx) }
    columns.forEach { row.addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT)) }
    val viewIndex = scheduler.buildingIndex
    fun make(configIndex: Int, card: CardConfig): View {
        val v = wrapVisibility(card, buildCard(card, ctx, fillViewport = false), ctx)
        clarity?.cardBuilt(viewIndex, configIndex, card, v)
        cacheCardAsLayer(v, card, ctx)
        startCamerasEarly(v)
        return v
    }
    val deferred = scheduler.pendingSteps
    // The first screen: each card whose column, as HA's card sizes fill it (50 px a unit, and the card's margins),
    // puts its top within it. Those are made and attached now, so the view's first frame shows that screen whole;
    // the rest follow in chunks ([SlicedBuild]), or here too, outside a view build. Every column gets its first
    // card now, so none changes width as the rest arrive. A card left for later holds its place in its column with
    // an empty slot (GONE: no room, no margin), so a card built before the ones above it still lands in order.
    // A card hidden now ([shownNow]: a conditional whose conditions don't hold, a card's `visibility`) still has
    // its column, as in HA, but takes no room on the screen: it doesn't count toward it. One hidden now that's
    // within the first screen is built with it (shown again, it's in place at once); one below it is built in its
    // turn, and shows from then on if its conditions hold by then.
    val margin = cardMargin(ctx)
    val viewportDp = (if (height > 0) height else resources.displayMetrics.heightPixels) / dp
    val firstScreenDp = viewportDp * FIRST_SCREEN_SHARE
    val tops = DoubleArray(count) { 4.0 }
    placed.forEachIndexed { k, (configIndex, card) ->
        val column = columns[placement[k]]
        val top = tops[placement[k]]
        if (shownNow(card, ctx)) tops[placement[k]] += HaCardSize.of(card, { shownNow(it, ctx) }, ::stateForBuild) * 50.0 + margin[0] + margin[2]
        // A live camera below the first screen is made and attached now all the same, in its place: its stream
        // starts with the view, as in a build in one go.
        if (deferred == null || top < firstScreenDp || playsLiveVideo(card)) {
            column.addView(make(configIndex, card), cardMarginParams(ctx, widthDp))
        } else {
            val slot = View(context).apply { visibility = GONE }
            column.addView(slot, cardMarginParams(ctx, widthDp))
            deferred += CardStep(card, { make(configIndex, card) }, { v ->
                val at = column.indexOfChild(slot)
                column.removeViewAt(at)
                column.addView(v, at, cardMarginParams(ctx, widthDp))
            })
        }
    }
    return row
}

/**
 * HA's sidebar view ([SidebarColumnsLayout]): from 760 px up, the cards with `view_layout.position: sidebar` in the
 * side column and the rest in the main one; narrower, all of them in one column in config order. Margins as in
 * the masonry view.
 */
internal fun VitroView.buildSidebarLayout(cards: List<CardConfig>, ctx: VitroCardContext, widthDp: Int): View {
    val main = cardColumn(ctx)
    val split = widthDp >= 760
    val side = if (split) cardColumn(ctx) else main
    for ((cardIndex, card) in cards.withIndex()) {
        if (pinIfFixed(card, ctx)) continue
        val inSidebar = card.raw.optJSONObject("view_layout")?.optString("position") == "sidebar"
        val column = if (inSidebar) side else main
        val v = wrapVisibility(card, buildCard(card, ctx, fillViewport = false), ctx)
        clarity?.cardBuilt(scheduler.buildingIndex, cardIndex, card, v)
        cacheCardAsLayer(v, card, ctx)
        startCamerasEarly(v)
        column.addView(v, cardMarginParams(ctx, widthDp))
    }
    if (!split) {
        return SidebarStackLayout(context).apply {
            applyViewPadding(this, ctx)
            addView(main, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }
    return SidebarColumnsLayout(context, main, side).apply { applyViewPadding(this, ctx) }
}

/** `:host { padding-top: 4px }` and `margin: 0 4px` round the columns, or the theme's `--masonry-view-padding`. */
internal fun VitroView.applyViewPadding(v: View, ctx: VitroCardContext) {
    val own = (ctx.theme.vars["masonry-view-padding"] ?: ctx.theme.vars["vitro-view-padding"])?.let { px(ctx.theme.viewPaddingDp) }
    if (own != null) v.setPadding(own, own, own, own) else v.setPadding(px(4f), px(4f), px(4f), 0)
}

/** The view's `--masonry-view-card-margin` (4px 4px 8px), top, right, bottom, left in dp. */
internal fun VitroView.cardMargin(ctx: VitroCardContext): FloatArray =
    MushroomTitleCardView.paddingDp(ctx.theme.vars["masonry-view-card-margin"]) ?: floatArrayOf(4f, 4f, 8f, 4f)

/**
 * A masonry or sidebar column ([CardColumn]): the first card it shows has the top margin, the ones after it the
 * collapsed gap (the larger of the bottom and top margins).
 */
internal fun VitroView.cardColumn(ctx: VitroCardContext): CardColumn {
    val m = cardMargin(ctx)
    return CardColumn(context, px(m[0]), px(maxOf(0f, m[0] - m[2])))
}

/** `margin: var(--masonry-view-card-margin, 4px 4px 8px)`, the side margins dropped at 500 px and narrower. */
internal fun VitroView.cardMarginParams(ctx: VitroCardContext, widthDp: Int): LinearLayout.LayoutParams {
    val m = cardMargin(ctx)
    val narrow = widthDp <= 500
    return LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
        setMargins(if (narrow) 0 else px(m[3]), px(m[0]), if (narrow) 0 else px(m[1]), px(m[2]))
    }
}

/** A layout-card view as the card [LayoutCardView] draws: its `type` as `layout_type`, its `layout` and cards. */
internal fun VitroView.layoutViewCard(view: ViewConfig): CardConfig {
    val raw = JSONObject().put("type", "custom:layout-card").put("layout_type", view.type)
    view.raw.optJSONObject("layout")?.let { raw.put("layout", it) }
    raw.put("cards", view.raw.optJSONArray("cards") ?: JSONArray())
    return CardConfig(type = "custom:layout-card", raw = raw, childCards = view.cards)
}
