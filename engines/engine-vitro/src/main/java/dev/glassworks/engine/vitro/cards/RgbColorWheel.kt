/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import dev.glassworks.engine.vitro.data.LightColor
import kotlin.math.roundToInt

/**
 * HA's hue/saturation wheel: hue around the circle (red at the right, clockwise through yellow, green,
 * cyan, blue and magenta), white at the center. A marker in the 400-unit SVG view box in the chosen color follows the finger; the color
 * is reported through [onPreview] during a pan and through [onRelease] for the final pick.
 */
internal class RgbColorWheelView(context: Context) : View(context) {
    private val canvasSize = (400 * resources.displayMetrics.density).roundToInt()
    private val spectrum = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val transform = Matrix()
    private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }
    private var hue = 0f
    private var sat = 0f

    /** `_cursorPosition`: whether there's a color to mark. A light that's off has none. */
    var marked = false
        private set

    var dragging = false
        private set
    var onRelease: ((Int) -> Unit)? = null
    var onPreview: ((Int) -> Unit)? = null
    // light-color-rgb-picker throttles cursor-moved on both edges. The trailing pick uses the
    // latest coordinates, and value-changed cancels it before sending the release immediately.
    private val pan = PanStart(this)
    private val live = LivePick(this) { if (dragging && isEnabled) onPreview?.invoke(color) }

    private fun endDrag() {
        live.end()
        dragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    fun cancelDrag() {
        if (!dragging) return
        endDrag()
        setColor(bound)
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        spectrum.shader = null
        super.onDetachedFromWindow()
    }

    val hueSat: Pair<Float, Float> get() = hue to sat
    val color: Int get() = LightColor.hsvToArgb(hue, sat, 1f)

    /** The color bound last, kept during a drag so a cancelled one goes back to it. */
    private var bound: Int? = null

    /** What the color input starts from: black without a color, as `<input type="color">` does with an empty value. */
    val inputColor: Int get() = bound ?: Color.BLACK

    /** Marks [argb], or nothing (null). */
    fun setColor(argb: Int?) {
        bound = argb
        if (dragging) return
        if (argb == null) {
            if (marked) { marked = false; invalidate() }
            return
        }
        val (h, s) = LightColor.argbToHueSat(argb)
        if (!marked || h != hue || s != sat) { marked = true; hue = h; sat = s; invalidate() }
    }

    /** The color's brightness and the whites mixed in, for a light that has them. The spectrum is drawn again when it changes. */
    var tint = LightTint()
        set(v) { if (field != v) { field = v; spectrum.shader = null; invalidate() } }

    // ha-hs-color-picker draws overlapping two-degree wedges on a transparent 400 CSS px
    // canvas. Their antialiased tips let the surface show through at the center. Cache only
    // the stationary spectrum, so dragging repaints just the bitmap and the thumb.
    private fun drawSpectrum(size: Int): BitmapShader {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val radius = size / 2f
        val circle = RectF(0f, 0f, size.toFloat(), size.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        for (angle in 0 until 360) {
            paint.shader = RadialGradient(radius, radius, radius, tint.color(angle.toDouble(), 0.0), tint.color(angle.toDouble(), 1.0), Shader.TileMode.CLAMP)
            canvas.drawArc(circle, angle - 0.5f, 2f, true, paint)
        }
        return BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
    }

    private fun radius(): Float = minOf(width, height) / 2f

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = radius()
        if (r <= 0f) return
        // The scaled canvas also has border-radius: var(--ha-border-radius-circle). Clip
        // after filtering so bilinear samples outside the circle cannot bleed onto the sheet.
        val size = canvasSize
        val shader = spectrum.shader ?: drawSpectrum(size).also { spectrum.shader = it }
        transform.setScale(2f * r / size, 2f * r / size)
        transform.postTranslate(cx - r, cy - r)
        shader.setLocalMatrix(transform)
        canvas.drawCircle(cx, cy, r, spectrum)
        if (!marked) return
        val (dx, dy) = offsetOf(hue, sat, r)
        // ha-hs-color-picker.ts draws r=16 with a 2-unit white stroke on a 400-unit view box.
        val scale = 2f * r / 400f
        val tr = 16f * scale
        thumbFill.color = tint.color(hue.toDouble(), sat.toDouble(), marker = true)
        if (dev.glassworks.platform.Platform.hasHardwareShapeShadows || !canvas.isHardwareAccelerated) {
            thumbFill.setShadowLayer(4f * scale, 0f, scale, 0x66000000)
        }
        thumbRing.strokeWidth = 2f * scale
        canvas.drawCircle(cx + dx, cy + dy, tr, thumbFill)
        canvas.drawCircle(cx + dx, cy + dy, tr, thumbRing)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                live.end()
                pan.begin(event.x, event.y)
                track(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> if (dragging) {
                track(event.x, event.y)
                if (pan.drags(event.x, event.y)) live.changed()
            }
            MotionEvent.ACTION_UP -> if (dragging) {
                track(event.x, event.y)
                endDrag()
                onRelease?.invoke(color)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> cancelDrag()
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun track(x: Float, y: Float) {
        val (h, s) = hueSatAt(x - width / 2f, y - height / 2f, radius())
        hue = h
        sat = s
        marked = true
        invalidate()
    }

    companion object {
        /** HA draws the wheel by increasing angle in canvas coordinates. */
        val WHEEL_COLORS = intArrayOf(
            Color.RED, Color.YELLOW, Color.GREEN, Color.CYAN, Color.BLUE, Color.MAGENTA, Color.RED,
        )

        /** The hue (0..360, clockwise from the right) and saturation (0..1, clamped at the rim) at an offset from the center. */
        fun hueSatAt(dx: Float, dy: Float, radius: Float): Pair<Float, Float> {
            val deg = Math.toDegrees(kotlin.math.atan2(dy.toDouble(), dx.toDouble())).roundToInt()
            val sat = (kotlin.math.hypot(dx, dy) / radius.coerceAtLeast(1f)).coerceIn(0f, 1f)
            return (deg + 360) % 360f to (sat * 100).roundToInt() / 100f
        }

        /** The offset from the center where [hue] and [sat] sit on a wheel of [radius]. */
        fun offsetOf(hue: Float, sat: Float, radius: Float): Pair<Float, Float> {
            val rad = Math.toRadians(hue.toDouble())
            val d = sat.coerceIn(0f, 1f) * radius
            return (d * kotlin.math.cos(rad)).toFloat() to (d * kotlin.math.sin(rad)).toFloat()
        }
    }
}
