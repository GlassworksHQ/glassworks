/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Native `custom:mushroom-number-card` for `number` and `input_number`: a slider (`display_mode: slider`, the
 * default) or `−` value `+` buttons (`display_mode: buttons`), both within the entity's `min`/`max`/`step`.
 */
class MushroomNumberCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val buttons = config.raw.optString("display_mode", "").let { it == "buttons" }
    /** `--rgb-state-number`, unless `icon_color` sets one. */
    private val color = config.raw.text("icon_color")?.takeIf { it.isNotEmpty() }.let { if (it == null) mushroomNumberColor(ctx) else mushroomRgbColor(ctx, it) ?: ctx.theme.primaryColor }
    private val valueLabel = mushroomLabel(ctx, 14f, ctx.theme.primaryTextColor, 700).apply { gravity = Gravity.CENTER }
    private var slider: HaHorizontalSliderView? = null
    private var minus: FrameLayout? = null
    private var plus: FrameLayout? = null

    init {
        val row = controlRow()
        if (buttons) {
            minus = mushroomButton("mdi:minus", "Decrease") { step(-1) }.also { addCell(row, it) }
            addCell(row, valueLabel, 1.4f)
            plus = mushroomButton("mdi:plus", "Increase") { step(+1) }.also { addCell(row, it) }
        } else {
            val s = HaHorizontalSliderView(ctx, color) { frac ->
                setValue(sliderValue(eid?.let { ctx.store[it] }, frac))
            }
            s.mushroom = true
            s.slideAfter = { mushroomSlideAfter(ctx, config.raw) }
            s.inactiveColor = mushroomDisabled
            s.showWhileSliding({ eid?.let { ctx.store[it] } }, { st, at ->
                st.copy(state = clean(sliderValue(st, at)).toString())
            }) { setSecondary(it.formattedState()) }
            slider = s
            addCell(row, s, fill = true)
        }
        start()
    }

    private fun bounds(s: EntityState?): Triple<Double, Double, Double> {
        val min = (s?.attributes?.get("min") as? Number)?.toDouble() ?: 0.0
        val max = (s?.attributes?.get("max") as? Number)?.toDouble() ?: 100.0
        val st = (s?.attributes?.get("step") as? Number)?.toDouble()?.takeIf { it > 0 } ?: 1.0
        return Triple(min, if (max > min) max else min + st, st)
    }

    /** shared/slider.ts rounds the absolute value for both current-change and change. */
    private fun sliderValue(s: EntityState?, fraction: Float): Double {
        val (min, max, step) = bounds(s)
        return (Math.round((min + fraction * (max - min)) / step) * step).coerceIn(min, max)
    }

    private fun snap(v: Double, min: Double, max: Double, step: Double): Double =
        (min + Math.round((v - min) / step) * step).coerceIn(min, max)

    /** The value the last press sent, until HA reports a state: quick presses add up instead of repeating. */
    private var pendingValue: Double? = null
    private var pendingSince = 0L

    private companion object {
        /** How long a pressed value waits for HA to report it before the buttons count from HA's state again. */
        const val PENDING_MS = 5_000L
    }

    private fun step(dir: Int) {
        // Mushroom's controls are disabled while the entity isn't available: nothing is sent.
        // Mushroom's isAvailable is `state !== "unavailable"`: an `unknown` number (after an HA restart) stays settable.
        val s = eid?.let { ctx.store[it] }?.takeIf { it.state != "unavailable" } ?: return
        val (min, max, stepSize) = bounds(s)
        // The pending target holds until HA reports it (an earlier press's ack doesn't end it), or for 5 s at most,
        // so a refused write doesn't keep the buttons ahead of the device. The 5 s count from the first unconfirmed press.
        val now = android.os.SystemClock.uptimeMillis()
        if (pendingValue == s.state.toDoubleOrNull() || now - pendingSince > PENDING_MS) pendingValue = null
        val cur = pendingValue ?: s.state.toDoubleOrNull() ?: min
        val next = snap(cur + dir * stepSize, min, max, stepSize)
        if (pendingValue == null) pendingSince = now
        pendingValue = next
        setValue(next)
    }

    private fun setValue(v: Double) {
        val id = eid ?: return
        if (ctx.store[id]?.state.let { it == null || it == "unavailable" }) return
        val domain = id.substringBefore('.')
        val svcDomain = if (domain == "input_number") "input_number" else "number"
        call(svcDomain, "set_value") { it.put("value", clean(v)) }
    }

    /** [v] without the float's noise, whole when it is. */
    private fun clean(v: Double): Number = if (abs(v - Math.rint(v)) < 1e-9) v.toLong() else Math.round(v * 1e6) / 1e6

    override fun render(s: EntityState?) {
        setShape(MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:tune", color, s != null && !s.isUnavailable)
        setSecondary(s?.formattedState() ?: "…")
        val (min, max, stepSize) = bounds(s)
        val v = s?.state?.toDoubleOrNull()
        // HA reported the value the last press asked for: nothing is pending any more (an earlier press's value
        // isn't it, so an ack of that one keeps the target).
        if (v != null && pendingValue == v) pendingValue = null
        // `.disabled=${!isAvailable(entity)}` on the slider and the buttons: no value, no touch, no write.
        // `.disabled=${!isAvailable(entity)}`: only `unavailable`, not `unknown`.
        val available = s != null && s.state != "unavailable"
        slider?.isEnabled = available
        minus?.let { setMushroomButtonEnabled(it, available) }
        plus?.let { setMushroomButtonEnabled(it, available) }
        val text = when {
            // An unavailable or unknown number has no value to show (Mushroom formats NaN as nothing).
            s == null -> "…"
            v == null -> ""
            // Whole numbers only when the step, the range's start and the value all are: `min: 0.5, step: 1` shows 1.5.
            stepSize % 1.0 == 0.0 && min % 1.0 == 0.0 && v % 1.0 == 0.0 -> v.roundToInt().toString()
            else -> v.toString()
        }
        valueLabel.text = if (text.isEmpty()) "" else s?.unit?.let { "$text $it" } ?: text
        // mushroom-slider's `--value` is `(value - min) / (max - min)` with the entity's own `min` and `max`: without
        // them (an unavailable number HA restored with its name alone) it's NaN, the active track's transform is
        // dropped, and the track fills the whole bar, in the inactive color while the number has no value.
        val range = s?.attributes?.get("min") is Number && s.attributes["max"] is Number
        when {
            s == null -> Unit
            !range -> slider?.setValue(1f, active = v != null)
            v != null -> slider?.setValue(((v - min) / (max - min)).toFloat().coerceIn(0f, 1f), active = true)
            else -> slider?.setValue(0f, active = false)
        }
        // mushroom-number-value-control is always drawn (hasControls is true), disabled while unavailable.
        controls.visibility = if (s == null) GONE else VISIBLE
    }
    // mushroom-input-number `.value` sets no `font-size` of its own (Mushroom 5.3.0), so it inherits `ha-card`'s (14 px bold).
    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        if (!buttons) return
        val sp = ctx.scaledSp(mod.fontSizeSp ?: 14f)
        valueLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp)
        valueLabel.cssTypeface = dev.glassworks.engine.vitro.ui.VitroFonts.typeface(ctx.context, 700, sp)
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:mushroom-light-card, -fan-card, -cover-card with their controls
// ---------------------------------------------------------------------------------------------------------------

internal object MushroomNumberCardSpec : CardSpec(
    type = "custom:mushroom-number-card",
    build = { MushroomNumberCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
