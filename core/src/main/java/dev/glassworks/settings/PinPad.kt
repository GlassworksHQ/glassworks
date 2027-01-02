/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.settings

import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import kotlin.math.abs
import dev.glassworks.pane.SettingsItem
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.Motion
import dev.glassworks.ui.PlayerGlyphs
import dev.glassworks.ui.Uplight

/**
 * The settings PIN's keypad ([PinLock]), over the whole settings menu: [ask] before the menu opens, [choose] to set,
 * change or turn it off. A digit shows only as a dot, and what a screen reader hears is how many there are. The words
 * sit beside the keys on a wide screen and above them on any other; the keys take the room that's left. A square one has little of
 * it: there only the name and the dots stand with the keys, one short line after a wrong PIN, and the way back is an arrow.
 *
 * Behind it all is the settings' lamp (Uplight, #4449): out while nothing is typed, and a step higher with each digit. A
 * step is as high for the fourth digit as for the eighth and the last one leaves it short of the top, so the light says
 * no more about how long the PIN is than the dots do. A wrong PIN puts it out. Main thread only.
 */
internal class PinPad(context: Context) : ViewGroup(context) {
    private val g = Glass(context, SETTINGS_COLORS)
    private fun px(v: Float) = g.px(v)
    private val dp = resources.displayMetrics.density

    internal val light = Uplight(context)
    /** The lamp's two colors: the picked theme's. */
    var colors = LampLight.GLASSWORKS
        set(v) { if (field != v) { field = v; requestLayout() } }

    /** Back to where the pad came from, at the top left. */
    private val out = g.ghost("").apply {
        minimumHeight = px(TARGET_DP)
        minHeight = px(TARGET_DP)
        setPadding(px(18f), 0, px(20f), 0)
        g.quiet(this, true, BAR_INSET_DP)
        setOnClickListener { canceled() }
    }
    /** The same on a square screen: round, with only its arrow. */
    private val back = Key(BACK).apply { background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(QUIET) }.let(::ringed); setOnClickListener { canceled() } }
    private val off = g.ghost("").apply {
        minHeight = px(TARGET_DP)
        setPadding(px(20f), 0, px(20f), 0)
        g.quiet(this, true, BAR_INSET_DP)
        setOnClickListener { turnOff() }
    }
    private val heading = g.heading(BIG).apply { setLineSpacing(0f, 1.05f) }
    private val features = heading.fontFeatureSettings
    private val line = g.text(16f, Glass.MU).apply { setLineSpacing(0f, 1.2f) }
    private val defaultLineBreak = line.breakStrategy
    private val dots = Dots()

    private val delete = Key(DELETE).apply {
        setOnClickListener { if (typed.isNotEmpty()) { typed.setLength(typed.length - 1); bind() } }
        setOnLongClickListener { typed.setLength(0); bind(); true }
    }
    private val enter = Key(CHECK, primary = true).apply { setOnClickListener { enter() } }
    /** 1 to 9, then delete, 0 and enter, in rows of three. */
    private val keys: List<View> = (1..9).map(::digit) + listOf(delete, digit(0), enter)

    private val typed = StringBuilder()
    private var length = PinLock.LENGTH
    /** What's wrong with the last try, in place of the usual [hint] until the next digit. */
    private var problem: String? = null
    private var hint = ""
    /** What the pad asks for: its name. */
    private var name = ""
    /** What a square screen says in place of [hint] while there's nothing else to say, and all it can say there in a line. */
    private var brief = ""
    private var briefs: List<String> = emptyList()
    /** The longest of the hints while the pad is open: the room the line keeps. */
    private var longest = ""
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
        addView(light)
        // Heard in this order.
        listOf(out, back, heading, line, dots, off).forEach(::addView)
        keys.forEach(::addView)
        visibility = GONE
    }

    /** Asks for the PIN of [lock]. [address]: the Manage page's, for whoever forgot it; [home]: a Home Assistant administrator can still change it there. */
    fun ask(lock: PinLock, address: String?, home: Boolean, opened: () -> Unit, canceled: () -> Unit) {
        val forgot = when {
            !home -> settingsText("settings.pin.forgotMoved")
            address == null -> settingsText("settings.pin.forgot")
            else -> settingsText("settings.pin.forgotAt", "address" to address)
        }
        open(settingsText("settings.pin.enter"), forgot, "", listOf(settingsText("settings.pin.wrong", "count" to PinLock.FREE_TRIES)), canceled)
        out.text = settingsText("settings.nav.dashboard")
        out.contentDescription = settingsText("settings.nav.dashboardLabel")
        back.contentDescription = out.contentDescription
        this.lock = lock
        length = PinLock.LENGTH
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
            open(if (set) settingsText("settings.pin.change") else settingsText("settings.pin.choose"),
                "${settingsText("settings.pin.chooseHint")} ${settingsText("settings.pin.keep")}", settingsText("settings.pin.chooseHint"), listOf(settingsText("settings.pin.mismatch"))) { if (!busy) closed() }
            out.text = settingsText("settings.edit.cancel")
            out.contentDescription = null
            back.contentDescription = out.text
            length = item.digits ?: PinLock.LENGTH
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
                    name = settingsText("settings.pin.again")
                    hint = ""
                    brief = ""
                    bind()
                }
                pin -> save("" to pin)
                else -> start(settingsText("settings.pin.mismatch"))
            }
        }
        turnOff = { if (!busy) save(null) }
        start(null)
    }

    private fun open(title: String, hint: String, brief: String, others: List<String>, canceled: () -> Unit) {
        turn++
        busy = false
        lock = null
        typed.setLength(0)
        problem = null
        name = title
        this.hint = hint
        this.brief = brief
        briefs = others + brief + settingsText("settings.pin.checking")
        longest = hint
        this.canceled = canceled
        off.text = settingsText("settings.pin.off")
        off.visibility = GONE
        delete.contentDescription = settingsText("settings.pin.delete")
        enter.contentDescription = settingsText("settings.nav.done")
        scrollTo(0, 0)
        visibility = VISIBLE
    }

    fun close() {
        turn++
        typed.setLength(0)
        lock = null
        onEnter = {}
        removeCallbacks(tick)
        scrollTo(0, 0)
        visibility = GONE
        light.turn(0, on = false, animate = false)
        light.release() // its picture isn't kept
    }

    /** A key of a keyboard; true when the pad took it. */
    fun key(code: Int, held: Boolean = false): Boolean {
        when (code) {
            // Held down, only Delete goes on.
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9, in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> if (held) return true
        }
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
        if (Motion.animatorsOn(context)) ObjectAnimator.ofFloat(dots, TRANSLATION_X, 0f, -px(6f).toFloat(), px(4f).toFloat(), 0f).setDuration(280).start()
    }

    private fun waiting() = (lock?.waitMs() ?: 0) > 0

    private val tick = Runnable { bind() }

    /** A line said once: the time left to wait counts down on screen only, and the usual hint coming back isn't news. */
    private fun say(words: String, news: Boolean, on: TextView = line) {
        if (on.text.toString() == words) return
        on.accessibilityLiveRegion = if (news) ACCESSIBILITY_LIVE_REGION_POLITE else ACCESSIBILITY_LIVE_REGION_NONE
        on.text = words
    }
    private var waited = false

    /** The name and the line under it. On a square screen the time to wait is the name, and how to get back in is said only then. */
    private fun words(wait: Long) {
        val time = ((wait + 999) / 1000).let { s -> "${s / 60}:${(s % 60).toString().padStart(2, '0')}" }
        say(if (square && wait > 0) settingsText("settings.pin.waitTitle", "time" to time) else name, news = square && wait > 0 && !waited, on = heading)
        when {
            busy -> say(settingsText("settings.pin.checking"), news = true)
            wait > 0 -> if (square) say(if (small) hint.replace(IN_ADDRESS, "\u200B") else hint, news = false) else say(settingsText("settings.pin.wait", "time" to time), news = !waited)
            else -> problem.let { say(it ?: if (square) brief else hint, news = it != null) }
        }
        line.setTextColor(if (!busy && (wait > 0 && !square || wait == 0L && problem != null)) Glass.TX else Glass.MU)
    }

    private fun bind() {
        val wait = if (busy) 0 else lock?.waitMs() ?: 0
        val on = !busy && wait == 0L
        words(wait)
        waited = wait > 0
        dots.count = typed.length
        lamp()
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

    /** Once the lamp has its place: from then on it climbs and goes out by itself. */
    private var laid = false

    /** The lamp for what's typed: out with nothing. */
    private fun lamp() {
        if (!laid) return
        if (typed.isNotEmpty()) light.level(pinLevel(typed.length), CLIMB_MS)
        light.turn(0, typed.isNotEmpty())
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(tick)
    }

    // ------------------------------------------------------------------ layout

    /** The words beside the keys, not above them. */
    private var wide = false
    private var small = false
    private var keySize = 0
    private var gapX = 0
    private var gapY = 0
    private var margin = 0
    /** Where the button at the top stands, above what shows of it by [BAR_INSET_DP]. */
    private var outTop = 0
    /** The dots stand under the longest line there can be, so nothing moves when another takes its place. */
    private var lineHeight = 0
    /** Vertical gap between [line] and [dots]; computed per layout pass (10..22 dp upright, 22 dp wide). */
    private var dotsGap = 0
    /** Total laid-out height; exceeds viewport height only as a last resort when scrolling takes over. */
    private var contentHeight = 0
    internal val scrollRange: Int get() = (contentHeight - height).coerceAtLeast(0)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var dragging = false
    private var downY = 0f
    private var lastY = 0f

    override fun computeVerticalScrollRange(): Int = contentHeight.coerceAtLeast(height)
    override fun computeVerticalScrollExtent(): Int = height
    override fun computeVerticalScrollOffset(): Int = scrollY

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        light.translationY = t.toFloat()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (scrollRange <= 0) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { dragging = false; downY = ev.y; lastY = ev.y }
            MotionEvent.ACTION_MOVE -> if (abs(ev.y - downY) > touchSlop) {
                dragging = true
                lastY = ev.y
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (scrollRange <= 0) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downY = ev.y; lastY = ev.y; return true }
            MotionEvent.ACTION_MOVE -> {
                val dy = (lastY - ev.y).toInt()
                lastY = ev.y
                scrollTo(0, (scrollY + dy).coerceIn(0, scrollRange))
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> dragging = false
        }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (scrollRange > 0 && event.action == MotionEvent.ACTION_SCROLL) {
            val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (v != 0f) {
                scrollTo(0, (scrollY - (v * px(48f)).toInt()).coerceIn(0, scrollRange))
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    /** A remote or a keyboard goes to what may be off the glass. */
    override fun requestChildFocus(child: View, focused: View) {
        super.requestChildFocus(child, focused)
        // Where it will stand is only known after the layout that's due.
        if (isLayoutRequested) showFocus = true else show(child)
    }

    private var showFocus = false
    private fun show(child: View) = requestChildRectangleOnScreen(child, Rect(0, 0, child.width, child.height), false)

    /** TalkBack scrolls by what a scroller says it can do. */
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (scrollRange <= 0) return
        info.isScrollable = true
        if (scrollY < scrollRange) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
        if (scrollY > 0) info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
    }

    override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
        val by = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> height / 2
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> -height / 2
            else -> return super.performAccessibilityAction(action, arguments)
        }
        val to = (scrollY + by).coerceIn(0, scrollRange)
        if (to == scrollY) return false
        scrollTo(0, to)
        return true
    }

    override fun requestChildRectangleOnScreen(child: View, rectangle: Rect, immediate: Boolean): Boolean {
        if (scrollRange <= 0 || child === light) return false
        val top = child.top + rectangle.top
        val bottom = child.top + rectangle.bottom
        val pad = px(12f)
        val target = when {
            bottom + pad > scrollY + height -> bottom + pad - height
            top - pad < scrollY -> top - pad
            else -> return false
        }.coerceIn(0, scrollRange)
        if (target != scrollY) scrollTo(0, target)
        return true
    }

    private fun leastSp(): Float = LEAST / resources.configuration.fontScale.coerceAtLeast(1f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val least = minOf(w, h)
        small = least < px(400f)
        val even = least < px(600f) && maxOf(w, h) < least * 1.2f
        if (square != even) {
            square = even
            out.visibility = if (even) GONE else VISIBLE
            back.visibility = if (even) VISIBLE else GONE
            // Digits of one width: the time left counts down in the name there.
            heading.fontFeatureSettings = if (even) "tnum" else features
            // Two lines in the middle are about as long as each other.
            line.breakStrategy = if (even && !small) android.text.Layout.BREAK_STRATEGY_BALANCED else android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
            words(if (busy) 0 else lock?.waitMs() ?: 0)
        }
        if (even) return measureSquare(w, h)
        dots.visibility = VISIBLE
        // On a small square there's no room for the words above the keys.
        wide = w >= h * 1.2f || small && w >= h * 0.9f
        line.breakStrategy = if (!wide) android.text.Layout.BREAK_STRATEGY_BALANCED else defaultLineBreak
        val tight = small || least < px(600f)
        margin = if (wide) maxOf(px(if (small) 14f else 48f), (w - px(SPAN_DP)) / 2) else px(if (small) 14f else 20f)
        gapX = px(if (small) 8f else if (wide || !tight) 14f else 22f)
        gapY = px(if (small) 8f else if (wide || !tight) 14f else 10f)
        outTop = px((if (tight) (if (wide && !small) 26f else 12f) else 26f) - BAR_INSET_DP).coerceAtLeast(0)
        val startHeadingSp = when { small -> 21f; tight && !wide -> 25f; else -> BIG }
        size(heading, startHeadingSp)
        size(line, if (tight) 14f else 16f)
        if (off.textSize != android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, OFF, resources.displayMetrics)) off.textSize = OFF
        for (t in listOf(heading, line)) t.gravity = if (wide) Gravity.START else Gravity.CENTER_HORIZONTAL
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        for (b in listOf(out, off)) b.measure(free, free)
        val foot = px(FOOT_DP + 14f)
        val minSp = leastSp()
        val leastKey = px(if (resources.configuration.fontScale > 1f) LEAST_KEY_DP else LOW_KEY_DP)
        val minKey = minOf(leastKey, ((w - 2 * margin - 2 * gapX) / 3).coerceAtLeast(1))
        val textWidth: Int
        if (wide) {
            keySize = minOf(px(KEY_DP), (h - px(if (small) 14f else 20f) - foot - 3 * gapY) / 4, ((((w - 3 * margin) * 0.55f).toInt() - 2 * gapX) / 3).coerceAtLeast(px(LEAST_KEY_DP)))
                .coerceAtLeast(leastKey)
            textWidth = minOf(px(TEXT_DP), (w - 3 * margin - grid()).coerceAtLeast(px(80f)))
        } else textWidth = minOf(px(420f), (w - 2 * margin).coerceAtLeast(px(80f)))
        val width = MeasureSpec.makeMeasureSpec(textWidth, MeasureSpec.EXACTLY)
        fun measureUprightHeading() {
            heading.measure(width, free)
            // The name between the buttons when it fits there, else under them.
            val beside = w - 2 * (margin + maxOf(out.measuredWidth, if (off.visibility == VISIBLE) off.measuredWidth else 0) + px(10f))
            between = beside > 0 && heading.paint.measureText(heading.text.toString()) <= beside
            if (between) heading.measure(MeasureSpec.makeMeasureSpec(beside, MeasureSpec.EXACTLY), free)
        }
        if (wide) heading.measure(width, free) else measureUprightHeading()
        dots.measure(width, free)
        measureLine(width, textWidth)
        val baseDotsGap = px(if (small) 10f else if (wide || heading.textSize >= BIG * dp) 22f else 10f)
        dotsGap = baseDotsGap
        // Beside the keys of a small screen a long line (and then the heading) gets smaller rather than push what's under it off the glass or over the lamp.
        var sp = if (tight) 14f else 16f
        while (wide && sp > minSp && wordsTop(h) + dotsTop(0) + dots.measuredHeight + under() > h - px(FOOT_DP + 5f)) {
            sp = maxOf(sp - 1f, minSp)
            size(line, sp)
            measureLine(width, textWidth)
        }
        var hSp = startHeadingSp
        while (wide && hSp > minSp && wordsTop(h) + dotsTop(0) + dots.measuredHeight + under() > h - px(FOOT_DP + 5f)) {
            hSp = maxOf(hSp - 1f, minSp)
            size(heading, hSp)
            heading.measure(width, free)
        }
        if (!wide) {
            fun uprightKeySize() = minOf(px(if (tight) 70f else KEY_DP), (h - headTop() - headHeight() - px(10f) - foot - 3 * gapY) / 4, (w - 2 * margin - 2 * gapX) / 3)
            keySize = uprightKeySize()
            // Upright: shrink the hint and then the heading before letting keys drop below LEAST_KEY_DP.
            while (keySize < minKey && sp > minSp) {
                sp = maxOf(sp - 1f, minSp)
                size(line, sp)
                measureLine(width, textWidth)
                keySize = uprightKeySize()
            }
            while (keySize < minKey && hSp > minSp) {
                hSp = maxOf(hSp - 1f, minSp)
                size(heading, hSp)
                measureUprightHeading()
                keySize = uprightKeySize()
            }
            keySize = keySize.coerceAtLeast(minKey)
            // Give upright layouts (including phones) up to 22 dp between the hint line and dots from spare room only, never from the keys.
            val tall = 4 * keySize + 3 * gapY
            val spare = (h - headTop() - headHeight() - px(10f) - tall - foot).coerceAtLeast(0)
            dotsGap = baseDotsGap + minOf((px(22f) - baseDotsGap).coerceAtLeast(0), spare)
            contentHeight = maxOf(h, headTop() + headHeight() + px(10f) + tall + foot)
        } else {
            val tall = 4 * keySize + 3 * gapY
            val keysY = wideKeysTop(w, h, tall)
            val wordsFoot = wordsTop(h) + dotsTop(0) + dots.measuredHeight + under()
            contentHeight = maxOf(h, keysY + tall + foot, wordsFoot + px(FOOT_DP + 5f))
        }
        val k = MeasureSpec.makeMeasureSpec(keySize, MeasureSpec.EXACTLY)
        keys.forEach { (it as Key).fitDigit(keySize); it.measure(k, k) }
        light.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, h)
    }

    /** Top of the keypad in [wide] layouts, keeping keys clear of [out] and the top edge. */
    private fun wideKeysTop(w: Int, h: Int, tall: Int): Int {
        val x = w - margin - grid()
        val middle = ((h - px(FOOT_DP) - tall) / 2).coerceAtLeast(px(if (small) 10f else 14f))
        return if (margin + out.measuredWidth > x) maxOf(middle, minOf(outTop + out.measuredHeight, h - px(FOOT_DP + 4f) - tall).coerceAtLeast(middle)) else middle
    }

    /** A square or nearly square glass with little room. */
    private var square = false
    /** On one: where each thing stands. */
    private var nameLeft = 0
    private var nameTop = 0
    private var lineAt = 0
    private var dotsAt = 0
    private var keysAt = 0

    /**
     * The name and the dots, with even air between them, and the room of one short line there: nothing moves when it comes or goes. What
     * needs more than that (how to get back in, during the wait) takes the dots' room too. The words stand above the keys, or beside
     * them on the smallest, where they have more lines.
     */
    private fun measureSquare(w: Int, h: Int) {
        val free = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        fun exactly(v: Int) = MeasureSpec.makeMeasureSpec(v, MeasureSpec.EXACTLY)
        wide = small
        margin = px(if (small) 14f else 20f)
        gapX = px(if (small) 8f else 22f)
        gapY = px(if (small) 8f else 10f)
        outTop = px(if (small) 10f else 14f)
        val foot = px(FOOT_DP + 14f)
        val minSp = leastSp()
        back.measure(exactly(px(BACK_DP)), exactly(px(BACK_DP)))
        if (off.textSize != android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, OFF, resources.displayMetrics)) off.textSize = OFF
        off.measure(free, free)
        for (t in listOf(heading, line)) t.gravity = if (small) Gravity.START else Gravity.CENTER_HORIZONTAL
        val room: Int
        var headingWidth: Int
        var headingUnderButtons = false
        var headingSp: Float
        if (small) {
            keySize = minOf((h - px(14f) - foot - 3 * gapY) / 4, ((((w - 3 * margin) * 0.55f).toInt() - 2 * gapX) / 3).coerceAtLeast(px(LEAST_KEY_DP)))
                .coerceAtLeast(px(LEAST_KEY_DP))
            room = (w - 3 * margin - grid()).coerceAtLeast(px(60f))
            nameLeft = margin
            nameTop = outTop + back.measuredHeight + px(AIR_DP)
            headingWidth = room
            headingSp = fit(heading, 21f) { t, _ -> t.text.split(' ').all { t.paint.measureText(it) <= room } }
            heading.measure(exactly(room), free)
            if (off.visibility == VISIBLE && off.measuredWidth > room) {
                var offSp = OFF
                while (offSp > minSp && off.measuredWidth > room) {
                    offSp = maxOf(offSp - 1f, minSp)
                    off.textSize = offSp
                    off.measure(free, free)
                }
            }
        } else {
            room = minOf(px(440f), (w - 2 * margin).coerceAtLeast(px(80f)))
            // In the middle of the glass, or of what the two buttons leave.
            val left = margin + back.measuredWidth + px(BESIDE_DP)
            val right = if (off.visibility == VISIBLE) margin + off.measuredWidth + px(BESIDE_DP) else left
            if (w - left - right < px(80f)) {
                headingUnderButtons = true
                nameLeft = (w - room) / 2
                headingWidth = room
                headingSp = fit(heading, 27f) { t, _ -> t.text.split(' ').all { t.paint.measureText(it) <= room } }
                heading.measure(exactly(room), free)
                nameTop = outTop + maxOf(back.measuredHeight, if (off.visibility == VISIBLE) off.measuredHeight else 0) + px(6f)
            } else {
                fun name() = heading.paint.measureText(heading.text.toString())
                // Rather a little smaller than beside the middle the dots stand in.
                headingSp = fit(heading, 27f) { _, sp -> sp < 23.5f || name() <= w - 2 * maxOf(left, right) }
                val middle = name() <= w - 2 * maxOf(left, right)
                if (!middle) headingSp = fit(heading, 27f) { _, _ -> name() <= w - left - right }
                nameLeft = if (middle) maxOf(left, right) else left
                headingWidth = w - nameLeft - if (middle) nameLeft else right
                heading.measure(exactly(headingWidth), free)
                nameTop = outTop + (back.measuredHeight - heading.measuredHeight) / 2
            }
        }
        fun placeLineAndDots(slotPx: Int) {
            // Above the keys it's at the same height whatever the name's size, clear of the buttons beside that.
            lineAt = if (small) nameTop + heading.measuredHeight + px(AIR_DP)
                else maxOf(nameTop + heading.measuredHeight + px(AIR_DP), outTop + px(LINE_DP), outTop + (back.measuredHeight + off.measuredHeight) / 2)
            dotsAt = lineAt + slotPx + px(AIR_DP)
        }
        var lineSp = WORDS
        size(line, lineSp)
        var slot = briefs.maxOfOrNull { high(it, room) } ?: 0
        placeLineAndDots(slot)
        dots.measure(exactly(room), free)
        var dotsFoot = dotsAt + dots.measuredHeight
        if (!small) {
            var keysGap = px(20f)
            val minKey = minOf(px(LEAST_KEY_DP), ((w - 2 * margin - 2 * gapX) / 3).coerceAtLeast(1))
            fun squareKeySize() = minOf(px(70f), (h - dotsFoot - keysGap - foot - 3 * gapY) / 4, (w - 2 * margin - 2 * gapX) / 3)
            keySize = squareKeySize()
            while (keySize < minKey && lineSp > minSp) {
                lineSp = maxOf(lineSp - 1f, minSp)
                size(line, lineSp)
                slot = briefs.maxOfOrNull { high(it, room) } ?: 0
                placeLineAndDots(slot)
                dotsFoot = dotsAt + dots.measuredHeight
                keySize = squareKeySize()
            }
            while (keySize < minKey && headingSp > minSp) {
                headingSp = maxOf(headingSp - 1f, minSp)
                size(heading, headingSp)
                heading.measure(exactly(headingWidth), free)
                if (!headingUnderButtons) nameTop = outTop + (back.measuredHeight - heading.measuredHeight) / 2
                placeLineAndDots(slot)
                dotsFoot = dotsAt + dots.measuredHeight
                keySize = squareKeySize()
            }
            if (keySize < minKey) {
                keysGap = px(AIR_DP)
                keySize = squareKeySize()
            }
            keySize = keySize.coerceAtLeast(minKey)
            keysAt = dotsFoot + keysGap + (h - dotsFoot - keysGap - foot - 4 * keySize - 3 * gapY).coerceAtLeast(0) / 2
            contentHeight = maxOf(h, keysAt + 4 * keySize + 3 * gapY + foot)
        } else {
            fun leftBottom() = dotsAt + dots.measuredHeight + if (off.visibility == VISIBLE) px(4f) + off.measuredHeight else 0
            while (leftBottom() > h - foot && lineSp > minSp) {
                lineSp = maxOf(lineSp - 1f, minSp)
                size(line, lineSp)
                slot = briefs.maxOfOrNull { high(it, room) } ?: 0
                placeLineAndDots(slot)
            }
            while (leftBottom() > h - foot && headingSp > minSp) {
                headingSp = maxOf(headingSp - 1f, minSp)
                size(heading, headingSp)
                heading.measure(exactly(headingWidth), free)
                placeLineAndDots(slot)
            }
            keysAt = ((h - px(FOOT_DP) - 4 * keySize - 3 * gapY) / 2).coerceAtLeast(px(10f))
            contentHeight = maxOf(h, leftBottom() + foot, keysAt + 4 * keySize + 3 * gapY + foot)
        }
        // More than the line's room: the dots make way, and the words get as small as they must.
        val long = high(line.text, room) > slot
        dots.visibility = if (long || lock != null && waiting() && !busy) INVISIBLE else VISIBLE
        val floor = when {
            !small -> keysAt - px(AIR_DP)
            off.visibility == VISIBLE -> maxOf(h, contentHeight) - foot - off.measuredHeight - px(4f)
            else -> maxOf(h, contentHeight) - foot
        }
        fit(line, lineSp) { t, _ -> high(t.text, room) <= if (long) (floor - lineAt).coerceAtLeast(0) else slot }
        line.measure(exactly(room), free)
        if (small && off.visibility == VISIBLE) {
            val offTop = if (dots.visibility == VISIBLE) dotsAt + dots.measuredHeight + px(4f)
                else maxOf(dotsAt + dots.measuredHeight + px(4f), lineAt + line.measuredHeight + px(4f))
            contentHeight = maxOf(contentHeight, offTop + off.measuredHeight + foot)
        }
        exactly(keySize).let { k -> keys.forEach { (it as Key).fitDigit(keySize); it.measure(k, k) } }
        light.measure(exactly(w), exactly(h))
        setMeasuredDimension(w, h)
    }

    /** [t] as large as [fits] allows, from [from] sp down to [LEAST] dp: with larger text in Android's settings there's more to give. The size it came to, in sp. */
    private fun fit(t: TextView, from: Float, fits: (TextView, sp: Float) -> Boolean): Float {
        val least = LEAST / resources.configuration.fontScale.coerceAtLeast(1f)
        var sp = from
        size(t, sp)
        while (sp > least && !fits(t, sp)) { sp = maxOf(sp - 1f, least); size(t, sp) }
        return sp
    }

    /** How high [text] is as the line under the name, [width] px wide. */
    private fun high(text: CharSequence, width: Int) = android.text.StaticLayout.Builder.obtain(text, 0, text.length, line.paint, width)
        .setLineSpacing(0f, line.lineSpacingMultiplier).setIncludePad(false).setBreakStrategy(line.breakStrategy).build().height

    private fun measureLine(width: Int, px: Int) {
        line.measure(width, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        lineHeight = maxOf(line.measuredHeight, android.text.StaticLayout.Builder.obtain(longest, 0, longest.length, line.paint, px)
            .setLineSpacing(0f, line.lineSpacingMultiplier).setIncludePad(false).setBreakStrategy(line.breakStrategy).build().height)
    }

    /** What stands under the dots beside the keys: the button that turns the PIN off. */
    private fun under() = if (off.visibility == VISIBLE) px(if (small) 0f else 12f) + off.measuredHeight - px(BAR_INSET_DP) else 0
    /** The top of the words beside the keys. */
    private fun wordsTop(h: Int) = maxOf((h * 0.44f).toInt() - (dotsTop(0) + dots.measuredHeight + under()) / 2, outBottom + px(8f))

    private fun size(t: TextView, sp: Float) {
        if (t.textSize == android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)) return
        t.textSize = sp
        t.typeface = Inter.typeface(context, if (t === heading) Inter.LIGHT else Inter.REGULAR, sp)
    }

    private fun grid() = 3 * keySize + 2 * gapX

    /** Above the keys: the name stands between the two buttons. */
    private var between = false
    private val outBottom: Int get() = outTop + out.measuredHeight - px(BAR_INSET_DP)
    /** The highest the words can start, above the keys. */
    private fun headTop() = if (between) outTop + (out.measuredHeight - heading.measuredHeight) / 2 else outBottom + px(6f)
    private fun lineTop(top: Int) = maxOf(top + heading.measuredHeight + px(if (small || !wide) 7f else 10f), if (wide) 0 else outBottom + px(2f))
    private fun dotsTop(top: Int) = lineTop(top) + lineHeight + dotsGap
    private fun headHeight() = dotsTop(headTop()) + dots.measuredHeight - headTop()

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val tall = 4 * keySize + 3 * gapY
        fun put(v: View, x: Int, y: Int) = v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight)
        if (square) {
            put(back, margin, outTop)
            put(heading, nameLeft, nameTop)
            put(line, if (small) margin else (w - line.measuredWidth) / 2, lineAt)
            put(dots, if (small) margin else (w - dots.measuredWidth) / 2, dotsAt)
            if (small) {
                val offTop = if (dots.visibility == VISIBLE) dotsAt + dots.measuredHeight + px(4f)
                    else maxOf(dotsAt + dots.measuredHeight + px(4f), lineAt + line.measuredHeight + px(4f))
                put(off, margin, offTop)
            } else put(off, w - margin - off.measuredWidth, outTop + (back.measuredHeight - off.measuredHeight) / 2)
            val left = if (small) w - margin - grid() else (w - grid()) / 2
            keys.forEachIndexed { i, v -> put(v, left + (i % 3) * (keySize + gapX), keysAt + (i / 3) * (keySize + gapY)) }
            return stand(w, h)
        }
        val x: Int
        val y: Int
        val top: Int
        put(out, margin, outTop)
        if (wide) {
            top = wordsTop(h)
            x = w - margin - grid()
            y = wideKeysTop(w, h, tall)
            put(off, margin, dotsTop(top) + dots.measuredHeight + under() - off.measuredHeight + px(BAR_INSET_DP))
        } else {
            // What room is left goes over the words, under them and under the keys alike.
            val spare = (h - headTop() - headHeight() - px(10f) - tall - px(FOOT_DP + 14f)).coerceAtLeast(0) / 3
            top = headTop() + spare
            x = (w - grid()) / 2
            y = dotsTop(top) + dots.measuredHeight + px(10f) + spare
            put(off, w - margin - off.measuredWidth, outTop)
        }
        put(heading, if (wide) margin else (w - heading.measuredWidth) / 2, top)
        put(line, if (wide) margin else (w - line.measuredWidth) / 2, lineTop(top))
        put(dots, if (wide) margin else (w - dots.measuredWidth) / 2, dotsTop(top))
        keys.forEachIndexed { i, v -> put(v, x + (i % 3) * (keySize + gapX), y + (i / 3) * (keySize + gapY)) }
        stand(w, h)
    }

    /** The lamp at the foot of the glass, its light as wide as that: the mock-up's three shapes, and those between them. */
    private fun stand(w: Int, h: Int) {
        val clamped = scrollY.coerceIn(0, (contentHeight - h).coerceAtLeast(0))
        if (clamped != scrollY) scrollTo(0, clamped)
        if (showFocus) { showFocus = false; focusedChild?.let(::show) }
        light.layout(0, 0, w, h)
        light.translationY = scrollY.toFloat()
        val wide = w >= h * 1.2f
        val high = if (wide) h * 0.94f else minOf(h * 0.83f, w * 0.95f)
        val size = LitPage.Light(width = minOf(w / dp * if (wide) 0.26f else 0.32f, 280f), wide = w / dp * if (wide) 1.42f else 1.6f, high = high / dp, under = UNDER_DP)
        light.lamp(LitPage.wash(size, colors, dp), w / 2f, h - FOOT_DP * dp, size.width * dp)
        if (laid) return
        laid = true
        light.level(pinLevel(typed.length))
        light.turn(0, typed.isNotEmpty(), animate = false)
    }

    override fun shouldDelayChildPressedState() = false

    // ------------------------------------------------------------------ pieces

    /** [plain] as a button: lighter under a finger, and with a ring for a keyboard or a remote. */
    private fun ringed(plain: GradientDrawable) = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_pressed), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(PRESSED) })
        addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(QUIET); setStroke(px(2f), Glass.TX) })
        addState(intArrayOf(), plain)
    }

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
            fun oval(color: Int, edge: Int = if (primary) Color.TRANSPARENT else EDGE, wide: Float = 1f) = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                if (edge != Color.TRANSPARENT) setStroke(px(wide).coerceAtLeast(1), edge)
            }
            background = StateListDrawable().apply {
                // Off, the white one is a key like the others. Each darkens the light behind it, so its digit stands out.
                addState(intArrayOf(-android.R.attr.state_enabled), oval(SHADE, EDGE))
                addState(intArrayOf(android.R.attr.state_pressed), oval(if (primary) Glass.MU else PRESSED))
                // Reached with a keyboard or a remote.
                addState(intArrayOf(android.R.attr.state_focused), if (primary) oval(Glass.PRIMARY, Glass.SKY, 3f) else oval(SHADE, Glass.TX, 2f))
                addState(intArrayOf(), oval(if (primary) Glass.PRIMARY else SHADE))
            }
        }

        /** With large text a digit stays inside its key; at normal text size it is 27 sp in every key. */
        fun fitDigit(keyPx: Int) {
            if (glyph != null) return
            val want = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 27f, resources.displayMetrics)
            val target = if (resources.configuration.fontScale > 1f) minOf(want, keyPx * 0.62f).coerceAtLeast(1f) else want
            if (textSize == target) return
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, target)
            typeface = Inter.typeface(context, Inter.LIGHT, target / dp)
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

        /** From one dot to the next: closer where the longest PIN wouldn't fit. */
        private var step = 0f

        // Room for the longest PIN, so nothing around it moves.
        override fun onMeasure(w: Int, h: Int) {
            val most = PinLock.LENGTH.last - 1
            step = minOf(px(STEP).toFloat(), (MeasureSpec.getSize(w) - px(SIZE)) / most.toFloat())
            setMeasuredDimension((step * most).toInt() + px(SIZE), px(SIZE))
        }

        override fun onDraw(c: Canvas) {
            val shown = maxOf(count, length.first)
            val r = px(SIZE) / 2f
            val left = if (wide) r else (width - (shown - 1) * step) / 2
            repeat(shown) { i ->
                val on = i < count
                paint.color = if (on) Glass.TX else TRACK
                c.drawCircle(left + i * step, r, r, paint)
            }
        }
    }

    private companion object {
        const val KEY_DP = 76f
        /** A finger needs this much, also on the smallest square. */
        const val LEAST_KEY_DP = 48f
        /** In a low window at normal text size they may be this small before the pad scrolls: better a little smaller and all there. */
        const val LOW_KEY_DP = 40f
        /** The words and the keys of a wide screen together, and the words alone. */
        const val SPAN_DP = 820f
        const val TEXT_DP = 370f
        const val BIG = 42f
        /** The button that turns the PIN off: [Glass.ghost]'s own. */
        const val OFF = Glass.BUTTON_SP
        const val TARGET_DP = 64f
        /** The lamp above the foot of the glass. */
        const val FOOT_DP = 16f
        /** Its light goes on under it, past the glass's own edge. */
        const val UNDER_DP = 56f
        const val LEAST = 11f
        /** Where an address goes on in the next line, if it's wider than the words are: after a dot or a colon. */
        val IN_ADDRESS = Regex("(?<=\\S[.:])(?=\\S)")
        /** On a square screen: the round way back, the least air between two things, and the line's size. */
        const val BACK_DP = 48f
        const val AIR_DP = 12f
        /** Between the name and a button beside it. */
        const val BESIDE_DP = 20f
        /** From the top of the way back down to the line under the name. */
        const val LINE_DP = 57f
        const val WORDS = 14.5f
        val QUIET = Color.rgb(29, 30, 35)
        const val CLIMB_MS = 350L
        const val STEP = 24f
        const val SIZE = 12f
        /** Over the light: a key's own dark, its edge, and what a finger lights up. */
        val SHADE = Color.argb(128, 10, 11, 15)
        val EDGE = Color.argb(36, 255, 255, 255)
        val PRESSED = Color.argb(51, 255, 255, 255)
        val TRACK = Color.argb(43, 255, 255, 255)

        val DELETE = Path().apply {
            moveTo(9f, 5.5f); lineTo(20.5f, 5.5f); lineTo(20.5f, 18.5f); lineTo(9f, 18.5f); lineTo(3.5f, 12f); close()
            moveTo(12f, 9.5f); lineTo(17f, 14.5f); moveTo(17f, 9.5f); lineTo(12f, 14.5f)
        }
        val BACK = Path().apply { moveTo(14.5f, 6f); lineTo(8.5f, 12f); lineTo(14.5f, 18f) }
        val CHECK = Path().apply { moveTo(5f, 12.5f); lineTo(10f, 17.5f); lineTo(19.5f, 7f) }
    }
}

/** How high the PIN's lamp stands with [digits] typed: the same step for each, and never at the top. */
internal fun pinLevel(digits: Int) = 0.12f + digits * 0.065f
