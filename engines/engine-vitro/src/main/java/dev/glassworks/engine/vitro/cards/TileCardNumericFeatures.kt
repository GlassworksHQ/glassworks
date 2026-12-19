/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.view.Gravity
import android.view.View
import android.view.View.GONE
import android.view.View.VISIBLE
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.MUSHROOM_TEMPLATE
import dev.glassworks.engine.vitro.cards.TileCardView.Companion.featureFill
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MirrorFrameLayout
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.PageParagraph
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.guardedRunnable
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.ui.Inter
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
internal fun TileCardView.buildTargetTemperatureFeature(cfg: JSONObject?, entityId: String): View {
    val isSlider = cfg?.optString("style") == "slider"
    val unit = ThermostatCardView.temperatureUnit(ctx)
    var targets = ClimateTargets(null, null, null)
    var waiting = false
    var detached = false
    var lastTarget: ClimateHandle? = null
    var show: () -> Unit = {}

    fun data() = JSONObject().put("entity_id", entityId)
    fun supportsTarget(st: EntityState) = (st.domain == "climate" || st.domain == "water_heater") && supports(st, CLIMATE_TARGET_TEMPERATURE)
    fun supportsRange(st: EntityState) = st.domain == "climate" && supports(st, CLIMATE_TARGET_TEMPERATURE_RANGE)
    fun sync(st: EntityState?) {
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
        val asRange = !asSingle && supportsRange(st) && num(st, "target_temp_low") != null && num(st, "target_temp_high") != null
        if (lastTarget != null) {
            val lo = t.low
            val hi = t.high
            if (!asRange || lo == null || hi == null) {
                sync(st)
                show()
                return@Runnable
            }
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
        targets = when (handle) {
            null -> t.copy(value = next)
            ClimateHandle.LOW -> t.copy(low = next)
            ClimateHandle.HIGH -> t.copy(high = next)
        }
        lastTarget = handle
        waiting = true
        show()
        ctx.main.removeCallbacks(send)
        ctx.main.postDelayed(send, TARGET_TEMPERATURE_DEBOUNCE_MS)
    }

    if (isSlider) {
        fun sliderFor(handle: ClimateHandle?): HaHorizontalSliderView =
            HaHorizontalSliderView(ctx, ctx.theme.activeColor("climate"), haGeometry = true) { frac ->
                val st = ctx.store[entityId] ?: return@HaHorizontalSliderView
                if (st.state == "unavailable") return@HaHorizontalSliderView
                val min = num(st, "min_temp") ?: 0.0
                val max = num(st, "max_temp") ?: 100.0
                val step = ClimateTargets.stepOf(st.attributes, unit)
                var next = steppedSliderValue(frac, min, max, step)
                // Sliders span the full [min, max] range, so keep low and high from crossing.
                when (handle) {
                    ClimateHandle.LOW -> targets.high?.let { next = minOf(next, it) }
                    ClimateHandle.HIGH -> targets.low?.let { next = maxOf(next, it) }
                    null -> Unit
                }
                schedule(handle, next)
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

        fun bindSlider(s: HaHorizontalSliderView, st: EntityState, v: Double?, attribute: String, disabled: Boolean) {
            val min = num(st, "min_temp") ?: 0.0
            val max = num(st, "max_temp") ?: 100.0
            val stateColor = HaStateColor.of(ctx, st) ?: featureColor(st)
            val bgColor = featureColor(st)
            s.setAccentColor(stateColor)
            s.trackColor = bgColor
            s.inactiveColor = bgColor
            s.isEnabled = !disabled
            s.contentDescription = HaDisplay.attributeName(st, attribute)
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
                    asSingle -> bindSlider(single, st, t.value, "temperature", disabled = false)
                    asRange -> {
                        bindSlider(low, st, t.low, "target_temp_low", disabled = false)
                        bindSlider(high, st, t.high, "target_temp_high", disabled = false)
                    }
                    else -> bindSlider(single, st, null, "temperature", disabled = true)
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
    class NumberButtons(val root: FrameLayout, val value: TextView, val minus: FrameLayout, val plus: FrameLayout) {
        var narrow = false
    }

    fun press(handle: ClimateHandle?, sign: Int) {
        val st = ctx.store[entityId] ?: return
        if (st.state == "unavailable") return
        val step = ClimateTargets.stepOf(st.attributes, unit)
        val min = num(st, "min_temp")
        val max = num(st, "max_temp")
        val t = targets
        val (cur, lo, hi) = when (handle) {
            null -> Triple(t.value, min, max)
            ClimateHandle.LOW -> Triple(t.low, min, listOfNotNull(max, t.high).minOrNull())
            ClimateHandle.HIGH -> Triple(t.high, listOfNotNull(min, t.low).maxOrNull(), max)
        }
        val c = cur ?: return
        var next = ClimateTargets.roundToStep(Math.round((c + sign * step) / step) * step, step)
        lo?.let { next = maxOf(next, it) }
        hi?.let { next = minOf(next, it) }
        if (next == c) return
        schedule(handle, next)
    }

    fun numberButtons(handle: ClimateHandle?): NumberButtons {
        val value = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
            gravity = Gravity.CENTER
            fontFeatureSettings = "tnum"
            maxLines = 1
            // The page's paragraph: "C° 21.0" in a right-to-left page.
            transformationMethod = PageParagraph
        }
        fun stepButton(iconName: String, sign: Int) = CssCenterBox(ctx.context).apply {
            isClickable = true
            isFocusable = true
            applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
            contentDescription = if (sign > 0) HaText.ui("ui.components.number-buttons.increment")
            else HaText.ui("ui.components.number-buttons.decrement")
            VitroAccess.role(this, A11yRole.BUTTON)
            addView(
                MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) },
                FrameLayout.LayoutParams(ctx.px(16f), ctx.px(16f), Gravity.CENTER),
            )
            setGuardedClickListener { v -> if (v.isEnabled) press(handle, sign) }
        }
        var group: NumberButtons? = null
        // ha-control-number-buttons: minus at `inset-inline-start`, plus at the end, so minus on the right in a
        // right-to-left page (#3104).
        val root = object : MirrorFrameLayout(ctx.context) {
            override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
                super.onSizeChanged(w, h, oldw, oldh)
                val narrow = w <= ctx.px(100f)
                group?.let { g -> if (g.narrow != narrow) { g.narrow = narrow; post(guardedRunnable("layout") { show() }) } }
            }
        }.apply { background = featureFill(ctx) }
        root.addView(value, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val minus = stepButton("mdi:minus", -1)
        val plus = stepButton("mdi:plus", 1)
        root.addView(minus, FrameLayout.LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.START))
        root.addView(plus, FrameLayout.LayoutParams(ctx.px(35f), MATCH_PARENT, Gravity.END))
        return NumberButtons(root, value, minus, plus).also { group = it }
    }

    val single = numberButtons(null)
    val low = numberButtons(ClimateHandle.LOW)
    val high = numberButtons(ClimateHandle.HIGH)
    val rangeRow = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        addView(low.root, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        addView(high.root, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { marginStart = ctx.px(12f) })
    }
    val holder = FrameLayout(ctx.context).apply {
        addView(single.root, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(rangeRow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    val disabledFg = disabledColor(ctx)
    show = {
        val st = ctx.store[entityId]
        val supported = st != null && (supportsTarget(st) || supportsRange(st))
        holder.visibility = if (supported) VISIBLE else GONE
        if (st != null && supported) {
            val t = targets
            val unavailable = st.state == "unavailable"
            val digits = ClimateTargets.decimalsOf(ClimateTargets.stepOf(st.attributes, unit))
            val min = num(st, "min_temp")
            val max = num(st, "max_temp")
            val asSingle = supportsTarget(st) && t.value != null && !unavailable
            val asRange = !asSingle && supportsRange(st) && t.low != null && t.high != null && !unavailable
            single.root.visibility = if (asRange) GONE else VISIBLE
            rangeRow.visibility = if (asRange) VISIBLE else GONE
            fun fill(g: NumberButtons, v: Double?, attribute: String, lo: Double?, hi: Double?, disabled: Boolean) {
                val name = HaDisplay.attributeName(st, attribute)
                val number = v?.let { HaDisplay.formatFixed(it, digits) }
                val unitPart = "${HaFormat.blankBeforeUnit(unit)}$unit"
                g.value.setTextIfChanged((number ?: "") + if (g.narrow) "" else unitPart)
                g.value.contentDescription = number?.let { "$name, $it$unitPart" } ?: name
                val fg = if (disabled) disabledFg else ctx.theme.primaryTextColor
                g.value.setTextColor(underNumberFill(ctx, fg))
                val at = v ?: 0.0
                for ((button, off) in listOf(g.minus to (disabled || (lo != null && at <= lo)), g.plus to (disabled || (hi != null && at >= hi)))) {
                    button.alpha = if (off) 0.4f else 1f
                    button.isEnabled = !off
                    button.isClickable = !off
                    (button.getChildAt(0) as? MdiIconView)?.tintColor = fg
                }
            }
            when {
                asSingle -> fill(single, t.value, "temperature", min, max, false)
                asRange -> {
                    fill(low, t.low, "target_temp_low", min, listOfNotNull(max, t.high).minOrNull(), false)
                    fill(high, t.high, "target_temp_high", listOfNotNull(min, t.low).maxOrNull(), max, false)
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
    fun lowOf(st: EntityState?) = num(st, "min") ?: 0.0
    fun highOf(st: EntityState?) = num(st, "max") ?: 100.0
    fun stepOf(st: EntityState?) = num(st, "step")?.takeIf { it > 0 } ?: 1.0
    fun clamp(v: Double, st: EntityState?): Double {
        val lo = lowOf(st)
        val hi = highOf(st)
        return if (hi <= lo) lo else v.coerceIn(lo, hi)
    }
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
                slider.contentDescription = s.deviceClass?.let { HaDisplay.deviceClassName("number", it) }
                    ?: HaText.ui("ui.card.common.value").ifEmpty { "Value" }
                val v = s.state.toDoubleOrNull()
                val lo = lowOf(s)
                val hi = highOf(s)
                val frac = if (v != null && hi > lo) ((v.coerceIn(lo, hi) - lo) / (hi - lo)).toFloat() else 0f
                slider.setValue(frac, active = v != null && s.state != "unavailable")
            }
        }
        return slider
    }

    // `style: buttons`
    fun format(v: Double, st: EntityState?): String {
        val dp = HaDisplay.displayPrecision(entityId)
        val n = when {
            dp != null -> HaDisplay.formatState(v.toBigDecimal().toPlainString(), dp, null)
            stepOf(st) % 1.0 == 0.0 && v % 1.0 == 0.0 -> HaDisplay.formatValue(v, 0)
            else -> HaDisplay.formatValue(v)
        }
        return st?.unit?.let { "$n${HaFormat.blankBeforeUnit(it)}$it" } ?: n
    }

    val value = textView(ctx, 14f, ctx.theme.primaryTextColor, Inter.MEDIUM).apply {
        gravity = Gravity.CENTER
        fontFeatureSettings = "tnum"
        maxLines = 1
        // The page's paragraph: the unit on the left in a right-to-left page.
        transformationMethod = PageParagraph
    }
    var pending: Double? = null
    fun step(sign: Int) {
        val st = ctx.store[entityId]
        if (st == null || st.state == "unavailable") return
        val cur = pending ?: st.state.toDoubleOrNull() ?: return
        val s = stepOf(st)
        val lo = lowOf(st)
        val next = clamp(lo + Math.round((cur + sign * s - lo) / s) * s, st)
        pending = next
        value.setTextIfChanged(format(next, st))
        setValue(next)
    }
    val stepIcons = ArrayList<Pair<MdiIconView, String>>()
    fun stepButton(iconName: String, sign: Int, label: String) = CssCenterBox(ctx.context).apply {
        isClickable = true
        applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark)
        contentDescription = label
        addView(
            MdiIconView(ctx.context).apply { setIcon(iconName, ctx.theme.primaryTextColor) }.also { stepIcons += it to iconName },
            FrameLayout.LayoutParams(ctx.px(16f), ctx.px(16f)),
        )
        setGuardedClickListener { step(sign) }
    }
    // A flex row: minus on the right in a right-to-left page (#3104).
    val stepper = MirrorLinearLayout(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = featureFill(ctx)
        addView(stepButton("mdi:minus", -1, "Decrease"), LinearLayout.LayoutParams(ctx.px(35f), MATCH_PARENT))
        addView(value, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(stepButton("mdi:plus", 1, "Increase"), LinearLayout.LayoutParams(ctx.px(35f), MATCH_PARENT))
    }
    val disabledFg = disabledColor(ctx)
    featureBinders += { s ->
        val supported = s != null && (s.domain == "input_number" || s.domain == "number")
        stepper.visibility = if (supported) VISIBLE else GONE
        if (s != null && supported) {
            pending = null
            val v = s.state.toDoubleOrNull()
            value.setTextIfChanged(
                when {
                    v != null -> format(v, s)
                    s.state == "unavailable" -> s.unit.orEmpty()
                    else -> "–"
                },
            )
            val disabled = s.state == "unavailable"
            val fg = if (disabled) disabledFg else ctx.theme.primaryTextColor
            value.setTextColor(underNumberFill(ctx, fg))
            for ((icon, name) in stepIcons) {
                icon.setIcon(name, fg)
                (icon.parent as? View)?.apply {
                    alpha = if (disabled) 0.4f else 1f
                    isEnabled = !disabled
                    isClickable = !disabled
                }
            }
        }
    }
    return stepper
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

    val slider = HaHorizontalSliderView(ctx, ctx.theme.activeColor("fan"), haGeometry = true) { frac ->
        val cur = ctx.store[entityId]
        if (cur == null || cur.state == "unavailable") return@HaHorizontalSliderView
        val st = step(cur)
        setPercentage((Math.round(frac * 100.0 / st) * st).coerceIn(0.0, 100.0))
    }
    val select = HaControlSelect(ctx)
    val holder = FrameLayout(ctx.context).apply {
        addView(slider, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        addView(select, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
    }
    var lastPct: Double? = null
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
                val pct = if (active) num(s, "percentage") ?: 0.0 else 0.0
                select.bind(FanSpeeds.fromPercentage(pct, speeds, st), color, s.state == "unavailable")
            } else {
                slider.setAccentColor(color)
                slider.inactiveColor = if (s.state == "unavailable") ctx.theme.disabledTextColor else ctx.theme.stateInactiveColor
                slider.contentDescription = HaDisplay.attributeName(s, "percentage")
                val pct = num(s, "percentage")?.takeIf { it > 0.0 }
                when {
                    !active -> slider.setValue(0f, active = false)
                    pct != null -> {
                        lastPct = pct
                        slider.setValue(pct.toFloat() / 100f, active = true)
                    }
                    else -> slider.setValue(lastPct?.let { it.toFloat() / 100f } ?: slider.value, active = true)
                }
            }
        }
    }
    featureBinders += bind
    holder.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
        if (r - l != or - ol) ctx.main.post { bind(bound) }
    }
    return holder
}
