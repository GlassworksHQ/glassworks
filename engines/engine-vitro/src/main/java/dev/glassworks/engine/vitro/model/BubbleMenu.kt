/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.model

import dev.glassworks.engine.vitro.data.EntityState
import org.json.JSONObject

/**
 * What a Bubble Card sub-button's menu lists and sends (3.4.3, components/dropdown: lists.js and helpers.js): the options
 * of [entity]'s own list, or of the one its `select_attribute` names. The modes of an alarm aren't here: arming and
 * disarming can need a code, for which Bubble shows a keypad.
 */
internal class BubbleMenu private constructor(val entity: String, private val list: Choice) {
    /** The options there are now, as they are: text, or a number or a boolean. Empty while the entity gives none. */
    fun options(s: EntityState?): List<Any> = when {
        s == null || s.state == "unavailable" -> emptyList()
        list === DIRECTION -> if (((s.attributes["supported_features"] as? Number)?.toInt() ?: 0) and FAN_SUPPORTS_DIRECTION != 0) listOf("forward", "reverse") else emptyList()
        else -> (s.attributes[list.attribute] as? List<*>).orEmpty().filterNotNull().filter { it is String || it is Number || it is Boolean }
    }

    /** `getSelectedAttribute`: the option it has, null for none. */
    fun selected(s: EntityState): Any? = if (list.current == null) s.state else s.attributes[list.current]?.takeIf { it != "" && it != false && (it as? Number)?.toDouble() != 0.0 }

    /** Where [value] is in [options], -1 for nowhere: `===`, for which 1 is 1.0 and not "1". */
    fun indexIn(options: List<Any>, value: Any?): Int = options.indexOfFirst { it == value || it is Number && value is Number && it.toDouble() == value.toDouble() }

    /** `getOptionIcon`: the attribute whose icons Home Assistant gives the options; null for none, or for [isHvac]. */
    val iconOf: String? get() = list.icon

    /** A thermostat's modes, which have icons of Bubble's own. */
    val isHvac: Boolean get() = list.attribute == "hvac_modes"

    /** `getTranslatedAttribute`: the attribute an option's name is a value of; null for the entity's state. */
    val nameOf: String? get() = list.name

    /** Its options are written with spaces and a capital, whatever Home Assistant makes of them. */
    val tidies: Boolean get() = list.tidies

    class Call(val domain: String, val service: String, val data: JSONObject)

    /** `callSelectService`: the one command that sets [option]. */
    fun call(option: Any) = Call(entity.substringBefore('.'), list.service, JSONObject().put("entity_id", entity).put(list.field, option))

    /** A list, the attribute that holds what is chosen ([current]; null: the state), and the command that chooses. */
    private class Choice(
        val attribute: String, val current: String?, val service: String, val field: String,
        val icon: String? = current, val name: String? = current, val tidies: Boolean = false,
    )

    companion object {
        private const val FAN_SUPPORTS_DIRECTION = 4
        private fun mode(list: String, one: String) = Choice(list, one, "set_$one", one)
        private fun named(list: String, current: String?, service: String, field: String) = Choice(list, current, service, field, icon = null, name = null, tidies = true)
        private val OPTIONS = named("options", null, "select_option", "option")
        private val DIRECTION = mode("direction", "direction")
        private val CHOICES: Map<String, List<Choice>> = mapOf(
            "climate" to listOf(
                Choice("hvac_modes", null, "set_hvac_mode", "hvac_mode"), mode("fan_modes", "fan_mode"), mode("swing_modes", "swing_mode"),
                mode("swing_horizontal_modes", "swing_horizontal_mode"), mode("preset_modes", "preset_mode"),
            ),
            "humidifier" to listOf(mode("available_modes", "mode")),
            "water_heater" to listOf(Choice("operation_list", null, "set_operation_mode", "operation_mode", icon = "operation_mode", name = null)),
            "fan" to listOf(mode("preset_modes", "preset_mode"), DIRECTION),
            "vacuum" to listOf(Choice("fan_speed_list", "fan_speed", "set_fan_speed", "fan_speed", icon = null)),
            "remote" to listOf(Choice("activity_list", "current_activity", "turn_on", "activity", icon = null, name = "activity")),
            "light" to listOf(named("effect_list", "effect", "turn_on", "effect")),
            "media_player" to listOf(named("source_list", "source", "select_source", "source"), named("sound_mode_list", "sound_mode", "select_sound_mode", "sound_mode")),
        )

        /** `getSubButtonOptions`: whether a sub-button of [entity] opens a menu. */
        fun isMenu(raw: JSONObject, entity: String?): Boolean =
            if (!raw.isNull("sub_button_type")) raw.opt("sub_button_type") == "select"
            else entity?.substringBefore('.') in SELECTS || raw.text("select_attribute") != null

        /** Alarm choices need confirmation from the panel and never use the ordinary select command. */
        fun isAlarm(raw: JSONObject, entity: String?): Boolean =
            entity?.substringBefore('.') == "alarm_control_panel" && raw.text("select_attribute") == "alarm_modes" && isMenu(raw, entity)

        /** The menu of a sub-button of [entity], or null for a list and an entity Bubble has no command for. */
        fun of(raw: JSONObject, entity: String?): BubbleMenu? {
            if (entity == null || !isMenu(raw, entity)) return null
            val domain = entity.substringBefore('.')
            val attribute = raw.text("select_attribute")
            if (domain in SELECTS) return if (attribute == null) BubbleMenu(entity, OPTIONS) else null
            return CHOICES[domain]?.firstOrNull { it.attribute == attribute }?.let { BubbleMenu(entity, it) }
        }

        private val SELECTS = setOf("select", "input_select")

        /** Every list, by the domain it's of: "" for the options of a select entity. */
        val LISTS: Map<String, List<String>> = SELECTS.associateWith { listOf("") } +
            CHOICES.mapValues { (_, lists) -> lists.map { it.attribute } } +
            ("alarm_control_panel" to listOf("alarm_modes"))
    }
}
