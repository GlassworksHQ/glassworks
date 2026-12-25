/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.pane.SettingsItem
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlayerGlyphs

/**
 * The settings PIN's keypad ([PinLock]), over the whole settings menu: [ask] before the menu opens, [choose] to set,
 * change or turn it off. A digit shows only as a dot, and what a screen reader hears is how many there are. The words
 * sit beside the keys on a wide or square screen and above them on a tall one; the keys take the room that's left.
 * Main thread only.
 */
internal class PinPad(context: Context) : ViewGroup(context) {
    private val g = Glass(context)
    private fun px(v: Float) = g.px(v)

    private val heading = g.heading(28f).apply { setLineSpacing(0f, 1.05f) }
    private val line = g.text(15.5f, Glass.MU).apply { setLineSpacing(0f, 1.2f); minLines = 2 }
    private val dots = Dots()
    private val head = column().apply {
        addView(heading)
        addView(line, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(8f) })
        addView(dots, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(14f) })
    }

    private val help = g.text(14f, Glass.MU).apply { setLineSpacing(0f, 1.2f) }
    private val cancel = g.plain("").apply { setOnClickListener { canceled() } }
    private val off = g.plain("").apply { setOnClickListener { turnOff() } }
    private val buttons = LinearLayout(context).apply {
        addView(cancel)
        addView(off)
    }
    private val foot = column().apply {
        addView(help)
        addView(buttons, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4f) })
    }

    private val delete = Key(DELETE).apply {
        setOnClickListener { if (typed.isNotEmpty()) { typed.setLength(typed.length - 1); bind() } }
        setOnLongClickListener { typed.setLength(0); bind(); true }
    }
    private val enter = Key(CHECK, primary = true).apply { setOnClickListener { enter() } }
    /** 1 to 9, then delete, 0 and enter, in rows of three. */
    private val keys: List<View> = (1..9).map(::digit) + listOf(delete, digit(0), enter)

    private val typed = StringBuilder()
    private var length = PinLock.LENGTH
    /** What's wrong with the last try, over the usual [hint] until the next digit. */
    private var problem: String? = null
    private var hint = ""
    /** Checking or saving a PIN: a new one can't be canceled any more. */
    var busy = false
        private set
    /** Grows as the pad opens and closes: an answer for an earlier one is dropped. */
    private var turn = 0

    private var lock: PinLock? = null
    private var onEnter: (String) -> Unit = {}
    private var canceled: () -> Unit = {}
    private var turnOff: () -> Unit = {}

    val isOpen: Boolean get() = visibility == VISIBLE

    init {
        addView(head)
        addView(foot)
        keys.forEach(::addView)
        visibility = GONE
    }

    /** Asks for the PIN of [lock]. [address]: the Manage page's, for whoever forgot it; [home]: a Home Assistant administrator can still change it there. */
    fun ask(lock: PinLock, address: String?, home: Boolean, opened: () -> Unit, canceled: () -> Unit) {
        open(settingsText("settings.pin.enter"), settingsText("settings.pin.enterHint"), canceled)
        this.lock = lock
        length = PinLock.LENGTH
        help.text = when {
            !home -> settingsText("settings.pin.forgotMoved")
            address == null -> settingsText("settings.pin.forgot")
            else -> settingsText("settings.pin.forgotAt", "address" to address)
        }
        onEnter = { pin ->
            work { answer ->
                Thread({
                    val r = lock.check(pin)
                    answer {
                        when (r) {
                            PinLock.Check.Ok -> opened()
                            is PinLock.Check.Wrong -> wrong(settingsText("settings.pin.wrong", "count" to r.left))
                            is PinLock.Check.Wait -> wrong(null)
                        }
                    }
                }, "gw-pin").start()
            }
        }
        bind()
    }

    /** Takes a new PIN for [item], typed twice, and saves it; while one is set, also turns it off. [closed]: saved or canceled. */
    fun choose(item: SettingsItem.SignIn, closed: () -> Unit) {
        val set = item.isSet()
        var first: String? = null
        fun start(why: String?) {
            first = null
            // While it saves, Cancel would close the pad as if nothing changed.
            open(if (set) settingsText("settings.pin.change") else settingsText("settings.pin.choose"), settingsText("settings.pin.chooseHint")) { if (!busy) closed() }
            length = item.digits ?: PinLock.LENGTH
            help.text = settingsText("settings.pin.keep")
            off.visibility = if (set) VISIBLE else GONE
            why?.let(::wrong)
            bind()
        }
        fun save(v: Pair<String, String?>?) = work { answer -> item.save(v) { why -> answer { if (why == null) closed() else start(why) } } }
        onEnter = { pin ->
            when (first) {
                null -> {
                    first = pin
                    typed.setLength(0)
                    heading.text = settingsText("settings.pin.again")
                    hint = ""
                    bind()
                }
                pin -> save("" to pin)
                else -> start(settingsText("settings.pin.mismatch"))
            }
        }
        turnOff = { if (!busy) save(null) }
        start(null)
    }

    private fun open(title: String, hint: String, canceled: () -> Unit) {
        turn++
        busy = false
        lock = null
        typed.setLength(0)
        problem = null
        heading.text = title
        this.hint = hint
        this.canceled = canceled
        cancel.text = settingsText("settings.edit.cancel")
        off.text = settingsText("settings.pin.off")
        off.visibility = GONE
        delete.contentDescription = settingsText("settings.pin.delete")
        enter.contentDescription = settingsText("settings.nav.done")
        visibility = VISIBLE
    }

    fun close() {
        turn++
        typed.setLength(0)
        lock = null
        onEnter = {}
        removeCallbacks(tick)
        visibility = GONE
    }

    /** A key of a keyboard; true when the pad took it. */
    fun key(code: Int): Boolean {
        when (code) {
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> press(code - KeyEvent.KEYCODE_0)
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> press(code - KeyEvent.KEYCODE_NUMPAD_0)
            KeyEvent.KEYCODE_DEL -> if (delete.isEnabled) delete.performClick()
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> enter()
            else -> return false
        }
        return true
    }

    private fun press(d: Int) {
        if (busy || waiting() || typed.length >= length.last) return
        problem = null
        typed.append(d)
        bind()
    }

    private fun enter() {
        if (!busy && !waiting() && typed.length >= length.first) onEnter(typed.toString())
    }

    /** Runs [f] with the keys off. Its answer runs on the main thread, unless the pad closed or moved on meanwhile. */
    private fun work(f: (answer: (() -> Unit) -> Unit) -> Unit) {
        busy = true
        bind()
        val mine = turn
        f { then -> post { if (turn == mine) { busy = false; typed.setLength(0); then(); if (isOpen) bind() } } }
    }

    private fun wrong(why: String?) {
        problem = why
        if (Motion.animatorsOn(context)) ObjectAnimator.ofFloat(dots, TRANSLATION_X, 0f, px(9f).toFloat(), -px(7f).toFloat(), px(4f).toFloat(), 0f).setDuration(320).start()
    }

    private fun waiting() = (lock?.waitMs() ?: 0) > 0

    private val tick = Runnable { bind() }

    private fun bind() {
        val wait = if (busy) 0 else lock?.waitMs() ?: 0
        val on = !busy && wait == 0L
        line.text = when {
            busy -> settingsText("settings.pin.checking")
            wait > 0 -> ((wait + 999) / 1000).let { s -> settingsText("settings.pin.wait", "time" to "${s / 60}:${(s % 60).toString().padStart(2, '0')}") }
            else -> problem ?: hint
        }
        line.setTextColor(if (!busy && (wait > 0 || problem != null)) Glass.ROSE else Glass.MU)
        dots.count = typed.length
        keys.forEach { k ->
            k.isEnabled = on && when (k) {
                delete -> typed.isNotEmpty()
                enter -> typed.length >= length.first
                else -> true
            }
            k.alpha = if (k.isEnabled) 1f else 0.35f
        }
        removeCallbacks(tick)
        if (wait > 0) postDelayed(tick, 1000)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(tick)
    }

    // ------------------------------------------------------------------ layout

    private var wide = false
    private var keySize = 0
    private var gap = 0
    private var margin = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val small = minOf(w, h) < px(400f)
        margin = px(if (small) 14f else 24f)
        gap = px(if (small) 8f else 12f)
        wide = w >= h * 0.9f
        heading.textSize = if (small) 21f else 28f
        line.textSize = if (small) 14f else 15.5f
        line.minLines = if (small) 1 else 2
        help.textSize = if (small) 13f else 14f
        // Beside the keys of a small screen the two buttons don't fit in one row.
        buttons.orientation = if (small && wide) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        val gravity = if (wide) Gravity.START else Gravity.CENTER_HORIZONTAL
        for (c in listOf(head, foot)) c.gravity = gravity
        for (t in listOf(heading, line, help)) t.gravity = gravity
        // A plain button's words line up with the text over them.
        val side = if (wide) 0 else px(12f)
        val v = px(if (small && wide) 9f else 14f)
        cancel.setPadding(side, v, px(16f), v)
        off.setPadding(if (small && wide) 0 else px(12f), v, px(12f), v)
        val most = px(KEY_DP)
        val textWidth: Int
        if (wide) {
            keySize = minOf(most, (h - 2 * margin - 3 * gap) / 4, (((w - 3 * margin) * 0.55f).toInt() - 2 * gap) / 3)
            textWidth = minOf(px(TEXT_DP), w - 3 * margin - grid())
        } else textWidth = minOf(px(TEXT_DP), w - 2 * margin)
        for (c in listOf(head, foot)) c.measure(MeasureSpec.makeMeasureSpec(textWidth, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        if (!wide) keySize = minOf(most, (h - 2 * margin - head.measuredHeight - foot.measuredHeight - 2 * between() - 3 * gap) / 4, (w - 2 * margin - 2 * gap) / 3)
        val k = MeasureSpec.makeMeasureSpec(keySize, MeasureSpec.EXACTLY)
        keys.forEach { it.measure(k, k) }
        setMeasuredDimension(w, h)
    }

    private fun grid() = 3 * keySize + 2 * gap

    /** Between the words and the keys on a tall screen, and between the two blocks of words on a wide one. */
    private fun between() = margin

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val tall = 4 * keySize + 3 * gap
        fun put(v: View, x: Int, y: Int) = v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        val x: Int
        val y: Int
        if (wide) {
            // The words and the keys as one block in the middle, with more room between them where there is some.
            val space = maxOf(margin, minOf(px(88f), w - 2 * margin - head.measuredWidth - grid()))
            val left = (w - head.measuredWidth - space - grid()) / 2
            val top = (h - head.measuredHeight - between() - foot.measuredHeight) / 2
            put(head, left, top)
            put(foot, left, top + head.measuredHeight + between())
            x = left + head.measuredWidth + space
            y = (h - tall) / 2
        } else {
            val top = (h - head.measuredHeight - tall - foot.measuredHeight - 2 * between()) / 2
            put(head, (w - head.measuredWidth) / 2, top)
            x = (w - grid()) / 2
            y = top + head.measuredHeight + between()
            put(foot, (w - foot.measuredWidth) / 2, y + tall + between())
        }
        keys.forEachIndexed { i, v -> put(v, x + (i % 3) * (keySize + gap), y + (i / 3) * (keySize + gap)) }
    }

    override fun shouldDelayChildPressedState() = false

    // ------------------------------------------------------------------ pieces

    private fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

    private fun digit(d: Int) = Key().apply { text = d.toString(); setOnClickListener { press(d) } }

    /** A round key: its digit, or [glyph] on a 24 grid. */
    private inner class Key(private val glyph: Path? = null, private val primary: Boolean = false) : TextView(context) {
        private val ink get() = if (primary && isEnabled) Glass.BG else Glass.TX
        private val paint = Paint()

        init {
            textSize = 27f
            typeface = Inter.typeface(context, Inter.LIGHT, 27f)
            includeFontPadding = false
            gravity = Gravity.CENTER
            setTextColor(Glass.TX)
            isClickable = true
            isFocusable = true
            fun oval(color: Int, edge: Boolean = !primary) = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                if (edge) setStroke(px(1f).coerceAtLeast(1), Glass.BD)
            }
            background = StateListDrawable().apply {
                // Off, the white one is a key like the others.
                addState(intArrayOf(-android.R.attr.state_enabled), oval(Glass.S1, edge = true))
                for (state in listOf(android.R.attr.state_pressed, android.R.attr.state_focused)) addState(intArrayOf(state), oval(if (primary) Glass.MU else Glass.BD))
                addState(intArrayOf(), oval(if (primary) Glass.PRIMARY else Glass.S1))
            }
        }

        override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name

        override fun onDraw(canvas: Canvas) {
            if (glyph == null) return super.onDraw(canvas)
            PlayerGlyphs.grid(canvas, width / 2f, height / 2f, minOf(px(28f), width / 2).toFloat()) {
                canvas.drawPath(glyph, PlayerGlyphs.stroke(paint, ink))
            }
        }
    }

    /** One filled dot for each digit typed, and empty ones up to the fewest a PIN has. */
    private inner class Dots : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        var count = 0
            set(v) {
                if (field == v && contentDescription != null) return
                field = v
                contentDescription = settingsText("settings.pin.typed", "count" to v)
                invalidate()
            }

        init { accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }

        // Room for the longest PIN and for the shake, so nothing around it moves.
        override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(px(PinLock.LENGTH.last * STEP - STEP + SIZE), px(SIZE))

        override fun onDraw(c: Canvas) {
            val shown = maxOf(count, length.first)
            val step = px(STEP).toFloat()
            val r = px(SIZE) / 2f
            val left = if (wide) r else (width - (shown - 1) * step) / 2
            repeat(shown) { i ->
                val on = i < count
                paint.style = if (on) Paint.Style.FILL else Paint.Style.STROKE
                paint.strokeWidth = px(1.5f).toFloat()
                paint.color = if (on) Glass.TX else Glass.FA
                c.drawCircle(left + i * step, r, if (on) r else r - paint.strokeWidth, paint)
            }
        }
    }

    private companion object {
        const val KEY_DP = 76f
        const val TEXT_DP = 320f
        const val STEP = 23f
        const val SIZE = 13f

        val DELETE = Path().apply {
            moveTo(9f, 5.5f); lineTo(20.5f, 5.5f); lineTo(20.5f, 18.5f); lineTo(9f, 18.5f); lineTo(3.5f, 12f); close()
            moveTo(12f, 9.5f); lineTo(17f, 14.5f); moveTo(17f, 9.5f); lineTo(12f, 14.5f)
        }
        val CHECK = Path().apply { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19.5f, 7f) }
    }
}
