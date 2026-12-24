/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.SetupLight
import kotlin.math.abs
import kotlin.math.min

/**
 * The dashboards to open first (#1878), as small screens in the panel's own shape: the chosen one in front, the next one
 * behind it, and round again after the last. A swipe or a tap on the one behind chooses it. What's on them is a sketch:
 * only their names are the home's own. Main thread.
 */
internal class DashboardCarousel(context: Context, private val names: List<String>, private val onChoose: (String) -> Unit) : ViewGroup(context) {
    private val dp = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val cards = names.mapIndexed { i, n -> Card(context, n, i) }

    var chosen = 0
        private set

    /** Where the row stands: a whole number is that card in front. */
    private var at = 0f
    private var slide: ValueAnimator? = null
    private var downX = 0f
    private var downAt = 0f
    private var dragging = false

    init {
        clipChildren = false
        cards.forEach { c -> addView(c); c.setOnClickListener { choose(names.indexOf(c.name)) } }
    }

    fun show(name: String) {
        val i = names.indexOf(name).coerceAtLeast(0)
        if (i != chosen) go(i)
        cards.forEachIndexed { j, c -> c.chosen = j == chosen }
    }

    private fun choose(i: Int) {
        if (i !in names.indices) return
        go(i)
        onChoose(names[i])
    }

    /** To card [i], the short way round. */
    private fun go(i: Int) {
        chosen = i
        cards.forEachIndexed { j, c -> c.chosen = j == i }
        val n = names.size
        val from = at
        var to = i.toFloat()
        while (to - from > n / 2f) to -= n
        while (from - to > n / 2f) to += n
        slide?.cancel()
        if (!isLaidOut || !isShown || !Motion.animatorsOn(context)) { at = i.toFloat(); place(); return }
        slide = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 480
            interpolator = PlateStack.OUT
            addUpdateListener { at = from + (to - from) * it.animatedFraction; place() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { at = chosen.toFloat(); place() }
            })
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val screen = resources.displayMetrics
        val shape = (screen.widthPixels.toFloat() / screen.heightPixels.coerceAtLeast(1)).coerceIn(0.62f, 2f)
        // As tall as the prototype's 162, or as wide as leaves the next one in sight.
        val h = min(min(176f * dp, screen.heightPixels * 0.38f), w * (if (names.size > 1) 0.74f else 1f) / shape)
        cards.forEach { it.measure(MeasureSpec.makeMeasureSpec((h * shape).toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h.toInt(), MeasureSpec.EXACTLY)) }
        setMeasuredDimension(w, h.toInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        cards.forEach { it.layout(0, 0, it.measuredWidth, it.measuredHeight) }
        place()
    }

    private fun place() {
        val n = names.size
        cards.forEachIndexed { i, c ->
            var d = i - at
            // Every card is ahead of the one in front, but for the one just swiped away.
            while (d < -0.999f) d += n
            while (d >= n - 0.999f && n > 1) d -= n
            val near = min(1f, abs(d))
            c.pivotX = 0f
            c.pivotY = c.height / 2f
            c.scaleX = 1f - 0.16f * near
            c.scaleY = c.scaleX
            c.translationX = c.width * (if (d >= 0f) d * 0.86f else d * 0.6f)
            c.alpha = when { d < 0f -> 1f + d; d <= 1f -> 1f - 0.55f * d; d < 2f -> 0.45f * (2f - d); else -> 0f }.coerceIn(0f, 1f)
            c.translationZ = -near * dp
            c.visibility = if (c.alpha > 0.01f) View.VISIBLE else View.INVISIBLE
        }
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (names.size < 2) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.x; downAt = at; dragging = false }
            MotionEvent.ACTION_MOVE -> if (abs(ev.x - downX) > slop) { slide?.cancel(); downAt = at; downX = ev.x; dragging = true; parent.requestDisallowInterceptTouchEvent(true); return true }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (names.size < 2) return false
        val step = (cards.first().width * 0.86f).coerceAtLeast(1f)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> return true
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(ev.x - downX) > slop) { slide?.cancel(); dragging = true; parent.requestDisallowInterceptTouchEvent(true) }
                if (dragging) { at = downAt + ((downX - ev.x) / step).coerceIn(-1f, 1f); place() }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (dragging) {
                dragging = false
                val moved = at - downAt
                choose(Math.floorMod(chosen + if (moved > 0.2f) 1 else if (moved < -0.2f) -1 else 0, names.size))
            }
        }
        return true
    }

    override fun onDetachedFromWindow() { slide?.end(); super.onDetachedFromWindow() }

    /** One small dashboard. */
    private class Card(context: Context, val name: String, seed: Int) : View(context) {
        private val dp = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
        private val words = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Glass.TX; typeface = Inter.typeface(context, Inter.MEDIUM, 14f) }
        private val shape = Path()
        private val wave = Path()
        private val rows = LAYOUTS[seed % LAYOUTS.size]
        private var shown = name

        var chosen = false
            set(v) { if (field != v) { field = v; isSelected = v; invalidate() } }

        init {
            isFocusable = true
            contentDescription = name
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.RadioButton"
            info.isCheckable = true
            @Suppress("DEPRECATION") // its replacement is Android 16's
            info.isChecked = chosen
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            shape.rewind()
            shape.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), 14 * dp, 14 * dp, Path.Direction.CW)
            words.textSize = h * 0.075f
            val room = w * 0.8f
            shown = if (words.measureText(name) <= room) name else name.take(words.breakText(name, true, room, null)).trimEnd() + "…"
        }

        override fun onDraw(c: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            val u = h / 100f
            c.save()
            c.clipPath(shape)
            c.drawColor(0xFF111113.toInt())
            fill.color = 0xFF18181B.toInt()
            c.drawRect(0f, 0f, w, 15 * u, fill)
            line.color = Glass.MU
            line.strokeWidth = 0.9f * u
            for (i in 0..2) c.drawLine(5 * u, (5.2f + 2.3f * i) * u, 10 * u, (5.2f + 2.3f * i) * u, line)
            c.drawText(shown, 14 * u, 10.2f * u, words)
            // Columns of tiles and a graph or two, as many as the screen is wide.
            val columns = (w / (58 * u)).toInt().coerceIn(1, 3)
            val gap = 3.4f * u
            val side = 4.5f * u
            val cw = (w - 2 * side - gap * (columns - 1)) / columns
            for (k in 0 until columns) {
                val x = side + k * (cw + gap)
                var y = 21 * u
                fill.color = 0x33FFFFFF
                c.drawRoundRect(x + u, y, x + cw * 0.4f, y + 2.6f * u, 1.3f * u, 1.3f * u, fill)
                y += 6.5f * u
                for (kind in rows[k]) {
                    val tall = if (kind == 'g') 28 * u else 14 * u
                    if (kind == '2') { tile(c, x, y, (cw - gap) / 2, tall, u, lit = true, k); tile(c, x + (cw + gap) / 2, y, (cw - gap) / 2, tall, u, lit = false, k + 1) }
                    else tile(c, x, y, cw, tall, u, lit = kind == 'o', k + y.toInt() % 3)
                    if (kind == 'g') graph(c, x, y, cw, tall, u, HUES[k % HUES.size])
                    y += tall + gap
                }
            }
            c.restore()
            line.color = if (chosen) Glass.TX else 0x24FFFFFF
            line.strokeWidth = if (chosen) 2.5f * dp else dp
            val i = line.strokeWidth / 2
            c.drawRoundRect(i, i, w - i, h - i, 14 * dp - i, 14 * dp - i, line)
        }

        private fun tile(c: Canvas, x: Float, y: Float, w: Float, h: Float, u: Float, lit: Boolean, hue: Int) {
            fill.color = 0xFF1C1C1F.toInt()
            c.drawRoundRect(x, y, x + w, y + h, 3.2f * u, 3.2f * u, fill)
            if (h > 20 * u) return
            val k = if (lit) HUES[Math.floorMod(hue, HUES.size)] else 0xFF9CA3AF.toInt()
            fill.color = SetupLight.fade(k, 0.22f)
            c.drawCircle(x + 7 * u, y + h / 2, 4 * u, fill)
            fill.color = SetupLight.fade(k, 0.9f)
            c.drawCircle(x + 7 * u, y + h / 2, 1.5f * u, fill)
            fill.color = 0x55FFFFFF
            c.drawRoundRect(x + 13.5f * u, y + h / 2 - 2.6f * u, min(x + w - 3 * u, x + 26 * u), y + h / 2 - 0.6f * u, u, u, fill)
            fill.color = 0x26FFFFFF
            c.drawRoundRect(x + 13.5f * u, y + h / 2 + 0.9f * u, min(x + w - 4 * u, x + 21 * u), y + h / 2 + 2.6f * u, u, u, fill)
        }

        private fun graph(c: Canvas, x: Float, y: Float, w: Float, h: Float, u: Float, hue: Int) {
            wave.rewind()
            wave.moveTo(x + u, y + h * 0.75f)
            wave.cubicTo(x + w * 0.25f, y + h * 0.95f, x + w * 0.4f, y + h * 0.4f, x + w * 0.6f, y + h * 0.5f)
            wave.cubicTo(x + w * 0.75f, y + h * 0.58f, x + w * 0.85f, y + h * 0.75f, x + w - u, y + h * 0.45f)
            line.color = hue
            line.strokeWidth = 0.9f * u
            c.drawPath(wave, line)
        }

        private companion object {
            /** Each sketch's columns: `2` two tiles, `o` one that's on, `t` one that's off, `g` a graph. */
            val LAYOUTS = listOf(listOf("22g", "ott", "og"), listOf("222", "og", "gt"), listOf("g2", "gt", "ot"), listOf("ot2", "g2", "to"))
            val HUES = intArrayOf(0xFFFBBF24.toInt(), 0xFF38BDF8.toInt(), 0xFF34D399.toInt(), 0xFFF59E5B.toInt(), 0xFFA78BFA.toInt())
        }
    }
}
