/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * The configs a card's own `setConfig` refuses, with the message it throws: HA then draws `hui-error-card` in the card's
 * place ("Configuration error"), sized as that card (6 × 1 in a sections grid, card size 1). Ported from each card's
 * `setConfig` at frontend 20261028.5 (`panels/lovelace/cards/hui-*-card.ts`, `common/process-config-entities.ts`), and
 * from the community cards' at the releases `tools/vitro-parity/cards.json` pins. JavaScript's truthiness is kept: an
 * empty string is unset, an empty list is set.
 *
 * Cards that check their own config where they're built (tile, entity-button, statistic, date, alert, iframe, plant
 * status, toggle group) keep doing so; this table holds the rest. A Mushroom card without an entity isn't here: it
 * doesn't throw, it renders nothing.
 */
object HaConfigErrors {
    /** `isValidEntityId`: `/^(\w+)\.(\w+)$/`, with JavaScript's ASCII `\w`. */
    private val VALID_ENTITY_ID = Regex("^[A-Za-z0-9_]+\\.[A-Za-z0-9_]+$")

    fun isValidEntityId(id: String): Boolean = VALID_ENTITY_ID.matches(id)

    /** hui-sensor-card's `includeDomains`. */
    private val SENSOR_DOMAINS = setOf("counter", "input_number", "number", "sensor")

    /** Bubble Card 3.4.3's card types that need an entity unless `button_type` is `name`. */
    private val BUBBLE_ENTITY_TYPES = setOf("button", "cover", "climate", "select", "media-player")

    /**
     * What [card]'s `setConfig` throws, or null when HA accepts its config. Asked when the card is built and each time
     * it's sized, so it's worked out once per config object (a config is never changed in place: an edit is a new one).
     */
    fun of(card: CardConfig): String? {
        val raw = card.raw
        synchronized(cache) { cache[raw]?.let { (type, error) -> if (type == card.type) return error } }
        val error = of(card.type, raw)
        synchronized(cache) { cache[raw] = card.type to error }
        return error
    }

    /** Each config's answer, by identity (JSONObject keeps Object's equals), dropped with the config. */
    private val cache = java.util.WeakHashMap<JSONObject, Pair<String, String?>>()

    fun of(type: String, raw: JSONObject): String? {
        fun truthy(key: String): Boolean = when (val v = raw.opt(key)) {
            null, JSONObject.NULL, false -> false
            is String -> v.isNotEmpty()
            is Number -> v.toDouble() != 0.0 && !v.toDouble().isNaN()
            else -> true
        }
        fun str(key: String): String? = (raw.opt(key) as? String)?.takeIf { it.isNotEmpty() }
        fun domainOf(key: String): String? = str(key)?.substringBefore('.')
        fun entityCard(): String? = when {
            !truthy("entity") -> "Entity must be specified"
            !isValidEntityId(raw.optString("entity")) -> "Invalid entity"
            else -> null
        }
        fun inDomain(vararg domains: String, message: String): String? =
            if (!truthy("entity") || domainOf("entity") !in domains) message else null
        return when (type) {
            "alarm-panel" -> inDomain("alarm_control_panel", message = "Invalid configuration")
            "area" -> if (!truthy("area")) "Specify an area" else null
            "calendar" -> {
                val e = raw.opt("entities")
                when {
                    // `!config.entities?.length`: a list's length, a string's, anything else's undefined.
                    (lengthOf(e) ?: 0) == 0 -> "Entities must be specified"
                    e !is JSONArray -> "Entities need to be an array"
                    else -> null
                }
            }
            // hui-conditional-base's validateConfig, then the card.
            "conditional" -> conditionsError(raw) ?: if (!truthy("card")) "No card configured" else null
            "entities" -> {
                val e = raw.opt("entities") as? JSONArray ?: return "Entities must be specified"
                processConfigEntities(e)
            }
            "entity", "gauge", "weather-forecast" -> entityCard()
            // hui-history-graph-card and hui-statistics-graph-card (whose entities may be external statistic ids).
            "history-graph", "statistics-graph" -> {
                val e = raw.opt("entities")
                when {
                    e !is JSONArray -> "Entities need to be an array"
                    e.length() == 0 -> "You must include at least one entity"
                    else -> processConfigEntities(e, checkEntityId = type == "history-graph")
                }
            }
            "entity-filter" -> entityFilterError(raw)
            "humidifier" -> inDomain("humidifier", message = "Specify an entity from within the humidifier domain")
            "light" -> inDomain("light", message = "Specify an entity from within the light domain")
            "logbook" -> logbookError(raw)
            "markdown" -> if (!truthy("content")) "Content required" else null
            "media-control" -> inDomain("media_player", message = "Specify an entity from within the media_player domain")
            "picture" -> if (!truthy("image") && !truthy("image_entity")) "Image required" else null
            "picture-elements" -> when {
                !hasImage(raw, ::truthy) -> "Image required"
                raw.opt("elements") !is JSONArray -> "Elements required"
                else -> null
            }
            "picture-entity" -> when {
                !truthy("entity") -> "Entity must be specified"
                domainOf("entity") !in setOf("camera", "image", "person") && !truthy("image") && !truthy("state_image") &&
                    !truthy("camera_image") && !truthy("show_entity_picture") -> "No image source configured"
                else -> null
            }
            "picture-glance" -> {
                val e = raw.opt("entities")
                if (e !is JSONArray || !hasImage(raw, ::truthy)) "Invalid configuration" else processConfigEntities(e)
            }
            "sensor" -> if (!truthy("entity") || domainOf("entity") !in SENSOR_DOMAINS) "Specify an entity from within the sensor domain" else null
            "thermostat" -> inDomain("climate", "water_heater", message = "Specify an entity from within the climate or water_heater domain")
            "todo-list" -> inDomain("todo", message = "Specify an entity from within the todo domain")
            // hui-stack-card's setConfig (hui-grid-card is one).
            "vertical-stack", "horizontal-stack", "grid" -> if (raw.opt("cards") !is JSONArray) "Invalid configuration" else null
            // stack-in-card 0.2.0.
            "custom:stack-in-card" -> if (!truthy("cards")) "There is no cards parameter defined" else null
            // auto-entities 1.16.1.
            "custom:auto-entities" -> if (!truthy("filter") && !truthy("entities")) "No filters specified." else null
            // Bubble Card 3.4.3 (its messages are translated; these are its English ones).
            "custom:bubble-card" -> when {
                !truthy("card_type") -> "Card type is required"
                raw.opt("card_type") in BUBBLE_ENTITY_TYPES && !truthy("entity") && raw.opt("button_type") != "name" -> "Entity is required"
                else -> null
            }
            else -> null
        }
    }

    /** What a card spec's `configError` reads: [of]'s parameters and locals, and this object's helpers, for one config. */
    internal class ConfigProbe(val type: String, val raw: JSONObject) {
        fun truthy(key: String): Boolean = when (val v = raw.opt(key)) {
            null, JSONObject.NULL, false -> false
            is String -> v.isNotEmpty()
            is Number -> v.toDouble() != 0.0 && !v.toDouble().isNaN()
            else -> true
        }
        fun str(key: String): String? = (raw.opt(key) as? String)?.takeIf { it.isNotEmpty() }
        fun domainOf(key: String): String? = str(key)?.substringBefore('.')
        fun entityCard(): String? = when {
            !truthy("entity") -> "Entity must be specified"
            !isValidEntityId(raw.optString("entity")) -> "Invalid entity"
            else -> null
        }
        fun inDomain(vararg domains: String, message: String): String? =
            if (!truthy("entity") || domainOf("entity") !in domains) message else null

        val SENSOR_DOMAINS: Set<String> get() = HaConfigErrors.SENSOR_DOMAINS
        val BUBBLE_ENTITY_TYPES: Set<String> get() = HaConfigErrors.BUBBLE_ENTITY_TYPES
        fun hasImage(raw: JSONObject, truthy: (String) -> Boolean): Boolean = HaConfigErrors.hasImage(raw, truthy)
        fun lengthOf(v: Any?): Int? = HaConfigErrors.lengthOf(v)
        fun conditionsError(raw: JSONObject): String? = HaConfigErrors.conditionsError(raw)
        fun processConfigEntities(entities: JSONArray, checkEntityId: Boolean = true): String? =
            HaConfigErrors.processConfigEntities(entities, checkEntityId)
        fun entityFilterError(raw: JSONObject): String? = HaConfigErrors.entityFilterError(raw)
        fun logbookError(raw: JSONObject): String? = HaConfigErrors.logbookError(raw)
    }

    /** hui-picture-elements-card's and hui-picture-glance-card's image check. */
    private fun hasImage(raw: JSONObject, truthy: (String) -> Boolean): Boolean =
        (truthy("image") || truthy("image_entity") || truthy("camera_image") || truthy("state_image")) &&
            !(truthy("state_image") && !truthy("entity"))

    /** A JavaScript `.length`: a list's or a string's, else undefined (null). */
    private fun lengthOf(v: Any?): Int? = when (v) {
        is JSONArray -> v.length()
        is String -> v.length
        else -> null
    }

    /** hui-conditional-base's validateConfig (`validateConditionalConfig` aside). */
    internal fun conditionsError(raw: JSONObject): String? {
        val c = raw.opt("conditions")
        return when {
            c == null || c == JSONObject.NULL || c == false || c == "" -> "No conditions configured"
            c !is JSONArray -> "Conditions need to be an array"
            else -> null
        }
    }

    /** `processConfigEntities` (with its entity id check unless [checkEntityId] is off): what it throws for the first entry it refuses. */
    fun processConfigEntities(entities: JSONArray, checkEntityId: Boolean = true): String? {
        for (i in 0 until entities.length()) {
            val id = when (val e = entities.opt(i)) {
                is JSONObject -> {
                    val t = e.opt("type")
                    if (t != null && t != JSONObject.NULL && t != "" && t != false) continue
                    if (!e.has("entity")) return "Object at position $i is missing entity field"
                    e.opt("entity")
                }
                is String -> e
                else -> return "Invalid entity ID at position $i"
            }
            if (checkEntityId && (id !is String || !isValidEntityId(id))) return "Invalid entity ID at position $i: $id"
        }
        return null
    }

    private fun entityFilterError(raw: JSONObject): String? {
        val e = raw.opt("entities") as? JSONArray
        if (e == null || e.length() == 0) return "Entities must be specified"
        val objects = (0 until e.length()).mapNotNull { e.opt(it) as? JSONObject }
        fun set(o: JSONObject, k: String) = o.has(k) && !o.isNull(k) && o.opt(k) != false && o.opt(k) != ""
        if (!set(raw, "conditions") && !set(raw, "state_filter") && objects.none { set(it, "state_filter") || set(it, "conditions") }) {
            return "At least one conditions or state_filter is required"
        }
        fun notList(o: JSONObject, k: String) = set(o, k) && o.opt(k) !is JSONArray
        if (notList(raw, "conditions") || notList(raw, "state_filter") || objects.any { notList(it, "state_filter") || notList(it, "conditions") }) {
            return "Conditions or state_filter must be an array"
        }
        if ((set(raw, "conditions") && set(raw, "state_filter")) || objects.any { set(it, "state_filter") && set(it, "conditions") }) {
            return "Conditions and state_filter may not be simultaneously defined"
        }
        return processConfigEntities(e)
    }

    /** hui-logbook-card's `validateTarget`: no entities (an empty list) and no target is an error. */
    private fun logbookError(raw: JSONObject): String? {
        val message = "The provided target in the logbook card has no entities. Targets can include entities, devices, " +
            "labels, or areas, with devices, areas, and labels resolving to entities."
        val entities = raw.opt("entities").takeUnless { it == JSONObject.NULL }
        val target = raw.opt("target").takeUnless { it == JSONObject.NULL }
        fun len(v: Any?) = lengthOf(v) ?: 0
        if (entities != null && entities != false && entities != "" && len(entities) == 0) return message
        if (target is JSONObject && listOf("area_id", "device_id", "entity_id", "floor_id", "label_id").all { len(target.opt(it)) == 0 }) {
            return message
        }
        if (entities != null && entities != false && entities != "") {
            return if (entities is JSONArray) processConfigEntities(entities) else "Entities need to be an array"
        }
        if (target is JSONObject && target.has("entity_id")) {
            val ids = when (val v = target.opt("entity_id")) {
                is JSONArray -> v
                else -> JSONArray().put(v)
            }
            return processConfigEntities(ids)
        }
        return if (target == null || target == false || target == "") message else null
    }
}
