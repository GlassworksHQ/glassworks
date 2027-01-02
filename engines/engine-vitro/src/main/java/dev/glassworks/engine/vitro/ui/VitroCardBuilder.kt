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
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.FrameLayout.LayoutParams
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.CardCorners
import dev.glassworks.engine.vitro.cards.LiveColors
import dev.glassworks.engine.vitro.cards.followStack
import dev.glassworks.engine.vitro.cards.followTitle
import dev.glassworks.engine.vitro.cards.onColors
import dev.glassworks.engine.vitro.cards.CardBuild
import dev.glassworks.engine.vitro.cards.CardBuilder
import dev.glassworks.engine.vitro.cards.CardHost
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.EntitiesScroll
import dev.glassworks.engine.vitro.cards.cssBlockText
import dev.glassworks.engine.vitro.cards.AlertCardView
import dev.glassworks.engine.vitro.cards.HaErrorCardView
import dev.glassworks.engine.vitro.cards.IslandCard
import dev.glassworks.engine.vitro.cards.LogbookCardView
import dev.glassworks.engine.vitro.cards.lineBox
import dev.glassworks.engine.vitro.cards.MdCascade
import dev.glassworks.engine.vitro.cards.MiniGraphCardSpec
import dev.glassworks.engine.vitro.cards.OwnHeightSlot
import dev.glassworks.engine.vitro.cards.SwipeCardView
import dev.glassworks.engine.vitro.cards.WebIslandCardView
import dev.glassworks.engine.vitro.cards.headerText
import dev.glassworks.engine.vitro.cards.primaryInk
import dev.glassworks.engine.vitro.cards.titleColor
import dev.glassworks.engine.vitro.cards.titleSize
import dev.glassworks.engine.vitro.R
import dev.glassworks.engine.vitro.clarity.BuildSplit
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.HaConfigErrors
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.theme.CardModStyle
import dev.glassworks.engine.vitro.theme.CssVariables
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeResolver
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayerBudget
import dev.glassworks.engine.vitro.ui.LayerPool.CardLayers
import dev.glassworks.engine.vitro.ui.LayerPool.Companion.isBigCard
import dev.glassworks.engine.vitro.ui.LayerPool.Companion.movesInside
import dev.glassworks.engine.vitro.ui.LayerPool.Companion.spillsPastCard
import dev.glassworks.engine.vitro.ui.VitroView.Companion.DEFAULT_FADE_MS
import dev.glassworks.engine.vitro.VitroFailures

/**
 * A card on its own hardware layer: a live value redraws only the card it changed into its layer, and every frame
 * composites the layers instead of replaying every card's text and shapes. With [CardLayers.ALL] every card gets
 * one (about 11 MB more PSS than no layers on a 2 GB panel, the S1); with [CardLayers.BIG] only a big card (at least
 * [LayerPool.BIG_CARD_SHARE] of the dashboard's area), which holds most of what a frame draws, decided once the card has a
 * size and again when it changes; what those leave goes to the small cards of the page that's shown. Never for a card that draws a shadow itself ([spillsPastCard], [CardShadows]), which the layer's
 * bounds would clip, nor for one that plays a live camera ([playsLiveVideo]): each video frame would draw its whole
 * layer again, nor for one that never stands still ([keepsMoving]). Sections, masonry and sidebar views alike;
 * a panel view's cards by [layerPanelCards].
 *
 * Never for a card that holds an island ([IslandCard]: a custom card's page, an iframe) either: the island is a
 * browser's SurfaceView, whose picture shows through the hole its window leaves for it, and a layer draws that
 * hole as its own pixels. The island then stays blank while its page draws and sizes the card. The 160 px an island
 * holds before its page reports a size is already big on the S1, so every masonry island was blank there.
 *
 * And only while the view's layers fit its budget ([CardLayerBudget], [LayerPool.budgetBytes]), first laid out first,
 * or, with a [place] in the view's config, in that order whenever each is laid out:
 * the layers stay in HWUI's GPU cache, and once they fill it, Skia purges the masks and atlases every card draws
 * with and makes them again each frame. On the S1, heavy's masonry columns made 39 entities cards big (36 MB of
 * layers): the path-mask cache went and issuing a scrolling frame's draw commands took 18 ms instead of 6.7.
 */
internal fun VitroView.cacheCardAsLayer(
    cardView: View, card: CardConfig, ctx: VitroCardContext, rank: Int = 0, place: Int? = null,
    preferLayer: Boolean = false, layers: CardLayerBudget? = layerPool.buildingLayers, scrolls: () -> Boolean = { true },
) {
    if (playsLiveVideo(card) || keepsMoving(card, context)) return
    val budget = layers ?: CardLayerBudget(layerPool.budgetBytes())
    val want = { v: View, w: Int, h: Int ->
        val big = isBigCard(w, h, width, height)
        val wants = when {
            !scrolls() || islandsIn(v).isNotEmpty() || LayerPool.hasLiveSurface(v) || layerPool.hasLayeredAncestor(v) -> false
            // Content that spills past the card, found as it laid out ([CardSurface.spillContent]).
            spillsPastCard(v) || movesInside(v) || layerPool.hasActiveMover(v) -> false
            else -> layerPool.cardLayers == CardLayers.ALL || (layers != null && (preferLayer || budget.allowSmall && w > 0 && h > 0)) || big
        }
        // One that's refused waits for room; one that wants none gives its share back.
        if (!wants) budget.release(v)
        if (wants && budget.claim(v, w, h, LayerPool.cardLayerRank(layerPool.cardLayers, rank, big, preferLayer), place)) LAYER_TYPE_HARDWARE else LAYER_TYPE_NONE
    }
    layerPool.watch(cardView, budget, place, want)
    if (layerPool.cardLayers == CardLayers.ALL) cardView.setLayerType(want(cardView, 0, 0), null)
    // Again when the card's size changes: a big card by its new size, and an island a card made later (an
    // auto-entities child, a conditional's) takes the card off its layer. A card whose size can't change (a fixed
    // grid_options.rows) never hears of that island here: the island lifts the layer itself ([LayerPool.liftLayersAbove]).
    cardView.addOnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
        if (r - l != or - ol || b - t != ob - ot) layerPool.again(v)
    }
}

/**
 * A card surface inside one of the view's cards ([surface]) found its content spilling past it or fitting again
 * ([CardSurface.spillContent], [CardSurface.unspillContent]): every watched card or container up to the view takes its
 * layer again by its rule, off it (and its budget share released) while it spills, on it again once it fits.
 */
internal fun VitroView.cardSpillChanged(surface: View) {
    var v: View? = surface
    while (v != null && v !== this) {
        layerPool.again(v)
        v = v.parent as? View
    }
}

/** Something in the card [inside] is part of moves with a finger ([moves]), or stopped: see [LayerPool.moves]. */
internal fun cardMoves(inside: View, moves: Boolean) {
    val view = generateSequence(inside.parent) { it.parent }.firstOrNull { it is VitroView } as VitroView? ?: return
    var v: View? = inside
    while (v != null && v !== view) {
        if (view.layerPool.moves(v, inside, moves)) return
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
    // A custom wrapper may inspect its finished children (e.g. stack-in-card removes their surfaces).
    val tag = parentCtx.scope.build
    val queue = tag.parts
    if (queue != null && !card.splittableContainer()) tag.parts = null
    try {
        val parent = queue?.around(parentCtx) ?: parentCtx
        val conditions = card.visibility + card.conditionalConditions()
        if (conditions.isEmpty()) return makeCard(card, parent, fillViewport, layout, islandGrid, ignoreStackCardMod).also {
            it.setTag(R.id.vitro_card_config, card)
            scheduler.made?.add(it)
        }
        // Hidden, it loads nothing, nor does a card in it: [wrapConditions] opens and closes its gate.
        val gate = CardGate(parent.scope.gate, shown = parent.holds(conditions))
        val ctx = VitroCardContext(parent.session, parent.scope.withGate(gate))
        return makeCard(card, ctx, fillViewport, layout, islandGrid, ignoreStackCardMod).also {
            it.setTag(R.id.vitro_card_config, card)
            it.setTag(R.id.vitro_card_gate, gate)
            scheduler.made?.add(it)
        }
    } finally {
        if (queue != null) tag.parts = queue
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

/**
 * Keep what the cards around it hand down to a card with a theme of its own, but for what HA sets with that theme: it sets it on
 * the card itself, so it wins.
 */
internal fun CardScope.withCardTheme(override: ResolvedTheme): CardScope {
    val local = override.localRules
    val result = if (theme.cardShape.isEmpty() && cardVars.isEmpty()) withTheme(override) else {
        forChild(cardVars - local.keys, cardLayout).withTheme(override.withCardShape(theme.cardShape - local.keys))
    }
    colors?.let { result.colors = it.themed(local) }
    return result
}

/** The view's own theme named again is set on the card too, over what the cards around it hand down. */
internal fun VitroView.effectiveTheme(card: CardConfig, ctx: VitroCardContext) =
    if (card.theme == null) ctx.theme else (ctx.scope.build.cardTheme ?: themes()::card).invoke(ctx.theme, card.theme, ctx.cardVars).let { t ->
        if (t === ctx.theme) t else ctx.scope.beside?.clear?.let(t::withoutCardSurface) ?: t
    }

/** This context for a card of [type], with the text sizes it has: its own or the page's ([ResolvedTheme.sizedFor]). */
internal fun VitroCardContext.sizedFor(type: String): VitroCardContext =
    theme.sizedFor(type).let { if (it === theme) this else VitroCardContext(session, scope.withTheme(it)) }

internal fun ResolvedTheme.styleVars(around: Map<String, String>) =
    if (around.isEmpty()) vars else CssVariables(elementInputs, around)

internal fun VitroCardContext.styleVars() = theme.styleVars(cardVars)

/** Surrounding custom properties before this card's own `card_mod` declarations, for static surface parsing (#5642). */
internal fun VitroCardContext.outerStyleVars() = theme.styleVars(scope.surroundingVars ?: cardVars)

internal fun VitroCardContext.styleVars(own: Map<String, String>) =
    if (own.isEmpty()) styleVars() else CssVariables(CssVariables.page(styleVars(), theme), own)

internal fun VitroView.layoutStyle(card: CardConfig, ctx: VitroCardContext): CardModStyle =
    if (cardModStyles(card)) effectiveTheme(card, ctx).let {
        val vars = if (it === ctx.theme) ctx.styleVars() else it.vars
        ThemeResolver.cardStyleForLayout((card.asRefused() ?: card).raw, vars, it)
    } else CardModStyle()

@Suppress("TooGenericExceptionCaught") // contains StackOverflowError only: VitroFailures.containOrThrow rethrows any other Error
internal fun VitroView.makeCard(
    card: CardConfig,
    parentCtx: VitroCardContext,
    fillViewport: Boolean,
    layout: String?,
    islandGrid: dev.glassworks.engine.vitro.cards.IslandGrid?,
    ignoreStackCardMod: Boolean = false,
): View {
    card.asRefused()?.let { return makeCard(it, parentCtx, fillViewport, layout, islandGrid, ignoreStackCardMod) }
    // A card with its own `theme:` is built in its parent's scope under that theme: the same session and view build,
    // whatever view is on screen when it's built (a child an auto-entities refresh builds while another view shows).
    val overrideTheme = effectiveTheme(card, parentCtx)
    val themedCtx = if (overrideTheme !== parentCtx.theme) {
        // The card's theme sets the body font for the text inside it only if it sets one; a theme of colors only keeps
        // the font in force outside the card.
        val family = VitroFonts.declaredFamily(overrideTheme) ?: VitroFonts.familyOf(parentCtx.context)
        VitroCardContext(parentCtx.session, parentCtx.scope.withCardTheme(overrideTheme).withFontFamily(family))
    } else if (parentCtx.scope.surface.isSet) {
        // A child card has its own ha-card and never inherits its parent card's SurfaceInk.
        VitroCardContext(parentCtx.session, parentCtx.scope.forChild(parentCtx.cardVars, parentCtx.cardLayout))
    } else {
        parentCtx
    }.sizedFor(card.type)
    // Custom properties set on a card (`ha-card { --vertical-stack-card-gap: 8px }`) inherit into the cards
    // inside it, as they do through the browser's shadow roots; `var()` in them sees the inherited ones.
    val outerVars = themedCtx.cardVars
    // With nothing inherited, the theme's own map: the same scope, and the parse is shared with the card's surface.
    val stackMod = cardModAround(card, themedCtx.theme, themedCtx.styleVars(), ignoreStackCardMod)
    // Corners a template still has to say aren't set yet ([takeCorners]), and the card's own answers need a scope of its own.
    val style = ThemeResolver.cardModStyleString(card.raw.optJSONObject("card_mod"))
    val waits = CardCorners.waits(style)
    val template = templatedCardMod(card, ignoreStackCardMod)
    // An unanswered Jinja style hasn't run in Home Assistant yet: only the theme's card-mod-card declarations apply before it answers.
    val staticMod = if (template == null) stackMod else cardModUntilAnswered(card, themedCtx)
    // `font-family` on the card: every text inside it, the cards it stacks included, inherits it (as from ha-card).
    val fontCtx = staticMod.fontFamily?.let(themedCtx::withFontFamily) ?: themedCtx
    // A stack that is a panel view's one card gives its cards the view's shape back, whatever it sets itself.
    val set = if (parentCtx.cardLayout == PANEL_LAYOUT && staticMod.declarations.isNotEmpty()) staticMod.declarations - CardShape.RESTORED else staticMod.declarations
    val settledCss = if (template == null) style else null
    val own = if (CardCorners.NAMES.none { it in set }) set else {
        set - (CardCorners.NAMES - CardShape.settled(set, CardCorners.NAMES) { ThemeResolver.cardStyle(card.raw, themedCtx.styleVars(), settledCss) }.keys)
    }
    // Its texts are built in the sizes a template answered last.
    val sizes = template?.let { themedCtx.session.cardModSizes.of(card, it, VitroCardContext(fontCtx.session, fontCtx.scope.withLocalVars(own))) }
    val withSizes = if (sizes == null || sizes.vars.isEmpty()) own else own + sizes.vars
    val scope = if (withSizes.isEmpty()) outerVars else outerVars + withSizes
    // The card's own scope: the custom properties in force for it and its `layout`, fixed for as long as the card
    // lives (a getter that reads them after the build sees what the build did). Shared when nothing changes.
    val wrapper = card.type == "custom:stack-in-card" || card.type == "custom:vertical-stack-in-card" || card.type == "custom:mod-card"
    val hasHaCard = card.type != "vertical-stack" && card.type != "horizontal-stack" && card.type != "grid"
    val setsColor = hasHaCard && (staticMod.textColor != null || staticMod.textColorInherits)
    val ctx = if (!wrapper && !setsColor && template == null && !waits && !fontCtx.scope.ownColors && fontCtx.scope.surroundingVars == null && fontCtx.scope.cardVars === scope && fontCtx.scope.cardLayout == layout) {
        fontCtx
    } else {
        val child = fontCtx.scope.forChild(scope, layout).also { if (own.isNotEmpty()) it.surroundingVars = outerVars }.let { if (layout == "grid" && EntitiesScroll.fixedRows(card)) it.inFixedSlot() else it }
        val theme = child.theme.withCardShape(CardShape.settled(own) { ThemeResolver.cardStyle(card.raw, themedCtx.styleVars(), settledCss) })
        VitroCardContext(fontCtx.session, if (theme === child.theme) child else child.withTheme(theme)).also {
            val inherited = fontCtx.scope.colors
            if (template != null || inherited != null && own.isNotEmpty()) {
                val parent = inherited ?: outerVars.takeIf { vars -> vars.isNotEmpty() }?.let { vars -> LiveColors(null, vars, fontCtx.theme) }
                it.scope.colors = LiveColors(parent, staticMod.rawCardCustomProperties, fontCtx.theme, staticMod.rawHostCustomProperties)
                it.scope.ownColors = true
                it.scope.colors?.sizes = sizes
            }
            it.scope.corners.templated = waits
            it.scope.corners.inherit(fontCtx.scope, scope)
        }
    }
    if (wrapper || setsColor) {
        val liveMod = themedCtx.scope.colors?.let { live ->
            ThemeResolver.cardStyleForLayout(card.raw, live.current(), themedCtx.theme, settledCss)
        } ?: staticMod
        ctx.scope.setSurfaceInk(liveMod)
    }
    // Children built later (a refresh, a filter that changes) are built in this card's scope.
    // Unlike a plain stack, these wrappers put an ha-card between the view and the child.
    val insideCard = if (wrapper) {
        val child = ctx.scope.withTheme(ctx.theme)
        child.hostInk = { ctx.scope.surfaceColor ?: ctx.primaryInk }
        child.surroundingVars = null
        VitroCardContext(ctx.session, child)
    } else ctx
    val childBuilder: CardBuilder = { child ->
        val view = wrapVisibility(child, buildCard(child, insideCard, false, ignoreStackCardMod = card.type == "custom:mod-card"), insideCard)
        // Filters can replace their inner card after the view's last visibility update.
        if (buildFrames.get() == null) {
            val root = viewCache[insideCard.scope.build.viewIndex]
            // On the shelf, that index is a view of the dashboard on screen.
            if (insideCard.scope.gate?.isAway == true || root != null && viewCache.cardsHidden[root] == true) setWaiting(view, true)
        }
        view
    }
    // The cards built inside this one's build (its children, at any depth through them): a build that fails lets them
    // go, and what they listen to from their build goes with them (#1829 review: an overflow passing up the levels).
    val outer = buildFrames.get()
    val inside = ArrayList<View>()
    buildFrames.set(inside)
    val parts = ctx.scope.build.parts
    val depth = parts?.depth ?: 0
    val built = try {
        buildCardWithVars(card, ctx, fillViewport, childBuilder, stackMod, islandGrid, themedCtx).also { view ->
            if (template != null && ctx.scope.colors?.subscribed == false && view is android.view.ViewGroup) {
                ctx.followStack(view, card, template)
            }
        }
    } catch (e: Throwable) {
        VitroFailures.containOrThrow(e)
        inside.forEach { runCatching { releaseIslandsIn(it); releaseBuildListeners(it) } }
        // One card that can't be built is HA's error card in its slot: the rest of the view builds as before.
        VitroFailures.report("build", card.type, e)
        errorCard(card, parentCtx)
    } finally {
        buildFrames.set(outer)
    }
    parts?.keepInside(depth, built)
    (built.unwrapMarginFrame() as? CardSurface)?.let { scheduler.loading.bind(ctx.scope.build.viewIndex, card, it) }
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
        addView(ExactTextBlock(context, header, 24f, 16f), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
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
    val vars = ctx.styleVars()
    fun v(name: String) = vars[name]?.let { ThemeResolver.resolveValue(it, vars, 0).trim() }?.takeIf { it.isNotEmpty() }
    val size = ctx.titleSize()
    return cssBlockText(ctx.headerText(), size, ctx.titleColor()).apply {
        text = title
        ctx.onColors(this) { setTextColor(ctx.titleColor()) }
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
internal fun LinearLayout.gapBetweenShown(gap: Int, vertical: Boolean) {
    if (gap <= 0) return
    dividerDrawable = StackGap(if (vertical) 0 else gap, if (vertical) gap else 0)
    showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
    // The gaps are room alone: nothing of the stack's own to draw, as [OutlineClip] asks too.
    setWillNotDraw(true)
}

/** A stack's gap ([gapBetweenShown]): room, with nothing drawn in it. */
internal class StackGap(width: Int, height: Int) : android.graphics.drawable.GradientDrawable() {
    init {
        setColor(android.graphics.Color.TRANSPARENT)
        setSize(width, height)
    }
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
internal fun VitroView.cardGap(ctx: VitroCardContext, vararg names: String): Int = px(cardGapCss(ctx, names.asList()))

/** [cardGap] in CSS px. */
private fun cardGapCss(ctx: VitroCardContext, names: List<String>): Float {
    val vars = ctx.styleVars()
    for (n in names) {
        val v = vars[n] ?: continue
        return ThemeResolver.parseDimensionDp(ThemeResolver.resolveValue(v, vars, 0), 8f)
    }
    return 8f
}

internal fun VitroView.buildCardWithVars(
    card: CardConfig,
    ctx: VitroCardContext,
    fillViewport: Boolean,
    childBuilder: CardBuilder,
    stackMod: CardModStyle,
    islandGrid: dev.glassworks.engine.vitro.cards.IslandGrid?,
    hostContext: VitroCardContext = ctx,
): View {
    val verticalGap = cardGap(ctx, "vertical-stack-card-gap", "stack-card-gap")
    val horizontalGap = cardGap(ctx, "horizontal-stack-card-gap", "stack-card-gap")
    val gridGap = cardGap(ctx, "grid-card-gap")
    fun applyStackPadding(v: View) = applyStackBox(v, stackMod, ctx)
    fun stackChild(child: CardConfig, view: View = buildCard(child, ctx, false)): View {
        val item = wrapVisibility(child, view, ctx)
        if (ctx.scope.build.parts != null) setWaiting(item, true)
        return item
    }
    val spec = CardSpecs[card.type]
    // Anything outside Vitro's supported set goes to an island on purpose (CardCompat), decided once per card.
    if (ctx.scope.gate != null) viewCache.preparedNative[ctx.scope.build.viewIndex]?.record(card, store)
    val built: View = testCards?.invoke(card, ctx) ?: if (card.inIsland(IslandScripts.of(ctx.resources)) || ctx.scope.build.iconWebCards.any { it === card }) {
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
                gapLostPx = cardGapCss(ctx, listOf("vertical-stack-card-gap", "stack-card-gap")) * ctx.dp - verticalGap
                ctx.scope.build.inParts(this, card.childCards) { child ->
                    addView(stackChild(child), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                }
            })
            override fun horizontalStack(b: CardBuild): View = stackHost(card, ctx, ::applyStackPadding, HorizontalStackRow(context, horizontalGap).apply {
                heightIsDefinite = ctx.viewType in DEFINITE_STACKS
                gapBetweenShown(horizontalGap, vertical = false)
                // Each card is stretched to the row (`align-items: normal`), a lone one too.
                ctx.scope.build.inParts(this, card.childCards) { child ->
                    val view = buildCard(child, ctx, false)
                    // mini-graph-card (style.js:4–14) fills its stretched host only when it is the flex item.
                    if (child.type == MiniGraphCardSpec.type) {
                        val guard = view.unwrapMarginFrame() as? ContainedCard
                        (guard?.content as? OwnHeightSlot)?.stretchesInRow = true
                    }
                    addView(stackChild(child, view), LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
                }
            })
            // HA's `square` is on unless the config turns it off (`square !== false`).
            override fun grid(b: CardBuild): View = stackHost(card, ctx, ::applyStackPadding, GridCardLayout(context, card.gridColumns(), gridGap, square = card.raw.opt("square") != false).apply {
                gapLostPx = cardGapCss(ctx, listOf("grid-card-gap")) * ctx.dp - gridGap
                ctx.scope.build.inParts(this, card.childCards) { child ->
                    addView(stackChild(child), android.view.ViewGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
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
                return ConditionalColumn(context).apply { addView(wrapVisibility(child, view, ctx), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)) }
            }
        }
        val b = CardBuild(ctx, card, context, fillViewport, islandGrid, childBuilder, host, hostContext)
        // Built-in HA cards (Tier 1) and popular HACS cards (Tier 2) by their specs; any other type, or one Vitro
        // only sizes, in an island.
        spec?.build?.invoke(b) ?: b.island()
    }
    if (built is Draft) keptViews.noteEditor(built)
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
    if (ctx.scope.colors != null && built is CardSurface) {
        ctx.followTitle(built)
        built.cardScope.colors?.refreshSurface(built)
    }
    // swipe-card has no card of its own (no background to restyle): its `:host` opacity still applies to the pager.
    // Its guard ([contain]) is what a visibility change fades, so the pager keeps this opacity throughout.
    if (built is SwipeCardView) stackMod.opacity?.let { built.alpha = it.coerceIn(0f, 1f) }
    val contained = contain(card, built, ctx)
    // `margin` on the card insets it inside its slot, as an outer margin does in the browser.
    // Not around an island that applies card-mod: its `margin` is drawn there, and twice would double the inset.
    val margin = stackMod.marginInsets?.takeUnless { islandStyles || built.javaClass == EmptyCardView::class.java }
    // A section stack also needs the frame when only its padding or border runs past the cell.
    val extendsCell = sectionStack(card.type, ctx) && built.paddingTop + built.paddingBottom > 0
    if (margin == null && !extendsCell) return contained
    return marginFrame(context, card, contained, stackMod, ctx).apply {
        // GeckoView snaps the card's edges to the nearest device px (24 px at 213 dpi is 31.95).
        fun edge(css: Float) = Math.round(css * dp)
        if (margin != null) {
            fun show(shown: Boolean) {
                if (shown) setPadding(edge(margin.left), edge(margin.top), edge(margin.right), edge(margin.bottom))
                else setPadding(0, 0, 0, 0)
            }
            if (built is AlertCardView) built.showMargin = ::show else show(true)
        }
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
            gate.follow(met, ctx.main, close)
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
    // While the page waits a change is only noted, and checked once before the page's first frame, with no fade.
    // A card that failed still shows and hides by its conditions, as HA's error card. Its own guard runs nothing any more,
    // so the one around it does.
    fun failed() = (view as? CardSurface)?.failure != null || (view as? ContainedCard)?.failure != null
    fun subscribe() = listOfNotNull(
        if (refs.isEmpty()) null else view.pageStates(ctx).follow(
            refs, draw = update, catchUp = { check(snap = true) }, guard = { (view.parent as? View)?.takeIf { failed() } ?: view },
        ),
        gate?.tie(),
    )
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
    var cancelTick: (() -> Unit)? = null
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
            if (ticks) cancelTick = followConditionTime(ctx.scope.gate, tick, conds)
        }
        override fun onViewDetachedFromWindow(v: View) {
            unsubs.forEach { it() }
            unsubs = emptyList()
            if (resize != null) removeScreenCheck(resize)
            cancelTick?.invoke()
            cancelTick = null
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
