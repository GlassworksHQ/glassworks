/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro.cards

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.data.HaLocale
import dev.glassworks.engine.vitro.data.HaFormat
import dev.glassworks.engine.vitro.data.HaDisplay
import dev.glassworks.engine.vitro.data.EntityState
import dev.glassworks.engine.vitro.data.LightColor
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.MdiIconView
import dev.glassworks.engine.vitro.ui.VitroCardContext
import dev.glassworks.ui.Inter
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.theme.ThemeResolver
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt
import dev.glassworks.engine.vitro.ui.cssTypeface

/**
 * HA's hue/saturation wheel: hue around the circle (red at the right, counter-clockwise through yellow, green,
 * cyan, blue and magenta), white at the center. A 24 dp thumb in the chosen color follows the finger; the color
 * is reported on release through [onRelease].
 */
internal class RgbColorWheelView(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val huePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbFill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * dp
        color = Color.WHITE
    }
    private val thumbShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * dp
        color = 0x40000000
    }
    private var hue = 0f
    private var sat = 0f

    var dragging = false
        private set
    var onRelease: ((Int) -> Unit)? = null

    val color: Int get() = LightColor.hsvToArgb(hue, sat, 1f)

    /** The color bound last, kept during a drag so a cancelled one goes back to it. */
    private var bound: Int? = null

    fun setColor(argb: Int) {
        bound = argb
        if (dragging) return
        val (h, s) = LightColor.argbToHueSat(argb)
        if (h != hue || s != sat) { hue = h; sat = s; invalidate() }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val cx = w / 2f
        val cy = h / 2f
        val r = radius().coerceAtLeast(1f)
        huePaint.shader = android.graphics.SweepGradient(cx, cy, WHEEL_COLORS, null)
        whitePaint.shader = android.graphics.RadialGradient(cx, cy, r, Color.WHITE, Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP)
    }

    private fun radius(): Float = minOf(width, height) / 2f - 2f * dp

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val r = radius()
        if (r <= 0f) return
        canvas.drawCircle(cx, cy, r, huePaint)
        canvas.drawCircle(cx, cy, r, whitePaint)
        val (dx, dy) = offsetOf(hue, sat, r)
        val tr = 12f * dp
        thumbFill.color = color
        canvas.drawCircle(cx + dx, cy + dy, tr, thumbFill)
        canvas.drawCircle(cx + dx, cy + dy, tr + thumbShadow.strokeWidth / 2f, thumbShadow)
        canvas.drawCircle(cx + dx, cy + dy, tr - thumbRing.strokeWidth / 2f, thumbRing)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                dragging = true
                track(event.x, event.y)
            }
            MotionEvent.ACTION_MOVE -> track(event.x, event.y)
            MotionEvent.ACTION_UP -> {
                track(event.x, event.y)
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                onRelease?.invoke(color)
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                bound?.let { hue = -1f; setColor(it) }
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    private fun track(x: Float, y: Float) {
        val (h, s) = hueSatAt(x - width / 2f, y - height / 2f, radius())
        hue = h
        sat = s
        invalidate()
    }

    companion object {
        /** Clockwise on screen from the right, so hue climbs counter-clockwise as on HA's wheel. */
        val WHEEL_COLORS = intArrayOf(
            Color.RED, Color.MAGENTA, Color.BLUE, Color.CYAN, Color.GREEN, Color.YELLOW, Color.RED,
        )

        /** The hue (0..360, counter-clockwise from the right) and saturation (0..1, clamped at the rim) at an offset from the center. */
        fun hueSatAt(dx: Float, dy: Float, radius: Float): Pair<Float, Float> {
            var deg = Math.toDegrees(kotlin.math.atan2(-dy.toDouble(), dx.toDouble())).toFloat()
            if (deg < 0f) deg += 360f
            val sat = (kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat() / radius.coerceAtLeast(1f)).coerceIn(0f, 1f)
            return deg to sat
        }

        /** The offset from the center where [hue] and [sat] sit on a wheel of [radius]. */
        fun offsetOf(hue: Float, sat: Float, radius: Float): Pair<Float, Float> {
            val rad = Math.toRadians(hue.toDouble())
            val d = sat.coerceIn(0f, 1f) * radius
            return (d * kotlin.math.cos(rad)).toFloat() to (-d * kotlin.math.sin(rad)).toFloat()
        }
    }
}
