/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import android.view.ViewOutlineProvider
import dev.glassworks.TimerBoard
import dev.glassworks.ui.Inter
import java.util.Locale
import kotlin.math.max

/**
 * One voice timer as an edge-lit glass pill (Direction B, when Assist look is Edge glow): theme-tinted glass, a subtle
 * diagonal `a → b` rim (amber in the last 10 seconds), uppercase timer name + tabular countdown digits, and a slim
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
    private val radius = RADIUS_DP * dp

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10.5f * dp
        typeface = Inter.typeface(context, Inter.MEDIUM, 10.5f)
        letterSpacing = 0.14f
    }
    private val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.RIGHT
        fontFeatureSettings = "tnum"
    }
    private val box = RectF()
    private val bar = RectF()

    init {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, radius)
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
        val labelW = minOf(namePaint.measureText(nameText), MAX_LABEL_DP * dp)
        val digitsText = t?.let { TimerBoard.format(it.secondsLeft(now)) } ?: "0:00"
        val digitsSp = if (hot) 25f else 21f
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

        // 1. Theme-tinted glass body (dense enough to stay crisp over bright dashboard tiles)
        box.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp)
        fill.shader = null
        fill.color = l.glass
        fill.alpha = if (l.light) 246 else 242
        c.drawRoundRect(box, radius, radius, fill)
        fill.alpha = 255

        // 2. Soft ambient glow rising from the docked edge
        if (!paused) {
            val wash = if (hot) TimerLook.AMBER else l.a
            val washA = when {
                hot -> (if (l.light) 0.22f else 0.20f) * (0.75f + 0.25f * (1f - beat))
                l.light -> 0.12f
                else -> 0.15f
            }
            fill.shader = RadialGradient(
                w / 2f, if (litFromTop) 0f else h, max(w * 0.65f, h * 1.4f),
                intArrayOf(TimerLook.withAlpha(wash, washA), TimerLook.withAlpha(wash, 0f)),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRoundRect(box, radius, radius, fill)
            fill.shader = null
        }

        // 3. Diagonal a -> b hairline rim (amber when hot, brighter when highlighted)
        stroke.strokeWidth = (if (highlighted) 1.5f else 1f) * dp
        stroke.alpha = 255
        if (highlighted) {
            stroke.shader = null
            stroke.color = TimerLook.withAlpha(l.glassInk, 0.55f)
        } else if (hot) {
            stroke.shader = LinearGradient(
                0f, 0f, w, h,
                TimerLook.withAlpha(TimerLook.AMBER, 0.72f),
                TimerLook.withAlpha(TimerLook.AMBER_DEEP, 0.28f),
                Shader.TileMode.CLAMP,
            )
        } else {
            stroke.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    TimerLook.withAlpha(l.glowA, if (l.light) 0.44f else 0.42f),
                    l.edge,
                    TimerLook.withAlpha(l.glowB, if (l.light) 0.40f else 0.36f),
                ),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
        }
        c.drawRoundRect(box, radius, radius, stroke)
        stroke.shader = null

        // 4. Timer name (left) + tabular digits (right)
        val contentCenterY = (h - BAR_RESERVE_DP * dp) / 2f + 1 * dp
        val timeText = TimerBoard.format(t.secondsLeft(now))
        val digitsSp = when {
            hot -> 25f
            paused -> 18f
            timeText.length > 5 -> 18f
            else -> 21f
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

        // 5. Slim progress bar along the pill's bottom edge
        val barInset = 12 * dp
        val barH = 2.5f * dp
        val barTop = h - 5.5f * dp - barH
        val trackW = (w - 2 * barInset).coerceAtLeast(1f)
        bar.set(barInset, barTop, barInset + trackW, barTop + barH)
        fill.color = l.track
        c.drawRoundRect(bar, barH / 2, barH / 2, fill)
        if (frac > 0f) {
            val fillW = max(trackW * frac, barH)
            bar.set(barInset, barTop, barInset + fillW, barTop + barH)
            if (hot) {
                fill.shader = null
                fill.color = l.glassHotBar
            } else {
                fill.shader = LinearGradient(bar.left, barTop, bar.right, barTop, l.glassProgressA, l.glassProgressB, Shader.TileMode.CLAMP)
                fill.alpha = if (paused) 96 else 255
            }
            c.drawRoundRect(bar, barH / 2, barH / 2, fill)
            fill.shader = null
            fill.alpha = 255
        }

        if (hot) postInvalidateOnAnimation()
    }

    companion object {
        const val RADIUS_DP = 16f
        const val HEIGHT_DP = 52f
        const val HOT_HEIGHT_DP = 56f
        const val MIN_WIDTH_DP = 148f
        const val MAX_LABEL_DP = 136f
        const val PAD_H_DP = 14f
        const val GAP_DP = 12f
        const val BAR_RESERVE_DP = 7f
    }
}
