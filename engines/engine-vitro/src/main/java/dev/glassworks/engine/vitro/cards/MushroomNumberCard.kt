/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.util.TypedValue
import android.view.Gravity
import android.widget.FrameLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.model.text
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/**
 * Native `custom:mushroom-number-card` (Mushroom 5.3.0) for `number` and `input_number`: a slider
 * (`display_mode: slider`, the default) or a single `mushroom-input-number` pill with `−` value `+`
 * (`display_mode: buttons`), both honoring the entity's `min`, `max` and `step`.
 */
class MushroomNumberCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    private val buttons = config.raw.optString("display_mode", "").let { it == "buttons" }
    /** `--rgb-state-number`, unless `icon_color` sets one. */
    private val color = config.raw.text("icon_color")?.takeIf { it.isNotEmpty() }.let { if (it == null) mushroomNumberColor(ctx) else mushroomRgbColor(ctx, it) ?: ctx.theme.primaryColor }
    private val valueLabel = mushroomLabel(ctx, 14f, ctx.theme.primaryTextColor, 700).apply {
        gravity = Gravity.CENTER
        ellipsize = null
    }
    private var slider: HaHorizontalSliderView? = null
    private var minus: FrameLayout? = null
    private var plus: FrameLayout? = null
    private var minusIcon: MdiIconView? = null
    private var plusIcon: MdiIconView? = null

    init {
        val row = controlRow()
        if (buttons) {
            val box = MushroomInputNumberLayout(ctx.context, ctx.px(20f)).apply {
                val pad = ctx.px(6f)
                setPadding(pad, pad, pad, pad)
                background = CornerShape(ctx.dp) { sizes.controlCorners }.apply {
                    setColor(CardSurface.withAlpha(ctx.theme.primaryTextColor, 0.05f))
                }
                clipToOutline = true
                fun stepper(icon: String, description: String, dir: Int): Pair<FrameLayout, MdiIconView> {
                    val iv = MdiIconView(ctx.context).apply { setIcon(icon, ctx.theme.primaryTextColor) }
                    val btn = FrameLayout(ctx.context).apply {
                        isClickable = true
                        contentDescription = description
                        val outer = ctx.px(4f)
                        if (dir < 0) setPadding(outer, 0, 0, 0) else setPadding(0, 0, outer, 0)
                        addView(iv, FrameLayout.LayoutParams(controlIconPx, controlIconPx, Gravity.CENTER))
                        setGuardedClickListener { if (isEnabled) step(dir) }
                        applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark) { sizes.controlCorners }
                    }
                    return btn to iv
                }
                val (mBtn, mIcon) = stepper("mdi:minus", "Decrease", -1)
                val (pBtn, pIcon) = stepper("mdi:plus", "Increase", +1)
                minus = mBtn
                minusIcon = mIcon
                plus = pBtn
                plusIcon = pIcon
                addView(mBtn)
                addView(valueLabel)
                addView(pBtn)
            }
            addCell(row, box, fill = true)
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

    /** `getNumberPrecision(step)` from HA/Mushroom (`input-number.ts`). */
    private fun stepPrecision(step: Double): Int {
        val plain = BigDecimal.valueOf(step).stripTrailingZeros().toPlainString()
        val dot = plain.indexOf('.')
        return if (dot < 0) 0 else plain.length - dot - 1
    }

    /** `round(value, precision)` as in `input-number.ts`. */
    private fun roundToPrecision(v: Double, precision: Int): Double =
        BigDecimal.valueOf(v).setScale(precision, RoundingMode.HALF_UP).toDouble()

    /** `input-number.ts` pending value while debounced presses wait to be sent. */
    private var pressedValue: Double? = null
    private var pending = false
    private var queuedSend = false
    private var pendingBaseState: String? = null
    private val sendPending = Runnable { flushPending() }

    private fun flushPending() {
        ctx.main.removeCallbacks(sendPending)
        if (!queuedSend) return
        val target = pressedValue ?: return
        queuedSend = false
        pending = false
        val s = eid?.let { ctx.store[it] }
        if (s != null && s.state != "unavailable") {
            setValue(target)
        } else {
            pressedValue = null
            pendingBaseState = null
        }
        render(s)
    }

    private fun dropPending() {
        ctx.main.removeCallbacks(sendPending)
        pressedValue = null
        pending = false
        queuedSend = false
        pendingBaseState = null
    }

    private fun step(dir: Int) {
        // `input-number.ts`: disabled while unavailable, and returns early when value == null (including unknown).
        val s = eid?.let { ctx.store[it] }?.takeIf { it.state != "unavailable" } ?: return
        val cur = pressedValue ?: s.state.toDoubleOrNull() ?: return
        val stepSize = (s.attributes["step"] as? Number)?.toDouble()?.takeIf { it > 0.0 } ?: 1.0
        val precision = stepPrecision(stepSize)
        val rawNext = roundToPrecision(cur + dir * stepSize, precision)
        val min = (s.attributes["min"] as? Number)?.toDouble()
        val max = (s.attributes["max"] as? Number)?.toDouble()
        val next = rawNext.let { v -> min?.let { maxOf(v, it) } ?: v }.let { v -> max?.let { minOf(v, it) } ?: v }
        if (next != cur) {
            pressedValue = next
            pending = true
            pendingBaseState = s.state
        } else if (pressedValue == null) {
            pressedValue = next
            pendingBaseState = s.state
        }
        queuedSend = true
        ctx.main.removeCallbacks(sendPending)
        val wait = ctx.scope.pressWait(mushroomInputWait(ctx, config.raw))
        if (wait == 0L) flushPending() else {
            ctx.main.postDelayed(sendPending, wait)
            render(s)
        }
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

    /** `number-value-control.ts` + `input-number.ts`: `formatNumber` without unit, `"-"` when null. */
    private fun formatButtonsValue(s: EntityState, shown: Double): String {
        val opts = HaFormat.numberOptions(s.state, s.attributes["step"], HaDisplay.displayPrecision(s.entityId))
            ?: s.state.takeIf { '.' in it }?.substringAfter('.')?.length?.let { HaFormat.NumberOptions(it, it) }
        return HaFormat.formatNumber(shown, HaLocale.current, opts)
    }

    override fun onNotFound() {
        dropPending()
    }

    override fun onDetachedFromWindow() {
        // Mushroom's timer outlives its card: what was pressed is still sent.
        flushPending()
        super.onDetachedFromWindow()
    }

    override fun render(s: EntityState?) {
        setShape(MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:tune", color, s != null && !s.isUnavailable)
        setSecondary(s?.formattedState() ?: "…")
        val (min, max, _) = bounds(s)
        val v = s?.state?.toDoubleOrNull()
        if (s == null || s.state == "unavailable") {
            dropPending()
        } else if (pressedValue != null && !pending && (s.state != pendingBaseState || v == pressedValue)) {
            pressedValue = null
            pendingBaseState = null
        }
        // `.disabled=${!isAvailable(entity)}`: only `unavailable`, not `unknown`.
        val available = s != null && s.state != "unavailable"
        slider?.isEnabled = available
        if (buttons) {
            val fg = if (available) ctx.theme.primaryTextColor else mushroomDisabled
            minus?.isEnabled = available
            plus?.isEnabled = available
            minusIcon?.tintColor = fg
            plusIcon?.tintColor = fg
            val shown = pressedValue ?: v
            valueLabel.text = when {
                s == null -> "…"
                shown == null -> "-"
                else -> formatButtonsValue(s, shown)
            }
            valueLabel.setTextColor(fg)
            valueLabel.alpha = if (pending) 0.5f else 1f
        }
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
