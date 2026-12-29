/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.compat.NativeOptions
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject

/** HA's `hui-entity-filter-card`: the card it builds around the entities that pass the filter. */
object EntityFilterConfig {
    /** Sentinel distinguishing a missing attribute/value (`undefined` in JS) from an explicit JSON `null`. */
    private val UNDEFINED = Any()

    /**
     * Upper bound on input length for a `state_filter` regex match. Android's `java.util.regex.Matcher` copies its
     * input via `toString()` into native ICU so a `CharSequence` time budget never runs on a panel; texts over 4096
     * characters count as no match instead (HA states are at most 255 characters, so only long attributes are affected).
     */
    private const val MAX_REGEX_INPUT = 4096

    /** Compiled `state_filter` regexes (256-entry LRU, [NO_REGEX] for invalid patterns) so patterns compile once. */
    private val regexCache = object : LinkedHashMap<String, Any>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>?) = size > 256
    }
    private val NO_REGEX = Any()

    /** How many times a `state_filter` regex pattern has been compiled (for tests). */
    @Volatile internal var regexCompilesForTests = 0

    /** One valid entity row of an `entity-filter` config, stripped once and paired with its pre-parsed filter rules. */
    class PreparedEntry(
        val entityId: String,
        val stripped: JSONObject,
        private val conditions: List<VisibilityCondition>?,
        private val filters: JSONArray?,
    ) {
        fun matches(lookup: (String) -> EntityState?, january: Boolean): Boolean {
            val obj = lookup(entityId) ?: return false
            return when {
                conditions != null -> conditions.all { it.evaluate(lookup, january = january) }
                filters != null -> (0 until filters.length()).any { meets(obj, filters.opt(it)) }
                else -> true
            }
        }
    }

    /**
     * `{type: "entities", ...config.card, entities}`: the inner `card` (an entities card unless it says otherwise),
     * with the filter's entities (without entity-filter's own `state_filter` and `conditions` keys so the inner card's
     * option rules validate only the row keys it actually owns).
     */
    fun innerCard(outer: CardConfig): CardConfig {
        val inner = outer.raw.optJSONObject("card")?.let { JSONObject(it.toString()) } ?: JSONObject()
        if (!inner.has("type")) inner.put("type", "entities")
        if (takesEntities(inner)) outer.raw.optJSONArray("entities")?.let { inner.put("entities", stripFilterKeys(it)) }
        return LovelaceParser.parseCard(inner)
    }

    /** Whether the card [inner] reads the `entities` it's given; one that doesn't is drawn without them ([NativeOptions.filterSingleCards]). */
    private fun takesEntities(inner: JSONObject): Boolean = inner.text("type") !in NativeOptions.filterSingleCards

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
     * Pre-parses [raw]'s valid entity rows once ([badge]: hui-entity-filter-badge's, whose `conditions` win over any
     * `state_filter`, and which shows no entity without either): each entry's `state_filter` and `conditions` are stripped once and
     * its conditions/filters resolved once so live refreshes only evaluate match flags without copying or serializing
     * JSON rows.
     */
    fun prepareEntries(raw: JSONObject, badge: Boolean = false): List<PreparedEntry> {
        val out = ArrayList<PreparedEntry>()
        val cardConditions = raw.optJSONArray("conditions")
        val cardFilters = raw.optJSONArray("state_filter")
        val list = raw.optJSONArray("entities") ?: JSONArray()
        for (i in 0 until list.length()) {
            val conf = when (val e = list.opt(i)) {
                is String -> JSONObject().put("entity", e)
                is JSONObject -> e
                else -> continue
            }
            // A row without an entity (a divider, a section) is kept by processConfigEntities, and `hass.states[undefined]`
            // filters it out. One with a `type` and an entity is filtered by it like any other.
            val id = conf.text("entity") ?: continue
            val entryConditions = conf.optJSONArray("conditions") ?: cardConditions
            val useConditions = entryConditions != null && (badge || !conf.has("state_filter"))
            val conditions = if (useConditions) aimedOnce(entryConditions!!, id) else null
            val filters = if (useConditions) null else conf.optJSONArray("state_filter") ?: cardFilters ?: if (badge) JSONArray() else null
            out += PreparedEntry(id, stripFilterKeysOne(conf), conditions, filters)
        }
        return out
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
        VisibilityCondition.parseList(JSONArray((0 until conditions.length()).mapNotNull { conditions.optJSONObject(it)?.let { c -> aimAt(c, id) } }), by = VisibilityCondition.By.PAGE)

    /**
     * Every entity id whose state change can affect which rows pass (`hui-entity-filter-card.ts` `_haveEntitiesChanged`):
     * every listed entity id, plus every entity referenced by card-level or per-entity `conditions` (including other
     * entities named in `entity` / `entity_id` and entity-id operands in `state` / `state_not` / `above` / `below`).
     * [badge]: a view's entity-filter badge ([prepareEntries]), whose entities may each have a `visibility` too.
     */
    fun watchedEntities(raw: JSONObject, badge: Boolean = false): Set<String> {
        val out = LinkedHashSet<String>()
        val cardConditions = raw.optJSONArray("conditions")
        val list = raw.optJSONArray("entities") ?: JSONArray()
        for (i in 0 until list.length()) {
            val conf = when (val e = list.opt(i)) {
                is String -> JSONObject().put("entity", e)
                is JSONObject -> e
                else -> continue
            }
            val id = conf.text("entity") ?: continue
            out += id
            if (badge) VisibilityCondition.parseList(conf.optJSONArray("visibility")).forEach { it.referencedEntities(out) }
            val conditions = conf.optJSONArray("conditions") ?: cardConditions
            if (conditions != null && (badge || !conf.has("state_filter"))) {
                for (cond in aimedOnce(conditions, id)) cond.referencedEntities(out)
            }
        }
        return out
    }

    /**
     * The entity entries that pass [raw]'s filter against [lookup], in config order, with `state_filter` and
     * `conditions` stripped so they can be passed directly to the inner card (`hui-entity-filter-card.ts` `update`).
     */
    fun passingEntities(raw: JSONObject, january: Boolean, lookup: (String) -> EntityState?): List<JSONObject> =
        prepareEntries(raw).filter { it.matches(lookup, january) }.map { it.stripped }

    /** hui-entity-filter-card's `_baseCardConfig`: `{type: "entities", entities: [], ...config.card}`. */
    internal fun baseCard(raw: JSONObject): JSONObject {
        val inner = JSONObject().put("type", "entities").put("entities", JSONArray())
        raw.optJSONObject("card")?.let { c -> c.keys().forEach { k -> inner.put(k, c.get(k)) } }
        return inner.apply { if (!takesEntities(this)) remove("entities") }
    }

    /** Builds the inner card config (`{type: "entities", ...config.card, entities: passing}`) for [passing]. */
    fun buildInnerCard(raw: JSONObject, passing: List<JSONObject>): CardConfig {
        val inner = baseCard(raw)
        if (takesEntities(inner)) inner.put("entities", JSONArray().apply { passing.forEach(::put) })
        return LovelaceParser.parseCard(inner)
    }

    /**
     * The card hui-entity-filter-card builds once it has updated on the page (frontend 20261125.1,
     * `hui-entity-filter-card.ts` `update`, l. 152–224): `{type: "entities", entities: [], ...config.card}` with the
     * entities that pass, in config order. An entity passes when its state object exists and its `conditions` (else
     * the card's; each entity-less state or numeric_state condition aimed at it, `addEntityToCondition`) hold, or else
     * its `state_filter` (else the card's) has a filter it meets ([meets]), or else always. With none passing and
     * `show_empty: false` the card hides and keeps its empty card. [january]: 2027.1's reading of the conditions, as the
     * card on the page has it.
     */
    fun settledCard(outer: CardConfig, january: Boolean, lookup: (String) -> EntityState?): CardConfig {
        val raw = outer.raw
        val passing = passingEntities(raw, january, lookup)
        return if (passing.isNotEmpty() || raw.opt("show_empty") != false) buildInnerCard(raw, passing) else LovelaceParser.parseCard(baseCard(raw))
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

    /**
     * True when [pattern] contains a nested quantifier (`(a+)+`, `(a*)*`, `(a{1,5})+`) or an alternation inside a
     * repeated group (`(a|aa)+$`) that could cause catastrophic backtracking on Android's regex engine. Linear
     * single-pass scan over the pattern syntax (`?` does not repeat, so `(a|b)?x` and `^(on|off)$` stay safe).
     */
    fun hasNestedQuantifier(pattern: String): Boolean {
        val groupHasRepeatOrAlt = BooleanArray(64)
        var depth = 0
        var inCharClass = false
        var i = 0
        fun isRepeatAt(idx: Int): Boolean {
            if (idx >= pattern.length) return false
            val c = pattern[idx]
            return c == '*' || c == '+' || c == '{'
        }
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\\') {
                i += 2
                continue
            }
            if (inCharClass) {
                if (c == ']') inCharClass = false
                i++
                continue
            }
            when (c) {
                '[' -> inCharClass = true
                '(' -> {
                    if (depth < groupHasRepeatOrAlt.size) groupHasRepeatOrAlt[depth] = false
                    depth++
                }
                ')' -> {
                    if (depth > 0) {
                        depth--
                        val innerUnsafe = if (depth < groupHasRepeatOrAlt.size) groupHasRepeatOrAlt[depth] else true
                        val outerRepeat = isRepeatAt(i + 1)
                        if (innerUnsafe && outerRepeat) return true
                        if ((innerUnsafe || outerRepeat) && depth > 0 && depth - 1 < groupHasRepeatOrAlt.size) {
                            groupHasRepeatOrAlt[depth - 1] = true
                        }
                    }
                }
                '*', '+', '{', '|' -> {
                    if (depth > 0 && depth - 1 < groupHasRepeatOrAlt.size) groupHasRepeatOrAlt[depth - 1] = true
                }
            }
            i++
        }
        return false
    }

    /**
     * True when an `entity-filter` config contains a `regex` `state_filter` with nested quantifiers, so HA's frontend
     * handles potentially backtracking patterns instead of freezing the panel.
     */
    fun hasUnsafeRegex(raw: JSONObject): Boolean {
        fun hasIn(arr: JSONArray?): Boolean {
            if (arr == null) return false
            for (i in 0 until arr.length()) {
                val f = arr.optJSONObject(i) ?: continue
                if (f.text("operator") == "regex") {
                    val re = f.opt("value") as? String ?: continue
                    if (hasNestedQuantifier(re)) return true
                }
            }
            return false
        }
        if (hasIn(raw.optJSONArray("state_filter"))) return true
        val entities = raw.optJSONArray("entities") ?: return false
        for (i in 0 until entities.length()) {
            val e = entities.optJSONObject(i) ?: continue
            if (hasIn(e.optJSONArray("state_filter"))) return true
        }
        return false
    }

    private fun compiledRegex(pattern: String): Regex? {
        val hit = synchronized(regexCache) { regexCache[pattern] }
        if (hit != null) return hit as? Regex
        val compiled = runCatching { Regex(pattern) }.getOrNull()
        synchronized(regexCache) {
            val again = regexCache[pattern]
            if (again != null) return again as? Regex
            regexCompilesForTests++
            regexCache[pattern] = compiled ?: NO_REGEX
        }
        return compiled
    }

    private fun jsToString(v: Any?): String = when (v) {
        UNDEFINED -> "undefined"
        null -> "null"
        is JSONArray -> (0 until v.length()).joinToString(",") { i ->
            val item = v.opt(i)
            if (item == null || item === JSONObject.NULL) "" else jsToString(item)
        }
        is JSONObject -> VisibilityCondition.jsString(emptyMap<String, Any?>())
        else -> VisibilityCondition.jsString(v)
    }

    private fun toPrimitive(v: Any?): Any? = when (v) {
        UNDEFINED, null, is Number, is String, is Boolean -> v
        is JSONArray, is List<*>, is JSONObject, is Map<*, *> -> jsToString(v)
        else -> v.toString()
    }

    /** HA's `evaluateStateFilter` (`evaluate-filter.ts`): a value is `==`, an object names its operator and attribute. */
    fun meets(obj: EntityState, filter: Any?): Boolean {
        val f = filter as? JSONObject
        val op = if (f != null) f.text("operator").orEmpty() else "=="
        var value: Any? = when {
            f == null -> if (filter === JSONObject.NULL) null else filter
            !f.has("value") -> UNDEFINED
            else -> f.opt("value").let { if (it === JSONObject.NULL) null else it }
        }
        val attr = f?.text("attribute")
        var state: Any? = when {
            attr == null -> obj.state
            !obj.attributes.containsKey(attr) -> UNDEFINED
            else -> obj.attributes[attr].let { if (it === JSONObject.NULL) null else it }
        }
        // HA converts to Number only for `==` and `!=`, when both operands are numbers or non-blank numeric strings.
        fun isNumericForEq(v: Any?): Boolean = when (v) {
            is Number -> true
            is String -> v.trim().isNotEmpty() && VisibilityCondition.jsToNumber(v) != null
            else -> false
        }
        fun asEqNum(v: Any?): Double = when (v) {
            is Number -> v.toDouble()
            else -> VisibilityCondition.jsToNumber(v) ?: Double.NaN
        }
        if (op == "==" || op == "!=") {
            if (isNumericForEq(value) && isNumericForEq(state)) {
                value = asEqNum(value)
                state = asEqNum(state)
            }
        }
        fun strictEqual(a: Any?, b: Any?): Boolean = when {
            a === UNDEFINED || b === UNDEFINED -> a === b
            a == null || b == null -> a == null && b == null
            a is Number && b is Number -> a.toDouble() == b.toDouble()
            a is String && b is String -> a == b
            a is Boolean && b is Boolean -> a == b
            else -> a == b
        }
        // Plain JS relational comparison (ECMA-262): two strings compare lexicographically ("9" < "10" is false);
        // otherwise convert via Number(x) (null -> 0, undefined -> NaN -> false).
        fun compare(): Int? {
            val px = toPrimitive(state)
            val py = toPrimitive(value)
            if (px is String && py is String) return px.compareTo(py)
            if (px === UNDEFINED || py === UNDEFINED) return null
            val nx = VisibilityCondition.jsToNumber(px) ?: return null
            val ny = VisibilityCondition.jsToNumber(py) ?: return null
            if (nx.isNaN() || ny.isNaN()) return null
            // JS orders -0 and +0 equally. Double.compareTo sorts -0 first.
            return if (nx == ny) 0 else nx.compareTo(ny)
        }
        return when (op) {
            "==" -> strictEqual(state, value)
            "!=" -> !strictEqual(state, value)
            "<=" -> compare()?.let { it <= 0 } ?: false
            "<" -> compare()?.let { it < 0 } ?: false
            ">=" -> compare()?.let { it >= 0 } ?: false
            ">" -> compare()?.let { it > 0 } ?: false
            "in", "not in" -> {
                val hit = when (val v = value) {
                    is String -> v.contains(jsToString(state))
                    is JSONArray -> state is String && (0 until v.length()).any { idx ->
                        val item = v.opt(idx).let { if (it === JSONObject.NULL) null else it }
                        jsToString(item) == state
                    }
                    else -> return false
                }
                if (op == "in") hit else !hit
            }
            "regex" -> (value as? String)?.let { re ->
                if (hasNestedQuantifier(re)) return false
                val compiled = compiledRegex(re) ?: return false
                val text = when {
                    state === UNDEFINED -> "undefined"
                    state == null -> "null"
                    state is JSONObject || state is JSONArray || state is Map<*, *> || state is List<*> ->
                        JSONObject.wrap(state).toString()
                    else -> jsToString(state)
                }
                if (text.length > MAX_REGEX_INPUT) return false
                compiled.containsMatchIn(text)
            } ?: false
            else -> false
        }
    }
}
