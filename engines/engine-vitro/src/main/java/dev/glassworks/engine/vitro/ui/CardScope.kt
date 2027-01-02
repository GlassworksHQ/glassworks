/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.ui

import android.content.Context
import dev.glassworks.engine.ViewBlock
import dev.glassworks.engine.vitro.cards.CardCorners
import dev.glassworks.engine.vitro.cards.LiveColors
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.model.LovelaceResource
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import org.json.JSONObject

/**
 * The view build a card was made in: what the session's per-view hooks ([VitroSession.watchAllEntities],
 * [VitroSession.needsFrontend], [VitroSession.islandCardSize], [VitroSession.islandFailed]) need to tell that view from
 * the one on screen now. Fixed for the build: a later build of the same view gets a new tag.
 */
data class ViewBuildTag(
    /** The dashboard's resources (its custom cards' scripts and stylesheets) when the view was built. */
    val resources: List<LovelaceResource> = emptyList(),
    /** The index of the view being built; -1 when unknown (outside the engine). */
    val viewIndex: Int = -1,
    /** The engine's walk generation when the view was built: a later walk of `hass.states` starts a new one. */
    val walkGen: Int = 0,
    /** The Home Assistant the view's islands are of ([VitroView.serverGeneration]): a late size from another is dropped. */
    val serverGen: Int = 0,
    /** The theme of the page the view is on, now: the one the user picked, whatever the view and its cards set. A dialog's ([CardScope.forDialog]). */
    val pageTheme: (() -> ResolvedTheme)? = null,
    /** Whether this view is currently shown by Home Assistant. Read on the main thread. */
    val onFrontend: () -> Boolean = { false },
    /** Custom cards routed to web islands for this build because their icon set cannot be read natively (#4356). */
    val iconWebCards: List<dev.glassworks.engine.vitro.model.CardConfig> = emptyList(),
    /** Resolve the themes on cards produced by auto-entities after this view opened. */
    var cardTheme: ((ResolvedTheme, String, Map<String, String>) -> ResolvedTheme)? = null,
    /** The view's own resolved theme (`hui-view-container`), which `hui-grid-section`'s `haStyle` inherits. */
    val viewTheme: ResolvedTheme? = null,
) {
    /** Set while the view is only being prepared: a card that asks for a browser page gets none, and this hears of it. */
    internal var onPageRefused: (() -> Unit)? = null

    /** Set only during a single idle slice of a stack or list. */
    internal var parts: CardParts? = null

    /** Shared by sibling tiles only for the life of this build. Never holds a card or its context. */
    internal var tileLines: dev.glassworks.engine.vitro.cards.TileInfoStyle.Lines? = null
}

/**
 * Where in the dashboard a card is being built: the Android [context] its views are made on (a [VitroFontContext]
 * under a card that sets its own `font-family`), the [theme] in force, the view build ([build]), and what the
 * enclosing cards hand down ([cardVars], [cardLayout], [viewType]). Everything else a card reaches is the page's
 * ([VitroSession]).
 *
 * The view build never changes a scope: each card gets its own copy ([forChild], [withTheme], [withFontFamily]), which
 * the card keeps for as long as it lives. [cardVars], [cardLayout] and [viewType] stay `var`s only for tests that set
 * them on a context they built.
 */
data class CardScope(
    val context: Context,
    val theme: ResolvedTheme,
    val build: ViewBuildTag,
    /**
     * CSS custom properties in force for the card being built: the ones its enclosing cards and its own `card_mod`
     * set on `ha-card` (names without `--`), the way a browser inherits them through the card's shadow roots.
     */
    var cardVars: Map<String, String> = emptyMap(),
    /**
     * HA's `layout` property on the card being built (hui-card's): `"grid"` for a card placed straight in a sections
     * view's grid section, null anywhere else (inside a stack, a grid card, masonry). Mushroom 5 sizes its vertical
     * info differently in a grid.
     */
    var cardLayout: String? = null,
    /**
     * The type of the view being built (`masonry`, `sections`, `panel`, `sidebar`, a layout-card view's `custom:` type),
     * null outside a view (More Info, tests). Bubble Card picks its layout from it.
     */
    var viewType: String? = null,
    /**
     * The sections view's column count (`hui-sections-view.ts` `_maxColumns`: as many as fit, at most `max_columns`),
     * which HA gives its cards and sections for `view_columns` conditions; null outside a sections view.
     */
    var viewColumns: Int? = null,
    /**
     * Pop-ups this view can open natively or through Bubble Card (#3506). Markdown, to-do descriptions and web
     * islands use these hashes to distinguish pop-up links from in-card anchors.
     */
    val popUpHashes: Set<String> = emptySet(),
    /** Home Assistant's sidebar beside the view, for layout-card. */
    val sidebar: SidebarNow = SidebarNow(),
    /**
     * The cards of an open Bubble Card pop-up (its format since 3.2.0) inherit `line-height: normal`, where HA's pages set
     * 1.6. It shows in cards whose text sets none itself: Markdown and glance.
     */
    val normalLines: Boolean = false,
    /** Whether the card shows, when its conditions or those of a card around it can hide it ([VitroCardContext.whileShown]); null when none can. */
    val gate: CardGate? = null,
    /** Set for a card in a view beside the page ([IdleBlock]). */
    val beside: Beside? = null,
) {
    /** The card's title as its card_mod has it now. A copy for another card or theme starts anew; one for a font or a gate is the same card's. */
    internal var title = Title()
        private set

    /** What a template can change about a card's title, and its size, worked out once ([dev.glassworks.engine.vitro.cards.retitle]). */
    internal class Title {
        var vars: Map<String, String> = emptyMap()

        /** The color the title was built in, before [vars] first changed it. */
        var colorBefore: Int? = null

        /** The size with [sizeOf]: the card's variables and [vars]. Layouts ask each time. */
        var sizeCss = 0f
        var sizeOf: Pair<Map<String, String>, Map<String, String>>? = null
    }

    /**
     * A view beside the page. [clear]: its cards have nothing behind them, whatever theme a card picks for itself, and write
     * in these colors ([withoutCardSurface]). [opens] hears before one of them opens something on the page; null when nobody
     * can use them. [taps]: they're over the screensaver, where a tap may still send a command.
     */
    class Beside internal constructor(val clear: ViewBlock.Ink?, val opens: ((what: Opens) -> Unit)?, internal val taps: SaverTaps? = null)

    /** What a card opens on the page: something at an address (a pop-up's `#hash` too), More Info, or Assist. */
    enum class Opens { ADDRESS, MORE_INFO, ASSIST }

    /** The card is in a view over the screensaver ([IdleBlock]), where a tap at most sends a command ([taps]). Controls that only move it around go, and cameras show stills: a stream would run all night. */
    val lookOnly: Boolean get() = beside != null && beside.opens == null

    /** What decides about a tap while the card is [lookOnly]; null when it takes none. */
    internal val taps: SaverTaps? get() = beside?.taps

    /** Whether the card, while [lookOnly], may send this. */
    internal fun sends(domain: String, data: JSONObject?, target: JSONObject?, store: EntityStore): Boolean = taps?.sends(domain, data, target, store) == true

    /** How long − and + wait for another press before they send, [ms] on a dashboard. Over the screensaver the next touch may close the card: at once. */
    fun pressWait(ms: Long): Long = if (lookOnly) 0L else ms

    /** For what only the dashboard can show, while the card is [lookOnly]: the screensaver closes. */
    internal val wakes: (String) -> Unit get() = { _ -> taps?.wake() }

    /** [act], once [Beside.opens] heard. */
    fun <T> telling(what: Opens, act: (T) -> Unit): (T) -> Unit = beside?.opens?.let { hear -> { to: T -> hear(what); act(to) } } ?: act

    /** The screen's density, read once for [context] (a font copy reads its own). */
    val dp: Float = context.resources.displayMetrics.density

    /** The corners set for the card's icon and features. A copy for another card or theme reads its own; one for a font or a gate is the same. */
    internal var corners = CardCorners()
        private set

    /**
     * Whether the card is in a section's slot with a fixed number of rows ([EntitiesScroll.fixedRows]) or in a panel view
     * whose card has a card_mod height ([setsPanelHeight]), itself or inside that card (a stack, a condition, a filter): it
     * can be lower than what's in it.
     */
    internal var fixedSlot = false
        private set

    /** Whether the card sits inside `hui-grid-section` (not `header.card`/`footer.card`), which re-applies `haStyle`. */
    internal var inGridSection = false
        private set

    internal var colors: LiveColors? = null
    internal var ownColors = false
    /** Surrounding custom properties before this card's own `card_mod` declarations (null when equal to [cardVars], #5642). */
    internal var surroundingVars: Map<String, String>? = null

    /** A wrapper supplies its computed text color to descendants, including after a template answer. */
    internal var hostInk: (() -> Int)? = null

    /** This card's computed `ha-card { color }` (or inherited parent color on invalid var); shared across same-card copies. */
    internal class SurfaceInk(var color: Int? = null, var inherits: Boolean = false) {
        val isSet: Boolean get() = color != null || inherits
    }

    internal var surface = SurfaceInk()
        private set

    internal val surfaceColor: Int?
        get() = if (surface.inherits) hostInk?.invoke() ?: theme.hostText else surface.color

    internal fun setSurfaceInk(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        surface.color = mod.textColor
        surface.inherits = mod.textColor == null && mod.textColorInherits
    }

    /** What a copy for the same card, or for one in it, takes along. */
    private fun CardScope.alike(): CardScope = also {
        it.fixedSlot = this@CardScope.fixedSlot
        it.inGridSection = this@CardScope.inGridSection
        it.colors = this@CardScope.colors
        it.hostInk = this@CardScope.hostInk
    }

    /** This scope for a card with a height given to it. */
    fun inFixedSlot(): CardScope = copy().alike().also { it.corners = corners; it.title = title; it.surface = surface; it.ownColors = ownColors; it.surroundingVars = surroundingVars; it.fixedSlot = true }

    /** This scope for a card inside `hui-grid-section` (`hui-grid-section.ts:223`). */
    fun inGridSection(): CardScope = copy().alike().also { it.corners = corners; it.title = title; it.ownColors = ownColors; it.surroundingVars = surroundingVars; it.inGridSection = true }

    /**
     * This scope for a card that sets its own `font-family`: its views are built on a [VitroFontContext]. The same scope
     * when the nearest [VitroFontContext] around it (a card's, or the view root's theme font) has that very font
     * already, so nested wrappers of one font share one. The global [VitroFonts.family] is never compared: a font set
     * on a wrapper stays put when the page's changes.
     */
    fun withFontFamily(fontFamily: String): CardScope =
        if (cardFontFamily() == fontFamily) this else copy(context = VitroFontContext(context, fontFamily)).alike().also { it.corners = corners; it.title = title; it.surface = surface; it.ownColors = ownColors; it.surroundingVars = surroundingVars }

    /** The `font-family` of the nearest [VitroFontContext] in [context] (a card's or the view root's), or null. */
    private fun cardFontFamily(): String? {
        var c: Context? = context
        while (c is android.content.ContextWrapper) {
            if (c is VitroFontContext) return c.fontFamily
            c = c.baseContext
        }
        return null
    }

    /** This scope for a card in it that conditions can hide: [gate] says when it shows. */
    fun withGate(gate: CardGate): CardScope = copy(gate = gate).alike().also { it.corners = corners; it.title = title; it.surface = surface; it.ownColors = ownColors; it.surroundingVars = surroundingVars }

    /** This scope under a card's own [theme] (its `theme:`). */
    fun withTheme(theme: ResolvedTheme): CardScope = copy(theme = theme).alike().also { it.surroundingVars = surroundingVars }

    /** Same card's surface with element-local custom properties (e.g. a picture-elements child). */
    internal fun withLocalVars(vars: Map<String, String>): CardScope =
        forChild(cardVars + vars, cardLayout).also { it.surface = surface }

    /**
     * This scope for a dialog the card opens. Home Assistant hangs its dialogs on the page itself (`make-dialog-manager.ts`:
     * `home-assistant`'s shadow root), so neither a view's or a card's `theme:` nor a card_mod style reaches them: they have
     * the page's theme and its font, as More Info does. Its dropdowns and tooltips are inside the card and keep the card's.
     * Home Assistant has no view beside the page ([Beside]): dialogs opened from one keep that view's theme.
     */
    fun forDialog(): CardScope {
        if (beside != null) return this
        // A dialog leaves its section even in a context with no page theme provider.
        val page = build.pageTheme?.invoke() ?: return if (inGridSection) copy() else this
        return copy(theme = page, cardVars = emptyMap()).withFontFamily(VitroFonts.familyFor(page))
    }

    /** This scope for a card inside this one: the custom properties in force for it ([vars]) and its [layout]. */
    fun forChild(vars: Map<String, String>, layout: String?): CardScope = copy(cardVars = vars, cardLayout = layout).alike()
}

/**
 * Home Assistant's sidebar as it is now. [open]: whether it's open beside the view, which layout-card's default column count
 * depends on. [dock]: Home Assistant's `dockedSidebar`, `docked`, `auto` (the rail) or `always_hidden`; layout-card shows
 * cards by it.
 */
class SidebarNow(val open: () -> Boolean = { false }, val dock: () -> String = { "docked" })
