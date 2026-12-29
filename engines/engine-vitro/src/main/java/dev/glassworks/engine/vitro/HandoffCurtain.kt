/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.engine.vitro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.SystemClock
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.glassworks.engine.vitro.cards.AnimatorScale
import dev.glassworks.engine.vitro.cards.IslandLoad
import dev.glassworks.engine.vitro.cards.setPaneTitle
import dev.glassworks.engine.vitro.data.HaText
import dev.glassworks.engine.vitro.theme.ResolvedTheme
import dev.glassworks.engine.vitro.theme.ThemeDefaults
import dev.glassworks.engine.vitro.ui.A11yRole
import dev.glassworks.engine.vitro.ui.CardSurface
import dev.glassworks.engine.vitro.ui.VitroAccess
import dev.glassworks.engine.vitro.ui.VitroFonts
import dev.glassworks.engine.vitro.ui.cssTypeface
import dev.glassworks.engine.vitro.ui.setGuardedClickListener
import dev.glassworks.engine.vitro.ui.setPanelTextSize
import dev.glassworks.i18n.Catalog
import dev.glassworks.platform.Platform
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter

private val T = Catalog("vitro")

/**
 * The hand-off between Vitro's native view and Home Assistant's frontend in the fallback page (#1892), so it reads as a
 * deliberate step and not as the app starting over.
 *
 * The fallback page sits under the native view in the engine's container: the native view is raised over it
 * ([NATIVE_Z], without a shadow) and the veil over both, whatever their order among the container's children. Going to HA's frontend ([forward]), the native
 * view stays on screen over the page while it loads, and after [VEIL_DELAY_MS] a veil over it says what is opening
 * ("Opening Energy") under the Glassworks mark. From when the veil is solid until HA's page is ready, nothing here draws a
 * frame: the native view under it isn't drawn and stops its work ([forward]'s `rest`), and the veil stands still. HA's page
 * needs the whole panel to load, the GPU too: a moving mark alone cost it 3 to 4 s on the Shelly XL. When the page can be used ([reveal], as
 * [HandoffTrip] tells), the native view and the veil fade out over it: there is never a blank frame, nor HA's own launch
 * screen. A page ready within [VEIL_DELAY_MS] gets no veil and no fade, only the cut. A long wait gets a way out
 * ([CANCEL_AFTER_MS]) and a word ([SLOW_AFTER_MS]), in room kept for them from the start, so nothing moves. Coming back ([back]), the native view fades in over HA's page
 * before that page goes. Under reduced motion ("Remove animations", [AnimatorScale]) the veil
 * shows at once, and both ways cut. The native view never covers a page that says nothing for more than [CAP_MS], nor one whose
 * HA is starting ([loading]) for more than [LAUNCH_CAP_MS].
 *
 * Each [forward] and [back] takes what to do once the native view is fully gone or fully back ([settle]): the engine's
 * own layer change, which this only times. A new step settles a return under way first; a hand-off replaced before
 * its page was ready is dropped instead, the native view still covering. Main thread.
 */
internal class HandoffCurtain(
    private val container: FrameLayout,
    private val native: View,
    private val main: Handler,
    /** The veil's colors, read as it comes up. */
    private val look: () -> HandoffLook,
    private val animating: (Context) -> Boolean = AnimatorScale::animating,
    private val now: () -> Long = SystemClock::uptimeMillis,
) {
    enum class Step { IDLE, OPENING, REVEALING, RETURNING }

    /** Where the hand-off is: idle, waiting for HA's page to be ready, fading the native view out, or fading it back in. */
    var step: Step = Step.IDLE
        private set

    /** True while the native view still covers HA's page on its way out: the page is loading behind it. */
    val covering: Boolean get() = step == Step.OPENING || step == Step.REVEALING
    val returning: Boolean get() = step == Step.RETURNING

    /** The veil, while one is up (tests and mockups). */
    internal var veil: HandoffVeil? = null
        private set

    private var settle: (() -> Unit)? = null
    /** What runs as the native view starts to fade out over HA's page ([forward]'s `beforeFade`). */
    private var fadeStart: (() -> Unit)? = null
    /** What undoes [fadeStart] when a fade it began is called off ([forward]'s `fadeCancelled`). */
    private var fadeUndo: (() -> Unit)? = null
    /** What stops under the solid veil ([forward]'s `rest`), and whether it has: the native view isn't drawn then. */
    private var rest: (() -> Unit)? = null
    private var resting = false
    private var startedAt = 0L
    /** What the veil says is opening, and what its Cancel does ([forward]); null: nowhere to go back to, so no Cancel. */
    private var title: String? = null
    private var cancel: (() -> Unit)? = null
    private val focus = HandoffFocus(container)

    /** The fade under way, stepped on the curtain's own clock ([now]) a frame at a time; null when none. */
    private var fade: Runnable? = null

    init {
        native.outlineProvider = null
        native.translationZ = NATIVE_Z
    }

    private val showVeil = Runnable { if (step == Step.OPENING && veil == null) addVeil() }
    private val offerCancel = Runnable { if (step == Step.OPENING && cancel != null) veil?.offerCancel() }
    private val saySlow = Runnable { if (step == Step.OPENING) veil?.saySlow() }
    private val cap = Runnable { reveal() }
    private val settled = Runnable { reveal() }

    /** The wait starts (over): the veil unless it's up already, its Cancel, its word on a slow page, and the end of it. */
    private fun startWait() {
        stopWait()
        startedAt = now()
        if (veil == null) main.postDelayed(showVeil, VEIL_DELAY_MS)
        main.postDelayed(offerCancel, CANCEL_AFTER_MS)
        main.postDelayed(saySlow, SLOW_AFTER_MS)
        main.postDelayed(cap, CAP_MS)
    }

    private fun stopWait() = listOf(showVeil, offerCancel, saySlow, cap, settled).forEach(main::removeCallbacks)

    /** A page that said it can be used starts over before [reveal]'s `settleMs` were up: the next one is waited for. */
    fun startsOver() = main.removeCallbacks(settled)

    /** HA is starting in the page: it's on its way, and may take up to [LAUNCH_CAP_MS]. */
    fun loading() {
        if (step != Step.OPENING) return
        main.removeCallbacks(cap)
        main.postDelayed(cap, (LAUNCH_CAP_MS - (now() - startedAt)).coerceAtLeast(0L))
    }

    /**
     * HA's frontend takes the page: the native view (shown now when [nativeShown]) stays over it until [reveal], and
     * [settle] runs when it has gone. With the native view not on screen (a page after another of HA's), at once.
     * [beforeFade] runs as it starts to fade out: what can't fade with it (the islands' surfaces) goes then, and
     * [fadeCancelled] brings it back when another page calls that fade off and the native view covers again. [rest] stops
     * the native view's own work, once the veil hides it whole; whoever shows it again starts that work again. [title] is
     * what opens, as people know it (null: just a page), and [cancel] goes back to the native view (null: there's none
     * to go back to).
     */
    fun forward(
        nativeShown: Boolean, title: String? = null, cancel: (() -> Unit)? = null, beforeFade: () -> Unit = {}, fadeCancelled: () -> Unit = {},
        rest: () -> Unit = {}, settle: () -> Unit,
    ) {
        this.title = title
        this.cancel = cancel
        // Another page before this one was ready: the native view keeps covering, and the hide is the new step's to run.
        // A return under way completes first (HA's page goes and starts over), then the native view covers the new one.
        if (covering) {
            // Its veil stays up (no flicker), the native view and the veil back at full, and the cap starts over.
            fade?.let { f -> fade = null; main.removeCallbacks(f) }
            // A fade under way is called off: what its start took away comes back with the cover.
            if (step == Step.REVEALING) fadeUndo?.invoke()
            this.settle = settle
            this.rest = rest
            fadeStart = beforeFade
            fadeUndo = fadeCancelled
            step = Step.OPENING
            // The new page's own wait: ready as quickly, it cuts in too.
            startWait()
            native.alpha = 1f
            veil?.let { it.alpha = 1f; it.again(title, cancel != null); veilIsSolid() }
            return
        }
        finish()
        if (!nativeShown) return settle()
        focus.block()
        this.settle = settle
        this.rest = rest
        fadeStart = beforeFade
        fadeUndo = fadeCancelled
        step = Step.OPENING
        native.alpha = 1f
        startWait()
    }

    /**
     * HA's page can be used (or it failed, or went: it never stays hidden behind the native view). A page as
     * quick as [VEIL_DELAY_MS] cuts in; a slower one fades in from under the native view and the veil. [settleMs] later when
     * the page's last frame may still be on its way to the glass: counted here, where the thread is free, not on the page's.
     */
    fun reveal(settleMs: Long = 0L) {
        if (step != Step.OPENING) return
        if (settleMs > 0L) {
            main.removeCallbacks(settled)
            main.postDelayed(settled, settleMs.coerceAtMost(SETTLE_MAX_MS))
            return
        }
        stopWait()
        if (now() - startedAt < VEIL_DELAY_MS || !animating(container.context)) return finish()
        step = Step.REVEALING
        fadeStart?.invoke()
        fadeStart = null
        animate(from = 1f, to = 0f, FADE_MS) { a ->
            native.alpha = a
            veil?.alpha = minOf(veil?.alpha ?: 0f, a)
        }
    }

    /**
     * Back from HA's frontend to the native view, shown now (at its own place under nothing): it fades in over HA's
     * page ([fallbackShown]), and [settle] (the page goes) runs once it's in. Without the page on screen, or under
     * reduced motion, at once.
     */
    fun back(fallbackShown: Boolean, settle: () -> Unit) {
        // Back before HA's page was ready: the native view never left, so nothing fades, and the hide it was waiting
        // to run is dropped. A return under way completes first: its page goes and starts over.
        val wasCovering = covering
        if (resting) native.visibility = View.VISIBLE
        finish(runSettle = step == Step.RETURNING)
        if (!fallbackShown || wasCovering || !animating(container.context)) {
            native.alpha = 1f
            return settle()
        }
        this.settle = settle
        step = Step.RETURNING
        native.alpha = 0f
        animate(from = 0f, to = 1f, FADE_MS) { a -> native.alpha = a }
    }

    /** Ends what runs now: the native view at full alpha, no veil, and the step's [settle] run unless [runSettle] is false. */
    fun finish(runSettle: Boolean = true) {
        stopWait()
        fade?.let { f -> fade = null; main.removeCallbacks(f) }
        veil?.let(container::removeView)
        veil = null
        val s = settle
        settle = null
        fadeStart = null
        fadeUndo = null
        rest = null
        resting = false
        step = Step.IDLE
        native.alpha = 1f
        focus.open()
        if (runSettle) s?.invoke()
        focus.giveBack()
    }

    private fun addVeil() {
        val v = HandoffVeil(container.context, look()) {
            // Once HA's page is coming in there's nothing left to cancel: it would step back inside that page.
            if (step == Step.OPENING) cancel?.invoke()
        }
        v.say(title)
        veil = v
        v.translationZ = NATIVE_Z * 2
        container.addView(v, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (animating(container.context)) {
            animate(from = 0f, to = 1f, VEIL_FADE_IN_MS, end = ::veilIsSolid) { a -> v.alpha = a }
        } else {
            veilIsSolid()
        }
    }

    /**
     * Nothing of the native view shows through any more: it isn't drawn until it's back ([back]) and its work stops.
     * Invisible, not gone, so that a Cancel shows it as it was laid out.
     */
    private fun veilIsSolid() {
        if (step != Step.OPENING || resting) return
        resting = true
        native.visibility = View.INVISIBLE
        rest?.invoke()
    }

    /** Steps [each] from [from] to [to] over [ms], a frame at a time, in place of a fade under way, then [end]s it. */
    private fun animate(from: Float, to: Float, ms: Long, end: () -> Unit = { finish() }, each: (Float) -> Unit) {
        val start = now()
        val frame = object : Runnable {
            override fun run() {
                if (fade !== this) return
                val t = ((now() - start).toFloat() / ms).coerceIn(0f, 1f)
                // Decelerating, as Android's fades do.
                val eased = 1f - (1f - t) * (1f - t)
                each(from + (to - from) * eased)
                if (t >= 1f) {
                    fade = null
                    end()
                } else {
                    main.postDelayed(this, FRAME_MS)
                }
            }
        }
        fade = frame
        each(from)
        main.postDelayed(frame, FRAME_MS)
    }

    companion object {
        /** A page ready sooner gets no veil: it simply cuts in. */
        const val VEIL_DELAY_MS = 150L
        const val VEIL_FADE_IN_MS = 200L
        /** The native view's fade, out over HA's page or back in over it. */
        const val FADE_MS = 250L
        /** The longest the native view covers a page that says nothing (one without the helper). */
        const val CAP_MS = 10_000L
        /** And one where HA is starting, as long as the app's own start waits for it (a cold load on the S1). */
        const val LAUNCH_CAP_MS = 45_000L
        /** A wait this long gets a Cancel: a kiosk may have no Back button. A quick page never flashes one. */
        const val CANCEL_AFTER_MS = 2_000L
        /** A wait this long says so. */
        const val SLOW_AFTER_MS = 8_000L
        /** The most a page may ask for after its `ready`, until its frame is on the glass (content.js asks 150 ms). */
        const val SETTLE_MAX_MS = 1_000L
        /** A fade's step: one display frame. */
        const val FRAME_MS = 16L
        /** The native view's Z over the fallback page (px; no outline, so no shadow). */
        const val NATIVE_Z = 1f
    }
}

/**
 * The veil's colors, the theme's own, so its words read on its ground in any theme. The ground is always solid: what
 * shows through a picture, a gradient or a see-through background is the dashboard, under the words. Home Assistant's
 * own background stands in for one of those, and black or white for a text made for the picture and lost without it.
 */
internal data class HandoffLook(val ground: Int, val ink: Int, val muted: Int) {
    companion object {
        /** How solid the ground is over the native view. */
        private const val OPACITY = 1f

        fun of(theme: ResolvedTheme): HandoffLook {
            val own = theme.backgroundColor.takeIf { Color.alpha(it) == 0xFF }
            val ground = own ?: ThemeDefaults.color("primary-background-color", theme.dark) ?: if (theme.dark) Color.BLACK else Color.WHITE
            fun readable(color: Int): Int {
                val solid = color or (0xFF shl 24)
                if (Themes.contrast(solid, ground) >= READABLE) return solid
                return if (Themes.contrast(Color.WHITE, ground) > Themes.contrast(Color.BLACK, ground)) Color.WHITE else Color.BLACK
            }
            return HandoffLook(CardSurface.withAlpha(ground, OPACITY), readable(theme.primaryTextColor), readable(theme.secondaryTextColor))
        }

        /** WCAG's least contrast for large text. HA's own secondary text is at 5.6 or more. */
        private const val READABLE = 3.0
    }
}

/**
 * The veil over the native view while HA's page loads: the theme's ground, the Glassworks mark ([GlassMarkView]) and what
 * is opening. Under it, a word on a slow page and a Cancel, whose room is there from the start. It takes every touch, so
 * nothing on the native view under it can be pressed on the way out ([HandoffFocus] has the keys and TalkBack). Nothing in
 * it moves: each frame it drew would be taken from HA's page.
 */
internal class HandoffVeil(context: Context, look: HandoffLook, onCancel: () -> Unit = {}) : FrameLayout(context) {
    private val dp = resources.displayMetrics.density
    private val column = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    val label: TextView
    val slow: TextView
    val cancel: TextView

    init {
        setBackgroundColor(look.ground)
        column.addView(GlassMarkView(context, look.ink), LinearLayout.LayoutParams((56 * dp).toInt(), (56 * dp).toInt()))
        label = line(16f, look.muted, 16f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }
        slow = line(13f, look.muted, 8f).apply { text = T("vitro.handoff.slow"); visibility = INVISIBLE; accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE }
        cancel = line(15f, look.ink, 16f).apply {
            text = HaText.ui("ui.common.cancel").ifBlank { T("vitro.handoff.cancel") }
            setPadding((22 * dp).toInt(), (14 * dp).toInt(), (22 * dp).toInt(), (14 * dp).toInt())
            minHeight = (48 * dp).toInt()
            background = GradientDrawable().apply {
                cornerRadius = 24 * dp
                setStroke(dp.toInt().coerceAtLeast(1), CardSurface.withAlpha(look.ink, 0.4f))
            }
            VitroAccess.role(this, A11yRole.BUTTON)
            isFocusable = true
            setGuardedClickListener { onCancel() }
            visibility = INVISIBLE
        }
        addView(column, LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER).apply { val side = (24 * dp).toInt(); setMargins(side, 0, side, 0) })
        say(null)
    }

    private fun line(sizeSp: Float, color: Int, topDp: Float) = TextView(context).apply {
        setPanelTextSize(sizeSp)
        setTextColor(color)
        cssTypeface = VitroFonts.typeface(context, Inter.REGULAR, sizeSp)
        includeFontPadding = false
        gravity = Gravity.CENTER
        column.addView(this, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = (topDp * dp).toInt() })
    }

    /** What is opening: [title], or just a page. */
    fun say(title: String?) {
        label.text = if (title == null) T("vitro.handoff.opening_page") else T("vitro.handoff.opening", "name" to title)
        // TalkBack says it as the veil comes up, and again when it changes.
        if (!setPaneTitle(label.text) && isAttachedToWindow) announceForAccessibility(label.text)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!Platform.hasAccessibilityPaneTitle) announceForAccessibility(label.text)
    }

    /** Another page while the veil is up: it isn't slow yet, and a Cancel already there stays while it can cancel. */
    fun again(title: String?, cancellable: Boolean) {
        say(title)
        slow.visibility = INVISIBLE
        if (!cancellable) cancel.visibility = INVISIBLE
    }

    fun offerCancel() {
        if (appear(cancel) && !isInTouchMode) cancel.requestFocus()
    }

    fun saySlow() {
        // The words were there, unseen, to keep their room: said again, TalkBack reads them.
        if (appear(slow)) slow.text = slow.text
    }

    private fun appear(view: View): Boolean {
        if (view.visibility == VISIBLE) return false
        view.visibility = VISIBLE
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = true
}

/**
 * The Glassworks mark (glassworks.dev/brand `mark-on-dark.svg`, `mark-on-light.svg`): three panes of glass, the top one
 * lit sky to violet, the two under it outlined in [ink] at 45% and 20%.
 */
internal class GlassMarkView(context: Context, private val ink: Int) : View(context) {
    private val panes = PANES.map { parse(it) }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = Paint.Join.ROUND
    }
    private val lit = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        // The lit gradient's 0,0 → 1,1 box over the mark's 120 units.
        shader = LinearGradient(12.6f, 13.6f, 107.4f, 106.4f, SKY, VIOLET, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val scale = minOf(width, height) / 120f
        canvas.save()
        canvas.translate((width - 120f * scale) / 2f, (height - 120f * scale) / 2f)
        canvas.scale(scale, scale)
        // Bottom pane first, top pane last: the order of the SVG's paths.
        OUTLINE.forEachIndexed { i, outline ->
            stroke.color = Color.argb((255 * outline).toInt(), ink shr 16 and 0xFF, ink shr 8 and 0xFF, ink and 0xFF)
            canvas.drawPath(panes[i], stroke)
        }
        canvas.drawPath(panes.last(), lit)
        canvas.restore()
    }

    companion object {
        private val SKY = 0xFF38BDF8.toInt()
        private val VIOLET = 0xFFA78BFA.toInt()

        /** The two outlined panes' opacity, bottom to top; the pane over them is the lit one. */
        private val OUTLINE = floatArrayOf(0.2f, 0.45f)

        /** The mark's three panes, bottom to top, from `mark-on-dark.svg` (only M, L and Z). */
        private val PANES = listOf(
            "M104.17 74.50L105.54 75.46L106.56 76.56L107.18 77.76L107.40 79.00L107.18 80.24L106.56 81.44L105.54 82.54L104.17 83.50L67.79 104.50L66.12 105.29L64.22 105.88L62.15 106.24L60.00 106.36L57.85 106.24L55.78 105.88L53.88 105.29L52.21 104.50L15.83 83.50L14.46 82.54L13.44 81.44L12.82 80.24L12.60 79.00L12.82 77.76L13.44 76.56L14.46 75.46L15.83 74.50L52.21 53.50L53.88 52.71L55.78 52.12L57.85 51.76L60.00 51.64L62.15 51.76L64.22 52.12L66.12 52.71L67.79 53.50Z",
            "M104.17 55.50L105.54 56.46L106.56 57.56L107.18 58.76L107.40 60.00L107.18 61.24L106.56 62.44L105.54 63.54L104.17 64.50L67.79 85.50L66.12 86.29L64.22 86.88L62.15 87.24L60.00 87.36L57.85 87.24L55.78 86.88L53.88 86.29L52.21 85.50L15.83 64.50L14.46 63.54L13.44 62.44L12.82 61.24L12.60 60.00L12.82 58.76L13.44 57.56L14.46 56.46L15.83 55.50L52.21 34.50L53.88 33.71L55.78 33.12L57.85 32.76L60.00 32.64L62.15 32.76L64.22 33.12L66.12 33.71L67.79 34.50Z",
            "M104.17 36.50L105.54 37.46L106.56 38.56L107.18 39.76L107.40 41.00L107.18 42.24L106.56 43.44L105.54 44.54L104.17 45.50L67.79 66.50L66.12 67.29L64.22 67.88L62.15 68.24L60.00 68.36L57.85 68.24L55.78 67.88L53.88 67.29L52.21 66.50L15.83 45.50L14.46 44.54L13.44 43.44L12.82 42.24L12.60 41.00L12.82 39.76L13.44 38.56L14.46 37.46L15.83 36.50L52.21 15.50L53.88 14.71L55.78 14.12L57.85 13.76L60.00 13.64L62.15 13.76L64.22 14.12L66.12 14.71L67.79 15.50Z",
        )

        /** An SVG path of straight lines only (M, L, Z) as a [Path]. */
        internal fun parse(d: String): Path {
            val path = Path()
            Regex("([MLZ])\\s*([-\\d.]+)?\\s*([-\\d.]+)?").findAll(d).forEach { m ->
                when (m.groupValues[1]) {
                    "M" -> path.moveTo(m.groupValues[2].toFloat(), m.groupValues[3].toFloat())
                    "L" -> path.lineTo(m.groupValues[2].toFloat(), m.groupValues[3].toFloat())
                    "Z" -> path.close()
                }
            }
            return path
        }
    }
}

/**
 * Android 6 to 9 can keep a SurfaceView alive under a hidden parent, and a SurfaceView cannot fade
 * with its parent during hand-off. Hide the surface itself while the other page is in front. Leave
 * surfaces that were already hidden by unrelated code alone.
 */
internal class IslandSurfaces {
    private val hidden = LinkedHashMap<SurfaceView, SurfaceHolder.Callback>()
    private val loads = LinkedHashSet<IslandLoad>()

    /** True from right before Home Assistant's fallback page shows until its view is actually hidden. */
    var fallbackVisible: Boolean = false
        private set

    fun prepare(page: View, hide: Boolean = false) {
        page.setTag(R.id.vitro_island_surfaces, this)
        if (hide) hide(page)
    }
    fun track(load: IslandLoad) { loads += load }
    fun untrack(load: IslandLoad) { loads -= load }

    fun fallbackShowing() {
        if (fallbackVisible) return
        fallbackVisible = true
        if (loads.isEmpty()) return
        loads.toList().forEach { it.fallbackChanged() }
    }

    fun fallbackHidden() {
        if (!fallbackVisible) return
        fallbackVisible = false
        if (loads.isEmpty()) return
        loads.toList().forEach { it.fallbackChanged() }
    }

    fun hide(root: View) {
        if (root is SurfaceView && (root.visibility == View.VISIBLE || IslandLoad.hidesSurface(root))) {
            hidden.getOrPut(root) { watch(root) }
            root.setTag(R.id.vitro_surface_curtain, this)
            if (root.visibility == View.VISIBLE) {
                root.visibility = View.INVISIBLE
                IslandLoad.surfaceShown(root, false)
            }
        } else if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) hide(root.getChildAt(i))
        }
    }

    // GeckoView.requestNewSurface posts a visibility toggle after a failed compositor resume. It can run
    // after hide(). Wait for the replacement surface's callbacks to finish before hiding it again.
    private fun watch(view: SurfaceView) = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            view.post {
                if (hidden[view] === this && view.visibility == View.VISIBLE) view.visibility = View.INVISIBLE
            }
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
        override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
    }.also { view.holder.addCallback(it) }

    fun show() = release(restore = true)

    /** Another server's surfaces, or a page that's gone. */
    fun forget(clearFallback: Boolean = false) {
        if (clearFallback) fallbackHidden()
        release(restore = false)
    }

    private fun release(restore: Boolean) {
        if (hidden.isEmpty()) return
        val entries = hidden.entries.toList()
        hidden.clear()
        for ((view, callback) in entries) {
            view.holder.removeCallback(callback)
            if (view.getTag(R.id.vitro_surface_curtain) === this) view.setTag(R.id.vitro_surface_curtain, null)
            if (restore && !IslandLoad.restoreSurface(view)) {
                if (view.visibility == View.INVISIBLE) {
                    // Mark shown before setVisibility: Android can invoke surfaceChanged synchronously inside it.
                    IslandLoad.surfaceShown(view, true)
                    view.visibility = View.VISIBLE
                } else {
                    IslandLoad.surfaceShown(view, view.visibility == View.VISIBLE)
                }
            }
        }
    }

    /** How many it hides now (tests). */
    internal val count: Int get() = hidden.size
    /** How many live island loads are tracked (tests). */
    internal val trackedCount: Int get() = loads.size

    companion object {
        fun isHeld(surface: View): Boolean = surface.getTag(R.id.vitro_surface_curtain) != null
    }
}
