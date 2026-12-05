/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.VitroAccess
import kotlin.math.roundToInt

/**
 * A canvas slider TalkBack and keys reach (API 23 and up). What it tells them and how keys move it is
 * [dev.glassworks.engine.vitro.ui.AdjustableAccess], as for More Info's sliders.
 */
internal object SliderAccess {
    fun install(view: View) {
        view.isFocusable = true
        view.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
    }
}

/**
 * Rounded horizontal slider matching HA 2026's inline `hui-light-brightness-card-feature`:
 * a 42 dp rounded track tinted at 20%, solid filled progress from the left, and a crisp white vertical
 * drag bar inset from the right edge of the fill.
 */
internal class HaHorizontalSliderView(
    private val ctx: VitroCardContext,
    private var accentColor: Int,
    /**
     * HA's `ha-control-slider` geometry, as the tile features draw it: a 12 px track, the value bar a full-width
     * 8 px-rounded rectangle slid so its end sits at `v·W`, or with [showHandle] at `v·S + 2m + 4` (`m` = thickness / 8,
     * `S` = width - 2m - 4), and a 4 px white handle `m` inside that end at half the height. Off, Mushroom's and older
     * sliders keep the plain fill.
     */
    private val haGeometry: Boolean = false,
    private val onCommit: (Float) -> Unit,
) : View(ctx.context) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val clipPath = Path()
    private val bounds = RectF()
    private val handleRect = RectF()
    private var fraction = 0f
    private var active = false

    /**
     * Mushroom's `mushroom-slider`: a 12 px radius, the fill from the left with no indicator (Mushroom shows one only
     * with `showIndicator`, its color-temperature control).
     */
    var mushroom: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /**
     * A Mushroom gradient track (the color-temperature and color controls): drawn across the whole slider, with a
     * white indicator at the value instead of a fill. Null: the plain fill.
     */
    var trackGradient: IntArray? = null
        set(v) { field = v; gradientShader = null; invalidate() }
    private var gradientShader: android.graphics.Shader? = null
    private var gradientWidth = 0f

    /**
     * Mushroom's tilt slider (`mushroom-cover-tilt-position-control`): no fill, the track striped from the right in
     * its 20% color (24 stripes, each wider than the last), and `.slider-track-indicator` at the value. Disabled (an
     * unavailable cover), Mushroom's `.inactive` drops the stripes.
     */
    var tiltStripes: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }
    /** The indicator's white pill, with its shadow layer where one draws ([drawMushroomIndicator]). */
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val stripePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** `show-handle`: the bar keeps room for the handle at 0 (HA's brightness feature while the light is on). */
    var showHandle: Boolean = false
        set(v) { if (field != v) { field = v; invalidate() } }

    /** The track's color while off: `--state-inactive-color`, or the unavailable color. */
    var inactiveColor: Int = ctx.theme.stateInactiveColor
        set(v) { if (field != v) { field = v; invalidate() } }
    private var dragging = false

    /** Where the fill is heading: the last value set or dragged to, even while it is still animating there. */
    private var targetFraction = 0f
    private var targetColor = accentColor
    private var fractionAnimator: ValueAnimator? = null
    private var colorAnimator: ValueAnimator? = null

    /** The level (0..1) the slider shows, or is animating to. */
    val value: Float get() = targetFraction

    /** Re-tints the fill, e.g. when a light's RGB color or color temperature changes; cross-fades over 180 ms. */
    fun setAccentColor(color: Int) {
        if (color == targetColor) return
        targetColor = color
        colorAnimator?.cancel()
        val from = accentColor
        colorAnimator = HaMotion.run(this, COLOR_MS) { t ->
            accentColor = HaMotion.lerpColor(from, color, t)
            invalidate()
        }
    }

    /** The latest value bound from Home Assistant, kept during a drag so a cancelled one goes back to it. */
    private var boundFraction = 0f
    private var boundActive = false

    /** Moves the fill to [value]: animated over 160 ms on screen, snapped before attach. Held back mid-drag. */
    fun setValue(value: Float, active: Boolean) {
        boundFraction = value.coerceIn(0f, 1f)
        boundActive = active
        // A drag or a key edit keeps what it shows until it ends.
        if (dragging || access.editing) return
        val clamped = value.coerceIn(0f, 1f)
        if (clamped == targetFraction && active == this.active) return
        this.active = active
        if (clamped == targetFraction) {
            invalidate()
            return
        }
        targetFraction = clamped
        // A new value from HA: TalkBack reads it, as it would a SeekBar's.
        dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        fractionAnimator?.cancel()
        val from = fraction
        fractionAnimator = HaMotion.run(this, VALUE_MS) { t ->
            fraction = HaMotion.lerp(from, clamped, t)
            invalidate()
        }
    }

    private fun dragTo(x: Float, w: Float) {
        fractionAnimator?.cancel()
        fractionAnimator = null
        fraction = (x / w).coerceIn(0f, 1f)
        targetFraction = fraction
        active = fraction > 0f
        invalidate()
    }

    override fun onDetachedFromWindow() {
        fractionAnimator?.cancel()
        fractionAnimator = null
        colorAnimator?.cancel()
        colorAnimator = null
        fraction = targetFraction
        accentColor = targetColor
        super.onDetachedFromWindow()
    }

    init {
        SliderAccess.install(this)
    }

    /**
     * TalkBack and keys: a 0–100 % slider, as HA's `ha-control-slider` is. A key edit is sent when its key comes up, as
     * a drag is when it's let go (HA's `keyup`); TalkBack's steps are sent at once.
     */
    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { 0 }, max = { 100 }, step = { 1 },
        value = { Math.round(targetFraction * 100f) },
        preview = { v ->
            fractionAnimator?.cancel()
            fractionAnimator = null
            fraction = v / 100f
            targetFraction = fraction
            active = v > 0
            invalidate()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { v -> onCommit(v / 100f) },
        // A cancelled key or focus gone mid-edit: back to HA's value, nothing sent.
        restore = { setValue(boundFraction, boundActive) },
    )

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
        access.perform(action, arguments) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyDown(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    /**
     * Disabled mid-drag (the entity went unavailable): the drag ends as a cancel does, sending nothing, so the value
     * Home Assistant reports later is shown again. Android keeps a custom view's drag state when it's disabled.
     */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled && dragging) {
            dragging = false
            parent?.requestDisallowInterceptTouchEvent(false)
            setValue(boundFraction, boundActive)
            invalidate()
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Disabled (an unavailable entity): no drag and nothing sent.
        if (!isEnabled) return false
        val w = width.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                dragTo(event.x, w)
                return true
            }
            // Only a live drag moves or sends: one cancelled meanwhile (the entity went unavailable, then came back
            // while the finger stayed down) ignores the rest of its touch stream until a fresh press.
            MotionEvent.ACTION_MOVE -> {
                if (!dragging) return false
                dragTo(event.x, w)
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) return false
                dragTo(event.x, w)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                onCommit(fraction)
                // TalkBack reads the value the drag left (HA's bind that follows matches it, so it says nothing).
                dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                // Nothing was sent: drop the preview and show the value Home Assistant reported.
                setValue(boundFraction, boundActive)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val r = (if (haGeometry || mushroom) 12f else 10f) * ctx.dp
        bounds.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(bounds, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        // ha-control-slider: the track is the slider's color at 20%; off, that's the state's inactive color.
        trackPaint.color = CardSurface.withAlpha(if (active) accentColor else inactiveColor, 0.20f)
        canvas.drawRect(bounds, trackPaint)
        if (haGeometry) {
            if (active) {
                val m = h / 8f
                val hs = 4f * ctx.dp
                val v = fraction.coerceIn(0f, 1f)
                val end = if (showHandle) v * (w - 2f * m - hs) + 2f * m + hs else v * w
                fillPaint.color = accentColor
                val br = 8f * ctx.dp
                canvas.drawRoundRect(end - w, 0f, end, h, br, br, fillPaint)
                handleRect.set(end - m - hs, h / 4f, end - m, h * 3f / 4f)
                canvas.drawRoundRect(handleRect, hs, hs, handlePaint)
            }
            canvas.restore()
            return
        }
        val fillW = (w * fraction).coerceIn(0f, w)
        val gradient = trackGradient
        if (mushroom && tiltStripes) {
            val color = if (active) accentColor else inactiveColor
            if (isEnabled) drawTiltStripes(canvas, w, h, color)
            drawMushroomIndicator(canvas, w, h, color)
        } else if (mushroom && gradient != null) {
            if (gradientShader == null || gradientWidth != w) {
                gradientShader = android.graphics.LinearGradient(0f, 0f, w, 0f, gradient, null, android.graphics.Shader.TileMode.CLAMP)
                gradientWidth = w
            }
            fillPaint.shader = gradientShader
            canvas.drawRect(bounds, fillPaint)
            fillPaint.shader = null
            if (active) {
                // .slider-track-indicator: a 4 px white bar at the value, half the height.
                val iw = 4f * ctx.dp
                val x = (w * fraction).coerceIn(iw, w - iw)
                handleRect.set(x - iw / 2f, h / 4f, x + iw / 2f, h * 3f / 4f)
                canvas.drawRoundRect(handleRect, iw / 2f, iw / 2f, handlePaint)
            }
        } else if (mushroom) {
            // .slider-track-active: the color itself (the inactive one while off) over the 20% track.
            fillPaint.color = if (active) accentColor else inactiveColor
            if (fillW > 0f) canvas.drawRect(0f, 0f, fillW, h, fillPaint)
        } else if (fillW > 0f) {
            fillPaint.color = accentColor
            canvas.drawRect(0f, 0f, fillW, h, fillPaint)
            val barW = 3.5f * ctx.dp
            val barH = (h * 0.48f).coerceAtLeast(10f * ctx.dp)
            val barRight = (fillW - 8f * ctx.dp).coerceAtLeast(barW + 2f * ctx.dp)
            handleRect.set(barRight - barW, (h - barH) / 2f, barRight, (h + barH) / 2f)
            canvas.drawRoundRect(handleRect, barW / 2f, barW / 2f, handlePaint)
        }
        canvas.restore()
    }

    /**
     * The tilt control's `--gradient`: `-webkit-linear-gradient(right, …)` (it starts at the right edge) with Mushroom's
     * 24 hard stripes of `--slider-bg-color`, the i-th from `i/24` to `i/24 + i/24² · 0.8 + 0.2/24` of the width.
     */
    private fun drawTiltStripes(canvas: Canvas, w: Float, h: Float, color: Int) {
        stripePaint.color = CardSurface.withAlpha(color, 0.20f)
        for (i in 0 until TILT_STRIPES) {
            val from = i.toFloat() / TILT_STRIPES
            val to = from + i / (TILT_STRIPES.toFloat() * TILT_STRIPES) * (1f - TILT_STRIPE_MIN) + TILT_STRIPE_MIN / TILT_STRIPES
            canvas.drawRect(w * (1f - to), 0f, w * (1f - from), h, stripePaint)
        }
    }

    /**
     * mushroom-slider's `.slider-track-indicator`: a 10 px white pill the height of the slider at `value · (W - 10 px)`,
     * 3 px corners and a `0 1px 3px rgba(0,0,0,.12)` shadow, with a 2 x 20 px bar of the main color centered in it.
     */
    private fun drawMushroomIndicator(canvas: Canvas, w: Float, h: Float, color: Int) {
        val iw = 10f * ctx.dp
        val left = fraction.coerceIn(0f, 1f) * (w - iw).coerceAtLeast(0f)
        handleRect.set(left, 0f, left + iw, h)
        val r = 3f * ctx.dp
        // The box shadow: a blurred shadow layer (a 3 px CSS blur) where the canvas draws one (a hardware canvas from
        // API 28, any software one), else a 1 px band under the pill.
        if (dev.glassworks.platform.Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated) {
            pillPaint.setShadowLayer(1.73f * ctx.dp, 0f, 1f * ctx.dp, SHADOW)
        } else {
            pillPaint.clearShadowLayer()
            stripePaint.color = SHADOW
            canvas.drawRoundRect(handleRect.left, handleRect.top + ctx.dp, handleRect.right, handleRect.bottom + ctx.dp, r, r, stripePaint)
        }
        canvas.drawRoundRect(handleRect, r, r, pillPaint)
        val bw = 2f * ctx.dp
        val bh = (20f * ctx.dp).coerceAtMost(h)
        val cx = handleRect.centerX()
        fillPaint.color = color
        canvas.drawRoundRect(cx - bw / 2f, (h - bh) / 2f, cx + bw / 2f, (h + bh) / 2f, bw / 2f, bw / 2f, fillPaint)
    }

    private companion object {
        const val VALUE_MS = 160L
        const val COLOR_MS = 180L
        const val TILT_STRIPES = 24
        const val TILT_STRIPE_MIN = 0.2f
        /** `rgba(0, 0, 0, 0.12)`. */
        const val SHADOW = 0x1F000000
    }
}

/**
 * HA 2026's inline `light-color-temp` tile feature: a 10 dp rounded warm-to-cool Kelvin gradient
 * (#FF9329 → #FFFDF7 → #A6C8FF) with a white vertical handle; releasing calls back with the picked Kelvin.
 */
internal class HaColorTempBarView(
    private val ctx: VitroCardContext,
    private val onCommit: (Int) -> Unit,
) : View(ctx.context) {
    private val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val handleShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x33000000
    }
    private val bounds = RectF()
    private val handleRect = RectF()
    private var shaderWidth = -1f
    private var minK = DEFAULT_MIN_K
    private var maxK = DEFAULT_MAX_K
    private var fraction = 0.5f
    private var hasValue = false
    private var dragging = false

    /** What HA last reported (kept during a drag, which ignores it): a cancelled drag goes back to it. */
    private var reported: (() -> Unit)? = null

    fun bind(minKelvin: Int, maxKelvin: Int, kelvin: Int?, on: Boolean) {
        val apply = {
            val before = if (hasValue) kelvinAt(fraction) else null
            minK = minKelvin
            maxK = maxKelvin.coerceAtLeast(minKelvin + 1)
            hasValue = on && kelvin != null
            if (kelvin != null) fraction = ((kelvin - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
            alpha = if (on) 1f else 0.5f
            invalidate()
            // A new value from HA: TalkBack reads it, as it would a SeekBar's.
            if (hasValue && kelvinAt(fraction) != before) dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        }
        reported = apply
        // A drag or a key edit keeps what it shows until it ends, but takes HA's new limits: a key edit keeps its
        // Kelvin (within them), a drag its place on the bar. The release sends a value inside the limits HA has now.
        if (dragging || access.editing) {
            val k = kelvinAt(fraction)
            minK = minKelvin
            maxK = maxKelvin.coerceAtLeast(minKelvin + 1)
            if (access.editing) fraction = ((k - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
            invalidate()
        } else {
            apply()
        }
    }

    private fun kelvinAt(frac: Float): Int = (minK + frac * (maxK - minK)).roundToInt().coerceIn(minK, maxK)

    init {
        SliderAccess.install(this)
    }

    /**
     * TalkBack and keys: the color temperature in Kelvin, an arrow a hundredth of the range (as More Info's). A key
     * edit is sent when its key comes up, as a drag is when it's let go; TalkBack's steps are sent at once.
     */
    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { minK }, max = { maxK }, step = { maxOf(1, (maxK - minK) / 100) },
        value = { kelvinAt(fraction) },
        preview = { k ->
            hasValue = true
            fraction = ((k - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
            invalidate()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { k -> onCommit(k) },
        // A cancelled key or focus gone mid-edit: back to what HA reported, nothing sent.
        restore = { reported?.invoke() ?: invalidate() },
        valueText = { k -> "$k K" },
    )

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
        access.perform(action, arguments) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyDown(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    /** Disabled mid-drag (the light went unavailable): the drag ends as a cancel does, sending nothing. */
    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled && dragging) {
            dragging = false
            parent?.requestDisallowInterceptTouchEvent(false)
            reported?.invoke() ?: invalidate()
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Disabled (an unavailable light): no drag and nothing sent, as HA's disabled slider.
        if (!isEnabled) return false
        val w = width.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                hasValue = true
                fraction = (event.x / w).coerceIn(0f, 1f)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                // A drag cancelled meanwhile (disabled mid-drag) sends nothing.
                if (!dragging) return false
                fraction = (event.x / w).coerceIn(0f, 1f)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                invalidate()
                onCommit(kelvinAt(fraction))
                // TalkBack reads the value the drag left (HA's bind that follows matches it, so it says nothing).
                dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                // Nothing was sent: back to the value (and handle) HA reported, as HaHorizontalSliderView does.
                reported?.invoke() ?: invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        if (w != shaderWidth) {
            shaderWidth = w
            gradientPaint.shader = android.graphics.LinearGradient(
                0f, 0f, w, 0f,
                intArrayOf(WARM, MID, COOL), floatArrayOf(0f, 0.5f, 1f),
                android.graphics.Shader.TileMode.CLAMP,
            )
        }
        val r = 10f * ctx.dp
        bounds.set(0f, 0f, w, h)
        canvas.drawRoundRect(bounds, r, r, gradientPaint)
        if (!hasValue) return
        val barW = 4f * ctx.dp
        val barH = (h * 0.56f).coerceAtLeast(12f * ctx.dp)
        // At most half the width: on a tile narrower than two insets the range would run backwards (and throw).
        val inset = minOf(8f * ctx.dp, w / 2f)
        val cx = (inset + fraction * (w - 2f * inset)).coerceIn(inset, w - inset)
        handleRect.set(cx - barW / 2f - 1f * ctx.dp, (h - barH) / 2f - 1f * ctx.dp, cx + barW / 2f + 1f * ctx.dp, (h + barH) / 2f + 1f * ctx.dp)
        canvas.drawRoundRect(handleRect, barW, barW, handleShadow)
        handleRect.set(cx - barW / 2f, (h - barH) / 2f, cx + barW / 2f, (h + barH) / 2f)
        canvas.drawRoundRect(handleRect, barW / 2f, barW / 2f, handlePaint)
    }

    companion object {
        const val DEFAULT_MIN_K = 2000
        const val DEFAULT_MAX_K = 6500
        private const val WARM = 0xFFFF9329.toInt()
        private const val MID = 0xFFFFFDF7.toInt()
        private const val COOL = 0xFFA6C8FF.toInt()
    }
}
