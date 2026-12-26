/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * A step's words and choices beside the stack (#1878): a heading, a line, a QR code, the step's own view and its status
 * line, with the buttons under them. It all sits in the middle of the room it has. When it doesn't fit, what's over the
 * buttons scrolls and the buttons stay; with big letters on a small screen, where the buttons alone would take the
 * room, they scroll with the rest. Main thread.
 */
internal class SetupColumn(context: Context, head: List<View>, val qr: View, tail: List<View>, buttons: List<View>) : ViewGroup(context) {
    private val dp = resources.displayMetrics.density
    private fun px(v: Float) = (v * dp).toInt()

    private val head = stack(head)
    private val tail = stack(tail)
    private val foot = Flow(context, px(BUTTON_GAP), px(4f)).apply { buttons.forEach { addView(it) } }
    private val words = Words(context)
    private val scroll = ScrollView(context).apply {
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(px(28f))
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        clipChildren = false
        addView(words, FrameLayout.LayoutParams(-1, -2))
    }

    /** The buttons go with what scrolls: there's no room for them to stay. */
    private var footScrolls = false

    /** What's over the buttons doesn't fit, and scrolls. */
    val scrolls: Boolean get() = scroll.canScrollVertically(1) || scroll.canScrollVertically(-1)

    init {
        clipChildren = false
        addView(scroll)
        addView(foot)
    }

    private fun stack(views: List<View>) = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        views.forEach { v -> if (v.layoutParams == null) addView(v, LinearLayout.LayoutParams(-1, -2)) else addView(v) }
    }

    fun toTop() = scroll.scrollTo(0, 0)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        foot.measure(exactly(w), free)
        val buttons = foot.shown()
        val gap = if (buttons) px(FOOT_GAP) else 0
        val under = if (buttons) foot.measuredHeight + gap else 0
        footScrolls = buttons && (h - under) < px(LEAST_ROOM)
        val home: ViewGroup = if (footScrolls) words else this
        if (foot.parent !== home) { (foot.parent as ViewGroup).removeView(foot); home.addView(foot) }
        val room = if (footScrolls) h else (h - under).coerceAtLeast(0)
        words.room = if (footScrolls) (h - under).coerceAtLeast(0) else room
        words.footGap = gap
        words.measure(exactly(w), free)
        scroll.measure(exactly(w), exactly(minOf(words.measuredHeight, room)))
        setMeasuredDimension(w, h)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val gap = if (foot.shown()) px(FOOT_GAP) else 0
        val under = if (footScrolls || !foot.shown()) 0 else foot.measuredHeight + gap
        val top = ((b - t - scroll.measuredHeight - under) / 2).coerceAtLeast(0)
        scroll.layout(0, top, r - l, top + scroll.measuredHeight)
        // What scrolls ends at the buttons. What doesn't may glow past its edges: a code's light does.
        clipChildren = words.measuredHeight > scroll.measuredHeight
        if (!footScrolls) (top + scroll.measuredHeight + gap).let { y -> foot.layout(0, y, r - l, y + foot.measuredHeight) }
    }

    /** The words, the code and the step's view: one under the other, or the code beside the words where that saves the scroll. */
    private inner class Words(context: Context) : ViewGroup(context) {
        var room = 0
        var footGap = 0
        private var beside = false
        /**
         * An empty one is measured and laid out too: a view left out of a layout keeps asking for one, and what's added to it
         * later then never reaches the screen.
         */
        private val rows get() = listOf(head, qr, tail).filter { it.visibility != View.GONE }

        /** The gap over [v], the [i]th of [rows]: only around the code, and only to something. */
        private fun gapOver(rows: List<View>, i: Int) = when {
            i == 0 || rows[i].let { it is LinearLayout && !it.shown() } -> 0
            rows[i] === qr || rows[i - 1] === qr -> px(QR_GAP)
            else -> 0
        }

        init { clipChildren = false; addView(head); addView(qr); addView(tail) }

        private val withFoot get() = foot.parent === this

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            var h = 0
            beside = false
            val rows = rows
            rows.forEachIndexed { i, v ->
                v.measure(if (v === qr) MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST) else exactly(w), free)
                h += v.measuredHeight + gapOver(rows, i)
            }
            if (qr.visibility != View.GONE && h > room && w - qr.measuredWidth - px(BESIDE_GAP) >= px(LEAST_WORDS)) {
                beside = true
                val own = w - qr.measuredWidth - px(BESIDE_GAP)
                val text = rows.filter { it !== qr }
                text.forEach { it.measure(exactly(own), free) }
                h = maxOf(qr.measuredHeight, text.sumOf { it.measuredHeight })
            }
            setMeasuredDimension(w, h + if (withFoot) footGap + foot.measuredHeight else 0)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val w = r - l
            val rows = rows
            var y = 0
            if (beside) {
                val h = measuredHeight - if (withFoot) footGap + foot.measuredHeight else 0
                val text = rows.filter { it !== qr }
                y = (h - text.sumOf { it.measuredHeight }) / 2
                text.forEach { it.layout(0, y, it.measuredWidth, y + it.measuredHeight); y += it.measuredHeight }
                qr.layout(w - qr.measuredWidth, (h - qr.measuredHeight) / 2, w, (h + qr.measuredHeight) / 2)
                y = h
            } else rows.forEachIndexed { i, v ->
                y += gapOver(rows, i)
                v.layout(0, y, v.measuredWidth, y + v.measuredHeight)
                y += v.measuredHeight
            }
            if (withFoot) foot.layout(0, y + footGap, w, y + footGap + foot.measuredHeight)
        }
    }

    /** Buttons in a row, on to a next one where they don't fit. A child as wide as the row has one to itself. */
    class Flow(context: Context, private val gap: Int, private val lines: Int) : ViewGroup(context) {
        private fun kids() = (0 until childCount).map(::getChildAt).filter { it.visibility != View.GONE }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val w = MeasureSpec.getSize(widthMeasureSpec)
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            kids().forEach { it.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), free) }
            setMeasuredDimension(w, place(w) { _, _, _ -> })
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            place(r - l) { v, x, y -> v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) }
        }

        /** Every child where it goes in a width of [w], and how tall that comes out. */
        private inline fun place(w: Int, put: (View, Int, Int) -> Unit): Int {
            val out = ArrayList<ArrayList<View>>()
            var x = 0
            for (v in kids()) {
                val need = if (out.isEmpty() || x == 0) v.measuredWidth else x + gap + v.measuredWidth
                if (out.isEmpty() || need > w) { out += arrayListOf(v); x = v.measuredWidth } else { out.last().add(v); x = need }
            }
            var y = 0
            out.forEachIndexed { i, line ->
                if (i > 0) y += lines
                val tall = line.maxOf { it.measuredHeight }
                var at = 0
                for (v in line) { put(v, at, y + (tall - v.measuredHeight) / 2); at += v.measuredWidth + gap }
                y += tall
            }
            return y
        }
    }

    companion object {
        private const val FOOT_GAP = 20f
        private const val BUTTON_GAP = 18f
        private const val QR_GAP = 18f
        private const val BESIDE_GAP = 20f
        /** The least the words get beside a code. */
        private const val LEAST_WORDS = 176f
        /** The least room over the buttons that keeps them where they are. */
        private const val LEAST_ROOM = 150f

        private fun exactly(size: Int) = MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY)
        private fun ViewGroup.shown() = (0 until childCount).any { getChildAt(it).visibility != View.GONE }
    }
}
