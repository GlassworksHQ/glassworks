/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.MUSHROOM_TEMPLATE
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroCardContext
import org.json.JSONObject

// Numeric, temperature and fan-speed tile features ported from HA frontend 20261125.1:
// `target-temperature` (buttons & slider), `numeric-input` (slider default & buttons),
// and `fan-speed` (with `style: buttons | slider`).

private val TileCardView.ctx: VitroCardContext get() = cardContext
private val TileCardView.tintsFeatures: Boolean get() = isTile || config.type == MUSHROOM_TEMPLATE

private const val FAN_SET_SPEED = 1

private fun num(s: EntityState?, key: String): Double? = (s?.attributes?.get(key) as? Number)?.toDouble()

/**
 * `hui-target-temperature-card-feature.ts`: supports `style: buttons` (default) and `style: slider`, for a `climate`
 * with `TARGET_TEMPERATURE` or `TARGET_TEMPERATURE_RANGE` or a `water_heater` with `TARGET_TEMPERATURE`.
 * Changes debounce 1000 ms (`TARGET_TEMPERATURE_DEBOUNCE_MS`) before calling `set_temperature`.
 */
internal fun FeatureHost.buildTargetTemperatureFeature(cfg: JSONObject?, entityId: String): View {
    val isSlider = cfg?.optString("style") == "slider" && HaRelease.has(HaChange.TARGET_TEMPERATURE_SLIDER, ctx.haConfig())
    // Asked at each bind or edit: a tile can be built before Home Assistant says its config.
    fun unit() = ThermostatCardView.temperatureUnit(ctx)
    var targets = ClimateTargets(null, null, null)
    var waiting = false
    var detached = false
    /** The ends the user chose, not one that only got pushed along, and the targets their edit began from. */
    val edited = mutableSetOf<ClimateHandle>()
    var start = targets
    fun pushRange() = HaRelease.has(HaChange.CLIMATE_RANGE_PUSH, ctx.haConfig())
    var show: () -> Unit = {}

    fun data() = JSONObject().put("entity_id", entityId)
    fun supportsTarget(st: EntityState) = (st.domain == "climate" || st.domain == "water_heater") && supports(st, CLIMATE_TARGET_TEMPERATURE)
    fun supportsRange(st: EntityState) = st.domain == "climate" && supports(st, CLIMATE_TARGET_TEMPERATURE_RANGE)
    fun sync(st: EntityState?) {
        edited.clear()
        targets = ClimateTargets(num(st, "temperature"), num(st, "target_temp_low"), num(st, "target_temp_high"))
    }

    val send = Runnable {
        waiting = false
        if (detached) return@Runnable
        val st = ctx.store[entityId]
        if (st == null || st.state == "unavailable") {
            sync(st)
            show()
            return@Runnable
        }
        val t = targets
        val asSingle = supportsTarget(st) && num(st, "temperature") != null
        if (edited.isNotEmpty()) {
            // Keep both ends only if the user edited both during this delay (#5267).
            val range = if (supportsRange(st) && t.low != null && t.high != null) {
                val handle = edited.singleOrNull()
                val low = handle == ClimateHandle.LOW
                val chosen = if (low) t.low else t.high
                val peer = num(st, if (low) "target_temp_high" else "target_temp_low")
                val before = if (low) start.high else start.low
                val pushed = before != if (low) t.high else t.low
                when {
                    // The end the chosen one pushed along goes with it, unless another panel has moved it since.
                    handle == null || pushed && peer == before -> ClimateTargets.rangeToSend(null, t.low, t.high, st)
                    // Another panel moved the other end past the chosen one meanwhile: from 2027.1 it's pushed, as on the dial.
                    peer != null && pushRange() && handle.crosses(chosen, peer) -> ClimateTargets.rangeToSend(null, chosen, chosen, st)
                    else -> ClimateTargets.rangeToSend(handle, t.low, t.high, st)
                }
            } else null
            edited.clear()
            if (range == null) {
                sync(st)
                show()
                return@Runnable
            }
            val (lo, hi) = range
            ctx.callOptimistic(ClimateTargets.withRange(st, lo, hi), st.domain, "set_temperature", ClimateTargets.rangeData(entityId, lo, hi))
        } else {
            val v = t.value
            if (!asSingle || v == null) {
                sync(st)
                show()
                return@Runnable
            }
            ctx.callOptimistic(ClimateTargets.withValue(st, v), st.domain, "set_temperature", data().put("temperature", v))
        }
    }
    renewingSubscription {
        detached = false
        {
            detached = true
            ctx.main.removeCallbacks(send)
            if (waiting) {
                waiting = false
                sync(ctx.store[entityId])
                show()
            }
        }
    }

    fun schedule(handle: ClimateHandle?, next: Double) {
        val t = targets
        if (!waiting) start = t
        if (handle == null) {
            targets = t.copy(value = next)
            edited.clear()
        } else {
            val other = (if (handle == ClimateHandle.LOW) t.high else t.low) ?: return
            val (lo, hi) = handle.move(next, other, pushRange())
            targets = t.copy(low = lo, high = hi)
            edited += handle
        }
        waiting = true
        show()
        ctx.main.removeCallbacks(send)
        ctx.main.postDelayed(send, ctx.scope.pressWait(TARGET_TEMPERATURE_DEBOUNCE_MS))
    }

    if (isSlider) {
        fun sliderFor(handle: ClimateHandle?): HaHorizontalSliderView =
            HaHorizontalSliderView(ctx, ctx.theme.activeColor("climate"), haGeometry = true) { frac ->
                val st = ctx.store[entityId] ?: return@HaHorizontalSliderView
                if (st.state == "unavailable") return@HaHorizontalSliderView
                val min = num(st, "min_temp") ?: 0.0
                val max = num(st, "max_temp") ?: 100.0
                val step = ClimateTargets.stepOf(st.attributes, unit())
                schedule(handle, steppedSliderValue(frac, min, max, step))
            }.apply { keepBar = true }

        val single = sliderFor(null)
        val low = sliderFor(ClimateHandle.LOW)
        val high = sliderFor(ClimateHandle.HIGH)
        // A flex row: the low slider on the right in a right-to-left page (#3104).
        val rangeRow = MirrorLinearLayout(ctx.context).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(low, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(high, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = ctx.px(12f) })
        }
        val holder = FrameLayout(ctx.context).apply {
            addView(single, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(rangeRow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        fun bindSlider(s: HaHorizontalSliderView, st: EntityState, v: Double?, handle: ClimateHandle?, attribute: String, disabled: Boolean) {
            val min = num(st, "min_temp") ?: 0.0
            val max = num(st, "max_temp") ?: 100.0
            val stateColor = HaStateColor.of(ctx, st) ?: featureColor(st)
            val bgColor = featureColor(st)
            s.setAccentColor(stateColor)
            s.trackColor = bgColor
            s.inactiveColor = bgColor
            s.isEnabled = !disabled
            s.contentDescription = HaDisplay.attributeName(st, attribute)
            val u = unit()
            s.scale = SliderScale(min, max, ClimateTargets.stepOf(st.attributes, u), u, v) { schedule(handle, it) }
            val frac = if (v != null && max > min) ((v.coerceIn(min, max) - min) / (max - min)).toFloat() else 0f
            s.setValue(frac, active = v != null && !disabled)
        }

        show = {
            val st = ctx.store[entityId]
            val supported = st != null && (supportsTarget(st) || supportsRange(st))
            holder.visibility = if (supported) VISIBLE else GONE
            if (st != null && supported) {
                val t = targets
                val unavailable = st.state == "unavailable"
                val asSingle = supportsTarget(st) && t.value != null && !unavailable
                val asRange = !asSingle && supportsRange(st) && t.low != null && t.high != null && !unavailable
                single.visibility = if (asRange) GONE else VISIBLE
                rangeRow.visibility = if (asRange) VISIBLE else GONE
                when {
                    asSingle -> bindSlider(single, st, t.value, null, "temperature", disabled = false)
                    asRange -> {
                        bindSlider(low, st, t.low, ClimateHandle.LOW, "target_temp_low", disabled = false)
                        bindSlider(high, st, t.high, ClimateHandle.HIGH, "target_temp_high", disabled = false)
                    }
                    else -> bindSlider(single, st, null, null, "temperature", disabled = true)
                }
            }
        }
        featureBinders += { s ->
            if (!waiting) sync(s)
            show()
        }
        return holder
    }

    // `style: buttons` (default): one or two `ha-control-number-buttons`.
    fun lowerMax(max: Double?, high: Double?) = if (pushRange()) max else listOfNotNull(max, high).minOrNull()
    fun upperMin(min: Double?, low: Double?) = if (pushRange()) min else listOfNotNull(min, low).maxOrNull()

    fun setTarget(handle: ClimateHandle?, next: Double) {
        val st = ctx.store[entityId] ?: return
        if (st.state == "unavailable") return
        val t = targets
        val cur = when (handle) {
            null -> t.value
            ClimateHandle.LOW -> t.low
            ClimateHandle.HIGH -> t.high
        } ?: return
        if (next == cur) return
        schedule(handle, next)
    }

    val single = ControlNumberButtons(ctx) { setTarget(null, it) }
    val low = ControlNumberButtons(ctx) { setTarget(ClimateHandle.LOW, it) }
    val high = ControlNumberButtons(ctx) { setTarget(ClimateHandle.HIGH, it) }
    val rangeRow = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(low, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        addView(high, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = ctx.px(12f) })
    }
    val holder = FrameLayout(ctx.context).apply {
        addView(single, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(rangeRow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    show = {
        val st = ctx.store[entityId]
        val supported = st != null && (supportsTarget(st) || supportsRange(st))
        holder.visibility = if (supported) VISIBLE else GONE
        if (st != null && supported) {
            val t = targets
            val unavailable = st.state == "unavailable"
            val u = unit()
            val step = ClimateTargets.stepOf(st.attributes, u)
            val digits = ClimateTargets.decimalsOf(step)
            val min = num(st, "min_temp")
            val max = num(st, "max_temp")
            val asSingle = supportsTarget(st) && t.value != null && !unavailable
            val asRange = !asSingle && supportsRange(st) && t.low != null && t.high != null && !unavailable
            single.visibility = if (asRange) GONE else VISIBLE
            rangeRow.visibility = if (asRange) VISIBLE else GONE
            fun fill(g: ControlNumberButtons, v: Double?, attribute: String, lo: Double?, hi: Double?, disabled: Boolean) =
                g.bind(HaDisplay.attributeName(st, attribute), v, v?.let { HaDisplay.formatFixed(it, digits) }, u, lo, hi, disabled, step)
            when {
                asSingle -> fill(single, t.value, "temperature", min, max, false)
                asRange -> {
                    fill(low, t.low, "target_temp_low", min, lowerMax(max, t.high), false)
                    fill(high, t.high, "target_temp_high", upperMin(min, t.low), max, false)
                }
                else -> fill(single, null, "temperature", null, null, unavailable)
            }
        }
    }
    featureBinders += { s ->
        if (!waiting) sync(s)
        show()
    }
    return holder
}

/**
 * `hui-numeric-input-card-feature.ts`: for `input_number` or `number`, draws `ha-control-number-buttons` when
 * `style: buttons`, and `ha-control-slider` otherwise (including when `style` is unset!).
 */
internal fun TileCardView.buildNumericInputFeature(cfg: JSONObject?, entityId: String): View {
    val domain = entityId.substringBefore('.')
    fun labelOf(st: EntityState) = st.deviceClass?.let { HaDisplay.deviceClassName("number", it) }
        ?: HaText.ui("ui.card.common.value").ifEmpty { "Value" }
    fun lowOf(st: EntityState?) = num(st, "min") ?: 0.0
    fun highOf(st: EntityState?) = num(st, "max") ?: 100.0
    fun stepOf(st: EntityState?) = num(st, "step")?.takeIf { it > 0 } ?: 1.0
    fun setValue(v: Double) {
        ctx.callOptimistic(
            ctx.proposed(entityId, EntityRowControls.jsNumberText(v)),
            domain,
            "set_value",
            JSONObject().put("entity_id", entityId).put("value", if (v % 1.0 == 0.0) v.toLong() else v),
        )
    }

    if (cfg?.optString("style") != "buttons") {
        val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor(domain), haGeometry = true) { frac ->
            val st = ctx.store[entityId]
            if (st == null || st.state == "unavailable") return@HaHorizontalSliderView
            val lo = lowOf(st)
            val hi = highOf(st)
            val step = stepOf(st)
            setValue(steppedSliderValue(frac, lo, hi, step))
        }.apply { keepBar = true }
        featureBinders += { s ->
            val supported = s != null && (s.domain == "input_number" || s.domain == "number")
            slider.visibility = if (supported) VISIBLE else GONE
            if (s != null && supported) {
                val color = featureColor(s)
                slider.setAccentColor(color)
                slider.trackColor = color
                slider.inactiveColor = color
                slider.isEnabled = s.state != "unavailable"
                slider.contentDescription = labelOf(s)
                val v = s.state.toDoubleOrNull()
                val lo = lowOf(s)
                val hi = highOf(s)
                val frac = if (v != null && hi > lo) ((v.coerceIn(lo, hi) - lo) / (hi - lo)).toFloat() else 0f
                slider.setValue(frac, active = v != null && s.state != "unavailable")
                // TalkBack hears the number with its unit, and an arrow moves it one step (#3460).
                slider.scale = SliderScale(lo, hi, stepOf(s), s.unit.orEmpty(), v) { next ->
                    if (ctx.store[entityId]?.state != "unavailable") setValue(next)
                }
            }
        }
        return slider
    }

    // `style: buttons`: `ha-control-number-buttons` with the entity's own limits, or none.
    var pending: Double? = null
    var show: (EntityState, Double?) -> Unit = { _, _ -> }
    val buttons = ControlNumberButtons(ctx) { next ->
        val st = ctx.store[entityId]
        if (st != null && st.state != "unavailable") {
            pending = next
            show(st, next)
            setValue(next)
        }
    }
    show = { st, v ->
        buttons.bind(labelOf(st), v, v?.let { HaDisplay.formatValue(it) }, st.unit.orEmpty(), num(st, "min"), num(st, "max"), st.state == "unavailable", stepOf(st))
    }
    featureBinders += PendingFeature { s, colorsOnly ->
        val supported = s != null && (s.domain == "input_number" || s.domain == "number")
        buttons.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            if (!colorsOnly) pending = null
            show(s, pending ?: s.state.toDoubleOrNull())
        }
    }
    return buttons
}

/**
 * `hui-fan-speed-card-feature.ts`: for a `fan` with `SET_SPEED`, resolves `style` (`buttons` | `slider`) through
 * `resolveFanSpeedStyle` (`data/fan.ts`): 2-speed off/on always draws buttons, >11 speeds always draws a slider, and
 * 3..11 speeds honor `style` (defaulting to buttons up to 6 speeds, slider above). Falls back to a slider when the
 * buttons don't fit at 24 px each (`SPEED_BUTTON_MIN_WIDTH`).
 */
internal fun TileCardView.buildFanSpeedFeature(cfg: JSONObject?, entityId: String): View {
    val configuredStyle = cfg?.opt("style")?.takeIf { it != JSONObject.NULL }?.toString()
    fun step(st: EntityState?) = num(st, "percentage_step")?.takeIf { it > 0 } ?: 1.0
    fun setPercentage(pct: Double) {
        val v: Any = if (pct % 1.0 == 0.0) pct.toLong() else pct
        ctx.callOptimistic(
            ctx.proposed(entityId, if (pct > 0.0) "on" else "off", "percentage" to v),
            "fan",
            "set_percentage",
            JSONObject().put("entity_id", entityId).put("percentage", v),
        )
    }

    /** `steppedValue`: the nearest speed to [at] percent. */
    fun setSpeed(at: Double) {
        val cur = ctx.store[entityId]
        if (cur == null || cur.state == "unavailable") return
        val st = step(cur)
        setPercentage((Math.round(at / st) * st).coerceIn(0.0, 100.0))
    }

    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("fan"), haGeometry = true) { frac -> setSpeed(frac * 100.0) }
    val select = HaControlSelect(ctx)
    val holder = FrameLayout(ctx.context).apply {
        addView(slider, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(select, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    var shownSpeeds: List<String>? = null
    var bound: EntityState? = null
    val bind: (EntityState?) -> Unit = { s ->
        bound = s
        val features = (s?.attributes?.get("supported_features") as? Number)?.toInt() ?: 0
        val supported = s != null && s.domain == "fan" && (features and FAN_SET_SPEED) != 0
        holder.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            val color = if (tintsFeatures) featureColor(s) else ctx.theme.activeColor("fan")
            val active = HaStateActive.of(s)
            val pct = if (active) num(s, "percentage") ?: 0.0 else 0.0
            val st = step(s)
            val wantButtons = FanSpeeds.resolveStyle(st, configuredStyle) == "buttons"
            val speeds = (if (wantButtons) FanSpeeds.speeds(st) else null)?.takeIf { sp ->
                holder.width == 0 || !HaRelease.has(HaChange.FAN_SPEED_FIT, ctx.haConfig()) ||
                    holder.width / ctx.dp >= sp.size * FanSpeeds.BUTTON_MIN_WIDTH
            }
            slider.visibility = if (speeds == null) VISIBLE else GONE
            select.visibility = if (speeds == null) GONE else VISIBLE
            slider.isEnabled = s.state != "unavailable"
            if (speeds != null) {
                if (speeds != shownSpeeds) {
                    shownSpeeds = speeds
                    select.setOptions(
                        speeds.map { sp ->
                            HaControlSelect.Option(
                                sp,
                                FanSpeeds.icon(sp, speeds),
                                if (FanSpeeds.numbered(sp)) HaFormat.formatNumber(sp) else null,
                                FanSpeeds.label(s, sp),
                            ) { v ->
                                val cur = ctx.store[entityId] ?: return@Option
                                val curStep = step(cur)
                                if (cur.state == "unavailable" || FanSpeeds.speeds(curStep) != speeds) return@Option
                                setPercentage(FanSpeeds.toPercentage(v, speeds, curStep).toDouble())
                            }
                        },
                    )
                }
                select.contentDescription = HaDisplay.attributeName(s, "percentage")
                select.bind(FanSpeeds.fromPercentage(pct, speeds, st), color, s.state == "unavailable")
            } else {
                slider.setAccentColor(color)
                slider.inactiveColor = if (s.state == "unavailable") ctx.theme.disabledTextColor else ctx.theme.stateInactiveColor
                slider.contentDescription = HaDisplay.attributeName(s, "percentage")
                val value = Math.round(pct).coerceIn(0L, 100L).toDouble()
                // An arrow or TalkBack moves it one speed, read as a whole number (`round-value`, #3684).
                slider.scale = SliderScale(0.0, 100.0, st, "%", value, whole = true, set = ::setSpeed)
                slider.setValue(value.toFloat() / 100f, active)
            }
        }
    }
    featureBinders += bind
    holder.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
        if (r - l != or - ol) ctx.main.post { bind(bound) }
    }
    return holder
}
