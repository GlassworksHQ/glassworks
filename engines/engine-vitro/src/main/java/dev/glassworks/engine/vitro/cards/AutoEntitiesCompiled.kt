/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.EntityStore
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.model.AutoEntitiesConfig
import dev.glassworks.engine.vitro.model.text
import org.json.JSONArray
import org.json.JSONObject

/**
 * Compiled, allocation-free representation of one auto-entities value pattern (`match.ts`): `$$` stringify,
 * `/regex/` or `*` glob, `N m/h/d ago` timestamp diff, sequential `startsWith` numeric comparisons (`<=`, `>=`,
 * `==`, `!=`, `<`, `>`, `!`, `=`), and strict `===` fallback — parsed once per card instead of per entity and refresh.
 */
internal class CompiledValueMatcher private constructor(
    private val isStringPattern: Boolean,
    private val stringify: Boolean,
    private val regex: Regex?,
    private val agoUnit: Char, // '\u0000' = none, 'm', 'h', 'd'
    private val op1: Int,
    private val param1: Double,
    private val op2: Int,
    private val param2: Double,
    private val exactPattern: Any?,
) {
    /** True when this matcher reads `now()` (`N m/h/d ago`) and must re-evaluate on every refresh. */
    val dependsOnClock: Boolean get() = agoUnit != '\u0000'

    fun matches(value: Any?, now: () -> Long): Boolean {
        var cur: Any? = if (value === JSONObject.NULL) null else value
        if (!isStringPattern) {
            return cur !== AutoEntitiesFilter.UNDEFINED && AutoEntitiesFilter.jsStrictEqual(cur, exactPattern)
        }
        if (stringify) cur = AutoEntitiesFilter.jsonStringify(cur)
        if (agoUnit != '\u0000') {
            val ts = AutoEntitiesFilter.parseTimestampMs(cur)
            cur = if (ts == null) {
                Double.NaN
            } else {
                val mins = (now() - ts) / 60_000.0
                when (agoUnit) {
                    'h' -> mins / 60.0
                    'd' -> mins / 1440.0
                    else -> mins
                }
            }
        }
        if (cur === AutoEntitiesFilter.UNDEFINED) return false
        if (regex != null && cur is String && AutoEntitiesFilter.found(regex, cur)) return true
        if (op1 != OP_NONE && evalOp(op1, cur, param1)) return true
        if (op2 != OP_NONE && evalOp(op2, cur, param2)) return true
        return AutoEntitiesFilter.jsStrictEqual(cur, exactPattern)
    }

    companion object {
        private const val OP_NONE = 0
        private const val OP_LE = 1
        private const val OP_GE = 2
        private const val OP_EQ = 3
        private const val OP_NE = 4
        private const val OP_LT = 5
        private const val OP_GT = 6

        private fun evalOp(op: Int, value: Any?, param: Double): Boolean {
            val v = AutoEntitiesFilter.jsParseFloat(value)
            return when (op) {
                OP_LE -> v <= param
                OP_GE -> v >= param
                OP_EQ -> v == param
                OP_NE -> v != param
                OP_LT -> v < param
                OP_GT -> v > param
                else -> false
            }
        }

        fun compile(pattern: Any?): CompiledValueMatcher {
            val rawPattern = if (pattern === JSONObject.NULL) null else pattern
            if (rawPattern !is String) {
                return CompiledValueMatcher(
                    isStringPattern = false,
                    stringify = false,
                    regex = null,
                    agoUnit = '\u0000',
                    op1 = OP_NONE,
                    param1 = Double.NaN,
                    op2 = OP_NONE,
                    param2 = Double.NaN,
                    exactPattern = rawPattern,
                )
            }
            var pat = rawPattern
            var stringify = false
            if (pat.startsWith("$$")) {
                pat = pat.substring(2)
                stringify = true
            }
            var regex: Regex? = null
            if ((pat.startsWith("/") && pat.endsWith("/")) || '*' in pat) {
                regex = if (!pat.startsWith("/")) {
                    val globBody = "^" + pat.replace("*", ".*") + "\\z"
                    pat = "/^" + pat.replace("*", ".*") + "$/"
                    AutoEntitiesFilter.compiled(globBody)
                } else {
                    val body = if (pat.length <= 2) "" else pat.substring(1, pat.length - 1)
                    AutoEntitiesFilter.compiled(body)
                }
            }
            var agoUnit = '\u0000'
            val ago = AutoEntitiesFilter.AGO_SUFFIX.find(pat)
            if (ago != null) {
                val u = ago.groupValues[1]
                // `match.ts` matches `([mhd])` case-insensitively but checks `=== "h"` / `=== "d"` case-sensitively.
                agoUnit = when (u) {
                    "h" -> 'h'
                    "d" -> 'd'
                    else -> 'm'
                }
                pat = pat.replaceFirst(ago.value, "")
            }
            var op1 = OP_NONE
            var param1 = Double.NaN
            var op2 = OP_NONE
            var param2 = Double.NaN
            fun addOp(op: Int, p: Double) {
                if (op1 == OP_NONE) { op1 = op; param1 = p } else { op2 = op; param2 = p }
            }
            if (pat.startsWith("<=")) addOp(OP_LE, AutoEntitiesFilter.jsParseFloat(pat.substring(2)))
            if (pat.startsWith(">=")) addOp(OP_GE, AutoEntitiesFilter.jsParseFloat(pat.substring(2)))
            if (pat.startsWith("==")) addOp(OP_EQ, AutoEntitiesFilter.jsParseFloat(pat.substring(2)))
            if (pat.startsWith("!=")) addOp(OP_NE, AutoEntitiesFilter.jsParseFloat(pat.substring(2)))
            if (pat.startsWith("<")) addOp(OP_LT, AutoEntitiesFilter.jsParseFloat(pat.substring(1)))
            if (pat.startsWith(">")) addOp(OP_GT, AutoEntitiesFilter.jsParseFloat(pat.substring(1)))
            if (pat.startsWith("!")) addOp(OP_NE, AutoEntitiesFilter.jsParseFloat(pat.substring(1)))
            if (pat.startsWith("=")) addOp(OP_EQ, AutoEntitiesFilter.jsParseFloat(pat.substring(1)))
            return CompiledValueMatcher(
                isStringPattern = true,
                stringify = stringify,
                regex = regex,
                agoUnit = agoUnit,
                op1 = op1,
                param1 = param1,
                op2 = op2,
                param2 = param2,
                exactPattern = pat,
            )
        }
    }
}

/**
 * Compiled auto-entities filter rule tree. Built once per card from its JSON config, exposing exact dependency flags
 * ([dependsOnClock], [dependsOnGroup], [dependsOnDisplay]) so unchanged [EntityState] instances reuse cached results.
 */
internal sealed class CompiledRule {
    abstract val dependsOnClock: Boolean
    abstract val dependsOnGroup: Boolean
    abstract val dependsOnDisplay: Boolean
    val isPurePerState: Boolean get() = !dependsOnClock && !dependsOnGroup

    abstract fun matches(
        s: EntityState,
        lookup: (String) -> EntityState?,
        now: () -> Long,
        formatState: (EntityState) -> String,
    ): Boolean

    object Never : CompiledRule() {
        override val dependsOnClock = false
        override val dependsOnGroup = false
        override val dependsOnDisplay = false
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) = false
    }

    object Always : CompiledRule() {
        override val dependsOnClock = false
        override val dependsOnGroup = false
        override val dependsOnDisplay = false
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) = true
    }

    class Domain(private val m: CompiledValueMatcher) : CompiledRule() {
        override val dependsOnClock = m.dependsOnClock
        override val dependsOnGroup = false
        override val dependsOnDisplay = false
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) =
            m.matches(s.domain, now)
    }

    class EntityId(private val m: CompiledValueMatcher) : CompiledRule() {
        override val dependsOnClock = m.dependsOnClock
        override val dependsOnGroup = false
        override val dependsOnDisplay = false
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) =
            m.matches(s.entityId, now)
    }

    class State(private val m: CompiledValueMatcher) : CompiledRule() {
        override val dependsOnClock = m.dependsOnClock
        override val dependsOnGroup = false
        override val dependsOnDisplay = true
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) =
            m.matches(s.state, now) || m.matches(formatState(s), now)
    }

    class Name(private val m: CompiledValueMatcher) : CompiledRule() {
        override val dependsOnClock = m.dependsOnClock
        override val dependsOnGroup = false
        override val dependsOnDisplay = false
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String): Boolean {
            val v = if (s.attributes.containsKey("friendly_name")) s.attributes["friendly_name"] else AutoEntitiesFilter.UNDEFINED
            return m.matches(v, now)
        }
    }

    class Attribute(private val path: Array<String>, private val m: CompiledValueMatcher) : CompiledRule() {
        override val dependsOnClock = m.dependsOnClock
        override val dependsOnGroup = false
        override val dependsOnDisplay = false
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) =
            m.matches(AutoEntitiesFilter.attributeRawPath(s, path), now)
    }

    /**
     * The entity's platform in HA's entity registry; one that isn't in it matches nothing. auto-entities matches its config
     * entry's id too, which `list_for_display` doesn't have: `native-options.json` only claims a value that can't be one.
     */
    class Integration(private val m: CompiledValueMatcher) : CompiledRule() {
        override val dependsOnClock = m.dependsOnClock
        override val dependsOnGroup = false
        override val dependsOnDisplay = true
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) =
            m.matches(HaDisplay.platform(s.entityId) ?: AutoEntitiesFilter.UNDEFINED, now)
    }

    class Group(private val groupId: String) : CompiledRule() {
        override val dependsOnClock = false
        override val dependsOnGroup = true
        override val dependsOnDisplay = false
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) =
            (lookup(groupId)?.attributes?.get("entity_id") as? List<*>)?.any { it?.toString() == s.entityId } == true
    }

    class Not(private val child: CompiledRule) : CompiledRule() {
        override val dependsOnClock = child.dependsOnClock
        override val dependsOnGroup = child.dependsOnGroup
        override val dependsOnDisplay = child.dependsOnDisplay
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String) =
            !child.matches(s, lookup, now, formatState)
    }

    class Or(private val children: List<CompiledRule>) : CompiledRule() {
        override val dependsOnClock = children.any { it.dependsOnClock }
        override val dependsOnGroup = children.any { it.dependsOnGroup }
        override val dependsOnDisplay = children.any { it.dependsOnDisplay }
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String): Boolean {
            for (i in 0 until children.size) if (children[i].matches(s, lookup, now, formatState)) return true
            return false
        }
    }

    class And(private val children: List<CompiledRule>) : CompiledRule() {
        override val dependsOnClock = children.any { it.dependsOnClock }
        override val dependsOnGroup = children.any { it.dependsOnGroup }
        override val dependsOnDisplay = children.any { it.dependsOnDisplay }
        override fun matches(s: EntityState, lookup: (String) -> EntityState?, now: () -> Long, formatState: (EntityState) -> String): Boolean {
            for (i in 0 until children.size) if (!children[i].matches(s, lookup, now, formatState)) return false
            return true
        }
    }

    companion object {
        fun compile(rule: JSONObject): CompiledRule {
            val keys = ArrayList<String>()
            val it = rule.keys()
            while (it.hasNext()) keys += it.next()
            if (keys.none { it != "options" && it != "sort" }) return Never
            if (keys.any { it !in AutoEntitiesFilter.RULE_KEYS }) return Never
            val preds = ArrayList<CompiledRule>(keys.size)
            for (i in 0 until keys.size) {
                val k = keys[i]
                if (k == "options" || k == "sort") continue
                val v = rule.opt(k)
                val pred: CompiledRule = when (k) {
                    "domain" -> Domain(CompiledValueMatcher.compile(v))
                    "entity_id" -> EntityId(CompiledValueMatcher.compile(v))
                    "state" -> State(CompiledValueMatcher.compile(v))
                    "name" -> Name(CompiledValueMatcher.compile(v))
                    "integration" -> Integration(CompiledValueMatcher.compile(v))
                    "attributes" -> {
                        val attrs = v as? JSONObject ?: return Never
                        val attrPreds = ArrayList<CompiledRule>(attrs.length())
                        val ak = attrs.keys()
                        while (ak.hasNext()) {
                            val a = ak.next()
                            val parts = a.substringBefore(' ').split(':').toTypedArray()
                            attrPreds += Attribute(parts, CompiledValueMatcher.compile(attrs.opt(a)))
                        }
                        when (attrPreds.size) {
                            0 -> Always
                            1 -> attrPreds[0]
                            else -> And(attrPreds)
                        }
                    }
                    "group" -> Group(v?.toString().orEmpty())
                    "not" -> {
                        val inner = v as? JSONObject ?: return Never
                        if (!AutoEntitiesFilter.supported(inner)) return Never
                        Not(compile(inner))
                    }
                    "or" -> {
                        val arr = v as? JSONArray ?: return Never
                        val list = ArrayList<CompiledRule>(arr.length())
                        for (j in 0 until arr.length()) {
                            val o = arr.optJSONObject(j)
                            if (o != null) list += compile(o)
                        }
                        if (list.isEmpty()) return Never else if (list.size == 1) list[0] else Or(list)
                    }
                    "and" -> {
                        val arr = v as? JSONArray ?: return Never
                        val list = ArrayList<CompiledRule>(arr.length())
                        for (j in 0 until arr.length()) {
                            val o = arr.optJSONObject(j) ?: return Never
                            list += compile(o)
                        }
                        when (list.size) {
                            0 -> Always
                            1 -> list[0]
                            else -> And(list)
                        }
                    }
                    else -> return Never
                }
                if (pred === Never) return Never
                if (pred !== Always) preds += pred
            }
            return when (preds.size) {
                0 -> Always
                1 -> preds[0]
                else -> And(preds)
            }
        }
    }
}

/** One entry of `filter.include`, compiled once per card. */
internal sealed class CompiledInclude {
    class Passthrough(val match: AutoEntitiesFilter.Match) : CompiledInclude()
    class Rule(
        val ruleIndex: Int,
        val rule: CompiledRule,
        val options: JSONObject?,
        val sort: JSONObject?,
    ) : CompiledInclude() {
        val replacement = AutoEntitiesFilter.replacement(options)
        // An excluded source can still fill a local page or produce a different, included entity.
        val deferExclusion = replacement != null || sort != null && AutoEntitiesFilter.takesSome(sort)
    }
}

/**
 * Full compiled plan for one `custom:auto-entities` card plus incremental per-[EntityState]-instance evaluation cache.
 *
 * When a batch of entities changes in [EntityStore], pure per-state rules (no `ago`, no `group`) are evaluated only for
 * the new [EntityState] instances in the dirty set. If no entity enters or leaves the match set and no matched entity
 * mutated under a sort, the refresh stops immediately without iterating the rest of the store, sorting, or building a
 * signature.
 */
internal class CompiledAutoEntities(raw: JSONObject) {
    val staticEntries: List<AutoEntitiesFilter.Match>
    val staticEntityIds: Set<String>
    val includes: List<CompiledInclude>
    val ruleIncludes: List<CompiledInclude.Rule>
    val excludes: List<CompiledRule>
    val globalSort: JSONObject? = raw.optJSONObject("sort")
    val unique: Boolean = raw.optBoolean("unique", false)
    val showEmpty: Boolean = raw.optBoolean("show_empty", true)
    val generatedParam: String? = AutoEntitiesConfig.generatedParam(raw)
    val hasAnySort: Boolean
    private val anyDeferredExclusion: Boolean
    val hasDynamicRule: Boolean
    val usesDisplay: Boolean

    private class CachedEntity(
        val state: EntityState,
        /** The rules it matches; for an [excluded] one only those that delay exclusion. */
        val includeMask: Long,
        val includeBits: BooleanArray?,
        val excluded: Boolean,
    ) {
        fun matchesRule(index: Int): Boolean =
            if (index < 64) ((includeMask ushr index) and 1L) != 0L else includeBits!![index]

        fun matchesAnyInclude(): Boolean =
            includeMask != 0L || (includeBits != null && includeBits.any { it })

        fun sameResult(other: CachedEntity): Boolean {
            if (excluded != other.excluded || includeMask != other.includeMask) return false
            val a = includeBits
            val b = other.includeBits
            if (a == null && b == null) return true
            if (a == null || b == null || a.size != b.size) return false
            for (i in 0 until a.size) if (a[i] != b[i]) return false
            return true
        }
    }

    private val evalCache = HashMap<String, CachedEntity>()
    private var lastOrderVersion = Long.MIN_VALUE
    private var lastMatches: List<AutoEntitiesFilter.Match>? = null

    /** Total entity rule evaluations performed across refreshes (tests). */
    var entitiesEvaluated: Int = 0
        private set

    /** Total `formatEntityState` computations performed across refreshes (tests). */
    var stateFormatMisses: Int = 0
        private set

    init {
        val statics = ArrayList<AutoEntitiesFilter.Match>()
        val staticIds = HashSet<String>()
        raw.optJSONArray("entities")?.let { arr ->
            for (i in 0 until arr.length()) {
                when (val e = arr.opt(i)) {
                    is String -> e.trim().takeIf { it.isNotEmpty() }?.let {
                        statics += AutoEntitiesFilter.Match(it, null)
                        staticIds += it
                    }
                    is JSONObject -> {
                        val id = e.text("entity")
                        if (id != null) {
                            val opts = JSONObject(e.toString()).apply { remove("entity") }
                            statics += AutoEntitiesFilter.Match(id, opts.takeIf { it.length() > 0 })
                            staticIds += id
                        } else {
                            statics += AutoEntitiesFilter.Match("", null, JSONObject(e.toString()))
                        }
                    }
                }
            }
        }
        staticEntries = statics

        val filter = raw.optJSONObject("filter")
        val incList = ArrayList<CompiledInclude>()
        val incRules = ArrayList<CompiledInclude.Rule>()
        filter?.optJSONArray("include")?.let { arr ->
            for (i in 0 until arr.length()) {
                val rule = arr.optJSONObject(i) ?: continue
                if (rule.has("type") && !rule.isNull("type")) {
                    incList += CompiledInclude.Passthrough(AutoEntitiesFilter.Match("", null, JSONObject(rule.toString())))
                } else {
                    val opts = rule.optJSONObject("options")?.takeIf { it.length() > 0 }
                    val compiled = CompiledRule.compile(rule)
                    val entry = CompiledInclude.Rule(incRules.size, compiled, opts, rule.optJSONObject("sort"))
                    // Exclusion and global ordering also depend on changes to the fixed target.
                    entry.replacement?.takeIf { it.isEntity }?.let { staticIds += it.entityId }
                    incList += entry
                    incRules += entry
                }
            }
        }
        staticEntityIds = staticIds
        includes = incList
        ruleIncludes = incRules

        val excList = ArrayList<CompiledRule>()
        filter?.optJSONArray("exclude")?.let { arr ->
            for (i in 0 until arr.length()) {
                val rule = arr.optJSONObject(i) ?: continue
                excList += CompiledRule.compile(rule)
            }
        }
        excludes = excList

        hasAnySort = globalSort != null || incRules.any { it.sort != null }
        anyDeferredExclusion = incRules.any { it.deferExclusion }
        hasDynamicRule = incRules.any { !it.rule.isPurePerState } || excList.any { !it.isPurePerState }
        usesDisplay = incRules.any { it.rule.dependsOnDisplay } || excList.any { it.dependsOnDisplay }
    }

    fun clearCache() {
        evalCache.clear()
        lastOrderVersion = Long.MIN_VALUE
        lastMatches = null
    }

    /**
     * Evaluates the card incrementally against [store].
     *
     * Returns `null` when the previous match list is guaranteed unchanged (no entity entered/left the match set and
     * no matched entity mutated under a sort), so the caller can skip signature building and view work altogether.
     */
    fun evaluateIncremental(
        store: EntityStore,
        dirtyIds: Set<String>?,
        displayChanged: Boolean,
        now: () -> Long,
        formatState: (EntityState) -> String = HaStateDisplay::formatEntityState,
    ): List<AutoEntitiesFilter.Match>? {
        val curOrderVersion = store.orderVersion
        val orderChanged = curOrderVersion != lastOrderVersion
        if (displayChanged && usesDisplay) evalCache.clear()

        val canShortCircuit = lastMatches != null &&
            dirtyIds != null &&
            !orderChanged &&
            !(displayChanged && usesDisplay) &&
            !hasDynamicRule

        if (canShortCircuit) {
            var membershipChanged = false
            var matchedMutated = false
            for (id in dirtyIds) {
                val cur = store[id]
                val prev = evalCache[id]
                if (cur == null) {
                    evalCache.remove(id)
                    if (prev != null && prev.matchesAnyInclude()) membershipChanged = true
                    if (id in staticEntityIds) membershipChanged = true
                } else if (prev == null || prev.state !== cur) {
                    val next = evalPure(cur, store::get, now, memoFormatter(formatState))
                    evalCache[id] = next
                    if (prev == null) {
                        if (next.matchesAnyInclude()) membershipChanged = true
                        if (id in staticEntityIds) membershipChanged = true
                    } else if (!prev.sameResult(next)) {
                        val wasIn = prev.matchesAnyInclude()
                        val nowIn = next.matchesAnyInclude()
                        if (wasIn || nowIn || (id in staticEntityIds && prev.excluded != next.excluded)) {
                            membershipChanged = true
                        }
                    } else if (hasAnySort && (next.matchesAnyInclude() || !next.excluded && id in staticEntityIds)) {
                        matchedMutated = true
                    }
                }
            }
            if (!membershipChanged && !matchedMutated) return null
        }

        val orderedIds = store.orderedIds()
        if (orderChanged && evalCache.isNotEmpty()) {
            val present = HashSet<String>(orderedIds.size * 2)
            for (i in 0 until orderedIds.size) present += orderedIds[i]
            evalCache.keys.retainAll(present)
        }

        // Populate/update cached pure results for every entity in the store (cache hits skip all rule work).
        val needDynamic = hasDynamicRule
        val dynamicIncludeMatches: Array<ArrayList<AutoEntitiesFilter.Match>?>? =
            if (needDynamic) arrayOfNulls(ruleIncludes.size) else null
        val dynamicExcluded: HashSet<String>? =
            if (excludes.any { !it.isPurePerState }) HashSet() else null

        val pureIncludeMatches = Array<ArrayList<AutoEntitiesFilter.Match>>(ruleIncludes.size) { ArrayList() }

        for (i in 0 until orderedIds.size) {
            val id = orderedIds[i]
            val s = store[id] ?: continue
            var cached = evalCache[id]
            val fmt = memoFormatter(formatState)
            if (cached == null || cached.state !== s) {
                cached = evalPure(s, store::get, now, fmt)
                evalCache[id] = cached
            }
            var excluded = cached.excluded
            if (!excluded && dynamicExcluded != null) {
                for (eIdx in 0 until excludes.size) {
                    val ex = excludes[eIdx]
                    if (!ex.isPurePerState && ex.matches(s, store::get, now, fmt)) {
                        excluded = true
                        dynamicExcluded += id
                        break
                    }
                }
            }
            if (!excluded || anyDeferredExclusion) {
                for (rIdx in 0 until ruleIncludes.size) {
                    val inc = ruleIncludes[rIdx]
                    if (excluded && !inc.deferExclusion) continue
                    val matched = if (inc.rule.isPurePerState) {
                        cached.matchesRule(rIdx)
                    } else {
                        inc.rule.matches(s, store::get, now, fmt)
                    }
                    if (matched) {
                        if (inc.rule.isPurePerState) {
                            pureIncludeMatches[rIdx] += AutoEntitiesFilter.Match(id, inc.options)
                        } else {
                            val list = dynamicIncludeMatches!![rIdx] ?: ArrayList<AutoEntitiesFilter.Match>().also { dynamicIncludeMatches[rIdx] = it }
                            list += AutoEntitiesFilter.Match(id, inc.options)
                        }
                    }
                }
            }
        }

        // Assemble matches in exact `AutoEntitiesFilter.evaluate` order:
        // static `entities:` -> each `include` (sorted and counted per rule) -> exclude -> global sort -> unique -> paginate.
        fun isExcluded(id: String) = evalCache[id]?.excluded == true || (dynamicExcluded != null && id in dynamicExcluded)
        val out = ArrayList<AutoEntitiesFilter.Match>(staticEntries.size + 16)
        for (i in 0 until staticEntries.size) {
            val m = staticEntries[i]
            if (!m.isEntity) {
                out += m
            } else {
                val s = store[m.entityId]
                if (s == null || !isExcluded(m.entityId)) out += m
            }
        }
        for (i in 0 until includes.size) {
            when (val inc = includes[i]) {
                is CompiledInclude.Passthrough -> out += inc.match
                is CompiledInclude.Rule -> {
                    var list: List<AutoEntitiesFilter.Match> = if (inc.rule.isPurePerState) {
                        pureIncludeMatches[inc.ruleIndex]
                    } else {
                        dynamicIncludeMatches!![inc.ruleIndex] ?: emptyList()
                    }
                    if (inc.sort != null && list.isNotEmpty()) {
                        list = AutoEntitiesFilter.sort(list, inc.sort, store::get)
                    }
                    val replacement = inc.replacement
                    if (replacement != null) {
                        if (!replacement.isEntity || !isExcluded(replacement.entityId)) repeat(list.size) { out += replacement }
                    } else if (inc.deferExclusion) {
                        list.filterNotTo(out) { isExcluded(it.entityId) }
                    } else out += list
                }
            }
        }

        var result: List<AutoEntitiesFilter.Match> = out
        if (globalSort != null) result = AutoEntitiesFilter.sortOnly(result, globalSort, store::get)
        if (unique) result = AutoEntitiesFilter.dedupeUnique(result)
        if (globalSort != null) result = AutoEntitiesFilter.paginate(result, globalSort)

        lastOrderVersion = curOrderVersion
        lastMatches = result
        return result
    }

    private fun memoFormatter(formatState: (EntityState) -> String): (EntityState) -> String {
        var memo: String? = null
        return { entity ->
            memo ?: formatState(entity).also {
                stateFormatMisses++
                memo = it
            }
        }
    }

    private fun evalPure(
        s: EntityState,
        lookup: (String) -> EntityState?,
        now: () -> Long,
        fmt: (EntityState) -> String,
    ): CachedEntity {
        entitiesEvaluated++
        var excluded = false
        for (i in 0 until excludes.size) {
            val ex = excludes[i]
            if (ex.isPurePerState && ex.matches(s, lookup, now, fmt)) {
                excluded = true
                break
            }
        }
        var mask = 0L
        var bits: BooleanArray? = if (ruleIncludes.size > 64) BooleanArray(ruleIncludes.size) else null
        if (!excluded || anyDeferredExclusion) {
            for (i in 0 until ruleIncludes.size) {
                val inc = ruleIncludes[i]
                if ((!excluded || inc.deferExclusion) && inc.rule.isPurePerState && inc.rule.matches(s, lookup, now, fmt)) {
                    if (i < 64) mask = mask or (1L shl i) else bits!![i] = true
                }
            }
        }
        return CachedEntity(s, mask, bits, excluded)
    }
}
