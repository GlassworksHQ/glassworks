/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.VitroClock
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

sealed class VisibilityCondition {
    /**
     * HA's `state` condition. [states] and [statesNot] take one value or a list (`state: [playing, paused]`).
     * The single-value constructor keeps older call sites working. With [attribute] the condition compares that
     * attribute instead of the state. A value that names an entity also matches that entity's state, as in HA. A value
     * keeps its type (`state: 5`, `state: true`): HA compares it with text, so one that isn't text never matches.
     */
    data class State(
        val entity: String,
        val states: List<Any>? = null,
        val statesNot: List<Any>? = null,
        val attribute: String? = null,
        /** Written as core's automations are (`entity_id`): core alone checks it, by its own rules. */
        val coreForm: Boolean = false,
        val attributeKey: AttributeKey = if (attribute != null) AttributeKey.NAMED else AttributeKey.NONE,
        /** A null among what core gets as the values: its schema refuses that, while the page skips it (`state ?? state_not`). */
        val turnedDown: Boolean = false,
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
        /** As [State.coreForm]. */
        val coreForm: Boolean = false,
        val attributeKey: AttributeKey = if (attribute != null) AttributeKey.NAMED else AttributeKey.NONE,
    ) : VisibilityCondition()

    /**
     * How `attribute` is written. The page reads an empty one or a null as none, but one that's there at all makes a `state`
     * condition the page's; core has no attribute named "", and its schema refuses a null.
     */
    enum class AttributeKey { NONE, NULL, EMPTY, NAMED }
    data class Screen(val mediaQuery: String) : VisibilityCondition()
    /**
     * HA's `view_columns` condition (`validate-condition.ts`): the sections view's column count (as many as fit, at most
     * its `max_columns`) is at least [min] and at most [max]. True outside a sections view, which gives no count.
     */
    data class ViewColumns(val min: Double?, val max: Double?) : VisibilityCondition()
    data class And(val conditions: List<VisibilityCondition>) : VisibilityCondition()
    data class Or(val conditions: List<VisibilityCondition>) : VisibilityCondition()
    data class Not(val conditions: List<VisibilityCondition>) : VisibilityCondition()
    /**
     * An `and`, `or` or `not` ([name]) with `conditions: null`, a key with nothing after it in YAML. The page's own check lets it
     * pass; `translate.ts` sends core the group with an empty list, where only an `and` holds.
     */
    data class NoConditions(val name: String) : VisibilityCondition()
    /** HA's `user` condition: visible only to the listed user ids. */
    data class User(val users: List<String>) : VisibilityCondition()
    /**
     * HA's `time` condition. [after] and [before] are seconds from local midnight (0..86399); a window with
     * `after > before` runs overnight. [weekdays] holds [Calendar] day constants (null means every day).
     */
    data class Time(val after: Int?, val before: Int?, val weekdays: Set<Int>?) : VisibilityCondition()
    /**
     * A condition Vitro can't evaluate (`sun`, `template`, a malformed `state`, …). It always hides the card:
     * a hidden camera or alarm card must never appear because a condition was not understood. [turnedDown]: core gets it and
     * its schema refuses it (`state: null`), and with it all of its group.
     */
    data class Unknown(val condition: String, val turnedDown: Boolean = false) : VisibilityCondition()

    /** Who checks a condition, and so what a missing entity, an odd value or a group means. */
    enum class By {
        /**
         * HA's `ConditionEvaluatorController`: a card, badge, section, conditional element or row. What core can check is
         * core's (`isServerCondition`): a missing entity is an error there, which hides the card, also under a `not`. The rest,
         * an attribute or another entity's state in HA's older form, is the page's.
         */
        CORE,
        /** The page's own `checkConditionsMet`: an entity-filter's rows. A missing entity is `unknown`. */
        PAGE,
        /**
         * Bubble Card 3.4.3's `validate-condition.js`: a missing entity is `unavailable`, an attribute's number or `true`
         * matches one in the config, and a `not` holds only while none of its conditions does.
         */
        BUBBLE,
    }

    /** What a check reads besides the condition: the states, the window in CSS px, the user, the time and the view. */
    private class Now(
        val lookup: (String) -> EntityState?,
        val widthDp: Int,
        val heightDp: Int?,
        val userId: String?,
        val viewColumns: Int?,
        val by: By,
        clock: () -> Pair<Int, Int>,
    ) {
        /** The seconds from midnight and the weekday, read once and only for a `time` condition. */
        val clock by lazy(LazyThreadSafetyMode.NONE, clock)
        /** Core answered one of its parts with an error. */
        var failed = false
    }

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
        heightDp: Int? = null,
        by: By = By.PAGE,
    ): Boolean = holds(this, Now(lookup, widthDp, heightDp, userId, viewColumns, by) {
        val now = calendarAt(VitroClock.now())
        (nowSeconds ?: secondsOf(now)) to (weekday ?: now.get(Calendar.DAY_OF_WEEK))
    }, anErrorHides = false)

    /**
     * Three-valued: null when nobody can tell ([Unknown], a media query Vitro can't read, a condition core turns down). Null
     * stays null through a `not`, so negating one never turns it into permission to show a card; `and` with a false branch is
     * false, `or` with a true branch is true.
     */
    private fun evaluate3(now: Now): Boolean? = when {
        this is And || this is Or || this is Not -> group(now)
        now.by == By.CORE && isCores() -> byCore(now, listOf(this), any = false)
        else -> when (this) {
            is State -> if (now.by == By.BUBBLE) byBubble(now.lookup) else byPage(now)
            is NumericState -> byPage(now.lookup)
            is Screen -> evaluateMediaQuery(mediaQuery, now.widthDp, now.heightDp)
            // Bubble Card never lays out a view's columns, so there it always holds.
            is ViewColumns -> now.by == By.BUBBLE || now.viewColumns == null || now.viewColumns == 0 ||
                ((min == null || now.viewColumns >= min) && (max == null || now.viewColumns <= max))
            is User -> now.userId != null && now.userId in users
            is Time -> evaluateTime(now.clock.first, now.clock.second)
            is NoConditions -> true
            else -> null
        }
    }

    private val children: List<VisibilityCondition> get() = when (this) {
        is And -> conditions
        is Or -> conditions
        is Not -> conditions
        else -> emptyList()
    }

    /**
     * A group. For [By.CORE] as `splitConditionTree` cuts it: what core can check of its children goes there as one group with
     * the same operator, so one it won't take fails them all; the page adds the others.
     */
    private fun group(now: Now): Boolean? {
        if (now.by == By.CORE && isCores()) return byCore(now, listOf(this), any = false)
        val (cores, pages) = if (now.by == By.CORE) children.partition { it.isCores() } else emptyList<VisibilityCondition>() to children
        val results = pages.map { it.evaluate3(now) } + if (cores.isEmpty()) emptyList() else listOf(byCore(now, cores, any = this is Or))
        return when {
            this is Or -> or3(results)
            this is Not && now.by == By.BUBBLE -> or3(results)?.not()
            // HA negates the conjunction of the children (`!checkConditionsMet(conditions)`).
            this is Not -> and3(results)?.not()
            else -> and3(results)
        }
    }

    /** `isServerCondition`: core checks it, a group only when it checks all of it. */
    private fun isCores(): Boolean = when (this) {
        is State -> coreForm || attributeKey == AttributeKey.NONE && !namesAnEntity()
        is NumericState -> coreForm || aboveEntity == null && belowEntity == null
        is And, is Or, is Not -> children.all { it.isCores() }
        is NoConditions -> true
        is Unknown -> turnedDown
        else -> false
    }

    /** One `subscribe_condition` with [conditions] in it: null when core turns it down or can't answer it. */
    private fun byCore(now: Now, conditions: List<VisibilityCondition>, any: Boolean): Boolean? {
        val result = if (conditions.all { it.fitsCoresSchema() }) conditions.map { it.inCore(now.lookup) }.let { if (any) or3(it) else and3(it) } else null
        if (result == null) now.failed = true
        return result
    }

    /** Core's `and`, `or` and `not` leave an error out when another branch settles them, as [and3] and [or3] do. */
    private fun inCore(lookup: (String) -> EntityState?): Boolean? = when (this) {
        is State -> byCore(lookup)
        is NumericState -> byCore(lookup)
        is NoConditions -> name == "and"
        is Or -> or3(conditions.map { it.inCore(lookup) })
        is Not -> and3(conditions.map { it.inCore(lookup) })?.not()
        else -> and3(children.map { it.inCore(lookup) })
    }

    /** Whether core's schema takes it (`config_validation.py`); one it doesn't fails everything sent with it. */
    private fun fitsCoresSchema(): Boolean = when (this) {
        // Without an attribute a state is text alone. `state_not` is the page's own word, which `translate.ts` turns into a
        // `not` only in the page's form.
        is State -> attributeKey != AttributeKey.NULL && !(coreForm && states == null) &&
            (attributeKey != AttributeKey.NONE || !turnedDown && (states.orEmpty() + statesNot.orEmpty()).all { it is String })
        is Unknown -> false
        is NumericState -> attributeKey != AttributeKey.NULL && !(coreForm && above == null && below == null && aboveEntity == null && belowEntity == null)
        else -> children.all { it.fitsCoresSchema() }
    }

    /** `hasLegacyOnlySemantics`: a value that names an entity. */
    private fun State.namesAnEntity() = (states.orEmpty() + statesNot.orEmpty()).any { it is String && ENTITY_ID.matches(it) && it.toDoubleOrNull() == null }

    /** `checkStateCondition`. */
    private fun State.byPage(now: Now): Boolean {
        // A missing entity (or attribute) reads as "unknown": `state_not: off` still shows it.
        val obj = now.lookup(entity)
        val cur = when {
            obj == null -> UNKNOWN
            attribute != null -> obj.attributes[attribute]?.let(::jsString) ?: UNKNOWN
            else -> obj.state
        }
        // A value naming an entity matches that entity's state too (`state: input_select.mode`).
        fun matches(values: List<Any>) = values.any { v -> v is String && (v == cur || ENTITY_ID.matches(v) && now.lookup(v)?.state == cur) }
        return (states == null || matches(states)) && (statesNot == null || !matches(statesNot))
    }

    /** Bubble Card's `checkStateCondition`: the attribute as it is or as text, and one that isn't there matches nothing. */
    private fun State.byBubble(lookup: (String) -> EntityState?): Boolean {
        val obj = lookup(entity)
        val cur: Any? = if (obj == null) "unavailable" else if (attribute != null) obj.attributes[attribute] else obj.state
        fun matches(values: List<Any>) = cur != null && values.any { v ->
            v is String && (v == jsString(cur) || lookup(v)?.state == jsString(cur)) || sameInBubble(cur, v)
        }
        return (states == null || matches(states)) && (statesNot == null || !matches(statesNot))
    }

    /** Core's `state` condition (`helpers/condition/conditions.py`): null for what it answers with an error. */
    private fun State.byCore(lookup: (String) -> EntityState?): Boolean? {
        val wanted = states ?: statesNot ?: return true
        val obj = lookup(entity) ?: return null
        if (attributeKey == AttributeKey.EMPTY || attribute != null && !obj.attributes.containsKey(attribute)) return false
        val cur: Any? = if (attribute == null) obj.state else obj.attributes[attribute]
        for (v in wanted) {
            // Only an input helper's own state stands in for its name there.
            val value = if (v is String && INPUT_ENTITY_ID.matches(v)) lookup(v)?.state ?: return null else v
            if (sameValue(cur, value)) return states != null
        }
        return states == null
    }

    /** `checkStateNumericCondition`. */
    private fun NumericState.byPage(lookup: (String) -> EntityState?): Boolean {
        val obj = lookup(entity)
        // HA's `Number(state)`: true is 1, null and "" are 0, a missing entity or attribute isn't a number.
        val v = when {
            obj == null -> null
            attribute != null -> if (obj.attributes.containsKey(attribute)) jsToNumber(obj.attributes[attribute]) else null
            else -> jsToNumber(obj.state)
        } ?: return false
        // An entity bound reads that entity's state; a bound that isn't a number (yet) is ignored, as in HA.
        val lo = above ?: aboveEntity?.let { lookup(it)?.state?.let(::jsToNumber) }
        val hi = below ?: belowEntity?.let { lookup(it)?.state?.let(::jsToNumber) }
        return (lo == null || v > lo) && (hi == null || v < hi)
    }

    /** Core's `numeric_state` condition: null for what it answers with an error, a state that isn't a number among them. */
    private fun NumericState.byCore(lookup: (String) -> EntityState?): Boolean? {
        val bounds = above != null || below != null || aboveEntity != null || belowEntity != null
        // With no bound at all, `translate.ts` asks a template whether it's a number.
        val obj = lookup(entity) ?: return if (bounds) null else false
        if (attributeKey == AttributeKey.EMPTY || attribute != null && !obj.attributes.containsKey(attribute)) return false
        val raw: Any? = if (attribute == null) obj.state else obj.attributes[attribute]
        if (raw == null || raw == UNKNOWN || raw == "unavailable") return false
        val v = pyFloat(raw) ?: return if (bounds) null else false
        for ((number, id, over) in listOf(Triple(below, belowEntity, false), Triple(above, aboveEntity, true))) {
            val bound = number ?: if (id == null) continue else {
                val state = lookup(id)?.state ?: return null
                if (state == UNKNOWN || state == "unavailable") return false
                pyFloat(state) ?: return null
            }
            if (if (over) v <= bound else v >= bound) return false
        }
        return true
    }

    private fun or3(results: List<Boolean?>): Boolean? =
        if (results.any { it == true }) true else if (results.any { it == null }) null else false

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
                for (v in states.orEmpty() + statesNot.orEmpty()) if (v is String && ENTITY_ID.matches(v)) out += v
            }
            is NumericState -> {
                out += entity
                aboveEntity?.let { out += it }
                belowEntity?.let { out += it }
            }
            is Screen, is ViewColumns, is User, is Time, is Unknown, is NoConditions -> Unit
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

        /** Python's `float(v)` for a state or an attribute, or null where it raises. */
        private fun pyFloat(v: Any?): Double? = when (v) {
            is Boolean -> if (v) 1.0 else 0.0
            is Number -> v.toDouble()
            is String -> v.trim().takeIf(JS_DECIMAL::matches)?.toDoubleOrNull()
            else -> null
        }

        /** JavaScript's `includes` for a value that isn't text: a number is a number, and never `true`. */
        private fun sameInBubble(a: Any?, b: Any?): Boolean = when (b) {
            is Boolean -> a == b
            is Number -> a is Number && a.toDouble() == b.toDouble()
            else -> false
        }

        /** Python's `==` between an attribute and a condition's value: text only with text, `1`, `1.0` and `true` alike. */
        private fun sameValue(a: Any?, b: Any?): Boolean = when (b) {
            is String -> a == b
            is Number, is Boolean -> a !is String && pyFloat(a) == pyFloat(b)
            else -> false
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
         * Whether all of [conditions] hold at the instant [nowMs] (a card context's clock), so a parity replay reads the
         * captured instant and the live renderer the wall clock. With [anErrorHides], one core answers with an error hides the
         * card whatever the others say.
         */
        fun allHold(
            conditions: List<VisibilityCondition>,
            nowMs: Long,
            lookup: (String) -> EntityState?,
            widthDp: Int,
            heightDp: Int,
            userId: String?,
            viewColumns: Int? = null,
            by: By = By.CORE,
            anErrorHides: Boolean = false,
        ): Boolean {
            val now = Now(lookup, widthDp, heightDp, userId, viewColumns, by) { calendarAt(nowMs).let { secondsOf(it) to it.get(Calendar.DAY_OF_WEEK) } }
            return conditions.all { holds(it, now, anErrorHides) }
        }

        private fun holds(condition: VisibilityCondition, now: Now, anErrorHides: Boolean): Boolean =
            condition.evaluate3(now) == true && !(anErrorHides && now.failed)

        /** [ms] in the zone the user's profile picks, as `check_time.ts` reads it: HA's own, or the panel's. */
        private fun calendarAt(ms: Long): Calendar = Calendar.getInstance(HaLocale.timeZone()).apply { timeInMillis = ms }

        private fun secondsOf(c: Calendar): Int =
            c.get(Calendar.HOUR_OF_DAY) * 3_600 + c.get(Calendar.MINUTE) * 60 + c.get(Calendar.SECOND)

        /** `(min-width: Npx)`, `(max-height: Npx)` and the like. */
        private val SIZE_FEATURE = Regex("""^\(\s*(min|max)-(width|height)\s*:\s*(\d+(?:\.\d+)?)px\s*\)$""")
        private val ORIENTATION_FEATURE = Regex("""^\(\s*orientation\s*:\s*(portrait|landscape)\s*\)$""")
        private val MEDIA_AND = Regex("""\s+and\s+""")
        private val ENTITY_ID = Regex("""^\w+\.\w+$""")
        /** Core's `INPUT_ENTITY_ID`. */
        private val INPUT_ENTITY_ID = Regex("""^input_(?:select|text|number|boolean|datetime)\.(?!_)[\da-z_]+(?<!_)$""")
        private val HHMM = Regex("""^\s*(\d{1,2}):(\d{2})(?::(\d{2}))?\s*$""")
        private val WEEKDAYS = mapOf(
            "mon" to Calendar.MONDAY, "tue" to Calendar.TUESDAY, "wed" to Calendar.WEDNESDAY,
            "thu" to Calendar.THURSDAY, "fri" to Calendar.FRIDAY, "sat" to Calendar.SATURDAY, "sun" to Calendar.SUNDAY,
        )

        fun currentLocalSeconds(): Int = secondsOf(calendarAt(VitroClock.now()))

        /**
         * Milliseconds from [nowMillis] until just after the next `after`/`before` bound of a `time`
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
            val cal = calendarAt(nowMillis)
            val nowSec = cal.get(Calendar.HOUR_OF_DAY) * 3_600 + cal.get(Calendar.MINUTE) * 60 + cal.get(Calendar.SECOND)
            val ms = cal.get(Calendar.MILLISECOND)
            return bounds.minOf { b ->
                val ahead = ((b - nowSec) % 86_400 + 86_400) % 86_400
                (if (ahead == 0) 86_400 else ahead) * 1_000L - ms + 250L
            }
        }

        fun currentLocalWeekday(): Int = calendarAt(VitroClock.now()).get(Calendar.DAY_OF_WEEK)

        /**
         * A media query in a window [widthDp] by [heightDp] CSS px: `min-` and `max-` `width` and `height` in px and the
         * `orientation`, joined with `and` (optionally after `screen and` / `all and`), and a list of those joined with commas,
         * where one is enough (HA's own editor writes one for two sizes that don't touch). Anything else is null: Vitro can't
         * tell, and the card stays hidden; `native-options.json`'s `mediaQuery` sends such a card to HA's own page. An
         * empty query is false, as in HA.
         */
        internal fun evaluateMediaQuery(q: String, widthDp: Int, heightDp: Int?): Boolean? {
            if (q.isEmpty()) return false
            val each = q.lowercase(Locale.ROOT).split(',').map { evaluateOneQuery(it.trim(), widthDp, heightDp) }
            return if (null in each) null else true in each
        }

        private fun evaluateOneQuery(query: String, widthDp: Int, heightDp: Int?): Boolean? {
            val parts = query.split(MEDIA_AND).toMutableList()
            if (parts.first() == "screen" || parts.first() == "all") parts.removeAt(0)
            if (parts.isEmpty()) return null
            var ok = true
            for (part in parts) {
                val size = SIZE_FEATURE.matchEntire(part)
                ok = ok and if (size != null) {
                    val (side, axis, px) = size.destructured
                    val at = (if (axis == "width") widthDp else heightDp ?: return null).toDouble()
                    if (side == "min") at >= px.toDouble() else at <= px.toDouble()
                } else {
                    val wanted = ORIENTATION_FEATURE.matchEntire(part)?.groupValues?.get(1) ?: return null
                    wanted == if ((heightDp ?: return null) >= widthDp) "portrait" else "landscape"
                }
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

        /** A state condition's `state` or `state_not`: one value or a list, each as typed, an empty one kept; null when absent or null. */
        private fun stateOperand(o: JSONObject, key: String): List<Any>? = if (o.isNull(key)) null else when (val v = o.opt(key)) {
            is JSONArray -> (0 until v.length()).mapNotNull { i -> v.opt(i)?.takeIf { it != JSONObject.NULL } }
            else -> listOf(v)
        }

        /** Whether what's under [key] is a null, or a list with one. */
        private fun hasNull(o: JSONObject, key: String): Boolean =
            o.has(key) && (o.isNull(key) || (o.opt(key) as? JSONArray)?.let { a -> (0 until a.length()).any(a::isNull) } == true)

        private fun attributeKey(o: JSONObject): AttributeKey = when {
            !o.has("attribute") -> AttributeKey.NONE
            o.isNull("attribute") -> AttributeKey.NULL
            o.opt("attribute") == "" -> AttributeKey.EMPTY
            else -> AttributeKey.NAMED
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
         * A group's `conditions`: a list, or one condition object (HA takes either); any other value is unreadable (null),
         * never an empty group that shows the card.
         */
        private fun parseGroup(o: JSONObject, host: String?): List<VisibilityCondition>? = when (val c = o.opt("conditions")) {
            is JSONArray -> parseList(c, host)
            is JSONObject -> listOf(parse(c, host))
            else -> null
        }

        private fun group(name: String, o: JSONObject, host: String?): VisibilityCondition {
            val conditions = parseGroup(o, host) ?: return Unknown(name)
            return when (name) { "and" -> And(conditions); "or" -> Or(conditions); else -> Not(conditions) }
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
                    val attribute = attributeKey(o)
                    val coreForm = o.has("entity_id")
                    // Core gets `state` where the key is there at all, else a `state_not`; its own form knows no `state_not`.
                    val turnedDown = hasNull(o, if (o.has("state") || coreForm) "state" else "state_not") || coreForm && o.has("state_not")
                    val not = if (st != null) null else stateOperand(o, "state_not")
                        ?: return Unknown(condName, turnedDown = coreForm || turnedDown && attribute == AttributeKey.NONE)
                    State(entity, st, not, o.text("attribute")?.trim()?.ifEmpty { null }, coreForm, attribute, turnedDown)
                }
                "numeric_state" -> {
                    val entity = conditionEntity(o, host).ifEmpty { return Unknown(condName) }
                    val (above, aboveEntity) = bound(o, "above")
                    val (below, belowEntity) = bound(o, "below")
                    NumericState(entity, above, below, aboveEntity, belowEntity, o.text("attribute")?.trim()?.ifEmpty { null }, o.has("entity_id"), attributeKey(o))
                }
                "screen" -> Screen(o.text("media_query").orEmpty())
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
                // `if (!condition.conditions) return true`: a group without the key holds, whichever it is.
                "and", "or", "not" -> if (!o.has("conditions")) And(emptyList()) else if (o.isNull("conditions")) NoConditions(condName) else group(condName, o, host)
                else -> Unknown(condName)
            }
        }
    }
}
