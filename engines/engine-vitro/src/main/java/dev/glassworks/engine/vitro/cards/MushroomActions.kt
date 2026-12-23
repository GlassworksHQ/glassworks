/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.model.ActionConfig
import org.json.JSONObject

/**
 * What a tap, a hold and a double tap do on a Mushroom 5.3.0 card or chip. Each `setConfig` lays the config over its own
 * defaults (`{ tap_action: { action: "toggle" }, ...config }`), and the action goes to HA's `handleAction`, which opens
 * More Info when there is none. So a key the config leaves out takes the card's default, and a tap left empty in YAML
 * (JSON null) opens More Info. A hold left empty has nothing to copy, for Mushroom's `hasAction(null)` throws and the
 * card fails: here it opens More Info too, and never does what a tap does. An action without an `action` runs nothing,
 * and as a hold it still takes the long press. The icon has no action of its own on any of them but the
 * template card, which reads its own.
 */
internal class MushroomActions private constructor(raw: JSONObject, defaultTap: String, defaultHold: String) {
    val tap: ActionConfig = read(raw, "tap_action", defaultTap, empty = NONE)
    val hold: ActionConfig = read(raw, "hold_action", defaultHold, empty = NOTHING)
    val doubleTap: ActionConfig? = ActionConfig.doubleTap(raw)

    companion object {
        private const val MORE_INFO = "more-info"
        private const val NONE = "none"
        private const val TOGGLE = "toggle"
        /** Runs nothing, as [NONE] does, but it's an action: a hold with it is bound. */
        private const val NOTHING = ""

        /** The cards whose own `setConfig` sets `tap_action: toggle` over MushroomBaseCard's `more-info` (`utils/base-card.ts`). */
        private val TOGGLE_CARDS = setOf("light", "fan", "cover", "climate", "humidifier").map { "custom:mushroom-$it-card" }.toSet()

        private fun read(raw: JSONObject, key: String, default: String, empty: String): ActionConfig = when {
            !raw.has(key) -> ActionConfig(default)
            else -> raw.optJSONObject(key)?.let { ActionConfig.parse(it, empty = empty) } ?: ActionConfig(MORE_INFO)
        }

        /** A card built on MushroomBaseCard, of [type]: every one holds to More Info. */
        fun ofCard(type: String, raw: JSONObject) =
            MushroomActions(raw, if (type in TOGGLE_CARDS) TOGGLE else MORE_INFO, MORE_INFO)

        /** A chip: the template and light chips toggle and hold to More Info (`template-chip.ts`, `light-chip.ts`); the others set nothing. */
        fun ofChip(type: String, raw: JSONObject) =
            if (type == "template" || type == "light") MushroomActions(raw, TOGGLE, MORE_INFO) else MushroomActions(raw, MORE_INFO, NONE)
    }
}
