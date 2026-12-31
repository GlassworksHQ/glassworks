/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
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
 * the lamp what the page is about: a pane's icon ([icon]), a number to set ([dial]), a word ([say]), or the themes with a lamp each
 * ([themes]). With none of them it's only as high as the name. The lamp itself is [LitPage]'s, at this view's foot or, with the
 * themes' names under it, a little above ([below]). Main thread.
 */
internal class PageStage(context: Context, private val g: Glass, private val title: TextView, private val corner: View) : ViewGroup(context), LitPage.Stand {
    /** How high the page is down to the lamp, from the screen's top or the bar's, and how much of that is [above] this view, in dp. */
    data class Shape(val height: Float, val above: Float, val narrow: Boolean) {
        companion object {
            fun of(screen: Float, above: Float, narrow: Boolean) =
                Shape(if (narrow) (screen * 0.45f).coerceIn(200f, 300f) else (246f + (screen - 480f) * 0.2425f).coerceIn(210f, 440f), above, narrow)
        }
    }

    var shape = Shape.of(480f, 20f, narrow = false)
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** From this view's sides to the page's, in dp: the light of a lamp near one has that room too. */
    var side = 0f
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** A new number from the finger, now and when it lets go or a button sets it. */
    var onMove: ((Float) -> Unit)? = null
    var onSet: ((Float) -> Unit)? = null

    /** Another theme's lamp was tapped: the option to pick. */
    var onTheme: ((String) -> Unit)? = null

    private val label = g.text(15f, Glass.TX).apply { gravity = Gravity.CENTER; setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    private val number = g.heading(90f).apply { gravity = Gravity.CENTER; setSingleLine(); letterSpacing = NUMBER_SPACING }
    private val lower = round("−", settingsText("settings.stage.lower")) { handle?.nudge(-BY) }
    private val higher = round("+", settingsText("settings.stage.higher")) { handle?.nudge(BY) }
    private var handle: LampHandle? = null
    private var picture: PaneIcon.IconView? = null
    private var pictured: PaneIcon? = null
    private var set: LampDial? = null
    private var said: LampSays.Said? = null
    private var lamps: ThemeLamps? = null
    private var choices: LampThemes.Shown? = null

    /** The page has a lamp. */
    val lit: Boolean get() = set != null || picture != null || said != null || lamps != null

    override var below = 0
        private set
    override var centre = 0.5f
        private set
    override var light: LitPage.Light? = null
        private set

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
        listOfNotNull(handle, picture, label, number, lower, higher, lamps).forEach { if (it.parent === this) removeView(it) }
        handle = null; picture = null; pictured = null; set = null; said = null; lamps = null; choices = null
        number.visibility = VISIBLE
        number.letterSpacing = NUMBER_SPACING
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

    /** How things stand, in a word. */
    fun say(s: LampSays.Said) {
        if (said == s) return
        if (said == null) {
            clear()
            for (v in listOf(label, number)) { v.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_AUTO; addView(v) }
            number.letterSpacing = WORD_SPACING
        }
        said = s
        label.text = s.label
        number.text = s.word
        number.setTextColor(if (s.lit) Glass.TX else Glass.MU)
        requestLayout()
    }

    /** A lamp for each theme. On a narrow page they stand under the page's own, which has the picked one's name over it. */
    fun themes(s: LampThemes.Shown) {
        if (choices == s) return
        val row = lamps ?: ThemeLamps(context, g) { t -> choices?.let { onTheme?.invoke(it.id(t)) } }.also {
            clear()
            lamps = it
            // Heard once: the picked lamp says its name.
            number.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            number.setTextColor(Glass.TX)
            number.letterSpacing = WORD_SPACING
            addView(number)
            addView(it)
        }
        choices = s
        number.text = s.picked?.name.orEmpty()
        row.show(s)
        requestLayout()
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

    // The corner aligns with the first line, even when the name wraps below it.
    private inline fun titleRow(place: (height: Int, titleTop: Int) -> Unit) {
        val row = maxOf(corner.measuredHeight, title.lineHeight, g.px(if (shape.narrow) 34f else 40f))
        place(row, (row - title.lineHeight) / 2)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        corner.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), free)
        val beside = w - corner.measuredWidth - if (corner.measuredWidth > 0) g.px(16f) else 0
        val high = g.px(shape.height - shape.above)
        val big = if (shape.narrow) 30f else 35f
        below = 0
        centre = 0.5f
        light = null
        if (!lit) {
            fit(beside, 2, big)
            titleRow { _, top ->
                val bottom = title.measuredHeight + if (title.lineCount > 1) top else 0
                setMeasuredDimension(w, maxOf(bottom, corner.measuredHeight, g.px(48f)))
            }
            return
        }
        lamps?.let { return measureThemes(it, w, beside, high, big) }
        // The title must stay still as the dial moves or a network reading changes.
        val room: Int
        val artHeight: Int
        val top: Int
        val h = handle
        if (h != null) {
            label.measure(MeasureSpec.makeMeasureSpec(w / 2, MeasureSpec.AT_MOST), free)
            number.setTextSize(TypedValue.COMPLEX_UNIT_PX, (shape.height * 0.35f + 6f).coerceIn(76f, 130f) * g.dp)
            number.measure(free, free)
            for (b in listOf(lower, higher)) exactly(b, g.px(ROUND), g.px(ROUND))
            artHeight = label.measuredHeight + number.measuredHeight
            top = g.px(shape.height * AT_DIAL - shape.above) - artHeight / 2
            // Leave room for both captions and the maximum, even while showing a single digit.
            val dial = set!!
            val caption = maxOf(label.paint.measureText(dial.slider.title), label.paint.measureText(dial.alternate))
            val widest = maxOf(number.paint.measureText(shown(dial.slider.max)).roundToInt(),
                kotlin.math.ceil(caption).toInt().coerceAtMost(w / 2))
            room = (w - widest) / 2 - g.px(18f)
        } else if (said != null) {
            label.measure(MeasureSpec.makeMeasureSpec(w * 3 / 5, MeasureSpec.AT_MOST), free)
            // Use the unscaled word's height and the label's width limit even for a short reading.
            artHeight = label.measuredHeight + word(if (shape.narrow) 64f else (shape.height * 0.3f).coerceIn(60f, 100f), w)
            top = g.px(shape.height * AT_DIAL - shape.above) - artHeight / 2
            room = w / 5 - g.px(6f)
        } else {
            artHeight = g.px((shape.height * 0.43f).coerceIn(80f, 190f))
            exactly(picture!!, artHeight, artHeight)
            top = g.px(shape.height * (if (shape.narrow) AT_NARROW else AT_ICON) - shape.above) - artHeight / 2
            room = (w - artHeight) / 2 - g.px(18f)
        }
        artTop = top.coerceAtLeast(0)
        val gap = g.px(6f)
        fit(beside, 1, big)
        // A centered caption narrower than its limit can pass just below the name.
        val above = title.measuredHeight + if (said != null) 0 else gap
        if (top < above && !fit(minOf(beside, room), if (picture == null) 1 else 2, big)) {
            fit(beside, 1, big)
            titleRow { _, y -> artTop = y + title.measuredHeight + gap }
            if (picture == null) label.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), free)
        }
        // Use the air above the slit first. Only the missing space moves the lamp and the rows below.
        val height = maxOf(high, artTop + artHeight + gap + g.px(LitPage.FOOT_DP))
        // With no caption (offline), keep the lone word centered at its usual height.
        if (said != null && label.text.isEmpty()) {
            val centred = g.px(shape.height * AT_DIAL - shape.above) - (label.measuredHeight + number.measuredHeight) / 2
            artTop = maxOf(centred, title.measuredHeight + gap - label.measuredHeight)
        }
        if (h != null) exactly(h, g.px(HANDLE), height - artTop)
        setMeasuredDimension(w, height)
    }

    private var artTop = 0

    /** The word over the lamp, [size] dp large or as large as [room] px allows. */
    private fun word(size: Float, room: Int): Int {
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        number.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * g.dp)
        number.measure(free, free)
        val full = number.measuredHeight
        if (number.measuredWidth <= room) return full
        number.setTextSize(TypedValue.COMPLEX_UNIT_PX, size * g.dp * room / number.measuredWidth * 0.98f)
        number.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), free)
        return full
    }

    private fun measureThemes(row: ThemeLamps, w: Int, beside: Int, high: Int, big: Float) {
        row.grid = shape.narrow || !row.fitsRow(w)
        row.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        number.visibility = if (row.grid) VISIBLE else GONE
        var foot = high
        fit(beside, 1, big)
        if (row.grid) {
            word(THEME, w)
            artTop = (g.px(shape.height * AT_NARROW - shape.above) - number.measuredHeight / 2).coerceAtLeast(title.measuredHeight)
            lampsTop = high
        } else {
            // As wide as the first and the last one's light can be without reaching the page's edge, and the same for all of
            // them: picking another moves it and changes nothing about it. As high as it's wide, it would be a flame.
            val wide = 2 * (side + w / g.dp / row.count.coerceAtLeast(1) / 2)
            light = LitPage.Light(row.slit, wide, wide * DOME, 20f)
            // The lamps come up under the name, as far as their light needs.
            foot = minOf(high, title.measuredHeight + g.px(OVER_LIGHT + wide * DOME + LitPage.FOOT_DP))
            // Its slits stand on the page's hairline.
            lampsTop = foot - g.px(LitPage.FOOT_DP) - row.slitY
            centre = row.centre
        }
        below = lampsTop + row.measuredHeight - foot
        setMeasuredDimension(w, lampsTop + row.measuredHeight)
    }

    private var lampsTop = 0

    private fun exactly(v: View, w: Int, h: Int) = v.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))

    private var fitText: String? = null
    private var fitW = -1
    private var fitLines = -1
    private var fitBig = Float.NaN
    private var fitSp = Float.NaN
    private var fitPx = Float.NaN
    private var fitTypeface: Typeface? = null
    private var fitResult = false

    /** The name as large as it goes in [w] px and [lines] lines, from [big] sp down, without breaking a word. */
    private fun fit(w: Int, lines: Int, big: Float): Boolean {
        val room = w.coerceAtLeast(g.px(60f))
        if (title.maxLines != lines) title.maxLines = lines
        val textStr = title.text.toString()
        if (textStr == fitText && w == fitW && lines == fitLines && big == fitBig && !fitSp.isNaN() &&
            TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, fitSp, resources.displayMetrics) == fitPx &&
            Inter.typeface(context, Inter.LIGHT, fitSp) === fitTypeface
        ) {
            applyTitleSize(fitSp)
            title.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            return fitResult
        }
        val words = textStr.split(' ')
        var sp = big
        while (true) {
            applyTitleSize(sp)
            if (words.all { title.paint.measureText(it) <= w }) {
                title.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                val whole = title.layout?.let { l -> l.lineCount <= lines && (0 until l.lineCount).none { l.getEllipsisCount(it) > 0 } } ?: true
                if (whole && title.measuredWidth <= w) {
                    return rememberFit(textStr, w, lines, big, sp, true)
                }
            }
            if (sp <= LEAST) {
                title.measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                return rememberFit(textStr, w, lines, big, sp, false)
            }
            sp -= 1f
        }
    }

    private fun rememberFit(text: String, w: Int, lines: Int, big: Float, sp: Float, ok: Boolean): Boolean {
        fitText = text
        fitW = w
        fitLines = lines
        fitBig = big
        fitSp = sp
        fitPx = title.textSize
        fitTypeface = title.typeface
        fitResult = ok
        return ok
    }

    private fun applyTitleSize(sp: Float) {
        val wantPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
        val wantTypeface = Inter.typeface(context, Inter.LIGHT, sp)
        if (title.textSize != wantPx) title.textSize = sp
        if (title.typeface !== wantTypeface) title.typeface = wantTypeface
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        fun put(v: View, x: Int, y: Int) = v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        titleRow { row, top ->
            put(title, if (rtl) w - title.measuredWidth else 0, top)
            put(corner, if (rtl) 0 else w - corner.measuredWidth, (row - corner.measuredHeight) / 2)
        }
        picture?.let { put(it, (w - it.measuredWidth) / 2, artTop) }
        lamps?.let { put(it, 0, lampsTop); if (it.grid) put(number, (w - number.measuredWidth) / 2, artTop) }
        if (said != null) {
            put(label, (w - label.measuredWidth) / 2, artTop)
            put(number, (w - number.measuredWidth) / 2, artTop + label.measuredHeight)
        }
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
        /** Digits this large stand closer than a word's letters. */
        const val NUMBER_SPACING = -0.05f
        const val WORD_SPACING = -0.03f
        /** Between the page's name and the light of the themes in a row, at most. */
        const val OVER_LIGHT = 30f
        /** That light's height, as a share of its width. */
        const val DOME = 0.6f
        /** The picked theme's name over a narrow page's lamp. */
        const val THEME = 38f
        /** An icon this large has a finer line. */
        const val STROKE = 0.9f
        const val OFF = 0.4f
        const val LEAST = 20f
    }
}
