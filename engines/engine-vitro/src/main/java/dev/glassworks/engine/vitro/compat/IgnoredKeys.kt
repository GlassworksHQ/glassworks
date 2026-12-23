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
        !readsConfig(card.text("content").orEmpty()) && (key !in ENTITIES || ACTIONS.none { card.has(it) })

    companion object {
        /** A template that runs another with its own variables: one it includes or extends gets them, an import on request. */
        internal val HANDS_ON = Regex("""include|extends|with\s+context""")

        /** Whether [template] may read a key of the config: it names `config`, or runs another template that may. */
        private fun readsConfig(template: String) = "config" in template || HANDS_ON.containsMatchIn(template)

        private val ITEM = Regex("""\[\d+]""")
        private val ENTITIES = setOf("entity", "camera_image", "image_entity")
        private val ACTIONS = listOf("tap_action", "hold_action", "double_tap_action")
    }
}
