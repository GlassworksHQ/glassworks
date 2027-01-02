/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

/** A climate's dialog ([MoreInfoClimateView]), inside HA's 24 px `.content`, filling the sheet's height. */
internal object MoreInfoClimatePresenter : MoreInfoPresenter {
    override val domains = setOf("climate")
    override val padding = MoreInfoPadding.CONTENT
    override val recheckOnUpdate = true

    override fun handOff(entityId: String, state: EntityState?): String? {
        MoreInfoRoute.customUi(state)?.let { return it }
        state ?: return null
        val attrs = if (state.supports(1) || state.attributes["temperature"] == null) state.attributes else state.attributes - "temperature"
        val targets = ClimateTargets.of(attrs)
        if (targets.value != null || targets.isRange) {
            val min = state.reading("min_temp")
            val max = state.reading("max_temp")
            if (min == null || max == null || !min.isFinite() || !max.isFinite() || min >= max) {
                return MoreInfoRoute.haDialog(state.domain, state)
            }
        }
        return null
    }

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoClimateView(host.ctx, entityId)
        view.unclipBody(host.body)
        MoreInfoFlex.mount(host, view)
        return view
    }
}

/**
 * `more-info-climate` (frontend 20261125.1, #1906): the current temperature and humidity (`.current`, 40 px over the
 * controls), the main control (`ha-state-control-climate-temperature`, or `-humidity` once the temperature/humidity
 * toggle picks it, a 320 px dial with its − and + in the opening), the toggle for a climate with `TARGET_HUMIDITY`,
 * then `ha-more-info-control-select-container`'s menus: the HVAC mode, and the preset, fan, swing and horizontal swing
 * modes each climate supports and lists. Every word is HA's (`formatEntityState`, `formatEntityAttributeName` and
 * `formatEntityAttributeValue`, the frontend's own strings).
 */
internal class MoreInfoClimateView(ctx: VitroCardContext, entityId: String) : MoreInfoDialColumn(ctx, entityId) {
    private enum class Control { TEMPERATURE, HUMIDITY }

    private val currentTemperature = CurrentValue()
    private val currentHumidity = CurrentValue()
    private val temperature = ThermostatDialView(ctx, unit, showCurrentInDial = false)
    private val temperatureSteps = steppers(temperature, humidityKeys = false)
    private val temperatureFrame = addDial(temperature, temperatureSteps)
    private var humidity: ThermostatDialView? = null
    private var humiditySteps: LinearLayout? = null
    private var humidityFrame: android.widget.FrameLayout? = null
    private val toggle = HaIconToggleGroup(ctx, listOf(
        Triple("mdi:thermometer", HaText.ui("ui.dialogs.more_info_control.climate.temperature"), Control.TEMPERATURE),
        Triple("mdi:water-percent", HaText.ui("ui.dialogs.more_info_control.climate.humidity"), Control.HUMIDITY),
    ))
    private val mode = HaControlSelectMenu(ctx, "mdi:thermostat", HaText.ui("ui.card.climate.mode"))
    private val attrMenus = arrayOfNulls<HaControlSelectMenu>(4)
    private var control = Control.TEMPERATURE

    init {
        current.addView(currentTemperature.root, LayoutParams(0, WRAP_CONTENT, 1f))
        current.addView(currentHumidity.root, LayoutParams(0, WRAP_CONTENT, 1f))
        toggle.visibility = GONE
        addToggle(toggle)
        addMenus(mode)
        wire()
    }

    /**
     * ha-state-control-climate-temperature requires both the feature and its value. A stale single target must
     * neither mask a supported range nor enable a write. ClimateTargets already checks the range feature.
     */
    private fun EntityState.temperatureControl(): EntityState =
        if (supports(TARGET_TEMPERATURE) || attributes["temperature"] == null) this
        else copy(attributes = attributes - "temperature")

    private fun EntityState.temperatureLimits(): ClosedFloatingPointRange<Double>? {
        val low = (attributes["min_temp"] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return null
        val high = (attributes["max_temp"] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return null
        return if (low < high) low..high else null
    }

    private fun EntityState.humidityLimits(): ClosedFloatingPointRange<Double> {
        val low = (attributes["min_humidity"] as? Number)?.toDouble() ?: 0.0
        val high = (attributes["max_humidity"] as? Number)?.toDouble() ?: 100.0
        return low..high
    }

    private fun wire() {
        temperature.onCommit = commit@{ t ->
            val s = live(temperature)?.temperatureControl()
            // Only while the store still holds a single target (HA's state, not the dial's last bind).
            if (s == null || s.state == "unavailable" || ClimateTargets.of(s.attributes).value == null) return@commit
            val limits = s.temperatureLimits()
            if (limits == null || t !in limits) {
                bindTemperatureDial(s)
                return@commit
            }
            ctx.callOptimistic(ClimateTargets.withValue(s, t), "climate", "set_temperature", JSONObject().put("entity_id", entityId).put("temperature", t))
            bind(ctx.store[entityId])
        }
        temperature.onRangeCommit = commit@{ handle, low, high ->
            val s = live(temperature) ?: return@commit
            val limits = s.temperatureLimits()
            // Reject an edited end outside the live limits. The untouched end comes from the store.
            if (s.state == "unavailable" || limits == null ||
                handle != ClimateHandle.HIGH && low !in limits || handle != ClimateHandle.LOW && high !in limits) {
                bind(ctx.store[entityId])
                return@commit
            }
            ClimateTargets.rangeToSend(handle, low, high, s.temperatureControl())?.let { (lo, hi) ->
                ctx.callOptimistic(ClimateTargets.withRange(s, lo, hi), "climate", "set_temperature", ClimateTargets.rangeData(entityId, lo, hi))
                bind(ctx.store[entityId])
            }
        }
        temperature.onSelect = { styleTemperatureSteps(ctx.store[entityId]) }
        toggle.onPick = { picked ->
            control = picked
            bind(ctx.store[entityId])
        }
        wireMenu(mode, "hvac_mode")
    }

    private fun wireMenu(menu: HaControlSelectMenu, key: String, feature: Int? = null) {
        pick(menu, { if (feature == null) it.state else it.attributes[key] }, offered = { s, value ->
            (feature == null || s.supports(feature)) && value in MoreInfoSheetLists.list(s, key + "s")
        }, turnsOff = { feature == null && it == "off" }) { value, data ->
            data.put(key, value)
            "set_$key"
        }
    }

    private fun ensureHumidity() {
        if (humidity != null) return
        val dial = ThermostatDialView(ctx, "%", showCurrentInDial = false).apply { humidifier = true }
        val steps = steppers(dial, humidityKeys = true)
        val frame = addDial(dial, steps).apply { visibility = GONE }
        dial.onCommit = commit@{ target ->
            val s = live(dial) ?: return@commit
            val limits = s.humidityLimits()
            if (s.state == "unavailable" || !s.supports(TARGET_HUMIDITY) || s.attributes["humidity"] !is Number ||
                limits.start >= limits.endInclusive || target !in limits) {
                bindHumidityDial(s)
                return@commit
            }
            val value: Number = if (target % 1.0 == 0.0) target.toInt() else target
            ctx.callOptimistic(s.copy(attributes = s.attributes + ("humidity" to value)), "climate", "set_humidity",
                JSONObject().put("entity_id", entityId).put("humidity", value))
            bind(ctx.store[entityId])
        }
        humidity = dial
        humiditySteps = steps
        humidityFrame = frame
    }

    override fun show(s: EntityState) {
        val unavailable = s.state == "unavailable"
        val shown = listOf(currentTemperature.bind(s, "current_temperature"), currentHumidity.bind(s, "current_humidity"))
        current.visibility = if (shown.any { it }) VISIBLE else INVISIBLE
        // `willUpdate`: back to the temperature once the climate no longer takes a target humidity.
        val humidityTarget = s.supports(TARGET_HUMIDITY)
        if (!humidityTarget) control = Control.TEMPERATURE else ensureHumidity()
        toggle.visibility = if (humidityTarget) VISIBLE else GONE
        toggle.bind(control)
        toggle.setToggles(!unavailable)
        temperatureFrame.visibility = if (control == Control.TEMPERATURE) VISIBLE else GONE
        humidityFrame?.visibility = if (humidityTarget && control == Control.HUMIDITY) VISIBLE else GONE
        bindTemperature(s)
        if (humidity != null) bindHumidity(s)
        bindMenus(s, unavailable)
    }

    private fun bindTemperatureDial(s: EntityState): ClimateTargets {
        val attrs = s.attributes
        val targets = ClimateTargets.of(s.temperatureControl().attributes)
        val limits = s.temperatureLimits()
        temperature.bind(
            min = limits?.start ?: 7.0,
            max = limits?.endInclusive ?: 35.0,
            step = ClimateTargets.stepOf(attrs, unit),
            current = (attrs["current_temperature"] as? Number)?.toDouble(),
            target = targets.value,
            mode = s.state,
            action = attrs["hvac_action"] as? String,
            stateLabel = HaStateDisplay.formatEntityState(s),
            low = targets.low,
            high = targets.high,
            hvacModes = MoreInfoSheetLists.list(s, "hvac_modes"),
        )
        return targets
    }

    private fun bindTemperature(s: EntityState) {
        val targets = bindTemperatureDial(s)
        // `_renderLabel`: unavailable, the action while it runs (off aside), else the state beside a target.
        val action = s.attributes["hvac_action"]?.toString()
        val targetShown = targets.value != null || targets.isRange
        temperature.label = when {
            s.state == "unavailable" -> HaStateDisplay.formatEntityState(s)
            action != null && action != "off" -> HaStateDisplay.attributeValue(s, "hvac_action", action, ctx.haConfig())
            targetShown -> HaStateDisplay.formatEntityState(s)
            else -> ""
        }
        temperatureSteps.visibility = if (s.state != "unavailable" && targetShown) VISIBLE else GONE
        styleTemperatureSteps(s)
    }

    /** The − and + for the single target, or for the range's selected end, named and outlined after it (HA's colors). */
    private fun styleTemperatureSteps(s: EntityState?) {
        val handle = temperature.selected.takeIf { temperature.isRange }
        val colored = handle != null && s?.isActive == true
        val outline = if (colored) temperature.handleColor(handle!!) else ctx.theme.secondaryTextColor
        for (i in 0 until temperatureSteps.childCount) {
            val button = temperatureSteps.getChildAt(i)
            val up = button.tag == 1
            button.contentDescription = HaText.ui("ui.components.climate-control." + when (handle) {
                ClimateHandle.LOW -> if (up) "lower_temperature_up" else "lower_temperature_down"
                ClimateHandle.HIGH -> if (up) "upper_temperature_up" else "upper_temperature_down"
                null -> if (up) "temperature_up" else "temperature_down"
            })
            (button.background as? GradientDrawable)?.setStroke(ctx.px(1f).coerceAtLeast(1), outline)
        }
    }

    /** The dial's target, if it has one. */
    private fun bindHumidityDial(s: EntityState): Double? {
        val dial = humidity ?: return null
        val attrs = s.attributes
        fun num(key: String) = (attrs[key] as? Number)?.toDouble()
        val unavailable = s.state == "unavailable"
        val target = num("humidity")?.takeIf { s.supports(TARGET_HUMIDITY) && !unavailable }
        // The humidifier's colors: `--state-humidifier-on-color` while the climate is active, never inverted.
        val limits = s.humidityLimits()
        dial.bind(
            min = limits.start,
            max = limits.endInclusive,
            step = num("target_humidity_step")?.takeIf { it > 0 } ?: 1.0,
            current = num("current_humidity"),
            target = target,
            mode = if (unavailable) "unavailable" else if (s.isActive) "on" else "off",
            action = null,
            stateLabel = HaStateDisplay.formatEntityState(s),
        )
        return target
    }

    private fun bindHumidity(s: EntityState) {
        val dial = humidity ?: return
        val target = bindHumidityDial(s)
        // HA tests the caption for truthiness but keeps the slider and steps for a zero target.
        dial.label = if (target == null || target == 0.0) HaStateDisplay.formatEntityState(s)
        else HaText.ui("ui.card.climate.humidity_target")
        humiditySteps?.visibility = if (target != null) VISIBLE else GONE
    }

    private fun bindMenus(s: EntityState, unavailable: Boolean) {
        // The HVAC mode: `compareClimateHvacModes`, each as `formatEntityState` names it, its icon the current mode's.
        val modes = MoreInfoSheetLists.list(s, "hvac_modes").sortedBy { HVAC_MODE_ORDER.indexOf(it) }
        val shownMode = picked(mode) ?: s.state
        mode.setIcon(hvacModeIcon(shownMode))
        mode.bind(modes.map { it to HaStateDisplay.formatEntityState(s.copy(state = it)) }, shownMode, !unavailable, ::hvacModeIcon)
        var insertAt = 1
        val groupIcons = HaRelease.has(HaChange.GROUP_ATTRIBUTE_VALUES, ctx.haConfig())
        fun attributeMenu(slot: Int, defaultIcon: String, feature: Int, list: String, attribute: String) {
            val existing = attrMenus[slot]
            val show = s.supports(feature) && s.attributes[list] != null
            if (!show) {
                existing?.visibility = GONE
                if (existing != null) insertAt++
                return
            }
            val menu = existing ?: HaControlSelectMenu(ctx, defaultIcon, "").also { m ->
                wireMenu(m, attribute, feature)
                addMenuAt(insertAt, m)
                attrMenus[slot] = m
            }
            insertAt++
            menu.visibility = VISIBLE
            menu.setLabel(HaDisplay.attributeName(s, attribute))
            // `renderIcon`: the current value's attribute icon (`ha-attribute-icon`), none for a value without one;
            // the slot's icon only while there's no value.
            fun optionIcon(v: String) = HaDisplay.attributeIcon(s, attribute, v, groupIcons)
            val value = picked(menu) ?: s.attributes[attribute]?.toString()
            menu.setIcon(if (value.isNullOrEmpty()) defaultIcon else optionIcon(value))
            val options = MoreInfoSheetLists.list(s, list).map { it to HaStateDisplay.attributeValue(s, attribute, it, ctx.haConfig()) }
            menu.bind(options, value, !unavailable, ::optionIcon)
        }
        attributeMenu(0, "mdi:tune-variant", PRESET_MODE, "preset_modes", "preset_mode")
        attributeMenu(1, "mdi:fan", MoreInfoGaps.CLIMATE_FAN_MODE, "fan_modes", "fan_mode")
        attributeMenu(2, "mdi:arrow-oscillating", MoreInfoGaps.CLIMATE_SWING_MODE, "swing_modes", "swing_mode")
        attributeMenu(3, "mdi:arrow-oscillating", MoreInfoGaps.CLIMATE_SWING_HORIZONTAL_MODE, "swing_horizontal_modes", "swing_horizontal_mode")
    }

    private companion object {
        /** HA's `ClimateEntityFeature` (`data/feature/climate_entity_feature.ts`). */
        const val TARGET_TEMPERATURE = 1
        const val TARGET_HUMIDITY = 4
        const val PRESET_MODE = 16
    }
}
