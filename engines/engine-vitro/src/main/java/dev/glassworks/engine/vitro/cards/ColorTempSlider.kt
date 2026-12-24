/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.platform.Platform

/**
 * HA's color temperature slider (`light-color-temp-picker` / `ha-control-slider` with `mode="cursor"`, vertical,
 * inverted): a 36 dp rounded pill running from warm amber at the top (the light's minimum Kelvin) to cool sky blue at
 * the bottom (its maximum), marked by a full-width white band a quarter of the slider's thickness tall (`--cursor-size`)
 * with a centered 50% × 4 dp line in `--secondary-text-color`, staying inside both ends. Without a temperature
 * ([setKelvin] with null: the light is off, or shows a color) there's no band, as `ha-control-slider` draws no cursor.
 */
internal class ColorTempSliderView(
    context: Context,
    private val minK: Int,
    private val maxK: Int,
    handleColor: Int = DEFAULT_HANDLE_COLOR,
) : View(context) {
    private val dp = resources.displayMetrics.density
    private val rect = RectF()
    private val clip = Path()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val band = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val handle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = handleColor }
    private val bandRect = RectF()
    private val handleRect = RectF()
    private var shadowHw: Boolean? = null
    private var kelvin: Int? = null
    private val lowest = minOf(minK, maxK)
    private val highest = maxOf(minK, maxK)

    /** Where the bar is drawn (0 = top), animated towards [kelvin]'s place. */
    private var shown = 0f
    private var animator: ValueAnimator? = null

    var dragging = false
        private set

    /** A drag or a key edit is under way: what the slider and its caption show is the user's, not HA's. */
    val adjusting: Boolean get() = dragging || access.editing
    var onChange: ((Int) -> Unit)? = null
    var onRelease: ((Int) -> Unit)? = null

    /**
     * `_ctColorCursorMoved`: the temperature under a moving finger, at most every half second ([LivePick]). A key held
     * down sends on release alone, unlike HA's: focus leaving drops the edit here, and a value sent can't be taken back.
     */
    var onPreview: ((Int) -> Unit)? = null
    private var previewed: Int? = null
    private val live = LivePick(this) { if (dragging && isEnabled) kelvin?.let { onPreview?.invoke(it) } }

    /** TalkBack and keys: a Kelvin slider; an arrow moves it 1 K, `ha-control-slider`'s step here. */
    private val access = dev.glassworks.engine.vitro.ui.AdjustableAccess(
        min = { lowest }, max = { highest }, step = { 1 },
        value = { kelvin ?: lowest },
        preview = { k ->
            animator?.cancel()
            kelvin = k
            shown = fractionOf(k, minK, maxK)
            invalidate()
            onChange?.invoke(k)
            showBubble()
            dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        },
        commit = { k ->
            bubble?.hide(BUBBLE_AFTER_KEY_MS)
            onRelease?.invoke(k)
        },
        // Back to HA's value, caption included (onChange), as a cancelled drag does: nothing is sent.
        restore = ::restore,
        // In kelvin, as the caption reads it, not as a percentage of the range.
        valueText = { k -> if (kelvin == null) HaText.ui("state.default.unknown") else says(k) },
    )

    /** The value beside it while it moves ([SliderBubble]). */
    var bubble: SliderBubble? = null
    private val pan = PanStart(this)

    private fun says(k: Int) = HaFormat.formatNumberWithUnit(k, "K")

    private fun showBubble() {
        // `inverted`: the warm end, at the top, is the lowest.
        kelvin?.let { bubble?.show(says(it), 1f - fractionOf(it, minK, maxK), SliderBubble.Track.CURSOR) }
    }

    init {
        isFocusable = true
    }

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        access.onInitialize(info)
        // `ha-control-slider`: an unknown value isn't announced as the lowest one.
        if (kelvin == null) {
            info.rangeInfo = null
            if (!dev.glassworks.platform.Platform.hasStateDescription) info.text = HaText.ui("state.default.unknown")
        }
    }

    // `ha-control-slider`'s `disabled` (an unavailable entity): no drag, key or TalkBack edit.
    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean =
        (if (isEnabled) access.perform(action, arguments) else null) ?: super.performAccessibilityAction(action, arguments)

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean =
        isEnabled && access.keyDown(keyCode) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: android.view.KeyEvent): Boolean =
        access.keyUp(event) || super.onKeyUp(keyCode, event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        if (!gainFocus) access.cancel()
    }

    /** The temperature bound last, kept during a drag so a cancelled one goes back to it. */
    private var bound: Int? = null

    /**
     * Moves the bar to [k]: animated over 180 ms on screen, snapped before attach and where there was none. Null takes
     * it away. Ignored mid-drag.
     */
    fun setKelvin(k: Int?) {
        bound = k
        // A drag or a key edit keeps what it shows until it ends.
        if (dragging || access.editing) return
        show(k)
    }

    /** Back to HA's value after a dropped edit, caption included (onChange): nothing is sent. */
    private fun restore() {
        bubble?.hide()
        show(bound)
        bound?.let { onChange?.invoke(it) }
    }

    private fun show(k: Int?) {
        val c = k?.coerceIn(lowest, highest)
        val was = kelvin
        if (c == was) return
        kelvin = c
        // A new value from HA: TalkBack reads it, as it would a SeekBar's.
        dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
        animator?.cancel()
        animator = null
        if (c == null || was == null) {
            if (c != null) shown = fractionOf(c, minK, maxK)
            invalidate()
            return
        }
        val from = shown
        val to = fractionOf(c, minK, maxK)
        animator = HaMotion.run(this, MOTION_MS) { t ->
            shown = HaMotion.lerp(from, to, t)
            invalidate()
        }
    }

    /** The drag is dropped, and nothing more is sent: the slider goes back to HA's value. */
    fun cancelDrag() {
        if (!dragging) return
        live.end()
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        restore()
    }

    override fun setEnabled(enabled: Boolean) {
        super.setEnabled(enabled)
        if (!enabled) cancelDrag()
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        bubble?.remove()
        animator?.cancel()
        animator = null
        kelvin?.let { shown = fractionOf(it, minK, maxK) }
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        rect.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.reset()
        clip.addRoundRect(rect, 36f * dp, 36f * dp, Path.Direction.CW)
        fill.shader = android.graphics.LinearGradient(0f, 0f, 0f, h.toFloat(), GRADIENT, null, android.graphics.Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(rect, fill)
        if (kelvin != null) {
            // ha-control-slider.ts (.slider-track-cursor, vertical + inverted): full-width white band of height
            // thickness / 4 staying inside [0, h], with a centered 50% x 4 dp handle in --secondary-text-color.
            val cursorH = minOf(w / 4f, h)
            val top = shown * (h - cursorH)
            val radius = minOf(HANDLE_SIZE_DP * dp, 36f * dp)
            bandRect.set(0f, top, w, top + cursorH)
            val hw = canvas.isHardwareAccelerated
            if (shadowHw != hw) {
                shadowHw = hw
                if (Platform.hasHardwareShapeShadows || !hw) {
                    band.setShadowLayer(((2.5f * dp - 0.5f) / 0.57735f).coerceAtLeast(0.1f), 0f, 2f * dp, 0x33000000)
                } else {
                    band.clearShadowLayer()
                }
            }
            canvas.drawRoundRect(bandRect, radius, radius, band)
            val lineW = w * 0.5f
            val lineH = minOf(HANDLE_SIZE_DP * dp, cursorH)
            val cy = top + cursorH / 2f
            handleRect.set((w - lineW) / 2f, cy - lineH / 2f, (w + lineW) / 2f, cy + lineH / 2f)
            canvas.drawRoundRect(handleRect, lineH / 2f, lineH / 2f, handle)
        }
        canvas.restore()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                previewed = bound
                live.end()
                pan.begin(event.x, event.y)
                track(event.y)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                track(event.y)
                // `_ctPickerValue === ct`: nothing new to send.
                if (pan.drags(event.x, event.y)) {
                    showBubble()
                    if (kelvin != previewed) {
                        previewed = kelvin
                        live.changed()
                    }
                }
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                track(event.y)
                live.end()
                dragging = false
                bubble?.hide()
                parent?.requestDisallowInterceptTouchEvent(false)
                kelvin?.let { onRelease?.invoke(it) }
                // TalkBack reads the value the drag left (HA's bind that follows matches it, so it says nothing).
                dev.glassworks.engine.vitro.ui.VitroAccess.valueChanged(this)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> cancelDrag()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun track(y: Float) {
        animator?.cancel()
        animator = null
        val k = kelvinAt(y / height.toFloat().coerceAtLeast(1f), minK, maxK)
        kelvin = k
        shown = fractionOf(k, minK, maxK)
        invalidate()
        onChange?.invoke(k)
    }

    companion object {
        private const val MOTION_MS = 180L
        private const val HANDLE_SIZE_DP = 4f
        private const val DEFAULT_HANDLE_COLOR = 0xFF727272.toInt()
        const val DEFAULT_MIN_K = 2000
        const val DEFAULT_MAX_K = 6500

        /** Warm amber → warm white → neutral white → cool sky blue, top to bottom. */
        val GRADIENT = intArrayOf(0xFFFF9329.toInt(), 0xFFFFD6AA.toInt(), 0xFFFFFDF7.toInt(), 0xFFA6C8FF.toInt())

        /** Kelvin at [fraction] (0 = top, warm) of the pill, to the kelvin (`steppedValue`); the ends are the light's own limits. */
        fun kelvinAt(fraction: Float, minK: Int, maxK: Int): Int {
            val f = fraction.coerceIn(0f, 1f)
            if (f <= 0f) return minK
            if (f >= 1f) return maxK
            return Math.round(minK + (maxK - minK) * f).coerceIn(minOf(minK, maxK), maxOf(minK, maxK))
        }

        /** Where [kelvin] sits on the pill, 0 (top) to 1 (bottom). */
        fun fractionOf(kelvin: Int, minK: Int, maxK: Int): Float =
            if (maxK == minK) 0.5f else ((kelvin - minK).toFloat() / (maxK - minK)).coerceIn(0f, 1f)
    }
}
