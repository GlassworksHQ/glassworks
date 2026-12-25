/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.LAYER_TYPE_HARDWARE
import android.view.View.LAYER_TYPE_NONE
import android.view.View.OnAttachStateChangeListener
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardCorners
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardBuilder
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.EntitiesScroll
import dev.glassworks.engine.vitro.cards.HaMotion
import dev.glassworks.engine.vitro.cards.cssBlockText
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.cards.MdCascade
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.headerText
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.clarity.BuildSplit
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayerBudget
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayers
import dev.glassworks.engine.vitro.ui.LayerPool.Companion.cardLayerWanted
import dev.glassworks.engine.vitro.ui.LayerPool.Companion.isBigCard
import dev.glassworks.engine.vitro.ui.LayerPool.Companion.spillsPastCard
import dev.glassworks.engine.vitro.ui.LayerPool.LayerCheck
import dev.glassworks.engine.vitro.ui.VitroView.Companion.DEFAULT_FADE_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.PERIODIC_CHECK_MS
import dev.glassworks.engine.vitro.ui.VitroView.Companion.playsLiveVideo
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.VitroFailures

/**
 * A card on its own hardware layer: a live value redraws only the card it changed into its layer, and every frame
 * composites the layers instead of replaying every card's text and shapes. With [CardLayers.ALL] every card gets
 * one (about 11 MB more PSS than no layers on a 2 GB panel, the S1); with [CardLayers.BIG] only a big card (at least
 * [LayerPool.BIG_CARD_SHARE] of the dashboard's area), which holds most of what a frame draws, decided once the card has a
 * size and again when it changes. Never for a card that casts a shadow ([cardLayerWanted]), which the layer's
 * bounds would clip, nor for one that plays a live camera ([playsLiveVideo]): each video frame would draw its whole
 * layer again, nor for one that never stands still ([VitroView.keepsMoving]). Sections, masonry and sidebar views alike;
 * a panel view's cards by [layerPanelCards].
 *
 * Never for a card that holds an island ([IslandCard]: a custom card's page, an iframe) either: the island is a
 * browser's SurfaceView, whose picture shows through the hole its window leaves for it, and a layer draws that
 * hole as its own pixels. The island then stays blank while its page draws and sizes the card. The 160 px an island
 * holds before its page reports a size is already big on the S1, so every masonry island was blank there.
 *
 * And only while the view's layers fit its budget ([CardLayerBudget], [LayerPool.budgetBytes]), first laid out first:
 * the layers stay in HWUI's GPU cache, and once they fill it, Skia purges the masks and atlases every card draws
 * with and makes them again each frame. On the S1, heavy's masonry columns made 39 entities cards big (36 MB of
 * layers): the path-mask cache went and issuing a scrolling frame's draw commands took 18 ms instead of 6.7.
 */
internal fun VitroView.cacheCardAsLayer(cardView: View, card: CardConfig, ctx: VitroCardContext, rank: Int = 0, scrolls: () -> Boolean = { true }) {
    if (!cardLayerWanted(ctx.theme.cardElevationDp, cardView.elevation) || playsLiveVideo(card) ||
        VitroView.keepsMoving(card, context) || spillsPastCard(cardView)) return
    val budget = layerPool.buildingLayers ?: CardLayerBudget(layerPool.budgetBytes())
    val want = { v: View, w: Int, h: Int ->
        when {
            !scrolls() || islandsIn(v).isNotEmpty() -> LAYER_TYPE_NONE
            // Content that spills past the card, found as it laid out ([CardSurface.spillContent]).
            spillsPastCard(v) -> LAYER_TYPE_NONE
            (layerPool.cardLayers == CardLayers.ALL || isBigCard(w, h, width, height)) && budget.claim(v, w, h, rank) -> LAYER_TYPE_HARDWARE
            else -> LAYER_TYPE_NONE
        }.also { if (it == LAYER_TYPE_NONE) budget.release(v) }
    }
    // The card's own listener keeps the check alive ([LayerPool.layerChecks] holds it weakly, see there).
    val check = LayerCheck(budget, want)
    layerPool.layerChecks[cardView] = java.lang.ref.WeakReference(check)
    if (layerPool.cardLayers == CardLayers.ALL) cardView.setLayerType(want(cardView, 0, 0), null)
    // Again when the card's size changes: a big card by its new size, and an island a card made later (an
    // auto-entities child, a conditional's) takes the card off its layer. A card whose size can't change (a fixed
    // grid_options.rows) never hears of that island here: the island lifts the layer itself ([LayerPool.liftLayersAbove]).
    cardView.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
        if (r - l == or - ol && b - t == ob - ot) return@addOnLayoutChangeListener
        val want = check.want(v, r - l, b - t)
        if (v.layerType != want) v.setLayerType(want, null)
    }
}

/**
 * A card surface inside one of the view's cards ([surface]) found its content spilling past it as it laid out, or
 * fitting again ([CardSurface.spillContent], [CardSurface.unspillContent]): the card it's part of takes its layer
 * again by its rule, off it (and its share of the budget given back) while it spills, on it again once it fits.
 */
internal fun VitroView.cardSpillChanged(surface: View) {
    var v: View? = surface
    while (v != null && v !== this) {
        if (layerPool.again(v)) return
        v = v.parent as? View
    }
}

/** Something in the card [inside] is part of moves with a finger ([moves]), or stopped: see [LayerPool.moves]. */
internal fun cardMoves(inside: View, moves: Boolean) {
    val view = generateSequence(inside.parent) { it.parent }.firstOrNull { it is VitroView } as VitroView? ?: return
    var v: View? = inside
    while (v != null && v !== view) {
        if (view.layerPool.moves(v, moves)) return
        v = v.parent as? View
    }
}

/** HA stretches these panel hosts around an empty state. A mod-card keeps its own content height. */
internal fun CardConfig.hasPanelEmptyState(): Boolean = when (type) {
    "empty-state" -> true
    "conditional", "grid", "horizontal-stack", "vertical-stack" -> childCards.any { it.hasPanelEmptyState() }
    else -> false
}

/** [layout] is HA's `layout` for this card ([VitroCardContext.cardLayout]): `"grid"` straight in a section. */
/** [islandGrid]: the card's slot when it's a grid section's own card and an island draws it ([IslandGrid]). */
internal fun VitroView.buildCard(
    card: CardConfig,
    parentCtx: VitroCardContext,
    fillViewport: Boolean,
    layout: String? = null,
    islandGrid: dev.glassworks.engine.vitro.cards.IslandGrid? = null,
    ignoreStackCardMod: Boolean = false,
): View {
    // A closed pop-up: no place in the layout, whatever its conditions say ([wrapVisibility]).
    if (card.drawsNothing) return View(context).apply { visibility = GONE }
    // While Clarity opens a view, each card type's own build time ([BuildSplit]).
    val split = buildSplit
    split?.cardStart()
    try {
        val conditions = card.visibility + card.conditionalConditions()
        if (conditions.isEmpty()) return makeCard(card, parentCtx, fillViewport, layout, islandGrid, ignoreStackCardMod).also {
            it.setTag(R.id.vitro_card_config, card)
            scheduler.made?.add(it)
        }
        // Hidden, it loads nothing, nor does a card in it: [wrapConditions] opens and closes its gate.
        val gate = CardGate(parentCtx.scope.gate, shown = parentCtx.holds(conditions))
        val ctx = VitroCardContext(parentCtx.session, parentCtx.scope.withGate(gate))
        return makeCard(card, ctx, fillViewport, layout, islandGrid, ignoreStackCardMod).also {
            it.setTag(R.id.vitro_card_config, card)
            it.setTag(R.id.vitro_card_gate, gate)
            scheduler.made?.add(it)
        }
    } finally {
        split?.cardEnd(card.type)
    }
}

/**
 * hui-panel-view sets these properties on its one hui-card. Only that card gets layout="panel":
 * a direct hui-stack-card (including a grid) restores the theme on #root. A stack inside mod-card
 * has no panel layout, so its children still inherit the panel's shape (#3232). A conditional
 * does not forward layout. An entity-filter does, but its inner card receives `entities`, which
 * stacks and grids do not accept, so HA's frontend still handles an entity-filter wrapping one.
 */
internal fun VitroCardContext.forPanel(rootType: String): VitroCardContext {
    if (rootType == "horizontal-stack" || rootType == "vertical-stack" || rootType == "grid") return VitroCardContext(session, scope.copy(cardLayout = PANEL_LAYOUT))
    val shape = mapOf(CardShape.WIDTH to "0", CardShape.RADIUS to theme.panelRadius(), CardShape.SHADOW to "none")
    return VitroCardContext(session, scope.copy(theme = theme.withCardShape(shape), cardVars = shape + cardVars))
}

/** HA's `layout` of a panel view's one card, here only round a stack ([forPanel]), whose own cards get none. */
private const val PANEL_LAYOUT = "panel"

/** The views in which HA's stacks have a definite height ([HaStack]). */
private val DEFINITE_STACKS = setOf("sections", "panel")

// ThemeResolver already substituted var() into vars. Fold a fixed calc() once for the native
// surface and the island alike: parseDimensionDp alone would take just the first term.
private fun ResolvedTheme.panelRadius(): String {
    val radius = vars["ha-border-radius-square"] ?: return "0"
    if (!radius.startsWith("calc(", ignoreCase = true) || !radius.endsWith(')')) return radius
    // Keep percentages and unfamiliar units for the browser. Both em and rem refer to
    // HA's 14px root here (WebIslandPage), whereas Markdown uses 16px for rem.
    if (!FIXED_PANEL_TERMS.matches(radius.substring(5, radius.lastIndex))) return radius
    val length = radius.replace("rem", "em", ignoreCase = true)
    val px = MdCascade.length(length, 14f, 0f)?.takeIf { it.isFinite() } ?: return radius
    return "${px.coerceAtLeast(0f)}px"
}

private val FIXED_PANEL_TERMS = Regex("""(?:[0-9.()\s+*/-]|px|em|rem|pt)++""", RegexOption.IGNORE_CASE)

/** Keep the shape the cards around it give a card that picks a theme of its own, but for what that theme sets. */
private fun CardScope.withCardTheme(override: ResolvedTheme): CardScope {
    if (theme.cardShape.isEmpty() && cardVars.keys.none { it in CardShape.NAMES }) return withTheme(override)
    fun stays(name: String) = name !in CardShape.NAMES || name !in override.themeDeclared
    return forChild(cardVars.filterKeys(::stays), cardLayout).withTheme(override.withCardShape(theme.cardShape.filterKeys(::stays)))
}

private fun VitroView.effectiveTheme(card: CardConfig, ctx: VitroCardContext) =
    if (card.theme != null && card.theme != ctx.theme.name) {
        ThemeResolver.resolve(themeCatalog, darkMode, card.theme).let { t -> ctx.scope.beside?.clear?.let(t::withoutCardSurface) ?: t }
    } else ctx.theme

internal fun VitroCardContext.styleVars(vars: Map<String, String> = theme.vars) =
    if (cardVars.isEmpty()) vars else vars + cardVars

internal fun VitroView.layoutStyle(card: CardConfig, ctx: VitroCardContext): CardModStyle =
    if (cardModStyles(card)) effectiveTheme(card, ctx).let { ThemeResolver.cardStyleForLayout(card.raw, ctx.styleVars(it.vars), it) } else CardModStyle()

@Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
internal fun VitroView.makeCard(
    card: CardConfig,
    parentCtx: VitroCardContext,
    fillViewport: Boolean,
    layout: String?,
    islandGrid: dev.glassworks.engine.vitro.cards.IslandGrid?,
    ignoreStackCardMod: Boolean = false,
): View {
    // A card with its own `theme:` is built in its parent's scope under that theme: the same session and view build,
    // whatever view is on screen when it's built (a child an auto-entities refresh builds while another view shows).
    val overrideTheme = effectiveTheme(card, parentCtx)
    val themedCtx = if (overrideTheme !== parentCtx.theme) {
        // The card's theme sets the body font for the text inside it only if it sets one; a theme of colors only keeps
        // the font in force outside the card.
        val family = VitroFonts.declaredFamily(overrideTheme) ?: VitroFonts.familyOf(parentCtx.context)
        VitroCardContext(parentCtx.session, parentCtx.scope.withCardTheme(overrideTheme).withFontFamily(family))
    } else {
        parentCtx
    }
    // Custom properties set on a card (`ha-card { --vertical-stack-card-gap: 8px }`) inherit into the cards
    // inside it, as they do through the browser's shadow roots; `var()` in them sees the inherited ones.
    val outerVars = themedCtx.cardVars
    // With nothing inherited, the theme's own map: the same scope, and the parse is shared with the card's surface.
    val stackMod = cardModAround(card, themedCtx.theme, themedCtx.styleVars(), ignoreStackCardMod)
    // `font-family` on the card: every text inside it, the cards it stacks included, inherits it (as from ha-card).
    val fontCtx = stackMod.fontFamily?.let(themedCtx::withFontFamily) ?: themedCtx
    // A stack that is a panel view's one card gives its cards the view's shape back, whatever it sets itself.
    val set = if (parentCtx.cardLayout == PANEL_LAYOUT && stackMod.customProperties.isNotEmpty()) stackMod.customProperties - CardShape.RESTORED else stackMod.customProperties
    // Corners a template still has to say aren't set yet ([takeCorners]), and the card's own answers need a scope of its own.
    val waits = CardCorners.waits(ThemeResolver.cardModStyleString(card.raw.optJSONObject("card_mod")))
    val own = if (CardCorners.NAMES.none { it in set }) set else {
        set - (CardCorners.NAMES - CardShape.settled(set, CardCorners.NAMES) { ThemeResolver.cardStyle(card.raw, themedCtx.styleVars()) }.keys)
    }
    val scope = if (own.isEmpty()) outerVars else outerVars + own
    // The card's own scope: the custom properties in force for it and its `layout`, fixed for as long as the card
    // lives (a getter that reads them after the build sees what the build did). Shared when nothing changes.
    val ctx = if (!waits && fontCtx.scope.cardVars === scope && fontCtx.scope.cardLayout == layout) {
        fontCtx
    } else {
        val child = fontCtx.scope.forChild(scope, layout).let { if (layout == "grid" && EntitiesScroll.fixedRows(card)) it.inFixedSlot() else it }
        val theme = child.theme.withCardShape(CardShape.settled(own) { ThemeResolver.cardStyle(card.raw, themedCtx.styleVars()) })
        VitroCardContext(fontCtx.session, if (theme === child.theme) child else child.withTheme(theme)).also {
            it.scope.corners.templated = waits
            it.scope.corners.inherit(fontCtx.scope, scope)
        }
    }
    // Children built later (a refresh, a filter that changes) are built in this card's scope.
    val childBuilder: CardBuilder = { child ->
        wrapVisibility(child, buildCard(child, ctx, false, ignoreStackCardMod = card.type == "custom:mod-card"), ctx)
    }
    // The cards built inside this one's build (its children, at any depth through them): a build that fails lets them
    // go, and what they listen to from their build goes with them (#1829 review: an overflow passing up the levels).
    val outer = buildFrames.get()
    val inside = ArrayList<View>()
    buildFrames.set(inside)
    val built = try {
        buildCardWithVars(card, ctx, fillViewport, childBuilder, stackMod, islandGrid)
    } catch (e: Throwable) {
        VitroFailures.containOrThrow(e)
        inside.forEach { runCatching { releaseBuildListeners(it) } }
        // One card that can't be built is HA's error card in its slot: the rest of the view builds as before.
        VitroFailures.report("build", card.type, e)
        errorCard(card, parentCtx)
    } finally {
        buildFrames.set(outer)
    }
    outer?.add(built)
    return built
}

/** The cards each [makeCard] under way on this thread has built inside it, innermost last. */
private val buildFrames = ThreadLocal<ArrayList<View>?>()

/**
 * HA's stack host (`hui-stack-card`, the vertical and horizontal stacks' and the grid's): its `h1.card-header`
 * title when the config has one, over its `#root` (`flex: 1`, so a stretched stack's cards take the rest of its
 * height). [pad] applies the card's card-mod padding to the outermost view. Over a vertical stack ([ExactStackColumn]),
 * the title's column keeps their exact heights too (#2475).
 */
internal fun VitroView.stackHost(card: CardConfig, ctx: VitroCardContext, pad: (View) -> Unit, root: View): View {
    val title = card.title?.takeIf { it.isNotEmpty() } ?: return root.also(pad)
    return TitledColumn(context).apply {
        // CSS `overflow: visible`, as [ExactStackColumn] and the grid.
        clipChildren = false
        clipToPadding = false
        pad(this)
        val header = stackTitle(ctx, title)
        // Its 24 and 16 px paddings, and its line box: 1.2 times its font size, as [stackTitle] sets it.
        addView(ExactTextBlock(context, header, 24f, 16f, 1.2f * header.textSize), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        addView(root, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }
}

/**
 * The stacks' `h1.card-header`: `--ha-card-header-font-size` (24 px) in the normal weight, `line-height:
 * var(--ha-line-height-condensed)` (1.2), `letter-spacing: -0.012em`, `padding: 24px 16px 16px`, in
 * `--ha-card-header-color` (the primary text color), aligned by `--ha-stack-title-text-align` (start), in `--ha-card-header-font-family`. It wraps between
 * words, and a word wider than the stack runs on past it ([dev.glassworks.engine.vitro.cards.CssBlockText]).
 */
internal fun VitroView.stackTitle(ctx: VitroCardContext, title: String): TextView {
    val vars = ctx.theme.vars + ctx.cardVars
    fun v(name: String) = vars[name]?.let { ThemeResolver.resolveValue(it, vars, 0).trim() }?.takeIf { it.isNotEmpty() }
    val size = v("ha-card-header-font-size")?.let { ThemeResolver.parseDimensionDp(it, 24f) } ?: 24f
    val color = v("ha-card-header-color")?.let(ThemeResolver::parseColor) ?: ctx.theme.primaryTextColor
    return cssBlockText(ctx.headerText(), size, color).apply {
        text = title
        setCssLetterSpacing(-0.012f)
        // By gravity: a `textAlignment` does nothing in an app without `supportsRtl`, as none of ours has it. Start and end are
        // the paragraph's, which has the page's direction; `left` and `right` are the screen's.
        val rtl = pageRtl(this)
        gravity = when (v("ha-stack-title-text-align")?.lowercase()) {
            "center" -> Gravity.CENTER_HORIZONTAL
            "end" -> Gravity.END
            "right" -> if (rtl) Gravity.START else Gravity.END
            "left" -> if (rtl) Gravity.END else Gravity.START
            else -> Gravity.START
        }
        lineBox(ctx, this, size, 1.2f, gecko = true)
        setPadding(ctx.px(16f), ctx.px(24f), ctx.px(16f), ctx.px(16f))
    }
}

/**
 * CSS `gap` between a stack's shown cards: LinearLayout's middle dividers skip GONE children, so a hidden card
 * leaves no gap behind, as a `[hidden]` flex item leaves none in HA.
 */
private fun LinearLayout.gapBetweenShown(gap: Int, vertical: Boolean) {
    if (gap <= 0) return
    dividerDrawable = android.graphics.drawable.GradientDrawable().apply {
        setColor(android.graphics.Color.TRANSPARENT)
        if (vertical) setSize(0, gap) else setSize(gap, 0)
    }
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
}

/** HA's error card for [card], or an empty view if even that can't be made (a theme it can't read). */
internal fun VitroView.errorCard(card: CardConfig, ctx: VitroCardContext): View =
    try {
        ErrorCardView(ctx, card)
    } catch (e: Exception) {
        VitroFailures.report("build", ErrorCardView.TYPE, e)
        View(context)
    }

/** A gap from HA's stack and grid variables (`--grid-card-gap`, `--vertical-stack-card-gap`, ...), 8 px by default. */
internal fun VitroView.cardGap(ctx: VitroCardContext, vararg names: String): Int {
    for (n in names) {
        val v = ctx.cardVars[n] ?: ctx.theme.vars[n] ?: continue
        return px(ThemeResolver.parseDimensionDp(ThemeResolver.resolveValue(v, ctx.theme.vars, 0), 8f))
    }
    return px(8f)
}

internal fun VitroView.buildCardWithVars(
    card: CardConfig,
    ctx: VitroCardContext,
    fillViewport: Boolean,
    childBuilder: CardBuilder,
    stackMod: CardModStyle,
    islandGrid: dev.glassworks.engine.vitro.cards.IslandGrid?,
): View {
    val verticalGap = cardGap(ctx, "vertical-stack-card-gap", "stack-card-gap")
    val horizontalGap = cardGap(ctx, "horizontal-stack-card-gap", "stack-card-gap")
    val gridGap = cardGap(ctx, "grid-card-gap")
    fun applyStackPadding(v: View) = applyStackBox(v, stackMod, ctx)
    val spec = CardSpecs[card.type]
    // Anything outside Vitro's supported set goes to an island on purpose (CardCompat), decided once per card.
    val built: View = testCards?.invoke(card, ctx) ?: if (card.inIsland(IslandScripts.of(ctx.resources))) {
        WebIslandCardView(ctx, card, fillViewport = fillViewport, grid = islandGrid, adopted = adoptIsland(WebIslandCardView.keyOf(card, fillViewport, ctx.viewType, islandGrid)))
    } else if (HaConfigErrors.of(card) != null) {
        // The card's setConfig throws for this config: HA draws hui-error-card in its place.
        HaErrorCardView(ctx, HaConfigErrors.of(card)!!)
    } else if (spec?.emptyWithoutEntity == true && card.entity == null) {
        // Mushroom's entity cards render `nothing` without an `entity` (each card's render): an empty slot, which
        // still holds its grid cell (the card's getGridOptions). Its own class, not a bare View: a bare View in a
        // grid is where a pinned or deferred card was taken out.
        EmptyCardView(context)
    } else {
        // VitroView's side of a card's build: HA's stacks, grid and conditional card, whose code stays here (it
        // owns their gaps and padding), and the island.
        val host = object : CardHost {
            override fun stateForBuild(card: CardConfig): EntityState? = this@buildCardWithVars.stateForBuild(card)
            override fun adoptIsland(key: String): WebIslandCardView.Island? = this@buildCardWithVars.adoptIsland(key)
            // Arbitrary unrecognized custom cards (Tier 3) -> stripped Micro-Web Island
            override fun island(b: CardBuild): View = WebIslandCardView(ctx, card, fillViewport = fillViewport, grid = islandGrid, adopted = adoptIsland(WebIslandCardView.keyOf(card, fillViewport, ctx.viewType, islandGrid)))
            override fun verticalStack(b: CardBuild): View = stackHost(card, ctx, ::applyStackPadding, ExactStackColumn(context).apply {
                heightIsDefinite = ctx.viewType in DEFINITE_STACKS
                gapBetweenShown(verticalGap, vertical = true)
                card.childCards.forEach { child ->
                    addView(wrapVisibility(child, buildCard(child, ctx, false), ctx), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            })
            override fun horizontalStack(b: CardBuild): View = stackHost(card, ctx, ::applyStackPadding, HorizontalStackRow(context, horizontalGap).apply {
                heightIsDefinite = ctx.viewType in DEFINITE_STACKS
                gapBetweenShown(horizontalGap, vertical = false)
                val stretch = card.childCards.size >= 2 || ctx.viewType == "panel"
                val childH = if (stretch) MATCH_PARENT else WRAP_CONTENT
                card.childCards.forEach { child ->
                    addView(wrapVisibility(child, buildCard(child, ctx, false), ctx), LinearLayout.LayoutParams(0, childH, 1f))
                }
            })
            // HA's `square` is on unless the config turns it off (`square !== false`).
            override fun grid(b: CardBuild): View = stackHost(card, ctx, ::applyStackPadding, GridCardLayout(context, card.gridColumns(), gridGap, square = card.raw.opt("square") != false).apply {
                card.childCards.forEach { child ->
                    addView(wrapVisibility(child, buildCard(child, ctx, false), ctx), android.view.ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            })
            override fun conditional(b: CardBuild): View {
                val child = card.childCards.firstOrNull()
                // hui-conditional-card creates a plain hui-card without forwarding `layout`, so a card inside a
                // section's conditional does not receive `layout = "grid"`.
                if (child == null) return View(context)
                val view = buildCard(child, ctx, fillViewport)
                (view.unwrapMarginFrame() as? LogbookCardView)?.withoutLayout()
                if (child.visibility.isEmpty() && child.conditionalConditions().isEmpty()) return view
                // Its inner hui-card hides by the inner card's own conditions while the conditional stays, empty (#3785).
                return ExactStackColumn(context).apply { addView(wrapVisibility(child, view, ctx), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)) }
            }
        }
        val b = CardBuild(ctx, card, context, fillViewport, islandGrid, childBuilder, host)
        // Built-in HA cards (Tier 1) and popular HACS cards (Tier 2) by their specs; any other type, or one Vitro
        // only sizes, in an island.
        spec?.build?.invoke(b) ?: b.island()
    }
    (built as? CardSurface)?.let { surface ->
        // A conditional's child keeps its own type.
        if (surface.cardType == null) surface.cardType = card.type
        // Its first render threw (and was contained): HA's error card, sized as one, rather than the half-made card.
        if (surface.failure != null && surface !is ErrorCardView) return errorCard(card, ctx)
    }
    // An island that styles its card itself (card-mod loaded in it, or the card's plain style applied there):
    // styling the native frame too would apply it twice (a 0.5 opacity would show as 0.25). Only for the island
    // drawing this card: a `conditional` returns its child's island, which never receives the conditional's own
    // card_mod. The frame under the island still takes the card_mod's surface (fill, border, radius, shadow), as
    // the island's ha-card does: with the theme's fill and border left on it, `background: none; border: none`
    // showed a card HA doesn't draw (#1042).
    val islandStyles = built is WebIslandCardView && built.config === card && WebIslandCardView.stylesOwnCardMod(ctx, card)
    // A conditional may return its card itself, which has its own.
    (built as? CardSurface)?.takeIf { it !is HidesItself && cardModStyles(card) }?.applyCardMod(card, surfaceOnly = islandStyles)
    // swipe-card has no card of its own (no background to restyle): its `:host` opacity still applies to the pager.
    // Its guard ([contain]) is what a visibility change fades, so the pager keeps this opacity throughout.
    if (built is SwipeCardView) stackMod.opacity?.let { built.alpha = it.coerceIn(0f, 1f) }
    val contained = contain(card, built, ctx)
    // `margin` on the card insets it inside its slot, as an outer margin does in the browser.
    // Not around an island that applies card-mod: its `margin` is drawn there, and twice would double the inset.
    val margin = stackMod.marginInsets?.takeUnless { islandStyles } ?: return contained
    return marginFrame(context, card, contained, stackMod, ctx).apply {
        setPadding(px(margin.left), px(margin.top), px(margin.right), px(margin.bottom))
        addView(contained, LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
}

/** Unwraps any outer [MarginCardFrame] wrappers to reach the card view inside. */
internal fun View.unwrapMarginFrame(): View {
    var v = this
    while (v is MarginCardFrame) v = v.inner
    return v
}

/**
 * [built] inside a [ContainedCard] when it's a card without [CardSurface]'s own guards (a heading, Mushroom's chips
 * and title, a stack or another container): a throw in its measure, layout, draw or touch shows HA's error card in
 * its slot, wherever the card sits. A [CardSurface] guards itself; a conditional's card was contained when it was
 * built; a plain [View] (an empty slot) and an [EmptyCardView] run no card code.
 */
internal fun VitroView.contain(card: CardConfig, built: View, ctx: VitroCardContext): View = when {
    built is CardSurface || built is ContainedCard || card.type == "conditional" || built.javaClass == View::class.java ||
        built is EmptyCardView -> built
    else -> ContainedCard(ctx, card.type, built) { errorCard(card, ctx) }
}

/**
 * Whether [card] shows now: the conditions [wrapVisibility] gives its view (its `visibility`, a conditional's
 * `conditions`) hold for the store's states, the time, the window's size and the signed-in user, as its view
 * decides when it's built.
 */
internal fun VitroView.shownNow(card: CardConfig, ctx: VitroCardContext): Boolean =
    ctx.holds(card.visibility + card.conditionalConditions())

internal fun VitroView.wrapVisibility(
    card: CardConfig,
    view: View,
    ctx: VitroCardContext,
    extra: List<VisibilityCondition> = emptyList(),
): View {
    val conds = extra + card.visibility + card.conditionalConditions()
    if (conds.isEmpty() || card.drawsNothing) return view
    val transitionMs = layoutStyle(card, ctx).transitionOpacityMs
    if (view !is HidesItself) return wrapConditions(conds, view, ctx, transitionMs)
    return wrapConditions(conds, view, ctx, transitionMs, contentShown = { view.wantsToShow }, onRecheck = { view.onWantsToShow = it })
}

/**
 * A card that isn't always there, whatever its conditions say (HA's `hidden` on the card's own element): it shows only
 * while both let it ([wrapVisibility]). Without conditions it shows and hides itself.
 */
internal interface HidesItself {
    val wantsToShow: Boolean

    /** Set by its conditions: looks at both again, with no fade when `snap`. */
    var onWantsToShow: ((snap: Boolean) -> Unit)?
}

/**
 * Ends what [this] listens to from its build, which its detach would end otherwise: a view dropped without ever
 * being attached (a chunk a re-entrant render cut short, a view built and dropped while the page is out of the
 * window) is never detached, so whoever drops it ends them ([releaseBuildListeners]). Calling [end] when nothing
 * listens any more is harmless.
 */
internal fun View.endOnDrop(end: () -> Unit) {
    @Suppress("UNCHECKED_CAST")
    val ends = getTag(R.id.vitro_build_listeners) as? MutableList<() -> Unit>
        ?: ArrayList<() -> Unit>().also { setTag(R.id.vitro_build_listeners, it) }
    ends += end
}

/**
 * [root] and every view inside it are dropped: what they listen to from their build ends ([endOnDrop]), and so do
 * the cards' own subscriptions from their setup ([CardSurface.endSubscriptions]). For a tree that was attached, its
 * detach already ended them, and this finds nothing left.
 */
internal fun releaseBuildListeners(root: View) {
    if (root is CardSurface) root.endSubscriptions()
    @Suppress("UNCHECKED_CAST")
    (root.getTag(R.id.vitro_build_listeners) as? List<() -> Unit>)?.let { ends ->
        root.setTag(R.id.vitro_build_listeners, null)
        ends.forEach { runCatching { it() } }
    }
    if (root is android.view.ViewGroup) for (i in 0 until root.childCount) releaseBuildListeners(root.getChildAt(i))
}

/**
 * [root] was taken out of the tree for good (a card swapped for HA's error card, auto-entities' inner card replaced):
 * the islands in it close ([IslandCard.release], once), as its detach would close them a turn later. One that was
 * never attached is never detached, so whoever drops it closes them here.
 */
internal fun releaseIslandsIn(root: View) {
    if (root is IslandCard) {
        runCatching { root.release() }
    } else if (root is android.view.ViewGroup) {
        for (i in 0 until root.childCount) releaseIslandsIn(root.getChildAt(i))
    }
}

/**
 * Shows [view] only while every condition holds, re-checking live as the referenced entities change, once a
 * minute for `time` conditions, and until the signed-in user is known for `user` conditions. A [contentShown] that
 * answers false hides it too, at once (a section whose cards are all hidden, [sectionContentHidden]), and
 * [onRecheck] is given the check to run when that answer may have changed.
 */
internal fun VitroView.wrapConditions(
    conds: List<VisibilityCondition>,
    view: View,
    ctx: VitroCardContext,
    transitionMs: Long? = null,
    contentShown: (() -> Boolean)? = null,
    onRecheck: ((((snap: Boolean) -> Unit)) -> Unit)? = null,
): View {
    if (conds.isEmpty() && contentShown == null) return view
    var shown: Boolean? = null
    val gate = view.getTag(R.id.vitro_card_gate) as? CardGate
    val close = Runnable { gate?.hide() }
    var asks = gate?.isShown
    // [snap]: no fade (the first attach's catch-up, which would otherwise keep a hidden card's room for the fade).
    fun check(snap: Boolean) {
        val contentMet = contentShown?.invoke() ?: true
        val met = ctx.holds(conds)
        val visible = contentMet && met
        // Only its conditions count: a card that hides itself ([HidesItself]) needs its answers to know when it shows.
        // Before it's shown: a card can ask as it sees that it is.
        if (gate != null && met != asks) {
            asks = met
            ctx.main.removeCallbacks(close)
            if (met) gate.show() else ctx.main.postDelayed(close, CardGate.KEEP_MS)
        }
        if (visible != shown) {
            shown = visible
            // HA hides a section whose cards are all hidden with no fade of its own.
            val fadeMs = if (!contentMet || snap) 0L else transitionMs ?: DEFAULT_FADE_MS
            crossfade(view, visible, fadeMs)
            // An island inside pauses once the card is hidden (the fade's end), and runs again when it's shown.
            if (islandsIn(view).isNotEmpty()) {
                if (visible) updateIslandsShown() else view.postDelayed({ updateIslandsShown() }, fadeMs + 16)
            }
        }
    }
    val resize = if (conds.any { it.dependsOnScreen() }) view.guardedRunnable("resize") { check(snap = true) } else null
    val update: () -> Unit = { check(snap = false) }
    // One instance: the periodic check is added and removed by it. A catch-up as the dashboard shows again snaps: nobody
    // saw the change happen, so there's no fade on the first frame.
    val tick: PeriodicCheck = { catchUp -> check(snap = catchUp) }
    update()
    onRecheck?.invoke { snap -> check(snap) }
    val refs = LinkedHashSet<String>()
    conds.forEach { it.referencedEntities(refs) }
    // And its gate goes by the one of the card it's in, as long: a card built again and again leaves nothing behind there.
    fun subscribe() = refs.map { eid -> store.subscribe(eid) { ctx.main.post(update) } } + listOfNotNull(gate?.tie())
    // Listening from the build, so a card follows its conditions before it's attached (a view built while the page
    // is out of the window). A detach ends it; a card dropped without ever being attached ends it as it's dropped.
    var unsubs = subscribe()
    view.endOnDrop {
        unsubs.forEach { it() }
        unsubs = emptyList()
    }
    // HA's user arrives after the first render, so user-gated cards re-check on the same tick as time-gated ones.
    val ticks = conds.any { it.dependsOnTime() || it.dependsOnUser() }
    var attachedBefore = false
    object : OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) {
            val first = !attachedBefore
            attachedBefore = true
            // Back after a detach: listen again.
            val resubscribed = unsubs.isEmpty() && (refs.isNotEmpty() || gate != null)
            if (resubscribed) unsubs = subscribe()
            // Catch up with what changed while detached, or (the clock) may have moved on. The first attach also
            // takes what changed since the build, whose check is still queued, and snaps to it with no fade: a card
            // hidden since its build takes no room from its first frame, instead of fading out and then collapsing
            // and moving the cards under it.
            if (resize != null) {
                addScreenCheck(resize)
                resize.run() // Catch a resize while detached before the first frame.
            } else if (first || resubscribed || ticks) check(snap = first)
            if (ticks) addPeriodicCheck(tick, secondBoundaries(conds))
        }
        override fun onViewDetachedFromWindow(v: View) {
            unsubs.forEach { it() }
            unsubs = emptyList()
            if (resize != null) removeScreenCheck(resize)
            if (ticks) removePeriodicCheck(tick)
            // A cancelled fade never runs its end action: snap to the state it was heading for.
            v.animate().cancel()
            shown?.let { snapVisibility(v, it) }
        }
    }.let { l ->
        view.addOnAttachStateChangeListener(l)
        // Already in the window (wrapped where it stands): it listens now.
        if (view.isAttachedToWindow) l.onViewAttachedToWindow(view)
    }
    return view
}

/**
 * Shows or hides a conditional card. Detached (first bind, tests) it flips at once; on screen it fades its
 * opacity over [durationMs] (`card_mod` `transition: opacity …`, else 300 ms) and only goes GONE at the end.
 * A condition is heard with the screen off or the screensaver up too: then it flips at once, as a fade counts from its
 * first frame, which may be the one that wakes the panel (#3917).
 */
internal fun VitroView.crossfade(view: View, show: Boolean, durationMs: Long) {
    view.animate().cancel()
    if (!view.isAttachedToWindow || durationMs <= 0L || !nativeShown || HaMotion.settling) {
        snapVisibility(view, show)
        return
    }
    val target = restingAlpha(view)
    if (show) {
        if (view.visibility != VISIBLE) {
            view.alpha = 0f
            view.visibility = VISIBLE
        }
        HorizontalStackRow.fades(view, true)
        view.animate().alpha(target).setDuration(durationMs).withEndAction { HorizontalStackRow.fades(view, false) }.start()
        notifyGrid(view)
    } else {
        if (view.visibility != VISIBLE) {
            snapVisibility(view, false)
            return
        }
        HorizontalStackRow.fades(view, true)
        view.animate().alpha(0f).setDuration(durationMs).withEndAction {
            HorizontalStackRow.fades(view, false)
            if (view.alpha == 0f) {
                view.visibility = GONE
                notifyGrid(view)
            }
        }.start()
    }
}

internal fun VitroView.snapVisibility(view: View, show: Boolean) {
    view.visibility = if (show) VISIBLE else GONE
    view.alpha = if (show) restingAlpha(view) else 0f
    HorizontalStackRow.fades(view, false)
    notifyGrid(view, snap = true)
}

/**
 * A grid's child was shown or hidden: the grid tells what depends on it ([HaGridLayout.childVisibilityChanged]). [snap]:
 * it changed with no fade, so its section doesn't fade either (a card shown on wake brings its section back at once).
 */
internal fun VitroView.notifyGrid(view: View, snap: Boolean = false) {
    (view.parent as? HaGridLayout)?.childVisibilityChanged(snap)
}

/**
 * A shown card's opacity: its `card_mod` `opacity` when it sets one, else fully opaque. A [ContainedCard] rests
 * opaque: the card inside it (a swipe-card's pager) keeps its own opacity.
 */
internal fun VitroView.restingAlpha(view: View): Float = (view as? CardSurface)?.activeCardMod?.opacity?.coerceIn(0f, 1f) ?: 1f

/**
 * A `time` or `user` visibility re-check ([VitroView.periodicChecks]): true for a catch-up as the dashboard shows again
 * (or a capture with the screen off), which applies the answer at once, with no fade.
 */
internal typealias PeriodicCheck = (catchUp: Boolean) -> Unit

internal fun VitroView.addPeriodicCheck(check: PeriodicCheck, boundaries: List<Int> = emptyList()) {
    periodicChecks += check
    if (boundaries.isNotEmpty()) checkBoundaries[check] = boundaries
    if (isAttachedToWindow) scheduleTick()
}

internal fun VitroView.removePeriodicCheck(check: PeriodicCheck) {
    periodicChecks -= check
    checkBoundaries -= check
    if (periodicChecks.isEmpty()) removeCallbacks(periodicTick)
}

/**
 * The dashboard showed or stopped showing ([VitroView.nativeShown]): the `time` and
 * `user` checks stop while it's out of sight, and as it shows they run at once, before it draws (a card shown only
 * until 07:00 is gone on a wake at 07:30), then on the minute again.
 */
internal fun VitroView.followPeriodicChecks() {
    if (!nativeShown) {
        removeCallbacks(periodicTick)
        return
    }
    if (periodicChecks.isEmpty() || !isAttachedToWindow) return
    runPeriodicChecks(catchUp = true)
    scheduleTick()
}

/** Every [VitroView.periodicChecks] alone: one that throws is logged and dropped, and the others and the next tick run. */
internal fun VitroView.runPeriodicChecks(catchUp: Boolean) {
    for (check in periodicChecks.toList()) try { check(catchUp) } catch (e: Exception) { VitroFailures.report("tick", null, e) }
}

/** The `time` bounds in [conds] (nested ones too) that don't fall on a minute: the minute tick would miss them. */
internal fun VitroView.secondBoundaries(conds: List<VisibilityCondition>): List<Int> {
    val out = ArrayList<Int>()
    fun walk(c: VisibilityCondition) {
        when (c) {
            is VisibilityCondition.Time -> listOfNotNull(c.after, c.before).filterTo(out) { it % 60 != 0 }
            is VisibilityCondition.And -> c.conditions.forEach(::walk)
            is VisibilityCondition.Or -> c.conditions.forEach(::walk)
            is VisibilityCondition.Not -> c.conditions.forEach(::walk)
            else -> Unit
        }
    }
    conds.forEach(::walk)
    return out
}

/**
 * Next tick just after the coming minute boundary, so `after: "07:00"` flips at 07:00, not up to 60 s late; or
 * sooner, just after a bound with seconds (`08:00:30`) when one comes first.
 */
internal fun VitroView.scheduleTick() {
    removeCallbacks(periodicTick)
    // Nobody sees the dashboard (HA's frontend in front, the activity behind, the screen off): no checks until it
    // shows again, when [followPeriodicChecks] runs them at once.
    if (periodicChecks.isEmpty() || !nativeShown) return
    val now = VitroClock.now()
    var delay = PERIODIC_CHECK_MS - now % PERIODIC_CHECK_MS + 250L
    if (checkBoundaries.isNotEmpty()) {
        // In the zone the conditions are read in: the profile's, which can be another one than the panel's.
        val cal = java.util.Calendar.getInstance(HaLocale.timeZone()).apply { timeInMillis = now }
        // All from one clock sample: a second read could cross the boundary and push it to tomorrow.
        val nowSec = cal.get(java.util.Calendar.HOUR_OF_DAY) * 3_600 + cal.get(java.util.Calendar.MINUTE) * 60 +
            cal.get(java.util.Calendar.SECOND)
        val msInSecond = cal.get(java.util.Calendar.MILLISECOND)
        for (b in checkBoundaries.values.flatten()) {
            val ahead = ((b - nowSec) % 86_400 + 86_400) % 86_400
            val ms = (if (ahead == 0) 86_400 else ahead) * 1_000L - msInSecond + 250L
            if (ms in 1 until delay) delay = ms
        }
    }
    postDelayed(periodicTick, delay)
}
