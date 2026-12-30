/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaRelease
import org.json.JSONObject

/**
 * The commands HA's page sends to turn an entity on or off. No view in here: every card's context reads it, and one would
 * make a change to that view a change to every card.
 */
internal object ToggleCommands {
    /** HA's `STATES_OFF` (`common/const.ts`): a toggle turns these on, and every other state off. */
    val STATES_OFF = setOf("closed", "locked", "off")

    /**
     * Core 3ec1cf8f02, components/<domain>/services.py. Each registers toggle during setup. A feature
     * check limits which entities can handle it. Avoid fetching every service description on connect.
     */
    private val coreToggle = setOf(
        "alert", "automation", "climate", "cover", "fan", "homeassistant", "humidifier", "input_boolean",
        "light", "media_player", "remote", "script", "siren", "switch", "valve",
    )

    fun usesToggle(domain: String, config: JSONObject): Boolean =
        domain in coreToggle && HaRelease.hasReported(HaChange.CORE_TOGGLE, config)

    /** HA's `getToggleAction`: the domain's own on and off services, else `turn_on` / `turn_off`. */
    fun toggleAction(domain: String, on: Boolean): String {
        val special = mapOf(
            "button" to ("press" to null), "input_button" to ("press" to null), "scene" to ("turn_on" to null),
            "cover" to ("open_cover" to "close_cover"), "lock" to ("unlock" to "lock"),
            "valve" to ("open_valve" to "close_valve"),
        )[domain]
        return if (special != null) (if (on) special.first else special.second ?: special.first) else if (on) "turn_on" else "turn_off"
    }

    /**
     * HA's `turnOnOffEntities` (the entities card's header switch): the calls that turn [states] [on], leaving out what is
     * already, each a domain, its service and the ids. All in one `homeassistant` call but those whose domain has a
     * command of its own: a valve isn't turned on, it's opened.
     */
    fun callsFor(states: List<EntityState>, on: Boolean): List<Triple<String, String, List<String>>> =
        states.filter { (it.state in STATES_OFF) == on }
            .groupBy({ if (toggleAction(it.domain, true) != "turn_on") it.domain else "homeassistant" }, { it.entityId })
            .map { (domain, ids) -> Triple(domain, toggleAction(domain, on), ids) }
}
