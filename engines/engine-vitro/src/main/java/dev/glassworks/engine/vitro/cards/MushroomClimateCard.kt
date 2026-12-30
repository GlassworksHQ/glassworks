/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.model.CardConfig
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.GeckoTextCut
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.MdiIcons
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.mirrorChildrenNow
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.i18n.Catalog
import org.json.JSONObject
import java.util.Locale

private val T = Catalog("vitro")

/**
 * mushroom-input-number's `.container`: a row of − (the first child), the value (the second) and + (the third),
 * `justify-content: center` with the value `flex: 1 0 [valueBasis]`. A flex item's automatic minimum size keeps the
 * value's box at least as wide as its text, so it's the wider of the two. With room, the value's box takes what the
 * buttons leave; without (a 150 px card's range), the three overflow both sides equally and the box clips them. The
 * buttons are as tall as the content box.
 */
internal class MushroomInputNumberLayout(context: Context, private val valueBasis: Int) : ViewGroup(context) {
    private val exactCentre = dev.glassworks.engine.vitro.ui.GeckoTextCentre()

    // `overflow: hidden` clips at the box's edge, not inside its 6 px padding: an overflowing − and + show to the edge
    // (device run: m-mushroom-climate-climate-heat-cool at 150 px, the glyphs cut at the box as GeckoView cuts them).
    init { clipToPadding = false }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0 else MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val inner = (h - paddingTop - paddingBottom).coerceAtLeast(0)
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val hs = if (i == 1) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED) else MeasureSpec.makeMeasureSpec(inner, MeasureSpec.EXACTLY)
            c.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), hs)
        }
        setMeasuredDimension(resolveSize(w, widthMeasureSpec), resolveSize(h, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        if (childCount < 3) return
        val minus = getChildAt(0)
        val value = getChildAt(1)
        val plus = getChildAt(2)
        val inner = right - left - paddingLeft - paddingRight
        // `min-width: auto`: the value's box never narrower than its text.
        val base = maxOf(valueBasis, value.measuredWidth)
        val free = inner - minus.measuredWidth - base - plus.measuredWidth
        // Overflowing, the items start half the overflow before the content box (a browser snaps it half up).
        var x = paddingLeft + if (free >= 0) 0 else Math.floorDiv(free + 1, 2)
        val box = base + maxOf(free, 0)
        val innerH = bottom - top - paddingTop - paddingBottom
        minus.layout(x, paddingTop, x + minus.measuredWidth, paddingTop + minus.measuredHeight)
        x += minus.measuredWidth
        val tx = x + Math.floorDiv(box - value.measuredWidth + 1, 2)
        val ty = paddingTop + Math.floorDiv(innerH - value.measuredHeight + 1, 2)
        value.layout(tx, ty, tx + value.measuredWidth, ty + value.measuredHeight)
        // Center the exact text advance like GeckoView instead of rounding ceil(advance) half up (#3003).
        val tv = value as? TextView
        value.translationX = if (tv != null && tv.text.isNotEmpty()) {
            val au = GeckoTextCut.appUnitsPerDevPx(resources.displayMetrics.density)
            val advance = GeckoTextCut.advances(tv.text, tv.paint, au).sum().toFloat() / au
            if (advance <= box) {
                val l = tv.layout
                val spacing = tv.paint.letterSpacing * tv.textSize
                val rtl = l != null && l.lineCount == 1 && l.getParagraphDirection(0) == android.text.Layout.DIR_RIGHT_TO_LEFT
                val androidStart = tv.compoundPaddingLeft + if (l != null && l.lineCount == 1 &&
                    dev.glassworks.engine.vitro.ui.GeckoTextCentre.isHorizontallyCentred(tv.gravity, tv.layoutDirection)
                ) {
                    exactCentre.androidCentredLeft(l, tv.text, tv.width - tv.compoundPaddingLeft - tv.compoundPaddingRight, tv.paint, resources.displayMetrics.density)
                } else {
                    spacing / 2f
                }
                val geckoStart = x + (box - advance) / 2f + if (rtl) spacing else 0f
                geckoStart - (tx + androidStart)
            } else 0f
        } else 0f
        x += box
        plus.layout(x, paddingTop, x + plus.measuredWidth, paddingTop + plus.measuredHeight)
        // This ViewGroup places children left-to-right itself; mirror unconditionally on RTL pages (#3164).
        if (pageRtl(this)) mirrorChildrenNow(this)
    }
}

/**
 * `custom:mushroom-climate-card`: Mushroom's climate card. The shape in the HVAC mode's color with the HVAC action's
 * badge, the state and the current temperature (and humidity) under the name ("Heat ⸱ 19.5 °C"), and the target
 * temperature control (− value +) or the `hvac_modes` buttons, with a button to switch between them.
 */
class MushroomClimateCardView(ctx: VitroCardContext, config: CardConfig) : MushroomShellCardView(ctx, config) {
    // Mushroom 5.2.2–5.3.0, utils/theme.ts and climate-card/utils.ts. Resolve in the card's scope, before state updates.
    private fun climateRgb(mode: String, base: String, fallback: Int) =
        mushroomRgb(ctx, listOf("mush-rgb-state-climate-$mode", "mush-rgb-$base"), fallback)

    private val heat = climateRgb("heat", "deep-orange", 0xFFFF6F22.toInt())
    private val cool = climateRgb("cool", "blue", MUSH_BLUE)
    private val dry = climateRgb("dry", "orange", MUSH_ORANGE)
    private val off = climateRgb("off", "disabled", mushroomDisabled)
    private val offButton = mushroomRgb(ctx, listOf("mush-rgb-grey"), MUSH_GREY)
    private val modeColors = mapOf(
        "auto" to climateRgb("auto", "green", MUSH_GREEN), "heat_cool" to climateRgb("heat-cool", "green", MUSH_GREEN),
        "fan_only" to climateRgb("fan-only", "teal", MUSH_TEAL), "cool" to cool, "dry" to dry, "heat" to heat, "off" to off,
    )
    private val actionColors = mapOf(
        "cooling" to cool, "drying" to dry, "heating" to heat, "idle" to climateRgb("idle", "disabled", mushroomDisabled),
    )
    private val configModes = stringList(config.raw, "hvac_modes")
    private val row = controlRow()
    private var activeControl: String? = null
    /** Each input number's colors and buttons, for whether it can be used. Before the inputs, which add to it. */
    private val inputs = ArrayList<(Boolean) -> Unit>(3)
    private val tempValue = mushroomLabel(ctx, 14f, ctx.theme.primaryTextColor, 700).apply { gravity = Gravity.CENTER }
    /** mushroom-input-number: − value + on one pill, [controlHeight] high. */
    private val tempControl = inputGroup(inputNumber(tempValue, null, T("vitro.climate.decrease"), T("vitro.climate.increase")) { step(it) })

    /**
     * A heat/cool range: Mushroom's two input numbers side by side, the low end washed in the heat color and the high
     * end in the cool color (`--rgb-state-climate-heat` / `-cool` at 5 %, the icons and the value in it).
     */
    private val lowValue = mushroomLabel(ctx, 14f, heat, 700).apply { gravity = Gravity.CENTER }
    private val highValue = mushroomLabel(ctx, 14f, cool, 700).apply { gravity = Gravity.CENTER }
    private val rangeControl = inputGroup(
        inputNumber(lowValue, heat, T("vitro.climate.decrease_low"), T("vitro.climate.increase_low")) { stepRange(ClimateHandle.LOW, it) },
        inputNumber(highValue, cool, T("vitro.climate.decrease_high"), T("vitro.climate.increase_high")) { stepRange(ClimateHandle.HIGH, it) },
    )

    /**
     * mushroom-button-group around [inputs]. Under the info (`fill`) they share the row equally however narrow it is
     * (`width: 0; flex: 1 1 …`: no minimum width, so the row never scrolls), each cutting what it can't hold. Beside it
     * each is as wide as three buttons, at the row's end, and narrower only where they don't fit ([addCell], #3854).
     */
    private fun inputGroup(vararg inputs: View) = GapRow(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
        for (input in inputs) addCell(this, input, 3f)
    }

    /**
     * One mushroom-input-number around [value]: 6 px in, − and + as their icons with 4 px on the outer side, the value
     * between them (`flex: 1 0 20px`), in [tint] (else the text color) on its 5 % wash ([MushroomInputNumberLayout]).
     */
    private fun inputNumber(value: TextView, tint: Int?, minusLabel: String, plusLabel: String, onStep: (Int) -> Unit) =
        MushroomInputNumberLayout(ctx.context, ctx.px(20f)).apply {
            val pad = ctx.px(6f)
            setPadding(pad, pad, pad, pad)
            background = CornerShape(ctx.dp) { sizes.controlCorners }.apply {
                setColor(CardSurface.withAlpha(tint ?: ctx.theme.primaryTextColor, 0.05f))
            }
            // `.container { overflow: hidden }` with the control's radius.
            clipToOutline = true
            // `.button:disabled ha-icon` and `.value.disabled`; the wash under them stays.
            inputs += { usable ->
                val ink = if (usable) tint ?: ctx.theme.primaryTextColor else mushroomDisabled
                value.setTextColor(ink)
                for (b in arrayOf(getChildAt(0), getChildAt(2))) {
                    b.isEnabled = usable
                    ((b as FrameLayout).getChildAt(0) as MdiIconView).tintColor = ink
                }
            }
            fun stepper(icon: String, description: String, dir: Int) = FrameLayout(ctx.context).apply {
                isClickable = true
                contentDescription = description
                val outer = ctx.px(4f)
                if (dir < 0) setPadding(outer, 0, 0, 0) else setPadding(0, 0, outer, 0)
                addView(MdiIconView(ctx.context).apply { setIcon(icon, tint ?: ctx.theme.primaryTextColor) },
                    FrameLayout.LayoutParams(controlIconPx, controlIconPx, Gravity.CENTER))
                setGuardedClickListener { onStep(dir) }
                applyHaRipple(this, 12f * ctx.dp, ctx.theme.dark) { sizes.controlCorners }
            }
            addView(stepper("mdi:minus", minusLabel, -1))
            // The value's text runs past its box when it's wider, centered on it: never ellipsized.
            value.ellipsize = null
            addView(value)
            addView(stepper("mdi:plus", plusLabel, +1))
        }

    private val modeRow = GapRow(ctx.context).apply {
        orientation = LinearLayout.HORIZONTAL
        // A squeezed button's icon reaches over the row's end, toward the button that switches controls (as in [controlRow]).
        clipChildren = false
        // mushroom-button-group uses justify-content: flex-end (button-group.ts:35): right in LTR, mirrored to left in RTL (#3198).
        // Use GapRow so addCell registers flexBasis/gapBefore and horizontal mode buttons shrink at w150 instead of clipping;
        // keep CENTER_VERTICAL so buttons don't shift up inside a taller row.
        gravity = Gravity.CENTER_VERTICAL or Gravity.END
    }
    private val modeButtons = LinkedHashMap<String, FrameLayout>()
    private val switchButtons = LinkedHashMap<String, View>()

    /**
     * What a `mushroom-input-number`'s − and + set and Home Assistant wasn't told yet: shown at once at half strength
     * (`.value.pending`), and sent once, after the last press ([mushroomInputWait]). Each input has a wait of its own, and
     * the first end of a range that's due takes the other with it.
     */
    private inner class Pressed(private val send: () -> Unit) {
        var value: Double? = null
            private set
        private val due = Runnable { flush() }

        fun press(v: Double) {
            value = v
            ctx.main.removeCallbacks(due)
            val wait = ctx.scope.pressWait(mushroomInputWait(ctx, config.raw))
            if (wait == 0L) flush() else ctx.main.postDelayed(due, wait)
            eid?.let { render(ctx.store[it]) }
        }

        fun flush() {
            if (value == null) return
            val s = eid?.let { ctx.store[it] }
            heed(s)
            if (value != null) send()
            render(s?.let { ctx.store[it.entityId] })
        }

        fun drop() {
            ctx.main.removeCallbacks(due)
            value = null
        }
    }

    private val pressed: Pressed = Pressed(::sendTarget)
    private val pressedLow: Pressed = Pressed(::sendRange)
    private val pressedHigh: Pressed = Pressed(::sendRange)
    private var wasOff = false

    /**
     * What waits gives way to [s]: a target that's gone, or a thermostat that has been turned off since the press (some
     * start heating on a new target; Mushroom's timer would still send it). One pressed while it's off stays.
     */
    private fun heed(s: EntityState?) {
        val off = s?.state == "off"
        val gone = s == null || s.state == "unavailable" || off && !wasOff
        wasOff = off
        val targets = s?.let { ClimateTargets.of(it.attributes) }
        if (gone || targets?.value == null) pressed.drop()
        if (gone || targets?.isRange != true) { pressedLow.drop(); pressedHigh.drop() }
    }

    /** The target that waits, within the limits [s] has now. */
    private fun waiting(s: EntityState): Double? {
        val (min, max) = limitsOf(s)
        return pressed.value?.let { minOf(maxOf(it, min), max) }?.takeIf { it.isFinite() }
    }

    /** The range as it would be sent now, while an end of it waits: the other one waits too, or is as [s] has it. */
    private fun waitingRange(s: EntityState): Pair<Double, Double>? {
        val low = pressedLow.value
        val high = pressedHigh.value
        if (low == null && high == null) return null
        val moved = if (high == null) ClimateHandle.LOW else if (low == null) ClimateHandle.HIGH else null
        return ClimateTargets.rangeToSend(moved, low ?: 0.0, high ?: 0.0, s)
    }

    init {
        for (control in arrayOf(tempControl, rangeControl, modeRow)) row.addView(control, LinearLayout.LayoutParams(0, ctx.px(controlHeight), 1f))
        CONTROL_ICONS.forEach { (c, icon) ->
            val b = mushroomButton(icon, if (c == "temperature_control") "Temperature" else "HVAC modes") {
                activeControl = c
                eid?.let { render(ctx.store[it]) }
            }
            switchButtons[c] = b
            row.addView(b, LinearLayout.LayoutParams(ctx.px(controlButtonWidth), ctx.px(controlHeight)).apply { marginStart = ctx.px(controlGap) })
        }
        start()
    }

    private fun sendTarget() {
        val s = eid?.let { ctx.store[it] }
        val v = s?.let(::waiting)
        pressed.drop()
        if (v != null) ctx.callOptimistic(ClimateTargets.withValue(s, v), "climate", "set_temperature", JSONObject().put("entity_id", s.entityId).put("temperature", v))
    }

    private fun sendRange() {
        val s = eid?.let { ctx.store[it] }
        val range = s?.let(::waitingRange)
        pressedLow.drop()
        pressedHigh.drop()
        if (range != null) ctx.callOptimistic(ClimateTargets.withRange(s, range.first, range.second), "climate", "set_temperature", ClimateTargets.rangeData(s.entityId, range.first, range.second))
    }

    override fun onDetachedFromWindow() {
        // Mushroom's timer outlives its card: what was pressed is still sent.
        for (p in arrayOf(pressed, pressedLow, pressedHigh)) p.flush()
        super.onDetachedFromWindow()
    }

    /** Mushroom's `round(value + step, precision)`, in the step's decimals: 20.3 and a step of 0.5 are 20.8. */
    private fun plus(v: Double, delta: Double): Double {
        val shift = Math.pow(10.0, ClimateTargets.decimalsOf(delta).toDouble())
        return Math.round((v + delta) * shift) / shift
    }

    private fun step(dir: Int) {
        val s = eid?.let { ctx.store[it] } ?: return
        heed(s)
        val cur = waiting(s) ?: (s.attributes["temperature"] as? Number)?.toDouble() ?: return
        if (!cur.isFinite() || s.state == "unavailable") return
        val (min, max) = limitsOf(s)
        // HA's clamp, `Math.min(Math.max(value, min), max)`: a min above the max (an integration can report one) gives
        // the max, where coerceIn would throw from this click.
        val next = minOf(maxOf(plus(cur, dir * stepOf(s)), min), max)
        if (next.isFinite() && (next != cur || pressed.value != null)) pressed.press(next)
    }

    /**
     * One end of the range a step up or down. The end stays within the device's min and max and, as HA's climate service
     * requires, the low end never passes the high one.
     */
    private fun stepRange(handle: ClimateHandle, dir: Int) {
        val s = eid?.let { ctx.store[it] } ?: return
        val targets = ClimateTargets.of(s.attributes)
        // A single target wins: a range button left from before the state changed sends nothing.
        if (!targets.isRange || s.state == "unavailable") return
        heed(s)
        val (low, high) = waitingRange(s) ?: ((targets.low ?: return) to (targets.high ?: return))
        if (!low.isFinite() || !high.isFinite()) return
        val (min, max) = limitsOf(s)
        val end = if (handle == ClimateHandle.LOW) pressedLow else pressedHigh
        val cur = if (handle == ClimateHandle.LOW) low else high
        val next = ClimateTargets.bound(handle, plus(cur, dir * stepOf(s)), low, high, min, max)
        if (next != cur || end.value != null) end.press(next)
    }

    /**
     * `target_temp_step`, else HA's default for the home's unit system (a climate entity says no unit of its own, #3643):
     * 0.5 in °C, 1 in °F. HA reads `target_temp_step || default`, so 0 is no
     * step; a negative or endless one (no integration means it) takes the default too, never a NaN target.
     */
    private fun stepOf(s: EntityState): Double = (s.attributes["target_temp_step"] as? Number)?.toDouble()
        ?.takeIf { it.isFinite() && it > 0.0 }
        ?: if ("F" in ThermostatCardView.temperatureUnit(ctx)) 1.0 else 0.5

    /** `min_temp` and `max_temp`, either one open when it's missing or not a number. */
    private fun limitsOf(s: EntityState): Pair<Double, Double> =
        ((s.attributes["min_temp"] as? Number)?.toDouble()?.takeIf { !it.isNaN() } ?: Double.NEGATIVE_INFINITY) to
            ((s.attributes["max_temp"] as? Number)?.toDouble()?.takeIf { !it.isNaN() } ?: Double.POSITIVE_INFINITY)

    /** Mushroom's `_controls`: the temperature with a target to show, the modes the entity has and the card lists. */
    private fun controlsFor(s: EntityState?): List<String> {
        if (s == null) return emptyList()
        val out = ArrayList<String>(2)
        // A target to show, read as the control reads it (a range needs its feature bit).
        val target = ClimateTargets.of(s.attributes).let { it.value != null || it.isRange }
        if (target && config.raw.optBoolean("show_temperature_control")) out += "temperature_control"
        if (modesOf(s).isNotEmpty()) out += "hvac_mode_control"
        return out
    }

    private fun modesOf(s: EntityState): List<String> =
        (s.attributes["hvac_modes"] as? List<*>)?.map { it.toString() }.orEmpty()
            .filter { it in configModes }.sortedBy { MODE_ORDER.indexOf(it).let { i -> if (i < 0) 99 else i } }

    override fun render(s: EntityState?) {
        val state = s?.state.orEmpty()
        val color = modeColors[state] ?: off
        val icon = MdiIcons.resolveIconName(null, s).takeIf { s != null } ?: "mdi:thermostat"
        if (s != null && !s.isUnavailable) setShape(icon, color, true) else setShapeDisabled(icon)
        val action = s?.attributes?.get("hvac_action") as? String
        val badgeIcon = action?.takeIf { it != "off" && s?.isUnavailable == false }?.let { ACTION_ICONS[it] }
        setBadge(badgeIcon, actionColors[action] ?: off)
        // HA's label for the mode ("Heat"), not the action.
        // climate-card.ts: `formatEntityState(stateObj)`, whose "Unavailable" and "Unknown" are the frontend's own words.
        val line = StringBuilder(s?.let { if (it.isUnavailable) it.formattedState() else dev.glassworks.engine.vitro.data.HaDisplay.stateLabel(it) ?: it.state.replace('_', ' ').replaceFirstChar { c -> c.titlecase(Locale.ROOT) } } ?: "…")
        // Both readings as `formatEntityAttributeValue` writes them, in the home's units.
        for (reading in READINGS) {
            val v = s?.attributes?.get(reading) ?: continue
            line.append(MUSH_SEPARATOR).append(HaStateDisplay.attributeValue(s, reading, v, ctx.haConfig()))
        }
        setSecondary(line.toString())

        val available = controlsFor(s)
        if (activeControl !in available) activeControl = available.firstOrNull()
        // Mushroom: the single target when there is one, else the range.
        val targets = s?.let { ClimateTargets.of(it.attributes) }
        val range = targets?.isRange == true
        heed(s)
        tempControl.visibility = if (activeControl == "temperature_control" && !range) VISIBLE else GONE
        rangeControl.visibility = if (activeControl == "temperature_control" && range) VISIBLE else GONE
        modeRow.visibility = if (activeControl == "hvac_mode_control") VISIBLE else GONE
        switchButtons.forEach { (c, b) -> b.visibility = if (available.size > 1 && c != activeControl && c in available) VISIBLE else GONE }
        if (s != null) {
            val target = (s.attributes["temperature"] as? Number)?.toDouble()
            // `formatOptions`: whole degrees with a step of 1 alone.
            val decimals = if (stepOf(s) == 1.0) 0 else 1
            fun show(view: TextView, by: Pressed, waiting: Double?, reported: Double?) {
                view.text = (waiting.takeIf { by.value != null } ?: reported)?.let { HaDisplay.formatFixed(it, decimals) } ?: "–"
                view.alpha = if (by.value == null) 1f else 0.5f
            }
            val ends = waitingRange(s)
            // climate-temperature-control.ts: `.disabled=${!isAvailable(this.entity)}`, an unknown thermostat stays usable.
            val usable = s.state != "unavailable"
            inputs.forEach { it(usable) }
            show(tempValue, pressed, waiting(s), target)
            show(lowValue, pressedLow, ends?.first, targets?.low)
            show(highValue, pressedHigh, ends?.second, targets?.high)
            val modes = modesOf(s)
            if (modeButtons.keys.toList() != modes) {
                modeRow.removeAllViews()
                modeButtons.clear()
                modes.forEach { m ->
                    val b = mushroomButton(MODE_ICONS[m] ?: "mdi:thermostat", m) { call("climate", "set_hvac_mode") { it.put("hvac_mode", m) } }
                    // Mushroom's mode buttons pick one mode: radios, checked on the current one.
                    dev.glassworks.engine.vitro.ui.VitroAccess.role(b, dev.glassworks.engine.vitro.ui.A11yRole.RADIO) { eid?.let { ctx.store[it] }?.state == m }
                    modeButtons[m] = b
                    addCell(modeRow, b)
                }
            }
            // The current mode: its icon in the mode's color, the button washed with it at 20% (off: grey). An unavailable
            // thermostat's are all disabled (climate-hvac-modes-control.ts: `.disabled=${!isAvailable(this.entity)}`).
            modeButtons.forEach { (m, b) ->
                val mc = if (m == "off") offButton else modeColors[m] ?: off
                val current = m == state
                val ink = if (!usable) mushroomDisabled else if (current) mc else ctx.theme.primaryTextColor
                b.isEnabled = usable
                (b.getChildAt(0) as? MdiIconView)?.setIcon(MODE_ICONS[m] ?: "mdi:thermostat", ink)
                (b.background as? GradientDrawable)?.setColor(CardSurface.withAlpha(ink, if (current || !usable) 0.2f else 0.05f))
            }
        }
        controls.visibility = if (available.isEmpty()) GONE else VISIBLE
        if (available.isNotEmpty()) collapseWhen(s != null && !mushroomActive(s))
    }

    // mushroom-input-number `.value` sets no `font-size` of its own (Mushroom 5.3.0), so it inherits `ha-card`'s.
    override fun onCardModApplied(mod: dev.glassworks.engine.vitro.theme.CardModStyle) {
        val sp = ctx.scaledSp(mod.fontSizeSp ?: 14f)
        val face = dev.glassworks.engine.vitro.ui.VitroFonts.typeface(ctx.context, 700, sp)
        for (v in arrayOf(tempValue, lowValue, highValue)) {
            v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, sp)
            v.cssTypeface = face
        }
    }

    private companion object {
        val MODE_ORDER = listOf("auto", "heat_cool", "heat", "cool", "dry", "fan_only", "off")
        val MODE_ICONS = mapOf(
            "auto" to "mdi:thermostat-auto", "cool" to "mdi:snowflake", "dry" to "mdi:water-percent", "fan_only" to "mdi:fan",
            "heat" to "mdi:fire", "heat_cool" to "mdi:sun-snowflake-variant", "off" to "mdi:power",
        )
        val ACTION_ICONS = mapOf("cooling" to "mdi:snowflake", "drying" to "mdi:water-percent", "heating" to "mdi:fire", "idle" to "mdi:clock-outline")
        val CONTROL_ICONS = mapOf("temperature_control" to "mdi:thermometer", "hvac_mode_control" to "mdi:thermostat")
        val READINGS = arrayOf("current_temperature", "current_humidity")
    }
}

// ---------------------------------------------------------------------------------------------------------------
// custom:mushroom-select-card
// ---------------------------------------------------------------------------------------------------------------

internal object MushroomClimateCardSpec : CardSpec(
    type = "custom:mushroom-climate-card",
    build = { MushroomClimateCardView(ctx, card) },
    masonry = MushroomBaseSizes.MASONRY,
    gridMinimums = MushroomBaseSizes.GRID_MINIMUMS,
    gridDefaults = MushroomBaseSizes.GRID_DEFAULTS,
    emptyWithoutEntity = true,
)
