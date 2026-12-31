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

/**
 * A visibility condition, read from its config once ([ConditionReader]) and checked on every change of what it reads. What
 * never changes about it is worked out as it's read: whose it is to check, and which entities it names.
 */
sealed class VisibilityCondition {
    /**
     * HA's `state` condition. [states] and [statesNot] take one value or a list (`state: [playing, paused]`).
     * The single-value constructor keeps older call sites working. With [attribute] the condition compares that
     * attribute instead of the state. A value that names an entity also matches that entity's state, as in HA. A value
     * keeps its type (`state: 5`, `state: true`): HA compares it with text, so one that isn't text never matches.
     */
    data class State(
        val entity: String,
        val states: List<Any?>? = null,
        val statesNot: List<Any?>? = null,
        val attribute: String? = null,
        /** The page checks it, not core (`hasLegacyOnlySemantics`): an attribute, or a value that names an entity. */
        val pages: Boolean = attribute != null || (states.orEmpty() + statesNot.orEmpty()).any { it is String && CoreRules.namesAnEntity(it) },
        /** The entities core checks, each of which must hold: it takes several, and writes them in lower case. */
        val ids: List<String> = CoreRules.entityIds(entity) ?: listOf(entity),
        /** The one value it's compared with is an entity's id, not in a list: the page skips that entity's state when it's empty. */
        val alone: Boolean = false,
    ) : VisibilityCondition() {
        constructor(entity: String, state: String?, stateNot: String?) :
            this(entity, state?.let { listOf(it) }, stateNot?.let { listOf(it) })

        override val cores = !pages
        private val wanted = states ?: statesNot.orEmpty()

        /** Which of the values name an entity, whose state is meant too: any for the page, an input helper for core. */
        private val named = wanted.filterIsInstance<String>().filterTo(HashSet()) { if (pages) CoreRules.isEntityId(it) else CoreRules.isInput(it) }

        /** `checkStateCondition`: a missing entity (or attribute) reads as "unknown", so `state_not: off` still shows it. */
        internal fun byPage(lookup: (String) -> EntityState?): Boolean {
            val obj = lookup(entity)
            val cur = when {
                obj == null -> UNKNOWN
                attribute != null -> obj.attributes[attribute]?.let(::jsString) ?: UNKNOWN
                else -> obj.state
            }
            // A value naming an entity matches that entity's state too (`state: input_select.mode`).
            val matches = wanted.any { v -> v is String && (v == cur || v in named && lookup(v)?.state.let { it == cur && !(alone && it.isEmpty()) }) }
            return (states != null || statesNot != null) && matches == (states != null)
        }

        /** Bubble Card's `checkStateCondition`: the attribute as it is or as text, and one that isn't there matches nothing. */
        internal fun byBubble(lookup: (String) -> EntityState?): Boolean {
            val obj = lookup(entity)
            val cur: Any? = if (obj == null) "unavailable" else if (attribute != null) obj.attributes[attribute] else obj.state
            val matches = cur != null && wanted.any { v ->
                v is String && (v == jsString(cur) || lookup(v)?.state == jsString(cur)) || sameInBubble(cur, v)
            }
            return (states != null || statesNot != null) && matches == (states != null)
        }

        /** Core's `state` condition (`helpers/condition/conditions.py`): null for what it answers with an error. */
        internal fun byCore(lookup: (String) -> EntityState?): Boolean? {
            val all = allOf(ids) { one(it, lookup) }
            return if (states != null) all else all?.not()
        }

        private fun one(id: String, lookup: (String) -> EntityState?): Boolean? {
            val obj = lookup(id) ?: return null
            if (attribute != null && !obj.attributes.containsKey(attribute)) return false
            val cur: Any? = if (attribute == null) obj.state else obj.attributes[attribute]
            for (v in wanted) if (CoreRules.same(cur, if (v in named) lookup(v as String)?.state ?: return null else v)) return true
            return false
        }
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
        /** As [State.pages]: the page compares with another entity. */
        val pages: Boolean = aboveEntity != null || belowEntity != null,
        /** As [State.ids]. */
        val ids: List<String> = CoreRules.entityIds(entity) ?: listOf(entity),
    ) : VisibilityCondition() {
        override val cores = !pages
        private val bounds = above != null || below != null || aboveEntity != null || belowEntity != null

        /** `checkStateNumericCondition`. */
        internal fun byPage(lookup: (String) -> EntityState?, rejectBlank: Boolean): Boolean {
            val obj = lookup(entity) ?: return false
            if (attribute != null && !obj.attributes.containsKey(attribute)) return false
            val raw = if (attribute == null) obj.state else obj.attributes[attribute]
            // January checks the reading before Number() can turn null and blank text into zero.
            if (rejectBlank && (raw == null || raw is String && raw.isBlank())) return false
            val v = jsToNumber(raw) ?: return false
            // An entity bound reads that entity's state; a bound that isn't a number (yet) is ignored, as in HA.
            val lo = above ?: aboveEntity?.let { lookup(it)?.state?.let(::jsToNumber) }
            val hi = below ?: belowEntity?.let { lookup(it)?.state?.let(::jsToNumber) }
            return (lo == null || v > lo) && (hi == null || v < hi)
        }

        /** Core's `numeric_state` condition: null for what it answers with an error, a state that isn't a number among them. */
        internal fun byCore(lookup: (String) -> EntityState?): Boolean? = allOf(ids) { one(it, lookup) }

        private fun one(id: String, lookup: (String) -> EntityState?): Boolean? {
            // With no bound at all, `translate.ts` asks a template whether it's a number (`is_number`: a finite one).
            val obj = lookup(id) ?: return if (bounds) null else false
            if (attribute != null && !obj.attributes.containsKey(attribute)) return false
            val raw: Any? = if (attribute == null) obj.state else obj.attributes[attribute]
            if (raw == null || raw == UNKNOWN || raw == "unavailable") return false
            val v = CoreRules.float(raw)
            if (!bounds) return v?.isFinite() == true
            if (v == null) return null
            // Python's comparisons, as Kotlin's: `nan` is neither over nor under anything, so no bound turns it away.
            val hi = below ?: belowEntity?.let { boundOf(it, lookup) { answer -> return answer } }
            if (hi != null && v >= hi) return false
            val lo = above ?: aboveEntity?.let { boundOf(it, lookup) { answer -> return answer } }
            return !(lo != null && v <= lo)
        }

        /** The number [id]'s state is; else [settled] with the condition's answer: false for one that's unknown, null (an error) for no number. */
        private inline fun boundOf(id: String, lookup: (String) -> EntityState?, settled: (Boolean?) -> Nothing): Double {
            val state = lookup(id)?.state ?: settled(null)
            if (state == UNKNOWN || state == "unavailable") settled(false)
            return CoreRules.float(state) ?: settled(null)
        }
    }

    data class Screen(val mediaQuery: String) : VisibilityCondition()
    /**
     * HA's `view_columns` condition (`validate-condition.ts`): the sections view's column count (as many as fit, at most
     * its `max_columns`) is at least [min] and at most [max]. True outside a sections view, which gives no count.
     */
    data class ViewColumns(val min: Double?, val max: Double?) : VisibilityCondition()
    data class And(val conditions: List<VisibilityCondition>) : VisibilityCondition() {
        override val children = Children(conditions)
    }
    data class Or(val conditions: List<VisibilityCondition>) : VisibilityCondition() {
        override val children = Children(conditions)
    }
    data class Not(val conditions: List<VisibilityCondition>) : VisibilityCondition() {
        override val children = Children(conditions)
    }
    /**
     * An `and`, `or` or `not` ([name]) with `conditions: null`, a key with nothing after it in YAML. The page's own check lets it
     * pass; `translate.ts` sends core the group with an empty list, where an `and` holds, and from January so does a `not`.
     */
    data class NoConditions(val name: String) : VisibilityCondition() {
        override val cores get() = true
    }
    /** HA's `user` condition: visible only to the listed user ids, or the one whose id is in [text] (`users: robin`). */
    data class User(val users: List<String>, val text: String? = null) : VisibilityCondition()
    /**
     * HA's `time` condition. [after] and [before] are seconds from local midnight (`24:00` and later are the next day's); a
     * window with `after > before` runs overnight. [weekdays] holds [Calendar] day constants (null means every day).
     */
    data class Time(val after: Int?, val before: Int?, val weekdays: Set<Int>?) : VisibilityCondition()
    /**
     * An unfinished condition HA takes as one that never holds: a `state` with no entity or nothing to compare, a bound no
     * number is over. So a `not` around it holds. [cores]: core is sent a false one in its place (`alwaysFalseCondition`);
     * else the page says so itself.
     */
    data class Never(override val cores: Boolean) : VisibilityCondition()
    /**
     * An entry of a list that isn't a condition (a `-` with nothing after it, a word). HA 2026.11 and later leave it out
     * (`sanitize.ts`); 2026.10's page breaks on it and never shows the card.
     */
    data class Stray(val text: String) : VisibilityCondition() {
        override val strays get() = true
    }
    /**
     * A condition Vitro can't evaluate (`sun`, `template`, a time from an entity, …). It always hides the card:
     * a hidden camera or alarm card must never appear because a condition was not understood. [turnedDown]: core gets it and
     * its schema refuses it (`state: null`), and with it all of its group.
     */
    data class Unknown(val condition: String, val turnedDown: Boolean = false) : VisibilityCondition() {
        override val cores get() = turnedDown
        override val accepted get() = !turnedDown
    }

    /** `isServerCondition`: core checks it, a group only when it checks all of it. */
    internal open val cores: Boolean get() = children?.pages?.isEmpty() == true

    /** Whether core's schema takes it; one it doesn't fails everything sent with it. */
    internal open val accepted: Boolean get() = children?.accepted != false

    /** Whether there's a [Stray] in it. */
    internal open val strays: Boolean get() = children?.strays == true

    /** A group's conditions, as `splitConditionTree` parts them; null for any other condition. */
    internal open val children: Children? get() = null

    internal class Children(val all: List<VisibilityCondition>) {
        val cores = all.filter { it.cores }
        val pages = all.filterNot { it.cores }
        val accepted = all.all { it.accepted }
        val strays = all.any { it.strays }
    }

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
        val widthDp: Float,
        val heightDp: Float?,
        val userId: String?,
        val viewColumns: Int?,
        val by: By,
        val january: Boolean,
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
        january: Boolean = false,
    ): Boolean = holds(this, Now(lookup, widthDp.toFloat(), heightDp?.toFloat(), userId, viewColumns, by, january && by != By.BUBBLE) {
        val now = calendarAt(VitroClock.now())
        (nowSeconds ?: secondsOf(now)) to (weekday ?: now.get(Calendar.DAY_OF_WEEK))
    }, anErrorHides = false)

    /**
     * Three-valued: null when nobody can tell ([Unknown], a media query Vitro can't read, a condition core turns down). Null
     * stays null through a `not`, so negating one never turns it into permission to show a card; `and` with a false branch is
     * false, `or` with a true branch is true.
     */
    private fun evaluate3(now: Now): Boolean? = when {
        this is And || this is Or || this is Not -> group(now, children!!)
        now.by == By.CORE && cores -> byCore(now, listOf(this), any = false)
        else -> when (this) {
            is State -> if (now.by == By.BUBBLE) byBubble(now.lookup) else byPage(now.lookup)
            is NumericState -> byPage(now.lookup, now.january)
            is Screen -> evaluateMediaQuery(mediaQuery, now.widthDp, now.heightDp)
            // Bubble Card never lays out a view's columns, so there it always holds.
            is ViewColumns -> now.by == By.BUBBLE || now.viewColumns == null || now.viewColumns == 0 ||
                ((min == null || now.viewColumns >= min) && (max == null || now.viewColumns <= max))
            is User -> now.userId != null && (text?.contains(now.userId) ?: (now.userId in users))
            is Time -> evaluateTime(now.clock.first, now.clock.second)
            is NoConditions -> true
            is Never -> false
            else -> null
        }
    }

    /**
     * A group. For [By.CORE] as `splitConditionTree` cuts it: what core can check of its children goes there as one group with
     * the same operator, so one it won't take fails them all; the page adds the others.
     */
    private fun group(now: Now, children: Children): Boolean? {
        if (now.by == By.CORE && children.pages.isEmpty()) return byCore(now, listOf(this), any = false)
        val sent = if (now.by == By.CORE) children.cores else emptyList()
        val results = (if (now.by == By.CORE) children.pages else children.all).map { it.evaluate3(now) } +
            if (sent.isEmpty()) emptyList() else listOf(byCore(now, sent, any = anyChild(now)))
        return combine(now, results)
    }

    // split.ts groups server siblings using the same operator as the local children. December wrapped
    // the children of a not in an and. January and Bubble negate an or. A pending result stays pending.
    private fun anyChild(now: Now) = this is Or || this is Not && (now.january || now.by == By.BUBBLE)

    private fun combine(now: Now, results: List<Boolean?>): Boolean? {
        val value = if (anyChild(now)) or3(results) else and3(results)
        return if (this is Not) value?.not() else value
    }

    /** One `subscribe_condition` with [conditions] in it: null when core turns it down or can't answer it. */
    private fun byCore(now: Now, conditions: List<VisibilityCondition>, any: Boolean): Boolean? {
        val result = if (conditions.all { it.accepted }) conditions.map { it.inCore(now) }.let { if (any) or3(it) else and3(it) } else null
        if (result == null) now.failed = true
        return result
    }

    /** Core's `and`, `or` and `not` leave an error out when another branch settles them, as [and3] and [or3] do. */
    private fun inCore(now: Now): Boolean? = when (this) {
        is State -> byCore(now.lookup)
        is NumericState -> byCore(now.lookup)
        is NoConditions -> name == "and" || now.january && name == "not"
        is Never -> false
        is Or, is Not, is And -> combine(now, children!!.all.map { it.inCore(now) })
        else -> null
    }

    /** This without its [Stray]s; null when it's one itself. */
    private fun withoutStrays(): VisibilityCondition? = when {
        this is Stray -> null
        !strays -> this
        this is Or -> Or(conditions.mapNotNull { it.withoutStrays() })
        this is Not -> Not(conditions.mapNotNull { it.withoutStrays() })
        else -> And(children!!.all.mapNotNull { it.withoutStrays() })
    }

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
    private fun anyLeaf(matches: (VisibilityCondition) -> Boolean): Boolean = children?.all?.any { it.anyLeaf(matches) } ?: matches(this)

    fun dependsOnTime(): Boolean = anyLeaf { it is Time }
    fun dependsOnUser(): Boolean = anyLeaf { it is User }
    fun dependsOnScreen(): Boolean = anyLeaf { it is Screen }

    /** Only a page laid out anew can answer it otherwise. */
    fun dependsOnColumnsAlone(): Boolean = !anyLeaf { it !is ViewColumns }

    fun referencedEntities(out: MutableSet<String>) {
        when (this) {
            is State -> {
                (if (pages) listOf(entity) else ids).filterTo(out) { it.isNotEmpty() }
                // Entity-valued operands: a change to the named entity changes the result.
                for (v in states.orEmpty() + statesNot.orEmpty()) if (v is String && CoreRules.isEntityId(v)) out += v
            }
            is NumericState -> {
                (if (pages) listOf(entity) else ids).filterTo(out) { it.isNotEmpty() }
                aboveEntity?.let { out += it }
                belowEntity?.let { out += it }
            }
            is Screen, is ViewColumns, is User, is Time, is Unknown, is Never, is Stray, is NoConditions -> Unit
            is And, is Or, is Not -> children?.all?.forEach { it.referencedEntities(out) }
        }
    }

    companion object {
        private const val UNKNOWN = "unknown"

        private fun or3(results: List<Boolean?>): Boolean? =
            if (results.any { it == true }) true else if (results.any { it == null }) null else false

        private fun and3(results: List<Boolean?>): Boolean? = allOf(results) { it }

        /** False as soon as one of [each] is, else null (an error) when one was. */
        private inline fun <T> allOf(each: List<T>, check: (T) -> Boolean?): Boolean? {
            var failed = false
            for (e in each) if (check(e).also { if (it == null) failed = true } == false) return false
            return if (failed) null else true
        }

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

        /** JavaScript's `includes` for a value that isn't text: a number is a number, and never `true`. */
        private fun sameInBubble(a: Any?, b: Any?): Boolean = when (b) {
            is Boolean -> a == b
            is Number -> a is Number && a.toDouble() == b.toDouble()
            else -> false
        }

        private val JS_DECIMAL = Regex("""[+-]?([0-9]+\.?[0-9]*|\.[0-9]+)([eE][+-]?[0-9]+)?""")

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
         * card whatever the others say; with [aStrayHides], so does an entry that isn't a condition ([Stray]).
         */
        fun allHold(
            conditions: List<VisibilityCondition>,
            nowMs: Long,
            lookup: (String) -> EntityState?,
            widthDp: Float,
            heightDp: Float,
            userId: String?,
            viewColumns: Int? = null,
            by: By = By.CORE,
            anErrorHides: Boolean = false,
            aStrayHides: Boolean = false,
            january: Boolean = false,
        ): Boolean {
            val strays = conditions.any { it.strays }
            if (strays && aStrayHides) return false

            val now = Now(lookup, widthDp, heightDp, userId, viewColumns, by, january && by != By.BUBBLE) { calendarAt(nowMs).let { secondsOf(it) to it.get(Calendar.DAY_OF_WEEK) } }
            return (if (strays) conditions.mapNotNull { it.withoutStrays() } else conditions).all { holds(it, now, anErrorHides) }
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
        private val HHMM = Regex("""^\s*(\d{1,2}):(\d{2})(?::(\d{2}))?\s*$""")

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
        internal fun evaluateMediaQuery(q: String, widthDp: Float, heightDp: Float?): Boolean? {
            if (q.isEmpty()) return false
            val each = q.lowercase(Locale.ROOT).split(',').map { evaluateOneQuery(it.trim(), widthDp, heightDp) }
            return if (null in each) null else true in each
        }

        private fun evaluateOneQuery(query: String, widthDp: Float, heightDp: Float?): Boolean? {
            val parts = query.split(MEDIA_AND).toMutableList()
            if (parts.first() == "screen" || parts.first() == "all") parts.removeAt(0)
            if (parts.isEmpty()) return null
            var ok = true
            for (part in parts) {
                val size = SIZE_FEATURE.matchEntire(part)
                ok = ok and if (size != null) {
                    val (side, axis, px) = size.destructured
                    val at = if (axis == "width") widthDp else heightDp ?: return null
                    if (side == "min") at >= px.toFloat() else at <= px.toFloat()
                } else {
                    val wanted = ORIENTATION_FEATURE.matchEntire(part)?.groupValues?.get(1) ?: return null
                    wanted == if ((heightDp ?: return null) >= widthDp) "portrait" else "landscape"
                }
            }
            return ok
        }

        /** `HH:MM` or `HH:MM:SS` as seconds from midnight, or null when it isn't one. `24:00` and later run on into the next day, as in HA. */
        fun parseTimeOfDay(raw: String): Int? {
            val (h, min, sec) = HHMM.find(raw)?.destructured ?: return null
            return h.toInt() * 3_600 + min.toInt() * 60 + sec.ifEmpty { "0" }.toInt()
        }

        /** Reads [arr]'s conditions, each once ([ConditionReader]), for [by] to check. [host]: the entity of the card or badge they're on. */
        fun parseList(arr: JSONArray?, host: String? = null, by: By = By.CORE): List<VisibilityCondition> = ConditionReader(by).list(arr, host)

        /** [parseList] for one condition. */
        fun parse(o: JSONObject, host: String? = null, by: By = By.CORE): VisibilityCondition = ConditionReader(by).one(o, host)
    }
}
