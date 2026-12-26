/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.relays

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.LinearLayout
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.LocalRelay
import dev.glassworks.setup.LoadingOverlay
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import dev.glassworks.ui.StackView

private val T = Catalog("panel")

/** What the strip above the relays says about Home Assistant ([text]), and the one button beside it. */
class OfflineStatus(val text: String, val action: Action? = null) {
    /**
     * [aside]: the button uncovers what is under the relays (the dashboard, setup's Wi-Fi step) instead of running
     * something. A small button then brings the relays back.
     */
    class Action(val label: String, val aside: Boolean = false, val run: () -> Unit = {})
}

/**
 * The panel's relays while Home Assistant is unreachable (#3524), over the whole screen: a strip that says what the
 * panel is waiting for, and a card per relay. The whole card is the switch, so a light needs one tap and no aim.
 *
 * It lies under the panes' layers, so a timer, a call or the voice assistant still shows over it, except over setup's
 * Wi-Fi step, which covers those as well. Main thread.
 */
class OfflineRelayScreen(
    context: Context,
    private val clock: () -> Long,
    private val status: () -> OfflineStatus,
    /** Switches a relay, and says whether the pane took it (false when it threw) on the main thread. */
    private val onSwitch: (LocalRelay, Boolean, done: (Boolean) -> Unit) -> Unit,
) : FrameLayout(context) {
    private val g = Glass(context)
    private fun px(v: Float) = g.px(v)

    private var relays: List<LocalRelay> = emptyList()
    private var cards: List<Card> = emptyList()
    private var action: OfflineStatus.Action? = null

    // ------------------------------------------------------------------ the strip

    private val word = g.text(18f, Glass.TX, Inter.LIGHT).apply { text = LoadingOverlay.WORDMARK; setSingleLine(); letterSpacing = -0.02f }
    private val statusText = g.text(14f, Glass.TX, Inter.MEDIUM).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
    private val pill = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        background = g.surface(999f)
        setPadding(px(14f), px(10f), px(16f), px(10f))
        addView(g.dot(Glass.ROSE), LinearLayout.LayoutParams(px(8f), px(8f)).apply { marginEnd = px(10f) })
        addView(statusText, LinearLayout.LayoutParams(-2, -2))
    }
    private val badge = g.text(11f, Glass.SKY, Inter.MEDIUM).apply { letterSpacing = 0.1f; setSingleLine(); isAllCaps = true } // in this order: a single line drops the capitals
    private val button = g.text(15f, Glass.TX, Inter.MEDIUM).apply {
        gravity = Gravity.CENTER
        setSingleLine()
        minHeight = px(TOUCH_DP)
        minWidth = px(88f)
        setPadding(px(18f), 0, px(18f), 0)
        background = pressable(g.surface(999f, Glass.S2), 999f)
        isClickable = true
        isFocusable = true
        setOnClickListener { act() }
    }
    private val strip = LinearLayout(context).apply {
        gravity = Gravity.CENTER_VERTICAL
        addView(StackView(context).apply { looks = listOf(StackView.Look.PROBLEM, StackView.Look.OUTLINE, StackView.Look.OUTLINE) },
            LinearLayout.LayoutParams(px(30f), px(30f)))
        addView(word, LinearLayout.LayoutParams(-2, -2).apply { marginStart = px(8f) })
        // The pill takes what the rest leaves, and shortens in a language with longer words.
        addView(FrameLayout(context).apply { addView(pill, LayoutParams(-2, -2, Gravity.CENTER)) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = px(12f); marginEnd = px(12f) })
        addView(badge)
        addView(button, LinearLayout.LayoutParams(-2, px(TOUCH_DP)).apply { marginStart = px(12f) })
    }

    private val deck = LinearLayout(context)
    private val content = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Glass.BG)
        isClickable = true // nothing under it takes a touch
        setPadding(px(16f), px(12f), px(16f), px(16f))
        addView(strip, LinearLayout.LayoutParams(-1, px(TOUCH_DP)))
        addView(deck, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = px(12f) })
    }

    /** Brings the relays back once they stepped aside. */
    private val comeBack = FrameLayout(context).apply {
        background = pressable(g.surface(999f, CARD), 999f)
        addView(RelayIcon(context).apply { color = Glass.TX }, LayoutParams(px(24f), px(24f), Gravity.CENTER))
        isClickable = true
        isFocusable = true
        setOnClickListener { stepAside(false) }
    }

    init {
        outlineProvider = null // a full-screen layer: no shadow
        addView(content, LayoutParams(-1, -1))
        addView(comeBack, LayoutParams(px(56f), px(56f), Gravity.END or Gravity.CENTER_VERTICAL).apply { marginEnd = px(12f) })
        comeBack.visibility = GONE
        visibility = GONE
    }

    // ------------------------------------------------------------------ the screen's shape

    private var narrow = false
    private var upright = false

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val narrow = w < px(NARROW_DP)
        val upright = h > w * 1.1f
        if (narrow != this.narrow || upright != this.upright) {
            this.narrow = narrow
            this.upright = upright
            word.visibility = if (narrow) GONE else VISIBLE
            badge.visibility = if (narrow) GONE else VISIBLE
            statusText.isSingleLine = !narrow // the countdown goes under the reason
            statusText.maxLines = if (narrow) 2 else 1
            statusText.textSize = if (narrow) 13f else 14f
            pill.setPadding(px(14f), px(if (narrow) 6f else 10f), px(16f), px(if (narrow) 6f else 10f))
            arrange()
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    /** Columns on a landscape or square screen, rows on an upright one. */
    private fun arrange() {
        deck.orientation = if (upright) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        cards.forEachIndexed { i, c ->
            c.view.layoutParams = (if (upright) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f)).apply {
                if (i > 0) { if (upright) topMargin = px(12f) else marginStart = px(12f) }
            }
        }
    }

    // ------------------------------------------------------------------ coming and going

    /** The relays cover the screen. */
    val covers: Boolean get() = visibility == VISIBLE && !leaving && content.visibility == VISIBLE

    private var leaving = false
    private var aside = false

    /**
     * Shows [relays] while [due]. It waits to go until a finger has lifted and a relay just tapped has answered.
     * [overSetup]: over setup's Wi-Fi step, on a panel that lost its network.
     */
    fun show(due: Boolean, relays: List<LocalRelay>, overSetup: Boolean = false) {
        val same = relays.map { it.number } == this.relays.map { it.number }
        this.relays = relays
        elevation = (if (overSetup) OVER_SETUP_DP else LAYER_DP) * g.dp
        if (relays.isEmpty()) { gone(); return }
        if (!due) { leave(); return }
        if (!same || cards.isEmpty()) fill()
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
        deck.removeAllViews()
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

    /** Back uncovers what is under the relays when there is something to see; otherwise it does nothing. True while they show. */
    fun back(): Boolean {
        if (!covers) return false
        if (action?.aside == true) stepAside(true)
        return true
    }

    /** The relays first again, for a screen that slept. */
    fun front() = stepAside(false)

    /** Uncovers what is under the relays when there is something to see (Wi-Fi setup opened from Settings). */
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
    }

    // ------------------------------------------------------------------ what it says

    private fun update() {
        val s = status()
        action = s.action
        if (aside && s.action?.aside != true) stepAside(false) // nothing left to see under it
        if (statusText.text.toString() != s.text) statusText.text = s.text
        badge.text = T("panel.relays.badge")
        // Its place stays while there is nothing to press, so the strip doesn't jump on every retry.
        s.action?.let { if (button.text.toString() != it.label) button.text = it.label }
        button.visibility = if (s.action != null) VISIBLE else if (button.text.isEmpty()) GONE else INVISIBLE
        comeBack.contentDescription = if (relays.size == 1) T("panel.relays.one") else T("panel.relays.title")
        refresh()
    }

    /** Each card as its relay reads now. */
    fun refresh() = cards.forEach { it.bind() }

    private fun fill() {
        deck.removeAllViews()
        cards = relays.map { Card(it.number) }
        cards.forEach { deck.addView(it.view) }
        arrange()
    }

    /** Relay [number] of the pane that runs now: a restarted panel has a new one under the same card. */
    private fun relay(number: Int) = relays.firstOrNull { it.number == number }

    private fun nameOf(number: Int) =
        relay(number)?.name?.invoke() ?: if (relays.size == 1) T("panel.relays.one") else T("panel.relays.relay", "n" to number.toString())

    /**
     * Its name. When two relays go by the same one, every card has its number in front: they switch different things,
     * and a number on those two alone could make the name of a third ("1 · Lamp").
     */
    private fun titleOf(number: Int): String {
        val names = relays.map { nameOf(it.number).lowercase() }
        return if (names.toSet().size < names.size) "$number · ${nameOf(number)}" else nameOf(number)
    }

    private inner class Card(val number: Int) {
        /** The last tap: what it asked for, and when. The card shows it for [SETTLE_MS], while the relay answers. */
        private var wanted: Boolean? = null
        private var tappedAt = 0L
        /** What a tap asked for that the relay didn't do. */
        private var missed: Boolean? = null
        private var on: Boolean? = null

        val busy: Boolean get() = view.isPressed || wanted != null

        private val icon = RelayIcon(context)
        private val name = g.text(20f, Glass.MU, Inter.MEDIUM).apply { setSingleLine(); ellipsize = TextUtils.TruncateAt.END }
        private val state = g.text(56f, Glass.TX, Inter.MEDIUM).apply { setSingleLine(); isAllCaps = true; letterSpacing = -0.02f }
        private val hint = g.text(15f, Glass.TX, Inter.MEDIUM).apply { gravity = Gravity.CENTER; maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(px(10f), 0, px(10f), 0) }

        val view = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(20f), px(20f), px(20f), px(16f))
            addView(icon, LinearLayout.LayoutParams(px(40f), px(40f)))
            addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
            addView(name)
            addView(state, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4f) })
            addView(View(context), LinearLayout.LayoutParams(1, 0, 1f))
            addView(hint, LinearLayout.LayoutParams(-1, px(56f)))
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
            val now = listOf(on, missed, title, says, tip)
            if (now == drawn) return
            drawn = now
            val lit = on == true
            val ink = if (lit) Glass.BG else Glass.TX
            val failed = missed != null
            name.text = title
            name.setTextColor(if (lit) ink else Glass.MU)
            state.text = says
            state.setTextColor(ink)
            icon.on = lit
            icon.color = ink
            hint.text = tip
            val caps = on != null && !failed // reading isAllCaps needs API 28
            hint.isAllCaps = caps
            hint.letterSpacing = if (caps) 0.06f else 0f
            hint.setTextColor(if (failed) Glass.BG else ink)
            hint.background = GradientDrawable().apply {
                cornerRadius = px(20f).toFloat()
                setColor(when { failed -> Glass.ROSE; lit -> Color.argb(36, 0, 0, 0); else -> Glass.S2 })
            }
            view.background = pressable(card(lit), CARD_RADIUS_DP)
            view.isEnabled = on != null
            view.alpha = if (on != null) 1f else 0.5f
            view.contentDescription = if (on == null) "$title, $tip" else "$title, $says, $tip"
        }
    }

    private fun card(lit: Boolean) = GradientDrawable(GradientDrawable.Orientation.TL_BR,
        if (lit) intArrayOf(Glass.SKY, Glass.VIOLET) else intArrayOf(CARD, CARD)).apply {
        cornerRadius = CARD_RADIUS_DP * g.dp
        if (!lit) setStroke(px(1f).coerceAtLeast(1), Glass.BD)
    }

    private fun pressable(face: GradientDrawable, radiusDp: Float) = RippleDrawable(
        ColorStateList.valueOf(Color.argb(60, 255, 255, 255)), face,
        GradientDrawable().apply { cornerRadius = radiusDp * g.dp; setColor(Color.WHITE) },
    )

    /** Lightning while [on], else a power sign: a ring open at the top, and its stroke. */
    private class RelayIcon(context: Context) : View(context) {
        var on = false
            set(v) { field = v; invalidate() }
        var color = Glass.TX
            set(v) { field = v; invalidate() }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val ring = RectF()
        private val bolt = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            paint.color = color
            if (on) {
                paint.style = Paint.Style.FILL
                bolt.rewind()
                BOLT.forEachIndexed { i, (x, y) -> if (i == 0) bolt.moveTo(x * w, y * h) else bolt.lineTo(x * w, y * h) }
                bolt.close()
                canvas.drawPath(bolt, paint)
                return
            }
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = w * 0.09f
            val inset = w * 0.12f
            ring.set(inset, inset * 1.4f, w - inset, h - inset * 0.6f)
            canvas.drawArc(ring, -50f, 280f, false, paint)
            canvas.drawLine(w / 2, inset * 0.6f, w / 2, h * 0.5f, paint)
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
        /** Below this width the strip has room for the state and its button only. */
        private const val NARROW_DP = 760f
        private const val CARD_RADIUS_DP = 28f
        private val CARD = Color.parseColor("#16171c")
        private val BOLT = listOf(0.58f to 0.04f, 0.18f to 0.56f, 0.46f to 0.56f, 0.40f to 0.96f, 0.82f to 0.40f, 0.54f to 0.40f)
    }
}
