/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HistoryPoint

/**
 * What mini-graph-card 0.13.0 makes of a state: its number on the graph and its text, through the `state_map` when there
 * is one (`src/main.js:726-763`, `968`, `1039-1046`), and the entity's icon.
 */
internal class MiniGraphStates(private val mg: MiniGraphConfig) {
    /**
     * A history's state as a number, or null for one the graph leaves out: its place in the `state_map` (`_convertState`),
     * else the number it is. Any thread. One that could be taken for a place is the next double up ([plain] gives it back):
     * the extrema's text is the state's, a number there and not that place's label.
     */
    fun number(state: String): Double? {
        val i = mg.stateMap.indexOfFirst { it.value == state }
        if (i >= 0) return i.toDouble()
        val n = if (state.isBlank()) Double.NaN else MiniGraphColors.jsNumber(state)
        return if (n.isNaN()) null else unmapped(n)
    }

    /** `computeState` of an entity's state: its label, else its number, "NaN" when it's none. */
    fun text(state: Any?, language: String): String {
        if (state is Number) return text(state.toDouble(), language)
        if (state is String) mg.stateMap.firstOrNull { it.value == state }?.let { return it.label }
        val n = when (state) {
            null -> Double.NaN // A missing path is undefined. An explicit JSON null is Number(null).
            org.json.JSONObject.NULL, false -> 0.0
            true -> 1.0
            is String -> MiniGraphColors.parseFloatJs(state)
            else -> MiniGraphColors.jsNumber(miniGraphArrayText(state))
        }
        return MiniGraphColors.formatState(n, mg.decimals, language)
    }

    /** main.js:961–978 maps a string strictly, then graph.js:214–258 reads numeric prefixes. */
    fun addAttribute(points: MiniGraphAttributePoints, time: Double, value: Any?) {
        if (value is Number) {
            points += HistoryPoint(time, value.toDouble())
            return
        }
        val raw = value as? String ?: miniGraphArrayText(value) ?: return
        val i = if (value is String) mg.stateMap.indexOfFirst { it.value == value } else -1
        if (i >= 0) {
            points += HistoryPoint(time, i.toDouble())
            return
        }
        val n = MiniGraphColors.parsePrefix(raw)
        if (!n.isFinite()) return
        // Only text gets the label's comma substitution. An array uses Number(array) even when parseFloat found a point.
        val label = when {
            !MiniGraphColors.jsNumber(raw).isNaN() -> null
            value is String -> unmapped(MiniGraphColors.parseFloatJs(raw))
            else -> Double.NaN
        }
        points.append(HistoryPoint(time, unmapped(n)), label)
    }

    /** `computeState` of a value on the graph: a whole one is a place in the `state_map`. */
    fun text(value: Double, language: String): String =
        value.takeIf(::isPlace)?.let { mg.stateMap[it.toInt()].label }
            ?: MiniGraphColors.formatState(value, mg.decimals, language)

    private fun unmapped(value: Double) = if (isPlace(value)) Math.nextUp(value) else value

    private fun isPlace(value: Double) = value == Math.rint(value) && value >= 0 && value < mg.stateMap.size

    companion object {
        /** The number a history's value stands for ([number]). */
        fun plain(value: Double): Double = Math.rint(value).let { if (it != value && Math.nextUp(it) == value) it else value }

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
