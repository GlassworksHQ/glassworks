/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import dev.glassworks.engine.vitro.data.EntityState
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/*
 * HA 2026.12's cover drawing (`src/state-control/cover/`, frontend 20261125.1): the cover's own shape for its device
 * class, drawn in a 200-unit square over a sky, as `ha-state-control-cover`'s SVG draws it. The shapes, their
 * geometry, the springs and the wave are ports of the `shapes/` files, `spring.ts` and `wave.ts`; the palette is
 * `cover-drawing-styles.ts`.
 */

/** HA's `CoverEntityFeature`. */
internal object CoverFeatures {
    const val OPEN = 1
    const val CLOSE = 2
    const val SET_POSITION = 4
    const val STOP = 8
    const val OPEN_TILT = 16
    const val CLOSE_TILT = 32
    const val STOP_TILT = 64
    const val SET_TILT_POSITION = 128
}

/** HA's `CoverControlMode`, with the attribute each reads (`coverModeAttribute`). */
internal enum class CoverMode(val attribute: String) { POSITION("current_position"), TILT("current_tilt_position") }

/** A command the dialog sends (`CoverCommand`): open, close, stop, or set [value]. */
internal data class CoverCommand(val mode: CoverMode, val action: String, val value: Double? = null)

/** A value asked for and not reached yet (`CoverRequest`). */
internal data class CoverRequest(val mode: CoverMode, val value: Double)

/** A drag on the drawing (`CoverDrag`): its value, and for an open/close-only cover the swipe it is. */
internal data class CoverDrag(val value: Double, val swipe: CoverSwipe? = null)

/** `CoverSwipe`: open or close, and whether the swipe went past halfway (it acts on release). */
internal data class CoverSwipe(val action: String, val passedHalfway: Boolean)

/** `src/data/cover.ts`: what a cover supports and where it is. */
internal object CoverLogic {
    private val POSITION_FEATURES = intArrayOf(CoverFeatures.OPEN, CoverFeatures.CLOSE, CoverFeatures.STOP, CoverFeatures.SET_POSITION)
    private val TILT_FEATURES = intArrayOf(CoverFeatures.OPEN_TILT, CoverFeatures.CLOSE_TILT, CoverFeatures.STOP_TILT, CoverFeatures.SET_TILT_POSITION)

    /** A finite number only: a NaN or an infinity is no position (a NaN goal would keep the cover's springs moving for good). */
    fun number(s: EntityState?, key: String): Double? = (s?.attributes?.get(key) as? Number)?.toDouble()?.takeIf { it.isFinite() }

    fun supportsSetValue(s: EntityState?, mode: CoverMode): Boolean =
        s.supports(if (mode == CoverMode.TILT) CoverFeatures.SET_TILT_POSITION else CoverFeatures.SET_POSITION)

    fun hasPositionControls(s: EntityState?): Boolean = POSITION_FEATURES.any { s.supports(it) }

    fun hasTiltControls(s: EntityState?): Boolean = TILT_FEATURES.any { s.supports(it) }

    fun defaultMode(s: EntityState?): CoverMode =
        if (hasTiltControls(s) && !hasPositionControls(s)) CoverMode.TILT else CoverMode.POSITION

    /** For a cover that reports no value, its open or closed state says where it is. */
    private fun valueFromState(s: EntityState?): Double? = when (s?.state) {
        null, "unknown", "unavailable" -> null
        "closed", "opening" -> 0.0
        else -> 100.0
    }

    /** `coverCurrentValue`. */
    fun currentValue(s: EntityState?, mode: CoverMode): Double? {
        if (mode == CoverMode.TILT) {
            val tilt = number(s, "current_tilt_position")
            // The state only describes the slats when the cover can't move up or down.
            if (tilt != null || s.supports(CoverFeatures.SET_TILT_POSITION) || hasPositionControls(s)) return tilt
            return valueFromState(s)
        }
        val position = number(s, "current_position")
        if (position != null || s.supports(CoverFeatures.SET_POSITION)) return position
        return valueFromState(s)
    }

    fun openTilt(s: EntityState?): Double = number(s, "open_tilt_position") ?: 100.0

    fun closedTilts(s: EntityState?): List<Double> = when (val v = s?.attributes?.get("closed_tilt_positions")) {
        is List<*> -> v.mapNotNull { (it as? Number)?.toDouble() }
        is org.json.JSONArray -> (0 until v.length()).mapNotNull { (v.opt(it) as? Number)?.toDouble() }
        else -> null
    } ?: listOf(0.0)

    /** `coverTiltAngle`: the slats' angle, from the tilt's own angles or around its open tilt position. */
    fun tiltAngle(s: EntityState?, tilt: Double): Double {
        val start = number(s, "tilt_start_angle")
        val end = number(s, "tilt_end_angle")
        if (start != null && end != null) return start + (end - start) * tilt / 100
        val open = openTilt(s)
        if (tilt <= open) return if (open == 0.0) 0.0 else -90 * (open - tilt) / open
        return 90 * (tilt - open) / (100 - open)
    }

    /** `coverTiltOpenness`: 100 for slats edge on, 0 for slats flat. */
    fun tiltOpenness(s: EntityState?, tilt: Double): Double = 100 * (1 - min(1.0, abs(tiltAngle(s, tilt)) / 90))

    fun isOpening(s: EntityState?) = s?.state == "opening"
    fun isClosing(s: EntityState?) = s?.state == "closing"
    fun isMoving(s: EntityState?) = isOpening(s) || isClosing(s)

    private fun unavailable(s: EntityState?) = s?.state == "unavailable"
    private fun assumed(s: EntityState?) = s?.attributes?.get("assumed_state") == true
    private fun isFullyOpen(s: EntityState?) = number(s, "current_position") == 100.0
    private fun isFullyClosed(s: EntityState?): Boolean {
        if (s?.attributes?.containsKey("current_position") == true) return number(s, "current_position") == 0.0
        return s?.state == "closed"
    }
    private fun isFullyOpenTilt(s: EntityState?) = number(s, "current_tilt_position") == openTilt(s)
    private fun isFullyClosedTilt(s: EntityState?): Boolean {
        val tilt = number(s, "current_tilt_position") ?: return false
        return tilt in closedTilts(s)
    }

    fun canOpen(s: EntityState?) = !unavailable(s) && (assumed(s) || (!isFullyOpen(s) && !isOpening(s)))
    fun canClose(s: EntityState?) = !unavailable(s) && (assumed(s) || (!isFullyClosed(s) && !isClosing(s)))
    fun canStop(s: EntityState?) = !unavailable(s)
    fun canOpenTilt(s: EntityState?) = !unavailable(s) && (assumed(s) || !isFullyOpenTilt(s))
    fun canCloseTilt(s: EntityState?) = !unavailable(s) && (assumed(s) || !isFullyClosedTilt(s))

    /** `computeOpenIcon`. */
    fun openIcon(s: EntityState?): String = when (s?.deviceClass) {
        "door" -> "mdi:door-open"
        "gate" -> "mdi:gate-open"
        "curtain" -> "mdi:arrow-expand-horizontal"
        "awning" -> "mdi:arrow-down"
        else -> "mdi:arrow-up"
    }

    /** `computeCloseIcon`. */
    fun closeIcon(s: EntityState?): String = when (s?.deviceClass) {
        "door" -> "mdi:door-closed"
        "gate" -> "mdi:gate"
        "curtain" -> "mdi:arrow-collapse-horizontal"
        "awning" -> "mdi:arrow-up"
        else -> "mdi:arrow-down"
    }

    /** `coverCommandService`. */
    fun service(command: CoverCommand): String {
        val base = when (command.action) {
            "open" -> "open_cover"
            "close" -> "close_cover"
            "stop" -> "stop_cover"
            else -> "set_cover_position"
        }
        if (command.mode == CoverMode.POSITION) return base
        return if (command.action == "set") "set_cover_tilt_position" else "${base}_tilt"
    }

    /** JavaScript's `Math.round`: halves up. */
    fun jsRound(v: Double): Int = floor(v + 0.5).toInt()
}

/** `CoverRequestController`: the value a command asked for, until the cover gets there, stops or goes elsewhere. */
internal class CoverRequests(private val onChange: () -> Unit) {
    var request: CoverRequest? = null
        private set
    private var startValue: Int? = null
    private var moving = false

    private fun rounded(s: EntityState?, mode: CoverMode): Int? = CoverLogic.currentValue(s, mode)?.let { CoverLogic.jsRound(it) }

    private fun endValue(action: String, mode: CoverMode, s: EntityState?): Double = when {
        mode == CoverMode.TILT && action == "open" -> CoverLogic.openTilt(s)
        // `closed_tilt_positions: []` names no closed tilt: 0, the default's.
        mode == CoverMode.TILT -> CoverLogic.closedTilts(s).firstOrNull() ?: 0.0
        action == "open" -> 100.0
        else -> 0.0
    }

    fun clear() = set(null)

    fun commandSent(command: CoverCommand, s: EntityState?) {
        if (command.action == "stop") {
            if (request?.mode == command.mode) set(null)
            return
        }
        val value = command.value ?: endValue(command.action, command.mode, s)
        val start = rounded(s, command.mode)
        set(if (start?.toDouble() == value) null else CoverRequest(command.mode, value))
        startValue = start
    }

    fun stateChanged(s: EntityState?) {
        val r = request ?: return
        val value = rounded(s, r.mode)
        if (value?.toDouble() == r.value) return set(null)
        if (CoverLogic.isMoving(s)) {
            moving = true
            return
        }
        if (moving || (value != null && value != startValue)) set(null)
    }

    private fun set(r: CoverRequest?) {
        request = r
        moving = false
        onChange()
    }
}

/** `PercentSpring`: a critically damped spring on 0–100, stepped in 16 ms slices. */
internal class PercentSpring {
    var value = 0.0
    var velocity = 0.0

    fun jumpTo(v: Double): Boolean {
        velocity = 0.0
        if (value == v || !v.isFinite()) return false
        value = v
        return true
    }

    fun moveTo(goal: Double, dt: Double, stiffness: Double = 7.0, damping: Double = 1.0): Boolean {
        // No goal to move to (NaN never comes within rest of anything): the spring stays where it is, at rest.
        if (!goal.isFinite()) return jumpTo(value)
        if (abs(goal - value) < REST_DISTANCE && abs(velocity) < REST_VELOCITY) return jumpTo(goal)
        var left = dt
        while (left > 0) {
            val step = min(STEP, left)
            velocity += (stiffness * stiffness * (goal - value) - 2 * damping * stiffness * velocity) * step
            value += velocity * step
            if (value < 0 || value > 100) {
                value = value.coerceIn(0.0, 100.0)
                velocity = 0.0
            }
            left -= STEP
        }
        return true
    }

    private companion object {
        const val STEP = 0.016
        const val REST_DISTANCE = 0.05
        const val REST_VELOCITY = 0.5
    }
}

/** `WaveMotion`: how fast a curtain moves, and the phase its sway is at. */
internal class CoverWave {
    var velocity = 0.0
    var phase = 0.0
    private var position = 0.0

    fun reset(p: Double) {
        jumpTo(p)
        phase = 0.0
    }

    fun jumpTo(p: Double) {
        position = p
        velocity = 0.0
    }

    fun moveTo(p: Double, dt: Double): Boolean {
        val frames = max(0.01, dt * 1000 / 16.7)
        val keep = 0.9.pow(frames)
        val instant = (p - position) / frames
        velocity = velocity * keep + instant * (1 - keep)
        if (abs(velocity) < 0.015 && abs(instant) < 0.001) velocity = 0.0
        position = p
        if (velocity == 0.0) return false
        phase += (0.06 + abs(velocity) * 0.03) * frames
        return true
    }
}

/** `cover-drawing-styles.ts`: the drawing's colors, light or dark. [frame] is the dialog's mix behind the opening. */
internal class CoverPalette(dark: Boolean, val frame: Int) {
    val skyTop = if (dark) 0xFF1A2140.toInt() else 0xFF9ED3F6.toInt()
    val skyBottom = if (dark) 0xFF2C5490.toInt() else 0xFF3F97E6.toInt()
    val skyWarm = if (dark) 0xFF3E59A6.toInt() else 0xFFFFFFFF.toInt()
    val skyCool = if (dark) 0xFF0A1733.toInt() else 0xFF2B86D9.toInt()
    val fabric = if (dark) 0xFF5A6069.toInt() else 0xFFE1E1E1.toInt()
    val fabricEdge = if (dark) 0xFF858E99.toInt() else 0xFFBDBDBD.toInt()
    val seam = if (dark) 0xFF464B53.toInt() else 0xFFBDBDBD.toInt()
    val lift = if (dark) 0xFF6E757E.toInt() else 0xFFF5F5F5.toInt()
    val stripe = if (dark) 0xFF676E78.toInt() else 0xFFFFFFFF.toInt()
    val slot = if (dark) 0xFF3B5F96.toInt() else 0xFFCFE8FB.toInt()
    val metal = if (dark) 0xFF9AA5B0.toInt() else 0xFF6F7A84.toInt()
    val grassTop = if (dark) 0xFF3F6B45.toInt() else 0xFFA8D49A.toInt()
    val grassBottom = if (dark) 0xFF2B4A31.toInt() else 0xFF7FB071.toInt()
    val handle = if (dark) 0xFFF2F4F6.toInt() else 0xFFFFFFFF.toInt()
    /** `--cover-drawing-handle-icon`: the knob's chevrons. */
    val handleIcon = if (dark) 0xFF3A4149.toInt() else 0xFF5F6A74.toInt()
    val gauge = if (dark) 0x47000000 else 0x1F000000
    val handleShadow = if (dark) 0x99000000.toInt() else 0x47000000
}

/**
 * Draws SVG-like primitives in the drawing's 200-unit space (the canvas is scaled to it). One painter serves a view's
 * every frame: [canvas] is the frame's, and every primitive sets the paint afresh.
 */
internal class CoverPainter(var canvas: Canvas, val palette: CoverPalette) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    /** The shadows' blurs by radius: a drawing uses two or three, made once rather than for each shadow of each frame. */
    private val blurRadii = FloatArray(4)
    private val blurs = arrayOfNulls<BlurMaskFilter>(4)

    private fun blur(radius: Float): BlurMaskFilter {
        for (i in blurs.indices) {
            val b = blurs[i] ?: return BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL).also { blurRadii[i] = radius; blurs[i] = it }
            if (blurRadii[i] == radius) return b
        }
        return BlurMaskFilter(radius, BlurMaskFilter.Blur.NORMAL)
    }

    fun rect(x: Double, y: Double, w: Double, h: Double, color: Int, opacity: Double = 1.0, rx: Double = 0.0) {
        if (w <= 0 || h <= 0) return
        fill(color, opacity)
        rect.set(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat())
        val r = min(rx, min(w, h) / 2).toFloat()
        if (r > 0) canvas.drawRoundRect(rect, r, r, paint) else canvas.drawRect(rect, paint)
    }

    fun path(p: Path, color: Int, opacity: Double = 1.0) {
        fill(color, opacity)
        canvas.drawPath(p, paint)
    }

    fun stroke(p: Path, color: Int, width: Double, opacity: Double = 1.0, round: Boolean = false) {
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = width.toFloat()
        paint.strokeCap = if (round) Paint.Cap.ROUND else Paint.Cap.BUTT
        paint.strokeJoin = if (round) Paint.Join.ROUND else Paint.Join.MITER
        paint.color = withOpacity(color, opacity)
        canvas.drawPath(p, paint)
    }

    fun shader(p: Path, shader: Shader) {
        paint.reset()
        paint.isAntiAlias = true
        paint.shader = shader
        canvas.drawPath(p, paint)
    }

    /**
     * CSS `drop-shadow(0 [dy] [blur] color)` (or `feDropShadow` with [blur] twice its deviation) under [draw]'s shape:
     * the shape again in the shadow's color, blurred by a deviation of half [blur], [dy] lower, then the shape.
     */
    fun withShadow(dy: Double, blur: Double, shadow: Int, draw: (Paint) -> Unit, shape: Paint.() -> Unit) {
        paint.reset()
        paint.isAntiAlias = true
        shape(paint)
        val color = paint.color
        val alpha = Color.alpha(color) / 255.0
        paint.color = withOpacity(shadow, alpha)
        // Android's blur radius r is a deviation of 0.57735 r + 0.5, in the canvas's units (it follows the scale).
        val sigma = blur / 2
        val radius = ((sigma - 0.5) / 0.57735).toFloat()
        if (radius > 0f) paint.maskFilter = blur(radius)
        canvas.save()
        canvas.translate(0f, dy.toFloat())
        draw(paint)
        canvas.restore()
        paint.maskFilter = null
        paint.color = color
        draw(paint)
    }

    private fun fill(color: Int, opacity: Double) {
        paint.reset()
        paint.isAntiAlias = true
        paint.style = Paint.Style.FILL
        paint.color = withOpacity(color, opacity)
    }

    companion object {
        fun withOpacity(color: Int, opacity: Double): Int {
            val a = (Color.alpha(color) * opacity).let { Math.round(it).toInt() }.coerceIn(0, 255)
            return (color and 0x00FFFFFF) or (a shl 24)
        }
    }
}

/** What a shape draws from (`CoverShapeInput`). */
internal class CoverShapeInput(val position: Double, val tiltOpenness: Double, val wave: CoverWave)

/** Which way a shape opens (`OpeningDirection`). */
internal enum class CoverOpens { UP, DOWN, LEFT }

/** `CoverShape`: one way of drawing a cover, its handle's place for a value and the value under a point. */
internal abstract class CoverShape(val opens: CoverOpens) {
    open val gauge: Boolean = false
    open val usesWave: Boolean = false
    val horizontal: Boolean get() = opens == CoverOpens.LEFT

    abstract fun drawCover(p: CoverPainter, input: CoverShapeInput)
    open fun drawFront(p: CoverPainter, input: CoverShapeInput) {}
    abstract fun handleAt(value: Double): DoubleArray
    abstract fun valueAt(x: Double, y: Double): Double
    open fun targetLine(value: Double): Path? = null
}

/** `shapes/shared.ts`, `roller.ts`, `awning.ts`, `curtain.ts`, `slide.ts`, `venetian.ts`, `slats.ts`. */
internal object CoverShapes {
    const val VIEWBOX = 200.0
    const val LEFT = 10.0
    const val TOP = 10.0
    const val RIGHT = 190.0
    const val BOTTOM = 190.0
    const val WIDTH = 180.0
    const val HEIGHT = 180.0
    const val CENTER_X = 100.0
    const val CENTER_Y = 100.0

    /** `KNOB_RADIUS`: the round handle (HA #56420). */
    const val KNOB_RADIUS = 12.0

    /** `.knob-chevron`'s two arms, each from, through and to: "M-2.5 -3.5 L-6 0 L-2.5 3.5 M2.5 -3.5 L6 0 L2.5 3.5". */
    val KNOB_CHEVRONS = listOf(doubleArrayOf(-2.5, -3.5, -6.0, 0.0, -2.5, 3.5), doubleArrayOf(2.5, -3.5, 6.0, 0.0, 2.5, 3.5))

    /** `knobHandle`'s turn: its chevrons point along the way the cover moves. */
    fun knobRotation(shape: CoverShape): Float = if (shape.horizontal) 0f else 90f

    /**
     * [units] along an axis of a drawing that starts [origin] px in at [scale] px a unit, moved to the nearest whole px
     * (a half goes up). HA's knob disc has a `drop-shadow` filter, and GeckoView draws a filtered disc that isn't turned
     * on whole device pixels; the chevrons and a turned knob stay where the drawing puts them (#3032).
     */
    fun onWholePixel(units: Double, origin: Double, scale: Double): Double =
        if (scale > 0) (floor(origin + units * scale + 0.5) - origin) / scale else units

    /** `_renderMovingHint`: the arrows sit halfway across the open part, from the [anchor] value (HA #56435). */
    fun movingHintValue(anchor: Double): Double = if (anchor >= 50) anchor / 2 else (anchor + 100) / 2

    /** SVG numbers written with `toFixed(1)` / `toFixed(2)`. */
    fun f1(v: Double) = Math.round(v * 10) / 10.0
    fun f2(v: Double) = Math.round(v * 100) / 100.0

    class ValueAxis(private val atEmpty: Double, private val atFull: Double) {
        fun coordAt(v: Double) = atEmpty + (atFull - atEmpty) * v / 100
        fun valueAt(c: Double) = (c - atEmpty) / (atFull - atEmpty) * 100
    }

    fun clampPercent(v: Double) = v.coerceIn(0.0, 100.0)

    fun rectPath(x: Double, y: Double, w: Double, h: Double, rx: Double = 0.0): Path = Path().apply {
        if (w <= 0 || h <= 0) return@apply
        val r = min(rx, min(w, h) / 2).toFloat()
        addRoundRect(RectF(x.toFloat(), y.toFloat(), (x + w).toFloat(), (y + h).toFloat()), r, r, Path.Direction.CW)
    }

    fun horizontalLine(y: Double, inset: Double = 0.0): Path = Path().apply {
        moveTo((LEFT + inset).toFloat(), f1(y).toFloat())
        lineTo((RIGHT - inset).toFloat(), f1(y).toFloat())
    }

    /** `headrail(height)`: the fabric's rail over the top, with its soft shadow (`#headrail-shadow`). */
    fun headrail(p: CoverPainter, height: Double) {
        val r = RectF(LEFT.toFloat(), TOP.toFloat(), RIGHT.toFloat(), (TOP + height).toFloat())
        p.withShadow(1.2, 2.4, 0x2E000000, { paint -> p.canvas.drawRect(r, paint) }) {
            style = Paint.Style.FILL
            color = p.palette.fabric
        }
    }

    /** `slat(top, thickness)`: one slat, with its seam and lit edge once it is thick enough to show them. */
    fun slat(p: CoverPainter, top: Double, thickness: Double) {
        val face = max(0.4, thickness * 0.114)
        p.rect(LEFT, f2(top), WIDTH, f2(max(1.0, thickness)), p.palette.fabric)
        if (thickness > 2.2) {
            p.rect(LEFT, f2(top + thickness - face), WIDTH, f2(face), p.palette.seam)
            p.rect(LEFT, f2(top), WIDTH, f2(face * 0.55), p.palette.lift, 0.75)
        }
    }

    // ---- roller.ts

    private const val HEADRAIL = 10.4
    private const val ROLL = 10.0
    private const val BOTTOM_BAR = 4.0
    private const val PANEL_EDGE = 2.0
    private const val HANDLE_INSET = 2.0
    private const val SHUTTER_SLAT = 12.0
    private const val GARAGE_PANELS = 5

    val coverBottom = ValueAxis(BOTTOM, TOP + ROLL)

    private fun handleY(v: Double) = coverBottom.coordAt(v) - HANDLE_INSET

    /** `rollingGeometry`: a cover that rolls up from the bottom. */
    open class Rolling : CoverShape(CoverOpens.UP) {
        override fun drawCover(p: CoverPainter, input: CoverShapeInput) = Unit
        override fun handleAt(value: Double) = doubleArrayOf(CENTER_X, handleY(value))
        override fun valueAt(x: Double, y: Double) = coverBottom.valueAt(y + HANDLE_INSET)
        override fun targetLine(value: Double) = horizontalLine(handleY(value))
    }

    private fun fabric(p: CoverPainter, bottom: Double) = p.rect(LEFT, TOP, WIDTH, f1(bottom - TOP), p.palette.fabric)

    private fun bottomBar(p: CoverPainter, bottom: Double, height: Double) =
        p.rect(LEFT, f1(bottom - height), WIDTH, height, p.palette.fabricEdge)

    /** `rollingShape(details)`: the fabric, its details, the bottom bar, and the headrail in front. */
    class Roller(private val details: (CoverPainter, Double, Double) -> Unit = { _, _, _ -> }) : Rolling() {
        override fun drawCover(p: CoverPainter, input: CoverShapeInput) {
            val bottom = coverBottom.coordAt(input.position)
            fabric(p, bottom)
            details(p, bottom, input.position)
            bottomBar(p, bottom, BOTTOM_BAR)
        }

        override fun drawFront(p: CoverPainter, input: CoverShapeInput) = headrail(p, HEADRAIL)
    }

    /** `panelShape`: the plain panel, with no headrail. */
    val panel: CoverShape = object : Rolling() {
        override fun drawCover(p: CoverPainter, input: CoverShapeInput) {
            val bottom = coverBottom.coordAt(input.position)
            fabric(p, bottom)
            bottomBar(p, bottom, PANEL_EDGE)
        }
    }

    val roller: CoverShape = Roller()

    /** `shutterSlats`: a line every 12 units up from the bottom bar, and light slots in each while it isn't shut. */
    val shutter: CoverShape = Roller { p, bottom, position ->
        var lineY = bottom - BOTTOM_BAR - SHUTTER_SLAT
        while (lineY > TOP) {
            val y = f1(lineY)
            p.stroke(Path().apply { moveTo(LEFT.toFloat(), y.toFloat()); lineTo(RIGHT.toFloat(), y.toFloat()) }, p.palette.fabricEdge, 1.0)
            if (position > 0) {
                var slotX = LEFT + 8
                while (slotX < RIGHT - 8) {
                    p.rect(slotX, f1(lineY - 1.2), 7.0, 2.4, p.palette.slot, rx = 1.2)
                    slotX += 16
                }
            }
            lineY -= SHUTTER_SLAT
        }
    }

    /** `garagePanels`: five panels, the ones rolling under the lintel shaded, the seams between the rest. */
    val garage: CoverShape = Roller { p, bottom, _ ->
        val panelHeight = HEIGHT / GARAGE_PANELS
        val firstPanelTop = bottom - HEIGHT
        val lintel = TOP + HEADRAIL
        for (index in 0 until GARAGE_PANELS) {
            val top = firstPanelTop + index * panelHeight
            val panelBottom = top + panelHeight
            if (panelBottom <= lintel) continue
            if (top < lintel) {
                val opacity = Math.round(0.22 * (lintel - top) / panelHeight * 1000) / 1000.0
                p.rect(LEFT, lintel, WIDTH, f1(panelBottom - lintel), Color.BLACK, opacity)
            } else {
                p.rect(LEFT, f1(top - 0.8), WIDTH, 1.6, p.palette.seam)
            }
        }
    }

    // ---- awning.ts

    private const val SCALLOPS = 8
    private const val SCALLOP_WIDTH = WIDTH / SCALLOPS
    private val hem = ValueAxis(TOP, TOP + HEIGHT * 0.9)
    private fun hemY(v: Double) = max(TOP + 8, hem.coordAt(v))

    /** The scalloped hem, right to left, from (RIGHT, bottom). */
    private fun Path.scallops(bottom: Double) {
        for (index in SCALLOPS downTo 1) {
            quadTo((LEFT + (index - 0.5) * SCALLOP_WIDTH).toFloat(), (bottom + 6).toFloat(),
                (LEFT + (index - 1) * SCALLOP_WIDTH).toFloat(), bottom.toFloat())
        }
    }

    private fun awningOutline(bottom: Double) = Path().apply {
        moveTo(LEFT.toFloat(), TOP.toFloat())
        lineTo(RIGHT.toFloat(), TOP.toFloat())
        lineTo(RIGHT.toFloat(), bottom.toFloat())
        scallops(bottom)
        close()
    }

    val awning: CoverShape = object : CoverShape(CoverOpens.DOWN) {
        override fun drawCover(p: CoverPainter, input: CoverShapeInput) {
            val bottom = hemY(input.position)
            p.path(awningOutline(bottom), p.palette.fabric)
            for (index in 0 until SCALLOPS - 1) {
                p.rect(f1(LEFT + (index + 1) * SCALLOP_WIDTH - 0.3), TOP, 0.6, f1(bottom - TOP), p.palette.seam, 0.5)
            }
        }

        override fun drawFront(p: CoverPainter, input: CoverShapeInput) = headrail(p, HEADRAIL)
        override fun handleAt(value: Double) = doubleArrayOf(CENTER_X, hemY(value))
        override fun valueAt(x: Double, y: Double) = hem.valueAt(y)
        override fun targetLine(value: Double): Path {
            val bottom = hemY(value)
            return Path().apply {
                moveTo(RIGHT.toFloat(), bottom.toFloat())
                scallops(bottom)
            }
        }

    }

    // ---- curtain.ts

    private const val GATHERED = 22.0
    private const val ROWS = 12
    private const val FOLDS = 12
    private const val MAX_SPEED = 1.5
    private const val MAX_SWING = 4.8
    private const val SWING_PER_SPEED = 2.6
    private const val HEM_LAG = 4.6
    private const val REST_SWAY = 1.4
    private const val FOLD_SWING = 1.35
    private const val FOLD_REST_SWAY = 1.6
    private const val FOLD_DELAY = 3.2
    private const val FOLD_REST_DELAY = 2.5

    private val freeEdge = ValueAxis(RIGHT, LEFT + GATHERED)

    private fun hang(t: Double) = t.pow(1.3)
    private fun swingWave(t: Double, phase: Double, delay: Double = 0.0) = sin(t * PI * 1.2 + phase - delay) * hang(t) * 1.4
    private fun restWave(t: Double, phase: Double, delay: Double = 0.0) = sin(t * PI * 2 + phase * 0.6 - delay) * hang(t)

    /** A vertical line of `ROWS + 1` points, x from [xAt] at each row's share of the height. */
    private fun verticalLine(xAt: (Double) -> Double): List<DoubleArray> =
        (0..ROWS).map { row -> doubleArrayOf(xAt(row.toDouble() / ROWS), TOP + HEIGHT * row / ROWS) }

    /** `toPath`: each point rounded to a tenth, as the SVG writes it. */
    private fun Path.points(points: List<DoubleArray>, first: Boolean) {
        points.forEachIndexed { i, (x, y) ->
            if (first && i == 0) moveTo(f1(x).toFloat(), f1(y).toFloat()) else lineTo(f1(x).toFloat(), f1(y).toFloat())
        }
    }

    val curtain: CoverShape = object : CoverShape(CoverOpens.LEFT) {
        override val usesWave = true

        override fun drawCover(p: CoverPainter, input: CoverShapeInput) {
            val open = input.position / 100
            val width = freeEdge.coordAt(input.position) - LEFT
            val velocity = (-input.wave.velocity).coerceIn(-MAX_SPEED, MAX_SPEED)
            val phase = input.wave.phase
            val swing = min(MAX_SWING, abs(velocity) * SWING_PER_SPEED) * (if (velocity == 0.0) 1.0 else sign(velocity))
            val rest = open * REST_SWAY
            fun lag(t: Double) = -abs(velocity) * HEM_LAG * t.pow(1.5) * sign(velocity)
            val hemLine = verticalLine { t -> LEFT + width + lag(t) + swing * swingWave(t, phase) + rest * restWave(t, phase) }
            fun fold(index: Int): List<DoubleArray> {
                val distance = 1 - index.toDouble() / (FOLDS + 1)
                val weight = (1 - distance).pow(1.3)
                return verticalLine { t ->
                    LEFT + width * index / (FOLDS + 1) + lag(t) * weight +
                        swing * FOLD_SWING * swingWave(t, phase, distance * FOLD_DELAY) * weight +
                        rest * FOLD_REST_SWAY * restWave(t, phase, distance * FOLD_REST_DELAY) * open * (0.4 + 0.6 * weight)
                }
            }
            val fabricPath = Path().apply {
                points(listOf(doubleArrayOf(LEFT, TOP)) + hemLine + listOf(doubleArrayOf(LEFT, BOTTOM)), true)
                close()
            }
            p.path(fabricPath, p.palette.fabric)
            val folds = (1..FOLDS).map { fold(it) }
            var index = 0
            while (index < folds.size - 1) {
                val stripe = Path().apply {
                    points(folds[index] + folds[index + 1].reversed(), true)
                    close()
                }
                p.path(stripe, p.palette.stripe)
                index += 2
            }
        }

        override fun drawFront(p: CoverPainter, input: CoverShapeInput) = headrail(p, 6.4)
        override fun handleAt(value: Double) = doubleArrayOf(freeEdge.coordAt(value), CENTER_Y)
        override fun valueAt(x: Double, y: Double) = freeEdge.valueAt(x)
        override fun targetLine(value: Double) = Path().apply {
            val x = f1(freeEdge.coordAt(value)).toFloat()
            moveTo(x, TOP.toFloat())
            lineTo(x, BOTTOM.toFloat())
        }

    }

    // ---- slide.ts

    private const val TRAVEL = WIDTH - 28
    private const val GATE_TOP = TOP + HEIGHT * 0.36
    private const val GROUND = BOTTOM - 20
    private const val GATE_HEIGHT = GROUND - GATE_TOP
    private const val BOARDS = 6
    private const val BOARD_GAP = 4.0
    private const val BOARD_HEIGHT = (GATE_HEIGHT - BOARD_GAP * (BOARDS - 1)) / BOARDS
    private const val POST_WIDTH = 7.0

    private val leadingEdge = ValueAxis(RIGHT, RIGHT - TRAVEL)
    private fun gateLeft(v: Double) = leadingEdge.coordAt(v) - WIDTH

    /** The grass along the bottom, a bump every 9 units, every third one taller. */
    private val grass: Path = Path().apply {
        moveTo(LEFT.toFloat(), BOTTOM.toFloat())
        lineTo(LEFT.toFloat(), GROUND.toFloat())
        var x = LEFT
        var index = 0
        while (x < RIGHT) {
            quadTo((x + 4.5).toFloat(), (GROUND - if (index % 3 == 1) 6 else 4).toFloat(), (x + 9).toFloat(), GROUND.toFloat())
            x += 9
            index++
        }
        lineTo(x.toFloat(), BOTTOM.toFloat())
        close()
    }

    /** The grass's bounding box top (its tallest bump peaks at half its control point's height), for its gradient. */
    private const val GRASS_TOP = GROUND - 3

    val slide: CoverShape = object : CoverShape(CoverOpens.LEFT) {
        override fun drawCover(p: CoverPainter, input: CoverShapeInput) {
            val left = gateLeft(input.position)
            for (index in 0 until BOARDS) {
                p.rect(left, f1(GATE_TOP + index * (BOARD_HEIGHT + BOARD_GAP)), WIDTH, f1(BOARD_HEIGHT), p.palette.metal, rx = 2.0)
            }
            p.rect(left, GATE_TOP, POST_WIDTH, GATE_HEIGHT, p.palette.metal, rx = 2.0)
            p.rect(left + WIDTH - POST_WIDTH, GATE_TOP, POST_WIDTH, GATE_HEIGHT, p.palette.metal, rx = 2.0)
        }

        override fun drawFront(p: CoverPainter, input: CoverShapeInput) {
            p.shader(grass, LinearGradient(0f, GRASS_TOP.toFloat(), 0f, BOTTOM.toFloat(), p.palette.grassTop, p.palette.grassBottom, Shader.TileMode.CLAMP))
        }

        override fun handleAt(value: Double) = doubleArrayOf(leadingEdge.coordAt(value), GATE_TOP + GATE_HEIGHT / 2)
        override fun valueAt(x: Double, y: Double) = leadingEdge.valueAt(x)
        override fun targetLine(value: Double) = Path().apply {
            val x = f1(leadingEdge.coordAt(value)).toFloat()
            moveTo(x, GATE_TOP.toFloat())
            lineTo(x, GROUND.toFloat())
        }

    }

    // ---- venetian.ts

    private const val V_PITCH = 10.0
    private const val STACK_PITCH = 0.6
    private const val FLAT = 0.8
    private val CORDS = doubleArrayOf(0.22, 0.78)

    /** The blind's slats, stacked under the rail as it rises, each as open as the gap under it lets it be. */
    val venetian: CoverShape = object : Rolling() {
        override fun drawCover(p: CoverPainter, input: CoverShapeInput) {
            val thickness = 9 - 7 * clampPercent(input.tiltOpenness) / 100
            val count = ceil(HEIGHT / V_PITCH).toInt() + 1
            val first = TOP + thickness / 2
            val pitch = (TOP + HEIGHT - thickness / 2 - first) / (count - 1)
            val rail = coverBottom.coordAt(input.position)
            val centers = DoubleArray(count) { index ->
                max(first + index * STACK_PITCH, min(first + index * pitch, rail - thickness / 2 - (count - 1 - index) * STACK_PITCH))
            }
            val openness = DoubleArray(count)
            for (index in 0 until count - 1) {
                val gap = centers[index + 1] - centers[index] - STACK_PITCH
                openness[index] = (gap / (pitch - STACK_PITCH)).coerceIn(0.0, 1.0)
            }
            openness[count - 1] = openness[count - 2]
            val last = centers[count - 1]
            centers.forEachIndexed { index, center ->
                val slatHeight = FLAT + (thickness - FLAT) * openness[index]
                slat(p, center - max(0.5, slatHeight / 2), slatHeight)
            }
            for (fraction in CORDS) {
                p.rect(f1(LEFT + WIDTH * fraction - 0.7), TOP, 1.4, f1(last + 1 - TOP), p.palette.seam, 0.85)
            }
        }

        override fun drawFront(p: CoverPainter, input: CoverShapeInput) = headrail(p, 8.8)
    }

    // ---- slats.ts (tilt)

    private const val S_PITCH = 12.0
    private val tiltAxis = ValueAxis(BOTTOM - 16, TOP + 16)

    /** `tiltGeometry` and `slatsShape`: the slats seen edge on, thinner as they open, and the gauge at the right. */
    val slats: CoverShape = object : CoverShape(CoverOpens.UP) {
        override val gauge = true

        override fun drawCover(p: CoverPainter, input: CoverShapeInput) {
            val count = floor(HEIGHT / S_PITCH).toInt()
            val thickness = max(1.2, (S_PITCH - 1) * (1 - input.tiltOpenness / 100))
            for (index in 0 until count) slat(p, TOP + index * S_PITCH + (S_PITCH - thickness) / 2, thickness)
        }

        override fun handleAt(value: Double) = doubleArrayOf(RIGHT - 14, tiltAxis.coordAt(value))
        override fun valueAt(x: Double, y: Double) = tiltAxis.valueAt(y)
    }

    /** `coverShape(deviceClass, mode)`: the slats in tilt mode, else the device class's shape, else the panel. */
    fun of(deviceClass: String?, mode: CoverMode): CoverShape {
        if (mode == CoverMode.TILT) return slats
        return when (deviceClass) {
            "awning" -> awning
            "blind" -> venetian
            "curtain" -> curtain
            "garage" -> garage
            "gate" -> slide
            "shade" -> roller
            "shutter" -> shutter
            else -> panel
        }
    }

    /** The sky behind the opening: a vertical gradient, a warm glow at the top left and a cool one at the bottom right. */
    fun sky(p: CoverPainter) {
        val frame = rectPath(LEFT, TOP, WIDTH, HEIGHT)
        p.shader(frame, LinearGradient(0f, TOP.toFloat(), 0f, BOTTOM.toFloat(), p.palette.skyTop, p.palette.skyBottom, Shader.TileMode.CLAMP))
        fun glow(cx: Double, cy: Double, r: Double, color: Int, opacity: Double) {
            val c = CoverPainter.withOpacity(color, opacity)
            p.shader(frame, RadialGradient((LEFT + WIDTH * cx).toFloat(), (TOP + HEIGHT * cy).toFloat(), (WIDTH * r).toFloat(),
                intArrayOf(c, c and 0x00FFFFFF), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP))
        }
        glow(0.22, 0.14, 0.58, p.palette.skyWarm, 0.55)
        glow(0.82, 0.92, 0.62, p.palette.skyCool, 0.45)
    }

    /** `swipeResistance`: how far a swipe that hasn't passed halfway moves the drawing. */
    fun swipeResistance(distance: Double) = 20 * (1 - exp(-max(0.0, distance) / 30))
}
