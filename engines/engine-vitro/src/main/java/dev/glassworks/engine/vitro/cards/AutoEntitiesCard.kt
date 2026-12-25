/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.os.SystemClock
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.model.jsTruthy
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.jsDateMs
import dev.glassworks.engine.vitro.model.AutoEntitiesConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.model.VisibilityCondition
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.ui.releaseIslandsIn
import dev.glassworks.engine.vitro.ui.endOnDrop
import dev.glassworks.i18n.Catalog
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private val T = Catalog("vitro")

/**
 * auto-entities' filter, sort and value rules over [EntityState]s. Pure, so it is tested off-device.
 *
 * Rules (`filter.include` / `filter.exclude`) match on `domain`, `entity_id`, `state`, `name`, `attributes`,
 * `group`, `integration`, and the `not` / `or` / `and` combinators. Values are exact, `*` globs, `/regex/`, or a
 * comparison (`< 5`, `>= 20`, `!= off`, `== on`). A rule with a key Vitro can't evaluate (`area`, `device`, `label`,
 * `template`, …) matches nothing, so an include never widens to everything. Nor does one with `entity`, a key
 * auto-entities itself doesn't know (`RULES[rule]?.(…) ?? (() => false)`), and there `not` makes it match everything.
 * That is inside `not`, `or` and `and`: in an entry's own keys the card refuses it ([AutoEntitiesConfig.unknownRule]).
 *
 * As auto-entities 1.16.1 does (`src/main.ts`, `src/filter.ts`, `src/match.ts`): each include rule walks every
 * entity in the order HA's frontend holds them in `hass.states` ([EntityStore.ordered]), so its matches come in that
 * order until a `sort` says otherwise; and an entity HA has no state for never matches a rule.
 */
object AutoEntitiesFilter {
    /** Row types auto-entities ignores when deciding `empty` (`main.ts:23,289-290`). */
    private val HIDDEN_TYPES = setOf("section", "divider")

    /**
     * One matched entity and the `options` its include rule gives its row or card, or a pass-through row without an
     * `entity` (a `section` or `divider` row in `entities:` or `filter.include`, [passthrough] non-null).
     */
    data class Match(val entityId: String, val options: JSONObject?, val passthrough: JSONObject? = null) {
        val isEntity: Boolean get() = passthrough == null
        fun isHiddenRow(): Boolean = passthrough?.text("type") in HIDDEN_TYPES
    }

    /** The rule keys Vitro evaluates; the compatibility check reports the others. */
    internal val RULE_KEYS =
        setOf("domain", "entity_id", "state", "name", "attributes", "group", "integration", "entity", "not", "or", "and", "options", "sort")

    /** Sentinel distinguishing a missing attribute/property (`undefined` in JS) from an explicit `null`. */
    internal val UNDEFINED = Any()

    /** Input length cap for regex/glob matching, matching `EntityFilterConfig.MAX_REGEX_INPUT`. */
    internal const val MAX_REGEX_INPUT = 4096

    /** [states] in HA's `hass.states` order ([EntityStore.ordered]): unsorted matches keep it. */
    fun evaluate(
        raw: JSONObject,
        states: Collection<EntityState>,
        lookup: (String) -> EntityState?,
        now: () -> Long = VitroClock::now,
        formatState: (EntityState) -> String = HaStateDisplay::formatEntityState,
    ): List<Match> {
        val out = ArrayList<Match>()
        // Plain `entities:` first, as auto-entities lists them — passing through entries without `entity` (section/divider).
        raw.optJSONArray("entities")?.let { arr ->
            for (i in 0 until arr.length()) {
                when (val e = arr.opt(i)) {
                    is String -> e.trim().takeIf { it.isNotEmpty() }?.let { out += Match(it, null) }
                    is JSONObject -> {
                        val id = e.optString("entity", "").ifEmpty { null }
                        if (id != null) {
                            val opts = JSONObject(e.toString()).apply { remove("entity") }
                            out += Match(id, opts.takeIf { it.length() > 0 })
                        } else {
                            out += Match("", null, JSONObject(e.toString()))
                        }
                    }
                }
            }
        }
        val filter = raw.optJSONObject("filter") ?: JSONObject()
        val include = rules(filter.optJSONArray("include"))
        val exclude = rules(filter.optJSONArray("exclude"))
        // Not sorted: auto-entities filters `Object.keys(hass.states)`, in the order HA added them.
        val ordered = states.toList()
        for (rule in include) {
            // `main.ts:327`: an include entry carrying `type` (e.g. divider/section) is passed through verbatim.
            if (rule.has("type") && !rule.isNull("type")) {
                out += Match("", null, JSONObject(rule.toString()))
                continue
            }
            val opts = rule.optJSONObject("options")?.takeIf { it.length() > 0 }
            var ruleMatches = ordered.filter { matches(rule, it, lookup, now, formatState) }.map { Match(it.entityId, opts) }
            // A rule's own `sort` (and its `count`) applies to its matches before they join the others.
            rule.optJSONObject("sort")?.let { ruleMatches = sort(ruleMatches, it, lookup) }
            out += ruleMatches
        }
        // Include -> Exclude -> Global sort -> Unique -> Global pagination (`main.ts:360-390`).
        var result = out.filter { m ->
            if (!m.isEntity) true
            else {
                val s = lookup(m.entityId)
                s == null || exclude.none { matches(it, s, lookup, now, formatState) }
            }
        }
        val globalSort = raw.optJSONObject("sort")
        if (globalSort != null) result = sortOnly(result, globalSort, lookup)
        if (raw.optBoolean("unique", false)) result = dedupeUnique(result)
        if (globalSort != null) result = paginate(result, globalSort)
        return result
    }

    /** Deduplicates matches for `unique: true` (`compare_deep`), treating empty `{}` options as null. */
    internal fun dedupeUnique(list: List<Match>): List<Match> = list.distinctBy { m ->
        if (m.passthrough != null) "P|" + canonicalJson(m.passthrough)
        else "E|${m.entityId}|" + (m.options?.takeIf { it.length() > 0 }?.let(::canonicalJson) ?: "")
    }

    /** Order-independent JSON string for structural `unique: true` (`compare_deep`) comparisons. */
    private fun canonicalJson(v: Any?): String = when (v) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> v.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { k ->
            JSONObject.quote(k) + ":" + canonicalJson(v.opt(k))
        }
        is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { i -> canonicalJson(v.opt(i)) }
        is String -> JSONObject.quote(v)
        else -> v.toString()
    }

    private fun rules(arr: JSONArray?): List<JSONObject> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }

    fun matches(
        rule: JSONObject,
        s: EntityState,
        lookup: (String) -> EntityState?,
        now: () -> Long = VitroClock::now,
        formatState: (EntityState) -> String = HaStateDisplay::formatEntityState,
    ): Boolean {
        val keys = rule.keys().asSequence().toList()
        if (keys.none { it != "options" && it != "sort" }) return false
        for (k in keys) {
            val v = rule.opt(k)
            val ok = when (k) {
                "options", "sort" -> true
                "domain" -> matchValue(v, s.domain, now)
                "entity_id" -> matchValue(v, s.entityId, now)
                "state" -> matchValue(v, s.state, now) || matchValue(v, formatState(s), now)
                // The `friendly_name` attribute itself (`entity.attributes?.friendly_name`): an entity without one
                // has no name to match, never the one Vitro makes up from its id.
                "name" -> matchValue(v, if (s.attributes.containsKey("friendly_name")) s.attributes["friendly_name"] else UNDEFINED, now)
                "integration" -> matchValue(v, HaDisplay.platform(s.entityId) ?: UNDEFINED, now)
                "attributes" -> (v as? JSONObject)?.let { attrs ->
                    attrs.keys().asSequence().all { a -> matchValue(attrs.opt(a), attributeRaw(s, a.substringBefore(' ')), now) }
                } ?: false
                "group" -> (lookup(v?.toString().orEmpty())?.attributes?.get("entity_id") as? List<*>)?.any { it?.toString() == s.entityId } == true
                // `not` over a rule Vitro can't evaluate is no match either, never everything.
                "not" -> (v as? JSONObject)?.let { supported(it) && !matches(it, s, lookup, now, formatState) } ?: false
                "or" -> (v as? JSONArray)?.let { arr -> (0 until arr.length()).any { i -> arr.optJSONObject(i)?.let { matches(it, s, lookup, now, formatState) } == true } } ?: false
                "and" -> (v as? JSONArray)?.let { arr -> (0 until arr.length()).all { i -> arr.optJSONObject(i)?.let { matches(it, s, lookup, now, formatState) } == true } } ?: false
                else -> false
            }
            if (!ok) return false
        }
        return keys.all { it in RULE_KEYS }
    }

    /** True when every key of [rule], nested ones included, is one Vitro evaluates. */
    internal fun supported(rule: JSONObject): Boolean =
        // An empty rule, or one whose value has the wrong shape (`attributes: "x"`), matches nothing; negated it
        // would match everything.
        rule.keys().asSequence().any { it != "options" && it != "sort" } &&
            rule.keys().asSequence().all { k ->
                k in RULE_KEYS && when (k) {
                    "not" -> (rule.opt(k) as? JSONObject)?.let(::supported) ?: false
                    "or", "and" -> (rule.opt(k) as? JSONArray)?.let { arr ->
                        (0 until arr.length()).all { i -> arr.optJSONObject(i)?.let(::supported) ?: false }
                    } ?: false
                    "attributes" -> (rule.opt(k) as? JSONObject)?.let { a ->
                        a.keys().asSequence().all { val av = a.opt(it); av == null || av === JSONObject.NULL || isPattern(av) }
                    } ?: false
                    "options", "sort", "entity" -> true
                    // domain, entity_id, state, name, group, integration: one value to match (`state: null` or an object is no rule).
                    else -> isPattern(rule.opt(k))
                }
            }

    /**
     * A value a rule can match with: a scalar, and for a `/regex/` one that compiles. An invalid regex matches
     * nothing, so it can't be told apart from a valid miss once evaluated: under `not` it would match everything.
     */
    private fun isPattern(v: Any?): Boolean {
        if (v !is String) return v is Number || v is Boolean
        val pat = if (v.startsWith("$$")) v.substring(2) else v
        if (pat.startsWith("/") && pat.endsWith("/")) {
            val body = if (pat.length <= 2) "" else pat.substring(1, pat.length - 1)
            return compiled(body) != null
        }
        if ('*' in pat) {
            return if (pat.startsWith("/")) {
                val body = if (pat.length <= 2) "" else pat.substring(1, pat.length - 1)
                compiled(body) != null
            } else {
                globRegex(pat) != null
            }
        }
        return true
    }

    /**
     * A `*` glob as auto-entities' matcher turns it into a regex: `*` becomes `.*`, anchored at both ends, and
     * nothing else is escaped (its `.replace(/\./g, ".")` leaves a dot a dot, so `sensor.*` is `/^sensor..*$/`).
     * Null when that isn't a valid regex, which auto-entities can't build either. The end is `\z`: JS's `$` (no `m`
     * flag) is the very end, where Java's also matches before a final line break.
     */
    internal fun globRegex(glob: String): Regex? = compiled("^" + glob.replace("*", ".*") + "\\z")

    /** Compiled patterns by their source, [NO_REGEX] for one that doesn't compile: a rule is read per entity and refresh. */
    private val patterns = object : LinkedHashMap<String, Any>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Any>?) = size > 256
    }
    private val NO_REGEX = Any()

    /** [source] compiled once, or null when it isn't a valid regex. Any thread. */
    internal fun compiled(source: String): Regex? {
        val hit = synchronized(patterns) { patterns[source] }
        if (hit != null) return hit as? Regex
        val re = runCatching { Regex(source) }.getOrNull()
        synchronized(patterns) { patterns[source] = re ?: NO_REGEX }
        return re
    }

    /**
     * [re] found in [value]; false over [MAX_REGEX_INPUT] chars or when matching throws (a pattern whose match recurses
     * past the stack), so a config's pattern can't stall or crash the card's refresh.
     */
    internal fun found(re: Regex?, value: String): Boolean =
        re != null && value.length <= MAX_REGEX_INPUT && runCatching { re.containsMatchIn(value) }.getOrNull() == true

    /** Raw attribute value at pre-split [parts] (maps and indexed lists like `hs_color:1`), [UNDEFINED] when missing, or `null`. */
    internal fun attributeRawPath(s: EntityState, parts: Array<String>): Any? {
        var cur: Any? = s.attributes
        for (i in 0 until parts.size) {
            val part = parts[i]
            cur = when (cur) {
                is Map<*, *> -> {
                    if (!cur.containsKey(part)) return UNDEFINED
                    cur[part]
                }
                is List<*> -> {
                    val idx = part.toIntOrNull() ?: return UNDEFINED
                    if (idx !in cur.indices || idx.toString() != part) return UNDEFINED
                    cur[idx]
                }
                is JSONObject -> {
                    if (!cur.has(part)) return UNDEFINED
                    cur.opt(part)
                }
                is JSONArray -> {
                    val idx = part.toIntOrNull() ?: return UNDEFINED
                    if (idx !in 0 until cur.length() || idx.toString() != part) return UNDEFINED
                    cur.opt(idx)
                }
                else -> return UNDEFINED
            }
        }
        return if (cur === JSONObject.NULL) null else cur
    }

    /** Raw attribute value at `a:b` (maps and indexed lists like `hs_color:1`), [UNDEFINED] when missing, or `null`. */
    private fun attributeRaw(s: EntityState, key: String): Any? = attributeRawPath(s, key.split(':').toTypedArray())

    /** An attribute as text, `a:b` reaching into a nested map or list (for `sort: { method: attribute }`). */
    private fun attributeString(s: EntityState, key: String): String? {
        val raw = attributeRaw(s, key)
        return if (raw === UNDEFINED || raw == null) null else raw.toString()
    }

    internal val AGO_SUFFIX = Regex("""([mhd])\s+ago\s*$""", RegexOption.IGNORE_CASE)

    /** ECMA-262 `QuoteJSONString`: unlike Android's `JSONObject.quote`, never escapes `/` as `\/`. */
    private fun jsJsonQuote(s: String): String = buildString(s.length + 2) {
        append('"')
        for (i in 0 until s.length) {
            when (val c = s[i]) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c.code < 0x20) append("\\u%04x".format(Locale.ROOT, c.code)) else append(c)
            }
        }
        append('"')
    }

    /** JS `JSON.stringify` for `$$`-prefixed patterns (`match.ts:10-12`). */
    internal fun jsonStringify(v: Any?): Any? = when (v) {
        UNDEFINED -> UNDEFINED
        null, JSONObject.NULL -> "null"
        is Boolean -> v.toString()
        is Double -> if (v.isNaN() || v.isInfinite()) "null" else VisibilityCondition.jsNumber(v)
        is Float -> if (v.isNaN() || v.isInfinite()) "null" else VisibilityCondition.jsNumber(v.toDouble())
        is Number -> v.toString()
        is String -> jsJsonQuote(v)
        is JSONObject -> v.keys().asSequence().mapNotNull { k ->
            val x = jsonStringify(v.opt(k))
            if (x === UNDEFINED) null else jsJsonQuote(k) + ":" + x
        }.joinToString(",", "{", "}")
        is JSONArray -> (0 until v.length()).joinToString(",", "[", "]") { i ->
            val x = jsonStringify(v.opt(i))
            if (x === UNDEFINED) "null" else x.toString()
        }
        is Map<*, *> -> v.entries.filter { it.value !== UNDEFINED }.joinToString(",", "{", "}") { (k, x) ->
            jsJsonQuote(k.toString()) + ":" + jsonStringify(x)
        }
        is List<*> -> v.joinToString(",", "[", "]") { x -> if (x === UNDEFINED) "null" else jsonStringify(x).toString() }
        else -> jsJsonQuote(v.toString())
    }

    /** Parses a timestamp as JS `new Date(value).getTime()` (`null` -> 0 / 1970, `UNDEFINED` -> null/NaN, strings via [jsDateMs]). */
    internal fun parseTimestampMs(v: Any?): Long? = when (v) {
        UNDEFINED -> null
        null -> 0L
        is Boolean -> if (v) 1L else 0L
        is Number -> v.toDouble().takeIf { !it.isNaN() && !it.isInfinite() }?.toLong()
        is String -> jsDateMs(v)
        else -> null
    }

    /** JavaScript strict equality (`===`) for scalars (`match.ts:86,89`). */
    internal fun jsStrictEqual(a: Any?, b: Any?): Boolean = when {
        a === UNDEFINED || b === UNDEFINED -> a === b
        a == null || b == null -> a == null && b == null
        a is Number && b is Number -> a.toDouble() == b.toDouble()
        a is String && b is String -> a == b
        a is Boolean && b is Boolean -> a == b
        else -> false
    }

    /**
     * Exact port of auto-entities 1.16.1 `matcher` (`src/match.ts`): `$$` JSON.stringify, `/regex/` and unescaped `*`
     * globs, `N m/h/d ago` timestamp diffs, sequential `startsWith` numeric comparisons (`<=`, `>=`, `==`, `!=`, `<`,
     * `>`, `!`, `=`) via JS `parseFloat` without trimming leading spaces, and strict `===` fallback.
     */
    fun matchValue(pattern: Any?, value: Any?, now: () -> Long = VitroClock::now): Boolean =
        CompiledValueMatcher.compile(pattern).matches(value, now)

    private val ID_LISTS = setOf("calendar", "toggle-group")

    /**
     * The configured inner card wins. When its destination field is absent, each match supplies one row
     * (`entities` by default) or, under `card_param: cards`, a card built from the rule's `options`.
     */
    fun innerCard(raw: JSONObject, matches: List<Match>): CardConfig {
        val base = raw.optJSONObject("card")?.let { JSONObject(it.toString()) } ?: JSONObject()
        if (!base.has("type")) base.put("type", "entities")
        val param = AutoEntitiesConfig.generatedParam(raw) ?: return LovelaceParser.parseCard(base)
        val items = JSONArray()
        for (m in matches) {
            if (m.passthrough != null) {
                items.put(JSONObject(m.passthrough.toString()))
            } else if (param == "cards") {
                val card = m.options?.let { JSONObject(it.toString()) } ?: JSONObject()
                if (!card.has("type")) card.put("type", "tile")
                items.put(card.put("entity", m.entityId))
            } else {
                // Upstream's rows are objects, whatever made them (`entities[0].entity` in a style). These two cards
                // take ids alone: there the matches would show nothing.
                val row = m.options?.let { JSONObject(it.toString()) }
                items.put(if (row == null && base.text("type") in ID_LISTS) m.entityId else (row ?: JSONObject()).put("entity", m.entityId))
            }
        }
        base.put(param, items)
        return LovelaceParser.parseCard(base)
    }

    /** JavaScript `parseFloat(v)` semantics without regex/Matcher native allocation: parses leading decimal/Infinity prefix, else NaN. */
    internal fun jsParseFloat(v: Any?): Double = when (v) {
        null -> Double.NaN
        is Number -> v.toDouble()
        else -> parseJsFloatString(v.toString())
    }

    private fun parseJsFloatString(s: String): Double {
        val len = s.length
        var i = 0
        while (i < len && s[i].isWhitespace()) i++
        if (i >= len) return Double.NaN
        val start = i
        if (s[i] == '+' || s[i] == '-') i++
        if (i < len && s.regionMatches(i, Double.POSITIVE_INFINITY.toString(), 0, 8)) {
            return if (s[start] == '-') Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
        }
        val numStart = i
        var hasDigits = false
        while (i < len && s[i] in '0'..'9') { hasDigits = true; i++ }
        if (i < len && s[i] == '.') {
            i++
            while (i < len && s[i] in '0'..'9') { hasDigits = true; i++ }
        }
        if (!hasDigits) return Double.NaN
        if (i < len && (s[i] == 'e' || s[i] == 'E')) {
            val expStart = i
            i++
            if (i < len && (s[i] == '+' || s[i] == '-')) i++
            var expDigits = false
            while (i < len && s[i] in '0'..'9') { expDigits = true; i++ }
            if (!expDigits) i = expStart
        }
        if (i == numStart) return Double.NaN
        return s.substring(start, i).toDoubleOrNull() ?: Double.NaN
    }

    /** `sort: { method, reverse, numeric, ignore_case, attribute, first, count }`, matching auto-entities `sort.ts` & `main.ts`. */
    fun sort(list: List<Match>, sort: JSONObject, lookup: (String) -> EntityState?): List<Match> =
        paginate(sortOnly(list, sort, lookup), sort)

    /** Whether [sort] takes only some of its matches: `if (sort.count || sort.first)`, where the text "0" counts too. */
    internal fun takesSome(sort: JSONObject): Boolean = jsTruthy(sort.opt("count")) || jsTruthy(sort.opt("first"))

    /**
     * Pagination (`main.ts:352,386`): `slice(first ?? 0, first + (count ?? Infinity))`. With a text among the two, JavaScript's
     * `+` joins them: `first: 1, count: "2"` ends at 12.
     */
    internal fun paginate(list: List<Match>, sort: JSONObject): List<Match> {
        if (!takesSome(sort)) return list
        val first = sort.opt("first").takeUnless { it == null || it == JSONObject.NULL } ?: 0
        val count = sort.opt("count").takeUnless { it == null || it == JSONObject.NULL }
        fun number(v: Any): Double = when (v) {
            is Number -> v.toDouble()
            is String -> HaFormat.jsNumber(v) ?: 0.0
            else -> if (v == true) 1.0 else 0.0
        }
        val end = when {
            count == null -> Double.POSITIVE_INFINITY
            first is String || count is String -> number("$first$count")
            else -> number(first) + number(count)
        }
        /** A place as `slice` reads it: from the end when negative. */
        fun place(v: Double): Int = v.coerceIn(-1e9, 1e9).toInt().let { if (it < 0) it + list.size else it }.coerceIn(0, list.size)
        val from = place(number(first))
        return list.subList(from, place(end).coerceAtLeast(from))
    }

    /**
     * Ordering step of `get_sorter` (`sort.ts`): `none` or unset method leaves order untouched (never reverses);
     * `reverse` flips only the comparator so ties stay stable in input order; `numeric` compares two non-numeric
     * values lexicographically as strings rather than treating them as equal.
     */
    internal fun sortOnly(list: List<Match>, sort: JSONObject, lookup: (String) -> EntityState?): List<Match> {
        val method = sort.optString("method", "none")
        val attribute = sort.optString("attribute", "")
        if (method.isEmpty() || method == "none") return list
        val numeric = sort.optBoolean("numeric", false) || method == "last_changed" || method == "last_updated"
        val ignoreCase = sort.optBoolean("ignore_case", false)
        val reverse = sort.optBoolean("reverse", false)
        val lt = if (reverse) 1 else -1
        val gt = if (reverse) -1 else 1
        fun key(m: Match): Any? {
            if (!m.isEntity) return null
            val s = lookup(m.entityId) ?: return null
            return when (method) {
                "domain" -> s.entityId.substringBefore('.')
                "entity_id" -> s.entityId
                // `attributes.friendly_name || entity_id.split(".")[1]` (auto-entities' `src/sort.ts`).
                "name", "friendly_name" -> (s.attributes["friendly_name"] as? String)?.ifEmpty { null } ?: s.entityId.substringAfter('.')
                "state" -> s.state
                "attribute" -> attributeString(s, attribute)
                "last_changed" -> s.lastChanged
                "last_updated" -> s.lastUpdated
                else -> return null
            }
        }
        val supported = method in setOf("domain", "entity_id", "name", "friendly_name", "state", "attribute", "last_changed", "last_updated")
        if (!supported) return list
        // Read each key once before sorting: store updates on another thread must not mutate sort keys mid-sort.
        val collator = if (!numeric) java.text.Collator.getInstance(collationLocale()) else null
        return list.map { it to key(it) }.sortedWith { x, y ->
            var a: Any? = x.second
            var b: Any? = y.second
            if (ignoreCase) {
                if (a is String) a = a.lowercase(Locale.ROOT)
                if (b is String) b = b.lowercase(Locale.ROOT)
            }
            if (numeric) {
                val pa = jsParseFloat(a)
                val pb = jsParseFloat(b)
                if (!(pa.isNaN() && pb.isNaN())) {
                    a = if (pa.isNaN()) null else pa
                    b = if (pb.isNaN()) null else pb
                }
            }
            when {
                a == null && b == null -> 0
                a == null -> gt
                b == null -> lt
                numeric -> when {
                    a is Double && b is Double -> when {
                        a == b -> 0
                        a < b -> lt
                        else -> gt
                    }
                    else -> {
                        val sa = a.toString()
                        val sb = b.toString()
                        when {
                            sa == sb -> 0
                            sa < sb -> lt
                            else -> gt
                        }
                    }
                }
                else -> {
                    val cmp = collator!!.compare(a.toString(), b.toString())
                    if (cmp == 0) 0 else if (reverse) -cmp else cmp
                }
            }
        }.map { it.first }
    }

    /** The locale text sorts by: HA's frontend language ([HaLocale]), or the root locale's collation without one. */
    internal fun collationLocale(): Locale =
        HaLocale.current.language.takeIf { it.isNotBlank() }?.let { Locale.forLanguageTag(it) }?.takeIf { it.language.isNotEmpty() } ?: Locale.ROOT
}

/**
 * Native `custom:auto-entities`: filters every entity in the store with `filter.include` / `filter.exclude`,
 * orders them with `sort`, and fills the inner card's destination field if absent. It re-filters as states change
 * and rebuilds the inner card only when its contents or visibility change. `show_empty: false` still uses the filter result
 * when the inner card supplies its own list.
 */
class AutoEntitiesCardView(
    private val ctx: VitroCardContext,
    private val config: CardConfig,
    private val build: CardBuilder,
) : FrameLayout(ctx.context) {
    private val plan = CompiledAutoEntities(config.raw)
    private var signature: String? = null
    /**
     * A refresh is queued. Set on the socket's thread (a state lands) or the main one, cleared on the main one: a
     * compare-and-set, so a state landing as the queued refresh starts is never dropped by a stale `true`.
     */
    private val pending = AtomicBoolean(false)
    private val displayPending = AtomicBoolean(false)
    private val dirtyLock = Any()
    private val dirtyIds = HashSet<String>()
    private var dirtyAll = true
    private var unsubscribe: (() -> Unit)? = null
    private var unsubscribeDisplay: (() -> Unit)? = null
    private var lastDisplayGen: Int = ctx.store.displayGeneration
    @Volatile private var lastRefreshMs: Long = Long.MIN_VALUE
    private var cacheStamp: List<Any>? = null
    private val refreshTask = Runnable {
        pending.set(false)
        // Detached meanwhile: build nothing (its cards would subscribe and never detach); attaching refreshes.
        if (unsubscribe != null) {
            lastRefreshMs = SystemClock.uptimeMillis()
            refresh()
        }
    }
    private val displayRefreshTask = Runnable {
        displayPending.set(false)
        if (unsubscribe != null) refresh()
    }

    /** Count of refresh passes run by this card (tests). */
    internal var refreshCount: Int = 0
        private set

    /** Count of individual entity rule evaluations run across refreshes (tests). */
    internal val entitiesEvaluated: Int get() = plan.entitiesEvaluated

    /** Count of `formatEntityState` computations not served from the per-entity cache (tests). */
    internal val stateFormatMisses: Int get() = plan.stateFormatMisses

    /** The current filter results, even when the inner card supplies its own list. */
    var matchedEntities: List<String> = emptyList()
        private set

    /**
     * When true (default), hides with [GONE] when empty with `show_empty: false`, collapsing stack gaps as `hui-card`
     * does. Inside a `horizontal: true` `custom:vertical-stack-in-card` (which builds cards without `hui-card`), HA's
     * `<auto-entities>` stays `display: block` and holds its flex slot blank, so the stack sets this to false (#3377).
     */
    internal var collapseWhenEmpty: Boolean = true
        set(v) {
            field = v
            if (signature == "hidden") visibility = if (v) GONE else VISIBLE
        }

    /**
     * Runs on every inner card built from now on, and on the one shown now: an enclosing stack-in-card takes its
     * surface off a replacement as it did the first.
     */
    var onInnerBuilt: ((View) -> Unit)? = null
        set(v) {
            field = v
            if (v != null && childCount > 0) v(getChildAt(0))
        }

    init {
        // Listening before the first read: HA's snapshot is written on the socket's thread, and one that lands while
        // the card reads the store or builds its first match would otherwise reach no listener, leaving the card (and
        // its view's fallback check) on the empty store for good. Also listen to DISPLAY_KEY so translated `state`
        // rules re-filter when HA's translations or display settings arrive (`EntityStore.renotifyAll`).
        subscribeListeners()
        // Dropped without ever being attached (a view built out of the window): the listeners end then.
        endOnDrop { unsubscribeListeners() }
        // A first build that throws aborts the card before anything can detach it: its listeners go with it.
        try {
            refresh()
        } catch (t: Throwable) {
            unsubscribeListeners()
            throw t
        }
    }

    private fun subscribeListeners() {
        unsubscribe = ctx.store.subscribeAny { changed ->
            synchronized(dirtyLock) {
                if (!dirtyAll) dirtyIds.addAll(changed)
            }
            scheduleRefresh()
        }
        unsubscribeDisplay = ctx.store.subscribe(EntityStore.DISPLAY_KEY) { _ ->
            synchronized(dirtyLock) {
                dirtyAll = true
                dirtyIds.clear()
            }
            scheduleDisplayRefresh()
        }
    }

    private fun unsubscribeListeners() {
        ctx.main.removeCallbacks(refreshTask)
        ctx.main.removeCallbacks(displayRefreshTask)
        pending.set(false)
        displayPending.set(false)
        unsubscribe?.invoke()
        unsubscribe = null
        unsubscribeDisplay?.invoke()
        unsubscribeDisplay = null
        lastRefreshMs = Long.MIN_VALUE
        synchronized(dirtyLock) {
            dirtyAll = true
            dirtyIds.clear()
        }
        plan.clearCache()
        cacheStamp = null
    }

    private fun scheduleRefresh() {
        if (!pending.compareAndSet(false, true)) return
        val elapsed = SystemClock.uptimeMillis() - lastRefreshMs
        val delay = if (lastRefreshMs == Long.MIN_VALUE || elapsed >= REFRESH_COOLDOWN_MS) 0L else REFRESH_COOLDOWN_MS - elapsed
        if (delay == 0L) ctx.main.post(refreshTask) else ctx.main.postDelayed(refreshTask, delay)
    }

    private fun scheduleDisplayRefresh() {
        if (!displayPending.compareAndSet(false, true)) return
        ctx.main.post(displayRefreshTask)
    }

    /**
     * Re-runs the filter and updates the inner card if needed. A match Vitro doesn't draw natively
     * (the strict rule a config is checked by, [WebFallback.matchedReason]) is reported ([VitroCardContext.matchedNeedFrontend]):
     * the view goes to HA's frontend, as a view whose config holds such a row does. Until it's gone (a view with no
     * page stays), the card draws what it matched as it can.
     */
    fun refresh() {
        refreshCount++
        lastDisplayGen = ctx.store.displayGeneration
        val stamp = listOf<Any>(lastDisplayGen, HaLocale.current, HaLocale.timeZone().id, HaText.version)
        val displayChanged = cacheStamp != null && stamp != cacheStamp
        cacheStamp = stamp
        val dirty: Set<String>? = synchronized(dirtyLock) {
            if (dirtyAll) {
                dirtyAll = false
                dirtyIds.clear()
                null
            } else {
                HashSet(dirtyIds).also { dirtyIds.clear() }
            }
        }
        val matches = plan.evaluateIncremental(ctx.store, dirty, displayChanged, ctx.now) ?: return
        matchedEntities = matches.filter { it.isEntity }.map { it.entityId }
        val hidden = (matches.isEmpty() || matches.all { it.isHiddenRow() }) && !plan.showEmpty
        val sig = when {
            hidden -> "hidden"
            plan.generatedParam == null -> "fixed"
            else -> matches.joinToString("\n") { m ->
                if (m.passthrough != null) "P|" + m.passthrough.toString()
                else m.entityId + "|" + (m.options?.toString() ?: "")
            }
        }
        if (sig == signature) return
        signature = sig
        val replaced = if (childCount > 0) getChildAt(0) else null
        removeAllViews()
        // Built before the card was ever attached, it was never detached: its islands close and what it listens to
        // ends here.
        replaced?.let {
            releaseIslandsIn(it)
            releaseBuildListeners(it)
        }
        if (hidden) {
            visibility = if (collapseWhenEmpty) GONE else VISIBLE
            return
        }
        visibility = VISIBLE
        val innerConfig = AutoEntitiesFilter.innerCard(config.raw, matches)
        WebFallback.matchedReason(innerConfig)?.let { ctx.matchedNeedFrontend(config, it) }
        val inner = build(innerConfig)
        onInnerBuilt?.invoke(inner)
        addView(inner, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        // A new inner card may be one a culled masonry view must always draw (a camera, an island).
        dev.glassworks.engine.vitro.ui.ViewportCull.contentChanged(this)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        unsubscribeListeners()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (unsubscribe == null) {
            subscribeListeners()
            refresh()
        } else if (ctx.store.displayGeneration != lastDisplayGen) {
            refresh()
        }
    }

    companion object {
        /** auto-entities v1.16.1 `_updateCooldown`: at most one refresh every 500 ms, with a trailing run if changed. */
        internal const val REFRESH_COOLDOWN_MS = 500L
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:stack-in-card, custom:vertical-stack-in-card
// ---------------------------------------------------------------------------------------------------------------

internal object AutoEntitiesCardSpec : CardSpec(
    type = "custom:auto-entities",
    build = { AutoEntitiesCardView(ctx, card, childBuilder) },
    masonry = MasonrySize.Live { autoEntitiesSize() },
    // auto-entities 1.16.1.
    configError = { if (!truthy("filter") && !truthy("entities")) "No filters specified." else AutoEntitiesConfig.unknownRule(raw) },
    optionCheck = {
        if (AutoEntitiesConfig.hasUnsafeRegex(raw)) reasons += T("vitro.fallback.autoEntitiesNestedRegex")
        if (AutoEntitiesConfig.hasDynamicOptions(raw)) reasons += T("vitro.fallback.autoEntitiesDynamicOptions")
    },
)
