/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState

/**
 * What mini-graph-card 0.13.0 makes of a state: its number on the graph and its text, through the `state_map` when there
 * is one (`src/main.js:726-763`, `968`, `1039-1046`), and the entity's icon.
 */
internal class MiniGraphStates(private val mg: MiniGraphConfig) {
    /**
     * A history's state as a number, or null for one the graph leaves out: its place in the `state_map` (`_convertState`),
     * else the number it is. Any thread.
     */
    fun number(state: String): Double? {
        val i = mg.stateMap.indexOfFirst { it.value == state }
        if (i >= 0) return i.toDouble()
        return if (state.isBlank()) null else MiniGraphColors.jsNumber(state).takeUnless { it.isNaN() }
    }

    /** `computeState` of an entity's state: its label, else its number, "NaN" when it's none. */
    fun text(state: String?, language: String): String =
        mg.stateMap.firstOrNull { it.value == state }?.label
            ?: MiniGraphColors.formatState(MiniGraphColors.parseFloatJs(state ?: ""), mg.decimals, language)

    /** `computeState` of a value on the graph: a whole one is a place in the `state_map`. */
    fun text(value: Double, language: String): String =
        value.takeIf { it == Math.rint(it) && it >= 0 && it < mg.stateMap.size }?.let { mg.stateMap[it.toInt()].label }
            ?: MiniGraphColors.formatState(value, mg.decimals, language)

    companion object {
        /** `computeIcon(entity)` (`main.js:701-708`): the card's own, the entity's, else custom-card-helpers 1.6.6's `stateIcon`. */
        fun icon(configured: String?, s: EntityState?): String =
            (configured ?: s?.icon ?: s?.let(::stateIcon) ?: "hass:bookmark").replaceFirst("hass:", "mdi:")

        private fun stateIcon(s: EntityState): String = when (s.domain) {
            "binary_sensor" -> binarySensor(s.deviceClass, s.state == "off")
            "cover" -> cover(s)
            "sensor" -> sensor(s)
            "input_datetime" -> when {
                s.attributes["has_date"] != true -> "hass:clock"
                s.attributes["has_time"] != true -> "hass:calendar"
                else -> BarCardModel.domainIcon("input_datetime", s.state)
            }
            else -> BarCardModel.domainIcon(s.domain, s.state)
        }

        private fun binarySensor(deviceClass: String?, off: Boolean): String {
            val (whenOff, whenOn) = when (deviceClass) {
                "battery" -> "battery" to "battery-outline"
                "cold" -> "thermometer" to "snowflake"
                "connectivity" -> "server-network-off" to "server-network"
                "door" -> "door-closed" to "door-open"
                "garage_door" -> "garage" to "garage-open"
                "gas", "power", "problem", "safety", "smoke" -> "shield-check" to "alert"
                "heat" -> "thermometer" to "fire"
                "light" -> "brightness-5" to "brightness-7"
                "lock" -> "lock" to "lock-open"
                "moisture" -> "water-off" to "water"
                "motion" -> "walk" to "run"
                "occupancy", "presence" -> "home-outline" to "home"
                "opening" -> "square" to "square-outline"
                "plug" -> "power-plug-off" to "power-plug"
                "sound" -> "music-note-off" to "music-note"
                "vibration" -> "crop-portrait" to "vibrate"
                "window" -> "window-closed" to "window-open"
                else -> "radiobox-blank" to "checkbox-marked-circle"
            }
            return "hass:" + if (off) whenOff else whenOn
        }

        private fun cover(s: EntityState): String {
            val open = s.state != "closed"
            return when (s.deviceClass) {
                "garage" -> if (open) "hass:garage-open" else "hass:garage"
                "door" -> if (open) "hass:door-open" else "hass:door-closed"
                "shutter" -> if (open) "hass:window-shutter-open" else "hass:window-shutter"
                "blind" -> if (open) "hass:blinds-open" else "hass:blinds"
                "window" -> if (open) "hass:window-open" else "hass:window-closed"
                else -> BarCardModel.domainIcon("cover", s.state)
            }
        }

        private fun sensor(s: EntityState): String {
            SENSOR[s.deviceClass]?.let { return it }
            if (s.deviceClass == "battery") {
                val level = MiniGraphColors.jsNumber(s.state)
                if (level.isNaN()) return "hass:battery-unknown"
                val round = MiniGraphConfig.jsRound(level / 10) * 10
                return if (round >= 100) "hass:battery" else if (round <= 0) "hass:battery-alert" else "hass:battery-${round.toInt()}"
            }
            val unit = s.attributes["unit_of_measurement"]
            return if (unit == "°C" || unit == "°F") "hass:thermometer" else BarCardModel.domainIcon("sensor", s.state)
        }

        private val SENSOR = mapOf(
            "humidity" to "hass:water-percent", "illuminance" to "hass:brightness-5", "temperature" to "hass:thermometer",
            "pressure" to "hass:gauge", "power" to "hass:flash", "signal_strength" to "hass:wifi",
        )
    }
}
