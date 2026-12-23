/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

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

    /** A listener must also follow rules nested inside a group, even if a sibling currently decides the result. */
    private fun anyLeaf(matches: (VisibilityCondition) -> Boolean): Boolean = when (this) {
        is And -> conditions.any { it.anyLeaf(matches) }
        is Or -> conditions.any { it.anyLeaf(matches) }
        is Not -> conditions.any { it.anyLeaf(matches) }
        else -> matches(this)
    }

    fun dependsOnTime(): Boolean = anyLeaf { it is Time }
    fun dependsOnUser(): Boolean = anyLeaf { it is User }
    fun dependsOnScreen(): Boolean = anyLeaf { it is Screen }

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
        internal fun jsString(v: Any?): String = when (v) {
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

        /**
         * The condition's target: core's `entity_id` before Lovelace's `entity`, as HA's frontend reads it, else [host],
         * the entity of the card or badge the condition is on (`addEntityToCondition`).
         */
        private fun conditionEntity(o: JSONObject, host: String?): String =
            o.text("entity_id")?.trim()?.ifEmpty { null } ?: o.text("entity")?.trim()?.ifEmpty { null } ?: host?.takeIf { !o.has("entity_id") }.orEmpty()

        /** A numeric bound: a number (or numeric string), or else the entity id whose state is the bound. */
        private fun bound(o: JSONObject, key: String): Pair<Double?, String?> {
            if (!o.has(key) || o.isNull(key)) return null to null
            val v = o.opt(key)
            if (v is Number) return v.toDouble().takeIf { !it.isNaN() } to null
            val text = v.toString().trim()
            text.toDoubleOrNull()?.let { return it to null }
            return null to text.takeIf { ENTITY_ID.matches(it) }
        }

        /** A state condition's `state` or `state_not`: one value or a list, an empty one kept; null when absent or null. */
        private fun stateOperand(o: JSONObject, key: String): List<String>? = if (o.isNull(key)) null else when (val v = o.opt(key)) {
            is JSONArray -> (0 until v.length()).mapNotNull { i -> v.opt(i)?.takeIf { it != JSONObject.NULL }?.toString() }
            else -> listOf(v.toString())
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

        fun parseList(arr: JSONArray?, host: String? = null): List<VisibilityCondition> {
            if (arr == null) return emptyList()
            val out = ArrayList<VisibilityCondition>(arr.length())
            for (i in 0 until arr.length()) {
                // A non-object entry is a condition we can't read: fail closed rather than drop it.
                out += arr.optJSONObject(i)?.let { parse(it, host) } ?: Unknown(arr.opt(i)?.toString().orEmpty())
            }
            return out
        }

        /**
         * A group's `conditions`: a list, or one condition object (HA takes either). Absent is an empty group; any
         * other value is unreadable (null), never an empty group that shows the card.
         */
        private fun parseGroup(o: JSONObject, host: String?): List<VisibilityCondition>? = when (val c = o.opt("conditions")) {
            null, JSONObject.NULL -> emptyList()
            is JSONArray -> parseList(c, host)
            is JSONObject -> listOf(parse(c, host))
            else -> null
        }

        /** Parses one condition. Anything Vitro can't evaluate becomes [Unknown], which hides the card. */
        fun parse(o: JSONObject, host: String? = null): VisibilityCondition {
            val condName = o.text("condition") ?: "state" // HA: a null condition is a state one
            return when (condName) {
                "state" -> {
                    val entity = conditionEntity(o, host).ifEmpty { return Unknown(condName) }
                    // checkStateCondition's `state ?? state_not`: with a `state`, `state_not` isn't read; an empty list
                    // stays one (`state: []` matches nothing, `state_not: []` everything).
                    val st = stateOperand(o, "state")
                    val not = if (st != null) null else stateOperand(o, "state_not") ?: return Unknown(condName)
                    State(entity, st, not, o.text("attribute")?.trim()?.ifEmpty { null })
                }
                "numeric_state" -> {
                    val entity = conditionEntity(o, host).ifEmpty { return Unknown(condName) }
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
                "and" -> And(parseGroup(o, host) ?: return Unknown(condName))
                "or" -> Or(parseGroup(o, host) ?: return Unknown(condName))
                "not" -> Not(parseGroup(o, host) ?: return Unknown(condName))
                else -> Unknown(condName)
            }
        }
    }
}
