/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.radio.ui

import dev.glassworks.ui.Inter
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.TextView
import kotlin.math.ceil

/** The role's health as a colour: green working, amber on its way, rose wrong, grey off. */
fun healthColor(h: RadioFollowUp.Health): Int = when (h) {
    RadioFollowUp.Health.RUNNING, RadioFollowUp.Health.JOINED -> SetupStyle.GREEN
    RadioFollowUp.Health.WAITING, RadioFollowUp.Health.STARTING -> SetupStyle.AMBER
    RadioFollowUp.Health.ERROR -> SetupStyle.ROSE
    RadioFollowUp.Health.OFF -> SetupStyle.MU
}

/** The radio views' look (tablet-home-card.compact.js tokens). */
class SetupStyle(val context: Context) {
    val dp = context.resources.displayMetrics.density
    fun px(v: Float) = (v * dp).toInt()

    fun text(sp: Float, color: Int, weight: Int) = TextView(context).apply { textSize = sp; setTextColor(color); typeface = Inter.typeface(context, weight, sp) }

    /** One line that's typed off somewhere else, an address: it gets smaller before anything of it is left out. */
    fun line(str: String, sp: Float, color: Int, weight: Int): TextView = Line(context, sp).apply {
        setTextColor(color)
        typeface = Inter.typeface(context, weight, sp)
        text = str
    }

    private class Line(context: Context, sp: Float) : TextView(context) {
        private val full = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        private val least = LEAST_LINE_DP * resources.displayMetrics.density
        private val measure = TextPaint()

        init {
            setTextSize(TypedValue.COMPLEX_UNIT_PX, full)
            setSingleLine()
            ellipsize = TextUtils.TruncateAt.MIDDLE
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val room = MeasureSpec.getSize(widthMeasureSpec) - compoundPaddingLeft - compoundPaddingRight
            var size = full
            if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
                measure.set(paint)
                measure.textSize = full
                while (size > least && ceil(measure.measureText(text, 0, text.length)) > room) {
                    size = (size - 1f).coerceAtLeast(least)
                    measure.textSize = size
                }
            }
            if (textSize != size) setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        }
    }

    /** [v] as it is now, for a place that takes a picture. */
    fun picture(v: View): Drawable {
        val any = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        v.measure(any, any)
        v.layout(0, 0, v.measuredWidth, v.measuredHeight)
        return object : Drawable() {
            override fun getIntrinsicWidth() = v.width
            override fun getIntrinsicHeight() = v.height
            override fun draw(canvas: Canvas) { canvas.save(); canvas.translate(bounds.left.toFloat(), bounds.top.toFloat()); v.draw(canvas); canvas.restore() }
            override fun setAlpha(alpha: Int) = Unit
            override fun setColorFilter(filter: ColorFilter?) = Unit
            @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
    }

    fun label(str: String) = text(11.5f, FA, MEDIUM).apply { letterSpacing = 0.14f; isAllCaps = true; text = str }

    fun glass(radiusDp: Float, fill: Int = S1, stroke: Int = BD, strokeDp: Float = 1f) = GradientDrawable().apply {
        cornerRadius = radiusDp * dp
        setColor(fill)
        setStroke(px(strokeDp).coerceAtLeast(1), stroke)
    }

    fun button(str: String, accent: Boolean) = TextView(context).apply {
        text = str
        textSize = 15.5f
        gravity = Gravity.CENTER
        typeface = Inter.typeface(context, MEDIUM, 15.5f)
        setPadding(px(18f), px(11f), px(18f), px(11f))
        isClickable = true
        isFocusable = true
        restyle(this, accent)
    }

    /** The one white button, or a dark pill with a hairline (#63: amber is status, never a button). */
    fun restyle(b: TextView, accent: Boolean) {
        b.setTextColor(if (accent) BG else TX)
        b.background = GradientDrawable().apply {
            cornerRadius = 999f
            if (accent) setColor(TX) else { setColor(S2); setStroke(px(1f).coerceAtLeast(1), BD) }
        }
    }

    /** A rounded tag tinted with [c] (status pills). */
    fun pill(str: String, c: Int, small: Boolean = false) = text(if (small) 12.5f else 14f, c, MEDIUM).apply {
        text = str
        setPadding(px(if (small) 9f else 12f), px(if (small) 3f else 5f), px(if (small) 9f else 12f), px(if (small) 3f else 5f))
        background = GradientDrawable().apply {
            cornerRadius = 999f
            setColor(RoleStyle.tint(c, 0.12f)); setStroke(px(1f).coerceAtLeast(1), RoleStyle.tint(c, 0.40f))
        }
    }

    companion object {
        /** The smallest an address gets, whatever the size of the letters: it still fits beside the code. */
        private const val LEAST_LINE_DP = 12f

        val BG = Color.parseColor("#0a0b0f")
        val S1 = Color.argb((0.045f * 255).toInt(), 255, 255, 255)
        val S2 = Color.argb((0.08f * 255).toInt(), 255, 255, 255)
        val BD = Color.argb((0.07f * 255).toInt(), 255, 255, 255)
        val TX = Color.parseColor("#f4f4f5")
        val MU = Color.parseColor("#a1a1aa")
        val FA = Color.parseColor("#63636b")
        val AMBER = Color.parseColor("#fbbf24")
        val GREEN = Color.parseColor("#34d399")
        val ROSE = Color.parseColor("#fb7185")
        /** The dialog's surface: the settings sheet's own. */
        val SHEET = Color.rgb(17, 19, 25)
        val LIGHT = Inter.LIGHT
        val REGULAR = Inter.REGULAR
        val MEDIUM = Inter.MEDIUM
    }
}
