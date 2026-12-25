/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.i18n.Catalog
import org.json.JSONArray
import org.json.JSONObject

private val T = Catalog("vitro")

internal object AutoEntitiesConfig {
    private const val MAX_RULE_DEPTH = 32
    private val VALUE_KEYS = listOf("domain", "entity_id", "state", "name")

    /** auto-entities main.ts writes its matches to card_param || "entities". */
    private fun cardParam(raw: JSONObject): String = raw.truthyText("card_param") ?: "entities"

    // v1.16.1 (360722dc5), main.ts:167–171 spreads card last. Even an empty list overrides the matches.
    internal fun generatedParam(raw: JSONObject): String? =
        cardParam(raw).takeUnless { raw.optJSONObject("card")?.has(it) == true }

    /** Every rule of auto-entities 1.16.1 (`src/filter.ts`, `RULES`), drawn natively or not. */
    private val RULES = setOf(
        "type", "options", "sort", "domain", "entity_id", "state", "name", "group", "attributes", "not", "and", "or", "device",
        "device_manufacturer", "device_model", "area", "floor", "level", "entity_category", "last_changed", "last_updated",
        "last_triggered", "integration", "hidden_by", "label",
    )

    /**
     * What `setConfig` throws for the first rule it doesn't know among the entries' own keys (`state 2` is `state`), or null.
     * It looks no deeper: inside `not`, `or` and `and` such a rule matches nothing. An entry with a `type` is a row.
     */
    internal fun unknownRule(raw: JSONObject): String? {
        val filter = raw.optJSONObject("filter") ?: return null
        for (list in listOf("include", "exclude")) {
            val entries = filter.optJSONArray(list) ?: continue
            for (i in 0 until entries.length()) {
                val entry = entries.optJSONObject(i)?.takeUnless { it.has("type") } ?: continue
                entry.keys().asSequence().firstOrNull { it.trim().substringBefore(' ') !in RULES }
                    ?.let { return T("vitro.error.unknown_rule", "rule" to it, "list" to list, "index" to "$i") }
            }
        }
        return null
    }

    /** Regex source auto-entities' `match.ts` builds from a pattern string (`$$`, `/regex/`, or `*` glob), else null. */
    internal fun regexBody(v: Any?): String? {
        if (v !is String) return null
        val pat = if (v.startsWith("$$")) v.substring(2) else v
        return when {
            pat.startsWith("/") && pat.endsWith("/") -> if (pat.length <= 2) "" else pat.substring(1, pat.length - 1)
            '*' in pat -> if (pat.startsWith("/")) {
                if (pat.length <= 2) "" else pat.substring(1, pat.length - 1)
            } else {
                "^" + pat.replace("*", ".*") + "$"
            }
            else -> null
        }
    }

    /**
     * True when any pattern in `filter.include` / `filter.exclude` (including `attributes` and nested `not`/`or`/`and`)
     * builds a regex with nested quantifiers or repeated alternations ([EntityFilterConfig.hasNestedQuantifier]), so
     * the web card runs it instead of risking catastrophic backtracking on Android's main thread.
     */
    internal fun hasUnsafeRegex(raw: JSONObject): Boolean {
        fun checkPattern(v: Any?): Boolean = regexBody(v)?.let(EntityFilterConfig::hasNestedQuantifier) == true
        fun checkRule(rule: JSONObject?, depth: Int): Boolean {
            if (rule == null || depth > MAX_RULE_DEPTH) return false
            for (k in VALUE_KEYS) if (checkPattern(rule.opt(k))) return true
            rule.optJSONObject("attributes")?.let { attrs ->
                val keys = attrs.keys()
                while (keys.hasNext()) if (checkPattern(attrs.opt(keys.next()))) return true
            }
            if (checkRule(rule.optJSONObject("not"), depth + 1)) return true
            for (comb in listOf("or", "and")) {
                val arr = rule.optJSONArray(comb) ?: continue
                for (i in 0 until arr.length()) if (checkRule(arr.optJSONObject(i), depth + 1)) return true
            }
            return false
        }
        val filter = raw.optJSONObject("filter") ?: return false
        for (listKey in listOf("include", "exclude")) {
            val arr = filter.optJSONArray(listKey) ?: continue
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                if (listKey == "include" && r.has("type") && !r.isNull("type")) continue
                if (checkRule(r, 0)) return true
            }
        }
        return false
    }

    /**
     * True when any `options` (in `filter.include`) or object entry in `entities` uses `this.entity_id` substitution
     * or `eval_js: true`, which Vitro's native card doesn't evaluate yet (#3616).
     */
    internal fun hasDynamicOptions(raw: JSONObject): Boolean {
        fun containsThisEntityId(v: Any?, depth: Int): Boolean {
            if (depth > MAX_RULE_DEPTH) return false
            return when (v) {
                is String -> "this.entity_id" in v
                is JSONObject -> {
                    val keys = v.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if ("this.entity_id" in k || containsThisEntityId(v.opt(k), depth + 1)) return true
                    }
                    false
                }
                is JSONArray -> {
                    for (i in 0 until v.length()) if (containsThisEntityId(v.opt(i), depth + 1)) return true
                    false
                }
                else -> false
            }
        }
        fun isDynamic(opts: JSONObject?): Boolean =
            opts != null && (opts.opt("eval_js") == true || containsThisEntityId(opts, 0))
        if (raw.opt("eval_js") == true) return true
        raw.optJSONArray("entities")?.let { arr ->
            for (i in 0 until arr.length()) if (isDynamic(arr.optJSONObject(i))) return true
        }
        raw.optJSONObject("filter")?.optJSONArray("include")?.let { arr ->
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                if (isDynamic(r.optJSONObject("options"))) return true
            }
        }
        return false
    }
}
