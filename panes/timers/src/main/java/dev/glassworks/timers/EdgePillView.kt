/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import dev.glassworks.TimerBoard
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import java.util.Locale
import kotlin.math.max

/**
 * One running voice timer as a quiet opaque glass pill: theme-tinted glass, flat hairline border, uppercase timer name
 * + tabular countdown digits, and a slim theme progress line tucked along the bottom edge.
 *
 * In the last 10 seconds the pill grows taller with larger light tabular digits while staying in the theme's own ink
 * and accent line (no amber, no screen-edge glow, and no per-frame redraws — the overlay ticks it once a second).
 * Zero allocations during steady-state [onDraw]. Main thread only.
 */
class EdgePillView(context: Context) : View(context) {

    var timer: TimerBoard.Shown? = null
        set(v) {
            val now = SystemClock.elapsedRealtime()
            val resize = (v != null && field != null && (v.label != field?.label || v.hot(now) != field?.hot(now))) ||
                (v?.active != field?.active)
            field = v
            if (resize) requestLayout()
            invalidate()
        }

    var look: TimerLook = TimerLook.DEFAULT
        set(v) {
            if (v !== field) {
                field = v
                invalidate()
            }
        }

    /** Highlighted while the "Hide timers" chip is open. */
    var highlighted = false
        set(v) { if (v != field) { field = v; invalidate() } }

    /** Compact sizing for small square panels (480×480). */
    var compact = false
        set(v) { if (v != field) { field = v; requestLayout(); invalidate() } }

    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pill = GlassPill(dp)
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
    private val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        fontFeatureSettings = "tnum"
    }
    private val box = RectF()
    private var lastHot = false

    init {
        outlineProvider = null
        elevation = 0f
    }

    override fun hasOverlappingRendering() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val t = timer
        val now = SystemClock.elapsedRealtime()
        val hot = t?.hot(now) == true
        lastHot = hot
        val hDp = when {
            hot && compact -> HOT_HEIGHT_COMPACT_DP
            hot -> HOT_HEIGHT_DP
            compact -> HEIGHT_COMPACT_DP
            else -> HEIGHT_DP
        }
        val padH = (if (hot) (if (compact) 16f else 22f) else (if (compact) GlassPill.COMPACT_PAD_H_DP else PAD_H_DP)) * dp
        val gap = (if (hot) (if (compact) 12f else 16f) else (if (compact) GlassPill.COMPACT_GAP_DP else GAP_DP)) * dp
        val nameSp = when {
            hot -> 12f
            compact -> GlassPill.COMPACT_NAME_SP
            else -> GlassPill.NAME_SP
        }
        namePaint.textSize = nameSp * dp
        namePaint.typeface = Inter.typeface(context, Inter.MEDIUM, nameSp)
        namePaint.letterSpacing = if (compact) GlassPill.COMPACT_NAME_SPACING else GlassPill.NAME_SPACING

        val nameText = t?.let { TimerTexts.tag(it).uppercase(Locale.getDefault()) }.orEmpty()
        val labelW = minOf(namePaint.measureText(nameText), (if (compact) GlassPill.COMPACT_NAME_MAX_DP else GlassPill.NAME_MAX_DP) * dp)
        val digitsText = t?.let { TimerBoard.format(it.secondsLeft(now)) } ?: "0:00"
        val digitsSp = digitsSizeSp(hot, t?.active == false, digitsText)
        timePaint.textSize = digitsSp * dp
        timePaint.typeface = Inter.typeface(context, if (t?.active == false) Inter.REGULAR else Inter.LIGHT, digitsSp)
        val sample = if (hot) "0:08" else "88:88"
        val timeW = max(timePaint.measureText(digitsText), timePaint.measureText(sample))
        val minW = (if (compact) 120f else MIN_WIDTH_DP) * dp
        val w = max(minW, padH * 2f + labelW + gap + timeW).toInt()
        setMeasuredDimension(w, (hDp * dp).toInt())
    }

    override fun onDraw(c: Canvas) {
        val t = timer ?: return
        val l = look
        val now = SystemClock.elapsedRealtime()
        val hot = t.hot(now)
        if (hot != lastHot) {
            lastHot = hot
            post { requestLayout() }
        }
        val paused = !t.active
        val frac = t.remaining(now).coerceIn(0f, 1f)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val radius = (if (hot) 20f else if (compact) GlassPill.COMPACT_RADIUS_DP else GlassPill.RADIUS_DP) * dp
        val strokeW = (if (highlighted) 1.5f else 1f) * dp
        val half = strokeW / 2f
        box.set(half, half, w - half, h - half)

        // 1. Quiet opaque glass fill (no glow wash, no drop shadow)
        fill.color = l.glass
        fill.alpha = 255
        c.drawRoundRect(box, radius, radius, fill)

        // 2. Flat hairline border (accent when highlighted for "Hide timers")
        stroke.strokeWidth = strokeW
        stroke.color = if (highlighted) l.glassAccent else l.edgeStrong
        c.drawRoundRect(box, radius, radius, stroke)

        // 3. Timer name (left) + tabular digits (right) in theme ink
        val padH = (if (hot) (if (compact) 16f else 22f) else (if (compact) GlassPill.COMPACT_PAD_H_DP else PAD_H_DP)) * dp
        val gap = (if (hot) (if (compact) 12f else 16f) else (if (compact) GlassPill.COMPACT_GAP_DP else GAP_DP)) * dp
        val barReserve = (if (hot) 12f else 9f) * dp
        val contentCenterY = (h - barReserve) / 2f + 1f * dp

        val timeText = TimerBoard.format(t.secondsLeft(now))
        val digitsSp = digitsSizeSp(hot, paused, timeText)
        timePaint.textSize = digitsSp * dp
        timePaint.typeface = Inter.typeface(context, if (paused) Inter.REGULAR else Inter.LIGHT, digitsSp)
        timePaint.color = if (paused) l.glassMu else l.glassInk
        val timeRight = w - padH
        val tfm = timePaint.fontMetrics
        c.drawText(timeText, timeRight, contentCenterY - (tfm.ascent + tfm.descent) / 2f, timePaint)

        val nameSp = when {
            hot -> 12f
            compact -> GlassPill.COMPACT_NAME_SP
            else -> GlassPill.NAME_SP
        }
        namePaint.textSize = nameSp * dp
        namePaint.typeface = Inter.typeface(context, Inter.MEDIUM, nameSp)
        namePaint.letterSpacing = if (compact) GlassPill.COMPACT_NAME_SPACING else GlassPill.NAME_SPACING
        val nameLeft = padH
        val nameRoom = max(0f, timeRight - timePaint.measureText(timeText) - gap - nameLeft)
        val rawTag = TimerTexts.tag(t).uppercase(Locale.getDefault())
        val label = TextUtils.ellipsize(rawTag, namePaint, nameRoom, TextUtils.TruncateAt.END).toString()
        namePaint.color = l.glassMu
        val nfm = namePaint.fontMetrics
        c.drawText(label, nameLeft, contentCenterY - (nfm.ascent + nfm.descent) / 2f, namePaint)

        pill.bar(c, w, h, l, frac, GlassPill.Fill.CENTER, hot, paused)
    }

    private fun digitsSizeSp(hot: Boolean, paused: Boolean, timeText: String): Float = when {
        hot && compact -> 26f
        hot -> 32f
        paused -> if (compact) 15f else 17f
        timeText.length > GlassPill.VALUE_LONG -> if (compact) GlassPill.COMPACT_VALUE_LONG_SP else GlassPill.VALUE_LONG_SP
        compact -> GlassPill.COMPACT_VALUE_SP
        else -> GlassPill.VALUE_SP
    }

    companion object {
        const val HEIGHT_DP = GlassPill.HEIGHT_DP
        const val HEIGHT_COMPACT_DP = GlassPill.COMPACT_HEIGHT_DP
        const val HOT_HEIGHT_DP = 64f
        const val HOT_HEIGHT_COMPACT_DP = 56f
        const val MIN_WIDTH_DP = 148f
        private const val PAD_H_DP = GlassPill.PAD_H_DP
        private const val GAP_DP = GlassPill.GAP_DP
    }
}
