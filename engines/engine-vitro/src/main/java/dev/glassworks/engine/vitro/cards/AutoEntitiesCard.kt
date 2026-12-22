/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.AutoEntitiesConfig
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.LovelaceParser
import dev.glassworks.engine.vitro.compat.WebFallback
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.releaseBuildListeners
import dev.glassworks.engine.vitro.ui.releaseIslandsIn
import dev.glassworks.engine.vitro.ui.endOnDrop
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * auto-entities' filter, sort and value rules over [EntityState]s. Pure, so it is tested off-device.
 *
 * Rules (`filter.include` / `filter.exclude`) match on `domain`, `entity_id`, `state`, `name`, `attributes`,
 * `group`, and the `not` / `or` / `and` combinators. Values are exact, `*` globs, `/regex/`, or a comparison
 * (`< 5`, `>= 20`, `!= off`, `== on`). A rule with a key Vitro can't evaluate (`area`, `device`, `integration`,
 * `label`, `template`, …) matches nothing, so an include never widens to everything.
 *
 * As auto-entities 1.16.1 does (`src/main.ts`, `src/filter.ts`, `src/match.ts`): each include rule walks every
 * entity in the order HA's frontend holds them in `hass.states` ([EntityStore.ordered]), so its matches come in that
 * order until a `sort` says otherwise; and an entity HA has no state for never matches a rule.
 */
object AutoEntitiesFilter {
    /** One matched entity and the `options` its include rule gives its row or card. */
    data class Match(val entityId: String, val options: JSONObject?)

    /** The rule keys Vitro evaluates; the compatibility check reports the others. */
    internal val RULE_KEYS = setOf("domain", "entity_id", "state", "name", "attributes", "group", "not", "or", "and", "options", "sort")

    /** [states] in HA's `hass.states` order ([EntityStore.ordered]): unsorted matches keep it. */
    fun evaluate(raw: JSONObject, states: Collection<EntityState>, lookup: (String) -> EntityState?): List<Match> {
        val out = ArrayList<Match>()
        // Plain `entities:` first, as auto-entities lists them.
        raw.optJSONArray("entities")?.let { arr ->
            for (i in 0 until arr.length()) {
                when (val e = arr.opt(i)) {
                    is String -> out += Match(e, null)
                    is JSONObject -> e.optString("entity", "").ifEmpty { null }?.let { out += Match(it, JSONObject(e.toString()).apply { remove("entity") }) }
                }
            }
        }
        val filter = raw.optJSONObject("filter") ?: JSONObject()
        val include = rules(filter.optJSONArray("include"))
        val exclude = rules(filter.optJSONArray("exclude"))
        // Not sorted: auto-entities filters `Object.keys(hass.states)`, in the order HA added them.
        val ordered = states.toList()
        for (rule in include) {
            val opts = rule.optJSONObject("options")
            var ruleMatches = ordered.filter { matches(rule, it, lookup) }.map { Match(it.entityId, opts) }
            // A rule's own `sort` (and its `count`) applies to its matches before they join the others.
            rule.optJSONObject("sort")?.let { ruleMatches = sort(ruleMatches, it, lookup) }
            out += ruleMatches
        }
        var result = out.filter { m -> val s = lookup(m.entityId); s == null || exclude.none { matches(it, s, lookup) } }
        if (raw.optBoolean("unique", false)) result = result.distinctBy { it.entityId }
        raw.optJSONObject("sort")?.let { result = sort(result, it, lookup) }
        return result
    }

    private fun rules(arr: JSONArray?): List<JSONObject> =
        if (arr == null) emptyList() else (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }

    fun matches(rule: JSONObject, s: EntityState, lookup: (String) -> EntityState?): Boolean {
        val keys = rule.keys().asSequence().toList()
        if (keys.none { it != "options" && it != "sort" }) return false
        for (k in keys) {
            val v = rule.opt(k)
            val ok = when (k) {
                "options", "sort" -> true
                "domain" -> matchValue(v, s.domain)
                "entity_id" -> matchValue(v, s.entityId)
                "state" -> matchValue(v, s.state)
                // The `friendly_name` attribute itself (`entity.attributes?.friendly_name`): an entity without one
                // has no name to match, never the one Vitro makes up from its id.
                "name" -> matchValue(v, s.attributes["friendly_name"] as? String)
                "attributes" -> (v as? JSONObject)?.let { attrs ->
                    attrs.keys().asSequence().all { a -> matchValue(attrs.opt(a), attributeString(s, a)) }
                } ?: false
                "group" -> (lookup(v?.toString().orEmpty())?.attributes?.get("entity_id") as? List<*>)?.any { it?.toString() == s.entityId } == true
                // `not` over a rule Vitro can't evaluate is no match either, never everything.
                "not" -> (v as? JSONObject)?.let { supported(it) && !matches(it, s, lookup) } ?: false
                "or" -> (v as? JSONArray)?.let { arr -> (0 until arr.length()).any { i -> arr.optJSONObject(i)?.let { matches(it, s, lookup) } == true } } ?: false
                "and" -> (v as? JSONArray)?.let { arr -> (0 until arr.length()).all { i -> arr.optJSONObject(i)?.let { matches(it, s, lookup) } == true } } ?: false
                else -> false
            }
            if (!ok) return false
        }
        return keys.all { it in RULE_KEYS }
    }

    /** True when every key of [rule], nested ones included, is one Vitro evaluates. */
    private fun supported(rule: JSONObject): Boolean =
        // An empty rule, or one whose value has the wrong shape (`attributes: "x"`), matches nothing; negated it
        // would match everything.
        rule.keys().asSequence().any { it != "options" && it != "sort" } &&
            rule.keys().asSequence().all { k ->
                k in RULE_KEYS && when (k) {
                    "not" -> (rule.opt(k) as? JSONObject)?.let(::supported) ?: false
                    "or", "and" -> (rule.opt(k) as? JSONArray)?.let { arr ->
                        (0 until arr.length()).all { i -> arr.optJSONObject(i)?.let(::supported) ?: false }
                    } ?: false
                    "attributes" -> (rule.opt(k) as? JSONObject)?.let { a -> a.keys().asSequence().all { isPattern(a.opt(it)) } } ?: false
                    "options", "sort" -> true
                    // domain, entity_id, state, name, group: one value to match (`state: null` or an object is no rule).
                    else -> isPattern(rule.opt(k))
                }
            }

    /**
     * A value a rule can match with: a scalar, and for a `/regex/` one that compiles. An invalid regex matches
     * nothing, so it can't be told apart from a valid miss once evaluated: under `not` it would match everything.
     */
    private fun isPattern(v: Any?): Boolean {
        if (v !is String) return v is Number || v is Boolean
        if (v.length >= 2 && v.startsWith("/") && v.endsWith("/")) return compiled(v.substring(1, v.length - 1)) != null
        if ('*' in v) return globRegex(v) != null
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
    private fun compiled(source: String): Regex? {
        val hit = synchronized(patterns) { patterns[source] }
        if (hit != null) return hit as? Regex
        val re = runCatching { Regex(source) }.getOrNull()
        synchronized(patterns) { patterns[source] = re ?: NO_REGEX }
        return re
    }

    /**
     * [re] found in [value]; false when matching throws (a pattern whose match recurses past the stack), so a
     * config's pattern can't take the card's refresh down with it.
     */
    private fun found(re: Regex?, value: String): Boolean = re != null && runCatching { re.containsMatchIn(value) }.getOrNull() == true

    /** An attribute as text, `a:b` reaching into a nested map. */
    private fun attributeString(s: EntityState, key: String): String? {
        var cur: Any? = s.attributes
        for (part in key.split(':')) {
            cur = (cur as? Map<*, *>)?.get(part) ?: return null
        }
        return cur?.toString()
    }

    private val COMPARE = Regex("""^\s*(<=|>=|==|!=|<|>|=)\s*(.*)$""")

    /** auto-entities' value match: exact, glob, `/regex/`, or a comparison; JSON true/false read as on/off. */
    fun matchValue(pattern: Any?, value: String?): Boolean {
        if (value == null) return false
        val p = when (pattern) {
            null, JSONObject.NULL -> return false
            // YAML reads `on` as true: a boolean pattern matches a state's on/off and an attribute's true/false.
            true -> return value == "on" || value == "true"
            false -> return value == "off" || value == "false"
            is Number -> {
                val d = value.toDoubleOrNull()
                return if (d != null) d == pattern.toDouble() else value == pattern.toString()
            }
            else -> pattern.toString()
        }
        if (p.length >= 2 && p.startsWith("/") && p.endsWith("/")) {
            return found(compiled(p.substring(1, p.length - 1)), value)
        }
        COMPARE.find(p)?.let { m ->
            val op = m.groupValues[1]
            val rhs = m.groupValues[2].trim()
            val a = value.toDoubleOrNull()
            val b = rhs.toDoubleOrNull()
            return when (op) {
                "==", "=" -> if (a != null && b != null) a == b else value == rhs
                "!=" -> if (a != null && b != null) a != b else value != rhs
                else -> {
                    if (a == null || b == null) return false
                    when (op) { "<" -> a < b; "<=" -> a <= b; ">" -> a > b; else -> a >= b }
                }
            }
        }
        if ('*' in p && found(globRegex(p), value)) return true
        return value == p
    }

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
            if (param == "cards") {
                val card = m.options?.let { JSONObject(it.toString()) } ?: JSONObject()
                if (!card.has("type")) card.put("type", "tile")
                items.put(card.put("entity", m.entityId))
            } else {
                items.put(m.options?.let { JSONObject(it.toString()).put("entity", m.entityId) } ?: m.entityId)
            }
        }
        base.put(param, items)
        return LovelaceParser.parseCard(base)
    }

    /** `sort: { method, reverse, numeric, ignore_case, attribute }`, stable. */
    fun sort(list: List<Match>, sort: JSONObject, lookup: (String) -> EntityState?): List<Match> {
        val method = sort.optString("method", "none")
        val numeric = sort.optBoolean("numeric", false)
        val ignoreCase = sort.optBoolean("ignore_case", false)
        val attribute = sort.optString("attribute", "")
        fun key(m: Match): String? {
            val s = lookup(m.entityId)
            return when (method) {
                "domain" -> m.entityId.substringBefore('.')
                "entity_id" -> m.entityId
                // `attributes.friendly_name || entity_id.split(".")[1]` (auto-entities' `src/sort.ts`).
                "name", "friendly_name" -> (s?.attributes?.get("friendly_name") as? String)?.ifEmpty { null } ?: m.entityId.substringAfter('.')
                "state" -> s?.state
                "attribute" -> s?.let { attributeString(it, attribute) }
                "last_changed" -> s?.lastChanged?.toString()
                "last_updated" -> s?.lastUpdated?.toString()
                else -> null
            }
        }
        // auto-entities' `first` and `count`: a window over the sorted list.
        fun window(l: List<Match>): List<Match> {
            val first = sort.optInt("first", 0).coerceAtLeast(0)
            val count = if (sort.has("count")) sort.optInt("count", -1) else -1
            val from = l.drop(first)
            return if (count >= 0) from.take(count) else from
        }
        if (method == "none" || method.isEmpty()) return window(if (sort.optBoolean("reverse", false)) list.reversed() else list)
        // Each key read once, before the sort: the store changes on the socket's thread, and a key that changed between
        // two comparisons would break the sort's contract (and throw).
        val sorted = if (numeric || method == "last_changed" || method == "last_updated") {
            list.map { it to key(it)?.toDoubleOrNull() }.sortedWith(compareBy(nullsLast()) { it.second }).map { it.first }
        } else {
            // `String.localeCompare`, as auto-entities compares text: by the language's collation, so case doesn't
            // put every capital first (`Power, sensor_battery_low, Temperature`).
            val collator = java.text.Collator.getInstance(collationLocale())
            list.map { m -> m to key(m)?.let { if (ignoreCase) it.lowercase(Locale.ROOT) else it } }
                .sortedWith(compareBy(nullsLast<String>(collator)) { it.second }).map { it.first }
        }
        return window(if (sort.optBoolean("reverse", false)) sorted.reversed() else sorted)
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
    private var signature: String? = null
    /**
     * A refresh is queued. Set on the socket's thread (a state lands) or the main one, cleared on the main one: a
     * compare-and-set, so a state landing as the queued refresh starts is never dropped by a stale `true`.
     */
    private val pending = AtomicBoolean(false)
    private var unsubscribe: (() -> Unit)? = null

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
        // its view's fallback check) on the empty store for good. HA's auto-entities renders again whenever hass changes.
        unsubscribe = ctx.store.subscribeAny { scheduleRefresh() }
        // Dropped without ever being attached (a view built out of the window): the listener ends then.
        endOnDrop {
            unsubscribe?.invoke()
            unsubscribe = null
        }
        // A first build that throws aborts the card before anything can detach it: its listener goes with it.
        try {
            refresh()
        } catch (t: Throwable) {
            unsubscribe?.invoke()
            unsubscribe = null
            throw t
        }
    }

    private fun scheduleRefresh() {
        if (!pending.compareAndSet(false, true)) return
        ctx.main.post {
            pending.set(false)
            // Detached meanwhile: build nothing (its cards would subscribe and never detach); attaching refreshes.
            if (unsubscribe != null) refresh()
        }
    }

    /**
     * Re-runs the filter and updates the inner card if needed. A match Vitro doesn't draw natively
     * (the strict rule a config is checked by, [WebFallback.matchedReason]) is reported ([VitroCardContext.matchedNeedFrontend]):
     * the view goes to HA's frontend, as a view whose config holds such a row does. Until it's gone (a view with no
     * page stays), the card draws what it matched as it can.
     */
    fun refresh() {
        val matches = AutoEntitiesFilter.evaluate(config.raw, ctx.store.ordered(), ctx.store::get)
        matchedEntities = matches.map { it.entityId }
        val hidden = matches.isEmpty() && !config.raw.optBoolean("show_empty", true)
        val sig = when {
            hidden -> "hidden"
            AutoEntitiesConfig.generatedParam(config.raw) == null -> "fixed"
            else -> matches.joinToString("\n") { it.entityId + "|" + (it.options?.toString() ?: "") }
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
        addView(inner, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // A new inner card may be one a culled masonry view must always draw (a camera, an island).
        dev.glassworks.engine.vitro.ui.ViewportCull.contentChanged(this)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        unsubscribe?.invoke()
        unsubscribe = null
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (unsubscribe == null) {
            unsubscribe = ctx.store.subscribeAny { scheduleRefresh() }
            refresh()
        }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:stack-in-card, custom:vertical-stack-in-card
// ---------------------------------------------------------------------------------------------------------------

internal object AutoEntitiesCardSpec : CardSpec(
    type = "custom:auto-entities",
    build = { AutoEntitiesCardView(ctx, card, childBuilder) },
    // auto-entities 1.16.1.
    configError = { if (!truthy("filter") && !truthy("entities")) "No filters specified." else null },
)
