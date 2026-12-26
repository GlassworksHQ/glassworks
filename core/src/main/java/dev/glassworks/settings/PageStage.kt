/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.TextView
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassSlider
import dev.glassworks.ui.Inter
import dev.glassworks.ui.PaneIcon
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The top of a settings page (Uplight, #4449): its name ([title]) at the left, the pane's switch ([corner]) at the right, and over
 * the lamp what the page is about: a pane's icon ([icon]) or a number to set ([dial]). With neither it's only as high as the
 * name. The lamp itself is [LitPage]'s, at this view's foot. Main thread.
 */
internal class PageStage(context: Context, private val g: Glass, private val title: TextView, private val corner: View) : ViewGroup(context) {
    /** How high the page is down to the lamp, from the screen's top or the bar's, and how much of that is [above] this view, in dp. */
    data class Shape(val height: Float, val above: Float, val narrow: Boolean) {
        companion object {
            fun of(screen: Float, above: Float, narrow: Boolean) =
                Shape(if (narrow) (screen * 0.45f).coerceIn(200f, 300f) else (246f + (screen - 480f) * 0.2425f).coerceIn(210f, 440f), above, narrow)
        }
    }

    var shape = Shape.of(480f, 20f, narrow = false)
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** A new number from the finger, now and when it lets go or a button sets it. */
    var onMove: ((Float) -> Unit)? = null
    var onSet: ((Float) -> Unit)? = null

    private val label = g.text(15f, Glass.TX).apply { gravity = Gravity.CENTER; setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    private val number = g.heading(90f).apply { gravity = Gravity.CENTER; setSingleLine(); letterSpacing = -0.05f }
    private val lower = round("−", settingsText("settings.stage.lower")) { handle?.nudge(-BY) }
    private val higher = round("+", settingsText("settings.stage.higher")) { handle?.nudge(BY) }
    private var handle: LampHandle? = null
    private var picture: PaneIcon.IconView? = null
    private var pictured: PaneIcon? = null
    private var set: LampDial? = null

    /** The lamp stands at this view's foot. */
    val lit: Boolean get() = set != null || picture != null

    init {
        clipChildren = false
        addView(title)
        addView(corner)
    }

    private fun round(sign: String, name: String, tap: () -> Unit) = g.ghost(sign).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 28 * g.dp)
        typeface = Inter.typeface(context, Inter.LIGHT, 28f)
        setPadding(0, 0, 0, 0)
        contentDescription = name
        setOnClickListener { tap() }
    }

    fun clear() {
        listOfNotNull(handle, picture, label, number, lower, higher).forEach { if (it.parent === this) removeView(it) }
        handle = null; picture = null; pictured = null; set = null
    }

    /** A pane's icon, bright while it's [on]. */
    fun icon(icon: PaneIcon, on: Boolean) {
        if (pictured !== icon) {
            clear()
            pictured = icon
            picture = PaneIcon.IconView(context, icon, Glass.TX, STROKE).also { addView(it, 0) }
        }
        picture?.alpha = if (on) 1f else OFF
    }

    /** [d]'s number, set by a finger, the two buttons, keys or a screen reader. */
    fun dial(d: LampDial) {
        val old = handle?.takeIf { set?.slider?.title == d.slider.title }
        set = d
        lower.contentDescription = settingsText("settings.stage.lower")
        higher.contentDescription = settingsText("settings.stage.higher")
        if (old == null) {
            clear()
            set = d
            handle = LampHandle(context, d.slider.min, d.slider.max, d.slider.step).also { h ->
                h.onMove = { v -> say(v); onMove?.invoke(v) }
                h.onSet = { v -> onSet?.invoke(v) }
                for (v in listOf(label, number)) v.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
                // Read as they stand: lower, the number, higher.
                listOf(lower, h, label, number, higher).forEach(::addView)
            }
        }
        follow()
    }

    /** The number as it is now, unless a finger holds it. */
    fun follow() {
        val d = set ?: return
        val h = handle ?: return
        val words = d.label()
        if (label.text != words) label.text = words
        // Heard as it's read, "Volume, Muted", before the number: a state of its own would be heard in the number's place.
        val name = if (words == d.slider.title) words else "${d.slider.title}, $words"
        if (h.contentDescription != name) h.contentDescription = name
        number.setTextColor(if (d.lit()) Glass.TX else Glass.MU)
        if (h.dragging) return
        val v = d.slider.value()
        if (v != h.value) h.value = v
        say(h.value)
    }

    private fun shown(v: Float) = String.format(Locale.ROOT, "%d", v.roundToInt())

    private fun say(v: Float) {
        val n = shown(v)
        if (number.text.toString() != n) number.text = n
    }

    /** The number shown, and how high the lamp stands for it. */
    val value: Float get() = handle?.value ?: 0f
    fun level(v: Float): Float = set?.let { (v / it.slider.max).coerceIn(0f, 1f) } ?: 1f

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        corner.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), free)
        val beside = w - corner.measuredWidth - if (corner.measuredWidth > 0) g.px(16f) else 0
        val high = g.px(shape.height - shape.above)
        val big = if (shape.narrow) 30f else 35f
        if (!lit) {
            fit(beside, 2, big)
            setMeasuredDimension(w, maxOf(title.measuredHeight, corner.measuredHeight, g.px(48f)))
            return
        }
        val middle: Int
        val top: Int
        val h = handle
        if (h != null) {
            label.measure(MeasureSpec.makeMeasureSpec(w / 2, MeasureSpec.AT_MOST), free)
            number.setTextSize(TypedValue.COMPLEX_UNIT_PX, (shape.height * 0.35f + 6f).coerceIn(76f, 130f) * g.dp)
            number.measure(free, free)
            for (b in listOf(lower, higher)) exactly(b, g.px(ROUND), g.px(ROUND))
            top = (g.px(shape.height * AT_DIAL - shape.above) - (label.measuredHeight + number.measuredHeight) / 2).coerceAtLeast(0)
            exactly(h, g.px(HANDLE), high - top)
            // The highest number's width, whatever it says now: the name keeps its size while it's dragged.
            val widest = number.paint.measureText(shown(set!!.slider.max)).roundToInt()
            middle = maxOf(label.measuredWidth, number.measuredWidth, widest)
        } else {
            val size = g.px((shape.height * 0.43f).coerceIn(80f, 190f))
            exactly(picture!!, size, size)
            top = g.px(shape.height * (if (shape.narrow) AT_NARROW else AT_ICON) - shape.above) - size / 2
            middle = size
        }
        artTop = top.coerceAtLeast(0)
        // The name keeps clear of what's over the lamp: above it, or beside it.
        fit(beside, 1, big)
        if (top < title.measuredHeight + g.px(6f)) fit(minOf(beside, (w - middle) / 2 - g.px(18f)), if (h != null) 1 else 2, big)
        setMeasuredDimension(w, high)
    }

    private var artTop = 0

    private fun exactly(v: View, w: Int, h: Int) = v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))

    /** The name as large as it goes in [w] px and [lines] lines, from [big] sp down, without breaking a word. */
    private fun fit(w: Int, lines: Int, big: Float) {
        val room = w.coerceAtLeast(g.px(60f))
        if (title.maxLines != lines) title.maxLines = lines
        val words = title.text.split(' ')
        var sp = big
        while (true) {
            if (title.textSize != TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)) {
                title.textSize = sp
                title.typeface = Inter.typeface(context, Inter.LIGHT, sp)
            }
            title.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            val whole = title.layout?.let { l -> l.lineCount <= lines && (0 until l.lineCount).none { l.getEllipsisCount(it) > 0 } } ?: true
            if (sp <= LEAST || whole && words.all { title.paint.measureText(it) <= room }) return
            sp -= 1f
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        fun put(v: View, x: Int, y: Int) = v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        val row = maxOf(corner.measuredHeight, title.lineHeight, g.px(if (shape.narrow) 34f else 40f))
        put(title, if (rtl) w - title.measuredWidth else 0, ((row - title.lineHeight) / 2).coerceAtLeast(0))
        put(corner, if (rtl) 0 else w - corner.measuredWidth, (row - corner.measuredHeight) / 2)
        picture?.let { put(it, (w - it.measuredWidth) / 2, artTop) }
        val h = handle ?: return
        put(h, (w - h.measuredWidth) / 2, artTop)
        put(label, (w - label.measuredWidth) / 2, artTop)
        put(number, (w - number.measuredWidth) / 2, artTop + label.measuredHeight)
        val y = artTop + label.measuredHeight + (number.measuredHeight - lower.measuredHeight) / 2
        val far = w / 2 - lower.measuredWidth / 2
        val off = if (shape.narrow) far else minOf(far, g.px(if (shape.height > 400f) 190f else 146f))
        put(lower, w / 2 - off - lower.measuredWidth / 2, y)
        put(higher, w / 2 + off - higher.measuredWidth / 2, y)
    }

    /**
     * What a finger holds over a lamp: dragged sideways it sets the number (up and down scrolls the page, which a number that moved
     * with it would be changed by). Keys and a screen reader set it as any [GlassSlider].
     */
    private class LampHandle(context: Context, min: Float, max: Float, step: Float) : GlassSlider(context, min, max, step) {
        private val dp = resources.displayMetrics.density
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * dp; color = Glass.TX }
        private var downX = 0f
        private var downY = 0f
        private var from = 0f

        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), MeasureSpec.getSize(h))

        override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
            super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
            invalidate()
        }

        /** Nothing to see but, with a keyboard or a remote, a ring. */
        override fun onDraw(c: Canvas) {
            if (isFocused && !isInTouchMode) c.drawRoundRect(dp, dp, width - dp, height - dp, 24 * dp, 24 * dp, ring)
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                // The page would scroll from the first few dp up or down, however far sideways the finger went: it waits while that's open.
                MotionEvent.ACTION_DOWN -> { take(e); downX = e.x; downY = e.y; parent?.requestDisallowInterceptTouchEvent(true) }
                // The first finger's, whichever others come and go: another one left alone moves nothing.
                MotionEvent.ACTION_MOVE -> held(e)?.let { x ->
                    val dx = abs(x - downX)
                    val dy = abs(e.y - downY)
                    if (!dragging) {
                        dragging = dx > slop && dx > dy
                        if (dragging) {
                            downX = x
                            from = value // as it's shown now: the room can have changed it since the finger came down
                        }
                        // Up or down: let go of before the page's own slop, so it scrolls as soon as it does from anywhere else.
                        parent?.requestDisallowInterceptTouchEvent(dragging || dx > dy || dy <= slop / 2)
                    }
                    if (dragging) moveTo(from + (x - downX) / (SIDEWAYS_DP * dp) * (max - min) / 100f)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> if (lifted(e) && dragging) { dragging = false; if (value != from) onSet?.invoke(value) }
                MotionEvent.ACTION_CANCEL -> if (dragging) { dragging = false; moveTo(from) }
            }
            return true
        }

        private fun moveTo(v: Float) {
            val old = value
            value = v
            if (value != old) onMove?.invoke(value)
        }
    }

    private companion object {
        /** What a tap on a button changes. */
        const val BY = 5f
        const val ROUND = 60f
        /** Where a finger can hold the light, and how far it goes sideways for a hundredth. */
        const val HANDLE = 200f
        const val SIDEWAYS_DP = 3f
        /** The middle of what's over the lamp, as a share of the page's height down to it. */
        const val AT_ICON = 0.42f
        const val AT_NARROW = 0.5f
        const val AT_DIAL = 0.43f
        /** An icon this large has a finer line. */
        const val STROKE = 0.9f
        const val OFF = 0.4f
        const val LEAST = 20f
    }
}
