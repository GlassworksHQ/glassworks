/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.core.R
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.SetupLight

/** The letters and buttons of setup's screens (#1878). Main thread. */
internal class SetupPieces(val context: Context) {
    val g = Glass(context)
    val dp get() = g.dp
    fun px(v: Float) = g.px(v)

    fun heading() = g.text(30f, Glass.TX, 650).apply { letterSpacing = -0.028f; setLineSpacing(0f, 1.04f) }
    fun body() = g.text(16f, Glass.MU).apply { setLineSpacing(0f, 1.18f) }

    /** The step's one white button. */
    fun go() = g.primary("").apply {
        typeface = Inter.typeface(context, 600, 16f)
        minHeight = px(54f)
        minWidth = px(96f)
        setPadding(px(28f), px(14f), px(28f), px(14f))
    }

    /** A button that is only its words. */
    fun quiet() = g.plain("").apply {
        gravity = Gravity.CENTER_VERTICAL
        typeface = Inter.typeface(context, Inter.REGULAR, 16f)
        minHeight = px(48f)
        setPadding(0, px(12f), 0, px(12f))
    }

    companion object {
        /** A pane's icon, from the one its Home Assistant switch has. */
        fun icon(mdi: String): Int = when (mdi.removePrefix("mdi:")) {
            "microphone-message", "microphone" -> R.drawable.setup_mic
            "music", "speaker" -> R.drawable.setup_play
            "bluetooth" -> R.drawable.setup_bluetooth
            "cctv", "camera" -> R.drawable.setup_camera
            "bell-outline" -> R.drawable.setup_bell
            "light-switch", "electric-switch" -> R.drawable.setup_switch
            "play-box-outline" -> R.drawable.setup_video
            "zigbee", "radio-tower" -> R.drawable.setup_thread
            else -> R.drawable.setup_plates
        }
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

    /** Whether it turns now (tests). */
    val looping: Boolean get() = turn.isStarted

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    private fun follow() {
        if (!done && !still && isShown && isAttachedToWindow && Motion.animatorsOn(context)) { if (!turn.isStarted) turn.start() } else turn.cancel()
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); follow() }
    override fun onDetachedFromWindow() { turn.cancel(); super.onDetachedFromWindow() }
    override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); post { follow() } }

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

/** A white code on the light there is, square, as large as there's room for up to [LARGEST]. */
internal class SetupCode(context: Context) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { isDither = true }
    private val tile = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    val image = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }

    /** How large it is asked to be, in dp: smaller on a small screen. */
    var side = LARGEST
        set(v) { if (field != v) { field = v; requestLayout() } }

    init {
        setWillNotDraw(false)
        val p = (13 * dp).toInt()
        setPadding(p, p, p, p)
        addView(image, LayoutParams(-1, -1))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        fun room(spec: Int) = if (MeasureSpec.getMode(spec) == MeasureSpec.UNSPECIFIED) Int.MAX_VALUE else MeasureSpec.getSize(spec)
        val s = MeasureSpec.makeMeasureSpec(minOf((side * dp).toInt(), room(widthMeasureSpec), room(heightMeasureSpec)), MeasureSpec.EXACTLY)
        super.onMeasure(s, s)
    }

    fun relight() = shade(width, height).also { invalidate() }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = shade(w, h)

    private fun shade(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val c = SetupLight.now.middle
        glow.shader = RadialGradient(w / 2f, h / 2f, w * REACH, intArrayOf(SetupLight.fade(c, 0.5f), SetupLight.fade(c, 0.42f), SetupLight.fade(c, 0f)), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        // The glow goes past its edges: the column doesn't cut it.
        canvas.drawCircle(width / 2f, height / 2f, width * REACH, glow)
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 18 * dp, 18 * dp, tile)
    }

    companion object {
        const val LARGEST = 190f
        const val SMALLEST = 150f
        private const val REACH = 0.86f
    }
}

/** A list on glass, a line between its rows: the ways to a network, or the one the panel joins (#1878). */
internal class SetupList(context: Context) : LinearLayout(context) {
    private val pieces = SetupPieces(context)

    init {
        orientation = VERTICAL
        background = pieces.g.surface(20f, 0x0EFFFFFF, 0x17FFFFFF)
        showDividers = SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setColor(0x12FFFFFF); setSize(1, pieces.px(1f).coerceAtLeast(1)) }
    }

    /** One row: [icon], [name] and a [line] under it, a [word] or a sign at its end. [tap] null: nothing to press. */
    data class Row(
        val icon: Int,
        val name: String,
        val line: String? = null,
        val word: String? = null,
        val tone: Int? = null,
        val busy: Boolean = false,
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
        private val name = pieces.g.text(16f, Glass.TX)
        private val line = pieces.g.text(13.5f, Glass.MU).apply { setLineSpacing(0f, 1.12f) }
        private val word = pieces.g.text(14f, Glass.TX, 600)
        private val dot = SetupSpinner(context)
        private val tone = View(context)
        private var clickable = false

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = pieces.px(56f)
            setPadding(pieces.px(18f), pieces.px(10f), pieces.px(18f), pieces.px(10f))
            addView(image, LayoutParams(pieces.px(22f), pieces.px(22f)).apply { marginEnd = pieces.px(12f) })
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(name)
                addView(line, LayoutParams(-1, -2).apply { topMargin = pieces.px(2f) })
            }, LayoutParams(0, -2, 1f))
            addView(word, LayoutParams(-2, -2).apply { marginStart = pieces.px(12f) })
            addView(tone, LayoutParams(pieces.px(10f), pieces.px(10f)).apply { marginStart = pieces.px(12f) })
            addView(dot, LayoutParams(pieces.px(18f), pieces.px(18f)).apply { marginStart = pieces.px(12f) })
        }

        private fun TextView.say(s: String?) {
            if (text.toString() != s.orEmpty()) text = s.orEmpty()
            visibility = if (s.isNullOrEmpty()) GONE else VISIBLE
        }

        fun bind(r: Row) {
            image.setImageResource(r.icon)
            image.setColorFilter(Glass.MU)
            name.say(r.name); line.say(r.line); word.say(r.word)
            dot.visibility = if (r.busy) VISIBLE else GONE
            tone.visibility = if (r.tone == null || r.busy) GONE else VISIBLE
            r.tone?.let { tone.background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(it) } }
            clickable = r.tap != null
            setOnClickListener(r.tap?.let { t -> View.OnClickListener { t() } })
            isClickable = clickable
            isFocusable = clickable
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            if (clickable) info.className = "android.widget.Button"
        }
    }
}

/** Views one under the other or two to a row, each row as tall as its tallest: setup's panes. */
internal class SetupGrid(context: Context) : ViewGroup(context) {
    private val gap = (10 * resources.displayMetrics.density).toInt()
    private val least = (150 * resources.displayMetrics.density).toInt()
    private var columns = 2
    private val heights = ArrayList<Int>()
    private fun exactly(v: Int) = MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        columns = if ((w - gap) / 2 >= (least * resources.configuration.fontScale.coerceAtLeast(1f)).toInt()) 2 else 1
        val own = (w - gap * (columns - 1)) / columns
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
}
