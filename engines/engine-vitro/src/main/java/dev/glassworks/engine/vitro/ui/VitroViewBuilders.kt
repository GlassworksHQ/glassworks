/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.OnAttachStateChangeListener
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardStates
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.PinnedPlacement
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView.Companion.FIRST_SCREEN_SHARE
import dev.glassworks.ui.Inter
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/**
 * Sends a `position: fixed` card to the current view's overlay instead of the scrolling layout. False (and
 * nothing happens) for every other card, or outside a view build.
 */
internal fun VitroView.pinIfFixed(
    card: CardConfig,
    ctx: VitroCardContext,
    sectionVisibility: List<VisibilityCondition> = emptyList(),
    layout: String? = null,
    sectionCardIndex: Int = -1,
): Boolean {
    val sink = scheduler.pendingPinned ?: return false
    val mod = layoutStyle(card, ctx)
    if (!mod.positionFixed) return false
    // A fixed card still lives in its section: when the section hides, so does the card.
    val view = wrapVisibility(card, buildCard(card, ctx, fillViewport = false, layout = layout), ctx, sectionVisibility)
    if (sectionCardIndex >= 0) clarity?.cardBuilt(scheduler.buildingIndex, sectionCardIndex, card, view)
    sink += view to pinnedLayoutParams(mod, fillsHeight = CardSpecs[card.type]?.fullHeight == true)
    return true
}

/** Fixed lengths are converted once. Percentages follow the viewport, including through a tab's overlay box. */
private class PinnedLength(private val pixels: Int = 0, private val fraction: Float = 0f) {
    fun at(extent: Int): Int = pixels + (fraction * extent).toInt()
}

internal class PinnedLayoutParams(gravity: Int, private val resolve: FrameLayout.LayoutParams.() -> Boolean) :
    FrameLayout.LayoutParams(0, 0, gravity) {
    init {
        refresh()
    }

    fun refresh() = resolve()
}

/**
 * Overlay [FrameLayout.LayoutParams] for a pinned card: gravity from its offsets/transform, margins in dp. Its
 * height is the card-mod `height`, else, for `position: fixed` on a card whose own `ha-card` is `height: 100%`
 * ([fillsHeight]), the viewport's: the viewport is a fixed box's containing block, so HA draws such a card as tall
 * as the screen (a tile pinned with `bottom: 24px` runs from 24 px above the top to 24 px above the bottom, its
 * content centered). Otherwise the card's own height.
 */
internal fun VitroView.pinnedLayoutParams(mod: CardModStyle, fillsHeight: Boolean = false): FrameLayout.LayoutParams {
    fun length(raw: String?): PinnedLength? {
        val v = raw?.trim()?.lowercase() ?: return null
        Regex("""^(-?[\d.]+)%$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { PinnedLength(fraction = it / 100f) }
        }
        Regex("""^(-?[\d.]+)(px|dp)?$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { PinnedLength(px(it)) }
        }
        Regex("""^(-?[\d.]+)r?em$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { PinnedLength(px(it * 16f)) }
        }
        return null
    }
    val horizontal = when {
        mod.fixedCenterX -> Gravity.CENTER_HORIZONTAL
        // Both insets with a width: `left` wins, as CSS resolves it in a left-to-right page.
        mod.fixedLeft == null && mod.fixedRight != null -> Gravity.END
        else -> Gravity.START
    }
    val vertical = when {
        mod.fixedCenterY -> Gravity.CENTER_VERTICAL
        mod.fixedTop == null && mod.fixedBottom != null -> Gravity.BOTTOM
        else -> Gravity.TOP
    }
    // `left` and `right` alone stretch it between them (CSS 2.2 §10.3.7), and it follows the page's width.
    val stretched = mod.fixedLeft != null && mod.fixedRight != null && mod.fixedWidth.let { it == null || it.trim().lowercase() in PinnedPlacement.UNSET }
    val fullHeight = fillsHeight && mod.fixedToViewport && mod.fixedHeight?.trim()?.lowercase() != "auto"
    val fixedWidth = length(mod.fixedWidth)
    val fixedHeight = length(mod.fixedHeight)
    val top = length(mod.fixedTop.takeUnless { mod.fixedCenterY })
    val bottom = length(mod.fixedBottom.takeUnless { mod.fixedCenterY })
    val start = length(mod.fixedLeft.takeUnless { mod.fixedCenterX })
    val end = length(mod.fixedRight.takeUnless { mod.fixedCenterX })
    return PinnedLayoutParams(horizontal or vertical) {
        val w = viewport.widthPx
        val h = viewport.heightPx
        val nextWidth = fixedWidth?.at(w)?.takeIf { it > 0 } ?: if (stretched) MATCH_PARENT else WRAP_CONTENT
        val nextHeight = fixedHeight?.at(h)?.takeIf { it > 0 } ?: if (fullHeight) h else WRAP_CONTENT
        val t = top?.at(h) ?: 0
        val b = bottom?.at(h) ?: 0
        val l = start?.at(w) ?: 0
        val r = end?.at(w) ?: 0
        if (width == nextWidth && height == nextHeight && topMargin == t && bottomMargin == b &&
            marginStart == l && marginEnd == r
        ) return@PinnedLayoutParams false
        width = nextWidth
        height = nextHeight
        topMargin = t
        bottomMargin = b
        marginStart = l
        marginEnd = r
        true
    }
}

/**
 * Panel view: single full-width card. A full-viewport island (custom panel card or iframe) fills the viewport
 * and manages its own scrolling, while a native card or container (such as `custom:mod-card` wrapping a stack)
 * is in a scroller, so tall panels scroll instead of clipping, and is as tall as the view where HA's is ([fillsPanel]).
 */
internal fun VitroView.buildPanelView(view: ViewConfig, ctx: VitroCardContext): View {
    val frame = view.cards.firstOrNull()?.let { panelContent(view, ctx, it) } ?: FrameLayout(context)
    // A panel subview keeps HA's toolbar, its back arrow, header hidden or not (#1001); the card fills the rest.
    if (!view.subview) return frame
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(subviewBackRow(view, ctx), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
}

/**
 * A subview's tree: its toolbar ([subviewBackRow]) over the view's scroller. HA's header is `position: fixed`, so the
 * toolbar stays while the cards scroll under it; [VitroView.currentScroll] finds [scroll] inside, and the bottom inset
 * goes to it (#2957).
 */
internal class SubviewFrame(context: android.content.Context, toolbar: View, val scroll: InsetScrollView, banner: View? = null) : LinearLayout(context), BottomInsetTarget {
    init {
        orientation = VERTICAL
        addView(toolbar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        banner?.let { addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    override fun applyBottomInset(px: Int) = scroll.applyBottomInset(px)
    override fun applyBottomCover(area: android.graphics.Rect?) = scroll.applyBottomCover(area)
}

/**
 * HA's view `badges`: a scrollable row of live entity pills above the cards, centered unless [gravity] says otherwise
 * (a sections view's header aligns them by its layout, [buildViewHeader]). With [wrap] (a sections view header's
 * `badges_wrap: wrap`) the pills go on to more rows instead ([BadgeWrapRow]). [side]: the margin
 * at each side, px. Either way the pills' row is the returned view's first child.
 */
internal fun VitroView.buildBadgeBar(badges: List<CardConfig>, ctx: VitroCardContext, gravity: Int = Gravity.CENTER, wrap: Boolean = false, side: Int = 0): View {
    if (wrap) {
        val rows = BadgeWrapRow(context, px(8f), gravity and Gravity.HORIZONTAL_GRAVITY_MASK).apply { setPadding(side, 0, side, 0) }
        for (badge in badges) {
            val pill = buildBadge(badge, ctx) ?: continue
            rows.addView(wrapVisibility(badge, pill, ctx))
        }
        return android.widget.FrameLayout(context).apply { addView(rows, LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
    }
    // isFillViewport makes the row at least as wide as the screen, so the gravity places the pills while they fit;
    // once they don't, the row grows and scrolls.
    val row = MirrorLinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        this.gravity = gravity
        gapBetweenShown(px(8f), vertical = false)
        setPadding(side, 0, side, 0)
    }
    for (badge in badges) {
        val pill = buildBadge(badge, ctx) ?: continue
        row.addView(wrapVisibility(badge, pill, ctx), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
    }
    val scroll = BadgeScroll(context)
    scroll.addView(row, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    return scroll
}

/**
 * HA's sections view's sections (`hui-sections-view.ts` `.content`), in the frame [buildSectionsView] gives them (its
 * padding, width and header): as many columns as fit (at most `max_columns`, [sectionsMaxColumns]), and no more than
 * the sections need, plus one for the sidebar while [sidebarShown]; the sections get all but the sidebar's
 * (`--content-column-count`), and [onColumns] is told the whole count (`--column-count`). `--ha-view-sections-row-gap`
 * and the column gap (the narrow one at 600 px and below) between sections. A hidden section takes no room: one whose
 * `visibility` conditions fail, or whose cards are all hidden (`hui-section.ts`, `_updateVisibility`: a conditional
 * card's `hidden`). The columns count only the sections still shown (`_computeSectionsCount`), live, as a section is
 * dropped or comes back.
 *
 * In a view build, the cards below the first screen are added later, a few at a time between frames, as a masonry
 * view's are ([SectionSlices], [SlicedBuild]).
 */
internal fun VitroView.buildSectionsLayout(
    view: ViewConfig,
    ctx: VitroCardContext,
    widthDp: Int,
    sidebarShown: () -> Boolean = { false },
    onColumns: (Int) -> Unit = {},
    extraSteps: List<Pair<Int, CardStep>> = emptyList(),
    onReflowReady: (((nextMaxColumns: Int, nextColGapPx: Float) -> Boolean) -> Unit)? = null,
): HaGridLayout {
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val narrow = widthDp <= 600
    val colGap = if (narrow) dim("ha-view-sections-narrow-column-gap", 8f) else dim("ha-view-sections-column-gap", 32f)
    val rowGap = dim("ha-view-sections-row-gap", 24f)
    var maxColumns = sectionsMaxColumns(view, ctx, widthDp)
    // HA: `max(min(columns that fit, sections' span + the sidebar's), 1)`, the span of the sections that show.
    fun totalFor(shownSpan: Long, limit: Int = maxColumns) = minOf(limit.toLong(), shownSpan + if (sidebarShown()) 1L else 0L).coerceAtLeast(1L).toInt()
    fun columnsFor(shownSpan: Long, limit: Int = maxColumns) = totalFor(shownSpan, limit).let { if (sidebarShown()) (it - 1).coerceAtLeast(1) else it }
    val allSpan = view.sections.sumOf { it.columnSpan.toLong() }
    var cols = columnsFor(allSpan)
    val builtSpans = IntArray(view.sections.size) { i -> view.sections[i].columnSpan.coerceIn(1, cols) }
    val grid = HaGridLayout(context, cols, colGap * dp, rowGap * dp, stretch = false).apply { dense = view.denseSections }
    val sectionViews = ArrayList<HaGridLayout>(view.sections.size)
    val sectionSpacePx = px(dim("ha-space-2", 8f))
    // Sections that showed no card at build leave the grid before its first layout, and so do their columns.
    fun applyColumns() {
        val hidden = BooleanArray(view.sections.size) { i -> sectionViews[i].visibility == GONE }
        val shownSpan = view.sections.indices.sumOf { i -> if (hidden[i]) 0L else view.sections[i].columnSpan.toLong() }
        onColumns(totalFor(shownSpan))
        val next = columnsFor(shownSpan)
        if (next != cols) {
            cols = next
            grid.columns = next
            view.sections.forEachIndexed { i, sec ->
                val span = sec.columnSpan.coerceIn(1, next)
                sectionViews[i].columns = 12 * span
                sectionViews[i].layoutParams = HaGridLayout.LayoutParams(span)
            }
        }
        // `hui-sections-view.ts` `computeSectionsBackgroundAlignment`: sibling sections without a background in a
        // multi-column row containing a background section get `--ha-space-2` top/bottom alignment margins.
        val aligned = sectionsNeedingBackgroundAlignment(view.sections, hidden, cols)
        view.sections.forEachIndexed { i, sec ->
            if (sec.background == null) {
                val padY = if (i in aligned) sectionSpacePx else 0
                val inner = sectionViews[i]
                if (inner.paddingTop != padY || inner.paddingBottom != padY) {
                    inner.setPadding(0, padY, 0, padY)
                }
            }
        }
    }
    val prep = scheduler.pendingPrep?.takeIf {
        scheduler.sliceAll && scheduler.sliceSections && scheduler.pendingSteps != null &&
            view.sections.isNotEmpty() && !(maxColumns <= 1 && view.sidebar?.tabbed == true)
    }
    val placedCards = ArrayList<Triple<Int, Int, View>>()
    val layersForReflow = layerPool.buildingLayers
    populateSections(view, ctx, grid, sectionViews, builtSpans, rowGap, { columnsFor(it.toLong()) }, prep, extraSteps, { i, k, v -> placedCards += Triple(i, k, v) }) {
        if (layerPool.cardLayers == LayerPool.CardLayers.BIG && view.sections.any { s -> s.cards.any { keepsMoving(it, context) } }) {
            for ((i, sec) in view.sections.withIndex()) {
                if (sec.cards.none { keepsMoving(it, context) || playsLiveVideo(it) }) {
                    layerPool.cacheStaticColumn(this, sectionViews[i])
                }
            }
        }
        applyColumns()
        grid.onChildVisibilityChanged = { applyColumns() }
    }
    // Install the same reflow callback before returning either a finished grid or its off-screen shells.
    onReflowReady?.invoke { nextMax, nextColGapPx ->
        val nextBuildCols = columnsFor(allSpan, nextMax)
        if (view.sections.indices.any { i -> builtSpans[i] != view.sections[i].columnSpan.coerceIn(1, nextBuildCols) }) return@invoke false
        maxColumns = nextMax
        grid.colGap = nextColGapPx
        applyColumns()
        if (layersForReflow != null && placedCards.isNotEmpty() && layerPool.cardLayers == LayerPool.CardLayers.BIG) {
            val nextSlices = sectionSlices(view, ctx, { columnsFor(it.toLong()) }, rowGap).numberPlaces()
            val updated = java.util.IdentityHashMap<View, Int>(placedCards.size)
            for ((si, ki, v) in placedCards) nextSlices.getOrNull(si)?.places?.getOrNull(ki)?.let { updated[v] = it }
            layersForReflow.updatePlaces(updated, layerPool)
        }
        true
    }
    return grid
}

/**
 * `hui-section.ts`: a section whose cards are all hidden is hidden itself (`content.length > 0 && every hidden`):
 * no cell in the sections grid. A section without cards stays, and so does one with a title, which shows.
 */
internal fun VitroView.sectionContentHidden(section: SectionConfig, grid: HaGridLayout): Boolean =
    section.title == null && grid.childCount > 0 && (0 until grid.childCount).all { grid.getChildAt(it).visibility == GONE }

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
 * one pass makes it. A card hidden by its conditions still waits: its placeholder is hidden too. [alwaysShows]: what
 * holds these cards stays whatever they do (a pop-up), so none is built for that answer.
 */
internal fun VitroView.buildSection(
    section: SectionConfig,
    ctx: VitroCardContext,
    span: Int,
    cardOffset: Int,
    slices: SectionSlices? = null,
    steps: MutableList<Pair<Int, CardStep>>? = null,
    outerVisibility: List<VisibilityCondition> = emptyList(),
    alwaysShows: Boolean = false,
    drawBackground: Boolean = true,
    existingGrid: HaGridLayout? = null,
    onCardBuilt: ((Int, View) -> Unit)? = null,
): HaGridLayout {
    // What hides the section from outside it (the sidebar's own `visibility`) hides it as its own conditions do.
    val sectionVisibility = outerVisibility + section.visibility
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val rowGap = dim("ha-section-grid-row-gap", 8f)
    val rowHeight = dim("ha-section-grid-row-height", 56f)
    val columns = 12 * span
    // Its cards are drawn only near the viewport ([ViewportCull]).
    val grid = existingGrid ?: sectionGrid(ctx, span)
    if (drawBackground) section.background?.let { bg -> applySectionBackground(grid, bg, ctx) }
    // A card that throws past its own guards (CardSurface's, or the ContainedCard round every other card) still
    // becomes HA's error card in its slot: the grid is the last line.
    // The swap runs after the build, when the scheduler no longer holds this view's index.
    val viewIndex = scheduler.buildingIndex
    val slotIndices = java.util.IdentityHashMap<View, Int>()
    grid.onChildFailed = { child ->
        val k = slotIndices.remove(child)
        val i = grid.indexOfChild(child)
        if (k != null && i >= 0) {
            val card = section.cards[k]
            val lp = child.layoutParams
            grid.removeViewAt(i)
            releaseBuildListeners(child)
            // Its visibility conditions still hold: a hidden card stays hidden as the error card.
            val replacement = wrapVisibility(card, errorCard(card, ctx), ctx)
            grid.addView(replacement, i, lp)
            clarity?.cardBuilt(viewIndex, cardOffset + k, card, replacement)
            grid.childVisibilityChanged()
        }
    }
    section.title?.let { title ->
        grid.addView(TextView(context).apply {
            text = title
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f)
            setTextColor(ctx.theme.primaryTextColor)
            cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, 15f)
            setPadding(px(4f), 0, px(4f), 0)
        }, HaGridLayout.LayoutParams(columns, full = true))
    }
    fun heightCss(rowSize: Double?) = rowSize?.let { r -> (r * (rowHeight + rowGap) - rowGap).toFloat().coerceAtLeast(0f) }
    /** [size]'s slot: `grid-row: span var(--row-size, 1)`, a card with a fixed number of rows spans them. */
    fun slotParams(size: HaGridSize) =
        HaGridLayout.LayoutParams.slot(size.columns?.coerceAtMost(columns) ?: columns, heightCss(size.rowSize), dp, size.rows ?: 1, full = size.columns == null)

    /** Build the card at [k] with the layout params and listeners its slot needs. */
    fun slotCard(k: Int, earlyCameras: Boolean): View {
        val card = section.cards[k]
        // An island in the slot is told its layout and height, as hui-card tells its card. A Mushroom card with
        // collapsible controls has a row more while its entity is active (`getGridOptions`), which HA's grid redraws
        // as the state changes: a native card's slot follows it ([followMushroomSize]). An island can't be told a
        // new height yet, so there the card's own height decides it.
        val collapsible = card.type in HaGridSize.MUSHROOM_BASE_CARDS && card.raw.optBoolean("collapsible_controls") &&
            card.raw.optJSONObject("grid_options")?.has("rows") != true && card.raw.optJSONObject("layout_options")?.has("grid_rows") != true
        val planned = HaGridSize.of(card, stateForBuild(card), haConfig = ctx.haConfig(), missing = isMissing(card))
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
        clarity?.cardBuilt(viewIndex, cardOffset + k, card, cardView)
        slotIndices[cardView] = k
        cacheCardAsLayer(cardView, card, ctx, place = slices?.places?.get(k) ?: (cardOffset + k))
        onCardBuilt?.invoke(k, cardView)
        if (earlyCameras) startCamerasEarly(cardView)
        val lp = slotParams(size)
        cardView.layoutParams = lp
        // An island's own card answers getGridOptions, as HA's grid section asks hui-card on each render: its slot
        // follows the answer (Bubble Card's fraction of a row, a Mushroom template card's row per feature, HA's
        // error card when the card's setConfig refused its config), and the page's slot height with it.
        (islandsIn(built).singleOrNull() as? dev.glassworks.engine.vitro.cards.WebIslandCardView)
            ?.takeIf { it.config.raw.toString() == card.raw.toString() }
            ?.let { island ->
                island.onGridOptions = { options ->
                    val next = HaGridSize.of(card, stateForBuild(card), options, ctx.haConfig())
                    val nextSpan = next.columns?.coerceAtMost(columns) ?: columns
                    val nextCss = heightCss(next.rowSize)
                    val now = cardView.layoutParams as? HaGridLayout.LayoutParams
                    val nextLp = HaGridLayout.LayoutParams.slot(nextSpan, nextCss, dp, next.rows ?: 1, next.columns == null)
                    // Bubble Card's answers are fractions of a row (a separator's 0.8, a stack's 1.3): its exact height counts too.
                    val sameExact = now != null && (now.fixedExact == nextLp.fixedExact || (now.fixedExact.isNaN() && nextLp.fixedExact.isNaN()))
                    if (now == null || now.span != nextSpan || now.fixedHeight != nextLp.fixedHeight || !sameExact || now.rowSpan != nextLp.rowSpan || now.full != nextLp.full) {
                        cardView.layoutParams = nextLp
                    }
                    island.setGridSlot(dev.glassworks.engine.vitro.cards.IslandGrid(nextCss, next.rowSize, next.columns))
                }
            }
        if ((collapsible && !inIsland || HaGridSize.mushroomFollowsState(card) && islandsIn(built).isEmpty()) && built !is ErrorCardView) followMushroomSize(card, cardView, ctx, size, ::slotParams)
        return cardView
    }

    // Whether something in the section is sure to show: only then may a card that could hide itself wait. A section with
    // a title always shows, and one whose own conditions fail is hidden whatever its cards do.
    var oneShows = alwaysShows || section.title != null || !ctx.holds(sectionVisibility)
    // The card before was built early (it could hide itself) and shares a grid row with this one: this one comes too.
    var forcedRow = false
    for ((k, card) in section.cards.withIndex()) {
        // The plan knows which cards are pinned: no card-mod parsed again for the others.
        if ((slices == null || slices.pinned[k]) &&
            pinIfFixed(card, ctx, sectionVisibility, layout = "grid", sectionCardIndex = cardOffset + k)
        ) {
            // HA keeps the fixed card's grid slot (empty, but it still takes a row gap) while it's shown.
            val pinnedSlot = wrapVisibility(card, View(context), ctx)
            grid.addView(pinnedSlot, HaGridLayout.LayoutParams(columns, full = true))
            if (pinnedSlot.visibility != GONE) oneShows = true
            continue
        }
        val later = steps != null && slices != null && slices.later[k]
        // A card hidden by its conditions is hidden built or not: only a card shown now may turn out hidden by itself.
        if (steps == null || slices == null ||
            (!scheduler.sliceAll && (!later || forcedRow || (!oneShows && mayHideItself(card) && shownNow(card, ctx))))) {
            val v = slotCard(k, earlyCameras = slices == null || slices.earlyCamera[k])
            grid.addView(v)
            if (v.visibility != GONE) oneShows = true
            forcedRow = later && slices.joinsNext[k]
            continue
        }
        // Below the first screen (or every card during a sliced off-screen build): a placeholder holds the slot until its chunk.
        // A card that waits for the page to open reads its state then: none is waited for on its account.
        val waits = viewCache.preparedNative[scheduler.buildingIndex]?.partial?.waits(card) == true
        val lp = slotParams(HaGridSize.of(card, if (waits) peekState(card) else stateForBuild(card), haConfig = ctx.haConfig(), missing = isMissing(card)))
        val slot = View(context).apply {
            layoutParams = lp
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            if (lp.fixedHeight == null) minimumHeight = slices.autoHeightPx(k)
        }
        val held = wrapVisibility(card, slot, ctx)
        grid.addView(held)
        // Shown now, and it can't hide itself: the section shows.
        if (held.visibility != GONE && !mayHideItself(card)) oneShows = true
        steps += slices.queueAt[k] to CardStep(card, { slotCard(k, earlyCameras = slices.earlyCamera[k]) }, { v ->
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
        }, joinsNext = if (later) slices.joinsNext[k] else false, firstScreen = !later)
    }
    return grid
}

/** Whether Home Assistant said it has no such entity as [card]'s. */
internal fun VitroView.isMissing(card: CardConfig): Boolean = card.entity?.let(store::isMissing) == true

/**
 * A Mushroom card whose controls come and go in a sections grid ([HaGridSize.mushroomFollowsState]): its slot takes the
 * columns and rows `getGridOptions` gives for each state of its entity ([HaGridSize.mushroomGrid]: a row for the controls,
 * and 6 columns, not 3, for a card with nothing else), as HA's grid sizes it again on every state. The config's own
 * `grid_options` still win. [size] is the slot's as built; [params] makes a slot of a size.
 */
internal fun VitroView.followMushroomSize(card: CardConfig, slot: View, ctx: VitroCardContext, size: HaGridSize, params: (HaGridSize) -> HaGridLayout.LayoutParams) {
    val eid = card.entity ?: return
    var current = size
    fun update() {
        val next = HaGridSize.of(card, store[eid], haConfig = ctx.haConfig(), missing = isMissing(card))
        if (next == current) return
        current = next
        slot.layoutParams = params(next)
    }
    // The card's own state read, off its own guard: one it can't take shows the card's error card ([runGuarded]).
    fun subscribe() = slot.pageStates(ctx).follow(eid, ::update)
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

private const val MASONRY_PREP_THRESHOLD = 40
private const val MASONRY_PREP_BATCH = 16

/**
 * HA's masonry view: the cards dealt into columns by [HaMasonry], the columns at most 500 px wide and centered
 * ([MasonryColumnsLayout]), `#columns { margin: 0 4px }` under the view's 4 px top padding, and each card in
 * `--masonry-view-card-margin` (4px 4px 8px), at every width. A theme's
 * `--masonry-view-padding` (Vitro's own) replaces the view's padding.
 */
internal fun VitroView.buildMasonryLayout(cards: List<CardConfig>, ctx: VitroCardContext, widthDp: Int): View {
    val docked = sidebar.docked
    val viewIndex = scheduler.buildingIndex
    val inputs = viewCache.preparedNative[viewIndex]
    val deferred = scheduler.pendingSteps
    val prep = scheduler.pendingPrep?.takeIf { scheduler.sliceAll && deferred != null && cards.size > MASONRY_PREP_THRESHOLD }
    val ahead = if (scheduler.sliceAll && inputs != null) cardsAhead(cards, inputs.web) else null
    val mixed = ahead != null && ahead.size < cards.size
    // Reading a deferred card's size must not register a missing-state watch for it.
    val states = CardStates(store, if (mixed) ::peekState else ::stateForBuild, ctx.haConfig())
    // A view over the screensaver has a width of its own ([widthDp]).
    val ofPage = viewIndex >= 0
    val row = MasonryColumnsLayout(context) { px(if ((if (ofPage) viewport.widthDp else widthDp) < 600) 600f else 500f) }.apply { applyViewPadding(this, ctx) }
    val columns = ArrayList<CardColumn>()
    inputs?.partial = if (mixed) PreparedMasonry(ahead.orEmpty(), columns) else null
    val margin = cardMargin(ctx)
    var viewportDp = viewport.heightPx / dp
    var firstScreenDp = viewportDp * FIRST_SCREEN_SHARE

    var placed: List<IndexedValue<CardConfig>>? = null
    var placement = IntArray(0)
    var count = 0
    var sizes = DoubleArray(0)
    var viewHasMoving = false
    var columnHasMoving = BooleanArray(0)
    var tops = DoubleArray(0)
    var refreshed: DoubleArray? = null

    fun takeTop(k: Int, card: CardConfig, precomputedSize: Double = Double.NaN): Double {
        val column = placement[k]
        val top = tops[column]
        if (shownNow(card, ctx)) {
            val s = if (precomputedSize.isNaN()) HaCardSize.of(card, { shownNow(it, ctx) }, states) else precomputedSize
            tops[column] += s * 50.0 + margin[0] + margin[2]
        }
        return top
    }

    fun ensurePlaced() {
        if (placed != null) return
        // A pinned card (card-mod `position: fixed`) goes to the overlay first: it takes no column and no weight.
        val p = cards.withIndex().filter { (_, card) -> !pinIfFixed(card, ctx) }
        val cardSizes = DoubleArray(p.size)
        val (pl, cnt) = HaMasonry.place(p.map { it.value }, widthDp, states, docked, sizesOut = cardSizes) { shownNow(it, ctx) }
        placed = p
        placement = pl
        count = cnt
        sizes = cardSizes
        tops = DoubleArray(cnt) { 4.0 }
        if (scheduler.sliceAll) {
            refreshed = DoubleArray(p.size)
            // Home Assistant deals the cards as the page opens: a condition may have turned since.
            inputs?.stillFits = {
                val now = CardStates(store, ::peekState, ctx.haConfig())
                HaMasonry.place(p.map { it.value }, viewport.widthDp, now, sidebar.docked) { shownNow(it, ctx) }.first.contentEquals(pl)
            }
        }
        for (c in 0 until cnt) {
            val col = cardColumn(ctx)
            columns += col
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT))
        }
        viewHasMoving = layerPool.cardLayers == LayerPool.CardLayers.BIG && p.any { (_, card) -> keepsMoving(card, context) }
        columnHasMoving = BooleanArray(cnt)
        if (viewHasMoving) {
            val columnHasLive = BooleanArray(cnt)
            p.forEachIndexed { k, (_, card) ->
                val colIdx = pl[k]
                if (keepsMoving(card, context)) columnHasMoving[colIdx] = true
                if (playsLiveVideo(card)) columnHasLive[colIdx] = true
            }
            for (c in 0 until cnt) {
                if (!columnHasMoving[c] && !columnHasLive[c]) layerPool.cacheStaticColumn(this, columns[c])
            }
        }
    }

    // Before the count below is first asked for: a pinned card takes no column, and a count that changed here would build the
    // page again at every layout. A page prepared in steps has none ([canPrepare]).
    if (prep == null) ensurePlaced()
    // hui-masonry-view._updateColumns counts viewport media queries, then
    // subtracts one column for an open dock. A cached view checks on return.
    rebuildWhenOther(row, viewIndex) {
        min(HaMasonry.available(viewport.widthDp, sidebar.docked), placed?.size ?: cards.size)
    }

    fun make(configIndex: Int, card: CardConfig, earlyCameras: Boolean, preferLayer: Boolean): View {
        val v = wrapVisibility(card, buildCard(card, ctx, fillViewport = false), ctx)
        clarity?.cardBuilt(viewIndex, configIndex, card, v)
        viewCache.masonryListenerForTests?.let(v::addOnAttachStateChangeListener)
        cacheCardAsLayer(v, card, ctx, place = configIndex, preferLayer = preferLayer)
        if (earlyCameras) startCamerasEarly(v)
        return v
    }

    // The slots keep their columns. While the page waits, a condition can change the space above a slot, and the keyboard
    // or a bar the height of the screen.
    if (scheduler.sliceAll) scheduler.pendingScreen = {
        viewportDp = viewport.heightPx / dp
        firstScreenDp = viewportDp * FIRST_SCREEN_SHARE
        val first = java.util.IdentityHashMap<CardConfig, Boolean>()
        val existing = placed
        if (existing != null) {
            tops.fill(4.0)
            val r = refreshed!!
            existing.forEachIndexed { k, (_, card) ->
                r[k] = takeTop(k, card)
                first[card] = r[k] < firstScreenDp || playsLiveVideo(card)
            }
        } else {
            val (pl, cnt) = HaMasonry.place(cards, widthDp, states, docked) { shownNow(it, ctx) }
            val probeTops = DoubleArray(cnt) { 4.0 }
            cards.forEachIndexed { k, card ->
                val col = pl[k]
                val top = probeTops[col]
                if (shownNow(card, ctx)) probeTops[col] += HaCardSize.of(card, { shownNow(it, ctx) }, states) * 50.0 + margin[0] + margin[2]
                first[card] = top < firstScreenDp || playsLiveVideo(card)
            }
        }
        first
    }

    fun addRange(from: Int, to: Int, target: MutableList<CardStep>?) {
        val p = placed!!
        val end = minOf(to, p.size)
        for (k in from until end) {
            val (configIndex, card) = p[k]
            val column = columns[placement[k]]
            val top = takeTop(k, card, sizes[k])
            refreshed?.set(k, top)
            val onFirst = top < firstScreenDp || playsLiveVideo(card)
            val preferLayer = viewHasMoving && columnHasMoving[placement[k]]
            if (target == null || (!scheduler.sliceAll && onFirst)) {
                column.addView(make(configIndex, card, earlyCameras = top < viewportDp, preferLayer = preferLayer), cardMarginParams(ctx))
            } else {
                val slot = (if (mixed) MasonryGap(context) else View(context)).apply {
                    visibility = GONE
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                column.addView(slot, cardMarginParams(ctx))
                target += CardStep(card, { make(configIndex, card, earlyCameras = (refreshed?.get(k) ?: top) < viewportDp, preferLayer = preferLayer) }, { v ->
                    val at = column.indexOfChild(slot)
                    if (slot is MasonryGap) column.restoreAfter(slot, at + 1)
                    column.removeViewAt(at)
                    column.addView(v, at, cardMarginParams(ctx))
                }, firstScreen = onFirst)
            }
        }
    }

    if (prep != null) {
        prep.addLast { ensurePlaced() }
        var start = 0
        while (start < cards.size) {
            val from = start
            val to = from + MASONRY_PREP_BATCH
            prep.addLast {
                val target = scheduler.pendingSteps ?: return@addLast
                if (from < placed!!.size) addRange(from, to, target)
            }
            start = to
        }
    } else {
        addRange(0, placed!!.size, deferred)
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
    val deferred = scheduler.pendingSteps?.takeIf { scheduler.sliceAll }
    val viewIndex = scheduler.buildingIndex
    val states = CardStates(store, ::stateForBuild, ctx.haConfig())
    val margin = cardMargin(ctx)
    val viewportDp = (viewport.heightPx / dp).toDouble()
    var mainTop = 4.0
    var sideTop = 4.0
    val viewHasMoving = split && layerPool.cardLayers == LayerPool.CardLayers.BIG && cards.any { keepsMoving(it, context) }
    var mainMoving = false
    var sideMoving = false
    fun CardConfig.inSidebar() = raw.optJSONObject("view_layout")?.optString("position") == "sidebar"
    if (viewHasMoving) {
        var mainLive = false
        var sideLive = false
        for (card in cards) {
            val moving = keepsMoving(card, context)
            val live = playsLiveVideo(card)
            if (card.inSidebar()) {
                sideMoving = sideMoving || moving
                sideLive = sideLive || live
            } else {
                mainMoving = mainMoving || moving
                mainLive = mainLive || live
            }
        }
        if (!mainMoving && !mainLive) layerPool.cacheStaticColumn(this, main)
        if (!sideMoving && !sideLive) layerPool.cacheStaticColumn(this, side)
    }
    for ((cardIndex, card) in cards.withIndex()) {
        if (pinIfFixed(card, ctx)) continue
        val inSidebar = card.inSidebar()
        val column = if (inSidebar) side else main
        val top = if (inSidebar && split) sideTop else mainTop
        if (shownNow(card, ctx)) {
            val step = HaCardSize.of(card, { shownNow(it, ctx) }, states) * 50.0 + margin[0] + margin[2]
            if (inSidebar && split) sideTop += step else mainTop += step
        }
        val preferLayer = viewHasMoving && (if (inSidebar) sideMoving else mainMoving)
        fun make(): View {
            val v = wrapVisibility(card, buildCard(card, ctx, fillViewport = false), ctx)
            clarity?.cardBuilt(viewIndex, cardIndex, card, v)
            cacheCardAsLayer(v, card, ctx, preferLayer = preferLayer)
            if (top < viewportDp) startCamerasEarly(v)
            return v
        }
        if (deferred == null) {
            column.addView(make(), cardMarginParams(ctx))
            continue
        }
        val slot = View(context).apply { visibility = GONE }
        column.addView(slot, cardMarginParams(ctx))
        deferred += CardStep(card, ::make, { v ->
            val at = column.indexOfChild(slot)
            column.removeViewAt(at)
            column.addView(v, at, cardMarginParams(ctx))
        }, firstScreen = true)
    }
    if (!split) {
        return SidebarStackLayout(context).apply {
            applyViewPadding(this, ctx)
            addView(main, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }
    return SidebarColumnsLayout(context, main, side).apply { applyViewPadding(this, ctx) }
}
