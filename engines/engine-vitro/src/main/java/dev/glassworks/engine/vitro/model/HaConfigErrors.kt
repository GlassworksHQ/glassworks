/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.i18n.Catalog
import dev.glassworks.engine.vitro.cards.CardSpecs
import dev.glassworks.engine.vitro.compat.VitroSupport
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("vitro")

/**
 * The configs a card's own `setConfig` refuses, with the message it throws: HA then draws `hui-error-card` in the card's
 * place ("Configuration error"), sized as that card (6 × 1 in a sections grid, card size 1). Ported from each card's
 * `setConfig` at frontend 20261028.5 (`panels/lovelace/cards/hui-*-card.ts`, `common/process-config-entities.ts`), and
 * from the community cards' at the releases `tools/vitro-parity/cards.json` pins. JavaScript's truthiness is kept: an
 * empty string is unset, an empty list is set.
 *
 * Each card type's check is in its spec (CardSpec.configError), next to its view, so [HaCardSize], [HaGridSize], and
 * `VitroCardBuilder` all size and render rejected configs as `hui-error-card`. A Mushroom card without an entity isn't
 * here: it doesn't throw, it renders nothing.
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

    /** What [type]'s `setConfig` throws for [raw], or null: its spec's check (CardSpec.configError). */
    fun of(type: String, raw: JSONObject): String? =
        if (VitroSupport.isUnknownBuiltIn(type)) T("vitro.error.unknown_type", "type" to type) else CardSpecs[type]?.configError?.invoke(ConfigProbe(type, raw))

    /** What a card spec's `configError` reads: [of]'s parameters, the checks every card's shares, and this object's helpers. */
    internal class ConfigProbe(val type: String, val raw: JSONObject) {
        /** Trimmed non-empty `entity` string, matching `CardConfig.entity`. */
        val entity: String? get() = (raw.opt("entity") as? String)?.trim()?.ifEmpty { null }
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

        /** [inDomain] for one domain, in the words Home Assistant's cards share. */
        fun inDomain(domain: String): String? = inDomain(domain, message = "Specify an entity from within the $domain domain")

        val SENSOR_DOMAINS: Set<String> get() = HaConfigErrors.SENSOR_DOMAINS
        val BUBBLE_ENTITY_TYPES: Set<String> get() = HaConfigErrors.BUBBLE_ENTITY_TYPES
        fun hasImage(raw: JSONObject, truthy: (String) -> Boolean): Boolean = HaConfigErrors.hasImage(raw, truthy)
        fun lengthOf(v: Any?): Int? = HaConfigErrors.lengthOf(v)
        fun conditionsError(raw: JSONObject): String? = ConditionsError.of(raw)
        fun processConfigEntities(entities: JSONArray, checkEntityId: Boolean = true): String? =
            HaConfigErrors.processConfigEntities(entities, checkEntityId)
        fun entityFilterError(raw: JSONObject): String? = HaConfigErrors.entityFilterError(raw)
        fun logbookError(raw: JSONObject): String? = HaConfigErrors.logbookError(raw)
        fun distributionError(raw: JSONObject): String? = HaConfigErrors.distributionError(raw)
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

    /** [processConfigEntities] for an `entities` that's set, which has to be a list. */
    private fun entitiesError(entities: Any): String? =
        if (entities is JSONArray) processConfigEntities(entities) else "Entities need to be an array"

    /** hui-distribution-card's `setConfig`: no `entities`, or an empty list, is its hint to add some. */
    private fun distributionError(raw: JSONObject): String? = raw.opt("entities")
        ?.takeUnless { it == JSONObject.NULL || it == false || it == "" || it == 0 || lengthOf(it) == 0 }?.let(::entitiesError)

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
            return entitiesError(entities)
        }
        // `config.target?.entity_id` when it's truthy: a null or empty one leaves the target to its other keys.
        if (target is JSONObject && target.opt("entity_id").let { it != null && it != JSONObject.NULL && it != "" && it != false }) {
            val ids = when (val v = target.opt("entity_id")) {
                is JSONArray -> v
                else -> JSONArray().put(v)
            }
            return processConfigEntities(ids)
        }
        return if (target == null || target == false || target == "") message else null
    }
}
