/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.ui.ChoiceTile
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LineIcon
import dev.glassworks.ui.LitGlass
import dev.glassworks.ui.Motion
import dev.glassworks.ui.SetupLight

/** The letters and buttons of setup's screens (#1878). Main thread. */
internal class SetupPieces(val context: Context) {
    val g = Glass(context)
    val dp get() = g.dp
    fun px(v: Float) = g.px(v)

    fun heading() = g.text(HEADING, Glass.TX, 650).apply { letterSpacing = -0.028f; setLineSpacing(0f, 0.95f); evenLines() }
    fun body() = g.text(BODY, SOFT).apply { setLineSpacing(0f, 1.18f); evenLines() }

    /** Lines about as long as each other: no single word is left for the last one. */
    private fun TextView.evenLines() { breakStrategy = android.text.Layout.BREAK_STRATEGY_BALANCED }

    /** The step's one white button. */
    fun go() = SetupGo(context)

    /** A button that is only its words. */
    fun quiet() = g.plain("").apply {
        gravity = Gravity.CENTER_VERTICAL
        textSize = BODY
        setTextColor(SOFT)
        typeface = Inter.typeface(context, Inter.REGULAR, BODY)
        // 48 where the words are a little smaller ([StageShape.scale]).
        minHeight = px(52f)
        minWidth = px(52f)
        setPadding(0, px(12f), 0, px(12f))
    }

    companion object {
        /** In sp, for the panel on the wall. */
        const val HEADING = 32f
        const val BODY = 17f

        /** The words under a heading: soft, and still easy to read over the light. */
        val SOFT = 0xFFC4C5CF.toInt()
    }
}

/** A rose dot before the first word: something went wrong, and the words say what. It's not in the text, so nothing reads it out. */
internal class RoseDot(private val dp: Float, private val hangs: Boolean) : android.text.style.LeadingMarginSpan {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Glass.ROSE }
    override fun getLeadingMargin(first: Boolean) = if (first || hangs) (20 * dp).toInt() else 0
    override fun drawLeadingMargin(c: Canvas, p: Paint, x: Int, dir: Int, top: Int, baseline: Int, bottom: Int, text: CharSequence, start: Int, end: Int, first: Boolean, layout: android.text.Layout?) {
        if (first) c.drawCircle(x + dir * 5 * dp, baseline - p.textSize * .34f, 4 * dp, ink)
    }

    companion object {
        /** [text] with the dot before it. [hangs]: every line begins where the first does. */
        fun before(text: CharSequence, dp: Float, hangs: Boolean = false): CharSequence =
            android.text.SpannableString(text).apply { setSpan(RoseDot(dp, hangs), 0, length, android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE) }
    }
}

/**
 * The step's one white button. While it does what it was asked for it is a quiet one with a ring that turns ([waits]), in
 * the same place: its width, its color and its words change together, over a fifth of a second.
 */
internal class SetupGo(context: Context) : TextView(context) {
    private val dp = resources.displayMetrics.density
    private val white = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0xFFF4F6FA.toInt(), 0xFFE8EBF1.toInt())).apply { cornerRadius = 27 * dp }
    private val dim = GradientDrawable().apply { cornerRadius = 27 * dp; setColor(0x1CFFFFFF) }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * dp; strokeCap = Paint.Cap.ROUND }
    private var was: android.text.StaticLayout? = null
    private var wasWide = 0

    /** 0 white, 1 waiting. */
    private var part = 0f
    private var change: ValueAnimator? = null
    private val turn = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 800
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { invalidate() }
    }

    init {
        textSize = SetupPieces.BODY
        typeface = Inter.typeface(context, 600, SetupPieces.BODY)
        letterSpacing = -0.01f
        includeFontPadding = false
        gravity = Gravity.CENTER
        minHeight = (54 * dp).toInt()
        minWidth = (96 * dp).toInt()
        isClickable = true
        isFocusable = true
        pad()
    }

    private fun pad() = (30 * dp).toInt().let { p -> setPadding(p + if (waits) (31 * dp).toInt() else 0, (14 * dp).toInt(), p, (14 * dp).toInt()) }

    /** It was tapped and is at it: no tap counts meanwhile. Set it together with the words. */
    var waits = false
        private set

    fun says(text: CharSequence, waits: Boolean) {
        if (this.text.toString() == text.toString() && this.waits == waits) return
        val changes = waits != this.waits
        if (changes && width > 0) {
            // A copy: the view goes on using its own layout for the new words.
            was = android.text.StaticLayout.Builder.obtain(this.text, 0, this.text.length, android.text.TextPaint(paint), (width - compoundPaddingLeft - compoundPaddingRight).coerceAtLeast(1))
                .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
            wasWide = width
        }
        this.waits = waits
        if (changes) pad()
        this.text = text
        if (changes) turnTo(waits)
    }

    private fun turnTo(yes: Boolean) {
        change?.cancel()
        val to = if (yes) 1f else 0f
        if (!isShown || !awake || width == 0 || !Motion.animatorsOn(context)) { part = to; was = null; follow(); invalidate(); return }
        change = ValueAnimator.ofFloat(part, to).apply {
            duration = CHANGE_MS
            interpolator = LinearInterpolator()
            addUpdateListener { part = it.animatedValue as Float; invalidate() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { if (change === animation) { change = null; part = to; was = null; invalidate() } }
            })
            start()
        }
        follow()
    }

    /** The panel's screen is on: off, nothing turns. */
    var awake = true
        set(v) { if (field != v) { field = v; if (!v) change?.end(); follow() } }

    /** Whether its ring turns now (tests). */
    val turning: Boolean get() = turn.isStarted

    private fun follow() { if (waits && awake && isShown && windowShows && isAttachedToWindow && Motion.animatorsOn(context)) { if (!turn.isStarted) turn.start() } else turn.cancel() }

    override fun onDetachedFromWindow() { turn.cancel(); change?.cancel(); super.onDetachedFromWindow() }
    // Not onVisibilityAggregated: Android 6 never calls that.
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); if (isAttachedToWindow) post { follow() } }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); windowShows = visibility == VISIBLE; if (isAttachedToWindow) post { follow() } }
    private var windowShows = true

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) { super.onInitializeAccessibilityNodeInfo(info); info.className = "android.widget.Button" }

    override fun onDraw(c: Canvas) {
        val moves = change != null
        // How far it's on from what it was to what it is, whichever way it goes.
        val k = if (!moves) 1f else if (waits) part else 1 - part
        val wide = if (moves) StagePaint.mix(wasWide.toFloat(), width.toFloat(), StagePaint.smooth(k)).toInt() else width
        // Its step needs something first: quiet too, and nothing turns.
        val off = !isEnabled && !waits && !moves
        for ((d, a) in listOf(white to if (off) 0f else 1 - part, dim to if (off) 1f else part)) if (a > 0f) { d.alpha = (a * 255 + .5f).toInt(); d.setBounds(0, 0, wide, height); d.draw(c) }
        was?.takeIf { moves }?.let { old ->
            old.paint.color = SetupLight.fade(if (waits) INK else Glass.TX, 1 - StagePaint.smooth(k / .6f))
            c.save(); c.translate((wide - old.width) / 2f, (height - old.height) / 2f); old.draw(c); c.restore()
        }
        val a = if (moves) StagePaint.smooth((k - .4f) / .6f) else 1f
        setInk(if (off) OFF_INK else SetupLight.fade(if (waits) Glass.TX else INK, a))
        c.save()
        c.translate((wide - width) / 2f, 0f)
        super.onDraw(c)
        if (waits) spin(c, a)
        c.restore()
    }

    private fun setInk(color: Int) { if (currentTextColor != color) { quiet = true; setTextColor(color); quiet = false } }

    /** [setTextColor] asks for another frame, which this one is. */
    private var quiet = false
    override fun invalidate() { if (!quiet) super.invalidate() }

    private fun spin(c: Canvas, a: Float) {
        val r = 8.5f * dp
        val x = compoundPaddingLeft + (width - compoundPaddingLeft - compoundPaddingRight - (layout?.let { l -> (0 until l.lineCount).maxOfOrNull { l.getLineWidth(it) } } ?: 0f)) / 2f - 21 * dp
        val y = height / 2f
        ring.color = SetupLight.fade(Color.WHITE, .2f * a)
        c.drawCircle(x, y, r, ring)
        ring.color = SetupLight.fade(Color.WHITE, a)
        c.drawArc(x - r, y - r, x + r, y + r, -90f + 360f * turn.animatedFraction, 90f, false, ring)
    }

    companion object {
        const val CHANGE_MS = 200L
        private const val INK = 0xFF0D0F15.toInt()
        private val OFF_INK = 0xFFA9ABB6.toInt()
    }
}

/** A ring that turns while something is on its way; done, a green dot. It holds still when [still] or with animations off. */
internal class SetupSpinner(context: Context) : View(context) {
    private val dp = resources.displayMetrics.density
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f * dp; strokeCap = Paint.Cap.ROUND }
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val turn = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 800
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener { invalidate() }
    }

    var done = false
        set(v) { if (field != v) { field = v; follow(); invalidate() } }

    /** The dashboard loads behind: a slow panel's few cores are for that. */
    var still = false
        set(v) { if (field != v) { field = v; follow() } }

    /** The panel's screen is on. */
    var awake = true
        set(v) { if (field != v) { field = v; follow() } }

    /** Whether it turns now (tests). */
    val looping: Boolean get() = turn.isStarted

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun follow() {
        if (!done && !still && awake && isShown && windowShows && isAttachedToWindow && Motion.animatorsOn(context)) { if (!turn.isStarted) turn.start() } else turn.cancel()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); follow() }
    override fun onDetachedFromWindow() { turn.cancel(); super.onDetachedFromWindow() }
    // Not onVisibilityAggregated: Android 6 never calls that.
    override fun onVisibilityChanged(changedView: View, visibility: Int) { super.onVisibilityChanged(changedView, visibility); if (isAttachedToWindow) post { follow() } }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); windowShows = visibility == VISIBLE; if (isAttachedToWindow) post { follow() } }
    private var windowShows = true

    override fun onDraw(c: Canvas) {
        val r = minOf(width, height) / 2f
        val x = width / 2f
        val y = height / 2f
        if (done) {
            dot.color = SetupLight.fade(Glass.GREEN, 0.18f)
            c.drawCircle(x, y, r, dot)
            dot.color = Glass.GREEN
            c.drawCircle(x, y, r * 0.55f, dot)
            return
        }
        ring.color = 0x30FFFFFF
        c.drawCircle(x, y, r - ring.strokeWidth, ring)
        ring.color = Color.WHITE
        val i = ring.strokeWidth
        c.drawArc(x - r + i, y - r + i, x + r - i, y + r - i, -90f + 360f * turn.animatedFraction, 90f, false, ring)
    }
}

/** A list on glass, a line between its rows: networks, homes, or dashboards (#1878). */
internal class SetupList(context: Context) : LinearLayout(context) {
    private val pieces = SetupPieces(context)
    private val glass = LitGlass(pieces.dp, 20f, LitGlass.Look.LIST)

    init {
        orientation = VERTICAL
        background = glass
        showDividers = SHOW_DIVIDER_MIDDLE
        // From where the names begin.
        dividerDrawable = InsetDrawable(GradientDrawable().apply { setColor(0x12FFFFFF); setSize(1, pieces.px(1f).coerceAtLeast(1)) }, pieces.px(53f), 0, 0, 0)
    }

    fun relight() = glass.relight()

    override fun onAttachedToWindow() { super.onAttachedToWindow(); relight() }

    /** One row: [icon], [name] and a [line] under it, a [word] or a sign at its end. [tap] null: nothing to press. */
    data class Row(
        val icon: LineIcon,
        val name: String,
        val line: String? = null,
        val word: String? = null,
        val tone: Int? = null,
        val busy: Boolean = false,
        /** A sign at its end, and what TalkBack says for it. */
        val sign: LineIcon? = null,
        val signSays: String? = null,
        /** Not there yet: a bar this wide, in dp, where its name will be. */
        val bar: Float? = null,
        /** One of several: whether it's this one, with a check at its end. */
        val picked: Boolean? = null,
        val tap: (() -> Unit)? = null,
    )

    /** The rows' views, kept while their number stays: a redraw every couple of seconds keeps the focus on its row. */
    fun rows(rows: List<Row>) {
        while (childCount > rows.size) removeViewAt(childCount - 1)
        while (childCount < rows.size) addView(RowView(context), LayoutParams(-1, -2))
        rows.forEachIndexed { i, r -> (getChildAt(i) as RowView).bind(r) }
    }

    private inner class RowView(context: Context) : LinearLayout(context) {
        private val image = ImageView(context)
        private val name = pieces.g.text(SetupPieces.BODY, Glass.TX, Inter.MEDIUM)
        private val line = pieces.g.text(14f, LINE).apply { setLineSpacing(0f, 1.1f) }
        private val word = pieces.g.text(14f, Glass.TX, 600)
        private val dot = SetupSpinner(context)
        private val tone = View(context)
        private val sign = ImageView(context)
        private val bar = View(context).apply { background = GradientDrawable().apply { cornerRadius = pieces.px(5f).toFloat(); setColor(0x14FFFFFF) } }
        private var shownSign: LineIcon? = null
        private val check = ImageView(context).apply { setImageDrawable(LineIcon.CHECK.drawable(Glass.GREEN)); importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
        private var clickable = false
        private var picked: Boolean? = null
        private var shownIcon: LineIcon? = null

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = pieces.px(52f)
            setPadding(pieces.px(18f), pieces.px(6f), pieces.px(18f), pieces.px(6f))
            addView(image, LayoutParams(pieces.px(22f), pieces.px(22f)).apply { marginEnd = pieces.px(13f) })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(bar, LayoutParams(0, pieces.px(10f)))
                addView(name)
                addView(line, LayoutParams(-1, -2).apply { topMargin = pieces.px(2f) })
            }, LayoutParams(0, -2, 1f))
            addView(word, LayoutParams(-2, -2).apply { marginStart = pieces.px(12f) })
            addView(tone, LayoutParams(pieces.px(10f), pieces.px(10f)).apply { marginStart = pieces.px(12f) })
            addView(dot, LayoutParams(pieces.px(18f), pieces.px(18f)).apply { marginStart = pieces.px(12f) })
            addView(sign, LayoutParams(pieces.px(16f), pieces.px(16f)).apply { marginStart = pieces.px(12f) })
            addView(check, LayoutParams(pieces.px(22f), pieces.px(22f)).apply { marginStart = pieces.px(12f) })
        }

        private fun TextView.say(s: String?) {
            if (text.toString() != s.orEmpty()) text = s.orEmpty()
            visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
        }

        fun bind(r: Row) {
            if (shownIcon != r.icon) { shownIcon = r.icon; image.setImageDrawable(r.icon.drawable(Glass.MU)) }
            name.say(r.name); line.say(r.line); word.say(r.word)
            dot.visibility = if (r.busy) VISIBLE else GONE
            tone.visibility = if (r.tone == null || r.busy) GONE else VISIBLE
            r.tone?.let { tone.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(it) } }
            if (shownSign != r.sign) { shownSign = r.sign; sign.setImageDrawable(r.sign?.drawable(Glass.FA)) }
            sign.visibility = if (r.sign == null) GONE else VISIBLE
            if (sign.contentDescription?.toString() != r.signSays) sign.contentDescription = r.signSays
            bar.visibility = if (r.bar == null) GONE else VISIBLE
            r.bar?.let { w -> if (bar.layoutParams.width != pieces.px(w)) { bar.layoutParams.width = pieces.px(w); bar.requestLayout() } }
            check.visibility = if (r.picked == null) GONE else VISIBLE
            if (picked != r.picked) {
                val first = picked == null
                picked = r.picked
                val to = if (r.picked == true) 1f else 0f
                check.animate().cancel()
                if (first || !isShown || !Motion.animatorsOn(context)) check.alpha = to else check.animate().alpha(to).setDuration(180).start()
                isSelected = r.picked == true
            }
            // Only what's different: Android lays out and tells a screen reader also when it's the same again.
            pieces.px(if (r.picked != null) 60f else if (r.line != null) 62f else 52f).let { if (minimumHeight != it) minimumHeight = it }
            clickable = r.tap != null
            val tap = r.tap
            if (tap != null) setOnClickListener { tap() } else if (hasOnClickListeners()) setOnClickListener(null)
            if (isClickable != clickable) isClickable = clickable
            if (isFocusable != clickable) isFocusable = clickable
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (picked != null) {
                info.className = "android.widget.RadioButton"
                info.isCheckable = true
                @Suppress("DEPRECATION") // its replacement is Android 16's
                info.isChecked = picked == true
            } else if (clickable) info.className = "android.widget.Button"
        }
    }

    private companion object { val LINE = 0xFFC6C7D0.toInt() }
}

/** Tiles one under the other or two to a row, each row as tall as its tallest: setup's panes. More than eight are closer together. */
internal class SetupGrid(context: Context) : ViewGroup(context) {
    private val tight get() = childCount > ROOMY
    private val gap get() = ((if (tight) 7 else 9) * resources.displayMetrics.density).toInt()
    private val least = (164 * resources.displayMetrics.density).toInt()
    private var columns = 2
    private val heights = ArrayList<Int>()
    private fun exactly(v: Int) = MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val tiles = (0 until childCount).mapNotNull { getChildAt(it) as? ChoiceTile }
        tiles.forEach { it.room(tight) }
        val half = (w - gap) / 2
        columns = if (half >= (least * resources.configuration.fontScale.coerceAtLeast(1f)).toInt() && tiles.all { it.wordsFit(half) }) 2 else 1
        val own = (w - gap * (columns - 1)) / columns
        // A touch smaller, all of them, where that keeps every line in one.
        SMALLER.firstOrNull { sp -> tiles.all { it.oneLine(own, sp) } }.let { sp -> tiles.forEach { it.lineSize(sp ?: SMALLER[0]) } }
        heights.clear()
        for (row in (0 until childCount).chunked(columns)) {
            val tall = row.maxOf { getChildAt(it).run { measure(exactly(own), free); measuredHeight } }
            row.forEach { getChildAt(it).measure(exactly(own), exactly(tall)) }
            heights += tall
        }
        setMeasuredDimension(w, heights.sum() + gap * (heights.size - 1).coerceAtLeast(0))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        var y = 0
        for ((n, row) in (0 until childCount).chunked(columns).withIndex()) {
            row.forEachIndexed { c, i -> getChildAt(i).run { val x = c * (measuredWidth + gap); layout(x, y, x + measuredWidth, y + measuredHeight) } }
            y += heights[n] + gap
        }
    }

    private companion object {
        const val ROOMY = 8
        val SMALLER = floatArrayOf(13.5f, 13.25f, 13f, 12.75f, 12.5f)
    }
}
