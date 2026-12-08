/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.cards.MasonrySize
import dev.glassworks.engine.vitro.compat.CardCompat
import dev.glassworks.engine.vitro.compat.CardRoute
import dev.glassworks.engine.vitro.compat.CardVerdict
import dev.glassworks.engine.vitro.compat.IslandScripts
import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaEntityName
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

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
) {
    /** The config's JSON text as Home Assistant sent it, or null when it wasn't parsed from one. */
    val sentText: String? get() = asSent ?: source

    /**
     * The view a path opens, as HA's router picks it: none (or blank) is the first view, then a view's own `path`,
     * then an index; anything else the first view. The renderer and the compat warm-up both read it.
     */
    fun viewIndex(path: String?): Int {
        if (views.isEmpty() || path.isNullOrBlank()) return 0
        views.indexOfFirst { it.path == path }.takeIf { it >= 0 }?.let { return it }
        path.toIntOrNull()?.takeIf { it in views.indices }?.let { return it }
        return 0
    }

    /**
     * [viewIndex] for the signed-in user [userId] (null: not known): with no path HA's `hui-root` opens the first view
     * [ViewConfig.visibleTo] them (`views.findIndex(_isVisible)`), not the first one. A path opens its view, hidden or not.
     */
    fun viewIndex(path: String?, userId: String?): Int {
        if (views.isEmpty()) return 0
        if (path.isNullOrBlank()) return views.indexOfFirst { it.visibleTo(userId) }.coerceAtLeast(0)
        views.indexOfFirst { it.path == path }.takeIf { it >= 0 }?.let { return it }
        path.toIntOrNull()?.takeIf { it in views.indices }?.let { return it }
        return 0
    }
}

data class ViewConfig(
    val index: Int,
    val title: String,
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
    /** The view's config as HA stores it: a layout-card view's `layout:` and the like. */
    val raw: JSONObject = JSONObject(),
    /** A sections view's `sidebar` ([ViewSidebar]), or null. */
    val sidebar: ViewSidebar? = null,
    /** A sections view's `header` ([ViewHeader]): its card, and how it and the badges are laid out. */
    val header: ViewHeader = ViewHeader.NONE,
) {
    /**
     * Drawn as HA's sections view ([CardRouter.viewRoots], VitroView's `buildViewTree`): sections, a sidebar, a header
     * card or badges (which HA's sections view draws in its header, laid out by `header` and checked against its columns).
     */
    val isSectionsLayout: Boolean get() = type == "sections" && (sections.isNotEmpty() || sidebar != null || header.card != null || badges.isNotEmpty())

    /** The view's sections, then its sidebar's: every section it draws. */
    val allSections: List<SectionConfig> get() = sections + sidebar?.sections.orEmpty()

    /** A layout-card view (`type: custom:masonry-layout`, ...): the layout's name without `custom:`, else null. */
    val layoutCardType: String? get() = type.takeIf { it in LAYOUT_CARD_VIEW_TYPES }?.removePrefix("custom:")

    /** Why this view goes to HA's own frontend instead of being drawn ([WebFallback.viewReason]), or null. */
    val webFallbackReason: String? by lazy { WebFallback.viewReason(this) }

    /**
     * True when a card the view builds is (or holds) `custom:auto-entities`, whose matches are checked at run time
     * ([WebFallback.matchedRowsReason]).
     */
    internal val hasAutoEntities: Boolean by lazy {
        fun walk(c: CardConfig): Boolean =
            c.type == "custom:auto-entities" || CardRouter.producedCards(c, perEntity = false).any { walk(it.value) }
        CardRouter.viewRoots(this).any { walk(it.card) }
    }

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
        val title = raw.optString("title", "").ifEmpty { null }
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
    fun tabHiddenFor(userId: String?): Boolean {
        if (!raw.has("visible")) return false
        return when (val v = raw.opt("visible")) {
            false -> true
            is JSONArray -> !listedFor(v, userId)
            else -> false
        }
    }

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

data class SectionConfig(
    val type: String, // "grid"
    val title: String?,
    val columnSpan: Int,
    val cards: List<CardConfig>,
    val visibility: List<VisibilityCondition>,
    /** Saved as a `strategy:`: HA's frontend generates the cards ([WebFallback]). */
    val strategy: Boolean = false,
)

data class ActionConfig(
    val action: String, // "toggle", "more-info", "navigate", "call-service", "perform-action", "url", "none"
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
            val o = raw?.optJSONObject(key) ?: return null
            if (o.opt("action") == "none") return null
            return parse(o, "none")
        }

        fun parse(raw: JSONObject?, defaultAction: String = "more-info"): ActionConfig {
            if (raw == null) return ActionConfig(defaultAction)
            val action = raw.optString("action", defaultAction).ifEmpty { defaultAction }
            val service = raw.optString("perform_action", "").ifEmpty { raw.optString("service", "") }.ifEmpty { null }
            val data = raw.optJSONObject("data") ?: raw.optJSONObject("service_data")
            return ActionConfig(
                action = action,
                navigationPath = raw.optString("navigation_path", "").ifEmpty { null },
                service = service,
                serviceData = data,
                target = raw.optJSONObject("target"),
                urlPath = raw.optString("url_path", "").ifEmpty { null },
                confirmation = parseConfirmation(raw),
                entity = (raw.opt("entity") as? String)?.trim()?.ifEmpty { null },
                replace = raw.optBoolean("navigation_replace", false),
            )
        }
    }
}

/**
 * HA's `confirmation:` on an action (`ConfirmationRestrictionConfig`): the dialog's [text], [title] and button words
 * ([dismissText], [confirmText]), each null for HA's own, and who is never asked ([exemptions], the users' ids; null
 * with none, as HA's `exemptions` is absent).
 */
data class ActionConfirmation(
    val text: String? = null,
    val title: String? = null,
    val dismissText: String? = null,
    val confirmText: String? = null,
    val exemptions: List<String?>? = null,
) {
    /**
     * Whether [userId] (the signed-in user, null while unknown) is exempt: HA's `exemptions.some((e) => e.user ===
     * hass.user?.id)`. An exemption without a user matches while no user is known, as it does in HA.
     */
    fun exempts(userId: String?): Boolean = exemptions?.any { it == userId } == true
}

data class EntityRowConfig(
    val entity: String,
    val name: String? = null,
    val icon: String? = null,
    val secondaryInfo: String? = null,
    val tapAction: ActionConfig? = null,
    val holdAction: ActionConfig? = null,
    /** HA's `double_tap_action` on the row, or null with none ([ActionConfig.doubleTap]). */
    val doubleTapAction: ActionConfig? = null,
    /**
     * `entity` for an entity row; HA's special rows by their `type` otherwise: `divider`, `section`, `button` (also
     * `call-service` and `perform-action`, as HA builds them), `text`, `weblink`, `buttons` and `conditional`; and
     * [ERROR_ROW] for a row HA can't make, its message in [name].
     */
    val rowType: String = "entity",
    /** A special row's own config, as HA's `hui-*-row` reads it (null for entity rows). */
    val raw: JSONObject? = null,
    /** The row's `time_format`, how its timestamps show (`relative`, `total`, `date`, `time`, `datetime`), or null. */
    val timeFormat: String? = null,
    /** A `conditional` row's `conditions`. */
    val conditions: List<VisibilityCondition> = emptyList(),
    /** A `conditional` row's `row`, or null when it has none HA can build. */
    val inner: EntityRowConfig? = null,
    /** A `buttons` row's entities, as `processConfigEntities` reads them. */
    val buttons: List<JSONObject> = emptyList(),
    /**
     * `name` in HA's name-picker form (a part or a list of parts), resolved when drawn ([nameFor]); [name] then holds
     * its text parts alone.
     */
    val nameSpec: Any? = null,
    /** An entity row's `action_name`: the label of a script's Run and a scene's Activate button. */
    val actionName: String? = null,
) {
    val isEntity: Boolean get() = rowType == "entity"


    /**
     * The row's name for its [entity], whose state is [s]: [name], or [nameSpec] as HA's `formatEntityName` joins it.
     * Null when the row sets none.
     */
    fun nameFor(s: EntityState?): String? =
        if (nameSpec != null) HaEntityName.format(nameSpec, entity.ifEmpty { null }, s?.friendlyName) else name

    /** Every entity this row reads: its own, a conditional's conditions and row, a buttons row's buttons. */
    fun referencedEntities(out: MutableSet<String>) {
        if (entity.isNotEmpty()) out += entity
        conditions.forEach { it.referencedEntities(out) }
        inner?.referencedEntities(out)
        buttons.forEach { b -> b.optString("entity", "").takeIf { it.isNotEmpty() }?.let { out += it } }
    }

    companion object {
        /** [rowType] of a row HA can't make (`hui-error-card` as the row). */
        const val ERROR_ROW = "error"

        /** The special row types Vitro parses ([parse]); a row Vitro doesn't draw as HA does sends its view to HA's frontend ([WebFallback]). */
        val SPECIAL_TYPES: Set<String> get() = VitroSupport.ENTITIES_ROW_TYPES

        /**
         * One `entities:` entry as HA's `createRowElement` builds it, or null for one Vitro can't build: a weblink or
         * conditional row whose setConfig throws is an [ERROR_ROW] (HA's error card as the row); a string is an entity row, an object with a special [SPECIAL_TYPES] `type`
         * that row, any other object with an `entity` an entity row.
         */
        fun parse(item: Any?): EntityRowConfig? = when (item) {
            is String -> item.takeIf { it.isNotBlank() }?.let { EntityRowConfig(it) }
            is JSONObject -> parseObject(item)
            else -> null
        }

        private val NAME_SPEC_ROWS = setOf("call-service", "perform-action", "button")


        /** `name: ""`, which a row that requires a name refuses (`!config.name`); `[]` and a part are truthy in JS. */
        private fun JSONObject.emptyName(): Boolean = opt("name") == ""

        private fun parseObject(item: JSONObject): EntityRowConfig? {
            // A plain `name` as it is, `""` included: HA's rows draw an empty one as no name (`formatEntityName`, a
            // weblink's `{name: url, ...config}`), and the rows that need one refuse it.
            val spec = item.opt("name").takeIf(HaEntityName::isStructured)
                ?: return parseRow(item, if (item.has("name") && !item.isNull("name")) item.optString("name") else null)
            // HA's name-picker form: its text parts stand in for the name until the row draws it with its entity.
            // A row that resolves the name per entity (call-service, perform-action, button) keeps an empty
            // placeholder, so a name made only of entity parts doesn't drop it; text and weblink rows keep null.
            val text = HaEntityName.format(spec, null, null)?.ifEmpty { null }
                ?: "".takeIf { item.optString("type", "") in NAME_SPEC_ROWS }
            return parseRow(item, text)?.let { if (it.isEntity || it.rowType == "button") it.copy(nameSpec = spec) else it }
        }

        /** A row whose `hui-*-row` refuses its config: HA's `createRowElement` puts `hui-error-card` in its place. */
        private fun errorRow(message: String, item: JSONObject) =
            EntityRowConfig(entity = "", name = message, rowType = ERROR_ROW, raw = item)

        private fun parseRow(item: JSONObject, name: String?): EntityRowConfig? {
            val icon = item.text("icon")
            return when (val type = item.optString("type", "")) {
                "divider" -> EntityRowConfig(entity = "", rowType = "divider", raw = item)
                "section" -> EntityRowConfig(entity = "", name = item.text("label"), rowType = "section", raw = item)
                // hui-call-service-row: a button row whose tap runs its `action` (or `service`) with its data.
                // hui-call-service-row: its setConfig throws without a name or an action, and HA draws its error card.
                "call-service", "perform-action" -> {
                    if (name == null || item.emptyName()) return errorRow("No name specified", item)
                    val service = item.text("action") ?: item.text("service") ?: return errorRow("No action specified", item)
                    val tap = JSONObject().put("action", "perform-action").put("perform_action", service)
                    (item.optJSONObject("data") ?: item.optJSONObject("service_data"))?.let { tap.put("data", it) }
                    val merged = JSONObject(item.toString()).apply {
                        if (!has("tap_action")) put("tap_action", tap)
                        put("type", "button")
                    }
                    parseRow(merged, name)
                }
                "button" -> {
                    val entity = item.text("entity")
                    if ((name == null || item.emptyName()) && entity == null) return null
                    EntityRowConfig(
                        entity = entity.orEmpty(), name = name, icon = icon, rowType = "button", raw = item,
                        tapAction = ActionConfig.parse(item.optJSONObject("tap_action"), ActionConfig.defaultTap(entity)),
                        holdAction = ActionConfig.parse(item.optJSONObject("hold_action"), "more-info"),
                        doubleTapAction = ActionConfig.doubleTap(item),
                    )
                }
                // hui-text-row: both are required (`!config.name`: an empty name too), and without either HA draws its
                // error card as the row.
                "text" -> if (name == null || item.emptyName() || item.text("text") == null) errorRow("Name and text required", item)
                    else EntityRowConfig(entity = "", name = name, icon = icon, rowType = "text", raw = item)
                "weblink" -> {
                    // hui-weblink-row's setConfig throws without a url, and HA draws its error card as the row.
                    val url = item.text("url") ?: return errorRow("URL required", item)
                    // HA refuses a scheme that would run script (`javascript:`, `data:`, `vbscript:`).
                    if (unsafeUrl(url)) return errorRow("Invalid URL", item)
                    EntityRowConfig(entity = "", name = name ?: url, icon = icon ?: "mdi:link", rowType = "weblink", raw = item)
                }
                "buttons" -> {
                    // hui-buttons-row's setConfig is `processConfigEntities(config.entities)`, which throws without a
                    // list or on an entry it refuses, and HA draws its error card as the row (s-row-buttons-entities-unset).
                    val arr = item.opt("entities") as? JSONArray ?: return errorRow("Entities need to be an array", item)
                    HaConfigErrors.processConfigEntities(arr)?.let { return errorRow(it, item) }
                    val list = ArrayList<JSONObject>(arr.length())
                    for (i in 0 until arr.length()) {
                        when (val e = arr.opt(i)) {
                            is String -> list += JSONObject().put("entity", e)
                            is JSONObject -> if (e.has("type") || e.has("entity")) list += e else return null
                            else -> return null
                        }
                    }
                    EntityRowConfig(entity = "", rowType = "buttons", raw = item, buttons = list)
                }
                "conditional" -> {
                    // hui-conditional-row's setConfig: its conditions, then its row; either missing throws, and HA
                    // draws its error card as the row.
                    HaConfigErrors.conditionsError(item)?.let { return errorRow(it, item) }
                    val conds = item.optJSONArray("conditions") ?: return null
                    val row = item.optJSONObject("row") ?: return errorRow("No row configured", item)
                    // hui-conditional-row passes the card's `color` on to its row (applyDefaultColor).
                    val inner = parse(row) ?: return null
                    EntityRowConfig(
                        entity = "", rowType = "conditional", raw = item,
                        conditions = VisibilityCondition.parseList(conds), inner = inner,
                    )
                }
                else -> {
                    val id = item.text("entity") ?: return null
                    // Any other row with an entity is parsed as an entity row. One Vitro doesn't draw as HA does (an
                    // `attribute` row, a custom row, a domain whose control it lacks) sends its view to HA's frontend.
                    EntityRowConfig(
                        entity = id,
                        name = name,
                        icon = icon,
                        secondaryInfo = item.text("secondary_info"),
                        actionName = item.text("action_name"),
                        tapAction = item.optJSONObject("tap_action")?.let { ActionConfig.parse(it) },
                        holdAction = item.optJSONObject("hold_action")?.let { ActionConfig.parse(it) },
                        doubleTapAction = ActionConfig.doubleTap(item),
                        raw = if (type.isEmpty()) null else item,
                        timeFormat = item.text("time_format"),
                    )
                }
            }
        }

        /** `@braintree/sanitize-url` turning [url] into `about:blank`: a script-running scheme, as HA's weblink row and iframe card check. */
        fun unsafeUrl(url: String): Boolean {
            // sanitize-url strips control and whitespace characters and HTML entities before it reads the scheme.
            val cleaned = url.replace(Regex("""[\u0000-\u001F\u007F-\u009F\u2000-\u200D\uFEFF\s]"""), "")
                .replace(Regex("""&#?\w+;"""), "")
                .trim()
            val scheme = Regex("""^([^:/?#]+):""").find(cleaned)?.groupValues?.get(1)?.lowercase() ?: return false
            return scheme in setOf("javascript", "data", "vbscript")
        }
    }
}

sealed class VisibilityCondition {
    /**
     * HA's `state` condition. [states] and [statesNot] take one value or a list (`state: [playing, paused]`).
     * The single-value constructor keeps older call sites working. With [attribute] the condition compares that
     * attribute instead of the state. A value that names an entity also matches that entity's state, as in HA.
     */
    data class State(
        val entity: String,
        val states: List<String>? = null,
        val statesNot: List<String>? = null,
        val attribute: String? = null,
    ) : VisibilityCondition() {
        constructor(entity: String, state: String?, stateNot: String?) :
            this(entity, state?.let { listOf(it) }, stateNot?.let { listOf(it) })
    }
    /**
     * HA's `numeric_state` condition. A bound may name an entity instead of a number ([aboveEntity], [belowEntity]):
     * its state is the bound then, and like HA a bound that isn't a number is ignored.
     */
    data class NumericState(
        val entity: String,
        val above: Double?,
        val below: Double?,
        val aboveEntity: String? = null,
        val belowEntity: String? = null,
        /** Compare this attribute instead of the state. */
        val attribute: String? = null,
    ) : VisibilityCondition()
    data class Screen(val mediaQuery: String) : VisibilityCondition()
    /**
     * HA's `view_columns` condition (`validate-condition.ts`): the sections view's column count (as many as fit, at most
     * its `max_columns`) is at least [min] and at most [max]. True outside a sections view, which gives no count.
     */
    data class ViewColumns(val min: Double?, val max: Double?) : VisibilityCondition()
    data class And(val conditions: List<VisibilityCondition>) : VisibilityCondition()
    data class Or(val conditions: List<VisibilityCondition>) : VisibilityCondition()
    data class Not(val conditions: List<VisibilityCondition>) : VisibilityCondition()
    /** HA's `user` condition: visible only to the listed user ids. */
    data class User(val users: List<String>) : VisibilityCondition()
    /**
     * HA's `time` condition. [after] and [before] are seconds from local midnight (0..86399); a window with
     * `after > before` runs overnight. [weekdays] holds [Calendar] day constants (null means every day).
     */
    data class Time(val after: Int?, val before: Int?, val weekdays: Set<Int>?) : VisibilityCondition()
    /**
     * A condition Vitro can't evaluate (`sun`, `template`, a malformed `state`, …). It always hides the card:
     * a hidden camera or alarm card must never appear because a condition was not understood.
     */
    data class Unknown(val condition: String) : VisibilityCondition()

    /**
     * True only when the condition definitely holds: one Vitro can't evaluate never shows a card. [nowSeconds] and
     * [weekday] default to one sample of the clock, so a check across midnight never mixes two days.
     */
    fun evaluate(
        lookup: (String) -> EntityState?,
        widthDp: Int = 1024,
        userId: String? = null,
        nowSeconds: Int? = null,
        weekday: Int? = null,
        viewColumns: Int? = null,
    ): Boolean {
        val now = if (nowSeconds == null || weekday == null) Calendar.getInstance().apply { timeInMillis = VitroClock.now() } else null
        return evaluate3(
            lookup, widthDp, userId,
            nowSeconds ?: secondsOf(now!!),
            weekday ?: now!!.get(Calendar.DAY_OF_WEEK),
            viewColumns,
        ) == true
    }

    /**
     * Three-valued: null when Vitro can't tell ([Unknown], a media query it can't read). Null stays null through `not`,
     * so negating a condition Vitro doesn't understand never turns it into permission to show a card; `and` with a
     * false branch is false, `or` with a true branch is true.
     */
    private fun evaluate3(lookup: (String) -> EntityState?, widthDp: Int, userId: String?, nowSeconds: Int, weekday: Int, viewColumns: Int?): Boolean? =
        when (this) {
            is State -> {
                // Like HA's frontend, a missing entity (or attribute) reads as "unknown": `state_not: off` still shows it.
                val obj = lookup(entity)
                val cur = when {
                    obj == null -> UNKNOWN
                    attribute != null -> obj.attributes[attribute]?.let(::jsString) ?: UNKNOWN
                    else -> obj.state
                }
                // A value naming an entity matches that entity's state too (`state: input_select.mode`).
                fun expand(values: List<String>) = values + values.mapNotNull { v ->
                    if (ENTITY_ID.matches(v)) lookup(v)?.state else null
                }
                (states == null || cur in expand(states)) && (statesNot == null || cur !in expand(statesNot))
            }
            is NumericState -> {
                val obj = lookup(entity)
                // HA's `Number(state)`: true is 1, null and "" are 0, a missing entity or attribute isn't a number.
                val v = when {
                    obj == null -> null
                    attribute != null -> if (obj.attributes.containsKey(attribute)) jsToNumber(obj.attributes[attribute]) else null
                    else -> jsToNumber(obj.state)
                }
                if (v == null) {
                    false
                } else {
                    // An entity bound reads that entity's state; a bound that isn't a number (yet) is ignored, as in HA.
                    val lo = above ?: aboveEntity?.let { lookup(it)?.state?.let(::jsToNumber) }
                    val hi = below ?: belowEntity?.let { lookup(it)?.state?.let(::jsToNumber) }
                    (lo == null || v > lo) && (hi == null || v < hi)
                }
            }
            is Screen -> evaluateMediaQuery(mediaQuery, widthDp)
            is ViewColumns -> viewColumns == null || viewColumns == 0 || ((min == null || viewColumns >= min) && (max == null || viewColumns <= max))
            is And -> and3(conditions.map { it.evaluate3(lookup, widthDp, userId, nowSeconds, weekday, viewColumns) })
            is Or -> {
                val r = conditions.map { it.evaluate3(lookup, widthDp, userId, nowSeconds, weekday, viewColumns) }
                if (r.any { it == true }) true else if (r.any { it == null }) null else false
            }
            // HA negates the conjunction of the children (`!checkConditionsMet(conditions)`).
            is Not -> and3(conditions.map { it.evaluate3(lookup, widthDp, userId, nowSeconds, weekday, viewColumns) })?.not()
            is User -> userId != null && userId in users
            is Time -> evaluateTime(nowSeconds, weekday)
            is Unknown -> null
        }

    private fun and3(results: List<Boolean?>): Boolean? =
        if (results.any { it == false }) false else if (results.any { it == null }) null else true

    private fun Time.evaluateTime(nowSeconds: Int, weekday: Int): Boolean {
        if (weekdays != null && weekday !in weekdays) return false
        return when {
            after != null && before != null ->
                if (after <= before) nowSeconds in after until before else nowSeconds >= after || nowSeconds < before
            after != null -> nowSeconds >= after
            before != null -> nowSeconds < before
            else -> true
        }
    }

    /** True when this condition (or one nested in it) depends on the clock, so the view must re-check it. */
    fun dependsOnTime(): Boolean = when (this) {
        is Time -> true
        is And -> conditions.any { it.dependsOnTime() }
        is Or -> conditions.any { it.dependsOnTime() }
        is Not -> conditions.any { it.dependsOnTime() }
        else -> false
    }

    /** True when this condition (or one nested in it) depends on who is signed in. */
    fun dependsOnUser(): Boolean = when (this) {
        is User -> true
        is And -> conditions.any { it.dependsOnUser() }
        is Or -> conditions.any { it.dependsOnUser() }
        is Not -> conditions.any { it.dependsOnUser() }
        else -> false
    }

    fun referencedEntities(out: MutableSet<String>) {
        when (this) {
            is State -> {
                out += entity
                // Entity-valued operands: a change to the named entity changes the result.
                for (v in states.orEmpty() + statesNot.orEmpty()) if (ENTITY_ID.matches(v)) out += v
            }
            is NumericState -> {
                out += entity
                aboveEntity?.let { out += it }
                belowEntity?.let { out += it }
            }
            is Screen, is ViewColumns, is User, is Time, is Unknown -> Unit
            is And -> conditions.forEach { it.referencedEntities(out) }
            is Or -> conditions.forEach { it.referencedEntities(out) }
            is Not -> conditions.forEach { it.referencedEntities(out) }
        }
    }

    companion object {
        private const val UNKNOWN = "unknown"

        /**
         * An attribute value as JavaScript's `String()` writes it, as HA compares it: `150`, not `150.0`; a list as
         * its elements joined by commas (`off,heat`, a null element empty); an object as `[object Object]`.
         */
        private fun jsString(v: Any?): String = when (v) {
            null -> ""
            is Double -> jsNumber(v)
            is Float -> jsNumber(v.toDouble())
            is List<*> -> v.joinToString(",") { jsString(it) }
            is Map<*, *> -> "[object Object]"
            else -> v.toString()
        }

        /** JavaScript's `Number(v)` for a JSON value, or null for NaN: what HA's numeric_state condition compares. */
        internal fun jsToNumber(v: Any?): Double? = when (v) {
            null -> 0.0
            is Boolean -> if (v) 1.0 else 0.0
            is Number -> v.toDouble().takeIf { !it.isNaN() }
            is List<*> -> when (v.size) {
                0 -> 0.0
                1 -> jsToNumber(jsString(v[0]))
                else -> null
            }
            is Map<*, *> -> null
            else -> {
                val t = v.toString().trim()
                when {
                    t.isEmpty() -> 0.0
                    t == "Infinity" || t == "+Infinity" -> Double.POSITIVE_INFINITY
                    t == "-Infinity" -> Double.NEGATIVE_INFINITY
                    t.startsWith("0x", ignoreCase = true) -> t.drop(2).toLongOrNull(16)?.toDouble()
                    // Only JavaScript's decimal syntax: Kotlin also reads "NaN", "1f" and "1d".
                    JS_DECIMAL.matches(t) -> t.toDoubleOrNull()
                    else -> null
                }
            }
        }

        private val JS_DECIMAL = Regex("""[+-]?(\d+\.?\d*|\.\d+)([eE][+-]?\d+)?""")

        /**
         * A number as JavaScript's `Number.prototype.toString` writes it: `150`, `0.0001`, `1e-7`, `1e+21` (Java writes
         * `150.0`, `1.0E-4`). The digits are Java's shortest round-trip ones; only the layout follows JavaScript.
         */
        internal fun jsNumber(d: Double): String {
            if (d.isNaN()) return "NaN"
            if (d.isInfinite()) return if (d > 0) "Infinity" else "-Infinity"
            if (d == 0.0) return "0"
            val bd = java.math.BigDecimal(d.toString()).stripTrailingZeros()
            val digits = bd.unscaledValue().abs().toString()
            val k = digits.length
            val n = k - bd.scale() // value = 0.digits x 10^n
            val sign = if (d < 0) "-" else ""
            val body = when {
                n in k..21 -> digits + "0".repeat(n - k)
                n in 1..21 -> digits.substring(0, n) + "." + digits.substring(n)
                n in -5..0 -> "0." + "0".repeat(-n) + digits
                else -> {
                    val e = n - 1
                    (if (k == 1) digits else digits[0] + "." + digits.substring(1)) + "e" + (if (e >= 0) "+" else "-") + kotlin.math.abs(e)
                }
            }
            return sign + body
        }

        /**
         * [evaluate] at the instant [nowMs] (a card context's clock): its time of day and weekday from one sample, so
         * a parity replay reads the captured instant and the live renderer the wall clock.
         */
        fun evaluateAt(
            condition: VisibilityCondition,
            nowMs: Long,
            lookup: (String) -> EntityState?,
            widthDp: Int,
            userId: String?,
            viewColumns: Int? = null,
        ): Boolean {
            val c = Calendar.getInstance().apply { timeInMillis = nowMs }
            return condition.evaluate(lookup, widthDp, userId, secondsOf(c), c.get(Calendar.DAY_OF_WEEK), viewColumns)
        }

        private fun secondsOf(c: Calendar): Int =
            c.get(Calendar.HOUR_OF_DAY) * 3_600 + c.get(Calendar.MINUTE) * 60 + c.get(Calendar.SECOND)
        /** One `(min-width: Npx)` / `(max-width: Npx)` feature: the only media features Vitro evaluates. */
        private val WIDTH_FEATURE = Regex("""^\(\s*(min|max)-width\s*:\s*(\d+(?:\.\d+)?)px\s*\)$""")
        private val MEDIA_AND = Regex("""\s+and\s+""")
        private val ENTITY_ID = Regex("""^\w+\.\w+$""")
        private val HHMM = Regex("""^\s*(\d{1,2}):(\d{2})(?::(\d{2}))?\s*$""")
        private val WEEKDAYS = mapOf(
            "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY, "wed" to Calendar.WEDNESDAY,
            "thu" to Calendar.THURSDAY, "fri" to Calendar.FRIDAY, "sat" to Calendar.SATURDAY, "sun" to Calendar.SUNDAY,
        )

        fun currentLocalSeconds(): Int = secondsOf(Calendar.getInstance().apply { timeInMillis = VitroClock.now() })

        /**
         * Milliseconds from [nowMillis] (local time) until just after the next `after`/`before` bound of a `time`
         * condition in [conds] (nested ones too), or null when they have none: a check then sees the change on time.
         */
        fun msUntilNextTimeBound(conds: List<VisibilityCondition>, nowMillis: Long = VitroClock.now()): Long? {
            val bounds = ArrayList<Int>()
            fun walk(c: VisibilityCondition) {
                when (c) {
                    is Time -> listOfNotNull(c.after, c.before).forEach { bounds += it }
                    is And -> c.conditions.forEach(::walk)
                    is Or -> c.conditions.forEach(::walk)
                    is Not -> c.conditions.forEach(::walk)
                    else -> Unit
                }
            }
            conds.forEach(::walk)
            if (bounds.isEmpty()) return null
            val cal = Calendar.getInstance().apply { timeInMillis = nowMillis }
            val nowSec = cal.get(Calendar.HOUR_OF_DAY) * 3_600 + cal.get(Calendar.MINUTE) * 60 + cal.get(Calendar.SECOND)
            val ms = cal.get(Calendar.MILLISECOND)
            return bounds.minOf { b ->
                val ahead = ((b - nowSec) % 86_400 + 86_400) % 86_400
                (if (ahead == 0) 86_400 else ahead) * 1_000L - ms + 250L
            }
        }

        fun currentLocalWeekday(): Int = Calendar.getInstance().apply { timeInMillis = VitroClock.now() }.get(Calendar.DAY_OF_WEEK)

        /**
         * A media query of `(min-width: Npx)` / `(max-width: Npx)` features joined with `and` (optionally after
         * `screen and` / `all and`), evaluated at [widthDp]. Anything else (orientation, lists, `not`, other features)
         * is null: Vitro can't tell, and the card stays hidden. An empty query is false, as in HA.
         */
        private fun evaluateMediaQuery(q: String, widthDp: Int): Boolean? {
            val query = q.trim().lowercase(Locale.ROOT)
            if (query.isEmpty()) return false
            val parts = query.split(MEDIA_AND).toMutableList()
            if (parts.first() == "screen" || parts.first() == "all") parts.removeAt(0)
            if (parts.isEmpty()) return null
            var ok = true
            for (part in parts) {
                val m = WIDTH_FEATURE.matchEntire(part.trim()) ?: return null
                val px = m.groupValues[2].toDouble()
                ok = ok && if (m.groupValues[1] == "min") widthDp >= px else widthDp <= px
            }
            return ok
        }

        /** `HH:MM` or `HH:MM:SS` as seconds from midnight, or null when it isn't a valid time of day. */
        fun parseTimeOfDay(raw: String?): Int? {
            val m = HHMM.find(raw ?: return null) ?: return null
            val h = m.groupValues[1].toInt()
            val min = m.groupValues[2].toInt()
            val sec = m.groupValues[3].ifEmpty { "0" }.toInt()
            if (h !in 0..23 || min !in 0..59 || sec !in 0..59) return null
            return h * 3_600 + min * 60 + sec
        }

        /** The condition's target: core's `entity_id` before Lovelace's `entity`, as HA's frontend reads it. */
        private fun conditionEntity(o: JSONObject): String =
            o.text("entity_id")?.trim()?.ifEmpty { null } ?: o.text("entity")?.trim().orEmpty()

        /** A numeric bound: a number (or numeric string), or else the entity id whose state is the bound. */
        private fun bound(o: JSONObject, key: String): Pair<Double?, String?> {
            if (!o.has(key) || o.isNull(key)) return null to null
            val v = o.opt(key)
            if (v is Number) return v.toDouble().takeIf { !it.isNaN() } to null
            val text = v.toString().trim()
            text.toDoubleOrNull()?.let { return it to null }
            return null to text.takeIf { ENTITY_ID.matches(it) }
        }

        /** Reads [key] as either one string or a JSON array of strings; null when absent or empty. */
        fun parseStringList(o: JSONObject, key: String): List<String>? {
            if (!o.has(key) || o.isNull(key)) return null
            val out = when (val v = o.opt(key)) {
                null -> emptyList()
                is JSONArray -> (0 until v.length()).mapNotNull { i -> v.opt(i)?.takeIf { it != JSONObject.NULL }?.toString() }
                else -> listOf(v.toString())
            }
            return out.ifEmpty { null }
        }

        fun parseList(arr: JSONArray?): List<VisibilityCondition> {
            if (arr == null) return emptyList()
            val out = ArrayList<VisibilityCondition>(arr.length())
            for (i in 0 until arr.length()) {
                // A non-object entry is a condition we can't read: fail closed rather than drop it.
                out += arr.optJSONObject(i)?.let { parse(it) } ?: Unknown(arr.opt(i)?.toString().orEmpty())
            }
            return out
        }

        /**
         * A group's `conditions`: a list, or one condition object (HA takes either). Absent is an empty group; any
         * other value is unreadable (null), never an empty group that shows the card.
         */
        private fun parseGroup(o: JSONObject): List<VisibilityCondition>? = when (val c = o.opt("conditions")) {
            null, JSONObject.NULL -> emptyList()
            is JSONArray -> parseList(c)
            is JSONObject -> listOf(parse(c))
            else -> null
        }

        /** Parses one condition. Anything Vitro can't evaluate becomes [Unknown], which hides the card. */
        fun parse(o: JSONObject): VisibilityCondition {
            val condName = o.text("condition") ?: "state" // HA: a null condition is a state one
            return when (condName) {
                "state" -> {
                    val entity = conditionEntity(o).ifEmpty { return Unknown(condName) }
                    val st = parseStringList(o, "state")
                    val not = parseStringList(o, "state_not")
                    if (st == null && not == null) return Unknown(condName)
                    State(entity, st, not, o.text("attribute")?.trim()?.ifEmpty { null })
                }
                "numeric_state" -> {
                    val entity = conditionEntity(o).ifEmpty { return Unknown(condName) }
                    val (above, aboveEntity) = bound(o, "above")
                    val (below, belowEntity) = bound(o, "below")
                    NumericState(entity, above, below, aboveEntity, belowEntity, o.text("attribute")?.trim()?.ifEmpty { null })
                }
                "screen" -> Screen(o.optString("media_query", ""))
                // JavaScript's `>=` / `<=` against a number or numeric text; a limit that's neither can't be told.
                "view_columns" -> {
                    val min = if (o.has("min") && !o.isNull("min")) jsToNumber(o.opt("min")) ?: return Unknown(condName) else null
                    val max = if (o.has("max") && !o.isNull("max")) jsToNumber(o.opt("max")) ?: return Unknown(condName) else null
                    ViewColumns(min, max)
                }
                "user" -> {
                    val users = parseStringList(o, "users") ?: return Unknown(condName)
                    User(users)
                }
                "time" -> {
                    // `after`/`before` may also name an input_datetime; Vitro can't read those yet, so they fail closed.
                    val after = o.text("after")?.ifBlank { null }?.let { parseTimeOfDay(it) ?: return Unknown(condName) }
                    val before = o.text("before")?.ifBlank { null }?.let { parseTimeOfDay(it) ?: return Unknown(condName) }
                    val weekdays = parseStringList(o, "weekdays")?.let { days ->
                        days.map { WEEKDAYS[it.trim().lowercase(Locale.ROOT)] ?: return Unknown(condName) }.toSet()
                    }
                    Time(after, before, weekdays)
                }
                "and" -> And(parseGroup(o) ?: return Unknown(condName))
                "or" -> Or(parseGroup(o) ?: return Unknown(condName))
                "not" -> Not(parseGroup(o) ?: return Unknown(condName))
                else -> Unknown(condName)
            }
        }
    }
}

data class CardConfig(
    val type: String,
    val raw: JSONObject,
    val theme: String? = raw.optString("theme", "").ifEmpty { null },
    val visibility: List<VisibilityCondition> = VisibilityCondition.parseList(raw.optJSONArray("visibility")),
    val childCards: List<CardConfig> = emptyList(),
) {
    val entity: String? get() = raw.optString("entity", "").ifEmpty { null }
    val title: String? get() = raw.optString("title", "").ifEmpty { null }
    val icon: String? get() = raw.text("icon")

    /**
     * A `conditional` card's `conditions`, which show or hide it; none for any other card, whose `conditions` aren't
     * about its own visibility (an entity-filter's are aimed at each of its rows).
     */
    fun conditionalConditions(): List<VisibilityCondition> =
        if (type == "conditional") VisibilityCondition.parseList(raw.optJSONArray("conditions")) else emptyList()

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
     * the first time it's asked after the dashboard is parsed, and never per frame.
     */
    val compat: CardVerdict by compatHolder

    /** Whether [compat] has been computed, without computing it (the warm-up's test reads it). */
    internal val compatComputed: Boolean get() = compatHolder.isInitialized()

    /**
     * Whether this card goes to an island ([CardVerdict.inIsland]). A card [CardCompat.staysNative] says can only be
     * native is answered without the full check, which then runs only when a report asks for its notes.
     */
    fun inIsland(scripts: IslandScripts = IslandScripts.ANY): Boolean =
        !nativeOnly && compat.inIsland(scripts)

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
        for (i in 0 until arr.length()) EntityRowConfig.parse(arr.opt(i))?.let { out += it }
        return out
    }

    fun gridColumns(): Int = raw.optInt("columns", 3).coerceIn(1, 6)
    fun gridOptionsColumns(): Int? = raw.optJSONObject("grid_options")?.let { g ->
        if (g.has("columns") && !g.isNull("columns")) g.optInt("columns", 0).takeIf { it > 0 } else null
    }
}

/** Classifies cards into Native Core, Native HACS Fast-Paths, or Micro-Web Islands. */
object CardRouter {
    /** Built-in cards with a native renderer; defined in [VitroSupport.CORE_CARD_TYPES]. */
    val NATIVE_CORE_TYPES: Set<String> get() = VitroSupport.CORE_CARD_TYPES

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
        "custom:stack-in-card", "custom:vertical-stack-in-card", "custom:layout-card", "custom:swipe-card",
    )

    /** Cards that pick their entities at runtime from the whole state machine (`auto-entities` filters). */
    private val FOLLOWS_ALL_TYPES = setOf("custom:auto-entities")

    /**
     * The card's tier. A card of a native type still goes to an island when something in its config is outside
     * [VitroSupport] ([CardConfig.compat]).
     */
    fun tier(card: CardConfig, scripts: IslandScripts = IslandScripts.ANY): CardTier = when {
        card.inIsland(scripts) -> CardTier.WEB_ISLAND
        card.type in NATIVE_CORE_TYPES -> CardTier.NATIVE_CORE
        card.type in NATIVE_HACS_TYPES -> CardTier.NATIVE_HACS
        else -> CardTier.WEB_ISLAND
    }

    /** Counts how many cards in [view] fall into each [CardTier] (flattening layout containers). */
    fun tierCounts(view: ViewConfig, scripts: IslandScripts = IslandScripts.ANY): Map<CardTier, Int> {
        val counts = linkedMapOf(
            CardTier.NATIVE_CORE to 0,
            CardTier.NATIVE_HACS to 0,
            CardTier.WEB_ISLAND to 0,
        )
        fun walk(c: CardConfig) {
            if (c.childCards.isNotEmpty() && c.type in CONTAINER_TYPES && !c.inIsland(scripts)) {
                builtChildren(c).forEach { walk(it.value) }
            } else {
                val t = tier(c, scripts)
                counts[t] = (counts[t] ?: 0) + 1
            }
        }
        viewRoots(view).forEach { walk(it.card) }
        return counts
    }

    /**
     * The children a container builds, with their index in its `cards:`. A vertical layout-card consumes its
     * `custom:layout-break` markers instead of building them ([dev.glassworks.engine.vitro.cards.LayoutCardView]).
     */
    fun builtChildren(card: CardConfig): List<IndexedValue<CardConfig>> {
        val all = card.childCards.withIndex().toList()
        if (card.type != "custom:layout-card") return all
        val layout = card.raw.optString("layout_type", "masonry-layout").removePrefix("custom:")
        return if (layout == "vertical-layout" || layout == "vertical") all.filter { it.value.type != LAYOUT_BREAK } else all
    }

    const val LAYOUT_BREAK = "custom:layout-break"

    /**
     * Every card [card]'s config produces, one level down, each with an index for report paths: a container's or a
     * conditional's cards ([builtChildren]), and auto-entities' `card:` (an `entities` card by default) as
     * `AutoEntitiesCardView` builds it, with its `card_param` field (`entities` by default) replaced. Under
     * `card_param: cards`, that field holds one card per top-level `entities:` entry and include rule's `options` (a
     * `tile` by default), so the inner card's own verdict sees them. With [perEntity] those generated cards are listed
     * here too, for routing. The report leaves [perEntity] off and doesn't walk into the inner card's generated
     * cards ([generatesCards]), because which of them exist depends on live states.
     */
    fun producedCards(card: CardConfig, perEntity: Boolean = true): List<IndexedValue<CardConfig>> {
        val out = builtChildren(card).toMutableList()
        if (card.type != "custom:auto-entities") return out
        val inner = card.raw.optJSONObject("card")?.let { JSONObject(it.toString()) } ?: JSONObject()
        if (!inner.has("type")) inner.put("type", "entities")
        val param = card.raw.optString("card_param", "entities").ifEmpty { "entities" }
        // auto-entities replaces this field with what it matched, so what the config wrote there never shows.
        inner.remove(param)
        val generated = if (param == "cards") generatedCards(card) else emptyList()
        if (param == "cards") inner.put("cards", JSONArray().apply { generated.forEach { put(JSONObject(it.toString())) } })
        out += IndexedValue(out.size, LovelaceParser.parseCard(inner))
        if (perEntity) generated.forEach { out += IndexedValue(out.size, LovelaceParser.parseCard(it)) }
        return out
    }

    /** True when [card] is auto-entities building one card per entity: its inner card's cards are all generated. */
    fun generatesCards(card: CardConfig): Boolean =
        card.type == "custom:auto-entities" && card.raw.optString("card_param", "entities") == "cards"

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

    /** One top-level card `VitroView` builds for a view, with its section (null outside sections) and index. */
    data class ViewRoot(val section: Int?, val index: Int, val card: CardConfig)

    /**
     * The top-level cards `VitroView` builds for [view], the same choice its `buildViewTree` makes: a panel view's
     * first card, a sections view's section cards, or else the view's own cards (masonry).
     */
    fun viewRoots(view: ViewConfig): List<ViewRoot> = when {
        view.type == "panel" && view.cards.isNotEmpty() -> listOf(ViewRoot(null, 0, view.cards.first()))
        // The sidebar's sections number on from the view's; the header's card comes last, in no section.
        view.isSectionsLayout ->
            view.allSections.flatMapIndexed { s, section -> section.cards.mapIndexed { i, c -> ViewRoot(s, i, c) } } +
                listOfNotNull(view.header.card?.let { ViewRoot(null, 0, it) })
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
        // An area card's sensors, alerts and camera are its area's entities, known only from HA's registries.
        // A shopping list card without an entity shows the first to-do list it finds.
        fun walk(c: CardConfig): Boolean = c.type in FOLLOWS_ALL_TYPES || c.childCards.any(::walk) ||
            (c.type == "shopping-list" && c.entity == null) ||
            (c.type == "area" && AreaCardConfig.readsAreaEntities(c.raw)) ||
            (c.type.startsWith("custom:") && c.raw.optJSONObject("card")?.optString("type") in FOLLOWS_ALL_TYPES)
        return view.allSections.any { s -> s.cards.any(::walk) } || view.cards.any(::walk) || view.header.card?.let(::walk) == true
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

    private fun scanElements(arr: JSONArray?, out: MutableSet<String>) {
        if (arr == null) return
        for (i in 0 until arr.length()) {
            val el = arr.optJSONObject(i) ?: continue
            el.optString("entity", "").takeIf { isEntityId(it) }?.let { out += it }
            VisibilityCondition.parseList(el.optJSONArray("conditions")).forEach { it.referencedEntities(out) }
            scanElements(el.optJSONArray("elements"), out)
        }
    }

    private val ACTION_KEYS = listOf("tap_action", "hold_action", "double_tap_action")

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

    internal fun scanReferencedEntities(view: ViewConfig): Set<String> {
        view.scans.incrementAndGet()
        val out = LinkedHashSet<String>()
        fun scanJson(v: Any?) = ConfigEntities.scan(v, out)
        // An action's own `entity` (HA's handleAction: a more-info or toggle of another entity than the card's): the
        // More Info sheet it opens reads that entity from the store.
        // Trimmed as ActionConfig.parse reads it, so " light.hall " subscribes the entity the tap opens.
        fun actionTargets(raw: JSONObject?) {
            if (raw == null) return
            for (key in ACTION_KEYS) {
                (raw.optJSONObject(key)?.opt("entity") as? String)?.trim()?.takeIf { isEntityId(it) }?.let { out += it }
            }
        }
        // A row's actions, and those of the rows inside it: a conditional row's `row`, a buttons row's `entities`.
        fun rowTargets(row: JSONObject?, depth: Int = 0) {
            if (row == null || depth > 8) return
            actionTargets(row)
            rowTargets(row.optJSONObject("row"), depth + 1)
            if (row.optString("type", "") == "buttons") {
                row.optJSONArray("entities")?.let { arr -> for (i in 0 until arr.length()) rowTargets(arr.optJSONObject(i), depth + 1) }
            }
        }
        fun walkCard(c: CardConfig) {
            c.entity?.let { out += it }
            c.entities().forEach { it.referencedEntities(out) }
            actionTargets(c.raw)
            c.raw.optJSONArray("entities")?.let { rows -> for (i in 0 until rows.length()) rowTargets(rows.optJSONObject(i)) }
            // A logbook card's `target` names its entities (one id or a list, each an id or `{entity}`).
            if (c.type == "logbook") c.raw.optJSONObject("target")?.opt("entity_id")?.let { ids ->
                val list = ids as? JSONArray ?: JSONArray().put(ids)
                for (i in 0 until list.length()) EntityRowConfig.parse(list.opt(i))?.takeIf { it.isEntity }?.let { out += it.entity }
            }
            c.visibility.forEach { it.referencedEntities(out) }
            VisibilityCondition.parseList(c.raw.optJSONArray("conditions")).forEach { it.referencedEntities(out) }
            // Deep-scan custom cards (e.g. room arrays, sleep/outside/camera objects) so the entity
            // subscription captures every entity without knowing each card's schema.
            if (c.type.startsWith("custom:")) scanJson(c.raw)
            // weather-card reads `sun.sun` for its night icons and the sunrise and sunset, whatever its config says.
            if (c.type == "custom:weather-card") out += "sun.sun"
            for (key in EXTRA_ENTITY_KEYS) {
                c.raw.optString(key, "").takeIf { isEntityId(it) }?.let { out += it }
            }
            // Heading cards carry entity `badges` (objects or bare ids) on their right side, and their deprecated
            // `entities`, which HA appends to them.
            for (key in if (c.type == "heading") listOf("badges", "entities") else listOf("badges")) {
                c.raw.optJSONArray(key)?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val id = arr.optJSONObject(i)?.optString("entity", "") ?: arr.optString(i, "")
                        if (isEntityId(id)) out += id
                    }
                }
            }
            // picture-elements: every overlay's entity, including those nested in `conditional` elements.
            scanElements(c.raw.optJSONArray("elements"), out)
            c.childCards.forEach(::walkCard)
        }
        view.allSections.forEach { s ->
            s.visibility.forEach { it.referencedEntities(out) }
            s.cards.forEach(::walkCard)
        }
        view.sidebar?.visibility?.forEach { it.referencedEntities(out) }
        view.header.card?.let(::walkCard)
        view.cards.forEach(::walkCard)
        view.badges.forEach(::walkCard)
        return out
    }
}

/** Parses Home Assistant's `lovelace/config` JSON payload into [DashboardConfig]. */
object LovelaceParser {
    fun parseDashboard(dashboard: JSONObject): DashboardConfig {
        // button-card's dashboard templates are plain merges: done once here, for the native card and the island alike.
        val raw = dev.glassworks.engine.vitro.cards.ButtonCardTemplates.expandDashboard(dashboard)
        val title = raw.optString("title", "").ifEmpty { null }
        val viewsArr = raw.optJSONArray("views") ?: JSONArray()
        val views = ArrayList<ViewConfig>(viewsArr.length())
        for (i in 0 until viewsArr.length()) {
            val v = viewsArr.optJSONObject(i) ?: continue
            views += parseView(i, v)
        }
        // Without templates, the text HA sent is the source itself: no second copy.
        return DashboardConfig(title, views, raw.toString(), hasStrategy(raw), asSent = if (raw === dashboard) null else dashboard.toString())
    }

    fun parseView(index: Int, raw: JSONObject): ViewConfig {
        val sectionsArr = raw.optJSONArray("sections")
        val sections = if (sectionsArr != null) {
            (0 until sectionsArr.length()).mapNotNull { sectionsArr.optJSONObject(it)?.let { s -> parseSection(s) } }
        } else {
            emptyList()
        }
        val cards = parseCards(raw.optJSONArray("cards"))
        val badges = parseBadges(raw.optJSONArray("badges"))
        val explicitType = raw.optString("type", "").ifEmpty { null }
        // HA's getViewType: `type`, else `panel: true`, else sections when the view has `sections`, else masonry when
        // it has `cards`, else (neither) an empty sections view.
        val inferredType = when {
            explicitType != null -> explicitType
            raw.optBoolean("panel", false) -> "panel"
            raw.has("sections") && !raw.isNull("sections") -> "sections"
            else -> "masonry"
        }
        return ViewConfig(
            index = index,
            title = raw.optString("title", "").ifEmpty { "View ${index + 1}" },
            path = raw.optString("path", "").ifEmpty { null },
            icon = raw.optString("icon", "").ifEmpty { null },
            type = inferredType,
            theme = raw.optString("theme", "").ifEmpty { null },
            background = raw.optString("background", "").ifEmpty { null },
            maxColumns = raw.optInt("max_columns", 4).coerceIn(1, 6),
            sections = sections,
            cards = cards,
            badges = badges,
            subview = raw.optBoolean("subview", false),
            backPath = raw.optString("back_path", "").ifEmpty { null },
            strategy = hasStrategy(raw),
            raw = raw,
            sidebar = ViewSidebar.parse(raw.optJSONObject("sidebar"), ::parseSection),
            header = ViewHeader.parse(raw.optJSONObject("header"), ::parseCard),
        )
    }

    /** HA's own test: a config with a `strategy` is generated from it, whatever else it holds. */
    private fun hasStrategy(raw: JSONObject): Boolean = raw.has("strategy") && !raw.isNull("strategy")

    // HA moves a title into a heading card and deletes it: the section draws no title of its own then.
    private fun parseSection(raw: JSONObject, titleCard: CardConfig? = sectionTitleCard(raw)): SectionConfig = SectionConfig(
        type = raw.optString("type", "grid"),
        title = if (titleCard != null) null else raw.text("title"),
        columnSpan = raw.optInt("column_span", 1).coerceIn(1, 4),
        cards = titleCard?.let { listOf(it) + parseCards(raw.optJSONArray("cards")) } ?: parseCards(raw.optJSONArray("cards")),
        visibility = VisibilityCondition.parseList(raw.optJSONArray("visibility")),
        strategy = hasStrategy(raw),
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

    fun parseCards(arr: JSONArray?): List<CardConfig> {
        if (arr == null) return emptyList()
        val out = ArrayList<CardConfig>(arr.length())
        for (i in 0 until arr.length()) {
            arr.optJSONObject(i)?.let(::parseCard)?.let { out += it }
        }
        return out
    }

    /** Card types whose children are their `cards:` list (a conditional's is its `card:`). */
    val CARDS_FIELD_TYPES: Set<String> = setOf(
        "grid", "horizontal-stack", "vertical-stack", "custom:stack-in-card", "custom:vertical-stack-in-card", "custom:layout-card",
        "custom:swipe-card",
    )

    fun parseCard(json: JSONObject, strip: Boolean = true): CardConfig {
        val type = json.optString("type", "entities").ifEmpty { "entities" }
        // A built-in card's keys HA never reads aren't the card's: HA ignores them, and so does Vitro's native card.
        val raw = if (strip) NativeOptions.withoutUnread(type, json) else json
        val children = when (type) {
            in CARDS_FIELD_TYPES -> parseCards(raw.optJSONArray("cards"))
            "conditional" -> listOfNotNull(raw.optJSONObject("card")?.let(::parseCard))
            else -> emptyList()
        }
        return CardConfig(type = type, raw = raw, childCards = children)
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
        // `src/data/panel.ts` HOME_PANEL, a strategy of its own, no Lovelace config), which isDashboardUrl leaves to
        // HA's frontend. A dashboard's own url_path always has a hyphen, so neither is ever one.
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
        return !WEB_FILE.containsMatchIn(path.substringAfterLast('/'))
    }

    /** A file name a web server hands out: a page, script, stylesheet, data or picture. */
    private val WEB_FILE = Regex("""\.(html?|m?js|json|css|xml|txt|png|jpe?g|gif|webp|svg|ico)$""", RegexOption.IGNORE_CASE)

    /**
     * HA's own panels and endpoints, not Lovelace dashboards. `home` is HA's Home panel and its default one (2026.11
     * `src/data/panel.ts` DEFAULT_PANEL): HA's router replaces a route the user has no panel for with it
     * (`partial-panel-resolver` beforeRender, `/home?<query>`, e.g. `/config/...` for a user who isn't an
     * administrator, or any route before the panels arrive). Drawn as Overview, it took the page off the panel's
     * dashboard (`config_not_found` where Overview has no config of its own) on the lululemon Mirror.
     */
    private val NON_DASHBOARD_PREFIXES = setOf(
        "auth", "config", "developer-tools", "profile", "hassio", "hacs", "home",
        "logbook", "history", "energy", "map", "media-browser", "calendar",
        "todo", "api", "static", "frontend_latest", "local", "hacsfiles",
    )
}

/** What HA's area card config means, for the card and for the entity subscription. */
object AreaCardConfig {
    /** `display_type`, else `camera` for the old `show_camera`, else `picture`. */
    fun displayType(raw: JSONObject): String =
        raw.optString("display_type", "").ifEmpty { if (raw.optBoolean("show_camera", false)) "camera" else "picture" }

    /** True when the card reads its area's entities (sensors, alerts, its camera), not only HA's registries. */
    fun readsAreaEntities(raw: JSONObject): Boolean =
        (raw.optJSONArray("sensor_classes")?.length() ?: 0) > 0 || (raw.optJSONArray("alert_classes")?.length() ?: 0) > 0 ||
            displayType(raw) == "camera"
}

/** HA's `hui-entity-filter-card`: the card it builds around the entities that pass the filter. */
object EntityFilterConfig {
    /**
     * `{type: "entities", ...config.card, entities}`: the inner `card` (an entities card unless it says otherwise),
     * with the filter's entities. Vitro's entities card hides the rows that don't pass as states change, from the
     * outer card's `state_filter` or `conditions` (EntitiesCardView's `filter`): an entities card's own ones are keys
     * HA never reads.
     */
    fun innerCard(outer: CardConfig): CardConfig {
        val inner = outer.raw.optJSONObject("card")?.let { JSONObject(it.toString()) } ?: JSONObject()
        if (!inner.has("type")) inner.put("type", "entities")
        outer.raw.optJSONArray("entities")?.let { inner.put("entities", JSONArray(it.toString())) }
        return LovelaceParser.parseCard(inner)
    }

    /** The card's `conditions`, each entity-less state or numeric_state one aimed at [id] (`addEntityToCondition`). */
    fun conditionsFor(conditions: JSONArray, id: String): List<VisibilityCondition> =
        VisibilityCondition.parseList(JSONArray((0 until conditions.length()).mapNotNull { conditions.optJSONObject(it)?.let { c -> aimAt(c, id) } }))

    /**
     * The card hui-entity-filter-card builds once it has updated on the page (frontend 20261125.1,
     * `hui-entity-filter-card.ts` `update`, l. 152–224): `{type: "entities", entities: [], ...config.card}` with the
     * entities that pass, in config order. An entity passes when its state object exists and its `conditions` (else
     * the card's; each entity-less state or numeric_state condition aimed at it, `addEntityToCondition`) hold, or else
     * its `state_filter` (else the card's) has a filter it meets ([meets]), or else always. With none passing and
     * `show_empty: false` the card hides and keeps its empty card.
     */
    fun settledCard(outer: CardConfig, lookup: (String) -> EntityState?): CardConfig {
        val raw = outer.raw
        val inner = JSONObject().put("type", "entities").put("entities", JSONArray())
        raw.optJSONObject("card")?.let { c -> c.keys().forEach { k -> inner.put(k, c.get(k)) } }
        val passing = JSONArray()
        val list = raw.optJSONArray("entities") ?: JSONArray()
        for (i in 0 until list.length()) {
            val conf = when (val e = list.opt(i)) {
                is String -> JSONObject().put("entity", e)
                is JSONObject -> e
                else -> continue
            }
            // A row with its own `type` (a divider, a section) isn't an entity: processConfigEntities keeps it, and
            // `hass.states[undefined]` filters it out.
            val id = conf.optString("entity").takeIf { conf.has("entity") && !conf.has("type") } ?: continue
            val obj = lookup(id) ?: continue
            val conditions = conf.optJSONArray("conditions") ?: raw.optJSONArray("conditions")
            val filters = conf.optJSONArray("state_filter") ?: raw.optJSONArray("state_filter")
            val pass = when {
                conditions != null && !conf.has("state_filter") -> conditionsFor(conditions, id).all { it.evaluate(lookup) }
                filters != null -> (0 until filters.length()).any { meets(obj, filters.opt(it)) }
                else -> true
            }
            if (pass) passing.put(conf)
        }
        if (passing.length() > 0 || raw.opt("show_empty") != false) inner.put("entities", passing)
        return LovelaceParser.parseCard(inner)
    }

    /** HA's `addEntityToCondition`: an entity-less state or numeric_state condition (in and/or/not too) aimed at [id]. */
    private fun aimAt(c: JSONObject, id: String): JSONObject {
        val out = JSONObject(c.toString())
        // A group's `conditions`: a list, or one condition HA's `ensureArray` makes a list of one.
        (out.optJSONArray("conditions") ?: out.optJSONObject("conditions")?.let { JSONArray().put(it) })?.let { list ->
            out.put("conditions", JSONArray((0 until list.length()).mapNotNull { list.optJSONObject(it)?.let { k -> aimAt(k, id) } }))
            return out
        }
        val type = out.text("condition") ?: "state"
        if ((type == "state" || type == "numeric_state") && !out.has("entity_id") && out.text("entity") == null) out.put("entity", id)
        return out
    }

    /** HA's `evaluateStateFilter` (`evaluate-filter.ts`): a value is `==`, an object names its operator and attribute. */
    fun meets(obj: EntityState, filter: Any?): Boolean {
        val f = filter as? JSONObject
        val op = f?.optString("operator") ?: "=="
        var value: Any? = if (f != null) f.opt("value") else filter
        var state: Any? = if (f != null && f.has("attribute")) obj.attributes[f.optString("attribute")] else obj.state
        fun numeric(v: Any?) = v is Number || (v is String && v.isNotBlank() && v.trim().toDoubleOrNull() != null)
        fun num(v: Any?): Double? = (v as? Number)?.toDouble() ?: (v as? String)?.trim()?.takeIf { it.isNotEmpty() }?.toDoubleOrNull()
        if ((op == "==" || op == "!=") && numeric(value) && numeric(state)) { value = num(value); state = num(state) }
        fun same(a: Any?, b: Any?) = if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b
        // JavaScript's relational operators: numbers when both read as numbers, else strings compared as strings.
        fun compare(): Int? {
            val a = num(state); val b = num(value)
            if (a != null && b != null) return a.compareTo(b)
            if (state is String && value is String) return (state as String).compareTo(value as String)
            return null
        }
        // `value.map((val) => \`${val}\`)`: a whole number as JavaScript writes it, without ".0".
        fun strings(v: JSONArray): List<String> = (0 until v.length()).map { v.opt(it).let { x -> if (x is Number && x.toDouble() == Math.floor(x.toDouble())) x.toLong().toString() else x.toString() } }
        return when (op) {
            "==" -> same(state, value)
            "!=" -> !same(state, value)
            "<=" -> compare()?.let { it <= 0 } ?: false
            "<" -> compare()?.let { it < 0 } ?: false
            ">=" -> compare()?.let { it >= 0 } ?: false
            ">" -> compare()?.let { it > 0 } ?: false
            "in", "not in" -> {
                val hit = when (val v = value) {
                    is String -> state is String && v.contains(state as String)
                    is JSONArray -> strings(v).contains(state)
                    else -> return false
                }
                if (op == "in") hit else !hit
            }
            "regex" -> (value as? String)?.let { re ->
                runCatching { Regex(re).containsMatchIn(if (state is JSONObject || state is JSONArray || state is Map<*, *>) JSONObject.wrap(state).toString() else state.toString()) }.getOrDefault(false)
            } ?: false
            else -> false
        }
    }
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
        val layout = raw.optString("layout", "").ifEmpty { if (raw.optBoolean("vertical", false)) "vertical" else "default" }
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
        // JavaScript truthiness: a string with only spaces counts, an empty one doesn't.
        fun has(k: String) = raw.optString(k).isNotEmpty()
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
