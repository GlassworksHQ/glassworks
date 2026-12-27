/* This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/. */

package dev.glassworks.welcome

import android.app.ActivityManager
import android.content.Context
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.TextureView
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max

/**
 * Picks which [WelcomeLevel] to start with from pre-start timings (`FULL` and, if needed, `BARE`), and watches real
 * playback frames to step down or give up if the device still can't hold 30 fps. Pure Kotlin so JVM tests can call it
 * directly with numbers.
 *
 * `WelcomeRenderer.cost()` reads a pixel back after each frame, draining the GPU pipeline synchronously. On a chip where
 * that check reads right (1x), `cost(L)` matches real playback. On tile-based mobile GPUs like the PX30's Mali-G31, the
 * readback stall makes `cost(L)` read roughly double real pipelined playback. Subtracting `tBare` from `tFull` cancels
 * the constant per-frame/readback stall to expose the real pixel-fill slope (`fill`), while `est(L) / 2` bounds fixed-
 * overhead or CPU-bound slow chips under the 2x readback ceiling. Pre-start picks a conservative first level (preferring
 * a level too low over a visible surface-resize step-down) and rejects only chips that are hopeless even at 2x inflation;
 * real playback ([Watch]) decides from there.
 */
object WelcomeChoice {
    /** Full-res direct fit: even if cost() reads 1x, <= 12 ms at the burst peak leaves headroom for 60 fps + compositor. */
    const val FULL_MS = 12f

    /** GOOD keeps chromatic SPLIT and 64 splinters; require optimistic real cost <= 14 ms to avoid stepping down mid-burst. */
    const val GOOD_MS = 14f

    /**
     * LEAN drops SPLIT and halves splinters/specks, so linear scale² interpolation from FULL overstates LEAN by ~20-30%.
     * Optimistic <= 24 ms keeps 2x-readback chips like the PX30 (18.1-21.5 ms) at 60 fps and 1x chips comfortably over 30.
     */
    const val LEAN_MS = 24f

    /**
     * Hopeless cutoff on BARE: 30 fps is 33.3 ms (~30 ms with compositor). Even if cost() reads double,
     * tBare > 60 ms means real BARE > 30 ms — hopeless at the cheapest level.
     */
    const val HOPELESS_MS = 60f

    /** Playback frame time above which a frame is under 30 fps. */
    const val SLOW_MS = 34f

    /** Average frame time (~15 fps) at which playback is far over budget and skips a level. */
    const val FAR_SLOW_MS = 68f

    /** Rolling window for playback watching: at least [MIN_SAMPLES] frames spanning >= [SLOW_WINDOW_MS]. */
    const val MIN_SAMPLES = 5
    const val SLOW_WINDOW_MS = 480f

    private val FULL_AREA = WelcomeLevel.FULL.scale * WelcomeLevel.FULL.scale
    private val BARE_AREA = WelcomeLevel.BARE.scale * WelcomeLevel.BARE.scale
    private val AREA_SPAN = FULL_AREA - BARE_AREA

    /**
     * Probes `FULL`, and if `FULL` doesn't fit, probes `BARE`. Returns null if hopeless or if [measure] fails (non-finite
     * or negative). At most two probes; one on fast chips.
     */
    fun choose(measure: (WelcomeLevel) -> Float): WelcomeLevel? {
        val tFull = measure(WelcomeLevel.FULL)
        if (!tFull.isFinite() || tFull < 0f) return null
        if (tFull <= FULL_MS) return WelcomeLevel.FULL
        val tBare = measure(WelcomeLevel.BARE)
        if (!tBare.isFinite() || tBare < 0f) return null
        return pick(tFull, tBare)
    }

    /** Picks the starting level from measured `(FULL, BARE)` ms, or null if hopeless. */
    fun pick(tFull: Float, tBare: Float): WelcomeLevel? {
        if (!tFull.isFinite() || !tBare.isFinite() || tFull < 0f || tBare < 0f) return null
        if (tFull <= FULL_MS) return WelcomeLevel.FULL
        if (tBare > HOPELESS_MS) return null
        if (optimistic(WelcomeLevel.GOOD, tFull, tBare) <= GOOD_MS) return WelcomeLevel.GOOD
        if (optimistic(WelcomeLevel.LEAN, tFull, tBare) <= LEAN_MS) return WelcomeLevel.LEAN
        return WelcomeLevel.BARE
    }

    /** Lowest plausible real frame time (ms) for [level] from measured [tFull] and [tBare]. */
    fun optimistic(level: WelcomeLevel, tFull: Float, tBare: Float): Float {
        val delta = max(0f, tFull - tBare)
        val area = level.scale * level.scale
        val est = tBare + delta * ((area - BARE_AREA) / AREA_SPAN)
        val fill = (delta / AREA_SPAN) * area
        return max(est / 2f, fill)
    }

    sealed interface Action {
        data object Keep : Action
        data class Down(val next: WelcomeLevel) : Action
        data object GiveUp : Action
    }

    /**
     * Watches real playback frame intervals in a bounded rolling window, stepping down (or skipping a level when far
     * over) or giving up if sustained frames fall below 30 fps. Call [reset] on pause and resume; level changes clear
     * the window automatically.
     */
    class Watch(initial: WelcomeLevel) {
        var level: WelcomeLevel = initial
            private set

        private val window = FloatArray(WINDOW_CAPACITY)
        private var head = 0
        private var count = 0
        private var elapsed = 0f

        /** Clears the rolling history (called on level change, pause, and resume). */
        fun reset() {
            head = 0
            count = 0
            elapsed = 0f
        }

        fun onFrame(ms: Float): Action {
            if (!ms.isFinite() || ms <= 0f) return Action.Keep
            if (count == window.size) {
                elapsed -= window[head]
                head = (head + 1) % window.size
                count--
            }
            window[(head + count) % window.size] = ms
            count++
            elapsed += ms
            while (count > MIN_SAMPLES) {
                var peak = 0f
                for (i in 1 until count) {
                    val s = window[(head + i) % window.size]
                    if (s > peak) peak = s
                }
                val spanWithoutOldest = (elapsed - window[head] - peak) + minOf(peak, SLOW_MS)
                if (spanWithoutOldest < SLOW_WINDOW_MS) break
                elapsed -= window[head]
                head = (head + 1) % window.size
                count--
            }
            if (ms <= SLOW_MS || count < MIN_SAMPLES) return Action.Keep
            // Drop the single largest sample so one long stall or an odd 30 fps mixed-vsync boundary never steps down.
            var sum = 0f
            var peak = 0f
            var slow = 0
            for (i in 0 until count) {
                val s = window[(head + i) % window.size]
                sum += s
                if (s > peak) peak = s
                if (s > SLOW_MS) slow++
            }
            elapsed = sum
            val trimmed = sum - peak
            if (trimmed + minOf(peak, SLOW_MS) < SLOW_WINDOW_MS || slow < MIN_SLOW_SAMPLES) return Action.Keep
            val avg = trimmed / (count - 1)
            if (avg <= SLOW_MS) return Action.Keep
            reset()
            val step = if (avg >= FAR_SLOW_MS) 2 else 1
            val next = WelcomeLevel.entries.getOrNull(level.ordinal + step) ?: return Action.GiveUp
            level = next
            return Action.Down(next)
        }

        private companion object {
            const val WINDOW_CAPACITY = 64
            const val MIN_SLOW_SAMPLES = 3
        }
    }
}

/**
 * A [WelcomeShow] on screen: a thread of its own with an OpenGL ES 3 context, and the one clock of the scene. The words
 * over it read that clock ([time], [gone]) in their own frames, so a frame that comes late is late for all of it.
 *
 * Before it shows anything it draws its dearest moment out of sight and picks a starting [WelcomeLevel] ([WelcomeChoice]).
 * That needs no view yet, so [warm] can do it while the app still starts. [start] says when its first picture is on screen,
 * or that this device can't. During playback, [Frames] steps down on sustained slow frames and fires [onTooSlow] if even
 * the last level can't hold 30 fps. [free] gives back the context, its pictures and the thread at once. Main thread, but
 * for what runs on its own.
 */
class WelcomeGlass(context: Context) : TextureView(context), TextureView.SurfaceTextureListener {
    /** Seconds since the boot screen, and since "Get started", below zero before that. */
    @Volatile var time = WelcomeMotion.START
        private set
    @Volatile var gone = -1f
        private set

    /** [time] of the last picture its surface got. [time] itself is already the one being drawn. */
    @Volatile var shown = WelcomeMotion.START
        private set

    /** For the previews: its clock runs up to here and no further. */
    @Volatile var until = Float.MAX_VALUE
    @Volatile var untilGone = Float.MAX_VALUE

    /** Its surface went while it ran (the window was put away), or takes no more pictures: there's nothing left of it. */
    var onLost: (() -> Unit)? = null

    /** Even the last level couldn't hold 30 fps in playback; its last frame is still on the surface to crossfade out of. */
    var onTooSlow: (() -> Unit)? = null

    /** Why there's no picture of it: a token for the log. */
    @Volatile var why = ""
        private set

    /** What it draws, for the log. */
    @Volatile var level: WelcomeLevel? = null
        private set

    private val main = Handler(Looper.getMainLooper())
    private var thread: HandlerThread? = null
    @Volatile private var work: Handler? = null
    private var answers: ((Boolean) -> Unit)? = null
    private var asked: WelcomeLevel? = null
    private var layout: WelcomeShow.Layout? = null
    @Volatile private var playing = false
    @Volatile private var leaving = false

    init { surfaceTextureListener = this; isOpaque = true; importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    /**
     * Gets everything ready for [layout], and calls [ready]: true with the scene's first picture there, false where it
     * can't be drawn, or not fast enough. [only]: this level, however slow it is (a preview's, for measuring).
     */
    fun start(layout: WelcomeShow.Layout, only: WelcomeLevel? = null, ready: (Boolean) -> Unit) {
        this.layout = layout
        answers = ready
        asked = only
        if (work == null) warm(layout, (layout.width * density()).toInt(), (layout.height * density()).toInt())
        // A surface that never comes (the window isn't drawn) is no scene either.
        main.postDelayed(late, LATE_MS)
        surfaceTexture?.let { onSurfaceTextureAvailable(it, width, height) }
    }

    /** The context, its programs and the level, for a screen of [width] by [height] pixels: all that takes long before a first picture. */
    fun warm(layout: WelcomeShow.Layout, width: Int, height: Int) {
        if (work != null) return
        val w = HandlerThread("glassworks-welcome", Process.THREAD_PRIORITY_DISPLAY).apply { start(); thread = this }.let { Handler(it.looper) }
        work = w
        w.post { can = runCatching { GlassTry.begin(context); egl.make() && choose(layout, width, height) }.getOrElse { Log.w(TAG, "can't draw it", it); false } }
    }

    private fun density() = resources.displayMetrics.density

    private val late = Runnable { why = "no-surface-in-time"; Log.w(TAG, "nothing to draw on after $LATE_MS ms"); answer(false) }

    /** The clock runs. */
    fun play() { playing = true; work?.post { frames.start() } }

    /** Holds still and draws nothing, with everything it has kept, until [play]. */
    fun rest() { playing = false; work?.post { frames.rest() } }

    /** A finger leans the panes: -1 to 1 across and down, 0 and 0 once it's lifted. They follow, and swing back. */
    fun lean(x: Float, y: Float) { toX = x.coerceIn(-1f, 1f); toY = y.coerceIn(-1f, 1f) }
    @Volatile private var toX = 0f
    @Volatile private var toY = 0f

    /** "Get started": [gone] runs too. */
    fun leave() { leaving = true }

    /** Another place for the stack in the next scene, or another size. */
    fun moved(to: WelcomeShow.Layout) { layout = to; work?.post { motion.layout = to } }

    fun free() {
        main.removeCallbacks(late)
        answers = null
        playing = false
        val w = work ?: return
        work = null
        val t = thread
        thread = null
        w.post { frames.stop(); egl.free(); GlassTry.end(context); t?.quitSafely() }
    }

    private fun answer(ok: Boolean) {
        main.removeCallbacks(late)
        val r = answers ?: return
        answers = null
        if (!ok) free()
        r(ok)
    }

    // ---- the surface

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        val w = work ?: return
        if (width <= 0 || height <= 0) return
        w.post {
            if (work !== w) return@post
            val ok = can && runCatching { egl.onto(surface, width, height) && first().also { GlassTry.end(context) } }.getOrElse { Log.w(TAG, "can't draw it", it); false }
            if (!ok && why.isEmpty()) why = "chip-cannot-draw-it"
            main.post { answer(ok) }
        }
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) { work?.post { egl.sized(width, height) } }
    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit

    /** The thread may be drawing on it: that one lets it go. */
    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val w = work ?: return true
        val lost = onLost
        why = "surface-went"
        free()
        // After what [free] has posted, which ends the thread once that's through.
        if (!w.post { surface.release() }) surface.release()
        main.post { lost?.invoke() }
        return false
    }

    // ---- on the thread

    private val motion: WelcomeShow = WelcomeMotion()

    /** When "Get started" comes. */
    val ready get() = motion.ready
    private val egl by lazy { Egl() }
    private val frames by lazy { Frames() }

    /** This device can draw it, at [level]. */
    private var can = false

    /** Picks a sensible starting level and rules out hopeless chips in at most two probes ([WelcomeChoice]). */
    private fun choose(layout: WelcomeShow.Layout, width: Int, height: Int): Boolean {
        val from = SystemClock.uptimeMillis()
        motion.layout = layout
        egl.width = width; egl.height = height
        val took = StringBuilder()
        var failed = false
        fun probe(l: WelcomeLevel): Float {
            if (work == null) return Float.NaN
            if (!egl.use(l, l.scale)) { Log.w(TAG, "$l: ${egl.renderer.problem}"); failed = true; return Float.NaN }
            motion.level = l
            motion.at(motion.dearest)
            val ms = egl.renderer.cost(motion, times = 2) { work != null }
            took.append(l).append('=').append(ms).append(' ')
            return ms
        }
        val only = asked
        val picked = pickFor(only, ::probe)
        if (picked != null) {
            level = picked
            motion.level = picked
        } else if (only == null && !failed && work != null) {
            why = "too-slow"
        }
        Log.i(TAG, "a frame at its dearest, ms: $took, draws ${level ?: if (why == "too-slow") "none: too slow" else "none"}; context ${egl.tookContext} ms, programs ${egl.tookPrograms} ms, level ${SystemClock.uptimeMillis() - from} ms")
        return level != null
    }

    private fun first(): Boolean {
        motion.layout = layout ?: return false
        val l = level ?: return false
        motion.level = l
        if (!egl.use(l, 1f)) return false
        motion.at(motion.start)
        return work != null && egl.renderer.draw(motion, 0) && work != null && egl.show()
    }

    /** Each vsync's moment, or every other's once nothing but the float is left. */
    private inner class Frames : Choreographer.FrameCallback {
        private val vsync = Choreographer.getInstance()
        private var last = 0L
        private var n = 0
        private var runs = false
        private val took = FloatArray(1_200)
        private var flown = 0
        private var watcher: WelcomeChoice.Watch? = null
        private var unshown = 0

        fun start() { if (!runs) { runs = true; last = 0L; watcher?.reset(); vsync.postFrameCallback(this) } }

        fun rest() { runs = false; watcher?.reset(); vsync.removeFrameCallback(this) }

        fun stop() { rest(); say() }

        override fun doFrame(now: Long) {
            if (!runs || !playing) return
            vsync.postFrameCallback(this)
            val still = time > motion.settled && !leaving && !leans()
            if (still && n++ % 2 == 1) return
            val ms = if (last == 0L) 0f else (now - last) / 1e6f
            last = now
            val step = (ms / 1000f).coerceAtMost(LONGEST)
            time = (time + step).coerceAtMost(max(until, WelcomeMotion.START))
            if (leaving) gone = (if (gone < 0f) 0f else gone + step).coerceAtMost(untilGone)
            follow(step)
            val flying = time in motion.busy
            if (flying && ms > 0f) {
                if (flown < took.size) took[flown++] = ms
                if (!leaving && !watch(ms)) return
            }
            val l = level ?: return
            if (egl.scale != (if (flying) l.scale else 1f)) egl.use(l, if (flying) l.scale else 1f)
            motion.at(time, gone)
            if (!playing) return
            val drawn = egl.renderer.draw(motion, (time * 60).toInt())
            if (!playing) return
            // A surface that takes no more pictures: the plain one, rather than the last of these for good.
            if (drawn && egl.show()) { unshown = 0; shown = time } else if (++unshown == 10) { why = "surface-takes-no-pictures"; Log.w(TAG, "its surface takes no pictures"); main.post { onLost?.invoke() } }
        }

        private fun leans() = toX != 0f || toY != 0f || abs(motion.leanX) + abs(motion.leanY) > 0.004f

        /** Softly after the finger, however far apart the frames are. */
        private fun follow(step: Float) {
            val free = time >= motion.ready && !leaving
            val x = if (free) toX else 0f; val y = if (free) toY else 0f
            val k = 1f - exp(-5.66f * step)
            motion.leanX += (x - motion.leanX) * k
            motion.leanY += (y - motion.leanY) * k
        }

        /** Steps down on sustained frames under 30 fps; gives up calmly if even the last level can't hold it. False: stopped. */
        internal fun watch(ms: Float): Boolean {
            if (leaving || asked != null) return true
            val l = level ?: return false
            val w = watcher ?: WelcomeChoice.Watch(l).also { watcher = it }
            return when (val action = w.onFrame(ms)) {
                WelcomeChoice.Action.Keep -> true
                is WelcomeChoice.Action.Down -> {
                    Log.i(TAG, "slower than thirty a second: down to ${action.next}")
                    level = action.next
                    motion.level = action.next
                    egl.use(action.next, action.next.scale)
                    last = 0L // don't charge the surface-resize frame against the new level
                    true
                }
                WelcomeChoice.Action.GiveUp -> {
                    Log.i(TAG, "slower than thirty a second at $l: giving up")
                    why = "too-slow"
                    playing = false
                    rest()
                    main.post { onTooSlow?.invoke() }
                    false
                }
            }
        }

        private fun say() {
            val t = took.copyOf(flown).also { it.sort() }
            if (flown > 0) Log.i(TAG, "$level ${egl.width} x ${egl.height}: $flown frames in flight; ms in the middle ${t[flown / 2]}, at the 95th ${t[flown * 95 / 100]}, at worst ${t.last()}; ${t.count { it > 20f }} over 20, ${t.count { it > 34f }} over 34")
        }
    }

    /** The context and the surface it draws on. */
    private inner class Egl {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var config: EGLConfig? = null
        private var texture: SurfaceTexture? = null
        var width = 0
        var height = 0
        var tookContext = 0L; private set
        var tookPrograms = 0L; private set
        var scale = 0f; private set
        val renderer = WelcomeRenderer()

        /** The context and the programs. No view is needed for it. */
        fun make(): Boolean {
            val from = SystemClock.uptimeMillis()
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val v = IntArray(2)
            if (!EGL14.eglInitialize(display, v, 0, v, 1)) return false
            val configs = arrayOfNulls<EGLConfig>(1)
            val n = IntArray(1)
            val want = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, ES3, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
            if (!EGL14.eglChooseConfig(display, want, 0, configs, 0, 1, n, 0) || n[0] == 0) return false
            config = configs[0]
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            if (context == EGL14.EGL_NO_CONTEXT) return false
            // A dot to stand on until there's a view.
            surface = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            if (surface == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, surface, surface, context)) return false
            tookContext = SystemClock.uptimeMillis() - from
            val ok = renderer.make()
            tookPrograms = SystemClock.uptimeMillis() - from - tookContext
            if (!ok) Log.w(TAG, "can't draw it: ${renderer.problem}")
            return ok
        }

        /** Draws on [texture] from now on. */
        fun onto(texture: SurfaceTexture, width: Int, height: Int): Boolean {
            this.texture = texture; this.width = width; this.height = height
            return surfaced(1f)
        }

        /** A surface whose pictures are [scale] of the view's size: the system makes them fit. */
        private fun surfaced(scale: Float): Boolean {
            val t = texture ?: return false
            if (surface != EGL14.EGL_NO_SURFACE) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(display, surface)
            }
            t.setDefaultBufferSize(part(width, scale), part(height, scale))
            surface = EGL14.eglCreateWindowSurface(display, config, t, intArrayOf(EGL14.EGL_NONE), 0)
            this.scale = scale
            return surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, surface, surface, context)
        }

        private fun part(px: Int, scale: Float) = (px * scale).toInt().coerceAtLeast(2)

        fun use(level: WelcomeLevel, scale: Float): Boolean =
            (texture == null || scale == this.scale || surfaced(scale)) && renderer.use(level, part(width, scale), part(height, scale))

        fun sized(w: Int, h: Int) {
            if (w == width && h == height || texture == null || context == EGL14.EGL_NO_CONTEXT) return
            width = w; height = h
            val s = scale
            surfaced(s)
            level?.let { renderer.use(it, part(w, s), part(h, s)) }
        }

        fun show() = EGL14.eglSwapBuffers(display, surface)

        fun free() {
            if (context != EGL14.EGL_NO_CONTEXT) {
                renderer.free()
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, context)
            }
            // Not eglTerminate: the display is the whole process's, the system's own drawing too.
            EGL14.eglReleaseThread()
            context = EGL14.EGL_NO_CONTEXT
            surface = EGL14.EGL_NO_SURFACE
            texture = null
        }
    }

    /**
     * What each level costs at each of the scene's moments, in the log, a line each: for a panel in hand
     * (tools/perf/welcome.py). [start] must not have been called, and it isn't for showing afterwards.
     */
    fun measure(layout: WelcomeShow.Layout, width: Int, height: Int, done: () -> Unit = {}) {
        thread = HandlerThread("glassworks-welcome", Process.THREAD_PRIORITY_DISPLAY).apply { start(); work = Handler(looper) }
        work?.post {
            val ok = runCatching { GlassTry.begin(context); egl.make() }.getOrDefault(false)
            if (ok) {
                motion.layout = layout
                egl.width = width; egl.height = height
                Log.i(TAG, "measure: ${android.opengl.GLES30.glGetString(android.opengl.GLES30.GL_RENDERER)}, $width x $height")
                for (l in WelcomeLevel.entries) {
                    val from = System.nanoTime()
                    if (!egl.use(l, l.scale)) { Log.i(TAG, "measure: $l ${egl.renderer.problem}"); continue }
                    motion.level = l
                    val made = (System.nanoTime() - from) / 1e6f
                    Log.i(TAG, "measure: $l made in $made ms")
                    for (t in MOMENTS) {
                        val work = System.nanoTime()
                        repeat(20) { motion.at(t) }
                        val cpu = (System.nanoTime() - work) / 2e7f
                        Log.i(TAG, "measure: $l at $t: ${egl.renderer.cost(motion, times = 5)} ms, $cpu to work it out")
                    }
                }
                Log.i(TAG, "measure: done")
            } else Log.i(TAG, "measure: no OpenGL ES 3 here: ${egl.renderer.problem}")
            egl.free()
            GlassTry.end(context)
            thread?.quitSafely(); thread = null
            main.post { work = null; done() }
        }
    }

    /** For tests: feeds a busy-window playback frame through the real [Frames.watch] gate. */
    internal fun watchForTest(initial: WelcomeLevel, ms: Float): Boolean {
        if (level == null) { level = initial; playing = true }
        return frames.watch(ms)
    }

    companion object {
        const val TAG = "Glassworks.Welcome"
        private const val ES3 = 0x40
        private const val LATE_MS = 4_000L

        /** The clock never jumps further than this in one frame. */
        private const val LONGEST = 0.05f
        private val MOMENTS = listOf(0.6f, 1.8f, 2.1f, 2.35f, 2.8f, 3.6f, 4.4f, 4.7f, 6f)

        /** Forced level or automatic choice: a failing forced level never falls through to automatic. */
        internal fun pickFor(only: WelcomeLevel?, measure: (WelcomeLevel) -> Float): WelcomeLevel? =
            if (only != null) {
                val ms = measure(only)
                if (ms.isFinite() && ms >= 0f) only else null
            } else {
                WelcomeChoice.choose(measure)
            }

        /** The device says it has OpenGL ES 3. Whether it's fast enough shows on [start]. Not after a try that took the app down ([GlassTry]). */
        fun possible(context: Context): Boolean =
            !GlassTry.failed(context) && (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.deviceConfigurationInfo?.let { it.reqGlEsVersion >= 0x30000 } == true
    }
}
