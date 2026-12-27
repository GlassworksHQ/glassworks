/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext

/** more-info-water_heater.ts (frontend 20260930.5:55–208, 20261028.8 and 20261125.5:54–207).
 * ON_OFF (8) adds no separate control to the dialog. HA uses the operation menu for that.
 */
internal object MoreInfoWaterHeaterPresenter : MoreInfoTargetPresenter(
    "water_heater", 15, listOf("temperature", "current_temperature", "min_temp", "max_temp", "target_temp_step"),
) {
    const val TARGET_TEMPERATURE = 1
    const val OPERATION_MODE = 2
    const val AWAY_MODE = 4

    override fun supportsDialog(state: EntityState): Boolean {
        val attrs = state.attributes
        if (state.supports(OPERATION_MODE) && !validModes(attrs["operation_list"])) return false
        if (state.supports(AWAY_MODE) && attrs["away_mode"] !in listOf(null, "on", "off")) return false
        // ha-state-control-water_heater-temperature has no fallback min_temp/max_temp; hand off when a writable target lacks them.
        val min = state.reading("min_temp")
        val max = state.reading("max_temp")
        val writable = state.supports(TARGET_TEMPERATURE) && state.reading("temperature") != null
        if (writable && (min == null || max == null)) return false
        if (min != null && max != null && min >= max) return false
        return (state.reading("target_temp_step") ?: 1.0) >= 0
    }

    override fun column(ctx: VitroCardContext, entityId: String): MoreInfoDialColumn = MoreInfoWaterHeaterView(ctx, entityId)
}

private class MoreInfoWaterHeaterView(ctx: VitroCardContext, entityId: String) : MoreInfoDialColumn(ctx, entityId) {
    private val reading = CurrentValue()
    private val dial = ThermostatDialView(ctx, unit, showCurrentInDial = false).apply { waterHeater = true }
    private val steps = steppers(dial, humidityKeys = false)
    private val operation = HaControlSelectMenu(ctx, "mdi:water-boiler", HaText.ui("ui.card.water_heater.mode"))
    private val away = HaControlSelectMenu(ctx, "mdi:account", "")
    private val target = DialTarget(dial, MoreInfoWaterHeaterPresenter, ::limits, "temperature", "set_temperature", HaText.ui("ui.card.water_heater.target_temperature")) {
        if (it.supports(MoreInfoWaterHeaterPresenter.TARGET_TEMPERATURE)) it.reading("temperature") else null
    }

    private fun limits(s: EntityState): ClosedFloatingPointRange<Double>? {
        val lo = s.reading("min_temp") ?: return null
        val hi = s.reading("max_temp") ?: return null
        return if (lo < hi) lo..hi else null
    }

    init {
        current.addView(reading.root, LayoutParams(0, WRAP_CONTENT, 1f))
        addDial(dial, steps)
        addMenus(operation, away)
        pick(operation, { it.state }, offered = { s, value ->
            s.supports(MoreInfoWaterHeaterPresenter.OPERATION_MODE) && value in MoreInfoSheetLists.list(s, "operation_list")
        }, turnsOff = { it == "off" }) { value, data ->
            data.put("operation_mode", value)
            "set_operation_mode"
        }
        // HA compares booleans here. An absent away_mode leaves the menu blank and counts as off.
        pick(away, { if (it.attributes["away_mode"] == "on") "on" else "off" },
            offered = { s, _ -> s.supports(MoreInfoWaterHeaterPresenter.AWAY_MODE) }) { value, data ->
            data.put("away_mode", value == "on")
            "set_away_mode"
        }
    }

    override fun show(s: EntityState) {
        reading.bind(s, "current_temperature")
        val value = target.value(s)
        val state = HaStateDisplay.formatEntityState(s)
        dial.label = if (value == null || value == 0.0) state else HaText.ui("ui.card.water_heater.target")
        val bounds = limits(s)
        dial.bind(
            min = bounds?.start ?: 0.0,
            max = bounds?.endInclusive ?: 100.0,
            step = ClimateTargets.stepOf(s.attributes, unit),
            current = s.reading("current_temperature").takeIf { bounds != null },
            target = value.takeIf { bounds != null },
            mode = s.state,
            action = null,
            stateLabel = state,
        )
        steps.visibility = if (value != null && bounds != null) VISIBLE else GONE
        val enabled = s.state != "unavailable"
        operation.visibility = if (s.supports(MoreInfoWaterHeaterPresenter.OPERATION_MODE) && s.attributes["operation_list"] != null) VISIBLE else GONE
        if (operation.visibility == VISIBLE) {
            val modes = sortedModes(MoreInfoSheetLists.list(s, "operation_list"), WATER_HEATER_MODE_ORDER)
            val selected = picked(operation) ?: s.state
            val groupIcons = HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())
            fun modeIcon(value: String) = HaDisplay.attributeIcon(s, "operation_mode", value, groupIcons)
            operation.setIcon(if (selected.isEmpty()) "mdi:water-boiler" else modeIcon(selected))
            operation.bind(modes.map { it to HaStateDisplay.formatEntityState(s.copy(state = it)) }, selected, enabled, ::modeIcon)
        }
        away.visibility = if (s.supports(MoreInfoWaterHeaterPresenter.AWAY_MODE)) VISIBLE else GONE
        if (away.visibility == VISIBLE) {
            val selected = picked(away) ?: s.attributes["away_mode"] as? String
            fun awayIcon(value: String?) = if (value == "on") "mdi:account-arrow-right" else "mdi:account"
            away.setIcon(awayIcon(selected))
            away.setLabel(HaDisplay.attributeName(s, "away_mode"))
            val modes = listOf("on", "off").map { it to HaStateDisplay.attributeValue(s, "away_mode", it, ctx.haConfig()) }
            away.bind(modes, selected, enabled, ::awayIcon)
        }
    }
}
