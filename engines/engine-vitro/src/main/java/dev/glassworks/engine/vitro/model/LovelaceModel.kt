/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.MasonrySize
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.compat.AttributeValues
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.CardVerdict
import dev.glassworks.engine.vitro.compat.NamedIcons
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.scripts.ScriptCards
import dev.glassworks.engine.vitro.theme.CssMedia
import org.json.JSONArray
import org.json.JSONObject

/** Rendering tier assigned by [CardRouter] for each Lovelace card. */
enum class CardTier {
    /** Built-in Home Assistant card rendered natively in Kotlin/Canvas (zero JS). */
    NATIVE_CORE,
    /** Popular HACS custom card rendered natively via a built-in fast-path adapter. */
    NATIVE_HACS,
    /** Arbitrary unrecognized custom card routed to a stripped Micro-Web Island. */
    WEB_ISLAND,
}

data class DashboardSummary(
    val urlPath: String,
    val title: String,
    val icon: String? = null,
    val requireAdmin: Boolean = false,
)

data class LovelaceResource(
    val url: String,
    val type: String, // "module", "js", "css"
)

/**
 * The dashboard's Lovelace resources as Home Assistant's connection lists them, with what it learned about that Home
 * Assistant alongside: [bubbleModules] is true when Bubble Card modules may restyle every Bubble card there
 * ([dev.glassworks.engine.vitro.data.BubbleModules]), so Vitro can't draw one as Bubble does. A plain list (tests, the
 * offline checker) knows of no modules.
 */
class LovelaceResourceList(
    private val items: List<LovelaceResource>,
    val bubbleModules: Boolean,
    val extraModules: List<String> = emptyList(),
) : List<LovelaceResource> by items {
    // A List like any other: equal to a list of the same resources, and hashed as one. Whoever needs [bubbleModules]
    // compares it on its own (VitroView.resourcesList).
    override fun equals(other: Any?): Boolean = other is List<*> && items == other
    override fun hashCode(): Int = items.hashCode()
    override fun toString(): String = "$items (bubbleModules=$bubbleModules)"
}

data class DashboardConfig(
    val title: String?,
    val views: List<ViewConfig>,
    /**
     * The config as Home Assistant sent it (its JSON text), or null when it wasn't parsed from one. Two configs with
     * the same source draw the same dashboard: a reconnect or `lovelace_updated` that brings it again rebuilds nothing.
     */
    val source: String? = null,
    /** Saved as a `strategy:`: HA's frontend generates the views, so the config has none ([WebFallback]). */
    val strategy: Boolean = false,
    /**
     * The config's JSON text as Home Assistant sent it, when that differs from [source] (button-card templates merged
     * in); null when it is [source]. What the warm start keeps on disk ([sentText]).
     */
    val asSent: String? = null,
    val namedViewsOnly: Boolean = false,
    /** Carried beside the JSON and never serialized. Disk reads get the access that selected the file. */
    val homeAccess: HomeAccess? = null,
    /** Stable non-translated identity for generated pathless panels (e.g. "security", "light", "default"). */
    val strategyPanel: String? = null,
    /** Carried beside generated panel configs for [dev.glassworks.engine.vitro.ui.DashboardShelf] invalidation; never serialized. */
    internal val strategyToken: dev.glassworks.engine.vitro.data.StrategyToken? = null,
) {
    /** The config's JSON text as Home Assistant sent it, or null when it wasn't parsed from one. */
    val sentText: String? get() = asSent ?: source

    /**
     * HA's hui-root takes the first matching path or index. Energy accepts only named paths.
     * The renderer and the compat warm-up both default to the first view.
     */
    fun viewIndex(path: String?): Int {
        if (views.isEmpty() || path.isNullOrBlank()) return 0
        val index = if (namedViewsOnly) Double.NaN else HaFormat.jsNumberOrNaN(path)
        return views.indices.firstOrNull { views[it].path == path || it.toDouble() == index } ?: 0
    }

    /**
     * [viewIndex] for the signed-in user [userId] (null: not known): with no path HA's `hui-root` opens the first view
     * [ViewConfig.visibleTo] them (`views.findIndex(_isVisible)`), not the first one. A path opens its view, hidden or not.
     */
    fun viewIndex(path: String?, userId: String?): Int {
        if (views.isEmpty()) return 0
        if (path.isNullOrBlank()) return views.indexOfFirst { it.visibleTo(userId) }.coerceAtLeast(0)
        return viewIndex(path)
    }
}

data class ViewConfig(
    val index: Int,
    val title: String, // the config's, empty without one, as a subview's header is then ([tab] has its own words)
    val path: String?,
    val icon: String?,
    val type: String, // "masonry", "sections", "panel", "sidebar"
    val theme: String?,
    val background: String?,
    val maxColumns: Int,
    val sections: List<SectionConfig>,
    val cards: List<CardConfig>,
    val badges: List<CardConfig>,
    val subview: Boolean = false,
    val backPath: String? = null,
    /** Saved as a `strategy:`: HA's frontend generates the cards, so the config has none ([WebFallback]). */
    val strategy: Boolean = false,
    /** The view's config, including the dashboard background when the view inherits it. */
    val raw: JSONObject = JSONObject(),
    /** A sections view's `sidebar` ([ViewSidebar]), or null. */
    val sidebar: ViewSidebar? = null,
    /** A sections view's `header` ([ViewHeader]): its card, and how it and the badges are laid out. */
    val header: ViewHeader = ViewHeader.NONE,
    /** A sections view's `footer` ([ViewFooter]): its sticky bottom card and max width. */
    val footer: ViewFooter = ViewFooter.NONE,
    /** Object-form `background` (`{ image, size, alignment, repeat, opacity, attachment }`, #3360), or null. */
    val backgroundObject: JSONObject? = null,
) {
    /** Whether a card in it has an `@media` ([dev.glassworks.engine.vitro.ui.ViewMedia]): asked once per config, so a view without one pays nothing more. */
    internal val asksMedia: Boolean by lazy { (CardRouter.viewRoots(this).map { it.card } + badges).any { CssMedia.asks(it.raw) } }

    /** hui-sections-view shows imported top-level cards only in edit mode, even when the grid is empty. */
    val isSectionsLayout: Boolean get() = type == "sections"

    /** The view's sections, then its sidebar's: every section it draws. */
    val allSections: List<SectionConfig> get() = sections + sidebar?.sections.orEmpty()

    /** A layout-card view (`type: custom:masonry-layout`, ...): the layout's name without `custom:`, else null. */
    val layoutCardType: String? get() = type.takeIf { it in LAYOUT_CARD_VIEW_TYPES }?.removePrefix("custom:")

    /** Why this view goes to HA's own frontend instead of being drawn ([WebFallback.viewReason]), or null. */
    internal val webFallback: WebFallback.Decision? get() = ownFallback ?: if (ScriptCards.givenUp == 0) null else scriptFallback()
    private val ownFallback by lazy { WebFallback.viewDecision(this) }
    @Volatile private var scriptsGivenUp: Pair<Int, WebFallback.Decision?>? = null

    /** The same once more since a card's scripts turned out to need a browser, which one in a picture can't have for itself. */
    private fun scriptFallback(): WebFallback.Decision? {
        val n = ScriptCards.givenUp
        return (scriptsGivenUp?.takeIf { it.first == n } ?: (n to WebFallback.viewDecision(this)).also { scriptsGivenUp = it }).second
    }
    val webFallbackReason: String? get() = webFallback?.reason

    /** Its layout-card grids whose route the window and the theme decide ([layoutGridsOf]). */
    internal val layoutGrids: List<LayoutGrid> by lazy { layoutGridsOf(this) }

    /** Its Bubble Card pop-ups by hash ([BubblePopUps.of]): a tap asks for them several times, and their cards are parsed here once (#3596). */
    internal val popUps: Map<String, BubblePopUp> by lazy { CardRouter.viewRoots(this).flatMap { BubblePopUps.of(it.card, inGridSection = it.section != null) }.associateBy { it.hash } }

    /**
     * True when a card the view builds is (or holds) `custom:auto-entities`, whose matches are checked at run time
     * ([WebFallback.matchedRowsReason]).
     */
    internal val hasAutoEntities: Boolean by lazy {
        fun walk(c: CardConfig): Boolean =
            c.type == "custom:auto-entities" || CardRouter.producedCards(c, perEntity = false).any { walk(it.value) }
        CardRouter.viewRoots(this).any { walk(it.card) }
    }

    @Volatile private var iconsNamed: Pair<IslandScripts, Set<String>>? = null

    /** The icons of other sets than MDI its native cards name themselves, by their keys (`phu:ard`): see [NamedIcons]. Kept for the last [scripts]. */
    internal fun namedIcons(scripts: IslandScripts): Set<String> =
        (iconsNamed?.takeIf { it.first == scripts } ?: (scripts to NamedIcons.of(this, scripts)).also { iconsNamed = it }).second

    /** The entities' attributes its cards show, whose values are checked at run time ([AttributeValues]). */
    internal val shownAttributes: List<AttributeValues.Shown> by lazy { AttributeValues.shownIn(this) }

    /** Paths through auto-entities are candidates only. Check the rows it actually produced before falling back. */
    internal val iconColors by lazy { IconColorPaths(this) }

    /**
     * [CardRouter.referencedEntities] and [CardRouter.followsAllEntities], each worked out once: a view's config never
     * changes (a new config is a new ViewConfig), and opening a view asks for both several times (its first build's
     * wait, the page's subscription, the build's report), on the main thread and the socket's.
     */
    internal val referencedEntities: Set<String> by lazy { CardRouter.scanReferencedEntities(this) }
    internal val followsAllEntities: Boolean by lazy { CardRouter.scanFollowsAllEntities(this) }

    /** How many times this config has been walked for those two (tests): once each. */
    internal val scans = java.util.concurrent.atomic.AtomicInteger()

    /**
     * What HA's `hui-root` puts in this view's tab (frontend 20261125.1): a view with an icon shows the icon alone, or
     * the icon and its title when the view sets `show_icon_and_title` and has a title; a view with no icon shows its
     * title, or [unnamed] (HA's "Unnamed view") when it has none.
     */
    fun tab(unnamed: () -> String): ViewTab {
        val title = title.ifEmpty { null }
        val both = icon != null && title != null && truthy(raw.opt("show_icon_and_title"))
        return when {
            both -> ViewTab(icon, title, title)
            icon != null -> ViewTab(icon, null, title)
            else -> ViewTab(null, title ?: unnamed(), title)
        }
    }

    /**
     * HA's `hui-root` `_isVisible` (outside edit mode): a view with no `visible`, `visible: true`, or a list of
     * `{user: id}` that holds [userId]. Which view a dashboard opens on reads it ([DashboardConfig.viewIndex]).
     */
    fun visibleTo(userId: String?): Boolean {
        if (!raw.has("visible")) return true
        return when (val v = raw.opt("visible")) {
            true -> true
            is JSONArray -> listedFor(v, userId)
            else -> false
        }
    }

    /**
     * HA's `hui-root` `_isTabHiddenForUser`: `visible: false`, or a list of `{user: id}` without [userId]. Such a
     * view, as a subview, has no tab unless it's the view on screen.
     */
    fun tabHiddenFor(userId: String?): Boolean = hidden || hiddenFromUser(userId)

    /** Hidden from everyone's tab bar (`visible: false`), not restricted by a per-user list. */
    val hidden: Boolean get() = raw.opt("visible") == false

    /** Hidden specifically from [userId] by a per-user `visible` list (`visible: [{user: ...}]` without [userId]). */
    fun hiddenFromUser(userId: String?): Boolean = (raw.opt("visible") as? JSONArray)?.let { !listedFor(it, userId) } == true

    /**
     * `visible.some((e) => e.user === hass.user?.id)`, strictly: an entry with no `user` matches only when no user is
     * known (`undefined === undefined`), and a `user: null` never does.
     */
    private fun listedFor(list: JSONArray, userId: String?): Boolean = (0 until list.length()).any { i ->
        val entry = list.opt(i)
        val user: Any? = if (entry is JSONObject && entry.has("user")) entry.opt("user") else null
        if (userId == null) user == null else user == userId
    }
}

/**
 * A view's tab ([ViewConfig.tab]): its [icon], its [text] (null: the icon alone, HA's `icon-only` tab), and its
 * [label], HA's `aria-label` and the icon's tooltip (the view's own title, null when it has none).
 */
data class ViewTab(val icon: String?, val text: String?, val label: String?)

/** JavaScript's truthiness, for a config value HA tests with `&&` (`show_icon_and_title`). */
internal fun truthy(v: Any?): Boolean = when (v) {
    null, JSONObject.NULL, false -> false
    is Number -> v.toDouble().let { it != 0.0 && !it.isNaN() }
    is String -> v.isNotEmpty()
    else -> true
}

/** The view types layout-card registers (`masonry-layout`, ...), as a view's `type`. */
val LAYOUT_CARD_VIEW_TYPES: Set<String> =
    setOf("custom:masonry-layout", "custom:horizontal-layout", "custom:vertical-layout", "custom:grid-layout")

/** The view types Vitro lays out natively: HA's own masonry, panel, sidebar and sections, and layout-card's. */
val NATIVE_VIEW_TYPES: Set<String> = setOf("masonry", "panel", "sidebar", "sections") + LAYOUT_CARD_VIEW_TYPES

data class ActionConfig(
    val action: String, // "assist", "toggle", "more-info", "navigate", "call-service", "perform-action", "url", "none"
    val navigationPath: String? = null,
    val service: String? = null,
    val serviceData: JSONObject? = null,
    val target: JSONObject? = null,
    val urlPath: String? = null,
    /** HA's `confirmation:` ([ActionConfirmation]), or null when the action runs straight away. */
    val confirmation: ActionConfirmation? = null,
    /** A `more-info` action's own `entity`, which HA's `handleAction` opens before the card's. */
    val entity: String? = null,
    /** A `navigate` action's `navigation_replace`: HA's `navigate(path, {replace: true})`, no step in the history. */
    val replace: Boolean = false,
    /** A `fire-dom-event`'s `home_panel.type`, the Home panel's own event ([HomeDashboardStrategy.eventPath]), or null. */
    val homePanelEvent: String? = null,
    /** Its `home_panel.device_id`, the device an `assign_area` is about. */
    val homePanelDevice: String? = null,
    /** `handle-action.ts` opens Assist silently on the last used pipeline unless the action says otherwise. */
    val startListening: Boolean = false,
    val pipelineId: String = "last_used",
) {
    companion object {
        /**
         * HA's `DOMAINS_TOGGLE` (`common/const.ts`): the domains a card's default tap toggles. Every other domain opens
         * More Info, a lock, a cover, a script or a siren included: HA never actuates them on a tap nobody configured.
         * (Which service a `toggle` calls is [dev.glassworks.engine.vitro.ui.CardSurface.toggleEntity]'s business.)
         */
        val DOMAINS_TOGGLE: Set<String> = setOf("fan", "input_boolean", "light", "switch", "group", "automation", "humidifier", "valve")

        /**
         * The default `tap_action` of HA's button card, button row and picture-glance toggle icons: `toggle` for an
         * entity in [DOMAINS_TOGGLE], `more-info` otherwise (and with no entity).
         */
        fun defaultTap(entityId: String?): String =
            if (entityId != null && entityId.substringBefore('.') in DOMAINS_TOGGLE) "toggle" else "more-info"

        /**
         * Reads HA's `confirmation` as `handleAction` does: any truthy value asks (`true`, a non-empty string, a
         * number but 0, an object or a list), and only an object carries its own words and exemptions.
         */
        fun parseConfirmation(raw: JSONObject): ActionConfirmation? {
            return when (val c = raw.opt("confirmation")) {
                null, JSONObject.NULL -> null
                is Boolean -> if (c) ActionConfirmation() else null
                is String -> if (c.isNotEmpty()) ActionConfirmation() else null
                is Number -> if (c.toDouble() != 0.0 && !c.toDouble().isNaN()) ActionConfirmation() else null
                is JSONObject -> ActionConfirmation(
                    text = c.stringOrNull("text"),
                    title = c.stringOrNull("title"),
                    dismissText = c.stringOrNull("dismiss_text"),
                    confirmText = c.stringOrNull("confirm_text"),
                    exemptions = c.optJSONArray("exemptions")?.let { list ->
                        (0 until list.length()).map { i -> (list.opt(i) as? JSONObject)?.stringOrNull("user") }
                    },
                )
                else -> ActionConfirmation()
            }
        }

        /** [key] as JS reads it for a truthy check: a non-empty string, else null. */
        private fun JSONObject.stringOrNull(key: String): String? = (opt(key) as? String)?.takeIf { it.isNotEmpty() }

        /**
         * [raw]'s [key] as a double tap HA binds (`hasAction`): any config but `action: none`, one without an `action`
         * too, which runs nothing but still makes a tap wait for a second one. Null with none.
         */
        fun doubleTap(raw: JSONObject?, key: String = "double_tap_action"): ActionConfig? {
            val o = raw?.actionOf(key) ?: return null
            if (o.opt("action") == "none") return null
            return parse(o, "none")
        }

        /** [raw] ([actionOf]), or [defaultAction] without one. A map with no `action` is "": HA runs nothing for it. */
        fun parse(raw: JSONObject?, defaultAction: String = "more-info"): ActionConfig {
            if (raw == null) return ActionConfig(defaultAction)
            // `perform_action || service`, `if (navigation_path)`, `if (url_path)`: a key left empty (JSON null) is none,
            // never the text "null" (#1659).
            val service = raw.text("perform_action") ?: raw.text("service")
            val data = raw.optJSONObject("data") ?: raw.optJSONObject("service_data")
            return ActionConfig(
                action = raw.text("action").orEmpty(),
                navigationPath = raw.text("navigation_path"),
                service = service,
                serviceData = data,
                target = raw.optJSONObject("target"),
                urlPath = raw.text("url_path"),
                confirmation = parseConfirmation(raw),
                entity = (raw.opt("entity") as? String)?.trim()?.ifEmpty { null },
                replace = raw.optBoolean("navigation_replace", false),
                homePanelEvent = raw.optJSONObject("home_panel")?.text("type"),
                homePanelDevice = raw.optJSONObject("home_panel")?.text("device_id"),
                startListening = raw.optBoolean("start_listening", false),
                pipelineId = raw.text("pipeline_id") ?: "last_used",
            )
        }
    }
}

data class CardConfig(
    val type: String,
    val raw: JSONObject,
    /** Its `theme:`; none on a card that takes none in HA ([NativeOptions.themedCards]). */
    val theme: String? = if (type in NativeOptions.themedCards) raw.text("theme") else null,
    val visibility: List<VisibilityCondition> = visibilityOf(raw),
    val childCards: List<CardConfig> = emptyList(),
    val source: JSONObject = raw, // the dashboard's own map, with the keys nothing reads: what card-mod calls `config`
    /** True when the enclosing dashboard sets `button_card_templates_url` (Vitro doesn't load external template files). */
    val hasButtonCardTemplatesUrl: Boolean = false,
) {
    val entity: String? get() = raw.text("entity")
    val title: String? get() = raw.text("title")
    val icon: String? get() = raw.text("icon")

    /**
     * A `conditional` card's `conditions`, which show or hide it; none for any other card, whose `conditions` aren't
     * about its own visibility (an entity-filter's are aimed at each of its rows). None either for one whose config HA
     * refuses: its error card is there whatever they say, and only the card's `visibility` hides it.
     */
    fun conditionalConditions(): List<VisibilityCondition> =
        if (type == "conditional" && HaConfigErrors.of(this) == null) VisibilityCondition.parseList(raw.optJSONArray("conditions")) else emptyList()

    /**
     * The card's `name` for its [entity], whose state is [s], as HA's `formatEntityName` gives it: text as it is, HA's
     * name-picker form (`{type: device}`, `[{type: area}, {type: entity}]`) as HA joins it ([HaEntityName]). An empty
     * one (`name: ""`, `name: []`) is `""`, which HA draws as no name at all; a card whose HA source falls back on an
     * empty name (`name || …`) does so itself. Null when the card sets no name, so the card draws its default. Read
     * it when drawing: the registries it names may land after the dashboard does.
     */
    fun name(s: EntityState?): String? = nameFor(entity, s)

    /** [name] for [entityId] (a card whose name isn't about its `entity`, or one that names another), state [s]. */
    fun nameFor(entityId: String?, s: EntityState?): String? = HaEntityName.format(raw.opt("name"), entityId, s?.friendlyName)

    private val compatHolder = lazy { CardCompat.check(this) }

    /**
     * Whether Vitro draws this card natively or sends it to a web island, and why ([CardCompat]). Decided once,
     * the first time it's asked after the dashboard is parsed, and never per frame. Only a card whose scripts turned out to need a
     * browser changes its mind ([ScriptCards]).
     */
    val compat: CardVerdict get() = ScriptCards.verdict(this) ?: compatHolder.value

    /** Whether [compat] has been computed, without computing it (the warm-up's test reads it). */
    internal val compatComputed: Boolean get() = compatHolder.isInitialized()

    /**
     * Whether this card goes to an island ([CardVerdict.inIsland]). A card [CardCompat.staysNative] says can only be
     * native is answered without the full check, which then runs only when a report asks for its notes.
     */
    fun inIsland(scripts: IslandScripts = IslandScripts.ANY): Boolean =
        !drawsNothing && !nativeOnly && compat.inIsland(scripts)

    /** A pop-up, closed until its link opens it, or an old one's stack ([BubblePopUps.drawsNothing]): no place in its view. */
    internal val drawsNothing: Boolean by lazy { BubblePopUps.drawsNothing(this) }

    /** [CardCompat.staysNative] for this card, decided once like [compat] (it walks the cards it produces). */
    internal val nativeOnly: Boolean by lazy { CardCompat.staysNative(this) }

    /**
     * The options and values in this card's config its native renderer doesn't draw as HA does ([NativeOptions]),
     * decided once: empty when it draws all of them.
     */
    val unsupportedOptions: List<String> by lazy { NativeOptions.cardReasons(type, raw) }

    fun entities(): List<EntityRowConfig> {
        val arr = raw.optJSONArray("entities") ?: return emptyList()
        val out = ArrayList<EntityRowConfig>(arr.length())
        for (i in 0 until arr.length()) EntityRowConfig.parse(if (type == "glance") EntityRowConfig.untyped(arr.opt(i)) else arr.opt(i))?.let { out += it }
        return out
    }

    fun gridColumns(): Int = raw.optInt("columns", 3).coerceAtLeast(1)
    fun gridOptionsColumns(): Int? = raw.optJSONObject("grid_options")?.let { g ->
        if (g.has("columns") && !g.isNull("columns")) g.optInt("columns", 0).takeIf { it > 0 } else null
    }
}

/** Classifies cards into Native Core, Native HACS Fast-Paths, or Micro-Web Islands. */
object CardRouter {
    /** Built-in cards with a native renderer; defined in [VitroSupport.CORE_CARD_TYPES]. */
    val NATIVE_CORE_TYPES: Set<String> get() = VitroSupport.CORE_CARD_TYPES

    /** The cards whose setConfig calls HA's createHeaderFooterElement (hui-entities-, -entity- and -statistic-card.ts), and for which keys. */
    private val HEADER_FOOTER_KEYS = mapOf("entities" to listOf("header", "footer"), "entity" to listOf("footer"), "statistic" to listOf("footer"))
    /** Keys besides `entity` / `entities` where core cards name an entity id. */
    private val EXTRA_ENTITY_KEYS = listOf("temperature_entity", "humidity_entity", "camera_image", "image_entity")

    /** HACS cards with a native fast path; defined in [VitroSupport.HACS_CARD_TYPES]. */
    val NATIVE_HACS_TYPES: Set<String> get() = VitroSupport.HACS_CARD_TYPES

    /**
     * Cards that only lay out the cards in their `cards:` list. [tierCounts] counts what is inside them, not the
     * container, so a Tier 3 card inside a `stack-in-card` still shows up as an island.
     */
    val CONTAINER_TYPES = setOf(
        "grid", "horizontal-stack", "vertical-stack", "conditional",
        "custom:stack-in-card", "custom:vertical-stack-in-card", "custom:layout-card", "custom:swipe-card", "custom:mod-card",
    )

    /**
     * Cards that pick their entities at runtime from the whole state machine (`auto-entities` filters, and a home
     * summary, which counts entities across the home from HA's registries). HA's `updates` card counts every update
     * entity too, but asks HA for those of the registry itself, an administrator's only (AdminCountCardView): a hidden
     * one follows nothing.
     */
    private val FOLLOWS_ALL_TYPES = setOf("custom:auto-entities", "home-summary")

    /**
     * The card's tier. A card of a native type still goes to an island when something in its config is outside
     * [VitroSupport] ([CardConfig.compat]). A type HA has no card for is Vitro's error card, never an island.
     */
    fun tier(card: CardConfig, scripts: IslandScripts = IslandScripts.ANY): CardTier = when {
        card.inIsland(scripts) -> CardTier.WEB_ISLAND
        card.type in NATIVE_CORE_TYPES || VitroSupport.isUnknownBuiltIn(card.type) -> CardTier.NATIVE_CORE
        card.type in NATIVE_HACS_TYPES -> CardTier.NATIVE_HACS
        else -> CardTier.WEB_ISLAND
    }

    /** Counts how many cards in [view] fall into each [CardTier] (flattening layout containers). [web]: ones the theme makes web cards. */
    fun tierCounts(view: ViewConfig, scripts: IslandScripts = IslandScripts.ANY, web: List<CardConfig> = emptyList()): Map<CardTier, Int> {
        val counts = linkedMapOf(
            CardTier.NATIVE_CORE to 0,
            CardTier.NATIVE_HACS to 0,
            CardTier.WEB_ISLAND to 0,
        )
        fun walk(c: CardConfig) {
            if (c.childCards.isNotEmpty() && c.type in CONTAINER_TYPES && !c.inIsland(scripts) && web.none { it === c }) {
                builtChildren(c).forEach { walk(it.value) }
            } else {
                val t = if (web.any { it === c }) CardTier.WEB_ISLAND else tier(c, scripts)
                counts[t] = (counts[t] ?: 0) + 1
            }
        }
        viewRoots(view).forEach { walk(it.card) }
        return counts
    }

    /**
     * The children a container builds, with their index in its `cards:`. A vertical layout-card consumes its
     * `custom:layout-break` markers instead of building them ([dev.glassworks.engine.vitro.cards.LayoutCardView]),
     * and `custom:vertical-stack-in-card` builds `divider` items as `hui-divider-row` rather than standalone cards.
     */
    fun builtChildren(card: CardConfig): List<IndexedValue<CardConfig>> {
        val all = card.childCards.withIndex().toList()
        if (card.type == "custom:vertical-stack-in-card") return all.filter { it.value.type != DIVIDER_ROW }
        if (card.type != "custom:layout-card") return all
        val layout = (card.raw.text("layout_type") ?: "masonry-layout").removePrefix("custom:")
        return if (layout == "vertical-layout" || layout == "vertical") all.filter { it.value.type != LAYOUT_BREAK } else all
    }

    const val LAYOUT_BREAK = "custom:layout-break"
    const val DIVIDER_ROW = "divider"

    /**
     * Every card [card]'s config produces, one level down, each with an index for report paths: a container's or a
     * conditional's cards ([builtChildren]), and auto-entities' `card:` (an `entities` card by default) as
     * `AutoEntitiesCardView` builds it. An explicit inner list wins. Otherwise, under `card_param: cards`,
     * the field holds one card per top-level `entities:` entry and include rule's `options` (a
     * `tile` by default), so the inner card's own verdict sees them. With [perEntity] those generated cards are listed
     * here too, for routing. The report leaves [perEntity] off and doesn't walk into the inner card's generated
     * cards ([generatesCards]), because which of them exist depends on live states.
     */
    fun producedCards(card: CardConfig, perEntity: Boolean = true): List<IndexedValue<CardConfig>> {
        val out = builtChildren(card).toMutableList()
        if (card.type == "entity-filter") {
            out += IndexedValue(out.size, EntityFilterConfig.innerCard(card))
            return out
        }
        if (card.type != "custom:auto-entities") return out
        val inner = card.raw.optJSONObject("card")?.let { JSONObject(it.toString()) } ?: JSONObject()
        if (!inner.has("type")) inner.put("type", "entities")
        val generated = if (generatesCards(card)) generatedCards(card) else null
        if (generated != null) inner.put("cards", JSONArray().apply { generated.forEach { put(JSONObject(it.toString())) } })
        out += IndexedValue(out.size, LovelaceParser.parseCard(inner))
        if (perEntity) generated?.forEach { out += IndexedValue(out.size, LovelaceParser.parseCard(it)) }
        return out
    }

    /** True when [card] is auto-entities building one card per entity: its inner card's cards are all generated. */
    fun generatesCards(card: CardConfig): Boolean =
        card.type == "custom:auto-entities" && AutoEntitiesConfig.generatedParam(card.raw) == "cards"

    /** The cards auto-entities builds per entity, one per `entities:` entry and include rule (no entity filled in). */
    private fun generatedCards(card: CardConfig): List<JSONObject> {
        val templates = ArrayList<JSONObject>()
        card.raw.optJSONArray("entities")?.let { arr ->
            for (i in 0 until arr.length()) {
                when (val e = arr.opt(i)) {
                    is String -> templates += JSONObject()
                    is JSONObject -> templates += JSONObject(e.toString()).apply { remove("entity") }
                }
            }
        }
        card.raw.optJSONObject("filter")?.optJSONArray("include")?.let { rules ->
            for (i in 0 until rules.length()) templates += rules.optJSONObject(i)?.optJSONObject("options")?.let { JSONObject(it.toString()) } ?: JSONObject()
        }
        templates.forEach { if (!it.has("type")) it.put("type", "tile") }
        return templates
    }

    /** One top-level card `VitroView` builds: its section (a sidebar's counted in it), index, and [Place] in the view. */
    data class ViewRoot(val section: Int?, val index: Int, val card: CardConfig, val place: Place = Place.MAIN)

    /** A sections view's parts: its grid (and any other view's cards), its sidebar, its header, its footer. */
    enum class Place { MAIN, SIDEBAR, HEADER, FOOTER }

    /**
     * The top-level cards `VitroView` builds for [view], the same choice its `buildViewTree` makes: a panel view's
     * first card, a sections view's section cards, or else the view's own cards (masonry).
     */
    fun viewRoots(view: ViewConfig): List<ViewRoot> = when {
        view.type == "panel" -> listOfNotNull(view.cards.firstOrNull()?.let { ViewRoot(null, 0, it) })
        // The grid's sections, then the sidebar's (each numbered within its part), then the header's and footer's cards.
        view.isSectionsLayout ->
            view.sections.flatMapIndexed { s, section -> section.cards.mapIndexed { i, c -> ViewRoot(s, i, c) } } +
                view.sidebar?.sections.orEmpty().flatMapIndexed { s, section -> section.cards.mapIndexed { i, c -> ViewRoot(s, i, c, Place.SIDEBAR) } } +
                listOfNotNull(view.header.card?.let { ViewRoot(null, 0, it, Place.HEADER) }) +
                listOfNotNull(view.footer.card?.let { ViewRoot(null, 0, it, Place.FOOTER) })
        // A vertical layout-card view consumes its `custom:layout-break` markers, as the card does.
        view.layoutCardType == "vertical-layout" -> view.cards.withIndex().filter { it.value.type != LAYOUT_BREAK }.map { ViewRoot(null, it.index, it.value) }
        // Masonry, sidebar and the other layout-card views: the view's own cards.
        else -> view.cards.mapIndexed { i, c -> ViewRoot(null, i, c) }
    }

    /**
     * True when a card in [view] chooses its entities at runtime (`custom:auto-entities`), so the view must follow
     * every entity rather than only the ones [referencedEntities] names. Walked once per view
     * ([ViewConfig.followsAllEntities]).
     */
    fun followsAllEntities(view: ViewConfig): Boolean = view.followsAllEntities

    internal fun scanFollowsAllEntities(view: ViewConfig): Boolean {
        view.scans.incrementAndGet()
        // An area card's sensors, alerts, controls and camera are its area's entities, known only from HA's registries.
        // A shopping list card without an entity shows the first to-do list it finds.
        fun walk(c: CardConfig): Boolean = c.type in FOLLOWS_ALL_TYPES || BubblePopUps.ownCards(c).any(::walk) ||
            (c.type == "shopping-list" && c.entity == null) ||
            (c.type == "area" && AreaCardConfig.readsAreaEntities(c.raw)) ||
            (c.type.startsWith("custom:") && c.raw.optJSONObject("card")?.optString("type") in FOLLOWS_ALL_TYPES) ||
            producedCards(c, perEntity = false).any { walk(it.value) }
        return view.allSections.any { s -> s.cards.any(::walk) } || view.cards.any(::walk) || view.header.card?.let(::walk) == true || view.footer.card?.let(::walk) == true
    }

    /**
     * `^[a-z][a-z0-9_]*\.[a-z0-9_]+$`, checked by hand: the deep scan below tests every string of a custom card's
     * config (long templates included), and a pattern match per string cost a slow panel about 0.1 s per view.
     */
    internal fun isEntityId(v: String): Boolean {
        if (v.isEmpty() || v[0] !in 'a'..'z') return false
        val dot = v.indexOf('.')
        if (dot < 1 || dot == v.length - 1) return false
        for (i in v.indices) {
            if (i == dot) continue
            val c = v[i]
            if (c !in 'a'..'z' && c !in '0'..'9' && c != '_') return false
        }
        return true
    }

    private fun addMediaImageEntity(raw: Any?, out: MutableSet<String>) {
        val ref = when (raw) {
            is String -> raw.trim()
            is JSONObject -> raw.text("media_content_id")?.trim()
            else -> null
        } ?: return
        if (ref.startsWith("media-source://image/image.")) {
            val eid = ref.substring(21)
            if (isEntityId(eid)) out += eid
        }
    }

    private fun scanElements(arr: JSONArray?, out: MutableSet<String>) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val el = arr.optJSONObject(i) ?: continue
            for (key in ELEMENT_ENTITY_KEYS) (el.opt(key) as? String)?.takeIf { isEntityId(it) }?.let { out += it }
            addMediaImageEntity(el.opt("image"), out)
            addMediaImageEntity(el.opt("dark_mode_image"), out)
            el.stateImages().forEach { addMediaImageEntity(it, out) }
            VisibilityCondition.parseList(el.optJSONArray("conditions")).forEach { it.referencedEntities(out) }
            scanElements(el.optJSONArray("elements"), out)
        }
    }

    /** hui-image-element.ts reads all three; the first an element has is also the one its More Info opens (handle-action.ts). */
    private val ELEMENT_ENTITY_KEYS = listOf("entity", "camera_image", "image_entity")

    /**
     * Every `entity_id` referenced anywhere in [view]: the view's own, which its first build waits for, and with every
     * other view's the dashboard's `subscribe_entities` (VitroEngine's dashboardEntities). Walked once per view
     * ([ViewConfig.referencedEntities]).
     */
    fun referencedEntities(view: ViewConfig): Set<String> = view.referencedEntities

    /** Every entity [config]'s views and subviews reference ([referencedEntities]), or null once there are more than [max]. */
    fun dashboardEntities(config: DashboardConfig, max: Int): Set<String>? {
        val out = LinkedHashSet<String>()
        for (v in config.views) {
            out += referencedEntities(v)
            if (out.size > max) return null
        }
        return out
    }

    /**
     * The walk behind [referencedEntities]. The `entity` of a card in [primaryOf] (compared by identity) isn't counted: what's left
     * is every other use of an entity in [view], in those cards too.
     */
    internal fun scanReferencedEntities(view: ViewConfig, primaryOf: Set<CardConfig> = emptySet()): Set<String> {
        view.scans.incrementAndGet()
        val out = LinkedHashSet<String>()
        view.backgroundObject?.let { bg -> addMediaImageEntity(bg.opt("image"), out) }
        fun scanJson(v: Any?) = ConfigEntities.scan(v, out)
        fun walkCard(c: CardConfig) {
            if (c !in primaryOf) c.entity?.let { out += it }
            c.entities().forEach { it.referencedEntities(out) }
            ConfigEntities.actionTargets(c.raw, out)
            addMediaImageEntity(c.raw.opt("image"), out)
            c.raw.stateImages().forEach { addMediaImageEntity(it, out) }
            // An entities card's `header` and `footer`, an entity or statistic card's `footer`: a graph's entity and
            // the buttons' chips'. Their actions' entities are the card's own above.
            for (key in HEADER_FOOTER_KEYS[c.type].orEmpty()) {
                val hf = c.raw.optJSONObject(key) ?: continue
                if (hf.optString("type") == "graph") hf.optString("entity", "").trim().takeIf { isEntityId(it) }?.let { out += it }
                if (hf.optString("type") != "buttons") continue
                val arr = hf.optJSONArray("entities") ?: continue
                for (i in 0 until arr.length()) {
                    when (val e = arr.opt(i)) {
                        is String -> e.trim().takeIf { isEntityId(it) }?.let { out += it }
                        is JSONObject -> e.optString("entity", "").trim().takeIf { isEntityId(it) }?.let { out += it }
                    }
                }
            }
            // A logbook card's `target` names its entities (one id or a list, each an id or `{entity}`).
            if (c.type == "logbook") c.raw.optJSONObject("target")?.opt("entity_id")?.let { ids ->
                val list = ids as? JSONArray ?: JSONArray().put(ids)
                for (i in 0 until list.length()) EntityRowConfig.parse(list.opt(i))?.takeIf { it.isEntity }?.let { out += it.entity }
            }
            c.visibility.forEach { it.referencedEntities(out) }
            VisibilityCondition.parseList(c.raw.optJSONArray("conditions")).forEach { it.referencedEntities(out) }
            if (c.type == "entity-filter") {
                out += EntityFilterConfig.watchedEntities(c.raw)
                walkCard(EntityFilterConfig.innerCard(c))
            }
            // Deep-scan custom cards (e.g. room arrays, sleep/outside/camera objects) so the entity
            // subscription captures every entity without knowing each card's schema.
            if (c.type.startsWith("custom:")) scanJson(c.raw)
            // Whatever its config says: weather-card's night icons, sunrise and sunset, and when horizon-card draws again.
            if (c.type == "custom:weather-card" || c.type == "custom:horizon-card") out += "sun.sun"
            // clock-weather-card's `sun_entity ?? 'sun.sun'`, as ClockWeatherCardModel reads it (one it names is scanned above).
            if (c.type == "custom:clock-weather-card" && (c.raw.opt("sun_entity") as? String).isNullOrEmpty()) out += "sun.sun"
            for (key in EXTRA_ENTITY_KEYS) {
                c.raw.optString(key, "").takeIf { isEntityId(it) }?.let { out += it }
            }
            scanBadges(c, out)
            // picture-elements: every overlay's entity, including those nested in `conditional` elements.
            scanElements(c.raw.optJSONArray("elements"), out)
            c.childCards.forEach(::walkCard)
            BubblePopUps.ownCards(c).forEach(::walkCard)
        }
        view.allSections.forEach { s ->
            s.visibility.forEach { it.referencedEntities(out) }
            s.cards.forEach(::walkCard)
        }
        view.sidebar?.visibility?.forEach { it.referencedEntities(out) }
        view.header.card?.let(::walkCard)
        view.footer.card?.let(::walkCard)
        view.cards.forEach(::walkCard)
        view.badges.forEach(::walkCard)
        for (b in view.badges) if (b.type == "entity-filter") out += EntityFilterConfig.watchedEntities(b.raw, badge = true)
        return out
    }
}

/** Parses Home Assistant's `lovelace/config` JSON payload into [DashboardConfig]. */
object LovelaceParser {
    fun parseDashboard(dashboard: JSONObject): DashboardConfig = parseDashboard(dashboard, null)

    /** Generated panels already encoded the dashboard to compare it with the last delivery. */
    internal fun parseDashboard(dashboard: JSONObject, encoded: String?): DashboardConfig {
        // button-card's dashboard templates are plain merges: done once here, for the native card and the island alike.
        val raw = dev.glassworks.engine.vitro.cards.ButtonCardTemplates.expandDashboard(dashboard)
        val hasTemplateUrls = dev.glassworks.engine.vitro.cards.ButtonCardTemplates.hasTemplateUrls(dashboard)
        val title = raw.text("title")
        val viewsArr = raw.optJSONArray("views") ?: JSONArray()
        val views = ArrayList<ViewConfig>(viewsArr.length())
        val background = raw.opt("background")?.takeIf(::jsTruthy)
        for (i in 0 until viewsArr.length()) {
            val v = viewsArr.optJSONObject(i) ?: continue
            // hui-root uses view.background || config.background. Fallback checks read the effective view too.
            // Copy only its top level so the saved dashboard and warm-start source stay unchanged.
            val effective = if (background == null || jsTruthy(v.opt("background"))) v else JSONObject().apply {
                for (key in v.keys()) put(key, v.get(key))
                put("background", background)
            }
            views += parseView(i, effective, hasTemplateUrls)
        }
        // Without templates, the text HA sent is the source itself: no second copy.
        val source = if (raw === dashboard) encoded ?: raw.toString() else raw.toString()
        return DashboardConfig(title, views, source, hasStrategy(raw), asSent = if (raw === dashboard) null else encoded ?: dashboard.toString())
    }

    fun parseView(index: Int, raw: JSONObject, hasTemplateUrls: Boolean = false): ViewConfig {
        val sectionsArr = raw.optJSONArray("sections")
        val sections = if (sectionsArr != null) {
            (0 until sectionsArr.length()).mapNotNull { sectionsArr.optJSONObject(it)?.let { s -> parseSection(s, hasTemplateUrls = hasTemplateUrls) } }
        } else {
            emptyList()
        }
        val cards = parseCards(raw.optJSONArray("cards"), hasTemplateUrls)
        val badges = parseBadges(raw.optJSONArray("badges"))
        val explicitType = raw.text("type")
        // HA's getViewType: `type`, else `panel: true`, else sections when the view has `sections`, else masonry when
        // it has `cards`, else (neither) an empty sections view.
        val inferredType = when {
            explicitType != null -> explicitType
            raw.optBoolean("panel", false) -> "panel"
            jsTruthy(raw.opt("sections")) -> "sections"
            jsTruthy(raw.opt("cards")) -> "masonry"
            else -> "sections"
        }
        val backgroundObj = raw.optJSONObject("background")
        return ViewConfig(
            index = index,
            title = raw.text("title").orEmpty(),
            path = raw.text("path"),
            icon = raw.text("icon"),
            type = inferredType,
            theme = raw.text("theme"),
            background = if (backgroundObj != null) null else raw.text("background"),
            maxColumns = raw.optInt("max_columns", 4).coerceAtLeast(1),
            sections = sections,
            cards = cards,
            badges = badges,
            subview = raw.optBoolean("subview", false),
            backPath = raw.text("back_path"),
            strategy = hasStrategy(raw),
            raw = raw,
            sidebar = ViewSidebar.parse(raw.optJSONObject("sidebar")) { parseSection(it, hasTemplateUrls = hasTemplateUrls) },
            header = ViewHeader.parse(raw.optJSONObject("header")) { parseCard(it, hasTemplateUrls = hasTemplateUrls) },
            footer = ViewFooter.parse(raw.optJSONObject("footer")) { parseCard(it, hasTemplateUrls = hasTemplateUrls) },
            backgroundObject = backgroundObj,
        )
    }

    /** HA's own test: a config with a `strategy` is generated from it, whatever else it holds. */
    private fun hasStrategy(raw: JSONObject): Boolean = raw.has("strategy") && !raw.isNull("strategy")

    // HA moves a title into a heading card and deletes it: the section draws no title of its own then.
    private fun parseSection(raw: JSONObject, titleCard: CardConfig? = sectionTitleCard(raw), hasTemplateUrls: Boolean = false): SectionConfig = SectionConfig(
        type = raw.text("type") ?: "grid",
        title = if (titleCard != null) null else raw.text("title"),
        columnSpan = raw.optInt("column_span", 1).coerceAtLeast(1),
        cards = titleCard?.let { listOf(it) + parseCards(raw.optJSONArray("cards"), hasTemplateUrls) } ?: parseCards(raw.optJSONArray("cards"), hasTemplateUrls),
        visibility = visibilityOf(raw),
        strategy = hasStrategy(raw),
        background = SectionBackground.parse(raw),
    )

    /**
     * HA's `normalizeSectionConfig` (data/lovelace/config/normalize.ts, 2026.12): a section's deprecated `title` becomes
     * a heading card ahead of its cards, `{type: heading, heading: title}`, in any section but a strategy one.
     */
    private fun sectionTitleCard(raw: JSONObject): CardConfig? {
        if (hasStrategy(raw)) return null
        val title = raw.opt("title")
        // JavaScript's truthiness: no title, null, "", 0 and false add nothing.
        val truthy = when (title) {
            null, JSONObject.NULL, false -> false
            is String -> title.isNotEmpty()
            is Number -> title.toDouble() != 0.0 && !title.toDouble().isNaN()
            else -> true
        }
        return if (truthy) parseCard(JSONObject().put("type", "heading").put("heading", title)) else null
    }

    fun parseCards(arr: JSONArray?, hasTemplateUrls: Boolean = false): List<CardConfig> {
        if (arr == null) return emptyList()
        val out = ArrayList<CardConfig>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let { parseCard(it, hasTemplateUrls = hasTemplateUrls) }?.let { out += it }
        }
        return out
    }

    /** Card types whose children are their `cards:` list (a conditional's is its `card:`). */
    val CARDS_FIELD_TYPES: Set<String> = setOf(
        "grid", "horizontal-stack", "vertical-stack", "custom:stack-in-card", "custom:vertical-stack-in-card", "custom:layout-card",
        "custom:swipe-card",
    )

    fun parseCard(json: JSONObject, strip: Boolean = true, hasTemplateUrls: Boolean = false): CardConfig {
        val type = json.optString("type", "entities").ifEmpty { "entities" }
        // A built-in card's keys HA never reads aren't the card's: HA ignores them, and so does Vitro's native card.
        val raw = if (strip) NativeOptions.withoutUnread(type, json) else json
        val children = when (type) {
            in CARDS_FIELD_TYPES -> parseCards(raw.optJSONArray("cards"), hasTemplateUrls)
            "conditional", "custom:mod-card" -> listOfNotNull(raw.optJSONObject("card")?.let { parseCard(it, hasTemplateUrls = hasTemplateUrls) })
            "entities" -> rowCards(raw.optJSONArray("entities"), hasTemplateUrls)
            else -> emptyList()
        }
        return CardConfig(type = type, raw = raw, childCards = children, source = json, hasButtonCardTemplatesUrl = hasTemplateUrls)
    }

    /** The cards among an entities card's rows ([EntityRowConfig.CARD_ROWS]), a conditional row's included. */
    private fun rowCards(rows: JSONArray?, hasTemplateUrls: Boolean = false): List<CardConfig> {
        if (rows == null) return emptyList()
        val out = ArrayList<CardConfig>()
        for (i in 0 until rows.length()) {
            var row = rows.optJSONObject(i)
            while (row != null && row.text("type") == "conditional") row = row.optJSONObject("row")
            if (row != null && row.text("type") in EntityRowConfig.CARD_ROWS) {
                EntityRowConfig.parse(row)?.card()?.let { out += if (hasTemplateUrls) it.copy(hasButtonCardTemplatesUrl = true) else it }
            }
        }
        return out
    }

    private fun parseBadges(arr: JSONArray?): List<CardConfig> {
        if (arr == null) return emptyList()
        val out = ArrayList<CardConfig>(arr.length())
        for (i in 0 until arr.length()) {
            when (val item = arr.opt(i)) {
                // HA's ensureBadgeConfig: a bare id is an entity badge that shows its name.
                is String -> out += CardConfig("entity", JSONObject().put("type", "entity").put("entity", item).put("show_name", true))
                // A badge's config isn't a card's: nothing is dropped from it (an `entity` badge isn't an entity card).
                is JSONObject -> out += parseCard(item, strip = false)
            }
        }
        return out
    }

    /** Extracts `(dashboardUrlPath, viewPath)` from a full HA URL like `http://ha:8123/clarity-ref/typical-nocam`. */
    fun parseRoute(url: String): Pair<String?, String?> {
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty().trim('/')
        if (path.isEmpty()) return null to null
        val parts = path.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null to null
        // `lovelace` is HA's default storage dashboard (Overview). `home` isn't: it's HA's Home panel (2026.11
        // `src/data/panel.ts` HOME_PANEL, a strategy of its own, no Lovelace config: [HomeDashboardStrategy]). A
        // dashboard's own url_path always has a hyphen, so neither is ever one.
        val dash = if (parts[0] == "lovelace") null else parts[0]
        val view = parts.getOrNull(1)
        return dash to view
    }

    /**
     * True when [url] is a Home Assistant Lovelace dashboard path rather than login, settings, blueprints or a file.
     * A path ending in a web file (`…/page.html`, `…/card.js`) is a file a server hands out, not a dashboard view,
     * wherever it is served from: Clarity's SurfaceFlinger check page (`/clarity/page/sfcheck.html`) opens in the
     * fallback, so the check reads the page's SurfaceView.
     */
    fun isDashboardUrl(url: String): Boolean {
        val path = runCatching { java.net.URI(url).path }.getOrNull().orEmpty().trim('/')
        if (path.isEmpty()) return true
        val first = path.substringBefore('/')
        if (first in NON_DASHBOARD_PREFIXES) return false
        // hui-root renders this special YAML route outside the dashboard's configured views.
        if (path.substringAfter('/', "").substringBefore('/') == "hass-unused-entities") return false
        return !WEB_FILE.containsMatchIn(path.substringAfterLast('/'))
    }

    /** A file name a web server hands out: a page, script, stylesheet, data or picture. */
    private val WEB_FILE = Regex("""\.(html?|m?js|json|css|xml|txt|png|jpe?g|gif|webp|svg|ico)$""", RegexOption.IGNORE_CASE)

    /**
     * HA's own panels and endpoints, not Lovelace dashboards. `home`, HA's Home panel and its default one (2026.11
     * `src/data/panel.ts` DEFAULT_PANEL), isn't among them: it's drawn from its `home` strategy as a dashboard
     * ([HomeDashboardStrategy]), never as Overview (drawn as Overview, a route HA's router replaces with `/home?<query>`
     * took the page off the panel's dashboard on the lululemon Mirror: `config_not_found`).
     */
    private val NON_DASHBOARD_PREFIXES = setOf(
        "auth", "config", "developer-tools", "profile", "hassio", "hacs",
        "logbook", "history", "map", "media-browser", "calendar",
        "todo", "api", "static", "frontend_latest", "local", "hacsfiles",
    )
}

/** What HA's area card config means, for the card and for the entity subscription. */
object AreaCardConfig {
    /** `display_type`, else `camera` for the old `show_camera`, else `picture`. */
    fun displayType(raw: JSONObject): String =
        raw.text("display_type") ?: if (raw.optBoolean("show_camera", false)) "camera" else "picture"

    /** True when the card reads its area's sensors, alerts, controls or camera, not only HA's registries. */
    fun readsAreaEntities(raw: JSONObject): Boolean =
        (raw.optJSONArray("sensor_classes")?.length() ?: 0) > 0 || (raw.optJSONArray("alert_classes")?.length() ?: 0) > 0 ||
            displayType(raw) == "camera" || (raw.optJSONArray("features")?.length() ?: 0) > 0
}

/**
 * A card's size in HA's `getCardSize` units (about 50 px each), as HA's masonry view and layout-card's masonry columns
 * weigh them: each built-in card's own `getCardSize` in frontend 20261028, else 1 (`computeCardSize`'s answer for a
 * card that has none or doesn't answer in time). Stacks add up (vertical) or take the largest (horizontal) of their
 * cards; a conditional card is its card's size, shown or not. [state] is a card's entity state where its size depends
 * on it (a Mushroom card's controls); null reads as Mushroom's "any option on".
 *
 * Vitro places a view as HA's settled layout: what HA's masonry view places by on every pass after its first, once
 * each card is on the page (`hui-masonry-view.ts` `_createColumns` asks `computeCardSize` again on each pass, and a
 * card's `card-updated` starts one: `hui-view.ts` l. 382–385). On HA's very first pass a card inside a container has no
 * state object yet, so a Mushroom light there weighs no controls; on a wall panel that runs for days any later pass
 * (a custom card defined late, a config change) moves HA to the settled layout, so that's the one to match.
 */
object HaCardSize {
    /**
     * [shown]: whether a card shows now, by its own `visibility` and, for a conditional card, its `conditions` (the
     * view's own check: VitroView's `shownNow`). Only a container's matters: a container a card sits in passes it
     * `hass` only while the container is on the page, and HA takes a hidden card off the page (`hui-card.ts`
     * `_setElementVisibility`, l. 277); a conditional card hands its card `hass` only while its conditions hold
     * (`hui-conditional-base.ts` `setVisibility`, l. 102–118). So a card inside a hidden container answers without a
     * state object, even settled. Every other card has its own: `hui-card.ts`'s `hass` setter (l. 39–46) passes it
     * on at once, a stack to its cards once connected (`hui-stack-card.ts` `update`, l. 63–71), stack-in-card 0.2.0 to
     * its inner stack (`stack-in-card.ts` `set hass` and `_createCard`, l. 27–31 and 158), vertical-stack-in-card
     * 1.1.4 to its cards (`set hass`, `_createCardElement`, l. 206 and 220–227).
     */
    fun of(card: CardConfig, shown: (CardConfig) -> Boolean = { true }, state: (CardConfig) -> EntityState? = { null }): Double =
        size(card, state, shown, stateless = false)

    /**
     * [stateless]: [card] sits in a container that isn't on the page ([of]'s `shown`), so it has no state object
     * yet, and a Mushroom light, cover, climate, vacuum or update card there has no controls to weigh.
     */
    private fun size(card: CardConfig, state: (CardConfig) -> EntityState?, shown: (CardConfig) -> Boolean, stateless: Boolean): Double {
        // The cards inside [card] have their state while [card] is on the page with its own.
        val innerStateless = stateless || !shown(card)
        // A config the card's setConfig refuses is hui-error-card ([HaConfigErrors]), whose getCardSize is 1.
        if (HaConfigErrors.of(card) != null) return 1.0
        val masonry = CardSpecs[card.type]?.masonry
        // The type's own answer from the state or the cards inside (a stack, the grid, a Mushroom card, ...): an
        // island's recorded size never replaces it.
        if (masonry is MasonrySize.Live) return masonry.size(LiveSizeProbe(card, state, shown, stateless, innerStateless))
        // A custom card an island drew: its own getCardSize, as HA asks it ([IslandCardSizes]); else the type's answer
        // from its config, 1 for a type that has none.
        return dev.glassworks.engine.vitro.compat.IslandCardSizes.size(card.raw)
            ?: ((masonry as? MasonrySize.Static)?.size?.invoke(SizeProbe(card)) ?: 1).toDouble()
    }

    /**
     * `MushroomBaseCard.getCardSize`: 1, one more for the vertical layout, one more for a row of controls (not in the
     * horizontal layout, nor when they collapse). [stateless]: the card has no state object ([size]'s `stateless`).
     */
    private fun mushroomSize(card: CardConfig, s: EntityState?, stateless: Boolean): Int {
        val raw = card.raw
        // `layout ?? (vertical ? "vertical" : "default")`.
        val layout = if (raw.isNull("layout")) (if (raw.optBoolean("vertical", false)) "vertical" else "default") else raw.optString("layout")
        val controls = layout != "horizontal" && !raw.optBoolean("collapsible_controls", false) &&
            dev.glassworks.engine.vitro.ui.HaGridSize.mushroomCardHasControls(card.type, raw, s, stateless)
        return 1 + (if (layout == "vertical") 1 else 0) + (if (controls) 1 else 0)
    }

    /**
     * Mushroom 5.3.0's `template-card.ts` getCardSize: a row with any content or inline features, one more when
     * vertical (`migrateTemplateCardConfig`: `layout: vertical` when `vertical` isn't set), and `_featureRows`: every
     * feature below, or the ones after the inline feature (a vertical card's are never inline) in up to two columns.
     */
    private fun mushroomTemplateSize(raw: JSONObject): Int {
        // JavaScript truthiness: a string with only spaces counts, an empty one or JSON null doesn't.
        fun has(k: String) = !raw.isNull(k) && raw.optString(k).isNotEmpty()
        val vertical = if (raw.has("vertical") && !raw.isNull("vertical")) raw.optBoolean("vertical", false) else raw.optString("layout") == "vertical"
        val features = raw.optJSONArray("features")?.length() ?: 0
        val inline = !vertical && raw.optString("features_position") == "inline"
        val featureRows = if (!inline) features else (features - 1).coerceAtLeast(0).let { below ->
            val cols = minOf(below, 2).coerceAtLeast(1)
            (below + cols - 1) / cols
        }
        val content = has("icon") || has("picture") || has("primary") || has("secondary")
        return (if (content || inline) 1 else 0) + (if (vertical) 1 else 0) + featureRows
    }

    /**
     * hui-entities-card's `computeShowHeaderToggle`: with a `title` set (empty included) and no `show_header_toggle`,
     * on when at least two rows are of a domain it toggles (`DOMAINS_TOGGLE`); otherwise `show_header_toggle`.
     */
    private fun showHeaderToggle(raw: JSONObject): Boolean {
        if (raw.has("title") && !raw.has("show_header_toggle")) {
            val toggles = setOf("fan", "input_boolean", "light", "switch", "group", "automation", "humidifier", "valve")
            val rows = raw.optJSONArray("entities") ?: return false
            val n = (0 until rows.length()).count { i ->
                val id = when (val r = rows.opt(i)) {
                    is String -> r
                    is JSONObject -> if (r.has("entity")) r.optString("entity") else null
                    else -> null
                }
                id != null && id.substringBefore('.') in toggles
            }
            return n >= 2
        }
        return raw.optBoolean("show_header_toggle", false)
    }

    /** What a [MasonrySize.Static] reads: the config of [card]. */
    internal class SizeProbe(val card: CardConfig) {
        val raw: JSONObject = card.raw
        fun has(key: String) = raw.has(key) && !raw.isNull(key)
        fun titled() = card.title != null
        fun headerFooter() = (if (has("header")) 3 else 0) + (if (has("footer")) 3 else 0)
        fun showHeaderToggle(raw: JSONObject): Boolean = HaCardSize.showHeaderToggle(raw)
    }

    /**
     * What a [MasonrySize.Live] reads: [size]'s parameters, for [card]. [innerStateless] is worked out by [size] before
     * its own checks, as it always was.
     */
    internal class LiveSizeProbe(
        val card: CardConfig,
        val state: (CardConfig) -> EntityState?,
        val shown: (CardConfig) -> Boolean,
        val stateless: Boolean,
        val innerStateless: Boolean,
    ) {
        val raw: JSONObject = card.raw
        fun of(c: CardConfig): Double = HaCardSize.size(c, state, shown, innerStateless)
        fun has(key: String) = raw.has(key) && !raw.isNull(key)
        fun titled() = card.title != null
        fun headerFooter() = (if (has("header")) 3 else 0) + (if (has("footer")) 3 else 0)
        fun size(card: CardConfig, state: (CardConfig) -> EntityState?, shown: (CardConfig) -> Boolean, stateless: Boolean): Double =
            HaCardSize.size(card, state, shown, stateless)
        fun mushroomSize(card: CardConfig, s: EntityState?, stateless: Boolean): Int = HaCardSize.mushroomSize(card, s, stateless)
        fun mushroomTemplateSize(raw: JSONObject): Int = HaCardSize.mushroomTemplateSize(raw)
    }

}
