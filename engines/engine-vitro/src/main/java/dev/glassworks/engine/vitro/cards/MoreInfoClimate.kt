/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.GeckoCutText
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setCssLetterSpacing
import dev.glassworks.ui.Inter
import org.json.JSONObject

/** A climate's dialog ([MoreInfoClimateView]), inside HA's 24 px `.content`, filling the sheet's height. */
internal object MoreInfoClimatePresenter : MoreInfoPresenter {
    override val domains = setOf("climate")
    override val padding = MoreInfoPadding.CONTENT

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoClimateView(host.ctx, entityId)
        MoreInfoFlex.mount(host, view)
        return MoreInfoBinding(view::bind)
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
internal class MoreInfoClimateView(private val ctx: VitroCardContext, private val entityId: String) : LinearLayout(ctx.context) {
    private enum class Control { TEMPERATURE, HUMIDITY }

    private val unit = ThermostatCardView.temperatureUnit(ctx)
    private val current = LinearLayout(ctx.context).apply { orientation = HORIZONTAL }
    private val currentTemperature = CurrentValue()
    private val currentHumidity = CurrentValue()
    private val temperature = ThermostatDialView(ctx, unit, showCurrentInDial = false)
    private val humidity = ThermostatDialView(ctx, "%", showCurrentInDial = false).apply { humidifier = true }
    private val temperatureFrame = FrameLayout(ctx.context)
    private val humidityFrame = FrameLayout(ctx.context)
    private val temperatureSteps = steppers(temperature, humidityKeys = false)
    private val humiditySteps = steppers(humidity, humidityKeys = true)
    private val toggle = HaIconToggleGroup(ctx, listOf(
        Triple("mdi:thermometer", HaText.ui("ui.dialogs.more_info_control.climate.temperature"), Control.TEMPERATURE),
        Triple("mdi:water-percent", HaText.ui("ui.dialogs.more_info_control.climate.humidity"), Control.HUMIDITY),
    ))
    private val controls = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val mode = HaControlSelectMenu(ctx, "mdi:thermostat", HaText.ui("ui.card.climate.mode"))
    private val preset = HaControlSelectMenu(ctx, "mdi:tune-variant", "")
    private val fan = HaControlSelectMenu(ctx, "mdi:fan", "")
    private val swing = HaControlSelectMenu(ctx, "mdi:arrow-oscillating", "")
    private val swingHorizontal = HaControlSelectMenu(ctx, "mdi:arrow-oscillating", "")
    private val selects = SelectFlow(ctx)
    private val defaultIcons = mapOf(preset to "mdi:tune-variant", fan to "mdi:fan", swing to "mdi:arrow-oscillating", swingHorizontal to "mdi:arrow-oscillating")
    private var control = Control.TEMPERATURE
    private val gapAbove: View
    private val gapBelow: View
    private val stepsMargin = ctx.px(10f)

    /** The picks waiting on HA ([wire]'s `_callServiceHelper`), each menu's, for the state [pickedOn] they were made on. */
    private val picked = HashMap<HaControlSelectMenu, String>()
    private var pickedOn: EntityState? = null

    init {
        orientation = VERTICAL
        current.addView(currentTemperature.root, LayoutParams(0, WRAP_CONTENT, 1f))
        current.addView(currentHumidity.root, LayoutParams(0, WRAP_CONTENT, 1f))
        addView(current, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(40f) })
        // `.controls` (flex: 1): the dial and the toggle, centred between the current values and the menus.
        gapAbove = MoreInfoFlex.addGap(this)
        val dial = ctx.px(320f)
        for ((frame, pair) in listOf(temperatureFrame to (temperature to temperatureSteps), humidityFrame to (humidity to humiditySteps))) {
            frame.addView(pair.first, FrameLayout.LayoutParams(dial, dial))
            // `.buttons`: 24 px apart, 10 px above the dial's bottom.
            frame.addView(pair.second, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = ctx.px(10f)
            })
            controls.addView(frame, LayoutParams(dial, dial))
        }
        // Until a state picks the control, the temperature's (`_mainControl`'s default), and no toggle.
        humidityFrame.visibility = GONE
        toggle.visibility = GONE
        // `.controls > *:not(:last-child)`: 24 px between the dial and the toggle.
        controls.addView(toggle, LayoutParams(WRAP_CONTENT, ctx.px(48f)).apply { topMargin = ctx.px(24f) })
        addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        gapBelow = MoreInfoFlex.addGap(this)
        // `.controls:not(:last-child)`: 24 px over the menus.
        addView(View(ctx.context), LayoutParams(MATCH_PARENT, ctx.px(24f)))
        for (menu in listOf(mode, preset, fan, swing, swingHorizontal)) selects.addView(menu, android.view.ViewGroup.LayoutParams(WRAP_CONTENT, ctx.px(48f)))
        addView(selectContainer(ctx, selects))
        wire()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        placeSteppers()
    }

    /**
     * The − and + where GeckoView snaps them (#2235 (d)). HA's `.controls` gaps share the column's leftover as
     * fractions, and `.buttons` sits 10 px over the dial's bottom from that fractional top, its border box snapped to
     * the nearest device px. [MoreInfoFlex]'s weights truncate the first gap, and Vitro's sizes are whole px (the
     * current values' 67 for HA's 67.2 at 1.5x), so the dial can sit up to a px over HA's (narrow sheet: 771 for 771.6)
     * and the buttons a whole px high (1164 for 1164.6, snapped to 1165). HA's places come from CSS sizes alone, at this
     * density: the column's height less its content ([exactContent]) is the leftover, half of it over the dial; only
     * the buttons' margin maps that to Vitro's px. A local fix that #2989 (exact flex gaps) would replace. Measure only:
     * the frame is measured again when the margin changes.
     */
    private fun placeSteppers() {
        val dp = ctx.dp
        val (above, content) = exactContent()
        // No leftover while the column wraps its content (its gaps took none), as HA's flex has none to share.
        val leftover = if (gapAbove.measuredHeight + gapBelow.measuredHeight == 0) 0f else (measuredHeight - content).coerceAtLeast(0f)
        // `.buttons`: 10 px over the bottom of the 320 px dial, 48 px tall.
        val exactTop = above + leftover / 2f + (320f - 10f - 48f) * dp
        val dialTop = current.measuredHeight + (current.layoutParams as LayoutParams).bottomMargin + gapAbove.measuredHeight
        for ((frame, steps) in listOf(temperatureFrame to temperatureSteps, humidityFrame to humiditySteps)) {
            val lp = steps.layoutParams as FrameLayout.LayoutParams
            // Gecko snaps the border box's top to the nearest device px; the margin puts Vitro's top there.
            val margin = if (frame.measuredHeight > 0 && steps.measuredHeight > 0) {
                dialTop + frame.measuredHeight - steps.measuredHeight - kotlin.math.floor(exactTop + 0.5f).toInt()
            } else stepsMargin
            if (lp.bottomMargin == margin) continue
            lp.bottomMargin = margin
            frame.forceLayout()
            frame.measure(MeasureSpec.makeMeasureSpec(frame.measuredWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(frame.measuredHeight, MeasureSpec.EXACTLY))
        }
    }

    /**
     * HA's column in device px at this density, from its CSS: how far the dial's top is under the column's top with no
     * leftover (`.current`'s lines, 4 px between them, its 40 px margin), and the whole content's height (that, the
     * 320 px dial, the toggle's 24 + 48 when shown, the 24 px over the menus, and the menus' rows: 48 px each, 12
     * apart).
     */
    private fun exactContent(): Pair<Float, Float> {
        val dp = ctx.dp
        val row = if (current.measuredHeight > 0) ((14f + 20f) * 1.2f * ctx.theme.fontScale + 4f) * dp else 0f
        val above = row + 40f * dp
        val toggleShown = toggle.visibility != GONE
        val rows = if (selects.measuredHeight > 0) (selects.measuredHeight + ctx.px(12f)) / (ctx.px(48f) + ctx.px(12f)) else 0
        val menus = if (rows > 0) (rows * 48f + (rows - 1) * 12f) * dp else 0f
        return above to above + 320f * dp + (if (toggleShown) (24f + 48f) * dp else 0f) + 24f * dp + menus
    }

    /**
     * `.current div`: the label (14 px at 80 %, 0.4 px tracking, 4 px under it) over the value (20 px / 500). The label
     * sits where GeckoView draws it (#2235): its baseline on Gecko's line box ([lineBox] `gecko`), and its line from
     * where Gecko's centred advance starts ([centreLabel]).
     */
    private inner class CurrentValue {
        val label = (cssLine(ctx, 14f, ctx.theme.primaryTextColor) as GeckoCutText).apply {
            alpha = 0.8f
            setCssLetterSpacing(0.4f / 14f)
            gravity = Gravity.CENTER
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> centreLabel() }
        }
        private var labelText: String? = null
        private var centredLayout: Layout? = null
        private var centredText: CharSequence? = null
        private var centredBox = 0
        private var centredSize = 0f
        val value: TextView = cssLine(ctx, 20f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply { gravity = Gravity.CENTER }
        val root = LinearLayout(ctx.context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(label, LayoutParams(MATCH_PARENT, lineBoxPx(ctx, 14f, 1.2f)).apply { bottomMargin = ctx.px(4f) })
            addView(value, LayoutParams(MATCH_PARENT, lineBoxPx(ctx, 20f, 1.2f)))
        }

        fun bind(s: EntityState, attribute: String): Boolean {
            val v = s.attributes[attribute]
            root.visibility = if (v == null) GONE else VISIBLE
            if (v == null) return false
            val name = HaDisplay.attributeName(s, attribute)
            if (name != labelText) {
                labelText = name
                label.text = name
                lineBox(ctx, label, 14f, 1.2f, gecko = true)
                // A fixed-size TextView takes a new text without a layout: one, so the line is placed again.
                label.requestLayout()
            }
            value.text = HaStateDisplay.attributeValue(s, attribute, v, config())
            return true
        }

        /**
         * The label's line from where GeckoView starts it: HA centres the whole advance, the letter spacing Gecko puts
         * after every letter included, on the column, to a fraction of a px (after is left of a right-to-left letter).
         * Android draws a centred line from `(left + right - (extent & ~1)) >> 1` (Layout.getLineStartPos, not
         * [Layout.getLineLeft]) with the extent signed: a left-to-right line starts there, its advance floored to an even
         * px; a right-to-left one ends there and runs left, its advance taken up to an even px. Android spaces each letter
         * half before and half after it
         * ([GeckoCutText.textOriginPx] moves the draw by the difference). Layout only; a line cut short keeps Android's
         * place. Measured once per text, layout, width and size: a dialog laid out again keeps its place.
         */
        private fun centreLabel() {
            val line = label.layout
            val box = label.width - label.compoundPaddingLeft - label.compoundPaddingRight
            val text = label.text
            val size = label.textSize
            if (line === centredLayout && text === centredText && box == centredBox && size == centredSize) return
            centredLayout = line
            centredText = text
            centredBox = box
            centredSize = size
            var origin = 0f
            if (line != null && line.lineCount == 1 && text.isNotEmpty() && box > 0) {
                val au = GeckoTextCut.appUnitsPerDevPx(ctx.dp)
                val advance = GeckoTextCut.advances(text, label.paint, au).sum().toFloat() / au
                val spacing = label.paint.letterSpacing * label.textSize
                val rtl = line.getParagraphDirection(0) == Layout.DIR_RIGHT_TO_LEFT
                val gecko = (box - advance) / 2f + if (rtl) spacing else 0f
                val extent = line.getLineMax(0)
                val androidLeft = if (rtl) ((box - (-extent.toInt() and 1.inv())) shr 1) - extent
                else ((box - (extent.toInt() and 1.inv())) shr 1).toFloat()
                if (advance <= box) origin = gecko - (androidLeft + spacing / 2f)
            }
            label.textOriginPx = origin
        }
    }

    /**
     * HA's config for `formatEntityAttributeValue`, with the temperature unit the dial uses ([ThermostatCardView.temperatureUnit],
     * °C) while HA's unit system hasn't arrived: the current temperature never shows without its unit.
     */
    private fun config(): JSONObject {
        val config = ctx.haConfig()
        if (config.optJSONObject("unit_system")?.has("temperature") == true) return config
        return JSONObject(config.toString()).put("unit_system", (config.optJSONObject("unit_system")?.let { JSONObject(it.toString()) } ?: JSONObject())
            .put("temperature", unit))
    }

    /** `ha-outlined-icon-button`s: 48 px, a 1 px outline and a 24 px icon in the secondary text color, 24 px apart. */
    private fun steppers(dial: ThermostatDialView, humidityKeys: Boolean): LinearLayout {
        val row = LinearLayout(ctx.context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = LAYOUT_DIRECTION_LTR
        }
        val signs = if (pageRtl(row)) listOf(1, -1) else listOf(-1, 1)
        signs.forEachIndexed { i, sign ->
            val button = FrameLayout(ctx.context).apply {
                tag = sign
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(ctx.px(1f).coerceAtLeast(1), ctx.theme.secondaryTextColor)
                }
                addView(MdiIconView(ctx.context).apply { setIcon(if (sign > 0) "mdi:plus" else "mdi:minus", ctx.theme.secondaryTextColor) },
                    FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
                isClickable = true
                applyHaRipple(this, 999f, ctx.theme.dark)
                if (humidityKeys) {
                    contentDescription = HaText.ui(if (sign > 0) "ui.components.climate-control.humidity_up" else "ui.components.climate-control.humidity_down")
                }
                setOnGuardedClick { dial.nudge(sign) }
            }
            row.addView(button, LayoutParams(ctx.px(48f), ctx.px(48f)).apply { if (i > 0) leftMargin = ctx.px(24f) })
        }
        return row
    }

    /**
     * ha-state-control-climate-temperature requires both the feature and its value. A stale single target must
     * neither mask a supported range nor enable a write. ClimateTargets already checks the range feature.
     */
    private fun EntityState.temperatureControl(): EntityState =
        if (supports(TARGET_TEMPERATURE) || attributes["temperature"] == null) this
        else copy(attributes = attributes - "temperature")

    private fun wire() {
        temperature.onCommit = commit@{ t ->
            val s = ctx.store[entityId]?.temperatureControl()
            // Only while the store still holds a single target (HA's state, not the dial's last bind).
            if (s == null || s.state == "unavailable" || ClimateTargets.of(s.attributes).value == null) return@commit
            ctx.callOptimistic(ClimateTargets.withValue(s, t), "climate", "set_temperature", JSONObject().put("entity_id", entityId).put("temperature", t))
        }
        temperature.onRangeCommit = commit@{ handle, low, high ->
            val s = ctx.store[entityId] ?: return@commit
            if (s.state == "unavailable") return@commit
            ClimateTargets.rangeToSend(handle, low, high, s.temperatureControl())?.let { (lo, hi) ->
                ctx.callOptimistic(ClimateTargets.withRange(s, lo, hi), "climate", "set_temperature", ClimateTargets.rangeData(entityId, lo, hi))
            }
        }
        temperature.onSelect = { styleTemperatureSteps(ctx.store[entityId]) }
        humidity.onCommit = commit@{ target ->
            val s = ctx.store[entityId] ?: return@commit
            if (s.state == "unavailable") return@commit
            val value: Number = if (target % 1.0 == 0.0) target.toInt() else target
            ctx.callOptimistic(s.copy(attributes = s.attributes + ("humidity" to value)), "climate", "set_humidity",
                JSONObject().put("entity_id", entityId).put("humidity", value))
        }
        toggle.onPick = { picked ->
            control = picked
            bind(ctx.store[entityId])
        }
        // `_callServiceHelper`: nothing sent for the value already set; the menu shows the pick until a new state
        // comes, or for 2 s, when HA resets its `stateObj` to resync the menus with the state.
        fun pick(menu: HaControlSelectMenu, current: (EntityState) -> Any?, service: String, key: String) {
            menu.onPick = pick@{ v ->
                val s = ctx.store[entityId] ?: return@pick
                if (current(s) == v) return@pick
                ctx.callService("climate", service, JSONObject().put("entity_id", entityId).put(key, v), null)
                if (pickedOn !== s) picked.clear()
                pickedOn = s
                picked[menu] = v
                bind(s)
                ctx.main.postDelayed({
                    if (pickedOn === s) {
                        picked.clear()
                        pickedOn = null
                        bind(ctx.store[entityId])
                    }
                }, RESYNC_MS)
            }
        }
        pick(mode, { it.state }, "set_hvac_mode", "hvac_mode")
        pick(preset, { it.attributes["preset_mode"] }, "set_preset_mode", "preset_mode")
        pick(fan, { it.attributes["fan_mode"] }, "set_fan_mode", "fan_mode")
        pick(swing, { it.attributes["swing_mode"] }, "set_swing_mode", "swing_mode")
        pick(swingHorizontal, { it.attributes["swing_horizontal_mode"] }, "set_swing_horizontal_mode", "swing_horizontal_mode")
    }

    fun bind(s: EntityState?) {
        s ?: return
        // A new state: the picks made on the one before are its to show now.
        if (s !== pickedOn) {
            picked.clear()
            pickedOn = null
        }
        val unavailable = s.state == "unavailable"
        val shown = listOf(currentTemperature.bind(s, "current_temperature"), currentHumidity.bind(s, "current_humidity"))
        current.visibility = if (shown.any { it }) VISIBLE else INVISIBLE
        // `willUpdate`: back to the temperature once the climate no longer takes a target humidity.
        val humidityTarget = s.supports(TARGET_HUMIDITY)
        if (!humidityTarget) control = Control.TEMPERATURE
        toggle.visibility = if (humidityTarget) VISIBLE else GONE
        toggle.bind(control)
        toggle.setToggles(!unavailable)
        temperatureFrame.visibility = if (control == Control.TEMPERATURE) VISIBLE else GONE
        humidityFrame.visibility = if (control == Control.HUMIDITY) VISIBLE else GONE
        bindTemperature(s)
        bindHumidity(s)
        bindMenus(s, unavailable)
    }

    private fun bindTemperature(s: EntityState) {
        val attrs = s.attributes
        val targets = ClimateTargets.of(s.temperatureControl().attributes)
        temperature.bind(
            min = (attrs["min_temp"] as? Number)?.toDouble() ?: 7.0,
            max = (attrs["max_temp"] as? Number)?.toDouble() ?: 35.0,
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
        // `_renderLabel`: unavailable, the action while it runs (off aside), else the state beside a target.
        val action = attrs["hvac_action"]?.toString()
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

    private fun bindHumidity(s: EntityState) {
        val attrs = s.attributes
        fun num(key: String) = (attrs[key] as? Number)?.toDouble()
        val unavailable = s.state == "unavailable"
        val target = num("humidity")?.takeIf { s.supports(TARGET_HUMIDITY) && !unavailable }
        // The humidifier's colors: `--state-humidifier-on-color` while the climate is active, never inverted.
        humidity.bind(
            min = num("min_humidity") ?: 0.0,
            max = num("max_humidity") ?: 100.0,
            step = num("target_humidity_step")?.takeIf { it > 0 } ?: 1.0,
            current = num("current_humidity"),
            target = target,
            mode = if (unavailable) "unavailable" else if (s.isActive) "on" else "off",
            action = null,
            stateLabel = HaStateDisplay.formatEntityState(s),
        )
        humidity.label = when {
            unavailable -> HaStateDisplay.formatEntityState(s)
            target == null -> HaStateDisplay.formatEntityState(s)
            else -> HaText.ui("ui.card.climate.humidity_target")
        }
        humiditySteps.visibility = if (target != null) VISIBLE else GONE
    }

    private fun bindMenus(s: EntityState, unavailable: Boolean) {
        // The HVAC mode: `compareClimateHvacModes`, each as `formatEntityState` names it, its icon the current mode's.
        val modes = MoreInfoSheetLists.list(s, "hvac_modes").sortedBy { HVAC_MODE_ORDER.indexOf(it) }
        val shownMode = picked[mode] ?: s.state
        mode.setIcon(hvacModeIcon(shownMode))
        mode.bind(modes.map { it to HaStateDisplay.formatEntityState(s.copy(state = it)) }, shownMode, !unavailable)
        fun attributeMenu(menu: HaControlSelectMenu, feature: Int, list: String, attribute: String) {
            val show = s.supports(feature) && s.attributes[list] != null
            menu.visibility = if (show) VISIBLE else GONE
            if (!show) return
            menu.setLabel(HaDisplay.attributeName(s, attribute))
            // `renderIcon`: the current value's attribute icon (`ha-attribute-icon`), none for a value without one;
            // the slot's icon only while there's no value.
            val value = picked[menu] ?: s.attributes[attribute]?.toString()
            menu.setIcon(if (value == null) defaultIcons.getValue(menu) else HaDisplay.attributeIcon(s, attribute, value))
            val options = MoreInfoSheetLists.list(s, list).map { it to HaStateDisplay.attributeValue(s, attribute, it, ctx.haConfig()) }
            menu.bind(options, value, !unavailable)
        }
        attributeMenu(preset, PRESET_MODE, "preset_modes", "preset_mode")
        attributeMenu(fan, MoreInfoGaps.CLIMATE_FAN_MODE, "fan_modes", "fan_mode")
        attributeMenu(swing, MoreInfoGaps.CLIMATE_SWING_MODE, "swing_modes", "swing_mode")
        attributeMenu(swingHorizontal, MoreInfoGaps.CLIMATE_SWING_HORIZONTAL_MODE, "swing_horizontal_modes", "swing_horizontal_mode")
    }

    private companion object {
        /** HA's `ClimateEntityFeature` (`data/feature/climate_entity_feature.ts`). */
        const val TARGET_TEMPERATURE = 1
        const val TARGET_HUMIDITY = 4
        const val PRESET_MODE = 16

        /** `_callServiceHelper`'s wait before it resyncs the menus with the state. */
        const val RESYNC_MS = 2000L
    }
}
