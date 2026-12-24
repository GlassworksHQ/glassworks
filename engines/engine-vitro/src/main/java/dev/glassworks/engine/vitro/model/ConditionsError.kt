/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * What a `conditional` card's or row's `conditions` make HA refuse its config for, and draw its error card in its place
 * (`hui-conditional-base.ts` `validateConfig`, `validate-condition.ts` `validateConditionalConfig`): the same in HA
 * 2026.10 to 2026.12. Only the outer list is looked at, not what's in a group, and only whether each condition is
 * finished. A card's own `visibility` is never checked so. ConditionsLikeHaTest compares it with HA's own code.
 */
internal object ConditionsError {
    private const val UNFINISHED = "Conditions are invalid"
    private val DAYS = setOf("sun", "mon", "tue", "wed", "thu", "fri", "sat")
    private val TIME = Regex("""([0-9]+):([0-9]+)(?::([0-9]+))?""")

    /** The error HA throws for [raw]'s `conditions`, or null when it takes them. */
    fun of(raw: JSONObject): String? = when (val c = raw.opt("conditions")) {
        null, JSONObject.NULL, false, "" -> "No conditions configured"
        !is JSONArray -> "Conditions need to be an array"
        else -> (0 until c.length()).firstNotNullOfOrNull { error(c.opt(it)) }
    }

    /** `every`: the first condition that's wrong says why. An empty entry breaks HA's check itself, in GeckoView's words. */
    private fun error(condition: Any?): String? = when (condition) {
        is JSONObject -> if (finished(condition)) null else UNFINISHED
        is JSONArray -> UNFINISHED
        else -> "right-hand side of 'in' should be an object, got ${if (condition is String) "string" else if (condition is Number) "number" else if (condition is Boolean) "boolean" else "null"}"
    }

    private fun finished(c: JSONObject): Boolean {
        fun has(vararg keys: String) = keys.any { !c.isNull(it) }
        // A `condition` with nothing after it, or one core or an integration checks: HA leaves it to them.
        return when (if (c.has("condition")) c.opt("condition") else "state") {
            "state" -> has("state", "state_not")
            "numeric_state" -> has("above", "below")
            "screen" -> has("media_query")
            "user" -> has("users")
            "view_columns" -> has("min", "max")
            "and", "or", "not" -> has("conditions")
            "time" -> time(c)
            else -> true
        }
    }

    /** `validateTimeCondition`: a time or a day at least, each a right one, and no window that starts where it ends. */
    private fun time(c: JSONObject): Boolean {
        val times = listOf("after", "before").map { key -> c.opt(key)?.takeUnless { it == JSONObject.NULL || it == "" } }
        val days = c.opt("weekdays")
        val anyDays = days is JSONArray && days.length() > 0 || days is String && days.isNotEmpty()
        return (anyDays || times.any { it != null }) &&
            (!anyDays || days is JSONArray && (0 until days.length()).all { days.opt(it) in DAYS }) &&
            times.all { it == null || it is String && isTime(it) } &&
            (times[0] == null || times[0] != times[1])
    }

    /** `isValidTimeString`. */
    private fun isTime(text: String): Boolean {
        val (h, m, s) = TIME.matchEntire(text)?.destructured ?: return false
        fun upTo(part: String, max: Int) = part.trimStart('0').let { it.length <= 2 && (it.toIntOrNull() ?: 0) <= max }
        return upTo(h, 23) && upTo(m, 59) && upTo(s, 59)
    }
}
