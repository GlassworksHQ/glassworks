/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.relays

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.brand.Tokens
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.LocalRelay
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.LampLight
import dev.glassworks.ui.StackView
import dev.glassworks.ui.Uplight

private val T = Catalog("panel")

/**
 * What the strip along the top says: since when the panel is offline, or a [problem] that waiting won't solve (Wi-Fi is
 * off); and the one button beside it.
 */
class OfflineStatus(val problem: String? = null, val action: Action? = null) {
    /**
     * [aside]: the button uncovers what is under the screen (the dashboard, setup's Wi-Fi step) instead of running
     * something. A small button then brings the screen back.
     */
    class Action(val label: String, val aside: Boolean = false, val run: () -> Unit = {})
}

/** The clock of the offline screen. Each is null while the panel can't know it ([ClockTrust]). */
class OfflineClock(val now: () -> Long?, val since: () -> Long?)

/**
 * The panel while Home Assistant is unreachable (#3524), over the whole screen: Uplight. Each of its relays is a lamp behind
 * the glass, and the whole column over it is the switch, so a light needs one tap and no aim. A panel without relays shows
 * the time over one lamp instead.
 *
 * It lies under the panes' layers, so a timer, a call or the voice assistant still shows over it, except over setup's
 * Wi-Fi step, which covers those as well. Main thread.
 */
class OfflineRelayScreen(
    context: Context,
    private val clock: () -> Long,
    private val status: () -> OfflineStatus,
    private val time: OfflineClock = OfflineClock({ null }, { null }),
    /** The lamps' colors: the theme's picked on the Appearance page. */
    private val lamps: () -> LampLight = { LampLight.GLASSWORKS },
    /** Opens the panel's settings, behind their PIN when there is one. */
    private val onSettings: () -> Unit = {},
    /** Switches a relay, and says whether the pane took it (false when it threw) on the main thread. */
    private val onSwitch: (LocalRelay, Boolean, done: (Boolean) -> Unit) -> Unit,
) : FrameLayout(context) {
    private val g = Glass(context)
    private fun px(v: Float) = g.px(v)

    private var relays: List<LocalRelay> = emptyList()
    private var cards: List<Card> = emptyList()
    private var action: OfflineStatus.Action? = null
    private var filled = false

    // ------------------------------------------------------------------ the strip

    private val mark = StackView(context).apply { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    private val timeText = g.text(31f, Glass.TX, DISPLAY).apply { setSingleLine(); letterSpacing = -0.03f; fontFeatureSettings = "tnum" }
    private val dateText = label()
    private val dot = Pulse(context)
    private val statusText = label().apply { ellipsize = TextUtils.TruncateAt.END }
    private val button = g.text(15f, Glass.TX, Inter.MEDIUM).apply {
        gravity = Gravity.CENTER
        setSingleLine()
        minHeight = px(TOUCH_DP)
        setPadding(px(18f), 0, px(18f), 0)
        background = pressable(g.surface(999f), 999f)
        isClickable = true
        isFocusable = true
        setOnClickListener { act() }
    }
    private val settings = Sliders(context).apply {
        background = pressable(g.surface(999f), 999f)
        contentDescription = T("panel.service.panel_settings")
        isClickable = true
        isFocusable = true
        setOnClickListener { onSettings() }
    }
    private val strip = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(mark, LinearLayout.LayoutParams(px(36f), px(36f)).apply { marginEnd = px(12f) })
        addView(timeText)
        addView(dateText)
        // The status takes what the rest leaves, and shortens in a language with longer words.
        addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            addView(dot, LinearLayout.LayoutParams(px(DOT_DP * 3), px(DOT_DP * 3)).apply { marginEnd = px(2f) })
            addView(statusText, LinearLayout.LayoutParams(-2, -2))
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12f) })
        addView(button, LinearLayout.LayoutParams(-2, px(TOUCH_DP)).apply { marginStart = px(14f) })
        addView(settings, LinearLayout.LayoutParams(px(TOUCH_DP), px(TOUCH_DP)).apply { marginStart = px(10f) })
    }

    /** Small spaced capitals, the brand's label. */
    private fun label() = g.text(LABEL_SP, Glass.MU, Inter.MEDIUM).apply { letterSpacing = 0.14f; setSingleLine(); isAllCaps = true } // in this order: a single line drops the capitals

    // ------------------------------------------------------------------ the glass

    private val light = Uplight(context)
    private val deck = LinearLayout(context)
    private val bigTime = g.text(1f, Glass.TX, DISPLAY).apply { setSingleLine(); gravity = Gravity.CENTER; letterSpacing = -0.05f; fontFeatureSettings = "tnum" }
    private val returns = g.text(RETURNS_SP, SOFT, Inter.REGULAR).apply { gravity = Gravity.CENTER; text = T("panel.offline.returns") }
    private val clockFace = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setPadding(px(24f), 0, px(24f), 0)
        addView(bigTime, LinearLayout.LayoutParams(-1, -2))
        addView(returns, LinearLayout.LayoutParams(-1, -2))
    }
    private val content = FrameLayout(context).apply {
        setBackgroundColor(Glass.BG)
        isClickable = true // nothing under it takes a touch
        addView(light, LayoutParams(-1, -1))
        addView(deck, LayoutParams(-1, -1).apply { topMargin = px(HEADER_DP) })
        addView(clockFace, LayoutParams(-1, -1).apply { topMargin = px(HEADER_DP) })
        addView(strip, LayoutParams(-1, px(HEADER_DP)))
    }

    /** Brings the screen back once it stepped aside. */
    private val comeBack = Power(context).apply {
        background = pressable(g.surface(999f, CARD), 999f)
        isClickable = true
        isFocusable = true
        setOnClickListener { stepAside(false) }
    }

    init {
        outlineProvider = null // a full-screen layer: no shadow
        light.cellsTop = px(HEADER_DP)
        addView(content, LayoutParams(-1, -1))
        addView(comeBack, LayoutParams(px(56f), px(56f), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = px(12f) })
        comeBack.visibility = GONE
        visibility = GONE
    }

    // ------------------------------------------------------------------ the screen's shape

    private var narrow: Boolean? = null
    private var upright = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val narrow = w < px(NARROW_DP)
        val upright = h > w * 1.1f
        if (narrow != this.narrow || upright != this.upright) {
            this.narrow = narrow
            this.upright = upright
            strip.setPadding(px(if (narrow) 20f else SIDE_DP), 0, px(if (narrow) 14f else 21f), 0)
            statusText.textSize = if (narrow) 11f else LABEL_SP
            statusText.letterSpacing = if (narrow) 0.08f else 0.14f
            arrange()
        }
        mark.visibility = if (narrow) GONE else VISIBLE
        dateText.visibility = if (relays.isEmpty() && !narrow) VISIBLE else GONE
        fit(w, h)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Columns on a landscape or square screen, rows on an upright one. */
    private fun arrange() {
        deck.orientation = if (upright) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        cards.forEach { it.view.layoutParams = if (upright) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f) }
        place()
    }

    private fun place() = light.lamps(if (relays.isEmpty()) listOf(true) else cards.map { it.lit }, stacked = upright && relays.isNotEmpty())

    /** The relays' names all in one size, the largest the longest of them has room for; the time as large as the glass takes. */
    private fun fit(w: Int, h: Int) {
        if (relays.isEmpty()) {
            fitReturns(w - px(48f))
            val size = minOf(h * 0.42f, (w - px(48f)) / 2.55f)
            if (bigTime.textSize != size) {
                bigTime.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
                bigTime.typeface = Inter.typeface(context, DISPLAY, 32f)
                // Digits leave the foot of their line empty: the text comes closer.
                (returns.layoutParams as LinearLayout.LayoutParams).topMargin = -(size * 0.13f).toInt()
            }
            // The digits themselves stand in the middle of the glass, not their line.
            bigTime.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            bigTime.paint.getTextBounds("0", 0, 1, digit)
            val top = (h / 2f - digit.exactCenterY()).toInt() - bigTime.baseline - px(HEADER_DP)
            val place = bigTime.layoutParams as LinearLayout.LayoutParams
            if (place.topMargin != top) { place.topMargin = top; bigTime.requestLayout() }
            return
        }
        if (cards.isEmpty()) return
        val side = px(if (narrow == true) 20f else SIDE_DP)
        val room = (if (upright) w else w / cards.size) - side - px(16f)
        val size = NAME_SP.firstOrNull { sp -> cards.all { it.fits(sp, room) } } ?: NAME_SP.last()
        val top = if (upright) px(18f) else ((h - px(HEADER_DP)) * 0.12f).toInt()
        cards.forEach { it.shape(size, side, top) }
    }

    private val digit = Rect()

    /** The light stays low enough for the text under the time to read on it (OfflineClockContrastTest). */
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val text = returns.layout
        light.over = if (relays.isNotEmpty() || text == null) null else {
            val lines = 0 until text.lineCount
            val x = (clockFace.left + returns.left + returns.totalPaddingLeft).toFloat()
            val y = (clockFace.top + returns.top + returns.totalPaddingTop).toFloat()
            Uplight.Over(x + lines.minOf { text.getLineLeft(it) }, x + lines.maxOf { text.getLineRight(it) }, y + text.height, SOFT)
        }
    }

    /** The line under the time a little smaller where it has no [room] on one line: a second one would lie in the bright light. */
    private fun fitReturns(room: Int) {
        val full = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, RETURNS_SP, resources.displayMetrics)
        val long = android.text.TextPaint(returns.paint).apply { textSize = full }.measureText(returns.text.toString())
        val size = full * (room * 0.99f / long).coerceIn(RETURNS_LEAST, 1f)
        if (returns.textSize != size) returns.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
    }

    // ------------------------------------------------------------------ coming and going

    /** The screen covers the panel. */
    val covers: Boolean get() = visibility == VISIBLE && !leaving && content.visibility == VISIBLE

    /** Relays, not only the time. */
    val hasRelays: Boolean get() = relays.isNotEmpty()

    private var leaving = false
    private var aside = false

    /**
     * Shows [relays], or without any the time, while [due]. It waits to go until a finger has lifted and a relay just
     * tapped has answered. [overSetup]: over setup's Wi-Fi step, on a panel that lost its network.
     */
    fun show(due: Boolean, relays: List<LocalRelay>, overSetup: Boolean = false) {
        val same = filled && relays.map { it.number } == this.relays.map { it.number }
        val had = this.relays.isNotEmpty()
        this.relays = relays
        elevation = (if (overSetup) OVER_SETUP_DP else LAYER_DP) * g.dp
        if (!due) { if (had && relays.isEmpty()) gone() else leave(); return }
        if (!same) fill()
        if (visibility != VISIBLE || leaving) {
            leaving = false
            if (visibility != VISIBLE) alpha = 0f
            visibility = VISIBLE
            animate().cancel()
            animate().alpha(1f).setDuration(FADE_MS).start()
        }
        update()
        removeCallbacks(everySecond)
        postDelayed(everySecond, 1_000)
    }

    private fun leave() {
        if (visibility != VISIBLE || leaving) return
        refresh()
        if (cards.any { it.busy }) return // asked again on the next tick
        leaving = true
        removeCallbacks(everySecond)
        animate().cancel()
        animate().alpha(0f).setDuration(FADE_MS).withEndAction { if (leaving) gone() }.start()
    }

    private fun gone() {
        leaving = false
        removeCallbacks(everySecond)
        animate().cancel()
        visibility = GONE
        stepAside(false)
        cards = emptyList()
        filled = false
        deck.removeAllViews()
        move()
        light.release()
    }

    /** The screen is lit. Dark, nothing on it moves, so an outage overnight costs nothing. */
    fun awake(on: Boolean) {
        if (awake == on) return
        awake = on
        move()
        if (on) light.retry()
    }

    private var awake = true

    /** What may move while the panel is offline, each for a second or two at a time: the status dot, and the light under the time. */
    private fun move() {
        val moves = filled && awake && !aside
        dot.beating = moves
        light.drifting = moves && relays.isEmpty()
    }

    /** On its way out it takes no more taps, and lets none through to a dashboard that isn't in view yet. */
    override fun dispatchTouchEvent(e: MotionEvent): Boolean = if (leaving) true else super.dispatchTouchEvent(e)

    private val everySecond = object : Runnable {
        override fun run() {
            update()
            postDelayed(this, 1_000)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(everySecond)
        animate().cancel()
    }

    /** Back uncovers what is under the screen when there is something to see; otherwise it does nothing. True while it shows. */
    fun back(): Boolean {
        if (!covers) return false
        if (action?.aside == true) stepAside(true)
        return true
    }

    /** The screen first again, for one that slept. */
    fun front() = stepAside(false)

    /** Uncovers what is under the screen when there is something to see (Wi-Fi setup opened from Settings). */
    fun stepAside() {
        update()
        if (action?.aside == true) stepAside(true)
    }

    private fun act() {
        val a = action ?: return
        if (a.aside) stepAside(true) else { a.run(); update() }
    }

    private fun stepAside(to: Boolean) {
        aside = to
        content.visibility = if (to) GONE else VISIBLE
        comeBack.visibility = if (to) VISIBLE else GONE
        move()
    }

    // ------------------------------------------------------------------ what it says

    private fun update() {
        light.color = lamps()
        val s = status()
        action = s.action
        if (aside && s.action?.aside != true) stepAside(false) // nothing left to see under it
        tell(s.problem)
        // Its place stays while there is nothing to press, so the strip doesn't jump on every retry.
        s.action?.let { if (button.text.toString() != it.label) button.text = it.label }
        button.visibility = if (s.action != null) VISIBLE else if (button.text.isEmpty()) GONE else INVISIBLE
        comeBack.contentDescription = when (relays.size) { 0 -> T("panel.offline.now"); 1 -> T("panel.relays.one"); else -> T("panel.relays.title") }
        refresh()
    }

    private fun tell(problem: String?) {
        val now = time.now()
        val since = if (now == null) null else time.since()
        statusText.put(problem ?: if (now != null && since != null) T("panel.offline.since", "time" to OfflineTime.since(context, since, now)) else T("panel.offline.now"))
        dot.color = if (problem != null) Glass.ROSE else Glass.AMBER
        val face = now?.let { OfflineTime.clock(context, it) }.orEmpty()
        timeText.put(if (relays.isEmpty()) "" else face)
        val big = if (relays.isEmpty()) face else ""
        if (big.isNotEmpty() && bigTime.text.isNotEmpty() && bigTime.text.toString() != big) light.glide() // with the minute
        bigTime.put(big)
        dateText.put(if (relays.isEmpty() && now != null) OfflineTime.date(now) else "")
    }

    private fun TextView.put(s: String) { if (text.toString() != s) text = s }

    /** Each column as its relay reads now. */
    fun refresh() = cards.forEach { it.bind() }

    private fun fill() {
        deck.removeAllViews()
        cards = relays.mapIndexed { i, r -> Card(i, r.number) }
        cards.forEach { it.bind(); deck.addView(it.view) }
        filled = true
        deck.visibility = if (relays.isEmpty()) GONE else VISIBLE
        clockFace.visibility = if (relays.isEmpty()) VISIBLE else GONE
        move()
        arrange()
        requestLayout()
    }

    /** Relay [number] of the pane that runs now: a restarted panel has a new one under the same column. */
    private fun relay(number: Int) = relays.firstOrNull { it.number == number }

    private fun nameOf(number: Int) =
        relay(number)?.name?.invoke() ?: if (relays.size == 1) T("panel.relays.one") else T("panel.relays.relay", "n" to number.toString())

    /**
     * Its name. When two relays go by the same one, every column has its number in front: they switch different things,
     * and a number on those two alone could make the name of a third ("1 · Lamp").
     */
    private fun titleOf(number: Int): String {
        val names = relays.map { nameOf(it.number).lowercase() }
        return if (names.toSet().size < names.size) "$number · ${nameOf(number)}" else nameOf(number)
    }

    private inner class Card(private val index: Int, val number: Int) {
        /** The last tap: what it asked for, and when. The column shows it for [SETTLE_MS], while the relay answers. */
        private var wanted: Boolean? = null
        private var tappedAt = 0L
        /** What a tap asked for that the relay didn't do. */
        private var missed: Boolean? = null
        private var on: Boolean? = null

        val busy: Boolean get() = view.isPressed || wanted != null
        val lit: Boolean get() = on == true

        private val state = label()
        private val name = g.text(NAME_SP[0], Glass.MU, DISPLAY).apply { letterSpacing = -0.03f; ellipsize = TextUtils.TruncateAt.END }
        /** Only when there is something to say: a tap that did nothing, a relay that can't be read. */
        private val note = g.text(16f, Glass.MU, Inter.MEDIUM).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; visibility = GONE }

        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = RippleDrawable(ColorStateList.valueOf(Color.argb(22, 255, 255, 255)), null,
                GradientDrawable().apply { cornerRadius = Tokens.R_TILE * g.dp; setColor(Color.WHITE) })
            addView(state)
            addView(name, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14f) })
            addView(note, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(12f) })
            isClickable = true
            isFocusable = true
            setOnClickListener { tap() }
            accessibilityDelegate = object : AccessibilityDelegate() {
                @Suppress("DEPRECATION") // isChecked: a Boolean until API 36
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = "android.widget.Switch"
                    info.isCheckable = true
                    info.isChecked = on == true
                }
            }
        }

        private var size = 0f

        /** Whether the name goes in [room] px at [sp]: on one line while that is large, on two below. */
        fun fits(sp: Float, room: Int): Boolean {
            val paint = android.text.TextPaint(name.paint).apply {
                textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, sp, resources.displayMetrics)
                typeface = Inter.typeface(context, DISPLAY, sp)
            }
            val title = name.text.toString()
            if (paint.measureText(title) <= room) return true
            return sp <= TWO_LINES_SP && paint.measureText(title) <= room * 1.7f && title.split(' ').all { paint.measureText(it) <= room }
        }

        fun shape(sp: Float, side: Int, top: Int) {
            // One alone stands in the middle, over its lamp.
            val alone = cards.size == 1
            view.setPadding(side, top, if (alone) side else px(16f), 0)
            val gravity = if (alone) Gravity.CENTER_HORIZONTAL else Gravity.START // a LinearLayout's can't be read back on Android 6
            view.gravity = gravity
            state.gravity = gravity
            name.gravity = gravity
            note.gravity = gravity
            if (sp == size) return
            size = sp
            name.textSize = sp
            name.typeface = Inter.typeface(context, DISPLAY, sp)
            name.maxLines = if (sp <= TWO_LINES_SP) 2 else 1
        }

        private fun tap() {
            val relay = relay(number) ?: return
            val to = !(on ?: return)
            val at = clock()
            wanted = to
            tappedAt = at
            missed = null
            bind()
            onSwitch(relay, to) { took ->
                if (!took && wanted == to && tappedAt == at) { wanted = null; missed = to }
                bind()
            }
        }

        fun bind() {
            val reads = relay(number)?.on?.invoke()
            wanted?.let { if (clock() - tappedAt >= SETTLE_MS) { wanted = null; missed = it } }
            if (reads == null || reads == missed) missed = null
            on = if (reads == null) null else wanted ?: reads
            draw()
        }

        private var drawn: List<Any?>? = null

        private fun draw() {
            val title = titleOf(number)
            val says = when (on) { true -> T("panel.relays.on"); false -> T("panel.relays.off"); null -> "–" }
            val tip = when {
                on == null -> T("panel.relays.unknown")
                missed != null -> T("panel.relays.failed")
                on == true -> T("panel.relays.turn_off")
                else -> T("panel.relays.turn_on")
            }
            val now = listOf(on, missed, title, says, tip, light.color)
            if (now == drawn) return
            drawn = now
            val failed = missed != null
            name.put(title)
            name.setTextColor(if (lit) Glass.TX else Glass.MU)
            state.text = says
            state.setTextColor(if (lit) light.color.ink else Glass.MU)
            note.visibility = if (failed || on == null) VISIBLE else GONE
            note.text = tip
            note.setTextColor(if (failed) Glass.ROSE else Glass.MU)
            view.isEnabled = on != null
            name.alpha = if (on != null) 1f else 0.6f
            view.contentDescription = if (on == null) "$title, $tip" else "$title, $says, $tip"
            if (cards.getOrNull(index) === this) light.turn(index, lit, animate = awake) // an answer can come after its column went
        }
    }

    private fun pressable(face: GradientDrawable, radiusDp: Float) = RippleDrawable(
        ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), face,
        GradientDrawable().apply { cornerRadius = radiusDp * g.dp; setColor(Color.WHITE) },
    )

    /** A drawing of the brand's: a 1.6 line on a grid of 24, [sizeDp] large in the middle of its button. */
    private abstract class Drawing(context: Context, private val sizeDp: Float) : View(context) {
        protected val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Glass.TX
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 1.6f
        }

        override fun onDraw(canvas: Canvas) {
            val size = sizeDp * resources.displayMetrics.density
            canvas.save()
            canvas.translate((width - size) / 2, (height - size) / 2)
            canvas.scale(size / 24f, size / 24f)
            strokes(canvas)
            canvas.restore()
        }

        protected abstract fun strokes(c: Canvas)
    }

    private class Sliders(context: Context) : Drawing(context, 23f) {
        override fun strokes(c: Canvas) {
            c.drawLine(3f, 8f, 12f, 8f, paint)
            c.drawLine(18f, 8f, 21f, 8f, paint)
            c.drawCircle(15f, 8f, 3f, paint)
            c.drawLine(3f, 16f, 6f, 16f, paint)
            c.drawLine(12f, 16f, 21f, 16f, paint)
            c.drawCircle(9f, 16f, 3f, paint)
        }
    }

    /** A power sign: a ring open at the top, and its stroke. */
    private class Power(context: Context) : Drawing(context, 24f) {
        private val ring = RectF(4f, 5f, 20f, 21f)
        override fun strokes(c: Canvas) {
            c.drawArc(ring, -50f, 280f, false, paint)
            c.drawLine(12f, 3f, 12f, 11f, paint)
        }
    }

    companion object {
        /** Longer than a wall base's confirming reads (500 ms and 2 s after the write). */
        const val SETTLE_MS = 3_000L
        private const val FADE_MS = 220L
        /** Over the connecting screen and the dashboard; under a shard's layers (6 dp and up) and the panes' (10 dp and up). */
        private const val LAYER_DP = 5f
        /** Over setup's Wi-Fi step (20 dp), under the settings menu (24 dp). */
        private const val OVER_SETUP_DP = 22f
        private const val TOUCH_DP = 48f
        /** Below this width the strip has room for the time, the state and the buttons only. */
        private const val NARROW_DP = 760f
        private const val HEADER_DP = 84f
        private const val SIDE_DP = 32f
        private const val LABEL_SP = 14f
        private const val DOT_DP = Pulse.DOT_DP
        /** Inter 200: the brand's display weight. */
        private const val DISPLAY = 200
        private val NAME_SP = floatArrayOf(53f, 46f, 40f, 34f, 29f, 25f)
        private const val TWO_LINES_SP = 40f
        private const val RETURNS_SP = 20f
        /** The line under the time shrinks to this share of its size at most, then it wraps. */
        private const val RETURNS_LEAST = 0.7f
        private val CARD = Color.parseColor("#16171c")
        /** The line under the time: it lies on the light's soft upper part. */
        private val SOFT = Color.parseColor("#e4e4e7")
    }
}
