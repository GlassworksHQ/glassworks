/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.compat.VitroSupport
import dev.glassworks.engine.vitro.theme.CssSheet
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaEntityName
import dev.glassworks.engine.vitro.data.HaTimestamp
import dev.glassworks.i18n.Catalog
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("vitro")

/**
 * Resolved `color` / `state_color` mode for an entities card or row (`entity-color-config.ts` + `state-badge.ts`):
 * - [STATE]: explicitly state-colored (`color: "state"` or `state_color: true`).
 * - [NONE]: explicitly uncolored (`color: "none"`, `state_color: false`, or `state_color: null`).
 * - [UNSET]: null or empty color skips the card default. The badge colors only lights by state.
 * - [Custom]: a theme or CSS color for active icons.
 */
sealed interface RowStateColor {
    object STATE : RowStateColor
    object NONE : RowStateColor
    object UNSET : RowStateColor
    data class Custom(val value: String) : RowStateColor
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
     * `call-service` and `perform-action`, as HA builds them), `text`, `weblink`, `cast`, `buttons` and `conditional`; and
     * [ERROR_ROW] for a row HA can't make, its message in [name].
     */
    val rowType: String = "entity",
    /** The source for special rows and for the secondary line on a regular entity row. */
    val raw: JSONObject? = null,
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
    /** What an entity row's button asks first: a script, scene, button or lock row's. HA doesn't ask it for the row's own actions. */
    val confirmation: ActionConfirmation? = null,
    /** A `secondary_info` value in HA 2026.12 form: a string or a list of strings (null when absent). */
    val secondaryInfoSpec: Any? = null,
    /** `time_format` (or migrated legacy `format`) on an entity/attribute row, or null when unset. */
    val timeFormat: String? = null,
    /** Explicit row-level `color`/`state_color` mode, or null to inherit the parent/card default. */
    val stateColor: RowStateColor? = null,
    /** A glance entity's own `show_state: false`. */
    val hidesState: Boolean = false,
    /** A picture-glance entity's own `show_state: true`. */
    val showsState: Boolean = false,
    /** An entity's `attribute` (e.g. a picture-glance entity with `show_state: true`). */
    val attribute: String? = null,
    /** Text before [attribute]'s value. */
    val prefix: String? = null,
    /** Text after [attribute]'s value. */
    val suffix: String? = null,
    /** card-mod hides the row's state box ([hidesStateBox]). */
    val hidesEnd: Boolean = false,
    /** A glance entity's `show_last_changed`: how long ago its state changed, for the state. */
    val lastChanged: Boolean = false,
) {
    val isEntity: Boolean
        get() = rowType == "entity" || rowType == "simple-entity" || rowType == "toggle-entity" || rowType == "attribute" || isCustom

    /**
     * The card this row is ([CARD_ROWS]), with its config as written: the entities card adds no color to a custom row, and
     * without a `hui-card` around it nothing reads its `visibility`.
     */
    fun card(): CardConfig? = raw?.takeIf { rowType in CARD_ROWS }
        ?.let { LovelaceParser.parseCard(JSONObject(it.toString()).apply { remove("visibility") }) }

    /** A `custom:slider-entity-row`. */
    val isSlider: Boolean get() = rowType == SLIDER_ROW

    /** A `custom:multiple-entity-row`. */
    val isMulti: Boolean get() = rowType == MULTI_ROW

    /** A custom row Vitro draws as one of HA's with an end of its own: HA leaves its config as it is. */
    val isCustom: Boolean get() = isSlider || isMulti

    /**
     * The row's name for its [entity], whose state is [s]: [name], or [nameSpec] as HA's `formatEntityName` joins it.
     * Null when the row sets none.
     */
    fun nameFor(s: EntityState?): String? =
        if (nameSpec != null) HaEntityName.format(nameSpec, entity.ifEmpty { null }, s?.friendlyName) else name

    /** Propagates a wrapper/card default [color] down to rows without an explicit `color`/`state_color`. */
    fun withDefaultStateColor(color: RowStateColor): EntityRowConfig = when {
        rowType == "conditional" && inner != null -> copy(inner = inner.withDefaultStateColor(stateColor ?: color))
        // HA leaves a custom row's config as it is.
        stateColor == null && !isCustom -> copy(stateColor = color)
        else -> this
    }

    /** Every entity this row reads: its own, a conditional's conditions and row, a buttons row's buttons. */
    fun referencedEntities(out: MutableSet<String>) {
        if (entity.isNotEmpty()) out += entity
        conditions.forEach { it.referencedEntities(out) }
        inner?.referencedEntities(out)
        if (isMulti) {
            val own = raw?.optJSONArray("entities")
            for (i in 0 until (own?.length() ?: 0)) (own?.opt(i) as? String ?: own?.optJSONObject(i)?.str("entity"))?.takeIf { it.isNotEmpty() }?.let { out += it }
            raw?.optJSONObject("secondary_info")?.str("entity")?.let { out += it }
        }
        buttons.forEach { b -> b.optString("entity", "").takeIf { it.isNotEmpty() }?.let { out += it } }
    }

    companion object {
        /** [rowType] of a row HA can't make (`hui-error-card` as the row). */
        const val ERROR_ROW = "error"
        const val SLIDER_ROW = "custom:slider-entity-row"
        const val MULTI_ROW = "custom:multiple-entity-row"
        private val MULTI_TIMES = setOf("relative", "total", "date", "time", "datetime")

        /** Custom cards Vitro draws as a row: HA makes the card itself the row (`createRowElement` takes any custom element). */
        val CARD_ROWS = setOf("custom:mushroom-template-card", "custom:mini-graph-card")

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

        /** A glance's entry without its `type`, which makes no row of it there: it only spares its `entity` HA's check. */
        fun untyped(item: Any?): Any? = if (item is JSONObject && item.has("type") && item.str("entity") != null) JSONObject(item.toString()).apply { remove("type") } else item

        private val NAME_SPEC_ROWS = setOf("call-service", "perform-action", "button", "attribute", "simple-entity", "toggle-entity")

        private fun JSONObject.str(key: String): String? = if (isNull(key)) null else optString(key, "").ifEmpty { null }

        /** Parses `secondary_info` as a string (including `""`) or a list of strings, or null when absent/null. */
        private fun JSONObject.secondarySpec(): Any? {
            if (!has("secondary_info") || isNull("secondary_info")) return null
            return when (val v = opt("secondary_info")) {
                is JSONArray -> (0 until v.length()).mapNotNull { i -> if (v.isNull(i)) null else v.optString(i) }
                is String -> v
                else -> v?.toString()
            }
        }

        /**
         * `migrateTimeFormatConfig`: `format` is `time_format`'s old name, for a row or a glance entity without that key. A blank
         * `time_format` wins too, and a custom row keeps its own `format`.
         */
        private fun JSONObject.rowTimeFormat(): String? = HaTimestamp.format(
            if (has("time_format")) opt("time_format") else opt("format").takeUnless { str("type")?.startsWith("custom:") == true },
        )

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
            return parseRow(item, text, spec)
        }

        /** A row whose `hui-*-row` refuses its config: HA's `createRowElement` puts `hui-error-card` in its place. */
        private fun errorRow(message: String, item: JSONObject) =
            EntityRowConfig(entity = "", name = message, rowType = ERROR_ROW, raw = item)

        private fun noEntity(item: JSONObject) = errorRow("Entity not specified", item)

        private fun parseRow(item: JSONObject, name: String?, nameSpec: Any? = null): EntityRowConfig? {
            val icon = item.str("icon")
            return when (val type = item.optString("type", "")) {
                "divider" -> EntityRowConfig(entity = "", rowType = "divider", raw = item)
                "section" -> EntityRowConfig(entity = "", name = item.str("label"), rowType = "section", raw = item)
                // hui-call-service-row: a button row whose tap runs its `action` (or `service`) with its data.
                // hui-call-service-row: its setConfig throws without a name or an action, and HA draws its error card.
                "call-service", "perform-action" -> {
                    if (name == null || item.emptyName()) return errorRow("No name specified", item)
                    val service = item.str("action") ?: item.str("service") ?: return errorRow("No action specified", item)
                    val tap = JSONObject().put("action", "perform-action").put("perform_action", service)
                    (item.optJSONObject("data") ?: item.optJSONObject("service_data"))?.let { tap.put("data", it) }
                    val merged = JSONObject(item.toString()).apply {
                        if (!has("tap_action")) put("tap_action", tap)
                        put("type", "button")
                    }
                    parseRow(merged, name, nameSpec)
                }
                "button" -> {
                    val entity = item.str("entity")
                    if ((name == null || item.emptyName()) && entity == null) return null
                    EntityRowConfig(
                        entity = entity.orEmpty(), name = name, nameSpec = nameSpec, icon = icon, rowType = "button", raw = item,
                        tapAction = item.actionOr("tap_action", ActionConfig.defaultTap(entity)),
                        holdAction = ActionConfig.parse(item.actionOf("hold_action"), "more-info"),
                        doubleTapAction = ActionConfig.doubleTap(item),
                    )
                }
                // hui-text-row: both are required (`!config.name`: an empty name too), and without either HA draws its
                // error card as the row.
                "text" -> if (name == null || item.emptyName() || item.str("text") == null) errorRow("Name and text required", item)
                    else EntityRowConfig(entity = "", name = name, icon = icon, rowType = "text", raw = item)
                "weblink" -> {
                    // hui-weblink-row's setConfig throws without a url, and HA draws its error card as the row.
                    val url = item.str("url") ?: return errorRow("URL required", item)
                    // HA refuses a scheme that would run script (`javascript:`, `data:`, `vbscript:`).
                    if (unsafeUrl(url)) return errorRow("Invalid URL", item)
                    // `{icon: "mdi:link", name: config.url, ...config}`: a key left empty (`name:`, JSON null) or ""
                    // replaces the default, so HA draws no name and an empty icon; only a key left out keeps it.
                    val noName = item.has("name") && item.isNull("name")
                    val noIcon = item.has("icon") && (item.isNull("icon") || item.opt("icon") == "")
                    EntityRowConfig(entity = "", name = if (noName) "" else name ?: url, icon = if (noIcon) null else icon ?: "mdi:link",
                        rowType = "weblink", raw = item)
                }
                "cast" -> {
                    // hui-cast-row: `{icon: "mdi:television", name: "Home Assistant Cast", view: 0, ...config}`, as the weblink's.
                    val noIcon = item.has("icon") && icon == null
                    EntityRowConfig(entity = "", name = if (item.has("name")) name.orEmpty() else "Home Assistant Cast",
                        icon = if (noIcon) null else icon ?: "mdi:television", rowType = "cast", raw = item)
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
                    ConditionsError.of(item)?.let { return errorRow(it, item) }
                    val conds = item.optJSONArray("conditions") ?: return null
                    val row = item.optJSONObject("row") ?: return errorRow("No row configured", item)
                    // hui-conditional-row passes the wrapper's `color`/`state_color` on to its inner row (applyDefaultColor).
                    val inner = parse(row) ?: return null
                    val condColor = explicitStateColor(item)
                    EntityRowConfig(
                        entity = "", rowType = "conditional", raw = item,
                        conditions = VisibilityCondition.parseList(conds),
                        inner = if (condColor != null) inner.withDefaultStateColor(condColor) else inner,
                    )
                }
                "attribute" -> {
                    // hui-attribute-row's setConfig throws without entity or attribute -> HA's error card.
                    val id = item.str("entity") ?: return noEntity(item)
                    if (item.str("attribute") == null) return errorRow("Attribute not specified", item)
                    entityRowConfig(id, item, name, nameSpec, icon, "attribute")
                }
                in CARD_ROWS -> EntityRowConfig(entity = item.str("entity").orEmpty(), rowType = type, raw = item)
                SLIDER_ROW -> item.str("entity")?.let { entityRowConfig(it, item, name, nameSpec, icon, type) }
                    // On a row of its own the card draws the badge itself, with `state_color` alone.
                    ?.let { if (item.optBoolean("full_row", false)) it.copy(stateColor = explicitStateColor(JSONObject(item.toString()).apply { remove("color") })) else it }
                    ?: noEntity(item)
                // Its setConfig throws without an entity, and HA draws its error card as the row.
                MULTI_ROW -> if (item.optJSONArray("entities")?.let { a -> (0 until a.length()).any(a::isNull) } == true) errorRow(T("vitro.error.row_entity"), item) else item.str("entity")?.let { entityRowConfig(it, item, if (item.opt("name") == false) "" else name, nameSpec, icon, type) }
                    // A `time_format` that is the card's own `format`, renamed by HA's editor, isn't the second line's.
                    // With no color option it asks for the state's color (`resolveColor`), a blank `state_color` included.
                    ?.let { it.copy(timeFormat = it.timeFormat?.takeIf(MULTI_TIMES::contains), stateColor = if (item.opt("state_color") == false) RowStateColor.NONE else RowStateColor.STATE) } ?: errorRow(T("vitro.error.main_entity"), item)
                "simple-entity", "toggle-entity" -> {
                    // hui-simple-entity-row / hui-toggle-entity-row don't throw on missing `entity`;
                    // `hass.states[config.entity]` is undefined -> `<hui-warning>Entity not found</hui-warning>`.
                    entityRowConfig(item.str("entity").orEmpty(), item, name, nameSpec, icon, type)
                }
                else -> {
                    val id = item.str("entity") ?: return null
                    entityRowConfig(id, item, name, nameSpec, icon, "entity", keepRaw = type.isNotEmpty() || item.has("image"))
                }
            }
        }

        private fun entityRowConfig(
            id: String,
            item: JSONObject,
            name: String?,
            nameSpec: Any?,
            icon: String?,
            rowType: String,
            keepRaw: Boolean = true,
        ): EntityRowConfig {
            val secSpec = item.secondarySpec()
            return EntityRowConfig(
                entity = id, name = name, nameSpec = nameSpec, icon = icon,
                secondaryInfo = secSpec as? String, secondaryInfoSpec = secSpec,
                timeFormat = item.rowTimeFormat(), stateColor = explicitStateColor(item), actionName = item.str("action_name"),
                // One with no `action` in it still replaces HA's default, and runs nothing.
                tapAction = item.takeIf { it.has("tap_action") }?.actionOr("tap_action", "more-info"),
                holdAction = item.actionOf("hold_action")?.let { ActionConfig.parse(it) },
                doubleTapAction = ActionConfig.doubleTap(item),
                rowType = rowType, raw = if (keepRaw || item.has("secondary") || item.has("secondary_info")) item else null, confirmation = ActionConfig.parseConfirmation(item),
                hidesState = item.opt("show_state") == false,
                showsState = item.opt("show_state") == true,
                attribute = item.str("attribute"),
                prefix = item.str("prefix"),
                suffix = item.str("suffix"),
                lastChanged = truthy(item.opt("show_last_changed")),
                hidesEnd = hidesStateBox(item),
            )
        }

        /**
         * A row's `card_mod` with `.text-content:not(.info) { display: none }` on its `hui-generic-entity-row`: the box around
         * the state ([dev.glassworks.engine.vitro.cards.EntityRowSupport.rowMode] knows which rows have one). The one rule a row's card_mod
         * is claimed for (`native-options.json`, `rowCardMod`).
         */
        private fun hidesStateBox(item: JSONObject): Boolean {
            val css = item.optJSONObject("card_mod")?.optJSONObject("style")?.optJSONObject("hui-generic-entity-row")?.opt("$") as? String ?: return false
            return CssSheet.parse(css).sheet?.rules.orEmpty().any { r -> STATE_BOX in r.selectors && r.declarations.any { it.property == "display" && it.value == "none" } }
        }

        private const val STATE_BOX = ".text-content:not(.info)"

        /**
         * HA's `migrateStateColorConfig` + `applyDefaultColor` (`entity-color-config.ts:16-34`):
         * An explicit color overrides legacy state_color, including an empty or null color.
         * Only a row with neither key inherits the parent or card default.
         */
        fun explicitStateColor(obj: JSONObject): RowStateColor? = when {
            obj.has("color") -> when (val color = obj.opt("color") as? String) {
                null, "" -> RowStateColor.UNSET
                "state" -> RowStateColor.STATE
                "none" -> RowStateColor.NONE
                else -> RowStateColor.Custom(color)
            }
            obj.has("state_color") -> if (!obj.isNull("state_color") && obj.optBoolean("state_color", false)) RowStateColor.STATE else RowStateColor.NONE
            else -> null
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
