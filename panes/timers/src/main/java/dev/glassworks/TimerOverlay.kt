/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.os.Bundle
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.util.Size
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.glassworks.edge.EdgeLights
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.settings.ResetFiles
import dev.glassworks.theme.Themes
import dev.glassworks.timers.Anchor
import dev.glassworks.timers.BoardView
import dev.glassworks.timers.DockMath
import dev.glassworks.timers.DockState
import dev.glassworks.timers.Edge
import dev.glassworks.timers.EdgePillView
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.timers.TimerLook
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max

private val T = Catalog("timers")

/**
 * Voice timers on screen, in the panel's chosen theme:
 *
 * - Running timers sit as quiet opaque glass pills ([EdgePillView]) along the docked edge (top center by default) with
 *   a thin theme progress line, or as one glass board ([BoardView]) for 3+ timers. The last 10 seconds grow larger in
 *   the theme's own ink (no amber, no screen-edge glow).
 * - When a timer finishes, [TimerDoneView] rises on the shared full-screen stage in the theme's ground and light.
 *
 * Full screen, but only the timers take touches: a drag moves the group (snapping to one of eight spots, remembered),
 * a tap shows "Hide timers", and hidden timers tuck into a compact edge chip. The last 10 seconds bring hidden timers
 * back automatically. Under the voice overlay (elevation 12 dp < 16 dp). Its views are made with the first timer
 * ([build]): most starts have none. Main thread only.
 */
class TimerOverlay(context: Context) : FrameLayout(context), dev.glassworks.IdleInterruption, CoversScreen {
    /** A running timer stays over the screensaver, as a live badge does; a finished one ends it. */
    override val interruptsIdle: Boolean get() = doneShowing
    override val coversScreen: Boolean get() = doneShowing

    override fun takesTouchOverIdle(x: Float, y: Float): Boolean {
        if (!built || !isShown || !runCatching { touch() }.getOrDefault(true)) return false
        val at = IntArray(2)
        fun View.within(hit: (Float, Float) -> Boolean) = visibility == View.VISIBLE && run { getLocationInWindow(at); hit(x - at[0], y - at[1]) }
        return dock.within(dock::onBody) || listOf(chip, peek).any { v -> v.within { px, py -> px >= 0 && px < v.width && py >= 0 && py < v.height } }
    }

    private val dp = resources.displayMetrics.density
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    /** The spot the person picked. */
    private var home = Anchor.parse(prefs.getString(KEY_ANCHOR, null))

    /** What a half-screen view leaves of the screen ([beside]), or null: all of it. */
    private var free: RectF? = null

    /** Where the group is now: beside a half-screen view at the top center, whatever spot it has otherwise. */
    private val anchor: Anchor get() = if (free != null) Anchor.TOP else home
    private val areaW get() = free?.width() ?: width.toFloat()
    private val areaH get() = free?.height() ?: height.toFloat()
    private val state = DockState()
    private val ease = PathInterpolator(0.65f, 0f, 0.35f, 1f)

    private val guide by lazy(LazyThreadSafetyMode.NONE) { Guide(context) }
    private val dock by lazy(LazyThreadSafetyMode.NONE) { Dock(context) }
    private val chip by lazy(LazyThreadSafetyMode.NONE) { HideChip(context) }
    private val peek by lazy(LazyThreadSafetyMode.NONE) { Peek(context) }
    private val done by lazy(LazyThreadSafetyMode.NONE) { TimerDoneView(context) }
    private var built = false
    private val doneShowing get() = built && done.showing

    /** A notification's [view] is on the screen: a finished timer makes room for it, and comes back after it. */
    fun makeRoom(view: Boolean) {
        if (TimerBoard.view == view) return
        TimerBoard.setView(view)
        refresh()
    }

    /** The chip was tapped in this call: the board is out because somebody wants to see it. */
    private var openedInCall = false

    /** A whole board would lie over who's calling and over Answer on a small screen: in a call it waits in the chip at the edge. */
    private fun tucked(): Boolean {
        if (!TimerBoard.call) openedInCall = false
        return TimerBoard.call && !openedInCall && dock.board.visibility == View.VISIBLE
    }

    /**
     * A half-screen view came, went or moved: it leaves [area] free, null for none. The timers sit there meanwhile, above the
     * dashboard's still picture that the notifications draw in it. [over]: nothing else of theirs is up, which the timers
     * would then cover.
     */
    fun beside(area: Rect?, over: Boolean) {
        elevation = (if (area != null && over) OVER_VIEW_DP else LAYER_DP) * dp
        val next = area?.let(::RectF)
        if (next == free) return
        free = next
        if (!built || dock.dragging) return // dropping it puts it in its place
        showChip(false)
        val board = dock.board.visibility
        syncItems(listed(), emptySet())
        dock.requestLayout()
        // The notifications can tell of it from inside a layout pass, their own or this layer's: what is asked for there gets lost.
        dock.post { dock.requestLayout() }
        if (mode == DockState.Mode.COLLAPSED) {
            peekSettleAt = SystemClock.uptimeMillis() + 300
            dock.post { placePeek(animated = true) }
        }
        if (mode != DockState.Mode.EXPANDED || !placed) return // it's about to be put in its place for the first time
        move(reshaped = dock.board.visibility != board || mover != null && dock.alpha < 1f)
    }

    /** The group on its way to or from its place beside a half-screen view, or null. */
    private var mover: ValueAnimator? = null

    /** The group has been somewhere since it last appeared. */
    private var placed = false

    /**
     * It glides over. [reshaped], pills into the board or back, it can't: it's gone from where it was, and fades in there. Each
     * frame asks for the place anew, as the notifications can tell of a view before they know their own size, and again after.
     */
    private fun move(reshaped: Boolean) {
        stopMoving()
        if (!dev.glassworks.ui.Motion.animatorsOn(context)) {
            dock.post { place(animated = false) }
            return
        }
        val fromX = dock.x
        val fromY = dock.y
        if (reshaped) dock.alpha = 0f
        mover = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 260
            interpolator = ease
            addUpdateListener {
                val k = it.animatedValue as Float
                val to = slot()
                if (reshaped) {
                    dock.alpha = k
                    dock.x = to.x - dock.pad
                    dock.y = to.y - dock.pad
                } else {
                    dock.x = fromX + (to.x - dock.pad - fromX) * k
                    dock.y = fromY + (to.y - dock.pad - fromY) * k
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    if (mover !== animation) return
                    mover = null
                    place(animated = false)
                }
            })
            start()
        }
    }

    private fun stopMoving() {
        val running = mover
        mover = null
        running?.cancel()
        dock.animate().cancel()
        dock.alpha = 1f
    }

    /** What the dock lists: a finished timer that waits behind something else stays in it, at 0:00. */
    private fun listed(): List<TimerBoard.Shown> {
        val waiting = if (TimerBoard.waits) TimerBoard.done else emptyList()
        if (waiting.isEmpty()) return TimerBoard.timers
        val over = waiting.mapIndexed { i, d ->
            TimerBoard.Shown(d.id.ifEmpty { "done-$i" }, d.name, d.at, active = true, pausedLeft = 0, d.totalSeconds, over = true)
        }
        return over + TimerBoard.timers.filter { t -> over.none { it.id == t.id } }
    }

    /** Back dismisses the finished timers on screen. Running ones leave it to the page. */
    fun back(): Boolean = built && done.back()

    /** Where a notification's card lies, in this layer's px: a finished timer's name and Stop keep clear of it. */
    var card: RectF? = null
        set(v) {
            field = v
            if (built) done.card = v
        }

    /** The least room a finished timer on screen needs next to a card ([TimerDoneView.leastRoom]), or null while there is none. */
    var onDoneNeeds: ((Size?) -> Unit)? = null
    private var lastNeeds: Size? = null

    /** Once when the finished-timer stage opens, never for a countdown or another finish on the same stage. */
    var onDoneShown: (() -> Unit)? = null

    /** A touch screen: the board offers "Hide" and Timer Done offers "Stop". The Mirror has no touch. */
    var touch: () -> Boolean = { true }

    /** The overlays' theme now: the app's setting by default; a test gives its own. */
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }

    /**
     * Publishes the visible timer dock (or collapsed edge chip) rectangle in this view's coordinates whenever it moves,
     * resizes, hides, or clears (null when nothing sits on the dashboard), so other UI can keep clearance. "Hide timers"
     * is part of it while it is up.
     */
    var onDockBounds: ((RectF?) -> Unit)? = null

    /**
     * The shared edge layer ([EdgeLights]): timers publish their dock bounds (so the audio halo keeps clear of them)
     * and whether Timer Done is showing (so the audio halo closes its sheet). Timers no longer claim edge light.
     */
    var edgeLights: EdgeLights? = null
        set(v) {
            if (v === field) return
            field?.done(false)
            field = v
            if (v != null) {
                v.dockBounds = lastPublishedBounds
                v.done(doneShowing)
            }
        }

    private var pick: Themes.Pick? = null
    private var look = TimerLook.DEFAULT

    private val pills = LinkedHashMap<String, EdgePillView>()
    /** Timers set while the voice overlay is up: they appear when it goes. */
    private val waiting = HashSet<String>()
    private var voice = false
    private var mode = DockState.Mode.NONE
    /** uptimeMillis until which the group is animating (the ticks then leave its position alone). */
    private var settleAt = 0L
    /** The same for the edge chip. */
    private var peekSettleAt = 0L
    private var lastPublishedBounds: RectF? = null
    private var lastClear: RectF? = null

    private val tick = Runnable { refresh() }
    private val chipEnd = Runnable { showChip(false) }

    init {
        clipChildren = false
        clipToPadding = false
        outlineProvider = null // no shadow for a full-screen layer
        elevation = LAYER_DP * dp
    }

    /** Makes the views, all in one go so that they lie in this order, when there is first a timer to show. */
    private fun build() {
        if (built) return
        built = true
        addView(guide, LayoutParams(-1, -1))
        addView(dock, LayoutParams(-2, -2))
        addView(chip, LayoutParams(-2, -2))
        addView(peek, LayoutParams(-2, -2))
        addView(done, LayoutParams(-1, -1))
        guide.visibility = View.GONE
        dock.visibility = View.GONE
        chip.visibility = View.GONE
        peek.visibility = View.GONE
        done.card = card
        done.onDismissed = { refresh() }
        done.onShowingChanged = { showing ->
            edgeLights?.done(showing)
            if (showing) onDoneShown?.invoke()
        }
        pick?.let(::themeViews)
    }

    fun layoutParams(): LayoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyTheme()
        kiosk = runCatching { KioskPrefs(context) }.getOrNull()?.also { it.registerListener(themeChanged) }
        // The board outlives the activity: a new one's layer shows what runs, and what ended while there was none.
        if (TimerBoard.timers.isNotEmpty() || TimerBoard.done.isNotEmpty()) refresh()
    }

    /**
     * The settings the theme listener is registered on, held while attached: the file keeps its listeners only weakly,
     * and the settings object holds the one it registered, so a throwaway one let the listener go at the next GC.
     */
    private var kiosk: KioskPrefs? = null

    private val themeChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS) post { applyTheme() }
    }

    private fun activeEdge(a: Anchor = anchor): Edge = a.beamEdge

    /** Takes the theme now: the pills, board, chip, peek, guide, and done stage. */
    fun applyTheme() {
        val p = runCatching { theme() }.getOrDefault(Themes.DEFAULT)
        if (pick?.id == p.id && pick?.palette == p.palette) return

        pick = p
        look = TimerLook(p.palette)
        if (!built) return // they take it when they're made
        themeViews(p)
        if (TimerBoard.timers.isNotEmpty() || done.showing) refresh()
    }

    private fun themeViews(p: Themes.Pick) {
        for (pv in pills.values) pv.look = look
        dock.board.look = look
        done.theme(p)
        chip.invalidate(); peek.invalidate(); guide.invalidate()
        dock.requestLayout()
    }

    /**
     * The voice overlay appeared or went. Timers set while the voice overlay was up appear cleanly once it goes.
     */
    fun voiceShowing(showing: Boolean) {
        if (showing == voice) return
        voice = showing
        if (!showing && waiting.isNotEmpty()) {
            val ids = waiting.toSet()
            waiting.clear()
            refresh()
            dock.post {
                for (id in ids) pills[id]?.let(::arrive)
            }
        }
    }

    /** Call when timers changed; keeps itself ticking while anything is shown. */
    fun refresh() {
        removeCallbacks(tick)
        val now = SystemClock.elapsedRealtime()
        if (!built) {
            TimerBoard.expire(now)
            if (TimerBoard.timers.isEmpty() && TimerBoard.done.isEmpty()) return
            build()
        }
        val timers = listed()
        val fresh = state.onTimers(timers)
        // It went on, or is gone: there's nothing to take off any more.
        if (chip.paused != null && timers.none { it.id == chip.paused && !it.active }) showChip(false)
        if (voice) waiting += fresh
        waiting.retainAll(timers.map { it.id }.toSet())
        syncItems(timers, fresh)
        done.touch = runCatching { touch() }.getOrDefault(true)
        done.refresh(now)
        val needs = if (done.showing && onDoneNeeds != null) done.leastRoom() else null
        if (needs != lastNeeds) {
            lastNeeds = needs
            onDoneNeeds?.invoke(needs)
        }
        edgeLights?.done(done.showing)
        val nextMode = if (done.showing) DockState.Mode.NONE else if (tucked()) DockState.Mode.COLLAPSED else state.mode(timers, now)
        applyMode(nextMode)
        peek.invalidate()
        publishDockBounds()
        if (timers.isNotEmpty() || done.showing) postDelayed(tick, nextTick(timers, now))
    }

    // ---------------------------------------------------------------- pills & board

    private fun syncItems(timers: List<TimerBoard.Shown>, fresh: Set<String>) {
        val ids = timers.map { it.id }.toSet()
        pills.keys.filter { it !in ids }.forEach { id -> dock.removeView(pills.remove(id)) }

        val compact = isCompactScreen()
        for (t in timers) {
            val pv = pills.getOrPut(t.id) { EdgePillView(context).also { it.look = look; dock.addView(it) } }
            pv.compact = compact
            pv.timer = t
            if (t.id in waiting) pv.alpha = 0f
        }
        val board = timers.size >= BoardView.MIN_TIMERS || tooWide()
        val showPills = !board

        dock.board.visibility = if (board) View.VISIBLE else View.GONE
        for (pv in pills.values) pv.visibility = if (showPills) View.VISIBLE else View.GONE

        dock.board.touch = runCatching { touch() }.getOrDefault(true)
        dock.board.timers = if (board) timers else emptyList()

        val order = DockMath.order(timers, anchor).map { it.id }
        if (dock.order != order) { dock.order = order; dock.requestLayout() }
        else if (!board) dock.requestLayout()

        if (!voice && !board) {
            dock.post {
                for (id in fresh) pills[id]?.let(::arrive)
            }
        }
        for (pv in pills.values) pv.invalidate()
    }

    /** The pills don't fit in what a half-screen view leaves: the board does, at any width. */
    private fun tooWide(): Boolean {
        if (free == null || width == 0) return false
        val any = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        val widths = pills.values.map { it.measure(any, any); it.measuredWidth }
        val needed = if (height > width) widths.maxOrNull() ?: 0 else widths.sum() + (widths.size - 1) * pillGap().toInt()
        return needed > areaW - 2 * EDGE_MARGIN_DP * dp
    }

    private fun pillGap() = (if (isCompactScreen()) GlassPill.COMPACT_BETWEEN_DP else PILL_GAP_DP) * dp

    /** A new pill fading and scaling gently into its dock spot. */
    private fun arrive(v: View) {
        v.animate().cancel()
        if (v.visibility != View.VISIBLE || !dev.glassworks.ui.Motion.animatorsOn(context)) {
            v.translationX = 0f; v.translationY = 0f
            v.scaleX = 1f; v.scaleY = 1f; v.alpha = 1f
            return
        }
        v.translationX = 0f; v.translationY = 0f
        v.scaleX = 0.90f; v.scaleY = 0.90f; v.alpha = 0f
        v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(280).setInterpolator(ease).start()
    }

    private fun isCompactScreen() = GlassPill.compact(width, height, dp)

    // ---------------------------------------------------------------- out / tucked away

    private fun applyMode(m: DockState.Mode) {
        val prev = mode
        mode = m
        when (m) {
            DockState.Mode.NONE -> {
                stopMoving(); dock.visibility = View.GONE
                peek.visibility = View.GONE
                showChip(false)
            }
            DockState.Mode.EXPANDED -> {
                peek.visibility = View.GONE
                if (dock.visibility != View.VISIBLE) {
                    dock.visibility = View.VISIBLE
                    placed = false
                    dock.alpha = if (prev == DockState.Mode.COLLAPSED) 0f else 1f
                    dock.post { slideIn(prev == DockState.Mode.COLLAPSED) }
                } else if (prev == DockState.Mode.COLLAPSED) {
                    dock.post { slideIn(true) }
                } else if (!dock.dragging) dock.post { if (mover == null && SystemClock.uptimeMillis() >= settleAt) place(animated = false) }
            }
            DockState.Mode.COLLAPSED -> {
                showChip(false)
                if (prev != DockState.Mode.COLLAPSED) dock.post { slideOut() }
                peek.visibility = View.VISIBLE
                peek.requestLayout()
                dock.post { placePeek() }
            }
        }
    }

    /** How far the group stays from the screen's edges. */
    private fun edgeMargin(w: Int = width, h: Int = height) =
        (if (GlassPill.compact(w, h, dp)) GlassPill.COMPACT_TOP_DP else EDGE_MARGIN_DP) * dp

    /** Top-left of the visible group body at its slot, in this view's px. */
    private fun slot(a: Anchor = anchor): DockMath.Pt {
        val s = DockMath.slot(a, areaW, areaH, dock.bodyW, dock.bodyH, edgeMargin())
        return free?.let { DockMath.Pt(it.left + s.x, it.top + s.y) } ?: s
    }

    /** Moves the group so its body's top-left is at [p]. */
    private fun dockAt(p: DockMath.Pt) {
        placed = true
        dock.x = p.x - dock.pad
        dock.y = p.y - dock.pad
        publishDockBounds()
    }

    private fun place(animated: Boolean) {
        if (width == 0) return
        val s = slot()
        if (animated) {
            settleAt = SystemClock.uptimeMillis() + 300
            dock.animate().x(s.x - dock.pad).y(s.y - dock.pad).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(260).setInterpolator(ease).withEndAction { publishDockBounds() }.start()
        } else dockAt(s)
    }

    /** Where the group goes when it tucks into the edge: just past it. */
    private fun offscreen(): DockMath.Pt {
        val s = slot()
        return when (activeEdge()) {
            Edge.LEFT -> DockMath.Pt(-dock.bodyW - dock.pad, s.y)
            Edge.RIGHT -> DockMath.Pt(width + dock.pad, s.y)
            Edge.TOP -> DockMath.Pt(s.x, (free?.top ?: 0f) - dock.bodyH - dock.pad)
            Edge.BOTTOM -> DockMath.Pt(s.x, height + dock.pad)
        }
    }

    private fun slideOut() {
        val o = offscreen()
        stopMoving()
        settleAt = SystemClock.uptimeMillis() + 360
        dock.animate().x(o.x - dock.pad).y(o.y - dock.pad).alpha(0f).setDuration(320).setInterpolator(ease)
            .withEndAction { if (mode == DockState.Mode.COLLAPSED) dock.visibility = View.INVISIBLE }.start()
    }

    private fun slideIn(fromEdge: Boolean) {
        dock.visibility = View.VISIBLE
        if (fromEdge) {
            val o = offscreen()
            dock.animate().cancel()
            if (dock.alpha == 0f) dockAt(o)
            place(animated = true)
        } else place(animated = false)
    }

    private fun placePeek(animated: Boolean = false) {
        if (width == 0 || !animated && SystemClock.uptimeMillis() < peekSettleAt) return
        val edge = activeEdge()
        peek.edge = edge
        val pw = peek.measuredWidth.toFloat().takeIf { it > 0f } ?: (110 * dp)
        val ph = peek.measuredHeight.toFloat().takeIf { it > 0f } ?: (28 * dp)
        val m = EDGE_MARGIN_DP * dp
        val inset = 10 * dp
        val area = free
        if (area != null) {
            val x = area.centerX() - pw / 2f
            val y = area.top + inset
            if (animated) peek.animate().x(x).y(y).setDuration(260).setInterpolator(ease).withEndAction { publishDockBounds() }.start()
            else { peek.x = x; peek.y = y; publishDockBounds() }
            return
        }
        val fromX = peek.x
        val fromY = peek.y
        when (edge) {
            Edge.BOTTOM -> {
                peek.x = when (anchor.h) {
                    -1 -> m
                    1 -> width - m - pw
                    else -> (width - pw) / 2f
                }
                peek.y = height - inset - ph
            }
            Edge.TOP -> {
                peek.x = when (anchor.h) {
                    -1 -> m
                    1 -> width - m - pw
                    else -> (width - pw) / 2f
                }
                peek.y = inset
            }
            Edge.LEFT -> {
                peek.x = inset
                peek.y = (height - ph) / 2f
            }
            Edge.RIGHT -> {
                peek.x = width - inset - pw
                peek.y = (height - ph) / 2f
            }
        }
        if (animated) {
            val x = peek.x
            val y = peek.y
            peek.x = fromX
            peek.y = fromY
            peek.animate().x(x).y(y).setDuration(260).setInterpolator(ease).withEndAction { publishDockBounds() }.start()
        }
        publishDockBounds()
    }

    private fun publishDockBounds() {
        val cb = onDockBounds
        if (cb == null && edgeLights == null) return
        val next: RectF? = when {
            done.showing -> null
            mode == DockState.Mode.EXPANDED && dock.bodyW > 0f && dock.bodyH > 0f ->
                RectF(dock.x + dock.pad, dock.y + dock.pad, dock.x + dock.pad + dock.bodyW, dock.y + dock.pad + dock.bodyH)
            mode == DockState.Mode.COLLAPSED && peek.visibility == View.VISIBLE ->
                RectF(peek.x, peek.y, peek.x + peek.measuredWidth, peek.y + peek.measuredHeight)
            else -> null
        }
        if (next != lastPublishedBounds) {
            lastPublishedBounds = next?.let { RectF(it) }
            edgeLights?.dockBounds = next
        }
        val clear = next?.let { b ->
            RectF(b).apply {
                if (chip.visibility == View.VISIBLE) union(chip.x, chip.y, chip.x + chip.width, chip.y + chip.height)
            }
        }
        if (clear != lastClear) {
            lastClear = clear
            cb?.invoke(clear)
        }
    }

    /** [paused]: the tapped timer, if it is paused. Home Assistant may have forgotten it, so it can be taken off here. */
    private fun showChip(show: Boolean, paused: TimerBoard.Shown? = null) {
        removeCallbacks(chipEnd)
        chip.paused = paused?.id
        for (pv in pills.values) pv.highlighted = false
        if (!show || mode != DockState.Mode.EXPANDED) { chip.visibility = View.GONE; publishDockBounds(); return }
        chip.edge = activeEdge()
        chip.below = anchor.v < 0
        chip.visibility = View.VISIBLE
        chip.alpha = 0f
        chip.post {
            val gap = 10 * dp
            val bx = dock.x + dock.pad; val by = dock.y + dock.pad
            chip.x = when (anchor.h) {
                1 -> bx + dock.bodyW - chip.width
                -1 -> bx
                else -> bx + (dock.bodyW - chip.width) / 2f
            }
            chip.y = if (chip.below) by + dock.bodyH + gap else by - chip.height - gap
            publishDockBounds()
            chip.animate().alpha(1f).setDuration(180).start()
        }
        postDelayed(chipEnd, CHIP_MS)
    }

    // ---------------------------------------------------------------- ticking

    /** Just after the next whole-second change of the soonest running timer (digits never lag). */
    private fun nextTick(timers: List<TimerBoard.Shown>, now: Long): Long {
        val t = timers.firstOrNull { it.active } ?: return 1000
        val ms = (t.endsAt - now).mod(1000L)
        return (if (ms < 20) ms + 1000 else ms) + 15
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        post {
            val compact = isCompactScreen()
            for (pv in pills.values) pv.compact = compact
            if (mode == DockState.Mode.EXPANDED && !dock.dragging) place(animated = false)
            if (mode == DockState.Mode.COLLAPSED) placePeek()
        }
    }

    override fun onDetachedFromWindow() {
        runCatching { kiosk?.unregisterListener(themeChanged) }; kiosk = null
        removeCallbacks(tick)
        removeCallbacks(chipEnd)
        if (built) stopMoving()
        if (TimerBoard.view) TimerBoard.setView(false) // the next activity opens the view again
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------- the group

    /**
     * The timer pills or board, with [pad] of room around them so nothing depends on a parent not clipping. Takes the
     * touches that land on the body and no others: a drag moves the group, a tap shows "Hide timers".
     */
    private inner class Dock(context: Context) : FrameLayout(context) {
        var order: List<String> = emptyList()
        var dragging = false
        val pad: Float get() = PILL_PAD_DP * dp
        var bodyW = 0f; private set
        var bodyH = EdgePillView.HEIGHT_DP * dp; private set
        val board = BoardView(context).apply { visibility = View.GONE }
        private var stackPills = false
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f; private var downY = 0f
        private var startX = 0f; private var startY = 0f
        private var tapped: EdgePillView? = null

        init { clipChildren = false; clipToPadding = false; outlineProvider = null; addView(board) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val spec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            val maxBoardW = (areaW - 2 * EDGE_MARGIN_DP * dp).toInt()
            val boardSpec = if (maxBoardW > 0) MeasureSpec.makeMeasureSpec(maxBoardW, MeasureSpec.AT_MOST) else spec
            // The screen's size as it is being measured: after a turn this view still has the old one.
            val screenW = MeasureSpec.getSize(widthMeasureSpec)
            val screenH = MeasureSpec.getSize(heightMeasureSpec)
            val maxBoardH = ((free?.height() ?: screenH.toFloat()) - 2 * edgeMargin(screenW, screenH)).toInt()
            val boardHeightSpec = if (maxBoardH > 0) MeasureSpec.makeMeasureSpec(maxBoardH, MeasureSpec.AT_MOST) else spec
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child === board) child.measure(boardSpec, boardHeightSpec) else child.measure(spec, spec)
            }
            val p = pad
            if (board.visibility == View.VISIBLE) {
                bodyW = board.measuredWidth.toFloat(); bodyH = board.measuredHeight.toFloat()
                setMeasuredDimension((bodyW + 2 * p).toInt(), (bodyH + 2 * p).toInt())
                return
            }
            val active = order.mapNotNull { pills[it] }.filter { it.visibility == View.VISIBLE }
            val gap = pillGap()
            val rowW = active.sumOf { it.measuredWidth } + max(0, active.size - 1) * gap
            val avail = (areaW - 2 * EDGE_MARGIN_DP * dp).takeIf { it > 0f } ?: Float.MAX_VALUE
            stackPills = active.size > 1 && (this@TimerOverlay.height > this@TimerOverlay.width || rowW > avail)
            if (active.isEmpty()) {
                bodyW = 0f; bodyH = EdgePillView.HEIGHT_DP * dp
            } else if (stackPills) {
                bodyW = active.maxOf { it.measuredWidth }.toFloat()
                bodyH = active.sumOf { it.measuredHeight } + (active.size - 1) * (PILL_STACK_GAP_DP * dp)
            } else {
                bodyW = rowW
                bodyH = active.maxOf { it.measuredHeight }.toFloat()
            }
            setMeasuredDimension((bodyW + 2 * p).toInt(), (bodyH + 2 * p).toInt())
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val p = pad
            if (board.visibility == View.VISIBLE) {
                board.layout(p.toInt(), p.toInt(), p.toInt() + board.measuredWidth, p.toInt() + board.measuredHeight)
            } else {
                val active = order.mapNotNull { pills[it] }.filter { it.visibility == View.VISIBLE }
                if (stackPills) {
                    val soonestFirst = if (anchor.h == 1) active.reversed() else active
                    val ordered = if (anchor.v > 0) soonestFirst.reversed() else soonestFirst
                    var y = p
                    val gap = PILL_STACK_GAP_DP * dp
                    for (pv in ordered) {
                        val x = when (anchor.h) {
                            1 -> p + bodyW - pv.measuredWidth
                            -1 -> p
                            else -> p + (bodyW - pv.measuredWidth) / 2f
                        }
                        pv.layout(x.toInt(), y.toInt(), x.toInt() + pv.measuredWidth, y.toInt() + pv.measuredHeight)
                        y += pv.measuredHeight + gap
                    }
                } else {
                    var x = p
                    val gap = pillGap()
                    for (pv in active) {
                        val y = p + bodyH - pv.measuredHeight
                        pv.layout(x.toInt(), y.toInt(), x.toInt() + pv.measuredWidth, y.toInt() + pv.measuredHeight)
                        x += pv.measuredWidth + gap
                    }
                }
            }
            if (!dragging && mode == DockState.Mode.EXPANDED && changed && mover == null) place(animated = false)
            if (mode == DockState.Mode.COLLAPSED && changed) placePeek()
        }

        override fun onInterceptTouchEvent(ev: MotionEvent) = true

        /** A touch that starts outside the body isn't ours: the page below gets it. */
        override fun dispatchTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN && !onBody(e.x, e.y)) return false
            return super.dispatchTouchEvent(e)
        }

        fun onBody(x: Float, y: Float): Boolean {
            val p = pad
            return x >= p && x < p + bodyW && y >= p && y < p + bodyH
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = x; startY = y
                    tapped = if (board.visibility == View.VISIBLE) null else itemAt(e.x, e.y)
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && free == null && hypot(dx, dy) > slop) startDrag() // beside a view it has one place
                    if (dragging) {
                        val p = pad
                        val pt = DockMath.clamp(
                            startX + p + dx, startY + p + dy,
                            this@TimerOverlay.width.toFloat(), this@TimerOverlay.height.toFloat(), bodyW, bodyH,
                        )
                        x = pt.x - p; y = pt.y - p
                        publishDockBounds()
                        guide.target = nearest()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) endDrag()
                    else if (e.actionMasked == MotionEvent.ACTION_UP && board.visibility == View.VISIBLE &&
                        board.hideBox.contains(e.x - board.left, e.y - board.top)
                    ) {
                        showChip(false); state.hide(); refresh()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        val show = chip.visibility != View.VISIBLE
                        val timer = if (board.visibility == View.VISIBLE) board.timerAt(e.y - board.top) else tapped?.timer
                        showChip(show, timer?.takeIf { !it.active })
                        if (show) tapped?.highlighted = true
                    }
                }
            }
            return true
        }

        private fun itemAt(x: Float, y: Float): EdgePillView? =
            pills.values.firstOrNull {
                it.visibility == View.VISIBLE && x >= it.left && x <= it.right && y >= it.top && y <= it.bottom
            }

        private fun nearest(): Anchor {
            val m = (if (isCompactScreen()) GlassPill.COMPACT_TOP_DP else EDGE_MARGIN_DP) * dp
            return DockMath.nearest(x + pad, y + pad, this@TimerOverlay.width.toFloat(), this@TimerOverlay.height.toFloat(), bodyW, bodyH, m)
        }

        private fun startDrag() {
            dragging = true
            showChip(false)
            parent.requestDisallowInterceptTouchEvent(true)
            stopMoving()
            alpha = 1f
            animate().scaleX(1.04f).scaleY(1.04f).setDuration(150).start()
            guide.groupW = bodyW; guide.groupH = bodyH
            guide.target = nearest()
            guide.show(true)
        }

        private fun endDrag() {
            dragging = false
            home = nearest()
            prefs.edit().putString(KEY_ANCHOR, home.name).apply()
            guide.show(false)
            order = DockMath.order(listed(), anchor).map { it.id }
            requestLayout()
            place(animated = true)
        }
    }

    // ---------------------------------------------------------------- pieces

    /** While dragging: a light dim, the eight spots, and a dashed outline where the group will land. */
    private inner class Guide(context: Context) : View(context) {
        var groupW = 0f; var groupH = 0f
        var target: Anchor = anchor
            set(v) { if (v != field) { field = v; invalidate() } }
        private val dim = Paint()
        private val dash = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 1.5f * dp; pathEffect = DashPathEffect(floatArrayOf(4 * dp, 3 * dp), 0f)
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val box = RectF()

        override fun hasOverlappingRendering() = false

        fun show(on: Boolean) {
            animate().cancel()
            if (on) { visibility = View.VISIBLE; alpha = 0f; animate().alpha(1f).setDuration(150).start() }
            else animate().alpha(0f).setDuration(200).withEndAction { visibility = View.GONE }.start()
        }

        override fun onDraw(c: Canvas) {
            dim.color = look.veil
            fill.color = TimerLook.withAlpha(look.a, 0.06f)
            c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dim)
            val m = (if (isCompactScreen()) GlassPill.COMPACT_TOP_DP else EDGE_MARGIN_DP) * dp
            for (a in Anchor.entries) {
                val s = DockMath.slot(a, width.toFloat(), height.toFloat(), groupW, groupH, m)
                if (a == target) {
                    box.set(s.x - 6 * dp, s.y - 6 * dp, s.x + groupW + 6 * dp, s.y + groupH + 6 * dp)
                    c.drawRoundRect(box, 22 * dp, 22 * dp, fill)
                    dash.color = TimerLook.withAlpha(look.accent, 0.75f)
                    c.drawRoundRect(box, 22 * dp, 22 * dp, dash)
                } else {
                    dash.color = TimerLook.withAlpha(look.ink, 0.45f)
                    c.drawCircle(s.x + groupW / 2, s.y + groupH / 2, 7 * dp, dash)
                }
            }
        }
    }

    /** "Hide timers" (with an arrow to the edge it tucks into), "Remove from panel" for a [paused] one, and a "Drag to move" tag. */
    private inner class HideChip(context: Context) : View(context) {
        var edge = Edge.RIGHT
        var below = false

        /** The paused timer that was tapped, by its id. */
        var paused: String? = null
            set(v) { if (v != field) { field = v; requestLayout(); invalidate() } }
        private val chipH = 38 * dp; private val tagH = 18 * dp; private val gap = 8 * dp
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 14 * dp; typeface = Inter.typeface(context, Inter.MEDIUM, 14f)
        }
        private val tag = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10 * dp; typeface = Inter.typeface(context, Inter.MEDIUM, 10f); letterSpacing = 0.14f
            textAlign = Paint.Align.CENTER
        }
        private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2 * dp; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        private val arrow = Path()
        private val r = RectF()
        private val label: String get() = T("timers.chip.hide")
        private val removeLabel: String get() = T("timers.chip.remove")
        private val removeTop get() = (if (below) 0f else tagH + gap) + chipH + gap
        private var onRemove = false
        private val tagText: String get() = T("timers.chip.drag").uppercase(Language.locale)

        init {
            isClickable = true
            setOnClickListener { state.hide(); refresh() }
            outlineProvider = null
        }

        private fun remove() {
            val id = paused ?: return
            showChip(false)
            TimerBoard.onRemove?.invoke(id)
        }

        override fun onTouchEvent(e: MotionEvent): Boolean {
            val inside = paused != null && e.y >= removeTop - gap / 2 && e.y < removeTop + chipH + gap / 2
            if (e.actionMasked == MotionEvent.ACTION_DOWN) onRemove = inside
            if (!onRemove) return super.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_UP && inside) remove()
            return true
        }

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.contentDescription = label
            if (paused != null) info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, removeLabel))
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean {
            if (action != AccessibilityNodeInfo.ACTION_DISMISS || paused == null) return super.performAccessibilityAction(action, arguments)
            remove()
            return true
        }

        private fun chipW(label: String) = 12 * dp + 16 * dp + 8 * dp + text.measureText(label) + 16 * dp

        override fun onMeasure(w: Int, h: Int) {
            val tw = tag.measureText(tagText) + 16 * dp
            val cw = maxOf(chipW(label), if (paused != null) chipW(removeLabel) else 0f)
            val chipsH = if (paused != null) 2 * chipH + gap else chipH
            setMeasuredDimension(maxOf(cw, tw).toInt() + 1, (chipsH + gap + tagH).toInt() + 1)
        }

        /** Quiet opaque glass chip with flat hairline border and [words]; its icon's top left is where [icon] draws from. */
        private fun pill(c: Canvas, chipTop: Float, words: String, icon: (x: Float, y: Float) -> Unit) {
            val cw = chipW(words)
            val cx = when (edge) { Edge.LEFT -> 0f; Edge.RIGHT -> width - cw; else -> (width - cw) / 2 }
            r.set(cx, chipTop, cx + cw, chipTop + chipH)
            bg.shader = null; bg.color = look.glass
            c.drawRoundRect(r, chipH / 2, chipH / 2, bg)
            line.strokeWidth = 1 * dp
            line.shader = null
            line.color = look.edgeStrong
            r.inset(0.5f * dp, 0.5f * dp); c.drawRoundRect(r, chipH / 2, chipH / 2, line)
            line.strokeWidth = 2 * dp; line.color = look.glassAccent
            val ix = cx + 12 * dp
            icon(ix, chipTop + (chipH - 16 * dp) / 2)
            val fm = text.fontMetrics
            c.drawText(words, ix + 16 * dp + 8 * dp, chipTop + chipH / 2 - (fm.ascent + fm.descent) / 2, text)
        }

        override fun onDraw(c: Canvas) {
            text.color = look.glassInk; tag.color = look.mu
            val chipTop = if (below) 0f else tagH + gap
            val tagTop = if (!below) 0f else if (paused != null) removeTop + chipH + gap else chipH + gap
            pill(c, chipTop, label) { ix, iy ->
                // Arrow to the edge: "→|" turned to face it
                c.save()
                c.translate(ix + 8 * dp, iy + 8 * dp)
                c.rotate(when (edge) { Edge.RIGHT -> 0f; Edge.BOTTOM -> 90f; Edge.LEFT -> 180f; Edge.TOP -> 270f })
                val u = 16 * dp / 24f
                arrow.reset()
                arrow.moveTo(-7 * u, 0f); arrow.lineTo(5 * u, 0f)
                arrow.moveTo(1 * u, -5 * u); arrow.lineTo(6 * u, 0f); arrow.lineTo(1 * u, 5 * u)
                arrow.moveTo(8 * u, -8 * u); arrow.lineTo(8 * u, 8 * u)
                c.drawPath(arrow, line)
                c.restore()
            }
            if (paused != null) {
                pill(c, removeTop, removeLabel) { ix, iy ->
                    c.drawLine(ix + 3 * dp, iy + 3 * dp, ix + 13 * dp, iy + 13 * dp, line)
                    c.drawLine(ix + 13 * dp, iy + 3 * dp, ix + 3 * dp, iy + 13 * dp, line)
                }
            }
            if (free != null) return // nowhere to drag it beside a half-screen view
            // Tag
            val tw = tag.measureText(tagText) + 16 * dp
            val tx = when (edge) { Edge.LEFT -> 0f; Edge.RIGHT -> width - tw; else -> (width - tw) / 2 }
            r.set(tx, tagTop, tx + tw, tagTop + tagH)
            bg.color = look.tag
            c.drawRoundRect(r, tagH / 2, tagH / 2, bg)
            val tfm = tag.fontMetrics
            c.drawText(tagText, r.centerX(), tagTop + tagH / 2 - (tfm.ascent + tfm.descent) / 2, tag)
        }
    }

    /**
     * Hidden timers: a compact quiet glass chip (`PASTA  6:48`) hugging the docked edge; tapping expands the timers again.
     */
    private inner class Peek(context: Context) : View(context) {
        var edge = Edge.RIGHT
            set(v) { if (v != field) { field = v; invalidate() } }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10 * dp; typeface = Inter.typeface(context, Inter.MEDIUM, 10f); letterSpacing = 0.12f
        }
        private val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12 * dp; typeface = Inter.typeface(context, Inter.REGULAR, 12f); fontFeatureSettings = "tnum"
        }
        private val box = RectF()

        init {
            isClickable = true
            setOnClickListener { state.show(); openedInCall = TimerBoard.call; refresh() }
            outlineProvider = null
        }

        override fun hasOverlappingRendering() = false

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val now = SystemClock.elapsedRealtime()
            val t = listed().let { all -> all.firstOrNull { it.active } ?: all.firstOrNull() }
            val label = t?.label?.uppercase(Locale.getDefault())?.let {
                TextUtils.ellipsize(it, namePaint, 84 * dp, TextUtils.TruncateAt.END).toString()
            } ?: T("timers.unnamed").uppercase(Language.locale)
            val digits = t?.let { TimerBoard.format(it.secondsLeft(now)) } ?: "0:00"
            val w = 12 * dp + 6 * dp + 7 * dp + namePaint.measureText(label) + 7 * dp + timePaint.measureText(digits) + 12 * dp
            setMeasuredDimension(w.toInt() + 1, (28 * dp).toInt())
        }

        override fun onDraw(c: Canvas) {
            val now = SystemClock.elapsedRealtime()
            val t = listed().let { all -> all.firstOrNull { it.active } ?: all.firstOrNull() } ?: return
            val l = look
            val w = width.toFloat(); val h = height.toFloat()
            val rad = h / 2f
            box.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp)
            paint.shader = null; paint.color = l.glass; paint.alpha = 255
            c.drawRoundRect(box, rad, rad, paint)
            stroke.strokeWidth = 1f * dp
            stroke.shader = null
            stroke.color = l.edgeStrong
            c.drawRoundRect(box, rad, rad, stroke)

            // Small theme dot on the left.
            val dotR = 3 * dp
            val dotX = 12 * dp + dotR
            val dotY = h / 2f
            paint.color = if (t.active) l.glassAccent else l.glassMu
            c.drawCircle(dotX, dotY, dotR, paint)

            val label = TextUtils.ellipsize(t.label.uppercase(Locale.getDefault()), namePaint, 84 * dp, TextUtils.TruncateAt.END).toString()
            val digits = TimerBoard.format(t.secondsLeft(now))
            val xLabel = dotX + dotR + 7 * dp
            namePaint.color = l.glassMu
            val nfm = namePaint.fontMetrics
            c.drawText(label, xLabel, h / 2f - (nfm.ascent + nfm.descent) / 2f, namePaint)

            val xTime = xLabel + namePaint.measureText(label) + 7 * dp
            timePaint.color = if (t.active) l.glassInk else l.glassMu
            val tfm = timePaint.fontMetrics
            c.drawText(digits, xTime, h / 2f - (tfm.ascent + tfm.descent) / 2f, timePaint)
        }
    }

    private companion object {
        const val LAYER_DP = 12f
        /** Beside a half-screen view: over the notifications (14 dp), under Assist (16 dp). */
        const val OVER_VIEW_DP = 15f
        const val PREFS = ResetFiles.TIMERS
        const val KEY_ANCHOR = "anchor"
        const val PILL_GAP_DP = GlassPill.BETWEEN_DP
        const val PILL_STACK_GAP_DP = 8f
        const val PILL_PAD_DP = 12f
        const val EDGE_MARGIN_DP = GlassPill.TOP_DP
        const val CHIP_MS = 4_000L
    }
}
