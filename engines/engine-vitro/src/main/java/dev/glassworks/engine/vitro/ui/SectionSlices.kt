/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.view.View
import dev.glassworks.engine.vitro.cards.CardStates
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.truthy
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView.Companion.FIRST_SCREEN_SHARE
import java.util.IdentityHashMap

// A sections view's sliced build: which cards wait for a chunk ([sectionSlices]), read by [buildSection] and
// [buildSectionsLayout] in VitroViewBuilders.kt.

/**
 * Which cards of one section of a sections view its build leaves for later ([later]: a chunk makes them, [SlicedBuild]),
 * which of those its chunk must make with the next one ([joinsNext]: they share a grid row), where a chunk queues them
 * ([queueAt]: their band's planned top in the view, the whole view's cards in that order), which are pinned
 * ([pinned]: card-mod `position: fixed`, [pinIfFixed]), and the height a placeholder of a card with `rows: auto` holds
 * until it's made ([autoHeightPx]). Indexed as the section's cards. [placed]: the plan gave the section a place (it
 * shows now, as far as the config says).
 */
internal class SectionSlices(
    val placed: Boolean,
    val later: BooleanArray,
    val joinsNext: BooleanArray,
    val queueAt: IntArray,
    val pinned: BooleanArray,
    val autoHeightPx: (Int) -> Int,
    val earlyCamera: BooleanArray = BooleanArray(later.size) { !later[it] },
) {
    /** Each card's place down the whole page, for its layer ([LayerPool.CardLayerBudget]). */
    var places: IntArray? = null
}

/** Numbers the cards of all sections as they come down the page: by their planned tops, side by side ones by the config. */
internal fun List<SectionSlices>.numberPlaces(): List<SectionSlices> = also {
    val order = flatMapIndexed { i, slices -> slices.queueAt.indices.map { k -> i to k } }.sortedBy { (i, k) -> this[i].queueAt[k] }
    for (slices in this) slices.places = IntArray(slices.queueAt.size)
    order.forEachIndexed { place, (i, k) -> this[i].places?.set(k, place) }
}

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
 * the overlay, and its empty slot is in the grid from the first pass. The sections in [gone] hid themselves as the
 * first pass built them ([settleHiddenSections]): no place. The sections in [quiet] (a sidebar its `visibility` hides)
 * build nothing up front, a live camera included: no stream starts for a part of the view that isn't drawn.
 */
internal fun VitroView.sectionSlices(
    view: ViewConfig,
    ctx: VitroCardContext,
    columnsFor: (Int) -> Int,
    viewRowGapDp: Float,
    gone: Set<Int> = emptySet(),
    startPx: Int = 0,
    bottom: IntArray? = null,
    quiet: Set<Int> = emptySet(),
): List<SectionSlices> {
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val gapDp = dim("ha-section-grid-row-gap", 8f)
    val gapPx = gapDp * dp
    val viewGapPx = viewRowGapDp * dp
    val rowHeightDp = dim("ha-section-grid-row-height", 56f)
    val sectionPadPx = px(dim("ha-space-2", 8f))
    val sections = view.sections
    val shownCards = sections.map { s -> BooleanArray(s.cards.size) { shownNow(s.cards[it], ctx) } }
    // As the build will find them: a section's conditions, then whether it shows a card ([sectionContentHidden]).
    val sectionShown = sections.mapIndexed { i, s ->
        i !in gone && ctx.holds(s.visibility) && !(s.title == null && s.cards.isNotEmpty() && shownCards[i].none { it })
    }
    val cols = columnsFor(sections.indices.sumOf { if (sectionShown[it]) sections[it].columnSpan.toLong() else 0L }.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    val alignedSections = sectionsNeedingBackgroundAlignment(sections, BooleanArray(sections.size) { !sectionShown[it] }, cols)
    val pinned = sections.map { s ->
        BooleanArray(s.cards.size) { layoutStyle(s.cards[it], ctx).positionFixed }
    }
    // Only for the cards with `rows: auto` (a placeholder's height, the plan's row), once.
    val states = CardStates(store, haConfig = ctx.haConfig(), weighsColumns = false)
    val autoHeights = sections.map { s -> IntArray(s.cards.size) { -1 } }
    fun autoHeight(i: Int, k: Int): Int = autoHeights[i][k].takeIf { it >= 0 }
        ?: px((HaCardSize.of(sections[i].cards[k], { shownNow(it, ctx) }, states) * 50.0).toFloat()).also { autoHeights[i][k] = it }

    // Each shown section's grid as planned: its rows' tops, its height, and each card's first and last row.
    class Planned(val rowTops: DoubleArray, val height: Double, val firstRow: IntArray, val lastRow: IntArray)
    val planned = sections.mapIndexed { i, sec ->
        if (!sectionShown[i]) return@mapIndexed null
        val columns = 12 * sec.columnSpan.coerceIn(1, cols)
        val spans = ArrayList<Pair<Int, Int>>()
        val heights = ArrayList<Double>()
        val owners = ArrayList<Int>()
        if (sec.title != null) {
            spans += columns to 1
            heights += (SECTION_TITLE_DP * dp).toDouble()
            owners += -1
        }
        sec.cards.forEachIndexed { k, card ->
            if (!shownCards[i][k]) return@forEachIndexed
            if (pinned[i][k]) {
                // Its empty slot: a whole row, no height.
                spans += columns to 1
                heights += 0.0
            } else {
                val size = HaGridSize.of(card, peekState(card), haConfig = ctx.haConfig(), missing = isMissing(card))
                spans += (size.columns?.coerceAtMost(columns) ?: columns) to (size.rows ?: 1)
                heights += size.rowSize?.let { r -> (r * (rowHeightDp + gapDp) - gapDp).coerceAtLeast(0.0) * dp } ?: autoHeight(i, k).toDouble()
            }
            owners += k
        }
        val cells = HaCssGrid.place(columns, spans)
        val rowCount = cells.withIndex().maxOfOrNull { (n, c) -> c.first + spans[n].second } ?: 0
        val rows = HaCssGrid.rowsExact(
            rowCount,
            cells.indices.map { HaCssGrid.Item(cells[it].first, spans[it].second, ExactOrigin.roundHalfUp(heights[it]), heights[it]) },
            gapPx.toDouble(),
            exact = true,
        )
        val tops = DoubleArray(rowCount)
        val padY = if (sec.background != null || i in alignedSections) sectionPadPx else 0
        var y = padY.toDouble()
        for (r in 0 until rowCount) {
            tops[r] = y
            y += rows[r] + if (r < rowCount - 1) gapPx else 0f
        }
        val first = IntArray(sec.cards.size) { -1 }
        val last = IntArray(sec.cards.size) { -1 }
        owners.forEachIndexed { n, k ->
            if (k < 0) return@forEachIndexed
            first[k] = cells[n].first
            last[k] = cells[n].first + spans[n].second - 1
        }
        Planned(tops, y + padY, first, last)
    }

    // The sections grid as planned: each section's top in the view.
    val shown = sections.indices.filter { sectionShown[it] }
    val outerCells = HaCssGrid.place(cols, shown.map { sections[it].columnSpan.coerceIn(1, cols) to 1 }, view.denseSections)
    val outerCount = outerCells.maxOfOrNull { it.first + 1 } ?: 0
    val outerRows = HaCssGrid.rowsExact(
        outerCount,
        shown.indices.map {
            val h = planned[shown[it]]!!.height
            HaCssGrid.Item(outerCells[it].first, 1, ExactOrigin.roundHalfUp(h), h)
        },
        viewGapPx.toDouble(),
        exact = true,
    )
    val outerTops = DoubleArray(outerCount)
    // The badges above the grid (36 px and the row gap over them), then the grid's own top padding.
    // [startPx]: where the grid starts in the view (a stacked sidebar starts under the sections).
    var y = startPx.toDouble() + (if (view.badges.isNotEmpty()) (viewRowGapDp + 36f) * dp else 0f) + viewGapPx
    for (r in 0 until outerCount) {
        outerTops[r] = y
        y += outerRows[r] + viewGapPx
    }
    // Where the planned grid ends: what a sidebar stacked under it starts at.
    bottom?.set(0, ExactOrigin.roundHalfUp(y))
    val sectionTop = DoubleArray(sections.size)
    shown.forEachIndexed { n, i -> sectionTop[i] = outerTops[outerCells[n].first] }

    val viewportPx = viewport.heightPx
    val cut = viewportPx * FIRST_SCREEN_SHARE
    return sections.mapIndexed { i, sec ->
        val n = sec.cards.size
        val plan = planned[i]
        val band = IntArray(n)
        val later = BooleanArray(n)
        val earlyCamera = BooleanArray(n)
        // Hidden now: queued after every card that has a place.
        val queueAt = IntArray(n) { Int.MAX_VALUE }
        if (plan == null) {
            // No place now: each card on its own, after the first screen (a live camera's stream starts at once, but in
            // a [quiet] section).
            for (k in 0 until n) {
                band[k] = k
                later[k] = i in quiet || !playsLiveVideo(sec.cards[k])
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
                    val at = ExactOrigin.roundHalfUp(sectionTop[i] + plan.rowTops[first])
                    bandTops += at
                    bandBottoms += at
                } else if (current < 0) {
                    current = 0
                    val at = ExactOrigin.roundHalfUp(sectionTop[i])
                    bandTops += at
                    bandBottoms += at
                }
                if (plan.lastRow[k] >= 0) bandBottoms[current] = maxOf(bandBottoms[current], ExactOrigin.roundHalfUp(sectionTop[i] + plan.rowTops[plan.lastRow[k]]))
                bandEnd = maxOf(bandEnd, plan.lastRow[k])
                band[k] = current
            }
            val live = BooleanArray(bandTops.size)
            for (k in 0 until n) if (playsLiveVideo(sec.cards[k])) live[band[k]] = true
            for (k in 0 until n) {
                val b = band[k]
                // A band running on past a screen below the cut: each card by its own row.
                val ownTop = plan.firstRow[k].takeIf { it >= 0 }?.let { ExactOrigin.roundHalfUp(sectionTop[i] + plan.rowTops[it]) }
                val cutInside = bandBottoms[b] > cut + viewportPx && ownTop != null && ownTop >= cut
                later[k] = (bandTops[b] >= cut || cutInside) && !live[b]
                earlyCamera[k] = (ownTop ?: bandTops[b]) < viewportPx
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
        SectionSlices(plan != null, later, joinsNext, queueAt, pinned[i], { k -> autoHeight(i, k) }, earlyCamera)
    }
}

/**
 * A section the plan placed can hide itself as the first pass builds it ([buildSection]: an untitled section whose
 * cards all hid themselves, an empty auto-entities with `show_empty: false`), which only building it tells. It then
 * takes no room, and what the plan put below it comes up: planned again without it ([sectionSlices]'s `gone`), the
 * cards that are now on the first screen are made at once, as the first pass would have made them, and the rest wait
 * with their new places in the queue ([steps], [CardStep.joinsNext]). A card made now can hide its section too: again,
 * until no placed section is hidden. A view whose sections all show as planned costs a look at each section.
 */
internal fun VitroView.settleHiddenSections(
    view: ViewConfig,
    ctx: VitroCardContext,
    columnsFor: (Int) -> Int,
    viewRowGapDp: Float,
    sectionViews: List<View>,
    first: List<SectionSlices>,
    steps: MutableList<Pair<Int, CardStep>>,
    startPx: Int = 0,
) {
    var plan = first
    val gone = HashSet<Int>()
    val at = IdentityHashMap<CardConfig, Pair<Int, Int>>()
    val partial = if (scheduler.sliceAll) viewCache.preparedNative[scheduler.buildingIndex]?.partial else null
    while (true) {
        val newly = view.sections.indices.filter { plan[it].placed && sectionViews[it].visibility == View.GONE }
        if (newly.isEmpty()) return
        gone += newly
        plan = sectionSlices(view, ctx, columnsFor, viewRowGapDp, gone, startPx)
        if (at.isEmpty()) view.sections.forEachIndexed { i, s -> s.cards.forEachIndexed { k, c -> at[c] = i to k } }
        val now = ArrayList<CardStep>()
        val queued = steps.listIterator()
        while (queued.hasNext()) {
            val step = queued.next().second
            val (i, k) = at[step.card] ?: continue
            if (!plan[i].later[k] && partial?.waits(step.card) != true) {
                queued.remove()
                now += step
            } else {
                queued.set(plan[i].queueAt[k] to CardStep(step.card, step.make, step.place, plan[i].joinsNext[k], firstScreen = !plan[i].later[k], slot = step.slot))
            }
        }
        for (step in now) step.make().let { card -> step.place(card); waitAsPageDoes(card) }
    }
}

/**
 * Whether [card] can hide itself as it's built or later, which no condition of its own says ([buildSection]):
 * auto-entities and entity-filter with `show_empty: false` (nothing to show), button-card with `hidden`, the energy
 * compare card, or a conditional holding one of those. A stack stays, whatever its cards do.
 */
internal fun mayHideItself(card: CardConfig): Boolean = when (card.type) {
    "custom:auto-entities" -> !card.raw.optBoolean("show_empty", true)
    "entity-filter" -> card.raw.opt("show_empty") == false
    "custom:button-card" -> card.raw.has("hidden")
    // Until its period is compared with another.
    "energy-compare" -> true
    // HA's administrator tiles hide for anyone else, and with `hide_empty` while they count none.
    "updates", "repairs", "discovered-devices" -> true
    "home-summary" -> card.raw.optBoolean("hide_empty", false)
    "conditional" -> card.childCards.any(::mayHideItself)
    else -> false
}

/** A section's title as the plan counts it ([sectionSlices]): one line of 15 px text. */
private const val SECTION_TITLE_DP = 20f

/** `dense_section_placement`, as hui-sections-view reads it (`Boolean(…)`). */
internal val ViewConfig.denseSections: Boolean get() = truthy(raw.opt("dense_section_placement"))

internal fun VitroView.sectionGrid(ctx: VitroCardContext, span: Int): HaGridLayout {
    val vars = ctx.theme.vars
    val rowGap = ThemeResolver.parseDimensionDp(vars["ha-section-grid-row-gap"], 8f)
    val colGap = ThemeResolver.parseDimensionDp(vars["ha-section-grid-column-gap"], 8f)
    return HaGridLayout(context, 12 * span, colGap * dp, rowGap * dp, stretch = true).apply { cullsChildren = true }
}

internal fun VitroView.prepareSectionsPartial(view: ViewConfig) {
    if (!scheduler.sliceAll) return
    val inputs = viewCache.preparedNative[scheduler.buildingIndex] ?: return
    val ahead = cardsAhead(view, inputs.web)
    val total = view.allSections.sumOf { it.cards.size }
    inputs.partial = if (ahead.size < total) PreparedSections(ahead) else null
}

internal fun VitroView.sidebarScreenRefresher(
    view: ViewConfig,
    sideView: ViewConfig,
    ctx: VitroCardContext,
    rowGap: Float,
    stacked: Boolean,
    tabbed: Boolean,
    sideViews: List<HaGridLayout>,
    sideSlices: () -> List<SectionSlices>?,
): (List<HaGridLayout>, IdentityHashMap<CardConfig, Boolean>) -> Unit = { mainViews, first ->
    val sb = view.sidebar
    if (sb != null) {
        val showSide = ctx.holds(sb.visibility) && (!tabbed || viewCache.viewKey(view) in viewCache.sidebarTabs)
        val hidden = if (showSide) sideViews.indices.filterTo(HashSet()) { sideViews[it].visibility == View.GONE } else sb.sections.indices.toSet()
        val start = if (stacked && !tabbed) {
            val mainGone = mainViews.indices.filterTo(HashSet()) { mainViews[it].visibility == View.GONE }
            val none = dev.glassworks.engine.vitro.model.ViewHeader.NONE
            IntArray(1).also { sectionSlices(view.copy(sidebar = null, header = none), ctx, { 1 }, rowGap, gone = mainGone, bottom = it) }[0]
        } else 0
        val latest = sectionSlices(sideView, ctx, { 1 }, rowGap, gone = hidden, startPx = start, quiet = if (showSide) emptySet() else sb.sections.indices.toSet())
        val existing = sideSlices()
        sb.sections.forEachIndexed { i, section ->
            val plan = latest[i]
            existing?.getOrNull(i)?.let { plan.earlyCamera.copyInto(it.earlyCamera) }
            section.cards.forEachIndexed { k, card -> first[card] = !plan.later[k] }
        }
    }
}

/**
 * Builds the `sidebar:` column of a sections view. During an off-screen prepared build with [BuildScheduler.pendingPrep],
 * planning and per-section slot placement are split into quiet-time prep steps just like [populateSections], keeping
 * the first build step bounded even on large sidebars.
 */
internal fun VitroView.buildSectionsSidebar(
    view: ViewConfig,
    ctx: VitroCardContext,
    rowGap: Float,
    stacked: Boolean,
    tabbed: Boolean,
    sideTabChosen: Boolean,
    sideSteps: MutableList<Pair<Int, CardStep>>,
): Pair<SidebarColumn, ((List<HaGridLayout>, IdentityHashMap<CardConfig, Boolean>) -> Unit)?>? {
    val sb = view.sidebar ?: return null
    val drawSidebarBackground = dev.glassworks.engine.vitro.data.HaRelease.has(dev.glassworks.engine.vitro.data.HaChange.SECTION_SIDEBAR_BACKGROUND, ctx.haConfig())
    val none = dev.glassworks.engine.vitro.model.ViewHeader.NONE
    val sideSections = if (drawSidebarBackground) sb.sections else sb.sections.map { it.copy(background = null) }
    val sideView = view.copy(sections = sideSections, sidebar = null, header = none, badges = if (stacked) emptyList() else view.badges)
    val slicing = scheduler.pendingSteps != null && scheduler.sliceSections && sb.sections.isNotEmpty()
    val prep = scheduler.pendingPrep?.takeIf { scheduler.sliceAll && slicing }
    fun step(action: () -> Unit) { if (prep == null) action() else prep.addLast(action) }
    var sideStart = 0
    var sideSlices: List<SectionSlices>? = null
    if (slicing) {
        step {
            sideStart = if (stacked && !tabbed) {
                IntArray(1).also { sectionSlices(view.copy(sidebar = null, header = none), ctx, { 1 }, rowGap, bottom = it) }[0]
            } else 0
            val hidden = if (ctx.holds(sb.visibility) && (!tabbed || sideTabChosen)) emptySet() else sb.sections.indices.toSet()
            sideSlices = sectionSlices(sideView, ctx, { 1 }, rowGap, gone = hidden, startPx = sideStart, quiet = hidden)
        }
    }
    val sideViews = ArrayList<HaGridLayout>(sb.sections.size)
    // Built first, but numbered after the main grid in CardRouter.viewRoots.
    var cardOffset = view.sections.sumOf { it.cards.size }
    val sectionCtx = VitroCardContext(ctx.session, ctx.scope.inGridSection())
    val column = SidebarColumn(context, rowGap * dp).apply {
        for ((i, sec) in sb.sections.withIndex()) {
            val offset = cardOffset
            cardOffset += sec.cards.size
            val inner = sectionGrid(ctx, 1)
            step {
                buildSection(
                    sec, sectionCtx, 1, offset, sideSlices?.get(i), sideSteps,
                    existingGrid = inner, outerVisibility = sb.visibility, drawBackground = drawSidebarBackground,
                )
                wrapConditions(sec.visibility, inner, ctx, contentShown = { !sectionContentHidden(sec, inner) }, onRecheck = { r -> inner.onChildVisibilityChanged = { snap -> r(snap) } })
                waitAsPageDoes(inner)
            }
            addView(inner, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))
            sideViews += inner
        }
        wrapConditions(sb.visibility, this, ctx)
        // A sidebar section that hid itself as it built: the ones below come up, as the sections' do.
        step { sideSlices?.let { settleHiddenSections(sideView, ctx, { 1 }, rowGap, sideViews, it, sideSteps, sideStart) } }
    }
    val refresher = if (slicing && scheduler.sliceAll) sidebarScreenRefresher(view, sideView, ctx, rowGap, stacked, tabbed, sideViews) { sideSlices } else null
    return column to refresher
}

/**
 * Both builds use the same grid and column rules. A foreground build fills each section immediately.
 * An idle build inserts empty grids now and schedules planning, each section and final placement separately.
 */
internal fun VitroView.populateSections(
    view: ViewConfig,
    ctx: VitroCardContext,
    grid: HaGridLayout,
    sectionViews: MutableList<HaGridLayout>,
    builtSpans: IntArray,
    rowGap: Float,
    columnsFor: (Int) -> Int,
    prep: ArrayDeque<() -> Unit>?,
    extraSteps: List<Pair<Int, CardStep>>,
    onCardBuilt: ((Int, Int, View) -> Unit)? = null,
    refreshSideScreen: ((List<HaGridLayout>, IdentityHashMap<CardConfig, Boolean>) -> Unit)? = null,
    onReady: () -> Unit,
) {
    fun step(action: () -> Unit) {
        if (prep == null) action() else prep.addLast(action)
    }
    val steps = ArrayList<Pair<Int, CardStep>>()
    var slices: List<SectionSlices>? = null
    if (viewCache.preparedNative[scheduler.buildingIndex]?.partial == null) prepareSectionsPartial(view)
    if (scheduler.pendingSteps != null && scheduler.sliceSections) {
        step { slices = sectionSlices(view, ctx, columnsFor, rowGap).numberPlaces() }
        if (scheduler.sliceAll) {
            scheduler.pendingScreen = {
                val gone = sectionViews.indices.filterTo(HashSet()) { sectionViews[it].visibility == View.GONE }
                val latest = sectionSlices(view, ctx, columnsFor, rowGap, gone = gone)
                val first = IdentityHashMap<CardConfig, Boolean>()
                view.sections.forEachIndexed { i, section ->
                    val plan = latest[i]
                    slices?.get(i)?.let { plan.earlyCamera.copyInto(it.earlyCamera) }
                    section.cards.forEachIndexed { k, card -> first[card] = !plan.later[k] }
                }
                refreshSideScreen?.invoke(sectionViews, first)
                first
            }
        }
    }
    // Clarity follows CardRouter.viewRoots order even when chunks from adjacent sections interleave.
    val sectionCtx = VitroCardContext(ctx.session, ctx.scope.inGridSection())
    var cardOffset = 0
    for ((i, sec) in view.sections.withIndex()) {
        val offset = cardOffset
        cardOffset += sec.cards.size
        val span = builtSpans[i]
        val inner = sectionGrid(ctx, span)
        step {
            buildSection(sec, sectionCtx, span, offset, slices?.get(i), steps, existingGrid = inner, onCardBuilt = onCardBuilt?.let { cb -> { k, v -> cb(i, k, v) } })
            var recheck: ((Boolean) -> Unit)? = null
            wrapConditions(
                sec.visibility, inner, ctx,
                contentShown = { !sectionContentHidden(sec, inner) },
                onRecheck = { recheck = it },
            )
            inner.onChildVisibilityChanged = { snap -> recheck?.invoke(snap) }
            waitAsPageDoes(inner)
        }
        sectionViews += inner
        grid.addView(inner, HaGridLayout.LayoutParams(span))
    }
    step {
        onReady()
        slices?.let { settleHiddenSections(view, ctx, columnsFor, rowGap, sectionViews, it, steps) }
        // Merge the sidebar and main grid in vertical order, keeping each band together.
        scheduler.pendingSteps?.addAll((steps + extraSteps).sortedBy { it.first }.map { it.second })
    }
}
