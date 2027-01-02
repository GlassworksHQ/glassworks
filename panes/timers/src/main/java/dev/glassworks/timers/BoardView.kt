/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import dev.glassworks.TimerBoard
import dev.glassworks.i18n.Catalog
import dev.glassworks.ui.Inter
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

private val T = Catalog("timers")

/**
 * The timer board: with [MIN_TIMERS] or more timers, the group is one quiet opaque glass card listing them soonest
 * first. Up to [MAX_ROWS] rows, fewer on a screen too short for them, then "+N more". "Hide" in the heading on a touch
 * screen only ([touch]).
 *
 * Each row carries a slim theme progress bar underneath (dimmed when paused; no amber in the last 10 seconds).
 * Zero allocations during steady-state [onDraw]; the overlay redraws it once a second. Main thread.
 */
class BoardView(context: Context) : View(context) {

    var timers: List<TimerBoard.Shown> = emptyList()
        set(v) {
            val resize = v.size != field.size
            field = v
            if (resize) requestLayout()
            invalidate()
        }

    var look: TimerLook = TimerLook.DEFAULT
        set(v) {
            if (v !== field) {
                field = v
                barShader = null
                invalidate()
            }
        }

    /** A touch screen: the heading offers "Hide". */
    var touch = true
        set(v) { if (v != field) { field = v; invalidate() } }

    /** How many timers have a row, from the last measure: what the screen's height leaves room for. */
    var rows = 0
        private set

    /** Where "Hide" is, in this view's coordinates (empty without [touch]). */
    val hideBox = RectF()

    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val head = text(11.5f, Inter.MEDIUM).apply { letterSpacing = 0.14f }
    private val hide = text(12.5f, Inter.MEDIUM).apply { textAlign = Paint.Align.RIGHT }
    private val name = text(15f, Inter.REGULAR)
    private val line = text(12f, Inter.REGULAR)
    private val time = text(17f, Inter.LIGHT).apply { textAlign = Paint.Align.RIGHT; fontFeatureSettings = "tnum" }
    private val card = RectF()
    private val barRect = RectF()
    private val pill = RectF()
    private val barMatrix = Matrix()
    private var barShader: LinearGradient? = null

    init {
        outlineProvider = null
        elevation = 0f
    }

    override fun hasOverlappingRendering() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val maxW = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE
        else MeasureSpec.getSize(widthMeasureSpec)
        val w = min((WIDTH_DP * dp).toInt(), maxW)
        val roomDp = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) Float.MAX_VALUE
        else MeasureSpec.getSize(heightMeasureSpec) / dp
        rows = rowsFor(timers.size, roomDp)
        setMeasuredDimension(w, (heightDp(timers.size, rows) * dp).toInt())
    }

    override fun onDraw(c: Canvas) {
        val l = look
        val now = SystemClock.elapsedRealtime()
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val r = 20f * dp
        card.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp)

        // Quiet opaque glass fill + flat hairline border (no glow wash, no drop shadow).
        fill.shader = null
        fill.color = l.glass
        fill.alpha = 255
        c.drawRoundRect(card, r, r, fill)

        stroke.strokeWidth = 1f * dp
        stroke.shader = null
        stroke.alpha = 255
        stroke.color = l.edgeStrong
        c.drawRoundRect(card, r, r, stroke)

        val pad = PAD_DP * dp
        val left = pad + 10 * dp
        val right = w - pad - 10 * dp

        // Heading: "TIMERS · 4", and "Hide" on a touch screen.
        val hb = pad + 6 * dp + 14 * dp
        head.color = l.glassMu
        c.drawText(TimerTexts.boardTitle(timers.size).uppercase(Locale.getDefault()), left, hb, head)
        hideBox.setEmpty()
        if (touch) {
            val hw = hide.measureText(HIDE)
            val ph = 22 * dp
            val cy = hb - 4.5f * dp
            pill.set(right - hw - 18 * dp, cy - ph / 2, right + 2 * dp, cy + ph / 2)
            fill.color = TimerLook.withAlpha(l.glassInk, if (l.light) 0.06f else 0.08f)
            c.drawRoundRect(pill, ph / 2, ph / 2, fill)
            hide.color = l.glassMu
            c.drawText(HIDE, right - 8 * dp, baseline(hide, cy), hide)
            hideBox.set(right - hw - 20 * dp, 0f, w, pad + HEAD_DP * dp + 4 * dp)
        }

        var top = pad + HEAD_DP * dp
        for ((i, t) in listed(now).withIndex()) {
            if (i > 0) {
                stroke.strokeWidth = 1f * dp
                stroke.color = l.edge
                c.drawLine(left, top, right, top, stroke)
            }
            drawRow(c, t, now, left, right, top)
            top += ROW_DP * dp
        }
        val more = TimerTexts.boardMore(timers.size, rows)
        if (more.isNotEmpty()) {
            line.color = l.glassMu
            c.drawText(more, left, top + MORE_DP * dp * 0.62f, line)
        }
    }

    /** The timers with a row, soonest first. */
    private fun listed(now: Long) = timers.sortedWith(compareBy({ it.secondsLeft(now) }, { it.id })).take(rows)

    /** The timer whose row is at [y], in this view's coordinates. */
    fun timerAt(y: Float): TimerBoard.Shown? {
        val row = floor((y / dp - PAD_DP - HEAD_DP) / ROW_DP).toInt()
        return listed(SystemClock.elapsedRealtime()).getOrNull(row)
    }

    /** Board row: name + length on the left, tabular time on the right, slim theme progress bar underneath. */
    private fun drawRow(c: Canvas, t: TimerBoard.Shown, now: Long, left: Float, right: Float, top: Float) {
        val l = look
        val paused = !t.active
        val frac = t.remaining(now).coerceIn(0f, 1f)
        val rowH = ROW_DP * dp
        val textCenterY = top + (rowH - 11 * dp) / 2f

        val shown = TimerTexts.boardTime(t, now)
        val timeSp = if (paused) 14.5f else 17f
        time.textSize = timeSp * dp
        time.typeface = Inter.typeface(context, if (paused) Inter.REGULAR else Inter.LIGHT, timeSp)
        time.color = if (paused) l.glassMu else l.glassInk
        c.drawText(shown, right, baseline(time, textCenterY), time)

        val room = max(0f, right - time.measureText(shown) - 12 * dp - left)
        name.color = l.glassInk
        line.color = l.glassMu
        val sub = TimerTexts.boardLine(t, now)
        val nameY = if (sub.isEmpty()) baseline(name, textCenterY) else textCenterY - 2 * dp
        c.drawText(fit(t.label, name, room), left, nameY, name)
        if (sub.isNotEmpty()) c.drawText(fit(sub, line, room), left, textCenterY + 13 * dp, line)

        // Slim 2.5 dp progress bar along the bottom of the row.
        val barH = 2.5f * dp
        val barTop = top + rowH - 8.5f * dp - barH
        val trackW = (right - left).coerceAtLeast(1f)
        barRect.set(left, barTop, left + trackW, barTop + barH)
        fill.shader = null
        fill.color = l.track
        c.drawRoundRect(barRect, barH / 2f, barH / 2f, fill)
        if (frac > 0f) {
            val fillW = max(trackW * frac, barH)
            barRect.set(left, barTop, left + fillW, barTop + barH)
            val shader = barShader ?: LinearGradient(
                0f, 0f, 1f, 0f, l.progressA, l.progressB, Shader.TileMode.CLAMP,
            ).also { barShader = it }
            barMatrix.setScale(fillW.coerceAtLeast(1f), 1f)
            barMatrix.postTranslate(left, barTop)
            shader.setLocalMatrix(barMatrix)
            barPaint.shader = shader
            barPaint.alpha = if (paused) 64 else 255
            c.drawRoundRect(barRect, barH / 2f, barH / 2f, barPaint)
            barPaint.shader = null
            barPaint.alpha = 255
        }
    }

    private fun fit(s: String, p: TextPaint, room: Float) =
        TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString()

    private fun baseline(p: Paint, cy: Float) = p.fontMetrics.let { cy - (it.ascent + it.descent) / 2f }

    private fun text(sp: Float, weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp * dp
        typeface = Inter.typeface(context, weight, sp)
    }

    companion object {
        /** The group becomes a board at this many timers; fewer stay pills. */
        const val MIN_TIMERS = 3
        /** At most this many rows; the rest are "+N more". */
        const val MAX_ROWS = 5
        const val WIDTH_DP = 300f
        const val PAD_DP = 10f
        const val HEAD_DP = 34f
        const val ROW_DP = 54f
        const val MORE_DP = 30f
        /** The heading's "Hide", read as drawn. */
        val HIDE: String get() = T("timers.board.hide")

        /** How many of [n] timers get a row in [roomDp] of height. The "+N more" line keeps its place; one row always shows. */
        fun rowsFor(n: Int, roomDp: Float = Float.MAX_VALUE): Int {
            var rows = min(n, MAX_ROWS)
            while (rows > 1 && heightDp(n, rows) > roomDp) rows--
            return rows
        }

        /** The board's height for [n] timers, [rows] of them listed. */
        fun heightDp(n: Int, rows: Int = rowsFor(n)): Float =
            2 * PAD_DP + HEAD_DP + rows * ROW_DP + (if (n > rows) MORE_DP else 0f)
    }
}
