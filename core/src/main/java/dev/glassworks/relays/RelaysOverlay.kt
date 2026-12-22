package dev.glassworks.relays

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import dev.glassworks.i18n.Catalog
import dev.glassworks.pane.LocalRelay
import dev.glassworks.ui.Glass
import dev.glassworks.ui.Inter
import kotlin.math.abs

private val T = Catalog("panel")

/**
 * The panel's relays while Home Assistant is unreachable (#3524): a tab on the right edge that pulls out a side panel
 * with a toggle per relay. A drag follows the finger, and a tap opens it too. The tab says "Relays" for [PEEK_MS] when
 * it comes, then rests as its icon. The right edge, since a swipe from the left opens Home Assistant's sidebar, the
 * audio tab has the bottom, and Android's own shade comes from the top.
 *
 * Only the tab takes touches while the panel is closed: the rest goes through to what is under it. Main thread.
 */
class RelaysOverlay(context: Context, private val clock: () -> Long, private val onSwitch: (LocalRelay, Boolean) -> Unit) : FrameLayout(context) {
    private val g = Glass(context)
    private fun px(v: Float) = g.px(v)

    private class Row(val number: Int, val view: View, val toggle: Glass.Toggle, val unknown: View) { var tappedAt: Long? = null }

    private var relays: List<LocalRelay> = emptyList()
    private var rows: List<Row> = emptyList()
    private var due = false

    /** Where the timers sit on this screen, or null: the tab keeps clear of them. */
    private var dock: RectF? = null

    private val scrim = View(context).apply {
        setBackgroundColor(Color.BLACK)
        setOnClickListener { close() }
    }
    private val list = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(px(24f), px(24f), px(24f), px(12f))
    }
    private val panel = ScrollView(context).apply {
        background = glass(28f)
        isFillViewport = true
        isClickable = true // a tap beside a toggle isn't a tap outside the panel
        addView(list, LayoutParams(-1, -2))
    }

    private val label = g.text(16f, Glass.TX, Inter.MEDIUM).apply { setSingleLine(); setPadding(px(8f), 0, px(8f), 0); visibility = GONE }
    /** What shows of the tab; [tab] around it is the larger area a finger can hit. */
    private val handle = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = glass(14f)
        setPadding(px(5f), 0, px(5f), 0)
        addView(PowerIcon(context), LinearLayout.LayoutParams(px(18f), px(18f)))
        addView(label)
    }
    private val tab = FrameLayout(context).apply {
        isClickable = true
        isFocusable = true
        addView(handle, LayoutParams(-2, px(TAB_H_DP), Gravity.RIGHT or Gravity.CENTER_VERTICAL))
        setOnClickListener { if (isOpen) close() else open() }
    }

    init {
        // Over the connecting screen, the dashboard, the panes' layers and setup's Wi-Fi step (20 dp), which covers a
        // panel that lost its Wi-Fi; under the settings menu (24 dp).
        elevation = 22 * g.dp
        addView(scrim, LayoutParams(-1, -1))
        addView(panel, LayoutParams(-1, -1, Gravity.RIGHT))
        addView(tab, LayoutParams(-2, px(TOUCH_H_DP), Gravity.RIGHT or Gravity.TOP))
        tab.minimumWidth = px(TOUCH_W_DP)
        visibility = GONE
    }

    /** Opaque night glass, square on the right where it meets the edge: it reads the same on a light dashboard and a dark one. */
    private fun glass(radiusDp: Float) = GradientDrawable().apply {
        val r = radiusDp * g.dp
        cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        setColor(CARD)
        setStroke(px(1f).coerceAtLeast(1), Color.argb(38, 255, 255, 255))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        panel.layoutParams.width = minOf(px(PANEL_DP), MeasureSpec.getSize(widthMeasureSpec) - px(TOUCH_W_DP + 16f))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        place()
    }

    // ------------------------------------------------------------------ open, closed and between

    /** Open, or on its way there. */
    var isOpen = false
        private set

    /** How far the panel is out, 0 to 1. */
    var out = 0f
        private set(v) { field = v.coerceIn(0f, 1f); place() }

    private var settling: ValueAnimator? = null

    private fun place() {
        val w = panel.width.toFloat()
        panel.translationX = (1f - out) * w
        tab.translationX = -out * w
        tab.translationY = tabTop(height, tab.height, px(TAB_H_DP), dock?.takeIf { it.right > width - px(TOUCH_W_DP) }, px(16f)).toFloat()
        scrim.alpha = out * SCRIM
        val shown = if (out > 0f) VISIBLE else INVISIBLE // laid out while hidden: a drag needs its width from the start
        panel.visibility = shown
        scrim.visibility = shown
    }

    private fun settle(open: Boolean, animate: Boolean = true) {
        isOpen = open
        settling?.cancel()
        if (!animate || width == 0) { out = if (open) 1f else 0f; settled(); return }
        settling = ValueAnimator.ofFloat(out, if (open) 1f else 0f).apply {
            duration = SETTLE_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { out = it.animatedValue as Float }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) settled() }
            })
            start()
        }
    }

    private fun settled() {
        if (!isOpen) { rows = emptyList(); list.removeAllViews() }
        sync()
    }

    private fun sync() { visibility = if (due || isOpen || out > 0f) VISIBLE else GONE }

    /**
     * The tab shows for [relays] while [due], clear of the timers at [dock]. A panel already open stays until it is
     * closed, so no toggle goes from under a finger. [quiet]: only the icon, since the name would cover the text of
     * setup's Wi-Fi step.
     */
    fun show(due: Boolean, relays: List<LocalRelay>, dock: RectF? = null, quiet: Boolean = false) {
        val same = relays.map { it.number } == this.relays.map { it.number }
        this.relays = relays
        if (dock != this.dock) { this.dock = dock; place() }
        if (relays.isEmpty()) close(animate = false)
        val came = due && relays.isNotEmpty() && !this.due
        this.due = due && relays.isNotEmpty()
        tab.contentDescription = title()
        if (rows.isNotEmpty()) { if (same) refresh() else fill() }
        if (quiet) { if (label.visibility != GONE) rest() } else if (came && !isOpen) peek()
        sync()
    }

    private fun title() = if (relays.size == 1) T("panel.relays.one") else T("panel.relays.title")

    fun open() {
        if (relays.isEmpty()) return
        rest()
        if (rows.isEmpty()) fill()
        settle(open = true)
        sync()
    }

    /** Closes the panel; false when it wasn't open. */
    fun close(animate: Boolean = true): Boolean {
        val was = isOpen
        if (was || out > 0f) settle(open = false, animate)
        return was
    }

    // ------------------------------------------------------------------ the tab

    private val hideLabel = Runnable {
        // Slides out by the label's width, then drops it: the icon ends where it rests.
        handle.animate().translationX(label.width.toFloat()).setDuration(300).withEndAction(::rest).start()
    }

    private fun peek() {
        rest()
        label.text = title()
        label.visibility = VISIBLE
        handle.translationX = px(120f).toFloat()
        handle.animate().translationX(0f).setDuration(300).start()
        postDelayed(hideLabel, PEEK_MS)
    }

    private fun rest() {
        removeCallbacks(hideLabel)
        handle.animate().cancel()
        handle.translationX = 0f
        label.visibility = GONE
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        settling?.cancel()
        rest()
    }

    // ------------------------------------------------------------------ the drag

    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var downOut = 0f
    private var watching = false
    private var dragging = false
    private var velocity: VelocityTracker? = null

    /** A sideways drag from the tab, or anywhere while the panel is out, moves the panel; a tap stays the child's. */
    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val x = e.x - tab.x
                val y = e.y - tab.y
                watching = relays.isNotEmpty() && (out > 0f || (x >= 0 && x < tab.width && y >= 0 && y < tab.height))
                dragging = false
                downX = e.x; downY = e.y
                velocity?.recycle()
                velocity = if (watching) VelocityTracker.obtain().also { it.addMovement(e) } else null
            }
            MotionEvent.ACTION_MOVE -> if (watching) {
                velocity?.addMovement(e)
                if (!dragging && abs(e.x - downX) > slop && abs(e.x - downX) > abs(e.y - downY)) {
                    dragging = true
                    settling?.cancel()
                    rest()
                    if (rows.isEmpty()) fill()
                    downX = e.x; downOut = out // from here, so the panel doesn't jump by the slop
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endWatch()
        }
        return dragging
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility") // the tab and the toggles are the clickable views
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!dragging) return false
        velocity?.addMovement(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> out = downOut + (downX - e.x) / panel.width.coerceAtLeast(1)
            MotionEvent.ACTION_UP -> {
                val v = velocity?.let { it.computeCurrentVelocity(1000); it.xVelocity } ?: 0f
                settle(open = if (abs(v) > FLING_DP * g.dp) v < 0 else out > 0.5f)
                endWatch()
            }
            MotionEvent.ACTION_CANCEL -> { settle(open = isOpen); endWatch() }
        }
        return true
    }

    private fun endWatch() {
        watching = false
        dragging = false
        velocity?.recycle()
        velocity = null
    }

    // ------------------------------------------------------------------ the panel

    private fun fill() {
        list.removeAllViews()
        list.addView(g.heading(24f).apply { text = title() })
        list.addView(g.text(15f, Glass.MU).apply { text = T("panel.relays.detail"); setLineSpacing(0f, 1.2f) },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(8f); bottomMargin = px(10f) })
        list.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f)) // the toggles level with the tab, where the finger is
        rows = relays.map { r -> row(r).also { list.addView(it.view, LinearLayout.LayoutParams(-1, -2)) } }
        list.addView(View(context), LinearLayout.LayoutParams(1, 0, 1f)) // Close at the bottom
        list.addView(g.plain(T("panel.close")).apply { setOnClickListener { close() } },
            LinearLayout.LayoutParams(-2, -2).apply { gravity = Gravity.RIGHT; topMargin = px(4f) })
        refresh()
    }

    /** Relay [number] of the pane that runs now: a restarted panel has a new one under an open panel. */
    private fun relay(number: Int) = relays.firstOrNull { it.number == number }

    private fun row(r: LocalRelay): Row {
        val name = if (relays.size == 1) T("panel.relays.one") else T("panel.relays.relay", "n" to r.number.toString())
        lateinit var row: Row
        val toggle = g.toggle(false) { on -> row.tappedAt = clock(); relay(r.number)?.let { onSwitch(it, on) } }
        val unknown = g.text(13.5f, Glass.FA).apply { text = T("panel.relays.unknown") }
        val view = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(60f)
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(g.text(18f, Glass.TX).apply { text = name })
                addView(unknown, LinearLayout.LayoutParams(-2, -2).apply { topMargin = px(4f) })
            }, LinearLayout.LayoutParams(0, -2, 1f))
            addView(toggle)
            setOnClickListener { if (toggle.isEnabled) toggle.performClick() } // the whole row, as a wall switch is a big target
        }
        row = Row(r.number, view, toggle, unknown)
        return row
    }

    /** Each toggle as its relay reads now. One just tapped keeps the tap for [SETTLE_MS]: a wall base confirms after a moment. */
    fun refresh() {
        for (r in rows) {
            val on = relay(r.number)?.on?.invoke()
            r.toggle.isEnabled = on != null
            r.toggle.alpha = if (on != null) 1f else 0.4f
            r.unknown.visibility = if (on == null) VISIBLE else GONE
            if (r.tappedAt?.let { clock() - it < SETTLE_MS } != true) r.toggle.checked = on == true
        }
    }

    /** A power sign: a ring open at the top, and its stroke. */
    private class PowerIcon(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeWidth = 2f * resources.displayMetrics.density
            color = Glass.TX
        }
        private val ring = RectF()

        override fun onDraw(canvas: Canvas) {
            val inset = paint.strokeWidth
            ring.set(inset, inset * 1.5f, width - inset, height - inset * 0.5f)
            canvas.drawArc(ring, -50f, 280f, false, paint)
            canvas.drawLine(width / 2f, inset / 2 + 1, width / 2f, height * 0.5f, paint)
        }
    }

    companion object {
        /** Longer than a wall base's confirming reads (500 ms and 2 s after the write). */
        const val SETTLE_MS = 3_000L
        /** How long the tab says its name when it comes. */
        const val PEEK_MS = 6_000L
        private const val SETTLE_ANIM_MS = 220L
        private const val PANEL_DP = 360f
        private const val TAB_H_DP = 76f
        private const val TOUCH_W_DP = 44f
        private const val TOUCH_H_DP = 108f
        private const val FLING_DP = 400f
        private const val SCRIM = 0.6f
        private val CARD = Color.parseColor("#16171c")

        /**
         * The touch area's top on a screen [height] tall: the middle of the edge, or beside the timers at [dock] (already
         * known to reach the edge) when the tab, [visible] tall in its [area], would come within [gap] of them.
         */
        fun tabTop(height: Int, area: Int, visible: Int, dock: RectF?, gap: Int): Int {
            val middle = (height - area) / 2
            if (dock == null) return middle
            val pad = (area - visible) / 2
            val top = middle + pad
            if (dock.bottom + gap <= top || dock.top - gap >= top + visible) return middle
            val above = (dock.top - gap - visible).toInt()
            val below = (dock.bottom + gap).toInt()
            val best = if (above >= height - (below + visible)) above else below
            return (best - pad).coerceIn(-pad, height - visible - pad)
        }
    }
}
