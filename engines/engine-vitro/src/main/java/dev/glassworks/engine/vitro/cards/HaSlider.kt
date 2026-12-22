/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.graphics.BlurMaskFilter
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
import dev.glassworks.engine.vitro.ui.ExactOrigin
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.engine.vitro.ui.pageRtl
import dev.glassworks.platform.Platform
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
    /**
     * `ha-control-slider`'s `inverted`: the bar shows `1 - value` (HA's cover position, whose bar is the part the cover
     * still covers). [setValue], [value] and [onCommit] keep the value itself; only the drawing and the drag flip.
     */
    private val inverted: Boolean = false,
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

    /**
     * The bar stays drawn at any value, a drag to the start included: HA draws `.slider-track-bar` whenever the slider has
     * a value (the cover position and the volume), where the brightness feature hides it while the light is off.
     */
    var keepBar: Boolean = false

    /** The track's color while off: `--state-inactive-color`, or the unavailable color. */
    var inactiveColor: Int = ctx.theme.stateInactiveColor
        set(v) { if (field != v) { field = v; invalidate() } }

    // Remainders of a bottom tile feature's left and right edges. Its bottom has the same inset as its right.
    private var leftRemainder = 0f
    private var rightRemainder = 0f

    fun tileEdges(left: Float, right: Float) {
        if (leftRemainder == left && rightRemainder == right) return
        leftRemainder = left
        rightRemainder = right
        invalidate()
    }

    /** Explicit `--control-slider-background` when it differs from [accentColor] (e.g. `target-temperature` slider). */
    var trackColor: Int? = null
        set(v) { if (field != v) { field = v; invalidate() } }
    private var dragging = false

    /** The entity's own values, which TalkBack reads and keys step through; none for a plain percentage. */
    var scale: SliderScale? = null
        set(v) {
            field = v
            if (dragging) return
            if (!access.editing) { exact = v?.value; return }
            // New limits while a key is held: its value stays, and its place on the track moves.
            val e = exact ?: return
            if (v == null) return
            fraction = shown(v.fractionOf(e))
            targetFraction = fraction
            invalidate()
        }

    /**
     * The scale's value itself: the entity's ([SliderScale.value]) until a key or TalkBack moves it, then theirs until HA
     * answers. Null once a finger has it: only the track's fraction knows a drag's.
     */
    private var exact: Double? = null

    /** The scale's value the slider shows or is heading to; null without one. */
    private fun scaleValue(): Double? = exact ?: scale?.takeIf { active }?.valueAt(shown(targetFraction))

    /** Where the scale counts its steps from: [scaleValue], or the range's start. */
    private fun SliderScale.at(): Double = bounded(exact ?: valueAt(shown(targetFraction)))

    /** Where the fill is heading: the last value set or dragged to, even while it is still animating there. */
    private var targetFraction = 0f
    private var targetColor = accentColor
    private var fractionAnimator: ValueAnimator? = null
    private var colorAnimator: ValueAnimator? = null

    /** The level (0..1) the slider shows, or is animating to. */
    val value: Float get() = shown(targetFraction)

    /** A value as the bar draws it ([inverted] flips it), and back: the same flip both ways. */
    private fun shown(v: Float): Float = if (inverted) 1f - v else v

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
        exact = scale?.value
        val clamped = shown(value.coerceIn(0f, 1f))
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

    /**
     * ha-control-slider in a right-to-left language (frontend 20261125.1): `_isVisuallyInverted()` is `inverted` XOR
     * `dir === "rtl"` and `.slider:dir(rtl) .slider-track-bar` sits at the right, its handle on its left, so the bar is
     * the left-to-right one mirrored, its drag too; the colour-temperature and tilt gradients flip with it (their
     * `:dir(rtl)` rules). Mushroom's slider (shared/slider.ts) has no RTL rule: it stays left to right.
     */
    private val mirrored: Boolean get() = !mushroom && pageRtl(this)

    /** A direction resolved after the first draw (a host turned right to left): drawn again, mirrored or not. */
    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        invalidate()
    }

    private fun dragTo(x: Float, w: Float) {
        exact = null
        fractionAnimator?.cancel()
        fractionAnimator = null
        fraction = ((if (mirrored) w - x else x) / w).coerceIn(0f, 1f)
        targetFraction = fraction
        active = fraction > 0f || keepBar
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
        min = { 0 }, max = { scale?.let { it.steps(it.at()) } ?: 100 }, step = { 1 },
        mirrored = { mirrored },
        scrollsByStep = { scale != null },
        value = { scale?.let { it.index(it.at()) } ?: Math.round(shown(targetFraction) * 100f) },
        preview = { v ->
            fractionAnimator?.cancel()
            fractionAnimator = null
            exact = scale?.moved(scaleValue(), v)
            fraction = shown(exact?.let { scale?.fractionOf(it) } ?: (v / 100f))
            targetFraction = fraction
            active = fraction > 0f || keepBar
            invalidate()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { v ->
            val value = scale?.at()
            if (value != null) scale?.set?.invoke(value) else onCommit(v / 100f)
        },
        // A cancelled key or focus gone mid-edit: back to HA's value, nothing sent.
        restore = { setValue(boundFraction, boundActive) },
    )

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
        val text = scale?.text(scaleValue()) ?: return
        if (Platform.hasStateDescription) VitroAccess.Api30.setStateDescription(info, text)
        // Before Android 11 there's no text for a value: it follows the name, as the number buttons' does.
        else info.contentDescription = "$contentDescription, $text"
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
                onCommit(shown(fraction))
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
        // Right to left: everything below drawn mirrored ([mirrored]).
        if (mirrored) canvas.scale(-1f, 1f, w / 2f, 0f)
        // ha-control-slider: the track is the slider's color at 20%; off, that's the state's inactive color.
        trackPaint.color = CardSurface.withAlpha(trackColor ?: if (active) accentColor else inactiveColor, 0.20f)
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
                if (showHandle) {
                    // ha-control-slider.ts:641-646 centers the 50%-high ::after in the unsnapped bar.
                    // Snap both edges, so a 31.5 px handle can span 32 full rows without moving the fill.
                    val origin = if (mirrored) -rightRemainder else leftRemainder
                    val x = end - m - hs + origin + v * (rightRemainder - leftRemainder)
                    handleRect.set(
                        Math.round(x).toFloat(), Math.round(h / 4f + rightRemainder).toFloat(),
                        Math.round(x + hs).toFloat(), Math.round(h * 3f / 4f + rightRemainder).toFloat(),
                    )
                } else {
                    handleRect.set(end - m - hs, h / 4f, end - m, h * 3f / 4f)
                }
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
                // Kept an indicator's width inside each end; a track too narrow for that (under 8 dp) centers it.
                val x = if (w >= 2f * iw) (w * fraction).coerceIn(iw, w - iw) else w / 2f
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
 * HA's `light-color-temp` tile feature (frontend 20261125.1, `hui-light-color-temp-card-feature.ts`): an
 * `ha-control-slider` in `cursor` mode. The track is `generateColorTemperatureGradient(min, max)` at full strength,
 * 12 px rounded with an `inset 0 1px 3px rgba(0,0,0,.08)` shadow; a light that's off (and not unavailable) draws it
 * through `saturate(0.5)` at 40%. With a value, the cursor: a white box a quarter of the height wide at
 * `value · (W − cursor)`, 4 px corners, a `0 2px 5px rgba(0,0,0,.2)` shadow, and a 4 px `--secondary-text-color` bar
 * half its height in the middle. Releasing calls back with the Kelvin there (the slider's step is 1). Disabled while
 * the light is unavailable: no drag and nothing sent.
 */
internal class HaColorTempBarView(
    private val ctx: VitroCardContext,
    private val onCommit: (Int) -> Unit,
) : View(ctx.context) {
    private val gradientPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cursor = ColorSliderCursor(ctx)
    /** What [gradientPaint]'s shader was built for: the width, the Kelvin range and `.inactive`. */
    private var shaderWidth = -1f
    private var shaderMin = 0
    private var shaderMax = 0
    private var shaderInactive = false
    private var minK = DEFAULT_MIN_K
    private var maxK = DEFAULT_MAX_K
    private var fraction = 0.5f
    private var hasValue = false
    private var inactive = false
    private var dragging = false

    /** What HA last reported (kept during a drag, which ignores it): a cancelled drag goes back to it. */
    private var reported: (() -> Unit)? = null

    /**
     * [kelvin] (null: no cursor) between the light's [minKelvin] and [maxKelvin]; [active] is HA's `stateActive`,
     * [disabled] the light being unavailable.
     */
    fun bind(minKelvin: Int, maxKelvin: Int, kelvin: Int?, active: Boolean, disabled: Boolean) {
        isEnabled = !disabled
        val apply = {
            val before = if (hasValue) kelvinAt(fraction) else null
            minK = minKelvin
            maxK = maxKelvin.coerceAtLeast(minKelvin + 1)
            hasValue = kelvin != null
            if (kelvin != null) fraction = ((kelvin - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
            inactive = !active && !disabled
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
        mirrored = { mirrored },
        value = { kelvinAt(fraction) },
        preview = { k ->
            hasValue = true
            fraction = ((k - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
            invalidate()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { k -> if (isEnabled) onCommit(k) },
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

    /**
     * Right to left, as ha-control-slider draws it: hui-light-color-temp-card-feature's `ha-control-slider:dir(rtl)`
     * gradient runs `to left`, the cursor sits at `(1 - v)·(W - cursor)`, and a drag and the arrow keys map mirrored.
     */
    private val mirrored: Boolean get() = pageRtl(this)

    /** A direction resolved after the first draw: drawn again. */
    override fun onRtlPropertiesChanged(layoutDirection: Int) {
        super.onRtlPropertiesChanged(layoutDirection)
        invalidate()
    }

    /** Where [x] falls across the width, as ha-control-slider reads it: from the right in RTL. */
    private fun fractionAt(x: Float, w: Float): Float = ((if (mirrored) w - x else x) / w).coerceIn(0f, 1f)

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        // Disabled (an unavailable light): no drag and nothing sent, as HA's disabled slider.
        if (!isEnabled) return false
        val w = width.toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    dragging = true
                } else if (!dragging) {
                    return false
                }
                hasValue = true
                // ha-control-slider's `_getPercentageFromEvent`: where the finger is across the whole width.
                fraction = fractionAt(event.x, w)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                // A drag cancelled meanwhile (disabled mid-drag) sends nothing.
                if (!dragging) return false
                fraction = fractionAt(event.x, w)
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
                // Nothing was sent: back to the value (and cursor) HA reported, as HaHorizontalSliderView does.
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
        if (w != shaderWidth || minK != shaderMin || maxK != shaderMax || inactive != shaderInactive) {
            shaderWidth = w
            shaderMin = minK
            shaderMax = maxK
            shaderInactive = inactive
            val stops = gradientStops(minK, maxK)
            val colors = IntArray(stops.size) { i -> if (inactive) saturate(stops[i], INACTIVE_SATURATION) else stops[i] }
            gradientPaint.shader = LinearGradient(0f, 0f, w, 0f, colors, FloatArray(stops.size) { it / (stops.size - 1f) }, Shader.TileMode.CLAMP)
        }
        // `.inactive`: --control-slider-background-opacity 0.4.
        gradientPaint.alpha = if (inactive) (0.4f * 255).roundToInt() else 255
        val r = 12f * ctx.dp
        // Right to left ([mirrored]): the whole bar drawn mirrored, its gradient `to left` and its cursor at `(1 - v)`.
        val flip = mirrored
        if (flip) {
            canvas.save()
            canvas.scale(-1f, 1f, w / 2f, 0f)
        }
        // Antialiased rounded gradient outside the 1-bit stencil clipPath so the outer corners match GeckoView.
        canvas.drawRoundRect(0f, 0f, w, h, r, r, gradientPaint)
        cursor.draw(canvas, w, h, if (hasValue) fraction else null)
        if (flip) canvas.restore()
    }

    companion object {
        /** HA's `DEFAULT_MIN_KELVIN` and `DEFAULT_MAX_KELVIN` (`common/color/convert-light-color.ts`). */
        const val DEFAULT_MIN_K = 2700
        const val DEFAULT_MAX_K = 6500
        private const val INACTIVE_SATURATION = 0.5f

        /**
         * `generateColorTemperatureGradient(min, max)` (`light-color-temp-picker.ts`): eleven evenly spaced stops, each
         * `rgb2hex(temperature2rgb(min + i · (max − min) / 10))`.
         */
        fun gradientStops(min: Int, max: Int): IntArray {
            val step = (max - min) / 10.0
            return IntArray(11) { i ->
                val (r, g, b) = temperatureToRgb(min + step * i)
                Color.rgb(r, g, b)
            }
        }

        /** HA's `temperature2rgb` (`common/color/convert-light-color.ts`), each channel rounded as JavaScript does. */
        fun temperatureToRgb(kelvin: Double): Triple<Int, Int, Int> {
            val t = kelvin / 100.0
            val red = if (t <= 66) 255.0 else (329.698727446 * Math.pow(t - 60, -0.1332047592)).coerceIn(0.0, 255.0)
            val green = (if (t <= 66) 99.4708025861 * Math.log(t) - 161.1195681661 else 288.1221695283 * Math.pow(t - 60, -0.0755148492))
                .coerceIn(0.0, 255.0)
            val blue = when {
                t >= 66 -> 255.0
                t <= 19 -> 0.0
                else -> (138.5177312231 * Math.log(t - 10) - 305.0447927307).coerceIn(0.0, 255.0)
            }
            fun round(v: Double) = Math.floor(v + 0.5).toInt()
            return Triple(round(red), round(green), round(blue))
        }

        /** CSS `saturate(s)` on [c]: Filter Effects' matrix, the same luminance weights as Android's ColorMatrix. */
        fun saturate(c: Int, s: Float): Int {
            val m = android.graphics.ColorMatrix().apply { setSaturation(s) }.array
            val r = Color.red(c).toFloat()
            val g = Color.green(c).toFloat()
            val b = Color.blue(c).toFloat()
            fun ch(row: Int) = (m[row * 5] * r + m[row * 5 + 1] * g + m[row * 5 + 2] * b + m[row * 5 + 4]).roundToInt().coerceIn(0, 255)
            return Color.argb(Color.alpha(c), ch(0), ch(1), ch(2))
        }
    }
}

/** The inset shadow and optional cursor of HA's color temperature and saturation sliders. */
internal class ColorSliderCursor(private val ctx: VitroCardContext) {
    private val cursorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val insetPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = INSET_SHADOW
    }
    private var insetBlur: BlurMaskFilter? = null
    private var insetBlurRadius = -1f
    private val clipPath = Path()
    private val insetPath = Path()
    private val bounds = RectF()
    private val cursorRect = RectF()

    fun draw(
        canvas: Canvas, w: Float, h: Float, fraction: Float?,
        trackStart: Double = 0.0, exactWidth: Double = Double.NaN, thickness: Float = h,
    ) {
        val r = 12f * ctx.dp
        bounds.set(0f, 0f, w, h)
        clipPath.reset()
        clipPath.addRoundRect(bounds, r, r, Path.Direction.CW)
        canvas.save()
        canvas.clipPath(clipPath)
        // `--control-slider-inset-shadow`: the shadow the slider's outside casts into it, 1 px down, blurred 3 px.
        // Drawn with BlurMaskFilter at 8% black (rather than an opaque black shape + setShadowLayer) so hardware
        // Skia never bleeds a 50% black fringe along y = 0 inside the clipPath.
        val shadows = dev.glassworks.platform.Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated
        if (shadows) {
            val pad = 8f * ctx.dp
            insetPath.reset()
            insetPath.fillType = Path.FillType.EVEN_ODD
            insetPath.addRect(-pad, -pad, w + pad, h + pad, Path.Direction.CW)
            insetPath.addRoundRect(bounds, r, r, Path.Direction.CW)
            val blur = 1.73f * ctx.dp
            if (blur != insetBlurRadius) {
                insetBlurRadius = blur
                insetBlur = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
            }
            insetPaint.maskFilter = insetBlur
            canvas.save()
            canvas.translate(0f, 1f * ctx.dp)
            canvas.drawPath(insetPath, insetPaint)
            canvas.restore()
        }
        if (fraction != null) {
            // `.slider-track-cursor`: --cursor-size = thickness / 4, left = value · (100% − cursor).
            val cs = thickness / 4f
            // The tile snaps the white cursor and its centered bar separately from the same CSS box.
            val snap = !exactWidth.isNaN()
            val value = fraction.coerceIn(0f, 1f)
            val left = if (snap) trackStart + value * (exactWidth - cs) else (value * (w - cs)).toDouble()
            fun edge(x: Double) = if (snap) ExactOrigin.roundHalfUp(x).toFloat() else x.toFloat()
            cursorRect.set(edge(left), 0f, edge(left + cs), h)
            val cr = minOf(4f * ctx.dp, r)
            if (shadows) cursorPaint.setShadowLayer(2.89f * ctx.dp, 0f, 2f * ctx.dp, CURSOR_SHADOW) else cursorPaint.clearShadowLayer()
            canvas.drawRoundRect(cursorRect, cr, cr, cursorPaint)
            // `:after`: 4 px wide, half the height, centered, in --secondary-text-color.
            val hs = 4f * ctx.dp
            barPaint.color = ctx.theme.secondaryTextColor
            val cx = if (snap) left + cs / 2 else cursorRect.centerX().toDouble()
            canvas.drawRoundRect(edge(cx - hs / 2), h / 4f, edge(cx + hs / 2), h * 3f / 4f, hs, hs, barPaint)
        }
        canvas.restore()
    }

    companion object {
        /** `rgba(0, 0, 0, 0.08)` and `rgba(0, 0, 0, 0.2)`. */
        private const val INSET_SHADOW = 0x14000000
        private const val CURSOR_SHADOW = 0x33000000
    }
}
