/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONArray
import org.json.JSONObject

/**
 * A Bubble sub-button's `visibility` by Bubble Card 3.4.3's own rules (tools/validate-condition.js), where they aren't
 * Home Assistant's (#3861): an entity that's gone is `unavailable`, `not` holds when none of its conditions does,
 * `view_columns` always does, and a list with an unfinished condition leaves the sub-button as it is, shown.
 */
internal class BubbleConditions private constructor(private val conditions: List<VisibilityCondition>, private val ignored: Boolean) {
    /** Whether there are any: a sub-button with some shows by them, whatever it has to show. */
    val any: Boolean = conditions.isNotEmpty()
    val dependsOnScreen: Boolean = !ignored && conditions.any { it.dependsOnScreen() }
    val dependsOnUser: Boolean = !ignored && conditions.any { it.dependsOnUser() }

    fun referencedEntities(out: MutableSet<String>) { if (!ignored) conditions.forEach { it.referencedEntities(out) } }

    fun hold(now: Long, lookup: (String) -> EntityState?, widthDp: Int, userId: String?): Boolean = ignored || conditions.all {
        VisibilityCondition.evaluateAt(it, now, { id -> lookup(id) ?: EntityState(id, "unavailable", emptyMap()) }, widthDp, userId)
    }

    companion object {
        fun of(visibility: Any?): BubbleConditions {
            val list = visibility as? JSONArray ?: (visibility as? JSONObject)?.let { JSONArray().put(it) }
            return BubbleConditions(VisibilityCondition.parseList(list).map(::bubbles), list != null && (0 until list.length()).any { !finished(list.opt(it)) })
        }

        private val always = VisibilityCondition.And(emptyList())
        private val never = VisibilityCondition.Or(emptyList())

        private fun bubbles(c: VisibilityCondition): VisibilityCondition = when (c) {
            is VisibilityCondition.And -> VisibilityCondition.And(c.conditions.map(::bubbles))
            is VisibilityCondition.Or -> VisibilityCondition.Or(c.conditions.map(::bubbles))
            is VisibilityCondition.Not -> VisibilityCondition.Not(listOf(VisibilityCondition.Or(c.conditions.map(::bubbles))))
            is VisibilityCondition.ViewColumns -> always
            // An unfinished one inside another ([finished] looks at the list's own): it doesn't hold.
            is VisibilityCondition.Unknown -> never
            else -> c
        }

        /** `validateConditionalConfig`. */
        private fun finished(o: Any?): Boolean {
            if (o !is JSONObject) return false
            fun has(vararg keys: String) = keys.any { !o.isNull(it) }
            val entity = has("entity_id", "entity")
            return when (o.text("condition") ?: "state") {
                "state" -> entity && has("state", "state_not")
                "numeric_state" -> entity && has("above", "below")
                "screen" -> has("media_query")
                "user" -> has("users")
                "view_columns" -> has("min", "max")
                else -> has("conditions")
            }
        }
    }
}
