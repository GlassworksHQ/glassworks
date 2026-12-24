/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import org.json.JSONArray
import org.json.JSONObject

/**
 * A Bubble sub-button's `visibility` by Bubble Card 3.4.3's own rules (tools/validate-condition.js), where they aren't
 * Home Assistant's (#3861): how each is checked is [VisibilityCondition.By.BUBBLE]'s; here, a list with an unfinished
 * condition leaves the sub-button as it is, shown.
 */
internal class BubbleConditions private constructor(private val conditions: List<VisibilityCondition>, private val ignored: Boolean) {
    /** Whether there are any: a sub-button with some shows by them, whatever it has to show. */
    val any: Boolean = conditions.isNotEmpty()
    val dependsOnScreen: Boolean = !ignored && conditions.any { it.dependsOnScreen() }
    val dependsOnUser: Boolean = !ignored && conditions.any { it.dependsOnUser() }

    fun referencedEntities(out: MutableSet<String>) { if (!ignored) conditions.forEach { it.referencedEntities(out) } }

    /** Whether the sub-button shows: [check] reads them with [VisibilityCondition.By.BUBBLE]. */
    fun hold(check: (List<VisibilityCondition>) -> Boolean): Boolean = ignored || check(conditions)

    companion object {
        fun of(visibility: Any?): BubbleConditions {
            val list = visibility as? JSONArray ?: (visibility as? JSONObject)?.let { JSONArray().put(it) }
            return BubbleConditions(VisibilityCondition.parseList(list, by = VisibilityCondition.By.BUBBLE).map(::bubbles), list != null && (0 until list.length()).any { !finished(list.opt(it)) })
        }

        private val never = VisibilityCondition.Never(cores = false)

        private fun bubbles(c: VisibilityCondition): VisibilityCondition = when (c) {
            is VisibilityCondition.And -> VisibilityCondition.And(c.conditions.map(::bubbles))
            is VisibilityCondition.Or -> VisibilityCondition.Or(c.conditions.map(::bubbles))
            is VisibilityCondition.Not -> VisibilityCondition.Not(c.conditions.map(::bubbles))
            // An unfinished one inside another ([finished] looks at the list's own): it doesn't hold.
            is VisibilityCondition.Unknown, is VisibilityCondition.Stray -> never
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
