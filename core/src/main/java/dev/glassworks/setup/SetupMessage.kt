/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.setup

import android.content.Context
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.platform.PaneTitle
import dev.glassworks.settings.LitPage
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Glass
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.Motion
import dev.glassworks.ui.OverlayLook
import dev.glassworks.ui.PlateStack
import dev.glassworks.ui.QuietMotion
import dev.glassworks.ui.Uplight

/** The two full-screen setup prompts. On a narrow screen the QR takes the stack's place. */
internal class SetupMessage(context: Context, private val qr: View? = null, mark: View? = null) : FrameLayout(context) {
    private val g = Glass(context)
    private val dp = g.dp
    private fun px(d: Int) = (d * dp).toInt()
    private fun row(top: Int = 0) = LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(top) }
    private val lamp = Uplight(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val stack = PlateStack(context, 60f, 60f, 9f).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        plates.forEachIndexed { i, plate ->
            plate.look.line = 0f
            plate.look.glassAt(1f - .24f * i)
        }
    }
    private val art = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        if (qr != null) addView(qr, row())
        addView(stack, row())
    }
    val label = g.text(14f, SOFT, 550).apply {
        isAllCaps = true
        letterSpacing = .1f
    }
    val title = g.text(28f, Glass.TX, 580).apply {
        letterSpacing = -.028f
        breakStrategy = Layout.BREAK_STRATEGY_BALANCED
        PaneTitle.heading(this)
    }
    val body = g.text(17f, SOFT).apply {
        setLineSpacing(0f, 1.16f)
        breakStrategy = Layout.BREAK_STRATEGY_BALANCED
    }
    private val dot = g.dot(Glass.AMBER).apply {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        visibility = GONE
    }
    private val status = g.text(16f).apply {
        setLineSpacing(0f, 1.16f)
        breakStrategy = Layout.BREAK_STRATEGY_BALANCED
    }
    private val state = object : LinearLayout(context) {
        override fun onMeasure(w: Int, h: Int) {
            super.onMeasure(w, h)
            // Balanced text can reserve the whole row. Center the dot and the actual lines together.
            val lines = status.layout ?: return
            if (lines.lineCount < 2 || title.gravity and Gravity.HORIZONTAL_GRAVITY_MASK != Gravity.CENTER_HORIZONTAL) return
            val widest = (0 until lines.lineCount).maxOf { lines.getLineMax(it) }
            val spare = status.measuredWidth - kotlin.math.ceil(widest).toInt()
            if (spare > 0) super.onMeasure(MeasureSpec.makeMeasureSpec(measuredWidth - spare, MeasureSpec.AT_MOST), h)
        }
    }.apply {
        visibility = GONE
        addView(status, row())
    }
    private val header = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        if (mark != null) {
            mark.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(mark, LinearLayout.LayoutParams(px(25), px(25)).apply { marginEnd = px(4) })
        }
        addView(label, row())
    }
    val buttons = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val words = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(header, row())
        addView(title, row(10))
        addView(body, row(12))
        addView(state, row(12))
        addView(buttons, row(20))
    }
    private val content = LinearLayout(context).apply {
        addView(art, row())
        addView(words, row())
    }
    private val viewport = ScrollView(context).apply {
        addView(content, LayoutParams(-1, -2))
        isVerticalScrollBarEnabled = false
    }

    init {
        setBackgroundColor(Glass.BG)
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(lamp, LayoutParams(-1, -1))
        addView(viewport, LayoutParams(-1, -2, Gravity.CENTER))
        val beside = if (mark == null) state else header
        beside.addView(dot, 0, LinearLayout.LayoutParams(px(8), px(8)).apply { marginEnd = px(8) })
    }

    fun action(text: String, primary: Boolean = false, click: () -> Unit) {
        val button = if (primary) g.primary(text) else g.ghost(text).apply {
            background = GlassPill.quiet(OverlayLook(Themes.DEFAULT.palette), 99 * dp)
        }
        button.minHeight = px(48)
        button.setPadding(px(22), px(10), px(22), px(10))
        button.setOnClickListener { if (button.parent === buttons) click() }
        buttons.addView(button, row().apply { if (buttons.childCount > 0) marginStart = px(14) })
    }

    private var address = ""
    private var instructions = ""

    fun scan(words: String, url: String) {
        instructions = words
        address = url
        body.text = words
    }

    private var level = .5f
    private var spoken = ""
    private val announce = Runnable { if (isShown) announceForAccessibility(spoken) }

    fun update(progress: Float, color: Int? = null, detail: String = "") {
        level = progress
        requestLayout()
        dot.visibility = if (color == null) GONE else VISIBLE
        if (color != null) (dot.background as android.graphics.drawable.GradientDrawable).setColor(color)
        status.text = detail
        state.visibility = if (detail.isEmpty()) GONE else VISIBLE
        buttons.visibility = if (buttons.childCount == 0) GONE else VISIBLE
        // The label includes the authorization countdown. It can be read, but isn't a status change.
        val next = listOf(title.text, body.text, detail).filter { it.isNotEmpty() }.joinToString(" ")
        if (spoken != next) {
            spoken = next
            viewport.scrollTo(0, 0)
            removeCallbacks(announce)
            post(announce)
        }
    }

    private val reset = Runnable {
        stack.plates.forEach { it.look.flash = 0f }
        stack.invalidate()
    }

    /** One bright reflection, visible even when motion is disabled. */
    fun identify() {
        removeCallbacks(reset)
        stack.plates.forEach { it.look.flash = .85f }
        stack.invalidate()
        postDelayed(reset, 650)
    }

    fun enter() {
        viewport.animate().cancel()
        viewport.alpha = 1f
        viewport.translationY = 0f
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        QuietMotion(this, { true }, { true }).enter(viewport)
    }

    fun leave(done: () -> Unit) {
        removeCallbacks(announce)
        removeCallbacks(reset)
        reset.run()
        spoken = ""
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        viewport.animate().cancel()
        fun finish() {
            lamp.release()
            done()
        }
        if (!isShown || windowVisibility != VISIBLE || !Motion.animatorsOn(context)) return finish()
        viewport.animate().alpha(0f).translationY(-6 * dp).setDuration(180).withEndAction { finish() }.start()
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = MeasureSpec.getSize(wSpec)
        val h = MeasureSpec.getSize(hSpec)
        val wide = w >= px(600) && w > h
        val scan = qr?.visibility == VISIBLE
        val gutter = px(if (w < px(400) || scan && !wide) 16 else 24)
        val area = minOf(w - 2 * gutter, px(if (wide) 1200 else 520)).coerceAtLeast(1)
        val left = if (wide) area / 2 else area
        val align = if (wide) Gravity.START else Gravity.CENTER_HORIZONTAL
        content.orientation = if (wide) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        content.gravity = Gravity.CENTER
        words.gravity = align
        title.gravity = align
        body.gravity = align
        (viewport.layoutParams as LayoutParams).apply {
            width = area
            topMargin = px(if (wide) 12 else 16)
            bottomMargin = px(if (wide) 12 else 28)
        }
        art.layoutParams.width = left
        words.layoutParams.width = area - if (wide) left else 0
        stack.visibility = if (!wide && scan) GONE else VISIBLE
        if (scan) {
            val size = if (wide) minOf(left, maxOf(px(210), h * 46 / 100))
                else minOf(px(260), left, h / 3)
            qr!!.layoutParams.apply { width = size; height = size }
        }
        if (buttons.childCount == 2) {
            val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val first = buttons.getChildAt(0)
            val last = buttons.getChildAt(1)
            first.measure(free, free)
            last.measure(free, free)
            val vertical = first.measuredWidth + last.measuredWidth + px(14) > words.layoutParams.width
            buttons.orientation = if (vertical) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            buttons.gravity = Gravity.CENTER
            (last.layoutParams as LinearLayout.LayoutParams).apply {
                marginStart = if (vertical) 0 else px(14)
                topMargin = if (vertical) px(10) else 0
            }
        }
        val large = h >= px(600)
        fun gap(v: View, n: Int) { (v.layoutParams as LinearLayout.LayoutParams).topMargin = px(n) }
        for (pass in 0..2) {
            val compact = pass > 0
            // Changing a child's LayoutParams in place must also invalidate its parent's measure cache.
            art.forceLayout()
            words.forceLayout()
            content.forceLayout()
            viewport.forceLayout()
            val side = when {
                wide && scan -> minOf(px(148), h / 4)
                wide -> minOf(left, h / 2)
                compact -> px(74)
                large -> px(184)
                else -> px(110)
            }
            stack.layoutParams.apply { width = side; height = side }
            gap(stack, if (scan && wide) 20 else 0)
            gap(words, if (wide) 0 else if (compact) 10 else if (large) 32 else 16)
            gap(title, if (compact) 7 else 10)
            gap(body, if (compact) 8 else 12)
            gap(state, if (compact) 8 else 12)
            status.setLineSpacing(0f, if (compact) 1.08f else 1.16f)
            gap(buttons, if (compact) 12 else 22)
            title.textSize = when {
                pass == 2 -> 21f
                compact -> 23f
                wide && large -> 48f
                wide || large -> 34f
                else -> 28f
            }
            body.textSize = if (pass == 2) 14f else if (compact) 15f else if (wide && large) 23f else 17f
            if (scan) {
                val prefix = instructions.substringBefore(address)
                val end = prefix.lastIndexOf(". ")
                val cut = if (end >= 0 && body.paint.measureText(instructions.substring(end + 2)) <= words.layoutParams.width)
                    end + 1 else prefix.length - 1
                if (cut >= 0 && instructions.getOrNull(cut) == ' ') {
                    val lines = instructions.replaceRange(cut, cut + 1, "\n")
                    if (body.text != lines) body.text = lines
                }
            }
            label.textSize = if (compact) 12f else 14f
            status.textSize = if (compact) 14f else 16f
            if (qr != null) gap(dot, ((status.lineHeight / dp - 8) / 2).toInt())
            super.onMeasure(wSpec, hSpec)
            if (content.measuredHeight <= viewport.measuredHeight) break
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val at = PlateStack.Place(0f, 0f, stack.width / 120f)
        stack.plates.forEachIndexed { i, plate -> stack.stacked(i, at, plate.pose) }
        val wide = content.orientation == LinearLayout.HORIZONTAL
        val size = LitPage.Light(if (wide) 260f else 180f, if (wide) 1350f else 980f,
            minOf(if (wide) 660f else 460f, height * .9f / dp), 32f)
        val x = if (wide) viewport.left + art.width / 2f else width / 2f
        lamp.lamp(LitPage.wash(size, LampLight.GLASSWORKS, dp), x, height - 18 * dp, size.width * dp)
        // In a scrolling prompt even the last line can pass near the foot of the lamp.
        lamp.level(if (content.height > viewport.height) minOf(level, .32f) else level)
    }

    private companion object {
        const val SOFT = 0xffc4cad7.toInt()
    }
}
