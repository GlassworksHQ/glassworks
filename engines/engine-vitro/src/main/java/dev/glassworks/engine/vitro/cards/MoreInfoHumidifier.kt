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
import org.json.JSONArray

/** more-info-humidifier.ts (frontend 20260930.5:61–204, 20261028.8 and 20261125.5:60–203). */
internal object MoreInfoHumidifierPresenter : MoreInfoPresenter {
    override val domains = setOf("humidifier")
    override val padding = MoreInfoPadding.CONTENT
    override val recheckOnUpdate = true
    const val MODES = 1

    override fun handOff(entityId: String, state: EntityState?): String? =
        if (state == null || supportsDialog(state)) MoreInfoRoute.customUi(state) else MoreInfoRoute.haDialog(state.domain, state)

    private fun supportsDialog(state: EntityState): Boolean {
        val attrs = state.attributes
        val features = attrs["supported_features"]
        if (features != null && (features !is Number || features.toDouble() != 0.0 && features.toDouble() != MODES.toDouble())) {
            return false
        }
        if (state.supports(MODES)) {
            val valid = when (val modes = attrs["available_modes"]) {
                null -> true
                is List<*> -> modes.all { it is String }
                is JSONArray -> (0 until modes.length()).all { modes.opt(it) is String }
                else -> false
            }
            if (!valid || attrs["mode"]?.let { it !is String } == true) return false
        }
        for (key in listOf("humidity", "current_humidity", "min_humidity", "max_humidity", "target_humidity_step")) {
            val value = attrs[key] ?: continue
            if (value !is Number || !value.toDouble().isFinite()) return false
        }
        fun number(key: String, default: Double) = (attrs[key] as? Number)?.toDouble() ?: default
        if (number("min_humidity", 0.0) >= number("max_humidity", 100.0) || number("target_humidity_step", 1.0) <= 0.0) {
            return false
        }
        return true
    }

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoHumidifierView(host.ctx, entityId)
        MoreInfoFlex.mount(host, view)
        return view
    }
}

private class MoreInfoHumidifierView(ctx: VitroCardContext, entityId: String) : MoreInfoDialColumn(ctx, entityId) {
    private val reading = CurrentValue()
    private val dial = ThermostatDialView(ctx, "%", showCurrentInDial = false, humidifierDialog = true)
    private val steps = steppers(dial, humidityKeys = true)
    private val power = HaControlSelectMenu(ctx, "mdi:power", HaText.ui("ui.card.humidifier.state"))
    private val mode = HaControlSelectMenu(ctx, "mdi:tune-variant", HaText.ui("ui.card.humidifier.mode"))
    private val target = DialTarget(dial, MoreInfoHumidifierPresenter, ::limits, "humidity", "set_humidity") { it.attributes["humidity"] as? Number }

    private fun limits(s: EntityState) = ((s.attributes["min_humidity"] as? Number)?.toDouble() ?: 0.0)..
        ((s.attributes["max_humidity"] as? Number)?.toDouble() ?: 100.0)

    init {
        current.addView(reading.root, LayoutParams(0, WRAP_CONTENT, 1f))
        addDial(dial, steps)
        addMenus(power, mode)
        pick(power, { it.state }, offered = { _, value -> value == "on" || value == "off" }) { value, _ -> if (value == "on") "turn_on" else "turn_off" }
        pick(mode, { it.attributes["mode"] }, offered = { s, value ->
            s.supports(MoreInfoHumidifierPresenter.MODES) && value in MoreInfoSheetLists.list(s, "available_modes")
        }) { value, data ->
            data.put("mode", value)
            "set_mode"
        }
    }

    override fun show(s: EntityState) {
        reading.bind(s, "current_humidity")
        val enabled = s.state != "unavailable"
        val value = target.value(s)
        val action = s.attributes["action"] as? String
        val state = HaStateDisplay.formatEntityState(s)
        fun number(key: String) = (s.attributes[key] as? Number)?.toDouble()
        dial.deviceClass = s.deviceClass
        dial.label = when {
            !enabled -> state
            !action.isNullOrEmpty() && action != "off" -> HaStateDisplay.attributeValue(s, "action", action, ctx.haConfig())
            value != null -> state
            else -> ""
        }
        val bounds = limits(s)
        dial.bind(
            min = bounds.start,
            max = bounds.endInclusive,
            step = number("target_humidity_step") ?: 1.0,
            current = number("current_humidity"),
            target = value,
            mode = s.state,
            action = action,
            stateLabel = state,
            readOnlyTarget = if (enabled) null else number("humidity"),
        )
        steps.visibility = if (value != null) VISIBLE else GONE
        val states = listOf("off", "on").map { it to HaStateDisplay.formatEntityState(s.copy(state = it)) }
        power.bind(states, picked(power) ?: s.state, enabled)
        mode.visibility = if (s.supports(MoreInfoHumidifierPresenter.MODES)) VISIBLE else GONE
        if (mode.visibility == GONE) return
        val selected = picked(mode) ?: s.attributes["mode"] as? String
        val groupIcons = HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())
        fun modeIcon(value: String) = HaDisplay.attributeIcon(s, "mode", value, groupIcons)
        mode.setIcon(if (selected.isNullOrEmpty()) "mdi:tune-variant" else modeIcon(selected))
        val options = MoreInfoSheetLists.list(s, "available_modes").map { it to HaStateDisplay.attributeValue(s, "mode", it, ctx.haConfig()) }
        mode.bind(options, selected, enabled, ::modeIcon)
    }
}
