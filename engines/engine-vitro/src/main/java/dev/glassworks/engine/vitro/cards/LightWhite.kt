/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import kotlin.math.floor
import kotlin.math.roundToInt

/**
 * The channels an RGBW or RGBWW light is sent (`light-color-rgb-picker`, frontend 20261125.5, #3654): red, green and
 * blue, then white, or cold and warm white, 0–255 each. Every change sends them all, so each starts from the ones the
 * light has.
 */
internal object LightChannels {
    /** JavaScript's `Math.round` of a number that isn't negative. */
    private fun round(v: Double): Int = floor(v + 0.5).toInt()

    fun toPercent(channel: Int): Int = round(channel * 100.0 / 255)

    /**
     * `_adjustColorBrightness`: [rgb] at [value] of 255, or with [invert] brought back from it to full. Black, which has
     * no color to scale, counts as white.
     */
    fun adjust(rgb: List<Int>, value: Double, invert: Boolean = false): List<Int> {
        val from = if (rgb.all { it == 0 }) listOf(255, 255, 255) else rgb
        if (value == 255.0) return from
        val ratio = if (invert) 255 / value else value / 255
        return from.map { minOf(255, round(it * ratio)) }
    }

    /**
     * `_colorBrightnessSliderChanged`: the color in [current] at [percent], brought to full first from the [shown]
     * percent. White for a light without a color yet.
     */
    fun atBrightness(current: List<Int>?, shown: Int?, percent: Int): List<Int> {
        val rgb = current?.take(3) ?: listOf(255, 255, 255)
        val full = if (shown != null && shown != 0) adjust(rgb, shown * 255 / 100.0, invert = true) else rgb
        return adjust(full, percent * 255 / 100.0)
    }

    /** `_wvSliderChanged`: [current] with its white channel [index] (0, or 1 for the warm one of two) at [percent]. */
    fun withWhite(current: List<Int>?, whites: Int, index: Int, percent: Int): List<Int> {
        val all = (0 until 3 + whites).map { current?.getOrNull(it) ?: 0 }.toMutableList()
        all[3 + index] = minOf(255, round(percent * 255 / 100.0))
        return all
    }
}

/**
 * What tints `ha-hs-color-picker`'s wheel and marker (`adjustRgb`): the color's own brightness (0–255), and the white
 * channels mixed in, null while the light isn't in the mode that has them.
 */
internal data class LightTint(
    val brightness: Double = 255.0,
    val white: Double? = null,
    val cold: Double? = null,
    val warm: Double? = null,
    val minKelvin: Double = DEFAULT_MIN_KELVIN,
    val maxKelvin: Double = DEFAULT_MAX_KELVIN,
) {
    /** The color at [hue] (degrees) and [sat] (0–1), tinted. The marker reads the whites at the default kelvins, as HA's does. */
    fun at(hue: Double, sat: Double, marker: Boolean = false): Int = of(hsvToRgb(hue, sat, brightness), marker)

    /** [rgb] with the white channels mixed in (`rgbw2rgb`, `rgbww2rgb`). */
    fun of(rgb: List<Double>, marker: Boolean = false): Int {
        val mixed = when {
            white != null -> matchMax(rgb + white, rgb.map { it + white })
            cold != null && warm != null -> {
                val level = maxOf(cold, warm) / 255
                val tone = if (marker) tone(cold, warm, DEFAULT_MIN_KELVIN, DEFAULT_MAX_KELVIN) else tone(cold, warm, minKelvin, maxKelvin)
                matchMax(rgb + cold + warm, rgb.mapIndexed { i, c -> c + tone[i] * level })
            }
            else -> rgb
        }
        val (r, g, b) = mixed.map { floor(it.coerceIn(0.0, 255.0) + 0.5).toInt() }
        return LightColor.pack(r, g, b)
    }

    /** `rgbww2rgb`'s white: the color of the temperature between the light's two, by how much of each is on. */
    private fun tone(cold: Double, warm: Double, minK: Double, maxK: Double): List<Int> {
        val most = mired(minK)
        val least = mired(maxK)
        // Neither on: no temperature, and no level to mix it at.
        if (cold + warm == 0.0) return listOf(0, 0, 0)
        val (r, g, b) = HaColorTempBarView.temperatureToRgb(mired(least + warm / (cold + warm) * (most - least)))
        return listOf(r, g, b)
    }

    /** `kelvin2mired` and `mired2kelvin`, which are the same sum. */
    private fun mired(v: Double): Double = if (v == 0.0) 1_000_000.0 else floor(1_000_000 / v)

    /** `matchMaxScale`: [mixed] scaled so its brightest is as bright as the brightest channel that went in. */
    private fun matchMax(channels: List<Double>, mixed: List<Double>): List<Double> {
        val top = mixed.max()
        val factor = if (top == 0.0) 0.0 else channels.max() / top
        return mixed.map { floor(it * factor + 0.5) }
    }

    companion object {
        const val DEFAULT_MIN_KELVIN = 2700.0
        const val DEFAULT_MAX_KELVIN = 6500.0

        /** Home Assistant's hsv2rgb before white channels or display rounding. */
        fun hsvToRgb(hue: Double, sat: Double, value: Double): List<Double> = listOf(5, 3, 1).map { n ->
            val k = (n + hue / 60) % 6
            value - value * sat * maxOf(minOf(k, 4 - k, 1.0), 0.0)
        }
    }
}

/**
 * The `ha-labeled-slider`s under the wheel: color brightness, then white (RGBW) or cold and warm white (RGBWW), each its
 * caption over an icon and a 0–100 `ha-slider`. Each reports its percent when let go ([onPick]). The captions end in
 * " *", since `ha-labeled-slider` counts as required unless told otherwise.
 */
internal class LightWhiteSliders(private val ctx: VitroCardContext, private val whites: Int, private val onPick: (Int, Int) -> Unit) : LinearLayout(ctx.context) {
    private val captions = listOf("ui.card.light.color_brightness") +
        if (whites == 2) listOf("ui.card.light.cold_white_value", "ui.card.light.warm_white_value") else listOf("ui.card.light.white_value")
    private val icons = listOf("mdi:brightness-7") + if (whites == 2) listOf("mdi:file-word-box-outline", "mdi:file-word-box") else listOf("mdi:file-word-box")
    private val sliders = captions.indices.map { i -> HaRowSlider(ctx) { onPick(i, it.toInt()) } }

    init {
        orientation = VERTICAL
        val rtl = pageRtl(this)
        // `ha-slider` is one of the controls that keep a bottom sheet still (`SWIPE_LOCKED_COMPONENTS`).
        sliders.forEach(SliderAccess::lockSheet)
        // Every edge snapped from the exact sum: `.title`'s 5 and 8 px are 7.5 and 12 device px at 1.5x (#4007).
        var y = 0f
        var bottom = 0
        fun place(gapCss: Float, height: Float): LayoutParams {
            y += gapCss * ctx.dp
            val top = y.roundToInt()
            y += height
            return LayoutParams(MATCH_PARENT, y.roundToInt() - top).also { it.topMargin = top - bottom; bottom = top + it.height }
        }
        captions.forEachIndexed { i, key ->
            var line = 0f
            val title = cssBlockText(ctx, ctx.pageSize(PageSize.M), ctx.theme.primaryTextColor).apply {
                gravity = if (rtl) Gravity.RIGHT else Gravity.LEFT
                text = HaText.ui(key) + " *"
                // `.title` sets no line height: GeckoView's `normal` one.
                val fm = paint.fontMetrics
                line = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, textSize)[0]
                lineBox(ctx, this, ctx.pageSize(PageSize.M), line / (ctx.pageSize(PageSize.M) * ctx.dp * ctx.theme.fontScale), gecko = true)
            }
            // A caption too long for its line wraps, and moves the rest down.
            addView(title, place(5f, line).also { it.height = WRAP_CONTENT })
            val row = LinearLayout(ctx.context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutDirection = LAYOUT_DIRECTION_LTR
            }
            val icon = MdiIconView(ctx.context).apply { setIcon(icons[i], ctx.theme.secondaryTextColor) } to LayoutParams(ctx.px(24f), ctx.px(24f))
            // `.slider-wrapper`: 8 px each side of the track, which the slider's own view reaches past it for the thumb.
            val slider = sliders[i] to LayoutParams(0, ctx.px(32f), 1f)
            for ((v, lp) in if (rtl) listOf(slider, icon) else listOf(icon, slider)) row.addView(v, lp)
            addView(row, place(8f, 32f * ctx.dp))
        }
    }

    /** Shows [percents], color brightness first. One the light doesn't have (null) is at 0, where `ha-slider` starts. */
    fun bind(percents: List<Int?>, enabled: Boolean) {
        sliders.forEachIndexed { i, slider ->
            val state = EntityState("", if (enabled) (percents[i] ?: 0).toString() else "unavailable", RANGE)
            slider.bind(state, HaText.ui(captions[i]))
        }
    }

    private companion object {
        val RANGE = mapOf<String, Any?>("min" to 0, "max" to 100, "step" to 1)
    }
}
