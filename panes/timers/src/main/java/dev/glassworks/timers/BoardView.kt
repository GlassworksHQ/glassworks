/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.timers

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.View
import dev.glassworks.TimerBoard
import dev.glassworks.ui.Inter
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import dev.glassworks.i18n.Catalog

private val T = Catalog("timers")

/**
 * The timer board (#691's approved mockup): with [MIN_TIMERS] or more timers, the group is one glass card that lists
 * them, soonest first. Up to [MAX_ROWS] rows, then "+N more". "Hide" in the heading on a touch screen only ([touch]).
 *
 * Adapts to the active Assist look ([edgeStyle]):
 * - Edge glow ([edgeStyle] true): diagonal `a → b` rim, subtle edge glow wash inside the theme-tinted glass, and a
 *   clean horizontal progress bar under each row.
 * - Orb ([edgeStyle] false): small 36 dp countdown ring on each row over the theme-tinted glass.
 *
 * Drawn in one pass; the overlay redraws it once a second. Main thread.
 */
class BoardView(context: Context) : View(context) {

    var timers: List<TimerBoard.Shown> = emptyList()
        set(v) { val resize = heightDp(v.size) != heightDp(field.size); field = v; if (resize) requestLayout(); invalidate() }

    var look: TimerLook = TimerLook.DEFAULT
        set(v) { if (v !== field) { field = v; invalidate() } }

    /** True in Edge Glow mode (horizontal row progress bars + `a → b` rim); false in Orb mode (mini rings). */
    var edgeStyle = false
        set(v) { if (v != field) { field = v; invalidate() } }

    /** True when docked along the top edge: the soft ambient wash sits near the top of the card. */
    var litFromTop = false
        set(v) { if (v != field) { field = v; invalidate() } }

    /** A touch screen: the heading offers "Hide". */
    var touch = true
        set(v) { if (v != field) { field = v; invalidate() } }

    /** Where "Hide" is, in this view's coordinates (empty without [touch]). */
    val hideBox = RectF()

    private val dp = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val head = text(11.5f, Inter.MEDIUM).apply { letterSpacing = 0.14f }
    private val hide = text(12.5f, Inter.MEDIUM).apply { textAlign = Paint.Align.RIGHT }
    private val name = text(15f, Inter.REGULAR)
    private val line = text(12f, Inter.REGULAR)
    private val time = text(17f, Inter.LIGHT).apply { textAlign = Paint.Align.RIGHT; fontFeatureSettings = "tnum" }
    private val card = RectF()
    private val arc = RectF()
    private val pill = RectF()

    init {
        // A soft shadow from the card's round outline (the RenderThread draws it), so it stands off a light page too.
        outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) =
                outline.setRoundRect(0, 0, view.width, view.height, cornerRadius())
        }
        elevation = 6 * dp
    }

    private fun cornerRadius() = (if (edgeStyle) 20f else 24f) * dp

    override fun hasOverlappingRendering() = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) =
        setMeasuredDimension((WIDTH_DP * dp).toInt(), (heightDp(timers.size) * dp).toInt())

    override fun onDraw(c: Canvas) {
        val l = look
        val now = android.os.SystemClock.elapsedRealtime()
        val w = width.toFloat(); val h = height.toFloat()
        val r = cornerRadius()
        card.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp)

        // Theme-tinted glass fill + subtle ambient theme light wash inside the card.
        fill.shader = null
        fill.color = l.glass
        fill.alpha = if (l.light) 242 else 238
        c.drawRoundRect(card, r, r, fill)
        fill.alpha = 255
        if (edgeStyle) {
            fill.shader = RadialGradient(
                w / 2f, if (litFromTop) 0f else h, max(w * 0.7f, h * 0.7f),
                intArrayOf(TimerLook.withAlpha(l.a, if (l.light) 0.10f else 0.12f), TimerLook.withAlpha(l.a, 0f)),
                floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRoundRect(card, r, r, fill)
            fill.shader = null
        }

        // Card border: diagonal a -> b rim in Edge Glow mode, hairline edge in Orb mode.
        stroke.strokeWidth = 1 * dp
        stroke.alpha = 255
        if (edgeStyle) {
            stroke.color = BLACK
            stroke.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(
                    TimerLook.withAlpha(l.glowA, if (l.light) 0.45f else 0.42f),
                    l.edge,
                    TimerLook.withAlpha(l.glowB, if (l.light) 0.40f else 0.36f),
                ),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
        } else {
            stroke.shader = null
            stroke.color = l.edge
        }
        c.drawRoundRect(card, r, r, stroke)
        stroke.shader = null
        stroke.alpha = 255

        val pad = PAD_DP * dp
        val left = pad + 10 * dp; val right = w - pad - 10 * dp
        // Heading: "TIMERS · 4", and "Hide" on a touch screen.
        val hb = pad + 6 * dp + 14 * dp
        head.color = l.glassMu
        c.drawText(TimerTexts.boardTitle(timers.size).uppercase(Locale.getDefault()), left, hb, head)
        hideBox.setEmpty()
        if (touch) {
            val hw = hide.measureText(HIDE)
            if (edgeStyle) {
                val ph = 22 * dp
                val cy = hb - 4.5f * dp
                pill.set(right - hw - 18 * dp, cy - ph / 2, right + 2 * dp, cy + ph / 2)
                fill.color = TimerLook.withAlpha(l.glassInk, if (l.light) 0.06f else 0.08f)
                c.drawRoundRect(pill, ph / 2, ph / 2, fill)
                hide.color = l.glassMu
                c.drawText(HIDE, right - 8 * dp, baseline(hide, cy), hide)
            } else {
                hide.color = l.glassMu
                c.drawText(HIDE, right, hb, hide)
            }
            // A finger-sized target around the word.
            hideBox.set(right - hw - 20 * dp, 0f, w, pad + HEAD_DP * dp + 4 * dp)
        }

        val rows = rowsFor(timers.size)
        var top = pad + HEAD_DP * dp
        // Soonest first as of now: a paused timer's time stands still while running ones count down between updates.
        val soonest = timers.sortedWith(compareBy({ it.secondsLeft(now) }, { it.id }))
        for ((i, t) in soonest.take(rows).withIndex()) {
            if (i > 0) { stroke.strokeWidth = 1 * dp; stroke.color = l.edge; c.drawLine(left, top, right, top, stroke) }
            if (edgeStyle) edgeRow(c, t, now, left, right, top) else ringRow(c, t, now, left, right, top)
            top += ROW_DP * dp
        }
        val more = TimerTexts.boardMore(timers.size, rows)
        if (more.isNotEmpty()) {
            line.color = l.glassMu
            c.drawText(more, left, top + MORE_DP * dp * 0.62f, line)
        }
    }

    /** Edge Glow board row: name + length on the left, tabular time on the right, slim progress bar underneath. */
    private fun edgeRow(c: Canvas, t: TimerBoard.Shown, now: Long, left: Float, right: Float, top: Float) {
        val l = look
        val hot = t.hot(now)
        val paused = !t.active
        val frac = t.remaining(now)
        val rowH = ROW_DP * dp
        val textCenterY = top + (rowH - 11 * dp) / 2f

        val shown = TimerTexts.boardTime(t, now)
        time.textSize = (if (paused) 14.5f else 17f) * dp
        time.typeface = Inter.typeface(context, if (paused) Inter.REGULAR else Inter.LIGHT, if (paused) 14.5f else 17f)
        time.color = when { hot -> l.hotGlassText; paused -> l.glassMu; else -> l.glassInk }
        c.drawText(shown, right, baseline(time, textCenterY), time)

        val room = max(0f, right - time.measureText(shown) - 12 * dp - left)
        name.color = l.glassInk
        line.color = l.glassMu
        val sub = TimerTexts.boardLine(t, now)
        val nameY = if (sub.isEmpty()) baseline(name, textCenterY) else textCenterY - 2 * dp
        c.drawText(fit(t.label, name, room), left, nameY, name)
        if (sub.isNotEmpty()) c.drawText(fit(sub, line, room), left, textCenterY + 13 * dp, line)

        // Slim 3 dp progress bar along the bottom of the row.
        val barH = 3 * dp
        val barTop = top + rowH - 8.5f * dp - barH
        val trackW = (right - left).coerceAtLeast(1f)
        arc.set(left, barTop, left + trackW, barTop + barH)
        fill.shader = null
        fill.color = l.track
        c.drawRoundRect(arc, barH / 2, barH / 2, fill)
        if (frac > 0f) {
            val fillW = max(trackW * frac, barH)
            arc.set(left, barTop, left + fillW, barTop + barH)
            if (hot) {
                fill.color = l.glassHotBar
            } else {
                fill.shader = LinearGradient(arc.left, barTop, arc.right, barTop, l.glassProgressA, l.glassProgressB, Shader.TileMode.CLAMP)
                fill.alpha = if (paused) 96 else 255
            }
            c.drawRoundRect(arc, barH / 2, barH / 2, fill)
            fill.shader = null
            fill.alpha = 255
        }
    }

    /** Orb board row: small 36 dp ring on the left, name + length, and tabular time on the right. */
    private fun ringRow(c: Canvas, t: TimerBoard.Shown, now: Long, left: Float, right: Float, top: Float) {
        val l = look
        val hot = t.hot(now)
        val paused = !t.active
        val cy = top + ROW_DP * dp / 2
        // The small ring: 36 dp, its track, then what's left from 12 o'clock.
        val rr = 15 * dp
        val cx = left + 18 * dp
        arc.set(cx - rr, cy - rr, cx + rr, cy + rr)
        stroke.strokeWidth = 3 * dp; stroke.color = l.track
        c.drawCircle(cx, cy, rr, stroke)
        val frac = t.remaining(now)
        if (frac > 0f) {
            if (hot) stroke.color = l.hotRing
            else {
                stroke.color = 0xff000000.toInt()
                stroke.shader = LinearGradient(cx - rr, cy - rr, cx + rr, cy + rr, l.a or BLACK, l.b or BLACK, Shader.TileMode.CLAMP)
                stroke.alpha = if (paused) 102 else 255
            }
            c.drawArc(arc, -90f, max(360f * frac, 0.5f), false, stroke)
            stroke.shader = null; stroke.alpha = 255
        }
        // The time on the right, then the name and its line in what's left between.
        val shown = TimerTexts.boardTime(t, now)
        time.textSize = (if (paused) 15f else 17f) * dp
        time.typeface = Inter.typeface(context, if (paused) Inter.REGULAR else Inter.LIGHT, if (paused) 15f else 17f)
        time.color = when { hot -> l.hotGlassText; paused -> l.glassMu; else -> l.glassInk }
        c.drawText(shown, right, baseline(time, cy), time)
        val textLeft = cx + rr + 15 * dp
        val room = max(0f, right - time.measureText(shown) - 12 * dp - textLeft)
        name.color = l.glassInk
        line.color = l.glassMu
        val sub = TimerTexts.boardLine(t, now)
        val nameY = if (sub.isEmpty()) baseline(name, cy) else cy - 2 * dp
        c.drawText(fit(t.label, name, room), textLeft, nameY, name)
        if (sub.isNotEmpty()) c.drawText(fit(sub, line, room), textLeft, cy + 15 * dp, line)
    }

    private fun fit(s: String, p: TextPaint, room: Float) = TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString()

    private fun baseline(p: Paint, cy: Float) = p.fontMetrics.let { cy - (it.ascent + it.descent) / 2 }

    private fun text(sp: Float, weight: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = sp * dp
        typeface = Inter.typeface(context, weight, sp)
    }

    companion object {
        /** The group becomes a board at this many timers; fewer stay pills/rings. */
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
        private const val BLACK = 0xff000000.toInt()

        fun rowsFor(n: Int) = min(n, MAX_ROWS)

        /** The board's height for [n] timers. */
        fun heightDp(n: Int): Float = 2 * PAD_DP + HEAD_DP + rowsFor(n) * ROW_DP + (if (n > MAX_ROWS) MORE_DP else 0f)
    }
}
