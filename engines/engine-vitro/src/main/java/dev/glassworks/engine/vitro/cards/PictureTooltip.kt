/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.model.actionOf
import dev.glassworks.engine.vitro.model.text
import org.json.JSONObject

/**
 * HA's `computeTooltip` (`panels/lovelace/common/compute-tooltip.ts`, frontend 20261125.5) for a picture element with
 * no `title`: an `icon` element, and an `image` without an entity. This is the `title` HA's element carries, and what TalkBack reads.
 *
 * HA builds it from the tap and hold actions: "Tap:" or "Hold:", then a phrase for the action, joined by a newline.
 * The element's `setConfig` makes both default to `more-info`, so an element without actions still gets one.
 */
internal object PictureTooltip {
    /**
     * [raw]'s tooltip, its actions defaulting to `more-info`, and [name] the entity's name ("" without one). An action that's null is none:
     * `{ tap_action: more-info, ...config }` keeps the null. With both null it's the name alone.
     */
    fun of(raw: JSONObject, name: String = ""): String {
        fun off(key: String) = raw.has(key) && raw.isNull(key)
        if (off("tap_action") && off("hold_action")) return name
        val tap = if (off("tap_action")) "" else action(raw.actionOf("tap_action") ?: MORE_INFO, name, hold = false)
        val hold = if (off("hold_action")) "" else action(raw.actionOf("hold_action") ?: MORE_INFO, name, hold = true)
        return tap + (if (tap.isNotEmpty() && hold.isNotEmpty()) "\n" else "") + hold
    }

    /** `computeActionTooltip`: nothing for no action or `none`; else "Tap:" or "Hold:" and the action's phrase. */
    private fun action(config: JSONObject, name: String, hold: Boolean): String {
        val action = config.text("action") ?: return ""
        if (action == "none") return ""
        val start = if (hold) HaText.ui("ui.panel.lovelace.cards.picture-elements.hold") else HaText.ui("ui.panel.lovelace.cards.picture-elements.tap")
        // HA puts a space before the navigate, url and toggle phrases, and none before the others.
        return start + phrase(config, action, name)
    }

    /** TalkBack supplies the gesture, so only the translated action belongs in the Android label. */
    fun actionLabel(raw: JSONObject, name: String, hold: Boolean): String? {
        val key = if (hold) "hold_action" else "tap_action"
        if (raw.has(key) && raw.isNull(key)) return null
        val config = raw.actionOf(key) ?: MORE_INFO
        return phrase(config, config.text("action") ?: return null, name).trim().ifEmpty { null }
    }

    private fun phrase(config: JSONObject, action: String, name: String): String =
        when (action) {
            "navigate" -> " " + HaText.ui("ui.panel.lovelace.cards.picture-elements.navigate_to", "location" to config.text("navigation_path"))
            "url" -> " " + HaText.ui("ui.panel.lovelace.cards.picture-elements.url", "url_path" to config.text("url_path"))
            "toggle" -> " " + HaText.ui("ui.panel.lovelace.cards.picture-elements.toggle", "name" to name)
            // HA's switch knows only the legacy `call-service` (with `service`), so a `perform-action` tap reads just
            // "Tap:" there: an oversight Vitro doesn't copy. Both name the action, `perform_action` else `service`.
            "call-service", "perform-action" -> HaText.ui(
                "ui.panel.lovelace.cards.picture-elements.perform_action",
                "name" to (config.text("perform_action") ?: config.text("service")),
            )
            "more-info" -> HaText.ui("ui.panel.lovelace.cards.picture-elements.more_info", "name" to name)
            else -> ""
        }

    private val MORE_INFO: JSONObject get() = JSONObject().put("action", "more-info")
}
