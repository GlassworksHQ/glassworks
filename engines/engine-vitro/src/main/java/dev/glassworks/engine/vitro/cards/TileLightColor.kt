/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.HaChange
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaRelease
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.ui.AdjustableAccess
import dev.glassworks.engine.vitro.ui.DragControl
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.MirrorLinearLayout
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

internal val LIGHT_COLOR_MODES = setOf("hs", "xy", "rgb", "rgbw", "rgbww")

/** HA 20261125.5 hui-light-color-card-feature.ts. Only the expanded axis edits the light. */
internal class TileLightColor(
    private val ctx: VitroCardContext,
    private val entityId: String,
    controls: String,
    private val columnSize: Int,
) : MirrorLinearLayout(ctx.context) {
    var featureColumns = 1
    private val hue = if (controls != "saturation") Axis(true) else null
    private val saturation = if (controls != "hue") Axis(false) else null
    private var expanded = hue ?: requireNotNull(saturation)
    private var inactive = false
    private var reportedHue: Float? = null
    private var liveHue: Float? = null

    /**
     * The hue and saturation sent last. Until Home Assistant has reported them, the next edit starts from these: the light may
     * still report an older one, which would come back with it. (Home Assistant fixed this in frontend 20261230.1, #2263.)
     */
    private var sent: List<Number>? = null

    /** Those sent before [sent] since Home Assistant last reported one: a report of these is late, not someone else's. */
    private var older = emptyList<List<Number>>()

    /** What Home Assistant had reported last as [sent] went out. Anything else since, but for [older], is from somewhere else, and counts. */
    private var before: List<*>? = null

    private val showPending = HaRelease.has(HaChange.LIGHT_PENDING_COLOR, ctx.haConfig())
    private val rtlSaturationGradient = HaRelease.has(HaChange.LIGHT_COLOR_RTL_GRADIENT, ctx.haConfig())
    private val forgetSent = Runnable { discard() }

    init {
        orientation = HORIZONTAL
        hue?.let { addView(it, LayoutParams(0, LayoutParams.MATCH_PARENT)) }
        saturation?.let { addView(it, LayoutParams(0, LayoutParams.MATCH_PARENT).apply {
            if (hue != null) marginStart = ctx.px(12f)
        }) }
        updateAxes()
    }

    private fun updateAxes() {
        for (i in 0 until childCount) {
            val axis = getChildAt(i) as Axis
            val preview = axis !== expanded
            axis.isClickable = preview
            axis.background = if (preview || axis.isHue) TileCardView.featureFill(ctx) else null
            (axis.layoutParams as LayoutParams).weight = if (preview) 0f else 1f
        }
        requestLayout()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        for (i in 0 until childCount) {
            val axis = getChildAt(i)
            axis.layoutParams.width = if (axis === expanded) 0 else MeasureSpec.getSize(heightMeasureSpec)
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // The feature shares its column's fractional edges. The preview takes a square and
    // a 12 CSS px gap from the track before either axis or its marker is snapped (#2239).
    fun layoutAxes(start: Double, track: Double) {
        val preview = minOf(FEATURE_HEIGHT_CSS.toDouble() * ctx.dp, track)
        val share = if (childCount == 1) track else (track - preview - 12.0 * ctx.dp).coerceAtLeast(0.0)
        val leftmost = if (pageRtl(this)) childCount - 1 else 0
        for (i in 0 until childCount) {
            val axis = getChildAt(i) as Axis
            val span = if (axis === expanded) share else preview
            val x = if (i == leftmost) start else start + track - span
            val left = ExactOrigin.roundHalfUp(x)
            axis.setTrack(x - left, span)
            axis.layout(left, 0, ExactOrigin.roundHalfUp(x + span), height)
        }
    }

    private fun reported(): List<*>? = ctx.store.delivered(entityId)?.attributes?.get("hs_color") as? List<*>

    /**
     * Whether [hs] is [color] as a light may report it back. Most work in xy, and Home Assistant rounds that: a pale color's hue
     * comes back up to 31 degrees off. So it's how far apart the two are on the color wheel, where the saturation is the radius.
     */
    private fun isIt(hs: List<*>?, color: List<Number>): Boolean {
        fun at(c: List<*>): Pair<Double, Double>? {
            val turn = Math.toRadians((c.getOrNull(0) as? Number)?.toDouble() ?: return null)
            val s = (c.getOrNull(1) as? Number)?.toDouble() ?: return null
            return s * cos(turn) to s * sin(turn)
        }
        val (x, y) = hs?.let(::at) ?: return false
        val (u, v) = at(color) ?: return false
        return hypot(x - u, y - v) <= ROUNDED
    }

    /** Whether [hs] came since [sent], from somewhere else. */
    private fun elsewhere(hs: List<*>?): Boolean =
        hs != before && (older + listOfNotNull(sent)).none { isIt(hs, it) }

    private fun checkSent() {
        val now = reported()
        // What the tile shows counts as well: a color picked in More Info stands there before the light reports it.
        val shown = ctx.store[entityId]?.attributes?.get("hs_color") as? List<*>
        val last = sent ?: return
        // What was reported before it went out is no answer, however close the two are: pale colors all are.
        if (now != before && isIt(now, last) || elsewhere(now) || elsewhere(shown)) forget() else before = now
    }

    private fun forget() {
        sent = null
        older = emptyList()
        before = null
        ctx.main.removeCallbacks(forgetSent)
    }

    private fun discard() {
        forget()
        if (showPending) bind(ctx.store[entityId])
    }

    private fun answered(color: List<Number>, ok: Boolean) {
        if (sent !== color) return
        if (!ok) return discard()
        ctx.main.removeCallbacks(forgetSent)
        ctx.main.postDelayed(forgetSent, VitroCardContext.OPTIMISTIC_SETTLE_MS)
        checkSent()
    }

    fun bind(state: EntityState?) {
        if (state == null || state.state == "unavailable") forget() else checkSent()
        val supported = state?.domain == "light" &&
            (state.attributes["supported_color_modes"] as? List<*>)?.any { it in LIGHT_COLOR_MODES } == true
        visibility = if (supported) VISIBLE else GONE
        val enabled = supported && state.state != "unavailable"
        inactive = enabled && !HaStateActive.of(state)
        val hs = (if (showPending) sent else null) ?: state?.attributes?.get("hs_color") as? List<*>
        reportedHue = (hs?.getOrNull(0) as? Number)?.toFloat()
        hue?.bind(reportedHue, enabled)
        saturation?.bind((hs?.getOrNull(1) as? Number)?.toFloat(), enabled)
    }

    private fun send(isHue: Boolean, value: Int) {
        val state = ctx.store[entityId] ?: return
        if (state.state == "unavailable") return
        checkSent()
        val hs = sent ?: state.attributes["hs_color"] as? List<*>
        val color = if (isHue) {
            val sat = (hs?.getOrNull(1) as? Number)?.takeIf {
                it.toDouble() != 0.0 && (sent != null || state.attributes["color_mode"] in LIGHT_COLOR_MODES)
            }
            listOf<Number>(value, sat ?: 100)
        } else {
            listOf<Number>(hs?.getOrNull(0) as? Number ?: 0, value)
        }
        // Use both pending components for the next edit, even before the first state echo.
        val rgb = LightColor.hsvToArgb(color[0].toFloat(), color[1].toFloat() / 100f, 1f)
        val mode = state.attributes["color_mode"]?.takeIf { it in LIGHT_COLOR_MODES } ?: "hs"
        val late = older + listOfNotNull(sent)
        forget()
        sent = color
        older = late
        before = reported()
        // For a call nobody answers. The answer starts a shorter wait.
        ctx.main.postDelayed(forgetSent, 2 * VitroCardContext.OPTIMISTIC_SETTLE_MS)
        ctx.callOptimistic(
            ctx.proposed(entityId, "on", "hs_color" to color, "color_mode" to mode, "rgb_color" to rgbList(rgb)),
            "light", "turn_on", JSONObject().put("entity_id", entityId).put("hs_color", JSONArray(color)),
        ) { ok -> answered(color, ok) }
    }

    private inner class Axis(val isHue: Boolean) : View(ctx.context), DragControl {
        private var trackStart = 0.0
        private var exactWidth = Double.NaN

        fun setTrack(start: Double, span: Double) {
            if (trackStart == start && exactWidth == span) return
            trackStart = start
            exactWidth = span
            invalidate()
        }

        // The first inline slot uses its own measured size (36 or 42 CSS px).
        private val center get() = trackStart + (if (exactWidth.isNaN()) width.toDouble() else exactWidth) / 2
        private val thickness get() = if (exactWidth.isNaN()) height.toFloat() else FEATURE_HEIGHT_CSS * ctx.dp

        private var reported: Float? = null
        private var value = 0f
        private var start = 0f
        private val gradient = Paint(Paint.ANTI_ALIAS_FLAG)
        private val translation = Matrix()
        private var shaderSpan = 0f
        private var shaderInactive = false
        private var shaderHue: Float? = null
        private var shaderFlipped = false
        private val cursor = if (isHue) null else ColorSliderCursor(ctx)
        private val round = RoundClip(this)
        private val window = if (isHue) HueWindow(ctx) else null
        private val mirrored get() = !isHue && pageRtl(this)
        private val trackWidth get() = maxOf(width * 12f * featureColumns / columnSize.coerceAtLeast(1), height * 3f, 1f)

        init {
            SliderAccess.install(this)
            // ha-control-slider; the hue's ha-control-scrubber doesn't.
            if (!isHue) SliderAccess.lockSheet(this)
            contentDescription = if (isHue) HaText.ui("ui.card.light.hue") else HaText.ui("ui.card.light.saturation")
            setOnClickListener {
                if (isEnabled && this !== expanded) {
                    expanded = this
                    updateAxes()
                    requestFocus()
                }
            }
        }

        fun bind(next: Float?, enabled: Boolean) {
            reported = next
            isEnabled = enabled
            if (!enabled) {
                access.cancel()
                touch.stop()
            }
            if (!touch.sliding && !access.editing) value = next ?: 0f
            invalidate()
        }

        private fun preview(next: Float) {
            value = next
            if (isHue) {
                liveHue = next.roundToInt() % 360f
                saturation?.invalidate()
            }
            invalidate()
        }

        private fun finish(next: Int?) {
            if (isHue) {
                liveHue = null
                saturation?.invalidate()
            }
            value = next?.toFloat() ?: reported ?: 0f
            invalidate()
            if (next != null && isEnabled) {
                send(isHue, next)
                VitroAccess.valueChanged(this)
            }
        }

        private val access = AdjustableAccess(
            min = { 0 }, max = { if (isHue) 359 else 100 }, step = { 1 },
            value = { if (isHue) value.roundToInt() % 360 else value.roundToInt() },
            preview = { preview(it.toFloat()) }, commit = { finish(it) }, restore = { finish(null) },
            valueText = { if (isHue) "$it\u00b0" else "$it%" }, mirrored = { mirrored }, wrap = isHue, verticalKeys = !isHue,
        )

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (this === expanded) access.onInitialize(info) else info.className = "android.widget.Button"
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (!isEnabled) return false
            if (this === expanded) access.perform(action, arguments)?.let { return it }
            return super.performAccessibilityAction(action, arguments)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
            (isEnabled && this === expanded && access.keyDown(keyCode)) || super.onKeyDown(keyCode, event)

        override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
            (isEnabled && this === expanded && access.keyUp(event)) || super.onKeyUp(keyCode, event)

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            if (!gainFocus) access.cancel()
        }

        override fun onRtlPropertiesChanged(layoutDirection: Int) {
            super.onRtlPropertiesChanged(layoutDirection)
            invalidate()
        }

        // ha-control-scrubber pans the spectrum under a fixed window. Taps instead move the window
        // to the tapped color. ha-control-slider uses the absolute position for both gestures.
        private fun at(x: Float, panning: Boolean): Float {
            if (!isHue) {
                val fraction = (x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                return (if (mirrored) 1f - fraction else fraction) * 100f
            }
            val offset = if (panning) touch.downX - x else x - center.toFloat()
            return ((start + offset * 360f / trackWidth) % 360f + 360f) % 360f
        }

        private val touch: SliderTouch = SliderTouch(
            this, ctx.dp,
            // Both count from the light's color now: it may have changed since the finger came down.
            slide = { x ->
                if (!panned) start = value
                panned = true
                preview(at(x, true))
                if (!isHue) showValue(ctx, x, HaFormat.formatNumberWithUnit(value.roundToInt(), "%"), SliderBubble.Track.CURSOR)
            },
            drop = { x ->
                if (!panned) start = value
                val result = at(x, panned).roundToInt()
                finish(if (isHue) result % 360 else result)
            },
            cancel = { finish(null) },
        )
        private val box = RectF()

        /** The touch slid, rather than tapped. */
        private var panned = false

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (!isEnabled) return true
            if (this !== expanded) return super.onTouchEvent(event)
            if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                touch.stop()
                panned = false
            }
            touch.on(event)
            return true
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0 || h <= 0) return
            val preview = this !== expanded
            // Pan the repeating spectrum under the marker without rebuilding it on every move.
            val span = if (isHue) trackWidth else w
            val hue = if (isHue) null else liveHue ?: reportedHue
            val flipGradient = !isHue && rtlSaturationGradient && pageRtl(this)
            if (span != shaderSpan || hue != shaderHue || inactive != shaderInactive || flipGradient != shaderFlipped) {
                shaderSpan = span
                shaderHue = hue
                shaderInactive = inactive
                shaderFlipped = flipGradient
                val colors = if (isHue) SPECTRUM else {
                    val end = if (hue == null) Color.rgb(128, 128, 128) else Color.HSVToColor(floatArrayOf(hue % 360f, 1f, 1f))
                    if (flipGradient) intArrayOf(end, Color.WHITE) else intArrayOf(Color.WHITE, end)
                }
                val stops = if (inactive) IntArray(colors.size) { HaColorTempBarView.saturate(colors[it], 0.5f) } else colors
                gradient.shader = LinearGradient(0f, 0f, span, 0f, stops, null, Shader.TileMode.REPEAT)
            }
            if (isHue) {
                val position = if (preview) reportedHue ?: 0f else value
                translation.setTranslate(center.toFloat() - position * span / 360f, 0f)
            } else {
                // HA 2027.1 flips the saturation slider and preview gradient `to left` in RTL; earlier releases keep `to right`
                // while ha-control-slider's value still runs from the right ([mirrored], #3104).
                translation.reset()
            }
            gradient.shader?.setLocalMatrix(translation)
            gradient.alpha = when {
                preview && !isEnabled -> 51
                inactive -> 102
                else -> 255
            }
            box.set(0f, 0f, w, h)
            canvas.save()
            // The hue's window casts its shadow past the corners.
            if (isHue) ctx.featureCorners().draw(canvas, box, ctx.dp, gradient)
            else round.fill(canvas, ctx.featureCorners(), ctx.dp, gradient)
            val handle = !preview && reported != null
            if (window != null && handle) window.draw(canvas, center, h, thickness)
            val fraction = value / 100f
            val position = if (!handle) null else if (mirrored) 1f - fraction else fraction
            cursor?.draw(canvas, w, h, position, trackStart, exactWidth, thickness)
            canvas.restore()
        }
    }

    // ha-control-scrubber's CSS box shadows surround the whole window. A shadow on the
    // stroke alone would also darken the selected hue inside the border.
    private class HueWindow(private val ctx: VitroCardContext) {
        private val dp = ctx.dp
        private val box = RectF()
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * dp
        }
        private val outside = Path()
        private val shadows = arrayOf(shadow(3f, 0x26000000), shadow(2f, 0x4d000000))

        private fun shadow(blur: Float, tint: Int) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            // CSS blur is twice the deviation. Android's radius r gives a deviation of 0.57735r + 0.5.
            setShadowLayer(((blur * dp / 2 - 0.5f) / 0.57735f).coerceAtLeast(0.1f), 0f, dp, tint)
        }

        fun draw(canvas: Canvas, center: Double, h: Float, thickness: Float) {
            val left = ExactOrigin.roundHalfUp(center - thickness / 5.0).toFloat()
            val right = ExactOrigin.roundHalfUp(center + thickness / 5.0).toFloat()
            // `border-radius: min(var(--control-scrubber-border-radius), var(--ha-border-radius-md))`.
            val corners = ctx.featureCorners().atMost(8f)
            box.set(left, 0f, right, h)
            if (!canvas.isHardwareAccelerated || dev.glassworks.platform.Platform.hasHardwareShapeShadows) {
                outside.reset()
                corners.add(outside, box, dp)
                outside.fillType = Path.FillType.INVERSE_WINDING
                canvas.save()
                canvas.clipPath(outside)
                for (paint in shadows) corners.draw(canvas, box, dp, paint)
                canvas.restore()
            }
            // The border's middle, 1 px in: its corners are as much tighter. `min()` takes one value, so they're alike.
            val inner = corners.radii(box.width(), h, dp)
            box.inset(dp, dp)
            canvas.drawRoundRect(box, maxOf(0f, inner[0] - dp), maxOf(0f, inner[1] - dp), border)
        }
    }

    companion object {
        /**
         * How far on the color wheel, of a radius of 100, a light may report off what it was sent: 5.8 at most, over every hue and
         * saturation through hs_to_xy and xy_to_hs of Home Assistant 2026.12.2's util/color.py. A lamp that can't show a
         * strong color reports the nearest it can, which may be further off.
         */
        private const val ROUNDED = 6.0

        private val SPECTRUM = intArrayOf(Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED)
    }
}
