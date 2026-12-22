/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject

/** HA's `hui-entity-filter-card`: the card it builds around the entities that pass the filter. */
object EntityFilterConfig {
    /**
     * `{type: "entities", ...config.card, entities}`: the inner `card` (an entities card unless it says otherwise),
     * with the filter's entities (without entity-filter's own `state_filter` and `conditions` keys so the inner card's
     * option rules validate only the row keys it actually owns).
     */
    fun innerCard(outer: CardConfig): CardConfig {
        val inner = outer.raw.optJSONObject("card")?.let { JSONObject(it.toString()) } ?: JSONObject()
        if (!inner.has("type")) inner.put("type", "entities")
        outer.raw.optJSONArray("entities")?.let { inner.put("entities", stripFilterKeys(it)) }
        return LovelaceParser.parseCard(inner)
    }

    /** Copies an entity list without entity-filter-only `state_filter` and `conditions` keys on object entries. */
    private fun stripFilterKeys(list: JSONArray): JSONArray = JSONArray().apply {
        for (i in 0 until list.length()) {
            val item = list.opt(i)
            put(if (item is JSONObject) stripFilterKeysOne(item) else item)
        }
    }

    private fun stripFilterKeysOne(conf: JSONObject): JSONObject {
        if (!conf.has("state_filter") && !conf.has("conditions")) return JSONObject(conf.toString())
        return JSONObject(conf.toString()).apply {
            remove("state_filter")
            remove("conditions")
        }
    }

    /**
     * Each `conditions` list's conditions aimed at each entity, parsed once: [settledCard] (the card's masonry size) runs
     * again whenever a state it reads changes, as the live card does on each refresh. Keyed by the list itself
     * (org.json's JSONArray has no equals, so by identity: one config's), held weakly, so a config that goes takes its
     * entries with it. The conditions are immutable, and every run evaluates them against its own states.
     */
    private val aimed = java.util.WeakHashMap<JSONArray, HashMap<String, List<VisibilityCondition>>>()

    /** How many times [settledCard] / [passingEntities] has parsed an entity's conditions (for tests). */
    @Volatile internal var conditionParsesForTests = 0

    private fun aimedOnce(conditions: JSONArray, id: String): List<VisibilityCondition> = synchronized(aimed) {
        aimed.getOrPut(conditions) { HashMap() }.getOrPut(id) { conditionParsesForTests++; conditionsFor(conditions, id) }
    }

    /** The card's `conditions`, each entity-less state or numeric_state one aimed at [id] (`addEntityToCondition`). */
    fun conditionsFor(conditions: JSONArray, id: String): List<VisibilityCondition> =
        VisibilityCondition.parseList(JSONArray((0 until conditions.length()).mapNotNull { conditions.optJSONObject(it)?.let { c -> aimAt(c, id) } }))

    /**
     * Every entity id whose state change can affect which rows pass (`hui-entity-filter-card.ts` `_haveEntitiesChanged`):
     * every listed entity id, plus every entity referenced by card-level or per-entity `conditions` (including other
     * entities named in `entity` / `entity_id` and entity-id operands in `state` / `state_not` / `above` / `below`).
     */
    fun watchedEntities(raw: JSONObject): Set<String> {
        val out = LinkedHashSet<String>()
        val cardConditions = raw.optJSONArray("conditions")
        val list = raw.optJSONArray("entities") ?: JSONArray()
        for (i in 0 until list.length()) {
            val conf = when (val e = list.opt(i)) {
                is String -> JSONObject().put("entity", e)
                is JSONObject -> e
                else -> continue
            }
            val id = conf.text("entity").takeIf { !conf.has("type") } ?: continue
            out += id
            val conditions = conf.optJSONArray("conditions") ?: cardConditions
            if (conditions != null && !conf.has("state_filter")) {
                for (cond in aimedOnce(conditions, id)) cond.referencedEntities(out)
            }
        }
        return out
    }

    /**
     * The entity entries that pass [raw]'s filter against [lookup], in config order, with `state_filter` and
     * `conditions` stripped so they can be passed directly to the inner card (`hui-entity-filter-card.ts` `update`).
     */
    fun passingEntities(raw: JSONObject, lookup: (String) -> EntityState?): List<JSONObject> {
        val passing = ArrayList<JSONObject>()
        val list = raw.optJSONArray("entities") ?: JSONArray()
        for (i in 0 until list.length()) {
            val conf = when (val e = list.opt(i)) {
                is String -> JSONObject().put("entity", e)
                is JSONObject -> e
                else -> continue
            }
            // A row with its own `type` (a divider, a section) isn't an entity: processConfigEntities keeps it, and
            // `hass.states[undefined]` filters it out.
            val id = conf.text("entity").takeIf { !conf.has("type") } ?: continue
            val obj = lookup(id) ?: continue
            val conditions = conf.optJSONArray("conditions") ?: raw.optJSONArray("conditions")
            val filters = conf.optJSONArray("state_filter") ?: raw.optJSONArray("state_filter")
            val pass = when {
                conditions != null && !conf.has("state_filter") -> aimedOnce(conditions, id).all { it.evaluate(lookup) }
                filters != null -> (0 until filters.length()).any { meets(obj, filters.opt(it)) }
                else -> true
            }
            if (pass) passing += stripFilterKeysOne(conf)
        }
        return passing
    }

    /** Builds the inner card config (`{type: "entities", ...config.card, entities: passing}`) for [passing]. */
    fun buildInnerCard(raw: JSONObject, passing: List<JSONObject>): CardConfig {
        val inner = JSONObject().put("type", "entities").put("entities", JSONArray())
        raw.optJSONObject("card")?.let { c -> c.keys().forEach { k -> inner.put(k, c.get(k)) } }
        val arr = JSONArray()
        for (e in passing) arr.put(e)
        inner.put("entities", arr)
        return LovelaceParser.parseCard(inner)
    }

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
        val passing = passingEntities(raw, lookup)
        val inner = JSONObject().put("type", "entities").put("entities", JSONArray())
        raw.optJSONObject("card")?.let { c -> c.keys().forEach { k -> inner.put(k, c.get(k)) } }
        if (passing.isNotEmpty() || raw.opt("show_empty") != false) {
            val arr = JSONArray()
            for (e in passing) arr.put(e)
            inner.put("entities", arr)
        }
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
        val op = if (f != null) f.text("operator").orEmpty() else "=="
        var value: Any? = if (f != null) f.opt("value") else filter
        val attr = f?.text("attribute")
        var state: Any? = if (attr != null) obj.attributes[attr] else obj.state
        fun num(v: Any?): Double? = when (v) {
            is Number -> v.toDouble().takeIf { !it.isNaN() }
            is String -> v.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()?.takeIf { !it.isNaN() }
            else -> null
        }
        if (op == "==" || op == "!=") {
            val nv = num(value)
            val ns = num(state)
            if (nv != null && ns != null) { value = nv; state = ns }
        }
        fun same(a: Any?, b: Any?) = if (a is Number && b is Number) a.toDouble() == b.toDouble() else a == b
        // JavaScript's relational operators: numbers when both read as numbers, else strings compared as strings.
        fun compare(): Int? {
            val a = num(state); val b = num(value)
            if (a != null && b != null) return a.compareTo(b)
            if (state is String && value is String) return (state as String).compareTo(value as String)
            return null
        }
        // `value.map((val) => \`${val}\`)`: a whole number as JavaScript writes it, without ".0".
        fun strings(v: JSONArray): List<String> = (0 until v.length()).map {
            v.opt(it).let { x -> if (x is Number && x.toDouble() == Math.floor(x.toDouble())) x.toLong().toString() else x.toString() }
        }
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
                if (state == null) false
                else runCatching {
                    Regex(re).containsMatchIn(
                        if (state is JSONObject || state is JSONArray || state is Map<*, *> || state is List<*>) JSONObject.wrap(state).toString()
                        else state.toString(),
                    )
                }.getOrDefault(false)
            } ?: false
            else -> false
        }
    }
}
