/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.HaGridSize

/**
 * `custom:mushroom-light-card` with controls, or with its name or icon hidden (else [TileCardView] draws it): Mushroom's light card, the state
 * (or the brightness) under the name and, under them, the brightness, color temperature or color slider; with more
 * than one, buttons switch between them. Off, the shape and the slider take the disabled color.
 */
class MushroomLightCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val wanted = listOfNotNull(
        "brightness_control".takeIf { config.raw.optBoolean("show_brightness_control") },
        "color_temp_control".takeIf { config.raw.optBoolean("show_color_temp_control") },
        "color_control".takeIf { config.raw.optBoolean("show_color_control") },
    )
    private val row = controlRow()
    private var activeControl: String? = null
    private val slider = mushroomSlider(mushroomLightColor(ctx)) { frac -> commit(frac) }
    private val switchButtons = LinkedHashMap<String, View>()
    private val lastState: EntityState? get() = eid?.let { ctx.store[it] }

    init {
        addCell(row, slider, fill = true)
        slider.showWhileSliding({ lastState }, { s, at ->
            // Only the brightness control says where it is.
            if (activeControl == "brightness_control") s.with("brightness", BRIGHTNESS.toValue(at).roundToInt() * 255 / 100.0) else s
        }) { setSecondary(mushroomStateLine(config.type, it)) }
        start()
    }

    /** Mushroom's `_controls`: the wanted controls the light supports. */
    private fun controlsFor(s: EntityState?): List<String> {
        val modes = (s?.attributes?.get("supported_color_modes") as? List<*>)?.map { it.toString() }.orEmpty()
        return wanted.filter { c ->
            when (c) {
                "brightness_control" -> modes.any { it != "onoff" } || s?.attributes?.containsKey("brightness") == true
                "color_temp_control" -> "color_temp" in modes
                else -> modes.any { it in COLOR_MODES }
            }
        }
    }

    private fun commit(frac: Float) {
        when (activeControl) {
            "color_temp_control" -> {
                val s = eid?.let { ctx.store[it] }
                val min = (s?.attributes?.get("min_color_temp_kelvin") as? Number)?.toDouble() ?: 2700.0
                val max = (s?.attributes?.get("max_color_temp_kelvin") as? Number)?.toDouble() ?: 6500.0
                val k = (min + frac * (max - min)).roundToInt()
                // light-color-temp-control.ts: the slider keeps the dropped temperature (callShowing), with the matching
                // `rgb_color` so the light's tint follows.
                callShowing({ it.on("color_temp_kelvin" to k, "color_mode" to "color_temp", "rgb_color" to rgbList(LightColor.kelvinToArgb(k))) },
                    "light", "turn_on") { it.put("color_temp_kelvin", k) }
            }
            "color_control" -> {
                // light-color-control.ts `onChange`: the slider's percent (step 1) as a fully saturated hue, sent as
                // `rgb_color` (`_percentToRGB`), and kept in its own `_percent` (callShowing, which shows the matching
                // `hs_color` too).
                val hue = Math.round(frac * 100f) * 3.6f
                val rgb = rgbList(LightColor.hsvToArgb(hue, 1f, 1f))
                callShowing({ it.on("rgb_color" to rgb, "hs_color" to listOf(hue.toDouble(), 100.0), "color_mode" to "rgb") }, "light", "turn_on") {
                    it.put("rgb_color", JSONArray(rgb))
                }
            }
            // mushroom-light-brightness-control's slider runs from 1 to 100 (`min=1`, mushroom-slider's
            // `percentageToValue`, rounded to its step of 1): it never turns the light off. It keeps the dropped level
            // (callShowing); HA makes brightness_pct round(pct * 255 / 100), half to even.
            else -> {
                val pct = BRIGHTNESS.toValue(frac).roundToInt()
                val bri = Math.rint(pct * 255.0 / 100.0).toInt()
                callShowing({ it.on("brightness" to bri) }, "light", "turn_on") { it.put("brightness_pct", pct) }
            }
        }
    }

    override fun render(s: EntityState?) {
        val on = s?.isActive == true
        val color = (if (config.raw.optBoolean("use_light_color", false)) s?.mushroomOwnColor() else null) ?: mushroomLightColor(ctx)
        val icon = MdiIcons.resolveIconName(null, s)
        if (on) setShape(icon, color, true, mushroomDisc(config.type, config.raw, s)) else setShapeDisabled(icon)
        val brightness = (s?.attributes?.get("brightness") as? Number)?.toDouble()
        setSecondary(s?.let { mushroomStateLine(config.type, it) } ?: "…")
        val available = controlsFor(s)
        if (activeControl !in available) activeControl = available.firstOrNull()
        // mushroom-slider `.disabled=${!isAvailable(entity)}`: no drag, nothing sent.
        slider.isEnabled = s != null && s.state != "unavailable"
        // The other controls as buttons beside the active one.
        if (switchButtons.keys != available.toSet()) {
            switchButtons.values.forEach { row.removeView(it) }
            switchButtons.clear()
            if (available.size > 1) available.forEach { c ->
                val b = mushroomButton(CONTROL_ICONS.getValue(c), c) { activeControl = c; eid?.let { render(ctx.store[it]) } }
                switchButtons[c] = b
                row.addView(b, LinearLayout.LayoutParams(ctx.px(controlButtonWidth), ctx.px(controlHeight)).apply { marginStart = ctx.px(controlGap) })
            }
        }
        switchButtons.forEach { (c, b) -> b.visibility = if (c == activeControl) GONE else VISIBLE }
        when (activeControl) {
            "color_temp_control" -> {
                val min = (s?.attributes?.get("min_color_temp_kelvin") as? Number)?.toInt() ?: 2700
                val max = (s?.attributes?.get("max_color_temp_kelvin") as? Number)?.toInt() ?: 6500
                slider.trackGradient = IntArray(5) { i -> dev.glassworks.engine.vitro.data.LightColor.kelvinToArgb(min + (max - min) * i / 4) }
                val k = (s?.attributes?.get("color_temp_kelvin") as? Number)?.toDouble()
                slider.setValue(if (k == null) 0f else ((k - min) / (max - min)).toFloat(), active = on && k != null)
            }
            "color_control" -> {
                slider.trackGradient = IntArray(7) { i -> dev.glassworks.engine.vitro.data.LightColor.hsvToArgb(i * 60f, 1f, 1f) }
                // `_rgbToPercent(rgb_color)`: the hue of the light's `rgb_color` (0 for a grey).
                val rgb = (s?.attributes?.get("rgb_color") as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }?.takeIf { it.size >= 3 }
                val hue = rgb?.let { (r, g, b) -> FloatArray(3).also { hsv -> android.graphics.Color.RGBToHSV(r, g, b, hsv) }[0] }
                slider.setValue((hue ?: 0f) / 360f, active = on && hue != null)
            }
            else -> {
                slider.trackGradient = null
                slider.setAccentColor(color)
                // Mushroom's `getBrightness` (a percent, at least 1) on its 1–100 slider: 5 % fills 4/99 of the track.
                val pct = brightness?.let { maxOf(Math.round(it * 100 / 255).toDouble(), 1.0) }
                slider.setValue(if (on && pct != null) BRIGHTNESS.toFraction(pct) else 0f, active = on)
            }
        }
        controls.visibility = if (available.isEmpty()) GONE else VISIBLE
        collapseWhen(!on)
        if (available.isEmpty()) controls.visibility = GONE
    }

    /** This light on, with [attributes] laid over its own. */
    private fun EntityState.on(vararg attributes: Pair<String, Any?>) = copy(state = "on", attributes = this.attributes + attributes)

    private companion object {
        val COLOR_MODES = setOf("hs", "rgb", "rgbw", "rgbww", "xy")
        val CONTROL_ICONS = mapOf("brightness_control" to "mdi:brightness-4", "color_temp_control" to "mdi:thermometer", "color_control" to "mdi:palette")
        /** The brightness control's `mushroom-slider`: `min=1`, the default `max` of 100. */
        val BRIGHTNESS = MushroomSliderRange(1.0, 100.0)
    }
}

/**
 * `mushroom-slider`'s range: `valueToPercentage` ((value - min) / (max - min), the share of the track filled) and
 * `percentageToValue` (back from where the track was let go).
 */
internal data class MushroomSliderRange(val min: Double, val max: Double) {
    fun toFraction(value: Double): Float = ((value - min) / (max - min)).toFloat()
    fun toValue(fraction: Float): Double = (max - min) * fraction + min
}

internal object MushroomLightCardSpec : CardSpec(
    type = "custom:mushroom-light-card",
    // Mushroom's light, fan and cover cards with their controls row; without one, the tile draws them. It always draws a
    // name and an icon, so a light card that hides either is Mushroom's shell too.
    build = {
        val look = MushroomAppearance.of(card.raw)
        val hides = look.iconType == "none" || look.primaryInfo == "none"
        if (hides || HaGridSize.mushroomHasControls(card.type, card.raw, stateForBuild(card))) MushroomLightCardView(ctx, card) else TileCardView(ctx, card)
    },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
