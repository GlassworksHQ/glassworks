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
 * A [WelcomeShow] on screen: a thread of its own with an OpenGL ES 3 context, and the one clock of the scene. The words
 * over it read that clock ([time], [gone]) in their own frames, so a frame that comes late is late for all of it.
 *
 * Before it shows anything it draws its dearest moment out of sight and takes the most a frame has time for
 * ([WelcomeLevel]). That needs no view yet, so [warm] can do it while the app still starts. [start] says when its first
 * picture is on screen, or that this device can't. [free] gives back the context, its pictures and the thread at once. Main thread, but for what runs on its own.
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
    private val egl = Egl()
    private val frames by lazy { Frames() }

    /** This device can draw it, at [level]. */
    private var can = false

    /** The most a frame has time for. What one costs says about what the smaller ones will, so the hopeless ones aren't tried. */
    private fun choose(layout: WelcomeShow.Layout, width: Int, height: Int): Boolean {
        val from = SystemClock.uptimeMillis()
        motion.layout = layout
        egl.width = width; egl.height = height
        val took = StringBuilder()
        var a = 0f
        val levels = asked?.let(::listOf) ?: WelcomeLevel.entries.toList()
        for (l in levels) {
            if (work == null) return false
            if (a * l.scale * l.scale > 2f * FITS_MS && l != levels.last()) continue
            if (!egl.use(l, l.scale)) { Log.w(TAG, "$l: ${egl.renderer.problem}"); return false }
            motion.level = l
            motion.at(motion.dearest)
            val ms = egl.renderer.cost(motion, times = 2) { work != null }
            took.append(l).append('=').append(ms).append(' ')
            a = ms / (l.scale * l.scale)
            if (asked != null || ms <= FITS_MS || (l == levels.last() && ms <= LEAST_MS)) { level = l; break }
        }
        Log.i(TAG, "a frame at its dearest, ms: $took, draws ${level ?: "none: too slow"}; context ${egl.tookContext} ms, programs ${egl.tookPrograms} ms, level ${SystemClock.uptimeMillis() - from} ms")
        if (level == null) why = "too-slow"
        return level != null
    }

    private fun first(): Boolean {
        motion.layout = layout ?: return false
        val l = level ?: return false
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
        private var slow = 0
        private var unshown = 0

        fun start() { if (!runs) { runs = true; last = 0L; vsync.postFrameCallback(this) } }

        fun rest() { runs = false; vsync.removeFrameCallback(this) }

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
            if (flying && flown < took.size) { took[flown++] = ms; watch(ms) }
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

        /** Less of it from here on where a dozen frames in a row came below thirty a second. */
        private fun watch(ms: Float) {
            slow = if (ms > SLOW_MS) slow + 1 else 0
            if (slow < 12 || asked != null) return
            slow = 0
            val next = WelcomeLevel.entries.getOrNull((level ?: return).ordinal + 1) ?: return
            Log.i(TAG, "slower than thirty a second: down to $next")
            level = next
            motion.level = next
            egl.use(next, next.scale)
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

    companion object {
        const val TAG = "Glassworks.Welcome"
        private const val ES3 = 0x40
        private const val LATE_MS = 4_000L

        /** A frame has 16.6 ms, and the window over it needs some of them. The last level may take longer: never under 30 a second. */
        private const val FITS_MS = 10.5f
        private const val LEAST_MS = 26f
        private const val SLOW_MS = 34f

        /** The clock never jumps further than this in one frame. */
        private const val LONGEST = 0.05f
        private val MOMENTS = listOf(0.6f, 1.8f, 2.1f, 2.35f, 2.8f, 3.6f, 4.4f, 4.7f, 6f)

        /** The device says it has OpenGL ES 3. Whether it's fast enough shows on [start]. Not after a try that took the app down ([GlassTry]). */
        fun possible(context: Context): Boolean =
            !GlassTry.failed(context) && (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.deviceConfigurationInfo?.let { it.reqGlEsVersion >= 0x30000 } == true
    }
}
