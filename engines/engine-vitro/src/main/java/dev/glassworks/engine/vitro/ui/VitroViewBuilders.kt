/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.text.TextUtils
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
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.LayoutCardView
import dev.glassworks.engine.vitro.cards.MushroomTitleCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.compat.IslandCardSizes
import dev.glassworks.engine.vitro.compat.PinnedPlacement
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaCardSize
import dev.glassworks.engine.vitro.model.SectionConfig
import dev.glassworks.engine.vitro.model.StrategyPanels
import dev.glassworks.engine.vitro.model.ViewConfig
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.CssVarCalls
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.VitroView.Companion.FIRST_SCREEN_SHARE
import dev.glassworks.engine.vitro.ui.VitroView.Companion.playsLiveVideo
import dev.glassworks.ui.Inter
import kotlin.math.roundToInt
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

/**
 * Overlay [FrameLayout.LayoutParams] for a pinned card: gravity from its offsets/transform, margins in dp. Its
 * height is the card-mod `height`, else, for `position: fixed` on a card whose own `ha-card` is `height: 100%`
 * ([fillsHeight]), the viewport's: the viewport is a fixed box's containing block, so HA draws such a card as tall
 * as the screen (a tile pinned with `bottom: 24px` runs from 24 px above the top to 24 px above the bottom, its
 * content centered). Otherwise the card's own height.
 */
internal fun VitroView.pinnedLayoutParams(mod: CardModStyle, fillsHeight: Boolean = false): FrameLayout.LayoutParams {
    val viewportW = viewport.widthPx
    val viewportH = viewport.heightPx
    fun length(raw: String?, extent: Int): Int? {
        val v = raw?.trim()?.lowercase() ?: return null
        Regex("""^(-?[\d.]+)%$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { (it / 100f * extent).toInt() }
        }
        Regex("""^(-?[\d.]+)(px|dp)?$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { px(it) }
        }
        Regex("""^(-?[\d.]+)r?em$""").matchEntire(v)?.let { m ->
            return m.groupValues[1].toFloatOrNull()?.let { px(it * 16f) }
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
    val w = length(mod.fixedWidth, viewportW)?.takeIf { it > 0 } ?: if (stretched) MATCH_PARENT else WRAP_CONTENT
    val h = length(mod.fixedHeight, viewportH)?.takeIf { it > 0 }
        ?: if (fillsHeight && mod.fixedToViewport && mod.fixedHeight?.trim()?.lowercase() != "auto") viewportH else WRAP_CONTENT
    return FrameLayout.LayoutParams(w, h, horizontal or vertical).apply {
        if (!mod.fixedCenterY) {
            topMargin = length(mod.fixedTop, viewportH) ?: 0
            bottomMargin = length(mod.fixedBottom, viewportH) ?: 0
        }
        if (!mod.fixedCenterX) {
            marginStart = length(mod.fixedLeft, viewportW) ?: 0
            marginEnd = length(mod.fixedRight, viewportW) ?: 0
        }
    }
}

/**
 * Panel view: single full-width card. A full-viewport island (custom panel card or iframe) fills the viewport
 * and manages its own scrolling, while a native card or container (such as `custom:mod-card` wrapping a stack)
 * is in a scroller, so tall panels scroll instead of clipping, and is as tall as the view where HA's is ([fillsPanel]).
 */
internal fun VitroView.buildPanelView(view: ViewConfig, ctx: VitroCardContext): View {
    val card = view.cards.first()
    // The warning over a card scrolls with it: the card's own height isn't known apart there.
    val alone = view.cards.size == 1
    val height = layoutStyle(card, ctx).takeIf { it.heightImportant && alone }?.let(card::panelStyle)
    val panel = ctx.forPanel(card.type).let { if (height?.setsPanelHeight() == true) VitroCardContext(it.session, it.scope.inFixedSlot()) else it }
    // A flow card draws itself into the view's height, told that it's in one.
    val flow = card.isFlowCard
    val built = buildCard(card, panel, fillViewport = true, layout = if (flow) "panel" else null)
    val island = built.unwrapMarginFrame() is IslandCard
    val wrapped = wrapVisibility(card, built, ctx).let { if (view.cards.size > 1) PanelWarning(ctx, it, scrolls = !island) else it }
    // In a full-viewport frame or panel scroller: the cached-view switch shows and hides the container, the
    // card's conditions the card inside it, so returning to the view can't undo a hidden card.
    val frame: FrameLayout = if (island) {
        IslandPanelFrame(context).apply { addView(wrapped, LayoutParams(MATCH_PARENT, MATCH_PARENT)) }
    } else {
        PanelScrollView(context).apply {
            fill(card.fillsPanel(), exactly = flow && alone, height = height,
                margins = (built as? MarginCardFrame)?.let { it.paddingTop + it.paddingBottom } ?: 0)
            isVerticalScrollBarEnabled = false
            addView(wrapped, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            layerPanelCards(card, built, wrapped, this, panel)
        }
    }
    // A panel subview keeps HA's toolbar, its back arrow, header hidden or not (#1001); the card fills the rest.
    if (!view.subview) return frame
    return LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(subviewBackRow(view, ctx), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(frame, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
}

/**
 * A subview's toolbar, as HA's `hui-root` draws it (frontend 20261125.1): its back arrow, which goes the way HA's does
 * ([subviewBack]), and the view's title. It shows with the kiosk's header hidden too (#1001): the kiosk's CSS keeps
 * HA's subview toolbar for the same reason (engine-gecko's content.js, `HUI_CSS`), so a panel that opens a subview can
 * always leave it. The kiosk hides the action items. Otherwise the row has the same actions as the main toolbar.
 *
 * HA's geometry: `.toolbar` is `--header-height` (56 px) tall with 12 px padding (4 px when narrow, a viewport up to
 * 870 px wide), on `--app-header-background-color` in `--app-header-text-color`, with its `--app-header-border-bottom`
 * (HA's theme: `1px solid var(--divider-color)`) inside those 56 px (`box-sizing: border-box`); the arrow is a 48 px
 * `ha-icon-button` around a 24 px `mdi:arrow-left`; `.main-title` starts `--ha-space-6` (24 px; narrow `--ha-space-2`,
 * 8 px) after it, in the body font at `--ha-font-size-xl` (20 px), weight 400, on one line with an ellipsis.
 *
 * HA's native summary panels ([StrategyPanels]) draw their view as a subview, whose toolbar is the panel's `ha-top-app-bar-fixed`
 * header: the same geometry, but its `.section` keeps its 12 px (`--ha-space-3`) padding when narrow. Its `.scrolled`
 * shadow, once the view scrolls, isn't drawn (#1893).
 */
internal fun VitroView.subviewBackRow(view: ViewConfig, ctx: VitroCardContext): View {
    val theme = headerTheme()
    val panel = drawnDashboard() in StrategyPanels.SINGLE
    val color = theme.headerText(panel)
    val height = ThemeResolver.parseDimensionDp(theme.vars["header-height"], 56f)
    val (borderCssPx, borderColor) = headerBorder(theme.vars["app-header-border-bottom"], theme.vars["divider-color"])
    val border = if (borderCssPx > 0f) (borderCssPx * dp).toInt().coerceAtLeast(1) else 0
    val toolbar = SubviewToolbar(this, panel, border, borderColor, px(height)).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setBackgroundColor(headerBackground(theme))
    }
    toolbar.addView(MdiIconView(context).apply {
        setIcon("mdi:arrow-left", color)
        setPadding(px(12f), px(12f), px(12f), px(12f))
        contentDescription = HaText.ui("ui.common.back").ifEmpty { "Back" }
        isClickable = true
        setOnClickListener { subviewBack(ctx.navigateReplace) }
    }, LinearLayout.LayoutParams(px(48f), px(48f)))
    val size = if (panel) 20f else theme.headerSize(true)
    val title = TextView(context).apply {
        text = view.title
        textSize = size
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(context, 400, size, fontFamily = VitroFonts.familyFor(theme))
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        isSingleLine = true
        ellipsize = TextUtils.TruncateAt.END
        includeFontPadding = false
    }
    toolbar.addView(title, LinearLayout.LayoutParams(0, (title.textSize * 1.6f).roundToInt(), 1f))
    if (!panel) toolbar.addView(HeaderButtons(this, theme), LinearLayout.LayoutParams(WRAP_CONTENT, px(48f)))
    return toolbar
}

/**
 * `--app-header-border-bottom` as a width in CSS px and a color: `<width>px solid <color>`, else none (0). HA's theme
 * sets it to `1px solid var(--divider-color)`, which a theme that doesn't name it gets ([divider]: `--divider-color`).
 */
internal fun headerBorder(raw: String?, divider: String?): Pair<Float, Int> {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: "1px solid var(--divider-color)"
    val m = HEADER_BORDER.find(value) ?: return 0f to 0
    val colorText = m.groupValues[2].trim()
    val color = ThemeResolver.parseColor(if (CssVarCalls.nameAt(colorText) == "divider-color") divider else colorText)
    return if (color == null) 0f to 0 else m.groupValues[1].toFloat() to color
}

private val HEADER_BORDER = Regex("""^(\d+(?:\.\d+)?)px\s+solid\s+(.+)$""")

// Android floors a centered child's top. Gecko snaps a half-pixel top up, so reserve only
// whole pairs of divider pixels for centering. Both toolbar implementations draw the full rule.
internal fun toolbarBottomPadding(border: Int) = border - border % 2

/**
 * HA's `.toolbar`, its bottom border ([border] device px of [borderColor]) drawn inside its height ([headerPx],
 * `--header-height`). A subview's keeps hui-root's `.header` below the top inset (`padding-top: inset-top`) and is
 * taller by it (#2973 review), as the safe area [VitroView.contentHost] holds; a strategy panel's waits for the panels'
 * own (#2957).
 */
internal class SubviewToolbar(
    private val owner: VitroView, private val panel: Boolean, private val border: Int, borderColor: Int, private val headerPx: Int,
) : LinearLayout(owner.context) {
    private val paint = android.graphics.Paint().apply { color = borderColor }

    /** The top inset this was last measured with. */
    private var insetTop = 0

    init {
        minimumHeight = headerPx
        setWillNotDraw(border <= 0)
        // A strategy panel has fixed insets, even when rebuilt behind another page before layout.
        if (panel) setPaddingRelative(owner.px(12f), 0, owner.px(12f), toolbarBottomPadding(border))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val narrow = (MeasureSpec.getSize(widthMeasureSpec) + owner.sidebar.inset) / owner.dp <= 870f
        if (!panel) {
            val side = owner.px(if (narrow) 4f else 12f)
            insetTop = owner.contentHost.safe.top
            setPaddingRelative(side, insetTop, side, toolbarBottomPadding(border))
            // setMinimumHeight asks for a layout every time: only on a change.
            if (minimumHeight != headerPx + insetTop) minimumHeight = headerPx + insetTop
        }
        (getChildAt(1).layoutParams as LayoutParams).apply {
            marginStart = owner.px(if (narrow) 8f else 24f)
            resolveLayoutDirection(this@SubviewToolbar.layoutDirection)
        }
        (getChildAt(2) as? HeaderButtons)?.bind(narrow)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // A safe area that changes while this is shown: measured again (one built later reads it when it's measured).
    override fun onApplyWindowInsets(insets: android.view.WindowInsets): android.view.WindowInsets {
        if (!panel && SafeArea.of(insets, this).top != insetTop) requestLayout()
        return super.onApplyWindowInsets(insets)
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        if (border > 0) canvas.drawRect(0f, (height - border).toFloat(), width.toFloat(), height.toFloat(), paint)
    }
}

/**
 * A subview's tree: its toolbar ([subviewBackRow]) over the view's scroller. HA's header is `position: fixed`, so the
 * toolbar stays while the cards scroll under it; [VitroView.currentScroll] finds [scroll] inside, and the bottom inset
 * goes to it (#2957).
 */
internal class SubviewFrame(context: android.content.Context, toolbar: View, val scroll: InsetScrollView) : LinearLayout(context), BottomInsetTarget {
    init {
        orientation = VERTICAL
        addView(toolbar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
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
): HaGridLayout {
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val narrow = widthDp <= 600
    val colGap = if (narrow) dim("ha-view-sections-narrow-column-gap", 8f) else dim("ha-view-sections-column-gap", 32f)
    val rowGap = dim("ha-view-sections-row-gap", 24f)
    val maxColumns = sectionsMaxColumns(view, ctx, widthDp)
    // HA: `max(min(columns that fit, sections' span + the sidebar's), 1)`, the span of the sections that show.
    fun totalFor(shownSpan: Long) = minOf(maxColumns.toLong(), shownSpan + if (sidebarShown()) 1L else 0L).coerceAtLeast(1L).toInt()
    fun columnsFor(shownSpan: Long) = totalFor(shownSpan).let { if (sidebarShown()) (it - 1).coerceAtLeast(1) else it }
    var cols = columnsFor(view.sections.sumOf { it.columnSpan.toLong() })
    val grid = HaGridLayout(context, cols, px(colGap), px(rowGap), stretch = false).apply { dense = view.denseSections }
    // Which cards wait for a chunk: only in a view build, which collects them ([BuildScheduler.pendingSteps]).
    val slices = if (scheduler.pendingSteps != null && scheduler.sliceSections) sectionSlices(view, ctx, { columnsFor(it.toLong()) }, rowGap) else null
    // The cards left for later, each with its band's planned top ([SectionSlices.queueAt]).
    val steps = ArrayList<Pair<Int, CardStep>>()
    val sectionViews = ArrayList<HaGridLayout>()
    // Clarity follows CardRouter.viewRoots order, even when chunks from adjacent sections interleave.
    var cardOffset = 0
    for ((i, sec) in view.sections.withIndex()) {
        val span = sec.columnSpan.coerceIn(1, cols)
        val inner = buildSection(sec, ctx, span, cardOffset, slices?.get(i), steps)
        cardOffset += sec.cards.size
        var recheck: ((Boolean) -> Unit)? = null
        wrapConditions(
            sec.visibility, inner, ctx,
            contentShown = { !sectionContentHidden(sec, inner) },
            onRecheck = { recheck = it },
        )
        // A card of the section shown or hidden: the section drops out of the grid or comes back.
        inner.onChildVisibilityChanged = { snap -> recheck?.invoke(snap) }
        sectionViews += inner
        grid.addView(inner, HaGridLayout.LayoutParams(span))
    }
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
    applyColumns()
    grid.onChildVisibilityChanged = { applyColumns() }
    // A section the plan placed that hid itself as it built: the cards below it come up, and those on the first screen now.
    if (slices != null) settleHiddenSections(view, ctx, { columnsFor(it.toLong()) }, rowGap, sectionViews, slices, steps)
    // Down the view, not section by section: a section beside a long one gets its cards as their rows come, not after
    // the long one's last. Each section's own cards stay in config order (their tops only grow), and a band's cards
    // stay together, so a chunk still never splits a row ([CardStep.joinsNext]).
    // The sidebar's chunks ([extraSteps]) go in by their planned tops too: its column sits beside the sections.
    scheduler.pendingSteps?.addAll((steps + extraSteps).sortedBy { it.first }.map { it.second })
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
): HaGridLayout {
    // What hides the section from outside it (the sidebar's own `visibility`) hides it as its own conditions do.
    val sectionVisibility = outerVisibility + section.visibility
    val vars = ctx.theme.vars
    fun dim(name: String, def: Float) = ThemeResolver.parseDimensionDp(vars[name], def)
    val rowGap = dim("ha-section-grid-row-gap", 8f)
    val colGap = dim("ha-section-grid-column-gap", 8f)
    val rowHeight = dim("ha-section-grid-row-height", 56f)
    val columns = 12 * span
    // Its cards are drawn only near the viewport ([ViewportCull]).
    val grid = HaGridLayout(context, columns, px(colGap), px(rowGap), stretch = true).apply { cullsChildren = true }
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
            textSize = 15f
            setTextColor(ctx.theme.primaryTextColor)
            cssTypeface = VitroFonts.typeface(context, Inter.MEDIUM, 15f)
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
        clarity?.cardBuilt(viewIndex, cardOffset + k, card, cardView)
        slotIndices[cardView] = k
        cacheCardAsLayer(cardView, card, ctx)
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
                    val next = HaGridSize.of(card, stateForBuild(card), options)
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
        if (collapsible && !inIsland && built !is ErrorCardView) followMushroomRows(card, cardView, lp.span, size.columns == null, size.rows) { r -> r * (rowHeight + rowGap) - rowGap }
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
        if (!later || forcedRow || (!oneShows && mayHideItself(card) && shownNow(card, ctx))) {
            val v = slotCard(k, earlyCameras = slices == null || slices.earlyCamera[k])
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
        steps!! += slices!!.queueAt[k] to CardStep(card, { slotCard(k, earlyCameras = slices.earlyCamera[k]) }, { v ->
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
 * sizes it again on every state. [rows] is the slot's rows as built; [cssHeight] gives the CSS px a number of rows spans.
 */
internal fun VitroView.followMushroomRows(card: CardConfig, slot: View, span: Int, full: Boolean, rows: Int?, cssHeight: (Int) -> Float) {
    val eid = card.entity ?: return
    var current = rows
    fun update() {
        val next = HaGridSize.of(card, store[eid]).rows
        if (next == current) return
        current = next
        slot.layoutParams = HaGridLayout.LayoutParams.slot(span, next?.let(cssHeight), dp, next ?: 1, full)
    }
    // The card's own state read, off its own guard: one it can't take shows the card's error card ([runGuarded]).
    fun subscribe() = store.subscribe(eid) { _ -> post { slot.runGuarded("update") { update() } } }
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
 * `--masonry-view-card-margin` (4px 4px 8px), at every width. A theme's
 * `--masonry-view-padding` (Vitro's own) replaces the view's padding.
 */
internal fun VitroView.buildMasonryLayout(cards: List<CardConfig>, ctx: VitroCardContext, widthDp: Int): View {
    // A pinned card (card-mod `position: fixed`) goes to the overlay first: it takes no column and no weight.
    val placed = cards.withIndex().filter { (_, card) -> !pinIfFixed(card, ctx) }
    val docked = sidebar.docked
    val states = CardStates(store, ::stateForBuild)
    val (placement, count) = HaMasonry.place(placed.map { it.value }, widthDp, states, docked) { shownNow(it, ctx) }
    // A view over the screensaver has a width of its own ([widthDp]).
    val ofPage = scheduler.buildingIndex >= 0
    val row = MasonryColumnsLayout(context) { px(if ((if (ofPage) viewport.widthDp else widthDp) < 600) 600f else 500f) }.apply { applyViewPadding(this, ctx) }
    val columns = (0 until count).map { cardColumn(ctx) }
    columns.forEach { row.addView(it, LinearLayout.LayoutParams(0, WRAP_CONTENT)) }
    val viewIndex = scheduler.buildingIndex
    // hui-masonry-view._updateColumns counts viewport media queries, then
    // subtracts one column for an open dock. A cached view checks on return.
    rebuildWhenOther(row, viewIndex) {
        min(HaMasonry.available(viewport.widthDp, sidebar.docked), placed.size)
    }
    fun make(configIndex: Int, card: CardConfig, earlyCameras: Boolean): View {
        val v = wrapVisibility(card, buildCard(card, ctx, fillViewport = false), ctx)
        clarity?.cardBuilt(viewIndex, configIndex, card, v)
        cacheCardAsLayer(v, card, ctx)
        if (earlyCameras) startCamerasEarly(v)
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
    val viewportDp = viewport.heightPx / dp
    val firstScreenDp = viewportDp * FIRST_SCREEN_SHARE
    val tops = DoubleArray(count) { 4.0 }
    placed.forEachIndexed { k, (configIndex, card) ->
        val column = columns[placement[k]]
        val top = tops[placement[k]]
        if (shownNow(card, ctx)) tops[placement[k]] += HaCardSize.of(card, { shownNow(it, ctx) }, states) * 50.0 + margin[0] + margin[2]
        // A live camera below the first screen is made and attached in its place, without opening a stream early;
        // after first layout it prefetches a snapshot and defers streaming until scrolled into the wake band.
        if (deferred == null || top < firstScreenDp || playsLiveVideo(card)) {
            column.addView(make(configIndex, card, earlyCameras = top < viewportDp), cardMarginParams(ctx))
        } else {
            val slot = View(context).apply { visibility = GONE }
            column.addView(slot, cardMarginParams(ctx))
            deferred += CardStep(card, { make(configIndex, card, earlyCameras = false) }, { v ->
                val at = column.indexOfChild(slot)
                column.removeViewAt(at)
                column.addView(v, at, cardMarginParams(ctx))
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
    val states = CardStates(store, ::stateForBuild)
    val margin = cardMargin(ctx)
    val viewportDp = (viewport.heightPx / dp).toDouble()
    var mainTop = 4.0
    var sideTop = 4.0
    for ((cardIndex, card) in cards.withIndex()) {
        if (pinIfFixed(card, ctx)) continue
        val inSidebar = card.raw.optJSONObject("view_layout")?.optString("position") == "sidebar"
        val column = if (inSidebar) side else main
        val top = if (inSidebar && split) sideTop else mainTop
        if (shownNow(card, ctx)) {
            val step = HaCardSize.of(card, { shownNow(it, ctx) }, states) * 50.0 + margin[0] + margin[2]
            if (inSidebar && split) sideTop += step else mainTop += step
        }
        val v = wrapVisibility(card, buildCard(card, ctx, fillViewport = false), ctx)
        clarity?.cardBuilt(scheduler.buildingIndex, cardIndex, card, v)
        cacheCardAsLayer(v, card, ctx)
        if (top < viewportDp) startCamerasEarly(v)
        column.addView(v, cardMarginParams(ctx))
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
    dev.glassworks.engine.vitro.theme.CssLength.parseBox(
        ctx.theme.vars["masonry-view-card-margin"],
        allowNegative = true,
        allowPercent = false,
    )?.toDp(emFontDp = dev.glassworks.engine.vitro.theme.CssLength.HA_ROOT_FONT_PX * ctx.theme.fontScale)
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
