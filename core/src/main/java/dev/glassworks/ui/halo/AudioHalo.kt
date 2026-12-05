/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.ui.halo

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.glassworks.edge.EdgeClaim
import dev.glassworks.edge.EdgeLights
import dev.glassworks.edge.Rank
import dev.glassworks.edge.Stretch
import dev.glassworks.frame.Input
import dev.glassworks.theme.Themes
import dev.glassworks.ui.Inter
import dev.glassworks.ui.PlayerGlyphs
import dev.glassworks.ui.PlayerLook
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The audio halo (the approved design, NOTES.md): while audio with no picture plays, the bottom edge glows softly in the
 * theme's two lights ([HaloLight], drawn in [EdgeLights]); that's all that shows for as long as it plays.
 *
 * - **Peek.** A start or a track change raises a small pill above the glow for 4 s: the cover, the title, the artist.
 *   The first one on a panel says "Pull up for controls" instead of the artist, once.
 * - **Tab and sheet.** A glass tab sits in the middle of the glow. Drag it up (or tap it) and a glass sheet rises with
 *   the controls this source can carry out ([Content.controls]), its top edge lit while it plays. It follows the
 *   finger, opens past 35 % or on a flick, and goes back down on a drag down, a tap outside (which only closes), or by
 *   itself 8 s after the last touch (20 s while paused).
 * - **Mirror** (no touch): no tab and no sheet. A larger peek rises by itself on a start and a track change, for 6 s,
 *   and stays while it's paused.
 * - **Around it.** The tab's touch area keeps 16 dp clear of the timers ([EdgeLights.dockBounds]) and slides aside when
 *   they sit at the bottom middle. A wake word or a Timer done closes the sheet; Timer done also hides the tab and the
 *   peek while it shows. Touches outside the tab, and outside the sheet while it's closed, reach the dashboard.
 *
 * The pane hands it what plays ([update]) and what its buttons do ([controls]); the halo never knows the source. The
 * host layer raises itself while the sheet is open ([onRaised]: 13 dp, else 11.5 dp). Main thread.
 */
@SuppressLint("ViewConstructor")
class AudioHalo(context: Context, private val owner: String) : FrameLayout(context) {

    /** The source's glyph on the sheet's chip. */
    enum class Icon { HOME, SPEAKERS, PHONE, CAST }

    /** What the sheet can offer. Only what the source can carry out today is drawn: no disabled buttons. */
    enum class Control { PLAY_PAUSE, SKIP, SEEK, PREVIOUS_NEXT, CLOSE }

    /**
     * What plays. A new [key] is a new track: it peeks. [source] and [sourceDetail] make the chip ("Music Assistant ·
     * Kitchen"); [controlledFrom] finishes "Pause and skip from …" on a sheet with no transport, and the Mirror's
     * footnote. [durationMs] 0 means no length is known (no timeline); [live] shows Live instead.
     */
    data class Content(
        val key: String,
        val title: String,
        val subtitle: String = "",
        val cover: Bitmap? = null,
        val source: String,
        val sourceDetail: String = "",
        val icon: Icon = Icon.HOME,
        val playing: Boolean = true,
        val loading: Boolean = false,
        val error: Boolean = false,
        val live: Boolean = false,
        val durationMs: Long = 0,
        val controls: Set<Control> = emptySet(),
        val controlledFrom: String = source,
    )

    /** What the sheet's buttons do. Main thread. */
    interface Controls {
        fun playPause() {}
        /** Plays a failed item again (the Play button while [Content.error]). */
        fun retry() {}
        fun seekBy(deltaMs: Long) {}
        fun seekTo(ms: Long) {}
        fun previous() {}
        fun next() {}
        fun close() {}
        /** Where playback is now, ms, or -1 when unknown. */
        fun positionMs(): Long = -1
    }

    /** The panel's volume, as the sheet's slider moves it. */
    interface Volume {
        val level: Float
        val muted: Boolean
        fun set(level: Float)
        fun mute(on: Boolean)
    }

    var input: Input = Input.TOUCH
        set(v) { field = v; sync() }
    var theme: () -> Themes.Pick = { Themes.DEFAULT }
    var controls: Controls? = null
    var volume: Volume? = null
    var now: () -> Long = SystemClock::uptimeMillis
    /** Whether animations run: the system's animator scale, unless a test says. */
    var motion: () -> Boolean = { HaloLight.animatorsOn(context) }
        set(v) { field = v; light.motion = v }
    /** The sheet opened (true) or closed: the host layer rises to 13 dp meanwhile, and drops back to 11.5 dp. */
    var onRaised: (Boolean) -> Unit = {}

    /** The music's loudness, 0 to 1, or null when the source gives none: the light breathes with it. */
    var level: () -> Float?
        get() = light.level
        set(v) { light.level = v }

    /** The light, which lives in [lights] once there is one. */
    val light = HaloLight(context)

    /** The shared edge layer: the halo's light goes there, and it hears the timers, Spark and Timer done from it. */
    var lights: EdgeLights? = null
        set(v) {
            if (v === field) return
            field?.removeListener(lightsChanged)
            field?.remove(owner)
            field = v
            v?.add(owner, light)
            v?.addListener(lightsChanged)
            claim()
            sync()
        }

    private val lightsChanged: () -> Unit = {
        if (done || spark) close(animated = true)
        sync()
    }

    private val d = resources.displayMetrics.density
    private fun dp(v: Float) = v * d
    private fun sp(v: Float) = v * resources.displayMetrics.scaledDensity

    private var content: Content? = null
    private var look = PlayerLook(Themes.DEFAULT.palette)
    private var palette: Themes.Palette? = null
    private var pool: Bitmap? = null

    /** How far the sheet is up: 0 closed, 1 open, a little past 1 while pulled past the top. */
    var sheet = 0f
        private set(v) {
            field = v
            light.gathered = v
            tab.alpha = (1f - v).coerceIn(0f, 1f)
            val raised = v > 0f
            if (raised != wasRaised) { wasRaised = raised; onRaised(raised); isClickable = raised }
            invalidate()
        }
    private var wasRaised = false
    private var sheetAnim: ValueAnimator? = null
    private var lastTouch = 0L
    private var peekAt = -1L
    private var peekHint = false

    private val tab = Tab(context)
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val openEase = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    private val closeEase = PathInterpolator(0.4f, 0f, 0.6f, 1f)
    private val ticker = Runnable { tick() }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glyphText = Paint(Paint.ANTI_ALIAS_FLAG)
    private val poolPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val r = RectF()
    private val r2 = RectF()
    private val parts = HashMap<Part, RectF>()

    /** The parts of the sheet a touch can land on. */
    enum class Part { SHEET, GRAB, PLAY, BACK, FORWARD, PREVIOUS, NEXT, CLOSE, RAIL, MUTE, VOLUME }

    /** Where [part] was in the last draw, or null if it wasn't drawn. */
    fun rect(part: Part): RectF? = parts[part]?.let(::RectF)

    /** Whether the peek shows now. */
    val peeking: Boolean get() = peekShown(now())

    init {
        setWillNotDraw(false)
        clipChildren = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(tab, LayoutParams(dp(HaloMath.TOUCH_W_DP).toInt(), dp(HaloMath.TOUCH_H_DP).toInt(), android.view.Gravity.BOTTOM or android.view.Gravity.START))
        tab.visibility = GONE
        visibility = GONE
        light.motion = motion
    }

    private val done get() = lights?.timerDone == true
    private val spark get() = lights?.sparkShowing == true
    private val touch get() = input == Input.TOUCH

    /** What plays now, or null when nothing does (the halo goes out). Main thread. */
    fun update(c: Content?) {
        val before = content
        content = c
        val p = runCatching { theme().palette }.getOrDefault(Themes.DEFAULT.palette)
        val restyled = p != palette
        if (restyled) {
            palette = p
            look = PlayerLook(p)
            light.look(p)
            pool = light.poolBitmap
            poolPaint.xfermode = if (look.light) null else PorterDuffXfermode(PorterDuff.Mode.ADD)
        }
        if (c == before && !restyled) { tick(); return } // the same, again (a pane's ticker): only the clock moves
        if (c == null) {
            close(animated = false)
            peekAt = -1
        } else if (before == null || before.key != c.key) {
            peek()
        }
        light.show(when {
            c == null -> HaloLight.State.OFF
            c.playing && !c.error -> HaloLight.State.PLAYING
            else -> HaloLight.State.PAUSED
        })
        if (c != null && before?.playing != c.playing && sheet >= 1f) lastTouch = now() // paused or played: the wait restarts
        claim()
        sync()
    }

    /** The theme changed: draw again in it. */
    fun refresh() = update(content)

    /** Back closes the sheet. */
    fun back(): Boolean {
        if (sheet <= 0f) return false
        close(animated = true)
        return true
    }

    /** Whether the sheet is open, or opening. */
    val isOpen: Boolean get() = sheet > 0f

    /** The tab's center along the bottom, px (what the tests and the mockups aim at). */
    fun tabCenterX(): Float = dp(HaloMath.tabCenter(width / d, height / d, lights?.dockBounds?.let { scaled(it, 1f / d) }))

    fun release() {
        removeCallbacks(ticker)
        sheetAnim?.cancel()
        lights = null
    }

    private fun claim() {
        val l = lights ?: return
        l.claim(owner, if (content != null) EdgeClaim(Rank.HALO, Stretch.HALO) else null)
    }

    private fun peek() {
        if (sheet > 0f) return
        peekAt = now()
        peekHint = touch && !prefs.getBoolean(KEY_HINTED, false)
        if (peekHint) prefs.edit().putBoolean(KEY_HINTED, true).apply()
    }

    /** Puts the tab where it goes and shows or hides it, and keeps the clock ticking while anything moves. */
    private fun sync() {
        val c = content
        visibility = if (c == null) GONE else VISIBLE
        val showTab = c != null && touch && !done
        tab.visibility = if (showTab) VISIBLE else GONE
        if (showTab) {
            placeTab()
            tab.contentDescription = "$NOW_PLAYING: ${c!!.title}. $OPEN_CONTROLS"
            tab.invalidate()
        }
        contentDescription = c?.let { "$CONTROLS_FOR ${it.title}" }
        invalidate()
        tick()
    }

    // --- the clock: the peek's entrance and exit, the timeline, the spinner, the sheet's wait

    private fun tick() {
        removeCallbacks(ticker)
        val c = content ?: return
        val t = now()
        if (sheet >= 1f && sheetAnim == null && !dragging && touch) {
            val wait = if (c.playing) IDLE_MS else IDLE_PAUSED_MS
            if (t - lastTouch >= wait) close(animated = true)
        }
        invalidate()
        val age = t - peekAt
        val peekFor = peekMs()
        val moving = motion() && peekAt >= 0 && (age < PEEK_IN_MS || (age in (peekFor - PEEK_OUT_MS) until peekFor))
        when {
            moving || (motion() && sheet > 0f && c.loading) -> postDelayed(ticker, FRAME_MS)
            // The timeline moves under the sheet and the peek; a paused peek on the Mirror holds still: no ticks.
            sheet > 0f || (peekAt >= 0 && age < peekFor) -> postDelayed(ticker, TICK_MS)
        }
    }

    private fun peekMs() = if (touch) PEEK_MS else PEEK_MIRROR_MS

    private fun peekShown(t: Long): Boolean {
        val c = content ?: return false
        if (sheet > 0f || done || spark) return false
        if (!touch && (!c.playing || c.error)) return true // the Mirror's peek stays while it's paused
        return peekAt >= 0 && t - peekAt < peekMs()
    }

    // --- the sheet

    private fun open(animated: Boolean = true) = slide(1f, animated)

    private fun close(animated: Boolean) {
        if (sheet <= 0f && sheetAnim == null) return
        slide(0f, animated)
    }

    private fun slide(to: Float, animated: Boolean) {
        sheetAnim?.cancel()
        sheetAnim = null
        if (to > 0f) lastTouch = now()
        if (!animated || !motion()) { sheet = to; tick(); return }
        sheetAnim = ValueAnimator.ofFloat(sheet, to).apply {
            duration = if (to > 0f) OPEN_MS else CLOSE_MS
            interpolator = if (to > 0f) openEase else closeEase
            addUpdateListener { sheet = it.animatedValue as Float }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (sheetAnim === animation) { sheetAnim = null; tick() }
                }
            })
            start()
        }
    }

    // --- touch

    private var dragging = false
    private var pressing = false
    private var outside = false
    private var scrubbing = false
    private var scrubFrac = 0f
    private var volumeDrag = false
    private var downX = 0f
    private var downY = 0f
    private var dragStart = 0f
    private var velocity: VelocityTracker? = null

    /** A touch from the tab (which forwards its own, in this layer's coordinates) or on the open sheet. */
    private fun handle(e: MotionEvent, fromTab: Boolean): Boolean {
        val c = content ?: return false
        if (!touch) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (!fromTab && sheet <= 0f) return false
                sheetAnim?.cancel(); sheetAnim = null
                lastTouch = now()
                downX = e.x; downY = e.y
                dragStart = sheet.coerceAtMost(1f)
                dragging = false; scrubbing = false; volumeDrag = false
                velocity?.recycle(); velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                outside = !fromTab && parts[Part.SHEET]?.contains(e.x, e.y) != true
                pressing = true
                if (!fromTab && !outside) {
                    parts[Part.RAIL]?.takeIf { it.contains(e.x, e.y) && Control.SEEK in c.controls && c.durationMs > 0 && !c.live }?.let {
                        scrubbing = true; scrubFrac = ((e.x - it.left) / it.width()).coerceIn(0f, 1f); invalidate()
                    }
                    parts[Part.VOLUME]?.takeIf { it.contains(e.x, e.y) && !scrubbing }?.let { volumeDrag = true; setVolume(e.x, it) }
                }
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(e)
                lastTouch = now()
                when {
                    scrubbing -> { parts[Part.RAIL]?.let { scrubFrac = ((e.x - it.left) / it.width()).coerceIn(0f, 1f) }; invalidate() }
                    volumeDrag -> parts[Part.VOLUME]?.let { setVolume(e.x, it) }
                    dragging -> sheet = HaloMath.follow(dragStart, (downY - e.y) / d)
                    !outside && abs(e.y - downY) > slop && abs(e.y - downY) > abs(e.x - downX) -> {
                        // The sheet follows the finger 1 : 1 from where it went down, so the distance counts in full.
                        dragging = true
                        sheet = HaloMath.follow(dragStart, (downY - e.y) / d)
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                velocity?.addMovement(e)
                lastTouch = now()
                val vy = velocity?.let { it.computeCurrentVelocity(1000); -it.yVelocity / d } ?: 0f
                velocity?.recycle(); velocity = null
                when {
                    scrubbing -> {
                        scrubbing = false
                        controls?.seekTo((scrubFrac * c.durationMs).toLong())
                        invalidate()
                    }
                    volumeDrag -> { volumeDrag = false; invalidate() }
                    dragging -> {
                        dragging = false
                        slide(if (HaloMath.settlesOpen(dragStart, sheet, vy)) 1f else 0f, animated = true)
                    }
                    abs(e.x - downX) <= slop && abs(e.y - downY) <= slop -> tap(e.x, e.y, fromTab, c)
                    outside -> close(animated = true)
                }
                pressing = false
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                velocity?.recycle(); velocity = null
                if (dragging) slide(if (dragStart >= 1f) 1f else 0f, animated = true)
                dragging = false; scrubbing = false; volumeDrag = false; pressing = false
                return true
            }
        }
        return true
    }

    private fun tap(x: Float, y: Float, fromTab: Boolean, c: Content) {
        if (fromTab) { open(); return }
        // A tap outside only closes: it doesn't press anything on the dashboard.
        if (outside) { close(animated = true); return }
        val ctl = controls
        when (listOf(Part.CLOSE, Part.PLAY, Part.BACK, Part.FORWARD, Part.PREVIOUS, Part.NEXT, Part.MUTE, Part.GRAB).firstOrNull { parts[it]?.contains(x, y) == true }) {
            Part.PLAY -> if (c.error) ctl?.retry() else ctl?.playPause()
            Part.BACK -> ctl?.seekBy(-SKIP_MS)
            Part.FORWARD -> ctl?.seekBy(SKIP_MS)
            Part.PREVIOUS -> ctl?.previous()
            Part.NEXT -> ctl?.next()
            Part.CLOSE -> { close(animated = true); ctl?.close() }
            Part.MUTE -> volume?.let { it.mute(!it.muted) }
            Part.GRAB -> close(animated = true)
            else -> {}
        }
        invalidate()
    }

    private fun setVolume(x: Float, rail: RectF) {
        val v = volume ?: return
        val inset = dp(8f)
        val level = ((x - rail.left - inset) / (rail.width() - inset * 2)).coerceIn(0f, 1f)
        if (v.muted && level > 0f) v.mute(false)
        v.set(level)
        invalidate()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean = handle(e, fromTab = false)

    override fun performClick(): Boolean {
        super.performClick()
        if (sheet > 0f) close(animated = true) else if (content != null && touch) open()
        return true
    }

    // --- drawing

    override fun onDraw(c: Canvas) {
        parts.clear()
        val n = content ?: return
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val s = sheet
        if (s > 0f && touch) {
            drawScrim(c, w, h, s.coerceAtMost(1f))
            drawSheet(c, n, w, h, s)
        }
        val t = now()
        if (peekShown(t)) {
            val age = if (peekAt >= 0) t - peekAt else Long.MAX_VALUE
            val pf = peekMs()
            val a = if (!motion() || (!touch && (!n.playing || n.error) && age >= pf)) 1f else when {
                age < PEEK_IN_MS -> age / PEEK_IN_MS.toFloat()
                age > pf - PEEK_OUT_MS -> (pf - age) / PEEK_OUT_MS.toFloat()
                else -> 1f
            }.coerceIn(0f, 1f)
            val rise = if (motion()) (1f - PEEK_EASE.getInterpolation(a)) * dp(12f) else 0f
            if (touch) drawPeek(c, n, w, h, a, rise) else drawMirror(c, n, w, h, a, rise)
        }
    }

    private fun drawScrim(c: Canvas, w: Float, h: Float, s: Float) {
        val g = look.palette.ground
        val stops = if (look.light) floatArrayOf(0.22f, 0.12f, 0.08f) else floatArrayOf(0.34f, 0.19f, 0.12f)
        fill.color = Color.BLACK; fill.shader = LinearGradient(0f, h, 0f, 0f,
            intArrayOf(PlayerLook.withAlpha(g, stops[0] * s), PlayerLook.withAlpha(g, stops[1] * s), PlayerLook.withAlpha(g, stops[2] * s)),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h, fill)
        fill.shader = null
    }

    private val compactSheet get() = sheetWidth(width.toFloat()) < dp(COMPACT_DP)
    private fun sheetWidth(w: Float) = min(dp(SHEET_W_DP), w - dp(48f))

    private fun drawSheet(c: Canvas, n: Content, w: Float, h: Float, s: Float) {
        val sw = sheetWidth(w)
        val sh = dp(SHEET_H_DP)
        val top = h - dp(16f) - sh + (1f - s) * dp(HaloMath.TRAVEL_DP)
        val sheetR = RectF((w - sw) / 2f, top, (w + sw) / 2f, top + sh)
        val lit = n.playing && !n.error
        // The light gathers into the sheet's lit top edge: a glow above it while it plays.
        if (lit) pool?.let { bmp ->
            poolPaint.alpha = (255 * HaloLight.HAL * s.coerceAtMost(1f)).toInt()
            r.set(sheetR.centerX() - sw * 0.44f, top - dp(46f), sheetR.centerX() + sw * 0.44f, top + dp(1f))
            c.drawBitmap(bmp, null, r, poolPaint)
        }
        val ca = (0.1f + 0.9f * s).coerceIn(0f, 1f) // the content fades in as it rises
        glassRound(c, sheetR, dp(28f), PlayerLook.withAlpha(look.glass, if (look.light) 0.94f else 0.92f))
        parts[Part.SHEET] = RectF(sheetR)
        if (lit) {
            r.set(sheetR.left + dp(28f), top, sheetR.right - dp(28f), top + dp(2f))
            fill.color = Color.BLACK; fill.shader = LinearGradient(r.left, 0f, r.right, 0f, look.a, look.b, Shader.TileMode.CLAMP)
            c.drawRoundRect(r, dp(1f), dp(1f), fill); fill.shader = null
        }
        // The grab bar (tap: close).
        fill.color = alpha(look.glassFa, ca)
        r.set(sheetR.centerX() - dp(18f), top + dp(14f), sheetR.centerX() + dp(18f), top + dp(18f))
        c.drawRoundRect(r, dp(2f), dp(2f), fill)
        parts[Part.GRAB] = RectF(sheetR.centerX() - dp(60f), top + dp(4f), sheetR.centerX() + dp(60f), top + dp(28f))

        val pad = dp(20f)
        val coverSize = if (compactSheet) dp(80f) else dp(128f)
        val art = RectF(sheetR.left + pad, top + dp(30f), sheetR.left + pad + coverSize, top + dp(30f) + coverSize)
        drawCover(c, n, art, dp(16f), ca, glyphSize = coverSize * 0.36f)
        stroke.color = alpha(look.edge, ca); stroke.strokeWidth = dp(1f); c.drawRoundRect(art, dp(16f), dp(16f), stroke)

        // The text column: chip and Close, title, artist, timeline.
        val tl = art.right + pad
        val tr = sheetR.right - pad
        var closeLeft = tr
        if (Control.CLOSE in n.controls) {
            val cx = tr - dp(20f); val cy = art.top + dp(20f)
            glassCircle(c, cx, cy, dp(20f), ca)
            PlayerGlyphs.close(c, cx, cy, dp(20f), alpha(look.glassInk, ca), glyph)
            parts[Part.CLOSE] = RectF(cx - dp(22f), cy - dp(22f), cx + dp(22f), cy + dp(22f))
            closeLeft = cx - dp(20f) - dp(10f)
        }
        drawChip(c, n, tl, art.top + dp(2f), closeLeft - tl, dp(32f), 13f, ca)
        val title = textPaint(24f, 300, alpha(look.glassInk, ca)).apply { letterSpacing = -0.02f }
        var y = art.top + dp(32f) + dp(14f) - title.ascent()
        c.drawText(ellipsize(n.title, title, tr - tl), tl, y, title)
        y += title.descent()
        if (n.subtitle.isNotEmpty()) {
            val sub = textPaint(14f, 400, alpha(look.glassMu, ca))
            y += dp(2f) - sub.ascent()
            c.drawText(ellipsize(n.subtitle, sub, tr - tl), tl, y, sub)
        }
        drawTimeline(c, n, tl, tr, art.bottom - dp(30f), art.bottom - dp(4f), ca, seekable = Control.SEEK in n.controls)

        // The controls row, under the cover.
        val rowTop = art.bottom + dp(10f)
        val cy = rowTop + dp(32f)
        val volRight = sheetR.right - pad
        val volLeft = drawVolume(c, volRight, cy, ca, room = sw - pad * 2)
        val transport = transportButtons(n)
        if (transport.isEmpty()) {
            val note = textPaint(14f, 400, alpha(look.glassMu, ca))
            val text = if (n.error) n.subtitle else "$PAUSE_AND_SKIP ${n.controlledFrom}"
            c.drawText(ellipsize(text, note, volLeft - dp(12f) - (sheetR.left + pad)), sheetR.left + pad, cy - (note.ascent() + note.descent()) / 2, note)
        } else {
            val widths = transport.map { if (it == Part.PLAY) dp(64f) else dp(52f) }
            val total = widths.sum() + dp(14f) * (widths.size - 1)
            var x = min(sheetR.centerX() - total / 2f, volLeft - dp(12f) - total).coerceAtLeast(sheetR.left + pad)
            for ((i, p) in transport.withIndex()) {
                val bw = widths[i]
                drawButton(c, p, n, x + bw / 2f, cy, bw / 2f, ca)
                x += bw + dp(14f)
            }
        }
    }

    private fun transportButtons(n: Content): List<Part> {
        val out = ArrayList<Part>(5)
        val prevNext = Control.PREVIOUS_NEXT in n.controls && !n.error
        val skip = Control.SKIP in n.controls && !n.error && !n.live && n.durationMs > 0
        if (prevNext) out += Part.PREVIOUS
        if (skip) out += Part.BACK
        if (Control.PLAY_PAUSE in n.controls) out += Part.PLAY
        if (skip) out += Part.FORWARD
        if (prevNext) out += Part.NEXT
        return out
    }

    private fun drawButton(c: Canvas, p: Part, n: Content, cx: Float, cy: Float, rad: Float, a: Float) {
        parts[p] = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        val ink = alpha(look.glassInk, a)
        when (p) {
            Part.PLAY -> {
                val lit = (n.playing || n.loading) && !n.error
                if (lit) {
                    fill.color = Color.BLACK; fill.shader = LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad, alpha(look.a, a), alpha(look.b, a), Shader.TileMode.CLAMP)
                    c.drawCircle(cx, cy, rad, fill); fill.shader = null
                    PlayerGlyphs.pause(c, cx, cy, rad * 0.8f, alpha(look.onLit, a), glyph)
                    if (n.loading) drawSpinner(c, cx, cy, rad + dp(5f), a)
                } else {
                    fill.color = ink; c.drawCircle(cx, cy, rad, fill)
                    PlayerGlyphs.play(c, cx + rad * 0.04f, cy, rad * 0.8f, alpha(if (look.light) Color.WHITE else Themes.INK_DARK, a), glyph)
                }
            }
            Part.BACK, Part.FORWARD -> {
                glyphText.typeface = face(600, 9f)
                PlayerGlyphs.skip(c, cx, cy, dp(28f), ink, p == Part.FORWARD, glyph, glyphText)
            }
            Part.PREVIOUS, Part.NEXT -> PlayerGlyphs.track(c, cx, cy, dp(26f), ink, p == Part.NEXT, glyph)
            else -> {}
        }
    }

    /** The volume: a mute button and a slider, right-aligned. Returns where it starts, px. */
    private fun drawVolume(c: Canvas, right: Float, cy: Float, a: Float, room: Float): Float {
        val v = volume ?: return right
        val slider = room >= dp(360f)
        val sliderW = if (slider) dp(120f) else 0f
        val btnCx = right - sliderW - (if (slider) dp(8f) else 0f) - dp(22f)
        PlayerGlyphs.volume(c, btnCx, cy, dp(22f), alpha(look.glassInk, a), v.level, v.muted, glyph)
        parts[Part.MUTE] = RectF(btnCx - dp(22f), cy - dp(22f), btnCx + dp(22f), cy + dp(22f))
        if (slider) {
            val l = right - sliderW; val lvl = if (v.muted) 0f else v.level.coerceIn(0f, 1f)
            val rl = l + dp(8f); val rr = right - dp(8f)
            r.set(rl, cy - dp(2f), rr, cy + dp(2f))
            fill.color = alpha(look.track, a); c.drawRoundRect(r, dp(2f), dp(2f), fill)
            val tx = rl + (rr - rl) * lvl
            if (lvl > 0f) {
                r.set(rl, cy - dp(2f), tx, cy + dp(2f))
                fill.color = Color.BLACK; fill.shader = LinearGradient(rl, 0f, rr, 0f, alpha(look.acc, a), alpha(look.acc2, a), Shader.TileMode.CLAMP)
                c.drawRoundRect(r, dp(2f), dp(2f), fill); fill.shader = null
            }
            fill.color = alpha(if (look.light) Color.WHITE else Themes.INK_LIGHT, a); c.drawCircle(tx, cy, dp(8f), fill)
            stroke.color = alpha(look.edge, a); stroke.strokeWidth = dp(1f); c.drawCircle(tx, cy, dp(8f), stroke)
            parts[Part.VOLUME] = RectF(l, cy - dp(18f), right, cy + dp(18f))
        }
        return btnCx - dp(22f)
    }

    /** The rail and its times, or Live. [railY] is the rail's middle, [timesY] the times' baseline. */
    private fun drawTimeline(c: Canvas, n: Content, l: Float, rgt: Float, railY: Float, timesY: Float, a: Float, seekable: Boolean) {
        if (n.error) return
        if (n.live) {
            fill.color = Color.BLACK; fill.shader = LinearGradient(l, 0f, l + dp(8f), 0f, alpha(look.a, a), alpha(look.b, a), Shader.TileMode.CLAMP)
            c.drawCircle(l + dp(4f), railY, dp(4f), fill); fill.shader = null
            val lp = textPaint(12f, 600, alpha(look.glassMu, a)).apply { letterSpacing = 0.14f }
            c.drawText(LIVE.uppercase(Locale.ROOT), l + dp(14f), railY - (lp.ascent() + lp.descent()) / 2, lp)
            return
        }
        if (n.durationMs <= 0) return
        val pos = controls?.positionMs() ?: -1
        if (pos < 0) return
        val frac = if (scrubbing) scrubFrac else (pos.toFloat() / n.durationMs).coerceIn(0f, 1f)
        val hh = dp(2f)
        r.set(l, railY - hh, rgt, railY + hh)
        fill.color = alpha(look.track, a); c.drawRoundRect(r, hh, hh, fill)
        val x = l + (rgt - l) * frac
        if (frac > 0f) {
            r.set(l, railY - hh, x, railY + hh)
            fill.color = Color.BLACK; fill.shader = LinearGradient(l, 0f, rgt, 0f, alpha(look.acc, a), alpha(look.acc2, a), Shader.TileMode.CLAMP)
            c.drawRoundRect(r, hh, hh, fill); fill.shader = null
        }
        if (seekable) {
            fill.color = alpha(PlayerLook.withAlpha(look.acc, 0.2f), a); c.drawCircle(x, railY, dp(13f), fill)
            fill.color = alpha(look.glassInk, a); c.drawCircle(x, railY, dp(8f), fill)
            parts[Part.RAIL] = RectF(l - dp(8f), railY - dp(10f), rgt + dp(8f), railY + dp(10f))
        }
        val tp = textPaint(12.5f, 400, alpha(look.glassMu, a)).apply { fontFeatureSettings = "tnum" }
        val shown = if (scrubbing) (scrubFrac * n.durationMs).toLong() else pos
        c.drawText(time(shown), l, timesY, tp)
        val rest = "−" + time(n.durationMs - shown)
        c.drawText(rest, rgt - tp.measureText(rest), timesY, tp)
    }

    private fun drawChip(c: Canvas, n: Content, x: Float, y: Float, maxW: Float, h: Float, sizeSp: Float, a: Float) {
        val tp = textPaint(sizeSp, 500, alpha(look.glassMu, a))
        val bold = textPaint(sizeSp + 0.01f, 600, alpha(look.glassInk, a))
        val g = h * 0.5f
        val head = if (n.sourceDetail.isNotEmpty()) "${n.source} · " else n.source
        val inner = dp(12f) + g + dp(8f)
        val textW = tp.measureText(head) + (if (n.sourceDetail.isNotEmpty()) bold.measureText(n.sourceDetail) else 0f)
        val cw = min(inner + textW + dp(14f), maxW).coerceAtLeast(h)
        r.set(x, y, x + cw, y + h)
        fill.color = alpha(PlayerLook.withAlpha(look.glassInk, 0.06f), a); c.drawRoundRect(r, h / 2, h / 2, fill)
        stroke.color = alpha(look.edge, a); stroke.strokeWidth = dp(1f); c.drawRoundRect(r, h / 2, h / 2, stroke)
        val gx = x + dp(12f) + g / 2f
        val gc = alpha(look.acc, a)
        when (n.icon) {
            Icon.HOME -> PlayerGlyphs.home(c, gx, y + h / 2, g, gc, glyph)
            Icon.SPEAKERS -> PlayerGlyphs.speakers(c, gx, y + h / 2, g, gc, glyph)
            Icon.PHONE -> PlayerGlyphs.phone(c, gx, y + h / 2, g, gc, glyph)
            Icon.CAST -> PlayerGlyphs.cast(c, gx, y + h / 2, g, gc, glyph)
        }
        val ty = y + h / 2 - (tp.ascent() + tp.descent()) / 2
        val room = cw - inner - dp(14f)
        val headShown = ellipsize(head, tp, room)
        c.drawText(headShown, x + inner, ty, tp)
        if (n.sourceDetail.isNotEmpty() && headShown == head) {
            c.drawText(ellipsize(n.sourceDetail, bold, room - tp.measureText(head)), x + inner + tp.measureText(head), ty, bold)
        }
    }

    /** The peek on a touch frame: a pill over the tab with the cover, the title and the artist (or the hint). */
    private fun drawPeek(c: Canvas, n: Content, w: Float, h: Float, a: Float, rise: Float) {
        val title = textPaint(15f, 600, alpha(look.glassInk, a))
        val line = textPaint(13f, 400, alpha(look.glassMu, a))
        val second = if (peekHint) PULL_UP else n.subtitle
        val secondW = line.measureText(second) + if (peekHint) dp(18f) else 0f
        val textW = max(title.measureText(n.title), secondW)
        val pw = min(dp(8f) + dp(40f) + dp(12f) + textW + dp(20f), min(dp(460f), w - dp(32f)))
        val ph = dp(56f)
        val cx = tabCenterX().coerceIn(dp(16f) + pw / 2, w - dp(16f) - pw / 2)
        val bottom = h - dp(34f) + rise
        val pill = RectF(cx - pw / 2, bottom - ph, cx + pw / 2, bottom)
        glassRound(c, pill, ph / 2, alpha(PlayerLook.withAlpha(look.glass, if (look.light) 0.94f else 0.92f), a), a)
        val art = RectF(pill.left + dp(8f), pill.top + dp(8f), pill.left + dp(48f), pill.top + dp(48f))
        drawCover(c, n, art, dp(12f), a, glyphSize = dp(20f))
        val tl = art.right + dp(12f)
        val tw = pill.right - dp(20f) - tl
        val hasSecond = second.isNotEmpty()
        val lines = (title.descent() - title.ascent()) + if (hasSecond) dp(2f) + line.descent() - line.ascent() else 0f
        var y = pill.centerY() - lines / 2 - title.ascent()
        c.drawText(ellipsize(n.title, title, tw), tl, y, title)
        if (hasSecond) {
            y += title.descent() + dp(2f) - line.ascent()
            var x = tl
            if (peekHint) {
                PlayerGlyphs.chevronUp(c, x + dp(7f), y + (line.ascent() + line.descent()) / 2, dp(14f), alpha(look.acc, a), glyph)
                x += dp(18f)
            }
            c.drawText(ellipsize(second, line, tl + tw - x), x, y, line)
        }
    }

    /** The Mirror's peek: a card across the screen, with who controls it, since there's nothing to press. */
    private fun drawMirror(c: Canvas, n: Content, w: Float, h: Float, a: Float, rise: Float) {
        val pad = dp(16f)
        val left = dp(32f); val right = w - dp(32f)
        val ch = dp(MIRROR_H_DP)
        val dock = lights?.dockBounds?.let { scaled(it, 1f / d) }
        val bottomDp = HaloMath.peekBottom(h / d, 44f, RectF(left / d, 0f, right / d, ch / d), dock)
        val bottom = dp(bottomDp) + rise
        val card = RectF(left, bottom - ch, right, bottom)
        glassRound(c, card, dp(22f), alpha(PlayerLook.withAlpha(look.glass, if (look.light) 0.94f else 0.92f), a), a)
        drawChip(c, n, card.left + pad, card.top + pad, card.width() - pad * 2, dp(26f), 12f, a)
        val art = RectF(card.left + pad, card.top + pad + dp(26f) + dp(14f), card.left + pad + dp(72f), card.top + pad + dp(26f) + dp(14f) + dp(72f))
        drawCover(c, n, art, dp(14f), a, glyphSize = dp(30f))
        val tl = art.right + dp(16f)
        val tr = card.right - pad
        val title = textPaint(22f, 300, alpha(look.glassInk, a))
        val sub = textPaint(14f, 400, alpha(look.glassMu, a))
        val lines = (title.descent() - title.ascent()) + if (n.subtitle.isNotEmpty()) dp(4f) + sub.descent() - sub.ascent() else 0f
        var y = art.centerY() - lines / 2 - title.ascent()
        c.drawText(ellipsize(n.title, title, tr - tl), tl, y, title)
        if (n.subtitle.isNotEmpty()) { y += title.descent() + dp(4f) - sub.ascent(); c.drawText(ellipsize(n.subtitle, sub, tr - tl), tl, y, sub) }
        if (!n.playing && !n.error) PlayerGlyphs.pause(c, tr - dp(10f), card.top + pad + dp(13f), dp(16f), alpha(look.glassMu, a), glyph)
        drawTimeline(c, n, card.left + pad, card.right - pad, art.bottom + dp(18f), art.bottom + dp(40f), a, seekable = false)
        val foot = textPaint(13f, 400, alpha(look.glassFa, a))
        val text = when {
            n.error -> n.subtitle
            n.playing -> "$TO_PAUSE ${n.controlledFrom}."
            else -> "$TO_PLAY ${n.controlledFrom}."
        }
        c.drawText(ellipsize(text, foot, card.width() - pad * 2), card.left + pad, card.bottom - pad - foot.descent(), foot)
    }

    private fun drawCover(c: Canvas, n: Content, art: RectF, rad: Float, a: Float, glyphSize: Float) {
        val bmp = n.cover
        if (bmp != null) {
            val sh = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val scale = max(art.width() / bmp.width, art.height() / bmp.height)
            sh.setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                postTranslate(art.centerX() - bmp.width * scale / 2, art.centerY() - bmp.height * scale / 2)
            })
            fill.color = Color.BLACK; fill.shader = sh
            fill.alpha = (255 * a).toInt()
        } else {
            fill.color = Color.BLACK; fill.shader = LinearGradient(art.left, art.top, art.right, art.bottom, alpha(look.a, a), alpha(look.b, a), Shader.TileMode.CLAMP)
        }
        c.drawRoundRect(art, rad, rad, fill); fill.shader = null; fill.alpha = 255
        if (bmp == null) PlayerGlyphs.note(c, art.centerX(), art.centerY(), glyphSize, alpha(look.onLit, a), glyph)
    }

    private fun drawSpinner(c: Canvas, cx: Float, cy: Float, radius: Float, a: Float) {
        r2.set(cx - radius, cy - radius, cx + radius, cy + radius)
        stroke.strokeWidth = dp(3f); stroke.strokeCap = Paint.Cap.ROUND
        stroke.color = alpha(look.track, a); c.drawOval(r2, stroke)
        val turn = if (motion()) (now() % 1600L) / 1600f * 360f else 0f
        stroke.color = alpha(look.acc, a); c.drawArc(r2, turn - 90f, 108f, false, stroke); stroke.strokeCap = Paint.Cap.BUTT
    }

    private fun glassRound(c: Canvas, rc: RectF, rad: Float, color: Int, a: Float = 1f) {
        fill.color = color; c.drawRoundRect(rc, rad, rad, fill)
        stroke.color = alpha(look.edge, a)
        stroke.strokeWidth = dp(1f)
        r2.set(rc.left + dp(0.5f), rc.top + dp(0.5f), rc.right - dp(0.5f), rc.bottom - dp(0.5f))
        c.drawRoundRect(r2, rad, rad, stroke)
    }

    private fun glassCircle(c: Canvas, cx: Float, cy: Float, rad: Float, a: Float) {
        stroke.color = alpha(look.edge, a); stroke.strokeWidth = dp(1f); c.drawCircle(cx, cy, rad - dp(0.5f), stroke)
    }

    private fun alpha(color: Int, a: Float): Int = if (a >= 1f) color else PlayerLook.withAlpha(color, Color.alpha(color) / 255f * a.coerceIn(0f, 1f))

    private fun scaled(rc: RectF, k: Float) = RectF(rc.left * k, rc.top * k, rc.right * k, rc.bottom * k)

    private val paints = HashMap<Long, TextPaint>()
    private fun textPaint(sizeSp: Float, weight: Int, color: Int): TextPaint {
        val key = (sizeSp.toBits().toLong() shl 16) or weight.toLong()
        val p = paints.getOrPut(key) { TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(sizeSp); typeface = face(weight, sizeSp) } }
        p.color = color; p.letterSpacing = 0f; p.fontFeatureSettings = null
        return p
    }

    private fun face(weight: Int, sizeSp: Float): Typeface = runCatching { Inter.typeface(context, weight, sizeSp) }.getOrDefault(Typeface.DEFAULT)

    private fun ellipsize(s: String, p: TextPaint, w: Float) = TextUtils.ellipsize(s, p, max(0f, w), TextUtils.TruncateAt.END).toString()

    private fun placeTab() {
        tab.translationX = tabCenterX() - dp(HaloMath.TOUCH_W_DP) / 2f
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        placeTab() // the tab's place depends on the width
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(ticker)
        super.onDetachedFromWindow()
    }

    /**
     * The tab: 88 × 24 dp of glass on the bottom edge, in a 200 × 56 dp touch area. A drag from anywhere in that area
     * pulls the sheet; a tap opens it. A button for TalkBack.
     */
    private inner class Tab(context: Context) : View(context) {
        init {
            isClickable = true
            isFocusable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        }

        override fun onDraw(c: Canvas) {
            val n = content ?: return
            val tw = dp(88f); val th = dp(24f)
            val l = width / 2f - tw / 2f; val t = height - th
            val rr = dp(12f)
            r.set(l, t, l + tw, height + rr) // top corners round, the bottom runs off the edge
            fill.color = look.glass; c.drawRoundRect(r, rr, rr, fill)
            stroke.color = look.edge; stroke.strokeWidth = dp(1f)
            r.set(l + dp(0.5f), t + dp(0.5f), l + tw - dp(0.5f), height + rr)
            c.drawRoundRect(r, rr, rr, stroke)
            if (n.playing && !n.error) {
                fill.color = look.glassMu
                r.set(width / 2f - dp(14f), t + dp(10f), width / 2f + dp(14f), t + dp(14f))
                c.drawRoundRect(r, dp(2f), dp(2f), fill)
            } else {
                PlayerGlyphs.pause(c, width / 2f, t + dp(12f), dp(12f), look.glassMu, glyph)
            }
        }

        /** Whether this gesture began on the tab of a closed sheet; under an open sheet, its touches are the sheet's. */
        private var pulling = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            if (e.actionMasked == MotionEvent.ACTION_DOWN) pulling = sheet <= 0f
            val moved = MotionEvent.obtain(e)
            moved.offsetLocation(x, y)
            try { return handle(moved, fromTab = pulling) } finally { moved.recycle() }
        }

        override fun performClick(): Boolean {
            super.performClick()
            open()
            return true
        }
    }

    companion object {
        const val PREFS = "audio_halo"
        /** The first peek on this panel said "Pull up for controls". */
        const val KEY_HINTED = "hinted"

        const val SHEET_W_DP = 640f
        const val SHEET_H_DP = 252f
        const val COMPACT_DP = 520f
        const val MIRROR_H_DP = 228f

        const val PEEK_MS = 4_400L
        const val PEEK_MIRROR_MS = 6_400L
        const val PEEK_IN_MS = 220L
        const val PEEK_OUT_MS = 320L
        const val OPEN_MS = 320L
        const val CLOSE_MS = 300L
        /** The sheet goes back down this long after the last touch while it plays, and while it's paused. */
        const val IDLE_MS = 8_000L
        const val IDLE_PAUSED_MS = 20_000L
        const val SKIP_MS = 10_000L
        const val TICK_MS = 250L
        const val FRAME_MS = 16L

        private val PEEK_EASE = PathInterpolator(0.2f, 0.7f, 0.2f, 1f)

        const val NOW_PLAYING = "Now playing"
        const val OPEN_CONTROLS = "Open the controls"
        const val CONTROLS_FOR = "Controls for"
        const val PULL_UP = "Pull up for controls"
        const val PAUSE_AND_SKIP = "Pause and skip from"
        const val TO_PAUSE = "To pause it, use"
        const val TO_PLAY = "To play it, use"
        const val LIVE = "Live"

        /** "0:42", "12:05", "1:02:09". */
        fun time(ms: Long): String {
            val total = max(0, ms / 1000)
            val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
            return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
        }
    }
}
