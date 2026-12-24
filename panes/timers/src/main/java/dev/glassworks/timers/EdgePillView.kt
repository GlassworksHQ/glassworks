/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.content.Context
import android.graphics.Canvas
import android.graphics.Outline
import android.graphics.Paint
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.ViewOutlineProvider
import dev.glassworks.TimerBoard
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import java.util.Locale
import kotlin.math.max

/**
 * One voice timer as an edge-lit glass pill (Direction B, when Assist look is Edge glow): theme-tinted glass, a subtle
 * diagonal `a → b` rim (amber in the last 10 seconds) that live badges have too ([GlassPill]), uppercase timer name + tabular countdown digits, and a slim
 * progress bar tucked along the bottom edge so two timers side by side both show their progress clearly.
 *
 * Cheap on the A133: single-pass canvas draw, no real-time blur; only the last 10 seconds invalidate per frame.
 * Main thread only.
 */
class EdgePillView(context: Context) : View(context) {

    var timer: TimerBoard.Shown? = null
        set(v) {
            val resize = (v != null && field != null && v.label != field?.label) || (v?.active != field?.active)
            field = v
            if (resize) requestLayout()
            invalidate()
        }

    var look: TimerLook = TimerLook.DEFAULT
        set(v) { if (v !== field) { field = v; invalidate() } }

    /** Highlighted while the "Hide timers" chip is open. */
    var highlighted = false
        set(v) { if (v != field) { field = v; invalidate() } }

    /** True when docked along the top edge: the soft ambient wash rises from the top bezel instead of the bottom. */
    var litFromTop = false
        set(v) { if (v != field) { field = v; invalidate() } }

    private val dp = resources.displayMetrics.density
    private val pill = GlassPill(dp)
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = GlassPill.NAME_SP * dp
        typeface = Inter.typeface(context, Inter.MEDIUM, GlassPill.NAME_SP)
        letterSpacing = GlassPill.NAME_SPACING
    }
    private val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        fontFeatureSettings = "tnum"
    }

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, GlassPill.RADIUS_DP * dp)
        }
        elevation = 6 * dp
    }

    override fun hasOverlappingRendering() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val t = timer
        val now = android.os.SystemClock.elapsedRealtime()
        val hot = t?.hot(now) == true
        val h = ((if (hot) HOT_HEIGHT_DP else HEIGHT_DP) * dp).toInt()
        val nameText = t?.let { TimerTexts.tag(it).uppercase(Locale.getDefault()) }.orEmpty()
        val labelW = minOf(namePaint.measureText(nameText), GlassPill.NAME_MAX_DP * dp)
        val digitsText = t?.let { TimerBoard.format(it.secondsLeft(now)) } ?: "0:00"
        val digitsSp = if (hot) 25f else GlassPill.VALUE_SP
        timePaint.textSize = digitsSp * dp
        timePaint.typeface = Inter.typeface(context, Inter.LIGHT, digitsSp)
        val timeW = max(timePaint.measureText(digitsText), timePaint.measureText("88:88"))
        val w = max(MIN_WIDTH_DP * dp, PAD_H_DP * 2 * dp + labelW + GAP_DP * dp + timeW).toInt()
        setMeasuredDimension(w, h)
    }

    override fun onDraw(c: Canvas) {
        val t = timer ?: return
        val l = look
        val now = android.os.SystemClock.elapsedRealtime()
        val hot = t.hot(now)
        val paused = !t.active
        val frac = t.remaining(now)
        val beat = if (hot) 1f - ((t.endsAt - now).mod(1000L)) / 1000f else 0f
        val w = width.toFloat(); val h = height.toFloat()

        // 1. Theme-tinted glass, with a soft ambient glow rising from the docked edge
        when {
            paused -> pill.glass(c, w, h, l, litFromTop, wash = null)
            hot -> pill.glass(c, w, h, l, litFromTop, TimerLook.AMBER, (if (l.light) 0.22f else 0.20f) * (0.75f + 0.25f * (1f - beat)))
            else -> pill.glass(c, w, h, l, litFromTop)
        }

        // 2. Diagonal a -> b hairline rim (amber when hot, brighter when highlighted)
        val rim = if (highlighted) 1.5f else 1f
        when {
            highlighted -> TimerLook.withAlpha(l.glassInk, 0.55f).let { pill.rim(c, w, h, l, rim, intArrayOf(it, it)) }
            hot -> pill.rim(c, w, h, l, rim, intArrayOf(TimerLook.withAlpha(TimerLook.AMBER, 0.72f), TimerLook.withAlpha(TimerLook.AMBER_DEEP, 0.28f)))
            else -> pill.rim(c, w, h, l, rim)
        }

        // 3. Timer name (left) + tabular digits (right)
        val contentCenterY = (h - GlassPill.BAR_RESERVE_DP * dp) / 2f + 1 * dp
        val timeText = TimerBoard.format(t.secondsLeft(now))
        val digitsSp = when {
            hot -> 25f
            paused -> 18f
            timeText.length > GlassPill.VALUE_LONG -> GlassPill.VALUE_LONG_SP
            else -> GlassPill.VALUE_SP
        }
        timePaint.textSize = digitsSp * dp
        timePaint.typeface = Inter.typeface(context, if (paused) Inter.REGULAR else Inter.LIGHT, digitsSp)
        timePaint.color = when {
            hot -> l.hotDigits
            paused -> l.glassMu
            else -> l.glassInk
        }
        val timeRight = w - PAD_H_DP * dp
        val tfm = timePaint.fontMetrics
        c.drawText(timeText, timeRight, contentCenterY - (tfm.ascent + tfm.descent) / 2f, timePaint)

        val nameLeft = PAD_H_DP * dp
        val nameRoom = max(0f, timeRight - timePaint.measureText(timeText) - GAP_DP * dp - nameLeft)
        val rawTag = TimerTexts.tag(t).uppercase(Locale.getDefault())
        val label = TextUtils.ellipsize(rawTag, namePaint, nameRoom, TextUtils.TruncateAt.END).toString()
        namePaint.color = if (hot) l.hotGlassText else l.glassMu
        val nfm = namePaint.fontMetrics
        c.drawText(label, nameLeft, contentCenterY - (nfm.ascent + nfm.descent) / 2f, namePaint)

        // 4. Slim progress bar along the pill's bottom edge
        if (hot) pill.bar(c, w, h, l, frac, solid = l.glassHotBar) else pill.bar(c, w, h, l, frac, alpha = if (paused) 96 else 255)

        if (hot) postInvalidateOnAnimation()
    }

    companion object {
        const val HEIGHT_DP = GlassPill.HEIGHT_DP
        const val HOT_HEIGHT_DP = 56f
        const val MIN_WIDTH_DP = 148f
        private const val PAD_H_DP = GlassPill.PAD_H_DP
        private const val GAP_DP = GlassPill.GAP_DP
    }
}
