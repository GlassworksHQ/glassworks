/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.video

import dev.glassworks.i18n.Language
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.accessibility.AccessibilityNodeProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import dev.glassworks.CoversScreen
import dev.glassworks.KioskPrefs
import dev.glassworks.frame.Input
import dev.glassworks.theme.Themes
import dev.glassworks.edge.EdgeLights
import dev.glassworks.ui.halo.AudioHalo
import dev.glassworks.ui.halo.PlayerWords
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The panel's master volume, as the player's volume button moves it. Main thread. */
interface VideoVolume {
    val level: Float
    val muted: Boolean
    fun set(level: Float)
    fun mute(on: Boolean)
}

/** One play can outlive several Android surfaces. Each new one starts transparent. */
class VideoTexture(context: Context, val generation: Int, private val changed: (VideoTexture) -> Unit) : TextureView(context) {
    init { alpha = 0f }

    val hasPicture get() = alpha == 1f

    fun rendered() = picture(true)
    fun lost() = picture(false)

    private fun picture(visible: Boolean) {
        if (visible == hasPicture) return
        alpha = if (visible) 1f else 0f
        changed(this)
    }
}

/**
 * The video pane's layer over the dashboard (the approved mockup): the picture full screen with one glass dock at the
 * bottom, or, for a link with no picture, the audio halo (the core's [AudioHalo]): a pill shows the track,
 * and a tap opens the controls, while the dashboard stays usable.
 *
 * - Touch frames: a tap shows or hides the controls, which hide by themselves 4 s after the last touch while it plays.
 *   A double tap on the left or right third skips 10 s. Close stops playback, and the sender hears it.
 * - A frame with no touch (the Mirror) shows no buttons: the title and progress show for 6 s when something starts,
 *   and stay while it's paused.
 * - The bars beside a picture that doesn't fill the screen are black (maintainer, 2026-12-05). The picture is whole by
 *   default, or fills the screen and crops ([VideoPrefs.FILL]).
 *
 * Everything is drawn here, on the main thread, from [update]'s state and the theme picked on the Appearance page.
 */
@SuppressLint("ViewConstructor")
class VideoOverlay(context: Context, private val hub: VideoHub) : FrameLayout(context), CoversScreen {
    override val coversScreen: Boolean get() = mode(state) == Mode.FULL && !waiting && !steppedAside

    var input: Input = Input.TOUCH
        set(v) { field = v; halo.input = v }
    var theme: () -> Themes.Pick = { KioskPrefs(context).overlayPick }
        set(v) { field = v; halo.theme = v }
    var fit: () -> String = { VideoPrefs.FIT }
    var volume: VideoVolume? = null
        set(v) {
            field = v
            halo.volume = v?.let { vol ->
                object : AudioHalo.Volume {
                    override val level get() = vol.level
                    override val muted get() = vol.muted
                    override fun set(level: Float) = vol.set(level)
                    override fun mute(on: Boolean) = vol.mute(on)
                }
            }
        }
    /** Fetches the item's artwork; the callback may come on any thread. */
    var artwork: (url: String, done: (Bitmap?) -> Unit) -> Unit = { _, done -> done(null) }
    /** Where the engine draws the picture: this layer's surface, or null when the layer goes. */
    var attachSurface: (View?) -> Unit = {}
    /** This layer goes: let go of its surface, unless a newer layer's surface took over. */
    var detachSurface: (View) -> Unit = {}
    var onCoverageChanged: (shown: Boolean, immediate: Boolean) -> Unit = { _, _ -> }
    var now: () -> Long = SystemClock::uptimeMillis
        set(v) { field = v; halo.now = v }

    /**
     * Made when something first plays, not before. Android never forgets a SurfaceView once one attaches, even a hidden
     * one: from then on the window is translucent and every layout walks the whole view tree for transparent regions
     * (#2800: a quarter of the main thread while a big dashboard opens on an NSPanel Pro 120).
     */
    private var surface: SurfaceView? = null
    private var texture: VideoTexture? = null
    private val quiet get() = texture != null
    private val waiting get() = texture?.hasPicture == false
    private val controls = Controls(context)

    /** The audio halo, for a link with no picture. */
    val halo = AudioHalo(context, HALO_OWNER)

    /** The shared layer that reports the timer dock and Assist. */
    var lights: EdgeLights?
        get() = halo.lights
        set(v) {
            if (v === halo.lights) return
            halo.lights?.removeListener(timersMoved)
            halo.lights = v
            v?.addListener(timersMoved)
        }

    /** The timers lie over the player and take its touches: Close keeps out from under them, paused too. */
    private val timersMoved: () -> Unit = { if (mode(state) == Mode.FULL) controls.invalidate() }

    private var state = VideoState()
    private var look = VideoLook(Themes.DEFAULT.palette)

    /**
     * Something under the player must be seen now: the picture, the controls and the error screen are out of sight and take no
     * touch until this is false again. The player pauses meanwhile ([VideoControls.stepAside]).
     */
    var aside = false
        set(v) {
            if (v == field) return
            field = v
            controls.letGo()
            update(state)
        }
    private val steppedAside get() = aside && mode(state) == Mode.FULL

    init {
        visibility = GONE
        // Under the timers (12 dp), the notifications (14 dp) and the voice orb (16 dp).
        elevation = LAYER_DP * resources.displayMetrics.density
        addView(controls, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(halo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        halo.theme = theme
        halo.now = now
        halo.onArtwork = { needed -> controls.loadCover(if (needed) state.item?.artwork else null) }
        halo.onShown = { if (mode(state) != Mode.FULL) visibility = if (it) VISIBLE else GONE }
        halo.onRaised = { relayer() }
        halo.controls = object : AudioHalo.Controls {
            override fun playPause() { hub.controls?.toggle() }
            override fun retry() { hub.controls?.retry() }
            override fun seekBy(deltaMs: Long) { hub.controls?.seekBy(deltaMs) }
            override fun seekTo(ms: Long) { hub.controls?.seekTo(ms) }
            override fun close() { hub.controls?.close() }
            override fun positionMs(): Long = hub.controls?.positionMs() ?: -1
        }
    }

    /**
     * Full screen, the layer sits at 10 dp, under the timers. Playing audio, at the halo's 11.5 dp, over the shared
     * edge light (11 dp); 13 dp while its sheet is open, over the timer pills (edge-light rules, rule 4).
     */
    private fun relayer() {
        val dp = when {
            mode(state) != Mode.CARD -> LAYER_DP
            halo.isOpen -> HALO_RAISED_DP
            else -> HALO_DP
        }
        elevation = dp * resources.displayMetrics.density
    }

    /** What the halo shows for [s]: a link with no picture, or nothing. */
    private fun syncHalo() {
        val s = state
        val item = s.item
        if (mode(s) != Mode.CARD || item == null) { halo.update(null); relayer(); return }
        val error = s.phase == Phase.ERROR
        val seekable = !error && s.seekable && !s.live && s.durationMs > 0
        halo.update(AudioHalo.Content(
            // A new item peeks; so does a failure, which says what went wrong.
            key = "${s.generation}|${item.url}" + if (error) "|error" else "",
            title = if (error) ERROR_TITLE else item.title.ifEmpty { item.source.label },
            subtitle = if (error) s.displayError.orEmpty() else item.subtitle.ifEmpty { item.source.label.takeIf { item.title.isNotEmpty() }.orEmpty() },
            artworkKey = item.artwork,
            source = item.source.label,
            playing = s.phase == Phase.PLAYING || s.phase == Phase.LOADING,
            loading = s.phase == Phase.LOADING || s.stalled,
            error = error,
            live = !error && s.live,
            durationMs = if (error) 0 else s.durationMs.coerceAtLeast(0),
            controls = buildSet {
                add(AudioHalo.Control.PLAY_PAUSE); add(AudioHalo.Control.CLOSE)
                if (seekable) { add(AudioHalo.Control.SKIP); add(AudioHalo.Control.SEEK) }
            },
            controlledFrom = item.source.label,
            keepHandle = true,
        ))
        relayer()
    }

    /** Main thread. */
    fun update(s: VideoState) = update(s, force = false)

    private var palette: Themes.Palette? = null
    private var laidOut: Any? = null

    private fun update(s: VideoState, force: Boolean) {
        val before = state
        state = s
        val p = theme().palette
        if (p != palette) { palette = p; look = VideoLook(p) }
        animate = readAnimate()
        val mode = mode(s)
        visibility = if (mode == Mode.FULL || halo.visibility == VISIBLE) VISIBLE else GONE
        val newItem = s.generation != before.generation || s.item !== before.item
        val video = mode == Mode.FULL && s.phase != Phase.ERROR
        val hideControls = video && s.item?.controls == false
        if (newItem || !hideControls) removeTexture()
        surface?.visibility = if (video && !hideControls && !steppedAside) VISIBLE else GONE
        // Transparent rather than gone: a quiet video that only now starts still gets its first picture.
        alpha = if (steppedAside) 0f else 1f
        importantForAccessibility = if (steppedAside) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else IMPORTANT_FOR_ACCESSIBILITY_AUTO
        if (video) {
            val output = if (hideControls) texture ?: makeTexture() else surface ?: if (steppedAside) null else makeSurface()
            output?.let(attachSurface)
        }
        updateCoverage()
        relayout(force)
        controls.changed(before, s, newItem)
        controls.invalidate()
        syncHalo()
        if (force && mode == Mode.CARD) halo.refresh()
    }

    // A SurfaceView cuts a hole through the dashboard, even with a transparent background. A TextureView
    // can decode while transparent, then appear with its black bars in one draw. Give each play a fresh
    // output so Media3's first-frame event for the previous clip can't reveal this one.
    private fun makeTexture() = VideoTexture(context, state.generation) {
        if (texture === it) {
            if (!it.hasPicture) controls.pictureLost()
            updateCoverage()
        }
    }.also {
        texture = it
        addView(it, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    private fun updateCoverage() {
        val mode = mode(state)
        setBackgroundColor(if (mode == Mode.FULL && !waiting && !steppedAside) Color.BLACK else Color.TRANSPARENT)
        onCoverageChanged(mode != Mode.NONE && !waiting, texture?.hasPicture == true)
    }

    private fun removeTexture() {
        val old = texture ?: return
        texture = null
        detachSurface(old)
        removeView(old)
    }

    /** The picture's surface, under the controls and the halo. */
    private fun makeSurface(): SurfaceView = SurfaceView(context).also { sv ->
        // Above the dashboard's own surface (GeckoView draws into a SurfaceView too, and two surfaces at the same layer
        // stack in no set order), still under this window's views: the controls, a notification and the voice orb.
        sv.setZOrderMediaOverlay(true)
        addView(sv, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        surface = sv
    }

    /** The theme or the screen changed. */
    fun refresh() = update(state, force = true)

    private val languageChanged: () -> Unit = {
        post { if (isAttachedToWindow) refresh() }
    }

    private var kiosk: KioskPrefs? = null
    private val themeChanged = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in KioskPrefs.THEME_KEYS) post { if (isAttachedToWindow) refresh() }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        Language.addListener(languageChanged)
        kiosk = runCatching { KioskPrefs(context) }.getOrNull()?.also { it.registerListener(themeChanged) }
    }

    override fun onDetachedFromWindow() {
        kiosk?.unregisterListener(themeChanged)
        kiosk = null
        Language.removeListener(languageChanged)
        super.onDetachedFromWindow()
    }

    /** Lays out again only when where the picture goes can change: its size, the shape setting, full screen or not. */
    private fun relayout(force: Boolean = false) {
        val layout = listOf(mode(state), state.videoWidth, state.videoHeight, fit())
        if (force || layout != laidOut) { laidOut = layout; requestLayout() }
    }

    /** Whether animations run (the system's animator scale), read when the state changes, not every frame. */
    private var animate = true
    private fun readAnimate() =
        runCatching { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) }.getOrDefault(1f) > 0f

    /** The screen went off while a picture played: pause it, as a TV does. Sound alone plays on in the dark. */
    fun screenOff() {
        // The player decides from its own state, not this layer's copy, which can be a post behind.
        hub.controls?.pausePicture()
    }

    /** Back closes a popover, then the full-screen player, or the halo's sheet. */
    fun back(): Boolean = halo.back() || !steppedAside && controls.back()

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean = !steppedAside && super.dispatchTouchEvent(ev)

    fun release() {
        removeTexture()
        surface?.let(detachSurface)
        controls.stopTicking()
        halo.lights?.removeListener(timersMoved)
        halo.release()
    }

    private enum class Mode { NONE, FULL, CARD }

    private fun mode(s: VideoState) = when {
        !s.phase.shown -> Mode.NONE
        !s.hasVideo -> Mode.CARD
        else -> Mode.FULL
    }

    private val touch get() = input == Input.TOUCH

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        val sv = texture ?: surface ?: return
        val r = videoRect(right - left, bottom - top)
        sv.layout(r.left.roundToInt(), r.top.roundToInt(), r.right.roundToInt(), r.bottom.roundToInt())
    }

    /** Where the picture sits: whole and centered, or filling the screen; on a tall screen with no touch, above center. */
    private fun videoRect(w: Int, h: Int): RectF {
        val vw = if (state.videoWidth > 0) state.videoWidth.toFloat() else 16f
        val vh = if (state.videoHeight > 0) state.videoHeight.toFloat() else 9f
        val fill = fit() == VideoPrefs.FILL
        val scale = if (fill) max(w / vw, h / vh) else min(w / vw, h / vh)
        val sw = vw * scale
        val sh = vh * scale
        val portraitNoTouch = !touch && h > w && !fill
        val cy = if (portraitNoTouch) h / 2f - dp(40f) else h / 2f
        return RectF(w / 2f - sw / 2, cy - sh / 2, w / 2f + sw / 2, cy + sh / 2)
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    /** The drawn layer: controls and the error screen, full screen; nothing for audio (the halo draws it). */
    private inner class Controls(context: Context) : View(context) {
        private val d = resources.displayMetrics.density
        private fun dp(v: Float) = v * d
        private fun sp(v: Float) = v * resources.displayMetrics.scaledDensity

        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val glyph = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glyphText = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = face(600, 9f) }
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val r = RectF()
        private val ease = PathInterpolator(0.2f, 0.7f, 0.2f, 1f)

        /** The controls' opacity, 0 hidden to 1 shown. */
        private var shownTarget = true
        private var shown = 1f
        private var anim: ValueAnimator? = null
        private var lastTouch = 0L
        private var popover = Popover.NONE
        private var scrubbing = false
        private var scrubFrac = 0f
        private var volumeDrag = false
        private var startedAt = 0L
        private var loadingSince = 0L
        private var feedback: String? = null
        private var feedbackLeft = false
        private var feedbackAt = 0L
        private var lastTap = 0L
        private var lastTapSide = 0
        private var tapToggled = false
        /** The finger came down soon enough after the last tap to make it a double tap. */
        private var secondTap = false
        /** That finger came down on the timeline: it jumps ten seconds if it lifts there, and drags if it moves. */
        private var maybeScrub = false
        /** What the finger came down on, [Hit.PICTURE] where that's nothing else: lifting it acts on that, wherever it is by then. */
        private var downOn: Hit? = null
        private var downX = 0f
        private var downY = 0f
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var coverUrl: String? = null

        /** The volume button's place, kept from one draw to the next: Close is drawn before it and has to know. */
        private var volumeButton: RectF? = null

        // Where each control is, from the last draw.
        private val hits = HashMap<Hit, RectF>()

        private fun face(weight: Int, sizeSp: Float): Typeface = runCatching { dev.glassworks.ui.Inter.typeface(context, weight, sizeSp) }.getOrDefault(Typeface.DEFAULT)

        private val animate: Boolean get() = this@VideoOverlay.animate

        fun pictureLost() {
            resetControls(false)
            stopTicking()
        }

        /** A finger on the rail, or an open popover: over. What shows now stays up its 4 s from here. */
        fun letGo() {
            popover = Popover.NONE
            scrubbing = false; volumeDrag = false; maybeScrub = false
            downOn = null
            drawn.forget()
            lastTouch = now()
        }

        private fun resetControls(visible: Boolean) {
            popover = Popover.NONE
            scrubbing = false; volumeDrag = false; maybeScrub = false
            downOn = null
            hits.clear()
            feedback = null
            tapToggled = false
            lastTapSide = 0
            show(visible, instant = true)
        }

        fun changed(before: VideoState, s: VideoState, newItem: Boolean) {
            val t = now()
            // A new item: a new generation, or another item (a restarted pane can start its count where the last one was).
            if (s.phase.shown && newItem) {
                startedAt = t
                resetControls(s.item?.controls != false)
                lastTouch = t
            }
            if (s.phase == Phase.LOADING && before.phase != Phase.LOADING) loadingSince = t
            if (s.stalled && !before.stalled) loadingSince = t
            // Paused keeps the controls (and the Mirror's info) up; playing again starts the 4 s.
            if (s.item?.controls != false && s.phase == Phase.PAUSED && before.phase != Phase.PAUSED && !steppedAside) show(true)
            if (s.phase == Phase.PLAYING && before.phase != Phase.PLAYING) lastTouch = t
            if (newItem || mode(s) != Mode.FULL) drawn.forget()
            if (!s.phase.shown || mode(s) != Mode.FULL || s.phase == Phase.ERROR) { popover = Popover.NONE; scrubbing = false; volumeDrag = false }
            tick()
        }

        fun loadCover(art: String?) {
            if (art != coverUrl) {
                coverUrl = art
                halo.cover = null
                if (art != null) artwork(art) { bmp -> post { if (coverUrl == art) halo.cover = bmp } }
            }
        }

        fun back(): Boolean {
            if (waiting) return false
            if (popover != Popover.NONE) { popover = Popover.NONE; invalidate(); return true }
            if (mode(state) == Mode.FULL) { hub.controls?.close(); return true }
            return false
        }

        // --- ticking: the times and the progress move while something shows

        private val ticker = Runnable { tick() }
        private var ticking = false

        fun stopTicking() { removeCallbacks(ticker); ticking = false; anim?.cancel() }

        private fun tick() {
            removeCallbacks(ticker)
            ticking = state.phase.shown && !steppedAside
            if (!ticking) return
            val t = now()
            if (touch && shownTarget && state.phase == Phase.PLAYING && popover == Popover.NONE && !scrubbing && !volumeDrag && !maybeScrub && !readerOnControl() &&
                t - lastTouch >= HIDE_MS && mode(state) == Mode.FULL
            ) show(false)
            // A shape change on the settings page while it plays.
            relayout()
            invalidate()
            when {
                mode(state) == Mode.CARD -> ticking = false // the halo keeps its own time
                quiet && !shownTarget -> ticking = false
                !quiet && (spinning() || (animate && t - startedAt < TOAST_MS)) -> postDelayed(ticker, FRAME_MS) // spinner, toast
                needsTime(t) -> postDelayed(ticker, TICK_MS) // the times and the progress move
                else -> ticking = false // nothing moves: paused, or a live stream with the controls hidden
            }
        }

        /** Whether anything on screen moves with the clock now. */
        private fun needsTime(t: Long): Boolean {
            val s = state
            if (s.phase == Phase.ERROR) return true // the countdown
            if (s.phase != Phase.PLAYING && s.phase != Phase.LOADING) return feedback != null
            if (mode(s) == Mode.CARD) return false // the halo keeps its own time
            if (!touch) return !s.live || t - startedAt < INFO_MS
            return !s.live || shownTarget || shown > 0f || feedback != null
        }

        private fun spinning() = animate && (state.phase == Phase.LOADING || state.stalled)

        private fun show(on: Boolean, instant: Boolean = false) {
            if (on == shownTarget && !instant) return
            shownTarget = on
            anim?.cancel()
            val to = if (on) 1f else 0f
            if (instant || !animate) { shown = to; invalidate(); return }
            anim = ValueAnimator.ofFloat(shown, to).apply {
                duration = if (on) IN_MS else OUT_MS
                interpolator = ease
                addUpdateListener { shown = it.animatedValue as Float; invalidate() }
                start()
            }
        }

        // --- drawing

        override fun onDraw(c: Canvas) {
            drawAll(c)
            drawn.drawn()
        }

        private fun drawAll(c: Canvas) {
            hits.clear()
            val s = state
            if (!s.phase.shown) return
            when (mode(s)) {
                Mode.CARD -> return // the halo: its peek says what plays
                Mode.FULL -> if (s.phase == Phase.ERROR) drawError(c, s) else drawFull(c, s)
                Mode.NONE -> {}
            }
            if (!quiet) drawToast(c, s)
        }

        private fun drawFull(c: Canvas, s: VideoState) {
            if (quiet && (!touch || shown == 0f)) return
            val w = width.toFloat()
            val h = height.toFloat()
            // The Mirror: the info shows for a while after a start, and while paused.
            val infoUp = if (touch) shown else if (s.phase == Phase.PAUSED || now() - startedAt < INFO_MS) 1f else 0f
            if (infoUp > 0f) drawScrims(c, w, h, infoUp, top = touch)
            if (touch) {
                if (shown > 0f) { drawTopBar(c, s, w, h, shown); drawDock(c, s, w, h, shown) }
                if (!quiet && shown < 1f) drawHidden(c, s, w, h, 1f - shown)
            } else {
                drawInfo(c, s, w, h, infoUp)
                if (infoUp < 1f) drawHidden(c, s, w, h, 1f - infoUp)
            }
            if (!quiet || s.phase == Phase.PAUSED) drawMiddle(c, s, w, h)
            drawFeedback(c, w, h)
            if (touch && shown > 0f) drawPopover(c, s, w, h)
        }

        private fun drawScrims(c: Canvas, w: Float, h: Float, alpha: Float, top: Boolean) {
            // Over a picture with black bars, the shade is dark in every theme, so the bars and the shade meet cleanly.
            val g = look.shade
            fun shade(a: Float) = VideoLook.withAlpha(g, a * alpha)
            if (top) {
                val th = dp(210f)
                fill.shader = LinearGradient(0f, 0f, 0f, th,
                    intArrayOf(shade(.94f), shade(.86f), shade(.70f), shade(.32f), shade(.10f), shade(0f)),
                    floatArrayOf(0f, .3f, .55f, .8f, .92f, 1f), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, w, th, fill)
            }
            val bh = dp(220f)
            fill.shader = LinearGradient(0f, h, 0f, h - bh,
                intArrayOf(shade(.72f), shade(.50f), shade(.16f), shade(0f)), floatArrayOf(0f, .4f, .78f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, h - bh, w, h, fill)
            fill.shader = null
        }

        private fun drawTopBar(c: Canvas, s: VideoState, w: Float, h: Float, a: Float) {
            val item = s.item ?: return
            val rise = (1f - a) * -dp(8f)
            c.save(); c.translate(0f, rise)
            val gutter = dp(24f)
            val chipBottom = drawChip(c, item.source, gutter, dp(20f), a, live = false) // the dock says Live
            val besideClose = ArrayList<RectF>()
            besideClose += RectF(r)
            val closeR = dp(28f)
            val home = RectF(w - gutter - 2 * closeR, dp(20f), w - gutter, dp(20f) + 2 * closeR)
            val maxW = home.left - dp(16f) - gutter
            var y = chipBottom + dp(12f)
            if (item.title.isNotEmpty()) {
                text.set(textPaint(26f, 300, alpha(look.overInk, a))); text.letterSpacing = -0.02f
                y += -text.ascent()
                val title = ellipsize(item.title, maxW)
                c.drawText(title, gutter, y, text)
                besideClose += RectF(gutter, y + text.ascent(), gutter + text.measureText(title), y + text.descent())
                y += text.descent()
                text.letterSpacing = 0f
            }
            if (item.subtitle.isNotEmpty()) {
                text.set(textPaint(14f, 400, alpha(look.overMu, a)))
                y += dp(5f) - text.ascent()
                val subtitle = ellipsize(item.subtitle, maxW)
                c.drawText(subtitle, gutter, y, text)
                besideClose += RectF(gutter, y + text.ascent(), gutter + text.measureText(subtitle), y + text.descent())
            }
            val close = closeSpot(home, s, w, h, besideClose)
            if (!underMenu(close, w)) {
                glassCircle(c, close.centerX(), close.centerY(), closeR, a)
                VideoGlyphs.close(c, close.centerX(), close.centerY(), dp(22f), alpha(look.glassInk, a), glyph)
                hits[Hit.CLOSE] = close
            }
            c.restore()
        }

        /** On a short screen the open volume menu reaches Close, which would show through it. The next tap closes the menu. */
        private fun underMenu(close: RectF, w: Float) =
            popover == Popover.VOLUME && volumeButton?.let { RectF.intersects(volumeBox(it, w), close) } == true

        /** Close's corner, or the nearest free spot while the timers sit in it. */
        private fun closeSpot(home: RectF, s: VideoState, w: Float, h: Float, words: List<RectF>): RectF {
            val timers = lights?.dockBounds ?: return home
            val dock = RectF(0f, h - dp(108f), w, h)
            val middle = if (s.phase == Phase.PLAYING && !s.stalled) emptyList() // the big Play, or the spinner
                else listOf(RectF(w / 2 - dp(52f), h / 2 - dp(52f), w / 2 + dp(52f), h / 2 + dp(52f)))
            val screen = RectF(dp(12f), dp(12f), w - dp(12f), h - dp(12f))
            return freeSpot(home, screen, listOf(timers, dock), words + middle, dp(8f))
        }

        /** The source chip; returns its bottom. */
        private fun drawChip(c: Canvas, source: VideoSource, x: Float, y: Float, a: Float, live: Boolean): Float {
            text.set(textPaint(13f, 500, alpha(look.glassMu, a)))
            val label = source.label
            val tw = text.measureText(label)
            val h = dp(32f)
            r.set(x, y, x + dp(10f) + dp(16f) + dp(8f) + tw + dp(13f), y + h)
            glassPill(c, r, a)
            VideoGlyphs.home(c, x + dp(10f) + dp(8f), y + h / 2, dp(16f), alpha(look.acc, a), glyph)
            c.drawText(label, x + dp(34f), y + h / 2 - (text.ascent() + text.descent()) / 2, text)
            if (live) drawLiveTag(c, r.right + dp(8f), y, a)
            return y + h
        }

        private fun drawLiveTag(c: Canvas, x: Float, y: Float, a: Float) {
            text.set(textPaint(13f, 600, alpha(look.glassInk, a)))
            val tw = text.measureText(LIVE)
            r.set(x, y, x + dp(12f) + dp(9f) + dp(7f) + tw + dp(13f), y + dp(32f))
            glassPill(c, r, a)
            val pulse = if (animate) 0.55f + 0.45f * kotlin.math.abs(kotlin.math.sin(now() / 2600.0 * Math.PI)).toFloat() else 1f
            fill.color = alpha(look.acc, a * pulse)
            c.drawCircle(x + dp(12f) + dp(4.5f), y + dp(16f), dp(4.5f), fill)
            c.drawText(LIVE, x + dp(28f), y + dp(16f) - (text.ascent() + text.descent()) / 2, text)
        }

        private fun drawDock(c: Canvas, s: VideoState, w: Float, h: Float, a: Float) {
            val gutter = dp(24f)
            val dh = dp(88f)
            val rise = (1f - a) * dp(8f)
            val top = h - dp(20f) - dh + rise
            val cy = top + dh / 2
            val pad = dp(12f)
            val gap = dp(6f)
            val left = gutter
            // The live dock hugs its content: Play/Pause, Live, a separator, Volume.
            if (s.live) {
                var x = left + pad
                val playR = dp(32f)
                val wLive = run { text.set(textPaint(15f, 600, 0)); text.measureText(LIVE) + dp(9f) + dp(8f) }
                val right = left + pad + playR * 2 + gap + dp(12f) + wLive + dp(12f) + gap + dp(1f) + gap + dp(56f) + pad
                r.set(left, top, right, top + dh)
                glassRound(c, r, dp(28f), a)
                drawPlay(c, s, x + playR, cy, playR, a); x += playR * 2 + gap + dp(12f)
                fill.color = alpha(look.acc, a); c.drawCircle(x + dp(4.5f), cy, dp(4.5f), fill)
                text.set(textPaint(15f, 600, alpha(look.glassInk, a)))
                c.drawText(LIVE, x + dp(17f), cy - (text.ascent() + text.descent()) / 2, text)
                x += wLive + dp(12f) + gap
                fill.color = alpha(look.edge, a); c.drawRect(x, cy - dp(20f), x + dp(1f), cy + dp(20f), fill); x += dp(1f) + gap
                drawVolumeButton(c, x + dp(28f), cy, a)
                return
            }
            r.set(left, top, w - gutter, top + dh)
            glassRound(c, r, dp(28f), a)
            var x = left + pad
            val playR = dp(32f)
            // A narrow screen (a phone held upright) keeps what fits: the skips (a double tap still skips) and the speed go
            // below 600 dp, the times below 440 dp, so the timeline always has room.
            val compact = w < dp(600f)
            val tiny = w < dp(440f)
            drawPlay(c, s, x + playR, cy, playR, a); x += playR * 2 + gap
            if (!compact) {
                drawRoundButton(c, Hit.BACK, x + dp(28f), cy, a) { VideoGlyphs.skip(c, x + dp(28f), cy, dp(28f), alpha(look.glassInk, a), false, glyph, glyphText) }
                x += dp(56f) + gap
                drawRoundButton(c, Hit.FORWARD, x + dp(28f), cy, a) { VideoGlyphs.skip(c, x + dp(28f), cy, dp(28f), alpha(look.glassInk, a), true, glyph, glyphText) }
                x += dp(56f) + gap
            }
            // From the right: Volume, Speed, the separator.
            var xr = w - gutter - pad
            drawVolumeButton(c, xr - dp(28f), cy, a); xr -= dp(56f) + gap
            if (!compact) {
            text.set(textPaint(15f, 600, alpha(look.glassInk, a)))
            val speedLabel = speedText(s.speed)
            val sw = max(dp(64f), text.measureText(speedLabel) + dp(28f))
            r.set(xr - sw, cy - dp(20f), xr, cy + dp(20f))
            fill.color = alpha(if (popover == Popover.SPEED) look.track else Color.TRANSPARENT, a); c.drawRoundRect(r, dp(20f), dp(20f), fill)
            stroke.color = alpha(look.edge, a); stroke.strokeWidth = dp(1f); c.drawRoundRect(r, dp(20f), dp(20f), stroke)
            c.drawText(speedLabel, r.centerX() - text.measureText(speedLabel) / 2, cy - (text.ascent() + text.descent()) / 2, text)
            hits[Hit.SPEED] = RectF(r.left, cy - dp(28f), r.right, cy + dp(28f)) // as high as the buttons beside it
            xr -= sw + gap
            fill.color = alpha(look.edge, a); c.drawRect(xr - dp(1f), cy - dp(20f), xr, cy + dp(20f), fill); xr -= dp(1f) + gap
            }
            // The times and the rail between them.
            val pos = if (scrubbing) (scrubFrac * s.durationMs).toLong() else hub.controls?.positionMs() ?: 0
            val dur = s.durationMs
            text.set(textPaint(15f, 500, alpha(look.glassMu, a))); text.fontFeatureSettings = "tnum"
            val tLeft = time(pos)
            val tRight = if (dur > 0) "−" + time(max(0, dur - pos)) else ""
            val tw = if (tiny) -dp(14f) else max(dp(50f), max(text.measureText(tLeft), text.measureText(tRight)))
            if (!tiny) {
                c.drawText(tLeft, x + dp(6f), cy - (text.ascent() + text.descent()) / 2, text)
                c.drawText(tRight, xr - dp(6f) - text.measureText(tRight), cy - (text.ascent() + text.descent()) / 2, text)
            }
            text.fontFeatureSettings = null
            val railL = x + dp(6f) + tw + dp(14f)
            val railR = xr - dp(6f) - tw - dp(14f)
            if (railR > railL) drawRail(c, s, railL, railR, cy, pos, a, Hit.RAIL, dp(6f), dp(48f), thumb = true)
            if (scrubbing && dur > 0) {
                val tx = railL + (railR - railL) * scrubFrac
                text.set(textPaint(15f, 600, look.glassInk))
                val label = time(pos)
                val bw = text.measureText(label) + dp(24f)
                r.set(tx - bw / 2, cy - dp(24f) - dp(46f) - dp(34f), tx + bw / 2, cy - dp(24f) - dp(46f))
                glassPill(c, r, 1f)
                c.drawText(label, r.centerX() - text.measureText(label) / 2, r.centerY() - (text.ascent() + text.descent()) / 2, text)
            }
        }

        private fun drawRail(c: Canvas, s: VideoState, l: Float, rgt: Float, cy: Float, pos: Long, a: Float, hit: Hit?, h: Float, touchH: Float, thumb: Boolean) {
            val dur = s.durationMs
            val frac = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
            val buf = if (dur > 0) ((hub.controls?.bufferedMs() ?: 0).toFloat() / dur).coerceIn(0f, 1f) else 0f
            r.set(l, cy - h / 2, rgt, cy + h / 2)
            fill.color = alpha(look.track, a); c.drawRoundRect(r, h / 2, h / 2, fill)
            if (buf > frac) { r.set(l, cy - h / 2, l + (rgt - l) * buf, cy + h / 2); fill.color = alpha(look.buffered, a); c.drawRoundRect(r, h / 2, h / 2, fill) }
            if (frac > 0f) {
                r.set(l, cy - h / 2, l + (rgt - l) * frac, cy + h / 2)
                fill.shader = LinearGradient(l, 0f, rgt, 0f, alpha(look.acc, a), alpha(look.acc2, a), Shader.TileMode.CLAMP)
                c.drawRoundRect(r, h / 2, h / 2, fill); fill.shader = null
            }
            if (thumb && dur > 0) {
                val tx = l + (rgt - l) * frac
                fill.color = alpha(look.acc, a * 0.22f); c.drawCircle(tx, cy, dp(10f) + dp(6f), fill)
                fill.color = alpha(look.glassInk, a); c.drawCircle(tx, cy, dp(10f), fill)
            }
            if (hit != null && s.seekable && dur > 0) hits[hit] = RectF(l, cy - touchH / 2, rgt, cy + touchH / 2)
        }

        private fun drawPlay(c: Canvas, s: VideoState, cx: Float, cy: Float, rad: Float, a: Float, hit: Hit = Hit.PLAY) {
            val playing = s.phase == Phase.PLAYING || s.phase == Phase.LOADING
            if (playing) {
                fill.shader = LinearGradient(cx - rad, cy - rad, cx + rad, cy + rad, alpha(look.a, a), alpha(look.b, a), Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, rad, fill); fill.shader = null
                VideoGlyphs.pause(c, cx, cy, rad * 0.875f, alpha(look.onLit, a), glyph)
            } else {
                fill.color = alpha(look.glassInk, a); c.drawCircle(cx, cy, rad, fill)
                VideoGlyphs.play(c, cx + rad * 0.04f, cy, rad * 0.875f, alpha(if (look.light) Color.WHITE else Themes.INK_DARK, a), glyph)
            }
            hits[hit] = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
        }

        private inline fun drawRoundButton(c: Canvas, hit: Hit, cx: Float, cy: Float, a: Float, draw: () -> Unit) {
            draw()
            hits[hit] = RectF(cx - dp(28f), cy - dp(28f), cx + dp(28f), cy + dp(28f))
        }

        private fun drawVolumeButton(c: Canvas, cx: Float, cy: Float, a: Float) {
            val v = volume
            if (popover == Popover.VOLUME) { fill.color = alpha(look.track, a); c.drawCircle(cx, cy, dp(28f), fill) }
            VideoGlyphs.volume(c, cx, cy, dp(26f), alpha(look.glassInk, a), v?.level ?: 1f, v?.muted ?: false, glyph)
            val button = RectF(cx - dp(28f), cy - dp(28f), cx + dp(28f), cy + dp(28f))
            volumeButton = button
            if (v != null) hits[Hit.VOLUME] = button
        }

        /** While the controls are hidden: the progress hairline, or the Live tag. */
        private fun drawHidden(c: Canvas, s: VideoState, w: Float, h: Float, a: Float) {
            if (s.live) { if (touch) drawLiveTag(c, dp(20f), dp(18f), a); return }
            if (s.durationMs <= 0) return
            val pos = hub.controls?.positionMs() ?: 0
            val frac = (pos.toFloat() / s.durationMs).coerceIn(0f, 1f)
            val y = if (!touch && h > w) { val v = videoRect(width, height); v.bottom - dp(3f) } else h - dp(3f)
            fill.color = alpha(Color.argb(41, 255, 255, 255), a); c.drawRect(0f, y, w, y + dp(3f), fill)
            fill.shader = LinearGradient(0f, 0f, w, 0f, alpha(look.a, a), alpha(look.b, a), Shader.TileMode.CLAMP)
            c.drawRect(0f, y, w * frac, y + dp(3f), fill); fill.shader = null
        }

        /** The Mirror's info: under the picture on a tall screen, at the bottom on a wide one. */
        private fun drawInfo(c: Canvas, s: VideoState, w: Float, h: Float, a: Float) {
            if (a <= 0f) return
            val item = s.item ?: return
            val gutter = dp(32f)
            val v = videoRect(width, height)
            val tall = h > w
            var y = if (tall) v.bottom + dp(30f) else h - dp(170f)
            drawChip(c, item.source, gutter, y, a, s.live); y += dp(32f) + dp(14f)
            if (item.title.isNotEmpty()) {
                text.set(textPaint(28f, 300, alpha(look.overInk, a))); text.letterSpacing = -0.02f
                y += -text.ascent(); c.drawText(ellipsize(item.title, w - gutter * 2), gutter, y, text); y += text.descent(); text.letterSpacing = 0f
            }
            if (item.subtitle.isNotEmpty()) {
                text.set(textPaint(15f, 400, alpha(look.overMu, a)))
                y += dp(4f) - text.ascent(); c.drawText(ellipsize(item.subtitle, w - gutter * 2), gutter, y, text); y += text.descent()
            }
            if (!s.live && s.durationMs > 0) {
                y += dp(18f)
                val pos = hub.controls?.positionMs() ?: 0
                drawRail(c, s, gutter, w - gutter, y, pos, a, null, dp(4f), dp(4f), thumb = false)
                text.set(textPaint(13f, 500, alpha(look.overMu, a))); text.fontFeatureSettings = "tnum"
                y += dp(10f) - text.ascent()
                c.drawText(time(pos), gutter, y, text)
                val rest = "−" + time(max(0, s.durationMs - pos))
                c.drawText(rest, w - gutter - text.measureText(rest), y, text); text.fontFeatureSettings = null
            }
            text.set(textPaint(13f, 400, alpha(look.overFa, a)))
            y += dp(16f) - text.ascent()
            c.drawText(STOP_ELSEWHERE, gutter, y, text)
        }

        /** The middle: the spinner while it loads or waits, and the big Play while paused. */
        private fun drawMiddle(c: Canvas, s: VideoState, w: Float, h: Float) {
            val v = videoRect(width, height)
            val cx = w / 2
            val cy = if (!touch && h > w) v.centerY() else h / 2
            if (s.phase == Phase.LOADING || s.stalled) {
                val rad = dp(44f)
                glassCircle(c, cx, cy, rad, 1f)
                val ring = RectF(cx - dp(22f), cy - dp(22f), cx + dp(22f), cy + dp(22f))
                stroke.strokeWidth = dp(4f); stroke.strokeCap = Paint.Cap.ROUND
                stroke.color = look.track; c.drawOval(ring, stroke)
                val turn = if (animate) (now() % 1600L) / 1600f * 360f else 0f
                stroke.shader = LinearGradient(ring.left, ring.top, ring.right, ring.bottom, look.acc, look.acc2, Shader.TileMode.CLAMP)
                c.drawArc(ring, turn - 90f, 108f, false, stroke); stroke.shader = null; stroke.strokeCap = Paint.Cap.BUTT
                if (now() - loadingSince >= STILL_LOADING_MS) {
                    text.set(textPaint(14f, 500, look.glassInk))
                    val tw = text.measureText(STILL_LOADING)
                    r.set(cx - tw / 2 - dp(16f), cy + rad + dp(16f), cx + tw / 2 + dp(16f), cy + rad + dp(16f) + dp(34f))
                    glassPill(c, r, 1f)
                    c.drawText(STILL_LOADING, cx - tw / 2, r.centerY() - (text.ascent() + text.descent()) / 2, text)
                }
            } else if (s.phase == Phase.PAUSED) {
                val rad = dp(52f)
                glassCircle(c, cx, cy, rad, 1f)
                VideoGlyphs.play(c, cx + dp(5f), cy, dp(44f), look.glassInk, glyph)
                if (touch) hits[Hit.BIG_PLAY] = RectF(cx - rad, cy - rad, cx + rad, cy + rad)
            }
        }

        private fun drawFeedback(c: Canvas, w: Float, h: Float) {
            val f = feedback ?: return
            val age = now() - feedbackAt
            if (age > FEEDBACK_MS) { feedback = null; return }
            val a = if (age < FEEDBACK_MS - 300) 1f else (FEEDBACK_MS - age) / 300f
            text.set(textPaint(18f, 600, alpha(look.glassInk, a)))
            val tw = text.measureText(f)
            val cx = w * if (feedbackLeft) 0.28f else 0.72f
            r.set(cx - tw / 2 - dp(22f), h / 2 - dp(28f), cx + tw / 2 + dp(22f), h / 2 + dp(28f))
            glassPill(c, r, a)
            c.drawText(f, cx - tw / 2, h / 2 - (text.ascent() + text.descent()) / 2, text)
            postInvalidateDelayed(FRAME_MS)
        }

        private fun drawPopover(c: Canvas, s: VideoState, w: Float, h: Float) {
            when (popover) {
                Popover.SPEED -> {
                    val pill = hits[Hit.SPEED] ?: return
                    val pw = dp(268f)
                    val cell = dp(52f)
                    val pad = dp(10f)
                    val ph = pad * 2 + dp(20f) + cell * 2 + dp(8f)
                    val right = min(w - dp(24f), pill.centerX() + pw / 2)
                    val bottom = pill.centerY() - dp(20f) - dp(36f)
                    r.set(right - pw, bottom - ph, right, bottom)
                    glassRound(c, r, dp(22f), 1f)
                    hits[Hit.POPOVER] = RectF(r)
                    text.set(textPaint(11f, 500, look.glassFa)); text.letterSpacing = 0.2f
                    c.drawText(videoText("video.speed").uppercase(Language.locale), r.left + pad + dp(6f), r.top + pad - text.ascent(), text); text.letterSpacing = 0f
                    val cw = (pw - pad * 2 - dp(8f) * 2) / 3
                    VideoController.SPEEDS.forEachIndexed { i, sp ->
                        val col = i % 3; val row = i / 3
                        val l = r.left + pad + col * (cw + dp(8f))
                        val t = r.top + pad + dp(20f) + row * (cell + dp(8f))
                        val rc = RectF(l, t, l + cw, t + cell)
                        val picked = sp == s.speed
                        fill.color = if (picked) look.glassInk else look.track
                        c.drawRoundRect(rc, dp(14f), dp(14f), fill)
                        text.set(textPaint(15f, 600, if (picked) (if (look.light) Color.WHITE else Themes.INK_DARK) else look.glassMu))
                        val label = speedName(sp)
                        c.drawText(label, rc.centerX() - text.measureText(label) / 2, rc.centerY() - (text.ascent() + text.descent()) / 2, text)
                        hits[Hit.speed(i)] = rc
                    }
                }
                Popover.VOLUME -> {
                    val v = volume ?: return
                    val btn = hits[Hit.VOLUME] ?: return
                    r.set(volumeBox(btn, w))
                    glassRound(c, r, dp(22f), 1f)
                    hits[Hit.POPOVER] = RectF(r)
                    val level = if (v.muted) 0f else v.level
                    text.set(textPaint(14f, 500, look.glassInk)); text.fontFeatureSettings = "tnum"
                    val value = (level * 100).roundToInt().toString()
                    c.drawText(value, r.centerX() - text.measureText(value) / 2, r.top + dp(14f) - text.ascent(), text); text.fontFeatureSettings = null
                    val railTop = r.top + dp(14f) + dp(20f) + dp(10f)
                    val railBottom = r.bottom - dp(10f) - dp(48f) - dp(10f)
                    val rx = r.centerX()
                    val rail = RectF(rx - dp(3f), railTop, rx + dp(3f), railBottom)
                    fill.color = look.track; c.drawRoundRect(rail, dp(3f), dp(3f), fill)
                    val fy = railBottom - (railBottom - railTop) * level
                    rail.top = fy
                    fill.shader = LinearGradient(0f, railBottom, 0f, railTop, look.acc, look.acc2, Shader.TileMode.CLAMP)
                    c.drawRoundRect(rail, dp(3f), dp(3f), fill); fill.shader = null
                    fill.color = look.glassInk; c.drawCircle(rx, fy, dp(8f), fill)
                    hits[Hit.VOLUME_RAIL] = RectF(rx - dp(24f), railTop - dp(8f), rx + dp(24f), railBottom + dp(8f))
                    val my = railBottom + dp(10f) + dp(24f)
                    if (v.muted) { fill.color = look.track; c.drawCircle(rx, my, dp(24f), fill) }
                    VideoGlyphs.volume(c, rx, my, dp(22f), look.glassInk, v.level, v.muted, glyph)
                    hits[Hit.MUTE] = RectF(rx - dp(24f), my - dp(24f), rx + dp(24f), my + dp(24f))
                }
                Popover.NONE -> {}
            }
        }

        /** The volume menu over its button. On a short screen its rail gives way, so the top stays within reach. */
        private fun volumeBox(btn: RectF, w: Float): RectF {
            val bottom = btn.top - dp(28f)
            val rest = dp(14f) + dp(20f) + dp(10f) + dp(10f) + dp(48f) + dp(10f)
            val railH = (bottom - dp(12f) - rest).coerceIn(dp(48f), dp(156f))
            val right = min(btn.centerX() + dp(40f), w - dp(12f))
            return RectF(right - dp(80f), bottom - rest - railH, right, bottom)
        }

        /** The error, full screen on the theme's ground; it closes by itself ([VideoController.ERROR_CLOSE_MS]). */
        private fun drawError(c: Canvas, s: VideoState) {
            val w = width.toFloat()
            val h = height.toFloat()
            c.drawColor(look.ground)
            val item = s.item ?: return
            val maxW = min(dp(470f), w - dp(64f))
            var heading = errorHeading(30f, maxW)
            val body = StaticLayout(s.displayError ?: "", textPaint(16f, 400, look.mu), max(1, maxW.toInt()), Layout.Alignment.ALIGN_CENTER, 1.15f, 0f, false)
            val mono = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(12.5f); typeface = Typeface.MONOSPACE; color = look.fa }
            var detail = s.errorDetail.orEmpty()
            val left = ((ERROR_CLOSE_SECONDS * 1000 - (now() - errorSince(s))) / 1000.0).let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) }
            val countdown = videoText("video.closing", "left" to left)
            val buttonH = dp(52f)
            val buttonGap = dp(12f)
            val label = textPaint(16f, 500, look.ink)
            var retryW = max(dp(156f), label.measureText(TRY_AGAIN) + dp(40f))
            var closeW = max(dp(124f), label.measureText(CLOSE) + dp(40f))
            // Side by side, or one over the other where the words are too long for that.
            val stacked = retryW + buttonGap + closeW > w - dp(32f)
            if (stacked) { retryW = min(max(retryW, closeW), w - dp(32f)); closeW = retryW }
            val buttonsH = if (!touch) 0f else (if (stacked) 2 * buttonH + buttonGap else buttonH) + dp(16f)
            val countdownH = textPaint(13f, 400, look.fa).let { max(dp(20f), it.descent() - it.ascent()) }
            var icon = true
            var chip = true
            fun total() = (if (chip) dp(32f) + dp(26f) else 0f) + (if (icon) dp(64f) + dp(22f) else 0f) + heading.height + dp(10f) + body.height +
                (if (detail.isNotEmpty()) dp(10f) + (mono.descent() - mono.ascent()) else 0f) + dp(28f) + buttonsH + countdownH
            // A short screen keeps what it says and the buttons: the picture, the source and the code go first.
            val room = h - dp(16f)
            if (total() > room) icon = false
            if (total() > room) chip = false
            if (total() > room) detail = ""
            if (total() > room) heading = errorHeading(22f, maxW)
            var y = (h - total()) / 2
            // The chip, centered.
            if (chip) {
                text.set(textPaint(13f, 500, look.glassMu))
                val chipW = dp(10f) + dp(16f) + dp(8f) + text.measureText(item.source.label) + dp(13f)
                drawChip(c, item.source, w / 2 - chipW / 2, y, 1f, false); y += dp(32f) + dp(26f)
            }
            if (icon) {
                fill.color = VideoLook.withAlpha(look.rose, 0.14f); c.drawCircle(w / 2, y + dp(32f), dp(32f), fill)
                VideoGlyphs.error(c, w / 2, y + dp(32f), dp(30f), look.rose, glyph); y += dp(64f) + dp(22f)
            }
            val message = RectF(w / 2 - maxW / 2, y, w / 2 + maxW / 2, 0f)
            heading.draw(c, w / 2, y); y += heading.height + dp(10f)
            c.save(); c.translate(w / 2 - maxW / 2, y); body.draw(c); c.restore(); y += body.height
            message.bottom = y
            hits[Hit.MESSAGE] = message
            if (detail.isNotEmpty()) {
                y += dp(10f) - mono.ascent()
                val dt = TextUtils.ellipsize(detail, mono, maxW, TextUtils.TruncateAt.END).toString()
                c.drawText(dt, w / 2 - mono.measureText(dt) / 2, y, mono); y += mono.descent()
            }
            y += dp(28f)
            if (touch) {
                val x0 = if (stacked) w / 2 - retryW / 2 else w / 2 - (retryW + buttonGap + closeW) / 2
                r.set(x0, y, x0 + retryW, y + buttonH)
                fill.color = look.ink; c.drawRoundRect(r, dp(26f), dp(26f), fill)
                drawButtonText(c, TRY_AGAIN, look.ground)
                hits[Hit.RETRY] = RectF(r)
                if (stacked) r.offset(0f, buttonH + buttonGap) else r.set(x0 + retryW + buttonGap, y, x0 + retryW + buttonGap + closeW, y + buttonH)
                fill.color = look.raised; c.drawRoundRect(r, dp(26f), dp(26f), fill)
                stroke.color = look.edge; stroke.strokeWidth = dp(1f); c.drawRoundRect(r, dp(26f), dp(26f), stroke)
                drawButtonText(c, CLOSE, look.ink)
                hits[Hit.ERROR_CLOSE] = RectF(r)
                y += buttonsH
            }
            text.set(textPaint(13f, 400, look.fa))
            c.drawText(countdown, w / 2 - text.measureText(countdown) / 2, y - text.ascent(), text)
        }

        /** [words] in the middle of [r]. */
        private fun drawButtonText(c: Canvas, words: String, color: Int) {
            text.set(textPaint(16f, 500, color))
            val label = ellipsize(words, r.width() - dp(24f))
            c.drawText(label, r.centerX() - text.measureText(label) / 2, r.centerY() - (text.ascent() + text.descent()) / 2, text)
        }

        private fun errorHeading(size: Float, maxW: Float): Heading {
            val p = textPaint(size, 300, look.ink).apply { letterSpacing = -0.02f }
            return Heading(p, if (p.measureText(ERROR_TITLE) <= maxW) null
                else StaticLayout(ERROR_TITLE, p, max(1, maxW.toInt()), Layout.Alignment.ALIGN_CENTER, 1f, 0f, false))
        }

        /** What went wrong, in one line, or in [lines] where it's too long for that. */
        private inner class Heading(private val paint: TextPaint, private val lines: StaticLayout?) {
            val height: Float get() = lines?.height?.toFloat() ?: (paint.descent() - paint.ascent())

            fun draw(c: Canvas, cx: Float, top: Float) {
                if (lines == null) { c.drawText(ERROR_TITLE, cx - paint.measureText(ERROR_TITLE) / 2, top - paint.ascent(), paint); return }
                c.save(); c.translate(cx - lines.width / 2f, top); lines.draw(c); c.restore()
            }
        }

        private var errorGen = -1
        private var errorAt = 0L
        private fun errorSince(s: VideoState): Long {
            if (errorGen != s.generation) { errorGen = s.generation; errorAt = now() }
            return errorAt
        }

        /** The toast when something starts: who sent it. It slides down, holds, and leaves after 3.6 s. */
        private fun drawToast(c: Canvas, s: VideoState) {
            val item = s.item ?: return
            if (s.phase == Phase.ERROR) return
            val age = now() - startedAt
            if (age >= TOAST_MS) return
            val a = when { age < 220 -> age / 220f; age > TOAST_MS - 320 -> (TOAST_MS - age) / 320f; else -> 1f }.coerceIn(0f, 1f)
            val slide = (1f - a) * -dp(14f)
            val line = TextPaint(textPaint(15f, 600, alpha(look.glassInk, a)))
            val app = TextPaint(textPaint(13f, 400, alpha(look.glassMu, a)))
            val l1 = TOAST
            val l2 = item.source.label
            val tw = max(line.measureText(l1), app.measureText(l2))
            val pw = dp(10f) + dp(40f) + dp(12f) + tw + dp(22f)
            val w = width.toFloat()
            r.set(w / 2 - pw / 2, dp(22f) + slide, w / 2 + pw / 2, dp(22f) + dp(60f) + slide)
            glassPill(c, r, a)
            val dcx = r.left + dp(10f) + dp(20f)
            fill.shader = LinearGradient(dcx - dp(20f), r.top, dcx + dp(20f), r.bottom, alpha(look.a, a), alpha(look.b, a), Shader.TileMode.CLAMP)
            c.drawCircle(dcx, r.centerY(), dp(20f), fill); fill.shader = null
            VideoGlyphs.cast(c, dcx, r.centerY(), dp(22f), alpha(look.onLit, a), glyph)
            val tx = dcx + dp(20f) + dp(12f)
            val h1 = line.descent() - line.ascent(); val h2 = app.descent() - app.ascent()
            var y = r.centerY() - (h1 + h2) / 2 - line.ascent()
            c.drawText(l1, tx, y, line); y += line.descent() - app.ascent()
            c.drawText(l2, tx, y, app)
        }

        // --- a screen reader

        private val drawn = DrawnControls(this, object : DrawnControls.Player {
            override fun controls() = reachable()
            override fun press(id: Int) {
                val s = state
                if (id == Hit.PICTURE.id) { if (popover != Popover.NONE) popover = Popover.NONE else show(!shownTarget) }
                else hits.keys.firstOrNull { it.id == id }?.let { press(it, hub.controls) }
                if (s.phase.shown) tick()
            }
            override fun step(id: Int, forward: Boolean) {
                if (id == Hit.RAIL.id) press(if (forward) Hit.FORWARD else Hit.BACK, hub.controls)
                else volume?.let { setVolume((if (it.muted) 0f else it.level) + if (forward) AudioHalo.VOLUME_STEP else -AudioHalo.VOLUME_STEP) }
                invalidate()
            }
            override fun slideTo(id: Int, value: Float) {
                if (id == Hit.RAIL.id) hub.controls?.seekTo((value * 1000f).toLong()) else setVolume(value / 100f)
                invalidate()
            }
            override fun used() { lastTouch = now() }
        })

        /** The picture itself is always there to rest on, so it doesn't hold the controls up: a tap on it brings them back. */
        private fun readerOnControl() = drawn.restsOn.let { it != null && it != Hit.PICTURE.id }

        override fun getAccessibilityNodeProvider(): AccessibilityNodeProvider? =
            if (touch && !waiting && mode(state) == Mode.FULL) drawn else null

        override fun dispatchHoverEvent(event: MotionEvent): Boolean =
            getAccessibilityNodeProvider() != null && drawn.hover(event) || super.dispatchHoverEvent(event)

        /** The controls as drawn last, in reading order: an open menu first, it lies over the rest. */
        private fun reachable(): List<DrawnControls.Control> {
            val s = state
            if (getAccessibilityNodeProvider() == null) return emptyList()
            val error = s.phase == Phase.ERROR
            val order = when {
                error -> listOf(Hit.MESSAGE, Hit.RETRY, Hit.ERROR_CLOSE)
                !shownTarget -> emptyList()
                else -> MENU_ORDER + BAR_ORDER
            }
            val out = ArrayList<DrawnControls.Control>()
            for (h in order) hits[h]?.let { out += DrawnControls.Control(h.id, name(h, s), it, range(h, s), picked = h.index >= 0 && VideoController.SPEEDS[h.index] == s.speed, words = h == Hit.MESSAGE) }
            // The picture itself, as a tap on it: the only thing there while the controls are hidden.
            if (!error) out += DrawnControls.Control(Hit.PICTURE.id, name(Hit.PICTURE, s), RectF(0f, 0f, width.toFloat(), height.toFloat()))
            return out
        }

        private fun name(h: Hit, s: VideoState): String = when (h) {
            Hit.PLAY -> if (s.phase == Phase.PAUSED) PlayerWords.play else PlayerWords.pause
            Hit.BACK -> PlayerWords.back(VideoController.SKIP_MS)
            Hit.FORWARD -> PlayerWords.forward(VideoController.SKIP_MS)
            Hit.RAIL -> PlayerWords.position(hub.controls?.positionMs() ?: 0, s.durationMs)
            Hit.SPEED -> "${videoText("video.speed")}, ${speedText(s.speed)}"
            Hit.VOLUME, Hit.VOLUME_RAIL -> PlayerWords.volume
            Hit.MUTE -> if (volume?.muted == true) PlayerWords.unmute else PlayerWords.mute
            Hit.RETRY -> TRY_AGAIN
            Hit.MESSAGE -> listOf(ERROR_TITLE, s.displayError.orEmpty()).filter { it.isNotBlank() }.joinToString(". ")
            Hit.PICTURE -> if (shownTarget) PlayerWords.closeControls
                else PlayerWords.openControls(s.item?.run { title.ifEmpty { source.label } }.orEmpty())
            else -> if (h.index >= 0) speedName(VideoController.SPEEDS[h.index]) else CLOSE
        }

        private fun range(h: Hit, s: VideoState): DrawnControls.Range? = when (h) {
            Hit.RAIL -> (s.durationMs / 1000f).let { DrawnControls.Range(it, ((hub.controls?.positionMs() ?: 0) / 1000f).coerceIn(0f, it), percent = false) }
            Hit.VOLUME_RAIL -> DrawnControls.Range(100f, volume?.let { if (it.muted) 0f else it.level.coerceIn(0f, 1f) * 100f } ?: 0f, percent = true)
            else -> null
        }

        private fun speedName(speed: Float) = if (speed == 1f) videoText("video.normal") else speedText(speed)

        // --- touch

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            val s = state
            if (!s.phase.shown || waiting) return false
            val m = mode(s)
            // Audio: the halo takes its own touches, and the dashboard every other one.
            if (m == Mode.CARD) return false
            if (!touch) return m == Mode.FULL
            val c = hub.controls
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.x; downY = e.y
                    lastTouch = now()
                    secondTap = lastTouch - lastTap < DOUBLE_TAP_MS
                    maybeScrub = false
                    downOn = when {
                        popover != Popover.NONE -> popoverHit(e.x, e.y) ?: Hit.POPOVER.takeIf { hits[it]?.contains(e.x, e.y) == true }
                        m == Mode.FULL && s.phase != Phase.ERROR && shown < 0.5f -> null
                        else -> hit(e.x, e.y)
                    } ?: Hit.PICTURE
                    if (shown > 0.5f && m == Mode.FULL && s.phase != Phase.ERROR) {
                        hits[Hit.RAIL]?.takeIf { it.contains(e.x, e.y) && popover == Popover.NONE }?.let {
                            scrubFrac = ((e.x - it.left) / it.width()).coerceIn(0f, 1f)
                            if (tapToggled && secondTap) { maybeScrub = true; return true }
                            scrubbing = true; invalidate(); return true
                        }
                        hits[Hit.VOLUME_RAIL]?.takeIf { it.contains(e.x, e.y) && popover == Popover.VOLUME }?.let {
                            volumeDrag = true; setVolume(e.y, it); return true
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    lastTouch = now()
                    if (maybeScrub && (abs(e.x - downX) > slop || abs(e.y - downY) > slop)) { maybeScrub = false; scrubbing = true }
                    if (scrubbing) { hits[Hit.RAIL]?.let { scrubFrac = ((e.x - it.left) / it.width()).coerceIn(0f, 1f) }; invalidate() }
                    if (volumeDrag) hits[Hit.VOLUME_RAIL]?.let { setVolume(e.y, it) }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    lastTouch = now()
                    maybeScrub = false
                    if (scrubbing) { scrubbing = false; c?.seekTo((scrubFrac * s.durationMs).toLong()); invalidate(); return true }
                    if (volumeDrag) { volumeDrag = false; invalidate(); return true }
                    // A swipe that ends over a button doesn't press it: only a tap that stayed put counts.
                    if (abs(e.x - downX) <= slop && abs(e.y - downY) <= slop) tap(e.x, s, m, c)
                    return true
                }
                MotionEvent.ACTION_CANCEL -> { scrubbing = false; volumeDrag = false; maybeScrub = false; downOn = null; invalidate(); return true }
            }
            return true
        }

        private fun setVolume(y: Float, rail: RectF) {
            val top = rail.top + dp(8f); val bottom = rail.bottom - dp(8f)
            setVolume((bottom - y) / (bottom - top))
        }

        private fun setVolume(to: Float) {
            val v = volume ?: return
            val level = to.coerceIn(0f, 1f)
            if (v.muted && level > 0f) v.mute(false)
            v.set(level)
            invalidate()
        }

        private fun popoverHit(x: Float, y: Float): Hit? =
            hits.entries.firstOrNull { (k, v) -> (k.index >= 0 || k == Hit.MUTE || k == Hit.VOLUME_RAIL) && v.contains(x, y) }?.key

        private fun hit(x: Float, y: Float): Hit? = if (hits[Hit.CLOSE]?.contains(x, y) == true) Hit.CLOSE else hits.entries.firstOrNull { (k, v) -> k != Hit.POPOVER && k != Hit.MESSAGE && v.contains(x, y) }?.key

        private fun tap(x: Float, s: VideoState, m: Mode, c: VideoControls?) {
            val h = downOn ?: return // the screen it was for went meanwhile
            // A popover takes the next tap: one of its own, or anywhere else closes it.
            if (popover != Popover.NONE) {
                // Only the popover's own parts: whatever sits under it doesn't take the tap.
                if (h.index >= 0 || h == Hit.MUTE || h == Hit.VOLUME_RAIL) press(h, c)
                else if (h != Hit.POPOVER) popover = Popover.NONE
                invalidate(); return
            }
            // A second tap right after one that revealed the controls is a double tap on the picture, not a press of
            // whatever button now sits under the finger (Close, a corner of the dock).
            if (m == Mode.FULL && s.phase != Phase.ERROR && tapToggled && secondTap) { tapPicture(x, s, c); invalidate(); return }
            if (h == Hit.PICTURE || h == Hit.RAIL) { if (m == Mode.FULL && s.phase != Phase.ERROR) tapPicture(x, s, c) }
            else if (h in hits) press(h, c)
            invalidate()
        }

        private fun press(h: Hit, c: VideoControls?) {
            when (h) {
                Hit.CLOSE, Hit.ERROR_CLOSE -> c?.close()
                Hit.RETRY -> c?.retry()
                Hit.PLAY, Hit.BIG_PLAY -> c?.toggle()
                Hit.BACK -> { c?.seekBy(-VideoController.SKIP_MS); flash(true) }
                Hit.FORWARD -> { c?.seekBy(VideoController.SKIP_MS); flash(false) }
                Hit.SPEED -> popover = if (popover == Popover.SPEED) Popover.NONE else Popover.SPEED
                Hit.VOLUME -> popover = if (popover == Popover.VOLUME) Popover.NONE else Popover.VOLUME
                Hit.MUTE -> volume?.let { it.mute(!it.muted) }
                else -> if (h.index >= 0) { c?.setSpeed(VideoController.SPEEDS[h.index]); popover = Popover.NONE }
            }
            invalidate()
        }

        /** A tap on the picture shows or hides the controls; a second one on a side third skips 10 s. */
        private fun tapPicture(x: Float, s: VideoState, c: VideoControls?) {
            val t = now()
            val side = when { x < width / 3f -> -1; x > width * 2 / 3f -> 1; else -> 0 }
            if (side != 0 && side == lastTapSide && secondTap && s.seekable) {
                c?.seekBy(side * VideoController.SKIP_MS)
                flash(side < 0)
                // The first tap toggled the controls: put them back.
                if (tapToggled) { show(!shownTarget); tapToggled = false }
                lastTap = 0
                return
            }
            lastTap = t; lastTapSide = side
            tapToggled = true
            show(!shownTarget)
            tick()
        }

        private fun flash(back: Boolean) {
            feedback = if (back) "− 10 s" else "+ 10 s"
            feedbackLeft = back
            feedbackAt = now()
            invalidate()
        }

        // --- paint helpers

        /** One paint per size and weight, recolored on use: onDraw makes none while it runs at 60 fps. */
        private val paints = HashMap<Long, TextPaint>()
        private fun textPaint(sizeSp: Float, weight: Int, color: Int): TextPaint {
            val key = (sizeSp.toBits().toLong() shl 16) or weight.toLong()
            val p = paints.getOrPut(key) { TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = sp(sizeSp); typeface = face(weight, sizeSp) } }
            p.color = color; p.letterSpacing = 0f; p.fontFeatureSettings = null
            return p
        }

        private fun ellipsize(s: String, w: Float) = TextUtils.ellipsize(s, text, max(0f, w), TextUtils.TruncateAt.END).toString()

        private fun glassPill(c: Canvas, rc: RectF, a: Float) = glassRound(c, rc, rc.height() / 2, a)

        private fun glassRound(c: Canvas, rc: RectF, rad: Float, a: Float) {
            fill.color = alpha(look.glass, a); c.drawRoundRect(rc, rad, rad, fill)
            stroke.color = alpha(look.edge, a); stroke.strokeWidth = dp(1f)
            r2.set(rc.left + dp(0.5f), rc.top + dp(0.5f), rc.right - dp(0.5f), rc.bottom - dp(0.5f))
            c.drawRoundRect(r2, rad, rad, stroke)
        }

        private val r2 = RectF()

        private fun glassCircle(c: Canvas, cx: Float, cy: Float, rad: Float, a: Float) {
            fill.color = alpha(look.glass, a); c.drawCircle(cx, cy, rad, fill)
            stroke.color = alpha(look.edge, a); stroke.strokeWidth = dp(1f); c.drawCircle(cx, cy, rad - dp(0.5f), stroke)
        }

        private fun alpha(color: Int, a: Float): Int = if (a >= 1f) color else VideoLook.withAlpha(color, Color.alpha(color) / 255f * a)
    }

    private enum class Popover { NONE, SPEED, VOLUME }

    /** A control, by its [id]; what was drawn last says where it is. Speed cells carry their [index]. */
    private data class Hit(val id: Int, val index: Int = -1) {
        companion object {
            val CLOSE = Hit(1); val PLAY = Hit(2); val BIG_PLAY = Hit(3); val BACK = Hit(4)
            val FORWARD = Hit(5); val RAIL = Hit(6); val SPEED = Hit(7); val VOLUME = Hit(8)
            val VOLUME_RAIL = Hit(9); val MUTE = Hit(10); val POPOVER = Hit(11); val RETRY = Hit(12)
            val ERROR_CLOSE = Hit(13)
            /** All of the picture, for a screen reader: a tap there shows or hides the controls. */
            val PICTURE = Hit(14)
            /** What an error says, for a screen reader. */
            val MESSAGE = Hit(15)
            fun speed(i: Int) = Hit(100 + i, i)
        }
    }

    companion object {
        /** The layer's elevations: full screen, the halo, and the halo with its sheet open. */
        const val LAYER_DP = 10f
        const val HALO_DP = 11.5f
        const val HALO_RAISED_DP = 13f
        const val HALO_OWNER = "video"

        const val HIDE_MS = 4_000L
        const val IN_MS = 220L
        const val OUT_MS = 320L
        const val INFO_MS = 6_000L
        const val TOAST_MS = 3_600L
        const val STILL_LOADING_MS = 5_000L
        const val FEEDBACK_MS = 700L
        const val DOUBLE_TAP_MS = 300L
        const val TICK_MS = 250L
        const val FRAME_MS = 16L
        const val ERROR_CLOSE_SECONDS = 8

        /** The order a screen reader goes through the controls: an open menu, then the rest. The big Play is Play again. */
        private val MENU_ORDER = VideoController.SPEEDS.indices.map(Hit::speed) + listOf(Hit.MUTE, Hit.VOLUME_RAIL)
        private val BAR_ORDER = listOf(Hit.CLOSE, Hit.PLAY, Hit.BACK, Hit.FORWARD, Hit.RAIL, Hit.SPEED, Hit.VOLUME)

        val LIVE: String get() = videoText("video.live")
        val TOAST: String get() = videoText("video.toast")
        val STILL_LOADING: String get() = videoText("video.stillLoading")
        val ERROR_TITLE: String get() = videoText("video.error")
        val TRY_AGAIN: String get() = videoText("video.retry")
        val CLOSE: String get() = videoText("video.close")
        val STOP_ELSEWHERE: String get() = videoText("video.stopElsewhere")

        /** "1×", "1.5×", "0.75×". */
        fun speedText(s: Float): String {
            val t = if (s == s.toInt().toFloat()) s.toInt().toString() else String.format(Locale.ROOT, "%s", s.toString().trimEnd('0'))
            return "$t×"
        }

        /** "0:42", "12:05", "1:02:09". */
        fun time(ms: Long): String {
            val total = max(0, ms / 1000)
            val h = total / 3600; val m = (total % 3600) / 60; val sec = total % 60
            return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, sec) else String.format(Locale.ROOT, "%d:%02d", m, sec)
        }
    }
}
