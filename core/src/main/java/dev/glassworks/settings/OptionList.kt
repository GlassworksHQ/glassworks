/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.StateListDrawable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import java.text.Normalizer

/**
 * A sheet's options one under the other, a round mark before each and [picked]'s filled (Uplight, #4449). A tap only marks
 * another; the sheet applies it. Longer than its room, it scrolls, and starts where the picked one shows. A [long] one has a scroll
 * bar too, and can be searched ([filter], [OptionSearch]). [ids]: an option's id is an entity's, and tells two of one name apart.
 */
internal class OptionList(context: Context, private val g: Glass, options: List<Pair<String, String>>, picked: String, ids: Boolean = false) : ScrollView(context) {
    var picked = picked
        private set(v) {
            if (field == v) return
            val was = field
            field = v
            rows.filter { it.id == was || it.id == v }.forEach { it.marked() }
        }

    /** Names two options share: their ids tell them apart. */
    private val twice = if (!ids) emptySet() else options.groupingBy { it.second }.eachCount().filterValues { it > 1 }.keys

    /** Too many to look through. */
    val long = options.size > LONG

    private val rows = options.mapIndexed { i, (id, name) -> Row(id, name, ids && (long || name in twice) && id.isNotEmpty() && id != name, last = i == options.lastIndex) }

    /** Somebody picked one. */
    var onPick: () -> Unit = {}
    /** Someone has touched it or picked in it: it stays where it is. */
    private var used = false

    init {
        isVerticalScrollBarEnabled = long
        isScrollbarFadingEnabled = false
        isVerticalFadingEdgeEnabled = true
        setFadingEdgeLength(g.px(28f))
        overScrollMode = OVER_SCROLL_NEVER
        addView(LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; rows.forEach { addView(it, LinearLayout.LayoutParams(-1, -2)) } }, LayoutParams(-1, -2))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        // Also when its room changes as the sheet opens.
        if (used || height == 0) return
        rows.firstOrNull { it.id == picked }?.let { scrollTo(0, it.top - (height - it.height) / 2) }
    }

    /** Shows only the options with each of the [words] in what they say, whatever the case and the accents. False when there are none. */
    fun filter(words: String): Boolean {
        val wanted = plain(words).split(' ').filter { it.isNotEmpty() }
        used = true
        rows.forEach { it.visibility = if (wanted.all(it.words::contains)) VISIBLE else GONE }
        scrollTo(0, 0)
        return rows.any { it.visibility == VISIBLE }
    }

    override fun dispatchTouchEvent(e: MotionEvent): Boolean {
        used = true
        return super.dispatchTouchEvent(e)
    }

    private inner class Row(val id: String, name: String, withId: Boolean, private val last: Boolean) : TextView(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val words = plain(if (withId) "$name $id" else name)

        init {
            text = if (!withId) name else SpannableString("$name\n$id").apply {
                setSpan(ForegroundColorSpan(Glass.MU), name.length + 1, length, 0)
                setSpan(RelativeSizeSpan(0.8f), name.length + 1, length, 0)
            }
            textSize = 17f
            typeface = Inter.typeface(context, Inter.REGULAR, 17f)
            setTextColor(Glass.TX)
            includeFontPadding = false
            gravity = Gravity.CENTER_VERTICAL
            minHeight = g.px(ROW_DP)
            setPaddingRelative(g.px(MARK_DP + 14f), g.px(10f), g.px(6f), g.px(10f))
            isFocusable = true
            background = StateListDrawable().apply { addState(intArrayOf(android.R.attr.state_pressed), ColorDrawable(Color.argb(15, 255, 255, 255))) }
            setOnClickListener { used = true; this@OptionList.picked = id; onPick() }
        }

        override fun onDraw(c: Canvas) {
            super.onDraw(c)
            val r = g.px(MARK_DP) / 2f
            val x = if (layoutDirection == LAYOUT_DIRECTION_RTL) width - r else r
            val on = this@OptionList.picked == id
            val wide = g.dp * if (on) 6f else 1.5f
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = wide
            paint.color = if (on) Glass.TX else g.colors.fa
            c.drawCircle(x, height / 2f, r - wide / 2, paint)
            val hair = g.dp.coerceAtLeast(1f)
            if (!last) { paint.style = Paint.Style.FILL; paint.color = Glass.BD; c.drawRect(0f, height - hair, width.toFloat(), height.toFloat(), paint) }
            // Reached with a keyboard or a remote.
            if (isFocused && !isInTouchMode) {
                val ring = g.dp * 2
                paint.style = Paint.Style.STROKE; paint.strokeWidth = ring; paint.color = Glass.TX
                c.drawRoundRect(ring / 2, ring / 2, width - ring / 2, height - ring / 2, g.dp * 12, g.dp * 12, paint)
            }
        }

        override fun onFocusChanged(focused: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
            super.onFocusChanged(focused, direction, previouslyFocusedRect)
            if (focused) used = true
            invalidate()
        }

        /** It's the picked one now, or no longer: a screen reader on it hears that at once. */
        fun marked() {
            invalidate()
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        }

        override fun getAccessibilityClassName(): CharSequence = RadioButton::class.java.name

        override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
            super.onInitializeAccessibilityEvent(event)
            event.isChecked = this@OptionList.picked == id
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.isCheckable = true
            @Suppress("DEPRECATION") info.isChecked = this@OptionList.picked == id
        }
    }

    private companion object {
        /** More options than this don't show at once on any panel. */
        const val LONG = 15
        val MARKS = Regex("\\p{M}+")
        fun plain(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(MARKS, "").lowercase()
        const val ROW_DP = 50f
        const val MARK_DP = 20f
    }
}
