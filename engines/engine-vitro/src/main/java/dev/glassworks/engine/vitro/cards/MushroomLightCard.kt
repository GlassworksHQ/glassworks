/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.HaGridSize
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONArray
import kotlin.math.roundToInt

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
    private val row = controlRow().apply {
        // card-styles.ts `.actions`: `justify-content: flex-start`.
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
    }
    private var activeControl: String? = null
    private val slider = mushroomSlider(mushroomLightColor(ctx)) { frac -> commit(frac) }
    private val switchButtons = LinkedHashMap<String, View>()
    private val lastState: EntityState? get() = eid?.let { ctx.store[it] }

    init {
        if (row is GapRow) row.gapBefore[slider] = ctx.px(controlGap)
        row.addView(slider, LinearLayout.LayoutParams(0, ctx.px(controlHeight), 1f))
        slider.showWhileSliding({ lastState }, { s, at ->
            // Only the brightness control says where it is.
            if (activeControl == "brightness_control") s.with("brightness", BRIGHTNESS.toValue(at).roundToInt() * 255 / 100.0) else s
        }) { setSecondary(mushroomStateLine(config.type, it)) }
        start()
    }

    /** Mushroom's `_controls`: the wanted controls the light supports (ha/data/light.ts). */
    private fun controlsFor(s: EntityState?): List<String> {
        val modes = (s?.attributes?.get("supported_color_modes") as? List<*>)?.map { it.toString() }.orEmpty()
        return wanted.filter { c ->
            when (c) {
                "brightness_control" -> modes.any { it in BRIGHTNESS_MODES }
                "color_temp_control" -> "color_temp" in modes
                else -> modes.any { it in COLOR_MODES }
            }
        }
    }

    private fun commitColorTemp(k: Int) {
        // light-color-temp-control.ts: the slider keeps the dropped temperature (callShowing), with the matching
        // `rgb_color` so the light's tint follows.
        callShowing({ it.on("color_temp_kelvin" to k, "color_mode" to "color_temp", "rgb_color" to rgbList(LightColor.kelvinToArgb(k))) },
            "light", "turn_on") { it.put("color_temp_kelvin", k) }
    }

    private fun commitColorPercent(percent: Int) {
        // light-color-control.ts `onChange`: the slider's percent (step 1) as a fully saturated hue, sent as
        // `rgb_color` (`_percentToRGB`), and kept in its own `_percent` (callShowing, which shows the matching
        // `hs_color` too).
        val p = percent.coerceIn(0, 100)
        val hue = p * 3.6f
        val rgb = hsvPercentToRgb(p / 100.0)
        callShowing({ it.on("rgb_color" to rgb, "hs_color" to listOf(hue.toDouble(), 100.0), "color_mode" to "rgb") }, "light", "turn_on") {
            it.put("rgb_color", JSONArray(rgb))
        }
    }

    private fun commit(frac: Float) {
        when (activeControl) {
            "color_temp_control" -> {
                val s = eid?.let { ctx.store[it] }
                val min = (s?.attributes?.get("min_color_temp_kelvin") as? Number)?.toDouble() ?: HaColorTempBarView.DEFAULT_MIN_K.toDouble()
                val max = (s?.attributes?.get("max_color_temp_kelvin") as? Number)?.toDouble() ?: HaColorTempBarView.DEFAULT_MAX_K.toDouble()
                commitColorTemp(Math.round(min + frac * (max - min)).toInt())
            }
            "color_control" -> commitColorPercent(Math.round(frac * 100f))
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
        // The other controls as buttons beside the active one, spaced via GapRow so hidden buttons leave no gap.
        if (switchButtons.keys != available.toSet()) {
            switchButtons.values.forEach { row.removeView(it) }
            switchButtons.clear()
            val gapPx = ctx.px(controlGap)
            if (available.size > 1) available.forEach { c ->
                val b = mushroomButton(CONTROL_ICONS.getValue(c), controlLabel(c)) { activeControl = c; eid?.let { render(ctx.store[it]) } }
                switchButtons[c] = b
                if (row is GapRow) row.gapBefore[b] = gapPx
                row.addView(b, LinearLayout.LayoutParams(ctx.px(controlButtonWidth), ctx.px(controlHeight)))
            }
        }
        switchButtons.forEach { (c, b) ->
            b.visibility = if (c == activeControl) GONE else VISIBLE
            b.contentDescription = controlLabel(c)
        }
        slider.contentDescription = controlLabel(activeControl)
        when (activeControl) {
            "color_temp_control" -> {
                val min = (s?.attributes?.get("min_color_temp_kelvin") as? Number)?.toInt() ?: HaColorTempBarView.DEFAULT_MIN_K
                val max = (s?.attributes?.get("max_color_temp_kelvin") as? Number)?.toInt() ?: HaColorTempBarView.DEFAULT_MAX_K
                slider.trackGradient = HaColorTempBarView.gradientStops(min, max)
                slider.trackGradientPositions = null
                val k = (s?.attributes?.get("color_temp_kelvin") as? Number)?.toDouble()
                // Without color_temp_kelvin, Mushroom passes undefined -> (0 - min) / (max - min) < 0, clipped off-left.
                slider.showIndicator = k != null
                slider.scale = SliderScale(min.toDouble(), max.toDouble(), 1.0, "K", k, whole = true) { commitColorTemp(it.roundToInt()) }
                slider.setValue(if (k == null || max <= min) 0f else ((k - min) / (max - min)).toFloat(), active = on)
            }
            "color_control" -> {
                slider.trackGradient = COLOR_GRADIENT
                slider.trackGradientPositions = COLOR_GRADIENT_POSITIONS
                slider.showIndicator = true
                // `_rgbToPercent(rgb_color)`: the hue of the light's `rgb_color` (0 for a grey or absent rgb_color).
                val rgb = (s?.attributes?.get("rgb_color") as? List<*>)?.mapNotNull { (it as? Number)?.toInt() }?.takeIf { it.size >= 3 }
                val hue = rgb?.let { (r, g, b) -> FloatArray(3).also { hsv -> Color.RGBToHSV(r, g, b, hsv) }[0] }
                val frac = (hue ?: 0f) / 360f
                slider.scale = SliderScale(0.0, 100.0, 1.0, "%", if (on) frac * 100.0 else 0.0, whole = true) { commitColorPercent(it.roundToInt()) }
                slider.setValue(frac, active = on)
            }
            else -> {
                slider.trackGradient = null
                slider.trackGradientPositions = null
                slider.scale = null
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
        val BRIGHTNESS_MODES = COLOR_MODES + setOf("color_temp", "brightness", "white")
        val CONTROL_ICONS = mapOf("brightness_control" to "mdi:brightness-4", "color_temp_control" to "mdi:thermometer", "color_control" to "mdi:palette")
        fun controlLabel(control: String?): String = when (control) {
            "brightness_control" -> HaText.ui("ui.card.light.brightness")
            "color_temp_control" -> HaText.ui("ui.dialogs.more_info_control.light.color_temp")
            "color_control" -> HaText.ui("ui.dialogs.more_info_control.light.color")
            else -> ""
        }
        /** Mushroom 5.3.0 `light-color-control.ts` GRADIENT stops. */
        val COLOR_GRADIENT = intArrayOf(
            Color.rgb(255, 0, 0),
            Color.rgb(255, 255, 0),
            Color.rgb(0, 255, 0),
            Color.rgb(0, 255, 255),
            Color.rgb(0, 0, 255),
            Color.rgb(255, 0, 255),
            Color.rgb(255, 0, 0),
        )
        val COLOR_GRADIENT_POSITIONS = floatArrayOf(0f, 0.17f, 0.33f, 0.5f, 0.66f, 0.83f, 1f)
        /** The brightness control's `mushroom-slider`: `min=1`, the default `max` of 100. */
        val BRIGHTNESS = MushroomSliderRange(1.0, 100.0)

        /** Matches Mushroom 5.3.0 `_percentToRGB` (culori `hsv(360*p, 1, 1) -> rgb`, `Math.round(c * 255)`). */
        fun hsvPercentToRgb(percent: Double): List<Int> {
            val h = ((percent * 360.0) % 360.0 + 360.0) % 360.0
            val c = h / 60.0
            val sector = kotlin.math.floor(c).toInt()
            val f = c - sector
            val (r, g, b) = when (sector) {
                0 -> Triple(1.0, f, 0.0)
                1 -> Triple(1.0 - f, 1.0, 0.0)
                2 -> Triple(0.0, 1.0, f)
                3 -> Triple(0.0, 1.0 - f, 1.0)
                4 -> Triple(f, 0.0, 1.0)
                else -> Triple(1.0, 0.0, 1.0 - f)
            }
            fun ch(v: Double) = Math.floor(v * 255.0 + 0.5).toInt().coerceIn(0, 255)
            return listOf(ch(r), ch(g), ch(b))
        }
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
