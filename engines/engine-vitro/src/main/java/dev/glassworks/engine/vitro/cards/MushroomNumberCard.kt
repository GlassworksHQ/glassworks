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
import dev.glassworks.i18n.Catalog
import org.json.JSONObject
import java.math.BigDecimal
import java.math.RoundingMode

private val T = Catalog("vitro")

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
                val (mBtn, mIcon) = stepper("mdi:minus", T("vitro.climate.decrease"), -1)
                val (pBtn, pIcon) = stepper("mdi:plus", T("vitro.climate.increase"), +1)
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
            val s = mushroomSlider(color) { frac -> commitSlider(frac) }
            s.showWhileSliding({ eid?.let { ctx.store[it] } }, { st, at ->
                val step = (st.attributes["step"] as? Number)?.toDouble() ?: 1.0
                st.copy(state = jsonNumber(sliderValue(st, at), stepPrecision(step)).toString())
            }) { setSecondary(it.formattedState()) }
            slider = s
            addCell(row, s, fill = true)
        }
        start()
    }

    private fun commitSlider(frac: Float) {
        val st = eid?.let { ctx.store[it] } ?: return
        val step = (st.attributes["step"] as? Number)?.toDouble() ?: 1.0
        val v = sliderValue(st, frac)
        if (!v.isFinite()) return
        val num = jsonNumber(v, stepPrecision(step))
        val svcDomain = if (st.entityId.substringBefore('.') == "input_number") "input_number" else "number"
        // number-value-control.ts: keep the released value on slider and card state until HA reports another, refuses
        // the call, or the entity goes unavailable (callShowing / callOptimistic also reverts if HA stays silent).
        callShowing({ cur ->
            if (cur.state.toDoubleOrNull()?.takeIf { it.isFinite() } == num.toDouble()) cur else cur.copy(state = num.toString())
        }, svcDomain, "set_value") { it.put("value", num) }
    }

    private fun bounds(s: EntityState?): Triple<Double, Double, Double> {
        val min = (s?.attributes?.get("min") as? Number)?.toDouble() ?: 0.0
        val max = (s?.attributes?.get("max") as? Number)?.toDouble() ?: 100.0
        val st = (s?.attributes?.get("step") as? Number)?.toDouble() ?: 1.0
        return Triple(min, if (max > min) max else min + st, st)
    }

    /** shared/slider.ts rounds the absolute value for both current-change and change. */
    private fun sliderValue(s: EntityState?, fraction: Float): Double {
        val (min, max, step) = bounds(s)
        return (Math.round((min + fraction * (max - min)) / step) * step).coerceIn(min, max)
    }

    /** `getNumberPrecision(step)` from HA/Mushroom (`ha/common/number/round.ts`). */
    private fun stepPrecision(step: Double): Int =
        if (!step.isFinite()) 0 else BigDecimal.valueOf(step).stripTrailingZeros().scale().coerceAtLeast(0)

    /** `round(value, precision)` (`ha/common/number/round.ts`): JS `Math.round` rounds halves toward +∞ (`-7.5 -> -7`). */
    private fun jsRound(value: Double, precision: Int): Double {
        val factor = Math.pow(10.0, precision.toDouble())
        val scaled = value * factor
        if (!scaled.isFinite()) return value
        val rounded = Math.floor(scaled + 0.5) / factor
        return if (rounded == 0.0) 0.0 else rounded
    }

    /** Serializes [v] at [precision] decimals without cutting at 6 decimals; whole numbers stay integral. */
    private fun jsonNumber(v: Double, precision: Int): Number {
        if (!v.isFinite()) return v
        val bd = BigDecimal.valueOf(v).setScale(precision, RoundingMode.HALF_UP).stripTrailingZeros()
        return if (bd.scale() <= 0 && bd.abs() <= MAX_LONG_BD) bd.longValueExact() else bd.toDouble()
    }

    /**
     * `input-number.ts` state:
     * - [shownValue] mirrors Lit's `this.value` (updated by taps, overwritten when HA delivers a new entity state,
     *   and cleared on refusal, any post-send HA delivery, or after [UNCONFIRMED_SETTLE_MS] if HA stays silent).
     * - [queuedValue] mirrors the value captured in `debounceDispatchValue(newValue)` until the debounce fires.
     */
    private var shownValue: Double? = null
    private var queuedValue: Double? = null
    private var queuedPrecision = 0
    private var pending = false
    private var lastDelivered: EntityState? = null
    private var lastEntityState: String? = null
    private var sendGen = 0
    private val sendPending = Runnable { flushPending() }
    private val revertUnconfirmed = Runnable {
        if (queuedValue == null && shownValue != null) {
            shownValue = null
            render(eid?.let { ctx.store[it] })
        }
    }

    private fun flushPending() {
        ctx.main.removeCallbacks(sendPending)
        val target = queuedValue ?: return
        val precision = queuedPrecision
        queuedValue = null
        pending = false
        val s = eid?.let { ctx.store[it] }
        if (s != null && s.state != "unavailable") {
            val gen = ++sendGen
            ctx.main.removeCallbacks(revertUnconfirmed)
            ctx.main.postDelayed(revertUnconfirmed, UNCONFIRMED_SETTLE_MS)
            setValue(target, precision) { ok ->
                if (sendGen != gen || queuedValue != null) return@setValue
                ctx.main.removeCallbacks(revertUnconfirmed)
                if (!ok) {
                    shownValue = null
                    render(eid?.let { ctx.store[it] })
                } else if (shownValue != null) {
                    ctx.main.postDelayed(revertUnconfirmed, UNCONFIRMED_SETTLE_MS)
                }
            }
        } else {
            shownValue = null
        }
        render(s)
    }

    private fun dropPending() {
        ctx.main.removeCallbacks(sendPending)
        ctx.main.removeCallbacks(revertUnconfirmed)
        shownValue = null
        queuedValue = null
        pending = false
        sendGen++
    }

    private fun step(dir: Int) {
        // `input-number.ts`: disabled while unavailable, and returns early when value == null (including unknown / NaN).
        val s = eid?.let { ctx.store[it] }?.takeIf { it.state != "unavailable" } ?: return
        val cur = shownValue ?: s.state.toDoubleOrNull()?.takeIf { it.isFinite() } ?: return
        val stepSize = (s.attributes["step"] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: 1.0
        val precision = stepPrecision(stepSize)
        val rawNext = jsRound(cur + dir * stepSize, precision)
        val min = (s.attributes["min"] as? Number)?.toDouble()?.takeIf { it.isFinite() }
        val max = (s.attributes["max"] as? Number)?.toDouble()?.takeIf { it.isFinite() }
        val next = rawNext.let { v -> min?.let { maxOf(v, it) } ?: v }.let { v -> max?.let { minOf(v, it) } ?: v }
        if (!next.isFinite()) return
        if (next != cur) {
            shownValue = next
            pending = true
        }
        queuedValue = next
        queuedPrecision = precision
        sendGen++
        ctx.main.removeCallbacks(revertUnconfirmed)
        ctx.main.removeCallbacks(sendPending)
        val wait = ctx.scope.pressWait(mushroomInputWait(ctx, config.raw))
        if (wait == 0L) flushPending() else {
            ctx.main.postDelayed(sendPending, wait)
            render(s)
        }
    }

    private fun setValue(v: Double, precision: Int, onAnswer: ((Boolean) -> Unit)? = null) {
        if (!v.isFinite()) return
        val id = eid ?: return
        if (ctx.store[id]?.state.let { it == null || it == "unavailable" }) return
        val domain = id.substringBefore('.')
        val svcDomain = if (domain == "input_number") "input_number" else "number"
        val data = JSONObject().put("entity_id", id).put("value", jsonNumber(v, precision))
        if (onAnswer == null) ctx.callService(svcDomain, "set_value", data, null)
        else ctx.callServiceThen(svcDomain, "set_value", data, null, onAnswer)
    }

    /**
     * `number-value-control.ts` + `ha/common/number/format_number.ts`:
     * - `display_precision` -> exact fixed digits;
     * - integer `step` and integer `state` -> `maximumFractionDigits = 0`;
     * - any other `step` -> `maximumFractionDigits = getNumberPrecision(step)` (no forced trailing zeros);
     * - no `step` -> `getDefaultFormatOptions(state)` (the state string's own decimals).
     */
    private fun formatButtonsValue(s: EntityState, shown: Double): String {
        val displayPrecision = HaDisplay.displayPrecision(s.entityId)
        val step = (s.attributes["step"] as? Number)?.toDouble()
        val opts = when {
            displayPrecision != null -> HaFormat.NumberOptions(displayPrecision, displayPrecision)
            step != null -> {
                val stateN = s.state.toDoubleOrNull()?.takeIf { it.isFinite() }
                val whole = step.isFinite() && step == Math.floor(step) && stateN != null && stateN == Math.floor(stateN)
                HaFormat.NumberOptions(maximumFractionDigits = if (whole) 0 else stepPrecision(step))
            }
            else -> s.state.takeIf { '.' in it }?.substringAfter('.')?.length?.let { HaFormat.NumberOptions(it, it) }
        }
        return HaFormat.formatNumber(shown, HaLocale.current, opts)
    }

    override fun onNotFound() {
        dropPending()
    }

    override fun onDetachedFromWindow() {
        // Mushroom's timer outlives its card: what was pressed is still sent, then any settle timer is cleared.
        flushPending()
        ctx.main.removeCallbacks(revertUnconfirmed)
        shownValue = null
        super.onDetachedFromWindow()
    }

    override fun render(s: EntityState?) {
        val delivered = s !== lastDelivered
        lastDelivered = s
        setShape(MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:tune", color, s != null && !s.isUnavailable)
        setSecondary(s?.formattedState() ?: "…")
        val (min, max, _) = bounds(s)
        val v = s?.state?.toDoubleOrNull()?.takeIf { it.isFinite() }
        if (s == null || s.state == "unavailable") {
            dropPending()
        } else if (queuedValue != null) {
            // Lit updates input-number's `.value` when entity.state changes; the queued debounce argument stays.
            if (delivered && s.state != lastEntityState) shownValue = v
        } else if (delivered && shownValue != null) {
            // Post-send HA delivery (new or unchanged state): follow HA's reported value.
            ctx.main.removeCallbacks(revertUnconfirmed)
            shownValue = null
        }
        lastEntityState = s?.state
        // `.disabled=${!isAvailable(entity)}`: only `unavailable`, not `unknown`.
        val available = s != null && s.state != "unavailable"
        slider?.isEnabled = available
        if (buttons) {
            val fg = if (available) ctx.theme.primaryTextColor else mushroomDisabled
            minus?.isEnabled = available
            plus?.isEnabled = available
            minusIcon?.tintColor = fg
            plusIcon?.tintColor = fg
            val shown = shownValue ?: v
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

    private companion object {
        const val UNCONFIRMED_SETTLE_MS = 5_000L
        val MAX_LONG_BD: BigDecimal = BigDecimal.valueOf(Long.MAX_VALUE)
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
