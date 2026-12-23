/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.ui.Inter
import org.json.JSONObject
import kotlin.math.roundToInt

/** A fan's dialog ([MoreInfoFanView]), inside HA's 24 px `.content`, filling the sheet's height. */
internal object MoreInfoFanPresenter : MoreInfoPresenter {
    override val domains = setOf("fan")
    override val padding = MoreInfoPadding.CONTENT

    override fun mount(host: MoreInfoHost, entityId: String, initial: EntityState?): MoreInfoBinding {
        val view = MoreInfoFanView(host, entityId)
        MoreInfoFlex.mount(host, view)
        return object : MoreInfoBinding {
            override fun bind(state: EntityState?) = view.bind(state)
        }
    }
}

/**
 * `more-info-fan` (frontend 20261125.5, #1908): the state header (the speed as its state while the fan is on), then
 * `.controls`: a fan with `SET_SPEED` gets `ha-state-control-fan-speed` (a vertical `ha-control-select` of its speeds
 * for up to 6 of them, else an `ha-control-slider` in `percentage_step` steps; 130 px wide and 45vh tall within 200–320
 * px), any other `ha-state-control-toggle` with the fan icons; with the slider, a fan that turns on or off gets the
 * outlined power button under it. Under them, in the select container, the preset mode, direction and oscillation
 * menus.
 */
internal class MoreInfoFanView(private val host: MoreInfoHost, private val entityId: String) : LinearLayout(host.ctx.context) {
    private val ctx: VitroCardContext = host.ctx
    private val header = MoreInfoStateHeader(ctx)
    private val controls = LinearLayout(ctx.context).apply {
        orientation = VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    // `ha-state-control-toggle` with `mdiFan` / `mdiFanOff` (a fan without `SET_SPEED`).
    private val toggle by lazy {
        HaStateControlToggle(host, entityId, "mdi:fan", "mdi:fan-off")
    }
    private val slider = VerticalSliderPillView(ctx.context, ctx.theme.activeColor("fan")).apply {
        bubble = SliderBubble(ctx, this)
        // `round-value`: the step the finger is nearest, as a whole number.
        says = { pct -> HaFormat.formatNumberWithUnit(Math.round(stepped(pct)), "%") }
        // `_valueChanged`: `set_percentage` with the slider's value, `steppedValue` (snapped to `percentage_step`, then
        // within 0–100) and not rounded: `round-value` rounds only what the slider shows, so a step of 100 / 7 sends
        // 42.85714285714286.
        onRelease = {
            val value = stepped(releasedValue)
            val sent: Number = if (value == Math.floor(value)) value.toInt() else value
            ctx.callService("fan", "set_percentage", JSONObject().put("entity_id", entityId).put("percentage", sent), null)
        }
    }

    /** `steppedValue`: [pct] at the nearest `percentage_step`, within 0–100. */
    private fun stepped(pct: Float): Double {
        val step = step(ctx.store[entityId])
        return (Math.round(pct / step) * step).coerceIn(0.0, 100.0)
    }
    private val speeds = FanSpeedSelect(ctx) { speed ->
        val s = ctx.store[entityId] ?: return@FanSpeedSelect
        val step = step(s)
        val list = FanSpeeds.speeds(step) ?: return@FanSpeedSelect
        // `_speedValueChanged`: the speed's percentage (`fanSpeedToPercentage`).
        ctx.callService("fan", "set_percentage", JSONObject().put("entity_id", entityId)
            .put("percentage", FanSpeeds.toPercentage(speed, list, step)), null)
    }
    private val powerIcon = MdiIconView(ctx.context)
    private val powerOutline = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.TRANSPARENT)
    }
    private val power = FrameLayout(ctx.context).apply {
        background = powerOutline
        addView(powerIcon, FrameLayout.LayoutParams(ctx.px(24f), ctx.px(24f), Gravity.CENTER))
        isClickable = true
        applyHaRipple(this, 999f, ctx.theme.dark)
        // `_toggle`: `turn_off` while on, else `turn_on`.
        setOnGuardedClick {
            val s = ctx.store[entityId] ?: return@setOnGuardedClick
            if (!isEnabled) return@setOnGuardedClick
            ctx.callService("fan", if (s.state == "on") "turn_off" else "turn_on", JSONObject().put("entity_id", entityId), null)
        }
    }
    private val buttons = LinearLayout(ctx.context).apply {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
    }
    private val preset = HaControlSelectMenu(ctx, "mdi:tune-variant", "")
    private val direction = HaControlSelectMenu(ctx, "mdi:rotate-right", "")
    private val oscillating = HaControlSelectMenu(ctx, "mdi:arrow-oscillating-off", "")
    private val selects = SelectFlow(ctx)
    private val selectBox: View
    private var built: String? = null

    init {
        orientation = VERTICAL
        addView(header, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // `.controls` (flex: 1): centred between the header and the menus ([MoreInfoFlex]).
        MoreInfoFlex.addGap(this)
        addView(controls, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        host.onResize {
            controls.getChildAt(0)?.let { it.layoutParams = it.layoutParams.apply { height = host.controlHeightPx } }
        }
        MoreInfoFlex.addGap(this)
        // `.controls:not(:last-child)`: the select container always follows, so 24 px under the controls.
        addView(View(ctx.context), LayoutParams(MATCH_PARENT, ctx.px(24f)))
        // `.buttons > *`: 8 px around the power button.
        buttons.addView(power, LayoutParams(ctx.px(40f), ctx.px(40f)).apply { setMargins(ctx.px(8f), ctx.px(8f), ctx.px(8f), ctx.px(8f)) })
        for (menu in listOf(preset, direction, oscillating)) selects.addView(menu, android.view.ViewGroup.LayoutParams(WRAP_CONTENT, ctx.px(48f)))
        selectBox = selectContainer(ctx, selects)
        addView(selectBox)
        preset.onPick = { v -> pick("preset_mode", v, "set_preset_mode", "preset_mode", v) }
        direction.onPick = { v -> pick("direction", v, "set_direction", "direction", v) }
        oscillating.onPick = { v -> pick("oscillating", v, "oscillate", "oscillating", v == "true") }
    }

    /**
     * `_handlePresetMode`, `_handleDirection`, `_handleOscillating`: nothing for the value the fan already has, as each
     * compares it. The preset against `_presetMode` (the last pick, until the next state); the direction and
     * oscillation against the attribute, so an absent `oscillating` (`undefined === false` is false) still sends.
     */
    private fun pick(attribute: String, value: String, service: String, key: String, sent: Any) {
        val s = ctx.store[entityId] ?: return
        val old = if (attribute == "preset_mode") presetMode else s.attributes[attribute]?.toString()
        if (value.isEmpty() || old == value) return
        if (attribute == "preset_mode") presetMode = value
        ctx.callService("fan", service, JSONObject().put("entity_id", entityId).put(key, sent), null)
    }

    /** `_presetMode`: the fan's preset, or the last pick until the next state (`updated` on `stateObj`). */
    private var presetMode: String? = null
    private var boundState: EntityState? = null

    /** Builds `.controls` for the fan's features, again only when they change. */
    private fun build(s: EntityState) {
        val step = step(s)
        val speed = s.supports(SET_SPEED)
        val buttonsStyle = speed && FanSpeeds.defaultStyle(step) == "buttons"
        val powerButton = speed && FanSpeeds.speedCount(step) > MAX_FOR_BUTTONS && (s.supports(TURN_ON) || s.supports(TURN_OFF))
        val key = "$speed $buttonsStyle $powerButton $step"
        if (key == built) return
        built = key
        controls.removeAllViews()
        val h = host.controlHeightPx
        // `.controls > *:not(:last-child)`: 24 px between its children.
        fun add(v: View, lp: LayoutParams) {
            if (controls.childCount > 0) lp.topMargin = ctx.px(24f)
            controls.addView(v, lp)
        }
        when {
            !speed -> add(toggle, LayoutParams(MATCH_PARENT, h))
            buttonsStyle -> add(speeds, LayoutParams(ctx.px(130f), h))
            else -> add(slider, LayoutParams(ctx.px(130f), h))
        }
        // `.buttons`: 12 px under it.
        if (powerButton) add(buttons, LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = ctx.px(12f) })
    }

    fun bind(s: EntityState?) {
        s ?: return
        // A new state (not the sheet's clock tick, which binds the same one again): `_presetMode` from it.
        if (s !== boundState) presetMode = s.attributes["preset_mode"]?.toString()
        boundState = s
        build(s)
        val unavailable = s.state == "unavailable"
        val on = s.state == "on"
        val step = step(s)
        // `_stateOverride`: `computeFanSpeedStateDisplay` (the percentage) while the fan is on and has one.
        val pct = (s.attributes["percentage"] as? Number)?.toDouble()?.takeIf { on && it != 0.0 }
        header.bind(s, MoreInfoStateHeader.stateOf(s, ctx.now(), pct?.let { HaStateDisplay.attributeValue(s, "percentage", Math.round(it), ctx.haConfig()) }))
        // `stateColorCss(stateObj)`, the control's color and its background's.
        val color = HaStateColor.of(ctx, s) ?: ctx.theme.activeColor("fan")
        if (!s.supports(SET_SPEED)) toggle.bind(s)
        val name = HaDisplay.attributeName(s, "percentage")
        slider.contentDescription = name
        slider.setActiveColor(color)
        slider.active = on
        slider.isEnabled = !unavailable
        // `sliderValue`: the percentage while active, else 0.
        if (!slider.adjusting) slider.setPercent(if (on) Math.round((s.attributes["percentage"] as? Number)?.toDouble() ?: 0.0).toInt().coerceAtLeast(0) else 0)
        FanSpeeds.speeds(step)?.let { list ->
            val value = if (on) FanSpeeds.fromPercentage((s.attributes["percentage"] as? Number)?.toDouble() ?: 0.0, list, step) else "off"
            speeds.contentDescription = name
            speeds.bind(s, list, value, color, unavailable)
        }
        powerIcon.setIcon("mdi:power", if (unavailable) disabledColor(ctx) else ctx.theme.secondaryTextColor)
        powerOutline.setStroke(ctx.px(1f).coerceAtLeast(1),
            if (unavailable) disabledColor(ctx) else ctx.theme.secondaryTextColor)
        power.contentDescription = HaText.ui(if (on) "ui.card.common.turn_off" else "ui.card.common.turn_on")
        power.isEnabled = !unavailable
        bindMenus(s, unavailable)
    }

    private fun bindMenus(s: EntityState, unavailable: Boolean) {
        val presetShow = s.supports(PRESET_MODE) && s.attributes["preset_modes"] != null
        preset.visibility = if (presetShow) VISIBLE else GONE
        if (presetShow) {
            preset.setLabel(HaDisplay.attributeName(s, "preset_mode"))
            // `renderIcon`: the preset's attribute icon; the slot's `mdiTuneVariant` only while there's none.
            val value = s.attributes["preset_mode"]?.toString()
            preset.setIcon(if (value == null) "mdi:tune-variant" else HaDisplay.attributeIcon(s, "preset_mode", value))
            preset.bind(MoreInfoSheetLists.list(s, "preset_modes").map { it to HaStateDisplay.attributeValue(s, "preset_mode", it, ctx.haConfig()) }, value, !unavailable)
        }
        direction.visibility = if (s.supports(DIRECTION)) VISIBLE else GONE
        if (s.supports(DIRECTION)) {
            direction.setLabel(HaDisplay.attributeName(s, "direction"))
            // `renderIcon` for the value, and the slot's `ha-attribute-icon` for it too: the direction's icon either way.
            val value = s.attributes["direction"]?.toString()
            direction.setIcon(value?.let { HaDisplay.attributeIcon(s, "direction", it) })
            direction.bind(listOf("forward", "reverse").map { it to HaStateDisplay.attributeValue(s, "direction", it, ctx.haConfig()) }, value, !unavailable)
        }
        oscillating.visibility = if (s.supports(OSCILLATE)) VISIBLE else GONE
        if (s.supports(OSCILLATE)) {
            oscillating.setLabel(HaDisplay.attributeName(s, "oscillating"))
            // The options' `iconPath`: the current one's.
            val on = s.attributes["oscillating"] == true
            oscillating.setIcon(if (on) "mdi:arrow-oscillating" else "mdi:arrow-oscillating-off")
            oscillating.bind(listOf("true", "false").map { it to HaStateDisplay.attributeValue(s, "oscillating", it == "true", ctx.haConfig()) }, on.toString(), !unavailable)
        }
        selectBox.visibility = if (listOf(preset, direction, oscillating).any { it.visibility == VISIBLE }) VISIBLE else GONE
    }

    private companion object {
        /** HA's `FanEntityFeature` (`data/fan.ts`). */
        const val SET_SPEED = 1
        const val OSCILLATE = 2
        const val DIRECTION = 4
        const val PRESET_MODE = 8
        const val TURN_OFF = 16
        const val TURN_ON = 32

        /** `FAN_SPEED_COUNT_MAX_FOR_BUTTONS`. */
        const val MAX_FOR_BUTTONS = 6

        fun step(s: EntityState?): Double = (s?.attributes?.get("percentage_step") as? Number)?.toDouble()?.takeIf { it > 0 } ?: 1.0
    }
}

/**
 * `ha-state-control-fan-speed`'s vertical `ha-control-select`: on the state color at 20 % with `--ha-border-radius-6xl`
 * corners and 4 px padding, the fan's speeds from the fastest down, 4 px apart; a named speed shows its 20 px icon over
 * its label (14 px / 500), a numbered one its number. The current speed is filled in the state color, its content white;
 * unavailable, the select is in the disabled color and its options are disabled. A tap on a speed calls [onPick].
 */
@SuppressLint("ViewConstructor")
internal class FanSpeedSelect(private val ctx: VitroCardContext, private val onPick: (String) -> Unit) : LinearLayout(ctx.context) {
    private var speeds: List<String> = emptyList()
    private var selected: String? = null
    private var disabled = false
    private val fill = GradientDrawable().apply { cornerRadius = 36f * ctx.dp }

    /** The options by speed, for tests. */
    val options = LinkedHashMap<String, FrameLayout>()

    init {
        orientation = VERTICAL
        background = fill
        val pad = ctx.px(4f)
        setPadding(pad, pad, pad, pad)
    }

    // ha-control-select's vertical options have flex: 1 and an automatic minimum height. In a short
    // column Off needs its icon and label even when an equal share would only fit a number.
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight
        val height = MeasureSpec.getSize(heightMeasureSpec) - paddingTop - paddingBottom
        val items = List(childCount) { i ->
            val option = getChildAt(i)
            option.measure(MeasureSpec.makeMeasureSpec(width.coerceAtLeast(0), MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            CssFlexRow.Item(basis = 0f, grow = 1f, min = option.measuredHeight.toFloat(),
                marginEnd = (option.layoutParams as LayoutParams).bottomMargin.toFloat())
        }
        var edge = 0f
        CssFlexRow.sizes(height.toFloat(), items).forEachIndexed { i, size ->
            val top = edge.roundToInt()
            edge += size
            getChildAt(i).layoutParams.height = edge.roundToInt() - top
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private var stateColor = 0

    fun bind(s: EntityState, list: List<String>, value: String, color: Int, unavailable: Boolean) {
        if (list != speeds) build(s, list)
        selected = value
        disabled = unavailable
        stateColor = color
        paint()
    }

    private fun paint() {
        val unavailable = disabled
        val off = disabledColor(ctx)
        fill.setColor(CardSurface.withAlpha(if (unavailable) off else stateColor, 0.2f))
        val text = if (unavailable) off else ctx.theme.primaryTextColor
        for ((speed, option) in options) {
            @Suppress("UNCHECKED_CAST")
            val (icon, label) = option.tag as Pair<MdiIconView?, TextView?>
            // `.container[disabled]`: no option takes a tap, and TalkBack reads each as disabled.
            option.isEnabled = !unavailable
            val on = speed == selected
            option.background = if (on) GradientDrawable().apply {
                cornerRadius = 32f * ctx.dp
                setColor(if (unavailable) off else stateColor)
            } else null
            val fg = if (on) Color.WHITE else text
            FanSpeeds.icon(speed, speeds)?.let { icon?.setIcon(it, fg) }
            label?.setTextColor(fg)
        }
    }

    private fun build(s: EntityState, list: List<String>) {
        speeds = list
        removeAllViews()
        options.clear()
        // `.reverse()`: the fastest at the top.
        val shown = list.reversed()
        shown.forEachIndexed { i, speed ->
            val numbered = FanSpeeds.numbered(speed)
            val icon = FanSpeeds.icon(speed, list)?.let { MdiIconView(ctx.context) }
            val label = TextView(ctx.context).apply {
                text = if (numbered) HaFormat.formatNumber(speed) else FanSpeeds.label(s, speed)
                textSize = ctx.scaledSp(14f)
                cssTypeface = VitroFonts.typeface(ctx.context, Inter.MEDIUM, ctx.scaledSp(14f))
                includeFontPadding = false
                gravity = Gravity.CENTER
            }
            val content = LinearLayout(ctx.context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                setPadding(ctx.px(2f), ctx.px(2f), ctx.px(2f), ctx.px(2f))
                // `.content > *:not(:last-child)`: 4 px under the icon.
                icon?.let { addView(it, LayoutParams(ctx.px(20f), ctx.px(20f)).apply { bottomMargin = ctx.px(4f) }) }
                // The label's block line box: `line-height: normal` (the dialog sets none), as GeckoView lays it out.
                val fm = label.paint.fontMetrics
                label.minHeight = CssLineBoxSpan.normalLine(-fm.ascent, fm.descent, label.textSize)[0].toInt()
                addView(label, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            val name = FanSpeeds.label(s, speed)
            val option = FrameLayout(ctx.context).apply {
                addView(content, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
                tag = icon to label
                applyHaRipple(this, 32f * ctx.dp, ctx.theme.dark)
                dev.glassworks.engine.vitro.ui.VitroAccess.role(this, dev.glassworks.engine.vitro.ui.A11yRole.RADIO, name) { selected == speed }
                setOnGuardedClick { pick(speed) }
            }
            addView(option, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (i < shown.size - 1) bottomMargin = ctx.px(4f) })
            options[speed] = option
        }
    }

    /**
     * `ha-control-select`'s `_handleOptionClick`: nothing while disabled; else the speed, the current one included (so
     * one that didn't take can be tried again), is selected at once (`speedValue`) and sent.
     */
    private fun pick(speed: String) {
        if (disabled) return
        selected = speed
        paint()
        onPick(speed)
    }
}
