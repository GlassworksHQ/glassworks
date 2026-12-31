/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.KeyedText
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.platform.Platform
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/** `ha-control-circular-slider`'s modes: from the start, to the end, or the whole ring. */
internal enum class SliderMode { START, END, FULL }

/**
 * The thermostat's 270° dial (`ha-control-circular-slider` as `ha-state-control-climate-temperature` drives it).
 *
 * With one target: a 14 dp track from 135°, a soft fill up to the lower of current and target, a solid bridge between
 * them with a dot at the current temperature and a white thumb at the target. Dragging along the ring moves the
 * target in `target_temp_step` steps and commits it on release.
 *
 * With a heat/cool range (`bind` with `low` and `high` and no target): two thumbs, the low one in the heat color and the
 * high one in the cool color, each with HA's half-strength arc to its end of the ring and a solid one to the current
 * temperature when the room is past it. A finger moves the nearer thumb, never past the other one; the two targets
 * in the centre pick which one the − and + buttons move ([selected]). Off, the arcs go and the thumbs turn grey.
 *
 * With [showCurrentInDial] off (the More-Info sheet, which prints the current temperature above the dial) the
 * thermometer row in the centre is left out.
 *
 * TalkBack reads it as HA's page does: one slider for a single target, or two (lower and upper target temperature) for
 * a range, each with its value and the scroll actions; keys move the selected target (arrows one step, page keys a
 * tenth, Home and End to the ends) and commit on release, and Enter switches between the two ends of a range.
 */
internal class ThermostatDialView(
    private val ctx: VitroCardContext,
    unit: String,
    private val showCurrentInDial: Boolean = true,
    private val humidifierDialog: Boolean = false,
) : View(ctx.context), DragControl {
    private val dp = ctx.dp
    /** ha-control-circular-slider: a 24 / 320 ring at radius 145 / 320 of the dial's size. */
    private var strokeW = 14f * dp
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeW
        strokeCap = Paint.Cap.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply { style = Paint.Style.FILL }
    private var colors = DialColors(ctx)
    /** The texts in the dial's middle ([DialInfo]). */
    private val info = DialInfo(ctx, unit, showCurrentInDial, object : DialReadings {
        override val ink get() = colors.ink
        override val target get() = this@ThermostatDialView.target ?: readOnlyTarget
        override val low get() = this@ThermostatDialView.low
        override val high get() = this@ThermostatDialView.high
        override val step get() = this@ThermostatDialView.step
        override val selected get() = this@ThermostatDialView.selected
        override val stateLabel get() = this@ThermostatDialView.stateLabel
        override val waterHeater get() = this@ThermostatDialView.waterHeater
        override val humidifier get() = this@ThermostatDialView.humidifier
        override val climateHumidity get() = humidifier && !showCurrentInDial && !humidifierDialog
        override val rtl get() = pageRtl(this@ThermostatDialView)
    })

    private val labelMemo = KeyedText()
    private val pt = FloatArray(2)

    private val oval = RectF()

    /**
     * A water heater's dial (`ha-state-control-water_heater-temperature`): the slider fills from the start in the
     * state's color, the label says "Target", the current temperature is "Currently …" with no icon, and with no target
     * the state is the label, not a big value.
     */
    var waterHeater = false

    /**
     * A humidifier's dial (`ha-state-control-humidifier-humidity`): the target in whole percents with the % under its
     * side, the current humidity after a water-percent icon, blue while on, the arc from the start (to the end for
     * a dehumidifier).
     */
    var humidifier = humidifierDialog

    /** A humidifier's `device_class`, or null: a climate's target humidity has none, and an entity needn't have one. */
    var deviceClass: String? = null

    /** HA's slider fills to the end. */
    private val dehumidifier get() = deviceClass == "dehumidifier"

    /**
     * `show_current_as_primary`: the reading is the big number and the target, or a range's two ends, the small line under
     * it. HA's water heater control has no such switch.
     */
    var currentAsPrimary = false

    private val showsCurrentFirst: Boolean get() = currentAsPrimary && !waterHeater

    /**
     * The label over the target in HA's own words, when the caller has them (More Info's climate controls, #1906): it
     * replaces the dial's own ([labelText]).
     */
    var label: String? = null
        set(value) {
            if (field != value) {
                field = value
                // TalkBack reads the label as the ring draws it (HeyDeer on #1917).
                describe()
                invalidate()
            }
        }

    /**
     * HA's label over the target: the HVAC action while it runs (anything but `off`), else the state as HA names it
     * ("Heat/Cool"), else the mode.
     */
    private fun labelText() = label ?: if (showsCurrentFirst) currentFirstLabel() else labelMemo.of(action, mode) {
        val a = action
        when {
            waterHeater -> if (target != null) HaText.ui("ui.card.water_heater.target") else stateLabel
            // The humidifier's label: the action while there is one (off aside), else the state beside a target.
            humidifier -> when {
                mode == "unavailable" -> stateLabel
                a != null && a != "off" -> humanize(a)
                target != null -> stateLabel
                else -> ""
            }
            a != null && a != "off" -> humanize(a)
            stateLabel.isNotEmpty() -> stateLabel
            else -> humanize(a ?: mode)
        }
    }

    /** [labelText] with [currentAsPrimary]: the running action, else the state beside a reading. */
    private fun currentFirstLabel(): String {
        val a = action?.takeIf { it != "off" } ?: return if (current == null) "" else stateLabel.ifEmpty { humanize(mode) }
        return humanize(a)
    }

    private fun humanize(s: String) = s.replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }

    /**
     * The texts the dial draws, in order, as its content description: what HA's page has as text (the state or the
     * action, the target or the two ends of the range, the current temperature), so TalkBack reads them and the
     * parity harness finds them.
     */
    private fun describe() {
        val cur = current
        val t = target ?: readOnlyTarget
        val parts = ArrayList<String>(5)
        val lo = low
        val hi = high
        if (showsCurrentFirst) {
            val unavailable = mode == "unavailable"
            (if (unavailable) stateLabel else labelText()).let { if (it.isNotEmpty()) parts += it }
            if (cur != null) parts += info.bigCurrentText(cur) else if (!unavailable) parts += stateLabel
            if (t != null) parts += info.smallTargetText(t)
            else if (lo != null && hi != null) parts += info.smallEndText(lo) + " \u00B7 " + info.smallEndText(hi)
        } else if (t == null && lo != null && hi != null) {
            parts += labelText()
            parts += info.targetText(lo)
            parts += info.targetText(hi)
            if (cur != null && showCurrentInDial) parts += info.curText(cur)
        } else if (t == null) {
            if (humidifierDialog && mode != "unavailable") label?.takeIf { it.isNotEmpty() }?.let { parts += it }
            if (stateLabel.isNotEmpty()) parts += stateLabel
            if (cur != null && showCurrentInDial) parts += info.offCurText(cur)
        } else {
            parts += labelText()
            parts += info.targetText(t)
            if (cur != null && showCurrentInDial) parts += info.curText(cur)
        }
        val text = parts.joinToString(", ")
        if (contentDescription?.toString() != text) contentDescription = text
    }

    private var min = 7.0
    private var max = 35.0
    private var step = 0.5
    private var current: Double? = null
    private var target: Double? = null
    /** An unavailable humidifier may still report a target to print, without a thumb or a slider action. */
    private var readOnlyTarget: Double? = null
    var sliderDescription: ((Double) -> String)? = null

    /** The ends of a heat/cool range, as shown (a drag or a key moves them before HA hears about it). */
    private var low: Double? = null
    private var high: Double? = null

    /** The range Home Assistant last reported, kept during a drag so a cancelled one goes back to it. */
    private var boundLow: Double? = null
    private var boundHigh: Double? = null

    /** What − and + set and HA wasn't told yet. */
    private val steps = DialSteps(ctx.main, ctx.scope.pressWait(DialSteps.WAIT_MS)) { sendSteps() }

    /** The target as drawn on the ring; eases towards [target] when it changes from a nudge or from HA. */
    private var shownTarget: Double? = null
    private var targetAnimator: ValueAnimator? = null
    private var mode = "off"
    private var hvacModes: List<String> = emptyList()
    private var action: String? = null
    private var dragging = false
    private var glowKey = 0
    private var cx = 0f
    private var cy = 0f
    private var radius = 0f

    // HA's `<svg>` box in the parent's px, unsnapped ([setGeckoBox]); NaN: the view's own square, centered.
    private var svgSize = Float.NaN
    private var svgLeft = 0f
    private var svgTop = 0f

    /** The dial's size. */
    private var boxSize = 0f

    /** More Info's exact dial top minus its laid-out top, in px. Cards already supply the fraction in [setGeckoBox]. */
    var numberTopOffset: Float
        get() = info.numberTopOffset
        set(value) {
            if (info.numberTopOffset == value) return
            info.numberTopOffset = value
            invalidate()
        }

    /**
     * Lays the dial out as HA's card does ([GeckoDialBox]): a [size] px dial whose box starts at ([left], [top]) in
     * the parent, at a fraction if HA's layout puts it there. The texts sit in that box; the ring is drawn from its
     * origin rounded to a device px, as GeckoView draws an `<svg>`. The view keeps its own whole-px bounds.
     */
    fun setGeckoBox(size: Float, left: Float, top: Float) {
        if (size == svgSize && left == svgLeft && top == svgTop) return
        svgSize = size
        svgLeft = left
        svgTop = top
        updateGeometry()
        invalidate()
    }

    private fun updateGeometry() {
        val ringLeft: Float
        val ringTop: Float
        val boxLeft: Float
        val boxTop: Float
        if (svgSize.isNaN()) {
            boxSize = minOf(width, height).toFloat()
            boxLeft = (width - boxSize) / 2f
            boxTop = (height - boxSize) / 2f
            ringLeft = boxLeft
            ringTop = boxTop
        } else {
            // The parent sits on whole px, so rounding in its coordinates rounds on the screen's.
            boxSize = svgSize
            boxLeft = svgLeft - left
            boxTop = svgTop - top
            ringLeft = GeckoDialBox.snap(svgLeft) - left
            ringTop = GeckoDialBox.snap(svgTop) - top
        }
        cx = ringLeft + boxSize / 2f
        cy = ringTop + boxSize / 2f
        info.place(boxSize, boxTop, boxLeft + boxSize / 2f)
        strokeW = boxSize * 24f / 320f
        arcPaint.strokeWidth = strokeW
        radius = (boxSize * 145f / 320f).coerceAtLeast(10f)
        glowKey = 0
    }

    /** The thumb a finger or a key is moving now (HA's `_activeSlider`). */
    private var activeHandle: ClimateHandle? = null
    private val pushRange get() = HaRelease.has(HaChange.CLIMATE_RANGE_PUSH, ctx.haConfig())
    private var peerBeforeMove = 0.0

    /** The range target a press on the centre started on: it selects that end when the press ends on it. */
    private var pressedNumber: ClimateHandle? = null

    /** A key moved a target: its release commits it, as HA's `keyup` does. */
    private var keyPending = false

    /** The key whose release ends the edit, and the end of a range it moves. */
    private var keyCodePending = 0
    private var keyHandle = ClimateHandle.LOW

    /** The value the last key asked for, unclipped by the other end as shown (End on the low end: the maximum). */
    private var keyProposal = 0.0

    /** The virtual node (a range end) TalkBack's focus is on, or [NO_NODE]. */
    private var a11yFocused = NO_NODE

    /**
     * The end of a range the − and + buttons and the keys move: HA's `_selectTargetTemperature`. The low end first;
     * a press on a target in the centre, or dragging a thumb, selects it.
     */
    var selected = ClimateHandle.LOW
        private set

    var onCommit: (Double) -> Unit = {}

    /** Binds the entity as the store has it now, before presses are sent: a card in a hidden view hears of no change ([sendSteps]). */
    var refresh: () -> Unit = {}

    /**
     * A range was set: the end that moved (null: both), and the low and high ends as the dial proposes them. The card finishes it
     * against the entity's current state ([ClimateTargets.rangeToSend]) and sends both ends together, as HA's
     * `set_temperature` takes them.
     */
    var onRangeCommit: (ClimateHandle?, Double, Double) -> Unit = { _, _, _ -> }

    /** The selected end changed (the card colors its − and + after it). */
    var onSelect: (ClimateHandle) -> Unit = {}

    /** The target Home Assistant last reported, kept during a drag so a cancelled one goes back to it. */
    private var boundTarget: Double? = null
    private var validLimits = true

    /** The state as HA shows it big when there's no target ("Off"). */
    private var stateLabel = ""

    /** Whether the dial shows a heat/cool range: two thumbs and no single target. */
    val isRange: Boolean get() = target == null && low != null && high != null

    /** HA's `stateActive`: off (or unavailable) greys the range out and hides its arcs. */
    val isActive: Boolean get() = mode !in IDLE_MODES

    init {
        isFocusable = true
    }

    fun bind(
        min: Double,
        max: Double,
        step: Double,
        current: Double?,
        target: Double?,
        mode: String,
        action: String?,
        stateLabel: String = "",
        low: Double? = null,
        high: Double? = null,
        hvacModes: List<String> = emptyList(),
        readOnlyTarget: Double? = null,
    ) {
        this.readOnlyTarget = readOnlyTarget
        val wasRange = isRange
        this.hvacModes = hvacModes
        this.stateLabel = stateLabel
        validLimits = max > min
        this.min = min
        this.max = if (validLimits) max else min + 1.0
        if (step != this.step) {
            info.stepChanged()
        }
        this.step = step
        this.current = current
        boundTarget = target
        boundLow = low
        boundHigh = high
        // No target any more (turned off, say): a single target's key edit has nothing to set, so it's dropped now, not
        // sent by a release that comes after the target is back.
        val single = steps.target != null
        val unavailable = mode == "unavailable"
        val lostSingle = target == null
        val lostRange = target != null || low == null || high == null
        // Turned off, it drops what waits: some devices start heating on a new target. HA's timer would still send it.
        if (mode == "off" && this.mode != "off") steps.clear()
        if (unavailable || single && lostSingle || !single && lostRange) steps.clear()
        this.mode = mode
        this.action = action
        val cancelDrag = unavailable || ((finger.down || dragging) && if (activeHandle != null || wasRange) lostRange else lostSingle)
        val cancelKey = unavailable || (keyPending && if (wasRange) lostRange else lostSingle)
        if (unavailable) pressedNumber = null
        if (cancelDrag) finger.stop()
        if (cancelKey && keyPending) dropEdit()
        if (!dragging && !keyPending) showTargets()
        describe()
        if (wasRange != isRange) {
            // The virtual sliders went (or came): no stale accessibility focus or hover on them.
            a11yFocused = NO_NODE
            hovered = NO_NODE
            notifyA11y()
        }
        invalidate()
    }

    /** A value chosen in one temperature unit cannot be reused in another. */
    fun changeUnit(unit: String) {
        clearControl()
        info.unit = unit
    }

    internal var currentVersion: () -> Long = { 0L }
    private var stepsVersion = 0L
    private var gestureVersion = 0L

    /** Drops queued +/- steps and ends any active drag or key edit, restoring HA's last bound targets. */
    fun cancelEdits() {
        val hadSteps = steps.waiting
        steps.clear()
        pressedNumber = null
        val hadTouch = finger.down || dragging
        finger.stop()
        if (keyPending) dropEdit()
        else if (hadSteps && !hadTouch) {
            showTargets()
            describe()
            invalidate()
        }
    }

    /** Drops queued +/- steps — and on removal or unavailability, any active drag or key edit — older than a superseded transition. */
    fun cancelEditsBefore(seenVersion: Long, liveVersion: Long, removed: Boolean, endGesture: Boolean = false) {
        fun stale(edit: Long) = if (removed) edit != liveVersion else seenVersion == 0L || edit < seenVersion
        var changed = false
        if (steps.waiting && stale(stepsVersion)) {
            steps.clear()
            changed = true
        }
        if (endGesture && (finger.down || dragging || keyPending || pressedNumber != null) && stale(gestureVersion)) {
            pressedNumber = null
            finger.stop()
            if (keyPending) dropEdit()
            changed = true
        }
        if (changed && !dragging && !keyPending) {
            showTargets()
            describe()
            invalidate()
        }
    }

    /** A missing entity must not leave an edit behind for its replacement. */
    fun clearControl() {
        steps.clear()
        finger.stop()
        keyPending = false
        keyCodePending = 0
        pressedNumber = null
        bind(0.0, 1.0, 1.0, null, null, "unavailable", null)
    }

    /** A changed limit cannot turn a pending press into a different command on close. */
    fun discardOutOfRangeSteps() {
        val cleared = if (!validLimits) steps.waiting.also { if (it) steps.clear() } else steps.discardOutside(min, max)
        if (cleared && !dragging && !keyPending) {
            showTargets()
            describe()
            invalidate()
        }
    }

    /** The targets Home Assistant reported last, under the presses it wasn't told yet. */
    private fun showTargets() {
        setTarget((steps.target ?: boundTarget)?.let { if (steps.target == null) it else it.coerceIn(min, max) })
        // An end that waits gives way to the device's limits, and before 2027.1 to one Home Assistant moved past it. The other one
        // shows as it's sent with it, within the limits too: a device can report one outside them.
        fun other(end: Double?) = if (steps.waiting) end?.coerceIn(min, max) else end
        val (lo, hi) = steps.ends(boundLow, boundHigh, pushRange)
        val high = hi?.let { maxOf(it, lo ?: boundLow ?: it).coerceIn(min, max) } ?: other(boundHigh)
        this.high = high
        low = lo?.let { minOf(it.coerceIn(min, max), high ?: it) } ?: other(boundLow)
    }

    /**
     * One `target_temp_step` up ([sign] > 0) or down, shown at once and sent a second after the last one ([DialSteps]):
     * the single target, or the selected end of a range.
     */
    fun nudge(sign: Int) {
        if (isRange) {
            val (lo, hi) = ClimateTargets.stepped(selected, sign * step, low ?: return, high ?: return, min, max, pushRange)
            if (lo == low && hi == high) return
            val isLow = selected == ClimateHandle.LOW
            steps.press(selected, if (isLow) lo else hi, (if (isLow) boundHigh else boundLow).takeIf { lo != low && hi != high })
            low = lo
            high = hi
            stepsVersion = currentVersion()
            if (dragging || keyPending) steps.hold() else showTargets()
            afterRangeMove()
            return
        }
        val t = target ?: return
        // HA's _handleButton: the target plus a step, kept within the limits (not snapped to a grid).
        val next = ClimateTargets.plus(t, sign * step).coerceIn(min, max)
        if (next == t) return
        steps.press(null, next)
        stepsVersion = currentVersion()
        if (dragging || keyPending) steps.hold()
        showTarget(next)
    }

    /** The second after the last press is up, or the dial goes away: one call for all of them. */
    private fun sendSteps() {
        if (steps.waiting) refresh()
        val single = steps.target?.coerceIn(min, max)
        val (lo, hi) = steps.ends(boundLow, boundHigh, pushRange)
        steps.clear()
        if (single != null) {
            // Also what Home Assistant says already: it may not have caught up with the call before this one.
            onCommit(single)
        } else if (lo != null || hi != null) {
            commitEnds(lo, hi)
        }
    }

    /** Sends a single target at once (a button, TalkBack); a key edit under way is replaced by it. False if unchanged. */
    private fun commitTarget(next: Double): Boolean {
        val t = target ?: return false
        if (next == t) return false
        keyPending = false
        keyCodePending = 0
        steps.clear()
        showTarget(next)
        onCommit(next)
        return true
    }

    private fun showTarget(next: Double) {
        setTarget(next)
        describe()
        invalidate()
        VitroAccess.valueChanged(this)
    }

    /** Picks the end of a range the − and + buttons move. */
    fun select(handle: ClimateHandle) {
        if (selected == handle) return
        selected = handle
        onSelect(handle)
        invalidate()
        if (isRange) sendVirtualEvent(nodeOf(handle), AccessibilityEvent.TYPE_VIEW_SELECTED)
    }

    private fun afterRangeMove() {
        describe()
        invalidate()
        sendVirtualEvent(nodeOf(selected), AccessibilityEvent.TYPE_VIEW_SELECTED)
    }

    /** Sets the target and eases the thumb there over 200 ms on screen; snaps before attach or from nothing. */
    private fun setTarget(value: Double?) {
        if (value == target && (targetAnimator != null || shownTarget == value)) return
        target = value
        targetAnimator?.cancel()
        targetAnimator = null
        val from = shownTarget
        if (value == null || from == null || !isAttachedToWindow) {
            shownTarget = value
            return
        }
        targetAnimator = HaMotion.run(this, TARGET_MS) { t ->
            shownTarget = from + (value - from) * t
            invalidate()
        }
    }

    /** The target from a finger on the ring: follows it exactly, with no easing. */
    private fun dragTarget(value: Double) {
        targetAnimator?.cancel()
        targetAnimator = null
        target = value
        shownTarget = value
        describe()
    }

    /** During the gesture the other thumb can return to its starting point. */
    private fun moveHandle(handle: ClimateHandle, value: Double, first: Boolean) {
        if (first) peerBeforeMove = (if (handle == ClimateHandle.LOW) high else low) ?: return
        val (lo, hi) = handle.move(value, peerBeforeMove, pushRange)
        low = lo
        high = hi
        describe()
    }

    /** Finish a dialog's pending press before its exit animation. Detach can happen much later. */
    fun finishEdits() {
        finger.stop()
        if (keyPending) dropEdit()
        // HA's timer outlives its card and dialog, so what was pressed is still sent.
        sendSteps()
    }

    override fun onDetachedFromWindow() {
        finishEdits()
        targetAnimator?.cancel()
        targetAnimator = null
        shownTarget = target
        super.onDetachedFromWindow()
    }

    private fun snap(v: Double): Double {
        // The device's own ends stay reachable: a 7.3 minimum on a 0.5 step is 7.3 at the ring's start, not 7.5.
        if (v <= min) return min
        if (v >= max) return max
        // ha-control-circular-slider's _steppedValue: whole steps from 0, not from the minimum.
        val snapped = Math.round(v / step) * step
        // Rounded to the step's decimals, then kept within the device's limits (a 30.25 maximum stays 30.25).
        return ClimateTargets.roundToStep(snapped, step).coerceIn(min, max)
    }

    private val modeColors = HashMap<String, Int?>()

    fun refreshColors() {
        colors = DialColors(ctx)
        modeColors.clear()
        invalidate()
    }

    /**
     * HA's `stateColorCss` for a mode (`--state-climate-<mode>-color`, a water heater's or humidifier's own), from the theme: the
     * slider's color for that mode. Null for none, and for a mode that isn't a running one ([isActive]).
     */
    private fun modeColor(m: String?): Int? {
        if (m == null || m in IDLE_MODES) return null
        return stateColor(m, active = true)
    }

    private fun stateColor(m: String, active: Boolean): Int? {
        val domain = if (humidifier) "humidifier" else if (waterHeater) "water_heater" else "climate"
        // A humidifier's device class, when it has one, comes first in HA's list of names.
        return modeColors.getOrPut("$domain $deviceClass $m") { HaStateColor.of(ctx, domain, deviceClass, m, active) }
    }

    /** A thumb's color while nothing runs: `--state-climate-off-color`, `--state-climate-inactive-color`, `--state-inactive-color`. */
    private fun idleColor(state: String): Int = stateColor(state, active = false) ?: ctx.theme.stateInactiveColor

    /** `--low-color` and `--high-color` while the thermostat is on, for the arcs and the buttons under the dial. */
    private fun rangeColor(handle: ClimateHandle): Int =
        modeColor(if (handle == ClimateHandle.LOW) "heat" else "cool") ?: ctx.theme.stateInactiveColor

    /**
     * HA's `--action-color`: the running action's mode color (`CLIMATE_HVAC_ACTION_TO_MODE`) while the thermostat is
     * on and the action is neither idle nor off. It colors the label, the current temperature and the glow.
     */
    private fun actionColor(): Int? {
        if (!isActive) return null
        if (humidifier) return if (action == "humidifying" || action == "drying") modeColor("on") else null
        return modeColor(when (action) {
            "heating", "preheating", "defrosting" -> "heat"
            "cooling" -> "cool"
            "drying" -> "dry"
            "fan" -> "fan_only"
            else -> null
        })
    }

    /** A range end's color: heat for the low end, cool for the high one, grey while the thermostat is off. */
    fun handleColor(handle: ClimateHandle): Int = if (isActive) rangeColor(handle) else colors.secondary

    private fun angleOf(v: Double): Float = 135f + 270f * ((v - min) / (max - min)).toFloat().coerceIn(0f, 1f)

    /**
     * Where HA's dashes put [v] on the ring: [angleOf] less [DASH_SHIFT_DEG]. `_strokeDashArc` offsets each dash by
     * `-(p·L − 0.5)`, so the current temperature's dot (a zero-length dash with round caps) and every colored arc
     * start half a unit of the 320-unit dial before their value (an arc's dash is cut at the ring's start). The
     * thumbs are circles rotated to the value, not dashes, and keep [angleOf].
     */
    private fun dashAngleOf(v: Double): Float = angleOf(v) - DASH_SHIFT_DEG

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateGeometry()
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        // A move without a resize moves HA's box in the view.
        if (!svgSize.isNaN()) updateGeometry()
    }

    /** One unit of the slider's 320-unit geometry, in px. */
    private val unit320: Float get() = boxSize / 320f

    /** `--disabled-color` at the slider background's 0.3 opacity: HA's track. */
    private fun trackColor(): Int = inkOpacity(colors.track, 0.3f)

    /** `--clear-background-color`, under each half-strength arc. */
    private fun clearColor(): Int = colors.clear

    /** The slider's mode (`SLIDER_MODES`): heat fills from the start, cool to the end, the rest the whole ring. */
    private fun sliderMode(): SliderMode {
        // The water heater's slider has no mode: ha-control-circular-slider fills from the start.
        if (waterHeater) return SliderMode.START
        if (humidifier) return if (dehumidifier) SliderMode.END else SliderMode.START
        val heatCool = hvacModes.filter { it == "heat" || it == "cool" || it == "heat_cool" }
        val m = if (heatCool.size == 1 && (mode == "off" || mode == "auto")) heatCool[0] else mode
        return when (m) {
            "heat" -> SliderMode.START
            "cool" -> SliderMode.END
            else -> SliderMode.FULL
        }
    }

    override fun onDraw(canvas: Canvas) {
        if (width <= 0 || height <= 0) return
        oval.set(cx - radius, cy - radius, cx + radius, cy + radius)
        val u = unit320
        arcPaint.strokeWidth = 24f * u
        arcPaint.color = trackColor()
        canvas.drawArc(oval, 135f, 270f, false, arcPaint)
        val cur = current
        // The current temperature on the track (`.current`): the text color at half strength, under the arcs.
        if (cur != null && cur != 0.0) {
            fill.color = inkOpacity(colors.primary, 0.5f)
            pointAt(dashAngleOf(cur))
            canvas.drawCircle(pt[0], pt[1], 4f * u, fill)
        }
        val unavailable = mode == "unavailable"
        val actionTint = actionColor()

        if (isRange && !unavailable) {
            drawRange(canvas, actionTint)
            return
        }

        val tgt = shownTarget ?: target
        // more-info-water_heater has a read-only full ring while active with no writable target.
        if (waterHeater && !showCurrentInDial && tgt == null && isActive) {
            modeColor(mode)?.let { color ->
                halfArc(canvas, min, max, color)
                if (cur != null && cur in min..max) onArcMarker(canvas, cur)
            }
        }
        if (tgt != null && !unavailable) {
            val color = modeColor(mode)
            if (isActive && color != null) {
                val sm = sliderMode()
                val limit = if (sm == SliderMode.END) max else min
                val c = cur ?: limit
                when (sm) {
                    SliderMode.FULL -> halfArc(canvas, min, max, color)
                    SliderMode.END -> halfArc(canvas, tgt, max, color)
                    SliderMode.START -> halfArc(canvas, min, tgt, color)
                }
                val showActive = when (sm) {
                    SliderMode.END -> tgt <= c
                    SliderMode.START -> c <= tgt
                    SliderMode.FULL -> false
                }
                if (showActive) {
                    if (sm == SliderMode.END) arc(canvas, tgt, c, color) else arc(canvas, c, tgt, color)
                }
                if (cur != null && cur in min..max && (showActive || sm == SliderMode.FULL)) onArcMarker(canvas, cur)
            }
            drawThumb(canvas, tgt, color ?: idleColor(mode), isFocused)
        }
        drawGlow(canvas, actionTint)

        if (showsCurrentFirst) {
            drawCurrentFirst(canvas, actionTint)
            return
        }
        if (target == null || unavailable) {
            if (unavailable || stateLabel.isEmpty() || waterHeater) {
                // HA's third control with the entity unavailable (or a water heater with no target): the state as the
                // label (grey while unavailable), no big value.
                val labelColor = if (unavailable) colors.secondary else colors.ink
                info.draw(canvas, stateLabel, labelColor, DialInfo.Primary.SINGLE.takeIf { readOnlyTarget != null }, cur, colors.ink)
                return
            }
            // ha-state-control-climate-temperature with no target: an empty label, the state (`.primary-state`, 36 px at
            // every size) and the current temperature, in the info's column as any other.
            val actionLabel = if (humidifierDialog) label.orEmpty() else ""
            info.draw(canvas, actionLabel, actionTint ?: colors.ink, DialInfo.Primary.STATE, cur, colors.ink)
            return
        }
        val tint = actionTint ?: colors.ink
        info.draw(canvas, labelText(), tint, DialInfo.Primary.SINGLE, cur, tint)
    }

    /** The dial's middle with [currentAsPrimary]: HA's `_renderLabel`, `_renderPrimary` and `_renderSecondary`. */
    private fun drawCurrentFirst(canvas: Canvas, actionTint: Int?) {
        val cur = current
        val small = if (target != null) DialInfo.Small.TARGET else if (isRange) DialInfo.Small.RANGE else DialInfo.Small.NONE
        val primary = if (cur != null) DialInfo.Primary.CURRENT else DialInfo.Primary.STATE.takeIf { mode != "unavailable" }
        val tint = actionTint ?: colors.ink
        if (mode == "unavailable") info.draw(canvas, stateLabel, colors.secondary, primary, cur, tint, small)
        else info.draw(canvas, labelText(), tint, primary, cur, tint, small)
    }

    /** HA's radial glow in the running action's color (the slider's `::after`, 120 % of it, at 0.15), over the arcs. */
    private fun drawGlow(canvas: Canvas, tint: Int?) {
        val r = 0.6f * boxSize
        // A dial with no room (a card narrower than its 16 px of margin: GeckoDialBox.size is 0) has no glow, and a
        // RadialGradient of radius 0 throws.
        if (tint == null || Color.alpha(tint) == 0 || !(r > 0f)) return
        if (glowKey != tint) {
            glowKey = tint
            glowPaint.shader = RadialGradient(cx, cy, r, inkOpacity(tint, 0.15f), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, r, glowPaint)
    }

    /** The current temperature on a colored arc (`.arc-current`): the clear background at half strength. */
    private fun onArcMarker(canvas: Canvas, cur: Double) {
        fill.color = inkOpacity(clearColor(), 0.5f)
        pointAt(dashAngleOf(cur))
        canvas.drawCircle(pt[0], pt[1], 4f * unit320, fill)
    }

    /** HA's half-strength arc (`.arc-clear` under `.arc-colored` at 0.5) from [from] to [to]. */
    private fun halfArc(canvas: Canvas, from: Double, to: Double, color: Int) {
        arc(canvas, from, to, clearColor())
        arc(canvas, from, to, inkOpacity(color, 0.5f))
    }

    /**
     * A thumb at [value]: HA's `.target-border` (24 units, in [color]) under `.target` (18 units, white), ringed while it
     * has the keyboard's focus.
     */
    private fun drawThumb(canvas: Canvas, value: Double, color: Int, focused: Boolean) {
        pointAt(angleOf(value))
        val x = pt[0]
        val y = pt[1]
        val u = unit320
        if (focused) {
            // :focus-visible: HA widens the thumb's stroke; a ring in the text color reads the same on a panel.
            ring.color = colors.primary
            ring.strokeWidth = 2f * dp
            canvas.drawCircle(x, y, 14f * u + dp, ring)
        }
        fill.color = color
        canvas.drawCircle(x, y, 12f * u, fill)
        fill.color = Color.WHITE
        canvas.drawCircle(x, y, 9f * u, fill)
    }

    /** The ring's arc from [from] to [to] in [color] (nothing when it's empty). */
    private fun arc(canvas: Canvas, from: Double, to: Double, color: Int) {
        val a = maxOf(dashAngleOf(from), 135f)
        val b = dashAngleOf(to)
        if (b <= a) return
        arcPaint.color = color
        canvas.drawArc(oval, a, b - a, false, arcPaint)
    }

    /**
     * The dual slider (`ha-control-circular-slider dual`): the low end's arc from the ring's start ("start" mode) and the
     * high end's to its end ("end"), each at half strength, with a solid one to the current temperature while the room
     * is below the low target or above the high one (with no current temperature, the whole of each). Off, the arcs go
     * and the thumbs turn grey. In the centre, HA's label and the two targets, the one not selected at 70 %.
     */
    private fun drawRange(canvas: Canvas, actionTint: Int?) {
        val lo = low ?: return
        val hi = high ?: return
        val cur = current
        if (isActive) {
            val lowColor = rangeColor(ClimateHandle.LOW)
            val highColor = rangeColor(ClimateHandle.HIGH)
            halfArc(canvas, min, lo, lowColor)
            val cLow = cur ?: min
            if (cLow <= lo) {
                arc(canvas, cLow, lo, lowColor)
                if (cur != null && cur in min..max) onArcMarker(canvas, cur)
            }
            halfArc(canvas, hi, max, highColor)
            val cHigh = cur ?: max
            if (hi <= cHigh) {
                arc(canvas, hi, cHigh, highColor)
                if (cur != null && cur in min..max) onArcMarker(canvas, cur)
            }
        }
        // `--low-color` and `--high-color`: both the off state's color while the thermostat is off.
        val off = idleColor("off")
        drawThumb(canvas, lo, if (isActive) handleColor(ClimateHandle.LOW) else off, isFocused && selected == ClimateHandle.LOW)
        drawThumb(canvas, hi, if (isActive) handleColor(ClimateHandle.HIGH) else off, isFocused && selected == ClimateHandle.HIGH)
        drawGlow(canvas, actionTint)
        if (showsCurrentFirst) return drawCurrentFirst(canvas, actionTint)
        val tint = actionTint ?: colors.ink
        info.draw(canvas, labelText(), tint, DialInfo.Primary.RANGE, cur, tint)
    }

    /** The point on the ring at [angleDeg], into [pt]. */
    private fun pointAt(angleDeg: Float) {
        val rad = Math.toRadians(angleDeg.toDouble())
        pt[0] = (cx + radius * cos(rad)).toFloat()
        pt[1] = (cy + radius * sin(rad)).toFloat()
    }

    /** The value under a point on the ring, before snapping to a step. */
    private fun rawValueAt(x: Float, y: Float): Double {
        var deg = Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble()))
        if (deg < 0) deg += 360.0
        var rel = (deg - 135.0 + 360.0) % 360.0
        // In the bottom opening, snap to the nearer end.
        if (rel > 270.0) rel = if (rel > 315.0) 0.0 else 270.0
        return min + rel / 270.0 * (max - min)
    }

    private fun valueAt(x: Float, y: Float): Double = snap(rawValueAt(x, y))

    private fun onRing(x: Float, y: Float): Boolean {
        val d = hypot((x - cx).toDouble(), (y - cy).toDouble())
        return d >= radius - 32f * dp && d <= radius + 24f * dp
    }

    /** On the arc as drawn, its round ends included, or within [RING_SLOP_DP] of it. */
    private fun onDrawnRing(x: Float, y: Float): Boolean {
        val reach = strokeW / 2f + RING_SLOP_DP * dp
        // 0 to 270 along the arc, 270 to 360 in the opening under it.
        val along = (Math.toDegrees(atan2((y - cy).toDouble(), (x - cx).toDouble())) + 225.0) % 360.0
        if (along <= 270.0) return kotlin.math.abs(hypot(x - cx, y - cy) - radius) <= reach
        pointAt(if (along > 315.0) 135f else 45f)
        return hypot(x - pt[0], y - pt[1]) <= reach
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** On a card: only a thumb can be taken hold of, once the finger rests on it ([RingTouch]). More Info's whole ring turns at once. */
    var inCard = false
        set(value) { field = value; finger = ringTouch() }

    private var finger = ringTouch()
    private fun ringTouch() = RingTouch(this, dp, inCard, ::turn, ::drop, ::letGo)

    /** How far ([x], [y]) is from the middle of the nearest thumb as it's drawn, px. */
    private fun fromThumb(x: Float, y: Float): Float {
        fun from(v: Double?): Float {
            pointAt(angleOf(v ?: return Float.MAX_VALUE))
            return hypot(x - pt[0], y - pt[1])
        }
        return if (isRange) minOf(from(low), from(high)) else from(shownTarget ?: target)
    }

    /** The ring turns to ([x], [y]): the target, or the nearer end of a range as the finger takes hold. */
    private fun turn(x: Float, y: Float) {
        val first = !dragging
        if (first) {
            if (isRange) {
                activeHandle = ClimateHandle.nearest(rawValueAt(x, y), maxOf(low ?: min, min), minOf(high ?: max, max)).also(::select)
            } else if (target == null) return
            dragging = true
            steps.hold()
        }
        val handle = activeHandle
        if (handle != null) moveHandle(handle, valueAt(x, y), first) else dragTarget(valueAt(x, y))
        invalidate()
    }

    private fun drop(x: Float, y: Float) {
        turn(x, y)
        if (!dragging) return
        dragging = false
        val handle = activeHandle
        activeHandle = null
        if (mode == "unavailable") {
            dropEdit()
            return
        }
        // TalkBack reads what the drag left, as it does a SeekBar's.
        if (handle != null) {
            commitRange(handle, valueAt(x, y))
            sendVirtualEvent(nodeOf(handle), AccessibilityEvent.TYPE_VIEW_SELECTED)
            return
        }
        steps.clear()
        // HA reports a range now (the mode changed mid-drag): nothing is sent, its range shows.
        if (boundTarget == null) dropEdit() else target?.let(onCommit)
        VitroAccess.valueChanged(this)
    }

    /** Nothing was sent: back to everything Home Assistant reported last (a range, if it moved to one), not the preview. */
    private fun letGo() {
        activeHandle = null
        dragging = false
        dropEdit()
    }

    /** A press on a target in a range's centre selects it; one on the ring turns it ([finger]). */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (mode == "unavailable") return false
            // A range's numbers lie over the slider, as in HA: beside the ring as it's drawn, they win over a thumb's reach.
            pressedNumber = when {
                !isRange || onDrawnRing(event.x, event.y) -> null
                info.lowRect.contains(event.x, event.y) -> ClimateHandle.LOW
                info.highRect.contains(event.x, event.y) -> ClimateHandle.HIGH
                else -> null
            }
            if (pressedNumber != null) {
                gestureVersion = currentVersion()
                if (keyPending) dropEdit()
                return true
            }
            if (target == null && !isRange) return false
            val away = fromThumb(event.x, event.y)
            if (if (inCard) !RingTouch.holds(away, boxSize, dp) else !onRing(event.x, event.y)) return false
            if (keyPending) dropEdit()
            gestureVersion = currentVersion()
            finger.start(event, sets = !inCard || RingTouch.sets(away, boxSize))
            return true
        }
        val pressed = pressedNumber
        if (pressed == null) finger.on(event)
        else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            pressedNumber = null
            val rect = if (pressed == ClimateHandle.LOW) info.lowRect else info.highRect
            if (event.actionMasked == MotionEvent.ACTION_UP && rect.contains(event.x, event.y)) {
                select(pressed)
                performClick()
            }
        }
        return true
    }

    /**
     * A push edits both ends. Otherwise keep the latest reported value of an untouched end.
     * If HA no longer reports a range (the mode changed), drop the edit.
     */
    private fun commitRange(handle: ClimateHandle, proposed: Double, always: Boolean = true) {
        // HA pushes against the target it has now, which another panel may have moved since the gesture began. The store
        // can be ahead of the last bind.
        refresh()
        steps.ends(boundLow, boundHigh, pushRange) // Lets go of an end only pushed along that was moved since.
        val peer = if (handle == ClimateHandle.LOW) steps.high ?: boundHigh else steps.low ?: boundLow
        if (pushRange && peer != null && handle.crosses(proposed, peer)) {
            steps.clear()
            return commitEnds(proposed, proposed, always)
        }
        // The other end pressed for a moment ago goes with it.
        val lo = if (handle == ClimateHandle.LOW) minOf(proposed, steps.high ?: proposed) else steps.low
        val hi = if (handle == ClimateHandle.HIGH) maxOf(proposed, steps.low ?: proposed) else steps.high
        val sends = always || steps.waiting
        steps.clear()
        commitEnds(lo, hi, sends)
    }

    /** [commitRange] with the ends that moved: null for one that didn't. [always]: also when they're where they were. */
    private fun commitEnds(lo: Double?, hi: Double?, always: Boolean = true) {
        val bl = boundLow
        val bh = boundHigh
        if (low == null || high == null || bl == null || bh == null || boundTarget != null) {
            dropEdit()
            return
        }
        // The proposal is bounded here, against the latest reported other end, not the one shown when it started.
        val cl = if (lo == null) bl else ClimateTargets.bound(ClimateHandle.LOW, lo, bl, hi ?: bh, min, max)
        val ch = if (hi == null) bh else ClimateTargets.bound(ClimateHandle.HIGH, hi, cl, bh, min, max)
        low = cl
        high = ch
        describe()
        invalidate()
        // The card bounds the proposal against the entity's state as the store holds it now, which may be newer
        // than this bind: it gets the edited end unbounded, so a raised other end doesn't clip it.
        if (!always && cl == bl && ch == bh && (lo ?: cl) == cl && (hi ?: ch) == ch) return
        onRangeCommit(if (hi == null) ClimateHandle.LOW else if (lo == null) ClimateHandle.HIGH else null, lo ?: bl, hi ?: bh)
    }

    /** An edit nothing was sent for: back to what Home Assistant reported last, and to a press still to be sent. */
    private fun dropEdit() {
        keyPending = false
        keyCodePending = 0
        showTargets()
        steps.restart()
        describe()
        invalidate()
    }

    // Keyboard: HA's slider keys (A11Y_KEY_CODES), moving the single target or the selected end of a range.

    /** The value a key moves the target to, or null for a key the dial doesn't take. */
    private fun keyValue(keyCode: Int, from: Double): Double? {
        val tenth = maxOf(step, (max - min) / 10.0)
        // Left and right, as on Android's SeekBar: up and down stay free for moving between controls.
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> ClimateTargets.plus(from, step)
            KeyEvent.KEYCODE_DPAD_LEFT -> ClimateTargets.plus(from, -step)
            KeyEvent.KEYCODE_PAGE_UP -> from + tenth
            KeyEvent.KEYCODE_PAGE_DOWN -> from - tenth
            KeyEvent.KEYCODE_MOVE_HOME -> min
            KeyEvent.KEYCODE_MOVE_END -> max
            else -> null
        }
    }

    /** Arrow keys and Home/End stay within the device's limits without snapping; only Page Up and Page Down use the step grid. */
    private fun keyTarget(keyCode: Int, v: Double): Double = when (keyCode) {
        KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN -> snap(v)
        else -> v.coerceIn(min, max)
    }

    private fun isConfirmKey(keyCode: Int) =
        keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER || keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (mode == "unavailable" || finger.down || pressedNumber != null) return super.onKeyDown(keyCode, event)
        if (isRange) {
            if (isConfirmKey(keyCode)) {
                // Enter moves the − and + (and the arrow keys) to the other end of the range.
                select(if (selected == ClimateHandle.LOW) ClimateHandle.HIGH else ClimateHandle.LOW)
                return true
            }
            // A key already moving one end keeps moving it, whichever end Enter selected since.
            val handle = if (keyPending) keyHandle else selected
            val from = (if (handle == ClimateHandle.LOW) low else high) ?: return super.onKeyDown(keyCode, event)
            val next = keyValue(keyCode, from) ?: return super.onKeyDown(keyCode, event)
            val proposal = keyTarget(keyCode, next)
            moveHandle(handle, proposal, first = !keyPending)
            // At an end (or against the other thumb) a new press moves focus on, as SeekBar's does; the held key of an
            // edit under way stays with it.
            if ((if (handle == ClimateHandle.LOW) low else high) == from) {
                if (!keyPending || keyCode != keyCodePending) return super.onKeyDown(keyCode, event)
                // A repeat of the held key still asks for more: the release bounds that against the other end HA
                // reports by then, which may have moved out of the way.
                keyProposal = proposal
                return true
            }
            if (!keyPending) gestureVersion = currentVersion()
            keyPending = true
            steps.hold()
            keyHandle = handle
            keyCodePending = keyCode
            // What the key asked for, before the shown peer clipped it: the release bounds it against the latest one.
            keyProposal = proposal
            invalidate()
            sendVirtualEvent(nodeOf(handle), AccessibilityEvent.TYPE_VIEW_SELECTED)
            return true
        }
        val t = target ?: return super.onKeyDown(keyCode, event)
        val next = keyTarget(keyCode, keyValue(keyCode, t) ?: return super.onKeyDown(keyCode, event))
        if (next == t) return if (keyPending && keyCode == keyCodePending) true else super.onKeyDown(keyCode, event)
        dragTarget(next)
        if (!keyPending) gestureVersion = currentVersion()
        keyPending = true
        steps.hold()
        keyCodePending = keyCode
        invalidate()
        VitroAccess.valueChanged(this)
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        // Only the release of the key that made the edit ends it (not a Shift let go meanwhile).
        if (!keyPending || keyCode != keyCodePending) return super.onKeyUp(keyCode, event)
        // A cancelled release sends nothing.
        if (event.isCanceled) {
            dropEdit()
            return true
        }
        keyPending = false
        keyCodePending = 0
        if (low != null && high != null && target == null) {
            commitRange(keyHandle, keyProposal, always = false)
        } else if (boundTarget != null) {
            val pressed = steps.waiting
            steps.clear()
            // Within the limits HA reports now: they may have narrowed while the key was held.
            // The preview settles on what's allowed now even when nothing is sent (61 % held against a 60 % maximum
            // that HA also reports as the target: the dial reads 60 %, and no write goes).
            target?.coerceIn(min, max)?.let { v ->
                if (v != target) {
                    setTarget(v)
                    describe()
                    invalidate()
                }
                if (pressed || v != boundTarget) onCommit(v)
            }
        } else {
            dropEdit()
        }
        return true
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        // Focus left before the key came up: the edit is dropped, HA's target shows again.
        if (!gainFocus && keyPending) dropEdit()
        invalidate()
    }

    // Accessibility: one slider for a single target; for a range, two virtual sliders (HA's two `role="slider"`
    // arcs, named after the targets) that also act as the low / high selection buttons (`aria-pressed`).

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        val t = target
        if (isRange || t == null) return
        sliderDescription?.let { info.contentDescription = it(t) }
        info.className = SEEK_BAR
        info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, min.toFloat(), max.toFloat(), t.toFloat())
        if (t < max) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (t > min) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
        // The humidity control is AdjustableAccess's slider, as it was before it moved here: a value can be set.
        if (humidifier) VitroAccess.offerSetProgress(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val t = target
        if (!isRange && t != null) {
            when (action) {
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                    val sign = if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1
                    // A thermostat moves a step, as its − and + do. The humidity slider moves HA's tenth of the range
                    // (`_tenPercentStep`, as Page Up and Down do), as AdjustableAccess's sliders do.
                    if (!humidifier) nudge(sign)
                    else commitTarget(snap(t + sign * maxOf(step, (max - min) / 10.0)))
                    return true
                }
                android.R.id.accessibilityActionSetProgress -> if (humidifier && Platform.hasSetProgressAction) {
                    val p = arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN) ?: Float.NaN
                    return !p.isNaN() && commitTarget(snap(p.toDouble()))
                }
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    private val provider = object : AccessibilityNodeProvider() {
        override fun createAccessibilityNodeInfo(virtualViewId: Int): AccessibilityNodeInfo? {
            if (virtualViewId == AccessibilityNodeProvider.HOST_VIEW_ID) {
                val info = AccessibilityNodeInfo.obtain(this@ThermostatDialView)
                onInitializeAccessibilityNodeInfo(info)
                if (isRange) {
                    info.addChild(this@ThermostatDialView, LOW_NODE)
                    info.addChild(this@ThermostatDialView, HIGH_NODE)
                }
                return info
            }
            val handle = handleOf(virtualViewId) ?: return null
            if (!isRange) return null
            val value = (if (handle == ClimateHandle.LOW) low else high) ?: return null
            val info = AccessibilityNodeInfo.obtain(this@ThermostatDialView, virtualViewId)
            info.setParent(this@ThermostatDialView)
            info.packageName = context.packageName
            info.className = SEEK_BAR
            info.contentDescription = describeHandle(handle, value)
            info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT, min.toFloat(), max.toFloat(), value.toFloat(),
            )
            info.isEnabled = true
            info.isFocusable = true
            info.isClickable = true
            info.isSelected = selected == handle
            info.isVisibleToUser = true
            info.isAccessibilityFocused = a11yFocused == virtualViewId
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK)
            val lo = low ?: min
            val hi = high ?: max
            val ceiling = if (!pushRange && handle == ClimateHandle.LOW) minOf(max, hi) else max
            val floor = if (!pushRange && handle == ClimateHandle.HIGH) maxOf(min, lo) else min
            if (value < ceiling) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            if (value > floor) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            info.addAction(
                if (a11yFocused == virtualViewId) AccessibilityNodeInfo.AccessibilityAction.ACTION_CLEAR_ACCESSIBILITY_FOCUS
                else AccessibilityNodeInfo.AccessibilityAction.ACTION_ACCESSIBILITY_FOCUS,
            )
            val box = thumbBounds(value)
            info.setBoundsInParent(box)
            val loc = IntArray(2)
            getLocationOnScreen(loc)
            box.offset(loc[0], loc[1])
            info.setBoundsInScreen(box)
            return info
        }

        override fun performAction(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean {
            if (virtualViewId == AccessibilityNodeProvider.HOST_VIEW_ID) return this@ThermostatDialView.performAccessibilityAction(action, arguments)
            val handle = handleOf(virtualViewId) ?: return false
            if (!isRange) return false
            return when (action) {
                AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocused == virtualViewId) return false
                    a11yFocused = virtualViewId
                    invalidate()
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUSED)
                    true
                }
                AccessibilityNodeInfo.ACTION_CLEAR_ACCESSIBILITY_FOCUS -> {
                    if (a11yFocused != virtualViewId) return false
                    a11yFocused = NO_NODE
                    invalidate()
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_ACCESSIBILITY_FOCUS_CLEARED)
                    true
                }
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    select(handle)
                    sendVirtualEvent(virtualViewId, AccessibilityEvent.TYPE_VIEW_CLICKED)
                    true
                }
                AccessibilityNodeInfo.ACTION_SCROLL_FORWARD, AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> {
                    select(handle)
                    nudge(if (action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) 1 else -1)
                    true
                }
                else -> false
            }
        }

        override fun findFocus(focus: Int): AccessibilityNodeInfo? =
            if (focus == AccessibilityNodeInfo.FOCUS_ACCESSIBILITY && isRange && a11yFocused != NO_NODE) {
                createAccessibilityNodeInfo(a11yFocused)
            } else {
                null
            }
    }

    override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? = if (isRange) provider else null

    /** The thumb under a finger exploring the dial, so TalkBack hears it entered and left. */
    private var hovered = NO_NODE

    /** Touch exploration over a range: the thumb under the finger is the node TalkBack reads. */
    override fun dispatchHoverEvent(event: MotionEvent): Boolean {
        if (!isRange || !a11yOn()) return super.dispatchHoverEvent(event)
        val lo = low ?: return super.dispatchHoverEvent(event)
        val hi = high ?: return super.dispatchHoverEvent(event)
        val lowBox = thumbBounds(lo)
        val highBox = thumbBounds(hi)
        val x = event.x.toInt()
        val y = event.y.toInt()
        val inLow = lowBox.contains(x, y)
        val inHigh = highBox.contains(x, y)
        val node = when {
            event.actionMasked == MotionEvent.ACTION_HOVER_EXIT -> NO_NODE
            // Close thumbs' boxes overlap: the finger is on the nearer one.
            inLow && inHigh -> if (hypot((event.x - lowBox.exactCenterX()).toDouble(), (event.y - lowBox.exactCenterY()).toDouble()) <=
                hypot((event.x - highBox.exactCenterX()).toDouble(), (event.y - highBox.exactCenterY()).toDouble())) LOW_NODE else HIGH_NODE
            inLow || info.lowRect.contains(event.x, event.y) -> LOW_NODE
            inHigh || info.highRect.contains(event.x, event.y) -> HIGH_NODE
            else -> NO_NODE
        }
        if (node != hovered) {
            // Left one thumb (exit), reached another (enter), as ExploreByTouchHelper sends them.
            if (hovered != NO_NODE) sendVirtualEvent(hovered, AccessibilityEvent.TYPE_VIEW_HOVER_EXIT)
            hovered = node
            if (node != NO_NODE) sendVirtualEvent(node, AccessibilityEvent.TYPE_VIEW_HOVER_ENTER)
        }
        return if (node == NO_NODE) super.dispatchHoverEvent(event) else true
    }

    /** "Lower target temperature, 20.5 °C": HA's name for the target and its value. */
    private fun describeHandle(handle: ClimateHandle, value: Double): String =
        (if (handle == ClimateHandle.LOW) ClimateTargets.LOW_NAME else ClimateTargets.HIGH_NAME) + ", " + info.targetText(value)

    /** A thumb's touch box: 48 dp around it. */
    private fun thumbBounds(value: Double): Rect {
        pointAt(angleOf(value))
        val half = 24f * dp
        return Rect((pt[0] - half).toInt(), (pt[1] - half).toInt(), (pt[0] + half).toInt(), (pt[1] + half).toInt())
    }

    private fun handleOf(node: Int): ClimateHandle? = when (node) {
        LOW_NODE -> ClimateHandle.LOW
        HIGH_NODE -> ClimateHandle.HIGH
        else -> null
    }

    private fun nodeOf(handle: ClimateHandle) = if (handle == ClimateHandle.LOW) LOW_NODE else HIGH_NODE

    private fun a11yOn(): Boolean =
        (context.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)?.isEnabled == true

    private fun sendVirtualEvent(node: Int, type: Int) {
        if (!a11yOn() || !isRange) return
        val handle = handleOf(node) ?: return
        val value = (if (handle == ClimateHandle.LOW) low else high) ?: return
        val event = AccessibilityEvent.obtain(type)
        event.packageName = context.packageName
        event.className = SEEK_BAR
        event.contentDescription = describeHandle(handle, value)
        event.isEnabled = true
        event.setSource(this, node)
        parent?.requestSendAccessibilityEvent(this, event)
    }

    /** The dial switched between one target and a range: TalkBack rereads its nodes. */
    private fun notifyA11y() {
        if (a11yOn()) sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
    }

    companion object {
        private const val TARGET_MS = 200L

        /** HA's `stateActive` is false for these. */
        private val IDLE_MODES = setOf("off", "unavailable", "unknown")

        /** Half a unit of HA's ring (radius 145 of 320) in degrees: how far a dash starts before its value. */
        internal val DASH_SHIFT_DEG = Math.toDegrees(0.5 / 145.0).toFloat()

        private const val SEEK_BAR = "android.widget.SeekBar"
        private const val NO_NODE = Int.MIN_VALUE
        private const val RING_SLOP_DP = 4f

        /** The range's virtual nodes. */
        internal const val LOW_NODE = 1
        internal const val HIGH_NODE = 2

        /** `21.5` → `("21", ".5")`, with as many decimals as the step has (HA's `digits`); whole steps drop them. */
        fun splitTemp(v: Double, step: Double): Pair<String, String> {
            val digits = ClimateTargets.decimalsOf(step)
            if (digits == 0) return HaDisplay.formatFixed(v, 0) to ""
            // ha-big-number splits formatNumber's parts at the language's decimal mark.
            val text = HaDisplay.formatFixed(v, digits)
            val mark = HaFormat.decimalMark()
            val at = text.lastIndexOf(mark)
            return if (at < 0) text to "" else text.substring(0, at) to text.substring(at)
        }
    }
}

/**
 * A baseline at [px] device px on the device px GeckoView draws it on, at [density]: in whole app units, as many a
 * device px as Gecko's grid has ([GeckoTextCut.appUnitsPerDevPx]: 60 a CSS px over the density, rounded), then the
 * nearest device px, a half going down the page ([ThermostatDialView]'s big number, #2235).
 */
internal fun geckoSnapBaseline(px: Float, density: Float): Float {
    val au = dev.glassworks.engine.vitro.ui.GeckoTextCut.appUnitsPerDevPx(density)
    return kotlin.math.floor(dev.glassworks.engine.vitro.ui.GeckoTextCut.toAppUnits(px, au).toDouble() / au + 0.5).toFloat()
}
