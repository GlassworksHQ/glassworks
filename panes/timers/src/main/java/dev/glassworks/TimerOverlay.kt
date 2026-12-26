/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.glassworks.assist.OrbBakes
import dev.glassworks.i18n.Catalog
import dev.glassworks.i18n.Language
import dev.glassworks.theme.Themes
import dev.glassworks.timers.Anchor
import dev.glassworks.timers.BoardView
import dev.glassworks.timers.DockMath
import dev.glassworks.timers.DockState
import dev.glassworks.timers.Edge
import dev.glassworks.timers.EdgePillView
import dev.glassworks.timers.RingView
import dev.glassworks.timers.TimerDoneView
import dev.glassworks.timers.TimerEdgeGlow
import dev.glassworks.edge.EdgeClaim
import dev.glassworks.edge.EdgeLights
import dev.glassworks.edge.Rank
import dev.glassworks.edge.Side
import dev.glassworks.edge.Stretch
import dev.glassworks.timers.TimerLook
import dev.glassworks.timers.TimerTexts
import dev.glassworks.ui.GlassPill
import dev.glassworks.ui.Inter
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max

private val T = Catalog("timers")

/**
 * Voice timers on screen, adapting automatically to the Appearance page's theme and Assist look:
 *
 * - **Edge glow (default):** a luminous `a → b` countdown beam hugs the docked edge ([TimerEdgeGlow]) alongside
 *   compact theme-tinted glass pills ([EdgePillView]) or a 3+ timer board ([BoardView]). The last 10 seconds break out
 *   to a full-perimeter amber glow; when a timer finishes, the perimeter lights up in the theme's colors behind a
 *   floating glass caption card ([TimerDoneView]), keeping the dashboard in view.
 * - **Orb:** circular glass rings ([RingView]) with a full-screen orb stage on finish.
 *
 * Full screen but only the timers take touches: a drag moves the group (snapping to one of eight spots, remembered),
 * a tap shows "Hide timers", and hidden timers tuck into the edge (leaving the quiet countdown beam in Edge glow mode,
 * or a half-orb in Orb mode). The last 10 seconds bring hidden timers back automatically.
 *
 * Under the voice overlay (elevation 12 dp < 16 dp). Main thread only.
 */
class TimerOverlay(
    context: Context,
    /** The orb layers the timer-done stage shares with the critical alert (#118). */
    orbs: OrbBakes = OrbBakes(),
) : FrameLayout(context), dev.glassworks.IdleInterruption {
    /** A running timer stays over the screensaver, as a live badge does; a finished one ends it. */
    override val interruptsIdle: Boolean get() = done.showing

    override fun takesTouchOverIdle(x: Float, y: Float): Boolean {
        if (!isShown || !runCatching { touch() }.getOrDefault(true)) return false
        val at = IntArray(2)
        fun View.within(hit: (Float, Float) -> Boolean) = visibility == View.VISIBLE && run { getLocationInWindow(at); hit(x - at[0], y - at[1]) }
        return dock.within(dock::onBody) || listOf(chip, peek).any { v -> v.within { px, py -> px >= 0 && px < v.width && py >= 0 && py < v.height } }
    }

    private val dp = resources.displayMetrics.density
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var anchor = Anchor.parse(prefs.getString(KEY_ANCHOR, null))
    private val state = DockState()
    private val ease = PathInterpolator(0.65f, 0f, 0.35f, 1f)

    private val guide = Guide(context)
    private val dock = Dock(context)
    private val chip = HideChip(context)
    private val peek = Peek(context)
    private val done = TimerDoneView(context, orbs)
    private val edgeGlowView = TimerEdgeGlow(context)

    /** Once when the finished-timer card opens, never for a countdown or another finish on the same card. */
    var onDoneShown: (() -> Unit)? = null

    /** A touch screen: the board offers "Hide" (#691). The app's frame says; the Mirror has none. */
    var touch: () -> Boolean = { true }

    /** The overlays' theme now: the app's setting by default; a test gives its own. */
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }

    /** The Assist look now (`glow` or `orb`): timers follow it automatically. */
    var assistLook: () -> String = { KioskPrefs(context).assistLook }

    /**
     * Publishes the visible timer dock (or collapsed edge chip) rectangle in this view's coordinates whenever it moves,
     * resizes, hides, or clears (null when nothing sits on the dashboard), so other UI can keep clearance. "Hide timers"
     * is part of it while it is up.
     */
    var onDockBounds: ((RectF?) -> Unit)? = null

    /**
     * The shared edge layer (the edge-light rules, rule 3). Once set, the timers' light moves into it, at 11 dp under the
     * pills, and says what it claims there: the docked edge for the countdown, the whole perimeter for the last 10 s
     * and for Done. The layer then says when the light yields (to Spark), and the dock bounds go to it too, for the
     * audio halo. Without one (a test), the light stays in this layer and yields to Spark through [voiceShowing].
     */
    var edgeLights: EdgeLights? = null
        set(v) {
            if (v === field) return
            field?.done(false)
            field?.remove(EDGE_OWNER)
            field = v
            if (v != null) {
                v.add(EDGE_OWNER, edgeGlowView)
                v.dockBounds = lastPublishedBounds
                claimEdge()
            } else if (edgeGlowView.parent == null) {
                addView(edgeGlowView, LayoutParams(-1, -1))
            }
        }

    private var pick: Themes.Pick? = null
    private var edgeGlow: Boolean = true
    private var look = TimerLook.DEFAULT

    private val rings = LinkedHashMap<String, RingView>()
    private val pills = LinkedHashMap<String, EdgePillView>()
    /** Timers set while the voice overlay is up: they appear when it goes. */
    private val waiting = HashSet<String>()
    private var voice = false
    private var mode = DockState.Mode.NONE
    /** uptimeMillis until which the group is animating (the ticks then leave its position alone). */
    private var settleAt = 0L
    private var lastPublishedBounds: RectF? = null
    private var lastClear: RectF? = null

    private val tick = Runnable { refresh() }
    private val chipEnd = Runnable { showChip(false) }

    init {
        clipChildren = false
        clipToPadding = false
        outlineProvider = null // no shadow for a full-screen layer
        elevation = 12 * dp
        isChildrenDrawingOrderEnabled = true
        // Keep indices 0..4 unchanged for tests/callers; getChildDrawingOrder draws edgeGlowView (index 5) first, underneath.
        addView(guide, LayoutParams(-1, -1))
        addView(dock, LayoutParams(-2, -2))
        addView(chip, LayoutParams(-2, -2))
        addView(peek, LayoutParams(-2, -2))
        addView(done, LayoutParams(-1, -1))
        addView(edgeGlowView, LayoutParams(-1, -1))
        guide.visibility = View.GONE
        dock.visibility = View.GONE
        chip.visibility = View.GONE
        peek.visibility = View.GONE
        done.onDismissed = { refresh() }
        done.onShowingChanged = { showing -> if (showing) onDoneShown?.invoke() }
    }

    /** Draws [edgeGlowView] (last child) underneath [guide], [dock], [chip], [peek], and [done], while it's here. */
    override fun getChildDrawingOrder(childCount: Int, drawingPosition: Int): Int = when {
        edgeGlowView.parent !== this -> drawingPosition
        drawingPosition == 0 -> childCount - 1
        else -> drawingPosition - 1
    }

    /** [TimerDoneView.prepareWith]. */
    fun prepareWith(assist: SharedPreferences) = done.prepareWith(assist)

    fun layoutParams(): LayoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyTheme()
        kiosk = runCatching { KioskPrefs(context) }.getOrNull()?.also { it.registerListener(themeChanged) }
    }

    /**
     * The settings the theme listener is registered on, held while attached: the file keeps its listeners only weakly,
     * and the settings object holds the one it registered, so a throwaway one let the listener go at the next GC.
     */
    private var kiosk: KioskPrefs? = null

    private val themeChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS || key == KioskPrefs.KEY_ASSIST_LOOK) post { applyTheme() }
    }

    /** The edge the timers belong to (for beam, hide arrow, and tucked peek). */
    private fun activeEdge(a: Anchor = anchor): Edge = if (edgeGlow) a.beamEdge else a.edge

    /** Takes the theme and Assist look now: the pills/rings, board, edge beam, chip, peek, guide, and done screen. */
    fun applyTheme() {
        val p = runCatching { theme() }.getOrDefault(Themes.DEFAULT)
        val nextEdge = runCatching { assistLook() }.getOrDefault(KioskPrefs.ASSIST_GLOW) != KioskPrefs.ASSIST_ORB
        val themeSame = pick?.id == p.id && pick?.palette == p.palette
        val lookSame = nextEdge == edgeGlow && pick != null
        if (themeSame && lookSame) return

        pick = p
        edgeGlow = nextEdge
        look = TimerLook(p.palette)
        for (r in rings.values) r.look = look
        for (pv in pills.values) pv.look = look
        dock.board.look = look
        dock.board.edgeStyle = edgeGlow
        edgeGlowView.look = look
        done.edgeGlow = edgeGlow
        done.theme(p)
        peek.edgeGlow = edgeGlow
        chip.invalidate(); peek.invalidate(); guide.invalidate()
        dock.requestLayout()
        if (TimerBoard.timers.isNotEmpty() || done.showing || edgeGlowView.mode != TimerEdgeGlow.Mode.OFF) {
            refresh()
        }
    }

    /**
     * The voice overlay appeared or went. In Edge glow mode, the timer edge light yields cleanly while Spark runs.
     * Timers set while the voice overlay was up appear once it goes (flying out of the orb in Orb mode).
     */
    fun voiceShowing(showing: Boolean) {
        if (showing == voice) return
        voice = showing
        if (edgeLights == null) edgeGlowView.yielded = showing // else the edge layer says, from the same signal
        if (!showing && waiting.isNotEmpty()) {
            val ids = waiting.toSet()
            waiting.clear()
            refresh()
            dock.post {
                for (id in ids) {
                    pills[id]?.let { arrive(it, fromOrb = false) }
                    rings[id]?.let { arrive(it, fromOrb = true) }
                }
            }
        }
    }

    /** Call when timers changed; keeps itself ticking while anything is shown. */
    fun refresh() {
        removeCallbacks(tick)
        val now = SystemClock.elapsedRealtime()
        val timers = TimerBoard.timers
        val fresh = state.onTimers(timers)
        if (voice) waiting += fresh
        waiting.retainAll(timers.map { it.id }.toSet())
        syncItems(timers, fresh)
        done.touch = runCatching { touch() }.getOrDefault(true)
        done.refresh(now)
        val nextMode = if (done.showing) DockState.Mode.NONE else state.mode(timers, now)
        applyMode(nextMode)
        syncEdgeGlow(timers, now)
        peek.invalidate()
        publishDockBounds()
        if (timers.isNotEmpty() || done.showing) postDelayed(tick, nextTick(timers, now))
    }

    // ---------------------------------------------------------------- edge light

    private fun syncEdgeGlow(timers: List<TimerBoard.Shown>, now: Long) {
        syncEdgeLight(timers, now)
        claimEdge()
    }

    /**
     * Tells the edge layer what the timers' light claims now ([TimerEdgeGlow.mode]); Orb mode claims nothing. Whether
     * Done shows goes there either way: the halo keeps off it in both looks.
     */
    private fun claimEdge() {
        val l = edgeLights ?: return
        l.done(done.showing)
        l.claim(EDGE_OWNER, when (edgeGlowView.mode) {
            TimerEdgeGlow.Mode.OFF -> null
            TimerEdgeGlow.Mode.DONE -> EdgeClaim(Rank.TIMER_DONE, Stretch.PERIMETER)
            TimerEdgeGlow.Mode.HOT -> EdgeClaim(Rank.TIMER_HOT, Stretch.PERIMETER)
            TimerEdgeGlow.Mode.BEAM -> EdgeClaim(Rank.TIMER, Stretch(beamSide(anchor)))
        })
    }

    private fun syncEdgeLight(timers: List<TimerBoard.Shown>, now: Long) {
        if (!edgeGlow) {
            edgeGlowView.update(TimerEdgeGlow.Mode.OFF, anchor, 0f, paused = false)
            return
        }
        if (done.showing) {
            edgeGlowView.update(TimerEdgeGlow.Mode.DONE, anchor, 1f, paused = false)
            return
        }
        if (timers.isEmpty()) {
            edgeGlowView.update(TimerEdgeGlow.Mode.OFF, anchor, 0f, paused = false)
            return
        }
        val hotTimer = timers.firstOrNull { it.hot(now) }
        if (hotTimer != null) {
            edgeGlowView.update(TimerEdgeGlow.Mode.HOT, anchor, hotTimer.remaining(now), paused = false, hotEndsAt = hotTimer.endsAt)
            return
        }
        val active = timers.filter { it.active }.minByOrNull { it.secondsLeft(now) }
        val lead = active ?: timers.minByOrNull { it.secondsLeft(now) } ?: return
        edgeGlowView.update(TimerEdgeGlow.Mode.BEAM, anchor, lead.remaining(now), paused = active == null)
    }

    // ---------------------------------------------------------------- pills & rings

    private fun syncItems(timers: List<TimerBoard.Shown>, fresh: Set<String>) {
        val ids = timers.map { it.id }.toSet()
        rings.keys.filter { it !in ids }.forEach { id -> dock.removeView(rings.remove(id)) }
        pills.keys.filter { it !in ids }.forEach { id -> dock.removeView(pills.remove(id)) }

        val board = timers.size >= BoardView.MIN_TIMERS
        val showPills = edgeGlow && !board
        val showRings = !edgeGlow && !board

        for (t in timers) {
            if (edgeGlow) {
                val pv = pills.getOrPut(t.id) { EdgePillView(context).also { it.look = look; dock.addView(it) } }
                pv.timer = t
                pv.litFromTop = anchor.v < 0
                if (t.id in waiting) pv.alpha = 0f
            } else {
                val r = rings.getOrPut(t.id) { RingView(context).also { it.look = look; dock.addView(it) } }
                r.timer = t
                if (t.id in waiting) r.alpha = 0f
            }
        }

        dock.board.visibility = if (board) View.VISIBLE else View.GONE
        for (pv in pills.values) pv.visibility = if (showPills) View.VISIBLE else View.GONE
        for (r in rings.values) r.visibility = if (showRings) View.VISIBLE else View.GONE

        dock.board.touch = runCatching { touch() }.getOrDefault(true)
        dock.board.edgeStyle = edgeGlow
        dock.board.litFromTop = anchor.v < 0
        dock.board.timers = if (board) timers else emptyList()

        val order = DockMath.order(timers, anchor).map { it.id }
        if (dock.order != order) { dock.order = order; dock.requestLayout() }
        else if (edgeGlow && !board) dock.requestLayout()

        if (!voice && !board) {
            dock.post {
                for (id in fresh) {
                    val v: View? = if (edgeGlow) pills[id] else rings[id]
                    v?.let { arrive(it, fromOrb = false) }
                }
            }
        }
        for (pv in pills.values) pv.invalidate()
        for (r in rings.values) r.invalidate()
    }

    /** A new ring/pill: out of the voice orb in Orb mode, or fading/scaling cleanly into its dock spot. */
    private fun arrive(v: View, fromOrb: Boolean) {
        v.animate().cancel()
        if (v.visibility != View.VISIBLE) {
            v.translationX = 0f; v.translationY = 0f
            v.scaleX = 1f; v.scaleY = 1f; v.alpha = 1f
            return
        }
        if (fromOrb && v is RingView) {
            val ox = width / 2f; val oy = ORB_Y_DP * dp
            v.translationX = ox - (dock.x + v.left + v.width / 2f)
            v.translationY = oy - (dock.y + v.top + (RingView.PAD_DP + RingView.RING_DP / 2f) * dp)
            v.scaleX = 1.4f; v.scaleY = 1.4f; v.alpha = 0f
            v.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setDuration(ARRIVE_MS).setInterpolator(ease).start()
        } else {
            v.translationX = 0f; v.translationY = 0f
            v.scaleX = 0.88f; v.scaleY = 0.88f; v.alpha = 0f
            v.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(320).setInterpolator(ease).start()
        }
    }

    // ---------------------------------------------------------------- out / tucked away

    private fun applyMode(m: DockState.Mode) {
        val prev = mode
        mode = m
        when (m) {
            DockState.Mode.NONE -> {
                dock.animate().cancel(); dock.visibility = View.GONE
                peek.visibility = View.GONE
                showChip(false)
            }
            DockState.Mode.EXPANDED -> {
                peek.visibility = View.GONE
                if (dock.visibility != View.VISIBLE) {
                    dock.visibility = View.VISIBLE
                    dock.alpha = if (prev == DockState.Mode.COLLAPSED) 0f else 1f
                    dock.post { slideIn(prev == DockState.Mode.COLLAPSED) }
                } else if (prev == DockState.Mode.COLLAPSED) {
                    dock.post { slideIn(true) }
                } else if (!dock.dragging && SystemClock.uptimeMillis() >= settleAt) dock.post { place(animated = false) }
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

    /** Top-left of the visible group body at its slot, in this view's px. */
    private fun slot(a: Anchor = anchor): DockMath.Pt {
        val margin = (if (edgeGlow) EDGE_MARGIN_DP else DockMath.MARGIN_DP) * dp
        return DockMath.slot(a, width.toFloat(), height.toFloat(), dock.bodyW, dock.bodyH, margin)
    }

    /** Moves the group so its body's top-left is at [p]. */
    private fun dockAt(p: DockMath.Pt) {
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
            Edge.TOP -> DockMath.Pt(s.x, -dock.bodyH - dock.pad)
            Edge.BOTTOM -> DockMath.Pt(s.x, height + dock.pad)
        }
    }

    private fun slideOut() {
        val o = offscreen()
        dock.animate().cancel()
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

    private fun placePeek() {
        if (width == 0) return
        val edge = activeEdge()
        peek.edge = edge
        if (edgeGlow) {
            val pw = peek.measuredWidth.toFloat().takeIf { it > 0f } ?: (110 * dp)
            val ph = peek.measuredHeight.toFloat().takeIf { it > 0f } ?: (28 * dp)
            val m = EDGE_MARGIN_DP * dp
            val inset = 10 * dp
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
            publishDockBounds()
            return
        }
        val s = slot()
        val half = PEEK_VIEW_DP / 2f * dp
        val ringCy = s.y + RingView.RING_DP * dp / 2f
        val cx = s.x + dock.bodyW / 2f
        val m = DockMath.MARGIN_DP * dp + half
        when (edge) {
            Edge.LEFT -> { peek.x = -half; peek.y = ringCy.coerceIn(m, height - m) - half }
            Edge.RIGHT -> { peek.x = width - half; peek.y = ringCy.coerceIn(m, height - m) - half }
            Edge.TOP -> { peek.x = cx.coerceIn(m, width - m) - half; peek.y = -half }
            Edge.BOTTOM -> { peek.x = cx.coerceIn(m, width - m) - half; peek.y = height - half }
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
        val clear = next?.let { b -> RectF(b).apply { if (chip.visibility == View.VISIBLE) union(chip.x, chip.y, chip.x + chip.width, chip.y + chip.height) } }
        if (clear != lastClear) {
            lastClear = clear
            cb?.invoke(clear)
        }
    }

    private fun showChip(show: Boolean) {
        removeCallbacks(chipEnd)
        for (r in rings.values) r.highlighted = false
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
        // The slots depend on the screen size (first layout, or the window changing).
        post {
            if (mode == DockState.Mode.EXPANDED && !dock.dragging) place(animated = false)
            if (mode == DockState.Mode.COLLAPSED) placePeek()
        }
    }

    override fun onDetachedFromWindow() {
        runCatching { kiosk?.unregisterListener(themeChanged) }; kiosk = null
        removeCallbacks(tick)
        removeCallbacks(chipEnd)
        super.onDetachedFromWindow()
    }

    // ---------------------------------------------------------------- the group

    /**
     * The timer pills, rings, or board, with [pad] of room around them for halos/shadows (so nothing depends on a
     * parent not clipping). Takes the touches that land on the body and no others: a drag moves the group, a tap
     * shows "Hide timers".
     */
    private inner class Dock(context: Context) : FrameLayout(context) {
        var order: List<String> = emptyList()
        var dragging = false
        val pad: Float get() = (if (edgeGlow) PILL_PAD_DP else RingView.PAD_DP) * dp
        /** Size of the pills, rings+tags, or board without the room around them. */
        var bodyW = 0f; private set
        var bodyH = RingView.BODY_H_DP * dp; private set
        /** Three or more timers: the board, in place of the pills/rings (#691). */
        val board = BoardView(context).apply { visibility = View.GONE }
        private var stackPills = false
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f; private var downY = 0f
        private var startX = 0f; private var startY = 0f
        private var tapped: View? = null

        init { clipChildren = false; clipToPadding = false; outlineProvider = null; addView(board) }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val spec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            for (i in 0 until childCount) getChildAt(i).measure(spec, spec)
            val p = pad
            if (board.visibility == View.VISIBLE) {
                bodyW = board.measuredWidth.toFloat(); bodyH = board.measuredHeight.toFloat()
                setMeasuredDimension((bodyW + 2 * p).toInt(), (bodyH + 2 * p).toInt())
                return
            }
            if (edgeGlow) {
                val active = order.mapNotNull { pills[it] }.filter { it.visibility == View.VISIBLE }
                val gap = PILL_GAP_DP * dp
                val rowW = active.sumOf { it.measuredWidth } + max(0, active.size - 1) * gap
                val avail = (this@TimerOverlay.width - 2 * EDGE_MARGIN_DP * dp).takeIf { it > 0f } ?: Float.MAX_VALUE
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
                return
            }
            val n = order.size.coerceAtLeast(1)
            bodyW = n * RingView.RING_DP * dp + (n - 1) * GAP_DP * dp
            bodyH = RingView.BODY_H_DP * dp
            val h = rings.values.firstOrNull()?.measuredHeight ?: (p + bodyH).toInt()
            setMeasuredDimension((bodyW + 2 * p).toInt(), h)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val p = pad
            if (board.visibility == View.VISIBLE) {
                board.layout(p.toInt(), p.toInt(), p.toInt() + board.measuredWidth, p.toInt() + board.measuredHeight)
            } else if (edgeGlow) {
                val active = order.mapNotNull { pills[it] }.filter { it.visibility == View.VISIBLE }
                if (stackPills) {
                    // Put the soonest timer closest to the docked vertical edge (top when top-anchored, bottom when bottom-anchored).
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
                    val gap = PILL_GAP_DP * dp
                    for (pv in active) {
                        val y = p + bodyH - pv.measuredHeight
                        pv.layout(x.toInt(), y.toInt(), x.toInt() + pv.measuredWidth, y.toInt() + pv.measuredHeight)
                        x += pv.measuredWidth + gap
                    }
                }
            } else {
                val step = (RingView.RING_DP + GAP_DP) * dp
                order.forEachIndexed { i, id ->
                    val v = rings[id] ?: return@forEachIndexed
                    val x = (i * step).toInt() // the ring's own room overlaps its neighbours'
                    v.layout(x, 0, x + v.measuredWidth, v.measuredHeight)
                }
            }
            if (!dragging && mode == DockState.Mode.EXPANDED && changed) place(animated = false)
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
                    if (!dragging && hypot(dx, dy) > slop) startDrag()
                    if (dragging) {
                        val p = pad
                        val pt = DockMath.clamp(startX + p + dx, startY + p + dy,
                            this@TimerOverlay.width.toFloat(), this@TimerOverlay.height.toFloat(), bodyW, bodyH)
                        x = pt.x - p; y = pt.y - p
                        publishDockBounds()
                        guide.target = nearest()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) endDrag()
                    else if (e.actionMasked == MotionEvent.ACTION_UP && board.visibility == View.VISIBLE &&
                        board.hideBox.contains(e.x - board.left, e.y - board.top)) {
                        // The board's own "Hide": tucked into the edge at once.
                        showChip(false); state.hide(); refresh()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        val show = chip.visibility != View.VISIBLE
                        showChip(show)
                        if (show) {
                            when (val tv = tapped) {
                                is RingView -> tv.highlighted = true
                                is EdgePillView -> tv.highlighted = true
                            }
                        }
                    }
                }
            }
            return true
        }

        private fun itemAt(x: Float, y: Float): View? {
            if (edgeGlow) {
                return pills.values.firstOrNull {
                    it.visibility == View.VISIBLE && x >= it.left && x <= it.right && y >= it.top && y <= it.bottom
                }
            }
            val i = ((x - pad) / ((RingView.RING_DP + GAP_DP) * dp)).toInt()
            return order.getOrNull(i)?.let { rings[it] }
        }

        private fun nearest(): Anchor {
            val m = (if (edgeGlow) EDGE_MARGIN_DP else DockMath.MARGIN_DP) * dp
            return DockMath.nearest(x + pad, y + pad, this@TimerOverlay.width.toFloat(), this@TimerOverlay.height.toFloat(), bodyW, bodyH, m)
        }

        private fun startDrag() {
            dragging = true
            showChip(false)
            parent.requestDisallowInterceptTouchEvent(true)
            animate().cancel()
            alpha = 1f
            animate().scaleX(1.04f).scaleY(1.04f).setDuration(150).start()
            guide.groupW = bodyW; guide.groupH = bodyH
            guide.target = nearest()
            guide.show(true)
        }

        private fun endDrag() {
            dragging = false
            anchor = nearest()
            prefs.edit().putString(KEY_ANCHOR, anchor.name).apply()
            guide.show(false)
            val top = anchor.v < 0
            for (pv in pills.values) pv.litFromTop = top
            board.litFromTop = top
            order = DockMath.order(TimerBoard.timers, anchor).map { it.id }
            syncEdgeGlow(TimerBoard.timers, SystemClock.elapsedRealtime())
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
            val m = (if (edgeGlow) EDGE_MARGIN_DP else DockMath.MARGIN_DP) * dp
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

    /** "Hide timers" (with an arrow to the edge it tucks into) and a "Drag to move" tag. */
    private inner class HideChip(context: Context) : View(context) {
        var edge = Edge.RIGHT
        var below = false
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
        // Read as drawn: a new language shows at the next draw.
        private val label: String get() = T("timers.chip.hide")
        private val tagText: String get() = T("timers.chip.drag").uppercase(Language.locale)

        init {
            isClickable = true
            setOnClickListener { state.hide(); refresh() }
            outlineProvider = null
        }

        override fun onMeasure(w: Int, h: Int) {
            val cw = 12 * dp + 16 * dp + 8 * dp + text.measureText(label) + 16 * dp
            val tw = tag.measureText(tagText) + 16 * dp
            setMeasuredDimension(maxOf(cw, tw).toInt() + 1, (chipH + gap + tagH).toInt() + 1)
        }

        override fun onDraw(c: Canvas) {
            val cw = 12 * dp + 16 * dp + 8 * dp + text.measureText(label) + 16 * dp
            text.color = look.glassInk; tag.color = look.mu
            val chipTop = if (below) 0f else tagH + gap
            val tagTop = if (below) chipH + gap else 0f
            val cx = when (edge) { Edge.LEFT -> 0f; Edge.RIGHT -> width - cw; else -> (width - cw) / 2 }
            // Chip: theme-tinted glass, top highlight, 1 dp rim
            r.set(cx, chipTop, cx + cw, chipTop + chipH)
            bg.shader = null; bg.color = look.glass
            c.drawRoundRect(r, chipH / 2, chipH / 2, bg)
            bg.color = look.sheen
            c.drawRoundRect(r.left, r.top, r.right, r.top + chipH * 0.6f, chipH / 2, chipH / 2, bg)
            line.strokeWidth = 1 * dp
            if (edgeGlow) {
                line.alpha = 255
                line.shader = LinearGradient(
                    r.left, r.top, r.right, r.bottom,
                    intArrayOf(TimerLook.withAlpha(look.glowA, 0.44f), look.edge, TimerLook.withAlpha(look.glowB, 0.40f)),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
                )
            } else {
                line.shader = null; line.color = look.edge
            }
            r.inset(0.5f * dp, 0.5f * dp); c.drawRoundRect(r, chipH / 2, chipH / 2, line)
            line.shader = null
            // Arrow to the edge: "→|" turned to face it
            val ix = cx + 12 * dp; val iy = chipTop + (chipH - 16 * dp) / 2
            c.save()
            c.translate(ix + 8 * dp, iy + 8 * dp)
            c.rotate(when (edge) { Edge.RIGHT -> 0f; Edge.BOTTOM -> 90f; Edge.LEFT -> 180f; Edge.TOP -> 270f })
            val u = 16 * dp / 24f
            arrow.reset()
            arrow.moveTo(-7 * u, 0f); arrow.lineTo(5 * u, 0f)
            arrow.moveTo(1 * u, -5 * u); arrow.lineTo(6 * u, 0f); arrow.lineTo(1 * u, 5 * u)
            arrow.moveTo(8 * u, -8 * u); arrow.lineTo(8 * u, 8 * u)
            line.strokeWidth = 2 * dp; line.color = look.glassAccent
            c.drawPath(arrow, line)
            c.restore()
            val fm = text.fontMetrics
            c.drawText(label, ix + 16 * dp + 8 * dp, chipTop + chipH / 2 - (fm.ascent + fm.descent) / 2, text)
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
     * Hidden timers:
     * - **Edge glow mode:** a compact frosted glass pill chip (`PASTA  6:48`) hugging the docked edge above the quiet
     *   countdown beam; tapping expands the timers again.
     * - **Orb mode:** half an orb peeking from the edge, its rim an arc for the soonest timer's time left.
     */
    private inner class Peek(context: Context) : View(context) {
        var edge = Edge.RIGHT
            set(v) { if (v != field) { field = v; invalidate() } }
        var edgeGlow = true
            set(v) { if (v != field) { field = v; requestLayout(); invalidate() } }

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        private val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 10 * dp; typeface = Inter.typeface(context, Inter.MEDIUM, 10f); letterSpacing = 0.12f
        }
        private val timePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12 * dp; typeface = Inter.typeface(context, Inter.REGULAR, 12f); fontFeatureSettings = "tnum"
        }
        private val box = RectF()

        init {
            isClickable = true
            setOnClickListener { state.show(); refresh() }
            outlineProvider = null
        }

        override fun hasOverlappingRendering() = false

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            if (!edgeGlow) {
                val s = (PEEK_VIEW_DP * dp + 0.5f).toInt()
                setMeasuredDimension(s, s)
                return
            }
            val now = SystemClock.elapsedRealtime()
            val t = TimerBoard.timers.firstOrNull { it.active } ?: TimerBoard.timers.firstOrNull()
            val label = t?.label?.uppercase(Locale.getDefault())?.let {
                TextUtils.ellipsize(it, namePaint, 84 * dp, TextUtils.TruncateAt.END).toString()
            } ?: T("timers.unnamed").uppercase(Language.locale)
            val digits = t?.let { TimerBoard.format(it.secondsLeft(now)) } ?: "0:00"
            val w = 12 * dp + 6 * dp + 7 * dp + namePaint.measureText(label) + 7 * dp + timePaint.measureText(digits) + 12 * dp
            setMeasuredDimension(w.toInt() + 1, (28 * dp).toInt())
        }

        override fun onDraw(c: Canvas) {
            val now = SystemClock.elapsedRealtime()
            val t = TimerBoard.timers.firstOrNull { it.active } ?: TimerBoard.timers.firstOrNull() ?: return
            val l = look
            if (edgeGlow) {
                drawEdgePeek(c, t, now, l)
                return
            }
            val cx = width / 2f; val cy = height / 2f
            val r = PEEK_R_DP * dp
            paint.shader = null; paint.color = if (l.light) Color.argb(46, 16, 20, 32) else Color.argb(140, 0, 0, 0)
            c.drawCircle(cx, cy, r + 3 * dp, paint) // soft edge over the page
            paint.color = l.glass; c.drawCircle(cx, cy, r, paint)
            stroke.strokeWidth = 1 * dp; stroke.color = l.edge; c.drawCircle(cx, cy, r, stroke)
            val ar = r - 1.5f * dp
            box.set(cx - ar, cy - ar, cx + ar, cy + ar)
            stroke.strokeWidth = 2.5f * dp; stroke.color = l.track
            c.drawCircle(cx, cy, ar, stroke)
            // The visible half, from one end along to the other, scaled by the time left.
            val (start, dir) = when (edge) {
                Edge.RIGHT -> 90f to 1f
                Edge.LEFT -> -90f to 1f
                Edge.TOP -> 180f to -1f
                Edge.BOTTOM -> 180f to 1f
            }
            val left = t.remaining(now)
            stroke.color = if (t.active) TimerLook.withAlpha(l.glassAccent, 0.9f) else TimerLook.withAlpha(l.glassInk, 0.38f)
            if (left > 0f) c.drawArc(box, start, dir * 180f * left, false, stroke)
            // The core in the theme's light, inside the visible half
            val inward = 11 * dp
            val (dx, dy) = when (edge) { Edge.RIGHT -> -inward to 0f; Edge.LEFT -> inward to 0f; Edge.TOP -> 0f to inward; Edge.BOTTOM -> 0f to -inward }
            if (t.active) {
                paint.shader = RadialGradient(cx + dx, cy + dy, 9 * dp,
                    intArrayOf(TimerLook.withAlpha(l.a, 0.95f), TimerLook.withAlpha(l.a, 0.3f), TimerLook.withAlpha(l.a, 0f)),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(cx + dx, cy + dy, 9 * dp, paint)
                paint.shader = null
            }
        }

        private fun drawEdgePeek(c: Canvas, t: TimerBoard.Shown, now: Long, l: TimerLook) {
            val w = width.toFloat(); val h = height.toFloat()
            val rad = h / 2f
            box.set(0.5f * dp, 0.5f * dp, w - 0.5f * dp, h - 0.5f * dp)
            paint.shader = null; paint.color = l.glass; paint.alpha = if (l.light) 238 else 230
            c.drawRoundRect(box, rad, rad, paint)
            paint.alpha = 255
            stroke.strokeWidth = 1 * dp
            stroke.alpha = 255
            stroke.shader = LinearGradient(
                0f, 0f, w, h,
                intArrayOf(TimerLook.withAlpha(l.glowA, 0.45f), l.edge, TimerLook.withAlpha(l.glowB, 0.40f)),
                floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP,
            )
            c.drawRoundRect(box, rad, rad, stroke)
            stroke.shader = null

            // Small glowing theme dot on the left.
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
        const val PREFS = "timers"
        const val KEY_ANCHOR = "anchor"
        const val GAP_DP = 16f
        const val PILL_GAP_DP = GlassPill.BETWEEN_DP
        const val PILL_STACK_GAP_DP = 8f
        const val PILL_PAD_DP = 12f
        const val EDGE_MARGIN_DP = 18f
        const val PEEK_R_DP = 26f
        const val PEEK_VIEW_DP = 80f
        const val ORB_Y_DP = 162f
        const val ARRIVE_MS = 700L
        const val CHIP_MS = 4_000L
        /** The timers' light in the shared edge layer. */
        const val EDGE_OWNER = "timers"

        /** The edge the beam lights at [a] (edge-light rules, rule 4), as the edge layer names it. */
        fun beamSide(a: Anchor): Side = when (a.beamEdge) {
            Edge.TOP -> Side.TOP
            Edge.BOTTOM -> Side.BOTTOM
            Edge.LEFT -> Side.LEFT
            Edge.RIGHT -> Side.RIGHT
        }
    }
}
