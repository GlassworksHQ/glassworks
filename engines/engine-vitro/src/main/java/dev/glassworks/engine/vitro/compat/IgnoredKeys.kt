/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.compat

import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/**
 * The keys of [card], a [type] card's config, that nothing reads, by native-options.json's `ignored` ([list]), which has
 * the proof for each. The site's checker and the audit script read the same list the same way.
 */
internal class IgnoredKeys(private val list: JSONObject, private val type: String, private val card: JSONObject) {
    private val own = list.getJSONObject("cards").optJSONObject(type)

    /** Whether nothing reads [key] in the object at [path] (`entities[2]`, empty for the card itself). */
    fun has(path: String, key: String): Boolean {
        val parent = path.replace(ITEM, "[]")
        return when {
            own?.has(if (parent.isEmpty()) key else "$parent.$key") == true -> true
            parent.isEmpty() -> inAnyCard(key) || own?.has("*") == true && markdownIgnores(key)
            else -> !type.startsWith("custom:") && parent.endsWith("_action") && list.getJSONObject("haActions").has(key)
        }
    }

    private fun inAnyCard(key: String): Boolean {
        val except = list.getJSONArray("anyCardExcept")
        return list.getJSONObject("anyCard").has(key) && (0 until except.length()).none { except.getString(it) == type }
    }

    /** A markdown card's template is given its whole config, and its actions the entity keys handleAction reads. */
    private fun markdownIgnores(key: String): Boolean =
        !card.text("content").orEmpty().contains("config") && (key !in ENTITIES || ACTIONS.none { card.has(it) })

    private companion object {
        val ITEM = Regex("""\[\d+]""")
        val ENTITIES = setOf("entity", "camera_image", "image_entity")
        val ACTIONS = listOf("tap_action", "hold_action", "double_tap_action")
    }
}
