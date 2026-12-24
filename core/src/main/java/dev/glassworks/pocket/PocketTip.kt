/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.pocket

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion

private val T = Catalog("pocket")

/**
 * Says once, under the dashboard's menu button, where both apps' settings are ([dev.glassworks.KioskPrefs.pocketTipShown]).
 * It goes by itself, or with a tap on it. Everything around it works meanwhile.
 */
@SuppressLint("ViewConstructor")
internal class PocketTip(context: Context, private val gone: () -> Unit) : TextView(context) {
    private val dp = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val shape = Path()
    private val leave = Runnable { goAway() }
    private var leaving = false

    init {
        text = T("pocket.tip")
        textSize = 14f
        typeface = Inter.typeface(context, Inter.MEDIUM, 14f)
        setTextColor(Glass.BG)
        setLineSpacing(3 * dp, 1f)
        maxWidth = (240 * dp).toInt()
        val side = (16 * dp).toInt()
        setPadding(side, (12 * dp + POINT_DP * dp).toInt(), side, (12 * dp).toInt())
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        setOnClickListener { goAway() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postDelayed(leave, STAYS_MS)
        if (!Motion.animatorsOn(context)) return
        alpha = 0f
        translationY = -6 * dp
        animate().alpha(1f).translationY(0f).setStartDelay(400).setDuration(350).start()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(leave)
        super.onDetachedFromWindow()
    }

    fun goAway() {
        if (leaving) return
        leaving = true
        removeCallbacks(leave)
        if (!Motion.animatorsOn(context) || !isAttachedToWindow) return gone()
        animate().alpha(0f).translationY(-6 * dp).setStartDelay(0).setDuration(200).withEndAction(gone).start()
    }

    /** The brand's two lights: it stands out on a light dashboard and on a dark one. */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        paint.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Glass.SKY, Glass.VIOLET, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val top = POINT_DP * dp
        val r = 16 * dp
        val point = (if (layoutDirection == View.LAYOUT_DIRECTION_RTL) width - 24 * dp else 24 * dp)
        shape.reset()
        shape.addRoundRect(0f, top, width.toFloat(), height.toFloat(), r, r, Path.Direction.CW)
        shape.moveTo(point - top, top + 1)
        shape.lineTo(point, 0f)
        shape.lineTo(point + top, top + 1)
        shape.close()
        canvas.drawPath(shape, paint)
        super.onDraw(canvas)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = !leaving && super.onTouchEvent(event)

    private companion object {
        const val POINT_DP = 8
        const val STAYS_MS = 8_000L
    }
}
