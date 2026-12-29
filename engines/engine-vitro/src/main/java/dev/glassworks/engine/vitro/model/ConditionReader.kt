/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.model.VisibilityCondition.By
import dev.glassworks.engine.vitro.model.VisibilityCondition.Never
import dev.glassworks.engine.vitro.model.VisibilityCondition.NumericState
import dev.glassworks.engine.vitro.model.VisibilityCondition.State
import dev.glassworks.engine.vitro.model.VisibilityCondition.Unknown
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * Reads conditions as they're written, once, into the form [VisibilityCondition] checks on every change: whose they are to
 * check (HA's `translate.ts`: `isServerCondition`), which entities and values they compare, and what an unfinished or a
 * mistaken one comes to. Core turns down what its schema doesn't take (`config_validation.py`): an [Unknown] with
 * [Unknown.turnedDown]. ConditionsLikeHaTest compares all of it with HA's own code. [by]: who checks them.
 */
internal class ConditionReader(private val by: By) {
    /** [host]: the entity of the card or badge the conditions are on, for one that names none (`addEntityToCondition`). */
    fun list(arr: JSONArray?, host: String?): List<VisibilityCondition> =
        if (arr == null) emptyList() else (0 until arr.length()).map { i ->
            when (val c = arr.opt(i)) {
                is JSONObject -> one(c, host)
                is JSONArray -> Unknown(c.toString())
                else -> VisibilityCondition.Stray(c?.toString().orEmpty())
            }
        }

    fun one(o: JSONObject, host: String?): VisibilityCondition {
        // The page takes a `condition` with nothing after it as a state one, but core gets it as it is.
        val name = o.text("condition") ?: if (by == By.CORE && o.has("condition")) return turnedDown("state") else "state"
        return when (name) {
            "state" -> state(o, host)
            "numeric_state" -> numeric(o, host)
            "screen" -> VisibilityCondition.Screen(o.text("media_query").orEmpty())
            "view_columns" -> columns(o)
            "user" -> user(o.opt("users"))
            "time" -> time(o)
            "and", "or", "not" -> group(name, o, host)
            else -> Unknown(name)
        }
    }

    private fun turnedDown(name: String) = Unknown(name, turnedDown = true)

    /** `entity_id` before `entity`, as the page reads them, else [host]; "" for none. */
    private fun entity(o: JSONObject, host: String?): Any =
        o.opt("entity_id")?.takeIf(::jsTruthy) ?: o.opt("entity")?.takeIf(::jsTruthy) ?: host?.takeIf { !o.has("entity_id") }.orEmpty()

    /** The attribute the page reads: none for an empty one. */
    private fun attribute(o: JSONObject): String? = o.opt("attribute")?.takeIf(::jsTruthy)?.let { VisibilityCondition.jsString(plain(it)) }

    /** What's under [key]: one value or a list, each as it's typed; null when absent or null. */
    private fun values(o: JSONObject, key: String): List<Any?>? = if (o.isNull(key)) null else when (val v = plain(o.opt(key))) {
        is List<*> -> v
        else -> listOf(v)
    }

    private fun state(o: JSONObject, host: String?): VisibilityCondition {
        val raw = entity(o, host)
        val entity = VisibilityCondition.jsString(plain(raw))
        val states = values(o, "state")
        // `state ?? state_not`: with a `state`, `state_not` isn't read. An empty list stays one, and matches nothing.
        val not = if (states != null) null else values(o, "state_not")
        val finished = states != null || not != null
        val coreForm = o.has("entity_id")
        val names = (states.orEmpty() + values(o, "state_not").orEmpty()).any { it is String && CoreRules.namesAnEntity(it) }
        val pages = by != By.CORE || !(coreForm && o.has("condition")) && (o.has("attribute") || names)
        return when {
            pages && (!finished || by == By.BUBBLE && entity.isEmpty()) -> Never(cores = false)
            pages -> State(entity, states, not, attribute(o), pages = true, alone = names && o.opt(if (states != null) "state" else "state_not") is String)
            coreForm -> coresState(o)
            raw == "" || !o.has("state") && !o.has("state_not") -> Never(cores = true)
            // Without an attribute core's schema takes text alone: `state: 5`, or nothing after `state:`, is an error.
            else -> {
                val wanted = values(o, if (o.has("state")) "state" else "state_not")?.takeIf { v -> v.all { it is String } } ?: return turnedDown("state")
                val ids = CoreRules.entityIds(plain(raw)) ?: return turnedDown("state")
                State(entity, wanted.takeIf { o.has("state") }, wanted.takeIf { !o.has("state") }, pages = false, ids = ids)
            }
        }
    }

    /** A `state` condition written as core's automations are: core gets it as it is, and knows no `entity` or `state_not`. */
    private fun coresState(o: JSONObject): VisibilityCondition {
        val attribute = o.opt("attribute")
        val raw = plain(o.opt("entity_id"))
        val ids = CoreRules.entityIds(raw)
        val wanted = values(o, "state") ?: listOf(null)
        val taken = ids != null && !o.has("entity") && !o.has("state_not") && o.has("state") &&
            if (o.has("attribute")) attribute is String else wanted.all { it is String }
        return if (taken) State(VisibilityCondition.jsString(raw), wanted, null, attribute as? String, pages = false, ids = ids.orEmpty()) else turnedDown("state")
    }

    private fun numeric(o: JSONObject, host: String?): VisibilityCondition {
        val raw = entity(o, host)
        val entity = VisibilityCondition.jsString(plain(raw))
        if (by == By.CORE && o.has("entity_id")) return coresNumeric(o)
        val (above, aboveEntity) = pagesBound(plain(o.opt("above")))
        val (below, belowEntity) = pagesBound(plain(o.opt("below")))
        if (by == By.BUBBLE && entity.isEmpty()) return Never(cores = false)
        if (by != By.CORE || aboveEntity != null || belowEntity != null) {
            return NumericState(entity, above, below, aboveEntity, belowEntity, attribute(o), pages = true)
        }
        // `translateNumericBound`: nothing is above infinity, and everything is above minus infinity.
        if (raw == "" || above == Double.POSITIVE_INFINITY || below == Double.NEGATIVE_INFINITY) return Never(cores = true)
        val lo = above?.takeIf { it.isFinite() }
        val hi = below?.takeIf { it.isFinite() }
        val attribute = o.opt("attribute")
        // With no bound left it asks a template whether it's a number, which has no schema to fail.
        if (lo == null && hi == null) {
            // A list fails there all the same, as an entity that's gone does with a bound.
            if (raw !is String) return NumericState(entity, 0.0, null, pages = false, ids = listOf(""))
            return NumericState(entity, null, null, attribute = if (o.has("attribute")) attribute as? String ?: "" else null, pages = false, ids = listOf(entity.lowercase(Locale.ROOT)))
        }
        val ids = CoreRules.entityIds(plain(raw))
        if (ids == null || o.has("attribute") && attribute !is String) return turnedDown("numeric_state")
        return NumericState(entity, lo, hi, attribute = attribute as? String, pages = false, ids = ids)
    }

    /** [coresState]'s counterpart: a bound is what Python reads as a number, or an entity of a few domains. */
    private fun coresNumeric(o: JSONObject): VisibilityCondition {
        val raw = plain(o.opt("entity_id"))
        val ids = CoreRules.entityIds(raw)
        val bounds = listOf("above", "below").map { key -> if (o.has(key)) CoreRules.bound(plain(o.opt(key))) ?: return turnedDown("numeric_state") else null }
        val attribute = o.opt("attribute")
        if (ids == null || o.has("entity") || bounds.all { it == null } || o.has("attribute") && attribute !is String) return turnedDown("numeric_state")
        val (above, below) = bounds
        return NumericState(
            VisibilityCondition.jsString(raw), above as? Double, below as? Double, above as? String, below as? String, attribute as? String, pages = false, ids = ids,
        )
    }

    /** `Number(v)`, or else the entity whose state is the bound; neither says nothing, as in HA. */
    private fun pagesBound(v: Any?): Pair<Double?, String?> {
        if (v == null) return null to null
        val number = VisibilityCondition.jsToNumber(v)
        return number to (v as? String)?.takeIf { number == null && CoreRules.isEntityId(it) }
    }

    /** JavaScript's `>=` / `<=` against a number or numeric text; a limit that's neither can't be told. */
    private fun columns(o: JSONObject): VisibilityCondition {
        fun limit(key: String): Double? = if (o.isNull(key)) null else VisibilityCondition.jsToNumber(plain(o.opt(key))) ?: Double.NaN
        val min = limit("min")
        val max = limit("max")
        return if (min?.isNaN() == true || max?.isNaN() == true) Unknown("view_columns") else VisibilityCondition.ViewColumns(min, max)
    }

    /** `users.includes(id)`: of a list, or of one text, which has the user where the text has their id. Nobody is in no list. */
    private fun user(users: Any?): VisibilityCondition = when (users) {
        is JSONArray -> VisibilityCondition.User((0 until users.length()).mapNotNull { users.opt(it) as? String })
        is String -> VisibilityCondition.User(emptyList(), text = users)
        else -> VisibilityCondition.User(emptyList())
    }

    /** `check_time.ts`. A time may also name an input_datetime; Vitro can't read those, and the card stays hidden. */
    private fun time(o: JSONObject): VisibilityCondition {
        val after = o.text("after")?.let { VisibilityCondition.parseTimeOfDay(it) ?: return Unknown("time") }
        val before = o.text("before")?.let { VisibilityCondition.parseTimeOfDay(it) ?: return Unknown("time") }
        val days: Set<Int>? = when (val v = o.opt("weekdays")) {
            is JSONArray -> if (v.length() == 0) null else (0 until v.length()).mapNotNull { (v.opt(it) as? String)?.let(WEEKDAYS::get) }.toSet()
            is String -> if (v.isEmpty()) null else WEEKDAYS.filterKeys { it in v }.values.toSet()
            else -> null
        }
        return VisibilityCondition.Time(after, before, days)
    }

    /**
     * `if (!condition.conditions) return true`: a group without the key holds, whichever it is. Its conditions are a list, or
     * one as a mapping; anything else can't be read, and is never an empty group that shows the card.
     */
    private fun group(name: String, o: JSONObject, host: String?): VisibilityCondition {
        if (!o.has("conditions")) return VisibilityCondition.And(emptyList())
        if (o.isNull("conditions")) return VisibilityCondition.NoConditions(name)
        val conditions = when (val c = o.opt("conditions")) {
            is JSONArray -> list(c, host)
            is JSONObject -> listOf(one(c, host))
            else -> return Unknown(name)
        }
        return when (name) {
            "and" -> VisibilityCondition.And(conditions)
            "or" -> VisibilityCondition.Or(conditions)
            else -> VisibilityCondition.Not(conditions)
        }
    }

    private companion object {
        val WEEKDAYS = mapOf(
            "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY, "wed" to Calendar.WEDNESDAY,
            "thu" to Calendar.THURSDAY, "fri" to Calendar.FRIDAY, "sat" to Calendar.SATURDAY, "sun" to Calendar.SUNDAY,
        )

        /** A JSON value as an entity's attributes hold it: a list and a map of plain values, and null for JSON's. */
        fun plain(v: Any?): Any? = when (v) {
            null, JSONObject.NULL -> null
            is JSONArray -> (0 until v.length()).map { plain(v.opt(it)) }
            is JSONObject -> v.keys().asSequence().associateWith { plain(v.opt(it)) }
            else -> v
        }
    }
}

/** What core makes of a value: its schema's entity ids and bounds (`config_validation.py`), and Python's own numbers and `==`. */
internal object CoreRules {
    private val INPUTS = setOf("input_select", "input_text", "input_number", "input_boolean", "input_datetime")
    private val BOUND_DOMAINS = setOf("input_number", "number", "sensor", "zone")
    private val PY_NUMBER = Regex("""[+-]?([0-9](_?[0-9])*(\.([0-9](_?[0-9])*)?)?|\.[0-9](_?[0-9])*)([eE][+-]?[0-9](_?[0-9])*)?""")
    private val PY_WORD = Regex("""([+-]?)(inf|infinity|nan)""", RegexOption.IGNORE_CASE)

    /** The page's `isValidEntityId`: `^(\w+)\.(\w+)$`, with no regex, as every condition's values go through it. */
    fun isEntityId(v: String): Boolean {
        val dot = v.indexOf('.')
        return dot > 0 && dot < v.length - 1 && v.indices.all { it == dot || v[it].let { c -> c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' } }
    }

    /** Core's `VALID_ENTITY_ID`: in lower case, with no `_` at either end of the domain or the name, and never two together. */
    fun isCoreEntityId(v: String): Boolean =
        isEntityId(v) && v.none { it in 'A'..'Z' } && v.first() != '_' && v.last() != '_' && "__" !in v && "_." !in v && "._" !in v

    /** `isEntityReference`: an entity's id, and no number. */
    fun namesAnEntity(v: String): Boolean = isEntityId(v) && VisibilityCondition.jsToNumber(v) == null

    /** Only an input helper's own state stands in for its name in core's `state` condition (`INPUT_ENTITY_ID`). */
    fun isInput(v: Any?): Boolean = v is String && v.startsWith("input_") && isCoreEntityId(v) && v.substringBefore('.') in INPUTS

    /** `entity_ids_or_uuids`: a list, or one text with commas, in lower case; null for what isn't one (an id of core's registry can't be told). */
    fun entityIds(v: Any?): List<String>? {
        val each = when (v) {
            is String -> v.split(',').map { it.trim() }
            is List<*> -> v.map { it as? String ?: return null }
            else -> return null
        }
        return each.map { it.lowercase(Locale.ROOT) }.takeIf { ids -> ids.all(::isCoreEntityId) }
    }

    /** A bound of core's `numeric_state`: a number as a [Double], an entity as its id, or null for what the schema turns down. */
    fun bound(v: Any?): Any? = float(v) ?: entityIds(v as? String)?.singleOrNull()?.takeIf { it.substringBefore('.') in BOUND_DOMAINS }

    /** Python's `float(v)`, or null where it raises. */
    fun float(v: Any?): Double? = when (v) {
        is Boolean -> if (v) 1.0 else 0.0
        is Number -> v.toDouble()
        is String -> v.trim().let { t ->
            if (PY_NUMBER.matches(t)) t.replace("_", "").toDoubleOrNull() else PY_WORD.matchEntire(t)?.destructured?.let { (sign, word) ->
                if (word.equals("nan", ignoreCase = true)) Double.NaN else if (sign == "-") Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
            }
        }
        else -> null
    }

    /** Python's `==` between an attribute and a condition's value: text only with text, `1`, `1.0` and `true` alike. */
    fun same(a: Any?, b: Any?): Boolean = when (b) {
        is Number, is Boolean -> (a is Number || a is Boolean) && float(a) == float(b)
        is List<*> -> a is List<*> && a.size == b.size && a.indices.all { same(a[it], b[it]) }
        is Map<*, *> -> a is Map<*, *> && a.keys == b.keys && b.all { (k, v) -> same(a[k], v) }
        else -> a == b
    }
}
