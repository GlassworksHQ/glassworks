/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import kotlin.math.ceil

/**
 * Two or three words side by side in a pill, one of them picked (Uplight, #4449). A tap picks another at once. Words too long
 * for one line together stand one under the other.
 */
internal class Segment(context: Context, private val g: Glass, options: List<Pair<String, String>>, private val onPick: (String) -> Unit) : LinearLayout(context) {
    /** The picked option's id. */
    var picked: String? = null
        set(v) { if (field != v) { field = v; parts.forEach { it.restyle() } } }

    /** Decided elsewhere for now: it shows, and can't be changed here. */
    var fixed = false
        set(v) { if (field != v) { field = v; alpha = if (v) 0.45f else 1f; parts.forEach { it.isEnabled = !v } } }

    private val parts = options.map { (id, name) -> Part(id, name) }

    init {
        gravity = Gravity.CENTER_VERTICAL
        background = g.surface(999f, g.colors.s2)
        setPadding(g.px(EDGE), 0, g.px(EDGE), 0)
        parts.forEach { addView(it, LayoutParams(-2, -2)) }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val room = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(widthMeasureSpec)
        val stack = parts.sumOf { it.wide } + paddingLeft + paddingRight > room
        if (stack != (orientation == VERTICAL)) {
            orientation = if (stack) VERTICAL else HORIZONTAL
            background = g.surface(if (stack) 24f else 999f, g.colors.s2)
            parts.forEach { it.maxLines = if (stack) 3 else 1; it.layoutParams = LayoutParams(if (stack) -1 else -2, -2) }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private inner class Part(private val id: String, name: String) : TextView(context) {
        /** Room beside the letters: a text is cut at its padding, and a last letter can reach a pixel past its own width. */
        val wide: Int

        init {
            text = name
            textSize = 14.5f
            typeface = Inter.typeface(context, Inter.MEDIUM, 14.5f)
            includeFontPadding = false
            maxLines = 1
            gravity = Gravity.CENTER
            minHeight = g.px(48f)
            wide = ceil(paint.measureText(name)).toInt() + g.px(32f)
            minWidth = wide
            setOnClickListener { if (this@Segment.picked != id) { this@Segment.picked = id; onPick(id) } }
            isFocusable = true
            restyle()
        }

        fun restyle() {
            val on = this@Segment.picked == id
            setTextColor(if (on) Glass.TX else Glass.MU)
            // The whole height takes a tap; what shows is a little less.
            background = InsetDrawable(GradientDrawable().apply {
                cornerRadius = 999f
                setColor(if (on) Color.argb(33, 255, 255, 255) else Color.TRANSPARENT)
                if (isFocused && !isInTouchMode) setStroke(g.px(2f), Glass.TX)
            }, 0, g.px(EDGE), 0, g.px(EDGE))
            // An inset is a background's padding too.
            setPadding(g.px(12f), g.px(EDGE), g.px(12f), g.px(EDGE))
        }

        override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(focused, direction, previouslyFocusedRect)
            restyle()
        }

        override fun getAccessibilityClassName(): CharSequence = RadioButton::class.java.name

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isCheckable = true
            @Suppress("DEPRECATION") info.isChecked = this@Segment.picked == id
        }
    }

    private companion object {
        /** Between the pill's edge and the picked word's own. */
        const val EDGE = 3f
    }
}

/** [words] with [control] at their end, or under them where it would leave them less than half the row. */
internal class WordsBeside(context: Context, private val words: View, private val control: View, private val gap: Int, private val least: Int) : ViewGroup(context) {
    private var under = false
    private val pad = gap * 5 / 8

    init { addView(words); addView(control) }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        control.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), free)
        val left = w - control.measuredWidth - gap
        under = left < w / 2
        words.measure(MeasureSpec.makeMeasureSpec(if (under) w else left, MeasureSpec.EXACTLY), free)
        val content = if (under) words.measuredHeight + pad + control.measuredHeight else maxOf(words.measuredHeight, control.measuredHeight)
        val high = maxOf(content + 2 * pad, least)
        // As high as the row beside it, when it's told so.
        setMeasuredDimension(w, if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.EXACTLY) MeasureSpec.getSize(heightMeasureSpec) else high)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        fun put(v: View, start: Int, y: Int) {
            val x = if (rtl) width - start - v.measuredWidth else start
            v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        }
        if (under) {
            val top = (height - words.measuredHeight - pad - control.measuredHeight) / 2
            put(words, 0, top)
            put(control, 0, top + words.measuredHeight + pad)
        } else {
            put(words, 0, (height - words.measuredHeight) / 2)
            put(control, width - control.measuredWidth, (height - control.measuredHeight) / 2)
        }
    }
}
