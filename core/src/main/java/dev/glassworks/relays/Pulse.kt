/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.relays

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Motion
import kotlin.math.PI
import kotlin.math.cos

/** A status dot in its colour's light, breathing once every two seconds: the brand's one loop for a state. Main thread. */
internal class Pulse(context: Context) : View(context) {
    var color = Glass.AMBER
        set(v) { if (field != v) { field = v; light = null; invalidate() } }

    var beating = false
        set(v) { if (field != v) { field = v; sync() } }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var light: RadialGradient? = null

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    override fun onDraw(c: Canvas) {
        val x = width / 2f
        val y = height / 2f
        val r = minOf(x, y)
        if (r <= 0f) return
        val breath = if (Motion.animatorsOn(context)) (0.5 + 0.5 * cos(2 * PI * (SystemClock.uptimeMillis() % CYCLE_MS) / CYCLE_MS)).toFloat() else 1f
        paint.shader = light ?: RadialGradient(x, y, r, Color.argb(150, Color.red(color), Color.green(color), Color.blue(color)),
            Color.TRANSPARENT, Shader.TileMode.CLAMP).also { light = it }
        paint.alpha = (255 * (0.25f + 0.75f * breath)).toInt()
        c.drawCircle(x, y, r, paint)
        paint.shader = null
        paint.color = color
        paint.alpha = (255 * (0.8f + 0.2f * breath)).toInt()
        c.drawCircle(x, y, DOT_DP / 2 * resources.displayMetrics.density, paint)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) { light = null }

    /** Ten steps a second, not every frame: it beats for as long as the panel is offline. */
    private val step = object : Runnable {
        override fun run() {
            if (isShown) invalidate()
            postDelayed(this, STEP_MS)
        }
    }

    private fun sync() {
        removeCallbacks(step)
        if (beating && isAttachedToWindow && Motion.animatorsOn(context)) postDelayed(step, STEP_MS)
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); sync() }

    override fun onDetachedFromWindow() { super.onDetachedFromWindow(); removeCallbacks(step) }

    companion object {
        const val DOT_DP = 7.5f
        private const val CYCLE_MS = 2_000L
        private const val STEP_MS = 100L
    }
}
