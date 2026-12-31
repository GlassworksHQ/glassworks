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
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import dev.glassworks.engine.vitro.data.LightColor
import java.lang.ref.SoftReference
import java.util.concurrent.Executors
import dev.glassworks.engine.vitro.ui.DragControl
import kotlin.math.roundToInt

/**
 * HA's hue/saturation wheel: hue around the circle (red at the right, clockwise through yellow, green,
 * cyan, blue and magenta), white at the center. A marker in the 400-unit SVG view box in the chosen color follows the finger; the color
 * is reported through [onPreview] during a pan and through [onRelease] for the final pick.
 */
internal class RgbColorWheelView(context: Context) : View(context), DragControl {
    private val canvasSize = (400 * resources.displayMetrics.density).roundToInt()
    private val spectrum = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val transform = Matrix()
    private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
        strokeWidth = 2f
    }
    private val thumbShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val thumbShadowRect = RectF(-SHADOW_REACH, 1f - SHADOW_REACH, SHADOW_REACH, 1f + SHADOW_REACH)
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

    /** The marker's size, and how far over its place it is, 400-unit px: a pressed one is big, over the finger. */
    private var markerScale = 1f
    private var markerUp = 0f
    private var shrinking: android.animation.ValueAnimator? = null

    /** `_pressed`, from the first of a drag: at once, as only a marker that's let go has a `transition`. */
    private fun press(mouse: Boolean) {
        shrinking?.cancel()
        markerScale = if (mouse) 1.5f else 2.5f
        markerUp = if (mouse) 0f else 400 / 16f
    }

    private fun letGo() {
        val (scale, up) = markerScale to markerUp
        if (scale == 1f) return
        shrinking?.cancel()
        shrinking = HaMotion.run(this, 100L) { t ->
            markerScale = HaMotion.lerp(scale, 1f, t)
            markerUp = HaMotion.lerp(up, 0f, t)
            invalidate()
        }?.apply { interpolator = PathInterpolator(0.42f, 0f, 0.58f, 1f) }
    }

    private fun endDrag() {
        live.end()
        dragging = false
        letGo()
        parent?.requestDisallowInterceptTouchEvent(false)
    }

    fun cancelDrag() {
        if (!dragging) return
        endDrag()
        setColor(bound)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!isShown) warmSpectrum(canvasSize, tint)
    }

    override fun onDetachedFromWindow() {
        cancelDrag()
        shrinking?.end()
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
        set(v) {
            if (field != v) {
                field = v
                spectrum.shader = null
                if (isAttachedToWindow && !isShown) warmSpectrum(canvasSize, v)
                // Hidden with its parent too: the parent alone draws again as it shows, with what the wheel recorded before.
                invalidate()
            }
        }

    // ha-hs-color-picker draws overlapping two-degree wedges on a transparent 400 CSS px canvas.
    // A single SweepGradient of the rim overlaid with an opaque-to-transparent RadialGradient of the
    // center produces the same linear radial interpolation in two draws, and a tiny cached mask
    // reproduces the antialiased wedge-tip translucency at the center.
    private fun drawSpectrum(size: Int): BitmapShader {
        val key = SpectrumKey(size, tint)
        val bitmap = cachedSpectrumFor(key) ?: buildSpectrumBitmap(size, tint).also {
            it.prepareToDraw()
            cachedSpectrum = SoftReference(key to it)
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
        drawMarker(canvas, cx + dx, cy + dy, 2f * r / 400f)
    }

    private fun drawMarker(canvas: Canvas, x: Float, y: Float, scale: Float) {
        // ha-hs-color-picker.ts draws r=16 with a 2-unit white stroke on a 400-unit view box, and its shadows with it.
        thumbFill.color = tint.at(hue.toDouble(), sat.toDouble(), marker = true)
        val saved = canvas.save()
        canvas.translate(x, y - markerUp * scale)
        canvas.scale(scale * markerScale, scale * markerScale)
        canvas.drawBitmap(markerShadowBitmap(), null, thumbShadowRect, thumbShadowPaint)
        canvas.drawCircle(0f, 0f, 16f, thumbFill)
        canvas.drawCircle(0f, 0f, 16f, thumbRing)
        canvas.restoreToCount(saved)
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
                if (pan.drags(event.x, event.y)) {
                    press(mouse = event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE)
                    live.changed()
                }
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
        private data class SpectrumKey(val size: Int, val tint: LightTint)
        @Volatile private var cachedSpectrum: SoftReference<Pair<SpectrumKey, Bitmap>>? = null
        @Volatile private var cachedShadow: SoftReference<Bitmap>? = null
        private val centerMasks = arrayOfNulls<Bitmap>(2)
        private val warmExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "gw-rgb-wheel").apply {
                priority = Thread.MIN_PRIORITY
                isDaemon = true
            }
        }

        private fun cachedSpectrumFor(key: SpectrumKey): Bitmap? =
            cachedSpectrum?.get()?.takeIf { it.first == key && !it.second.isRecycled }?.second

        /** Pre-builds the software spectrum bitmap off the main thread while the wheel is still hidden. */
        internal fun warmSpectrum(size: Int, tint: LightTint) {
            if (size <= 0) return
            val key = SpectrumKey(size, tint)
            if (cachedSpectrumFor(key) != null) return
            warmExecutor.execute {
                if (cachedSpectrumFor(key) != null) return@execute
                runCatching {
                    val bmp = buildSpectrumBitmap(size, tint)
                    bmp.prepareToDraw()
                    cachedSpectrum = SoftReference(key to bmp)
                }
            }
        }

        /** Cached 2x-supersampled marker shadow bitmap, avoiding a 33-stop RadialGradient GL shader compile on open. */
        private fun markerShadowBitmap(): Bitmap {
            cachedShadow?.get()?.takeIf { !it.isRecycled }?.let { return it }
            val r = SHADOW_REACH * 2f
            val side = (r * 2f).roundToInt()
            val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
            val stops = FloatArray(33) { it / 32f }
            val colors = IntArray(33) { Color.argb((255 * shadowAt(stops[it] * SHADOW_REACH)).roundToInt(), 0, 0, 0) }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = RadialGradient(r, r, r, colors, stops, Shader.TileMode.CLAMP)
            }
            Canvas(bmp).drawCircle(r, r, r, paint)
            bmp.prepareToDraw()
            cachedShadow = SoftReference(bmp)
            return bmp
        }

        private fun wedgeCenterMask(odd: Boolean): Bitmap = synchronized(centerMasks) {
            val slot = if (odd) 1 else 0
            centerMasks[slot]?.let { if (!it.isRecycled) return it }
            val size = if (odd) 73 else 72
            val c = size / 2f
            val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(mask)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
            val arc = RectF(c - 56f, c - 56f, c + 56f, c + 56f)
            for (angle in 0 until 360) canvas.drawArc(arc, angle - 0.5f, 2f, true, paint)
            centerMasks[slot] = mask
            return mask
        }

        internal fun buildSpectrumBitmap(size: Int, tint: LightTint): Bitmap {
            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            val radius = size / 2f
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
            val rim = IntArray(361) { a -> tint.at((a % 360).toDouble(), 1.0) }
            paint.shader = SweepGradient(radius, radius, rim, null)
            canvas.drawCircle(radius, radius, radius, paint)
            val center = tint.at(0.0, 0.0)
            paint.shader = RadialGradient(radius, radius, radius, center, center and 0x00FFFFFF, Shader.TileMode.CLAMP)
            canvas.drawCircle(radius, radius, radius, paint)
            val mask = wedgeCenterMask((size and 1) != 0)
            val maskPaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
            canvas.drawBitmap(mask, radius - mask.width / 2f, radius - mask.height / 2f, maskPaint)
            return bitmap
        }

        /** Where the marker's shadow has gone: three deviations of the wider one past the ring. */
        private const val SHADOW_REACH = 17f + 3 * 3f

        /** How far over the wheel a dragged marker goes at its top edge, shadow and all, of the wheel's height: 25 up, and 2.5 times its reach. */
        const val MARKER_OVER = (400 / 16f + 2.5f * (SHADOW_REACH - 1f)) / 400f

        /**
         * How dark `#marker-shadow` is [distance] from its middle, 400-unit px: the ringed circle's two `feDropShadow`s, one
         * over the other, each blurred by its `stdDeviation`. An Android shadow layer has one blur, and none before API 28.
         */
        internal fun shadowAt(distance: Float): Float = 1 - (1 - 0.3f * blurred(distance, 2f)) * (1 - 0.15f * blurred(distance, 3f))

        /** A circle of 17 blurred by [deviation]: a straight edge's blur, moved in a little by the edge's bend. */
        private fun blurred(distance: Float, deviation: Float): Float {
            val t = (17f - distance - deviation * deviation / (2 * 17f)) / deviation
            // The normal distribution (Abramowitz and Stegun 26.2.17).
            val k = 1 / (1 + 0.2316419f * kotlin.math.abs(t))
            val tail = 0.3989423f * kotlin.math.exp(-t * t / 2) *
                k * (0.3193815f + k * (-0.3565638f + k * (1.7814779f + k * (-1.8212560f + k * 1.3302744f))))
            return if (t >= 0) 1 - tail else tail
        }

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
